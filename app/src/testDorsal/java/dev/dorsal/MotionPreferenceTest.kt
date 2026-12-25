package dev.dorsal

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 30, 35], qualifiers = "w360dp-h720dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MotionPreferenceTest {
    private val noMotion = object : MotionDurationScale {
        override val scaleFactor = 0f
    }
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>(effectContext = noMotion)

    @Test fun primaryActionRemainsAccessibleAfterRestorationWithMotionDisabled() {
        val tester = StateRestorationTester(ui)
        var presses = 0
        tester.setContent {
            DorsalTheme { Primary("Check my Flipper") { presses++ } }
        }
        fun press() {
            ui.onNodeWithText("Check my Flipper").assertIsDisplayed().assertIsEnabled()
                .assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp).assertHasClickAction().performClick()
        }
        press()
        assertEquals(1, presses)
        tester.emulateSavedInstanceStateRestore()
        press()
        assertEquals(2, presses)
    }

    @Test fun lightControlsHaveOneUniformTranslucentFill() = checkFrost(dark = false)

    @Test @Config(qualifiers = "w360dp-h720dp-night-mdpi")
    fun darkControlsHaveOneUniformTranslucentFill() = checkFrost(dark = true)

    private fun checkFrost(dark: Boolean) {
        lateinit var owner: View
        ui.setContent {
            val view = LocalView.current
            SideEffect { owner = view }
            DorsalTheme {
                Column(Modifier.padding(top = 36.dp), verticalArrangement = Arrangement.spacedBy(26.dp)) {
                    // Render the real control modifier without text or icons over its interior.
                    for (tone in FrostTone.entries) {
                        Box(Modifier.size(240.dp, 56.dp).frosted(tone).testTag(tone.name))
                    }
                }
            }
        }
        val scheme = dorsalColors(dark)
        val frame = ui.runOnIdle {
            Bitmap.createBitmap(owner.width, owner.height, Bitmap.Config.ARGB_8888).also { owner.draw(Canvas(it)) }
        }
        try {
            for (tone in FrostTone.entries) {
                val bounds = ui.onNodeWithTag(tone.name).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val center = frame.getPixel(bounds.center.x.toInt(), bounds.center.y.toInt())
                val expected = tone.fill(scheme).compositeOver(scheme.background).toArgb()
                assertEquals(scheme.background.toArgb(), frame.getPixel(6, bounds.center.y.toInt()))
                // Native alpha blending rounds to eight-bit channels.
                for (shift in 0..16 step 8) {
                    val delta = abs((center ushr shift and 255) - (expected ushr shift and 255))
                    assertTrue("$tone channel $shift differed by $delta", delta <= 2)
                }
                for (column in 1..4) for (row in 1..3) {
                    val x = (bounds.left + column * bounds.width / 5).toInt()
                    val y = (bounds.top + row * bounds.height / 4).toInt()
                    assertEquals("$tone at ($x, $y)", center, frame.getPixel(x, y))
                }
            }
        } finally {
            frame.recycle()
        }
    }
}
