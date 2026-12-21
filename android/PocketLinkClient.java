package app.pocketlink;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.Proxy;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/**
 * Standalone PocketLink v1 HTTPS client.
 * Enforces TLS 1.2, per-connection DER SHA-256 certificate pinning, no redirects,
 * no system proxy bypasses, and streaming I/O up to 2 GiB without buffering in RAM.
 */
public final class PocketLinkClient {

    public static final long MAX_UPLOAD_BYTES = 2147483648L; // 2 GiB
    public static final long MAX_TEXT_BYTES = 1048576L;      // 1 MiB UTF-8
    public static final String CLIENT_HEADER_NAME = "X-PocketLink-Client";
    public static final String CLIENT_HEADER_VALUE = "6";
    private static final int IO_BUFFER_SIZE = 64 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 8_000;
    private static final int NORMAL_READ_TIMEOUT_MS = 20_000;
    private static final int WAIT_READ_TIMEOUT_MS = 35_000;
    private static final int MAX_RESUME_ATTEMPTS = 3;

    public interface ProgressListener {
        void onProgress(long transferred, long total);
    }

    public static final class ApiException extends IOException {
        private final int statusCode;
        private final boolean certError;
        private final boolean networkError;

        public ApiException(String message, int statusCode, boolean certError, boolean networkError, Throwable cause) {
            super(message, cause);
            this.statusCode = statusCode;
            this.certError = certError;
            this.networkError = networkError;
        }

        public int getStatusCode() {
            return statusCode;
        }

        public boolean isAuthError() {
            return statusCode == 401 || statusCode == 403;
        }

        public boolean isCertError() {
            return certError;
        }

        public boolean isNetworkError() {
            return networkError;
        }
    }

    private static final class OutputWriteException extends IOException {
        OutputWriteException(IOException cause) {
            super(cause);
        }
    }

    public static final int ROUTE_FAILURE_OTHER = 0;
    public static final int ROUTE_FAILURE_PRE_CONNECT = 1;
    public static final int ROUTE_FAILURE_POLICY_BLOCKED = 2;

    /** Result of opening a single-request direct connection (e.g. via a non-VPN WiFi Network). */
    public static final class OpenedConnection {
        public final HttpsURLConnection connection;
        public final Object routeToken;
        public final boolean sameAsDefault;

        public OpenedConnection(HttpsURLConnection connection, Object routeToken, boolean sameAsDefault) {
            this.connection = connection;
            this.routeToken = routeToken;
            this.sameAsDefault = sameAsDefault;
        }
    }

    /**
     * Pure-Java hook for opening single-request direct connections without binding the process.
     * Installed by Android runtime (LanNetworkRouter); null falls back to standard Proxy.NO_PROXY.
     */
    public interface DirectRouteOpener {
        OpenedConnection openDirect(URL url, String pairedIp) throws IOException;

        int classifyDirectFailure(Throwable error);

        void onDirectConnectFailed(Object routeToken, String targetIp, Throwable error, int failureClass);

        void onDirectConnectSucceeded(Object routeToken, String targetIp);
    }

    interface DefaultConnectionFactory {
        HttpsURLConnection open(URL url) throws IOException;
    }

    private interface ConnectionConfigurator {
        void configure(HttpsURLConnection conn) throws IOException;
    }

    private static final DefaultConnectionFactory SYSTEM_DEFAULT_FACTORY = new DefaultConnectionFactory() {
        @Override
        public HttpsURLConnection open(URL url) throws IOException {
            return (HttpsURLConnection) url.openConnection(Proxy.NO_PROXY);
        }
    };

    private static volatile DirectRouteOpener defaultRouteOpener;

    public static void setDefaultRouteOpener(DirectRouteOpener opener) {
        defaultRouteOpener = opener;
    }

    private final PairingConfig config;
    private final SSLSocketFactory pinnedSocketFactory;
    private final HostnameVerifier pinnedHostnameVerifier;
    private final boolean hasRouteOpenerOverride;
    private final DirectRouteOpener routeOpenerOverride;
    private final DefaultConnectionFactory defaultConnectionFactory;

    public PocketLinkClient(PairingConfig config) throws ApiException {
        this(config, false, null, SYSTEM_DEFAULT_FACTORY);
    }

    PocketLinkClient(PairingConfig config, DirectRouteOpener routeOpener, DefaultConnectionFactory defaultFactory)
            throws ApiException {
        this(config, true, routeOpener, defaultFactory != null ? defaultFactory : SYSTEM_DEFAULT_FACTORY);
    }

    private PocketLinkClient(
            PairingConfig config,
            boolean hasRouteOpenerOverride,
            DirectRouteOpener routeOpenerOverride,
            DefaultConnectionFactory defaultConnectionFactory
    ) throws ApiException {
        if (config == null) {
            throw new IllegalArgumentException("config is null");
        }
        if (!PairingConfig.isPrivateIpv4(config.getIp()) || config.getPort() != PairingConfig.PROTOCOL_PORT) {
            throw new ApiException("非法的私网服务端地址", -1, false, false, null);
        }
        this.config = config;
        this.hasRouteOpenerOverride = hasRouteOpenerOverride;
        this.routeOpenerOverride = routeOpenerOverride;
        this.defaultConnectionFactory = defaultConnectionFactory;
        final byte[] expectedFingerprint = config.getCertSha256Bytes();

        try {
            X509TrustManager pinningManager = new X509TrustManager() {
                @Override
                public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    throw new CertificateException("Client authentication is not supported");
                }

                @Override
                public void checkServerTrusted(X509Certificate[] chain, String authType) throws CertificateException {
                    verifyLeafCertFingerprint(chain, expectedFingerprint);
                }

                @Override
                public X509Certificate[] getAcceptedIssuers() {
                    return new X509Certificate[0];
                }
            };

            SSLContext sslContext = SSLContext.getInstance("TLSv1.2");
            sslContext.init(null, new TrustManager[]{pinningManager}, new SecureRandom());
            this.pinnedSocketFactory = new Tls12OnlySocketFactory(sslContext.getSocketFactory());
            this.pinnedHostnameVerifier = new HostnameVerifier() {
                @Override
                public boolean verify(String hostname, SSLSession session) {
                    if (hostname == null || !hostname.equals(config.getIp()) || session == null) {
                        return false;
                    }
                    try {
                        Certificate[] peerCerts = session.getPeerCertificates();
                        if (peerCerts == null || peerCerts.length == 0) {
                            return false;
                        }
                        byte[] actual = sha256(peerCerts[0].getEncoded());
                        return MessageDigest.isEqual(actual, expectedFingerprint);
                    } catch (Exception e) {
                        return false;
                    }
                }
            };
        } catch (GeneralSecurityException e) {
            throw new ApiException("初始化 TLS 1.2 安全连接失败", -1, true, false, e);
        }
    }

    public List<TransferItem> fetchList() throws ApiException {
        return fetchListWithRevoked().items;
    }

    public TransferItem.ListResult fetchListWithRevoked() throws ApiException {
        HttpsURLConnection conn = null;
        try {
            conn = connectPinnedConnection("/v1/list", "GET", NORMAL_READ_TIMEOUT_MS, false, null, null,
                    new ConnectionConfigurator() {
                        @Override
                        public void configure(HttpsURLConnection c) {
                            c.setRequestProperty(CLIENT_HEADER_NAME, CLIENT_HEADER_VALUE);
                        }
                    });
            int code = conn.getResponseCode();
            checkSuccessStatus(code, 200);
            String body = readUtf8Bounded(conn.getInputStream(), 2 * 1024 * 1024);
            return TransferItem.parseListResultJson(body);
        } catch (ApiException e) {
            throw e;
        } catch (JSONException e) {
            throw new ApiException("服务端返回的数据格式异常", -1, false, false, e);
        } catch (IOException e) {
            throw classifyIoException(e);
        } finally {
            disconnectQuietly(conn);
        }
    }

    public List<TransferItem> waitUpdates(String afterId, AtomicReference<HttpsURLConnection> activeConnRef)
            throws ApiException {
        return waitUpdatesWithRevoked(afterId, activeConnRef).items;
    }

    public TransferItem.ListResult waitUpdatesWithRevoked(String afterId, AtomicReference<HttpsURLConnection> activeConnRef)
            throws ApiException {
        return waitUpdatesWithRevoked(afterId, null, activeConnRef);
    }

    public TransferItem.ListResult waitUpdatesWithRevoked(
            String afterId,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef
    ) throws ApiException {
        String safeAfter = "";
        if (afterId != null && !afterId.isEmpty()) {
            if (!PairingConfig.isLowerHex(afterId, 32)) {
                throw new ApiException("无效的条目标识", -1, false, false, null);
            }
            safeAfter = afterId;
        }

        HttpsURLConnection conn = null;
        try {
            conn = connectPinnedConnection("/v1/wait?after=" + safeAfter, "GET", WAIT_READ_TIMEOUT_MS,
                    false, cancelled, activeConnRef, new ConnectionConfigurator() {
                        @Override
                        public void configure(HttpsURLConnection c) {
                            c.setRequestProperty(CLIENT_HEADER_NAME, CLIENT_HEADER_VALUE);
                        }
                    });
            int code = conn.getResponseCode();
            checkSuccessStatus(code, 200);
            String body = readUtf8Bounded(conn.getInputStream(), 2 * 1024 * 1024);
            return TransferItem.parseListResultJson(body);
        } catch (ApiException e) {
            throw e;
        } catch (JSONException e) {
            throw new ApiException("服务端返回的数据格式异常", -1, false, false, e);
        } catch (IOException e) {
            throw classifyIoException(e);
        } finally {
            if (activeConnRef != null) {
                activeConnRef.compareAndSet(conn, null);
            }
            disconnectQuietly(conn);
        }
    }

    /**
     * Reports that the phone has committed and size-verified the saved file.
     * Returns true on HTTP 200 {"ok":true}, false on HTTP 404 (unknown id or legacy server),
     * and throws ApiException on 409/auth/cert/network/5xx errors.
     */
    public boolean acknowledgeSaved(String id, long size) throws ApiException {
        validateItemId(id);
        if (size < 0L || size > MAX_UPLOAD_BYTES) {
            throw new ApiException("无效的文件大小", 400, false, false, null);
        }
        HttpsURLConnection conn = null;
        try {
            conn = connectPinnedConnection("/v1/ack?id=" + id + "&size=" + size, "POST", NORMAL_READ_TIMEOUT_MS,
                    false, null, null, new ConnectionConfigurator() {
                        @Override
                        public void configure(HttpsURLConnection c) {
                            c.setDoOutput(true);
                            c.setFixedLengthStreamingMode(0L);
                        }
                    });
            try (OutputStream out = conn.getOutputStream()) {
                out.flush();
            }
            int code = conn.getResponseCode();
            if (code == 404) {
                return false;
            }
            checkSuccessStatus(code, 200);
            String body = readUtf8Bounded(conn.getInputStream(), 64 * 1024);
            JSONObject obj = new JSONObject(body);
            if (!obj.optBoolean("ok", false)) {
                throw new ApiException("电脑端未确认回执", code, false, false, null);
            }
            return true;
        } catch (ApiException e) {
            throw e;
        } catch (JSONException e) {
            throw new ApiException("回执响应格式异常", -1, false, false, e);
        } catch (IOException e) {
            throw classifyIoException(e);
        } finally {
            disconnectQuietly(conn);
        }
    }

    public String downloadText(String itemId, long maxBytes) throws ApiException {
        validateItemId(itemId);
        long cap = Math.max(1024L, Math.min(maxBytes, 2L * 1024L * 1024L));
        HttpsURLConnection conn = null;
        try {
            conn = connectPinnedConnection("/v1/file/" + itemId, "GET", NORMAL_READ_TIMEOUT_MS,
                    false, null, null, null);
            int code = conn.getResponseCode();
            checkSuccessStatus(code, 200);
            return readUtf8Bounded(conn.getInputStream(), (int) cap);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw classifyIoException(e);
        } finally {
            disconnectQuietly(conn);
        }
    }

    /**
     * Streams a file from GET /v1/file/{id} directly into targetFile using Range resume if interrupted.
     */
    public void downloadToFile(
            String itemId,
            File targetFile,
            long expectedSize,
            ProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef
    ) throws ApiException {
        validateItemId(itemId);
        File parent = targetFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmpFile = new File(parent, targetFile.getName() + ".part");
        long downloaded = tmpFile.isFile() ? tmpFile.length() : 0L;
        if (expectedSize >= 0L && downloaded > expectedSize) {
            tmpFile.delete();
            downloaded = 0L;
        }

        int attempt = 0;
        while (true) {
            checkCancelled(cancelled);
            HttpsURLConnection conn = null;
            try {
                final long rangeStart = downloaded;
                conn = connectPinnedConnection("/v1/file/" + itemId, "GET", NORMAL_READ_TIMEOUT_MS,
                        false, cancelled, activeConnRef, rangeStart > 0L ? new ConnectionConfigurator() {
                            @Override
                            public void configure(HttpsURLConnection c) {
                                c.setRequestProperty("Range", "bytes=" + rangeStart + "-");
                            }
                        } : null);

                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    throw new ApiException("服务端返回重定向，已拒绝", code, false, false, null);
                }
                boolean append;
                long totalSize = expectedSize;
                if (downloaded > 0L && code == 206) {
                    long[] range = parseContentRange(conn.getHeaderField("Content-Range"));
                    if (range == null || range[0] != downloaded) {
                        tmpFile.delete();
                        throw new ApiException("断点续传起始位置不匹配", code, false, false, null);
                    }
                    long rangeEnd = range[1];
                    long rangeTotal = range[2];
                    if (rangeTotal >= 0L) {
                        if (totalSize >= 0L && rangeTotal != totalSize) {
                            tmpFile.delete();
                            throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                        }
                        totalSize = rangeTotal;
                    }
                    long rangeSpan = rangeEnd - range[0] + 1L;
                    long remLen = conn.getContentLengthLong();
                    if (remLen >= 0L && remLen != rangeSpan) {
                        tmpFile.delete();
                        throw new ApiException("断点续传响应长度异常", code, false, false, null);
                    }
                    if (totalSize >= 0L && rangeEnd + 1L > totalSize) {
                        tmpFile.delete();
                        throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                    }
                    append = true;
                } else if (code == 200) {
                    long respLen = conn.getContentLengthLong();
                    if (expectedSize >= 0L) {
                        if (respLen >= 0L && respLen != expectedSize) {
                            tmpFile.delete();
                            throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                        }
                        totalSize = expectedSize;
                    } else if (respLen >= 0L) {
                        totalSize = respLen;
                    }
                    append = false;
                    downloaded = 0L;
                } else if (code == 416 && downloaded > 0L && expectedSize > 0L && downloaded == expectedSize) {
                    long unsatisfiedTotal = parseUnsatisfiedRangeTotal(conn.getHeaderField("Content-Range"));
                    if (unsatisfiedTotal >= 0L && unsatisfiedTotal != expectedSize) {
                        tmpFile.delete();
                        throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                    }
                    // Already complete on disk.
                    break;
                } else {
                    checkSuccessStatus(code, 200);
                    append = false;
                }

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(tmpFile, append)) {
                    byte[] buf = new byte[IO_BUFFER_SIZE];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        checkCancelled(cancelled);
                        if (totalSize >= 0L && downloaded + n > totalSize) {
                            tmpFile.delete();
                            throw new ApiException("电脑端原文件已变更，实际数据超出清单长度", 409, false, false, null);
                        }
                        try {
                            out.write(buf, 0, n);
                        } catch (IOException we) {
                            throw new OutputWriteException(we);
                        }
                        downloaded += n;
                        if (listener != null) {
                            listener.onProgress(downloaded, totalSize);
                        }
                    }
                    if (totalSize >= 0L && downloaded != totalSize) throw new IOException("文件接收不完整");
                    try {
                        out.flush();
                    } catch (IOException we) {
                        throw new OutputWriteException(we);
                    }
                }

                // Completed normally.
                break;
            } catch (ApiException e) {
                throw e;
            } catch (OutputWriteException e) {
                tmpFile.delete();
                throw new ApiException("写入本地缓存失败，请检查存储空间", -1, false, false, e.getCause());
            } catch (IOException e) {
                if (cancelled != null && cancelled.get()) {
                    tmpFile.delete();
                    throw new ApiException("已取消下载", -1, false, false, e);
                }
                attempt++;
                if (attempt > MAX_RESUME_ATTEMPTS || isCertFailure(e)) {
                    throw classifyIoException(e);
                }
                sleepQuietly(600L * attempt);
            } finally {
                if (activeConnRef != null) {
                    activeConnRef.compareAndSet(conn, null);
                }
                disconnectQuietly(conn);
            }
        }

        if (targetFile.exists()) {
            targetFile.delete();
        }
        if (!tmpFile.renameTo(targetFile)) {
            throw new ApiException("保存本地缓存文件失败", -1, false, false, null);
        }
    }

    /**
     * Streams a file from GET /v1/file/{id} directly to an OutputStream (e.g. SAF document).
     * Uses 64 KB buffer and attempts Range resume on transient mid-stream disconnects.
     */
    public void downloadToStream(
            String itemId,
            OutputStream out,
            long expectedSize,
            ProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef
    ) throws ApiException {
        validateItemId(itemId);
        long downloaded = 0L;
        long totalSize = expectedSize;
        int attempt = 0;

        while (true) {
            checkCancelled(cancelled);
            HttpsURLConnection conn = null;
            try {
                final long rangeStart = downloaded;
                conn = connectPinnedConnection("/v1/file/" + itemId, "GET", NORMAL_READ_TIMEOUT_MS,
                        false, cancelled, activeConnRef, rangeStart > 0L ? new ConnectionConfigurator() {
                            @Override
                            public void configure(HttpsURLConnection c) {
                                c.setRequestProperty("Range", "bytes=" + rangeStart + "-");
                            }
                        } : null);

                int code = conn.getResponseCode();
                if (code >= 300 && code < 400) {
                    throw new ApiException("服务端返回重定向，已拒绝", code, false, false, null);
                }
                if (downloaded == 0L) {
                    checkSuccessStatus(code, 200);
                    long respLen = conn.getContentLengthLong();
                    if (expectedSize >= 0L) {
                        if (respLen >= 0L && respLen != expectedSize) {
                            throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                        }
                        totalSize = expectedSize;
                    } else if (respLen >= 0L) {
                        totalSize = respLen;
                    }
                } else {
                    if (code == 206) {
                        long[] range = parseContentRange(conn.getHeaderField("Content-Range"));
                        if (range == null || range[0] != downloaded) {
                            throw new ApiException("断点续传起始位置与本地进度不匹配", code, false, false, null);
                        }
                        long rangeEnd = range[1];
                        long rangeTotal = range[2];
                        if (rangeTotal >= 0L) {
                            if (totalSize >= 0L && rangeTotal != totalSize) {
                                throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                            }
                            totalSize = rangeTotal;
                        }
                        long rangeSpan = rangeEnd - range[0] + 1L;
                        long remLen = conn.getContentLengthLong();
                        if (remLen >= 0L && remLen != rangeSpan) {
                            throw new ApiException("断点续传响应长度异常", code, false, false, null);
                        }
                        if (totalSize >= 0L && rangeEnd + 1L > totalSize) {
                            throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                        }
                    } else if (code == 416 && totalSize > 0L && downloaded == totalSize) {
                        long unsatisfiedTotal = parseUnsatisfiedRangeTotal(conn.getHeaderField("Content-Range"));
                        if (unsatisfiedTotal >= 0L && unsatisfiedTotal != totalSize) {
                            throw new ApiException("电脑端原文件已变更，长度与清单不一致，请重新发送", 409, false, false, null);
                        }
                        break;
                    } else {
                        throw new ApiException("断点续传失败（HTTP " + code + "）", code, false, false, null);
                    }
                }

                try (InputStream in = conn.getInputStream()) {
                    byte[] buf = new byte[IO_BUFFER_SIZE];
                    int n;
                    while ((n = in.read(buf)) != -1) {
                        checkCancelled(cancelled);
                        if (totalSize >= 0L && downloaded + n > totalSize) {
                            throw new ApiException("电脑端原文件已变更，实际数据超出清单长度", 409, false, false, null);
                        }
                        try {
                            out.write(buf, 0, n);
                        } catch (IOException we) {
                            throw new OutputWriteException(we);
                        }
                        downloaded += n;
                        if (listener != null) {
                            listener.onProgress(downloaded, totalSize);
                        }
                    }
                    if (totalSize >= 0L && downloaded != totalSize) throw new IOException("文件接收不完整");
                    try {
                        out.flush();
                    } catch (IOException we) {
                        throw new OutputWriteException(we);
                    }
                }

                break;
            } catch (ApiException e) {
                throw e;
            } catch (OutputWriteException e) {
                throw new ApiException("写入本地文件失败，请检查存储空间或目录权限", -1, false, false, e.getCause());
            } catch (IOException e) {
                if (cancelled != null && cancelled.get()) {
                    throw new ApiException("已取消保存", -1, false, false, e);
                }
                attempt++;
                if (attempt > MAX_RESUME_ATTEMPTS || isCertFailure(e)) {
                    throw classifyIoException(e);
                }
                sleepQuietly(600L * attempt);
            } finally {
                if (activeConnRef != null) {
                    activeConnRef.compareAndSet(conn, null);
                }
                disconnectQuietly(conn);
            }
        }
    }

    public void uploadText(
            String name,
            String text,
            ProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef
    ) throws ApiException {
        if (text == null) {
            throw new ApiException("文本内容为空", -1, false, false, null);
        }
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_TEXT_BYTES) {
            throw new ApiException("文字内容超过 1 MiB 限制", 413, false, false, null);
        }
        String safeName = TransferItem.sanitizeFileName(name, "文本消息.txt");
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            uploadStream(TransferItem.KIND_TEXT, safeName, in, bytes.length, listener, cancelled, activeConnRef);
        } catch (ApiException e) {
            throw e;
        } catch (IOException e) {
            throw classifyIoException(e);
        }
    }

    public void uploadStream(
            String kind,
            String name,
            InputStream in,
            long contentLength,
            ProgressListener listener,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef
    ) throws ApiException {
        if (!TransferItem.KIND_TEXT.equals(kind)
                && !TransferItem.KIND_FILE.equals(kind)
                && !TransferItem.KIND_IMAGE.equals(kind)) {
            throw new ApiException("不支持的上传类型", 400, false, false, null);
        }
        if (contentLength < 0L) {
            throw new ApiException("无法确定文件大小", 400, false, false, null);
        }
        if (TransferItem.KIND_TEXT.equals(kind) && contentLength > MAX_TEXT_BYTES) {
            throw new ApiException("文字内容超过 1 MiB 限制", 413, false, false, null);
        }
        if (contentLength > MAX_UPLOAD_BYTES) {
            throw new ApiException("文件超过 2 GiB 大小限制", 413, false, false, null);
        }

        String safeName = TransferItem.sanitizeFileName(name, "file");
        String encodedName;
        try {
            encodedName = URLEncoder.encode(safeName, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            throw new ApiException("文件名编码失败", -1, false, false, e);
        }

        String path = "/v1/upload?kind=" + kind + "&name=" + encodedName;
        final String contentType = TransferItem.KIND_TEXT.equals(kind)
                ? "text/plain; charset=utf-8"
                : "application/octet-stream";
        HttpsURLConnection conn = null;
        try {
            // Only falls back from direct WiFi on definitive pre-connect failures before any body byte is read/sent.
            conn = connectPinnedConnection(path, "POST", NORMAL_READ_TIMEOUT_MS,
                    true, cancelled, activeConnRef, new ConnectionConfigurator() {
                        @Override
                        public void configure(HttpsURLConnection c) {
                            c.setDoOutput(true);
                            c.setFixedLengthStreamingMode(contentLength);
                            c.setRequestProperty("Content-Type", contentType);
                        }
                    });

            long sent = 0L;
            try (OutputStream out = conn.getOutputStream()) {
                byte[] buf = new byte[IO_BUFFER_SIZE];
                int n;
                while ((n = in.read(buf)) != -1) {
                    checkCancelled(cancelled);
                    if (sent + n > contentLength) {
                        throw new ApiException("读取到的文件长度超出预期", -1, false, false, null);
                    }
                    out.write(buf, 0, n);
                    sent += n;
                    if (listener != null) {
                        listener.onProgress(sent, contentLength);
                    }
                }
                if (sent != contentLength) {
                    throw new ApiException("文件未完整读取，上传中止", -1, false, false, null);
                }
                out.flush();
            }

            int code = conn.getResponseCode();
            checkSuccessStatus(code, 200);
            String body = readUtf8Bounded(conn.getInputStream(), 64 * 1024);
            JSONObject obj = new JSONObject(body);
            if (!obj.optBoolean("ok", false)) {
                throw new ApiException("电脑端未确认上传成功", code, false, false, null);
            }
        } catch (ApiException e) {
            throw e;
        } catch (JSONException e) {
            throw new ApiException("上传响应格式异常", -1, false, false, e);
        } catch (IOException e) {
            if (cancelled != null && cancelled.get()) {
                throw new ApiException("已取消上传", -1, false, false, e);
            }
            throw classifyIoException(e);
        } finally {
            if (activeConnRef != null) {
                activeConnRef.compareAndSet(conn, null);
            }
            disconnectQuietly(conn);
        }
    }

    private HttpsURLConnection connectPinnedConnection(
            String pathAndQuery,
            String method,
            int readTimeoutMs,
            boolean uploadRequest,
            AtomicBoolean cancelled,
            AtomicReference<HttpsURLConnection> activeConnRef,
            ConnectionConfigurator configurator
    ) throws IOException {
        checkCancelled(cancelled);
        URL url = new URL("https", config.getIp(), config.getPort(), pathAndQuery);
        DirectRouteOpener opener = hasRouteOpenerOverride ? routeOpenerOverride : defaultRouteOpener;

        if (opener != null) {
            OpenedConnection direct = null;
            try {
                direct = opener.openDirect(url, config.getIp());
            } catch (IOException | SecurityException | IllegalArgumentException e) {
                checkCancelled(cancelled);
                if (isCertFailure(e)) {
                    throw asIoException(e);
                }
                int cls = safeClassifyFailure(opener, e);
                safeNotifyFailed(opener, null, config.getIp(), e, cls);
            }

            if (direct != null && direct.connection != null) {
                HttpsURLConnection conn = direct.connection;
                boolean succeeded = false;
                try {
                    configureBaseConnection(conn, method, readTimeoutMs);
                    if (configurator != null) {
                        configurator.configure(conn);
                    }
                    if (activeConnRef != null) {
                        activeConnRef.set(conn);
                    }
                    checkCancelled(cancelled);
                    conn.connect();
                    checkCancelled(cancelled);
                    safeNotifySucceeded(opener, direct.routeToken, config.getIp());
                    succeeded = true;
                    return conn;
                } catch (ApiException e) {
                    throw e;
                } catch (IOException | SecurityException | IllegalArgumentException e) {
                    boolean externallyAborted = (activeConnRef != null && activeConnRef.get() != conn);
                    if ((cancelled != null && cancelled.get()) || externallyAborted) {
                        throw asIoException(e);
                    }
                    if (isCertFailure(e)) {
                        throw asIoException(e);
                    }
                    int cls = safeClassifyFailure(opener, e);
                    safeNotifyFailed(opener, direct.routeToken, config.getIp(), e, cls);
                    if (direct.sameAsDefault) {
                        throw asIoException(e);
                    }
                    if (uploadRequest && !isSafeUploadFallbackFailure(e, cls)) {
                        throw asIoException(e);
                    }
                    // Safe to fall back to the default route (Proxy.NO_PROXY).
                } finally {
                    if (!succeeded) {
                        if (activeConnRef != null) {
                            activeConnRef.compareAndSet(conn, null);
                        }
                        disconnectQuietly(conn);
                    }
                }
            }
        }

        checkCancelled(cancelled);
        HttpsURLConnection conn = defaultConnectionFactory.open(url);
        boolean ready = false;
        try {
            configureBaseConnection(conn, method, readTimeoutMs);
            if (configurator != null) {
                configurator.configure(conn);
            }
            if (activeConnRef != null) {
                activeConnRef.set(conn);
            }
            checkCancelled(cancelled);
            ready = true;
            return conn;
        } finally {
            if (!ready) {
                if (activeConnRef != null) {
                    activeConnRef.compareAndSet(conn, null);
                }
                disconnectQuietly(conn);
            }
        }
    }

    private void configureBaseConnection(HttpsURLConnection conn, String method, int readTimeoutMs)
            throws IOException {
        conn.setSSLSocketFactory(pinnedSocketFactory);
        conn.setHostnameVerifier(pinnedHostnameVerifier);
        conn.setInstanceFollowRedirects(false);
        conn.setUseCaches(false);
        conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
        conn.setReadTimeout(readTimeoutMs);
        conn.setRequestMethod(method);
        // Header is transmitted by HttpsURLConnection strictly after TLS handshake + TrustManager pinning pass.
        conn.setRequestProperty("Authorization", "Bearer " + config.getTokenHex());
        conn.setRequestProperty("Accept", "application/json, */*");
    }

    static boolean isSafeUploadFallbackFailure(Throwable error, int failureClass) {
        if (error == null || isCertFailure(error)) {
            return false;
        }
        if (failureClass == ROUTE_FAILURE_POLICY_BLOCKED || failureClass == ROUTE_FAILURE_PRE_CONNECT) {
            return true;
        }
        Throwable cur = error;
        while (cur != null) {
            if (cur instanceof SecurityException
                    || cur instanceof ConnectException
                    || cur instanceof NoRouteToHostException
                    || cur instanceof BindException
                    || cur instanceof UnknownHostException) {
                return true;
            }
            if (cur instanceof SocketTimeoutException) {
                String msg = cur.getMessage();
                if (msg == null || !msg.toLowerCase(Locale.US).contains("read")) {
                    return true;
                }
                return false;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static int safeClassifyFailure(DirectRouteOpener opener, Throwable error) {
        try {
            return opener.classifyDirectFailure(error);
        } catch (Throwable ignored) {
            return ROUTE_FAILURE_OTHER;
        }
    }

    private static void safeNotifyFailed(
            DirectRouteOpener opener,
            Object routeToken,
            String targetIp,
            Throwable error,
            int failureClass
    ) {
        try {
            opener.onDirectConnectFailed(routeToken, targetIp, error, failureClass);
        } catch (Throwable ignored) {
        }
    }

    private static void safeNotifySucceeded(DirectRouteOpener opener, Object routeToken, String targetIp) {
        try {
            opener.onDirectConnectSucceeded(routeToken, targetIp);
        } catch (Throwable ignored) {
        }
    }

    private static IOException asIoException(Throwable error) {
        if (error instanceof IOException) {
            return (IOException) error;
        }
        if (error instanceof SecurityException) {
            return new IOException("系统网络策略拒绝连接", error);
        }
        return new IOException("网络连接异常", error);
    }

    private static void validateItemId(String itemId) throws ApiException {
        if (!PairingConfig.isLowerHex(itemId, 32)) {
            throw new ApiException("无效的文件标识", 400, false, false, null);
        }
    }

    private static void checkCancelled(AtomicBoolean cancelled) throws ApiException {
        if (cancelled != null && cancelled.get()) {
            throw new ApiException("操作已取消", -1, false, false, null);
        }
    }

    private static void checkSuccessStatus(int code, int expected) throws ApiException {
        if (code == expected) {
            return;
        }
        if (code >= 300 && code < 400) {
            throw new ApiException("服务端返回重定向，已拒绝", code, false, false, null);
        }
        if (code == 401 || code == 403) {
            throw new ApiException("身份校验未通过，请重新扫码配对", code, false, false, null);
        }
        if (code == 404) {
            throw new ApiException("内容不存在、已被清理或电脑端原文件已移走", code, false, false, null);
        }
        if (code == 410) {
            throw new ApiException("电脑端原文件已移动、变更或无法读取，请重新发送", code, false, false, null);
        }
        if (code == 409) {
            throw new ApiException("电脑端原文件已变更或长度不匹配，请重新发送", code, false, false, null);
        }
        if (code == 413) {
            throw new ApiException("内容大小超过服务端限制", code, false, false, null);
        }
        if (code == 507) {
            throw new ApiException("电脑端队列或存储空间已满，请先清理后再试", code, false, false, null);
        }
        if (code >= 400 && code < 500) {
            throw new ApiException("请求被拒绝（HTTP " + code + "）", code, false, false, null);
        }
        throw new ApiException("电脑端服务异常（HTTP " + code + "）", code, false, false, null);
    }

    /**
     * Parses HTTP Content-Range header of the form "bytes start-end/total" or "bytes start-end/*".
     * Returns {start, end, total} (total == -1 for '*'), or null if missing/malformed.
     */
    private static long[] parseContentRange(String header) {
        if (header == null) {
            return null;
        }
        String s = header.trim();
        if (!s.regionMatches(true, 0, "bytes ", 0, 6)) {
            return null;
        }
        String rest = s.substring(6).trim();
        int slash = rest.indexOf('/');
        if (slash <= 0 || slash + 1 >= rest.length()) {
            return null;
        }
        String rangePart = rest.substring(0, slash).trim();
        String totalPart = rest.substring(slash + 1).trim();
        int dash = rangePart.indexOf('-');
        if (dash <= 0 || dash + 1 >= rangePart.length()) {
            return null;
        }
        try {
            long start = Long.parseLong(rangePart.substring(0, dash).trim());
            long end = Long.parseLong(rangePart.substring(dash + 1).trim());
            long total = "*".equals(totalPart) ? -1L : Long.parseLong(totalPart);
            if (start < 0L || end < start) {
                return null;
            }
            if (total != -1L && total <= end) {
                return null;
            }
            return new long[]{start, end, total};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** Parses "bytes * /total" on HTTP 416 responses; returns -1 if absent/unparseable. */
    private static long parseUnsatisfiedRangeTotal(String header) {
        if (header == null) {
            return -1L;
        }
        String s = header.trim();
        if (!s.regionMatches(true, 0, "bytes ", 0, 6)) {
            return -1L;
        }
        int slash = s.indexOf('/');
        if (slash <= 0 || slash + 1 >= s.length()) {
            return -1L;
        }
        try {
            long total = Long.parseLong(s.substring(slash + 1).trim());
            return total >= 0L ? total : -1L;
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private static String readUtf8Bounded(InputStream in, int maxBytes) throws IOException {
        try (InputStream input = in;
             ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int total = 0;
            int n;
            while ((n = input.read(buf)) != -1) {
                total += n;
                if (total > maxBytes) {
                    throw new ApiException("响应数据超出安全长度限制", -1, false, false, null);
                }
                baos.write(buf, 0, n);
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static ApiException classifyIoException(IOException e) {
        if (e instanceof ApiException) {
            return (ApiException) e;
        }
        if (isCertFailure(e)) {
            return new ApiException("电脑端证书指纹不匹配，已阻止发送令牌", -1, true, false, e);
        }
        if (e instanceof SocketTimeoutException) {
            return new ApiException("连接超时，请检查局域网或 Tailscale 状态", -1, false, true, e);
        }
        if (e instanceof ConnectException) {
            return new ApiException("无法连接电脑端，请确认电脑端随传已启动", -1, false, true, e);
        }
        return new ApiException("网络通信中断，请稍后重试", -1, false, true, e);
    }

    private static boolean isCertFailure(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof SSLHandshakeException || cur instanceof CertificateException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private static void verifyLeafCertFingerprint(X509Certificate[] chain, byte[] expectedSha256)
            throws CertificateException {
        if (chain == null || chain.length == 0 || chain[0] == null) {
            throw new CertificateException("Empty server certificate chain");
        }
        try {
            byte[] actual = sha256(chain[0].getEncoded());
            if (!MessageDigest.isEqual(actual, expectedSha256)) {
                throw new CertificateException("Server certificate fingerprint mismatch");
            }
        } catch (CertificateException e) {
            throw e;
        } catch (Exception e) {
            throw new CertificateException("Certificate verification failed", e);
        }
    }

    private static byte[] sha256(byte[] input) throws GeneralSecurityException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return md.digest(input);
    }

    public static void disconnectQuietly(HttpsURLConnection conn) {
        if (conn != null) {
            try {
                conn.disconnect();
            } catch (Exception ignored) {
            }
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * SSLSocketFactory wrapper that restricts sockets strictly to TLS 1.2.
     */
    private static final class Tls12OnlySocketFactory extends SSLSocketFactory {
        private static final String[] PROTOCOLS = new String[]{"TLSv1.2"};
        private final SSLSocketFactory delegate;

        Tls12OnlySocketFactory(SSLSocketFactory delegate) {
            this.delegate = delegate;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose) throws IOException {
            return configure(delegate.createSocket(s, host, port, autoClose));
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configure(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
            return configure(delegate.createSocket(host, port, localHost, localPort));
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configure(delegate.createSocket(host, port));
        }

        @Override
        public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return configure(delegate.createSocket(address, port, localAddress, localPort));
        }

        private Socket configure(Socket socket) {
            if (socket instanceof SSLSocket) {
                ((SSLSocket) socket).setEnabledProtocols(PROTOCOLS);
            }
            return socket;
        }
    }
}
