@file:Suppress("DEPRECATION")

package dev.dorsal

import android.Manifest.permission.ACCESS_FINE_LOCATION
import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.location.LocationManager
import android.os.Looper
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.TimeUnit

/** Real shared connection state machine with simulated Android GATT, no radio or wall-clock sleeps. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class LinkModelTest {
    private lateinit var app: Application
    private lateinit var adapter: BluetoothAdapter
    private lateinit var flipper: BluetoothDevice
    private lateinit var model: LinkModel
    private var losses = 0
    private val main get() = shadowOf(Looper.getMainLooper())
    private val callbacks get() = shadowOf(requireNotNull(adapter.bluetoothLeScanner)).scanCallbacks
    private val links get() = shadowOf(flipper).bluetoothGatts
    private val item = FlipperDevice("80:E1:26:00:00:11", "Flipper Delta", -57)

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(BLUETOOTH_SCAN, BLUETOOTH_CONNECT)
        val manager = requireNotNull(app.getSystemService(BluetoothManager::class.java))
        adapter = requireNotNull(manager.adapter)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        shadowOf(adapter).setBondedDevices(emptySet())
        flipper = adapter.getRemoteDevice(item.address)
        shadowOf(flipper).setName(item.name)
        model = object : LinkModel(app) {
            override fun onLost() { losses++ }
        }
    }

    @After fun tearDown() {
        model.disconnect()
        model.viewModelScope.cancel()
        main.idle()
    }

    private fun pairedConnect() {
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_BONDED)
        model.connect(item)
        main.idle()
        assertTrue(model.connecting)
        assertEquals(1, links.size)
    }

    private fun discover(gatt: BluetoothGatt) {
        val shadow = shadowOf(gatt)
        shadow.addDiscoverableService(BluetoothGattService(serialService, BluetoothGattService.SERVICE_TYPE_PRIMARY))
        requireNotNull(shadow.gattCallback).onConnectionStateChange(
            gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED,
        )
        main.idle()
    }

    @Test @Config(sdk = [26, 30])
    fun earlierAndroidRequiresLocationPermissionAndAnEnabledProviderToScan() {
        val location = shadowOf(requireNotNull(app.getSystemService(LocationManager::class.java)))
        assertArrayEquals(arrayOf(ACCESS_FINE_LOCATION), nearbyPermissions)
        shadowOf(app).denyPermissions(ACCESS_FINE_LOCATION)
        model.scan()
        assertEquals(Remedy.PERMISSIONS, model.remedy)
        assertFalse(model.scanning)

        shadowOf(app).grantPermissions(ACCESS_FINE_LOCATION)
        location.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
        location.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        model.scan()
        assertEquals(Remedy.LOCATION, model.remedy)
        assertFalse(model.scanning)

        location.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        model.scan()
        assertEquals(Remedy.NONE, model.remedy)
        assertTrue(model.scanning)
        assertEquals(1, callbacks.size)
        model.stopScan()
        assertTrue(callbacks.isEmpty())
    }

    @Test fun missingPermissionAndDisabledBluetoothShowDistinctRecoveryActions() {
        shadowOf(app).denyPermissions(BLUETOOTH_CONNECT)
        model.scan()
        assertTrue(model.status is ConnectionState.Error)
        assertEquals(Remedy.PERMISSIONS, model.remedy)
        assertTrue(callbacks.isEmpty())

        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT)
        shadowOf(adapter).setState(BluetoothAdapter.STATE_OFF)
        model.scan()
        assertEquals(Remedy.BLUETOOTH, model.remedy)
        assertFalse(model.scanning)

        shadowOf(adapter).setState(BluetoothAdapter.STATE_ON)
        model.scan()
        assertEquals(Remedy.NONE, model.remedy)
        assertTrue(model.scanning)
    }

    @Test fun discoveryTimesOutOnceAndOldCallbackCannotFailTheNextScan() {
        model.scan()
        val first = callbacks.single()
        model.scan()
        assertSame(first, callbacks.single())
        main.idleFor(14, TimeUnit.SECONDS)
        assertTrue(model.scanning)
        main.idleFor(2, TimeUnit.SECONDS)
        assertEquals(ConnectionState.Disconnected, model.status)
        assertTrue(model.notice.contains("No Flipper"))
        assertTrue(callbacks.isEmpty())

        model.scan()
        val second = callbacks.single()
        assertNotSame(first, second)
        first.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        first.onScanResult(1, ScanResult(flipper, null, -62, 0L))
        assertTrue(model.scanning)
        assertTrue(model.devices.isEmpty())
        second.onScanFailed(ScanCallback.SCAN_FAILED_INTERNAL_ERROR)
        assertTrue(model.status is ConnectionState.Error)
        assertTrue(callbacks.isEmpty())
    }

    @Test fun bondedChoicesExcludeUnrelatedDevicesAndMergeRepeatedSightings() {
        val other = adapter.getRemoteDevice("80:E1:26:00:00:12")
        shadowOf(other).setName("Headphones")
        shadowOf(adapter).setBondedDevices(setOf(flipper, other))
        model.scan()
        assertEquals(item.address, model.devices.single().address)
        assertTrue(model.isPaired(item.address))
        assertFalse(model.devices.single().isConfirmedFlipper)
        val scan = callbacks.single()
        scan.onScanResult(1, ScanResult(other, null, -12, 0L))
        scan.onScanResult(1, ScanResult(flipper, null, -70, 1L))
        scan.onScanResult(1, ScanResult(flipper, null, -40, 2L))
        assertEquals(-40, model.devices.single().rssi)
        model.stopScan()
        assertTrue(callbacks.isEmpty())
        main.idleFor(16, TimeUnit.SECONDS)
        assertEquals("", model.notice)
    }

    @Test fun pairingCanBeCancelledWithoutOpeningGattOrRevivingTheTimeout() {
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_BONDING)
        model.scan()
        model.connect(item)
        main.idle()
        assertTrue(model.connecting)
        assertTrue(callbacks.isEmpty())
        assertTrue(model.notice.contains("PIN"))
        model.disconnect()
        main.idleFor(50, TimeUnit.SECONDS)
        assertTrue(links.isEmpty())
        assertEquals(ConnectionState.Disconnected, model.status)
        assertNull(model.current)
        assertEquals(Remedy.NONE, model.remedy)
        assertEquals("", model.notice)
    }

    @Test fun pairingTimeoutIsRecoverableAndCannotStartGatt() {
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_NONE)
        shadowOf(flipper).setCreatedBond(true)
        model.connect(item)
        main.idle()
        assertTrue(model.connecting)
        main.idleFor(46, TimeUnit.SECONDS)
        assertTrue(model.status is ConnectionState.Error)
        assertEquals(Remedy.BLUETOOTH, model.remedy)
        assertTrue(links.isEmpty())
        model.scan()
        assertTrue(model.scanning)
    }

    @Test fun cancelledPairingDropsAnOutdatedBondedScanResult() {
        shadowOf(adapter).setBondedDevices(setOf(flipper))
        model.scan()
        assertTrue(model.isPaired(item.address))
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_BONDING)
        model.connect(item)
        main.idle()
        assertFalse(model.isPaired(item.address))
        shadowOf(app).denyPermissions(BLUETOOTH_CONNECT)
        main.idleFor(46, TimeUnit.SECONDS)
        assertTrue(links.isEmpty())
        assertEquals(Remedy.PERMISSIONS, model.remedy)
    }

    @Test fun losingTheBondDuringDiscoveryNeverPublishesAConnectedDevice() {
        pairedConnect()
        assertTrue(model.isPaired(item.address))
        val gatt = links.single()
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_NONE)
        discover(gatt)
        assertTrue(shadowOf(gatt).isClosed)
        assertTrue(model.status is ConnectionState.Error)
        assertFalse(model.isPaired(item.address))
        assertEquals(Remedy.BLUETOOTH, model.remedy)
        assertNull(model.readings)
        assertTrue(model.report.checks.isEmpty())
        main.idleFor(8, TimeUnit.SECONDS)
        assertEquals(1, links.size)
    }

    @Test fun lostPairingOnDisconnectReplacesGenericRetryWithPairingAdvice() {
        pairedConnect()
        val gatt = links.single()
        discover(gatt)
        assertTrue(model.online)
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_NONE)
        requireNotNull(shadowOf(gatt).gattCallback)
            .onConnectionStateChange(gatt, 133, BluetoothProfile.STATE_DISCONNECTED)
        main.idleFor(8, TimeUnit.SECONDS)
        assertFalse(model.isPaired(item.address))
        assertEquals(Remedy.BLUETOOTH, model.remedy)
        assertTrue(model.notice.contains("Pair"))
        assertEquals(1, links.size)
        assertNull(model.readings)
        assertTrue(model.report.checks.isEmpty())
    }

    @Test fun losingPairingDuringBackoffCancelsPendingReconnect() {
        pairedConnect()
        val gatt = links.single()
        discover(gatt)
        requireNotNull(shadowOf(gatt).gattCallback)
            .onConnectionStateChange(gatt, 133, BluetoothProfile.STATE_DISCONNECTED)
        main.idle()
        assertTrue(model.connecting)
        shadowOf(flipper).setBondState(BluetoothDevice.BOND_NONE)
        main.idleFor(8, TimeUnit.SECONDS)
        assertFalse(model.isPaired(item.address))
        assertEquals(Remedy.BLUETOOTH, model.remedy)
        assertEquals(1, links.size)
    }

    @Test fun disconnectClearsLiveStateAndIgnoresLateConnectionCallbacks() {
        pairedConnect()
        val gatt = links.single()
        val callback = requireNotNull(shadowOf(gatt).gattCallback)
        discover(gatt)
        assertTrue(model.online)
        assertEquals(item, model.current)
        assertNotNull(model.readings)
        assertEquals(2, model.report.passedCount)
        assertEquals(1, model.report.warningCount) // Simulated device omits optional battery service.
        model.disconnect()
        callback.onConnectionStateChange(gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        main.idleFor(30, TimeUnit.SECONDS)
        assertTrue(shadowOf(gatt).isClosed)
        assertEquals(ConnectionState.Disconnected, model.status)
        assertTrue(model.report.checks.isEmpty())
        assertNull(model.current)
        assertNull(model.readings)
        assertFalse(model.refreshing)
        assertEquals(1, losses)
        assertEquals(1, links.size)
    }

    @Test fun linkLossRetriesWithAFreshGattAndManualStopCancelsFurtherAttempts() {
        pairedConnect()
        val first = links.single()
        discover(first)
        assertTrue(model.online)
        val old = requireNotNull(shadowOf(first).gattCallback)
        old.onConnectionStateChange(first, 133, BluetoothProfile.STATE_DISCONNECTED)
        main.idle()
        assertTrue(model.connecting)
        assertNull(model.readings)
        assertTrue(shadowOf(first).isClosed)
        assertEquals(1, links.size)
        main.idleFor(1100, TimeUnit.MILLISECONDS)
        assertEquals(2, links.size)
        val second = links.last()
        assertNotSame(first, second)
        discover(second)
        old.onConnectionStateChange(first, 133, BluetoothProfile.STATE_DISCONNECTED)
        main.idle()
        assertTrue(model.online)
        requireNotNull(shadowOf(second).gattCallback)
            .onConnectionStateChange(second, 133, BluetoothProfile.STATE_DISCONNECTED)
        main.idle()
        assertTrue(model.connecting)
        model.disconnect()
        main.idleFor(30, TimeUnit.SECONDS)
        assertEquals(2, links.size)
        assertEquals(ConnectionState.Disconnected, model.status)
    }
}
