package dev.dorsal

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteOpenHelper
import androidx.core.content.contentValuesOf
import androidx.core.database.sqlite.transaction
import dev.dorsal.agent.Task
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal data class ChatSummary(
    val id: String,
    val title: String,
    val preview: String,
    val device: String,
    val token: String,
    val updatedAt: Long,
    val count: Int,
    val matchedId: Long? = null
)

/**
 * Private, offline history. Call on a serialized IO dispatcher and send only completed,
 * non-demo exchanges. Keep 100 chats and the most recent 200 turns in each. SQLite
 * sequence numbers determine recency even if the phone's clock moves backward.
 */
internal class History(
    context: Context,
    private val now: () -> Long = System::currentTimeMillis
) : SQLiteOpenHelper(context.applicationContext, "dorsal-history.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE identity (seed BLOB NOT NULL)")
        val seed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        db.insertOrThrow("identity", null, contentValuesOf("seed" to seed))
        db.execSQL(
            """CREATE TABLE chats (
                id TEXT PRIMARY KEY NOT NULL, device TEXT NOT NULL, device_key TEXT NOT NULL,
                token TEXT NOT NULL, stamp INTEGER NOT NULL, latest INTEGER NOT NULL
            )"""
        )
        db.execSQL(
            """CREATE TABLE turns (
                seq INTEGER PRIMARY KEY AUTOINCREMENT,
                chat TEXT NOT NULL REFERENCES chats(id) ON DELETE CASCADE,
                turn INTEGER NOT NULL, prompt TEXT NOT NULL, reply TEXT NOT NULL,
                tasks TEXT NOT NULL, physical INTEGER NOT NULL, search_text TEXT NOT NULL,
                UNIQUE(chat, turn)
            )"""
        )
        db.execSQL("CREATE INDEX turns_by_chat ON turns(chat, seq)")
    }

    // 0.3.0 kept turns only in memory. No older database exists to migrate.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        throw SQLiteException("Missing chat migration from $oldVersion to $newVersion")
    }

    private val installationKey by lazy {
        readableDatabase.rawQuery("SELECT seed FROM identity", null).use {
            check(it.moveToFirst())
            SecretKeySpec(it.getBlob(0), "HmacSHA256")
        }
    }

    /** The address is used in memory only. The same address gets a different ID on another install. */
    fun token(address: String): String {
        require(address.isNotBlank())
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(installationKey)
        val bytes = mac.doFinal(address.trim().uppercase(Locale.ROOT).encodeToByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun append(id: String, device: String, exchange: Exchange, token: String = "") {
        require(id.isNotBlank() && !address.containsMatchIn(id))
        require(token.isEmpty() || opaque.matches(token))
        val label = excerpt(redact(device), 40).ifBlank { "Flipper Zero" }
        val prompt = redact(exchange.prompt)
        val reply = redact(exchange.reply)
        val tasks = exchange.tasks.joinToString(",") { it.name }
        val physical = if (exchange.fromDevice) 1 else 0
        writableDatabase.transaction {
            val owner = rawQuery("SELECT token FROM chats WHERE id=?", arrayOf(id)).use {
                if (it.moveToFirst()) it.getString(0) else null
            }
            val metadata = contentValuesOf(
                "device" to label, "device_key" to fold(label), "stamp" to now()
            )
            if (owner == null) {
                metadata.put("id", id)
                metadata.put("token", token)
                metadata.put("latest", 0L)
                insertOrThrow("chats", null, metadata)
            } else {
                check(owner == token) { "Chat belongs to another device" }
                // A retry is idempotent. Never overwrite a different turn after a restart.
                rawQuery(
                    "SELECT prompt,reply,tasks,physical FROM turns WHERE chat=? AND turn=?",
                    arrayOf(id, exchange.id.toString())
                ).use {
                    if (it.moveToFirst()) {
                        check(it.getString(0) == prompt && it.getString(1) == reply &&
                            it.getString(2) == tasks && it.getInt(3) == physical) { "Chat turn ID conflict" }
                        return@transaction
                    }
                }
            }
            val sequence = insertOrThrow("turns", null, contentValuesOf(
                "chat" to id, "turn" to exchange.id, "prompt" to prompt, "reply" to reply,
                "tasks" to tasks, "physical" to physical, "search_text" to (fold(prompt) + "\n" + fold(reply))
            ))
            metadata.put("latest", sequence)
            update("chats", metadata, "id=?", arrayOf(id))
            execSQL(
                """DELETE FROM turns WHERE chat=? AND seq < (
                    SELECT seq FROM turns WHERE chat=? ORDER BY seq DESC LIMIT 1 OFFSET 199
                )""", arrayOf(id, id)
            )
            if (owner == null) execSQL(
                "DELETE FROM chats WHERE id IN (SELECT id FROM chats ORDER BY latest DESC LIMIT -1 OFFSET 100)"
            )
            Unit
        }
    }

    fun list(): List<ChatSummary> = search("")

    /** Literal substring search. SQLite's built-in lower() only folds ASCII. */
    fun search(query: String): List<ChatSummary> {
        val term = fold(query)
        val matchingTurn = if (term.isEmpty()) "c.latest" else
            """CASE WHEN instr(c.device_key,?)>0 THEN c.latest ELSE
                (SELECT max(seq) FROM turns WHERE chat=c.id AND instr(search_text,?)>0) END"""
        val args = if (term.isEmpty()) null else arrayOf(term, term)
        return readableDatabase.rawQuery(
            """SELECT c.id,c.device,c.token,c.stamp,opening.prompt,m.turn,m.prompt,m.reply,
                    (SELECT count(*) FROM turns WHERE chat=c.id)
                FROM chats c
                JOIN turns opening ON opening.seq=(SELECT min(seq) FROM turns WHERE chat=c.id)
                JOIN turns m ON m.seq=$matchingTurn
                ORDER BY c.latest DESC""", args
        ).use { rows ->
            buildList {
                while (rows.moveToNext()) {
                    val prompt = rows.getString(6)
                    val reply = rows.getString(7)
                    val byQuestion = term.isNotEmpty() && term in fold(prompt)
                    val byTurn = byQuestion || (term.isNotEmpty() && term in fold(reply))
                    val title = excerpt(rows.getString(4), 72).ifBlank { "Chat" }
                    val showQuestion = byQuestion && term !in fold(title)
                    add(ChatSummary(
                        id = rows.getString(0), device = rows.getString(1), token = rows.getString(2),
                        updatedAt = rows.getLong(3), title = title,
                        preview = excerpt(if (showQuestion) prompt else reply, 128, term),
                        count = rows.getInt(8), matchedId = if (byTurn) rows.getLong(5) else null
                    ))
                }
            }
        }
    }

    fun load(id: String): List<Exchange> = readableDatabase.rawQuery(
        "SELECT turn,prompt,reply,tasks,physical FROM turns WHERE chat=? ORDER BY seq", arrayOf(id)
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val tasks = rows.getString(3).split(',').mapNotNull { name ->
                    Task.entries.find { it.name == name }
                }
                add(Exchange(rows.getLong(0), rows.getString(1), rows.getString(2), tasks, rows.getInt(4) != 0))
            }
        }
    }

    fun delete(id: String) {
        writableDatabase.delete("chats", "id=?", arrayOf(id))
    }

    fun clear() {
        writableDatabase.delete("chats", null, null)
    }

    companion object {
        private val opaque = Regex("[A-Za-z0-9_-]{43}")
        private val address = Regex("(?i)(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}")
        private val key = Regex("""(?i)\b(?:sk-|bearer\s+)[a-z0-9._~-]{12,}""")
        private val controls = Regex("""[\x00-\x08\x0B\x0C\x0E-\x1F\x7F\u202A-\u202E\u2066-\u2069]""")
        private val whitespace = Regex("""\s+""")

        private fun redact(value: String): String {
            val plain = controls.replace(value, "")
            return key.replace(address.replace(plain, "[address]"), "[key]")
        }

        private fun fold(value: String) = whitespace.replace(value, " ").trim().lowercase(Locale.ROOT)

        fun excerpt(value: String, size: Int, match: String = ""): String {
            val text = whitespace.replace(value, " ").trim()
            val length = text.codePointCount(0, text.length)
            if (length <= size) return text
            val offset = text.indexOf(match, ignoreCase = true).coerceAtLeast(0)
            val start = (text.codePointCount(0, offset) - size / 3).coerceIn(0, length - size)
            val part = text.substring(text.offsetByCodePoints(0, start), text.offsetByCodePoints(0, start + size))
            return (if (start > 0) "…" else "") + part + (if (start + size < length) "…" else "")
        }
    }
}
