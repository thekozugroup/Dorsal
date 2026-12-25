package dev.dorsal

import android.content.ComponentName
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.VectorDrawable
import android.util.TypedValue
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LauncherTest {
    private enum class Mask { Circle, Square, Squircle }

    @Test fun startingWindowMatchesTheFirstPageInBothThemes() {
        val app = RuntimeEnvironment.getApplication()
        val info = app.packageManager.getActivityInfo(ComponentName(app, MainActivity::class.java), 0)
        assertEquals(R.style.DorsalWindow, info.themeResource)
        for (dark in listOf(false, true)) {
            val context = app.createConfigurationContext(Configuration().apply {
                uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            })
            val theme = context.resources.newTheme().apply { applyStyle(info.themeResource, true) }
            for (key in listOf(android.R.attr.windowBackground, android.R.attr.colorBackground)) {
                val value = TypedValue()
                assertTrue(theme.resolveAttribute(key, value, true))
                assertEquals(dorsalColors(dark).background.toArgb(), value.data)
            }
        }
    }

    private fun outline(mask: Mask, size: Int) = Path().apply {
        val r = size / 2f
        when (mask) {
            Mask.Circle -> addCircle(r, r, r, Path.Direction.CW)
            Mask.Square -> addRect(0f, 0f, size.toFloat(), size.toFloat(), Path.Direction.CW)
            Mask.Squircle -> {
                // Superellipse with exponent four.
                fun coordinate(n: Double) = r * (1 + sign(n) * sqrt(abs(n))).toFloat()
                moveTo(2 * r, r)
                for (step in 1..180) {
                    val a = step * PI / 90
                    lineTo(coordinate(cos(a)), coordinate(sin(a)))
                }
                close()
            }
        }
    }

    private fun launcher(night: Boolean, size: Int): AdaptiveIconDrawable {
        val context = RuntimeEnvironment.getApplication().createConfigurationContext(
            Configuration().apply {
                uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
            }
        )
        val id = context.applicationInfo.icon
        assertEquals(R.drawable.launcher, id)
        val icon = requireNotNull(context.getDrawable(id)).mutate() as AdaptiveIconDrawable
        icon.setBounds(0, 0, size, size)
        assertTrue((icon.foreground as? InsetDrawable)?.drawable is BitmapDrawable)
        assertTrue((icon.monochrome as? InsetDrawable)?.drawable is VectorDrawable)
        assertEquals(requireNotNull(icon.foreground).bounds, requireNotNull(icon.monochrome).bounds)
        return icon
    }

    private fun bitmap(width: Int, height: Int = width) =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)

    // Keep Android's overscan in the sample. Rendering just the visible square could hide clipping.
    private fun visiblePixels(layer: Drawable): List<Point> {
        val bounds = layer.bounds
        val image = bitmap(bounds.width(), bounds.height())
        layer.draw(Canvas(image).apply { translate(-bounds.left.toFloat(), -bounds.top.toFloat()) })
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        return buildList {
            pixels.forEachIndexed { i, color ->
                if (Color.alpha(color) >= 128) add(Point(i % image.width + bounds.left, i / image.width + bounds.top))
            }
        }
    }

    @Test fun adaptiveLayersFitLauncherMasks() {
        val sizes = listOf(48, 96, 192)
        val gutter = 170
        val group = sizes.sum() + 4 * 24
        val header = 88
        val row = 232
        val sheet = bitmap(gutter + group * Mask.entries.size, header + row * 4)
        val canvas = Canvas(sheet)
        canvas.drawColor(Color.WHITE)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
        val failures = mutableListOf<String>()
        for ((index, label) in listOf("Day", "Night", "Themed day", "Themed night").withIndex()) {
            val night = index % 2 == 1
            val themed = index >= 2
            val top = header + index * row
            text.color = if (night) 0xff141c27.toInt() else 0xfff1f5fa.toInt()
            canvas.drawRect(0f, top.toFloat(), sheet.width.toFloat(), (top + row).toFloat(), text)
            text.color = if (night) Color.WHITE else 0xff172a40.toInt()
            text.textSize = 20f
            text.textAlign = Paint.Align.LEFT
            canvas.drawText(label, 20f, top + row / 2f + 7, text)
            var offset = 24
            for (size in sizes) {
                val icon = launcher(night, size)
                val layer = if (themed) requireNotNull(icon.monochrome) else requireNotNull(icon.foreground)
                val image = bitmap(size)
                val frame = Canvas(image)
                if (themed) {
                    // Sample wallpaper palettes. The silhouette comes from the APK.
                    frame.drawColor(if (night) 0xff134361.toInt() else 0xffc3e7ff.toInt())
                    layer.setTint(if (night) 0xffc3e7ff.toInt() else 0xff134361.toInt())
                } else {
                    requireNotNull(icon.background).draw(frame)
                    val pixels = IntArray(size * size)
                    image.getPixels(pixels, 0, size, 0, 0, size, size)
                    assertTrue("Launcher needs an opaque solid fill", pixels.all { it == 0xffe9f7ff.toInt() })
                }
                layer.draw(frame)
                val subject = visiblePixels(layer)
                assertTrue("Empty or undersized $label layer", subject.size > size * size / 20)
                val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = BitmapShader(image, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                }
                for (mask in Mask.entries) {
                    val path = outline(mask, size)
                    val region = Region().apply { setPath(path, Region(0, 0, size, size)) }
                    val clipped = subject.count { !region.contains(it.x, it.y) }
                    if (clipped > 0) failures += "$label $size px $mask clips $clipped pixels"
                    val start = gutter + mask.ordinal * group
                    val x = (start + offset).toFloat()
                    if (index == 0) {
                        text.textAlign = Paint.Align.CENTER
                        if (size == sizes.first()) {
                            text.textSize = 22f
                            canvas.drawText(mask.name, start + group / 2f, 34f, text)
                        }
                        text.textSize = 16f
                        canvas.drawText("$size px", x + size / 2f, 67f, text)
                    }
                    canvas.save()
                    canvas.translate(x, top + (row - size) / 2f)
                    canvas.drawPath(path, brush)
                    canvas.restore()
                }
                offset += size + 24
            }
        }
        val file = File(System.getProperty("renders"), "icon.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { assertTrue(sheet.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }
}
