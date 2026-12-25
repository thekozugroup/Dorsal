package dev.dorsal.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class ModelDiscoveryTest {
    private val server = MockWebServer()
    private val destinations = mutableListOf<String>()
    private val endpoint = "https://gateway.test"
    private val payload = """{"data":[{"id":"local/Alpha 3"},{"id":"micro"}]}"""

    @Before fun setup() = server.start()
    @After fun stop() = server.shutdown()

    private fun discovery(ms: Long = 5_000) = ModelDiscovery(OkHttpClient.Builder()
        .readTimeout(ms, TimeUnit.MILLISECONDS)
        .addInterceptor { chain ->
            val request = chain.request()
            destinations += request.url.toString()
            chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
        }.build())

    @Test fun refreshSurvivesAClosedGatewaySocketAndUsesTheNewCredential() = runBlocking {
        val client = discovery()
        server.enqueue(MockResponse().setStatus("HTTP/1.0 401 Unauthorized").setBody("unauthorized")
            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
        server.enqueue(MockResponse().setBody(payload))
        assertEquals("Enter an API key to see models.", client.fetch(endpoint, "").hint)
        assertEquals(listOf("local/Alpha 3", "micro"), client.fetch(endpoint, "test-secret").ids)
        assertEquals(2, server.requestCount)
        assertNull(server.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer test-secret", server.takeRequest().getHeader("Authorization"))
    }

    @Test fun derivesOnlyTheModelsRouteAndKeepsTheGatewayQuery() = runBlocking {
        val client = discovery()
        for ((base, expected) in listOf(
            "" to "/v1/models",
            "/custom/v1/" to "/custom/v1/models",
            "/custom/chat/completions" to "/custom/models",
            "/v1/chat/completions/" to "/v1/models",
            "/responses" to "/models",
            "/gateway/v1/responses?api-version=2025-01-01" to "/gateway/v1/models?api-version=2025-01-01"
        )) {
            server.enqueue(MockResponse().setBody(payload))
            assertEquals(listOf("local/Alpha 3", "micro"), client.fetch(endpoint + base, "").ids)
            assertEquals(endpoint + expected, destinations.last())
            val request = server.takeRequest()
            assertEquals("GET", request.method)
            assertEquals(0L, request.bodySize)
            assertNull(request.getHeader("Authorization"))
            assertNull(request.getHeader("api-key"))
        }
    }

    @Test fun authenticationMatchesTheChatEndpointAndResetsForKeylessServers() = runBlocking {
        val client = discovery()
        repeat(3) { server.enqueue(MockResponse().setBody(payload)) }
        client.fetch(endpoint, "test-secret")
        val standard = server.takeRequest()
        assertEquals("Bearer test-secret", standard.getHeader("Authorization"))
        assertNull(standard.getHeader("api-key"))
        client.fetch("https://studio.openai.azure.com/openai/v1", "azure-fixture")
        val azure = server.takeRequest()
        assertEquals("azure-fixture", azure.getHeader("api-key"))
        assertNull(azure.getHeader("Authorization"))
        client.fetch("http://127.0.0.1:8000/v1", "")
        val local = server.takeRequest()
        assertNull(local.getHeader("Authorization"))
        assertNull(local.getHeader("api-key"))
        assertEquals("http://127.0.0.1:8000/v1/models", destinations.last())
    }

    @Test fun azureDeploymentUsesResourceCatalogAndLocalhostStaysOnDevice() = runBlocking {
        repeat(3) { server.enqueue(MockResponse().setBody(payload)) }
        val client = discovery()
        val path = "/openai/deployments/demo/chat/completions?api-version=2024-10-21"
        client.fetch("https://studio.openai.azure.com$path", "azure-fixture")
        client.fetch("$endpoint$path", "gateway-fixture")
        client.fetch("http://localhost:11434/v1", "")
        assertEquals(listOf(
            "https://studio.openai.azure.com/openai/models?api-version=2024-10-21",
            "$endpoint/openai/deployments/demo/models?api-version=2024-10-21",
            "http://127.0.0.1:11434/v1/models"
        ), destinations)
        assertEquals("azure-fixture", server.takeRequest().getHeader("api-key"))
        assertEquals("Bearer gateway-fixture", server.takeRequest().getHeader("Authorization"))
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun invalidDestinationOrCredentialMakesNoRequest() = runBlocking {
        val client = discovery()
        for ((url, key) in listOf(
            "http://gateway.test" to "fixture",
            "https://test@gateway.test" to "",
            "$endpoint?token=secret" to "",
            "$endpoint/private-token" to "private-token",
            "$endpoint/../gateway" to "",
            endpoint to "key\nvalue",
            endpoint to "x".repeat(1025)
        )) assertTrue(client.fetch(url, key).ids.isEmpty())
        assertTrue(destinations.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun keepsOnlyDistinctUsableIdsAndDropsEchoedKeys() = runBlocking {
        val body = """{"data":[{"id":"alpha"},{"id":"alpha"},{"id":" secret "},
            {"id":"with-secret"},{"id":34},{"id":"bad\nvalue"},{"id":"${"a".repeat(161)}"},
            {"id":""},{"name":"hidden"},{"id":"模型 A"},{"id":"/tmp/model.gguf"}]}"""
        server.enqueue(MockResponse().setBody(body))
        val result = discovery().fetch(endpoint, "secret")
        assertEquals(listOf("alpha", "模型 A", "/tmp/model.gguf"), result.ids)
    }

    @Test fun distinguishesMissingAndRejectedKeysWithoutShowingServerText() = runBlocking {
        val client = discovery()
        for (status in listOf(401, 403)) {
            repeat(2) { server.enqueue(MockResponse().setResponseCode(status).setBody("private server response")) }
            assertEquals("Enter an API key to see models.", client.fetch(endpoint, "").hint)
            assertEquals("Check the API key to see models.", client.fetch(endpoint, "fixture").hint)
        }
    }

    @Test fun rejectsRedirectsAndDoesNotEchoErrorPages() = runBlocking {
        val client = discovery()
        for (status in listOf(307, 401, 403, 404, 405, 429, 500)) {
            server.enqueue(MockResponse().setResponseCode(status).addHeader("Location", server.url("/elsewhere"))
                .setBody("private server text"))
            val result = client.fetch(endpoint, "test-secret")
            assertTrue(result.ids.isEmpty())
            assertTrue(result.hint.isNotBlank())
            assertFalse(result.hint.contains("private server text"))
            assertFalse(result.hint.contains("test-secret"))
        }
        assertEquals(7, server.requestCount)
    }

    @Test fun malformedEmptyOrOversizedResponsesLeaveManualEntryAvailable() = runBlocking {
        val client = discovery()
        for (body in listOf("{", """{"data":[]}""", """{"error":"private","data":[{"id":"a"}]}""",
            "$payload extra", """{"data":"bad"}""")) {
            server.enqueue(MockResponse().setBody(body))
            val reply = client.fetch(endpoint, "")
            assertTrue(reply.ids.isEmpty())
            assertTrue(reply.hint.contains("model ID"))
        }
        server.enqueue(MockResponse().setChunkedBody(payload + " ".repeat(1_048_576), 8192))
        assertTrue(client.fetch(endpoint, "").hint.contains("large"))
    }

    @Test fun timeoutAndCancellationTerminateTheLookup() = runBlocking {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        assertTrue(discovery(250).fetch(endpoint, "").hint.contains("timed out"))
        assertNotNull(server.takeRequest(2, TimeUnit.SECONDS))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        val job = launch(Dispatchers.Default) { discovery().fetch(endpoint, "") }
        assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        withTimeout(2_000) { job.cancelAndJoin() }
        assertTrue(job.isCancelled)
    }
}
