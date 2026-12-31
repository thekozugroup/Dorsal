package dev.dorsal

import androidx.compose.foundation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.dorsal.agent.ChatImage
import dev.dorsal.agent.Task
import dev.dorsal.agent.localShortcut
import dev.dorsal.agent.Provider
import dev.dorsal.wire.TaskScreen
import dev.dorsal.wire.TaskStepState

@Composable
internal fun ActionApprovalDialog(model: DorsalModel) {
    val proposal = model.actionProposal ?: return
    AlertDialog(
        onDismissRequest = { model.denyAction(proposal) },
        title = { Text("Run ${proposal.title}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(proposal.description)
                Text(if (proposal.demo) "Demo only. Nothing will happen on your phone or Flipper."
                    else "Nothing runs until you approve this action.")
            }
        },
        confirmButton = {
            FrostButton({ model.approveAction(proposal) }, enabled = model.canSubmit) { Text("Approve") }
        },
        dismissButton = { FrostButton({ model.denyAction(proposal) }) { Text("Cancel") } }
    )
}

@Composable
internal fun ColumnScope.Conversation(model: DorsalModel, deviceDraft: String, editDevice: (String) -> Unit,
                                       tools: () -> Unit, leave: () -> Unit, display: () -> Unit,
                                       forge: (String) -> Unit, textOnly: Boolean = false,
                                       textMode: Boolean = false, toggleMode: () -> Unit = {}) {
    val history = rememberLazyListState()
    val focus = LocalFocusManager.current
    val textAvailable = !model.demo && model.settings.provider != Provider.OFFLINE
    val conversational = if (model.pending != null && !textOnly) model.textPending
        else textOnly || (textMode && textAvailable)
    val draft = deviceDraft
    val pending = model.pending
    val canSend = if (conversational) model.canConverse else model.canSubmit
    val messages = model.messages
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var photo by remember { mutableStateOf<ChatImage?>(null) }
    var photoBusy by remember { mutableStateOf(false) }
    var photoError by remember { mutableStateOf("") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            photoBusy = true
            photoError = ""
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching { readChatPhoto(context, uri) }.getOrNull() }
                photoBusy = false
                if (result != null) photo = result else photoError = "Couldn’t add that photo. Try a smaller image."
            }
        }
    }
    fun submit() {
        val attached = if (conversational) photo else null
        val text = draft.trim().ifEmpty { if (attached != null) "Please look at this photo and help me identify it." else "" }
        if (text.isBlank() || !canSend) return
        if (conversational) {
            editDevice("")
            photo = null
            photoError = ""
            model.converse(text, attached)
        } else if (asksForForge(text)) {
            if (model.forge.busy) return
            editDevice("")
            forge(text)
        } else {
            editDevice("")
            model.ask(text)
        }
        focus.clearFocus()
    }
    // Keep the reader's place across tabs and rotation. Remember only a numeric
    // turn marker, never a question, reply or unsent message in saved state.
    val newest = if (pending != null) Long.MIN_VALUE else messages.lastOrNull()?.id
    var lastShown by rememberSaveable { mutableStateOf(newest) }
    LaunchedEffect(newest) {
        if (lastShown == newest) return@LaunchedEffect
        lastShown = newest
        if (newest == null) return@LaunchedEffect
        if (history.firstVisibleItemIndex in 1..4) history.animateScrollToItem(0)
        else history.scrollToItem(0)
    }
    val hasChat = messages.isNotEmpty() || pending != null
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val short = windowHeight < 440.dp
    val dense = short || windowHeight / LocalDensity.current.fontScale < 500.dp
    if (!typing && !dense && (model.screen != null || model.displayBusy || (!conversational && hasChat && model.supportsDisplay))) {
        Group(Modifier.padding(bottom = 8.dp)) {
            Option(Glyph.Flipper, when {
                model.taskUiActive -> "View Flipper step"
                model.screen != null -> "Flipper controls"
                model.displayBusy -> "Opening controls…"
                else -> "Use Flipper controls"
            }, if (model.screen != null) "View display or stop" else null,
                enabled = model.screen != null || model.displayBusy || model.canSubmit, action = display)
        }
    }
    if (hasChat) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = history, reverseLayout = true,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            contentPadding = PaddingValues(vertical = if (dense) 4.dp else 16.dp)) {
            pending?.let { prompt ->
                item("waiting") {
                    Question(prompt)
                    Spacer(Modifier.height(12.dp))
                    val screen = model.taskUiScreen
                    if (screen != null && !model.displayBusy) {
                        AgentPrompt(screen)
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                            Spacer(Modifier.width(8.dp))
                            Text(model.activity.ifBlank { "Checking…" },
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = detail)
                        }
                    }
                    if (model.partialReply.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(renderedMarkdown(model.partialReply))
                    }
                }
            }
            items(messages.asReversed(), key = { it.id }) { item ->
                ChatTurn(model, item, modifier = Modifier.animateItem(fadeInSpec = tween(140),
                    placementSpec = tween(180), fadeOutSpec = null))
            }
        }
    } else if (conversational) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Text("Ask a question, then follow up. Finished turns are saved on this phone.",
                color = detail, textAlign = TextAlign.Center)
        }
    } else {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(top = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                if (!short) {
                    Text("What can I help with?", Modifier.semantics { heading() },
                        fontSize = 26.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-.5).sp)
                    Spacer(Modifier.height(8.dp))
                    Text(if (model.demo) "Explore the Flipper menu or ask a question using sample data."
                        else "Ask here, open an app or choose a task on your Flipper.", color = detail)
                }
                if (model.screen == null && !model.displayBusy) {
                    if (!short) Spacer(Modifier.height(16.dp))
                    Primary(if (model.demo) "Try Flipper controls" else "Use Flipper controls", Glyph.Flipper,
                        enabled = model.canSubmit && model.supportsDisplay, action = display)
                    if (!model.supportsDisplay) Text("Physical controls need RPC 0.22 or later. You can still use chat.",
                        Modifier.padding(top = 12.dp), color = detail)
                }
            }
            item {
                Text("Quick checks", Modifier.padding(top = 8.dp).semantics { heading() },
                    fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                Group {
                    if (model.pin.isNotEmpty()) Option(Glyph.Pin, "Pinned checks", model.pin.joinToString { it.title }, runNow = true) {
                        model.ask("Pinned checks", model.pin)
                    }
                    listOf(Task.SUMMARY, Task.BATTERY, Task.STORAGE).forEach { task ->
                        Option(task.icon, task.question, runNow = true) {
                            model.ask(task.question, listOf(task))
                        }
                    }
                    Option(Glyph.Plus, "All tools", action = tools)
                }
            }
            if (model.demo) item {
                FrostButton(leave) { Text("Exit demo", color = accent) }
            }
        }
    }
    val canStop = pending != null && !model.displayBusy
    var focused by remember { mutableStateOf(false) }
    val notice = model.assistantNotice
    if (textAvailable || textOnly) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrostButton(if (textOnly) leave else toggleMode, enabled = model.pending == null) {
                Text(if (textOnly) "Back to connection" else if (conversational) "Use Flipper tools" else "Start model conversation")
            }
        }
        if (conversational) Text(
            if (textAvailable) "Sends recent model turns to ${model.settings.provider.title}. Tool results stay local."
            else "Set up a model provider to continue.", fontSize = 13.sp, color = detail)
    }
    if (notice != null) Text(notice, Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        fontSize = 13.sp, lineHeight = 17.sp, color = accent)
    if (conversational && (photo != null || photoBusy || photoError.isNotBlank())) {
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            when {
                photoBusy -> {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                    Spacer(Modifier.width(8.dp))
                    Text("Preparing photo…", color = detail, fontSize = 13.sp)
                }
                photo != null -> {
                    Text("Photo attached. Sent once; not saved in chat history.",
                        Modifier.weight(1f), color = detail, fontSize = 13.sp)
                    FrostButton({ photo = null }) { Text("Remove") }
                }
                else -> Text(photoError, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = if (dense) 4.dp else 8.dp, bottom = if (dense) 4.dp else 12.dp),
        verticalAlignment = Alignment.Bottom) {
        if (conversational && textAvailable) {
            Round(Glyph.Photo, "Add photo", {
                photoError = ""
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }, enabled = model.pending == null && !photoBusy)
            Spacer(Modifier.width(8.dp))
        }
        if (model.live) {
            Round(Glyph.Plus, "Choose a tool", tools, enabled = model.canSubmit)
            Spacer(Modifier.width(8.dp))
        }
        Row(Modifier.weight(1f).clip(RoundedCornerShape(28.dp))
            .background(if (focused) activeFill else glass)
            .padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(draft, { if (it.length <= 1000) editDevice(it) },
                Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                    .padding(end = 4.dp, top = 8.dp, bottom = 8.dp)
                    .semantics {
                        contentDescription = "Question for Dorsal"
                        if (notice != null) stateDescription = notice
                    },
                enabled = !conversational || model.pending == null,
                textStyle = LocalTextStyle.current.copy(color = ink),
                maxLines = if (notice != null && short && typing) 1 else 3, cursorBrush = SolidColor(accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                decorationBox = { field ->
                    Box {
                        if (draft.isEmpty()) Text("Ask Dorsal", color = detail, maxLines = 1)
                        field()
                    }
                })
            if (canStop) Round(Glyph.Stop, "Stop question", model::cancelQuestion, filled = true)
            else Round(Glyph.Arrow, if (conversational && textAvailable) "Send to ${model.settings.provider.title}" else "Send",
                ::submit, filled = true,
                enabled = (draft.isNotBlank() || (conversational && photo != null)) && canSend &&
                    (conversational || !(model.forge.busy && asksForForge(draft))))
        }
    }
}

/** Phone-side prompt card; it disappears as soon as the Flipper choice is received. */
@Composable
private fun AgentPrompt(screen: TaskScreen) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Dolphin(32.dp)
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f).background(glass, RoundedCornerShape(22.dp, 22.dp, 22.dp, 6.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Mark(Glyph.Flipper, accent, 16.dp)
                Spacer(Modifier.width(6.dp))
                Text("Continue on Flipper", color = accent, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(screen.title, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Spacer(Modifier.height(4.dp))
            when {
                screen.isMenu -> screen.choices.forEach { Text("• $it", fontSize = 14.sp) }
                screen.isChecklist -> screen.steps.forEach { step ->
                    val mark = when (step.state) {
                        TaskStepState.DONE -> "✓"
                        TaskStepState.ACTIVE -> "→"
                        TaskStepState.PENDING -> "○"
                    }
                    Text("$mark ${step.label}", color = if (step.state == TaskStepState.ACTIVE) accent else ink, fontSize = 14.sp)
                }
                else -> screen.lines.forEach { Text(it, fontSize = 14.sp) }
            }
            Spacer(Modifier.height(6.dp))
            Text(screen.guidance, color = detail, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun renderedMarkdown(source: String): AnnotatedString {
    val scheme = MaterialTheme.colorScheme
    return remember(source, scheme) {
        markdownAnnotated(source,
            codeBackground = scheme.surfaceVariant.copy(alpha = .65f),
            codeColor = scheme.onSurfaceVariant,
            linkColor = scheme.tertiary,
            quoteColor = scheme.onSurfaceVariant)
    }
}

@Composable
private fun Question(text: String) {
    Row(Modifier.fillMaxWidth().padding(start = 36.dp), horizontalArrangement = Arrangement.End) {
        Text(text, Modifier.background(MaterialTheme.colorScheme.secondaryContainer, RoundedCornerShape(22.dp,22.dp,6.dp,22.dp))
            .padding(horizontal = 16.dp, vertical = if (windowHeight < 440.dp) 8.dp else 12.dp))
    }
}

@Composable
internal fun ChatTurn(model: DorsalModel, item: Exchange, modifier: Modifier = Modifier, archived: Boolean = false) {
    Column(modifier.fillMaxWidth()) {
        if (item.fromDevice) Text("From Flipper", Modifier.align(Alignment.End).padding(bottom = 4.dp),
            color = detail, fontSize = 13.sp)
        else if (item.modelReply) Text("Model conversation", Modifier.align(Alignment.End).padding(bottom = 4.dp),
            color = detail, fontSize = 13.sp)
        Question(model.displayChatText(item.prompt))
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Dolphin(32.dp)
            Spacer(Modifier.width(8.dp))
            val reply = model.displayChatText(item.reply)
            Text(if (item.modelReply) renderedMarkdown(reply) else AnnotatedString(reply),
                Modifier.weight(1f, fill = false).background(glass, RoundedCornerShape(22.dp,22.dp,22.dp,6.dp))
                .padding(horizontal = 16.dp, vertical = if (windowHeight < 440.dp) 8.dp else 12.dp)
                .semantics {
                    if (!archived && item.id == model.messages.lastOrNull()?.id) liveRegion = LiveRegionMode.Polite
                })
        }
        if (!archived && !item.fromDevice && item.tasks.isNotEmpty()) {
            Text("Tools used: ${item.tasks.joinToString { it.title }}",
                Modifier.padding(start = 40.dp, top = 6.dp), color = detail, fontSize = 13.sp)
        }
        if (item.modelReply || archived || item.tasks.any { !it.isCheck } || localShortcut(item.prompt) != null ||
            catalogCommand(item.prompt) != null || asksForForge(item.prompt)) return@Column
        FlowRow(Modifier.padding(start = 40.dp, top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val pinned = item.tasks.isNotEmpty() && model.pin == item.tasks
            if (item.tasks.isNotEmpty() && model.screen == null) {
                FrostButton({ model.changePin(if (pinned) emptyList() else item.tasks) }, enabled = !model.displayBusy) {
                    Mark(if (pinned) Glyph.Check else Glyph.Pin, accent, 16.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(if (pinned) "Unpin" else "Pin", color = accent)
                }
            }
            FrostButton({ model.ask(item.prompt, item.tasks) }, enabled = model.canSubmit) {
                Mark(Glyph.Retry, detail, 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (item.tasks.isEmpty()) "Retry" else "Run again", color = detail)
            }
        }
    }
}
