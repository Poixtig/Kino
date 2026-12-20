package com.pilipala.marcomovie;

import android.os.Build;
import java.util.Map;
import org.json.JSONException;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;
import org.json.JSONObject;

/**
 * TMDB DoH IP-override connection pool, bad-IP cooldown tracking, bounded OkHttp/HttpURLConnection
 * JSON &amp; image fetching, and connectivity probe extracted from {@link TvTmdbArtworkClient}.
 */
final class TvTmdbHttpSupport {

    private TvTmdbHttpSupport() {}

    private static String badIpKey(String host, InetAddress ip) {
        return (host == null ? "" : host.toLowerCase(Locale.ROOT))
                + "|"
                + (ip == null ? "sys" : ip.getHostAddress());
    }

    private static boolean isBadIp(String host, InetAddress ip, long now) {
        if (host == null || ip == null) return false;
        Long until = TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.get(badIpKey(host, ip));
        if (until == null) return false;
        if (until.longValue() > now) return true;
        TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.remove(badIpKey(host, ip), until);
        return false;
    }

    static void markHostIpFailed(String host, InetAddress ip) {
        if (host == null || host.isEmpty() || ip == null) return;
        String lower = host.toLowerCase(Locale.ROOT);
        TvTmdbArtworkClient.GOOD_HOST_IP.remove(lower, ip);
        if (TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.size() > 128) TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.clear();
        TvTmdbArtworkClient.BAD_HOST_IP_UNTIL.put(
                badIpKey(lower, ip), Long.valueOf(System.currentTimeMillis() + TvTmdbArtworkClient.BAD_IP_TTL_MS));
    }

    static void markLastHostIpFailed(String host) {
        if (host == null || host.isEmpty()) return;
        InetAddress last = TvTmdbArtworkClient.LAST_HOST_IP.get(host.toLowerCase(Locale.ROOT));
        if (last != null) {
            markHostIpFailed(host, last);
        }
    }

    private static List<InetAddress> resolveCandidateIps(String host, boolean useDoh) {
        List<InetAddress> out = new ArrayList<>();
        if (!useDoh || host == null || host.isEmpty()) {
            out.add(null);
            return out;
        }
        String lower = host.toLowerCase(Locale.ROOT);
        long now = System.currentTimeMillis();
        Set<String> seen = new LinkedHashSet<>();
        InetAddress good = TvTmdbArtworkClient.GOOD_HOST_IP.get(lower);
        if (good != null && !isBadIp(lower, good, now)) {
            if (seen.add(good.getHostAddress())) {
                out.add(good);
            }
        }
        List<InetAddress> resolved = Cms.resolveViaDoh(host);
        if (resolved != null) {
            for (InetAddress ip : resolved) {
                if (ip == null || isBadIp(lower, ip, now)) continue;
                if (seen.add(ip.getHostAddress())) {
                    out.add(ip);
                    if (out.size() >= 3) break;
                }
            }
        }
        // Always include system DNS fallback last (supports router/LAN proxy DNS).
        out.add(null);
        return out;
    }

    /**
     * Opens an HTTP/HTTPS connection with built-in DoH resolution (delegated to {@link
     * Cms#resolveViaDoh(String)}) and API 23 ISRG Root X1 trust support. Never embeds literal DNS
     * resolver IPs.
     */
    static HttpURLConnection openDohConnection(
            URL url, boolean preferDohFirst, int connectMs, int readMs) throws IOException {
        Cms.ensureApi23RootTrust();
        String host = url.getHost();
        InetAddress overrideIp = null;
        if (preferDohFirst && host != null && !host.isEmpty()) {
            String lower = host.toLowerCase(Locale.ROOT);
            long now = System.currentTimeMillis();
            InetAddress good = TvTmdbArtworkClient.GOOD_HOST_IP.get(lower);
            if (good != null && !isBadIp(lower, good, now)) {
                overrideIp = good;
            } else {
                List<InetAddress> resolved = Cms.resolveViaDoh(host);
                if (resolved != null) {
                    for (InetAddress ip : resolved) {
                        if (ip != null && !isBadIp(lower, ip, now)) {
                            overrideIp = ip;
                            break;
                        }
                    }
                    if (overrideIp == null && !resolved.isEmpty()) {
                        overrideIp = resolved.get(0);
                    }
                }
            }
            if (overrideIp != null) {
                TvTmdbArtworkClient.LAST_HOST_IP.put(lower, overrideIp);
            }
        }
        HttpURLConnection conn = openConnectionWithIpOverride(url, overrideIp);
        conn.setConnectTimeout(connectMs);
        conn.setReadTimeout(readMs);
        return conn;
    }

    private static HttpURLConnection openConnectionWithIpOverride(URL url, InetAddress overrideIp)
            throws IOException {
        if (overrideIp == null) {
            return ProxyAddress.openHttpConnection(url);
        }
        final String originalHost = url.getHost();
        int port = url.getPort();
        String ipLiteral =
                overrideIp instanceof Inet6Address
                        ? "[" + overrideIp.getHostAddress() + "]"
                        : overrideIp.getHostAddress();
        String hostHeader =
                port >= 0 && port != url.getDefaultPort()
                        ? originalHost + ":" + port
                        : originalHost;
        if ("https".equalsIgnoreCase(url.getProtocol())) {
            URL rewritten = new URL("https", ipLiteral, port, url.getFile());
            HttpsURLConnection https =
                    (HttpsURLConnection) ProxyAddress.openHttpConnection(rewritten);
            SSLSocketFactory baseFactory = HttpsURLConnection.getDefaultSSLSocketFactory();
            if (Build.VERSION.SDK_INT < 24) {
                SSLSocketFactory compat = Cms.buildCompositeIsrgSocketFactory();
                if (compat != null) baseFactory = compat;
            }
            https.setSSLSocketFactory(new Cms.SniOverrideSocketFactory(baseFactory, originalHost));
            https.setHostnameVerifier(
                    (h, session) ->
                            HttpsURLConnection.getDefaultHostnameVerifier()
                                    .verify(originalHost, session));
            https.setRequestProperty("Host", hostHeader);
            return https;
        }
        URL rewritten = new URL("http", ipLiteral, port, url.getFile());
        HttpURLConnection http = ProxyAddress.openHttpConnection(rewritten);
        http.setRequestProperty("Host", hostHeader);
        return http;
    }

    static boolean shouldUseDohForHost(String host) {
        if (host == null || host.isEmpty()) return false;
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.equals("api.themoviedb.org")
                || lower.equals("image.tmdb.org")
                || lower.endsWith(".themoviedb.org")
                || lower.endsWith(".tmdb.org");
    }

    /** Relative paths are produced by the TV episode metadata resolver, never by a source. */
    static JSONObject requestEpisodeMetadata(Context ctx, String relativePath, String language)
            throws Exception {
        String key = TvTmdbArtworkClient.getApiKey(ctx);
        if (key.length() < 16) return null;
        boolean bearer = TvTmdbArtworkClient.isBearerToken(key);
        String address =
                TvTmdbArtworkClient.getApiBaseUrl(ctx)
                        + "/3"
                        + relativePath
                        + (relativePath.contains("?") ? "&" : "?")
                        + "language="
                        + ("en-US".equals(language) ? "en-US" : "zh-CN")
                        + (bearer ? "" : "&api_key=" + URLEncoder.encode(key, "UTF-8"));
        TvTmdbArtworkClient.ApiJsonResponse response = httpGetApiJsonDetailed(address, bearer ? key : "", 2200, 2800);
        if (response.isDefinitiveNotFound()) return new JSONObject();
        return response.isSuccessJson() ? new JSONObject(response.body) : null;
    }

    static String httpGetApiJson(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        TvTmdbArtworkClient.ApiJsonResponse res = httpGetApiJsonDetailed(urlStr, bearerToken, connectMs, readMs);
        return res.isSuccessJson() ? res.body : null;
    }

    static TvTmdbArtworkClient.ApiJsonResponse httpGetApiJsonDetailed(
            String urlStr, String bearerToken, int connectMs, int readMs) {
        final RequestScope callerScope = RequestScope.current();
        if (TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
            return new TvTmdbArtworkClient.ApiJsonResponse(0, null, true, true);
        }
        URL u;
        try {
            u = new URL(urlStr);
        } catch (Exception e) {
            TvTmdbArtworkClient.lastProbeError = "bad_url:" + e.getMessage();
            return new TvTmdbArtworkClient.ApiJsonResponse(0, null, true, false);
        }
        // Use OkHttp3 with custom DoH Dns so the real hostname stays in the URL (preserving exact
        // TLS SNI on Android 9+ where HttpsURLConnection strips SNI for IP-literal URLs!).
        okhttp3.Call activeCall = null;
        Runnable cancelHook = null;
        try {
            okhttp3.OkHttpClient client =
                    TvTmdbArtworkClient.getTmdbOkHttpClient()
                            .newBuilder()
                            .connectTimeout(connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                            .build();
            okhttp3.Request.Builder rb =
                    new okhttp3.Request.Builder()
                            .url(u)
                            .header("Accept", "application/json")
                            .header("User-Agent", Cms.USER_AGENT);
            if (bearerToken != null && !bearerToken.isEmpty()) {
                rb.header("Authorization", "Bearer " + bearerToken);
            }
            activeCall = client.newCall(rb.build());
            final okhttp3.Call callRef = activeCall;
            cancelHook = callRef::cancel;
            RequestScope.onCancel(cancelHook);
            final java.util.concurrent.CountDownLatch latch =
                    new java.util.concurrent.CountDownLatch(1);
            final java.util.concurrent.atomic.AtomicReference<okhttp3.Response> respRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            final java.util.concurrent.atomic.AtomicReference<IOException> errRef =
                    new java.util.concurrent.atomic.AtomicReference<>();
            callRef.enqueue(
                    new okhttp3.Callback() {
                        @Override
                        public void onFailure(okhttp3.Call c, IOException e) {
                            errRef.set(e);
                            latch.countDown();
                        }

                        @Override
                        public void onResponse(okhttp3.Call c, okhttp3.Response r) {
                            respRef.set(r);
                            latch.countDown();
                        }
                    });
            try {
                latch.await();
            } catch (InterruptedException ie) {
                callRef.cancel();
                Thread.currentThread().interrupt();
                return new TvTmdbArtworkClient.ApiJsonResponse(0, null, true, true);
            }
            IOException err = errRef.get();
            if (err != null) {
                throw err;
            }
            try (okhttp3.Response resp = respRef.get()) {
                if (resp == null) {
                    return new TvTmdbArtworkClient.ApiJsonResponse(0, null, true, TvTmdbArtworkClient.isCallerCancelled(callerScope));
                }
                int code = resp.code();
                if (TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, true);
                }
                if (code == 404) {
                    TvTmdbArtworkClient.lastProbeError = "http_404";
                    return new TvTmdbArtworkClient.ApiJsonResponse(404, null, false, false);
                }
                if (code < 200 || code >= 300) {
                    TvTmdbArtworkClient.lastProbeError = "http_" + code;
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false);
                }
                okhttp3.ResponseBody rbBody = resp.body();
                if (rbBody == null) {
                    TvTmdbArtworkClient.lastProbeError = "empty_body";
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false);
                }
                if (rbBody.contentLength() > 2L * 1024 * 1024
                        || rbBody.source().request(2L * 1024 * 1024 + 1)) {
                    TvTmdbArtworkClient.lastProbeError = "body_too_large";
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false);
                }
                byte[] bytes = rbBody.bytes();
                String body = new String(bytes, StandardCharsets.UTF_8);
                String trimmed = body.trim();
                if (!trimmed.startsWith("{")) {
                    TvTmdbArtworkClient.lastProbeError = "non_json_body";
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false);
                }
                try {
                    new JSONObject(trimmed);
                } catch (JSONException ignored) {
                    TvTmdbArtworkClient.lastProbeError = "invalid_json";
                    return new TvTmdbArtworkClient.ApiJsonResponse(code, null, true, false);
                }
                TvTmdbArtworkClient.lastProbeError = "";
                return new TvTmdbArtworkClient.ApiJsonResponse(code, body, false, false);
            }
        } catch (Exception e) {
            boolean wasInterrupted =
                    TvTmdbArtworkClient.isCallerCancelled(callerScope)
                            || (e instanceof java.io.InterruptedIOException
                                    && !(e instanceof java.net.SocketTimeoutException));
            TvTmdbArtworkClient.lastProbeError = e.getClass().getSimpleName() + ":" + e.getMessage();
            return new TvTmdbArtworkClient.ApiJsonResponse(0, null, true, wasInterrupted);
        } finally {
            if (cancelHook != null) {
                RequestScope.offCancel(cancelHook);
            }
            if (activeCall != null && TvTmdbArtworkClient.isCallerCancelled(callerScope)) {
                activeCall.cancel();
            }
        }
    }

    static byte[] fetchImageBytes(Context ctx, String rawUrl, int connectMs, int readMs) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return null;
        String currentUrl = TvTmdbArtworkClient.rewriteImageUrl(ctx, rawUrl);
        if (currentUrl.startsWith("//")) currentUrl = "https:" + currentUrl;
        try {
            URL u = new URL(currentUrl);
            if (shouldUseDohForHost(u.getHost())) {
                okhttp3.OkHttpClient client =
                        TvTmdbArtworkClient.getTmdbOkHttpClient()
                                .newBuilder()
                                .connectTimeout(
                                        connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .readTimeout(readMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                                .build();
                okhttp3.Request req =
                        new okhttp3.Request.Builder()
                                .url(u)
                                .header("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8")
                                .header("User-Agent", Cms.USER_AGENT)
                                .build();
                try (okhttp3.Response resp = client.newCall(req).execute()) {
                    okhttp3.ResponseBody rb = resp.body();
                    if (!resp.isSuccessful() || rb == null) return null;
                    final int maxImageBytes = 8 * 1024 * 1024;
                    if (rb.contentLength() > maxImageBytes) return null;
                    byte[] data = readBoundedBytes(rb.byteStream(), maxImageBytes);
                    return (data != null && data.length > 0) ? data : null;
                }
            }
        } catch (Exception ignored) {
            return null;
        }
        // Non-TMDB URLs (e.g. Emby / local server): use standard HttpURLConnection with headers
        for (int hop = 0; hop < 4; hop++) {
            HttpURLConnection conn = null;
            try {
                URL u = new URL(currentUrl);
                conn = ProxyAddress.openHttpConnection(u);
                conn.setConnectTimeout(connectMs);
                conn.setReadTimeout(readMs);
                RequestScope.attach(conn);
                conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,*/*;q=0.8");
                conn.setRequestProperty("User-Agent", Cms.USER_AGENT);
                Map<String, String> embyHeaders =
                        ImageLoader.resolveEmbyImageHeaders(ctx, currentUrl);
                for (Map.Entry<String, String> h : embyHeaders.entrySet()) {
                    conn.setRequestProperty(h.getKey(), h.getValue());
                }
                ImageLoader.applyArtworkHeaders(conn, currentUrl, embyHeaders);
                int code = conn.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.trim().isEmpty()) return null;
                    currentUrl = new URL(u, loc.trim()).toString();
                    continue;
                }
                if (code < 200 || code >= 300) return null;
                try (InputStream in = conn.getInputStream()) {
                    return readBoundedBytes(in, 8 * 1024 * 1024);
                }
            } catch (Exception ignored) {
                return null;
            } finally {
                if (conn != null) {
                    RequestScope.detach(conn);
                    conn.disconnect();
                }
            }
        }
        return null;
    }

    static boolean testConnectivity(String apiKey, String apiProxy) {
        String k = apiKey == null ? "" : apiKey.trim();
        if (k.isEmpty()) return false;
        String ap = TvTmdbArtworkClient.normalizeProxyBase(apiProxy);
        String base = ap.isEmpty() ? TvTmdbArtworkClient.DEFAULT_API_BASE : ap;
        boolean bearer = TvTmdbArtworkClient.isBearerToken(k);
        String probeUrl =
                base + "/3/configuration" + (bearer ? "" : "?api_key=" + safeUrlEncode(k));
        String res = httpGetApiJson(probeUrl, bearer ? k : "", 2800, 3200);
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url");
    }


    private static byte[] readBoundedBytes(InputStream in, int maxBytes) throws IOException {
        if (in == null || maxBytes <= 0) return null;
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > maxBytes) return null;
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    static String safeUrlEncode(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception ignored) {
            return "";
        }
    }
}
