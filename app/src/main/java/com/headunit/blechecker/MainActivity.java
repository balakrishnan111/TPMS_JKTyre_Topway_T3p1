package com.headunit.blechecker;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Main automotive headunit diagnostic activity for live Bluetooth LE event monitoring,
 * multi-mode fallback probing, GATT testing, and JK Tyre (Treel) TPMS readiness checks.
 */
public class MainActivity extends Activity {

    private static final int REQ_ENABLE_BT = 1001;
    private static final int REQ_PERMISSIONS = 1002;
    private static final String ACTION_USB_PERMISSION = "com.headunit.blechecker.USB_PERMISSION";
    private static final long UI_REFRESH_INTERVAL_MS = 400L;
    private static final long GATT_TEST_TIMEOUT_MS = 10000L;
    private static final long PROBE_BLE_STEP_MS = 3500L;
    private static final long PROBE_DISCOVERY_STEP_MS = 5500L;
    private static final long PROBE_COOLDOWN_MS = 400L;
    private static final int MAX_EVENT_LOG_LINES = 300;

    private static final int PROBE_NONE = -1;
    private static final int PROBE_BLE_DEFAULT_1ARG = 0;
    private static final int PROBE_BLE_LOW_POWER = 1;
    private static final int PROBE_BLE_BALANCED = 2;
    private static final int PROBE_LEGACY_LE_SCAN = 3;
    private static final int PROBE_CLASSIC_DISCOVERY = 4;

    private static final class BleEvent {
        final String formattedLine;
        final boolean isScanResult;
        final boolean isTpmsCandidate;

        BleEvent(String formattedLine, boolean isScanResult, boolean isTpmsCandidate) {
            this.formattedLine = formattedLine;
            this.isScanResult = isScanResult;
            this.isTpmsCandidate = isTpmsCandidate;
        }
    }

    private Button btnScan;
    private Button btnProbeAll;
    private Button btnUsbBle;
    private Button btnRootCheck;
    private Button btnHttpServer;
    private Button btnRefresh;
    private Button btnEnableBt;
    private Button btnPermissions;
    private Button btnLocation;
    private Button btnCopyReport;
    private Button btnClearLog;

    private TextView tvDebugUrl;
    private LinearLayout verdictContainer;
    private TextView tvVerdictTitle;
    private TextView tvVerdictDetail;
    private LinearLayout checksContainer;
    private LinearLayout deviceInfoContainer;

    private CheckBox cbTpmsOnly;
    private TextView tvScanStatus;
    private ScrollView svEventLog;
    private TextView tvEventLog;
    private TextView tvScanEmpty;
    private LinearLayout scanResultsContainer;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Map<String, TpmsDetector.BleDeviceEntry> discoveredMap = new LinkedHashMap<>();
    private final List<BleEvent> eventHistory = new ArrayList<>();
    private final List<String> probeSummaryLines = new ArrayList<>();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US);
    private final UsbBleHciScanner usbHciScanner = new UsbBleHciScanner();

    private DebugHttpServer debugHttpServer;
    private BleDiagnostics.Snapshot latestSnapshot;
    private BluetoothLeScanner activeScanner;
    private BluetoothAdapter activeAdapter;
    private BluetoothGatt activeTestGatt;
    private UsbBleHciScanner.DongleCandidate pendingUsbCandidate;
    private boolean receiverRegistered = false;
    private boolean isScanning = false;
    private boolean isProbing = false;
    private boolean isUsbScanning = false;
    private int usbPackets = 0;
    private boolean isLegacyScanning = false;
    private boolean isDiscoveryRunning = false;
    private int probeStep = PROBE_NONE;
    private int probeStepPackets = 0;
    private boolean probeAnyBleSucceeded = false;
    private String probeWorkingMode = "";
    private boolean probeCompleted = false;
    private boolean scanAttempted = false;
    private int scanElapsedSeconds = 0;
    private int totalPackets = 0;
    private int totalEvents = 0;
    private Integer lastScanErrorCode = null;
    private boolean uiDirty = false;

    private final BroadcastReceiver systemEventReceiver = new BroadcastReceiver() {
        @Override
        @SuppressLint("MissingPermission")
        public void onReceive(Context context, Intent intent) {
            if (intent == null || intent.getAction() == null) {
                return;
            }
            String action = intent.getAction();
            if (BluetoothAdapter.ACTION_STATE_CHANGED.equals(action)) {
                int prev = intent.getIntExtra(BluetoothAdapter.EXTRA_PREVIOUS_STATE, -1);
                int curr = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1);
                appendEvent("BT_STATE", BleDiagnostics.describeBtState(prev) + " -> " + BleDiagnostics.describeBtState(curr), false, false);
                if (curr == BluetoothAdapter.STATE_OFF) {
                    if (isScanning) {
                        stopBleScan(false);
                    }
                    if (isProbing) {
                        finishProbe("Bluetooth turned OFF during probe");
                    }
                }
                refreshDiagnostics();
            } else if (BluetoothAdapter.ACTION_SCAN_MODE_CHANGED.equals(action)) {
                int mode = intent.getIntExtra(BluetoothAdapter.EXTRA_SCAN_MODE, -1);
                appendEvent("BT_SCAN_MODE", "Adapter scan mode changed -> " + mode, false, false);
            } else if (LocationManager.PROVIDERS_CHANGED_ACTION.equals(action)) {
                boolean locOn = BleDiagnostics.isLocationEnabled(MainActivity.this);
                appendEvent("LOCATION_STATE", "System Location is now " + (locOn ? "ON" : "OFF"), false, false);
                refreshDiagnostics();
            } else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(action)) {
                appendEvent("DISCOVERY", "Classic/Dual ACTION_DISCOVERY_STARTED", false, false);
            } else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(action)) {
                appendEvent("DISCOVERY", "Classic/Dual ACTION_DISCOVERY_FINISHED", false, false);
                if (isProbing && probeStep == PROBE_CLASSIC_DISCOVERY) {
                    isDiscoveryRunning = false;
                    probeSummaryLines.add("Classic startDiscovery: finished (pkts=" + probeStepPackets + ")");
                    finishProbe("All fallback modes tested");
                }
            } else if (BluetoothDevice.ACTION_FOUND.equals(action)) {
                BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                short rssiShort = intent.getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE);
                int rssi = rssiShort != Short.MIN_VALUE ? rssiShort : -127;
                if (device != null && device.getAddress() != null) {
                    String addr = device.getAddress();
                    boolean hasConnect = BleDiagnostics.hasConnectPermission(MainActivity.this);
                    String typeStr = hasConnect ? BleDiagnostics.describeDeviceType(device.getType()) : "UNKNOWN";
                    String name = "";
                    if (hasConnect) {
                        try {
                            String dn = device.getName();
                            if (dn != null) {
                                name = dn.trim();
                            }
                        } catch (SecurityException ignored) {
                        }
                    }
                    totalPackets++;
                    probeStepPackets++;
                    TpmsDetector.BleDeviceEntry entry = discoveredMap.get(addr);
                    if (entry == null) {
                        entry = new TpmsDetector.BleDeviceEntry(addr);
                        discoveredMap.put(addr, entry);
                    }
                    TpmsDetector.updateEntryFromLegacyBytes(entry, device, rssi, null, hasConnect);
                    entry.connectableText = "Discovery (" + typeStr + ")";
                    appendEvent(
                            "DISCOVERY_FOUND",
                            addr + " \"" + entry.displayName() + "\" type=" + typeStr + " rssi=" + rssi + "dBm",
                            true,
                            entry.isLikelyTpms
                    );
                    renderScanResults();
                    updateVerdictUi();
                }
            } else if (ACTION_USB_PERMISSION.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                appendEvent("USB_PERM", "Permission " + (granted ? "GRANTED" : "DENIED")
                        + (dev != null ? String.format(Locale.US, " (%04X:%04X)", dev.getVendorId(), dev.getProductId()) : ""), false, false);
                if (granted && pendingUsbCandidate != null) {
                    UsbBleHciScanner.DongleCandidate cand = pendingUsbCandidate;
                    pendingUsbCandidate = null;
                    beginUsbBleScan(cand);
                } else {
                    pendingUsbCandidate = null;
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                appendEvent("USB_ATTACH", dev != null ? String.format(Locale.US, "USB attached %04X:%04X", dev.getVendorId(), dev.getProductId()) : "USB attached", false, false);
                refreshDiagnostics();
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                UsbDevice dev = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
                appendEvent("USB_DETACH", dev != null ? String.format(Locale.US, "USB detached %04X:%04X", dev.getVendorId(), dev.getProductId()) : "USB detached", false, false);
                if (isUsbScanning) {
                    stopUsbBleScan();
                }
                refreshDiagnostics();
            }
        }
    };

    private final Runnable elapsedTickerRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isScanning && !isProbing && !isUsbScanning) {
                return;
            }
            scanElapsedSeconds++;
            updateScanStatusText();
            mainHandler.postDelayed(this, 1000L);
        }
    };

    private final Runnable uiFlushRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isScanning && !isProbing && !isUsbScanning) {
                return;
            }
            if (uiDirty) {
                uiDirty = false;
                renderEventLog();
                renderScanResults();
                updateScanStatusText();
                updateVerdictUi();
            }
            mainHandler.postDelayed(this, UI_REFRESH_INTERVAL_MS);
        }
    };

    private final Runnable gattTimeoutRunnable = () -> {
        if (activeTestGatt != null) {
            appendEvent("GATT_TIMEOUT", "GATT test timed out after 10s — closing connection", false, false);
            closeActiveGatt();
        }
    };

    private final Runnable probeStepTimeoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isProbing) {
                return;
            }
            completeCurrentProbeStep(false, null);
        }
    };

    private final Runnable probeAdvanceRunnable = this::startNextProbeStep;

    private final ScanCallback scanCallback = new ScanCallback() {
        @Override
        public void onScanResult(int callbackType, ScanResult result) {
            handleScanResult(callbackType, result);
        }

        @Override
        public void onBatchScanResults(List<ScanResult> results) {
            int count = results != null ? results.size() : 0;
            mainHandler.post(() -> appendEvent("SCAN_BATCH", "onBatchScanResults(count=" + count + ")", false, false));
            if (results != null) {
                for (ScanResult r : results) {
                    handleScanResult(ScanSettings.CALLBACK_TYPE_ALL_MATCHES, r);
                }
            }
        }

        @Override
        public void onScanFailed(int errorCode) {
            mainHandler.post(() -> {
                lastScanErrorCode = errorCode;
                String errDesc = BleDiagnostics.describeScanError(errorCode);
                appendEvent("SCAN_FAILED", "onScanFailed(" + errDesc + ", code=" + errorCode + ")", false, false);
                if (isProbing) {
                    completeCurrentProbeStep(true, errDesc + "(" + errorCode + ")");
                } else {
                    stopBleScan(false);
                    Toast.makeText(
                            MainActivity.this,
                            "BLE Scan Failed: " + errDesc,
                            Toast.LENGTH_LONG
                    ).show();
                }
            });
        }
    };

    @SuppressWarnings("deprecation")
    private final BluetoothAdapter.LeScanCallback legacyLeScanCallback = (device, rssi, scanRecord) -> {
        if (device == null || device.getAddress() == null) {
            return;
        }
        final String address = device.getAddress();
        final boolean hasConnect = BleDiagnostics.hasConnectPermission(this);
        mainHandler.post(() -> {
            if (!isProbing || probeStep != PROBE_LEGACY_LE_SCAN) {
                return;
            }
            totalPackets++;
            probeStepPackets++;
            probeAnyBleSucceeded = true;
            if (probeWorkingMode.isEmpty()) {
                probeWorkingMode = "Legacy BluetoothAdapter.startLeScan()";
            }
            TpmsDetector.BleDeviceEntry entry = discoveredMap.get(address);
            if (entry == null) {
                entry = new TpmsDetector.BleDeviceEntry(address);
                discoveredMap.put(address, entry);
            }
            TpmsDetector.updateEntryFromLegacyBytes(entry, device, rssi, scanRecord, hasConnect);
            entry.connectableText = "Legacy startLeScan";

            StringBuilder ev = new StringBuilder();
            ev.append("LEGACY_LE ").append(address)
                    .append(" \"").append(entry.displayName()).append("\"")
                    .append(" ").append(rssi).append("dBm");
            if (entry.isLikelyTpms) {
                ev.append(" [TPMS/JK]");
            }
            if (!entry.manufacturerHexSummary.isEmpty()) {
                ev.append(" mfg=").append(entry.manufacturerHexSummary);
            }
            appendEvent("SCAN_RESULT", ev.toString(), true, entry.isLikelyTpms, false);
            uiDirty = true;
        });
    };

    private final BluetoothGattCallback gattTestCallback = new BluetoothGattCallback() {
        @Override
        @SuppressLint("MissingPermission")
        public void onConnectionStateChange(BluetoothGatt gatt, int status, int newState) {
            String addr = gatt.getDevice() != null ? gatt.getDevice().getAddress() : "?";
            String msg = addr + " status=" + BleDiagnostics.describeGattStatus(status)
                    + " state=" + BleDiagnostics.describeGattState(newState);
            mainHandler.post(() -> appendEvent("GATT_STATE", msg, false, false));

            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post(() -> appendEvent("GATT_DISCOVER", "Calling gatt.discoverServices() on " + addr, false, false));
                try {
                    gatt.discoverServices();
                } catch (SecurityException se) {
                    mainHandler.post(() -> appendEvent("GATT_ERROR", "discoverServices SecurityException", false, false));
                    mainHandler.post(MainActivity.this::closeActiveGatt);
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                mainHandler.post(MainActivity.this::closeActiveGatt);
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt gatt, int status) {
            String addr = gatt.getDevice() != null ? gatt.getDevice().getAddress() : "?";
            List<BluetoothGattService> services = gatt.getServices();
            StringBuilder sb = new StringBuilder();
            sb.append(addr).append(" status=").append(BleDiagnostics.describeGattStatus(status))
                    .append(" services=").append(services != null ? services.size() : 0);
            if (services != null && !services.isEmpty()) {
                sb.append(" [");
                for (int i = 0; i < services.size(); i++) {
                    if (i > 0) {
                        sb.append(", ");
                    }
                    BluetoothGattService svc = services.get(i);
                    String uuid = svc.getUuid() != null ? svc.getUuid().toString().toUpperCase(Locale.US) : "?";
                    if (uuid.startsWith("0000") && uuid.endsWith("-0000-1000-8000-00805F9B34FB")) {
                        uuid = "0x" + uuid.substring(4, 8);
                    }
                    int chars = svc.getCharacteristics() != null ? svc.getCharacteristics().size() : 0;
                    sb.append(uuid).append("(").append(chars).append("c)");
                }
                sb.append("]");
            }
            final String summary = sb.toString();
            mainHandler.post(() -> {
                appendEvent("GATT_SERVICES", summary, false, false);
                if (services != null) {
                    for (BluetoothGattService svc : services) {
                        if (svc.getCharacteristics() == null) {
                            continue;
                        }
                        for (BluetoothGattCharacteristic ch : svc.getCharacteristics()) {
                            int props = ch.getProperties();
                            if ((props & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                                    || (props & BluetoothGattCharacteristic.PROPERTY_READ) != 0) {
                                String cu = ch.getUuid().toString().toUpperCase(Locale.US);
                                if (cu.startsWith("0000") && cu.endsWith("-0000-1000-8000-00805F9B34FB")) {
                                    cu = "0x" + cu.substring(4, 8);
                                }
                                appendEvent("GATT_CHAR", cu + " props=0x" + Integer.toHexString(props), false, false);
                            }
                        }
                    }
                }
                appendEvent("GATT_CLOSE", "GATT probe complete — closing " + addr, false, false);
                closeActiveGatt();
            });
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        bindViews();
        wireActions();
        registerSystemReceiver();
        refreshDiagnostics();
        appendEvent("INIT", "Headunit BLE Monitor v1.4.0 ready (" + Build.MANUFACTURER + " " + Build.MODEL + ", API " + Build.VERSION.SDK_INT + ")", false, false);
        tvDebugUrl.setText("Debug HTTP OFF (tap \"Start HTTP :8765\" to expose)");
        btnHttpServer.setText(R.string.btn_http_start);
        updateScanStatusText();
    }

    @Override
    protected void onStart() {
        super.onStart();
        TpmsAlertOverlayManager.getInstance().onAppStarted();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshDiagnostics();
    }

    @Override
    protected void onStop() {
        super.onStop();
        TpmsAlertOverlayManager.getInstance().onAppStopped();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (debugHttpServer != null) {
            debugHttpServer.stop();
            debugHttpServer = null;
        }
        stopBleScan(false);
        stopProbeInternal();
        stopUsbBleScan();
        closeActiveGatt();
        if (receiverRegistered) {
            try {
                unregisterReceiver(systemEventReceiver);
            } catch (Throwable ignored) {
            }
            receiverRegistered = false;
        }
        mainHandler.removeCallbacksAndMessages(null);
    }

    private void registerSystemReceiver() {
        IntentFilter filter = new IntentFilter();
        filter.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        filter.addAction(BluetoothAdapter.ACTION_SCAN_MODE_CHANGED);
        filter.addAction(LocationManager.PROVIDERS_CHANGED_ACTION);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        filter.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        filter.addAction(BluetoothDevice.ACTION_FOUND);
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(systemEventReceiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                registerReceiver(systemEventReceiver, filter);
            }
            receiverRegistered = true;
        } catch (Throwable ignored) {
        }
    }

    private void bindViews() {
        btnScan = findViewById(R.id.btn_scan);
        btnProbeAll = findViewById(R.id.btn_probe_all);
        btnUsbBle = findViewById(R.id.btn_usb_ble);
        btnRootCheck = findViewById(R.id.btn_root_check);
        btnHttpServer = findViewById(R.id.btn_http_server);
        btnRefresh = findViewById(R.id.btn_refresh);
        btnEnableBt = findViewById(R.id.btn_enable_bt);
        btnPermissions = findViewById(R.id.btn_permissions);
        btnLocation = findViewById(R.id.btn_location);
        btnCopyReport = findViewById(R.id.btn_copy_report);
        btnClearLog = findViewById(R.id.btn_clear_log);

        tvDebugUrl = findViewById(R.id.tv_debug_url);
        verdictContainer = findViewById(R.id.verdict_container);
        tvVerdictTitle = findViewById(R.id.tv_verdict_title);
        tvVerdictDetail = findViewById(R.id.tv_verdict_detail);
        checksContainer = findViewById(R.id.checks_container);
        deviceInfoContainer = findViewById(R.id.device_info_container);

        cbTpmsOnly = findViewById(R.id.cb_tpms_only);
        tvScanStatus = findViewById(R.id.tv_scan_status);
        svEventLog = findViewById(R.id.sv_event_log);
        tvEventLog = findViewById(R.id.tv_event_log);
        tvScanEmpty = findViewById(R.id.tv_scan_empty);
        scanResultsContainer = findViewById(R.id.scan_results_container);
    }

    private void wireActions() {
        btnScan.setOnClickListener(v -> {
            if (isProbing) {
                finishProbe("Stopped by user");
            } else if (isScanning) {
                stopBleScan(true);
            } else {
                if (isUsbScanning) {
                    stopUsbBleScan();
                }
                startBleScanFlow(false);
            }
        });

        btnProbeAll.setOnClickListener(v -> {
            if (isProbing) {
                finishProbe("Probe cancelled by user");
            } else {
                if (isScanning) {
                    stopBleScan(false);
                }
                if (isUsbScanning) {
                    stopUsbBleScan();
                }
                startBleScanFlow(true);
            }
        });

        btnUsbBle.setOnClickListener(v -> {
            if (isUsbScanning) {
                stopUsbBleScan();
            } else {
                if (isScanning) {
                    stopBleScan(false);
                }
                if (isProbing) {
                    finishProbe("Stopped for USB BT scan");
                }
                startUsbBleScanFlow();
            }
        });

        btnRootCheck.setOnClickListener(v -> runRootBtCheck());

        btnHttpServer.setOnClickListener(v -> {
            if (debugHttpServer != null && debugHttpServer.isRunning()) {
                stopDebugHttpServer();
            } else {
                startDebugHttpServer();
            }
        });

        btnRefresh.setOnClickListener(v -> {
            refreshDiagnostics();
            appendEvent("CHECK", "Re-checked BT hardware/permissions (BLE=" + latestSnapshot.hasBleFeature + ", Scanner=" + latestSnapshot.hasBleScanner + ")", false, false);
            Toast.makeText(this, "Diagnostics refreshed", Toast.LENGTH_SHORT).show();
        });

        btnEnableBt.setOnClickListener(v -> requestEnableBluetooth());
        btnPermissions.setOnClickListener(v -> requestNeededPermissions());
        btnLocation.setOnClickListener(v -> openLocationSettings());
        btnCopyReport.setOnClickListener(v -> copyReportToClipboard());
        btnClearLog.setOnClickListener(v -> {
            eventHistory.clear();
            totalEvents = 0;
            renderEventLog();
            updateScanStatusText();
        });
        cbTpmsOnly.setOnCheckedChangeListener((buttonView, isChecked) -> {
            renderEventLog();
            renderScanResults();
        });
    }

    private void refreshDiagnostics() {
        latestSnapshot = BleDiagnostics.collect(this);

        btnEnableBt.setVisibility(latestSnapshot.hasAdapter && !latestSnapshot.isBtEnabled ? View.VISIBLE : View.GONE);
        btnPermissions.setVisibility(!latestSnapshot.hasScanPermissions ? View.VISIBLE : View.GONE);
        btnLocation.setVisibility(latestSnapshot.locationRequiredForScan && !latestSnapshot.isLocationEnabled ? View.VISIBLE : View.GONE);

        renderDiagnosticList(checksContainer, latestSnapshot.capabilityChecks);
        renderDiagnosticList(deviceInfoContainer, latestSnapshot.deviceInfoItems);
        updateVerdictUi();
    }

    private void updateVerdictUi() {
        if (latestSnapshot == null) {
            return;
        }
        int tpmsCount = countTpmsCandidates();
        BleDiagnostics.Verdict v;
        if (isUsbScanning) {
            if (usbPackets > 0) {
                v = new BleDiagnostics.Verdict(
                        BleDiagnostics.Status.PASS,
                        "PASS (USB BT Dongle): Receiving Live BLE Packets!",
                        "External USB Bluetooth HCI dongle is scanning independently of Topway BT! Packets: " + usbPackets + ", devices: " + discoveredMap.size() + ", TPMS/JK: " + tpmsCount + "."
                );
            } else {
                v = new BleDiagnostics.Verdict(
                        BleDiagnostics.Status.INFO,
                        "USB Bluetooth HCI Scan Active...",
                        "Sent HCI LE scan commands directly to USB dongle via UsbManager. Waiting for BLE / JK Tyre advertisements..."
                );
            }
        } else if (isProbing) {
            v = new BleDiagnostics.Verdict(
                    BleDiagnostics.Status.INFO,
                    "Probing All BT / BLE Scan Modes (Step " + (probeStep + 1) + "/5)...",
                    "Testing 1-arg default startScan, LOW_POWER, BALANCED, legacy startLeScan, and Classic/Dual Discovery. Watch Live Events on the right."
            );
        } else if (probeCompleted && !probeAnyBleSucceeded) {
            v = new BleDiagnostics.Verdict(
                    BleDiagnostics.Status.FAIL,
                    "CONFIRMED: Built-in Headunit Rejects All BLE Scan Modes",
                    "Built-in BT on this Topway T3L is Classic-only. Plug in your USB Bluetooth dongle and tap \"USB BT Scan\" to test direct USB-HCI BLE scanning!"
            );
        } else if (probeCompleted && probeAnyBleSucceeded) {
            v = new BleDiagnostics.Verdict(
                    BleDiagnostics.Status.PASS,
                    "PASS via Fallback: " + probeWorkingMode,
                    "At least one BLE scan API succeeded! Packets received: " + totalPackets + ", devices: " + discoveredMap.size() + ", TPMS/JK: " + tpmsCount + "."
            );
        } else {
            v = latestSnapshot.evaluate(
                    scanAttempted,
                    isScanning,
                    totalPackets,
                    discoveredMap.size(),
                    tpmsCount,
                    lastScanErrorCode
            );
        }

        tvVerdictTitle.setText(v.title);
        tvVerdictDetail.setText(v.detail);

        int bgRes;
        switch (v.status) {
            case PASS:
                bgRes = R.drawable.badge_pass;
                break;
            case WARN:
                bgRes = R.drawable.badge_warn;
                break;
            case FAIL:
                bgRes = R.drawable.badge_fail;
                break;
            default:
                bgRes = R.drawable.badge_neutral;
                break;
        }
        verdictContainer.setBackgroundResource(bgRes);
    }

    private void startBleScanFlow(boolean runAllModesProbe) {
        refreshDiagnostics();

        if (!latestSnapshot.hasAdapter) {
            appendEvent("SCAN_BLOCKED", "BluetoothAdapter is null", false, false);
            Toast.makeText(this, "No Bluetooth adapter found on this headunit", Toast.LENGTH_LONG).show();
            return;
        }
        if (!runAllModesProbe && !latestSnapshot.hasBleFeature) {
            appendEvent("SCAN_BLOCKED", "FEATURE_BLUETOOTH_LE = false (try Probe All Modes to test legacy/discovery)", false, false);
            Toast.makeText(this, "OS reports FEATURE_BLUETOOTH_LE = false", Toast.LENGTH_LONG).show();
            return;
        }
        if (!latestSnapshot.isBtEnabled) {
            appendEvent("SCAN_BLOCKED", "Bluetooth is OFF — requesting enable", false, false);
            requestEnableBluetooth();
            return;
        }
        if (!latestSnapshot.hasScanPermissions) {
            appendEvent("SCAN_BLOCKED", "Missing runtime scan permissions — requesting", false, false);
            requestNeededPermissions();
            return;
        }
        if (latestSnapshot.locationRequiredForScan && !latestSnapshot.isLocationEnabled) {
            appendEvent("SCAN_WARN", "System Location is OFF — prompting user", false, false);
            new AlertDialog.Builder(this)
                    .setTitle("Location Services Off")
                    .setMessage("Android requires Location to be turned ON for BLE scanning to return devices on most headunits. Open Location settings now?")
                    .setPositiveButton("Open Settings", (d, w) -> openLocationSettings())
                    .setNegativeButton("Try Anyway", (d, w) -> {
                        if (runAllModesProbe) {
                            beginAllModesProbe();
                        } else {
                            beginActualBleScan();
                        }
                    })
                    .show();
            return;
        }
        if (runAllModesProbe) {
            beginAllModesProbe();
        } else {
            beginActualBleScan();
        }
    }

    @SuppressLint("MissingPermission")
    private void beginAllModesProbe() {
        BluetoothManager btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = btManager != null ? btManager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(this, "BluetoothAdapter unavailable", Toast.LENGTH_SHORT).show();
            return;
        }

        discoveredMap.clear();
        probeSummaryLines.clear();
        totalPackets = 0;
        lastScanErrorCode = null;
        probeAnyBleSucceeded = false;
        probeWorkingMode = "";
        probeCompleted = false;
        scanAttempted = true;
        isProbing = true;
        scanElapsedSeconds = 0;
        probeStep = PROBE_NONE;
        activeAdapter = adapter;
        activeScanner = adapter.getBluetoothLeScanner();

        btnProbeAll.setText("Stop Probe");
        btnScan.setEnabled(false);

        appendEvent("PROBE_START", "=== Starting Multi-Mode BT/BLE & USB Capability Probe ===", false, false);

        // Instant checks: Bonded devices & USB Host
        try {
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null || bonded.isEmpty()) {
                appendEvent("BONDED", "0 paired Bluetooth devices", false, false);
            } else {
                StringBuilder bsb = new StringBuilder();
                bsb.append(bonded.size()).append(" paired: ");
                int i = 0;
                for (BluetoothDevice bd : bonded) {
                    if (i++ > 0) {
                        bsb.append("; ");
                    }
                    String bName = bd.getName() != null ? bd.getName() : "?";
                    bsb.append(bName).append("[").append(bd.getAddress()).append(",")
                            .append(BleDiagnostics.describeDeviceType(bd.getType())).append("]");
                }
                appendEvent("BONDED", bsb.toString(), false, false);
            }
        } catch (Throwable t) {
            appendEvent("BONDED", "Unable to read bonded devices: " + t.getClass().getSimpleName(), false, false);
        }

        boolean hasUsb = getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        appendEvent("USB_HOST", "FEATURE_USB_HOST=" + hasUsb + " | " + BleDiagnostics.inspectUsbHostSummary(this, hasUsb), false, false);

        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);
        mainHandler.postDelayed(elapsedTickerRunnable, 1000L);
        mainHandler.postDelayed(uiFlushRunnable, UI_REFRESH_INTERVAL_MS);

        renderScanResults();
        updateScanStatusText();
        updateVerdictUi();
        startNextProbeStep();
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void startNextProbeStep() {
        if (!isProbing || activeAdapter == null) {
            return;
        }
        probeStep++;
        probeStepPackets = 0;
        updateVerdictUi();

        if (probeStep == PROBE_BLE_DEFAULT_1ARG) {
            if (activeScanner == null) {
                probeSummaryLines.add("1-arg startScan: SKIPPED (scanner null)");
                appendEvent("PROBE_1", "Skipping startScan(cb) — BluetoothLeScanner is null", false, false);
                mainHandler.postDelayed(probeAdvanceRunnable, 100L);
                return;
            }
            appendEvent("PROBE_1", "Testing BluetoothLeScanner.startScan(callback) [1-arg default settings]...", false, false);
            try {
                activeScanner.startScan(scanCallback);
                mainHandler.postDelayed(probeStepTimeoutRunnable, PROBE_BLE_STEP_MS);
            } catch (Throwable t) {
                String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                appendEvent("PROBE_1_ERR", msg, false, false);
                probeSummaryLines.add("1-arg startScan: EXCEPTION (" + t.getClass().getSimpleName() + ")");
                mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
            }
        } else if (probeStep == PROBE_BLE_LOW_POWER) {
            if (activeScanner == null) {
                probeSummaryLines.add("LOW_POWER+emptyList: SKIPPED (scanner null)");
                mainHandler.postDelayed(probeAdvanceRunnable, 100L);
                return;
            }
            appendEvent("PROBE_2", "Testing startScan(emptyList, SCAN_MODE_LOW_POWER, no callbackType)...", false, false);
            try {
                List<ScanFilter> emptyFilters = Collections.emptyList();
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
                        .build();
                activeScanner.startScan(emptyFilters, settings, scanCallback);
                mainHandler.postDelayed(probeStepTimeoutRunnable, PROBE_BLE_STEP_MS);
            } catch (Throwable t) {
                String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                appendEvent("PROBE_2_ERR", msg, false, false);
                probeSummaryLines.add("LOW_POWER+emptyList: EXCEPTION (" + t.getClass().getSimpleName() + ")");
                mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
            }
        } else if (probeStep == PROBE_BLE_BALANCED) {
            if (activeScanner == null) {
                probeSummaryLines.add("BALANCED+emptyList: SKIPPED (scanner null)");
                mainHandler.postDelayed(probeAdvanceRunnable, 100L);
                return;
            }
            appendEvent("PROBE_3", "Testing startScan(emptyList, SCAN_MODE_BALANCED, no callbackType)...", false, false);
            try {
                List<ScanFilter> emptyFilters = Collections.emptyList();
                ScanSettings settings = new ScanSettings.Builder()
                        .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
                        .build();
                activeScanner.startScan(emptyFilters, settings, scanCallback);
                mainHandler.postDelayed(probeStepTimeoutRunnable, PROBE_BLE_STEP_MS);
            } catch (Throwable t) {
                String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                appendEvent("PROBE_3_ERR", msg, false, false);
                probeSummaryLines.add("BALANCED+emptyList: EXCEPTION (" + t.getClass().getSimpleName() + ")");
                mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
            }
        } else if (probeStep == PROBE_LEGACY_LE_SCAN) {
            appendEvent("PROBE_4", "Testing deprecated BluetoothAdapter.startLeScan(LeScanCallback)...", false, false);
            try {
                boolean started = activeAdapter.startLeScan(legacyLeScanCallback);
                if (!started) {
                    appendEvent("PROBE_4_FAIL", "startLeScan() returned false (rejected by BT stack)", false, false);
                    probeSummaryLines.add("Legacy startLeScan: FALSE");
                    mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
                } else {
                    isLegacyScanning = true;
                    appendEvent("PROBE_4_OK", "startLeScan() returned true — waiting 3.5s for packets...", false, false);
                    mainHandler.postDelayed(probeStepTimeoutRunnable, PROBE_BLE_STEP_MS);
                }
            } catch (Throwable t) {
                String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                appendEvent("PROBE_4_ERR", msg, false, false);
                probeSummaryLines.add("Legacy startLeScan: EXCEPTION (" + t.getClass().getSimpleName() + ")");
                mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
            }
        } else if (probeStep == PROBE_CLASSIC_DISCOVERY) {
            appendEvent("PROBE_5", "Testing BluetoothAdapter.startDiscovery() [Classic/Dual BR+EDR]...", false, false);
            try {
                if (activeAdapter.isDiscovering()) {
                    activeAdapter.cancelDiscovery();
                }
                boolean started = activeAdapter.startDiscovery();
                if (!started) {
                    appendEvent("PROBE_5_FAIL", "startDiscovery() returned false", false, false);
                    probeSummaryLines.add("Classic startDiscovery: FALSE");
                    finishProbe("All fallback modes tested");
                } else {
                    isDiscoveryRunning = true;
                    mainHandler.postDelayed(probeStepTimeoutRunnable, PROBE_DISCOVERY_STEP_MS);
                }
            } catch (Throwable t) {
                String msg = t.getClass().getSimpleName() + ": " + t.getMessage();
                appendEvent("PROBE_5_ERR", msg, false, false);
                probeSummaryLines.add("Classic startDiscovery: EXCEPTION (" + t.getClass().getSimpleName() + ")");
                finishProbe("All fallback modes tested");
            }
        } else {
            finishProbe("All fallback modes tested");
        }
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void completeCurrentProbeStep(boolean failedWithError, String failureLabel) {
        mainHandler.removeCallbacks(probeStepTimeoutRunnable);
        if (!isProbing) {
            return;
        }

        String stepName;
        switch (probeStep) {
            case PROBE_BLE_DEFAULT_1ARG:
                stepName = "1-arg startScan";
                if (activeScanner != null) {
                    try {
                        activeScanner.stopScan(scanCallback);
                    } catch (Throwable ignored) {
                    }
                }
                break;
            case PROBE_BLE_LOW_POWER:
                stepName = "LOW_POWER+emptyList";
                if (activeScanner != null) {
                    try {
                        activeScanner.stopScan(scanCallback);
                    } catch (Throwable ignored) {
                    }
                }
                break;
            case PROBE_BLE_BALANCED:
                stepName = "BALANCED+emptyList";
                if (activeScanner != null) {
                    try {
                        activeScanner.stopScan(scanCallback);
                    } catch (Throwable ignored) {
                    }
                }
                break;
            case PROBE_LEGACY_LE_SCAN:
                stepName = "Legacy startLeScan";
                if (isLegacyScanning && activeAdapter != null) {
                    try {
                        activeAdapter.stopLeScan(legacyLeScanCallback);
                    } catch (Throwable ignored) {
                    }
                    isLegacyScanning = false;
                }
                break;
            case PROBE_CLASSIC_DISCOVERY:
                stepName = "Classic startDiscovery";
                if (isDiscoveryRunning && activeAdapter != null) {
                    try {
                        activeAdapter.cancelDiscovery();
                    } catch (Throwable ignored) {
                    }
                    isDiscoveryRunning = false;
                }
                probeSummaryLines.add(stepName + ": " + (probeStepPackets > 0 ? "FOUND " + probeStepPackets : "0 devices in 5.5s"));
                finishProbe("All fallback modes tested");
                return;
            default:
                finishProbe("Probe done");
                return;
        }

        if (failedWithError) {
            probeSummaryLines.add(stepName + ": FAIL " + failureLabel);
        } else if (probeStepPackets > 0) {
            probeAnyBleSucceeded = true;
            if (probeWorkingMode.isEmpty()) {
                probeWorkingMode = stepName;
            }
            probeSummaryLines.add(stepName + ": WORKING (" + probeStepPackets + " pkts)");
            appendEvent("PROBE_PASS", stepName + " received " + probeStepPackets + " BLE packets!", false, false);
        } else {
            probeSummaryLines.add(stepName + ": started OK, 0 BLE pkts in 3.5s");
            appendEvent("PROBE_ZERO", stepName + " did not fail immediately, but 0 BLE packets arrived in 3.5s", false, false);
        }

        mainHandler.postDelayed(probeAdvanceRunnable, PROBE_COOLDOWN_MS);
    }

    private void finishProbe(String reason) {
        stopProbeInternal();
        probeCompleted = true;

        StringBuilder summary = new StringBuilder();
        summary.append(reason).append(" -> ");
        for (int i = 0; i < probeSummaryLines.size(); i++) {
            if (i > 0) {
                summary.append(" | ");
            }
            summary.append(probeSummaryLines.get(i));
        }
        appendEvent("PROBE_SUMMARY", summary.toString(), false, false);
        if (!probeAnyBleSucceeded) {
            appendEvent(
                    "PROBE_VERDICT",
                    "No BLE scan API received packets. Headunit BT firmware/chip is Classic-only; use USB TPMS, phone mirroring, or ESP32 USB-OTG BLE bridge.",
                    false,
                    false
            );
        }
        renderEventLog();
        renderScanResults();
        updateScanStatusText();
        updateVerdictUi();
    }

    @SuppressLint("MissingPermission")
    @SuppressWarnings("deprecation")
    private void stopProbeInternal() {
        mainHandler.removeCallbacks(probeStepTimeoutRunnable);
        mainHandler.removeCallbacks(probeAdvanceRunnable);
        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);

        if (activeScanner != null && isProbing && probeStep >= PROBE_BLE_DEFAULT_1ARG && probeStep <= PROBE_BLE_BALANCED) {
            try {
                activeScanner.stopScan(scanCallback);
            } catch (Throwable ignored) {
            }
        }
        if (isLegacyScanning && activeAdapter != null) {
            try {
                activeAdapter.stopLeScan(legacyLeScanCallback);
            } catch (Throwable ignored) {
            }
            isLegacyScanning = false;
        }
        if (isDiscoveryRunning && activeAdapter != null) {
            try {
                activeAdapter.cancelDiscovery();
            } catch (Throwable ignored) {
            }
            isDiscoveryRunning = false;
        }

        isProbing = false;
        probeStep = PROBE_NONE;
        btnProbeAll.setText(R.string.btn_probe_all);
        btnScan.setEnabled(true);
    }

    @SuppressLint("MissingPermission")
    private void beginActualBleScan() {
        BluetoothManager btManager = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = btManager != null ? btManager.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(this, "BluetoothAdapter unavailable", Toast.LENGTH_SHORT).show();
            return;
        }

        BluetoothLeScanner scanner = adapter.getBluetoothLeScanner();
        if (scanner == null) {
            refreshDiagnostics();
            appendEvent("SCAN_FAIL", "getBluetoothLeScanner() returned null with BT ON", false, false);
            Toast.makeText(this, "BluetoothLeScanner is null — BLE stack unavailable", Toast.LENGTH_LONG).show();
            return;
        }

        discoveredMap.clear();
        probeCompleted = false;
        totalPackets = 0;
        lastScanErrorCode = null;
        scanAttempted = true;
        isScanning = true;
        scanElapsedSeconds = 0;
        activeScanner = scanner;

        ScanSettings.Builder settingsBuilder = new ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            settingsBuilder.setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES);
        }

        try {
            appendEvent("SCAN_START", "startScan(mode=LOW_LATENCY, callback=ALL_MATCHES)", false, false);
            scanner.startScan(null, settingsBuilder.build(), scanCallback);
        } catch (SecurityException se) {
            isScanning = false;
            appendEvent("SCAN_ERR", "SecurityException: " + se.getMessage(), false, false);
            Toast.makeText(this, "Permission denied starting BLE scan", Toast.LENGTH_LONG).show();
            refreshDiagnostics();
            return;
        } catch (IllegalStateException ise) {
            isScanning = false;
            appendEvent("SCAN_ERR", "IllegalStateException: " + ise.getMessage(), false, false);
            Toast.makeText(this, "Bluetooth is not ready: " + ise.getMessage(), Toast.LENGTH_LONG).show();
            refreshDiagnostics();
            return;
        }

        btnScan.setText(R.string.btn_scan_stop);
        renderScanResults();
        updateScanStatusText();
        updateVerdictUi();

        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);
        mainHandler.postDelayed(elapsedTickerRunnable, 1000L);
        mainHandler.postDelayed(uiFlushRunnable, UI_REFRESH_INTERVAL_MS);
    }

    @SuppressLint("MissingPermission")
    private void stopBleScan(boolean userStopped) {
        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);

        if (activeScanner != null && isScanning) {
            try {
                activeScanner.stopScan(scanCallback);
            } catch (Throwable ignored) {
            }
            appendEvent(
                    "SCAN_STOP",
                    (userStopped ? "Stopped by user" : "Stopped") + " (elapsed=" + scanElapsedSeconds + "s, pkts=" + totalPackets + ", devices=" + discoveredMap.size() + ")",
                    false,
                    false
            );
        }
        isScanning = false;
        activeScanner = null;
        btnScan.setText(R.string.btn_scan_start);

        renderEventLog();
        renderScanResults();
        updateScanStatusText();
        updateVerdictUi();
    }

    private void handleScanResult(int callbackType, ScanResult result) {
        if (result == null || result.getDevice() == null) {
            return;
        }
        final String address = result.getDevice().getAddress();
        if (address == null || address.isEmpty()) {
            return;
        }
        final boolean hasConnectPerm = BleDiagnostics.hasConnectPermission(this);

        mainHandler.post(() -> {
            if (!isScanning && !isProbing) {
                return;
            }
            totalPackets++;
            if (isProbing) {
                probeStepPackets++;
                probeAnyBleSucceeded = true;
                if (probeWorkingMode.isEmpty()) {
                    probeWorkingMode = "BLE Scanner Step " + (probeStep + 1);
                }
            }
            boolean isNew = !discoveredMap.containsKey(address);
            TpmsDetector.BleDeviceEntry entry = discoveredMap.get(address);
            if (entry == null) {
                entry = new TpmsDetector.BleDeviceEntry(address);
                discoveredMap.put(address, entry);
            }
            TpmsDetector.updateEntry(entry, result, hasConnectPerm);

            StringBuilder ev = new StringBuilder();
            ev.append(BleDiagnostics.describeCallbackType(callbackType))
                    .append(" ").append(address)
                    .append(" \"").append(entry.displayName()).append("\"")
                    .append(" ").append(result.getRssi()).append("dBm");
            if (entry.isLikelyTpms) {
                ev.append(" [TPMS/JK]");
            }
            if (!entry.manufacturerHexSummary.isEmpty()) {
                ev.append(" mfg=").append(entry.manufacturerHexSummary);
            }
            if (!entry.serviceUuidsSummary.isEmpty()) {
                ev.append(" uuid=").append(entry.serviceUuidsSummary);
            }
            appendEvent("SCAN_RESULT", ev.toString(), true, entry.isLikelyTpms, false);

            if (isNew || totalPackets == 1) {
                uiDirty = false;
                renderEventLog();
                renderScanResults();
                updateScanStatusText();
                updateVerdictUi();
            } else {
                uiDirty = true;
            }
        });
    }

    private void appendEvent(String tag, String message, boolean isScanResult, boolean isTpmsCandidate) {
        appendEvent(tag, message, isScanResult, isTpmsCandidate, true);
    }

    private void appendEvent(String tag, String message, boolean isScanResult, boolean isTpmsCandidate, boolean renderImmediately) {
        totalEvents++;
        String ts = timeFmt.format(new Date());
        String line = "[" + ts + "] " + tag + ": " + message;
        eventHistory.add(new BleEvent(line, isScanResult, isTpmsCandidate));
        if (eventHistory.size() > MAX_EVENT_LOG_LINES) {
            eventHistory.remove(0);
        }
        if (renderImmediately) {
            renderEventLog();
            updateScanStatusText();
        }
    }

    private void renderEventLog() {
        boolean tpmsOnly = cbTpmsOnly.isChecked();
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        for (BleEvent ev : eventHistory) {
            if (tpmsOnly && ev.isScanResult && !ev.isTpmsCandidate) {
                continue;
            }
            if (shown > 0) {
                sb.append('\n');
            }
            sb.append(ev.formattedLine);
            shown++;
        }
        if (shown == 0) {
            tvEventLog.setText(tpmsOnly
                    ? "No TPMS / JK Tyre scan events matched yet. Uncheck \"TPMS / JK Only\" to view all BLE events."
                    : getString(R.string.empty_events_hint));
        } else {
            tvEventLog.setText(sb.toString());
            svEventLog.post(() -> svEventLog.smoothScrollTo(0, tvEventLog.getHeight()));
        }
    }

    private void startUsbBleScanFlow() {
        TpmsMonitorService.stopMonitoring(this);
        UsbManager um = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (um == null) {
            appendEvent("USB_ERR", "UsbManager service unavailable", false, false);
            Toast.makeText(this, "UsbManager unavailable", Toast.LENGTH_SHORT).show();
            return;
        }

        List<UsbBleHciScanner.DongleCandidate> dongles = UsbBleHciScanner.findBluetoothDongles(this);
        if (dongles.isEmpty()) {
            UsbDevice realtekCd = UsbBleHciScanner.findRealtekModeSwitchDevice(this);
            if (realtekCd != null) {
                triggerRealtekModeSwitchAndRescan(um, realtekCd);
                return;
            }
            Map<String, UsbDevice> allUsb = um.getDeviceList();
            if (allUsb == null || allUsb.isEmpty()) {
                appendEvent("USB_NONE", "0 USB devices detected. Plug your USB Bluetooth dongle into the Topway USB OTG port and retry.", false, false);
                Toast.makeText(this, "No USB devices detected", Toast.LENGTH_LONG).show();
            } else {
                appendEvent("USB_NO_HCI", "Attached USB devices do not advertise standard BT class 0xE0:", false, false);
                for (UsbDevice d : allUsb.values()) {
                    StringBuilder info = new StringBuilder();
                    info.append(String.format(Locale.US, "%04X:%04X devCls=0x%02X intfs=%d",
                            d.getVendorId(), d.getProductId(), d.getDeviceClass(), d.getInterfaceCount()));
                    for (int i = 0; i < d.getInterfaceCount(); i++) {
                        UsbInterface intf = d.getInterface(i);
                        info.append(String.format(Locale.US, " [i%d:cls=0x%02X/sub=0x%02X/proto=0x%02X]",
                                i, intf.getInterfaceClass(), intf.getInterfaceSubclass(), intf.getInterfaceProtocol()));
                    }
                    appendEvent("USB_DEV", info.toString(), false, false);
                }
                Toast.makeText(this, "No standard 0xE0 USB Bluetooth dongle found (see event log)", Toast.LENGTH_LONG).show();
            }
            return;
        }

        if (dongles.size() == 1) {
            selectUsbDongle(um, dongles.get(0));
            return;
        }

        String[] labels = new String[dongles.size()];
        for (int i = 0; i < dongles.size(); i++) {
            labels[i] = dongles.get(i).describe();
        }
        new AlertDialog.Builder(this)
                .setTitle("Select USB Bluetooth Dongle")
                .setItems(labels, (d, which) -> selectUsbDongle(um, dongles.get(which)))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void triggerRealtekModeSwitchAndRescan(UsbManager um, UsbDevice realtekCd) {
        appendEvent("USB_MODESWITCH", String.format(Locale.US,
                "Detected Realtek Driver-CD %04X:%04X (intfs=%d) — attempting mode-switch to Bluetooth HCI...",
                realtekCd.getVendorId(), realtekCd.getProductId(), realtekCd.getInterfaceCount()), false, false);

        new Thread(() -> {
            UsbBleHciScanner.modeSwitchRealtek(this, realtekCd, new UsbBleHciScanner.Listener() {
                @Override
                public void onUsbLog(String tag, String message) {
                    mainHandler.post(() -> appendEvent(tag, message, false, false));
                }

                @Override
                public void onUsbLePacket(String macAddress, int addrType, int eventType, int rssi, byte[] adData) {
                }

                @Override
                public void onUsbStopped(String reason) {
                }
            });

            List<UsbBleHciScanner.DongleCandidate> found = null;
            for (int i = 0; i < 10; i++) {
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                    break;
                }
                List<UsbBleHciScanner.DongleCandidate> check = UsbBleHciScanner.findBluetoothDongles(this);
                if (!check.isEmpty()) {
                    found = check;
                    break;
                }
            }

            final List<UsbBleHciScanner.DongleCandidate> finalFound = found;
            mainHandler.post(() -> {
                if (finalFound != null && !finalFound.isEmpty()) {
                    appendEvent("USB_MODESWITCH", "Mode-switch succeeded! Found " + finalFound.get(0).describe(), false, false);
                    selectUsbDongle(um, finalFound.get(0));
                } else {
                    Map<String, UsbDevice> allUsb = um.getDeviceList();
                    StringBuilder sb = new StringBuilder("Mode-switch finished but no 0xE0 HCI interface appeared yet. USB devs=");
                    sb.append(allUsb != null ? allUsb.size() : 0);
                    if (allUsb != null) {
                        for (UsbDevice d : allUsb.values()) {
                            sb.append(String.format(Locale.US, " [%04X:%04X cls=0x%02X intfs=%d]",
                                    d.getVendorId(), d.getProductId(), d.getDeviceClass(), d.getInterfaceCount()));
                        }
                    }
                    appendEvent("USB_MODESWITCH", sb.toString(), false, false);
                }
            });
        }, "RealtekModeSwitch").start();
    }

    private void selectUsbDongle(UsbManager um, UsbBleHciScanner.DongleCandidate candidate) {
        if (um.hasPermission(candidate.device)) {
            beginUsbBleScan(candidate);
            return;
        }
        pendingUsbCandidate = candidate;
        appendEvent("USB_PERM", "Requesting Android USB permission for " + candidate.describe(), false, false);
        Intent permIntent = new Intent(ACTION_USB_PERMISSION);
        permIntent.setPackage(getPackageName());
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? PendingIntent.FLAG_MUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pi = PendingIntent.getBroadcast(this, 0, permIntent, flags);
        um.requestPermission(candidate.device, pi);
    }

    private void beginUsbBleScan(UsbBleHciScanner.DongleCandidate candidate) {
        discoveredMap.clear();
        probeCompleted = false;
        totalPackets = 0;
        usbPackets = 0;
        lastScanErrorCode = null;
        scanAttempted = true;
        isUsbScanning = true;
        scanElapsedSeconds = 0;

        btnUsbBle.setText(R.string.btn_usb_stop);
        renderScanResults();
        updateScanStatusText();
        updateVerdictUi();

        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);
        mainHandler.postDelayed(elapsedTickerRunnable, 1000L);
        mainHandler.postDelayed(uiFlushRunnable, UI_REFRESH_INTERVAL_MS);

        usbHciScanner.start(this, candidate, new UsbBleHciScanner.Listener() {
            @Override
            public void onUsbLog(String tag, String message) {
                mainHandler.post(() -> appendEvent(tag, message, false, false));
            }

            @Override
            public void onUsbLePacket(String macAddress, int addrType, int eventType, int rssi, byte[] adData) {
                mainHandler.post(() -> {
                    if (!isUsbScanning) {
                        return;
                    }
                    totalPackets++;
                    usbPackets++;
                    boolean isNew = !discoveredMap.containsKey(macAddress);
                    TpmsDetector.BleDeviceEntry entry = discoveredMap.get(macAddress);
                    if (entry == null) {
                        entry = new TpmsDetector.BleDeviceEntry(macAddress);
                        discoveredMap.put(macAddress, entry);
                    }
                    TpmsDetector.updateEntryFromLegacyBytes(entry, null, rssi, adData, false);
                    entry.connectableText = "USB HCI (addrType=" + addrType + ", evt=" + eventType + ")";

                    StringBuilder ev = new StringBuilder();
                    ev.append(macAddress)
                            .append(" \"").append(entry.displayName()).append("\"")
                            .append(" ").append(rssi).append("dBm");
                    if (entry.isLikelyTpms) {
                        ev.append(" [TPMS/JK]");
                    }
                    if (!entry.manufacturerHexSummary.isEmpty()) {
                        ev.append(" mfg=").append(entry.manufacturerHexSummary);
                    }
                    if (!entry.serviceUuidsSummary.isEmpty()) {
                        ev.append(" uuid=").append(entry.serviceUuidsSummary);
                    }
                    appendEvent("USB_BLE_ADV", ev.toString(), true, entry.isLikelyTpms, false);

                    if (isNew || usbPackets == 1) {
                        uiDirty = false;
                        renderEventLog();
                        renderScanResults();
                        updateScanStatusText();
                        updateVerdictUi();
                    } else {
                        uiDirty = true;
                    }
                });
            }

            @Override
            public void onUsbStopped(String reason) {
                mainHandler.post(() -> {
                    if (isUsbScanning) {
                        isUsbScanning = false;
                        mainHandler.removeCallbacks(elapsedTickerRunnable);
                        mainHandler.removeCallbacks(uiFlushRunnable);
                        btnUsbBle.setText(R.string.btn_usb_ble);
                        appendEvent("USB_STOP", reason + " (usbPkts=" + usbPackets + ", devices=" + discoveredMap.size() + ")", false, false);
                        renderScanResults();
                        updateScanStatusText();
                        updateVerdictUi();
                    }
                });
            }
        });
    }

    private void stopUsbBleScan() {
        mainHandler.removeCallbacks(elapsedTickerRunnable);
        mainHandler.removeCallbacks(uiFlushRunnable);
        if (usbHciScanner.isRunning() || isUsbScanning) {
            isUsbScanning = false;
            usbHciScanner.stop();
            btnUsbBle.setText(R.string.btn_usb_ble);
            appendEvent("USB_STOP", "Stopped USB BT scan (usbPkts=" + usbPackets + ", devices=" + discoveredMap.size() + ")", false, false);
            renderEventLog();
            renderScanResults();
            updateScanStatusText();
            updateVerdictUi();
        }
    }

    private void runRootBtCheck() {
        btnRootCheck.setEnabled(false);
        appendEvent("ROOT_CHECK", "Running su kernel/BT/USB inspection...", false, false);
        RootBtInspector.runAsync(lines -> mainHandler.post(() -> {
            btnRootCheck.setEnabled(true);
            for (String line : lines) {
                appendEvent("ROOT", line, false, false, false);
            }
            renderEventLog();
            updateScanStatusText();
        }));
    }

    private void updateScanStatusText() {
        int tpmsCount = countTpmsCandidates();
        if (isUsbScanning) {
            tvScanStatus.setText(String.format(
                    Locale.US,
                    "USB HCI LIVE (%02d:%02d) | Events: %d | USB Pkts: %d | Devices: %d | TPMS/JK: %d",
                    scanElapsedSeconds / 60, scanElapsedSeconds % 60,
                    totalEvents, usbPackets, discoveredMap.size(), tpmsCount
            ));
        } else if (isProbing) {
            tvScanStatus.setText(String.format(
                    Locale.US,
                    "PROBING Step %d/5 (%02d:%02d) | Events: %d | Pkts: %d | Devices: %d",
                    probeStep + 1, scanElapsedSeconds / 60, scanElapsedSeconds % 60,
                    totalEvents, totalPackets, discoveredMap.size()
            ));
        } else if (isScanning) {
            tvScanStatus.setText(String.format(
                    Locale.US,
                    "LIVE (%02d:%02d) | Events: %d | Packets: %d | Devices: %d | TPMS/JK: %d",
                    scanElapsedSeconds / 60, scanElapsedSeconds % 60,
                    totalEvents, totalPackets, discoveredMap.size(), tpmsCount
            ));
        } else if (probeCompleted) {
            tvScanStatus.setText(String.format(
                    Locale.US,
                    "Probe complete | BLE working=%s | Events: %d | Devices: %d",
                    probeAnyBleSucceeded ? "YES" : "NO", totalEvents, discoveredMap.size()
            ));
        } else if (lastScanErrorCode != null) {
            tvScanStatus.setText("Scan failed: " + BleDiagnostics.describeScanError(lastScanErrorCode) + " | Events: " + totalEvents);
        } else if (scanAttempted) {
            tvScanStatus.setText(String.format(
                    Locale.US,
                    "Stopped (%02d:%02d) | Events: %d | Packets: %d | Devices: %d | TPMS/JK: %d",
                    scanElapsedSeconds / 60, scanElapsedSeconds % 60,
                    totalEvents, totalPackets, discoveredMap.size(), tpmsCount
            ));
        } else {
            tvScanStatus.setText("Idle | Events logged: " + totalEvents + " — tap Start BLE Monitor, Probe All Modes, or USB BT Scan");
        }
    }

    private void renderDiagnosticList(LinearLayout container, List<BleDiagnostics.DiagnosticItem> items) {
        container.removeAllViews();
        int padV = dp(6);
        for (int i = 0; i < items.size(); i++) {
            BleDiagnostics.DiagnosticItem item = items.get(i);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(0, padV, 0, padV);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvLabel = new TextView(this);
            tvLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            tvLabel.setText(item.label);
            tvLabel.setTextColor(getColorCompat(R.color.text_primary));
            tvLabel.setTextSize(12.5f);

            TextView tvVal = new TextView(this);
            tvVal.setText(item.value);
            tvVal.setTextSize(12.5f);
            tvVal.setTypeface(null, Typeface.BOLD);
            tvVal.setTextColor(colorForStatus(item.status));

            top.addView(tvLabel);
            top.addView(tvVal);
            row.addView(top);

            if (item.note != null && !item.note.isEmpty()) {
                TextView tvNote = new TextView(this);
                tvNote.setText(item.note);
                tvNote.setTextColor(getColorCompat(R.color.text_muted));
                tvNote.setTextSize(11f);
                row.addView(tvNote);
            }

            container.addView(row);

            if (i < items.size() - 1) {
                View divider = new View(this);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1);
                divider.setLayoutParams(lp);
                divider.setBackgroundColor(getColorCompat(R.color.border_subtle));
                container.addView(divider);
            }
        }
    }

    private void renderScanResults() {
        scanResultsContainer.removeAllViews();
        boolean tpmsOnly = cbTpmsOnly.isChecked();

        List<TpmsDetector.BleDeviceEntry> sorted = getSortedDevices();
        List<TpmsDetector.BleDeviceEntry> visible = new ArrayList<>();
        for (TpmsDetector.BleDeviceEntry d : sorted) {
            if (!tpmsOnly || d.isLikelyTpms) {
                visible.add(d);
            }
        }

        if (visible.isEmpty()) {
            tvScanEmpty.setVisibility(View.VISIBLE);
            if (isScanning || isProbing) {
                tvScanEmpty.setText("Listening for Bluetooth / BLE advertisements...");
            } else if (scanAttempted && tpmsOnly && !sorted.isEmpty()) {
                tvScanEmpty.setText("Devices detected (" + sorted.size() + "), none matched JK Tyre / Treel naming. Uncheck \"TPMS / JK Only\" to inspect.");
            } else if (scanAttempted) {
                tvScanEmpty.setText("0 devices detected. Run \"Probe All Modes\" to test fallback BLE scan APIs, legacy startLeScan, Classic Discovery, and USB OTG.");
            } else {
                tvScanEmpty.setText(R.string.empty_scan_hint);
            }
            return;
        }

        tvScanEmpty.setVisibility(View.GONE);
        int pad = dp(8);
        int marginBottom = dp(6);

        for (TpmsDetector.BleDeviceEntry entry : visible) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(pad, pad, pad, pad);
            card.setBackgroundResource(entry.isLikelyTpms ? R.drawable.badge_pass : R.drawable.btn_secondary);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = marginBottom;
            card.setLayoutParams(lp);

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);

            TextView tvName = new TextView(this);
            tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            tvName.setText(entry.displayName());
            tvName.setTextColor(getColorCompat(R.color.text_primary));
            tvName.setTextSize(13.5f);
            tvName.setTypeface(null, Typeface.BOLD);

            TextView tvRssi = new TextView(this);
            tvRssi.setText(String.format(Locale.US, "%d dBm (%d pkts)", entry.lastRssi, entry.packetCount));
            tvRssi.setTextColor(getColorCompat(R.color.accent_cyan));
            tvRssi.setTextSize(11.5f);

            top.addView(tvName);
            top.addView(tvRssi);
            card.addView(top);

            if (entry.isLikelyTpms) {
                TextView tvBadge = new TextView(this);
                tvBadge.setText("TPMS / JK TYRE CANDIDATE (" + entry.tpmsReason + ")");
                tvBadge.setTextColor(getColorCompat(R.color.status_pass));
                tvBadge.setTextSize(11f);
                tvBadge.setTypeface(null, Typeface.BOLD);
                card.addView(tvBadge);
            }

            TextView tvMeta = new TextView(this);
            tvMeta.setText("MAC: " + entry.address + "  |  " + entry.connectableText + "  (tap for hex / GATT test)");
            tvMeta.setTextColor(getColorCompat(R.color.text_secondary));
            tvMeta.setTextSize(11f);
            card.addView(tvMeta);

            if (!entry.manufacturerHexSummary.isEmpty()) {
                TextView tvMfg = new TextView(this);
                tvMfg.setText("Mfg: " + entry.manufacturerHexSummary);
                tvMfg.setTextColor(getColorCompat(R.color.text_secondary));
                tvMfg.setTextSize(11f);
                tvMfg.setTypeface(Typeface.MONOSPACE);
                tvMfg.setMaxLines(2);
                tvMfg.setEllipsize(TextUtils.TruncateAt.END);
                card.addView(tvMfg);
            }

            if (!entry.serviceUuidsSummary.isEmpty()) {
                TextView tvUuids = new TextView(this);
                tvUuids.setText("UUIDs: " + entry.serviceUuidsSummary);
                tvUuids.setTextColor(getColorCompat(R.color.text_muted));
                tvUuids.setTextSize(11f);
                card.addView(tvUuids);
            }

            card.setOnClickListener(v -> showDeviceDetailDialog(entry));
            scanResultsContainer.addView(card);
        }
    }

    private void showDeviceDetailDialog(TpmsDetector.BleDeviceEntry entry) {
        StringBuilder details = new StringBuilder();
        details.append("Name: ").append(entry.displayName()).append("\n");
        details.append("MAC: ").append(entry.address).append("\n");
        details.append("Last RSSI: ").append(entry.lastRssi).append(" dBm (Max: ").append(entry.maxRssi).append(" dBm)\n");
        details.append("Packets Seen: ").append(entry.packetCount).append("\n");
        details.append("Type: ").append(entry.connectableText).append("\n");
        if (entry.isLikelyTpms) {
            details.append("TPMS Match: ").append(entry.tpmsReason).append("\n");
        }
        if (!entry.serviceUuidsSummary.isEmpty()) {
            details.append("Service UUIDs: ").append(entry.serviceUuidsSummary).append("\n");
        }
        if (!entry.manufacturerHexSummary.isEmpty()) {
            details.append("Manufacturer Data:\n").append(entry.manufacturerHexSummary).append("\n");
        }
        if (!entry.serviceDataSummary.isEmpty()) {
            details.append("Service Data:\n").append(entry.serviceDataSummary).append("\n");
        }
        if (!entry.rawRecordHex.isEmpty()) {
            details.append("Raw ScanRecord Hex:\n").append(entry.rawRecordHex);
        }

        final String text = details.toString();
        new AlertDialog.Builder(this)
                .setTitle("BLE Advertisement Inspector")
                .setMessage(text)
                .setPositiveButton("Test GATT", (d, w) -> testGattConnection(entry))
                .setNeutralButton("Copy Details", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("BLE Device", text));
                        Toast.makeText(this, "Copied device details", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    @SuppressLint("MissingPermission")
    private void testGattConnection(TpmsDetector.BleDeviceEntry entry) {
        if (!BleDiagnostics.hasConnectPermission(this)) {
            appendEvent("GATT_BLOCKED", "BLUETOOTH_CONNECT permission missing", false, false);
            requestNeededPermissions();
            return;
        }
        BluetoothDevice device = entry.lastDevice;
        if (device == null) {
            appendEvent("GATT_ERR", "No BluetoothDevice handle for " + entry.address, false, false);
            return;
        }
        closeActiveGatt();
        appendEvent("GATT_CONNECT", "connectGatt(TRANSPORT_LE) -> " + entry.address + " (" + entry.displayName() + ")", false, false);
        mainHandler.removeCallbacks(gattTimeoutRunnable);
        mainHandler.postDelayed(gattTimeoutRunnable, GATT_TEST_TIMEOUT_MS);

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                activeTestGatt = device.connectGatt(this, false, gattTestCallback, BluetoothDevice.TRANSPORT_LE);
            } else {
                activeTestGatt = device.connectGatt(this, false, gattTestCallback);
            }
        } catch (SecurityException se) {
            mainHandler.removeCallbacks(gattTimeoutRunnable);
            appendEvent("GATT_ERR", "SecurityException: " + se.getMessage(), false, false);
        } catch (Throwable t) {
            mainHandler.removeCallbacks(gattTimeoutRunnable);
            appendEvent("GATT_ERR", "connectGatt threw " + t.getClass().getSimpleName() + ": " + t.getMessage(), false, false);
        }
    }

    @SuppressLint("MissingPermission")
    private void closeActiveGatt() {
        mainHandler.removeCallbacks(gattTimeoutRunnable);
        if (activeTestGatt != null) {
            try {
                activeTestGatt.disconnect();
            } catch (Throwable ignored) {
            }
            try {
                activeTestGatt.close();
            } catch (Throwable ignored) {
            }
            activeTestGatt = null;
        }
    }

    private List<TpmsDetector.BleDeviceEntry> getSortedDevices() {
        List<TpmsDetector.BleDeviceEntry> list = new ArrayList<>(discoveredMap.values());
        Collections.sort(list, (a, b) -> {
            if (a.isLikelyTpms != b.isLikelyTpms) {
                return a.isLikelyTpms ? -1 : 1;
            }
            return Integer.compare(b.lastRssi, a.lastRssi);
        });
        return list;
    }

    private int countTpmsCandidates() {
        int count = 0;
        for (TpmsDetector.BleDeviceEntry d : discoveredMap.values()) {
            if (d.isLikelyTpms) {
                count++;
            }
        }
        return count;
    }

    @SuppressLint("MissingPermission")
    private void requestEnableBluetooth() {
        try {
            Intent enableIntent = new Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE);
            startActivityForResult(enableIntent, REQ_ENABLE_BT);
        } catch (Throwable t) {
            startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
        }
    }

    private void requestNeededPermissions() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            refreshDiagnostics();
            return;
        }
        String[] perms = BleDiagnostics.getRequiredRuntimePermissions();
        if (perms.length > 0) {
            requestPermissions(perms, REQ_PERMISSIONS);
        }
    }

    private void openLocationSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS));
        } catch (Throwable t) {
            Toast.makeText(this, "Unable to open Location settings", Toast.LENGTH_SHORT).show();
        }
    }

    private void copyReportToClipboard() {
        String report = buildReportTextSnapshot();
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Headunit BLE Report", report));
            Toast.makeText(this, "Diagnostic report & BLE event log copied", Toast.LENGTH_SHORT).show();
        }
    }

    private String buildReportTextSnapshot() {
        if (latestSnapshot == null) {
            refreshDiagnostics();
        }
        List<String> lines = new ArrayList<>(eventHistory.size());
        for (BleEvent ev : eventHistory) {
            lines.add(ev.formattedLine);
        }
        return BleDiagnostics.buildFullReport(
                latestSnapshot,
                scanAttempted,
                totalPackets,
                discoveredMap.size(),
                countTpmsCandidates(),
                lastScanErrorCode,
                getSortedDevices(),
                lines
        );
    }

    private String buildEventsSnapshot() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < eventHistory.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(eventHistory.get(i).formattedLine);
        }
        return sb.toString();
    }

    private String buildDevicesSnapshot() {
        List<TpmsDetector.BleDeviceEntry> devices = getSortedDevices();
        if (devices.isEmpty()) {
            return "0 BLE devices discovered.\n";
        }
        StringBuilder sb = new StringBuilder();
        for (TpmsDetector.BleDeviceEntry d : devices) {
            sb.append(d.displayName())
                    .append(" [").append(d.address).append("]")
                    .append(" RSSI=").append(d.lastRssi).append("dBm")
                    .append(" pkts=").append(d.packetCount)
                    .append(" ").append(d.connectableText);
            if (d.isLikelyTpms) {
                sb.append(" [TPMS/JK: ").append(d.tpmsReason).append("]");
            }
            if (!d.manufacturerHexSummary.isEmpty()) {
                sb.append(" mfg=").append(d.manufacturerHexSummary);
            }
            if (!d.serviceUuidsSummary.isEmpty()) {
                sb.append(" uuids=").append(d.serviceUuidsSummary);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    private String buildJsonSnapshot() {
        if (latestSnapshot == null) {
            refreshDiagnostics();
        }
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"verdictTitle\": ").append(DebugHttpServer.jsonString(tvVerdictTitle.getText().toString())).append(",\n");
        sb.append("  \"verdictDetail\": ").append(DebugHttpServer.jsonString(tvVerdictDetail.getText().toString())).append(",\n");
        sb.append("  \"isScanning\": ").append(isScanning).append(",\n");
        sb.append("  \"isProbing\": ").append(isProbing).append(",\n");
        sb.append("  \"isUsbScanning\": ").append(isUsbScanning).append(",\n");
        sb.append("  \"totalEvents\": ").append(totalEvents).append(",\n");
        sb.append("  \"totalPackets\": ").append(totalPackets).append(",\n");
        sb.append("  \"usbPackets\": ").append(usbPackets).append(",\n");
        sb.append("  \"uniqueDevices\": ").append(discoveredMap.size()).append(",\n");
        sb.append("  \"tpmsCandidates\": ").append(countTpmsCandidates()).append(",\n");
        sb.append("  \"capabilities\": [");
        for (int i = 0; i < latestSnapshot.capabilityChecks.size(); i++) {
            BleDiagnostics.DiagnosticItem item = latestSnapshot.capabilityChecks.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"label\":").append(DebugHttpServer.jsonString(item.label))
                    .append(",\"value\":").append(DebugHttpServer.jsonString(item.value))
                    .append(",\"status\":").append(DebugHttpServer.jsonString(item.status.name()))
                    .append("}");
        }
        sb.append("],\n");
        sb.append("  \"deviceInfo\": [");
        for (int i = 0; i < latestSnapshot.deviceInfoItems.size(); i++) {
            BleDiagnostics.DiagnosticItem item = latestSnapshot.deviceInfoItems.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"label\":").append(DebugHttpServer.jsonString(item.label))
                    .append(",\"value\":").append(DebugHttpServer.jsonString(item.value))
                    .append(",\"note\":").append(DebugHttpServer.jsonString(item.note))
                    .append("}");
        }
        sb.append("],\n");
        sb.append("  \"devices\": [");
        List<TpmsDetector.BleDeviceEntry> devices = getSortedDevices();
        for (int i = 0; i < devices.size(); i++) {
            TpmsDetector.BleDeviceEntry d = devices.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"address\":").append(DebugHttpServer.jsonString(d.address))
                    .append(",\"name\":").append(DebugHttpServer.jsonString(d.displayName()))
                    .append(",\"rssi\":").append(d.lastRssi)
                    .append(",\"packets\":").append(d.packetCount)
                    .append(",\"isLikelyTpms\":").append(d.isLikelyTpms)
                    .append(",\"mfgHex\":").append(DebugHttpServer.jsonString(d.manufacturerHexSummary))
                    .append(",\"uuids\":").append(DebugHttpServer.jsonString(d.serviceUuidsSummary))
                    .append(",\"rawHex\":").append(DebugHttpServer.jsonString(d.rawRecordHex))
                    .append("}");
        }
        sb.append("],\n");
        sb.append("  \"events\": [");
        for (int i = 0; i < eventHistory.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(DebugHttpServer.jsonString(eventHistory.get(i).formattedLine));
        }
        sb.append("]\n}\n");
        return sb.toString();
    }

    private String triggerRemoteAction(String action) {
        appendEvent("HTTP_ACTION", "Remote trigger: " + action, false, false);
        switch (action) {
            case "probe":
                if (!isProbing) {
                    if (isScanning) {
                        stopBleScan(false);
                    }
                    if (isUsbScanning) {
                        stopUsbBleScan();
                    }
                    startBleScanFlow(true);
                }
                return "Started Probe All Modes";
            case "usb-scan":
                if (!isUsbScanning) {
                    if (isScanning) {
                        stopBleScan(false);
                    }
                    if (isProbing) {
                        finishProbe("Stopped for remote USB BT scan");
                    }
                    startUsbBleScanFlow();
                }
                return "Triggered USB BT Scan";
            case "usb-stop":
                stopUsbBleScan();
                return "Stopped USB BT Scan";
            case "root-check":
                runRootBtCheck();
                return "Started Root Check";
            case "ble-start":
                if (!isScanning && !isProbing) {
                    if (isUsbScanning) {
                        stopUsbBleScan();
                    }
                    startBleScanFlow(false);
                }
                return "Started BLE Monitor";
            case "ble-stop":
                if (isScanning) {
                    stopBleScan(true);
                }
                if (isProbing) {
                    finishProbe("Stopped remotely");
                }
                return "Stopped BLE Monitor";
            case "refresh":
                refreshDiagnostics();
                return "Refreshed hardware/USB diagnostics";
            case "clear":
                eventHistory.clear();
                totalEvents = 0;
                renderEventLog();
                updateScanStatusText();
                return "Cleared event log";
            default:
                return "Unknown action: " + action;
        }
    }

    private String runOnMainSync(java.util.concurrent.Callable<String> task) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try {
                return task.call();
            } catch (Exception e) {
                return "Error: " + e.getMessage();
            }
        }
        AtomicReference<String> ref = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        mainHandler.post(() -> {
            try {
                ref.set(task.call());
            } catch (Throwable t) {
                ref.set("Error: " + t.getMessage());
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500L, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
        return ref.get();
    }

    private void startDebugHttpServer() {
        if (debugHttpServer == null) {
            debugHttpServer = new DebugHttpServer(DebugHttpServer.DEFAULT_PORT, new DebugHttpServer.HandlerDelegate() {
                @Override
                public String getReportText() {
                    return runOnMainSync(MainActivity.this::buildReportTextSnapshot);
                }

                @Override
                public String getReportJson() {
                    return runOnMainSync(MainActivity.this::buildJsonSnapshot);
                }

                @Override
                public String getEventsText() {
                    return runOnMainSync(MainActivity.this::buildEventsSnapshot);
                }

                @Override
                public String getDevicesText() {
                    return runOnMainSync(MainActivity.this::buildDevicesSnapshot);
                }

                @Override
                public String triggerAction(String actionPath) {
                    return runOnMainSync(() -> triggerRemoteAction(actionPath));
                }

                @Override
                public void onHttpActivity(String method, String path, String remoteIp) {
                    mainHandler.post(() -> {
                        if (debugHttpServer != null && debugHttpServer.isRunning()) {
                            String ip = DebugHttpServer.getLocalIpv4Address();
                            String url = "http://" + (ip.isEmpty() ? "<headunit-ip>" : ip) + ":" + DebugHttpServer.DEFAULT_PORT + "/";
                            tvDebugUrl.setText("Debug HTTP ON: " + url + " | Last: " + method + " " + path + " (" + remoteIp + ")");
                        }
                    });
                }
            });
        }

        boolean ok = debugHttpServer.start();
        String ip = DebugHttpServer.getLocalIpv4Address();
        if (ok) {
            String url = "http://" + (ip.isEmpty() ? "<headunit-ip>" : ip) + ":" + DebugHttpServer.DEFAULT_PORT + "/";
            tvDebugUrl.setText("Debug HTTP ON: " + url + " (/report, /json)");
            btnHttpServer.setText(R.string.btn_http_stop);
            appendEvent("HTTP_DEBUG", "Debug server listening on " + url, false, false);
        } else {
            String err = debugHttpServer.getLastError();
            tvDebugUrl.setText("Debug HTTP ERR: " + err);
            btnHttpServer.setText(R.string.btn_http_start);
            appendEvent("HTTP_DEBUG_ERR", "Failed to bind :" + DebugHttpServer.DEFAULT_PORT + " -> " + err, false, false);
        }
    }

    private void stopDebugHttpServer() {
        if (debugHttpServer != null) {
            debugHttpServer.stop();
        }
        tvDebugUrl.setText("Debug HTTP OFF (tap \"Start HTTP :8765\" to expose)");
        btnHttpServer.setText(R.string.btn_http_start);
        appendEvent("HTTP_DEBUG", "Debug HTTP server stopped", false, false);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_ENABLE_BT) {
            refreshDiagnostics();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMISSIONS) {
            appendEvent("PERMS", "Permission dialog completed (scanPerm=" + BleDiagnostics.hasRequiredScanPermissions(this) + ")", false, false);
            refreshDiagnostics();
        }
    }

    private int colorForStatus(BleDiagnostics.Status status) {
        switch (status) {
            case PASS:
                return getColorCompat(R.color.status_pass);
            case WARN:
                return getColorCompat(R.color.status_warn);
            case FAIL:
                return getColorCompat(R.color.status_fail);
            default:
                return getColorCompat(R.color.accent_cyan);
        }
    }

    private int getColorCompat(int colorRes) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return getColor(colorRes);
        }
        return getResources().getColor(colorRes);
    }

    private int dp(int value) {
        float density = getResources().getDisplayMetrics().density;
        return Math.round(value * density);
    }
}
