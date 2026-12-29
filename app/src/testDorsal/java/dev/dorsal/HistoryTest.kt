package dev.dorsal

import android.app.Application
import android.content.Context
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

    @Test fun standaloneModelTurnsSurviveRestartAndCanAdoptOneDevice() {
        val model = Exchange(1, "Hello", "Hi there", emptyList(), modelReply = true)
        db.append("one", "Model chat", model)
        restart()
        assertEquals(listOf(model), db.load("one"))
        assertEquals("Model chat", db.list().single().device)
        assertEquals("", db.list().single().token)
        assertThrows(IllegalStateException::class.java) {
            db.append("one", "Model chat", model.copy(modelReply = false))
        }

        val owner = db.token(address)
        db.append("one", "Blue", physical, owner)
        restart()
        assertEquals(listOf(model, physical), db.load("one"))
        assertEquals(owner, db.list().single().token)
        assertEquals("Blue", db.list().single().device)
        for (other in listOf("", db.token("80:E1:26:12:34:57"))) {
            assertThrows(IllegalStateException::class.java) {
                db.append("one", "Other", model.copy(id = 3), other)
            }
        }
        assertEquals(listOf(model, physical), db.load("one"))
        assertEquals(owner, db.list().single().token)
    }

    @Test fun v1RowsMigrateWithoutModelProvenanceAndCannotBeAdopted() {
        app.openOrCreateDatabase("dorsal-history.db", Context.MODE_PRIVATE, null).use { legacy ->
            legacy.execSQL("CREATE TABLE identity (seed BLOB NOT NULL)")
            legacy.execSQL("INSERT INTO identity VALUES (randomblob(32))")
            legacy.execSQL("""CREATE TABLE chats (
                id TEXT PRIMARY KEY NOT NULL, device TEXT NOT NULL, device_key TEXT NOT NULL,
                token TEXT NOT NULL, stamp INTEGER NOT NULL, latest INTEGER NOT NULL
            )""")
            legacy.execSQL("""CREATE TABLE turns (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                chat TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
                turn INTEGER NOT NULL, prompt TEXT NOT NULL, reply TEXT NOT NULL,
                tasks TEXT NOT NULL, physical INTEGER NOT NULL, search_text TEXT NOT NULL,
                UNIQUE(chat, turn)
            )""")
            legacy.execSQL("CREATE INDEX turns_by_chat ON turns(chat, seq)")
            legacy.execSQL("INSERT INTO chats VALUES ('one','Blue','blue','',?,1)", arrayOf(clock))
            legacy.execSQL("INSERT INTO turns VALUES (1,'one',1,?,?,?,0,'battery')",
                arrayOf(battery.prompt, battery.reply, Task.BATTERY.name))
            legacy.version = 1
        }
        assertEquals(listOf(battery), db.load("one"))
        assertEquals(2, db.readableDatabase.version)
        assertEquals("one", db.search("battery").single().id)
        val model = Exchange(3, "Hello", "Hi there", emptyList(), modelReply = true)
        db.append("one", "Blue", model)
        assertThrows(IllegalStateException::class.java) {
            db.append("one", "Blue", physical, db.token(address))
        }
        assertEquals(listOf(battery, model), db.load("one"))
        assertEquals("", db.list().single().token)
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

    @Test fun runtimeCredentialProtectionMasksBeforeExcerptAndSearchWithoutWriting() {
        val key = "custom-Crédential-987654321"
        val other = "other-custom-credential"
        val turn = battery.copy(prompt = "a".repeat(65) + " " + key + " notes",
            reply = "received $other and $key")
        db.append("one", "Blue", turn)
        val keys = listOf(key, other)
        val visible = db.search("", keys).single()
        assertFalse(visible.title.contains("custom"))
        assertEquals("received [key] and [key]", visible.preview)
        assertEquals("received [key] and [key]", db.load("one", keys).single().reply)
        assertTrue(db.search("CRÉDENTIAL-987", keys).isEmpty())
        assertEquals(turn.id, db.search("notes", keys).single().matchedId)
        assertEquals(turn.id, db.search("received", keys).single().matchedId)
        assertEquals(listOf(turn), db.load("one"))
    }

    @Test fun savedCredentialScrubSurvivesRestartAndKeepsUnrelatedTextAndRecency() {
        val key = "custom-Crédential-987654321"
        val turn = battery.copy(prompt = "Readings before $key after", reply = "Received $key twice $key")
        val control = physical.copy(reply = "Keep ${key.uppercase()}")
        val owner = db.token(address)
        db.append("one", "Blue", turn, owner)
        db.append("two", "Red", control, owner)
        db.scrubCredential(" ")
        assertEquals(listOf(turn), db.load("one"))
        db.scrubCredential(" $key ")
        restart()
        assertEquals(listOf(turn.copy(prompt = "Readings before [key] after", reply = "Received [key] twice [key]")),
            db.load("one"))
        assertEquals(listOf(control), db.load("two"))
        assertEquals(listOf("two", "one"), db.list().map { it.id })
        assertEquals("two", db.search("CRÉDENTIAL-987").single().id)
        assertEquals("one", db.search("before [key] after").single().id)
        assertEquals(owner, db.list().last().token)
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
