# `:app` Module

Android application module (`com.headunit.blechecker`, `minSdk 21`, `targetSdk 34`, app name `TPMS`).

![TPMS Dashboard UI](../docs/dashboard_ui.jpg)

## Key Components

- `src/main/java/com/headunit/blechecker/TpmsDashboardActivity.java`: Launcher 5-tyre (`Front Left`, `Front Right`, `Rear Left`, `Rear Right`, `Stepney`) dashboard, long-press tyre setup & pairing, 15 photorealistic top-down car renders, JSON mapping import/export, Auto / USB / Native BLE scanning, alert/boot setup options (`On`, `Mute 1 Hr`, `Off Until Boot`, `Off`) without auto-focusing the text field on open, and foreground lifecycle reporting for overlay alert gating.
- `src/main/java/com/headunit/blechecker/TpmsStore.java`: SharedPreferences and `jk_tpms_mappings.json` persistence for all 5 tyre slots, thresholds, units (`PSI`/`Bar`/`kPa`, `°C`/`°F`), vehicle style/size, Bluetooth source, boot auto-start, and alert suppression states (including `Settings.Global.BOOT_COUNT` tracking for `Ignore until next boot`).
- `src/main/java/com/headunit/blechecker/TpmsAlertOverlayManager.java`: System-wide (`SYSTEM_ALERT_WINDOW`) alert card overlay over any active app or CarPlay featuring a top-right `✕` close button (`RE_ALERT_INTERVAL_MS` = 1 minute re-trigger interval outside the TPMS app, at most once per foreground visit while the TPMS app is open on screen) and a single adaptive bottom row (**Mute for 1 hr**, **Ignore until next boot**, **Turn off alerts**).
- `src/main/java/com/headunit/blechecker/TpmsMonitorService.java`: Foreground service continuously monitoring JK Tyre / Treel BLE packets via USB dongle or Native BLE for background overlay alerts.
- `src/main/java/com/headunit/blechecker/TpmsBootReceiver.java`: Resets any temporary `Off Until Boot` mute on device boot and auto-starts `TpmsMonitorService` when enabled.
- `src/main/java/com/headunit/blechecker/ValueStatusView.java`: Gradient status text renderer (`#FBDA61` → `#F76B1C` alerts vs `#FFFFFF` normal).
- `src/main/java/com/headunit/blechecker/TpmsDetector.java`: Parses `ScanResult`/`ScanRecord` and raw AD bytes from `UsbBleHciScanner`, decoding JK Tyre / Treel iBeacon and `0xFFE0` AES-128-ECB TPMS telemetry.
- `src/main/java/com/headunit/blechecker/UsbBleHciScanner.java`: Direct userspace USB-HCI BLE scanner (`UsbManager`) supporting TP-Link UB400, UB500 (`2357:0604` with bundled `assets/rtl_bt/rtl8761bu_fw.bin` and `rtl8761bu_config.bin`), Archer TX10UB Nano (`0BDA:1A2B` → `3625:010B` with bundled `assets/rtl_bt/rtl8851bu_fw.bin`), and standard `0xE0/0x01/0x01` USB BT dongles.
- `src/main/java/com/headunit/blechecker/MainActivity.java`: Built-in TPMS Debug Panel (accessible via **Settings → Debug Panel**) with continuous BLE event monitor, **Probe All Modes**, **USB BT Scan**, **Root Check**, foreground visibility reporting, and clipboard report exporter.
- `src/main/java/com/headunit/blechecker/BleDiagnostics.java`: Collects hardware/OS BLE capability flags, permissions, Location toggle status, headunit BT system packages, and USB Host status.
- `src/main/java/com/headunit/blechecker/RootBtInspector.java`: Non-destructive `su` inspector for `/sys/class/bluetooth`, `/proc/config.gz`, USB devices, Bluetooth properties, and `dmesg`.
- `src/main/java/com/headunit/blechecker/DebugHttpServer.java`: Embedded HTTP server on port `8765` (off by default; toggleable via **Start HTTP :8765** in Debug Panel) serving `/`, `/report`, `/json`, `/events`, `/devices`, and `/action/*` triggers over LAN.
