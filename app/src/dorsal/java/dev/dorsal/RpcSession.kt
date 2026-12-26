package dev.dorsal

import dev.dorsal.wire.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.LocalDateTime

internal sealed interface Packet {
    data class Credit(val bytes: Int) : Packet
    data class Data(val bytes: ByteArray) : Packet
}

internal interface SerialPort {
    val chunkSize: Int
    // GATT grants absolute byte credits. USB bulk transfers use endpoint backpressure.
    val usesCredits: Boolean get() = true
    suspend fun start(): Int
    suspend fun send(bytes: ByteArray)
    suspend fun next(): Packet
    fun abort(reason: String)
}

internal class DeviceStatus(val code: Int) : IOException("Flipper returned status $code")

/** One writer per session. All RPC data, including virtual screens, shares the same transport.
 * A lost acknowledgement makes the remainder ambiguous, so never retry a partial frame. */
internal class RpcSession(private val port: SerialPort) {
    private val queue = Mutex()
    private val credits = Channel<Int>(Channel.CONFLATED)
    private val replies = Channel<Reply>(128)
    private val decoder = Decoder()
    private var remaining = 0
    private var nextId = 1
    private var reader: Job? = null
    private var expected = 0
    var onButton: ((Key) -> Unit)? = null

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
                        if (reply.key != null) onButton?.invoke(reply.key)
                        else if (reply.id != 0 && reply.id == expected) {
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
        query(Query.PING)
    }

    fun dispose() {
        onButton = null
        reader?.cancel()
    }

    private suspend fun transfer(
        frame: ByteArray,
        beforeSend: (() -> Unit)? = null,
        forgeId: Int? = null
    ) {
        var offset = 0
        var started = false
        try {
            withTimeout(12000) {
                while (offset < frame.size) {
                    if (port.usesCredits) {
                        credits.tryReceive().getOrNull()?.let { remaining = it }
                        while (remaining == 0) remaining = withTimeout(3500) { credits.receive() }
                    }
                    // Check after the suspension. A grant that raced with disconnect
                    // never authorizes a write on the retired session.
                    if (reader?.isActive != true) throw LinkError("Link closed")
                    // An error on a prior part resets the Flipper's open file. Sending a later
                    // part after that response would start a new file instead of appending.
                    if (forgeId != null) rejectEarlyReply(forgeId)
                    // Back or Stop may arrive while waiting for credit. Once a frame
                    // starts, finish it and await its acknowledgement.
                    if (!started) {
                        beforeSend?.invoke()
                        started = true
                    }
                    val available = if (port.usesCredits) remaining else frame.size - offset
                    val n = minOf(available, frame.size - offset, port.chunkSize.coerceIn(1, 243))
                    if (port.usesCredits) remaining -= n // Credit can arrive before the write ack.
                    port.send(frame.copyOfRange(offset, offset + n))
                    offset += n
                }
            }
        } catch (e: Exception) {
            if (started || e is TimeoutCancellationException) port.abort(
                if (port.usesCredits) "Interrupted Bluetooth write" else "Interrupted USB write"
            )
            throw e
        }
    }

    suspend fun query(query: Query) = request(query.kind) { Wire.query(it, query) }

    /** Keep all path checks and the one argument-free launch in the same serial operation. */
    suspend fun launchInstalled(app: CatalogApp): Boolean = queue.withLock {
        for (variant in 0 until app.variants) {
            val stat = try {
                exchange(Kind.STAT) { Wire.appStat(it, app, variant) }
            } catch (status: DeviceStatus) {
                if (status.code == 7) continue // This exact path does not exist.
                throw status
            }
            if (stat["type"] != "file" || (stat["size"]?.toLongOrNull() ?: 0L) <= 0L) continue
            currentCoroutineContext().ensureActive()
            exchange(Kind.EMPTY) { Wire.appStart(it, app, variant) }
            return@withLock true
        }
        false
    }

    suspend fun createReport(report: HealthReport, checkpoint: () -> Unit = {}): Boolean = queue.withLock {
        // The firmware's write command truncates existing files. A successful stat
        // or any ambiguous reply must never lead to a write.
        try {
            exchange(Kind.STAT, checkpoint) { Wire.reportStat(it, report) }
            return@withLock false
        } catch (status: DeviceStatus) {
            if (status.code != 7) throw status // ERROR_STORAGE_NOT_EXIST
        }
        currentCoroutineContext().ensureActive()
        exchange(Kind.EMPTY, checkpoint) { Wire.reportWrite(it, report) }
        true
    }

    /** Only a complete ERROR_STORAGE_NOT_EXIST reply means a path is free. */
    private suspend fun probeForge(file: ForgeFile, folder: Boolean): Map<String, String>? =
        try {
            exchange(Kind.STAT) { Wire.forgeStat(it, file, folder) }
        } catch (status: DeviceStatus) {
            if (status.code != 7) throw status
            null
        }

    /** Keep the storage check, directory preparation, write and verification in one queue slot.
     * Firmware opens the file with CREATE_ALWAYS. Neither write nor rename offers exclusive
     * creation against a second writer outside this session. */
    internal suspend fun submitForge(
        file: ForgeFile,
        beforeWrite: () -> Unit,
        onStart: () -> Unit
    ) = queue.withLock {
        currentCoroutineContext().ensureActive()
        val storage = exchange(Kind.STORAGE) { Wire.query(it, Query.EXTERNAL) }
        if ((storage["total"]?.toLongOrNull() ?: 0) <= 0)
            throw ForgeTransferError("Insert a ready SD card in your Flipper.")
        if ((storage["free"]?.toLongOrNull() ?: 0) < file.size)
            throw ForgeTransferError("Free up space on the SD card and try again.")
        var folder = probeForge(file, folder = true)
        if (folder == null) {
            currentCoroutineContext().ensureActive()
            try {
                // The user may have pressed Back during the folder probe. The first
                // device change can be directory creation, before any file bytes.
                exchange(Kind.EMPTY, beforeWrite) { Wire.forgeMkdir(it, file) }
            } catch (status: DeviceStatus) {
                if (status.code != 6) throw status // An app may have created its folder too.
            }
            folder = probeForge(file, folder = true)
        }
        if (folder?.get("type") != "directory")
            throw ForgeTransferError("Can’t open ${file.folder} on the SD card. Check that folder on your Flipper.")
        if (probeForge(file, folder = false) != null)
            throw ForgeTransferError("${file.name} already exists on your Flipper. Choose a different name.")

        currentCoroutineContext().ensureActive()
        var started = false
        sendAndAwait(Kind.EMPTY, abortOnCancel = { started }) { id ->
            // Firmware keeps the file open across consecutive parts with one command ID.
            // Success is acknowledged only once, after the last part. Errors can arrive early.
            for (frame in Wire.forgeWrites(id, file)) {
                if (started) yield()
                val job = currentCoroutineContext().job
                transfer(frame, beforeSend = {
                    job.ensureActive()
                    if (!started) {
                        beforeWrite()
                        onStart()
                        started = true
                    }
                }, forgeId = id)
            }
        }
        val saved = probeForge(file, folder = false)
        if (saved?.get("type") != "file" || saved["size"]?.toLongOrNull() != file.size.toLong())
            throw ForgeTransferError("The saved file size doesn’t match. Check ${file.path} on your Flipper.")
        val digest = exchange(Kind.CHECKSUM) { Wire.forgeChecksum(it, file) }
        if (!file.matchesDeviceChecksum(digest["md5"]))
            throw ForgeTransferError("The saved contents don’t match. Check ${file.path} on your Flipper.")
    }

    private fun rejectEarlyReply(id: Int) {
        while (true) {
            val pending = replies.tryReceive()
            if (pending.isClosed) throw LinkError("Device disconnected during file transfer")
            val reply = pending.getOrNull() ?: return
            if (reply.id != id) continue
            if (reply.status != 0 && reply.kind == Kind.EMPTY && !reply.more) throw DeviceStatus(reply.status)
            throw LinkError("Premature storage acknowledgement")
        }
    }

    suspend fun locate() = request(Kind.EMPTY, Wire::locate)
    suspend fun syncClock() = request(Kind.EMPTY) { Wire.sync(it, LocalDateTime.now()) }
    suspend fun startScreen(frame: ByteArray) = request(Kind.EMPTY) { Wire.start(it, frame) }
    suspend fun stopScreen() = request(Kind.EMPTY) { Wire.stop(it) }
    suspend fun draw(frame: ByteArray) = queue.withLock { transfer(Wire.draw(frame)) }

    private suspend fun request(kind: Kind, build: (Int) -> ByteArray): Map<String, String> = queue.withLock {
        exchange(kind, build = build)
    }

    private suspend fun exchange(
        kind: Kind,
        beforeSend: (() -> Unit)? = null,
        build: (Int) -> ByteArray
    ): Map<String, String> {
        // Cancelling before the first byte (for example while awaiting credit)
        // leaves no ambiguous acknowledgement and doesn't require a reconnect.
        var started = false
        return sendAndAwait(kind, abortOnCancel = { started && kind == Kind.EMPTY }) { id ->
            transfer(build(id), beforeSend = {
                beforeSend?.invoke()
                started = true
            })
        }
    }

    private suspend fun sendAndAwait(
        kind: Kind,
        abortOnCancel: () -> Boolean,
        send: suspend (Int) -> Unit
    ): Map<String, String> {
        val id = nextId
        nextId = if (id == Int.MAX_VALUE) 1 else id + 1
        val result = mutableMapOf<String, String>()
        expected = id
        return try {
            send(id)
            // Firmware and power properties arrive as separate acknowledged indications.
            val many = kind == Kind.DEVICE || kind == Kind.POWER
            withTimeout(if (many) 12_000L else 5_000L) {
                var count = 0
                while (true) {
                    val reply = if (many) withTimeout(5_000L) { replies.receive() } else replies.receive()
                    if (reply.id != id) continue
                    if (kind == Kind.STAT && reply.status == 7 && (reply.more || reply.kind != Kind.EMPTY))
                        throw LinkError("Incomplete storage status")
                    if (reply.status != 0) throw DeviceStatus(reply.status)
                    if ((kind == Kind.STAT || kind == Kind.EMPTY || kind == Kind.CHECKSUM || kind == Kind.STORAGE) && reply.more)
                        throw LinkError("Unexpected acknowledgement continuation")
                    if (++count > 128 || reply.kind != kind) throw LinkError("Unexpected device response")
                    result.putAll(reply.values)
                    if (!reply.more) break
                }
            }
            result
        } catch (status: DeviceStatus) {
            throw status
        } catch (_: TimeoutCancellationException) {
            port.abort("No response from your Flipper")
            currentCoroutineContext().ensureActive() // Preserve a caller's deadline.
            throw LinkError("Device timed out")
        } catch (e: CancellationException) {
            if (abortOnCancel()) port.abort("Interrupted device request")
            throw e
        } catch (e: LinkError) {
            port.abort("Device stream interrupted")
            throw e
        } finally {
            expected = 0
        }
    }
}
