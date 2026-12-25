package dev.dorsal

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.vesper.flipper.ui.theme.VesperTheme

internal class DeviceModel(app: Application) : LinkModel(app)

class MainActivity : ComponentActivity() {
    private val device by viewModels<DeviceModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            VesperTheme {
                val scan = rememberScan(device)
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    LazyColumn(Modifier.safeDrawingPadding(), contentPadding = PaddingValues(20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        item { Text("Vesper Device", style = MaterialTheme.typography.headlineMedium) }
                        item { ConnectionStatusCard(device.status, device.current, device::disconnect) }
                        if (device.online) {
                            device.readings?.let { item { DeviceInfoCard(it) } }
                            item { Text(device.report.summary) }
                            item {
                                Button(device::refresh, Modifier.fillMaxWidth(), enabled = !device.refreshing) {
                                    Text(if (device.refreshing) "Refreshing…" else "Refresh")
                                }
                            }
                        } else {
                            if (device.status !is ConnectionState.Error) {
                                item { Text(device.notice.ifBlank { "Enable Bluetooth on your Flipper, then scan and select it to pair." }) }
                            }
                            if (device.remedy != Remedy.NONE) item {
                                OutlinedButton({ openSettings(device.remedy) }) { Text("Open settings") }
                            }
                            if (device.connecting) item {
                                OutlinedButton(device::disconnect) { Text("Cancel connection") }
                            } else {
                                item { ScanSection(device.scanning, scan, device::stopScan) }
                                items(device.devices, key = { it.address }) { item ->
                                    DeviceListItem(item, false) { device.connect(item) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    override fun onStop() {
        if (!isChangingConfigurations) device.stopScan()
        super.onStop()
    }
}
