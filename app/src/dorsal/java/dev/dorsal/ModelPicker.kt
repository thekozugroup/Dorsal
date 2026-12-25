package dev.dorsal

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dev.dorsal.agent.AgentSettings
import dev.dorsal.agent.ModelDiscovery
import dev.dorsal.agent.ModelList
import kotlinx.coroutines.delay

/** Inline, so model-list availability never gates entry or saving of a manual ID. */
@Composable
internal fun ModelPicker(
    discovery: ModelDiscovery,
    form: AgentSettings,
    saved: AgentSettings,
    editedHere: Boolean,
    editing: Boolean,
    choose: (String) -> Unit
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focus = LocalFocusManager.current
    val address = form.endpoint
    val credential = form.key
    val automatic = editedHere && (saved.endpoint != address || saved.key != credential)
    var refresh by remember(address, credential) { mutableIntStateOf(0) }
    val attempt = refresh
    var result by remember(address, credential, attempt) { mutableStateOf<ModelList?>(null) }
    var loading by remember(address, credential, attempt) { mutableStateOf(false) }
    var expanded by remember(address, credential, attempt) { mutableStateOf(false) }
    fun reload() {
        focus.clearFocus()
        refresh++
    }
    LaunchedEffect(lifecycle, address, credential, attempt, editing, automatic) {
        if (editing || (!automatic && attempt == 0)) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            if (result != null) return@repeatOnLifecycle
            if (attempt == 0) delay(900)
            loading = true
            try {
                result = discovery.fetch(address, credential)
            } finally {
                loading = false
            }
        }
    }

    val reply = result
    val ids = remember(reply, saved) { reply?.ids.orEmpty().filterNot(saved::containsKeyIn) }
    if (reply == null && (editing || (!automatic && attempt == 0))) {
        FrostButton(::reload) {
            Mark(Glyph.Retry)
            Spacer(Modifier.width(8.dp))
            Text("Refresh models")
        }
        return
    }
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
        Round(Glyph.Retry, "Refresh models", ::reload, enabled = !loading)
    }
    if (!expanded || ids.isEmpty()) return
    reply?.hint?.takeIf { it.isNotEmpty() }?.let { Text(it, color = detail) }
    var search by remember { mutableStateOf("") }
    TextField(search, { search = it.take(160) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Search models") }, leadingIcon = { Mark(Glyph.Search) },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        colors = fieldColors(), shape = RoundedCornerShape(20.dp))
    val matches = remember(ids, search) { ids.filter { it.contains(search.trim(), ignoreCase = true) } }
    if (matches.isEmpty()) Text("No matching models. Try another name or enter an ID.", color = detail)
    else LazyColumn(
        Modifier.fillMaxWidth().heightIn(max = 172.dp).selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(groupSpacing)
    ) {
        itemsIndexed(matches) { index, id ->
            val selected = id == form.model.trim()
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .groupItem(selected, index == 0, index == matches.lastIndex)
                .selectable(selected, role = Role.RadioButton) {
                    focus.clearFocus()
                    choose(id)
                    expanded = false
                }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(id, Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (selected) Mark(Glyph.Check, accent)
            }
        }
    }
}
