package app.pocketlink;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HttpsURLConnection;

/** Keep the visible inbox current without requiring notification permission. */
final class LiveInbox {
    private final Context app;
    private final AtomicReference<HttpsURLConnection> connection = new AtomicReference<>();
    private volatile boolean done;
    private final Thread worker = new Thread(this::observe, "PocketLinkVisible");

    LiveInbox(Context ctx) {
        app = ctx.getApplicationContext();
        worker.start();
    }

    void close() {
        done = true;
        worker.interrupt();
        HttpsURLConnection c = connection.getAndSet(null);
        if (c != null) new Thread(() -> PocketLinkClient.disconnectQuietly(c), "PocketLinkStop").start();
    }

    private void observe() {
        long retry = 1500, checked = 0;
        String lastFp = TransferItem.listFingerprint(LocalStore.loadItems(app));
        String lastCert = "";
        while (!done) {
            try {
                if (WatchService.isRunning()) {
                    Thread.sleep(1700);
                    continue;
                }
                PairingConfig cfg = LocalStore.loadPairing(app);
                if (cfg == null) {
                    Thread.sleep(1500);
                    continue;
                }
                String cert = cfg.getCertSha256Hex();
                if (!cert.equals(lastCert)) {
                    lastCert = cert;
                    lastFp = TransferItem.listFingerprint(LocalStore.loadItems(app));
                }
                String prev = LocalStore.getLatestItemId(app);
                TransferItem.ListResult resp = new PocketLinkClient(cfg).waitUpdatesWithRevoked(prev, connection);
                if (done || WatchService.isRunning()) continue;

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
                        Thread.sleep(retry);
                        retry = Math.min(retry * 2, 20000);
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
                } else {
                    retry = 1500;
                }
                if (checked == 0 || SystemClock.elapsedRealtime() - checked >= 60000) {
                    AutoSave.enqueueFromServer(app);
                    AckQueue.flush(app, false);
                    checked = SystemClock.elapsedRealtime();
                }
            } catch (InterruptedException stop) {
                return;
            } catch (Exception offline) {
                if (done) return;
                try { Thread.sleep(retry); } catch (InterruptedException stop) { return; }
                retry = Math.min(retry * 2, 20000);
            }
        }
    }
}
