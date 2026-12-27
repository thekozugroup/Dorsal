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
    val endpoint: String = "",
    // A private certificate is valid only for the exact approved endpoint.
    val certificate: ServerCertificate? = null
) {
    override fun toString() = "AgentSettings(provider=$provider)"
}

enum class Task(val title: String, internal val description: String = "") {
    SUMMARY("Device summary", "Read all five checks for a general health report."),
    BATTERY("Battery", "Read battery level and charging status."),
    STORAGE("Storage", "Check remaining space on the SD card."),
    FIRMWARE("Firmware", "Read the installed firmware version."),
    CLOCK("Clock", "Read the device date and time."),
    LINK("Connection", "Check connection and response time."),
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
        // Capability questions need neither a provider nor a device reading.
        when (normalizedCommand(text)) {
            "help", "what can you do", "what can you do for me", "what can i ask",
            "what can i ask you", "what are your capabilities", "how can you help" -> return HELP
        }

        var notice = ""
        val shortcut = localShortcut(text)
        val runbook = diagnosticRunbookTasks(text)
        val tasks = when {
            shortcut != null -> listOf(shortcut)
            runbook != null -> runbook
            settings.provider == Provider.OFFLINE -> localTasks(text)
            else -> try {
                completeReadings(text, planner.select(text, settings))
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

private const val HELP = "Ask about battery, SD card space, firmware, time or the connection. " +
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
private val diagnosticRunbook = Regex("""run (?:a )?(?:health |diagnostic )?runbook""")

internal fun normalizedCommand(text: String) = text.trim().trimEnd('.', '!', '?').lowercase().replace(spaces, " ")
    .replaceFirst(courtesy, "").removeSuffix(" please")

/** A named read-only diagnostic sequence. The explicit command is the approval; no loop or writes. */
internal fun diagnosticRunbookTasks(text: String): List<Task>? =
    if (diagnosticRunbook.matches(normalizedCommand(text))) Task.checks else null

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
    Task.LINK to "link bluetooth ble usb otg cable wired connected connectivity connection paired pairing ping latency",
    Task.POWER to "voltage ma mah milliamps amperage amps wattage",
    Task.HARDWARE to "hardware board revision target chipset",
    Task.STATUS to "locked running busy desktop",
    Task.COMPATIBILITY to "momentum mntm rpc compatible compatibility controls"
).mapValues { it.value.split(' ') }
private val summaryTerms = setOf(
    "summary", "status", "health", "overview", "diagnostic", "diagnostics", "report", "everything"
)

private val readCommand = Regex("""^(check|test|show|read|list|get|display|measure|give me)\b""")
private val splitReadings = Regex("""\s+(?:and|plus|&)\s+""")
private val exclusion = Regex(
    """\b(?:no|not|never|without|skip|ignore|omit|avoid|except|exclude|instead|\w+n['’]t)\b"""
)
private val restrictedRequest = Regex("""\b(?:only|or|sync|save|find|open|launch)\b""")
private val unsupportedTiming = Regex("""\b(?:throughput|how long\b.*\b(?:charge|charging|setup))\b""")
private val transfer = Regex("""\b(?:transfers?|transferring)\b""")
private val transferTiming = Regex("""\b(?:time|timing|speed|rate|duration|latency|long|fast|slow|measure)\b""")
private val timingPhrase = Regex("""\b(?:response[ -]time|(?:round[ -]trip|ping)(?:[ -]time)?)\b""")
private val latencyRequest = Regex("""\b(?:latency|how long\b.*\b(?:request|reply|command|response)\b.*\btake)\b""")
private val stateQuestion = Regex(
    """^(?:which|what|how much|how many|is|are)\b.*\b(?:installed|running|free|left|remaining|connected|charging|locked|working)\b"""
)

/** Some small models select just one function for a two-part question. Complete
 * only unambiguous reads, after validating the whole response. No second model
 * request is needed and utilities never come from this path. */
private fun completeReadings(question: String, selected: List<Task>): List<Task> {
    val text = normalizedCommand(question)
    limitedReadings(text)?.let { allowed -> return selected.filter { it in allowed } }
    if (Task.SUMMARY in selected || restrictedRequest.containsMatchIn(text)) return selected
    val direct = readCommand.containsMatchIn(text) || stateQuestion.containsMatchIn(text)
    if (selected.isEmpty()) {
        val local = namedReadings(text).singleOrNull() ?: return selected
        val explicit = direct || (local == Task.LINK &&
            (timingPhrase.containsMatchIn(text) || latencyRequest.containsMatchIn(text)))
        return if (explicit && local != Task.SUMMARY) listOf(local) else selected
    }
    if (!direct) return selected
    val parts = splitReadings.split(text)
    if (parts.size !in 2..Task.checks.size) return selected
    val named = parts.map { part ->
        namedReadings(part).singleOrNull()?.takeIf { it != Task.SUMMARY } ?: return selected
    }.distinct()
    return if (named.size > 1 && named.containsAll(selected)) (selected + named).distinct() else selected
}

private fun localTasks(text: String): List<Task> {
    val lower = normalizedCommand(text)
    return limitedReadings(lower) ?: namedReadings(lower)
}

/** A ping cannot measure file throughput or charging duration. For exclusions,
 * keep only explicit reads before the exclusion, including on provider failure.
 * Null leaves an ordinary question to the planner. */
private fun limitedReadings(text: String): List<Task>? {
    if (unsupportedTiming.containsMatchIn(text) ||
        (transfer.containsMatchIn(text) && transferTiming.containsMatchIn(text))) return emptyList()
    val boundary = exclusion.find(text) ?: return null
    val positive = text.substring(0, boundary.range.first).trimEnd()
    if (!readCommand.containsMatchIn(positive)) return emptyList()
    val omitted = namedReadings(text.substring(boundary.range.last + 1).trimStart())
    return namedReadings(positive).filterNot { it == Task.SUMMARY || it in omitted }
}

private fun namedReadings(lower: String): List<Task> {
    checkTitles[lower.trimEnd('.', '!', '?')]?.let { return listOf(it) }
    var normalized = lower.replace(buildDate, "build").replace(timingPhrase, "latency")
    if ("current" in normalized || "power details" in normalized)
        normalized = normalized.replace(electricalTerms, "amperage")
    val tokens = words.findAll(normalized).map { it.value }.toSet()
    val checks = phrases.filterValues { terms -> terms.any { it in tokens } }.keys.toMutableList()
    // “Which firmware am I running?” concerns the installed system, not the app loader.
    if (Task.FIRMWARE in checks && "running" in tokens && tokens.none { it in appStatusTerms })
        checks.remove(Task.STATUS)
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

private val appStatusTerms = setOf("app", "apps", "application", "desktop", "process", "anything", "busy", "locked")
