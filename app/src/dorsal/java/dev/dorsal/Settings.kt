package dev.dorsal

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween

import android.content.Intent
import android.provider.Settings as AndroidSettings
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import dev.dorsal.agent.*
import okhttp3.HttpUrl.Companion.toHttpUrl

private const val KEY_IN_ADDRESS = "Remove the API key from the address."
private const val KEY_IN_MODEL = "Remove the API key from the model ID."
private const val MODEL_LENGTH = "Use a model ID of 160 characters or fewer."

// The form survives a tab change. Only the saved provider handles questions until Save succeeds.
// Use fixed display names here, never a model ID, credential or URL from either profile.
internal val DorsalModel.assistantNotice: String?
    get() {
        val draft = settingsDraft ?: return null
        val saved = settings
        if (draft == saved) return null
        val destination = when {
            demo -> "Demo runs on device"
            saved.provider == Provider.OFFLINE -> "Still on device"
            saved.provider == Provider.CUSTOM -> if (saved.endpoint.startsWith("http://127.0.0.1"))
                "Using saved local server" else "Using saved custom server"
            else -> "Still using ${saved.provider.title}"
        }
        return "$destination · Unsaved settings"
    }

@Composable
private fun Section(title: String) {
    Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold, fontSize = 19.sp)
}

@Composable
internal fun Settings(model: DorsalModel, home: () -> Unit, pair: () -> Unit, device: () -> Unit,
                      health: () -> Unit, history: () -> Unit, leave: () -> Unit, updates: () -> Unit,
                      active: Boolean = true, usb: () -> Unit = model::connectUsb) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var forget by remember { mutableStateOf(false) }
    val current = model.settings
    val form = model.settingsDraft ?: current
    val notice = model.assistantNotice
    val (provider, name, key, address) = form
    // Keep only error flags across page changes. Never retain an oversized paste or save a truncated key.
    var addressError by rememberSaveable(provider) { mutableStateOf<String?>(null) }
    var modelError by rememberSaveable(provider) { mutableStateOf<String?>(null) }
    var keyCleared by rememberSaveable(provider) { mutableStateOf(false) }
    var identityChanged by rememberSaveable(provider) { mutableStateOf(false) }
    var keyTooLong by rememberSaveable(provider) { mutableStateOf(false) }
    // A pause in the middle of typing is not a completed endpoint or credential.
    var editingAddress by remember(provider) { mutableStateOf(false) }
    var editingKey by remember(provider) { mutableStateOf(false) }
    var keyEditedSinceFocus by remember(provider, active) { mutableStateOf(false) }
    var editedHere by remember(provider, active) { mutableStateOf(false) }
    // Stale IME and tap callbacks can run before the next composition, even when
    // saving finishes immediately. Keep ordinary consecutive keystrokes together.
    var session by remember { mutableIntStateOf(0) }
    val renderedSession = session
    fun canEdit() = active && !model.saving && renderedSession == session
    // Clearing focus on Android 8 can move it back to the API endpoint and reopen the IME.
    // The provider notice remains visible even while Save is disabled or the picker reloads.
    val providerNotice = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    fun finishEditing() {
        if (!canEdit()) return
        providerNotice.requestFocus()
        keyboard?.hide()
    }
    fun edit(change: AgentSettings.() -> AgentSettings) {
        if (canEdit()) model.settingsDraft = (model.settingsDraft ?: model.settings).change()
    }
    // The user may have put the key in a plain field before typing it in the password field.
    // Scrub those copies before dropping the only in-memory reference used to detect them.
    fun AgentSettings.replaceKey(next: String): AgentSettings {
        // A prefix like "s" can match "https". Treat it as unfinished only within one edit session.
        if (this.key.isBlank() || next == this.key ||
            (keyEditedSinceFocus && next.startsWith(this.key))) return copy(key = next)
        val inAddress = containsKeyIn(endpoint) || containsKeyIn(customUrl(endpoint).orEmpty())
        val inModel = containsKeyIn(this.model)
        if (inAddress) addressError = KEY_IN_ADDRESS
        if (inModel) modelError = KEY_IN_MODEL
        return copy(key = next, endpoint = if (inAddress) "" else endpoint, model = if (inModel) "" else this.model,
            certificate = if (inAddress) null else certificate)
    }
    val local = provider == Provider.OFFLINE
    val custom = provider == Provider.CUSTOM
    val url = remember(address) { if (address.isBlank()) null else customUrl(address) }
    val secret = key.trim()
    val modelId = name.trim()
    fun containsKey(value: String) = form.containsKeyIn(value) || current.containsKeyIn(value)
    val keyInAddress = custom && (containsKey(address) || containsKey(url.orEmpty()))
    val keyInModel = containsKey(name)
    // A prefix like "s" briefly matches "https" and "studio". Suppress only the warning
    // for a draft in progress. A matching key still blocks both Save and discovery.
    val typingKey = editingKey && keyEditedSinceFocus
    val showAddressWarning = keyInAddress &&
        (!typingKey || current.containsKeyIn(address) || current.containsKeyIn(url.orEmpty()))
    val keyIssue = when {
        keyTooLong -> "Use an API key of 1,024 characters or fewer."
        secret.any { it !in '!'..'~' } -> "Check the API key for spaces or invalid characters."
        else -> null
    }
    val modelIssue = when {
        modelError != null -> modelError
        keyInModel && (!typingKey || current.containsKeyIn(name)) -> KEY_IN_MODEL
        custom && modelId.isEmpty() -> "Enter the model ID from your server."
        modelId.length > 160 -> MODEL_LENGTH
        modelId.isNotEmpty() && !provider.acceptsModel(modelId) ->
            if (custom) "Use visible characters on one line." else "Use a model ID without spaces."
        else -> null
    }
    val valid = local || ((custom || secret.isNotEmpty()) && keyIssue == null && modelIssue == null && !keyInModel &&
        (!custom || (addressError == null && url != null && !keyInAddress)))
    val generating = model.forge.generating
    val canSave = valid && !model.saving && model.pending == null && !generating && active
    fun save() {
        if (!canSave || !canEdit() || model.forge.generating || model.pending != null ||
            (model.settingsDraft ?: model.settings) != form ||
            (!local && (addressError != null || modelError != null || keyTooLong))) return
        session++
        focus.clearFocus()
        keyboard?.hide()
        model.save(if (local) AgentSettings() else AgentSettings(provider, modelId, secret,
            if (custom) url.orEmpty() else "", if (custom) form.certificate else null), home)
    }
    fun replaceAddress(value: String, expected: AgentSettings? = null) {
        edit {
            if (this.provider != Provider.CUSTOM || endpoint == value ||
                (expected != null && this != expected)) return@edit this
            editedHere = true
            val target = customUrl(value)
            addressError = when {
                value.length > 2048 -> "Use an API endpoint of 2,048 characters or fewer."
                containsKeyIn(value) || containsKey(value) || containsKeyIn(target.orEmpty()) ||
                    containsKey(target.orEmpty()) -> KEY_IN_ADDRESS
                else -> null
            }
            val next = copy(endpoint = if (addressError == null) value else "")
            if (addressError == null && target != null && target == customUrl(endpoint)) next
            else {
                if (this.key.isNotBlank()) {
                    keyCleared = true
                    identityChanged = false
                }
                keyTooLong = false
                next.copy(certificate = null).replaceKey("")
            }
        }
    }
    // The bottom action stays beside the disclosure. The same validation also
    // drives a fixed action while editing, even when discovery fills the page.
    val short = windowHeight < 440.dp
    Row(Modifier.fillMaxWidth().heightIn(min = if (short) 56.dp else 72.dp)
        .padding(vertical = if (short) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Settings", Modifier.weight(1f).semantics { heading() },
            fontSize = 30.sp, letterSpacing = (-.6).sp, lineHeight = 36.sp, fontWeight = FontWeight.SemiBold)
        if (notice != null && !model.saving) {
            if (LocalDensity.current.fontScale >= 1.4f)
                Round(Glyph.Check, "Save assistant", ::save, filled = true, enabled = canSave)
            else FrostButton(::save, enabled = canSave, tone = FrostTone.ACTION) { Text("Save") }
        }
    }
    if (model.settingsError.isNotEmpty()) Text(model.settingsError,
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Section("Flipper Zero")
        Group {
            if (model.live) {
                val status = if (model.demo) "Demo · sample data" else listOfNotNull(
                    model.momentum, if (model.isUsb) "Connected over USB" else if (model.momentum == null) "Connected" else null,
                    model.readings?.battery?.let { "$it% at connection" }).joinToString(" · ")
                Option(if (model.isUsb) Glyph.Usb else Glyph.Flipper, if (model.demo) "Demo device" else model.current?.name ?: "Flipper Zero",
                    status, action = device)
            } else if (model.connecting) Option(if (model.isUsb) Glyph.Usb else Glyph.Bluetooth, "Connecting…", model.notice, action = device)
            else Option(Glyph.Bluetooth, "Pair a Flipper", "Scan for nearby devices", action = pair)
            if (!model.live && !model.connecting) UsbOption(usb)
            Option(Glyph.Summary, "Health check",
                if (model.live) "Battery, storage, firmware, clock and link" else "Connect a Flipper to check its health",
                action = health)
            if (model.demo) Option(Glyph.Back, "Exit demo", action = leave)
            else {
                if (model.online) Option(if (model.isUsb) Glyph.Usb else Glyph.Bluetooth, "Disconnect", action = leave)
                if (!model.isUsb) Option(Glyph.Retry, "Clear pairing", "Forget a device in Android settings") { forget = true }
            }
        }
        Row(Modifier.fillMaxWidth().animateContentSize(tween(180)), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Section("Assistant")
                if (notice != null) Text(notice, Modifier.padding(top = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                    fontSize = 14.sp, lineHeight = 19.sp, color = accent)
            }
            if (notice != null) {
                Spacer(Modifier.width(8.dp))
                FrostButton({
                    if (!canEdit() || model.settingsDraft != form) return@FrostButton
                    session++
                    focus.clearFocus()
                    editedHere = false
                    addressError = null
                    modelError = null
                    keyCleared = false
                    identityChanged = false
                    keyTooLong = false
                    model.settingsDraft = null
                }, enabled = !model.saving) { Text("Discard") }
            }
        }
        Group(Modifier.selectableGroup()) {
            Provider.entries.forEach { item ->
                val selected = item == provider
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).groupItem(selected = selected)
                    .selectable(selected = selected, enabled = !model.saving, role = Role.RadioButton) {
                        if (!selected && canEdit()) {
                            session++
                            model.settingsDraft = if (item == current.provider) null else AgentSettings(item)
                        }
                    }
                    .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.title, Modifier.weight(1f),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (selected) MaterialTheme.colorScheme.onTertiaryContainer else ink)
                    if (selected) Mark(Glyph.Check, accent)
                }
            }
        }
        // Keep Save and the rows below it attached to the form as providers, model
        // results and error hints change. The text fields keep their focus and selection.
        Column(Modifier.fillMaxWidth().animateContentSize(tween(180)),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(when (provider) {
                Provider.OFFLINE -> if (current.provider != Provider.OFFLINE)
                    "Save to run the assistant on this phone."
                    else "Common questions and commands run on this phone. No API key needed."
                Provider.OPENAI -> "Uses the OpenAI API. A ChatGPT subscription does not cover API usage."
                Provider.CUSTOM -> if (model.demo) "Leave demo to look up models."
                    else "Enter your server’s API address. Tap Next to find models or save a model ID directly."
                else -> if (provider == current.provider)
                    "Typed questions go to ${provider.title}. Provider charges may apply."
                    else "Save to send questions to ${provider.title}. Provider charges may apply."
            }, color = detail)
            if (!local) {
                val shape = RoundedCornerShape(20.dp)
                val colors = fieldColors()
                if (custom) TextField(address, { replaceAddress(it) },
                    Modifier.fillMaxWidth().onFocusChanged { editingAddress = it.isFocused },
                    enabled = !model.saving, shape = shape, colors = colors, label = { Text("API endpoint") },
                    placeholder = { Text("https://example.com/v1") },
                    supportingText = { Text(addressError ?: when {
                        showAddressWarning -> KEY_IN_ADDRESS
                        address.isBlank() -> "HTTPS, or HTTP on Tailscale or localhost"
                        url == null -> "Enter an HTTPS address or use HTTP with a Tailscale name, IP or localhost. No credentials; only api-version in the query."
                        keyInAddress -> "API base URL or full endpoint"
                        url.startsWith("http://") && !url.startsWith("http://127.0.0.1") ->
                            "Requests go to $url\nHTTP relies on Tailscale to protect your key and prompts."
                        else -> "Requests go to $url"
                    }) },
                    isError = addressError != null || (address.isNotBlank() && (url == null || showAddressWarning)),
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next))
                if (custom && keyCleared && form != current) Text(
                    if (identityChanged) "Forgetting the certificate cleared your API key. Re-enter it or save without a key."
                    else "Changing the endpoint cleared your API key. Re-enter it or save without a key.",
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = detail)
                TextField(name, { edit {
                    // Typing a manual ID supersedes pending auto-discovery. Editing the
                    // server or key again, or choosing Refresh, can start a new lookup.
                    if (this.model != it) editedHere = false
                    modelError = when {
                        it.length > 160 -> MODEL_LENGTH
                        containsKeyIn(it) || containsKey(it) -> KEY_IN_MODEL
                        else -> null
                    }
                    copy(model = if (modelError == null) it else "")
                } }, Modifier.fillMaxWidth(),
                    enabled = !model.saving, shape = shape, colors = colors,
                    label = { Text(if (custom) "Model ID" else "Model · optional") },
                    supportingText = { Text(modelIssue ?: if (custom) "Choose a model that supports tools." else "Default · ${provider.defaultModel}") },
                    isError = modelIssue != null && (modelError != null || name.isNotEmpty()),
                    singleLine = true, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
                if (!custom && modelError != null) FrostButton({ modelError = null }, enabled = !model.saving) {
                    Text("Use default model")
                }
                TextField(key, { edit {
                    // A late IME callback from the old field must never bind its key to a new URL.
                    if (this.provider != form.provider || endpoint != address || certificate != form.certificate)
                        return@edit this
                    if (this.key != it) editedHere = true
                    keyTooLong = it.length > 1024
                    if (!keyTooLong && it.isNotBlank()) keyCleared = false
                    // Backspacing "st" or replacing its last character while typing should leave
                    // "studio" intact. Refocus, clearing a pasted key and URL changes still scrub.
                    val last = this.key.lastIndex
                    val correcting = keyEditedSinceFocus && last >= 0 &&
                        it.length in last..this.key.length && it.regionMatches(0, this.key, 0, last)
                    val next = if (correcting) copy(key = it) else replaceKey(if (keyTooLong) "" else it)
                    if (this.key != next.key) keyEditedSinceFocus = editingKey
                    next
                } }, Modifier.fillMaxWidth().onFocusChanged {
                    editingKey = it.isFocused
                    if (!editingKey) keyEditedSinceFocus = false
                },
                    enabled = !model.saving, shape = shape, colors = colors,
                    label = { Text(when (provider) {
                        Provider.CUSTOM -> "API key · optional"
                        Provider.OPENAI -> "OpenAI API key"
                        else -> "${provider.title} API key"
                    }) }, isError = keyIssue != null, singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
                        imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (editingKey) finishEditing() }))
                if (keyIssue != null) Text(keyIssue, color = MaterialTheme.colorScheme.error)
                if (custom && keyTooLong) FrostButton({ keyTooLong = false }, enabled = !model.saving) {
                    Text("Continue without a key")
                }
                if (active && custom && !model.demo && !model.saving && url != null && addressError == null &&
                    keyIssue == null && modelError != KEY_IN_MODEL) {
                    if (form.certificate != null) FrostButton({
                        finishEditing()
                        edit {
                            if (this != form) return@edit this
                            editedHere = true
                            if (this.key.isNotBlank()) {
                                identityChanged = true
                                keyCleared = true
                            }
                            copy(certificate = null).replaceKey("")
                        }
                    }) { Text("Forget server certificate") }
                    if (!keyInAddress && !keyInModel) ModelPicker(model.discovery, form, current, editedHere, editingAddress || editingKey,
                        ::finishEditing, approve = { pin ->
                            edit {
                                if (this != form || !pin.matches(url.toHttpUrl())) return@edit this
                                editedHere = true
                                copy(certificate = pin)
                            }
                        }, useHost = { host ->
                            replaceAddress(url.toHttpUrl().newBuilder().host(host).build().toString(), form)
                        }) { id ->
                        edit {
                            if (this != form) return@edit this
                            modelError = null
                            copy(model = id)
                        }
                    } else if (typingKey) RefreshModels(enabled = false) {}
                }
                Text("The provider receives your current chat or Forge request and tool definitions. Saved chats, blueprints and readings stay local. Saving replaces the previous provider key.",
                    Modifier.focusRequester(providerNotice).focusable(),
                    fontSize = 14.sp, lineHeight = 20.sp, color = detail)
            } else if (current.key.isNotBlank()) Text("Saving removes your ${current.provider.title} key.", color = detail)
        }
        if (model.demo && notice == null) Text("Demo questions always run on device.", color = detail)
        if (generating) Text("Finish or stop the request in Forge before saving.", color = detail)
        if (model.pending != null) Text("Wait for the current device task to finish before saving.", color = detail)
        Primary(if (model.saving) "Please wait…" else "Save settings", enabled = canSave, action = ::save)
        if (model.pin.isNotEmpty()) {
            Section("Pinned checks")
            Text(model.pin.joinToString { it.title }, color = detail)
            if (model.screen == null) FrostButton({ model.changePin(emptyList()) }) { Text("Unpin checks") }
            else Text("Stop Flipper controls to change your pin.", color = detail)
        }
        Section("On this phone")
        Group {
            Option(Glyph.History, "Chat history", "Up to 100 saved chats with 200 turns each. Demo chats disappear when you exit the demo.", action = history)
            Option(Glyph.Save, "Updates", "Dorsal ${model.updates.currentVersion}", action = updates)
        }
        if (model.demo && model.messages.isNotEmpty()) FrostButton({ model.newChat(); home() }) { Text("New demo chat") }
    }
    if (forget) AlertDialog(onDismissRequest = { forget = false },
        title = { Text("Clear pairing") },
        text = { Text("Dorsal will disconnect. In Android Bluetooth settings, select your Flipper and tap Forget. On your Flipper, open Settings → Bluetooth and forget the paired phone. Saved chats stay on this phone.") },
        confirmButton = {
            FrostButton({
                forget = false
                model.disconnect()
                runCatching { context.startActivity(Intent(AndroidSettings.ACTION_BLUETOOTH_SETTINGS)) }
                    .onFailure { context.openSettings(Remedy.BLUETOOTH) }
            }) { Text("Open Bluetooth") }
        }, dismissButton = { FrostButton({ forget = false }) { Text("Cancel") } })
}

@Composable
internal fun HealthPage(model: DorsalModel, queued: Boolean, home: () -> Unit) {
    val reading = model.health
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(if (model.demo) "Demo · sample data" else model.current?.name ?: "Flipper Zero",
            color = detail, fontWeight = FontWeight.Medium)
        if (queued || model.pending != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(if (model.pending == "Health check") "Reading your Flipper…" else "Waiting for the current task.", color = detail)
        } else if (reading != null) {
            Group(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                val rows = if (model.demo && reading.tasks.isNotEmpty()) Task.basic.map { example(it).text }
                    else reading.reply.split("\n\n")
                rows.forEachIndexed { index, row ->
                    Row(Modifier.fillMaxWidth().groupItem().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        val task = Task.basic.getOrNull(index)
                        Mark(if (model.isUsb && task == Task.LINK) Glyph.Usb else task?.icon ?: Glyph.Summary, accent)
                        Spacer(Modifier.width(16.dp))
                        Text(row)
                    }
                }
            }
            Text("This report is also in your chat.", color = detail)
        }
        Primary(if (reading == null) "Run health check" else "Check again", Glyph.Summary,
            enabled = !queued && model.canSubmit) { model.ask("Health check", listOf(Task.SUMMARY)) }
        if (reading != null && !queued && model.pending == null) FrostButton(home) { Text("View chat") }
    }
}
