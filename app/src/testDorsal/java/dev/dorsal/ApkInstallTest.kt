package dev.dorsal

import android.app.Application
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ApkInstallTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val folder get() = File(app.cacheDir, "updates")
    private val apk by lazy {
        folder.mkdirs()
        File(folder, "Dorsal update.apk").apply { writeText("fixture") }
    }

    // Simulate Android's parsed metadata. The test files themselves are not installable.
    @Suppress("DEPRECATION")
    private fun metadata(
        id: String = "dev.dorsal",
        version: String = "2.0.0",
        code: Long = 12,
        certs: List<String> = listOf("010203")
    ) = PackageInfo().apply {
        packageName = id
        versionName = version
        val current = certs.map { Signature(it) }.toTypedArray()
        if (Build.VERSION.SDK_INT >= 28) {
            longVersionCode = code
            signingInfo = SigningInfo().also { shadowOf(it).setSignatures(current) }
        } else {
            versionCode = code.toInt()
            signatures = current
        }
    }

    private fun installed(info: PackageInfo = metadata(version = "1.0.0", code = 11)) {
        shadowOf(app.packageManager).installPackage(info)
    }

    private fun check(update: PackageInfo, expected: String = "2.0.0") {
        shadowOf(app.packageManager).setPackageArchiveInfo(apk.absolutePath, update)
        runBlocking { validateUpdate(app, apk, expected) }
    }

    @Test @Config(sdk = [26, 35])
    fun validatesWithoutLaunchingAndRejectsDifferentPackageNameVersionOrSigner() {
        installed()
        assertEquals("1.0.0", installedVersion(app))
        check(metadata())
        for (bad in listOf(
            metadata(id = "dev.dorsal.classic"), metadata(version = "2.0.0-beta"),
            metadata(code = 11), metadata(code = 10), metadata(certs = emptyList()),
            metadata(certs = listOf("090807")), metadata(certs = listOf("010203", "040506"))
        )) assertThrows(IllegalArgumentException::class.java) { check(bad) }
        assertThrows(IllegalArgumentException::class.java) { check(metadata(version = ""), "") }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun currentSignerSetMustMatchIndependentOfOrderOrHistoricalKeys() {
        installed(metadata(code = 11, certs = listOf("010203", "040506")))
        check(metadata(certs = listOf("040506", "010203")))
        assertThrows(IllegalArgumentException::class.java) { check(metadata()) }
        installed()
        val changed = metadata(certs = listOf("040506"))
        shadowOf(changed.signingInfo!!).setPastSigningCertificates(arrayOf(Signature("010203")))
        assertThrows(IllegalArgumentException::class.java) { check(changed) }
        installed(metadata(code = 11, certs = emptyList()))
        assertThrows(IllegalArgumentException::class.java) { check(metadata()) }
    }

    @Test fun comparesTheFullVersionCodeOnModernAndroid() {
        installed()
        check(metadata(code = (1L shl 32) + 1))
        installed(metadata(code = (1L shl 32) + 2))
        assertThrows(IllegalArgumentException::class.java) { check(metadata()) }
    }

    @Test fun rejectsFilesThatAndroidCannotParse() {
        installed()
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { validateUpdate(app, apk, "2.0.0") }
        }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test @Config(sdk = [26, 35])
    fun repeatVerificationRejectsIdenticalLinkedBytesAndSameSizeChanges() = runBlocking {
        apk.writeText("abc")
        val download = DownloadedApk(apk, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        assertTrue(cachedApkMatches(app, download, 3))
        assertFalse(cachedApkMatches(app, download, 4))
        val link = File(folder, "alias.apk")
        Files.createSymbolicLink(link.toPath(), apk.toPath())
        assertFalse(cachedApkMatches(app, download.copy(file = link), 3))
        apk.writeText("abd")
        assertFalse(cachedApkMatches(app, download, 3))
        assertTrue(apk.delete())
        assertFalse(cachedApkMatches(app, download, 3))
    }

    @Test fun rejectsLinkedUpdateDirectories() {
        val cache = Files.createTempDirectory(app.cacheDir.toPath(), "test-cache").toFile()
        val context = object : ContextWrapper(app) {
            override fun getCacheDir() = cache
        }
        val linked = File(cache, "updates")
        Files.createSymbolicLink(linked.toPath(), apk.parentFile!!.toPath())
        val redirected = File(linked, apk.name)
        assertTrue(redirected.isFile)
        assertThrows(IllegalArgumentException::class.java) { launchUpdate(context, redirected) }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun neitherStepAcceptsMissingEmptyNestedExternalOrLinkedFiles() {
        folder.mkdirs()
        val other = File(app.cacheDir, "other.apk").apply { writeText("outside") }
        val nested = File(folder, "nested").apply { mkdirs() }
        val link = File(folder, "linked.apk")
        Files.createSymbolicLink(link.toPath(), other.toPath())
        for (file in listOf(
            other, link, File(folder, "../other.apk"), File(folder, "missing.apk"),
            File(folder, "empty.apk").apply { createNewFile() },
            File(folder, "folder.apk").apply { mkdir() },
            File(folder, "partial.tmp").apply { writeText("partial") },
            File(nested, "hidden.apk").apply { writeText("nested") }
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                runBlocking { validateUpdate(app, file, "2.0.0") }
            }
            assertThrows(IllegalArgumentException::class.java) { launchUpdate(app, file) }
        }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun explicitHandoffGrantsTemporaryReadAccessToOnlyTheApk() {
        launchUpdate(app, apk)
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("application/vnd.android.package-archive", intent.type)
        assertEquals("content", intent.data?.scheme)
        assertEquals("dev.dorsal.updates", intent.data?.authority)
        assertEquals(apk.name, intent.data?.lastPathSegment)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK, intent.flags)
        assertThrows(IllegalArgumentException::class.java) {
            FileProvider.getUriForFile(app, "dev.dorsal.updates", File(app.cacheDir, "other.apk"))
        }
    }
}
