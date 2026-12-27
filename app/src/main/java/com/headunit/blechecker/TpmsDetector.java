package com.headunit.blechecker;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.os.Build;
import android.os.ParcelUuid;
import android.util.SparseArray;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Parses BLE ScanResult advertisements and flags potential JK Tyre (Treel) / TPMS beacons.
 */
public final class TpmsDetector {

    public static final class TpmsReading {
        public final String sensorId;
        public final int pressurePsi;
        public final int tempC;
        public final int batteryPct; // -1 if not present (e.g. iBeacon)
        public final boolean hasTemp;
        public final boolean hasPressure;

        public TpmsReading(String sensorId, int pressurePsi, boolean hasPressure, int tempC, boolean hasTemp, int batteryPct) {
            this.sensorId = sensorId;
            this.pressurePsi = pressurePsi;
            this.hasPressure = hasPressure;
            this.tempC = tempC;
            this.hasTemp = hasTemp;
            this.batteryPct = batteryPct;
        }
    }

    public static final class BleDeviceEntry {
        public final String address;
        public BluetoothDevice lastDevice;
        public String name = "";
        public int lastRssi;
        public int maxRssi;
        public int packetCount;
        public long lastSeenMs;
        public String connectableText = "Unknown";
        public String manufacturerHexSummary = "";
        public String serviceUuidsSummary = "";
        public String serviceDataSummary = "";
        public String rawRecordHex = "";
        public boolean isLikelyTpms;
        public String tpmsReason = "";
        public TpmsReading lastReading;

        public BleDeviceEntry(String address) {
            this.address = address;
            this.lastRssi = -127;
            this.maxRssi = -127;
        }

        public String displayName() {
            return (name != null && !name.isEmpty()) ? name : "(Unnamed BLE Device)";
        }
    }

    private static final String[] STRONG_TPMS_KEYWORDS = {
            "TREEL", "JKTYRE", "JK_TYRE", "JK-TYRE", "JKTPMS",
            "TPMS", "TYRE", "TIRE", "SYSGRATION", "BLE_TPMS"
    };

    private TpmsDetector() {
    }

    @SuppressLint("MissingPermission")
    public static void updateEntry(BleDeviceEntry entry, ScanResult result, boolean hasConnectPerm) {
        long now = System.currentTimeMillis();
        entry.packetCount++;
        entry.lastSeenMs = now;
        entry.lastRssi = result.getRssi();
        if (result.getDevice() != null) {
            entry.lastDevice = result.getDevice();
        }
        if (entry.packetCount == 1 || result.getRssi() > entry.maxRssi) {
            entry.maxRssi = result.getRssi();
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            entry.connectableText = result.isConnectable() ? "Connectable" : "Non-connectable (Beacon)";
        }

        ScanRecord record = result.getScanRecord();
        String recordName = record != null ? record.getDeviceName() : null;
        if (recordName != null && !recordName.trim().isEmpty()) {
            entry.name = recordName.trim();
        } else if (entry.name.isEmpty() && hasConnectPerm) {
            BluetoothDevice device = result.getDevice();
            if (device != null) {
                try {
                    String devName = device.getName();
                    if (devName != null && !devName.trim().isEmpty()) {
                        entry.name = devName.trim();
                    }
                } catch (SecurityException ignored) {
                }
            }
        }

        if (record != null) {
            entry.manufacturerHexSummary = formatManufacturerData(record.getManufacturerSpecificData());
            entry.serviceUuidsSummary = formatServiceUuids(record.getServiceUuids());
            entry.serviceDataSummary = formatServiceData(record.getServiceData());
            byte[] raw = record.getBytes();
            if (raw != null && raw.length > 0) {
                entry.rawRecordHex = toHex(raw);
            }
        }

        classifyTpms(entry);
    }

    /**
     * Parses raw advertising bytes from deprecated BluetoothAdapter.startLeScan(LeScanCallback)
     * or BluetoothAdapter.ACTION_FOUND updates.
     */
    @SuppressLint("MissingPermission")
    public static void updateEntryFromLegacyBytes(
            BleDeviceEntry entry,
            BluetoothDevice device,
            int rssi,
            byte[] scanRecord,
            boolean hasConnectPerm
    ) {
        entry.packetCount++;
        entry.lastSeenMs = System.currentTimeMillis();
        entry.lastRssi = rssi;
        if (device != null) {
            entry.lastDevice = device;
            if (entry.name.isEmpty() && hasConnectPerm) {
                try {
                    String devName = device.getName();
                    if (devName != null && !devName.trim().isEmpty()) {
                        entry.name = devName.trim();
                    }
                } catch (SecurityException ignored) {
                }
            }
        }
        if (entry.packetCount == 1 || rssi > entry.maxRssi) {
            entry.maxRssi = rssi;
        }

        if (scanRecord != null && scanRecord.length > 0) {
            entry.rawRecordHex = toHex(scanRecord);
            List<String> uuids = new ArrayList<>();
            List<String> mfgParts = new ArrayList<>();
            int idx = 0;
            while (idx < scanRecord.length) {
                int len = scanRecord[idx++] & 0xFF;
                if (len == 0 || idx + len > scanRecord.length) {
                    break;
                }
                int type = scanRecord[idx] & 0xFF;
                int dataStart = idx + 1;
                int dataLen = len - 1;
                if ((type == 0x08 || type == 0x09) && dataLen > 0) {
                    String parsedName = new String(scanRecord, dataStart, dataLen).trim();
                    if (!parsedName.isEmpty()) {
                        entry.name = parsedName;
                    }
                } else if ((type == 0x02 || type == 0x03) && dataLen >= 2) {
                    for (int p = 0; p + 1 < dataLen; p += 2) {
                        int u16 = (scanRecord[dataStart + p] & 0xFF)
                                | ((scanRecord[dataStart + p + 1] & 0xFF) << 8);
                        uuids.add(String.format(Locale.US, "0x%04X", u16));
                    }
                } else if (type == 0xFF && dataLen >= 2) {
                    int companyId = (scanRecord[dataStart] & 0xFF)
                            | ((scanRecord[dataStart + 1] & 0xFF) << 8);
                    byte[] payload = new byte[dataLen - 2];
                    System.arraycopy(scanRecord, dataStart + 2, payload, 0, payload.length);
                    mfgParts.add(String.format(Locale.US, "0x%04X:%s", companyId, toHex(payload)));
                }
                idx += len;
            }
            if (!uuids.isEmpty()) {
                entry.serviceUuidsSummary = join(", ", uuids);
            }
            if (!mfgParts.isEmpty()) {
                entry.manufacturerHexSummary = join(" | ", mfgParts);
            }
        }

        classifyTpms(entry);
    }

    private static void classifyTpms(BleDeviceEntry entry) {
        // 1. JK Tyre / Treel iBeacon format (ah.b.d + SensorScanActivity.g0):
        //    mfg=0x004C:0215 FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFE0 <3B sensorId> <1B psi> <1B tempRaw>
        String upperMfg = entry.manufacturerHexSummary != null
                ? entry.manufacturerHexSummary.toUpperCase(Locale.US)
                : "";
        final String treelPrefix = "0X004C:0215FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFE0";
        int treelIdx = upperMfg.indexOf(treelPrefix);
        if (treelIdx >= 0) {
            String tail = upperMfg.substring(treelIdx + treelPrefix.length());
            int sep = tail.indexOf(' ');
            if (sep >= 0) {
                tail = tail.substring(0, sep);
            }
            if (tail.length() >= 10) {
                String idHex = tail.substring(0, 2) + ":" + tail.substring(2, 4) + ":" + tail.substring(4, 6);
                int psi = Integer.parseInt(tail.substring(6, 8), 16);
                int tempRaw = Integer.parseInt(tail.substring(8, 10), 16);
                int tempC = tempRaw > 65 ? tempRaw - 110 : 0;
                double kpa = psi * 6.89476;
                if (entry.name == null || entry.name.isEmpty()) {
                    entry.name = "JK/Treel TPMS (" + idHex + ")";
                }
                entry.isLikelyTpms = true;
                entry.lastReading = new TpmsReading(idHex, psi, true, tempC, true, -1);
                entry.tpmsReason = String.format(
                        Locale.US,
                        "JK/Treel iBeacon ID=%s | %d PSI (%.0f kPa) | Temp=%d°C",
                        idHex, psi, kpa, tempC
                );
                return;
            }
            entry.isLikelyTpms = true;
            entry.tpmsReason = "JK/Treel TPMS iBeacon (UUID ...FFE0)";
            return;
        }

        // 2. JK Tyre / Treel 0xFFE0 AES-128-ECB format (c.a.b):
        //    Bytes [15..30] of raw ScanRecord decrypted with "#@Trl2018-lespl$"
        String upperUuids = entry.serviceUuidsSummary.toUpperCase(Locale.US);
        if (upperUuids.contains("0XFFE0") || upperUuids.contains("0000FFE0")) {
            String shortId = entry.address != null && entry.address.length() >= 17
                    ? entry.address.substring(9)
                    : entry.address;
            TpmsReading reading = tryDecodeTreelFfe0Reading(shortId, entry.rawRecordHex);
            if (entry.name == null || entry.name.isEmpty()) {
                entry.name = "JK/Treel TPMS (" + shortId + ")";
            }
            entry.isLikelyTpms = true;
            if (reading != null) {
                entry.lastReading = reading;
                entry.tpmsReason = String.format(
                        Locale.US,
                        "JK/Treel 0xFFE0 | %s | %s | Batt=%d%%",
                        reading.hasPressure ? (reading.pressurePsi + " PSI") : "? PSI",
                        reading.hasTemp ? (reading.tempC + "°C") : "? °C",
                        reading.batteryPct
                );
            } else {
                entry.tpmsReason = "JK/Treel 0xFFE0 TPMS";
            }
            return;
        }

        String upperName = entry.name != null ? entry.name.toUpperCase(Locale.US) : "";
        for (String kw : STRONG_TPMS_KEYWORDS) {
            if (upperName.contains(kw)) {
                entry.isLikelyTpms = true;
                entry.tpmsReason = "Name matches \"" + kw + "\"";
                return;
            }
        }

        // Check for "JK" prefix or word boundary (common on JK Smart Tyre / Treel sensors)
        if (upperName.startsWith("JK ") || upperName.startsWith("JK-") || upperName.startsWith("JK_")) {
            entry.isLikelyTpms = true;
            entry.tpmsReason = "Name starts with \"JK\"";
            return;
        }

        // Check common TPMS service UUIDs (0xFBB0 used by many BLE TPMS sensors)
        if (upperUuids.contains("0XFBB0") || upperUuids.contains("0000FBB0")) {
            entry.isLikelyTpms = true;
            entry.tpmsReason = "TPMS Service UUID 0xFBB0";
            return;
        }

        entry.isLikelyTpms = false;
        entry.tpmsReason = "";
    }

    private static TpmsReading tryDecodeTreelFfe0Reading(String shortId, String rawRecordHex) {
        if (rawRecordHex == null || rawRecordHex.length() < 62) {
            return null;
        }
        try {
            byte[] enc = new byte[16];
            for (int i = 0; i < 16; i++) {
                int pos = (15 + i) * 2;
                enc[i] = (byte) Integer.parseInt(rawRecordHex.substring(pos, pos + 2), 16);
            }
            javax.crypto.Cipher cipher = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding");
            byte[] key = "#@Trl2018-lespl$".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            cipher.init(javax.crypto.Cipher.DECRYPT_MODE, new javax.crypto.spec.SecretKeySpec(key, "AES"));
            byte[] dec = cipher.doFinal(enc);

            int rawTemp = (dec[1] & 0xFF) | ((dec[2] & 0xFF) << 8);
            int tempC = -1;
            boolean tempValid = false;
            if (rawTemp != 0xFFFF) {
                int t = rawTemp <= 32768 ? (rawTemp / 100) : -((65536 - rawTemp) / 100);
                if (t >= -40 && t <= 125) {
                    tempC = t;
                    tempValid = true;
                }
            }

            int rawPress = (dec[3] & 0xFF) | ((dec[4] & 0xFF) << 8);
            int psi = -1;
            boolean pressValid = false;
            if (rawPress != 0xFFFF) {
                int p = Math.round(rawPress / 100.0f);
                if (p >= 0 && p <= 217) {
                    psi = p;
                    pressValid = true;
                }
            }

            int batt = Math.min(100, dec[5] & 0xFF);
            if (!pressValid && !tempValid) {
                return null;
            }
            return new TpmsReading(shortId, psi, pressValid, tempC, tempValid, batt);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String formatManufacturerData(SparseArray<byte[]> data) {
        if (data == null || data.size() == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < data.size(); i++) {
            if (i > 0) {
                sb.append(" | ");
            }
            int companyId = data.keyAt(i);
            byte[] payload = data.valueAt(i);
            sb.append(String.format(Locale.US, "0x%04X:", companyId));
            sb.append(payload != null ? toHex(payload) : "");
        }
        return sb.toString();
    }

    private static String formatServiceUuids(List<ParcelUuid> uuids) {
        if (uuids == null || uuids.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(uuids.size());
        for (ParcelUuid u : uuids) {
            if (u != null && u.getUuid() != null) {
                String full = u.getUuid().toString().toUpperCase(Locale.US);
                if (full.startsWith("0000") && full.endsWith("-0000-1000-8000-00805F9B34FB")) {
                    parts.add("0x" + full.substring(4, 8));
                } else {
                    parts.add(full);
                }
            }
        }
        return join(", ", parts);
    }

    private static String formatServiceData(Map<ParcelUuid, byte[]> serviceData) {
        if (serviceData == null || serviceData.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        int idx = 0;
        for (Map.Entry<ParcelUuid, byte[]> e : serviceData.entrySet()) {
            if (idx++ > 0) {
                sb.append(" | ");
            }
            String uuidStr = e.getKey() != null ? e.getKey().toString().toUpperCase(Locale.US) : "?";
            if (uuidStr.startsWith("0000") && uuidStr.endsWith("-0000-1000-8000-00805F9B34FB")) {
                uuidStr = "0x" + uuidStr.substring(4, 8);
            }
            sb.append(uuidStr).append(":").append(e.getValue() != null ? toHex(e.getValue()) : "");
        }
        return sb.toString();
    }

    private static String join(String sep, List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) {
                sb.append(sep);
            }
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    public static String toHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02X", b & 0xFF));
        }
        return sb.toString();
    }
}
