# Momentum firmware

Dorsal targets [Momentum mntm-012](https://github.com/Next-Flip/Momentum-Firmware/releases/tag/mntm-012), commit [e1784e74](https://github.com/Next-Flip/Momentum-Firmware/tree/e1784e7418d8b074e971983ceb6fef0f37e52ae4), and its [Next-Flip protobuf submodule](https://github.com/Next-Flip/flipperzero-protobuf/tree/ea4f185f5eaa265955c520eae2832887ee6aa5e4) at RPC 0.25. Compatibility was checked against source and synthetic protocol fixtures. This build still needs a physical Momentum device test.

## Connecting

For a wired connection, use [USB setup](USB.md). Keep the Flipper’s standard serial interface available and the device unlocked. Bluetooth pairing is optional when using a cable.

For Bluetooth, follow these steps.

1. Unlock your Flipper. Enable Bluetooth in its settings and close other connected Flipper clients. Leave the Flipper on its regular home screen.
2. Start discovery in Dorsal. Look for the custom name you chose in Momentum. Dorsal also recognizes the advertised service when the name has no Flipper prefix. A previously paired, renamed device may appear only while advertising.
3. Match the PIN shown on your Flipper in Android. Once connected, run the Firmware check. Tagged builds show **Momentum mntm-012**. A generic branch such as `dev` alone cannot establish firmware identity.
4. Start Flipper controls and test Up, Down, OK and Back. Input forwarding requires RPC 0.22 or newer and a free virtual display. Close an existing remote display session before trying again.

## What was checked

| Area | Compatibility evidence |
| --- | --- |
| Discovery | [Serial profile](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/ble_glue/profiles/serial_profile.c#L50-L81) advertises 0x3080 combined with the hardware color. The [device name](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/furi_hal/furi_hal_version.c#L102-L115) can be customized. |
| Transport | [Serial UUIDs](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/ble_glue/services/serial_service_uuid.inc) and [properties](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/ble_glue/services/serial_service.c#L24-L52) match Dorsal’s acknowledged writes, received indications and flow notifications. The [credit value](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/ble_glue/services/serial_service.c#L184-L208) is big endian and replenishes when exhausted. |
| Identification | [Software revision](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/ble_glue/services/dev_info_service.c#L104-L113) includes the branch. The [version generator](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/scripts/version.py#L29-L44) supplies a release tag or `mntm-dev`. The [device info response](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/furi_hal/furi_hal_info.c#L153-L194) supplies `firmware_origin_fork` and `firmware_version`. Dorsal discards the Git origin URL and device identifiers. |
| Readings | [Power fields](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/targets/f7/furi_hal/furi_hal_power.c#L528-L580) use percent, mV, mA, °C and mAh. The [RPC schema](https://github.com/Next-Flip/flipperzero-protobuf/blob/ea4f185f5eaa265955c520eae2832887ee6aa5e4/flipper.proto#L68-L85) agrees on version, device info, power, date, locator, ping and storage message tags. |
| Display | [Momentum’s renderer](https://github.com/Next-Flip/Momentum-Firmware/blob/e1784e7418d8b074e971983ceb6fef0f37e52ae4/applications/services/rpc/rpc_gui.c#L303-L390) accepts a full 1,024-byte XBM frame and forwards keys with command ID zero when requested. The [input schema](https://github.com/Next-Flip/flipperzero-protobuf/blob/ea4f185f5eaa265955c520eae2832887ee6aa5e4/gui.proto) distinguishes short presses from press, release and repeat events. |

## Regression coverage

`MomentumTest` uses length-prefixed PB.Main examples independently encoded with protoc 24.4 from the pinned schema. Tests cover version negotiation, fragmented property packets, identity filtering, menu startup and a single logical action per short press. `MomentumDiscoveryTest` feeds Android 15 simulated advertisements with a custom name and four service variants plus an unrelated control. Firmware recognition is descriptive. The live RPC version determines whether to offer physical controls.

For hardware acceptance, pair a renamed mntm-012 device, compare the displayed build and battery values with the device, confirm a pin runs once per OK press, and exercise Back, loss of range and reconnect. Record the phone model and firmware tag. Modified or newer builds can behave differently.
