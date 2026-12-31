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
        fun send(question: String): List<String> {
            server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
                "data: {\"choices\":[{\"delta\":{\"content\":\"Hello back\"}}]}\n\ndata: [DONE]\n\n"))
            model.converse(question)
            await { model.pending == null }
            val request = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS))
            val messages = JSONObject(request.body.readUtf8()).getJSONArray("messages")
            return (0 until messages.length()).filter { messages.getJSONObject(it).optString("role") != "system" }
                .map { messages.getJSONObject(it).getString("content") }
        }
        assertEquals(listOf("Hello"), send("Hello"))
        model.ask("Battery", listOf(Task.BATTERY))
        await { model.messages.size == 2 && model.pending == null }
        val before = link.commands.size
        assertEquals(listOf("Hello", "Hello back", "Continue"), send("Continue"))
        assertEquals("Hello back", model.messages.last().reply)
        assertEquals(listOf(true, false, true), model.messages.map { it.modelReply })
        val expected = model.messages
        model.newChat()
        assertEquals(listOf("Fresh start"), send("Fresh start"))
        assertEquals(1, model.messages.size)
        model.book.search()
        await { !model.book.loading && model.book.results.size == 2 }
        model.book.show(model.book.results.single { it.count == 3 })
        await { !model.book.loading }
        assertTrue(model.resumeChat())
        assertEquals(expected, model.messages)
        assertEquals(listOf("After restoring"), send("After restoring"))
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
        assertEquals("Stopped", model.messages.single().reply)
        assertTrue(model.messages.single().modelReply)
    }

    @Test fun contextRejectionRetriesOnceAndKeepsOnlyAcceptedContext() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1"))
        fun reply(text: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":${JSONObject.quote(text)}}}]}\n\ndata: [DONE]\n\n")
        fun contents(): List<String> {
            val body = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()
            val messages = JSONObject(body).getJSONArray("messages")
            return (0 until messages.length()).filter { messages.getJSONObject(it).optString("role") != "system" }
                .map { messages.getJSONObject(it).getString("content") }
        }
        server.enqueue(reply("Earlier answer"))
        model.converse("Earlier question")
        await { model.pending == null }
        assertEquals(listOf("Earlier question"), contents())
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":{"code":"context_length_exceeded"}}"""))
        server.enqueue(reply("Recovered answer"))
        model.converse("Retry question")
        await { model.pending == null }
        assertEquals(listOf("Earlier question", "Earlier answer", "Retry question"), contents())
        assertEquals(listOf("Retry question"), contents())
        assertEquals(listOf("Earlier answer", "Recovered answer"), model.messages.map { it.reply })
        server.enqueue(reply("Final answer"))
        model.converse("Follow-up")
        await { model.pending == null }
        assertEquals(listOf("Retry question", "Recovered answer", "Follow-up"), contents())
        server.enqueue(MockResponse().setResponseCode(413))
        server.enqueue(MockResponse().setResponseCode(413))
        model.converse("Try again")
        await { model.pending == null }
        assertTrue(model.messages.last().reply.startsWith("Model context limit reached."))
        assertEquals(6, server.requestCount)
    }

    @Test fun multibyteContextDropsTheWholeTurnAndDoesNotRetryWithoutHistory() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1"))
        val large = "界".repeat(2_800)
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":${JSONObject.quote(large)}}}]}\n\ndata: [DONE]\n\n"))
        model.converse("Earlier")
        await { model.pending == null }
        assertEquals(large, model.messages.single().reply)
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setResponseCode(413))
        model.converse("Current question")
        await { model.pending == null }
        val body = requireNotNull(server.takeRequest(2, TimeUnit.SECONDS)).body.readUtf8()
        val messages = JSONObject(body).getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("Current question", messages.getJSONObject(1).getString("content"))
        assertEquals(2, server.requestCount)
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
        assertEquals("Still here", model.messages.single().reply)
        assertTrue(model.messages.single().modelReply)
    }

    @Test fun deviceOutputContainingConfiguredKeyIsNotShownOrSaved() {
        saveSettings(AgentSettings(Provider.CUSTOM, "fixture-model", "72%", "http://127.0.0.1:${server.port}/v1"))
        connect()
        model.ask("Battery", listOf(Task.BATTERY))
        await { model.messages.isNotEmpty() && model.pending == null }
        assertEquals("Reply withheld because it contains an API key.", model.messages.single().reply)
        model.book.search()
        await { !model.book.loading }
        model.book.show(model.book.results.single())
        await { !model.book.loading }
        assertFalse(model.book.transcript.single().reply.contains("72%"))
        assertEquals(0, server.requestCount)
    }

    @Test fun draftKeyIsHiddenBeforeSaveAndRemovedFromSearchOnSave() {
        val config = AgentSettings(Provider.CUSTOM, "fixture-model", endpoint = "http://127.0.0.1:${server.port}/v1")
        saveSettings(config)
        val laterKey = "synthetic-retroactive-key"
        server.enqueue(MockResponse().setHeader("Content-Type", "text/event-stream").setBody(
            "data: {\"choices\":[{\"delta\":{\"content\":\"A fixture reply\"}}]}\n\ndata: [DONE]\n\n"))
        model.converse("Before $laterKey after")
        await { model.pending == null }
        model.book.search()
        await { !model.book.loading }
        val chat = model.book.results.single()
        assertTrue(chat.title.contains(laterKey))
        model.settingsDraft = config.copy(key = laterKey)
        assertEquals("[key withheld]", model.displayChatText(model.messages.single().prompt))
        model.book.show(chat)
        await { !model.book.loading }
        assertFalse(model.book.transcript.single().prompt.contains(laterKey))
        model.book.dismiss()
        model.book.query = laterKey
        model.book.search()
        await { !model.book.loading }
        assertTrue(model.book.results.isEmpty())

        saveSettings(config.copy(key = laterKey))
        model.book.protectCredential() // Check the stored rows, not just the display guard.
        model.book.query = laterKey
        model.book.search()
        await { !model.book.loading }
        assertTrue(model.book.results.isEmpty())
        model.book.show(chat)
        await { !model.book.loading }
        assertFalse(model.book.transcript.single().prompt.contains(laterKey))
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
