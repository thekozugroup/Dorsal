package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Build
import android.os.Looper
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Provider
import dev.dorsal.agent.Task
import kotlinx.coroutines.awaitCancellation
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class UsbUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var model: DorsalModel
    private val link = SimulatedUsbLink()

    private fun settle(condition: () -> Boolean = { true }) {
        ui.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.saving && model.forge.ready && !model.forge.busy && condition()
        }
        ui.waitForIdle()
    }

    @Before fun prepare() {
        shadowOf(ui.activity.application).denyPermissions(*nearbyPermissions)
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        model.openCable = { link }
        settle()
    }

    @After fun cleanup() {
        ui.runOnIdle { model.disconnect() }
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun assertNoScan() {
        assertFalse(model.scanning)
        assertNull(shadowOf(ui.activity).lastRequestedPermission)
    }

    private fun field(label: String) = ui.onNode(
        hasSetTextAction() and (hasText(label) or hasContentDescription(label))
    ).performScrollTo()

    private fun capture(name: String) {
        val bitmap = ui.runOnIdle {
            val root = ui.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        val file = File(System.getProperty("renders"), "usb-$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }

    @Test fun modelAndDeviceTurnsShareOneChatAcrossRecreation() = MockWebServer().use { server ->
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"Mock model reply\"}}]}\n\ndata: [DONE]\n\n"))
        ui.runOnIdle {
            model.save(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = server.url("/v1").toString())) {}
        }
        settle { model.canConverse }
        ui.onNodeWithText("Start model conversation").performClick()
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("Hello")
        ui.onNodeWithContentDescription("Send to Custom").performClick()
        settle { model.messages.size == 1 && !model.textPending }
        ui.onNodeWithText("Mock model reply").assertIsDisplayed()
        ui.onNodeWithContentDescription("Connect by USB").performClick()
        settle { model.online }
        ui.onNodeWithContentDescription("Chat").performClick()
        ui.onNodeWithContentDescription("Choose a tool").performClick()
        ui.onNodeWithText(Task.BATTERY.title).performScrollTo().performClick()
        settle { model.messages.size == 2 && model.pending == null }
        ui.activityRule.scenario.recreate()
        settle { model.online }
        ui.onNodeWithContentDescription("Send to Custom").assertExists()
        ui.onNodeWithText("Tools used: ${Task.BATTERY.title}").assertExists()
        ui.onNodeWithText("Mock model reply").assertExists()
        assertEquals(1, server.requestCount)
    }

    @Test @Config(sdk = [26, 35], qualifiers = "w320dp-h600dp-night-mdpi")
    fun deniedAccessCanRetryWithoutBluetoothAndOpenDeviceDetails() {
        model.openCable = { throw SecurityException() }
        ui.onNodeWithContentDescription("Connect by USB").assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).performClick()
        settle { model.isUsb && model.status is ConnectionState.Error }
        ui.onNodeWithText("USB connection failed").assertIsDisplayed()
        ui.onNodeWithText("USB access denied", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Open settings").assertDoesNotExist()
        assertNoScan()
        if (Build.VERSION.SDK_INT == 35) capture("retry")
        model.openCable = { link }
        ui.onNodeWithText("Try USB again").assertIsDisplayed().performClick()
        settle { model.online }
        ui.onNodeWithText("USB · Flipper Zero").assertIsDisplayed()
        ui.onNodeWithContentDescription("Device details").performClick()
        ui.onNodeWithText("Connected over USB").assertIsDisplayed()
        ui.onNodeWithText("Momentum mntm-010").assertIsDisplayed()
        ui.onNodeWithText("RPC 0.25").assertIsDisplayed()
        ui.onNodeWithText("Disconnect").performScrollTo().performClick()
        settle { !model.isUsb }
        assertTrue(link.closed)
        ui.onNodeWithText("Scan for devices").assertExists()
        assertNoScan()
    }

    @Test fun connectFromAnEditedBlueprintThenSendAndUnplug() {
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("NFC note").performScrollTo().performClick()
        ui.onNodeWithText("Text or HTTPS link").performScrollTo().performTextReplacement("Meet at the café")
        val draft = requireNotNull(model.forge.draft)
        val expected = draft.compile()
        ui.onNodeWithText("Connect by Bluetooth").assertIsEnabled()
        val connect = ui.onNodeWithText("Connect by USB").performScrollTo().assertIsDisplayed()
        capture("forge")
        connect.performClick()
        settle { model.online && model.isUsb }
        ui.onNodeWithContentDescription("Forge").assertIsSelected()
        assertEquals(draft, model.forge.draft)
        assertTrue(link.files.isEmpty())
        ui.onNodeWithText("Send by USB").performScrollTo().assertIsEnabled().performClick()
        val inDialog = hasAnyAncestor(isDialog())
        ui.onNode(hasText("${expected.path} · ${expected.size} B") and inDialog).assertIsDisplayed()
        ui.onNode(hasText(expected.text) and inDialog).assertExists()
        ui.onNodeWithText("Cancel").performClick()
        assertNull(model.forge.review)
        assertTrue(link.files.isEmpty())
        ui.onNodeWithText("Send by USB").performScrollTo().performClick()
        ui.onNodeWithText("Confirm").assertIsDisplayed().performClick()
        settle()
        assertArrayEquals(expected.text.encodeToByteArray(), link.files[expected.path])
        ui.onNodeWithText("Verified on your Flipper.", substring = true).performScrollTo().assertIsDisplayed()
        capture("sent")
        ui.runOnIdle { link.detach() }
        settle { !model.live }
        ui.onNodeWithText("Send by USB").assertDoesNotExist()
        ui.onNodeWithText("Verified on your Flipper.", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Connect by USB").performScrollTo().assertIsEnabled()
        assertEquals(draft, model.forge.draft)
        assertNoScan()
    }

    @Test fun badUsbScriptIsReviewedAsStorageOnlyAndSavedOverUsb() {
        val script = "REM test\nGUI r\nSTRING notepad\nENTER"
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("BadUSB script").performScrollTo().performClick()
        field("File name").performTextReplacement("Test")
        field("Script").performTextReplacement(script)
        ui.onNodeWithText("Connect by USB").performScrollTo().assertIsEnabled().performClick()
        settle { model.online && model.isUsb }
        assertEquals(script, model.forge.badUsbDraft?.script)
        assertTrue(link.files.isEmpty())
        val before = link.writes.size
        ui.onNodeWithText("Save script by USB").performScrollTo().assertIsEnabled().performClick()
        val expected = ForgeFile.createBadUsb("Test", script)
        val inDialog = hasAnyAncestor(isDialog())
        ui.onNodeWithText("Save BadUSB script to Flipper?").assertIsDisplayed()
        ui.onNode(hasText("This only writes the script to storage. Dorsal will not run it.") and inDialog).assertExists()
        ui.onNode(hasText("${expected.path} · ${expected.size} B") and inDialog).assertIsDisplayed()
        ui.onNode(hasText(script) and inDialog).assertExists()
        assertEquals(before, link.writes.size)
        ui.onNodeWithText("Cancel").performClick()
        assertNull(model.forge.review)
        assertTrue(link.files.isEmpty())
        ui.onNodeWithText("Save script by USB").performScrollTo().performClick()
        ui.onNodeWithText("Save script").assertIsDisplayed().performClick()
        settle()
        assertTrue(model.forge.error, model.forge.error.isEmpty())
        assertArrayEquals(script.encodeToByteArray(), link.files[expected.path])
        assertNull(link.launched)
        assertEquals(0, link.screensStarted)
        assertTrue(model.forge.message.contains("Saved and verified"))
        assertTrue(model.forge.message.contains("did not run"))
        ui.onNodeWithText("Saved and verified", substring = true).performScrollTo().assertIsDisplayed()
        assertNoScan()
    }

    @Test fun conversationalActionWaitsForApprovalAndCancelRunsNothing() {
        ui.runOnIdle { model.connectUsb() }
        settle { model.online && model.isUsb }
        val before = link.commands.size
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("I think my Flipper clock is wrong")
        ui.onNodeWithContentDescription("Send").performClick()
        settle { model.actionProposal != null }
        ui.onNodeWithText("Run Sync clock?").assertIsDisplayed()
        ui.onNodeWithText("Copy this phone", substring = true).assertExists()
        assertEquals(before, link.commands.size)
        ui.onNodeWithText("Cancel").performClick()
        settle { model.actionProposal == null }
        assertTrue(model.messages.last().reply.contains("Cancelled. Nothing ran."))
        assertEquals(before, link.commands.size)
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("I think my Flipper clock is wrong")
        ui.onNodeWithContentDescription("Send").performClick()
        settle { model.actionProposal != null }
        ui.onNodeWithText("Approve").assertIsDisplayed().performClick()
        settle { model.actionProposal == null && model.pending == null && model.messages.size == 2 }
        assertTrue(model.messages.last().reply.contains("Clock synced and verified"))
        assertEquals(1, link.commands.drop(before).count { it == 37 })
        assertNoScan()
    }

    @Test @Config(qualifiers = "w320dp-h600dp-xhdpi")
    fun cancellingUsbFromForgePreservesDraftAndReturnsToTheSamePage() {
        RuntimeEnvironment.setFontScale(1.6f)
        ui.activityRule.scenario.recreate()
        settle()
        model.openCable = { awaitCancellation() }
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithContentDescription("Forge request").performTextInput("Make a Sony remote")
        ui.onNodeWithContentDescription("Connect by USB").performScrollTo().assertIsDisplayed().performClick()
        ui.onNodeWithText("Connecting by USB").assertIsDisplayed()
        ui.onNodeWithText("Cancel connection").performScrollTo().performClick()
        settle { !model.isUsb }
        ui.onNodeWithContentDescription("Forge request").assertTextContains("Make a Sony remote")
        ui.onNodeWithText("TV remote").performScrollTo().performClick()
        val connect = ui.onNodeWithText("Connect by USB").performScrollTo().assertIsDisplayed()
        capture("forge-compact")
        connect.performClick()
        ui.onNodeWithText("Connecting by USB").assertIsDisplayed()
        ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
        settle { !model.isUsb }
        ui.onNodeWithText("Living room").assertExists()
        assertTrue(model.forge.dirty)
        assertEquals(ConnectionState.Disconnected, model.status)
        assertNoScan()
    }

    @Test fun healthCheckOffersBothLinksAndResumesOverUsb() {
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Connect by USB").assertIsDisplayed().assertIsEnabled()
        ui.onNodeWithText("Health check").performClick()
        ui.onNodeWithText("Connect by Bluetooth").assertIsDisplayed()
        assertNoScan()
        ui.onNodeWithText("Connect by USB").assertIsDisplayed().performClick()
        settle { model.health != null }
        ui.onNodeWithText("Battery 72%", substring = true).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("USB connected", substring = true).performScrollTo().assertIsDisplayed()
        assertEquals(1, model.messages.size)
        ui.onNodeWithContentDescription("Go back").performClick()
        ui.onNodeWithText("Connected over USB", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Clear pairing").assertDoesNotExist()
        ui.onNodeWithText("Disconnect").performClick()
        ui.onNodeWithText("Connect by USB").assertIsDisplayed()
        assertNoScan()
    }

    @Test fun appSelectionSurvivesConnectingAndWaitsForOpen() {
        val path = CatalogApp.CLOCK.path(0)
        link.files[path] = byteArrayOf(1)
        ui.onNodeWithContentDescription("Apps").performClick()
        ui.onNodeWithContentDescription("Search apps").performTextInput("Cloc")
        ui.onNodeWithText("Clock").assertIsDisplayed().performClick()
        ui.onNodeWithText("Connect a Flipper to open installed apps.").assertIsDisplayed()
        ui.onNodeWithText("Connect").performClick()
        ui.onNodeWithText("Connect by USB").assertIsDisplayed().performClick()
        settle { model.online }
        assertNull(link.launched)
        ui.onNodeWithText("Open on Flipper").assertIsEnabled().performClick()
        settle { model.actionProposal != null }
        assertNull(link.launched)
        ui.onNodeWithText("Approve").assertIsDisplayed().performClick()
        settle { model.messages.isNotEmpty() }
        assertEquals(path, link.launched)
        ui.onNodeWithText("Opened Clock on your Flipper.").assertIsDisplayed()
        assertNoScan()
    }

    @Test fun anEmptyQrDraftCanReopenActiveControlsButCannotBeSent() {
        ui.onNodeWithContentDescription("Connect by USB").performClick()
        settle { model.online }
        ui.onNodeWithText("Use Flipper controls").performScrollTo().performClick()
        settle { model.screen != null }
        ui.onNodeWithText("View chat").performScrollTo().performClick()
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("QR code").performScrollTo().performClick()
        ui.onNodeWithText("Save blueprint").performScrollTo().assertIsNotEnabled()
        ui.onNodeWithText("View Flipper controls").performScrollTo().assertIsEnabled().performClick()
        ui.onNodeWithText("On your Flipper").assertIsDisplayed()
        assertEquals(1, link.screensStarted)
        ui.onNodeWithText("Stop controls").performScrollTo().performClick()
        settle { model.screen == null && !model.displayBusy }
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithText("Send by USB").performScrollTo().assertIsNotEnabled()
        assertTrue(link.files.isEmpty())
        assertNoScan()
    }
}
