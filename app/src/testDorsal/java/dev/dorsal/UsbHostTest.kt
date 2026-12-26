package dev.dorsal

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.usb.UsbConfiguration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Looper
import android.os.Parcel
import android.os.Parcelable
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35])
@LooperMode(LooperMode.Mode.PAUSED)
class UsbHostTest {
    private val context: Application get() = RuntimeEnvironment.getApplication()
    private val main get() = shadowOf(Looper.getMainLooper())

    @Before fun grantAndroidXReceiverPermission() {
        // Android grants this manifest signature permission during installation.
        // Robolectric doesn't grant it when running ContextCompat on pre-33 SDKs.
        if (Build.VERSION.SDK_INT < 33) {
            shadowOf(context).grantPermissions(context.packageName + ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
        }
    }

    private fun hasReceiver(intent: Intent) = shadowOf(context).registeredReceivers.any {
        it.intentFilter.hasAction(intent.action)
    }

    // Android doesn't expose constructors for descriptors. Use API 26's public
    // parcel readers to exercise the actual UsbManager and CDC selection code.
    private fun <T> fromParcel(creator: Parcelable.Creator<T>, fill: Parcel.() -> Unit): T {
        val parcel = Parcel.obtain()
        return try {
            parcel.fill()
            parcel.setDataPosition(0)
            creator.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private fun Parcel.ints(vararg values: Int) = values.forEach { writeInt(it) }

    private fun dualCdc(name: String, input: Int = 0x82): UsbDevice {
        fun endpoint(address: Int) = fromParcel(UsbEndpoint.CREATOR) { ints(address, 2, 64, 0) }
        fun channel(id: Int, vararg endpoints: UsbEndpoint) = fromParcel(UsbInterface.CREATOR) {
            ints(id, 0)
            writeString("CDC")
            if (id % 2 == 0) ints(2, 2, 1) else ints(10, 0, 0)
            writeParcelableArray(endpoints, 0)
        }
        val config = fromParcel(UsbConfiguration.CREATOR) {
            writeInt(1)
            writeString("Dual CDC")
            ints(128, 50)
            // Deliberately present the secondary channel first.
            writeParcelableArray(arrayOf(channel(2), channel(3, endpoint(4), endpoint(0x85)),
                channel(0), channel(1, endpoint(input), endpoint(1))), 0)
        }
        return fromParcel(UsbDevice.CREATOR) {
            writeString(name)
            ints(0x0483, 0x5740, 0xef, 2, 1)
            writeString("Flipper Devices Inc.")
            writeString("Flipper Zero")
            writeString("1.0")
            writeString("flip_fixture")
            writeParcelableArray(arrayOf(config), 0)
        }
    }

    private fun detach(device: UsbDevice) {
        context.sendBroadcast(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)
            .putExtra(UsbManager.EXTRA_DEVICE, device))
        main.idle()
    }

    @Test @Config(sdk = [26])
    fun opensOnlyTheConsoleChannelAndReleasesOnMatchingDetach() = runBlocking {
        shadowOf(context.packageManager).setSystemFeature(PackageManager.FEATURE_USB_HOST, true)
        val usb = shadowOf(requireNotNull(context.getSystemService(UsbManager::class.java)))
        val malformed = dualCdc("unit", input = 0x8a)
        usb.addOrUpdateUsbDevice(malformed, true)
        val invalid = runCatching { openUsb(context) }.exceptionOrNull()
        assertTrue(invalid is LinkError)
        assertTrue(invalid?.message.orEmpty().contains("data cable"))
        usb.removeUsbDevice(malformed)

        val device = dualCdc("unit")
        usb.addOrUpdateUsbDevice(device, true)
        val link = openUsb(context)
        try {
            assertEquals(usbDeviceIdentity("flip_fixture"), link.device)
            detach(dualCdc("other"))
            detach(device)
            val reason = withTimeout(2_000) { link.awaitClosed() }
            assertTrue(reason.contains("USB disconnected"))
            assertFalse(hasReceiver(Intent(UsbManager.ACTION_USB_DEVICE_DETACHED)))
        } finally {
            link.close()
        }
    }

    @Test @Config(sdk = [26])
    fun detachingDuringThePermissionPromptCancelsItImmediately() = runBlocking {
        val device = dualCdc("unit")
        lateinit var pending: PendingIntent
        val failure = runCatching {
            awaitUsbPermission(context, "unit", { false }, {
                pending = it
                detach(device)
            }, timeoutMs = 2_000)
        }.exceptionOrNull()
        assertTrue(failure is LinkError)
        assertTrue(failure?.message.orEmpty().contains("USB disconnected"))
        assertTrue(shadowOf(pending).isCanceled)
        assertFalse(hasReceiver(shadowOf(pending).savedIntent))
    }

    @Test fun sharedStmIdAloneDoesNotIdentifyAFlipper() {
        assertFalse(isFlipperUsb(0x0483, 0x5740, "ST", "STM32 VCP", null))
        assertFalse(isFlipperUsb(0x0483, 0x5740, null, null, null))
        assertFalse(isFlipperUsb(0x0483, 0xdf11, "Flipper Devices Inc.", "Flipper Zero", "flip_alpha"))
        assertFalse(isFlipperUsb(0, 0x5740, "Flipper Devices Inc.", "Flipper Zero", "flip_alpha"))
        assertTrue(isFlipperUsb(0x0483, 0x5740, "Flipper Devices Inc.", "Custom", null))
        assertTrue(isFlipperUsb(0x0483, 0x5740, null, "Flipper Alpha", null))
        assertTrue(isFlipperUsb(0x0483, 0x5740, null, null, "flip_alpha"))
    }

    @Test fun usbHistoryIsStableWhenIdentifiedAndSeparateForUnknownDevices() {
        val device = usbDeviceIdentity("flip_alpha")
        assertEquals(device.address, usbDeviceIdentity("flip_alpha").address)
        assertNotEquals(device.address, usbDeviceIdentity("flip_beta").address)
        assertFalse(device.toString().contains("alpha"))
        assertNotEquals(usbDeviceIdentity("flip_").address, usbDeviceIdentity("flip_").address)
        assertNotEquals(usbDeviceIdentity(null).address, usbDeviceIdentity(null).address)
    }

    @Test fun unsupportedHostAndMissingCableGiveDifferentRecoveryActions() = runBlocking {
        val pm = shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_USB_HOST, false)
        val unavailable = runCatching { openUsb(context) }.exceptionOrNull()
        assertTrue(unavailable is LinkError)
        assertTrue(unavailable?.message.orEmpty().contains("host mode"))
        pm.setSystemFeature(PackageManager.FEATURE_USB_HOST, true)
        val missing = runCatching { openUsb(context) }.exceptionOrNull()
        assertTrue(missing is LinkError)
        assertTrue(missing?.message.orEmpty().contains("data cable"))
    }

    @Test fun existingGrantDoesNotOpenThePermissionDialog() = runBlocking {
        awaitUsbPermission(context, "unit", { true }, { fail("Redundant user prompt") })
    }

    @Test fun permissionReadsTheSystemGrantAndCleansUpItsPrivateCallback() = runBlocking {
        val requests = mutableSetOf<String>()
        for (grant in listOf(false, true)) {
            var access = false
            lateinit var action: Intent
            val result = runCatching {
                awaitUsbPermission(context, "unit", { access }, { callback ->
                    val shadow = shadowOf(callback)
                    action = shadow.savedIntent
                    assertEquals(context.packageName, action.getPackage())
                    assertTrue(requests.add(requireNotNull(action.action)))
                    assertTrue(shadow.flags and PendingIntent.FLAG_IMMUTABLE != 0)
                    assertTrue(shadow.flags and PendingIntent.FLAG_ONE_SHOT != 0)
                    access = grant
                    callback.send()
                    main.idle()
                }, timeoutMs = 2_000)
            }
            if (grant) result.getOrThrow()
            else {
                assertTrue(result.exceptionOrNull() is LinkError)
                assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("Allow USB"))
            }
            assertFalse(hasReceiver(action))
        }
    }

    @Test fun cancellingOrTimingOutReleasesTheReceiverAndPendingIntent() = runBlocking {
        val requested = CompletableDeferred<PendingIntent>()
        val job = launch { awaitUsbPermission(context, "unit", { false }, { requested.complete(it) }) }
        val pending = withTimeout(2_000) { requested.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertTrue(shadowOf(pending).isCanceled)
        assertFalse(hasReceiver(shadowOf(pending).savedIntent))

        lateinit var second: PendingIntent
        val failure = runCatching {
            awaitUsbPermission(context, "unit", { false }, { second = it }, timeoutMs = 30)
        }.exceptionOrNull()
        assertTrue(failure is LinkError)
        assertTrue(failure?.message.orEmpty().contains("timed out"))
        assertTrue(shadowOf(second).isCanceled)
        assertFalse(hasReceiver(shadowOf(second).savedIntent))
    }
}
