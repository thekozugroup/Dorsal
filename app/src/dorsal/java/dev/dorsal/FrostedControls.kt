package dev.dorsal

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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

/** One translucent fill per control. The dock has its own slot above the system insets. */
@Composable
internal fun Modifier.frosted(tone: FrostTone, shape: Shape = CircleShape): Modifier {
    val scheme = MaterialTheme.colorScheme
    val body = tone.fill(scheme)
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
    return raised.background(body)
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
