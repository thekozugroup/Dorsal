package dev.dorsal

import android.Manifest.permission.*
import android.app.Application
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.*
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Build
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.util.Locale
import com.vesper.flipper.ble.ConnectionCheckLevel
import com.vesper.flipper.ble.ConnectionCheckResult
import com.vesper.flipper.ble.ConnectionDiagnosticsReport

private val advertised = (0x3080..0x3083).map { standard(it.toString(16)) }.toSet()
internal val nearbyPermissions get() = if (Build.VERSION.SDK_INT >= 31)
    arrayOf(BLUETOOTH_SCAN, BLUETOOTH_CONNECT) else arrayOf(ACCESS_FINE_LOCATION)

internal fun Context.mayScan() = nearbyPermissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
internal enum class Remedy { NONE, PERMISSIONS, BLUETOOTH, LOCATION }

@android.annotation.SuppressLint("MissingPermission")
internal abstract class LinkModel(private val app: Application) : AndroidViewModel(app) {
    private val adapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter
    private var scanner: BluetoothLeScanner? = null
    private var callback: ScanCallback? = null
    private var timeout: Job? = null
    private var scanPermissionPending = false
    private var session: Job? = null
    private var active: Gatt? = null
    private var cable: Cable? = null
    private val paired = mutableSetOf<String>()
    // Retain the selected transport on failure so Retry opens the same flow.
    var isUsb by mutableStateOf(false)
        private set
    var status by mutableStateOf<ConnectionState>(ConnectionState.Disconnected)
        private set
    var devices by mutableStateOf(listOf<FlipperDevice>())
        private set
    var current by mutableStateOf<FlipperDevice?>(null)
        private set
    var notice by mutableStateOf("")
        private set
    var remedy by mutableStateOf(Remedy.NONE)
        private set
    var readings by mutableStateOf<Readings?>(null)
        private set
    var report by mutableStateOf(ConnectionDiagnosticsReport.idle())
        private set
    var refreshing by mutableStateOf(false)
        private set
    val online get() = status is ConnectionState.Connected
    val connecting get() = status is ConnectionState.Connecting
    val scanning get() = status == ConnectionState.Scanning

    fun isPaired(address: String) = address in paired

    fun requestScan(askPermission: () -> Unit) {
        if (online || connecting || scanning || scanPermissionPending) return
        if (app.mayScan()) return scan()
        scanPermissionPending = true
        askPermission()
    }

    fun scanPermissionResult() {
        // The USB prompt or a manual disconnect supersedes a pending Bluetooth
        // prompt, even when the USB attempt has already ended.
        if (!scanPermissionPending) return
        scanPermissionPending = false
        scan() // Recheck Android's current grant in available().
    }

    fun denied() {
        // A Bluetooth permission result can arrive after a cable has taken over.
        if (isUsb && (connecting || online)) return
        isUsb = false
        val permission = if (Build.VERSION.SDK_INT <= 30) "Location" else "Nearby devices"
        fail("Allow $permission access in Settings to find your Flipper.", Remedy.PERMISSIONS)
    }

    private fun fail(text: String, action: Remedy = Remedy.NONE) {
        stopScan()
        remedy = action
        notice = text
        status = ConnectionState.Error(text)
    }

    private fun available(): BluetoothAdapter? {
        if (!app.mayScan()) { denied(); return null }
        val radio = adapter
        if (radio == null) fail("Bluetooth Low Energy is unavailable on this phone.")
        else if (!radio.isEnabled) fail("Turn on Bluetooth and try again.", Remedy.BLUETOOTH)
        else return radio
        return null
    }

    fun scan() {
        if (online || connecting || scanning) return
        scanPermissionPending = false
        isUsb = false
        try {
            val radio = available() ?: return
            if (Build.VERSION.SDK_INT <= 30) {
                val location = app.getSystemService(LocationManager::class.java)
                if (!location.isProviderEnabled("gps") && !location.isProviderEnabled("network")) {
                    fail("Android needs Location turned on to scan for Bluetooth devices.", Remedy.LOCATION)
                    return
                }
            }
            val source = radio.bluetoothLeScanner ?: return fail("Turn on Bluetooth.", Remedy.BLUETOOTH)
            scanner = source
            remedy = Remedy.NONE
            devices = emptyList()
            paired.clear()
            radio.bondedDevices.forEach {
                paired += it.address
                if (looksLikeFlipper(it.name)) remember(it.address, it.name, 0, false)
            }
            status = ConnectionState.Scanning
            notice = "Keep your Flipper nearby with Bluetooth turned on."
            val scan = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    if (this !== callback) return
                    try {
                        val r = result.scanRecord
                        val title = r?.deviceName ?: result.device.name
                        val signature = (r?.serviceUuids.orEmpty() + r?.serviceData.orEmpty().keys)
                            .any { it.uuid == serialService || it.uuid in advertised }
                        if (signature || looksLikeFlipper(title))
                            remember(result.device.address, title, result.rssi, signature)
                    } catch (_: SecurityException) { denied() }
                }

                override fun onScanFailed(code: Int) {
                    if (this === callback) fail("Scan failed ($code). Wait a moment and try again.")
                }
            }
            callback = scan
            source.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan)
            timeout = viewModelScope.launch {
                delay(15000)
                if (callback === scan) {
                    stopScan()
                    if (devices.isEmpty()) notice = "No Flipper found. Close other Flipper apps and scan again."
                }
            }
        } catch (_: SecurityException) { denied() }
          catch (_: IllegalStateException) { fail("Bluetooth is busy. Try again.") }
    }

    private fun looksLikeFlipper(name: String?) =
        name?.trim()?.lowercase(Locale.ROOT)?.let { it.startsWith("flipper") || it.startsWith("f-zero") } ?: false

    private fun remember(address: String, name: String?, rssi: Int, confirmed: Boolean) {
        val list = devices.toMutableList()
        val index = list.indexOfFirst { it.address == address }
        val old = list.getOrNull(index)
        val entry = FlipperDevice(address, name?.filterNot { it.isISOControl() }?.take(40)?.ifBlank { null }
            ?: old?.name ?: "Flipper Zero", rssi, confirmed || old?.isConfirmedFlipper == true)
        if (index >= 0) list[index] = entry else if (list.size < 32) list += entry
        devices = list
    }

    fun stopScan() {
        timeout?.cancel()
        val scan = callback
        callback = null
        if (scan != null) runCatching { scanner?.stopScan(scan) }
        scanner = null
        if (scanning) {
            status = ConnectionState.Disconnected
            notice = ""
        }
    }

    fun connect(item: FlipperDevice) {
        if (connecting || online) return
        scanPermissionPending = false
        isUsb = false
        stopScan()
        val target = try { available()?.getRemoteDevice(item.address) ?: return }
            catch (_: SecurityException) { return denied() }
        current = item
        remedy = Remedy.NONE
        status = ConnectionState.Connecting(item.name)
        session = viewModelScope.launch {
            try {
                if (target.bondState != BluetoothDevice.BOND_BONDED) {
                    paired.remove(item.address)
                    notice = "Enter the PIN from your Flipper in the Android pairing dialog."
                    if (!pair(target)) {
                        if (available() != null)
                            fail("Pairing was cancelled or expired. Try again.", Remedy.BLUETOOTH)
                        return@launch
                    }
                }
                paired += item.address
                var attempts = 0
                var last = "Connection failed"
                var requestLargerMtu = true
                while (isActive) {
                    if (attempts > 0) {
                        notice = "Reconnecting · attempt $attempts of 3"
                        delay(1000L shl (attempts - 1))
                        if (!stillPaired(target)) return@launch
                    } else notice = "Checking the Flipper connection…"
                    val link = Gatt(requestLargerMtu)
                    active = link
                    val start = android.os.SystemClock.elapsedRealtime()
                    try {
                        link.open(app, target)
                        if (!stillPaired(target)) return@launch
                        readings = link.readings()
                        onReady(link)
                        if (!stillPaired(target)) return@launch
                        val end = android.os.SystemClock.elapsedRealtime()
                        updateReport(start, end)
                        notice = ""
                        status = ConnectionState.Connected(item.name)
                        last = link.closed.await()
                        if (android.os.SystemClock.elapsedRealtime() - end > 30000) attempts = 0
                    } catch (_: TimeoutCancellationException) {
                        last = "Flipper didn’t answer"
                    } catch (_: PairingError) {
                        return@launch fail("Pairing is out of date. Forget the pairing on both devices and pair again.", Remedy.BLUETOOTH)
                    } catch (e: LinkError) {
                        last = e.message ?: "Bluetooth link lost"
                    } finally {
                        // Some Android stacks omit a second MTU callback. Use the default
                        // 20-byte payload on the next fresh connection in this session.
                        if (link.mtuTimedOut) requestLargerMtu = false
                        if (active === link) {
                            active = null
                            resetLive()
                        }
                        link.close()
                    }
                    ensureActive()
                    if (!stillPaired(target)) return@launch
                    if (++attempts > 3) break
                    status = ConnectionState.Connecting(item.name)
                }
                fail("$last. Close other Flipper apps and try again.")
            } catch (_: SecurityException) { denied() }
              catch (e: CancellationException) { throw e }
              catch (_: Exception) { fail("Check Bluetooth and the pairing on your Flipper, then try again.") }
        }
    }

    // The USB implementation and RPC codec belong to the Dorsal flavor. Both links
    // use the same session slot, UI states and teardown, including on ViewModel clear.
    protected class Cable(
        val device: FlipperDevice,
        val prepare: suspend () -> Readings,
        val read: suspend () -> Readings,
        val awaitClosed: suspend () -> String,
        val close: () -> Unit
    )

    protected fun connectCable(open: suspend () -> Cable) {
        if (online || connecting) return
        scanPermissionPending = false
        stopScan()
        devices = emptyList()
        current = null
        remedy = Remedy.NONE
        isUsb = true
        notice = "Allow USB access to your Flipper when Android asks."
        status = ConnectionState.Connecting("Flipper Zero")
        // Assign the owner before opening. A denied request or missing cable can
        // finish immediately, and a late result must never replace a newer session.
        val owner = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var opened: Cable? = null
            val reason = try {
                val link = open()
                opened = link
                ensureActive()
                cable = link
                current = link.device
                notice = "Checking the USB connection…"
                val start = android.os.SystemClock.elapsedRealtime()
                val snapshot = link.prepare()
                ensureActive()
                readings = snapshot
                updateReport(start, android.os.SystemClock.elapsedRealtime())
                notice = ""
                status = ConnectionState.Connected(link.device.name)
                link.awaitClosed()
            } catch (_: TimeoutCancellationException) {
                "USB timed out. Check the data cable and unlock your Flipper."
            } catch (_: CancellationException) {
                ensureActive()
                "USB access cancelled. Try connecting again."
            } catch (_: SecurityException) {
                "USB access denied. Reconnect and allow access in Android."
            } catch (error: LinkError) {
                when (val hint = error.message) {
                    "Device timed out" -> "USB timed out. Check the data cable and unlock your Flipper."
                    "Link closed", null -> "USB disconnected. Check the cable."
                    else -> hint
                }
            } catch (_: Exception) {
                "Couldn’t connect over USB. Close other Flipper apps and check the data cable."
            } finally {
                // Closing must also release a device returned by an obsolete prompt.
                if (session === coroutineContext.job) {
                    cable = null
                    if (opened != null) resetLive()
                    current = null
                }
                opened?.let { it.close() }
            }
            if (session === coroutineContext.job && isActive) {
                session = null
                fail(reason)
            }
        }
        session = owner
        owner.start()
    }

    @Suppress("DEPRECATION")
    private suspend fun pair(target: BluetoothDevice): Boolean {
        val done = CompletableDeferred<Boolean>()
        val events = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                if (device != target) return
                when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)) {
                    BluetoothDevice.BOND_NONE -> done.complete(false)
                    BluetoothDevice.BOND_BONDED -> done.complete(true)
                }
            }
        }
        val filter = IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
        // The Bluetooth stack broadcasts this protected action from its own system UID.
        if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(events, filter, Context.RECEIVER_EXPORTED)
        else app.registerReceiver(events, filter)
        try {
            when (target.bondState) {
                BluetoothDevice.BOND_BONDED -> return true
                BluetoothDevice.BOND_NONE -> if (!target.createBond()) return false
            }
            return withTimeoutOrNull(45000) { done.await() } == true &&
                target.bondState == BluetoothDevice.BOND_BONDED
        } finally {
            app.unregisterReceiver(events)
        }
    }

    private fun updateReport(start: Long, end: Long) {
        report = ConnectionDiagnosticsReport(start, end, listOf(
            if (isUsb) ConnectionCheckResult("USB access", ConnectionCheckLevel.PASS, "Allowed")
                else ConnectionCheckResult("Pairing", ConnectionCheckLevel.PASS, "Paired"),
            if (isUsb) ConnectionCheckResult("USB", ConnectionCheckLevel.PASS, "Flipper responded", end - start)
                else ConnectionCheckResult("Bluetooth", ConnectionCheckLevel.PASS, "Service discovered", end - start),
            ConnectionCheckResult("Battery", if (readings?.battery == null) ConnectionCheckLevel.WARN else ConnectionCheckLevel.PASS,
                readings?.battery?.let { "$it%" } ?: "Unavailable")
        ))
    }

    /** A bond can disappear during discovery, a live connection or the retry delay. */
    private fun stillPaired(target: BluetoothDevice): Boolean {
        if (available() == null) return false
        if (target.bondState == BluetoothDevice.BOND_BONDED) return true
        paired.remove(target.address)
        fail("Pair your Flipper again.", Remedy.BLUETOOTH)
        return false
    }

    protected open suspend fun onReady(link: Gatt) {}
    protected open fun onLost() {}

    fun refresh() {
        val link = active
        val usb = cable
        if (link == null && usb == null) return
        if (!online || refreshing) return
        fun currentLink() = link === active && usb === cable
        refreshing = true
        viewModelScope.launch {
            try {
                val start = android.os.SystemClock.elapsedRealtime()
                val refreshed = if (usb != null) usb.read() else requireNotNull(link).readings()
                if (currentLink()) {
                    readings = refreshed
                    updateReport(start, android.os.SystemClock.elapsedRealtime())
                }
            } catch (_: Exception) {
                if (currentLink()) {
                    if (usb != null) usb.close() else link?.close("Refresh interrupted")
                }
            } finally { if (currentLink()) refreshing = false }
        }
    }

    private fun resetLive() {
        readings = null
        refreshing = false
        report = ConnectionDiagnosticsReport.idle()
        onLost()
    }

    fun disconnect() {
        scanPermissionPending = false
        stopScan()
        // Cancelling on Main can enter the session's finally block synchronously. Detach
        // first so a manual stop delivers onLost exactly once.
        val old = active
        val oldCable = cable
        active = null
        cable = null
        val oldSession = session
        session = null
        oldSession?.cancel()
        // Native reads and writes can still be completing when the job is cancelled.
        // Closing is idempotent, and asks the USB reader to release its handle now.
        oldCable?.let { it.close() }
        old?.close()
        resetLive()
        isUsb = false
        status = ConnectionState.Disconnected
        notice = ""
        current = null
        remedy = Remedy.NONE
    }

    override fun onCleared() { disconnect() }
}
