package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LongState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LightRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val time = mutableLongStateOf(0L)
    private val output = File(requireNotNull(System.getProperty("renders")))

    private fun start() {
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        ui.setContent { DorsalApp(model, time) }
        ui.waitForIdle()
    }

    private fun frame(millis: Long): Bitmap {
        ui.runOnIdle { time.longValue = millis * 1_000_000L }
        ui.waitForIdle()
        return ui.runOnIdle {
            val root = ui.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
    }

    private fun capture(bitmap: Bitmap, name: String) {
        val file = File(output, "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun recordIfRequested(folder: String) {
        if (System.getenv("DORSAL_MOTION_FRAMES") != "1") return
        // Actual Compose window with fixed timestamps for reproducible video previews.
        repeat(288) { i ->
            val rendered = frame(i * 1000L / 12)
            capture(rendered, "motion/$folder/frame-${i.toString().padStart(3, '0')}")
            rendered.recycle()
        }
    }

    private fun difference(a: Bitmap, b: Bitmap, x: Int, y: Int) =
        listOf(0, 8, 16).sumOf { shift ->
            abs((a.getPixel(x, y) shr shift and 255) - (b.getPixel(x, y) shr shift and 255))
        }

    @Test fun tabSelectionGlidesWhileHitTargetsStayInPlace() {
        start()
        val labels = listOf("Chat", "History", "Forge", "Apps", "Settings")
        fun bounds() = labels.map { ui.onNodeWithContentDescription(it).getUnclippedBoundsInRoot() }
        val before = bounds()
        val y = before.first().top.value.toInt() + 7
        val render = System.getenv("DORSAL_TAB_FRAMES") == "1"
        var serial = 0
        fun snapshot(): Double {
            val bitmap = frame(32L * serial)
            if (render) capture(bitmap, "motion/tabs/frame-${serial.toString().padStart(3, '0')}")
            serial++
            val dark = (0 until bitmap.width).filter { Color.red(bitmap.getPixel(it, y)) < 110 }
            bitmap.recycle()
            assertTrue("Selection missing in frame $serial at $y", dark.size in 30..70)
            return dark.average()
        }
        ui.mainClock.autoAdvance = false
        try {
            val home = snapshot()
            assertEquals(before.first().let { (it.left.value + it.right.value) / 2.0 }, home, 2.0)
            val itinerary = if (render) listOf("History", "Forge", "Apps", "Settings", "Chat") else listOf("Settings")
            repeat(if (render) 19 else 0) { snapshot() }
            for (tab in itinerary) {
                val points = mutableListOf<Double>()
                ui.onNodeWithContentDescription(tab).performClick()
                repeat(if (render) 36 else 11) {
                    ui.mainClock.advanceTimeBy(32)
                    points += snapshot()
                }
                assertEquals(before, bounds())
                ui.onNodeWithContentDescription(tab).assertIsSelected()
                val target = before[labels.indexOf(tab)].let { (it.left.value + it.right.value) / 2.0 }
                assertEquals(target, points.last(), 2.1)
                assertTrue("Pill snapped without intermediate frames $points", points.distinct().size >= 4)
            }
            // A second tap in flight should head straight to the new destination.
            ui.onNodeWithContentDescription("Apps").performClick()
            ui.mainClock.advanceTimeBy(64)
            ui.onNodeWithContentDescription("Forge").performClick()
            ui.mainClock.advanceTimeBy(384)
            ui.onNodeWithContentDescription("Forge").assertIsSelected()
            ui.onNodeWithText("Start with a template").assertIsDisplayed()
            assertEquals(before, bounds())
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun onlyCornerColorsMoveAndTheDockKeepsItsBounds() {
        start()
        val action = ui.onNodeWithText("Scan for devices")
        val dock = ui.onNodeWithContentDescription("Settings")
        val actionBefore = action.getUnclippedBoundsInRoot()
        val dockBefore = dock.getUnclippedBoundsInRoot()
        val first = frame(0)
        val second = frame(12_000)
        capture(first, "corner-day")
        capture(second, "corner-later")
        val w = first.width
        val h = first.height
        val cyan = first.getPixel(8, 8)
        val amber = first.getPixel(w - 8, h - 8)
        assertTrue(Color.blue(cyan) - Color.red(cyan) > 20)
        assertTrue(Color.red(amber) - Color.blue(amber) > 15)
        assertTrue("Top light must move", difference(first, second, 8, h / 5) > 5)
        assertTrue("Lower light must move", difference(first, second, w - 8, h - h / 5) > 4)
        for (x in 2 until w step 5) for (y in h * 46 / 100..h * 54 / 100 step 5) {
            assertEquals("Fixed middle at $x,$y", first.getPixel(x, y), second.getPixel(x, y))
        }
        assertEquals(actionBefore, action.getUnclippedBoundsInRoot())
        assertEquals(dockBefore, dock.getUnclippedBoundsInRoot())
        assertTrue("A full 24 x 31 s cycle must loop", first.sameAs(frame(744_000)))
        recordIfRequested("day")
    }

    @Test fun maximumClockStepStaysSubtleAcrossBothGutters() {
        start()
        var peak = 0
        for (phase in listOf(0L, 3_000L, 6_000L, 12_000L, 18_000L, 23_900L, 30_900L, 743_900L)) {
            val before = frame(phase)
            val after = frame(phase + LIGHT_MAX_STEP_MS)
            for (x in listOf(4, 12, before.width - 12, before.width - 4)) {
                for (y in 4 until before.height - 4 step 4) {
                    val a = before.getPixel(x, y)
                    val b = after.getPixel(x, y)
                    for (shift in 0..16 step 8) {
                        peak = maxOf(peak, abs((a ushr shift and 255) - (b ushr shift and 255)))
                    }
                }
            }
            before.recycle()
            after.recycle()
        }
        println("Ambient color step $peak at $LIGHT_MAX_STEP_MS ms")
        assertTrue("Unexpected RGB change of $peak", peak in 1..2)
    }

    private fun compactMotion(width: Int, height: Int) {
        start()
        val labels = listOf("Chat", "History", "Forge", "Apps", "Settings")
        fun targets() = labels.map { label ->
            ui.onNodeWithContentDescription(label).assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
        }
        val bounds = targets()
        val first = frame(0)
        assertEquals(width, first.width)
        assertEquals(height, first.height)
        var aqua = 0
        var amber = 0
        val shorter = minOf(width, height)
        for (millis in listOf(6_000L, 12_000L, 18_000L)) {
            val next = frame(millis)
            // Only the center is protected on short windows. The vertical edges can change
            // even at half height, so sample each unobscured gutter independently.
            for (d in shorter / 5..shorter * 2 / 5 step 4) {
                aqua = maxOf(aqua, difference(first, next, 8, d))
                amber = maxOf(amber, difference(first, next, width - 8, height - d))
            }
            for (x in width * 48 / 100..width * 52 / 100 step 2) {
                for (y in height * 48 / 100..height * 52 / 100 step 2) {
                    assertEquals("Center shifted at ($x,$y) after $millis ms", first.getPixel(x, y), next.getPixel(x, y))
                }
            }
            assertEquals(bounds, targets())
            next.recycle()
        }
        first.recycle()
        assertTrue("No movement in cyan gutter", aqua > 5)
        assertTrue("No movement in amber gutter", amber > 4)
    }

    @Test @Config(qualifiers = "w680dp-h270dp-land-mdpi")
    fun shortLandscapeKeepsDockAndCenterStable() = compactMotion(680, 270)

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun squareWindowKeepsDockAndCenterStable() = compactMotion(480, 480)

    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi")
    fun darkThemeShowsTheSamePaletteAndAllFiveSelectedStates() {
        start()
        val labels = listOf("Chat", "History", "Forge", "Apps", "Settings")
        val first = frame(0)
        capture(first, "corner-night")
        assertTrue(Color.blue(first.getPixel(8, 8)) > Color.red(first.getPixel(8, 8)))
        val amber = first.getPixel(first.width - 8, first.height - 8)
        assertTrue(Color.red(amber) > Color.blue(amber))
        for ((index, label) in labels.withIndex()) {
            val selected = ui.onNodeWithContentDescription(label)
            selected.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
            for (other in labels - label) ui.onNodeWithContentDescription(other).assertIsNotSelected()
            if (label == "History") ui.waitUntil(5_000) {
                ui.onAllNodesWithText("No saved chats").fetchSemanticsNodes().isNotEmpty()
            }
            if (index > 0) capture(frame(4_000L * index), "night-${label.lowercase()}")
        }
        recordIfRequested("night")
    }

    @Test fun timeAdvancesOnlyWhileTheWindowIsFocusedAndResumed() {
        val focus = mutableStateOf(true)
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        ui.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        lateinit var clock: LongState
        ui.mainClock.autoAdvance = false
        try {
            ui.setContent {
                val info = object : WindowInfo by LocalWindowInfo.current {
                    override val isWindowFocused get() = focus.value
                }
                CompositionLocalProvider(LocalWindowInfo provides info, LocalLifecycleOwner provides owner) {
                    clock = rememberLightClock()
                }
            }
            fun advance(): Long {
                ui.mainClock.advanceTimeBy(1_000)
                ui.waitForIdle()
                return clock.longValue
            }
            val first = advance()
            assertTrue("Motion must advance", first > 0L)
            ui.runOnUiThread { focus.value = false }
            val unfocused = advance()
            assertEquals(unfocused, advance())
            ui.runOnUiThread { focus.value = true }
            // Let the new effect register its main-dispatcher lifecycle observer.
            advance()
            assertTrue("Motion resumes after regaining focus", advance() > unfocused)
            ui.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.STARTED }
            val paused = advance()
            assertEquals(paused, advance())
            ui.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
            advance()
            assertTrue("Motion resumes after onResume", advance() > paused)
        } finally {
            ui.mainClock.autoAdvance = true
            ui.runOnUiThread { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
        }
    }

    @Test fun reducedMotionSurvivesRestorationWithoutLosingPhaseOrDisablingControls() {
        val tester = StateRestorationTester(ui)
        val resolver = ui.activity.applicationContext.contentResolver
        val key = Settings.Global.ANIMATOR_DURATION_SCALE
        val original = Settings.Global.getFloat(resolver, key, 1f)
        fun setScale(value: Float) {
            Settings.Global.putFloat(resolver, key, value)
            resolver.notifyChange(Settings.Global.getUriFor(key), null)
            shadowOf(Looper.getMainLooper()).idle()
        }
        lateinit var clock: LongState
        lateinit var composition: Any
        var presses = 0
        fun advance(): Long {
            ui.mainClock.advanceTimeBy(1_000)
            ui.waitForIdle()
            return clock.longValue
        }
        ui.mainClock.autoAdvance = false
        try {
            setScale(1f)
            tester.setContent {
                val window = object : WindowInfo by LocalWindowInfo.current {
                    override val isWindowFocused = true
                }
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    composition = remember { Any() }
                    clock = rememberLightClock()
                    DorsalTheme(clock) { Primary("Check my Flipper") { presses++ } }
                }
            }
            advance()
            assertTrue(advance() > 0L)
            setScale(0f)
            val paused = advance()
            assertEquals(paused, advance())
            val previous = composition
            // Restoration needs the rule to run the dispose and recreate frames.
            ui.mainClock.autoAdvance = true
            tester.emulateSavedInstanceStateRestore()
            assertNotSame(previous, composition)
            assertEquals(paused, clock.longValue)
            ui.onNodeWithText("Check my Flipper").assertIsDisplayed().assertIsEnabled()
                .assertHeightIsAtLeast(48.dp).performClick()
            assertEquals(1, presses)
            ui.mainClock.autoAdvance = false
            assertEquals(paused, advance())
            setScale(1f)
            advance()
            assertTrue("Restored clock must resume", advance() > paused)
        } finally {
            setScale(original)
            ui.mainClock.autoAdvance = true
        }
    }

    @Test fun layerUpdatesDoNotRecomposeTheForeground() {
        var compositions = 0
        ui.setContent {
            DorsalTheme(time) {
                SideEffect { compositions++ }
                Primary("Fixed", action = {})
            }
        }
        ui.waitForIdle()
        val before = compositions
        val button = ui.onNodeWithText("Fixed").getUnclippedBoundsInRoot()
        repeat(60) { i -> ui.runOnIdle { time.longValue = i * 50_000_000L } }
        ui.waitForIdle()
        assertEquals(button, ui.onNodeWithText("Fixed").getUnclippedBoundsInRoot())
        assertEquals(before, compositions)
    }

    @Test fun ambientTicksAreSparseWithoutSlowingTheClockOrTabSelection() {
        lateinit var clock: LongState
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        ui.mainClock.autoAdvance = false
        try {
            ui.setContent {
                val info = object : WindowInfo by LocalWindowInfo.current {
                    override val isWindowFocused = true
                }
                CompositionLocalProvider(LocalWindowInfo provides info) {
                    clock = rememberLightClock()
                    DorsalApp(model, clock)
                }
            }
            ui.mainClock.advanceTimeBy(500)
            ui.waitForIdle()
            val initial = clock.longValue
            val steps = mutableListOf<Long>()
            var previous = initial
            ui.onNodeWithContentDescription("Apps").performClick()
            repeat(125) { index ->
                ui.mainClock.advanceTimeByFrame()
                val value = clock.longValue
                if (value != previous) steps.add(value - previous)
                previous = value
                if (index == 17) {
                    ui.onNodeWithContentDescription("Apps").assertIsSelected()
                    ui.onNodeWithContentDescription("Search apps").assertIsDisplayed()
                }
            }
            // 125 Compose clock frames are 2 seconds. A slower repaint rate must
            // keep the 24/31 second paths running at their intended speed.
            assertTrue("Ambient redraws in two seconds: $steps", steps.size in 10..14)
            assertTrue(steps.all { it in 1..LIGHT_MAX_STEP_MS * 1_000_000L })
            assertTrue("Elapsed ns: ${previous - initial}", previous - initial in 1_800_000_000L..2_200_000_000L)
        } finally { ui.mainClock.autoAdvance = true }
    }
}
