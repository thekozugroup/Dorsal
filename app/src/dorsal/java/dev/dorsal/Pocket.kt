package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Display
import dev.dorsal.wire.Key

/** Actions available on the frame currently shown on the Flipper. */
internal enum class ControlGuide(val arrows: Boolean) {
    MENU(true), FILE_MENU(true), RESULT(false), PAGES(true), FILE_REVIEW(false), FILE_RESULT(false),
    TASK_MENU(true), TASK_MESSAGE(false), TASK_CHECKLIST(false), BLANK(false)
}

/** A physical short press translates to a menu action. A pinned question replays its checks
 * locally, so pressing OK never needs an API key or a network round trip. */
internal class Pocket(checks: List<Task>, private val file: ForgeFile? = null) {
    private val pinned = checks.filter(Task::isCheck).distinct().let { requested ->
        if (Task.SUMMARY in requested || requested.containsAll(Task.basic))
            listOf(Task.SUMMARY) + requested.filterNot { it == Task.SUMMARY || it in Task.basic }
        else requested
    }
    private val extra = listOfNotNull(if (pinned.isEmpty()) null else "Pinned checks",
        file?.let {
            val stem = it.name.substringBeforeLast('.')
            "Forge " + when {
                it.name.length <= 14 -> it.name
                stem.length <= 14 -> stem
                else -> stem.take(13) + "…"
            }
        })
    private val labels = extra +
        Task.entries.map { it.title }
    private val onFile get() = file != null && selection == extra.lastIndex
    var reviewing = false
        private set
    var selection = 0
        private set
    private var pages = emptyList<List<String>>()
    private var page = 0
    val detail get() = pages.getOrNull(page)
    private val heading get() = if (pages.size <= 1) title else
        "${title.take(14)} ${page + 1}/${pages.size}"
    val title get() = labels[selection]

    val guide get() = when {
        detail == null -> if (onFile) ControlGuide.FILE_MENU else ControlGuide.MENU
        reviewing -> ControlGuide.FILE_REVIEW
        onFile -> ControlGuide.FILE_RESULT
        pages.size > 1 -> ControlGuide.PAGES
        else -> ControlGuide.RESULT
    }

    val description get() = detail?.let { "$heading. " + it.joinToString(". ") }
        ?: "Flipper menu. $title selected, ${selection + 1} of ${labels.size}."

    fun frame() = detail?.let {
        Display.detail(heading, it, pages.size > 1,
            if (!onFile) null else if (reviewing) "OK Send   Back Menu" else "OK Review  Back Menu")
    } ?: Display.menu(labels, selection, hint = if (onFile) "↑↓   OK Review   Back" else null)

    fun input(key: Key): Action = when {
        key == Key.BACK || key == Key.LEFT -> {
            reviewing = false
            if (detail != null) { pages = emptyList(); page = 0; Action.Draw }
            else if (key == Key.BACK) Action.Exit else Action.Ignore
        }
        onFile && file != null && (key == Key.OK || key == Key.RIGHT) -> {
            if (reviewing && key == Key.OK) {
                reviewing = false
                pages = listOf(listOf("Sending..."))
                Action.Deploy(file)
            } else {
                reviewing = true
                pages = listOf(listOf("Save to SD card?", file.folder) + file.name.chunked(20))
                Action.Draw
            }
        }
        key == Key.OK || key == Key.RIGHT -> {
            val tasks = if (pinned.isNotEmpty() && selection == 0) pinned
                        else listOf(Task.entries[selection - extra.size])
            page = 0
            pages = listOf(listOf(if (tasks.first().isCheck) "Reading..." else "Working..."))
            Action.Run(tasks)
        }
        pages.size > 1 && (key == Key.UP || key == Key.DOWN) -> {
            page = (page + if (key == Key.UP) pages.lastIndex else 1) % pages.size
            Action.Draw
        }
        detail == null && key in listOf(Key.UP, Key.DOWN) -> {
            selection = (selection + if (key == Key.UP) labels.lastIndex else 1) % labels.size
            Action.Draw
        }
        else -> Action.Ignore
    }

    fun sent(lines: List<String>) {
        reviewing = false
        pages = listOf(lines.flatMap { it.chunked(20) })
    }

    fun finish(results: List<CheckResult>) {
        page = 0
        pages = when {
            results.isEmpty() -> listOf(listOf("No reading", "Try again"))
            results.size > 1 && results.all { it.task in Task.basic } ->
                listOf(results.map { it.compact.first() })
            else -> results.flatMap { it.compact }.chunked(Display.ROWS)
        }
    }

    sealed interface Action {
        data object Ignore : Action
        data object Exit : Action
        data object Draw : Action
        data class Run(val tasks: List<Task>) : Action
        data class Deploy(val file: ForgeFile) : Action
    }
}
