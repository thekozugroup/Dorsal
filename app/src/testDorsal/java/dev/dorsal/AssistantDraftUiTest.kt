package dev.dorsal

import android.graphics.Insets
import android.os.Looper
import android.view.ViewGroup
import android.view.WindowInsets
import androidx.compose.runtime.MutableState
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.ModelDiscovery
import dev.dorsal.agent.Provider
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AssistantDraftUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private lateinit var model: DorsalModel

    @Before fun offlineFixture() {
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
        ui.runOnIdle {
            model.discovery = ModelDiscovery(OkHttpClient.Builder()
                .addInterceptor { throw java.io.IOException("Offline fixture") }.build())
        }
    }

    // Supply an already-loaded profile and a connected screen without using Android
    // Keystore, pairing a radio or sending any prompt to the fixture provider.
    private fun connected(saved: AgentSettings) {
        ui.runOnIdle {
            ReflectionHelpers.getField<MutableState<AgentSettings>>(model, "settings\$delegate").value = saved
            ReflectionHelpers.getField<MutableState<ConnectionState>>(model, "status\$delegate").value =
                ConnectionState.Connected("Fixture")
        }
    }

    private fun tab(label: String) = ui.onNodeWithContentDescription(label).performClick().assertIsSelected()
    private fun field(label: String) = ui.onNodeWithText(label).performScrollTo()

    private fun assertDestination(input: String, notice: String) {
        ui.onNodeWithText(notice).assertIsDisplayed()
        ui.onNodeWithContentDescription(input).assert(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, notice))
    }

    @Test fun switchingToOnDeviceKeepsTheActiveRemoteVisibleUntilSave() {
        connected(AgentSettings(Provider.OPENROUTER, key = "fixture-token"))
        val notice = "Still using OpenRouter · Unsaved settings"
        tab("Settings")
        field("On device").performClick().assertIsSelected()
        field(notice).assertIsDisplayed()
        tab("Chat")
        assertDestination("Question for Dorsal", notice)
        tab("Forge")
        assertDestination("Forge request", notice)
        tab("Settings")
        field("On device").assertIsSelected()
        field("Save settings").performClick()
        ui.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            !model.saving && model.settings.provider == Provider.OFFLINE
        }
        ui.onNodeWithContentDescription("Chat").assertIsSelected()
        ui.onNodeWithText(notice).assertDoesNotExist()
        tab("Forge")
        ui.onNodeWithText("On device").assertIsDisplayed()
    }

    @Test fun editingTheSavedServerAndDiscardingRestoresTheWholeProfile() {
        val saved = AgentSettings(Provider.CUSTOM, "private-model", "fixture-token",
            "https://private.example/v1/chat/completions")
        connected(saved)
        val notice = "Using saved custom server · Unsaved settings"
        tab("Settings")
        field("API endpoint").performTextReplacement("http://localhost:8395/v1")
        field("Model ID").performTextReplacement("replacement-model")
        field(notice).assertIsDisplayed()
        tab("Forge")
        assertDestination("Forge request", notice)
        for (value in listOf("private.example", "localhost", saved.model, saved.key, "replacement-model"))
            ui.onNodeWithText(value, substring = true).assertDoesNotExist()
        tab("Settings")
        field("Discard").performClick()
        ui.onNodeWithText(notice).assertDoesNotExist()
        ui.onNodeWithText("Changing the endpoint cleared", substring = true).assertDoesNotExist()
        field("API endpoint").assertTextContains(saved.endpoint)
        field("Model ID").assertTextContains(saved.model)
        field("Save settings").assertIsEnabled()
        ui.runOnIdle {
            assertNull(model.settingsDraft)
            assertEquals(saved, model.settings)
        }
    }

    @Test fun offlineAndDemoNeverAdvertiseTheUnsavedProviderAsActive() {
        tab("Settings")
        field("DeepSeek").performClick()
        field("Still on device · Unsaved settings").assertIsDisplayed()
        tab("Chat")
        ui.onNodeWithText("Try a demo").performScrollTo().performClick()
        val demo = "Demo runs on device · Unsaved settings"
        assertDestination("Question for Dorsal", demo)
        tab("Forge")
        assertDestination("Forge request", demo)
        tab("Settings")
        field(demo).assertIsDisplayed()
        field("Discard").performClick()
        ui.onNodeWithText(demo).assertDoesNotExist()
        field("On device").assertIsSelected()
    }

    @Test @Config(qualifiers = "w640dp-h320dp-land-night-xhdpi")
    fun shortWindowKeepsTheNoticeAndSendAboveTheKeyboard() {
        val saved = AgentSettings(Provider.CUSTOM, "local", endpoint = "http://127.0.0.1:8395/v1/chat/completions")
        connected(saved)
        ui.runOnIdle { model.settingsDraft = saved.copy() }
        ui.onNodeWithText("Unsaved settings", substring = true).assertDoesNotExist()
        ui.runOnIdle { model.settingsDraft = saved.copy(endpoint = "https://new.example/v1") }
        val input = ui.onNodeWithContentDescription("Question for Dorsal")
        input.performTextInput("What time is it? ".repeat(10))
        ui.runOnUiThread {
            val root = ui.activity.findViewById<ViewGroup>(android.R.id.content)
            val scale = ui.activity.resources.displayMetrics.density
            root.dispatchApplyWindowInsets(WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, (26 * scale).toInt(), 0, 0))
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, (158 * scale).toInt()))
                .setVisible(WindowInsets.Type.ime(), true).build())
        }
        val notice = "Using saved local server · Unsaved settings"
        assertDestination("Question for Dorsal", notice)
        input.assertIsFocused()
        val bounds = ui.onNodeWithContentDescription("Send").assertIsDisplayed().assertIsEnabled()
            .getUnclippedBoundsInRoot()
        assertTrue("Send overlaps the keyboard: $bounds", bounds.bottom <= 162.dp)
        assertTrue(bounds.bottom - bounds.top >= 48.dp)
        assertTrue(ui.onNodeWithText(notice).getUnclippedBoundsInRoot().bottom <= bounds.top)
    }
}
