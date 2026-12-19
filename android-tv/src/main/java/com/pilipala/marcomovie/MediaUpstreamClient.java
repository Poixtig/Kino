// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Upstream HTTP request execution, provider-aware User-Agent/Referer defaulting, and bounded
 * redirect TTL caching (with cross-origin Cookie stripping) extracted from {@link MediaDiskCache}.
 */
final class MediaUpstreamClient {
    private static final int MAX_REDIRECT_CACHE = 64;
    private static final long REDIRECT_CACHE_TTL_MS = 180_000L;
    private static final String QUARK_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 "
                    + "Safari/537.36 Channel/pckk_other_ch";
    private static final String BAIDU_DEFAULT_UA = "netdisk;P2SP;3.0.10.22";
    private static final String CHROME_DEFAULT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/124.0.0.0 Safari/537.36";

    private static final class CachedRedirect {
        final String targetUrl;
        final boolean crossOrigin;
        final long expiresAtMs;

        CachedRedirect(String targetUrl, boolean crossOrigin, long expiresAtMs) {
            this.targetUrl = targetUrl;
            this.crossOrigin = crossOrigin;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final ConcurrentHashMap<String, CachedRedirect> REDIRECT_CACHE =
            new ConcurrentHashMap<>();
    static volatile long lastGlobalTtfbMs = 0L;
    static volatile String lastGlobalHost = "";

    private MediaUpstreamClient() {}

    static void clearRedirectCache() {
        REDIRECT_CACHE.clear();
    }

    static String defaultUserAgentForUrl(String url, Map<String, String> headers) {
        boolean isQuark = MediaDiskCache.Session.matchHost(url, "quark.cn");
        boolean isUc = MediaDiskCache.Session.matchHost(url, "uc.cn");
        boolean isBaidu =
                MediaDiskCache.Session.matchHost(url, "baidupcs.com")
                        || MediaDiskCache.Session.matchHost(url, "pcs.baidu.com");
        if (!isQuark && !isUc && !isBaidu && headers != null) {
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if ("Referer".equalsIgnoreCase(e.getKey())
                        || "Origin".equalsIgnoreCase(e.getKey())) {
                    isQuark |= MediaDiskCache.Session.matchHost(e.getValue(), "quark.cn");
                    isUc |= MediaDiskCache.Session.matchHost(e.getValue(), "uc.cn");
                    isBaidu |=
                            MediaDiskCache.Session.matchHost(e.getValue(), "baidupcs.com")
                                    || MediaDiskCache.Session.matchHost(
                                            e.getValue(), "pcs.baidu.com");
                }
            }
        }
        if (isBaidu) return BAIDU_DEFAULT_UA;
        if (isQuark) return QUARK_DEFAULT_UA;
        if (isUc) return TvUcTvOpenApi.TV_UA;
        return CHROME_DEFAULT_UA;
    }

    static MediaDiskCache.UpstreamCall openUpstreamCallWithClient(
            OkHttpClient client, String url, Map<String, String> headers, String rangeHeader)
            throws IOException {
        if (!Cms.isHttp(url)) {
            throw new IOException("不支持的媒体地址");
        }
        RequestScope.checkCurrent();
        long nowMs = System.currentTimeMillis();
        CachedRedirect cached = REDIRECT_CACHE.get(url);
        boolean usedCachedRedirect = false;
        String effectiveUrl = url;
        boolean stripCookie = false;
        if (cached != null) {
            if (cached.expiresAtMs > nowMs) {
                effectiveUrl = cached.targetUrl;
                stripCookie = cached.crossOrigin;
                usedCachedRedirect = true;
            } else {
                REDIRECT_CACHE.remove(url, cached);
            }
        }
        MediaDiskCache.UpstreamCall result =
                executeUpstreamRequest(
                        client, url, effectiveUrl, headers, rangeHeader, stripCookie);
        int code = result.response.code();
        if (usedCachedRedirect && (code == 401 || code == 403 || code == 404 || code == 410)) {
            REDIRECT_CACHE.remove(url);
            result.close();
            result = executeUpstreamRequest(client, url, url, headers, rangeHeader, false);
            code = result.response.code();
        }
        if (code == 200 || code == 206) {
            String finalUrl = result.response.request().url().toString();
            if (finalUrl != null && !finalUrl.equals(url) && Cms.isHttp(finalUrl)) {
                if (REDIRECT_CACHE.size() >= MAX_REDIRECT_CACHE) {
                    for (Map.Entry<String, CachedRedirect> e : REDIRECT_CACHE.entrySet()) {
                        if (nowMs >= e.getValue().expiresAtMs) {
                            REDIRECT_CACHE.remove(e.getKey(), e.getValue());
                        }
                    }
                    while (REDIRECT_CACHE.size() >= MAX_REDIRECT_CACHE) {
                        String oldestKey = null;
                        long oldestExp = Long.MAX_VALUE;
                        for (Map.Entry<String, CachedRedirect> e : REDIRECT_CACHE.entrySet()) {
                            if (e.getValue().expiresAtMs < oldestExp) {
                                oldestExp = e.getValue().expiresAtMs;
                                oldestKey = e.getKey();
                            }
                        }
                        if (oldestKey == null) break;
                        REDIRECT_CACHE.remove(oldestKey);
                    }
                }
                boolean crossOrigin = !MediaCacheDiskStore.sameHostIgnoreCase(url, finalUrl);
                long ttlMs =
                        Math.min(
                                REDIRECT_CACHE_TTL_MS,
                                com.poixtig.kino.core.NetdiskResolveCache.computeUrlTtlMs(
                                        finalUrl, nowMs));
                REDIRECT_CACHE.put(
                        url, new CachedRedirect(finalUrl, crossOrigin, nowMs + ttlMs));
            }
        }
        return result;
    }

    private static MediaDiskCache.UpstreamCall executeUpstreamRequest(
            OkHttpClient client,
            String originUrl,
            String targetUrl,
            Map<String, String> headers,
            String rangeHeader,
            boolean stripCrossOriginCookie)
            throws IOException {
        Request.Builder rb = new Request.Builder().url(targetUrl);
        boolean hasUa = false;
        boolean hasReferer = false;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String k = entry.getKey();
                String v = entry.getValue();
                if (k == null
                        || v == null
                        || k.equalsIgnoreCase("Host")
                        || k.equalsIgnoreCase("Range")
                        || k.equalsIgnoreCase("Accept-Encoding")) {
                    continue;
                }
                if (stripCrossOriginCookie && k.equalsIgnoreCase("Cookie")) {
                    continue;
                }
                if (k.equalsIgnoreCase("User-Agent")) hasUa = true;
                if (k.equalsIgnoreCase("Referer")) hasReferer = true;
                rb.header(k, v);
            }
        }
        if (!hasUa) {
            rb.header("User-Agent", defaultUserAgentForUrl(originUrl, headers));
        }
        if (!hasReferer && MediaDiskCache.Session.matchHost(originUrl, "quark.cn")) {
            rb.header("Referer", "https://pan.quark.cn/");
        } else if (!hasReferer && MediaDiskCache.Session.matchHost(originUrl, "uc.cn")) {
            rb.header("Referer", "https://drive.uc.cn/");
        }
        rb.header("Accept-Encoding", "identity");
        if (rangeHeader != null && !rangeHeader.isEmpty()) {
            rb.header("Range", rangeHeader);
        }
        Call call = client.newCall(rb.build());
        Runnable cancelHook = call::cancel;
        RequestScope.onCancel(cancelHook);
        long t0 = System.nanoTime();
        try {
            Response resp = call.execute();
            long ttfbMs = (System.nanoTime() - t0) / 1_000_000L;
            lastGlobalTtfbMs = ttfbMs;
            try {
                String h = resp.request().url().host();
                if (h != null && !h.isEmpty()) lastGlobalHost = h;
            } catch (Throwable ignored) {
            }
            int code = resp.code();
            if (code >= 400
                    || ttfbMs >= 600L
                    || rangeHeader == null
                    || rangeHeader.startsWith("bytes=0-")) {
                String host = "";
                try {
                    host = resp.request().url().host();
                } catch (Throwable ignored) {
                }
                AppLog.i(
                        "UpstreamHttp",
                        "HTTP "
                                + code
                                + " host="
                                + host
                                + " ttfb="
                                + ttfbMs
                                + "ms range="
                                + (rangeHeader == null ? "full" : rangeHeader));
            }
            return new MediaDiskCache.UpstreamCall(call, resp, cancelHook);
        } catch (IOException err) {
            long failMs = (System.nanoTime() - t0) / 1_000_000L;
            String host = "";
            try {
                host = new URI(targetUrl).getHost();
            } catch (Throwable ignored) {
            }
            AppLog.w(
                    "UpstreamHttp",
                    "FAIL host=" + (host == null ? "" : host) + " after=" + failMs + "ms",
                    err);
            RequestScope.offCancel(cancelHook);
            throw err;
        }
    }

    static long parseOkHttpContentLength(Response resp) {
        String header = resp.header("Content-Length");
        if (header != null) {
            try {
                return Long.parseLong(header.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        ResponseBody body = resp.body();
        return body != null ? body.contentLength() : -1L;
    }
}
