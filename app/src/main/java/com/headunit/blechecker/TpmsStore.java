package com.headunit.blechecker;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Persists 5-tyre (FL, FR, RL, RR, Stepney) JK Tyre / Treel sensor mappings,
 * alert thresholds, unit preferences, and last-known readings.
 */
public final class TpmsStore {

    public static final int SLOT_FL = 0;
    public static final int SLOT_FR = 1;
    public static final int SLOT_RL = 2;
    public static final int SLOT_RR = 3;
    public static final int SLOT_SPARE = 4;
    public static final int SLOT_COUNT = 5;

    private static final String PREFS_NAME = "jk_tpms_store";

    public static final class TyreSlot {
        public final int index;
        public final String defaultTitle;
        public String name;
        public String tagId; // Normalized uppercase hex without colons, e.g. CEAFD29D40E8 or 31AD04
        public int recommendedPsi;
        public int lowPsi;
        public int highPsi;
        public int highTempC;

        public int lastPressurePsi = -1;
        public int lastTempC = Integer.MIN_VALUE;
        public int lastBatteryPct = -1;
        public long lastUpdatedMs = 0L;

        public TyreSlot(int index, String defaultTitle) {
            this.index = index;
            this.defaultTitle = defaultTitle;
            this.name = defaultTitle;
            this.tagId = "";
            this.recommendedPsi = 34;
            this.lowPsi = 29;
            this.highPsi = 39;
            this.highTempC = 60;
        }

        public boolean isPaired() {
            return tagId != null && !tagId.trim().isEmpty();
        }

        public boolean hasReading() {
            return lastPressurePsi >= 0;
        }

        public String formattedTagId() {
            String n = normalizeId(tagId);
            if (n.length() == 12) {
                return n.substring(0, 2) + ":" + n.substring(2, 4) + ":" + n.substring(4, 6) + ":"
                        + n.substring(6, 8) + ":" + n.substring(8, 10) + ":" + n.substring(10, 12);
            }
            if (n.length() == 6) {
                return n.substring(0, 2) + ":" + n.substring(2, 4) + ":" + n.substring(4, 6);
            }
            return n;
        }

        public boolean isAlert() {
            if (!hasReading()) {
                return false;
            }
            if (lastPressurePsi < lowPsi || lastPressurePsi > highPsi) {
                return true;
            }
            return lastTempC != Integer.MIN_VALUE && lastTempC > highTempC;
        }

        public String statusLabel() {
            if (!isPaired()) {
                return "Unpaired";
            }
            if (!hasReading()) {
                return "Waiting...";
            }
            if (lastPressurePsi < lowPsi) {
                return "Low Pressure";
            }
            if (lastPressurePsi > highPsi) {
                return "High Pressure";
            }
            if (lastTempC != Integer.MIN_VALUE && lastTempC > highTempC) {
                return "High Temp";
            }
            return "Normal";
        }
    }

    public static final class DiscoveredSensor {
        public final String mac;
        public final String shortId;
        public int pressurePsi;
        public boolean hasPressure;
        public int tempC;
        public boolean hasTemp;
        public int batteryPct;
        public int rssi;
        public int packetCount;
        public long lastSeenMs;

        public DiscoveredSensor(String mac, String shortId) {
            this.mac = mac;
            this.shortId = shortId;
        }
    }

    public static final String SOURCE_AUTO = "AUTO";
    public static final String SOURCE_USB = "USB";
    public static final String SOURCE_NATIVE = "NATIVE";

    public static final String CAR_SPORTS = "SPORTS";
    public static final String CAR_SEDAN = "SEDAN";
    public static final String CAR_SUV = "SUV";
    public static final String CAR_CROSSOVER = "CROSSOVER";
    public static final String CAR_COMPACT_SUV = "COMPACT_SUV";
    public static final String CAR_RED_SPORTS = "RED_SPORTS";
    public static final String CAR_RED_SUV = "RED_SUV";
    public static final String CAR_BLUE_SUV = "BLUE_SUV";
    public static final String CAR_BLUE_SEDAN = "BLUE_SEDAN";
    public static final String CAR_WHITE_CROSS = "WHITE_CROSS";
    public static final String CAR_WHITE_SEDAN = "WHITE_SEDAN";
    public static final String CAR_BLACK_SEDAN = "BLACK_SEDAN";
    public static final String CAR_BLACK_SUV = "BLACK_SUV";
    public static final String CAR_GREEN_COUPE = "GREEN_COUPE";
    public static final String CAR_GREEN_SUV = "GREEN_SUV";

    public static final String CAR_SIZE_SMALL = "SMALL";
    public static final String CAR_SIZE_MEDIUM = "MEDIUM";
    public static final String CAR_SIZE_LARGE = "LARGE";

    public static final String COLOR_WHITE = "WHITE";
    public static final String COLOR_BLACK = "BLACK";
    public static final String COLOR_RED = "RED";
    public static final String COLOR_BLUE = "BLUE";

    public interface DataListener {
        void onTpmsDataUpdated();
    }

    private static TpmsStore instance;

    public static synchronized TpmsStore getInstance(Context context) {
        if (instance == null) {
            instance = new TpmsStore(context);
        }
        return instance;
    }

    private final Context appContext;
    private final SharedPreferences prefs;
    private final TyreSlot[] slots = new TyreSlot[SLOT_COUNT];
    private final Map<String, DiscoveredSensor> discovered = new LinkedHashMap<>();
    private final List<DataListener> listeners = new ArrayList<>();

    public String vehicleName = "TPMS";
    public String pressureUnit = "PSI"; // PSI, BAR, kPa
    public String tempUnit = "C";       // C, F
    public String btSource = SOURCE_AUTO; // AUTO, USB, NATIVE
    public String carStyle = CAR_SPORTS;
    public String carSize = CAR_SIZE_LARGE;
    public String carColor = COLOR_WHITE;
    public boolean alertsEnabled = true;
    public long alertsSuppressedUntilMs = 0L;
    public boolean alertsMutedUntilBoot = false;
    public boolean autoStartOnBoot = true;

    public TpmsStore(Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        slots[SLOT_FL] = new TyreSlot(SLOT_FL, "Front Left");
        slots[SLOT_FR] = new TyreSlot(SLOT_FR, "Front Right");
        slots[SLOT_RL] = new TyreSlot(SLOT_RL, "Rear Left");
        slots[SLOT_RR] = new TyreSlot(SLOT_RR, "Rear Right");
        slots[SLOT_SPARE] = new TyreSlot(SLOT_SPARE, "Stepney");
        load();
    }

    public synchronized void addListener(DataListener l) {
        if (l != null && !listeners.contains(l)) {
            listeners.add(l);
        }
    }

    public synchronized void removeListener(DataListener l) {
        listeners.remove(l);
    }

    public void notifyListeners() {
        List<DataListener> copy;
        synchronized (this) {
            copy = new ArrayList<>(listeners);
        }
        for (DataListener l : copy) {
            l.onTpmsDataUpdated();
        }
    }

    public boolean isAlertPopupAllowedNow() {
        return alertsEnabled && !alertsMutedUntilBoot && System.currentTimeMillis() >= alertsSuppressedUntilMs;
    }

    public synchronized void setAlertsMutedUntilBoot(boolean muted) {
        this.alertsMutedUntilBoot = muted;
        int bootCount = getBootCount();
        prefs.edit()
                .putBoolean("alerts_muted_until_boot", muted)
                .putInt("alerts_muted_boot_count", bootCount)
                .apply();
    }

    private int getBootCount() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            try {
                return android.provider.Settings.Global.getInt(
                        appContext.getContentResolver(),
                        android.provider.Settings.Global.BOOT_COUNT,
                        -1
                );
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    public static String normalizeId(String raw) {
        if (raw == null) {
            return "";
        }
        return raw.replace(":", "").replace("-", "").replace(" ", "").trim().toUpperCase(Locale.US);
    }

    public synchronized void load() {
        vehicleName = prefs.getString("vehicle_name", "TPMS");
        pressureUnit = prefs.getString("pressure_unit", "PSI");
        tempUnit = prefs.getString("temp_unit", "C");
        btSource = prefs.getString("bt_source", SOURCE_AUTO);
        carStyle = prefs.getString("car_style", CAR_SPORTS);
        carSize = prefs.getString("car_size", CAR_SIZE_LARGE);
        carColor = prefs.getString("car_color", COLOR_WHITE);
        alertsEnabled = prefs.getBoolean("alerts_enabled", true);
        alertsSuppressedUntilMs = prefs.getLong("alerts_suppressed_until_ms", 0L);
        alertsMutedUntilBoot = prefs.getBoolean("alerts_muted_until_boot", false);
        int savedBootCount = prefs.getInt("alerts_muted_boot_count", -1);
        int currBootCount = getBootCount();
        if (alertsMutedUntilBoot && savedBootCount >= 0 && currBootCount >= 0 && savedBootCount != currBootCount) {
            alertsMutedUntilBoot = false;
            prefs.edit().putBoolean("alerts_muted_until_boot", false).apply();
        }
        autoStartOnBoot = prefs.getBoolean("auto_start_boot", true);

        for (int i = 0; i < SLOT_COUNT; i++) {
            TyreSlot s = slots[i];
            String p = "slot_" + i + "_";
            s.name = prefs.getString(p + "name", s.defaultTitle);
            s.tagId = prefs.getString(p + "tag", "");
            s.recommendedPsi = prefs.getInt(p + "rec_psi", 34);
            s.lowPsi = prefs.getInt(p + "low_psi", 29);
            s.highPsi = prefs.getInt(p + "high_psi", 39);
            s.highTempC = prefs.getInt(p + "high_temp", 60);
            s.lastPressurePsi = prefs.getInt(p + "last_psi", -1);
            s.lastTempC = prefs.getInt(p + "last_temp", Integer.MIN_VALUE);
            s.lastBatteryPct = prefs.getInt(p + "last_batt", -1);
            s.lastUpdatedMs = prefs.getLong(p + "last_ms", 0L);
        }
    }

    public synchronized void saveSettings() {
        prefs.edit()
                .putString("vehicle_name", vehicleName)
                .putString("pressure_unit", pressureUnit)
                .putString("temp_unit", tempUnit)
                .putString("bt_source", btSource)
                .putString("car_style", carStyle)
                .putString("car_size", carSize)
                .putString("car_color", carColor)
                .putBoolean("alerts_enabled", alertsEnabled)
                .putLong("alerts_suppressed_until_ms", alertsSuppressedUntilMs)
                .putBoolean("alerts_muted_until_boot", alertsMutedUntilBoot)
                .putBoolean("auto_start_boot", autoStartOnBoot)
                .apply();
    }

    public synchronized void saveSlot(int index) {
        if (index < 0 || index >= SLOT_COUNT) {
            return;
        }
        TyreSlot s = slots[index];
        String p = "slot_" + index + "_";
        prefs.edit()
                .putString(p + "name", s.name)
                .putString(p + "tag", normalizeId(s.tagId))
                .putInt(p + "rec_psi", s.recommendedPsi)
                .putInt(p + "low_psi", s.lowPsi)
                .putInt(p + "high_psi", s.highPsi)
                .putInt(p + "high_temp", s.highTempC)
                .putInt(p + "last_psi", s.lastPressurePsi)
                .putInt(p + "last_temp", s.lastTempC)
                .putInt(p + "last_batt", s.lastBatteryPct)
                .putLong(p + "last_ms", s.lastUpdatedMs)
                .apply();
    }

    public synchronized void applyThresholdsToAll(int recPsi, int lowPsi, int highPsi, int highTempC) {
        for (int i = 0; i < SLOT_COUNT; i++) {
            TyreSlot s = slots[i];
            s.recommendedPsi = recPsi;
            s.lowPsi = lowPsi;
            s.highPsi = highPsi;
            s.highTempC = highTempC;
            saveSlot(i);
        }
    }

    public synchronized TyreSlot getSlot(int index) {
        return slots[index];
    }

    public synchronized List<DiscoveredSensor> getDiscoveredSensors() {
        return new ArrayList<>(discovered.values());
    }

    /**
     * Ingests a parsed BLE scan entry and updates both discovered sensors and any matching paired tyre slot.
     * Returns true if a paired tyre slot was updated.
     */
    public synchronized boolean ingestBleEntry(TpmsDetector.BleDeviceEntry entry) {
        if (entry == null || !entry.isLikelyTpms || entry.lastReading == null) {
            return false;
        }
        TpmsDetector.TpmsReading r = entry.lastReading;
        String normMac = normalizeId(entry.address);
        String normShort = normalizeId(r.sensorId);
        if (normShort.isEmpty() && normMac.length() >= 6) {
            normShort = normMac.substring(normMac.length() - 6);
        }

        DiscoveredSensor ds = discovered.get(normMac);
        if (ds == null) {
            ds = new DiscoveredSensor(entry.address, normShort);
            discovered.put(normMac, ds);
        }
        if (r.hasPressure) {
            ds.pressurePsi = r.pressurePsi;
            ds.hasPressure = true;
        }
        if (r.hasTemp) {
            ds.tempC = r.tempC;
            ds.hasTemp = true;
        }
        if (r.batteryPct >= 0) {
            ds.batteryPct = r.batteryPct;
        }
        ds.rssi = entry.lastRssi;
        ds.packetCount++;
        ds.lastSeenMs = System.currentTimeMillis();

        boolean matchedSlot = false;
        for (int i = 0; i < SLOT_COUNT; i++) {
            TyreSlot s = slots[i];
            String paired = normalizeId(s.tagId);
            if (paired.isEmpty()) {
                continue;
            }
            if (paired.equals(normMac)
                    || (!normShort.isEmpty() && paired.equals(normShort))
                    || (paired.length() >= 6 && normMac.endsWith(paired))
                    || (normMac.length() >= 6 && paired.endsWith(normMac))) {
                if (r.hasPressure) {
                    s.lastPressurePsi = r.pressurePsi;
                }
                if (r.hasTemp) {
                    s.lastTempC = r.tempC;
                }
                if (r.batteryPct >= 0) {
                    s.lastBatteryPct = r.batteryPct;
                }
                s.lastUpdatedMs = ds.lastSeenMs;
                saveSlot(i);
                matchedSlot = true;
            }
        }
        return matchedSlot;
    }

    public String formatPressure(int psi) {
        if (psi < 0) {
            return "--";
        }
        if ("BAR".equals(pressureUnit)) {
            return String.format(Locale.US, "%.2f", psi * 0.0689476);
        }
        if ("kPa".equals(pressureUnit)) {
            return String.format(Locale.US, "%.0f", psi * 6.89476);
        }
        return String.valueOf(psi);
    }

    public String pressureUnitLabel() {
        if ("BAR".equals(pressureUnit)) {
            return "Bar";
        }
        if ("kPa".equals(pressureUnit)) {
            return "kPa";
        }
        return "psi";
    }

    public String formatTemp(int tempC) {
        if (tempC == Integer.MIN_VALUE) {
            return "--";
        }
        if ("F".equals(tempUnit)) {
            int f = Math.round((tempC * 9.0f / 5.0f) + 32.0f);
            return f + " °F";
        }
        return tempC + " °C";
    }

    public String formatTempValueOnly(int tempC) {
        if (tempC == Integer.MIN_VALUE) {
            return "--";
        }
        if ("F".equals(tempUnit)) {
            return String.valueOf(Math.round((tempC * 9.0f / 5.0f) + 32.0f));
        }
        return String.valueOf(tempC);
    }

    public static String formatRelativeAge(long timestampMs) {
        if (timestampMs <= 0L) {
            return "Not received";
        }
        long diffSec = Math.max(0L, (System.currentTimeMillis() - timestampMs) / 1000L);
        if (diffSec < 5) {
            return "Just now";
        }
        if (diffSec < 60) {
            return diffSec + " sec ago";
        }
        long diffMin = diffSec / 60L;
        if (diffMin < 60) {
            return diffMin + " min ago";
        }
        long diffHr = diffMin / 60L;
        if (diffHr < 24) {
            return diffHr + " hr ago";
        }
        long diffDays = diffHr / 24L;
        return diffDays + " day ago";
    }

    public synchronized String exportMappingsJson() throws org.json.JSONException {
        org.json.JSONObject root = new org.json.JSONObject();
        root.put("version", 1);
        root.put("vehicleName", vehicleName);
        root.put("pressureUnit", pressureUnit);
        root.put("tempUnit", tempUnit);
        root.put("btSource", btSource);
        root.put("carStyle", carStyle);
        root.put("carSize", carSize);
        root.put("carColor", carColor);
        root.put("alertsEnabled", alertsEnabled);
        root.put("autoStartOnBoot", autoStartOnBoot);

        org.json.JSONArray arr = new org.json.JSONArray();
        for (int i = 0; i < SLOT_COUNT; i++) {
            TyreSlot s = slots[i];
            org.json.JSONObject item = new org.json.JSONObject();
            item.put("index", s.index);
            item.put("name", s.name);
            item.put("tagId", normalizeId(s.tagId));
            item.put("recommendedPsi", s.recommendedPsi);
            item.put("lowPsi", s.lowPsi);
            item.put("highPsi", s.highPsi);
            item.put("highTempC", s.highTempC);
            arr.put(item);
        }
        root.put("tyres", arr);
        return root.toString(2);
    }

    public synchronized int importMappingsJson(String jsonText) throws org.json.JSONException {
        org.json.JSONObject root = new org.json.JSONObject(jsonText);
        if (root.has("vehicleName")) {
            String vn = root.optString("vehicleName", "").trim();
            if (!vn.isEmpty()) {
                vehicleName = vn;
            }
        }
        if (root.has("pressureUnit")) {
            pressureUnit = root.optString("pressureUnit", pressureUnit);
        }
        if (root.has("tempUnit")) {
            tempUnit = root.optString("tempUnit", tempUnit);
        }
        if (root.has("btSource")) {
            btSource = root.optString("btSource", btSource);
        }
        if (root.has("carStyle")) {
            carStyle = root.optString("carStyle", carStyle);
        }
        if (root.has("carSize")) {
            carSize = root.optString("carSize", carSize);
        }
        if (root.has("carColor")) {
            carColor = root.optString("carColor", carColor);
        }
        if (root.has("alertsEnabled")) {
            alertsEnabled = root.optBoolean("alertsEnabled", alertsEnabled);
        }
        if (root.has("autoStartOnBoot")) {
            autoStartOnBoot = root.optBoolean("autoStartOnBoot", autoStartOnBoot);
        }
        saveSettings();

        int importedCount = 0;
        org.json.JSONArray arr = root.optJSONArray("tyres");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    continue;
                }
                int idx = item.optInt("index", i);
                if (idx < 0 || idx >= SLOT_COUNT) {
                    continue;
                }
                TyreSlot s = slots[idx];
                String newName = item.optString("name", "").trim();
                if (!newName.isEmpty()) {
                    s.name = newName;
                }
                String newTag = normalizeId(item.optString("tagId", ""));
                if (!newTag.equals(s.tagId)) {
                    s.tagId = newTag;
                    s.lastPressurePsi = -1;
                    s.lastTempC = Integer.MIN_VALUE;
                    s.lastBatteryPct = -1;
                    s.lastUpdatedMs = 0L;
                }
                s.recommendedPsi = item.optInt("recommendedPsi", s.recommendedPsi);
                s.lowPsi = item.optInt("lowPsi", s.lowPsi);
                s.highPsi = item.optInt("highPsi", s.highPsi);
                s.highTempC = item.optInt("highTempC", s.highTempC);
                saveSlot(idx);
                if (!newTag.isEmpty()) {
                    importedCount++;
                }
            }
        }
        return importedCount;
    }
}
