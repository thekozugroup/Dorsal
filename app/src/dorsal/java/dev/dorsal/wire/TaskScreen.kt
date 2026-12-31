package dev.dorsal.wire

enum class TaskStepState { DONE, ACTIVE, PENDING }

data class TaskStep(val label: String, val state: TaskStepState) {
    init { require(label.trim().isNotEmpty() && label.length <= 18 && label.all { it in ' '..'~' }) }
}

/**
 * A bounded Flipper screen generated for one step of a guided task.
 * It is a menu (choices), a message (lines), or a checklist (steps).
 */
data class TaskScreen(
    val title: String,
    val lines: List<String> = emptyList(),
    val choices: List<String> = emptyList(),
    val steps: List<TaskStep> = emptyList()
) {
    init {
        require(text(title, 20))
        require(lines.size in 0..4 && lines.all { text(it, 20) })
        require(choices.size in 0..4 && choices.all { text(it, 20) && it.trim().isNotEmpty() })
        require(steps.size in 0..4)
        require(listOf(lines.isNotEmpty(), choices.isNotEmpty(), steps.isNotEmpty()).count { it } == 1)
    }

    val isMenu: Boolean get() = choices.isNotEmpty()
    val isChecklist: Boolean get() = steps.isNotEmpty()

    private fun text(value: String, limit: Int): Boolean =
        value.trim().isNotEmpty() && value.length <= limit && value.all { it in ' '..'~' }
}
