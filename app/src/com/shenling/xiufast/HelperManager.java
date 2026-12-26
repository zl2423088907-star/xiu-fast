package com.shenling.xiufast;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Cold-protocol helper subprocesses (mieru / juicity / usque / ssr /
 * amneziawg / trusttunnel / tor), packaged in jniLibs as lib<kind>.so and
 * executed from nativeLibraryDir (extractNativeLibs=true; the app-private
 * files dir is noexec on modern Android, so helpers must never be copied
 * there to run). Each helper exposes a local SOCKS5 port; the sing-box
 * outbound for such a node is a plain socks outbound to it. Needed helpers
 * are listed in filesDir/helpers.json by CoreConfig. Own uid is disallowed
 * from the VPN, so helper traffic bypasses the TUN and cannot loop.
 */
public class HelperManager {
    private static final Map<String, Process> processes = new HashMap<>();
    private static final Map<String, String> configHashes = new HashMap<>();
    private static final Map<String, StringBuilder> logTails = new HashMap<>();

    public static synchronized void startForConfig(Context context, String configContent) throws Exception {
        File specFile = new File(context.getFilesDir(), "helpers.json");
        if (!specFile.exists()) return;
        String text = BoxVpnService.readFile(specFile);
        if (text.trim().length() == 0) return;
        JSONArray specs = new JSONArray(text);
        // recycle helpers no longer in the spec: a stale helper holding
        // the port made the next connection fail outright
        java.util.Set<String> wanted = new java.util.HashSet<>();
        for (int i = 0; i < specs.length(); i++) {
            JSONObject sp = specs.getJSONObject(i);
            wanted.add(sp.optString("kind") + ":" + sp.optInt("port"));
        }
        for (String key : new ArrayList<>(processes.keySet())) {
            if (!wanted.contains(key)) stopOne(key);
        }
        for (int i = 0; i < specs.length(); i++) {
            JSONObject spec = specs.getJSONObject(i);
            startOne(context, spec);
        }
    }

    private static void startOne(Context context, JSONObject spec) throws Exception {
        String kind = spec.optString("kind");
        int port = spec.optInt("port");
        String key = kind + ":" + port;
        String configText = spec.optString("config", "");
        String hash = String.valueOf(spec.toString().hashCode());
        Process existing = processes.get(key);
        if (existing != null && existing.isAlive()) {
            if (hash.equals(configHashes.get(key)) && waitPort(port, 1000)) return;
            stopOne(key);
            // wait for the old helper to actually release the port
            long relDeadline = System.currentTimeMillis() + 3000;
            while (portInUse(port) && System.currentTimeMillis() < relDeadline) {
                try { Thread.sleep(150); } catch (InterruptedException ignored) {}
            }
        } else if (existing != null) {
            processes.remove(key);
            configHashes.remove(key);
        }
        if (portInUse(port)) {
            throw new Exception(kind + " 本地端口 " + port + " 已被其他程序占用，"
                    + "换一个本地 SOCKS5 端口或先断开占用它的连接");
        }
        String binName = spec.optString("bin", "lib" + kind + ".so");
        File bin = new File(context.getApplicationInfo().nativeLibraryDir, binName);
        if (!bin.exists()) throw new Exception(kind + " 核心文件缺失（" + binName + "）");
        File dir = new File(context.getFilesDir(), "helpers");
        dir.mkdirs();
        File cfgFile = new File(dir, kind + "-" + port + spec.optString("cfg_ext", ".json"));
        if (configText.length() > 0 || !cfgFile.exists()) {
            FileWriter fw = new FileWriter(cfgFile);
            fw.write(configText);
            fw.close();
        }
        // empty config keeps existing file (e.g. usque register-generated config with keys)
        restrictPermissions(cfgFile);
        if (kind.equals("tor")) new File(dir, "tor-data").mkdirs();
        if (kind.equals("usque")) ensureUsqueRegistered(context, bin, cfgFile, dir);
        JSONArray argsJson = spec.optJSONArray("args");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        if (argsJson != null) {
            for (int i = 0; i < argsJson.length(); i++) {
                cmd.add(argsJson.optString(i).replace("{config}", cfgFile.getAbsolutePath())
                        .replace("{dir}", dir.getAbsolutePath())
                        .replace("{port}", String.valueOf(port)));
            }
        }
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir);
        pb.environment().put("HOME", dir.getAbsolutePath());
        JSONObject env = spec.optJSONObject("env");
        if (env != null) {
            java.util.Iterator<String> keys = env.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                pb.environment().put(k, env.optString(k)
                        .replace("{config}", cfgFile.getAbsolutePath())
                        .replace("{dir}", dir.getAbsolutePath())
                        .replace("{port}", String.valueOf(port)));
            }
        }
        pb.redirectErrorStream(true);
        final Process proc;
        try {
            proc = pb.start();
        } catch (Exception e) {
            throw new Exception(kind + " 核心启动失败：" + e.getMessage());
        }
        processes.put(key, proc);
        configHashes.put(key, hash);
        final StringBuilder tail = new StringBuilder();
        logTails.put(key, tail);
        final String tag = kind;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        String clean = BoxVpnService.stripAnsi(line);
                        Log.i("xiufast-helper", tag + " " + clean);
                        synchronized (tail) {
                            tail.append(clean).append("\n");
                            if (tail.length() > 4000) tail.delete(0, tail.length() - 4000);
                        }
                        appendHelperLog(context, tag + " " + clean);
                    }
                } catch (Exception ignored) {}
            }
        }, "helper-" + kind).start();
        int timeout = kind.equals("tor") ? 20000 : 10000;
        if (!waitPortOrDeath(proc, port, timeout)) {
            // give the log thread a moment to drain the final lines
            try { Thread.sleep(300); } catch (InterruptedException ignored) {}
            String tailText;
            synchronized (tail) { tailText = tail.toString().trim(); }
            boolean died = !proc.isAlive();
            stopOne(key);
            String last = lastLines(tailText, 3);
            if (died) {
                throw new Exception(kind + " 核心启动后退出"
                        + (last.length() > 0 ? "：" + last : "，看核心日志"));
            }
            throw new Exception(kind + " 核心启动后本地端口 " + port + " 没起来"
                    + (last.length() > 0 ? "：" + last : "，看核心日志"));
        }
        appendHelperLog(context, kind + " helper 已启动，本地 SOCKS5 127.0.0.1:" + port
                + (kind.equals("tor") ? "（Tor 还需 bootstrap，刚连上可能要等几十秒）" : ""));
    }

    /** usque needs a one-time WARP registration that writes config.json (with private key). */
    private static void ensureUsqueRegistered(Context context, File bin, File cfgFile, File dir) throws Exception {
        if (cfgFile.exists() && cfgFile.length() > 10) {
            String existing = BoxVpnService.readFile(cfgFile);
            if (existing.contains("private_key")) return;
        }
        appendHelperLog(context, "usque 首次使用，正在注册 WARP 账号…");
        List<String> cmd = new ArrayList<>();
        cmd.add(bin.getAbsolutePath());
        cmd.add("-c");
        cmd.add(cfgFile.getAbsolutePath());
        cmd.add("register");
        cmd.add("-n");
        cmd.add("xiu-fast");
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir);
        pb.environment().put("HOME", dir.getAbsolutePath());
        pb.redirectErrorStream(true);
        final Process proc = pb.start();
        final StringBuilder out = new StringBuilder();
        Thread reader = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    BufferedReader br = new BufferedReader(
                            new InputStreamReader(proc.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = br.readLine()) != null) {
                        String clean = BoxVpnService.stripAnsi(line);
                        synchronized (out) { out.append(clean).append("\n"); }
                        appendHelperLog(context, "usque register " + clean);
                    }
                } catch (Exception ignored) {}
            }
        }, "usque-register-reader");
        reader.setDaemon(true);
        reader.start();
        // hard deadline even if the subprocess prints nothing: the old
        // readLine loop could block the whole start (and STOP) forever
        boolean finished = proc.waitFor(90, java.util.concurrent.TimeUnit.SECONDS);
        if (!finished) proc.destroyForcibly();
        try { reader.join(2000); } catch (InterruptedException ignored) {}
        String outText;
        synchronized (out) { outText = out.toString(); }
        if (!cfgFile.exists() || !BoxVpnService.readFile(cfgFile).contains("private_key")) {
            throw new Exception("usque 注册 WARP 失败（可能被 Cloudflare 限流，稍后重试；"
                    + "或把已有 usque config.json 粘贴导入）。" + lastLines(outText.trim(), 2));
        }
        restrictPermissions(cfgFile);
        appendHelperLog(context, "usque WARP 注册成功，配置含私钥只存本机");
    }

    private static void restrictPermissions(File f) {
        try {
            f.setReadable(false, false);
            f.setReadable(true, true);
            f.setWritable(false, false);
            f.setWritable(true, true);
        } catch (Exception ignored) {}
    }

    private static String lastLines(String text, int count) {
        if (text == null || text.length() == 0) return "";
        String[] lines = text.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, lines.length - count); i < lines.length; i++) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(lines[i].trim());
        }
        String s = sb.toString();
        return s.length() > 300 ? s.substring(s.length() - 300) : s;
    }

    private static void appendHelperLog(Context context, String line) {
        try {
            FileWriter fw = new FileWriter(new File(context.getFilesDir(), "app.log"), true);
            fw.write(BoxVpnService.stripAnsi(line) + "\n");
            fw.close();
        } catch (Exception ignored) {}
    }

    static boolean portInUse(int port) {
        try {
            Socket s = new Socket();
            s.connect(new InetSocketAddress("127.0.0.1", port), 250);
            s.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean waitPort(int port, int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (portInUse(port)) return true;
            try { Thread.sleep(200); } catch (InterruptedException ignored) {}
        }
        return false;
    }

    static boolean waitPortOrDeath(Process proc, int port, int timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive()) return false;
            if (portInUse(port)) return true;
            try { Thread.sleep(200); } catch (InterruptedException ignored) {}
        }
        return portInUse(port);
    }

    private static void stopOne(String key) {
        Process p = processes.remove(key);
        configHashes.remove(key);
        if (p == null) return;
        try { p.destroy(); } catch (Exception ignored) {}
        try {
            if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (Exception ignored) {}
    }

    public static synchronized void stopAll() {
        for (String key : new ArrayList<>(processes.keySet())) stopOne(key);
        processes.clear();
        configHashes.clear();
    }

    /** Name of a helper that died since start, or null (for status reporting). */
    public static synchronized String deadHelper() {
        for (Map.Entry<String, Process> e : processes.entrySet()) {
            if (!e.getValue().isAlive()) return e.getKey();
        }
        return null;
    }
}
