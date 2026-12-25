package dev.dorsal

import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.PhoneAgent
import dev.dorsal.agent.Task
import dev.dorsal.wire.Decoder
import dev.dorsal.wire.Display
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Host JVM smoke benchmark. Run the Dorsal debug unit tests filtered to this class
 * and look for "LocalTiming" in the JUnit XML. No Android, Bluetooth or network I/O.
 * Each sample times one operation. Checksums, sorting and printing are outside it.
 */
class LocalTimingTest {
    @Test fun measureLocalWork() = runBlocking {
        val agent = PhoneAgent()
        val offline = AgentSettings()
        val question = "How much battery and SD card space do I have left?"
        suspend fun route() = agent.ask(question, offline) { it.title }
        assertEquals("Battery\n\nStorage", route())
        measure("Offline routing, two checks", { it.hashCode() }) { route() }

        val tv = "Make an LG TV remote with volume and mute"
        assertEquals(3, requireNotNull(localBlueprint(tv)).buttons.size)
        measure("Forge, local TV blueprint", { it.text.hashCode() }) {
            requireNotNull(localBlueprint(tv)).compile()
        }

        // Three coalesced golden replies from WireTest. Reuse one decoder per connection.
        val input = (
            "16 08 02 ea 02 11 0a 0c 63 68 61 72 67 65 5f 6c 65 76 65 6c 12 01 30 " +
                "11 08 03 ea 01 0c 08 80 80 80 80 40 10 80 80 80 80 20 " +
                "16 08 04 a2 02 11 0a 0f 08 0c 10 03 18 2d 20 1f 28 0c 30 ea 0f 38 04"
            ).split(' ').map { it.toInt(16).toByte() }.toByteArray()
        val decoder = Decoder()
        assertEquals(64, input.size)
        assertEquals(3, decoder.feed(input).size)
        measure("Decode, three replies in 64 bytes", { replies ->
            replies.sumOf { it.id + it.kind.ordinal + it.values.hashCode() }
        }) { decoder.feed(input) }

        val labels = Task.entries.map { it.title }
        assertEquals(1024, Display.menu(labels, 0).size)
        measure("Render, one 128 x 64 menu", ByteArray::contentHashCode) { index ->
            Display.menu(labels, index % labels.size)
        }
    }

    private inline fun <T> measure(name: String, consume: (T) -> Int, work: (Int) -> T) {
        val warmup = 10_000
        val samples = LongArray(20_000)
        var checksum = 1
        repeat(warmup + samples.size) { i ->
            val start = System.nanoTime()
            val result = work(i)
            val elapsed = System.nanoTime() - start
            if (i >= warmup) samples[i - warmup] = elapsed
            checksum = 31 * checksum + consume(result)
        }
        samples.sort()
        // Nearest ranks, with a sample count divisible by 100.
        val p50 = samples[samples.size * 50 / 100 - 1]
        val p95 = samples[samples.size * 95 / 100 - 1]
        println("LocalTiming $name  warmup=$warmup n=${samples.size} p50=${p50}ns p95=${p95}ns checksum=$checksum")
    }
}
