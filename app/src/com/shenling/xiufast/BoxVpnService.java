package com.shenling.xiufast;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.util.Log;

import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.OverrideOptions;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * VPN service hosting the embedded official libbox core (sing-box 1.14.11
 * built from source). No CLI subprocess, no hev: TUN inbound goes through
 * LibboxPlatform.openTun, outbound sockets through protect().
 */
public class BoxVpnService extends VpnService {
    public static volatile boolean running = false;
    public static volatile boolean starting = false;
    // single source of truth: 0 idle, 1 starting, 2 running, 3 stopping/restarting
    public static volatile int connState = 0;
    public static volatile String probeNodeName = "";
    private static final java.util.concurrent.atomic.AtomicInteger generation =
            new java.util.concurrent.atomic.AtomicInteger(0);
    public static volatile String status = "未连接";
    public static volatile long startedAt = 0;
    // node probe: 0 idle, 1 verifying, 2 node reachable (real delay), 3 started but node unreachable
    public static volatile int nodeState = 0;
    public static volatile int nodeDelay = -1;
    public static volatile String nodeError = "";
    public static volatile long probeAt = 0;
    public static volatile String lastFatal = "";

    public static String stripAnsi(String s) {
        if (s == null) return "";
        return s.replaceAll("\u001B\\[[0-9;]*[A-Za-z]", "");
    }

    private LibboxPlatform platform;
    private CommandServer commandServer;
    private volatile boolean stopping = false;
    // all connect/disconnect/restart intents run serially on this queue;
    // every intent bumps generation so late threads/callbacks/probes from
    // an older intent can never stop or resurrect a newer connection
    private final java.util.concurrent.ExecutorService cmdQueue =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean restartQueued =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Object logLock = new Object();

    static void setState(int st) {
        connState = st;
        starting = st == 1;
        running = st == 2;
    }
    // startAll runs on a thread and `running` only flips after the core
    // is up; without this guard a double tap / tile+UI race spawned two
    // cores fighting over 127.0.0.1:2080 and the cache.db bbolt lock
    // (real-device log: bind address already in use, cache-file timeout).
    private final java.util.concurrent.atomic.AtomicBoolean startingGuard =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private DashboardServer dashboard;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;
        if ("STOP".equals(action)) {
            final int gen = generation.incrementAndGet();
            setState(3);
            final int sid = startId;
            cmdQueue.execute(new Runnable() {
                @Override public void run() {
                    stopAllInternal(true);
                    if (generation.get() == gen) { setState(0); stopSelf(sid); }
                }
            });
            return START_NOT_STICKY;
        }
        if ("RESTART".equals(action)) {
            // keep foreground across the restart: stopAll used to exit
            // foreground and the new core ran as a background service
            // that the system could reclaim -> "connected then dropped"
            startForeground(1, buildNotification("正在重连…"));
            if (restartQueued.compareAndSet(false, true)) {
                final int gen = generation.incrementAndGet();
                setState(3);
                cmdQueue.execute(new Runnable() {
                    @Override public void run() {
                        restartQueued.set(false);
                        if (generation.get() != gen) return;
                        stopAllInternal(false);
                        startAll(gen);
                    }
                });
            }
            return START_STICKY;
        }
        // plain START: duplicate while starting/running is a no-op, but a
        // START arriving while a STOP is queued must not be discarded
        if (connState == 1 || connState == 2) return START_STICKY;
        final int gen = generation.incrementAndGet();
        setState(1);
        stopping = false;
        nodeState = 1;
        nodeDelay = -1;
        nodeError = "";
        lastFatal = "";
        startForeground(1, buildNotification("正在连接…"));
        cmdQueue.execute(new Runnable() {
            @Override public void run() { startAll(gen); }
        });
        return START_STICKY;
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel("vpn", "xiu fast", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, BoxVpnService.class).setAction("STOP");
        PendingIntent ps = PendingIntent.getService(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, "vpn") : new Notification.Builder(this);
        return b.setContentTitle("xiu fast")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setContentIntent(pi)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel, "断开", ps)
                .setOngoing(true)
                .build();
    }

    private void notifyStatus(String text) {
        status = text;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(1, buildNotification(text));
        XiuWidget.updateAll(this);
    }

    private void startAll(final int gen) {
        if (generation.get() != gen) return; // superseded intent
        setState(1);
        startingGuard.set(true);
        try {
            startAllInner(gen);
        } catch (Exception e) {
            if (generation.get() != gen) { stopAllInternal(false); return; }
            String msg = e.getMessage() != null ? e.getMessage() : "";
            if (msg.contains("address already in use") || msg.contains("cache-file")) {
                appendLog("启动撞上旧实例残留（" + msg + "），清理后重试一次");
                stopAllInternal(false);
                try { Thread.sleep(1500); } catch (InterruptedException ignored) {}
                if (generation.get() != gen) return;
                try {
                    startAllInner(gen);
                    return;
                } catch (Exception e2) {
                    if (generation.get() != gen) { stopAllInternal(false); return; }
                    failStart(gen, e2);
                    return;
                }
            }
            failStart(gen, e);
        } finally {
            startingGuard.set(false);
            if (generation.get() == gen && connState == 1) setState(0);
        }
    }

    private void failStart(int gen, Exception e) {
        Log.e("xiufast", "start failed", e);
        String failMsg = e.getMessage() != null ? e.getMessage() : e.toString();
        appendLog("启动失败: " + failMsg);
        stopAllInternal(true);
        nodeState = 3;
        nodeError = failMsg;
        status = "启动失败: " + failMsg;
        setState(0);
        XiuWidget.updateAll(this);
        if (generation.get() == gen) stopSelf();
    }

    private void startAllInner(final int gen) throws Exception {
        try {
            status = "正在启动核心…";
            File dir = getFilesDir();
            File cfg = new File(dir, "config.json");
            if (!cfg.exists()) throw new Exception("还没有选择节点");
            String configContent = readFile(cfg);

            LibboxPlatform.ensureSetup(this);
            appendLog("libbox version " + Libbox.version() + " (" + Libbox.goVersion() + ")");
            // validate first so config errors surface verbatim, not as a dead core
            try {
                Libbox.checkConfig(configContent);
            } catch (Exception e) {
                throw new Exception("配置校验失败：" + e.getMessage());
            }
            // cold-protocol helpers (mieru/juicity/usque/tor/...) must be up
            // before the core dials their local socks ports
            HelperManager.startForConfig(this, configContent);

            final LibboxPlatform[] selfRef = new LibboxPlatform[1];
            LibboxPlatform newPlatform = new LibboxPlatform(this, this, new LibboxPlatform.Host() {
                @Override public void onServiceStopRequested() {
                    // stale core callbacks must not stop a newer connection
                    if (platform != selfRef[0]) return;
                    final int g = generation.incrementAndGet();
                    setState(3);
                    cmdQueue.execute(new Runnable() {
                        @Override public void run() {
                            stopAllInternal(true);
                            if (generation.get() == g) { setState(0); stopSelf(); }
                        }
                    });
                }
                @Override public void onServiceReloadRequested() {
                    if (platform != selfRef[0]) return;
                    cmdQueue.execute(new Runnable() {
                        @Override public void run() {
                            if (platform == selfRef[0]) reloadService(gen);
                        }
                    });
                }
                @Override public void log(String line) { appendLog(line); }
            });
            selfRef[0] = newPlatform;
            platform = newPlatform;
            commandServer = Libbox.newCommandServer(platform, platform);
            commandServer.start();
            OverrideOptions override = new OverrideOptions();
            override.setAutoRedirect(false);
            override.setIncludePackage(LibboxPlatform.stringIterator(new ArrayList<String>()));
            List<String> exclude = new ArrayList<>();
            exclude.add(getPackageName());
            String bypass = getSharedPreferences("xiufast", MODE_PRIVATE).getString("bypass_apps", "");
            if (bypass != null && bypass.length() > 0) {
                for (String pkg : bypass.split(",")) {
                    pkg = pkg.trim();
                    if (pkg.length() > 0 && !exclude.contains(pkg)) exclude.add(pkg);
                }
            }
            override.setExcludePackage(LibboxPlatform.stringIterator(exclude));
            if (generation.get() != gen) throw new Exception("连接已取消");
            commandServer.startOrReloadService(configContent, override);
            if (generation.get() != gen) throw new Exception("连接已取消");

            setState(2);
            startedAt = System.currentTimeMillis();
            getSharedPreferences("xiufast", MODE_PRIVATE).edit().putBoolean("vpn_running", true).apply();
            String node = getSharedPreferences("xiufast", MODE_PRIVATE).getString("selected_name", "");
            notifyStatus("正在连接 · 验证节点中" + (node.length() > 0 ? " · " + node : ""));
            startDashboard();
            probeNode(node, gen);
            startWatchdog(gen);
        } catch (Exception e) {
            // partial start must not leave ports/locks/helper behind;
            // keep foreground here, caller decides (retry/fail/stop)
            stopAllInternal(false);
            throw e;
        }
    }

    private void reloadService(int gen) {
        // a late reload after disconnect must never resurrect the VPN
        if (commandServer == null || connState != 2) { appendLog("忽略晚到的重载请求"); return; }
        try {
            File cfg = new File(getFilesDir(), "config.json");
            String configContent = readFile(cfg);
            Libbox.checkConfig(configContent);
            HelperManager.startForConfig(this, configContent);
            OverrideOptions override = new OverrideOptions();
            override.setAutoRedirect(false);
            override.setIncludePackage(LibboxPlatform.stringIterator(new ArrayList<String>()));
            List<String> exclude = new ArrayList<>();
            exclude.add(getPackageName());
            override.setExcludePackage(LibboxPlatform.stringIterator(exclude));
            commandServer.startOrReloadService(configContent, override);
            String node = getSharedPreferences("xiufast", MODE_PRIVATE).getString("selected_name", "");
            nodeState = 1;
            notifyStatus("正在连接 · 验证节点中" + (node.length() > 0 ? " · " + node : ""));
            probeNode(node, gen);
        } catch (Exception e) {
            // reload failure keeps the old connection; say so, do not
            // report "启动失败" while the core is still running
            appendLog("重载失败，旧连接保留: " + e.getMessage());
            status = "重载失败，旧连接保留";
            notifyStatus(status);
        }
    }

    private void startDashboard() {
        try {
            boolean lan = getSharedPreferences("xiufast", MODE_PRIVATE)
                    .getBoolean("dashboard_lan", false);
            dashboard = new DashboardServer(this, lan);
            dashboard.start();
        } catch (Exception e) {
            appendLog("仪表盘启动失败: " + e.getMessage());
        }
    }

    static String readFile(File f) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(f), "UTF-8"));
        StringBuilder sb = new StringBuilder();
        char[] buf = new char[8192];
        int n;
        while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
        br.close();
        return sb.toString();
    }

    /**
     * Real node verification: clash_api delay test through the proxy outbound
     * (full protocol handshake + HTTPS to generate_204), falling back to a
     * real HTTPS request via the local mixed proxy. Never reports "connected"
     * on core start alone.
     */
    private void probeNode(final String nodeName, final int gen) {
        probeNodeName = nodeName;
        new Thread(new Runnable() {
            @Override public void run() {
                String lastErr = "";
                String clashErr = "";
                String fallbackErr = "";
                for (int attempt = 0; attempt < 2 && generation.get() == gen && connState == 2; attempt++) {
                    try {
                        int delay = clashDelay("proxy", 9090, 5000);
                        if (delay >= 0 && generation.get() == gen && connState == 2) {
                            nodeState = 2;
                            nodeDelay = delay;
                            nodeError = "";
                            probeAt = System.currentTimeMillis();
                            appendLog("节点验证通过: 真实延迟 " + delay + " ms");
                            notifyStatus("已连接 · 节点通 " + delay + " ms"
                                    + (nodeName.length() > 0 ? " · " + nodeName : ""));
                            return;
                        }
                        clashErr = "clash delay 无响应";
                    } catch (Exception e) {
                        clashErr = e.getMessage() != null ? e.getMessage() : e.toString();
                    }
                    appendLog("节点验证 clash delay 失败(第" + (attempt + 1) + "次): " + clashErr);
                    try {
                        long t0 = System.currentTimeMillis();
                        Proxy proxy = new Proxy(Proxy.Type.SOCKS, new InetSocketAddress("127.0.0.1", 2080));
                        HttpURLConnection c = (HttpURLConnection) new URL(
                                "https://www.gstatic.com/generate_204").openConnection(proxy);
                        c.setConnectTimeout(5000);
                        c.setReadTimeout(5000);
                        int code = c.getResponseCode();
                        if ((code == 204 || (code >= 200 && code < 400))
                                && generation.get() == gen && connState == 2) {
                            int delay = (int) (System.currentTimeMillis() - t0);
                            nodeState = 2;
                            nodeDelay = delay;
                            nodeError = "";
                            probeAt = System.currentTimeMillis();
                            appendLog("节点验证通过(本地代理HTTPS): " + delay + " ms, HTTP " + code);
                            notifyStatus("已连接 · 节点通 " + delay + " ms"
                                    + (nodeName.length() > 0 ? " · " + nodeName : ""));
                            return;
                        }
                        fallbackErr = "经节点请求返回 HTTP " + code;
                    } catch (Exception e) {
                        fallbackErr = e.getMessage() != null ? e.getMessage() : e.toString();
                    }
                    // clash delay error is the primary diagnosis; the local
                    // proxy fallback error must not overwrite it.
                    appendLog("节点验证本地代理兜底失败(第" + (attempt + 1) + "次): " + fallbackErr);
                    lastErr = clashErr.length() > 0 ? clashErr : fallbackErr;
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) {}
                }
                if (generation.get() != gen || connState != 2) return;
                nodeState = 3;
                nodeDelay = -1;
                nodeError = lastErr;
                probeAt = System.currentTimeMillis();
                appendLog("已启动但节点不通: " + lastErr + "（查链接是否失效、服务器/隧道是否在线）");
                notifyStatus("已启动但节点不通 · 查链接/服务器"
                        + (nodeName.length() > 0 ? " · " + nodeName : ""));
            }
        }, "node-probe").start();
    }

    /** Helper processes can die mid-connection (crash/OOM kill); without
     *  this the VPN stays "connected" but every packet dies. Restart the
     *  helper set once per incident and re-probe. */
    private void startWatchdog(final int gen) {
        new Thread(new Runnable() {
            @Override public void run() {
                while (generation.get() == gen && connState == 2) {
                    try { Thread.sleep(15000); } catch (InterruptedException e) { return; }
                    if (generation.get() != gen || connState != 2) return;
                    String dead = HelperManager.deadHelper();
                    if (dead == null) continue;
                    appendLog("helper " + dead + " 已退出，正在自动重启");
                    try {
                        File cfg = new File(getFilesDir(), "config.json");
                        HelperManager.startForConfig(BoxVpnService.this, readFile(cfg));
                        String node = getSharedPreferences("xiufast", MODE_PRIVATE)
                                .getString("selected_name", "");
                        nodeState = 1;
                        probeNode(node, gen);
                    } catch (Exception e) {
                        appendLog("helper 自动重启失败: " + e.getMessage());
                        nodeState = 3;
                        nodeError = "helper 退出且重启失败：" + e.getMessage();
                        notifyStatus("已启动但节点不通 · helper 异常");
                    }
                }
            }
        }, "helper-watchdog").start();
    }

    /** clash_api delay for one outbound tag; returns ms, or -1. Throws with reason. */
    static int clashDelay(String tag, int apiPort, int timeoutMs) throws Exception {
        String url = "http://127.0.0.1:" + apiPort + "/proxies/" + URLEncoder.encode(tag, "UTF-8")
                + "/delay?url=" + URLEncoder.encode("https://www.gstatic.com/generate_204", "UTF-8")
                + "&timeout=" + timeoutMs;
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(3000);
        c.setReadTimeout(timeoutMs + 3000);
        int code = c.getResponseCode();
        java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        StringBuilder sb = new StringBuilder();
        if (in != null) {
            BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
            char[] buf = new char[2048];
            int n;
            while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            br.close();
        }
        String body = sb.toString();
        org.json.JSONObject o = new org.json.JSONObject(body);
        if (o.has("delay")) return o.optInt("delay", -1);
        String msg = o.optString("message", body);
        throw new Exception(msg.length() > 0 ? msg : ("HTTP " + code));
    }

    public void appendLog(String line) {
      synchronized (logLock) {
        try {
            String clean = stripAnsi(line);
            if (clean.contains("FATAL") || clean.contains("ERROR")) lastFatal = clean.trim();
            File f = new File(getFilesDir(), "app.log");
            if (f.exists() && f.length() > 512 * 1024) {
                java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r");
                raf.seek(f.length() - 128 * 1024);
                byte[] buf = new byte[128 * 1024];
                int n = raf.read(buf);
                raf.close();
                java.io.FileOutputStream fos = new java.io.FileOutputStream(f, false);
                if (n > 0) fos.write(buf, 0, n);
                fos.close();
            }
            FileWriter fw = new FileWriter(f, true);
            fw.write(clean + "\n");
            fw.close();
        } catch (Exception ignored) {}
      }
    }

    /** Cleanup only; callers own connState/foreground decisions.
     *  exitForeground=false during restart/retry so the service is
     *  never demoted to a reclaimable background service. */
    public synchronized void stopAllInternal(boolean exitForeground) {
        stopping = true;
        nodeState = 0;
        nodeDelay = -1;
        startedAt = 0;
        status = "未连接";
        getSharedPreferences("xiufast", MODE_PRIVATE).edit().putBoolean("vpn_running", false).apply();
        if (dashboard != null) {
            dashboard.stop();
            dashboard = null;
        }
        if (commandServer != null) {
            try { commandServer.closeService(); } catch (Exception e) {
                appendLog("closeService: " + e.getMessage());
            }
            try { commandServer.close(); } catch (Exception ignored) {}
            commandServer = null;
        }
        if (platform != null) {
            platform.closeMonitor();
            platform.closeTun();
            platform = null;
        }
        HelperManager.stopAll();
        if (exitForeground) {
            try { stopForeground(true); } catch (Exception ignored) {}
        }
        XiuWidget.updateAll(this);
    }

    @Override
    public void onRevoke() {
        generation.incrementAndGet();
        setState(0);
        stopAllInternal(true);
        stopSelf();
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        generation.incrementAndGet();
        setState(0);
        stopAllInternal(true);
        super.onDestroy();
    }
}
