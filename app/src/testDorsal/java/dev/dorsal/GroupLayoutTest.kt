package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GroupLayoutTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private fun capture(name: String): Bitmap {
        ui.waitForIdle()
        val bitmap = ui.runOnIdle {
            val root = ui.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        File(System.getProperty("renders"), "$name.png").also {
            it.parentFile?.mkdirs()
            it.outputStream().use { out -> assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) }
        }
        return bitmap
    }

    @Test @Config(sdk = [26, 35], qualifiers = "w360dp-h720dp-mdpi")
    fun exteriorCornersRevealTheBackdropAndInnerCornersRemainSmall() {
        ui.onNodeWithContentDescription("Settings").performClick()
        val bounds = ui.onNodeWithText("Pair a Flipper").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val bitmap = capture("group-corners-${android.os.Build.VERSION.SDK_INT}")
        val left = bounds.left.toInt()
        val top = bounds.top.toInt()
        val bottom = bounds.bottom.toInt()
        fun pixel(x: Int, y: Int) = bitmap.getPixel(left + x, y)
        fun distance(a: Int, b: Int) = listOf(0, 8, 16).sumOf { shift ->
            kotlin.math.abs(((a shr shift) and 255) - ((b shr shift) and 255))
        }
        // At mdpi the point four pixels from both edges is inside a 6 dp arc
        // and outside a 24 dp arc. Compare with nearby background and fill.
        val outer = pixel(4, top + 4)
        val inner = pixel(4, bottom - 5)
        assertTrue(distance(outer, pixel(-2, top + 4)) < distance(outer, pixel(28, top + 4)))
        assertTrue(distance(inner, pixel(-2, bottom - 5)) > distance(inner, pixel(28, bottom - 5)))
    }

    @Test @Config(qualifiers = "w320dp-h640dp-night-xhdpi")
    fun compactSettingsHasTwoDpGapsAndAccessibleFiveTabBar() {
        for (label in listOf("Chat", "History", "Forge", "Apps", "Settings")) {
            ui.onNodeWithContentDescription(label).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        ui.onNodeWithContentDescription("Settings").performClick().assertIsSelected()
        capture("settings-night")
        fun checkGaps(vararg labels: String) {
            val positions = labels.map { label ->
                ui.onNodeWithText(label).assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            }
            for ((first, second) in positions.zipWithNext()) {
                assertEquals(2f, (second.top - first.bottom).value, 0.5f)
            }
        }
        checkGaps("Pair a Flipper", "Connect by USB", "Health check", "Clear pairing")
        checkGaps("On device", "OpenRouter", "ChatGPT", "Custom", "DeepSeek")
        ui.onNodeWithText("Clear pairing").performClick()
        ui.onNodeWithText("Cancel").performClick()
        ui.onNodeWithText("Pair a Flipper").assertIsDisplayed()
    }

    @Test fun pinnedBlueprintReachesFlipperWithExplicitReviewThenBack() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("TV remote").performScrollTo().performClick()
        ui.onNodeWithText("Save blueprint").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Pin to Flipper").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Pin to Flipper").performScrollTo().performClick()
        ui.onNodeWithText("Open Flipper controls").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Forge Living room", substring = true).assertExists()
        ui.onNodeWithContentDescription("Press OK to review the file", substring = true).assertExists()
        ui.onNodeWithText("OK").performClick()
        ui.onNodeWithContentDescription("Save to SD card?", substring = true).assertExists()
        ui.onNodeWithContentDescription("simulate sending the file", substring = true).assertExists()
        ui.onNodeWithContentDescription("Flipper Up").assertIsNotEnabled()
        capture("forge-controls")
        val model = androidx.lifecycle.ViewModelProvider(ui.activity)[DorsalModel::class.java]
        assertTrue(model.messages.isEmpty())
        ui.onNodeWithText("OK").performClick()
        ui.onNodeWithContentDescription("No file written", substring = true).assertExists()
        ui.onNodeWithContentDescription("Press OK to review the file", substring = true).assertExists()
        ui.onNodeWithContentDescription("Flipper Back").performClick()
        ui.onNodeWithContentDescription("Flipper Back").performClick()
        ui.onNodeWithText("Return to chat").performClick()
        ui.onNodeWithText("Demo only. No file was written.").assertIsDisplayed()
        assertEquals("Forge Living room.ir", model.messages.single().prompt)
        assertTrue(model.messages.single().fromDevice)
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("Delete blueprint").performScrollTo().performClick()
        ui.onNodeWithText("Delete").performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Forge").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("Living room").assertDoesNotExist()
    }
}
