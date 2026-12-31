package dev.dorsal

import dev.dorsal.wire.Display
import dev.dorsal.wire.TaskScreen

/** One generated step on the Flipper. Nothing here approves or performs an action. */
internal class TaskUiSession(val goal: String, val screen: TaskScreen) {
    var selected = 0
        private set

    val guide get() = when {
        screen.isMenu -> ControlGuide.TASK_MENU
        screen.isChecklist -> ControlGuide.TASK_CHECKLIST
        else -> ControlGuide.TASK_MESSAGE
    }
    val description get() = buildString {
        append(screen.title).append(". ")
        when {
            screen.isMenu -> append(screen.choices.joinToString(". "))
            screen.isChecklist -> append(screen.steps.joinToString(". ") { "${it.state.name.lowercase()} ${it.label}" })
            else -> append(screen.lines.joinToString(". "))
        }
    }

    fun frame() = when {
        screen.isMenu -> Display.taskMenu(screen.title, screen.choices, selected)
        screen.isChecklist -> Display.taskChecklist(screen.title, screen.steps)
        else -> Display.taskMessage(screen.title, screen.lines)
    }

    fun move(delta: Int) {
        if (!screen.isMenu) return
        selected = (selected + delta + screen.choices.size) % screen.choices.size
    }

    fun choose() = if (screen.isMenu) screen.choices[selected] else "Continue"

    fun transcript(selection: String) = buildString {
        append("Screen «").append(screen.title).append("»: ")
        when {
            screen.isMenu -> append(screen.choices.joinToString(" / "))
            screen.isChecklist -> append(screen.steps.joinToString(" / ") {
                "[${it.state.name.lowercase()}] ${it.label}"
            })
            else -> append(screen.lines.joinToString(" / "))
        }
        append("; user selected «").append(selection).append("»")
    }
}

private val guidedIntent = Regex(
    """\b(?:walk|guide)\s+me\s+through\b|\borchestrat(?:e|ing|ion)\b|\bmulti[- ]step\b|\bstep[- ]by[- ]step\b""",
    RegexOption.IGNORE_CASE
)
private val guidedHelp = Regex("""\b(?:help me|assist me|i need help|i(?:'d| would) like to)\b""", RegexOption.IGNORE_CASE)
private val guidedSequence = Regex("""\b(?:then|after that|afterwards|next|first)\b""", RegexOption.IGNORE_CASE)
private val guidedTaskWords = Regex(
    """\b(?:scan|read|capture|enroll|save|store|handshake|fob|key fobs?|card|reader|garage|remote|set ?up|configure)\b""",
    RegexOption.IGNORE_CASE
)
private val noGuide = Regex("""\b(?:no|not|never|without|don't|do not)\b""", RegexOption.IGNORE_CASE)

/** Only an explicit request for guided steps opens the UI; ordinary chat stays headless. */
internal fun wantsGuidedUi(text: String): Boolean =
    !noGuide.containsMatchIn(text) && (guidedIntent.containsMatchIn(text) ||
        (guidedHelp.containsMatchIn(text) && guidedSequence.containsMatchIn(text) && guidedTaskWords.containsMatchIn(text)))

internal val TaskScreen.guidance: String
    get() = when {
        isMenu -> "Pick an answer with Up or Down on your Flipper, then press OK. Press Back to stop."
        isChecklist -> "Review the steps on your Flipper. Press OK when you're ready, or Back to stop."
        else -> "Follow this step on your Flipper. Press OK when you're ready, or Back to stop."
    }

internal fun nfcProtocolLabel(id: Int): String = when (id) {
    0 -> "ISO 14443-3A tap cards"
    1 -> "ISO 14443-3B tap cards"
    2 -> "ISO 14443-4A tap cards"
    3 -> "ISO 14443-4B tap cards"
    4 -> "ISO 15693 long-range cards"
    5 -> "FeliCa cards"
    6 -> "MIFARE Ultralight / NTAG family, common for simple tap cards and key fobs"
    7 -> "MIFARE Classic family, common for older access cards"
    8 -> "MIFARE Plus cards"
    9 -> "MIFARE DESFire cards"
    10 -> "SLIX / ISO 15693 cards"
    11 -> "ST25TB cards"
    else -> "an unknown NFC family"
}
