package dev.dorsal

import android.content.Context
import android.media.AudioAttributes
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import dev.dorsal.agent.Task
import dev.dorsal.wire.Query
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.abs

/** Each explicit shortcut maps to a single action. Acknowledgement and readback are distinct. */
internal suspend fun utility(task: Task, context: Context, rpc: RpcSession): CheckResult = try {
    when (task) {
        Task.FIND_PHONE -> vibratePhone(context)
        Task.FIND_FLIPPER -> {
            rpc.locate()
            CheckResult(task, "Your Flipper accepted the locator alert.", listOf("Alert accepted"))
        }
        Task.SYNC_CLOCK -> {
            rpc.syncClock()
            val reading = try { rpc.query(Query.CLOCK) } catch (_: DeviceStatus) { emptyMap() }
            verifyClock(reading, LocalDateTime.now())
        }
        else -> error("Expected a local shortcut")
    }
} catch (_: DeviceStatus) {
    CheckResult(task, "Your Flipper declined this action. Check its firmware and try again.",
        listOf("Action declined", "Check firmware"))
}

internal fun verifyClock(reading: Map<String, String>, now: LocalDateTime): CheckResult {
    val time = reading["time"]
    val date = reading["date"]
    val stamp = runCatching { LocalDateTime.parse("${date}T$time") }.getOrNull()
    return if (stamp != null && abs(Duration.between(now, stamp).toMillis()) <= 3000L) {
        CheckResult(Task.SYNC_CLOCK, "Clock synced and verified\n$time · $date", listOf("Clock synced", "$time", "$date"))
    } else {
        CheckResult(Task.SYNC_CLOCK, "The Flipper accepted the time, but I couldn’t verify it. Check the clock.",
            listOf("Time sent", "Check the clock"))
    }
}

@Suppress("DEPRECATION")
private fun vibratePhone(context: Context): CheckResult {
    val vibrator = if (Build.VERSION.SDK_INT >= 31)
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    else context.getSystemService(Vibrator::class.java)
    if (vibrator?.hasVibrator() != true)
        return CheckResult(Task.FIND_PHONE, "This phone has no vibrator.", listOf("No vibrator"))
    val effect = VibrationEffect.createWaveform(longArrayOf(0, 500, 240, 500, 240, 500), -1)
    val usage = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT).build()
    vibrator.vibrate(effect, usage)
    return CheckResult(Task.FIND_PHONE, "Requested three vibrations. Your phone’s notification settings apply.",
        listOf("Vibration requested", "3 short pulses"))
}
