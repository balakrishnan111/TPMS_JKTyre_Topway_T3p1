package com.headunit.blechecker;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.List;

/**
 * Foreground service that continuously reads JK Tyre / Treel BLE TPMS packets via
 * USB BT Dongle or Native BLE so threshold overlay alerts pop up over any active app or CarPlay.
 */
public class TpmsMonitorService extends Service {

    public static final String ACTION_START = "com.headunit.blechecker.action.START_MONITOR";
    public static final String ACTION_RESTART = "com.headunit.blechecker.action.RESTART_MONITOR";
    public static final String ACTION_STOP = "com.headunit.blechecker.action.STOP_MONITOR";
    private static final String ACTION_USB_PERMISSION = "com.headunit.blechecker.USB_TPMS_SERVICE_PERM";

    private static final String CHANNEL_ID = "tpms_monitor_channel";
    private static final int NOTIF_ID = 4101;

    private static volatile boolean scanningFlag = false;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final UsbBleHciScanner usbScanner = new UsbBleHciScanner();
    private UsbBleHciScanner.DongleCandidate pendingCandidate;
    private BluetoothLeScanner nativeScanner;
    private ScanCallback nativeCallback;
    private boolean isNativeScanning = false;
    private boolean usbReceiverRegistered = false;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            TpmsStore store = TpmsStore.getInstance(TpmsMonitorService.this);
            if (ACTION_USB_PERMISSION.equals(action)) {
                boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
                if (granted && pendingCandidate != null) {
                    UsbBleHciScanner.DongleCandidate cand = pendingCandidate;
                    pendingCandidate = null;
                    startHciScan(cand);
                } else {
                    pendingCandidate = null;
                }
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                if (!TpmsStore.SOURCE_NATIVE.equals(store.btSource)) {
                    stopScanning();
                    handler.postDelayed(() -> startScanFlow(), 600);
                }
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                if (scanningFlag && !isNativeScanning) {
                    stopScanning();
                }
            }
        }
    };

    public static boolean isScanning() {
        return scanningFlag;
    }

    public static void startMonitoring(Context ctx) {
        sendAction(ctx, ACTION_START);
    }

    public static void restartMonitoring(Context ctx) {
        sendAction(ctx, ACTION_RESTART);
    }

    public static void stopMonitoring(Context ctx) {
        sendAction(ctx, ACTION_STOP);
    }

    private static void sendAction(Context ctx, String action) {
        if (ctx == null) {
            return;
        }
        Intent i = new Intent(ctx.getApplicationContext(), TpmsMonitorService.class);
        i.setAction(action);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ACTION_STOP.equals(action)) {
                ctx.getApplicationContext().startForegroundService(i);
            } else {
                ctx.getApplicationContext().startService(i);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(usbReceiver, filter);
        }
        usbReceiverRegistered = true;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopScanning();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }

        ensureForeground();
        TpmsStore store = TpmsStore.getInstance(this);
        store.load();

        if (ACTION_RESTART.equals(action)) {
            stopScanning();
            startScanFlow();
            TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
        } else if (!scanningFlag) {
            startScanFlow();
            TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopScanning();
        if (usbReceiverRegistered) {
            try {
                unregisterReceiver(usbReceiver);
            } catch (Throwable ignored) {
            }
            usbReceiverRegistered = false;
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureForeground() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                    NotificationChannel ch = new NotificationChannel(
                            CHANNEL_ID,
                            "TPMS Background Monitor",
                            NotificationManager.IMPORTANCE_LOW
                    );
                    ch.setShowBadge(false);
                    nm.createNotificationChannel(ch);
                }
            }

            Intent openIntent = new Intent(this, TpmsDashboardActivity.class);
            int pFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                    ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getActivity(this, 0, openIntent, pFlags);

            Notification.Builder nb = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);

            nb.setContentTitle("TPMS")
                    .setContentText("Monitoring tyre pressure & temperature")
                    .setSmallIcon(R.drawable.ic_tpms_battery)
                    .setContentIntent(pi)
                    .setOngoing(true);

            startForeground(NOTIF_ID, nb.build());
        } catch (Throwable ignored) {
        }
    }

    private void startScanFlow() {
        TpmsStore store = TpmsStore.getInstance(this);
        if (TpmsStore.SOURCE_NATIVE.equals(store.btSource)) {
            startNativeBleFlow();
            return;
        }
        if (TpmsStore.SOURCE_AUTO.equals(store.btSource)) {
            boolean hasUsb = !UsbBleHciScanner.findBluetoothDongles(this).isEmpty()
                    || UsbBleHciScanner.findRealtekModeSwitchDevice(this) != null;
            if (!hasUsb) {
                startNativeBleFlow();
                return;
            }
        }
        startUsbTpmsFlow();
    }

    @SuppressLint("MissingPermission")
    private void startNativeBleFlow() {
        if (!hasNativeBlePermissions()) {
            return;
        }
        BluetoothManager bm = (BluetoothManager) getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm != null ? bm.getAdapter() : BluetoothAdapter.getDefaultAdapter();
        if (adapter == null || !adapter.isEnabled()) {
            return;
        }
        nativeScanner = adapter.getBluetoothLeScanner();
        if (nativeScanner == null) {
            return;
        }

        nativeCallback = new ScanCallback() {
            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                if (!isNativeScanning || result == null || result.getDevice() == null) {
                    return;
                }
                String addr = result.getDevice().getAddress();
                TpmsDetector.BleDeviceEntry entry = new TpmsDetector.BleDeviceEntry(addr);
                TpmsDetector.updateEntry(entry, result, true);
                handleDetectedEntry(entry);
            }

            @Override
            public void onScanFailed(int errorCode) {
                handler.post(() -> {
                    isNativeScanning = false;
                    scanningFlag = false;
                });
            }
        };

        try {
            ScanSettings settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
            nativeScanner.startScan(null, settings, nativeCallback);
            isNativeScanning = true;
            scanningFlag = true;
        } catch (Throwable t) {
            isNativeScanning = false;
            scanningFlag = false;
        }
    }

    private boolean hasNativeBlePermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            return checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    private void startUsbTpmsFlow() {
        UsbManager um = (UsbManager) getSystemService(Context.USB_SERVICE);
        if (um == null) {
            return;
        }
        List<UsbBleHciScanner.DongleCandidate> dongles = UsbBleHciScanner.findBluetoothDongles(this);
        if (dongles.isEmpty()) {
            UsbDevice realtekCd = UsbBleHciScanner.findRealtekModeSwitchDevice(this);
            if (realtekCd != null) {
                runModeSwitchAndStart(realtekCd);
            }
            return;
        }
        UsbBleHciScanner.DongleCandidate cand = dongles.get(0);
        if (um.hasPermission(cand.device)) {
            startHciScan(cand);
        } else {
            pendingCandidate = cand;
            Intent permIntent = new Intent(ACTION_USB_PERMISSION);
            permIntent.setPackage(getPackageName());
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    ? PendingIntent.FLAG_MUTABLE
                    : PendingIntent.FLAG_UPDATE_CURRENT;
            PendingIntent pi = PendingIntent.getBroadcast(this, 0, permIntent, flags);
            um.requestPermission(cand.device, pi);
        }
    }

    private void runModeSwitchAndStart(UsbDevice realtekCd) {
        new Thread(() -> {
            UsbBleHciScanner.modeSwitchRealtek(this, realtekCd, new UsbBleHciScanner.Listener() {
                @Override
                public void onUsbLog(String tag, String message) {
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
            handler.post(() -> {
                if (finalFound != null && !finalFound.isEmpty()) {
                    startUsbTpmsFlow();
                }
            });
        }, "TpmsServiceModeSwitch").start();
    }

    private void startHciScan(UsbBleHciScanner.DongleCandidate candidate) {
        scanningFlag = true;
        usbScanner.start(this, candidate, new UsbBleHciScanner.Listener() {
            @Override
            public void onUsbLog(String tag, String message) {
            }

            @Override
            public void onUsbLePacket(String macAddress, int addrType, int eventType, int rssi, byte[] adData) {
                TpmsDetector.BleDeviceEntry entry = new TpmsDetector.BleDeviceEntry(macAddress);
                TpmsDetector.updateEntryFromLegacyBytes(entry, null, rssi, adData, false);
                handleDetectedEntry(entry);
            }

            @Override
            public void onUsbStopped(String reason) {
                handler.post(() -> scanningFlag = false);
            }
        });
    }

    private void handleDetectedEntry(TpmsDetector.BleDeviceEntry entry) {
        if (entry == null || !entry.isLikelyTpms || entry.lastReading == null) {
            return;
        }
        TpmsStore store = TpmsStore.getInstance(this);
        store.ingestBleEntry(entry);
        store.notifyListeners();
        TpmsAlertOverlayManager.getInstance().evaluateAndMaybeShow(this, store);
    }

    @SuppressLint("MissingPermission")
    private void stopScanning() {
        scanningFlag = false;
        usbScanner.stop();
        if (isNativeScanning && nativeScanner != null && nativeCallback != null) {
            try {
                nativeScanner.stopScan(nativeCallback);
            } catch (Throwable ignored) {
            }
        }
        isNativeScanning = false;
        nativeCallback = null;
    }
}
