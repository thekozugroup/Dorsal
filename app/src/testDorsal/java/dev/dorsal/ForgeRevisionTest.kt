package dev.dorsal

import org.junit.Assert.*
import org.junit.Test

class ForgeRevisionTest {
    @Test fun chainedRemoteEditsKeepCustomTitleAndCanonicalOrder() {
        val original = ForgeDraft("My TV")
        val named = requireNotNull(localRevision(original, "Rename it to Den_2"))
        val subset = requireNotNull(localRevision(named, "keep only mute, channel down and POWER"))
        assertEquals(listOf("Power", "Mute", "Channel down"), subset.buttons)
        val fewer = requireNotNull(localRevision(subset, "remove power"))
        val more = requireNotNull(localRevision(fewer, "add volume up and mute"))
        assertEquals(ForgeDraft("Den_2", profile = TvProfile.LG,
            buttons = listOf("Volume up", "Mute", "Channel down")), localRevision(more, "switch to lg"))
        assertEquals(ForgeDraft("My TV"), original)
    }

    @Test fun profileSwitchOnlyRenamesTheCurrentDefault() {
        var draft = ForgeDraft("Samsung TV", buttons = listOf("Power"))
        for (profile in listOf(TvProfile.LG, TvProfile.SONY, TvProfile.SAMSUNG)) {
            draft = requireNotNull(localRevision(draft, "switch to ${profile.label}"))
            assertEquals(ForgeDraft("${profile.label} TV", profile = profile, buttons = listOf("Power")), draft)
        }
        assertEquals("Sony TV", localRevision(draft.copy(title = "Sony TV"), "switch to LG")?.title)
    }

    @Test fun distinguishCommandsFromLiteralUrlsAndEscapedText() {
        val card = ForgeDraft("Link", ForgeType.QR, content = "original")
        for (url in listOf("https://example.org/?id=1&save=true", "https://example.org/?id=1&pin=2&export=yes")) {
            assertEquals(card.copy(content = url), localRevision(card, "set text to $url"))
        }
        assertNull(localRevision(card, "rename to Den and export"))
        for (text in listOf("Hello. Then, rename to Card", "Hello! Pin it", "Hello; export.", "Hello and pin!")) {
            assertNull(text, localRevision(card, "set text to $text"))
            assertEquals(card.copy(content = text), localRevision(card, "set text: $text"))
        }
    }

    @Test fun textIsLiteralAndRenamingPreservesIt() {
        for (type in listOf(ForgeType.QR, ForgeType.NFC)) {
            val draft = ForgeDraft("Card", type, TvProfile.SONY, content = "old")
            val text = "“Café” 東京! https://Example.org/A?ID=1&x=+2#Here."
            val edited = requireNotNull(localRevision(draft, "SET $type text to $text"))
            assertEquals(draft.copy(content = text), edited)
            assertEquals(edited.copy(title = "Card-2"), localRevision(edited, "rename to Card-2"))
            assertEquals(edited, localRevision(draft, "replace text with $text"))
            assertEquals(draft.copy(content = "Stop and add Mute!"), localRevision(draft, "set text: Stop and add Mute!"))
        }
    }

    @Test fun rejectIncompleteMixedUnknownAndWrongTypeEdits() {
        val remote = ForgeDraft("Den", buttons = listOf("Power"))
        val card = ForgeDraft("Link", ForgeType.QR, content = "original")
        for (command in listOf("", "rename to  ", "please add mute", "rename to Den and remove power",
            "add mute and remove power", "keep only power, unknown", "add mute,", "remove power",
            "switch to Sony or LG", "rename to Den or rename to Kitchen", "set NFC text: Hi", "set text to   ", "replace text with hello then rename to Home")) {
            assertNull(command, localRevision(remote, command))
            assertNull(command, localRevision(card, command))
        }
        assertNull(localRevision(remote, "set text to Hello"))
        assertNull(localRevision(card, "add mute"))
    }
}
