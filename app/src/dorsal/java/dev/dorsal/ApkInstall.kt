package dev.dorsal

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.security.MessageDigest

private const val DORSAL_PACKAGE = "dev.dorsal"

@Suppress("DEPRECATION")
internal fun installedVersion(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

private fun checkUpdateFile(context: Context, apk: File) {
    val directory = File(context.cacheDir, "updates")
    require(context.packageName == DORSAL_PACKAGE && apk.parentFile == directory &&
        apk.extension.equals("apk", ignoreCase = true) &&
        Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS) &&
        Files.isRegularFile(apk.toPath(), NOFOLLOW_LINKS) && apk.length() > 0) {
        "The update file is missing or invalid. Download it again."
    }
}

/** Recheck against the bytes that passed package and signing validation, even without a GitHub digest. */
internal suspend fun cachedApkMatches(context: Context, download: DownloadedApk, size: Long): Boolean =
    withContext(Dispatchers.IO) {
        try {
            val apk = download.file
            checkUpdateFile(context, apk)
            if (apk.length() != size) return@withContext false
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(32 * 1024)
            var remaining = size
            Files.newInputStream(apk.toPath(), NOFOLLOW_LINKS).use { input ->
                while (true) {
                    ensureActive()
                    val count = input.read(buffer)
                    if (count < 0) break
                    remaining -= count
                    if (remaining < 0) return@withContext false
                    digest.update(buffer, 0, count)
                }
            }
            remaining == 0L && digest.finishHex() == download.sha256
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A cache entry can disappear between the path check and the last read.
            false
        }
    }

@Suppress("DEPRECATION")
private fun PackageInfo.releaseCode(): Long =
    if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

/** Compare all current signers. A historical certificate alone cannot authorize this release. */
@Suppress("DEPRECATION")
private fun PackageInfo.signerDigests(): Set<String> {
    val signers = if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners else signatures
    require(!signers.isNullOrEmpty()) { "Android couldn’t verify the app signature." }
    val sha256 = MessageDigest.getInstance("SHA-256")
    return signers.mapTo(mutableSetOf()) { signer ->
        val bytes = signer.toByteArray()
        require(bytes.isNotEmpty()) { "Android couldn’t read the signing certificate." }
        Base64.encodeToString(sha256.digest(bytes), Base64.NO_WRAP)
    }
}

/** Android parses the archive with signing checks enabled. The system installer verifies it again. */
@Suppress("DEPRECATION")
internal suspend fun validateUpdate(context: Context, apk: File, version: String) = withContext(Dispatchers.IO) {
    checkUpdateFile(context, apk)
    val pm = context.packageManager
    val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else PackageManager.GET_SIGNATURES
    val current = pm.getPackageInfo(context.packageName, flags)
    val update = requireNotNull(pm.getPackageArchiveInfo(apk.absolutePath, flags)) {
        "Android couldn’t verify the downloaded APK. Download it again."
    }
    require(current.packageName == DORSAL_PACKAGE && update.packageName == DORSAL_PACKAGE) {
        "This update belongs to another app."
    }
    require(version.isNotBlank() && update.versionName == version) {
        "The downloaded APK doesn’t match the selected release."
    }
    require(update.releaseCode() > current.releaseCode()) {
        "This update isn’t newer than the installed version."
    }
    require(update.signerDigests() == current.signerDigests()) {
        "The update’s signing certificate doesn’t match this installation."
    }
}

/** Called only on the user's install action after validating the completed download. */
internal fun launchUpdate(context: Context, apk: File) {
    checkUpdateFile(context, apk)
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", apk)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}
