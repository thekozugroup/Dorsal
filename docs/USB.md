# Connect by USB

A USB data cable lets an Android phone talk to a Flipper Zero through its serial port. Bluetooth pairing, a model provider and a companion app on the Flipper are all optional for this connection.

## First connection

1. Use a phone with USB host support. Turn on USB OTG in phone settings if your manufacturer requires it. Unlock the Flipper and return to its home screen. Close other Flipper clients.
2. Connect **one** Flipper with a data cable. The phone should act as the host. A charging indicator alone does not confirm data access.
3. Open **Settings → Connect by USB** or tap the USB shortcut in Chat or Forge. Allow USB access in Android. This permission is separate from Bluetooth and may be needed again after unplugging.
4. Look for **Connected over USB** and run **Health check**. Compare battery, storage, firmware and time with the Flipper. The connection row measures a request and reply over the cable.
5. To switch to Bluetooth, disconnect USB in Dorsal and choose **Pair a Flipper**. Only one connection can be active.

## What works over the cable

![Connecting in Forge, a verified transfer and retrying a denied connection with a simulated Flipper](usb.png)

| Goal | How to do it |
| --- | --- |
| Run checks or local commands | Choose a task in Chat, type your question or open Flipper controls. The same [14 tasks](../README.md#tools) are available on each link. |
| Use the physical buttons | Open **Use Flipper controls**. Up and Down change the selection, OK selects, Back returns. The firmware must support RPC 0.22 or later and allow virtual display input. |
| Create a file | Open [Forge](FORGE.md), edit a TV remote, QR code or NFC note and check **File preview**. **Connect by USB** keeps the current draft. Choose **Send by USB** after reviewing it. |
| Send from the Flipper menu | Save a blueprint and choose **Pin to Flipper**. Select the file on the Flipper, review its name and folder, then press OK to send. |
| Open an installed app | Stop Flipper controls. Choose an item in [Apps](APPS.md) and open it on the device. Dorsal includes shortcuts. It does not install or bundle Flipper app binaries. |

Transfers check space, avoid existing filenames, then verify the written length and device checksum. Disconnecting clears the verification message and keeps your draft. USB uses the first standard serial interface for the phone connection. Apps that change USB mode can interrupt it. The model has no raw serial or keyboard interface.

## Recovery

* **No device** — Check host mode and swap in a known data cable. Remove any hub with additional serial devices. Leave the Flipper in its usual serial mode.
* **Permission denied** — Tap **Try USB again**. If the system prompt does not appear, unplug and reconnect. Clearing Bluetooth pairing has no effect on USB access.
* **Cannot open** — Close the other client using this serial port. On custom firmware, verify that the standard serial console and RPC service are available. Return to the home screen, then reconnect.
* **Connection failed in Forge** — Choose **Back to setup** to return to your unsent blueprint. **Save blueprint** keeps the editable copy on this phone. You can reconnect from the same page and send it later.
* **Unplugged during a transfer** — Check the target file on the SD card. An interrupted transfer might leave a partial or complete file. Dorsal clears live readings, exits display mode and waits for an explicit reconnect. It never automatically resends an interrupted write.
* **Earlier chat opens read-only** — USB and Bluetooth supply different identifiers. Dorsal keeps both histories readable but matches an active conversation to the connection that created it. A changed USB serial, including some firmware renames, can change this match. When no usable serial exists, a fresh identifier is used for the attachment.

## Compatibility and verification

The Android host checks the Flipper identity and CDC interfaces. It configures the serial connection, enters the firmware’s RPC session once, verifies a ping and queries the available features. Transfer and display code is shared with the Bluetooth transport. USB uses its own flow control and timeouts.

The implementation was compared with these sources.

* [Stock CDC descriptors](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/targets/f7/furi_hal/furi_hal_usb_cdc.c), [serial lifecycle](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/services/cli/cli_vcp.c) and [RPC service](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/services/rpc/rpc_cli.c)
* [Momentum CDC descriptors](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/furi_hal/furi_hal_usb_cdc.c), [serial prompt](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/lib/toolbox/cli/shell/cli_shell_line.c) and [RPC service](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/applications/services/rpc/rpc.c#L454)
* [Flipper’s Android serial connection](https://github.com/flipperdevices/Flipper-Android-App/blob/fe6f0fe655aaf98b631653370e8ac66fcb03ea01/components/bridge/connection/transport/usb/impl/src/jvmSharedMain/kotlin/com/flipperdevices/bridge/connection/transport/usb/impl/USBDeviceConnectionApiImpl.kt#L20-L21)

Tests exercise simulated devices, permission outcomes, protocol frames, physical key events and disconnects. Physical USB host negotiation, actual SD writes and display operation on stock and Momentum hardware still need verification.

## Check a phone and firmware together

Use the same steps on each device. Record the Android version, Flipper firmware and RPC versions, cable or adapter, and the first step that differs. Keep PINs, account information and device identifiers out of any shared report.

1. Leave Bluetooth disconnected. With the Flipper unplugged, start a new QR blueprint in Forge. Enter `Cable test`. Choose **Connect by USB**, return and check that the draft is still editable.
2. Plug in the cable and connect from that draft. If Android asks for permission, deny once, then retry and allow access. The editor should return with the same text. Connecting alone should leave the SD card unchanged.
3. Run **Health check** and ask **Test the USB connection** in Chat. Compare the firmware version and battery with the handheld. The time shown for the link is a round trip for a small request. It does not measure file transfer speed.
4. In Forge, save the draft with a fresh name. Compare **File preview** with the file after **Send by USB**. Look for a verification message and one new file. Disconnect after the message appears. The draft should stay and the verification message should clear.
5. Reconnect and confirm that the transfer does not repeat. If the firmware supports Flipper controls, pin a differently named copy. Use the physical OK button to preview the destination and Back to cancel. Check that no new file appeared.
6. Repeat the preview and verified send with a TV remote and a short NFC note, using unique names. Open each file in the corresponding installed app. A missing app and a failed file transfer are separate results.
