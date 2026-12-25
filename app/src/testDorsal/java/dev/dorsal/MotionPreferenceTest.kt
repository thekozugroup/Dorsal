package dev.dorsal

import android.app.Application
import android.content.Intent
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class MotionPreferenceTest {
    @Test fun observerReactsToBatterySaverAndReducedMotionAndDetaches() {
        val app: Application = RuntimeEnvironment.getApplication()
        val resolver = app.contentResolver
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val battery = shadowOf(requireNotNull(app.getSystemService(PowerManager::class.java)))
        val message = Intent(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        val main = shadowOf(Looper.getMainLooper())
        @Suppress("DEPRECATION") // Robolectric's test-only receiver inspection spans SDK 26–35.
        fun receivers() = shadowOf(app).getReceiversForIntent(message).size
        fun observers() = shadowOf(resolver).getContentObservers(uri).size
        fun saver(value: Boolean) {
            battery.setIsPowerSaveMode(value)
            app.sendBroadcast(message)
            main.idle()
        }
        fun scale(value: Float) {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, value)
            resolver.notifyChange(uri, null)
            main.idle()
        }
        scale(1f)
        saver(false)
        val firstReceivers = receivers()
        val firstObservers = observers()
        repeat(2) {
            val speeds = mutableListOf<Float>()
            val listener = CoroutineScope(Dispatchers.Main.immediate).launch {
                motionPreference(app).collect { speeds += it }
            }
            try {
                main.idle()
                assertEquals(firstReceivers + 1, receivers())
                assertEquals(firstObservers + 1, observers())
                saver(true)
                scale(0f)
                saver(false)
                scale(2f)
                scale(1f)
                assertEquals(listOf(1f, 0f, .5f, 1f), speeds)
            } finally {
                listener.cancel()
                main.idle()
                scale(1f)
                saver(false)
            }
            assertEquals(firstReceivers, receivers())
            assertEquals(firstObservers, observers())
        }
    }
}
