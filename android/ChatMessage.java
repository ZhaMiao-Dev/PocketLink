package app.pocketlink;

import org.json.JSONException;
import org.json.JSONObject;

import java.security.SecureRandom;

/**
 * Single record in the bidirectional chronological chat stream (PocketLink 0.6.0).
 * Pure data model (Java 8 + org.json) so it can be verified in isolated JVM tests.
 */
final class ChatMessage {

    static final String DIR_IN = "in";
    static final String DIR_OUT = "out";

    static final String KIND_TEXT = TransferItem.KIND_TEXT;
    static final String KIND_IMAGE = TransferItem.KIND_IMAGE;
    static final String KIND_FILE = TransferItem.KIND_FILE;

    // Incoming statuses
    static final String STATUS_PENDING = "pending";
    static final String STATUS_SAVED = "saved";
    static final String STATUS_REVOKED = "revoked";
    static final String STATUS_GONE = "gone";

    // Outgoing statuses
    static final String STATUS_SENDING = "sending";
    static final String STATUS_SENT = "sent";
    static final String STATUS_FAILED = "failed";
    static final String STATUS_CANCELLED = "cancelled";

    private static final SecureRandom RNG = new SecureRandom();
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    final String id;
    final String direction;
    final String kind;
    String name;
    long size;
    long time;
    long seq;
    String textBody;
    boolean textOffloaded;
    String status;
    String errorMsg;
    String localUri;
    boolean externalSource;
    boolean hidden;

    // Transient in-memory progress fields (never persisted)
    transient long progressDone = -1L;
    transient long progressTotal = -1L;

    ChatMessage(String id, String direction, String kind, String name, long size, long time) {
        this.id = id;
        this.direction = DIR_OUT.equals(direction) ? DIR_OUT : DIR_IN;
        this.kind = normalizeKind(kind);
        this.name = name == null ? "" : name;
        this.size = size;
        this.time = Math.max(0L, time);
        this.status = isIncoming() ? STATUS_PENDING : STATUS_SENDING;
        this.externalSource = isOutgoing();
    }

    static String normalizeKind(String raw) {
        if (KIND_TEXT.equals(raw) || KIND_IMAGE.equals(raw) || KIND_FILE.equals(raw)) {
            return raw;
        }
        return KIND_FILE;
    }

    /** Generates a distinct outgoing message ID ("out_" + 32 lowercase hex) that cannot collide with server IDs. */
    static String newOutgoingId() {
        byte[] bytes = new byte[16];
        RNG.nextBytes(bytes);
        char[] out = new char[36];
        out[0] = 'o';
        out[1] = 'u';
        out[2] = 't';
        out[3] = '_';
        for (int i = 0; i < 16; i++) {
            int v = bytes[i] & 0xFF;
            out[4 + i * 2] = HEX[v >>> 4];
            out[5 + i * 2] = HEX[v & 0x0F];
        }
        return new String(out);
    }

    static boolean isValidOutgoingId(String id) {
        return id != null && id.length() == 36 && id.startsWith("out_")
                && PairingConfig.isLowerHex(id.substring(4), 32);
    }

    static boolean isValidId(String id, boolean incoming) {
        return incoming ? PairingConfig.isLowerHex(id, 32) : isValidOutgoingId(id);
    }

    boolean isIncoming() {
        return DIR_IN.equals(direction);
    }

    boolean isOutgoing() {
        return DIR_OUT.equals(direction);
    }

    /** True only for protocol text bubbles (kind == "text"). Real .txt files have kind == "file" and return false. */
    boolean isText() {
        return KIND_TEXT.equals(kind);
    }

    boolean isImage() {
        return KIND_IMAGE.equals(kind);
    }

    boolean isFile() {
        return KIND_FILE.equals(kind);
    }

    boolean isRevoked() {
        return STATUS_REVOKED.equals(status);
    }

    boolean isSending() {
        return isOutgoing() && STATUS_SENDING.equals(status);
    }

    boolean isSent() {
        return isOutgoing() && STATUS_SENT.equals(status);
    }

    String getDisplayName() {
        if (name == null || name.trim().isEmpty()) {
            if (isText()) return "文本消息";
            if (isImage()) return "未命名图片";
            return "未命名文件";
        }
        return name;
    }

    TransferItem toTransferItem() {
        if (!isIncoming() || !PairingConfig.isLowerHex(id, 32)) {
            return null;
        }
        return new TransferItem(id, name, kind, Math.max(0L, size), time);
    }

    static ChatMessage fromTransferItem(TransferItem item) {
        ChatMessage m = new ChatMessage(item.id, DIR_IN, item.kind, item.name, item.size, item.time);
        m.externalSource = false;
        return m;
    }

    ChatMessage copy() {
        ChatMessage m = new ChatMessage(id, direction, kind, name, size, time);
        m.seq = seq;
        m.textBody = textBody;
        m.textOffloaded = textOffloaded;
        m.status = status;
        m.errorMsg = errorMsg;
        m.localUri = localUri;
        m.externalSource = externalSource;
        m.hidden = hidden;
        m.progressDone = progressDone;
        m.progressTotal = progressTotal;
        return m;
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("dir", direction);
        o.put("kind", kind);
        o.put("name", name);
        o.put("size", size);
        o.put("time", time);
        o.put("seq", seq);
        if (textBody != null && !textOffloaded) {
            o.put("text", textBody);
        }
        if (textOffloaded) {
            o.put("textOff", true);
        }
        o.put("status", status == null ? (isIncoming() ? STATUS_PENDING : STATUS_FAILED) : status);
        if (errorMsg != null && !errorMsg.isEmpty()) {
            o.put("err", errorMsg);
        }
        if (localUri != null && !localUri.isEmpty()) {
            o.put("uri", localUri);
        }
        if (externalSource) {
            o.put("ext", true);
        }
        if (hidden) {
            o.put("hidden", true);
        }
        return o;
    }

    static ChatMessage fromJson(JSONObject o) {
        if (o == null) return null;
        String dir = o.optString("dir", DIR_IN);
        boolean incoming = !DIR_OUT.equals(dir);
        String id = o.optString("id", "");
        if (!isValidId(id, incoming)) {
            return null;
        }
        String kind = normalizeKind(o.optString("kind", KIND_FILE));
        String name = o.optString("name", "");
        long size = o.optLong("size", 0L);
        long time = Math.max(0L, o.optLong("time", 0L));
        ChatMessage m = new ChatMessage(id, incoming ? DIR_IN : DIR_OUT, kind, name, size, time);
        m.seq = Math.max(0L, o.optLong("seq", 0L));
        if (o.has("text") && !o.isNull("text")) {
            m.textBody = o.optString("text", null);
        }
        m.textOffloaded = o.optBoolean("textOff", false);
        String st = o.optString("status", incoming ? STATUS_PENDING : STATUS_FAILED);
        m.status = validateStatus(incoming, st);
        String err = o.optString("err", "");
        m.errorMsg = err.isEmpty() ? null : err;
        String uri = o.optString("uri", "");
        m.localUri = uri.isEmpty() ? null : uri;
        // Outgoing records are always marked externalSource=true to protect sender originals.
        m.externalSource = !incoming || o.optBoolean("ext", false);
        m.hidden = o.optBoolean("hidden", false);
        return m;
    }

    private static String validateStatus(boolean incoming, String st) {
        if (incoming) {
            if (STATUS_PENDING.equals(st) || STATUS_SAVED.equals(st)
                    || STATUS_REVOKED.equals(st) || STATUS_GONE.equals(st)) {
                return st;
            }
            return STATUS_PENDING;
        }
        if (STATUS_SENT.equals(st) || STATUS_FAILED.equals(st) || STATUS_CANCELLED.equals(st)) {
            return st;
        }
        // Any "sending" left over from a killed process is never faked as sent.
        return STATUS_FAILED;
    }
}
