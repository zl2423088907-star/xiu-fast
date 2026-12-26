package com.shenling.xiufast;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;

/**
 * Minimal built-in web dashboard on port 18090. Serves one page that reads
 * clash_api (127.0.0.1:9090) through same-origin proxy endpoints, so the
 * browser never talks to clash_api directly. LAN access is opt-in
 * (dashboard_lan pref, default off = loopback only).
 */
public class DashboardServer {
    public static final int PORT = 18090;
    private final Context context;
    private final boolean lan;
    private ServerSocket serverSocket;
    private volatile boolean running = false;

    public DashboardServer(Context context, boolean lan) {
        this.context = context.getApplicationContext();
        this.lan = lan;
    }

    public void start() throws Exception {
        if (lan) {
            android.content.SharedPreferences prefs =
                    context.getSharedPreferences("xiufast", Context.MODE_PRIVATE);
            String token = prefs.getString("dashboard_token", "");
            if (token == null || token.length() < 8) {
                token = Long.toHexString(System.nanoTime()) + Long.toHexString(
                        (long) (Math.random() * Long.MAX_VALUE));
                prefs.edit().putString("dashboard_token", token).apply();
            }
        }
        InetAddress bind = lan ? InetAddress.getByName("0.0.0.0") : InetAddress.getByName("127.0.0.1");
        serverSocket = new ServerSocket(PORT, 16, bind);
        running = true;
        new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try {
                        final Socket socket = serverSocket.accept();
                        new Thread(new Runnable() {
                            @Override public void run() { handle(socket); }
                        }).start();
                    } catch (Exception e) {
                        if (running) {
                            try { Thread.sleep(300); } catch (InterruptedException ignored) {}
                        }
                    }
                }
            }
        }, "dashboard").start();
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) {}
        serverSocket = null;
    }

    private void handle(Socket socket) {
        try {
            BufferedReader br = new BufferedReader(new InputStreamReader(socket.getInputStream(), "UTF-8"));
            String requestLine = br.readLine();
            if (requestLine == null) { socket.close(); return; }
            String[] parts = requestLine.split(" ");
            String path = parts.length >= 2 ? parts[1] : "/";
            // drain headers
            String line;
            while ((line = br.readLine()) != null && line.length() > 0) { /* skip */ }
            OutputStream out = socket.getOutputStream();
            String token = context.getSharedPreferences("xiufast", Context.MODE_PRIVATE)
                    .getString("dashboard_token", "");
            if (token != null && token.length() >= 8 && !path.contains("token=" + token)) {
                writeResponse(out, "text/plain; charset=utf-8",
                        "需要带 token 的链接（在 App「更多 → 网页仪表盘」里复制）".getBytes("UTF-8"));
                out.flush();
                socket.close();
                return;
            }
            String cleanPath = path;
            int q = cleanPath.indexOf('?');
            if (q >= 0) cleanPath = cleanPath.substring(0, q);
            if (cleanPath.equals("/") || cleanPath.startsWith("/index")) {
                writeResponse(out, "text/html; charset=utf-8", PAGE.getBytes("UTF-8"));
            } else if (cleanPath.startsWith("/api/")) {
                String apiPath = cleanPath.substring(4); // /connections, /proxies, ...
                byte[] body = fetchClash(apiPath);
                writeResponse(out, "application/json; charset=utf-8", body);
            } else if (cleanPath.startsWith("/logs")) {
                String text = "";
                try {
                    File core = new File(context.getFilesDir(), "core.log");
                    if (core.exists()) text = BoxVpnService.readFile(core);
                    File app = new File(context.getFilesDir(), "app.log");
                    if (app.exists()) text += "\n" + BoxVpnService.readFile(app);
                } catch (Exception ignored) {}
                if (text.length() > 60000) text = text.substring(text.length() - 60000);
                writeResponse(out, "text/plain; charset=utf-8",
                        BoxVpnService.stripAnsi(text).getBytes("UTF-8"));
            } else {
                writeResponse(out, "text/plain", "not found".getBytes("UTF-8"));
            }
            out.flush();
            socket.close();
        } catch (Exception ignored) {
            try { socket.close(); } catch (Exception ignored2) {}
        }
    }

    private byte[] fetchClash(String apiPath) {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:9090" + apiPath).openConnection();
            c.setConnectTimeout(3000);
            c.setReadTimeout(3000);
            java.io.InputStream in = c.getResponseCode() >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "{}".getBytes("UTF-8");
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            in.close();
            return bos.toByteArray();
        } catch (Exception e) {
            return ("{\"error\":\"" + e.getMessage() + "\"}").getBytes();
        }
    }

    private void writeResponse(OutputStream out, String contentType, byte[] body) throws Exception {
        String head = "HTTP/1.1 200 OK\r\nContent-Type: " + contentType
                + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(body);
    }

    private static final String PAGE =
            "<!DOCTYPE html><html lang=\"zh\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>xiu fast 仪表盘</title><style>"
            + "body{background:#101418;color:#e8eef4;font-family:sans-serif;margin:16px}"
            + "h1{font-size:20px}.card{background:#1b222b;border-radius:12px;padding:14px;margin:10px 0}"
            + "pre{white-space:pre-wrap;word-break:break-all;font-size:12px;color:#93a3b5}"
            + ".accent{color:#2ee6a8}</style></head><body>"
            + "<h1>xiu fast 仪表盘</h1>"
            + "<div class=\"card\"><div id=\"status\">加载中…</div></div>"
            + "<div class=\"card\"><b>连接</b><pre id=\"conns\"></pre></div>"
            + "<div class=\"card\"><b>日志</b><pre id=\"logs\"></pre></div>"
            + "<script>"
            + "function fmt(b){if(b<1024)return b+'B';if(b<1048576)return (b/1024).toFixed(1)+'KB';"
            + "if(b<1073741824)return (b/1048576).toFixed(1)+'MB';return (b/1073741824).toFixed(2)+'GB'}"
            + "const tok=new URLSearchParams(location.search).get('token')||'';"
            + "const qs=tok?('?token='+encodeURIComponent(tok)):'';"
            + "async function refresh(){try{"
            + "let c=await (await fetch('/api/connections'+qs)).json();"
            + "document.getElementById('status').innerHTML='总上传 <span class=accent>'+fmt(c.uploadTotal||0)"
            + "+'</span> · 总下载 <span class=accent>'+fmt(c.downloadTotal||0)+'</span> · 连接数 '"
            + "+((c.connections||[]).length);"
            + "document.getElementById('conns').textContent=(c.connections||[]).slice(0,50).map(x=>"
            + "(x.metadata?x.metadata.host||x.metadata.destinationIP:'')+' '+(x.chains||[]).join('>')"
            + "+' ↑'+fmt(x.upload||0)+' ↓'+fmt(x.download||0)).join('\\n')||'暂无连接';"
            + "let l=await (await fetch('/logs'+qs)).text();"
            + "document.getElementById('logs').textContent=l.slice(-6000);"
            + "}catch(e){document.getElementById('status').textContent='读取失败: '+e}}"
            + "refresh();setInterval(refresh,3000);</script></body></html>";
}
