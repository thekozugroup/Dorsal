package dev.dorsal

import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** The backdrop and dock stay mounted. Both directions mirror for RTL. */
@Composable
internal fun ColumnScope.Pages(page: Page, content: @Composable ColumnScope.(Page) -> Unit) {
    val distance = with(LocalDensity.current) { 16.dp.roundToPx() } *
        if (LocalLayoutDirection.current == LayoutDirection.Ltr) 1 else -1
    AnimatedContent(page, Modifier.weight(1f).fillMaxWidth(), label = "Page",
        transitionSpec = {
            val forward = targetState !in rootPages ||
                (initialState in rootPages && rootPages.indexOf(targetState) > rootPages.indexOf(initialState))
            val offset = if (forward) distance else -distance
            // Fade through the steady backdrop so two pages of text never sit on top of each other.
            val enter = fadeIn(tween(145, delayMillis = 75, easing = LinearOutSlowInEasing)) +
                slideInHorizontally(tween(175, delayMillis = 45)) { offset }
            val exit = fadeOut(tween(75, easing = FastOutLinearInEasing)) +
                slideOutHorizontally(tween(95)) { -offset / 2 }
            (enter togetherWith exit).using(null)
        }) { shown ->
        // Keep the exit visual out of TalkBack and hit testing as soon as the user leaves it.
        val retiring = if (shown == page) Modifier else Modifier.clearAndSetSemantics { }
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                }
            }
        Column(Modifier.fillMaxSize().then(retiring)) { content(shown) }
    }
}
