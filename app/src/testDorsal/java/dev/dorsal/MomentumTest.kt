package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Decoder
import dev.dorsal.wire.Key
import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Golden PB.Main frames encoded with protoc 24.4 and Next-Flip/flipperzero-protobuf ea4f185. */
class MomentumTest {
    private fun hex(value: String) = value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    @Test fun identifyTagInGattRevisionWithoutGuessingFromGenericBranches() {
        assertEquals("Momentum mntm-012", momentumLabel("e1784e74 mntm-012 0 31-12-2025"))
        assertEquals("Momentum mntm-012", momentumLabel("e1784e74 mntm-012 0 ")) // Short ATT read.
        assertEquals("Momentum mntm-dev", momentumLabel("mntm-dev"))
        assertEquals("Momentum", momentumLabel(null, "Momentum"))
        assertEquals("Momentum local", momentumLabel("local", "Momentum"))
        for (branch in listOf("dev", "1.3.4", "mntm-", "mntm-012oops", "custom-mntm-012")) {
            assertNull(momentumLabel("12345678 $branch 0 01-01-2026"))
        }
        assertNull(momentumLabel(null))
    }

    @Test fun protobuf025IdentifiesTheInputProtocolByVersionAndNotByFirmwareBrand() {
        assertArrayEquals(hex("05 08 02 ba 02 00"), Wire.query(2, Query.VERSION))
        val version = Decoder().feed(hex("07 08 02 c2 02 02 10 19")).single().values
        assertEquals(mapOf("major" to "0", "minor" to "25"), version)
        assertTrue(supportsButtons("${version["major"]}.${version["minor"]}"))
        assertFalse(supportsButtons("mntm-012"))
        assertFalse(supportsButtons("0.21"))
    }

    @Test fun fragmentedFirmwareReportNamesMomentumOnPhoneAndDisplay() = runBlocking {
        assertArrayEquals(hex("05 08 03 82 02 00"), Wire.query(3, Query.DEVICE))
        val stream = hex("25 08 03 18 01 8a 02 1e 0a 0e") + "hardware_model".encodeToByteArray() +
            hex("12 0c") + "Flipper Zero".encodeToByteArray() +
            hex("23 08 03 18 01 8a 02 1c 0a 10") + "firmware_version".encodeToByteArray() +
            hex("12 08") + "mntm-012".encodeToByteArray() +
            hex("27 08 03 18 01 8a 02 20 0a 14") + "firmware_origin_fork".encodeToByteArray() +
            hex("12 08") + "Momentum".encodeToByteArray() +
            hex("22 08 03 8a 02 1d 0a 13") + "firmware_origin_git".encodeToByteArray() +
            hex("12 06") + "HIDDEN".encodeToByteArray()
        val decoder = Decoder()
        val replies = stream.asList().chunked(20).flatMap { decoder.feed(it.toByteArray()) }
        assertEquals(listOf(true, true, true, false), replies.map { it.more })
        val properties = replies.flatMap { it.values.toList() }.toMap()
        assertEquals("Momentum", properties["firmware_origin_fork"])
        assertFalse("firmware_origin_git" in properties)
        val result = Health(query = { assertEquals(Query.DEVICE, it); properties }).check(Task.FIRMWARE)
        assertTrue("Momentum mntm-012" in result.text)
        assertEquals("Momentum mntm-012", result.compact.first())
        assertFalse(result.text.contains("HIDDEN"))
    }

    @Test fun inputForwardingAcceptsJustOneEventPerShortPress() {
        val xbm = ByteArray(1024) { 'x'.code.toByte() }
        assertArrayEquals(
            hex("8e 08 08 04 d2 01 88 08 0a 83 08 0a 80 08") + xbm + hex("10 01"),
            Wire.start(4, xbm)
        )
        val events = hex("05 ba 01 02 08 04") + hex("07 ba 01 04 08 04 10 01") +
            hex("07 ba 01 04 08 04 10 02")
        assertEquals(listOf(Key.OK), Decoder().feed(events).mapNotNull { it.key })
        assertArrayEquals(hex("05 08 05 da 01 00"), Wire.stop(5))
    }
}
