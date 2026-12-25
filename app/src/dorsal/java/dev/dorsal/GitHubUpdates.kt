package dev.dorsal

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.WRITE
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

private const val REPO = "thekozugroup/Dorsal"
private const val GITHUB = "https://github.com/"
private const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
private const val MAX_METADATA = 256L * 1024
private const val MAX_APK = 128L * 1024 * 1024
private val stable = Regex("""(0|[1-9][0-9]{0,8})(\.(0|[1-9][0-9]{0,8})){2}""")
private val commitId = Regex("[0-9a-f]{40}")
private val sha256Hex = Regex("[0-9a-f]{64}")
private val pinnedApk = Regex("<!-- dorsal-apk-v1 ([0-9a-f]{40}) ([1-9][0-9]{0,8}) ([0-9a-f]{64}) -->")

internal class UpdateFailure(override val message: String) : Exception(message)

/** The local fingerprint is also available for releases with no published digest. */
internal data class DownloadedApk(val file: File, val sha256: String)

internal fun MessageDigest.finishHex() = digest().joinToString("") { "%02x".format(it) }

private fun invalid(): Nothing = throw UpdateFailure("GitHub returned invalid release details. Try again later.")

internal data class DorsalRelease(
    val version: String,
    val tag: String,
    val size: Long,
    val sha256: String?,
    private val repository: String = REPO,
    private val downloadCommit: String? = null
) {
    init {
        // GitHub may vary the spelling of these two segments. Reject Unicode case aliases.
        if (repository.any { it.code > 127 } || !repository.equals(REPO, ignoreCase = true)) invalid()
        if (!stable.matches(version) || tag.removePrefix("v") != version) invalid()
        if (size !in 1..MAX_APK) throw UpdateFailure("The APK is empty or larger than 128 MB.")
        if (sha256 != null && !sha256Hex.matches(sha256)) invalid()
        if (downloadCommit != null && (!commitId.matches(downloadCommit) || sha256 == null)) invalid()
    }

    val pageUrl get() = "$GITHUB$REPO/releases/tag/$tag"
    val fileName get() = "Dorsal-$version.apk"
    val isAttachment get() = downloadCommit == null
    val assetUrl get() = if (isAttachment) "$GITHUB$repository/releases/download/$tag/$fileName"
        else "https://raw.githubusercontent.com/$REPO/$downloadCommit/$fileName"
}

private fun newer(version: String, installed: String): Boolean {
    val current = installed.removePrefix("v")
    if (!stable.matches(current)) throw UpdateFailure("Couldn’t identify the installed Dorsal version.")
    val local = current.split('.')
    for ((index, part) in version.split('.').withIndex()) {
        if (part != local[index]) return part.toInt() > local[index].toInt()
    }
    return false
}

// A release without attachments can point to a signed APK in this same repository.
// Derive the entire URL locally. Never follow an arbitrary link from Markdown.
private fun pinnedDownload(json: JSONObject, version: String, tag: String): DorsalRelease? {
    val notes = json.opt("body") as? String ?: return null
    if (!notes.contains("<!-- dorsal-apk-")) return null
    val marker = notes.lineSequence().singleOrNull { "<!-- dorsal-apk-" in it } ?: invalid()
    val (commit, bytes, digest) = pinnedApk.matchEntire(marker)?.destructured ?: invalid()
    val release = DorsalRelease(version, tag, bytes.toLong(), digest, downloadCommit = commit)
    val link = notes.lineSequence().singleOrNull { "[Download Dorsal " in it }
    if (link != "[Download Dorsal $version for Android](${release.assetUrl})") invalid()
    return release
}

private fun parseRelease(json: JSONObject, installed: String): DorsalRelease? {
    if (json.opt("draft") == true || json.opt("prerelease") == true) return null
    if (json.opt("draft") != false || json.opt("prerelease") != false) invalid()
    val tag = json.opt("tag_name") as? String ?: invalid()
    val version = tag.removePrefix("v")
    if (!stable.matches(version) || !newer(version, installed)) return null
    val assets = json.optJSONArray("assets") ?: invalid()
    if (assets.length() == 0) return pinnedDownload(json, version, tag)
    for (index in 0 until assets.length()) {
        val asset = assets.optJSONObject(index) ?: continue
        if (asset.opt("name") != "Dorsal-$version.apk") continue
        if (asset.has("state") && asset.opt("state") != "uploaded") continue
        val size = (asset.opt("size") as? Number)?.toString()?.toLongOrNull() ?: invalid()
        val digest = if (asset.isNull("digest")) null else {
            val value = asset.opt("digest") as? String ?: invalid()
            if (!value.startsWith("sha256:")) invalid()
            value.removePrefix("sha256:").lowercase()
        }
        // Compare the raw string before a URL parser can normalize escapes, ports or dot segments.
        val url = asset.opt("browser_download_url") as? String ?: invalid()
        val repository = url.removePrefix(GITHUB).substringBefore("/releases/")
        val release = DorsalRelease(version, tag, size, digest, repository)
        if (url != release.assetUrl) invalid()
        return release
    }
    return null
}

private fun Response.checkedBody(metadata: Boolean): ResponseBody {
    if (code == 200) return body ?: invalid()
    throw UpdateFailure(when (code) {
        404 -> if (metadata) "No public Dorsal release is available yet."
               else "This APK is no longer available. Check for updates again."
        403, 429 -> "GitHub limited this request. Try again later."
        else -> "GitHub couldn’t serve the update. Try again later."
    })
}

private fun Response.assetRedirect(): String {
    val target = header("Location")?.toHttpUrlOrNull()
    if (target == null || !target.isHttps || target.port != 443 || target.fragment != null ||
        target.username.isNotEmpty() || target.password.isNotEmpty() ||
        target.host !in setOf("release-assets.githubusercontent.com", "objects.githubusercontent.com"))
        throw UpdateFailure("The download did not point to GitHub’s release servers.")
    return target.toString()
}

private fun CoroutineScope.writeApk(body: ResponseBody, release: DorsalRelease, partial: File,
                                    digest: MessageDigest, progress: (Int) -> Unit) {
    val mismatch = "The APK size didn’t match the release. Download it again."
    if (body.contentLength() != -1L && body.contentLength() != release.size) throw UpdateFailure(mismatch)
    val input = body.byteStream()
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    var percent = 0
    // WRITE without CREATE prevents a late callback recreating a cancelled file.
    Files.newOutputStream(partial.toPath(), WRITE).use { output ->
        while (true) {
            val count = input.read(buffer)
            ensureActive()
            if (count < 0) break
            total += count
            if (total > release.size) throw UpdateFailure(mismatch)
            output.write(buffer, 0, count)
            digest.update(buffer, 0, count)
            val next = (total * 100 / release.size).toInt()
            // Bound UI updates even when a fast server delivers thousands of short reads.
            // Keep 100 for the verified file after the atomic move below.
            if (next >= percent + 5 && next < 100) {
                percent = next
                progress(next)
            }
        }
    }
    if (total != release.size) throw UpdateFailure(mismatch)
}

internal class GitHubUpdates(client: OkHttpClient? = null) {
    private val http by lazy {
        (client?.newBuilder() ?: OkHttpClient.Builder())
            // Only idempotent GETs use this client. Recover a stale pooled connection
            // before reading the response. A partial APK is never retried or appended.
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(true)
            .build()
    }

    suspend fun check(currentVersion: String): DorsalRelease? = get(LATEST) { response ->
        val body = response.checkedBody(metadata = true)
        if (body.contentLength() > MAX_METADATA || body.source().request(MAX_METADATA + 1)) invalid()
        parseRelease(JSONObject(body.source().readUtf8()), currentVersion)
    }

    suspend fun download(release: DorsalRelease, cacheDir: File, progress: (Int) -> Unit = {}): DownloadedApk =
        withContext(Dispatchers.IO) {
            val directory = File(cacheDir, "updates")
            val target = File(directory, release.fileName)
            try {
                directory.mkdirs()
                if (!Files.isDirectory(directory.toPath(), NOFOLLOW_LINKS))
                    throw UpdateFailure("Couldn’t open the update folder on this phone.")
                val partial = File.createTempFile("dorsal-", ".part", directory)
                try {
                    progress(0)
                    val digest = MessageDigest.getInstance("SHA-256")
                    fun save(response: Response) =
                        writeApk(response.checkedBody(metadata = false), release, partial, digest, progress)
                    // Only attached releases need a single signed redirect to GitHub storage.
                    val cdn = get(release.assetUrl) { response ->
                        if (release.isAttachment && response.isRedirect) response.assetRedirect()
                        else { save(response); null }
                    }
                    if (cdn != null) get(cdn, ::save)
                    val sha256 = digest.finishHex()
                    if (release.sha256 != null && sha256 != release.sha256)
                        throw UpdateFailure("The APK failed its integrity check. Download it again.")
                    ensureActive()
                    Files.move(partial.toPath(), target.toPath(), ATOMIC_MOVE)
                    progress(100)
                    DownloadedApk(target, sha256)
                } finally {
                    partial.delete()
                }
            } catch (_: IOException) {
                throw UpdateFailure("Couldn’t save the update. Check the free space on your phone.")
            }
        }

    // Keep cancellation attached until the entire response body has been consumed.
    private suspend fun <T> get(url: String, read: (Response) -> T): T = try {
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("User-Agent", "Dorsal-Android").build()
            val call = http.newCall(request)
            call.timeout().timeout(if (url == LATEST) 15L else 120L, TimeUnit.SECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = continuation.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    continuation.resumeWith(runCatching { response.use(read) })
                }
            })
        }
    } catch (_: InterruptedIOException) {
        throw UpdateFailure("GitHub timed out. Try again.")
    } catch (_: IOException) {
        throw UpdateFailure(if (url == LATEST) "Couldn’t reach GitHub. Check your connection."
            else "Download interrupted. Check your connection and available storage.")
    } catch (_: JSONException) { invalid() }
}
