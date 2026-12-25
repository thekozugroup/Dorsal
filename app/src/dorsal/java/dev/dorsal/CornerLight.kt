package dev.dorsal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// The largest step through either diffuse light stays below one 8-bit channel level.
// Leave page changes, gestures and the dock on Compose's normal display-rate clock.
internal const val LIGHT_DELAY_MS = 150L
internal const val LIGHT_MAX_STEP_MS = 200L

/** The two hues are sampled from the body and fin of the adaptive icon. */
internal enum class Light(val color: Color, val periodMs: Long, val extent: Float) {
    AQUA(Color(0xff62d4ee), 24_000, 1f),
    AMBER(Color(0xfff8a753), 31_000, .87f);

    fun tint(dark: Boolean) = color.copy(alpha = when (this) {
        AQUA -> if (dark) .24f else .42f
        AMBER -> if (dark) .16f else .32f
    })

    fun radius(size: Size, cap: Float) = minOf(size.minDimension * .81f, size.maxDimension * .47f, cap) * extent

    // One slow ellipse per light. Its origin stays just inside the respective corner.
    fun translation(elapsedMs: Long, radius: Float): Offset {
        val angle = 2 * PI * (elapsedMs % periodMs) / periodMs
        val direction = if (this == AQUA) 1f else -1f
        val phase = if (this == AQUA) angle else 1.9 - angle
        return Offset((.115f * sin(phase).toFloat() - .14f) * radius * direction,
            (.085f * cos(phase).toFloat() - .12f) * radius * direction)
    }
}

internal fun motionSpeed(durationScale: Float, savingPower: Boolean): Float =
    if (savingPower || !durationScale.isFinite() || durationScale <= 0f) 0f
    else 1f / durationScale.coerceAtLeast(1f)

internal fun motionPreference(context: Context) = callbackFlow {
    val resolver = context.contentResolver
    val power = context.getSystemService(PowerManager::class.java)
    fun update() {
        val speed = runCatching {
            val scale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            motionSpeed(scale, power.isPowerSaveMode)
        }.getOrDefault(0f)
        trySend(speed)
    }
    val settings = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = update()
    }
    val saver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = update()
    }
    // This protected system broadcast has no app-defined payload. Read the actual system setting.
    val filter = IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
    fun detach() {
        runCatching { resolver.unregisterContentObserver(settings) }
        runCatching { context.unregisterReceiver(saver) }
    }
    try {
        resolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE), false, settings)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(saver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(saver, filter)
    } catch (_: RuntimeException) {
        // A device that restricts either observer still gets the static backdrop.
        detach()
        trySend(0f)
        close()
        return@callbackFlow
    }
    update()
    awaitClose { detach() }
}.distinctUntilChanged()

/** Only layer transforms read the time. No layout or screen recomposition on a tick. */
@Composable
internal fun rememberLightClock(): LongState {
    val time = rememberSaveable { mutableLongStateOf(0L) }
    val context = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(owner, context, focused) {
        if (!focused) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            motionPreference(context).collectLatest { speed ->
                if (speed == 0f) return@collectLatest
                var last = -1L
                while (isActive) {
                    val frame = withInfiniteAnimationFrameNanos { it }
                    if (last >= 0) {
                        val delta = (frame - last).coerceIn(0L, LIGHT_MAX_STEP_MS * 1_000_000L)
                        time.longValue += (delta * speed).toLong()
                    }
                    last = frame
                    delay(LIGHT_DELAY_MS)
                }
            }
        }
    }
    return time
}

@Composable
internal fun CornerLight(base: Color, dark: Boolean, clock: LongState) {
    Box(Modifier.fillMaxSize().clipToBounds().background(base)) {
        for (light in Light.entries) {
            val tint = light.tint(dark)
            Spacer(Modifier.fillMaxSize().graphicsLayer {
                val radius = light.radius(size, 560.dp.toPx())
                val movement = light.translation(clock.longValue / 1_000_000L, radius)
                translationX = movement.x
                translationY = movement.y
            }.drawWithCache {
                val r = light.radius(size, 560.dp.toPx()).coerceAtLeast(1f)
                val fromStart = light == Light.AQUA
                val edge = if (fromStart) Offset.Zero else Offset(size.width, size.height)
                val origin = Offset(r * .23f, r * .23f)
                val center = if (fromStart) edge + origin else edge - origin
                // Pre-softened Gaussian falloff. Each brush is cached at layout time.
                val field = Brush.radialGradient(
                    0f to tint, .22f to tint.copy(alpha = tint.alpha * .88f),
                    .48f to tint.copy(alpha = tint.alpha * .52f),
                    .75f to tint.copy(alpha = tint.alpha * .14f),
                    1f to tint.copy(alpha = 0f), center = center, radius = r
                )
                val corner = r * 1.23f
                val start = if (fromStart) edge else edge - Offset(corner, corner)
                val bounds = Size(corner, corner)
                onDrawBehind { drawRect(field, topLeft = start, size = bounds) }
            })
        }
    }
}
