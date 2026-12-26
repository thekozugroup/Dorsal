package dev.dorsal.agent

import dev.dorsal.ForgeDraft
import dev.dorsal.TvProfile
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.net.ConnectException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/** Real TLS on loopback. Short names and addresses never leave this test. */
class PrivateEndpointTest {
    private val server = MockWebServer()
    private val loopback = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val resolver = object : Dns {
        override fun lookup(hostname: String) = listOf(loopback)
    }
    private val plain = OkHttpClient.Builder().proxy(Proxy.NO_PROXY).dns(resolver).build()
    private val address get() = "https://studio-box:" + server.port + "/v1/chat/completions"
    private val key = "not-a-real-secret"
    private val catalog = """{"data":[{"id":"small-model"}]}"""

    private fun start(subject: String = "studio-box", expired: Boolean = false): HeldCertificate {
        val cert = HeldCertificate.Builder().commonName(subject).addSubjectAlternativeName(subject)
            .apply { if (expired) validityInterval(100_000L, 200_000L) }.build()
        val tls = HandshakeCertificates.Builder().heldCertificate(cert).build()
        server.useHttps(tls.sslSocketFactory(), false)
        server.start(loopback, 0)
        return cert
    }

    private fun trusted(leaf: HeldCertificate): OkHttpClient {
        val tls = HandshakeCertificates.Builder().addTrustedCertificate(leaf.certificate).build()
        return plain.newBuilder().sslSocketFactory(tls.sslSocketFactory(), tls.trustManager).build()
    }

    @After fun stop() { server.shutdown() }

    @Test fun privateNamesAndTailnetRangesAreRecognizedWithoutResolvingAnyNames() {
        for (host in listOf("studio-box", "rack1.a-network.ts.net", "100.64.0.1", "100.127.255.254",
            "[fd7a:115c:a1e0::4]")) assertTrue(host, ("https://" + host).toHttpUrl().isPrivateEndpoint)
        for (host in listOf("ts.net", "studio.ts.net.example", "100.63.0.1", "100.128.0.1", "100.70.0.1.test",
            "api.openai.com", "localhost", "127.0.0.1", "[fd7a:115c:a1ef::4]", "123"))
            assertFalse(host, ("https://" + host).toHttpUrl().isPrivateEndpoint)
    }

    @Test fun vpnLookupExpandsAShortNameAndPreservesHttpsHostAndAuth() = runBlocking {
        // The Host header is replaced by :authority on HTTP/2.
        server.protocols = listOf(okhttp3.Protocol.HTTP_1_1)
        val leaf = start()
        val calls = mutableListOf<String>()
        val network = PrivateNetwork {
            VpnRoute(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    calls += hostname
                    if (hostname != "studio-box.testnet.ts.net") throw UnknownHostException()
                    return listOf(loopback)
                }
            }, SocketFactory.getDefault(), "corp.invalid testnet.ts.net.")
        }
        server.enqueue(MockResponse().setBody(catalog))
        val list = ModelDiscovery(trusted(leaf), network).fetch(address, "")
        assertEquals(list.hint, listOf("small-model"), list.ids)
        assertNull(list.certificate)
        assertEquals(listOf("studio-box", "studio-box.testnet.ts.net"), calls)
        val request = server.takeRequest()
        assertEquals("/v1/models", request.path)
        assertEquals("studio-box:" + server.port, request.getHeader("Host"))
        assertNull(request.getHeader("Authorization"))
        assertEquals("application/json", request.getHeader("Accept"))
    }

    @Test fun httpDiscoveryAndChatRequireVpnAndKeepTheSameOrigin() = runBlocking {
        server.start(loopback, 0)
        val base = "http://studio-box/v1"
        val vpn = PrivateNetwork { VpnRoute(resolver, SocketFactory.getDefault(), null) }
        assertTrue(ModelDiscovery(plain).fetch(base, key).hint.orEmpty().contains("Tailscale"))
        assertTrue(ModelDiscovery(plain, vpn).fetch(base, key).ids.isEmpty()) // non-tailnet DNS
        assertEquals(0, server.requestCount)

        val tail = InetAddress.getByName("100.70.1.2")
        val route = VpnRoute(object : Dns {
            override fun lookup(hostname: String) = if (hostname == "studio-box.lab.ts.net")
                listOf(loopback, tail) else emptyList()
        }, SocketFactory.getDefault(), "lab.ts.net")
        val network = PrivateNetwork { route }
        val routed = base.toHttpUrl().route(network).client(plain, null)
        assertEquals(listOf(tail), routed.dns.lookup("studio-box"))
        // Redirect only the fixture transport; verify both original requests first.
        val origins = mutableListOf<String>()
        val client = plain.newBuilder().addInterceptor { chain ->
            val req = chain.request()
            origins += req.url.toString().substringBefore("/v1")
            chain.proceed(req.newBuilder().url("http://127.0.0.1:${server.port}${req.url.encodedPath}").build())
        }.build()
        val fixture = PrivateNetwork { VpnRoute(object : Dns {
            override fun lookup(hostname: String) = error("Expected numeric fixture URL")
        }, SocketFactory.getDefault(), null) }
        server.enqueue(MockResponse().setBody(catalog))
        val models = ModelDiscovery(client, fixture).fetch(base, "")
        assertEquals(listOf("small-model"), models.ids)
        val lookup = server.takeRequest()
        assertEquals("/v1/models", lookup.path)
        assertNull(lookup.getHeader("Authorization"))
        server.enqueue(MockResponse().setBody("""{"choices":[{"finish_reason":"tool_calls","message":{"role":"assistant","tool_calls":[{"id":"one","type":"function","function":{"name":"battery","arguments":"{}"}}]}}]}"""))
        val settings = AgentSettings(Provider.CUSTOM, models.ids.single(), key, base)
        assertEquals(listOf(Task.BATTERY), RemotePlanner(client, fixture).select("Battery?", settings))
        val chat = server.takeRequest()
        assertEquals("/v1/chat/completions", chat.path)
        assertEquals("Bearer $key", chat.getHeader("Authorization"))
        assertEquals(List(2) { "http://studio-box" }, origins)
    }

    @Test fun onlyUniqueVpnSearchSuffixCanSupplyASuggestion() {
        val url = "https://local-box/v1".toHttpUrl()
        for (domains in listOf(null, "example.com", "ts.net", "fake.ts.net.bad", "peer.vpn.ts.net",
            "a.ts.net, b.ts.net", "a.ts.net:555", "a.ts.net/secret", ".ts.net")) {
            val route = url.route { VpnRoute(resolver, SocketFactory.getDefault(), domains) }
            assertNull(domains, route.suggestedHost)
        }
        assertEquals("local-box.lab.ts.net",
            url.route { VpnRoute(resolver, SocketFactory.getDefault(), "lab.ts.net lab.ts.net.") }.suggestedHost)
        for (external in listOf("https://gateway.test", "https://api.openai.com", "http://127.0.0.1")) {
            assertNull(external.toHttpUrl().route { error("No VPN lookup") }.suggestedHost)
        }
    }

    @Test fun coldPrivateModelsCanTakeLongerWithoutIncreasingTheConnectTimeout() {
        val base = plain.newBuilder().callTimeout(12, TimeUnit.SECONDS).build()
        for (name in listOf("https://studio-box", "https://studio-box.lab.ts.net", "https://100.79.1.1",
            "https://localhost", "http://127.0.0.1")) {
            val route = name.toHttpUrl().route(null)
            val catalog = route.client(base, null)
            val inference = route.client(base, null, inference = true)
            assertEquals(base.connectTimeoutMillis, catalog.connectTimeoutMillis)
            assertEquals(base.connectTimeoutMillis, inference.connectTimeoutMillis)
            assertEquals(25_000, catalog.readTimeoutMillis)
            assertEquals(30_000, catalog.callTimeoutMillis)
            assertEquals(60_000, inference.readTimeoutMillis)
            assertEquals(65_000, inference.callTimeoutMillis)
        }
        val public = "https://gateway.example.com".toHttpUrl().route(null)
        assertSame(base, public.client(base, null))
        assertSame(base, public.client(base, null, inference = true))
    }

    @Test fun reviewOfAnUntrustedLeafIsCredentialFreeAndDoesNotTrustItAutomatically() = runBlocking {
        val leaf = start()
        val discovery = ModelDiscovery(plain)
        repeat(2) {
            val failure = discovery.fetch(address, key)
            assertTrue(failure.hint, failure.hint.contains("certificate"))
            assertFalse(failure.hint.contains(key))
            val pin = requireNotNull(failure.certificate)
            assertEquals(address, pin.url)
            assertEquals(64, pin.sha256.length)
            assertEquals(4, pin.display.lines().size)
            assertFalse(pin.toString().contains(address))
            assertFalse(pin.toString().contains(pin.sha256))
        }
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(catalog))
        assertEquals(listOf("small-model"), ModelDiscovery(trusted(leaf)).fetch(address, key).ids)
        assertEquals("Bearer " + key, server.takeRequest(3, TimeUnit.SECONDS)?.getHeader("Authorization"))
    }

    @Test fun confirmedCertificateWorksForDiscoveryChatAndForgeOnlyOnThatEndpoint() = runBlocking {
        start("private-gateway")
        val discovery = ModelDiscovery(plain)
        val pin = requireNotNull(discovery.fetch(address, key).certificate)
        val accepted = AgentSettings(Provider.CUSTOM, "small-model", key, address, pin)
        val planner = RemotePlanner(plain)
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(catalog))
        fun tool(name: String, args: String) {
            val call = JSONObject().put("id", "one").put("type", "function").put("function",
                JSONObject().put("name", name).put("arguments", args))
            val choice = JSONObject().put("finish_reason", "tool_calls").put("message",
                JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(call)))
            server.enqueue(MockResponse().setBody(JSONObject().put("choices", JSONArray().put(choice)).toString()))
        }
        tool("battery", "{}")
        val tv = ForgeDraft("Test", profile = TvProfile.LG, buttons = listOf("Power"))
        tool("make_blueprint", tv.json().toString())
        val models = discovery.fetch(address, key, pin)
        assertEquals(models.hint, listOf(accepted.model), models.ids)
        assertEquals(listOf(Task.BATTERY), planner.select("Battery level?", accepted))
        assertEquals(tv, planner.blueprint("Make an LG TV remote with Power", accepted))
        assertEquals(3, server.requestCount)
        repeat(3) { index ->
            val req = server.takeRequest()
            assertEquals(if (index == 0) "/v1/models" else "/v1/chat/completions", req.path)
            assertEquals(if (index == 0) "GET" else "POST", req.method)
            assertEquals("Bearer " + key, req.getHeader("Authorization"))
        }
        for (wrong in listOf(address.replace("studio-box", "other"), address.replace("/v1", "/v2"),
            address.replace("studio-box", "example.test"), address.replace(":" + server.port, ":9001"))) {
            assertTrue(discovery.fetch(wrong, key, pin).ids.isEmpty())
            assertTrue(runCatching { planner.select("test", accepted.copy(endpoint = wrong)) }
                .exceptionOrNull() is PlanningFailure)
        }
        assertEquals(3, server.requestCount)
    }

    @Test fun changedLeafCannotReceiveAnyRequestsUntilTheUserReviewsAgain() = runBlocking {
        val leaf = start()
        val old = ServerCertificate(address, "a".repeat(64))
        // A platform-valid replacement is still a different certificate.
        val response = ModelDiscovery(trusted(leaf)).fetch(address, key, old)
        assertTrue(response.hint, response.hint.contains("certificate changed"))
        assertNull(response.certificate)
        assertEquals(0, server.requestCount)
    }

    @Test fun expiredCertificatesAreNeverOfferedForTrust() = runBlocking {
        start(expired = true)
        val reply = ModelDiscovery(plain).fetch(address, key)
        assertTrue(reply.ids.isEmpty())
        assertNull(reply.certificate)
        assertEquals(0, server.requestCount)
    }

    @Test fun httpsOnThePhoneCanVerifyItsOwnLeafWithoutConsultingTheVpn() = runBlocking {
        start("local-inference")
        val local = address.replace("studio-box", "127.0.0.1")
        val client = ModelDiscovery(plain) { error("Do not use the VPN for loopback") }
        val pin = requireNotNull(client.fetch(local, "").certificate)
        assertFalse(pin.matches(local.replace("https://", "http://").toHttpUrl()))
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(catalog))
        assertEquals(listOf("small-model"), client.fetch(local, "", pin).ids)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun publicAndPresetHostsNeverGetPrivateCertificateReview() = runBlocking {
        start("server.test")
        val publicServer = address.replace("studio-box", "server.test")
        val result = ModelDiscovery(plain).fetch(publicServer, key)
        assertNull(result.certificate)
        assertNull(result.suggestedHost)
        assertTrue(result.hint.contains("certificate"))
        assertEquals(0, server.requestCount)
    }

    @Test fun wrongTlsNameOffersVpnSuffixWithoutForwardingCredentials() = runBlocking {
        val leaf = start("studio-box.lab.ts.net")
        val network = PrivateNetwork { VpnRoute(resolver, SocketFactory.getDefault(), "lab.ts.net") }
        val client = ModelDiscovery(trusted(leaf), network)
        val reply = client.fetch(address, key)
        assertTrue(reply.hint, reply.hint.contains(".ts.net"))
        assertEquals("studio-box.lab.ts.net", reply.suggestedHost)
        assertEquals(0, server.requestCount)
        server.enqueue(MockResponse().setBody(catalog))
        val full = address.replace("studio-box", requireNotNull(reply.suggestedHost))
        assertEquals(listOf("small-model"), client.fetch(full, "").ids)
        assertNull(server.takeRequest().getHeader("Authorization"))
    }

    @Test fun interruptedVpnDnsIsReportedEvenWhenAndroidThrowsOnTheWorker() = runBlocking {
        val service = "https://studio-box:8080/v1"
        for (error in listOf(SecurityException(key), NullPointerException(key), IllegalStateException(key))) {
            for (fallback in listOf(false, true)) {
                val network = PrivateNetwork {
                    VpnRoute(object : Dns {
                        override fun lookup(hostname: String): List<InetAddress> {
                            if (fallback && hostname == "studio-box") throw UnknownHostException()
                            throw error
                        }
                    }, SocketFactory.getDefault(), "lab.ts.net")
                }
                val result = ModelDiscovery(plain, network).fetch(service, "")
                assertTrue(result.hint, result.hint.contains("Tailscale"))
                assertFalse(result.hint.contains(key))
                assertNull(result.certificate)
                assertTrue(result.ids.isEmpty())
            }
        }
        val unavailable = PrivateNetwork { throw IllegalStateException(key) }
        val result = ModelDiscovery(plain, unavailable).fetch(service, "")
        assertFalse(result.hint.contains(key))
        assertTrue(result.hint.contains("Tailscale"))
        val profile = AgentSettings(Provider.CUSTOM, "small-model", endpoint = service)
        assertTrue(runCatching { RemotePlanner(plain, unavailable).select("Check the clock", profile) }
            .exceptionOrNull() is PlanningFailure)
    }

    @Test fun networkHintsSeparateNameCertificatePortAndSchemeAndDropServerDetails() {
        val cases = mapOf(UnknownHostException(key) to "MagicDNS", ConnectException(key) to "port",
            SSLException(key) to "HTTPS", SSLPeerUnverifiedException(key) to "certificate")
        for ((error, expected) in cases) {
            val msg = error.endpointHint(privateHost = true, pinned = false)
            assertTrue(msg, msg.contains(expected))
            assertFalse(msg.contains(key))
        }
    }
}
