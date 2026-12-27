package com.headunit.blechecker;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Topway-themed 5-tyre (FL, FR, RL, RR, Stepney) JK Tyre / Treel TPMS dashboard.
 * Delegates continuous scanning to TpmsMonitorService so overlay alerts work over CarPlay & any app.
 */
public class TpmsDashboardActivity extends Activity {

    private static final int REQ_BT_PERMS = 101;
    private static final int REQ_EXPORT_JSON = 102;
    private static final int REQ_IMPORT_JSON = 103;
    private static final int REQ_STORAGE_IMPORT = 104;
    private static final int REQ_STORAGE_EXPORT = 105;

    private static final class CarOption {
        final String styleKey;
        final String label;
        final int drawableRes;

        CarOption(String styleKey, String label, int drawableRes) {
            this.styleKey = styleKey;
            this.label = label;
            this.drawableRes = drawableRes;
        }
    }

    private static final CarOption[] CAR_OPTIONS = new CarOption[]{
            new CarOption(TpmsStore.CAR_SPORTS, "Grey Sports", R.drawable.ref_vehicle_car4),
            new CarOption(TpmsStore.CAR_SEDAN, "Silver Sedan", R.drawable.car_photo_sedan),
            new CarOption(TpmsStore.CAR_SUV, "Silver SUV", R.drawable.car_photo_suv),
            new CarOption(TpmsStore.CAR_CROSSOVER, "Silver Cross", R.drawable.car_photo_crossover),
            new CarOption(TpmsStore.CAR_COMPACT_SUV, "Silver Compact", R.drawable.car_photo_compact),
            new CarOption(TpmsStore.CAR_RED_SPORTS, "Red Coupe", R.drawable.car_photo_red_sports),
            new CarOption(TpmsStore.CAR_RED_SUV, "Red SUV", R.drawable.car_photo_red_suv),
            new CarOption(TpmsStore.CAR_BLUE_SUV, "Blue SUV", R.drawable.car_photo_blue_suv),
            new CarOption(TpmsStore.CAR_BLUE_SEDAN, "Blue Sedan", R.drawable.car_photo_blue_sedan),
            new CarOption(TpmsStore.CAR_WHITE_CROSS, "Pearl Cross", R.drawable.car_photo_white_cross),
            new CarOption(TpmsStore.CAR_WHITE_SEDAN, "Pearl Sedan", R.drawable.car_photo_white_sedan),
            new CarOption(TpmsStore.CAR_BLACK_SEDAN, "Black Sedan", R.drawable.car_photo_black_sedan),
            new CarOption(TpmsStore.CAR_BLACK_SUV, "Black SUV", R.drawable.car_photo_black_suv),
            new CarOption(TpmsStore.CAR_GREEN_COUPE, "Green Coupe", R.drawable.car_photo_green_coupe),
            new CarOption(TpmsStore.CAR_GREEN_SUV, "Green SUV", R.drawable.car_photo_green_suv)
    };

    private TpmsStore store;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean promptedOverlayThisSession = false;

    private TextView tvVehicleBadge;
    private View carStageContainer;
    private ImageView ivCarBody;
    private ImageView ivCarOverlay;

    private final View[] cardViews = new View[TpmsStore.SLOT_COUNT];

    private final TpmsStore.DataListener storeListener = () -> handler.post(this::renderAllTyres);

    private final Runnable uiTicker = new Runnable() {
        @Override
        public void run() {
            renderAllTyres();
            handler.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        setContentView(R.layout.activity_tpms_dashboard);

        store = TpmsStore.getInstance(this);

        tvVehicleBadge = findViewById(R.id.tv_vehicle_badge);
        carStageContainer = findViewById(R.id.car_stage_container);
        ivCarBody = findViewById(R.id.iv_car_body);
        ivCarOverlay = findViewById(R.id.iv_car_overlay);

        cardViews[TpmsStore.SLOT_FL] = findViewById(R.id.card_fl);
        cardViews[TpmsStore.SLOT_FR] = findViewById(R.id.card_fr);
        cardViews[TpmsStore.SLOT_RL] = findViewById(R.id.card_rl);
        cardViews[TpmsStore.SLOT_RR] = findViewById(R.id.card_rr);
        cardViews[TpmsStore.SLOT_SPARE] = findViewById(R.id.card_spare);

        for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
            final int slotIdx = i;
            if (cardViews[i] != null) {
                cardViews[i].setOnLongClickListener(v -> {
                    showEditTyreDialog(slotIdx);
                    return true;
                });
            }
        }

        findViewById(R.id.btn_settings).setOnClickListener(v -> showSettingsMenu());

        renderCarAppearance();
        renderAllTyres();
        updateHeader();
    }

    @Override
    protected void onStart() {
        super.onStart();
        TpmsAlertOverlayManager.getInstance().onAppStarted();
    }

    @Override
    protected void onResume() {
        super.onResume();
        store.load();
        store.addListener(storeListener);
        renderCarAppearance();
        renderAllTyres();
        handler.removeCallbacks(uiTicker);
        handler.post(uiTicker);
        ensureScanRunning(true);
        if (store.alertsEnabled && !TpmsAlertOverlayManager.canShowOverlay(this) && !promptedOverlayThisSession) {
            promptedOverlayThisSession = true;
            promptOverlayPermission();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        store.removeListener(storeListener);
        handler.removeCallbacks(uiTicker);
    }

    @Override
    protected void onStop() {
        super.onStop();
        TpmsAlertOverlayManager.getInstance().onAppStopped();
    }

    private void openDebugPanel() {
        TpmsMonitorService.stopMonitoring(this);
        startActivity(new Intent(this, MainActivity.class));
    }

    private void ensureScanRunning(boolean silent) {
        boolean needsNativePerms = TpmsStore.SOURCE_NATIVE.equals(store.btSource)
                || (TpmsStore.SOURCE_AUTO.equals(store.btSource)
                && UsbBleHciScanner.findBluetoothDongles(this).isEmpty()
                && UsbBleHciScanner.findRealtekModeSwitchDevice(this) == null);
        if (needsNativePerms && !hasNativeBlePermissions()) {
            if (!silent) {
                requestNativeBlePermissions();
                return;
            }
        }
        TpmsMonitorService.startMonitoring(this);
    }

    private void promptOverlayPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || TpmsAlertOverlayManager.canShowOverlay(this)) {
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Allow TPMS Alert Popups")
                .setMessage("Enable 'Display over other apps' so tyre pressure & temperature warnings pop up over CarPlay, Navigation, and other apps.")
                .setPositiveButton("Allow", (d, w) -> openOverlayPermissionSettings())
                .setNegativeButton("Later", null)
                .show();
    }

    private void openOverlayPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            return;
        }
        try {
            Intent i = new Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())
            );
            startActivity(i);
        } catch (Throwable t) {
            Toast.makeText(this, "Enable Display over other apps in Android Settings", Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasNativeBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    private void requestNativeBlePermissions() {
        List<String> perms = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_SCAN);
            perms.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        perms.add(Manifest.permission.ACCESS_FINE_LOCATION);
        requestPermissions(perms.toArray(new String[0]), REQ_BT_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_BT_PERMS && hasNativeBlePermissions()) {
            TpmsMonitorService.restartMonitoring(this);
        } else if (requestCode == REQ_STORAGE_IMPORT) {
            openInternalImportPicker();
        } else if (requestCode == REQ_STORAGE_EXPORT) {
            openInternalExportPicker();
        }
    }

    private void updateHeader() {
        if (tvVehicleBadge != null) {
            tvVehicleBadge.setText(store.vehicleName);
        }
    }

    private void renderCarAppearance() {
        if (ivCarBody == null) {
            return;
        }
        if (ivCarOverlay != null) {
            ivCarOverlay.setVisibility(View.GONE);
        }
        ivCarBody.clearColorFilter();
        int resId = CAR_OPTIONS[0].drawableRes;
        for (CarOption opt : CAR_OPTIONS) {
            if (opt.styleKey.equals(store.carStyle)) {
                resId = opt.drawableRes;
                break;
            }
        }
        ivCarBody.setImageResource(resId);
        if (carStageContainer != null) {
            float scale = 1.0f;
            if (TpmsStore.CAR_SIZE_SMALL.equals(store.carSize)) {
                scale = 0.62f;
            } else if (TpmsStore.CAR_SIZE_MEDIUM.equals(store.carSize)) {
                scale = 0.80f;
            }
            carStageContainer.setScaleX(scale);
            carStageContainer.setScaleY(scale);
        }
    }

    private void showSettingsMenu() {
        boolean scanning = TpmsMonitorService.isScanning();
        String[] options = new String[]{
                "ID Code Pair (5 Tyres)",
                "Vehicle, Car Image & TPMS Setup",
                "Export ID Mappings (JSON)",
                "Import ID Mappings (JSON)",
                scanning ? "Stop TPMS Scan" : "Start TPMS Scan",
                "Debug Panel"
        };
        new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        showPairMenuDialog();
                    } else if (which == 1) {
                        showSetupDialog();
                    } else if (which == 2) {
                        exportMappingsToFile();
                    } else if (which == 3) {
                        importMappingsFromFile();
                    } else if (which == 4) {
                        if (scanning) {
                            TpmsMonitorService.stopMonitoring(this);
                        } else {
                            ensureScanRunning(false);
                        }
                    } else if (which == 5) {
                        openDebugPanel();
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    private boolean ensureLegacyStoragePermission(int requestCode) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            boolean hasRead = checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            boolean hasWrite = checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
            if (!hasRead || !hasWrite) {
                requestPermissions(new String[]{
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                }, requestCode);
                return false;
            }
        }
        return true;
    }

    private void exportMappingsToFile() {
        if (ensureLegacyStoragePermission(REQ_STORAGE_EXPORT)) {
            openInternalExportPicker();
        }
    }

    private void openInternalExportPicker() {
        Intent sysIntent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        sysIntent.addCategory(Intent.CATEGORY_OPENABLE);
        sysIntent.setType("application/json");
        sysIntent.putExtra(Intent.EXTRA_TITLE, "jk_tpms_mappings.json");
        Runnable sysFallback = sysIntent.resolveActivity(getPackageManager()) != null
                ? () -> startActivityForResult(sysIntent, REQ_EXPORT_JSON)
                : null;

        InternalFilePicker.showExportPicker(this, "jk_tpms_mappings.json", file -> {
            try (java.io.FileOutputStream fos = new java.io.FileOutputStream(file)) {
                exportMappingsToStream(fos);
                Toast.makeText(this, "Exported to " + file.getAbsolutePath(), Toast.LENGTH_LONG).show();
            } catch (Throwable t) {
                Toast.makeText(this, "Export failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, sysFallback);
    }

    private void importMappingsFromFile() {
        if (ensureLegacyStoragePermission(REQ_STORAGE_IMPORT)) {
            openInternalImportPicker();
        }
    }

    private void openInternalImportPicker() {
        Intent sysIntent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        sysIntent.addCategory(Intent.CATEGORY_OPENABLE);
        sysIntent.setType("*/*");
        sysIntent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"application/json", "text/plain"});
        Runnable sysFallback = sysIntent.resolveActivity(getPackageManager()) != null
                ? () -> startActivityForResult(sysIntent, REQ_IMPORT_JSON)
                : null;

        InternalFilePicker.showImportPicker(this, file -> {
            try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                importMappingsFromStream(fis);
            } catch (Throwable t) {
                Toast.makeText(this, "Import failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }, sysFallback);
    }

    private void exportMappingsToStream(java.io.OutputStream os) throws Exception {
        String json = store.exportMappingsJson();
        os.write(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void importMappingsFromStream(java.io.InputStream is) throws Exception {
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) {
            baos.write(buf, 0, n);
        }
        String json = new String(baos.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        int count = store.importMappingsJson(json);
        renderCarAppearance();
        renderAllTyres();
        updateHeader();
        Toast.makeText(this, "Imported " + count + " tyre ID mapping(s)", Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        android.net.Uri uri = data.getData();
        if (requestCode == REQ_EXPORT_JSON) {
            try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                if (os == null) {
                    throw new java.io.IOException("OutputStream is null");
                }
                exportMappingsToStream(os);
                Toast.makeText(this, "Exported ID mappings JSON", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(this, "Export failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else if (requestCode == REQ_IMPORT_JSON) {
            try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                if (is == null) {
                    throw new java.io.IOException("InputStream is null");
                }
                importMappingsFromStream(is);
            } catch (Throwable t) {
                Toast.makeText(this, "Import failed: " + t.getMessage(), Toast.LENGTH_LONG).show();
            }
        }
    }

    private void renderAllTyres() {
        if (tvVehicleBadge != null) {
            tvVehicleBadge.setText(store.vehicleName);
        }
        for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
            renderTyreCard(cardViews[i], store.getSlot(i));
        }
    }

    private void renderTyreCard(View card, TpmsStore.TyreSlot slot) {
        if (card == null || slot == null) {
            return;
        }
        if (card instanceof LinearLayout) {
            int grav = (slot.index == TpmsStore.SLOT_FL || slot.index == TpmsStore.SLOT_RL)
                    ? Gravity.END
                    : (slot.index == TpmsStore.SLOT_SPARE ? Gravity.CENTER_HORIZONTAL : Gravity.START);
            ((LinearLayout) card).setGravity(grav);
        }

        TextView tvTitle = card.findViewById(R.id.tv_tyre_title);
        TextView tvBatt = card.findViewById(R.id.tv_tyre_batt);
        ValueStatusView tvPress = card.findViewById(R.id.tv_tyre_pressure);
        ValueStatusView tvTemp = card.findViewById(R.id.tv_tyre_temp);
        TextView tvSep = card.findViewById(R.id.tv_tyre_sep);
        TextView tvStatus = card.findViewById(R.id.tv_tyre_status);

        boolean isSpare = (slot.index == TpmsStore.SLOT_SPARE);
        tvPress.setSizesPx(
                getResources().getDimensionPixelSize(isSpare ? R.dimen.tpms_spare_press_value_size : R.dimen.tpms_press_value_size),
                getResources().getDimensionPixelSize(isSpare ? R.dimen.tpms_spare_press_unit_size : R.dimen.tpms_press_unit_size)
        );
        int tempValPx = getResources().getDimensionPixelSize(isSpare ? R.dimen.tpms_spare_temp_value_size : R.dimen.tpms_temp_value_size);
        tvTemp.setSizesPx(
                tempValPx,
                getResources().getDimensionPixelSize(isSpare ? R.dimen.tpms_spare_temp_unit_size : R.dimen.tpms_temp_unit_size)
        );
        if (tvSep != null) {
            tvSep.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, tempValPx);
        }

        tvTitle.setText(slot.name);
        if (slot.lastBatteryPct >= 0) {
            tvBatt.setVisibility(View.VISIBLE);
            tvBatt.setText(slot.lastBatteryPct + "%");
        } else {
            tvBatt.setVisibility(View.GONE);
        }

        String pUnit = " " + store.pressureUnitLabel();
        if (!slot.isPaired()) {
            tvPress.setStatus(ValueStatusView.STATUS_DIM);
            tvPress.setValueAndUnit("--", pUnit);
            tvTemp.setStatus(ValueStatusView.STATUS_DIM);
            tvTemp.setValueAndUnit("--", " °" + store.tempUnit);
            tvStatus.setText("Hold to pair");
            tvStatus.setTextColor(Color.parseColor("#94A3B8"));
        } else if (!slot.hasReading()) {
            tvPress.setStatus(ValueStatusView.STATUS_DIM);
            tvPress.setValueAndUnit("--", pUnit);
            tvTemp.setStatus(ValueStatusView.STATUS_DIM);
            tvTemp.setValueAndUnit("--", " °" + store.tempUnit);
            tvStatus.setText("Waiting • " + slot.formattedTagId());
            tvStatus.setTextColor(Color.parseColor("#CBD5E1"));
        } else {
            boolean pressAlert = slot.lastPressurePsi < slot.lowPsi || slot.lastPressurePsi > slot.highPsi;
            boolean tempAlert = slot.lastTempC != Integer.MIN_VALUE && slot.lastTempC > slot.highTempC;
            boolean anyAlert = pressAlert || tempAlert;

            tvPress.setStatus(pressAlert ? ValueStatusView.STATUS_WARN : ValueStatusView.STATUS_NORMAL);
            tvPress.setValueAndUnit(store.formatPressure(slot.lastPressurePsi), pUnit);

            String tempVal = slot.lastTempC == Integer.MIN_VALUE ? "--" : store.formatTempValueOnly(slot.lastTempC);
            tvTemp.setStatus(tempAlert ? ValueStatusView.STATUS_WARN : ValueStatusView.STATUS_NORMAL);
            tvTemp.setValueAndUnit(tempVal, " °" + store.tempUnit);

            tvStatus.setText(slot.statusLabel() + " • " + TpmsStore.formatRelativeAge(slot.lastUpdatedMs));
            tvStatus.setTextColor(anyAlert ? Color.parseColor("#F76B1C") : Color.parseColor("#CBD5E1"));
        }
    }

    private void showPairMenuDialog() {
        String[] items = new String[TpmsStore.SLOT_COUNT];
        for (int i = 0; i < TpmsStore.SLOT_COUNT; i++) {
            TpmsStore.TyreSlot s = store.getSlot(i);
            items[i] = s.name + "  —  " + (s.isPaired() ? s.formattedTagId() : "Tap to Pair");
        }
        new AlertDialog.Builder(this)
                .setTitle("ID Code Pair (5 Tyres)")
                .setItems(items, (d, which) -> showEditTyreDialog(which))
                .setNegativeButton("Close", null)
                .show();
    }

    private void showEditTyreDialog(int slotIndex) {
        TpmsStore.TyreSlot slot = store.getSlot(slotIndex);
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_edit_tyre, null);

        EditText etName = view.findViewById(R.id.et_tyre_name);
        EditText etTag = view.findViewById(R.id.et_tag_id);
        EditText etRec = view.findViewById(R.id.et_rec_psi);
        EditText etLow = view.findViewById(R.id.et_low_psi);
        EditText etHigh = view.findViewById(R.id.et_high_psi);
        EditText etTemp = view.findViewById(R.id.et_high_temp);
        CheckBox cbAll = view.findViewById(R.id.cb_apply_all);
        Button btnPick = view.findViewById(R.id.btn_pick_sensor);

        etName.setText(slot.name);
        etTag.setText(slot.tagId);
        etRec.setText(String.valueOf(slot.recommendedPsi));
        etLow.setText(String.valueOf(slot.lowPsi));
        etHigh.setText(String.valueOf(slot.highPsi));
        etTemp.setText(String.valueOf(slot.highTempC));

        btnPick.setOnClickListener(v -> {
            List<TpmsStore.DiscoveredSensor> sensors = store.getDiscoveredSensors();
            if (sensors.isEmpty()) {
                Toast.makeText(this, "No JK/Treel sensors detected yet. Ensure USB TPMS is scanning.", Toast.LENGTH_LONG).show();
                return;
            }
            String[] labels = new String[sensors.size()];
            for (int i = 0; i < sensors.size(); i++) {
                TpmsStore.DiscoveredSensor ds = sensors.get(i);
                labels[i] = String.format(
                        Locale.US,
                        "%s (ID %s)  |  %s  |  %s  (%ddBm)",
                        ds.mac,
                        ds.shortId,
                        ds.hasPressure ? (ds.pressurePsi + " PSI") : "? PSI",
                        ds.hasTemp ? (ds.tempC + "°C") : "?°C",
                        ds.rssi
                );
            }
            new AlertDialog.Builder(this)
                    .setTitle("Select Detected JK Tyre Sensor")
                    .setItems(labels, (d2, which) -> etTag.setText(TpmsStore.normalizeId(sensors.get(which).mac)))
                    .setNegativeButton("Cancel", null)
                    .show();
        });

        new AlertDialog.Builder(this)
                .setTitle("Edit " + slot.defaultTitle)
                .setView(view)
                .setPositiveButton("Save", (d, w) -> {
                    String newName = etName.getText().toString().trim();
                    if (!newName.isEmpty()) {
                        slot.name = newName;
                    }
                    String newTag = TpmsStore.normalizeId(etTag.getText().toString());
                    if (!newTag.equals(slot.tagId)) {
                        slot.tagId = newTag;
                        slot.lastPressurePsi = -1;
                        slot.lastTempC = Integer.MIN_VALUE;
                        slot.lastBatteryPct = -1;
                        slot.lastUpdatedMs = 0L;
                    }
                    int rec = parseIntOrDefault(etRec.getText().toString(), slot.recommendedPsi);
                    int low = parseIntOrDefault(etLow.getText().toString(), slot.lowPsi);
                    int high = parseIntOrDefault(etHigh.getText().toString(), slot.highPsi);
                    int temp = parseIntOrDefault(etTemp.getText().toString(), slot.highTempC);

                    slot.recommendedPsi = rec;
                    slot.lowPsi = low;
                    slot.highPsi = high;
                    slot.highTempC = temp;
                    store.saveSlot(slotIndex);

                    if (cbAll.isChecked()) {
                        store.applyThresholdsToAll(rec, low, high, temp);
                    }
                    // If a sensor matching newTag was already discovered, pull its latest reading immediately
                    for (TpmsStore.DiscoveredSensor ds : store.getDiscoveredSensors()) {
                        String normMac = TpmsStore.normalizeId(ds.mac);
                        if (!newTag.isEmpty() && (newTag.equals(normMac) || newTag.equals(ds.shortId) || normMac.endsWith(newTag))) {
                            if (ds.hasPressure) {
                                slot.lastPressurePsi = ds.pressurePsi;
                            }
                            if (ds.hasTemp) {
                                slot.lastTempC = ds.tempC;
                            }
                            if (ds.batteryPct >= 0) {
                                slot.lastBatteryPct = ds.batteryPct;
                            }
                            slot.lastUpdatedMs = ds.lastSeenMs;
                            store.saveSlot(slotIndex);
                            break;
                        }
                    }
                    renderAllTyres();
                    TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
                })
                .setNeutralButton("Unpair", (d, w) -> {
                    slot.tagId = "";
                    slot.lastPressurePsi = -1;
                    slot.lastTempC = Integer.MIN_VALUE;
                    slot.lastBatteryPct = -1;
                    slot.lastUpdatedMs = 0L;
                    store.saveSlot(slotIndex);
                    renderAllTyres();
                    TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showSetupDialog() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_tpms_setup, null);
        EditText etVehicle = view.findViewById(R.id.et_vehicle_name);
        HorizontalScrollView hsvGallery = view.findViewById(R.id.hsv_car_gallery);
        LinearLayout llGallery = view.findViewById(R.id.ll_car_gallery);
        RadioButton rbSizeSmall = view.findViewById(R.id.rb_size_small);
        RadioButton rbSizeMedium = view.findViewById(R.id.rb_size_medium);
        RadioButton rbSizeLarge = view.findViewById(R.id.rb_size_large);
        RadioButton rbPsi = view.findViewById(R.id.rb_unit_psi);
        RadioButton rbBar = view.findViewById(R.id.rb_unit_bar);
        RadioButton rbKpa = view.findViewById(R.id.rb_unit_kpa);
        RadioButton rbC = view.findViewById(R.id.rb_temp_c);
        RadioButton rbF = view.findViewById(R.id.rb_temp_f);
        RadioButton rbSrcAuto = view.findViewById(R.id.rb_src_auto);
        RadioButton rbSrcUsb = view.findViewById(R.id.rb_src_usb);
        RadioButton rbSrcNative = view.findViewById(R.id.rb_src_native);
        RadioButton rbAlertOn = view.findViewById(R.id.rb_alert_on);
        RadioButton rbAlertSuppress = view.findViewById(R.id.rb_alert_suppress);
        RadioButton rbAlertUntilBoot = view.findViewById(R.id.rb_alert_until_boot);
        RadioButton rbAlertOff = view.findViewById(R.id.rb_alert_off);
        RadioButton rbBootOn = view.findViewById(R.id.rb_boot_on);
        RadioButton rbBootOff = view.findViewById(R.id.rb_boot_off);

        etVehicle.setText(store.vehicleName);

        if (TpmsStore.CAR_SIZE_SMALL.equals(store.carSize)) {
            rbSizeSmall.setChecked(true);
        } else if (TpmsStore.CAR_SIZE_MEDIUM.equals(store.carSize)) {
            rbSizeMedium.setChecked(true);
        } else {
            rbSizeLarge.setChecked(true);
        }

        final String[] selectedCarStyle = new String[]{store.carStyle};
        boolean matchedKnownStyle = false;
        for (CarOption opt : CAR_OPTIONS) {
            if (opt.styleKey.equals(selectedCarStyle[0])) {
                matchedKnownStyle = true;
                break;
            }
        }
        if (!matchedKnownStyle) {
            selectedCarStyle[0] = CAR_OPTIONS[0].styleKey;
        }

        final float density = getResources().getDisplayMetrics().density;
        final List<LinearLayout> tileViews = new ArrayList<>();
        final View[] selectedTileRef = new View[1];
        for (CarOption opt : CAR_OPTIONS) {
            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER_HORIZONTAL);
            int padH = Math.round(8 * density);
            int padV = Math.round(8 * density);
            tile.setPadding(padH, padV, padH, padV);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    Math.round(84 * density),
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.setMarginEnd(Math.round(8 * density));
            tile.setLayoutParams(lp);

            ImageView ivThumb = new ImageView(this);
            ivThumb.setLayoutParams(new LinearLayout.LayoutParams(
                    Math.round(62 * density),
                    Math.round(92 * density)
            ));
            ivThumb.setScaleType(ImageView.ScaleType.FIT_CENTER);
            ivThumb.setImageResource(opt.drawableRes);
            tile.addView(ivThumb);

            TextView tvLbl = new TextView(this);
            LinearLayout.LayoutParams lblLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lblLp.topMargin = Math.round(6 * density);
            tvLbl.setLayoutParams(lblLp);
            tvLbl.setText(opt.label);
            tvLbl.setTextSize(11f);
            tvLbl.setMaxLines(1);
            tile.addView(tvLbl);

            boolean isSelected = opt.styleKey.equals(selectedCarStyle[0]);
            applyCarTileStyle(tile, tvLbl, isSelected, density);
            if (isSelected) {
                selectedTileRef[0] = tile;
            }

            tile.setTag(opt.styleKey);
            tile.setOnClickListener(v -> {
                selectedCarStyle[0] = opt.styleKey;
                for (LinearLayout t : tileViews) {
                    boolean sel = opt.styleKey.equals(t.getTag());
                    TextView tLbl = (TextView) t.getChildAt(1);
                    applyCarTileStyle(t, tLbl, sel, density);
                }
            });

            tileViews.add(tile);
            llGallery.addView(tile);
        }

        if (selectedTileRef[0] != null) {
            hsvGallery.post(() -> {
                int targetX = Math.max(0, selectedTileRef[0].getLeft() - Math.round(16 * density));
                hsvGallery.scrollTo(targetX, 0);
            });
        }

        if ("BAR".equals(store.pressureUnit)) {
            rbBar.setChecked(true);
        } else if ("kPa".equals(store.pressureUnit)) {
            rbKpa.setChecked(true);
        } else {
            rbPsi.setChecked(true);
        }
        if ("F".equals(store.tempUnit)) {
            rbF.setChecked(true);
        } else {
            rbC.setChecked(true);
        }
        if (TpmsStore.SOURCE_USB.equals(store.btSource)) {
            rbSrcUsb.setChecked(true);
        } else if (TpmsStore.SOURCE_NATIVE.equals(store.btSource)) {
            rbSrcNative.setChecked(true);
        } else {
            rbSrcAuto.setChecked(true);
        }

        RadioButton[] alertModeButtons = new RadioButton[] {
                rbAlertOn, rbAlertSuppress, rbAlertUntilBoot, rbAlertOff
        };
        for (RadioButton btn : alertModeButtons) {
            btn.setOnClickListener(v -> {
                for (RadioButton other : alertModeButtons) {
                    other.setChecked(other == v);
                }
            });
        }

        long now = System.currentTimeMillis();
        if (!store.alertsEnabled) {
            rbAlertOff.setChecked(true);
        } else if (store.alertsMutedUntilBoot) {
            rbAlertUntilBoot.setChecked(true);
        } else if (store.alertsSuppressedUntilMs > now) {
            long minsLeft = Math.max(1L, (store.alertsSuppressedUntilMs - now + 59_999L) / 60_000L);
            rbAlertSuppress.setText("Mute 1 Hr (" + minsLeft + "m)");
            rbAlertSuppress.setChecked(true);
        } else {
            rbAlertOn.setChecked(true);
        }
        if (store.autoStartOnBoot) {
            rbBootOn.setChecked(true);
        } else {
            rbBootOff.setChecked(true);
        }

        final String prevSource = store.btSource;
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Vehicle & TPMS Setup")
                .setView(view)
                .setPositiveButton("Save", (d, w) -> {
                    String vName = etVehicle.getText().toString().trim();
                    store.vehicleName = vName.isEmpty() ? "TPMS" : vName;
                    store.carStyle = selectedCarStyle[0];
                    if (rbSizeSmall.isChecked()) {
                        store.carSize = TpmsStore.CAR_SIZE_SMALL;
                    } else if (rbSizeMedium.isChecked()) {
                        store.carSize = TpmsStore.CAR_SIZE_MEDIUM;
                    } else {
                        store.carSize = TpmsStore.CAR_SIZE_LARGE;
                    }
                    if (rbBar.isChecked()) {
                        store.pressureUnit = "BAR";
                    } else if (rbKpa.isChecked()) {
                        store.pressureUnit = "kPa";
                    } else {
                        store.pressureUnit = "PSI";
                    }
                    store.tempUnit = rbF.isChecked() ? "F" : "C";
                    if (rbSrcUsb.isChecked()) {
                        store.btSource = TpmsStore.SOURCE_USB;
                    } else if (rbSrcNative.isChecked()) {
                        store.btSource = TpmsStore.SOURCE_NATIVE;
                    } else {
                        store.btSource = TpmsStore.SOURCE_AUTO;
                    }
                    if (rbAlertOff.isChecked()) {
                        store.alertsEnabled = false;
                        store.alertsSuppressedUntilMs = 0L;
                        store.setAlertsMutedUntilBoot(false);
                        TpmsAlertOverlayManager.getInstance().dismiss(this);
                    } else if (rbAlertUntilBoot.isChecked()) {
                        store.alertsEnabled = true;
                        store.alertsSuppressedUntilMs = 0L;
                        store.setAlertsMutedUntilBoot(true);
                        TpmsAlertOverlayManager.getInstance().dismiss(this);
                    } else if (rbAlertSuppress.isChecked()) {
                        store.alertsEnabled = true;
                        store.setAlertsMutedUntilBoot(false);
                        if (store.alertsSuppressedUntilMs <= System.currentTimeMillis()) {
                            store.alertsSuppressedUntilMs = System.currentTimeMillis() + 3600_000L;
                        }
                        TpmsAlertOverlayManager.getInstance().dismiss(this);
                    } else {
                        store.alertsEnabled = true;
                        store.alertsSuppressedUntilMs = 0L;
                        store.setAlertsMutedUntilBoot(false);
                        TpmsAlertOverlayManager.getInstance().resetCooldowns();
                    }
                    store.autoStartOnBoot = rbBootOn.isChecked();
                    store.saveSettings();
                    renderCarAppearance();
                    renderAllTyres();
                    if (store.alertsEnabled && !TpmsAlertOverlayManager.canShowOverlay(this)) {
                        promptOverlayPermission();
                    } else if (store.isAlertPopupAllowedNow()) {
                        TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
                    }
                    if (!prevSource.equals(store.btSource)) {
                        if (TpmsStore.SOURCE_NATIVE.equals(store.btSource) && !hasNativeBlePermissions()) {
                            requestNativeBlePermissions();
                        } else {
                            TpmsMonitorService.restartMonitoring(this);
                        }
                    }
                })
                .setNegativeButton("Cancel", null)
                .create();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        dialog.show();
        etVehicle.clearFocus();
    }

    private static void applyCarTileStyle(LinearLayout tile, TextView label, boolean selected, float density) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(10f * density);
        if (selected) {
            bg.setColor(Color.parseColor("#1E293B"));
            bg.setStroke(Math.round(2 * density), Color.parseColor("#2DD4BF"));
            label.setTextColor(Color.parseColor("#2DD4BF"));
        } else {
            bg.setColor(Color.parseColor("#16202E"));
            bg.setStroke(Math.round(1 * density), Color.parseColor("#334155"));
            label.setTextColor(Color.parseColor("#CBD5E1"));
        }
        tile.setBackground(bg);
    }

    private static int parseIntOrDefault(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return def;
        }
    }
}
