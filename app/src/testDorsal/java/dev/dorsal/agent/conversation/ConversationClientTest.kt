package dev.dorsal.agent.conversation

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ConversationClientTest {
    private val server = MockWebServer()
    private val key = "test-secret-key"

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    private fun url(path: String) = server.url(path).toString().replace("localhost", "127.0.0.1")

    private fun client(maxHistory: Int = 20) = ConversationClient(
        ConversationEndpoint(url("/v1/chat/completions"),
            url("/v1/responses"), key),
        "test-model",
        OkHttpClient.Builder().readTimeout(250, TimeUnit.MILLISECONDS).build(),
        maxHistory
    )

    private fun chatReply(content: String = "hello", calls: String = "", finish: String = if (calls.isEmpty()) "stop" else "tool_calls") =
        """{"choices":[{"finish_reason":"$finish","message":{"role":"assistant","content":${JSONObject.quote(content)},"tool_calls":[$calls]}}]}"""

    private fun call(id: String = "call-1", name: String = "lookup", arguments: String = "{}") =
        """{"id":"$id","type":"function","function":{"name":"$name","arguments":${JSONObject.quote(arguments)}}}"""

    @Test fun chatCompletionsReturnsTextAndValidatedToolCalls() = runBlocking {
        server.enqueue(MockResponse().setBody(chatReply(calls = call(), finish = "tool_calls")))
        val reply = client().send(listOf(ConversationMessage.user("hello")),
            listOf(ConversationToolDefinition("lookup")))
        assertEquals("hello", reply.text)
        assertEquals(listOf(ConversationToolCall.create("call-1", "lookup")), reply.toolCalls)
        val request = server.takeRequest()
        assertEquals("Bearer $key", request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Content-Type")?.substringBefore(';'))
        val body = JSONObject(request.body.readUtf8())
        assertEquals("test-model", body.getString("model"))
        assertEquals("hello", body.getJSONArray("messages").getJSONObject(0).getString("content"))
        assertEquals("lookup", body.getJSONArray("tools").getJSONObject(0)
            .getJSONObject("function").getString("name"))
        assertFalse(body.toString().contains(key))
    }

    @Test fun responsesApiRoundTripsAssistantToolCallsAndToolResults() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"status":"completed","output":[
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"working"}]},
            {"type":"function_call","call_id":"call-1","name":"lookup","arguments":"{\"q\":\"x\"}"}
        ]}"""))
        val history = listOf(
            ConversationMessage.user("find"),
            ConversationMessage.assistant(toolCalls = listOf(ConversationToolCall.create("call-1", "lookup"))),
            ConversationMessage.tool("call-1", "result")
        )
        val client = client()
        val tools = listOf(ConversationToolDefinition("lookup"))
        val reply = client.send(history, tools, responsesApi = true)
        assertEquals("working", reply.text)
        assertEquals("call-1", reply.toolCalls.single().id)
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        assertEquals("application/json", request.getHeader("Content-Type")?.substringBefore(';'))
        val body = JSONObject(request.body.readUtf8())
        val input = body.getJSONArray("input")
        assertEquals("function_call", input.getJSONObject(1).getString("type"))
        assertEquals("function_call_output", input.getJSONObject(2).getString("type"))
        assertEquals("result", input.getJSONObject(2).getString("output"))
        assertFalse(body.getBoolean("store"))

        val next = history + ConversationMessage.assistant(reply.text, reply.toolCalls) +
            ConversationMessage.tool("call-1", "second result")
        server.enqueue(MockResponse().setBody("""{"status":"completed","output":[
            {"type":"message","role":"assistant","content":[{"type":"output_text","text":"done"}]}
        ]}"""))
        assertEquals("done", client.send(next, tools, responsesApi = true).text)
        val replay = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("input")
        assertEquals(6, replay.length())
        for (i in listOf(1, 2, 4, 5)) assertEquals("call-1", replay.getJSONObject(i).getString("call_id"))
        assertEquals("second result", replay.getJSONObject(5).getString("output"))
    }

    private inline fun rejected(block: () -> Unit) {
        try {
            block()
            fail("Expected rejected input")
        } catch (error: IllegalArgumentException) {
            assertFalse(error.stackTraceToString().contains(key))
        }
    }

    @Test fun canonicalEndpointsAndApiSelection() = runBlocking {
        val base = "http://localhost:${server.port}/v1"
        val endpoint = ConversationEndpoint("$base/?api-version=2025-01-01", apiKey = key)
        assertEquals("ConversationEndpoint", endpoint.toString())
        assertEquals("127.0.0.1", endpoint.chat.host)
        for (bad in listOf("$base?token=x", "$base#frag", "$base/$key", "$base?api-version=$key",
            "https://user:pass@example.com/", "$base/responses")) {
            rejected { ConversationEndpoint(bad, apiKey = key) }
        }
        rejected { ConversationEndpoint(base, "$base/chat/completions") }
        val client = ConversationClient(endpoint, "model")
        val history = listOf(ConversationMessage.user("hi"))
        rejected { client.send(history, responsesApi = true) }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(chatReply()))
        client.send(history)
        assertEquals("/v1/chat/completions?api-version=2025-01-01", server.takeRequest().path)
    }

    @Test fun credentialsNeverReachTheRequestBody() = runBlocking {
        val base = url("/v1")
        for (bad in listOf("bad key", "bad\nkey", "é", "x".repeat(MAX_SECRET_CHARS + 1))) {
            rejected { ConversationEndpoint(base, apiKey = bad) }
        }
        rejected { ConversationClient(ConversationEndpoint(base, apiKey = key), "model-$key") }
        val history = listOf(ConversationMessage.user("hi"))
        rejected { client(1).send(listOf(ConversationMessage.user(key)) + history) }
        for (tool in listOf(ConversationToolDefinition(key), ConversationToolDefinition("lookup", key),
            ConversationToolDefinition("lookup", parameters = JSONObject().put("nested", JSONObject().put(key, 1))))) {
            rejected { client().send(history, listOf(tool)) }
        }
        for (call in listOf(ConversationToolCall.create(key, "lookup"), ConversationToolCall.create("id", key),
            ConversationToolCall.create("id", "lookup", """{"q":"$key"}"""))) {
            rejected { client().send(history + ConversationMessage.assistant(toolCalls = listOf(call)) +
                ConversationMessage.tool(call.id, "ok")) }
        }
        assertEquals(0, server.requestCount)
    }

    @Test fun historyRequiresCompleteToolExchangesEvenBeforeTrimming() = runBlocking {
        val user = ConversationMessage.user("next")
        val assistant = ConversationMessage.assistant(toolCalls = listOf(
            ConversationToolCall.create("a", "lookup"), ConversationToolCall.create("b", "lookup")))
        val a = ConversationMessage.tool("a", "first")
        val b = ConversationMessage.tool("b", "second")
        rejected { client(0) }
        for (history in listOf(emptyList(), listOf(a, user), listOf(assistant, a), listOf(assistant, a, a),
            listOf(assistant, a, user, b), listOf(assistant, b, a), listOf(ConversationMessage.user(" ")))) {
            rejected { client(2).send(history) }
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(chatReply()))
        client(3).send(listOf(assistant, b, a, user))
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(1, messages.length())
        assertEquals("next", messages.getJSONObject(0).getString("content"))
        server.enqueue(MockResponse().setBody(chatReply()))
        client(3).send(listOf(assistant, a, b, assistant, b, a))
        val kept = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(3, kept.length())
        assertEquals(2, kept.getJSONObject(0).getJSONArray("tool_calls").length())
        assertEquals("b", kept.getJSONObject(1).getString("tool_call_id"))
        assertEquals("a", kept.getJSONObject(2).getString("tool_call_id"))
    }

    @Test fun boundedArgumentsAndSchemas() {
        val deep = """{"q":${"[".repeat(50)}0${"]".repeat(50)}}"""
        for (args in listOf(deep, "{}{}", "{} trailing", "[]")) {
            rejected { ConversationToolCall.create("id", "lookup", args) }
        }
        val cycle = JSONObject()
        cycle.put("self", cycle)
        rejected { ConversationToolDefinition("lookup", parameters = cycle) }
        rejected { ConversationToolDefinition("lookup", parameters = JSONObject().put("x", "x".repeat(MAX_ARGUMENT_CHARS))) }
    }

    @Test fun rejectsUnofferedCallsCoercionAndEmptyReplies() = runBlocking {
        val function = """{"type":"function_call","call_id":"id","name":"lookup","arguments":"{}"}"""
        val nonText = """{"type":"message","role":"assistant","content":[{"type":"output_text","text":1}]}"""
        val echoed = nonText.replace("\"text\":1", "\"text\":\"$key\"")
        val responses = listOf("", nonText, echoed, "$nonText,$function".replace("\"output_text\"", "1"),
            function.replace("\"{}\"", JSONObject.quote("""{"q":"$key"}""")),
            function.replace("\"id\"", "1"), function.replace("lookup", "other"),
            function.replace("\"lookup\"", "1")).map { """{"status":"completed","output":[$it]}""" }
        val chat = listOf(chatReply(" "), chatReply(calls = call(name = "other"), finish = "tool_calls"),
            chatReply(calls = call().replace("\"call-1\"", "1"), finish = "tool_calls"),
            chatReply(calls = call().replace("\"lookup\"", "1"), finish = "tool_calls"),
            chatReply(content = "echo $key"), chatReply(calls = call(id = key)),
            chatReply(calls = call(arguments = """{"q":"$key"}""")),
            chatReply(calls = call(arguments = """{"nested":["\u0074est-secret-key"]}""")))
        for (response in chat + responses) {
            server.enqueue(MockResponse().setBody(response))
            try {
                client().send(listOf(ConversationMessage.user("hi")),
                    listOf(ConversationToolDefinition("lookup"), ConversationToolDefinition("1")), response in responses)
                fail("Expected malformed reply rejection")
            } catch (error: ConversationFailure) {
                assertFalse(error.stackTraceToString().contains(key))
            }
        }
    }

    @Test fun historyIsBoundedAndRejectsOversizedInput() = runBlocking {
        server.enqueue(MockResponse().setBody(chatReply()))
        val history = (0 until 3).map { ConversationMessage.user("message-$it") }
        client(maxHistory = 2).send(history, responsesApi = false)
        val messages = JSONObject(server.takeRequest().body.readUtf8()).getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("message-1", messages.getJSONObject(0).getString("content"))
        try {
            client().send(List(MAX_HISTORY_MESSAGES + 1) { ConversationMessage.user("too many") }, responsesApi = false)
            fail("Expected history bound rejection")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(1, server.requestCount)
    }

    @Test fun malformedAndOversizedResponsesFailClosed() = runBlocking {
        val responses = listOf(
            "not json",
            chatReply() + " trailing",
            chatReply(finish = "length"),
            chatReply(calls = call(), finish = "stop"),
            chatReply(finish = "tool_calls"),
            chatReply(calls = call(arguments = "[]")),
            chatReply(calls = call(id = "duplicate") + "," + call(id = "duplicate"), finish = "tool_calls"),
            chatReply(content = "x".repeat(MAX_TEXT_CHARS + 1))
        )
        for (response in responses) {
            server.enqueue(MockResponse().setBody(response))
            try {
                client().send(listOf(ConversationMessage.user("hello")), listOf(ConversationToolDefinition("lookup")))
                fail("Expected invalid response: $response")
            } catch (_: ConversationFailure) {
            }
        }
        server.enqueue(MockResponse().setChunkedBody(chatReply() + " ".repeat(MAX_REPLY_BYTES.toInt()), 512))
        try {
            client().send(listOf(ConversationMessage.user("hello")))
            fail("Expected response bound rejection")
        } catch (_: ConversationFailure) {
        }
    }

    @Test fun cancellationCancelsInflightHttpCall() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val http = OkHttpClient()
        val client = ConversationClient(ConversationEndpoint(url("/v1")), "model", http)
        val job = launch(Dispatchers.Default) {
            client.send(listOf(ConversationMessage.user("hello")))
        }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        val call = http.dispatcher.runningCalls().single()
        assertFalse(call.isCanceled())
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(call.isCanceled())
    }

    @Test fun secretsAreRedactedFromLogsAndErrors() {
        val value = "Authorization: Bearer $key api_key=$key token=$key"
        val redacted = redactSecrets(value, key)
        assertFalse(redacted.contains(key))
        assertTrue(redacted.contains("[REDACTED]"))
        assertFalse(redactSecrets("Bearer $key", key).contains(key))
        assertFalse(redactSecrets("Authorization: Bearer $key").contains(key))
        assertFalse(redactSecrets("token=$key").contains(key))
        assertFalse(ConversationEndpoint("https://example.com/v1/chat/completions", apiKey = key)
            .toString().contains(key))
    }

    @Test fun apiKeyRequiresSameOriginEndpoints() {
        rejected {
            ConversationEndpoint("https://one.example.com/v1/chat/completions",
                "https://two.example.com/v1/responses", key)
        }
        rejected {
            ConversationEndpoint("https://example.com/v1/chat/completions",
                "https://example.com:444/v1/responses", key)
        }
        rejected {
            ConversationEndpoint("http://127.0.0.1:8080/v1/chat/completions",
                "https://127.0.0.1:8080/v1/responses", key)
        }
        ConversationEndpoint("https://example.com/v1/chat/completions",
            "https://example.com/v1/responses", key)
    }

    @Test fun authorizationCredentialsAreRedactedWithoutExplicitSecrets() {
        val basic = "dXNlcjpwYXNz"
        val bearer = "bearer-token"
        val quotedBasic = """{"Authorization":"Basic $basic"}"""
        val unquotedBasic = "Authorization: Basic $basic"
        val quotedBearer = """{"Authorization":"Bearer $bearer"}"""

        for (value in listOf(quotedBasic, unquotedBasic, quotedBearer)) {
            val redacted = redactSecrets(value)
            assertFalse(redacted.contains(basic))
            assertFalse(redacted.contains(bearer))
            assertTrue(redacted.contains("[REDACTED]"))
        }
        assertEquals("""{"Authorization":"Basic [REDACTED]"}""", redactSecrets(quotedBasic))
        assertEquals("Authorization: Basic [REDACTED]", redactSecrets(unquotedBasic))
        assertEquals("""{"Authorization":"Bearer [REDACTED]"}""", redactSecrets(quotedBearer))
        JSONObject(redactSecrets(quotedBasic))
        JSONObject(redactSecrets(quotedBearer))
    }

    @Test fun openAiEndpointUsesMaxCompletionTokensOtherProvidersUseMaxTokens() = runBlocking {
        fun capturingClient(onBody: (JSONObject) -> Unit) = OkHttpClient.Builder().addInterceptor { chain ->
            val buffer = okio.Buffer()
            chain.request().body!!.writeTo(buffer)
            onBody(JSONObject(buffer.readUtf8()))
            val response = okhttp3.Response.Builder()
                .request(chain.request())
                .protocol(okhttp3.Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(chatReply().toResponseBody("application/json".toMediaType()))
                .build()
            response
        }.build()

        // OpenAI host: max_completion_tokens
        ConversationClient(
            ConversationEndpoint("https://api.openai.com/v1/chat/completions", apiKey = key),
            "gpt-4.1-mini",
            capturingClient { body ->
                assertEquals(MAX_OUTPUT_TOKENS, body.getInt("max_completion_tokens"))
                assertFalse(body.has("max_tokens"))
            }
        ).send(listOf(ConversationMessage.user("hi")))

        // Non-OpenAI host: max_tokens
        ConversationClient(
            ConversationEndpoint(url("/v1/chat/completions"), apiKey = key),
            "some-model",
            capturingClient { body ->
                assertEquals(MAX_OUTPUT_TOKENS, body.getInt("max_tokens"))
                assertFalse(body.has("max_completion_tokens"))
            }
        ).send(listOf(ConversationMessage.user("hi")))
        Unit
    }

    @Test fun tailnetHttpEndpointIsAccepted() {
        // Tailscale 100.x address, .ts.net name, and tailnet IPv6 are valid over plain HTTP.
        for (url in listOf(
            "http://100.64.0.1:8080/v1/chat/completions",
            "http://my-box.ts.net/v1/chat/completions",
            "http://[fd7a:115c:a1e0::4]:8080/v1/chat/completions",
            "http://studio-box/v1/chat/completions"
        )) {
            ConversationEndpoint(url)
        }
    }

    @Test fun privateEndpointUsesVpnDnsAndRejectsNonTailnetAddresses() = runBlocking {
        val endpoint = ConversationEndpoint("http://studio-box:${server.port}/v1", apiKey = key)
        val lookups = mutableListOf<String>()
        val http = OkHttpClient.Builder().dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = throw java.net.UnknownHostException()
        }).build()
        val client = ConversationClient(endpoint, "local-model", http)
        client.network = dev.dorsal.agent.PrivateNetwork {
            dev.dorsal.agent.VpnRoute(
                object : okhttp3.Dns {
                    override fun lookup(hostname: String): List<java.net.InetAddress> {
                        lookups.add(hostname)
                        return listOf(java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
                    }
                },
                javax.net.SocketFactory.getDefault(), null)
        }
        server.enqueue(MockResponse().setBody(chatReply()))
        try {
            client.send(listOf(ConversationMessage.user("hello")))
            fail("Expected non-tailnet address rejection")
        } catch (_: ConversationFailure) {
            assertEquals(listOf("studio-box"), lookups)
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun plainHttpOnNonPrivateHostIsRejected() {
        try {
            ConversationEndpoint("http://example.com/v1/chat/completions")
            fail("Expected rejection of plain HTTP on a public host")
        } catch (_: IllegalArgumentException) {
        }
        // HTTPS on the same host is fine.
        ConversationEndpoint("https://example.com/v1/chat/completions")
    }
}
