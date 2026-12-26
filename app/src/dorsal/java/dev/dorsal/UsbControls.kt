package dev.dorsal

import android.os.Build
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private const val USB_LABEL = "Connect by USB"

/** Keep the header on one line in narrow windows and at larger text sizes. */
@Composable
internal fun UsbShortcut(usb: () -> Unit) {
    val density = LocalDensity.current
    val width = with(density) { LocalWindowInfo.current.containerSize.width.toDp() }
    if (width < 320.dp * density.fontScale.coerceAtLeast(1f)) {
        Round(Glyph.Usb, USB_LABEL, usb)
    } else {
        FrostButton(usb, Modifier.semantics { contentDescription = USB_LABEL }) {
            Mark(Glyph.Usb)
            Spacer(Modifier.width(6.dp))
            Text("Use USB")
        }
    }
}

@Composable
internal fun UsbOption(usb: () -> Unit, enabled: Boolean = true) {
    Option(Glyph.Usb, USB_LABEL, "Use a USB data cable", enabled = enabled, action = usb)
}

/** Generic Connect requests always let the user choose before asking Android for access. */
@Composable
internal fun ConnectionOptions(
    bluetooth: () -> Unit,
    usb: () -> Unit,
    enabled: Boolean = true
) {
    Group {
        Option(Glyph.Bluetooth, "Connect by Bluetooth", if (Build.VERSION.SDK_INT <= 30)
            "Bluetooth scanning needs Location access" else "Scan for nearby devices",
            enabled = enabled, action = bluetooth)
        UsbOption(usb, enabled)
    }
}
