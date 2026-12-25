package dev.dorsal

import android.content.Context
import android.content.Intent
import android.provider.Settings as SystemSettings
import android.text.format.Formatter
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.io.File

internal sealed interface UpdateStatus {
    data object Idle : UpdateStatus
    data class Checking(val prior: Ready?) : UpdateStatus
    data object Current : UpdateStatus
    data class Available(val release: DorsalRelease, val evicted: Boolean = false) : UpdateStatus
    data class Downloading(val release: DorsalRelease, val percent: Int) : UpdateStatus
    data class Ready(val release: DorsalRelease, val download: DownloadedApk) : UpdateStatus {
        val apk get() = download.file
    }
    data class Failed(val message: String) : UpdateStatus
}

/** One user-initiated check or download at a time, independent of the selected chat provider. */
internal class UpdateController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val source: GitHubUpdates = GitHubUpdates(),
    val currentVersion: String = installedVersion(context),
    private val validate: suspend (Context, File, String) -> Unit = ::validateUpdate
) {
    var status by mutableStateOf<UpdateStatus>(UpdateStatus.Idle)
        private set
    private var job: Job? = null

    fun check() {
        val prior = status as? UpdateStatus.Ready
        start(UpdateStatus.Checking(prior)) {
            val release = source.check(currentVersion)
            when {
                release == null -> UpdateStatus.Current
                // A tag can be republished. Only reuse the exact asset with a matching digest.
                prior != null && release.sha256 != null && release == prior.release -> reviewed(prior)
                else -> UpdateStatus.Available(release)
            }
        }
    }

    fun download() {
        val item = (status as? UpdateStatus.Available)?.release ?: return
        start(UpdateStatus.Downloading(item, 0)) {
            val download = source.download(item, context.cacheDir) { percent ->
                // The download reader runs on OkHttp's thread. UI updates belong to this job.
                launch(Dispatchers.Main.immediate) {
                    if (status is UpdateStatus.Downloading) status = UpdateStatus.Downloading(item, percent)
                }
            }
            ensureActive()
            validate(context, download.file, item.version)
            UpdateStatus.Ready(item, download)
        }
    }

    fun reviewCache() {
        val ready = status as? UpdateStatus.Ready ?: return
        // Android may evict a cached APK while the user is on the permission screen.
        scope.launch { verifyCached(ready) }
    }

    private suspend fun reviewed(ready: UpdateStatus.Ready): UpdateStatus =
        if (cachedApkMatches(context, ready.download, ready.release.size)) ready
        else UpdateStatus.Available(ready.release, evicted = true)

    suspend fun verifyCached(ready: UpdateStatus.Ready): Boolean {
        if (status !== ready) return false
        val result = reviewed(ready)
        // A new check may have superseded this file while it was being read.
        if (status !== ready) return false
        status = result
        return result === ready
    }

    fun cancel() {
        job?.cancel()
        job = null
        status = when (val state = status) {
            is UpdateStatus.Downloading -> UpdateStatus.Available(state.release)
            is UpdateStatus.Checking -> state.prior ?: UpdateStatus.Idle
            else -> state
        }
        reviewCache()
    }

    private fun start(initial: UpdateStatus, run: suspend CoroutineScope.() -> UpdateStatus) {
        if (job?.isActive == true) return
        status = initial
        job = scope.launch {
            val result = try {
                run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: UpdateFailure) {
                UpdateStatus.Failed(e.message)
            } catch (e: IllegalArgumentException) {
                UpdateStatus.Failed(e.message ?: "Android couldn’t verify this update.")
            } catch (_: Exception) {
                UpdateStatus.Failed("Couldn’t finish the update. Check your connection and available storage.")
            }
            ensureActive()
            status = result
        }
    }
}

@Composable
internal fun Updates(controller: UpdateController) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val state = controller.status
    var canInstall by remember { mutableStateOf(false) }
    var verifying by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        canInstall = context.packageManager.canRequestPackageInstalls()
        controller.reviewCache()
    }
    val release = when (state) {
        is UpdateStatus.Available -> state.release
        is UpdateStatus.Downloading -> state.release
        is UpdateStatus.Ready -> state.release
        else -> null
    }
    val label = when (state) {
        UpdateStatus.Idle -> "Check for a new version on GitHub."
        is UpdateStatus.Checking -> "Checking for updates…"
        UpdateStatus.Current -> "No newer APK is available."
        is UpdateStatus.Failed -> state.message
        is UpdateStatus.Available -> if (state.evicted)
            "The download is missing or has changed. Download Dorsal ${state.release.version} again."
            else "Dorsal ${state.release.version} is available."
        is UpdateStatus.Downloading -> if (state.percent == 100) "Verifying the APK…" else "Downloading ${state.percent}%"
        is UpdateStatus.Ready -> if (verifying) "Verifying the APK…"
            else if (canInstall) "Dorsal ${state.release.version} is ready to install."
            else "The APK is verified. Allow installs from Dorsal in Android settings, then return here."
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Frost(Modifier.animateContentSize(tween(180))) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Dolphin(62.dp)
                Column(Modifier.weight(1f)) {
                    Text("Dorsal", fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
                    Text("Installed · ${controller.currentVersion}", color = detail)
                }
            }
            Text(label, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 18.dp)
                .semantics {
                    // Let the progress indicator speak on focus instead of queueing
                    // an announcement for each percentage change.
                    if (state !is UpdateStatus.Downloading || state.percent == 100)
                        liveRegion = LiveRegionMode.Polite
                })
            when (state) {
                is UpdateStatus.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                is UpdateStatus.Downloading -> LinearProgressIndicator({ state.percent / 100f }, Modifier.fillMaxWidth())
                else -> Unit
            }
        }
        when (state) {
            is UpdateStatus.Checking, is UpdateStatus.Downloading ->
                Secondary({ controller.cancel() }, Modifier.fillMaxWidth()) { Text("Cancel") }
            is UpdateStatus.Available -> Primary("Download · ${Formatter.formatShortFileSize(context, state.release.size)}",
                Glyph.Save) { message = ""; controller.download() }
            is UpdateStatus.Ready -> {
                Primary(if (canInstall) "Install ${state.release.version}" else "Open Android settings",
                    enabled = !verifying) {
                    if (verifying || controller.status !== state) return@Primary
                    message = ""
                    scope.launch {
                        try {
                            if (!canInstall) {
                                context.startActivity(Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                    "package:${context.packageName}".toUri()))
                            } else {
                                verifying = true
                                if (!controller.verifyCached(state) || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    return@launch
                                canInstall = context.packageManager.canRequestPackageInstalls()
                                if (canInstall) launchUpdate(context, state.apk)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            controller.reviewCache()
                            message = "Couldn’t open Android’s installer. Check again or open GitHub releases."
                        } finally {
                            verifying = false
                        }
                    }
                }
            }
            else -> Primary(if (state == UpdateStatus.Idle) "Check for updates" else "Check again", Glyph.Retry) {
                message = ""
                controller.check()
            }
        }
        if (state is UpdateStatus.Available || state is UpdateStatus.Ready) {
            FrostButton({ message = ""; controller.check() }, enabled = !verifying) { Text("Check again") }
        }
        if (message.isNotEmpty() && (state !is UpdateStatus.Available || !state.evicted)) Text(message, color = detail)
        Group {
            Option(Glyph.Report, if (release == null) "GitHub releases" else "Release notes",
                "thekozugroup/dorsal") {
                val url = release?.pageUrl ?: "https://github.com/thekozugroup/dorsal/releases"
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
                    .onFailure { message = "No browser could open the release page." }
            }
        }
        Text("Dorsal checks GitHub only when you ask. Android will ask you to confirm installation.",
            color = detail, fontSize = 14.sp, lineHeight = 20.sp)
    }
}
