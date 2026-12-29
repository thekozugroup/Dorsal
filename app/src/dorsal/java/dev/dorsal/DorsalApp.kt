package dev.dorsal

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import dev.dorsal.agent.Task
import dev.dorsal.agent.Provider
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.roundToInt

internal enum class Page { HOME, HISTORY, FORGE, APPS, SETTINGS, SAVED, DEVICE, TOOLS, DISPLAY, HEALTH, UPDATES }

@Composable
internal fun DorsalApp(model: DorsalModel) {
    var tab by rememberSaveable { mutableStateOf(Page.HOME) }
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    var checkAfterPairing by rememberSaveable { mutableStateOf(false) }
    var checkRequested by rememberSaveable { mutableStateOf(false) }
    var modelChat by rememberSaveable { mutableStateOf(false) }
    val state = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val scan = rememberScan(model)
    fun navigate(next: Page) {
        checkAfterPairing = false
        checkRequested = false
        if (model.book.selected != null) model.book.dismiss()
        model.stopScan()
        tab = next
        page = next
    }
    fun home() { navigate(Page.HOME) }
    fun leave() {
        if (model.demo) model.sample(false) else model.disconnect()
        model.draft = ""
        navigate(if (tab == Page.SETTINGS || tab == Page.FORGE) tab else Page.HOME)
    }
    fun devicePage() { page = Page.DEVICE }
    fun find() {
        if (model.live || model.connecting) return
        if (model.isUsb) model.disconnect()
        devicePage()
        scan()
    }
    fun usb() {
        if (model.live || model.connecting) return
        devicePage()
        model.connectUsb()
    }
    fun checkHealth() {
        if (!model.live) {
            checkAfterPairing = true
            devicePage()
            return
        }
        checkAfterPairing = false
        page = Page.HEALTH
        checkRequested = model.pending != "Health check"
    }
    fun back() {
        if (page == Page.DEVICE && (model.connecting || model.status is ConnectionState.Error)) model.disconnect()
        if (page == Page.DEVICE && tab == Page.HISTORY && model.book.selected != null) {
            model.stopScan()
            page = Page.SAVED
            return
        }
        if (page == tab) home() else navigate(tab)
    }
    fun display() {
        page = Page.DISPLAY
        if (model.screen == null) model.startDisplay()
    }
    fun fresh() {
        model.newChat()
        home()
    }
    fun forgeChat(text: String) {
        model.forgeFromChat(text)
        if (!model.containsKeyIn(text)) navigate(Page.FORGE)
    }
    BackHandler(page != Page.HOME || model.demo || model.status is ConnectionState.Error) {
        if (page != Page.HOME) back() else leave()
    }
    LaunchedEffect(model.online) {
        if (model.online && page == Page.DEVICE) {
            when {
                checkAfterPairing -> checkHealth()
                tab == Page.FORGE -> navigate(Page.FORGE)
                tab == Page.HISTORY && model.book.selected != null -> page = Page.SAVED
                tab == Page.APPS -> navigate(Page.APPS)
                else -> home()
            }
        }
    }
    LaunchedEffect(model.live, model.connecting) {
        if (!model.live && page in listOf(Page.TOOLS, Page.DISPLAY, Page.HEALTH)) page = Page.DEVICE
        if (model.connecting && page == Page.HOME) page = Page.DEVICE
    }
    LaunchedEffect(page) {
        if (page == Page.SAVED && model.book.selected == null) navigate(Page.HISTORY)
    }
    // One check per visit, even if the device was busy on entry. Leaving the page
    // cancels the queued check. The completion of that check must never start another.
    if (page == Page.HEALTH && checkRequested && model.canSubmit) {
        LaunchedEffect(Unit) {
            if (page == Page.HEALTH && model.canSubmit) {
                checkRequested = false
                model.ask("Health check", listOf(Task.SUMMARY))
            }
        }
    }

    DorsalTheme {
        val keyboard = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
        Viewport { scrollDock ->
            Pages(page) { shown ->
                if (shown == Page.HOME) {
                    if (!keyboard || !model.live) Header(model, ::devicePage, ::fresh, ::usb, modelChat)
                    when {
                        model.live -> state.SaveableStateProvider(shown.name) {
                            Conversation(model, model.draft, { model.draft = it },
                                { page = Page.TOOLS }, ::leave, ::display, ::forgeChat,
                                textMode = modelChat, toggleMode = { modelChat = !modelChat })
                        }
                        modelChat || model.textPending -> {
                            Conversation(model, model.draft, { model.draft = it }, {}, { modelChat = false },
                                {}, {}, textOnly = true)
                        }
                        model.connecting || model.status is ConnectionState.Error ->
                            DevicePage(model, ::find, ::usb, ::leave, ::display)
                        else -> {
                            if (model.canConverse) FrostButton({ modelChat = true }) {
                                Text("Start model conversation")
                            }
                            Pairing(::find) { model.sample(true) }
                        }
                    }
                } else {
                    val title = when (shown) {
                        Page.HISTORY -> "Chats"
                        Page.FORGE -> when {
                            model.forge.badUsbDraft != null -> "BadUSB script"
                            model.forge.draft != null -> "Blueprint"
                            else -> "Forge"
                        }
                        Page.SAVED -> "Saved chat"
                        Page.APPS -> "Apps"
                        Page.HEALTH -> "Health check"
                        Page.UPDATES -> "Updates"
                        Page.TOOLS -> "Tools"
                        Page.DISPLAY -> "Flipper controls"
                        else -> if (model.live) "Device" else "Connect"
                    }
                    val nested = shown !in rootPages
                    val short = windowHeight < 440.dp
                    val searching = shown == Page.APPS || shown == Page.HISTORY
                    // Keep the field in the same composition when the IME opens.
                    val compactSearch = searching && windowHeight < 540.dp
                    if (shown != Page.FORGE && shown != Page.SETTINGS && !compactSearch && !(keyboard && searching)) Row(Modifier.fillMaxWidth()
                        .heightIn(min = if (short) 56.dp else 72.dp).padding(vertical = if (short) 4.dp else 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        if (nested) Round(Glyph.Back, "Go back", ::back)
                        Text(title, Modifier.weight(1f).padding(start = if (nested) 12.dp else 0.dp).semantics { heading() },
                            fontSize = if (nested) 21.sp else 30.sp, letterSpacing = (-.6).sp,
                            lineHeight = if (nested) 26.sp else 36.sp, fontWeight = FontWeight.SemiBold)
                        if (shown == Page.SAVED || shown == Page.HISTORY) HistoryActions(model, shown, ::fresh, ::back)
                        if (shown == Page.APPS) Round(Glyph.Flipper, "Device details", { page = Page.DEVICE })
                    }
                    state.SaveableStateProvider(shown.name) {
                        when (shown) {
                            Page.DEVICE -> DevicePage(model, ::find, ::usb, if (model.live) ::leave else ::back, ::display)
                            Page.SETTINGS -> Settings(model, { if (page == Page.SETTINGS) home() }, ::find,
                                ::devicePage, ::checkHealth, { navigate(Page.HISTORY) }, ::leave,
                                { page = Page.UPDATES }, active = page == Page.SETTINGS, usb = ::usb)
                            Page.UPDATES -> Updates(model.updates)
                            Page.TOOLS -> Tools(model, ::home)
                            Page.DISPLAY -> DisplayPage(model, ::home)
                            Page.HISTORY -> Chats(model, { page = Page.SAVED }, ::home, compactSearch) {
                                HistoryActions(model, shown, ::fresh, ::back)
                            }
                            Page.SAVED -> SavedChat(model, { modelChat = model.messages.lastOrNull()?.modelReply == true || !model.live; home() }, ::devicePage)
                            Page.APPS -> Apps(model, ::devicePage, ::home, ::display, compactSearch, ::devicePage)
                            Page.FORGE -> ForgePage(model, ::find, ::usb, ::display, active = page == Page.FORGE)
                            Page.HEALTH -> HealthPage(model, checkRequested, ::home)
                            else -> Unit
                        }
                    }
                }
            }
            if (page == tab && !keyboard) Dock(tab, scrollDock, ::navigate)
        }
        ActionApprovalDialog(model)
    }
}

private val tabs = listOf(
    Triple(Page.HOME, Glyph.Chat, "Chat"),
    Triple(Page.HISTORY, Glyph.History, "History"),
    Triple(Page.FORGE, Glyph.Hammer, "Forge"),
    Triple(Page.APPS, Glyph.Apps, "Apps"),
    Triple(Page.SETTINGS, Glyph.Settings, "Settings")
)
internal val rootPages = tabs.map { it.first }

@Composable
private fun Viewport(content: @Composable ColumnScope.(Boolean) -> Unit) {
    BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxSize().safeDrawingPadding().imePadding()) {
        val minimum = 48.dp * tabs.size + 10.dp
        val gutter = ((maxWidth - minimum) / 2).coerceIn(0.dp, 20.dp)
        val scroll = maxWidth < minimum
        Column(Modifier.fillMaxSize().padding(horizontal = gutter)) { content(scroll) }
    }
}

@Composable
private fun ColumnScope.Dock(tab: Page, scroll: Boolean, select: (Page) -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(36.dp)
    val fit = if (scroll) {
        val state = rememberScrollState()
        LaunchedEffect(tab) {
            if (tab == Page.HOME) state.scrollTo(0)
            if (tab == Page.SETTINGS) state.scrollTo(state.maxValue)
        }
        Modifier.horizontalScroll(state).width(48.dp * tabs.size)
    } else Modifier
    val position = animateFloatAsState(rootPages.indexOf(tab).toFloat(), tween(230), label = "Dock selection")
    val direction = if (androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Ltr) 1f else -1f
    Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp, bottom = 10.dp)
        .widthIn(max = 324.dp).fillMaxWidth().frosted(FrostTone.DOCK, shape)
        .padding(5.dp).then(fit).height(48.dp)) {
        // Move only the glass. Hit targets never move or shrink during rapid tab changes.
        Spacer(Modifier.fillMaxHeight().fillMaxWidth(1f / tabs.size).graphicsLayer {
            translationX = position.value * size.width * direction
        }.frosted(FrostTone.ACTION, shape))
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            for ((page, icon, label) in tabs) {
                Box(Modifier.weight(1f).fillMaxHeight().clip(shape)
                    .selectable(page == tab, role = Role.Tab, onClick = { select(page) })
                    .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                    Mark(icon, detail, 24.dp)
                }
            }
        }
        // Only the part of a glyph under the moving pill should change color. This
        // decorative pass has no actions or labels and does not change hit testing.
        Row(Modifier.matchParentSize().drawWithCache {
            val width = (size.width / tabs.size).roundToInt().coerceAtLeast(1).toFloat()
            val radius = minOf(width, size.height) / 2
            val mask = Path()
            onDrawWithContent {
                val x = (if (direction > 0) 0f else size.width - width) + position.value * width * direction
                mask.reset()
                mask.addRoundRect(RoundRect(x, 0f, x + width, size.height, radius, radius))
                clipPath(mask) { this@onDrawWithContent.drawContent() }
            }
        }) {
            for ((_, icon) in tabs) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Mark(icon, MaterialTheme.colorScheme.onPrimary, 24.dp)
                }
            }
        }
    }
}

@Composable
private fun Header(model: DorsalModel, device: () -> Unit, newChat: () -> Unit, usb: () -> Unit, modelChat: Boolean) {
    val short = windowHeight < 440.dp
    Row(Modifier.fillMaxWidth().padding(vertical = if (short) 0.dp else 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f, fill = false).heightIn(min = 48.dp)
            .then(if (model.live) Modifier.frosted(FrostTone.QUIET, androidx.compose.foundation.shape.RoundedCornerShape(22.dp))
                .clickable(role = Role.Button, onClick = device).semantics { contentDescription = "Device details" }
                .padding(start = 4.dp, top = 3.dp, bottom = 3.dp, end = 12.dp) else Modifier),
            verticalAlignment = Alignment.CenterVertically) {
            Dolphin(if (short) 40.dp else 54.dp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f, fill = false).padding(end = 4.dp)) {
                Text("Dorsal", Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold,
                    fontSize = 23.sp, lineHeight = 28.sp)
                if (model.live) Text(when {
                    model.demo -> "Demo · sample data"
                    model.isUsb -> "USB · ${model.current?.name ?: "Connected"}"
                    else -> model.current?.name ?: "Connected"
                },
                    fontSize = 13.sp, color = detail, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (model.live) Mark(Glyph.Next, detail, 16.dp)
        }
        if ((model.live || modelChat) && model.messages.isNotEmpty()) {
            Spacer(Modifier.width(10.dp))
            Round(Glyph.New, "New chat", newChat, enabled = model.pending == null && !model.book.deleting)
        }
        if (!model.live && !model.connecting && model.status !is ConnectionState.Error) {
            Spacer(Modifier.width(8.dp))
            UsbShortcut(usb)
        }
    }
    if (model.book.saveError.isNotEmpty()) Text(model.book.saveError, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun ColumnScope.Pairing(scan: () -> Unit, demo: () -> Unit) {
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
        val legacy = Build.VERSION.SDK_INT <= 30
        val body = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight)
        if (maxHeight < 340.dp) {
            // Budget for the actions first. Landscape often has less than 110 dp below the header.
            val actionsWidth = 330.dp * scale.coerceAtLeast(1f)
            val inline = maxWidth >= actionsWidth
            val showTitle = maxHeight >= (if (legacy) 134.dp else 90.dp) * scale
            val artWidth = minOf(maxWidth - actionsWidth - 12.dp, maxWidth * .4f, maxHeight * 1.6f)
            Row(body, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (artWidth >= 96.dp) Hardware(Modifier.width(artWidth))
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (showTitle) {
                        Text("Connect your Flipper", Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold,
                            fontSize = 21.sp, lineHeight = 26.sp, textAlign = TextAlign.Center)
                    }
                    PairingActions(scan, demo, legacy, inline)
                }
            }
            return@BoxWithConstraints
        }
        val compact = maxHeight < 450.dp || (maxHeight < 520.dp && (legacy || scale > 1.15f))
        val textFirst = compact && scale >= 1.6f
        val art = when {
            !compact -> 360.dp
            scale > 1.15f -> 175.dp
            else -> ((maxHeight - 310.dp) * 1.55f).coerceIn(145.dp, 300.dp)
        }
        Column(body, horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.weight(.7f))
            if (!textFirst) {
                Hardware(Modifier.widthIn(max = art).fillMaxWidth())
                Spacer(Modifier.height(if (compact) 8.dp else 24.dp))
            }
            Text("Connect your Flipper", Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold,
                fontSize = if (textFirst) 26.sp else 30.sp, letterSpacing = (-.8).sp,
                lineHeight = if (textFirst) 31.sp else 36.sp, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(if (textFirst) "Your phone runs each task."
                else if (compact) "Choose a task on your Flipper. Your phone runs it."
                else "Pick a task on your Flipper Zero. Dorsal runs it on your phone and sends the result back.",
                Modifier.widthIn(max = 340.dp), textAlign = TextAlign.Center, color = detail,
                fontSize = 17.sp, lineHeight = 25.sp)
            Spacer(Modifier.height(if (compact) 12.dp else 32.dp))
            Spacer(Modifier.weight(1f))
            Column(Modifier.widthIn(max = 420.dp).padding(bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PairingActions(scan, demo, legacy, inline = false)
            }
        }
    }
}

@Composable
private fun PairingActions(scan: () -> Unit, demo: () -> Unit, legacy: Boolean, inline: Boolean) {
    if (legacy) Text("Android needs Location to scan for devices.",
        textAlign = TextAlign.Center, color = detail, fontSize = 14.sp, lineHeight = 18.sp)
    if (inline) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.weight(1f)) { Primary("Scan for devices", Glyph.Bluetooth, action = scan) }
            FrostButton(demo) { Text("Try a demo", fontSize = 16.sp, color = accent) }
        }
    } else {
        Primary("Scan for devices", Glyph.Bluetooth, action = scan)
        FrostButton(demo) { Text("Try a demo", fontSize = 16.sp, color = accent) }
    }
}

@Composable
private fun DevicePage(model: DorsalModel, scan: () -> Unit, usb: () -> Unit, leave: () -> Unit, display: () -> Unit) {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = 16.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (model.live) {
            item {
                Frost {
                    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (model.demo) "Flipper Zero · Demo" else model.current?.name.orEmpty(),
                            fontWeight = FontWeight.SemiBold, fontSize = 21.sp)
                        if (model.demo) Text("Sample data only. Try the controls or ask Dorsal a question offline.", color = detail)
                        else {
                            Text(if (model.isUsb) "Connected over USB" else "Connected over Bluetooth", color = detail)
                            model.momentum?.let { Text(it, color = detail) }
                            if (model.protocol.isNotBlank()) Text("RPC ${model.protocol}", color = detail)
                            Text(model.report.summary, color = detail)
                            Text("Setup took ${model.report.durationMs} ms", color = detail)
                        }
                    }
                }
            }
            item {
                Primary("Flipper controls", Glyph.Flipper, model.supportsDisplay && !model.displayBusy, display)
                if (!model.supportsDisplay) Text("Button controls require RPC 0.22 or later.", Modifier.padding(12.dp))
            }
            item {
                Secondary(leave, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                    Text(if (model.demo) "Exit demo" else "Disconnect", color = MaterialTheme.colorScheme.error)
                }
            }
        } else if (model.status == ConnectionState.Disconnected && model.devices.isEmpty() && model.notice.isBlank()) {
            item { ConnectionOptions(scan, usb) }
        } else {
            item {
                val title = when {
                    model.isUsb -> if (model.connecting) "Connecting by USB" else "USB connection failed"
                    model.connecting -> model.current?.name ?: "Connecting"
                    model.scanning -> "Looking for your Flipper"
                    model.status is ConnectionState.Error -> "Couldn’t connect"
                    model.devices.isEmpty() -> "Scan for your Flipper"
                    else -> "Choose your Flipper"
                }
                Text(title, fontWeight = FontWeight.SemiBold, fontSize = 25.sp, lineHeight = 32.sp)
                Spacer(Modifier.height(8.dp))
                Text(model.notice.ifBlank {
                    if (model.isUsb) "Connect your Flipper with a USB data cable and allow access in Android."
                    else "On your Flipper, open Settings → Bluetooth and turn it on. Close any other Flipper apps."
                },
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = detail)
                if (!model.isUsb && (model.scanning || (!model.connecting && model.devices.isEmpty() && model.remedy == Remedy.NONE)))
                    Text("On Momentum, look for the custom name you set on your Flipper.", Modifier.padding(top = 10.dp),
                        color = detail, fontSize = 14.sp, lineHeight = 20.sp)
                if (model.connecting || model.scanning) LinearProgressIndicator(
                    Modifier.fillMaxWidth().padding(top = 20.dp), color = accent, trackColor = mist)
            }
            if (!model.isUsb && model.remedy != Remedy.NONE) item {
                Primary("Open settings") { context.openSettings(model.remedy) }
            }
            if (model.connecting) item {
                Secondary(leave, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Cancel connection") }
            } else if (model.isUsb) {
                item { Primary("Try USB again", Glyph.Usb, action = usb) }
                item {
                    Secondary(scan, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Scan for devices") }
                    FrostButton(leave, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Back to setup", color = accent) }
                }
            } else {
                // Keep the cable option in place as nearby devices appear.
                item { Group { UsbOption(usb) } }
                if (model.devices.isNotEmpty()) item {
                    Group {
                        model.devices.forEach { device ->
                            key(device.address) {
                                val label = when {
                                    model.isPaired(device.address) -> "Paired"
                                    device.isConfirmedFlipper -> "Nearby"
                                    else -> "Check the PIN"
                                }
                                val strength = if (device.rssi == 0) "" else " · ${device.rssi} dBm"
                                Option(Glyph.Flipper, device.name, "$label · ${device.address.takeLast(5)}$strength") {
                                    model.connect(device)
                                }
                            }
                        }
                    }
                }
                item {
                    if (model.scanning) {
                        Secondary(model::stopScan, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Stop scanning") }
                    } else if (model.remedy != Remedy.NONE) {
                        Secondary(scan, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text("Scan again") }
                    } else {
                        Primary("Scan again", Glyph.Bluetooth, action = scan)
                    }
                    if (model.status is ConnectionState.Error) {
                        FrostButton(leave, Modifier.fillMaxWidth().padding(top = 8.dp)) { Text("Back to setup", color = accent) }
                    }
                    if (Build.VERSION.SDK_INT <= 30) Text("This version of Android requires Location access for Bluetooth discovery.",
                        Modifier.padding(top = 16.dp), color = detail, fontSize = 14.sp)
                }
            }
        }
    }
}

internal val Task.question get() = when (this) {
    Task.POWER -> "Show voltage and current"
    Task.HARDWARE -> "Which hardware do I have?"
    Task.STATUS -> "Is the screen locked or an app running?"
    Task.COMPATIBILITY -> "Does this firmware support Flipper controls?"
    Task.SAVE_REPORT -> "Save report"
    Task.SUMMARY -> "Check my Flipper"
    Task.BATTERY -> "How’s the battery?"
    Task.STORAGE -> "How much space is left?"
    Task.FIRMWARE -> "Which firmware is installed?"
    Task.CLOCK -> "Does the clock match my phone?"
    Task.LINK -> "Test the Bluetooth connection"
    Task.FIND_PHONE -> "Find my phone"
    Task.FIND_FLIPPER -> "Find my Flipper"
    Task.SYNC_CLOCK -> "Sync the clock"
}

@Composable
private fun Tools(model: DorsalModel, home: () -> Unit) {
    fun run(task: Task) {
        if (!model.canSubmit) return
        val question = if (model.isUsb && task == Task.LINK) "Test the USB connection" else task.question
        model.ask(question, listOf(task))
        home()
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
        Text(if (model.demo) "Demo · sample data only" else "These tasks run on this phone.", color = detail)
        Spacer(Modifier.height(16.dp))
        Group {
            Option(Glyph.Report, "Save report", "Write a new health report to the SD card.", runNow = true) { run(Task.SAVE_REPORT) }
            Option(Glyph.Phone, "Find phone", "Vibrate this phone three times.", runNow = true) { run(Task.FIND_PHONE) }
            Option(Glyph.Locate, "Find Flipper", "Play the built-in locator alert.", runNow = true) { run(Task.FIND_FLIPPER) }
            Option(Glyph.Retry, "Sync clock", "Set your Flipper to this phone’s date and time.", runNow = true) {
                run(Task.SYNC_CLOCK)
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("Device checks", Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(16.dp))
        Group {
            Task.checks.forEach { task ->
                val icon = if (model.isUsb && task == Task.LINK) Glyph.Usb else task.icon
                Option(icon, task.title, runNow = true) { run(task) }
            }
        }
    }
}
