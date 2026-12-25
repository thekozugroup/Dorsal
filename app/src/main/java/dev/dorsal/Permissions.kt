package dev.dorsal

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri

@Composable
internal fun rememberScan(model: LinkModel): () -> Unit {
    val context = LocalContext.current
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        if (context.mayScan()) model.scan() else model.denied()
    }
    return { if (context.mayScan()) model.scan() else permission.launch(nearbyPermissions) }
}

internal fun Context.openSettings(remedy: Remedy) {
    val intent = when (remedy) {
        Remedy.PERMISSIONS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
        Remedy.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        else -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
    }
    runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
