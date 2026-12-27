# 5-Tyre BLE TPMS for Android Headunits (JK Tyre / Treel)

An Android Tire Pressure Monitoring System (TPMS) app and BLE diagnostic suite built for Android car headunits (including **Topway T3L / Allwinner** units that lack built-in BLE support) as well as standard Android phones and tablets.

Reads live tire pressure, temperature, and battery telemetry from **JK Tyre Smart Tyre / Treel BLE TPMS sensors** using either **Native Android BLE** or a **direct userspace USB-HCI driver** for external USB Bluetooth dongles.

---

## Screenshots

### 5-Tyre Dashboard UI (Headunit ADB Capture)
![TPMS Dashboard UI](docs/dashboard_ui.png)

### System-Wide TPMS Alert Overlay
![TPMS Alert Overlay](docs/tpms_alert_overlay.png)

### Vehicle & TPMS Setup
![Vehicle & TPMS Setup](docs/vehicle_setup.png)

---

## Supported Hardware

### TPMS Sensors
- **JK Tyre Smart Tyre / Treel BLE TPMS Sensors**
  - **JK / Treel iBeacon (`0x004C` / `...FFE0`)**: Decodes 3-byte sensor ID, PSI pressure, and temperature.
  - **JK / Treel `0xFFE0` AES-128-ECB Telemetry**: Decrypts live PSI pressure, temperature (`°C`), and sensor battery percentage (`%`).

### USB Bluetooth Dongles & Bluetooth Sources
Selectable in **Settings → Vehicle, Car Image & TPMS Setup** (`Auto`, `USB Dongle`, or `Native BT`):
- **TP-Link UB400** (USB Bluetooth HCI `0xE0/0x01/0x01`)
- **TP-Link UB500** (USB Bluetooth HCI `0xE0/0x01/0x01`)
- **TP-Link Archer TX10UB Nano** (`0BDA:1A2B` automatic USB mode-switch to `3625:010B` Realtek RTL8851BU with bundled `rtl8851bu_fw.bin` patch loader)
- **Standard USB Bluetooth HCI (`0xE0/0x01/0x01`)** adapters via Android USB Host API (`UsbManager`) — works without kernel `btusb` drivers or root access
- **Native Android BLE (`BluetoothLeScanner`)** on devices/headunits with working system BLE

---

## Features

- **5-Tyre Live Dashboard (`TpmsDashboardActivity`)**:
  - Monitors **Front Left**, **Front Right**, **Rear Left**, **Rear Right**, and **Stepney** (Spare).
  - Supports **PSI**, **Bar**, and **kPa** pressure units and **°C / °F** temperature units.
  - Highlights low/high pressure and high-temperature alerts with amber-orange warning readouts.
- **Accidental-Tap Protection**:
  - **Long-press** any tyre readout on the home dashboard to pair a sensor ID (manual entry or pick from live discovered JK/Treel sensors) or customize its name and alert thresholds.
- **Visual Car Selector**:
  - Choose from 15 top-down photorealistic vehicle renders (5 Grey/Silver styles plus 2 styles each in Red, Blue, Pearl White, Black, and Green) and set a custom vehicle badge name.
- **JSON Import & Export**:
  - Backup and restore all 5 tyre sensor ID mappings, names, thresholds, vehicle style, and unit preferences to/from `jk_tpms_mappings.json` via the Android document picker.
- **Built-in TPMS Debug Panel (`MainActivity`)**:
  - Accessible via **Settings → Debug Panel**: live raw BLE scan logs, parsed TPMS frames, USB HCI diagnostics, BT fallback probes, root inspection, and an embedded **LAN HTTP Debug Server** on port `8765`.

---

## Project Structure

```text
app/src/main/
├── assets/rtl_bt/
│   └── rtl8851bu_fw.bin           # Bundled firmware patch for RTL8851BU (Archer TX10UB Nano)
├── java/com/headunit/blechecker/
│   ├── TpmsDashboardActivity.java # 5-tyre launcher dashboard, settings, JSON import/export
│   ├── TpmsStore.java             # SharedPreferences + JSON persistence for 5 tyre slots & preferences
│   ├── TpmsDetector.java          # JK Tyre / Treel iBeacon & 0xFFE0 AES-128-ECB packet decoder
│   ├── UsbBleHciScanner.java      # Direct userspace USB-HCI BLE scanner & Realtek mode-switch/FW uploader
│   ├── ValueStatusView.java       # Gradient alert / normal numeric value renderer
│   ├── MainActivity.java          # Full BLE & USB TPMS Debug Panel
│   ├── BleDiagnostics.java        # System BT/BLE capability & adapter inspection
│   ├── RootBtInspector.java       # Optional su-based kernel/USB inspection
│   └── DebugHttpServer.java       # Embedded HTTP :8765 diagnostic server
└── res/                           # Layouts (portrait & landscape), custom launcher icons, car assets
```

---

## Building

Requires **Android SDK (API 34)** and **JDK 17** (`minSdk 21`, `targetSdk 34`).

Open the project in **Android Studio**, or build from the command line using Gradle:

```bash
gradle assembleDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```
