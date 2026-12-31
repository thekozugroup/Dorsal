package dev.dorsal

import dev.dorsal.wire.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class BridgeProtocolTest {
    private class Port : SerialPort {
        override val chunkSize = 243
        override val usesCredits = false
        val input = Channel<Packet>(Channel.UNLIMITED)
        val output = Channel<ByteArray>(Channel.UNLIMITED)
        override suspend fun start() = 0
        override suspend fun next() = input.receive()
        override suspend fun send(bytes: ByteArray) { output.send(bytes) }
        override fun abort(reason: String) { input.close() }
        fun receive(bytes: ByteArray) { check(input.trySend(Packet.Data(bytes)).isSuccess) }
        fun ack(id: Int) = receive(byteArrayOf(4, 8, id.toByte(), 34, 0))
        suspend fun request(op: Int, size: Int): ByteBuffer {
            val bytes = output.receive()
            assertArrayEquals(byteArrayOf(-118, 4, (26 + size).toByte(), 10, (24 + size).toByte()), bytes.copyOfRange(3, 8))
            val request = ByteBuffer.wrap(bytes, 8, bytes.size - 8).slice()
            assertEquals(24 + size, request.remaining())
            assertEquals(0x44420101, request.getInt(0))
            assertNotEquals(0, request.getInt(4))
            assertNotEquals(0, request.getInt(8))
            assertEquals(op, request.getShort(12).toInt())
            assertEquals(size, request.getShort(14).toInt())
            return request
        }
    }

    private fun response(request: ByteBuffer, result: Int = 1, status: Int = 0, ttl: Int = 5000): ByteArray {
        val hello = request.getShort(12).toInt() == 1
        val size = if (hello) 8 else 13
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte()).putInt(0x44420102)
            .putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(request.getShort(12))
            .putShort(size.toShort()).putInt(1234).putInt(ttl).put(status.toByte()).apply {
                if (hello) put(1).putShort(512).putInt(0)
                else putInt(request.getInt(8)).put(result.toByte()).put(-1).putShort(999).putInt(0xba72d1ad.toInt())
            }.array()
    }

    private fun statusResponse(request: ByteBuffer, target: Int, result: Int = 0, state: Int = 1): ByteArray {
        return ByteBuffer.allocate(39).put((38).toByte()).put(-118).put(4).put(35).put(10).put(33)
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(3).putShort(9)
            .putInt(1234).putInt(5000).put(0).putInt(target).put(result.toByte()).putShort(4).put(state.toByte()).array()
    }

    private fun scanResponse(request: ByteBuffer, protocols: ByteArray, status: Int = 0, result: Int = 0): ByteArray {
        val size = 7 + protocols.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(5)
            .putShort(size.toShort()).putInt(1234).putInt(12000)
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(protocols.size.toByte()).put(protocols).array()
    }

    private fun saveResponse(request: ByteBuffer, path: String, status: Int = 0, result: Int = 0): ByteArray {
        val bytes = path.encodeToByteArray()
        val size = 7 + bytes.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(6)
            .putShort(size.toShort()).putInt(1234).putInt(request.getInt(20))
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(bytes.size.toByte()).put(bytes).array()
    }

    private fun handshakeResponse(request: ByteBuffer, path: String, pairs: Int, status: Int = 0, result: Int = 0): ByteArray {
        val bytes = path.encodeToByteArray()
        val size = 8 + bytes.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(7)
            .putShort(size.toShort()).putInt(1234).putInt(request.getInt(20))
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(pairs.toByte()).put(bytes.size.toByte()).put(bytes).array()
    }

    private fun lfSaveResponse(request: ByteBuffer, name: String, path: String, status: Int = 0, result: Int = 0): ByteArray {
        val nameBytes = name.encodeToByteArray()
        val pathBytes = path.encodeToByteArray()
        val size = 8 + nameBytes.size + pathBytes.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(8)
            .putShort(size.toShort()).putInt(1234).putInt(request.getInt(20))
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(nameBytes.size.toByte()).put(pathBytes.size.toByte()).put(nameBytes).put(pathBytes).array()
    }

    private fun lfScanResponse(request: ByteBuffer, name: String, status: Int = 0, result: Int = 0): ByteArray {
        val nameBytes = name.encodeToByteArray()
        val size = 7 + nameBytes.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(9)
            .putShort(size.toShort()).putInt(1234).putInt(request.getInt(20))
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(nameBytes.size.toByte()).put(nameBytes).array()
    }

    private fun lfRawResponse(request: ByteBuffer, path: String, status: Int = 0, result: Int = 0): ByteArray {
        val pathBytes = path.encodeToByteArray()
        val size = 7 + pathBytes.size
        return ByteBuffer.allocate(30 + size).put((29 + size).toByte()).put(-118).put(4)
            .put((26 + size).toByte()).put(10).put((24 + size).toByte())
            .putInt(0x44420102).putInt(request.getInt(4)).putInt(request.getInt(8)).putShort(10)
            .putShort(size.toShort()).putInt(1234).putInt(request.getInt(20))
            .put(status.toByte()).putInt(request.getInt(8)).put(result.toByte())
            .put(pathBytes.size.toByte()).put(pathBytes).array()
    }

    private fun session(test: suspend CoroutineScope.(RpcSession, Port) -> Unit) = runBlocking {
        withTimeout(3000) {
            val port = Port()
            val rpc = RpcSession(port)
            try {
                val open = async { rpc.open(this@withTimeout) }
                port.output.receive()
                port.receive(byteArrayOf(4, 8, 1, 50, 0))
                open.await()
                val launch = async { rpc.launchBridge() }
                port.output.receive()
                port.receive(byteArrayOf(10, 8, 2, -54, 1, 5, 10, 3, 24, -128, 2))
                port.output.receive()
                port.ack(3)
                assertTrue(launch.await())
                test(rpc, port)
            } finally { rpc.dispose() }
        }
    }

    private suspend fun CoroutineScope.ready(rpc: RpcSession, port: Port): ByteBuffer {
        val hello = async(start = CoroutineStart.UNDISPATCHED) { rpc.bridgeHello() }
        assertTrue(port.output.tryReceive().isFailure)
        port.receive(byteArrayOf(5, -46, 3, 2, 8, 1))
        val request = port.request(1, 0)
        assertEquals(0, request.getInt(16))
        port.receive(response(request))
        yield()
        assertFalse(hello.isCompleted)
        port.ack(4)
        assertEquals(0, hello.await())
        return request
    }

    @Test fun onlyMatchingFinalResponseCanApprove() = session { rpc, port ->
        val hello = ready(rpc, port)
        val review = async { rpc.reviewDemo(255, 999) }
        val request = port.request(4, 16)
        assertEquals(hello.getInt(4), request.getInt(4))
        assertNotEquals(hello.getInt(8), request.getInt(8))
        assertEquals(1234, request.getInt(16))
        assertEquals(0x44454d4f, request.getInt(24))
        assertEquals(0xff03e700.toInt(), request.getInt(28))
        assertEquals(0xba72d1ad.toInt(), request.getInt(32))
        assertEquals(30000, request.getInt(36))
        port.ack(5)
        port.receive(response(request, result = 0) + response(request, result = 0, status = 7) + response(hello))
        for (offset in listOf(0, 2, 3, 4, 8, 13, 15, 16, 20, 25, 30, 31, 33)) {
            port.receive(response(request).also { it[6 + offset] = (it[6 + offset].toInt() xor 1).toByte() })
        }
        val ping = async { rpc.query(Query.PING) }
        port.output.receive()
        port.receive(byteArrayOf(4, 8, 6, 50, 0))
        ping.await()
        assertFalse(review.isCompleted)
        assertTrue(port.output.tryReceive().isFailure)
        port.receive(response(request))
        assertEquals(DemoResult.APPROVED, review.await())
        assertTrue(port.output.tryReceive().isFailure)
    }

    @Test fun nfcScanUsesClosedOperationAndValidatesProtocolResponse() = session { rpc, port ->
        ready(rpc, port)
        val scan = async { rpc.scanNfc() }
        val request = port.request(5, 0)
        assertEquals(1234, request.getInt(16))
        assertEquals(12000, request.getInt(20))
        port.ack(5)
        port.receive(scanResponse(request, byteArrayOf(6), result = 1))
        assertFalse(scan.isCompleted)
        port.receive(scanResponse(request, byteArrayOf(6)))
        val result = scan.await()
        assertTrue(result.detected)
        assertEquals(listOf(6), result.protocols)

        val second = async { rpc.scanNfc(5000) }
        val next = port.request(5, 0)
        assertEquals(5000, next.getInt(20))
        port.ack(6)
        port.receive(scanResponse(next, byteArrayOf(), status = 4, result = 3))
        assertFalse(second.await().detected)
        assertEquals(4, second.await().status)
    }

    @Test fun nfcSaveUsesClosedOperationAndValidatesFreshPathResponse() = session { rpc, port ->
        ready(rpc, port)
        val save = async { rpc.saveNfc() }
        val request = port.request(6, 0)
        assertEquals(15000, request.getInt(20))
        port.ack(5)
        port.receive(saveResponse(request, "/tmp/evil.nfc"))
        assertFalse(save.isCompleted)
        val path = "/ext/nfc/Dorsal-1234ABCD.nfc"
        port.receive(saveResponse(request, path))
        val result = save.await()
        assertTrue(result.saved)
        assertEquals(path, result.path)

        val second = async { rpc.saveNfc(5000) }
        val next = port.request(6, 0)
        assertEquals(5000, next.getInt(20))
        port.ack(6)
        port.receive(saveResponse(next, "", status = 4, result = 3))
        assertFalse(second.await().saved)
    }

    @Test fun nfcHandshakeUsesClosedOperationAndValidatesNonceLogResponse() = session { rpc, port ->
        ready(rpc, port)
        val capture = async { rpc.captureHandshake() }
        val request = port.request(7, 0)
        assertEquals(15000, request.getInt(20))
        port.ack(5)
        port.receive(handshakeResponse(request, "/tmp/evil.txt", pairs = 2))
        assertFalse(capture.isCompleted)
        port.receive(handshakeResponse(request, "/ext/nfc/Dorsal-1234ABCD.txt", pairs = 0))
        assertFalse(capture.isCompleted)
        val path = "/ext/nfc/Dorsal-1234ABCD.txt"
        port.receive(handshakeResponse(request, path, pairs = 5))
        val result = capture.await()
        assertTrue(result.saved)
        assertEquals(5, result.pairs)
        assertEquals(path, result.path)

        val second = async { rpc.captureHandshake(5000) }
        val next = port.request(7, 0)
        assertEquals(5000, next.getInt(20))
        port.ack(6)
        port.receive(handshakeResponse(next, "", pairs = 0, status = 4, result = 3))
        assertFalse(second.await().saved)
    }

    @Test fun lfSaveUsesClosedOperationAndValidatesFobFileResponse() = session { rpc, port ->
        ready(rpc, port)
        val save = async { rpc.saveLfFob() }
        val request = port.request(8, 0)
        assertEquals(15000, request.getInt(20))
        port.ack(5)
        port.receive(lfSaveResponse(request, "EM4100", "/tmp/evil.rfid"))
        assertFalse(save.isCompleted)
        port.receive(lfSaveResponse(request, "", "/ext/lfrfid/Dorsal-1234ABCD.rfid"))
        assertFalse(save.isCompleted)
        val path = "/ext/lfrfid/Dorsal-1234ABCD.rfid"
        port.receive(lfSaveResponse(request, "EM4100", path))
        val result = save.await()
        assertTrue(result.saved)
        assertEquals("EM4100", result.protocol)
        assertEquals(path, result.path)

        val second = async { rpc.saveLfFob(5000) }
        val next = port.request(8, 0)
        assertEquals(5000, next.getInt(20))
        port.ack(6)
        port.receive(lfSaveResponse(next, "", "", status = 4, result = 3))
        assertFalse(second.await().saved)
    }

    @Test fun lfScanUsesClosedOperationAndValidatesProtocolResponse() = session { rpc, port ->
        ready(rpc, port)
        val scan = async { rpc.scanLfFob() }
        val request = port.request(9, 0)
        assertEquals(15000, request.getInt(20))
        port.ack(5)
        port.receive(lfScanResponse(request, ""))
        assertFalse(scan.isCompleted)
        port.receive(lfScanResponse(request, "EM4100"))
        val result = scan.await()
        assertTrue(result.detected)
        assertEquals("EM4100", result.protocol)

        val second = async { rpc.scanLfFob(5000) }
        val next = port.request(9, 0)
        assertEquals(5000, next.getInt(20))
        port.ack(6)
        port.receive(lfScanResponse(next, "", status = 4, result = 3))
        assertFalse(second.await().detected)
    }

    @Test fun lfRawUsesClosedOperationAndValidatesRawAskResponse() = session { rpc, port ->
        ready(rpc, port)
        val save = async { rpc.saveLfRaw() }
        val request = port.request(10, 1)
        assertEquals(8000, request.getInt(20))
        assertEquals(0, request.get(24).toInt())
        port.ack(5)
        port.receive(lfRawResponse(request, "/ext/lfrfid/Dorsal-1234ABCD.rfid"))
        assertFalse(save.isCompleted)
        port.receive(lfRawResponse(request, "/tmp/evil.ask"))
        assertFalse(save.isCompleted)
        val path = "/ext/lfrfid/Dorsal-1234ABCD.ask"
        port.receive(lfRawResponse(request, path))
        val result = save.await()
        assertTrue(result.saved)
        assertEquals(path, result.path)

        val second = async { rpc.saveLfRaw(5000, psk = true) }
        val next = port.request(10, 1)
        assertEquals(5000, next.getInt(20))
        assertEquals(1, next.get(24).toInt())
        port.ack(6)
        port.receive(lfRawResponse(next, "/ext/lfrfid/Dorsal-1234ABCD.ask"))
        assertFalse(second.isCompleted)
        val pskPath = "/ext/lfrfid/Dorsal-1234ABCD.psk"
        port.receive(lfRawResponse(next, pskPath))
        val pskResult = second.await()
        assertTrue(pskResult.saved)
        assertEquals(pskPath, pskResult.path)
    }

    @Test fun detectNfcCardLaunchesScansAndExitsHelperCleanly() = runBlocking {
        withTimeout(6000) {
            val port = Port()
            val rpc = RpcSession(port)
            try {
                val open = async { rpc.open(this@withTimeout) }
                port.output.receive()
                port.receive(byteArrayOf(4, 8, 1, 50, 0))
                open.await()

                val detect = async { rpc.detectNfcCard(5000) }
                // launchBridge first verifies the installed helper via STAT.
                port.output.receive()
                port.receive(byteArrayOf(10, 8, 2, -54, 1, 5, 10, 3, 24, -128, 2))
                // Then starts it with RPC args.
                port.output.receive()
                port.ack(3)

                // Helper reports APP_STARTED, then HELLO.
                port.receive(byteArrayOf(5, -46, 3, 2, 8, 1))
                val hello = port.request(1, 0)
                port.receive(response(hello))
                yield()
                assertFalse(detect.isCompleted)
                port.ack(4)

                // Read-only NFC scan.
                val scanRequest = port.request(5, 0)
                port.ack(5)
                port.receive(scanResponse(scanRequest, byteArrayOf(6)))

                // detectNfcCard must exit the helper it launched.
                val exitRequest = port.output.receive()
                port.ack(6)
                val busyRequest = port.output.receive()
                // Reply to APP_STATUS with busy=false for command id 7.
                port.receive(byteArrayOf(5, 8, 7, -110, 1, 0))
                val result = detect.await()
                assertNotNull(result)
                assertTrue(result!!.detected)
                assertEquals(listOf(6), result.protocols)
                assertTrue(exitRequest.isNotEmpty())
                assertTrue(busyRequest.isNotEmpty())
            } finally {
                rpc.dispose()
            }
        }
    }

    @Test fun cancelAckIsNotTheTargetResult() = session { rpc, port ->
        ready(rpc, port)
        val review = async { rpc.reviewDemo(255, 999) }
        val request = port.request(4, 16)
        port.ack(5)
        val cancel = async { rpc.cancelReview() }
        val frame = port.request(2, 4)
        assertEquals(request.getInt(8), frame.getInt(24))
        assertNotEquals(request.getInt(8), frame.getInt(8))
        port.ack(6)
        cancel.await()
        assertFalse(review.isCompleted)
        assertTrue(runCatching { rpc.cancelReview() }.isFailure)
        port.receive(response(request, result = 2, status = 6))
        assertEquals(DemoResult.CANCELLED, review.await())
        assertTrue(port.output.tryReceive().isFailure)
    }

    @Test fun statusQueryUsesRequestCorrelationAndTargetOperation() = session { rpc, port ->
        ready(rpc, port)
        val review = async { rpc.reviewDemo(255, 999) }
        val reviewRequest = port.request(4, 16)
        port.ack(5)
        val status = async { rpc.bridgeStatus(reviewRequest.getInt(8)) }
        val statusRequest = port.request(3, 4)
        assertEquals(reviewRequest.getInt(8), statusRequest.getInt(24))
        assertNotEquals(reviewRequest.getInt(8), statusRequest.getInt(8))
        port.ack(6)
        port.receive(statusResponse(statusRequest, reviewRequest.getInt(8)))
        assertEquals(BridgeStatus(reviewRequest.getInt(8), 0, 4, 1), status.await())
        port.receive(response(reviewRequest, result = 2, status = 6))
        assertEquals(DemoResult.CANCELLED, review.await())
    }

    @Test fun expiredTypedResultCannotBeRevivedByAck() = session { rpc, port ->
        ready(rpc, port)
        val review = async { runCatching { rpc.reviewDemo(255, 999) } }
        val request = port.request(4, 16)
        port.receive(response(request, ttl = 1))
        delay(25)
        port.ack(5)
        assertTrue(review.await().exceptionOrNull() is LinkError)
        assertTrue(runCatching { rpc.reviewDemo(255, 999) }.isFailure)
        assertTrue(port.output.tryReceive().isFailure)
    }

    @Test fun notRunningInvalidatesHelloEvenWithTypedResponse() = session { rpc, port ->
        val hello = async { runCatching { rpc.bridgeHello() } }
        port.receive(byteArrayOf(5, -46, 3, 2, 8, 1))
        val request = port.request(1, 0)
        port.receive(response(request) + byteArrayOf(6, 8, 4, 16, 21, 34, 0))
        assertEquals(21, (hello.await().exceptionOrNull() as DeviceStatus).code)
        assertTrue(runCatching { rpc.reviewDemo(1, 1) }.isFailure)
        assertTrue(port.output.tryReceive().isFailure)
    }

    @Test fun closeBeforeStartPreventsHello() = session { rpc, port ->
        val hello = async(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc.bridgeHello() } }
        port.receive(byteArrayOf(3, -46, 3, 0))
        assertTrue(hello.await().exceptionOrNull() is LinkError)
        assertTrue(port.output.tryReceive().isFailure)
    }

    @Test fun rejectsInvalidDemoParameters() {
        for ((color, count, ttl) in listOf(Triple(-1, 0, 1), Triple(256, 0, 1), Triple(0, -1, 1),
            Triple(0, 1000, 1), Triple(0, 0, 0), Triple(0, 0, 30001))) {
            assertThrows(IllegalArgumentException::class.java) { Wire.Demo(color, count, ttl) }
        }
    }
}
