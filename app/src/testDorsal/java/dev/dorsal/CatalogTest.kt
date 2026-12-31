package dev.dorsal

import dev.dorsal.wire.Decoder
import dev.dorsal.wire.Kind
import dev.dorsal.wire.Query
import dev.dorsal.wire.Wire
import kotlinx.coroutines.CoroutineStart.UNDISPATCHED
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CatalogTest {
    private fun hex(value: String) = value.split(' ').map { it.toInt(16).toByte() }.toByteArray()

    private class Port(private val answers: List<ByteArray>) : SerialPort {
        override val chunkSize = 20
        private val incoming = Channel<Packet>(Channel.UNLIMITED)
        private var partial = byteArrayOf()
        val frames = mutableListOf<ByteArray>()
        var aborted = false
        override suspend fun start() = 1024
        val readers = mutableSetOf<Job>()
        override suspend fun next(): Packet {
            readers += currentCoroutineContext().job
            return incoming.receive()
        }
        override fun abort(reason: String) { aborted = true }

        override suspend fun send(bytes: ByteArray) {
            partial += bytes
            val size = partial[0].toInt() + 1
            if (partial.size < size) return
            assertEquals(size, partial.size)
            frames += partial
            partial = byteArrayOf()
            val response = if (frames.size == 1) byteArrayOf(4, 8, 1, 0x32, 0)
                else answers.getOrNull(frames.size - 2) ?: error("Unexpected extra command")
            incoming.send(Packet.Data(response))
        }
    }

    private fun launch(app: CatalogApp, vararg replies: ByteArray) = runBlocking {
        withTimeout(3_000L) {
            val port = Port(replies.toList())
            val rpc = RpcSession(port)
            try {
                rpc.open(this)
                val preview = rpc.proposal(NativeAction(NativeCapability.START, app))
                (preview?.let { rpc.execute(it) { true } } ?: "Unavailable") to port
            } catch (failure: java.io.IOException) {
                failure.message.orEmpty() to port
            } finally { rpc.dispose() }
        }
    }

    @Test fun onlyCompleteLocalCommandsResolveToKnownApps() {
        assertEquals(16, CatalogApp.entries.size)
        for (app in CatalogApp.entries) {
            assertEquals(app, catalogCommand("Open ${app.title}"))
            assertEquals(app, catalogCommand(" LAUNCH  ${app.title.lowercase()}! "))
            assertEquals(app, catalogCommand("Could you please open ${app.title}?"))
            assertEquals(app, catalogCommand("Launch ${app.title} please"))
            assertNull(catalogCommand("Please don't open ${app.title}"))
            assertNull(catalogCommand("Open ${app.title} and close it"))
            assertNull(catalogCommand("Don't open ${app.title}"))
            assertNull(catalogCommand("Open ${app.title} with a file"))
            assertNull(catalogCommand("Open ${app.path(0)}"))
            assertThrows(IllegalArgumentException::class.java) { app.path(app.variants) }
        }
        assertNull(catalogCommand("Open"))
        assertNull(catalogCommand("Launch ../clock"))
        assertNull(catalogCommand("Open an unknown app"))
    }

    @Test fun catalogAndBundledPathsAreFixed() {
        val paths = CatalogApp.entries.flatMap { app -> (0 until app.variants).map { app.path(it) } }
        val expected = listOf(
            "Games/snake20", "Games/snake_game", "Games/flappy_bird", "Games/tetris", "Games/doom",
            "Tools/barcode_app", "Tools/qrcode", "GPIO/gps_nmea", "GPIO/GPS/gps_nmea", "GPIO/signal_generator",
            "Media/music_player", "Media/video_player", "Infrared/ir_remote", "Infrared/infrared", "Infrared/ir_scope",
            "Sub-GHz/spectrum_analyzer", "Sub-GHz/weather_station", "Tools/clock", "Tools/nightstand",
            "Games/dice_app", "Games/multi_dice"
        ).map { "/ext/apps/$it.fap" }
        assertEquals(expected.sorted(), paths.sorted())
        assertNull(CatalogApp.IR_REMOTE.lab)
        assertEquals(15, CatalogApp.entries.count { it.lab != null })
        for (app in CatalogApp.entries) {
            if (app.lab != null) assertEquals(
                "https://lab.flipper.net/apps/" + app.path(0).substringAfterLast('/').removeSuffix(".fap"),
                app.lab
            )
        }
    }

    @Test fun checkFirstAndUseOneStartRequestWithoutAnyArguments() {
        // Generated using protoc 24.4 against Next-Flip/flipperzero-protobuf ea4f185.
        val stat = hex("0a 08 02 ca 01 05 0a 03 18 80 02")
        val metadata = Decoder().feed(stat).single()
        assertEquals(Kind.STAT, metadata.kind)
        assertEquals(mapOf("type" to "file", "size" to "256"), metadata.values)
        val (answer, port) = launch(CatalogApp.CLOCK, stat, hex("05 08 03 92 01 00"),
            hex("0a 08 04 ca 01 05 0a 03 18 80 02"), hex("05 08 05 92 01 00"), hex("04 08 06 22 00"))
        assertTrue(answer.startsWith("Opened Clock"))
        assertEquals(6, port.frames.size)
        val path = "/ext/apps/Tools/clock.fap".encodeToByteArray()
        assertArrayEquals(hex("20 08 02 c2 01 1b 0a 19") + path, port.frames[1])
        assertArrayEquals(hex("20 08 06 82 01 1b 0a 19") + path, port.frames[5])
        assertFalse(port.aborted)
    }

    @Test fun bridgeIsFixedAndSerializedWithTheExistingReader() = runBlocking {
        val path = "/ext/apps/Tools/dorsal_bridge.fap"
        assertNull(catalogCommand("Open Dorsal Bridge"))
        assertNull(catalogCommand("Launch $path"))
        assertEquals(1, DorsalBridge.variants)
        assertThrows(IllegalArgumentException::class.java) { DorsalBridge.path(1) }
        assertEquals("/ext/apps/NFC/nfc.fap", NfcApp.path(0))
        assertThrows(IllegalArgumentException::class.java) { NfcApp.path(1) }
        assertNull(catalogCommand("Open NFC"))
        val port = Port(listOf(hex("0a 08 02 ca 01 05 0a 03 18 80 02"), hex("04 08 03 22 00"), hex("04 08 04 32 00")))
        val rpc = RpcSession(port)
        try {
            rpc.open(this)
            withTimeout(3_000L) {
                val launch = async(start = UNDISPATCHED) { rpc.launchBridge() }
                val ping = async(start = UNDISPATCHED) { rpc.query(Query.PING) }
                assertTrue(launch.await())
                ping.await()
                assertEquals(1, port.readers.size)
                assertEquals(4, port.frames.size)
                assertArrayEquals(hex("28 08 02 c2 01 23 0a 21") + path.encodeToByteArray(), port.frames[1])
                assertArrayEquals(
                    hex("2d 08 03 82 01 28 0a 21") + path.encodeToByteArray() + hex("12 03 52 50 43"),
                    port.frames[2],
                )
                assertArrayEquals(Wire.query(4, Query.PING), port.frames[3])
            }
        } finally { rpc.dispose() }
    }

    @Test fun missingBridgeDoesNotLaunchOrFallBack() = runBlocking {
        val port = Port(listOf(hex("06 08 02 10 07 22 00")))
        val rpc = RpcSession(port)
        try {
            rpc.open(this)
            assertFalse(rpc.launchBridge())
            assertEquals(2, port.frames.size)
        } finally { rpc.dispose() }
    }

    @Test fun alternateMomentumPathIsCheckedBeforeLaunch() {
        val app = CatalogApp.GPS
        val (answer, port) = launch(app, hex("06 08 02 10 07 22 00"),
            hex("0a 08 03 ca 01 05 0a 03 18 80 02"), hex("05 08 04 92 01 00"),
            hex("06 08 05 10 07 22 00"), hex("0a 08 06 ca 01 05 0a 03 18 80 02"),
            hex("05 08 07 92 01 00"), hex("04 08 08 22 00"))
        assertTrue(answer.startsWith("Opened GPS"))
        assertEquals(8, port.frames.size)
        assertArrayEquals(Wire.appStat(2, app, 0), port.frames[1])
        assertArrayEquals(Wire.appStat(3, app, 1), port.frames[2])
        assertArrayEquals(Wire.appStart(8, app, 1), port.frames[7])
    }

    @Test fun missingEmptyDirectoryWrongReplyOrDeniedNeverStarts() {
        for (stat in listOf(
            "06 08 02 10 07 22 00", "07 08 02 ca 01 02 0a 00", "09 08 02 ca 01 04 0a 02 08 01",
            "04 08 02 32 00", "06 08 02 10 09 22 00", "05 08 02 fa 07 00",
            "05 08 02 ca 01 00", "08 08 02 10 07 18 01 22 00"
        )) {
            val (answer, port) = launch(CatalogApp.TETRIS, hex(stat))
            assertFalse(answer.startsWith("Opened"))
            assertEquals(2, port.frames.size)
        }
    }

    @Test fun busyOrAmbiguousLaunchNeverRetriesAnAlternate() {
        val valid = hex("0a 08 02 ca 01 05 0a 03 18 80 02")
        for (ack in listOf("06 08 06 10 11 22 00", "04 08 06 32 00", "06 08 06 18 01 22 00", "06 08 06 10 07 22 00")) {
            val (answer, port) = launch(CatalogApp.CLOCK, valid, hex("05 08 03 92 01 00"),
                hex("0a 08 04 ca 01 05 0a 03 18 80 02"), hex("05 08 05 92 01 00"), hex(ack))
            assertFalse(answer.startsWith("Opened"))
            assertEquals(6, port.frames.size)
            if ("10 11" in ack) assertTrue(answer.contains("status 17"))
        }
    }
}
