# B2500 Evidence

An unofficial Android fork of [tomquist/hmjs](https://github.com/tomquist/hmjs)
for documenting possible Marstek B2500 battery faults and sending useful
evidence to support.

> [!WARNING]
> **Use at your own risk.** This project is not affiliated with or supported by
> Marstek. Some inherited HMJS controls can change device settings. Keep a
> known-good copy of important settings, verify changes on the battery, and do
> not use this app for unattended or safety-critical operation.

## Install on Android

1. On your phone, open the
   [latest release](https://github.com/Grottenolm85/hmjs/releases/latest).
2. Download the `.apk` file under **Assets**.
3. Open it from your browser or file manager.
4. If requested, allow installation from that app.
5. Open **B2500 Evidence** and grant nearby-device/Bluetooth permission.

Android may show an unknown-app warning because this is an independently signed
GitHub debug build, not a Google Play release. Install only from the release
link above. The APK does not update automatically.

## Why this fork exists

The original HMJS project provides the protocol library and browser interface.
See its [README](https://github.com/tomquist/hmjs#readme) for the supported
Marstek families, protocol details, library API, browser demo, and emulator.

This fork adds Android-specific tools:

- Native Bluetooth Low Energy support in Android's WebView
- Continuous device scanning with live signal strength
- Custom battery names remembered by Bluetooth MAC address
- One-minute diagnostic recording of:
  - Input power
  - Stored energy
  - State of charge
  - Individual cell voltages
- Local recording history that survives app restarts
- JSON export through Android's email/share menu
- An in-app **Share debug log** action for connection and scanning problems
- No startup advisory dialog

## Record evidence for support

1. Scan for the battery and select it.
2. Enter a useful custom name if desired.
3. Open **Diagnostics**.
4. Select **Start recording**.
5. Keep the app open and the battery nearby. The screen stays awake while
   recording.
6. After reproducing the fault or collecting several hours of data, select
   **Stop**.
7. Select **Export / share JSON** and email the generated file to support or
   save it to cloud storage.

Previously recorded sessions remain available from **Diagnostics** even when
the battery is not currently connected. Select the saved battery name to view,
export, or clear its recordings.

If the battery cannot connect, use **Share debug log** from the connection
panel and include that text file with the support case.

## Analyze exported cell data on a computer

The Python helper in `scripts/analyze_cell_data.py` plots the exported JSON and
calculates cell spread, persistent low/high cells, and provisional voltage
versus SOC slopes. It expects loaded terminal measurements and labels any
LiFePO4 curve as an assumption until a measured 10–100% calibration is supplied.

```powershell
python -m venv .venv-cell-analysis
.\.venv-cell-analysis\Scripts\pip install -r scripts\requirements-cell-analysis.txt
.\.venv-cell-analysis\Scripts\python scripts\analyze_cell_data.py Celldata
```

Outputs are written to `Celldata/analysis`: a PNG chart, CSV, and detailed JSON
diagnostics. Once a measured curve is available, save points in this form and
pass it with `--calibration`:

```json
{
  "points": [
    {"socPercent": 10, "voltageV": 3.25},
    {"socPercent": 100, "voltageV": 3.45}
  ]
}
```

## Build from source

Requirements: Node.js, JDK 17–24, and Android SDK Platform 37.

```bash
npm install
npm run build:android
./gradlew assembleDebug
```

On Windows, the combined command is:

```powershell
npm run build:android:apk
```

The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## License and upstream

This fork retains HMJS's MIT license. For protocol support, architecture, and
development beyond the Android diagnostic features, use the upstream project:
[tomquist/hmjs](https://github.com/tomquist/hmjs).
