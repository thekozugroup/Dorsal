# Headless first, guided UI when needed

Ordinary assistant work does not open a Flipper screen. Checks, approved utility
actions, Forge transfers and plain model replies stay headless on the Flipper;
their feedback remains in the phone chat. **Use Flipper controls** is still
available when you explicitly want the manual menu.

While a guided task is active and the agent is preparing the next step, the
Flipper shows a blank screen with **Dorsal** centered. Task-specific components
replace it only for the step that needs the user. In the app chat, the same
screen appears as a prompt card with a **Continue on Flipper** status and a
short instruction. The card disappears as soon as the Flipper choice is
received and the agent continues.

## Guided task screens

When you ask to be guided or to orchestrate a multi-step task (for example
“walk me through scanning a fob, then saving the reader scan and handshake”
or “help me scan these key fobs, save the scan, then save the handshake”),
Dorsal asks the model for one bounded step at a time. Ordinary questions that
do not ask for a guided multi-step task stay on the headless chat path:

| Component | Flipper rendering | Buttons |
| --- | --- | --- |
| `message` | Title plus one to four short lines | OK continues; Back stops |
| `menu` | Title plus one to four choices, one highlighted | Up/Down change the choice; OK sends it; Back stops |
| `checklist` | Title plus one to four steps marked done, active, or pending | OK continues; Back stops |

The model calls `show_task_ui` for a step or `finish_task` for the final chat
reply. Titles, lines and choices are ASCII, at most 20 characters each; checklist
labels are at most 18 characters. The phone renders only those three fixed
components; text is never interpreted as
HTML, a shell command or an executable callback. A generated screen never
performs a device action or approves one. Existing review screens for file
writes and actions keep their separate typed approvals.

The guided UI prompt asks for short, friendly, everyday wording instead of
protocol, frequency or implementation names.

The agent owns identification and next-step decisions. It should use device
results when its tools can observe them, ask only for simple physical
observations when needed, and never ask the user to classify a radio protocol
or frequency. If a photo would help, it can finish the guided step and ask the
user to attach a photo using the **Add photo** button in chat; after the reply
it continues from the saved conversation. A single photo can be attached to
the next message. Dorsal downsamples and re-encodes it locally, sends it only
with that message, and does not save it in chat history.

When the separately installed Dorsal bridge helper is present, the guided loop
can call **`scan_nfc`** to ask the Flipper to detect an NFC card's protocol
family. It returns only the family (for example MIFARE Ultralight/NTAG or
MIFARE Classic), never card contents, a UID or a saved file. If the helper is
missing or no card answers before the timeout, the model is told explicitly and
must not claim detection; it can offer another try or ask for a photo.

For supported cards, **`save_nfc`** can request a read-save. Dorsal always
renders a trusted **Save this card? — Save card / Cancel** menu on the Flipper
before any write. Only an explicit Save card choice lets the helper read and
save to a fresh `/ext/nfc/Dorsal-XXXXXXXX.nfc` file; it never overwrites an
existing file and returns only the saved path. The model cannot choose the
path. Supported families are NTAG/Ultralight, MIFARE DESFire, FeliCa, SLIX,
ST25TB, ISO15693, and MIFARE Classic when every sector is fully readable with the
factory-default Key A. Classic saves only a complete read; a non-default-key or
partially readable Classic card is rejected with no file written. The saved file
contains only what the matching firmware poller could read: DESFire
protected/encrypted or unread file values and FeliCa blocks that need
authentication may be omitted, and FeliCa partial reads are accepted.

For a MIFARE Classic reader handshake, **`capture_handshake`** first renders a
trusted **Save handshake? — Save / Cancel** menu on the Flipper. Only an
explicit Save choice starts the helper. The helper then emulates a temporary
synthetic MIFARE Classic card, shows **Touch reader** and **Back stop**, and
collects up to five authentication nonce pairs from a nearby reader. If at
least one pair completes (the reader may need to be presented once or twice),
it saves a fresh `/ext/nfc/Dorsal-XXXXXXXX.txt` MFKey32-style log and returns
the path and pair count. Back/Cancel writes nothing. The log is for offline
analysis only: Dorsal does not derive or recover keys, modify a card or reader,
or capture other protocols.

For a 125 kHz RFID fob, **`scan_lf_fob`** asks the helper to run the read-only
Auto ASK/PSK LF worker and return only the decoded protocol name. It writes no
file and does not capture tag data; the helper shows **Hold fob** and
**Back stop**, and missing helper, timeout, cancellation and decode failure
are fed back explicitly.

For saving a 125 kHz RFID fob, **`save_lf_fob`** first renders a trusted
**Save this fob? — Save fob / Cancel** menu on the Flipper. Only an explicit
Save fob choice starts the helper. The helper shows **Hold fob** and
**Back stop**, reads the fob with the firmware's Auto ASK/PSK LF worker, and
saves a fresh `/ext/lfrfid/Dorsal-XXXXXXXX.rfid` file containing the decoded
stock RFID protocol data (`Key type` and `Data`). It is read-only toward the
fob and never writes or emulates a tag. Back/Cancel or Stop writes nothing.

For an unknown or raw 125 kHz fob, **`save_lf_raw`** accepts an optional mode:
`ask` (default) or `psk`. It first renders a trusted **Save ASK capture?** or
**Save PSK capture? — Save capture / Cancel** menu on the Flipper. Only an
explicit Save capture choice starts the helper. The helper shows **Reading tag**
and **hold still**, records up to five seconds of the requested raw signal into
a fresh `/ext/lfrfid/Dorsal-XXXXXXXX.ask` or `.psk` analysis file, and never
overwrites an existing file. One mode is captured per call. Overruns, file
errors and empty captures fail explicitly, and Back/Cancel removes any partial
file. It does not write or emulate tags, and is not a decoded tag or clone.

Current limits: non-default MIFARE Classic keys, MIFARE Plus read-save,
handshake capture for other protocols, key recovery, other raw LF modes beyond
ASK and PSK, LF tag writing or emulation, Sub-GHz scanning and garage validation
are not exposed. The model must not claim those operations.

## Tool and capability visibility

Every model request includes a current capability manifest alongside its tool
schemas. The manifest lists Dorsal’s read-only checks, approved utilities, app
controls, Forge operations and bridge helper, and explicitly names unavailable
capabilities such as non-default MIFARE Classic keys, other protocol handshakes,
raw shell and garage-door validation. The model therefore sees both the callable tools for
that request and the wider Flipper capabilities it can describe or guide the
user toward, and it is told not to claim results without a tool result.

Each choice is sent back as text in the model history so the next screen can
use it. Back on the Flipper (or **Stop controls** on the phone) ends the guided
session and clears the virtual display. A dropped link clears the live screen
and never reopens it automatically. API-key text is withheld from generated
content and final replies.

The model chooses the content and whether a step should be a message or a
menu. The local renderer owns layout, font, footer hints, bounds checking and
the phone-side guidance.

Guided planning uses a 4,096-token budget and a 60-second deadline for free
routed reasoning models. Ordinary planners keep their shorter limits.

Provider failures stop a guided task cleanly. A rate limit (including HTTP
429), timeout, invalid or unbounded tool reply, or other planning failure closes
the virtual display and display service, returns the Flipper to headless mode,
and shows only the provider-safe actionable hint in chat (for example,
**Too many requests. Try again later.**). No file write, handshake, capture or
other device action is inferred from a failed planning step. Feedback already
collected from a completed earlier step remains in the local task history, but
the failed step is not reported as a completed result or sent as a successful
final answer.

## Flipper One vs Flipper Zero

Flipper’s [FlipCTL](https://blog.flipper.net/flipctl-our-gui-framework-for-embedded-linux-systems/)
is a GUI framework for embedded Linux (Flipper One and external Linux hosts).
Its frontend is HTML/JavaScript rendered by WebKit, with a service wrapping
system capabilities. It does not run as a Flipper Zero `.fap`.

Dorsal uses the same split on a Flipper Zero: the trusted backend owns device
operations and approvals, while the agent requests bounded UI components
rendered locally to the 128×64 virtual display. A future Flipper One frontend
could map the same task/UI requests to FlipCTL instead of this small-screen
renderer.

## Current limits

Guided steps use only the bounded `message`, `menu` and `checklist` components;
arbitrary widgets, free-form input fields and HTML are not generated. Hardware
actions are limited to the separately installed helper operations described
above and the normal approved Dorsal tools. When the helper is missing, a card
or fob does not answer, or a protocol/read/write is unsupported, Dorsal reports
that explicitly and does not claim the action happened.
