package dev.dorsal

/** Ephemeral storage-only script. It is never saved as a blueprint or offered for execution. */
internal data class BadUsbDraft(val name: String = "", val script: String = "") {
    fun compile(): ForgeFile = ForgeFile.createBadUsb(name, script)
}
