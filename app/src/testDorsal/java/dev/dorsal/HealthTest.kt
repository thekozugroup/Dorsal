package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Query
import dev.dorsal.wire.Key
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class HealthTest {
    @Test fun secretInQuestionAndModelIsDetectedWithoutMatchingBlankKeys() {
        val saved = dev.dorsal.agent.AgentSettings(key = " sample-token ")
        assertTrue(saved.containsKeyIn("How do I use sample-token?"))
        assertTrue(saved.containsKeyIn("vendor/sample-token"))
        assertFalse(saved.containsKeyIn("How is my Flipper?"))
        assertFalse(dev.dorsal.agent.AgentSettings().containsKeyIn("Anything"))
    }

    private fun values(query: Query): Map<String, String> = when (query) {
        Query.POWER -> mapOf("charge_level" to "51", "charge_state" to "charging", "battery_health" to "90")
        Query.EXTERNAL -> mapOf("total" to "34359738368", "free" to "17179869184")
        Query.INTERNAL -> mapOf("total" to "131072", "free" to "0")
        Query.CLOCK -> mapOf("date" to "2026-01-03", "time" to "00:01:02")
        Query.DEVICE -> mapOf("hardware_model" to "Flipper Zero", "firmware_version" to "1.3.4")
        Query.PING -> emptyMap()
        Query.DESKTOP, Query.APP_STATUS -> error("Status not part of a summary")
        Query.VERSION -> error("Version check not part of a summary")
    }

    @Test fun summaryPerformsExactlySixReadsAndReportsMeasuredLatency() = runBlocking {
        val calls = mutableListOf<Query>()
        var time = 0L
        val health = Health({ calls += it; values(it) }, { LocalDateTime.of(2026, 1, 2, 23, 59, 59) },
            { time += 30_000_000; time })
        val answer = health.check(Task.SUMMARY)
        assertEquals(listOf(Query.POWER, Query.EXTERNAL, Query.INTERNAL, Query.DEVICE, Query.CLOCK, Query.PING), calls)
        for (phrase in listOf("51%", "Charging", "16 GiB", "0 B free", "1.3.4", "63 s ahead", "30 ms"))
            assertTrue("Missing $phrase", phrase in answer.text)
        assertEquals(4, answer.compact.size)
        assertTrue(answer.compact.all { it.length <= 20 })
    }

    @Test fun optionalStorageFailureDoesNotEraseInternalSpace() = runBlocking {
        val health = Health({ if (it == Query.EXTERNAL) throw DeviceStatus(5) else values(it) })
        val answer = health.check(Task.STORAGE).text
        assertTrue("SD card unavailable" in answer)
        assertTrue("128 KiB" in answer)
    }

    @Test fun compoundQuestionSharesTwoFirmwareRepliesAndRereadsThemOnRepeat() = runBlocking {
        val queries = mutableListOf<Query>()
        repeat(2) { run ->
            val reading = Health(query = {
                queries.add(it)
                when (it) {
                    Query.VERSION -> mapOf("major" to "0", "minor" to "25")
                    Query.POWER -> mapOf("charge_level" to "${50 + run}", "battery_voltage" to "${3900 + run}")
                    Query.DEVICE -> mapOf("firmware_version" to "1.3.$run", "hardware_target" to "7")
                    else -> error("Unexpected $it")
                }
            })
            assertTrue("${50 + run}%" in reading.check(Task.BATTERY).text)
            assertTrue("${3900 + run} mV" in reading.check(Task.POWER).text)
            assertTrue("1.3.$run" in reading.check(Task.FIRMWARE).text)
            assertTrue("Target F7" in reading.check(Task.HARDWARE).text)
            assertTrue("1.3.$run" in reading.check(Task.COMPATIBILITY).text)
        }
        val once = listOf(Query.POWER, Query.DEVICE, Query.VERSION)
        assertEquals(once + once, queries)
    }

    @Test fun failedAndTimeSensitiveQueriesAreNeverCached() = runBlocking {
        val queries = mutableListOf<Query>()
        val readings = Health(query = {
            queries.add(it)
            if (queries.size == 1) throw DeviceStatus(2)
            values(it)
        })
        assertTrue("unavailable" in readings.check(Task.POWER).text)
        assertTrue("51%" in readings.check(Task.BATTERY).text)
        repeat(2) { readings.check(Task.CLOCK); readings.check(Task.LINK) }
        assertEquals(listOf(Query.POWER, Query.POWER, Query.CLOCK, Query.PING, Query.CLOCK, Query.PING), queries)
    }

    @Test fun missingValuesAreNotPassedOffAsZeros() = runBlocking {
        val health = Health({ mapOf("charge_level" to "103", "free" to "-1", "total" to "0") })
        for (check in listOf(Task.BATTERY, Task.STORAGE, Task.FIRMWARE, Task.CLOCK))
            assertTrue(health.check(check).text.contains("unavailable"))
    }

    @Test fun displayRequiresSupportedVersion() {
        for (version in listOf("", "0", "null.null", "0.21", "0.22.1", "-1.1")) assertFalse(supportsButtons(version))
        for (version in listOf("0.22", "0.24", "1.0")) assertTrue(supportsButtons(version))
    }

    @Test fun syncRequiresFreshReadbackAcrossMidnight() {
        val now = LocalDateTime.of(2026, 1, 1, 0, 0, 1)
        val stamp = mapOf("date" to "2025-12-31", "time" to "23:59:59")
        assertTrue(verifyClock(stamp, now).text.contains("verified"))
        assertFalse(verifyClock(stamp, now.plusSeconds(5)).text.contains("verified"))
        assertFalse(verifyClock(emptyMap(), now).text.contains("verified"))
    }

    @Test fun physicalMenuWrapsRunsRepeatsAndExits() {
        val menu = Pocket(emptyList())
        val first = menu.frame()
        assertEquals(Pocket.Action.Draw, menu.input(Key.UP))
        assertEquals(Task.entries.last().title, menu.title)
        assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
        assertArrayEquals(first, menu.frame())
        for (task in Task.entries) {
            assertEquals(task.title, menu.title)
            assertEquals(Pocket.Action.Run(listOf(task)), menu.input(Key.OK))
            menu.finish(listOf(example(task)))
            assertEquals(1024, menu.frame().size)
            val paged = example(task).compact.size > 4
            assertEquals(if (paged) Pocket.Action.Draw else Pocket.Action.Ignore, menu.input(Key.UP))
            assertEquals(Pocket.Action.Run(listOf(task)), menu.input(Key.OK))
            assertEquals(Pocket.Action.Draw, menu.input(Key.BACK))
            menu.input(Key.DOWN)
        }
        assertEquals(Pocket.Action.Exit, menu.input(Key.BACK))
    }

    @Test fun pinnedTaskUsesOnlyPersistedChecksAndSurvivesUnknownIDs() {
        val tasks = parsePin("BATTERY,old_id,LINK,LINK,SYNC_CLOCK,FIND_PHONE")
        assertEquals(listOf(Task.BATTERY, Task.LINK), tasks)
        val menu = Pocket(tasks)
        assertEquals("Pinned checks", menu.title)
        assertEquals(Pocket.Action.Run(tasks), menu.input(Key.OK))
        menu.finish(tasks.map(::example))
        assertEquals(listOf("Battery 82%", "Ping 34 ms"), menu.detail)
        menu.input(Key.BACK)
        menu.input(Key.DOWN)
        assertEquals(Task.SUMMARY.title, menu.title)
        assertTrue(parsePin(null).isEmpty())
    }

    @Test fun additionalChecksSurviveSummaryAndCanBePagedOnTheFlipper() {
        val menu = Pocket(Task.checks + Task.SAVE_REPORT)
        val expected = listOf(Task.SUMMARY, Task.POWER, Task.HARDWARE, Task.STATUS, Task.COMPATIBILITY)
        assertEquals(Pocket.Action.Run(expected), menu.input(Key.OK))
        menu.finish(expected.map(::example))
        val first = menu.frame()
        val lines = mutableListOf<String>()
        do {
            lines.addAll(menu.detail!!)
            assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
        } while (!first.contentEquals(menu.frame()) && lines.size < 100)
        assertEquals(expected.flatMap { example(it).compact }, lines)
        assertEquals(Pocket.Action.Draw, menu.input(Key.UP))
        assertTrue(menu.detail!!.contains("Buttons supported"))
    }

    @Test fun fivePinnedTasksUseFourLineSummaryAndDescribeTheActiveSelection() {
        val menu = Pocket(Task.basic)
        assertTrue(menu.description.contains("Pinned checks selected"))
        assertEquals(Pocket.Action.Run(listOf(Task.SUMMARY)), menu.input(Key.OK))
        menu.finish(listOf(example(Task.SUMMARY)))
        assertEquals(4, menu.detail?.size)
        assertTrue(menu.description.contains("Battery"))
        menu.input(Key.BACK)
        assertFalse(menu.description.contains("Battery"))
    }
}
