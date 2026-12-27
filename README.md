# 5-Tyre BLE TPMS for Android Headunits

A lightweight Tire Pressure Monitoring System (TPMS) app for Android car headunits and phones, built around **JK Tyre Smart Tyre / Treel BLE sensors**.

Many budget Android headunits (such as **Topway T3L / Allwinner** units) ship without working built-in BLE. To work around that without root or kernel drivers, this app includes a **userspace USB-HCI BLE driver** that talks directly to external USB Bluetooth dongles over Android's `UsbManager` API, alongside standard **Native Android BLE** support.

---

## Screenshots

| 5-Tyre Dashboard | System-Wide Alert Overlay |
| :---: | :---: |
| ![TPMS Dashboard UI](docs/dashboard_ui.png) | ![TPMS Alert Overlay](docs/tpms_alert_overlay.png) |

| Vehicle & TPMS Setup |
| :---: |
| ![Vehicle & TPMS Setup](docs/vehicle_setup.png) |

---

## What It Supports

### Sensors
- **JK Tyre Smart Tyre / Treel BLE TPMS**
  - **iBeacon (`0x004C` / `...FFE0`)**: Reads 3-byte sensor ID, PSI pressure, and temperature.
  - **`0xFFE0` AES-128-ECB Telemetry**: Decrypts live PSI pressure, temperature (`°C`), and battery percentage (`%`).

### Bluetooth Sources (`Auto` / `USB Dongle` / `Native BT`)
- **TP-Link UB400 / UB500** & standard USB Bluetooth HCI (`0xE0/0x01/0x01`) adapters via Android USB Host API (no root or `btusb` kernel module needed).
- **TP-Link Archer TX10UB Nano** (`0BDA:1A2B` → `3625:010B` Realtek RTL8851BU): automatic USB mode-switch and bundled `rtl8851bu_fw.bin` firmware upload.
- **Native Android BLE** (`BluetoothLeScanner`) on phones, tablets, and headunits with working system BLE.

---

## Features

- **5-Tyre Live Dashboard**: Tracks **Front Left**, **Front Right**, **Rear Left**, **Rear Right**, and **Stepney** (Spare) with `PSI` / `Bar` / `kPa` and `°C` / `°F` units.
- **Background Monitoring & System-Wide Alerts**: Runs as a foreground service (`TpmsMonitorService`, optional boot auto-start) and pops up a system overlay alert over any active app (launcher, maps, CarPlay, etc.) when pressure or temperature crosses your thresholds, with **Mute for 1 hr**, **Ignore until next boot**, and **Turn off alerts** controls.
- **Long-Press Sensor Pairing**: Long-press any tyre slot on the dashboard to pair a sensor ID (manual entry or pick from live discovered sensors), rename it, or set custom min/max thresholds.
- **Vehicle Customization**: 14 top-down car renders (Grey/Silver, Red, Blue, White, Black, Green), adjustable car size, and a custom vehicle badge name.
- **JSON Backup & Restore**: Export and import all 5 sensor mappings, thresholds, and UI preferences (`jk_tpms_mappings.json`).
- **Built-in Debug Panel**: Raw BLE/USB-HCI scan logs, parsed TPMS packets, adapter diagnostics, and a local HTTP debug server on port `8765`.

---

## Project Layout

```text
app/src/main/
├── assets/rtl_bt/rtl8851bu_fw.bin      # RTL8851BU firmware patch (Archer TX10UB Nano)
├── java/com/headunit/blechecker/
│   ├── TpmsDashboardActivity.java      # 5-tyre dashboard, settings & pairing dialogs
│   ├── TpmsMonitorService.java         # Background BLE / USB-HCI foreground service
│   ├── TpmsAlertOverlayManager.java    # System-wide alert overlay (TYPE_APPLICATION_OVERLAY)
│   ├── TpmsBootReceiver.java           # Auto-start monitor service on headunit boot
│   ├── TpmsDetector.java               # JK / Treel iBeacon & 0xFFE0 AES-128-ECB decoder
│   ├── UsbBleHciScanner.java           # Userspace USB-HCI BLE scanner & Realtek FW loader
│   ├── TpmsStore.java                  # SharedPreferences + JSON import/export
│   ├── ValueStatusView.java            # Normal / alert readout renderer
│   ├── InternalFilePicker.java         # Fallback file picker for stripped headunit ROMs
│   ├── MainActivity.java               # BLE & USB diagnostic debug panel
│   ├── BleDiagnostics.java             # System BT/BLE capability checks
│   ├── RootBtInspector.java            # Optional su-based USB/kernel inspection
│   └── DebugHttpServer.java            # Embedded LAN HTTP :8765 debug server
└── res/                                # Portrait, landscape & tablet layouts + car assets
```

---

## Build

Requires **Android SDK (API 34)** and **JDK 17** (`minSdk 21`, `targetSdk 34`).

```bash
gradle assembleDebug
```

Output APK: `app/build/outputs/apk/debug/app-debug.apk`
