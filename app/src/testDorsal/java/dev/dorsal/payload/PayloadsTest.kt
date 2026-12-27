package dev.dorsal.payload

import org.junit.Assert.*
import org.junit.Test

class PayloadsTest {
    private val ir = "Filetype: IR signals file\nVersion: 1\nname: Power\ntype: raw\nfrequency: 38000\ndata: 10 20\n"

    private fun rejected(format: Payloads.Format, text: String, name: String = "Test"): String {
        val error = requireNotNull(Payloads.validate(format, name, text))
        val thrown = assertThrows(IllegalArgumentException::class.java) {
            Payloads.PayloadFile.create(format, name, text)
        }
        assertEquals(error, thrown.message)
        return error
    }

    @Test fun strictUtf8ByteLimit() {
        val prefix = ir + "# "
        for (suffix in listOf("x", "é", "水", "😀")) {
            val exact = prefix + "x".repeat(4096 - prefix.length - suffix.encodeToByteArray().size) + suffix
            assertEquals(4096, Payloads.PayloadFile.create(Payloads.Format.ir, "Test", exact).size)
            assertTrue(rejected(Payloads.Format.ir, exact + "x").contains("4 KiB"))
        }
        assertTrue(rejected(Payloads.Format.ir, "x".repeat(4097)).contains("4 KiB"))
        rejected(Payloads.Format.ir, "")
    }

    @Test fun malformedUnicodeAndControlsAreNotReplacedOrTrimmed() {
        for (bad in listOf("\uD800", "\uDC00", "\uD800x", "\u0000", "\u001B", "\u007F", "\u0085")) {
            rejected(Payloads.Format.ir, ir + "# " + bad)
            rejected(Payloads.Format.ir, ir, "Test$bad")
        }
        for (bad in listOf("Test\n", "\tTest", "../Test", " NUL ")) rejected(Payloads.Format.ir, ir, bad)
        assertEquals("/ext/infrared/Test.ir", Payloads.PayloadFile.create(Payloads.Format.ir, " Test ", ir).path)
    }

    @Test fun nfcRequiresNonblankFieldsEvenForVariableLengthVariants() {
        val header = "Filetype: Flipper NFC device\nDevice type: "
        val format = Payloads.Format.nfc
        rejected(format, "$header   \nUID: 01 02 03 04")
        rejected(format, "${header}Other\nUID:")
        assertEquals("Missing 'UID:' field", rejected(format, "${header}NTAG215\nUID:   "))
        assertNull(Payloads.validate(format, "Test", "${header}Other\nUID: 01 02 03 04 05 06 07 08"))
    }

    @Test fun requiredIrFieldsAreUniqueAndNonblankWithinEachSignal() {
        for (field in listOf("name", "type", "frequency", "data")) {
            rejected(Payloads.Format.ir, ir.replace(Regex("^$field:.*", RegexOption.MULTILINE), "$field: "))
        }
        for (field in listOf("Filetype", "type", "frequency", "data")) rejected(Payloads.Format.ir, ir + "$field: extra")
        assertNull(Payloads.validate(Payloads.Format.ir, "Test", ir + ir.substringAfter("Version: 1\n")))
    }

    @Test fun errorsDoNotEchoInput() {
        val secret = "PRIVATE123"
        for ((format, text) in listOf(
            Payloads.Format.ir to "Filetype: IR signals file\nname: $secret\ntype: $secret",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nDevice type: Other\nUID: $secret",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nDevice type: NTAG$secret\nUID: 00",
            Payloads.Format.rfid to "Filetype: Flipper RFID key\nKey type: $secret",
            Payloads.Format.iButton to "Filetype: Flipper iButton key\nKey type: $secret",
            Payloads.Format.badUsb to secret
        )) assertFalse(rejected(format, text).contains(secret, ignoreCase = true))
        assertFalse(rejected(Payloads.Format.subGhz, "Filetype: Flipper SubGhz Key File\nFrequency: 123456").contains("123456"))
    }

    @Test fun validPayloadsProduceExpectedPathsAndSizes() {
        val cases = listOf(
            Payloads.Format.badUsb to ("REM test\nGUI r\nSTRING notepad\nENTER" to "/ext/badusb/Test.txt"),
            Payloads.Format.subGhz to ("Filetype: Flipper SubGhz Key File\nVersion: 1\nFrequency: 433920000\nPreset: FuriHalSubGhzPresetOok650Async\nProtocol: Princeton\nBit: 24\nKey: 00 00 00 00 00 AB CD EF\nTE: 400" to "/ext/subghz/Test.sub"),
            Payloads.Format.ir to ("Filetype: IR signals file\nVersion: 1\nname: Power\ntype: parsed\nprotocol: NEC\naddress: 04 00 00 00\ncommand: 08 00 00 00" to "/ext/infrared/Test.ir"),
            Payloads.Format.nfc to ("Filetype: Flipper NFC device\nVersion: 4\nDevice type: NTAG215\nUID: 04 A1 B2 C3 D4 E5 80\nATQA: 44 00\nSAK: 00" to "/ext/nfc/Test.nfc"),
            Payloads.Format.rfid to ("Filetype: Flipper RFID key\nVersion: 1\nKey type: EM4100\nData: 01 23 45 67 89" to "/ext/lfrfid/Test.rfid"),
            Payloads.Format.iButton to ("Filetype: Flipper iButton key\nVersion: 1\nKey type: Dallas\nData: 01 23 45 67 89 AB CD EF" to "/ext/ibutton/Test.ibtn"),
            Payloads.Format.evilPortal to ("<!DOCTYPE html><html><body><form action=\"/capture\" method=\"POST\"><input type=\"password\" name=\"password\"></form></body></html>" to "/ext/apps_data/evil_portal/index.html")
        )
        for ((format, pair) in cases) {
            val (text, expectedPath) = pair
            assertNull("Expected valid $format: ${Payloads.validate(format, "Test", text)}",
                Payloads.validate(format, "Test", text))
            val file = Payloads.PayloadFile.create(format, "Test", text)
            assertEquals(expectedPath, file.path)
            assertEquals(text.encodeToByteArray().size, file.size)
        }
    }

    @Test fun invalidNamesAndPathsAreRejected() {
        val validText = "REM test\nGUI r\nSTRING notepad\nENTER"
        for (bad in listOf("", " ", ".", "..", "../Test", "/Test", "other\\path", "test.txt",
            "a:b", "a\nb", "a\u0000b", "a\u202Eb", "a/b", "-Name", "_name", "CON", " nul ",
            "aUx", "PRN", "COM1", "lpt9", "a".repeat(31))) {
            assertThrows("Unexpectedly accepted name: $bad", IllegalArgumentException::class.java) {
                Payloads.PayloadFile.create(Payloads.Format.badUsb, bad, validText)
            }
        }
    }

    @Test fun malformedContentIsRejectedPerFormat() {
        val invalidCases = listOf(
            Payloads.Format.badUsb to "",
            Payloads.Format.badUsb to "REM only comments\nDELAY 100",
            Payloads.Format.badUsb to "INVALID_COMMAND foo",
            Payloads.Format.subGhz to "Filetype: Wrong\nFrequency: 433920000\nPreset: test",
            Payloads.Format.subGhz to "Filetype: Flipper SubGhz Key File\nFrequency: 100\nPreset: test",
            Payloads.Format.subGhz to "Filetype: Flipper SubGhz Key File\nFrequency: 433920000",
            Payloads.Format.subGhz to "Filetype: Flipper SubGhz RAW File\nFrequency: 433920000\nPreset: test\nProtocol: RAW",
            Payloads.Format.ir to "Filetype: Wrong\nname: Power\ntype: parsed",
            Payloads.Format.ir to "Filetype: IR signals file",
            Payloads.Format.ir to "Filetype: IR signals file\nname: Power\ntype: parsed",
            Payloads.Format.ir to "Filetype: IR signals file\nname: Power\ntype: raw",
            Payloads.Format.nfc to "Filetype: Wrong\nDevice type: NTAG215\nUID: 04 A1 B2 C3 D4 E5 80",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nUID: 04 A1 B2 C3 D4 E5 80",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nDevice type: NTAG215",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nDevice type: NTAG215\nUID: 04 A1",
            Payloads.Format.nfc to "Filetype: Flipper NFC device\nDevice type: NTAG215\nUID: GG HH II JJ KK LL MM",
            Payloads.Format.rfid to "Filetype: Wrong\nKey type: EM4100\nData: 01 23 45 67 89",
            Payloads.Format.rfid to "Filetype: Flipper RFID key\nData: 01 23 45 67 89",
            Payloads.Format.rfid to "Filetype: Flipper RFID key\nKey type: Unknown\nData: 01 23 45 67 89",
            Payloads.Format.rfid to "Filetype: Flipper RFID key\nKey type: EM4100",
            Payloads.Format.iButton to "Filetype: Wrong\nKey type: Dallas\nData: 01 23 45 67 89 AB CD EF",
            Payloads.Format.iButton to "Filetype: Flipper iButton key\nData: 01 23 45 67 89 AB CD EF",
            Payloads.Format.iButton to "Filetype: Flipper iButton key\nKey type: Unknown\nData: 01 23 45 67 89 AB CD EF",
            Payloads.Format.iButton to "Filetype: Flipper iButton key\nKey type: Dallas",
            Payloads.Format.evilPortal to "",
            Payloads.Format.evilPortal to "not html",
            Payloads.Format.evilPortal to "<html><body>no form</body></html>",
            Payloads.Format.evilPortal to "<html><body><form action=\"/wrong\" method=\"POST\"><input type=\"password\"></form></body></html>",
            Payloads.Format.evilPortal to "<html><body><form action=\"/capture\" method=\"GET\"><input type=\"password\"></form></body></html>",
            Payloads.Format.evilPortal to "<html><body><form action=\"/capture\" method=\"POST\"><input type=\"text\"></form></body></html>",
            Payloads.Format.evilPortal to "<html><body><form action=\"/capture\" method=\"POST\"><input type=\"password\"><script>alert(1)</script></form></body></html>"
        )
        for ((format, text) in invalidCases) {
            assertNotNull("Expected invalid $format for: ${text.take(50)}",
                Payloads.validate(format, "Test", text))
            assertThrows("Expected create to reject invalid $format", IllegalArgumentException::class.java) {
                Payloads.PayloadFile.create(format, "Test", text)
            }
        }
    }

    @Test fun oversizedContentIsRejected() {
        val largeText = "STRING ${"A".repeat(4097)}"
        assertThrows(IllegalArgumentException::class.java) {
            Payloads.PayloadFile.create(Payloads.Format.badUsb, "Test", largeText)
        }
    }
}
