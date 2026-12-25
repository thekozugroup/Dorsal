package dev.dorsal

private val momentumTag = Regex("""mntm-(?:[0-9]{3,4}|dev)""", RegexOption.IGNORE_CASE)
private val softwareRevisionPattern = Regex("""[a-f0-9]{7,40} +([^ ]+)(?: +.*)?""", RegexOption.IGNORE_CASE)

/**
 * Momentum's BLE Software Revision starts with a commit and branch. A plain "dev"
 * branch is ambiguous. For a full RPC read the origin field can identify a custom build.
 * Identity is descriptive only. RPC negotiation decides which features are usable.
 */
internal fun momentumLabel(softwareRevision: String?, origin: String? = null): String? {
    val value = softwareRevision?.trim().orEmpty()
    val tag = softwareRevisionPattern.matchEntire(value)?.groupValues?.get(1) ?: value
    if (momentumTag.matches(tag)) return "Momentum ${tag.lowercase()}"
    if (!origin.equals("Momentum", ignoreCase = true)) return null
    return if (value.isBlank() || value.equals("Momentum", true)) "Momentum" else "Momentum $value"
}
