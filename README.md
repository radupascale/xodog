# Xodog

Minimal, 100% offline, battery-friendly Android Bluetooth controller for the **Godox FH50Bi** LED light.

## Features
- **Power On / Off** directly over Bluetooth SIG Mesh (Telink vendor opcode `0x0211F0` + CRC-8/MAXIM).
- **DIM (0–100%)** and **CCT (2800K–6500K)** tactile rotary knobs with fine step buttons and 100 ms command throttling.
- **Local Presets** stored on-device with DataStore.
- **Zero spyware & zero background battery drain:**
  - Requests only `BLUETOOTH_SCAN` (`neverForLocation`) and `BLUETOOTH_CONNECT`.
  - No `INTERNET`, location, camera, mic, `WAKE_LOCK`, `FOREGROUND_SERVICE`, or boot permissions.
  - Connects only while in the foreground and immediately disconnects GATT on `ON_STOP`.

## Pairing
1. Turn on your Godox FH50Bi and reset Bluetooth on the light until the BT icon blinks.
2. Open Xodog → **Pair / Setup** → **Scan for Unpaired Light** → tap your FH50Bi.

## Building
```bash
gradle :app:testDebugUnitTest :app:assembleDebug
```
