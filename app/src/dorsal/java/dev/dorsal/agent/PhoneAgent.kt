package dev.dorsal.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

enum class Provider(val title: String, val defaultModel: String) {
    OFFLINE("On device", ""),
    OPENROUTER("OpenRouter", "openai/gpt-4.1-mini"),
    OPENAI("ChatGPT", "gpt-4.1-mini"),
    CUSTOM("Custom", ""),
    DEEPSEEK("DeepSeek", "deepseek-flash")
}

data class AgentSettings(
    val provider: Provider = Provider.OFFLINE,
    val model: String = "",
    val key: String = "",
    val endpoint: String = ""
) {
    override fun toString() = "AgentSettings(provider=$provider)"
}

enum class Task(val title: String, internal val description: String = "") {
    SUMMARY("Device summary", "Read all five checks for a general health report."),
    BATTERY("Battery", "Read battery level and charging status."),
    STORAGE("Storage", "Check remaining space on the SD card."),
    FIRMWARE("Firmware", "Read the installed firmware version and build date."),
    CLOCK("Clock", "Read the device date and time."),
    LINK("Connection", "Check Bluetooth connection and response time."),
    POWER("Power details", "Read current, voltage and rated, remaining and full battery capacities."),
    HARDWARE("Hardware", "Read the device model, board revision, hardware target and firmware API version."),
    STATUS("Device status", "Check whether the desktop is locked and if an app is running."),
    COMPATIBILITY("Compatibility", "Check RPC version, firmware family, Momentum version and button support."),
    FIND_PHONE("Find phone"),
    FIND_FLIPPER("Find Flipper"),
    SAVE_REPORT("Save report"),
    SYNC_CLOCK("Sync clock");

    val isCheck get() = this in checks

    companion object {
        // Only these read-only tasks can be selected by a provider or included in a summary.
        val basic = listOf(BATTERY, STORAGE, FIRMWARE, CLOCK, LINK)
        val checks: List<Task> = listOf(SUMMARY) + basic + listOf(POWER, HARDWARE, STATUS, COMPATIBILITY)
    }
}

/** The model selects checks once. The phone owns the readings and renders them locally. */
class PhoneAgent internal constructor(private val planner: RemotePlanner) {
    constructor() : this(RemotePlanner())

    suspend fun ask(
        question: String,
        settings: AgentSettings,
        perform: suspend (Task) -> String
    ): String {
        coroutineContext.ensureActive()
        val text = question.trim()
        if (text.isEmpty()) return HELP
        if (text.length > 1_000) return "Please shorten your question to 1,000 characters."

        var notice = ""
        val shortcut = localShortcut(text)
        val tasks = when {
            shortcut != null -> listOf(shortcut)
            settings.provider == Provider.OFFLINE -> localTasks(text)
            else -> try {
                planner.select(text, settings)
            } catch (failure: PlanningFailure) {
                if (!failure.canUseLocal) return failure.hint
                val local = localTasks(text)
                if (local.isEmpty()) return "${failure.hint}\n\n$HELP"
                notice = "${failure.hint} I used the on-device checks.\n\n"
                local
            }
        }
        if (tasks.isEmpty()) return HELP

        return notice + runSelected(tasks, perform)
    }

    /** Menu shortcuts and reruns use the same deadlines as typed questions. */
    internal suspend fun runSelected(tasks: List<Task>, perform: suspend (Task) -> String): String {
        // The summary already includes every reading. Keep GATT requests in order.
        val selected = tasks.distinct().filterNot { Task.SUMMARY in tasks && it in Task.basic }
        val readings = selected.map { task ->
            coroutineContext.ensureActive()
            val unavailable = if (task.isCheck) "${task.title} unavailable. Check the connection and try again."
                else "Couldn’t confirm whether “${task.title}” finished."
            try {
                withTimeoutOrNull(if (task == Task.SUMMARY || task == Task.SAVE_REPORT) 35_000L else 15_000L) {
                    perform(task).take(2_000).trim().ifEmpty { unavailable }
                } ?: if (task.isCheck) "${task.title} timed out. Check the connection and try again." else unavailable
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unavailable
            }
        }
        return readings.joinToString("\n\n")
    }
}

private const val HELP = "Ask about battery, SD card space, firmware, time or Bluetooth. " +
    "Try “Check my Flipper” for a full report. Local commands include “Find my phone”, " +
    "“Find my Flipper”, “Save report” and “Sync the clock”."

private val spaces = Regex("""\s+""")
private val courtesy = Regex("""^(?:(?:can|could|would) you )?(?:please )?""")
private val findPhone = Regex("""find (?:my |the )?phone""")
private val findFlipper = Regex("""find (?:my |the )?flipper(?: zero)?""")
private val saveSummary = Regex("""save (?:a |my |the )?(?:health |device )?report(?: to (?:the |my )?(?:sd card|flipper))?""")
private val syncClock = Regex(
    """sync (?:my |the )?(?:flipper(?: zero)?(?:['’]s)? )?(?:clock|time)(?: (?:with|to) (?:my |the )?phone)?"""
)

internal fun normalizedCommand(text: String) = text.trim().trimEnd('.', '!', '?').lowercase().replace(spaces, " ")
    .replaceFirst(courtesy, "").removeSuffix(" please")

/** Only a complete, explicit command may trigger a utility. Never infer one from keywords. */
internal fun localShortcut(text: String): Task? {
    val command = normalizedCommand(text)
    return when {
        findPhone.matches(command) -> Task.FIND_PHONE
        findFlipper.matches(command) -> Task.FIND_FLIPPER
        saveSummary.matches(command) -> Task.SAVE_REPORT
        syncClock.matches(command) -> Task.SYNC_CLOCK
        else -> null
    }
}

private val words = Regex("[a-z0-9]+")
private val buildDate = Regex("""\bbuild[ -]+date\b""")
private val checkTitles = Task.checks.associateBy { it.title.lowercase() }
private val electricalTerms = Regex("""\b(?:(?:battery|charging|charge|discharge) current|current draw|power details)\b""")
private val combinedCurrent = Regex("""\b(?:and|plus) current(?:[?!.,]|$)""")
private val phrases = mapOf(
    Task.BATTERY to "battery batteries charging charger charged charge power percentage percent juice",
    Task.STORAGE to "space storage sd microsd disk memory room",
    Task.FIRMWARE to "firmware fw software version build",
    Task.CLOCK to "clock date time drift timezone",
    Task.LINK to "link bluetooth ble connected connectivity connection paired pairing ping latency",
    Task.POWER to "voltage ma mah milliamps amperage amps wattage",
    Task.HARDWARE to "hardware board revision target chipset",
    Task.STATUS to "locked running busy desktop",
    Task.COMPATIBILITY to "momentum mntm rpc compatible compatibility controls"
).mapValues { it.value.split(' ') }
private val summaryTerms = setOf(
    "summary", "status", "health", "overview", "diagnostic", "diagnostics", "report", "everything"
)

private fun localTasks(text: String): List<Task> {
    val lower = text.lowercase()
    checkTitles[lower.trimEnd('.', '!', '?')]?.let { return listOf(it) }
    var normalized = lower.replace(buildDate, "build")
        .replace("response time", "latency").replace("round trip", "ping")
    if ("current" in normalized || "power details" in normalized)
        normalized = normalized.replace(electricalTerms, "amperage")
    val tokens = words.findAll(normalized).map { it.value }.toSet()
    val checks = phrases.filterValues { terms -> terms.any { it in tokens } }.keys.toMutableList()
    // “Current time” and “Is this firmware current?” shouldn't trigger extra power reads.
    if ("current" in tokens && (checks.isEmpty() || combinedCurrent.containsMatchIn(normalized))) checks.add(Task.POWER)
    if ("capacity" in tokens) checks.add(if (Task.BATTERY in checks || Task.POWER in checks) Task.POWER else Task.STORAGE)
    if (Task.COMPATIBILITY in checks) checks.remove(Task.FIRMWARE)
    if (checks.isNotEmpty()) return checks
    val device = "flipper" in tokens || "device" in tokens
    if (tokens.any { it in summaryTerms } ||
        (device && tokens.any { it == "check" || it == "how" || it == "info" })
    ) return listOf(Task.SUMMARY)
    return emptyList()
}
