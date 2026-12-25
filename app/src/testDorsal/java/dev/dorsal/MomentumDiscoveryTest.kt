@file:Suppress("DEPRECATION")

package dev.dorsal

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanRecord
import android.bluetooth.le.ScanResult
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Momentum may advertise a custom name with no Flipper prefix. Parse the actual Android AD fields. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MomentumDiscoveryTest {
    @Test fun customNameUsesAdvertisedServiceAcrossHardwareColors() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT, BLUETOOTH_SCAN)
        val adapter = requireNotNull(app.getSystemService(BluetoothManager::class.java)?.adapter)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        shadowOf(adapter).setBondedDevices(emptySet())
        val model = object : LinkModel(app) {}
        try {
            model.scan()
            val scan = shadowOf(requireNotNull(adapter.bluetoothLeScanner)).scanCallbacks.single()
            for (variant in 0..4) {
                // Incomplete list of 16-bit service UUIDs (little endian), then complete local name.
                val ad = byteArrayOf(3, 2, (0x80 + variant).toByte(), 0x30, 6, 9) + "Coral".encodeToByteArray()
                val record = ReflectionHelpers.callStaticMethod<ScanRecord>(ScanRecord::class.java,
                    "parseFromBytes", ClassParameter.from(ByteArray::class.java, ad))
                val device = adapter.getRemoteDevice("80:E1:26:00:00:1$variant")
                scan.onScanResult(1, ScanResult(device, record, -55, 0L))
            }
            assertEquals(4, model.devices.size)
            assertTrue(model.devices.all { it.isConfirmedFlipper && it.name == "Coral" })
            assertFalse(model.devices.any { it.address.endsWith(":14") })
        } finally {
            model.disconnect()
            model.viewModelScope.cancel()
        }
    }
}
