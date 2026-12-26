package dev.dorsal

import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.runtime.Composable
import androidx.core.net.toUri

@Composable
internal fun rememberScan(model: LinkModel): () -> Unit {
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) {
        model.scanPermissionResult()
    }
    return { model.requestScan { permission.launch(nearbyPermissions) } }
}

internal fun Context.openSettings(remedy: Remedy) {
    val intent = when (remedy) {
        Remedy.PERMISSIONS -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri())
        Remedy.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
        else -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
    }
    runCatching { startActivity(intent) }.onFailure { startActivity(Intent(Settings.ACTION_SETTINGS)) }
}
