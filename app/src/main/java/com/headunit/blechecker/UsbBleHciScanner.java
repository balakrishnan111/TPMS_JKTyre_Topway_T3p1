package com.headunit.blechecker;

import android.content.Context;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Direct userspace USB-HCI Bluetooth LE scanner using Android UsbManager.
 * Drives an external USB Bluetooth dongle (0xE0/0x01/0x01) over USB Host APIs
 * without relying on Topway's built-in Bluetooth HAL or kernel btusb drivers.
 */
public final class UsbBleHciScanner {

    public interface Listener {
        void onUsbLog(String tag, String message);
        void onUsbLePacket(String macAddress, int addrType, int eventType, int rssi, byte[] adData);
        void onUsbStopped(String reason);
    }

    public static final class DongleCandidate {
        public final UsbDevice device;
        public final UsbInterface hciInterface;
        public final UsbEndpoint intInEndpoint;
        public final UsbEndpoint bulkOutEndpoint;
        public final boolean isStandardBtClass;

        public DongleCandidate(
                UsbDevice device,
                UsbInterface hciInterface,
                UsbEndpoint intInEndpoint,
                UsbEndpoint bulkOutEndpoint,
                boolean isStandardBtClass
        ) {
            this.device = device;
            this.hciInterface = hciInterface;
            this.intInEndpoint = intInEndpoint;
            this.bulkOutEndpoint = bulkOutEndpoint;
            this.isStandardBtClass = isStandardBtClass;
        }

        public String describe() {
            String prod = "";
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && device.getProductName() != null) {
                prod = " " + device.getProductName().trim();
            }
            return String.format(
                    Locale.US,
                    "%04X:%04X%s (intf=%d, class=0x%02X)",
                    device.getVendorId(),
                    device.getProductId(),
                    prod,
                    hciInterface.getId(),
                    hciInterface.getInterfaceClass()
            );
        }
    }

    private static final int HCI_EVENT_CMD_COMPLETE = 0x0E;
    private static final int HCI_EVENT_CMD_STATUS = 0x0F;
    private static final int HCI_EVENT_LE_META = 0x3E;
    private static final int HCI_LE_SUBEVENT_ADV_REPORT = 0x02;

    private static final int OP_RESET = 0x0C03;
    private static final int OP_SET_EVENT_MASK = 0x0C01;
    private static final int OP_READ_LOCAL_VERSION = 0x1001;
    private static final int OP_READ_LOCAL_COMMANDS = 0x1002;
    private static final int OP_READ_LOCAL_FEATURES = 0x1003;
    private static final int OP_READ_BD_ADDR = 0x1009;
    private static final int OP_LE_SET_EVENT_MASK = 0x2001;
    private static final int OP_LE_SET_SCAN_PARAMS = 0x200B;
    private static final int OP_LE_SET_SCAN_ENABLE = 0x200C;
    private static final int OP_RTL_DOWNLOAD = 0xFC20;
    private static final int OP_RTL_READ_ROM_VER = 0xFC6D;

    private volatile boolean running = false;
    private volatile int activeReqType = 0x20;
    private volatile int activeIndex = 0;
    private volatile int lastMfgId = -1;
    private volatile int lastLmpSub = -1;
    private volatile int lastHciRev = -1;
    private volatile int lastRtlRomVer = 0;
    private Context appContext;
    private Thread readerThread;
    private UsbDeviceConnection connection;
    private UsbInterface claimedInterface;

    public static List<DongleCandidate> findBluetoothDongles(Context context) {
        List<DongleCandidate> out = new ArrayList<>();
        UsbManager um = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (um == null) {
            return out;
        }
        Map<String, UsbDevice> map = um.getDeviceList();
        if (map == null) {
            return out;
        }
        for (UsbDevice dev : map.values()) {
            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface intf = dev.getInterface(i);
                boolean isStdBt = intf.getInterfaceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER
                        && intf.getInterfaceSubclass() == 0x01
                        && intf.getInterfaceProtocol() == 0x01;
                boolean isBtClassFallback = dev.getDeviceClass() == UsbConstants.USB_CLASS_WIRELESS_CONTROLLER
                        && intf.getId() == 0;
                if (!isStdBt && !isBtClassFallback) {
                    continue;
                }
                UsbEndpoint intIn = findEndpoint(intf, UsbConstants.USB_ENDPOINT_XFER_INT, UsbConstants.USB_DIR_IN);
                UsbEndpoint bulkOut = findEndpoint(intf, UsbConstants.USB_ENDPOINT_XFER_BULK, UsbConstants.USB_DIR_OUT);
                if (intIn != null) {
                    out.add(new DongleCandidate(dev, intf, intIn, bulkOut, isStdBt));
                    break;
                }
            }
        }
        return out;
    }

    private static UsbEndpoint findEndpoint(UsbInterface intf, int type, int dir) {
        for (int e = 0; e < intf.getEndpointCount(); e++) {
            UsbEndpoint ep = intf.getEndpoint(e);
            if (ep.getType() == type && ep.getDirection() == dir) {
                return ep;
            }
        }
        return null;
    }

    public static UsbDevice findRealtekModeSwitchDevice(Context context) {
        UsbManager um = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (um == null) {
            return null;
        }
        Map<String, UsbDevice> map = um.getDeviceList();
        if (map == null) {
            return null;
        }
        for (UsbDevice dev : map.values()) {
            if (dev.getVendorId() == 0x0BDA && dev.getProductId() == 0x1A2B) {
                return dev;
            }
        }
        return null;
    }

    public static boolean modeSwitchRealtek(Context context, UsbDevice dev, Listener listener) {
        boolean switchedViaUsb = false;
        UsbManager um = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (um != null && dev != null && dev.getInterfaceCount() > 0 && um.hasPermission(dev)) {
            for (int i = 0; i < dev.getInterfaceCount(); i++) {
                UsbInterface intf = dev.getInterface(i);
                if (intf.getInterfaceClass() == UsbConstants.USB_CLASS_MASS_STORAGE) {
                    UsbEndpoint bulkOut = findEndpoint(intf, UsbConstants.USB_ENDPOINT_XFER_BULK, UsbConstants.USB_DIR_OUT);
                    if (bulkOut != null) {
                        UsbDeviceConnection conn = um.openDevice(dev);
                        if (conn != null) {
                            if (conn.claimInterface(intf, true)) {
                                // StandardEject CBW 1: PREVENT_ALLOW_MEDIUM_REMOVAL (0x1E)
                                byte[] cbw1 = new byte[]{
                                        0x55, 0x53, 0x42, 0x43, 0x12, 0x34, 0x56, 0x78,
                                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x06, 0x1E,
                                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
                                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
                                };
                                // StandardEject CBW 2: START_STOP_UNIT (0x1B, LoEj=1, Start=0)
                                byte[] cbw2 = new byte[]{
                                        0x55, 0x53, 0x42, 0x43, 0x12, 0x34, 0x56, 0x79,
                                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x06, 0x1B,
                                        0x00, 0x00, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00,
                                        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
                                };
                                int r1 = conn.bulkTransfer(bulkOut, cbw1, cbw1.length, 1000);
                                int r2 = conn.bulkTransfer(bulkOut, cbw2, cbw2.length, 1000);
                                listener.onUsbLog("USB_MODESWITCH", "Bulk SCSI eject rc1=" + r1 + " rc2=" + r2);
                                conn.releaseInterface(intf);
                                switchedViaUsb = (r2 >= 0);
                            }
                            conn.close();
                        }
                        break;
                    }
                }
            }
        }
        if (switchedViaUsb) {
            return true;
        }

        // Fallback for devices where Android UsbManager hides Mass Storage (intfs=0) on rooted headunits
        Process proc = null;
        try {
            String script =
                    "for d in /sys/bus/usb/devices/*; do " +
                    "  [ -f \"$d/idVendor\" ] || continue; " +
                    "  v=$(cat \"$d/idVendor\" 2>/dev/null); p=$(cat \"$d/idProduct\" 2>/dev/null); " +
                    "  if [ \"$v\" = \"0bda\" ] && [ \"$p\" = \"1a2b\" ]; then " +
                    "    cfg=$(cat \"$d/bConfigurationValue\" 2>/dev/null); " +
                    "    nintf=$(cat \"$d/bNumInterfaces\" 2>/dev/null); " +
                    "    echo \"sysfs=$(basename $d) cfg=$cfg nintf=$nintf\"; " +
                    "    if [ -z \"$cfg\" ] || [ \"$cfg\" = \"0\" ]; then " +
                    "      echo 1 > \"$d/bConfigurationValue\" 2>/dev/null && echo \"set cfg=1\"; " +
                    "    fi; " +
                    "  fi; " +
                    "done; " +
                    "if command -v usb_modeswitch >/dev/null 2>&1; then " +
                    "  usb_modeswitch -v 0bda -p 1a2b " +
                    "    -M 5553424312345678000000000000061e000000000000000000000000000000 " +
                    "    -2 5553424312345679000000000000061b000000020000000000000000000000 -n 2>&1; " +
                    "elif command -v eject >/dev/null 2>&1; then " +
                    "  for b in /dev/block/sr* /dev/block/sg*; do [ -e \"$b\" ] && eject \"$b\" 2>&1; done; " +
                    "else " +
                    "  echo \"no usb_modeswitch/eject binary\"; " +
                    "fi";
            proc = new ProcessBuilder("su", "-c", script).redirectErrorStream(true).start();
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(proc.getInputStream()));
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    listener.onUsbLog("USB_MODESWITCH", line);
                }
            }
            proc.waitFor();
            return proc.exitValue() == 0;
        } catch (Throwable t) {
            listener.onUsbLog("USB_MODESWITCH", "su mode-switch failed: " + t.getMessage());
            return false;
        } finally {
            if (proc != null) {
                try {
                    proc.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void start(Context context, DongleCandidate candidate, Listener listener) {
        stop();
        this.appContext = context.getApplicationContext();
        this.lastMfgId = -1;
        this.lastLmpSub = -1;
        this.lastHciRev = -1;
        this.lastRtlRomVer = 0;

        UsbManager um = (UsbManager) context.getSystemService(Context.USB_SERVICE);
        if (um == null) {
            listener.onUsbStopped("UsbManager unavailable");
            return;
        }
        if (!um.hasPermission(candidate.device)) {
            listener.onUsbStopped("USB permission not granted");
            return;
        }

        UsbDeviceConnection conn = um.openDevice(candidate.device);
        if (conn == null) {
            listener.onUsbStopped("openDevice() returned null");
            return;
        }

        if (!conn.claimInterface(candidate.hciInterface, true)) {
            conn.close();
            listener.onUsbStopped("claimInterface(force=true) failed");
            return;
        }

        this.connection = conn;
        this.claimedInterface = candidate.hciInterface;
        this.running = true;

        logUsbTopology(conn, candidate, listener);

        final int intfId = candidate.hciInterface.getId();
        final UsbEndpoint epIntIn = candidate.intInEndpoint;

        readerThread = new Thread(() -> {
            try {
                runHciLoop(conn, candidate, intfId, epIntIn, listener);
            } catch (Throwable t) {
                listener.onUsbLog("USB_HCI_ERR", t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                running = false;
                listener.onUsbStopped("USB BLE scan loop exited");
            }
        }, "UsbBleHciThread");
        readerThread.start();
    }

    private static void logUsbTopology(UsbDeviceConnection conn, DongleCandidate candidate, Listener listener) {
        StringBuilder epSb = new StringBuilder();
        for (int i = 0; i < candidate.hciInterface.getEndpointCount(); i++) {
            UsbEndpoint ep = candidate.hciInterface.getEndpoint(i);
            if (i > 0) {
                epSb.append(", ");
            }
            epSb.append(String.format(Locale.US, "0x%02X(t=%d,max=%d)", ep.getAddress(), ep.getType(), ep.getMaxPacketSize()));
        }
        listener.onUsbLog("USB_HCI", "Claimed " + candidate.describe() + " fd=" + conn.getFileDescriptor() + " eps=[" + epSb + "]");
    }

    public synchronized void stop() {
        running = false;
        if (connection != null && claimedInterface != null) {
            try {
                sendHciCommand(connection, activeReqType, activeIndex, OP_LE_SET_SCAN_ENABLE, new byte[]{0x00, 0x00});
            } catch (Throwable ignored) {
            }
        }
        if (readerThread != null) {
            readerThread.interrupt();
            readerThread = null;
        }
        if (connection != null) {
            try {
                if (claimedInterface != null) {
                    connection.releaseInterface(claimedInterface);
                }
            } catch (Throwable ignored) {
            }
            try {
                connection.close();
            } catch (Throwable ignored) {
            }
            connection = null;
            claimedInterface = null;
        }
    }

    private void runHciLoop(
            UsbDeviceConnection conn,
            DongleCandidate candidate,
            int intfId,
            UsbEndpoint epIntIn,
            Listener listener
    ) throws InterruptedException {
        if (!negotiateAndSendReset(conn, candidate, intfId, listener)) {
            return;
        }

        ByteArrayOutputStream frameBuf = new ByteArrayOutputStream();
        byte[] rx = new byte[Math.max(256, epIntIn.getMaxPacketSize())];

        // Drain initial HCI_Reset complete
        pumpEvents(conn, epIntIn, frameBuf, rx, 300, listener);

        sendSync(conn, epIntIn, frameBuf, rx, OP_READ_LOCAL_VERSION, new byte[0], "HCI_Read_Local_Version", listener);
        if (maybeLoadRealtekFirmware(conn, epIntIn, frameBuf, rx, listener)) {
            sendSync(conn, epIntIn, frameBuf, rx, OP_READ_LOCAL_VERSION, new byte[0], "HCI_Read_Local_Version(Patched)", listener);
        }
        sendSync(conn, epIntIn, frameBuf, rx, OP_READ_LOCAL_FEATURES, new byte[0], "HCI_Read_Local_Features", listener);
        sendSync(conn, epIntIn, frameBuf, rx, OP_READ_LOCAL_COMMANDS, new byte[0], "HCI_Read_Local_Commands", listener);
        sendSync(conn, epIntIn, frameBuf, rx, OP_READ_BD_ADDR, new byte[0], "HCI_Read_BD_ADDR", listener);

        // Try Event Masks that enable bit 61 (LE Meta Event = 0x20 in byte 7) without offending BT 2.x/3.x checks
        byte[][] masks = new byte[][]{
                new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFB, (byte) 0xFF, 0x07, (byte) 0xF8, 0x00, 0x20},
                new byte[]{0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x20},
                new byte[]{(byte) 0xFF, (byte) 0xFF, (byte) 0xFB, (byte) 0xFF, 0x07, (byte) 0xF8, 0x00, 0x00}
        };
        for (int i = 0; i < masks.length; i++) {
            int status = sendSync(conn, epIntIn, frameBuf, rx, OP_SET_EVENT_MASK, masks[i], "HCI_Set_Event_Mask#" + (i + 1), listener);
            if (status == 0) {
                break;
            }
        }

        byte[] leEvtMask = new byte[]{0x1F, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00};
        sendSync(conn, epIntIn, frameBuf, rx, OP_LE_SET_EVENT_MASK, leEvtMask, "HCI_LE_Set_Event_Mask", listener);

        byte[] scanParams = new byte[]{0x01, 0x10, 0x00, 0x10, 0x00, 0x00, 0x00};
        int paramStatus = sendSync(conn, epIntIn, frameBuf, rx, OP_LE_SET_SCAN_PARAMS, scanParams, "HCI_LE_Set_Scan_Params(Active)", listener);

        byte[] scanEnable = new byte[]{0x01, 0x00};
        int enableStatus = sendSync(conn, epIntIn, frameBuf, rx, OP_LE_SET_SCAN_ENABLE, scanEnable, "HCI_LE_Set_Scan_Enable", listener);
        if (paramStatus != 0 || enableStatus != 0) {
            byte[] passiveParams = new byte[]{0x00, 0x10, 0x00, 0x10, 0x00, 0x00, 0x00};
            sendSync(conn, epIntIn, frameBuf, rx, OP_LE_SET_SCAN_PARAMS, passiveParams, "HCI_LE_Set_Scan_Params(Passive)", listener);
            sendSync(conn, epIntIn, frameBuf, rx, OP_LE_SET_SCAN_ENABLE, scanEnable, "HCI_LE_Set_Scan_Enable(Passive)", listener);
        }

        listener.onUsbLog("USB_HCI", "Listening for LE Meta / Advertising Reports on ep 0x"
                + Integer.toHexString(epIntIn.getAddress()) + "...");

        while (running && !Thread.currentThread().isInterrupted()) {
            int n = conn.bulkTransfer(epIntIn, rx, rx.length, 400);
            if (n > 0) {
                frameBuf.write(rx, 0, n);
                processEventBuffer(frameBuf, listener, -1);
            }
        }
    }

    private boolean maybeLoadRealtekFirmware(
            UsbDeviceConnection conn,
            UsbEndpoint epIntIn,
            ByteArrayOutputStream frameBuf,
            byte[] rx,
            Listener listener
    ) throws InterruptedException {
        if (lastMfgId != 93 || appContext == null) {
            return false;
        }
        final String chipName;
        final String fwAsset;
        final String cfgAsset;
        if (lastLmpSub == 0x8851) {
            chipName = "RTL8851BU";
            fwAsset = "rtl_bt/rtl8851bu_fw.bin";
            cfgAsset = null;
        } else if (lastLmpSub == 0x8761) {
            chipName = "RTL8761BU";
            fwAsset = "rtl_bt/rtl8761bu_fw.bin";
            cfgAsset = "rtl_bt/rtl8761bu_config.bin";
        } else {
            return false;
        }

        // If HCI_Rev is already patched (non-zero and != 0x000B ROM rev), skip re-upload
        if (lastHciRev > 0x0020) {
            listener.onUsbLog("USB_RTL_FW", String.format(Locale.US, "%s already patched (Rev=0x%04X)", chipName, lastHciRev));
            return false;
        }

        int romSt = sendSync(conn, epIntIn, frameBuf, rx, OP_RTL_READ_ROM_VER, new byte[0], "RTL_Read_ROM_Ver", listener);
        int eco = (romSt == 0 ? lastRtlRomVer : 0) + 1;

        byte[] rawFw = readAssetBytes(appContext, fwAsset);
        if (rawFw == null) {
            listener.onUsbLog("USB_RTL_FW", "Failed to read " + fwAsset);
            return false;
        }
        byte[] rawCfg = cfgAsset != null ? readAssetBytes(appContext, cfgAsset) : null;

        byte[] payload;
        if (rawFw.length >= 8 && "RTBTCore".equals(new String(rawFw, 0, 8, java.nio.charset.StandardCharsets.US_ASCII))) {
            payload = parseRtbtCoreV2(rawFw, eco);
        } else {
            payload = parseRealtechV1(rawFw, eco, rawCfg);
        }
        if (payload == null || payload.length == 0) {
            listener.onUsbLog("USB_RTL_FW", "Failed to parse " + chipName + " firmware for eco=" + eco);
            return false;
        }

        listener.onUsbLog("USB_RTL_FW", "Uploading " + chipName + " firmware (" + payload.length + " bytes, eco=" + eco + ")...");
        final int fragLen = 252;
        int totalChunks = (payload.length + fragLen - 1) / fragLen;
        int seq = 0;
        for (int i = 0; i < totalChunks; i++) {
            if (!running) {
                return false;
            }
            int offset = i * fragLen;
            int chunkLen = Math.min(fragLen, payload.length - offset);
            int idxByte = seq++;
            if (seq == 0x7F) {
                seq = 1;
            }
            if (i == totalChunks - 1) {
                idxByte |= 0x80;
            }
            byte[] params = new byte[1 + chunkLen];
            params[0] = (byte) (idxByte & 0xFF);
            System.arraycopy(payload, offset, params, 1, chunkLen);
            int st = sendSync(conn, epIntIn, frameBuf, rx, OP_RTL_DOWNLOAD, params, "RTL_DL#" + i, listener);
            if (st != 0) {
                listener.onUsbLog("USB_RTL_FW", "Firmware chunk " + i + "/" + totalChunks + " failed status=" + st);
                return false;
            }
        }

        listener.onUsbLog("USB_RTL_FW", "Upload complete (" + totalChunks + " chunks). Sending HCI_Reset...");
        sendSync(conn, epIntIn, frameBuf, rx, OP_RESET, new byte[0], "HCI_Reset(PostFW)", listener);
        Thread.sleep(250);
        pumpEvents(conn, epIntIn, frameBuf, rx, 250, listener);
        return true;
    }

    private static byte[] readAssetBytes(Context ctx, String path) {
        try (java.io.InputStream is = ctx.getAssets().open(path)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] tmp = new byte[4096];
            int r;
            while ((r = is.read(tmp)) != -1) {
                baos.write(tmp, 0, r);
            }
            return baos.toByteArray();
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] parseRealtechV1(byte[] d, int targetEco, byte[] cfg) {
        if (d == null || d.length < 22) {
            return null;
        }
        String sig = new String(d, 0, 8, java.nio.charset.StandardCharsets.US_ASCII);
        if (!"Realtech".equals(sig)) {
            return null;
        }
        int numPatches = readLe16(d, 12);
        if (numPatches <= 0 || 14 + 8 * numPatches > d.length) {
            return null;
        }
        int chipBase = 14;
        int lenBase = chipBase + 2 * numPatches;
        int offBase = lenBase + 2 * numPatches;
        int patchLen = 0;
        int patchOff = 0;
        for (int i = 0; i < numPatches; i++) {
            int chipId = readLe16(d, chipBase + 2 * i);
            if (chipId == targetEco) {
                patchLen = readLe16(d, lenBase + 2 * i);
                patchOff = readLe32(d, offBase + 4 * i);
                break;
            }
        }
        if (patchOff <= 0) {
            patchLen = readLe16(d, lenBase);
            patchOff = readLe32(d, offBase);
        }
        if (patchLen < 4 || patchOff < 0 || patchOff + patchLen > d.length) {
            return null;
        }
        int cfgLen = cfg != null ? cfg.length : 0;
        byte[] out = new byte[patchLen + cfgLen];
        System.arraycopy(d, patchOff, out, 0, patchLen - 4);
        // Append fw_version (bytes 8..11) per Linux btrtl rtlbt_parse_firmware
        System.arraycopy(d, 8, out, patchLen - 4, 4);
        if (cfgLen > 0) {
            System.arraycopy(cfg, 0, out, patchLen, cfgLen);
        }
        return out;
    }

    private static int readLe16(byte[] d, int off) {
        return (d[off] & 0xFF) | ((d[off + 1] & 0xFF) << 8);
    }

    private static int readLe32(byte[] d, int off) {
        return (d[off] & 0xFF)
                | ((d[off + 1] & 0xFF) << 8)
                | ((d[off + 2] & 0xFF) << 16)
                | ((d[off + 3] & 0xFF) << 24);
    }

    private static byte[] parseRtbtCoreV2(byte[] d, int targetEco) {
        if (d.length < 27) {
            return null;
        }
        String sig = new String(d, 0, 8, java.nio.charset.StandardCharsets.US_ASCII);
        if (!"RTBTCore".equals(sig)) {
            return null;
        }
        int limit = d.length - 7;
        int numSections = readLe32(d, 16);
        int off = 20;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int s = 0; s < numSections && off + 8 <= limit; s++) {
            int opcode = readLe32(d, off);
            int secLen = readLe32(d, off + 4);
            off += 8;
            if (secLen < 0 || off + secLen > limit) {
                break;
            }
            if ((opcode == 1 || opcode == 3) && secLen >= 4) {
                int numSub = readLe16(d, off);
                int soff = off + 4;
                int secEnd = off + secLen;
                for (int j = 0; j < numSub && soff + 8 <= secEnd; j++) {
                    int eco = d[soff] & 0xFF;
                    int subLen = readLe32(d, soff + 4);
                    soff += 8;
                    if (subLen < 0 || soff + subLen > secEnd) {
                        break;
                    }
                    if (eco == targetEco) {
                        out.write(d, soff, subLen);
                    }
                    soff += subLen;
                }
            }
            off += secLen;
        }
        return out.toByteArray();
    }

    private void pumpEvents(
            UsbDeviceConnection conn,
            UsbEndpoint epIntIn,
            ByteArrayOutputStream frameBuf,
            byte[] rx,
            long durationMs,
            Listener listener
    ) {
        long deadline = System.currentTimeMillis() + durationMs;
        while (running && System.currentTimeMillis() < deadline) {
            int n = conn.bulkTransfer(epIntIn, rx, rx.length, 100);
            if (n > 0) {
                frameBuf.write(rx, 0, n);
                processEventBuffer(frameBuf, listener, -1);
            }
        }
    }

    private int sendSync(
            UsbDeviceConnection conn,
            UsbEndpoint epIntIn,
            ByteArrayOutputStream frameBuf,
            byte[] rx,
            int opcode,
            byte[] params,
            String name,
            Listener listener
    ) {
        int rc = sendHciCommand(conn, activeReqType, activeIndex, opcode, params);
        if (rc < 0) {
            listener.onUsbLog("USB_HCI_FAIL", name + " controlTransfer rc=" + rc);
            return -1;
        }
        long deadline = System.currentTimeMillis() + 500;
        while (running && System.currentTimeMillis() < deadline) {
            int n = conn.bulkTransfer(epIntIn, rx, rx.length, 120);
            if (n > 0) {
                frameBuf.write(rx, 0, n);
                int status = processEventBuffer(frameBuf, listener, opcode);
                if (status >= 0) {
                    return status;
                }
            }
        }
        listener.onUsbLog("USB_HCI_WARN", name + " sent " + rc + "B (no CmdComplete within 500ms)");
        return -1;
    }

    private boolean negotiateAndSendReset(
            UsbDeviceConnection conn,
            DongleCandidate candidate,
            int intfId,
            Listener listener
    ) throws InterruptedException {
        Thread.sleep(60);
        byte[] statusBuf = new byte[2];
        int stRc = conn.controlTransfer(0x80, 0x00, 0, 0, statusBuf, statusBuf.length, 1000);
        listener.onUsbLog("USB_EP0", "Wake GET_STATUS(Device) rc=" + stRc);
        Thread.sleep(40);

        byte[] resetParams = new byte[0];
        for (int attempt = 1; attempt <= 3; attempt++) {
            int rc = sendHciCommand(conn, 0x20, 0, OP_RESET, resetParams);
            listener.onUsbLog("USB_HCI_PROBE", "HCI_Reset#" + attempt + " reqType=0x20 idx=0 rc=" + rc);
            if (rc >= 0) {
                activeReqType = 0x20;
                activeIndex = 0;
                return true;
            }
            Thread.sleep(60);
        }

        int rc21 = sendHciCommand(conn, 0x21, intfId, OP_RESET, resetParams);
        listener.onUsbLog("USB_HCI_PROBE", "HCI_Reset reqType=0x21 idx=" + intfId + " rc=" + rc21);
        if (rc21 >= 0) {
            activeReqType = 0x21;
            activeIndex = intfId;
            return true;
        }

        listener.onUsbLog("USB_HCI_FAIL", "HCI_Reset controlTransfer failed");
        return false;
    }

    private static byte[] buildHciPacket(int opcode, byte[] params) {
        byte[] pkt = new byte[3 + params.length];
        pkt[0] = (byte) (opcode & 0xFF);
        pkt[1] = (byte) ((opcode >> 8) & 0xFF);
        pkt[2] = (byte) (params.length & 0xFF);
        if (params.length > 0) {
            System.arraycopy(params, 0, pkt, 3, params.length);
        }
        return pkt;
    }

    private static int sendHciCommand(UsbDeviceConnection conn, int reqType, int index, int opcode, byte[] params) {
        byte[] pkt = buildHciPacket(opcode, params);
        return conn.controlTransfer(reqType, 0x00, 0, index, pkt, pkt.length, 1000);
    }

    private int processEventBuffer(ByteArrayOutputStream frameBuf, Listener listener, int waitOpcode) {
        int matchedStatus = -1;
        byte[] all = frameBuf.toByteArray();
        int offset = 0;
        while (offset + 2 <= all.length) {
            int eventCode = all[offset] & 0xFF;
            if (waitOpcode == -1 && eventCode != HCI_EVENT_CMD_COMPLETE
                    && eventCode != HCI_EVENT_CMD_STATUS
                    && eventCode != HCI_EVENT_LE_META
                    && eventCode != 0x13
                    && eventCode != 0xFF) {
                offset++;
                continue;
            }
            int paramLen = all[offset + 1] & 0xFF;
            int totalFrameLen = 2 + paramLen;
            if (offset + totalFrameLen > all.length) {
                break;
            }
            byte[] params = new byte[paramLen];
            System.arraycopy(all, offset + 2, params, 0, paramLen);
            int st = handleHciEvent(eventCode, params, listener, waitOpcode);
            if (st >= 0) {
                matchedStatus = st;
            }
            offset += totalFrameLen;
        }
        if (offset > 0) {
            frameBuf.reset();
            if (offset < all.length) {
                frameBuf.write(all, offset, all.length - offset);
            }
        }
        return matchedStatus;
    }

    private int handleHciEvent(int eventCode, byte[] params, Listener listener, int waitOpcode) {
        if (eventCode == HCI_EVENT_CMD_COMPLETE && params.length >= 4) {
            int opcode = (params[1] & 0xFF) | ((params[2] & 0xFF) << 8);
            int status = params[3] & 0xFF;
            if (opcode == OP_READ_LOCAL_VERSION && status == 0 && params.length >= 12) {
                int hciVer = params[4] & 0xFF;
                int hciRev = (params[5] & 0xFF) | ((params[6] & 0xFF) << 8);
                int lmpVer = params[7] & 0xFF;
                int mfgId = (params[8] & 0xFF) | ((params[9] & 0xFF) << 8);
                int lmpSub = (params[10] & 0xFF) | ((params[11] & 0xFF) << 8);
                this.lastHciRev = hciRev;
                this.lastMfgId = mfgId;
                this.lastLmpSub = lmpSub;
                listener.onUsbLog(
                        "USB_HCI_CHIP",
                        String.format(Locale.US, "HCI_Ver=%d (%s) Rev=0x%04X LMP=%d Sub=0x%04X Mfg=%d (%s)",
                                hciVer, describeHciVersion(hciVer), hciRev, lmpVer, lmpSub, mfgId, describeManufacturer(mfgId))
                );
            } else if (opcode == OP_RTL_READ_ROM_VER && status == 0 && params.length >= 5) {
                this.lastRtlRomVer = params[4] & 0xFF;
                listener.onUsbLog("USB_RTL_FW", "Realtek ROM version=" + this.lastRtlRomVer);
            } else if (opcode == OP_READ_LOCAL_FEATURES && status == 0 && params.length >= 12) {
                byte[] feat = new byte[8];
                System.arraycopy(params, 4, feat, 0, 8);
                boolean leSupported = (feat[4] & 0x40) != 0; // bit 38 (byte 4 bit 6)
                boolean brEdrNotSupported = (feat[4] & 0x20) != 0; // bit 37 (byte 4 bit 5)
                listener.onUsbLog(
                        "USB_HCI_FEAT",
                        "LMP_Features=" + TpmsDetector.toHex(feat)
                                + " LE_Supported=" + leSupported
                                + " BR_EDR_NotSupp=" + brEdrNotSupported
                );
            } else if (opcode == OP_READ_LOCAL_COMMANDS && status == 0 && params.length >= 68) {
                byte[] leCmds = new byte[4];
                System.arraycopy(params, 4 + 25, leCmds, 0, 4);
                listener.onUsbLog(
                        "USB_HCI_CMDS",
                        "Supported LE Cmd Bytes [25..28]=" + TpmsDetector.toHex(leCmds)
                );
            } else if (opcode == OP_READ_BD_ADDR && status == 0 && params.length >= 10) {
                String bdAddr = String.format(
                        Locale.US, "%02X:%02X:%02X:%02X:%02X:%02X",
                        params[9] & 0xFF, params[8] & 0xFF, params[7] & 0xFF,
                        params[6] & 0xFF, params[5] & 0xFF, params[4] & 0xFF
                );
                listener.onUsbLog("USB_HCI_ADDR", "Dongle BD_ADDR=" + bdAddr);
            } else if (opcode == OP_RTL_DOWNLOAD && status == 0) {
                // Suppress per-chunk OK log during 200-chunk firmware upload
            } else {
                listener.onUsbLog(
                        "USB_HCI_EVT",
                        String.format(Locale.US, "CmdComplete opcode=0x%04X status=0x%02X%s",
                                opcode, status, status == 0 ? " (OK)" : " (ERR)")
                );
            }
            return opcode == waitOpcode ? status : -1;
        } else if (eventCode == HCI_EVENT_CMD_STATUS && params.length >= 4) {
            int status = params[0] & 0xFF;
            int opcode = (params[2] & 0xFF) | ((params[3] & 0xFF) << 8);
            listener.onUsbLog(
                    "USB_HCI_EVT",
                    String.format(Locale.US, "CmdStatus opcode=0x%04X status=0x%02X", opcode, status)
            );
            return opcode == waitOpcode ? status : -1;
        } else if (eventCode == HCI_EVENT_LE_META && params.length >= 2) {
            int subEvent = params[0] & 0xFF;
            if (subEvent == HCI_LE_SUBEVENT_ADV_REPORT) {
                parseLeAdvReports(params, listener);
            } else {
                listener.onUsbLog("USB_HCI_LE", "LE_Meta subEvent=0x" + Integer.toHexString(subEvent));
            }
        } else {
            listener.onUsbLog("USB_HCI_RAW", String.format(Locale.US, "Event 0x%02X len=%d", eventCode, params.length));
        }
        return -1;
    }

    private void parseLeAdvReports(byte[] params, Listener listener) {
        int numReports = params[1] & 0xFF;
        int idx = 2;
        for (int r = 0; r < numReports; r++) {
            if (idx + 9 > params.length) {
                break;
            }
            int eventType = params[idx++] & 0xFF;
            int addrType = params[idx++] & 0xFF;
            String mac = String.format(
                    Locale.US,
                    "%02X:%02X:%02X:%02X:%02X:%02X",
                    params[idx + 5] & 0xFF,
                    params[idx + 4] & 0xFF,
                    params[idx + 3] & 0xFF,
                    params[idx + 2] & 0xFF,
                    params[idx + 1] & 0xFF,
                    params[idx] & 0xFF
            );
            idx += 6;
            int dataLen = params[idx++] & 0xFF;
            if (idx + dataLen + 1 > params.length) {
                break;
            }
            byte[] adData = new byte[dataLen];
            System.arraycopy(params, idx, adData, 0, dataLen);
            idx += dataLen;
            int rssi = params[idx++];
            listener.onUsbLePacket(mac, addrType, eventType, rssi, adData);
        }
    }

    private static String describeHciVersion(int ver) {
        switch (ver) {
            case 3:
                return "BT 2.0+EDR";
            case 4:
                return "BT 2.1+EDR";
            case 5:
                return "BT 3.0+HS";
            case 6:
                return "BT 4.0";
            case 7:
                return "BT 4.1";
            case 8:
                return "BT 4.2";
            case 9:
                return "BT 5.0";
            case 10:
                return "BT 5.1";
            case 11:
                return "BT 5.2";
            case 12:
                return "BT 5.3";
            default:
                return "v" + ver;
        }
    }

    private static String describeManufacturer(int mfgId) {
        switch (mfgId) {
            case 2:
                return "Intel";
            case 10:
                return "CSR / Qualcomm";
            case 13:
                return "Texas Instruments";
            case 15:
                return "Broadcom";
            case 29:
                return "Qualcomm";
            case 93:
                return "Realtek";
            case 224:
                return "Actions/MediaTek";
            default:
                return "Vendor_" + mfgId;
        }
    }
}
