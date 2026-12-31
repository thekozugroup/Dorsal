package dev.dorsal

import android.Manifest.permission.*
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.os.Looper
import androidx.lifecycle.viewModelScope
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.PlanningFailure
import dev.dorsal.agent.Provider
import dev.dorsal.agent.Task
import dev.dorsal.agent.TaskUiPlan
import dev.dorsal.wire.Key
import dev.dorsal.wire.Query
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

/** Emulates only the device side of the USB link, including split USB packets.
 * Exercises DorsalModel, RpcSession, the UI, Forge and the physical-button path. */
internal class SimulatedUsbLink(identity: String = "usb:sample") : UsbLink {
    override val device = FlipperDevice(identity, "Flipper Zero", 0)
    override val chunkSize = 64
    private val input = Channel<Packet>(Channel.UNLIMITED)
    private val lost = CompletableDeferred<String>()
    private var frame = byteArrayOf()
    private var clock = field(1, byteArrayOf(32, 29, 40, 2, 48) + n(2024))
    val files = mutableMapOf<String, ByteArray>()
    val queries = mutableListOf<Query>()
    val writes = mutableListOf<ByteArray>()
    val commands = mutableListOf<Int>()
    val folders = mutableSetOf<String>()
    val closed get() = lost.isCompleted
    var battery = 72
    var ignoreQuery: Query? = null
    var declineReadings = false
    var holdWriteAck = false
    var holdSync = false
    var screensStarted = 0
    var screensStopped = 0
    var launched: String? = null
    val loads = mutableListOf<String>()
    var confirmStart = true
    var rejectControl = false
    var rejectLoad = false
    val controls = mutableListOf<Pair<Int, String>>()

    override suspend fun start() = 0
    override suspend fun next(): Packet = input.receive()
    override suspend fun awaitClosed() = lost.await()
    override fun close() = abort("USB closed.")
    fun detach() = abort("USB disconnected.")
    override fun abort(reason: String) {
        lost.complete(reason)
        input.close(LinkError(reason))
    }

    private fun n(value: Int) = if (value < 128) byteArrayOf(value.toByte())
        else byteArrayOf((value or 128).toByte(), (value ushr 7).toByte())
    private fun field(tag: Int, bytes: ByteArray = byteArrayOf()) = n(tag * 8 + 2) + n(bytes.size) + bytes
    private fun property(key: String, value: String) =
        field(1, key.encodeToByteArray()) + field(2, value.encodeToByteArray())
    private fun reply(id: Int, value: ByteArray, more: Boolean = false) {
        val message = byteArrayOf(8) + n(id) + (if (more) byteArrayOf(24, 1) else byteArrayOf()) + value
        val packet = n(message.size) + message
        for (offset in packet.indices step chunkSize) {
            check(input.trySend(Packet.Data(packet.copyOfRange(offset, minOf(packet.size, offset + chunkSize)))).isSuccess)
        }
    }

    fun key(key: Key) = reply(0, field(23, byteArrayOf(8, key.ordinal.toByte(), 16, 2)))
    private fun ByteArrayInputStream.number(): Int {
        val first = read().also { check(it >= 0) }
        return if (first < 128) first else first - 128 + 128 * read().also { check(it in 0..127) }
    }
    private fun ByteArrayInputStream.bytes(tag: Int): ByteArray {
        check(number() == tag * 8 + 2)
        val data = ByteArray(number())
        if (data.isNotEmpty()) check(read(data) == data.size)
        return data
    }

    override suspend fun send(bytes: ByteArray) {
        check(!closed)
        writes += bytes
        frame += bytes
        if (frame.size == 1 && frame[0] < 0) return
        val body = ByteArrayInputStream(frame)
        val size = body.number()
        if (body.available() < size) return
        check(size == body.available())
        frame = byteArrayOf()
        if (body.number() != 8) return // One-way display refresh.
        val id = body.number()
        var tag = body.number()
        val more = tag == 24
        if (more) {
            check(body.number() == 1)
            tag = body.number()
        }
        check(body.number() == body.available())
        val command = tag ushr 3
        commands += command
        val path = if (command in listOf(11, 13, 14, 16, 24, 28, 48)) body.bytes(1).decodeToString() else ""
        val query = when (command) {
            5 -> Query.PING
            39 -> Query.VERSION
            44 -> Query.POWER
            32 -> Query.DEVICE
            28 -> if (path == "/int/") Query.INTERNAL else Query.EXTERNAL
            35 -> Query.CLOCK
            17 -> Query.APP_STATUS
            66 -> Query.DESKTOP
            else -> null
        }
        if (query != null) {
            queries += query
            if (query == ignoreQuery) return
            if (declineReadings && query != Query.PING) {
                reply(id, byteArrayOf(16, 3) + field(4))
                return
            }
        }
        val result = when (command) {
            5 -> field(6)
            39 -> field(40, byteArrayOf(16, 25))
            44 -> {
                reply(id, field(45, property("battery_voltage", "3920")), true)
                field(45, property("charge_level", battery.toString()))
            }
            32 -> {
                reply(id, field(33, property("hardware_model", device.name)), true)
                field(33, property("firmware_version", "mntm-010"))
            }
            35 -> field(36, clock)
            37 -> {
                clock = body.readBytes()
                if (holdSync) return
                field(4)
            }
            38 -> field(4)
            17 -> if (launched == CatalogApp.IR_REMOTE.path(1) || launched == NfcApp.path(0))
                field(18, byteArrayOf(8, 1)) else field(18)
            66 -> byteArrayOf(16, 1) + field(4)
            28 -> field(29, byteArrayOf(8) + n(8192) + byteArrayOf(16) + n(4096))
            24 -> when {
                path in files -> field(25, field(1, byteArrayOf(24) + n(files.getValue(path).size)))
                ForgeType.entries.any { it.folder == path } || path in folders ->
                    field(25, field(1, byteArrayOf(8, 1)))
                else -> byteArrayOf(16, 7) + field(4)
            }
            13 -> { folders += path; field(4) }
            11 -> {
                val part = ByteArrayInputStream(body.bytes(2)).bytes(4)
                files[path] = (files[path] ?: byteArrayOf()) + part
                if (more || holdWriteAck) return
                field(4)
            }
            14 -> {
                val checksum = MessageDigest.getInstance("MD5").digest(files.getValue(path))
                    .joinToString("") { "%02x".format(it) }
                field(15, field(1, checksum.encodeToByteArray()))
            }
            16 -> {
                launched = path
                if (path == CatalogApp.IR_REMOTE.path(1) || path == NfcApp.path(0)) {
                    check(body.bytes(2).decodeToString() == "RPC" && body.available() == 0)
                    reply(0, field(58, if (confirmStart) byteArrayOf(8, 1) else byteArrayOf()))
                }
                field(4)
            }
            48 -> {
                loads += path
                check(launched == NfcApp.path(0) || launched == CatalogApp.IR_REMOTE.path(1))
                if (rejectLoad) byteArrayOf(16, 22) + field(4) else field(4)
            }
            47, 49, 50, 75 -> {
                controls += command to if (command == 49 || command == 75) body.bytes(1).decodeToString() else ""
                check(body.available() == 0)
                if (command == 47) launched = null
                if (rejectControl) byteArrayOf(16, 22) + field(4) else field(4)
            }
            26 -> { screensStarted++; field(4) }
            27 -> { screensStopped++; field(4) }
            else -> error("Unexpected request $command")
        }
        reply(id, result)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class UsbLinkTest {
    private lateinit var app: Application
    private lateinit var model: DorsalModel
    private val main get() = shadowOf(Looper.getMainLooper())
    private val link = SimulatedUsbLink()
    private val startup = listOf(Query.PING, Query.VERSION, Query.POWER, Query.DEVICE)

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).denyPermissions(BLUETOOTH_CONNECT, BLUETOOTH_SCAN, ACCESS_FINE_LOCATION)
        model = DorsalModel(app)
        model.openCable = { link }
    }

    @After fun tearDown() {
        model.disconnect()
        model.viewModelScope.cancel()
        model.book.close()
        // ChatBook.close queues the final SQLite close behind any pending writes.
        // Finish that work before Robolectric tears down this SDK's native runtime.
        val history = ReflectionHelpers.getField<ExecutorService>(model.book, "io")
        assertTrue("Chat history did not close", history.awaitTermination(15, TimeUnit.SECONDS))
        main.idle()
    }

    private fun connect() {
        model.connectUsb()
        main.idle()
        assertTrue(model.notice, model.online)
        awaitEditor()
    }

    private fun awaitEditor() {
        // Disk-backed preferences and blueprints load on the IO dispatcher.
        repeat(500) {
            main.idle()
            if (model.canSubmit && model.forge.ready && !model.forge.busy) return
            Thread.sleep(5)
        }
        fail("Editor not ready")
    }

    @Test @Config(sdk = [26, 35])
    fun noBluetoothPermissionsNeededForHandshakeAndOptionalReadings() {
        assertFalse(app.mayScan())
        connect()
        assertTrue(model.isUsb)
        assertEquals(startup, link.queries)
        assertEquals(link.device, model.current)
        assertEquals("0.25", model.protocol)
        assertTrue(model.supportsDisplay)
        assertEquals("Momentum mntm-010", model.momentum)
        assertEquals(72, model.readings?.battery)
        assertEquals("Flipper Zero", model.readings?.hardware)
        assertEquals(3, model.report.passedCount)
        assertEquals("USB", model.report.checks[1].name)
        link.battery = 47
        model.refresh()
        main.idle()
        assertEquals(47, model.readings?.battery)
        assertFalse(model.refreshing)
        model.scan()
        model.denied()
        model.connectUsb()
        assertTrue(model.online)
        assertTrue(model.isUsb)
        assertEquals(Remedy.NONE, model.remedy)
        assertEquals(startup + listOf(Query.POWER, Query.DEVICE), link.queries)
        model.disconnect()
        assertTrue(link.closed)
        assertFalse(model.isUsb)
        assertFalse(model.supportsDisplay)
        assertNull(model.current)
        assertNull(model.readings)
        assertNull(model.momentum)
        assertTrue(model.report.checks.isEmpty())
    }

    @Test fun unsupportedPropertiesKeepChatAvailableAndHidePhysicalControls() {
        link.declineReadings = true
        connect()
        assertEquals(1, model.report.warningCount)
        assertNull(model.readings?.battery)
        assertFalse(model.supportsDisplay)
        model.ask("Connection", listOf(Task.LINK))
        main.idle()
        assertTrue(model.messages.single().reply.contains("USB connected"))
    }

    @Test fun deniedPermissionAndBusyPortAllowManualRetry() {
        var requested = 0
        model.requestScan { requested++ }
        assertEquals(1, requested)
        model.openCable = { throw SecurityException("private details") }
        model.connectUsb()
        main.idle()
        model.scanPermissionResult() // Obsolete permission result must not hide the USB failure.
        assertTrue(model.status is ConnectionState.Error)
        assertTrue(model.notice.contains("USB access denied"))
        assertFalse(model.notice.contains("private details"))
        assertEquals(Remedy.NONE, model.remedy)
        assertTrue(model.isUsb)
        model.openCable = { throw LinkError("Close other USB apps.") }
        model.connectUsb()
        main.idleFor(30, TimeUnit.SECONDS)
        assertTrue(model.status is ConnectionState.Error)
        assertEquals("Close other USB apps.", model.notice)
        assertNull(model.current)
        model.openCable = { link }
        connect()
        assertEquals("", model.notice)
        assertEquals(startup, link.queries)
    }

    @Test fun currentBluetoothPermissionResultStillExplainsTheDeniedGrant() {
        var requested = 0
        model.requestScan { requested++ }
        model.requestScan { requested++ }
        assertEquals(1, requested)
        model.scanPermissionResult()
        assertTrue(model.status is ConnectionState.Error)
        assertEquals(Remedy.PERMISSIONS, model.remedy)
        assertFalse(model.isUsb)
        assertTrue(link.writes.isEmpty())
    }

    @Test fun usbErrorCanSwitchBackToBluetoothAndIgnoresRetiredScanResults() {
        val adapter = requireNotNull(app.getSystemService(BluetoothManager::class.java)?.adapter)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT, BLUETOOTH_SCAN)
        model.scan()
        assertTrue(model.scanning)
        val scanner = shadowOf(requireNotNull(adapter.bluetoothLeScanner))
        val old = scanner.scanCallbacks.single()
        connect()
        assertTrue(scanner.scanCallbacks.isEmpty())
        old.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        main.idleFor(16, TimeUnit.SECONDS)
        assertTrue(model.online)
        link.detach()
        main.idle()
        assertTrue(model.isUsb)
        assertTrue(model.status is ConnectionState.Error)
        model.scan()
        assertFalse(model.isUsb)
        assertTrue(model.scanning)
    }

    @Test fun cancellingPermissionDisposesALateHandleWithoutReplacingANewSession() {
        var opens = 0
        lateinit var late: Continuation<UsbLink>
        model.openCable = {
            opens++
            suspendCoroutine { late = it }
        }
        model.connectUsb()
        model.connectUsb()
        main.idle()
        assertEquals(1, opens)
        assertTrue(model.connecting)
        model.denied() // Delayed permission result from Bluetooth.
        assertTrue(model.connecting)
        model.disconnect()
        assertFalse(model.isUsb)
        assertEquals(ConnectionState.Disconnected, model.status)
        model.openCable = { link }
        connect()
        val expired = SimulatedUsbLink("usb:expired")
        late.resume(expired)
        main.idle()
        assertTrue(expired.closed)
        assertTrue(expired.writes.isEmpty())
        assertTrue(model.online)
        assertEquals(link.device, model.current)
        assertFalse(link.closed)
    }

    @Test fun missingHandshakeReplyNeverPublishesConnectedOrAutomaticallyReopens() {
        link.ignoreQuery = Query.PING
        model.connectUsb()
        main.idle()
        assertTrue(model.connecting)
        assertFalse(model.live)
        main.idleFor(45, TimeUnit.SECONDS)
        assertEquals(listOf(Query.PING), link.queries)
        assertTrue(link.closed)
        assertTrue(model.status is ConnectionState.Error)
        assertTrue(model.isUsb)
        assertNull(model.readings)
        assertNull(model.current)
        assertEquals("", model.protocol)
    }

    @Test fun cancellingTheHandshakePreservesDraftAndDisposesTheReader() {
        model.draft = "Unsent"
        link.ignoreQuery = Query.DEVICE
        model.connectUsb()
        main.idle()
        assertTrue(model.connecting)
        assertEquals(startup, link.queries)
        assertEquals("", model.protocol)
        assertEquals("", model.book.deviceToken)
        model.disconnect()
        main.idleFor(30, TimeUnit.SECONDS)
        assertTrue(link.closed)
        assertEquals(ConnectionState.Disconnected, model.status)
        assertEquals("Unsent", model.draft)
        assertFalse(model.isUsb)
        assertNull(model.current)
    }

    @Test fun usbServesHealthReportAndInstalledAppLaunchThroughTheSharedSession() {
        connect()
        model.ask("Health check", listOf(Task.SUMMARY))
        main.idle()
        val answer = requireNotNull(model.health).reply
        assertTrue(answer.contains("USB connected"))
        assertTrue(answer.contains("Battery 72%"))
        assertTrue(answer.contains("Momentum mntm-010"))
        assertFalse(answer.contains("Bluetooth"))
        model.ask("Save report", listOf(Task.SAVE_REPORT))
        main.idle()
        assertTrue(link.files.values.single().decodeToString().contains("USB connected"))
        val appPath = CatalogApp.CLOCK.path(0)
        link.files[appPath] = byteArrayOf(1)
        model.ask("Open Clock")
        main.idle()
        assertNull(link.launched)
        val proposal = requireNotNull(model.actionProposal)
        model.approveAction(proposal)
        model.approveAction(proposal)
        main.idle()
        assertEquals(1, link.commands.count { it == 16 })
        assertEquals(appPath, link.launched)
        assertTrue(model.messages.last().reply.contains("Opened Clock"))
    }

    private fun review(command: String): ActionProposal {
        model.ask(command)
        main.idle()
        return requireNotNull(model.actionProposal) { model.messages.last().reply }
    }

    @Test fun expiredReplacedChangedOrDisconnectedApprovalDoesNotLaunch() {
        connect()
        val path = CatalogApp.CLOCK.path(0)
        link.files[path] = byteArrayOf(1)
        val expired = review("Open Clock")
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(30))
        model.approveAction(expired)
        main.idle()
        val replaced = review("Open Clock")
        val current = review("Open Clock")
        model.approveAction(replaced)
        main.idle()
        assertSame(current, model.actionProposal)
        link.files[path] = byteArrayOf(1, 2)
        model.approveAction(current)
        main.idle()
        val disconnected = review("Open Clock")
        link.detach()
        main.idle()
        model.approveAction(disconnected)
        main.idle()
        assertNull(link.launched)
    }

    @Test fun approvedInfraredControlsUseOnlyTheExactRpcKeysAndTags() {
        connect()
        link.files[CatalogApp.IR_REMOTE.path(1)] = byteArrayOf(1)
        model.approveAction(review("Open IR Remote"))
        main.idle()
        val commands = listOf("Press IR Remote volume up", "Release IR Remote", "Tap IR Remote volume down", "Exit IR Remote")
        for ((index, command) in commands.withIndex()) {
            val approval = review(command)
            assertEquals(index, link.controls.size)
            link.rejectControl = index == 2
            model.approveAction(approval)
            main.idle()
            if (link.rejectControl) assertTrue(model.messages.last().reply.contains("status 22"))
        }
        assertEquals(listOf(49 to "Vol_up", 50 to "", 75 to "Vol_dn", 47 to ""), link.controls)
        assertFalse(23 in link.commands)
        model.ask("Release IR Remote")
        main.idle()
        assertNull(model.actionProposal)
    }

    @Test fun fallbackOrUnconfirmedInfraredLaunchDoesNotEnableButtons() {
        connect()
        link.confirmStart = false
        for (variant in 0..1) {
            link.files[CatalogApp.IR_REMOTE.path(variant)] = byteArrayOf(1)
            model.approveAction(review("Open IR Remote"))
            main.idle()
            assertEquals(CatalogApp.IR_REMOTE.path(variant), link.launched)
            model.ask("Tap IR Remote volume up")
            main.idle()
            assertNull(model.actionProposal)
            assertTrue(link.controls.isEmpty())
        }
    }

    @Test fun reviewedNfcEmulationLoadsTheExactSavedCardOnce() {
        connect()
        val draft = ForgeDraft("Lobby", ForgeType.NFC, content = "Test card")
        val file = draft.compile()
        link.files[NfcApp.path(0)] = byteArrayOf(1)
        link.files[file.path] = file.text.encodeToByteArray()
        model.forge.open(draft)
        model.emulateBlueprint()
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
        val review = requireNotNull(model.forge.review)
        assertTrue(review.emulate)
        assertEquals(file.path, review.file.path)
        assertEquals(file.text, review.file.text)
        model.confirmBlueprint(review)
        model.confirmBlueprint(review)
        main.idle()
        assertEquals(NfcApp.path(0), link.launched)
        assertEquals(listOf(file.path), link.loads)
        assertTrue(model.forge.message.contains("physical readback was not verified"))
        assertTrue(model.forge.nfcEmulation)
        model.stopForgeEmulation()
        main.idle()
        assertFalse(model.forge.nfcEmulation)
        assertNull(link.launched)
        assertEquals("Stopped NFC emulation.", model.forge.message)
    }

    @Test fun staleOrDeniedNfcReviewNeverStartsOrLoadsCard() {
        connect()
        val draft = ForgeDraft("Lobby", ForgeType.NFC, content = "Test card")
        val file = draft.compile()
        link.files[NfcApp.path(0)] = byteArrayOf(1)
        link.files[file.path] = file.text.encodeToByteArray()
        model.forge.open(draft)
        model.emulateBlueprint()
        val stale = requireNotNull(model.forge.review)
        model.forge.edit(draft.copy(content = "Different card"))
        model.confirmBlueprint(stale)
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
        model.forge.edit(draft)
        model.emulateBlueprint()
        val denied = requireNotNull(model.forge.review)
        model.forge.cancelReview(denied)
        model.confirmBlueprint(denied)
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
    }

    @Test fun unconfirmedNfcStartDoesNotLoadTheCard() {
        connect()
        val draft = ForgeDraft("Lobby", ForgeType.NFC, content = "Test card")
        val file = draft.compile()
        link.files[NfcApp.path(0)] = byteArrayOf(1)
        link.files[file.path] = file.text.encodeToByteArray()
        link.confirmStart = false
        model.forge.open(draft)
        model.emulateBlueprint()
        val review = requireNotNull(model.forge.review)
        model.confirmBlueprint(review)
        main.idle()
        assertTrue(link.loads.isEmpty())
        assertTrue(model.forge.error.contains("APP_STARTED was not confirmed"))
    }

    @Test fun reviewedIrEmulationLoadsSavedRemoteAndAllowsApprovedButtonThenStops() {
        connect()
        val draft = ForgeDraft("Lounge", ForgeType.REMOTE,
            buttons = listOf("Volume up", "Volume down"))
        val file = draft.compile()
        link.files[CatalogApp.IR_REMOTE.path(1)] = byteArrayOf(1)
        link.files[file.path] = file.text.encodeToByteArray()
        model.forge.open(draft)
        model.emulateBlueprint()
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
        val review = requireNotNull(model.forge.review)
        assertTrue(review.emulate)
        assertEquals(file.path, review.file.path)
        model.confirmBlueprint(review)
        main.idle()
        assertEquals(CatalogApp.IR_REMOTE.path(1), link.launched)
        assertEquals(listOf(file.path), link.loads)
        assertTrue(model.forge.irEmulation)
        assertTrue(model.forge.message.contains("No infrared was transmitted"))
        model.ask("Press IR Remote volume up")
        main.idle()
        val press = requireNotNull(model.actionProposal)
        model.approveAction(press)
        main.idle()
        assertEquals(49 to "Vol_up", link.controls.last())
        model.stopForgeEmulation()
        main.idle()
        assertFalse(model.forge.irEmulation)
        assertNull(link.launched)
        assertEquals("Stopped Infrared remote.", model.forge.message)
    }

    @Test fun irEmulationRejectsMissingOrDifferentSavedRemoteBeforeStartingApp() {
        connect()
        val draft = ForgeDraft("Lounge", ForgeType.REMOTE,
            buttons = listOf("Volume up", "Volume down"))
        val file = draft.compile()
        link.files[CatalogApp.IR_REMOTE.path(1)] = byteArrayOf(1)
        model.forge.open(draft)
        model.emulateBlueprint()
        model.confirmBlueprint(requireNotNull(model.forge.review))
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
        assertTrue(model.forge.error.contains("Save this IR remote on your Flipper first"))
        link.files[file.path] = ByteArray(file.size) { 'A'.code.toByte() }
        model.forge.open(draft)
        model.emulateBlueprint()
        model.confirmBlueprint(requireNotNull(model.forge.review))
        main.idle()
        assertNull(link.launched)
        assertTrue(link.loads.isEmpty())
        assertTrue(model.forge.error.contains("differs from this blueprint"))
    }

    @Test fun allDeviceChecksAndUtilitiesUseTheSameUsbSession() {
        connect()
        model.ask("All readings", Task.checks)
        main.idle()
        assertEquals(Query.entries.toSet(), link.queries.toSet())
        val answer = model.messages.single().reply
        assertTrue(answer.contains("Voltage 3920 mV"))
        assertTrue(answer.contains("Screen unlocked"))
        assertTrue(answer.contains("App loader idle"))
        assertTrue(answer.contains("RPC 0.25"))
        model.ask("Utilities", listOf(Task.FIND_FLIPPER, Task.SYNC_CLOCK))
        main.idle()
        val result = model.messages.last().reply
        assertTrue(result.contains("accepted the locator alert"))
        assertTrue(result.contains("Clock synced and verified"))
    }

    @Test fun conversationalActionRequiresOneShotApprovalBeforeRunning() {
        connect()
        val before = link.commands.size
        model.ask("I think my Flipper clock is wrong")
        main.idle()
        val proposal = requireNotNull(model.actionProposal)
        assertEquals(Task.SYNC_CLOCK, proposal.task)
        assertTrue(model.messages.isEmpty())
        assertEquals(before, link.commands.size)
        model.approveAction(proposal)
        model.approveAction(proposal)
        main.idle()
        assertNull(model.actionProposal)
        val exchange = model.messages.single()
        assertEquals("I think my Flipper clock is wrong", exchange.prompt)
        assertTrue(exchange.reply.contains("Clock synced and verified"))
        assertEquals(listOf(Task.SYNC_CLOCK), exchange.tasks)
        assertEquals(1, link.commands.drop(before).count { it == 37 })
        assertTrue(model.canSubmit)
    }

    @Test fun deniedOrContextChangedActionProposalsNeverRun() {
        connect()
        val before = link.commands.size
        model.ask("Ring my phone")
        main.idle()
        val denied = requireNotNull(model.actionProposal)
        model.denyAction(denied)
        assertTrue(model.messages.single().reply.contains("Cancelled. Nothing ran."))
        assertEquals(before, link.commands.size)
        model.ask("Locate my Flipper")
        main.idle()
        val stale = requireNotNull(model.actionProposal)
        model.settingsDraft = AgentSettings(Provider.OFFLINE)
        assertNull(model.actionProposal)
        model.approveAction(stale)
        model.settingsDraft = null
        main.idle()
        assertEquals(before, link.commands.size)
        model.ask("Ring my phone")
        main.idle()
        val disconnected = requireNotNull(model.actionProposal)
        link.detach()
        main.idle()
        assertNull(model.actionProposal)
        model.approveAction(disconnected)
        main.idle()
        assertEquals(before, link.commands.size)
    }

    @Test fun staleForgeReviewsNeverSubmitEvenAfterRestoringTheSameValues() {
        connect()
        val draft = ForgeDraft("Poster", ForgeType.QR, content = "Welcome")
        model.forge.open(draft)
        val before = link.writes.size
        fun review(): ForgeStudio.Review {
            model.sendBlueprint()
            return requireNotNull(model.forge.review)
        }
        val edited = review()
        model.forge.revise("set text to Changed", model.settings)
        assertNull(model.forge.review)
        model.forge.edit(draft)
        model.confirmBlueprint(edited)
        val replaced = review()
        model.forge.open(draft)
        model.confirmBlueprint(replaced)
        val settings = review()
        model.settingsDraft = model.settings
        model.settingsDraft = null
        model.confirmBlueprint(settings)
        val context = review()
        model.clear()
        model.confirmBlueprint(context)
        val disconnected = review()
        main.idle()
        assertEquals(before, link.writes.size)
        link.detach()
        main.idle()
        assertNull(model.forge.review)
        val fresh = SimulatedUsbLink()
        model.openCable = { fresh }
        connect()
        val next = review()
        model.confirmBlueprint(disconnected)
        main.idle()
        assertSame(next, model.forge.review)
        assertTrue(fresh.files.isEmpty())
    }

    @Test fun allForgeTemplatesCanBeSentAndVerifiedOverUsb() {
        connect()
        val drafts = listOf(
            ForgeDraft("Remote", profile = TvProfile.LG),
            ForgeDraft("Welcome", ForgeType.QR, content = "Welcome"),
            ForgeDraft("Note", ForgeType.NFC, content = "See you there")
        )
        for (draft in drafts) {
            val file = draft.compile()
            model.forge.open(draft)
            val before = link.writes.size
            model.sendBlueprint()
            main.idle()
            assertEquals(before, link.writes.size)
            val review = requireNotNull(model.forge.review)
            model.confirmBlueprint(review)
            model.confirmBlueprint(review)
            main.idle()
            val after = link.writes.size
            model.confirmBlueprint(review)
            main.idle()
            assertEquals(after, link.writes.size)
            assertTrue(model.forge.error, model.forge.error.isEmpty())
            assertEquals("Verified on your Flipper. " + file.path, model.forge.message)
            assertArrayEquals(file.text.encodeToByteArray(), link.files[file.path])
            assertTrue(model.canSubmit)
        }
        assertEquals(3, link.files.size)
        assertTrue(link.writes.all { it.size in 1..64 })
    }

    @Test fun badUsbStorageRequiresReviewAndNeverExecutes() {
        connect()
        val script = "REM test\n" + "STRING ${"A".repeat(40)}\n".repeat(20) + "ENTER"
        val expected = ForgeFile.createBadUsb("Test", script)
        model.forge.openBadUsb()
        model.forge.editBadUsb(BadUsbDraft("Test", script))
        val beforeWrites = link.writes.size
        val beforeCommands = link.commands.size
        model.sendBadUsb()
        main.idle()
        assertEquals(beforeWrites, link.writes.size)
        val review = requireNotNull(model.forge.review)
        assertTrue(review.badUsb)
        assertEquals(expected.path, review.file.path)
        model.confirmBlueprint(review)
        model.confirmBlueprint(review)
        main.idle()
        assertTrue(model.forge.error, model.forge.error.isEmpty())
        assertArrayEquals(script.encodeToByteArray(), link.files[expected.path])
        assertTrue(model.forge.message.contains("Saved and verified"))
        assertTrue(model.forge.message.contains("did not run"))
        assertEquals(BadUsbDraft(), model.forge.badUsbDraft)
        assertNull(link.launched)
        assertEquals(0, link.screensStarted)
        val used = link.commands.drop(beforeCommands)
        assertTrue(used.toString(), used.all { it in setOf(5, 28, 24, 13, 11, 14) })
        assertTrue(11 in used)
        assertEquals(expected.path, review.file.path)
    }

    @Test fun staleBadUsbReviewsNeverSubmitAfterEditsSettingsContextOrReconnect() {
        connect()
        val script = "REM test\nGUI r\nSTRING hello\nENTER"
        model.forge.openBadUsb()
        model.forge.editBadUsb(BadUsbDraft("Test", script))
        val before = link.writes.size
        fun review(): ForgeStudio.Review {
            model.sendBadUsb()
            return requireNotNull(model.forge.review)
        }
        val edited = review()
        model.forge.editBadUsb(BadUsbDraft("Test", script + "\nREM changed"))
        model.confirmBlueprint(edited)
        val replaced = review()
        model.forge.openBadUsb()
        model.forge.editBadUsb(BadUsbDraft("Test", script))
        model.confirmBlueprint(replaced)
        val settings = review()
        model.settingsDraft = model.settings
        model.settingsDraft = null
        model.confirmBlueprint(settings)
        val context = review()
        model.clear()
        model.confirmBlueprint(context)
        val disconnected = review()
        main.idle()
        assertEquals(before, link.writes.size)
        link.detach()
        main.idle()
        assertNull(model.forge.review)
        val fresh = SimulatedUsbLink()
        model.openCable = { fresh }
        connect()
        val next = review()
        model.confirmBlueprint(disconnected)
        main.idle()
        assertSame(next, model.forge.review)
        assertTrue(fresh.files.isEmpty())
    }

    @Test fun unplugDuringBadUsbWriteNeverReplaysTheScriptAfterReconnect() {
        connect()
        link.holdWriteAck = true
        val script = "REM test\nGUI r\nSTRING hello\nENTER"
        model.forge.openBadUsb()
        model.forge.editBadUsb(BadUsbDraft("Test", script))
        model.sendBadUsb()
        model.confirmBlueprint(requireNotNull(model.forge.review))
        main.idle()
        assertTrue(model.forge.sending)
        val path = ForgeFile.createBadUsb("Test", script).path
        assertTrue(link.files.containsKey(path))
        link.detach()
        main.idleFor(40, TimeUnit.SECONDS)
        assertTrue(model.status is ConnectionState.Error)
        assertFalse(model.forge.sending)
        assertTrue(model.forge.error.contains("Check"))
        val fresh = SimulatedUsbLink()
        model.openCable = { fresh }
        connect()
        assertTrue(fresh.files.isEmpty())
        assertEquals(script, model.forge.badUsbDraft?.script)
    }

    @Test @Config(sdk = [26, 35])
    fun switchingDevicesKeepsPhoneStatusButClearsThePreviousVerification() {
        connect()
        assertEquals(link.device, model.current)
        val draft = ForgeDraft("Welcome", ForgeType.QR, content = "Hello")
        model.forge.open(draft)
        model.forge.save(model.settings)
        awaitEditor()
        link.detach()
        main.idle()
        assertEquals("Saved on this phone.", model.forge.message)
        val second = SimulatedUsbLink("usb:second")
        model.openCable = { second }
        connect()
        assertEquals(second.device, model.current)
        model.sendBlueprint()
        model.confirmBlueprint(requireNotNull(model.forge.review))
        main.idle()
        assertEquals("Verified on your Flipper. " + draft.compile().path, model.forge.message)
        second.detach()
        main.idle()
        val third = SimulatedUsbLink("usb:third")
        model.openCable = { third }
        connect()
        assertEquals(third.device, model.current)
        assertEquals(draft, model.forge.draft)
        assertTrue(model.forge.message.isEmpty())
        assertTrue(third.files.isEmpty())
    }

    @Test fun unplugDuringWriteNeverReplaysTheFileAfterReconnect() {
        connect()
        link.holdWriteAck = true
        val draft = ForgeDraft("Poster", ForgeType.QR, content = "Welcome")
        model.forge.open(draft)
        model.sendBlueprint()
        model.confirmBlueprint(requireNotNull(model.forge.review))
        main.idle()
        assertTrue(model.forge.sending)
        assertTrue(link.files.containsKey(draft.compile().path))
        link.detach()
        main.idleFor(40, TimeUnit.SECONDS)
        assertTrue(model.status is ConnectionState.Error)
        assertTrue(model.isUsb)
        assertTrue(model.notice.contains("USB"))
        assertFalse(model.forge.sending)
        assertTrue(model.forge.error.contains("Check"))
        assertNull(model.readings)
        assertNull(model.current)
        val fresh = SimulatedUsbLink()
        model.openCable = { fresh }
        connect()
        assertTrue(fresh.files.isEmpty())
        assertEquals(startup, fresh.queries)
        assertEquals(draft, model.forge.draft)
        assertTrue(model.forge.message.isEmpty())
    }

    @Test fun pinnedForgeBlueprintCanBeReviewedAndSentUsingTheFlipperKeys() {
        connect()
        val draft = ForgeDraft("Sticker", ForgeType.QR, content = "Good morning")
        val file = draft.compile()
        model.forge.open(draft)
        model.forge.save(model.settings)
        awaitEditor()
        model.forge.pin()
        assertEquals(draft, model.forge.pinned?.draft)
        model.startDisplay()
        main.idle()
        assertEquals(ControlGuide.FILE_MENU, model.screenGuide)
        link.key(Key.OK)
        main.idle()
        assertEquals(ControlGuide.FILE_REVIEW, model.screenGuide)
        assertTrue(link.files.isEmpty())
        link.key(Key.OK)
        main.idle()
        assertEquals(ControlGuide.FILE_RESULT, model.screenGuide)
        assertArrayEquals(file.text.encodeToByteArray(), link.files[file.path])
        assertTrue(model.messages.single().fromDevice)
        assertTrue(model.messages.single().reply.contains("Verified"))
    }

    @Test fun physicalUsbButtonsDriveChecksAndDetachClearsTheDisplay() {
        connect()
        model.startDisplay()
        main.idle()
        assertNotNull(model.screen)
        assertEquals(1, link.screensStarted)
        link.key(Key.OK)
        main.idle()
        val exchange = model.messages.single()
        assertTrue(exchange.fromDevice)
        assertTrue(exchange.reply.contains("USB connected"))
        link.key(Key.BACK)
        main.idle()
        link.key(Key.BACK)
        main.idle()
        assertNull(model.screen)
        assertEquals(1, link.screensStopped)
        model.startDisplay()
        main.idle()
        assertNotNull(model.screen)
        link.detach()
        main.idle()
        assertNull(model.screen)
        assertNull(model.health)
        assertEquals("", model.protocol)
        assertFalse(model.displayBusy)
        assertFalse(model.live)
    }

    private fun configureGuidedSave() {
        connect()
        val config = AgentSettings(Provider.CUSTOM, "fixture", endpoint = "http://127.0.0.1:1/v1")
        model.save(config) {}
        var tries = 0
        while (tries++ < 500 && (model.saving || model.settings.provider != Provider.CUSTOM)) {
            main.idle()
            Thread.sleep(5)
        }
        assertTrue(model.settings.provider == Provider.CUSTOM)
    }

    private fun awaitDisplay() {
        var tries = 0
        while (tries++ < 500 && model.screen == null) {
            main.idle()
            Thread.sleep(5)
        }
        assertNotNull(model.screen)
    }

    private fun awaitLabel(part: String) {
        var tries = 0
        while (tries++ < 1000 && (model.screen == null || !model.screenLabel.contains(part))) {
            main.idle()
            Thread.sleep(5)
        }
        assertNotNull(model.screen)
        assertTrue("Expected screen label containing '$part', got '${model.screenLabel}'",
            model.screenLabel.contains(part))
    }

    private fun awaitIdle() {
        var tries = 0
        while (tries++ < 500 && model.pending != null) {
            main.idle()
            Thread.sleep(5)
        }
        assertNull(model.pending)
    }

    @Test fun guidedSaveBackCancelsWithoutStartingHelperOrWriting() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveNfc else TaskUiPlan.Finish("Nothing written.")
        }
        model.converse("Walk me through saving this card.")
        awaitDisplay()
        assertEquals(ControlGuide.TASK_MENU, model.screenGuide)
        assertNull(link.launched)
        link.key(Key.BACK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("User cancelled saving the card") })
        assertEquals("Nothing written.", model.messages.last().reply)
    }

    @Test fun guidedSaveExplicitChoiceReachesHelperCheckWithoutFakeWrite() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveNfc else TaskUiPlan.Finish("Save unavailable.")
        }
        model.converse("Walk me through saving this card.")
        awaitDisplay()
        assertNull(link.launched)
        link.key(Key.OK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Card save unavailable") })
        assertEquals("Save unavailable.", model.messages.last().reply)
    }

    @Test fun guidedHandshakeBackCancelsWithoutStartingHelperOrWriting() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.CaptureHandshake else TaskUiPlan.Finish("Nothing written.")
        }
        model.converse("Walk me through capturing a reader handshake.")
        awaitDisplay()
        assertEquals(ControlGuide.TASK_MENU, model.screenGuide)
        assertNull(link.launched)
        link.key(Key.BACK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("User cancelled saving the reader handshake") })
        assertEquals("Nothing written.", model.messages.last().reply)
    }

    @Test fun guidedHandshakeExplicitChoiceReachesHelperCheckWithoutFakeCapture() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.CaptureHandshake else TaskUiPlan.Finish("Capture unavailable.")
        }
        model.converse("Walk me through capturing a reader handshake.")
        awaitDisplay()
        assertNull(link.launched)
        link.key(Key.OK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Handshake capture unavailable") })
        assertEquals("Capture unavailable.", model.messages.last().reply)
    }

    @Test fun guidedLfFobBackCancelsWithoutStartingHelperOrWriting() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveLfFob else TaskUiPlan.Finish("Nothing written.")
        }
        model.converse("Walk me through saving a 125 kHz key fob.")
        awaitDisplay()
        assertEquals(ControlGuide.TASK_MENU, model.screenGuide)
        assertNull(link.launched)
        link.key(Key.BACK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("User cancelled saving the 125 kHz fob") })
        assertEquals("Nothing written.", model.messages.last().reply)
    }

    @Test fun guidedLfFobExplicitChoiceReachesHelperCheckWithoutFakeSave() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveLfFob else TaskUiPlan.Finish("Save unavailable.")
        }
        model.converse("Walk me through saving a 125 kHz key fob.")
        awaitDisplay()
        assertNull(link.launched)
        link.key(Key.OK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Fob save unavailable") })
        assertEquals("Save unavailable.", model.messages.last().reply)
    }

    @Test fun guidedLfFobScanReachesHelperCheckWithoutClaimingDetection() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.ScanLfFob else TaskUiPlan.Finish("Scan unavailable.")
        }
        model.converse("Walk me through identifying this 125 kHz fob.")
        awaitIdle()
        assertNull(link.launched)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Fob scan unavailable") })
        assertEquals("Scan unavailable.", model.messages.last().reply)
    }

    @Test fun guidedLfRawBackCancelsWithoutStartingHelperOrWriting() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveLfRaw(false) else TaskUiPlan.Finish("Nothing written.")
        }
        model.converse("Walk me through capturing a raw 125 kHz fob.")
        awaitDisplay()
        assertEquals(ControlGuide.TASK_MENU, model.screenGuide)
        assertNull(link.launched)
        link.key(Key.BACK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("User cancelled the raw 125 kHz capture") })
        assertEquals("Nothing written.", model.messages.last().reply)
    }

    @Test fun guidedLfRawExplicitChoiceReachesHelperCheckWithoutFakeCapture() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveLfRaw(false) else TaskUiPlan.Finish("Capture unavailable.")
        }
        model.converse("Walk me through capturing a raw 125 kHz fob.")
        awaitDisplay()
        assertNull(link.launched)
        link.key(Key.OK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Raw capture unavailable") })
        assertEquals("Capture unavailable.", model.messages.last().reply)
    }

    @Test fun guidedLfRawPskExplicitChoiceReachesHelperCheckWithoutFakeCapture() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (history.isEmpty()) TaskUiPlan.SaveLfRaw(true) else TaskUiPlan.Finish("PSK capture unavailable.")
        }
        model.converse("Walk me through capturing a raw PSK 125 kHz fob.")
        awaitDisplay()
        assertNull(link.launched)
        link.key(Key.OK)
        awaitIdle()
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertTrue(histories[1].any { it.contains("Raw capture unavailable") })
        assertEquals("PSK capture unavailable.", model.messages.last().reply)
    }

    @Test fun guidedMultiStepWorkflowChainsScanCancelledSaveAndHandshakeCheck() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            when (histories.size) {
                1 -> TaskUiPlan.ScanNfc
                2 -> TaskUiPlan.SaveNfc
                3 -> TaskUiPlan.CaptureHandshake
                else -> TaskUiPlan.Finish("Workflow finished.")
            }
        }
        model.converse("Walk me through identifying a card, saving it, then capturing a handshake.")
        awaitLabel("Save this card?")
        assertNull(link.launched)
        // Down selects Cancel, then OK confirms the cancellation without starting the helper.
        link.key(Key.DOWN)
        main.idle()
        link.key(Key.OK)
        awaitLabel("Save handshake?")
        assertNull(link.launched)
        assertTrue(link.files.isEmpty())
        // OK chooses Save; with the helper absent this may reach only the availability check.
        link.key(Key.OK)
        awaitIdle()
        main.idle()
        assertEquals(4, histories.size)
        assertTrue(histories[1].any { it.contains("NFC scan unavailable") })
        assertTrue(histories[2].any { it.contains("User cancelled saving the card") })
        assertTrue(histories[3].any { it.contains("Handshake capture unavailable") })
        assertNull(link.launched)
        assertNull(model.screen)
        assertTrue(link.files.isEmpty())
        assertEquals("Workflow finished.", model.messages.last().reply)
    }

    @Test fun guidedTaskRateLimitAtStartStopsCleanlyWithHintAndNoDisplayLeftBehind() {
        configureGuidedSave()
        var calls = 0
        model.guidedPlanner = { _, _, _, _ ->
            calls++
            throw PlanningFailure("Too many requests. Try again later.")
        }
        model.converse("Walk me through identifying an NFC card.")
        awaitIdle()
        main.idle()
        assertEquals(1, calls)
        assertNull(model.pending)
        assertNull(model.screen)
        assertFalse(model.displayBusy)
        assertTrue(link.files.isEmpty())
        assertTrue(link.screensStopped >= 1)
        assertEquals("Too many requests. Try again later.", model.messages.last().reply)
    }

    @Test fun guidedTaskRateLimitMidwayStopsCleanlyAndRetainsScanFeedback() {
        configureGuidedSave()
        val histories = mutableListOf<List<String>>()
        model.guidedPlanner = { _, history, _, _ ->
            histories += history.toList()
            if (histories.size == 1) TaskUiPlan.ScanNfc
            else throw PlanningFailure("Too many requests. Try again later.")
        }
        model.converse("Walk me through identifying an NFC card.")
        awaitIdle()
        main.idle()
        assertEquals(2, histories.size)
        assertTrue(histories[1].any { it.contains("NFC scan unavailable") })
        assertNull(model.pending)
        assertNull(model.screen)
        assertFalse(model.displayBusy)
        assertTrue(link.files.isEmpty())
        assertTrue(link.screensStopped >= 1)
        assertEquals("Too many requests. Try again later.", model.messages.last().reply)
    }
}
