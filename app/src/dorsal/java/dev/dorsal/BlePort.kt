package dev.dorsal

import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattCharacteristic.*
import java.nio.ByteBuffer
import java.util.UUID

/** UUID suffixes are relative to the Flipper. Its TX is our inbound indication. */
internal class BlePort(private val link: Gatt) : SerialPort {
    private fun serial(suffix: String, property: Int): BluetoothGattCharacteristic {
        val uuid = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e${suffix}fe0000")
        return link.characteristic(serialService, uuid)?.takeIf { it.properties and property == property }
            ?: throw LinkError("Firmware does not provide the expected Bluetooth service")
    }
    private val tx = serial("61", PROPERTY_INDICATE)
    private val rx = serial("62", PROPERTY_WRITE)
    private val flow = serial("63", PROPERTY_NOTIFY or PROPERTY_READ)

    private fun count(bytes: ByteArray): Int {
        if (bytes.size != 4) throw LinkError("Invalid Bluetooth buffer size")
        return ByteBuffer.wrap(bytes).int
    }
    override val chunkSize get() = link.payload
    override suspend fun start(): Int {
        link.negotiate()
        link.subscribe(tx, indicate = true)
        link.subscribe(flow, indicate = false)
        return count(link.read(flow))
    }

    override suspend fun send(bytes: ByteArray) = link.write(rx, bytes)
    override suspend fun next(): Packet {
        while (true) {
            val (uuid, data) = link.incoming.receive()
            when (uuid) {
                tx.uuid -> return Packet.Data(data)
                flow.uuid -> return Packet.Credit(count(data))
            }
        }
    }
    override fun abort(reason: String) = link.close(reason)
}
