package dev.dorsal

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ForgeDraftTest {
    private fun draft(prompt: String): ForgeDraft {
        assertTrue("Chat should route this prompt to Forge: $prompt", asksForForge(prompt))
        return requireNotNull(localBlueprint(prompt)) { "No local draft for $prompt" }
    }

    @Test fun editableFieldsRoundTripAndProduceConsistentFilenamesAndBytes() {
        val remote = ForgeDraft.template(ForgeType.REMOTE).copy(title = "Bedroom 2",
            profile = TvProfile.LG, buttons = listOf("Mute", "Power"))
        val qr = ForgeDraft.template(ForgeType.QR).copy(title = "Shop_link", content = "https://example.org/info")
        val note = ForgeDraft.template(ForgeType.NFC).copy(title = "Museum-1", content = "Meet at café")
        for ((item, expectedPath) in listOf(
            remote to "/ext/infrared/Bedroom 2.ir",
            qr to "/ext/qrcodes/Shop_link.qrcode",
            note to "/ext/nfc/Museum-1.nfc"
        )) {
            val restored = ForgeDraft.fromJson(JSONObject(item.json().toString()))
            assertEquals(item, restored)
            val file = restored.compile()
            assertEquals(expectedPath, file.path)
            assertEquals(expectedPath.substringAfterLast('/'), file.name)
            assertEquals(file.text.encodeToByteArray().size, file.size)
            assertTrue(file.size in 1..4096)
            assertEquals(item.compile().text, file.text)
        }
        assertEquals(TvProfile.LG.encode(listOf("Mute", "Power")), remote.compile().text)
        assertNotEquals(qr.compile().text, qr.copy(content = "Updated").compile().text)
        assertNotEquals(note.compile().text, note.copy(content = "Good morning").compile().text)
    }

    @Test fun titlesCannotChangeTheFileTypeOrDestination() {
        val accepted = "A" + "_-0123".repeat(4) + "Room2"
        assertEquals(30, accepted.length)
        assertEquals("/ext/infrared/$accepted.ir", ForgeDraft(" $accepted ").compile().path)
        for (bad in listOf("", " ", ".", "..", "../Living", "/Living", "other\\path", "test.ir",
            "a:b", "a\nb", "a\u0000b", "a\u202Eb", "a/b", "-Name", "_name", "CON", " nul ",
            "aUx", "PRN", "COM1", "lpt9", accepted + "x")) {
            assertThrows("Unexpectedly accepted: $bad", IllegalArgumentException::class.java) {
                ForgeDraft(bad).compile()
            }
        }
    }

    @Test fun emptyOrMalformedSectionsAreRejectedBeforeExport() {
        for (item in listOf(
            ForgeDraft("Empty", buttons = emptyList()),
            ForgeDraft("Repeated", buttons = listOf("Power", "Power")),
            ForgeDraft("Unknown", buttons = listOf("Power", "Other")),
            ForgeDraft.template(ForgeType.QR), ForgeDraft.template(ForgeType.NFC),
            ForgeDraft("Long", ForgeType.NFC, content = "a".repeat(129)),
            ForgeDraft("Lines", ForgeType.QR, content = "one\ntwo")
        )) {
            assertThrows(IllegalArgumentException::class.java) { item.compile() }
            assertThrows(IllegalArgumentException::class.java) { ForgeDraft.fromJson(item.json()) }
        }
    }

    @Test fun restoreRechecksSavedSectionsAndIgnoresUntrustedPathFields() {
        fun saved() = ForgeDraft("Studio").json()
        val invalid = listOf(
            saved().put("title", "folder/Studio"),
            saved().put("profile", "MISSING"),
            saved().put("type", "CUSTOM"),
            saved().put("content", "Unexpected field"),
            saved().put("type", "QR").put("content", "Still contains TV buttons"),
            saved().put("buttons", JSONArray(List(13) { "Power" })),
            saved().put("buttons", JSONArray().put(false)),
            saved().put("content", JSONObject.NULL),
            saved().apply { remove("type") }
        )
        for (data in invalid) assertTrue(data.toString(), runCatching { ForgeDraft.fromJson(data) }.isFailure)
        val draft = ForgeDraft.fromJson(saved().put("path", "/somewhere/else").put("folder", "/other"))
        assertEquals("/ext/infrared/Studio.ir", draft.compile().path)
    }

    @Test fun ordinaryQuestionsAndLaunchCommandsStayOutOfForge() {
        for (text in listOf("Battery", "How do I use Forge?", "Do not make a QR code",
            "Open QR Code", "Open IR Remote", "Forget my Flipper", "Create a report", "Launch Clock")) {
            assertFalse(text, asksForForge(text))
        }
        for (text in listOf("Forge", "Forge a TV remote", "Build a Samsung or LG TV remote",
            "Forge QR code", "Forge an NFC note", "Make an LG remote with only unlisted buttons")) {
            assertNull(text, localBlueprint(text))
        }
    }

    @Test fun tvProfilesAndNamesResolveIndependentlyOfButtonWords() {
        for (tv in TvProfile.entries) {
            val full = draft("Please forge a ${tv.label} remote")
            assertEquals(tv, full.profile)
            assertEquals(tv.buttons, full.buttons)
            assertEquals("${tv.label} TV", full.title)
        }
        val single = draft("Build a Samsung TV remote with mute called Power Room")
        assertEquals("Power Room", single.title)
        assertEquals(listOf("Mute"), single.buttons)
        val volume = draft("Make an LG remote with volume and mute")
        assertEquals(listOf("Volume up", "Volume down", "Mute"), volume.buttons)
        val channels = draft("Forge a Sony TV with CH+ and CH-")
        assertEquals(listOf("Channel up", "Channel down"), channels.buttons)
    }

    @Test fun compoundDirectionsAndClearExclusionsApplyToAllNamedButtons() {
        val tv = TvProfile.SONY
        for ((words, expected) in listOf(
            "with volume up and down" to listOf("Volume up", "Volume down"),
            "with channel up/down" to listOf("Channel up", "Channel down"),
            "with volume up only" to listOf("Volume up"),
            "without volume" to tv.buttons.filterNot { it.startsWith("Volume") },
            "without power and mute" to tv.buttons - setOf("Power", "Mute"),
            "except mute" to tv.buttons - "Mute"
        )) assertEquals(words, expected, draft("Forge a Sony remote $words").buttons)
    }

    @Test fun qrAndNfcIntentKeepsExactTextAndLinkCase() {
        for ((prompt, expected) in listOf(
            "Can you make a QR code for https://example.org/Visit?A=B" to "https://example.org/Visit?A=B",
            "Create a QR-code saying “Meet at 5”" to "Meet at 5",
            "Make a QR code that links to https://example.org/A" to "https://example.org/A",
            "Make a QR code with this link: https://example.org/B" to "https://example.org/B",
            "Make a QR code today" to "today",
            "Make QR for -12.45" to "-12.45",
            "Make a QR code for forestry" to "forestry",
            "Forge qrcode: Hello World" to "Hello World"
        )) {
            val item = draft(prompt)
            assertEquals(ForgeType.QR, item.type)
            assertEquals(expected, item.content)
            assertTrue(item.buttons.isEmpty())
        }
        val note = draft("Please create an NFC note that says \"Meet at café\"")
        assertEquals(ForgeType.NFC, note.type)
        assertEquals("Meet at café", note.content)
        assertTrue(note.buttons.isEmpty())
    }
}
