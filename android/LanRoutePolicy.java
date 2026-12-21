package app.pocketlink;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Pure-Java routing policy helpers for single-request non-VPN WiFi LAN direct connections
 * and debounced network-switch wakeup (PocketLink 0.6.1).
 * Kept free of Android framework imports so it is directly testable on a plain JVM.
 */
public final class LanRoutePolicy {

    public static final int MIN_LAN_PREFIX = 8;
    public static final int MAX_LAN_PREFIX = 30;
    public static final long DEFAULT_DEBOUNCE_MS = 600L;

    private LanRoutePolicy() {
    }

    public static final class Ipv4Cidr {
        public final int address;
        public final int prefixLength;

        public Ipv4Cidr(int address, int prefixLength) {
            this.address = address;
            this.prefixLength = prefixLength;
        }

        public String toCanonicalString() {
            return formatIpv4(address) + "/" + prefixLength;
        }
    }

    public static final class WifiCandidate {
        public final long handle;
        public final boolean isWifi;
        public final boolean notVpn;
        public final boolean notSuspended;
        public final boolean isDefault;
        public final boolean cooledDown;
        public final boolean policyBlocked;
        public final int bestPrefixLength;
        public final Object tag;

        public WifiCandidate(
                long handle,
                boolean isWifi,
                boolean notVpn,
                boolean notSuspended,
                boolean isDefault,
                boolean cooledDown,
                boolean policyBlocked,
                int bestPrefixLength,
                Object tag
        ) {
            this.handle = handle;
            this.isWifi = isWifi;
            this.notVpn = notVpn;
            this.notSuspended = notSuspended;
            this.isDefault = isDefault;
            this.cooledDown = cooledDown;
            this.policyBlocked = policyBlocked;
            this.bestPrefixLength = bestPrefixLength;
            this.tag = tag;
        }
    }

    public static final class WifiSnapshot {
        public final long handle;
        public final boolean notSuspended;
        public final List<Ipv4Cidr> ipv4Cidrs;

        public WifiSnapshot(long handle, boolean notSuspended, List<Ipv4Cidr> ipv4Cidrs) {
            this.handle = handle;
            this.notSuspended = notSuspended;
            this.ipv4Cidrs = ipv4Cidrs != null ? ipv4Cidrs : Collections.<Ipv4Cidr>emptyList();
        }
    }

    /**
     * Parses a strict dotted-quad IPv4 string (no whitespace, no leading zeros) into a 32-bit int.
     * Returns null if invalid.
     */
    public static Integer parseIpv4(String ip) {
        if (ip == null || ip.isEmpty() || ip.length() > 15) {
            return null;
        }
        String[] segs = ip.split("\\.", -1);
        if (segs.length != 4) {
            return null;
        }
        int result = 0;
        for (int i = 0; i < 4; i++) {
            String s = segs[i];
            if (s.isEmpty() || s.length() > 3) {
                return null;
            }
            if (s.length() > 1 && s.charAt(0) == '0') {
                return null;
            }
            int val = 0;
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                if (c < '0' || c > '9') {
                    return null;
                }
                val = val * 10 + (c - '0');
            }
            if (val > 255) {
                return null;
            }
            result = (result << 8) | val;
        }
        return result;
    }

    public static int ipv4FromBytes(byte[] bytes) {
        if (bytes == null || bytes.length != 4) {
            throw new IllegalArgumentException("Expected 4 IPv4 bytes");
        }
        return ((bytes[0] & 0xFF) << 24)
                | ((bytes[1] & 0xFF) << 16)
                | ((bytes[2] & 0xFF) << 8)
                | (bytes[3] & 0xFF);
    }

    public static String formatIpv4(int ipv4) {
        return ((ipv4 >>> 24) & 0xFF) + "."
                + ((ipv4 >>> 16) & 0xFF) + "."
                + ((ipv4 >>> 8) & 0xFF) + "."
                + (ipv4 & 0xFF);
    }

    /**
     * Returns true strictly for RFC 1918 LAN IPv4 ranges (10/8, 172.16/12, 192.168/16).
     * Explicitly excludes Tailscale/CGNAT (100.64.0.0/10), loopback, link-local, and public IPs.
     */
    public static boolean isLanIpv4(int ipv4) {
        int a = (ipv4 >>> 24) & 0xFF;
        int b = (ipv4 >>> 16) & 0xFF;
        if (a == 10) {
            return true;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }
        return a == 192 && b == 168;
    }

    public static boolean isLanIpv4(String ip) {
        Integer parsed = parseIpv4(ip);
        return parsed != null && isLanIpv4(parsed.intValue());
    }

    /** Returns true for RFC 6598 (100.64.0.0/10), used by Tailscale. */
    public static boolean isTailscaleIpv4(int ipv4) {
        int a = (ipv4 >>> 24) & 0xFF;
        int b = (ipv4 >>> 16) & 0xFF;
        return a == 100 && b >= 64 && b <= 127;
    }

    /**
     * Returns true when both local and target are RFC 1918 LAN IPv4 addresses in the same subnet
     * with a valid LAN prefix length (8..30), and target is not the subnet network/broadcast address.
     */
    public static boolean isSameLanSubnet(int localIpv4, int prefixLength, int targetIpv4) {
        if (prefixLength < MIN_LAN_PREFIX || prefixLength > MAX_LAN_PREFIX) {
            return false;
        }
        if (!isLanIpv4(localIpv4) || !isLanIpv4(targetIpv4)) {
            return false;
        }
        int mask = 0xFFFFFFFF << (32 - prefixLength);
        if ((localIpv4 & mask) != (targetIpv4 & mask)) {
            return false;
        }
        int hostMask = ~mask;
        int hostPart = targetIpv4 & hostMask;
        return hostPart != 0 && hostPart != hostMask;
    }

    public static int bestMatchingPrefix(List<Ipv4Cidr> cidrs, int targetIpv4) {
        if (cidrs == null || cidrs.isEmpty() || !isLanIpv4(targetIpv4)) {
            return -1;
        }
        int best = -1;
        for (Ipv4Cidr cidr : cidrs) {
            if (cidr != null && isSameLanSubnet(cidr.address, cidr.prefixLength, targetIpv4)) {
                if (cidr.prefixLength > best) {
                    best = cidr.prefixLength;
                }
            }
        }
        return best;
    }

    /**
     * Selects the best eligible non-VPN WiFi candidate for a paired RFC 1918 LAN IPv4 target.
     * Returns null when the target is unpaired, Tailscale, public, different subnet, or no candidate qualifies.
     */
    public static WifiCandidate selectBestWifi(List<WifiCandidate> candidates, String targetIp, String pairedIp) {
        if (candidates == null || candidates.isEmpty() || targetIp == null || pairedIp == null) {
            return null;
        }
        if (!pairedIp.equals(targetIp)) {
            return null;
        }
        Integer parsedTarget = parseIpv4(targetIp);
        if (parsedTarget == null || !isLanIpv4(parsedTarget.intValue())) {
            return null;
        }
        WifiCandidate best = null;
        for (WifiCandidate c : candidates) {
            if (c == null || !c.isWifi || !c.notVpn || !c.notSuspended
                    || c.cooledDown || c.policyBlocked
                    || c.bestPrefixLength < MIN_LAN_PREFIX || c.bestPrefixLength > MAX_LAN_PREFIX) {
                continue;
            }
            if (best == null || isBetterCandidate(c, best)) {
                best = c;
            }
        }
        return best;
    }

    private static boolean isBetterCandidate(WifiCandidate a, WifiCandidate b) {
        if (a.bestPrefixLength != b.bestPrefixLength) {
            return a.bestPrefixLength > b.bestPrefixLength;
        }
        if (a.isDefault != b.isDefault) {
            return a.isDefault;
        }
        return a.handle < b.handle;
    }

    /**
     * Builds a canonical fingerprint capturing meaningful topology/VPN/WiFi-IPv4 changes
     * while ignoring noisy signal-strength (RSSI) or bandwidth updates.
     */
    public static String buildRouteFingerprint(
            long defaultHandle,
            boolean defaultHasVpn,
            boolean defaultHasWifi,
            boolean defaultHasCell,
            boolean defaultHasEthernet,
            boolean defaultNotSuspended,
            boolean defaultNotMetered,
            List<WifiSnapshot> wifiSnapshots
    ) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("d=").append(defaultHandle)
                .append(':').append(defaultHasVpn ? 'V' : '-')
                .append(defaultHasWifi ? 'W' : '-')
                .append(defaultHasCell ? 'C' : '-')
                .append(defaultHasEthernet ? 'E' : '-')
                .append(defaultNotSuspended ? 'A' : 'S')
                .append(defaultNotMetered ? 'U' : 'M')
                .append("|w=");
        if (wifiSnapshots != null && !wifiSnapshots.isEmpty()) {
            List<WifiSnapshot> sorted = new ArrayList<>(wifiSnapshots);
            Collections.sort(sorted, new Comparator<WifiSnapshot>() {
                @Override
                public int compare(WifiSnapshot o1, WifiSnapshot o2) {
                    return Long.compare(o1.handle, o2.handle);
                }
            });
            for (int i = 0; i < sorted.size(); i++) {
                WifiSnapshot ws = sorted.get(i);
                if (ws == null) continue;
                if (i > 0) sb.append(';');
                sb.append(ws.handle).append(':').append(ws.notSuspended ? 'A' : 'S').append(':');
                List<String> cidrs = new ArrayList<>();
                for (Ipv4Cidr c : ws.ipv4Cidrs) {
                    if (c != null) {
                        cidrs.add(c.toCanonicalString());
                    }
                }
                Collections.sort(cidrs);
                for (int j = 0; j < cidrs.size(); j++) {
                    if (j > 0) sb.append(',');
                    sb.append(cidrs.get(j));
                }
            }
        }
        return sb.toString();
    }

    /**
     * Thread-safe trailing-edge debouncer backed by a shared ScheduledExecutorService.
     * Calling close() permanently cancels pending executions without shutting down the shared executor.
     */
    public static final class Debouncer {
        private final long delayMs;
        private final Runnable task;
        private final ScheduledExecutorService scheduler;
        private final Object lock = new Object();
        private ScheduledFuture<?> pending;
        private long seq;
        private boolean closed;

        public Debouncer(long delayMs, ScheduledExecutorService scheduler, Runnable task) {
            if (delayMs < 0L || scheduler == null || task == null) {
                throw new IllegalArgumentException("Invalid debouncer arguments");
            }
            this.delayMs = delayMs;
            this.scheduler = scheduler;
            this.task = task;
        }

        public void trigger() {
            final long mySeq;
            synchronized (lock) {
                if (closed) {
                    return;
                }
                if (pending != null) {
                    pending.cancel(false);
                    pending = null;
                }
                mySeq = ++seq;
                try {
                    pending = scheduler.schedule(new Runnable() {
                        @Override
                        public void run() {
                            synchronized (lock) {
                                if (closed || mySeq != seq) {
                                    return;
                                }
                                pending = null;
                            }
                            task.run();
                        }
                    }, delayMs, TimeUnit.MILLISECONDS);
                } catch (RuntimeException rejected) {
                    pending = null;
                }
            }
        }

        public void cancel() {
            synchronized (lock) {
                seq++;
                if (pending != null) {
                    pending.cancel(false);
                    pending = null;
                }
            }
        }

        public void close() {
            synchronized (lock) {
                closed = true;
                seq++;
                if (pending != null) {
                    pending.cancel(false);
                    pending = null;
                }
            }
        }

        public boolean isClosed() {
            synchronized (lock) {
                return closed;
            }
        }
    }
}
