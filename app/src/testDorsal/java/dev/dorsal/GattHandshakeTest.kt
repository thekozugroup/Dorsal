@file:Suppress("DEPRECATION")

package dev.dorsal

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.bluetooth.*
import android.bluetooth.BluetoothGattCharacteristic.*
import android.os.Looper
import androidx.lifecycle.viewModelScope
import dev.dorsal.agent.Task
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowBluetoothGatt
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Real DorsalModel, GATT queue, BlePort and RPC reader, using only the paused Android clock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [GattHandshakeTest.Peripheral::class])
@LooperMode(LooperMode.Mode.PAUSED)
class GattHandshakeTest {
    @Implements(BluetoothGatt::class)
    class Peripheral : ShadowBluetoothGatt() {
        var mtuRequests = 0
        val subscriptions = mutableListOf<Pair<UUID, List<Byte>>>()

        @Implementation
        override fun requestMtu(mtu: Int): Boolean {
            mtuRequests++
            return true // Request accepted, but this Android stack never delivers the callback.
        }

        // Bridge the API 33 descriptor overload and read request absent in Robolectric 4.14.
        @Implementation(minSdk = 33)
        protected fun writeDescriptor(descriptor: BluetoothGattDescriptor, value: ByteArray): Int {
            subscriptions += descriptor.characteristic.uuid to value.toList()
            descriptor.setValue(value)
            return if (super.writeDescriptor(descriptor)) BluetoothStatusCodes.SUCCESS else BluetoothGatt.GATT_FAILURE
        }

        @Implementation
        protected fun readCharacteristic(characteristic: BluetoothGattCharacteristic): Boolean =
            readIncomingCharacteristic(characteristic)
    }

    private val main get() = shadowOf(Looper.getMainLooper())
    private fun uuid(suffix: String) = UUID.fromString("19ed82ae-ed21-4c9d-4145-228e${suffix}fe0000")

    private fun discover(gatt: BluetoothGatt): Peripheral {
        val peripheral = shadowOf(gatt) as Peripheral
        val service = BluetoothGattService(UUID.fromString("8fe5b3d5-2e7f-4a98-2a48-7acc60fe0000"),
            BluetoothGattService.SERVICE_TYPE_PRIMARY)
        fun channel(suffix: String, properties: Int): BluetoothGattCharacteristic {
            val c = BluetoothGattCharacteristic(uuid(suffix), properties, 0)
            service.addCharacteristic(c)
            if (properties and (PROPERTY_INDICATE or PROPERTY_NOTIFY) != 0) {
                c.addDescriptor(BluetoothGattDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"),
                    BluetoothGattDescriptor.PERMISSION_WRITE))
                peripheral.allowCharacteristicNotification(c)
            }
            return c
        }
        channel("61", PROPERTY_READ or PROPERTY_INDICATE)
        channel("62", PROPERTY_WRITE)
        channel("63", PROPERTY_READ or PROPERTY_NOTIFY).setValue(ByteArray(4)) // No credit yet.
        peripheral.addDiscoverableService(service)
        requireNotNull(peripheral.gattCallback).onConnectionStateChange(
            gatt, BluetoothGatt.GATT_SUCCESS, BluetoothProfile.STATE_CONNECTED)
        main.idle()
        return peripheral
    }

    private fun withPairedDevice(test: (DorsalModel, BluetoothDevice) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(BLUETOOTH_CONNECT, BLUETOOTH_SCAN)
        val radio = requireNotNull(app.getSystemService(BluetoothManager::class.java)?.adapter)
        shadowOf(radio).setState(BluetoothAdapter.STATE_ON)
        val item = FlipperDevice("80:E1:26:00:00:22", "Coral", -58)
        val device = radio.getRemoteDevice(item.address)
        shadowOf(device).setBondState(BluetoothDevice.BOND_BONDED)
        val model = DorsalModel(app)
        try {
            model.connect(item)
            main.idle()
            test(model, device)
        } finally {
            model.disconnect()
            model.viewModelScope.cancel()
            model.book.close()
            main.idle()
        }
    }

    private fun waitForEditor(model: DorsalModel) {
        // Settings and the blueprint archive load off the paused main looper.
        for (attempt in 1..500) {
            main.idle()
            if (!model.saving && !model.forge.busy) break
            Thread.sleep(5)
        }
        assertTrue(model.canSubmit)
        assertFalse(model.forge.busy)
    }

    @Test fun missingMtuCallbackRetriesAtDefaultPayloadAndWaitsForTheCompleteHandshake() =
        withPairedDevice { model, device ->
            val first = shadowOf(device).bluetoothGatts.single()
            val stalled = discover(first)
            val oldCallback = requireNotNull(stalled.gattCallback)
            assertEquals(1, stalled.mtuRequests)
            assertTrue(stalled.subscriptions.isEmpty())
            assertFalse(model.online)

            main.idleFor(8, TimeUnit.SECONDS) // 6.5 s operation deadline plus first 1 s backoff.
            assertTrue(stalled.isClosed)
            val attempts = shadowOf(device).bluetoothGatts
            assertEquals(2, attempts.size)
            val second = attempts.last()
            assertNotSame(first, second)
            val ready = discover(second)
            val callback = requireNotNull(ready.gattCallback)
            oldCallback.onMtuChanged(first, 247, BluetoothGatt.GATT_SUCCESS)
            main.idle()
            assertEquals(0, ready.mtuRequests)
            assertEquals(20, (callback as Gatt).payload)
            assertEquals(listOf(uuid("61") to byteArrayOf(2, 0).toList(),
                uuid("63") to byteArrayOf(1, 0).toList()), ready.subscriptions)
            assertArrayEquals(ByteArray(4), ready.latestReadBytes)
            assertArrayEquals(byteArrayOf(1, 0), ready.latestWrittenBytes) // Last descriptor, no ping.

            fun receive(suffix: String, bytes: ByteArray) {
                val c = requireNotNull(second.services.single().getCharacteristic(uuid(suffix)))
                callback.onCharacteristicChanged(second, c, bytes)
                main.idle()
            }
            receive("63", byteArrayOf(0, 0, 4, 0)) // 1,024 bytes big endian.
            assertArrayEquals(byteArrayOf(4, 8, 1, 0x2a, 0), ready.latestWrittenBytes)
            assertFalse(model.online)
            receive("61", byteArrayOf(4, 8, 1, 0x32, 0))
            assertArrayEquals(byteArrayOf(5, 8, 2, 0xba.toByte(), 2, 0), ready.latestWrittenBytes)
            receive("61", byteArrayOf(7, 8, 2, 0xc2.toByte()))
            assertTrue(model.connecting)
            receive("61", byteArrayOf(2, 2, 16, 25))
            assertTrue(model.online)
            assertEquals("0.25", model.protocol)
            assertTrue(model.supportsDisplay)

            waitForEditor(model)
            val file = "Filetype: QRCode\nVersion: 0\nMessage: Hello\n".encodeToByteArray()
            model.forge.open(ForgeDraft("Poster", ForgeType.QR, content = "Hello"))
            model.sendBlueprint()
            model.confirmBlueprint(requireNotNull(model.forge.review))
            main.idle()
            assertTrue(model.forge.sending)
            assertFalse(model.canSubmit)
            assertArrayEquals(byteArrayOf(12, 8, 3, 226.toByte(), 1, 7, 10, 5) +
                "/ext/".encodeToByteArray(), ready.latestWrittenBytes)

            // Independent storage fixtures. Ready card, directory present, file absent.
            receive("61", byteArrayOf(11, 8, 3, 234.toByte(), 1, 6, 8, 128.toByte(), 64, 16, 128.toByte(), 32))
            receive("61", byteArrayOf(9, 8, 4, 202.toByte(), 1, 4, 10, 2, 8, 1))
            assertArrayEquals("/Poster.qrcode".encodeToByteArray(), ready.latestWrittenBytes)
            receive("61", byteArrayOf(6, 8, 5, 16, 7, 34, 0))
            // The write spans four 20-byte GATT operations at the conservative payload.
            assertArrayEquals(file.copyOfRange(file.size - 20, file.size), ready.latestWrittenBytes)
            receive("61", byteArrayOf(4, 8, 6, 34, 0))
            assertArrayEquals("/Poster.qrcode".encodeToByteArray(), ready.latestWrittenBytes)
            receive("61", byteArrayOf(9, 8, 7, 202.toByte(), 1, 4, 10, 2, 24, file.size.toByte()))
            assertArrayEquals("Poster.qrcode".encodeToByteArray(), ready.latestWrittenBytes)
            val sum = MessageDigest.getInstance("MD5").digest(file).joinToString("") { "%02x".format(it) }
            val checksum = byteArrayOf(38, 8, 8, 122, 34, 10, 32) + sum.encodeToByteArray()
            receive("61", checksum.copyOfRange(0, 20))
            assertTrue(model.forge.sending)
            assertTrue(model.forge.message.isEmpty())
            receive("61", checksum.copyOfRange(20, checksum.size))
            assertFalse(model.forge.sending)
            assertTrue(model.forge.error.isEmpty())
            assertEquals("Verified on your Flipper. /ext/qrcodes/Poster.qrcode", model.forge.message)
            assertTrue(model.canSubmit)
            assertTrue(model.online)
            model.disconnect()
            main.idle()
            assertTrue(model.forge.message.isEmpty())
            assertEquals("Poster", model.forge.draft?.title)
            assertTrue(ready.isClosed)
            assertFalse(model.supportsDisplay)
            assertEquals("", model.protocol)
        }

    @Test fun lostWriteAcknowledgementReconnectsWithoutReplayingTheFile() =
        withPairedDevice { model, device ->
            fun receive(link: BluetoothGatt, bytes: ByteArray, suffix: String = "61") {
                val channel = requireNotNull(link.services.single().getCharacteristic(uuid(suffix)))
                requireNotNull(shadowOf(link).gattCallback).onCharacteristicChanged(link, channel, bytes)
                main.idle()
            }
            val version = byteArrayOf(5, 8, 2, 0xba.toByte(), 2, 0)
            fun open(link: BluetoothGatt): Peripheral {
                val peripheral = discover(link)
                requireNotNull(peripheral.gattCallback).onMtuChanged(link, 247, BluetoothGatt.GATT_SUCCESS)
                main.idle()
                receive(link, byteArrayOf(0, 0, 4, 0), "63")
                receive(link, byteArrayOf(4, 8, 1, 0x32, 0))
                assertArrayEquals(version, peripheral.latestWrittenBytes)
                receive(link, byteArrayOf(7, 8, 2, 0xc2.toByte(), 2, 2, 16, 25))
                assertTrue(model.online)
                return peripheral
            }
            val first = shadowOf(device).bluetoothGatts.single()
            val initial = open(first)
            waitForEditor(model)
            model.forge.open(ForgeDraft("Poster", ForgeType.QR, content = "Hello"))
            model.sendBlueprint()
            model.confirmBlueprint(requireNotNull(model.forge.review))
            main.idle()
            receive(first, byteArrayOf(11, 8, 3, 234.toByte(), 1, 6, 8, 128.toByte(), 64, 16, 128.toByte(), 32))
            receive(first, byteArrayOf(9, 8, 4, 202.toByte(), 1, 4, 10, 2, 8, 1))
            receive(first, byteArrayOf(6, 8, 5, 16, 7, 34, 0))
            assertTrue(model.forge.sending)
            assertTrue(requireNotNull(initial.latestWrittenBytes).decodeToString().endsWith("Message: Hello\n"))
            val previous = requireNotNull(initial.gattCallback)
            val incoming = requireNotNull(first.services.single().getCharacteristic(uuid("61")))
            previous.onConnectionStateChange(first, 133, BluetoothProfile.STATE_DISCONNECTED)
            main.idle()
            assertTrue(model.connecting)
            assertTrue(initial.isClosed)
            assertFalse(model.forge.sending)
            assertTrue(model.forge.error.contains("Check"))
            assertTrue(model.forge.message.isEmpty())
            assertNull(model.readings)

            main.idleFor(1100, TimeUnit.MILLISECONDS)
            val attempts = shadowOf(device).bluetoothGatts
            assertEquals(2, attempts.size)
            val second = attempts.last()
            val fresh = open(second)
            // Even a late success from the vanished session cannot mark the write verified.
            previous.onCharacteristicChanged(first, incoming, byteArrayOf(4, 8, 6, 34, 0))
            main.idle()
            assertArrayEquals(version, fresh.latestWrittenBytes)
            assertTrue(model.forge.error.isNotEmpty())
            assertTrue(model.forge.message.isEmpty())
            assertTrue(model.canSubmit)
            model.ask("Check Bluetooth", listOf(Task.LINK))
            main.idle()
            assertArrayEquals(byteArrayOf(4, 8, 3, 0x2a, 0), fresh.latestWrittenBytes)
            receive(second, byteArrayOf(4, 8, 3, 0x32, 0))
            assertTrue(model.messages.last().reply.contains("Bluetooth connected"))
            assertTrue(model.online)
        }
}
