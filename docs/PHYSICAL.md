# Physical Flipper validation

## Device and helper

- Physical Flipper: `kinetic`, USB `/dev/cu.usbmodemflip_kinetic1`.
- Firmware: Momentum `mntm-dev` `d3f89dfe`, API **87.1**.
- Installed helper: `/ext/apps/Tools/dorsal_bridge.fap`.
- Installed artifact: 22,476 bytes, MD5 `92251c8e7b6be7db0d2d0d928abed31e`
  (includes raw-LF header/pair validation). The earlier physical-validation
  build was 22,252 bytes, MD5 `cd1dcf4650a668f602aced5ada928ecb`.
- The helper source is the same as `KineticOS/applications_user/dorsal_bridge`.
  Because the main KineticOS checkout currently builds API 88.5, the physical
  build was made in a temporary worktree at KineticOS commit `6d93a90a`
  (API 87.1) and uploaded over the USB CLI.
- The newer API 87.1 build with raw-LF header/pair validation was uploaded to
  kinetic when physical testing resumed. Device `storage stat` and
  `storage md5` matched the staged artifact exactly.

Build command in the API 87.1 worktree:

```text
FBT_NO_SYNC=1 ./fbt fap_dorsal_bridge
```

Physical helper path:

```text
/tmp/KineticOS-api871/build/f7-firmware-D/.extapps/dorsal_bridge.fap
```

## Verified on physical kinetic

- USB RPC launch and HELLO succeeded with capabilities `00010200`.
- No-target read-only checks returned clean timeouts with no false detection and
  no file writes:
  - NFC scan: `status=4 result=3 count=0`
  - MIFARE Classic handshake capture: `status=4 result=3 pairs=0 path_len=0`
  - LF scan: `status=4 result=3 name_len=0`
- With an unknown nearby card present, NFC scan detected the MIFARE Classic
  family:

```text
PHYSICAL_NFC_SCAN status=0 result=0 count=1 protocols=[7]
raw=44420102123456780000000200050008851af5bf000003e80000000002000107
```

- The same family-only detection was produced through the Android BLE guided
  scan on the OnePlus 15; the model reported only the family, and no card
  details were read or saved.
- The helper exited after each controlled test and `loader info` reported no
  application running.

Evidence: `/tmp/dorsal-physical-hardware-r33.log` and
`/tmp/dorsal-op15-physical-helper-nfc-timeout4.png`.

## Safety boundaries

- Read-only family scans and no-target timeout checks perform no file writes.
- Any card/fob save, raw capture, or handshake capture that writes a file
  requires an explicit physical confirmation on the Flipper.
- The initial read-only checks did not read or save card contents. Later, after
  the user explicitly authorized save tests and presented specific cards and a
  fob, physical NFC save and LF scan/save/raw were performed and verified as
  recorded below. The first HID iCLASS MIFARE GM4Y card still produced no file;
  a second authorized MIFARE Classic card saved successfully.
- The user later delegated the menu button presses for authorized tag tests.
  Physical OK was used on the first save attempt; later guided confirmations
  were selected with Flipper CLI `input send ok short`. This is software key
  injection into the trusted menu, not hardware-held-OK approval for the
  helper's separate review primitive.
- Reader-handshake capture has no successful physical validation yet. Only the
  no-target timeout was checked on kinetic; synthetic-reader nonce capture was
  tested in the emulator.
- Garage/IR physical transmission and appliance safety remain unverified and
  unauthorized.

## Recorded user authorization and next physical checks

The user authorized installing the helper and running read-only hardware
checks, and subsequently confirmed that:

- the nearby MIFARE Classic card is theirs and may be used for one NFC save
  test with physical Save confirmation on kinetic;
- an authorized 125 kHz fob can be presented for LF tests.

The user also selected "No more physical tests for now", so no additional
physical tests were run in that round. When ready, the next checks are:

1. Guided NFC save with the authorized card, pressing physical **Save card**
   on kinetic only when ready; verify the fresh `/ext/nfc/Dorsal-*.nfc` file.
2. LF scan and confirmed save/raw with the authorized fob; verify fresh
   `/ext/lfrfid/Dorsal-*` files.
3. Reader handshake capture only with an authorized MIFARE Classic reader and
   explicit physical Save confirmation.

The user later resumed physical testing with the authorized HID iCLASS MIFARE
GM4Y card, then explicitly delegated all button presses for authorized
card/tag tests:

> "run the button presses for me too no need for my input. I just give you the
> card, and tags. Otherwise you orchestrate fully."

For these authorized tests the agent may drive Flipper menu choices. On
physical kinetic, the USB CLI command `input send <key> short` reaches the
active Android-guided Flipper screen and successfully selected **Save card**
(`input send ok short`); `press`/`release` did not select it, and
`input send back short` did not cancel the guided prompt, so phone **Stop
controls** was used when cancellation was needed. This is software key
injection into the trusted menu, not actuation of a hardware switch. The
helper's separate hardware-held-OK approval primitive still requires a real
GPIO/hardware press.

### Current resume state

Physical testing resumed with the user-presented authorized HID iCLASS MIFARE
GM4Y card. The updated helper was uploaded and verified. A read-only scan of
the card returned MIFARE Classic family `[7]`.

The guided save confirmation was shown on kinetic, the user pressed physical
OK to choose **Save card**, and the helper ran and exited. Android reported
explicitly that the card was **not saved** and no file was created. The
`/ext/nfc` listing contained no new `Dorsal-*.nfc` file and the loader returned
to idle. This confirms the physical confirmation and failure path on hardware;
the HID card likely uses non-default or protected MIFARE Classic keys, which
the factory-default-key complete-read path intentionally does not bypass.
Evidence: `/tmp/dorsal-op15-card-save-failed.png` and
`/tmp/dorsal-flipper-after-ok.png`.

A retry using CLI-injected **OK** (`input send ok short`) produced the same
explicit failure with no file. The read-only LF scan run afterward with no
authorized 125 kHz fob present returned `status=4 result=3 name_len=0`; loader
returned idle. Place/present an authorized 125 kHz fob to continue LF tests.

### Physical NFC save success (second card)

The user later presented another authorized card and, with Tailscale connected
so the phone's model provider was reachable, asked for a quick test. The phone
was reconnected to kinetic over BLE and the production guided `save_nfc` flow
showed **Save this card? / Save card / Cancel** on kinetic.

Read-only USB RPC scan of this card reported MIFARE Classic family `[7]`; the
125 kHz scan still found no fob (`status=4 result=3`). The agent selected
**Save card** with the user-delegated CLI key injection `input send ok short`.
Android reported:

> The card is saved as /ext/nfc/Dorsal-EE07BBFE.nfc. No existing file was
> overwritten; protected or encrypted fields may be omitted.

Kinetic CLI verification:

- `storage stat /ext/nfc/Dorsal-EE07BBFE.nfc`: file, 4,188 bytes.
- `storage md5 /ext/nfc/Dorsal-EE07BBFE.nfc`: `3fec85261a16784226d9348ed736dc5e`.
- `storage list /ext/nfc`: contains `Dorsal-EE07BBFE.nfc 4188b`.
- `loader info`: `No application is running` (helper exited cleanly).

This is the first successful physical guided NFC save: a complete MIFARE
Classic read using the factory-default key path, producing a fresh file through
the trusted confirmation and the Android helper bridge. Evidence:
`/tmp/dorsal-new-card-saved.png`.

The saved file was then pulled from kinetic with the USB RPC `storage_read`
request (`PB_Storage.ReadResponse.file.data` across 9 chunks). The 4,188-byte
payload matched the device MD5 `3fec85261a16784226d9348ed736dc5e` exactly and
parsed as a Flipper NFC device file:

- `Filetype: Flipper NFC device`, `Version: 4`
- `Device type: Mifare Classic`, `Mifare Classic type: 1K`, `Data format version: 2`
- `ATQA: 00 04`, `SAK: 08` (the card UID is intentionally not reproduced here)
- Blocks 0 through 63 present; sector trailers use the factory-default
  `FF FF FF FF FF FF FF 07 80 69 FF FF FF FF FF FF`.

The pull was verified only in memory/temp and the raw credential copy was not
committed. A read-only scan immediately after the save still showed no 125 kHz
fob (`status=4 result=3`) and the NFC card still answered as family `[7]`.

Note: the Mac's `/tmp` was cleared before this session, removing the earlier
ad-hoc host scripts. The host RPC client was rebuilt under `/tmp/dorsal_tools/`
from the documented Companion Protocol framing and the `PB_App` protobuf
messages; it performed the read-only scans only. The save itself went through
the production Android guided flow and installed helper.

### Physical LF fob validation (H10301)

With an authorized 125 kHz fob presented and the phone's Tailscale connection
active, the user said "fob ready go". Read-only USB RPC scan returned
`status=0 result=0 name=H10301` (NFC scan with the card removed returned no
target).

The production Android guided flow then ran on physical kinetic:

1. **Guided `scan_lf_fob`** displayed a Flipper step **Fob scan result /
   Detected: H10301 / No tag details read / No file was saved**. The delegated
   CLI **OK** acknowledged the step. The next model turn returned an invalid
   response; the app handled it cleanly and reported no checks ran, with the
   scan result already shown.
2. **Guided `save_lf_fob`** showed **Save this fob? / Save fob / Cancel** on
   kinetic. Delegated CLI `input send ok short` selected **Save fob**. Android
   reported:

   > The fob was saved as /ext/lfrfid/Dorsal-0025B2C4.rfid (type H10301). No
   > existing file was overwritten, and the fob was not modified. Only the
   > decoded tag data is stored.

   Kinetic CLI verification:

   - `storage stat`: file, **70 bytes**.
   - `storage md5`: `296397ca45779dce535635eb0e844091`.
   - `storage list /ext/lfrfid`: contains `Dorsal-0025B2C4.rfid 70b`.
   - USB RPC `storage_read` pull: 70 bytes, MD5 matched exactly, content:

     ```text
     Filetype: Flipper RFID key
     Version: 1
     Key type: H10301
     Data: <redacted>
     ```

3. **Guided `save_lf_raw`** (default `ask` mode) showed **Save ASK capture? /
   Save capture / Cancel**. Delegated CLI OK selected **Save capture**. Android
   reported:

   > The raw 125 kHz ASK capture is saved at /ext/lfrfid/Dorsal-58EEF019.ask.
   > The fob was not modified. This is only for offline analysis, not cloning,
   > PSK capture, or a working credential save.

   Kinetic CLI verification:

   - `storage stat`: file, **100,568 bytes**.
   - `storage md5`: `384565745ec7105b07b9e884e40570d2`.
   - `storage list /ext/lfrfid`: `Dorsal-58EEF019.ask 100568b`.
   - `loader info`: `No application is running` after both writes.
   - USB RPC `storage_read` pull (197 chunks): 100,568 bytes, MD5 matched
     exactly. Header parsed as `RIFL` magic `0x4C464952`, version 1, frequency
     **125,000 Hz**, duty cycle **0.5**, max buffer size **2048**. The remainder
     is 49 non-empty 2,048-byte raw sample buffers (100,352 bytes of capture
     data), so the captured signal is non-empty and structurally valid.

This hardware-validates the full LF path through the trusted confirmations and
installed helper: protocol scan, decoded `.rfid` save, and raw ASK capture.
The raw pull was checked in memory only and no raw capture was committed.
The decoded fob payload is intentionally not reproduced in this document.
Evidence screenshots: `/tmp/dorsal-fob-scan-ui.png`, `/tmp/dorsal-fob-saved.png`,
`/tmp/dorsal-fob-raw-saved.png`.
