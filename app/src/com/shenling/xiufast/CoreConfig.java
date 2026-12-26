package com.shenling.xiufast;

import android.content.Context;
import android.content.SharedPreferences;

import io.nekohasekai.libbox.Libbox;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

public class CoreConfig {
    public static volatile String lastError = "";
    public static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("xiufast", Context.MODE_PRIVATE);
    }

    public static void ensureAssets(Context c) {
        String[] names = {"geosite-cn.srs", "geoip-cn.srs", "geosite-category-ads-all.srs",
                "geosite-category-ru.srs", "geoip-ru.srs", "geosite-category-ir.srs", "geoip-ir.srs"};
        for (String name : names) {
            File f = new File(c.getFilesDir(), name);
            if (f.exists() && f.length() > 1000) continue;
            try {
                InputStream in = c.getAssets().open(name);
                FileOutputStream out = new FileOutputStream(f);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close();
                in.close();
            } catch (Exception ignored) {}
        }
    }

    /**
     * Patch outbounds imported by older versions: TCP-TLS nodes get uTLS
     * chrome by default (Go default ClientHello is blocked by Cloudflare),
     * WS/httpupgrade transports get ALPN http/1.1, gRPC gets h2.
     * QUIC protocols (hysteria/tuic) and naive are left alone.
     */
    /**
     * Dedicated direct DNS for resolving node server domains themselves.
     * Fixed IP UDP server, no detour: never depends on the proxy (the old
     * system/local resolver returned empty AAAA for trycloudflare tunnel
     * domains and the remote DoH detours through the proxy, which cannot
     * dial until its own server domain resolves - chicken and egg).
     */
    public static JSONObject nodeDnsServer() throws Exception {
        JSONObject o = new JSONObject();
        o.put("type", "udp");
        o.put("tag", "node-dns");
        o.put("server", "223.5.5.5");
        return o;
    }

    /**
     * route.default_domain_resolver in object form. ipv4_only for node
     * server domains: they only need an A record to dial, and skipping
     * AAAA entirely means an empty AAAA answer can never fail the lookup
     * (real-device log 2026-12-26: AAAA empty result killed the dial).
     * Normal traffic DNS keeps prefer_ipv4 (dns.strategy).
     */
    public static JSONObject defaultDomainResolver() throws Exception {
        JSONObject o = new JSONObject();
        o.put("server", "node-dns");
        o.put("strategy", "ipv4_only");
        return o;
    }

    static boolean isIpLiteral(String host) {
        if (host == null || host.length() == 0) return true;
        if (host.contains(":")) return true;
        return host.matches("^[0-9.]+$");
    }

    /** Server domains of all outbounds/endpoints, for the node-dns rule. */
    static JSONArray serverDomains(JSONArray outbounds, JSONArray endpoints) {
        JSONArray domains = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        JSONArray[] groups = {outbounds, endpoints};
        for (JSONArray g : groups) {
            if (g == null) continue;
            for (int i = 0; i < g.length(); i++) {
                JSONObject o = g.optJSONObject(i);
                if (o == null) continue;
                String server = o.optString("server", "");
                if (!isIpLiteral(server) && !seen.contains(server)) {
                    seen.add(server);
                    domains.put(server);
                }
            }
        }
        return domains;
    }

    public static void patchOutbound(JSONObject out) {
        try {
            // flow only works on raw TCP; ws/grpc/httpupgrade + flow makes
            // the server close the connection (old stored nodes included).
            JSONObject tr = out.optJSONObject("transport");
            if (tr != null) {
                String tt = tr.optString("type", "");
                if (tt.equals("ws") || tt.equals("grpc") || tt.equals("httpupgrade")) {
                    out.remove("flow");
                }
            }
            String type = out.optString("type", "");
            JSONObject tls = out.optJSONObject("tls");
            if (tls == null) return;
            // whitelist: endpoint types (openvpn-client/openconnect/...)
            // have no utls field in their tls schema and check fails
            boolean utlsOk = type.equals("vless") || type.equals("vmess")
                    || type.equals("trojan") || type.equals("anytls")
                    || type.equals("shadowtls") || type.equals("http");
            if (utlsOk && !tls.has("utls")) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", "chrome");
                tls.put("utls", utls);
            }
            JSONObject transport = out.optJSONObject("transport");
            if (transport != null && !tls.has("alpn")) {
                String tt = transport.optString("type", "");
                JSONArray a = new JSONArray();
                if (tt.equals("ws") || tt.equals("httpupgrade")) a.put("http/1.1");
                else if (tt.equals("grpc")) a.put("h2");
                if (a.length() > 0) tls.put("alpn", a);
            }
        } catch (Exception ignored) {}
    }

    /** Build sing-box config for selected node. mode: rule/global/direct */
    public static JSONObject build(Context c, JSONObject node) throws Exception {
        SharedPreferences p = prefs(c);
        String mode = p.getString("mode", "rule");
        boolean blockAds = p.getBoolean("block_ads", false);
        boolean allowLan = p.getBoolean("allow_lan", false);
        File dir = c.getFilesDir();

        JSONObject root = new JSONObject();
        JSONObject log = new JSONObject();
        log.put("level", "info");
        log.put("timestamp", true);
        log.put("output", new File(dir, "core.log").getAbsolutePath());
        root.put("log", log);

        String template = p.getString("route_template", "cn");
        String geoSiteTag = template.equals("ru") ? "geosite-category-ru"
                : template.equals("ir") ? "geosite-category-ir" : "geosite-cn";
        String geoIpTag = template.equals("ru") ? "geoip-ru"
                : template.equals("ir") ? "geoip-ir" : "geoip-cn";

        // DNS
        JSONObject dns = new JSONObject();
        JSONArray servers = new JSONArray();
        servers.put(dnsServer(p, "remote", "dns_remote", "https://1.1.1.1/dns-query", true));
        servers.put(dnsServer(p, "local", "dns_local", "223.5.5.5", false));
        // node server domains resolve direct via node-dns (see nodeDnsServer);
        // remote DoH keeps detour proxy for normal traffic only.
        servers.put(nodeDnsServer());
        JSONObject system = new JSONObject();
        system.put("type", "local");
        system.put("tag", "system");
        servers.put(system);
        dns.put("servers", servers);
        JSONArray dnsRules = new JSONArray();
        if (mode.equals("rule")) {
            JSONObject r = new JSONObject();
            JSONArray rs = new JSONArray();
            rs.put(geoSiteTag);
            r.put("rule_set", rs);
            r.put("server", "local");
            dnsRules.put(r);
        } else if (mode.equals("direct")) {
            JSONObject r = new JSONObject();
            r.put("server", "local");
            dnsRules.put(r);
        }
        dns.put("rules", dnsRules);
        dns.put("final", mode.equals("direct") ? "local" : "remote");
        // ipv4_only (v1.4.1): with prefer_ipv4 the hijacked DNS answers
        // still carried AAAA records, apps connected to IPv6 destinations
        // through the TUN, and nodes without IPv6 egress black-holed them
        // (connected but no network). Official IPv4 client example uses
        // ipv4_only; AAAA answers come back empty so apps use IPv4.
        dns.put("strategy", "ipv4_only");
        root.put("dns", dns);

        // Inbounds: TUN (libbox platform OpenTun) + mixed socks/http
        JSONArray inbounds = new JSONArray();
        JSONObject tun = new JSONObject();
        tun.put("type", "tun");
        tun.put("tag", "tun-in");
        JSONArray tunAddr = new JSONArray();
        tunAddr.put("172.19.0.1/30");
        tunAddr.put("fdfe:dcba:9876::1/126");
        tun.put("address", tunAddr);
        tun.put("mtu", 1400);
        tun.put("auto_route", true);
        tun.put("strict_route", true);
        // gvisor stack (v1.4.2): mixed and system both terminate TCP
        // via sing-tun's kernel-NAT writeback (SYN dst rewritten to the
        // TUN address listener, packet written back to the fd for local
        // delivery). Real-device log 2026-12-26 (v1.4.0 mixed and
        // v1.4.1 system): DNS+UDP entered the TUN, TCP inbound was 0 -
        // the rewritten SYN never reached the listener on this device.
        // gvisor terminates TCP+UDP fully in userspace, no writeback.
        tun.put("stack", "gvisor");
        inbounds.put(tun);
        JSONObject mixed = new JSONObject();
        mixed.put("type", "mixed");
        mixed.put("tag", "mixed-in");
        mixed.put("listen", allowLan ? "0.0.0.0" : "127.0.0.1");
        mixed.put("listen_port", 2080);
        inbounds.put(mixed);
        root.put("inbounds", inbounds);

        // Outbounds / Endpoints (wireguard/openvpn/openconnect/tailscale are endpoints)
        JSONArray outbounds = new JSONArray();
        JSONArray endpoints = new JSONArray();
        if ("urltest".equals(node.optString("type"))) {
            java.util.List<JSONObject> candidates = autoCandidates(c, node);
            if (candidates.isEmpty()) {
                throw new Exception("自动组里没有可用节点（范围：" + node.optString("auto_scope", "全部")
                        + "；WireGuard/OpenVPN 等 endpoint 节点不参加自动组）");
            }
            JSONArray tags = new JSONArray();
            for (int i = 0; i < candidates.size(); i++) {
                String tag = "auto-" + i;
                try {
                    if (addNode(outbounds, null, candidates.get(i), tag)) tags.put(tag);
                } catch (Exception badCandidate) {
                    // one broken node must not kill the whole auto group
                }
            }
            if (tags.length() == 0) throw new Exception("自动组里没有可用节点");
            JSONObject group = new JSONObject();
            group.put("type", "urltest");
            group.put("tag", "proxy");
            group.put("outbounds", tags);
            group.put("url", "https://www.gstatic.com/generate_204");
            int interval = node.optInt("auto_interval", 3);
            if (interval < 1) interval = 1;
            group.put("interval", interval + "m");
            group.put("tolerance", Math.max(0, node.optInt("auto_tolerance", 50)));
            outbounds.put(group);
        } else {
            addNode(outbounds, endpoints, node, "proxy");
        }
        JSONObject direct = new JSONObject();
        direct.put("type", "direct");
        direct.put("tag", "direct");
        outbounds.put(direct);
        JSONObject block = new JSONObject();
        block.put("type", "block");
        block.put("tag", "block");
        outbounds.put(block);
        root.put("outbounds", outbounds);
        if (endpoints.length() > 0) root.put("endpoints", endpoints);

        // Node server domains must never resolve through the proxy: a
        // hijacked DNS packet for the tunnel domain used to go to remote
        // DoH (detour proxy), which cannot dial before its own server
        // domain resolves. Pin them to direct node-dns, first rule.
        JSONArray nodeDomains = serverDomains(outbounds, endpoints);
        if (nodeDomains.length() > 0) {
            JSONObject nodeRule = new JSONObject();
            nodeRule.put("domain", nodeDomains);
            nodeRule.put("server", "node-dns");
            JSONArray withNode = new JSONArray();
            withNode.put(nodeRule);
            for (int i = 0; i < dnsRules.length(); i++) withNode.put(dnsRules.get(i));
            dns.put("rules", withNode);
        }

        // Route
        JSONObject route = new JSONObject();
        JSONArray rules = new JSONArray();
        // sniff MUST come before protocol matching (v1.4.1 root-cause
        // fix): metadata.Protocol is only set by the sniff action
        // (sing-box route/route.go), so the old order (hijack-dns rule
        // first) never matched DNS to non-hijack addresses - hardcoded
        // 8.8.8.8-style DNS fell through to the proxy outbound as raw
        // UDP and died on TCP-only nodes: connected, no network.
        // Official client example order is sniff -> hijack-dns.
        JSONObject sniff = new JSONObject();
        sniff.put("action", "sniff");
        rules.put(sniff);
        JSONObject dnsRule = new JSONObject();
        dnsRule.put("protocol", "dns");
        dnsRule.put("action", "hijack-dns");
        rules.put(dnsRule);
        // belt and braces: any remaining port-53 traffic is DNS too
        JSONObject dnsPortRule = new JSONObject();
        dnsPortRule.put("port", 53);
        dnsPortRule.put("action", "hijack-dns");
        rules.put(dnsPortRule);
        try {
            JSONArray custom = new JSONArray(p.getString("custom_rules", "[]"));
            for (int i = 0; i < custom.length(); i++) {
                JSONObject item = custom.optJSONObject(i);
                if (item == null) continue;
                String type = item.optString("type", "");
                String value = item.optString("value", "").trim();
                String action = item.optString("action", "proxy");
                if (value.length() == 0) continue;
                JSONObject r = new JSONObject();
                if (type.equals("domain")) r.put("domain", csv(value));
                else if (type.equals("domain_suffix")) r.put("domain_suffix", csv(value));
                else if (type.equals("ip_cidr")) r.put("ip_cidr", csv(value));
                else if (type.equals("protocol")) r.put("protocol", csv(value));
                else if (type.equals("port")) {
                    JSONArray ports = new JSONArray();
                    for (String part : value.split("[,，\\s]+")) {
                        try {
                            int port = Integer.parseInt(part.trim());
                            if (port >= 1 && port <= 65535) ports.put(port);
                        } catch (Exception ignored) {}
                    }
                    if (ports.length() == 0) continue;
                    r.put("port", ports);
                } else continue;
                r.put("outbound", action.equals("direct") ? "direct"
                        : action.equals("block") ? "block" : "proxy");
                rules.put(r);
            }
        } catch (Exception ignored) {}
        JSONObject priv = new JSONObject();
        priv.put("ip_is_private", true);
        priv.put("outbound", "direct");
        rules.put(priv);
        if (blockAds && !mode.equals("direct")) {
            JSONObject ads = new JSONObject();
            JSONArray rs = new JSONArray();
            rs.put("geosite-ads");
            ads.put("rule_set", rs);
            ads.put("outbound", "block");
            rules.put(ads);
        }
        if (mode.equals("rule")) {
            JSONObject country = new JSONObject();
            JSONArray rs = new JSONArray();
            rs.put(geoSiteTag); rs.put(geoIpTag);
            country.put("rule_set", rs);
            country.put("outbound", "direct");
            rules.put(country);
        }
        route.put("rules", rules);
        JSONArray ruleSets = new JSONArray();
        ruleSets.put(localRuleSet(geoSiteTag, new File(dir, geoSiteTag + ".srs")));
        ruleSets.put(localRuleSet(geoIpTag, new File(dir, geoIpTag + ".srs")));
        ruleSets.put(localRuleSet("geosite-ads", new File(dir, "geosite-category-ads-all.srs")));
        if (mode.equals("rule") || blockAds) route.put("rule_set", ruleSets);
        route.put("final", mode.equals("direct") ? "direct" : "proxy");
        // libbox platform interface supplies the default-interface monitor
        // and protect() control, so auto_detect_interface is safe here
        // (the CLI subprocess FATALed on netlink; libbox never creates it).
        route.put("auto_detect_interface", true);
        route.put("default_domain_resolver", defaultDomainResolver());
        root.put("route", route);

        JSONObject exp = new JSONObject();
        JSONObject clash = new JSONObject();
        clash.put("external_controller", "127.0.0.1:9090");
        exp.put("clash_api", clash);
        JSONObject cache = new JSONObject();
        cache.put("enabled", true);
        cache.put("path", new File(dir, "cache.db").getAbsolutePath());
        exp.put("cache_file", cache);
        root.put("experimental", exp);
        return root;
    }


    static JSONObject copy(JSONObject o) throws Exception {
        return new JSONObject(o.toString());
    }

    public static boolean addNode(JSONArray outbounds, JSONArray endpoints,
                                  JSONObject node, String tag) throws Exception {
        if (node.optBoolean("endpoint", false) && endpoints == null) return false;
        JSONObject out = new JSONObject(node.getString("outbound"));
        out.put("tag", tag);
        patchOutbound(out);
        String extraStr = node.optString("extra_outbounds", "");
        if (extraStr.length() > 0) {
            JSONArray extra = new JSONArray(extraStr);
            java.util.Map<String, String> map = new java.util.HashMap<>();
            for (int i = 0; i < extra.length(); i++) {
                JSONObject e = extra.getJSONObject(i);
                String oldTag = e.optString("tag", "extra-" + i);
                map.put(oldTag, oldTag + "-" + tag);
            }
            if (map.containsKey(out.optString("detour"))) {
                out.put("detour", map.get(out.optString("detour")));
            }
            for (int i = 0; i < extra.length(); i++) {
                JSONObject e = copy(extra.getJSONObject(i));
                String oldTag = e.optString("tag", "extra-" + i);
                e.put("tag", map.get(oldTag));
                if (map.containsKey(e.optString("detour"))) {
                    e.put("detour", map.get(e.optString("detour")));
                }
                patchOutbound(e);
                outbounds.put(e);
            }
        }
        if (node.optBoolean("endpoint", false)) endpoints.put(out);
        else outbounds.put(out);
        return true;
    }

    public static java.util.List<JSONObject> autoCandidates(Context c, JSONObject autoNode) {
        java.util.List<JSONObject> out = new java.util.ArrayList<>();
        try {
            JSONArray nodes = new JSONArray(prefs(c).getString("nodes", "[]"));
            String scope = autoNode.optString("auto_scope", "全部");
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n == null) continue;
                if ("urltest".equals(n.optString("type"))) continue;
                if (n.optBoolean("endpoint", false)) continue;
                String group = n.optString("group", "未分组");
                if (!scope.equals("全部") && !scope.equals(group)) continue;
                out.add(n);
            }
        } catch (Exception ignored) {}
        return out;
    }

    public static void collectHelpers(JSONObject node, JSONArray into, java.util.Set<String> seen) {
        if (node == null) return;
        try {
            JSONObject helper = node.optJSONObject("helper");
            if (helper != null) addHelper(helper, into, seen);
            JSONArray helpers = node.optJSONArray("helpers");
            if (helpers != null) {
                for (int i = 0; i < helpers.length(); i++) {
                    JSONObject h = helpers.optJSONObject(i);
                    if (h != null) addHelper(h, into, seen);
                }
            }
        } catch (Exception ignored) {}
    }

    private static void addHelper(JSONObject helper, JSONArray into, java.util.Set<String> seen) throws Exception {
        String key = helper.optString("kind") + ":" + helper.optInt("port");
        if (seen.contains(key)) return;
        seen.add(key);
        into.put(copy(helper));
    }

    public static JSONArray helpersFor(Context c, JSONObject node) {
        JSONArray into = new JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        collectHelpers(node, into, seen);
        if ("urltest".equals(node.optString("type"))) {
            for (JSONObject cand : autoCandidates(c, node)) collectHelpers(cand, into, seen);
        }
        return into;
    }

    static JSONArray csv(String value) {
        JSONArray a = new JSONArray();
        if (value == null) return a;
        for (String part : value.split("[,，\\s]+")) {
            String t = part.trim();
            if (t.length() > 0) a.put(t);
        }
        return a;
    }

    static JSONObject dnsServer(SharedPreferences p, String tag, String prefKey,
                                String defaultValue, boolean detourProxy) throws Exception {
        String value = p.getString(prefKey, defaultValue);
        if (value == null || value.trim().length() == 0) value = defaultValue;
        value = value.trim();
        JSONObject o = new JSONObject();
        o.put("tag", tag);
        String type = "udp";
        String rest = value;
        if (value.startsWith("https://")) { type = "https"; rest = value.substring(8); }
        else if (value.startsWith("tls://")) { type = "tls"; rest = value.substring(6); }
        else if (value.startsWith("quic://")) { type = "quic"; rest = value.substring(7); }
        else if (value.startsWith("udp://")) { type = "udp"; rest = value.substring(6); }
        String path = "";
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            path = rest.substring(slash);
            rest = rest.substring(0, slash);
        }
        String host = rest;
        int port = 0;
        if (rest.startsWith("[")) {
            int close = rest.indexOf(']');
            if (close > 0) {
                host = rest.substring(1, close);
                if (rest.length() > close + 1 && rest.charAt(close + 1) == ':') {
                    try { port = Integer.parseInt(rest.substring(close + 2)); } catch (Exception ignored) {}
                }
            }
        } else {
            int colon = rest.lastIndexOf(':');
            if (colon > 0 && rest.indexOf(':') == colon) {
                try {
                    port = Integer.parseInt(rest.substring(colon + 1));
                    host = rest.substring(0, colon);
                } catch (Exception ignored) {}
            }
        }
        o.put("type", type);
        o.put("server", host);
        if (port > 0) o.put("server_port", port);
        if (type.equals("https")) o.put("path", path.length() > 0 ? path : "/dns-query");
        if ((type.equals("https") || type.equals("tls") || type.equals("quic"))
                && !host.matches("^[0-9.]+$") && !host.contains(":")) {
            JSONObject tls = new JSONObject();
            tls.put("enabled", true);
            tls.put("server_name", host);
            o.put("tls", tls);
        }
        // Domain-addressed DNS server (e.g. https://dns.alidns.com): the
        // core refuses to start without a resolver for its own domain.
        // Resolve it direct via node-dns, never through the proxy.
        if (!isIpLiteral(host)) o.put("domain_resolver", defaultDomainResolver());
        if (detourProxy) o.put("detour", "proxy");
        return o;
    }

    static JSONObject localRuleSet(String tag, File path) throws Exception {
        JSONObject o = new JSONObject();
        o.put("tag", tag);
        o.put("type", "local");
        o.put("format", "binary");
        o.put("path", path.getAbsolutePath());
        return o;
    }

    /**
     * One-time refresh of stored nodes after upgrade (v1.3.1 / versionCode
     * 5): nodes imported by older versions keep their original link, so
     * re-parse it and replace the outbound - parser fixes (URL-body path,
     * ?ed= early data, flow drop) then apply without delete + re-import.
     * Name/group/latency/subscription are preserved. Manual, chain,
     * urltest and helper nodes (no link, or helper config coupled to the
     * outbound) are left alone; they still get the DNS fix and
     * patchOutbound. Returns how many nodes were refreshed.
     */
    public static int refreshStoredNodes(Context c) {
        try {
            SharedPreferences p = prefs(c);
            if (p.getInt("nodes_refreshed_v", 0) >= 5) return 0;
            JSONArray nodes = new JSONArray(p.getString("nodes", "[]"));
            int changed = 0;
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.optJSONObject(i);
                if (n == null) continue;
                String link = n.optString("link", "");
                String type = n.optString("type", "");
                if (link.length() == 0 || type.equals("urltest") || type.equals("chain")) continue;
                if (n.has("helper") || n.has("helpers")) continue;
                JSONObject fresh = Parser.parseLink(link);
                if (fresh == null || fresh.optString("outbound", "").length() == 0) continue;
                n.put("outbound", fresh.getString("outbound"));
                if (fresh.has("extra_outbounds")) n.put("extra_outbounds", fresh.getString("extra_outbounds"));
                else n.remove("extra_outbounds");
                n.put("type", fresh.optString("type", type));
                n.put("server", fresh.optString("server", n.optString("server")));
                n.put("port", fresh.optInt("port", n.optInt("port")));
                n.put("endpoint", fresh.optBoolean("endpoint", false));
                changed++;
            }
            p.edit().putString("nodes", nodes.toString())
                    .putInt("nodes_refreshed_v", 5).apply();
            return changed;
        } catch (Exception e) {
            return 0;
        }
    }

    public static boolean writeConfig(Context c) {
        try {
            lastError = "";
            ensureAssets(c);
            refreshStoredNodes(c);
            SharedPreferences p = prefs(c);
            JSONArray nodes = new JSONArray(p.getString("nodes", "[]"));
            int sel = p.getInt("selected", 0);
            if (nodes.length() == 0) { lastError = "还没有节点"; return false; }
            if (sel < 0 || sel >= nodes.length()) sel = 0;
            JSONObject node = nodes.getJSONObject(sel);
            String content;
            if (p.getBoolean("custom_config_enabled", false)) {
                content = p.getString("custom_config", "");
                if (content == null || content.trim().length() == 0) {
                    lastError = "自定义配置为空";
                    return false;
                }
            } else {
                content = build(c, node).toString(2);
            }
            // validate before writing: bad custom JSON / bad generated
            // config must not replace the last working config.json
            Libbox.checkConfig(content);
            // atomic replace: a concurrent start must never read a
            // half-written config.json/helpers.json
            writeAtomic(new File(c.getFilesDir(), "config.json"), content);
            JSONArray helpers = helpersFor(c, node);
            writeAtomic(new File(c.getFilesDir(), "helpers.json"), helpers.toString());
            p.edit().putString("selected_name", node.optString("name")).apply();
            return true;
        } catch (Exception e) {
            lastError = e.getMessage() != null ? e.getMessage() : e.toString();
            return false;
        }
    }
    static void writeAtomic(File f, String content) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        out.write(content.getBytes("UTF-8"));
        out.flush();
        out.getFD().sync();
        out.close();
        if (!tmp.renameTo(f)) {
            // rename can fail on some filesystems if target exists
            FileOutputStream direct = new FileOutputStream(f);
            direct.write(content.getBytes("UTF-8"));
            direct.close();
            tmp.delete();
        }
    }
}
