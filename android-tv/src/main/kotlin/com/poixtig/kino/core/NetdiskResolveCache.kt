// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap

/**
 * Single-flight Kotlin coroutine cache for netdisk & spider playback URL resolution.
 *
 * <p>Speculatively pre-resolves the active episode on the detail page and serves cached JSON
 * instantaneously (< 1 ms) when the user presses OK, avoiding duplicate netdisk API round-trips.
 */
object NetdiskResolveCache {
    private const val TTL_MS = 5L * 60L * 1000L // 5 minutes
    private const val MAX_ENTRIES = 48

    private data class CacheEntry(val json: String, val storedAtMs: Long)

    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    private fun makeKey(siteKey: String?, flag: String?, id: String?): String =
        "${siteKey.orEmpty()}|${flag.orEmpty()}|${id.orEmpty()}"

    private fun isPlayableJson(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        return try {
            val obj = JSONObject(raw)
            val url = obj.optString("url", "").trim()
            url.isNotEmpty() && !url.equals("null", ignoreCase = true)
        } catch (_: Throwable) {
            false
        }
    }

    private fun evictIfNeeded() {
        if (cache.size <= MAX_ENTRIES) return
        val now = System.currentTimeMillis()
        for ((k, v) in cache) {
            if (now - v.storedAtMs > TTL_MS) {
                cache.remove(k)
            }
        }
        while (cache.size > MAX_ENTRIES) {
            val oldest = cache.entries.minByOrNull { it.value.storedAtMs }?.key ?: break
            cache.remove(oldest)
        }
    }

    /**
     * Fires a background single-flight prefetch for an episode's netdisk/spider play URL.
     * Safe to call repeatedly when D-Pad focus moves across episodes.
     */
    @JvmStatic
    fun prefetch(siteKey: String?, flag: String?, id: String?, resolver: Callable<String?>) {
        if (id.isNullOrBlank()) return
        val key = makeKey(siteKey, flag, id)
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now - it.storedAtMs < TTL_MS) return }

        val deferred = CompletableDeferred<String?>()
        if (inFlight.putIfAbsent(key, deferred) != null) return

        scope.launch {
            try {
                val raw = resolver.call()
                if (isPlayableJson(raw)) {
                    cache[key] = CacheEntry(raw!!, System.currentTimeMillis())
                    evictIfNeeded()
                }
                deferred.complete(raw)
            } catch (_: Throwable) {
                deferred.complete(null)
            } finally {
                inFlight.remove(key, deferred)
            }
        }
    }

    /**
     * Returns a fresh cached resolution immediately, joins any in-flight prefetch, or resolves
     * synchronously on the calling worker thread and populates the cache.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun resolveOrAwait(
        siteKey: String?,
        flag: String?,
        id: String?,
        resolver: Callable<String?>
    ): String? {
        if (id.isNullOrBlank()) return resolver.call()
        val key = makeKey(siteKey, flag, id)
        val now = System.currentTimeMillis()
        cache[key]?.let { entry ->
            if (now - entry.storedAtMs < TTL_MS) {
                return entry.json
            }
            cache.remove(key, entry)
        }

        // Join an in-flight prefetch if one is already running
        inFlight[key]?.let { existing ->
            val prefetched = runBlocking { existing.await() }
            if (isPlayableJson(prefetched)) {
                return prefetched
            }
        }

        val fresh = resolver.call()
        if (isPlayableJson(fresh)) {
            cache[key] = CacheEntry(fresh!!, System.currentTimeMillis())
            evictIfNeeded()
        }
        return fresh
    }

    @JvmStatic
    fun invalidate(siteKey: String?, flag: String?, id: String?) {
        val key = makeKey(siteKey, flag, id)
        cache.remove(key)
    }

    @JvmStatic
    fun clear() {
        cache.clear()
    }
}
