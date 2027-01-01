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
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CancellationException

/**
 * Single-flight Kotlin coroutine cache for netdisk & spider playback URL resolution.
 *
 * - Dynamically derives 302 CDN TTL from URL expiry parameters (Expires / x-oss-expires / auth_key /
 *   exp / deadline), capped at min(180s, remaining - 30s) to avoid stale Quark/UC/Baidu URLs.
 * - Promotes HEVC/H.265 or original streams ahead of transcoded 4K60 H.264 streams for TV SoC HW decode.
 * - Supports single-shot silent re-sign on HTTP 403/410 responses with redirect-cache invalidation hook.
 */
object NetdiskResolveCache {
    private const val MAX_TTL_MS = 180L * 1000L // 180s hard cap for 302 CDN links
    private const val MIN_TTL_MS = 15L * 1000L
    private const val SAFETY_MARGIN_MS = 30L * 1000L
    private const val MAX_ENTRIES = 48

    private data class CacheEntry(
        val json: String,
        val storedAtMs: Long,
        val expiresAtMs: Long,
    )

    private val dispatcher: CoroutineDispatcher = Dispatchers.IO
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String?>>()

    @Volatile
    private var onResignListener: Runnable? = null

    @JvmStatic
    fun setOnResignListener(listener: Runnable?) {
        onResignListener = listener
    }

    private fun makeKey(siteKey: String?, flag: String?, id: String?): String =
        "${siteKey.orEmpty()}|${flag.orEmpty()}|${id.orEmpty()}"

    @JvmStatic
    fun shouldResignHttpStatus(httpStatus: Int): Boolean =
        httpStatus == 403 || httpStatus == 410

    @JvmStatic
    fun isUcDualChannelAvailable(vault: Map<String, String>?): Boolean {
        if (vault == null || vault.isEmpty()) return false
        val hasWebCookie = !vault["uc"].isNullOrBlank()
        val hasOpenApiToken = !vault["uc_token"].isNullOrBlank() ||
            !vault["uc_tv_token"].isNullOrBlank() ||
            !vault["uctoken"].isNullOrBlank()
        return hasWebCookie && hasOpenApiToken
    }

    private fun extractPrimaryUrl(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return try {
            val obj = JSONObject(raw)
            val u = obj.opt("url")
            when (u) {
                is String -> u.trim()
                is JSONArray -> {
                    for (i in 0 until u.length()) {
                        val s = u.optString(i, "").trim()
                        if (s.startsWith("http://", true) || s.startsWith("https://", true)) {
                            return s
                        }
                    }
                    ""
                }
                else -> ""
            }
        } catch (_: Throwable) {
            ""
        }
    }

    /**
     * Parses CDN expiry parameters from a single HTTP URL and computes a safe cache TTL:
     * min(180s, actualRemaining - 30s), clamped to [15s, 180s].
     */
    @JvmStatic
    @JvmOverloads
    fun computeUrlTtlMs(url: String?, nowMs: Long = System.currentTimeMillis()): Long {
        if (url.isNullOrBlank()) return MAX_TTL_MS
        val query = try {
            URI(url).rawQuery.orEmpty()
        } catch (_: Throwable) {
            val q = url.indexOf('?')
            if (q >= 0 && q + 1 < url.length) url.substring(q + 1) else ""
        }
        if (query.isEmpty()) return MAX_TTL_MS

        var earliestRemainingMs = MAX_TTL_MS
        val nowSec = nowMs / 1000L
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0 || eq + 1 >= pair.length) continue
            val key = pair.substring(0, eq).trim().lowercase(Locale.ROOT)
            val value = pair.substring(eq + 1).trim()
            val candidateRemainMs: Long? = when (key) {
                "expires", "expire", "exp", "deadline", "e", "x-oss-expires", "x-amz-expires", "sign_expire", "time" -> {
                    val num = value.toLongOrNull()
                    if (num != null && num > 0L) {
                        val secDelta = if (num > 1_000_000_000L) num - nowSec else num
                        secDelta * 1000L
                    } else null
                }
                "auth_key" -> {
                    val ts = value.substringBefore('-').toLongOrNull()
                    if (ts != null && ts > 1_000_000_000L) {
                        (ts - nowSec) * 1000L
                    } else null
                }
                "q-key-time" -> {
                    val ts = value.substringAfter(';', "").toLongOrNull()
                    if (ts != null && ts > 1_000_000_000L) {
                        (ts - nowSec) * 1000L
                    } else null
                }
                else -> null
            }
            if (candidateRemainMs != null) {
                val safeMs = candidateRemainMs - SAFETY_MARGIN_MS
                earliestRemainingMs = min(earliestRemainingMs, safeMs)
            }
        }
        return max(MIN_TTL_MS, min(MAX_TTL_MS, earliestRemainingMs))
    }

    /**
     * Parses CDN expiry parameters from a resolved JSON payload and computes a safe cache TTL.
     */
    @JvmStatic
    @JvmOverloads
    fun computeEffectiveTtlMs(rawJson: String?, nowMs: Long = System.currentTimeMillis()): Long {
        val url = extractPrimaryUrl(rawJson)
        if (url.isEmpty()) return MAX_TTL_MS
        return computeUrlTtlMs(url, nowMs)
    }

    /**
     * Promotes HEVC / H.265 / 原画 stream ahead of transcoded 4K60 H.264 stream when a netdisk
     * spider returns a paired label/url array (e.g. ["4K60 H264", url1, "原画 HEVC", url2]).
     */
    @JvmStatic
    fun promoteHevc4kUrl(rawJson: String?): String? {
        if (rawJson.isNullOrBlank()) return rawJson
        return try {
            val obj = JSONObject(rawJson)
            val arr = obj.optJSONArray("url") ?: return rawJson
            if (arr.length() < 4 || arr.length() % 2 != 0) return rawJson

            val firstLabel = arr.optString(0, "").lowercase(Locale.ROOT)
            val firstUrl = arr.optString(1, "").lowercase(Locale.ROOT)
            val firstIsH264Transcode =
                (firstLabel.contains("264") || firstLabel.contains("avc") || firstLabel.contains("转码") || firstUrl.contains("h264")) &&
                    (firstLabel.contains("4k") || firstLabel.contains("60") || firstLabel.contains("超清"))
            if (!firstIsH264Transcode) return rawJson

            var bestIdx = -1
            for (i in 2 until arr.length() step 2) {
                val label = arr.optString(i, "").lowercase(Locale.ROOT)
                val u = arr.optString(i + 1, "").lowercase(Locale.ROOT)
                val isHevcOrOrig = label.contains("hevc") || label.contains("265") ||
                    label.contains("原画") || u.contains("hevc") || u.contains("h265")
                if (isHevcOrOrig && u.startsWith("http")) {
                    bestIdx = i
                    break
                }
            }
            if (bestIdx < 2) return rawJson

            val reordered = JSONArray()
            reordered.put(arr.get(bestIdx))
            reordered.put(arr.get(bestIdx + 1))
            for (i in 0 until arr.length() step 2) {
                if (i == bestIdx) continue
                reordered.put(arr.get(i))
                reordered.put(arr.get(i + 1))
            }
            obj.put("url", reordered)
            obj.toString()
        } catch (_: Throwable) {
            rawJson
        }
    }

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

    private fun evictIfNeeded(now: Long) {
        if (cache.size <= MAX_ENTRIES) return
        for ((k, v) in cache) {
            if (now >= v.expiresAtMs) {
                cache.remove(k)
            }
        }
        while (cache.size > MAX_ENTRIES) {
            val oldest = cache.entries.minByOrNull { it.value.storedAtMs }?.key ?: break
            cache.remove(oldest)
        }
        if (keyEpochs.size > MAX_ENTRIES * 4) {
            val it = keyEpochs.keys.iterator()
            while (it.hasNext()) {
                val k = it.next()
                if (!cache.containsKey(k) && !inFlight.containsKey(k)) {
                    it.remove()
                }
            }
        }
    }

    private fun putPlayable(key: String, raw: String): String {
        val promoted = promoteHevc4kUrl(raw) ?: raw
        val now = System.currentTimeMillis()
        val ttl = computeEffectiveTtlMs(promoted, now)
        cache[key] = CacheEntry(promoted, now, now + ttl)
        evictIfNeeded(now)
        return promoted
    }

    private val keyEpochs = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicLong>()

    private fun epochCounter(key: String): java.util.concurrent.atomic.AtomicLong {
        val existing = keyEpochs[key]
        if (existing != null) return existing
        val created = java.util.concurrent.atomic.AtomicLong(0L)
        return keyEpochs.putIfAbsent(key, created) ?: created
    }

    @JvmStatic
    fun prefetch(siteKey: String?, flag: String?, id: String?, resolver: Callable<String?>) {
        if (id.isNullOrBlank()) return
        val key = makeKey(siteKey, flag, id)
        val now = System.currentTimeMillis()
        cache[key]?.let { if (now < it.expiresAtMs) return }

        val epoch = epochCounter(key).get()
        val deferred = CompletableDeferred<String?>()
        if (inFlight.putIfAbsent(key, deferred) != null) return

        scope.launch {
            try {
                val raw = resolver.call()
                val stored =
                    if (raw != null && isPlayableJson(raw) && epochCounter(key).get() == epoch) {
                        putPlayable(key, raw)
                    } else {
                        raw
                    }
                deferred.complete(stored)
            } catch (t: Throwable) {
                deferred.complete(null)
                if (t is CancellationException) throw t
            } finally {
                inFlight.remove(key, deferred)
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun resolveOrAwait(
        siteKey: String?,
        flag: String?,
        id: String?,
        resolver: Callable<String?>
    ): String? = resolveOrResign(siteKey, flag, id, false, resolver)

    @JvmStatic
    @Throws(Exception::class)
    fun resolveOrResign(
        siteKey: String?,
        flag: String?,
        id: String?,
        forceResign: Boolean,
        resolver: Callable<String?>
    ): String? {
        if (id.isNullOrBlank()) return promoteHevc4kUrl(resolver.call())
        val key = makeKey(siteKey, flag, id)
        val counter = epochCounter(key)
        if (forceResign) {
            counter.incrementAndGet()
            cache.remove(key)
            inFlight.remove(key)?.cancel()
            try {
                onResignListener?.run()
            } catch (_: Throwable) {
            }
        } else {
            val now = System.currentTimeMillis()
            cache[key]?.let { entry ->
                if (now < entry.expiresAtMs) {
                    return entry.json
                }
                cache.remove(key, entry)
            }
            inFlight[key]?.let { existing ->
                val prefetched = runBlocking(Dispatchers.IO) { withTimeoutOrNull(8_000L) { existing.await() } }
                if (isPlayableJson(prefetched)) {
                    return prefetched
                }
            }
        }

        val myEpoch = counter.get()
        val myDeferred = CompletableDeferred<String?>()
        val raced = inFlight.putIfAbsent(key, myDeferred)
        if (raced != null && !forceResign) {
            val joined = runBlocking(Dispatchers.IO) { withTimeoutOrNull(8_000L) { raced.await() } }
            if (isPlayableJson(joined)) {
                return joined
            }
        }
        try {
            val fresh = resolver.call()
            val stored =
                if (fresh != null && isPlayableJson(fresh) && counter.get() == myEpoch) {
                    putPlayable(key, fresh)
                } else {
                    fresh
                }
            myDeferred.complete(stored)
            return stored
        } catch (t: Throwable) {
            myDeferred.complete(null)
            throw t
        } finally {
            inFlight.remove(key, myDeferred)
        }
    }

    @JvmStatic
    fun invalidate(siteKey: String?, flag: String?, id: String?) {
        val key = makeKey(siteKey, flag, id)
        epochCounter(key).incrementAndGet()
        cache.remove(key)
        inFlight.remove(key)?.cancel()
        try {
            onResignListener?.run()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun clear() {
        cache.clear()
        val it = keyEpochs.keys.iterator()
        while (it.hasNext()) {
            if (!inFlight.containsKey(it.next())) {
                it.remove()
            }
        }
    }
}
