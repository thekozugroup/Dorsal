package dev.dorsal

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi")
class UpdatesTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()
    private val requests = AtomicInteger()
    private val release = DorsalRelease("1.2.3", "v1.2.3", 3, null)
    private val metadata = """{"tag_name":"v1.2.3","draft":false,"prerelease":false,
        "assets":[{"name":"${release.fileName}","size":3,"browser_download_url":"${release.assetUrl}"}]}"""
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val digested = metadata.replace("\"size\":3", "\"size\":3,\"digest\":\"sha256:$hash\"")

    private fun start(reject: Boolean = false, response: (Int) -> Pair<Int, String>): UpdateController {
        val source = GitHubUpdates(OkHttpClient.Builder().addInterceptor { chain ->
            val (code, body) = response(requests.incrementAndGet())
            Response.Builder().code(code).request(chain.request()).protocol(Protocol.HTTP_1_1)
                .message("fixture").body(body.toResponseBody()).build()
        }.build())
        val controller = UpdateController(ui.activity.application, ui.activity.lifecycleScope, source, "0.7.0") { _, apk, name ->
            assertEquals(release.version, name)
            assertEquals("abc", apk.readText())
            require(!reject) { "Unverified package" }
        }
        val time = mutableLongStateOf(0L)
        ui.setContent {
            DorsalTheme(time) {
                Column(Modifier.fillMaxSize().padding(20.dp)) { Updates(controller) }
            }
        }
        return controller
    }

    private fun await(controller: UpdateController, ready: (UpdateStatus) -> Boolean) {
        ui.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            ready(controller.status)
        }
        ui.waitForIdle()
    }

    private fun awaitIntent(): Intent {
        var intent: Intent? = null
        ui.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            intent = shadowOf(ui.activity).nextStartedActivity
            intent != null
        }
        return requireNotNull(intent)
    }

    @Test fun openUpdatesFromSettingsAndReturnWithoutARequest() {
        val model = ViewModelProvider(ui.activity)[DorsalModel::class.java]
        val time = mutableLongStateOf(0L)
        val restore = StateRestorationTester(ui)
        restore.setContent { DorsalApp(model, time) }
        ui.onNodeWithContentDescription("Settings").performClick()
        ui.onNodeWithText("Updates").performScrollTo().performClick()
        ui.onNodeWithText("Check for updates").assertIsDisplayed()
        restore.emulateSavedInstanceStateRestore()
        ui.onNodeWithText("Check for updates").assertIsDisplayed()
        ui.onNodeWithText("thekozugroup/dorsal").assertIsDisplayed()
        assertEquals(UpdateStatus.Idle, model.updates.status)
        ui.onNodeWithContentDescription("Go back").performClick()
        ui.onNodeWithContentDescription("Settings").assertIsSelected()
    }

    @Test fun noRequestBeforeTapAndNoInstallerBeforeUserConfirmation() {
        val controller = start { 200 to if (it == 1) metadata else "abc" }
        ui.onNodeWithText("Check for updates").assertIsDisplayed()
        assertEquals(0, requests.get())
        ui.onNodeWithText("Check for updates").performClick()
        await(controller) { it is UpdateStatus.Available }
        assertEquals(1, requests.get())
        ui.onNodeWithText("Download ·", substring = true).performClick()
        await(controller) { it is UpdateStatus.Ready }
        assertEquals(2, requests.get())
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        ui.onNodeWithText("Release notes").performClick()
        assertEquals(release.pageUrl, shadowOf(ui.activity).nextStartedActivity.dataString)
    }

    @Test fun missingReleaseHasVisibleRetryAndRejectedApkNeverBecomesInstallable() {
        val controller = start(reject = true) {
            when (it) {
                1 -> 404 to ""
                2 -> 200 to metadata
                else -> 200 to "abc"
            }
        }
        ui.onNodeWithText("Check for updates").performClick()
        await(controller) { it is UpdateStatus.Failed }
        ui.onNodeWithText("No public Dorsal release", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it is UpdateStatus.Available }
        ui.onNodeWithText("Download ·", substring = true).performClick()
        await(controller) { it is UpdateStatus.Failed }
        ui.onNodeWithText("Unverified package").assertIsDisplayed()
        ui.onNodeWithText("Open Android settings").assertDoesNotExist()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test fun refreshAnOfferWithoutDownloadingItsApk() {
        val controller = start { 200 to if (it == 1) metadata else metadata.replace("1.2.3", "0.6.0") }
        ui.onNodeWithText("Check for updates").performClick()
        await(controller) { it is UpdateStatus.Available }
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it == UpdateStatus.Current }
        ui.onNodeWithText("Download ·", substring = true).assertDoesNotExist()
        assertEquals(2, requests.get())
    }

    private fun readyForInstall(offer: String = metadata, canInstall: Boolean = false,
                                later: () -> String = { "abc" }): UpdateController {
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(canInstall)
        val controller = start { 200 to when (it) {
            1 -> offer
            2 -> "abc"
            else -> later()
        } }
        ui.onNodeWithText("Check for updates").performClick()
        await(controller) { it is UpdateStatus.Available }
        ui.onNodeWithText("Download ·", substring = true).performClick()
        await(controller) { it is UpdateStatus.Ready }
        return controller
    }

    @Test fun recheckingTheSameVerifiedAssetKeepsTheDownloadUntilEviction() {
        val controller = readyForInstall(digested) { digested }
        val original = controller.status as UpdateStatus.Ready
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it is UpdateStatus.Ready }
        assertSame(original, controller.status)
        ui.onNodeWithText("Open Android settings").assertIsDisplayed()
        assertEquals(3, requests.get())
        assertTrue(original.apk.delete())
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it is UpdateStatus.Available && it.evicted }
        ui.onNodeWithText("Download ·", substring = true).assertIsDisplayed()
        assertEquals(4, requests.get())
    }

    @Test fun matchingReleaseMetadataDoesNotExcuseModifiedCachedBytes() {
        val controller = readyForInstall(digested) { digested }
        (controller.status as UpdateStatus.Ready).apk.writeText("abd")
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it is UpdateStatus.Available && it.evicted }
        ui.onNodeWithText("Download ·", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Open Android settings").assertDoesNotExist()
        assertEquals(3, requests.get())
    }

    @Test fun permissionReturnRejectsAChangedApkWithoutAPublishedDigest() {
        val controller = readyForInstall()
        val ready = controller.status as UpdateStatus.Ready
        assertNull(ready.release.sha256)
        assertEquals(hash, ready.download.sha256)
        ui.onNodeWithText("Open Android settings").performClick()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, awaitIntent().action)
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        ready.apk.writeText("abd")
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(true)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        await(controller) { it is UpdateStatus.Available && it.evicted }
        ui.onNodeWithText("Install 1.2.3").assertDoesNotExist()
        ui.onNodeWithText("Download ·", substring = true).assertIsDisplayed()
        assertEquals(2, requests.get())
        assertNull(shadowOf(ui.activity).nextStartedActivity)
    }

    @Test fun installTapRechecksBytesEvenAfterThePackageWasValidated() {
        val controller = readyForInstall(canInstall = true)
        val original = controller.status as UpdateStatus.Ready
        ui.onNodeWithText("Install 1.2.3").assertIsEnabled()
        original.apk.writeText("abd")
        ui.onNodeWithText("Install 1.2.3").performClick()
        await(controller) { it is UpdateStatus.Available && it.evicted }
        ui.onNodeWithText("The download is missing or has changed.", substring = true).assertIsDisplayed()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        assertEquals(2, requests.get())
        ui.onNodeWithText("Download ·", substring = true).performClick()
        await(controller) { it is UpdateStatus.Ready }
        assertEquals("abc", original.apk.readText())
        assertEquals(3, requests.get())
    }

    @Test fun cancellingARefreshReturnsToTheVerifiedApkWithoutInstalling() {
        val gate = CountDownLatch(1)
        val controller = readyForInstall {
            gate.await(5, TimeUnit.SECONDS)
            metadata.replace("1.2.3", "1.2.4")
        }
        val original = controller.status as UpdateStatus.Ready
        try {
            ui.onNodeWithText("Check again").performClick()
            ui.waitUntil(3_000) { requests.get() == 3 }
            ui.onNodeWithText("Cancel").performClick()
            await(controller) { it is UpdateStatus.Ready }
        } finally { gate.countDown() }
        ui.onNodeWithText("Open Android settings").assertIsDisplayed()
        assertSame(original, controller.status)
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        assertEquals(3, requests.get())
    }

    private fun assertNewDownloadRequired(offer: String, refresh: String) {
        val controller = readyForInstall(offer) { refresh }
        ui.onNodeWithText("Check again").performClick()
        await(controller) { it is UpdateStatus.Available }
        ui.onNodeWithText("Open Android settings").assertDoesNotExist()
        ui.onNodeWithText("Download ·", substring = true).assertIsDisplayed()
        assertEquals(3, requests.get())
    }

    @Test fun aRepublishedAssetWithANewDigestRequiresANewDownload() {
        assertNewDownloadRequired(digested, digested.replace(hash, "a".repeat(64)))
    }

    @Test fun aDifferentTagUrlCannotReuseTheCachedApkEvenWithTheSameDigest() {
        assertNewDownloadRequired(digested, digested.replace("v1.2.3", "1.2.3"))
    }

    @Test fun matchingSizeWithoutADigestCannotIdentifyARecheckedAsset() {
        assertNewDownloadRequired(metadata, metadata)
    }

    @Test @Config(sdk = [26, 35])
    fun returningFromPermissionScreenRequiresExplicitInstall() {
        // Robolectric changes the cache root between tests sharing one AndroidX class loader.
        // Reattach the manifest provider as Android does on startup to reset its cached root.
        val app = ui.activity.application
        @Suppress("DEPRECATION")
        val info = app.packageManager.resolveContentProvider("dev.dorsal.updates", PackageManager.GET_META_DATA)
        FileProvider().attachInfo(app, requireNotNull(info))
        readyForInstall()
        ui.onNodeWithText("Open Android settings").performClick()
        val settings = awaitIntent()
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, settings.action)
        assertEquals("package:dev.dorsal", settings.dataString)
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        shadowOf(ui.activity.packageManager).setCanRequestPackageInstalls(true)
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        ui.onNodeWithText("Install 1.2.3").assertIsDisplayed()
        assertNull(shadowOf(ui.activity).nextStartedActivity)
        ui.onNodeWithText("Install 1.2.3").performClick()
        val install = awaitIntent()
        ui.onNodeWithText("Couldn’t open Android’s installer.", substring = true).assertDoesNotExist()
        assertEquals(Intent.ACTION_VIEW, install.action)
        assertEquals("dev.dorsal.updates", install.data!!.authority)
        assertEquals("application/vnd.android.package-archive", install.type)
        assertTrue(install.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(2, requests.get())
    }

    @Test fun missingFileAfterBackgroundingAllowsAnotherDownload() {
        val controller = readyForInstall()
        val cached = (controller.status as UpdateStatus.Ready).apk
        ui.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        assertTrue(cached.delete())
        ui.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        await(controller) { it is UpdateStatus.Available && it.evicted }
        ui.onNodeWithText("The download is missing or has changed.", substring = true).assertIsDisplayed()
        ui.onNodeWithText("Download ·", substring = true).performClick()
        await(controller) { it is UpdateStatus.Ready }
        assertTrue(cached.isFile)
        assertEquals(3, requests.get())
    }

    @Test fun singleCheckCancellationAndRetryIgnoreLateReply() {
        val gate = CountDownLatch(1)
        val controller = start { n ->
            if (n == 1) gate.await(5, TimeUnit.SECONDS)
            200 to if (n == 1) metadata else metadata.replace("1.2.3", "0.7.0")
        }
        try {
            ui.runOnIdle { controller.check(); controller.check() }
            ui.waitUntil(3_000) { requests.get() > 0 }
            ui.onNodeWithText("Cancel").performClick()
            await(controller) { it == UpdateStatus.Idle }
            assertEquals(1, requests.get())
            ui.onNodeWithText("Check for updates").performClick()
            await(controller) { it == UpdateStatus.Current }
        } finally { gate.countDown() }
        ui.onNodeWithText("No newer APK is available.").assertIsDisplayed()
        assertEquals(2, requests.get())
    }
}
