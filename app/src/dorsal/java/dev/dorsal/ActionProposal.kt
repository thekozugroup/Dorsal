package dev.dorsal

import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Task

/** An unexecuted utility suggestion. Approval consumes this exact instance once. */
internal class ActionProposal(
    val task: Task,
    val prompt: String,
    val settings: AgentSettings,
    val form: AgentSettings?,
    val session: RpcSession?,
    val demo: Boolean
)
