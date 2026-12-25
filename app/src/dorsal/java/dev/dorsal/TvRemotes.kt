package dev.dorsal

// Ordinary TV functions from the three reference remotes in docs/TV.md.
private enum class TvButton(
    val label: String, val fileName: String,
    val samsung: String, val lg: String, val sony: String
) {
    POWER("Power", "Power", "02", "08", "15"),
    LOUDER("Volume up", "Vol_up", "07", "02", "12"),
    QUIETER("Volume down", "Vol_dn", "0B", "03", "13"),
    MUTE("Mute", "Mute", "0F", "09", "14"),
    NEXT("Channel up", "Ch_next", "12", "00", "10"),
    PREVIOUS("Channel down", "Ch_prev", "10", "01", "11")
}

/** A preset contributes the protocol and all values. The editor picks button labels and order. */
internal enum class TvProfile(
    val label: String,
    private val protocol: String,
    private val address: String,
    private val code: (TvButton) -> String
) {
    SAMSUNG("Samsung", "Samsung32", "07", TvButton::samsung),
    LG("LG", "NEC", "04", TvButton::lg),
    SONY("Sony", "SIRC", "01", TvButton::sony);

    val buttons = TvButton.entries.map(TvButton::label)

    fun encode(chosen: List<String>): String {
        require(chosen.size in 1..TvButton.entries.size) { "Choose at least one TV button." }
        require(chosen.distinct().size == chosen.size) { "Choose each TV button only once." }
        return buildString {
            appendLine("Filetype: IR signals file")
            appendLine("Version: 1")
            for (label in chosen) {
                val button = requireNotNull(TvButton.entries.find { it.label == label }) {
                    "Choose a button from this TV profile."
                }
                appendLine("#")
                appendLine("name: ${button.fileName}")
                appendLine("type: parsed")
                appendLine("protocol: $protocol")
                appendLine("address: $address 00 00 00")
                appendLine("command: ${code(button)} 00 00 00")
            }
        }
    }
}
