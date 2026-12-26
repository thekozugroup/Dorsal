package dev.dorsal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.ModelDiscovery
import dev.dorsal.agent.ModelList
import dev.dorsal.agent.ServerCertificate
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun RefreshModels(enabled: Boolean = true, onClick: () -> Unit) {
    FrostButton(onClick, enabled = enabled) {
        Mark(Glyph.Retry)
        Spacer(Modifier.width(8.dp))
        Text("Refresh models")
    }
}

/** Inline, so model-list availability never gates entry or saving of a manual ID. */
@Composable
internal fun ModelPicker(
    discovery: ModelDiscovery,
    form: AgentSettings,
    saved: AgentSettings,
    editedHere: Boolean,
    editing: Boolean,
    finishEditing: () -> Unit,
    approve: (ServerCertificate) -> Unit,
    useHost: (String) -> Unit,
    choose: (String) -> Unit
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val address = form.endpoint
    val credential = form.key
    val pin = form.certificate
    var refresh by remember(address, credential, pin) { mutableIntStateOf(0) }
    val attempt = refresh
    // Typing a manual ID cancels automatic discovery, but must not restart an explicit refresh.
    var cancelled by remember(address, credential, pin, attempt) { mutableStateOf(false) }
    val requested = !cancelled && (attempt != 0 || (editedHere &&
        (saved.endpoint != address || saved.key != credential || saved.certificate != pin)))
    var result by remember(address, credential, pin, saved.key, attempt) { mutableStateOf<ModelList?>(null) }
    var expanded by remember(address, credential, pin, attempt) { mutableStateOf(false) }
    fun reload() {
        finishEditing()
        refresh++
    }
    LaunchedEffect(lifecycle, address, credential, pin, saved.key, attempt, editing, requested) {
        if (editing || !requested) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (result != null) return@repeatOnLifecycle
            if (attempt == 0) delay(900)
            val list = discovery.fetch(address, credential, pin)
            // The decoder already filters the supplied key. Keep a previous key local
            // when switching servers and avoid scanning a large catalog on the UI thread.
            result = if (saved.key.isBlank() || saved.key == credential) list else
                withContext(Dispatchers.Default) {
                    ModelList(list.ids.filterNot(saved::containsKeyIn), list.hint, list.certificate, list.suggestedHost)
                }
        }
    }

    val reply = if (cancelled) null else result
    val ids = reply?.ids.orEmpty()
    if (reply == null && (editing || !requested)) {
        RefreshModels(onClick = ::reload)
        return
    }
    val reveal = remember { BringIntoViewRequester() }
    LaunchedEffect(reply) {
        if (reply != null && (attempt != 0 || pin != null)) {
            withFrameNanos { }
            reveal.bringIntoView()
        }
    }
    // Reveal the recovery action together with its explanation on small screens.
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(reveal),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (ids.isEmpty()) {
                val status = when {
                    reply == null -> "Looking for models…"
                    reply.hint.isNotEmpty() -> reply.hint
                    else -> "No models available. Enter a model ID."
                }
                Text(status, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                    color = detail, fontSize = 14.sp, lineHeight = 19.sp)
            } else {
                FrostButton({ expanded = !expanded }, Modifier.weight(1f)) {
                    Text(when {
                        expanded -> "Hide models"
                        ids.size == 1 -> "Browse 1 model"
                        else -> "Browse ${ids.size} models"
                    })
                }
            }
            if (reply == null) Round(Glyph.Stop, "Cancel model search", { cancelled = true })
            else Round(Glyph.Retry, "Refresh models", ::reload)
        }
        reply?.suggestedHost?.takeIf { !form.containsKeyIn(it) && !saved.containsKeyIn(it) }?.let { host ->
            FrostButton({ useHost(host) }) { Text("Use $host") }
        }
        reply?.certificate?.let { certificate ->
            var show by remember(certificate, reply) { mutableStateOf(false) }
            FrostButton({ show = true }) { Text("Review certificate") }
            if (show) CertificateDialog(certificate, dismiss = { show = false }) {
                show = false
                approve(certificate)
            }
        }
    }
    if (!expanded || ids.isEmpty()) return
    reply?.hint?.takeIf { it.isNotEmpty() }?.let { Text(it, color = detail) }
    ModelSearch(ids, form.model.trim()) { id ->
        finishEditing()
        choose(id)
        expanded = false
    }
}

@Composable
private fun CertificateDialog(certificate: ServerCertificate, dismiss: () -> Unit, approve: () -> Unit) {
    val url = certificate.url.toHttpUrl()
    val server = if (':' in url.host) "[" + url.host + "]" else url.host
    AlertDialog(onDismissRequest = dismiss, title = { Text("Verify private server") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(server + ":" + url.port)
                Text("Compare this SHA-256 fingerprint with the certificate on your server. Only confirm if they match.")
                SelectionContainer { Text(certificate.display, fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp, lineHeight = 19.sp) }
                Text("Dorsal will retry with this certificate and your key, if entered. Save settings to remember it for this endpoint.")
            }
        },
        confirmButton = { FrostButton(approve) { Text("Fingerprints match") } },
        dismissButton = { FrostButton(dismiss) { Text("Cancel") } })
}

private class Matches(val term: String, val ids: List<String>)

@Composable
private fun ModelSearch(ids: List<String>, selectedId: String, choose: (String) -> Unit) {
    var search by remember { mutableStateOf("") }
    val query = search.trim()
    val scroll = rememberLazyListState()
    var results by remember(ids) { mutableStateOf(Matches("", ids)) }
    LaunchedEffect(ids, query) {
        if (query == results.term) return@LaunchedEffect
        val found = when {
            query.isEmpty() -> ids
            ids.size <= 32 -> ids.filter { it.contains(query, ignoreCase = true) }
            else -> withContext(Dispatchers.Default) {
                ids.filter { id ->
                    ensureActive()
                    id.contains(query, ignoreCase = true)
                }
            }
        }
        results = Matches(query, found)
        scroll.requestScrollToItem(0)
    }
    // Reveal the field and first choice together. The rest stays in the scrollable list.
    val reveal = remember { BringIntoViewRequester() }
    val density = LocalDensity.current
    val keyboard = WindowInsets.ime.getBottom(density) > 0
    LaunchedEffect(keyboard) {
        withFrameNanos { }
        reveal.bringIntoView(Rect(0f, 0f, 1f, with(density) { 124.dp.toPx() }))
    }
    TextField(search, { search = it.take(160) }, Modifier.fillMaxWidth().bringIntoViewRequester(reveal), singleLine = true,
        label = { Text("Search models") }, leadingIcon = { Mark(Glyph.Search) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        colors = fieldColors(), shape = RoundedCornerShape(20.dp))
    // Preserve list height while a newer query runs, but don't accept a stale selection.
    val matches = results.ids
    if (matches.isEmpty()) Text("No matching models. Try another name or enter an ID.", color = detail)
    else LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 172.dp).selectableGroup(),
        state = scroll,
        verticalArrangement = Arrangement.spacedBy(groupSpacing)
    ) {
        itemsIndexed(matches) { index, id ->
            val selected = id == selectedId
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .groupItem(selected, index == 0, index == matches.lastIndex)
                .selectable(selected, enabled = query == results.term, role = Role.RadioButton) { choose(id) }
                .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(id, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (selected) Mark(Glyph.Check, accent)
            }
        }
    }
}
