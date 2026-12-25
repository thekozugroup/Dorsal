# Installed Flipper apps

Choose an app or type **Open Clock** or **Launch Snake** in chat. Dorsal checks for the installed app on the connected Flipper’s SD card and asks the Flipper to open it. Finish using the app with the Flipper’s own buttons. Close an open app before starting another.

The table uses paths relative to `/ext/apps/`. Each path ends in `.fap`. Alternate paths cover apps bundled by stock firmware or Momentum. Your device may have only some of these apps. If a path is missing, the linked Flipper Lab page identifies the catalog entry. Check compatibility with your firmware before installing apps.

| Chat title and Lab link | Primary path | Alternate path |
| --- | --- | --- |
| [Snake](https://lab.flipper.net/apps/snake20) | `Games/snake20.fap` | `Games/snake_game.fap` |
| [Flappy Bird](https://lab.flipper.net/apps/flappy_bird) | `Games/flappy_bird.fap` | |
| [Tetris](https://lab.flipper.net/apps/tetris) | `Games/tetris.fap` | |
| [DOOM](https://lab.flipper.net/apps/doom) | `Games/doom.fap` | |
| [Barcode Generator](https://lab.flipper.net/apps/barcode_app) | `Tools/barcode_app.fap` | |
| [QR Code](https://lab.flipper.net/apps/qrcode) | `Tools/qrcode.fap` | |
| [GPS](https://lab.flipper.net/apps/gps_nmea) | `GPIO/gps_nmea.fap` | `GPIO/GPS/gps_nmea.fap` |
| [Signal Generator](https://lab.flipper.net/apps/signal_generator) | `GPIO/signal_generator.fap` | |
| [Music Player](https://lab.flipper.net/apps/music_player) | `Media/music_player.fap` | |
| [Video Player](https://lab.flipper.net/apps/video_player) | `Media/video_player.fap` | |
| IR Remote | `Infrared/ir_remote.fap` | `Infrared/infrared.fap` |
| [IR Scope](https://lab.flipper.net/apps/ir_scope) | `Infrared/ir_scope.fap` | |
| [Spectrum Analyzer](https://lab.flipper.net/apps/spectrum_analyzer) | `Sub-GHz/spectrum_analyzer.fap` | |
| [Weather Station](https://lab.flipper.net/apps/weather_station) | `Sub-GHz/weather_station.fap` | |
| [Clock](https://lab.flipper.net/apps/clock) | `Tools/clock.fap` | `Tools/nightstand.fap` |
| [Dice](https://lab.flipper.net/apps/dice_app) | `Games/dice_app.fap` | `Games/multi_dice.fap` |

IR Remote and the bundled Infrared app have no verified direct Lab alias. QR Code displays saved codes. GPS requires a compatible external module. The media shortcuts send only the app name. Dorsal does not select or transfer any media.

## Verification

* Official Flipper [catalog manifests](https://github.com/flipperdevices/flipper-application-catalog/tree/68fdc9559e591d6e0c5dcce639087e32a01379d9/applications) and public catalog metadata confirmed the 15 linked aliases and categories. The [official Android app](https://github.com/flipperdevices/Flipper-Android-App/blob/fe6f0fe655aaf98b631653370e8ac66fcb03ea01/components/faphub/installation/button/impl/src/main/java/com/flipperdevices/faphub/installation/button/impl/helper/OpenFapHelper.kt) constructs the same installation paths.
* The [Momentum app manifests](https://github.com/Next-Flip/Momentum-Apps/tree/85b0cdb4e7dec08d16db6ceea3ec3fc5078bedb4) specify category and app ID. Its [build script](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/scripts/fbt_tools/fbt_extapps.py#L174-L211) uses those two values to form each path. The stock [Snake Game](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/system/snake_game/application.fam) and [Infrared](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/main/infrared/application.fam) use their own bundled IDs.
* A launch uses a storage metadata query followed by at most one app start request with no arguments. An app must be a nonempty file in one of the listed locations. Dorsal does not verify the contents or provenance of an installed file. A firmware acknowledgement confirms the launch request was accepted. It cannot verify the app’s rendered state or ongoing behavior.
* `CatalogTest` checks the fixed paths, explicit local command matching, metadata validation, alternate lookup, busy status and interrupted requests with protocol fixtures. Live launches require hardware testing on each firmware and SD card configuration.
