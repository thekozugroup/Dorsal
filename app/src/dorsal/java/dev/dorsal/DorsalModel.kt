package dev.dorsal

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.viewModelScope
import dev.dorsal.agent.*
import dev.dorsal.wire.Key
import dev.dorsal.wire.Query
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

internal data class Exchange(
    val id: Long,
    val prompt: String,
    val reply: String,
    val tasks: List<Task>,
    val fromDevice: Boolean = false,
    val modelReply: Boolean = false
)

private class DisplayStopped : Exception()
private class ReturnToMenu : Exception()
private class BlueprintChanged : Exception()

/** Main-thread input ordering. A burst of presses can arrive in a single packet, or
 * while the phone is still writing the 1,024-byte review frame. Never treat one of those
 * presses as confirmation of a filename the Flipper hasn't received yet. */
internal class DisplayKeys(private val blueprint: Blueprint?) {
    data class Press(val key: Key, val number: Long)

    val events = Channel<Press>(12)
    private var latest = 0L
    private var lastBack = 0L
    private var reviewCutoff = Long.MAX_VALUE

    fun offer(key: Key): Boolean {
        val press = Press(key, ++latest)
        if (key == Key.BACK || key == Key.LEFT) lastBack = latest
        return events.trySend(press).isSuccess
    }

    fun reviewShown() { reviewCutoff = latest }
    fun cancelled(press: Press) = lastBack > press.number
    fun mayConfirm(press: Press) = press.key == Key.OK && press.number > reviewCutoff && !cancelled(press)
    fun stillPinned(current: Blueprint?) = blueprint != null && current == blueprint
}

internal class DorsalModel(private val app: Application) : LinkModel(app) {
    val book = ChatBook(app)
    val updates by lazy { UpdateController(app, viewModelScope) }
    private val privateNetwork = AndroidPrivateNetwork(app)
    internal var discovery = ModelDiscovery(network = privateNetwork)
    private var thread = ChatBook.newId()
    private var threadDevice: FlipperDevice? = null
    private val drafts = mutableMapOf<String, String>()
    var health by mutableStateOf<Exchange?>(null)
        private set
    private val preferences = Preferences(app)
    private val planner = RemotePlanner(network = privateNetwork)
    private val agent = PhoneAgent(planner)
    internal var streaming = ChatStreaming(network = privateNetwork)
    private var textTurns = emptyList<Pair<String, String>>()
    val forge = ForgeStudio(app, viewModelScope, planner) { settingsDraft }
    private var rpc: RpcSession? = null
    private var transport: SerialPort? = null
    internal var openCable: suspend () -> UsbLink = { openUsb(app) }
    private var firmwareOrigin by mutableStateOf<String?>(null)
    val momentum get() = momentumLabel(readings?.software, firmwareOrigin)
    private var request: Job? = null
    private var sequence = 0L
    private var display: Job? = null
    private var keys: DisplayKeys? = null
    private var exitRequested = false
    private var backRequested = false
    private var userPin = emptyList<Task>()
    private var savingKey = ""
    var settings by mutableStateOf(AgentSettings())
        private set
    // A provider form can contain credentials. Keep it in the ViewModel, never a saved-state Bundle.
    private var formDraft by mutableStateOf<AgentSettings?>(null)
    var settingsDraft: AgentSettings?
        get() = formDraft
        set(value) {
            if (value != formDraft) {
                formDraft = value
                book.protectCredential(settings.key, value?.key.orEmpty(), savingKey)
                forge.cancelReview()
                forge.resetRevisions()
                cancelAction()
                if (textPending) cancelQuestion()
            }
            val key = value?.key?.trim().orEmpty()
            if (key.isNotEmpty()) {
                if (draft.contains(key)) draft = ""
                drafts.values.removeAll { it.contains(key) }
                if (textTurns.any { it.second.contains(key) }) textTurns = emptyList()
            }
        }
    var saving by mutableStateOf(true)
        private set
    var settingsError by mutableStateOf("")
        private set
    var demo by mutableStateOf(false)
        private set
    var messages by mutableStateOf(listOf<Exchange>())
        private set
    private var draftState by mutableStateOf("")
    var draft: String
        get() = draftState
        set(value) {
            if (value != draftState) {
                draftState = value
                cancelAction()
            }
        }
    var pending by mutableStateOf<String?>(null)
        private set
    var activity by mutableStateOf("")
        private set
    var partialReply by mutableStateOf("")
        private set
    var textPending by mutableStateOf(false)
        private set
    private var repeatableRead: Long? = null
    var actionProposal by mutableStateOf<ActionProposal?>(null)
        private set
    private var actionEpoch = 0L
    private var pendingAction = false
    var pin by mutableStateOf(listOf<Task>())
        private set
    var screen by mutableStateOf<ByteArray?>(null)
        private set
    var screenLabel by mutableStateOf("")
        private set
    var screenGuide by mutableStateOf(ControlGuide.MENU)
        private set
    var displayBusy by mutableStateOf(false)
        private set
    var displayMessage by mutableStateOf("")
        private set
    var protocol by mutableStateOf("")
        private set
    val live get() = online || demo
    val supportsDisplay get() = demo || supportsButtons(protocol)
    val canSubmit get() = live && pending == null && !displayBusy && !saving && !book.deleting && !forge.sending
    val canConverse get() = !demo && settings.provider != Provider.OFFLINE && pending == null &&
        !saving && !displayBusy && !forge.sending && !book.deleting

    fun containsKeyIn(value: String) = settings.containsKeyIn(value) || settingsDraft?.containsKeyIn(value) == true ||
        (savingKey.isNotEmpty() && value.contains(savingKey))

    fun displayChatText(value: String) = if (containsKeyIn(value)) "[key withheld]" else value

    init {
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { preferences.load() to preferences.pinned() } }
            saved.onSuccess { (setting, tasks) ->
                settings = setting
                book.protectCredential(setting.key)
                userPin = tasks
                if (!demo) pin = tasks
            }.onFailure { settingsError = "Couldn’t read your settings. Choose a provider again." }
            saving = false
        }
        viewModelScope.launch { DisplayService.stopRequested.collect { endDisplay() } }
    }

    fun save(config: AgentSettings, done: () -> Unit) {
        if (saving || pending != null || forge.generating || forge.sending) return
        forge.cancelReview()
        cancelAction()
        val form = settingsDraft
        savingKey = config.key.trim()
        book.protectCredential(settings.key, form?.key.orEmpty(), savingKey)
        saving = true
        fun finish() = viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { runCatching { preferences.save(config) } }
            saving = false
            savingKey = ""
            if (saved.isSuccess) {
                fun sensitive(value: String) = containsKeyIn(value) || config.containsKeyIn(value)
                if (sensitive(draft)) draft = ""
                drafts.values.removeAll(::sensitive)
                if (sensitive(forge.prompt)) forge.prompt = ""
                if (settings.key != config.key) forge.clearHistory()
                if (settings != config) {
                    forge.resetRevisions()
                    textTurns = emptyList()
                }
                messages = messages.map { item ->
                    item.copy(prompt = if (config.containsKeyIn(item.prompt)) "[key withheld]" else item.prompt,
                        reply = if (config.containsKeyIn(item.reply)) "[key withheld]" else item.reply)
                }
                settings = config
                settingsError = ""
                if (settingsDraft == form) {
                    settingsDraft = null
                    done()
                }
            } else settingsError = "Couldn’t save on this phone. Try again or use on-device mode."
            book.protectCredential(settings.key, settingsDraft?.key.orEmpty())
        }
        if (savingKey.isEmpty()) finish() else book.scrubCredential(savingKey) { scrubbed ->
            if (scrubbed) finish() else {
                saving = false
                savingKey = ""
                book.protectCredential(settings.key, settingsDraft?.key.orEmpty())
                settingsError = "Couldn’t remove the key from saved chats. Provider settings were not changed."
            }
        }
    }

    override suspend fun onReady(link: Gatt) = bindRpc(openRpc(BlePort(link)))

    fun connectUsb() {
        if (demo) return
        connectCable {
            val link = openCable()
            Cable(
                device = link.device,
                prepare = {
                    val version = openRpc(link)
                    val snapshot = usbReadings(link)
                    // Don't switch conversations for an incomplete connection.
                    bindRpc(version)
                    snapshot
                },
                read = { usbReadings(link) },
                awaitClosed = link::awaitClosed,
                close = link::close
            )
        }
    }

    private suspend fun openRpc(port: SerialPort): String {
        val channel = RpcSession(port)
        transport = port
        rpc = channel
        channel.open(viewModelScope)
        val versionLabel = try {
            val version = channel.query(Query.VERSION)
            "${version["major"]}.${version["minor"]}"
        } catch (_: DeviceStatus) { "" }
        currentCoroutineContext().ensureActive()
        return versionLabel
    }

    private fun bindRpc(versionLabel: String) {
        protocol = versionLabel
        val device = current
        if (threadDevice != null && threadDevice?.address != device?.address) clear()
        threadDevice = device
        book.bind(device?.address)
        displayMessage = ""
    }

    // USB has no GATT battery or firmware characteristics. Read those fields
    // from the same RPC session that passed the handshake, when supported.
    private suspend fun usbReadings(link: UsbLink): Readings {
        val channel = rpc ?: throw LinkError("USB disconnected.")
        suspend fun fields(query: Query): Map<String, String> {
            if (transport !== link) throw LinkError("USB disconnected.")
            return try { channel.query(query) } catch (_: DeviceStatus) { emptyMap() }
        }
        val power = fields(Query.POWER)
        val info = fields(Query.DEVICE)
        currentCoroutineContext().ensureActive()
        if (transport !== link) throw LinkError("USB disconnected.")
        firmwareOrigin = info["firmware_origin_fork"]
        return Readings(power["charge_level"]?.toIntOrNull()?.takeIf { it in 0..100 },
            info["firmware_version"], info["hardware_model"])
    }

    override fun onLost() {
        forge.disconnected()
        cancelAction()
        repeatableRead = null
        book.bind(null)
        if (!textPending) {
            activity = ""
            pending?.let { text ->
                if (!demo) record(text, "Connection interrupted. Check the result before trying again.",
                    emptyList(), displayBusy)
            }
            request?.cancel()
            request = null
            pending = null
            pendingAction = false
        }
        health = null
        display?.cancel()
        display = null
        keys?.events?.close()
        keys = null
        if (screen != null || displayBusy) {
            displayMessage = "Display closed. Start it again when connected."
            if (!demo) DisplayService.stop(app)
        }
        screen = null
        displayBusy = false
        rpc?.dispose()
        rpc = null
        transport = null
        firmwareOrigin = null
        protocol = ""
    }

    fun sample(enable: Boolean) {
        if (demo == enable) return
        forge.stopGenerating()
        disconnect()
        demo = enable
        if (!demo) book.leaveDemo()
        pin = if (demo) emptyList() else userPin
        clear()
        displayMessage = ""
    }

    fun clear() {
        if (textPending) cancelQuestion()
        forge.cancelReview()
        cancelAction()
        repeatableRead = null
        textTurns = emptyList()
        thread = ChatBook.newId()
        threadDevice = current.takeIf { online }
        messages = emptyList()
        draft = ""
        drafts.clear()
    }

    fun newChat() {
        if (pending != null || book.deleting || messages.isEmpty()) return
        forge.cancelReview()
        cancelAction()
        drafts[thread] = draft
        textTurns = emptyList()
        thread = ChatBook.newId()
        threadDevice = current.takeIf { online }
        messages = emptyList()
        draft = ""
    }

    fun sameDevice(chat: ChatSummary): Boolean = if (demo) chat.token == ChatBook.DEMO
        else chat.token.isEmpty() || (online && chat.token == book.deviceToken)

    fun canResumeChat(chat: ChatSummary): Boolean = sameDevice(chat) &&
        !saving && pending == null && !book.deleting && !displayBusy && !forge.sending

    fun resumeChat(): Boolean {
        val item = book.selected ?: return false
        if (!canResumeChat(item) || book.transcript.isEmpty()) return false
        if (thread != item.id) {
            forge.cancelReview()
            cancelAction()
            drafts[thread] = draft
            textTurns = emptyList() // A restored transcript is local until a new model exchange succeeds.
            thread = item.id
            threadDevice = current.takeIf { online }
            messages = book.transcript
            sequence = maxOf(sequence, messages.maxOf { it.id })
            draft = drafts.remove(thread).orEmpty()
        }
        book.dismiss()
        return true
    }

    fun deleteChat(id: String?, done: () -> Unit) {
        if (pending != null) return
        forge.cancelReview()
        cancelAction()
        book.remove(id) {
            if (id == null || thread == id) {
                textTurns = emptyList()
                thread = ChatBook.newId()
                threadDevice = current.takeIf { online }
                messages = emptyList()
                draft = ""
                health = null
            }
            if (id == null) drafts.clear() else drafts.remove(id)
            done()
        }
    }

    override fun onCleared() {
        super.onCleared()
        book.close()
    }

    fun changePin(tasks: List<Task>) {
        if (screen != null || displayBusy) return
        pin = tasks.filter { it.isCheck }.distinct()
        if (!demo) {
            userPin = pin
            preferences.pin(pin)
        }
    }

    private fun record(question: String, answer: String, tasks: List<Task>, physical: Boolean, modelReply: Boolean = false) {
        val prompt = if (containsKeyIn(question)) "Question removed" else question
        val reply = if (containsKeyIn(answer)) "Reply withheld because it contains an API key." else answer
        val item = Exchange(++sequence, prompt, reply, tasks, physical, modelReply)
        messages = messages.takeLast(199) + item
        if (!modelReply && (tasks == listOf(Task.SUMMARY) || question == "Health check")) health = item
        book.append(thread, threadDevice, demo, item)
    }

    private fun newChecks(physical: Boolean = false): suspend (Task) -> CheckResult {
        if (demo) return { example(it) }
        val channel = rpc ?: throw LinkError("Disconnected")
        fun checkpoint() {
            if (rpc !== channel) throw LinkError("Disconnected")
            if (physical && exitRequested) throw DisplayStopped()
            if (physical && backRequested) throw ReturnToMenu()
        }
        val readings = Health(isUsb = isUsb, query = {
            checkpoint()
            channel.query(it)
        })
        return { task ->
            checkpoint()
            when {
                task == Task.SAVE_REPORT -> saveReport(channel, ::checkpoint, isUsb)
                !task.isCheck -> utility(task, app, channel)
                else -> readings.check(task)
            }
        }
    }

    fun forgeFromChat(text: String) {
        if (!canSubmit || forge.busy) return
        forge.cancelReview()
        cancelAction()
        if (containsKeyIn(text)) {
            ask(text)
            return
        }
        forge.prompt = text
        val hasEdits = forge.dirty
        forge.generate(settings, demo)
        val result = if (hasEdits) "Save or close the current blueprint. Your new request is waiting in Forge."
            else "Opened Forge. Review the blueprint there before sending it."
        record(text, result, emptyList(), false)
    }

    fun sendBlueprint() {
        if (canSubmit && screen == null) forge.send(settings, demo, rpc)
    }

    fun sendBadUsb() {
        if (canSubmit && screen == null) forge.sendBadUsb(settings, demo, rpc)
    }

    fun confirmBlueprint(review: ForgeStudio.Review) {
        if (canSubmit && screen == null) forge.confirmSend(review, settings, demo, rpc)
        else forge.cancelReview(review)
    }

    fun cancelAction(expected: ActionProposal? = actionProposal) {
        actionEpoch++
        if (actionProposal === expected) actionProposal = null
    }

    fun denyAction(expected: ActionProposal) {
        if (actionProposal !== expected) return
        actionProposal = null
        record(expected.prompt, "Cancelled. Nothing ran.", emptyList(), false)
    }

    fun approveAction(expected: ActionProposal) {
        if (actionProposal !== expected) return
        actionProposal = null
        if (!canSubmit || screen != null || demo != expected.demo ||
            settings != expected.settings || settingsDraft != expected.form ||
            (!demo && (rpc == null || rpc !== expected.session))) {
            record(expected.prompt, "Cancelled. Nothing ran.", emptyList(), false)
            return
        }
        val text = expected.prompt
        pending = text
        pendingAction = true
        activity = "Running ${expected.task.title}…"
        request = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val used = mutableListOf<Task>()
            try {
                val check = newChecks()
                suspend fun perform(task: Task): String {
                    val result = check(task)
                    used.add(result.task)
                    return result.text
                }
                val answer = agent.runSelected(listOf(expected.task), ::perform)
                ensureActive()
                record(text, answer, used.toList(), false)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ensureActive()
                record(text, "Couldn’t finish. Check your Flipper and its connection.", emptyList(), false)
            } finally {
                if (request === coroutineContext.job) {
                    pending = null
                    request = null
                    pendingAction = false
                }
            }
        }
        request?.start()
    }

    fun ask(question: String, direct: List<Task> = emptyList()) {
        val text = question.trim()
        if (!canSubmit || text.isBlank()) return
        forge.cancelReview()
        cancelAction()
        if (containsKeyIn(text)) {
            record("Question removed", "Your API key belongs in Settings. Ask again without the key.", emptyList(), false)
            return
        }
        pending = text
        activity = "Selecting checks…"
        pendingAction = false
        val epoch = actionEpoch
        val repeat = direct.isEmpty() && normalizedCommand(text) == "check again"
        val previous = if (repeat) messages.lastOrNull { !it.modelReply }?.takeIf { it.id == repeatableRead }?.tasks.orEmpty()
            else emptyList()
        request = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val used = mutableListOf<Task>()
            try {
                val launch = if (!repeat && direct.isEmpty()) catalogCommand(text) else null
                val proposal = if (!repeat && direct.isEmpty() && launch == null)
                    agent.proposeAction(text, if (demo) AgentSettings() else settings) else null
                val answer = if (proposal != null) {
                    if (epoch != actionEpoch) {
                        record(text, "Cancelled. Nothing ran.", emptyList(), false)
                        return@launch
                    }
                    actionProposal = ActionProposal(proposal, text, settings, settingsDraft, rpc, demo)
                    return@launch
                } else if (launch != null) {
                    activity = "Opening ${launch.title}…"
                    when {
                        demo -> "Demo only. Dorsal would open ${launch.title} on your Flipper."
                        screen != null -> "Stop Flipper controls before opening an app."
                        else -> launchCatalogApp(rpc ?: throw LinkError("Disconnected"), launch)
                    }
                } else if (repeat && previous.isEmpty()) {
                    "There’s no recent read-only check to repeat. Try a quick check first."
                } else {
                    val check = newChecks()
                    suspend fun perform(task: Task): String {
                        activity = "${if (task.isCheck) "Reading" else "Running"} ${task.title}…"
                        val result = check(task)
                        used.add(result.task)
                        return result.text
                    }
                    if (repeat) agent.runSelected(previous, ::perform)
                    else if (direct.isEmpty()) agent.ask(text, if (demo) AgentSettings() else settings, ::perform)
                    else agent.runSelected(direct, ::perform)
                }
                ensureActive()
                record(text, answer, used.toList(), false)
                repeatableRead = messages.last().id.takeIf { used.isNotEmpty() && used.all(Task::isCheck) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                ensureActive()
                record(text, "Couldn’t finish. Check your Flipper and its connection.", emptyList(), false)
            } finally {
                if (request === coroutineContext.job) {
                    pending = null
                    request = null
                    pendingAction = false
                }
            }
        }
        request?.start()
    }

    private fun recordText(prompt: String, reply: String) {
        record(prompt, reply, emptyList(), physical = false, modelReply = true)
    }

    /** Only successful model exchanges in this thread can become provider context. */
    fun converse(question: String) {
        val text = question.trim()
        if (!canConverse || text.isBlank() || text.length > 1000) return
        forge.cancelReview()
        cancelAction()
        if (containsKeyIn(text)) {
            recordText("Question removed", "Your API key belongs in Settings. Ask again without the key.")
            return
        }
        val config = settings
        val turns = textTurns.filterNot { containsKeyIn(it.second) }
            .takeIf { it.size == textTurns.size }.orEmpty()
        pending = text
        textPending = true
        pendingAction = false
        activity = "Waiting for ${config.provider.title}…"
        partialReply = ""
        request = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val running = coroutineContext.job
            try {
                val answer = streaming.reply(turns, text, config, extraProtectedSecret = settingsDraft?.key.orEmpty()) { accumulated ->
                    withContext(Dispatchers.Main.immediate) {
                        if (request === running && !containsKeyIn(accumulated)) {
                            activity = "Writing reply…"
                            partialReply = accumulated
                        }
                    }
                }
                ensureActive()
                if (request !== running) return@launch
                if (containsKeyIn(answer)) {
                    recordText(text, "The provider returned a credential. Reply withheld.")
                } else {
                    textTurns = (turns + listOf("user" to text, "assistant" to answer)).takeLast(8)
                    recordText(text, answer)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (failure: Exception) {
                ensureActive()
                if (request === running) {
                    recordText(text, (failure as? PlanningFailure)?.hint ?: "Couldn’t finish the reply.")
                }
            } finally {
                if (request === coroutineContext.job) {
                    partialReply = ""
                    activity = ""
                    textPending = false
                    pending = null
                    request = null
                }
            }
        }
        request?.start()
    }

    fun cancelQuestion() {
        val prompt = pending ?: return
        if (displayBusy) return
        pending = null
        partialReply = ""
        activity = ""
        val job = request
        request = null
        val action = pendingAction || localShortcut(prompt) != null || catalogCommand(prompt) != null
        pendingAction = false
        cancelAction()
        if (textPending) recordText(prompt, "Stopped")
        else record(prompt, if (action) "Stopped waiting. Check the result before trying again." else "Stopped",
            emptyList(), false)
        textPending = false
        job?.cancel()
    }

    fun demoKey(key: Key) {
        if (demo) acceptKey(key)
    }

    private fun acceptKey(key: Key) {
        if (screen == null || exitRequested) return
        if (displayBusy && (key == Key.OK || key == Key.RIGHT)) return
        val back = key == Key.BACK || key == Key.LEFT
        if (displayBusy && back) backRequested = true
        if (keys?.offer(key) == false && back) endDisplay()
    }

    fun endDisplay() {
        exitRequested = true
        keys?.events?.close()
    }

    fun startDisplay() {
        if (!canSubmit || !supportsDisplay || screen != null || display?.isActive == true) return
        forge.cancelReview()
        cancelAction()
        displayMessage = ""
        displayBusy = true
        val blueprint = forge.pinned
        val menu = Pocket(pin, blueprint?.draft?.compile())
        val channel = rpc
        val link = transport
        val queue = DisplayKeys(blueprint)
        keys = queue
        exitRequested = false
        backRequested = false
        display = viewModelScope.launch {
            var started = false
            try {
                if (!demo) DisplayService.start(app)
                val initial = menu.frame()
                channel?.startScreen(initial)
                started = true
                screen = initial
                screenLabel = menu.description
                screenGuide = menu.guide
                channel?.onButton = ::acceptKey
                displayBusy = false
                for (press in queue.events) {
                    if (exitRequested) break
                    val key = press.key
                    if (menu.reviewing && key == Key.OK && !queue.mayConfirm(press)) continue
                    when (val action = menu.input(key)) {
                        Pocket.Action.Exit -> break
                        Pocket.Action.Ignore -> Unit
                        Pocket.Action.Draw -> if (menu.reviewing) {
                            // Unlike navigation, a review frame must never be coalesced away.
                            show(channel, menu)
                            queue.reviewShown()
                            continue
                        }
                        is Pocket.Action.Deploy -> {
                            if (pending != null || forge.busy) menu.sent(listOf("Phone busy", "Try again"))
                            else {
                                displayBusy = true
                                val prompt = "Forge ${action.file.name}"
                                pending = prompt
                                backRequested = queue.cancelled(press)
                                fun beforeWrite() {
                                    if (exitRequested) throw DisplayStopped()
                                    if (backRequested) throw ReturnToMenu()
                                    if (forge.busy || !queue.stillPinned(forge.pinned) || saving ||
                                        containsKeyIn(action.file.name) ||
                                        containsKeyIn(blueprint?.draft?.content.orEmpty())) throw BlueprintChanged()
                                }
                                try {
                                    show(channel, menu)
                                    beforeWrite()
                                    if (demo) {
                                        menu.sent(listOf("Demo only", "No file written"))
                                        record(prompt, "Demo only. No file was written.", emptyList(), true)
                                    }
                                    else {
                                        val destination = requireNotNull(channel).sendForge(action.file, ::beforeWrite)
                                        menu.sent(listOf("File verified", action.file.name))
                                        record(prompt, "Verified on your Flipper. $destination", emptyList(), true)
                                    }
                                } catch (_: ReturnToMenu) {
                                    // The Back press is in the input queue.
                                } catch (_: BlueprintChanged) {
                                    menu.sent(listOf("Blueprint changed", "Restart controls"))
                                } catch (issue: ForgeTransferError) {
                                    if (keys === queue) record(prompt, issue.message, emptyList(), true)
                                    menu.sent(if ("already exists" in issue.message) listOf("File exists", "Rename on phone")
                                        else listOf("Not verified", "Check SD card"))
                                } finally {
                                    if (keys === queue) {
                                        pending = null
                                        displayBusy = false
                                    }
                                }
                            }
                        }
                        is Pocket.Action.Run -> {
                            if (pending != null) {
                                menu.finish(listOf(CheckResult(Task.LINK, "", listOf("Phone is busy", "OK to retry"))))
                            } else {
                                displayBusy = true
                                backRequested = queue.cancelled(press)
                                val question = menu.title
                                pending = question
                                show(channel, menu)
                                try {
                                    if (exitRequested) break
                                    if (backRequested) throw ReturnToMenu()
                                    val check = newChecks(physical = true)
                                    val results = action.tasks.map { check(it) }
                                    if (exitRequested && action.tasks.all { it.isCheck }) break
                                    menu.finish(results)
                                    record(question, results.joinToString("\n\n") { it.text }, action.tasks, true)
                                } catch (_: ReturnToMenu) {
                                    // A queued Back press will draw the menu. Skip the remaining reads.
                                } finally {
                                    if (keys === queue) {
                                        pending = null
                                        displayBusy = false
                                    }
                                }
                            }
                        }
                    }
                    if (!exitRequested && queue.events.isEmptyForDisplay()) show(channel, menu)
                }
            } catch (_: DisplayStopped) {
                // The in-flight request finished. No later checks or chat entries are started.
            } catch (e: DeviceStatus) {
                displayMessage = if (e.code == 19) "The display is in use. Close other Flipper apps and try again."
                                 else "Display unavailable on this firmware (${e.code})."
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                displayMessage = "Couldn’t update the display. Reconnect and try again."
            } finally {
                if (keys === queue) {
                    displayBusy = true
                    channel?.onButton = null
                    if (started && channel != null && isActive) {
                        try { channel.stopScreen() }
                        catch (e: Exception) {
                            if (e !is DeviceStatus || e.code != 20) link?.abort("Display stopped")
                        }
                    }
                    if (keys === queue) {
                        queue.events.close()
                        keys = null
                        screen = null
                        if (request?.isActive != true) pending = null
                        displayBusy = false
                        if (channel != null) DisplayService.stop(app)
                    }
                }
            }
        }
    }

    private suspend fun show(channel: RpcSession?, menu: Pocket) {
        val frame = menu.frame()
        if (screen.contentEquals(frame)) return
        channel?.draw(frame)
        screenLabel = menu.description
        screenGuide = menu.guide
        screen = frame
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun Channel<DisplayKeys.Press>.isEmptyForDisplay() = isEmpty

internal fun supportsButtons(version: String): Boolean {
    val parts = version.split('.')
    if (parts.size != 2) return false
    val major = parts[0].toIntOrNull() ?: return false
    val minor = parts[1].toIntOrNull() ?: return false
    return (major > 0 && minor >= 0) || (major == 0 && minor >= 22)
}
