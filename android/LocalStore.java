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
import java.util.Collection;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Private app-only storage in noBackupFilesDir (never backed up or transferred).
 */
public final class LocalStore {

    private static final String FILE_PAIRING = "pairing.json";
    private static final String FILE_ITEMS = "items_cache.json";
    private static final String FILE_HIDDEN = "hidden_records.json";
    private static final String FILE_REVOKED = "revoked_records.json";
    private static final String DIR_PREVIEW = "preview";
    private static final long MAX_PREVIEW_CACHE_BYTES = 40L * 1024L * 1024L;
    private static final int MAX_HIDDEN_IDS_PER_CERT = 2000;
    private static final int MAX_HIDDEN_CERTS = 8;
    private static final int MAX_REVOKED_IDS_PER_CERT = 2000;
    private static final int MAX_REVOKED_CERTS = 8;

    private static final Object LOCK = new Object();
    private static boolean pairingLoaded = false;
    private static PairingConfig cachedPairing = null;
    private static boolean hiddenLoaded = false;
    private static final LinkedHashMap<String, LinkedHashSet<String>> HIDDEN_BY_CERT = new LinkedHashMap<>();
    private static boolean revokedLoaded = false;
    private static final LinkedHashMap<String, LinkedHashSet<String>> REVOKED_BY_CERT = new LinkedHashMap<>();

    private LocalStore() {
    }

    public static void savePairing(Context context, PairingConfig config) throws IOException {
        synchronized (LOCK) {
            try {
                File target = new File(context.getNoBackupFilesDir(), FILE_PAIRING);
                writeAtomically(target, config.toJson().toString().getBytes(StandardCharsets.UTF_8));
                cachedPairing = config;
                pairingLoaded = true;
            } catch (Exception e) {
                if (e instanceof IOException) {
                    throw (IOException) e;
                }
                throw new IOException("保存配对配置失败", e);
            }
        }
    }

    public static PairingConfig loadPairing(Context context) {
        synchronized (LOCK) {
            if (pairingLoaded) {
                return cachedPairing;
            }
            File target = new File(context.getNoBackupFilesDir(), FILE_PAIRING);
            if (!target.isFile()) {
                cachedPairing = null;
                pairingLoaded = true;
                return null;
            }
            try {
                String text = readUtf8File(target, 16 * 1024);
                cachedPairing = PairingConfig.fromJson(new JSONObject(text));
                pairingLoaded = true;
                return cachedPairing;
            } catch (Exception e) {
                cachedPairing = null;
                pairingLoaded = true;
                return null;
            }
        }
    }

    public static void clearPairingAndData(Context context) {
        synchronized (LOCK) {
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_PAIRING));
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_ITEMS));
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_HIDDEN));
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_REVOKED));
            deleteDirectory(getPreviewDir(context));
            cachedPairing = null;
            pairingLoaded = true;
            HIDDEN_BY_CERT.clear();
            hiddenLoaded = true;
            REVOKED_BY_CERT.clear();
            revokedLoaded = true;
        }
    }

    /** Clears cached items and previews while keeping the active pairing configuration intact. */
    public static void clearCachedDataOnly(Context context) {
        synchronized (LOCK) {
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_ITEMS));
            deleteDirectory(getPreviewDir(context));
        }
    }

    public static boolean saveItems(Context context, List<TransferItem> items) {
        synchronized (LOCK) {
            try {
                File target = new File(context.getNoBackupFilesDir(), FILE_ITEMS);
                String json = TransferItem.toListJson(items);
                writeAtomically(target, json.getBytes(StandardCharsets.UTF_8));
                return true;
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    // A response can arrive after the user has unpaired or switched PCs.
    public static boolean saveIfBound(Context context, PairingConfig expected, List<TransferItem> items) {
        synchronized (LOCK) {
            PairingConfig now = loadPairing(context);
            if (now == null || expected == null ||
                !expected.getCertSha256Hex().equals(now.getCertSha256Hex()) ||
                !expected.getTokenHex().equals(now.getTokenHex())) return false;
            return saveItems(context, items);
        }
    }

    public static List<TransferItem> loadItems(Context context) {
        synchronized (LOCK) {
            File target = new File(context.getNoBackupFilesDir(), FILE_ITEMS);
            if (!target.isFile()) {
                return new ArrayList<>();
            }
            try {
                String json = readUtf8File(target, 2 * 1024 * 1024);
                return TransferItem.parseListJson(json);
            } catch (Exception e) {
                return new ArrayList<>();
            }
        }
    }

    public static String getLatestItemId(Context context) {
        List<TransferItem> items = loadItems(context);
        if (items.isEmpty()) {
            return "";
        }
        return items.get(0).id;
    }

    /** Returns locally hidden receive-record IDs isolated by pairing certificate fingerprint. */
    public static Set<String> loadHiddenIds(Context context, String certSha256Hex) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64)) {
                return new HashSet<>();
            }
            ensureHiddenLoadedLocked(context);
            LinkedHashSet<String> set = HIDDEN_BY_CERT.get(certSha256Hex);
            return set == null ? new HashSet<String>() : new HashSet<>(set);
        }
    }

    /** Persists one or more hidden receive-record IDs for the given pairing certificate. */
    public static boolean hideItemIds(Context context, String certSha256Hex, Collection<String> ids) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || ids == null || ids.isEmpty()) {
                return false;
            }
            ensureHiddenLoadedLocked(context);
            LinkedHashSet<String> existing = HIDDEN_BY_CERT.get(certSha256Hex);
            LinkedHashSet<String> next = existing == null
                    ? new LinkedHashSet<String>()
                    : new LinkedHashSet<>(existing);
            boolean changed = false;
            for (String id : ids) {
                if (PairingConfig.isLowerHex(id, 32)) {
                    if (next.add(id)) {
                        changed = true;
                    }
                }
            }
            if (!changed) {
                return true;
            }
            while (next.size() > MAX_HIDDEN_IDS_PER_CERT) {
                Iterator<String> it = next.iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            LinkedHashMap<String, LinkedHashSet<String>> backup = new LinkedHashMap<>();
            for (Map.Entry<String, LinkedHashSet<String>> en : HIDDEN_BY_CERT.entrySet()) {
                backup.put(en.getKey(), new LinkedHashSet<>(en.getValue()));
            }
            HIDDEN_BY_CERT.remove(certSha256Hex);
            HIDDEN_BY_CERT.put(certSha256Hex, next);
            while (HIDDEN_BY_CERT.size() > MAX_HIDDEN_CERTS) {
                Iterator<String> it = HIDDEN_BY_CERT.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            if (!saveHiddenLocked(context)) {
                HIDDEN_BY_CERT.clear();
                HIDDEN_BY_CERT.putAll(backup);
                return false;
            }
            return true;
        }
    }

    /** Removes one or more IDs from the hidden set (used for 5-second undo). */
    public static boolean unhideItemIds(Context context, String certSha256Hex, Collection<String> ids) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || ids == null || ids.isEmpty()) {
                return false;
            }
            ensureHiddenLoadedLocked(context);
            LinkedHashSet<String> existing = HIDDEN_BY_CERT.get(certSha256Hex);
            if (existing == null || existing.isEmpty()) {
                return true;
            }
            LinkedHashSet<String> next = new LinkedHashSet<>(existing);
            boolean changed = false;
            for (String id : ids) {
                if (PairingConfig.isLowerHex(id, 32) && next.remove(id)) {
                    changed = true;
                }
            }
            if (!changed) {
                return true;
            }
            LinkedHashMap<String, LinkedHashSet<String>> backup = copyByCert(HIDDEN_BY_CERT);
            if (next.isEmpty()) {
                HIDDEN_BY_CERT.remove(certSha256Hex);
            } else {
                HIDDEN_BY_CERT.put(certSha256Hex, next);
            }
            if (!saveHiddenLocked(context)) {
                HIDDEN_BY_CERT.clear();
                HIDDEN_BY_CERT.putAll(backup);
                return false;
            }
            return true;
        }
    }

    /** Returns persisted revoked incoming-record IDs isolated by pairing certificate fingerprint. */
    public static Set<String> loadRevokedIds(Context context, String certSha256Hex) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64)) {
                return new HashSet<>();
            }
            ensureRevokedLoadedLocked(context);
            LinkedHashSet<String> set = REVOKED_BY_CERT.get(certSha256Hex);
            return set == null ? new HashSet<String>() : new HashSet<>(set);
        }
    }

    /** True if the given 32-char hex ID has been recorded as revoked for the pairing certificate. */
    public static boolean isRevoked(Context context, String certSha256Hex, String id) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || !PairingConfig.isLowerHex(id, 32)) {
                return false;
            }
            ensureRevokedLoadedLocked(context);
            LinkedHashSet<String> set = REVOKED_BY_CERT.get(certSha256Hex);
            return set != null && set.contains(id);
        }
    }

    /**
     * Persists revoked IDs reported by the desktop peer and returns the list of newly recorded IDs.
     * Never deletes any already-saved local files.
     */
    public static List<String> recordRevokedIds(Context context, String certSha256Hex, Collection<String> ids) {
        List<String> added = new ArrayList<>();
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || ids == null || ids.isEmpty()) {
                return added;
            }
            ensureRevokedLoadedLocked(context);
            LinkedHashSet<String> existing = REVOKED_BY_CERT.get(certSha256Hex);
            LinkedHashSet<String> next = existing == null
                    ? new LinkedHashSet<String>()
                    : new LinkedHashSet<>(existing);
            for (String id : ids) {
                if (PairingConfig.isLowerHex(id, 32) && next.add(id)) {
                    added.add(id);
                }
            }
            if (added.isEmpty()) {
                return added;
            }
            while (next.size() > MAX_REVOKED_IDS_PER_CERT) {
                Iterator<String> it = next.iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            LinkedHashMap<String, LinkedHashSet<String>> backup = copyByCert(REVOKED_BY_CERT);
            REVOKED_BY_CERT.remove(certSha256Hex);
            REVOKED_BY_CERT.put(certSha256Hex, next);
            while (REVOKED_BY_CERT.size() > MAX_REVOKED_CERTS) {
                Iterator<String> it = REVOKED_BY_CERT.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            if (!saveIdMapLocked(context, FILE_REVOKED, REVOKED_BY_CERT)) {
                REVOKED_BY_CERT.clear();
                REVOKED_BY_CERT.putAll(backup);
                added.clear();
            }
            return added;
        }
    }

    private static LinkedHashMap<String, LinkedHashSet<String>> copyByCert(
            LinkedHashMap<String, LinkedHashSet<String>> src) {
        LinkedHashMap<String, LinkedHashSet<String>> backup = new LinkedHashMap<>();
        for (Map.Entry<String, LinkedHashSet<String>> en : src.entrySet()) {
            backup.put(en.getKey(), new LinkedHashSet<>(en.getValue()));
        }
        return backup;
    }

    private static void ensureHiddenLoadedLocked(Context context) {
        if (hiddenLoaded) {
            return;
        }
        HIDDEN_BY_CERT.clear();
        File target = new File(context.getNoBackupFilesDir(), FILE_HIDDEN);
        if (target.isFile()) {
            try {
                String text = readUtf8File(target, 1024 * 1024);
                JSONObject root = new JSONObject(text);
                JSONObject byCert = root.optJSONObject("byCert");
                if (byCert != null) {
                    Iterator<String> keys = byCert.keys();
                    while (keys.hasNext() && HIDDEN_BY_CERT.size() < MAX_HIDDEN_CERTS) {
                        String cert = keys.next();
                        if (!PairingConfig.isLowerHex(cert, 64)) continue;
                        JSONArray arr = byCert.optJSONArray(cert);
                        if (arr == null) continue;
                        LinkedHashSet<String> ids = new LinkedHashSet<>();
                        int limit = Math.min(arr.length(), MAX_HIDDEN_IDS_PER_CERT);
                        for (int i = 0; i < limit; i++) {
                            String id = arr.optString(i, "");
                            if (PairingConfig.isLowerHex(id, 32)) {
                                ids.add(id);
                            }
                        }
                        if (!ids.isEmpty()) {
                            HIDDEN_BY_CERT.put(cert, ids);
                        }
                    }
                }
            } catch (Exception ignored) {
                HIDDEN_BY_CERT.clear();
            }
        }
        hiddenLoaded = true;
    }

    private static boolean saveHiddenLocked(Context context) {
        return saveIdMapLocked(context, FILE_HIDDEN, HIDDEN_BY_CERT);
    }

    private static void ensureRevokedLoadedLocked(Context context) {
        if (revokedLoaded) {
            return;
        }
        loadIdMapLocked(context, FILE_REVOKED, REVOKED_BY_CERT, MAX_REVOKED_CERTS, MAX_REVOKED_IDS_PER_CERT);
        revokedLoaded = true;
    }

    private static void loadIdMapLocked(Context context, String fileName,
                                        LinkedHashMap<String, LinkedHashSet<String>> dest,
                                        int maxCerts, int maxIdsPerCert) {
        dest.clear();
        File target = new File(context.getNoBackupFilesDir(), fileName);
        if (!target.isFile()) {
            return;
        }
        try {
            String text = readUtf8File(target, 1024 * 1024);
            JSONObject root = new JSONObject(text);
            JSONObject byCert = root.optJSONObject("byCert");
            if (byCert != null) {
                Iterator<String> keys = byCert.keys();
                while (keys.hasNext() && dest.size() < maxCerts) {
                    String cert = keys.next();
                    if (!PairingConfig.isLowerHex(cert, 64)) continue;
                    JSONArray arr = byCert.optJSONArray(cert);
                    if (arr == null) continue;
                    LinkedHashSet<String> ids = new LinkedHashSet<>();
                    int limit = Math.min(arr.length(), maxIdsPerCert);
                    for (int i = 0; i < limit; i++) {
                        String id = arr.optString(i, "");
                        if (PairingConfig.isLowerHex(id, 32)) {
                            ids.add(id);
                        }
                    }
                    if (!ids.isEmpty()) {
                        dest.put(cert, ids);
                    }
                }
            }
        } catch (Exception ignored) {
            dest.clear();
        }
    }

    private static boolean saveIdMapLocked(Context context, String fileName,
                                           LinkedHashMap<String, LinkedHashSet<String>> map) {
        try {
            File target = new File(context.getNoBackupFilesDir(), fileName);
            if (map.isEmpty()) {
                deleteQuietly(target);
                return true;
            }
            JSONObject root = new JSONObject();
            JSONObject byCert = new JSONObject();
            for (Map.Entry<String, LinkedHashSet<String>> en : map.entrySet()) {
                JSONArray arr = new JSONArray();
                for (String id : en.getValue()) {
                    arr.put(id);
                }
                byCert.put(en.getKey(), arr);
            }
            root.put("byCert", byCert);
            writeAtomically(target, root.toString().getBytes(StandardCharsets.UTF_8));
            return true;
        } catch (Exception ignored) {
            return false;
        }
    }

    public static File getPreviewDir(Context context) {
        File dir = new File(context.getCacheDir(), DIR_PREVIEW);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static File getPreviewFile(Context context, String itemId) {
        if (!PairingConfig.isLowerHex(itemId, 32)) {
            throw new IllegalArgumentException("无效条目 ID");
        }
        return new File(getPreviewDir(context), itemId);
    }

    public static void trimPreviewCache(Context context) {
        File dir = getPreviewDir(context);
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            return;
        }
        long total = 0L;
        for (File f : files) {
            if (f.isFile() && !f.getName().endsWith(".part")) {
                total += f.length();
            }
        }
        if (total <= MAX_PREVIEW_CACHE_BYTES) {
            return;
        }
        java.util.Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        for (File f : files) {
            if (total <= MAX_PREVIEW_CACHE_BYTES / 2) {
                break;
            }
            if (f.isFile() && !f.getName().endsWith(".part")) {
                long len = f.length();
                if (f.delete()) {
                    total -= len;
                }
            }
        }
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
                throw new IOException("保存文件失败：" + target.getName());
            }
            moved = true;
        } finally {
            if (!moved) {
                deleteQuietly(tmp);
            }
        }
    }

    private static String readUtf8File(File file, int maxBytes) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("文件过大");
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteDirectory(File dir) {
        if (dir == null || !dir.exists()) {
            return;
        }
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) {
                    deleteDirectory(child);
                } else {
                    deleteQuietly(child);
                }
            }
        }
        deleteQuietly(dir);
    }

    private static void deleteQuietly(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }
}
