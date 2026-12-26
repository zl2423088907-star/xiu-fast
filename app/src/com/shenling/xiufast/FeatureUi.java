package com.shenling.xiufast;

import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import io.nekohasekai.libbox.Libbox;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/** Feature dialogs: auto group, chain, manual node, custom config/rules/DNS,
 *  templates, WebDAV backup, dashboard settings. All native Views. */
public class FeatureUi {
    private FeatureUi() {}

    static LinearLayout col(MainActivity a) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(a.dp(20), a.dp(8), a.dp(20), a.dp(8));
        return c;
    }

    static EditText field(MainActivity a, LinearLayout parent, String label, String value, String hint) {
        TextView t = a.tv(label, 12, MainActivity.SUB, false);
        parent.addView(t);
        EditText e = new EditText(a);
        e.setText(value == null ? "" : value);
        e.setHint(hint == null ? "" : hint);
        e.setTextColor(MainActivity.TEXT);
        e.setHintTextColor(MainActivity.SUB);
        e.setSingleLine(true);
        parent.addView(e);
        return e;
    }

    static EditText multiField(MainActivity a, LinearLayout parent, String label, String value, int lines) {
        TextView t = a.tv(label, 12, MainActivity.SUB, false);
        parent.addView(t);
        EditText e = new EditText(a);
        e.setText(value == null ? "" : value);
        e.setTextColor(MainActivity.TEXT);
        e.setHintTextColor(MainActivity.SUB);
        e.setSingleLine(false);
        e.setMinLines(lines);
        e.setGravity(android.view.Gravity.TOP);
        parent.addView(e);
        return e;
    }

    static ScrollView scroll(MainActivity a, View v) {
        ScrollView s = new ScrollView(a);
        s.addView(v);
        return s;
    }

    static void error(MainActivity a, String title, String msg) {
        new AlertDialog.Builder(a).setTitle(title).setMessage(msg)
                .setPositiveButton("好", null).show();
    }

    static int parseInt(String s, int fallback) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return fallback; }
    }

    static void afterChange(MainActivity a, JSONObject edited) {
        a.saveData();
        a.refreshList();
        XiuWidget.updateAll(a);
        // only restart when the edit can affect the live connection:
        // editing/creating an unrelated node used to drop the VPN
        JSONObject sel = a.currentSelectedNode();
        boolean affects = sel != null && (sel == edited
                || "urltest".equals(sel.optString("type"))
                || "chain".equals(sel.optString("type")));
        if (BoxVpnService.running && affects) a.restartVpn();
    }

    // ---------- auto fastest group ----------
    public static void showAutoGroup(final MainActivity a, final JSONObject existing) {
        final List<String> scopes = new ArrayList<>();
        scopes.add("全部");
        scopes.addAll(a.groupNames());
        scopes.add(MainActivity.GROUP_NONE);
        final String[] scopeArr = scopes.toArray(new String[0]);
        new AlertDialog.Builder(a)
                .setTitle("自动选择最快节点：参与范围")
                .setItems(scopeArr, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        showAutoGroupForm(a, existing, scopeArr[which]);
                    }
                }).show();
    }

    private static void showAutoGroupForm(final MainActivity a, final JSONObject existing, final String scope) {
        LinearLayout c = col(a);
        final EditText name = field(a, c, "名称",
                existing != null ? existing.optString("name") : "自动最快（" + scope + "）", "");
        final EditText interval = field(a, c, "检测间隔（分钟）",
                String.valueOf(existing != null ? existing.optInt("auto_interval", 3) : 3), "3");
        interval.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText tolerance = field(a, c, "容差（毫秒，差值小于它不切换）",
                String.valueOf(existing != null ? existing.optInt("auto_tolerance", 50) : 50), "50");
        tolerance.setInputType(InputType.TYPE_CLASS_NUMBER);
        TextView note = a.tv("范围：" + scope + "。WireGuard/OpenVPN/OpenConnect/Tailscale 等 endpoint 节点不参加自动组；其余节点（含链式、冷门 helper）参加。连接后核心按间隔自动测速选最快。",
                12, MainActivity.SUB, false);
        c.addView(note);
        new AlertDialog.Builder(a)
                .setTitle(existing != null ? "编辑自动组" : "新建自动组")
                .setView(scroll(a, c))
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            JSONObject n = existing != null ? existing : new JSONObject();
                            n.put("name", name.getText().toString().trim().length() > 0
                                    ? name.getText().toString().trim() : "自动最快");
                            n.put("type", "urltest");
                            n.put("server", scope);
                            n.put("port", 0);
                            n.put("link", "");
                            n.put("outbound", "{}");
                            n.put("auto_scope", scope);
                            n.put("auto_interval", Math.max(1, parseInt(interval.getText().toString(), 3)));
                            n.put("auto_tolerance", Math.max(0, parseInt(tolerance.getText().toString(), 50)));
                            if (existing == null) {
                                n.put("group", MainActivity.GROUP_NONE);
                                n.put("latency", -1);
                                a.nodes.put(n);
                            }
                            afterChange(a, n);
                            a.toast("自动组已保存，点选它再连接即可");
                        } catch (Exception e) {
                            error(a, "保存失败", e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ---------- chain proxy ----------
    public static void showChain(final MainActivity a) {
        final List<JSONObject> eligible = new ArrayList<>();
        for (int i = 0; i < a.nodes.length(); i++) {
            JSONObject n = a.nodes.optJSONObject(i);
            if (n == null) continue;
            if ("urltest".equals(n.optString("type"))) continue;
            if (n.optBoolean("endpoint", false)) continue;
            eligible.add(n);
        }
        if (eligible.size() < 2) {
            error(a, "链式代理", "至少要有两个普通节点才能串联（自动组和 WireGuard/OpenVPN 等 endpoint 节点不能做链的一环）。");
            return;
        }
        final String[] labels = new String[eligible.size()];
        for (int i = 0; i < eligible.size(); i++) {
            labels[i] = eligible.get(i).optString("name") + " · " + eligible.get(i).optString("type");
        }
        new AlertDialog.Builder(a)
                .setTitle("链式代理：先选前置节点（先连它）")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int frontIdx) {
                        new AlertDialog.Builder(a)
                                .setTitle("再选落地节点（经前置连它）")
                                .setItems(labels, new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d2, int landingIdx) {
                                        if (landingIdx == frontIdx) {
                                            error(a, "链式代理", "前置和落地不能是同一个节点。");
                                            return;
                                        }
                                        showChainName(a, eligible.get(frontIdx), eligible.get(landingIdx));
                                    }
                                }).show();
                    }
                }).show();
    }

    private static void showChainName(final MainActivity a, final JSONObject front, final JSONObject landing) {
        LinearLayout c = col(a);
        final EditText name = field(a, c, "链名称",
                front.optString("name") + " → " + landing.optString("name"), "");
        new AlertDialog.Builder(a)
                .setTitle("保存链式节点")
                .setView(c)
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            JSONObject n = buildChainNode(front, landing,
                                    name.getText().toString().trim());
                            a.nodes.put(n);
                            afterChange(a, n);
                            a.toast("链式节点已保存");
                        } catch (Exception e) {
                            error(a, "建链失败", e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static JSONObject buildChainNode(JSONObject front, JSONObject landing, String name) throws Exception {
        JSONObject landingOut = new JSONObject(landing.getString("outbound"));
        JSONArray extras = new JSONArray();
        Map<String, String> landingMap = new HashMap<>();
        JSONArray landingExtras = landing.optString("extra_outbounds", "").length() > 0
                ? new JSONArray(landing.optString("extra_outbounds")) : new JSONArray();
        for (int i = 0; i < landingExtras.length(); i++) {
            String old = landingExtras.getJSONObject(i).optString("tag", "extra-" + i);
            landingMap.put(old, old + "-landing");
        }
        if (landingMap.containsKey(landingOut.optString("detour"))) {
            landingOut.put("detour", landingMap.get(landingOut.optString("detour")));
        }
        boolean terminalFound = false;
        for (int i = 0; i < landingExtras.length(); i++) {
            JSONObject e = new JSONObject(landingExtras.getJSONObject(i).toString());
            String old = e.optString("tag", "extra-" + i);
            e.put("tag", landingMap.get(old));
            if (landingMap.containsKey(e.optString("detour"))) {
                e.put("detour", landingMap.get(e.optString("detour")));
            } else {
                e.put("detour", "chain-front");
                terminalFound = true;
            }
            extras.put(e);
        }
        if (!terminalFound) landingOut.put("detour", "chain-front");

        JSONObject frontOut = new JSONObject(front.getString("outbound"));
        frontOut.put("tag", "chain-front");
        Map<String, String> frontMap = new HashMap<>();
        JSONArray frontExtras = front.optString("extra_outbounds", "").length() > 0
                ? new JSONArray(front.optString("extra_outbounds")) : new JSONArray();
        for (int i = 0; i < frontExtras.length(); i++) {
            String old = frontExtras.getJSONObject(i).optString("tag", "extra-" + i);
            frontMap.put(old, old + "-front");
        }
        if (frontMap.containsKey(frontOut.optString("detour"))) {
            frontOut.put("detour", frontMap.get(frontOut.optString("detour")));
        }
        for (int i = 0; i < frontExtras.length(); i++) {
            JSONObject e = new JSONObject(frontExtras.getJSONObject(i).toString());
            String old = e.optString("tag", "extra-" + i);
            e.put("tag", frontMap.get(old));
            if (frontMap.containsKey(e.optString("detour"))) {
                e.put("detour", frontMap.get(e.optString("detour")));
            }
            extras.put(e);
        }
        extras.put(frontOut);

        JSONObject n = new JSONObject();
        n.put("name", name.length() > 0 ? name
                : front.optString("name") + " → " + landing.optString("name"));
        n.put("type", "chain");
        n.put("server", landing.optString("server"));
        n.put("port", landing.optInt("port"));
        n.put("link", "");
        n.put("group", MainActivity.GROUP_NONE);
        n.put("latency", -1);
        n.put("outbound", landingOut.toString());
        n.put("extra_outbounds", extras.toString());
        n.put("chain_front_name", front.optString("name"));
        n.put("chain_landing_name", landing.optString("name"));
        JSONArray helpers = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        CoreConfig.collectHelpers(front, helpers, seen);
        CoreConfig.collectHelpers(landing, helpers, seen);
        if (helpers.length() > 0) n.put("helpers", helpers);
        return n;
    }

    // ---------- manual node create/edit + JSON edit ----------
    static final String[] MANUAL_PROTOCOLS = {"vless", "vmess", "trojan", "shadowsocks", "hysteria2",
            "tuic", "anytls", "socks", "http", "naive", "shadowtls", "snell", "ssh",
            "wireguard", "openconnect", "openvpn", "tailscale"};

    public static void showManualNode(final MainActivity a, final JSONObject existing) {
        if (existing != null && ("urltest".equals(existing.optString("type"))
                || "chain".equals(existing.optString("type")))) {
            if ("urltest".equals(existing.optString("type"))) showAutoGroup(a, existing);
            else error(a, "编辑节点", "链式节点请删除后重新建链；或用 JSON 编辑改它的 outbound。");
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle(existing != null ? "编辑节点：协议" : "手动新建节点：协议")
                .setItems(MANUAL_PROTOCOLS, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        showManualForm(a, existing, MANUAL_PROTOCOLS[which]);
                    }
                }).show();
    }

    private static String credentialOf(JSONObject out, String protocol) {
        if (out == null) return "";
        if (protocol.equals("vless") || protocol.equals("vmess")) return out.optString("uuid");
        if (protocol.equals("tuic")) return out.optString("uuid") + ":" + out.optString("password");
        if (protocol.equals("wireguard")) return out.optString("private_key");
        if (protocol.equals("tailscale")) return out.optString("auth_key");
        if (protocol.equals("snell")) return out.optString("psk");
        if (protocol.equals("ssh") || protocol.equals("socks") || protocol.equals("http")
                || protocol.equals("naive") || protocol.equals("openconnect") || protocol.equals("openvpn")) {
            String user = out.optString("user", out.optString("username"));
            String pass = out.optString("password");
            return user.length() > 0 ? user + ":" + pass : pass;
        }
        return out.optString("password");
    }

    private static void showManualForm(final MainActivity a, final JSONObject existing, final String protocol) {
        JSONObject oldOut = null;
        if (existing != null) {
            try { oldOut = new JSONObject(existing.optString("outbound", "{}")); } catch (Exception ignored) {}
        }
        final JSONObject old = oldOut;
        LinearLayout c = col(a);
        final EditText name = field(a, c, "名称", existing != null ? existing.optString("name") : "", protocol + " 节点");
        final EditText server = field(a, c, "服务器", existing != null ? existing.optString("server") : "", "example.com");
        final EditText port = field(a, c, "端口",
                existing != null ? String.valueOf(existing.optInt("port")) : "", "443");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText credential = field(a, c,
                "凭据（UUID/密码；tuic/ssh/socks/http/naive/openconnect/openvpn 用 用户:密码；wireguard 私钥；tailscale auth key）",
                credentialOf(old, protocol), "");
        final EditText method = field(a, c,
                "方法/版本/公钥（ss 加密方法；snell/shadowtls 版本；wireguard 对端公钥；vmess security）",
                old != null ? old.optString("method", old.optString("security",
                        old.has("version") ? String.valueOf(old.optInt("version")) : "")) : "", "");
        JSONObject oldTls = old != null ? old.optJSONObject("tls") : null;
        final EditText sni = field(a, c, "SNI / server_name",
                oldTls != null ? oldTls.optString("server_name") : "", "留空用服务器名");
        JSONObject oldTransport = old != null ? old.optJSONObject("transport") : null;
        final EditText transport = field(a, c, "传输（tcp/ws/grpc/httpupgrade）",
                oldTransport != null ? oldTransport.optString("type", "tcp") : "tcp", "tcp");
        String oldHost = "";
        if (oldTransport != null) {
            oldHost = oldTransport.optString("host");
            JSONObject headers = oldTransport.optJSONObject("headers");
            if (oldHost.length() == 0 && headers != null) oldHost = headers.optString("Host");
        }
        final EditText host = field(a, c, "Host（ws/httpupgrade）", oldHost, "");
        final EditText path = field(a, c, "Path / wireguard 本地地址",
                oldTransport != null ? oldTransport.optString("path", "/") : "/", "/");
        final EditText flow = field(a, c, "flow（vless）", old != null ? old.optString("flow") : "", "");
        final CheckBox tlsBox = new CheckBox(a);
        tlsBox.setText("启用 TLS（trojan/hysteria2/tuic/anytls/naive/shadowtls 强制）");
        tlsBox.setTextColor(MainActivity.TEXT);
        tlsBox.setChecked(oldTls != null || protocol.equals("trojan") || protocol.equals("hysteria2")
                || protocol.equals("tuic") || protocol.equals("anytls") || protocol.equals("naive")
                || protocol.equals("shadowtls"));
        c.addView(tlsBox);
        final CheckBox insecure = new CheckBox(a);
        insecure.setText("跳过证书校验（insecure）");
        insecure.setTextColor(MainActivity.TEXT);
        insecure.setChecked(oldTls != null && oldTls.optBoolean("insecure", false));
        c.addView(insecure);
        final EditText extra = multiField(a, c,
                "额外 outbound 字段 JSON（可选，合并覆盖；复杂协议如 shadowtls 内层、openvpn 证书请用 JSON 编辑）", "", 3);
        new AlertDialog.Builder(a)
                .setTitle((existing != null ? "编辑 " : "新建 ") + protocol)
                .setView(scroll(a, c))
                .setPositiveButton("校验并保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            JSONObject node = buildManualNode(a, existing, protocol,
                                    name.getText().toString(), server.getText().toString(),
                                    port.getText().toString(), credential.getText().toString(),
                                    method.getText().toString(), sni.getText().toString(),
                                    transport.getText().toString(), host.getText().toString(),
                                    path.getText().toString(), flow.getText().toString(),
                                    tlsBox.isChecked(), insecure.isChecked(), extra.getText().toString());
                            if (existing == null) a.nodes.put(node);
                            afterChange(a, node);
                            a.toast("节点已保存");
                        } catch (Exception e) {
                            error(a, "保存失败", e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static JSONObject buildManualNode(MainActivity a, JSONObject existing, String protocol,
                                      String name, String server, String portStr, String credential,
                                      String method, String sni, String transport, String host,
                                      String path, String flow, boolean tlsOn, boolean insecure,
                                      String extraJson) throws Exception {
        server = server.trim();
        credential = credential.trim();
        method = method.trim();
        boolean endpoint = protocol.equals("wireguard") || protocol.equals("openconnect")
                || protocol.equals("openvpn") || protocol.equals("tailscale");
        if (!protocol.equals("tailscale") && server.length() == 0) throw new Exception("服务器不能为空");
        int port = parseInt(portStr, 0);
        if (!protocol.equals("tailscale") && (port < 1 || port > 65535)) {
            throw new Exception("端口不对：要填 1-65535");
        }
        boolean needCredential = !(protocol.equals("socks") || protocol.equals("http"));
        if (needCredential && credential.length() == 0) throw new Exception("凭据不能为空");
        JSONObject out = existing != null
                ? new JSONObject(existing.optString("outbound", "{}")) : new JSONObject();
        out.put("tag", "proxy");
        String type = protocol.equals("openvpn") ? "openvpn-client" : protocol;
        out.put("type", type);
        if (protocol.equals("wireguard") || protocol.equals("openconnect")) {
            out.remove("server");
            out.remove("server_port");
        } else if (!protocol.equals("tailscale")) {
            out.put("server", server);
            out.put("server_port", port);
        }
        String[] userPass = credential.split(":", 2);
        switch (protocol) {
            case "vless":
                out.put("uuid", credential);
                if (flow.trim().length() > 0) out.put("flow", flow.trim()); else out.remove("flow");
                break;
            case "vmess":
                out.put("uuid", credential);
                out.put("security", method.length() > 0 ? method : "auto");
                if (!out.has("alter_id")) out.put("alter_id", 0);
                break;
            case "trojan": case "hysteria2": case "anytls": case "shadowtls":
                out.put("password", credential);
                if (protocol.equals("shadowtls")) out.put("version", parseInt(method, 3));
                break;
            case "shadowsocks":
                out.put("method", method.length() > 0 ? method : "aes-128-gcm");
                out.put("password", credential);
                break;
            case "tuic":
                if (userPass.length < 2) throw new Exception("tuic 凭据要填 UUID:密码");
                out.put("uuid", userPass[0]);
                out.put("password", userPass[1]);
                break;
            case "socks": case "http": case "naive":
                if (credential.length() > 0) {
                    out.put("username", userPass[0]);
                    if (userPass.length > 1) out.put("password", userPass[1]);
                }
                break;
            case "snell":
                out.put("psk", credential);
                out.put("version", parseInt(method, 4));
                break;
            case "ssh":
                if (userPass.length > 1) {
                    out.put("user", userPass[0]);
                    out.put("password", userPass[1]);
                } else {
                    out.put("user", credential);
                }
                break;
            case "wireguard": {
                if (method.length() == 0) throw new Exception("wireguard 要填对端公钥（方法/公钥栏）");
                out.put("private_key", credential);
                JSONArray addrs = new JSONArray();
                String addr = path.trim();
                addrs.put(addr.length() > 1 && addr.contains("/") ? addr : "10.0.0.2/32");
                out.put("address", addrs);
                JSONObject peer = new JSONObject();
                peer.put("address", server);
                peer.put("port", port);
                peer.put("public_key", method);
                JSONArray allowed = new JSONArray();
                allowed.put("0.0.0.0/0"); allowed.put("::/0");
                peer.put("allowed_ips", allowed);
                JSONArray peers = new JSONArray(); peers.put(peer);
                out.put("peers", peers);
                break;
            }
            case "openconnect": {
                out.put("server", "https://" + (server.contains(":") ? "[" + server + "]" : server)
                        + (port != 443 ? ":" + port : ""));
                if (userPass.length > 1) {
                    out.put("username", userPass[0]);
                    out.put("password", userPass[1]);
                } else out.put("username", credential);
                break;
            }
            case "openvpn":
                if (userPass.length > 1) {
                    out.put("username", userPass[0]);
                    out.put("password", userPass[1]);
                } else out.put("username", credential);
                if (!out.has("network")) out.put("network", "udp");
                if (!out.has("tls")) out.put("tls", new JSONObject());
                break;
            case "tailscale":
                out.put("auth_key", credential);
                break;
            default:
                throw new Exception("协议不支持表单：" + protocol);
        }
        boolean forceTls = protocol.equals("trojan") || protocol.equals("hysteria2")
                || protocol.equals("tuic") || protocol.equals("anytls")
                || protocol.equals("naive") || protocol.equals("shadowtls");
        if ((tlsOn || forceTls) && !endpoint) {
            JSONObject tls = out.optJSONObject("tls");
            if (tls == null) tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", sni.trim().length() > 0 ? sni.trim() : server);
            tls.put("insecure", insecure);
            out.put("tls", tls);
        } else if (!endpoint && !protocol.equals("openvpn")) {
            out.remove("tls");
        }
        String tt = transport.trim().toLowerCase();
        if (tt.equals("ws") || tt.equals("grpc") || tt.equals("httpupgrade")) {
            JSONObject t = new JSONObject();
            t.put("type", tt);
            if (host.trim().length() > 0 && tt.equals("ws")) {
                JSONObject headers = new JSONObject();
                headers.put("Host", host.trim());
                t.put("headers", headers);
            } else if (host.trim().length() > 0 && tt.equals("httpupgrade")) {
                t.put("host", host.trim());
            }
            if (tt.equals("ws") || tt.equals("httpupgrade")) {
                t.put("path", path.trim().length() > 0 ? path.trim() : "/");
            } else if (path.trim().length() > 1) {
                t.put("service_name", path.trim().replaceAll("^/", ""));
            }
            out.put("transport", t);
        } else {
            out.remove("transport");
        }
        if (extraJson != null && extraJson.trim().length() > 0) {
            JSONObject extra = new JSONObject(extraJson.trim());
            Iterator<String> keys = extra.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, extra.get(k));
            }
        }
        CoreConfig.patchOutbound(out);
        validateOutbound(a, out, endpoint);
        JSONObject n = existing != null ? existing : new JSONObject();
        n.put("name", name.trim().length() > 0 ? name.trim() : protocol + " " + server + ":" + port);
        n.put("type", protocol);
        n.put("server", protocol.equals("tailscale") ? "tailscale" : server);
        n.put("port", protocol.equals("tailscale") ? 0 : port);
        if (existing == null) {
            n.put("link", "");
            n.put("group", MainActivity.GROUP_NONE);
            n.put("latency", -1);
        }
        n.put("outbound", out.toString());
        n.put("endpoint", endpoint);
        return n;
    }

    static void validateOutbound(MainActivity a, JSONObject out, boolean endpoint) throws Exception {
        LibboxPlatform.ensureSetup(a);
        JSONObject root = new JSONObject();
        JSONObject log = new JSONObject(); log.put("level", "warn");
        root.put("log", log);
        JSONObject dns = new JSONObject();
        JSONArray servers = new JSONArray();
        JSONObject system = new JSONObject();
        system.put("type", "local"); system.put("tag", "system");
        servers.put(system);
        servers.put(CoreConfig.nodeDnsServer());
        dns.put("servers", servers);
        dns.put("final", "system");
        root.put("dns", dns);
        JSONArray outbounds = new JSONArray();
        if (endpoint) {
            JSONArray endpoints = new JSONArray();
            JSONObject copy = new JSONObject(out.toString());
            copy.put("tag", "proxy");
            endpoints.put(copy);
            root.put("endpoints", endpoints);
            JSONObject direct = new JSONObject();
            direct.put("type", "direct"); direct.put("tag", "direct");
            outbounds.put(direct);
        } else {
            JSONObject copy = new JSONObject(out.toString());
            copy.put("tag", "proxy");
            outbounds.put(copy);
            JSONObject direct = new JSONObject();
            direct.put("type", "direct"); direct.put("tag", "direct");
            outbounds.put(direct);
        }
        root.put("outbounds", outbounds);
        JSONObject route = new JSONObject();
        route.put("final", endpoint ? "proxy" : "proxy");
        route.put("default_domain_resolver", CoreConfig.defaultDomainResolver());
        root.put("route", route);
        Libbox.checkConfig(root.toString());
    }

    public static void showJsonEditNode(final MainActivity a, final JSONObject node) {
        LinearLayout c = col(a);
        String pretty = node.optString("outbound", "{}");
        try { pretty = new JSONObject(pretty).toString(2); } catch (Exception ignored) {}
        final EditText editor = multiField(a, c,
                "outbound JSON（复杂协议兜底编辑；校验通过才保存）", pretty, 14);
        new AlertDialog.Builder(a)
                .setTitle("JSON 编辑：" + node.optString("name"))
                .setView(scroll(a, c))
                .setPositiveButton("校验并保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            JSONObject out = new JSONObject(editor.getText().toString());
                            if (out.optString("type").length() == 0) throw new Exception("缺 type 字段");
                            validateOutbound(a, out, node.optBoolean("endpoint", false));
                            node.put("outbound", out.toString());
                            node.put("type", out.optString("type"));
                            if (out.has("server")) node.put("server", out.optString("server"));
                            if (out.has("server_port")) node.put("port", out.optInt("server_port"));
                            afterChange(a, node);
                            a.toast("JSON 已保存");
                        } catch (Exception e) {
                            error(a, "校验失败，未保存", e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }


    // ---------- cold-protocol helper node (generic config fallback) ----------
    static final String[] HELPER_KINDS = {"mieru", "juicity", "usque", "ssr",
            "amneziawg", "trusttunnel", "tor"};

    public static void showHelperNode(final MainActivity a) {
        final List<String> labels = new ArrayList<>();
        final List<String> kinds = new ArrayList<>();
        for (String kind : HELPER_KINDS) {
            java.io.File bin = new java.io.File(a.getApplicationInfo().nativeLibraryDir,
                    "lib" + kind + ".so");
            labels.add(kind + (bin.exists() ? "（核心已内置）" : "（本包未内置核心）"));
            kinds.add(kind);
        }
        new AlertDialog.Builder(a)
                .setTitle("冷门协议节点（helper 核心 + 本地 SOCKS5）")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        String kind = kinds.get(which);
                        java.io.File bin = new java.io.File(a.getApplicationInfo().nativeLibraryDir,
                                "lib" + kind + ".so");
                        if (!bin.exists()) {
                            error(a, kind, "这个协议的核心没有内置进本包，不能新建。原因见交付说明的冷门协议逐项对账。");
                            return;
                        }
                        showHelperForm(a, kind);
                    }
                }).show();
    }

    static String helperHint(String kind) {
        if (kind.equals("mieru"))
            return "也可直接粘贴 mierus:// 链接导入（mieru:// protobuf 链接不支持）。手动填时配置为 mieru JSON，socks5Port 要和本地端口一致。";
        if (kind.equals("juicity"))
            return "也可直接粘贴 juicity://uuid:password@host:port 链接导入。手动填时配置为 juicity JSON，listen 要写 127.0.0.1:本地端口。";
        if (kind.equals("usque"))
            return "MASQUE/WARP 不是节点是账号：配置留空，首次连接会自动注册 WARP 并生成含私钥的配置（只存本机，不要分享）；已有 usque config.json 可粘贴到下面，或直接粘贴导入。注册可能被 Cloudflare 限流，失败稍后重试。";
        if (kind.equals("ssr"))
            return "也可直接粘贴 ssr:// 链接导入。仅 TCP（无 UDP）；不支持 auth_chain_c-f、tls1.2_ticket_fastauth 等变体。手动填时配置为 JSON，listen 要写 127.0.0.1:本地端口。";
        if (kind.equals("amneziawg"))
            return "也可直接粘贴 Amnezia 导出的 .conf 文本导入（vpn:// 链接不支持）。仅 TCP（无 UDP）。手动填时在配置末尾加 [Socks5] 段，BindAddress = 127.0.0.1:本地端口。";
        if (kind.equals("trusttunnel"))
            return "也可直接粘贴 endpoint 的 TOML 配置导入（tt:// 深链不支持）。endpoint 地址要填 IP:port 并带 certificate 或开 skip_verification；核心为官方 linux-aarch64 静态包，真机能否启动未验。配置里 [listener.socks] address 要写 127.0.0.1:本地端口。";
        if (kind.equals("tor"))
            return "配置可留空（默认 torrc）；也可填 torrc 片段。无 obfs4/snowflake 桥接。连接后还需 bootstrap，刚连上可能要等几十秒才通，仅 TCP。";
        return "";
    }

    private static void showHelperForm(final MainActivity a, final String kind) {
        LinearLayout c = col(a);
        TextView hint = a.tv(helperHint(kind), 12, MainActivity.SUB, false);
        c.addView(hint);
        final EditText name = field(a, c, "名称", kind + " 节点", "");
        final EditText server = field(a, c, "服务器（显示用）", "", "example.com");
        final EditText port = field(a, c, "服务器端口（显示用）", "", "443");
        port.setInputType(InputType.TYPE_CLASS_NUMBER);
        final int defaultLocal = 21000 + java.util.Arrays.asList(HELPER_KINDS).indexOf(kind) * 10;
        final EditText localPort = field(a, c, "本地 SOCKS5 端口",
                String.valueOf(defaultLocal), String.valueOf(defaultLocal));
        localPort.setInputType(InputType.TYPE_CLASS_NUMBER);
        final EditText args = field(a, c, "启动参数（空格分隔，{config}/{dir}/{port} 会替换）",
                defaultHelperArgs(kind), "");
        final EditText config = multiField(a, c,
                "helper 配置文件内容（按该核心的官方格式填写，本地 SOCKS5 监听端口要和上面一致）", "", 10);
        new AlertDialog.Builder(a)
                .setTitle("新建 " + kind + " 节点")
                .setView(scroll(a, c))
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        try {
                            int lp = parseInt(localPort.getText().toString(), 0);
                            if (lp < 1024 || lp > 65535) throw new Exception("本地端口不对");
                            String cfgText = config.getText().toString();
                            if (cfgText.trim().length() == 0
                                    && !kind.equals("tor") && !kind.equals("usque")) {
                                throw new Exception("helper 配置不能为空（tor/usque 可留空）");
                            }
                            // kinds whose config embeds the local socks port must match
                            if (cfgText.trim().length() > 0
                                    && (kind.equals("mieru") || kind.equals("juicity")
                                    || kind.equals("ssr") || kind.equals("amneziawg")
                                    || kind.equals("trusttunnel"))
                                    && !cfgText.contains(String.valueOf(lp))) {
                                throw new Exception("配置里没找到本地 SOCKS5 端口 " + lp
                                        + "，配置内的监听端口要和上面填的一致，否则连不上");
                            }
                            JSONObject outbound = new JSONObject();
                            outbound.put("type", "socks");
                            outbound.put("tag", "proxy");
                            outbound.put("server", "127.0.0.1");
                            outbound.put("server_port", lp);
                            outbound.put("version", "5");
                            JSONObject helper = new JSONObject();
                            helper.put("kind", kind);
                            helper.put("port", lp);
                            helper.put("bin", "lib" + kind + ".so");
                            JSONArray argsArr = new JSONArray();
                            for (String part : args.getText().toString().trim().split("\\s+")) {
                                if (part.length() > 0) argsArr.put(part);
                            }
                            helper.put("args", argsArr);
                            helper.put("config", config.getText().toString());
                            helper.put("cfg_ext", kind.equals("tor") ? ".torrc"
                                    : kind.equals("trusttunnel") ? ".toml"
                                    : kind.equals("amneziawg") ? ".conf" : ".json");
                            if (kind.equals("mieru")) {
                                JSONObject env = new JSONObject();
                                env.put("MIERU_CONFIG_JSON_FILE", "{config}");
                                helper.put("env", env);
                            }
                            JSONObject n = new JSONObject();
                            n.put("name", name.getText().toString().trim().length() > 0
                                    ? name.getText().toString().trim() : kind + " 节点");
                            n.put("type", kind);
                            n.put("server", server.getText().toString().trim().length() > 0
                                    ? server.getText().toString().trim() : "127.0.0.1");
                            n.put("port", parseInt(port.getText().toString(), lp));
                            n.put("link", "");
                            n.put("group", MainActivity.GROUP_NONE);
                            n.put("latency", -1);
                            n.put("outbound", outbound.toString());
                            n.put("helper", helper);
                            if (kind.equals("tor"))
                                n.put("note", "Tor 无桥接，连接后需 bootstrap 等待，仅 TCP。");
                            else if (kind.equals("usque"))
                                n.put("note", "MASQUE/WARP：首次连接自动注册，配置含私钥只存本机。");
                            else if (kind.equals("amneziawg") || kind.equals("ssr"))
                                n.put("note", "经本地 SOCKS5 转发，仅 TCP（无 UDP）。");
                            else if (kind.equals("trusttunnel"))
                                n.put("note", "TrustTunnel 核心为 linux-aarch64 静态包，真机能否启动未验。");
                            a.nodes.put(n);
                            afterChange(a, n);
                            a.toast(kind + " 节点已保存");
                        } catch (Exception e) {
                            error(a, "保存失败", e.getMessage());
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    static String defaultHelperArgs(String kind) {
        if (kind.equals("mieru")) return "run";
        if (kind.equals("juicity")) return "run -c {config}";
        if (kind.equals("usque")) return "-c {config} socks -b 127.0.0.1 -p {port}";
        if (kind.equals("trusttunnel")) return "--config {config}";
        if (kind.equals("tor")) return "-f {config} --DataDirectory {dir}/tor-data --SocksPort 127.0.0.1:{port} --ClientOnly 1 --AvoidDiskWrites 1";
        return "-c {config}";
    }

    // ---------- custom config ----------
    public static void showCustomConfig(final MainActivity a) {
        String current = a.prefs.getString("custom_config", "");
        if (current == null || current.trim().length() == 0) {
            try {
                if (a.nodes.length() > 0) {
                    JSONObject sel = a.nodes.optJSONObject(a.selectedIndex());
                    current = CoreConfig.build(a, sel).toString(2);
                }
            } catch (Exception e) {
                current = "{\n  \"log\": {\"level\": \"info\"},\n  \"outbounds\": [{\"type\": \"direct\", \"tag\": \"direct\"}],\n  \"route\": {\"final\": \"direct\"}\n}";
            }
        }
        LinearLayout c = col(a);
        final CheckBox enabled = new CheckBox(a);
        enabled.setText("启用自定义配置（启用后连接用这份 JSON，不再按节点生成）");
        enabled.setTextColor(MainActivity.TEXT);
        enabled.setChecked(a.prefs.getBoolean("custom_config_enabled", false));
        c.addView(enabled);
        final EditText editor = multiField(a, c, "sing-box 配置 JSON", current, 16);
        new AlertDialog.Builder(a)
                .setTitle("自定义配置 / JSON 编辑器")
                .setView(scroll(a, c))
                .setPositiveButton("校验并保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        String text = editor.getText().toString();
                        try {
                            LibboxPlatform.ensureSetup(a);
                            Libbox.checkConfig(text);
                            a.prefs.edit().putString("custom_config", text)
                                    .putBoolean("custom_config_enabled", enabled.isChecked()).apply();
                            a.toast("自定义配置已保存" + (enabled.isChecked() ? "并启用" : "（未启用）"));
                            if (BoxVpnService.running) a.restartVpn();
                        } catch (Exception e) {
                            error(a, "校验失败，未保存", e.getMessage());
                        }
                    }
                })
                .setNeutralButton("复制/导入", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        showConfigCopyImport(a, editor.getText().toString());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void showConfigCopyImport(final MainActivity a, final String text) {
        String[] items = {"复制当前配置到剪贴板", "从剪贴板导入并校验保存", "停用自定义配置"};
        new AlertDialog.Builder(a).setTitle("配置导出/导入").setItems(items,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (which == 0) {
                            cm.setPrimaryClip(ClipData.newPlainText("xiu-fast-config", text));
                            a.toast("已复制");
                        } else if (which == 1) {
                            try {
                                String clip = cm.getPrimaryClip().getItemAt(0).coerceToText(a).toString();
                                LibboxPlatform.ensureSetup(a);
                                Libbox.checkConfig(clip);
                                a.prefs.edit().putString("custom_config", clip)
                                        .putBoolean("custom_config_enabled", true).apply();
                                a.toast("已导入并启用");
                                if (BoxVpnService.running) a.restartVpn();
                            } catch (Exception e) {
                                error(a, "导入校验失败，未保存", e.getMessage());
                            }
                        } else {
                            a.prefs.edit().putBoolean("custom_config_enabled", false).apply();
                            a.toast("已停用自定义配置");
                            if (BoxVpnService.running) a.restartVpn();
                        }
                    }
                }).show();
    }

    // ---------- custom route rules ----------
    public static void showCustomRules(final MainActivity a) {
        JSONArray rules;
        try { rules = new JSONArray(a.prefs.getString("custom_rules", "[]")); }
        catch (Exception e) { rules = new JSONArray(); }
        final JSONArray finalRules = rules;
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            labels.add((i + 1) + ". " + r.optString("type") + " " + r.optString("value")
                    + " → " + actionName(r.optString("action")));
        }
        labels.add("＋ 添加规则");
        new AlertDialog.Builder(a)
                .setTitle("自定义路由规则（从上到下优先）")
                .setItems(labels.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (which >= finalRules.length()) showAddRule(a, finalRules);
                        else showRuleActions(a, finalRules, which);
                    }
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    static String actionName(String action) {
        if ("direct".equals(action)) return "直连";
        if ("block".equals(action)) return "拦截";
        return "代理";
    }

    private static void saveRules(MainActivity a, JSONArray rules) {
        a.prefs.edit().putString("custom_rules", rules.toString()).apply();
        if (BoxVpnService.running) a.restartVpn();
    }

    private static void showRuleActions(final MainActivity a, final JSONArray rules, final int index) {
        String[] items = {"上移（提高优先级）", "下移（降低优先级）", "删除"};
        new AlertDialog.Builder(a).setTitle("规则 " + (index + 1)).setItems(items,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        try {
                            if (which == 2) {
                                JSONArray kept = new JSONArray();
                                for (int i = 0; i < rules.length(); i++) {
                                    if (i != index) kept.put(rules.get(i));
                                }
                                saveRules(a, kept);
                                showCustomRules(a);
                                return;
                            }
                            int target = which == 0 ? index - 1 : index + 1;
                            if (target < 0 || target >= rules.length()) {
                                a.toast("已经到边了");
                                showCustomRules(a);
                                return;
                            }
                            Object tmp = rules.get(index);
                            rules.put(index, rules.get(target));
                            rules.put(target, tmp);
                            saveRules(a, rules);
                            showCustomRules(a);
                        } catch (Exception e) {
                            error(a, "操作失败", e.getMessage());
                        }
                    }
                }).show();
    }

    private static void showAddRule(final MainActivity a, final JSONArray rules) {
        final String[] types = {"domain_suffix", "domain", "ip_cidr", "port", "protocol"};
        final String[] typeLabels = {"域名后缀 domain_suffix", "完整域名 domain", "IP 网段 ip_cidr",
                "端口 port", "协议 protocol"};
        new AlertDialog.Builder(a).setTitle("规则类型").setItems(typeLabels,
                new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, final int typeIdx) {
                        final String[] actions = {"proxy", "direct", "block"};
                        final String[] actionLabels = {"走代理", "直连", "拦截"};
                        new AlertDialog.Builder(a).setTitle("动作").setItems(actionLabels,
                                new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d2, final int actionIdx) {
                                        LinearLayout c = col(a);
                                        String hint = types[typeIdx].equals("domain_suffix") ? "example.com, foo.cn"
                                                : types[typeIdx].equals("ip_cidr") ? "1.2.3.0/24"
                                                : types[typeIdx].equals("port") ? "443, 8443"
                                                : types[typeIdx].equals("protocol") ? "tls, http, quic"
                                                : "www.example.com";
                                        final EditText value = field(a, c, "值（多个用逗号分隔）", "", hint);
                                        new AlertDialog.Builder(a)
                                                .setTitle(typeLabels[typeIdx] + " → " + actionLabels[actionIdx])
                                                .setView(c)
                                                .setPositiveButton("添加", new DialogInterface.OnClickListener() {
                                                    @Override public void onClick(DialogInterface d3, int w) {
                                                        String v = value.getText().toString().trim();
                                                        if (v.length() == 0) { a.toast("值不能为空"); return; }
                                                        try {
                                                            JSONObject r = new JSONObject();
                                                            r.put("type", types[typeIdx]);
                                                            r.put("value", v);
                                                            r.put("action", actions[actionIdx]);
                                                            rules.put(r);
                                                            saveRules(a, rules);
                                                            showCustomRules(a);
                                                        } catch (Exception e) {
                                                            error(a, "添加失败", e.getMessage());
                                                        }
                                                    }
                                                })
                                                .setNegativeButton("取消", null)
                                                .show();
                                    }
                                }).show();
                    }
                }).show();
    }

    // ---------- custom DNS ----------
    public static void showDnsSettings(final MainActivity a) {
        LinearLayout c = col(a);
        final EditText remote = field(a, c, "远程 DNS（经代理）",
                a.prefs.getString("dns_remote", "https://1.1.1.1/dns-query"),
                "https://1.1.1.1/dns-query / tls://8.8.8.8 / 8.8.8.8");
        final EditText local = field(a, c, "本地 DNS（直连）",
                a.prefs.getString("dns_local", "223.5.5.5"),
                "223.5.5.5 / tls://223.5.5.5 / https://dns.alidns.com/dns-query");
        TextView note = a.tv("写法：https://主机/路径 = DoH，tls://主机[:端口] = DoT，纯 IP/主机 = UDP。节点服务器域名本身用系统 DNS 解析，不受这里影响。",
                12, MainActivity.SUB, false);
        c.addView(note);
        new AlertDialog.Builder(a)
                .setTitle("自定义 DNS")
                .setView(scroll(a, c))
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        a.prefs.edit()
                                .putString("dns_remote", remote.getText().toString().trim())
                                .putString("dns_local", local.getText().toString().trim())
                                .apply();
                        a.toast("DNS 已保存" + (BoxVpnService.running ? "，正在重连生效" : ""));
                        if (BoxVpnService.running) a.restartVpn();
                    }
                })
                .setNegativeButton("恢复默认", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        a.prefs.edit().remove("dns_remote").remove("dns_local").apply();
                        a.toast("已恢复默认 DNS");
                        if (BoxVpnService.running) a.restartVpn();
                    }
                })
                .show();
    }

    // ---------- templates ----------
    public static void showTemplates(final MainActivity a) {
        String[] items = {"绕过中国（规则模式，内置 CN 规则集）", "绕过俄罗斯（规则模式，内置 RU 规则集）",
                "绕过伊朗（规则模式，内置 IR 规则集）", "全局代理", "全部直连"};
        new AlertDialog.Builder(a)
                .setTitle("分流模板（当前：" + a.prefs.getString("route_template", "cn")
                        + " / " + a.prefs.getString("mode", "rule") + "）")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        SharedPreferences.Editor e = a.prefs.edit();
                        if (which == 0) e.putString("route_template", "cn").putString("mode", "rule");
                        else if (which == 1) e.putString("route_template", "ru").putString("mode", "rule");
                        else if (which == 2) e.putString("route_template", "ir").putString("mode", "rule");
                        else if (which == 3) e.putString("mode", "global");
                        else e.putString("mode", "direct");
                        e.apply();
                        a.updateModeUi();
                        a.updateStatusUi();
                        a.toast("模板已切换：" + items[which]);
                        if (BoxVpnService.running) a.restartVpn();
                    }
                }).show();
    }

    // ---------- WebDAV backup ----------
    public static void showWebDav(final MainActivity a) {
        LinearLayout c = col(a);
        final EditText url = field(a, c, "WebDAV 地址（目录）",
                a.prefs.getString("webdav_url", ""), "https://example.com/dav/");
        final EditText user = field(a, c, "账号", a.prefs.getString("webdav_user", ""), "");
        final EditText pass = field(a, c, "密码（只存本机，不进日志、不进备份）",
                a.prefs.getString("webdav_pass", ""), "");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextView note = a.tv("备份内容：节点、订阅、分组、设置、自定义规则/DNS/模板/自定义配置。WebDAV 密码本身不备份。恢复会覆盖当前数据。",
                12, MainActivity.SUB, false);
        c.addView(note);
        new AlertDialog.Builder(a)
                .setTitle("WebDAV 备份")
                .setView(scroll(a, c))
                .setPositiveButton("备份到 WebDAV", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        saveWebDavPrefs(a, url, user, pass);
                        webDavBackup(a);
                    }
                })
                .setNeutralButton("从 WebDAV 恢复", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        saveWebDavPrefs(a, url, user, pass);
                        new AlertDialog.Builder(a)
                                .setTitle("恢复备份")
                                .setMessage("恢复会覆盖当前节点、订阅、分组和设置，确定吗？")
                                .setPositiveButton("覆盖恢复", new DialogInterface.OnClickListener() {
                                    @Override public void onClick(DialogInterface d2, int w2) {
                                        webDavRestore(a);
                                    }
                                })
                                .setNegativeButton("取消", null)
                                .show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private static void saveWebDavPrefs(MainActivity a, EditText url, EditText user, EditText pass) {
        a.prefs.edit()
                .putString("webdav_url", url.getText().toString().trim())
                .putString("webdav_user", user.getText().toString().trim())
                .putString("webdav_pass", pass.getText().toString())
                .apply();
    }

    static String backupJson(MainActivity a) throws Exception {
        JSONObject root = new JSONObject();
        root.put("app", "xiu-fast");
        root.put("version", 1);
        root.put("nodes", a.nodes);
        root.put("subs", a.subs);
        root.put("groups", a.groups);
        JSONObject settings = new JSONObject();
        String[] keys = {"mode", "route_template", "dns_remote", "dns_local", "custom_rules",
                "custom_config", "bypass_apps", "group_filter", "selected_name", "webdav_url", "webdav_user"};
        for (String k : keys) {
            String v = a.prefs.getString(k, null);
            if (v != null) settings.put(k, v);
        }
        settings.put("selected", a.prefs.getInt("selected", 0));
        settings.put("sub_interval_h", a.prefs.getInt("sub_interval_h", 12));
        settings.put("block_ads", a.prefs.getBoolean("block_ads", false));
        settings.put("allow_lan", a.prefs.getBoolean("allow_lan", false));
        settings.put("boot_start", a.prefs.getBoolean("boot_start", false));
        settings.put("custom_config_enabled", a.prefs.getBoolean("custom_config_enabled", false));
        settings.put("dashboard_lan", a.prefs.getBoolean("dashboard_lan", false));
        root.put("settings", settings);
        return root.toString(2);
    }

    private static HttpURLConnection webDavConnection(MainActivity a, String method) throws Exception {
        String base = a.prefs.getString("webdav_url", "");
        if (base == null || base.trim().length() == 0) throw new Exception("先填 WebDAV 地址");
        base = base.trim();
        if (!base.endsWith("/")) base += "/";
        URL u = new URL(base + "xiu-fast-backup.json");
        HttpURLConnection c = (HttpURLConnection) u.openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(10000);
        c.setReadTimeout(15000);
        String user = a.prefs.getString("webdav_user", "");
        String pass = a.prefs.getString("webdav_pass", "");
        if (user != null && user.length() > 0) {
            String auth = android.util.Base64.encodeToString(
                    (user + ":" + (pass == null ? "" : pass)).getBytes("UTF-8"),
                    android.util.Base64.NO_WRAP);
            c.setRequestProperty("Authorization", "Basic " + auth);
        }
        return c;
    }

    private static void webDavBackup(final MainActivity a) {
        a.toast("正在备份…");
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    byte[] body = backupJson(a).getBytes("UTF-8");
                    HttpURLConnection c = webDavConnection(a, "PUT");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/json");
                    OutputStream out = c.getOutputStream();
                    out.write(body);
                    out.close();
                    int code = c.getResponseCode();
                    msg = (code >= 200 && code < 300) ? "备份成功（HTTP " + code + "）"
                            : "备份失败：服务器返回 HTTP " + code;
                } catch (Exception e) {
                    msg = "备份失败：" + e.getMessage();
                }
                final String m = msg;
                a.handler.post(new Runnable() {
                    @Override public void run() { error(a, "WebDAV 备份", m); }
                });
            }
        }).start();
    }

    private static void webDavRestore(final MainActivity a) {
        a.toast("正在恢复…");
        new Thread(new Runnable() {
            @Override public void run() {
                String msg;
                try {
                    HttpURLConnection c = webDavConnection(a, "GET");
                    int code = c.getResponseCode();
                    if (code < 200 || code >= 300) throw new Exception("服务器返回 HTTP " + code);
                    InputStream in = c.getInputStream();
                    BufferedReader br = new BufferedReader(new InputStreamReader(in, "UTF-8"));
                    StringBuilder sb = new StringBuilder();
                    char[] buf = new char[8192];
                    int n;
                    while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
                    br.close();
                    JSONObject root = new JSONObject(sb.toString());
                    if (!"xiu-fast".equals(root.optString("app"))) {
                        throw new Exception("备份文件不是 xiu fast 的");
                    }
                    JSONArray nodes = root.optJSONArray("nodes");
                    JSONArray subs = root.optJSONArray("subs");
                    JSONArray groups = root.optJSONArray("groups");
                    if (nodes == null || subs == null) throw new Exception("备份缺 nodes/subs");
                    final JSONArray newNodes = nodes;
                    final JSONArray newSubs = subs;
                    final JSONArray newGroups = groups != null ? groups : new JSONArray();
                    final JSONObject settings = root.optJSONObject("settings");
                    a.handler.post(new Runnable() {
                        @Override public void run() {
                            a.nodes = newNodes;
                            a.subs = newSubs;
                            a.groups = newGroups;
                            if (settings != null) {
                                SharedPreferences.Editor e = a.prefs.edit();
                                String[] keys = {"mode", "route_template", "dns_remote", "dns_local",
                                        "custom_rules", "custom_config", "bypass_apps", "group_filter",
                                        "selected_name", "webdav_url", "webdav_user"};
                                for (String k : keys) {
                                    if (settings.has(k)) e.putString(k, settings.optString(k));
                                }
                                e.putInt("selected", settings.optInt("selected", 0));
                                e.putInt("sub_interval_h", settings.optInt("sub_interval_h", 12));
                                e.putBoolean("block_ads", settings.optBoolean("block_ads", false));
                                e.putBoolean("allow_lan", settings.optBoolean("allow_lan", false));
                                e.putBoolean("boot_start", settings.optBoolean("boot_start", false));
                                e.putBoolean("custom_config_enabled",
                                        settings.optBoolean("custom_config_enabled", false));
                                e.putBoolean("dashboard_lan", settings.optBoolean("dashboard_lan", false));
                                e.apply();
                                a.groupFilter = a.prefs.getString("group_filter", MainActivity.GROUP_ALL);
                            }
                            a.migrateGroups();
                            a.saveData();
                            a.refreshList();
                            a.updateModeUi();
                            error(a, "WebDAV 恢复", "恢复成功：" + a.nodes.length() + " 个节点");
                            if (BoxVpnService.running) a.restartVpn();
                        }
                    });
                    return;
                } catch (Exception e) {
                    msg = "恢复失败：" + e.getMessage();
                }
                final String m = msg;
                a.handler.post(new Runnable() {
                    @Override public void run() { error(a, "WebDAV 恢复", m); }
                });
            }
        }).start();
    }

    // ---------- dashboard ----------
    public static String dashboardToken(MainActivity a) {
        String token = a.prefs.getString("dashboard_token", "");
        if (token == null || token.length() < 8) {
            token = Long.toHexString(System.nanoTime()) + Long.toHexString(
                    (long) (Math.random() * Long.MAX_VALUE));
            a.prefs.edit().putString("dashboard_token", token).apply();
        }
        return token;
    }

    static String lanIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        return addr.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return "手机局域网IP";
    }

    public static void showDashboard(final MainActivity a) {
        LinearLayout c = col(a);
        final CheckBox lan = new CheckBox(a);
        lan.setText("允许局域网访问仪表盘（默认关）");
        lan.setTextColor(MainActivity.TEXT);
        lan.setChecked(a.prefs.getBoolean("dashboard_lan", false));
        c.addView(lan);
        String token = dashboardToken(a);
        TextView info = a.tv("连接后打开：\n本机 http://127.0.0.1:" + DashboardServer.PORT + "/?token=" + token
                        + "\n局域网 http://" + lanIp() + ":" + DashboardServer.PORT + "/?token=" + token
                        + "\n\n面板显示连接列表、流量和日志。开局域网访问后，同一 Wi-Fi 下拿到带 token 链接的人都能看连接和日志，别把链接发给别人。",
                13, MainActivity.SUB, false);
        c.addView(info);
        new AlertDialog.Builder(a)
                .setTitle("网页仪表盘")
                .setView(scroll(a, c))
                .setPositiveButton("保存", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        a.prefs.edit().putBoolean("dashboard_lan", lan.isChecked()).apply();
                        a.toast(BoxVpnService.running ? "已保存，正在重连使仪表盘生效"
                                : "已保存，连接后仪表盘生效");
                        if (BoxVpnService.running) a.restartVpn();
                    }
                })
                .setNeutralButton("复制本机链接", new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int w) {
                        ClipboardManager cm = (ClipboardManager) a.getSystemService(Context.CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("dashboard",
                                "http://127.0.0.1:" + DashboardServer.PORT + "/?token=" + dashboardToken(a)));
                        a.toast("已复制");
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
