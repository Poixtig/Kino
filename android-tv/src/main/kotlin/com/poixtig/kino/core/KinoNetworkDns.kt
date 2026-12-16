// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.ArrayList
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Thread-safe IPv4-first OkHttp DNS cache with 5-minute TTL, 30-minute stale-while-revalidate
 * background refresh, and diagnostic telemetry for netdisk streaming, HLS prefetch, spider API
 * calls, and poster loading.
 *
 * Dual-stack hosts sort IPv4 ahead of IPv6 so broken/blackholed ISP IPv6 routes never cause
 * 16-40s connectTimeout stalls before falling back to IPv4, while IPv6-only hosts (e.g. IPv6 IPTV)
 * still resolve normally.
 */
object KinoNetworkDns : Dns {

    fun interface LogSink {
        fun info(tag: String, message: String)
    }

    private const val FRESH_TTL_MS = 300_000L
    private const val STALE_TTL_MS = 1_800_000L
    private const val MAX_HOSTS = 256

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val freshUntilMs: Long,
        val staleUntilMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val refreshing = ConcurrentHashMap<String, Boolean>()
    private val refreshExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "kino-dns-swr").apply { isDaemon = true }
    }

    @Volatile
    private var logSink: LogSink? = null

    @JvmStatic
    fun setLogSink(sink: LogSink?) {
        logSink = sink
    }

    /**
     * Reorders resolved addresses so IPv4 comes before IPv6 while preserving relative order within
     * each family and keeping IPv6-only hosts untouched.
     */
    @JvmStatic
    fun orderIpv4First(addresses: List<InetAddress>): List<InetAddress> {
        if (addresses.size <= 1) return addresses
        var hasV4 = false
        var hasNonV4 = false
        for (addr in addresses) {
            if (addr is Inet4Address) hasV4 = true else hasNonV4 = true
        }
        if (!hasV4 || !hasNonV4) return addresses
        val ordered = ArrayList<InetAddress>(addresses.size)
        for (addr in addresses) {
            if (addr is Inet4Address) ordered.add(addr)
        }
        for (addr in addresses) {
            if (addr !is Inet4Address) ordered.add(addr)
        }
        return ordered
    }

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("Empty hostname")
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        if (cached != null && cached.addresses.isNotEmpty()) {
            if (now < cached.freshUntilMs) {
                return cached.addresses
            }
            if (now < cached.staleUntilMs) {
                scheduleAsyncRefresh(hostname)
                return cached.addresses
            }
        }
        return resolveAndCache(hostname, cached, false)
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

    @Throws(UnknownHostException::class)
    private fun resolveAndCache(
        hostname: String,
        fallback: CacheEntry?,
        isAsyncRefresh: Boolean,
    ): List<InetAddress> {
        val t0 = System.nanoTime()
        return try {
            val raw = Dns.SYSTEM.lookup(hostname)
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
                }
                if (!isAsyncRefresh && hostname != "127.0.0.1" && !hostname.equals("localhost", ignoreCase = true)) {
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
                fallback.addresses
            } else {
                throw ex
            }
        }
    }

    @JvmStatic
    fun clear() {
        cache.clear()
        refreshing.clear()
    }
}
