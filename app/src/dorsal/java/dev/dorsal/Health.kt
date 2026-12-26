package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Query
import java.time.Duration
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs

internal data class CheckResult(val task: Task, val text: String, val compact: List<String>)

/**
 * One instance per question, report or physical OK press. Several checks use the
 * same power or device reply. Share those successful reads only within this run.
 */
internal class Health(
    private val query: suspend (Query) -> Map<String, String>,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val tick: () -> Long = System::nanoTime,
    private val isUsb: Boolean = false
) {
    private var power: Map<String, String>? = null
    private var device: Map<String, String>? = null

    private suspend fun read(type: Query): Map<String, String> = try {
        when (type) {
            Query.POWER -> power ?: query(type).also { power = it }
            Query.DEVICE -> device ?: query(type).also { device = it }
            else -> query(type)
        }
    } catch (_: DeviceStatus) { emptyMap() }

    suspend fun check(task: Task): CheckResult = when (task) {
        Task.SUMMARY -> {
            val results = Task.basic.map { check(it) }
            val rows = results.map { it.compact.first() }
            CheckResult(task, results.joinToString("\n\n") { it.text }, listOf(
                rows[0], rows[1], rows[2], rows[3].removePrefix("Time ") + "  " + rows[4].removePrefix("Ping ")
            ))
        }
        Task.BATTERY -> {
            val p = read(Query.POWER)
            val charge = p["charge_level"].percent()
            val health = p["battery_health"].percent()
            val state = when (p["charge_state"]) {
                "charging" -> "Charging"
                "charged" -> "Fully charged"
                "discharging" -> "On battery"
                else -> null
            }
            val temp = p["battery_temp"]?.toIntOrNull()?.takeIf { it in -50..120 }
            val rows = listOfNotNull("Battery  ${charge ?: "n/a"}", state, health?.let { "Health   $it" },
                temp?.let { "Temp     $it C" })
            val detail = listOfNotNull(health?.let { "$it health" }, temp?.let { "$it °C" }).joinToString(" · ")
            val text = listOfNotNull("Battery ${charge ?: "unavailable"}", state).joinToString(" · ") +
                (if (detail.isEmpty()) "" else "\n$detail")
            CheckResult(task, text, rows)
        }
        Task.STORAGE -> {
            val external = read(Query.EXTERNAL).space("SD card")
            val internal = read(Query.INTERNAL).space("Internal")
            CheckResult(task, external.first + "\n" + internal.first, listOf(external.second, internal.second))
        }
        Task.FIRMWARE -> {
            val values = read(Query.DEVICE)
            val fw = values["firmware_version"]
            val momentum = momentumLabel(fw, values["firmware_origin_fork"])
            val model = values["hardware_model"]
            val date = values["firmware_build_date"]
            CheckResult(task, listOfNotNull("Firmware ${momentum ?: fw ?: "unavailable"}", model, date).joinToString("\n"),
                listOfNotNull(momentum ?: "FW  ${fw ?: "n/a"}", model, date))
        }
        Task.CLOCK -> {
            val values = read(Query.CLOCK)
            val time = values["time"]
            val date = values["date"]
            val stamp = runCatching { LocalDateTime.parse("${date}T$time") }.getOrNull()
            if (stamp == null) CheckResult(task, "Clock unavailable", listOf("Time n/a"))
            else {
                val drift = Duration.between(now(), stamp).seconds
                val amount = if (abs(drift) < 120) "${abs(drift)} s" else "${abs(drift) / 60} min"
                val hint = when {
                    abs(drift) <= 2 -> "Matches phone"
                    drift > 0 -> "$amount ahead"
                    else -> "$amount behind"
                }
                CheckResult(task, "Flipper time $time · $date\n$hint" +
                    (if (abs(drift) > 2) " compared with this phone" else ""), listOf("Time $time", date!!, hint))
            }
        }
        Task.LINK -> {
            val start = tick()
            query(Query.PING)
            val latency = ((tick() - start) / 1_000_000).coerceAtLeast(0)
            val status = if (isUsb) "USB connected" else "Bluetooth connected"
            CheckResult(task, "$status\n$latency ms round trip", listOf("Ping $latency ms", status))
        }
        Task.POWER -> {
            val values = read(Query.POWER)
            fun line(key: String, label: String, unit: String): String? =
                values[key]?.toIntOrNull()?.takeIf { it in -10000..30000 }?.let { "$label $it $unit" }
            val rows = listOfNotNull(line("battery_voltage", "Voltage", "mV"),
                line("battery_current", "Current", "mA"), line("capacity_remain", "Left", "mAh"),
                line("capacity_full", "Full", "mAh"), line("capacity_design", "Rated", "mAh"))
            details(task, rows)
        }
        Task.HARDWARE -> {
            val values = read(Query.DEVICE)
            val major = values["firmware_api_major"]
            val minor = values["firmware_api_minor"]
            details(task, listOfNotNull(values["hardware_model"], values["hardware_target"]?.let { "Target F$it" },
                values["hardware_ver"]?.let { "Board rev. $it" }, if (major != null && minor != null) "API $major.$minor" else null))
        }
        Task.STATUS -> {
            // Stock and Momentum use PB_CommandStatus_ERROR (1) for an unlocked desktop.
            val state = try { query(Query.DESKTOP); "Screen locked" }
                catch (e: DeviceStatus) { if (e.code == 1) "Screen unlocked" else "Lock unavailable" }
            val busy = when (read(Query.APP_STATUS)["busy"]) {
                "true" -> "App loader busy"
                "false" -> "App loader idle"
                else -> "Loader unavailable"
            }
            details(task, listOf(state, busy))
        }
        Task.COMPATIBILITY -> {
            val version = read(Query.VERSION)
            val protocol = listOfNotNull(version["major"], version["minor"]).joinToString(".")
            val values = read(Query.DEVICE)
            val firmware = values["firmware_version"]
            val family = momentumLabel(firmware, values["firmware_origin_fork"]) ?: firmware?.let { "FW $it" }
            details(task, listOfNotNull(family, protocol.takeIf { it.isNotBlank() }?.let { "RPC $it" },
                if (supportsButtons(protocol)) "Buttons supported" else "Chat only"))
        }
        else -> error("This task is not a reading")
    }
}

private fun details(task: Task, values: List<String>): CheckResult {
    val rows = values.ifEmpty { listOf("${task.title} unavailable") }
    return CheckResult(task, rows.joinToString("\n"), rows)
}

private fun String?.percent() = this?.toIntOrNull()?.takeIf { it in 0..100 }?.let { "$it%" }

private fun Map<String, String>.space(label: String): Pair<String, String> {
    val free = get("free")?.toLongOrNull()
    val total = get("total")?.toLongOrNull()
    if (total == null || total <= 0 || free == null || free !in 0..total)
        return "$label unavailable" to "$label n/a"
    val remaining = amount(free)
    val short = if (label == "SD card") "SD" else "Int"
    return "$label · $remaining free of ${amount(total)}" to "$short $remaining free"
}

internal fun amount(bytes: Long): String {
    var number = bytes.toDouble()
    var i = 0
    val units = listOf("B", "KiB", "MiB", "GiB", "TiB")
    while (i < units.lastIndex && number >= 1024) { number /= 1024; i++ }
    val value = String.format(Locale.ROOT, if (number >= 100) "%.0f" else "%.1f", number).removeSuffix(".0")
    return "$value ${units[i]}"
}

/** Illustrative answers for the explicitly selected offline demo. No device or provider access. */
internal fun example(task: Task) = when (task) {
    Task.POWER -> details(task, listOf("Voltage 4020 mV", "Current -35 mA", "Left 1681 mAh", "Full 2050 mAh", "Rated 2100 mAh"))
    Task.HARDWARE -> details(task, listOf("Flipper Zero", "Target F7", "Board rev. 12", "API 87.0"))
    Task.STATUS -> details(task, listOf("Screen unlocked", "App loader idle"))
    Task.COMPATIBILITY -> details(task, listOf("FW 1.3.4", "RPC 0.25", "Buttons supported"))
    Task.SAVE_REPORT -> CheckResult(task, "Demo only. A new text report would be saved on your Flipper’s SD card.",
        listOf("Demo only", "Save report to SD"))
    Task.SUMMARY -> CheckResult(task,
        "Battery 82% · On battery\nSD card · 12.4 GiB free\nFirmware 1.3.4\nFlipper time 10:24 · Matches phone\nBluetooth · 34 ms round trip",
        listOf("Battery 82%", "SD 12.4 GiB free", "FW 1.3.4", "10:24    34 ms"))
    Task.BATTERY -> CheckResult(task, "Battery 82% · On battery\n97% health · 25 °C",
        listOf("Battery 82%", "On battery", "Health 97%", "Temp 25 C"))
    Task.STORAGE -> CheckResult(task, "SD card · 12.4 GiB free of 16 GiB\nInternal · 112 KiB free of 256 KiB",
        listOf("SD 12.4 GiB free", "Internal 112 KiB"))
    Task.FIRMWARE -> CheckResult(task, "Firmware 1.3.4\nFlipper Zero", listOf("FW 1.3.4", "Flipper Zero"))
    Task.CLOCK -> CheckResult(task, "Flipper time 10:24 · Matches phone", listOf("Time 10:24", "Matches phone"))
    Task.LINK -> CheckResult(task, "Bluetooth connected\n34 ms round trip", listOf("Ping 34 ms", "Bluetooth connected"))
    Task.FIND_PHONE -> CheckResult(task, "Demo only. Your phone would vibrate three times.",
        listOf("Demo only", "3 short vibrations"))
    Task.FIND_FLIPPER -> CheckResult(task, "Demo only. Your Flipper would play its locator alert.",
        listOf("Demo only", "Locator alert"))
    Task.SYNC_CLOCK -> CheckResult(task, "Demo only. Dorsal would copy your phone’s date and time to the Flipper.",
        listOf("Demo only", "Use phone time"))
}
