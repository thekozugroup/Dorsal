package dev.dorsal

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Provider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgeJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val model get() = ViewModelProvider(ui.activity)[DorsalModel::class.java]
    private val studio get() = model.forge

    private fun settle() {
        val instance = model
        ui.waitUntil(10_000) {
            // Resume ViewModel continuations posted by the archive's I/O dispatcher.
            shadowOf(Looper.getMainLooper()).idle()
            !instance.forge.busy && !instance.saving
        }
        ui.waitForIdle()
    }

    @Before fun prepare() {
        settle()
        assertTrue(studio.ready)
    }

    @After fun cleanup() {
        ForgeArchive(model.getApplication<Application>()).write(emptyList())
        RuntimeEnvironment.setFontScale(1f)
    }

    @Test fun anExitingBlueprintDoesNotTakeOverBackOnTheNextPage() {
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("TV remote").performScrollTo().performClick()
        ui.onNodeWithText("Living room").assertExists()
        ui.mainClock.autoAdvance = false
        try {
            ui.onNodeWithContentDescription("Settings").performClick()
            // Flush the activity's posted snapshot changes between frames while
            // keeping the outgoing blueprint composed for its exit animation.
            repeat(3) {
                ui.waitForIdle()
                ui.mainClock.advanceTimeByFrame()
            }
            ui.onNodeWithContentDescription("Settings").assertIsSelected()
            ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.mainClock.advanceTimeBy(512)
        } finally { ui.mainClock.autoAdvance = true }
        ui.onNodeWithContentDescription("Chat").assertIsSelected()
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("Living room").assertExists()
        assertTrue(studio.dirty)
    }

    @Test fun aDraftProviderKeyIsRemovedFromChatAndForgeInDemo() {
        ui.onNodeWithText("Try a demo").performClick()
        val secret = "unsaved-credential"
        ui.runOnIdle {
            model.settingsDraft = dev.dorsal.agent.AgentSettings(dev.dorsal.agent.Provider.CUSTOM, key = secret)
            model.ask("battery $secret")
            model.forgeFromChat("NFC note $secret")
        }
        assertEquals(2, model.messages.size)
        assertTrue(model.messages.all { it.prompt == "Question removed" && !it.reply.contains(secret) })
        assertTrue(studio.prompt.isEmpty())
        assertNull(studio.draft)
        assertFalse(studio.generating)
    }

    private fun render() = ui.runOnIdle {
        val root = ui.activity.window.decorView
        Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
    }

    private fun capture(name: String, bitmap: Bitmap = render()) {
        val file = File(System.getProperty("renders"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    // Read the pixels drawn by the Android window, including alignment and quiet zone.
    // The QR matrix is rendered asynchronously and the previous version must not survive an edit.
    private fun captureQr(expected: String) {
        ui.onNodeWithContentDescription("QR preview").performScrollTo().assertIsDisplayed()
        var frame: Bitmap? = null
        ui.waitUntil(10_000) {
            val bitmap = render()
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val actual = try {
                QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
            } catch (_: ReaderException) { null }
            if (actual == expected) frame = bitmap else bitmap.recycle()
            frame != null
        }
        capture("qr", requireNotNull(frame))
    }

    private fun forge() {
        ui.onNodeWithContentDescription("Forge").assertHeightIsAtLeast(48.dp).performClick().assertIsSelected()
        ui.onNodeWithText("Forge").assertIsDisplayed()
    }

    private fun field(label: String) = ui.onNode(
        hasSetTextAction() and (hasText(label) or hasContentDescription(label))
    ).performScrollTo()

    private fun action(name: String) = ui.onNode(hasText(name) or hasContentDescription(name))
        .performScrollTo().assertIsDisplayed()

    private fun saveAndClose() {
        action("Save blueprint").assertIsEnabled().performClick()
        settle()
        assertFalse(studio.error, studio.dirty)
        assertNotNull(studio.saved)
        ui.onNodeWithContentDescription("Close blueprint").performClick()
        ui.onNodeWithText("Forge").assertIsDisplayed()
    }

    @Test fun offlineRevisionCanRepairAnInvalidDraftAndClearsItsInput() {
        forge()
        ui.runOnIdle { studio.open(ForgeDraft("Card", ForgeType.NFC, content = "")) }
        field("Revise on this phone").performTextReplacement("set text to Hello")
        action("Apply").assertIsEnabled().performClick()
        action("Apply").assertIsNotEnabled()
        assertEquals("Hello", studio.draft?.content)
        field("Revise on this phone").performTextReplacement("rename to Home")
        action("Apply").performClick()
        ui.onNodeWithText("You: set text to Hello").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("Forge: Updated the NFC note text.").assertExists()
        ui.onNodeWithText("You: rename to Home").assertExists()
        ui.onNodeWithText("Forge: Renamed the blueprint.").assertExists()
        field("Revise on this phone").performTextReplacement("rename to Office")
        ui.runOnIdle { studio.duplicate() }
        action("Apply").assertIsNotEnabled()
        ui.onNodeWithText("You: rename to Home").assertDoesNotExist()
        assertTrue(studio.items.isEmpty())
    }

    @Test fun askShowsAllChangesBeforeAcceptanceAndUndoStaysLocal() {
        forge()
        val note = ForgeDraft("Card", ForgeType.NFC, content = "Hello")
        val suggested = note.copy(title = "Entry", content = "Entry")
        val cloud = AgentSettings(Provider.OPENAI, key = "fixture-key-123")
        var calls = 0
        ui.runOnIdle {
            ReflectionHelpers.setField(studio, "planner", blueprintPlanner { calls++; suggested })
            ReflectionHelpers.getField<MutableState<AgentSettings>>(model, "settings\$delegate").value = cloud
            studio.open(note)
        }
        fun ask(text: String) {
            field("Request a change").performTextReplacement(text)
            action("Ask ${cloud.provider.title}").performClick()
            settle()
        }
        ask("Call it Entry")
        action("Title: Entry")
        action("Text: Entry")
        assertEquals(note, studio.draft)
        action("Discard changes").performClick()
        assertEquals(note, studio.draft)
        assertTrue(studio.history.isEmpty())
        ask("Call it Entry")
        action("Apply changes").performClick()
        assertEquals(suggested, studio.draft)
        action("Renamed the blueprint. Updated the NFC note text.")
        ask("undo that")
        action("Undid the last revision on this phone.")
        assertEquals(note, studio.draft)
        assertEquals(2, calls)
        assertTrue(studio.items.isEmpty())
        assertNull(studio.review)
    }

    @Test fun anOversizedPromptCanBeShortenedWithoutReplacingTheEntireMessage() {
        forge()
        val message = "a".repeat(300)
        ui.onNodeWithContentDescription("Forge request").performTextInput("QR code for $message")
        ui.onNodeWithContentDescription("Create blueprint").performClick()
        settle()
        val content = field("Text or HTTPS link")
        content.performTextReplacement(message.dropLast(1))
        assertEquals(299, studio.draft?.content?.length)
        action("Save blueprint").assertIsNotEnabled()
        content.performTextReplacement(message.take(128))
        action("Save blueprint").assertIsEnabled()
    }

    @Test fun invalidFileNameDoesNotMarkValidCardTextAsAnError() {
        forge()
        action("NFC note").performClick()
        field("Text or HTTPS link").performTextReplacement("Visit the east gate")
        field("File name").performTextReplacement("Meet/gate")
        val error = SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Error)
        field("File name").assert(error)
        field("Text or HTTPS link").assert(!error)
        action("Save blueprint").assertIsNotEnabled()
        field("File name").performTextReplacement("Meet gate")
        field("File name").assert(!error)
        action("Save blueprint").assertIsEnabled()
    }

    @Test fun offlinePromptCreatesQrWithAnEditablePreviewAndSurvivesRotation() {
        forge()
        ui.onNodeWithText("Try “A Sony TV remote with volume and mute”").assertIsDisplayed()
        ui.onNodeWithContentDescription("Create blueprint").assertIsNotEnabled()
        for (title in listOf("TV remote", "QR code", "NFC note")) ui.onNodeWithText(title).assertExists()
        capture("forge")
        val url = "https://example.org/visit"
        ui.onNodeWithContentDescription("Forge request").performTextInput("Make a QR code for $url")
        ui.onNodeWithContentDescription("Create blueprint").performClick()
        settle()
        ui.onNodeWithText("Blueprint").assertIsDisplayed()
        assertEquals(ForgeType.QR, studio.draft?.type)
        assertEquals(url, studio.draft?.content)
        field("File name").performTextReplacement("Visitor guide")
        val updated = "$url/today"
        field("Text or HTTPS link").performTextReplacement(updated)
        ui.activityRule.scenario.recreate()
        settle()
        field("File name").assertTextContains("Visitor guide")
        field("Text or HTTPS link").assertTextContains(updated)
        captureQr(updated)
        action("File preview").performClick()
        ui.onNodeWithText("Message: $updated", substring = true).performScrollTo().assertIsDisplayed()
        action("Connect by Bluetooth").assertIsEnabled()
        action("Connect by USB").assertIsEnabled()
        assertTrue(studio.dirty)
        assertTrue(studio.items.isEmpty())
    }

    @Test fun chatToEditableRemoteAndSavedCollectionThenPinAndPreviewInDemo() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Question for Dorsal")
            .performTextInput("Forge an LG TV remote with power and mute")
        ui.onNodeWithContentDescription("Send").performClick()
        settle()
        ui.onNodeWithText("Blueprint").assertIsDisplayed()
        assertEquals(TvProfile.LG, studio.draft?.profile)
        assertEquals(listOf("Power", "Mute"), studio.draft?.buttons)
        val send = ui.onNodeWithText("Try sending in demo").assertIsDisplayed()
        val node = send.assertHeightIsAtLeast(52.dp).fetchSemanticsNode()
        assertEquals(node.size.height.toFloat(), node.boundsInRoot.height, 1f)
        capture("blueprint")
        field("File name").performTextReplacement("Living room")
        saveAndClose()
        action("QR code").performClick()
        field("File name").performTextReplacement("Visitor guide")
        field("Text or HTTPS link").performTextReplacement("https://example.org/visit")
        saveAndClose()
        assertEquals(listOf("Visitor guide", "Living room"), studio.items.map { it.draft.title })
        val title = action("Living room")
        capture("vault")
        title.performClick()
        assertEquals("Living room", studio.saved?.draft?.title)
        action("Pin to Flipper").performClick()
        assertEquals(studio.saved, studio.pinned)
        action("Try sending in demo").performClick()
        settle()
        assertFalse(studio.sending)
        assertTrue(studio.message.contains("Demo only"))
        assertTrue(studio.message.contains("/ext/infrared/Living room.ir"))
        assertEquals(2, ForgeArchive(model.getApplication<Application>()).read().size)
    }

    @Test @Config(qualifiers = "w320dp-h600dp-night-xhdpi")
    fun compactNightNfcTemplateWithEnlargedText() {
        RuntimeEnvironment.setFontScale(1.4f)
        ui.activityRule.scenario.recreate()
        settle()
        forge()
        action("NFC note").performClick()
        ui.onNodeWithText("Blueprint").assertIsDisplayed()
        field("File name").performTextReplacement("West entrance")
        field("Text or HTTPS link").performTextReplacement("Meet at the café")
        assertEquals(ForgeType.NFC, studio.draft?.type)
        assertEquals("Meet at the café", studio.draft?.content)
        ui.onNodeWithText("Flipper may show", substring = true).assertExists()
        action("Save blueprint").assertIsEnabled()
        capture("forge-compact-night")
        saveAndClose()
        action("West entrance").performClick()
        field("Text or HTTPS link").assertTextContains("Meet at the café")
    }
}
