package dev.dorsal.agent

import dev.dorsal.CatalogApp

/** Always included with model requests so the agent never has to guess its toolset. */
internal fun flipperCapabilities(): String = buildString {
    append("Known Dorsal capabilities across the app (only the tool functions supplied with this request can be called; ")
    append("do not invent tools): ")
    append("Read-only checks: ")
    append(Task.checks.joinToString { it.title })
    append(". Approved utilities, after phone review: ")
    append(Task.actions.joinToString { it.title })
    append(". Approved app controls on installed apps: open ")
    append(CatalogApp.entries.joinToString { it.title })
    append("; for RPC Infrared controls include volume up, volume down and exit. ")
    append("Forge can build, review, save and checksum-verify QR codes, NFC notes, IR TV remotes and BadUSB scripts ")
    append("(stored only, never run), and can load or emulate a verified saved NFC note or IR remote when the matching ")
    append("RPC app is installed, then stop it and confirm idle. ")
    append("The separately installed bridge helper provides a typed review with hardware Hold OK where present, ")
    append("read-only NFC protocol-family detection, and read-save for NTAG/Ultralight, MIFARE DESFire, FeliCa, ")
    append("SLIX, ST25TB and ISO15693 cards to a fresh file after user confirmation on the Flipper when present. ")
    append("MIFARE Classic is saved only when every sector is fully readable with the factory-default Key A; ")
    append("non-default Classic keys and MIFARE Plus are not supported. ")
    append("Protected or encrypted contents may be omitted; FeliCa may be partial. ")
    append("The helper can also emulate a temporary synthetic MIFARE Classic card and capture up to five reader ")
    append("authentication nonce pairs into a fresh text log after user confirmation on the Flipper. ")
    append("That capture does not recover keys or modify cards/readers, and only MIFARE Classic handshakes are supported. ")
    append("The helper can also identify the protocol of a supported 125 kHz RFID fob read-only without writing a file, ")
    append("or read it with the firmware protocol worker and save it to a fresh .rfid file after user confirmation ")
    append("on the Flipper. Saving is read-only toward the fob and does not write tags or clone them. ")
    append("It can also record up to five seconds of raw 125 kHz ASK or PSK signal to a fresh .ask or .psk analysis file ")
    append("after user confirmation on the Flipper, one mode per capture; this is read-only and does not clone or write tags. ")
    append("Not available: non-default MIFARE Classic keys, MIFARE Plus read-save; other protocol handshakes; ")
    append("other NFC/RFID card contents; LF tag writing/emulation via this helper; ")
    append("Sub-GHz scanning; garage-door safety tests; raw serial or shell; arbitrary file paths ")
    append("or app actions. ")
    append("Never claim a hardware observation or action unless a tool result in this conversation supports it.")
}
