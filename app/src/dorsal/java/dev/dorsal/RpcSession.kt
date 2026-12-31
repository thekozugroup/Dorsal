package dev.dorsal

import dev.dorsal.wire.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.LocalDateTime
import java.security.SecureRandom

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

internal enum class DemoResult { APPROVED, CANCELLED, EXPIRED, REJECTED }

internal data class BridgeStatus(val target: Int, val result: Int, val operation: Int, val state: Int)
internal data class NfcScanResult(val status: Int, val result: Int, val protocols: List<Int>) {
    val detected get() = status == 0 && result == 0 && protocols.isNotEmpty()
}
internal data class NfcSaveResult(val status: Int, val result: Int, val path: String) {
    val saved get() = status == 0 && result == 0 && path.isNotEmpty()
}
internal data class NfcHandshakeResult(val status: Int, val result: Int, val pairs: Int, val path: String) {
    val saved get() = status == 0 && result == 0 && pairs in 1..5 && path.isNotEmpty()
}
internal data class LfSaveResult(val status: Int, val result: Int, val protocol: String, val path: String) {
    val saved get() = status == 0 && result == 0 && protocol.isNotEmpty() && path.isNotEmpty()
}
internal data class LfScanResult(val status: Int, val result: Int, val protocol: String) {
    val detected get() = status == 0 && result == 0 && protocol.isNotEmpty()
}
internal data class LfRawResult(val status: Int, val result: Int, val path: String) {
    val saved get() = status == 0 && result == 0 && path.isNotEmpty()
}

private class BridgeRun {
    val token = SecureRandom().let { random -> generateSequence { random.nextInt() }.first { it != 0 } }
    val started = CompletableDeferred<Unit>()
    var nonce = 0
    var correlation = 0
    @Volatile var pending: Pending? = null
    @Volatile var statusPending: StatusPending? = null

    class StatusPending(val correlation: Int, val target: Int) {
        val response = CompletableDeferred<BridgeResponse>()
    }

    class Pending(
        val correlation: Int, val nonce: Int, val demo: Wire.Demo?,
        val scan: Boolean = false, val save: Boolean = false, val handshake: Boolean = false,
        val lfSave: Boolean = false, val lfScan: Boolean = false, val lfRaw: Boolean = false,
        val lfRawPsk: Boolean = false
    ) {
        val response = CompletableDeferred<BridgeResponse>()
        @Volatile var sent = false
        var cancelling = false
        var result: DemoResult? = null
        var scanResult: NfcScanResult? = null
        var saveResult: NfcSaveResult? = null
        var handshakeResult: NfcHandshakeResult? = null
        var lfResult: LfSaveResult? = null
        var lfScanResult: LfScanResult? = null
        var lfRawResult: LfRawResult? = null
        var lfRawPskResult: LfRawResult? = null
        var capabilities = 0

        fun accept(frame: BridgeResponse) {
            if (!sent || response.isCompleted || frame.correlation != correlation || frame.expired()) return
            val data = frame.payload
            when {
                demo == null && !scan && !save && !handshake && !lfSave && !lfScan && !lfRaw && !lfRawPsk -> {
                    if (frame.operation != 1 || data.get().toInt() != 1 || data.short.toInt() !in 16..512) return
                    capabilities = data.int
                    if (capabilities !in 0..31) return
                }
                scan -> {
                    if (frame.operation != 5 || frame.nonce != nonce || data.remaining() < 6) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val count = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || count > 16 || data.remaining() != count) return
                    val protocols = List(count) { data.get().toInt() and 255 }
                    if (protocols.any { it !in 0..15 }) return
                    if (status == 0 && (result != 0 || count == 0)) return
                    if (status != 0 && count != 0) return
                    scanResult = NfcScanResult(status, result, protocols)
                }
                save -> {
                    if (frame.operation != 6 || frame.nonce != nonce || data.remaining() < 6) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val length = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || length !in 0..63 || data.remaining() != length) return
                    val pathBytes = ByteArray(length)
                    data.get(pathBytes)
                    val path = pathBytes.toString(Charsets.UTF_8)
                    if (path.any { it !in ' '..'~' }) return
                    if (status == 0 && result == 0) {
                        if (!path.startsWith("/ext/nfc/Dorsal-") || !path.endsWith(".nfc")) return
                    } else if (path.isNotEmpty()) return
                    saveResult = NfcSaveResult(status, result, path)
                }
                handshake -> {
                    if (frame.operation != 7 || frame.nonce != nonce || data.remaining() < 7) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val pairs = data.get().toInt() and 255
                    val length = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || pairs !in 0..5 ||
                        length !in 0..63 || data.remaining() != length) return
                    val pathBytes = ByteArray(length)
                    data.get(pathBytes)
                    val path = pathBytes.toString(Charsets.UTF_8)
                    if (path.any { it !in ' '..'~' }) return
                    if (status == 0 && result == 0) {
                        if (pairs !in 1..5) return
                        if (!path.startsWith("/ext/nfc/Dorsal-") || !path.endsWith(".txt")) return
                    } else if (path.isNotEmpty()) return
                    handshakeResult = NfcHandshakeResult(status, result, pairs, path)
                }
                lfSave -> {
                    if (frame.operation != 8 || frame.nonce != nonce || data.remaining() < 7) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val nameLen = data.get().toInt() and 255
                    val pathLen = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || nameLen !in 0..31 ||
                        pathLen !in 0..63 || data.remaining() != nameLen + pathLen) return
                    val nameBytes = ByteArray(nameLen)
                    data.get(nameBytes)
                    val pathBytes = ByteArray(pathLen)
                    data.get(pathBytes)
                    val protocol = nameBytes.toString(Charsets.UTF_8)
                    val path = pathBytes.toString(Charsets.UTF_8)
                    if (protocol.any { it !in ' '..'~' } || path.any { it !in ' '..'~' }) return
                    if (status == 0 && result == 0) {
                        if (protocol.isEmpty() || pathLen !in 1..63) return
                        if (!path.startsWith("/ext/lfrfid/Dorsal-") || !path.endsWith(".rfid")) return
                    } else if (path.isNotEmpty()) return
                    lfResult = LfSaveResult(status, result, protocol, path)
                }
                lfScan -> {
                    if (frame.operation != 9 || frame.nonce != nonce || data.remaining() < 6) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val nameLen = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || nameLen !in 0..31 ||
                        data.remaining() != nameLen) return
                    if (status == 0 && (result != 0 || nameLen == 0)) return
                    if (status != 0 && nameLen != 0) return
                    val nameBytes = ByteArray(nameLen)
                    data.get(nameBytes)
                    val protocol = nameBytes.toString(Charsets.UTF_8)
                    if (protocol.any { it !in ' '..'~' }) return
                    lfScanResult = LfScanResult(status, result, protocol)
                }
                lfRaw || lfRawPsk -> {
                    if (frame.operation != 10 || frame.nonce != nonce || data.remaining() < 6) return
                    val status = frame.status
                    if (data.int != correlation) return
                    val result = data.get().toInt() and 255
                    val length = data.get().toInt() and 255
                    if (status !in 0..9 || result !in 0..4 || length !in 0..63 || data.remaining() != length) return
                    val pathBytes = ByteArray(length)
                    data.get(pathBytes)
                    val path = pathBytes.toString(Charsets.UTF_8)
                    if (path.any { it !in ' '..'~' }) return
                    if (status == 0 && result == 0) {
                        if (length !in 1..63) return
                        val extension = if (lfRawPsk) ".psk" else ".ask"
                        if (!path.startsWith("/ext/lfrfid/Dorsal-") || !path.endsWith(extension)) return
                    } else if (path.isNotEmpty()) return
                    if (lfRawPsk) lfRawPskResult = LfRawResult(status, result, path)
                    else lfRawResult = LfRawResult(status, result, path)
                }
                else -> {
                    if (frame.operation != 4 || frame.nonce != nonce || data.int != correlation) return
                    val code = data.get().toInt()
                    if (code !in 0..4 || (data.get().toInt() and 255) != demo!!.color ||
                        (data.short.toInt() and 65535) != demo.count || data.int != demo.digest) return
                    if (code == 0 && (frame.status == 0 || frame.status == 7)) return
                    result = when (code) {
                        1 -> if (frame.status == 0) DemoResult.APPROVED else DemoResult.REJECTED
                        2 -> DemoResult.CANCELLED
                        3 -> DemoResult.EXPIRED
                        else -> DemoResult.REJECTED
                    }
                }
            }
            response.complete(frame)
        }
    }

    fun close() {
        started.completeExceptionally(LinkError("Bridge closed"))
        pending?.response?.completeExceptionally(LinkError("Bridge closed"))
        statusPending?.response?.completeExceptionally(LinkError("Bridge closed"))
    }
}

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
    @Volatile private var expected = 0
    @Volatile private var bridge: BridgeRun? = null
    private enum class RpcAppKind { INFRARED, NFC }
    private class AppState(
        val kind: RpcAppKind? = null,
        val size: Long? = null,
        val started: CompletableDeferred<Boolean> = CompletableDeferred()
    )
    @Volatile private var appState = AppState()
    private fun resetApp(next: AppState = AppState()) {
        val old = appState
        appState = next
        old.started.complete(false)
    }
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
                        if (reply.id == 0 && reply.kind == Kind.APP_STATE) {
                            val state = appState
                            if (reply.values["state"] != "1" || state.kind == null || state.size == null ||
                                !state.started.complete(true))
                                resetApp()
                            if (reply.values["state"] == "1") bridge?.started?.complete(Unit) else closeBridge()
                        } else if (reply.id == 0 && reply.kind == Kind.APP_DATA) {
                            val run = bridge
                            val frame = reply.bridge
                            if (run != null && frame != null && frame.token == run.token) {
                                val status = run.statusPending
                                if (frame.operation == 3 && status != null && frame.correlation == status.correlation)
                                    status.response.complete(frame)
                                else run.pending?.accept(frame)
                            }
                        } else if (reply.key != null) onButton?.invoke(reply.key)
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
                resetApp()
                closeBridge()
                credits.close(LinkError("Link closed"))
                replies.close(LinkError("Link closed"))
            }
        }
        query(Query.PING)
    }

    fun dispose() {
        resetApp()
        closeBridge()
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

    @Synchronized private fun closeBridge(run: BridgeRun? = bridge) {
        if (bridge === run) bridge = null
        run?.close()
    }

    /** Returns advertised capabilities, not authentication or enrollment. */
    suspend fun bridgeHello(): Int = bridgeExchange(null).capabilities

    suspend fun reviewDemo(color: Int, count: Int, ttl: Int = 30000): DemoResult =
        checkNotNull(bridgeExchange(Wire.Demo(color, count, ttl)).result)

    /** Read-only NFC family detection; never returns card contents or writes a file. */
    suspend fun scanNfc(ttl: Int = 12000): NfcScanResult {
        require(ttl in 1..15000)
        return checkNotNull(bridgeRequest(null, true, ttl).scanResult)
    }

    /** Read and save a supported NFC card to a fresh Flipper file; requires helper support. */
    suspend fun saveNfc(ttl: Int = 15000): NfcSaveResult {
        require(ttl in 1..15000)
        return checkNotNull(bridgeRequest(null, false, ttl, true).saveResult)
    }

    /** Emulate a temporary MIFARE Classic card and save reader authentication nonce pairs; requires helper support. */
    suspend fun captureHandshake(ttl: Int = 15000): NfcHandshakeResult {
        require(ttl in 1..15000)
        return checkNotNull(bridgeRequest(null, false, ttl, handshake = true).handshakeResult)
    }

    /** Read a 125 kHz RFID fob and save it to a fresh Flipper file; requires helper support. */
    suspend fun saveLfFob(ttl: Int = 15000): LfSaveResult {
        require(ttl in 1..15000)
        return checkNotNull(bridgeRequest(null, false, ttl, lfSave = true).lfResult)
    }

    /** Read-only 125 kHz RFID protocol detection; returns only the decoded protocol name. */
    suspend fun scanLfFob(ttl: Int = 15000): LfScanResult {
        require(ttl in 1..15000)
        return checkNotNull(bridgeRequest(null, false, ttl, lfScan = true).lfScanResult)
    }

    /** Capture up to five seconds of raw 125 kHz ASK signal to a fresh .ask file; requires helper support. */
    suspend fun saveLfRaw(ttl: Int = 8000, psk: Boolean = false): LfRawResult {
        require(ttl in 1..15000)
        val pending = bridgeRequest(null, false, ttl, lfRaw = !psk, lfRawPsk = psk)
        return checkNotNull(if (psk) pending.lfRawPskResult else pending.lfRawResult)
    }

    /** Launch the helper only for this scan when it is not already running, then close it again. */
    suspend fun detectNfcCard(ttl: Int = 12000): NfcScanResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            scanNfc(ttl)
        } finally {
            if (!already) exitBridge()
        }
    }

    suspend fun saveNfcWithHelper(ttl: Int = 15000): NfcSaveResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            saveNfc(ttl)
        } finally {
            if (!already) exitBridge()
        }
    }

    suspend fun captureHandshakeWithHelper(ttl: Int = 15000): NfcHandshakeResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            captureHandshake(ttl)
        } finally {
            if (!already) exitBridge()
        }
    }

    suspend fun saveLfFobWithHelper(ttl: Int = 15000): LfSaveResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            saveLfFob(ttl)
        } finally {
            if (!already) exitBridge()
        }
    }

    suspend fun detectLfFobWithHelper(ttl: Int = 15000): LfScanResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            scanLfFob(ttl)
        } finally {
            if (!already) exitBridge()
        }
    }

    suspend fun saveLfRawWithHelper(ttl: Int = 8000, psk: Boolean = false): LfRawResult? {
        val already = bridge != null
        if (!already) {
            if (!launchBridge()) return null
            try {
                bridgeHello()
            } catch (failure: Exception) {
                exitBridge()
                throw failure
            }
        }
        return try {
            saveLfRaw(ttl, psk)
        } finally {
            if (!already) exitBridge()
        }
    }

    private suspend fun exitBridge() {
        val run = bridge ?: return
        try {
            queue.withLock { exchange(Kind.EMPTY) { Wire.appExit(it) } }
        } catch (failure: Exception) {
            closeBridge(run)
            if (failure !is DeviceStatus || failure.code != 21) throw failure
            return
        }
        val deadline = System.currentTimeMillis() + 2_000
        var busy: String?
        do {
            busy = exchange(Kind.APP_STATUS) { Wire.query(it, Query.APP_STATUS) }["busy"]
            if (busy != "false" && System.currentTimeMillis() < deadline) delay(100)
        } while (busy != "false" && System.currentTimeMillis() < deadline)
        closeBridge(run)
    }

    /** Query without retrying an uncertain operation or changing its state. */
    suspend fun bridgeStatus(target: Int): BridgeStatus {
        require(target != 0)
        val run = bridge ?: throw LinkError("Bridge not launched")
        val pending = queue.withLock {
            check(bridge === run && run.nonce != 0 && run.statusPending == null && run.correlation < Int.MAX_VALUE)
            BridgeRun.StatusPending(++run.correlation, target).also { run.statusPending = it }
        }
        try {
            return withTimeoutOrNull(5000) {
                run.started.await()
                queue.withLock {
                    exchange(Kind.EMPTY, beforeSend = { check(bridge === run) }) { id ->
                        Wire.status(id, run.token, pending.correlation, run.nonce, target)
                    }
                }
                val frame = pending.response.await()
                if (bridge !== run || frame.expired()) throw LinkError("Stale bridge response")
                if (frame.status != 0) throw LinkError("Bridge status rejected")
                val data = frame.payload
                if (data.int != target) throw LinkError("Bridge status target mismatch")
                val result = data.get().toInt()
                val operation = data.short.toInt()
                val state = data.get().toInt()
                if (result !in 0..4 || operation !in listOf(4, 5, 6, 7, 8, 9, 10) || state !in 0..4)
                    throw LinkError("Invalid bridge status")
                BridgeStatus(target, result, operation, state)
            } ?: throw LinkError("Bridge status timed out")
        } finally {
            if (run.statusPending === pending) run.statusPending = null
        }
    }

    private suspend fun bridgeExchange(demo: Wire.Demo?): BridgeRun.Pending =
        bridgeRequest(demo, false, demo?.ttl ?: 5000)

    private suspend fun bridgeRequest(demo: Wire.Demo?, scan: Boolean, ttl: Int, save: Boolean = false,
                                      handshake: Boolean = false, lfSave: Boolean = false,
                                      lfScan: Boolean = false, lfRaw: Boolean = false,
                                      lfRawPsk: Boolean = false): BridgeRun.Pending {
        val run = bridge ?: throw LinkError("Bridge not launched")
        val hello = demo == null && !scan && !save && !handshake && !lfSave && !lfScan && !lfRaw && !lfRawPsk
        val pending = queue.withLock {
            check(bridge === run && run.pending == null)
            check(if (hello) run.nonce == 0 else run.nonce != 0)
            check(run.correlation < Int.MAX_VALUE)
            BridgeRun.Pending(++run.correlation, run.nonce, demo, scan, save, handshake, lfSave, lfScan, lfRaw, lfRawPsk).also { run.pending = it }
        }
        try {
            return withTimeoutOrNull(ttl.toLong()) {
                run.started.await()
                queue.withLock {
                    exchange(Kind.EMPTY, beforeSend = { check(bridge === run); pending.sent = true }) { id ->
                        when {
                            hello -> Wire.hello(id, run.token, pending.correlation)
                            scan -> Wire.nfcScan(id, run.token, pending.correlation, run.nonce, ttl)
                            save -> Wire.nfcSave(id, run.token, pending.correlation, run.nonce, ttl)
                            handshake -> Wire.nfcHandshake(id, run.token, pending.correlation, run.nonce, ttl)
                            lfSave -> Wire.lfSave(id, run.token, pending.correlation, run.nonce, ttl)
                            lfScan -> Wire.lfScan(id, run.token, pending.correlation, run.nonce, ttl)
                            lfRaw || lfRawPsk -> Wire.lfRaw(id, run.token, pending.correlation, run.nonce, ttl, pending.lfRawPsk)
                            else -> Wire.review(id, run.token, pending.correlation, run.nonce, demo!!)
                        }
                    }
                }
                // Release the serial writer after byte acceptance so CANCEL can interrupt a review.
                val frame = pending.response.await()
                if (bridge !== run || frame.expired()) throw LinkError("Stale bridge response")
                if (hello) {
                    if (frame.status != 0) throw LinkError("Bridge handshake rejected")
                    run.nonce = frame.nonce
                }
                pending
            } ?: throw LinkError("Bridge response timed out")
        } catch (failure: Exception) {
            closeBridge(run)
            throw failure
        } finally {
            if (run.pending === pending) run.pending = null
        }
    }

    /** Only the outstanding review's final response can establish cancellation. */
    suspend fun cancelReview() {
        val run = bridge ?: throw LinkError("Bridge closed")
        val target = checkNotNull(run.pending)
        queue.withLock {
            check(bridge === run && run.pending === target && !target.response.isCompleted)
            check(target.sent && target.demo != null && !target.cancelling && run.correlation < Int.MAX_VALUE)
            target.cancelling = true
            try {
                exchange(Kind.EMPTY, beforeSend = { check(bridge === run && !target.response.isCompleted) }) {
                    Wire.cancelReview(it, run.token, ++run.correlation, run.nonce, target.correlation)
                }
            } catch (failure: Exception) {
                closeBridge(run)
                throw failure
            }
        }
    }

    private suspend fun installed(app: InstalledApp): Pair<Int, Long>? {
        val variants = if (app === CatalogApp.IR_REMOTE) 1 downTo 0 else 0 until app.variants
        for (variant in variants) {
            val stat = try {
                exchange(Kind.STAT) { Wire.appStat(it, app, variant) }
            } catch (status: DeviceStatus) {
                if (status.code == 7) continue // This exact path does not exist.
                throw status
            }
            val size = stat["size"]?.toLongOrNull() ?: continue
            if (stat["type"] == "file" && size > 0) return variant to size
        }
        return null
    }

    private suspend fun resolve(action: NativeAction): NativeSnapshot? {
        val state = appState
        val start = action.capability == NativeCapability.START
        if (!start && (state.kind != RpcAppKind.INFRARED || state.size == null || !state.started.isCompleted)) return null
        val (variant, size) = installed(action.app) ?: return null
        if (!start && (!action.app.isRpcInfrared(variant) || size != state.size)) return null
        val status = exchange(Kind.APP_STATUS) { Wire.query(it, Query.APP_STATUS) }
        if (state.kind == RpcAppKind.INFRARED && status["busy"] == "false") resetApp()
        if (status["busy"] != (!start).toString() || appState !== state) return null
        return NativeSnapshot(action, variant, size, state)
    }

    suspend fun proposal(action: NativeAction) = queue.withLock { resolve(action) }

    suspend fun execute(snapshot: NativeSnapshot, valid: () -> Boolean): String = queue.withLock {
        val action = snapshot.action
        val cancelled = "App or approval changed. Nothing ran."
        if (!valid() || resolve(action) != snapshot) return@withLock cancelled
        val start = action.capability == NativeCapability.START
        val run = if (start && action.app.isRpcInfrared(snapshot.variant))
            AppState(RpcAppKind.INFRARED, snapshot.size) else null
        try {
            exchange(Kind.EMPTY, beforeSend = {
                check(valid() && appState === snapshot.generation)
                if (start || action.capability == NativeCapability.EXIT) resetApp(run ?: AppState())
            }) { Wire.appAction(it, action, snapshot.variant) }
            if (run != null && (withTimeoutOrNull(5000) { run.started.await() } != true || appState !== run)) {
                resetApp()
                return@withLock "Infrared RPC start was not confirmed. App controls are unavailable."
            }
            if (start) "Opened ${action.app.title} on your Flipper."
            else "Flipper acknowledged: ${action.title}. No external device change was verified."
        } catch (failure: Exception) {
            if (run != null && appState === run) resetApp()
            if (failure is DeviceStatus) return@withLock "Flipper rejected ${action.title} (status ${failure.code})."
            throw failure
        }
    }

    private suspend fun emulateRpcFile(
        file: ForgeFile,
        app: InstalledApp,
        kind: RpcAppKind,
        valid: () -> Boolean,
        folder: String,
        extension: String,
        appName: String,
        label: String,
        retryAdvice: String,
        loadNounLower: String,
        loadNounTitle: String,
        success: String,
        isRpc: (Int) -> Boolean,
    ): String = queue.withLock {
        val cancelled = "App or approval changed. Nothing ran."
        val validFile = file.folder == folder && file.name.endsWith(extension) &&
            ForgeFile.validTitle(file.name.removeSuffix(extension)) && file.size in 1..4096
        if (!valid() || !validFile) return@withLock cancelled
        val saved = probeForge(file, folder = false)
        if (saved?.get("type") != "file" || saved["size"]?.toLongOrNull() != file.size.toLong())
            return@withLock "Save this $label on your Flipper first."
        val digest = exchange(Kind.CHECKSUM) { Wire.forgeChecksum(it, file) }
        if (!file.matchesDeviceChecksum(digest["md5"]))
            return@withLock "The saved $label differs from this blueprint. $retryAdvice"
        val generation = appState
        val (variant, size) = installed(app) ?: return@withLock "$appName app is unavailable."
        if (!isRpc(variant)) return@withLock "$appName app is unavailable."
        val status = exchange(Kind.APP_STATUS) { Wire.query(it, Query.APP_STATUS) }
        if (appState !== generation || !valid()) return@withLock cancelled
        if (status["busy"] != "false") return@withLock "Close the open Flipper app first."
        val run = AppState(kind, size)
        try {
            exchange(Kind.EMPTY, beforeSend = {
                check(valid() && appState === generation)
                resetApp(run)
            }) { Wire.appStart(it, app, variant) }
        } catch (failure: DeviceStatus) {
            if (appState === run) resetApp()
            return@withLock "Flipper rejected $appName RPC start (status ${failure.code})."
        } catch (failure: Exception) {
            if (appState === run) resetApp()
            throw failure
        }
        if (withTimeoutOrNull(5000) { run.started.await() } != true || appState !== run) {
            resetApp()
            return@withLock "$appName RPC started but APP_STARTED was not confirmed. $loadNounTitle was not loaded."
        }
        if (!valid() || appState !== run) return@withLock cancelled
        try {
            exchange(Kind.EMPTY) { Wire.appLoadFile(it, file.path) }
            success
        } catch (failure: DeviceStatus) {
            if (appState === run) resetApp()
            "Flipper rejected $appName $loadNounLower load (status ${failure.code})."
        } catch (failure: Exception) {
            if (appState === run) resetApp()
            throw failure
        }
    }

    /** Start the fixed RPC-mode NFC app and load one locally validated card, once. */
    internal suspend fun emulateNfc(file: ForgeFile, valid: () -> Boolean): String = emulateRpcFile(
        file, NfcApp, RpcAppKind.NFC, valid, "/ext/nfc", ".nfc", "NFC", "NFC card",
        "Save a new card first.", "card", "Card",
        "Card load acknowledged; physical readback was not verified.", { NfcApp.isRpcNfc(it) })

    /** Start the fixed RPC-mode Infrared app and load one locally validated remote, once. */
    internal suspend fun emulateInfrared(file: ForgeFile, valid: () -> Boolean): String = emulateRpcFile(
        file, CatalogApp.IR_REMOTE, RpcAppKind.INFRARED, valid, "/ext/infrared", ".ir", "Infrared",
        "IR remote", "Save a new remote first.", "remote", "Remote",
        "Remote load acknowledged. No infrared was transmitted; external device change was not verified.",
        { CatalogApp.IR_REMOTE.isRpcInfrared(it) })

    private suspend fun stopRpcApp(kind: RpcAppKind, title: String): String = queue.withLock {
        val run = appState
        if (run.kind != kind || !run.started.isCompleted)
            return@withLock "No $title is running."
        try {
            exchange(Kind.EMPTY) { Wire.appExit(it) }
        } catch (failure: DeviceStatus) {
            if (appState === run) resetApp()
            if (failure.code == 21) return@withLock "No $title is running."
            return@withLock "Flipper rejected stopping $title (status ${failure.code})."
        } catch (failure: Exception) {
            if (appState === run) resetApp()
            throw failure
        }
        // The exit acknowledgement precedes the loader clearing its lock.
        var busy: String?
        val deadline = System.currentTimeMillis() + 2_000
        do {
            busy = exchange(Kind.APP_STATUS) { Wire.query(it, Query.APP_STATUS) }["busy"]
            if (busy != "false" && System.currentTimeMillis() < deadline) delay(100)
        } while (busy != "false" && System.currentTimeMillis() < deadline)
        if (appState === run) resetApp()
        if (busy == "false") "Stopped $title."
        else "$title exit acknowledged, but Flipper still reports the app busy. Check its screen."
    }

    /** Stop the NFC app we started; a repeated stop is harmless and never retried after an error. */
    internal suspend fun stopNfc() = stopRpcApp(RpcAppKind.NFC, "NFC emulation")

    /** Stop the Infrared app we started; a repeated stop is harmless and never retried after an error. */
    internal suspend fun stopInfrared() = stopRpcApp(RpcAppKind.INFRARED, "Infrared remote")

    /** Keep all path checks and the single launch in the same serial operation. */
    suspend fun launchBridge(): Boolean = queue.withLock {
        val app = DorsalBridge
        val (variant, _) = installed(app) ?: return@withLock false
        currentCoroutineContext().ensureActive()
        resetApp()
        closeBridge()
        val run = BridgeRun()
        try {
            exchange(Kind.EMPTY, beforeSend = { bridge = run }) { Wire.appStart(it, app, variant) }
        } catch (failure: Exception) {
            closeBridge(run)
            throw failure
        }
        true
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
