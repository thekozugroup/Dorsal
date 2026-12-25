package dev.dorsal

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal enum class FrostTone { ACTION, DOCK, CONTROL, QUIET, DISABLED }

internal fun FrostTone.fill(scheme: ColorScheme) = when (this) {
    FrostTone.ACTION -> scheme.primary.copy(alpha = .87f)
    FrostTone.DOCK -> scheme.surface.copy(alpha = .68f)
    FrostTone.CONTROL -> scheme.surface.copy(alpha = .72f)
    FrostTone.QUIET -> scheme.surface.copy(alpha = .60f)
    FrostTone.DISABLED -> scheme.surfaceVariant.copy(alpha = .75f)
}

internal fun FrostTone.reflection(dark: Boolean) = Color.White.copy(alpha = when (this) {
    FrostTone.ACTION -> if (dark) .38f else .11f
    FrostTone.DOCK -> if (dark) .09f else .66f
    FrostTone.CONTROL -> if (dark) .065f else .55f
    FrostTone.QUIET -> if (dark) .045f else .42f
    FrostTone.DISABLED -> .02f
})

/**
 * The content and dock occupy separate layout slots. Only the two soft lights lie
 * behind them. Tint this already diffuse backdrop and catch light on the upper face
 * without copying the window, blurring text, or allocating a buffer per button.
 */
@Composable
internal fun Modifier.frosted(tone: FrostTone, shape: Shape = CircleShape): Modifier {
    val scheme = MaterialTheme.colorScheme
    val body = tone.fill(scheme)
    val sheen = tone.reflection(scheme.background.luminance() < .5f)
    val elevation = when (tone) {
        FrostTone.DOCK -> 12.dp
        FrostTone.CONTROL, FrostTone.ACTION -> 3.dp
        else -> 0.dp
    }
    val shade = Color(0xff182733).copy(alpha = if (tone == FrostTone.DOCK) .22f else .12f)
    // Oreo always uses an opaque system shadow. Its offset cutout shows through glass.
    // Pie and later let us tint both shadows. Keep the same translucent fill on every API.
    val raised = if (Build.VERSION.SDK_INT >= 28 && elevation > 0.dp) shadow(elevation, shape, clip = true, ambientColor = shade,
        spotColor = shade) else clip(shape)
    return raised.drawWithCache {
        val light = Brush.radialGradient(
            colors = listOf(sheen, sheen.copy(alpha = 0f)),
            center = Offset(size.width * .29f, 0f),
            radius = maxOf(size.width * .66f, size.height * 1.2f, 1f)
        )
        onDrawBehind {
            drawRect(body)
            drawRect(light)
        }
    }
}

@Composable
internal fun FrostButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tone: FrostTone = FrostTone.QUIET,
    content: @Composable RowScope.() -> Unit
) {
    val foreground = when {
        !enabled -> detail
        tone == FrostTone.ACTION -> MaterialTheme.colorScheme.onPrimary
        tone == FrostTone.CONTROL -> ink
        else -> accent
    }
    val horizontal = if (tone == FrostTone.QUIET) 14.dp else 18.dp
    Row(modifier.sizeIn(minHeight = 48.dp, minWidth = 48.dp)
        .frosted(if (enabled) tone else FrostTone.DISABLED)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = horizontal, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides foreground) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge) { content() }
        }
    }
}

@Composable
internal fun Secondary(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true,
                       content: @Composable RowScope.() -> Unit) {
    FrostButton(onClick, modifier, enabled, FrostTone.CONTROL, content)
}
