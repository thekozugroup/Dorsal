package dev.dorsal

import dev.dorsal.wire.Display
import dev.dorsal.wire.Key
import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Test a single-threaded RPC connection with independent GATT acknowledgements and inbound data. */
class RpcSessionTest {
    internal class Port(
        override val chunkSize: Int = 20,
        private val window: Int = 1024,
    ) : SerialPort {
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        private var available = window
        val writes = mutableListOf<ByteArray>()
        var sent = 0
        var aborted: String? = null
        var beforeAck: suspend Port.() -> Unit = {}

        override suspend fun start() = available
        override suspend fun next(): Packet = incoming.receive()

        fun data(bytes: ByteArray) {
            check(incoming.trySend(Packet.Data(bytes)).isSuccess)
        }

        fun credit(bytes: Int) {
            available = bytes
            check(incoming.trySend(Packet.Credit(bytes)).isSuccess)
        }

        override suspend fun send(bytes: ByteArray) {
            check(aborted == null)
            assertTrue("Exceeded the ATT payload or credit window", bytes.size in 1..minOf(243, chunkSize, available))
            writes.add(bytes.copyOf())
            sent += bytes.size
            available -= bytes.size
            if (available == 0 && window > 0) {
                // The Flipper only issues a fresh absolute window when exactly exhausted.
                credit(window)
                yield() // Let the reader process it before the GATT write completes.
            }
            if (writes.size == 1) {
                assertArrayEquals(Wire.query(1, Query.PING), bytes)
                data(byteArrayOf(4, 8, 1, 0x32, 0))
            } else {
                beforeAck()
            }
        }

        override fun abort(reason: String) {
            if (aborted == null) {
                aborted = reason
                incoming.close(LinkError(reason))
            }
        }
    }

    private fun connected(
        port: Port = Port(),
        timeoutMs: Long = 3000L,
        test: suspend CoroutineScope.(RpcSession, Port) -> Unit,
    ) = runBlocking {
        withTimeout(timeoutMs) {
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                test(rpc, port)
            } finally {
                rpc.dispose()
            }
        }
    }

    private fun ping(id: Int) = byteArrayOf(4, 8, id.toByte(), 0x32, 0)
    private fun empty(id: Int) = byteArrayOf(4, 8, id.toByte(), 0x22, 0)
    private fun error(id: Int, code: Int) = byteArrayOf(6, 8, id.toByte(), 16, code.toByte(), 0x22, 0)
    private fun power(name: String, value: String, more: Boolean): ByteArray {
        val fields = byteArrayOf(10, name.length.toByte()) + name.encodeToByteArray() +
            byteArrayOf(18, value.length.toByte()) + value.encodeToByteArray()
        val message = byteArrayOf(8, 2, 24, if (more) 1 else 0, 0xea.toByte(), 2, fields.size.toByte()) + fields
        return byteArrayOf(message.size.toByte()) + message
    }

    private val up = byteArrayOf(5, 0xba.toByte(), 1, 2, 16, 2)
    private val frame = ByteArray(Display.SIZE) { it.toByte() }

    @Test fun slowProgressAcrossIndicationsDoesNotDisconnect() = connected(timeoutMs = 10_000L) { rpc, port ->
        launch {
            repeat(60) {
                delay(90L)
                port.data(power("charge_level", it.toString(), more = it < 59))
            }
        }
        assertEquals("59", rpc.query(Query.POWER)["charge_level"])
        assertNull(port.aborted)
    }

    @Test fun stalledMultiReplyStreamDoesDisconnect() = connected(timeoutMs = 9_000L) { rpc, port ->
        port.beforeAck = { data(power("charge_level", "82", more = true)) }
        assertTrue(runCatching { rpc.query(Query.POWER) }.exceptionOrNull() is LinkError)
        assertNotNull(port.aborted)
    }

    @Test fun creditBoundarySplitsFramesEvenWhenCreditReturnsBeforeWriteAck() = connected(Port(517)) { rpc, port ->
        val start = Wire.start(2, frame)
        val draw = Wire.draw(frame)
        val stop = Wire.stop(3)
        val started = port.sent + start.size
        val stopped = started + draw.size + stop.size
        port.beforeAck = {
            when (sent) {
                started -> data(empty(2))
                stopped -> data(empty(3))
            }
        }
        rpc.startScreen(frame)
        rpc.draw(frame) // One-way frame, no response or command ID consumed.
        rpc.stopScreen()
        assertEquals(
            listOf(5, 243, 243, 243, 243, 47, 21, 243, 243, 243, 243, 31, 30, 6),
            port.writes.map { it.size },
        )
        assertArrayEquals(
            Wire.query(1, Query.PING) + start + draw + stop,
            port.writes.fold(byteArrayOf()) { bytes, write -> bytes + write },
        )
        assertNull(port.aborted)
    }

    @Test fun initialZeroCreditPausesEvenTheHandshake() = runBlocking {
        withTimeout(3000) {
            val port = Port(window = 0)
            val rpc = RpcSession(port)
            val owner = this
            try {
                val opening = async(start = UNDISPATCHED) { rpc.open(owner) }
                assertTrue(port.writes.isEmpty())
                port.credit(1024)
                opening.await()
                assertEquals(1, port.writes.size)
                assertNull(port.aborted)
            } finally {
                rpc.dispose()
            }
        }
    }

    @Test fun interleavedKeysDoNotConsumeFragmentedMultiReplyQueries() = connected { rpc, port ->
        val keys = mutableListOf<Key>()
        rpc.onButton = { keys += it }
        val first = power("charge_level", "82", more = true)
        val last = power("charge_state", "charging", more = false)
        port.beforeAck = {
            data(error(1, 5) + first.copyOfRange(0, 1))
            data(first.copyOfRange(1, first.size) + up + error(3, 5) + last.copyOfRange(0, 4))
            last.drop(4).forEach { data(byteArrayOf(it)) }
        }
        val readings = rpc.query(Query.POWER)
        assertEquals(mapOf("charge_level" to "82", "charge_state" to "charging"), readings)
        assertEquals(listOf(Key.UP), keys)
        assertArrayEquals(Wire.query(2, Query.POWER), port.writes.last())
        port.beforeAck = { data(ping(3)) }
        rpc.query(Query.PING)
        assertNull(port.aborted)
    }

    @Test fun waitingForOneReplyExcludesOtherQueriesAndScreenDraws() = connected(Port(window = 4096)) { rpc, port ->
        val first = async(start = UNDISPATCHED) { rpc.query(Query.PING) }
        val waiting = async(start = UNDISPATCHED) { rpc.draw(frame) }
        val last = async(start = UNDISPATCHED) { rpc.query(Query.PING) }
        assertEquals(2, port.writes.size)
        waiting.cancelAndJoin()
        assertFalse(first.isCompleted)
        assertFalse(last.isCompleted)
        port.beforeAck = { data(ping(3)) }
        port.data(ping(2))
        first.await()
        last.await()
        assertEquals(3, port.writes.size)
        assertArrayEquals(Wire.query(3, Query.PING), port.writes.last())
        assertNull(port.aborted)
    }

    @Test fun lateReplyAfterCancelledReadCannotCompleteAnotherCall() = connected { rpc, port ->
        val read = async(start = UNDISPATCHED) { rpc.query(Query.POWER) }
        read.cancelAndJoin()
        port.beforeAck = { data(error(2, 5) + ping(3)) }
        rpc.query(Query.PING)
        assertArrayEquals(Wire.query(3, Query.PING), port.writes.last())
        assertNull(port.aborted)
    }

    @Test fun cancellationDuringAWriteAbortsInsteadOfReplayingThePrefix() = connected { rpc, port ->
        port.beforeAck = { awaitCancellation() }
        val partial = async(start = UNDISPATCHED) { rpc.draw(frame) }
        assertEquals(2, port.writes.size)
        partial.cancelAndJoin()
        assertNotNull(port.aborted)
        assertEquals(2, port.writes.size)
    }

    @Test fun cancellationBeforeAnyCreditLeavesTheSessionUsable() = connected { rpc, port ->
        port.credit(0)
        yield()
        val starting = async(start = UNDISPATCHED) { rpc.startScreen(frame) }
        assertEquals(1, port.writes.size) // Just the initial ping.
        starting.cancelAndJoin()
        assertNull(port.aborted)
        port.beforeAck = { data(ping(3)) }
        port.credit(1024)
        rpc.query(Query.PING)
        assertEquals(2, port.writes.size)
        assertArrayEquals(Wire.query(3, Query.PING), port.writes.last())
    }

    @Test fun stoppedReaderRejectsScreenFramesEvenWithSpareCredits() = connected(Port(window = 4096)) { rpc, port ->
        rpc.dispose()
        val draw = runCatching { rpc.draw(frame) }
        assertTrue(draw.exceptionOrNull() is LinkError)
        assertEquals(1, port.writes.size)
    }

    @Test fun grantFollowedBySessionDisposalCannotResumeAnOldFrame() = connected { rpc, port ->
        port.credit(0)
        yield()
        val waiting = async(start = UNDISPATCHED) { runCatching { rpc.draw(frame) } }
        rpc.onButton = { rpc.dispose() }
        // Drain both notifications on the reader before the writer can resume.
        port.credit(1024)
        port.data(up)
        assertTrue(waiting.await().exceptionOrNull() is LinkError)
        assertEquals(1, port.writes.size)
    }

    @Test fun cancellationAfterAFullDisplayWriteStillReleasesTheDevice() = connected(Port(window = 4096)) { rpc, port ->
        val starting = async(start = UNDISPATCHED) { rpc.startScreen(frame) }
        assertEquals(Wire.query(1, Query.PING).size + Wire.start(2, frame).size, port.sent)
        starting.cancelAndJoin()
        assertNotNull(port.aborted)
    }

    @Test fun statusErrorsPreserveTheChannelAndExposeTheActualCode() = connected { rpc, port ->
        port.beforeAck = { data(error(2, 5)) }
        val storage = runCatching { rpc.query(Query.EXTERNAL) }.exceptionOrNull()
        assertEquals(5, (storage as DeviceStatus).code)
        port.beforeAck = { data(error(3, 20)) }
        val stopped = runCatching { rpc.stopScreen() }.exceptionOrNull()
        assertEquals(20, (stopped as DeviceStatus).code)
        port.beforeAck = { data(ping(4)) }
        rpc.query(Query.PING)
        assertNull(port.aborted)
    }

    @Test fun matchingIdWithWrongKindFailsClosed() = connected { rpc, port ->
        port.beforeAck = { data(ping(2)) }
        val result = runCatching { rpc.query(Query.CLOCK) }
        assertTrue(result.exceptionOrNull() is LinkError)
        assertNotNull(port.aborted)
    }

    @Test fun locatorAndTimeSyncRequireTheirOwnAckWithoutReplay() = connected { rpc, port ->
        port.beforeAck = { data(empty(1) + empty(2)) }
        rpc.locate()
        assertArrayEquals(Wire.locate(2), port.writes.last())
        port.beforeAck = { if (writes.size == 4) data(error(3, 5)) }
        assertEquals(5, (runCatching { rpc.syncClock() }.exceptionOrNull() as DeviceStatus).code)
        assertEquals(4, port.writes.size) // ping, alert, two packets of clock data
        assertNull(port.aborted)
    }

    @Test fun interruptedGATTWriteNeverRetries() = connected { rpc, port ->
        port.beforeAck = { throw LinkError("No acknowledgement") }
        val result = runCatching { rpc.startScreen(frame) }
        assertTrue(result.exceptionOrNull() is LinkError)
        assertEquals(2, port.writes.size)
        assertNotNull(port.aborted)
    }

    @Test fun invalidCreditsEndTheConnectionAndUnblockPendingReads() = connected { rpc, port ->
        port.beforeAck = { credit(65536) }
        val result = runCatching { rpc.query(Query.VERSION) }
        assertTrue(result.exceptionOrNull() is LinkError)
        assertNotNull(port.aborted)
    }

    @Test fun corruptPacketEndsTheConnectionAndUnblocksPendingReads() = connected { rpc, port ->
        port.beforeAck = { data(byteArrayOf(0)) }
        val result = runCatching { rpc.query(Query.PING) }
        assertTrue(result.exceptionOrNull() is LinkError)
        assertNotNull(port.aborted)
    }

    @Test fun fatalDecodeErrorWithZeroIdEndsTheConnection() = connected { rpc, port ->
        port.beforeAck = { data(error(0, 2)) }
        assertTrue(runCatching { rpc.query(Query.POWER) }.exceptionOrNull() is LinkError)
        assertNotNull(port.aborted)
    }
}
