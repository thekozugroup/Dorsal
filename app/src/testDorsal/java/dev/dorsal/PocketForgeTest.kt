package dev.dorsal

import dev.dorsal.agent.Task
import dev.dorsal.wire.Display
import dev.dorsal.wire.Key
import org.junit.Assert.*
import org.junit.Test

/** The physical menu holds an immutable, already compiled blueprint for this controls session. */
class PocketForgeTest {
    private val file = ForgeDraft("Lounge", buttons = listOf("Power", "Mute")).compile()

    private fun DisplayKeys.next() = events.tryReceive().getOrThrow()

    @Test fun lcdShowsReviewOnThePinnedFileAndSendOnlyAfterReview() {
        val menu = Pocket(listOf(Task.BATTERY), file)
        fun footer(frame: ByteArray) = frame.copyOfRange(55 * Display.WIDTH / 8, Display.SIZE)
        fun expect(text: String) {
            val expected = Display.detail("", emptyList(), hint = text)
            assertArrayEquals(footer(expected), footer(menu.frame()))
        }
        expect("↑↓ Move  OK Run  Back")
        menu.input(Key.DOWN)
        expect("↑↓   OK Review   Back")
        menu.input(Key.OK)
        expect("OK Send   Back Menu")
        menu.input(Key.BACK)
        expect("↑↓   OK Review   Back")
        menu.input(Key.DOWN)
        expect("↑↓ Move  OK Run  Back")
    }

    @Test fun guidanceTracksThePhysicalMenuReviewAndResultPages() {
        val menu = Pocket(Task.checks, file)
        assertEquals(ControlGuide.MENU, menu.guide)
        val run = menu.input(Key.OK) as Pocket.Action.Run
        menu.finish(run.tasks.map(::example))
        assertEquals(ControlGuide.PAGES, menu.guide)
        assertTrue(menu.guide.arrows)
        menu.input(Key.DOWN)
        assertEquals(ControlGuide.PAGES, menu.guide)
        menu.input(Key.BACK)
        menu.input(Key.DOWN)
        assertEquals(ControlGuide.FILE_MENU, menu.guide)
        assertTrue(menu.guide.arrows)
        menu.input(Key.OK)
        assertEquals(ControlGuide.FILE_REVIEW, menu.guide)
        assertFalse(menu.guide.arrows)
        menu.input(Key.OK)
        menu.sent(listOf("File verified"))
        assertEquals(ControlGuide.FILE_RESULT, menu.guide)
        assertFalse(menu.guide.arrows)
        menu.input(Key.BACK)
        assertEquals(ControlGuide.FILE_MENU, menu.guide)
    }

    @Test fun onlyOkReceivedAfterTheReviewFrameMayConfirm() {
        val keys = DisplayKeys(null)
        val menu = Pocket(emptyList(), file)
        // Two presses in one notification, then another during the frame transfer.
        assertTrue(keys.offer(Key.OK))
        assertTrue(keys.offer(Key.OK))
        val first = keys.next()
        assertFalse(keys.mayConfirm(first))
        assertEquals(Pocket.Action.Draw, menu.input(first.key))
        assertTrue(menu.reviewing)
        assertTrue(keys.offer(Key.OK))
        menu.frame()
        keys.reviewShown()
        repeat(2) { assertFalse(keys.mayConfirm(keys.next())) }
        assertTrue(keys.offer(Key.RIGHT))
        assertFalse(keys.mayConfirm(keys.next()))
        assertTrue(keys.offer(Key.OK))
        val fresh = keys.next()
        assertTrue(keys.mayConfirm(fresh))
        assertEquals(Pocket.Action.Deploy(file), menu.input(fresh.key))
        assertFalse(menu.reviewing)
        // The next review must advance the cutoff even for the same file.
        menu.sent(listOf("Not verified"))
        assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
        assertTrue(keys.offer(Key.OK))
        keys.reviewShown()
        assertFalse(keys.mayConfirm(keys.next()))
    }

    @Test fun pendingBackOrLeftSupersedesQueuedConfirmationButNotANewAttempt() {
        for (cancel in listOf(Key.BACK, Key.LEFT)) {
            val keys = DisplayKeys(null)
            keys.reviewShown()
            assertTrue(keys.offer(Key.OK))
            assertTrue(keys.offer(cancel))
            val abandoned = keys.next()
            assertTrue(keys.cancelled(abandoned))
            assertFalse(keys.mayConfirm(abandoned))
            assertEquals(cancel, keys.next().key)
            keys.reviewShown()
            assertTrue(keys.offer(Key.OK))
            assertTrue(keys.mayConfirm(keys.next()))
        }
    }

    @Test fun cancellationSurvivesAFullInputQueue() {
        val keys = DisplayKeys(null)
        keys.reviewShown()
        repeat(12) { assertTrue(keys.offer(Key.OK)) }
        assertFalse(keys.offer(Key.BACK))
        repeat(12) {
            val queued = keys.next()
            assertTrue(keys.cancelled(queued))
            assertFalse(keys.mayConfirm(queued))
        }
    }

    @Test fun unpinReplacementAndSavedChangesInvalidateTheDisplayedBlueprint() {
        val pinned = Blueprint("id", ForgeDraft("Lounge"))
        val keys = DisplayKeys(pinned)
        assertTrue(keys.stillPinned(pinned.copy()))
        assertFalse(keys.stillPinned(null))
        assertFalse(keys.stillPinned(pinned.copy(id = "new")))
        assertFalse(keys.stillPinned(pinned.copy(draft = pinned.draft.copy(title = "Kitchen"))))
        assertFalse(keys.stillPinned(pinned.copy(draft = pinned.draft.copy(buttons = listOf("Mute")))))
        assertFalse(DisplayKeys(null).stillPinned(null))
    }

    @Test fun fileAndPinnedChecksDoNotShiftTheOrdinaryTaskMappings() {
        val menu = Pocket(listOf(Task.BATTERY, Task.LINK, Task.SAVE_REPORT, Task.LINK), file)
        assertEquals("Pinned checks", menu.title)
        assertEquals(Pocket.Action.Run(listOf(Task.BATTERY, Task.LINK)), menu.input(Key.OK))
        assertEquals(Pocket.Action.Draw, menu.input(Key.BACK))
        assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
        assertTrue(menu.title.contains(file.name))
        for (task in Task.entries) {
            assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
            assertEquals(task.title, menu.title)
            assertEquals(Pocket.Action.Run(listOf(task)), menu.input(Key.OK))
            assertEquals(Pocket.Action.Draw, menu.input(Key.BACK))
        }
        assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
        assertEquals("Pinned checks", menu.title)
        assertEquals(Pocket.Action.Exit, menu.input(Key.BACK))
    }

    @Test fun fileAloneWrapsBackToLastTaskAndUpDownCannotChangeAnOpenReview() {
        val menu = Pocket(emptyList(), file)
        val home = menu.frame()
        assertEquals(Pocket.Action.Draw, menu.input(Key.UP))
        assertEquals(Task.entries.last().title, menu.title)
        assertEquals(Pocket.Action.Draw, menu.input(Key.DOWN))
        assertArrayEquals(home, menu.frame())
        assertEquals(Pocket.Action.Draw, menu.input(Key.RIGHT))
        val review = menu.frame()
        assertFalse(home.contentEquals(review))
        for (key in listOf(Key.UP, Key.DOWN)) {
            assertEquals(Pocket.Action.Ignore, menu.input(key))
            assertArrayEquals(review, menu.frame())
        }
        assertEquals(Pocket.Action.Draw, menu.input(Key.BACK))
        assertArrayEquals(home, menu.frame())
    }

    @Test fun backAndLeftCancelWithoutArmingTheNextPress() {
        for (back in listOf(Key.BACK, Key.LEFT)) {
            val menu = Pocket(emptyList(), file)
            assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
            assertTrue(menu.description.contains(file.folder))
            assertEquals(Pocket.Action.Draw, menu.input(back))
            assertNull(menu.detail)
            assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
            assertTrue(menu.description.contains(file.folder))
            assertEquals(Pocket.Action.Draw, menu.input(back))
            assertEquals(Pocket.Action.Exit, menu.input(Key.BACK))
        }
    }

    @Test fun rightOnlyReviewsAndFreshOkConfirmsExactlyTheReviewedFile() {
        val menu = Pocket(emptyList(), file)
        repeat(3) {
            assertEquals(Pocket.Action.Draw, menu.input(Key.RIGHT))
            assertTrue(menu.description.contains(file.path.substringBeforeLast('/')))
            assertTrue(menu.description.contains(file.name))
            assertEquals(Display.SIZE, menu.frame().size)
        }
        val action = menu.input(Key.OK)
        assertTrue(action is Pocket.Action.Deploy)
        assertSame(file, (action as Pocket.Action.Deploy).file)
    }

    @Test fun successAndFailureRequireNewReviewBeforeAnotherAttempt() {
        for (outcome in listOf("File verified", "File exists", "Not verified", "Phone busy", "Demo only")) {
            val menu = Pocket(emptyList(), file)
            assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
            menu.frame()
            assertEquals(Pocket.Action.Deploy(file), menu.input(Key.OK))
            menu.sent(listOf(outcome))
            assertTrue(menu.description.contains(outcome))
            assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
            assertTrue(menu.description.contains(file.folder))
            assertEquals(Pocket.Action.Draw, menu.input(Key.BACK))
            assertNull(menu.detail)
        }
    }

    @Test fun longestNamesShowFolderAndFullFilenameInOneReviewFrame() {
        val longest = "Living_room-123456789012345678"
        assertEquals(30, longest.length)
        for (type in ForgeType.entries) {
            val item = ForgeDraft(longest, type, content = if (type == ForgeType.REMOTE) "" else "Hello").compile()
            val menu = Pocket(emptyList(), item)
            assertTrue(menu.title.length <= Display.CHARS)
            assertEquals(Pocket.Action.Draw, menu.input(Key.OK))
            val lines = requireNotNull(menu.detail)
            assertTrue(lines.size <= Display.ROWS)
            assertTrue(lines.all { it.length <= Display.CHARS })
            assertEquals(item.folder, lines[1])
            assertEquals(item.name, lines.drop(2).joinToString(""))
            val review = menu.frame()
            assertEquals(Display.SIZE, review.size)
            assertEquals(Pocket.Action.Deploy(item), menu.input(Key.OK))
            menu.sent(listOf("File verified", item.name))
            assertFalse(review.contentEquals(menu.frame()))
            val result = requireNotNull(menu.detail)
            assertEquals(item.name, result.drop(1).joinToString(""))
            assertTrue(result.size <= Display.ROWS && result.all { it.length <= Display.CHARS })
        }
    }
}
