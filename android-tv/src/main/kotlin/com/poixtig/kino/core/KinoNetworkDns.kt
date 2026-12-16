// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap

/**
 * Thread-safe OkHttp DNS cache with 120s TTL for netdisk streaming, HLS prefetch, and poster loading.
 * Eliminates repeated DNS lookups during 6-lane Range read-ahead bursts on TV.
 */
object KinoNetworkDns : Dns {

    private const val TTL_MS = 120_000L
    private const val MAX_HOSTS = 256

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long,
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    @Throws(UnknownHostException::class)
    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("Empty hostname")
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        if (cached != null && now < cached.expiresAtMs && cached.addresses.isNotEmpty()) {
            return cached.addresses
        }
        return try {
            val resolved = Dns.SYSTEM.lookup(hostname)
            if (resolved.isNotEmpty()) {
                cache[hostname] = CacheEntry(resolved, now + TTL_MS)
                if (cache.size > MAX_HOSTS) {
                    cache.entries.removeIf { now >= it.value.expiresAtMs }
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
