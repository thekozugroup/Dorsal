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
) : SQLiteOpenHelper(context.applicationContext, "dorsal-history.db", null, 2) {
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
                model_reply INTEGER NOT NULL DEFAULT 0,
                UNIQUE(chat, turn)
            )"""
        )
        db.execSQL("CREATE INDEX turns_by_chat ON turns(chat, seq)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion != 1 || newVersion != 2) {
            throw SQLiteException("Missing chat migration from $oldVersion to $newVersion")
        }
        db.execSQL("ALTER TABLE turns ADD COLUMN model_reply INTEGER NOT NULL DEFAULT 0")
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
        val modelReply = if (exchange.modelReply) 1 else 0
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
                if (owner != token) {
                    check(owner.isEmpty() && token.isNotEmpty() && rawQuery(
                        "SELECT 1 FROM turns WHERE chat=? AND model_reply=0 LIMIT 1", arrayOf(id)
                    ).use { !it.moveToFirst() }) { "Chat belongs to another device" }
                    metadata.put("token", token)
                }
                // A retry is idempotent. Never overwrite a different turn after a restart.
                rawQuery(
                    "SELECT prompt,reply,tasks,physical,model_reply FROM turns WHERE chat=? AND turn=?",
                    arrayOf(id, exchange.id.toString())
                ).use {
                    if (it.moveToFirst()) {
                        check(it.getString(0) == prompt && it.getString(1) == reply &&
                            it.getString(2) == tasks && it.getInt(3) == physical &&
                            it.getInt(4) == modelReply) { "Chat turn ID conflict" }
                        return@transaction
                    }
                }
            }
            val sequence = insertOrThrow("turns", null, contentValuesOf(
                "chat" to id, "turn" to exchange.id, "prompt" to prompt, "reply" to reply,
                "tasks" to tasks, "physical" to physical, "model_reply" to modelReply,
                "search_text" to (fold(prompt) + "\n" + fold(reply))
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
    fun search(query: String, protectedKeys: List<String> = emptyList()): List<ChatSummary> {
        val term = fold(query)
        if (protectedKeys.isNotEmpty() && term.isNotEmpty()) return protectedSearch(term, protectedKeys)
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
                    val prompt = maskCredential(rows.getString(6), protectedKeys)
                    val reply = maskCredential(rows.getString(7), protectedKeys)
                    add(summary(rows.getString(0), maskCredential(rows.getString(1), protectedKeys), rows.getString(2),
                        rows.getLong(3), rows.getInt(8), maskCredential(rows.getString(4), protectedKeys),
                        rows.getLong(5), prompt, reply, term))
                }
            }
        }
    }

    // Draft protection matches the masked text without changing the persistent search index.
    private fun protectedSearch(term: String, keys: List<String>): List<ChatSummary> = readableDatabase.rawQuery(
        """SELECT c.id,c.device,c.token,c.stamp,t.turn,t.prompt,t.reply
            FROM chats c JOIN turns t ON t.chat=c.id ORDER BY c.latest DESC,t.seq DESC""", null
    ).use { rows ->
        buildList {
            var more = rows.moveToFirst()
            while (more) {
                val id = rows.getString(0)
                val device = maskCredential(rows.getString(1), keys)
                val token = rows.getString(2)
                val stamp = rows.getLong(3)
                val byDevice = term.isEmpty() || term in fold(device)
                var count = 0
                var opening: String
                var match: Triple<Long, String, String>? = null
                do {
                    opening = maskCredential(rows.getString(5), keys)
                    val reply = maskCredential(rows.getString(6), keys)
                    if (match == null && (byDevice || term in fold(opening) || term in fold(reply))) {
                        match = Triple(rows.getLong(4), opening, reply)
                    }
                    count++
                    more = rows.moveToNext()
                } while (more && rows.getString(0) == id)
                match?.let { (turn, prompt, reply) ->
                    add(summary(id, device, token, stamp, count, opening, turn, prompt, reply, term))
                }
            }
        }
    }

    fun load(id: String, protectedKeys: List<String> = emptyList()): List<Exchange> = readableDatabase.rawQuery(
        "SELECT turn,prompt,reply,tasks,physical,model_reply FROM turns WHERE chat=? ORDER BY seq", arrayOf(id)
    ).use { rows ->
        buildList {
            while (rows.moveToNext()) {
                val tasks = rows.getString(3).split(',').mapNotNull { name ->
                    Task.entries.find { it.name == name }
                }
                add(Exchange(rows.getLong(0), maskCredential(rows.getString(1), protectedKeys),
                    maskCredential(rows.getString(2), protectedKeys), tasks,
                    rows.getInt(4) != 0, modelReply = rows.getInt(5) != 0))
            }
        }
    }

    fun scrubCredential(key: String) {
        val exact = key.trim()
        if (exact.isEmpty()) return
        val keys = listOf(exact)
        writableDatabase.transaction {
            val affected = rawQuery(
                "SELECT seq,prompt,reply FROM turns WHERE instr(prompt,?)>0 OR instr(reply,?)>0",
                arrayOf(exact, exact)
            ).use { rows ->
                buildList {
                    while (rows.moveToNext()) add(Triple(rows.getLong(0),
                        maskCredential(rows.getString(1), keys), maskCredential(rows.getString(2), keys)))
                }
            }
            for ((seq, prompt, reply) in affected) {
                update("turns", contentValuesOf("prompt" to prompt, "reply" to reply,
                    "search_text" to (fold(prompt) + "\n" + fold(reply))), "seq=?", arrayOf(seq.toString()))
            }
            val devices = rawQuery("SELECT id,device FROM chats WHERE instr(device,?)>0", arrayOf(exact)).use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0) to maskCredential(rows.getString(1), keys)) }
            }
            for ((id, label) in devices) {
                update("chats", contentValuesOf("device" to label, "device_key" to fold(label)), "id=?", arrayOf(id))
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

        internal fun maskCredential(value: String, keys: List<String>): String {
            val replacement = if (keys.any { it in "[key]" }) "" else "[key]"
            return keys.fold(value) { text, key -> text.replace(key, replacement) }
        }

        private fun summary(
            id: String, device: String, token: String, stamp: Long, count: Int, opening: String,
            turn: Long, prompt: String, reply: String, term: String
        ): ChatSummary {
            val byQuestion = term.isNotEmpty() && term in fold(prompt)
            val byTurn = byQuestion || (term.isNotEmpty() && term in fold(reply))
            val title = excerpt(opening, 72).ifBlank { "Chat" }
            val showQuestion = byQuestion && term !in fold(title)
            return ChatSummary(id, title, excerpt(if (showQuestion) prompt else reply, 128, term),
                device, token, stamp, count, if (byTurn) turn else null)
        }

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
