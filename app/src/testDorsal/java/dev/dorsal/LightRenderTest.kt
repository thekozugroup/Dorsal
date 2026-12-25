package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LightRenderTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val output = File(requireNotNull(System.getProperty("renders")))
    private val labels = listOf("Chat", "History", "Forge", "Apps", "Settings")

    private fun start() {
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        ui.setContent { DorsalApp(model) }
        ui.waitForIdle()
    }

    private fun frame(): Bitmap = ui.runOnIdle {
        val root = ui.activity.window.decorView
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    private fun capture(bitmap: Bitmap, name: String) {
        val file = File(output, "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun targets() = labels.map { label ->
        ui.onNodeWithContentDescription(label).assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
    }

    // The page gutters are unobstructed at these window sizes. Check both edges,
    // including all four corners, independently of any foreground controls.
    private fun assertFlatGutters(bitmap: Bitmap, dark: Boolean, page: String) {
        val expected = dorsalColors(dark).background.toArgb()
        for (x in listOf(2, bitmap.width - 3)) {
            for (y in 2 until bitmap.height - 2) {
                val actual = bitmap.getPixel(x, y)
                if (actual != expected) assertEquals("$page backdrop at ($x,$y)", expected, actual)
            }
        }
    }

    @Test fun tabSelectionGlidesWhileHitTargetsStayInPlace() {
        start()
        val before = targets()
        // At mdpi this row crosses the selection pill above every icon.
        val y = before.first().top.value.toInt() + 7
        val render = System.getenv("DORSAL_TAB_FRAMES") == "1"
        var serial = 0
        fun snapshot(): Double {
            val bitmap = frame()
            if (render) capture(bitmap, "motion/tabs/frame-${serial.toString().padStart(3, '0')}")
            serial++
            val dark = (0 until bitmap.width).filter { Color.red(bitmap.getPixel(it, y)) < 110 }
            bitmap.recycle()
            assertTrue("Selection missing in frame $serial at $y", dark.size in 30..70)
            return dark.average()
        }
        fun center(tab: String) = before[labels.indexOf(tab)].let { (it.left.value + it.right.value) / 2.0 }
        ui.mainClock.autoAdvance = false
        try {
            var from = snapshot()
            assertEquals(center("Chat"), from, 2.0)
            repeat(if (render) 19 else 0) { snapshot() }
            for (tab in listOf("History", "Forge", "Apps", "Settings", "Chat")) {
                val points = mutableListOf<Double>()
                ui.onNodeWithContentDescription(tab).performClick()
                repeat(if (render) 36 else 11) {
                    ui.mainClock.advanceTimeBy(32)
                    points += snapshot()
                }
                assertEquals(before, targets())
                ui.onNodeWithContentDescription(tab).assertIsSelected()
                val target = center(tab)
                assertEquals(target, points.last(), 2.1)
                assertTrue("Pill snapped without intermediate frames $points", points.distinct().size >= 4)
                assertTrue("Selection reversed on the way to $tab: $points", points.zipWithNext().all { (a, b) ->
                    if (target > from) b >= a else b <= a
                })
                from = points.last()
            }
            if (render) assertEquals(200, serial)
            // A second tap in flight should head straight to the new destination.
            ui.onNodeWithContentDescription("Apps").performClick()
            ui.mainClock.advanceTimeBy(64)
            ui.onNodeWithContentDescription("Forge").performClick()
            ui.mainClock.advanceTimeBy(384)
            ui.onNodeWithContentDescription("Forge").assertIsSelected()
            ui.onNodeWithText("Start with a template").assertIsDisplayed()
            assertEquals(before, targets())
        } finally { ui.mainClock.autoAdvance = true }
    }

    private fun checkPages(dark: Boolean) {
        start()
        val before = targets()
        for (label in labels) {
            val selected = ui.onNodeWithContentDescription(label)
            if (label != "Chat") selected.performClick()
            selected.assertIsSelected()
            for (other in labels - label) ui.onNodeWithContentDescription(other).assertIsNotSelected()
            if (label == "History") ui.waitUntil(5_000) {
                ui.onAllNodesWithText("No saved chats").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(before, targets())
            val rendered = frame()
            assertFlatGutters(rendered, dark, label)
            when {
                label == "Chat" -> capture(rendered, if (dark) "corner-night" else "pair")
                dark -> capture(rendered, "night-${label.lowercase()}")
            }
            rendered.recycle()
        }
    }

    @Test @Config(qualifiers = "w390dp-h844dp-xhdpi")
    fun lightThemeKeepsAllFivePageBackgroundsFlat() = checkPages(dark = false)

    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi")
    fun darkThemeKeepsAllFivePageBackgroundsFlat() = checkPages(dark = true)

    private fun checkIdleWindow(width: Int, height: Int) {
        start()
        val before = targets()
        val first = frame()
        assertEquals(width, first.width)
        assertEquals(height, first.height)
        assertFlatGutters(first, false, "Pairing")
        for (elapsed in listOf(250L, 1_000L, 12_000L)) {
            ui.mainClock.advanceTimeBy(elapsed)
            val next = frame()
            assertTrue("Idle screen changed after another $elapsed ms", first.sameAs(next))
            assertEquals(before, targets())
            next.recycle()
        }
        first.recycle()
    }

    @Test fun portraitStaysStillWhileIdle() = checkIdleWindow(390, 844)

    @Test @Config(qualifiers = "w680dp-h270dp-land-mdpi")
    fun shortLandscapeKeepsDockAndCenterStable() = checkIdleWindow(680, 270)

    @Test @Config(qualifiers = "w480dp-h480dp-mdpi")
    fun squareWindowKeepsDockAndCenterStable() = checkIdleWindow(480, 480)

    // Remove the foreground to catch gradients or tints in the middle of the page too.
    private fun checkFullSurface(dark: Boolean) {
        ui.setContent { DorsalTheme { } }
        val expected = dorsalColors(dark).background.toArgb()
        assertEquals(255, Color.alpha(expected))
        repeat(2) { sample ->
            if (sample > 0) ui.mainClock.advanceTimeBy(3_000)
            val bitmap = frame()
            val pixels = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            val index = pixels.indexOfFirst { it != expected }
            if (index >= 0) assertEquals("Backdrop at (${index % bitmap.width},${index / bitmap.width})",
                expected, pixels[index])
            bitmap.recycle()
        }
    }

    @Test fun lightSurfaceIsOneOpaqueColor() = checkFullSurface(dark = false)

    @Test @Config(qualifiers = "w320dp-h640dp-night-mdpi")
    fun darkSurfaceIsOneOpaqueColor() = checkFullSurface(dark = true)

    @Test fun restoringSettingsKeepsTheFlatSurfaceAndActiveTab() {
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        val tester = StateRestorationTester(ui)
        tester.setContent { DorsalApp(model) }
        ui.onNodeWithContentDescription("Settings").performClick().assertIsSelected()
        val before = targets()
        tester.emulateSavedInstanceStateRestore()
        ui.onNodeWithContentDescription("Settings").assertIsSelected()
        ui.onNodeWithText("Pair a Flipper").assertIsDisplayed()
        assertEquals(before, targets())
        val restored = frame()
        assertFlatGutters(restored, false, "Restored Settings")
        restored.recycle()
        ui.onNodeWithContentDescription("Forge").performClick().assertIsSelected()
        ui.onNodeWithText("Start with a template").assertIsDisplayed()
    }

    @Test fun idleThemeDoesNotRecomposeTheForeground() {
        var compositions = 0
        var presses = 0
        ui.setContent {
            DorsalTheme {
                SideEffect { compositions++ }
                Primary("Check my Flipper") { presses++ }
            }
        }
        val action = ui.onNodeWithText("Check my Flipper").assertIsDisplayed()
        val bounds = action.getUnclippedBoundsInRoot()
        val before = ui.runOnIdle { compositions }
        assertTrue(before > 0)
        ui.mainClock.advanceTimeBy(2_000)
        assertEquals(bounds, action.getUnclippedBoundsInRoot())
        assertEquals(before, ui.runOnIdle { compositions })
        action.assertIsEnabled().assertHeightIsAtLeast(48.dp).performClick()
        ui.runOnIdle { assertEquals(1, presses) }
    }
}
