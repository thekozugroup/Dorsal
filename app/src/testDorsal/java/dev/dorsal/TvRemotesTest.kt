package dev.dorsal

import org.junit.Assert.*
import org.junit.Test

class TvRemotesTest {
    private val labels = listOf("Power", "Volume up", "Volume down", "Mute", "Channel up", "Channel down")
    private val fileNames = listOf("Power", "Vol_up", "Vol_dn", "Mute", "Ch_next", "Ch_prev")

    @Test fun parsesAllButtonsAgainstPublishedModelData() {
        // Source rows from the three remotes cited in docs/TV.md, in UI order.
        val references = mapOf(
            TvProfile.SAMSUNG to "Samsung32 07 02 07 0B 0F 12 10",
            TvProfile.LG to "NEC 04 08 02 03 09 00 01",
            TvProfile.SONY to "SIRC 01 15 12 13 14 10 11"
        )
        assertEquals(TvProfile.entries.toSet(), references.keys)
        for ((profile, expected) in references) {
            assertEquals(labels, profile.buttons)
            val file = profile.encode(labels)
            val records = file.split("#\n")
            assertEquals("Filetype: IR signals file\nVersion: 1\n", records.first())
            assertEquals(7, records.size)
            val fields = expected.split(' ')
            for ((index, record) in records.drop(1).withIndex()) {
                assertEquals(listOf(
                    "name: ${fileNames[index]}",
                    "type: parsed",
                    "protocol: ${fields[0]}",
                    "address: ${fields[1]} 00 00 00",
                    "command: ${fields[index + 2]} 00 00 00",
                    ""
                ), record.lines())
            }
            assertTrue(file.encodeToByteArray().size <= 700)
        }
    }

    @Test fun everyNonemptySubsetPreservesChosenOrderAndContainsNoExtras() {
        for (profile in TvProfile.entries) {
            for (mask in 1 until (1 shl labels.size)) {
                val selection = labels.indices.reversed().filter { mask and (1 shl it) != 0 }
                val file = profile.encode(selection.map(labels::get))
                val names = file.lines().filter { it.startsWith("name: ") }.map { it.removePrefix("name: ") }
                assertEquals(selection.map(fileNames::get), names)
            }
        }
    }

    @Test fun rejectsEmptyUnknownRepeatedOrEditedLabels() {
        val invalid = listOf(
            emptyList(), listOf(""), listOf("power"), listOf("Power", "Power"),
            listOf("Mute", "Other"), listOf("Power\nname: Mute"), labels + "Power"
        )
        for (profile in TvProfile.entries) for (selection in invalid) {
            assertThrows(IllegalArgumentException::class.java) { profile.encode(selection) }
        }
    }
}
