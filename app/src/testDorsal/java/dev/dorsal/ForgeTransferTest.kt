package dev.dorsal

import dev.dorsal.wire.Query
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.security.MessageDigest

/** Independent PB_Main fixture. A small BLE window splits the length prefix and file payload. */
class ForgeTransferTest {
    private val remote = ForgeDraft("Lounge", buttons = listOf("Power", "Mute")).compile()
    private val note = ForgeDraft("Welcome", ForgeType.NFC, content = "Hello world").compile()
    private val qr = ForgeDraft("My page", ForgeType.QR, content = "https://example.org").compile()
    private val badUsb = ForgeFile.createBadUsb("Test", "REM test\nGUI r\nSTRING notepad\nENTER")

    private enum class Fault {
        NO_CARD, FULL, BLOCKED_FOLDER, MKDIR_DENIED, CREATE_RACE, MISSING_AFTER_MKDIR, EXISTS,
        UNKNOWN_STAT, AMBIGUOUS_STAT, DUPLICATE_STATUS, EARLY_ERROR, EARLY_SUCCESS, WRONG_ACK,
        MISSING, SIZE, CHECKSUM, MALFORMED_DIGEST, PAUSE_AFTER_PART, LOST_ACK
    }

    // Test values use at most two bytes per varint. Avoid sharing any codec with production.
    private class Input(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        fun int(): Int {
            val head = read()
            check(head >= 0)
            return if (head < 128) head else (head and 127) + 128 * read().also { check(it in 0..127) }
        }
        fun data(tag: Int): ByteArray {
            assertEquals(tag * 8 + 2, int())
            val bytes = ByteArray(int())
            if (bytes.isNotEmpty()) assertEquals(bytes.size, read(bytes))
            return bytes
        }
        fun exhausted() = assertEquals(0, available())
    }

    private class Port(val file: ForgeFile, val fault: Fault? = null, var folder: Boolean = true) : SerialPort {
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        private var staged = byteArrayOf()
        private var window = 73
        private var committed = false
        val commands = mutableListOf<Int>()
        val writeIds = mutableListOf<Int>()
        val paused = CompletableDeferred<Unit>()
        var saved = byteArrayOf()
        var aborted = false
        override val chunkSize = 20
        override suspend fun start() = window
        override suspend fun next() = incoming.receive()
        override fun abort(reason: String) { aborted = true }

        private fun number(n: Int) = if (n < 128) byteArrayOf(n.toByte())
            else byteArrayOf((n or 128).toByte(), (n ushr 7).toByte())
        private fun bytes(tag: Int, data: ByteArray = byteArrayOf()) =
            number(tag * 8 + 2) + number(data.size) + data
        private fun status(code: Int) = byteArrayOf(16, code.toByte()) + bytes(4)
        private fun stat(size: Int = 0, directory: Boolean = false) =
            bytes(25, bytes(1, if (directory) byteArrayOf(8, 1) else byteArrayOf(24) + number(size)))

        override suspend fun send(bytes: ByteArray) {
            assertFalse(aborted)
            assertTrue(bytes.size in 1..minOf(chunkSize, window))
            window -= bytes.size
            if (window == 0) {
                window = 73
                incoming.send(Packet.Credit(window))
            }
            staged += bytes
            if (staged.size == 1 && staged[0] < 0) return
            val envelope = Input(staged)
            val length = envelope.int()
            if (envelope.available() < length) return
            assertEquals(length, envelope.available())
            staged = byteArrayOf()
            assertEquals(8, envelope.int())
            val id = envelope.int()
            var key = envelope.int()
            val more = key == 24
            if (more) {
                assertEquals(1, envelope.int())
                key = envelope.int()
            }
            assertEquals(2, key and 7)
            val tag = key ushr 3
            if (more) assertEquals(11, tag)
            commands.add(tag)
            assertEquals(envelope.int(), envelope.available())
            val path = if (tag == 5) "" else envelope.data(1).decodeToString()
            val payload = if (tag == 11) Input(envelope.data(2)).let { part ->
                part.data(4).also { part.exhausted() }
            } else byteArrayOf()
            envelope.exhausted()
            val result = handle(id, tag, path, payload, more) ?: return
            val response = byteArrayOf(8) + number(id) + result
            incoming.send(Packet.Data(number(response.size)))
            incoming.send(Packet.Data(response))
        }

        private suspend fun handle(id: Int, tag: Int, path: String, payload: ByteArray, more: Boolean): ByteArray? {
            if (tag == 5) return bytes(6)
            if (tag == 28) {
                assertEquals("/ext/", path)
                if (fault == Fault.NO_CARD) return status(5)
                val free = if (fault == Fault.FULL) file.size - 1 else 4096
                return bytes(29, byteArrayOf(8) + number(8192) + byteArrayOf(16) + number(free))
            }
            if (path == file.folder) {
                if (tag == 13) {
                    assertFalse(folder)
                    if (fault == Fault.MKDIR_DENIED) return status(9)
                    folder = fault != Fault.MISSING_AFTER_MKDIR
                    return if (fault == Fault.CREATE_RACE) status(6) else bytes(4)
                }
                assertEquals(24, tag)
                if (fault == Fault.BLOCKED_FOLDER) return stat()
                return if (folder) stat(directory = true) else status(7)
            }
            assertTrue(folder)
            assertEquals(file.path, path)
            return when (tag) {
                24 -> when {
                    fault == Fault.EXISTS -> stat()
                    fault == Fault.UNKNOWN_STAT -> status(9)
                    fault == Fault.AMBIGUOUS_STAT -> byteArrayOf(24, 1) + status(7)
                    fault == Fault.DUPLICATE_STATUS -> byteArrayOf(16, 9) + status(7)
                    !committed || fault == Fault.MISSING -> status(7)
                    fault == Fault.SIZE -> stat(saved.size - 1)
                    else -> stat(saved.size)
                }
                11 -> {
                    assertFalse(committed)
                    writeIds += id
                    assertEquals(minOf(file.size - saved.size, 512), payload.size)
                    saved += payload
                    assertEquals(saved.size < file.size, more)
                    if (fault == Fault.EARLY_ERROR) return status(11)
                    if (fault == Fault.EARLY_SUCCESS) return bytes(4)
                    if (fault == Fault.PAUSE_AFTER_PART) {
                        paused.complete(Unit)
                        awaitCancellation()
                    }
                    if (more) return null
                    committed = true
                    if (fault == Fault.LOST_ACK) {
                        incoming.close()
                        return null
                    }
                    if (fault == Fault.WRONG_ACK) bytes(6) else bytes(4)
                }
                14 -> {
                    assertTrue(committed)
                    val sum = when (fault) {
                        Fault.MALFORMED_DIGEST -> "Z".repeat(32)
                        Fault.CHECKSUM -> "0".repeat(32)
                        else -> MessageDigest.getInstance("MD5").digest(saved).joinToString("") { "%02X".format(it) }
                    }
                    bytes(15, bytes(1, sum.encodeToByteArray()))
                }
                else -> error("Unexpected command $tag")
            }
        }
    }

    private fun <T> connected(port: Port, block: suspend CoroutineScope.(RpcSession) -> T) = runBlocking {
        withTimeout(5_000) {
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                block(rpc)
            } finally {
                rpc.dispose()
            }
        }
    }

    private fun send(port: Port) = connected(port) { it.sendForge(port.file) }
    private fun failure(port: Port) = assertThrows(ForgeTransferError::class.java) { send(port) }

    @Test fun allFormatsRequireSizeAndChecksumBeforeReportingThePath() {
        for (file in listOf(remote, qr, note, badUsb)) {
            val port = Port(file)
            assertEquals(file.path, send(port))
            assertEquals(listOf(5, 28, 24, 24, 11), port.commands.take(5))
            assertEquals(listOf(24, 14), port.commands.takeLast(2))
            assertEquals((file.size + 511) / 512, port.writeIds.size)
            assertEquals(1, port.writeIds.distinct().size)
            assertArrayEquals(file.text.encodeToByteArray(), port.saved)
            assertFalse(port.aborted)
        }
        assertTrue(note.size > 1024)
    }

    @Test fun badUsbStorageNeverEmitsExecutionCommands() {
        val port = Port(badUsb)
        assertEquals(badUsb.path, send(port))
        assertFalse(port.commands.any { it in listOf(16, 23, 48, 49, 50, 75) })
    }

    @Test fun badUsbFactoryRejectsInvalidNamesAndScripts() {
        for (name in listOf("../Test", "/Test", "test.txt", "a/b", "-Name", "CON")) {
            assertThrows(name, IllegalArgumentException::class.java) { ForgeFile.createBadUsb(name, "GUI r\nENTER") }
        }
        for (text in listOf("", "REM only\nDELAY 100", "INVALID_COMMAND foo")) {
            assertThrows(text, IllegalArgumentException::class.java) { ForgeFile.createBadUsb("Test", text) }
        }
    }

    @Test fun absentDirectoryIsCreatedAndRecheckedEvenWhenAnotherClientCreatedIt() {
        for (fault in listOf(null, Fault.CREATE_RACE)) {
            val port = Port(remote, fault, folder = false)
            assertEquals(remote.path, send(port))
            assertEquals(listOf(5, 28, 24, 13, 24, 24, 11, 24, 14), port.commands)
        }
    }

    @Test fun storageAndDestinationErrorsBlockAllDataWrites() {
        for (fault in listOf(Fault.NO_CARD, Fault.FULL, Fault.BLOCKED_FOLDER, Fault.MKDIR_DENIED,
            Fault.MISSING_AFTER_MKDIR, Fault.EXISTS, Fault.UNKNOWN_STAT, Fault.AMBIGUOUS_STAT, Fault.DUPLICATE_STATUS)) {
            val port = Port(remote, fault, folder = fault !in listOf(Fault.MKDIR_DENIED, Fault.MISSING_AFTER_MKDIR))
            assertTrue(failure(port).message.isNotBlank())
            assertTrue(fault.name, port.writeIds.isEmpty())
        }
    }

    @Test fun earlyRepliesMustStopBeforeTheFollowingPartCanReopenTheFile() {
        for (fault in listOf(Fault.EARLY_ERROR, Fault.EARLY_SUCCESS)) {
            val port = Port(note, fault)
            assertTrue(failure(port).message.contains(note.path))
            assertEquals(1, port.writeIds.size)
            assertEquals(512, port.saved.size)
        }
    }

    @Test fun missingAcknowledgementAndMismatchedVerificationAreNeverReplayed() {
        for (fault in listOf(Fault.WRONG_ACK, Fault.LOST_ACK, Fault.MISSING, Fault.SIZE, Fault.CHECKSUM, Fault.MALFORMED_DIGEST)) {
            val port = Port(remote, fault)
            assertTrue(fault.name, failure(port).message.contains(remote.path))
            assertEquals(1, port.writeIds.size)
        }
    }

    @Test fun physicalBackBeforeTheFirstByteSkipsTheWriteAndKeepsTheConnection() {
        val port = Port(note)
        connected(port) { rpc ->
            val cancelled = CancellationException("Back")
            val result = runCatching { rpc.sendForge(note) { throw cancelled } }
            // Coroutine stack-trace recovery can rethrow a copy of the cancellation.
            val failure = result.exceptionOrNull()
            assertTrue(failure is CancellationException)
            assertEquals(cancelled.message, failure?.message)
            assertFalse(port.aborted)
            assertTrue(port.writeIds.isEmpty())
            rpc.query(Query.PING)
            assertEquals(listOf(5, 28, 24, 24, 5), port.commands)
        }
    }

    @Test fun backDuringAnAbsentFolderProbeCannotCreateAnEmptyDirectory() {
        val port = Port(note, folder = false)
        connected(port) { rpc ->
            val stopped = runCatching { rpc.sendForge(note) { throw CancellationException("Back") } }
            assertTrue(stopped.exceptionOrNull() is CancellationException)
            assertFalse(port.folder)
            assertTrue(port.writeIds.isEmpty())
            assertFalse(port.aborted)
            rpc.query(Query.PING)
            assertEquals(listOf(5, 28, 24, 5), port.commands)
        }
    }

    @Test fun backAfterDirectoryCreationStillStopsBeforeTheFileWrite() {
        val port = Port(note, folder = false)
        connected(port) { rpc ->
            val stopped = runCatching {
                rpc.sendForge(note) { if (port.folder) throw CancellationException("Back") }
            }
            assertTrue(stopped.exceptionOrNull() is CancellationException)
            assertTrue(port.folder)
            assertTrue(port.writeIds.isEmpty())
            assertFalse(port.aborted)
            rpc.query(Query.PING)
            assertEquals(listOf(5, 28, 24, 13, 24, 24, 5), port.commands)
        }
    }

    @Test fun cancellationMidTransferPropagatesAndClosesTheAmbiguousConnection() {
        val port = Port(note, Fault.PAUSE_AFTER_PART)
        connected(port) { rpc ->
            val work = async { runCatching { rpc.sendForge(note) }.exceptionOrNull() }
            port.paused.await()
            work.cancelAndJoin()
            assertTrue(work.isCancelled)
            assertTrue(port.aborted)
            assertEquals(1, port.writeIds.size)
        }
    }

    @Test fun concurrentRequestsQueueBehindVerificationAndDuplicateSubmissionCannotOverwrite() {
        val port = Port(note)
        connected(port) { rpc ->
            val first = async(start = CoroutineStart.UNDISPATCHED) { rpc.sendForge(note) }
            val ping = async(start = CoroutineStart.UNDISPATCHED) { rpc.query(Query.PING) }
            val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching { rpc.sendForge(note) }.exceptionOrNull() }
            assertEquals(note.path, first.await())
            ping.await()
            val duplicate = second.await()
            assertTrue(duplicate is ForgeTransferError && duplicate.message.contains("already exists"))
            assertEquals(listOf(14, 5, 28, 24, 24), port.commands.takeLast(5))
            assertEquals(1, port.writeIds.distinct().size)
        }
    }
}
