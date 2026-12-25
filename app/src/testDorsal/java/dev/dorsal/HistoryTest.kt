package dev.dorsal

import android.app.Application
import androidx.core.database.sqlite.transaction
import dev.dorsal.agent.Task
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HistoryTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private var clock = 1_754_000_000_000L
    private lateinit var db: History
    private val address = "80:E1:26:12:34:56"
    private val battery = Exchange(1, "How is the battery?", "Battery 82%", listOf(Task.BATTERY))
    private val physical = Exchange(2, "Pinned checks", "SD card · 3 GiB\nClock · 11:30",
        listOf(Task.STORAGE, Task.CLOCK), fromDevice = true)

    @Before fun start() {
        app.deleteDatabase("dorsal-history.db")
        db = History(app) { clock }
    }

    @After fun finish() {
        db.close()
        app.deleteDatabase("dorsal-history.db")
    }

    private fun restart() {
        db.close()
        db = History(app) { clock }
    }

    @Test fun firstOpenPreservesExistingPinsAndRelaunchRestoresBothKindsOfTurn() {
        val prefs = Preferences(app)
        prefs.pin(listOf(Task.STORAGE))
        assertTrue(db.list().isEmpty())
        val token = db.token(address)
        db.append("trip", "Flipper Blue", battery, token)
        db.append("trip", "Flipper Blue", physical, token)
        restart()
        assertEquals(token, db.token(address.lowercase()))
        assertEquals(listOf(Task.STORAGE), Preferences(app).pinned())
        assertEquals(listOf(battery, physical), db.load("trip"))
        assertEquals(ChatSummary("trip", battery.prompt, "SD card · 3 GiB Clock · 11:30", "Flipper Blue",
            token, clock, 2), db.list().single())
    }

    @Test fun activityOrderSurvivesClockChangesAndDuplicateWritesDoNotMoveAThread() {
        db.append("first", "Blue", battery)
        db.append("second", "Blue", battery)
        clock -= 86_400_000L
        db.append("first", "Blue", battery)
        assertEquals(listOf("second", "first"), db.list().map { it.id })
        db.append("first", "Blue", physical)
        assertEquals(listOf("first", "second"), db.list().map { it.id })
        assertEquals(2, db.list().first().count)
        assertEquals(clock, db.list().first().updatedAt)
        assertEquals(listOf(battery), db.load("second"))
    }

    @Test fun searchMatchesArchivedAnswersTitlesAndDeviceNamesWithLiteralWildcards() {
        val old = battery.copy(
            prompt = "First     reading",
            reply = "x".repeat(160) + "Résumé 82%_ 정확"
        )
        db.append("first", "Flipper Blue", old)
        db.append("first", "Flipper Blue", physical)
        db.append("second", "Flipper Indigo", battery)
        val result = db.search(" RÉSUMÉ ").single()
        assertEquals("first", result.id)
        assertEquals(1L, result.matchedId)
        assertTrue(result.preview.contains("Résumé"))
        assertEquals(1L, db.search("first reading").single().matchedId)
        assertEquals(2L, db.search("clock").single().matchedId)
        assertEquals("first", db.search("%_").single().id)
        assertEquals("first", db.search("정확").single().id)
        assertEquals("second", db.search("INDIGO").single().id)
        assertNull(db.search("INDIGO").single().matchedId)
        assertEquals(db.list(), db.search("  "))
        assertTrue(db.search("' OR 1=1 --").isEmpty())
    }

    @Test fun mixedDeviceOrTurnIdentityCannotOverwriteAnExistingThread() {
        val owner = db.token(address)
        db.append("one", "Blue", battery, owner)
        assertThrows(IllegalStateException::class.java) {
            db.append("one", "Red", physical, db.token("80:E1:26:12:34:57"))
        }
        assertThrows(IllegalStateException::class.java) {
            db.append("one", "Blue", battery.copy(prompt = "Changed"), owner)
        }
        restart()
        assertEquals(listOf(battery), db.load("one"))
        assertEquals("Blue", db.list().single().device)
    }

    @Test fun rawAddressesAndProviderKeysAreAbsentFromContentAndSearch() {
        val key = "sk-or-v1-fixture0123456789"
        val sample = battery.copy(prompt = "My Flipper $address", reply = "Bearer $key")
        val token = db.token(address)
        db.append("one", "Blue $address", sample, token)
        restart()
        val persisted = db.load("one").single()
        assertFalse(persisted.prompt.contains(address))
        assertFalse(persisted.reply.contains(key))
        assertFalse(db.list().single().toString().contains(address))
        assertTrue(db.search(address).isEmpty())
        assertTrue(db.search(key).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { db.append("two", "Blue", sample, address) }
        db.close()
        app.deleteDatabase("dorsal-history.db")
        db = History(app)
        assertNotEquals(token, db.token(address))
    }

    @Test fun deletingOneConversationOrAllRemovesTheirTurnsAndSearchResults() {
        db.append("first", "Blue", battery)
        db.append("second", "Blue", physical)
        db.delete("first")
        restart()
        assertTrue(db.load("first").isEmpty())
        assertTrue(db.search("battery").isEmpty())
        assertEquals(listOf(physical), db.load("second"))
        db.clear()
        restart()
        assertTrue(db.list().isEmpty())
        assertTrue(db.load("second").isEmpty())
    }

    @Test fun boundedHistoryRemovesOldestTurnsAndThreadsOnly() {
        db.writableDatabase.transaction {
            db.append("older", "Blue", battery)
            repeat(201) { index ->
                db.append("long", "Blue", battery.copy(id = index.toLong(), prompt = "Turn $index"))
            }
            repeat(99) { index -> db.append("new$index", "Blue", battery) }
        }
        assertEquals(100, db.list().size)
        assertTrue(db.load("older").isEmpty())
        assertEquals("Turn 1", db.list().last().title)
        assertEquals((1L..200L).toList(), db.load("long").map { it.id })
    }
}
