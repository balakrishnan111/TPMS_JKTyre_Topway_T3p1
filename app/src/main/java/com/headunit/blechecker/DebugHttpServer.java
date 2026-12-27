package com.headunit.blechecker;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.Locale;

/**
 * Lightweight embedded HTTP debug server exposing live headunit BLE/USB/Root
 * diagnostics and remote test triggers over LAN (default port 8765).
 */
public final class DebugHttpServer {

    public static final int DEFAULT_PORT = 8765;

    public interface HandlerDelegate {
        String getReportText();
        String getReportJson();
        String getEventsText();
        String getDevicesText();
        String triggerAction(String actionPath);
        void onHttpActivity(String method, String path, String remoteIp);
    }

    private final int port;
    private final HandlerDelegate delegate;
    private volatile boolean running = false;
    private volatile String lastError = "";
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public DebugHttpServer(int port, HandlerDelegate delegate) {
        this.port = port;
        this.delegate = delegate;
    }

    public String getLastError() {
        return lastError;
    }

    public synchronized boolean start() {
        if (running) {
            return true;
        }
        try {
            lastError = "";
            serverSocket = new ServerSocket();
            serverSocket.setReuseAddress(true);
            serverSocket.bind(new java.net.InetSocketAddress("0.0.0.0", port));
            running = true;
            acceptThread = new Thread(this::acceptLoop, "DebugHttpServer");
            acceptThread.start();
            return true;
        } catch (Throwable t) {
            lastError = t.getClass().getSimpleName() + ": " + t.getMessage();
            running = false;
            return false;
        }
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (acceptThread != null) {
            acceptThread.interrupt();
            acceptThread = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    private void acceptLoop() {
        while (running && serverSocket != null && !serverSocket.isClosed()) {
            try {
                final Socket client = serverSocket.accept();
                new Thread(() -> handleClient(client), "DebugHttpClient").start();
            } catch (IOException ignored) {
                if (!running) {
                    break;
                }
            }
        }
    }

    private void handleClient(Socket client) {
        try {
            client.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
            String requestLine = in.readLine();
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String header;
            while ((header = in.readLine()) != null && !header.isEmpty()) {
                // drain headers
            }

            String[] parts = requestLine.split("\\s+");
            String method = parts.length >= 1 ? parts[0] : "GET";
            String path = parts.length >= 2 ? parts[1] : "/";
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) {
                path = path.substring(0, qIdx);
            }
            String remoteIp = client.getInetAddress() != null ? client.getInetAddress().getHostAddress() : "?";
            delegate.onHttpActivity(method, path, remoteIp);

            String status = "200 OK";
            String contentType = "text/plain; charset=utf-8";
            String body;

            if ("/".equals(path) || "/index.html".equals(path)) {
                contentType = "text/html; charset=utf-8";
                body = buildHtmlDashboard();
            } else if ("/report".equals(path) || "/debug".equals(path)) {
                body = delegate.getReportText();
            } else if ("/json".equals(path)) {
                contentType = "application/json; charset=utf-8";
                body = delegate.getReportJson();
            } else if ("/events".equals(path)) {
                body = delegate.getEventsText();
            } else if ("/devices".equals(path)) {
                body = delegate.getDevicesText();
            } else if (path.startsWith("/action/")) {
                contentType = "application/json; charset=utf-8";
                String result = delegate.triggerAction(path.substring("/action/".length()));
                body = "{\"ok\":true,\"action\":" + jsonString(path) + ",\"message\":" + jsonString(result) + "}\n";
            } else {
                status = "404 Not Found";
                body = "Not found. Endpoints: /, /report, /json, /events, /devices, /action/{probe|usb-scan|usb-stop|root-check|ble-start|ble-stop|refresh|clear}\n";
            }

            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            OutputStream out = client.getOutputStream();
            String respHeaders = "HTTP/1.1 " + status + "\r\n"
                    + "Content-Type: " + contentType + "\r\n"
                    + "Content-Length: " + bytes.length + "\r\n"
                    + "Access-Control-Allow-Origin: *\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(respHeaders.getBytes(StandardCharsets.US_ASCII));
            out.write(bytes);
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try {
                client.close();
            } catch (IOException ignored) {
            }
        }
    }

    private String buildHtmlDashboard() {
        String report = escapeHtml(delegate.getReportText());
        return "<!DOCTYPE html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<title>Headunit BLE &amp; TPMS Live Feed</title>"
                + "<style>body{background:#0d1117;color:#f0f6fc;font-family:monospace;padding:16px}"
                + "button,a.btn{display:inline-block;background:#1f6feb;color:#fff;border:0;padding:8px 12px;margin:4px;border-radius:6px;text-decoration:none;cursor:pointer;font-family:sans-serif;font-size:13px}"
                + "a.sec{background:#21262d;border:1px solid #30363d}"
                + "pre{background:#161b22;border:1px solid #30363d;padding:12px;border-radius:8px;white-space:pre-wrap;word-break:break-word;font-size:12px}</style>"
                + "</head><body>"
                + "<h3>Topway T3L BLE &amp; JK Tyre Live Feed (:" + port + ")</h3>"
                + "<div>"
                + "<button class='btn' onclick=\"act('usb-scan')\">USB BT Scan</button>"
                + "<button class='btn sec' onclick=\"act('usb-stop')\">Stop USB BT</button>"
                + "<button class='btn' onclick=\"act('probe')\">Probe All Modes</button>"
                + "<button class='btn sec' onclick=\"act('root-check')\">Root Check</button>"
                + "<button class='btn sec' onclick=\"act('ble-start')\">Start BLE Monitor</button>"
                + "<button class='btn sec' onclick=\"act('clear')\">Clear Log</button>"
                + "<a class='btn sec' href='/report'>Plain Text (/report)</a>"
                + "<a class='btn sec' href='/json'>JSON (/json)</a>"
                + "</div>"
                + "<pre id='live'>" + report + "</pre>"
                + "<script>"
                + "function refresh(){fetch('/report').then(r=>r.text()).then(t=>{document.getElementById('live').textContent=t;}).catch(()=>{});}"
                + "function act(a){fetch('/action/'+a).then(()=>setTimeout(refresh,250));}"
                + "setInterval(refresh,1000);"
                + "</script>"
                + "</body></html>";
    }

    public static String getLocalIpv4Address() {
        try {
            Enumeration<NetworkInterface> intfs = NetworkInterface.getNetworkInterfaces();
            if (intfs == null) {
                return "";
            }
            String fallback = "";
            for (NetworkInterface intf : Collections.list(intfs)) {
                if (!intf.isUp() || intf.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(intf.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) {
                        String ip = addr.getHostAddress();
                        if (ip != null && intf.getName().toLowerCase(Locale.US).contains("wlan")) {
                            return ip;
                        }
                        if (fallback.isEmpty() && ip != null) {
                            fallback = ip;
                        }
                    }
                }
            }
            return fallback;
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static String jsonString(String s) {
        if (s == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                    break;
            }
        }
        sb.append('"');
        return sb.toString();
    }

    private static String escapeHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
