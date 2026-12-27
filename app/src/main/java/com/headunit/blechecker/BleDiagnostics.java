package com.headunit.blechecker;

import android.Manifest;
import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.location.LocationManager;
import android.os.Build;
import android.provider.Settings;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Inspects Android Bluetooth hardware, OS feature flags, permissions, location state,
 * and Topway/Allwinner headunit properties to evaluate Bluetooth LE compatibility.
 */
public final class BleDiagnostics {

    public enum Status {
        PASS,
        WARN,
        FAIL,
        INFO
    }

    public static final class DiagnosticItem {
        public final String label;
        public final String value;
        public final Status status;
        public final String note;

        public DiagnosticItem(String label, String value, Status status, String note) {
            this.label = label;
            this.value = value;
            this.status = status;
            this.note = note;
        }
    }

    public static final class Verdict {
        public final Status status;
        public final String title;
        public final String detail;

        public Verdict(Status status, String title, String detail) {
            this.status = status;
            this.title = title;
            this.detail = detail;
        }
    }

    public static final class Snapshot {
        public boolean hasClassicBtFeature;
        public boolean hasBleFeature;
        public boolean hasAdapter;
        public boolean isBtEnabled;
        public boolean hasBleScanner;
        public boolean hasScanPermissions;
        public boolean hasConnectPermission;
        public boolean isLocationEnabled;
        public boolean locationRequiredForScan;
        public String adapterName = "Unavailable";
        public String adapterAddress = "Unavailable";
        public boolean isLikelyTopwayOrAllwinner;
        public final List<DiagnosticItem> capabilityChecks = new ArrayList<>();
        public final List<DiagnosticItem> deviceInfoItems = new ArrayList<>();

        public Verdict evaluate(
                boolean scanAttempted,
                boolean isScanning,
                int totalPackets,
                int uniqueDevices,
                int tpmsCandidates,
                Integer scanErrorCode
        ) {
            if (!hasAdapter) {
                return new Verdict(
                        Status.FAIL,
                        "FAIL: No Android Bluetooth Adapter",
                        "BluetoothAdapter is null. On Topway T3L headunits this usually means Bluetooth is handled solely by the car MCU/external module and not exposed to Android apps, so JK Tyre BLE cannot run natively."
                );
            }
            if (!hasBleFeature) {
                return new Verdict(
                        Status.FAIL,
                        "FAIL: Bluetooth LE Feature Not Supported",
                        "PackageManager reports android.hardware.bluetooth_le = false. This headunit's Android build or Bluetooth chip lacks BLE support required by JK Tyre (Treel) TPMS sensors."
                );
            }
            if (!isBtEnabled) {
                return new Verdict(
                        Status.WARN,
                        "ACTION NEEDED: Bluetooth Is Turned Off",
                        "Enable Bluetooth first, then run the 15s BLE Scan Test to verify whether the Topway T3L Bluetooth chip actually receives BLE advertisements."
                );
            }
            if (!hasBleScanner) {
                return new Verdict(
                        Status.FAIL,
                        "FAIL: BluetoothLeScanner Is Null",
                        "Even though FEATURE_BLUETOOTH_LE is reported, getBluetoothLeScanner() returned null with Bluetooth ON. Many Topway T3L units spoof the BLE XML feature flag while the BT stack only supports Classic BT (HFP/A2DP)."
                );
            }
            if (!hasScanPermissions) {
                return new Verdict(
                        Status.WARN,
                        "ACTION NEEDED: Grant Scan Permissions",
                        "Tap \"Permissions\" to allow Bluetooth scanning (and Location on Android 6–11 / unfiltered BLE beacons), then run the live scan test."
                );
            }
            if (locationRequiredForScan && !isLocationEnabled) {
                return new Verdict(
                        Status.WARN,
                        "ACTION NEEDED: Turn On Location Services",
                        "Android requires system Location (GPS/Network) to be ON for BLE scan callbacks to return results. Tap \"Location\" to turn it on, then run the live scan."
                );
            }
            if (scanErrorCode != null) {
                return new Verdict(
                        Status.FAIL,
                        "FAIL: BLE Scan Error (" + describeScanError(scanErrorCode) + ")",
                        "BluetoothLeScanner.startScan() failed with code " + scanErrorCode + ". This indicates the headunit Bluetooth HAL/firmware rejected BLE scanning."
                );
            }
            if (isScanning) {
                if (uniqueDevices > 0) {
                    return new Verdict(
                            Status.PASS,
                            "PASS (Live): BLE Radio Is Working (" + uniqueDevices + " found)",
                            "Received " + totalPackets + " BLE packets so far" +
                                    (tpmsCandidates > 0 ? ", including " + tpmsCandidates + " TPMS/JK candidate(s)!" : ". Waiting for any nearby JK Tyre / Treel sensors...")
                    );
                }
                return new Verdict(
                        Status.INFO,
                        "Scanning for BLE Advertisements...",
                        "Waiting for BLE packets. Keep a phone/smartwatch with BLE nearby or wake a JK Tyre sensor (slight pressure change or wheel spin)."
                );
            }
            if (!scanAttempted) {
                return new Verdict(
                        Status.WARN,
                        "Hardware Flag Present — Start BLE Monitor To Verify",
                        "OS reports BLE support and BluetoothLeScanner is available, but Topway T3L units often report BLE in software without working BLE radio RX. Tap \"Start BLE Monitor\" to see live BLE events."
                );
            }
            if (uniqueDevices > 0) {
                String tpmsNote = tpmsCandidates > 0
                        ? " Detected " + tpmsCandidates + " TPMS/JK Tyre candidate(s)! Your headunit works with JK Tyre BLE."
                        : " No TPMS-named device seen yet (your sensors may be asleep while parked), but the headunit BLE radio definitely receives BLE advertisements.";
                return new Verdict(
                        Status.PASS,
                        "PASS: Headunit Supports Bluetooth LE",
                        "Verified " + totalPackets + " BLE packets across " + uniqueDevices + " device(s)." + tpmsNote
                );
            }
            return new Verdict(
                    Status.WARN,
                    "INCONCLUSIVE / LIKELY UNSUPPORTED: 0 BLE Devices Found",
                    "Scanner started without an error code, but 0 BLE packets arrived. Test right next to a known BLE device (e.g., phone/smartwatch) or wake a JK Tyre sensor. If still 0, the Topway T3L BT module filters/blocks BLE."
            );
        }
    }

    private BleDiagnostics() {
    }

    @SuppressLint("MissingPermission")
    public static Snapshot collect(Context context) {
        Snapshot s = new Snapshot();
        PackageManager pm = context.getPackageManager();

        s.hasClassicBtFeature = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH);
        s.hasBleFeature = pm.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE);

        BluetoothManager btManager = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = btManager != null ? btManager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        s.hasAdapter = adapter != null;
        s.isBtEnabled = adapter != null && adapter.isEnabled();
        s.hasBleScanner = adapter != null && s.isBtEnabled && adapter.getBluetoothLeScanner() != null;

        s.hasScanPermissions = hasRequiredScanPermissions(context);
        s.hasConnectPermission = hasConnectPermission(context);
        s.locationRequiredForScan = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M;
        s.isLocationEnabled = isLocationEnabled(context);

        if (adapter != null && s.hasConnectPermission) {
            try {
                String name = adapter.getName();
                if (name != null && !name.isEmpty()) {
                    s.adapterName = name;
                }
            } catch (SecurityException ignored) {
                s.adapterName = "Permission denied";
            }
            try {
                String addr = adapter.getAddress();
                if (addr != null && !addr.isEmpty()) {
                    s.adapterAddress = addr;
                }
            } catch (SecurityException ignored) {
                s.adapterAddress = "Restricted";
            }
        }

        // Capability checklist
        s.capabilityChecks.add(new DiagnosticItem(
                "FEATURE_BLUETOOTH_LE",
                s.hasBleFeature ? "Supported" : "NOT Supported",
                s.hasBleFeature ? Status.PASS : Status.FAIL,
                "Primary Android OS declaration for BLE hardware"
        ));
        s.capabilityChecks.add(new DiagnosticItem(
                "FEATURE_BLUETOOTH (Classic)",
                s.hasClassicBtFeature ? "Supported" : "Not Declared",
                s.hasClassicBtFeature ? Status.PASS : Status.WARN,
                null
        ));
        s.capabilityChecks.add(new DiagnosticItem(
                "BluetoothAdapter",
                !s.hasAdapter ? "Null (Missing)" : (s.isBtEnabled ? "Present & ON" : "Present (OFF)"),
                !s.hasAdapter ? Status.FAIL : (s.isBtEnabled ? Status.PASS : Status.WARN),
                s.hasAdapter ? "Name: " + s.adapterName : "Android cannot access BT hardware"
        ));

        String scannerVal;
        Status scannerStatus;
        if (!s.hasAdapter) {
            scannerVal = "Unavailable";
            scannerStatus = Status.FAIL;
        } else if (!s.isBtEnabled) {
            scannerVal = "Requires BT ON";
            scannerStatus = Status.WARN;
        } else if (s.hasBleScanner) {
            scannerVal = "Available";
            scannerStatus = Status.PASS;
        } else {
            scannerVal = "NULL (Broken/Stripped BLE)";
            scannerStatus = Status.FAIL;
        }
        s.capabilityChecks.add(new DiagnosticItem(
                "BluetoothLeScanner",
                scannerVal,
                scannerStatus,
                "Must be non-null when Bluetooth is ON to scan JK Tyre sensors"
        ));

        s.capabilityChecks.add(new DiagnosticItem(
                "Scan Permissions",
                s.hasScanPermissions ? "Granted" : "Missing",
                s.hasScanPermissions ? Status.PASS : Status.WARN,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                        ? "BLUETOOTH_SCAN, BLUETOOTH_CONNECT, FINE_LOCATION"
                        : "ACCESS_FINE_LOCATION"
        ));

        s.capabilityChecks.add(new DiagnosticItem(
                "System Location Toggle",
                s.isLocationEnabled ? "ON" : "OFF",
                s.isLocationEnabled ? Status.PASS : Status.WARN,
                "Required on most Android headunits for BLE scan callbacks"
        ));

        if (adapter != null) {
            boolean multiAdv = safeBool(adapter::isMultipleAdvertisementSupported);
            boolean offloadFilter = safeBool(adapter::isOffloadedFilteringSupported);
            boolean offloadBatch = safeBool(adapter::isOffloadedScanBatchingSupported);

            s.capabilityChecks.add(new DiagnosticItem(
                    "Peripheral / Multi-Adv",
                    multiAdv ? "Yes" : "No",
                    multiAdv ? Status.PASS : Status.INFO,
                    "Not required to receive TPMS broadcasts (central scan only)"
            ));
            s.capabilityChecks.add(new DiagnosticItem(
                    "HW Offloaded Scan Filter",
                    offloadFilter ? "Yes" : "No",
                    Status.INFO,
                    "SW filtering still works if No"
            ));
            s.capabilityChecks.add(new DiagnosticItem(
                    "HW Scan Batching",
                    offloadBatch ? "Yes" : "No",
                    Status.INFO,
                    null
            ));

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                boolean phy2m = safeBool(adapter::isLe2MPhySupported);
                boolean phyCoded = safeBool(adapter::isLeCodedPhySupported);
                boolean extAdv = safeBool(adapter::isLeExtendedAdvertisingSupported);
                s.capabilityChecks.add(new DiagnosticItem(
                        "BT 5.0 LE 2M / Coded PHY",
                        (phy2m ? "2M " : "No-2M ") + (phyCoded ? "Coded" : "No-Coded"),
                        Status.INFO,
                        "ExtAdv: " + (extAdv ? "Yes" : "No") + " (JK Tyre uses standard BT 4.x+ legacy adv)"
                ));
            }
        }

        // Device & Topway / Allwinner info
        String boardPlatform = getSystemProperty("ro.board.platform", "");
        String twVersion = firstNonEmpty(
                getSystemProperty("ro.tw.version", ""),
                getSystemProperty("ro.topway.version", ""),
                getSystemProperty("persist.tw.version", "")
        );
        String btProp = firstNonEmpty(
                getSystemProperty("persist.sys.bt.type", ""),
                getSystemProperty("persist.tw.bt.type", ""),
                getSystemProperty("ro.tw.bt.type", ""),
                getSystemProperty("ro.bluetooth.chip", ""),
                getSystemProperty("ro.vendor.bluetooth.chip", ""),
                getSystemProperty("persist.vendor.bluetooth.soc", ""),
                getSystemProperty("ro.hardware.bluetooth", ""),
                getSystemProperty("ro.bt.bdaddr_path", "")
        );
        String btPkgSummary = inspectHeadunitBtPackages(pm);
        boolean hasUsbHost = pm.hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        String usbSummary = inspectUsbHostSummary(context, hasUsbHost);

        String signature = (Build.MANUFACTURER + " " + Build.MODEL + " " + Build.BOARD + " " + Build.HARDWARE + " " + boardPlatform + " " + twVersion).toLowerCase(Locale.US);
        s.isLikelyTopwayOrAllwinner = signature.contains("topway") || signature.contains("t3")
                || signature.contains("sun8i") || signature.contains("allwinner") || !twVersion.isEmpty();

        s.deviceInfoItems.add(new DiagnosticItem(
                "Model / Manufacturer",
                Build.MANUFACTURER + " " + Build.MODEL,
                Status.INFO,
                "Brand: " + Build.BRAND + " | Device: " + Build.DEVICE
        ));
        s.deviceInfoItems.add(new DiagnosticItem(
                "Android Version",
                "Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")",
                Status.INFO,
                "Build: " + Build.DISPLAY
        ));
        s.deviceInfoItems.add(new DiagnosticItem(
                "Hardware / Board",
                Build.HARDWARE + " / " + Build.BOARD,
                Status.INFO,
                boardPlatform.isEmpty() ? null : "ro.board.platform: " + boardPlatform
        ));
        if (!twVersion.isEmpty()) {
            s.deviceInfoItems.add(new DiagnosticItem(
                    "Topway Firmware",
                    twVersion,
                    Status.INFO,
                    null
            ));
        }
        if (!btProp.isEmpty()) {
            s.deviceInfoItems.add(new DiagnosticItem(
                    "BT Hardware Property",
                    btProp,
                    Status.INFO,
                    null
            ));
        }
        if (!btPkgSummary.isEmpty()) {
            s.deviceInfoItems.add(new DiagnosticItem(
                    "BT System Packages",
                    btPkgSummary,
                    Status.INFO,
                    null
            ));
        }
        s.deviceInfoItems.add(new DiagnosticItem(
                "USB Host (OTG)",
                hasUsbHost ? "Supported" : "Not Declared",
                hasUsbHost ? Status.PASS : Status.WARN,
                usbSummary
        ));
        if (s.isLikelyTopwayOrAllwinner) {
            s.deviceInfoItems.add(new DiagnosticItem(
                    "Topway / Allwinner Note",
                    "Detected headunit platform",
                    Status.INFO,
                    "Use \"Probe All Modes\" to test default/LOW_POWER/BALANCED/legacy startLeScan/Discovery & USB OTG."
            ));
        }

        return s;
    }

    public static String[] getRequiredRuntimePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return new String[]{
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.ACCESS_FINE_LOCATION
            };
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION
            };
        }
        return new String[0];
    }

    public static boolean hasRequiredScanPermissions(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return hasPermission(context, Manifest.permission.BLUETOOTH_SCAN)
                    && hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT)
                    && hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return hasPermission(context, Manifest.permission.ACCESS_FINE_LOCATION)
                    || hasPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return true;
    }

    public static boolean hasConnectPermission(Context context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return hasPermission(context, Manifest.permission.BLUETOOTH_CONNECT);
        }
        return true;
    }

    private static boolean hasPermission(Context context, String perm) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return true;
        }
        return context.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isLocationEnabled(Context context) {
        LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            return lm != null && lm.isLocationEnabled();
        }
        try {
            int mode = Settings.Secure.getInt(context.getContentResolver(), Settings.Secure.LOCATION_MODE);
            return mode != Settings.Secure.LOCATION_MODE_OFF;
        } catch (Settings.SettingNotFoundException e) {
            return lm != null && (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
                    || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER));
        }
    }

    public static String describeScanError(int errorCode) {
        switch (errorCode) {
            case 1:
                return "SCAN_FAILED_ALREADY_STARTED";
            case 2:
                return "SCAN_FAILED_APPLICATION_REGISTRATION_FAILED";
            case 3:
                return "SCAN_FAILED_INTERNAL_ERROR";
            case 4:
                return "SCAN_FAILED_FEATURE_UNSUPPORTED";
            case 5:
                return "SCAN_FAILED_OUT_OF_HARDWARE_RESOURCES";
            case 6:
                return "SCAN_FAILED_SCANNING_TOO_FREQUENTLY";
            default:
                return "ERROR_" + errorCode;
        }
    }

    public static String describeBtState(int state) {
        switch (state) {
            case BluetoothAdapter.STATE_OFF:
                return "STATE_OFF";
            case BluetoothAdapter.STATE_TURNING_ON:
                return "STATE_TURNING_ON";
            case BluetoothAdapter.STATE_ON:
                return "STATE_ON";
            case BluetoothAdapter.STATE_TURNING_OFF:
                return "STATE_TURNING_OFF";
            default:
                return "STATE_" + state;
        }
    }

    public static String describeCallbackType(int callbackType) {
        switch (callbackType) {
            case 1:
                return "ALL_MATCHES";
            case 2:
                return "FIRST_MATCH";
            case 4:
                return "MATCH_LOST";
            default:
                return "CB_" + callbackType;
        }
    }

    public static String describeGattStatus(int status) {
        switch (status) {
            case 0:
                return "GATT_SUCCESS(0)";
            case 8:
                return "GATT_CONN_TIMEOUT(8)";
            case 19:
                return "GATT_CONN_TERMINATE_PEER_USER(19)";
            case 22:
                return "GATT_CONN_TERMINATE_LOCAL_HOST(22)";
            case 133:
                return "GATT_ERROR(133)";
            case 257:
                return "GATT_FAILURE(257)";
            default:
                return "STATUS_" + status;
        }
    }

    public static String describeGattState(int state) {
        switch (state) {
            case 0:
                return "DISCONNECTED";
            case 1:
                return "CONNECTING";
            case 2:
                return "CONNECTED";
            case 3:
                return "DISCONNECTING";
            default:
                return "STATE_" + state;
        }
    }

    public static String buildFullReport(
            Snapshot s,
            boolean scanAttempted,
            int totalPackets,
            int uniqueDevices,
            int tpmsCandidates,
            Integer scanErrorCode,
            List<TpmsDetector.BleDeviceEntry> devices,
            List<String> recentEvents
    ) {
        StringBuilder sb = new StringBuilder();
        Verdict v = s.evaluate(scanAttempted, false, totalPackets, uniqueDevices, tpmsCandidates, scanErrorCode);
        sb.append("=== Headunit BLE & JK Tyre TPMS Report ===\n");
        sb.append("Verdict: ").append(v.title).append("\n");
        sb.append("Detail: ").append(v.detail).append("\n\n");

        sb.append("--- Capabilities ---\n");
        for (DiagnosticItem item : s.capabilityChecks) {
            sb.append("- ").append(item.label).append(": ").append(item.value);
            if (item.note != null && !item.note.isEmpty()) {
                sb.append(" (").append(item.note).append(")");
            }
            sb.append("\n");
        }

        sb.append("\n--- Device & Headunit Info ---\n");
        for (DiagnosticItem item : s.deviceInfoItems) {
            sb.append("- ").append(item.label).append(": ").append(item.value);
            if (item.note != null && !item.note.isEmpty()) {
                sb.append(" (").append(item.note).append(")");
            }
            sb.append("\n");
        }

        sb.append("\n--- Live Scan Summary ---\n");
        sb.append("Scan attempted: ").append(scanAttempted).append("\n");
        sb.append("Total packets: ").append(totalPackets).append("\n");
        sb.append("Unique BLE devices: ").append(uniqueDevices).append("\n");
        sb.append("TPMS/JK candidates: ").append(tpmsCandidates).append("\n");
        if (scanErrorCode != null) {
            sb.append("Scan error: ").append(describeScanError(scanErrorCode)).append("\n");
        }
        for (TpmsDetector.BleDeviceEntry d : devices) {
            sb.append("* ").append(d.displayName())
                    .append(" [").append(d.address).append("]")
                    .append(" RSSI=").append(d.lastRssi).append("dBm")
                    .append(" pkts=").append(d.packetCount);
            if (d.isLikelyTpms) {
                sb.append(" [TPMS/JK CANDIDATE: ").append(d.tpmsReason).append("]");
            }
            if (!d.manufacturerHexSummary.isEmpty()) {
                sb.append(" mfg=").append(d.manufacturerHexSummary);
            }
            if (!d.serviceUuidsSummary.isEmpty()) {
                sb.append(" uuids=").append(d.serviceUuidsSummary);
            }
            sb.append("\n");
        }

        if (recentEvents != null && !recentEvents.isEmpty()) {
            sb.append("\n--- Recent BLE Events ---\n");
            for (String ev : recentEvents) {
                sb.append(ev).append("\n");
            }
        }
        return sb.toString();
    }

    private interface BoolSupplier {
        boolean get();
    }

    private static boolean safeBool(BoolSupplier supplier) {
        try {
            return supplier.get();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressLint("PrivateApi")
    private static String getSystemProperty(String key, String fallback) {
        try {
            Class<?> sp = Class.forName("android.os.SystemProperties");
            Method get = sp.getMethod("get", String.class, String.class);
            Object res = get.invoke(null, key, fallback);
            return res != null ? res.toString().trim() : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    public static String describeDeviceType(int deviceType) {
        switch (deviceType) {
            case BluetoothDevice.DEVICE_TYPE_CLASSIC:
                return "CLASSIC";
            case BluetoothDevice.DEVICE_TYPE_LE:
                return "LE";
            case BluetoothDevice.DEVICE_TYPE_DUAL:
                return "DUAL";
            default:
                return "UNKNOWN";
        }
    }

    public static String inspectUsbHostSummary(Context context, boolean hasUsbHost) {
        if (!hasUsbHost) {
            return "USB Host feature not declared";
        }
        try {
            UsbManager um = (UsbManager) context.getSystemService(Context.USB_SERVICE);
            if (um == null) {
                return "UsbManager unavailable";
            }
            Map<String, UsbDevice> devices = um.getDeviceList();
            if (devices == null || devices.isEmpty()) {
                return "0 USB devices attached (USB OTG ready for USB TPMS/ESP32 bridge)";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(devices.size()).append(" USB dev: ");
            int i = 0;
            for (UsbDevice d : devices.values()) {
                if (i++ > 0) {
                    sb.append("; ");
                }
                sb.append(String.format(Locale.US, "%04X:%04X(cls=%d)", d.getVendorId(), d.getProductId(), d.getDeviceClass()));
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && d.getProductName() != null) {
                    sb.append(" ").append(d.getProductName().trim());
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return "USB inspect error: " + t.getClass().getSimpleName();
        }
    }

    private static String inspectHeadunitBtPackages(PackageManager pm) {
        String[] candidates = {
                "com.android.bluetooth",
                "com.ts.bt",
                "com.tw.bt",
                "com.topway.bt",
                "com.syu.bt",
                "com.szchoiceway.btsuite",
                "com.goodocom.gocsdk",
                "com.qf.bt"
        };
        StringBuilder sb = new StringBuilder();
        for (String pkg : candidates) {
            try {
                pm.getPackageInfo(pkg, 0);
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(pkg);
            } catch (PackageManager.NameNotFoundException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) {
                return v.trim();
            }
        }
        return "";
    }
}
