package dev.dorsal.agent

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class ChatStreamingTest {
    private val server = MockWebServer()
    private val client = ChatStreaming()
    private val settings get() = AgentSettings(Provider.CUSTOM, "example-model", "private-example-key", server.url("/").toString())

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun event(json: String) = "data: $json\r\n\r\n"
    private fun delta(text: String) = event("""{"choices":[{"delta":{"content":${JSONObject.quote(text)}}}]}""")
    private fun finish(reason: String) = event("""{"choices":[{"delta":{},"finish_reason":"$reason"}]}""")
    private fun response(body: String) = MockResponse().addHeader("Content-Type", "text/event-stream").setBody(body)

    @Test fun sendsOrderedHistoryAndStreamsOnlyPublicText() = runBlocking {
        val reasoning = event("""{"choices":[{"delta":{"reasoning_content":"hidden"}}]}""")
        server.enqueue(response(reasoning + delta("Hi") + delta(" there") + event("[DONE]")))
        val updates = mutableListOf<String>()
        assertEquals("Hi there", client.reply(listOf("user" to "Hey", "assistant" to "Hello"), "Again?", settings) { updates += it })
        assertEquals(listOf("Hi", "Hi there"), updates)
        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer ${settings.key}", request.getHeader("Authorization"))
        val payload = JSONObject(request.body.readUtf8())
        assertTrue(payload.getBoolean("stream"))
        assertFalse(payload.has("tools"))
        assertFalse(payload.has("store"))
        val messages = payload.getJSONArray("messages")
        assertEquals(listOf("system", "user", "assistant", "user"),
            (0..3).map { messages.getJSONObject(it).getString("role") })
        assertEquals(listOf("Hey", "Hello", "Again?"),
            (1..3).map { messages.getJSONObject(it).getString("content") })
        val system = messages.getJSONObject(0).getString("content")
        assertTrue(system.contains("Known Dorsal capabilities"))
        assertTrue(system.contains("Not available"))
    }

    @Test fun responsesUsesInputAndIgnoresReasoningEvents() = runBlocking {
        server.enqueue(response(event("""{"type":"response.reasoning_summary_text.delta","delta":"hidden"}""") +
            event("""{"type":"response.output_text.delta","delta":"visible"}""") +
            event("""{"type":"response.completed"}""")))
        val updates = mutableListOf<String>()
        assertEquals("visible", client.reply(emptyList(), "Question", settings.copy(endpoint = server.url("/v1/responses").toString())) { updates += it })
        assertEquals(listOf("visible"), updates)
        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/v1/responses", request.path)
        val payload = JSONObject(request.body.readUtf8())
        assertTrue(payload.has("input"))
        assertFalse(payload.getBoolean("store"))
        assertTrue(payload.getString("instructions").contains("Known Dorsal capabilities"))
    }

    @Test fun attachesPhotoOnlyToCurrentTurnInChatAndResponsesFormats() = runBlocking {
        val image = ChatImage("data:image/jpeg;base64,/9j/AAAB")
        server.enqueue(response(delta("That looks like a door fob.") + event("[DONE]")))
        assertEquals("That looks like a door fob.",
            client.reply(listOf("user" to "Hello", "assistant" to "Hi"), "What is this?", settings, image = image) {})
        val payload = JSONObject(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8())
        val messages = payload.getJSONArray("messages")
        assertEquals(4, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("Hello", messages.getJSONObject(1).getString("content"))
        assertEquals("Hi", messages.getJSONObject(2).getString("content"))
        val content = messages.getJSONObject(3).getJSONArray("content")
        assertEquals("What is this?", content.getJSONObject(0).getString("text"))
        assertEquals("image_url", content.getJSONObject(1).getString("type"))
        assertEquals(image.dataUrl, content.getJSONObject(1).getJSONObject("image_url").getString("url"))

        server.enqueue(response(event("""{"type":"response.output_text.delta","delta":"Looks like a fob."}""") +
            event("""{"type":"response.completed"}""")))
        assertEquals("Looks like a fob.", client.reply(emptyList(), "Identify this",
            settings.copy(endpoint = server.url("/v1/responses").toString()), image = image) {})
        val responses = JSONObject(requireNotNull(server.takeRequest(1, TimeUnit.SECONDS)).body.readUtf8())
        val input = responses.getJSONArray("input").getJSONObject(0).getJSONArray("content")
        assertEquals("input_text", input.getJSONObject(0).getString("type"))
        assertEquals("input_image", input.getJSONObject(1).getString("type"))
        assertEquals(image.dataUrl, input.getJSONObject(1).getString("image_url"))
    }

    @Test fun refusesSplitKeyBeforePublishingAnyPartOfIt() = runBlocking {
        server.enqueue(response(delta("Safe private-") + delta("example-key") + event("[DONE]")))
        val updates = mutableListOf<String>()
        val failure = runCatching { client.reply(emptyList(), "Question", settings) { updates += it } }.exceptionOrNull()
        assertEquals("The provider returned sensitive text.", (failure as PlanningFailure).hint)
        assertEquals(listOf("Safe "), updates)

        server.enqueue(response(delta("Safe draft-") + delta("secret") + event("[DONE]")))
        updates.clear()
        val draftFailure = runCatching {
            client.reply(emptyList(), "Question", settings, extraProtectedSecret = "draft-secret") { updates += it }
        }.exceptionOrNull()
        assertEquals("The provider returned sensitive text.", (draftFailure as PlanningFailure).hint)
        assertEquals(listOf("Safe "), updates)
    }

    @Test fun rejectsUnsuccessfulTerminalReasonsEvenWithDone() = runBlocking {
        for ((reason, hint) in listOf(
            "length" to "The provider stopped before finishing the reply because it reached a length limit.",
            "content_filter" to "The provider filtered the reply.",
            "tool_calls" to "The provider returned an incomplete or invalid chat reply."
        )) {
            server.enqueue(response(delta("partial") + finish(reason) + event("[DONE]")))
            val failure = runCatching { client.reply(emptyList(), "Question", settings) {} }.exceptionOrNull()
            assertEquals(reason, hint, (failure as PlanningFailure).hint)
        }
    }

    @Test fun onlyExplicitHttpContextRejectionsPermitHistoryRetry() = runBlocking {
        val rejected = """{"error":{"code":"context_length_exceeded","message":"private server detail"}}"""
        for ((status, body, retry) in listOf(
            Triple(400, rejected, true), Triple(413, "", true), Triple(422, rejected, true),
            Triple(400, """{"error":{"message":"context_length_exceeded"}}""", false),
            Triple(400, rejected + " ".repeat(4097), false), Triple(429, rejected, false)
        )) {
            server.enqueue(MockResponse().setResponseCode(status).setBody(body))
            val failure = runCatching { client.reply(emptyList(), "Question", settings) {} }.exceptionOrNull() as PlanningFailure
            assertEquals(retry, failure.retryWithoutHistory)
            assertFalse(failure.hint.contains("private server detail"))
        }
    }

    @Test fun responsesReportsOutputLimitWithoutPermittingHistoryRetry() = runBlocking {
        server.enqueue(response(event("""{"type":"response.output_text.delta","delta":"visible"}""") +
            event("""{"type":"response.incomplete","response":{"incomplete_details":{"reason":"max_output_tokens"}}}""")))
        val updates = mutableListOf<String>()
        val failure = runCatching {
            client.reply(emptyList(), "Question", settings.copy(endpoint = server.url("/v1/responses").toString())) { updates += it }
        }.exceptionOrNull() as PlanningFailure
        assertTrue(failure.tokenLimit)
        assertFalse(failure.retryWithoutHistory)
        assertEquals(listOf("visible"), updates)
    }

    @Test fun streamedContextErrorNeverRestartsAnInProgressReply() = runBlocking {
        server.enqueue(response(delta("Working") + event("""{"error":{"code":"context_length_exceeded"}}""")))
        val updates = mutableListOf<String>()
        val failure = runCatching { client.reply(emptyList(), "Question", settings) { updates += it } }.exceptionOrNull() as PlanningFailure
        assertTrue(failure.tokenLimit)
        assertFalse(failure.retryWithoutHistory)
        assertEquals(listOf("Working"), updates)
    }

    @Test fun officialOpenAiDisablesStorageAndAcceptsStopFollowedByDone() = runBlocking {
        val offlineClient = ChatStreaming(OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val body = okio.Buffer()
            requireNotNull(request.body).writeTo(body)
            assertEquals("api.openai.com", request.url.host)
            assertFalse(JSONObject(body.readUtf8()).getBoolean("store"))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body((delta("complete") + finish("stop") + event("[DONE]")).toResponseBody()).build()
        }.build())
        assertEquals("complete", offlineClient.reply(emptyList(), "Question", settings.copy(provider = Provider.OPENAI)) {})
    }

    @Test fun rejectsIncompleteAndOversizedStreams() = runBlocking {
        for (body in listOf(delta("partial"), delta("x".repeat(32_769)) + event("[DONE]"),
            ":" + "x".repeat(524_288))) {
            server.enqueue(response(body))
            val failure = runCatching { client.reply(emptyList(), "Question", settings) {} }.exceptionOrNull()
            assertTrue(failure is PlanningFailure)
        }
    }

    @Test fun cancellationInterruptsBlockedBodyRead() = runBlocking {
        val first = delta("first")
        val initialChunk = first + ":" + " ".repeat(8_192 - first.length - 3) + "\r\n"
        server.enqueue(response(initialChunk + delta("later") + event("[DONE]"))
            .throttleBody(initialChunk.length.toLong(), 3_500, TimeUnit.MILLISECONDS))
        val seen = CompletableDeferred<String>()
        val request = launch { client.reply(emptyList(), "Question", settings) { seen.complete(it) } }
        assertEquals("first event before EOF", "first", withTimeoutOrNull(2_000) { seen.await() })
        request.cancel()
        assertTrue("Cancellation closes the response body promptly",
            withTimeoutOrNull(2_000) { request.join(); true } == true)
    }
}
