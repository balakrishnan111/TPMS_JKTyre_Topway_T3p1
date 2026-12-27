package com.headunit.blechecker;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Runs a non-destructive root (su) inspection of kernel Bluetooth/USB-HCI state
 * and Android Bluetooth stack logs on rooted Topway headunits.
 */
public final class RootBtInspector {

    public interface Callback {
        void onComplete(List<String> lines);
    }

    private RootBtInspector() {
    }

    public static void runAsync(Callback callback) {
        new Thread(() -> {
            List<String> lines = new ArrayList<>();
            Process proc = null;
            try {
                String script =
                        "echo '--- id ---'; id; " +
                        "echo '--- /sys/class/bluetooth ---'; ls -la /sys/class/bluetooth 2>/dev/null || echo 'none'; " +
                        "echo '--- kernel bt config ---'; zcat /proc/config.gz 2>/dev/null | grep -E 'CONFIG_BT=|CONFIG_BT_LE=|CONFIG_BT_HCIBTUSB=|CONFIG_USB_ACM=' || echo 'config.gz unavailable'; " +
                        "echo '--- lsmod ---'; lsmod 2>/dev/null | head -n 20 || echo 'lsmod unavailable'; " +
                        "echo '--- usb devices ---'; for d in /sys/bus/usb/devices/*; do " +
                        "  [ -f \"$d/idVendor\" ] && echo \"$(basename $d): $(cat $d/idVendor):$(cat $d/idProduct) cls=$(cat $d/bDeviceClass 2>/dev/null) $(cat $d/manufacturer 2>/dev/null) $(cat $d/product 2>/dev/null)\"; " +
                        "done; " +
                        "echo '--- /dev/bus/usb ---'; ls -la /dev/bus/usb/*/* 2>/dev/null | head -n 15; " +
                        "echo '--- bt processes ---'; ps -A 2>/dev/null | grep -i -E 'bt|blue|tw|ts' | head -n 20 || ps | grep -i -E 'bt|blue|tw|ts' | head -n 20; " +
                        "echo '--- bt props ---'; getprop | grep -i -E 'bluetooth|\\.bt\\.|topway|ro\\.tw\\.' | head -n 25; " +
                        "echo '--- dmesg bt/usb ---'; dmesg 2>/dev/null | grep -i -E 'bluetooth|btusb|hci|ohci|ehci|usb 3-|usbfs' | tail -n 25; " +
                        "echo '--- logcat bt/usb ---'; logcat -d -t 40 2>/dev/null | grep -i -E 'bluetooth|gatt|blescan|bt_btif|bt_hci|usb|topway' | tail -n 20";

                proc = new ProcessBuilder("su", "-c", script)
                        .redirectErrorStream(true)
                        .start();

                BufferedReader reader = new BufferedReader(new InputStreamReader(proc.getInputStream()));
                String line;
                while ((line = reader.readLine()) != null) {
                    if (!line.trim().isEmpty()) {
                        lines.add(line);
                    }
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    proc.waitFor(8, TimeUnit.SECONDS);
                } else {
                    proc.waitFor();
                }
                lines.add("su exitCode=" + proc.exitValue());
            } catch (Throwable t) {
                lines.add("Root check failed: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                if (proc != null) {
                    try {
                        proc.destroy();
                    } catch (Throwable ignored) {
                    }
                }
            }
            callback.onComplete(lines);
        }, "RootBtInspector").start();
    }
}
