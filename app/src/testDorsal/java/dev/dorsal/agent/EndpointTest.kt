package dev.dorsal.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointTest {
    @Test fun normalizesOnlyOriginsBasePathsAndCompleteUrls() {
        val valid = mapOf(
            "https://studio-box.lab.ts.net.:8080/v1/models" to
                "https://studio-box.lab.ts.net:8080/v1/chat/completions",
            "https://studio-box:8080/v1/chat/completion" to "https://studio-box:8080/v1/chat/completions",
            "https://studio-box:8080/v1/models/" to "https://studio-box:8080/v1/chat/completions",
            " HTTPS://EXAMPLE.TEST:443/ " to "https://example.test/v1/chat/completions",
            "https://gateway.test/v2/" to "https://gateway.test/v2/chat/completions",
            "https://gateway.test/chat/completions" to "https://gateway.test/chat/completions",
            "http://studio-box/v1" to "http://studio-box/v1/chat/completions",
            "http://studio.lab.ts.net:8080/v1/models" to "http://studio.lab.ts.net:8080/v1/chat/completions",
            "http://100.77.1.2" to "http://100.77.1.2/v1/chat/completions",
            "http://[fd7a:115c:a1e0::4]/v1" to "http://[fd7a:115c:a1e0::4]/v1/chat/completions",
            "http://127.0.0.1:8080/v1" to "http://127.0.0.1:8080/v1/chat/completions",
            "http://LOCALHOST:8000/v1/" to "http://127.0.0.1:8000/v1/chat/completions",
            "http://localhost:8000/v1/responses" to "http://127.0.0.1:8000/v1/responses",
            "https://gateway.test/v1/responses/" to "https://gateway.test/v1/responses",
            "https://gateway.test/조직/v1" to "https://gateway.test/%EC%A1%B0%EC%A7%81/v1/chat/completions",
            "https://gateway.test/%c3%a9/responses" to "https://gateway.test/%C3%A9/responses",
            "https://gateway.test/v1?api-version=2025-04-01-preview" to
                "https://gateway.test/v1/chat/completions?api-version=2025-04-01-preview",
            "https://gateway.test/tenant/api/v1/chat/completions/" to
                "https://gateway.test/tenant/api/v1/chat/completions",
            "https://[::1]:8443/" to "https://[::1]:8443/v1/chat/completions"
        )
        for ((input, output) in valid) {
            assertEquals(input, output, customUrl(input))
            assertEquals(output, customUrl(output))
        }
    }

    @Test fun onlyUnambiguousUnicodePathTextSurvivesASecondParse() {
        for (segment in listOf("%00", "%252F", "%5c", "%3f", "%23", "%41", "%20",
            "%C0%AF", "%EF%BC%8F", "%E2%80%AE", "%C3", "%FF", "a\u200bb")) {
            assertNull(segment, customUrl("https://gateway.test/$segment/v1"))
        }
    }

    @Test fun customServersCanUsePrintablePathsAndNamesWhilePresetsStayStrict() {
        for (name in listOf("/models/Qwen2.5-7B-Instruct", "./models/Llama 3+tools.gguf",
            "조직/모델", "A".repeat(160))) assertTrue(name, Provider.CUSTOM.acceptsModel(name))
        for (name in listOf("", "  ", "bad\nid", "bad\u0000id", "bad\u200bid", "bad\u202eid",
            "bad\u2028id", "A".repeat(161))) assertFalse(Provider.CUSTOM.acceptsModel(name))
        for (preset in listOf(Provider.OPENAI, Provider.OPENROUTER, Provider.DEEPSEEK)) {
            assertTrue(preset.acceptsModel(preset.defaultModel))
            assertFalse(preset.acceptsModel("invalid model"))
            assertFalse(preset.acceptsModel("/models/local"))
        }
    }

    @Test fun rejectsEmbeddedCredentialsAmbiguousPathsAndUntrustedPlaintext() {
        for (url in listOf(
            "", "example.test", "http://localhost.example.org:8000/v1", "https:", "https:///api",
            "http://localhost@other.example.test/v1", "http://localhost./v1",
            "http://127.0.0.1.example.test/v1", "http://127.0.0.1@other.example.test/v1",
            "http://192.168.1.2/v1", "https://gateway.test/api?api-version=2025&key=abc",
            "https://user:password@host.test", "https://@host.test", "https://host.test:65536",
            "https://host.test:0", "https://host.test:", "https://host.test/v1#part",
            "https://host.test/v1?key=abc", "https://host.test/v1?", "https://host.test/a b",
            "https://host.test/\nheader", "https://host.test/v1//api", "https://host.test/v1/../other",
            "https://host.test/%2e%2e/v1", "https://host.test/%2Fgateway", "https://host.test/" + "a".repeat(2048)
        )) assertNull(url, customUrl(url))
    }
}
