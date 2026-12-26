package com.shenling.xiufast;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Parser {

    public static String b64decode(String s) {
        s = s.trim().replace('-', '+').replace('_', '/');
        while (s.length() % 4 != 0) s += "=";
        try {
            return new String(Base64.decode(s, Base64.DEFAULT), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public static String urlDecode(String s) {
        if (s == null) return "";
        try { return URLDecoder.decode(s, "UTF-8"); } catch (UnsupportedEncodingException e) { return s; }
    }

    static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new HashMap<>();
        if (q == null) return m;
        for (String pair : q.split("&")) {
            int i = pair.indexOf('=');
            if (i > 0) m.put(urlDecode(pair.substring(0, i)), urlDecode(pair.substring(i + 1)));
            else if (pair.length() > 0) m.put(urlDecode(pair), "");
        }
        return m;
    }

    static class UriParts {
        String scheme, userinfo, host, name, path = "";
        int port;
        Map<String, String> query = new HashMap<>();
    }

    static int defaultPort(String scheme) {
        switch (scheme) {
            case "ssh": return 22;
            case "openconnect": case "anyconnect": case "ocserv":
            case "shadowtls": case "shadow-tls": case "https": case "naive": case "naive+https":
                return 443;
            case "openvpn": case "ovpn": return 1194;
            case "wireguard": case "wg": return 51820;
            case "http": return 80;
            case "socks": case "socks5": case "socks5h": return 1080;
            default: return 443;
        }
    }

    static UriParts parseUri(String link) {
        UriParts u = new UriParts();
        int si = link.indexOf("://");
        if (si < 0) return null;
        u.scheme = link.substring(0, si).toLowerCase();
        String rest = link.substring(si + 3);
        int hi = rest.indexOf('#');
        if (hi >= 0) { u.name = urlDecode(rest.substring(hi + 1)); rest = rest.substring(0, hi); }
        int qi = rest.indexOf('?');
        if (qi >= 0) { u.query = parseQuery(rest.substring(qi + 1)); rest = rest.substring(0, qi); }
        int slash = rest.indexOf('/');
        if (slash >= 0) { u.path = rest.substring(slash); rest = rest.substring(0, slash); }
        int at = rest.lastIndexOf('@');
        String hostport = rest;
        if (at >= 0) { u.userinfo = rest.substring(0, at); hostport = rest.substring(at + 1); }
        if (hostport.startsWith("[")) {
            int end = hostport.indexOf(']');
            u.host = hostport.substring(1, end);
            String rest2 = hostport.substring(end + 1);
            u.port = rest2.startsWith(":") ? Integer.parseInt(rest2.substring(1)) : defaultPort(u.scheme);
        } else {
            int ci = hostport.lastIndexOf(':');
            if (ci > 0) {
                u.host = hostport.substring(0, ci);
                u.port = Integer.parseInt(hostport.substring(ci + 1));
            } else {
                u.host = hostport;
                u.port = defaultPort(u.scheme);
            }
        }
        return u;
    }

    static JSONObject tlsObj(Map<String, String> q, String host, boolean reality) throws Exception {
        JSONObject tls = new JSONObject();
        tls.put("enabled", true);
        String sni = q.get("sni");
        if (sni == null) sni = q.get("peer");
        if (sni == null || sni.length() == 0) sni = host;
        tls.put("server_name", sni);
        if ("1".equals(q.get("insecure")) || "true".equals(q.get("allowInsecure")) || "1".equals(q.get("allowInsecure")))
            tls.put("insecure", true);
        String alpn = q.get("alpn");
        if (alpn != null && alpn.length() > 0) {
            JSONArray a = new JSONArray();
            for (String s : alpn.split(",")) a.put(s.trim());
            tls.put("alpn", a);
        }
        String fp = q.get("fp");
        // Default to uTLS chrome for TCP TLS: Go's default ClientHello is
        // fingerprinted/blocked by Cloudflare (trycloudflare tunnels return
        // 403), while browser-like fingerprints pass. QUIC protocols
        // (hysteria/tuic) set _no_utls; fp=none opts out explicitly.
        if (fp == null || fp.length() == 0) {
            if (!"1".equals(q.get("_no_utls"))) fp = "chrome";
        }
        if (fp != null && fp.length() > 0 && !"none".equals(fp)) {
            JSONObject utls = new JSONObject();
            utls.put("enabled", true);
            utls.put("fingerprint", fp);
            tls.put("utls", utls);
        }
        if (reality) {
            JSONObject r = new JSONObject();
            r.put("enabled", true);
            if (q.get("pbk") != null) r.put("public_key", q.get("pbk"));
            if (q.get("sid") != null) r.put("short_id", q.get("sid"));
            tls.put("reality", r);
            if (!tls.has("utls")) {
                JSONObject utls = new JSONObject();
                utls.put("enabled", true);
                utls.put("fingerprint", "chrome");
                tls.put("utls", utls);
            }
        }
        return tls;
    }

    static void applyTransport(JSONObject out, Map<String, String> q) throws Exception {
        applyTransport(out, q, null);
    }

    /** uriPath: path from the link URL body (vless://uuid@host:443/vless?...),
     *  used when the query carries no path= parameter. */
    static void applyTransport(JSONObject out, Map<String, String> q, String uriPath) throws Exception {
        String type = q.get("type");
        if (type == null) type = q.get("net");
        if (type == null) return;
        type = type.toLowerCase();
        // flow (xtls-rprx-vision) only works on raw TCP; with ws/grpc/
        // httpupgrade transport the server just closes the connection.
        if (type.equals("ws") || type.equals("grpc") || type.equals("httpupgrade")) {
            out.remove("flow");
        }
        // ALPN must match transport: WS/httpupgrade speak HTTP/1.1, gRPC h2.
        // Without this, uTLS chrome offers h2 first and Cloudflare may
        // negotiate h2 then reject the WS upgrade.
        try {
            JSONObject tls = out.optJSONObject("tls");
            if (tls != null && !tls.has("alpn")) {
                JSONArray a = new JSONArray();
                if (type.equals("ws") || type.equals("httpupgrade")) a.put("http/1.1");
                else if (type.equals("grpc")) a.put("h2");
                if (a.length() > 0) tls.put("alpn", a);
            }
        } catch (Exception ignored) {}
        if (type.equals("ws")) {
            JSONObject t = new JSONObject();
            t.put("type", "ws");
            String path = transportPath(q, uriPath);
            // path=/xxx?ed=2048 -> max_early_data, not part of the path
            int edAt = path.indexOf("?ed=");
            if (edAt >= 0) {
                try {
                    int ed = Integer.parseInt(path.substring(edAt + 4).split("&")[0]);
                    if (ed > 0) t.put("max_early_data", ed);
                } catch (Exception ignored) {}
                path = path.substring(0, edAt);
                if (path.length() == 0) path = "/";
            }
            t.put("path", path);
            String host = q.get("host");
            if (host != null && host.length() > 0) {
                JSONObject h = new JSONObject();
                h.put("Host", host);
                t.put("headers", h);
            }
            out.put("transport", t);
        } else if (type.equals("grpc")) {
            JSONObject t = new JSONObject();
            t.put("type", "grpc");
            String sn = q.get("serviceName");
            if (sn == null) sn = q.get("path");
            if (sn != null) t.put("service_name", sn);
            out.put("transport", t);
        } else if (type.equals("httpupgrade")) {
            JSONObject t = new JSONObject();
            t.put("type", "httpupgrade");
            if (q.get("host") != null) t.put("host", q.get("host"));
            t.put("path", transportPath(q, uriPath));
            out.put("transport", t);
        } else if (type.equals("xhttp") || type.equals("splithttp")
                || type.equals("h2") || type.equals("kcp") || type.equals("http")) {
            // sing-box 1.14.11 has no xhttp/h2/kcp transport; importing
            // would only fail at connect time - reject at import instead
            throw new Exception("核心不支持 " + type + " 传输方式，此节点无法导入");
        }
        // tcp/none: no transport
    }

    static String transportPath(Map<String, String> q, String uriPath) {
        String path = q.get("path");
        if (path != null && path.length() > 0) return path;
        if (uriPath != null && uriPath.length() > 0) return urlDecode(uriPath);
        return "/";
    }

    static JSONObject node(String name, String type, String server, int port, String link, JSONObject outbound) throws Exception {
        JSONObject n = new JSONObject();
        n.put("name", name != null && name.length() > 0 ? name : (type + " " + server + ":" + port));
        n.put("type", type);
        n.put("server", server);
        n.put("port", port);
        n.put("link", link);
        n.put("outbound", outbound.toString());
        n.put("latency", -1);
        return n;
    }

    static JSONObject nodeEndpoint(String name, String type, String server, int port, String link, JSONObject outbound) throws Exception {
        JSONObject n = node(name, type, server, port, link, outbound);
        n.put("endpoint", true);
        return n;
    }

    static String firstOf(Map<String, String> q, String... keys) {
        for (String k : keys) {
            String v = q.get(k);
            if (v != null && v.length() > 0) return v;
        }
        return null;
    }

    static JSONArray csvArray(String s) {
        JSONArray a = new JSONArray();
        if (s == null) return a;
        for (String part : s.split(",")) {
            String t = part.trim();
            if (t.length() > 0) a.put(t);
        }
        return a;
    }

    public static JSONObject parseLink(String link) {
        link = link.trim();
        try {
            if (link.startsWith("vmess://")) return parseVmess(link);
            if (link.startsWith("ss://")) return parseSs(link);
            if (link.startsWith("tailscale://")) return parseTailscale(link);
            if (link.startsWith("mierus://")) return parseMierus(link);
            if (link.startsWith("juicity://")) return parseJuicity(link);
            if (link.startsWith("ssr://")) return parseSsr(link);
            UriParts u = parseUri(link);
            if (u == null) return null;
            JSONObject out = new JSONObject();
            out.put("tag", "proxy");
            out.put("server", u.host);
            out.put("server_port", u.port);
            Map<String, String> q = u.query;
            switch (u.scheme) {
                case "vless": {
                    out.put("type", "vless");
                    out.put("uuid", urlDecode(u.userinfo));
                    if (q.get("flow") != null && q.get("flow").length() > 0) out.put("flow", q.get("flow"));
                    String sec = q.get("security");
                    if ("tls".equals(sec)) out.put("tls", tlsObj(q, u.host, false));
                    else if ("reality".equals(sec)) out.put("tls", tlsObj(q, u.host, true));
                    applyTransport(out, q, u.path);
                    return node(u.name, "vless", u.host, u.port, link, out);
                }
                case "trojan": {
                    out.put("type", "trojan");
                    out.put("password", urlDecode(u.userinfo));
                    out.put("tls", tlsObj(q, u.host, false));
                    applyTransport(out, q, u.path);
                    return node(u.name, "trojan", u.host, u.port, link, out);
                }
                case "hysteria2":
                case "hy2": {
                    out.put("type", "hysteria2");
                    out.put("password", urlDecode(u.userinfo));
                    if (q.get("obfs") != null && q.get("obfs").length() > 0) {
                        JSONObject obfs = new JSONObject();
                        obfs.put("type", q.get("obfs"));
                        obfs.put("password", q.get("obfs-password") != null ? q.get("obfs-password") : "");
                        out.put("obfs", obfs);
                    }
                    if (q.get("upmbps") != null) out.put("up_mbps", Integer.parseInt(q.get("upmbps")));
                    if (q.get("downmbps") != null) out.put("down_mbps", Integer.parseInt(q.get("downmbps")));
                    q.put("_no_utls", "1");
                    out.put("tls", tlsObj(q, u.host, false));
                    return node(u.name, "hysteria2", u.host, u.port, link, out);
                }
                case "hysteria":
                case "hy": {
                    out.put("type", "hysteria");
                    if (u.userinfo != null) out.put("auth_str", urlDecode(u.userinfo));
                    if (q.get("upmbps") != null) out.put("up_mbps", Integer.parseInt(q.get("upmbps")));
                    if (q.get("downmbps") != null) out.put("down_mbps", Integer.parseInt(q.get("downmbps")));
                    q.put("_no_utls", "1");
                    out.put("tls", tlsObj(q, u.host, false));
                    return node(u.name, "hysteria", u.host, u.port, link, out);
                }
                case "tuic": {
                    out.put("type", "tuic");
                    String ui = urlDecode(u.userinfo);
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("uuid", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    } else out.put("uuid", ui);
                    if (q.get("congestion_control") != null) out.put("congestion_control", q.get("congestion_control"));
                    if (q.get("udp_relay_mode") != null) out.put("udp_relay_mode", q.get("udp_relay_mode"));
                    q.put("_no_utls", "1");
                    JSONObject tls = tlsObj(q, u.host, false);
                    if (!tls.has("alpn")) {
                        JSONArray a = new JSONArray();
                        a.put("h3");
                        tls.put("alpn", a);
                    }
                    out.put("tls", tls);
                    return node(u.name, "tuic", u.host, u.port, link, out);
                }
                case "anytls": {
                    out.put("type", "anytls");
                    out.put("password", urlDecode(u.userinfo));
                    out.put("tls", tlsObj(q, u.host, false));
                    return node(u.name, "anytls", u.host, u.port, link, out);
                }
                case "socks":
                case "socks5":
                case "socks5h": {
                    out.put("type", "socks");
                    out.put("version", "5");
                    if (u.userinfo != null && u.userinfo.length() > 0) {
                        String ui = urlDecode(u.userinfo);
                        int ci = ui.indexOf(':');
                        if (ci > 0) {
                            out.put("username", ui.substring(0, ci));
                            out.put("password", ui.substring(ci + 1));
                        } else {
                            String dec = b64decode(ui);
                            if (dec != null && dec.contains(":")) {
                                out.put("username", dec.substring(0, dec.indexOf(':')));
                                out.put("password", dec.substring(dec.indexOf(':') + 1));
                            } else out.put("username", ui);
                        }
                    }
                    return node(u.name, "socks", u.host, u.port, link, out);
                }
                case "http":
                case "https": {
                    // only treat as proxy node if it has userinfo or explicit proxy marker
                    if (u.userinfo == null) return null;
                    out.put("type", "http");
                    String ui = urlDecode(u.userinfo);
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("username", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    } else out.put("username", ui);
                    if (u.scheme.equals("https")) out.put("tls", tlsObj(q, u.host, false));
                    return node(u.name, "http", u.host, u.port, link, out);
                }
                case "naive+https":
                case "naive": {
                    out.put("type", "naive");
                    String ui = urlDecode(u.userinfo);
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("username", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    }
                    q.put("_no_utls", "1");
                    out.put("tls", tlsObj(q, u.host, false));
                    return node(u.name, "naive", u.host, u.port, link, out);
                }
                case "shadowtls":
                case "shadow-tls": {
                    out.put("type", "shadowtls");
                    int ver = 3;
                    String vs = firstOf(q, "version", "ver");
                    if (vs != null) ver = Integer.parseInt(vs);
                    out.put("version", ver);
                    if (u.userinfo != null && u.userinfo.length() > 0)
                        out.put("password", urlDecode(u.userinfo));
                    else if (q.get("password") != null) out.put("password", q.get("password"));
                    out.put("tls", tlsObj(q, u.host, false));
                    // Optional inner Shadowsocks: ?method=..&ss-password=..
                    String method = q.get("method");
                    if (method != null && method.length() > 0) {
                        JSONObject stls = new JSONObject(out.toString());
                        stls.put("tag", "shadowtls-out");
                        JSONObject ss = new JSONObject();
                        ss.put("tag", "proxy");
                        ss.put("type", "shadowsocks");
                        ss.put("server", u.host);
                        ss.put("server_port", u.port);
                        ss.put("method", method);
                        ss.put("password", firstOf(q, "ss-password", "ss_password") != null
                                ? firstOf(q, "ss-password", "ss_password") : "");
                        ss.put("detour", "shadowtls-out");
                        JSONObject n = node(u.name, "shadowtls+ss", u.host, u.port, link, ss);
                        JSONArray extra = new JSONArray();
                        extra.put(stls);
                        n.put("extra_outbounds", extra.toString());
                        return n;
                    }
                    return node(u.name, "shadowtls", u.host, u.port, link, out);
                }
                case "snell": {
                    out.put("type", "snell");
                    int ver = 4;
                    String vs = firstOf(q, "version", "ver");
                    if (vs != null) ver = Integer.parseInt(vs);
                    if (ver != 4 && ver != 6) ver = 4;
                    out.put("version", ver);
                    String psk = firstOf(q, "psk", "password");
                    if (psk == null && u.userinfo != null) psk = urlDecode(u.userinfo);
                    if (psk != null) out.put("psk", psk);
                    if (q.get("userkey") != null) out.put("userkey", q.get("userkey"));
                    if (ver == 4) {
                        String obfs = firstOf(q, "obfs", "obfs-mode", "obfs_mode");
                        if (obfs != null && !obfs.equals("none")) {
                            out.put("obfs_mode", obfs);
                            String oh = firstOf(q, "obfs-host", "obfs_host", "host");
                            if (oh != null) out.put("obfs_host", oh);
                        }
                    } else if (q.get("mode") != null) {
                        out.put("mode", q.get("mode"));
                    }
                    return node(u.name, "snell", u.host, u.port, link, out);
                }
                case "ssh": {
                    out.put("type", "ssh");
                    String ui = u.userinfo != null ? urlDecode(u.userinfo) : "";
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("user", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    } else if (ui.length() > 0) out.put("user", ui);
                    if (q.get("user") != null) out.put("user", q.get("user"));
                    if (q.get("username") != null) out.put("user", q.get("username"));
                    if (q.get("password") != null) out.put("password", q.get("password"));
                    String pk = firstOf(q, "private-key", "private_key", "privatekey");
                    if (pk != null) {
                        String dec = b64decode(pk);
                        out.put("private_key", dec != null && dec.contains("PRIVATE KEY") ? dec : pk);
                    }
                    if (q.get("private-key-passphrase") != null)
                        out.put("private_key_passphrase", q.get("private-key-passphrase"));
                    String hk = firstOf(q, "hk", "host-key", "host_key", "fingerprint");
                    if (hk != null) out.put("host_key", csvArray(hk));
                    return node(u.name, "ssh", u.host, u.port, link, out);
                }
                case "wireguard":
                case "wg": {
                    out.remove("server");
                    out.remove("server_port");
                    out.put("type", "wireguard");
                    String priv = firstOf(q, "private-key", "private_key", "privatekey", "secret-key");
                    if (priv == null && u.userinfo != null) priv = urlDecode(u.userinfo);
                    if (priv == null) return null;
                    out.put("private_key", priv);
                    String addr = firstOf(q, "address", "addresses", "local-address", "ip");
                    if (addr == null) addr = "10.0.0.2/32";
                    JSONArray addrs = new JSONArray();
                    for (String a : addr.split(",")) {
                        a = a.trim();
                        if (a.length() == 0) continue;
                        if (!a.contains("/")) a += a.contains(":") ? "/128" : "/32";
                        addrs.put(a);
                    }
                    String ip6 = q.get("ipv6");
                    if (ip6 != null && ip6.length() > 0) addrs.put(ip6.contains("/") ? ip6 : ip6 + "/128");
                    out.put("address", addrs);
                    if (q.get("mtu") != null) out.put("mtu", Integer.parseInt(q.get("mtu")));
                    String pub = firstOf(q, "public-key", "public_key", "publickey", "peer-public-key");
                    if (pub == null) return null;
                    JSONObject peer = new JSONObject();
                    peer.put("address", u.host);
                    peer.put("port", u.port);
                    peer.put("public_key", pub);
                    String psk = firstOf(q, "pre-shared-key", "presharedkey", "pre_shared_key", "psk");
                    if (psk != null) peer.put("pre_shared_key", psk);
                    String allowed = firstOf(q, "allowed-ips", "allowed_ips", "allowedips");
                    peer.put("allowed_ips", allowed != null ? csvArray(allowed) : csvArray("0.0.0.0/0,::/0"));
                    String reserved = q.get("reserved");
                    if (reserved != null && reserved.length() > 0) {
                        JSONArray r = new JSONArray();
                        for (String part : reserved.split("[,\\[\\]]")) {
                            part = part.trim();
                            if (part.length() > 0) r.put(Integer.parseInt(part));
                        }
                        if (r.length() > 0) peer.put("reserved", r);
                    }
                    String ka = firstOf(q, "keepalive", "persistent-keepalive", "persistent_keepalive_interval");
                    if (ka != null) peer.put("persistent_keepalive_interval", Integer.parseInt(ka));
                    JSONArray peers = new JSONArray();
                    peers.put(peer);
                    out.put("peers", peers);
                    return nodeEndpoint(u.name, "wireguard", u.host, u.port, link, out);
                }
                case "openconnect":
                case "anyconnect":
                case "ocserv": {
                    out.remove("server");
                    out.remove("server_port");
                    out.put("type", "openconnect");
                    StringBuilder srv = new StringBuilder("https://");
                    srv.append(u.host.contains(":") ? "[" + u.host + "]" : u.host);
                    if (u.port != 443) srv.append(":").append(u.port);
                    if (u.path != null && u.path.length() > 1) srv.append(u.path);
                    out.put("server", srv.toString());
                    String flavor = firstOf(q, "flavor", "protocol", "type");
                    if (flavor == null && u.scheme.equals("anyconnect")) flavor = "anyconnect";
                    if (flavor != null) out.put("flavor", flavor.toLowerCase());
                    String ui = u.userinfo != null ? urlDecode(u.userinfo) : "";
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("username", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    } else if (ui.length() > 0) out.put("username", ui);
                    if (q.get("username") != null) out.put("username", q.get("username"));
                    if (q.get("password") != null) out.put("password", q.get("password"));
                    String ag = firstOf(q, "auth-group", "auth_group", "group");
                    if (ag != null) out.put("auth_group", ag);
                    if (q.get("cookie") != null) out.put("cookie", q.get("cookie"));
                    JSONObject tls = new JSONObject();
                    boolean hasTls = false;
                    if ("1".equals(q.get("insecure")) || "true".equals(q.get("allowInsecure"))) {
                        tls.put("insecure", true);
                        hasTls = true;
                    }
                    String sni = firstOf(q, "sni", "server-name");
                    if (sni != null) { tls.put("server_name", sni); hasTls = true; }
                    String fp = firstOf(q, "servercert", "peer-fingerprint", "fingerprint");
                    if (fp != null) { tls.put("peer_fingerprint", fp); hasTls = true; }
                    if (hasTls) out.put("tls", tls);
                    return nodeEndpoint(u.name, "openconnect", u.host, u.port, link, out);
                }
                case "openvpn":
                case "ovpn": {
                    out.put("type", "openvpn-client");
                    String ui = u.userinfo != null ? urlDecode(u.userinfo) : "";
                    int ci = ui.indexOf(':');
                    if (ci > 0) {
                        out.put("username", ui.substring(0, ci));
                        out.put("password", ui.substring(ci + 1));
                    } else if (ui.length() > 0) out.put("username", ui);
                    if (q.get("username") != null) out.put("username", q.get("username"));
                    if (q.get("password") != null) out.put("password", q.get("password"));
                    String proto = firstOf(q, "proto", "network", "protocol");
                    out.put("network", proto != null && proto.toLowerCase().startsWith("tcp") ? "tcp" : "udp");
                    if (q.get("cipher") != null) {
                        JSONArray dc = new JSONArray();
                        dc.put(q.get("cipher"));
                        out.put("data_ciphers", dc);
                    }
                    if (q.get("auth") != null) out.put("auth", q.get("auth"));
                    JSONObject tls = new JSONObject();
                    boolean hasTls = false;
                    String ca = firstOf(q, "ca", "certificate", "ca-cert");
                    if (ca != null) {
                        String dec = b64decode(ca);
                        tls.put("certificate", dec != null && dec.contains("BEGIN") ? dec : ca);
                        hasTls = true;
                    }
                    String cert = firstOf(q, "cert", "client-cert");
                    if (cert != null) {
                        String dec = b64decode(cert);
                        tls.put("client_certificate", dec != null && dec.contains("BEGIN") ? dec : cert);
                        hasTls = true;
                    }
                    String fp = firstOf(q, "peer-fingerprint", "fingerprint", "tls-remote");
                    if (fp != null) { tls.put("peer_fingerprint", fp); hasTls = true; }
                    String key = firstOf(q, "key", "client-key");
                    if (key != null) {
                        String dec = b64decode(key);
                        tls.put("client_key", dec != null && dec.contains("BEGIN") ? dec : key);
                        hasTls = true;
                    }
                    out.put("tls", tls);
                    return nodeEndpoint(u.name, "openvpn", u.host, u.port, link, out);
                }
                default:
                    return null;
            }
        } catch (Exception e) {
            return null;
        }
    }

    static JSONObject parseVmess(String link) throws Exception {
        String body = link.substring("vmess://".length());
        int hi = body.indexOf('#');
        if (hi >= 0) body = body.substring(0, hi);
        String json = b64decode(body);
        if (json == null) return null;
        JSONObject v = new JSONObject(json);
        JSONObject out = new JSONObject();
        out.put("tag", "proxy");
        out.put("type", "vmess");
        String host = v.optString("add");
        int port = v.optInt("port");
        out.put("server", host);
        out.put("server_port", port);
        out.put("uuid", v.optString("id"));
        out.put("security", v.optString("scy", "auto"));
        out.put("alter_id", v.optInt("aid", 0));
        Map<String, String> q = new HashMap<>();
        q.put("type", v.optString("net", "tcp"));
        q.put("path", v.optString("path", "/"));
        q.put("host", v.optString("host", ""));
        q.put("sni", v.optString("sni", ""));
        if ("tls".equals(v.optString("tls"))) out.put("tls", tlsObj(q, host, false));
        applyTransport(out, q);
        return node(v.optString("ps"), "vmess", host, port, link, out);
    }

    static JSONObject parseSs(String link) throws Exception {
        String body = link.substring("ss://".length());
        String name = null;
        int hi = body.indexOf('#');
        if (hi >= 0) { name = urlDecode(body.substring(hi + 1)); body = body.substring(0, hi); }
        String plugin = null;
        int qi = body.indexOf('?');
        if (qi >= 0) {
            Map<String, String> q = parseQuery(body.substring(qi + 1));
            plugin = q.get("plugin");
            body = body.substring(0, qi);
        }
        String method, password, host;
        int port;
        int at = body.lastIndexOf('@');
        if (at >= 0) {
            String ui = body.substring(0, at);
            String dec = b64decode(ui);
            if (dec != null && dec.contains(":")) ui = dec;
            else ui = urlDecode(ui);
            int ci = ui.indexOf(':');
            method = ui.substring(0, ci);
            password = ui.substring(ci + 1);
            String hp = body.substring(at + 1);
            if (hp.startsWith("[")) {
                int end = hp.indexOf(']');
                host = hp.substring(1, end);
                port = Integer.parseInt(hp.substring(end + 2));
            } else {
                int ci2 = hp.lastIndexOf(':');
                host = hp.substring(0, ci2);
                port = Integer.parseInt(hp.substring(ci2 + 1));
            }
        } else {
            String dec = b64decode(body);
            if (dec == null) return null;
            // method:password@host:port
            int at2 = dec.lastIndexOf('@');
            String ui = dec.substring(0, at2);
            int ci = ui.indexOf(':');
            method = ui.substring(0, ci);
            password = ui.substring(ci + 1);
            String hp = dec.substring(at2 + 1);
            int ci2 = hp.lastIndexOf(':');
            host = hp.substring(0, ci2);
            port = Integer.parseInt(hp.substring(ci2 + 1));
        }
        JSONObject out = new JSONObject();
        out.put("tag", "proxy");
        out.put("type", "shadowsocks");
        out.put("server", host);
        out.put("server_port", port);
        out.put("method", method);
        out.put("password", password);
        if (plugin != null && plugin.length() > 0) {
            String[] parts = plugin.split(";", 2);
            if (parts[0].equals("shadow-tls")) {
                Map<String, String> opts = new HashMap<>();
                if (parts.length > 1) {
                    for (String kv : parts[1].split(";")) {
                        int eq = kv.indexOf('=');
                        if (eq > 0) opts.put(kv.substring(0, eq), kv.substring(eq + 1));
                    }
                }
                JSONObject stls = new JSONObject();
                stls.put("tag", "shadowtls-out");
                stls.put("type", "shadowtls");
                stls.put("server", host);
                stls.put("server_port", port);
                stls.put("version", opts.get("version") != null ? Integer.parseInt(opts.get("version")) : 3);
                if (opts.get("password") != null) stls.put("password", opts.get("password"));
                Map<String, String> sq = new HashMap<>();
                sq.put("sni", opts.get("host"));
                stls.put("tls", tlsObj(sq, host, false));
                out.put("detour", "shadowtls-out");
                JSONObject n = node(name, "shadowtls+ss", host, port, link, out);
                JSONArray extra = new JSONArray();
                extra.put(stls);
                n.put("extra_outbounds", extra.toString());
                return n;
            }
            out.put("plugin", parts[0]);
            if (parts.length > 1) out.put("plugin_opts", parts[1]);
        }
        return node(name, "shadowsocks", host, port, link, out);
    }

    static JSONObject parseTailscale(String link) throws Exception {
        String rest = link.substring("tailscale://".length());
        String name = null;
        int hi = rest.indexOf('#');
        if (hi >= 0) { name = urlDecode(rest.substring(hi + 1)); rest = rest.substring(0, hi); }
        Map<String, String> q = new HashMap<>();
        int qi = rest.indexOf('?');
        if (qi >= 0) { q = parseQuery(rest.substring(qi + 1)); rest = rest.substring(0, qi); }
        String authKey = firstOf(q, "auth-key", "auth_key", "authkey", "key");
        if (authKey == null) {
            String body = rest.replaceAll("/+$", "");
            int at = body.lastIndexOf('@');
            if (at >= 0) body = body.substring(0, at);
            if (body.length() > 0) authKey = urlDecode(body);
        }
        JSONObject out = new JSONObject();
        out.put("tag", "proxy");
        out.put("type", "tailscale");
        if (authKey != null) out.put("auth_key", authKey);
        String host = firstOf(q, "hostname", "host-name", "name");
        if (host != null) out.put("hostname", host);
        String ctrl = firstOf(q, "control-url", "control_url", "login-server");
        if (ctrl != null) out.put("control_url", ctrl);
        String exit = firstOf(q, "exit-node", "exit_node");
        if (exit != null) out.put("exit_node", exit);
        if ("true".equals(q.get("ephemeral")) || "1".equals(q.get("ephemeral"))) out.put("ephemeral", true);
        if ("true".equals(q.get("accept-routes")) || "1".equals(q.get("accept-routes"))) out.put("accept_routes", true);
        return nodeEndpoint(name != null ? name : "tailscale", "tailscale", "tailscale", 0, link, out);
    }

    /** WireGuard .conf text ([Interface]/[Peer]) */
    static JSONObject parseWireGuardConf(String text) {
        try {
            Map<String, String> iface = new HashMap<>();
            List<Map<String, String>> peersRaw = new ArrayList<>();
            Map<String, String> cur = null;
            for (String raw : text.split("\n")) {
                String line = raw.trim();
                if (line.startsWith("#") || line.startsWith(";") || line.length() == 0) continue;
                if (line.equalsIgnoreCase("[Interface]")) { cur = iface; continue; }
                if (line.equalsIgnoreCase("[Peer]")) { cur = new HashMap<>(); peersRaw.add(cur); continue; }
                int eq = line.indexOf('=');
                if (cur != null && eq > 0)
                    cur.put(line.substring(0, eq).trim().toLowerCase(), line.substring(eq + 1).trim());
            }
            if (!iface.containsKey("privatekey") || peersRaw.isEmpty()) return null;
            JSONObject out = new JSONObject();
            out.put("tag", "proxy");
            out.put("type", "wireguard");
            out.put("private_key", iface.get("privatekey"));
            JSONArray addrs = new JSONArray();
            String addr = iface.get("address");
            if (addr != null) for (String a : addr.split(",")) {
                a = a.trim();
                if (a.length() > 0) addrs.put(a.contains("/") ? a : a + (a.contains(":") ? "/128" : "/32"));
            }
            if (addrs.length() == 0) addrs.put("10.0.0.2/32");
            out.put("address", addrs);
            if (iface.get("mtu") != null) out.put("mtu", Integer.parseInt(iface.get("mtu")));
            JSONArray peers = new JSONArray();
            String firstHost = "";
            int firstPort = 0;
            for (Map<String, String> p : peersRaw) {
                JSONObject peer = new JSONObject();
                String ep = p.get("endpoint");
                if (ep != null) {
                    int ci = ep.lastIndexOf(':');
                    String h = ep.substring(0, ci).replaceAll("^\\[|\\]$", "");
                    int port = Integer.parseInt(ep.substring(ci + 1));
                    peer.put("address", h);
                    peer.put("port", port);
                    if (firstHost.length() == 0) { firstHost = h; firstPort = port; }
                }
                if (p.get("publickey") != null) peer.put("public_key", p.get("publickey"));
                if (p.get("presharedkey") != null) peer.put("pre_shared_key", p.get("presharedkey"));
                peer.put("allowed_ips", p.get("allowedips") != null ? csvArray(p.get("allowedips")) : csvArray("0.0.0.0/0,::/0"));
                if (p.get("persistentkeepalive") != null)
                    peer.put("persistent_keepalive_interval", Integer.parseInt(p.get("persistentkeepalive")));
                peers.put(peer);
            }
            out.put("peers", peers);
            return nodeEndpoint("wireguard " + firstHost, "wireguard", firstHost, firstPort, "", out);
        } catch (Exception e) {
            return null;
        }
    }

    /** OpenVPN .ovpn text */
    static JSONObject parseOvpn(String text) {
        try {
            String host = null, proto = "udp", cipher = null, auth = null;
            int port = 1194;
            String username = null, password = null;
            Map<String, String> blocks = new HashMap<>();
            String[] lines = text.split("\n");
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.startsWith("<") && line.endsWith(">") && !line.startsWith("</")) {
                    String tag = line.substring(1, line.length() - 1).toLowerCase();
                    StringBuilder sb = new StringBuilder();
                    while (++i < lines.length && !lines[i].trim().equalsIgnoreCase("</" + tag + ">"))
                        sb.append(lines[i]).append("\n");
                    blocks.put(tag, sb.toString().trim());
                    continue;
                }
                if (line.startsWith("#") || line.startsWith(";") || line.length() == 0) continue;
                String[] parts = line.split("\\s+");
                String key = parts[0].toLowerCase();
                if (key.equals("remote") && parts.length >= 2 && host == null) {
                    host = parts[1];
                    if (parts.length >= 3) port = Integer.parseInt(parts[2]);
                    if (parts.length >= 4) proto = parts[3];
                } else if (key.equals("proto") && parts.length >= 2) proto = parts[1];
                else if (key.equals("port") && parts.length >= 2) port = Integer.parseInt(parts[1]);
                else if (key.equals("cipher") && parts.length >= 2) cipher = parts[1];
                else if (key.equals("data-ciphers") && parts.length >= 2) cipher = parts[1].split(":")[0];
                else if (key.equals("auth") && parts.length >= 2) auth = parts[1];
                else if (key.equals("auth-user-pass") && parts.length == 1 && blocks.containsKey("auth-user-pass")) {
                    String[] up = blocks.get("auth-user-pass").split("\n");
                    if (up.length >= 1) username = up[0].trim();
                    if (up.length >= 2) password = up[1].trim();
                }
            }
            if (blocks.containsKey("auth-user-pass") && username == null) {
                String[] up = blocks.get("auth-user-pass").split("\n");
                if (up.length >= 1) username = up[0].trim();
                if (up.length >= 2) password = up[1].trim();
            }
            if (host == null) return null;
            JSONObject out = new JSONObject();
            out.put("tag", "proxy");
            out.put("type", "openvpn-client");
            out.put("server", host);
            out.put("server_port", port);
            out.put("network", proto.toLowerCase().startsWith("tcp") ? "tcp" : "udp");
            if (username != null && username.length() > 0) out.put("username", username);
            if (password != null && password.length() > 0) out.put("password", password);
            if (cipher != null) {
                JSONArray dc = new JSONArray();
                dc.put(cipher);
                out.put("data_ciphers", dc);
            }
            if (auth != null && !auth.equalsIgnoreCase("none")) out.put("auth", auth);
            JSONObject tls = new JSONObject();
            boolean hasTls = false;
            if (blocks.get("ca") != null) { tls.put("certificate", blocks.get("ca")); hasTls = true; }
            if (blocks.get("cert") != null) { tls.put("client_certificate", blocks.get("cert")); hasTls = true; }
            if (blocks.get("key") != null) { tls.put("client_key", blocks.get("key")); hasTls = true; }
            String wrapType = null, wrapKey = null;
            if (blocks.get("tls-auth") != null) { wrapType = "tls_auth"; wrapKey = blocks.get("tls-auth"); }
            else if (blocks.get("tls-crypt") != null) { wrapType = "tls_crypt"; wrapKey = blocks.get("tls-crypt"); }
            else if (blocks.get("tls-crypt-v2") != null) { wrapType = "tls_crypt_v2"; wrapKey = blocks.get("tls-crypt-v2"); }
            else if (blocks.get("static") != null) { wrapType = "tls_auth"; wrapKey = blocks.get("static"); }
            if (wrapType != null) {
                JSONObject wrap = new JSONObject();
                wrap.put("type", wrapType);
                wrap.put("key", wrapKey);
                tls.put("control_wrap", wrap);
                hasTls = true;
            }
            out.put("tls", tls);
            return nodeEndpoint("openvpn " + host, "openvpn", host, port, "", out);
        } catch (Exception e) {
            return null;
        }
    }

    /** Parse any subscription / pasted text into nodes. Returns list (may be empty). */
    public static List<JSONObject> parseText(String text) {
        List<JSONObject> result = new ArrayList<>();
        if (text == null) return result;
        String trimmed = text.trim();
        // AmneziaWG .conf (WireGuard conf + Jc/S1/H1... obfuscation params)
        if (trimmed.contains("[Interface]") && trimmed.contains("[Peer]") && hasAwgParams(trimmed)) {
            JSONObject n = null;
            try { n = parseAmneziaConf(trimmed); } catch (Exception ignored) {}
            if (n != null) { result.add(n); return result; }
        }
        // WireGuard .conf
        if (trimmed.contains("[Interface]") && trimmed.contains("[Peer]")) {
            JSONObject n = parseWireGuardConf(trimmed);
            if (n != null) { result.add(n); return result; }
        }
        // OpenVPN .ovpn
        if (trimmed.contains("remote ") && (trimmed.contains("client") || trimmed.contains("<ca>") || trimmed.contains("dev tun"))) {
            JSONObject n = parseOvpn(trimmed);
            if (n != null) { result.add(n); return result; }
        }
        // TrustTunnel endpoint TOML
        if (trimmed.contains("[endpoint]") && trimmed.contains("hostname")) {
            JSONObject n = null;
            try { n = parseTrustTunnelToml(trimmed); } catch (Exception ignored) {}
            if (n != null) { result.add(n); return result; }
        }
        // usque (MASQUE/WARP) config.json pasted as-is
        if (trimmed.startsWith("{") && trimmed.contains("endpoint_pub_key")
                && trimmed.contains("private_key")) {
            JSONObject n = null;
            try { n = parseUsqueConfig(trimmed); } catch (Exception ignored) {}
            if (n != null) { result.add(n); return result; }
        }
        // sing-box JSON config
        if (trimmed.startsWith("{")) {
            try {
                JSONObject root = new JSONObject(trimmed);
                JSONArray outs = root.optJSONArray("outbounds");
                if (outs != null) {
                    for (int i = 0; i < outs.length(); i++) {
                        JSONObject o = outs.getJSONObject(i);
                        String type = o.optString("type");
                        if (type.equals("direct") || type.equals("block") || type.equals("selector")
                                || type.equals("urltest") || type.equals("dns")) continue;
                        if (!o.has("server")) continue;
                        JSONObject copy = new JSONObject(o.toString());
                        String nm = copy.optString("tag", type);
                        copy.put("tag", "proxy");
                        result.add(node(nm, type, copy.optString("server"), copy.optInt("server_port"), "", copy));
                    }
                }
                JSONArray eps = root.optJSONArray("endpoints");
                if (eps != null) {
                    for (int i = 0; i < eps.length(); i++) {
                        JSONObject o = eps.getJSONObject(i);
                        String type = o.optString("type");
                        if (type.equals("openvpn-server")) continue;
                        JSONObject copy = new JSONObject(o.toString());
                        String nm = copy.optString("tag", type);
                        copy.put("tag", "proxy");
                        String srv = copy.optString("server", type);
                        int prt = copy.optInt("server_port");
                        if (type.equals("wireguard")) {
                            JSONArray peers = copy.optJSONArray("peers");
                            if (peers != null && peers.length() > 0) {
                                srv = peers.getJSONObject(0).optString("address", srv);
                                prt = peers.getJSONObject(0).optInt("port", prt);
                            }
                        }
                        result.add(nodeEndpoint(nm, type, srv, prt, "", copy));
                    }
                }
                if (!result.isEmpty()) return result;
            } catch (Exception ignored) {}
        }
        // clash yaml
        if (trimmed.contains("proxies:")) {
            List<JSONObject> clash = parseClashYaml(trimmed);
            if (!clash.isEmpty()) return clash;
        }
        // maybe base64 whole body
        String candidate = trimmed.replaceAll("\\s", "");
        if (!candidate.contains("://") && candidate.length() > 20) {
            String dec = b64decode(candidate);
            if (dec != null && dec.contains("://")) trimmed = dec;
        }
        Pattern p = Pattern.compile("(vless|vmess|trojan|ssr|mierus|juicity|ss|hysteria2|hy2|hysteria|hy|tuic|anytls|socks5|socks|naive|shadowtls|shadow-tls|snell|ssh|wireguard|wg|openconnect|anyconnect|openvpn|ovpn|tailscale)://[^\\s\"'<>]+");
        Matcher m = p.matcher(trimmed);
        while (m.find()) {
            JSONObject n = parseLink(m.group());
            if (n != null) result.add(n);
        }
        return result;
    }

    static final String[] SUPPORTED_SCHEMES = {"vless", "vmess", "trojan", "ss", "hysteria2", "hy2",
            "hysteria", "hy", "tuic", "anytls", "socks5", "socks", "socks5h", "naive", "naive+https",
            "shadowtls", "shadow-tls", "snell", "ssh", "wireguard", "wg", "openconnect", "anyconnect",
            "ocserv", "openvpn", "ovpn", "tailscale", "http", "https",
            "mierus", "juicity", "ssr"};

    static boolean isSupportedScheme(String s) {
        for (String x : SUPPORTED_SCHEMES) if (x.equals(s)) return true;
        return false;
    }

    /** Schemes present in text that the official sing-box core cannot run. */
    public static List<String> unsupportedSchemes(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        Matcher m = Pattern.compile("([a-zA-Z][a-zA-Z0-9+.-]*)://").matcher(text);
        while (m.find()) {
            String s = m.group(1).toLowerCase();
            if (!isSupportedScheme(s) && !out.contains(s)) out.add(s);
        }
        return out;
    }

    /** Human-readable reason an import produced no (or fewer) nodes. */
    public static String diagnoseImport(String text) {
        if (text == null || text.trim().length() == 0) return "内容为空，没有可导入的东西。";
        String t = text.trim();
        if (t.contains("mieru://") && !t.contains("mierus://"))
            return "mieru:// 是 Base64 protobuf 全配置链接，本版解不了。请改用 mierus:// 链接，或在「冷门协议节点」里手动新建 mieru 节点填配置。";
        if (t.contains("tt://") || t.contains("trusttunnel://"))
            return "TrustTunnel 的 tt:// 深链本版解不了。请粘贴 endpoint 的 TOML 配置文本导入，或在「冷门协议节点」里手动新建 trusttunnel 节点。注意 endpoint 地址要填 IP、并带 certificate 或开启 skip_verification。";
        if (t.contains("vpn://"))
            return "vpn:// 是 Amnezia 的压缩配置链接，本版解不了。请在 Amnezia 客户端导出 .conf 文本后粘贴导入。";
        if (t.contains("ssr://")) {
            String err = ssrLinkError(t.substring(t.indexOf("ssr://")).split("\\s")[0]);
            if (err != null) return err;
        }
        if (t.contains("mierus://") && !t.contains("port="))
            return "缺字段：mierus:// 链接缺少 port 参数（服务器端口），链接可能复制不全。";
        if (t.contains("juicity://")) {
            String rest = t.substring(t.indexOf("juicity://") + 10).split("[\\s?#]")[0];
            if (rest.indexOf('@') < 0 || rest.indexOf(':') < 0 || rest.indexOf(':') > rest.indexOf('@'))
                return "缺字段：juicity:// 链接应为 juicity://uuid:password@host:port，UUID 或密码缺失。";
        }
        List<String> bad = unsupportedSchemes(t);
        if (!bad.isEmpty()) {
            StringBuilder sb = new StringBuilder("协议不支持：");
            for (int i = 0; i < bad.size(); i++) {
                if (i > 0) sb.append("、");
                sb.append(bad.get(i));
            }
            sb.append("。这些协议本版不支持，导入时已忽略。");
            return sb.toString();
        }
        Matcher m = Pattern.compile("([a-zA-Z][a-zA-Z0-9+.-]*)://([^\\s\"'<>]+)").matcher(t);
        if (m.find()) {
            String scheme = m.group(1).toLowerCase();
            String rest = m.group(2);
            int hash = rest.indexOf('#');
            if (hash >= 0) rest = rest.substring(0, hash);
            int q = rest.indexOf('?');
            String beforeQ = q >= 0 ? rest.substring(0, q) : rest;
            int slash = beforeQ.indexOf('/');
            if (slash >= 0) beforeQ = beforeQ.substring(0, slash);
            boolean needUser = scheme.equals("vless") || scheme.equals("trojan") || scheme.equals("tuic")
                    || scheme.equals("anytls") || scheme.equals("hysteria2") || scheme.equals("hy2");
            if (needUser && beforeQ.indexOf('@') < 0)
                return "缺字段：" + scheme + " 链接缺少 UUID/密码（@ 前面那段），链接可能复制不全。";
            String hostport = beforeQ.substring(beforeQ.lastIndexOf('@') + 1);
            if (hostport.length() == 0)
                return "缺字段：" + scheme + " 链接缺少服务器地址。";
            int ci = hostport.lastIndexOf(':');
            if (ci > 0) {
                try {
                    int port = Integer.parseInt(hostport.substring(ci + 1));
                    if (port < 1 || port > 65535) return "格式不对：端口 " + port + " 不在 1-65535 范围。";
                } catch (NumberFormatException e) {
                    return "格式不对：端口不是数字（" + hostport.substring(ci + 1) + "），链接可能复制不全。";
                }
            }
            if (scheme.equals("vmess")) {
                String dec = b64decode(rest);
                if (dec == null || !dec.contains("\"add\""))
                    return "格式不对：vmess 链接的 Base64 内容解不开或缺服务器字段（add）。";
            }
            return "链接识别到了（" + scheme + "），但解析失败：字段可能不全或格式不标准，检查链接是否复制完整。";
        }
        if (t.contains("proxies:"))
            return "识别到 Clash YAML，但 proxies 里没解析出可用节点（协议可能不受支持或字段不全）。";
        if (t.startsWith("{"))
            return "识别到 JSON，但里面没有可用的 outbounds/endpoints 节点。";
        String candidate = t.replaceAll("\\s", "");
        if (candidate.length() > 20) {
            String dec = b64decode(candidate);
            if (dec == null) return "格式不对：看起来像 Base64，但解码失败，内容可能复制不全。";
            if (!dec.contains("://")) return "格式不对：Base64 解开后里面没有节点链接。";
        }
        return "格式不对：没找到节点链接。支持分享链接（含 mierus/juicity/ssr）、Base64 订阅内容、Clash YAML、sing-box JSON、WireGuard/AmneziaWG .conf、OpenVPN .ovpn、TrustTunnel TOML、usque config.json。";
    }

    // Minimal Clash YAML proxies parser (block style, common fields)
    static List<JSONObject> parseClashYaml(String yaml) {
        List<JSONObject> result = new ArrayList<>();
        String[] lines = yaml.split("\n");
        boolean inProxies = false;
        Map<String, String> cur = null;
        String section = "";
        List<Map<String, String>> items = new ArrayList<>();
        for (String raw : lines) {
            String line = raw.replace("\t", "  ");
            if (line.matches("^proxies:\\s*$")) { inProxies = true; continue; }
            if (inProxies && line.matches("^[a-zA-Z-]+:.*") && !line.startsWith(" ")) break;
            if (!inProxies) continue;
            String t = line.trim();
            if (t.startsWith("- ")) {
                if (cur != null) items.add(cur);
                cur = new HashMap<>();
                section = "";
                t = t.substring(2).trim();
                if (t.length() == 0) continue;
            }
            if (cur == null) continue;
            int ci = t.indexOf(':');
            if (ci < 0) continue;
            String key = t.substring(0, ci).trim();
            String val = t.substring(ci + 1).trim().replaceAll("^['\"]|['\"]$", "");
            if (val.length() == 0) { section = key; continue; }
            if (section.length() > 0 && (line.startsWith("      ") || line.startsWith("        "))) {
                cur.put(section + "." + key, val);
            } else {
                section = "";
                cur.put(key, val);
            }
        }
        if (cur != null) items.add(cur);
        for (Map<String, String> it : items) {
            try {
                String type = it.get("type");
                String server = it.get("server");
                if (type == null || server == null) continue;
                int port = Integer.parseInt(it.get("port"));
                JSONObject out = new JSONObject();
                out.put("tag", "proxy");
                out.put("server", server);
                out.put("server_port", port);
                Map<String, String> q = new HashMap<>();
                q.put("sni", firstNonNull(it.get("sni"), it.get("servername")));
                if ("true".equals(it.get("skip-cert-verify"))) q.put("insecure", "1");
                q.put("type", it.get("network"));
                q.put("path", firstNonNull(it.get("ws-opts.path"), it.get("h2-opts.path")));
                q.put("host", firstNonNull(it.get("ws-opts.headers.Host"), it.get("ws-opts.headers.host")));
                q.put("serviceName", it.get("grpc-opts.grpc-service-name"));
                q.put("fp", it.get("client-fingerprint"));
                String ctype = type.toLowerCase();
                switch (ctype) {
                    case "vless":
                        out.put("type", "vless");
                        out.put("uuid", it.get("uuid"));
                        if (it.get("flow") != null) out.put("flow", it.get("flow"));
                        if (it.containsKey("reality-opts.public-key")) {
                            q.put("pbk", it.get("reality-opts.public-key"));
                            q.put("sid", it.get("reality-opts.short-id"));
                            out.put("tls", tlsObj(q, server, true));
                        } else if ("true".equals(it.get("tls"))) out.put("tls", tlsObj(q, server, false));
                        applyTransport(out, q);
                        break;
                    case "vmess":
                        out.put("type", "vmess");
                        out.put("uuid", it.get("uuid"));
                        out.put("security", it.containsKey("cipher") ? it.get("cipher") : "auto");
                        out.put("alter_id", it.containsKey("alterId") ? Integer.parseInt(it.get("alterId")) : 0);
                        if ("true".equals(it.get("tls"))) out.put("tls", tlsObj(q, server, false));
                        applyTransport(out, q);
                        break;
                    case "trojan":
                        out.put("type", "trojan");
                        out.put("password", it.get("password"));
                        out.put("tls", tlsObj(q, server, false));
                        applyTransport(out, q);
                        break;
                    case "ss":
                        out.put("type", "shadowsocks");
                        out.put("method", it.get("cipher"));
                        out.put("password", it.get("password"));
                        if ("shadow-tls".equals(it.get("plugin"))) {
                            // Convert to ss detour shadowtls chain
                            JSONObject stls = new JSONObject();
                            stls.put("tag", "shadowtls-out");
                            stls.put("type", "shadowtls");
                            stls.put("server", server);
                            stls.put("server_port", port);
                            String v = it.get("plugin-opts.version");
                            stls.put("version", v != null ? Integer.parseInt(v) : 3);
                            if (it.get("plugin-opts.password") != null)
                                stls.put("password", it.get("plugin-opts.password"));
                            Map<String, String> sq = new HashMap<>();
                            sq.put("sni", it.get("plugin-opts.host"));
                            stls.put("tls", tlsObj(sq, server, false));
                            out.put("detour", "shadowtls-out");
                            JSONObject n = node(it.get("name"), "shadowtls+ss", server, port, "", out);
                            JSONArray extra = new JSONArray();
                            extra.put(stls);
                            n.put("extra_outbounds", extra.toString());
                            result.add(n);
                            continue;
                        }
                        break;
                    case "hysteria2":
                        out.put("type", "hysteria2");
                        out.put("password", it.get("password"));
                        if (it.get("obfs") != null) {
                            JSONObject obfs = new JSONObject();
                            obfs.put("type", it.get("obfs"));
                            obfs.put("password", it.get("obfs-password") != null ? it.get("obfs-password") : "");
                            out.put("obfs", obfs);
                        }
                        q.put("_no_utls", "1");
                        out.put("tls", tlsObj(q, server, false));
                        break;
                    case "tuic":
                        out.put("type", "tuic");
                        out.put("uuid", it.get("uuid"));
                        out.put("password", it.get("password"));
                        q.put("_no_utls", "1");
                        out.put("tls", tlsObj(q, server, false));
                        break;
                    case "socks5":
                        out.put("type", "socks");
                        out.put("version", "5");
                        if (it.get("username") != null) out.put("username", it.get("username"));
                        if (it.get("password") != null) out.put("password", it.get("password"));
                        break;
                    case "http":
                        out.put("type", "http");
                        if (it.get("username") != null) out.put("username", it.get("username"));
                        if (it.get("password") != null) out.put("password", it.get("password"));
                        if ("true".equals(it.get("tls"))) out.put("tls", tlsObj(q, server, false));
                        break;
                    case "anytls":
                        out.put("type", "anytls");
                        out.put("password", it.get("password"));
                        out.put("tls", tlsObj(q, server, false));
                        break;
                    case "shadow-tls":
                    case "shadowtls":
                        out.put("type", "shadowtls");
                        out.put("version", it.containsKey("version") ? Integer.parseInt(it.get("version")) : 3);
                        if (it.get("password") != null) out.put("password", it.get("password"));
                        if (q.get("sni") == null && it.get("host") != null) q.put("sni", it.get("host"));
                        out.put("tls", tlsObj(q, server, false));
                        break;
                    case "snell": {
                        out.put("type", "snell");
                        int ver = it.containsKey("version") ? Integer.parseInt(it.get("version")) : 4;
                        if (ver != 4 && ver != 6) ver = 4;
                        out.put("version", ver);
                        if (it.get("psk") != null) out.put("psk", it.get("psk"));
                        if (ver == 4) {
                            String obfs = firstNonNull(it.get("obfs-opts.mode"), it.get("obfs"));
                            if (obfs != null && !obfs.equals("none")) {
                                out.put("obfs_mode", obfs);
                                String oh = firstNonNull(it.get("obfs-opts.host"), it.get("obfs-host"));
                                if (oh != null) out.put("obfs_host", oh);
                            }
                        }
                        break;
                    }
                    case "ssh":
                        out.put("type", "ssh");
                        if (it.get("username") != null) out.put("user", it.get("username"));
                        if (it.get("password") != null) out.put("password", it.get("password"));
                        if (it.get("private-key") != null) out.put("private_key", it.get("private-key"));
                        if (it.get("host-key") != null) out.put("host_key", csvArray(it.get("host-key")));
                        break;
                    case "wireguard": {
                        if (it.containsKey("amnezia-wg-option.jc")
                                || it.containsKey("amnezia-wg-option.s1")) {
                            JSONObject n = clashAmnezia(it, server, port);
                            if (n != null) result.add(n);
                            continue;
                        }
                        out.remove("server");
                        out.remove("server_port");
                        out.put("type", "wireguard");
                        String priv = firstNonNull(it.get("private-key"), it.get("private_key"));
                        if (priv == null) continue;
                        out.put("private_key", priv);
                        JSONArray addrs = new JSONArray();
                        String ip = firstNonNull(it.get("ip"), it.get("address"));
                        if (ip != null) addrs.put(ip.contains("/") ? ip : ip + "/32");
                        if (it.get("ipv6") != null) {
                            String v6 = it.get("ipv6");
                            addrs.put(v6.contains("/") ? v6 : v6 + "/128");
                        }
                        if (addrs.length() == 0) addrs.put("10.0.0.2/32");
                        out.put("address", addrs);
                        if (it.get("mtu") != null) out.put("mtu", Integer.parseInt(it.get("mtu")));
                        JSONObject peer = new JSONObject();
                        peer.put("address", server);
                        peer.put("port", port);
                        String pub = firstNonNull(it.get("public-key"), it.get("public_key"));
                        if (pub == null) continue;
                        peer.put("public_key", pub);
                        String psk = firstNonNull(it.get("pre-shared-key"), it.get("preshared-key"));
                        if (psk != null) peer.put("pre_shared_key", psk);
                        peer.put("allowed_ips", csvArray("0.0.0.0/0,::/0"));
                        if (it.get("reserved") != null) {
                            JSONArray r = new JSONArray();
                            for (String part : it.get("reserved").split("[,\\[\\]]")) {
                                part = part.trim();
                                if (part.length() > 0) r.put(Integer.parseInt(part));
                            }
                            if (r.length() > 0) peer.put("reserved", r);
                        }
                        JSONArray peers = new JSONArray();
                        peers.put(peer);
                        out.put("peers", peers);
                        break;
                    }
                    case "mieru": {
                        String pr = firstNonNull(it.get("port-range"), it.get("port_range"));
                        StringBuilder link = new StringBuilder("mierus://");
                        link.append(it.get("username") != null ? it.get("username") : "").append(":")
                            .append(it.get("password") != null ? it.get("password") : "").append("@")
                            .append(server).append("?port=").append(pr != null ? pr : String.valueOf(port));
                        String transport = firstNonNull(it.get("transport"), it.get("protocol"));
                        if (transport != null) link.append("&protocol=").append(transport.toUpperCase());
                        if (it.get("multiplexing") != null)
                            link.append("&multiplexing=").append(it.get("multiplexing"));
                        if (it.get("handshake-mode") != null)
                            link.append("&handshake-mode=").append(it.get("handshake-mode"));
                        if (it.get("name") != null) link.append("#").append(it.get("name"));
                        JSONObject n = parseMierus(link.toString());
                        if (n != null) result.add(n);
                        continue;
                    }
                    case "juicity": {
                        StringBuilder link = new StringBuilder("juicity://");
                        link.append(it.get("uuid") != null ? it.get("uuid") : "").append(":")
                            .append(it.get("password") != null ? it.get("password") : "").append("@")
                            .append(server).append(":").append(port).append("?");
                        if (it.get("sni") != null) link.append("sni=").append(it.get("sni")).append("&");
                        String cc = firstNonNull(it.get("congestion-control"), it.get("congestion_control"));
                        if (cc != null) link.append("congestion_control=").append(cc).append("&");
                        if ("true".equals(it.get("skip-cert-verify"))) link.append("allow_insecure=1&");
                        if (it.get("name") != null) link.append("#").append(it.get("name"));
                        JSONObject n = parseJuicity(link.toString());
                        if (n != null) result.add(n);
                        continue;
                    }
                    case "ssr": {
                        JSONObject n = ssrNode(it.get("name"), server, port,
                                it.get("cipher"), it.get("password"),
                                firstNonNull(it.get("protocol"), "origin"),
                                firstNonNull(it.get("protocol-param"), ""),
                                firstNonNull(it.get("obfs"), "plain"),
                                firstNonNull(it.get("obfs-param"), ""), "");
                        if (n != null) result.add(n);
                        continue;
                    }
                    default:
                        continue;
                }
                if (out.getString("type").equals("wireguard"))
                    result.add(nodeEndpoint(it.get("name"), "wireguard", server, port, "", out));
                else
                    result.add(node(it.get("name"), out.getString("type"), server, port, "", out));
            } catch (Exception ignored) {}
        }
        return result;
    }

    // ---------- cold-protocol helper nodes (local SOCKS5 + helper core) ----------

    static int helperLocalPort(String kind, String seed) {
        int base;
        if (kind.equals("mieru")) base = 22000;
        else if (kind.equals("juicity")) base = 23000;
        else if (kind.equals("usque")) base = 24000;
        else if (kind.equals("ssr")) base = 25000;
        else if (kind.equals("amneziawg")) base = 26000;
        else if (kind.equals("trusttunnel")) base = 27000;
        else if (kind.equals("tor")) base = 28000;
        else base = 21000;
        int h = seed == null ? 0 : seed.hashCode();
        return base + (Math.abs(h) % 900);
    }

    static JSONObject helperNode(String kind, String name, String server, int port, String link,
                                 int localPort, String[] args, String config, String cfgExt,
                                 JSONObject env) throws Exception {
        JSONObject outbound = new JSONObject();
        outbound.put("type", "socks");
        outbound.put("tag", "proxy");
        outbound.put("server", "127.0.0.1");
        outbound.put("server_port", localPort);
        outbound.put("version", "5");
        JSONObject helper = new JSONObject();
        helper.put("kind", kind);
        helper.put("port", localPort);
        helper.put("bin", "lib" + kind + ".so");
        JSONArray argsArr = new JSONArray();
        for (String a : args) argsArr.put(a);
        helper.put("args", argsArr);
        helper.put("config", config);
        helper.put("cfg_ext", cfgExt);
        if (env != null) helper.put("env", env);
        JSONObject n = node(name, kind, server, port, link, outbound);
        n.put("helper", helper);
        return n;
    }

    static boolean isIpLiteral(String host) {
        return host != null && (host.matches("^[0-9.]+$") || host.contains(":"));
    }

    /** mierus://user:pass@host?port=6666&protocol=TCP&mtu=1400&multiplexing=... (port/protocol repeatable) */
    static JSONObject parseMierus(String link) throws Exception {
        String rest = link.substring("mierus://".length());
        String name = null;
        int hi = rest.indexOf('#');
        if (hi >= 0) { name = urlDecode(rest.substring(hi + 1)); rest = rest.substring(0, hi); }
        String query = "";
        int qi = rest.indexOf('?');
        if (qi >= 0) { query = rest.substring(qi + 1); rest = rest.substring(0, qi); }
        int slash = rest.indexOf('/');
        if (slash >= 0) rest = rest.substring(0, slash);
        int at = rest.lastIndexOf('@');
        if (at < 0) return null;
        String ui = rest.substring(0, at);
        String host = rest.substring(at + 1);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        int ci = ui.indexOf(':');
        if (ci < 0 || host.length() == 0) return null;
        String user = urlDecode(ui.substring(0, ci));
        String pass = urlDecode(ui.substring(ci + 1));
        // repeated port/protocol pairs, in order
        List<String> ports = new ArrayList<>();
        List<String> protos = new ArrayList<>();
        Map<String, String> q = new HashMap<>();
        for (String pair : query.split("&")) {
            int i = pair.indexOf('=');
            if (i < 0) continue;
            String k = urlDecode(pair.substring(0, i));
            String v = urlDecode(pair.substring(i + 1));
            if (k.equals("port")) ports.add(v);
            else if (k.equals("protocol")) protos.add(v.toUpperCase());
            else q.put(k, v);
        }
        if (ports.isEmpty()) return null;
        int localPort = helperLocalPort("mieru", link);
        JSONArray bindings = new JSONArray();
        int firstPort = 0;
        for (int i = 0; i < ports.size(); i++) {
            String pv = ports.get(i).trim();
            String proto = i < protos.size() ? protos.get(i) : "TCP";
            if (!proto.equals("TCP") && !proto.equals("UDP")) proto = "TCP";
            JSONObject b = new JSONObject();
            if (pv.contains("-")) {
                b.put("portRange", pv);
                if (firstPort == 0) {
                    try { firstPort = Integer.parseInt(pv.split("-")[0]); } catch (Exception ignored) {}
                }
            } else {
                int pnum = Integer.parseInt(pv);
                if (pnum < 1 || pnum > 65535) return null;
                b.put("port", pnum);
                if (firstPort == 0) firstPort = pnum;
            }
            b.put("protocol", proto);
            bindings.put(b);
        }
        JSONObject profile = new JSONObject();
        profile.put("profileName", q.containsKey("profile") ? q.get("profile") : "default");
        JSONObject userObj = new JSONObject();
        userObj.put("name", user);
        userObj.put("password", pass);
        profile.put("user", userObj);
        JSONObject srv = new JSONObject();
        if (isIpLiteral(host)) { srv.put("ipAddress", host); srv.put("domainName", ""); }
        else { srv.put("ipAddress", ""); srv.put("domainName", host); }
        srv.put("portBindings", bindings);
        JSONArray servers = new JSONArray();
        servers.put(srv);
        profile.put("servers", servers);
        int mtu = 1400;
        try { if (q.get("mtu") != null) mtu = Integer.parseInt(q.get("mtu")); } catch (Exception ignored) {}
        if (mtu < 1280) mtu = 1280;
        if (mtu > 1400) mtu = 1400;
        profile.put("mtu", mtu);
        JSONObject mux = new JSONObject();
        String muxLevel = firstOf(q, "multiplexing", "multiplexing-level");
        mux.put("level", muxLevel != null ? muxLevel : "MULTIPLEXING_LOW");
        profile.put("multiplexing", mux);
        String hs = firstOf(q, "handshake-mode", "handshakeMode");
        profile.put("handshakeMode", hs != null ? hs : "HANDSHAKE_STANDARD");
        JSONObject cfg = new JSONObject();
        JSONArray profiles = new JSONArray();
        profiles.put(profile);
        cfg.put("profiles", profiles);
        cfg.put("activeProfile", profile.getString("profileName"));
        cfg.put("rpcPort", localPort + 1000);
        cfg.put("socks5Port", localPort);
        cfg.put("loggingLevel", "INFO");
        cfg.put("socks5ListenLAN", false);
        JSONObject env = new JSONObject();
        env.put("MIERU_CONFIG_JSON_FILE", "{config}");
        JSONObject n = helperNode("mieru", name, host, firstPort, link, localPort,
                new String[]{"run"}, cfg.toString(), ".json", env);
        if (q.containsKey("traffic-pattern"))
            n.put("note", "链接里的 traffic-pattern 是 protobuf 编码，本版未转换，已忽略；其余参数正常。");
        return n;
    }

    /** juicity://uuid:password@host:port?congestion_control=bbr&sni=..&allow_insecure=0&pinned_certchain_sha256=.. */
    static JSONObject parseJuicity(String link) throws Exception {
        UriParts u = parseUri(link);
        if (u == null || u.userinfo == null || u.host == null || u.host.length() == 0) return null;
        String ui = u.userinfo;
        int ci = ui.indexOf(':');
        if (ci < 0) return null;
        String uuid = urlDecode(ui.substring(0, ci));
        String pass = urlDecode(ui.substring(ci + 1));
        if (uuid.length() == 0) return null;
        int localPort = helperLocalPort("juicity", link);
        JSONObject cfg = new JSONObject();
        cfg.put("listen", "127.0.0.1:" + localPort);
        cfg.put("server", (u.host.contains(":") ? "[" + u.host + "]" : u.host) + ":" + u.port);
        cfg.put("uuid", uuid);
        cfg.put("password", pass);
        String sni = firstOf(u.query, "sni", "server_name", "peer");
        if (sni != null) cfg.put("sni", sni);
        String insecure = firstOf(u.query, "allow_insecure", "allowInsecure", "insecure");
        cfg.put("allow_insecure", "1".equals(insecure) || "true".equals(insecure));
        String cc = firstOf(u.query, "congestion_control", "congestion-control", "cc");
        cfg.put("congestion_control", cc != null ? cc : "bbr");
        String pin = firstOf(u.query, "pinned_certchain_sha256", "pinned-certchain-sha256");
        if (pin != null) cfg.put("pinned_certchain_sha256", pin);
        cfg.put("log_level", "info");
        return helperNode("juicity", u.name, u.host, u.port, link, localPort,
                new String[]{"run", "-c", "{config}"}, cfg.toString(), ".json", null);
    }

    static final String[] SSR_PROTOCOLS = {"origin", "verify_sha1", "auth_sha1_v4",
            "auth_aes128_md5", "auth_aes128_sha1", "auth_chain_a", "auth_chain_b"};
    static final String[] SSR_OBFS = {"plain", "http_simple", "http_post", "random_head",
            "tls1.2_ticket_auth"};

    static boolean inList(String[] list, String v) {
        for (String x : list) if (x.equals(v)) return true;
        return false;
    }

    /** Returns a human-readable error for an ssr:// link, or null if it parses. */
    static String ssrLinkError(String link) {
        try {
            String body = link.substring("ssr://".length());
            int hi = body.indexOf('#');
            if (hi >= 0) body = body.substring(0, hi);
            String dec = b64decode(body);
            if (dec == null) return "格式不对：ssr:// 的 Base64 内容解不开，链接可能复制不全。";
            String main = dec;
            int qi = dec.indexOf("/?");
            if (qi >= 0) main = dec.substring(0, qi);
            String[] parts = main.split(":", -1);
            if (parts.length < 6)
                return "格式不对：ssr:// 解开后字段不全（应为 host:port:protocol:method:obfs:password）。";
            int n = parts.length;
            String protocol = parts[n - 4];
            String obfs = parts[n - 2];
            if (!inList(SSR_PROTOCOLS, protocol))
                return "协议变体不支持：SSR protocol「" + protocol + "」本版核心不支持（支持 origin/verify_sha1/auth_sha1_v4/auth_aes128_*/auth_chain_a/b）。";
            if (!inList(SSR_OBFS, obfs))
                return "协议变体不支持：SSR obfs「" + obfs + "」本版核心不支持（支持 plain/http_simple/http_post/random_head/tls1.2_ticket_auth，不支持 tls1.2_ticket_fastauth 与 *_compatible）。";
            return null;
        } catch (Exception e) {
            return "格式不对：ssr:// 解析失败，链接可能复制不全。";
        }
    }

    static JSONObject ssrNode(String name, String host, int port, String method, String password,
                              String protocol, String protocolParam, String obfs, String obfsParam,
                              String link) throws Exception {
        if (host == null || host.length() == 0 || method == null || password == null) return null;
        if (!inList(SSR_PROTOCOLS, protocol) || !inList(SSR_OBFS, obfs)) return null;
        int localPort = helperLocalPort("ssr", link != null && link.length() > 0 ? link
                : host + port + method + protocol + obfs);
        JSONObject cfg = new JSONObject();
        cfg.put("listen", "127.0.0.1:" + localPort);
        cfg.put("server", host);
        cfg.put("port", port);
        cfg.put("method", method);
        cfg.put("password", password);
        cfg.put("protocol", protocol);
        cfg.put("protocol_param", protocolParam != null ? protocolParam : "");
        cfg.put("obfs", obfs);
        cfg.put("obfs_param", obfsParam != null ? obfsParam : "");
        JSONObject n = helperNode("ssr", name, host, port, link, localPort,
                new String[]{"-c", "{config}"}, cfg.toString(), ".json", null);
        n.put("note", "SSR 仅 TCP（无 UDP）。");
        return n;
    }

    /** ssr://base64(host:port:protocol:method:obfs:base64(password)/?obfsparam=..&protoparam=..&remarks=..) */
    static JSONObject parseSsr(String link) throws Exception {
        String body = link.substring("ssr://".length());
        String fragName = null;
        int hi = body.indexOf('#');
        if (hi >= 0) { fragName = urlDecode(body.substring(hi + 1)); body = body.substring(0, hi); }
        String dec = b64decode(body);
        if (dec == null) return null;
        String main = dec;
        Map<String, String> params = new HashMap<>();
        int qi = dec.indexOf("/?");
        if (qi >= 0) {
            main = dec.substring(0, qi);
            for (String pair : dec.substring(qi + 2).split("&")) {
                int i = pair.indexOf('=');
                if (i > 0) {
                    String v = b64decode(pair.substring(i + 1));
                    params.put(pair.substring(0, i), v != null ? v : pair.substring(i + 1));
                }
            }
        }
        String[] parts = main.split(":", -1);
        if (parts.length < 6) return null;
        int n = parts.length;
        String passB64 = parts[n - 1];
        String obfs = parts[n - 2];
        String method = parts[n - 3];
        String protocol = parts[n - 4];
        int port = Integer.parseInt(parts[n - 5]);
        StringBuilder hostSb = new StringBuilder();
        for (int i = 0; i < n - 5; i++) {
            if (i > 0) hostSb.append(":");
            hostSb.append(parts[i]);
        }
        String host = hostSb.toString();
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        String password = b64decode(passB64);
        if (password == null) return null;
        String name = fragName != null ? fragName : params.get("remarks");
        return ssrNode(name, host, port, method, password, protocol,
                params.get("protoparam"), obfs, params.get("obfsparam"), link);
    }

    static boolean hasAwgParams(String conf) {
        return Pattern.compile("(?im)^\\s*(Jc|Jmin|Jmax|S1|S2|S3|S4|H1|H2|H3|H4|I1|HeaderProtectionKey)\\s*=")
                .matcher(conf).find();
    }

    /** AmneziaWG .conf: keep the exported config, force [Socks5] BindAddress to our local port. */
    static JSONObject parseAmneziaConf(String text) throws Exception {
        String endpoint = null;
        Matcher m = Pattern.compile("(?im)^\\s*Endpoint\\s*=\\s*(\\S+)").matcher(text);
        if (m.find()) endpoint = m.group(1);
        if (endpoint == null) return null;
        String host = endpoint;
        int port = 51820;
        int ci = endpoint.lastIndexOf(':');
        if (ci > 0 && endpoint.indexOf(':') == ci) {
            host = endpoint.substring(0, ci);
            try { port = Integer.parseInt(endpoint.substring(ci + 1)); } catch (Exception ignored) {}
        } else if (endpoint.startsWith("[")) {
            int end = endpoint.indexOf(']');
            host = endpoint.substring(1, end);
            if (endpoint.length() > end + 2) {
                try { port = Integer.parseInt(endpoint.substring(end + 2)); } catch (Exception ignored) {}
            }
        }
        int localPort = helperLocalPort("amneziawg", text);
        String conf = text.trim();
        // drop any existing [Socks5] section, then append ours
        conf = conf.replaceAll("(?ims)^\\[Socks5\\].*?(?=^\\[|\\z)", "").trim();
        conf = conf + "\n\n[Socks5]\nBindAddress = 127.0.0.1:" + localPort + "\n";
        String name = null;
        Matcher nm = Pattern.compile("(?im)^#\\s*(?:Name|name)\\s*=\\s*(.+)$").matcher(text);
        if (nm.find()) name = nm.group(1).trim();
        JSONObject n = helperNode("amneziawg", name != null ? name : "AmneziaWG " + host,
                host, port, "", localPort, new String[]{"-c", "{config}"}, conf, ".conf", null);
        n.put("note", "AmneziaWG 经本地 SOCKS5 转发，仅 TCP（无 UDP）。");
        return n;
    }

    static JSONObject clashAmnezia(Map<String, String> it, String server, int port) throws Exception {
        String priv = firstNonNull(it.get("private-key"), it.get("private_key"));
        String pub = firstNonNull(it.get("public-key"), it.get("public_key"));
        if (priv == null || pub == null) return null;
        StringBuilder conf = new StringBuilder();
        conf.append("[Interface]\n");
        String ip = firstNonNull(it.get("ip"), it.get("address"));
        conf.append("Address = ").append(ip != null ? (ip.contains("/") ? ip : ip + "/32") : "10.0.0.2/32").append("\n");
        if (it.get("ipv6") != null)
            conf.append("Address = ").append(it.get("ipv6").contains("/") ? it.get("ipv6") : it.get("ipv6") + "/128").append("\n");
        conf.append("PrivateKey = ").append(priv).append("\n");
        if (it.get("dns") != null) conf.append("DNS = ").append(it.get("dns")).append("\n");
        if (it.get("mtu") != null) conf.append("MTU = ").append(it.get("mtu")).append("\n");
        String[][] awgKeys = {{"jc", "Jc"}, {"jmin", "Jmin"}, {"jmax", "Jmax"},
                {"s1", "S1"}, {"s2", "S2"}, {"s3", "S3"}, {"s4", "S4"},
                {"h1", "H1"}, {"h2", "H2"}, {"h3", "H3"}, {"h4", "H4"},
                {"i1", "I1"}, {"i2", "I2"}, {"i3", "I3"}, {"i4", "I4"}, {"i5", "I5"}};
        for (String[] kv : awgKeys) {
            String v = it.get("amnezia-wg-option." + kv[0]);
            if (v != null) conf.append(kv[1]).append(" = ").append(v).append("\n");
        }
        conf.append("\n[Peer]\n");
        conf.append("PublicKey = ").append(pub).append("\n");
        String psk = firstNonNull(it.get("pre-shared-key"), it.get("preshared-key"));
        if (psk != null) conf.append("PresharedKey = ").append(psk).append("\n");
        conf.append("Endpoint = ").append(server.contains(":") ? "[" + server + "]" : server)
            .append(":").append(port).append("\n");
        conf.append("AllowedIPs = 0.0.0.0/0, ::/0\n");
        if (it.get("persistent-keepalive") != null)
            conf.append("PersistentKeepalive = ").append(it.get("persistent-keepalive")).append("\n");
        JSONObject n = parseAmneziaConf(conf.toString());
        if (n != null && it.get("name") != null) n.put("name", it.get("name"));
        return n;
    }

    /** TrustTunnel endpoint TOML: strip [listener.tun], force [listener.socks] to our port. */
    static JSONObject parseTrustTunnelToml(String text) throws Exception {
        Matcher hm = Pattern.compile("(?im)^\\s*hostname\\s*=\\s*\"([^\"]+)\"").matcher(text);
        if (!hm.find()) return null;
        String hostname = hm.group(1);
        String address = null;
        Matcher am = Pattern.compile("(?im)^\\s*addresses\\s*=\\s*\\[\\s*\"([^\"]+)\"").matcher(text);
        if (am.find()) address = am.group(1);
        String host = hostname;
        int port = 443;
        if (address != null) {
            int ci = address.lastIndexOf(':');
            if (ci > 0) {
                host = address.substring(0, ci).replace("[", "").replace("]", "");
                try { port = Integer.parseInt(address.substring(ci + 1)); } catch (Exception ignored) {}
            } else host = address;
        }
        int localPort = helperLocalPort("trusttunnel", text);
        String toml = text.trim();
        toml = toml.replaceAll("(?ims)^\\[listener\\.tun\\].*?(?=^\\[|\\z)", "").trim();
        toml = toml.replaceAll("(?ims)^\\[listener\\.socks\\].*?(?=^\\[|\\z)", "").trim();
        toml = toml + "\n\n[listener.socks]\naddress = \"127.0.0.1:" + localPort + "\"\n";
        JSONObject n = helperNode("trusttunnel", "TrustTunnel " + hostname, host, port, "",
                localPort, new String[]{"--config", "{config}"}, toml, ".toml", null);
        StringBuilder note = new StringBuilder("TrustTunnel 核心为官方 linux-aarch64 静态包，真机能否启动未验。");
        if (address == null || !isIpLiteral(host))
            note.append(" endpoint 地址不是 IP，安卓上可能因无系统 DNS/证书库失败，建议 addresses 填 IP:port。");
        if (!text.contains("certificate") && !text.contains("skip_verification"))
            note.append(" 配置未带 certificate 且未开 skip_verification，TLS 验证可能失败。");
        n.put("note", note.toString());
        return n;
    }

    /** usque config.json (register-generated, contains private key) pasted as-is. */
    static JSONObject parseUsqueConfig(String text) throws Exception {
        JSONObject cfg = new JSONObject(text);
        if (!cfg.has("private_key") || !cfg.has("endpoint_pub_key")) return null;
        int localPort = helperLocalPort("usque", text);
        JSONObject n = helperNode("usque", "MASQUE/WARP", "Cloudflare WARP", 443, "",
                localPort, new String[]{"-c", "{config}", "socks", "-b", "127.0.0.1", "-p", "{port}"},
                text.trim(), ".json", null);
        n.put("note", "MASQUE/WARP 配置含私钥，只存本机，不要分享。");
        return n;
    }

    static String firstNonNull(String a, String b) { return a != null ? a : b; }
}
