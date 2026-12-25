// Adapted from V3SP3R FlipperBleService and DeviceScreen, AGPL-3.0. See NOTICE.md.
package dev.dorsal
/**
 * Represents a discovered or connected Flipper device
 */
data class FlipperDevice(
    val address: String,
    val name: String,
    val rssi: Int,
    val isConfirmedFlipper: Boolean = true,
    val firmwareVersion: String? = null,
    val hardwareModel: String? = null
)

/**
 * Connection state for the BLE service
 */
sealed class ConnectionState {
    object Disconnected : ConnectionState()
    object Scanning : ConnectionState()
    data class Connecting(val deviceName: String) : ConnectionState()
    data class Connected(val deviceName: String) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}
