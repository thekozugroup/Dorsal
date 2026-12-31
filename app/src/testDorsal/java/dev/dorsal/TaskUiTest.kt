package dev.dorsal

import dev.dorsal.agent.TaskUiPlan
import dev.dorsal.agent.containsSensitive
import dev.dorsal.wire.Display
import dev.dorsal.wire.TaskScreen
import dev.dorsal.wire.TaskStep
import dev.dorsal.wire.TaskStepState
import org.junit.Assert.*
import org.junit.Test

class TaskUiTest {
    @Test fun guidedUiOnlyOpensForExplicitStepRequests() {
        assertTrue(wantsGuidedUi("Help orchestrating a multi-step task like scanning key fobs"))
        assertTrue(wantsGuidedUi("Walk me through saving a reader handshake"))
        assertTrue(wantsGuidedUi("Guide me through this step by step"))
        assertTrue(wantsGuidedUi("Help me scan these key fobs, save the scan, then save the handshake."))
        assertTrue(wantsGuidedUi("Help me read a card and then save it"))
        assertFalse(wantsGuidedUi("Check the battery"))
        assertFalse(wantsGuidedUi("Hello"))
        assertFalse(wantsGuidedUi("Help me check the battery"))
        assertFalse(wantsGuidedUi("Help me check the battery then storage"))
        assertFalse(wantsGuidedUi("Do not walk me through it"))
        assertFalse(wantsGuidedUi("Do not help me scan a fob, then save it"))
    }

    @Test fun taskMenuMovesAndMessageOnlyContinues() {
        val menu = TaskUiSession("Scan key fobs", TaskScreen("Key fob", choices = listOf("Scan fob", "Skip")))
        assertEquals(ControlGuide.TASK_MENU, menu.guide)
        assertEquals("Scan fob", menu.choose())
        menu.move(1)
        assertEquals("Skip", menu.choose())
        menu.move(1)
        assertEquals("Scan fob", menu.choose())
        assertTrue(menu.transcript("Skip").contains("user selected «Skip»"))

        val message = TaskUiSession("Scan key fobs", TaskScreen("Hold fob", lines = listOf("Tap the reader")))
        assertEquals(ControlGuide.TASK_MESSAGE, message.guide)
        assertEquals("Continue", message.choose())
        message.move(1)
        assertEquals("Continue", message.choose())
        assertTrue(message.frame().contentEquals(Display.taskMessage("Hold fob", listOf("Tap the reader"))))
    }

    @Test fun taskScreensRejectUnboundedOrMalformedContent() {
        assertThrows(IllegalArgumentException::class.java) { TaskScreen("") }
        assertThrows(IllegalArgumentException::class.java) { TaskScreen("Title") }
        assertThrows(IllegalArgumentException::class.java) {
            TaskScreen("Title", lines = listOf("A"), choices = listOf("B"))
        }
        assertThrows(IllegalArgumentException::class.java) { TaskScreen("T".repeat(21), lines = listOf("A")) }
        assertThrows(IllegalArgumentException::class.java) {
            TaskScreen("Title", choices = List(5) { "C$it" })
        }
    }

    @Test fun sensitiveGeneratedContentIsRejectedBeforeDisplay() {
        val screen = TaskScreen("Key fob", lines = listOf("Do not share sk-test"))
        assertTrue(TaskUiPlan.Show(screen).containsSensitive { it.contains("sk-test") })
        assertFalse(TaskUiPlan.Show(TaskScreen("Key fob", choices = listOf("Read", "Skip")))
            .containsSensitive { it.contains("sk-test") })
        assertTrue(TaskUiPlan.Finish("token sk-test").containsSensitive { it.contains("sk-test") })
    }

    @Test fun checklistShowsProgressAndOnlyContinues() {
        val steps = listOf(
            TaskStep("Scan fobs", TaskStepState.DONE),
            TaskStep("Save scan", TaskStepState.ACTIVE),
            TaskStep("Save handshake", TaskStepState.PENDING)
        )
        val checklist = TaskUiSession("Scan fobs", TaskScreen("Key fob session", steps = steps))
        assertEquals(ControlGuide.TASK_CHECKLIST, checklist.guide)
        assertEquals("Continue", checklist.choose())
        checklist.move(1)
        assertEquals("Continue", checklist.choose())
        assertTrue(checklist.frame().contentEquals(Display.taskChecklist("Key fob session", steps)))
        assertTrue(checklist.transcript("Continue").contains("[active] Save scan"))
        assertThrows(IllegalArgumentException::class.java) {
            TaskScreen("Title", lines = listOf("A"), steps = steps)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TaskScreen("Title", steps = listOf(TaskStep("A".repeat(19), TaskStepState.ACTIVE)))
        }
    }

    @Test fun guidanceIsShortAndPlainOnThePhoneAndFlipper() {
        val menu = TaskScreen("Which fob?", choices = listOf("Door card", "Key fob", "Not sure"))
        val message = TaskScreen("Hold still", lines = listOf("Tap the door reader"))
        val checklist = TaskScreen("Key fob steps", steps = listOf(TaskStep("Scan fob", TaskStepState.ACTIVE)))
        assertTrue(menu.guidance.contains("Pick an answer"))
        assertTrue(message.guidance.contains("Follow this step"))
        assertTrue(checklist.guidance.contains("Review the steps"))
        for (screen in listOf(menu, message, checklist)) {
            assertFalse(screen.guidance.contains("assistant", ignoreCase = true))
            assertFalse(screen.guidance.contains("protocol", ignoreCase = true))
        }
    }
}
