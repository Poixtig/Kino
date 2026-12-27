// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.ByteArrayOutputStream
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import com.poixtig.kino.core.KinoHttpClient
import okhttp3.Call
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Shared HTTP/2 connection-pooled OkHttp3 transport for Android TV curated charts, backdrop stills,
 * ClearLogo assets, and poster thumbnails. Eliminates repeated TCP+TLS handshakes across Douban,
 * Bilibili, Bing, and CDN artwork requests.
 */
internal object TvArtworkHttp {
    const val HOST_COOLDOWN_THRESHOLD: Int = 3
    const val HOST_COOLDOWN_MS: Long = 120_000L
    const val HOST_COOLDOWN_MAX_MS: Long = 600_000L
    private const val PLAYBACK_SMALL_ARTWORK_MAX_BYTES: Int = 262_144
    private const val MAX_TRACKED_HOSTS: Int = 64
    private val playbackArtworkSlots = Semaphore(2)

    @Volatile
    private var sharedClient: OkHttpClient? = null
    private val timeoutClients = ConcurrentHashMap<String, OkHttpClient>()
    private const val MAX_TIMEOUT_CLIENTS = 16

    private val HOST_FAIL_STREAK = ConcurrentHashMap<String, Int>()
    private val HOST_COOLDOWN_UNTIL = ConcurrentHashMap<String, Long>()
    private val LAST_FAIL_LOG_MS = ConcurrentHashMap<String, Long>()

    internal class HttpResult(
        @JvmField val code: Int,
        @JvmField val bytes: ByteArray?,
    )

    @JvmStatic
    fun client(): OkHttpClient {
        val existing = sharedClient
        if (existing != null) return existing
        synchronized(this) {
            sharedClient?.let { return it }
            val dispatcher = Dispatcher(com.poixtig.kino.core.KinoArtworkRuntime.httpExecutor())
            dispatcher.maxRequests = 24
            dispatcher.maxRequestsPerHost = 8
            val created =
                KinoHttpClient.baseClient().newBuilder()
                    .dispatcher(dispatcher)
                    .connectTimeout(2500, TimeUnit.MILLISECONDS)
                    .readTimeout(6000, TimeUnit.MILLISECONDS)
                    .callTimeout(10000, TimeUnit.MILLISECONDS)
                    .followRedirects(true)
                    .followSslRedirects(true)
                    .retryOnConnectionFailure(true)
                    .build()
            sharedClient = created
            return created
        }
    }

    @JvmStatic
    fun withTimeouts(connectMs: Int, readMs: Int, callMs: Int): OkHttpClient {
        val cMs = maxOf(400, connectMs)
        val rMs = maxOf(500, readMs)
        val kMs = maxOf(800, callMs)
        val key = "$cMs:$rMs:$kMs"
        timeoutClients[key]?.let { return it }
        val built = client().newBuilder()
            .connectTimeout(cMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(rMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(kMs.toLong(), TimeUnit.MILLISECONDS)
            .build()
        if (timeoutClients.size >= MAX_TIMEOUT_CLIENTS) {
            val firstKey = timeoutClients.keys.firstOrNull()
            if (firstKey != null) timeoutClients.remove(firstKey)
        }
        return timeoutClients.putIfAbsent(key, built) ?: built
    }

    @JvmStatic
    fun canUsePooledClient(url: String?): Boolean {
        if (url == null) return false
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return false
        if (ProxyAddress.isSourceProxy(trimmed) || ProxyAddress.isInProcessMediaProxy(trimmed)) {
            return false
        }
        return try {
            val host = URL(trimmed).host
            if (host.isNullOrEmpty()) return false
            val lh = host.lowercase(Locale.ROOT)
            if (lh == "127.0.0.1" || lh == "localhost" || lh == "::1") {
                return false
            }
            !TvTmdbArtworkClient.shouldUseDohForHost(host)
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun shouldTripHostCooldown(streak: Int): Boolean = streak >= HOST_COOLDOWN_THRESHOLD

    @JvmStatic
    fun isCooldownActive(untilMs: Long, nowMs: Long): Boolean = untilMs > 0L && nowMs < untilMs

    private fun extractHostLower(url: String?): String {
        if (url == null) return ""
        return try {
            URL(url.trim()).host?.lowercase(Locale.ROOT) ?: ""
        } catch (_: Throwable) {
            ""
        }
    }

    private fun isHostCoolingDown(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        val until = HOST_COOLDOWN_UNTIL[host] ?: return false
        val now = System.currentTimeMillis()
        if (isCooldownActive(until, now)) return true
        HOST_COOLDOWN_UNTIL.remove(host)
        HOST_FAIL_STREAK.remove(host)
        return false
    }

    private fun recordHostSuccess(host: String?) {
        if (host.isNullOrEmpty()) return
        HOST_FAIL_STREAK.remove(host)
        HOST_COOLDOWN_UNTIL.remove(host)
    }

    private fun pruneHostTrackers(nowMs: Long) {
        if (HOST_COOLDOWN_UNTIL.size > MAX_TRACKED_HOSTS) {
            val expired = HOST_COOLDOWN_UNTIL.entries.filter { it.value <= nowMs }.map { it.key }
            for (k in expired) {
                HOST_COOLDOWN_UNTIL.remove(k)
                HOST_FAIL_STREAK.remove(k)
            }
            if (HOST_COOLDOWN_UNTIL.size > MAX_TRACKED_HOSTS) {
                val oldest = HOST_COOLDOWN_UNTIL.entries.sortedBy { it.value }.take(HOST_COOLDOWN_UNTIL.size / 2)
                for (e in oldest) {
                    HOST_COOLDOWN_UNTIL.remove(e.key)
                    HOST_FAIL_STREAK.remove(e.key)
                }
            }
        }
        if (HOST_FAIL_STREAK.size > MAX_TRACKED_HOSTS) {
            val stale = HOST_FAIL_STREAK.keys.filter { !HOST_COOLDOWN_UNTIL.containsKey(it) }.take(HOST_FAIL_STREAK.size / 2)
            for (k in stale) HOST_FAIL_STREAK.remove(k)
        }
    }

    private fun recordHostFailure(host: String?) {
        if (host.isNullOrEmpty()) return
        val nowMs = System.currentTimeMillis()
        pruneHostTrackers(nowMs)
        val prev = HOST_FAIL_STREAK[host] ?: 0
        val next = prev + 1
        HOST_FAIL_STREAK[host] = next
        if (shouldTripHostCooldown(next)) {
            val shift = minOf(3, maxOf(0, next - HOST_COOLDOWN_THRESHOLD))
            val backoffMs = minOf(HOST_COOLDOWN_MAX_MS, HOST_COOLDOWN_MS shl shift)
            HOST_COOLDOWN_UNTIL[host] = nowMs + backoffMs
        }
    }

    private fun isCancellationError(err: Throwable?): Boolean {
        if (Thread.currentThread().isInterrupted) return true
        val msg = err?.message ?: return false
        val lower = msg.lowercase(Locale.ROOT)
        return lower.contains("canceled") || lower.contains("cancelled")
    }

    @JvmStatic
    fun getBytesWithStatus(
        url: String?,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int,
    ): HttpResult {
        if (url == null || url.trim().isEmpty()) return HttpResult(0, null)
        if (Thread.currentThread().isInterrupted) return HttpResult(0, null)
        val playbackActive = com.poixtig.kino.core.KinoNetworkDns.isPlaybackActive()
        var acquiredPlaybackSlot = false
        if (playbackActive) {
            // During active playback, block heavy backdrops/heroes but allow small channel logos
            // and HUD thumbnails (<= 256 KB) under a strict 2-slot concurrency & short-timeout cap.
            if (maxBytes <= 0 || maxBytes > PLAYBACK_SMALL_ARTWORK_MAX_BYTES) {
                return HttpResult(0, null)
            }
            if (!playbackArtworkSlots.tryAcquire()) {
                return HttpResult(0, null)
            }
            acquiredPlaybackSlot = true
        }
        val host = extractHostLower(url)
        if (isHostCoolingDown(host)) {
            if (acquiredPlaybackSlot) playbackArtworkSlots.release()
            return HttpResult(0, null)
        }
        var call: Call? = null
        return try {
            val trimmedUrl = url.trim()
            val rb = KinoHttpClient.applyCacheUrlOverride(Request.Builder().url(trimmedUrl), trimmedUrl)
            if (headers != null) {
                for ((k, v) in headers.entries) {
                    if (!k.isNullOrEmpty() && v != null) {
                        rb.header(k, v)
                    }
                }
            }
            val effConnectMs = if (playbackActive) minOf(connectMs, 1200) else connectMs
            val effReadMs = if (playbackActive) minOf(readMs, 2000) else readMs
            val callMs = maxOf(effConnectMs + effReadMs + 400, maxOf(effConnectMs, effReadMs) + 600)
            val activeCall = withTimeouts(effConnectMs, effReadMs, callMs).newCall(rb.build())
            call = activeCall
            activeCall.execute().use { resp ->
                val code = resp.code
                if (!resp.isSuccessful) return HttpResult(code, null)
                val body = resp.body ?: return HttpResult(code, null)
                val contentLen = body.contentLength()
                if (maxBytes > 0 && contentLen > maxBytes) return HttpResult(code, null)
                val initialCapacity =
                    if (contentLen in 1 until (512 * 1024)) contentLen.toInt() else 16384
                body.byteStream().use { input ->
                    val out = ByteArrayOutputStream(initialCapacity)
                    val buf = ByteArray(16384)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        if (Thread.currentThread().isInterrupted) {
                            activeCall.cancel()
                            return HttpResult(0, null)
                        }
                        total += n
                        if (maxBytes > 0 && total > maxBytes) {
                            activeCall.cancel()
                            return HttpResult(code, null)
                        }
                        out.write(buf, 0, n)
                    }
                    recordHostSuccess(host)
                    HttpResult(code, out.toByteArray())
                }
            }
        } catch (err: Throwable) {
            if (call != null) {
                try {
                    call.cancel()
                } catch (_: Throwable) {
                }
            }
            if (!isCancellationError(err)) {
                recordHostFailure(host)
                logArtworkFailure(url, err)
            }
            HttpResult(-1, null)
        } finally {
            if (acquiredPlaybackSlot) playbackArtworkSlots.release()
        }
    }

    @JvmStatic
    fun getBytes(
        url: String?,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int,
    ): ByteArray? {
        val res = getBytesWithStatus(url, headers, connectMs, readMs, maxBytes)
        return if (res.code in 200..299) res.bytes else null
    }

    private fun logArtworkFailure(url: String?, err: Throwable?) {
        if (url == null || err == null) return
        try {
            var host = URL(url.trim()).host
            if (host.isNullOrEmpty()) host = "unknown"
            val now = System.currentTimeMillis()
            val prev = LAST_FAIL_LOG_MS[host]
            if (prev != null && now - prev < 30_000L) return
            if (LAST_FAIL_LOG_MS.size > 64) LAST_FAIL_LOG_MS.clear()
            LAST_FAIL_LOG_MS[host] = now
            val msg = err.message
            val suffix = if (!msg.isNullOrEmpty()) ": $msg" else ""
            AppLog.w("ArtworkHttp", "fetch failed host=$host err=${err.javaClass.simpleName}$suffix", null)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun getText(
        url: String?,
        headers: Map<String, String>?,
        connectMs: Int,
        readMs: Int,
        maxBytes: Int,
    ): String? {
        val bytes = getBytes(url, headers, connectMs, readMs, maxBytes)
        if (bytes == null || bytes.isEmpty()) return null
        return String(bytes, StandardCharsets.UTF_8)
    }
}
