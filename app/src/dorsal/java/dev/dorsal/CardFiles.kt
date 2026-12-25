package dev.dorsal

import java.net.URI

/** Data-only cards for short public notes and web links. No tag or file import. */
internal object CardFiles {
    const val MAX_BYTES = 128
    private const val HTTPS = "https://"
    private val scheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:")
    private val hidden = Regex("[\\p{Cc}\\p{Zl}\\p{Zp}\\u202A-\\u202E\\u2066-\\u2069]")

    /** Returns whether the content is an HTTPS link. */
    private fun validate(text: String): Boolean {
        require(text.isNotBlank()) { "Enter a short note or an HTTPS link." }
        require(text == text.trim() && !hidden.containsMatchIn(text)) {
            "Use one line without leading or trailing spaces or control characters."
        }
        require(text.length <= MAX_BYTES && text.encodeToByteArray().size <= MAX_BYTES) {
            "Keep this card within 128 bytes of text."
        }
        require(text.encodeToByteArray().decodeToString() == text) { "Remove incomplete characters." }
        if (!scheme.containsMatchIn(text) && !text.startsWith("//")) return false
        val uri = runCatching { URI(text) }.getOrNull()
        require(text.startsWith(HTTPS, ignoreCase = true) && uri != null &&
            !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port != 0 && uri.port <= 65535 &&
            !uri.rawAuthority.endsWith(':') && text.all { it in '!'..'~' }) {
            "Use a plain note or a valid HTTPS link without a username or password."
        }
        return true
    }

    /** QRCode 2.1 still supports its small, single-line version 0 format. */
    fun qr(text: String): String {
        validate(text)
        require(text.all { it in ' '..'~' }) { "Use printable ASCII for QR cards. NFC supports Unicode." }
        return "Filetype: QRCode\nVersion: 0\nMessage: $text\n"
    }

    /** One NFC Forum well-known short record. URI code 04 supplies the HTTPS prefix.
     * Flipper's text viewer expects exactly three bytes for the status and language. */
    private fun ndef(text: String): ByteArray {
        val link = validate(text)
        val payload = if (link) byteArrayOf(4) + text.drop(HTTPS.length).encodeToByteArray()
            else byteArrayOf(2) + "en".encodeToByteArray() + text.encodeToByteArray()
        val type = if (link) 'U' else 'T'
        return byteArrayOf(0xD1.toByte(), 1, payload.size.toByte(), type.code.toByte()) + payload
    }

    /** Flipper NFC v4 container. All files share the same synthetic DORSAL marker.
     * Only the NDEF record in the 144-byte user area varies between cards. */
    fun nfc(text: String): String {
        val record = ndef(text)
        val area = byteArrayOf(1, 3, 0xA0.toByte(), 12, 0x34, 3, record.size.toByte()) +
            record + 0xFE.toByte()
        check(area.size <= 144)
        val data = area.copyOf(144)
        return buildString(1500) {
            appendLine("Filetype: Flipper NFC device")
            appendLine("Version: 4")
            appendLine("Device type: NTAG/Ultralight")
            appendLine("UID: 04 44 4F 52 53 41 4C")
            appendLine("ATQA: 00 44")
            appendLine("SAK: 00")
            appendLine("Data format version: 2")
            appendLine("NTAG/Ultralight type: NTAG213")
            appendLine("Signature: " + "00 ".repeat(31) + "00")
            appendLine("Mifare version: 00 04 04 02 01 00 0F 03")
            repeat(3) {
                appendLine("Counter $it: 0")
                appendLine("Tearing $it: 00")
            }
            appendLine("Pages total: 45")
            appendLine("Pages read: 45")
            appendLine("Page 0: 04 44 4F 87")
            appendLine("Page 1: 52 53 41 4C")
            appendLine("Page 2: 0C 48 00 00")
            appendLine("Page 3: E1 10 12 00")
            val hex = "0123456789ABCDEF"
            for (page in 0 until 36) {
                append("Page ").append(page + 4).append(':')
                repeat(4) { offset ->
                    val value = data[page * 4 + offset].toInt() and 255
                    append(' ').append(hex[value ushr 4]).append(hex[value and 15])
                }
                appendLine()
            }
            appendLine("Page 40: 00 00 00 BD")
            appendLine("Page 41: 04 00 00 FF")
            appendLine("Page 42: 00 05 00 00")
            appendLine("Page 43: FF FF FF FF")
            appendLine("Page 44: 00 00 00 00")
            appendLine("Failed authentication attempts: 0")
        }
    }
}
