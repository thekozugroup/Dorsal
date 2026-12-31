# Dorsal bridge ABI (version 1)

This is a local, typed protocol between Android and the separately installed
`dorsal_bridge.fap`. It is not a provider API and does not enroll a credential by
itself. All multi-byte integers are big-endian.

## Frame

Every application payload has a 24-byte header followed by at most 512 payload
bytes:

| Offset | Size | Meaning |
| --- | ---: | --- |
| 0 | 2 | ASCII `DB` |
| 2 | 1 | Version, exactly `1` |
| 3 | 1 | Kind: `1` request or `2` response |
| 4 | 4 | Random nonzero phone session token |
| 8 | 4 | Nonzero correlation ID |
| 12 | 2 | Operation ID |
| 14 | 2 | Payload length, exactly the remaining byte count |
| 16 | 4 | Helper boot nonce; zero only for HELLO request |
| 20 | 4 | Time-to-live in milliseconds, `1..30000` |

The total frame is at most 536 bytes. Unknown versions, kinds, operations,
lengths, tokens, nonces, correlation IDs, and expired frames are rejected. TTL is
a duration measured from the receiver's monotonic receipt time; it is not an
absolute clock value. Approval has a separate expiry in its typed parameters.
No frame is logically accepted from an untrusted file or another running app.

## Session and response rules

Android generates a cryptographically random nonzero session token. The first
request is operation `1` (`HELLO`) with an empty payload and boot nonce zero.
The helper generates a nonzero boot nonce for this run and replies with the same
token, correlation ID, and nonce. Its payload is `status`, `version`, `max_payload`,
and `capabilities` (one byte, one byte, two bytes, four bytes). Status zero means
success; other values are bounded errors. Android ignores all other id-zero
data-exchange messages until that response matches. The token correlates messages;
it does not authenticate the helper or prove enrollment.

Every subsequent request requires the established token and boot nonce and a new
correlation ID. The helper accepts one operation at a time, validates the complete
frame, copies the bytes, and confirms the RPC request immediately in its callback.
The RPC empty acknowledgement means only that the bytes were accepted. It is not
proof of success, enrollment, or hardware completion. A matching typed response is
also required, in either order. Duplicate correlation IDs and uncertain side effects
are never automatically retried; use operation `3` (`STATUS`) to query the target.

Operation `2` is `CANCEL`. Its payload is the four-byte target correlation ID. It
may arrive while another operation is busy. CANCEL has no separate typed response:
its RPC acknowledgement confirms only the cancel request, and the target operation
produces one final typed result. It never deletes saved credentials.

Operation `3` is `STATUS`. Its payload is the four-byte target correlation ID. Its
response starts with `status`, `target_correlation_id`, and `result`, followed by
the target operation ID and state. This query has no side effect.

Operation `4` is `REVIEW_DEMO`. Its request payload is exactly 16 bytes:
`action_id` (four bytes), `color` (one byte), `count` (two bytes), one reserved zero
byte, `parameters_digest` (four bytes), and `approval_ttl_ms` (four bytes). The
digest covers the canonical action ID, color, and count bytes. The response starts
with `status`, `target_correlation_id`, and `result`, followed by `color`, `count`,
and `parameters_digest`. Result values are `0` pending, `1` approved, `2` cancelled,
`3` expired, and `4` rejected. No demo action executes before physical approval.

Operation `5` is `NFC_SCAN`. Its request payload is empty. The helper starts the firmware
`nfc_scanner` and returns the common response prefix followed by `count` (one
byte, `0..NfcProtocolNum`) and `count` protocol identifiers (one byte each,
values from KineticOS's `NfcProtocol` enum). It reports which supported NFC
protocol family answered; it does not return card contents, a UID, or write a
file. Detection is bounded by the request TTL, capped at 15 seconds. The
response is `status 0, result 0` on detection, `status 4, result 3` on timeout,
and `status 6, result 2` on `CANCEL` or a hardware Back press while the helper's
NFC screen is active. A scan is rejected while a review or another scan is
active.

Android's `Wire.nfcScan` and `RpcSession.scanNfc()` implement this operation
with a typed `NfcScanResult` (status, result, protocol IDs). The guided model
can invoke it through the `scan_nfc` tool; Dorsal surfaces friendly family
labels in the model history and never treats a family result as saved card
data.

Operation `6` is `NFC_SAVE`. The request payload is empty. The helper detects the card,
selects a supported family and reads it with the matching firmware poller:
NTAG/Ultralight (all pages), MIFARE Classic (the helper iterates all sectors
using only the factory-default `FF FF FF FF FF FF` Key A and accepts the read
only if every sector's blocks were read), MIFARE DESFire, FeliCa
(authentication skipped, so only freely readable blocks are returned and
partial reads are accepted), SLIX (no privacy password attempted), ST25TB
(the poller's full read of the card's blocks and system OTP block) or
ISO15693-3. It saves a fresh `NfcDevice`
file under `/ext/nfc/` with a random `Dorsal-XXXXXXXX.nfc` name. It checks that
the path does not exist before saving and never overwrites an existing file.
The response is the common prefix followed by a path-length byte and the saved
UTF-8 path (empty on failure). Successful detection and save use `status 0,
result 0`; timeout uses `status 4, result 3`; unsupported or failed read/save
uses `status 9, result 4`. The response never contains card pages or UID; the
saved file stays on the Flipper. MIFARE Plus and MIFARE Classic cards using
non-default keys or with unreadable sectors are not saved (status 9, result 4).
Protected, encrypted or otherwise unread DESFire values and FeliCa blocks may
be omitted from the saved file.
Cancellation with `CANCEL` or hardware Back while the operation is still active
returns `status 6, result 2` with an empty path and writes no file; once a save
result has been returned it stands.

Android's `Wire.nfcSave` and `RpcSession.saveNfc()` / `saveNfcWithHelper()`
implement this operation. The guided `save_nfc` tool always shows a trusted
Save card / Cancel menu on the Flipper first; only an explicit Save card choice
starts the helper read/save. The model cannot choose the path or overwrite a
file.

Operation `7` is `NFC_HANDSHAKE`. Its request payload is empty. The helper
allocates an NFC listener as a temporary synthetic MIFARE Classic 4K card with
a random NXP UID and a 15-second maximum TTL. It never loads a saved card or
uses a real UID. While active, MIFARE Classic authentication attempts made by a
nearby reader are collected as `MfClassicListenerEventTypeAuthContextPartCollected`
events. For the same sector and key type, two parts form one complete
MFKey32-style nonce pair (CUID, sector, key type, two NT/NR/AR triples). The
helper keeps at most five entries/pairs and stops when five pairs are complete
or the TTL expires. If at least one pair is complete, it saves a fresh
`/ext/nfc/Dorsal-XXXXXXXX.txt` file with `FSOM_CREATE_NEW` (no overwrite) using
lines of the form `Sec <n> key <A|B> cuid <hex> nt0 <hex> nr0 <hex> ar0 <hex>
nt1 <hex> nr1 <hex> ar1 <hex>`. No keys are derived, recovered, or written, and
no card or reader data is modified. The response is the common prefix followed
by a pairs-count byte (0..5), a path-length byte (0..63), and the UTF-8 path
(empty on failure). Success uses `status 0, result 0` with 1..5 pairs; no
complete pair before expiry uses `status 4, result 3`; cancellation with
`CANCEL` or hardware Back uses `status 6, result 2` with no write; allocation or
write failure uses `status 9, result 4`.

Android's `Wire.nfcHandshake` and `RpcSession.captureHandshake()` /
`captureHandshakeWithHelper()` implement operation 7 with typed
`NfcHandshakeResult(status, result, pairs, path)`. Successful paths must start
`/ext/nfc/Dorsal-` and end `.txt`. The guided `capture_handshake` tool shows a
trusted Save handshake / Cancel menu before starting the helper. The model
cannot choose the path or overwrite a file.

Operation `8` is `LF_SAVE`. Its request payload is empty. The helper allocates
the firmware LF protocol dictionary and worker, starts the worker thread and
runs an Auto (ASK/PSK) read until the worker reports `LFRFIDWorkerReadDone` or
the TTL expires (maximum 15 seconds). When a supported protocol is decoded, it
writes a fresh `/ext/lfrfid/Dorsal-XXXXXXXX.rfid` file using `FSOM_CREATE_NEW`
through `flipper_format_file_open_new` (no overwrite), with the stock
`Flipper RFID key` version 1 header, `Key type`, and hex `Data` generated by
the firmware protocol dictionary. The operation is read-only toward the fob;
it never writes or emulates a tag. The response is the common prefix followed
by a protocol-name length byte (0..31), a path-length byte (0..63), the ASCII
protocol name, and the UTF-8 path (empty on failure). Success uses
`status 0, result 0` with the detected protocol name and saved path; timeout
uses `status 4, result 3`; cancellation with `CANCEL` or hardware Back uses
`status 6, result 2` with no write; allocation, unsupported decode or write
failure uses `status 9, result 4`.

Android's `Wire.lfSave` and `RpcSession.saveLfFob()` /
`saveLfFobWithHelper()` implement operation 8 with typed
`LfSaveResult(status, result, protocol, path)`. Successful paths must start
`/ext/lfrfid/Dorsal-` and end `.rfid`. The guided `save_lf_fob` tool shows a
trusted Save this fob? / Save fob / Cancel menu before starting the helper.
The model cannot choose the path or overwrite a file.

Operation `9` is `LF_SCAN`. Its request payload is empty. It uses the same
firmware LF protocol dictionary and Auto ASK/PSK worker and TTL bound as
operation 8, but is strictly read-only: on `LFRFIDWorkerReadDone` it returns
the protocol name and does not create, modify or emulate any tag or write any
file. The response is the common prefix followed by a protocol-name length
byte (0..31) and the ASCII protocol name (empty on failure). Success uses
`status 0, result 0` with the protocol name; timeout uses `status 4, result 3`;
`CANCEL` or hardware Back uses `status 6, result 2`; allocation or decode
failure uses `status 9, result 4`.

Android's `Wire.lfScan` and `RpcSession.scanLfFob()` /
`detectLfFobWithHelper()` implement operation 9 with typed
`LfScanResult(status, result, protocol)`. The guided `scan_lf_fob` tool is
read-only and returns only the protocol name; saving requires the separate
confirmed `save_lf_fob` step.

Operation `10` is `LF_RAW`. Its request payload is exactly one byte: `0` for
raw ASK or `1` for raw PSK; any other size or value is rejected. The helper
allocates the firmware LF worker and starts a raw ASK-only or PSK-only capture
into a fresh `/ext/lfrfid/Dorsal-XXXXXXXX.ask` or `.psk` path respectively,
chosen after checking that it does not exist. Capture lasts at most five
seconds, or the request TTL if shorter. The
worker writes a stock raw LF file (`RIFL` magic header plus captured pairs) and
the helper reports failure on file errors or buffer overruns. After stopping,
the helper re-opens the file, reads the raw header, and requires at least one
complete captured pair; a missing/empty/invalid capture is removed and
reported as `status 9, result 4`. It is read-only
toward the fob, captures only the requested mode, writes no tags and is for
offline analysis only. The response is the common prefix followed by a
path-length byte (0..63) and the UTF-8 path (empty on failure). Success uses
`status 0, result 0` with a non-empty `.ask` or `.psk` path; `CANCEL` or
hardware Back uses `status 6, result 2`
and removes any partial capture; file, timer, overrun or validation failures
use `status 9, result 4` and remove any partial file.

Android's `Wire.lfRaw` and `RpcSession.saveLfRaw()` /
`saveLfRawWithHelper()` implement operation 10 with typed
`LfRawResult(status, result, path)`. Successful paths must start
`/ext/lfrfid/Dorsal-` and end `.ask` for ASK or `.psk` for PSK. The guided
`save_lf_raw` tool takes an optional `mode` of `ask` (default) or `psk`, and
shows a trusted Save ASK/PSK capture? / Save capture / Cancel menu before
starting the helper. One mode is captured per call. The model cannot choose
the path or overwrite a file.

While an NFC operation is active the helper screen shows `Dorsal`, `Hold card`
and `near back`, with `Back stop`; once a save read is in progress it switches
to `Dorsal`, `Saving`, `card...`, with the same `Back stop` hint. The helper
checks the Back flag in its main loop, stops the scanner/poller, reports the
cancelled status to Android, and returns to its idle view. For a handshake
capture the helper screen shows `Dorsal`, `Touch reader`, with `Back stop`.
For a 125 kHz fob save it shows `Dorsal`, `Hold fob`, `near back`, with
`Back stop`. For raw ASK capture it shows `Dorsal`, `Reading tag`, `hold still`,
with `Back stop`.

For operations 2 through 10, the common response prefix is `status` (one byte),
`target_correlation_id` (four bytes), and `result` (one byte), followed only by the
operation-specific fields above. Error codes are `0` success, `1` invalid frame,
`2` unknown operation, `3` stale token or nonce, `4` expired, `5` busy, `6`
cancelled, `7` approval required, `8` disconnected, and `9` unsupported. Events are
not used until separately specified.

## Approval and UI boundaries

An approval is single-use and bound to the boot nonce, request ID, digest of the
exact typed parameters, expiry, and target action. The trusted local renderer builds
review text from those parameters, never from agent prose. The model may choose only
fixed components and action IDs; it cannot supply approval labels, risk text, or
executable callbacks. RPC and CLI OK events are software input and never approve
this held-OK review primitive. That approval requires a fresh hardware press,
including a held OK sampled from the real pin; the emulator's `press ok` must
first be verified to drive that pin. Guided file-write confirmations are trusted
Flipper menu screens; under explicit user delegation for authorized testing,
the agent can drive those menu choices via Flipper CLI `input send <key> short`,
which is software key injection into the menu and not a hardware-held-OK
approval.

Credentials and secret keys never appear in provider context, logs, or status
messages. Use opaque local handles and block credential paths and raw button or
app-start operations from agent tools. On session close, stop hardware activity,
wipe pending state, and clear the callback; a relaunch receives a new boot nonce.
The helper must wait for `APP_STARTED` (field 58) before HELLO, with a timeout, and
must handle `APP_NOT_RUNNING` without claiming readiness.
