package dev.dorsal

import android.app.Application
import android.os.Looper
import androidx.lifecycle.viewModelScope
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.Provider
import dev.dorsal.agent.Task
import kotlinx.coroutines.cancel
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.util.ReflectionHelpers
import java.util.concurrent.ExecutorService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class ActionApprovalTest {
    private lateinit var app: Application
    private lateinit var model: DorsalModel
    private val main get() = shadowOf(Looper.getMainLooper())
    private val link = SimulatedUsbLink()
    private val server = MockWebServer()

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        model = DorsalModel(app)
        await { !model.saving }
        val fixture = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        ReflectionHelpers.setField(model, "preferences", Preferences(app) { fixture })
        server.start()
    }

    @After fun tearDown() {
        model.disconnect()
        model.viewModelScope.cancel()
        model.book.close()
        val history = ReflectionHelpers.getField<ExecutorService>(model.book, "io")
        assertTrue("Chat history did not close", history.awaitTermination(15, TimeUnit.SECONDS))
        main.idle()
        server.shutdown()
    }

    private fun await(timeoutMillis: Long = 5_000, condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
        while (!condition()) {
            main.idle()
            if (System.nanoTime() >= end) fail("Condition not met before timeout")
            Thread.sleep(5)
        }
        main.idle()
    }

    private fun saveSettings(config: AgentSettings) {
        model.save(config) {}
        await { !model.saving && model.settings == config }
    }

    private fun connect() {
        model.openCable = { link }
        model.connectUsb()
        await { model.online && model.canSubmit && model.forge.ready && !model.forge.busy }
    }

    @Test fun delayedProposalIsDroppedWhenDraftIsEditedAndRestored() {
        val config = AgentSettings(Provider.CUSTOM, "fixture-model", "fixture-key",
            "http://127.0.0.1:${server.port}/v1")
        saveSettings(config)
        connect()
        val reply = """{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[
            {"id":"one","type":"function","function":{"name":"sync_clock","arguments":"{}"}}]}}]}"""
        server.enqueue(MockResponse().setBody(reply).setBodyDelay(350, TimeUnit.MILLISECONDS))
        val before = link.commands.size
        model.ask("I think my Flipper clock is wrong")
        main.idle()
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        model.draft = "changed my mind"
        model.draft = ""
        await { model.pending == null }
        assertNull(model.actionProposal)
        assertTrue(model.messages.last().reply.contains("Cancelled. Nothing ran."))
        assertEquals(before, link.commands.size)
    }

    @Test fun demoApprovalWorksWithSavedRemoteSettings() {
        saveSettings(AgentSettings(Provider.OPENROUTER, "fixture-model", "fixture-key"))
        model.sample(true)
        main.idle()
        model.ask("Please fix my Flipper clock")
        await { model.actionProposal != null }
        val proposal = requireNotNull(model.actionProposal)
        assertTrue(proposal.demo)
        assertEquals(model.settings, proposal.settings)
        model.approveAction(proposal)
        await { model.pending == null && model.messages.isNotEmpty() }
        assertNull(model.actionProposal)
        assertTrue(model.messages.single().reply.contains("Demo only"))
        assertEquals(listOf(Task.SYNC_CLOCK), model.messages.single().tasks)
        assertEquals(0, server.requestCount)
    }

    @Test fun modelConversationRemembersOnlyItsOwnTurnsAndNeverUsesTheDevice() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1"))
        connect()
        model.ask("Battery", listOf(Task.BATTERY))
        await { model.messages.isNotEmpty() && model.pending == null }
        val before = link.commands.size
        fun send(question: String): List<String> {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"Hello back\"}}]}\n\ndata: [DONE]\n\n"))
            model.converse(question)
            await { model.pending == null }
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
            return (0 until messages.length()).map { messages.getJSONObject(it).getString("content") }
        }
        assertEquals(listOf("Hello"), send("Hello"))
        assertEquals(listOf("Hello", "Hello back", "Continue"), send("Continue"))
        assertEquals("Hello back", model.textMessages.last().reply)
        assertEquals(1, model.messages.size)
        model.newModelChat()
        assertEquals(listOf("Fresh start"), send("Fresh start"))
        assertEquals(1, model.messages.size)
        assertEquals(before, link.commands.size)
    }

    @Test fun editingProviderFormStopsAndRecordsTheTextTurn() {
        val config = AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1")
        saveSettings(config)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream")
            .setBody("data: [DONE]\n\n").setBodyDelay(500, TimeUnit.MILLISECONDS))
        model.converse("Hello")
        main.idle()
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        model.settingsDraft = config.copy(model = "different-model")
        assertNull(model.pending)
        assertFalse(model.textPending)
        assertEquals("Stopped", model.textMessages.single().reply)
        assertTrue(model.messages.isEmpty())
    }

    @Test fun pairingDuringTextConversationDoesNotDiscardTheReply() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1"))
        val connected = CountDownLatch(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (!connected.await(5, TimeUnit.SECONDS)) return MockResponse().setResponseCode(500)
                return MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                    "data: {\"choices\":[{\"delta\":{\"content\":\"Still here\"}}]}\n\ndata: [DONE]\n\n")
            }
        }
        try {
            model.converse("Hello")
            main.idle()
            assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            model.openCable = { link }
            model.connectUsb()
            await { model.online }
            assertTrue(model.textPending)
        } finally {
            connected.countDown()
        }
        await { model.pending == null }
        assertEquals("Still here", model.textMessages.single().reply)
        assertTrue(model.messages.isEmpty())
    }

    @Test fun checkAgainRepeatsOnlyTheLatestReadWithoutAProvider() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1"))
        connect()
        model.ask("Check again")
        await { model.pending == null }
        assertTrue(model.messages.last().reply.contains("no recent read-only check"))
        model.ask("Battery", listOf(Task.BATTERY))
        await { model.pending == null }
        val before = link.commands.size
        model.ask("Check again?")
        await { model.pending == null }
        assertEquals(listOf(Task.BATTERY), model.messages.last().tasks)
        assertTrue(link.commands.size > before)
        assertEquals(0, server.requestCount)
    }

    @Test fun cancellingApprovedActionWarnsThatResultMayBeUncertain() {
        connect()
        link.holdSync = true
        model.ask("Please fix my Flipper clock")
        await { model.actionProposal != null }
        model.approveAction(requireNotNull(model.actionProposal))
        model.cancelQuestion()
        main.idle()
        assertTrue(model.messages.single().reply.startsWith("Stopped waiting. Check the result before trying again."))
        assertNull(model.actionProposal)
    }
}
