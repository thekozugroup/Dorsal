package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @org.junit.After fun restoreTextScale() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val data = ui.runOnIdle {
            val root = ui.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        val file = File(System.getProperty("renders"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { data.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun demo() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        ui.waitUntil(5000) { ui.onAllNodesWithText("Try Flipper controls").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun homeToHardwareToChat() {
        ui.onNodeWithText("Scan for devices").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        ui.onNodeWithText("Android needs Location", substring = true).assertDoesNotExist()
        ui.onNodeWithContentDescription("Settings").assertWidthIsAtLeast(48.dp)
        capture("pair")
        demo()
        capture("home")
        ui.onNodeWithText("Try Flipper controls").performClick()
        ui.onNodeWithContentDescription("Flipper Down").performClick()
        capture("controls")
        ui.onNodeWithText("OK").performClick()
        capture("result")
        ui.onNodeWithContentDescription("Flipper Back").performClick()
        ui.onNodeWithContentDescription("Flipper Back").performClick()
        ui.onNodeWithText("Return to chat").performClick()
        ui.onNodeWithText("Battery 82%", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("Check my storage and firmware")
        ui.onNodeWithContentDescription("Send").performClick()
        ui.onNodeWithText("SD card", substring = true).assertIsDisplayed()
        capture("chat")
        ui.onAllNodesWithText("Pin").onFirst().performClick()
        ui.onNodeWithText("Unpin").assertExists()
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("New demo chat").performScrollTo().performClick()
        ui.onNodeWithText("Pinned checks").assertExists()
        ui.onNodeWithContentDescription("Device details").performClick()
        ui.onNodeWithText("Exit demo").performClick()
        ui.onNodeWithText("Scan for devices").assertExists()
    }

    @Test @Config(sdk = [26, 30])
    fun earlierPhonesCanUseForgeAndSettingsBeforePairing() {
        val rationale = ui.onNodeWithText("Android needs Location to scan for devices.")
            .assertIsDisplayed().getUnclippedBoundsInRoot()
        val scan = ui.onNodeWithText("Scan for devices").assertIsDisplayed().getUnclippedBoundsInRoot()
        org.junit.Assert.assertTrue("Explain the permission before Scan", rationale.bottom <= scan.top)
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("TV remote").performScrollTo().performClick()
        ui.onNodeWithText("Connect by Bluetooth").performScrollTo().assertIsEnabled()
        ui.onNodeWithText("Bluetooth scanning needs Location access").assertIsDisplayed()
        ui.onNodeWithText("Connect by USB").performScrollTo().assertIsEnabled()
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Pair a Flipper").assertIsDisplayed()
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("Living room").assertExists()
    }

    @Test fun settingsAndDeniedPermission() {
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("OpenRouter").performScrollTo().performClick()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        capture("settings")
        ui.onNodeWithText("OpenRouter API key").performScrollTo().performTextInput("fixture-token")
        ui.onNodeWithText("DeepSeek").performScrollTo().performClick()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        ui.onNodeWithContentDescription("Chat").performClick()
        ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java].denied() }
        ui.onNodeWithText("Open settings").assertIsDisplayed()
        ui.onNodeWithText("Scan again").assertIsDisplayed()
        capture("denied")
        ui.onNodeWithText("Back to setup").performClick()
        demo()
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("Draft in demo")
        ui.onNodeWithText("Exit demo").performScrollTo().performClick()
        demo()
        ui.onNodeWithText("Draft in demo").assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w320dp-h600dp-xhdpi")
    fun compactWithLargeText() {
        RuntimeEnvironment.setFontScale(1.4f)
        ui.activityRule.scenario.recreate()
        capture("compact")
        demo()
        ui.onNodeWithText("Try Flipper controls").performScrollTo().assertIsDisplayed()
        capture("compact-demo")
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("How much space is left?")
        ui.activityRule.scenario.recreate()
        ui.onNodeWithContentDescription("Question for Dorsal").assertTextContains("How much space is left?")
            .performClick().performImeAction()
        ui.onNodeWithText("SD card", substring = true).assertIsDisplayed()
        capture("compact-chat")
        ui.onNodeWithContentDescription("Device details").performClick()
        ui.onNodeWithText("Flipper controls").performScrollTo().performClick()
        ui.onNodeWithText("Stop controls").performScrollTo().assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w840dp-h980dp-night-xhdpi")
    fun wideDark() {
        ui.onNodeWithText("Scan for devices").assertIsDisplayed()
        capture("wide-night")
        demo()
        ui.onNodeWithText("Check my Flipper").performClick()
        ui.onNodeWithText("SD card", substring = true).assertIsDisplayed()
        capture("wide-chat")
    }

    @Test fun utilitiesAreSimulatedAndCannotBePinnedAsChecks() {
        demo()
        ui.onNodeWithText("All tools").performScrollTo().performClick()
        capture("tools")
        ui.onNodeWithText("Sync clock").performClick()
        ui.onNodeWithText("Demo only. Dorsal would copy", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Choose a tool").performClick()
        ui.onNodeWithText("Find Flipper").performClick()
        ui.onNodeWithText("Demo only. Your Flipper", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("Find my phone")
        ui.onNodeWithContentDescription("Send").performClick()
        ui.onNodeWithText("Demo only. Your phone", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Pin").assertDoesNotExist()
        ui.onNodeWithText("Run again").assertDoesNotExist()
        capture("utilities")
    }

    private fun assertPairingActionsVisible() {
        for (label in listOf("Scan for devices", "Try a demo")) {
            val action = ui.onNodeWithText(label).assertIsDisplayed().assertIsEnabled()
                .assertHeightIsAtLeast(48.dp).fetchSemanticsNode()
            org.junit.Assert.assertEquals("$label is clipped", action.size.height.toFloat(), action.boundsInRoot.height, 1f)
        }
    }

    @Test @Config(qualifiers = "w680dp-h270dp-land-xhdpi")
    fun shortLandscapeShowsBothPairingActionsWithoutScrolling() {
        assertPairingActionsVisible()
        capture("landscape-pair")
    }

    @Test @Config(qualifiers = "w680dp-h320dp-land-xhdpi")
    fun landscapeHasScrollableControlsAndAccessibleAnswers() {
        assertPairingActionsVisible()
        demo()
        ui.onNodeWithText("Try Flipper controls").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Flipper Up").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Sync clock selected", substring = true).assertExists()
        ui.onNodeWithText("OK").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Demo only", substring = true).assertExists()
        ui.onNodeWithText("Stop controls").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Question for Dorsal").assertIsDisplayed()
        val origin = ui.onNodeWithText("From Flipper").assertIsDisplayed().fetchSemanticsNode()
        org.junit.Assert.assertEquals(origin.size.height.toFloat(), origin.boundsInRoot.height, 1f)
        capture("landscape-chat")
    }
}
