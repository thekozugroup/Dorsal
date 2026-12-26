package dev.dorsal

import android.os.Looper
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import dev.dorsal.agent.ModelDiscovery
import okhttp3.Call
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class ModelPickerTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()
    private val server = MockWebServer()
    private lateinit var model: DorsalModel
    private val canceled = AtomicBoolean()
    private val origin get() = "http://127.0.0.1:${server.port}"

    @Before fun setup() {
        server.start(InetAddress.getByName("127.0.0.1"), 0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url
                check(url.host == "127.0.0.1" && url.port == server.port)
                chain.proceed(chain.request())
            }
            .eventListener(object : EventListener() {
                override fun canceled(call: Call) { canceled.set(true) }
            }).build()
        model = ui.runOnIdle { ViewModelProvider(ui.activity)[DorsalModel::class.java] }
        ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); !model.saving }
        ui.runOnIdle { model.discovery = ModelDiscovery(client) }
        ui.onNodeWithContentDescription("Settings").performClick()
        field("Custom").performClick()
    }

    @After fun shutdown() = server.shutdown()

    private fun field(label: String) = ui.onNodeWithText(label).performScrollTo()

    private fun value(label: String) =
        field(label).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    private fun models(vararg ids: String) {
        val rows = ids.joinToString { """{"id":"$it"}""" }
        server.enqueue(MockResponse().setBody("""{"data":[$rows]}"""))
    }

    private fun settle() {
        ui.waitForIdle()
        ui.mainClock.advanceTimeBy(1_000)
        shadowOf(Looper.getMainLooper()).idleFor(1_000, TimeUnit.MILLISECONDS)
        ui.waitForIdle()
    }

    private fun await(label: String) {
        settle()
        ui.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ui.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test @Config(sdk = [26, 35])
    fun doneLeavesAllFieldsAndLooksUpOnceEvenWhenSaveIsDisabled() {
        models("studio/example")
        field("API endpoint").performClick().performTextReplacement("$origin/v1")
        val key = field("API key · optional")
        key.performClick().performTextReplacement("fixture-key")
        settle()
        assertEquals(0, server.requestCount)
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        key.performImeAction()
        await("Browse 1 model")
        for (label in listOf("API endpoint", "Model ID", "API key · optional")) {
            ui.onNodeWithText(label).assertIsNotFocused()
        }
        ui.onNodeWithText("The provider receives", substring = true).assertIsFocused()
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/models", request.path)
        assertEquals("Bearer fixture-key", request.getHeader("Authorization"))
        field("API key · optional").performClick().performTextReplacement("fixture-changed")
        settle()
        ui.onNodeWithText("Browse 1 model").assertDoesNotExist()
        assertEquals(1, server.requestCount)
    }

    @Test fun automaticListSupportsLocalSearchSelectionAndManualOverride() {
        models("first", "studio/Llama 3", "last")
        field("API endpoint").performClick().performTextReplacement("$origin/v1/responses")
        field("Model ID").performClick()
        await("Browse 3 models")
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/v1/models", request.path)
        assertNull(request.getHeader("Authorization"))
        ui.onNodeWithText("Save settings").assertIsNotEnabled()
        field("Browse 3 models").performClick()
        field("Search models").performTextReplacement("llama")
        ui.onNodeWithText("first").assertDoesNotExist()
        // The result list scrolls independently inside the Settings form.
        field("Save settings")
        ui.onNodeWithText("studio/Llama 3").assertIsDisplayed().performClick()
        ui.onNodeWithText("Search models").assertDoesNotExist()
        assertEquals("studio/Llama 3", value("Model ID"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
        field("Model ID").performTextReplacement("manual")
        settle()
        assertEquals("manual", value("Model ID"))
        assertEquals(1, server.requestCount)
    }

    @Test fun typingAnIdCancelsPendingDiscoveryButManualRefreshStillWorks() {
        models("manual", "another")
        field("API endpoint").performClick().performTextReplacement("$origin/v1")
        field("API endpoint").performImeAction()
        field("Model ID").performTextReplacement("manual")
        settle()
        assertEquals(0, server.requestCount)
        field("Refresh models").performClick()
        await("Browse 2 models")
        assertEquals(1, server.requestCount)
        assertEquals("manual", value("Model ID"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
    }

    @Test fun searchAtTheCatalogLimitKeepsTheLatestQueryAndDoesNotRefetch() {
        val ids = Array(2048) { "A".repeat(153) + "-" + it }
        ids[0] = "First model"
        ids[2047] = "Studio/한글 Example 2B"
        models(*ids)
        field("API endpoint").performClick().performTextReplacement("$origin/v1/responses")
        field("API endpoint").performImeAction()
        await("Browse 2048 models")
        field("Browse 2048 models").performClick()
        ui.onNodeWithText("First model").assertIsDisplayed()
        val input = field("Search models")
        input.performTextReplacement("a".repeat(79) + "b")
        input.performTextReplacement("  한글 EXAMPLE  ")
        await(ids.last())
        ui.onNodeWithText("First model").assertDoesNotExist()
        ui.onNodeWithText(ids.last()).assertIsDisplayed().assertIsEnabled().performClick()
        assertEquals(ids.last(), value("Model ID"))
        assertEquals(1, server.requestCount)
        ui.onNodeWithText("Search models").assertDoesNotExist()
    }

    @Test fun clearingLargeSearchResetsTheListToItsFirstRow() {
        val ids = Array(120) { "Model $it" }
        models(*ids)
        field("API endpoint").performClick().performTextReplacement("$origin/v1")
        field("API endpoint").performImeAction()
        await("Browse 120 models")
        field("Browse 120 models").performClick()
        val search = field("Search models")
        search.performTextReplacement("Model 1")
        await("Model 10")
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(12)
        ui.onNodeWithText("Model 101").assertIsDisplayed()
        ui.onNodeWithText("Model 10").assertDoesNotExist()
        search.performTextClearance()
        await("Model 0")
        ui.onNodeWithText("Model 0").assertIsDisplayed().assertIsEnabled()
        assertEquals(1, server.requestCount)
    }

    @Test fun typingAnIdDuringAnExplicitRefreshKeepsTheOriginalRequest() {
        val release = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                release.await(5, TimeUnit.SECONDS)
                return MockResponse().setBody("""{"data":[{"id":"listed"}]}""")
            }
        }
        field("API endpoint").performClick().performTextReplacement("$origin/v1")
        field("Refresh models").performClick()
        try {
            ui.waitForIdle()
            assertEquals("/v1/models", server.takeRequest(5, TimeUnit.SECONDS)?.path)
            field("Model ID").performTextReplacement("manual")
            settle()
            assertFalse(canceled.get())
        } finally {
            release.countDown()
        }
        await("Browse 1 model")
        assertEquals("manual", value("Model ID"))
        assertEquals(1, server.requestCount)
    }

    @Test fun changingTheEndpointDropsTheOldKeyAndResultsButKeepsTheManualId() {
        models("first")
        field("Model ID").performTextReplacement("manual")
        field("API endpoint").performClick().performTextReplacement("$origin/old")
        field("API key · optional").performClick().performTextReplacement("test-")
        field("API key · optional").assertIsFocused()
        settle()
        assertEquals(0, server.requestCount)
        field("API key · optional").performTextReplacement("test-token")
        field("API key · optional").performImeAction()
        await("Browse 1 model")
        assertEquals("Bearer test-token", server.takeRequest(1, TimeUnit.SECONDS)!!.getHeader("Authorization"))
        models("second", "third")
        field("API endpoint").performClick().performTextReplacement("$origin/new")
        ui.onNodeWithText("Browse 1 model").assertDoesNotExist()
        assertEquals("", value("API key · optional"))
        field("Model ID").performClick()
        await("Browse 2 models")
        val request = server.takeRequest(1, TimeUnit.SECONDS)!!
        assertEquals("/new/models", request.path)
        assertNull(request.getHeader("Authorization"))
        server.enqueue(MockResponse().setResponseCode(401).setBody("private server response"))
        ui.onNodeWithContentDescription("Refresh models").performScrollTo().assertIsDisplayed().performClick()
        await("Enter an API key to see models.")
        ui.onNodeWithText("private server response").assertDoesNotExist()
        assertEquals("manual", value("Model ID"))
        ui.onNodeWithText("Save settings").assertIsEnabled()
    }

    @Test fun stopSearchKeepsManualIdAndDoesNotRelaunchUntilRefresh() {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        field("API endpoint").performClick().performTextReplacement("$origin/v1")
        field("Model ID").performClick().performTextReplacement("manual")
        field("Refresh models").performClick()
        ui.waitForIdle()
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        ui.onNodeWithContentDescription("Cancel model search").performScrollTo().performClick()
        ui.waitUntil(5_000) { shadowOf(Looper.getMainLooper()).idle(); canceled.get() }
        settle()
        assertEquals("manual", value("Model ID"))
        ui.onNodeWithText("Save").assertIsEnabled()
        assertEquals(1, server.requestCount)
        models("available")
        field("Refresh models").performClick()
        await("Browse 1 model")
        assertEquals("manual", value("Model ID"))
        assertEquals(2, server.requestCount)
    }

    @Test fun incompleteEditsDoNotContactTheServerAndNavigationCancelsAnActiveFetch() {
        field("API endpoint").performClick().performTextReplacement("$origin/typing")
        field("API endpoint").assertIsFocused()
        settle()
        assertEquals(0, server.requestCount)
        field("API endpoint").performTextReplacement("http://")
        settle()
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        field("API endpoint").performTextReplacement("$origin/v1")
        field("API endpoint").performImeAction()
        field("API endpoint").assertIsNotFocused()
        settle()
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        ui.onNodeWithContentDescription("Apps").performClick()
        ui.waitUntil(3_000) { canceled.get() }
        assertEquals(1, server.requestCount)
    }
}
