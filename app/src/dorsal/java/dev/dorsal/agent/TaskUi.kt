package dev.dorsal.agent

import dev.dorsal.wire.TaskScreen

/** A model response for the guided-task loop. It never executes a device action. */
sealed interface TaskUiPlan {
    data class Show(val screen: TaskScreen) : TaskUiPlan
    data class Finish(val reply: String) : TaskUiPlan
    data object ScanNfc : TaskUiPlan
    data object SaveNfc : TaskUiPlan
    data object CaptureHandshake : TaskUiPlan
    data object SaveLfFob : TaskUiPlan
    data object ScanLfFob : TaskUiPlan
    data class SaveLfRaw(val psk: Boolean = false) : TaskUiPlan
}

internal fun TaskUiPlan.containsSensitive(check: (String) -> Boolean): Boolean = when (this) {
    is TaskUiPlan.Show -> check(screen.title) || screen.lines.any(check) || screen.choices.any(check)
    is TaskUiPlan.Finish -> check(reply)
    TaskUiPlan.ScanNfc -> false
    TaskUiPlan.SaveNfc -> false
    TaskUiPlan.CaptureHandshake -> false
    TaskUiPlan.SaveLfFob -> false
    TaskUiPlan.ScanLfFob -> false
    is TaskUiPlan.SaveLfRaw -> false
}
