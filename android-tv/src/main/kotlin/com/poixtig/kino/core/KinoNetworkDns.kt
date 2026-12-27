// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.ArrayList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Thread-safe IPv4-first OkHttp DNS cache with:
 * - 60s fresh TTL + 30-minute stale-while-revalidate background refresh (P2-2)
 * - 10-minute failed-IP cooldown so unhealthy CDN edges are automatically deprioritized
 * - Async 2-way IPv4 TCP connect race (2s timeout) promoting the fastest responsive edge IP
 * - Playback-active log noise suppression for non-media background domains
 */
object KinoNetworkDns : Dns {

    fun interface LogSink {
        fun info(tag: String, message: String)
    }

    private const val FRESH_TTL_MS = 60_000L
    private const val STALE_TTL_MS = 1_800_000L
    private const val FAILED_IP_COOLDOWN_MS = 600_000L
    private const val RACE_TIMEOUT_MS = 2_000
    private const val LOOKUP_TIMEOUT_WITH_FALLBACK_MS = 2_500L
    private const val LOOKUP_TIMEOUT_COLD_MS = 4_000L
    private const val MAX_HOSTS = 256

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val freshUntilMs: Long,
        val staleUntilMs: Long,
    )

    private class InFlightLookup {
        val latch = CountDownLatch(1)
        @Volatile var result: List<InetAddress>? = null
        @Volatile var error: UnknownHostException? = null
    }

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, InFlightLookup>()
    private val refreshing = ConcurrentHashMap<String, Boolean>()
    private val racing = ConcurrentHashMap<String, Boolean>()
    private val failedIps = ConcurrentHashMap<String, Long>()
    private val refreshExecutor by lazy { KinoExecutors.newBoundedPool("kino-dns-swr", 1, 30L) }
    private val raceExecutor by lazy { KinoExecutors.newBoundedPool("kino-dns-race", 2, 30L) }
    private val lookupExecutor by lazy { KinoExecutors.newBoundedPool("kino-dns-lookup", 4, 30L) }

    @Volatile
    private var logSink: LogSink? = null

    @Volatile
    private var playbackActive: Boolean = false

    @JvmStatic
    fun setLogSink(sink: LogSink?) {
        logSink = sink
    }

    @JvmStatic
    fun setPlaybackActive(active: Boolean) {
        playbackActive = active
    }

    @JvmStatic
    fun isPlaybackActive(): Boolean = playbackActive

    @JvmStatic
    fun recordIpFailure(ip: String?) {
        if (ip.isNullOrEmpty()) return
        val now = System.currentTimeMillis()
        failedIps[ip] = now + FAILED_IP_COOLDOWN_MS
        if (failedIps.size > MAX_HOSTS) {
            val it = failedIps.entries.iterator()
            while (it.hasNext()) {
                if (now >= it.next().value) {
                    it.remove()
                }
            }
            if (failedIps.size > MAX_HOSTS) {
                val oldest = failedIps.entries.minByOrNull { it.value }?.key
                if (oldest != null) failedIps.remove(oldest)
            }
        }
    }

    @JvmStatic
    fun isIpInCooldown(ip: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (ip.isNullOrEmpty()) return false
        val until = failedIps[ip] ?: return false
        if (nowMs >= until) {
            failedIps.remove(ip, until)
            return false
        }
        return true
    }

    /**
     * Reorders resolved addresses: healthy IPv4 -> healthy non-IPv4 -> cooled-down IPv4 -> cooled-down non-IPv4.
     */
    @JvmStatic
    fun orderIpv4First(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        val now = System.currentTimeMillis()
        val healthyV4 = ArrayList<InetAddress>(addresses.size)
        val healthyOther = ArrayList<InetAddress>(addresses.size)
        val cooledV4 = ArrayList<InetAddress>()
        val cooledOther = ArrayList<InetAddress>()
        for (addr in addresses) {
            val cooled = isIpInCooldown(addr.hostAddress, now)
            if (addr is Inet4Address) {
                if (cooled) cooledV4.add(addr) else healthyV4.add(addr)
            } else {
                if (cooled) cooledOther.add(addr) else healthyOther.add(addr)
            }
        }
        val ordered = ArrayList<InetAddress>(addresses.size)
        ordered.addAll(healthyV4)
        ordered.addAll(healthyOther)
        ordered.addAll(cooledV4)
        ordered.addAll(cooledOther)
        return ordered
    }

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("Empty hostname")
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        if (cached != null && cached.addresses.isNotEmpty()) {
            if (now < cached.freshUntilMs) {
                return orderIpv4First(cached.addresses)
            }
            if (now < cached.staleUntilMs) {
                scheduleAsyncRefresh(hostname)
                return orderIpv4First(cached.addresses)
            }
        }
        val mine = InFlightLookup()
        val existing = inFlight.putIfAbsent(hostname, mine)
        if (existing != null) {
            try {
                if (existing.latch.await(5_000L, TimeUnit.MILLISECONDS)) {
                    existing.result?.let { if (it.isNotEmpty()) return orderIpv4First(it) }
                    existing.error?.let { throw it }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            val afterWait = cache[hostname]
            if (afterWait != null && afterWait.addresses.isNotEmpty()) {
                return orderIpv4First(afterWait.addresses)
            }
            return resolveAndCache(hostname, cached, false)
        }
        return try {
            val resolved = resolveAndCache(hostname, cached, false)
            mine.result = resolved
            resolved
        } catch (ex: UnknownHostException) {
            mine.error = ex
            throw ex
        } finally {
            inFlight.remove(hostname, mine)
            mine.latch.countDown()
        }
    }

    private fun scheduleAsyncRefresh(hostname: String) {
        if (refreshing.putIfAbsent(hostname, java.lang.Boolean.TRUE) != null) return
        refreshExecutor.execute {
            try {
                resolveAndCache(hostname, cache[hostname], true)
            } catch (_: Throwable) {
            } finally {
                refreshing.remove(hostname)
            }
        }
    }

    private fun scheduleIpv4Race(hostname: String, resolved: List<InetAddress>) {
        if (hostname == "127.0.0.1" || hostname.equals("localhost", ignoreCase = true)) return
        val v4List = ArrayList<InetAddress>(2)
        val now = System.currentTimeMillis()
        for (addr in resolved) {
            if (addr is Inet4Address && !isIpInCooldown(addr.hostAddress, now)) {
                v4List.add(addr)
                if (v4List.size == 2) break
            }
        }
        if (v4List.size < 2) return
        if (racing.putIfAbsent(hostname, java.lang.Boolean.TRUE) != null) return
        refreshExecutor.execute {
            try {
                val winner = AtomicReference<InetAddress?>(null)
                val latch = CountDownLatch(1)
                for (candidate in v4List) {
                    raceExecutor.execute {
                        val sock = Socket()
                        try {
                            sock.connect(InetSocketAddress(candidate, 443), RACE_TIMEOUT_MS)
                            if (winner.compareAndSet(null, candidate)) {
                                latch.countDown()
                            }
                        } catch (_: Throwable) {
                            recordIpFailure(candidate.hostAddress)
                        } finally {
                            try {
                                sock.close()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
                latch.await(RACE_TIMEOUT_MS.toLong() + 200L, TimeUnit.MILLISECONDS)
                val best = winner.get()
                if (best != null) {
                    val cur = cache[hostname]
                    if (cur != null && cur.addresses.size > 1 && cur.addresses[0] != best) {
                        val promoted = ArrayList<InetAddress>(cur.addresses.size)
                        promoted.add(best)
                        for (a in cur.addresses) {
                            if (a != best) promoted.add(a)
                        }
                        cache[hostname] = cur.copy(addresses = promoted)
                    }
                }
            } catch (_: Throwable) {
            } finally {
                racing.remove(hostname)
            }
        }
    }

    private fun isMediaHost(hostname: String): Boolean {
        val h = hostname.lowercase(Locale.ROOT)
        return h.contains("quark") ||
            h.contains("uc.cn") ||
            h.contains("baidu") ||
            h.contains("115") ||
            h.contains("aliyundrive") ||
            h.contains("alipan") ||
            h.contains("189.cn") ||
            h.contains("139.com") ||
            h.contains("cdn") ||
            h.contains("vod") ||
            h.contains("stream")
    }

    @Throws(UnknownHostException::class)
    private fun resolveAndCache(
        hostname: String,
        fallback: CacheEntry?,
        isAsyncRefresh: Boolean,
    ): List<InetAddress> {
        val t0 = System.nanoTime()
        return try {
            val timeoutMs =
                if (fallback != null && fallback.addresses.isNotEmpty()) {
                    LOOKUP_TIMEOUT_WITH_FALLBACK_MS
                } else {
                    LOOKUP_TIMEOUT_COLD_MS
                }
            val raw =
                if (isAsyncRefresh) {
                    Dns.SYSTEM.lookup(hostname)
                } else {
                    val future = lookupExecutor.submit<List<InetAddress>> { Dns.SYSTEM.lookup(hostname) }
                    try {
                        future.get(timeoutMs, TimeUnit.MILLISECONDS)
                    } catch (te: java.util.concurrent.TimeoutException) {
                        future.cancel(true)
                        if (fallback != null && fallback.addresses.isNotEmpty()) {
                            return orderIpv4First(fallback.addresses)
                        }
                        throw UnknownHostException("DNS timeout after ${timeoutMs}ms for $hostname").apply {
                            initCause(te)
                        }
                    } catch (ee: java.util.concurrent.ExecutionException) {
                        val c = ee.cause
                        if (c is UnknownHostException) throw c
                        throw UnknownHostException("DNS lookup failed for $hostname: ${c?.message}").apply {
                            if (c != null) initCause(c)
                        }
                    } catch (ie: InterruptedException) {
                        future.cancel(true)
                        Thread.currentThread().interrupt()
                        if (fallback != null && fallback.addresses.isNotEmpty()) {
                            return orderIpv4First(fallback.addresses)
                        }
                        throw UnknownHostException("DNS interrupted for $hostname").apply {
                            initCause(ie)
                        }
                    }
                }
            val resolved = orderIpv4First(raw)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            val now = System.currentTimeMillis()
            if (resolved.isNotEmpty()) {
                cache[hostname] = CacheEntry(
                    addresses = resolved,
                    freshUntilMs = now + FRESH_TTL_MS,
                    staleUntilMs = now + STALE_TTL_MS,
                )
                if (cache.size > MAX_HOSTS) {
                    val it = cache.entries.iterator()
                    while (it.hasNext()) {
                        if (now >= it.next().value.staleUntilMs) {
                            it.remove()
                        }
                    }
                    if (cache.size > MAX_HOSTS) {
                        val oldest = cache.entries.minByOrNull { it.value.staleUntilMs }?.key
                        if (oldest != null) cache.remove(oldest)
                    }
                }
                scheduleIpv4Race(hostname, resolved)
                val suppressNoise = playbackActive && !isMediaHost(hostname)
                if (!isAsyncRefresh &&
                    !suppressNoise &&
                    hostname != "127.0.0.1" &&
                    !hostname.equals("localhost", ignoreCase = true)
                ) {
                    var v4 = 0
                    var v6 = 0
                    for (addr in resolved) {
                        if (addr is Inet4Address) v4++
                        else if (addr is Inet6Address) v6++
                    }
                    val orderTag = when {
                        v4 > 0 && v6 > 0 -> "v4-first"
                        v4 > 0 -> "v4"
                        else -> "v6"
                    }
                    try {
                        logSink?.info(
                            "NetDns",
                            "resolve host=$hostname v4=$v4 v6=$v6 order=$orderTag ${elapsedMs}ms"
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
            resolved
        } catch (ex: UnknownHostException) {
            if (fallback != null && fallback.addresses.isNotEmpty()) {
                orderIpv4First(fallback.addresses)
            } else {
                throw ex
            }
        }
    }

    @JvmStatic
    fun clear() {
        cache.clear()
        inFlight.clear()
        refreshing.clear()
        racing.clear()
        failedIps.clear()
    }
}
