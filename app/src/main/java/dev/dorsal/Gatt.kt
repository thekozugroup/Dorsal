@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package dev.dorsal

import android.bluetooth.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun standard(id: String): UUID = UUID.fromString("0000$id-0000-1000-8000-00805f9b34fb")
internal val serialService: UUID = UUID.fromString("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000")

internal data class Readings(val battery: Int?, val software: String?, val hardware: String?)
internal class PairingError : IOException()
internal class LinkError(message: String) : IOException(message)

/** A new callback instance and a single operation queue per physical connection.
 * All state and API calls live on Main. Notifications never complete a pending write. */
@android.annotation.SuppressLint("MissingPermission")
internal class Gatt(private val requestLargerMtu: Boolean = true) : BluetoothGattCallback() {
    private var connection: BluetoothGatt? = null
    private var closing = false
    private var mtuReceived = false
    var mtuTimedOut = false
        private set
    private val main = Handler(Looper.getMainLooper())
    private val lock = Mutex()
    private val connected = CompletableDeferred<Unit>()
    val closed = CompletableDeferred<String>()
    val incoming = Channel<Pair<UUID, ByteArray>>(128)
    private var waiting: Pair<String, CompletableDeferred<ByteArray>>? = null
    var payload = 20
        private set

    fun close(reason: String = "Disconnected") {
        if (closing) return
        closing = true // Completing an operation may resume the session's cleanup inline.
        val gatt = connection
        connection = null
        val error = LinkError(reason)
        connected.completeExceptionally(error)
        waiting?.second?.completeExceptionally(error)
        incoming.close(error)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        closed.complete(reason)
    }

    private fun dispatch(gatt: BluetoothGatt, body: () -> Unit) {
        main.post { if (gatt === connection) body() }
    }

    private fun complete(gatt: BluetoothGatt, id: String, status: Int, data: ByteArray = byteArrayOf()) {
        val snapshot = data.copyOf()
        dispatch(gatt) {
            val (expected, result) = waiting ?: return@dispatch
            if (expected == id) {
                if (status == BluetoothGatt.GATT_SUCCESS) result.complete(snapshot)
                else if (status == 5 || status == 15) result.completeExceptionally(PairingError())
                else result.completeExceptionally(LinkError("Bluetooth operation failed ($status)"))
            }
        }
    }

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) = dispatch(gatt) {
        if (status != BluetoothGatt.GATT_SUCCESS || newState == BluetoothProfile.STATE_DISCONNECTED)
            close("Bluetooth link lost ($status)")
        else if (newState == BluetoothProfile.STATE_CONNECTED) connected.complete(Unit)
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) = complete(gatt, "services", status)
    override fun onServiceChanged(gatt: BluetoothGatt) = dispatch(gatt) { close("Device services changed") }
    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) = dispatch(gatt) {
        if (status == 0) {
            mtuReceived = true
            payload = (mtu - 3).coerceIn(20, 243)
        }
        complete(gatt, "mtu", 0)
    }

    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
        complete(g, "r${c.uuid}", status, c.value ?: byteArrayOf())
    override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) =
        complete(g, "r${c.uuid}", status, value)
    override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) =
        complete(g, "w${c.uuid}", status)
    override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) =
        complete(g, "d${d.characteristic.uuid}", status)
    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) =
        onCharacteristicChanged(g, c, c.value ?: byteArrayOf())
    override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) {
        val data = c.uuid to value.copyOf()
        dispatch(g) {
            if (incoming.trySend(data).isFailure) close("Bluetooth data arrived too quickly")
        }
    }

    private suspend fun operation(id: String, start: (BluetoothGatt) -> Boolean) = lock.withLock {
        val gatt = connection ?: throw LinkError("Connect your Flipper first")
        val result = CompletableDeferred<ByteArray>()
        waiting = id to result
        try {
            if (!start(gatt)) throw LinkError("Bluetooth is busy. Try connecting again.")
            withTimeout(6500) { result.await() }
        } catch (e: CancellationException) {
            // An ambiguous callback cannot be assigned to a later operation.
            if (id == "mtu" && e is TimeoutCancellationException) mtuTimedOut = true
            close("Bluetooth operation interrupted")
            throw e
        } finally {
            waiting = null
        }
    }

    suspend fun open(context: Context, device: BluetoothDevice) {
        connection = device.connectGatt(context, false, this, BluetoothDevice.TRANSPORT_LE)
            ?: throw LinkError("Couldn’t open Bluetooth")
        withTimeout(12000) { connected.await() }
        operation("services") { it.discoverServices() }
        if (connection?.getService(serialService) == null)
            throw LinkError("Flipper service unavailable. Enable Bluetooth on your Flipper.")
    }

    suspend fun negotiate() {
        if (mtuReceived || !requestLargerMtu) return
        try { operation("mtu") { it.requestMtu(247) } }
        catch (_: LinkError) { if (connection == null) throw LinkError("Connection lost") }
    }

    fun characteristic(service: UUID, uuid: UUID) = connection?.getService(service)?.getCharacteristic(uuid)

    suspend fun read(c: BluetoothGattCharacteristic) = operation("r${c.uuid}") { it.readCharacteristic(c) }

    suspend fun readings(): Readings {
        suspend fun data(service: String, id: String): ByteArray? {
            val c = characteristic(standard(service), standard(id)) ?: return null
            return try { read(c) } catch (e: LinkError) { if (connection == null) throw e else null }
        }
        suspend fun info(id: String) = data("180a", id)?.decodeToString()?.filter { !it.isISOControl() }
            ?.trim()?.take(80)?.ifBlank { null }
        val battery = data("180f", "2a19")?.firstOrNull()?.toInt()?.takeIf { it in 0..100 }
        return Readings(battery, info("2a28"), info("2a26"))
    }

    suspend fun subscribe(c: BluetoothGattCharacteristic, indicate: Boolean) {
        val descriptor = c.getDescriptor(standard("2902")) ?: throw LinkError("Missing subscription descriptor")
        val bytes = if (indicate) BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                    else BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        operation("d${c.uuid}") { gatt ->
            if (!gatt.setCharacteristicNotification(c, true)) return@operation false
            if (Build.VERSION.SDK_INT >= 33) gatt.writeDescriptor(descriptor, bytes) == BluetoothStatusCodes.SUCCESS
            else descriptor.setValue(bytes) && gatt.writeDescriptor(descriptor)
        }
    }

    suspend fun write(c: BluetoothGattCharacteristic, bytes: ByteArray) {
        val mode = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        operation("w${c.uuid}") { gatt ->
            if (Build.VERSION.SDK_INT >= 33) gatt.writeCharacteristic(c, bytes, mode) == BluetoothStatusCodes.SUCCESS
            else {
                c.writeType = mode
                c.setValue(bytes) && gatt.writeCharacteristic(c)
            }
        }
    }
}
