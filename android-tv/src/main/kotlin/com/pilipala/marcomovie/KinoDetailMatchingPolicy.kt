// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONObject
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Pure artwork memory/JSON bundle policies and detail candidate comparison / line readiness rules
 * extracted from [ImmersivePoster] and [TvDetailHost].
 */
object KinoDetailMatchingPolicy {

    private const val MAX_FUTURE_CLOCK_SKEW_MS = 86_400_000L

    // -------------------------------------------------------------------------
    // ImmersivePoster artwork budget & JSON bundle codec
    // -------------------------------------------------------------------------

    @JvmStatic
    fun isLowRamArtworkBudget(memoryClassMb: Int): Boolean = memoryClassMb in 1..128

    @JvmStatic
    fun useLightweightBackdropDraw(sdkInt: Int, reducedMotion: Boolean): Boolean =
        sdkInt <= 23 || reducedMotion

    @JvmStatic
    @JvmName("encodeArtworkBundlesJson")
    internal fun encodeArtworkBundlesJson(snapshot: Map<String?, ImmersivePoster.ArtworkBundle?>?): String {
        if (snapshot.isNullOrEmpty()) return "{}"
        return try {
            val root = JSONObject()
            var written = 0
            for ((k, b) in snapshot) {
                if (written >= 96) break
                if (k.isNullOrEmpty() || b == null) continue
                if (b.backdropUrl.isEmpty() && b.logoUrl.isEmpty()) continue
                val o = JSONObject()
                if (b.backdropUrl.isNotEmpty()) o.put("b", b.backdropUrl)
                if (b.logoUrl.isNotEmpty()) o.put("l", b.logoUrl)
                o.put("c0", b.leftColor)
                o.put("c1", b.rightColor)
                o.put("t", b.resolvedAtMs)
                if (b.sourceTag.isNotEmpty()) o.put("s", b.sourceTag)
                root.put(k, o)
                written++
            }
            root.toString()
        } catch (_: Throwable) {
            "{}"
        }
    }

    @JvmStatic
    @JvmName("parseArtworkBundlesJson")
    internal fun parseArtworkBundlesJson(
        raw: String?,
        nowMs: Long,
        tmdbTtlMs: Long,
        fallbackTtlMs: Long
    ): Map<String, ImmersivePoster.ArtworkBundle> {
        val out = LinkedHashMap<String, ImmersivePoster.ArtworkBundle>()
        if (raw == null || raw.trim().isEmpty()) return out
        try {
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                if (k.isNullOrEmpty()) continue
                val o = root.optJSONObject(k) ?: continue
                var ts = o.optLong("t", 0L)
                val srcTag = o.optString("s", "").trim()
                val maxTtl = if (srcTag.startsWith("tmdb:")) tmdbTtlMs else fallbackTtlMs
                if (ts > 0L && nowMs > ts && (nowMs - ts) > maxTtl) {
                    continue
                }
                // Guard against TV boxes that cached artwork before NTP clock sync (future timestamp)
                if (ts > nowMs + MAX_FUTURE_CLOCK_SKEW_MS) {
                    ts = nowMs
                }
                val bd = o.optString("b", "").trim()
                val logo = o.optString("l", "").trim()
                if (bd.isEmpty() && logo.isEmpty()) continue
                val c0 = o.optInt("c0", 0)
                val c1 = o.optInt("c1", 0)
                out[k] = ImmersivePoster.ArtworkBundle(bd, logo, c0, c1, if (ts > 0L) ts else nowMs, srcTag)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    // -------------------------------------------------------------------------
    // TvDetailHost candidate sorting & ready-line selection
    // -------------------------------------------------------------------------

    @JvmStatic
    @JvmName("compareCandidates")
    internal fun compareCandidates(
        a: TvDetailHost.SourceCandidate?,
        b: TvDetailHost.SourceCandidate?
    ): Int {
        if (a === b) return 0
        if (a == null) return 1
        if (b == null) return -1
        val aEff = a.effectiveVideo()
        val bEff = b.effectiveVideo()
        val aPending = aEff != null && aEff.hasPendingLinkNotice && !Cms.hasReadyLines(aEff)
        val bPending = bEff != null && bEff.hasPendingLinkNotice && !Cms.hasReadyLines(bEff)
        if (aPending != bPending) return if (aPending) 1 else -1
        val score = b.matchScore.compareTo(a.matchScore)
        if (score != 0) return score
        val ready = Cms.hasReadyLines(bEff).compareTo(Cms.hasReadyLines(aEff))
        if (ready != 0) return ready
        val aLat = if (a.latencyMs > 0L) a.latencyMs else Long.MAX_VALUE
        val bLat = if (b.latencyMs > 0L) b.latencyMs else Long.MAX_VALUE
        return aLat.compareTo(bLat)
    }

    @JvmStatic
    fun readyLine(line: Cms.Line?): Boolean {
        if (line == null || Cms.pendingLine(line)) return false
        for (e in line.episodes) {
            if (e != null && !Cms.pendingLinkNotice(e.name) && Cms.hasEpisodeTarget(e.url)) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun readyLineIndex(lines: List<Cms.Line>?, desired: Int): Int {
        if (lines.isNullOrEmpty()) return 0
        val fallback = max(0, min(lines.size - 1, desired))
        if (readyLine(lines[fallback])) return fallback
        for (i in lines.indices) {
            if (readyLine(lines[i])) return i
        }
        return fallback
    }
}
