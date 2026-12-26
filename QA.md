# Dorsal 0.7.6 quality review

## Results

423/423 Dorsal test cases passed across 46 source suites. The separate Vesper Device UI test and all 21 verification-tool tests passed. Android lint found no errors. It flags Dorsal’s private certificate manager for manual review. That code rejects every inspection handshake and accepts only the exact leaf the user verified, within its validity period and for one endpoint. The [private server guide](docs/PRIVATE_SERVERS.md) explains when that applies.

| Scripted area | Passed | Rate |
| --- | ---: | ---: |
| Design | 24/24 | 100% |
| UX | 97/97 | 100% |
| Capability | 189/189 | 100% |
| Bluetooth | 63/63 | 100% |
| USB | 40/40 | 100% |
| Performance engineering | 10/10 | 100% |

[How the test inventory works](tools/README.md#scripted-test-pass-rates) · [User journeys](docs/JOURNEYS.md) · [Cable setup](docs/USB.md) · [Private servers](docs/PRIVATE_SERVERS.md)

A 100% row means all its required automated cases passed. The report counts each Android version separately. Missing results, a missing USB group, filtered cases, failures and skipped tests prevent a complete result. Physical compatibility and speed need separate measurements.

## Changes tested

* **Custom models.** The same HTTPS service can be entered as an API base, a model list, Chat Completions or Responses. Tests use a local server and simulated VPN DNS, including an unresolvable short name, full-name suggestion, trailing DNS dot, missing or changed network, empty list, HTML login page, invalid certificate, keyless operation and a changed server key. Tests verify that TLS review transmits no HTTP data. Approved credentials are scoped to the endpoint and reviewed certificate. A different or expired certificate stops requests.
* **Settings.** Robolectric UI tests for Android 8 and 15 enter a manual ID with no key, refresh against an empty catalog and save from the fixed heading at 320 × 600 dp. A second journey cancels review, confirms a fingerprint, selects a model and forgets the certificate. A third switches to the full VPN name without forwarding the previous key.
* **USB.** The host tests exercise permission denial, cancellation, detach, stale callbacks and rapid reopen. The simulated serial port tests cover fragmented startup, the RPC handshake, short writes and stalled transfers. A simulated device handles all 14 tasks, installed app lookup, hardware buttons, all three Forge file formats, checksum verification and disconnection during a write. No test requires a bundled Flipper app.
* **Changing devices.** A phone-side save survives disconnection. After a successful transfer, unplugging clears the verification receipt. Switching to another device keeps the draft and never automatically repeats the previous send. Tests cover three distinct simulated USB devices on both Android versions and a Bluetooth disconnect after a verified write.
* **Missing readings.** A validated model reply can select only part of a multipart request. Tests check that the phone fills in an unambiguous missing read regardless of which check came first. Separate cases cover USB round-trip questions, exclusions, alternative requests, malformed responses and cancellation. A request to skip a check also applies if the provider is unavailable. Transfer timing questions should never produce a clock or power reading. The phone never calls a second model for this.
* **Forge and navigation.** The UI tests return to a draft after canceling a connection, review files with the physical menu and reopen active controls from an incomplete QR blueprint. The connection choices fit a 320 dp display at 160% text size. The automated tab tour checks 200 rendered frames in addition to the page, contrast and reduced-motion tests.

## Signed Android build

The signed R8 APK is 1,688,778 bytes, package `dev.dorsal`, version code 14. Android Build Tools 35 verified ZIP alignment and the APK signing schemes. The SHA-256 signing certificate fingerprint remains `4d6bf03d15eb28726c85125e0c0114843c93bb517d30d9aba474e534c572da54`. The file digest is `bc5313a9bf4375f2af375bbaac651925c7a7a57a226f16077a0dcdfc6885a8d4`. The archive contains no Flipper application binaries, device scripts or test server credentials. The only new permission since 0.7.5 is `ACCESS_NETWORK_STATE`. Android asks separately for access to a USB device.

Both Android 8 and 15 emulators accepted an in-place update from the signed 0.7.5 APK with the same first installation time. The 0.7.5 updater was checked against the candidate release notes and public APK. The new updater identifies the same version as current.

### From Settings to a file

Two Android 8 emulators checked update behavior. One installed 0.7.5 on a fresh image, then updated directly to the final 0.7.6 file. Both installed archives matched the corresponding release APKs byte for byte. **Use USB** correctly reported that the emulator lacks USB host support and offered Bluetooth. Retry and Back both worked.

The other Android 8 emulator started with a saved Custom profile. An early build cleared the previous key when the host changed. A local HTTPS test server on port 8080 received no HTTP request before independent comparison of the certificate fingerprint. After approval, Dorsal fetched the list and saved a keyless model. The final build replaced that candidate in place. It kept the saved model and certificate. **Refresh models** returned one model over TLS 1.2 and **Browse models** showed the saved selection.

Forge sent a request for an LG remote named Lounge with just Power to that local server. Its response called `make_blueprint`. Dorsal produced a 120-byte file preview. Returning from the unsupported USB screen restored the unsent draft. **Save blueprint** saved it on the phone.

On Android 15 the first cold launch after the update exceeded the shell’s wait time before the connection page appeared. During the first attempt to edit an address, Android recorded a 5,005 ms input dispatch timeout for Dorsal. The main thread sample was in AndroidX preparing a keyboard animation. CPU pressure was high and Android logged several system app stalls as well. That sample cannot establish the cause. After closing the app, a second cold start completed. Entering the address after the keyboard opened worked. Repeat startup and keyboard entry on an accelerated device before drawing conclusions about phone latency.

For the network test, an isolated Android VPN supplied a test DNS server and a synthetic `.ts.net` search domain. The service only answered test DNS queries. Its test name resolved to the emulator’s loopback, forwarded to a local HTTPS gateway. The test VPN and gateway are separate from the APK. No real tailnet or remote model account was used.

Dorsal took a short-name `/v1/models` URL on port 8080 and offered the full name from the VPN after Android rejected the certificate. Selecting it kept the port and API prefix. The test server logged four TLS handshakes that ended before HTTP, two per name. After independently matching all 32 fingerprint bytes, the automatic retry and **Refresh models** each returned one model over TLS 1.3. Neither sent a key. **Browse 1 model** showed the model ID. Selecting it and using **Save** in the heading returned to Chat.

Forge then used that profile to request the same LG remote. The server returned one `make_blueprint` call over TLS 1.3. The 120-byte `Lounge.ir` preview showed just Power. After **Connect by USB** reported no host support, returning restored the open file preview. **Save blueprint** worked and the saved list showed Lounge.

A further cold start retained the endpoint, model and reviewed certificate. **Refresh models** returned the model again. Stopping the VPN caused a name lookup error and no request reached the gateway. Reinstalling the VPN route in the same Dorsal process and retrying recovered the list. The test covered five successful HTTPS requests on Android 15, including one Forge request. The saved blueprint was still in the list after restart. Android’s event log showed no Dorsal crash or further input timeout in the two subsequent runs.

![Signed Android 8 and Android 15 release screens](docs/android-076.png)

### Local model checks

The opt-in local test used [Qwen3 0.6B](https://huggingface.co/Qwen/Qwen3-0.6B) in Q8_0 with llama.cpp on the CPU, temperature 0 and reasoning off. An earlier build passed 27 of the original 31 checks. On both API routes the model missed the firmware question and returned only the battery for a request that also asked for storage. The team revised the tool descriptions and added a USB connection question on each route.

* **33/33 direct model checks.** After restarting the local server, the final build passed model discovery plus 15 questions and a Forge request on each of Chat Completions and Responses. These checks compare the model’s tool selections directly, before any local completion.
* **10/10 agent checks.** Five additional phrasings ran on each API route. These include USB request time and a combined firmware and board question. The test counted exactly one model request per question and used simulated device readings. The phone can supply a missing, clearly requested reading.
* **Private HTTPS.** A separate host test used a simulated VPN resolver, independent certificate comparison and the real local model. Model discovery, the USB connection question and Forge all completed without a provider key.

These results cover one small model and the listed questions. They do not predict tool selection by an arbitrary model or establish compatibility with an individual server.

### Performance measurements

The host JVM timing run repeated four independent operations three times, with 10,000 warm-up iterations and 20,000 samples per operation per run. Values below are medians across the three per-run percentiles. These measure local work only.

| Operation | p50 | p95 |
| --- | ---: | ---: |
| Route two checks | 20.8 µs | 104.9 µs |
| Draft a TV remote | 11.5 µs | 21.1 µs |
| Decode three replies | 1.2 µs | 2.5 µs |
| Draw one handheld menu | 6.6 µs | 9.8 µs |

### Display and frame timing

All 282 text and indicator contrast checks passed, 141 per theme. The lowest text ratios were 5.94 to 1 in light mode and 6.54 to 1 in dark mode. Text checks require 4.5 to 1. The checkmark and tab selection indicator require 3 to 1. These are calculated from the theme colors after compositing.

The animated tab test sampled 200 frames. Across the light sequence and five dark pages, the outer margins kept a solid background. Each tab change moved through intermediate positions and settled. In all 10 signed screen captures, the active tab was centered on the intended control and the sampled outer margins were a single color.

The release APK also ran on two software-emulated Android devices with system motion set to 1×. These figures come from the second full tour of all five pages. CPU emulation and software rendering are slow. Missed frames here warrant a physical check. They do not estimate frame rates on a phone.

| Android | Frames | p50 | p95 | Missed deadlines | Idle frames on Updates |
| --- | ---: | ---: | ---: | ---: | ---: |
| 8 | 32 | 293.87 ms | 847.56 ms | unavailable | 0 in 23.0 s |
| 15 | 36 | 472.14 ms | 1941.35 ms | 36/36 (100.0%) | 0 in 26.7 s |

Use the [frame timing tool](tools/README.md#android-frame-timing) to repeat the same tour on a phone.

## Field checks still open

| Area | Evidence still needed |
| --- | --- |
| Private networking | A phone connected to the actual tailnet, its DNS search domains, the server certificate and the selected model’s tool-calling behavior |
| USB | A phone with OTG and physical Flipper Zero. Test cable negotiation, Android grant, unplug and reconnect. Verify one new file per format on the SD card. |
| Firmware and Bluetooth | Pair on stock and Momentum firmware, use the physical keys, check a timed reading, move out of range and reconnect. Confirm installed apps and actual TV compatibility. |
| Design and performance | TalkBack, OEM keyboards and cutouts, sustained frame pacing, battery and latency on physical phones |

## Previous releases

The following sections record earlier builds. Counts, sizes and field estimates in those sections apply to the named versions only.

## Dorsal 0.7.5 quality review

## Release checks

**344/344 Dorsal project tests passed** in 40 suites, with no skips. The separate Vesper Device UI test and all 20 verification tool tests passed. Both editions passed Android lint with zero errors and four dependency update notices each. See the [journey review](docs/JOURNEYS.md), [Forge guide](docs/FORGE.md), [Momentum notes](docs/MOMENTUM.md) and [app catalog](docs/APPS.md).

The R8 release APK is 1,623,242 bytes. The package is `dev.dorsal`, version code 13, Android 8.0 or later. Android Build Tools 35.0.0 checked the manifest, launcher, non-debuggable flag, ZIP alignment, V2 and V3 signatures. The signing certificate's SHA-256 fingerprint is `4d6bf03d15eb28726c85125e0c0114843c93bb517d30d9aba474e534c572da54`. Dorsal 0.5.0 and 0.7.5 use the same signing identity and package. The only permission added since 0.5.0 is `REQUEST_INSTALL_PACKAGES`, used to open Android’s installer at the user’s request. Signing material stays outside the source.

## What passed

The [reporting tool](tools/README.md) matches individual Gradle XML results to the source tests, including multiple Android versions of the same test. A missing suite, filtered case, duplicate, skip or failure prevents a complete pass. Percentages describe the scripted cases executed in this build. A clean test run cannot certify the physical product.

| Automated area | Passed | Rate |
| --- | ---: | ---: |
| Design | 24/24 | 100% |
| UX | 84/84 | 100% |
| Capability | 163/163 | 100% |
| Bluetooth | 63/63 | 100% |
| Performance engineering | 10/10 | 100% |

## Field readiness

These are engineering judgments out of 100. The earlier column comes from the 0.5.0 review. The team kept points open where physical device testing or a hosted model account is still required. These estimates are separate from the pass rates above.

| Area | 0.5.0 | 0.7.5 | Remaining evidence |
| --- | ---: | ---: | --- |
| Design | 97 | 99 | Vendor cutouts, contrast and keyboard behavior on physical screens |
| User experience | 91 | 94 | TalkBack use, real pairing and locked-phone workflows with a Flipper |
| Capability in the documented scope | 93 | 96 | Live hosted providers and launching installed files on physical hardware |
| Bluetooth reliability | 92 | 95 | Pairing, radio interference and drop recovery on stock and Momentum firmware |
| Performance readiness | 76 | 78 | Phone latency, frame pacing and battery use over a live session |

Design and UX gained points for keeping the two setup actions reachable, retaining selection after search and rotation, large-text handling and keyboard navigation. Capability improved through offline intent corrections, custom model discovery and live tool selection on both local API formats. Bluetooth improved with cancellation, stale callbacks, bond loss and interrupted operation tests. Dorsal exposes 14 tasks, 16 of the 30 upstream app shortcuts and three Forge templates. The original app and its unrestricted command pipeline are outside this build.

Performance assigns 24/25 to local processing, 19/20 to queueing and retention, 20/20 to request efficiency, 15/15 to deadlines and backoff and 0/20 to physical measurements. The request score reflects the exact call counts in the tested workflows. Reusing the same successful reply within one request preserves the result while avoiding redundant round trips. Software emulation cannot establish phone timing or energy use.

## What changed during review

* **Repository downloads.** The app supports signed APKs at a fixed commit in the project’s GitHub repository. Ten new tests cover valid metadata, version handling, attachment precedence, an empty asset list, canonical file sizes, exact links, duplicate entries, malformed IDs, redirects and corrupted files. The link and hidden metadata have to agree. The client constructs its own URL from the commit and version and requires the SHA-256 digest. A failed attempt leaves the last verified file intact. The package, version and Android signer checks apply to both distribution formats.
* **Release preparation.** The command-line checker now prints both release-note lines when supplied a full Git revision. Two tests cover valid output and invalid commit IDs.

* **Finish entering a key.** The Android 8 touch test first reproduced the endpoint taking focus when the keyboard closed. Done now places focus on the provider notice, which remains on screen while results load. Checks cover Android 8 and 15, with and without an existing model ID. Both scenarios expect one lookup.
* **Avoid early warnings.** A single letter in an unfinished key could make the address and model turn red. The two fields now wait until the key is complete to report a match. Save and model lookup are unavailable while either field contains the key. A pasted key in the wrong field is rejected immediately.

* **GitHub releases.** GitHub reports the repository as `thekozugroup/Dorsal`. Earlier clients required a lowercase spelling and could reject the correct asset. The updater now handles ASCII capitalization differences in the owner and repository only. Tests send four allowed spellings through the check and download path and reject 23 altered URLs, including changes to the tag, filename, host, port or Unicode characters. Older installations need a one-time [manual upgrade](docs/UPDATES.md).

* **Active assistant.** Until you save, Chat and Forge identify the profile they actually use. Discard resets the draft. Late field and provider events that follow Save or Discard in the same frame are ignored. The compact test checks the notice and Send at 640 × 320 dp with the keyboard open.
* **Large lists.** Search in catalogs larger than 32 models runs off the UI thread. The 2,048-entry test changes the query from a long common prefix to a mixed-case Korean and English model name. The last ID is selectable with one network request. Clearing another search returns to the first result. Typing an ID during an explicit refresh keeps that request alive. The correction test first reproduced an erased model ID after backspacing from `st` to `s`. It now checks nine edits, including prefixes shared with the server or model. Both fields survive and discovery uses the final key once.
* **Update integrity.** The download records a local SHA-256 in the same pass as the file write. Returning from settings and tapping Install compare cached bytes with the original file even without a published digest. Tests replace the file with different bytes of the same length. The [offline release verifier](tools/README.md) also checks the APK against the previous signer, code and version before publication.
* **List corners.** Hardware-accelerated rendering in the Android 8 guest previously lost the outside radius when child rows clipped their own corners. A cached canvas path now applies the group shape on Android 8. Native Android 8 and 15 render tests compare pixels at both the outer and inner edges.
* **Model selection.** The setup form expands and collapses over 180 ms. Choosing a manual ID cancels a pending automatic lookup. Refresh remains available. Appending text to a key after refocusing clears copies of the previous key in plain fields. Continued typing in the same field preserves ordinary matches with a short prefix.
* **Forge.** The empty editor introduces its example with “Try” so it is easier to tell a suggestion from an entered prompt. The test checks that the action stays disabled until you enter a request.
* **Chat history.** A search returning only demo chats now explains when they disappear. A mixed list distinguishes temporary chats from saved ones.
* **Solid surfaces.** Light and dark mode now use a single page color, `#ECF1F5` and `#10151A` respectively. The activity launch window uses the same color. The launcher background and NFC note also use solid fills. There is no background animation timer. Checks on Android 8, 11 and 15 sample the interiors of the translucent controls and compare them to the expected composite.
* **Custom servers.** Discovery waits until editing finishes. It looks up the models route on the same server and keeps manual entry available. A trailing slash on the same validated address retains the key. Replacing the address clears it. Tests cover unauthorized responses, cancellation, redirects, malformed lists, data limits, filtered results and credentials pasted into other fields.
* **Updates.** The app asks the public Dorsal repository for a stable release when the user requests it. Tests cover response errors, release metadata, allowed asset locations, file length and optional digest, Android package and signer checks, cancellation and cache eviction. Returning from Android’s permission screen requires another tap. See [release requirements](docs/UPDATES.md).
* **Page changes.** The two pages fade through a shared background. The selected dock icon changes tint where the moving pill covers it. Tests check multiple intermediate positions, constant touch bounds and redirecting the movement during a second tap. A 200-frame capture includes the five transitions. All 336,000 sampled pixels in the two page margins matched the light background across the 200 frames. The dark theme also kept the same color in the margins on all five pages. Chat restores a scrolled reading position until a new turn arrives. The Apps search can extend to other categories. The physical controls describe the current menu, result or file review.
* **Controls.** The first short landscape render had no room for apps below the filters. Apps and History now fit the search bar next to the page actions. The saved answer fits above Connect. At 2× text on 320 × 600 dp both setup actions are visible. At 280 dp wide, each tab keeps a 48 dp target. At 240 dp the dock scrolls. Keyboard Tab and Enter move between pages. Archived messages carry no live-region announcement.
* **Reduced motion.** Native rendering tests compare idle frames in portrait, short landscape and square windows. An empty background in either theme must match a bitmap of one opaque color. Tests also check for unexpected foreground recomposition and restore an actionable 48 dp button at zero animation scale on Android 8, 11 and 15.
* **Legibility.** The contrast tests check 141 pairs per theme, including text, controls, pressed states and selection indicators. The lowest computed text ratios were 5.94 to 1 in light mode and 6.54 to 1 in dark mode. The thresholds are 4.5 to 1 for text and 3 to 1 for selection indicators. These checks use the source colors and exclude antialiased edges.
* **Device.** A lost bond no longer presents a stale Paired label. Queued display packets cannot resume after disposal. A cancelled Forge transfer can stop before directory creation. The app does not replay a missing acknowledgement. The request that reads battery, voltage, firmware, hardware and compatibility now uses three distinct RPCs in place of six. The same question repeated starts with fresh data. Failed readings, clock samples and pings are never cached.
* **Assistant.** The word “current” in a time or firmware question used to trigger a separate power check. Every menu title and example now has a routing test. The cloud form accepts keyless local model paths and names containing spaces. A normalized Korean gateway path survives saving and reopening. A bad custom URL or model ID now gets a specific hint. The tests use synthetic inputs and check credential isolation.

## Android 8 and 15 on the signed 0.7.5 release

The Android package manager installed version 0.7.5, code 13, over 0.7.4, code 12, on both emulators. Each instance kept its original installation time. This was an in-place APK installation. Versions through 0.7.4 require a one-time manual upgrade to find APKs published on the downloads branch. Both versions check `thekozugroup/Dorsal`.

[Android 8 and 15 screenshots](docs/android.png)

### Idle drawing

Both guests used the same motion settings as in 0.7.2. With Updates open, the sampler took a baseline and five readings four seconds apart. Elapsed time includes the cost of collecting the readings. The fresh frame count excludes earlier frames and flagged or incomplete records. The reported change uses Android’s total frame counter, without that filter.

| Guest | 0.7.2 fresh frames | Time | 0.7.5 fresh frames | Time | 0.7.5 reported change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 131 | 22.1 s | 0 | 21.3 s | 0 |
| Android 15 | 160 | 31.6 s | 0 | 24.0 s | 0 |

### Navigating the five pages

The test tapped Chat, History, Forge, Apps and Settings in order, twice on each emulator. Each tap used the emulator’s touchscreen events. The test collected completed frames between a pre-tap reading and a second reading requested one second after the gesture. The first pass also recorded a screenshot after each sample. Frame duration measures how long Android spent producing a frame. It does not capture the interval from touch to first visible response.

| Guest | Pass | Frames | Median | p95 | Missed deadlines |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 1 | 68 | 109.50 ms | 701.14 ms | Unavailable |
| Android 8 | 2 | 32 | 228.59 ms | 643.93 ms | Unavailable |
| Android 15 | 1 | 45 | 356.92 ms | 1289.01 ms | 45/45 |
| Android 15 | 2 | 49 | 292.30 ms | 911.78 ms | 49/49 |

The AOSP guests ran with CPU emulation and software graphics, without KVM or a hardware GPU. Android 8 does not report per-frame deadlines.

### Backgrounds and navigation

Across five pages in each theme, all 11,950 sampled margin pixels matched the expected background color. The light theme uses `#ECF1F5` and the dark theme uses `#10151A`. The selected tab centered exactly on its target in all ten captures. With Android’s animation duration scale at zero, ten more taps reached the expected pages. The test restored the original scale on both emulators. In the separate animation render, all 336,000 sampled margin pixels across 200 frames stayed the same color as the tab indicator moved.

The Updates page drew no new frames during either idle sample. During navigation, Android 15 missed 94 of 94 reported frame deadlines. A phone test is still needed to assess scrolling, launch time, transition smoothness and battery life.

### Android 8 model discovery

On the signed APK from the public repository, the tester edited a synthetic API key and tapped Done. Android closed the keyboard. Dorsal made one authenticated call to a loopback server and displayed a list of 2,048 models. Searching for `2044` narrowed the list to `catalog/Compact Model 2044`. Selecting it put the ID in the model field and closed the keyboard. No extra network requests came from typing, searching or selecting. The tester discarded the draft.

### Upgrade and saved data

The in-place upgrade retained the assistant settings. On Android 15, reopening the saved Living room remote restored the LG profile, the five selected buttons and the 455-byte preview.

Android reported a launch time of 4.77 seconds on Android 8 and 13.82 seconds on Android 15. Both guests showed System UI delays. Android 15 also restarted system services during boot and showed a launcher delay. The Android 15 launch overlapped with a Gradle build. No Dorsal crash or application-not-responding event appeared in the inspected event logs.

## Repository downloads and Android installer

These checks used two separate paths.

1. **Public release file.** The compiled 0.7.5 update client ran on a host JVM with the release notes as staged metadata and an earlier version number as input. It requested the [signed APK](https://raw.githubusercontent.com/thekozugroup/Dorsal/1c41b9a1eb62c209e3b856ce78b8cc6e2c53ada8/Dorsal-0.7.5.apk) anonymously from GitHub. GitHub returned HTTP 200. All 1,623,242 bytes matched the local release, with SHA-256 `f4f88130e954145be5748949ab14f68c8c18a8495387b83bf7d8e94997f0c733`. Repeating the check with 0.7.5 installed offered no update. The Android 8 and 15 production installs above used this public APK.
2. **Interactive installer.** The test app, `dev.dorsal.updateqa`, used a separate signing identity. Both packages included the new updater. The first package reported version 0.7.4 to simulate an older installation. A loopback server supplied synthetic release metadata and a test-signed 0.7.5 package. The real 0.7.4 updater can only read release attachments.

On each emulator, **Check for updates** found the new version. After downloading and verifying the file, Dorsal offered to open Android settings. The tester allowed installs for the test app, returned to Dorsal, tapped **Install** and accepted Android’s confirmation. The system button read **Install** on Android 8 and **Update** on Android 15. Android changed version code 12 to 13, kept the original installation time and advanced the update time. Reopening the app and checking again showed “No newer APK is available.” Each run made two metadata requests and one APK request without credentials. Neither inspected event log showed a crash or hang in the test app.

[Android 8 and Android 15 installer screens](docs/installer.png)

<details>
<summary>Earlier releases, upgrades and installer exercises</summary>

## Android 8 and 15 on the signed 0.7.4 release

The Android package manager installed version 0.7.4, code 12, over 0.7.3, code 11, on both emulators. Each instance kept its original installation time. This was an in-place APK installation. Versions through 0.7.2 require a manual upgrade. The Updates page in both 0.7.3 and 0.7.4 uses `thekozugroup/Dorsal`.

[Android 8 and 15 screenshots](docs/android-074.png)

### Idle drawing

Both guests used the same motion settings as in 0.7.2. With Updates open, the sampler took a baseline and five readings four seconds apart. Elapsed time includes the cost of collecting the readings. The fresh frame count excludes earlier frames and flagged or incomplete records. The reported change uses Android’s total frame counter, without that filter.

| Guest | 0.7.2 fresh frames | Time | 0.7.4 fresh frames | Time | 0.7.4 reported change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 131 | 22.1 s | 0 | 21.4 s | 0 |
| Android 15 | 160 | 31.6 s | 0 | 23.5 s | 0 |

### Navigating the five pages

The test tapped Chat, History, Forge, Apps and Settings in order, twice on each emulator. Each tap used the emulator’s touchscreen events. The test collected completed frames between a pre-tap reading and a second reading requested one second after the gesture. The first pass also recorded a screenshot after each sample. Frame duration measures how long Android spent producing a frame. It does not capture the interval from touch to first visible response.

| Guest | Pass | Frames | Median | p95 | Missed deadlines |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 1 | 67 | 108.62 ms | 672.78 ms | Unavailable |
| Android 8 | 2 | 33 | 299.12 ms | 718.48 ms | Unavailable |
| Android 15 | 1 | 34 | 527.80 ms | 1377.68 ms | 34/34 |
| Android 15 | 2 | 39 | 416.07 ms | 1485.61 ms | 39/39 |

The AOSP guests used CPU emulation and software graphics, without KVM or a hardware GPU. Android 8 does not report per-frame deadlines.

### Backgrounds and navigation

On the five pages in each theme, all 11,950 sampled margin pixels matched the expected solid color. The selected tab centered exactly on its target in all ten captures. With the Android animation duration scale at zero, all ten taps reached the expected page. The test restored the original scale on both emulators. In the separate animation render, all 336,000 sampled margin pixels across 200 frames stayed the same color while the tab indicator moved.

The Updates screen drew no new frames during either idle sample. During navigation, the Android 15 emulator missed all 73 reported frame deadlines. A physical phone test is still needed to assess scrolling, launch time, transition smoothness and battery life.

### Android 8 model discovery

The Android 8 trial repeated the two keyboard sequences that previously moved focus to the address field. The saved server and model survived an edit that left a single letter in the key field. The field kept its blue highlight and the form showed no error while the key was incomplete. Tapping Done after correcting the synthetic key closed the keyboard and loaded 2,048 models. A second trial removed and retyped the last character with the screen keyboard. Done closed the keyboard again and loaded the same list. The loopback server received exactly one authenticated request after each submission and none during either edit. The model browser opened with a search field. The synthetic draft was discarded.

### Upgrade and saved data

The signed upgrade preserved the provider settings on both emulators. On Android 15, opening the saved Living room remote restored the LG profile, the five selected buttons and the 455-byte preview. Android 15 reported a 7.70-second cold launch after ahead-of-time compilation. Neither emulator’s inspected event log showed a Dorsal crash or application-not-responding event.

## Android 8 and 15 on the signed 0.7.3 release

The Android package manager installed version 0.7.3, code 11, over 0.7.2, code 10, on both emulators. Each instance kept its original installation time. This was an in-place APK installation. The earlier client expects lowercase release links, so the first upgrade needs to be opened manually. The new Updates page uses `thekozugroup/Dorsal`.

[Android 8 and 15 screenshots](docs/android-073.png)

### Idle drawing

Both guests used the same motion settings as in 0.7.2. With Updates open, the sampler took a baseline and five readings four seconds apart. Elapsed time includes the cost of collecting the readings. The fresh frame count excludes earlier frames and flagged or incomplete records. The reported change uses Android’s total frame counter, without that filter.

| Guest | 0.7.2 fresh frames | Time | 0.7.3 fresh frames | Time | 0.7.3 reported change |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 131 | 22.1 s | 0 | 21.2 s | 0 |
| Android 15 | 160 | 31.6 s | 0 | 23.4 s | 0 |

### Navigating the five pages

The test tapped Chat, History, Forge, Apps and Settings in order, twice on each emulator. Each tap used the emulator’s touchscreen events. The test collected completed frames between a pre-tap reading and a second reading requested one second after the gesture. The first pass also recorded a screenshot after each sample. Frame duration measures how long Android spent producing a frame. It does not capture the interval from touch to first visible response.

| Guest | Pass | Frames | Median | p95 | Missed deadlines |
| --- | ---: | ---: | ---: | ---: | ---: |
| Android 8 | 1 | 85 | 86.87 ms | 573.26 ms | Unavailable |
| Android 8 | 2 | 31 | 274.76 ms | 729.14 ms | Unavailable |
| Android 15 | 1 | 40 | 455.60 ms | 1530.26 ms | 40/40 |
| Android 15 | 2 | 47 | 403.76 ms | 914.94 ms | 47/47 |

The AOSP guests ran with CPU emulation and software graphics, without KVM or a hardware GPU. Android 8 does not report per-frame deadlines. These runs establish functional behavior in the emulators. Physical phone testing is needed for responsiveness and battery use.

### What appeared on the emulators

All ten captured pages showed the intended destination. Sampling 11,950 margin pixels across these screenshots found a single page color per theme. Each selected tab was centered within one pixel of its expected location. A second sequence used Android’s animation duration scale of zero. All ten taps selected their intended tabs. The duration scale was restored on both guests. Android 15 missed every reported deadline during the timed navigation trials. Background animation is gone and the idle screens did no observable drawing. Those results alone cannot establish transition speed on phones.

On Android 8, a System UI dialog appeared on resuming the test emulator. Tapping Wait dismissed it. The activity launch recorded 5.45 seconds for Dorsal. Android 15 recorded 7.43 seconds after ahead-of-time compilation. No Dorsal crash or unresponsive-app entry appeared in the inspected event logs. Opening the saved Living room remote on Android 15 restored its LG profile, five selected buttons and 455-byte preview.

In Android 8 Settings, deleting the second character of a synthetic key preserved the saved server and model ID. Two limitations surfaced. The form treated a partial key matching the server or model as a completed one and briefly showed red warnings. Tapping Done also returned focus to the server field, which delayed the lookup. A second trial that edited and submitted the key with the on-screen keyboard reproduced that focus change. Tapping Next on the endpoint field made one authenticated request each time. Both responses contained 2,048 IDs. The server saw no request while the user was typing. These findings prompted another round of provider setup work.

## Android runtime testing through 0.7.0

Two isolated AOSP emulators ran signed, minified APKs. Android 8.0 (API 26) used a 360 × 720 display. Android 15 (API 35) used 480 × 960. Both ran on software CPU emulation without KVM. The devices were offline except for explicitly forwarded local test services. The 0.7.0 runs used no live provider or physical Flipper.

* **Installation and state.** Android 15 installed 0.5.0 and accepted later signed versions in place. The test saved a TV remote blueprint, removed Channel up, exported `Living room.ir` using Android’s system picker and checked the 455-byte file and five button names. Reopening Forge after upgrading retained the choices. Android 8 installed 0.6.0, ran the demo health check and reopened a previous demo chat. Earlier Android 8 renders showed an opaque native shadow. Removing tinted elevation on Android versions before 9 fixed the captured artifact.
* **Provider.** The Android 8 app saved a Custom profile with a synthetic key. After an app upgrade, a loopback OpenAI fixture verified the bearer key, model, prompt and Forge function. It returned a one-button LG blueprint that the app displayed. The credential did not appear in the JSON body. A follow-up test used a four-model catalog, selected an ID containing spaces and recovered from HTTP 401 by entering the fixture credential. A trailing slash originally cleared the credential, so the form now compares validated destinations.
* **Flipper controls.** In the Android 15 demo, pressing OK showed the sample five-part summary. View chat opened its matching turn marked “From Flipper”. These readings are simulated. No Bluetooth radio was exercised.
* **Update source.** The endpoint in this earlier build was `https://api.github.com/repos/thekozugroup/dorsal/releases/latest`. In an offline Android 15 guest, a failed GitHub check offered a retry and survived a change to dark mode. The production release has no route to the QA update service.
* **Installer exercise.** The staging builds used a separate application ID, `dev.dorsal.updateqa`, a separate test signer and a synthetic version step from code 7 to 8. The older staging client redirected its test traffic to a loopback fixture. Both Android versions received matching release metadata, downloaded the 1,615,428-byte APK, verified it and requested the per-app install permission. Returning from Settings displayed a distinct Install button. The Android 8 recheck used one more metadata request and did not fetch the file again. Initially a closed keep-alive connection blocked the next GET on both emulators. Enabling transport recovery for idempotent GETs fixed this on the same service. Provider POSTs and device writes are unchanged.
* **In-place replacement.** The Android installers both displayed their own confirmation screen. After confirmation, the package manager on each guest reported version 0.7.0, code 8 and the original first installation time. Removing the temporary package revoked its per-app installation permission. A live GitHub asset and the production signer were not part of this staged handoff.
* **Timing limits.** The first Android 15 launch of 0.5.0 while the guest was under heavy load triggered a 5.02-second focus timeout. Later launches used a settled guest and ahead-of-time compilation on Android 15. A 120-frame sample during software emulation measured 37.13 ms median and 55.60 ms p95 on Android 8. Android 15 recorded 806.40 ms median, 1,023.81 ms p95 and 120/120 missed frame deadlines in an overloaded guest. The Android 8 platform did not provide deadline values. These observations cannot establish responsiveness or power usage on a phone.
* **Production recheck.** Both emulators accepted the signed 0.7.0 release over the same `dev.dorsal` installations without a new first-install timestamp. On Android 8, pausing midway through editing a saved custom address issued no discovery request. Next after adding a trailing slash issued one authenticated GET. Searching for “Studio” on the phone reduced four matches to one. The selected ID `studio/Example 2B` and the masked key survived saving and reopening Settings with no additional network call. Android 15 showed the revised physical control hints and the corresponding result in chat. Neither guest reported a new crash or application-not-responding event for Dorsal during this recheck.
* **0.7.0 frame sample.** Both guests showed the release Updates page at the default animation scale. Five samples taken four seconds apart excluded the initial frame buffer. Android 8 reported 344 frames with 14.78 ms median and 23.57 ms p95, without deadline values. Android 15 reported 346 frames with 35.18 ms median and 121.98 ms p95. All 346 exceeded their reported deadlines. The two guests shared a host during the Android 15 run. Android 8 ran alone. The sample covers the moving background, not navigation latency. The Android 15 result calls for a hardware check before drawing conclusions about smoothness.
* **Idle with motion disabled.** Setting Android 8's animation scale to zero while on Updates held the total frame count at 1,143 through three four-second samples. The sampler found no fresh frames. The original scale was restored afterward.

## Signed 0.7.1 upgrade and frame checks

Both package managers accepted the signed 0.7.1 release over 0.7.0. The app still had its original first-install timestamp on each guest. Android 8 showed the old model ID with spaces and a masked synthetic key. Android 15 kept the custom Qwen profile selected before the upgrade. The signed app then refreshed the list, found one model and marked it selected. Forge sent an LG TV remote request to the loopback Qwen server. The server processed the request in 5.51 seconds. The editor showed Lounge.ir, LG, Power only and a 120-byte preview without a fallback notice. No file went to a real device.

[Android 15 model picker, Forge prompt, blueprint, Updates and Android 8 profile](docs/android-071.png)

Both runs used the same signed file. Android 15 had ahead-of-time package compilation. The recorded launches took 7.44 and 4.86 seconds respectively on Android 15 and Android 8. The Android 8 system UI reported an unresponsive service at boot before Dorsal started. There was no new Dorsal crash or timeout in the inspected guest event logs. The high-rate keyboard injection on Android 15 initially delivered only a prefix, so the test completed the question in two batches. The Android 8 screenshots also showed smaller outer list corners than intended.

The table covers five fresh frame samples, four seconds apart, with Updates open and the animation scale at 1. Each guest ran on its own for these comparisons. The sample duration includes the cost of collecting Android statistics. The 0.7.0 Android 15 values use a settled guest. Another run under higher load gave a 110.55 ms median and 234.57 ms p95 with 298 of 299 deadlines missed.

| Platform | Version | Frames | Median | p95 | Missed deadlines |
| --- | --- | ---: | ---: | ---: | ---: |
| Android 8 | 0.7.0 | 344 | 14.78 ms | 23.57 ms | Unavailable |
| Android 8 | 0.7.1 | 135 | 15.75 ms | 28.47 ms | Unavailable |
| Android 15 | 0.7.0 | 366 | 37.94 ms | 122.02 ms | 366/366 |
| Android 15 | 0.7.1 | 144 | 35.07 ms | 75.41 ms | 144/144 |

The quieter background produced fewer frame samples in both guests. Android 8's p95 rose and Android 15's fell. Android 15 still missed every reported deadline. Varying system load, software rendering and different observation times preclude a claim about smoothness or power savings on hardware. None of these samples measures tab-switch latency.

## Signed 0.7.2 upgrade

**Android 8.** Android accepted the signed 0.7.2 APK over 0.7.1 and kept the first-install timestamp. The recorded start took 5.90 seconds in the software emulator. Settings showed the saved Custom profile. Choosing On device without saving showed the active server notice in Settings and Forge. Discard restored the saved endpoint, model ID and masked test key. There was no request during these steps.

Android 8 forwarded port 8395 to the host's loopback test server on port 8495. It returned 2,048 model IDs. Refresh made one authenticated request. Searching for “Studio” found only the last model, `studio/Example 2B`, marked as selected after closing the keyboard. Neither search nor selection fetched anything. After returning to Settings, adding a trailing slash to the address and pausing in the field did not fetch anything. Tapping Next then made one additional authenticated request. These counts came from checking the server log between actions. The model ID remained intact and the browser reported 2,048 models. The Updates page showed 0.7.2, the two rounded group ends and a link to `thekozugroup/dorsal`.

Android also installed Vesper Device 0.3.0 alongside Dorsal. Its initial Bluetooth screen opened without requesting a connection. The inspected Android 8 events contained no new Dorsal crash or unresponsive-app record.

**Android 15.** Android accepted the same release APK over 0.7.1. The package manager reported `dev.dorsal`, version 0.7.2, code 10. As on Android 8, the first installation time stayed unchanged. After ahead-of-time compilation, the recorded cold launch took 7.60 seconds in the emulator. Opening the saved Living room remote showed the LG profile, five selected buttons and Channel up still off. The file preview was still 455 bytes. Refreshing Custom against the local Qwen server returned one model with the saved selection marked.

[Android 8 pairing and search, Android 15 model selection, saved blueprint and Updates](docs/android-072.png)

## In-app installer for 0.7.2

The installer exercise used `dev.dorsal.updateqa` with a separate test signer. A copy of the new updater identified itself as 0.7.1, code 9, for this exercise. Only this client used the loopback service. That service served a separately signed 1,631,731-byte test APK, code 10, with its matching SHA-256 digest. The production app uses GitHub. The installer test does not establish that the GitHub repository contains a release.

Both Android 8 and 15 displayed the release, downloaded the file and verified it. The temporary app asked for install permission and returned to a separate Install button. Tapping that button displayed the system confirmation for Dorsal QA. After confirmation, both package managers reported code 10 and the original installation time. The service saw three metadata requests in total, including the Android 8 recheck, and two downloads. Neither request type included provider authorization headers. The temporary app was removed from both guests.

The Android 15 emulator exited during a screen capture on the first attempt, before checking for a release. After restarting, the guest showed unresponsive system and System UI dialogs. Choosing Wait let the test continue through the system installer. The guest logs also recorded failed phone service startups and Bluetooth service crashes in this software environment with no radio. The package observations establish an update in place. They cannot establish hardware connectivity or installer latency on a phone.

## Frames on the 0.7.2 release

The two software emulators ran separately at the default animation scale. Android 15 used a 480 × 960 display, Android 8 a 360 × 720 display. The host had no KVM acceleration. Neither guest had a hardware GPU. Results include the cost of emulated Android, the graphics stack and the test driver.

* **Updates** sampled the moving background in a stationary view. The sampler excluded the prior frame buffer and used five captures four seconds apart.
* **Emulator touch** started on Settings. A pass tapped Chat, History, Forge, Apps and Settings in order. Each sample used the fresh completed frames between a baseline immediately before one tap and a second capture requested about one second after the gesture. The first pass also captured each page after sampling. Both the page and the highlighted icon matched each intended destination in all ten screenshots across both devices.
* **Shell input** used Android’s `input tap` with the same coordinates. Each guest ran two of these passes before the emulator touch passes. Starting a shell command can add idle frames or compete with the app for CPU time. These samples include active and idle frames. They measure frame duration, not the interval from tap to visible response.

| Guest | Scenario | Frames | Median | p95 | Missed deadlines |
| --- | --- | ---: | ---: | ---: | ---: |
| Android 8 | Updates | 131 | 19.23 ms | 27.32 ms | Unavailable |
| Android 8 | Emulator touch 1 | 58 | 116.09 ms | 420.08 ms | Unavailable |
| Android 8 | Emulator touch 2 | 64 | 107.51 ms | 457.04 ms | Unavailable |
| Android 8 | Shell input 1 | 193 | 33.77 ms | 509.39 ms | Unavailable |
| Android 8 | Shell input 2 | 170 | 27.64 ms | 361.79 ms | Unavailable |
| Android 15 | Updates | 160 | 59.98 ms | 123.30 ms | 160/160 |
| Android 15 | Emulator touch 1 | 61 | 432.66 ms | 1070.30 ms | 61/61 |
| Android 15 | Emulator touch 2 | 57 | 417.65 ms | 1667.48 ms | 57/57 |
| Android 15 | Shell input 1 | 116 | 332.72 ms | 1179.72 ms | 116/116 |
| Android 15 | Shell input 2 | 111 | 337.39 ms | 1212.93 ms | 111/111 |

The completed navigation and correct dock selection show functional behavior. The long frames are a performance concern. Android 15 missed every reported deadline, even with Updates open and untouched. Android 8 lacked deadline information. Neither measure establishes fluidity on a physical phone. Use the [frame sampler](tools/README.md) on a target phone during repeated tab changes, then repeat with the phone paired and the hardware menu active. Record the phone model, Android version, refresh rate, power mode and firmware with the results.

After the timing passes the signed Android 15 client sent a request through its saved Custom profile to the loopback Qwen server. The prompt asked for an LG remote named Lounge with only the Power button. The server recorded 4.92 seconds of combined prompt processing and generation. The editor displayed Lounge.ir, LG, Power only, and a 120-byte file preview. No fallback notice appeared and no actual device transfer took place. The test keyboard dropped a suffix on the first rapid injection. The remaining text was entered in small batches and the complete request was checked before sending.

</details>

## Live local model

A separate setup test replayed a public [OpenRouter model list](https://openrouter.ai/api/v1/models) through Dorsal’s compiled discovery client. The snapshot contained 985,157 bytes and all 489 IDs came back in the original order. OpenRouter listed the default model with tool support. [DeepSeek’s tool guide](https://api-docs.deepseek.com/guides/tool_calls) also used the configured model ID. Neither check used a provider key or sent a hosted inference request. Catalogs and model availability can change.

**31 of 31 checks passed** through the same Kotlin model discovery, planner and response parser that the app uses. The [opt-in local probe](tools/README.md) ran on the host JVM with a loopback [llama.cpp b13708](https://github.com/ggml-org/llama.cpp/releases/tag/b13708) server and [Qwen3 0.6B Q8_0](https://huggingface.co/Qwen/Qwen3-0.6B-GGUF). The server used a 4,096-token context, two CPU threads, a single slot, Jinja, reasoning off, temperature 0 and seed 77. It required no key. The APK includes neither the server nor the model weights.

| Scope | Chat Completions | Responses |
| --- | ---: | ---: |
| Common questions, compound reading and one-button LG remote | 7/7 | 7/7 |
| Five other tools, alternative wording and a greeting | 8/8 | 8/8 |

The remaining check was one GET to `/v1/models`. All ten read-only tool names were exercised. A successful answer means Dorsal parsed the expected tool set or validated the remote’s profile and buttons. The greeting returned no calls. No tool was connected to a physical device. The probe sent no inference requests to a commercial API. This result describes one model and a finite set of synthetic requests.

The original instructions passed 3 of the first 15 checks on this model. Short instructions that explicitly ask for tool calls and distinguish the requested readings scored 12, 11 and 15 of 15 in three trials. The best version entered the app. Its compiled client also passed 16 additional cases that were outside those trials. The Android test suite below is a separate, repeatable measure. It runs without a live provider.

## Evidence by suite

| Test suite | Passed |
| --- | ---: |
| AccessibleControlsTest | 12 |
| ApkInstallTest | 10 |
| AssistantDraftUiTest | 4 |
| CardFilesTest | 5 |
| CatalogTest | 6 |
| DisplayTest | 4 |
| EndpointTest | 4 |
| ForgeDraftTest | 8 |
| ForgeJourneyTest | 7 |
| ForgeProviderTest | 7 |
| ForgeStudioTest | 12 |
| ForgeTransferTest | 10 |
| GattHandshakeTest | 2 |
| GitHubUpdatesTest | 24 |
| GroupLayoutTest | 4 |
| HealthTest | 12 |
| HistoryTest | 7 |
| LauncherTest | 2 |
| LightRenderTest | 10 |
| LightTest | 3 |
| LinkModelTest | 13 |
| LocalTimingTest | 1 |
| ModelDiscoveryTest | 10 |
| ModelPickerTest | 9 |
| MomentumDiscoveryTest | 1 |
| MomentumTest | 4 |
| MotionPreferenceTest | 9 |
| PastChatsUiTest | 4 |
| PhoneAgentTest | 12 |
| PocketForgeTest | 11 |
| PreferencesTest | 5 |
| ProviderJourneyTest | 23 |
| QrPreviewTest | 1 |
| RemotePlannerTest | 20 |
| ReportTest | 7 |
| RpcSessionTest | 19 |
| TvRemotesTest | 3 |
| UiTest | 9 |
| UpdatesTest | 16 |
| WireTest | 14 |

* The simulated Android 15 Bluetooth session covers an MTU timeout, a new connection at 20-byte payloads, stale events, indications, zero and delayed credit, ping, fragmented RPC 0.25 negotiation, a four-part QR file write and a fragmented checksum reply. The success message appears only after the last fragment. Discovery fixtures cover renamed Momentum devices and four hardware variants.
* On Android 8 and 11 the tests exercise missing Location permission, a disabled provider and recovery to a running scan. Android 15 tests cover Nearby devices permission, radio state, pairing cancellation, timeouts and fresh connections.
* The Forge tests cover all 189 nonempty TV button selections, 18 reference commands, Android NDEF decoding and a round trip from rendered QR pixels back to the edited link. Other tests exercise a missing card, existing files, partial requests, a lost acknowledgement, incorrect size or checksum and cancellation. Tests verify no automatic replay. Firmware cannot guarantee exclusive creation if another client writes at the same time.
* Local storage tests cover ordering, search, deletion, retention limits and device matching. The demo simulates hardware and keeps chat temporary. The archive test reopens saved blueprints and checks the stored fields.
* MockWebServer exercises both OpenAI-compatible formats and the four cloud options. Tests include malformed calls, invented text, changed buttons, provider edits, retries, cancellation and credential isolation. The Keystore fixture injects a test key. No live provider was billed.
* The native render set includes 49 Android app windows and [36 launcher variants](docs/icon.png). UI tests use Robolectric with native Skia. The grouped list styling follows the supplied Android 17 reference. No physical Android 17 test was performed.

## Why a native phone agent

A typed question has a bounded workflow. Resolve an explicit local command or choose one or more checks, run them sequentially over the same Bluetooth session and format the results locally. A summary already includes the five individual readings. Eliminating duplicate calls saves BLE transactions. The hardware view can reuse a pin without a model round trip.

[Pi agent core](https://github.com/earendil-works/pi/blob/main/packages/agent/package.json) targets a JavaScript runtime, with Node 22.19 or later in its package metadata. [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness) is a developer preview with a service and plugin architecture. Neither supplied a direct Android Bluetooth transport. Native Kotlin and coroutines fit this project without another runtime or a hosted harness. This is an integration decision. No mobile head-to-head benchmark of those frameworks was performed.

Alongside OpenAI-compatible Chat Completions and Responses, the optional model integrations use [DeepSeek tool calls](https://api-docs.deepseek.com/guides/tool_calls) or [OpenRouter tool calls](https://openrouter.ai/docs/guides/features/tool-calling). The default workflow runs offline and defers initializing the HTTP client. A remote request has a 12-second call limit and a 32 KiB response limit. Check requests expose ten read-only functions. Forge requests expose one separate function that proposes an editable blueprint. Four explicit utility commands and installed app shortcuts run entirely on the phone. Answers and the hardware menu do not depend on a second model call.

## Bluetooth and performance

Every physical connection gets a new GATT callback and its own queue. The app verifies the serial service after discovery, negotiates the payload size and enables indications plus flow notifications. It reads the initial credit, counts bytes against remaining capacity and sends each fragment with acknowledgement. It can retry with a conservative payload after a missing MTU callback. A ping establishes RPC readiness. Unsupported display versions keep chat available.

Link loss clears readings and the active screen. Retries use a new GATT after 1, 2 and 4 seconds, while checking permissions, the adapter and the bond again. An interrupted command is never automatically replayed. The display uses 1,024-byte XBM frames. Identical frames are skipped and navigation input can be combined. The app keeps at most 200 turns per conversation, 100 persisted conversations, 40 saved blueprints, 32 nearby choices and a 12-event button queue.

These are **host JVM measurements** using Corretto 17 with a 256 MiB heap. Each process warmed up 10,000 times and timed 20,000 operations per row. The table shows the median of the p50 and p95 values from three separate JVMs. All runs produced the same result checksums.

| Operation | p50, µs | p95, µs |
| --- | ---: | ---: |
| Offline routing, two checks | 15.682 | 101.369 |
| Forge, local TV blueprint | 13.300 | 18.355 |
| Decode, three replies in 64 bytes | 2.297 | 2.844 |
| Render, one 128 x 64 menu | 6.086 | 7.862 |

Offline routing used stub callbacks for two checks. Forge parsed a short request and compiled a three-button LG remote. The decoder processed three coalesced replies. Rendering produced one 128 × 64 menu buffer. These figures exclude Bluetooth, Android UI drawing, cloud requests and real device execution. To repeat the workloads, run `./gradlew :app:testDorsalDebugUnitTest --tests dev.dorsal.LocalTimingTest --rerun-tasks` and inspect the LocalTiming lines in the JUnit XML.

## Design decisions

* **Setup.** Permission requests used to interrupt the first screen. Dorsal asks when discovery begins. A primary button and an offline demo sit below a custom vector Flipper. The recovery screen originally had two competing primary buttons and a dead end. It now offers one primary, a secondary scan action and a path back to setup.
* **Visual language.** A translucent blue dolphin and the hardware’s amber display carry the color. The buttons and dock use uniform translucent fills over a solid background. This keeps the frosted appearance without live blur or a screen capture. Grouped rows use 2 dp gaps with 6 dp inner corners and 24 dp outer corners. Android system navigation, the text scale and the platform keyboard remain native.
* **Geometry and type.** Phone gutters start at 20 dp and narrow in split screen. Content stops growing at 640 dp. Controls have at least 48 dp targets. The title, body and status text use separate sizes and weights. Icon-only controls have spoken labels. State text communicates errors without relying on color.
* **Conversation.** A distinct label marks turns started on the Flipper. The device header opens the controls. The extra shortcut disappears on compact layouts and when typing. Drafts survive rotation and clear on leaving the demo. Replacing the screen does not trigger an automatic action.
* **Device.** The phone draws the same pixel data sent to the hardware. The body fits four rows, with a persistent navigation hint and a text description of the selected item. The phone background stays still. Page transitions and the selected tab move when you navigate.

The review applied [Unslop](https://github.com/heydamir/unslop/tree/7b01aa91a3f0074dadc00d6d4b3d098ab12dcbfd) and [Code with Beto](https://github.com/code-with-beto/skills/tree/246e0c74d8e5752987cf84f3f54b7c92a40f2218) mobile UI, onboarding, app icon and local-first guidance, alongside [Apple’s HIG](https://developer.apple.com/design/human-interface-guidelines/). The dolphin combines a generated WebP image with a vector silhouette for themed icons. Compose draws the device and other glyphs.

## Hardware acceptance checklist

These checks are outstanding. Use a test Flipper with the correct phone time and note the phone model, Android version, firmware, RPC version, MTU, battery condition and provider model.

1. Install both editions side by side. Try the Dorsal demo offline. Deny discovery permission, recover from Settings and scan again. Repeat with the Bluetooth radio disabled and with no devices visible.
2. Pair an unlocked Flipper, cancel one attempt and pair again. Test a stale bond. Compare the battery, charger state, firmware, storage and clock against the device. Repeat with the SD card removed.
3. Pin two checks. Start the virtual screen, move through the menu and run the pin with OK. Check the phone transcript and LCD. Exercise repeated arrow presses, Back during a summary, Back to exit and Stop controls. Repeat with the phone locked.
4. Trigger the phone vibrator and Flipper locator individually. Check the phone time first, select Sync clock and compare the device time after readback. Repeat across a date boundary. Check for a single action per press.
5. Move out of range during a read, then return. Verify stale data disappears, a fresh session is established and no task runs by itself. Turn Bluetooth off, stop during backoff, force-stop the phone app and check that the Flipper returns to its own UI.
6. Run at least 30 samples for cold launch, connection, key-to-menu latency, key-to-result latency, full summary and link recovery. Record median and p95 per device. Use the [Android frame timing helper](tools/README.md) and a 30-minute idle comparison with and without the display session.
7. Run TalkBack, system Back, split screen, a live IME and maximum text size. Check focus order, result announcements and every button on a compact phone.
8. Test each configured provider using a user-supplied key or a keyless local endpoint. Verify key save, process restart, deletion on switching to local mode, invalid credentials, quota errors and cancellation. Check the expected tool sequence and cost for compound questions.
9. Reopen saved threads after a cold start and reconnect the original device. Compare stock and Momentum app launches with installed and missing files. Verify one new SD report per action, cancellation before writing and recovery after a card or link error.
10. On both firmwares send a TV remote, QR card and NFC note from the phone and the physical menu. Confirm the filename on the LCD and the outcome on the phone. Open each file in the proper app. Test a duplicate name, a missing card and interrupted transfers. Use a compatible TV and an independent QR and NFC reader.

## Protocol references

* [RPC schema at 1c84fa4](https://github.com/flipperdevices/flipperzero-protobuf/tree/1c84fa48919cbb71d1cc65236fc0ee36740e24c6)
* [BLE serial service at 17eb22c](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/targets/f7/ble_glue/services/serial_service.c)
* [Virtual display and input](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/services/rpc/rpc_gui.c)
* [Device properties, clock and locator](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/services/rpc/rpc_system.c)
* [Android 14 MTU changes](https://developer.android.com/about/versions/14/behavior-changes-all#mtu-set-to-517)
