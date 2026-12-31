package dev.dorsal.agent

import dev.dorsal.wire.TaskScreen
import dev.dorsal.wire.TaskStep
import dev.dorsal.wire.TaskStepState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class RemotePlannerTest {
    @Test fun nativeToolsAcceptOnlyExactRegistryArguments() {
        fun decode(name: String, args: String) = decodeNative(JSONObject().put("name", name).put("arguments", args))
        assertEquals("Vol_up", decode("app_button_press", """{ "button": "up" }""").button?.key)
        assertEquals("Open Clock", decode("app_start", """{"app":"clock"}""").title)
        assertEquals("Exit IR Remote", decode("app_exit", "{}").title)
        for (args in listOf("{}", """{"button":"Vol_up"}""", """{"button":1}""", """{"button":"up","key":1}""",
            """{"button":"up","button":"down"}""", " ".repeat(128) + """{"button":"up"}""")) {
            assertThrows(PlanningFailure::class.java) { decode("app_button_press", args) }
        }
        assertThrows(PlanningFailure::class.java) { decode("app_start", """{"app":"/ext/app.fap"}""") }
        assertThrows(PlanningFailure::class.java) { decode("gui_input", "{}") }
    }

    private val server = MockWebServer()
    private val settings = AgentSettings(Provider.OPENROUTER, key = "example-key")
    private val urls = mutableListOf<String>()
    private val reads = mutableListOf<Task>()
    private val agent by lazy { agentWithTimeout(5_000) }

    @Before fun start() = server.start()
    @After fun stop() = server.shutdown()

    // Record the chosen destination before rewriting to a test-only local server.
    private fun agentWithTimeout(ms: Long): PhoneAgent {
        val client = OkHttpClient.Builder()
            .readTimeout(ms, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                urls += request.url.toString()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build()
        return PhoneAgent(RemotePlanner(client))
    }

    private fun call(name: String, id: String = name, args: String = "{}") =
        """{"id":"$id","type":"function","function":{"name":"$name","arguments":${JSONObject.quote(args)}}}"""

    private fun reply(vararg calls: String, finish: String = "tool_calls") = """
        {"choices":[{"finish_reason":"$finish","message":{"role":"assistant",
          "content":"untrusted message","tool_calls":[${calls.joinToString()}]}}]}
    """.trimIndent()

    private suspend fun read(task: Task): String {
        reads += task
        return "Local reading $task"
    }

    @Test fun capabilitiesAreLocalEvenWithARemoteModel() = runBlocking {
        server.enqueue(MockResponse().setBody(reply(call("summary"))))
        for (question in listOf("What can you do?", " HELP! ", "What can I ask you?")) {
            assertTrue(agent.ask(question, settings, ::read).contains("Ask about battery"))
        }
        assertEquals(0, server.requestCount)
        assertTrue(reads.isEmpty())
    }

    @Test fun diagnosticRunbookNeverCallsProviderOrSelectsWrites() = runBlocking {
        val seen = mutableListOf<Task>()
        agent.ask("Run a health runbook", settings) { seen += it; it.title }
        assertEquals(0, server.requestCount)
        assertEquals(listOf(Task.SUMMARY) + Task.checks.filterNot { it == Task.SUMMARY || it in Task.basic }, seen)
        assertTrue(seen.all(Task::isCheck))
    }

    @Test fun exhaustedReasoningBudgetNeverExecutesPartialTools() = runBlocking {
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"length","message":{"role":"assistant","content":"","reasoning":"private"}}]}"""))
        server.enqueue(MockResponse().setBody(reply(call("battery"), finish = "length")))
        repeat(2) {
            val answer = agent.ask("Battery?", settings, ::read)
            assertTrue(answer.contains("token limit"))
            assertFalse(answer.contains("private"))
            assertTrue(reads.isEmpty())
        }
    }

    @Test fun openRouterReceivesOnlyTheQuestionAndTenReadOnlySchemas() = runBlocking {
        server.enqueue(MockResponse().setBody(reply(call("clock"), call("link"), call("clock", "c2"))))
        val result = agent.ask("Time and ping?", settings, ::read)
        assertEquals("Local reading CLOCK\n\nLocal reading LINK", result)
        assertEquals(listOf(Task.CLOCK, Task.LINK), reads)
        assertEquals(listOf("https://openrouter.ai/api/v1/chat/completions"), urls)
        val request = server.takeRequest()
        assertEquals("Bearer ${settings.key}", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(settings.provider.defaultModel, body.getString("model"))
        assertTrue(body.getJSONObject("provider").getBoolean("require_parameters"))
        assertFalse(body.has("thinking"))
        assertFalse(body.toString().contains(settings.key))
        assertFalse(body.toString().contains("Local reading"))
        val messages = body.getJSONArray("messages")
        assertEquals(2, messages.length())
        assertEquals("Time and ping?", messages.getJSONObject(1).getString("content"))
        val tools = body.getJSONArray("tools")
        assertEquals(10, tools.length())
        val names = (0 until tools.length()).map {
            val fn = tools.getJSONObject(it).getJSONObject("function")
            val args = fn.getJSONObject("parameters")
            assertFalse(args.getBoolean("additionalProperties"))
            assertEquals(0, args.getJSONObject("properties").length())
            fn.getString("name")
        }
        assertEquals(listOf("summary", "battery", "storage", "firmware", "clock", "link",
            "power", "hardware", "status", "compatibility"), names)
    }

    @Test fun utilitiesStayLocalWithEveryProviderEvenAfterFailure() = runBlocking {
        // A regression should fail immediately, without waiting for an unconfigured server.
        server.enqueue(MockResponse().setBody(reply(call("summary"))))
        val providers = Provider.entries.filterNot { it == Provider.OFFLINE }
        for (provider in providers) {
            val config = settings.copy(provider = provider, model = "tools", endpoint = "https://server.test")
            agent.ask("Find my phone", config, ::read)
            agent.ask("Find my Flipper", config, ::read)
            agent.ask("Save a report", config, ::read)
            agent.ask("Sync Flipper time", config) { reads += it; error("local failure") }
        }
        val once = listOf(Task.FIND_PHONE, Task.FIND_FLIPPER, Task.SAVE_REPORT, Task.SYNC_CLOCK)
        assertEquals(providers.flatMap { once }, reads)
        assertEquals(0, server.requestCount)
        assertTrue(urls.isEmpty())
    }

    @Test fun providerCannotInvokeUtilitiesEvenWithAnOtherwiseValidBatch() = runBlocking {
        for (name in listOf("find_phone", "find_flipper", "save_report", "sync_clock")) {
            server.enqueue(MockResponse().setBody(reply(call("battery"), call(name))))
            val result = agent.ask("How’s the battery?", settings, ::read)
            assertTrue(result.contains("No checks ran"))
        }
        assertTrue(reads.isEmpty())
    }

    @Test fun actionProposalsUseClosedUtilitySchemasAndRejectOtherShapes() = runBlocking {
        val planner = RemotePlanner(OkHttpClient.Builder().readTimeout(5_000, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                urls += request.url.toString()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build())
        server.enqueue(MockResponse().setBody(reply(call("sync_clock"))))
        assertEquals(Task.SYNC_CLOCK, planner.proposeAction("Please correct my Flipper clock", settings))
        val body = JSONObject(server.takeRequest().body.readUtf8())
        val tools = body.getJSONArray("tools")
        val names = (0 until tools.length()).map { index ->
            val fn = tools.getJSONObject(index).getJSONObject("function")
            assertEquals(0, fn.getJSONObject("parameters").getJSONObject("properties").length())
            fn.getString("name")
        }
        assertEquals(Task.actions.map { it.name.lowercase() }, names)
        assertTrue(reads.isEmpty())
        for (calls in listOf(arrayOf(call("sync_clock"), call("find_phone")), arrayOf(call("summary")),
            arrayOf(call("save_report"), call("save_report", "same-id")))) {
            server.enqueue(MockResponse().setBody(reply(*calls)))
            try {
                planner.proposeAction("Save this report", settings)
                fail("Unexpected action proposal")
            } catch (_: PlanningFailure) {
            }
        }
        assertTrue(reads.isEmpty())
        val before = server.requestCount
        for (question in listOf("Never fix my Flipper clock", "NEVER ring my phone", "Do NOT save this report"))
            assertNull(question, agent.proposeAction(question, settings))
        assertEquals(before, server.requestCount)
    }

    @Test fun guidedTaskUsesOnlyBoundedMenuMessageAndFinishTools() = runBlocking {
        val planner = RemotePlanner(OkHttpClient.Builder().readTimeout(5_000, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build())
        server.enqueue(MockResponse().setBody(reply(call("show_task_ui",
            args = """{"component":"menu","title":"Key fob","lines":[],"choices":["Scan fob","Skip"]}"""))))
        val first = planner.taskUi("Help me scan a fob", emptyList(), null, settings)
        assertEquals(TaskScreen("Key fob", choices = listOf("Scan fob", "Skip")),
            (first as TaskUiPlan.Show).screen)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        val tools = body.getJSONArray("tools")
        val names = (0 until tools.length()).map {
            val fn = tools.getJSONObject(it).getJSONObject("function")
            assertFalse(fn.getJSONObject("parameters").getBoolean("additionalProperties"))
            fn.getString("name")
        }
        assertEquals(listOf("show_task_ui", "finish_task", "scan_nfc", "save_nfc", "capture_handshake", "save_lf_fob", "scan_lf_fob", "save_lf_raw"), names)
        assertTrue(tools.getJSONObject(0).getJSONObject("function").getJSONObject("parameters")
            .getJSONObject("properties").has("steps"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("headless"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("Not available"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("scan_nfc"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("capture_handshake"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("save_lf_fob"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("scan_lf_fob"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("save_lf_raw"))
        assertTrue(body.getJSONArray("messages").getJSONObject(0).getString("content").contains("ST25TB"))
        assertEquals(4096, body.getInt("max_tokens"))

        server.enqueue(MockResponse().setBody(reply(call("show_task_ui",
            args = """{"component":"checklist","title":"Key fob session","lines":[],"choices":[],
                "steps":[{"label":"Scan fobs","state":"done"},{"label":"Save scan","state":"active"},
                {"label":"Save handshake","state":"pending"}]}"""))))
        val progress = planner.taskUi("Show progress", emptyList(), null, settings)
        assertEquals(TaskStep("Scan fobs", TaskStepState.DONE), (progress as TaskUiPlan.Show).screen.steps[0])
        assertEquals(TaskStepState.ACTIVE, progress.screen.steps[1].state)
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("scan_nfc", args = "{}"))))
        assertEquals(TaskUiPlan.ScanNfc, planner.taskUi("Identify the card", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("save_nfc", args = "{}"))))
        assertEquals(TaskUiPlan.SaveNfc, planner.taskUi("Save the card", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("capture_handshake", args = "{}"))))
        assertEquals(TaskUiPlan.CaptureHandshake, planner.taskUi("Capture the handshake", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("save_lf_fob", args = "{}"))))
        assertEquals(TaskUiPlan.SaveLfFob, planner.taskUi("Save the fob", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("scan_lf_fob", args = "{}"))))
        assertEquals(TaskUiPlan.ScanLfFob, planner.taskUi("Identify the fob", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("save_lf_raw", args = "{}"))))
        assertEquals(TaskUiPlan.SaveLfRaw(false), planner.taskUi("Capture the raw signal", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("save_lf_raw", args = """{"mode":"psk"}"""))))
        assertEquals(TaskUiPlan.SaveLfRaw(true), planner.taskUi("Capture the raw PSK signal", emptyList(), null, settings))
        server.takeRequest()

        server.enqueue(MockResponse().setBody(reply(call("finish_task",
            args = """{"message":"Scanner handshake saved."}"""))))
        val done = planner.taskUi("Help me scan a fob", listOf("Screen same; user selected «Scan fob»"),
            "Scan fob", settings)
        assertEquals(TaskUiPlan.Finish("Scanner handshake saved."), done)
        val next = JSONObject(server.takeRequest().body.readUtf8())
        val input = next.getJSONArray("messages").getJSONObject(1).getString("content")
        assertTrue(input.contains("User selected: Scan fob"))
        assertTrue(input.contains("Help me scan a fob"))
    }

    @Test fun guidedTaskRejectsMalformedOrUnboundedUi() = runBlocking {
        val planner = RemotePlanner(OkHttpClient.Builder().readTimeout(5_000, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build())
        val invalid = listOf(
            call("show_task_ui", args = """{"component":"menu","title":"T","lines":[],"choices":[]}"""),
            call("show_task_ui", args = """{"component":"menu","title":"T","lines":["A"],"choices":["B"]}"""),
            call("show_task_ui", args = """{"component":"menu","title":"${"T".repeat(21)}","lines":[],"choices":["B"]}"""),
            call("show_task_ui", args = """{"component":"menu","title":"T","lines":[],"choices":["A","B","C","D","E"]}"""),
            call("show_task_ui", args = """{"component":"message","title":"T","lines":["A\nB"],"choices":[]}"""),
            call("show_task_ui", args = """{"component":"message","title":"T","lines":["A"],"choices":["B"],"html":"<b>"}"""),
            call("show_task_ui", args = """{"component":"widget","title":"T","lines":["A"],"choices":[]}"""),
            call("show_task_ui", args = """{"component":"checklist","title":"T","lines":[],"choices":[],"steps":[]}"""),
            call("show_task_ui", args = """{"component":"checklist","title":"T","lines":[],"choices":[],
                "steps":[{"label":"A","state":"blocked"}]}"""),
            call("show_task_ui", args = """{"component":"checklist","title":"T","lines":[],"choices":[],
                "steps":[{"label":"${"A".repeat(19)}","state":"active"}]}"""),
            call("show_task_ui", args = """{"component":"checklist","title":"T","lines":[],"choices":[],
                "steps":[{"label":"A","state":"active","extra":1}]}"""),
            call("finish_task", args = """{"message":""}"""),
            call("finish_task", args = """{"message":"ok","extra":1}"""),
            call("scan_nfc", args = """{"x":1}"""),
            call("save_nfc", args = """{"path":"/ext/nfc/evil.nfc"}"""),
            call("capture_handshake", args = """{"path":"/ext/nfc/evil.txt"}"""),
            call("save_lf_fob", args = """{"path":"/ext/lfrfid/evil.rfid"}"""),
            call("scan_lf_fob", args = """{"protocol":"EM4100"}"""),
            call("save_lf_raw", args = """{"path":"/ext/lfrfid/evil.ask"}"""),
            call("save_lf_raw", args = """{"mode":"both"}"""),
            call("unknown", args = """{}""")
        )
        for (response in invalid) {
            server.enqueue(MockResponse().setBody(reply(response)))
            assertThrows(PlanningFailure::class.java) {
                runBlocking { planner.taskUi("Walk me through this", emptyList(), null, settings) }
            }
        }
        assertEquals(invalid.size, server.requestCount)
    }

    @Test fun guidedTaskRateLimitFailureReturnsActionableHintWithoutSecretLeak() = runBlocking {
        val planner = RemotePlanner(OkHttpClient.Builder().readTimeout(5_000, TimeUnit.MILLISECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build())
        server.enqueue(MockResponse().setResponseCode(429).setBody(settings.key))
        val failure = try {
            planner.taskUi("Help me scan a fob", emptyList(), null, settings)
            null
        } catch (error: PlanningFailure) {
            error
        }
        assertNotNull(failure)
        assertEquals("Too many requests. Try again later.", failure!!.hint)
        assertFalse(failure.hint.contains(settings.key))
    }

    @Test fun directDeepSeekUsesItsOwnOptionsAndCollapsesSummary() = runBlocking {
        server.enqueue(MockResponse().setBody(reply(call("battery"), call("summary"), call("clock"))))
        val direct = settings.copy(provider = Provider.DEEPSEEK, model = "deepseek-flash")
        agent.ask("How is my Flipper doing?", direct, ::read)
        assertEquals(listOf(Task.SUMMARY), reads)
        assertEquals(listOf("https://api.deepseek.com/chat/completions"), urls)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals(direct.model, body.getString("model"))
        assertEquals("disabled", body.getJSONObject("thinking").getString("type"))
        assertFalse(body.has("provider"))
    }

    @Test fun directOpenAIUsesItsOwnEndpointAndTokenLimit() = runBlocking {
        val direct = settings.copy(provider = Provider.OPENAI, endpoint = "https://ignored.test")
        server.enqueue(MockResponse().setBody(reply(call("summary"), call("hardware"), call("compatibility"))))
        agent.ask("Get my report and check the hardware and compatibility.", direct, ::read)
        assertEquals(listOf(Task.SUMMARY, Task.HARDWARE, Task.COMPATIBILITY), reads)
        assertEquals(listOf("https://api.openai.com/v1/chat/completions"), urls)
        val request = server.takeRequest()
        assertEquals("Bearer ${direct.key}", request.getHeader("Authorization"))
        val body = JSONObject(request.body.readUtf8())
        assertEquals(Provider.OPENAI.defaultModel, body.getString("model"))
        assertEquals(512, body.getInt("max_completion_tokens"))
        for (option in listOf("provider", "thinking", "max_tokens")) assertFalse(body.has(option))
        assertFalse(body.toString().contains(direct.key))
    }

    @Test fun customProviderAcceptsEitherAnApiBaseOrCompleteEndpointAndOptionalKey() = runBlocking {
        val endpoint = "https://custom.test:9000/gateway/v1"
        val custom = AgentSettings(Provider.CUSTOM, model = "local/tools:small", endpoint = endpoint)
        for (config in listOf(custom, custom.copy(endpoint = "$endpoint/chat/completions/", key = "custom-key"))) {
            server.enqueue(MockResponse().setBody(reply(call("power"), call("status"))))
            agent.ask("Read power and status", config, ::read)
            val request = server.takeRequest()
            assertEquals("/gateway/v1/chat/completions", request.path)
            assertEquals(if (config.key.isEmpty()) null else "Bearer custom-key", request.getHeader("Authorization"))
            val body = JSONObject(request.body.readUtf8())
            assertEquals(custom.model, body.getString("model"))
            assertEquals(2048, body.getInt("max_tokens"))
            for (option in listOf("provider", "thinking", "max_completion_tokens")) assertFalse(body.has(option))
            assertFalse(body.toString().contains("custom-key"))
        }
        assertEquals(List(2) { "$endpoint/chat/completions" }, urls)
        assertEquals(listOf(Task.POWER, Task.STATUS, Task.POWER, Task.STATUS), reads)
    }

    @Test fun savedUnicodeGatewayAndLocalModelPathRoundTripIntoTheRequest() = runBlocking {
        val endpoint = requireNotNull(customUrl("https://gateway.test/조직/v1"))
        val model = "/models/Llama 3+tools.gguf"
        val custom = AgentSettings(Provider.CUSTOM, model, endpoint = endpoint)
        server.enqueue(MockResponse().setBody(reply(call("battery"))))
        assertEquals("Local reading BATTERY", agent.ask("Battery", custom, ::read))
        assertEquals(listOf(endpoint), urls)
        val request = server.takeRequest()
        assertEquals("/%EC%A1%B0%EC%A7%81/v1/chat/completions", request.path)
        assertNull(request.getHeader("Authorization"))
        assertEquals(model, JSONObject(request.body.readUtf8()).getString("model"))
    }

    @Test fun responsesApiUsesFlatToolsAndSkipsReasoningAndMessageText() = runBlocking {
        val custom = AgentSettings(Provider.CUSTOM, "gpt-4.1-mini", "mock-key", "https://proxy.test/v1/responses")
        server.enqueue(MockResponse().setBody("""{"status":"completed","error":null,"output":[
            {"type":"reasoning"},{"type":"function_call","name":"power","call_id":"a","arguments":"{}"},
            {"type":"function_call","name":"status","call_id":"b","arguments":"{}","status":"completed"},
            {"type":"message","content":"untrusted"}]}"""))
        val answer = agent.ask("Power and status", custom, ::read)
        val request = server.takeRequest()
        assertEquals("/v1/responses", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("Power and status", body.getString("input"))
        assertFalse(body.getBoolean("store"))
        assertFalse(body.has("messages"))
        val first = body.getJSONArray("tools").getJSONObject(0)
        assertEquals("summary", first.getString("name"))
        assertTrue(first.has("parameters"))
        assertEquals(listOf(Task.POWER, Task.STATUS), reads)
        assertFalse(answer.contains("untrusted"))
    }

    @Test fun failedOrMixedResponsesBatchesDoNotRunPartialPlans() = runBlocking {
        val custom = AgentSettings(Provider.CUSTOM, "model", endpoint = "https://proxy.test/v1/responses")
        val call = """{"type":"function_call","name":"link","call_id":"a","arguments":"{}"}"""
        for (data in listOf("""{"status":"incomplete","output":[$call]}""",
            """{"status":"completed","output":[$call,$call]}""",
            """{"status":"completed","output":[$call,{"type":"unknown"}]}""",
            """{"status":"completed","output":[${call.replace("link","save_report")}]}""")) {
            server.enqueue(MockResponse().setBody(data))
            assertTrue(agent.ask("Test my connection", custom, ::read).contains("No checks ran"))
        }
        assertTrue(reads.isEmpty())
    }

    @Test fun azureVersionAndLoopbackAreExplicitDestinations() = runBlocking {
        val azure = "https://example.openai.azure.com/openai/deployments/test/chat/completions?api-version=2024-10-21"
        val local = "http://127.0.0.1:8080/v1/chat/completions"
        for (address in listOf(azure, local)) {
            server.enqueue(MockResponse().setBody(reply(call("battery"))))
            val config = AgentSettings(Provider.CUSTOM, "test", if (address == azure) "mock-key" else "", address)
            agent.ask("Battery", config, ::read)
            val request = server.takeRequest()
            assertNull(request.getHeader("Authorization"))
            assertEquals(if (address == azure) "mock-key" else null, request.getHeader("api-key"))
        }
        assertEquals(listOf(azure, local), urls)
        assertEquals(listOf(Task.BATTERY, Task.BATTERY), reads)
    }

    @Test fun invalidCustomSettingsAndMissingOpenAIKeyNeverMakeRequests() = runBlocking {
        val custom = AgentSettings(Provider.CUSTOM, model = "test", endpoint = "https://example.test")
        for (config in listOf(custom.copy(model = ""), custom.copy(endpoint = "http://example.test"),
            custom.copy(endpoint = "https://example.test?token=secret"), AgentSettings(Provider.OPENAI))) {
            val result = agent.ask("Battery", config, ::read)
            assertTrue(result.contains("on-device"))
            assertFalse(result.contains("secret"))
        }
        assertEquals(0, server.requestCount)
        assertTrue(urls.isEmpty())
    }

    @Test fun noCallNeverShowsModelTextOrInventsAReading() = runBlocking {
        server.enqueue(MockResponse().setBody(reply(finish = "stop")))
        val result = agent.ask("Hello", settings, ::read)
        assertTrue(result.startsWith("Ask about"))
        assertFalse(result.contains("untrusted"))
        assertTrue(reads.isEmpty())
    }

    @Test fun oneResponseCanCompleteBothExplicitReadingsInEitherOrder() = runBlocking {
        val question = "Can you check the Flipper’s firmware and the board revision?"
        for (selected in listOf(Task.FIRMWARE, Task.HARDWARE)) {
            server.enqueue(MockResponse().setBody(reply(call(selected.name.lowercase()))))
            agent.ask(question, settings, ::read)
            assertEquals(selected, reads.first())
            assertEquals(setOf(Task.HARDWARE, Task.FIRMWARE), reads.toSet())
            assertEquals(2, reads.size)
            reads.clear()
        }
        server.enqueue(MockResponse().setBody(reply(call("battery"))))
        agent.ask("Check my Flipper's battery and free SD card space.", settings, ::read)
        assertEquals(listOf(Task.BATTERY, Task.STORAGE), reads)
        reads.clear()
        server.enqueue(MockResponse().setBody(reply(call("link"))))
        agent.ask("Is the USB cable connected and is my Flipper charging?", settings, ::read)
        assertEquals(listOf(Task.LINK, Task.BATTERY), reads)
        reads.clear()
        server.enqueue(MockResponse().setBody(reply(call("hardware"))))
        agent.ask("Which firmware is installed and what’s the board revision?", settings, ::read)
        assertEquals(listOf(Task.HARDWARE, Task.FIRMWARE), reads)
        assertEquals(5, server.requestCount)
    }

    @Test fun anEmptyResultCanRecoverALinkTimingRequestWithoutAnotherModelCall() = runBlocking {
        val timing = listOf("How long does a request over USB take?", "Bluetooth latency?", "Ping the cable.",
            "Test the USB connection.", "USB round-trip time", "USB ping time?")
        val other = listOf("How long does charging over USB take?", "Don't ping the Flipper.",
            "How long does setup take?", "What is USB?", "USB or battery?", "Hello",
            "How long does a USB file transfer take?", "Measure USB throughput")
        for (question in timing + other) {
            server.enqueue(MockResponse().setBody(reply(finish = "stop")))
            agent.ask(question, settings, ::read)
            assertEquals(question, if (question in timing) listOf(Task.LINK) else emptyList<Task>(), reads)
            reads.clear()
        }
        assertEquals(timing.size + other.size, server.requestCount)
    }

    @Test fun emptyProviderResultRecoversOneDirectReadButSkipsUnclearOrUnrelatedText() = runBlocking {
        val samples = mapOf(
            "Which firmware version is installed?" to Task.FIRMWARE,
            "What firmware version am I running?" to Task.FIRMWARE,
            "How much space is left?" to Task.STORAGE,
            "Is it charging?" to Task.BATTERY,
            "Is the cable working?" to Task.LINK,
            "Check my clock" to Task.CLOCK,
            "What is firmware?" to null,
            "My battery is new" to null,
            "Do not check whether the screen is locked" to null,
            "Are both the clock and the battery working?" to null,
            "Check my Flipper" to null
        )
        for ((question, expected) in samples) {
            server.enqueue(MockResponse().setBody(reply(finish = "stop")))
            agent.ask(question, settings, ::read)
            assertEquals(question, listOfNotNull(expected), reads)
            reads.clear()
        }
        assertEquals(samples.size, server.requestCount)
    }

    @Test fun exclusionsAndTransferQuestionsSurviveOutagesAndWrongToolGuesses() = runBlocking {
        val questions = listOf("Don't ping the Flipper", "Check current USB throughput",
            "Measure USB transfer time", "How long does a USB transfer on my Flipper take?",
            "How long does it take to charge over USB?")
        for (question in questions) {
            for (response in listOf(MockResponse().setResponseCode(503),
                MockResponse().setBody(reply(finish = "stop")),
                MockResponse().setBody(reply(call("link"), call("clock"), call("power"))))) {
                server.enqueue(response)
                agent.ask(question, settings, ::read)
                assertTrue(question, reads.isEmpty())
            }
        }
        for (response in listOf(MockResponse().setResponseCode(503),
            MockResponse().setBody(reply(call("firmware"), call("battery"))))) {
            server.enqueue(response)
            agent.ask("Check firmware and skip the battery", settings, ::read)
            assertEquals(listOf(Task.FIRMWARE), reads)
            reads.clear()
        }
        assertEquals(3 * questions.size + 2, server.requestCount)
    }

    @Test fun ambiguousOrExcludedReadingsAreNeverAddedToAPlan() = runBlocking {
        val questions = listOf("Check firmware and not the board revision", "Check firmware and skip the battery",
            "Show firmware or storage", "Check firmware and sync the clock", "Check firmware and find my phone",
            "Check firmware and USB battery", "Check the clock and battery", "I updated firmware and the clock")
        for (question in questions) {
            server.enqueue(MockResponse().setBody(reply(call("firmware"))))
            agent.ask(question, settings, ::read)
            assertEquals(question, listOf(Task.FIRMWARE), reads)
            reads.clear()
        }
        server.enqueue(MockResponse().setBody(reply(call("firmware"), call("unknown"))))
        assertTrue(agent.ask("Check firmware and storage", settings, ::read).contains("No checks ran"))
        assertTrue(reads.isEmpty())
        assertEquals(questions.size + 1, server.requestCount)
    }

    @Test fun malformedBatchesAreRejectedBeforeTheFirstRead() = runBlocking {
        val valid = call("battery")
        listOf(
            "this is not JSON", "{}", reply(), reply(valid) + "junk",
            "[".repeat(4_000) + "]".repeat(4_000),
            reply(valid, call("unknown")), reply(valid, call("link", "battery")),
            reply(valid, call("link", args = """{"value":"one"}""")),
            reply(valid, call("link", args = "{} false")),
            reply(valid, call("clock", " ")), reply(valid, finish = "length"),
            reply(*(1..(Task.checks.size + 1)).map { call("clock", "id$it") }.toTypedArray())
        ).forEach { response ->
            server.enqueue(MockResponse().setBody(response))
            val result = agent.ask("Battery", settings, ::read)
            assertTrue(result.contains("No checks ran"))
            assertTrue(reads.isEmpty())
        }
    }

    @Test fun oversizedChunkedResponseFailsClosed() = runBlocking {
        server.enqueue(MockResponse().setChunkedBody(reply(call("battery")) + " ".repeat(33_000), 512))
        val result = agent.ask("Battery", settings, ::read)
        assertTrue(result.contains("No checks ran"))
        assertTrue(reads.isEmpty())
    }

    @Test fun errorsAreActionableAndSecretsStayOutOfTheAnswer() = runBlocking {
        assertFalse(settings.toString().contains(settings.key))
        assertFalse(settings.copy(model = settings.key).toString().contains(settings.key))
        for (code in listOf(401, 402, 403, 404, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(code).setBody(settings.key))
            val result = agent.ask("Battery", settings, ::read)
            assertFalse(result.contains(settings.key))
            assertTrue(result.contains("on-device"))
            assertTrue(result.endsWith("Local reading BATTERY"))
        }
        assertEquals(6, server.requestCount)
    }

    @Test fun badCustomPathDirectsTheUserToBothFieldsWithoutRepeatingServerText() = runBlocking {
        val config = AgentSettings(Provider.CUSTOM, "test-model", "test-key", "https://example.test/mistyped")
        server.enqueue(MockResponse().setResponseCode(404).setBody("hidden server response"))
        val answer = agent.ask("Battery", config, ::read)
        assertTrue(answer.contains("Check the API endpoint and model ID in Settings."))
        assertFalse(answer.contains("hidden server response"))
        assertEquals(1, server.requestCount)
    }

    @Test fun invalidSettingsNeverReachTheNetwork() = runBlocking {
        agent.ask("Battery", settings.copy(key = ""), ::read)
        agent.ask("Battery", settings.copy(key = "key\ninjected"), ::read)
        agent.ask("Battery", settings.copy(model = "invalid model"), ::read)
        val reply = agent.ask("Battery ${settings.key}", settings, ::read)
        assertFalse(reply.contains(settings.key))
        assertEquals(3, reads.size)
        assertEquals(0, server.requestCount)
    }

    @Test fun redirectsAreNotFollowed() = runBlocking {
        val custom = AgentSettings(Provider.CUSTOM, "my-model", "custom-key", "https://server.test")
        for (config in listOf(settings, custom)) {
            server.enqueue(MockResponse().setResponseCode(307).addHeader("Location", server.url("/other")))
            val reply = agent.ask("Battery", config, ::read)
            assertTrue(reply.contains("redirected"))
            assertFalse(reply.contains("/other"))
            if (config == custom) assertTrue(reply.contains("final API endpoint"))
        }
        assertEquals(2, server.requestCount)
        assertEquals(listOf(Task.BATTERY, Task.BATTERY), reads)
        assertEquals("/api/v1/chat/completions", server.takeRequest().path)
        assertEquals("/v1/chat/completions", server.takeRequest().path)
    }

    @Test fun timeoutFallsBackToLocalChecks() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val result = agentWithTimeout(250).ask("Storage", settings, ::read)
        assertTrue(result.contains("timed out"))
        assertEquals(listOf(Task.STORAGE), reads)
    }

    @Test fun cancellingAnInflightRequestPreventsFallbackAndDeviceReads() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.Default) { agent.ask("Battery", settings, ::read) }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(reads.isEmpty())
    }
}
