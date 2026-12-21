package app.pocketlink;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.OsConstants;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.URL;
import java.net.URLConnection;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.HttpsURLConnection;

/**
 * Android ConnectivityManager router for single-request non-VPN WiFi LAN direct connections
 * and shared network-topology change observation (PocketLink 0.6.1).
 *
 * Uses Network.openConnection(url, Proxy.NO_PROXY) per request without binding the process.
 * Respects system VPN lockdown by surfacing and cooling down policy-blocked routes rather than
 * attempting any bypass, and leaves Tailscale (100.64.0.0/10) and non-matching targets on the
 * default route.
 */
final class LanNetworkRouter implements PocketLinkClient.DirectRouteOpener {

    private static final long ROUTE_COOLDOWN_MS = 15_000L;
    private static final long POLICY_COOLDOWN_MS = 60_000L;
    private static final int MAX_COOLDOWN_ENTRIES = 32;

    private static final ScheduledExecutorService DEBOUNCE_EXEC =
            Executors.newSingleThreadScheduledExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "pocketlink-net-debounce");
                    t.setDaemon(true);
                    return t;
                }
            });

    private static final ExecutorService DISCONNECT_EXEC;

    static {
        final AtomicInteger seq = new AtomicInteger(1);
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                0, 4, 15L, TimeUnit.SECONDS,
                new LinkedBlockingQueue<Runnable>(),
                new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "pocketlink-disconnect-" + seq.getAndIncrement());
                        t.setDaemon(true);
                        return t;
                    }
                });
        DISCONNECT_EXEC = pool;
    }

    interface NetworkChangeListener {
        void onNetworkTopologyChanged(boolean hasAnyUsableNetwork);
    }

    private static final class WifiEntry {
        final Network network;
        final long handle;
        NetworkCapabilities caps;
        LinkProperties linkProperties;

        WifiEntry(Network network) {
            this.network = network;
            this.handle = safeNetworkHandle(network);
        }
    }

    private static volatile LanNetworkRouter instance;

    private final Context app;
    private final ConnectivityManager cm;
    private final Object stateLock = new Object();
    private final LinkedHashSet<NetworkChangeListener> listeners = new LinkedHashSet<>();
    private final Map<Network, WifiEntry> wifiNetworks = new HashMap<>();
    private final ConcurrentHashMap<String, Long> cooldownUntil = new ConcurrentHashMap<>();

    private boolean callbacksRegistered;
    private int callbackGen;
    private ConnectivityManager.NetworkCallback wifiCallback;
    private ConnectivityManager.NetworkCallback defaultCallback;
    private Network defaultNetwork;
    private NetworkCapabilities defaultCaps;
    private String lastFingerprint;

    private LanNetworkRouter(Context appContext) {
        this.app = appContext;
        ConnectivityManager manager = null;
        try {
            manager = (ConnectivityManager) appContext.getSystemService(Context.CONNECTIVITY_SERVICE);
        } catch (RuntimeException ignored) {
        }
        this.cm = manager;
    }

    static LanNetworkRouter init(Context context) {
        LanNetworkRouter current = instance;
        if (current != null) {
            return current;
        }
        if (context == null) {
            return null;
        }
        Context appCtx = context.getApplicationContext();
        synchronized (LanNetworkRouter.class) {
            if (instance == null) {
                instance = new LanNetworkRouter(appCtx);
                PocketLinkClient.setDefaultRouteOpener(instance);
            }
            return instance;
        }
    }

    static LanNetworkRouter get(Context context) {
        return init(context);
    }

    static ScheduledExecutorService debounceScheduler() {
        return DEBOUNCE_EXEC;
    }

    static void disconnectAsync(final HttpsURLConnection conn) {
        if (conn == null) {
            return;
        }
        try {
            DISCONNECT_EXEC.execute(new Runnable() {
                @Override
                public void run() {
                    PocketLinkClient.disconnectQuietly(conn);
                }
            });
        } catch (RuntimeException ignored) {
            PocketLinkClient.disconnectQuietly(conn);
        }
    }

    void addListener(NetworkChangeListener listener) {
        if (listener == null) {
            return;
        }
        synchronized (stateLock) {
            listeners.add(listener);
            if (!callbacksRegistered && cm != null) {
                seedSnapshotLocked();
                registerCallbacksLocked();
            }
        }
    }

    void removeListener(NetworkChangeListener listener) {
        if (listener == null) {
            return;
        }
        synchronized (stateLock) {
            listeners.remove(listener);
            if (listeners.isEmpty() && callbacksRegistered) {
                unregisterCallbacksLocked();
                wifiNetworks.clear();
                defaultNetwork = null;
                defaultCaps = null;
                lastFingerprint = null;
            }
        }
    }

    boolean hasAnyUsableNetwork(String targetIp) {
        if (cm == null) {
            return true;
        }
        Network active = safeGetActiveNetwork();
        if (active != null && hasUsableTransport(safeGetCapabilities(active))) {
            return true;
        }
        if (targetIp != null && LanRoutePolicy.isLanIpv4(targetIp)) {
            return selectBestWifiCandidate(targetIp, targetIp) != null;
        }
        return false;
    }

    @Override
    public PocketLinkClient.OpenedConnection openDirect(URL url, String pairedIp) throws IOException {
        if (cm == null || url == null || pairedIp == null) {
            return null;
        }
        if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getPort() != PairingConfig.PROTOCOL_PORT) {
            return null;
        }
        String targetIp = url.getHost();
        if (targetIp == null || !pairedIp.equals(targetIp)) {
            return null;
        }
        PairingConfig stored = LocalStore.loadPairing(app);
        if (stored == null || !targetIp.equals(stored.getIp()) || stored.getPort() != url.getPort()) {
            return null;
        }
        LanRoutePolicy.WifiCandidate best = selectBestWifiCandidate(targetIp, pairedIp);
        if (best == null || !(best.tag instanceof Network)) {
            return null;
        }
        Network wifi = (Network) best.tag;
        URLConnection raw = wifi.openConnection(url, Proxy.NO_PROXY);
        if (!(raw instanceof HttpsURLConnection)) {
            return null;
        }
        return new PocketLinkClient.OpenedConnection(
                (HttpsURLConnection) raw,
                Long.valueOf(best.handle),
                best.isDefault
        );
    }

    @Override
    public int classifyDirectFailure(Throwable error) {
        Throwable cur = error;
        while (cur != null) {
            if (cur instanceof SecurityException) {
                return PocketLinkClient.ROUTE_FAILURE_POLICY_BLOCKED;
            }
            if (cur instanceof ErrnoException) {
                int errno = ((ErrnoException) cur).errno;
                if (errno == OsConstants.EPERM || errno == OsConstants.EACCES) {
                    return PocketLinkClient.ROUTE_FAILURE_POLICY_BLOCKED;
                }
                if (errno == OsConstants.ENETUNREACH
                        || errno == OsConstants.EHOSTUNREACH
                        || errno == OsConstants.ENETDOWN
                        || errno == OsConstants.ECONNREFUSED
                        || errno == OsConstants.EADDRNOTAVAIL) {
                    return PocketLinkClient.ROUTE_FAILURE_PRE_CONNECT;
                }
            }
            cur = cur.getCause();
        }
        return PocketLinkClient.ROUTE_FAILURE_OTHER;
    }

    @Override
    public void onDirectConnectFailed(Object routeToken, String targetIp, Throwable error, int failureClass) {
        if (!(routeToken instanceof Long)) {
            return;
        }
        long handle = ((Long) routeToken).longValue();
        long now = SystemClock.elapsedRealtime();
        if (failureClass == PocketLinkClient.ROUTE_FAILURE_POLICY_BLOCKED) {
            putCooldown(policyKey(handle), now + POLICY_COOLDOWN_MS);
        } else if (targetIp != null && !targetIp.isEmpty()) {
            putCooldown(routeKey(handle, targetIp), now + ROUTE_COOLDOWN_MS);
        }
    }

    @Override
    public void onDirectConnectSucceeded(Object routeToken, String targetIp) {
        if (!(routeToken instanceof Long)) {
            return;
        }
        long handle = ((Long) routeToken).longValue();
        cooldownUntil.remove(policyKey(handle));
        if (targetIp != null && !targetIp.isEmpty()) {
            cooldownUntil.remove(routeKey(handle, targetIp));
        }
    }

    private LanRoutePolicy.WifiCandidate selectBestWifiCandidate(String targetIp, String pairedIp) {
        Integer parsed = LanRoutePolicy.parseIpv4(targetIp);
        if (parsed == null || !LanRoutePolicy.isLanIpv4(parsed.intValue())) {
            return null;
        }
        int targetInt = parsed.intValue();
        long now = SystemClock.elapsedRealtime();
        Network active = safeGetActiveNetwork();
        long activeHandle = active != null ? safeNetworkHandle(active) : -1L;

        List<WifiEntry> snapshot = new ArrayList<>();
        synchronized (stateLock) {
            if (callbacksRegistered && !wifiNetworks.isEmpty()) {
                for (WifiEntry e : wifiNetworks.values()) {
                    WifiEntry copy = new WifiEntry(e.network);
                    copy.caps = e.caps;
                    copy.linkProperties = e.linkProperties;
                    snapshot.add(copy);
                }
            }
        }
        if (snapshot.isEmpty()) {
            snapshot = queryAllWifiNetworks();
        }

        List<LanRoutePolicy.WifiCandidate> candidates = new ArrayList<>();
        for (WifiEntry entry : snapshot) {
            if (entry == null || entry.network == null) {
                continue;
            }
            NetworkCapabilities caps = entry.caps;
            LinkProperties lp = entry.linkProperties;
            if (caps == null) {
                caps = safeGetCapabilities(entry.network);
            }
            if (lp == null) {
                lp = safeGetLinkProperties(entry.network);
            }
            if (!isEligibleWifiCaps(caps) || lp == null) {
                continue;
            }
            List<LanRoutePolicy.Ipv4Cidr> cidrs = extractIpv4Cidrs(lp);
            int bestPrefix = LanRoutePolicy.bestMatchingPrefix(cidrs, targetInt);
            if (bestPrefix < LanRoutePolicy.MIN_LAN_PREFIX) {
                continue;
            }
            boolean notSuspended = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
            boolean policyBlocked = isCooledDown(policyKey(entry.handle), now);
            boolean cooledDown = isCooledDown(routeKey(entry.handle, targetIp), now);
            boolean isDefault = activeHandle != -1L && entry.handle == activeHandle;
            candidates.add(new LanRoutePolicy.WifiCandidate(
                    entry.handle,
                    true,
                    true,
                    notSuspended,
                    isDefault,
                    cooledDown,
                    policyBlocked,
                    bestPrefix,
                    entry.network
            ));
        }
        return LanRoutePolicy.selectBestWifi(candidates, targetIp, pairedIp);
    }

    private void seedSnapshotLocked() {
        wifiNetworks.clear();
        for (WifiEntry entry : queryAllWifiNetworks()) {
            wifiNetworks.put(entry.network, entry);
        }
        defaultNetwork = safeGetActiveNetwork();
        defaultCaps = defaultNetwork != null ? safeGetCapabilities(defaultNetwork) : null;
        lastFingerprint = computeFingerprintLocked();
    }

    private void registerCallbacksLocked() {
        final int myGen = ++callbackGen;
        ConnectivityManager.NetworkCallback wCb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                handleWifiUpdate(myGen, network, null, null, false, false, false);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                handleWifiUpdate(myGen, network, caps, null, true, false, false);
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties lp) {
                handleWifiUpdate(myGen, network, null, lp, false, true, false);
            }

            @Override
            public void onLost(Network network) {
                handleWifiUpdate(myGen, network, null, null, false, false, true);
            }
        };

        ConnectivityManager.NetworkCallback dCb = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                handleDefaultUpdate(myGen, network, null, false, false);
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                handleDefaultUpdate(myGen, network, caps, true, false);
            }

            @Override
            public void onLost(Network network) {
                handleDefaultUpdate(myGen, network, null, false, true);
            }
        };

        boolean anyRegistered = false;
        try {
            NetworkRequest req = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
                    .build();
            cm.registerNetworkCallback(req, wCb);
            wifiCallback = wCb;
            anyRegistered = true;
        } catch (RuntimeException ignored) {
            wifiCallback = null;
        }

        try {
            cm.registerDefaultNetworkCallback(dCb);
            defaultCallback = dCb;
            anyRegistered = true;
        } catch (RuntimeException ignored) {
            defaultCallback = null;
        }

        callbacksRegistered = anyRegistered;
    }

    private void unregisterCallbacksLocked() {
        callbacksRegistered = false;
        callbackGen++;
        ConnectivityManager.NetworkCallback wCb = wifiCallback;
        ConnectivityManager.NetworkCallback dCb = defaultCallback;
        wifiCallback = null;
        defaultCallback = null;
        if (cm != null) {
            if (wCb != null) {
                try {
                    cm.unregisterNetworkCallback(wCb);
                } catch (RuntimeException ignored) {
                }
            }
            if (dCb != null) {
                try {
                    cm.unregisterNetworkCallback(dCb);
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    private void handleWifiUpdate(
            int gen,
            Network network,
            NetworkCapabilities caps,
            LinkProperties lp,
            boolean hasCaps,
            boolean hasLp,
            boolean lost
    ) {
        if (network == null) {
            return;
        }
        List<NetworkChangeListener> toNotify = null;
        boolean usable = false;
        synchronized (stateLock) {
            if (!callbacksRegistered || gen != callbackGen) {
                return;
            }
            if (lost) {
                wifiNetworks.remove(network);
            } else {
                WifiEntry entry = wifiNetworks.get(network);
                if (entry == null) {
                    entry = new WifiEntry(network);
                    wifiNetworks.put(network, entry);
                }
                if (hasCaps) {
                    entry.caps = caps;
                }
                if (hasLp) {
                    entry.linkProperties = lp;
                }
            }
            String fp = computeFingerprintLocked();
            if (!fp.equals(lastFingerprint)) {
                lastFingerprint = fp;
                cooldownUntil.clear();
                usable = hasAnyUsableLocked();
                toNotify = new ArrayList<>(listeners);
            }
        }
        notifyListeners(toNotify, usable);
    }

    private void handleDefaultUpdate(
            int gen,
            Network network,
            NetworkCapabilities caps,
            boolean hasCaps,
            boolean lost
    ) {
        List<NetworkChangeListener> toNotify = null;
        boolean usable = false;
        synchronized (stateLock) {
            if (!callbacksRegistered || gen != callbackGen) {
                return;
            }
            if (lost) {
                if (network == null || network.equals(defaultNetwork)) {
                    defaultNetwork = null;
                    defaultCaps = null;
                }
            } else {
                if (network != null) {
                    if (!network.equals(defaultNetwork)) {
                        defaultNetwork = network;
                        defaultCaps = hasCaps ? caps : null;
                    } else if (hasCaps) {
                        defaultCaps = caps;
                    }
                }
            }
            String fp = computeFingerprintLocked();
            if (!fp.equals(lastFingerprint)) {
                lastFingerprint = fp;
                cooldownUntil.clear();
                usable = hasAnyUsableLocked();
                toNotify = new ArrayList<>(listeners);
            }
        }
        notifyListeners(toNotify, usable);
    }

    private static void notifyListeners(List<NetworkChangeListener> toNotify, boolean usable) {
        if (toNotify == null || toNotify.isEmpty()) {
            return;
        }
        for (NetworkChangeListener listener : toNotify) {
            try {
                listener.onNetworkTopologyChanged(usable);
            } catch (Throwable ignored) {
            }
        }
    }

    private String computeFingerprintLocked() {
        long defHandle = defaultNetwork != null ? safeNetworkHandle(defaultNetwork) : -1L;
        NetworkCapabilities dc = defaultCaps;
        boolean dVpn = dc != null && dc.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
        boolean dWifi = dc != null && dc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI);
        boolean dCell = dc != null && dc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
        boolean dEth = dc != null && dc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
        boolean dNotSusp = dc != null && dc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
        boolean dNotMet = dc != null && dc.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);

        List<LanRoutePolicy.WifiSnapshot> snaps = new ArrayList<>();
        for (WifiEntry entry : wifiNetworks.values()) {
            if (entry != null && isEligibleWifiCaps(entry.caps)) {
                boolean notSusp = entry.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED);
                snaps.add(new LanRoutePolicy.WifiSnapshot(entry.handle, notSusp, extractIpv4Cidrs(entry.linkProperties)));
            }
        }
        return LanRoutePolicy.buildRouteFingerprint(defHandle, dVpn, dWifi, dCell, dEth, dNotSusp, dNotMet, snaps);
    }

    private boolean hasAnyUsableLocked() {
        if (defaultNetwork != null && hasUsableTransport(defaultCaps)) {
            return true;
        }
        for (WifiEntry entry : wifiNetworks.values()) {
            if (entry != null && isEligibleWifiCaps(entry.caps)
                    && entry.caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_SUSPENDED)
                    && !extractIpv4Cidrs(entry.linkProperties).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    @SuppressWarnings("deprecation")
    private List<WifiEntry> queryAllWifiNetworks() {
        List<WifiEntry> result = new ArrayList<>();
        if (cm == null) {
            return result;
        }
        Network[] all;
        try {
            all = cm.getAllNetworks();
        } catch (RuntimeException ignored) {
            return result;
        }
        if (all == null) {
            return result;
        }
        for (Network n : all) {
            if (n == null) {
                continue;
            }
            NetworkCapabilities caps = safeGetCapabilities(n);
            if (!isEligibleWifiCaps(caps)) {
                continue;
            }
            WifiEntry entry = new WifiEntry(n);
            entry.caps = caps;
            entry.linkProperties = safeGetLinkProperties(n);
            result.add(entry);
        }
        return result;
    }

    private static boolean isEligibleWifiCaps(NetworkCapabilities caps) {
        return caps != null
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED);
    }

    private static boolean hasUsableTransport(NetworkCapabilities caps) {
        return caps != null && (
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        );
    }

    private static List<LanRoutePolicy.Ipv4Cidr> extractIpv4Cidrs(LinkProperties lp) {
        List<LanRoutePolicy.Ipv4Cidr> list = new ArrayList<>();
        if (lp == null) {
            return list;
        }
        List<LinkAddress> addrs;
        try {
            addrs = lp.getLinkAddresses();
        } catch (RuntimeException ignored) {
            return list;
        }
        if (addrs == null) {
            return list;
        }
        for (LinkAddress la : addrs) {
            if (la == null) continue;
            InetAddress addr = la.getAddress();
            if (addr instanceof Inet4Address) {
                byte[] bytes = addr.getAddress();
                if (bytes != null && bytes.length == 4) {
                    list.add(new LanRoutePolicy.Ipv4Cidr(LanRoutePolicy.ipv4FromBytes(bytes), la.getPrefixLength()));
                }
            }
        }
        return list;
    }

    private Network safeGetActiveNetwork() {
        try {
            return cm.getActiveNetwork();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private NetworkCapabilities safeGetCapabilities(Network network) {
        try {
            return cm.getNetworkCapabilities(network);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private LinkProperties safeGetLinkProperties(Network network) {
        try {
            return cm.getLinkProperties(network);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static long safeNetworkHandle(Network network) {
        try {
            return network.getNetworkHandle();
        } catch (RuntimeException ignored) {
            return -1L;
        }
    }

    private static String policyKey(long handle) {
        return "p:" + handle;
    }

    private static String routeKey(long handle, String ip) {
        return "r:" + handle + ":" + ip;
    }

    private boolean isCooledDown(String key, long nowElapsed) {
        Long until = cooldownUntil.get(key);
        if (until == null) {
            return false;
        }
        if (until.longValue() <= nowElapsed) {
            cooldownUntil.remove(key, until);
            return false;
        }
        return true;
    }

    private void putCooldown(String key, long untilElapsed) {
        if (cooldownUntil.size() >= MAX_COOLDOWN_ENTRIES) {
            long now = SystemClock.elapsedRealtime();
            Iterator<Map.Entry<String, Long>> it = cooldownUntil.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Long> e = it.next();
                if (e.getValue() == null || e.getValue().longValue() <= now) {
                    it.remove();
                }
            }
            if (cooldownUntil.size() >= MAX_COOLDOWN_ENTRIES) {
                cooldownUntil.clear();
            }
        }
        cooldownUntil.put(key, Long.valueOf(untilElapsed));
    }
}
