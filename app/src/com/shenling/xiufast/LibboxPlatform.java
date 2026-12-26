package com.shenling.xiufast;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.DnsResolver;
import android.net.IpPrefix;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.ProxyInfo;
import android.net.VpnService;
import android.os.Build;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.provider.Settings;
import android.system.ErrnoException;
import android.system.OsConstants;

import io.nekohasekai.libbox.BridgeOptions;
import io.nekohasekai.libbox.BridgeSession;
import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.ExchangeContext;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LocalDNSTransport;
import io.nekohasekai.libbox.NeighborUpdateListener;
import io.nekohasekai.libbox.Notification;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.PlatformUser;
import io.nekohasekai.libbox.RoutePrefix;
import io.nekohasekai.libbox.RoutePrefixIterator;
import io.nekohasekai.libbox.SetupOptions;
import io.nekohasekai.libbox.ShellSession;
import io.nekohasekai.libbox.StringIterator;
import io.nekohasekai.libbox.SystemProxyStatus;
import io.nekohasekai.libbox.TunOptions;
import io.nekohasekai.libbox.WIFIState;

import java.io.File;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/**
 * PlatformInterface + CommandServerHandler for the embedded official
 * libbox core (sing-box 1.14.11, built from source). Own implementation
 * following the official Android client's approach: VpnService.Builder
 * from TunOptions, protect() for outbound sockets, ConnectivityManager
 * default-network monitor, DnsResolver local DNS.
 */
public class LibboxPlatform implements PlatformInterface, CommandServerHandler {

    public interface Host {
        void onServiceStopRequested();
        void onServiceReloadRequested();
        void log(String line);
    }

    private final Context context;
    private final VpnService vpnService; // null for the latency-test instance
    private final Host host;
    private ParcelFileDescriptor tunPfd;
    private volatile Network defaultNetwork;
    private InterfaceUpdateListener interfaceListener;
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean monitorClosed = false;
    private String lastIfaceKey = null;
    private String myInterfaceName = "";

    private static boolean setupDone = false;

    public LibboxPlatform(Context context, VpnService vpnService, Host host) {
        this.context = context.getApplicationContext();
        this.vpnService = vpnService;
        this.host = host;
    }

    public static synchronized void ensureSetup(Context context) throws Exception {
        if (setupDone) return;
        File base = new File(context.getFilesDir(), "libbox");
        File working = new File(base, "working");
        File temp = new File(base, "temp");
        working.mkdirs();
        temp.mkdirs();
        SetupOptions options = new SetupOptions();
        options.setBasePath(base.getAbsolutePath());
        options.setWorkingPath(working.getAbsolutePath());
        options.setTempPath(temp.getAbsolutePath());
        options.setFixAndroidStack(true);
        options.setLogMaxLines(3000);
        options.setDebug(false);
        options.setCrashReportSource("xiu-fast");
        options.setAppVersion("1.5.0");
        options.setAppMarketingVersion("1.5.0");
        Libbox.setup(options);
        setupDone = true;
    }

    // ---------- iterators ----------
    static StringIterator stringIterator(final List<String> list) {
        return new StringIterator() {
            private int i = 0;
            @Override public boolean hasNext() { return i < list.size(); }
            @Override public int len() { return list.size(); }
            @Override public String next() { return list.get(i++); }
        };
    }

    static List<String> drain(StringIterator it) {
        List<String> out = new ArrayList<>();
        if (it == null) return out;
        while (it.hasNext()) out.add(it.next());
        return out;
    }

    // ---------- PlatformInterface ----------
    @Override public boolean usePlatformAutoDetectInterfaceControl() { return true; }

    @Override public void autoDetectInterfaceControl(int fd) throws Exception {
        if (vpnService != null) {
            if (!vpnService.protect(fd)) {
                host.log("protect(fd) failed");
            }
        }
        // test instance: own uid is disallowed from the VPN, nothing to do
    }

    @Override public int openTun(TunOptions options) throws Exception {
        if (vpnService == null) throw new Exception("android: tun inbound requires VPN service");
        if (VpnService.prepare(context) != null) throw new Exception("android: missing vpn permission");
        VpnService.Builder builder = vpnService.new Builder();
        builder.setSession("xiu fast");
        builder.setMtu(options.getMTU());
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false);

        List<RoutePrefix> inet4 = drainPrefixes(options.getInet4Address());
        List<RoutePrefix> inet6 = drainPrefixes(options.getInet6Address());
        for (RoutePrefix a : inet4) builder.addAddress(a.address(), a.prefix());
        for (RoutePrefix a : inet6) builder.addAddress(a.address(), a.prefix());

        if (options.getAutoRoute()) {
            String dnsMode = options.getDNSMode() != null ? options.getDNSMode().getValue() : "";
            if (!Libbox.DNSModeDisabled.equals(dnsMode)) {
                for (String dns : drain(options.getDNSServerAddress())) {
                    builder.addDnsServer(dns);
                }
            }
            if (Build.VERSION.SDK_INT >= 33) {
                List<RoutePrefix> r4 = drainPrefixes(options.getInet4RouteAddress());
                if (!r4.isEmpty()) {
                    for (RoutePrefix a : r4) builder.addRoute(new IpPrefix(InetAddress.getByName(a.address()), a.prefix()));
                } else if (!inet4.isEmpty()) {
                    builder.addRoute("0.0.0.0", 0);
                }
                List<RoutePrefix> r6 = drainPrefixes(options.getInet6RouteAddress());
                if (!r6.isEmpty()) {
                    for (RoutePrefix a : r6) builder.addRoute(new IpPrefix(InetAddress.getByName(a.address()), a.prefix()));
                } else if (!inet6.isEmpty()) {
                    builder.addRoute("::", 0);
                }
                for (RoutePrefix a : drainPrefixes(options.getInet4RouteExcludeAddress())) {
                    builder.excludeRoute(new IpPrefix(InetAddress.getByName(a.address()), a.prefix()));
                }
                for (RoutePrefix a : drainPrefixes(options.getInet6RouteExcludeAddress())) {
                    builder.excludeRoute(new IpPrefix(InetAddress.getByName(a.address()), a.prefix()));
                }
            } else {
                for (RoutePrefix a : drainPrefixes(options.getInet4RouteRange())) {
                    builder.addRoute(a.address(), a.prefix());
                }
                for (RoutePrefix a : drainPrefixes(options.getInet6RouteRange())) {
                    builder.addRoute(a.address(), a.prefix());
                }
            }
            List<String> include = drain(options.getIncludePackage());
            List<String> exclude = drain(options.getExcludePackage());
            for (String pkg : include) {
                try { builder.addAllowedApplication(pkg); } catch (Exception e) {
                    host.log("addAllowedApplication failed: " + pkg);
                }
            }
            for (String pkg : exclude) {
                try { builder.addDisallowedApplication(pkg); } catch (Exception e) {
                    host.log("addDisallowedApplication failed: " + pkg);
                }
            }
            if (include.isEmpty()) {
                // own uid bypasses the VPN (core outbound + helper subprocesses)
                try { builder.addDisallowedApplication(context.getPackageName()); } catch (Exception ignored) {}
                String bypass = context.getSharedPreferences("xiufast", Context.MODE_PRIVATE)
                        .getString("bypass_apps", "");
                if (bypass != null && bypass.length() > 0) {
                    for (String pkg : bypass.split(",")) {
                        pkg = pkg.trim();
                        if (pkg.length() == 0 || pkg.equals(context.getPackageName())) continue;
                        try { builder.addDisallowedApplication(pkg); } catch (Exception ignored) {}
                    }
                }
            }
        }
        if (options.isHTTPProxyEnabled() && Build.VERSION.SDK_INT >= 29) {
            try {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(
                        options.getHTTPProxyServer(), options.getHTTPProxyServerPort(),
                        drain(options.getHTTPProxyBypassDomain())));
            } catch (Exception ignored) {}
        }
        ParcelFileDescriptor pfd = builder.establish();
        if (pfd == null) throw new Exception("android: the application is not prepared or is revoked");
        host.log("openTun ok: mtu=" + options.getMTU()
                + " inet4=" + inet4.size() + " inet6=" + inet6.size()
                + " autoRoute=" + options.getAutoRoute());
        applyUnderlyingNetworks();
        if (tunPfd != null) {
            try { tunPfd.close(); } catch (Exception ignored) {}
        }
        tunPfd = pfd;
        return pfd.getFd();
    }

    private List<RoutePrefix> drainPrefixes(RoutePrefixIterator it) {
        List<RoutePrefix> out = new ArrayList<>();
        if (it == null) return out;
        while (it.hasNext()) out.add(it.next());
        return out;
    }

    public void closeTun() {
        if (tunPfd != null) {
            try { tunPfd.close(); } catch (Exception ignored) {}
            tunPfd = null;
        }
    }

    @Override public ConnectionOwner findConnectionOwner(int ipProtocol, String sourceAddress,
            int sourcePort, String destinationAddress, int destinationPort) throws Exception {
        int uid;
        if (Build.VERSION.SDK_INT >= 29) {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            uid = cm.getConnectionOwnerUid(ipProtocol,
                    new InetSocketAddress(sourceAddress, sourcePort),
                    new InetSocketAddress(destinationAddress, destinationPort));
            if (uid == Process.INVALID_UID) throw new Exception("android: connection owner not found");
        } else {
            uid = Libbox.findConnectionOwner(ipProtocol, sourceAddress, sourcePort,
                    destinationAddress, destinationPort).getUserId();
        }
        String[] packages = context.getPackageManager().getPackagesForUid(uid);
        List<String> packageList = new ArrayList<>();
        if (packages != null) Collections.addAll(packageList, packages);
        ConnectionOwner owner = new ConnectionOwner();
        owner.setUserId(uid);
        owner.setUserName(packageList.isEmpty() ? "" : packageList.get(0));
        owner.setProcessPath("");
        owner.setAndroidPackageNames(stringIterator(packageList));
        return owner;
    }

    // ---------- default interface monitor ----------
    @Override public synchronized void startDefaultInterfaceMonitor(InterfaceUpdateListener listener) {
        interfaceListener = listener;
        monitorClosed = false;
        lastIfaceKey = null;
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        defaultNetwork = pickDefaultNetwork(cm);
        if (networkCallback == null) {
            networkCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    if (monitorClosed) return;
                    // default-network callback: this IS the system default.
                    // The old all-networks callback let any non-VPN network
                    // (wifi vs cellular) win last and flap the interface.
                    if (isVpnNetwork(network)) {
                        ConnectivityManager cm2 = (ConnectivityManager) context
                                .getSystemService(Context.CONNECTIVITY_SERVICE);
                        defaultNetwork = pickDefaultNetwork(cm2);
                    } else {
                        defaultNetwork = network;
                    }
                    notifyDefaultInterface();
                }
                @Override public void onLost(Network network) {
                    if (monitorClosed) return;
                    if (network.equals(defaultNetwork)) {
                        ConnectivityManager cm2 = (ConnectivityManager) context
                                .getSystemService(Context.CONNECTIVITY_SERVICE);
                        defaultNetwork = pickDefaultNetwork(cm2);
                        notifyDefaultInterface();
                    }
                }
                @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (monitorClosed) return;
                    if (network.equals(defaultNetwork)
                            && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                        ConnectivityManager cm2 = (ConnectivityManager) context
                                .getSystemService(Context.CONNECTIVITY_SERVICE);
                        Network better = pickDefaultNetwork(cm2);
                        if (better != null && !better.equals(defaultNetwork)) {
                            defaultNetwork = better;
                            notifyDefaultInterface();
                        }
                    }
                }
                @Override public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                    if (!monitorClosed && network.equals(defaultNetwork)) notifyDefaultInterface();
                }
            };
            try {
                cm.registerDefaultNetworkCallback(networkCallback);
            } catch (Exception e) {
                host.log("registerDefaultNetworkCallback failed: " + e.getMessage());
            }
        }
        notifyDefaultInterface();
    }

    @Override public synchronized void closeDefaultInterfaceMonitor(InterfaceUpdateListener listener) {
        closeMonitor();
    }

    /** Explicit teardown from the service stop path; do not rely on the
     *  core calling closeDefaultInterfaceMonitor (dead core = leaked
     *  callback fighting the next connection). */
    public synchronized void closeMonitor() {
        monitorClosed = true;
        interfaceListener = null;
        lastIfaceKey = null;
        if (networkCallback != null) {
            try {
                ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
                cm.unregisterNetworkCallback(networkCallback);
            } catch (Exception ignored) {}
            networkCallback = null;
        }
    }

    private boolean isVpnNetwork(Network network) {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        NetworkCapabilities caps = cm.getNetworkCapabilities(network);
        return caps == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    private Network pickDefaultNetwork(ConnectivityManager cm) {
        Network active = cm.getActiveNetwork();
        if (active != null && !isVpnNetwork(active)) {
            NetworkCapabilities ac = cm.getNetworkCapabilities(active);
            if (ac != null && ac.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return active;
        }
        Network fallback = null;
        for (Network n : cm.getAllNetworks()) {
            if (isVpnNetwork(n)) continue;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) continue;
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) return n;
            if (fallback == null) fallback = n;
        }
        if (active != null && !isVpnNetwork(active)) return active;
        return fallback;
    }

    /** Tell Android which physical network carries the VPN so apps do
     *  not treat the tunnel as offline (null/stale underlying network is
     *  a known connected-but-no-network cause). */
    public void applyUnderlyingNetworks() {
        if (vpnService == null) return;
        try {
            Network network = defaultNetwork();
            // explicit null clears a stale physical network; leaving the
            // old value makes apps treat the tunnel as offline
            vpnService.setUnderlyingNetworks(network != null ? new Network[]{network} : null);
        } catch (Exception ignored) {}
    }

    private void notifyDefaultInterface() {
        if (monitorClosed) return;
        applyUnderlyingNetworks();
        InterfaceUpdateListener listener = interfaceListener;
        if (listener == null) return;
        Network network = defaultNetwork;
        if (network == null) {
            if (!"".equals(lastIfaceKey)) {
                lastIfaceKey = "";
                listener.updateDefaultInterface("", -1, false, false);
            }
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        for (int i = 0; i < 3; i++) {
            LinkProperties lp = cm.getLinkProperties(network);
            if (lp == null || lp.getInterfaceName() == null) {
                try { Thread.sleep(100); } catch (InterruptedException ignored) {}
                continue;
            }
            String name = lp.getInterfaceName();
            try {
                NetworkInterface ni = NetworkInterface.getByName(name);
                int index = ni != null ? ni.getIndex() : -1;
                NetworkCapabilities caps = cm.getNetworkCapabilities(network);
                boolean expensive = caps != null
                        && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
                // dedupe: link-properties churn (IPv6/DNS) must not reset
                // the core interface over and over
                String key = name + "|" + index + "|" + expensive;
                if (key.equals(lastIfaceKey)) return;
                lastIfaceKey = key;
                listener.updateDefaultInterface(name, index, expensive, false);
                return;
            } catch (Exception e) {
                try { Thread.sleep(100); } catch (InterruptedException ignored) {}
            }
        }
    }

    public Network defaultNetwork() {
        if (defaultNetwork == null) {
            ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
            defaultNetwork = pickDefaultNetwork(cm);
        }
        return defaultNetwork;
    }

    @Override public io.nekohasekai.libbox.NetworkInterfaceIterator getInterfaces() throws Exception {
        ConnectivityManager cm = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
        List<NetworkInterface> systemInterfaces = new ArrayList<>();
        try {
            systemInterfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
        } catch (Exception ignored) {}
        final List<io.nekohasekai.libbox.NetworkInterface> result = new ArrayList<>();
        for (Network network : cm.getAllNetworks()) {
            LinkProperties lp = cm.getLinkProperties(network);
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (lp == null || caps == null || lp.getInterfaceName() == null) continue;
            String name = lp.getInterfaceName();
            NetworkInterface ni = null;
            for (NetworkInterface candidate : systemInterfaces) {
                if (candidate.getName().equals(name)) { ni = candidate; break; }
            }
            if (ni == null) continue;
            List<String> dnsServers = new ArrayList<>();
            for (InetAddress dns : lp.getDnsServers()) {
                if (dns.getHostAddress() != null) dnsServers.add(dns.getHostAddress());
            }
            List<String> gateways = new ArrayList<>();
            for (android.net.RouteInfo route : lp.getRoutes()) {
                if (route.getDestination().getPrefixLength() == 0 && route.getGateway() != null
                        && !route.getGateway().isAnyLocalAddress()
                        && route.getGateway().getHostAddress() != null) {
                    gateways.add(route.getGateway().getHostAddress());
                }
            }
            int type = Libbox.InterfaceTypeOther;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) type = Libbox.InterfaceTypeWIFI;
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) type = Libbox.InterfaceTypeCellular;
            else if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) type = Libbox.InterfaceTypeEthernet;
            int mtu = 0;
            try { mtu = ni.getMTU(); } catch (Exception ignored) {}
            List<String> addresses = new ArrayList<>();
            for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                InetAddress addr = ia.getAddress();
                String hostAddress = addr instanceof Inet6Address
                        ? Inet6Address.getByAddress(addr.getAddress()).getHostAddress()
                        : addr.getHostAddress();
                addresses.add(hostAddress + "/" + ia.getNetworkPrefixLength());
            }
            int flags = 0;
            if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                flags |= OsConstants.IFF_UP | OsConstants.IFF_RUNNING;
            }
            try {
                if (ni.isLoopback()) flags |= OsConstants.IFF_LOOPBACK;
                if (ni.isPointToPoint()) flags |= OsConstants.IFF_POINTOPOINT;
                if (ni.supportsMulticast()) flags |= OsConstants.IFF_MULTICAST;
            } catch (Exception ignored) {}
            io.nekohasekai.libbox.NetworkInterface out = new io.nekohasekai.libbox.NetworkInterface();
            out.setIndex(ni.getIndex());
            out.setMTU(mtu);
            out.setName(name);
            out.setAddresses(stringIterator(addresses));
            out.setFlags(flags);
            out.setType(type);
            out.setDNSServer(stringIterator(dnsServers));
            out.setGateway(stringIterator(gateways));
            out.setMetered(!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
            result.add(out);
        }
        return new io.nekohasekai.libbox.NetworkInterfaceIterator() {
            private int i = 0;
            @Override public boolean hasNext() { return i < result.size(); }
            @Override public io.nekohasekai.libbox.NetworkInterface next() { return result.get(i++); }
        };
    }

    @Override public boolean underNetworkExtension() { return false; }
    @Override public boolean underAppStore() { return false; }
    @Override public boolean includeAllNetworks() { return false; }
    @Override public void clearDNSCache() {}

    @Override public WIFIState readWIFIState() {
        try {
            android.net.wifi.WifiManager wifi = (android.net.wifi.WifiManager)
                    context.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) return Libbox.newWIFIState("", "");
            android.net.wifi.WifiInfo info = wifi.getConnectionInfo();
            if (info == null) return Libbox.newWIFIState("", "");
            String ssid = info.getSSID();
            if (ssid == null || "<unknown ssid>".equals(ssid)) return Libbox.newWIFIState("", "");
            if (ssid.startsWith("\"") && ssid.endsWith("\"") && ssid.length() >= 2) {
                ssid = ssid.substring(1, ssid.length() - 1);
            }
            return Libbox.newWIFIState(ssid, info.getBSSID() != null ? info.getBSSID() : "");
        } catch (Exception e) {
            return Libbox.newWIFIState("", "");
        }
    }

    @Override public LocalDNSTransport localDNSTransport() {
        return new LocalDns();
    }

    private class LocalDns implements LocalDNSTransport {
        private final Executor executor = Executors.newCachedThreadPool();

        @Override public boolean raw() { return Build.VERSION.SDK_INT >= 29; }

        @Override public void exchange(final ExchangeContext ctx, byte[] message) throws Exception {
            Network network = defaultNetwork();
            if (network == null) throw new Exception("missing default interface");
            if (Build.VERSION.SDK_INT < 29) throw new Exception("raw DNS requires Android 10+");
            final CancellationSignal signal = new CancellationSignal();
            DnsResolver.getInstance().rawQuery(network, message, DnsResolver.FLAG_NO_RETRY,
                    executor, signal, new DnsResolver.Callback<byte[]>() {
                        @Override public void onAnswer(byte[] answer, int rcode) {
                            if (rcode == 0) ctx.rawSuccess(answer);
                            else ctx.errorCode(rcode);
                        }
                        @Override public void onError(DnsResolver.DnsException error) {
                            Throwable cause = error.getCause();
                            if (cause instanceof ErrnoException) ctx.errnoCode(((ErrnoException) cause).errno);
                            else ctx.errorCode(2);
                        }
                    });
        }

        @Override public void lookup(final ExchangeContext ctx, String network, String domain) throws Exception {
            Network net = defaultNetwork();
            if (net == null) throw new Exception("missing default interface");
            if (Build.VERSION.SDK_INT >= 29) {
                int type = network.endsWith("4") ? DnsResolver.TYPE_A
                        : network.endsWith("6") ? DnsResolver.TYPE_AAAA : 0;
                DnsResolver.Callback<java.util.Collection<InetAddress>> callback =
                        new DnsResolver.Callback<java.util.Collection<InetAddress>>() {
                            @Override public void onAnswer(java.util.Collection<InetAddress> answer, int rcode) {
                                if (rcode != 0) { ctx.errorCode(rcode); return; }
                                StringBuilder sb = new StringBuilder();
                                for (InetAddress addr : answer) {
                                    if (addr.getHostAddress() == null) continue;
                                    if (sb.length() > 0) sb.append('\n');
                                    sb.append(addr.getHostAddress());
                                }
                                ctx.success(sb.toString());
                            }
                            @Override public void onError(DnsResolver.DnsException error) {
                                Throwable cause = error.getCause();
                                if (cause instanceof ErrnoException) ctx.errnoCode(((ErrnoException) cause).errno);
                                else ctx.errorCode(2);
                            }
                        };
                if (type != 0) {
                    DnsResolver.getInstance().query(net, domain, type, DnsResolver.FLAG_NO_RETRY,
                            executor, new CancellationSignal(), callback);
                } else {
                    DnsResolver.getInstance().query(net, domain, DnsResolver.FLAG_NO_RETRY,
                            executor, new CancellationSignal(), callback);
                }
            } else {
                try {
                    InetAddress[] answer = net.getAllByName(domain);
                    StringBuilder sb = new StringBuilder();
                    for (InetAddress addr : answer) {
                        if (addr.getHostAddress() == null) continue;
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(addr.getHostAddress());
                    }
                    ctx.success(sb.toString());
                } catch (UnknownHostException e) {
                    ctx.errorCode(3);
                }
            }
        }
    }

    @Override public void sendNotification(Notification notification) throws Exception {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        String channelId = "libbox-" + notification.getTypeID();
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new NotificationChannel(channelId,
                    notification.getTypeName() != null && notification.getTypeName().length() > 0
                            ? notification.getTypeName() : "xiu fast",
                    NotificationManager.IMPORTANCE_HIGH));
        }
        android.app.Notification.Builder builder = Build.VERSION.SDK_INT >= 26
                ? new android.app.Notification.Builder(context, channelId)
                : new android.app.Notification.Builder(context);
        builder.setContentTitle(notification.getTitle())
                .setContentText(notification.getBody())
                .setSmallIcon(android.R.drawable.stat_sys_upload_done)
                .setAutoCancel(true);
        nm.notify(notification.getIdentifier(), notification.getTypeID(), builder.build());
    }

    @Override public void cancelNotification(String identifier, int typeID) throws Exception {
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        nm.cancel(identifier, typeID);
    }

    @Override public void startNeighborMonitor(NeighborUpdateListener listener) throws Exception {
        throw new Exception("neighbor monitor not supported");
    }

    @Override public void closeNeighborMonitor(NeighborUpdateListener listener) throws Exception {}

    @Override public void registerMyInterface(String name) { myInterfaceName = name; }

    @Override public boolean usePlatformShell() { return false; }

    @Override public void checkPlatformShell() throws Exception {
        throw new Exception("platform shell not supported");
    }

    @Override public ShellSession openShellSession(PlatformUser user, String command,
            StringIterator environ, String term, int rows, int cols) throws Exception {
        throw new Exception("platform shell not supported");
    }

    @Override public PlatformUser lookupUser(String username) throws Exception {
        throw new Exception("lookup user not supported");
    }

    @Override public String lookupSFTPServer() throws Exception {
        throw new Exception("sftp not supported");
    }

    @Override public String readSystemSSHHostKey() throws Exception {
        throw new Exception("not supported");
    }

    @Override public String tailscaleHostname() {
        String name = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        if (name != null && name.trim().length() > 0) return name;
        return Build.MANUFACTURER + " " + Build.MODEL;
    }

    @Override public boolean usePlatformBridge() { return false; }

    @Override public BridgeSession createBridge(BridgeOptions options) throws Exception {
        throw new Exception("bridge not supported");
    }

    // ---------- CommandServerHandler ----------
    @Override public void serviceStop() throws Exception { host.onServiceStopRequested(); }
    @Override public void serviceReload() throws Exception { host.onServiceReloadRequested(); }

    @Override public SystemProxyStatus getSystemProxyStatus() throws Exception {
        SystemProxyStatus status = new SystemProxyStatus();
        status.setAvailable(false);
        status.setEnabled(false);
        return status;
    }

    @Override public void setSystemProxyEnabled(boolean enabled) throws Exception {}

    @Override public void triggerNativeCrash() throws Exception {
        throw new Exception("not supported");
    }

    @Override public void writeDebugMessage(String message) { host.log(message); }

    @Override public int connectSSHAgent() throws Exception { return -1; }
}
