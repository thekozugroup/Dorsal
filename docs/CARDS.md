# Forge cards

Forge creates short public notes and HTTPS links. Try `Make a QR code for https://example.org/visit` or `Make an NFC note that says Meet at the west entrance`. Review the text before saving. Anyone who can access the exported file can read its contents. Keep private details and credentials out of cards.

| Choice | Destination | Content |
| --- | --- | --- |
| QR code | `/ext/qrcodes/<name>.qrcode` | One line of printable ASCII, up to 128 characters |
| NFC note | `/ext/nfc/<name>.nfc` | One line of UTF-8 text, up to 128 bytes |

For either format, enter a complete HTTPS address without embedded login details. For international web addresses, use the ASCII representation of the URL. The editor rejects control characters, blank messages, leading and trailing spaces, and other URI schemes. A short note gives readers more room on the small display.

## QR code

The [QRCode 2.1 app](https://lab.flipper.net/apps/qrcode) reads its single-message version 0 text format. The file contains the message. The Flipper app draws the actual QR code when opened. Its size and error correction may differ from a phone preview. See the [format and installation notes](https://github.com/bmatcuk/flipperzero-qrcode/blob/2ec19ef069862d1d6ae0b84de0184e444a976a86/README.md#L7-L43), [directory, extensions and capacity table](https://github.com/bmatcuk/flipperzero-qrcode/blob/2ec19ef069862d1d6ae0b84de0184e444a976a86/qrcode_app.c#L14-L53) and [reader](https://github.com/bmatcuk/flipperzero-qrcode/blob/2ec19ef069862d1d6ae0b84de0184e444a976a86/qrcode_app.c#L533-L597). The 128-character limit fits the app’s binary mode at QR version 6 with low error correction. Printable ASCII avoids decoding differences between readers.

## NFC note

Each file contains a single NFC Forum Text or URI record in a Flipper NFC version 4 container. The NTAG213 data area has 144 bytes available. A 128-byte note and its record framing occupy 143 bytes. The card uses a fixed synthetic Dorsal marker shared by every export. Only the public note area changes. Forge accepts neither a tag identifier nor a tag image as input. The output is an informational file with no control over the NFC radio.

The layout follows the [stock firmware container](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/lib/nfc/nfc_device.c#L154-L277), [stock NTAG file reader](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/lib/nfc/protocols/mf_ultralight/mf_ultralight.c#L242-L341), [Momentum’s blank note format](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/lib/nfc/helpers/nfc_data_generator.c#L149-L170) and [Momentum’s NDEF viewer](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/applications/main/nfc/plugins/supported_cards/ndef.c#L829-L862). The [text viewer](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/applications/main/nfc/plugins/supported_cards/ndef.c#L404-L408) skips exactly three bytes, so the record uses a status byte and the two-letter language hint `en`. The [stock viewer](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/main/nfc/plugins/supported_cards/ndef.c#L264-L307) and Momentum viewer can show an entire non-ASCII note in hexadecimal. An NFC reader can still read the original UTF-8. Use plain ASCII if you want to read the message on the Flipper itself.

## Checks

`CardFilesTest` checks the QR text file against the reader’s documented layout. It separately parses the Flipper NFC container and passes the extracted message to Android’s [NdefMessage](https://developer.android.com/reference/android/nfc/NdefMessage) and [NdefRecord](https://developer.android.com/reference/android/nfc/NdefRecord) APIs. The cases include multibyte text at the size limit, case-sensitive links, line injection, malformed input and consistency of all other file fields. Hardware checks remain open. On a Flipper with the relevant apps, verify that each saved card opens and its message matches the original. For QR, check readability on another phone at several distances.
