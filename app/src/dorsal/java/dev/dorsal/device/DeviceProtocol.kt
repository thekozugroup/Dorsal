package dev.dorsal.device

import java.io.ByteArrayOutputStream

internal enum class DeviceReplyKind { EMPTY, PING, LIST, READ, STAT, OTHER }

internal data class DeviceFile(
    val name: String,
    val directory: Boolean,
    val size: Long,
    val data: ByteArray = byteArrayOf(),
)

internal data class DeviceReply(
    val id: Int,
    val status: Int,
    val more: Boolean,
    val kind: DeviceReplyKind,
    val files: List<DeviceFile> = emptyList(),
    val data: ByteArray = byteArrayOf(),
    val file: DeviceFile? = null,
)

/** The subset of PB.Main used by the device operations. Field numbers are from the reference schema. */
internal object DeviceWire {
    fun ping(id: Int) = request(id, 5)
    fun stat(id: Int, path: String) = pathRequest(id, 24, path)
    fun list(id: Int, path: String) = pathRequest(id, 7, path)
    fun read(id: Int, path: String) = pathRequest(id, 9, path)
    fun delete(id: Int, path: String, recursive: Boolean) = request(id, 12) {
        bytes(1, path.encodeToByteArray())
        if (recursive) number(2, 1)
    }
    fun mkdir(id: Int, path: String) = pathRequest(id, 13, path)
    fun rename(id: Int, oldPath: String, newPath: String) = request(id, 30) {
        bytes(1, oldPath.encodeToByteArray())
        bytes(2, newPath.encodeToByteArray())
    }
    fun appStart(id: Int, path: String, args: String) = request(id, 16) {
        bytes(1, path.encodeToByteArray())
        if (args.isNotEmpty()) bytes(2, args.encodeToByteArray())
    }
    fun appLoadFile(id: Int, path: String) = pathRequest(id, 48, path)
    // PB.Main.gui_send_input_event_request, not PB_App's named button commands.
    fun button(id: Int, key: Int, type: Int) = request(id, 23) {
        // Proto3 omits default enum values.
        if (key != 0) number(1, key)
        if (type != 0) number(2, type)
    }

    private fun pathRequest(id: Int, tag: Int, path: String) = request(id, tag) {
        bytes(1, path.encodeToByteArray())
    }

    private fun request(id: Int, tag: Int, more: Boolean = false, body: Writer.() -> Unit = {}): ByteArray {
        require(id > 0)
        return delimited {
            number(1, id)
            if (more) number(3, 1)
            bytes(tag, Writer().apply(body).toByteArray())
        }
    }

    private fun delimited(write: Writer.() -> Unit): ByteArray {
        val body = Writer().apply(write)
        return Writer().apply {
            varint(body.size())
            body.writeTo(this)
        }.toByteArray()
    }
}

internal class Writer : ByteArrayOutputStream() {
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

/** A bounded decoder for device replies. Unknown fields are skipped, never trusted as data. */
internal class DeviceDecoder {
    private val body = ByteArray(65536)
    private var frameSize = 0
    private var shift = 0
    private var received = 0

    fun feed(bytes: ByteArray): List<DeviceReply> = try {
        buildList {
            require(bytes.size <= 8192)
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
                        require(size < 256) { "Too many replies" }
                        add(Reader(body, 0, frameSize).reply())
                        frameSize = 0
                        shift = 0
                        received = 0
                    }
                }
            }
        }
    } catch (bad: IllegalArgumentException) {
        frameSize = 0
        shift = 0
        received = 0
        throw bad
    }
}

private class Reader(private val bytes: ByteArray, private var pos: Int, private val end: Int) {
    private var wireType = 0

    private fun varint(skipUnsigned: Boolean = false): Long {
        var value = 0L
        for (shift in 0..63 step 7) {
            require(pos < end) { "Truncated RPC number" }
            val part = bytes[pos++].toInt() and 255
            require(shift != 63 || (skipUnsigned && part <= 1)) { "RPC number overflow" }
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
        return Reader(bytes, pos, pos + count).also { pos += count }
    }

    private fun bytes(): ByteArray {
        val count = length()
        return bytes.copyOfRange(pos, pos + count).also { pos += count }
    }

    private fun string(): String = bytes().decodeToString()

    private fun skip() {
        val count = when (wireType) {
            0 -> { varint(skipUnsigned = true); return }
            1 -> 8
            2 -> length()
            5 -> 4
            else -> throw IllegalArgumentException("Unsupported RPC wire type")
        }
        require(count <= end - pos) { "Truncated RPC field" }
        pos += count
    }

    fun reply(): DeviceReply {
        var id = 0
        var status = 0
        var more = false
        var kind = DeviceReplyKind.OTHER
        var body: Reader? = null
        var fields = 0
        while (pos < end) {
            val tag = field()
            if (tag in 1..3) {
                val bit = 1 shl tag
                require(fields and bit == 0) { "Duplicate RPC envelope field" }
                fields = fields or bit
            }
            when (tag) {
                1 -> id = int()
                2 -> status = int()
                3 -> more = int().also { require(it == 0 || it == 1) } != 0
                else -> {
                    kind = when (tag) {
                        4 -> DeviceReplyKind.EMPTY
                        6 -> DeviceReplyKind.PING
                        8 -> DeviceReplyKind.LIST
                        10 -> DeviceReplyKind.READ
                        25 -> DeviceReplyKind.STAT
                        else -> { skip(); continue }
                    }
                    require(body == null) { "Conflicting RPC responses" }
                    body = nested()
                }
            }
        }
        val payload = body ?: return DeviceReply(id, status, more, kind)
        if (status != 0) return DeviceReply(id, status, more, kind)
        return when (kind) {
            DeviceReplyKind.LIST -> {
                val files = mutableListOf<DeviceFile>()
                while (payload.pos < payload.end) {
                    require(payload.field() == 1) { "Unexpected list response field" }
                    files += payload.file()
                }
                DeviceReply(id, status, more, kind, files = files)
            }
            DeviceReplyKind.READ -> {
                var file: DeviceFile? = null
                while (payload.pos < payload.end) {
                    require(payload.field() == 1 && file == null) { "Invalid read response" }
                    file = payload.file(requireData = true)
                }
                require(file != null && !file.directory) { "Missing or invalid read response file" }
                require(!more || file.data.isNotEmpty()) { "Empty read continuation" }
                DeviceReply(id, status, more, kind, data = file.data, file = file)
            }
            DeviceReplyKind.STAT -> {
                var file: DeviceFile? = null
                while (payload.pos < payload.end) {
                    require(payload.field() == 1 && file == null) { "Invalid stat response" }
                    file = payload.file()
                }
                DeviceReply(id, status, more, kind, file = requireNotNull(file) { "Missing stat response file" })
            }
            else -> {
                while (payload.pos < payload.end) {
                    payload.field()
                    payload.skip()
                }
                DeviceReply(id, status, more, kind)
            }
        }
    }

    private fun Reader.file(requireData: Boolean = false): DeviceFile {
        val nested = nested()
        var type = 0
        var name = ""
        var size = 0L
        var data = byteArrayOf()
        var fields = 0
        while (nested.pos < nested.end) {
            val tag = nested.field()
            if (tag in 1..5) {
                val bit = 1 shl tag
                require(fields and bit == 0) { "Duplicate storage file field" }
                fields = fields or bit
            }
            when (tag) {
                1 -> type = nested.int().also { require(it == 0 || it == 1) }
                2 -> name = nested.string()
                3 -> size = nested.number().also { require(it <= 0xffffffffL) }
                4 -> data = nested.bytes().also { require(it.size <= 512) }
                else -> nested.skip()
            }
        }
        require(!requireData || fields and (1 shl 4) != 0) { "Missing read data" }
        require(name.isEmpty() || name == DevicePath.entryName(name)) { "Invalid storage file name" }
        return DeviceFile(name, type == 1, size, data)
    }
}
