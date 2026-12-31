package dev.dorsal

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import dev.dorsal.agent.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class Blueprint(val id: String, val draft: ForgeDraft)

/** Save editable structured values, never a path or executable file supplied by the model. */
internal class ForgeArchive(context: Context) {
    private val prefs = context.getSharedPreferences("blueprints", Context.MODE_PRIVATE)

    fun read(): List<Blueprint> {
        val array = JSONArray(prefs.getString("items", "[]")!!)
        require(array.length() <= LIMIT)
        return List(array.length()) { i ->
            val obj = array.getJSONObject(i)
            Blueprint(obj.getString("id"), ForgeDraft.fromJson(obj.getJSONObject("draft")))
        }.also { items -> require(items.distinctBy { it.id }.size == items.size) }
    }

    @android.annotation.SuppressLint("UseKtx")
    fun write(items: List<Blueprint>) {
        require(items.size <= LIMIT && items.distinctBy { it.id }.size == items.size)
        val json = JSONArray()
        items.forEach { item ->
            item.draft.compile()
            json.put(JSONObject().put("id", item.id).put("draft", item.draft.json()))
        }
        check(prefs.edit().putString("items", json.toString()).commit())
    }

    companion object { const val LIMIT = 40 }
}

internal class ForgeStudio(
    private val context: Context,
    private val scope: CoroutineScope,
    private val planner: RemotePlanner,
    private val draftSettings: () -> AgentSettings? = { null }
) {
    private val archive = ForgeArchive(context)
    private var original by mutableStateOf<Blueprint?>(null)
    private var transfer by mutableStateOf<Job?>(null)
    private var generation by mutableStateOf<Job?>(null)
    private var outgoing: ForgeFile? = null
    // The dialog returns this instance, not just a filename or another equal draft.
    class Review(
        val file: ForgeFile,
        val settings: AgentSettings,
        val form: AgentSettings?,
        val session: RpcSession,
        val badUsb: Boolean = false,
        val emulate: Boolean = false
    )
    var review by mutableStateOf<Review?>(null)
        private set

    fun cancelReview(expected: Review? = review) {
        if (review === expected) review = null
    }
    var prompt by mutableStateOf("")
    var items by mutableStateOf(emptyList<Blueprint>())
        private set
    var ready by mutableStateOf(false)
        private set
    var draft by mutableStateOf<ForgeDraft?>(null)
        private set
    var badUsbDraft by mutableStateOf<BadUsbDraft?>(null)
        private set
    var editorId by mutableStateOf(0)
        private set
    data class Turn(val request: String, val reply: String)
    var history by mutableStateOf(emptyList<Turn>())
        private set

    class RevisionPreview(val request: String, val candidate: ForgeDraft)
    var revisionPreview by mutableStateOf<RevisionPreview?>(null)
        private set
    private var previous: ForgeDraft? = null

    fun resetRevisions() {
        if (draft != null) stopGenerating()
        previous = null
        revisionPreview = null
        if (notice.revision) notice = Notice("")
    }

    fun clearHistory() {
        resetRevisions()
        history = emptyList()
    }

    // Only accepted requests enter this editor's history, never the archive or a provider call.
    private fun rememberTurn(request: String, reply: String, settings: AgentSettings) {
        if (!sensitive(request, settings)) {
            history = (history + Turn(request.trim().take(1000), reply)).takeLast(6)
        }
    }

    var progress by mutableStateOf("")
        private set
    private data class Notice(val text: String, val connectionOnly: Boolean = false, val revision: Boolean = false)
    private var notice by mutableStateOf(Notice(""))
    val message get() = notice.text
    var error by mutableStateOf("")
        private set
    var emulation by mutableStateOf<ForgeType?>(null)
        private set
    val nfcEmulation get() = emulation == ForgeType.NFC
    val irEmulation get() = emulation == ForgeType.REMOTE
    var pinned by mutableStateOf<Blueprint?>(null)
        private set
    val busy get() = progress.isNotEmpty()
    val sending get() = transfer != null
    val generating get() = generation != null
    val dirty get() = draft != original?.draft
    val saved get() = original
    val canPin get() = original != null && !dirty && !busy

    init { load() }

    fun load() {
        if (busy) return
        ready = false
        progress = "Opening blueprints…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { archive.read() } }
            progress = ""
            result.onSuccess { items = it; ready = true; error = "" }
                .onFailure { error = "Couldn’t open saved blueprints. Try again." }
        }
    }

    fun open(next: ForgeDraft, saved: Blueprint? = null) {
        if (busy) return
        cancelReview()
        editorId++
        clearHistory()
        original = saved
        draft = next
        badUsbDraft = null
        error = ""
        notice = Notice("")
    }

    fun edit(value: ForgeDraft) {
        if (busy) return
        cancelReview()
        resetRevisions()
        draft = value
        badUsbDraft = null
        notice = Notice("")
        error = ""
    }

    fun openBadUsb() {
        if (busy) return
        cancelReview()
        editorId++
        clearHistory()
        original = null
        draft = null
        badUsbDraft = BadUsbDraft()
        error = ""
        notice = Notice("")
    }

    fun editBadUsb(value: BadUsbDraft) {
        if (busy) return
        cancelReview()
        badUsbDraft = value
        notice = Notice("")
        error = ""
    }

    fun close() {
        if (busy) return
        cancelReview()
        editorId++
        clearHistory()
        original = null
        draft = null
        badUsbDraft = null
        error = ""
        notice = Notice("")
    }

    fun duplicate() {
        val item = draft ?: return
        open(item.copy(title = item.title.take(25).trimEnd() + " copy"))
    }

    private fun store(next: List<Blueprint>, onSuccess: () -> Unit) {
        cancelReview()
        progress = "Saving…"
        notice = Notice("")
        error = ""
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { archive.write(next) } }
            progress = ""
            result.onSuccess {
                items = next
                onSuccess()
            }.onFailure { error = "Couldn’t save on this phone. Check available storage." }
        }
    }

    fun save(settings: AgentSettings) {
        val value = draft ?: return
        if (busy || !ready || !dirty) return
        val canonical = value.copy(title = value.title.trim())
        if (!valid(canonical, settings)) return
        val id = original?.id ?: UUID.randomUUID().toString()
        val entry = Blueprint(id, canonical)
        val others = items.filterNot { it.id == id }
        if (others.size >= ForgeArchive.LIMIT) {
            error = "You have 40 blueprints. Remove one before saving another."
            return
        }
        if (others.any { it.draft.type == canonical.type && it.draft.title.equals(canonical.title, true) }) {
            error = "That filename is already in your collection. Choose another name."
            return
        }
        store(listOf(entry) + others) {
            revisionPreview = null
            original = entry
            draft = canonical
            if (pinned?.id == id) pinned = entry
            notice = Notice("Saved on this phone.")
        }
    }

    fun delete() {
        val item = original ?: return
        if (busy || !ready) return
        store(items.filterNot { it.id == item.id }) {
            if (pinned?.id == item.id) pinned = null
            close()
            notice = Notice("Removed from this phone.")
        }
    }

    fun pin() {
        if (canPin) pinned = if (pinned == original) null else original
    }

    private fun sensitive(value: String, settings: AgentSettings) =
        settings.containsKeyIn(value) || draftSettings()?.containsKeyIn(value) == true

    private fun valid(value: ForgeDraft, settings: AgentSettings): Boolean {
        if (sensitive(value.title, settings) || sensitive(value.content, settings)) {
            error = "Remove the API key from the blueprint."
            return false
        }
        return try { value.compile(); true }
        catch (invalid: IllegalArgumentException) { error = invalid.message ?: "Check the blueprint."; false }
    }

    private fun compileBadUsb(value: BadUsbDraft, settings: AgentSettings): ForgeFile? {
        if (sensitive(value.name, settings) || sensitive(value.script, settings)) {
            error = "Remove the API key from the script."
            return null
        }
        return try { value.compile() }
        catch (invalid: IllegalArgumentException) { error = invalid.message ?: "Check the script."; null }
    }

    private val undo = Regex("""(?i)undo(?:\s+that)?[.!?]?""")

    // Return only the input that is safe and useful to keep for correction.
    fun revise(text: String, settings: AgentSettings): String {
        val current = draft ?: return text
        if (busy) return text
        revisionPreview = null
        notice = Notice("")
        if (sensitive(text, settings)) {
            error = "Remove the API key from your request."
            return ""
        }
        if (undo.matches(text.trim())) {
            val prior = previous
            if (prior == null) {
                error = "There’s no revision to undo in this editor."
                return text
            }
            return applyRevision(current, prior, text, settings, undoing = true)
        }
        val candidate = localRevision(current, text)
        if (candidate == null) {
            error = "Try one change, such as “rename to Home”."
            return text
        }
        return applyRevision(current, candidate, text, settings)
    }

    fun reviseWithProvider(text: String, settings: AgentSettings, demo: Boolean, clearInput: () -> Unit = {}) {
        val current = draft ?: return
        if (busy || demo || settings.provider == Provider.OFFLINE || text.isBlank()) return
        if (undo.matches(text.trim())) {
            if (revise(text, settings).isEmpty()) clearInput()
            return
        }
        revisionPreview = null
        notice = Notice("")
        if (sensitive(text, settings)) {
            error = "Remove the API key from your request."
            clearInput()
            return
        }
        if (text.length > 1000) {
            error = "Keep your request to 1,000 characters or fewer."
            return
        }
        if (!valid(current, settings)) return
        cancelReview()
        error = ""
        progress = "Revising with ${settings.provider.title}…"
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val candidate = try { planner.blueprint(text, settings, current) }
                catch (cancel: CancellationException) { throw cancel }
                catch (failure: Exception) {
                    ensureActive()
                    error = if (failure is PlanningFailure && failure.tokenLimit)
                        "${failure.hint} Use Apply for a local edit."
                    else "Couldn’t revise this blueprint. Try again or use Apply on this phone."
                    return@launch
                }
            ensureActive()
            if (validChange(current, candidate, settings)) {
                revisionPreview = RevisionPreview(text, candidate)
                clearInput()
            }
        }
        generation = job
        job.invokeOnCompletion { generation = null; progress = "" }
        job.start()
    }

    fun discardRevision(expected: RevisionPreview) {
        if (revisionPreview === expected) revisionPreview = null
    }

    fun acceptRevision(expected: RevisionPreview, settings: AgentSettings) {
        val current = draft ?: return
        if (busy || revisionPreview !== expected) return
        revisionPreview = null
        applyRevision(current, expected.candidate, expected.request, settings)
    }

    private fun validChange(current: ForgeDraft, candidate: ForgeDraft, settings: AgentSettings): Boolean {
        if (candidate == current) {
            error = "The blueprint already matches."
            return false
        }
        return valid(candidate, settings)
    }

    private fun applyRevision(current: ForgeDraft, candidate: ForgeDraft, text: String, settings: AgentSettings,
                              undoing: Boolean = false): String {
        if (!validChange(current, candidate, settings)) return text
        cancelReview()
        previous = current.takeIf { !undoing && valid(it, settings) }
        draft = candidate
        error = ""
        val reply = buildList {
            if (candidate.title != current.title) add("Renamed the blueprint.")
            if (candidate.content != current.content) add("Updated the ${candidate.type.label} text.")
            if (candidate.profile != current.profile) add("Switched to ${candidate.profile.label} with ${candidate.buttons.joinToString()}.")
            else if (candidate.buttons != current.buttons) add("Remote now has: ${candidate.buttons.joinToString()}.")
        }.joinToString(" ")
        val result = if (undoing) "Undid the last revision on this phone." else reply
        notice = Notice(result, revision = true)
        rememberTurn(text, result, settings)
        return ""
    }

    fun generate(settings: AgentSettings, demo: Boolean) {
        val text = prompt.trim()
        if (busy || text.isBlank()) return
        if (badUsbDraft != null) {
            error = "Close the BadUSB script to create a blueprint."
            return
        }
        if (draft != null && dirty) {
            error = "Save or close your current blueprint to start another."
            return
        }
        if (sensitive(text, settings)) {
            error = "Remove the API key from your request."
            return
        }
        close()
        val cloud = !demo && settings.provider != Provider.OFFLINE
        progress = if (cloud) "Drafting with ${settings.provider.title}…" else "Preparing blueprint…"
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                var fallback = ""
                val planned = if (cloud) try { planner.blueprint(text, settings) }
                    catch (cancel: CancellationException) { throw cancel }
                    catch (failure: PlanningFailure) {
                        if (!failure.canUseLocal) {
                            error = if (failure.tokenLimit) "${failure.hint} Or choose a template."
                            else "The provider couldn’t make a valid blueprint."
                            return@launch
                        }
                        fallback = failure.hint
                        null
                    }
                    catch (_: Exception) { error = "Couldn’t use that provider."; return@launch }
                    else null
                val result = planned ?: localBlueprint(text)
                ensureActive()
                if (result == null) {
                    error = listOf(fallback, "Name a Samsung, LG or Sony TV, or include the text for a QR code or NFC note.")
                        .filter(String::isNotBlank).joinToString(" ")
                } else {
                    if (sensitive(result.title, settings) || sensitive(result.content, settings)) {
                        error = "Remove the API key from the blueprint."
                        return@launch
                    }
                    val valid = valid(result, settings)
                    if (valid || planned == null) draft = result
                    if (valid) {
                        prompt = ""
                        val source = if (planned == null) "on this phone" else "with ${settings.provider.title}"
                        rememberTurn(text, "Drafted your ${result.type.label} $source.", settings)
                        if (fallback.isNotBlank()) notice = Notice("$fallback Prepared on this phone.")
                    }
                }
            } finally {
                generation = null
                progress = ""
            }
        }
        generation = job
        job.start()
    }

    fun stopGenerating() { generation?.cancel() }

    fun beginExport(settings: AgentSettings): String? {
        val value = draft ?: return null
        if (busy || !valid(value, settings)) return null
        cancelReview()
        outgoing = value.compile()
        progress = "Choosing where to save…"
        error = ""
        notice = Notice("")
        return outgoing?.name
    }

    fun export(uri: Uri?, failed: Boolean = false) {
        val file = outgoing ?: return
        outgoing = null
        if (uri == null || uri.scheme != "content") {
            progress = ""
            if (failed || uri != null) error = "Couldn’t open the file picker."
            return
        }
        progress = "Exporting…"
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                    it.write(file.text.encodeToByteArray())
                }
            } }
            progress = ""
            result.onSuccess { notice = Notice("Exported ${file.name}.") }
                .onFailure { error = "Couldn’t export. Try a different folder." }
        }
    }

    fun send(settings: AgentSettings, demo: Boolean, rpc: RpcSession?) {
        cancelReview()
        val value = draft ?: return
        if (busy || !valid(value, settings)) return
        val file = value.compile()
        notice = Notice("")
        error = ""
        if (demo) {
            notice = Notice("Demo only. Would save ${file.path}.", connectionOnly = true)
            return
        }
        if (rpc == null) { error = "Connect your Flipper first."; return }
        review = Review(file, settings, draftSettings(), rpc)
    }

    fun sendBadUsb(settings: AgentSettings, demo: Boolean, rpc: RpcSession?) {
        cancelReview()
        val value = badUsbDraft ?: return
        if (busy) return
        notice = Notice("")
        error = ""
        val file = compileBadUsb(value, settings) ?: return
        if (demo) {
            notice = Notice("Demo only. Would save ${file.path}. No file was written or run.", connectionOnly = true)
            return
        }
        if (rpc == null) { error = "Connect your Flipper first."; return }
        review = Review(file, settings, draftSettings(), rpc, badUsb = true)
    }

    fun sendEmulate(settings: AgentSettings, demo: Boolean, rpc: RpcSession?) {
        cancelReview()
        val value = draft ?: return
        if (busy || value.type == ForgeType.QR || !valid(value, settings)) return
        val file = value.compile()
        notice = Notice("")
        error = ""
        if (demo) {
            notice = Notice("Demo only. Would emulate ${file.path}. Nothing was loaded.", connectionOnly = true)
            return
        }
        if (rpc == null) { error = "Connect your Flipper first."; return }
        review = Review(file, settings, draftSettings(), rpc, emulate = true)
    }

    fun confirmSend(expected: Review, settings: AgentSettings, demo: Boolean, rpc: RpcSession?) {
        if (review !== expected) return
        review = null
        if (busy || demo || rpc == null || rpc !== expected.session ||
            settings != expected.settings || draftSettings() != expected.form) return
        val file = expected.file
        error = ""
        val snapshot = if (expected.emulate) draft else null
        val emulateType = when {
            expected.emulate && file.folder == "/ext/nfc" -> ForgeType.NFC
            expected.emulate && file.folder == "/ext/infrared" -> ForgeType.REMOTE
            else -> null
        }
        val current = if (expected.badUsb) {
            val value = badUsbDraft ?: return
            compileBadUsb(value, settings) ?: return
        } else {
            val value = draft ?: return
            if (expected.emulate && value.type != emulateType) return
            if (!valid(value, settings)) return
            value.compile()
        }
        if (current.path != file.path || current.text != file.text) return
        if (expected.emulate && emulateType == null) return
        progress = when {
            expected.emulate -> if (emulateType == ForgeType.NFC) "Starting NFC app…" else "Starting Infrared app…"
            expected.badUsb -> "Saving and verifying…"
            else -> "Sending and verifying…"
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (expected.emulate) {
                    val type = emulateType ?: return@launch
                    val stillApproved = {
                        rpc === expected.session && !demo && settings == expected.settings &&
                            draftSettings() == expected.form && draft == snapshot
                    }
                    val answer = if (type == ForgeType.NFC) rpc.emulateNfc(file, stillApproved)
                        else rpc.emulateInfrared(file, stillApproved)
                    ensureActive()
                    val acknowledged = if (type == ForgeType.NFC) "Card load acknowledged"
                        else "Remote load acknowledged"
                    if (answer.startsWith(acknowledged)) {
                        emulation = type
                        notice = Notice("On Flipper: ${file.name}. $answer", connectionOnly = true)
                    } else {
                        error = answer
                    }
                    return@launch
                }
                val path = rpc.sendForge(file)
                ensureActive()
                if (expected.badUsb) {
                    badUsbDraft = BadUsbDraft()
                    notice = Notice("Saved and verified on your Flipper. $path. Dorsal did not run it.",
                        connectionOnly = true)
                } else {
                    notice = Notice("Verified on your Flipper. $path", connectionOnly = true)
                }
            } catch (cancel: CancellationException) {
                error = "Connection interrupted. Check the SD card before trying again."
                throw cancel
            } catch (issue: ForgeTransferError) {
                error = issue.message
            } catch (_: Exception) {
                error = "Couldn’t confirm the transfer. Check the SD card before trying again."
            } finally {
                progress = ""
                transfer = null
            }
        }
        transfer = job
        job.start()
    }

    fun stopEmulate(settings: AgentSettings, demo: Boolean, rpc: RpcSession?) {
        cancelReview()
        val type = emulation ?: return
        if (busy || demo || rpc == null) return
        error = ""
        progress = if (type == ForgeType.NFC) "Stopping NFC emulation…" else "Stopping Infrared remote…"
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val answer = if (type == ForgeType.NFC) rpc.stopNfc() else rpc.stopInfrared()
                ensureActive()
                if (answer.startsWith("Stopped ")) {
                    emulation = null
                    notice = Notice(answer, connectionOnly = true)
                } else if (answer.startsWith("No ")) {
                    emulation = null
                    error = answer
                } else {
                    error = answer
                }
            } catch (cancel: CancellationException) {
                error = "Connection interrupted. Check your Flipper before trying again."
                throw cancel
            } catch (_: Exception) {
                error = "Couldn’t confirm stopping emulation. Check your Flipper before trying again."
            } finally {
                progress = ""
                transfer = null
            }
        }
        transfer = job
        job.start()
    }

    fun disconnected() {
        cancelReview()
        transfer?.cancel()
        emulation = null
        // Verification belongs to the previous Flipper. Keep phone-side feedback
        // and interrupted-write warnings with the draft when changing links.
        if (notice.connectionOnly) notice = Notice("")
    }
}
