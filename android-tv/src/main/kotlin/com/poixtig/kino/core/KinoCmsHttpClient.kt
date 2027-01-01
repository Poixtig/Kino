// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import java.util.Locale
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Kotlin HTTP & DNS helper for Cms.java network requests.
 * Provides cached DNS lookup with short negative caching, adaptive health-aware timeouts,
 * retryable HTTP status classification, and bounded interruptible stream reading.
 */
object KinoCmsHttpClient {

    private const val NEGATIVE_DNS_TTL_MS = 15_000L
    private const val MAX_NEGATIVE_ENTRIES = 128

    private val negativeDnsCache = ConcurrentHashMap<String, Long>()

    @JvmStatic
    fun resolveHostCached(host: String?): List<InetAddress> {
        if (host.isNullOrBlank()) return emptyList()
        val key = host.trim().lowercase(Locale.ROOT)
        val now = SystemClock.elapsedRealtime()
        val blockedUntil = negativeDnsCache[key]
        if (blockedUntil != null && now < blockedUntil) {
            return emptyList()
        }
        return try {
            val resolved = KinoNetworkDns.lookup(key)
            if (resolved.isNotEmpty()) {
                negativeDnsCache.remove(key)
            }
            resolved
        } catch (_: Throwable) {
            negativeDnsCache[key] = now + NEGATIVE_DNS_TTL_MS
            if (negativeDnsCache.size > MAX_NEGATIVE_ENTRIES) {
                val it = negativeDnsCache.entries.iterator()
                while (it.hasNext()) {
                    if (now >= it.next().value) {
                        it.remove()
                    }
                }
                if (negativeDnsCache.size > MAX_NEGATIVE_ENTRIES) {
                    val oldest = negativeDnsCache.entries.minByOrNull { it.value }?.key
                    if (oldest != null) negativeDnsCache.remove(oldest)
                }
            }
            emptyList()
        }
    }

    @JvmStatic
    fun recommendedConnectTimeoutMs(hostOrSiteKey: String?, defaultConnectMs: Int): Int {
        val adaptiveConnect =
            KinoSiteHealthTracker.recommendedTimeoutMs(hostOrSiteKey, defaultConnectMs.toLong())
        return max(2_000, min(defaultConnectMs, adaptiveConnect.toInt()))
    }

    @JvmStatic
    fun recommendedReadTimeoutMs(hostOrSiteKey: String?, defaultReadMs: Int): Int {
        val adaptiveRead =
            KinoSiteHealthTracker.recommendedTimeoutMs(hostOrSiteKey, defaultReadMs.toLong())
        return max(3_500, min(defaultReadMs, adaptiveRead.toInt()))
    }

    @JvmStatic
    fun isRetryableGatewayStatus(status: Int): Boolean {
        return status == 502 || status == 503 || status == 504
    }

    @JvmStatic
    fun isRetryableStatus(status: Int): Boolean {
        return status == 408 || status == 429 || status == 500 || isRetryableGatewayStatus(status)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readBoundedBytes(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream(min(limit, 16_384))
        val buf = ByteArray(8_192)
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException()
            }
            if (out.size() + n > limit) {
                throw IOException("响应超过大小限制")
            }
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    @JvmStatic
    fun clearCaches() {
        negativeDnsCache.clear()
    }
}
