package dev.dorsal

import dev.dorsal.payload.Payloads
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

internal enum class ForgeType(val label: String, val folder: String, val extension: String) {
    REMOTE("TV remote", "/ext/infrared", "ir"),
    QR("QR code", "/ext/qrcodes", "qrcode"),
    NFC("NFC note", "/ext/nfc", "nfc")
}

/** Only typed blueprints can create device files. Names never contain path components. */
internal class ForgeFile private constructor(val name: String, val folder: String, val text: String) {
    val path = "$folder/$name"
    val size = text.encodeToByteArray().size

    companion object {
        private val namePattern = Regex("[a-zA-Z0-9][a-zA-Z0-9 _-]{0,29}")
        private val reserved = Regex("CON|PRN|AUX|NUL|COM[0-9]|LPT[0-9]", RegexOption.IGNORE_CASE)
        fun validTitle(name: String) = name.trim().let { it.matches(namePattern) && !it.matches(reserved) }

        fun create(draft: ForgeDraft): ForgeFile {
            val title = draft.title.trim()
            require(validTitle(title)) {
                "Start with a letter or number. Use up to 30 English letters, digits, spaces, hyphens or underscores."
            }
            val format = draft.type
            require(if (format == ForgeType.REMOTE) draft.content.isEmpty() else draft.buttons.isEmpty()) {
                "Check the fields for this blueprint."
            }
            val data = when (format) {
                ForgeType.REMOTE -> {
                    require(draft.buttons.isNotEmpty()) { "Choose at least one button." }
                    draft.profile.encode(draft.buttons)
                }
                ForgeType.QR -> CardFiles.qr(draft.content)
                ForgeType.NFC -> CardFiles.nfc(draft.content)
            }
            return ForgeFile("$title.${format.extension}", format.folder, data).also {
                require(it.size in 1..4096) { "This file exceeds the 4 KiB limit." }
            }
        }

        /** Storage only: creating this file never starts or executes a BadUSB script. */
        fun createBadUsb(name: String, text: String): ForgeFile {
            val payload = Payloads.PayloadFile.create(Payloads.Format.badUsb, name, text)
            return ForgeFile(payload.name, payload.format.folder, payload.text)
        }
    }
}

internal data class ForgeDraft(
    val title: String,
    val type: ForgeType = ForgeType.REMOTE,
    val profile: TvProfile = TvProfile.SAMSUNG,
    val buttons: List<String> = if (type == ForgeType.REMOTE) profile.buttons else emptyList(),
    val content: String = ""
) {
    fun compile() = ForgeFile.create(this)
    fun json(): JSONObject = JSONObject().put("title", title).put("type", type.name)
        .put("profile", profile.name).put("buttons", JSONArray(buttons)).put("content", content)

    companion object {
        fun template(type: ForgeType) = when (type) {
            ForgeType.REMOTE -> ForgeDraft("Living room")
            ForgeType.QR -> ForgeDraft("My QR code", type)
            ForgeType.NFC -> ForgeDraft("My note", type)
        }

        fun fromJson(obj: JSONObject): ForgeDraft {
            val buttons = obj.getJSONArray("buttons")
            require(buttons.length() <= 12)
            val type = ForgeType.valueOf(obj.getString("type"))
            val content = obj.get("content") as String
            require(if (type == ForgeType.REMOTE) content.isEmpty() else buttons.length() == 0)
            return ForgeDraft(obj.get("title") as String, type, TvProfile.valueOf(obj.getString("profile")),
                List(buttons.length()) { buttons.get(it) as String }, content).also { it.compile() }
        }
    }
}

private val forgeCommand = Regex("""(?i)^\s*(?:(?:can|could|would) you\s+)?(?:please\s+)?(?:forge\b|(?:create|build|make|design)\b.{0,70}\b(?:remote|qr(?:code)?|nfc)\b)""")
internal fun asksForForge(text: String) = forgeCommand.containsMatchIn(text)

private val cardPattern = Regex("""(?i)\b(qr(?:[ -]?code)?|nfc(?: (?:note|card|tag))?)\b""")
private val tvWords = Regex("""(?i)\b(?:tv|television|remote|infrared)\b""")
private val profileWords = TvProfile.entries.associateWith { Regex("(?i)\\b${it.label}\\b") }
private val explicitControls = Regex("""\bwith\b""")
private val defaultControls = Regex("""\b(?:all|every|standard|default|common)\b""")
private val named = Regex("""(?i)\b(?:call(?:ed)?|name(?:d)?)\s+["“]?([a-z0-9][a-z0-9 _-]{0,29})["”]?[.!?]?$""")
private val connector = Regex(
    """(?i)^(?:\s*(?::|-\s)\s*|\s+(?:with (?:(?:this|the) )?(?:text|message|link|url)|""" +
        """that (?:says|links to|points to)|reading|saying|for|of|with|to|containing|linking to|from)\b\s*:?\s*)"""
)
private val excluded = Regex("""(?i)\b(?:without|except|exclude|excluding|only|no|just)\b""")
private val buttonNames = mapOf(
    "Power" to Regex("""\b(?:power|standby|on/off)\b"""),
    "Mute" to Regex("""\bmute\b"""),
    "Volume up" to Regex("""\bvol(?:ume)?\s*(?:up\b|\+)"""),
    "Volume down" to Regex("""\bvol(?:ume)?\s*(?:down\b|-)"""),
    "Channel up" to Regex("""\bch(?:annel)?\s*(?:up\b|\+)"""),
    "Channel down" to Regex("""\bch(?:annel)?\s*(?:down\b|-)""")
)
private val bothDirections = Regex("""\b(up|down)\s*(?:and|&|/|,)\s*(?:up|down)\b""")
private val exclusion = Regex("""\b(?:without|except|exclude|excluding|no)\b""")
private val volumePair = Regex("""\bvol(?:ume)?s?\b(?!\s*(?:up|down|\+|-))""")
private val channelPair = Regex("""\bchannels?\b(?!\s*(?:up|down|\+|-))""")

private fun TvProfile.controlsIn(text: String) = buttons.filter { label ->
    buttonNames[label]?.containsMatchIn(text) == true ||
        (label.startsWith("Volume") && volumePair.containsMatchIn(text)) ||
        (label.startsWith("Channel") && channelPair.containsMatchIn(text))
}

internal fun localBlueprint(prompt: String): ForgeDraft? {
    val text = prompt.trim()
    val card = cardPattern.find(text)
    if (card != null) {
        val type = if (card.value.startsWith("qr", true)) ForgeType.QR else ForgeType.NFC
        val payload = text.substring(card.range.last + 1).replaceFirst(connector, "").trim()
            .removeSurrounding("\"").removeSurrounding("“", "”")
        if (payload.isEmpty()) return null
        return ForgeDraft.template(type).copy(content = payload)
    }
    val profile = profileWords.entries.singleOrNull { it.value.containsMatchIn(text) }?.key ?: return null
    if (!tvWords.containsMatchIn(text) && !asksForForge(text)) return null
    val title = named.find(text)?.groupValues?.get(1)?.trim() ?: "${profile.label} TV"
    val lower = text.replace(named, "").lowercase(Locale.ROOT).replace(bothDirections, "")
    val parts = lower.split(exclusion, limit = 2)
    val requested = profile.controlsIn(parts.first())
    if (requested.isEmpty() && explicitControls.containsMatchIn(parts.first()) &&
        !defaultControls.containsMatchIn(parts.first())) return null
    val omitted = parts.getOrNull(1)?.let { profile.controlsIn(it) }.orEmpty()
    if (parts.size == 2 && omitted.isEmpty()) return null
    if (requested.isEmpty() && excluded.containsMatchIn(parts.first())) return null
    val selection = requested.ifEmpty { profile.buttons } - omitted.toSet()
    if (selection.isEmpty()) return null
    return ForgeDraft(title, profile = profile, buttons = selection)
}
