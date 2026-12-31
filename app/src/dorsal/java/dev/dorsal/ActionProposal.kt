package dev.dorsal

import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Task

/** An unexecuted utility suggestion. Approval consumes this exact instance once. */
internal class ActionProposal(
    val task: Task?,
    val prompt: String,
    val settings: AgentSettings,
    val form: AgentSettings?,
    val session: RpcSession?,
    val demo: Boolean,
    val native: NativeSnapshot? = null,
) {
    init { require((task == null) != (native == null)) }
    private val created = android.os.SystemClock.elapsedRealtime()
    fun expired() = native != null && android.os.SystemClock.elapsedRealtime() - created >= 30_000
    val title get() = task?.title ?: requireNotNull(native).action.title
    val description get() = task?.description ?: requireNotNull(native).description
}
