package dev.dorsal.wire

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random
import java.time.LocalDateTime

// Golden packets independently encoded with Google's CodedOutputStream and the official schema.
private fun hex(bytes: String) = bytes.split(' ').map { it.toInt(16).toByte() }.toByteArray()

class WireTest {
    private val ping = hex("05 08 80 01 32 00")
    private val device = hex("20 08 02 18 01 8a 02 19 0a 10") +
        "firmware_version".encodeToByteArray() + hex("12 05") + "1.4.0".encodeToByteArray()
    private val uid = hex("1d 08 02 8a 02 18 0a 0c") +
        "hardware_uid".encodeToByteArray() + hex("12 08") + "DEADBEEF".encodeToByteArray()
    private val power = hex("16 08 02 ea 02 11 0a 0c") +
        "charge_level".encodeToByteArray() + hex("12 01 30")

    @Test fun closedSetOfReadOnlyRequests() {
        val commands = mapOf(
            Query.PING to "04 08 01 2a 00",
            Query.DEVICE to "05 08 01 82 02 00",
            Query.POWER to "05 08 01 e2 02 00",
            Query.INTERNAL to "0c 08 01 e2 01 07 0a 05 2f 69 6e 74 2f",
            Query.EXTERNAL to "0c 08 01 e2 01 07 0a 05 2f 65 78 74 2f",
            Query.CLOCK to "05 08 01 9a 02 00",
            Query.VERSION to "05 08 01 ba 02 00",
            Query.DESKTOP to "05 08 01 92 04 00",
            Query.APP_STATUS to "05 08 01 8a 01 00",
        )
        assertEquals(Query.entries.toSet(), commands.keys)
        for ((query, bytes) in commands) assertArrayEquals(hex(bytes), Wire.query(1, query))
        assertArrayEquals(hex("08 08 ff ff ff ff 07 2a 00"), Wire.query(Int.MAX_VALUE, Query.PING))
        for (id in listOf(-1, 0)) {
            assertThrows(IllegalArgumentException::class.java) { Wire.query(id, Query.PING) }
            assertThrows(IllegalArgumentException::class.java) { Wire.start(id, ByteArray(1024)) }
            assertThrows(IllegalArgumentException::class.java) { Wire.stop(id) }
        }
    }

    @Test fun appStatusFieldDefaultsToIdleAndOnlyAcceptsBooleanValues() {
        val decoder = Decoder()
        assertEquals("false", decoder.feed(hex("05 08 01 92 01 00")).single().values["busy"])
        assertEquals("true", decoder.feed(hex("07 08 01 92 01 02 08 01")).single().values["busy"])
        assertThrows(IllegalArgumentException::class.java) { decoder.feed(hex("07 08 01 92 01 02 08 02")) }
    }

    @Test fun startForwardsKeysAndDrawDoesNotRequestAnAcknowledgement() {
        val frame = ByteArray(1024) { it.toByte() }
        assertArrayEquals(
            hex("8e 08 08 01 d2 01 88 08 0a 83 08 0a 80 08") + frame + hex("10 01"),
            Wire.start(1, frame),
        )
        assertArrayEquals(hex("87 08 b2 01 83 08 0a 80 08") + frame, Wire.draw(frame))
        assertArrayEquals(hex("05 08 01 da 01 00"), Wire.stop(1))
        for (size in listOf(0, 1023, 1025)) {
            assertThrows(IllegalArgumentException::class.java) { Wire.start(1, ByteArray(size)) }
            assertThrows(IllegalArgumentException::class.java) { Wire.draw(ByteArray(size)) }
        }
    }

    @Test fun locatorAndSyncHaveDistinctTypedMessagesAndUseTheLocalWeekday() {
        assertArrayEquals(hex("05 08 01 b2 02 00"), Wire.locate(1))
        // Thursday, with ISO weekdays counted from Monday.
        assertArrayEquals(hex("16 08 04 aa 02 11 0a 0f 08 0c 10 03 18 2d 20 1f 28 0c 30 ea 0f 38 04"),
            Wire.sync(4, LocalDateTime.of(2026, 12, 31, 12, 3, 45)))
        assertArrayEquals(hex("16 08 04 aa 02 11 0a 0f 08 00 10 00 18 00 20 1d 28 02 30 e8 0f 38 04"),
            Wire.sync(4, LocalDateTime.of(2024, 2, 29, 0, 0)))
        for (year in listOf(1999, 2100)) {
            assertThrows(IllegalArgumentException::class.java) { Wire.sync(1, LocalDateTime.of(year, 1, 1, 0, 0)) }
        }
    }

    @Test fun fragmentationAcrossEveryByteIncludingTheLengthPrefix() {
        val longFrame = hex("84 01 08 01 8a 02 7f 0a 13") +
            "firmware_build_date".encodeToByteArray() + hex("12 68") + ByteArray(104) { 88 }
        val stream = ping + longFrame + device + uid + power
        val expected = listOf(
            Reply(128, 0, false, Kind.PING),
            Reply(1, 0, false, Kind.DEVICE, mapOf("firmware_build_date" to "X".repeat(104))),
            Reply(2, 0, true, Kind.DEVICE, mapOf("firmware_version" to "1.4.0")),
            Reply(2, 0, false, Kind.DEVICE),
            Reply(2, 0, false, Kind.POWER, mapOf("charge_level" to "0")),
        )
        for (split in 0..stream.size) {
            val decoder = Decoder()
            val replies = decoder.feed(stream.copyOfRange(0, split)) +
                decoder.feed(stream.copyOfRange(split, stream.size))
            assertEquals("split at byte $split", expected, replies)
        }
        val decoder = Decoder()
        assertEquals(expected, stream.flatMap { decoder.feed(byteArrayOf(it)) })
    }

    @Test fun filtersIdentifiersAndControlCharactersFromDeviceProperties() {
        val corrupt = device.copyOf().also { it[it.lastIndex] = 10 }
        for (packet in listOf(uid, corrupt)) {
            assertTrue(Decoder().feed(packet).single().values.isEmpty())
        }
    }

    @Test fun acceptsOnlyFirmwareShapedHardwareIdentity() {
        fun property(name: String, value: String): ByteArray {
            val nested = name.length + value.length + 4
            val header = "%02x 08 02 8a 02 %02x 0a %02x".format(nested + 5, nested, name.length)
            return hex(header) + name.encodeToByteArray() +
                hex("12 ${value.length.toString(16).padStart(2, '0')}") + value.encodeToByteArray()
        }
        val uid = property("hardware_uid", "0123456789ABCDEF")
        val mac = property("radio_ble_mac", "A1B2C3D4E5F6")
        assertEquals(mapOf("hardware_uid" to "0123456789ABCDEF"), Decoder().feed(uid).single().values)
        assertEquals(mapOf("radio_ble_mac" to "A1B2C3D4E5F6"), Decoder().feed(mac).single().values)
        for (packet in listOf(
            property("hardware_uid", "0123456789abcde"),
            property("hardware_uid", "0123456789ABCDEG"),
            property("radio_ble_mac", "A1:B2:C3:D4:E5:F6"),
            property("radio_ble_mac", "A1B2C3D4E5"),
        )) assertTrue(Decoder().feed(packet).single().values.isEmpty())
    }

    @Test fun storageIs64BitAndMissingFreeSpaceMeansZero() {
        val reply = Decoder().feed(hex("11 08 03 ea 01 0c 08 80 80 80 80 40 10 80 80 80 80 20")).single()
        assertEquals(Kind.STORAGE, reply.kind)
        assertEquals(mapOf("total" to "17179869184", "free" to "8589934592"), reply.values)
        val full = Decoder().feed(hex("07 08 03 ea 01 02 08 40")).single()
        assertEquals(mapOf("total" to "64", "free" to "0"), full.values)
    }

    @Test fun preservesStorageErrorsAndOmittedVersionMajor() {
        val packets = hex("06 08 07 10 05 22 00 07 08 05 c2 02 02 10 19")
        val (error, version) = Decoder().feed(packets)
        assertEquals(Reply(7, 5, false, Kind.EMPTY), error)
        assertEquals(Reply(5, 0, false, Kind.VERSION, mapOf("major" to "0", "minor" to "25")), version)
    }

    @Test fun clockUsesTheDeviceCalendarAndSupportsOmittedMidnight() {
        val midnight = hex("10 08 04 a2 02 0b 0a 09 20 1d 28 02 30 e8 0f 38 04")
        val noon = hex("16 08 04 a2 02 11 0a 0f 08 0c 10 03 18 2d 20 1f 28 0c 30 ea 0f 38 04")
        val readings = Decoder().feed(midnight + noon)
        assertEquals(mapOf("date" to "2024-02-29", "time" to "00:00:00"), readings[0].values)
        assertEquals(mapOf("date" to "2026-12-31", "time" to "12:03:45"), readings[1].values)
        assertThrows(IllegalArgumentException::class.java) {
            Decoder().feed(midnight.also { it[9] = 30 })
        }
    }

    @Test fun buttonsUseIdZeroAndOnlyOneShortEventPerPhysicalPress() {
        val up = hex("05 ba 01 02 10 02")
        val back = hex("07 ba 01 04 08 05 10 02")
        val (first, ack, last) = Decoder().feed(up + ping + back)
        assertEquals(Key.UP, first.key)
        assertEquals(128, ack.id)
        assertEquals(Key.BACK, last.key)
        assertFalse(first.more)
        for ((code, key) in Key.entries.withIndex()) {
            val event = back.copyOf().also { it[5] = code.toByte() }
            assertEquals(key, Decoder().feed(event).single().key)
        }
        for (type in listOf(0, 1, 3, 4, 5)) {
            val event = back.copyOf().also { it[it.lastIndex] = type.toByte() }
            assertNull(Decoder().feed(event).single().key)
        }
        for (event in listOf(
            hex("03 ba 01 00"), // Omitted type = PRESS
            hex("07 ba 01 04 08 06 10 02"), // Unknown key
            hex("07 08 01 ba 01 02 10 02"), // Command reply
            hex("07 18 01 ba 01 02 10 02"), // Incomplete
            hex("07 10 05 ba 01 02 10 02"), // Error
        )) {
            assertNull(Decoder().feed(event).single().key)
        }
    }

    @Test fun unknownFieldsCanBeSkippedAndOrderDoesNotMatter() {
        val frame = hex("0c 32 00 99 01 00 00 00 00 00 00 00 00")
        assertEquals(Kind.PING, Decoder().feed(frame).single().kind)
        assertEquals(Reply(2, 0, false, Kind.PING), Decoder().feed(hex("04 32 00 08 02")).single())
        assertEquals(Kind.UNKNOWN, Decoder().feed(hex("05 08 01 fa 07 00")).single().kind)
    }

    @Test fun newSessionForgetsIncompleteLengthOrPayload() {
        val decoder = Decoder()
        for (fragment in listOf(hex("81"), device.copyOf(15))) {
            assertTrue(decoder.feed(fragment).isEmpty())
            decoder.reset()
            assertEquals(Kind.PING, decoder.feed(ping).single().kind)
        }
    }

    @Test fun rejectsInvalidFramesAndBoundsWorkPerFeed() {
        val decoder = Decoder()
        for (bad in listOf(
            hex("00"), hex("80 80"), hex("81 20"), hex("81 00"), // Length errors
            hex("01 00"), hex("01 08"), hex("02 32 7f"), // Missing field or payload
            hex("0b 08 80 80 80 80 80 80 80 80 80 01"), // Integer overflow
            hex("04 22 00 32 00"), // Conflicting content
            hex("09 08 03 ea 01 04 08 01 10 02"), // Free space > total
            hex("05 08 02 9d 01 00"), // Truncated fixed32
            ByteArray(8193),
            ByteArray(ping.size * 257) { ping[it % ping.size] },
        )) {
            assertThrows(IllegalArgumentException::class.java) { decoder.feed(bad) }
            assertEquals(Kind.PING, decoder.feed(ping).single().kind)
        }
    }

    @Test fun malformedDeviceBytesCannotEscapeAsIndexOrArithmeticErrors() {
        val random = Random(1039)
        repeat(5000) {
            val size = random.nextInt(1, 128)
            val bytes = byteArrayOf(size.toByte()) + random.nextBytes(size)
            try {
                Decoder().feed(bytes)
            } catch (_: IllegalArgumentException) {
                // This is the only failure type the transport has to handle.
            }
        }
    }
}
