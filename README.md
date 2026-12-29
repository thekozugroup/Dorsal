# Dorsal

Use your Flipper Zero as the interface for an assistant that runs on your Android phone. Choose a task with the physical buttons and read the result on the Flipper’s display. You can also ask a question on your phone and pin a set of checks to the hardware menu.

**[Download Dorsal 0.7.10 for Android](https://github.com/thekozugroup/Dorsal/releases/download/v0.7.10/Dorsal-0.7.10.apk)** · Android 8.0 or later · [Release notes and checksum](https://github.com/thekozugroup/Dorsal/releases/tag/v0.7.10)

**Updating from 0.7.7 or 0.7.8?** Install the APK directly over your current version. **Moving from 0.7.6 or earlier?** The signing key changed. Copy anything you need before uninstalling: uninstalling deletes local chats, settings and blueprints. Then install the APK above.

![Dorsal chat, conversation history, Forge, Apps and Settings](docs/screens.png)

This directory is a standalone Android Studio project. It includes **Vesper Device**, a smaller Bluetooth diagnostics edition based on the original V3SP3R interface. The two editions have separate app IDs. You can keep both installed. Connect only one app to the Flipper at a time.

[GitHub releases](https://github.com/thekozugroup/Dorsal/releases) · [Setup and app journeys](docs/JOURNEYS.md) · [Quality review](QA.md)

## First use

1. Install the signed APK on your Android phone. Open **Dorsal**. Choose **Try a demo** to explore the menus with sample data. It needs no permissions, device or API key. The demo simulates device actions. Tap the dolphin or open Settings to exit.
2. Unlock your Flipper, leave it on the home screen and close other Flipper clients. Choose one of the two connections below.
3. For **USB**, plug a data cable into a phone with USB host support and tap **Settings → Connect by USB**. Allow Android to use the device. For **Bluetooth**, turn it on in your Flipper’s settings, tap **Settings → Pair a Flipper** and select its name and address suffix. Enter the PIN from the Flipper in Android’s pairing dialog. Android 12 and later need Nearby devices for Bluetooth. Android 8–11 need Location permission and the Location switch for scanning. See [USB setup](docs/USB.md) and [Momentum](docs/MOMENTUM.md).
4. Once connected, tap **Use Flipper controls**. Up and Down select a task or change result pages. OK runs a task. OK on the result repeats it. Back returns to the menu. Press Back again to exit. Your phone also has **Stop controls**. Android 13 and later can hide the foreground service notification.
5. In chat, ask “How much space is left and is the battery charging?” Tap **Pin** below the reply and open controls to rerun the checks from the top of the physical menu. To change the pin, stop controls first. Pinned checks run offline. Demo pins are temporary.

Flipper controls require firmware with virtual display input forwarding (RPC 0.22 or later). Dorsal verifies the link and asks the firmware for its RPC version. A firmware variant can still reject display mode. If a connection drops, Dorsal clears live readings. Bluetooth retries after 1, 2 and 4 seconds. For USB, check the cable and tap **Try USB again**. Dorsal never automatically reopens the display or repeats an interrupted action. If a stale pairing persists, forget the pairing on both devices and pair again.

## Five pages

The frosted dock has five icons. Each has a spoken label and a selected state. The page background stays a single color in light and dark mode. The selection moves between tabs without changing the touch targets. Android’s **Remove animations** setting can turn off the transitions.

* **Chat** lets you send a question or use the plus button for a specific task. Tap the dolphin for the current device and its physical controls.
* **History** lets you search by device or message and read saved chats offline. Chats associated with a Flipper continue on that Flipper; model-only chats can be resumed without one. Use the trash button inside a conversation to delete one, or on the unfiltered list to clear all. Each deletion needs confirmation.
* **[Forge](docs/FORGE.md)** creates and uploads files. Make editable TV remotes, QR codes and NFC notes, or enter a BadUSB script for storage only. Try “Make an LG TV remote with volume and mute”. Save a blueprint, export the file or pin it to the Flipper menu. Every upload shows the full path, size and contents for one-shot confirmation first. Demo simulates device transfers. Local saves and exports still create real files.
* **Apps** lists [16 app shortcuts](docs/APPS.md). Search by name or filter by category. Tap an app to open a compatible installed copy on the Flipper. Most have a link to Flipper Lab. You can also type **Open Clock** or **Launch Snake**. Close Flipper controls before launching an app. Dorsal does not download or install app binaries.
* **Settings** handles Bluetooth pairing, USB, provider setup and a five-part **Health check**. Starting a check while disconnected lets you choose the connection first. A check requested during another task runs when the Flipper is free if you stay on the page. **Clear pairing** disconnects and opens Android Bluetooth settings. Choose Forget there and on the Flipper. Chat history remains on this phone.

With a model provider configured, choose **Start model conversation** for streaming replies, with or without a Flipper. Model replies and tool results appear in the same locally saved chat. **Send to [provider]** sends up to four recent successful model turns from this open chat, never tool results or earlier device requests. Choose **Use Flipper tools** or the plus button for bounded device checks and utilities. The chat shows the app’s current operation while it runs. Opening another saved chat, starting a new chat, or changing provider settings resets the context sent to the model without deleting archived turns.

## Updating Dorsal

Use the in-app updater for future releases signed with the 0.7.7 key. Older installations cannot make this transition through the updater.

Open **Settings → On this phone → Updates**. Choose **Check for updates** to ask [thekozugroup/Dorsal](https://github.com/thekozugroup/Dorsal) for its latest stable GitHub release. If a newer APK is available, review the notes and tap **Download**. You can cancel a check or download. Dorsal makes no scheduled update requests. Checking and downloading use GitHub directly and never use your model provider or its API key.

Dorsal checks the file size, app identity, version and signing certificates. It verifies the SHA-256 checksum for every repository link and whenever GitHub supplies one for an attachment. If Android asks, allow installs from Dorsal, return and choose **Install**. Android opens its own confirmation screen. You can turn the permission off again afterward. See [release requirements](docs/UPDATES.md) for the accepted download formats.

## Tools

Once connected over USB or Bluetooth, you can run these 14 tasks from the hardware menu, phone menu or chat. Check results use the latest available responses. An unavailable field stays marked as unavailable.

| Device check | What you get |
| --- | --- |
| Device summary | Battery, storage, firmware, clock and link in one report |
| Battery | Charge, charging state, battery health and temperature when available |
| Storage | Free and total space on the SD card and internal storage |
| Firmware | Installed version, hardware model and build date when available |
| Clock | Date, time and difference from your phone’s local clock |
| Connection | Timed USB or Bluetooth round trip |
| Power details | Battery voltage, current and reported capacity |
| Hardware | Model, hardware target, board revision and firmware API |
| Device status | Screen lock and app loader status |
| Compatibility | Firmware family, RPC version and button support |

| Local command | What happens |
| --- | --- |
| Find my phone | Asks Android for three short vibrations. Notification and vibration settings apply. |
| Find my Flipper | Requests the Flipper’s built-in locator alert over the existing link. |
| Save report | Saves a small, newly named health report on the SD card. Anyone with the card can read this text file. |
| Sync the clock | Copies your phone’s local date and time to the Flipper and reads them back to verify. |

Enter a local command by itself. Explicit shortcut commands run immediately when selected. Other natural requests can propose one Flipper action; Dorsal shows what it will do and waits for **Approve** before running it. **Cancel**, edits, settings changes or a disconnect discard the proposal. To compare the two clocks without changing either one, ask “Does the clock match my phone?” Pinning is available for checks. The locator requires an active connection and cannot locate a device that is out of range. “Run a diagnostic runbook” performs the read-only checks on the phone.

## Question routing and data

**On device** is the default. It recognizes common English words and compound questions offline. For cloud routing, open **Settings → Assistant**, choose a provider, enter its key and tap **Save settings**. A model must support function calling. Availability, pricing and quotas depend on the provider.

Selecting a provider starts a draft. Until you save it, Chat and Forge keep using the saved assistant. A notice names the active provider while you have unsaved changes. **Discard** restores the saved profile. The demo always uses the phone.

| Provider | Configuration |
| --- | --- |
| OpenRouter | OpenRouter API key and model ID. Default is `openai/gpt-4.1-mini`. OpenRouter can forward the request to another model host. |
| ChatGPT | OpenAI API key. Default is `gpt-4.1-mini`. [API billing is separate from ChatGPT subscriptions](https://help.openai.com/en/articles/9039756-managing-billing-for-chatgpt-and-the-api-platform). |
| Custom | Server URL, exact model ID and optional API key. Local model paths and names with spaces work. Dorsal shows the final address before you save. |
| DeepSeek | DeepSeek API key. Default is `deepseek-flash`. |

### Find models on a custom server

**Using Tailscale?** Connect Tailscale on the phone, then paste the working HTTPS or tailnet HTTP address (for example, `http://studio-box/v1`) into **Settings → Custom**. A base ending in `/v1`, the model list at `/v1/models` and the full `/v1/chat/completions` endpoint all work. Tap **Next** for automatic discovery or **Refresh models** to retry. If the server has no list, enter the exact **Model ID** and tap **Save** at the top. See [private servers](docs/PRIVATE_SERVERS.md) for MagicDNS, TLS and how to verify a certificate.

In **Settings → Custom**, enter the API endpoint and tap **Next**. If the server needs a key, enter it and tap **Done**. Done closes the keyboard. Once editing finishes, Dorsal requests the server’s `models` list. Choose **Browse models**, search locally and select a model. If you already know the exact ID, typing in **Model ID** cancels a pending automatic lookup. Model listings can include models that do not support tool calls. Use **Refresh models** to fetch a new list. Dorsal skips discovery in the demo. Listing models does not send chat messages.

A key belongs only in the API key field. If Dorsal finds the same key in the endpoint or model ID, it waits for you to remove that copy before saving settings or requesting models. Dorsal checks a new key after you finish typing so a partial key like `s` does not flag `https`.

For example, `https://example.org/gateway/v1/responses` and `https://example.org/gateway/v1/chat/completions` both use `GET https://example.org/gateway/v1/models`. If the gateway omits this route, enter the model ID yourself. Editing the address clears the old results. A trailing slash keeps your key if the validated destination stays the same. A different or invalid address clears the key field and shows a reminder.

Dorsal reads up to 1 MiB of model metadata and shows the first 2,048 unique, usable IDs in server order. Searches ignore case and work with non-English names. Search terms stay on your phone. Typing during a manual refresh keeps that request running and preserves the ID you entered.

**Custom** supports the [Chat Completions](https://platform.openai.com/docs/api-reference/chat/create) and [Responses](https://platform.openai.com/docs/api-reference/responses/create) formats. An origin such as `https://example.org` gets `/v1/chat/completions`. A base such as `https://example.org/gateway/v1` gets `/chat/completions`. For an exact endpoint, include the full path ending in `/chat/completions` or `/responses`.

Prefer HTTPS. HTTP is available over a trusted Tailscale VPN or on this phone. For example, `http://localhost:11434/v1` uses `127.0.0.1` directly. Custom keys use Bearer authentication, with an `api-key` header for Azure OpenAI hosts ending in `.openai.azure.com`. Dorsal keeps the optional `api-version` query parameter during model discovery. An Azure deployment URL uses the resource’s `/openai/models` list. If your deployment has a different name, enter it manually. Discovery accepts a single redirect from `/models` to `/models/` on the same server with the same query. Other redirects, URL credentials, arbitrary query parameters or headers, and streaming-only servers are unsupported.

For device questions in cloud mode Dorsal sends the current question with routing instructions, ten check definitions and model settings in one request. If a small model returns just one of two explicitly requested checks, the phone can add the missing reading. If the model selects nothing, the phone can recognize a single direct reading, such as the installed firmware version or the response time over USB. The phone validates the whole reply before completing a plan, executes the checks in sequence and formats results locally. It can fall back to offline routing on provider errors. Forge prompts use one separate blueprint function. Natural action requests use a separate utility-only toolset that can propose one action for approval, never execute it. Menu choices, manual templates, app launches, explicit local commands and pinned checks run directly on the phone.

Device readings, pairing PINs, device IDs and earlier Flipper tool messages stay out of provider requests. In Flipper tools, **check again** repeats the last read-only check on this connection without calling a model. Dorsal requests `store: false` for OpenAI and Responses model chats; this does not override a provider’s own logging or retention policies. Avoid typing secrets into chat. The app saves one provider key, encrypted using Android Keystore. Saving **On device** removes the stored key. Model names and endpoints are stored as plain preferences. Saved check pins store task IDs only. Unsaved provider edits survive rotation in memory.

The phone stores up to 100 real chats with up to 200 turns each in a private SQLite database excluded from Android backups. The database uses the app sandbox and has no separate encryption layer. Device chats include the device name and an installation-specific token for matching the same device. Demo conversations are temporary. Version 0.3.0 held conversations only in memory and has no chat archive to import.

Dorsal uses dedicated requests for the listed functions. The upstream command pipeline is outside this build. Forge can create and upload BadUSB script files to `/ext/badusb`, but Dorsal never runs or injects them. Unrestricted command execution, credential emulation, BadUSB execution, arbitrary radio operations, general file management, voice and glasses integration remain outside this build.

## Build and test

Use JDK 17, Android SDK platform 35 and build tools 35.0.0. Open this directory directly in Android Studio or run the following here. Gradle downloads dependencies on the first run.

```sh
./gradlew :app:testDorsalDebugUnitTest :app:lintDorsalDebug :app:lintClassicDebug
./gradlew :app:assembleDorsalDebug :app:assembleClassicDebug
```

Debug builds use your local Android debug key. The release tasks `:app:assembleDorsalRelease` and `:app:assembleClassicRelease` run R8 and produce unsigned APKs under `app/build/outputs/apk`. Sign releases with your own key outside the repository. Android updates require the same signing key and app ID. An APK signed with another key requires uninstalling the previous version first, which deletes local data.

UI tests use Robolectric with native Skia. Android 15 covers the primary journeys. Android 8.0 and 11 exercise Bluetooth permission recovery and initial navigation. PNGs go to `app/build/renders`. Robolectric normally resolves its Android test image from Maven. For offline use, set `ROBOLECTRIC_JARS` to a directory containing these [Robolectric images](https://repo.maven.apache.org/maven2/org/robolectric/android-all-instrumented/).

* `android-all-instrumented-8.0.0_r4-robolectric-r1-i7.jar`
* `android-all-instrumented-11-robolectric-6757853-i7.jar`
* `android-all-instrumented-15-robolectric-12650502-i7.jar`

To reproduce the tab preview, set `DORSAL_TAB_FRAMES=1` and run `./gradlew :app:testDorsalDebugUnitTest --tests dev.dorsal.LightRenderTest --rerun-tasks`. The `app/build/renders/motion/tabs` directory receives a 200-frame tour with a 32 ms step. It shows how pages and selected icons move. Frame times in this preview are simulated.

See [QA](QA.md) for review scores and limits and [tools](tools/README.md) for test summaries and Android frame measurements. [Notice](NOTICE.md) identifies the upstream sources and [license](LICENSE).
