package dev.dorsal

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.util.UUID
import java.util.concurrent.Executors

/** One FIFO for user writes and reads, including the final turn before Activity teardown. */
internal class ChatBook(context: Context) : AutoCloseable {
    private val store = History(context)
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val samples = linkedMapOf<String, Pair<ChatSummary, List<Exchange>>>()
    private var revision = 0L
    private var selection = 0L
    private var closed = false
    private var protectedKeys = emptyList<String>()
    var query by mutableStateOf("")
    var results by mutableStateOf(emptyList<ChatSummary>())
        private set
    var selected by mutableStateOf<ChatSummary?>(null)
        private set
    var transcript by mutableStateOf(emptyList<Exchange>())
        private set
    var loading by mutableStateOf(false)
        private set
    var failure by mutableStateOf("")
        private set
    var saveError by mutableStateOf("")
        private set
    var deviceToken by mutableStateOf("")
        private set
    var changes by mutableLongStateOf(0L)
        private set
    var deleting by mutableStateOf(false)
        private set

    private fun <T> perform(block: History.() -> T, done: (Result<T>) -> Unit) {
        if (closed) return
        io.execute {
            val result = runCatching { store.block() }
            main.post { if (!closed) done(result) }
        }
    }

    private var owner: String? = null
    fun bind(address: String?) {
        deviceToken = ""
        owner = address
        if (address != null) perform({ token(address) }) {
            if (owner == address) deviceToken = it.getOrNull().orEmpty()
        }
    }

    fun append(id: String, device: FlipperDevice?, demo: Boolean, turn: Exchange) {
        if (closed) return
        if (demo) {
            val items = samples.remove(id)?.second.orEmpty().takeLast(199) + turn
            samples[id] = ChatSummary(id, History.excerpt(items.first().prompt, 72), History.excerpt(turn.reply, 128),
                "Demo", DEMO, System.currentTimeMillis(), items.size) to items
            if (samples.size > 20) samples.remove(samples.keys.first())
            changes++
        } else if (device != null || turn.modelReply) {
            val label = History.maskCredential(device?.name ?: "Model chat", protectedKeys)
            perform({ append(id, label, turn, device?.let { token(it.address) }.orEmpty()) }) { result ->
                if (result.isFailure) saveError = "Couldn’t save a message. Check available phone storage."
                else changes++
            }
        }
    }

    fun protectCredential(vararg keys: String) {
        val next = keys.map(String::trim).filter(String::isNotEmpty).distinct().sortedByDescending(String::length)
        if (next == protectedKeys) return
        protectedKeys = next
        revision++
        results = emptyList()
        if (next.any { it in query }) query = ""
        val item = selected
        if (item == null) loading = false else show(item)
        changes++
    }

    fun scrubCredential(key: String, done: (Boolean) -> Unit) {
        protectCredential(*(protectedKeys + key).toTypedArray())
        perform({ scrubCredential(key) }) { done(it.isSuccess) }
    }

    fun leaveDemo() {
        // Discard a pending search and any cached demo content before the next screen is drawn.
        revision++
        samples.clear()
        query = ""
        results = results.filterNot { it.token == DEMO }
        if (selected == null || selected?.token == DEMO) dismiss()
        changes++
    }

    fun search() {
        val text = query.trim()
        val keys = protectedKeys
        val ticket = ++revision
        loading = true
        failure = ""
        perform({ search(text, keys) }) { result ->
            if (ticket != revision || selected != null || text != query.trim()) return@perform
            loading = false
            val examples = samples.values.toList().asReversed().mapNotNull { (item, rawTurns) ->
                val turns = rawTurns.map { it.masked(keys) }
                val chat = item.copy(title = History.excerpt(turns.first().prompt, 72),
                    preview = History.excerpt(turns.last().reply, 128))
                if (text.isBlank() || chat.device.contains(text, true)) chat
                else turns.lastOrNull { it.prompt.contains(text, true) || it.reply.contains(text, true) }
                    ?.let { turn ->
                        val showQuestion = turn.prompt.contains(text, true) && !chat.title.contains(text, true)
                        val preview = History.excerpt(if (showQuestion) turn.prompt else turn.reply, 128, text)
                        chat.copy(matchedId = turn.id, preview = preview)
                    }
            }
            results = examples + result.getOrDefault(emptyList())
            if (result.isFailure) failure = "Couldn’t read saved chats. Try again."
        }
    }

    fun show(item: ChatSummary) {
        revision++
        val ticket = ++selection
        val keys = protectedKeys
        selected = if (keys.isEmpty()) item else item.copy(title = "", preview = "", device = History.maskCredential(item.device, keys))
        transcript = emptyList()
        failure = ""
        if (item.token == DEMO) {
            // A stale demo row can never resolve to a stored conversation.
            transcript = samples[item.id]?.second?.map { it.masked(keys) } ?: return dismiss()
            loading = false
            return
        }
        loading = true
        perform({ load(item.id, keys) }) { result ->
            if (ticket != selection) return@perform
            loading = false
            transcript = result.getOrDefault(emptyList())
            if (transcript.isEmpty()) failure = "This conversation is unavailable."
        }
    }

    fun dismiss() {
        selection++
        selected = null
        transcript = emptyList()
        failure = ""
        loading = false
    }

    fun remove(id: String?, done: () -> Unit) {
        if (deleting) return
        fun removed() {
            revision++
            if (id == null) {
                samples.clear()
                results = emptyList()
                query = ""
            } else {
                samples.remove(id)
                results = results.filterNot { it.id == id }
            }
            if (id == null || id == selected?.id) dismiss()
            changes++
            done()
        }
        if (id != null && id in samples) {
            // Temporary chats have no database row. Deleting one must also work offline
            // when the permanent store cannot be opened.
            removed()
            return
        }
        deleting = true
        perform({ if (id == null) clear() else delete(id) }) { result ->
            deleting = false
            if (result.isSuccess) removed() else failure = "Couldn’t delete the conversation. Try again."
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        samples.clear()
        results = emptyList()
        query = ""
        protectedKeys = emptyList()
        owner = null
        deviceToken = ""
        dismiss()
        io.execute { store.close() }
        io.shutdown()
    }

    private fun Exchange.masked(keys: List<String>) = copy(
        prompt = History.maskCredential(prompt, keys), reply = History.maskCredential(reply, keys)
    )

    companion object {
        const val DEMO = "sample"
        fun newId() = UUID.randomUUID().toString()
    }
}
