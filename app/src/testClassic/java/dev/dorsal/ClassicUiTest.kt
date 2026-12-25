package dev.dorsal

import android.Manifest
import android.content.pm.PackageManager
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class ClassicUiTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun startsWithoutNetworkAndRecoversFromDenial() {
        assertEquals("dev.dorsal.classic", ui.activity.packageName)
        assertEquals(PackageManager.PERMISSION_DENIED,
            ui.activity.packageManager.checkPermission(Manifest.permission.INTERNET, ui.activity.packageName))
        ui.onNodeWithText("Vesper Device").assertIsDisplayed()
        ui.onNodeWithText("Disconnected").assertIsDisplayed()
        ui.onNodeWithText("Scan for Flipper").assertIsDisplayed()
        ui.runOnIdle { ViewModelProvider(ui.activity)[DeviceModel::class.java].denied() }
        ui.onNodeWithText("Open settings").assertIsDisplayed()
        ui.onNodeWithText("Error").assertIsDisplayed()
        ui.runOnIdle { ViewModelProvider(ui.activity)[DeviceModel::class.java].disconnect() }
        ui.onNodeWithText("Error").assertDoesNotExist()
        ui.onNodeWithText("Scan for Flipper").assertIsEnabled()
    }
}
