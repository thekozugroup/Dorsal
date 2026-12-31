package dev.dorsal

import android.os.Build
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import dev.dorsal.agent.Task

internal val ink @Composable get() = MaterialTheme.colorScheme.onBackground
internal val detail @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val mist @Composable get() = MaterialTheme.colorScheme.surfaceVariant
internal val accent @Composable get() = MaterialTheme.colorScheme.tertiary
internal val glass @Composable get() = MaterialTheme.colorScheme.surface.copy(alpha = .79f)
internal val activeFill @Composable get() = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = .85f)
internal val windowHeight @Composable get() = with(androidx.compose.ui.platform.LocalDensity.current) {
    androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.height.toDp()
}

@Composable
internal fun DorsalTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val scheme = remember(dark) { dorsalColors(dark) }
    MaterialTheme(colorScheme = scheme) {
        Box(Modifier.fillMaxSize().background(scheme.background), contentAlignment = Alignment.TopCenter) {
            CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
                ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(letterSpacing = 0.sp)) {
                    content()
                }
            }
        }
    }
}

internal fun dorsalColors(dark: Boolean) = if (dark) darkColorScheme(
        background = Color(0xff10151a), onBackground = Color(0xfff5f9fc),
        surface = Color(0xff232d36), onSurface = Color(0xfff5f9fc),
        surfaceVariant = Color(0xff2b3843), onSurfaceVariant = Color(0xffc6d3de),
        primary = Color(0xffe8f6ff), onPrimary = Color(0xff0d1b27),
        surfaceContainerHigh = Color(0xff19232d),
        secondaryContainer = Color(0xff134961), tertiary = Color(0xff8cd9ff),
        tertiaryContainer = Color(0xff163f55), onTertiaryContainer = Color(0xffc1eaff),
        error = Color(0xffffa8a1)
    ) else lightColorScheme(
        background = Color(0xffecf1f5), onBackground = Color(0xff111b25),
        surface = Color(0xfffeffff), onSurface = Color(0xff111b25),
        surfaceVariant = Color(0xffdce5eb), onSurfaceVariant = Color(0xff3f5261),
        primary = Color(0xff142332), onPrimary = Color.White,
        surfaceContainerHigh = Color(0xffeff5f8),
        secondaryContainer = Color(0xffc3edfa), tertiary = Color(0xff005b7d),
        tertiaryContainer = Color(0xffd6ecfb), onTertiaryContainer = Color(0xff074764),
        error = Color(0xff9f202b)
    )

internal enum class Glyph(val data: String) {
    Hammer("M3 7L7 3Q9 1 12 4L21 13L17 17L12 12L5 21Q4 22 2 20L11 11L7 7L5 9ZM14.5 14.5L18.5 10.5"),
    Save("M12 3V15M7 10L12 15L17 10M3 14V19Q3 21 5 21H19Q21 21 21 19V14"),
    Bookmark("M5 21V5Q5 3 7 3H17Q19 3 19 5V21L12 16L5 21Z"),
    Copy("M8 8H21V21H8ZM4 16H3V3H16V4"),
    Tag("M3 5H21V19H3ZM8 11Q9 12 8 13M11 9Q14 12 11 15M14 7Q19 12 14 17"),
    Close("M6 6L18 18M6 18L18 6"),
    Dice("M6 3H18Q21 3 21 6V18Q21 21 18 21H6Q3 21 3 18V6Q3 3 6 3ZM7 7h.5M16.5 7h.5M11.75 12h.5M7 17h.5M16.5 17h.5"),
    Bars("M3 5V19M7 5V16M10 5V16M14 5V16M17 5V16M21 5V19M8 19H16"),
    Blocks("M3 6H21V12H15V18H9V12H3ZM9 6V12H15V6"),
    Flight("M3 16Q5 15 8 9C10 5 12 4 15 4Q19 4 20 9L22 11L19 12Q17 19 9 19H3L6 16M8 14Q12 14 13 10M16 8h.2"),
    Trail("M3 19H18A3.5 3.5 0 0 0 18 12H6A3.5 3.5 0 0 1 6 5H14M14 3H19L21 5L19 7H14Z"),
    Remote("M10 3H14Q17 3 17 6V18Q17 21 14 21H10Q7 21 7 18V6Q7 3 10 3ZM14 9a2 2 0 1 1-4 0a2 2 0 1 1 4 0M10 14h4M10 17h4"),
    Cloud("M7 19H17A5 5 0 0 0 18 9A7 7 0 0 0 5 10A4.5 4.5 0 0 0 7 19Z"),
    Chat("M21 11a9 8.5 0 1 0-16.6 4.5L3 21L9 19a9 8.5 0 0 0 12-8ZM8 10h8M8 14h5"),
    History("M3.5 11a8.6 8.6 0 1 1 1.2 5M3 6v5h5M12 7v5l3.5 2"),
    New("M14 4H6Q3 4 3 7V18Q3 21 6 21H17Q20 21 20 18V11M10 14L11 10L19 2L22 5L14 13Z"),
    Apps("M4 3h5q1 0 1 1v5q0 1-1 1H4q-1 0-1-1V4q0-1 1-1ZM15 3h5q1 0 1 1v5q0 1-1 1h-5q-1 0-1-1V4q0-1 1-1ZM4 14h5q1 0 1 1v5q0 1-1 1H4q-1 0-1-1v-5q0-1 1-1ZM15 14h5q1 0 1 1v5q0 1-1 1h-5q-1 0-1-1v-5q0-1 1-1Z"),
    Trash("M3 6H21M9 6V3H15V6M5 6L6 21H18L19 6M10 10V17M14 10V17"),
    Search("M17 10a7 7 0 1 1-14 0a7 7 0 1 1 14 0M15 15L21 21"),
    Report("M5 3H14L19 8V21H5ZM14 3V8H19M9 12H15M9 16H14"),
    Run("M6 4L19 12L6 20Z"),
    Game("M8 5H16Q20 5 21 13L22 17Q22 21 18 19L15 16H9L6 19Q2 21 2 17L3 13Q4 5 8 5ZM6 11H10M8 9V13M15 12h.5M18 10h.5"),
    Wave("M2 12h3M8 8v8M12 3v18M16 7v10M19 12h3"),
    Code("M3 3h6v6H3ZM15 3h6v6h-6ZM3 15h6v6H3ZM14 14h3v3h4M14 18v3M18 21h3"),
    Settings("M3 7H7 M12 7H21 M3 17H13 M18 17H21 M12 7a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0 M18 17a2.5 2.5 0 1 1-5 0a2.5 2.5 0 1 1 5 0"),
    Bluetooth("M6 6L18 17L12 22V2L18 7L6 18"),
    Usb("M12 18V3M9.5 5.5L12 3L14.5 5.5M12 15L6 12V10M12 12L18 9V7M4 8a2 2 0 1 0 4 0a2 2 0 1 0-4 0M16.5 4H19.5V7H16.5ZM10 20a2 2 0 1 0 4 0a2 2 0 1 0-4 0"),
    Arrow("M12 20V4M5 11L12 4L19 11"),
    Down("M12 4V20M5 13L12 20L19 13"),
    Back("M15 5L8 12L15 19"),
    Next("M9 5L16 12L9 19"),
    Locate("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 1V6M12 18V23M1 12H6M18 12H23"),
    Phone("M7 2H17Q19 2 19 4V20Q19 22 17 22H7Q5 22 5 20V4Q5 2 7 2M10 18H14"),
    Pin("M9 3H21V15L17 13L12 18L6 12L11 7ZM9 15L3 21"),
    Plus("M4 12H20M12 4V20"),
    Check("M4 12L9 17L20 6"),
    Retry("M4 9A8 8 0 1 1 4 15M4 4V9H9"),
    Stop("M6 6H18V18H6Z"),
    Battery("M4 6H17Q19 6 19 8V16Q19 18 17 18H4Q2 18 2 16V8Q2 6 4 6M22 10V14M6 10V14M10 10V14"),
    Storage("M3 7Q3 5 5 5H19Q21 5 21 7V17Q21 19 19 19H5Q3 19 3 17ZM3 12H21M7 15.5H8"),
    Summary("M3 12H7L10 5L14 19L17 12H21"),
    Firmware("M7 5H17Q19 5 19 7V17Q19 19 17 19H7Q5 19 5 17V7Q5 5 7 5M9 9H15V15H9ZM9 2V5M15 2V5M9 19V22M15 19V22M2 9H5M2 15H5M19 9H22M19 15H22"),
    Clock("M21 12a9 9 0 1 1-18 0a9 9 0 1 1 18 0M12 7V12L16 14"),
    Photo("M4 5H20Q21 5 21 6V18Q21 19 20 19H4Q3 19 3 18V6Q3 5 4 5M3 16L8 11L12 15L15 12L21 18M16 8h.2"),
    Flipper("M2 8L5 5H19L22 8V17Q22 19 20 19H4Q2 19 2 17ZM5 9H12V15H5ZM17 10V14M15 12H19")
}

internal val Task.icon get() = when (this) {
    Task.POWER -> Glyph.Wave
    Task.HARDWARE -> Glyph.Flipper
    Task.STATUS -> Glyph.Check
    Task.COMPATIBILITY -> Glyph.Apps
    Task.SAVE_REPORT -> Glyph.Report
    Task.SUMMARY -> Glyph.Summary
    Task.BATTERY -> Glyph.Battery
    Task.STORAGE -> Glyph.Storage
    Task.FIRMWARE -> Glyph.Firmware
    Task.CLOCK -> Glyph.Clock
    Task.LINK -> Glyph.Bluetooth
    Task.FIND_PHONE -> Glyph.Phone
    Task.FIND_FLIPPER -> Glyph.Locate
    Task.SYNC_CLOCK -> Glyph.Retry
}

@Composable
internal fun Mark(glyph: Glyph, color: Color = LocalContentColor.current, side: Dp = 22.dp) {
    val path = remember(glyph) { PathParser().parsePathString(glyph.data).toPath() }
    Canvas(Modifier.size(side)) {
        scale(size.width / 24f, pivot = Offset.Zero) {
            drawPath(path, color, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun Round(glyph: Glyph, label: String, onClick: () -> Unit, filled: Boolean = false, enabled: Boolean = true) {
    val tone = when {
        !enabled -> FrostTone.DISABLED
        filled -> FrostTone.ACTION
        else -> FrostTone.CONTROL
    }
    val foreground = if (filled) MaterialTheme.colorScheme.onPrimary else ink
    Box(Modifier.size(48.dp).frosted(tone)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Mark(glyph, if (enabled) foreground else detail)
    }
}

@Composable
internal fun Primary(text: String, glyph: Glyph? = null, enabled: Boolean = true, action: () -> Unit) {
    FrostButton(action, Modifier.fillMaxWidth().heightIn(min = 56.dp), enabled, FrostTone.ACTION) {
        if (glyph != null) { Mark(glyph); Spacer(Modifier.width(8.dp)) }
        Text(text, fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
internal fun Dolphin(side: Dp) {
    Image(painterResource(R.drawable.dorsal_mark), null, Modifier.size(side))
}

@Composable
internal fun Frost(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.clip(RoundedCornerShape(24.dp)).background(glass), content = content)
}

internal val groupSpacing = 2.dp

/** Join only adjacent edges. Lazy lists pass the two edge flags on each visible row. */
internal fun groupShape(first: Boolean, last: Boolean): RoundedCornerShape {
    val top = if (first) 24.dp else 6.dp
    val bottom = if (last) 24.dp else 6.dp
    return RoundedCornerShape(top, top, bottom, bottom)
}

// On Android 8 a row's six-dp outline can override its parent's twenty-four-dp outline.
// Clip the parent in the canvas there, keeping the path cached until the group changes size.
private fun Modifier.groupOutline() = if (Build.VERSION.SDK_INT >= 28) clip(RoundedCornerShape(24.dp))
    else drawWithCache {
        val bounds = RoundRect(Rect(Offset.Zero, size), CornerRadius(24.dp.toPx()))
        val outline = Path().apply { addRoundRect(bounds) }
        onDrawWithContent { clipPath(outline) { this@onDrawWithContent.drawContent() } }
    }

/** The outer clip handles conditional rows and single-item groups without visible dividers. */
@Composable
internal fun Group(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().groupOutline(),
        verticalArrangement = Arrangement.spacedBy(groupSpacing), content = content)
}

@Composable
internal fun Modifier.groupItem(selected: Boolean = false, first: Boolean = false, last: Boolean = false) =
    clip(groupShape(first, last)).background(if (selected) activeFill else glass)

@Composable
internal fun fieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = activeFill, unfocusedContainerColor = glass,
    disabledContainerColor = mist,
    errorContainerColor = MaterialTheme.colorScheme.error.copy(alpha = .10f).compositeOver(glass),
    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
    disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
    focusedLabelColor = accent, unfocusedLabelColor = detail, cursorColor = accent
)

@Composable
internal fun Option(glyph: Glyph, name: String, caption: String? = null,
                    runNow: Boolean = false, enabled: Boolean = true, action: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).groupItem()
        .clickable(enabled = enabled, role = Role.Button, onClick = action)
        .padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Mark(glyph, if (enabled) ink else detail)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.Medium, color = if (enabled) ink else detail)
            if (caption != null) Text(caption, color = detail, fontSize = 14.sp, lineHeight = 19.sp)
        }
        Mark(if (runNow) Glyph.Run else Glyph.Next, detail, 18.dp)
    }
}
