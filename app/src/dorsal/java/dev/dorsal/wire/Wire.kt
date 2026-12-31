package dev.dorsal.wire

import dev.dorsal.DorsalBridge
import dev.dorsal.ForgeFile
import dev.dorsal.HealthReport
import dev.dorsal.InstalledApp
import dev.dorsal.NativeAction
import dev.dorsal.NativeCapability
import dev.dorsal.isRpcInfrared
import dev.dorsal.isRpcNfc
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.time.LocalDateTime

// Field numbers from flipperdevices/flipperzero-protobuf at 1c84fa4.
enum class Kind { EMPTY, PING, DEVICE, POWER, STORAGE, CLOCK, VERSION, BUTTON, UNKNOWN, APP_STATUS, STAT, CHECKSUM, APP_STATE, APP_DATA }

enum class Query(val kind: Kind) {
    PING(Kind.PING),
    DEVICE(Kind.DEVICE),
    POWER(Kind.POWER),
    INTERNAL(Kind.STORAGE),
    EXTERNAL(Kind.STORAGE),
    CLOCK(Kind.CLOCK),
    VERSION(Kind.VERSION),
    DESKTOP(Kind.EMPTY),
    APP_STATUS(Kind.APP_STATUS),
}

/** Device requests are deliberately closed. There is no generic command, path, or input writer. */
object Wire {
    fun query(id: Int, query: Query): ByteArray = when (query) {
        Query.PING -> request(id, 5)
        Query.DEVICE -> request(id, 32)
        Query.POWER -> request(id, 44)
        Query.INTERNAL -> request(id, 28) { bytes(1, "/int/".encodeToByteArray()) }
        Query.EXTERNAL -> request(id, 28) { bytes(1, "/ext/".encodeToByteArray()) }
        Query.CLOCK -> request(id, 35)
        Query.VERSION -> request(id, 39)
        Query.DESKTOP -> request(id, 66)
        Query.APP_STATUS -> request(id, 17)
    }

    fun locate(id: Int) = request(id, 38)

    internal fun hello(id: Int, token: Int, correlation: Int) =
        bridge(id, token, correlation, 1, 0, 5000, ByteArray(0))

    internal class Demo(val color: Int, val count: Int, val ttl: Int) {
        init { require(color in 0..255 && count in 0..999 && ttl in 1..30000) }
        private val parameters = ByteBuffer.allocate(7).putInt(0x44454D4F).put(color.toByte()).putShort(count.toShort()).array()
        val digest = CRC32().apply { update(parameters) }.value.toInt()
        fun payload() = ByteBuffer.allocate(16).put(parameters).put(0).putInt(digest).putInt(ttl).array()
    }

    internal fun review(id: Int, token: Int, correlation: Int, nonce: Int, demo: Demo) =
        bridge(id, token, correlation, 4, nonce, demo.ttl, demo.payload())

    internal fun cancelReview(id: Int, token: Int, correlation: Int, nonce: Int, target: Int): ByteArray {
        require(target != 0 && target != correlation)
        return bridge(id, token, correlation, 2, nonce, 5000, ByteBuffer.allocate(4).putInt(target).array())
    }

    internal fun status(id: Int, token: Int, correlation: Int, nonce: Int, target: Int): ByteArray {
        require(target != 0 && target != correlation)
        return bridge(id, token, correlation, 3, nonce, 5000, ByteBuffer.allocate(4).putInt(target).array())
    }

    internal fun nfcScan(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 5, nonce, ttl, ByteArray(0))
    }

    internal fun nfcSave(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 6, nonce, ttl, ByteArray(0))
    }

    internal fun nfcHandshake(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 7, nonce, ttl, ByteArray(0))
    }

    internal fun lfSave(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 8, nonce, ttl, ByteArray(0))
    }

    internal fun lfScan(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 9, nonce, ttl, ByteArray(0))
    }

    internal fun lfRaw(id: Int, token: Int, correlation: Int, nonce: Int, ttl: Int, psk: Boolean = false): ByteArray {
        require(ttl in 1..15000)
        return bridge(id, token, correlation, 10, nonce, ttl, byteArrayOf(if (psk) 1 else 0))
    }

    private fun bridge(id: Int, token: Int, correlation: Int, operation: Int, nonce: Int, ttl: Int, payload: ByteArray): ByteArray {
        require(token != 0 && correlation != 0 && (nonce == 0) == (operation == 1) && ttl in 1..30000)
        return request(id, 65) {
            bytes(1, ByteBuffer.allocate(24 + payload.size).putInt(0x44420101)
                .putInt(token).putInt(correlation).putShort(operation.toShort()).putShort(payload.size.toShort())
                .putInt(nonce).putInt(ttl).put(payload).array())
        }
    }

    internal fun appStat(id: Int, app: InstalledApp, variant: Int) = request(id, 24) {
        bytes(1, app.path(variant).encodeToByteArray())
    }

    internal fun appStart(id: Int, app: InstalledApp, variant: Int) = request(id, 16) {
        bytes(1, app.path(variant).encodeToByteArray())
        // Only the firmware may expand this literal into a live session context.
        if (app === DorsalBridge || app.isRpcInfrared(variant) || app.isRpcNfc(variant))
            bytes(2, "RPC".encodeToByteArray())
    }

    internal fun appLoadFile(id: Int, path: String) = request(id, 48) {
        bytes(1, path.encodeToByteArray())
    }

    internal fun appExit(id: Int) = request(id, 47)

    internal fun appAction(id: Int, action: NativeAction, variant: Int): ByteArray {
        if (action.capability == NativeCapability.START) return appStart(id, action.app, variant)
        require(action.app.isRpcInfrared(variant))
        return when (action.capability) {
            NativeCapability.EXIT -> request(id, 47)
            NativeCapability.RELEASE -> request(id, 50)
            NativeCapability.PRESS, NativeCapability.TAP -> request(id, if (action.capability == NativeCapability.PRESS) 49 else 75) {
                bytes(1, requireNotNull(action.button).key.encodeToByteArray())
            }
            NativeCapability.START -> error("Handled above")
        }
    }

    internal fun reportStat(id: Int, report: HealthReport) = request(id, 24) {
        bytes(1, report.path.encodeToByteArray())
    }

    internal fun reportWrite(id: Int, report: HealthReport) = request(id, 11) {
        bytes(1, report.path.encodeToByteArray())
        bytes(2, Writer().apply { bytes(4, report.text.encodeToByteArray()) }.toByteArray())
    }

    internal fun forgeStat(id: Int, file: ForgeFile, folder: Boolean = false) = request(id, 24) {
        bytes(1, (if (folder) file.folder else file.path).encodeToByteArray())
    }

    internal fun forgeMkdir(id: Int, file: ForgeFile) = request(id, 13) {
        bytes(1, file.folder.encodeToByteArray())
    }

    internal fun forgeChecksum(id: Int, file: ForgeFile) = request(id, 14) {
        bytes(1, file.path.encodeToByteArray())
    }

    /** PB_Storage.File.data is limited to 512 bytes. A single command ID spans every part. */
    internal fun forgeWrites(id: Int, file: ForgeFile): Sequence<ByteArray> = sequence {
        val data = file.text.encodeToByteArray()
        require(data.size in 1..4096)
        for (start in data.indices step 512) {
            val end = minOf(start + 512, data.size)
            yield(request(id, 11, more = end < data.size) {
                bytes(1, file.path.encodeToByteArray())
                bytes(2, Writer().apply { bytes(4, data.copyOfRange(start, end)) }.toByteArray())
            })
        }
    }

    fun sync(id: Int, phoneTime: LocalDateTime) = request(id, 37) {
        require(phoneTime.year in 2000..2099)
        bytes(1, Writer().apply {
            number(1, phoneTime.hour)
            number(2, phoneTime.minute)
            number(3, phoneTime.second)
            number(4, phoneTime.dayOfMonth)
            number(5, phoneTime.monthValue)
            number(6, phoneTime.year)
            number(7, phoneTime.dayOfWeek.value)
        }.toByteArray())
    }

    fun start(id: Int, frame: ByteArray): ByteArray = request(id, 26) {
        bytes(1, screenFrame(frame))
        number(2, 1) // Forward physical button events from the Flipper while this view is active.
    }

    /** Frame updates have no RPC response. They still use normal GATT write and flow control. */
    fun draw(frame: ByteArray): ByteArray = delimited { bytes(22, screenFrame(frame)) }

    fun stop(id: Int): ByteArray = request(id, 27)

    private fun screenFrame(frame: ByteArray): ByteArray {
        // Firmware copies a complete XBM even for a partial update.
        require(frame.size == Display.SIZE) { "Expected a full 128 × 64 screen" }
        return Writer().apply { bytes(1, frame) }.toByteArray()
    }

    private fun request(id: Int, tag: Int, more: Boolean = false, body: Writer.() -> Unit = {}): ByteArray {
        require(id > 0) { "Command ID zero is reserved for events" }
        return delimited {
            number(1, id)
            if (more) number(3, 1)
            bytes(tag, Writer().apply(body).toByteArray())
        }
    }

    private fun delimited(write: Writer.() -> Unit): ByteArray {
        val body = Writer().apply(write)
        val frame = Writer()
        frame.varint(body.size())
        body.writeTo(frame)
        return frame.toByteArray()
    }

    private class Writer : ByteArrayOutputStream() {
        fun varint(value: Int) {
            var remaining = value
            while (remaining >= 128) {
                write((remaining and 127) or 128)
                remaining = remaining ushr 7
            }
            write(remaining)
        }

        fun number(field: Int, value: Int) {
            varint(field shl 3)
            varint(value)
        }

        fun bytes(field: Int, data: ByteArray) {
            varint((field shl 3) or 2)
            varint(data.size)
            write(data, 0, data.size)
        }
    }
}
