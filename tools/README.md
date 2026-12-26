# Dorsal QA tools

These helpers use Python 3.8+ and its standard library. Run the commands in the directory that contains `gradlew`. This is the root of the standalone project or `mobile/` in the fork.

## Offline release check

Put Android SDK Build Tools 35 or newer on `PATH`. Choose a previous signed APK you already trust and the candidate for the [release](../docs/UPDATES.md).

```sh
python3 -B tools/check_release.py --previous /path/to/Dorsal-0.7.5.apk /path/to/Dorsal-0.7.6.apk
python3 -B tools/test_check_release.py
```

The check uses `apksigner`, `zipalign` and `aapt` locally. It checks signature validity, matching signer sets, alignment, the non-debuggable `dev.dorsal` package, the 128 MiB limit, stable versions, increasing version name and code, and the candidate filename. It prints the expected tag, GitHub asset URL, size and SHA-256. It never signs, uploads or contacts GitHub. Verify the upgrade on Android separately.

For a repository-hosted APK, add `--download-commit` followed by the full commit ID from the checkout that contains the APK. The tool prints the exact link and metadata comment for the GitHub release notes. Check that the public download matches your signed file before you publish. See [release instructions](../docs/UPDATES.md).

## Scripted test pass rates

```sh
python3 -B tools/qa_summary.py
python3 -B tools/test_qa_summary.py
```

The first command reads existing Gradle JUnit XML from `app/build/test-results/testDorsalDebugUnitTest/`. Use `--results PATH` to inspect another saved directory. It runs no tasks. Use XML from the same checkout and a single full run. A filtered test run can replace older reports, and XML alone cannot prove source freshness.

Each group counts passing cases against **all cases required by its source suites**, including individual Robolectric SDK variants. The inventory covers the shared, debug, Dorsal and Dorsal debug test sources. The parser expects one JUnit class per matching filename and the project's `@Test` and `@Config(sdk = [...])` conventions. Assign each new suite once in `GROUPS` in `qa_summary.py`. The groups cover design, user journeys, supported features, Bluetooth, USB and performance engineering. USB permission, serial transport and session tests count toward USB. Cable setup screens count toward UX.

Missing or filtered cases, duplicates, empty suites, skipped cases, errors, failures and malformed or unexpected results mark the report **INCOMPLETE** and return exit status 1. The second command tests these checks with synthetic data.

**A 100% group means every required scripted case passed.** This measures the executed test inventory. It cannot establish field quality, product completeness, code coverage or phone performance. `LocalTimingTest` checks correctness and records host JVM smoke timings only. It enforces no phone speed target.

## Trying a local tool-calling model

The optional model probe uses Dorsal’s actual model discovery, request builder and response parser on the host JVM. It never connects to a Flipper. The regular unit tests use local fixtures for the model API.

Use an already running local server that exposes `/v1/models`, `/v1/chat/completions` and `/v1/responses`. It must accept keyless requests at `127.0.0.1`. Select a port explicitly. If the model list contains several IDs, pass one using `-PdorsalModel=ID`.

```sh
./gradlew :app:probeLocalModel -PdorsalPort=8415
```

The probe sends fixed example questions and an editable remote request to both API routes. It checks the returned tool names and requested buttons before the phone can complete a partial answer. It never sends real history, readings or keys, saves a blueprint or runs the selected device tasks. Use a local inference server you control. A forwarding gateway may bill for up to 32 inference requests.

The first 15 checks cover model discovery, common device questions, a compound request and Forge. A second set of 18 covers USB, other readings, alternative wording and a greeting. A mismatch prints the affected question and fails the task. This separate result depends on the model, inference settings, API support and host speed. The regular app can still recognize many tasks offline.

## Android frame timing

Use Android platform tools with a previously authorized device. Replace `SERIAL` with the selected device's ADB serial.

```sh
python3 tools/frame_stats.py --serial SERIAL
python3 tools/frame_stats.py --serial SERIAL --fresh --samples 10 --interval 1
```

The first command summarizes Android's current rolling frame buffer. The second takes a baseline, then samples ten times with one second between requests. Keep Dorsal visible and repeat one activity during that interval, such as scrolling a saved chat. Repeat the same activity on each device. A busy display can overwrite older rows between captures.

The helper only requests `adb -s SERIAL shell dumpsys gfxinfo dev.dorsal framestats`. It never resets counters, launches the app or saves raw dumps. It prints aggregate timings and the last eligible frame duration. Exit status 1 means no eligible frames and 2 indicates an argument or capture error.

Android 8–15 tables vary by release and vendor. The parser looks up columns by name, skips flagged or unfinished rows and counts each pair of intended vsync and completion timestamps once. Durations are the difference in milliseconds. Percentiles use nearest rank. Missed deadlines count completions after a valid per-frame `FrameDeadline`, using only frames with that field in the denominator. Older releases can report timings without deadlines.

These observations cover app rendering. USB and Bluetooth latency, physical input latency and battery costs require separate measurements. **Software emulator timings cannot establish performance on a real phone.**

Run the synthetic tests without a device or ADB.

```sh
python3 -B tools/test_frame_stats.py
```
