package dev.dorsal.device

import dev.dorsal.DeviceStatus
import dev.dorsal.LinkError
import dev.dorsal.Packet
import dev.dorsal.SerialPort
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class DeviceRpcTest {
    private fun body(block: Writer.() -> Unit) = Writer().apply(block).toByteArray()
    private fun frame(id: Int, block: Writer.() -> Unit): ByteArray {
        val payload = body { number(1, id); block() }
        return body { varint(payload.size); write(payload) }
    }
    private fun stat(id: Int, size: Int = 0) = frame(id) {
        bytes(25, body { bytes(1, body { number(3, size) }) })
    }
    private fun chunk(data: ByteArray, more: Boolean = false) = frame(3) {
        if (more) number(3, 1)
        bytes(10, body { bytes(1, body { bytes(4, data) }) })
    }

    @Test fun skipsUnknownEnvelopeFieldsAcrossFragments() {
        val encoded = frame(1) {
            varint(80 shl 3); repeat(9) { write(255) }; write(1)
            varint((81 shl 3) or 1); write(ByteArray(8))
            bytes(6, byteArrayOf())
            bytes(82, ByteArray(150) { -1 })
            varint((83 shl 3) or 5); write(ByteArray(4))
        }
        val decoder = DeviceDecoder()
        assertEquals(DeviceReplyKind.PING, encoded.flatMap { decoder.feed(byteArrayOf(it)) }.single().kind)
        assertThrows(IllegalArgumentException::class.java) {
            decoder.feed(frame(2) { bytes(4, byteArrayOf()); bytes(6, byteArrayOf()) })
        }
    }

    @Test fun readRequiresFileAndExplicitData() {
        for (bad in listOf(frame(3) { bytes(10, byteArrayOf()) },
            frame(3) { bytes(10, body { bytes(1, byteArrayOf()) }) },
            chunk(byteArrayOf(), true), chunk(ByteArray(513)))) {
            assertThrows(IllegalArgumentException::class.java) { DeviceDecoder().feed(bad) }
        }
        assertArrayEquals(byteArrayOf(), DeviceDecoder().feed(chunk(byteArrayOf())).single().data)
    }

    @Test fun literalPathsOnly() {
        assertEquals("/int", DevicePath.directory("/int"))
        assertEquals("/ext/a b", DevicePath.file("/ext/a b"))
        for (bad in listOf("/ext", "/int", "/ext/../x", "/ext//x", "/ext/%2f", "/ext/x\\y", "/ext/x\u0000", "/ext/" + "é".repeat(128))) {
            assertThrows(IllegalArgumentException::class.java) { DevicePath.file(bad) }
        }
    }

    private class Port(val initialCredits: Int) : SerialPort {
        override var chunkSize = 243
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        var aborted = false
        val writes = mutableListOf<ByteArray>()
        var onSend: suspend (ByteArray) -> Unit = { respond(byteArrayOf(4, 8, 1, 50, 0)) }
        override suspend fun start() = initialCredits
        override suspend fun next() = incoming.receive()
        override suspend fun send(bytes: ByteArray) { writes += bytes; onSend(bytes) }
        override fun abort(reason: String) { aborted = true }
        fun respond(bytes: ByteArray) { check(incoming.trySend(Packet.Data(bytes)).isSuccess) }
    }

    private fun session(initialCredits: Int = 1024, block: suspend CoroutineScope.(Port, DeviceRpcOperations) -> Unit) = runBlocking {
        val port = Port(initialCredits)
        val rpc = DeviceRpcOperations(port)
        try {
            rpc.open(this)
            withTimeout(2000) { block(port, rpc) }
        } finally { rpc.dispose() }
    }

    @Test fun readsDataOnlyChunksAgainstStat() = session { port, rpc ->
        port.onSend = { port.respond(if (port.writes.size == 2) stat(2, 514) else chunk(ByteArray(512), true) + chunk(byteArrayOf(1, 2))) }
        assertArrayEquals(ByteArray(512) + byteArrayOf(1, 2), rpc.read("/ext/a"))
    }

    @Test fun rejectsShortRead() = session { port, rpc ->
        port.onSend = { port.respond(if (port.writes.size == 2) stat(2, 2) else chunk(byteArrayOf(1))) }
        assertTrue(runCatching { rpc.read("/ext/a") }.exceptionOrNull() is LinkError)
        assertTrue(port.aborted)
    }

    @Test fun renameStopsOnExistingDestination() = session { port, rpc ->
        port.onSend = { port.respond(stat(port.writes.size)) }
        assertEquals(6, (runCatching { rpc.rename("/ext/a", "/ext/b") }.exceptionOrNull() as DeviceStatus).code)
        assertEquals(3, port.writes.size)
        assertFalse(port.aborted)
    }

    @Test fun ordinaryErrorsNeedNoPayloadButMissingDestinationNeedsDefinitiveStatus() = session { port, rpc ->
        port.onSend = { port.respond(frame(2) { number(2, 8) }) }
        assertEquals(8, (runCatching { rpc.mkdir("/ext/a") }.exceptionOrNull() as DeviceStatus).code)
        assertFalse(port.aborted)
        port.onSend = { port.respond(frame(3) { number(2, 7); number(3, 1); bytes(4, byteArrayOf()) }) }
        assertTrue(runCatching { rpc.mkdir("/ext/a") }.exceptionOrNull() is LinkError)
        assertTrue(port.aborted)
        assertEquals(3, port.writes.size)
    }

    @Test fun cancellationWaitingForFirstCreditDoesNotAbort() = session(DeviceWire.ping(1).size) { port, rpc ->
        launch(start = CoroutineStart.UNDISPATCHED) { rpc.button(DeviceButtonKey.OK, DeviceButtonType.PRESS) }.cancelAndJoin()
        assertEquals(1, port.writes.size)
        assertFalse(port.aborted)
    }

    @Test fun callerTimeoutWaitingForFirstCreditDoesNotAbort() = session(DeviceWire.ping(1).size) { port, rpc ->
        assertNull(withTimeoutOrNull(50) { rpc.button(DeviceButtonKey.OK, DeviceButtonType.PRESS) })
        assertEquals(1, port.writes.size)
        assertFalse(port.aborted)
    }

    @Test fun localTimeoutInsideFirstSendAborts() = session { port, rpc ->
        port.onSend = { withTimeout(50) { awaitCancellation() } }
        val result = runCatching { rpc.button(DeviceButtonKey.OK, DeviceButtonType.PRESS) }
        assertTrue(result.exceptionOrNull() is LinkError)
        assertEquals(2, port.writes.size)
        assertTrue(port.aborted)
    }

    @Test fun cancellationInsideFirstSendAborts() = session { port, rpc ->
        port.onSend = { awaitCancellation() }
        launch(start = CoroutineStart.UNDISPATCHED) { rpc.button(DeviceButtonKey.OK, DeviceButtonType.PRESS) }.cancelAndJoin()
        assertEquals(2, port.writes.size)
        assertTrue(port.aborted)
    }

    @Test fun cancellationAfterSuccessfulGuiSendAborts() = session { port, rpc ->
        port.onSend = {}
        launch(start = CoroutineStart.UNDISPATCHED) { rpc.button(DeviceButtonKey.BACK, DeviceButtonType.RELEASE) }.cancelAndJoin()
        assertArrayEquals(byteArrayOf(9, 8, 2, -70, 1, 4, 8, 5, 16, 1), port.writes.last())
        assertTrue(port.aborted)
    }

    @Test fun listRequiresFinalReplyBy128WithoutWaitingFor129() {
        for (continued in listOf(false, true)) session { port, rpc ->
            port.onSend = {
                if (port.writes.size == 2) port.respond(frame(2) {
                    bytes(25, body { bytes(1, body { number(1, 1) }) })
                }) else repeat(128) { i ->
                    port.respond(frame(3) {
                        if (i < 127 || continued) number(3, 1)
                        bytes(8, body { bytes(1, body { bytes(2, i.toString().encodeToByteArray()) }) })
                    })
                }
            }
            val result = runCatching { rpc.list("/ext") }
            if (continued) assertTrue(result.exceptionOrNull() is LinkError)
            else assertEquals(128, result.getOrThrow().size)
            assertEquals(continued, port.aborted)
        }
    }

    @Test fun cancellationMidFrameAborts() = session { port, rpc ->
        port.chunkSize = 2
        port.onSend = { if (port.writes.size > 2) awaitCancellation() }
        launch(start = CoroutineStart.UNDISPATCHED) { rpc.button(DeviceButtonKey.UP, DeviceButtonType.PRESS) }.cancelAndJoin()
        assertEquals(3, port.writes.size)
        assertTrue(port.aborted)
    }
}
