package dev.dorsal

import android.content.Intent
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import androidx.core.net.toUri
import java.text.DateFormat
import java.util.Date

@Composable
private fun SearchBox(label: String, value: String, modifier: Modifier, update: (String) -> Unit) {
    TextField(value, { if (it.length <= 100) update(it) },
        modifier.semantics { contentDescription = label },
        placeholder = { Text(label, color = detail, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { Mark(Glyph.Search, detail) },
        trailingIcon = if (value.isEmpty()) null else ({
            Round(Glyph.Close, "Clear search", { update("") })
        }), singleLine = true, shape = RoundedCornerShape(32.dp),
        colors = fieldColors())
}

private fun ChatSummary.stamp(): String = if (token == ChatBook.DEMO) "Temporary demo"
    else "$device · " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(updatedAt))

private fun List<ChatSummary>.historyFooter(): String {
    val temporary = "Demo chats disappear when you exit the demo."
    return when (count { it.token == ChatBook.DEMO }) {
        0 -> "Saved on this phone · up to 100 chats"
        size -> temporary
        else -> "This phone keeps up to 100 saved chats. $temporary"
    }
}

@Composable
internal fun HistoryActions(model: DorsalModel, page: Page, fresh: () -> Unit, back: () -> Unit) {
    var confirm by remember(page) { mutableStateOf(false) }
    val book = model.book
    val detailPage = page == Page.SAVED
    if (detailPage || (book.query.isBlank() && book.results.isNotEmpty())) {
        Round(Glyph.Trash, if (detailPage) "Delete chat" else "Delete all chats",
            { confirm = true }, enabled = model.pending == null && !book.deleting)
    }
    if (!detailPage && model.live) {
        Spacer(Modifier.width(8.dp))
        Round(Glyph.New, "New chat", fresh, enabled = model.canSubmit)
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(if (detailPage) "Delete this chat?" else "Delete all chats?") },
        text = { Text("This removes the messages from this phone. You can’t undo this.") },
        confirmButton = {
            FrostButton({
                confirm = false
                val id = if (detailPage) book.selected?.id ?: return@FrostButton else null
                model.deleteChat(id) { if (detailPage) back() }
            }, enabled = model.pending == null) { Text("Delete", color = MaterialTheme.colorScheme.error) }
        }, dismissButton = { FrostButton({ confirm = false }) { Text("Cancel") } })
}

@Composable
internal fun Chats(model: DorsalModel, show: () -> Unit, home: () -> Unit, compact: Boolean,
                   actions: @Composable RowScope.() -> Unit) {
    val book = model.book
    val scroll = rememberLazyListState()
    val focus = LocalFocusManager.current
    LaunchedEffect(book.query, book.changes) {
        if (book.query.isNotBlank()) kotlinx.coroutines.delay(150)
        book.search()
    }
    if (compact) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { paneTitle = "Chats" },
            verticalAlignment = Alignment.CenterVertically) {
            SearchBox("Search chats", book.query, Modifier.weight(1f).padding(end = 8.dp)) { book.query = it }
            actions()
        }
    } else SearchBox("Search chats", book.query, Modifier.fillMaxWidth().padding(bottom = 12.dp)) { book.query = it }
    if (book.failure.isNotEmpty()) {
        Text(book.failure, color = MaterialTheme.colorScheme.error)
        FrostButton({ book.search() }) { Text("Retry") }
    }
    val results = book.results
    if (results.isEmpty() && book.failure.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (book.loading) CircularProgressIndicator()
            else Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.verticalScroll(rememberScrollState())) {
                Mark(Glyph.History, accent, 40.dp)
                Spacer(Modifier.height(16.dp))
                Text(if (book.query.isBlank()) "No saved chats" else "No matching chats",
                    fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                Text(if (book.query.isBlank()) "Conversations with your Flipper stay on this phone."
                    else "Search for a message or a device name.", color = detail,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.padding(12.dp))
                if (book.query.isBlank()) FrostButton(home) { Text("Go to chat", color = accent) }
            }
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), state = scroll, verticalArrangement = Arrangement.spacedBy(groupSpacing),
        contentPadding = PaddingValues(bottom = 12.dp)) {
        itemsIndexed(results, key = { _, item -> item.id }) { index, item ->
            Row(Modifier.fillMaxWidth().groupItem(first = index == 0, last = index == results.lastIndex)
                .clickable(role = Role.Button) {
                    focus.clearFocus()
                    book.show(item)
                    show()
                }.padding(horizontal = 20.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val prefix = when {
                        item.matchedId != null && book.query.isNotBlank() -> "Match · "
                        item.count > 1 -> "Latest · "
                        else -> ""
                    }
                    Text(prefix + item.preview, color = detail, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        fontSize = 15.sp, lineHeight = 21.sp)
                    Text(item.stamp(), color = accent, fontSize = 13.sp, lineHeight = 19.sp)
                }
                Mark(Glyph.Next, detail, 18.dp)
            }
        }
        if (results.isNotEmpty()) item { Text(results.historyFooter(), Modifier.padding(start = 12.dp, end = 12.dp, top = 12.dp),
            color = detail, fontSize = 13.sp) }
    }
}

@Composable
internal fun ColumnScope.SavedChat(model: DorsalModel, home: () -> Unit, pair: () -> Unit) {
    val book = model.book
    val chat = book.selected ?: return
    val short = windowHeight < 440.dp
    Text(chat.stamp(), color = detail, fontSize = 14.sp, lineHeight = 19.sp,
        maxLines = if (short) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
    if (book.loading) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    if (book.failure.isNotEmpty()) Text(book.failure, color = MaterialTheme.colorScheme.error)
    val turns = book.transcript
    if (turns.isEmpty()) return
    val offset = turns.indexOfFirst { it.id == chat.matchedId }.coerceAtLeast(0)
    val state = key(chat.id) { rememberLazyListState(initialFirstVisibleItemIndex = offset) }
    LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(bottom = if (short) 6.dp else 0.dp), state = state,
        verticalArrangement = Arrangement.spacedBy(if (short) 12.dp else 24.dp),
        contentPadding = PaddingValues(vertical = if (short) 4.dp else 20.dp)) {
        items(turns, key = { it.id }) { turn -> ChatTurn(model, turn, archived = true) }
    }
    if (model.sameDevice(chat)) {
        Primary("Continue chat", Glyph.Chat, model.canResumeChat(chat)) { if (model.resumeChat()) home() }
    } else if (!model.live) {
        val compact = short && (LocalDensity.current.fontScale > 1.4f || chat.device.length > 20)
        Primary(if (compact) "Connect" else "Connect ${chat.device}", Glyph.Flipper, !model.connecting, pair)
    } else Text("Disconnect in Settings, then connect ${chat.device} to continue.", color = detail, fontSize = 14.sp)
    Spacer(Modifier.height(if (short) 6.dp else 14.dp))
}

private val CatalogApp.symbol get() = when (this) {
    CatalogApp.CLOCK -> Glyph.Clock
    CatalogApp.DICE -> Glyph.Dice
    CatalogApp.BARCODE -> Glyph.Bars
    CatalogApp.QR_CODE -> Glyph.Code
    CatalogApp.SNAKE -> Glyph.Trail
    CatalogApp.FLAPPY_BIRD -> Glyph.Flight
    CatalogApp.TETRIS -> Glyph.Blocks
    CatalogApp.IR_REMOTE -> Glyph.Remote
    CatalogApp.SPECTRUM_ANALYZER -> Glyph.Wave
    CatalogApp.MUSIC_PLAYER -> Glyph.Wave
    CatalogApp.VIDEO_PLAYER -> Glyph.Run
    CatalogApp.GPS -> Glyph.Locate
    CatalogApp.WEATHER_STATION -> Glyph.Cloud
    else -> if (category == "Games") Glyph.Game else if (category == "Infrared") Glyph.Locate else Glyph.Summary
}

private val categories = listOf("All") + CatalogApp.entries.map { it.category }.distinct()

@Composable
private fun CategoryBar(category: String, state: LazyListState, modifier: Modifier, select: (String) -> Unit) {
    LaunchedEffect(category, LocalWindowInfo.current.containerSize.width) {
        val index = categories.indexOf(category)
        val info = state.layoutInfo
        val chip = info.visibleItemsInfo.firstOrNull { it.index == index }
        if (chip == null) state.scrollToItem(index)
        else if (chip.offset < 0 || chip.offset + chip.size > info.viewportEndOffset)
            state.animateScrollToItem(index)
    }
    LazyRow(modifier, state, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(categories) { name ->
            val active = category == name
            Box(Modifier.heightIn(min = 48.dp)
                .frosted(if (active) FrostTone.ACTION else FrostTone.CONTROL)
                .clickable(role = Role.Button) { select(name) }
                .semantics { selected = active }.padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(name, color = if (active) MaterialTheme.colorScheme.onPrimary else ink,
                    fontSize = 15.sp, fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun CatalogIcon(app: CatalogApp) {
    val tint = when (app.category) {
        "Games" -> Color(0xff347bea)
        "Media" -> Color(0xff9368e8)
        "GPIO" -> Color(0xffeead21)
        "Sub-GHz" -> Color(0xfff07898)
        "Infrared" -> Color(0xfffa8542)
        else -> Color(0xff1cac9c)
    }
    Box(Modifier.size(42.dp).background(tint.copy(alpha = .16f), RoundedCornerShape(14.dp)),
        contentAlignment = Alignment.Center) { Mark(app.symbol, ink, 24.dp) }
}

@Composable
private fun CatalogLabel(app: CatalogApp) {
    Text(app.title, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.SemiBold)
    Text(app.category, color = detail, fontSize = 14.sp, lineHeight = 19.sp)
}

@Composable
internal fun ColumnScope.Apps(model: DorsalModel, connect: () -> Unit, home: () -> Unit, display: () -> Unit,
                              compact: Boolean, device: () -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("All") }
    var chosen by rememberSaveable { mutableStateOf<CatalogApp?>(null) }
    var linkError by remember { mutableStateOf(false) }
    val term = query.trim()
    val matches = remember(term) {
        CatalogApp.entries.filter { it.title.contains(term, true) || it.category.contains(term, true) }
    }
    val apps = if (category == "All") matches else matches.filter { it.category == category }
    val width = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() }
    val inlineFilters = compact && (width >= 500.dp || (width >= 456.dp && LocalDensity.current.fontScale <= 1.2f))
    val filters = rememberLazyListState()
    fun filter(name: String) { category = name; focus.clearFocus() }
    if (compact) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { paneTitle = "Apps" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SearchBox("Search apps", query, Modifier.weight(1f)) { query = it }
            if (inlineFilters) CategoryBar(category, filters, Modifier.weight(1f), ::filter)
            Round(Glyph.Flipper, "Device details", device)
        }
    } else {
        SearchBox("Search apps", query, Modifier.fillMaxWidth().padding(bottom = 12.dp)) { query = it }
        CategoryBar(category, filters, Modifier.padding(bottom = 12.dp), ::filter)
    }
    key(category, query) {
        val columns = when {
            LocalDensity.current.fontScale >= 1.3f -> 1
            compact && width < 500.dp -> 1
            width >= 600.dp -> 3
            else -> 2
        }
        val rows = apps.chunked(columns)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(groupSpacing),
            contentPadding = PaddingValues(bottom = 12.dp)) {
            if (compact && !inlineFilters) item { CategoryBar(category, filters, Modifier.padding(bottom = 8.dp), ::filter) }
            if (apps.isEmpty()) item {
                val elsewhere = matches.isNotEmpty()
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (elsewhere) "No matching apps in $category." else "No matching apps. Try another name.",
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = detail)
                    if (elsewhere) FrostButton({ filter("All") }) { Text("Search all categories") }
                }
            }
            itemsIndexed(rows, key = { _, row -> row.first().name }) { index, row ->
                // Match card heights when a long app title wraps. A short final row spans the group.
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)
                    .clip(groupShape(index == 0, index == rows.lastIndex)),
                    horizontalArrangement = Arrangement.spacedBy(groupSpacing)) {
                    for (app in row) {
                        val tile = Modifier.weight(1f).fillMaxHeight().groupItem().clickable(role = Role.Button) {
                            chosen = app; linkError = false; focus.clearFocus()
                        }
                        if (compact) {
                            Row(tile.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                CatalogIcon(app)
                                Spacer(Modifier.width(10.dp))
                                Column { CatalogLabel(app) }
                            }
                        } else {
                            Column(tile.padding(16.dp)) {
                                CatalogIcon(app)
                                Spacer(Modifier.height(8.dp))
                                CatalogLabel(app)
                            }
                        }
                    }
                }
            }
        }
    }
    chosen?.let { app ->
        val controls = model.screen != null || model.displayBusy
        AlertDialog(onDismissRequest = { chosen = null }, title = { Text(app.title) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(app.info)
                Spacer(Modifier.height(12.dp))
                Text(when {
                    controls -> "Stop Flipper controls to open an app on the device."
                    model.demo -> "Demo mode previews the request without opening an app."
                    !model.online -> "Connect a Flipper to open installed apps."
                    else -> "Requires a compatible copy on the Flipper’s SD card."
                }, color = detail)
                if (linkError) Text("No browser available.", color = MaterialTheme.colorScheme.error)
                app.lab?.let { url ->
                    FrostButton({ runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
                    }.onFailure { linkError = true } }) { Text("View in Flipper Lab", color = accent) }
                }
            }
        }, confirmButton = {
            FrostButton({
                when {
                    controls -> display()
                    !model.live -> { connect(); return@FrostButton }
                    else -> { model.ask("Open ${app.title}"); home() }
                }
                chosen = null
            }, enabled = !model.live || model.canSubmit || controls) {
                Text(when {
                    controls -> "View controls"
                    !model.live -> "Connect"
                    model.demo -> "Try in demo"
                    else -> "Open on Flipper"
                })
            }
        }, dismissButton = { FrostButton({ chosen = null }) { Text("Close") } })
    }
}
