package app.pocketlink;

import android.webkit.MimeTypeMap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Represents a single item sent by the desktop peer in PocketLink v1.
 */
public final class TransferItem {

    public static final String KIND_TEXT = "text";
    public static final String KIND_FILE = "file";
    public static final String KIND_IMAGE = "image";
    public static final int MAX_ITEMS = 500;
    public static final int MAX_REVOKED = 500;

    /** Combined response payload for GET /v1/list and GET /v1/wait (0.6.0). */
    public static final class ListResult {
        public final List<TransferItem> items;
        public final List<String> revoked;

        public ListResult(List<TransferItem> items, List<String> revoked) {
            this.items = items == null ? new ArrayList<TransferItem>() : items;
            this.revoked = revoked == null ? new ArrayList<String>() : revoked;
        }
    }

    public final String id;
    public final String name;
    public final String kind;
    public final long size;
    public final long time;

    public TransferItem(String id, String name, String kind, long size, long time) {
        this.id = id;
        this.name = name;
        this.kind = kind;
        this.size = size;
        this.time = time;
    }

    public boolean isText() {
        return KIND_TEXT.equals(kind);
    }

    public boolean isImage() {
        return KIND_IMAGE.equals(kind);
    }

    public boolean isFile() {
        return KIND_FILE.equals(kind);
    }

    public String getKindLabel() {
        if (isText()) {
            return "文字";
        }
        if (isImage()) {
            return "图片";
        }
        return "文件";
    }

    public String getDisplayName() {
        if (name == null || name.trim().isEmpty()) {
            if (isText()) {
                return "文本消息";
            }
            if (isImage()) {
                return "未命名图片";
            }
            return "未命名文件";
        }
        return name;
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("id", id);
        obj.put("name", name);
        obj.put("kind", kind);
        obj.put("size", size);
        obj.put("time", time);
        return obj;
    }

    public static List<TransferItem> parseListJson(String json) throws JSONException {
        return parseListResultJson(json).items;
    }

    /**
     * Parses {"items":[...], "revoked":[...]} from GET /v1/list or GET /v1/wait.
     * The top-level "revoked" array is optional (0.6.0+); invalid or uppercase IDs are ignored.
     */
    public static ListResult parseListResultJson(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        JSONArray arr = root.optJSONArray("items");
        List<TransferItem> result = new ArrayList<>();
        if (arr != null) {
            int limit = Math.min(arr.length(), MAX_ITEMS);
            for (int i = 0; i < limit; i++) {
                JSONObject obj = arr.optJSONObject(i);
                if (obj == null) {
                    continue;
                }
                String id = obj.optString("id", "");
                if (!PairingConfig.isLowerHex(id, 32)) {
                    continue;
                }
                String rawKind = obj.optString("kind", KIND_FILE);
                String kind;
                if (KIND_TEXT.equals(rawKind) || KIND_IMAGE.equals(rawKind) || KIND_FILE.equals(rawKind)) {
                    kind = rawKind;
                } else {
                    kind = KIND_FILE;
                }
                String name = obj.optString("name", "");
                long size = Math.max(0L, obj.optLong("size", 0L));
                long time = Math.max(0L, obj.optLong("time", 0L));
                result.add(new TransferItem(id, name, kind, size, time));
            }
        }
        List<String> revoked = parseRevokedArray(root.optJSONArray("revoked"));
        return new ListResult(result, revoked);
    }

    /** Parses optional top-level "revoked" array (up to MAX_REVOKED valid 32-char lowercase hex IDs). */
    public static List<String> parseRevokedJson(String json) throws JSONException {
        JSONObject root = new JSONObject(json);
        return parseRevokedArray(root.optJSONArray("revoked"));
    }

    private static List<String> parseRevokedArray(JSONArray revArr) {
        List<String> revoked = new ArrayList<>();
        if (revArr == null) {
            return revoked;
        }
        java.util.LinkedHashSet<String> seen = new java.util.LinkedHashSet<>();
        int revLimit = revArr.length();
        for (int i = 0; i < revLimit && seen.size() < MAX_REVOKED; i++) {
            String id = revArr.optString(i, "");
            if (PairingConfig.isLowerHex(id, 32)) {
                seen.add(id);
            }
        }
        revoked.addAll(seen);
        return revoked;
    }

    /** Compact order-sensitive fingerprint for detecting additions, removals, or recalls anywhere in the list. */
    public static String listFingerprint(List<TransferItem> items) {
        if (items == null || items.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(items.size() * 40);
        for (int i = 0; i < items.size(); i++) {
            TransferItem it = items.get(i);
            if (i > 0) sb.append(';');
            sb.append(it.id).append(':').append(it.size).append(':').append(it.time);
        }
        return sb.toString();
    }

    public static String toListJson(List<TransferItem> items) throws JSONException {
        JSONObject root = new JSONObject();
        JSONArray arr = new JSONArray();
        if (items != null) {
            int limit = Math.min(items.size(), MAX_ITEMS);
            for (int i = 0; i < limit; i++) {
                arr.put(items.get(i).toJson());
            }
        }
        root.put("items", arr);
        return root.toString();
    }

    public static String formatSize(long bytes) {
        if (bytes < 0) {
            return "0 B";
        }
        if (bytes < 1024L) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024.0) {
            return String.format(Locale.US, "%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024.0) {
            return String.format(Locale.US, "%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format(Locale.US, "%.2f GB", gb);
    }

    public static String formatTime(long millis) {
        if (millis <= 0L) {
            return "";
        }
        long now = System.currentTimeMillis();
        long diff = now - millis;
        if (diff >= 0 && diff < 60_000L) {
            return "刚刚";
        }
        Calendar target = Calendar.getInstance();
        target.setTimeInMillis(millis);
        Calendar today = Calendar.getInstance();
        Date d = new Date(millis);

        if (target.get(Calendar.YEAR) == today.get(Calendar.YEAR)
                && target.get(Calendar.DAY_OF_YEAR) == today.get(Calendar.DAY_OF_YEAR)) {
            return new SimpleDateFormat("HH:mm", Locale.CHINA).format(d);
        }

        Calendar yesterday = Calendar.getInstance();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);
        if (target.get(Calendar.YEAR) == yesterday.get(Calendar.YEAR)
                && target.get(Calendar.DAY_OF_YEAR) == yesterday.get(Calendar.DAY_OF_YEAR)) {
            return "昨天 " + new SimpleDateFormat("HH:mm", Locale.CHINA).format(d);
        }

        if (target.get(Calendar.YEAR) == today.get(Calendar.YEAR)) {
            return new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(d);
        }
        return new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(d);
    }

    public static String guessMimeType(String fileName, String kind) {
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            if (dot >= 0 && dot + 1 < fileName.length()) {
                String ext = fileName.substring(dot + 1).toLowerCase(Locale.US);
                String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
                if (mime != null && !mime.isEmpty()) {
                    return mime;
                }
            }
        }
        if (KIND_TEXT.equals(kind)) {
            return "text/plain";
        }
        if (KIND_IMAGE.equals(kind)) {
            return "image/*";
        }
        return "application/octet-stream";
    }

    public static String sanitizeFileName(String rawName, String fallback) {
        if (rawName == null) {
            return fallback;
        }
        String cleaned = rawName.replace('\\', '_').replace('/', '_').replace('\u0000', '_').trim();
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            return fallback;
        }
        return cleaned;
    }
}
