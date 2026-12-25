package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ReportTest {
    private class Stop : Exception()

    private class Port(
        val storageStatus: Int = 0,
        val full: Boolean = false,
        val statStatus: Int = 7,
        val writeStatus: Int = 0,
        val badStat: Boolean = false,
        val badAck: Boolean = false,
        val pauseAfterStat: Boolean = false
    ) : SerialPort {
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        private var pending = byteArrayOf()
        val commands = mutableListOf<ByteArray>()
        var aborted = false
        override val chunkSize = 20
        override suspend fun start() = 1024
        override suspend fun next() = incoming.receive()
        override fun abort(reason: String) { aborted = true }
        fun resumeWrites() { check(incoming.trySend(Packet.Credit(1024)).isSuccess) }

        private fun error(id: Int, code: Int) = byteArrayOf(6, 8, id.toByte(), 16, code.toByte(), 0x22, 0)
        private fun ping(id: Int) = byteArrayOf(4, 8, id.toByte(), 0x32, 0)
        private fun disk(id: Int) = byteArrayOf(9, 8, id.toByte(), 0xea.toByte(), 1, 4, 8, 100, 16, 0)

        override suspend fun send(bytes: ByteArray) {
            pending += bytes
            val first = pending[0].toInt() and 255
            val size = if (first < 128) 1 + first else 2 + (first and 127) + pending[1] * 128
            if (pending.size < size) return
            assertEquals(size, pending.size)
            commands.add(pending)
            pending = byteArrayOf()
            val id = commands.size
            val reply = when (id) {
                1, 7, 10 -> ping(id)
                2 -> when {
                    storageStatus != 0 -> error(id, storageStatus)
                    full -> disk(id)
                    else -> byteArrayOf(11, 8, 2, 0xea.toByte(), 1, 6, 8, 0x80.toByte(), 64, 16, 0x80.toByte(), 32)
                }
                3 -> byteArrayOf(23, 8, 3, 0xea.toByte(), 2, 18, 10, 12) +
                    "charge_level".encodeToByteArray() + byteArrayOf(18, 2, 56, 50)
                4 -> disk(id)
                5 -> byteArrayOf(33, 8, 5, 0x8a.toByte(), 2, 28, 10, 16) +
                    "firmware_version".encodeToByteArray() + byteArrayOf(18, 8) + "mntm-011".encodeToByteArray()
                6 -> byteArrayOf(16, 8, 6, 0xa2.toByte(), 2, 11, 10, 9, 32, 29, 40, 2, 48, 0xe8.toByte(), 15, 56, 4)
                8 -> when {
                    badStat -> byteArrayOf(8, 8, 8, 16, 7, 24, 1, 0x22, 0)
                    statStatus == 0 -> byteArrayOf(7, 8, 8, 0xca.toByte(), 1, 2, 10, 0)
                    else -> error(id, statStatus)
                }
                9 -> when {
                    badAck -> ping(id)
                    writeStatus != 0 -> error(id, writeStatus)
                    else -> byteArrayOf(4, 8, 9, 0x22, 0)
                }
                else -> error("Unexpected request after the report")
            }
            if (id == 8 && pauseAfterStat) incoming.send(Packet.Credit(0))
            incoming.send(Packet.Data(reply))
        }
    }

    private fun run(port: Port, checkpoint: () -> Unit = {}) = runBlocking {
        withTimeout(3000) {
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                saveReport(rpc, checkpoint)
            } finally {
                rpc.dispose()
            }
        }
    }

    @Test fun summaryUsesFreshReadingsAndOneAcknowledgedTextWrite() {
        val port = Port()
        val result = run(port)
        assertEquals(Task.SAVE_REPORT, result.task)
        assertEquals(9, port.commands.size)
        listOf(Query.PING, Query.EXTERNAL, Query.POWER, Query.INTERNAL, Query.DEVICE, Query.CLOCK, Query.PING)
            .forEachIndexed { i, query -> assertArrayEquals(Wire.query(i + 1, query), port.commands[i]) }
        val path = result.text.substringAfterLast('\n')
        assertTrue(path.matches(Regex("""/ext/Dorsal-\d{8}-\d{6}-[0-9a-f]{12}\.txt""")))
        val pathBytes = path.encodeToByteArray()
        val pathField = byteArrayOf(10, pathBytes.size.toByte()) + pathBytes
        assertArrayEquals(byteArrayOf((pathField.size + 5).toByte(), 8, 8, 0xc2.toByte(), 1,
            pathField.size.toByte()) + pathField, port.commands[7])

        // Decode the exact nested WriteRequest, File and bytes lengths independently.
        val write = port.commands[8]
        var cursor = 0
        fun varint(): Int {
            val head = write[cursor++].toInt() and 255
            return if (head < 128) head else (head and 127) + 128 * write[cursor++]
        }
        fun span() { val length = varint(); assertEquals(write.size - cursor, length) }
        span()
        assertEquals(8, varint())
        assertEquals(9, varint())
        assertEquals(0x5a, varint())
        span()
        assertArrayEquals(pathField, write.copyOfRange(cursor, cursor + pathField.size))
        cursor += pathField.size
        assertEquals(18, varint())
        span()
        assertEquals(34, varint())
        span()
        val text = write.decodeToString(cursor, write.size, throwOnInvalidSequence = true)
        assertTrue(text.encodeToByteArray().size <= 512)
        for (field in listOf("Dorsal device report", "Battery 82%", "SD card", "Momentum mntm-011",
            "2024-02-29", "Bluetooth connected")) assertTrue(field, field in text)
        assertFalse(port.aborted)
        assertNotEquals(path, run(Port()).text.substringAfterLast('\n'))
    }

    @Test fun unavailableOrFullStorageStopsBeforeAnyWrite() {
        for (status in listOf(5, 7)) {
            val port = Port(storageStatus = status)
            assertTrue(run(port).text.contains("SD card unavailable"))
            assertEquals(2, port.commands.size)
        }
        val full = Port(full = true)
        assertTrue(run(full).text.contains("free space"))
        assertTrue(full.commands.size < 8)
    }

    @Test fun existingOrUncertainDestinationDoesNotPermitWriting() {
        for (port in listOf(Port(statStatus = 0), Port(statStatus = 9), Port(badStat = true))) {
            assertFalse(run(port).text.startsWith("Saved"))
            assertEquals(8, port.commands.size)
        }
    }

    @Test fun deniedOrLostAcknowledgementDoesNotRetry() {
        val denied = Port(writeStatus = 9)
        assertTrue(run(denied).text.contains("denied"))
        assertEquals(9, denied.commands.size)
        val wrong = Port(badAck = true)
        assertTrue(run(wrong).text.contains("confirm"))
        assertTrue(wrong.aborted)
        assertEquals(9, wrong.commands.size)
    }

    @Test fun stopBeforeEachReadStatOrWritePreventsFurtherRequests() {
        for (sent in 1..8) {
            val port = Port()
            val error = runCatching { run(port) { if (port.commands.size >= sent) throw Stop() } }.exceptionOrNull()
            assertTrue(error is Stop)
            assertEquals(sent, port.commands.size)
            assertFalse(port.aborted)
        }
    }

    @Test fun stopDuringFlowControlWaitStillPreventsTheWrite() = runBlocking {
        withTimeout(3000) {
            val port = Port(pauseAfterStat = true)
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                val report = requireNotNull(HealthReport.collect(rpc))
                var stopped = false
                val save = async(start = UNDISPATCHED) {
                    runCatching { rpc.createReport(report) { if (stopped) throw Stop() } }.exceptionOrNull()
                }
                yield() // Process the zero credit and stat reply.
                yield() // Resume the writer into its credit wait.
                assertEquals(8, port.commands.size)
                assertFalse(save.isCompleted)
                stopped = true
                port.resumeWrites()
                assertTrue(save.await() is Stop)
                assertEquals(8, port.commands.size)
                assertFalse(port.aborted)
            } finally {
                rpc.dispose()
            }
        }
    }

    @Test fun queuedQueriesCannotRunBetweenTheFileCheckAndWrite() = runBlocking {
        withTimeout(3000) {
            val port = Port()
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                val report = requireNotNull(HealthReport.collect(rpc))
                val save = async(start = UNDISPATCHED) { rpc.createReport(report) }
                val ping = async(start = UNDISPATCHED) { rpc.query(Query.PING) }
                assertTrue(save.await())
                ping.await()
                assertArrayEquals(Wire.reportStat(8, report), port.commands[7])
                assertArrayEquals(Wire.reportWrite(9, report), port.commands[8])
                assertArrayEquals(Wire.query(10, Query.PING), port.commands[9])
                assertFalse(port.aborted)
            } finally {
                rpc.dispose()
            }
        }
    }
}
