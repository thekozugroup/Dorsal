package dev.dorsal.agent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import dev.dorsal.question
import org.junit.Assert.*
import org.junit.Test

class PhoneAgentTest {
    private val agent = PhoneAgent()
    private val local = AgentSettings()

    @Test fun repeatedMenuSelectionsShareSummaryAndUseTheSameExceptionHandlingAsChat() = runBlocking {
        val calls = mutableListOf<Task>()
        val selected = listOf(Task.SUMMARY, Task.BATTERY, Task.SUMMARY, Task.POWER)
        val result = agent.runSelected(selected) { task ->
            calls += task
            if (task == Task.POWER) error("sensitive")
            "one summary"
        }
        assertEquals(listOf(Task.SUMMARY, Task.POWER), calls)
        assertEquals("one summary\n\nPower details unavailable. Check the connection and try again.", result)
    }

    @Test fun everyDisplayedNameAndExampleRunsExactlyItsOwnTask() = runBlocking {
        for (task in Task.entries) {
            for (text in listOf(task.title, task.question)) {
                val calls = mutableListOf<Task>()
                agent.ask(text, local) { calls += it; it.title }
                assertEquals(text, listOf(task), calls)
            }
        }
    }

    @Test fun currentAsAnAdjectiveDoesNotAddAnExtraBluetoothRead() = runBlocking {
        val samples = mapOf(
            "Current time?" to Task.CLOCK,
            "What is my current firmware?" to Task.FIRMWARE,
            "Is my firmware current?" to Task.FIRMWARE,
            "Current battery percentage?" to Task.BATTERY,
            "How much is my current storage?" to Task.STORAGE,
            "What is my charging current?" to Task.POWER,
            "Check the battery current" to Task.POWER,
            "How many milliamps?" to Task.POWER,
            "Show the power details" to Task.POWER,
            "Show the current draw" to Task.POWER,
            "Current?" to Task.POWER,
            "Voltage and current" to Task.POWER
        )
        for ((text, expected) in samples)
            assertEquals(text, expected.name, agent.ask(text, local) { it.name })
        assertEquals("STORAGE\n\nPOWER", agent.ask("Show available space and current?", local) { it.name })
    }

    @Test fun offlineUnderstandsDeviceQuestionsWithoutCredentials() = runBlocking {
        val samples = mapOf(
            "How’s my Flipper?" to Task.SUMMARY,
            "Check my device" to Task.SUMMARY,
            "Run diagnostics" to Task.SUMMARY,
            "Is it charging?" to Task.BATTERY,
            "Battery status" to Task.BATTERY,
            "How much room is left on my microSD?" to Task.STORAGE,
            "Which firmware version do I have?" to Task.FIRMWARE,
            "What is my firmware build date?" to Task.FIRMWARE,
            "Build-date" to Task.FIRMWARE,
            "What time does my Flipper show?" to Task.CLOCK,
            "Is the clock in sync?" to Task.CLOCK,
            "Am I still connected?" to Task.LINK,
            "Bluetooth response time" to Task.LINK
        )
        samples.forEach { (question, expected) ->
            assertEquals(question, expected.name, agent.ask(question, local) { it.name })
        }
    }

    @Test fun eachTaskIsEitherACheckOrAnExplicitCommand() {
        val checks = listOf(Task.SUMMARY, Task.BATTERY, Task.STORAGE, Task.FIRMWARE, Task.CLOCK, Task.LINK,
            Task.POWER, Task.HARDWARE, Task.STATUS, Task.COMPATIBILITY)
        assertEquals(checks, Task.checks)
        assertEquals(checks, Task.entries.filter { it.isCheck })
        assertEquals(listOf(Task.FIND_PHONE, Task.FIND_FLIPPER, Task.SAVE_REPORT, Task.SYNC_CLOCK), Task.entries.filterNot { it.isCheck })
    }

    @Test fun explicitLocalShortcutsRunExactlyOnce() = runBlocking {
        val commands = mapOf(
            "Find my phone" to Task.FIND_PHONE,
            "  Could you PLEASE find   the phone? " to Task.FIND_PHONE,
            "Find my Flipper" to Task.FIND_FLIPPER,
            "Find the Flipper Zero!" to Task.FIND_FLIPPER,
            "Sync the clock" to Task.SYNC_CLOCK,
            "Save a report" to Task.SAVE_REPORT,
            "Sync Flipper time" to Task.SYNC_CLOCK,
            "Please sync my Flipper’s clock with my phone." to Task.SYNC_CLOCK
        )
        for ((text, task) in commands) {
            val seen = mutableListOf<Task>()
            assertEquals(text, task.title, agent.ask(text, local) { seen += it; it.title })
            assertEquals(text, listOf(task), seen)
        }
    }

    @Test fun negatedQuotedAndCompoundPhrasesCannotInvokeUtilities() = runBlocking {
        for (text in listOf(
            "Don't sync", "Do not sync the clock", "Is the clock in sync?",
            "How do I sync Flipper time?", "Find my phone and check my battery",
            "Don’t find my Flipper", "Say 'Find my phone'", "Find phone unless it is muted",
            "Please don't sync the time", "Sync the clock twice", "Sync clock? No."
        )) {
            val seen = mutableListOf<Task>()
            agent.ask(text, local) { seen += it; it.title }
            assertTrue(text, seen.all { it.isCheck })
            assertNull(text, localShortcut(text))
        }
    }

    @Test fun aFailedUtilityIsNeverReplayed() = runBlocking {
        val seen = mutableListOf<Task>()
        val answer = agent.ask("Sync clock", local) { seen += it; error("untrusted details") }
        assertEquals(listOf(Task.SYNC_CLOCK), seen)
        assertFalse(answer.contains("untrusted details"))
        assertTrue(answer.contains("Couldn’t confirm"))
    }

    @Test fun compoundQuestionRunsSeriallyAndOncePerCheck() = runBlocking {
        val events = mutableListOf<String>()
        val result = agent.ask("Battery, battery and SD card space?", local) {
            events += "start $it"
            yield()
            events += "end $it"
            " ${it.title} "
        }
        assertEquals(listOf("start BATTERY", "end BATTERY", "start STORAGE", "end STORAGE"), events)
        assertEquals("Battery\n\nStorage", result)
    }

    @Test fun blankUnknownAndExcessiveInputDoNotRunChecks() = runBlocking {
        listOf("   ", "What can you do?", "outdated links", "RSSI?", "Signal strength", "battery ".repeat(200)).forEach {
            assertTrue(agent.ask(it, local) { error("Unexpected check") }.let { reply ->
                reply.startsWith("Ask about") || reply.startsWith("Please shorten")
            })
        }
    }

    @Test fun failedReadDoesNotHideGoodResultsOrExposeExceptions() = runBlocking {
        val reply = agent.ask("Battery and storage", local) {
            if (it == Task.BATTERY) error("internal details")
            "8 GB free"
        }
        assertTrue(reply.startsWith("Battery unavailable"))
        assertTrue(reply.endsWith("8 GB free"))
        assertFalse(reply.contains("internal details"))
    }

    @Test fun cancellationStopsRemainingChecks() = runBlocking {
        val seen = mutableListOf<Task>()
        try {
            agent.ask("Battery and storage", local) {
                seen += it
                throw CancellationException("Disconnect")
            }
            fail("Cancellation must propagate")
        } catch (_: CancellationException) {
            assertEquals(listOf(Task.BATTERY), seen)
        }
    }
}
