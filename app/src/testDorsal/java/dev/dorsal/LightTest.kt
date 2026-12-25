package dev.dorsal

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class LightTest {
    @Test fun batterySaverAndReducedMotionTakePriorityOverDecoration() {
        for (scale in listOf(-1f, 0f, 0.5f, 1f, 1.5f, 10f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(0f, motionSpeed(scale, savingPower = true), 0f)
        }
        assertEquals(0f, motionSpeed(0f, false), 0f)
        assertEquals(0f, motionSpeed(Float.NaN, false), 0f)
        assertEquals(1f, motionSpeed(.5f, false), 0f)
        assertEquals(1f, motionSpeed(1f, false), 0f)
        assertEquals(.5f, motionSpeed(2f, false), 0f)
    }

    @Test fun cornerLightsLoopContinuouslyAndHaveLimitedTravelOnAllWindowShapes() {
        for (size in listOf(Size(320f, 600f), Size(412f, 915f), Size(740f, 300f), Size(720f, 720f),
            Size(840f, 980f), Size(1640f, 1080f))) {
            for (light in Light.entries) {
                val radius = light.radius(size, 560f)
                assertTrue(radius <= 560f)
                val start = light.translation(0L, radius)
                assertEquals(start, light.translation(light.periodMs, radius))
                var previous = start
                var travel = 0f
                for (sample in 1..620) {
                    val shift = light.translation(light.periodMs * sample / 620, radius)
                    val signed = if (light == Light.AQUA) shift else -shift
                    assertTrue(signed.x < 0 && signed.y < 0)
                    val origin = signed + Offset(.23f * radius, .23f * radius)
                    assertTrue(origin.getDistance() < .31f * radius)
                    assertTrue((shift - previous).getDistance() < radius * .0015f)
                    travel = max(travel, (shift - start).getDistance())
                    previous = shift
                }
                assertTrue(travel in (.15f * radius)..(.26f * radius))
            }
        }
    }

    @Test fun textAndIndicatorsStayLegibleAcrossAllCornerAndGlassCombinations() {
        for (dark in listOf(false, true)) {
            val scheme = dorsalColors(dark)
            var count = 0
            var smallest = Float.MAX_VALUE
            fun check(label: String, fg: Color, bg: Color, floor: Float = 4.5f) {
                val l1 = fg.luminance()
                val l2 = bg.luminance()
                val ratio = (max(l1, l2) + .05f) / (min(l1, l2) + .05f)
                assertTrue("dark=$dark $label, ratio $ratio", ratio >= floor)
                count++
                if (floor >= 4.5f) smallest = min(smallest, ratio)
            }
            for (light in Light.entries) for (step in 0..10) {
                val tint = light.tint(dark)
                val backdrop = tint.copy(alpha = tint.alpha * (step / 10f)).compositeOver(scheme.background)
                val field = scheme.surface.copy(alpha = .79f).compositeOver(backdrop)
                val selected = scheme.tertiaryContainer.copy(alpha = .85f).compositeOver(backdrop)
                for (surface in listOf(backdrop, field, selected)) {
                    check("text", scheme.onBackground, surface)
                    check("detail", scheme.onSurfaceVariant, surface)
                    check("accent", scheme.tertiary, surface)
                    check("error", scheme.error, surface)
                }
                check("answer", scheme.onBackground, scheme.secondaryContainer)
                check("selected option", scheme.onTertiaryContainer, selected)
                check("checkmark", scheme.tertiary, selected, 3f)
                for (tone in FrostTone.entries) {
                    val fill = tone.fill(scheme)
                    assertTrue(fill.alpha in .25f.. .94f)
                    val color = if (tone == FrostTone.ACTION) scheme.onPrimary else scheme.onBackground
                    val shine = tone.reflection(dark)
                    val dock = FrostTone.DOCK.fill(scheme).compositeOver(backdrop)
                    for (under in listOf(backdrop, field, dock, selected, scheme.surfaceContainerHigh)) {
                        val body = fill.compositeOver(under)
                        for (surface in listOf(body, shine.compositeOver(body))) {
                            check("$tone text", color, surface)
                            if (tone == FrostTone.ACTION) {
                                check("selected tab", surface, under, 3f)
                                check("pressed label", color, color.copy(.12f).compositeOver(surface))
                            } else {
                                check("$tone detail", scheme.onSurfaceVariant, surface)
                                check("$tone accent", scheme.tertiary, surface)
                                check("$tone error", scheme.error, surface)
                            }
                        }
                    }
                }
            }
            println("DorsalContrast dark=$dark checks=$count minimumText=$smallest")
        }
    }
}
