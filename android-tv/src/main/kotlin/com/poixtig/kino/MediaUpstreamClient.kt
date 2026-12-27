// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

/**
 * Upstream HTTP request execution, provider-aware User-Agent/Referer defaulting, and bounded
 * redirect TTL caching (with cross-origin Cookie stripping) extracted from [MediaDiskCache].
 */
internal object MediaUpstreamClient {
    private const val MAX_REDIRECT_CACHE = 64
    private const val REDIRECT_CACHE_TTL_MS = 180_000L
    private const val QUARK_DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "quark-cloud-drive/2.5.20 Chrome/100.0.4896.160 Electron/18.3.5.4-b478491100 " +
            "Safari/537.36 Channel/pckk_other_ch"
    private const val BAIDU_DEFAULT_UA = "netdisk;P2SP;3.0.10.22"
    private const val CHROME_DEFAULT_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/124.0.0.0 Safari/537.36"

    private class CachedRedirect(
        val targetUrl: String,
        val crossOrigin: Boolean,
        val expiresAtMs: Long,
    )

    private val REDIRECT_CACHE = ConcurrentHashMap<String, CachedRedirect>()

    @JvmField
    @Volatile
    var lastGlobalTtfbMs: Long = 0L

    @JvmField
    @Volatile
    var lastGlobalHost: String = ""

    private const val HEALTHY_FULL_LOG_INTERVAL_MS = 60_000L
    private val lastHealthyFullLogByHost = ConcurrentHashMap<String, Long>()

    @JvmStatic
    fun clearRedirectCache() {
        REDIRECT_CACHE.clear()
    }

    @JvmStatic
    fun defaultUserAgentForUrl(url: String?, headers: Map<String, String>?): String {
        var isQuark = MediaDiskCache.Session.matchHost(url, "quark.cn")
        var isUc = MediaDiskCache.Session.matchHost(url, "uc.cn")
        var isBaidu =
            MediaDiskCache.Session.matchHost(url, "baidupcs.com") ||
                MediaDiskCache.Session.matchHost(url, "pcs.baidu.com")
        if (!isQuark && !isUc && !isBaidu && headers != null) {
            for ((key, value) in headers.entries) {
                if (key.equals("Referer", ignoreCase = true) ||
                    key.equals("Origin", ignoreCase = true)
                ) {
                    isQuark = isQuark || MediaDiskCache.Session.matchHost(value, "quark.cn")
                    isUc = isUc || MediaDiskCache.Session.matchHost(value, "uc.cn")
                    isBaidu =
                        isBaidu ||
                            MediaDiskCache.Session.matchHost(value, "baidupcs.com") ||
                            MediaDiskCache.Session.matchHost(value, "pcs.baidu.com")
                }
            }
        }
        if (isBaidu) return BAIDU_DEFAULT_UA
        if (isQuark) return QUARK_DEFAULT_UA
        if (isUc) return TvUcTvOpenApi.TV_UA
        return CHROME_DEFAULT_UA
    }

    @JvmStatic
    @Throws(IOException::class)
    fun openUpstreamCallWithClient(
        client: OkHttpClient,
        url: String,
        headers: Map<String, String>?,
        rangeHeader: String?,
    ): MediaDiskCache.UpstreamCall {
        if (!Cms.isHttp(url)) {
            throw IOException("不支持的媒体地址")
        }
        RequestScope.checkCurrent()
        val nowMs = System.currentTimeMillis()
        val cached = REDIRECT_CACHE[url]
        var usedCachedRedirect = false
        var effectiveUrl = url
        var stripCookie = false
        if (cached != null) {
            if (cached.expiresAtMs > nowMs) {
                effectiveUrl = cached.targetUrl
                stripCookie = cached.crossOrigin
                usedCachedRedirect = true
            } else {
                REDIRECT_CACHE.remove(url, cached)
            }
        }
        var result =
            executeUpstreamRequest(client, url, effectiveUrl, headers, rangeHeader, stripCookie)
        var code = result.response.code
        if (usedCachedRedirect && (code == 400 || code == 401 || code == 403 || code == 404 || code == 410)) {
            REDIRECT_CACHE.remove(url)
            result.close()
            result = executeUpstreamRequest(client, url, url, headers, rangeHeader, false)
            code = result.response.code
        }
        if (code == 200 || code == 206) {
            val finalUrl = result.response.request.url.toString()
            if (finalUrl != url && Cms.isHttp(finalUrl)) {
                val ttlMs =
                    minOf(
                        REDIRECT_CACHE_TTL_MS,
                        com.poixtig.kino.core.NetdiskResolveCache.computeUrlTtlMs(finalUrl, nowMs),
                    )
                if (ttlMs > 0L) {
                    if (REDIRECT_CACHE.size >= MAX_REDIRECT_CACHE) {
                        for ((k, v) in REDIRECT_CACHE.entries) {
                            if (nowMs >= v.expiresAtMs) {
                                REDIRECT_CACHE.remove(k, v)
                            }
                        }
                        while (REDIRECT_CACHE.size >= MAX_REDIRECT_CACHE) {
                            var oldestKey: String? = null
                            var oldestExp = Long.MAX_VALUE
                            for ((k, v) in REDIRECT_CACHE.entries) {
                                if (v.expiresAtMs < oldestExp) {
                                    oldestExp = v.expiresAtMs
                                    oldestKey = k
                                }
                            }
                            if (oldestKey == null) break
                            REDIRECT_CACHE.remove(oldestKey)
                        }
                    }
                    val crossOrigin = !MediaCacheDiskStore.sameHostIgnoreCase(url, finalUrl)
                    REDIRECT_CACHE[url] = CachedRedirect(finalUrl, crossOrigin, nowMs + ttlMs)
                }
            }
        }
        return result
    }

    @Throws(IOException::class)
    private fun executeUpstreamRequest(
        client: OkHttpClient,
        originUrl: String,
        targetUrl: String,
        headers: Map<String, String>?,
        rangeHeader: String?,
        stripCrossOriginCookie: Boolean,
    ): MediaDiskCache.UpstreamCall {
        val rb = Request.Builder().url(targetUrl)
        var hasUa = false
        var hasReferer = false
        if (headers != null) {
            for ((k, v) in headers.entries) {
                if (k == null ||
                    v == null ||
                    k.equals("Host", ignoreCase = true) ||
                    k.equals("Range", ignoreCase = true) ||
                    k.equals("Accept-Encoding", ignoreCase = true)
                ) {
                    continue
                }
                if (stripCrossOriginCookie && (
                        k.equals("Cookie", ignoreCase = true) ||
                            k.equals("Cookie2", ignoreCase = true) ||
                            k.equals("Authorization", ignoreCase = true) ||
                            k.equals("Proxy-Authorization", ignoreCase = true) ||
                            k.equals("X-Emby-Token", ignoreCase = true) ||
                            k.equals("X-Api-Key", ignoreCase = true) ||
                            k.equals("X-Plex-Token", ignoreCase = true)
                        )
                ) {
                    continue
                }
                if (k.equals("User-Agent", ignoreCase = true)) hasUa = true
                if (k.equals("Referer", ignoreCase = true)) hasReferer = true
                rb.header(k, v)
            }
        }
        if (!hasUa) {
            rb.header("User-Agent", defaultUserAgentForUrl(originUrl, headers))
        }
        if (!hasReferer && MediaDiskCache.Session.matchHost(originUrl, "quark.cn")) {
            rb.header("Referer", "https://pan.quark.cn/")
        } else if (!hasReferer && MediaDiskCache.Session.matchHost(originUrl, "uc.cn")) {
            rb.header("Referer", "https://drive.uc.cn/")
        }
        rb.header("Accept-Encoding", "identity")
        if (!rangeHeader.isNullOrEmpty()) {
            rb.header("Range", rangeHeader)
        }
        val call = client.newCall(rb.build())
        val cancelHook = Runnable { call.cancel() }
        RequestScope.onCancel(cancelHook)
        val t0 = System.nanoTime()
        try {
            val resp = call.execute()
            val ttfbMs = (System.nanoTime() - t0) / 1_000_000L
            lastGlobalTtfbMs = ttfbMs
            try {
                val h = resp.request.url.host
                if (h.isNotEmpty()) lastGlobalHost = h
            } catch (_: Throwable) {
            }
            val code = resp.code
            var host = ""
            try {
                host = resp.request.url.host
            } catch (_: Throwable) {
            }
            val isHealthyFull = code in 200..299 && ttfbMs < 600L && rangeHeader == null
            val shouldLog =
                if (isHealthyFull) {
                    val nowMs = System.currentTimeMillis()
                    val prev = lastHealthyFullLogByHost[host] ?: 0L
                    if (nowMs - prev >= HEALTHY_FULL_LOG_INTERVAL_MS) {
                        lastHealthyFullLogByHost[host] = nowMs
                        if (lastHealthyFullLogByHost.size > 64) {
                            lastHealthyFullLogByHost.clear()
                            lastHealthyFullLogByHost[host] = nowMs
                        }
                        true
                    } else {
                        false
                    }
                } else {
                    code >= 400 || ttfbMs >= 600L || rangeHeader?.startsWith("bytes=0-") == true
                }
            if (shouldLog) {
                AppLog.i(
                    "UpstreamHttp",
                    "HTTP $code host=$host ttfb=${ttfbMs}ms range=${rangeHeader ?: "full"}",
                )
            }
            return MediaDiskCache.UpstreamCall(call, resp, cancelHook)
        } catch (err: IOException) {
            val failMs = (System.nanoTime() - t0) / 1_000_000L
            var host = ""
            try {
                host = URI(targetUrl).host ?: ""
            } catch (_: Throwable) {
            }
            AppLog.w("UpstreamHttp", "FAIL host=$host after=${failMs}ms", err)
            RequestScope.offCancel(cancelHook)
            throw err
        } catch (err: Throwable) {
            RequestScope.offCancel(cancelHook)
            throw err
        }
    }

    @JvmStatic
    fun parseOkHttpContentLength(resp: Response): Long {
        val header = resp.header("Content-Length")
        if (header != null) {
            try {
                return header.trim().toLong()
            } catch (_: NumberFormatException) {
            }
        }
        val body = resp.body
        return body?.contentLength() ?: -1L
    }
}
