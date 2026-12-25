package dev.dorsal

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.max
import kotlin.math.min

class LightTest {
    @Test fun themeSurfacesAndForegroundsAreOpaqueInBothModes() {
        for (dark in listOf(false, true)) {
            val scheme = dorsalColors(dark)
            val colors = with(scheme) { listOf(
                background, onBackground, surface, onSurface, surfaceVariant, onSurfaceVariant,
                primary, onPrimary, surfaceContainerHigh, secondaryContainer, tertiary,
                tertiaryContainer, onTertiaryContainer, error
            ) }
            for (color in colors) assertEquals("dark=$dark $color", 1f, color.alpha, 0f)
            assertEquals(dark, scheme.background.luminance() < scheme.onBackground.luminance())
        }
    }

    @Test fun eachFrostToneKeepsItsTranslucentFillOverTheSolidBackground() {
        for (dark in listOf(false, true)) {
            val scheme = dorsalColors(dark)
            for (tone in FrostTone.entries) {
                val fill = tone.fill(scheme)
                val expected = when (tone) {
                    FrostTone.ACTION -> scheme.primary.copy(alpha = .87f)
                    FrostTone.DOCK -> scheme.surface.copy(alpha = .68f)
                    FrostTone.CONTROL -> scheme.surface.copy(alpha = .72f)
                    FrostTone.QUIET -> scheme.surface.copy(alpha = .60f)
                    FrostTone.DISABLED -> scheme.surfaceVariant.copy(alpha = .75f)
                }
                assertEquals("dark=$dark $tone", expected, fill)
                val rendered = fill.compositeOver(scheme.background)
                assertEquals(1f, rendered.alpha, 0f)
                assertNotEquals(scheme.background, rendered)
                assertNotEquals(fill.copy(alpha = 1f), rendered)
            }
        }
    }

    @Test fun textAndIndicatorsStayLegibleOnSolidAndTranslucentSurfaces() {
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
            val backdrop = scheme.background
            val field = scheme.surface.copy(alpha = .79f).compositeOver(backdrop)
            val selected = scheme.tertiaryContainer.copy(alpha = .85f).compositeOver(backdrop)
            val errorField = scheme.error.copy(alpha = .10f).compositeOver(field)
            val dock = FrostTone.DOCK.fill(scheme).compositeOver(backdrop)
            val surfaces = listOf(backdrop, field, selected, errorField, dock, scheme.surfaceContainerHigh)
            for (surface in surfaces) {
                check("text", scheme.onBackground, surface)
                check("detail", scheme.onSurfaceVariant, surface)
                check("accent", scheme.tertiary, surface)
                check("error", scheme.error, surface)
                for (tone in FrostTone.entries) {
                    val body = tone.fill(scheme).compositeOver(surface)
                    if (tone == FrostTone.ACTION) {
                        check("action label", scheme.onPrimary, body)
                        check("selected tab", body, surface, 3f)
                        check("pressed label", scheme.onPrimary, scheme.onPrimary.copy(.12f).compositeOver(body))
                    } else {
                        check("$tone text", scheme.onBackground, body)
                        check("$tone detail", scheme.onSurfaceVariant, body)
                        check("$tone accent", scheme.tertiary, body)
                        check("$tone error", scheme.error, body)
                    }
                }
            }
            check("answer", scheme.onBackground, scheme.secondaryContainer)
            check("selected option", scheme.onTertiaryContainer, selected)
            check("checkmark", scheme.tertiary, selected, 3f)
            println("DorsalContrast dark=$dark checks=$count minimumText=$smallest")
        }
    }
}
