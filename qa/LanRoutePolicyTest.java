import app.pocketlink.LanRoutePolicy;
import app.pocketlink.LanRoutePolicy.*;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Plain-Java regression test for LanRoutePolicy. Simulated addresses only; no network, no Android. */
public class LanRoutePolicyTest {
    static int failed, total;

    static void check(boolean ok, String name) {
        total++;
        if (!ok) { failed++; System.out.println("FAIL " + name); }
    }

    static int ip(String s) { return LanRoutePolicy.parseIpv4(s).intValue(); }

    static WifiCandidate wifi(long h, int prefix) {
        return new WifiCandidate(h, true, true, true, false, false, false, prefix, null);
    }

    static WifiCandidate with(WifiCandidate c, boolean isWifi, boolean notVpn, boolean notSusp,
                              boolean def, boolean cooled, boolean blocked, int prefix) {
        return new WifiCandidate(c.handle, isWifi, notVpn, notSusp, def, cooled, blocked, prefix, null);
    }

    public static void main(String[] a) throws Exception {
        // parsing and address classes
        check(LanRoutePolicy.parseIpv4("192.168.1.5") != null, "parse ok");
        for (String bad : new String[]{null, "", "1.2.3", "1.2.3.4.5", "256.1.1.1", "01.2.3.4", "1.2.3.x", " 1.2.3.4"})
            check(LanRoutePolicy.parseIpv4(bad) == null, "parse rejects " + bad);
        check(LanRoutePolicy.isLanIpv4("10.0.0.1") && LanRoutePolicy.isLanIpv4("172.16.0.1")
                && LanRoutePolicy.isLanIpv4("172.31.255.1") && LanRoutePolicy.isLanIpv4("192.168.0.1"), "lan ranges");
        check(!LanRoutePolicy.isLanIpv4("172.15.0.1") && !LanRoutePolicy.isLanIpv4("172.32.0.1")
                && !LanRoutePolicy.isLanIpv4("100.64.0.1") && !LanRoutePolicy.isLanIpv4("127.0.0.1")
                && !LanRoutePolicy.isLanIpv4("169.254.1.1") && !LanRoutePolicy.isLanIpv4("203.0.113.5"), "non-lan");
        check(LanRoutePolicy.isTailscaleIpv4(ip("100.64.0.1")) && LanRoutePolicy.isTailscaleIpv4(ip("100.127.255.254"))
                && !LanRoutePolicy.isTailscaleIpv4(ip("100.63.0.1")) && !LanRoutePolicy.isTailscaleIpv4(ip("100.128.0.1")), "cgnat");
        check("10.1.2.3".equals(LanRoutePolicy.formatIpv4(ip("10.1.2.3"))), "format roundtrip");
        check(LanRoutePolicy.ipv4FromBytes(new byte[]{(byte) 192, (byte) 168, 1, 7}) == ip("192.168.1.7"), "from bytes");

        // subnet matching
        check(LanRoutePolicy.isSameLanSubnet(ip("192.168.1.10"), 24, ip("192.168.1.20")), "same /24");
        check(!LanRoutePolicy.isSameLanSubnet(ip("192.168.1.10"), 24, ip("192.168.2.20")), "different /24");
        check(!LanRoutePolicy.isSameLanSubnet(ip("192.168.1.10"), 24, ip("192.168.1.0")), "network addr");
        check(!LanRoutePolicy.isSameLanSubnet(ip("192.168.1.10"), 24, ip("192.168.1.255")), "broadcast addr");
        check(!LanRoutePolicy.isSameLanSubnet(ip("192.168.1.10"), 31, ip("192.168.1.11")), "prefix too long");
        check(!LanRoutePolicy.isSameLanSubnet(ip("10.0.0.1"), 7, ip("10.0.0.2")), "prefix too short");
        check(!LanRoutePolicy.isSameLanSubnet(ip("100.64.0.1"), 24, ip("100.64.0.2")), "cgnat not lan");

        List<Ipv4Cidr> cidrs = Arrays.asList(new Ipv4Cidr(ip("10.0.0.5"), 8),
                new Ipv4Cidr(ip("10.0.1.5"), 24), new Ipv4Cidr(ip("192.168.9.5"), 24));
        check(LanRoutePolicy.bestMatchingPrefix(cidrs, ip("10.0.1.9")) == 24, "longest prefix wins");
        check(LanRoutePolicy.bestMatchingPrefix(cidrs, ip("10.9.9.9")) == 8, "falls back to /8");
        check(LanRoutePolicy.bestMatchingPrefix(cidrs, ip("172.16.0.9")) == -1, "no match");
        check(LanRoutePolicy.bestMatchingPrefix(cidrs, ip("100.64.0.9")) == -1, "cgnat target no match");
        check(LanRoutePolicy.bestMatchingPrefix(null, ip("10.0.0.9")) == -1, "null cidrs");

        // candidate selection
        String t = "192.168.1.20";
        WifiCandidate ok = wifi(1, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(ok), t, t) == ok, "match selects");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(ok), t, "192.168.1.21") == null, "target not the paired address");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(ok), "100.64.0.2", "100.64.0.2") == null, "tailscale target rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(ok), "203.0.113.5", "203.0.113.5") == null, "public target rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(ok), "bad", "bad") == null, "invalid target rejected");
        check(LanRoutePolicy.selectBestWifi(null, t, t) == null && LanRoutePolicy.selectBestWifi(
                new ArrayList<WifiCandidate>(), t, t) == null, "no candidates");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, false, true, false, false, false, 24)), t, t) == null, "vpn rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, false, true, true, false, false, false, 24)), t, t) == null, "non-wifi rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, true, false, false, false, false, 24)), t, t) == null, "suspended rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, true, true, false, false, true, 24)), t, t) == null, "policy blocked rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, true, true, false, false, false, 7)), t, t) == null, "prefix 7 rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, true, true, false, false, false, 31)), t, t) == null, "prefix 31 rejected");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(with(ok, true, true, true, false, false, false, -1)), t, t) == null, "no matching prefix rejected");

        // cooldown: a cooled-down network is skipped and the next eligible one is used
        WifiCandidate cooled = with(wifi(2, 24), true, true, true, true, true, false, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(cooled), t, t) == null, "cooldown only candidate");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(cooled, ok), t, t) == ok, "cooldown skipped for other");
        WifiCandidate recovered = with(cooled, true, true, true, true, false, false, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(recovered, ok), t, t) == recovered, "after cooldown candidate is back");

        // switching preference: longer prefix, then default, then lower handle
        WifiCandidate p16 = wifi(5, 16), p24 = wifi(9, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(p16, p24), t, t) == p24, "longer prefix wins");
        WifiCandidate d = with(wifi(9, 24), true, true, true, true, false, false, 24), n = wifi(3, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(n, d), t, t) == d, "default wins on tie");
        WifiCandidate l1 = wifi(3, 24), l2 = wifi(8, 24);
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(l2, l1), t, t) == l1, "lower handle wins on tie");
        check(LanRoutePolicy.selectBestWifi(Arrays.asList(null, ok), t, t) == ok, "null entry skipped");

        // route fingerprint
        List<WifiSnapshot> s1 = Arrays.asList(
                new WifiSnapshot(2, true, Arrays.asList(new Ipv4Cidr(ip("10.0.0.5"), 24), new Ipv4Cidr(ip("192.168.1.2"), 24))),
                new WifiSnapshot(1, true, Arrays.asList(new Ipv4Cidr(ip("172.16.0.2"), 16))));
        List<WifiSnapshot> s1Shuffled = Arrays.asList(s1.get(1),
                new WifiSnapshot(2, true, Arrays.asList(new Ipv4Cidr(ip("192.168.1.2"), 24), new Ipv4Cidr(ip("10.0.0.5"), 24))));
        String f = LanRoutePolicy.buildRouteFingerprint(7, false, true, false, false, true, true, s1);
        check(f.equals(LanRoutePolicy.buildRouteFingerprint(7, false, true, false, false, true, true, s1Shuffled)), "fingerprint order independent");
        check(!f.equals(LanRoutePolicy.buildRouteFingerprint(7, true, true, false, false, true, true, s1)), "fingerprint sees vpn");
        check(!f.equals(LanRoutePolicy.buildRouteFingerprint(8, false, true, false, false, true, true, s1)), "fingerprint sees default handle");
        List<WifiSnapshot> s2 = Arrays.asList(s1.get(0), new WifiSnapshot(1, true, Arrays.asList(new Ipv4Cidr(ip("172.16.0.3"), 16))));
        check(!f.equals(LanRoutePolicy.buildRouteFingerprint(7, false, true, false, false, true, true, s2)), "fingerprint sees ip change");
        check(LanRoutePolicy.buildRouteFingerprint(7, false, true, false, false, true, true, null).endsWith("|w="), "fingerprint empty wifi");

        // debouncer: bursts collapse to one run; cancel and close suppress it
        ScheduledExecutorService ex = Executors.newSingleThreadScheduledExecutor();
        try {
            final AtomicInteger runs = new AtomicInteger();
            Runnable inc = new Runnable() { public void run() { runs.incrementAndGet(); } };
            Debouncer db = new Debouncer(80, ex, inc);
            for (int i = 0; i < 5; i++) { db.trigger(); Thread.sleep(10); }
            check(runs.get() == 0, "debounce waits for quiet period");
            Thread.sleep(300);
            check(runs.get() == 1, "debounce burst runs once");
            db.trigger(); db.cancel(); Thread.sleep(250);
            check(runs.get() == 1, "cancel suppresses run");
            db.trigger(); Thread.sleep(250);
            check(runs.get() == 2, "usable after cancel");
            db.trigger(); db.close(); Thread.sleep(250);
            check(runs.get() == 2 && db.isClosed(), "close suppresses run");
            db.trigger(); Thread.sleep(150);
            check(runs.get() == 2, "closed ignores trigger");
        } finally { ex.shutdownNow(); }

        System.out.println(total + " checks, " + failed + " failed");
        if (failed > 0) System.exit(1);
    }
}
