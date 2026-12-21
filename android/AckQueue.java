package app.pocketlink;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Durable, idempotent, pairing-isolated queue for POST /v1/ack receipts (PocketLink 0.5).
 * Receipts are only enqueued after a file is finally committed on disk with verified length.
 * Failures (offline, 5xx, legacy 0.4 server returning 404) never interfere with saving.
 */
final class AckQueue {

    private static final String FILE_ACK_QUEUE = "ack_queue.json";
    private static final int MAX_ACKED = 1000;
    private static final int MAX_PENDING = 1000;
    private static final long[] BACKOFF_MS = new long[]{
            5_000L, 15_000L, 30_000L, 60_000L, 120_000L, 300_000L
    };

    private static final ScheduledExecutorService EXEC = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "pocketlink-ack");
        t.setDaemon(true);
        return t;
    });

    private static final AtomicInteger GENERATION = new AtomicInteger(0);
    private static final AtomicBoolean FLUSH_QUEUED = new AtomicBoolean(false);
    private static final AtomicBoolean FLUSH_FORCE = new AtomicBoolean(false);

    // Accessed only on EXEC.
    private static boolean loaded = false;
    private static String stateCert = null;
    private static final LinkedHashMap<String, PendingAck> PENDING = new LinkedHashMap<>();
    private static final LinkedHashSet<String> ACKED = new LinkedHashSet<>();
    private static ScheduledFuture<?> scheduledRetry = null;

    private static final class PendingAck {
        final String id;
        long size;
        int attempts;
        long nextAt;

        PendingAck(String id, long size, int attempts, long nextAt) {
            this.id = id;
            this.size = size;
            this.attempts = attempts;
            this.nextAt = nextAt;
        }
    }

    private AckQueue() {
    }

    /** Enqueues a verified saved receipt for background delivery. Safe on any thread. */
    static void enqueue(Context context, final PairingConfig cfg, final String itemId, final long size) {
        if (context == null || cfg == null || !PairingConfig.isLowerHex(itemId, 32)
                || size < 0L || size > PocketLinkClient.MAX_UPLOAD_BYTES) {
            return;
        }
        final Context app = context.getApplicationContext();
        LanNetworkRouter.init(app);
        final String cert = cfg.getCertSha256Hex();
        if (cert == null || cert.isEmpty()) {
            return;
        }
        final int gen = GENERATION.get();
        EXEC.execute(() -> {
            if (gen != GENERATION.get()) {
                return;
            }
            PairingConfig active = LocalStore.loadPairing(app);
            if (active == null || !cert.equals(active.getCertSha256Hex())) {
                return;
            }
            ensureLoaded(app, cert);
            if (ACKED.contains(itemId)) {
                return;
            }
            PendingAck existing = PENDING.get(itemId);
            if (existing != null) {
                if (existing.size != size) {
                    existing.size = size;
                    existing.attempts = 0;
                }
                existing.nextAt = 0L;
            } else {
                while (PENDING.size() >= MAX_PENDING) {
                    Iterator<String> it = PENDING.keySet().iterator();
                    if (!it.hasNext()) break;
                    it.next();
                    it.remove();
                }
                PENDING.put(itemId, new PendingAck(itemId, size, 0, 0L));
            }
            saveState(app);
            drain(app, gen, false);
        });
    }

    /** Attempts to send any due pending receipts (or all pending receipts immediately if forceNow). */
    static void flush(Context context, final boolean forceNow) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        LanNetworkRouter.init(app);
        if (forceNow) {
            FLUSH_FORCE.set(true);
        }
        if (!FLUSH_QUEUED.compareAndSet(false, true)) {
            return;
        }
        final int gen = GENERATION.get();
        EXEC.execute(() -> {
            FLUSH_QUEUED.set(false);
            boolean force = FLUSH_FORCE.getAndSet(false);
            if (gen != GENERATION.get()) {
                return;
            }
            PairingConfig active = LocalStore.loadPairing(app);
            if (active == null) {
                return;
            }
            String cert = active.getCertSha256Hex();
            if (cert == null || cert.isEmpty()) {
                return;
            }
            ensureLoaded(app, cert);
            if (PENDING.isEmpty()) {
                return;
            }
            if (force) {
                for (PendingAck p : PENDING.values()) {
                    p.nextAt = 0L;
                }
            }
            drain(app, gen, force);
        });
    }

    /** Clears all queued and acknowledged receipts (called on unpair or switching to another PC). */
    static void reset(Context context) {
        GENERATION.incrementAndGet();
        FLUSH_FORCE.set(false);
        FLUSH_QUEUED.set(false);
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext();
        EXEC.execute(() -> {
            cancelScheduled();
            loaded = true;
            stateCert = null;
            PENDING.clear();
            ACKED.clear();
            deleteQuietly(queueFile(app));
        });
    }

    // ------------------------------------------------------------------ EXEC thread only

    private static void drain(final Context app, final int gen, boolean forceNow) {
        if (gen != GENERATION.get() || PENDING.isEmpty()) {
            cancelScheduled();
            return;
        }
        PairingConfig cfg = LocalStore.loadPairing(app);
        if (cfg == null) {
            return;
        }
        String cert = cfg.getCertSha256Hex();
        if (cert == null || !cert.equals(stateCert)) {
            ensureLoaded(app, cert);
            return;
        }

        PocketLinkClient client;
        try {
            client = new PocketLinkClient(cfg);
        } catch (PocketLinkClient.ApiException e) {
            scheduleNext(app, gen, 60_000L);
            return;
        }

        long now = System.currentTimeMillis();
        boolean dirty = false;
        List<PendingAck> snapshot = new ArrayList<>(PENDING.values());

        for (PendingAck entry : snapshot) {
            if (gen != GENERATION.get()) {
                return;
            }
            PairingConfig current = LocalStore.loadPairing(app);
            if (current == null || !cert.equals(current.getCertSha256Hex())) {
                return;
            }
            if (!forceNow && entry.nextAt > now) {
                continue;
            }
            try {
                boolean confirmed = client.acknowledgeSaved(entry.id, entry.size);
                PENDING.remove(entry.id);
                if (confirmed) {
                    recordAcked(entry.id);
                }
                // HTTP 404 (unknown id or legacy <0.5 server): drop without retrying.
                dirty = true;
            } catch (PocketLinkClient.ApiException e) {
                if (gen != GENERATION.get()) {
                    return;
                }
                if (e.getStatusCode() == 409) {
                    // Terminal size mismatch for this record; do not retry forever or mark acked.
                    PENDING.remove(entry.id);
                    dirty = true;
                } else if (e.isAuthError() || e.isCertError()) {
                    entry.nextAt = System.currentTimeMillis() + 60_000L;
                    dirty = true;
                    break;
                } else {
                    entry.attempts++;
                    long delay = BACKOFF_MS[Math.min(entry.attempts - 1, BACKOFF_MS.length - 1)];
                    entry.nextAt = System.currentTimeMillis() + delay;
                    dirty = true;
                    if (e.isNetworkError()) {
                        break;
                    }
                }
            } catch (Exception e) {
                if (gen != GENERATION.get()) {
                    return;
                }
                entry.attempts++;
                long delay = BACKOFF_MS[Math.min(entry.attempts - 1, BACKOFF_MS.length - 1)];
                entry.nextAt = System.currentTimeMillis() + delay;
                dirty = true;
                break;
            }
        }

        if (dirty) {
            saveState(app);
        }

        if (PENDING.isEmpty()) {
            cancelScheduled();
            return;
        }
        long earliest = Long.MAX_VALUE;
        for (PendingAck p : PENDING.values()) {
            if (p.nextAt < earliest) {
                earliest = p.nextAt;
            }
        }
        long delayMs = Math.max(2_000L, earliest - System.currentTimeMillis());
        scheduleNext(app, gen, delayMs);
    }

    private static void scheduleNext(final Context app, final int gen, long delayMs) {
        cancelScheduled();
        scheduledRetry = EXEC.schedule(() -> {
            if (gen == GENERATION.get()) {
                drain(app, gen, false);
            }
        }, delayMs, TimeUnit.MILLISECONDS);
    }

    private static void cancelScheduled() {
        if (scheduledRetry != null) {
            scheduledRetry.cancel(false);
            scheduledRetry = null;
        }
    }

    private static void recordAcked(String id) {
        ACKED.remove(id);
        ACKED.add(id);
        while (ACKED.size() > MAX_ACKED) {
            Iterator<String> it = ACKED.iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    private static void ensureLoaded(Context app, String expectedCert) {
        if (!loaded) {
            loadState(app);
            loaded = true;
        }
        if (expectedCert == null || !expectedCert.equals(stateCert)) {
            boolean hadData = !PENDING.isEmpty() || !ACKED.isEmpty() || stateCert != null;
            stateCert = expectedCert;
            PENDING.clear();
            ACKED.clear();
            cancelScheduled();
            if (hadData) {
                saveState(app);
            }
        }
    }

    private static void loadState(Context app) {
        stateCert = null;
        PENDING.clear();
        ACKED.clear();
        File file = queueFile(app);
        if (!file.isFile()) {
            return;
        }
        try {
            String raw = readUtf8(file, 512 * 1024);
            JSONObject root = new JSONObject(raw);
            String cert = root.optString("cert", "");
            if (!PairingConfig.isLowerHex(cert, 64)) {
                return;
            }
            stateCert = cert;
            JSONArray pendArr = root.optJSONArray("pending");
            if (pendArr != null) {
                int n = Math.min(pendArr.length(), MAX_PENDING);
                for (int i = 0; i < n; i++) {
                    JSONObject o = pendArr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id", "");
                    long size = o.optLong("size", -1L);
                    if (!PairingConfig.isLowerHex(id, 32) || size < 0L || size > PocketLinkClient.MAX_UPLOAD_BYTES) {
                        continue;
                    }
                    int attempts = Math.max(0, o.optInt("attempts", 0));
                    long nextAt = Math.max(0L, o.optLong("nextAt", 0L));
                    PENDING.put(id, new PendingAck(id, size, attempts, nextAt));
                }
            }
            JSONArray ackArr = root.optJSONArray("acked");
            if (ackArr != null) {
                int n = Math.min(ackArr.length(), MAX_ACKED);
                for (int i = 0; i < n; i++) {
                    String id = ackArr.optString(i, "");
                    if (PairingConfig.isLowerHex(id, 32)) {
                        ACKED.add(id);
                    }
                }
            }
        } catch (Exception ignored) {
            stateCert = null;
            PENDING.clear();
            ACKED.clear();
        }
    }

    private static void saveState(Context app) {
        File file = queueFile(app);
        if (stateCert == null || (PENDING.isEmpty() && ACKED.isEmpty())) {
            deleteQuietly(file);
            return;
        }
        try {
            JSONObject root = new JSONObject();
            root.put("cert", stateCert);
            JSONArray pendArr = new JSONArray();
            for (Map.Entry<String, PendingAck> en : PENDING.entrySet()) {
                PendingAck p = en.getValue();
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("size", p.size);
                o.put("attempts", p.attempts);
                o.put("nextAt", p.nextAt);
                pendArr.put(o);
            }
            root.put("pending", pendArr);
            JSONArray ackArr = new JSONArray();
            for (String id : ACKED) {
                ackArr.put(id);
            }
            root.put("acked", ackArr);
            writeAtomically(file, root.toString().getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
            // Best-effort persistence; never disrupt user-facing save flows.
        }
    }

    private static File queueFile(Context app) {
        return new File(app.getNoBackupFilesDir(), FILE_ACK_QUEUE);
    }

    private static void writeAtomically(File target, byte[] data) throws IOException {
        File parent = target.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
            throw new IOException("无法创建存储目录");
        }
        File tmp = new File(parent, target.getName() + ".tmp");
        boolean moved = false;
        try {
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(data);
                fos.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                throw new IOException("写入回执队列失败");
            }
            moved = true;
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }
    }

    private static String readUtf8(File file, int maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("回执队列文件过大");
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
