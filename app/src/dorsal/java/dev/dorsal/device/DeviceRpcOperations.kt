package dev.dorsal.device

import dev.dorsal.DeviceStatus
import dev.dorsal.LinkError
import dev.dorsal.Packet
import dev.dorsal.SerialPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream

private const val MAX_REPLIES = 128

internal enum class DeviceButtonKey { UP, DOWN, RIGHT, LEFT, OK, BACK }
internal enum class DeviceButtonType { PRESS, RELEASE, SHORT, LONG, REPEAT }

/**
 * Self-contained device operations using the same single-writer and acknowledgement rules as
 * RpcSession. A new session must own the serial port; do not share it with another RpcSession.
 */
internal class DeviceRpcOperations(private val port: SerialPort) {
    private val queue = Mutex()
    private val credits = Channel<Int>(Channel.CONFLATED)
    private val replies = Channel<DeviceReply>(MAX_REPLIES)
    private val decoder = DeviceDecoder()
    private var remaining = 0
    private var nextId = 1
    private var reader: Job? = null
    @Volatile private var expected = 0
    private var writeStarted = false

    suspend fun open(scope: CoroutineScope) {
        check(reader == null)
        remaining = port.start().also { require(it in 0..65535) }
        reader = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                while (isActive) when (val packet = port.next()) {
                    is Packet.Credit -> {
                        require(packet.bytes in 0..65535)
                        credits.trySend(packet.bytes)
                    }
                    is Packet.Data -> decoder.feed(packet.bytes).forEach { reply ->
                        if (reply.status == 2) throw LinkError("Device could not decode the data stream")
                        if (reply.id != 0 && reply.id == expected) {
                            check(replies.trySend(reply).isSuccess)
                        }
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                port.abort("Lost the device data stream")
            } finally {
                credits.close(LinkError("Link closed"))
                replies.close(LinkError("Link closed"))
            }
        }
        queue.withLock {
            sendAndAwait(DeviceReplyKind.PING, abortOnCancel = { false }) { id ->
                transfer(DeviceWire.ping(id))
            }
        }
    }

    fun dispose() {
        reader?.cancel()
    }

    suspend fun list(path: String): List<DeviceFile> = queue.withLock {
        val valid = DevicePath.directory(path)
        requireDirectory(valid)
        val replies = sendAndAwait(DeviceReplyKind.LIST, abortOnCancel = { false }) { id ->
            transfer(DeviceWire.list(id, valid))
        }
        replies.flatMap { it.files }.also { files ->
            if (files.map { it.name }.toSet().size != files.size) invalidResponse("Duplicate directory entry")
            if (files.any { it.name.isEmpty() }) invalidResponse("Missing directory entry name")
        }
    }

    suspend fun read(path: String): ByteArray = queue.withLock {
        val valid = DevicePath.file(path)
        val size = requireFile(valid).size
        require(size <= MAX_REPLIES * 512L) { "File exceeds the $MAX_REPLIES-reply read limit" }
        val chunks = sendAndAwait(DeviceReplyKind.READ, abortOnCancel = { false }) { id ->
            transfer(DeviceWire.read(id, valid))
        }
        val result = ByteArrayOutputStream()
        chunks.forEach { reply ->
            if (result.size() + reply.data.size > size) invalidResponse("Read exceeds stat size")
            result.write(reply.data, 0, reply.data.size)
        }
        if (result.size().toLong() != size) invalidResponse("Read shorter than stat size")
        result.toByteArray()
    }

    suspend fun delete(path: String, recursive: Boolean = false) = queue.withLock {
        val valid = DevicePath.file(path)
        val stat = stat(valid)
        if (stat.directory && !recursive) throw DeviceStatus(18)
        if (!stat.directory && recursive) throw DeviceStatus(8)
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.delete(id, valid, recursive))
        }
    }

    /** Destination absence is a best-effort preflight, not an atomic no-overwrite guarantee. */
    suspend fun rename(oldPath: String, newPath: String) = queue.withLock {
        val old = DevicePath.file(oldPath)
        val new = DevicePath.file(newPath)
        require(old != new) { "Source and destination must differ" }
        stat(old)
        requireAbsent(new)
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.rename(id, old, new))
        }
    }

    suspend fun mkdir(path: String) = queue.withLock {
        val valid = DevicePath.file(path)
        requireAbsent(valid)
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.mkdir(id, valid))
        }
    }

    suspend fun startApp(path: String, args: String = "") = queue.withLock {
        val valid = DevicePath.file(path)
        val safeArgs = DevicePath.args(args)
        requireFile(valid)
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.appStart(id, valid, safeArgs))
        }
    }

    suspend fun loadFile(path: String) = queue.withLock {
        val valid = DevicePath.file(path)
        requireFile(valid)
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.appLoadFile(id, valid))
        }
    }

    /** One GUI event only. PRESS and RELEASE are separate requests and can be interrupted. */
    suspend fun button(key: DeviceButtonKey, type: DeviceButtonType) = queue.withLock {
        currentCoroutineContext().ensureActive()
        sendAndAwait(DeviceReplyKind.EMPTY, abortOnCancel = { writeStarted }) { id ->
            transfer(DeviceWire.button(id, key.ordinal, type.ordinal))
        }
    }

    private suspend fun stat(path: String): DeviceFile {
        val replies = sendAndAwait(DeviceReplyKind.STAT, abortOnCancel = { false }) { id ->
            transfer(DeviceWire.stat(id, path))
        }
        if (replies.size != 1 || replies.single().file == null) invalidResponse("Invalid stat response")
        return replies.single().file!!
    }

    private suspend fun requireFile(path: String): DeviceFile {
        val file = stat(path)
        require(!file.directory) { "Not a file: $path" }
        return file
    }

    private suspend fun requireDirectory(path: String) {
        val directory = stat(path)
        require(directory.directory) { "Not a directory: $path" }
    }

    // Best effort only: another writer can create the destination after this stat.
    private suspend fun requireAbsent(path: String) {
        try {
            stat(path)
            throw DeviceStatus(6) // ERROR_STORAGE_EXIST
        } catch (status: DeviceStatus) {
            if (status.code != 7) throw status // ERROR_STORAGE_NOT_EXIST is the only free result.
        }
    }

    private fun invalidResponse(message: String): Nothing {
        port.abort("Device stream interrupted")
        throw LinkError(message)
    }

    private suspend fun transfer(frame: ByteArray) {
        var offset = 0
        try {
            withTimeout(12000) {
                while (offset < frame.size) {
                    if (port.usesCredits) {
                        credits.tryReceive().getOrNull()?.let { remaining = it }
                        while (remaining == 0) remaining = withTimeout(3500) { credits.receive() }
                    }
                    if (reader?.isActive != true) throw LinkError("Link closed")
                    currentCoroutineContext().ensureActive()
                    val available = if (port.usesCredits) remaining else frame.size - offset
                    val n = minOf(available, frame.size - offset, port.chunkSize.coerceIn(1, 243))
                    // Cancellation inside send cannot prove that the device received nothing.
                    writeStarted = true
                    port.send(frame.copyOfRange(offset, offset + n))
                    if (port.usesCredits) remaining -= n
                    offset += n
                }
            }
        } catch (e: Exception) {
            if (writeStarted || e !is CancellationException) port.abort(
                if (port.usesCredits) "Interrupted Bluetooth write" else "Interrupted USB write"
            )
            throw e
        }
    }

    private suspend fun sendAndAwait(
        kind: DeviceReplyKind,
        abortOnCancel: () -> Boolean,
        send: suspend (Int) -> Unit,
    ): List<DeviceReply> {
        val id = nextId
        nextId = if (id == Int.MAX_VALUE) 1 else id + 1
        expected = id
        writeStarted = false
        val result = mutableListOf<DeviceReply>()
        return try {
            send(id)
            withTimeout(if (kind == DeviceReplyKind.LIST || kind == DeviceReplyKind.READ) 12_000L else 5_000L) {
                var entries = 0
                while (true) {
                    val reply = replies.receive()
                    if (reply.id != id) continue
                    if (kind == DeviceReplyKind.STAT && reply.status == 7 && (reply.more || reply.kind != DeviceReplyKind.EMPTY))
                        throw LinkError("Incomplete storage status")
                    if (reply.status != 0) throw DeviceStatus(reply.status)
                    require(reply.kind == kind) { "Unexpected device response" }
                    if (kind != DeviceReplyKind.LIST && kind != DeviceReplyKind.READ) {
                        require(!reply.more) { "Unexpected acknowledgement continuation" }
                    }
                    require(!reply.more || result.size + 1 < MAX_REPLIES) { "Too many device responses" }
                    entries += reply.files.size
                    require(entries <= 4096) { "Too many directory entries" }
                    result += reply
                    if (!reply.more) break
                }
            }
            result
        } catch (status: DeviceStatus) {
            throw status
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException && currentCoroutineContext().isActive) {
                port.abort("No response from your Flipper")
                throw LinkError("Device timed out")
            }
            if (abortOnCancel()) port.abort("Interrupted device request")
            throw e
        } catch (e: LinkError) {
            port.abort("Device stream interrupted")
            throw e
        } catch (e: IllegalArgumentException) {
            port.abort("Device stream interrupted")
            throw LinkError(e.message ?: "Invalid device response")
        } finally {
            expected = 0
        }
    }
}
