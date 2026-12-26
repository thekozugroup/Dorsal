# Dorsal interaction review

The first useful result depends on why someone opens Dorsal. A returning owner may only need yesterday’s storage reading. Someone holding a Flipper wants to choose a task and see its result without picking up the phone again.

This review applies Code with Beto’s [mobile UI](https://github.com/code-with-beto/skills/tree/246e0c74d8e5752987cf84f3f54b7c92a40f2218/plugins/code-with-beto/skills/cwb-mobile-ui), [onboarding](https://github.com/code-with-beto/skills/tree/246e0c74d8e5752987cf84f3f54b7c92a40f2218/plugins/code-with-beto/skills/cwb-onboarding) and [app icon](https://github.com/code-with-beto/skills/tree/246e0c74d8e5752987cf84f3f54b7c92a40f2218/plugins/code-with-beto/skills/app-icon) guidance. [QA](../QA.md) records release verification separately.

## Dorsal 0.7.6 interaction review

Two common starting points shaped this update. Someone pasting a working model URL wants to save it without losing their place. Someone editing a blueprint wants to connect a cable, check exactly what will be sent and get back to their draft. Both paths stay on the existing five pages.

| Intent | Change | Acceptance check |
| --- | --- | --- |
| Save a model I already know | **Save** stays in the heading while the form has changes. The address wraps and the form shows the normalized inference URL. | At 320 × 600 dp in dark mode, paste a model list URL, type an ID, refresh against an empty catalog and save without another scroll. Reopen Settings and confirm the endpoint and ID. |
| Find out why a private model server failed | The result identifies a lookup, connection, HTTPS, login, certificate or list problem. The next available action appears with it. | Cancel certificate review and check that the test server saw no HTTP request. Verify the fingerprint and confirm that only the requested catalog is fetched. |
| Use my full Tailscale machine name | A unique VPN search domain can supply a full-name suggestion. The name changes only on a tap. | Choose the suggested name and verify that the old API key and certificate do not follow it. |
| Connect without Bluetooth | A cable shortcut sits in Chat and Forge. Settings offers **Connect by USB** beside the pairing path. | Deny USB, retry and run Health check with Bluetooth permissions denied. Switch to Bluetooth after a USB failure. |
| Check the cable or several readings in one question | “USB round-trip time” measures a request and reply. Dorsal can fill in a missing reading from a clear two-part question. | Ask for firmware and board revision and check for one reading each. Try “Check firmware and skip the battery” with the provider offline. A transfer-speed question should produce no clock, power or latency reading. |
| Send my draft by cable | The editor offers Bluetooth and USB. The connection step preserves the work. Sending is separate and displays the verified path on success. | At 160% text size, find both actions above the dock. Unplug and confirm that the draft stays open and the previous device’s verification disappears. Reconnecting never repeats a write. |
| Review a pinned blueprint on the handheld | The physical menu’s OK hint changes from Run to Review when the file is selected. | Press OK to review the target, Back to return and OK twice to send. Check one write and the receipt. |
| Return to an open controls session | **View Flipper controls** remains available while a different blueprint is incomplete. | Open controls, switch to an empty QR draft and return to the same session. Confirm that ending controls leaves the blank draft unsendable. |

See [private servers](PRIVATE_SERVERS.md) and [USB setup](USB.md) for the matching recovery paths.

## Dorsal 0.7.5 interaction review

The background stays still while you navigate. Each page uses the same solid light or dark color. Translucent buttons and the five-icon dock use a uniform fill. Selected tabs keep their moving highlight. Rounded groups have 2 dp between rows and no divider strokes. The launcher and the NFC note preview also have solid backgrounds.

| Intent | What changed | What to verify |
| --- | --- | --- |
| Try the app with larger text | Compact layouts give the two setup actions priority over the device illustration. Brand names in the remote editor can wrap to a second row. | At 320 × 600 dp and double-size text, reach the demo and save a TV remote. |
| Use the phone in landscape | Search and page actions share a row in Apps and History. Wide, short windows show each app icon beside its name. | At 680 × 270 dp, open a result, narrow the list and return to the previous query. |
| Use split screen | Gutters shrink before the five 48 dp targets do. When the targets no longer fit, the dock scrolls. | Select Settings in a 240 dp window and return to Chat. Type a query after selecting a distant category. |
| Use a keyboard or screen reader | Keyboard focus can move through the five tabs. Only the latest active answer is a live region. | Activate a tab with Enter. Opening an archive must not announce earlier replies as new ones. |
| Use a local model | Custom accepts paths, spaces and Unicode model names. The form explains invalid fields even with no key. | Save a keyless model. Reload a normalized URL with a non-English gateway path. |
| Choose a model without knowing its ID | The server list appears after editing the address or key. Search runs on the phone. Typing a model ID remains available. | Pause mid-address and verify that there is no request. Finish editing and choose a result. A trailing slash on the same destination keeps the key. Switching gateways clears it and the list. |
| Finish setup on Android 8 | Done closes the keyboard and moves focus to the visible provider notice. The notice stays on screen when the model list changes and does not depend on Save being enabled. | On a Custom server, press Done without entering a model ID. The address field should stay unfocused and one lookup should run. |
| Correct an API key | A partial key matching the address or model ID no longer turns either field red. A match with the completed key blocks saving and discovery. Discovery waits for editing to finish. | Enter `studio/example` as the model. In the key field type `st`, backspace, then finish entering the key. Check that the model is still there and the server sees a single lookup. |
| Enter a known model ID | Typing a model ID cancels a pending automatic lookup. The Save button moves with the form when changing providers. | Enter an ID directly after tapping Next. Check that Refresh can still open the list without changing the ID. Switch to On device and verify the form collapses. |
| Search a large model catalog | Search runs in the background for more than 32 models. The current list stays in place while a new query runs. Only rows matching the latest search are selectable. | Search a 2,048-model list for a mixed-case Unicode name. Clear a search after scrolling and verify the first row returns. The server should see a single request. |
| Pause while configuring the assistant | Settings, Chat and Forge identify the saved destination while there are unsaved edits. Discard restores the saved provider. | Start with a saved server. Select On device without saving, switch to Chat and verify that the notice still identifies the server. Save and confirm the notice clears. |
| Use Android 8 | A separate canvas clip preserves the rounded ends of older Android list groups. | Compare the two outer corners with the smaller ones between neighboring options in Settings. Check a one-row group on Updates too. |
| Tell demo chats from saved chats | A filtered list of demo chats explains when they disappear. A mixed list also explains which conversations the phone keeps. | Search for a demo-only result, return to the full list and exit the demo. Real chats should remain available. |
| Upgrade from 0.7.4 or earlier | The [download link](../README.md) opens the signed APK for a one-time manual update. Earlier versions cannot discover the link in the release notes. | Open the APK with Dorsal still installed. Confirm the update in Android. Reopen a saved chat and blueprint, then check that Settings shows 0.7.5. |
| Install a later release | **Settings → Updates** shows the version, source, size and progress for either [download format](UPDATES.md). Installation needs a separate tap. | Try a release attachment and a link pinned to a commit. Verify cancellation, a missing release, a mismatched checksum, an invalid certificate and permission recovery. Recheck an unchanged download with a matching digest. |
| Move between pages | Pages slide a short distance and fade through a shared background. The dock selection follows the tap. Buttons retain their full hit areas. | Tap another tab before the first transition ends. Verify the correct page, highlighted icon and spoken selection. |
| Compare a past reading with another page | Chat restores the reading position when the newest turn is unchanged. | Scroll to the oldest of twelve answers. Visit Forge and return. Send a new question and check the new answer is visible. |
| Find an app outside the current filter | A search that matches an app in another category offers **Search all categories**. | Enter a title while a different category is selected. Widen the search and confirm that the title and results remain on screen. |
| Use the Flipper as the main screen | Instructions on the phone follow the selection, pages and file review. Only meaningful demo actions are enabled. | Run a task, read a result, repeat it and return to the menu. Review a pinned blueprint without sending it. |
| Check the device while another task runs | Health check waits for the task to finish. Leaving the page drops a queued request. | Stay on the page to see a new report. Repeat while leaving the page and check that no extra report is created. |
| Reduce motion | The background is static. Page transitions and the selected tab follow the Android animation scale. | Check that the empty space stays the same color while idle. Disable animations and verify that selecting a tab still changes the page. |

The [quality review](../QA.md) separates tests that ran from checks still requiring a physical phone, a Flipper or a live provider account.

## Previous review for Dorsal 0.5.0

The new middle button opens [Forge](FORGE.md). The dock keeps spoken labels, a filled selection and a 48 dp minimum target. List groups have 24 dp outside corners and 6 dp inside corners. Adjacent items have 2 dp of space. There are no divider strokes or outlines around the rows. Selected options have a checkmark and a tinted background. The compact dark-mode test measures the space between each device and provider row and checks all five tab targets.

| Intent | Revised path | Verification |
| --- | --- | --- |
| Check a Flipper | Open Settings, tap Health check, pair when needed | Five readings in demo and a path back to chat |
| Make a remote | Type a request in chat, review the chosen buttons and rename the file | LG power and mute saved, reopened and pinned |
| Share a link | Start in Forge without pairing, edit a QR card and export it | The rendered QR decodes to the edited link after rotation |
| Reuse a blueprint | Reopen the saved copy and pin it to the hardware menu | Two deliberate OK presses leave one result in phone chat |
| Change the provider | Edit Custom, rotate the phone and return to the form | The in-memory draft survives. Replacing the URL clears its key |

The visual review sampled 160 text and background combinations across the two themes. The lowest ratios were 5.20 to 1 in light mode and 6.32 to 1 in dark mode. Actual keyboard overlap, TalkBack, cutouts and device-specific contrast remain field checks.

| Design | First | Revised | User experience | First | Revised |
| --- | ---: | ---: | --- | ---: | ---: |
| Identity and launcher | 20 | 20 | First use and permission recovery | 19 | 19 |
| Hierarchy and spacing | 19 | 20 | Finding and resuming past work | 18 | 18 |
| Chat, health, LCD and Forge legibility | 20 | 20 | Tools, apps and Forge | 19 | 20 |
| Navigation and action cues | 19 | 20 | Choosing and editing a provider | 19 | 19 |
| Screen size, text scaling and keyboard | 17 | 17 | Operating a physical Flipper | 15 | 15 |
| **Total** | **95** | **97** | **Total** | **90** | **91** |

The second pass separated the save and export icons, doubled the gap above the dock to 8 dp and placed filename errors directly on the filename field. Long pasted messages can now be shortened one character at a time. The provider form survives rotation without putting secrets in Android saved state.

## Previous review for Dorsal 0.4.0

**Design 95/100 · User experience 91/100.** Each score sums five judgments worth 20 points each. The same criteria were applied before and after revision. Deductions reflect visible friction and missing evidence for the journeys below.

| Design | First | Revised | User experience | First | Revised |
| --- | ---: | ---: | --- | ---: | ---: |
| Identity and launcher | 20 | 20 | First use and permission recovery | 18 | 19 |
| Hierarchy and spacing | 19 | 19 | Finding and resuming past work | 17 | 18 |
| Chat, health report and LCD legibility | 19 | 20 | Finding tools and previewing apps | 18 | 20 |
| Navigation and action cues | 18 | 19 | Choosing and editing a provider | 17 | 19 |
| Screen size, text scaling and keyboard | 14 | 17 | Operating a physical Flipper | 15 | 15 |
| **Total** | **90** | **95** | **Total** | **85** | **91** |

The revised review covered 21 Android 15 app windows and the launcher sheet rendered with native Skia in Robolectric. Layouts included 390 × 844 dp, 320 × 600 dp at 1.4× text, 680 × 320 dp in landscape and 840 × 980 dp in dark mode. The first pass lacked a current landscape render. Find the generated images in `app/build/renders/`.

### What worked

- **Start a task.** Setup has one primary scan button. The permission screen offers Android settings, a retry and a return to setup. The demo shows how the Flipper’s selected task becomes a chat answer marked “From Flipper”.
- **Find an answer.** The archive shows a date and device name. The offline test found an earlier answer by its contents with Bluetooth off, opened the matching thread and returned to the results. A health check separates the five readings and offers **View chat**.
- **Explore without a device.** The Apps search has a visible empty state and a way to clear the query. Both the app detail dialog and a typed launch request produced an explicitly simulated response. The Tools screen describes the four immediate actions before execution.
- **Recognize Dorsal.** The dolphin appears in the launcher, header and reply bubbles. Its nose and tail fit all 36 rendered combinations of circle, square and squircle masks, 48, 96 and 192 px sizes, day and night, and two sample themed palettes. The dark chat keeps the question, reading and follow-up actions visually distinct.

**Contrast.** For each theme, the review compared body, detail and accent text with the base and four tab tints, body text with both chat bubbles and the primary label with its button. Adding the LCD brought the sample to 37 pairs. Using the [WCAG relative luminance calculation](https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum.html), the lowest ratio was 5.17 to 1 for `#006286` on `#E7DBFF`. The amber LCD preview reached 9.61 to 1. These checks use the source colors and exclude overlays, disabled controls and the physical display.

### What changed after the first pass

| Priority | Friction | Result of the second review |
| --- | --- | --- |
| High | The compact setup hid **Try a demo** below the fold. The controls banner crowded the latest question. | Both setup choices fit in `compact.png`. The complete sample prompt and answer fit above the composer in `compact-chat.png` and `landscape-chat.png`. |
| High | The title “How much space is left?” appeared directly above a later battery reading. | The multi-turn preview now says “Latest” in `chats.png`. Searching by storage value opened the matching answer without rerunning a check. |
| Medium | An archived thread instructed the reader to connect a named Flipper without offering a path. | `saved-chat.png` now shows a **Connect Flipper Echo** button. The round trip still needs a paired device. |
| Medium | Immediate checks and **All tools** shared a chevron. | `home.png` and `tools.png` now agree on the play symbol for checks. **All tools** retains a chevron. Distinct pictograms make the app grid easier to scan. |
| Medium | A retained test preference affected the first provider-switch check. | Fresh settings show **On device**. All four provider journey tests passed, including custom URL validation, key clearing after an endpoint edit and reopening saved keyless settings. |

**History retest.** Robolectric gave the activity and its view model different application data directories between tests. After the fixture seeded the same directory the view model reads, both archive tests passed in isolation. The demo test restored a draft in the correct thread and confirmed that leaving the demo removed temporary messages while preserving saved chats. The [release review](../QA.md) tracks the full test suite.

### Remaining checks

The custom provider save button sits close to the dock at the captured scroll position. Test it with a live keyboard and add bottom spacing if tapping feels crowded. Verify that a first-time user can identify the icon-only tabs and that TalkBack announces them correctly.

The physical controls score is provisional. The phone preview shows selection, button hints and results. Device pairing, Momentum behavior, locked-phone operation and reconnects still need hardware verification.

## Journeys to repeat on hardware

| Intent | Path and acceptance check |
| --- | --- |
| Get a first answer | Deny Bluetooth permission, then choose **Back to setup → Try a demo → Check my Flipper**. Return to setup, scan, select a device and complete pairing. Verify the next reading comes from that device. |
| Read or remove a saved answer | Start two chats with the same question on different devices. Restart offline, locate the right thread by device or message, then return to the search. Check that the draft survives, **New chat** preserves older turns and deletion requires confirmation. |
| Use Momentum from the Flipper | Compare the reported firmware with device settings. Open **Flipper controls**, select a check and press OK while the phone is locked. Expect one result on both screens. Back should return to the menu and Back again should end the session. Interrupt the link mid-check and verify reconnection leaves the task idle. |
| Use large text and TalkBack | Check focus order, spoken action names and touch targets of at least 48 dp. Rotate during a draft and confirm that the keyboard leaves the draft and Send visible. |
