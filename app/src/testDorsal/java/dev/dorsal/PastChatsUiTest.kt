package dev.dorsal

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.Task
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Exercise the real archive, SQLite store and background read queue without pairing or a model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PastChatsUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    private val latest = "How much space is left?"
    private val middle = "Which firmware is installed?"
    private val oldest = "Test my connection"
    private val announcement = SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion)

    // Robolectric recreates the Activity application between tests. The AndroidViewModel
    // factory can retain an earlier instance, so seed and verify the store the model opens.
    private val model get() = ViewModelProvider(ui.activity)[DorsalModel::class.java]
    private val storageContext get() = model.getApplication<Application>()

    private fun seed() {
        val app = ui.activity.application
        shadowOf(app).denyPermissions(BLUETOOTH_CONNECT, BLUETOOTH_SCAN)
        val radio = requireNotNull(app.getSystemService(BluetoothManager::class.java))
        shadowOf(requireNotNull(radio.adapter)).setState(BluetoothAdapter.STATE_OFF)
        val now = System.currentTimeMillis()
        var timestamp = now - 32 * 3_600_000L
        History(storageContext) { timestamp }.use { db ->
            db.clear()
            val token = db.token("80:E1:26:00:00:11")
            fun add(chat: String, id: Long, question: String, task: Task, physical: Boolean = false) {
                val turn = Exchange(id, question, example(task).text, listOf(task), physical)
                db.append(chat, "Flipper Echo", turn, token)
            }
            add("link", 1, oldest, Task.LINK)
            timestamp = now - 4 * 3_600_000L
            add("firmware", 2, middle, Task.FIRMWARE)
            timestamp = now - 8 * 60_000L
            add("today", 3, latest, Task.STORAGE)
            add("today", 4, "Battery", Task.BATTERY, physical = true)
        }
    }

    private fun awaitText(text: String, substring: Boolean = false) {
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
        ui.waitForIdle()
    }

    private fun capture(name: String) {
        val bitmap = ui.runOnIdle {
            val root = ui.activity.window.decorView
            Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888).also { root.draw(Canvas(it)) }
        }
        val file = File(System.getProperty("renders"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun returningToChatKeepsTheReadingPositionUntilTheNextTurn() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        awaitText("Try Flipper controls")
        repeat(12) { turn ->
            ui.runOnIdle { model.ask("Battery reading $turn", listOf(Task.BATTERY)) }
            awaitText("Battery reading $turn")
        }
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(11)
        ui.onNodeWithText("Battery reading 0").assertIsDisplayed()
        ui.onNodeWithContentDescription("Forge").performClick()
        ui.onNodeWithContentDescription("Forge").assertIsSelected()
        ui.onNodeWithContentDescription("Chat").performClick()
        ui.onNodeWithText("Battery reading 0").assertIsDisplayed()
        ui.onNodeWithText("Battery reading 11").assertIsNotDisplayed()
        ui.runOnIdle { model.ask("Check again", listOf(Task.BATTERY)) }
        awaitText("Check again")
        ui.onNodeWithText("Check again").assertIsDisplayed()
        ui.onNodeWithText("Battery reading 0").assertIsNotDisplayed()
    }

    @Test fun demoThreadsResumeIndependentlyAndExitDiscardsOnlyDemoState() {
        seed()
        val app = storageContext
        val permanent = History(app).use { it.list() }
        assertEquals(listOf(latest, middle, oldest), permanent.map { it.title })
        val first = "Is my battery charging?"
        val second = "Which software version do I have?"
        val draft = "How much storage is available?"
        fun ask(question: String, expected: String) {
            ui.onNodeWithContentDescription("Question for Dorsal").performTextInput(question)
            ui.waitUntil(10_000) {
                ui.onAllNodes(hasContentDescription("Send") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("Send").performClick()
            awaitText(expected, substring = true)
        }

        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        awaitText("Try Flipper controls")
        ask(first, "Battery 82%")
        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput(draft)
        ui.onNodeWithContentDescription("New chat").performClick()
        awaitText("Try Flipper controls")
        ui.onNodeWithText(draft).assertDoesNotExist()
        ask(second, "Firmware 1.3.4")
        ui.onNodeWithText(first).assertDoesNotExist()

        ui.onNodeWithContentDescription("History").performClick()
        awaitText(first)
        ui.onNodeWithText(second).assertIsDisplayed()
        ui.onAllNodesWithText("Temporary demo").assertCountEquals(2)
        val temporary = "Demo chats disappear when you exit the demo."
        val mixed = "This phone keeps up to 100 saved chats. $temporary"
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText(mixed))
        ui.onNodeWithText(mixed).assertIsDisplayed()
        ui.onNodeWithContentDescription("Search chats").performTextInput("charging")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(second).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty()
        }
        awaitText(temporary)
        ui.onNodeWithText(temporary).assertIsDisplayed()
        ui.onNodeWithText(mixed).assertDoesNotExist()
        ui.onNodeWithText(first).performClick()
        awaitText("Continue chat")
        ui.onNodeWithText("Continue chat").performClick()
        ui.onNodeWithContentDescription("Question for Dorsal").assertTextContains(draft)
        ui.onNodeWithText(first).assertIsDisplayed()
        ui.onNodeWithText(second).assertDoesNotExist()
        ui.onNodeWithContentDescription("Send").performClick()
        awaitText("SD card · 12.4", substring = true)
        ui.onAllNodes(announcement).assertCountEquals(1)
        History(app).use { assertEquals(permanent, it.list()) }

        ui.onNodeWithContentDescription("Device details").performClick()
        ui.onNodeWithText("Exit demo").performClick()
        awaitText("Try a demo")
        ui.runOnIdle {
            assertFalse(model.demo)
            assertTrue(model.messages.isEmpty())
            assertTrue(model.draft.isEmpty())
            assertTrue(model.book.query.isEmpty())
            assertNull(model.book.selected)
            assertTrue(model.book.transcript.isEmpty())
            assertTrue(model.book.results.none { it.token == ChatBook.DEMO })
        }
        ui.onNodeWithContentDescription("History").performClick()
        awaitText(oldest)
        ui.onNodeWithText("Saved on this phone · up to 100 chats").assertIsDisplayed()
        ui.onNodeWithText("Temporary demo").assertDoesNotExist()
        ui.onNodeWithText(first).assertDoesNotExist()
        ui.onNodeWithText(second).assertDoesNotExist()
        History(app).use { assertEquals(permanent, it.list()) }
    }

    @Test @Config(qualifiers = "w680dp-h270dp-land-xhdpi")
    fun shortWindowKeepsTheQueryAndDoesNotAnnounceOldMessages() {
        seed()
        ui.onNodeWithContentDescription("History").performClick()
        awaitText(latest)
        ui.onNodeWithContentDescription("Search chats").performTextInput("12.4")
        awaitText("Match · ", substring = true)
        capture("landscape-history")
        ui.onNodeWithText(latest).assertIsDisplayed().performClick()
        awaitText("SD card · 12.4", substring = true)
        ui.onAllNodes(announcement).assertCountEquals(0)
        val reply = ui.onNodeWithText("SD card · 12.4", substring = true).fetchSemanticsNode()
        assertTrue("Saved answer must fit above the connect button", reply.boundsInRoot.height >= reply.size.height - 1)
        capture("landscape-saved")
        ui.onNodeWithContentDescription("Go back").performClick()
        ui.onNodeWithContentDescription("Search chats").assertTextContains("12.4")
        awaitText(latest)
    }

    @Test fun searchOpenReturnAndDeleteChatsWithBluetoothOff() {
        seed()
        ui.onNodeWithContentDescription("History").performClick()
        awaitText("Chats")
        awaitText(oldest)
        for (title in listOf(latest, middle, oldest)) ui.onNodeWithText(title).assertIsDisplayed()
        capture("chats")

        // Only the first answer of the two-turn conversation contains this text.
        ui.onNodeWithContentDescription("Search chats").performTextInput("12.4")
        ui.waitUntil(10_000) {
            ui.onAllNodesWithText(middle).fetchSemanticsNodes().isEmpty() &&
                ui.onAllNodesWithText(latest).fetchSemanticsNodes().isNotEmpty()
        }
        ui.onNodeWithText(latest).performClick()
        awaitText("Battery 82%", substring = true)
        ui.onNodeWithText("SD card · 12.4", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Battery 82%", substring = true).assertIsDisplayed()
        ui.onAllNodes(announcement).assertCountEquals(0)
        capture("saved-chat")
        ui.onNodeWithContentDescription("Go back").performClick()
        awaitText("Chats")
        ui.onNodeWithContentDescription("Search chats").performTextClearance()
        awaitText(oldest)

        for ((index, title) in listOf(latest, middle, oldest).withIndex()) {
            awaitText(title)
            ui.onNodeWithText(title).performClick()
            awaitText("Saved chat")
            ui.waitUntil(10_000) {
                ui.onAllNodesWithContentDescription("Delete chat").fetchSemanticsNodes().isNotEmpty()
            }
            ui.onNodeWithContentDescription("Delete chat").performClick()
            awaitText("Delete")
            History(storageContext).use { assertEquals(3 - index, it.list().size) }
            ui.onNodeWithText("Delete").performClick()
            awaitText("Chats")
            ui.waitUntil(10_000) { ui.onAllNodesWithText(title).fetchSemanticsNodes().isEmpty() }
        }
        awaitText("No saved chats")
        History(storageContext).use { assertTrue(it.list().isEmpty()) }
        assertNull(shadowOf(ui.activity).lastRequestedPermission)
    }
}
