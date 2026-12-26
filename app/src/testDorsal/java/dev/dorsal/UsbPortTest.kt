package dev.dorsal

import dev.dorsal.wire.Display
import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Stream-level CDC fixtures, including fragmented startup, short writes and unplug. */
class UsbPortTest {
    private val start = "start_rpc_session\r".encodeToByteArray()
    private val echo = start + byteArrayOf(10)
    private val device = FlipperDevice("usb-fixture", "Flipper Zero", 0)

    private class Pipe : UsbPipe {
        private class Exchange(val outgoing: ByteArray, val reply: ByteArray)
        private val pending = ArrayDeque<Exchange>()
        private var offset = 0
        val incoming = LinkedBlockingQueue<ByteArray>()
        val received = ByteArrayOutputStream()
        val reading = CompletableDeferred<Unit>()
        var readError = false
        var maxWrite = 64
        var onWrite: (() -> Unit)? = null
        var onClose: (() -> Unit)? = null
        var writes = 0
        var releases = 0

        fun expect(bytes: ByteArray, reply: ByteArray = byteArrayOf()) {
            pending.add(Exchange(bytes, reply))
        }

        val sentAll get() = pending.isEmpty()

        override fun read(): ByteArray? {
            reading.complete(Unit)
            if (readError) throw IllegalStateException("private descriptor")
            return incoming.poll(15, TimeUnit.MILLISECONDS)
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int): Int {
            writes++
            assertTrue(length in 1..64)
            assertEquals(0, releases)
            onWrite?.invoke()
            if (maxWrite <= 0) return maxWrite
            val request = pending.first()
            val size = minOf(maxWrite, length)
            val part = bytes.copyOfRange(offset, offset + size)
            assertArrayEquals(request.outgoing.copyOfRange(this.offset, this.offset + size), part)
            this.offset += size
            received.write(part)
            if (this.offset == request.outgoing.size) {
                pending.removeFirst()
                this.offset = 0
                // Deliver replies in two parts, splitting the RPC length from the body.
                if (request.reply.isNotEmpty()) {
                    incoming.add(request.reply.copyOfRange(0, 1))
                    incoming.add(request.reply.copyOfRange(1, request.reply.size))
                }
            }
            return size
        }

        override fun close() {
            onClose?.invoke()
            releases++
        }
    }

    private fun pipe() = Pipe().apply {
        incoming.add(byteArrayOf()) // USB zero length packet
        incoming.add("Welcome\r\n\r\n>".encodeToByteArray())
        incoming.add(":".encodeToByteArray())
        incoming.add(" ".encodeToByteArray())
        expect(start, echo)
        expect(Wire.query(1, Query.PING), byteArrayOf(4, 8, 1, 0x32, 0))
    }

    private fun connected(pipe: Pipe, test: suspend (RpcSession) -> Unit) = runBlocking {
        withTimeout(10_000) {
            val link = UsbPort(device, pipe)
            val rpc = RpcSession(link)
            try {
                rpc.open(this)
                test(rpc)
                assertTrue(pipe.sentAll)
            } finally {
                rpc.dispose()
                link.close()
                link.awaitClosed()
                assertEquals(1, pipe.releases)
            }
        }
    }

    @Test fun splitBannerAndEchoPrecedeTheFirstPingWithNoExtraText() {
        val pipe = pipe().apply { maxWrite = 2 }
        connected(pipe) {
            assertArrayEquals(start + Wire.query(1, Query.PING), pipe.received.toByteArray())
        }
    }

    @Test fun moreThan64KiBOfScreenDataNeverWaitsForAnAttCredit() {
        val frame = ByteArray(Display.SIZE) { it.toByte() }
        val pipe = pipe().apply {
            expect(Wire.start(2, frame), byteArrayOf(4, 8, 2, 0x22, 0))
            repeat(65) { expect(Wire.draw(frame)) }
            expect(Wire.stop(3), byteArrayOf(4, 8, 3, 0x22, 0))
        }
        connected(pipe) { rpc ->
            rpc.startScreen(frame)
            repeat(65) { rpc.draw(frame) }
            rpc.stopScreen()
            assertTrue(pipe.received.size() > 65535)
        }
    }

    @Test fun forgeTransportsTheThreeTypedFilesWithSizeAndChecksumVerification() {
        fun number(n: Int) = if (n < 128) byteArrayOf(n.toByte()) else
            byteArrayOf((n or 128).toByte(), (n shr 7).toByte())
        fun field(tag: Int, bytes: ByteArray) = number(tag * 8 + 2) + number(bytes.size) + bytes
        fun reply(id: Int, field: ByteArray) = byteArrayOf((2 + field.size).toByte(), 8, id.toByte()) + field
        for (draft in listOf(ForgeDraft("Lounge"), ForgeDraft("Card", ForgeType.QR, content = "Hello"),
            ForgeDraft("Note", ForgeType.NFC, content = "Meet near the west entrance"))) {
            val file = draft.compile()
            val parts = Wire.forgeWrites(5, file).toList()
            if (draft.type == ForgeType.NFC) assertTrue(parts.size > 1)
            val digest = MessageDigest.getInstance("MD5").digest(file.text.encodeToByteArray())
                .joinToString("") { "%02X".format(it) }
            val pipe = pipe().apply {
                maxWrite = 17
                val storage = byteArrayOf(8) + number(8192) + byteArrayOf(16) + number(4096)
                expect(Wire.query(2, Query.EXTERNAL), reply(2, field(29, storage)))
                expect(Wire.forgeStat(3, file, true), reply(3, field(25, field(1, byteArrayOf(8, 1)))))
                expect(Wire.forgeStat(4, file), reply(4, byteArrayOf(16, 7, 0x22, 0)))
                parts.forEachIndexed { i, part ->
                    expect(part, if (i == parts.lastIndex) reply(5, byteArrayOf(0x22, 0)) else byteArrayOf())
                }
                val saved = field(1, byteArrayOf(24) + number(file.size))
                expect(Wire.forgeStat(6, file), reply(6, field(25, saved)))
                expect(Wire.forgeChecksum(7, file), reply(7, field(15, field(1, digest.encodeToByteArray()))))
            }
            connected(pipe) { assertEquals(file.path, it.sendForge(file)) }
        }
    }

    @Test fun rejectOversizedBannersAndBadEchoBeforeSendingBinary() = runBlocking {
        for (banner in listOf(true, false)) {
            val pipe = Pipe()
            if (banner) repeat(129) { pipe.incoming.add(ByteArray(64)) }
            else {
                pipe.incoming.add(">: ".encodeToByteArray())
                pipe.expect(start, ByteArray(129))
            }
            val link = UsbPort(device, pipe)
            val failure = runCatching { link.start() }.exceptionOrNull()
            assertTrue(failure is LinkError)
            withTimeout(1500) { link.awaitClosed() }
            assertArrayEquals(if (banner) byteArrayOf() else start, pipe.received.toByteArray())
            assertEquals(1, pipe.releases)
        }
    }

    @Test fun cancelledStartupClosesIdleReaderAndReleasesOnce() = runBlocking {
        val pipe = Pipe()
        val link = UsbPort(device, pipe)
        withTimeout(2_000) {
            val start = launch { link.start() }
            pipe.reading.await()
            start.cancelAndJoin()
            link.close()
            link.awaitClosed()
        }
        assertEquals(0, pipe.writes)
        assertEquals(1, pipe.releases)
    }

    @Test fun rapidReconnectWaitsForNativeReleaseAndFailedOpensNeverStrandIt() = runBlocking {
        val gate = UsbGate(timeoutMs = 500)
        val busy = runCatching { gate.open<Pipe>(device) { throw LinkError("In use") } }
        assertEquals("In use", busy.exceptionOrNull()?.message)
        val (old, pipe) = gate.open(device) { Pipe() }
        val closing = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        pipe.onClose = {
            closing.complete(Unit)
            check(resume.await(2, TimeUnit.SECONDS))
        }
        try {
            val timedOut = runCatching { gate.open<Pipe>(device) { error("Still connected") } }
            assertTrue(timedOut.exceptionOrNull() is LinkError)
            val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                gate.open<Pipe>(device) { error("Still connected") }
            }
            cancelled.cancelAndJoin()
            old.close()
            withTimeout(2_000) { closing.await() }
            val next = async(start = CoroutineStart.UNDISPATCHED) {
                gate.open(device) {
                    assertEquals(1, pipe.releases)
                    Pipe()
                }.first
            }
            assertFalse(next.isCompleted)
            resume.countDown()
            val replacement = next.await()
            replacement.close()
            withTimeout(2_000) { replacement.awaitClosed() }
            assertEquals(1, pipe.releases)
        } finally {
            resume.countDown()
            old.close()
        }
    }

    @Test fun failedOrZeroWriteDoesNotReplayTheCommand() = runBlocking {
        for (count in listOf(-1, 0)) {
            val pipe = pipe().apply { maxWrite = count }
            val link = UsbPort(device, pipe)
            assertTrue(runCatching { link.start() }.exceptionOrNull() is LinkError)
            withTimeout(1500) { link.awaitClosed() }
            assertEquals(1, pipe.writes)
            assertEquals(1, pipe.releases)
        }
    }

    @Test fun unplugDuringShortWriteStopsBeforeAnotherChunkAndDoesNotDoubleRelease() = runBlocking {
        val pipe = pipe()
        val link = UsbPort(device, pipe)
        link.start()
        val entered = CompletableDeferred<Unit>()
        val resume = CountDownLatch(1)
        pipe.maxWrite = 2
        pipe.onWrite = {
            entered.complete(Unit)
            check(resume.await(2, TimeUnit.SECONDS))
        }
        withTimeout(3_000) {
            val write = launch {
                val failure = runCatching { link.send(Wire.query(1, Query.PING)) }.exceptionOrNull()
                assertTrue(failure is LinkError)
            }
            entered.await()
            link.abort("Cable detached")
            link.close()
            assertEquals(0, pipe.releases)
            resume.countDown()
            write.join()
            assertEquals("Cable detached", link.awaitClosed())
            assertEquals(2, pipe.writes)
            assertEquals(1, pipe.releases)
        }
    }

    @Test fun stalledOrFailedReadsCloseWithoutExposingHardwareDetails() = runBlocking {
        for (driverError in listOf(false, true)) {
            val pipe = pipe()
            val link = UsbPort(device, pipe)
            link.start()
            pipe.readError = driverError
            if (!driverError) repeat(9) { pipe.incoming.add(byteArrayOf()) }
            val failure = runCatching { withTimeout(2_000) { link.next() } }.exceptionOrNull()
            assertTrue(failure is LinkError)
            val hint = withTimeout(2_000) { link.awaitClosed() }
            assertTrue("USB" in hint)
            assertFalse("private" in hint)
            assertEquals(1, pipe.releases)
        }
    }
}
