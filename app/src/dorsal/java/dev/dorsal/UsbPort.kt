package dev.dorsal

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

internal interface UsbLink : SerialPort, AutoCloseable {
    val device: FlipperDevice
    override val usesCredits get() = false
    suspend fun awaitClosed(): String
}

/** One bounded native operation per call. A timeout on an idle input pipe returns null. */
internal interface UsbPipe : AutoCloseable {
    fun read(): ByteArray?
    fun write(bytes: ByteArray, offset: Int, length: Int): Int
}

private const val RPC_START = "start_rpc_session\r"
private const val USB_START_ERROR = "Unlock your Flipper, close other USB apps and return to its home screen."

/** Start the firmware's binary RPC mode once. No user text is ever written to the shell. */
internal class UsbPort(
    override val device: FlipperDevice,
    private val pipe: UsbPipe,
    private val released: CompletableDeferred<Unit> = CompletableDeferred(),
) : UsbLink {
    override val chunkSize = 64
    private val stopped = CompletableDeferred<String>()
    private val starting = AtomicBoolean()
    private val input = Mutex()
    private val output = Mutex()

    override suspend fun start(): Int {
        check(starting.compareAndSet(false, true))
        try {
            val ready = withTimeoutOrNull(5_000L) {
                withContext(Dispatchers.IO) {
                    // Firmware generates a welcome banner when DTR rises, then echoes
                    // this one command. Neither belongs in the protobuf decoder.
                    expect(">: ", 8192)
                    writeAll(RPC_START.encodeToByteArray())
                    expect(RPC_START + "\n", 128)
                    true
                }
            }
            if (ready != true) throw LinkError(USB_START_ERROR)
            return 0 // CDC has no GATT credit counter. RpcSession verifies its first ping.
        } catch (_: Exception) {
            abort(USB_START_ERROR)
            currentCoroutineContext().ensureActive()
            throw LinkError(stopped.await())
        }
    }

    private suspend fun expect(marker: String, limit: Int) {
        val expected = marker.encodeToByteArray()
        var position = 0
        var count = 0
        while (true) {
            val bytes = readPacket()
            count += bytes.size
            if (count > limit) throw LinkError(USB_START_ERROR)
            for ((i, b) in bytes.withIndex()) {
                position = when (b) {
                    expected[position] -> position + 1
                    expected[0] -> 1
                    else -> 0
                }
                if (position == expected.size) {
                    // No binary reply is expected before the first RPC request.
                    if (i != bytes.lastIndex) throw LinkError(USB_START_ERROR)
                    return
                }
            }
        }
    }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (stopped.isCompleted) throw LinkError(stopped.await())
    }

    private suspend fun readPacket(): ByteArray = input.withLock {
        var data: ByteArray?
        var emptyPackets = 0
        do {
            checkActive()
            data = pipe.read()
            // VCP sends one zero-length packet after a full-size transfer. A
            // stream of empty completions is a stalled endpoint, not idle time.
            if (data != null && data.isEmpty() && ++emptyPackets > 8)
                throw LinkError("USB stopped responding. Check the cable and reconnect.")
        } while (data == null || data.isEmpty())
        checkActive()
        data
    }

    private suspend fun writeAll(bytes: ByteArray) = output.withLock {
        var offset = 0
        while (offset < bytes.size) {
            checkActive()
            val length = bytes.size - offset
            val written = pipe.write(bytes, offset, length)
            if (written !in 1..length) throw LinkError("USB write failed. Reconnect your Flipper.")
            offset += written
        }
        checkActive()
    }

    override suspend fun next(): Packet = withContext(Dispatchers.IO) {
        try {
            Packet.Data(readPacket())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            abort("USB connection lost. Check the cable and reconnect.")
            throw LinkError(stopped.await())
        }
    }

    override suspend fun send(bytes: ByteArray) = withContext(Dispatchers.IO) {
        try {
            writeAll(bytes)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            abort("USB write failed. Check the file on your Flipper before retrying.")
            throw LinkError(stopped.await())
        }
    }

    override fun abort(reason: String) {
        if (!stopped.complete(reason)) return
        // Do not block the UI or close a native request under an active requestWait.
        // Run even after the activity's scope was cancelled. Both I/O calls are bounded.
        CoroutineScope(Dispatchers.IO).launch {
            try {
                input.withLock { output.withLock { runCatching { pipe.close() } } }
            } finally {
                released.complete(Unit)
            }
        }
    }

    override fun close() = abort("USB connection closed.")
    override suspend fun awaitClosed(): String = stopped.await().also { released.await() }
}
