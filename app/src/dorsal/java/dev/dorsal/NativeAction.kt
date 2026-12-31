package dev.dorsal

import dev.dorsal.agent.normalizedCommand

internal enum class NativeCapability(val id: String, val verb: String) {
    START("app_start", "Open"), EXIT("app_exit", "Exit"), PRESS("app_button_press", "Press"),
    RELEASE("app_button_release", "Release"), TAP("app_button_press_release", "Tap")
}

internal enum class InfraredButton(val label: String, val key: String) {
    UP("volume up", "Vol_up"), DOWN("volume down", "Vol_dn")
}

/** Closed planner vocabulary. Paths, launch arguments and RPC keys are never planner inputs. */
internal data class NativeAction(val capability: NativeCapability, val app: CatalogApp, val button: InfraredButton? = null) {
    init {
        require(capability == NativeCapability.START || app == CatalogApp.IR_REMOTE)
        require((button != null) == (capability == NativeCapability.PRESS || capability == NativeCapability.TAP))
    }
    val title get() = "${capability.verb} ${app.title}" + (button?.let { " ${it.label}" } ?: "")

    companion object {
        val registry = buildList {
            for (app in CatalogApp.entries) add(NativeAction(NativeCapability.START, app))
            for (op in listOf(NativeCapability.EXIT, NativeCapability.RELEASE)) add(NativeAction(op, CatalogApp.IR_REMOTE))
            for (op in listOf(NativeCapability.PRESS, NativeCapability.TAP)) for (button in InfraredButton.entries)
                add(NativeAction(op, CatalogApp.IR_REMOTE, button))
        }

        fun local(text: String): NativeAction? {
            catalogCommand(text)?.let { return NativeAction(NativeCapability.START, it) }
            val command = normalizedCommand(text)
            return registry.singleOrNull { it.title.lowercase() == command }
        }
    }
}

internal fun InstalledApp.isRpcInfrared(variant: Int) = this === CatalogApp.IR_REMOTE &&
    variant == 1 && path(variant) == "/ext/apps/Infrared/infrared.fap"

internal fun InstalledApp.isRpcNfc(variant: Int) = this === NfcApp &&
    variant == 0 && path(variant) == "/ext/apps/NFC/nfc.fap"

internal data class NativeSnapshot(val action: NativeAction, val variant: Int, val size: Long, val generation: Any) {
    val description get() = buildString {
        append("${action.app.path(variant)} ($size bytes)")
        if (action.app.isRpcInfrared(variant)) append(" · RPC")
        action.button?.let { append("\nSend ${it.key} to the active Infrared app. This may transmit infrared.") }
        if (action.capability == NativeCapability.PRESS) append(" Release requires a separate approval.")
    }
}
