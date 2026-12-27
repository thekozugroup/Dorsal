package dev.dorsal.payload

import java.nio.charset.CharacterCodingException

/**
 * Validates AI-generated Flipper Zero payload content for structural correctness.
 * Catches malformed files before they hit the device.
 *
 * This is a local-only structural check. It does not verify hardware compatibility,
 * protocol support, or that the target device can actually use the payload.
 */
internal object Payloads {
    private const val MAX_BYTES = 4096
    private val namePattern = Regex("[a-zA-Z0-9][a-zA-Z0-9 _-]{0,29}")
    private val reserved = Regex("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]", RegexOption.IGNORE_CASE)

    /** Supported payload formats and their standard Flipper Zero storage folders. */
    internal enum class Format(val folder: String, val extension: String) {
        badUsb("/ext/badusb", "txt"),
        subGhz("/ext/subghz", "sub"),
        ir("/ext/infrared", "ir"),
        nfc("/ext/nfc", "nfc"),
        rfid("/ext/lfrfid", "rfid"),
        iButton("/ext/ibutton", "ibtn"),
        evilPortal("/ext/apps_data/evil_portal", "html")
    }

    /** Passing local validation does not authorize transfer. */
    internal class PayloadFile private constructor(
        val format: Format,
        val name: String,
        val text: String
    ) {
        val path: String get() = "$folder/$name"
        val size = text.encodeToByteArray(throwOnInvalidSequence = true).size

        private val folder: String get() = format.folder

        companion object {
            fun create(format: Format, name: String, text: String): PayloadFile {
                val contentError = Payloads.validate(format, name, text)
                require(contentError == null) { contentError ?: "Invalid payload content" }
                val fileName = if (format == Format.evilPortal) "index.html" else "${name.trim(' ')}.${format.extension}"
                return PayloadFile(format, fileName, text)
            }
        }
    }

    /** Validates payload content for the given format. Returns null if valid, or an error message. */
    internal fun validate(format: Format, name: String, text: String): String? {
        val trimmed = name.trim(' ')
        if (!trimmed.matches(namePattern) || trimmed.matches(reserved))
            return "Invalid name. Start with a letter or number. Use up to 30 English letters, digits, spaces, hyphens or underscores."
        if (text.length > MAX_BYTES) return "This file exceeds the 4 KiB limit."
        val size = try {
            text.encodeToByteArray(throwOnInvalidSequence = true).size
        } catch (_: CharacterCodingException) {
            return "Invalid Unicode in payload content"
        }
        if (size > MAX_BYTES) return "This file exceeds the 4 KiB limit."
        if (text.any { it.isISOControl() && it !in "\r\n\t" }) return "Invalid control character in payload content"
        if (text.isBlank()) return "Payload content is empty"
        return when (format) {
            Format.subGhz -> validateSubGhz(text)
            Format.ir -> validateInfrared(text)
            Format.nfc -> validateNfc(text)
            Format.rfid -> validateRfid(text)
            Format.badUsb -> validateBadUsb(text)
            Format.iButton -> validateIButton(text)
            Format.evilPortal -> validateEvilPortal(text)
        }
    }

    // ─── Sub-GHz ───────────────────────────────────────────

    private fun validateSubGhz(content: String): String? {
        val lines = content.lines()
        val filetype = lines.find { it.startsWith("Filetype:") }?.substringAfter(":")?.trim()
        if (filetype == null) return "Missing 'Filetype:' header"
        if ("SubGhz" !in filetype && "Sub-GHz" !in filetype)
            return "Filetype should be 'Flipper SubGhz RAW File' or 'Flipper SubGhz Key File'"

        val freqLine = lines.find { it.startsWith("Frequency:") }
        if (freqLine == null) return "Missing 'Frequency:' field"
        val freq = freqLine.substringAfter(":").trim().toLongOrNull()
            ?: return "Frequency is not a valid number"
        if (freq < 280_000_000 || freq > 930_000_000)
            return "Frequency is outside the allowed range (280-930 MHz)"

        if (lines.none { it.startsWith("Preset:") }) return "Missing 'Preset:' field"

        val rawDataLines = lines.filter { it.startsWith("RAW_Data:") }
        val isRaw = lines.any { it.startsWith("Protocol:") && it.substringAfter(":").trim() == "RAW" }
        if (isRaw) {
            if (rawDataLines.isEmpty()) return "RAW protocol specified but no RAW_Data lines found"
            val allTimings = rawDataLines.flatMap { line ->
                line.substringAfter(":").trim().split("\\s+".toRegex())
                    .mapNotNull { it.toIntOrNull() }
            }
            if (allTimings.size < 4)
                return "RAW_Data has too few timing values"
            if (allTimings.all { it > 0 } || allTimings.all { it < 0 })
                return "RAW_Data must alternate between positive (high) and negative (low) timing values"
        }
        return null
    }

    // ─── Infrared ──────────────────────────────────────────

    private fun validateInfrared(content: String): String? {
        val lines = content.lines()
        val filetype = lines.singleOrNull { it.startsWith("Filetype:") }?.substringAfter(":")?.trim()
        if (filetype == null) return "Missing or duplicate 'Filetype:' header"
        if (filetype != "IR signals file") return "Filetype should be 'IR signals file'"

        val signalBlocks = mutableListOf<List<String>>()
        var currentBlock = mutableListOf<String>()
        for (line in lines) {
            if (line.startsWith("name:")) {
                if (currentBlock.isNotEmpty()) signalBlocks.add(currentBlock)
                currentBlock = mutableListOf(line)
            } else if (currentBlock.isNotEmpty()) {
                currentBlock.add(line)
            }
        }
        if (currentBlock.isNotEmpty()) signalBlocks.add(currentBlock)

        if (signalBlocks.isEmpty()) return "No signal blocks found (each signal needs a 'name:' line)"

        for ((idx, block) in signalBlocks.withIndex()) {
            val signal = "Signal ${idx + 1}"
            fun field(key: String) = block.singleOrNull { it.startsWith("$key:") }?.substringAfter(':')?.trim()
            val required = when (field("type")) {
                "parsed" -> listOf("name", "protocol", "address", "command")
                "raw" -> listOf("name", "frequency", "data")
                else -> return "$signal: expected one 'type:' field (parsed or raw)"
            }
            for (key in required) {
                if (field(key).isNullOrEmpty()) return "$signal: missing, blank or duplicate '$key:' field"
            }
        }
        return null
    }

    // ─── NFC ───────────────────────────────────────────────

    private fun validateNfc(content: String): String? {
        val lines = content.lines()
        val filetype = lines.find { it.startsWith("Filetype:") }?.substringAfter(":")?.trim()
        if (filetype == null) return "Missing 'Filetype:' header"
        if ("NFC" !in filetype) return "Filetype should contain 'NFC'"

        val deviceType = lines.find { it.startsWith("Device type:") }?.substringAfter(":")?.trim()
        if (deviceType.isNullOrBlank()) return "Missing 'Device type:' field"

        val uidLine = lines.find { it.startsWith("UID:") }
            ?: return "Missing 'UID:' field"
        val uid = uidLine.substringAfter(":").trim()
        if (uid.isEmpty()) return "Missing 'UID:' field"
        val uidBytes = uid.split(" ").filter { it.isNotBlank() }
        val expectedLen = when {
            deviceType.contains("NTAG", true) -> 7
            deviceType.contains("MIFARE Classic", true) -> 4
            deviceType.contains("Ultralight", true) -> 7
            else -> null
        }
        if (expectedLen != null && uidBytes.size != expectedLen)
            return "UID length does not match device type"
        val invalidBytes = uidBytes.filter { byte ->
            byte.length != 2 || byte.any { c -> c !in "0123456789ABCDEFabcdef" }
        }
        if (invalidBytes.isNotEmpty())
            return "UID contains invalid hex bytes"
        return null
    }

    // ─── RFID ──────────────────────────────────────────────

    private fun validateRfid(content: String): String? {
        val lines = content.lines()
        val filetype = lines.find { it.startsWith("Filetype:") }?.substringAfter(":")?.trim()
        if (filetype == null) return "Missing 'Filetype:' header"
        if (filetype != "Flipper RFID key") return "Filetype should be 'Flipper RFID key'"

        val keyType = lines.find { it.startsWith("Key type:") }?.substringAfter(":")?.trim()
            ?: return "Missing 'Key type:' field"
        val knownTypes = listOf("EM4100", "H10301", "HIDProx", "Indala26", "IOProxXSF", "AWID",
            "FDX-B", "Paradox", "PAC/Stanley", "Viking", "Jablotron", "Gallagher", "Keri")
        if (keyType !in knownTypes)
            return "Key type not recognized"

        val dataLine = lines.find { it.startsWith("Data:") }
            ?: return "Missing 'Data:' field"
        val data = dataLine.substringAfter(":").trim()
        if (data.isBlank()) return "Data field is empty"
        return null
    }

    // ─── BadUSB ────────────────────────────────────────────

    private fun validateBadUsb(content: String): String? {
        val lines = content.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return "BadUSB script is empty"

        val validCommands = setOf(
            "REM", "DELAY", "STRING", "STRINGLN", "GUI", "WINDOWS", "CTRL", "CONTROL",
            "ALT", "SHIFT", "ENTER", "ESCAPE", "ESC", "TAB", "SPACE", "BACKSPACE",
            "DELETE", "INSERT", "HOME", "END", "PAGEUP", "PAGEDOWN",
            "UP", "DOWN", "LEFT", "RIGHT", "UPARROW", "DOWNARROW", "LEFTARROW", "RIGHTARROW",
            "CAPSLOCK", "NUMLOCK", "SCROLLLOCK", "PRINTSCREEN", "PAUSE", "BREAK",
            "F1", "F2", "F3", "F4", "F5", "F6", "F7", "F8", "F9", "F10", "F11", "F12",
            "MENU", "APP", "POWER", "REPEAT", "SYSRQ",
            "ALTCHAR", "ALTSTRING", "ALTCODE",
            "WAIT_FOR_BUTTON_PRESS", "ID", "DEFAULT_DELAY", "DEFAULTDELAY"
        )

        var hasActionCommand = false
        for ((idx, line) in lines.withIndex()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val firstWord = trimmed.split("\\s+".toRegex(), limit = 2).firstOrNull()?.uppercase() ?: continue
            if (firstWord in validCommands) {
                if (firstWord !in setOf("REM", "DELAY", "DEFAULT_DELAY", "DEFAULTDELAY"))
                    hasActionCommand = true
            } else {
                val parts = firstWord.split("-", "+")
                val allKnown = parts.all { it in validCommands || it.length == 1 }
                if (!allKnown)
                    return "Line ${idx + 1}: unrecognized command"
            }
        }
        if (!hasActionCommand)
            return "Script has no action commands (only REM/DELAY) — it won't do anything"
        return null
    }

    // ─── iButton ───────────────────────────────────────────

    private fun validateIButton(content: String): String? {
        val lines = content.lines()
        val filetype = lines.find { it.startsWith("Filetype:") }?.substringAfter(":")?.trim()
        if (filetype == null) return "Missing 'Filetype:' header"
        if (filetype != "Flipper iButton key") return "Filetype should be 'Flipper iButton key'"

        val keyType = lines.find { it.startsWith("Key type:") }?.substringAfter(":")?.trim()
            ?: return "Missing 'Key type:' field"
        val knownTypes = listOf("Cyfral", "Dallas", "Metakom")
        if (keyType !in knownTypes)
            return "Key type not recognized"

        val dataLine = lines.find { it.startsWith("Data:") }
            ?: return "Missing 'Data:' field"
        return null
    }

    // ─── Evil Portal ───────────────────────────────────────

    private fun validateEvilPortal(content: String): String? {
        val lower = content.lowercase()
        if (!lower.contains("<!doctype html") && !lower.contains("<html"))
            return "Evil Portal page must be valid HTML starting with <!DOCTYPE html> or <html>"
        if (!lower.contains("<form"))
            return "Evil Portal page must contain a <form> element for credential capture"
        if (!lower.contains("action=\"/capture\"") && !lower.contains("action='/capture'"))
            return "Form action must be \"/capture\" for Evil Portal credential capture"
        if (!lower.contains("method=\"post\"") && !lower.contains("method='post'"))
            return "Form method must be POST for Evil Portal credential capture"
        if (!lower.contains("type=\"password\"") && !lower.contains("type='password'"))
            return "Evil Portal page must contain a password input field"
        if (lower.contains("<script"))
            return "Evil Portal does not support JavaScript — remove <script> tags"
        return null
    }
}
