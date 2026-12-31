package dev.dorsal

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import dev.dorsal.agent.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ForgeType.icon get() = when (this) {
    ForgeType.REMOTE -> Glyph.Remote
    ForgeType.QR -> Glyph.Code
    ForgeType.NFC -> Glyph.Tag
}

@Composable
private fun SectionLabel(label: String) {
    Text(label, Modifier.semantics { heading() }, fontSize = 19.sp, lineHeight = 25.sp,
        letterSpacing = (-.35).sp, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun ForgePage(model: DorsalModel, pair: () -> Unit, usb: () -> Unit, display: () -> Unit,
                       active: Boolean = true) {
    val forge = model.forge
    val value = forge.draft
    val badUsb = forge.badUsbDraft
    val focus = LocalFocusManager.current
    var confirm by remember { mutableStateOf("") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) {
        forge.export(it)
    }
    fun close() {
        focus.clearFocus()
        if (forge.dirty) confirm = "discard" else forge.close()
    }
    BackHandler(active && (value != null || badUsb != null || forge.generating)) {
        if (forge.generating) forge.stopGenerating()
        else if (!forge.busy) {
            if (value == null && badUsb != null) {
                focus.clearFocus()
                forge.close()
            } else close()
        }
    }
    if (value == null) {
        if (badUsb == null) ForgeHome(model, usb)
        else BadUsbEditor(model, badUsb, pair, usb, active)
        if (active) ForgeReviewDialog(model, forge)
        return
    }
    fun saveFile() {
        val name = forge.beginExport(model.settings) ?: return
        try { export.launch(name) }
        catch (_: Exception) { forge.export(null, failed = true) }
    }
    val activePin = forge.saved != null && forge.pinned == forge.saved
    val running = model.screen != null || model.displayBusy
    val locked = activePin && running
    val result = remember(value) { runCatching { value.compile() } }
    val file = result.getOrNull()
    val badTitle = file == null && !ForgeFile.validTitle(value.title)
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Round(Glyph.Back, "Close blueprint", ::close, enabled = !forge.busy)
        Text("Blueprint", Modifier.weight(1f).padding(horizontal = 12.dp).semantics { heading() },
            fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
        Round(Glyph.Save, "Export file", ::saveFile, enabled = !forge.busy && !model.saving && file != null)
    }
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = 8.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextField(value.title, { if (it.length <= 30) forge.edit(value.copy(title = it)) },
            Modifier.fillMaxWidth(), singleLine = true, label = { Text("File name") }, isError = badTitle,
            suffix = { Text(".${value.type.extension}") }, enabled = !forge.busy,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            shape = RoundedCornerShape(20.dp), colors = fieldColors())
        if (badTitle) Feedback(result.exceptionOrNull()?.message ?: "Check the file name.", true)
        if (value.type == ForgeType.REMOTE) RemoteEditor(value, !forge.busy, forge::edit)
        else CardEditor(value, file, !badTitle, !forge.busy, forge::edit)
        if (file == null && !badTitle && (value.type == ForgeType.REMOTE || value.content.isNotEmpty())) {
            Feedback(result.exceptionOrNull()?.message ?: "Check the fields.", true)
        }
        if (file != null) Inspector(file)
        if (locked) Text("Stop Flipper controls to change the pinned file.", color = detail)
        val valid = file != null && !model.saving && !forge.busy
        if (forge.dirty) Primary("Save blueprint", Glyph.Bookmark, valid && forge.ready && !locked) {
            focus.clearFocus()
            forge.save(model.settings)
        }
        if (!model.live) {
            // Connecting never transfers a file. Return to this draft for a separate Send.
            ConnectionOptions(
                bluetooth = { focus.clearFocus(); pair() },
                usb = { focus.clearFocus(); usb() },
                enabled = active && !model.connecting && !forge.busy
            )
        } else {
            val action = when {
                running -> "View Flipper controls"
                model.demo -> "Try sending in demo"
                model.isUsb -> "Send by USB"
                else -> "Send to Flipper"
            }
            val send = {
                focus.clearFocus()
                if (running) display() else model.sendBlueprint()
            }
            // Returning to an open controls menu never submits the draft.
            val allowed = active && (running || (valid && model.canSubmit))
            if (forge.dirty) Secondary(send, Modifier.fillMaxWidth().heightIn(min = 52.dp),
                enabled = allowed) { Text(action, fontSize = 16.sp) }
            else Primary(action, if (model.isUsb && !running) Glyph.Usb else Glyph.Flipper, allowed, send)
            if ((value.type == ForgeType.NFC || value.type == ForgeType.REMOTE) && file != null) {
                val emulate = active && valid && model.canSubmit && !running
                if (forge.emulation != null && !model.demo) {
                    val nfc = forge.nfcEmulation
                    Secondary({ focus.clearFocus(); model.stopForgeEmulation() },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = emulate) {
                        Text(if (nfc) "Stop NFC emulation" else "Stop Infrared remote")
                    }
                    Text(if (nfc) "NFC emulation is running on your Flipper. Stop it here when you are done."
                        else "Infrared remote is loaded on your Flipper. Stop it here when you are done.",
                        color = detail, fontSize = 13.sp)
                } else {
                    Secondary({ focus.clearFocus(); model.emulateBlueprint() },
                        Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = emulate) {
                        Text(if (model.demo) "Try emulating in demo" else "Emulate on Flipper")
                    }
                    if (!model.demo) Text(
                        if (value.type == ForgeType.NFC)
                            "Requires the compact RPC NFC app and the exact card already saved on your Flipper."
                        else "Requires the RPC Infrared app and the exact remote already saved on your Flipper. Buttons need a separate approved action.",
                        color = detail, fontSize = 13.sp)
                }
            }
        }
        var revision by remember(forge.editorId) { mutableStateOf("") }
        val provider = model.settings.provider.takeUnless { model.demo || it == Provider.OFFLINE }
        val editable = active && !forge.busy && !model.saving
        Text(if (value.type == ForgeType.REMOTE) "Try “Keep only Power and Mute” or “Switch to LG”."
            else "Try “Set text to Hello” or “Rename to Home”.", color = detail)
        TextField(revision, {
            forge.revisionPreview?.let(forge::discardRevision)
            revision = it
        }, Modifier.fillMaxWidth(),
            label = { Text(if (provider == null) "Revise on this phone" else "Request a change") },
            placeholder = { Text("Rename to Home") },
            enabled = editable, shape = RoundedCornerShape(20.dp), colors = fieldColors())
        Secondary({
            focus.clearFocus()
            revision = forge.revise(revision, model.settings)
        }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = editable && revision.isNotBlank()) {
            Text("Apply")
        }
        if (provider != null) {
            Text("Ask ${provider.title} sends this draft and request. Apply stays local.",
                color = detail, fontSize = 13.sp)
            Secondary({
                focus.clearFocus()
                forge.reviseWithProvider(revision, model.settings, model.demo) { revision = "" }
            }, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = editable && file != null && revision.isNotBlank()) {
                Text("Ask ${provider.title}")
            }
            forge.revisionPreview?.let { preview ->
                val next = preview.candidate
                Feedback("Proposed changes · Not applied")
                if (next.title != value.title) Text("Title: ${next.title}")
                if (next.content != value.content) Text("Text: ${next.content}")
                if (next.profile != value.profile) Text("TV: ${next.profile.label}")
                if (next.buttons != value.buttons) Text("Buttons: ${next.buttons.joinToString()}")
                Secondary({ forge.acceptRevision(preview, model.settings) },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = editable) { Text("Apply changes") }
                Secondary({ forge.discardRevision(preview) },
                    Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = editable) { Text("Discard changes") }
            }
        }
        ForgeStatus(forge)
        if (forge.saved != null && !forge.busy) {
            Group {
                if (!forge.dirty && !running) Option(Glyph.Pin, if (activePin) "Unpin from Flipper" else "Pin to Flipper",
                    if (activePin) "Pinned for this phone session" else "Add to the physical controls menu") { forge.pin() }
                Option(Glyph.Copy, "Duplicate blueprint") { forge.duplicate() }
                if (!locked) Option(Glyph.Trash, "Delete blueprint") { confirm = "delete" }
            }
            if (activePin && !running && model.live && model.supportsDisplay && !forge.dirty) {
                FrostButton(display, enabled = model.canSubmit) { Text("Open Flipper controls") }
            }
        }
        if (forge.history.isNotEmpty()) {
            Text("Recent exchanges · Closing clears this list. Requests from Chat remain in Chat.", color = detail, fontSize = 13.sp)
            forge.history.asReversed().forEach { turn ->
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("You: ${turn.request}", color = detail)
                    Text("Forge: ${turn.reply}", fontWeight = FontWeight.Medium)
                }
            }
        }
    }
    if (active) ForgeReviewDialog(model, forge)
    if (confirm.isNotEmpty()) {
        val deletion = confirm == "delete"
        AlertDialog(onDismissRequest = { confirm = "" },
            title = { Text(if (deletion) "Delete blueprint?" else "Discard changes?") },
            text = { Text(if (deletion) "This removes the copy on your phone. Files on your Flipper stay in place."
                else "You’ll lose the changes you haven’t saved on this phone.") },
            confirmButton = { FrostButton({
                confirm = ""
                if (deletion) forge.delete() else forge.close()
            }) { Text(if (deletion) "Delete" else "Discard", color = MaterialTheme.colorScheme.error) } },
            dismissButton = { FrostButton({ confirm = "" }) { Text("Cancel") } })
    }
}

@Composable
private fun ForgeReviewDialog(model: DorsalModel, forge: ForgeStudio) {
    val review = forge.review ?: return
    val emulateType = when (review.file.folder) {
        "/ext/nfc" -> ForgeType.NFC
        "/ext/infrared" -> ForgeType.REMOTE
        else -> null
    }
    val cancel = { forge.cancelReview(review) }
    DisposableEffect(review) { onDispose(cancel) }
    AlertDialog(onDismissRequest = cancel,
        title = { Text(when {
            review.emulate && emulateType == ForgeType.REMOTE -> "Load IR remote on Flipper?"
            review.emulate -> "Emulate NFC card on Flipper?"
            review.badUsb -> "Save BadUSB script to Flipper?"
            else -> "Send to Flipper?"
        }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (review.badUsb) {
                    Text("This only writes the script to storage. Dorsal will not run it.")
                }
                if (review.emulate) {
                    Text(if (emulateType == ForgeType.REMOTE)
                        "Dorsal will open Infrared and load this saved remote. The exact file must already be on your Flipper. No infrared is sent until you approve a button action."
                    else "Dorsal will open NFC and load this saved card. The exact file must already be on your Flipper. Reader readback and hardware approval are not verified.")
                }
                Text("${review.file.path} · ${review.file.size} B", fontWeight = FontWeight.SemiBold)
                Text(review.file.text, fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
            }
        },
        confirmButton = { FrostButton({ model.confirmBlueprint(review) }, enabled = model.canSubmit) {
            Text(when {
                review.emulate && emulateType == ForgeType.REMOTE -> "Load remote"
                review.emulate -> "Start emulation"
                review.badUsb -> "Save script"
                else -> "Confirm"
            })
        } },
        dismissButton = { FrostButton(cancel) { Text("Cancel") } })
}

@Composable
private fun Feedback(text: String, error: Boolean = false) {
    Text(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        fontSize = 14.sp, lineHeight = 20.sp, color = if (error) MaterialTheme.colorScheme.error else accent)
}

@Composable
private fun ForgeStatus(studio: ForgeStudio) {
    if (studio.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Feedback(studio.progress)
        if (studio.generating) FrostButton(studio::stopGenerating) { Text("Cancel") }
    }
    if (studio.error.isNotBlank()) Feedback(studio.error, true)
    if (studio.message.isNotBlank()) Feedback(studio.message)
    if (!studio.ready && !studio.busy) FrostButton(studio::load) { Text("Reload blueprints") }
}

@Composable
private fun ForgeHome(model: DorsalModel, usb: () -> Unit) {
    val studio = model.forge
    val focus = LocalFocusManager.current
    val notice = model.assistantNotice
    val onPhone = model.demo || model.settings.provider == Provider.OFFLINE
    val allowed = !studio.busy && !model.saving && studio.prompt.isNotBlank()
    fun generate() {
        if (!allowed) return
        focus.clearFocus()
        studio.generate(model.settings, model.demo)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 72.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Forge", Modifier.weight(1f).semantics { heading() }, fontSize = 30.sp, lineHeight = 36.sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = (-.6).sp)
            if (model.live || model.connecting) Dolphin(50.dp)
            else UsbShortcut { focus.clearFocus(); usb() }
        }
        Text("What would you like to make?", fontSize = 21.sp, lineHeight = 27.sp,
            fontWeight = FontWeight.Medium, letterSpacing = (-.4).sp)
        Spacer(Modifier.height(12.dp))
        Frost(Modifier.fillMaxWidth()) {
            TextField(studio.prompt, { if (it.length <= 1000) studio.prompt = it },
                Modifier.fillMaxWidth().semantics {
                    contentDescription = "Forge request"
                    if (notice != null) stateDescription = notice
                },
                placeholder = { Text("Try “A Sony TV remote with volume and mute”", color = detail) },
                minLines = 2, maxLines = 4, enabled = !studio.busy,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { generate() }),
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent, disabledIndicatorColor = Color.Transparent))
            Row(Modifier.padding(start = 16.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(notice ?: if (onPhone) "On device" else "Sends this request to ${model.settings.provider.title}",
                    Modifier.weight(1f), fontSize = 14.sp, lineHeight = 19.sp,
                    color = if (notice == null) detail else accent)
                Round(Glyph.Arrow, "Create blueprint", ::generate, filled = true, enabled = allowed)
            }
        }
        ForgeStatus(studio)
        Spacer(Modifier.height(24.dp))
        SectionLabel("Start with a template")
        Spacer(Modifier.height(10.dp))
        Group {
            for (type in ForgeType.entries) {
                val info = when (type) {
                    ForgeType.REMOTE -> "Samsung, LG or Sony"
                    ForgeType.QR -> "Display a message or link"
                    ForgeType.NFC -> "Share a note with a tap"
                }
                Option(type.icon, type.label, info) {
                    focus.clearFocus()
                    studio.open(ForgeDraft.template(type))
                }
            }
            Option(Glyph.Save, "BadUSB script", "Save a script file. Dorsal never runs it.") {
                focus.clearFocus()
                studio.openBadUsb()
            }
        }
        Spacer(Modifier.height(24.dp))
        SectionLabel("Saved blueprints")
        Spacer(Modifier.height(10.dp))
        if (studio.items.isEmpty()) {
            if (studio.ready) Text("Your saved designs will appear here, even when you’re offline.",
                color = detail, fontSize = 15.sp, lineHeight = 21.sp)
        } else Group {
            for (item in studio.items) {
                val subtitle = item.draft.type.label + if (studio.pinned == item) " · Pinned" else ""
                Option(item.draft.type.icon, item.draft.title, subtitle) {
                    focus.clearFocus()
                    studio.open(item.draft, item)
                }
            }
        }
    }
}

@Composable
private fun BadUsbEditor(model: DorsalModel, draft: BadUsbDraft, pair: () -> Unit, usb: () -> Unit,
                         active: Boolean) {
    val forge = model.forge
    val focus = LocalFocusManager.current
    val result = remember(draft) { runCatching { draft.compile() } }
    val file = result.getOrNull()
    val enabled = active && !forge.busy && !model.saving
    Row(Modifier.fillMaxWidth().heightIn(min = 68.dp), verticalAlignment = Alignment.CenterVertically) {
        Round(Glyph.Back, "Close BadUSB script", { focus.clearFocus(); forge.close() }, enabled = !forge.busy)
        Text("BadUSB script", Modifier.weight(1f).padding(horizontal = 12.dp).semantics { heading() },
            fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.SemiBold)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextField(draft.name, { if (it.length <= 30) forge.editBadUsb(draft.copy(name = it)) },
            Modifier.fillMaxWidth(), singleLine = true, label = { Text("File name") }, suffix = { Text(".txt") },
            enabled = enabled, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            shape = RoundedCornerShape(20.dp), colors = fieldColors())
        TextField(draft.script, {
                if (it.length <= 8192) forge.editBadUsb(draft.copy(script = it))
            }, Modifier.fillMaxWidth(), label = { Text("Script") }, enabled = enabled, minLines = 4, maxLines = 10,
            textStyle = LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp),
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            shape = RoundedCornerShape(20.dp), colors = fieldColors())
        Text("${draft.script.encodeToByteArray().size} of 4096 bytes", color = detail, fontSize = 14.sp, lineHeight = 20.sp)
        Text("Saves a .txt script to /ext/badusb. Dorsal does not run it.", color = detail, fontSize = 14.sp, lineHeight = 20.sp)
        if (file == null && (draft.name.isNotBlank() || draft.script.isNotBlank())) {
            Feedback(result.exceptionOrNull()?.message ?: "Check the script.", true)
        }
        if (file != null) Inspector(file)
        ForgeStatus(forge)
        val valid = file != null && enabled
        if (!model.live) {
            ConnectionOptions(
                bluetooth = { focus.clearFocus(); pair() },
                usb = { focus.clearFocus(); usb() },
                enabled = active && !model.connecting && !forge.busy
            )
        } else if (model.screen != null || model.displayBusy) {
            Text("Stop Flipper controls before saving a script.", color = detail)
        } else {
            val action = when {
                model.demo -> "Try saving in demo"
                model.isUsb -> "Save script by USB"
                else -> "Save script to Flipper"
            }
            Primary(action, if (model.isUsb) Glyph.Usb else Glyph.Flipper, valid && model.canSubmit) {
                focus.clearFocus()
                model.sendBadUsb()
            }
        }
    }
}

@Composable
private fun RemoteEditor(draft: ForgeDraft, enabled: Boolean, edit: (ForgeDraft) -> Unit) {
    val profile = draft.profile
    val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.4f
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        for (tv in TvProfile.entries) {
            val active = tv == profile
            val fit = if (large) Modifier else Modifier.weight(if (tv == TvProfile.SAMSUNG) 1.45f else 1f)
            Box(fit.sizeIn(minHeight = 48.dp, minWidth = 48.dp)
                .frosted(if (active) FrostTone.ACTION else FrostTone.CONTROL)
                .selectable(active, enabled, Role.RadioButton) {
                    edit(draft.copy(profile = tv, title = if (draft.title == "${profile.label} TV") "${tv.label} TV" else draft.title))
                }.padding(vertical = 8.dp, horizontal = if (large) 10.dp else 4.dp), contentAlignment = Alignment.Center) {
                Text(tv.label, fontSize = 15.sp, color = if (active) MaterialTheme.colorScheme.onPrimary else ink,
                    fontWeight = FontWeight.Medium)
            }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        SectionLabel("Buttons")
        Spacer(Modifier.weight(1f))
        FrostButton({ edit(draft.copy(buttons = if (draft.buttons.size == profile.buttons.size) emptyList()
            else profile.buttons)) }, enabled = enabled) {
            Text(if (draft.buttons.size == profile.buttons.size) "Clear all" else "Select all")
        }
    }
    Group {
        profile.buttons.forEach { label ->
            val active = label in draft.buttons
            Row(Modifier.fillMaxWidth().groupItem(selected = active).heightIn(min = 48.dp)
                .toggleable(active, enabled, Role.Checkbox) {
                    val next = if (active) draft.buttons - label else draft.buttons + label
                    edit(draft.copy(buttons = profile.buttons.filter { it in next }))
                }.padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(label, Modifier.weight(1f))
                if (active) Mark(Glyph.Check, accent, 20.dp)
            }
        }
    }
}

internal fun qrMatrix(content: String): BitMatrix = QRCodeWriter().encode(
    content, BarcodeFormat.QR_CODE, 1, 1, mapOf(EncodeHintType.MARGIN to 4)
)

@Composable
private fun CardEditor(draft: ForgeDraft, file: ForgeFile?, validTitle: Boolean, enabled: Boolean, edit: (ForgeDraft) -> Unit) {
    val focus = LocalFocusManager.current
    val qr = draft.type == ForgeType.QR
    TextField(draft.content, {
        if (it.length <= 256 || it.length < draft.content.length) edit(draft.copy(content = it))
    },
        Modifier.fillMaxWidth(), label = { Text("Text or HTTPS link") },
        singleLine = true, shape = RoundedCornerShape(20.dp), colors = fieldColors(),
        enabled = enabled, isError = file == null && draft.content.isNotEmpty() && validTitle,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
    Text("${draft.content.encodeToByteArray().size} of 128 bytes · " + if (qr) "Printable ASCII" else "UTF-8",
        color = detail, fontSize = 14.sp, lineHeight = 20.sp)
    if (!qr && draft.content.any { it.code > 127 }) {
        Text("Phones can read this text. Your Flipper may show the note in hexadecimal.",
            color = detail, fontSize = 14.sp, lineHeight = 20.sp)
    }
    if (file == null) return
    if (qr) {
        val bitmap by produceState<BitMatrix?>(null, draft.content) {
            value = null
            value = withContext(Dispatchers.Default) { qrMatrix(draft.content) }
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val matrix = bitmap
            Spacer(Modifier.size(188.dp).clip(RoundedCornerShape(20.dp)).background(Color.White)
                .semantics { contentDescription = "QR preview" }.drawWithCache {
                    val shape = Path()
                    if (matrix != null) {
                        val unit = (size.minDimension / matrix.width).toInt().coerceAtLeast(1)
                        val start = ((size.minDimension - matrix.width * unit) / 2).toInt()
                        for (y in 0 until matrix.height) for (x in 0 until matrix.width) if (matrix[x, y]) {
                            val left = (start + x * unit).toFloat()
                            val top = (start + y * unit).toFloat()
                            shape.addRect(Rect(left, top, left + unit, top + unit))
                        }
                    }
                    onDrawBehind { drawPath(shape, Color.Black) }
                })
        }
        Text("Open the QRCode app on your Flipper to display this file.", color = detail, fontSize = 14.sp, lineHeight = 20.sp)
    } else {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
            .background(Color(0xff174a5b)).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Mark(Glyph.Tag, Color.White, 30.dp)
            Text(draft.content, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun Inspector(file: ForgeFile) {
    var open by rememberSaveable { mutableStateOf(false) }
    Group(Modifier.animateContentSize(tween(190))) {
        Option(Glyph.Report, "File preview", "${file.path} · ${file.size} B") { open = !open }
        if (open) {
            Text(file.text, Modifier.fillMaxWidth().groupItem().padding(16.dp),
                fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}
