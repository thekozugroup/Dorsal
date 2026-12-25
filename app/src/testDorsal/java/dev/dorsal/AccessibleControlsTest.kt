package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Insets
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibleControlsTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val tabs = listOf("Chat", "History", "Forge", "Apps", "Settings")
    private val tab = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)
    private fun launch(name: String) = ui.onNode(tab and hasContentDescription(name)).performClick().assertIsSelected()

    @After fun restore() = RuntimeEnvironment.setFontScale(1f)

    private fun capture(name: String) {
        ui.waitForIdle()
        val rendered = ui.runOnIdle {
            val view = ui.activity.window.decorView
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        val file = File(System.getProperty("renders"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(rendered.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        rendered.recycle()
    }

    /** API 35 fixture. Feed Android insets through the real Compose owner. */
    private fun insets(keyboard: Int, cutout: Int = 0) {
        ui.runOnUiThread {
            val root = ui.activity.findViewById<ViewGroup>(android.R.id.content)
            val density = ui.activity.resources.displayMetrics.density
            fun px(dp: Int) = (dp * density).toInt()
            val value = WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, px(26), 0, 0))
                .setInsets(WindowInsets.Type.navigationBars(), Insets.of(0, 0, 0, px(24)))
                .setInsets(WindowInsets.Type.displayCutout(), Insets.of(px(cutout), 0, 0, 0))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, px(keyboard)))
                .setVisible(WindowInsets.Type.ime(), keyboard > 0).build()
            root.dispatchApplyWindowInsets(value)
        }
        ui.waitForIdle()
    }

    @Test fun composerMovesOnceAboveTheKeyboardAndDockReturnsWhenItCloses() {
        ui.onNodeWithText("Try a demo").performClick()
        val input = ui.onNodeWithContentDescription("Question for Dorsal")
        input.performTextInput("Current time?")
        insets(keyboard = 310)
        ui.onAllNodes(tab).assertCountEquals(0)
        val send = ui.onNodeWithContentDescription("Send").assertIsDisplayed().assertIsEnabled()
        val bottom = send.getUnclippedBoundsInRoot().bottom
        assertTrue("Keyboard overlap or double inset at $bottom", bottom in 480.dp..534.dp)
        input.assertIsFocused().assertTextContains("Current time?")
        capture("keyboard-chat")
        insets(keyboard = 0)
        ui.onAllNodes(tab).assertCountEquals(5)
        assertTrue(ui.onNode(tab and isSelected()).getUnclippedBoundsInRoot().bottom <= 820.dp)
        input.assertTextContains("Current time?")
        send.performClick()
        ui.onNodeWithText("Current time?").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w640dp-h320dp-land-xhdpi")
    fun keyboardAndSideCutoutStillLeaveSpaceToFilterApps() {
        launch("Apps")
        val search = ui.onNodeWithContentDescription("Search apps")
        search.performTextInput("dic")
        insets(keyboard = 158, cutout = 36)
        ui.onAllNodes(tab).assertCountEquals(0)
        val field = search.getUnclippedBoundsInRoot()
        assertTrue("Search field overlaps the cutout at $field", field.left >= 36.dp && field.top >= 26.dp)
        val item = ui.onNodeWithText("Dice").assertIsDisplayed()
        assertTrue(item.getUnclippedBoundsInRoot().top < 162.dp)
        capture("keyboard-apps")
        insets(keyboard = 0, cutout = 36)
        ui.onNode(tab and hasContentDescription("Apps")).assertIsDisplayed().assertIsSelected()
        search.assertTextContains("dic")
    }

    @Test @Config(qualifiers = "w480dp-h480dp-xhdpi")
    fun squareWindowKeepsFocusedSearchAndResultsAboveIme() {
        launch("Apps")
        val search = ui.onNodeWithContentDescription("Search apps")
        search.performTextInput("dic")
        insets(keyboard = 260)
        search.assertIsDisplayed().assertIsFocused().assertTextContains("dic")
        val item = ui.onNodeWithText("Dice").assertIsDisplayed()
        capture("keyboard-square")
        val bounds = item.getUnclippedBoundsInRoot()
        assertTrue("First result below keyboard at $bounds", bounds.bottom <= 220.dp)
        insets(keyboard = 0)
        search.assertIsFocused().assertTextContains("dic")
        ui.onNode(tab and hasContentDescription("Apps")).assertIsSelected()
    }

    private fun nodesHaveNamesAndTargets() {
        val density = ui.activity.resources.displayMetrics.density
        for (node in ui.onAllNodes(hasClickAction()).fetchSemanticsNodes()) {
            val names = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
            val words = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }
            val editor = SemanticsActions.SetText in node.config
            assertTrue("Interactive item without a name: $node",
                editor || names.any { it.isNotBlank() } || words.any { it.text.isNotBlank() })
            if (!editor && node.boundsInRoot.width > 0 && node.boundsInRoot.height > 0) {
                assertTrue("Short touch target: $node", node.size.height / density >= 47.9f)
                assertTrue("Narrow touch target: $node", node.size.width / density >= 47.9f)
            }
        }
    }

    @Test fun tabsAreNamedControlsAndHaveAnUnambiguousSelection() {
        for (label in tabs) {
            launch(label)
            ui.onAllNodes(tab).assertCountEquals(5)
            ui.onAllNodes(tab and isSelected()).assertCountEquals(1)
            nodesHaveNamesAndTargets()
        }
        ui.onNodeWithText("Clear pairing").performScrollTo().performClick()
        ui.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        ui.onNodeWithContentDescription("Settings").assertIsSelected()
    }

    @Test fun keyboardFocusCanActivateAndMoveBetweenTabs() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        ui.runOnUiThread { ui.activity.window.decorView.requestFocusFromTouch() }
        ui.onRoot().performKeyInput { pressKey(Key.Tab) }
        val start = ui.onNode(tab and hasContentDescription("History"))
        start.performSemanticsAction(SemanticsActions.RequestFocus)
        start.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        start.assertIsSelected()
        start.performKeyInput { pressKey(Key.Tab) }
        val forge = ui.onNode(tab and hasContentDescription("Forge"))
        forge.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        forge.assertIsSelected()
        ui.onNodeWithText("Start with a template").assertExists()
    }

    @Test @Config(qualifiers = "w320dp-h600dp-xhdpi")
    fun largeTextAndSmallPhoneKeepKeyActionsReachable() {
        RuntimeEnvironment.setFontScale(2f)
        ui.activityRule.scenario.recreate()
        capture("large-start")
        ui.onNodeWithText("Try a demo").assertIsDisplayed().performClick()
        launch("Settings")
        capture("large-settings")
        nodesHaveNamesAndTargets()
        ui.onNodeWithText("Custom").performScrollTo().performClick()
        ui.onNodeWithText("API endpoint").performScrollTo().assertIsDisplayed()
        launch("Forge")
        ui.onNodeWithText("TV remote").performScrollTo().performClick()
        capture("large-tv")
        ui.onNodeWithText("Save blueprint").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Try sending in demo").performScrollTo().assertIsDisplayed()
        nodesHaveNamesAndTargets()
        for (name in tabs) {
            ui.onNode(tab and hasContentDescription(name)).assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
    }

    @Test @Config(qualifiers = "w680dp-h270dp-land-xhdpi")
    fun landscapeWithSystemBarsStillHasRoomForResults() {
        launch("Apps")
        capture("landscape-apps")
        ui.onNodeWithContentDescription("Search apps").assertIsDisplayed()
        ui.onNodeWithText("Snake").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Close").performClick()
        ui.onNodeWithContentDescription("Search apps").performTextInput("Dice")
        ui.onNode(hasText("Dice") and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear search").performClick()
        launch("Settings")
        ui.onNodeWithText("Health check").performScrollTo().assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w280dp-h480dp-xhdpi")
    fun narrowSplitKeepsFiveFullSizeTabTargets() {
        for (name in tabs) {
            val node = ui.onNode(tab and hasContentDescription(name))
            node.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsDisplayed()
                .performClick().assertIsSelected()
        }
        capture("narrow-settings")
    }

    @Test @Config(qualifiers = "w240dp-h500dp-xhdpi")
    fun veryNarrowWindowCanScrollToTheLastTab() {
        val end = ui.onNode(tab and hasContentDescription("Settings"))
        end.performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(48.dp).performClick().assertIsSelected()
        ui.onNode(tab and hasContentDescription("Chat")).performScrollTo().performClick().assertIsSelected()
    }

    @Test @Config(qualifiers = "w320dp-h390dp-xhdpi")
    fun filteringOnShortPhoneKeepsSelectedChipInSight() {
        launch("Apps")
        val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        ui.onNode(horizontal and hasScrollToIndexAction()).performScrollToNode(hasText("Sub-GHz"))
        val selected = ui.onNode(hasText("Sub-GHz") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected))
        selected.performClick().assertIsSelected()
        ui.onNodeWithContentDescription("Search apps").performTextInput("Weather")
        selected.assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Weather Station").assertIsDisplayed()
        capture("narrow-apps")
        ui.activityRule.scenario.recreate()
        selected.assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Weather Station").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w320dp-h420dp-night-xhdpi")
    fun crossCategorySearchPreservesTheQueryAndBringsAllBackIntoView() {
        launch("Apps")
        val horizontal = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)
        ui.onNode(horizontal and hasScrollToIndexAction()).performScrollToNode(hasText("Sub-GHz"))
        val chip = SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)
        ui.onNode(hasText("Sub-GHz") and chip).performClick().assertIsSelected()
        val search = ui.onNodeWithContentDescription("Search apps")
        search.performTextInput("diCe")
        ui.onNodeWithText("No matching apps in Sub-GHz.").assertIsDisplayed()
        val broaden = ui.onNodeWithText("Search all categories")
        broaden.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        capture("night-apps-filter")
        broaden.performClick()
        search.assertTextContains("diCe")
        ui.onNode(hasText("All") and chip).assertIsDisplayed().assertIsSelected()
        ui.onNodeWithText("Dice").assertIsDisplayed()
        broaden.assertDoesNotExist()
        search.performTextReplacement("nothing like this")
        ui.onNodeWithText("No matching apps", substring = true).assertIsDisplayed()
        broaden.assertDoesNotExist()
    }

    @Test @Config(qualifiers = "w390dp-h844dp-night-xhdpi")
    fun demoInstructionsAndSpokenActionsMatchSinglePageResults() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        ui.onNodeWithText("Try Flipper controls").performScrollTo().performClick()
        val up = ui.onNodeWithContentDescription("Flipper Up")
        val down = ui.onNodeWithContentDescription("Flipper Down")
        val ok = ui.onNodeWithText("OK")
        val menu = ui.onNodeWithContentDescription("Use Up or Down to choose a task", substring = true)
        menu.assertIsDisplayed()
        up.assertIsEnabled()
        down.assertIsEnabled()
        ok.performClick()
        menu.assertDoesNotExist()
        val result = ui.onNodeWithContentDescription("Press OK to repeat or Back for the menu.", substring = true)
        result.assertIsDisplayed()
        assertEquals("repeat", ok.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        up.assertIsNotEnabled()
        down.assertIsNotEnabled()
        capture("night-flipper-result")
        ok.performClick()
        result.assertIsDisplayed()
        ui.onNodeWithContentDescription("Flipper Back").performClick()
        menu.assertIsDisplayed()
        up.assertIsEnabled()
        down.assertIsEnabled()
    }
}
