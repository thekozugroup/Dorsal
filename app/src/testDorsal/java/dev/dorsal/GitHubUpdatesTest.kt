package dev.dorsal

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class GitHubUpdatesTest {
    @get:Rule val cache = TemporaryFolder()
    private val folder get() = File(cache.root, "updates")
    private val api = "https://api.github.com/repos/thekozugroup/Dorsal/releases/latest"
    private val releases = "https://github.com/thekozugroup/Dorsal/releases"
    private val cdn = "https://release-assets.githubusercontent.com/download?signature=test"
    private val hash = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad" // SHA-256 of abc
    private val release = DorsalRelease("0.7.0", "v0.7.0", 3, hash)
    private val commit = "abcdef0123".repeat(4)
    private val raw = "https://raw.githubusercontent.com/thekozugroup/Dorsal/$commit/Dorsal-0.7.0.apk"
    private val link = "[Download Dorsal 0.7.0 for Android]($raw)"
    private val marker = "<!-- dorsal-apk-v1 $commit 3 $hash -->"
    private val replies = ArrayDeque<Response.Builder>()
    private val requests = mutableListOf<Request>()
    private lateinit var call: Call

    // Terminate every request in an application interceptor, without even opening a local socket.
    private val updates = GitHubUpdates(OkHttpClient.Builder().addInterceptor { chain ->
        call = chain.call()
        requests += chain.request()
        val response = replies.removeFirstOrNull() ?: throw IOException("Unexpected request")
        response.request(chain.request()).protocol(Protocol.HTTP_1_1).message("fixture").build()
    }.build())

    private fun reply(text: String, code: Int = 200, chunked: Boolean = false) {
        val body = if (chunked) Buffer().writeUtf8(text).asResponseBody() else text.toResponseBody()
        replies += Response.Builder().code(code).body(body)
    }

    private fun redirect(url: String) {
        replies += Response.Builder().code(302).header("Location", url).body("".toResponseBody())
    }

    private fun asset(tag: String = "v0.7.0"): JSONObject {
        val name = "Dorsal-" + tag.removePrefix("v") + ".apk"
        return JSONObject().put("name", name).put("size", 3).put("state", "uploaded")
            .put("browser_download_url", "$releases/download/$tag/$name").put("digest", "sha256:$hash")
    }

    private fun latest(tag: String = "v0.7.0", apk: JSONObject = asset(tag)) =
        JSONObject().put("tag_name", tag).put("draft", false).put("prerelease", false)
            .put("assets", JSONArray().put(JSONObject().put("name", "notes.txt")).put(apk))

    private fun pinned(body: String = "$link\n$marker", tag: String = "v0.7.0") =
        latest(tag).put("assets", JSONArray()).put("body", body)

    private suspend fun noOffer(json: JSONObject) {
        val before = requests.size
        reply(json.toString())
        val offer = try { updates.check("0.6.1") } catch (_: UpdateFailure) { null }
        assertNull(json.toString(), offer)
        assertEquals(listOf(api), requests.drop(before).map { it.url.toString() })
    }

    private suspend fun failure(block: suspend () -> Unit): String {
        try { block() } catch (error: UpdateFailure) { return error.message }
        throw AssertionError("Expected an update error")
    }

    @Test fun aClosedKeepAliveSocketDoesNotPreventTheNextDownload() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setStatus("HTTP/1.0 200 OK").setBody(latest().toString())
                .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END))
            server.enqueue(MockResponse().setBody("abc"))
            server.start()
            // As in the Android staging fixture, both public routes end at the same loopback service.
            val client = GitHubUpdates(OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                chain.proceed(request.newBuilder().url(server.url(request.url.encodedPath)).build())
            }.build())
            assertEquals(release, client.check("0.6.0"))
            assertEquals("abc", client.download(release, cache.root).file.readText())
            assertEquals(2, server.requestCount)
            assertEquals("/repos/thekozugroup/Dorsal/releases/latest", server.takeRequest().path)
            assertEquals("/thekozugroup/Dorsal/releases/download/v0.7.0/Dorsal-0.7.0.apk", server.takeRequest().path)
        }
    }

    @Test fun manualCheckUsesOnlyThePublicRepositoryWithoutCredentials() = runBlocking {
        assertTrue(requests.isEmpty())
        reply(latest().toString())
        assertEquals(release, updates.check("0.6.1"))
        assertEquals("$releases/tag/v0.7.0", release.pageUrl)
        assertEquals(listOf(api), requests.map { it.url.toString() })
        assertEquals("GET", requests.single().method)
        assertNull(requests.single().body)
        assertNull(requests.single().header("Authorization"))
        assertNull(requests.single().header("Cookie"))
        assertEquals(15_000L, TimeUnit.NANOSECONDS.toMillis(call.timeout().timeoutNanos()))
    }

    @Test fun downloadsFromTheExactAsciiRepositorySpellingReturnedByGitHub() = runBlocking {
        for (repository in listOf("thekozugroup/Dorsal", "thekozugroup/dorsal", "THEKOZUGROUP/DORSAL",
            "TheKozuGroup/dOrSaL")) {
            val url = "https://github.com/$repository/releases/download/v0.7.0/Dorsal-0.7.0.apk"
            reply(latest(apk = asset().put("browser_download_url", url)).toString())
            val offer = requireNotNull(updates.check("0.6.1"))
            assertEquals(url, offer.assetUrl)
            assertEquals("$releases/tag/v0.7.0", offer.pageUrl)
            reply("abc")
            assertEquals(hash, updates.download(offer, cache.root).sha256)
            assertEquals(listOf(api, url), requests.takeLast(2).map { it.url.toString() })
        }
        assertEquals(8, requests.size)
    }

    @Test fun caseToleranceNeverExtendsToUnicodeCredentialsOrOtherPathSegments() = runBlocking {
        val url = release.assetUrl
        val bad = listOf(
            url.replace("thekozugroup", "the\u212Aozugroup"), // Kelvin sign folds to ASCII k
            url.replace("Dorsal/", "Dor\u017Fal/"), // long s folds to ASCII s
            url.replace("thekozugroup", "anotherowner"),
            url.replace("Dorsal/", "Dorsal-fork/"),
            url.replace("https:", "HTTPS:"),
            url.replace("github.com", "GitHub.com"),
            url.replace("github.com", "github.com:443"),
            url.replace("github.com", "name:pass@github.com"),
            url.replace("github.com", "github.com@other.test"),
            url.replace("thekozugroup", "%74hekozugroup"),
            url.replace("Dorsal/", "%44orsal/"),
            url.replace("/Dorsal/", "%2FDorsal/"),
            url.replace("/Dorsal/", "/other/../Dorsal/"),
            url.replace("/Dorsal/", "//Dorsal/"),
            url.replace("/releases/", "/Releases/"),
            url.replace("/download/", "/Download/"),
            url.replace("/v0.7.0/", "/V0.7.0/"),
            url.replace("/Dorsal-", "/dorsal-"),
            url.replace(".apk", ".APK"),
            url.replace(".apk", "%2Eapk"),
            url + "#fragment", url + "/", url + " "
        )
        for (candidate in bad) {
            assertNotEquals(url, candidate)
            reply(latest(apk = asset().put("browser_download_url", candidate)).toString())
            failure { updates.check("0.6.1") }
        }
        assertEquals(List(bad.size) { api }, requests.map { it.url.toString() })
    }

    @Test fun stableTagsUseNumericOrderingAcrossAllThreeComponents() = runBlocking {
        for ((installed, tag) in listOf("9.20.3" to "10.0.0", "0.9.9" to "v0.10.0", "1.0.9" to "1.0.10")) {
            reply(latest(tag).toString())
            assertEquals(tag, updates.check(installed)?.tag)
        }
        for (tag in listOf("0.7.0", "v0.6.99", "v0.07.1", "0.8", "V1.0.0", "v1.0.0-rc.2", "../1.0.0")) {
            reply(latest(tag).toString())
            assertNull(updates.check("0.7.0"))
        }
    }

    @Test fun ignoresDraftsPrereleasesAndNonMatchingAssets() = runBlocking {
        for (json in listOf(latest().put("draft", true), latest().put("prerelease", true),
            latest().put("assets", JSONArray()), latest(apk = asset().put("state", "starter")),
            latest(apk = asset().put("name", "Dorsal-debug.apk")), latest(apk = asset("v0.6.0")))) {
            reply(json.toString())
            assertNull(updates.check("0.6.1"))
        }
    }

    @Test fun pinnedReleaseUsesOnlyTheExactPublicCommitAndVerifiesTheDownload() = runBlocking {
        for ((tag, newline) in listOf("v0.7.0" to "\n", "0.10.1" to "\r\n")) {
            val version = tag.removePrefix("v")
            val lines = listOf("Release notes", "", link.replace("0.7.0", version), "More details", marker, "")
            reply(pinned(lines.joinToString(newline), tag).toString())
            val offer = requireNotNull(updates.check("0.6.1"))
            val url = raw.replace("0.7.0", version)
            assertEquals(url, offer.assetUrl)
            assertEquals("$releases/tag/$tag", offer.pageUrl)
            assertEquals(version, offer.version)
            assertEquals(3L, offer.size)
            assertEquals(hash, offer.sha256)
            reply("abc", chunked = true)
            val apk = updates.download(offer, cache.root)
            assertEquals(hash, apk.sha256)
            assertEquals(File(folder, "Dorsal-$version.apk"), apk.file)
            assertEquals("abc", apk.file.readText())
            val request = requests.last()
            assertEquals("GET", request.method)
            assertNull(request.body)
            assertNull(request.header("Authorization"))
            assertNull(request.header("Cookie"))
            assertEquals(listOf(api, url), requests.takeLast(2).map { it.url.toString() })
        }
        assertEquals(4, requests.size)
    }

    @Test fun pinnedOfferRequiresANewerStableRelease() = runBlocking {
        for (installed in listOf("0.7.0", "v0.7.0", "0.10.0", "1.0.0")) {
            reply(pinned().toString())
            assertNull(updates.check(installed))
        }
        for (flag in listOf("draft", "prerelease")) {
            reply(pinned().put(flag, true).toString())
            assertNull(updates.check("0.6.1"))
        }
        for (tag in listOf("v0.7.0-rc.1", "v0.07.0", "V0.7.0", "v0.7.1"))
            noOffer(pinned(tag = tag))
        assertTrue(requests.all { it.url.toString() == api })
    }

    @Test fun attachedApkAlwaysWinsEvenWithConflictingOrCorruptReleaseNotes() = runBlocking {
        for (notes in listOf("$link\n$marker", "$link\n$marker\n$marker", "$link\n<!-- dorsal-apk-v1 broken -->")) {
            val attached = asset().apply { remove("digest") }
            reply(latest(apk = attached).put("body", notes).toString())
            val offer = requireNotNull(updates.check("0.6.1"))
            assertEquals(release.assetUrl, offer.assetUrl)
            assertNull(offer.sha256)
            reply("xyz")
            assertEquals("xyz", updates.download(offer, cache.root).file.readText())
            assertEquals(listOf(api, release.assetUrl), requests.takeLast(2).map { it.url.toString() })
        }
    }

    @Test fun onlyAnExplicitlyEmptyAssetsArrayAllowsThePinnedRoute() = runBlocking {
        for (item in listOf(JSONObject().put("name", "notes.txt"), JSONObject.NULL, asset("v0.7.1"),
            asset().put("state", "starter"), asset().put("size", 0), asset().put("digest", "sha256:bad"),
            asset().put("browser_download_url", raw))) {
            noOffer(pinned().put("assets", JSONArray().put(item)))
        }
        noOffer(pinned().apply { remove("assets") })
        noOffer(pinned().put("assets", JSONObject.NULL))
        noOffer(pinned().put("assets", "[]"))
    }

    @Test fun pinnedSizeUsesCanonicalPositiveAsciiDecimalWithinTheApkLimit() = runBlocking {
        fun sized(value: String) = pinned("$link\n" + marker.replace(" 3 ", " $value "))
        for (size in listOf("1", "134217728")) {
            reply(sized(size).toString())
            assertEquals(size.toLong(), requireNotNull(updates.check("0.6.1")).size)
        }
        for (size in listOf("", "0", "00", "03", "+3", "-1", "3.0", "3e0", "３", "3 ", " 3",
            "134217729", "9223372036854775808", "9".repeat(65))) noOffer(sized(size))
    }

    @Test fun pinnedMarkerRequiresExactSyntaxAndLowercaseHex() = runBlocking {
        for (revision in listOf("main", commit.dropLast(1), commit + "0", commit.uppercase(),
            "g" + commit.drop(1), "０" + commit.drop(1))) {
            noOffer(pinned("$link\n$marker".replace(commit, revision)))
        }
        for (digest in listOf("", hash.dropLast(1), hash + "0", hash.uppercase(), "x" + hash.drop(1),
            "sha256:$hash")) noOffer(pinned("$link\n" + marker.replace(hash, digest)))
        for (line in listOf(" $marker", "$marker ", "prefix $marker", "$marker suffix",
            marker.replace("v1", "v2"), marker.replace("v1 ", "v1\t"), marker.replace("<!-- ", "<!--"),
            marker.replace(" -->", "-->"), marker.replace("dorsal", "Dorsal"))) noOffer(pinned("$link\n$line"))
    }

    @Test fun pinnedLinkMustMatchTheLiteralOwnerCommitVersionAndFile() = runBlocking {
        val badUrls = listOf(raw.replace("https:", "http:"), raw.replace("raw.", "name@raw."),
            raw.replace(".com/", ".com.evil.test/"), raw.replace(".com/", ".com:443/"),
            raw.replace("thekozugroup", "other"), raw.replace("thekozugroup", "TheKozuGroup"),
            raw.replace("/Dorsal/", "/dorsal/"), raw.replace("/Dorsal/", "/%44orsal/"),
            raw.replace("/Dorsal/", "/other/../Dorsal/"), raw.replace(commit, "0".repeat(40)),
            raw.replace(commit, "main"), raw.replace("Dorsal-", "dorsal-"), raw.replace("0.7.0", "0.7.1"),
            raw.replace(".apk", ".APK"), raw + "?download=1", raw + "#fragment", raw + "/")
        for (url in badUrls) noOffer(pinned(link.replace(raw, url) + "\n$marker"))
        for (line in listOf(" $link", "$link ", "Get $link", "$link here", raw,
            link.replace("Android]", "Android phone]"), link.replace("0.7.0 for", "0.7.1 for"))) {
            noOffer(pinned("$line\n$marker"))
        }
    }

    @Test fun missingOrAmbiguousPinnedRecordsNeverProduceAnOffer() = runBlocking {
        for (body in listOf("", marker, link, "$link $marker", "$link\n$marker\n$marker",
            "$link\n$link\n$marker", "$link\n$marker\n" + marker.replace(" 3 ", " 4 "),
            "$link\n$marker\n<!-- dorsal-apk-v1 malformed -->",
            "$link\n$marker\n" + link.replace(commit, "0".repeat(40)))) noOffer(pinned(body))
        noOffer(pinned().apply { remove("body") })
        noOffer(pinned().put("body", JSONObject.NULL))
        noOffer(pinned().put("body", JSONArray().put(link).put(marker)))
    }

    @Test fun pinnedDownloadRejectsEvenTheNormalGitHubAssetRedirect() = runBlocking {
        reply(pinned().toString())
        val offer = requireNotNull(updates.check("0.6.1"))
        for (location in listOf(cdn, raw, release.assetUrl, "https://objects.githubusercontent.com/asset")) {
            redirect(location)
            failure { updates.download(offer, cache.root) }
        }
        assertEquals(listOf(api, raw, raw, raw, raw), requests.map { it.url.toString() })
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun pinnedDownloadPreservesTheVerifiedFileOnDigestOrLengthMismatch() = runBlocking {
        reply(pinned().toString())
        val offer = requireNotNull(updates.check("0.6.1"))
        reply("abc")
        val saved = updates.download(offer, cache.root).file
        for (bad in listOf("abd", "ab", "abcd")) {
            reply(bad, chunked = true)
            val progress = mutableListOf<Int>()
            failure { updates.download(offer, cache.root) { progress += it } }
            assertFalse(100 in progress)
            assertEquals(saved, folder.listFiles()!!.single())
            assertEquals("abc", saved.readText())
        }
        assertEquals(listOf(api, raw, raw, raw, raw), requests.map { it.url.toString() })
    }

    @Test fun rejectsNonCanonicalUrlsMalformedDigestsAndInvalidSizes() = runBlocking {
        val url = release.assetUrl
        val unsafe = listOf(url.replace("https:", "http:"), url.replace("github.com", "github.com.test"),
            url.replace("Dorsal/", "other/"), url + "?download=1", url.replace("v0.7.0", "0.7.0"))
        val bad = unsafe.map { asset().put("browser_download_url", it) } +
            listOf(0, -1, 134217729, 3.5, "3").map { asset().put("size", it) } +
            listOf("sha256:123", "md5:$hash", "sha256:" + "z".repeat(64), true).map { asset().put("digest", it) }
        for (apk in bad) {
            reply(latest(apk = apk).toString())
            failure { updates.check("0.6.1") }
        }
        assertTrue(requests.all { it.url.toString() == api })
    }

    @Test fun metadataNeverRedirectsAndBoundsChunkedDataAndFailures() = runBlocking {
        redirect(cdn)
        failure { updates.check("0.6.1") }
        assertEquals(1, requests.size)
        reply("x".repeat(262145), chunked = true)
        failure { updates.check("0.6.1") }
        reply("{")
        failure { updates.check("0.6.1") }
        reply("{}")
        failure { updates.check("0.6.1") }
        for ((code, hint) in listOf(404 to "No public", 403 to "limited", 429 to "later", 503 to "later")) {
            reply("server details", code)
            val message = failure { updates.check("0.6.1") }
            assertTrue(message.contains(hint))
            assertFalse(message.contains("server details"))
        }
        val timeout = GitHubUpdates(OkHttpClient.Builder().addInterceptor { throw InterruptedIOException() }.build())
        assertTrue(failure { timeout.check("0.6.1") }.contains("timed out"))
    }

    @Test fun githubRedirectVerifiesShaAndPublishesTheCompleteFile() = runBlocking {
        reply(latest(apk = asset().put("digest", "sha256:" + hash.uppercase())).toString())
        val offer = requireNotNull(updates.check("0.6.1"))
        redirect(cdn)
        reply("abc", chunked = true)
        val progress = mutableListOf<Int>()
        val (file, actualDigest) = updates.download(offer, cache.root) { progress += it }
        assertEquals(hash, actualDigest)
        assertEquals(listOf(api, "$releases/download/v0.7.0/Dorsal-0.7.0.apk", cdn), requests.map { it.url.toString() })
        assertEquals(File(folder, "Dorsal-0.7.0.apk"), file)
        assertEquals("abc", file.readText())
        assertEquals(file, folder.listFiles()!!.single())
        assertEquals(listOf(0, 100), progress)
        assertEquals(120_000L, TimeUnit.NANOSECONDS.toMillis(call.timeout().timeoutNanos()))
    }

    @Test fun missingDigestStillChecksLengthAndReportsProgress() = runBlocking {
        val content = "a".repeat(100_000)
        for (unsigned in listOf(asset().apply { remove("digest") }, asset().put("digest", JSONObject.NULL))) {
            reply(latest(apk = unsigned.put("size", content.length)).toString())
            val offer = requireNotNull(updates.check("0.6.1"))
            assertNull(offer.sha256)
            reply(content)
            val progress = mutableListOf<Int>()
            val (file, actualDigest) = updates.download(offer, cache.root) { progress += it }
            assertEquals(Buffer().writeUtf8(content).readByteString().sha256().hex(), actualDigest)
            assertEquals(content, file.readText())
            assertTrue(progress.size in 3..21)
            assertEquals(0, progress.first())
            assertEquals(100, progress.last())
            assertTrue(progress.zipWithNext().all { (a, b) -> a < b })
        }
    }

    @Test fun untrustedOrRepeatedRedirectsNeverGetRequested() = runBlocking {
        for (location in listOf("http://objects.githubusercontent.com/x", "https://objects.githubusercontent.com:8443/x",
            "https://user@objects.githubusercontent.com/x", "https://github.com/unrelated",
            "https://release-assets.githubusercontent.com.example.org/x", "//example.org/x")) {
            redirect(location)
            failure { updates.download(release, cache.root) }
        }
        assertTrue(requests.all { it.url.toString() == release.assetUrl })
        redirect(cdn)
        redirect("https://objects.githubusercontent.com/again")
        failure { updates.download(release, cache.root) }
        assertEquals(cdn, requests.last().url.toString())
        assertTrue(folder.listFiles()!!.isEmpty())
    }

    @Test fun badBytesOrServerErrorsCannotReplaceAnExistingApk() = runBlocking {
        reply("abc")
        val saved = updates.download(release, cache.root).file
        for (content in listOf("abd", "ab", "abcd")) {
            reply(content, chunked = true)
            val progress = mutableListOf<Int>()
            failure { updates.download(release, cache.root) { progress += it } }
            assertFalse(100 in progress)
        }
        reply("abcd")
        failure { updates.download(release.copy(sha256 = null), cache.root) }
        reply("abc", 404)
        assertTrue(failure { updates.download(release, cache.root) }.contains("no longer"))
        assertEquals(saved, folder.listFiles()!!.single())
        assertEquals("abc", saved.readText())
    }

    @Test fun unavailableCacheDoesNotStartTheDownload() = runBlocking {
        folder.writeText("not a directory")
        assertTrue(failure { updates.download(release, cache.root) }.contains("folder"))
        assertTrue(requests.isEmpty())
    }

    @Test fun cancellingDuringStreamingStopsTheCallAndDeletesThePartial() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val unlock = CountDownLatch(1)
        val offer = release.copy(size = 100_000, sha256 = null)
        reply("a".repeat(100_000))
        val job = launch {
            updates.download(offer, cache.root) { percent ->
                if (percent > 0) {
                    started.complete(Unit)
                    unlock.await(5, TimeUnit.SECONDS)
                }
            }
        }
        try {
            withTimeout(5_000) { started.await(); job.cancelAndJoin() }
            assertTrue(call.isCanceled())
            assertTrue(folder.listFiles()!!.isEmpty())
        } finally {
            unlock.countDown()
        }
    }
}
