package dev.dorsal.wire

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTest {
    private val items = listOf("Summary", "Battery", "Storage", "Firmware", "Clock", "Connection")

    private fun ByteArray.dark(x: Int, y: Int): Boolean =
        (this[y * 16 + x / 8].toInt() and (1 shl (x % 8))) != 0

    @Test fun frameUsesFlipperXbmLayoutWithDarkPixelsSet() {
        val frame = Display.detail("A", emptyList())
        assertEquals(1024, frame.size)
        // A starts at (4,1). Its top edge spans x=5..7 with the next row at x=4 and x=8.
        assertEquals(0xe0, frame[16].toInt() and 255)
        assertEquals(0x10, frame[32].toInt() and 255)
        assertEquals(0x01, frame[33].toInt() and 255)
        for (x in 0..127) {
            assertTrue(frame.dark(x, 9))
            assertTrue(frame.dark(x, 52))
        }
        assertFalse(frame.dark(127, 63))
    }

    @Test fun selectionScrollsAndBothMenuAndDetailKeepNavigationVisible() {
        for ((index, row) in listOf(0, 1, 1, 1, 2, 3).withIndex()) {
            val menu = Display.menu(items, index)
            assertEquals(1024, menu.size)
            for (r in 0..3) assertEquals(row == r, menu.dark(0, 15 + r * 10))
            assertTrue(menu.copyOfRange(55 * 16, 1024).any { it.toInt() != 0 })
        }
        val sample = Display.detail("Battery", listOf("Charge 83%"))
        val more = Display.detail("Clock", List(12) { "xyz".repeat(100) })
        assertArrayEquals(sample.copyOfRange(53 * 16, 1024), more.copyOfRange(53 * 16, 1024))
        assertTrue(sample.copyOfRange(55 * 16, 1024).any { it.toInt() != 0 })
    }

    @Test fun longValuesAreEllipsizedAndStayOutOfAdjacentRows() {
        val clipped = Display.detail("Battery", listOf("B".repeat(21)))
        val explicit = Display.detail("Battery", listOf("B".repeat(19) + "…"))
        assertArrayEquals(explicit, clipped)
        assertTrue(clipped.copyOfRange(21 * 16, 52 * 16).all { it.toInt() == 0 })
    }

    @Test fun invalidSelectionsAreRejectedBeforeRendering() {
        assertThrows(IllegalArgumentException::class.java) { Display.menu(emptyList(), 0) }
        assertThrows(IllegalArgumentException::class.java) { Display.menu(items, -1) }
        assertThrows(IllegalArgumentException::class.java) { Display.menu(items, items.size) }
    }

    @Test fun generatedTaskScreensUseFlipperRowsAndVisibleGuidance() {
        val menu = Display.taskMenu("Key fob scan", listOf("Scan fob", "Skip"), 1)
        assertEquals(1024, menu.size)
        assertTrue(menu.dark(1, 21))
        assertFalse(menu.dark(1, 11))
        assertTrue(menu.copyOfRange(55 * 16, 1024).any { it.toInt() != 0 })
        val message = Display.taskMessage("Hold fob", listOf("Tap the reader", "Keep still"))
        assertEquals(1024, message.size)
        assertTrue(message.copyOfRange(55 * 16, 1024).any { it.toInt() != 0 })
        for (x in 0..127) {
            assertTrue(menu.dark(x, 9) && menu.dark(x, 52))
            assertTrue(message.dark(x, 9) && message.dark(x, 52))
        }
    }

    @Test fun generatedTaskScreensRejectUnboundedText() {
        assertThrows(IllegalArgumentException::class.java) { Display.taskMenu("", listOf("Go"), 0) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskMenu("Title", emptyList(), 0) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskMenu("Title", listOf("Go"), 1) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskMenu("Title", listOf("G".repeat(21)), 0) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskMessage("Title", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskMessage("Title", listOf("A\nB")) }
    }

    @Test fun checklistRendersDoneActiveAndPendingRows() {
        val steps = listOf(
            TaskStep("Read fob", TaskStepState.DONE),
            TaskStep("Save scan", TaskStepState.ACTIVE),
            TaskStep("Save handshake", TaskStepState.PENDING)
        )
        val frame = Display.taskChecklist("Key fob session", steps)
        assertEquals(1024, frame.size)
        assertTrue(frame.dark(1, 21))
        assertFalse(frame.dark(1, 31))
        assertTrue(frame.copyOfRange(55 * 16, 1024).any { it.toInt() != 0 })
        assertThrows(IllegalArgumentException::class.java) { Display.taskChecklist("T", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { Display.taskChecklist("T", List(5) {
            TaskStep("S$it", TaskStepState.PENDING)
        }) }
    }

    @Test fun blankModeShowsOnlyCenteredDorsal() {
        val blank = Display.blank()
        assertEquals(1024, blank.size)
        assertFalse(blank.dark(1, 9))
        assertFalse(blank.dark(1, 52))
        assertTrue((46..81).any { x -> (28..34).any { y -> blank.dark(x, y) } })
        assertTrue((0 until 64).all { y -> (0 until 40).all { x -> !blank.dark(x, y) } })
    }
}
