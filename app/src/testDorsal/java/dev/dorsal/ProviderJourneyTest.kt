package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.ModelDiscovery
import dev.dorsal.agent.Provider
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProviderJourneyTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val requests = LinkedBlockingQueue<Request>()

    @Before fun isolateExampleEndpoints() {
        val offline = OkHttpClient.Builder().addInterceptor {
            requests.add(it.request())
            throw java.io.IOException("Offline fixture")
        }.build()
        ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java].discovery = ModelDiscovery(offline) }
    }

    private fun settleDiscovery() {
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idleFor(1_000, TimeUnit.MILLISECONDS)
        ui.waitForIdle()
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val image = ui.runOnIdle {
            val window = ui.activity.window.decorView
            Bitmap.createBitmap(window.width, window.height, Bitmap.Config.ARGB_8888).also {
                window.draw(Canvas(it))
            }
        }
        val file = File(System.getProperty("renders"), "$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private fun tab(name: String) {
        ui.onNodeWithContentDescription(name).performClick().assertIsSelected()
    }

    private fun demo() {
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Try Flipper controls").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun field(label: String) = ui.onNodeWithText(label).performScrollTo()

    private fun value(label: String) =
        field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    // The AndroidViewModel factory may retain its application across test cases.
    // Restore the actual provider through the UI after a persisted settings change.
    private fun restoreOnDevice() {
        field("On device").performClick()
        ui.onNodeWithText("Save settings").performScrollTo().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Try a demo").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun providerEditsStayWithTheirProvider() {
        tab("Settings")
        capture("settings-top")
        field("ChatGPT").performClick().assertIsSelected()
        ui.onNodeWithText("OpenAI API charges are separate from ChatGPT subscriptions.").assertExists()
        val save = ui.onNodeWithText("Save settings")
        save.assertIsNotEnabled()
        field("OpenAI API key").performTextInput("fixture-openai")
        save.assertIsEnabled()
        field("Model · optional").performTextReplacement("invalid model")
        save.assertIsNotEnabled()
        field("Model · optional").performTextReplacement("gpt-4.1-mini")
        save.assertIsEnabled()

        field("OpenRouter").performClick().assertIsSelected()
        assertEquals("", value("OpenRouter API key"))
        assertEquals("", value("Model · optional"))
        save.assertIsNotEnabled()
        field("OpenRouter API key").performTextInput("fixture-router")
        field("Model · optional").performTextReplacement("openai/gpt-4.1-mini")
        save.assertIsEnabled()
        field("Custom").performClick().assertIsSelected()
        assertEquals("", value("API key · optional"))
        save.assertIsNotEnabled()

        field("API endpoint").performTextReplacement("https://fixture-custom.example/v1")
        field("Model ID").performTextReplacement("local-model")
        field("API key · optional").performTextInput("fixture-custom")
        field("API key · optional").performImeAction()
        ui.onNodeWithText("Remove the API key from the address.").assertExists()
        save.assertIsNotEnabled()
        field("API endpoint").performTextReplacement("https://second.example/v1")
        field("Model ID").performTextReplacement("local/fixture-custom")
        field("API key · optional").performTextInput("fixture-custom")
        field("API key · optional").performImeAction()
        ui.onNodeWithText("Remove the API key from the model ID.").assertExists()
        save.assertIsNotEnabled()
    }

    @Test fun changingProviderMovesSaveAlongWithTheFields() {
        tab("Settings")
        val custom = field("Custom")
        fun saveTop() = ui.onNodeWithText("Save settings").getUnclippedBoundsInRoot().top.value
        val start = saveTop()
        ui.mainClock.autoAdvance = false
        try {
            custom.performClick()
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(96)
            val expanding = saveTop()
            ui.mainClock.advanceTimeBy(250)
            val full = saveTop()
            assertTrue("Save should travel down the page ($start $expanding $full)",
                expanding > start && expanding < full)
            ui.onNodeWithText("On device").performClick()
            ui.mainClock.advanceTimeByFrame()
            ui.waitForIdle()
            ui.mainClock.advanceTimeBy(96)
            val shrinking = saveTop()
            ui.mainClock.advanceTimeBy(250)
            val end = saveTop()
            assertTrue("Save should return gradually ($full $shrinking $end)",
                shrinking < full && shrinking > end)
            assertEquals(start, end, 1f)
            ui.onNodeWithText("API endpoint").assertDoesNotExist()
        } finally { ui.mainClock.autoAdvance = true }
    }

    @Test fun rotatingAndVisitingOtherTabsKeepTheDraftBoundToItsEndpoint() {
        tab("Settings")
        field("Custom").performClick()
        field("API endpoint").performTextReplacement("https://studio.example/v1")
        field("Model ID").performTextReplacement("test/model")
        field("API key · optional").performTextInput("fixture-token")
        ui.activityRule.scenario.recreate()
        field("Custom").assertIsSelected()
        tab("Apps")
        tab("Settings")
        assertEquals("https://studio.example/v1", value("API endpoint"))
        assertEquals("test/model", value("Model ID"))
        assertTrue(value("API key · optional").isNotEmpty())
        field("API endpoint").performTextReplacement("https://second.example/v1")
        assertEquals("", value("API key · optional"))
    }

    @Test fun savedProfileKeepsTheKeyForATrailingSlashButNotAnotherGateway() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
        // Use the real preferences format and a test JCA key in place of Android Keystore.
        val fixture = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = Preferences(ui.activity) { fixture }
        val endpoint = "http://127.0.0.1:8395/v1/chat/completions"
        val saved = AgentSettings(Provider.CUSTOM, "manual", "fixture-token", endpoint)
        try {
            ui.runOnIdle {
                ReflectionHelpers.setField(model, "preferences", store)
                model.save(saved) {}
            }
            ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
            assertEquals(saved, store.load())
            tab("Settings")
            settleDiscovery()
            assertTrue(requests.isEmpty())
            field("API endpoint").performClick().performTextReplacement("$endpoint/")
            field("API endpoint").performImeAction()
            settleDiscovery()
            val same = requests.poll(3, TimeUnit.SECONDS)!!
            assertEquals("/v1/models", same.url.encodedPath)
            assertEquals("Bearer fixture-token", same.header("Authorization"))
            assertTrue(value("API key · optional").isNotEmpty())
            field("API endpoint").performClick().performTextReplacement("http://127.0.0.1:8395/other")
            ui.onNodeWithText("Changing the endpoint cleared", substring = true).assertExists()
            field("API endpoint").performImeAction()
            settleDiscovery()
            val changed = requests.poll(3, TimeUnit.SECONDS)!!
            assertEquals("/other/models", changed.url.encodedPath)
            assertEquals(null, changed.header("Authorization"))
            assertEquals("", value("API key · optional"))
            assertEquals("manual", value("Model ID"))
            assertEquals(saved, store.load())
        } finally {
            store.save(AgentSettings())
        }
    }

    @Test fun draftKeyIsRejectedBeforePlainFieldsCanRetainOrSendIt() {
        tab("Settings")
        field("Custom").performClick()
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1")
        field("API key · optional").performClick().performTextReplacement("draft-token")
        field("Model ID").performTextReplacement("local/draft-token")
        assertEquals("", value("Model ID"))
        ui.onNodeWithText("Remove the API key from the model ID.").assertExists()
        field("API endpoint").performClick().performTextReplacement("https://two.test/draft-token/v1")
        ui.onNodeWithText("Remove the API key from the address.").assertExists()
        assertEquals("", value("API endpoint"))
        assertEquals("", value("API key · optional"))
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        settleDiscovery()
        assertTrue(requests.isEmpty())
    }

    @Test fun removingOrOversizingAKeyScrubsEarlierCopiesFromPlainFields() {
        tab("Settings")
        field("Custom").performClick()
        for (replacement in listOf("", "x".repeat(1025))) {
            field("API endpoint").performClick().performTextReplacement("https://one.test/draft-token/v1")
            assertTrue("Unexpected request while editing URL", requests.isEmpty())
            field("Model ID").performTextReplacement("local/draft-token")
            assertTrue("Unexpected request during form entry", requests.isEmpty())
            field("API key · optional").performClick().performTextReplacement("draft-token")
            assertTrue("Unexpected request while editing key", requests.isEmpty())
            field("API key · optional").performTextReplacement(replacement)
            assertEquals("", value("API endpoint"))
            assertEquals("", value("Model ID"))
            assertEquals("", value("API key · optional"))
            ui.onNodeWithText("Save settings").assertIsNotEnabled()
        }
        settleDiscovery()
        assertTrue(requests.isEmpty())
    }

    @Test fun extendingAKeyAfterRefocusScrubsCopiesOfThePreviousKey() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("local/draft-token")
        field("API endpoint").performClick().performTextReplacement("https://one.test/draft-token/v1")
        val key = field("API key · optional")
        key.performClick().performTextReplacement("draft-token")
        key.performImeAction()
        key.assertIsNotFocused()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        key.performClick().performTextReplacement("draft-token-2")
        key.performImeAction()
        assertEquals("", value("API endpoint"))
        assertEquals("", value("Model ID"))
        ui.onNodeWithText("Remove the API key from the address.").assertExists()
        ui.onNodeWithText("Remove the API key from the model ID.").assertExists()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        settleDiscovery()
        assertTrue(requests.isEmpty())
    }

    @Test fun unfinishedKeyPrefixKeepsEndpointAndModelNeutralUntilDone() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/Example 2B")
        // The normalized address ends in /chat/completions even when only the base was entered.
        field("API endpoint").performClick().performTextReplacement("http://127.0.0.1:8395/v1")
        val key = field("API key · optional")
        key.performClick().performTextInput("s")
        settleDiscovery()

        val error = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        key.assertIsFocused()
        ui.onNodeWithText("API endpoint").assert(!error)
        ui.onNodeWithText("Model ID").assert(!error)
        ui.onNodeWithText("Remove the API key from", substring = true).assertDoesNotExist()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        assertTrue(requests.isEmpty())

        key.performImeAction()
        settleDiscovery()
        key.assertIsNotFocused()
        ui.onNodeWithText("API endpoint").assert(error)
        ui.onNodeWithText("Model ID").assert(error)
        ui.onNodeWithText("Remove the API key from the address.").assertExists()
        ui.onNodeWithText("Remove the API key from the model ID.").assertExists()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        assertTrue(requests.isEmpty())
    }

    @Test fun modelOnlyKeyCollisionSurfacesOnFocusLossAndBlocksDiscovery() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/example")
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1")
        val key = field("API key · optional")
        key.performClick().performTextInput("studio")
        settleDiscovery()
        val error = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)
        key.assertIsFocused()
        ui.onNodeWithText("Model ID").assert(!error)
        ui.onNodeWithText("Remove the API key from the model ID.").assertDoesNotExist()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        assertTrue(requests.isEmpty())

        field("Model ID").performClick().assertIsFocused()
        settleDiscovery()
        key.assertIsNotFocused()
        ui.onNodeWithText("Model ID").assert(error)
        ui.onNodeWithText("API endpoint").assert(!error)
        ui.onNodeWithText("Remove the API key from the model ID.").assertExists()
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        ui.onAllNodes((hasText("Refresh models") or hasContentDescription("Refresh models")) and isEnabled())
            .assertCountEquals(0)
        assertTrue(requests.isEmpty())
    }

    @Test @Config(sdk = [26, 35], qualifiers = "w360dp-h720dp-mdpi")
    fun touchDoneLeavesAllProviderFieldsUnfocusedAndDiscoversOnce() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/Example 2B")
        field("API endpoint").performClick().performTextReplacement("http://127.0.0.1:8395/v1/chat/completions")
        val key = field("API key · optional")
        key.performTouchInput { click() }.assertIsFocused()
        key.performTextInput("s")
        key.performTextInput("k-fixture")
        settleDiscovery()
        key.assertIsFocused()
        assertTrue(requests.isEmpty())

        fun noTextFocus() {
            key.assertIsNotFocused()
            ui.onNodeWithText("API endpoint").assertIsNotFocused()
            ui.onNodeWithText("Model ID").assertIsNotFocused()
        }
        key.performImeAction()
        noTextFocus()
        settleDiscovery()
        val request = requireNotNull(requests.poll(3, TimeUnit.SECONDS))
        assertEquals("/v1/models", request.url.encodedPath)
        assertEquals("Bearer sk-fixture", request.header("Authorization"))
        settleDiscovery()
        noTextFocus()
        ui.onNodeWithText("Save settings").assertIsEnabled()
        assertTrue(requests.isEmpty())
    }

    @Test fun uninterruptedKeyTypingKeepsFieldsThatMatchACommonPrefixAndLooksUpOnce() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/example")
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1/")
        val key = field("API key · optional")
        key.performClick().performTextInput("s")
        settleDiscovery()
        key.assertIsFocused().performTextInput("k-fixture")
        settleDiscovery()
        assertTrue(requests.isEmpty())
        key.performImeAction()
        settleDiscovery()
        val request = requests.poll(3, TimeUnit.SECONDS)!!
        assertEquals("/v1/models", request.url.encodedPath)
        assertEquals("Bearer sk-fixture", request.header("Authorization"))
        assertEquals("https://one.test/v1/", value("API endpoint"))
        assertEquals("studio/example", value("Model ID"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
        settleDiscovery()
        assertTrue(requests.isEmpty())
    }

    @Test fun correctingTheFirstKeyCharacterLeavesTheEndpointAndModelIntact() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/example")
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1")
        val key = field("API key · optional")
        key.performClick().performTextInput("s")
        key.performTextReplacement("t")
        key.performTextClearance()
        settleDiscovery()
        key.assertIsFocused()
        assertTrue(requests.isEmpty())
        assertEquals("https://one.test/v1", value("API endpoint"))
        assertEquals("studio/example", value("Model ID"))
        key.performTextInput("fixture-corrected")
        key.performImeAction()
        settleDiscovery()
        assertEquals("Bearer fixture-corrected", requests.poll(3, TimeUnit.SECONDS)?.header("Authorization"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
        assertTrue(requests.isEmpty())
    }

    @Test fun backingUpAndCorrectingAnUnfinishedKeyKeepsTheServerAndModel() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/example")
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1")
        val key = field("API key · optional")
        key.performClick().performTextInput("st")
        // Backspace, retype and replace the most recent character while focused.
        for (partial in listOf("s", "st", "sk", "s", "", "ht", "htt", "ht", "hk")) {
            key.performTextReplacement(partial)
            assertEquals("studio/example", value("Model ID"))
            assertEquals("https://one.test/v1", value("API endpoint"))
        }
        settleDiscovery()
        key.assertIsFocused()
        assertTrue(requests.isEmpty())
        key.performTextReplacement("fixture-corrected")
        key.performImeAction()
        settleDiscovery()
        assertEquals("Bearer fixture-corrected", requests.poll(3, TimeUnit.SECONDS)?.header("Authorization"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
        assertTrue(requests.isEmpty())
    }


    @Test fun removingEvenASingleCharacterKeyAfterRefocusScrubsPlainCopies() {
        tab("Settings")
        field("Custom").performClick()
        field("Model ID").performTextReplacement("studio/example")
        field("API endpoint").performClick().performTextReplacement("https://one.test/v1")
        val key = field("API key · optional")
        key.performClick().performTextInput("s")
        key.performImeAction()
        key.assertIsNotFocused()
        key.performClick().performTextClearance()
        assertEquals("", value("API endpoint"))
        assertEquals("", value("Model ID"))
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        settleDiscovery()
        assertTrue(requests.isEmpty())
    }

    @Test fun oversizedPastesClearOldValuesAndBlockSaveUntilCorrected() {
        tab("Settings")
        field("Custom").performClick()
        val save = ui.onNodeWithText("Save settings")
        field("Model ID").performTextReplacement("local/model")
        field("API endpoint").performTextReplacement("https://one.example/v1")
        field("API key · optional").performTextReplacement("fixture-token")
        save.assertIsEnabled()

        field("API endpoint").performTextReplacement("https://two.example/".padEnd(2049, 'a'))
        ui.onNodeWithText("Use an API endpoint of 2,048 characters or fewer.").assertExists()
        assertEquals("", value("API endpoint"))
        assertEquals("", value("API key · optional"))
        save.assertIsNotEnabled()

        field("API endpoint").performTextReplacement("https://two.example/v1")
        field("API key · optional").performTextReplacement("fixture-second")
        save.assertIsEnabled()
        field("API key · optional").performTextReplacement("x".repeat(1025))
        assertEquals("", value("API key · optional"))
        save.assertIsNotEnabled()
        tab("Apps")
        tab("Settings")
        ui.onNodeWithText("Use an API key of 1,024 characters or fewer.").assertExists()
        save.assertIsNotEnabled()
        field("Continue without a key").performClick()
        save.assertIsEnabled()
        field("API key · optional").performTextReplacement("x".repeat(1025))
        field("API key · optional").performTextReplacement("fixture-corrected")
        save.assertIsEnabled()
    }

    @Test fun saveRejectsFieldAndProviderEventsBeforeTheNextFrame() {
        // Hold the test key until both queued events have been delivered. An unblocked
        // keyless preferences commit sometimes finishes before save() even returns.
        val release = CountDownLatch(1)
        val fixture = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val store = Preferences(ui.activity) {
            check(release.await(5, TimeUnit.SECONDS))
            fixture
        }
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
        ui.runOnIdle { ReflectionHelpers.setField(model, "preferences", store) }
        tab("Settings")
        field("Custom").performClick()
        field("API endpoint").performTextReplacement("https://one.example/v1")
        field("Model ID").performTextReplacement("local/model")
        field("API key · optional").performTextReplacement("save-fixture")
        val switch = field("OpenRouter").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val setModel = field("Model ID").fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val save = field("Save settings").assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // Deliver already-queued events on the same UI turn as Save, before recomposition disables the fields.
        try {
            ui.runOnIdle {
                val before = model.settingsDraft
                save()
                assertTrue(model.saving)
                setModel(AnnotatedString("different"))
                assertEquals(before, model.settingsDraft)
                switch()
                assertEquals(before, model.settingsDraft)
            }
        } finally {
            release.countDown()
        }
        try {
            ui.waitUntil(5_000) { ui.onAllNodesWithText("Try a demo").fetchSemanticsNodes().isNotEmpty() }
            assertEquals("local/model", store.load().model)
            tab("Settings")
            assertEquals("local/model", value("Model ID"))
            restoreOnDevice()
        } finally {
            store.save(AgentSettings())
        }
    }

    @Test fun discardAndProviderSwitchIgnoreCallbacksFromThePriorForm() {
        val model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        tab("Settings")
        field("Custom").performClick()
        val fieldEdit = field("Model ID").fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val change = field("OpenRouter").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle {
            change()
            fieldEdit(AnnotatedString("stale"))
            assertEquals(AgentSettings(Provider.OPENROUTER), model.settingsDraft)
        }
        val staleEdit = field("Model · optional").fetchSemanticsNode().config[SemanticsActions.SetText].action!!
        val staleTap = field("ChatGPT").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val discard = field("Discard").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        ui.runOnIdle {
            discard()
            staleEdit(AnnotatedString("late-name"))
            staleTap()
            assertEquals(null, model.settingsDraft)
        }
        field("On device").assertIsSelected()
    }

    @Test fun keylessCustomSetupExplainsInvalidIdsAndReopensWithASavedUnicodePath() {
        tab("Settings")
        field("Custom").performClick()
        field("API endpoint").performTextReplacement("https://gateway.test/조직/v1")
        val save = ui.onNodeWithText("Save settings")
        save.assertIsNotEnabled()
        ui.onNodeWithText("Enter the model ID from your server.").assertExists()
        field("Model ID").performTextReplacement("a".repeat(161))
        save.assertIsNotEnabled()
        ui.onNodeWithText("Use a model ID of 160 characters or fewer.").assertExists()
        val modelId = "/models/Llama 3+tools.gguf"
        field("Model ID").performTextReplacement(modelId)
        save.performScrollTo().assertIsEnabled().performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Try a demo").fetchSemanticsNodes().isNotEmpty() }
        tab("Settings")
        field("Custom").assertIsSelected()
        assertEquals("https://gateway.test/%EC%A1%B0%EC%A7%81/v1/chat/completions", value("API endpoint"))
        assertEquals(modelId, value("Model ID"))
        assertEquals("", value("API key · optional"))
        save.performScrollTo().assertIsEnabled()
        restoreOnDevice()
    }

    @Test fun customEndpointRequiresHttpsAndModelAndDropsOldCredentialsOnEdit() {
        tab("Settings")
        field("Custom").performClick()
        val save = ui.onNodeWithText("Save settings")
        field("API endpoint").performTextReplacement("https://one.example/v1")
        save.assertIsNotEnabled()
        field("Model ID").performTextReplacement("example/model")
        save.assertIsEnabled()
        for (address in listOf("http://one.example/v1", "https://one.example/v1?key=test")) {
            field("API endpoint").performTextReplacement(address)
            ui.onNodeWithText("Use HTTPS or a supported private HTTP address.", substring = true).assertExists()
            save.assertIsNotEnabled()
        }
        field("API endpoint").performTextReplacement("https://one.example/v1")
        field("API key · optional").performTextInput("fixture-custom")
        assertTrue(value("API key · optional").isNotEmpty())
        field("API endpoint").performTextReplacement("https://two.example/v1")
        assertEquals("", value("API key · optional"))
        val fullUrl = "https://two.example/v1/chat/completions"
        ui.onNodeWithText("Requests go to $fullUrl").assertExists()
        save.performScrollTo().assertIsEnabled()
        capture("provider")

        // Save the keyless endpoint offline. No network or Android Keystore is required.
        save.performClick()
        ui.waitUntil(5_000) { ui.onAllNodesWithText("Try a demo").fetchSemanticsNodes().isNotEmpty() }
        tab("Settings")
        field("Custom").assertIsSelected()
        assertEquals(fullUrl, value("API endpoint"))
        assertEquals("example/model", value("Model ID"))
        assertEquals("", value("API key · optional"))
        restoreOnDevice()
    }

    @Test fun searchAppsAndTryBothLaunchPathsInDemo() {
        demo()
        tab("Apps")
        ui.onNodeWithText("Snake").assertIsDisplayed()
        capture("apps")
        val search = ui.onNodeWithContentDescription("Search apps")
        search.performTextInput("no such app")
        ui.onNodeWithText("No matching apps", substring = true).assertIsDisplayed()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Snake").assertIsDisplayed()
        search.performTextInput("diCe")
        ui.onNodeWithText("Snake").assertDoesNotExist()
        ui.onNodeWithText("Dice").performClick()
        ui.onNodeWithText("Demo mode previews", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Try in demo").performClick()
        ui.onNodeWithContentDescription("Chat").assertIsSelected()
        ui.onNodeWithText("Open Dice").assertIsDisplayed()
        ui.onNodeWithText("Demo only. Dorsal would open Dice on your Flipper.").assertIsDisplayed()

        ui.onNodeWithContentDescription("Question for Dorsal").performTextInput("Launch Clock")
        ui.onNodeWithContentDescription("Send").performClick()
        ui.onNodeWithText("Demo only. Dorsal would open Clock on your Flipper.").assertIsDisplayed()
        ui.onNodeWithText("Run again").assertDoesNotExist()
    }

    @Test fun healthRequestedWhileBusyRunsOnceAndLeavingCancelsTheQueuedCheck() {
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        ui.onNodeWithText("Try a demo").performClick()
        tab("Settings")
        field("Health check").performClick()
        ui.onNodeWithText("This report is also in your chat.").assertIsDisplayed()
        val old = requireNotNull(model.health)
        ui.onNodeWithContentDescription("Go back").performClick()

        fun requestWhileBusy(leave: Boolean) = runBlocking {
            // A simulated transfer holds the real submission gate until cancellation.
            // Fast disks sometimes finish a preference save before the tap arrives.
            val port = RpcSessionTest.Port().apply { beforeAck = { awaitCancellation() } }
            val session = RpcSession(port)
            try {
                session.open(this)
                ui.runOnIdle {
                    model.forge.open(ForgeDraft("TV"))
                    model.forge.send(model.settings, demo = false, rpc = session)
                    model.forge.confirmSend(requireNotNull(model.forge.review), model.settings, demo = false, rpc = session)
                    assertTrue(model.forge.sending && !model.canSubmit)
                }
                field("Health check").performClick()
                ui.onNodeWithText("Waiting for the current task.").assertIsDisplayed()
                if (leave) ui.runOnIdle { ui.activity.onBackPressedDispatcher.onBackPressed() }
            } finally {
                ui.runOnIdle { model.forge.disconnected() }
                session.dispose()
            }
            ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); model.canSubmit }
            ui.waitForIdle()
        }
        requestWhileBusy(true)
        assertEquals(old, model.health)
        ui.onNodeWithContentDescription("Settings").assertIsSelected()
        requestWhileBusy(false)
        ui.onNodeWithText("This report is also in your chat.").assertIsDisplayed()
        assertTrue(model.health!!.id > old.id)
        assertEquals(2, model.messages.size)
    }

    @Test fun demoHealthCheckShowsFiveReadingsAndReturnsToChat() {
        demo()
        tab("Settings")
        field("Health check").performClick()
        ui.onNodeWithText("Demo · sample data").assertIsDisplayed()
        for (reading in listOf("Battery 82%", "12.4 GiB free", "Firmware 1.3.4", "Flipper time", "34 ms round trip")) {
            ui.onNodeWithText(reading, substring = true).assertExists()
        }
        capture("health")
        field("Check again").assertIsEnabled().performClick()
        field("View chat").performClick()
        ui.onNodeWithContentDescription("Chat").assertIsSelected()
        ui.onAllNodesWithText("Battery 82%", substring = true).onFirst().assertIsDisplayed()
    }
}
