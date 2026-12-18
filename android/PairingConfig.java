package app.pocketlink;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Arrays;

/**
 * Immutable pairing parameters for PocketLink v1.
 * Format: pl1:IP:43786:<cert_der_sha256_64_lower_hex>:<token_32bytes_64_lower_hex>
 */
public final class PairingConfig {

    public static final String SCHEME = "pl1";
    public static final int PROTOCOL_PORT = 43786;

    private final String ip;
    private final int port;
    private final String certSha256Hex;
    private final byte[] certSha256Bytes;
    private final String tokenHex;

    private PairingConfig(String ip, int port, String certSha256Hex, byte[] certSha256Bytes, String tokenHex) {
        this.ip = ip;
        this.port = port;
        this.certSha256Hex = certSha256Hex;
        this.certSha256Bytes = certSha256Bytes;
        this.tokenHex = tokenHex;
    }

    public String getIp() {
        return ip;
    }

    public int getPort() {
        return port;
    }

    public String getCertSha256Hex() {
        return certSha256Hex;
    }

    public byte[] getCertSha256Bytes() {
        return Arrays.copyOf(certSha256Bytes, certSha256Bytes.length);
    }

    public String getTokenHex() {
        return tokenHex;
    }

    public String getShortFingerprint() {
        return certSha256Hex.substring(0, 8) + "…" + certSha256Hex.substring(certSha256Hex.length() - 4);
    }

    public static PairingConfig parse(String raw) {
        if (raw == null) {
            throw new IllegalArgumentException("配对码为空");
        }
        String trimmed = raw.trim();
        String[] parts = trimmed.split(":", -1);
        if (parts.length != 5 || !SCHEME.equals(parts[0])) {
            throw new IllegalArgumentException("配对码格式无效，应以 pl1: 开头");
        }

        String ip = parts[1];
        if (!isPrivateIpv4(ip)) {
            throw new IllegalArgumentException("仅支持局域网或 Tailscale 私网 IPv4 地址");
        }

        int port;
        try {
            port = Integer.parseInt(parts[2]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("端口格式无效");
        }
        if (port != PROTOCOL_PORT) {
            throw new IllegalArgumentException("端口必须为 " + PROTOCOL_PORT);
        }

        String certHex = parts[3];
        if (!isLowerHex(certHex, 64)) {
            throw new IllegalArgumentException("证书指纹必须为 64 位小写十六进制");
        }

        String tokenHex = parts[4];
        if (!isLowerHex(tokenHex, 64)) {
            throw new IllegalArgumentException("访问令牌必须为 64 位小写十六进制");
        }

        return new PairingConfig(ip, port, certHex, hexToBytes(certHex), tokenHex);
    }

    public JSONObject toJson() throws JSONException {
        JSONObject obj = new JSONObject();
        obj.put("ip", ip);
        obj.put("port", port);
        obj.put("cert", certSha256Hex);
        obj.put("token", tokenHex);
        return obj;
    }

    public static PairingConfig fromJson(JSONObject obj) {
        if (obj == null) {
            return null;
        }
        String ip = obj.optString("ip", "");
        int port = obj.optInt("port", -1);
        String cert = obj.optString("cert", "");
        String token = obj.optString("token", "");
        String combined = SCHEME + ":" + ip + ":" + port + ":" + cert + ":" + token;
        return parse(combined);
    }

    /**
     * Validates dotted-quad IPv4 in RFC 1918 private ranges or RFC 6598 (Tailscale 100.64.0.0/10).
     */
    public static boolean isPrivateIpv4(String ip) {
        if (ip == null || ip.isEmpty()) {
            return false;
        }
        String[] segs = ip.split("\\.", -1);
        if (segs.length != 4) {
            return false;
        }
        int[] octets = new int[4];
        for (int i = 0; i < 4; i++) {
            String s = segs[i];
            if (s.isEmpty() || s.length() > 3) {
                return false;
            }
            if (s.length() > 1 && s.charAt(0) == '0') {
                return false;
            }
            for (int j = 0; j < s.length(); j++) {
                char c = s.charAt(j);
                if (c < '0' || c > '9') {
                    return false;
                }
            }
            int val = Integer.parseInt(s);
            if (val < 0 || val > 255) {
                return false;
            }
            octets[i] = val;
        }

        int a = octets[0];
        int b = octets[1];
        if (a == 10) {
            return true;
        }
        if (a == 172 && b >= 16 && b <= 31) {
            return true;
        }
        if (a == 192 && b == 168) {
            return true;
        }
        if (a == 100 && b >= 64 && b <= 127) {
            return true;
        }
        return false;
    }

    public static boolean isLowerHex(String s, int expectedLength) {
        if (s == null || s.length() != expectedLength) {
            return false;
        }
        for (int i = 0; i < expectedLength; i++) {
            char c = s.charAt(i);
            boolean digit = (c >= '0' && c <= '9');
            boolean lowerHex = (c >= 'a' && c <= 'f');
            if (!digit && !lowerHex) {
                return false;
            }
        }
        return true;
    }

    public static byte[] hexToBytes(String hex) {
        int len = hex.length();
        byte[] out = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int hi = Character.digit(hex.charAt(i), 16);
            int lo = Character.digit(hex.charAt(i + 1), 16);
            out[i / 2] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    @Override
    public String toString() {
        // Never include token or full secret material.
        return "PairingConfig{ip=" + ip + ", port=" + port + ", cert=" + getShortFingerprint() + "}";
    }
}
