package dev.dorsal.agent

import dev.dorsal.ForgeDraft
import dev.dorsal.ForgeType
import dev.dorsal.TvProfile
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.net.Proxy
import java.util.concurrent.TimeUnit

class ForgeProviderTest {
    private val server = MockWebServer()
    private val chat = AgentSettings(Provider.OPENAI, key = "fixture-private-key")
    private val responses = AgentSettings(Provider.CUSTOM, "model-id",
        endpoint = "https://fixture.test/v1/responses")
    private val prompt = "Make an LG TV remote with volume and mute"
    private val tv = ForgeDraft("Home TV", profile = TvProfile.LG,
        buttons = listOf("Volume up", "Volume down", "Mute"))
    private val planner = RemotePlanner(OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .readTimeout(3, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            // Rewrite the target before the HTTP stack can start DNS or make a connection.
            val request = chain.request()
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
        }.build())

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun call(arguments: Any, name: String = "make_blueprint", id: String = "one") =
        JSONObject().put("type", "function").put("id", id)
            .put("function", JSONObject().put("name", name).put("arguments", arguments))

    private fun chatReply(vararg calls: JSONObject) = JSONObject().put("choices", JSONArray().put(
        JSONObject().put("finish_reason", if (calls.isEmpty()) "stop" else "tool_calls")
            .put("message", JSONObject().put("role", "assistant").put("content", "untrusted prose")
                .put("tool_calls", JSONArray(calls.toList())))
    )).toString()

    private fun responseItem(arguments: String, id: String = "one") = JSONObject()
        .put("type", "function_call").put("name", "make_blueprint").put("call_id", id)
        .put("arguments", arguments).put("status", "completed")

    private fun responsesReply(vararg calls: JSONObject) = JSONObject().put("status", "completed")
        .put("output", JSONArray(calls.toList())).toString()

    private fun JSONArray.strings() = (0 until length()).map { getString(it) }.toSet()

    private fun assertBlueprintSchema(body: JSONObject, flat: Boolean) {
        val tools = body.getJSONArray("tools")
        assertEquals(1, tools.length())
        val tool = tools.getJSONObject(0)
        assertEquals("function", tool.getString("type"))
        assertEquals(!flat, tool.has("function"))
        val function = if (flat) tool else tool.getJSONObject("function")
        assertEquals("make_blueprint", function.getString("name"))
        val params = function.getJSONObject("parameters")
        assertEquals("object", params.getString("type"))
        assertFalse(params.getBoolean("additionalProperties"))
        val props = params.getJSONObject("properties")
        val names = setOf("title", "type", "profile", "buttons", "content")
        assertEquals(names, requireNotNull(props.names()).strings())
        assertEquals(names, params.getJSONArray("required").strings())
        for (field in names - "buttons") assertEquals("string", props.getJSONObject(field).getString("type"))
        assertEquals(setOf("REMOTE", "QR", "NFC"), props.getJSONObject("type").getJSONArray("enum").strings())
        assertEquals(setOf("SAMSUNG", "SONY", "LG"),
            props.getJSONObject("profile").getJSONArray("enum").strings())
        val buttons = props.getJSONObject("buttons")
        assertEquals("array", buttons.getString("type"))
        assertEquals(TvProfile.LG.buttons.toSet(), buttons.getJSONObject("items").getJSONArray("enum").strings())
    }

    private suspend fun rejected(text: String, settings: AgentSettings): PlanningFailure {
        val failure = runCatching { planner.blueprint(text, settings) }.exceptionOrNull()
        assertTrue("Expected PlanningFailure, got $failure", failure is PlanningFailure)
        return failure as PlanningFailure
    }

    @Test fun chatCompletionsOffersOnlyTheDraftSchemaAndReturnsAnEditableRemote() = runBlocking {
        server.enqueue(MockResponse().setBody(chatReply(call(tv.json().toString()))))
        val result = planner.blueprint(prompt, chat)
        assertEquals(tv, result)
        assertEquals(tv.compile().text, result.compile().text)
        val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
        assertEquals("/v1/chat/completions", request.path)
        assertEquals("Bearer ${chat.key}", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertFalse(body.toString().contains(chat.key))
        assertBlueprintSchema(body, flat = false)
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("system", messages.getJSONObject(0).getString("role"))
        assertEquals("user", messages.getJSONObject(1).getString("role"))
        assertEquals(prompt, messages.getJSONObject(1).getString("content"))
        assertEquals(1, server.requestCount)
    }

    @Test fun responsesOffersOneFlatToolAndCopiesCardDataVerbatim() = runBlocking {
        for ((type, content) in listOf(ForgeType.NFC to "Café meet-up", ForgeType.QR to "https://example.org/Meet?A=b")) {
            val text = "Create a ${type.label} for $content"
            val draft = ForgeDraft("Meet", type, content = content)
            server.enqueue(MockResponse().setBody(responsesReply(
                JSONObject().put("type", "reasoning"),
                responseItem(draft.json().toString()),
                JSONObject().put("type", "message").put("content", "invented text")
            )))
            assertEquals(draft, planner.blueprint(text, responses))
            val request = requireNotNull(server.takeRequest(1, TimeUnit.SECONDS))
            assertEquals("/v1/responses", request.path)
            assertNull(request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertBlueprintSchema(body, flat = true)
            assertFalse(body.getBoolean("store"))
            assertEquals(text, body.getString("input"))
            assertTrue(body.getString("instructions").contains("make_blueprint"))
            assertFalse(body.has("messages"))
        }
        assertEquals(2, server.requestCount)
    }

    @Test fun rejectsMalformedFieldsInventedButtonsAndUnsafeNames() = runBlocking {
        val malformed = listOf(
            "{", "null", "[]", "{}", tv.json().toString() + " extra",
            tv.json().put("path", "/other").toString(),
            tv.json().put("title", "../Room").toString(),
            tv.json().put("title", chat.key).toString(),
            tv.json().put("title", false).toString(),
            tv.json().put("profile", "invented").toString(),
            tv.json().put("type", "other").toString(),
            tv.json().put("content", "extra").toString(),
            tv.json().put("buttons", "Power").toString(),
            tv.json().put("buttons", JSONArray().put("Unknown")).toString(),
            tv.json().put("buttons", JSONArray().put("Power").put("Power")).toString(),
            tv.json().put("buttons", JSONArray().put(false)).toString()
        )
        for (value in malformed) {
            server.enqueue(MockResponse().setBody(chatReply(call(value))))
            assertFalse(value, rejected(prompt, chat).canUseLocal)
        }
        assertEquals(malformed.size, server.requestCount)
    }

    @Test fun exactlyOneDraftCallIsRequiredInBothApiFormats() = runBlocking {
        val args = tv.json().toString()
        for (invalid in listOf(
            chatReply(), chatReply(call(tv.json())), chatReply(call(args, name = "battery")),
            chatReply(call(args), call(args, id = "two")), chatReply(call(args), call("{}", "unknown", "two"))
        )) {
            server.enqueue(MockResponse().setBody(invalid))
            assertFalse(rejected(prompt, chat).canUseLocal)
        }
        for (invalid in listOf(
            responsesReply(), responsesReply(responseItem(args).put("name", "other")),
            responsesReply(responseItem(args).put("status", "incomplete")),
            responsesReply(responseItem(args), responseItem(args, "two"))
        )) {
            server.enqueue(MockResponse().setBody(invalid))
            assertFalse(rejected(prompt, responses).canUseLocal)
        }
    }

    @Test fun inventedNotesAndUrlsAreRejectedInBothApiFormats() = runBlocking {
        for ((type, extra) in listOf(ForgeType.QR to "https://invented.test", ForgeType.NFC to "Other place")) {
            val text = "Make a ${type.label} with text Meet at five"
            val args = ForgeDraft("Meet", type, content = extra).json().toString()
            server.enqueue(MockResponse().setBody(chatReply(call(args))))
            server.enqueue(MockResponse().setBody(responsesReply(responseItem(args))))
            assertFalse(rejected(text, chat).canUseLocal)
            assertFalse(rejected(text, responses).canUseLocal)
        }
    }

    @Test fun recognizableRequestsRetainTheWholeContentTypeAndTvModel() = runBlocking {
        val cardPrompt = "Make a QR code for https://example.org/Meet"
        for ((text, changed) in listOf(
            cardPrompt to ForgeDraft("Meet", ForgeType.QR, content = "https://example.org"),
            cardPrompt to ForgeDraft("Meet", ForgeType.NFC, content = "https://example.org/Meet"),
            cardPrompt to tv,
            "Create an NFC note saying Meet at five" to ForgeDraft("Meet", ForgeType.NFC, content = "Meet"),
            prompt to tv.copy(profile = TvProfile.SONY),
            prompt to tv.copy(buttons = listOf("Power")),
            prompt to tv.copy(buttons = TvProfile.LG.buttons)
        )) {
            val args = changed.json().toString()
            server.enqueue(MockResponse().setBody(chatReply(call(args))))
            server.enqueue(MockResponse().setBody(responsesReply(responseItem(args))))
            assertFalse(rejected(text, chat).canUseLocal)
            assertFalse(rejected(text, responses).canUseLocal)
        }
    }

    @Test fun serviceFailuresAreRecoverableAndDoNotEchoKeysOrProviderResponses() = runBlocking {
        for (code in listOf(401, 429, 503)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody("private upstream text ${chat.key}"))
            val failure = rejected(prompt, chat)
            assertTrue(failure.canUseLocal)
            assertFalse(failure.hint.contains("private upstream text"))
            assertFalse(failure.hint.contains(chat.key))
        }
        assertFalse(rejected("$prompt ${chat.key}", chat).canUseLocal)
        assertEquals(3, server.requestCount)
    }
}
