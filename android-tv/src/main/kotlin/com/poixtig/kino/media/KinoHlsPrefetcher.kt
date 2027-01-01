// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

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
    private val inflight: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val clearGeneration = AtomicLong(0L)
    private var totalBytes = 0L

    private val cache = Collections.synchronizedMap(
        LinkedHashMap<String, CachedSegment>(16, 0.75f, true)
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
        val gen = clearGeneration.get()
        scope.launch {
            try {
                val seg = fetcher.fetch(targetUrl) ?: return@launch
                if (seg.bytes.isEmpty() || seg.bytes.size > MAX_ENTRY_BYTES) return@launch
                if (clearGeneration.get() != gen) return@launch
                synchronized(cache) {
                    if (clearGeneration.get() != gen) return@launch
                    val prev = cache.put(k, seg)
                    if (prev != null) {
                        totalBytes = (totalBytes - prev.bytes.size).coerceAtLeast(0L)
                    }
                    totalBytes += seg.bytes.size.toLong()
                    val it = cache.entries.iterator()
                    while (it.hasNext() && (cache.size > MAX_ENTRIES || totalBytes > MAX_TOTAL_BYTES)) {
                        val eldest = it.next()
                        if (eldest.key == k && cache.size == 1) break
                        totalBytes = (totalBytes - eldest.value.bytes.size).coerceAtLeast(0L)
                        it.remove()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
            } finally {
                inflight.remove(k)
            }
        }
    }

    @JvmStatic
    fun clear() {
        clearGeneration.incrementAndGet()
        synchronized(cache) {
            cache.clear()
            totalBytes = 0L
        }
    }
}
