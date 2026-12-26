package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Query
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** A destination and text derived solely from a fresh local summary. */
internal class HealthReport private constructor(val path: String, val text: String, val free: Long) {
    companion object {
        private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

        suspend fun collect(rpc: RpcSession, checkpoint: () -> Unit = {}, isUsb: Boolean = false): HealthReport? {
            suspend fun read(query: Query): Map<String, String> {
                checkpoint()
                return rpc.query(query)
            }
            val storage = read(Query.EXTERNAL)
            val free = storage["free"]?.toLongOrNull() ?: return null
            val total = storage["total"]?.toLongOrNull() ?: return null
            if (total <= 0 || free !in 0..total) return null

            val summary = Health(isUsb = isUsb, query = { query ->
                if (query == Query.EXTERNAL) storage else read(query)
            }).check(Task.SUMMARY)
            val time = LocalDateTime.now().withNano(0)
            val suffix = UUID.randomUUID().toString().takeLast(12)
            val path = "/ext/Dorsal-${time.format(stamp)}-$suffix.txt"
            val heading = "Dorsal device report\n$time\n\n"
            // Keep one small RPC even when a firmware build string is unusually long.
            val full = heading + summary.text + "\n"
            val text = if (full.encodeToByteArray().size <= 512) full else
                heading + summary.compact.joinToString("\n", postfix = "\n") { it.take(48) }
            return HealthReport(path, text, free)
        }
    }
}

internal suspend fun saveReport(rpc: RpcSession, checkpoint: () -> Unit = {}, isUsb: Boolean = false): CheckResult {
    fun result(message: String, vararg lines: String) = CheckResult(Task.SAVE_REPORT, message, lines.toList())
    fun noCard() = result("SD card unavailable. Insert a ready SD card in your Flipper.", "SD card unavailable")
    return try {
        val report = HealthReport.collect(rpc, checkpoint, isUsb) ?: return noCard()
        if (report.free < report.text.encodeToByteArray().size) {
            result("There isn’t enough free space on your Flipper’s SD card.", "SD card full")
        } else if (!rpc.createReport(report, checkpoint)) {
            result("A file with this name already exists. No report was written.", "File already exists")
        } else {
            result("Saved a device report to your Flipper’s SD card.\n${report.path}",
                "Saved to SD card", "Dorsal report", report.path.substringAfterLast('-'))
        }
    } catch (error: DeviceStatus) {
        when (error.code) {
            5, 7 -> noCard()
            9 -> result("Your Flipper denied SD card access.", "SD access denied")
            else -> result("Couldn’t save the report on your SD card (error ${error.code}).", "Save failed")
        }
    } catch (_: LinkError) {
        result("Couldn’t confirm the save. Check your Flipper’s SD card before trying again.", "Save unconfirmed")
    }
}
