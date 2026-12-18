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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistent, pairing-isolated bidirectional chat history store (PocketLink 0.6.0).
 * Stored in noBackupFilesDir/chat_history.json (never backed up). Large outgoing texts are
 * offloaded to noBackupFilesDir/out_text/{id}.txt to keep the JSON index small and fast.
 */
final class ChatStore {

    private static final String FILE_CHAT = "chat_history.json";
    private static final String DIR_OUT_TEXT = "out_text";
    private static final int MAX_MESSAGES_PER_CERT = 1500;
    private static final int MAX_CERTS = 8;
    private static final int INLINE_TEXT_LIMIT = 4096;
    private static final int MAX_STORE_BYTES = 16 * 1024 * 1024;

    private static final Object LOCK = new Object();
    private static boolean loaded = false;
    private static long nextSeq = 1L;
    private static final LinkedHashMap<String, LinkedHashMap<String, ChatMessage>> BY_CERT = new LinkedHashMap<>();

    interface SavedChecker {
        boolean isSaved(String itemId);
    }

    private static final Comparator<ChatMessage> CHRONO = new Comparator<ChatMessage>() {
        @Override
        public int compare(ChatMessage a, ChatMessage b) {
            int c = Long.compare(a.time, b.time);
            if (c != 0) return c;
            c = Long.compare(a.seq, b.seq);
            if (c != 0) return c;
            return a.id.compareTo(b.id);
        }
    };

    private ChatStore() {
    }

    /** Returns chronological (oldest-first) snapshots of all non-hidden messages for the cert. */
    static List<ChatMessage> loadVisible(Context context, String certSha256Hex, Set<String> hiddenIncomingIds) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64)) {
                return new ArrayList<>();
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null || map.isEmpty()) {
                return new ArrayList<>();
            }
            List<ChatMessage> out = new ArrayList<>(map.size());
            for (ChatMessage m : map.values()) {
                if (m.hidden) continue;
                if (m.isIncoming() && hiddenIncomingIds != null && hiddenIncomingIds.contains(m.id)) continue;
                out.add(m.copy());
            }
            Collections.sort(out, CHRONO);
            return out;
        }
    }

    /** Returns a single message snapshot by ID, or null if absent. */
    static ChatMessage get(Context context, String certSha256Hex, String id) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || id == null) {
                return null;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) return null;
            ChatMessage m = map.get(id);
            return m == null ? null : m.copy();
        }
    }

    /**
     * Merges the latest server incoming list and revoked IDs into the pairing's chat history.
     * - Already-saved incoming items are NEVER marked revoked or deleted.
     * - Unseen revoked IDs are NOT inserted as tombstones.
     * - Existing unsaved incoming items in revokedIds are marked STATUS_REVOKED.
     * - Existing unsaved incoming items missing from serverItems (when authoritativeServerSync is true)
     *   are marked STATUS_GONE; saved ones remain STATUS_SAVED.
     */
    static boolean mergeIncoming(Context context, String certSha256Hex,
                                 List<TransferItem> serverItems,
                                 Set<String> revokedIds,
                                 SavedChecker savedChecker,
                                 boolean authoritativeServerSync) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64)) {
                return false;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) {
                map = new LinkedHashMap<>();
                BY_CERT.put(certSha256Hex, map);
            }

            Set<String> activeServerIds = new HashSet<>();
            boolean changed = false;

            if (serverItems != null) {
                for (int i = serverItems.size() - 1; i >= 0; i--) { // oldest first for seq ordering
                    TransferItem it = serverItems.get(i);
                    if (it == null || !PairingConfig.isLowerHex(it.id, 32)) continue;
                    boolean isRevoked = revokedIds != null && revokedIds.contains(it.id);
                    boolean isSaved = savedChecker != null && savedChecker.isSaved(it.id);
                    ChatMessage existing = map.get(it.id);
                    if (isRevoked && !isSaved) {
                        if (existing != null && !ChatMessage.STATUS_REVOKED.equals(existing.status)) {
                            existing.status = ChatMessage.STATUS_REVOKED;
                            changed = true;
                        }
                        // Do not insert unseen revoked items.
                        continue;
                    }
                    activeServerIds.add(it.id);
                    if (existing == null) {
                        ChatMessage added = ChatMessage.fromTransferItem(it);
                        added.seq = nextSeq++;
                        added.status = isSaved ? ChatMessage.STATUS_SAVED : ChatMessage.STATUS_PENDING;
                        map.put(it.id, added);
                        changed = true;
                    } else if (existing.isIncoming()) {
                        if (!safeEq(existing.name, it.name)) {
                            existing.name = it.name == null ? "" : it.name;
                            changed = true;
                        }
                        if (existing.size != it.size) {
                            existing.size = it.size;
                            changed = true;
                        }
                        if (existing.time != it.time && it.time > 0L) {
                            existing.time = it.time;
                            changed = true;
                        }
                        String desired = isSaved ? ChatMessage.STATUS_SAVED : ChatMessage.STATUS_PENDING;
                        if (!desired.equals(existing.status)) {
                            existing.status = desired;
                            changed = true;
                        }
                    }
                }
            }

            // Reconcile existing incoming entries against revokedIds and server removal.
            for (ChatMessage m : map.values()) {
                if (!m.isIncoming()) continue;
                boolean isSaved = savedChecker != null && savedChecker.isSaved(m.id);
                if (isSaved) {
                    if (!ChatMessage.STATUS_SAVED.equals(m.status)) {
                        m.status = ChatMessage.STATUS_SAVED;
                        changed = true;
                    }
                    continue;
                }
                if (revokedIds != null && revokedIds.contains(m.id)) {
                    if (!ChatMessage.STATUS_REVOKED.equals(m.status)) {
                        m.status = ChatMessage.STATUS_REVOKED;
                        changed = true;
                    }
                } else if (authoritativeServerSync && !activeServerIds.contains(m.id)) {
                    if (ChatMessage.STATUS_PENDING.equals(m.status) || ChatMessage.STATUS_SAVED.equals(m.status)) {
                        m.status = ChatMessage.STATUS_GONE;
                        changed = true;
                    }
                } else if (ChatMessage.STATUS_SAVED.equals(m.status)) {
                    // Saved file was deleted externally or by user while still on server.
                    m.status = activeServerIds.contains(m.id) ? ChatMessage.STATUS_PENDING : ChatMessage.STATUS_GONE;
                    changed = true;
                }
            }

            if (!changed) {
                return true;
            }
            touchAndTrimLocked(context, certSha256Hex, map);
            return saveLocked(context);
        }
    }

    /** Inserts or updates a single outgoing message (offloading large text bodies to out_text/). */
    static boolean upsertOutgoing(Context context, String certSha256Hex, ChatMessage msg) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || msg == null || !msg.isOutgoing()
                    || !ChatMessage.isValidOutgoingId(msg.id)) {
                return false;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) {
                map = new LinkedHashMap<>();
                BY_CERT.put(certSha256Hex, map);
            }
            ChatMessage stored = msg.copy();
            stored.externalSource = true;
            ChatMessage prev = map.get(stored.id);
            stored.seq = (prev != null && prev.seq > 0L) ? prev.seq : (nextSeq++);

            if (stored.isText() && stored.textBody != null && stored.textBody.length() > INLINE_TEXT_LIMIT) {
                try {
                    File f = outTextFile(context, stored.id);
                    writeAtomically(f, stored.textBody.getBytes(StandardCharsets.UTF_8));
                    stored.textOffloaded = true;
                } catch (IOException ignored) {
                    // Keep inline if offload failed.
                    stored.textOffloaded = false;
                }
            } else if (stored.textOffloaded && prev != null) {
                stored.textBody = null;
            }

            map.put(stored.id, stored);
            touchAndTrimLocked(context, certSha256Hex, map);
            return saveLocked(context);
        }
    }

    /** Updates status and optional error message for an outgoing message. */
    static boolean updateOutgoingStatus(Context context, String certSha256Hex, String id,
                                        String status, String errorMsg, long sizeOverride) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || !ChatMessage.isValidOutgoingId(id)) {
                return false;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) return false;
            ChatMessage m = map.get(id);
            if (m == null || !m.isOutgoing()) return false;
            m.status = status;
            m.errorMsg = (errorMsg != null && !errorMsg.isEmpty()) ? errorMsg : null;
            if (sizeOverride >= 0L) {
                m.size = sizeOverride;
            }
            if (ChatMessage.STATUS_SENT.equals(status)) {
                m.progressDone = -1L;
                m.progressTotal = -1L;
            }
            return saveLocked(context);
        }
    }

    /** Reads full text body for an outgoing text message (including offloaded text). */
    static String readOutgoingText(Context context, ChatMessage msg) {
        if (msg == null || !msg.isText()) return null;
        if (msg.textBody != null && !msg.textOffloaded) {
            return msg.textBody;
        }
        if (msg.textBody != null && !msg.textBody.isEmpty()) {
            return msg.textBody;
        }
        if (!ChatMessage.isValidOutgoingId(msg.id)) return null;
        File f = outTextFile(context, msg.id);
        if (!f.isFile()) return null;
        try {
            return readUtf8File(f, 2 * 1024 * 1024);
        } catch (IOException ignored) {
            return null;
        }
    }

    /** Marks one or more message IDs (incoming or outgoing) as hidden or visible (for 5-second undo). */
    static boolean setHidden(Context context, String certSha256Hex, Collection<String> ids, boolean hidden) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || ids == null || ids.isEmpty()) {
                return false;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) return true;
            boolean changed = false;
            for (String id : ids) {
                ChatMessage m = map.get(id);
                if (m != null && m.hidden != hidden) {
                    m.hidden = hidden;
                    changed = true;
                }
            }
            if (!changed) return true;
            return saveLocked(context);
        }
    }

    /** Permanently removes specific hidden outgoing records (called after undo expires). */
    static void purgeHiddenOutgoing(Context context, String certSha256Hex, Collection<String> ids) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || ids == null || ids.isEmpty()) {
                return;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) return;
            boolean changed = false;
            for (String id : ids) {
                ChatMessage m = map.get(id);
                if (m != null && m.isOutgoing() && m.hidden) {
                    map.remove(id);
                    deleteQuietly(outTextFile(context, id));
                    changed = true;
                }
            }
            if (changed) {
                if (map.isEmpty()) {
                    BY_CERT.remove(certSha256Hex);
                }
                saveLocked(context);
            }
        }
    }

    /** Marks a single incoming message as STATUS_REVOKED (if not saved). */
    static boolean markIncomingRevoked(Context context, String certSha256Hex, Collection<String> revokedIds,
                                       SavedChecker savedChecker) {
        synchronized (LOCK) {
            if (!PairingConfig.isLowerHex(certSha256Hex, 64) || revokedIds == null || revokedIds.isEmpty()) {
                return false;
            }
            ensureLoadedLocked(context);
            LinkedHashMap<String, ChatMessage> map = BY_CERT.get(certSha256Hex);
            if (map == null) return false;
            boolean changed = false;
            for (String id : revokedIds) {
                ChatMessage m = map.get(id);
                if (m == null || !m.isIncoming()) continue;
                boolean saved = savedChecker != null && savedChecker.isSaved(id);
                if (!saved && !ChatMessage.STATUS_REVOKED.equals(m.status)) {
                    m.status = ChatMessage.STATUS_REVOKED;
                    changed = true;
                }
            }
            if (changed) {
                saveLocked(context);
            }
            return changed;
        }
    }

    /** Clears all persisted chat history and offloaded outgoing text files (called on unpair). */
    static void clearAll(Context context) {
        synchronized (LOCK) {
            BY_CERT.clear();
            loaded = true;
            nextSeq = 1L;
            if (context == null) return;
            deleteQuietly(new File(context.getNoBackupFilesDir(), FILE_CHAT));
            deleteDirectory(new File(context.getNoBackupFilesDir(), DIR_OUT_TEXT));
        }
    }

    // ------------------------------------------------------------------ internals

    private static void ensureLoadedLocked(Context context) {
        if (loaded) return;
        BY_CERT.clear();
        nextSeq = 1L;
        File target = new File(context.getNoBackupFilesDir(), FILE_CHAT);
        boolean dirty = false;
        if (target.isFile()) {
            try {
                String text = readUtf8File(target, MAX_STORE_BYTES);
                JSONObject root = new JSONObject(text);
                JSONObject byCert = root.optJSONObject("byCert");
                if (byCert != null) {
                    Iterator<String> keys = byCert.keys();
                    while (keys.hasNext() && BY_CERT.size() < MAX_CERTS) {
                        String cert = keys.next();
                        if (!PairingConfig.isLowerHex(cert, 64)) continue;
                        JSONArray arr = byCert.optJSONArray(cert);
                        if (arr == null) continue;
                        LinkedHashMap<String, ChatMessage> map = new LinkedHashMap<>();
                        int limit = Math.min(arr.length(), MAX_MESSAGES_PER_CERT);
                        for (int i = 0; i < limit; i++) {
                            JSONObject o = arr.optJSONObject(i);
                            String rawStatus = o != null ? o.optString("status", "") : "";
                            ChatMessage m = ChatMessage.fromJson(o);
                            if (m == null) continue;
                            // Drop hidden outgoing records left over across restarts (undo expired).
                            if (m.isOutgoing() && m.hidden) {
                                deleteQuietly(outTextFile(context, m.id));
                                dirty = true;
                                continue;
                            }
                            if (m.isOutgoing() && ChatMessage.STATUS_SENDING.equals(rawStatus)) {
                                m.errorMsg = "上次发送中断，未完成";
                                dirty = true;
                            }
                            if (m.seq >= nextSeq) {
                                nextSeq = m.seq + 1L;
                            }
                            map.put(m.id, m);
                        }
                        if (!map.isEmpty()) {
                            BY_CERT.put(cert, map);
                        }
                    }
                }
            } catch (Exception ignored) {
                BY_CERT.clear();
            }
        }
        loaded = true;
        if (dirty) {
            saveLocked(context);
        }
    }

    private static void touchAndTrimLocked(Context context, String cert, LinkedHashMap<String, ChatMessage> map) {
        if (map.size() > MAX_MESSAGES_PER_CERT) {
            List<ChatMessage> sorted = new ArrayList<>(map.values());
            Collections.sort(sorted, CHRONO);
            int excess = map.size() - MAX_MESSAGES_PER_CERT;
            for (int i = 0; i < sorted.size() && excess > 0; i++) {
                ChatMessage old = sorted.get(i);
                if (old.hidden) {
                    map.remove(old.id);
                    if (old.isOutgoing()) deleteQuietly(outTextFile(context, old.id));
                    excess--;
                }
            }
            for (int i = 0; i < sorted.size() && excess > 0; i++) {
                ChatMessage old = sorted.get(i);
                if (map.remove(old.id) != null) {
                    if (old.isOutgoing()) deleteQuietly(outTextFile(context, old.id));
                    excess--;
                }
            }
        }
        BY_CERT.remove(cert);
        BY_CERT.put(cert, map);
        while (BY_CERT.size() > MAX_CERTS) {
            Iterator<Map.Entry<String, LinkedHashMap<String, ChatMessage>>> it = BY_CERT.entrySet().iterator();
            if (!it.hasNext()) break;
            Map.Entry<String, LinkedHashMap<String, ChatMessage>> evicted = it.next();
            for (ChatMessage m : evicted.getValue().values()) {
                if (m.isOutgoing()) deleteQuietly(outTextFile(context, m.id));
            }
            it.remove();
        }
    }

    private static boolean saveLocked(Context context) {
        try {
            File target = new File(context.getNoBackupFilesDir(), FILE_CHAT);
            if (BY_CERT.isEmpty()) {
                deleteQuietly(target);
                return true;
            }
            JSONObject root = new JSONObject();
            JSONObject byCert = new JSONObject();
            for (Map.Entry<String, LinkedHashMap<String, ChatMessage>> en : BY_CERT.entrySet()) {
                JSONArray arr = new JSONArray();
                for (ChatMessage m : en.getValue().values()) {
                    arr.put(m.toJson());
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

    private static File outTextFile(Context context, String id) {
        File dir = new File(context.getNoBackupFilesDir(), DIR_OUT_TEXT);
        return new File(dir, id + ".txt");
    }

    private static boolean safeEq(String a, String b) {
        return (a == null ? "" : a).equals(b == null ? "" : b);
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
                throw new IOException("保存聊天记录失败");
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
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = fis.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new IOException("聊天记录文件过大");
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void deleteDirectory(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] children = dir.listFiles();
        if (children != null) {
            for (File child : children) {
                if (child.isDirectory()) deleteDirectory(child);
                else deleteQuietly(child);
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
