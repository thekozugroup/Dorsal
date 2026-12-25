package dev.dorsal

import android.nfc.NdefMessage
import android.nfc.NdefRecord
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CardFilesTest {
    @Test fun qrUsesDocumentedQrCodeSingleMessageFormat() {
        for (text in listOf("Meeting at 4 PM", "https://example.org/info?q=abc&n=2", "A".repeat(128))) {
            val output = CardFiles.qr(text)
            assertEquals("Filetype: QRCode\nVersion: 0\nMessage: $text\n", output)
        }
        assertThrows(IllegalArgumentException::class.java) { CardFiles.qr("Café") }
    }

    @Test fun bothFormatsRejectLineInjectionMalformedLinksAndOversizeData() {
        val examples = listOf("", " ", "x".repeat(129), " note", "note ", "A\rB", "A\nMessage: B",
            "A\u0000B", "A\u202EB", "A\u2028B", "\uD800", "http://example.org",
            "https://", "https:///sample", "https://me:pw@example.org", "https://example.org:99999",
            "https://example.org:0", "https://example.org:", "https://example.org/my page",
            "//example.org", "file:///tmp/data", "WIFI:S:demo;;", "javascript:void(0)", "tel:123")
        for (bad in examples) {
            assertThrows(IllegalArgumentException::class.java) { CardFiles.qr(bad) }
            assertThrows(IllegalArgumentException::class.java) { CardFiles.nfc(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) { CardFiles.nfc("é".repeat(65)) }
    }

    /** Check the file independently of the producer, then delegate record decoding to Android. */
    private fun checkFile(text: String): NdefRecord {
        val lines = CardFiles.nfc(text).trimEnd().lines()
        val fields = lines.associate { it.substringBefore(": ") to it.substringAfter(": ") }
        assertEquals(lines.size, fields.size)
        assertEquals("Flipper NFC device", fields["Filetype"])
        assertEquals("4", fields["Version"])
        assertEquals("NTAG/Ultralight", fields["Device type"])
        assertEquals("2", fields["Data format version"])
        assertEquals("NTAG213", fields["NTAG/Ultralight type"])
        assertEquals("45", fields["Pages total"])
        assertEquals("45", fields["Pages read"])
        assertEquals("04 44 4F 52 53 41 4C", fields["UID"])
        assertEquals("E1 10 12 00", fields["Page 3"])
        assertEquals(32, fields.getValue("Signature").split(" ").size)
        val pages = fields.filterKeys { it.startsWith("Page ") }
        assertEquals((0..44).map { "Page $it" }, pages.keys.toList())
        assertTrue(pages.values.all { Regex("[A-F0-9]{2}( [A-F0-9]{2}){3}").matches(it) })
        val bytes = (4..39).flatMap { pages.getValue("Page $it").split(" ") }.map { it.toInt(16) }
        assertEquals(144, bytes.size)
        // Type 2 Lock Control TLV, then NDEF TLV. All records fit in a one-byte length.
        assertEquals(listOf(1, 3, 160, 12, 52, 3), bytes.take(6))
        val end = 7 + bytes[6]
        assertEquals(0xFE, bytes[end])
        assertTrue(bytes.drop(end + 1).all { it == 0 })
        val message = NdefMessage(bytes.subList(7, end).map { it.toByte() }.toByteArray())
        return message.records.single()
    }

    @Test fun androidReadsOneTextRecordIncludingExactCapacityUtf8() {
        for (text in listOf("Hello", "반가워요", "🍊".repeat(32), "x".repeat(128))) {
            val record = checkFile(text)
            assertEquals(NdefRecord.createTextRecord("en", text), record)
            // Stock and Momentum skip exactly three bytes in the display plugin.
            assertEquals(text, record.payload.decodeToString(startIndex = 3))
            assertNull(record.toUri())
        }
    }

    @Test fun androidReadsTheWholeHttpsLinkWithoutChangingItsPath() {
        for (link in listOf("https://example.org/Case?size=4#map", "https://www.example.org/item/42")) {
            val record = checkFile(link)
            assertArrayEquals(NdefRecord.RTD_URI, record.type)
            assertEquals(link, record.toUri().toString())
        }
    }

    @Test fun contentOnlyAffectsTheDataAreaOfTheContainer() {
        fun fixedParts(value: String) = CardFiles.nfc(value).lines().filterNot {
            it.startsWith("Page ") && it.substringAfter("Page ").substringBefore(":").toInt() in 4..39
        }
        assertEquals(fixedParts("hello"), fixedParts("https://example.org/"))
    }
}
