package dev.dorsal

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants.*
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.hardware.usb.UsbRequest
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeoutException

private const val NO_HOST = "This phone doesn’t support USB host mode. Try Bluetooth."
private const val NO_DEVICE = "Connect one unlocked Flipper Zero with a USB data cable. Check USB OTG on your phone."
private const val UNPLUGGED = "USB disconnected. Check the cable and reconnect your Flipper."
private const val BUSY = "Can’t open your Flipper. Close other USB apps and reconnect the cable."
private const val DENIED = "Allow USB access when Android asks. Tap Try USB again to reconnect."

/** A rapid reconnect can race the old reader and its final DTR drop. Retain only a
 * completion signal across activities, never a device, native handle or context. */
internal class UsbGate(private val timeoutMs: Long = 3_500) {
    private val opening = Mutex()
    private var previous = CompletableDeferred(Unit)

    suspend fun <P : UsbPipe> open(device: FlipperDevice, create: () -> P): Pair<UsbPort, P> {
        val released = CompletableDeferred<Unit>()
        try {
            val reserved = withTimeoutOrNull(timeoutMs) {
                opening.withLock {
                    previous.await()
                    previous = released
                }
            }
            if (reserved == null) throw LinkError(BUSY)
            currentCoroutineContext().ensureActive()
            val pipe = create()
            return UsbPort(device, pipe, released) to pipe
        } catch (failure: Throwable) {
            // Cancellation can arrive after reservation or before create() returns.
            released.complete(Unit)
            throw failure
        }
    }
}

private val usbGate = UsbGate()

/** The stock and Momentum USB descriptors use STM's shared VCP ID. Require a Flipper
 * manufacturer/product marker or the serial prefix as well before touching the interfaces. */
internal fun isFlipperUsb(vendor: Int, product: Int, manufacturer: String?, name: String?, serial: String?) =
    vendor == 0x0483 && product == 0x5740 &&
        (manufacturer.equals("Flipper Devices Inc.", true) ||
            name?.startsWith("Flipper ", true) == true || serial?.startsWith("flip_") == true)

internal fun usbDeviceIdentity(serial: String?): FlipperDevice {
    // Fallback IDs are per attachment. Never resume one unidentified unit's chat on another.
    val label = serial?.takeIf { it.startsWith("flip_") && it.length > 5 }
    val token = if (label == null) UUID.randomUUID().toString() else
        MessageDigest.getInstance("SHA-256").digest(label.encodeToByteArray())
            .joinToString("") { "%02x".format(it) }
    return FlipperDevice("usb-$token", "Flipper Zero", 0)
}

private fun Intent.detached(name: String) = action == UsbManager.ACTION_USB_DEVICE_DETACHED &&
    IntentCompat.getParcelableExtra(this, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)?.deviceName == name

/** Android fills in USB permission extras inconsistently for an immutable PendingIntent.
 * A unique, app-only callback merely wakes this operation. The USB service decides access. */
internal suspend fun awaitUsbPermission(
    context: Context,
    deviceName: String,
    hasAccess: () -> Boolean,
    request: (PendingIntent) -> Unit,
    timeoutMs: Long = 60_000L,
) {
    if (hasAccess()) return
    val result = CompletableDeferred<Unit>()
    val action = context.packageName + ".USB_PERMISSION." + UUID.randomUUID()
    val callback = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == action) result.complete(Unit)
            else if (intent.detached(deviceName)) result.completeExceptionally(LinkError(UNPLUGGED))
        }
    }
    val filter = IntentFilter(action).apply { addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
    try {
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        currentCoroutineContext().ensureActive()
        request(callback)
        if (withTimeoutOrNull(timeoutMs) { result.await() } == null)
            throw LinkError("USB permission timed out. Reconnect the cable to try again.")
        if (!hasAccess()) throw LinkError(DENIED)
    } finally {
        runCatching { context.unregisterReceiver(receiver) }
        callback.cancel()
    }
}

internal suspend fun openUsb(context: Context): UsbLink {
    val app = context.applicationContext
    // withContext can discard its result on cancellation. Hold the handle until delivery.
    var opened: UsbPort? = null
    try {
        return withContext(Dispatchers.IO) {
            if (!app.packageManager.hasSystemFeature(PackageManager.FEATURE_USB_HOST)) throw LinkError(NO_HOST)
            val manager = app.getSystemService(UsbManager::class.java) ?: throw LinkError(NO_HOST)
            val candidates = manager.deviceList.values.filter {
                it.vendorId == 0x0483 && it.productId == 0x5740
            }
            val target = candidates.singleOrNull() ?: throw LinkError(NO_DEVICE)
            awaitUsbPermission(app, target.deviceName,
                hasAccess = { manager.hasPermission(target) },
                request = { manager.requestPermission(target, it) })
            currentCoroutineContext().ensureActive()
            val serial = runCatching { target.serialNumber }.getOrNull()
            if (!isFlipperUsb(target.vendorId, target.productId, target.manufacturerName, target.productName, serial))
                throw LinkError(NO_DEVICE)
            val device = usbDeviceIdentity(serial)
            val (link, pipe) = usbGate.open(device) {
                CdcPipe(app, target, manager.openDevice(target) ?: throw LinkError(BUSY))
            }
            opened = link
            pipe.connect(link::abort)
            if (manager.deviceList[target.deviceName] == null) throw LinkError(UNPLUGGED)
            link
        }
    } catch (failure: Exception) {
        opened?.close()
        currentCoroutineContext().ensureActive()
        throw when (failure) {
            is CancellationException, is LinkError -> failure
            is SecurityException -> LinkError(DENIED)
            else -> LinkError(BUSY)
        }
    }
}

/** CDC0 only, even when a second virtual serial port is present. Descriptors and
 * DTR lifecycle match furi_hal_usb_cdc.c and cli_vcp.c at flipperzero-firmware 17eb22c. */
private class CdcPipe(
    private val context: Context,
    private val usb: UsbDevice,
    private val connection: UsbDeviceConnection,
) : UsbPipe {
    private var control: UsbInterface? = null
    private var data: UsbInterface? = null
    private var receiver: BroadcastReceiver? = null
    private val input = UsbRequest()
    private val buffer = ByteBuffer.allocateDirect(64)
    private var queued = false
    private lateinit var output: UsbEndpoint

    private fun line(value: Int) =
        connection.controlTransfer(0x21, 0x22, value, 0, null, 0, 500) == 0

    fun connect(lost: (String) -> Unit) {
        val interfaces = List(usb.interfaceCount) { usb.getInterface(it) }.filter { it.alternateSetting == 0 }
        val ctl = interfaces.singleOrNull {
            it.id == 0 && it.interfaceClass == USB_CLASS_COMM && it.interfaceSubclass == 2
        } ?: throw LinkError(NO_DEVICE)
        val channel = interfaces.singleOrNull { it.id == 1 && it.interfaceClass == USB_CLASS_CDC_DATA }
            ?: throw LinkError(NO_DEVICE)
        val endpoints = List(channel.endpointCount) { channel.getEndpoint(it) }
        fun bulk(address: Int) = endpoints.singleOrNull {
            it.type == USB_ENDPOINT_XFER_BULK && it.address == address && it.maxPacketSize == 64
        } ?: throw LinkError(NO_DEVICE)
        output = bulk(0x01)
        val inbound = bulk(0x82)
        if (!connection.claimInterface(ctl, true)) throw LinkError(BUSY)
        control = ctl
        if (!connection.claimInterface(channel, true)) throw LinkError(BUSY)
        data = channel
        if (!input.initialize(connection, inbound)) throw LinkError(BUSY)
        val coding = ByteBuffer.allocate(7).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(230400).put(0).put(0).put(8).array()
        if (!line(0) || connection.controlTransfer(0x21, 0x20, 0, 0, coding, coding.size, 500) != coding.size ||
            !line(3)) throw LinkError(BUSY)
        val detach = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.detached(usb.deviceName)) lost(UNPLUGGED)
            }
        }
        receiver = detach
        ContextCompat.registerReceiver(context, detach, IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) =
        connection.bulkTransfer(output, bytes, offset, length, 1_500)

    override fun read(): ByteArray? {
        if (!queued) {
            buffer.clear()
            if (!input.queue(buffer)) throw LinkError(UNPLUGGED)
            queued = true
        }
        // A timeout leaves this transfer pending. Never queue its buffer twice.
        val completed = try { connection.requestWait(500L) } catch (_: TimeoutException) { return null }
        if (completed !== input) throw LinkError(UNPLUGGED)
        queued = false
        buffer.flip()
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    override fun close() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        if (queued) runCatching {
            input.cancel()
            connection.requestWait(500L)
        }
        runCatching { input.close() }
        if (data != null) runCatching { line(0) }
        data?.let { runCatching { connection.releaseInterface(it) } }
        control?.let { runCatching { connection.releaseInterface(it) } }
        connection.close()
    }
}
