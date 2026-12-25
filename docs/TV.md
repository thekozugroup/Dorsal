# TV remotes in Forge

Choose your TV brand and the buttons you use. A prompt such as **Make an LG TV remote with volume and mute** starts a three-button layout. Review the buttons, then name the file. The Flipper’s Infrared app reads saved remotes from `/ext/infrared/`. Sending a file to your Flipper leaves the TV unchanged. Use the Flipper’s buttons with your own TV.

## Supported profiles

Each preset represents one documented remote. Some models from the same brand use different protocols or require Bluetooth. Check the model before relying on the preset.

| Preset | Reference model | All six buttons |
| --- | --- | ---: |
| Samsung | [AA59-00443A](https://github.com/Lucaslhm/Flipper-IRDB/blob/677dcea60a8bcfb4071062bbb6bf518768505628/TVs/Samsung/Samsung_AA59-00443A.ir#L28-L62) | 576 bytes |
| LG | [32LF650V, AKB74455403 remote](https://github.com/Lucaslhm/Flipper-IRDB/blob/677dcea60a8bcfb4071062bbb6bf518768505628/TVs/LG/LG_32LF650V.ir#L7-L149) | 540 bytes |
| Sony | [Bravia KDL-46W905A, RMF-ED003 remote](https://github.com/Lucaslhm/Flipper-IRDB/blob/677dcea60a8bcfb4071062bbb6bf518768505628/TVs/Sony/Sony_Bravia_KDL-46W905A.ir#L6-L40) | 546 bytes |

The reference data comes from [Flipper-IRDB under CC0 1.0](https://github.com/Lucaslhm/Flipper-IRDB/blob/677dcea60a8bcfb4071062bbb6bf518768505628/LICENSE). Dorsal includes the ordinary power, volume, mute and channel buttons. The editor determines which buttons appear and their order. Each profile supplies the corresponding protocol and button values.

## Verification

The output uses the version 1 parsed remote format. The [stock loader](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/applications/main/infrared/infrared_remote.c#L403-L451) and [Momentum loader](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/applications/main/infrared/infrared_remote.c#L403-L451) check the file header and enumerate button names. The [stock parser](https://github.com/flipperdevices/flipperzero-firmware/blob/17eb22ca34c9d2e31964431523ceb989e8a7322b/lib/infrared/signal/infrared_signal.c#L168-L199) and [Momentum parser](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/lib/infrared/signal/infrared_signal.c#L168-L199) read a named protocol and two four-byte fields.

`TvRemotesTest` checks the 18 reference records and every nonempty button subset across all three profiles. It also covers selection order, duplicate labels and unknown or malformed input. Physical acceptance still requires opening the file on the Flipper and checking the selected buttons against a compatible TV.
