# HMJS

A TypeScript library for communicating with Marstek (Hame) devices via Bluetooth Low Energy (BLE): the B2500, the Venus family, the Venus E Mini, the Jupiter family and the CT002/CT003 meters.

**👉 [Try the live demo](https://tomquist.github.io/hmjs/)** — connect to your Marstek battery straight from the browser, no install or account needed (requires a Web Bluetooth capable browser).

<!-- marstek-family:start -->
**🔋 The Marstek ecosystem.** This repo is part of a family of open-source tools for Marstek batteries (B2500, Venus, Jupiter, …):

| Project | What it does |
|---|---|
| [hm2mqtt](https://github.com/tomquist/hm2mqtt) | Brings your battery into your smart home, turning its raw data into readable sensors and controls (e.g. in Home Assistant) |
| [hame-relay](https://github.com/tomquist/hame-relay) | Connects the official Marstek cloud/app and your local smart home so both work together, forwarding data whichever way your battery is set up |
| [marsrelay](https://github.com/tomquist/marsrelay) | Runs your battery completely offline, with no internet or Marstek cloud, while still sending all its data to your smart home |
| [AstraMeter](https://github.com/tomquist/astrameter) | Tells your battery your live grid usage (read from your existing meter) so it charges and discharges to avoid buying or selling power |
| **hmjs** (this repo) | Sets up and configures Marstek batteries and meters over Bluetooth, right from your web browser, with no app or account needed |
| [esphome-b2500](https://github.com/tomquist/esphome-b2500) | Continuously monitors and controls a B2500 over Bluetooth using a small ESP32 board |
| [marsemu](https://github.com/tomquist/marsemu) | Runs the real firmware of Marstek batteries and meters on your computer, so you can try your smart home setup without touching a real device |
<!-- marstek-family:end -->

## Overview

HMJS provides a simple interface for connecting to and monitoring Hame battery management systems through the Web Bluetooth API. The library includes device information retrieval, real-time monitoring, and configuration capabilities.

## Project Structure

- **`@tomquist/hmjs-protocol`** - Core protocol implementation for HM device communication
- **`@tomquist/hmjs-ble`** - BLE transport layer using Web Bluetooth API  
- **`demo`** - React web application demonstrating library usage

## Quick Start

### Installation

This project uses GitHub Packages for distribution. To install the published packages:

```bash
# One-time setup: Configure npm to use GitHub Packages for @tomquist scope
echo "@tomquist:registry=https://npm.pkg.github.com" >> ~/.npmrc

# Install the packages
npm install @tomquist/hmjs-ble
```

For development:

```bash
# Clone and install dependencies
git clone https://github.com/yourusername/hmjs.git
cd hmjs
npm install
```

### Running the Demo

The demo is deployed to GitHub Pages at **<https://tomquist.github.io/hmjs/>** — open it in Chrome, Edge or Opera to use it without building anything.

To run it locally:

```bash
npm start
```

Open your browser to the provided URL and use the demo interface to:
- Scan and connect to HM devices
- View device information and real-time data
- Monitor cell voltages and temperatures
- Read and edit the manual-mode timer schedule
- Configure device settings

## Android app

> [!WARNING]
> This is an unofficial, experimental community build and is not affiliated
> with or supported by Marstek. It can read, and through some existing controls
> also change, device settings. Install and use it at your own risk. Keep a
> known-good copy of important device settings, and do not use it for
> unattended or safety-critical operation.

The repository includes a native Android shell. It reuses the React interface
and protocol implementation, while a Kotlin bridge supplies the Web Bluetooth
operations that Android's WebView does not provide itself. Device discovery
uses Android's native BLE picker and the app requests the required runtime
Bluetooth/location permissions.

Build the APK on Windows:

```powershell
npm install
npm run build:android:apk
```

On macOS/Linux, build the web assets and then use the Gradle wrapper:

```bash
npm install
npm run build:android
./gradlew assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
Android Studio can also open the repository root directly after
`npm run build:android` has generated the packaged web assets.

### Download a ready-built APK

Non-technical users can download the latest debug APK from the
[GitHub Releases page](https://github.com/Grottenolm85/hmjs/releases/latest).
On Android, open the `.apk` file and allow installation from that browser or
file manager if prompted. Since this is a GitHub-hosted debug build, Android
may display an “unknown app” warning; only install the file from the HMJS
release page. The APK is not distributed through Google Play and does not
receive automatic updates.

To investigate a crash, connect a USB-debuggable phone or start an emulator,
then run:

```bash
adb logcat -c
adb logcat -v threadtime HMJS:V AndroidRuntime:E chromium:E *:S
```

Launch HMJS after starting that command. Native Java/Kotlin crashes include the
`FATAL EXCEPTION` stack trace, and WebView JavaScript, console, and resource
errors are logged with the `HMJS` tag. To save the output for later:

```bash
adb logcat -v threadtime HMJS:V AndroidRuntime:E chromium:E *:S -d > hmjs-logcat.txt
```

The Android build requires JDK 17 through 24 and Android SDK Platform 37. The
native bridge targets Android 8.0 (API 26) and newer.

### Device names and diagnostic logs

Open the connection panel while a device is connected to save a custom name.
Names are stored on the phone against the Bluetooth MAC address and appear in
the live scan list on future scans.

The Android scan screen remains open while scanning and updates each matching
device continuously. It shows the current RSSI, sorts nearby devices by signal,
and displays both a remembered custom name and the device's advertised name.

The **Diagnostics** tab records a sample every minute with input power, stored
energy, state of charge, and all available cell voltages. Samples are written
to local storage after every successful poll, survive app restarts, and resume
when the same device reconnects. Recording continues across tabs; while an
Android recording is active the app keeps the screen awake so the one-minute
timer is not suspended. Exporting uses Android's share sheet and produces a
JSON file suitable for email or cloud storage.

Use **Share debug log** in the connection panel to send an HMJS-specific text
log from the phone. It includes app timestamps, BLE scan/connection actions,
WebView console messages, connection errors, and device/Android details without
requiring `adb logcat`.

### Without a device: the marsemu emulator

[marsemu](https://github.com/tomquist/marsemu) runs a device's own firmware
without the hardware and serves its Bluetooth over WebSocket. Start it with
`--ble-ws`, then open the demo with `?emulator=` pointing at it; the scan
then finds the emulated device instead of opening the browser's picker.
This works in any browser, without Web Bluetooth or a Bluetooth adapter:

Browsers let the hosted (HTTPS) demo open `ws://` only to the local
computer (`localhost`, `127.0.0.1`); an emulator on another machine needs
`wss://` there, or a demo served over plain HTTP (`npm start`).

```bash
marsemu venus3 CONTROL.bin BMS.bin --realtime --ble-ws 7101
# https://tomquist.github.io/hmjs/?emulator=ws://localhost:7101/
```

The URL can also be entered in the demo's advanced connection options, or
in the dialog it shows in a browser without Web Bluetooth, and marsemu's
dashboard has an "Open in hmjs" button that does it for you. In code, pass
`createEmulatorBluetooth(url)` as the manager's `bluetooth` option:

```ts
import { BLEDeviceManager, createEmulatorBluetooth } from "@tomquist/hmjs-ble";

const manager = new BLEDeviceManager({
  bluetooth: createEmulatorBluetooth("ws://localhost:7101/"),
});
await manager.connect();
```

This works in Node too, which makes scripts and tests against emulated
devices possible. Node 22 and newer have a WebSocket built in; on older
versions, pass one from the [`ws`](https://www.npmjs.com/package/ws)
package:

```ts
import WebSocket from "ws";

const bluetooth = createEmulatorBluetooth("ws://localhost:7101/", { WebSocket });
```

### Using the Library

```typescript
import { BLEDeviceManager } from '@tomquist/hmjs-ble';

const manager = new BLEDeviceManager();

// Connect to a device
await manager.scanAndConnect();

// Listen for runtime data
manager.on('runtimeInfo', (data) => {
  console.log('Battery SOC:', data.soc);
  console.log('Power:', data.in1Power + data.in2Power);
});
```

#### Other Marstek devices

All Marstek devices share the B2500's frame format, but each family gives the
command numbers its own meaning. The manager works out the family from the
Bluetooth name and the device type, and offers typed methods for what is
known about each:

| | B2500 | Venus C/E | Venus E 3.0/A/D | Venus E Mini | Jupiter | CT002/CT003 |
|---|---|---|---|---|---|---|
| Device info, Wi-Fi setup | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Status (`getStatus`) | `getRuntimeInfo` | ✓ | ✓ | ✓ | ✓ | ✓ |
| Battery and cell voltages (`getBatteryInfo`) | `getCellInfo` | ✓ | ✓ | ✓ | ✓ | |
| Grid, PV and battery (`getSystemInfo`) | | | | | ✓ | |
| Grid and inverter (`getInverterInfo`) | | | ✓ | | | |
| Device clock (`getDeviceTime`) | | | ✓ | | ✓ | |
| Wi-Fi network / IP (`getWifiSsid` / `getNetworkInfo`) | / ✓ | ✓ / ✓ | ✓ / ✓ | ✓ / ✓ | / ✓ | ✓ / |
| Depth of discharge (`setDepthOfDischarge`) | ✓ | | ✓ | ✓ | ✓ | |
| Status LED (`setStatusLed`) | | | ✓ | ✓ | | |
| Working mode (`setWorkingMode`) | | ✓ | ✓ | ✓ | ✓ | |
| Schedule (`getTimePeriods`/`setTimePeriod`, Mini: `getMiniSchedule`/`setMiniScheduleSlot`) | timers | ✓ | ✓ | ✓ | ✓ | |
| Bluetooth advertising (`setBluetooth`) | | | ✓ | ✓ | ✓ | |
| Surplus feed-in (`setSurplusFeedIn`) | | ✓ | ✓ | | ✓ | |
| Local API (`setLocalApi`) | | ✓ | ✓ | ✓ | | |
| Meter IP (`setMeterIp`) | | ✓ | ✓ | ✓ | ✓ | |
| Phase detection, clock, cloud server | | | ✓ | ✓ | ✓ | |
| Max charge/discharge power, peak shaving (`setMaxChargePower`, …) | | | ✓ | | | |
| Backup output (`setBackup`) | | ✓ | ✓ | | | |
| Power limits, UPS power, anti-reverse, restart, meter power | | | | ✓ | | |
| Wi-Fi signal, module version, packs, CT status, rated power (`getWifiSignal`, …) | ✓ | | | | | |
| Region, meter type, surplus feed-in, factory reset | ✓ | | | | | factory reset |
| Meter direction, zero calibration, phase readings (CT002); reader settings (CT003) | | | | | | ✓ |

```typescript
const manager = new BLEDeviceManager();
await manager.connect();                 // the picker lists every Marstek device
const family = await manager.detectFamily(); // e.g. "venus3"

if (family === "meter") {
  const meter = await manager.getStatus();
  if ("phases" in meter) console.log(meter.phases, meter.total); // W
} else if (family && family !== "b2500") {
  const status = await manager.getStatus();
  if ("soc" in status) console.log(status.soc);
  const battery = await manager.getBatteryInfo();
  console.log(battery.cellVoltages);     // mV
}
```

The B2500-only methods (timers, MQTT, charge mode, …) refuse to run on other
families, because the same command numbers change unrelated settings there.
Commands that make a device's Wi-Fi module flash new firmware are never sent.
[docs/bluetooth-protocol.md](docs/bluetooth-protocol.md) has the command
tables and reply layouts, and how they were mapped.

#### Timer schedule

The device stores a fixed number of manual-mode timer slots (3 on firmware
< 218, 5 otherwise) and rewrites all of them from a single command. Read the
current schedule first, change the slots you care about and write the complete
set back:

```typescript
const schedule = await manager.getTimers();

const timers = schedule.timers.map((timer) => ({ ...timer }));
timers[0] = {
  enabled: true,
  start: { hour: 8, minute: 0 },
  end: { hour: 17, minute: 0 },
  outputPower: 500,
};

await manager.setTimers(timers);
```

> **Note:** every `setTimers` call is persisted to the device's flash memory,
> which only tolerates a limited number of write cycles. Do not use the timers
> to build a zero feed-in automation.

## Development

```bash
# Build all packages
npm run build

# Run tests
npm test

# Lint code
npm run lint
```

## Browser Compatibility

Requires a browser with Web Bluetooth API support (Chrome, Edge, Opera on desktop; limited mobile support). With an emulated device (`?emulator=`), any browser with WebSocket works (`wss://` for an emulator on another machine, from the hosted demo).

## License

MIT