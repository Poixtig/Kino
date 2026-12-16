// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Heap-bounded HLS segment sliding prefetcher.
 * Pre-fetches up to 2 upcoming segments in background coroutines while capping total memory <= 12 MB.
 */
object KinoHlsPrefetcher {

    private const val MAX_ENTRY_BYTES = 4 * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 12 * 1024 * 1024
    private const val MAX_ENTRIES = 6

    data class CachedSegment(
        val bytes: ByteArray,
        val contentType: String,
    )

    interface SegmentFetcher {
        fun fetch(targetUrl: String): CachedSegment?
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflight = ConcurrentHashMap.newKeySet<String>()
    private var totalBytes = 0L

    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<String, CachedSegment>(16, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CachedSegment>?,
            ): Boolean {
                val evict = size > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES
                if (evict && eldest != null) {
                    totalBytes = (totalBytes - eldest.value.bytes.size).coerceAtLeast(0L)
                }
                return evict
            }
        }
    )

    private fun key(sid: String, targetId: Int): String = "$sid::$targetId"

    @JvmStatic
    fun take(sid: String?, targetId: Int): CachedSegment? {
        if (sid.isNullOrEmpty() || targetId < 0) return null
        val k = key(sid, targetId)
        synchronized(cache) {
            val hit = cache.remove(k) ?: return null
            totalBytes = (totalBytes - hit.bytes.size).coerceAtLeast(0L)
            return hit
        }
    }

    @JvmStatic
    fun prefetch(
        sid: String?,
        targetId: Int,
        targetUrl: String?,
        fetcher: SegmentFetcher,
    ) {
        if (sid.isNullOrEmpty() || targetId < 0 || targetUrl.isNullOrBlank()) return
        val k = key(sid, targetId)
        synchronized(cache) {
            if (cache.containsKey(k)) return
        }
        if (!inflight.add(k)) return
        scope.launch {
            try {
                val seg = fetcher.fetch(targetUrl) ?: return@launch
                if (seg.bytes.isEmpty() || seg.bytes.size > MAX_ENTRY_BYTES) return@launch
                synchronized(cache) {
                    val prev = cache.put(k, seg)
                    if (prev != null) {
                        totalBytes = (totalBytes - prev.bytes.size).coerceAtLeast(0L)
                    }
                    totalBytes += seg.bytes.size.toLong()
                }
            } catch (_: Throwable) {
            } finally {
                inflight.remove(k)
            }
        }
    }

    @JvmStatic
    fun clear() {
        synchronized(cache) {
            cache.clear()
            totalBytes = 0L
        }
    }
}
