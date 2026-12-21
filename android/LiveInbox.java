package app.pocketlink;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HttpsURLConnection;

/** Keep the visible inbox current without requiring notification permission. */
final class LiveInbox {
    private final Context app;
    private final LanNetworkRouter router;
    private final Object sleepLock = new Object();
    private final AtomicReference<HttpsURLConnection> connection = new AtomicReference<>();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicBoolean forceQueueCheck = new AtomicBoolean(false);
    private final LanRoutePolicy.Debouncer reconnectDebouncer;
    private final LanNetworkRouter.NetworkChangeListener networkListener;
    private boolean networkWoke;
    private final Thread worker = new Thread(this::observe, "PocketLinkVisible");

    LiveInbox(Context ctx) {
        app = ctx.getApplicationContext();
        router = LanNetworkRouter.get(app);
        reconnectDebouncer = new LanRoutePolicy.Debouncer(
                LanRoutePolicy.DEFAULT_DEBOUNCE_MS,
                LanNetworkRouter.debounceScheduler(),
                this::handleNetworkSwitch
        );
        networkListener = hasAny -> {
            if (!closed.get()) {
                reconnectDebouncer.trigger();
            }
        };
        if (router != null) {
            router.addListener(networkListener);
        }
        worker.start();
    }

    void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (router != null) {
            router.removeListener(networkListener);
        }
        reconnectDebouncer.close();
        synchronized (sleepLock) {
            sleepLock.notifyAll();
        }
        worker.interrupt();
        HttpsURLConnection c = connection.getAndSet(null);
        if (c != null) {
            LanNetworkRouter.disconnectAsync(c);
        }
    }

    private void handleNetworkSwitch() {
        if (closed.get() || WatchService.isRunning()) {
            return;
        }
        synchronized (sleepLock) {
            networkWoke = true;
            sleepLock.notifyAll();
        }
        HttpsURLConnection c = connection.getAndSet(null);
        if (c != null) {
            LanNetworkRouter.disconnectAsync(c);
        }
        PairingConfig cfg = LocalStore.loadPairing(app);
        if (cfg != null && (router == null || router.hasAnyUsableNetwork(cfg.getIp()))) {
            forceQueueCheck.set(true);
            AckQueue.flush(app, true);
            AutoSave.enqueue(app);
        }
    }

    private boolean waitForDelay(long delayMs) throws InterruptedException {
        long end = SystemClock.elapsedRealtime() + delayMs;
        synchronized (sleepLock) {
            while (!closed.get() && !networkWoke) {
                long rem = end - SystemClock.elapsedRealtime();
                if (rem <= 0L) {
                    return false;
                }
                sleepLock.wait(rem);
            }
            boolean woke = networkWoke;
            networkWoke = false;
            return woke && !closed.get();
        }
    }

    private void observe() {
        long retry = 1500, checked = 0;
        String lastFp = TransferItem.listFingerprint(LocalStore.loadItems(app));
        String lastCert = "";
        while (!closed.get()) {
            try {
                if (WatchService.isRunning()) {
                    synchronized (sleepLock) {
                        networkWoke = false;
                    }
                    waitForDelay(1700);
                    continue;
                }
                PairingConfig cfg = LocalStore.loadPairing(app);
                if (cfg == null) {
                    waitForDelay(1500);
                    continue;
                }
                String cert = cfg.getCertSha256Hex();
                if (!cert.equals(lastCert)) {
                    lastCert = cert;
                    lastFp = TransferItem.listFingerprint(LocalStore.loadItems(app));
                }
                synchronized (sleepLock) {
                    networkWoke = false;
                }
                String prev = LocalStore.getLatestItemId(app);
                TransferItem.ListResult resp = new PocketLinkClient(cfg)
                        .waitUpdatesWithRevoked(prev, closed, connection);
                if (closed.get() || WatchService.isRunning()) continue;

                PairingConfig current = LocalStore.loadPairing(app);
                if (current == null || !cert.equals(current.getCertSha256Hex())
                        || !cfg.getTokenHex().equals(current.getTokenHex())) {
                    continue;
                }

                List<String> newlyRevoked = LocalStore.recordRevokedIds(app, cert, resp.revoked);
                if (!resp.revoked.isEmpty()) {
                    AutoSave.handleRevokedIds(app, cert, resp.revoked);
                }
                Set<String> allRevoked = LocalStore.loadRevokedIds(app, cert);

                List<TransferItem> next = resp.items;
                String top = next.isEmpty() ? "" : next.get(0).id;
                String nextFp = TransferItem.listFingerprint(next);
                boolean changed = !nextFp.equals(lastFp) || !newlyRevoked.isEmpty();

                if (changed) {
                    if (!LocalStore.saveIfBound(app, cfg, next)) {
                        boolean woke = waitForDelay(retry);
                        retry = woke ? 1500 : Math.min(retry * 2, 20000);
                        continue;
                    }
                    ChatStore.mergeIncoming(app, cert, next, allRevoked, AutoSave.savedChecker(app, cert), true);
                    lastFp = nextFp;
                    retry = 1500;
                    WatchService.updateKnownLatestId(top);
                    Intent bc = new Intent(WatchService.BROADCAST_ITEMS_UPDATED)
                            .setPackage(app.getPackageName());
                    if (!newlyRevoked.isEmpty()) {
                        bc.putStringArrayListExtra(WatchService.EXTRA_REVOKED_IDS, new ArrayList<>(newlyRevoked));
                    }
                    app.sendBroadcast(bc);
                    checked = 0;
                    forceQueueCheck.set(false);
                } else {
                    retry = 1500;
                }
                if (checked == 0 || forceQueueCheck.getAndSet(false)
                        || SystemClock.elapsedRealtime() - checked >= 60000) {
                    AutoSave.enqueueFromServer(app);
                    AckQueue.flush(app, false);
                    checked = SystemClock.elapsedRealtime();
                }
            } catch (InterruptedException stop) {
                return;
            } catch (Exception offline) {
                if (closed.get()) return;
                try {
                    boolean woke = waitForDelay(retry);
                    retry = woke ? 1500 : Math.min(retry * 2, 20000);
                } catch (InterruptedException stop) {
                    return;
                }
            }
        }
    }
}
