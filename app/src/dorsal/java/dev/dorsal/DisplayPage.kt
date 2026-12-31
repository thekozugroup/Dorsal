package dev.dorsal

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.dorsal.wire.Key
import dev.dorsal.wire.Display

private fun ControlGuide.okAction(demo: Boolean) = when (this) {
    ControlGuide.MENU -> "run the selected task"
    ControlGuide.FILE_MENU, ControlGuide.FILE_RESULT -> "review the file"
    ControlGuide.FILE_REVIEW -> if (demo) "simulate sending the file" else "save the file to the SD card"
    ControlGuide.RESULT, ControlGuide.PAGES -> "repeat"
    ControlGuide.TASK_MENU, ControlGuide.TASK_MESSAGE, ControlGuide.TASK_CHECKLIST -> "continue"
    ControlGuide.BLANK -> "wait"
}

private fun ControlGuide.instructions(demo: Boolean): String {
    val action = okAction(demo)
    return when (this) {
        ControlGuide.MENU, ControlGuide.FILE_MENU ->
            "Use Up or Down to choose a task. Press OK to $action or Back to exit." +
                if (demo) "" else " Unlock your Flipper if the menu isn’t visible."
        ControlGuide.FILE_REVIEW -> "Press OK to $action or Back to cancel."
        ControlGuide.PAGES -> "Use Up or Down to change pages. Press OK to repeat or Back for the menu."
        ControlGuide.RESULT, ControlGuide.FILE_RESULT -> "Press OK to $action or Back for the menu."
        ControlGuide.TASK_MENU -> "Pick an answer with Up or Down on your Flipper, then press OK. Press Back to stop."
        ControlGuide.TASK_MESSAGE -> "Follow this step on your Flipper. Press OK when you're ready, or Back to stop."
        ControlGuide.TASK_CHECKLIST -> "Review the steps on your Flipper. Press OK when you're ready, or Back to stop."
        ControlGuide.BLANK -> "Your Flipper is ready. Please wait for the next step."
    }
}

@Composable
internal fun DisplayPage(model: DorsalModel, home: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val frame = model.screen
        if (frame == null) {
            if (model.displayBusy) {
                CircularProgressIndicator()
                Text("Opening the Flipper menu…")
                FrostButton({ model.endDisplay(); home() }) { Text("Cancel") }
            } else {
                Text(model.displayMessage.ifBlank { "Flipper controls are off." }, color = detail)
                Primary("Start controls", Glyph.Flipper, model.canSubmit && model.supportsDisplay, model::startDisplay)
                FrostButton(home) { Text("Return to chat") }
            }
        } else {
            Text(if (model.demo) "Demo · sample data" else "On your Flipper", fontWeight = FontWeight.SemiBold)
            val guide = model.screenGuide
            val hint = if (model.taskUiActive && model.displayBusy) "Waiting for the next step. Press Back on your Flipper to stop."
                else if (model.displayBusy) "Press Back to return to the menu." else guide.instructions(model.demo)
            // Announce the reading and its available controls together, once.
            ScreenPixels(frame, "${model.screenLabel.trimEnd('.')}. $hint")
            Text(hint, Modifier.fillMaxWidth().clearAndSetSemantics { }, color = detail)
            if (model.demo) {
                val arrows = guide.arrows && !model.displayBusy
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    Round(Glyph.Back, "Flipper Back", { model.demoKey(Key.BACK) })
                    Round(Glyph.Arrow, "Flipper Up", { model.demoKey(Key.UP) }, enabled = arrows)
                    FrostButton({ model.demoKey(Key.OK) },
                        Modifier.semantics { onClick(label = guide.okAction(true), action = null) },
                        enabled = !model.displayBusy, tone = FrostTone.ACTION) { Text("OK") }
                    Round(Glyph.Down, "Flipper Down", { model.demoKey(Key.DOWN) }, enabled = arrows)
                }
            }
            Secondary({ model.endDisplay(); home() }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
                Text("Stop controls")
            }
            FrostButton(home) { Text("View chat") }
        }
    }
}

@Composable
private fun ScreenPixels(data: ByteArray, description: String) {
    Spacer(Modifier.widthIn(max = 380.dp).fillMaxWidth().aspectRatio(2f)
        .semantics { contentDescription = description; liveRegion = LiveRegionMode.Polite }
        .clip(RoundedCornerShape(12.dp)).background(Color(0xffffb044))
        .padding(horizontal = 12.dp, vertical = 6.dp).drawWithCache {
            val pixels = Path()
            val w = size.width / Display.WIDTH
            val h = size.height / Display.HEIGHT
            for (y in 0 until Display.HEIGHT) for (x in 0 until Display.WIDTH) {
                if ((data[16 * y + x / 8].toInt() and (1 shl (x % 8))) != 0)
                    pixels.addRect(Rect(x * w, y * h, (x + 1) * w, (y + 1) * h))
            }
            onDrawBehind { drawPath(pixels, Color(0xff291500)) }
        })
}
