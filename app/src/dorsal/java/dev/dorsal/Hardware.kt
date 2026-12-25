package dev.dorsal

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser

/** Decorative pairing illustration. All coordinates are in the 320 × 190 artboard. */
@Composable
internal fun Hardware(modifier: Modifier = Modifier) {
    Spacer(modifier.aspectRatio(320f / 190f).drawWithCache {
        fun path(data: String) = PathParser().parsePathString(data).toPath()
        fun shade(top: Int, bottom: Int, vararg colors: Long) =
            Brush.verticalGradient(colors.map { Color(it) }, top.toFloat(), bottom.toFloat())

        val hull = path("M24,81 L59,39 Q66,30 80,30 H239 Q251,30 259,39 L290,77 Q296,84 296,96 V122 Q296,140 278,140 H68 Q55,140 47,130 L24,101 Q16,91 24,81 Z")
        val fascia = path("M43,84 L71,43 Q76,35 86,35 H239 Q249,35 255,43 L284,78 Q289,84 289,92 V104 Q289,117 276,117 H75 Q67,117 62,111 L44,96 Q39,90 43,84 Z")
        val recess = path("M228,110 A34,34 0,1 1,255,55 L279,87 Q283,92 282,99 Q281,110 269,110 Z")
        val arrow = path("M227,49.5 Q228,48 229,49.5 L232.5,55 Q233,56 232,56 H224 Q223,56 223.5,55 Z")
        val back = path("M263,95 L268,91 V94 H272 A4,4 0,0 1,272,102 H266 V100 H272 A2,2 0,0 0,272,96 H268 V99 Z")
        val reflection = path("M84,46 H141 L95,105 H83 Q78,105 78,100 V51 Q78,46 84,46 Z")
        val sprite = lcdDolphin()
        val base = Offset(160f, 95f)
        val pad = Offset(228f, 76f)
        val unit = minOf(size.width / 320f, size.height / 190f)
        val origin = Offset(size.width / 2, size.height / 2) - base * unit
        val shadow = Brush.radialGradient(listOf(Color(0x3829405B), Color(0x0029405B)), Offset.Zero, 140f)
        val side = Brush.horizontalGradient(
            listOf(Color(0xFFBCC8D1), Color(0xFFFAFCFF), Color(0xFFBDC9D3), Color(0xFF97A8B9)), 25f, 294f
        )
        val edge = shade(30, 141, 0xFFFFFFFF, 0xFFFAFCFE, 0xFFE1E7ED, 0xFFBDC8D3)
        val shell = shade(31, 138, 0xFFF4F7FA, 0xFFFFFFFF, 0xFFF6F8FA, 0xFFE9EDF2)
        val face = shade(35, 118, 0xFFFFFFFF, 0xFFF8FBFC, 0xFFF3F5F8)
        val well = shade(42, 110, 0xFFAFB9C3, 0xFFD9DEE4, 0xFFFDFEFF)
        val rim = shade(42, 110, 0xFF636E7B, 0xFFB5BFC7, 0xFFE6EBEF)
        val lcd = shade(48, 104, 0xFFED862D, 0xFFFFB741, 0xFFFFCB58, 0xFFFFBD40, 0xFFFDA532)
        val orange = shade(46, 106, 0xFFFFA43C, 0xFFFF8A21, 0xFFF96C0B)
        val rubber = shade(62, 91, 0xFFFFFFFF, 0xFFFFFEFC, 0xFFEDE8E2)
        val dark = SolidColor(Color(0xFF462A1B))
        val cutout = SolidColor(Color(0xFFD75008))
        val white = SolidColor(Color.White)
        val grille = SolidColor(Color(0xFF959FAB))

        onDrawBehind {
            withTransform({
                translate(origin.x, origin.y)
                scale(unit, unit, Offset.Zero)
            }) {
                withTransform({
                    translate(158f, 158f)
                    rotate(-4f, Offset.Zero)
                    scale(1f, 0.18f, Offset.Zero)
                }) { drawCircle(shadow, 140f, Offset.Zero) }
                rotate(-9f, base) {
                    translate(1f, 10f) { drawPath(hull, side) }
                    translate(0f, 5f) { drawPath(hull, side) }
                    slot(grille, 215, 143, 36, 2, 1)
                    drawPath(hull, shell)
                    drawPath(hull, edge, style = Stroke(3.2f))
                    drawPath(hull, Color(0x382A4454), style = Stroke(0.6f))
                    translate(0f, -1f) { drawPath(fascia, well) }
                    translate(0f, 1f) { drawPath(fascia, white) }
                    drawPath(fascia, face)
                    drawPath(fascia, Color(0x21233749), style = Stroke(0.7f))

                    // Inset display, a small unlit indicator and a row of speaker slots.
                    slot(white, 73, 43, 118, 69, 10)
                    slot(rim, 73, 41, 118, 69, 10)
                    slot(dark, 77, 45, 110, 61, 6)
                    slot(lcd, 78, 46, 108, 59, 5)
                    drawPath(sprite, dark)
                    slot(dark, 163, 51, 15, 8, 1)
                    slot(dark, 178, 53, 2, 4, 1)
                    slot(lcd, 164, 52, 13, 6, 1)
                    slot(dark, 165, 53, 9, 4, 1)
                    drawPath(reflection, Color(0x1EFFF9E8))
                    drawCircle(white, 3.4f, Offset(198f, 106f))
                    drawCircle(grille, 2.8f, Offset(198f, 105f))
                    drawCircle(Color(0xFFC9D4DA), 1.9f, Offset(198f, 105.5f))
                    repeat(6) { i ->
                        slot(white, 145 + i * 6, 125, 3, 9, 2)
                        slot(grille, 145 + i * 6, 124, 3, 9, 2)
                    }

                    translate(0f, 1.5f) { drawPath(recess, white) }
                    drawPath(recess, well)
                    drawPath(recess, Color(0x45445870), style = Stroke(0.7f))
                    drawCircle(cutout, 31f, pad + Offset(0f, 1f))
                    drawCircle(orange, 31f, pad - Offset(0f, 1f))
                    drawCircle(Color(0x66FFF1BC), 30.5f, pad - Offset(0f, 1f), style = Stroke(0.65f))
                    repeat(4) { direction ->
                        rotate(direction * 90f, pad) {
                            translate(0f, 0.9f) { drawPath(arrow, Color(0x77FFCE87)) }
                            drawPath(arrow, cutout)
                        }
                    }
                    drawCircle(cutout, 15f, pad)
                    drawCircle(Color(0xFFD5C7BC), 13.5f, pad)
                    drawCircle(rubber, 13.5f, pad - Offset(0f, 1.6f))
                    drawCircle(cutout, 10.8f, Offset(269f, 97f))
                    drawCircle(orange, 10.8f, Offset(269f, 95.5f))
                    drawPath(back, cutout)
                }
            }
        }
    })
}

private fun DrawScope.slot(brush: Brush, x: Int, y: Int, w: Int, h: Int, radius: Int) =
    drawRoundRect(brush, Offset(x.toFloat(), y.toFloat()), Size(w.toFloat(), h.toFloat()), CornerRadius(radius.toFloat()))

private fun lcdDolphin() = Path().apply {
    val rows = listOf(
        "       ####",
        "        #####   #####",
        "         #########  ###",
        "         #####        ##",
        "       #####     ##    #",
        "      #####      ##    #####",
        "     #####               ###",
        "     ####          ##    ##",
        "    ####            ######",
        "    ###    ##          ##",
        "    ##    ###       ####",
        "   ###   ####    ####",
        "   ###   ###  ####",
        "   ##   ### ###",
        " ###########",
        "#######",
        "   ####",
        "    ###",
        "     ##"
    )
    val segments = Regex("#+")
    rows.forEachIndexed { y, row ->
        segments.findAll(row).forEach { run ->
            val left = 96f + run.range.first * 2.5f
            val top = 52f + y * 2.5f
            addRect(Rect(left, top, left + run.value.length * 2.5f, top + 2.5f))
        }
    }
}
