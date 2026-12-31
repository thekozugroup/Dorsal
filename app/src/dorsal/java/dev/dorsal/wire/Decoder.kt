package dev.dorsal.wire

import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.nio.ByteBuffer

enum class Key { UP, DOWN, RIGHT, LEFT, OK, BACK }

data class Reply(
    val id: Int,
    val status: Int,
    val more: Boolean,
    val kind: Kind,
    val values: Map<String, String> = emptyMap(),
    /** Only a short, physical key event is actionable. Other events have no key. */
    val key: Key? = null,
) {
    internal var bridge: BridgeResponse? = null
}

internal class BridgeResponse(
    val token: Int, val correlation: Int, val operation: Int, val nonce: Int,
    val ttl: Int, val status: Int, val payload: ByteBuffer,
) {
    private val received = System.nanoTime()
    fun expired() = System.nanoTime() - received >= ttl * 1_000_000L
}

/**
 * One decoder per BLE connection. Notifications may split even the length prefix or coalesce
 * several replies. A malformed packet makes the stream ambiguous: close the connection.
 */
class Decoder {
    private val body = ByteArray(4096)
    private var frameSize = 0
    private var shift = 0
    private var received = 0

    fun reset() {
        frameSize = 0
        shift = 0
        received = 0
    }

    fun feed(bytes: ByteArray): List<Reply> = try {
        buildList {
            require(bytes.size <= 8192) { "Oversized BLE input" }
            for (byte in bytes) {
                if (frameSize == 0 || shift != 0) {
                    val n = byte.toInt() and 255
                    frameSize = frameSize or ((n and 127) shl shift)
                    if (n >= 128) {
                        require(shift == 0) { "Invalid RPC length" }
                        shift = 7
                    } else {
                        require(n > 0 && frameSize <= body.size) { "Invalid RPC size" }
                        shift = 0
                    }
                } else {
                    body[received++] = byte
                    if (received == frameSize) {
                        require(this.size < 256) { "Too many replies in one notification" }
                        add(Reader(body, 0, frameSize).reply())
                        reset()
                    }
                }
            }
        }
    } catch (bad: IllegalArgumentException) {
        reset()
        throw bad
    }
}

private val deviceKeys = setOf(
    "hardware_ver", "firmware_api_major", "firmware_api_minor",
    "hardware_model", "hardware_target", "firmware_version", "firmware_build_date", "firmware_origin_fork",
    "hardware_uid", "radio_ble_mac",
)
private val powerKeys = setOf(
    "charge_level", "charge_state", "battery_health", "battery_temp", "battery_voltage",
    "battery_current", "capacity_remain", "capacity_full", "capacity_design",
)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm:ss", java.util.Locale.ROOT)

/** Length-delimited submessages are views into the same bounded buffer, never unbounded copies. */
private class Reader(private val bytes: ByteArray, private var pos: Int, private val end: Int) {
    private var wireType = 0

    private fun varint(): Long {
        var value = 0L
        // We only need nonnegative values representable by Long, including 64-bit storage sizes.
        for (shift in 0..56 step 7) {
            require(pos < end) { "Truncated RPC number" }
            val part = bytes[pos++].toInt() and 255
            value = value or ((part and 127).toLong() shl shift)
            if (part < 128) return value
        }
        throw IllegalArgumentException("RPC number overflow")
    }

    private fun field(): Int {
        val token = varint()
        require(token in 8L..0xffffffffL) { "Invalid RPC field" }
        wireType = token.toInt() and 7
        return token.toInt() ushr 3
    }

    private fun number(): Long {
        require(wireType == 0) { "Expected an RPC number" }
        return varint()
    }

    private fun int(): Int = number().also { require(it <= Int.MAX_VALUE) }.toInt()

    private fun length(): Int {
        require(wireType == 2) { "Expected a length-delimited RPC field" }
        val count = varint()
        require(count <= end - pos) { "Truncated RPC field" }
        return count.toInt()
    }

    private fun nested(): Reader {
        val count = length()
        val sub = Reader(bytes, pos, pos + count)
        pos += count
        return sub
    }

    private fun string(): String {
        val count = length()
        pos += count
        if (count > 128) return ""
        return bytes.decodeToString(pos - count, pos)
    }

    private fun skip() {
        val count = when (wireType) {
            0 -> { varint(); return }
            1 -> 8
            2 -> length()
            5 -> 4
            else -> throw IllegalArgumentException("Unsupported RPC wire type")
        }
        require(count <= end - pos) { "Truncated RPC field" }
        pos += count
    }

    fun reply(): Reply {
        var id = 0
        var status = 0
        var more = false
        var kind = Kind.UNKNOWN
        var body: Reader? = null
        var fields = 0
        while (pos < end) {
            val tag = field()
            if (tag in 1..3) {
                // Ambiguous status or correlation fields must never authorize a new file.
                val bit = 1 shl tag
                require(fields and bit == 0) { "Duplicate RPC envelope field" }
                fields = fields or bit
            }
            when (tag) {
                1 -> id = int()
                2 -> status = int()
                3 -> more = int() != 0
                else -> {
                    val type = when (tag) {
                        4 -> Kind.EMPTY
                        6 -> Kind.PING
                        15 -> Kind.CHECKSUM
                        18 -> Kind.APP_STATUS
                        23 -> Kind.BUTTON
                        25 -> Kind.STAT
                        29 -> Kind.STORAGE
                        33 -> Kind.DEVICE
                        36 -> Kind.CLOCK
                        40 -> Kind.VERSION
                        45 -> Kind.POWER
                        58 -> Kind.APP_STATE
                        65 -> Kind.APP_DATA
                        else -> { skip(); continue }
                    }
                    require(body == null) { "Conflicting RPC responses" }
                    kind = type
                    body = nested()
                }
            }
        }

        val payload = body ?: return Reply(id, status, more, Kind.UNKNOWN)
        if (status != 0) return Reply(id, status, more, kind)
        if (kind == Kind.APP_DATA || kind == Kind.APP_STATE) {
            if (id != 0 || more) return Reply(id, status, more, Kind.UNKNOWN)
            if (kind == Kind.APP_DATA) return Reply(id, status, more, kind).also {
                it.bridge = payload.bridgeResponse()
            }
            val state = if (payload.pos == payload.end) 0 else {
                require(payload.field() == 1)
                payload.int().also { require(payload.pos == payload.end && it in 0..1) }
            }
            return Reply(id, status, more, kind, mapOf("state" to state.toString()))
        }
        if (kind == Kind.BUTTON) {
            val key = if (id == 0 && !more) payload.button() else null
            return Reply(id, status, more, kind, key = key)
        }
        val values = when (kind) {
            Kind.DEVICE -> payload.property(deviceKeys)
            Kind.POWER -> payload.property(powerKeys)
            Kind.STORAGE, Kind.VERSION -> payload.numbers(kind)
            Kind.CLOCK -> payload.clock()
            Kind.APP_STATUS -> payload.appStatus()
            Kind.STAT -> payload.stat()
            Kind.CHECKSUM -> payload.checksum()
            else -> {
                while (payload.pos < payload.end) {
                    payload.field()
                    payload.skip()
                }
                emptyMap()
            }
        }
        return Reply(id, status, more, kind, values)
    }

    private fun bridgeResponse(): BridgeResponse? {
        if (pos == end || field() != 1 || wireType != 2) return null
        val size = length()
        if (size !in 24..536 || size != end - pos) return null
        val data = ByteBuffer.wrap(bytes.copyOfRange(pos, end))
        if (data.int != 0x44420102) return null // DB, version 1, response
        val token = data.int
        val correlation = data.int
        val op = data.short.toInt()
        val count = data.short.toInt()
        val nonce = data.int
        val ttl = data.int
        if (token == 0 || correlation == 0 || nonce == 0 || ttl !in 1..30000 || count != data.remaining()) return null
        if (count < 0 || count != data.remaining()) return null
        if (!when (op) {
                1 -> count == 8
                3 -> count == 9
                4 -> count == 13
                5 -> count in 7..23
                6 -> count in 7..71
                7 -> count in 8..71
                8 -> count in 8..102
                9 -> count in 7..38
                10 -> count in 7..70
                else -> false
            })
            return null
        val status = data.get().toInt()
        if (status !in 0..9) return null
        return BridgeResponse(token, correlation, op, nonce, ttl, status, data)
    }

    private fun checksum(): Map<String, String> {
        var result: String? = null
        while (pos < end) {
            if (field() == 1) {
                require(result == null)
                result = string().also { s ->
                    require(s.length == 32 && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' })
                }
            } else skip()
        }
        return mapOf("md5" to requireNotNull(result))
    }

    private fun appStatus(): Map<String, String> {
        var busy = 0
        while (pos < end) if (field() == 1) busy = int() else skip()
        require(busy == 0 || busy == 1)
        return mapOf("busy" to (busy == 1).toString())
    }

    /** StatResponse.file. Proto3 omits the default type (regular file) and zero size. */
    private fun stat(): Map<String, String> {
        var file: Reader? = null
        while (pos < end) {
            if (field() == 1) {
                require(file == null)
                file = nested()
            } else skip()
        }
        val item = requireNotNull(file) { "Missing storage metadata" }
        var type = 0
        var size = 0L
        while (item.pos < item.end) {
            when (item.field()) {
                1 -> type = item.int().also { require(it == 0 || it == 1) }
                3 -> size = item.number().also { require(it <= 0xffffffffL) }
                else -> item.skip()
            }
        }
        return mapOf("type" to if (type == 0) "file" else "directory", "size" to size.toString())
    }

    private fun property(allowed: Set<String>): Map<String, String> {
        var name = ""
        var value = ""
        while (pos < end) {
            when (field()) {
                1 -> name = string()
                2 -> value = string()
                else -> skip()
            }
        }
        // Exclude unexpected metadata, control and bidi characters. Identity values have exact shapes.
        if (name !in allowed || value.isBlank() || value.any { it !in ' '..'~' }) return emptyMap()
        if (name == "hardware_uid" && !value.matches(Regex("[0-9A-F]{16}"))) return emptyMap()
        if (name == "radio_ble_mac" && !value.matches(Regex("[0-9A-F]{12}"))) return emptyMap()
        return mapOf(name to value)
    }

    private fun numbers(kind: Kind): Map<String, String> {
        var first = 0L
        var second = 0L
        while (pos < end) {
            when (field()) {
                1 -> first = number()
                2 -> second = number()
                else -> skip()
            }
        }
        return if (kind == Kind.STORAGE) {
            require(second <= first) { "Invalid storage sizes" }
            mapOf("total" to first.toString(), "free" to second.toString())
        } else {
            require(first <= Int.MAX_VALUE && second <= Int.MAX_VALUE)
            mapOf("major" to first.toString(), "minor" to second.toString())
        }
    }

    private fun clock(): Map<String, String> {
        val parts = IntArray(7)
        while (pos < end) {
            if (field() != 1) {
                skip()
                continue
            }
            val datetime = nested()
            while (datetime.pos < datetime.end) {
                val tag = datetime.field()
                if (tag in 1..6) parts[tag] = datetime.int() else datetime.skip()
            }
        }
        require(parts[6] in 2000..2099) { "Invalid device year" }
        return try {
            val date = LocalDate.of(parts[6], parts[5], parts[4])
            val time = LocalTime.of(parts[1], parts[2], parts[3])
            mapOf("date" to date.toString(), "time" to time.format(timeFormat))
        } catch (bad: DateTimeException) {
            throw IllegalArgumentException("Invalid device clock", bad)
        }
    }

    private fun button(): Key? {
        // Protobuf omits enum zero: an omitted key is UP and an omitted type is PRESS.
        var key = 0
        var type = 0
        while (pos < end) {
            when (field()) {
                1 -> key = int()
                2 -> type = int()
                else -> skip()
            }
        }
        return if (type == 2) Key.entries.getOrNull(key) else null
    }
}
