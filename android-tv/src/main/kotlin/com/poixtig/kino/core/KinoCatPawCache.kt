package com.poixtig.kino.core

import java.util.Collections
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-flight short-TTL cache for CatPaw Open (Node.js) home/category/detail responses.
 * Prevents repeated local HTTP -> Node.js JS evaluation bursts when browsing TV pages.
 */
object KinoCatPawCache {

    private const val MAX_ENTRIES = 64
    private const val LIST_TTL_MS = 90_000L
    private const val DETAIL_TTL_MS = 120_000L

    private data class Entry(
        val body: String,
        val expiresAtMs: Long,
    )

    private val cache = Collections.synchronizedMap(
        object : LinkedHashMap<String, Entry>(32, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, Entry>?,
            ): Boolean = size > MAX_ENTRIES
        }
    )

    private val inflight = ConcurrentHashMap<String, CompletableFuture<String>>()

    @JvmStatic
    fun getOrFetch(
        cacheKey: String?,
        isDetail: Boolean,
        fetcher: Callable<String>,
    ): String {
        if (cacheKey.isNullOrBlank()) return fetcher.call()
        val now = System.currentTimeMillis()
        synchronized(cache) {
            val hit = cache[cacheKey]
            if (hit != null && now < hit.expiresAtMs) {
                return hit.body
            }
        }

        val created = CompletableFuture<String>()
        val existing = inflight.putIfAbsent(cacheKey, created)
        if (existing != null) {
            return existing.get()
        }

        return try {
            val result = fetcher.call()
            if (result.isNotBlank()) {
                val ttl = if (isDetail) DETAIL_TTL_MS else LIST_TTL_MS
                synchronized(cache) {
                    cache[cacheKey] = Entry(result, System.currentTimeMillis() + ttl)
                }
            }
            created.complete(result)
            result
        } catch (t: Throwable) {
            created.completeExceptionally(t)
            throw t
        } finally {
            inflight.remove(cacheKey, created)
        }
    }

    @JvmStatic
    fun clear() {
        synchronized(cache) {
            cache.clear()
        }
    }
}
