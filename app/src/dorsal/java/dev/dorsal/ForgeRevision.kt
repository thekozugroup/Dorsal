package dev.dorsal

private val rename = Regex("""(?i)rename (?:it )?to (.+)""")
private val textEdit = Regex("""(?i)(set|replace) (?:(qr|nfc) )?text(: |:| to | with )(.+)""")
private val anotherCommand = Regex(
    """(?i)(?:[,;&]\s*|[.!?]\s+|\b(?:and|or|then|also)\s+)""" +
        """(?:rename|set|replace|add|remove|keep|switch|send|save|write|delete|export|pin)(?=\s|$|[.!?,;](?:\s|$))"""
)
private val buttonEdit = Regex("""(?i)(add|remove|keep only) (.+)""")
private val separator = Regex("""(?i)\s*,\s*|\s+and\s+""")

/** Propose a single edit. The caller still validates the candidate before accepting it. */
internal fun localRevision(draft: ForgeDraft, prompt: String): ForgeDraft? {
    val command = prompt.trim()
    rename.matchEntire(command)?.let {
        if (anotherCommand.containsMatchIn(command)) return null
        return draft.copy(title = it.groupValues[1].trim())
    }
    if (draft.type != ForgeType.REMOTE) {
        val (verb, type, delimiter, value) = textEdit.matchEntire(command)?.destructured ?: return null
        if (type.isNotEmpty() && !type.equals(draft.type.name, true)) return null
        // A colon explicitly introduces literal data, even if it reads like a command.
        if (!delimiter.startsWith(':')) {
            val expected = if (verb.equals("set", true)) " to " else " with "
            if (!delimiter.equals(expected, true) || anotherCommand.containsMatchIn(value)) return null
        }
        return draft.copy(content = value)
    }
    TvProfile.entries.singleOrNull { command.equals("switch to ${it.label}", true) }?.let { profile ->
        val title = if (draft.title == "${draft.profile.label} TV") "${profile.label} TV" else draft.title
        return draft.copy(title = title, profile = profile, buttons = profile.buttons.filter { it in draft.buttons })
    }
    val (verb, labels) = buttonEdit.matchEntire(command)?.destructured ?: return null
    val buttons = draft.profile.buttons
    val requested = labels.split(separator).map { name ->
        buttons.singleOrNull { it.equals(name.trim(), true) } ?: return null
    }
    val chosen = when (verb.lowercase()) {
        "add" -> draft.buttons + requested
        "remove" -> draft.buttons - requested.toSet()
        else -> requested
    }
    if (chosen.isEmpty()) return null
    return draft.copy(buttons = buttons.filter { it in chosen })
}
