// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import okhttp3.Dns
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe OkHttp DNS cache with 120s TTL and diagnostic telemetry for netdisk streaming,
 * HLS prefetch, and poster loading.
 */
object KinoNetworkDns : Dns {

    fun interface LogSink {
        fun info(tag: String, message: String)
    }

    private const val TTL_MS = 120_000L
    private const val MAX_HOSTS = 256

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    @Volatile
    private var logSink: LogSink? = null

    @JvmStatic
    fun setLogSink(sink: LogSink?) {
        logSink = sink
    }

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("Empty hostname")
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        if (cached != null && now < cached.expiresAtMs && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }
        val t0 = System.nanoTime()
        return try {
            val resolved = Dns.SYSTEM.lookup(hostname)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            if (resolved.isNotEmpty()) {
                cache[hostname] = CacheEntry(resolved, now + TTL_MS)
                if (cache.size > MAX_HOSTS) {
                    cache.entries.removeIf { now >= it.value.expiresAtMs }
                }
                if (hostname != "127.0.0.1" && !hostname.equals("localhost", ignoreCase = true)) {
                    var v4 = 0
                    var v6 = 0
                    for (addr in resolved) {
                        if (addr is Inet4Address) v4++
                        else if (addr is Inet6Address) v6++
                    }
                    try {
                        logSink?.info(
                            "NetDns",
                            "resolve host=$hostname v4=$v4 v6=$v6 ${elapsedMs}ms"
                        )
                    } catch (_: Throwable) {
                    }
                }
            }
            resolved
        } catch (ex: UnknownHostException) {
            if (cached != null && cached.addresses.isNotEmpty()) {
                cached.addresses
            } else {
                throw ex
            }
        }
    }

    @JvmStatic
    fun clear() {
        cache.clear()
    }
}
