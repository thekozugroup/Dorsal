package dev.dorsal

import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/** Speaks framed PB_Main requests and replies without sharing the production codec. */
class NfcTransportTest {
    private val card = ForgeDraft("Synthetic", ForgeType.NFC, content = "test").compile()

    private inner class Port(
        val appSize: Long = 257012,
        val busy: Boolean = false,
        val startStatus: Int = 0,
        val loadStatus: Int = 0,
        val exitStatus: Int = 0,
        val savedSize: Long? = card.size.toLong(),
        val checksum: String = md5(card.text),
    ) : SerialPort {
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        private var partial = byteArrayOf()
        val requests = mutableListOf<ByteArray>()
        val commands = mutableListOf<Int>()
        val startSeen = CompletableDeferred<Unit>()
        var aborted: String? = null
        override val chunkSize = 243
        override val usesCredits = false
        override suspend fun start() = 0
        override suspend fun next(): Packet = incoming.receive()
        override fun abort(reason: String) { aborted = reason }

        fun event(bytes: ByteArray) { check(incoming.trySend(Packet.Data(bytes)).isSuccess) }

        override suspend fun send(bytes: ByteArray) {
            partial += bytes
            val first = partial[0].toInt() and 255
            val prefix = if (first < 128) 1 else 2
            val bodySize = if (prefix == 1) first else (first and 127) + 128 * (partial[1].toInt() and 255)
            if (partial.size < prefix + bodySize) return
            assertEquals(prefix + bodySize, partial.size)
            val frame = partial
            partial = byteArrayOf()
            val body = Reader(frame.copyOfRange(prefix, frame.size))
            assertEquals(8, body.varint())
            val id = body.varint()
            var key = body.varint()
            if (key == 24) {
                assertEquals(1, body.varint())
                key = body.varint()
            }
            val tag = key ushr 3
            requests += frame
            commands += tag
            when (id) {
                1 -> event(PB.reply(1, PB.field(6, ByteArray(0))))
                2 -> {
                    assertEquals(24, tag)
                    body.varint() // nested storage request length
                    assertEquals(card.path, body.string(1))
                    if (savedSize == null || savedSize <= 0)
                        event(PB.reply(2, PB.integer(2, 7), PB.field(4, ByteArray(0))))
                    else event(PB.reply(2, PB.field(25, PB.field(1, PB.integer(3, savedSize.toInt())))))
                }
                3 -> {
                    assertEquals(14, tag)
                    body.varint()
                    assertEquals(card.path, body.string(1))
                    event(PB.reply(3, PB.field(15, PB.field(1, checksum.encodeToByteArray()))))
                }
                4 -> {
                    assertEquals(24, tag)
                    body.varint()
                    assertEquals(NfcApp.path(0), body.string(1))
                    event(PB.reply(4, PB.field(25, PB.field(1, PB.integer(3, appSize.toInt())))))
                }
                5 -> {
                    assertEquals(17, tag)
                    body.varint() // empty AppLockStatusRequest
                    event(PB.reply(5, PB.field(18, if (busy) PB.integer(1, 1) else ByteArray(0))))
                }
                6 -> {
                    assertEquals(16, tag)
                    body.varint() // nested AppStartRequest length
                    assertEquals(NfcApp.path(0), body.string(1))
                    assertEquals("RPC", body.string(2))
                    event(if (startStatus == 0) PB.reply(6, PB.field(4, ByteArray(0)))
                    else PB.reply(6, PB.integer(2, startStatus), PB.field(4, ByteArray(0))))
                    startSeen.complete(Unit)
                }
                7 -> {
                    assertEquals(48, tag)
                    body.varint() // nested AppLoadFileRequest length
                    assertEquals(card.path, body.string(1))
                    event(if (loadStatus == 0) PB.reply(7, PB.field(4, ByteArray(0)))
                    else PB.reply(7, PB.integer(2, loadStatus), PB.field(4, ByteArray(0))))
                }
                8 -> {
                    assertEquals(47, tag)
                    body.varint() // empty AppExitRequest
                    event(if (exitStatus == 0) PB.reply(8, PB.field(4, ByteArray(0)))
                    else PB.reply(8, PB.integer(2, exitStatus), PB.field(4, ByteArray(0))))
                }
                9 -> {
                    assertEquals(17, tag)
                    body.varint()
                    event(PB.reply(9, PB.field(18, ByteArray(0))))
                }
                else -> error("Unexpected request $id")
            }
        }
    }

    private class Reader(private val data: ByteArray) {
        private var pos = 0
        fun varint(): Int {
            var value = 0
            var shift = 0
            while (true) {
                val next = data[pos++].toInt() and 255
                value = value or ((next and 127) shl shift)
                if (next < 128) return value
                shift += 7
            }
        }
        fun string(field: Int): String {
            assertEquals(field * 8 + 2, varint())
            val bytes = ByteArray(varint())
            data.copyInto(bytes, 0, pos, pos + bytes.size)
            pos += bytes.size
            return bytes.decodeToString()
        }
    }

    private object PB {
        private fun varint(value: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var remaining = value
            while (remaining >= 128) {
                out.write((remaining and 127) or 128)
                remaining = remaining ushr 7
            }
            out.write(remaining)
            return out.toByteArray()
        }
        fun integer(tag: Int, value: Int) = varint(tag shl 3) + varint(value)
        fun field(tag: Int, data: ByteArray) = varint((tag shl 3) or 2) + varint(data.size) + data
        fun reply(id: Int, vararg fields: ByteArray): ByteArray {
            val body = ByteArrayOutputStream()
            body.write(integer(1, id))
            fields.forEach { body.write(it) }
            val bytes = body.toByteArray()
            return varint(bytes.size) + bytes
        }
        fun started() = reply(0, field(58, integer(1, 1)))
        fun stopped() = reply(0, field(58, ByteArray(0)))
    }

    private fun md5(text: String) =
        MessageDigest.getInstance("MD5").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    private fun withRpc(port: Port, block: suspend CoroutineScope.(RpcSession, Port) -> Unit) = runBlocking {
        withTimeout(7_000) {
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                block(rpc, port)
            } finally {
                rpc.dispose()
            }
        }
    }

    private suspend fun CoroutineScope.startAndHold(port: Port, operation: Deferred<String>) {
        port.startSeen.await()
        repeat(4) { yield() }
        // The start acknowledgement is processed; APP_STARTED is deliberately absent.
        assertTrue(port.commands.none { it == 48 })
        assertTrue(!operation.isCompleted)
    }

    private val startPrefix = listOf(5, 24, 14, 24, 17, 16)

    @Test fun exactFramesAndWaitForAppStartedBeforeSingleLoad() = withRpc(Port()) { rpc, port ->
        val operation = async { rpc.emulateNfc(card) { true } }
        startAndHold(port, operation)
        port.event(PB.started())
        assertEquals("Card load acknowledged; physical readback was not verified.", operation.await())
        assertEquals(startPrefix + 48, port.commands)
        assertArrayEquals(Wire.query(1, Query.PING), port.requests[0])
        assertArrayEquals(Wire.forgeStat(2, card), port.requests[1])
        assertArrayEquals(Wire.forgeChecksum(3, card), port.requests[2])
        assertArrayEquals(Wire.appStat(4, NfcApp, 0), port.requests[3])
        assertArrayEquals(Wire.query(5, Query.APP_STATUS), port.requests[4])
        assertArrayEquals(Wire.appStart(6, NfcApp, 0), port.requests[5])
        assertArrayEquals(Wire.appLoadFile(7, card.path), port.requests[6])
        assertNull(port.aborted)
    }

    @Test fun invalidApprovalStopsBeforeAnyDeviceCommand() = withRpc(Port()) { rpc, port ->
        assertEquals("App or approval changed. Nothing ran.", rpc.emulateNfc(card) { false })
        assertEquals(listOf(5), port.commands)
    }

    @Test fun nonNfcFileIsRejectedBeforeAnyDeviceProbe() = withRpc(Port()) { rpc, port ->
        val other = ForgeDraft("Page", ForgeType.QR, content = "hi").compile()
        assertEquals("App or approval changed. Nothing ran.", rpc.emulateNfc(other) { true })
        assertEquals(listOf(5), port.commands)
    }

    @Test fun missingOrDifferentSavedCardStopsBeforeStartingApp() {
        withRpc(Port(savedSize = null)) { rpc, port ->
            assertEquals("Save this NFC card on your Flipper first.", rpc.emulateNfc(card) { true })
            assertEquals(listOf(5, 24), port.commands)
        }
        withRpc(Port(savedSize = card.size.toLong() - 1)) { rpc, port ->
            assertEquals("Save this NFC card on your Flipper first.", rpc.emulateNfc(card) { true })
            assertEquals(listOf(5, 24), port.commands)
        }
        withRpc(Port(checksum = "0".repeat(32))) { rpc, port ->
            assertEquals("The saved NFC card differs from this blueprint. Save a new card first.",
                rpc.emulateNfc(card) { true })
            assertEquals(listOf(5, 24, 14), port.commands)
        }
    }

    @Test fun busyAppStopsBeforeStart() = withRpc(Port(busy = true)) { rpc, port ->
        assertEquals("Close the open Flipper app first.", rpc.emulateNfc(card) { true })
        assertEquals(listOf(5, 24, 14, 24, 17), port.commands)
    }

    @Test fun rejectedStartIsNotRetriedOrFollowedByLoad() = withRpc(Port(startStatus = 16)) { rpc, port ->
        assertEquals("Flipper rejected NFC RPC start (status 16).", rpc.emulateNfc(card) { true })
        assertEquals(startPrefix, port.commands)
    }

    @Test fun stoppedBeforeAppStartedDoesNotLoad() = withRpc(Port()) { rpc, port ->
        val operation = async { rpc.emulateNfc(card) { true } }
        startAndHold(port, operation)
        port.event(PB.stopped())
        assertEquals("NFC RPC started but APP_STARTED was not confirmed. Card was not loaded.", operation.await())
        assertEquals(startPrefix, port.commands)
    }

    @Test fun approvalRevokedAfterStartPreventsLoad() = withRpc(Port()) { rpc, port ->
        var allowed = true
        val operation = async { rpc.emulateNfc(card) { allowed } }
        startAndHold(port, operation)
        allowed = false
        port.event(PB.started())
        assertEquals("App or approval changed. Nothing ran.", operation.await())
        assertTrue(port.commands.none { it == 48 })
    }

    @Test fun rejectedLoadIsReportedAndNotRetried() = withRpc(Port(loadStatus = 22)) { rpc, port ->
        val operation = async { rpc.emulateNfc(card) { true } }
        startAndHold(port, operation)
        port.event(PB.started())
        assertEquals("Flipper rejected NFC card load (status 22).", operation.await())
        assertEquals(startPrefix + 48, port.commands)
        assertNull(port.aborted)
    }

    @Test fun stopEndsTheStartedNfcAppOnceAndIsIdempotent() = withRpc(Port()) { rpc, port ->
        assertEquals("No NFC emulation is running.", rpc.stopNfc())
        assertEquals(listOf(5), port.commands)
        val operation = async { rpc.emulateNfc(card) { true } }
        startAndHold(port, operation)
        port.event(PB.started())
        assertEquals("Card load acknowledged; physical readback was not verified.", operation.await())
        assertEquals("Stopped NFC emulation.", rpc.stopNfc())
        assertEquals(startPrefix + listOf(48, 47, 17), port.commands)
        assertArrayEquals(Wire.appExit(8), port.requests[7])
        assertArrayEquals(Wire.query(9, Query.APP_STATUS), port.requests[8])
        assertEquals("No NFC emulation is running.", rpc.stopNfc())
        assertEquals(startPrefix + listOf(48, 47, 17), port.commands)
        assertNull(port.aborted)
    }

    @Test fun rejectedStopIsReportedWithoutStatusPollingOrExitRetry() = withRpc(Port(exitStatus = 22)) { rpc, port ->
        val operation = async { rpc.emulateNfc(card) { true } }
        startAndHold(port, operation)
        port.event(PB.started())
        assertEquals("Card load acknowledged; physical readback was not verified.", operation.await())
        assertEquals("Flipper rejected stopping NFC emulation (status 22).", rpc.stopNfc())
        assertEquals(startPrefix + listOf(48, 47), port.commands)
        assertEquals("No NFC emulation is running.", rpc.stopNfc())
        assertEquals(startPrefix + listOf(48, 47), port.commands)
        assertNull(port.aborted)
    }
}
