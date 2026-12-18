package com.pilipala.marcomovie;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.ConnectionPool;
import okhttp3.Dispatcher;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Shared HTTP/2 connection-pooled OkHttp3 transport for Android TV curated charts, backdrop stills,
 * ClearLogo assets, and poster thumbnails. Eliminates repeated TCP+TLS handshakes across Douban,
 * Bilibili, Bing, and CDN artwork requests.
 */
final class TvArtworkHttp {
    private static volatile OkHttpClient sharedClient;

    private TvArtworkHttp() {}

    static OkHttpClient client() {
        OkHttpClient existing = sharedClient;
        if (existing != null) return existing;
        synchronized (TvArtworkHttp.class) {
            if (sharedClient != null) return sharedClient;
            Dispatcher dispatcher =
                    new Dispatcher(com.poixtig.kino.core.KinoArtworkRuntime.httpExecutor());
            dispatcher.setMaxRequests(24);
            dispatcher.setMaxRequestsPerHost(8);
            sharedClient =
                    new OkHttpClient.Builder()
                            .dns(com.poixtig.kino.core.KinoNetworkDns.INSTANCE)
                            .connectionPool(new ConnectionPool(16, 5, TimeUnit.MINUTES))
                            .dispatcher(dispatcher)
                            .connectTimeout(2500, TimeUnit.MILLISECONDS)
                            .readTimeout(6000, TimeUnit.MILLISECONDS)
                            .callTimeout(10000, TimeUnit.MILLISECONDS)
                            .followRedirects(true)
                            .followSslRedirects(true)
                            .retryOnConnectionFailure(true)
                            .build();
            return sharedClient;
        }
    }

    static OkHttpClient withTimeouts(int connectMs, int readMs, int callMs) {
        return client().newBuilder()
                .connectTimeout(Math.max(400, connectMs), TimeUnit.MILLISECONDS)
                .readTimeout(Math.max(500, readMs), TimeUnit.MILLISECONDS)
                .callTimeout(Math.max(800, callMs), TimeUnit.MILLISECONDS)
                .build();
    }

    static final class HttpResult {
        final int code;
        final byte[] bytes;

        HttpResult(int code, byte[] bytes) {
            this.code = code;
            this.bytes = bytes;
        }
    }

    static boolean canUsePooledClient(String url) {
        if (url == null) return false;
        String trimmed = url.trim();
        if (trimmed.isEmpty()) return false;
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false;
        if (ProxyAddress.isSourceProxy(trimmed) || ProxyAddress.isInProcessMediaProxy(trimmed)) {
            return false;
        }
        try {
            java.net.URL u = new java.net.URL(trimmed);
            String host = u.getHost();
            if (host == null || host.isEmpty()) return false;
            String lh = host.toLowerCase(java.util.Locale.ROOT);
            if ("127.0.0.1".equals(lh) || "localhost".equals(lh) || "::1".equals(lh)) {
                return false;
            }
            if (TvTmdbArtworkClient.shouldUseDohForHost(host)) {
                return false;
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static final int HOST_COOLDOWN_THRESHOLD = 3;
    static final long HOST_COOLDOWN_MS = 120_000L;
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> HOST_FAIL_STREAK =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> HOST_COOLDOWN_UNTIL =
            new java.util.concurrent.ConcurrentHashMap<>();

    static boolean shouldTripHostCooldown(int streak) {
        return streak >= HOST_COOLDOWN_THRESHOLD;
    }

    static boolean isCooldownActive(long untilMs, long nowMs) {
        return untilMs > 0L && nowMs < untilMs;
    }

    private static String extractHostLower(String url) {
        if (url == null) return "";
        try {
            String h = new java.net.URL(url.trim()).getHost();
            return h == null ? "" : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isHostCoolingDown(String host) {
        if (host == null || host.isEmpty()) return false;
        Long until = HOST_COOLDOWN_UNTIL.get(host);
        if (until == null) return false;
        long now = System.currentTimeMillis();
        if (isCooldownActive(until, now)) return true;
        HOST_COOLDOWN_UNTIL.remove(host);
        HOST_FAIL_STREAK.remove(host);
        return false;
    }

    private static void recordHostSuccess(String host) {
        if (host == null || host.isEmpty()) return;
        HOST_FAIL_STREAK.remove(host);
        HOST_COOLDOWN_UNTIL.remove(host);
    }

    private static void recordHostFailure(String host) {
        if (host == null || host.isEmpty()) return;
        if (HOST_FAIL_STREAK.size() > 64) HOST_FAIL_STREAK.clear();
        if (HOST_COOLDOWN_UNTIL.size() > 64) HOST_COOLDOWN_UNTIL.clear();
        Integer prev = HOST_FAIL_STREAK.get(host);
        int next = (prev == null ? 0 : prev) + 1;
        HOST_FAIL_STREAK.put(host, next);
        if (shouldTripHostCooldown(next)) {
            HOST_COOLDOWN_UNTIL.put(host, System.currentTimeMillis() + HOST_COOLDOWN_MS);
        }
    }

    private static boolean isCancellationError(Throwable err) {
        if (Thread.currentThread().isInterrupted()) return true;
        if (err == null) return false;
        String msg = err.getMessage();
        if (msg == null) return false;
        String lower = msg.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("canceled") || lower.contains("cancelled");
    }

    static HttpResult getBytesWithStatus(
            String url, Map<String, String> headers, int connectMs, int readMs, int maxBytes) {
        if (url == null || url.trim().isEmpty()) return new HttpResult(0, null);
        if (Thread.currentThread().isInterrupted()) return new HttpResult(0, null);
        if (com.poixtig.kino.core.KinoNetworkDns.isPlaybackActive()) {
            return new HttpResult(0, null);
        }
        String host = extractHostLower(url);
        if (isHostCoolingDown(host)) {
            return new HttpResult(0, null);
        }
        Call call = null;
        try {
            Request.Builder rb = new Request.Builder().url(url.trim());
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    String k = e.getKey();
                    String v = e.getValue();
                    if (k != null && !k.isEmpty() && v != null) {
                        rb.header(k, v);
                    }
                }
            }
            int callMs = Math.max(connectMs + readMs + 400, Math.max(connectMs, readMs) + 600);
            call = withTimeouts(connectMs, readMs, callMs).newCall(rb.build());
            try (Response resp = call.execute()) {
                int code = resp.code();
                if (!resp.isSuccessful()) return new HttpResult(code, null);
                ResponseBody body = resp.body();
                if (body == null) return new HttpResult(code, null);
                long contentLen = body.contentLength();
                if (maxBytes > 0 && contentLen > maxBytes) return new HttpResult(code, null);
                try (InputStream in = body.byteStream();
                        ByteArrayOutputStream out =
                                new ByteArrayOutputStream(
                                        contentLen > 0 && contentLen < 512 * 1024
                                                ? (int) contentLen
                                                : 16384)) {
                    byte[] buf = new byte[16384];
                    int n;
                    int total = 0;
                    while ((n = in.read(buf)) != -1) {
                        if (Thread.currentThread().isInterrupted()) return new HttpResult(0, null);
                        total += n;
                        if (maxBytes > 0 && total > maxBytes) return new HttpResult(code, null);
                        out.write(buf, 0, n);
                    }
                    recordHostSuccess(host);
                    return new HttpResult(code, out.toByteArray());
                }
            }
        } catch (Throwable err) {
            if (call != null) {
                try {
                    call.cancel();
                } catch (Throwable ignored2) {
                }
            }
            if (!isCancellationError(err)) {
                recordHostFailure(host);
                logArtworkFailure(url, err);
            }
            return new HttpResult(-1, null);
        }
    }

    static byte[] getBytes(
            String url, Map<String, String> headers, int connectMs, int readMs, int maxBytes) {
        HttpResult res = getBytesWithStatus(url, headers, connectMs, readMs, maxBytes);
        return res != null && res.code >= 200 && res.code < 300 ? res.bytes : null;
    }

    private static final java.util.concurrent.ConcurrentHashMap<String, Long> LAST_FAIL_LOG_MS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static void logArtworkFailure(String url, Throwable err) {
        if (url == null || err == null) return;
        try {
            String host = new java.net.URL(url.trim()).getHost();
            if (host == null || host.isEmpty()) host = "unknown";
            long now = System.currentTimeMillis();
            Long prev = LAST_FAIL_LOG_MS.get(host);
            if (prev != null && now - prev < 30_000L) return;
            if (LAST_FAIL_LOG_MS.size() > 64) LAST_FAIL_LOG_MS.clear();
            LAST_FAIL_LOG_MS.put(host, now);
            String msg = err.getMessage();
            AppLog.w(
                    "ArtworkHttp",
                    "fetch failed host="
                            + host
                            + " err="
                            + err.getClass().getSimpleName()
                            + (msg != null && !msg.isEmpty() ? (": " + msg) : ""),
                    null);
        } catch (Throwable ignored) {
        }
    }

    static String getText(
            String url, Map<String, String> headers, int connectMs, int readMs, int maxBytes) {
        byte[] bytes = getBytes(url, headers, connectMs, readMs, maxBytes);
        if (bytes == null || bytes.length == 0) return null;
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
