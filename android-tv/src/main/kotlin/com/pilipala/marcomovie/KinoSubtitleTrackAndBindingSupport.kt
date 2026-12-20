// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Subtitle/audio track matching, JSON map serialization, and external binding persistence/sync
 * helpers extracted from [SubtitlePreferenceStore].
 */
internal object KinoSubtitleTrackAndBindingSupport {

    @JvmStatic
    fun findBestMandarinOrChineseAudio(trackLabels: List<String>): Int {
        var best = -1
        var bestScore = Int.MIN_VALUE
        for (i in trackLabels.indices) {
            val clean = SubtitlePreferenceStore.cleanLabel(trackLabels[i])
            if (SubtitlePreferenceStore.isCommentaryOrAdTrack(clean)) continue
            val bucket = SubtitlePreferenceStore.detectLangBucket(clean)
            var score =
                when (bucket) {
                    "zh", "zh-hans" -> 100
                    "zh-hant" -> 88
                    "zh-yue" -> 78
                    else -> 0
                }
            if (score > 0) {
                score += KinoSubtitleTrackPolicy.audioQualityTieBreaker(clean)
                if (score > bestScore) {
                    bestScore = score
                    best = i
                }
            }
        }
        return best
    }

    @JvmStatic
    fun matchTrackIndex(
        saved: SubtitlePreferenceStore.Selection?,
        trackLabels: List<String>?,
    ): Int {
        if (saved == null) return -1
        if (saved.disabled) return -2
        if (trackLabels.isNullOrEmpty()) return -1

        val n = trackLabels.size
        val cleaned = Array(n) { i -> SubtitlePreferenceStore.cleanLabel(trackLabels[i]) }

        // 1. Exact label match (case-insensitive), preferring closest to saved track index.
        if (saved.label.isNotEmpty()) {
            var best = -1
            var bestDist = Int.MAX_VALUE
            for (i in 0 until n) {
                if (saved.label.equals(cleaned[i], ignoreCase = true)) {
                    val dist = abs(i - saved.trackIndex)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = i
                    }
                }
            }
            if (best >= 0) return best
        }

        // 2. Episode-number-invariant template match.
        if (saved.template.isNotEmpty()) {
            var best = -1
            var bestDist = Int.MAX_VALUE
            for (i in 0 until n) {
                val tpl = SubtitlePreferenceStore.normalizeTemplate(cleaned[i])
                if (tpl.isNotEmpty() && saved.template == tpl) {
                    val dist = abs(i - saved.trackIndex)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = i
                    }
                }
            }
            if (best >= 0) return best
        }

        // 3. Language/script bucket match (compute buckets once for both exact and zh-family checks).
        if (saved.langBucket.isNotEmpty()) {
            val buckets = Array(n) { i -> SubtitlePreferenceStore.detectLangBucket(cleaned[i]) }
            var best = -1
            var bestDist = Int.MAX_VALUE
            for (i in 0 until n) {
                if (saved.langBucket == buckets[i]) {
                    val dist = abs(i - saved.trackIndex)
                    if (dist < bestDist) {
                        bestDist = dist
                        best = i
                    }
                }
            }
            if (best >= 0) return best

            if (saved.langBucket.startsWith("zh") && saved.langBucket != "zh-yue") {
                for (i in 0 until n) {
                    val b = buckets[i]
                    if (b.startsWith("zh") && b != "zh-yue") {
                        val dist = abs(i - saved.trackIndex)
                        if (dist < bestDist) {
                            bestDist = dist
                            best = i
                        }
                    }
                }
                if (best >= 0) return best
            }
        }

        // 4. Same-position index fallback when track ordering stays consistent across episodes.
        return if (saved.trackIndex in 0 until n) saved.trackIndex else -1
    }

    @JvmStatic
    fun parseMap(rawJson: String?): MutableMap<String, SubtitlePreferenceStore.Selection> {
        val out = LinkedHashMap<String, SubtitlePreferenceStore.Selection>()
        if (rawJson.isNullOrBlank()) return out
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val k = o.optString("k", "")
                if (k.isEmpty()) continue
                val sel = SubtitlePreferenceStore.Selection.fromJson(o)
                if (sel != null) out[k] = sel
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun serializeMap(map: MutableMap<String, SubtitlePreferenceStore.Selection>): String {
        while (map.size > SubtitlePreferenceStore.MAX_ENTRIES) {
            val it = map.keys.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
        val arr = JSONArray()
        for ((k, v) in map) {
            try {
                arr.put(v.toJson(k))
            } catch (_: Exception) {
            }
        }
        return arr.toString()
    }

    @JvmStatic
    fun parseExternalMap(json: String?): LinkedHashMap<String, SubtitlePreferenceStore.ExternalBinding> {
        val map = LinkedHashMap<String, SubtitlePreferenceStore.ExternalBinding>()
        if (json.isNullOrBlank()) return map
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val k = o.optString("k", "").trim()
                if (k.isEmpty()) continue
                val b = SubtitlePreferenceStore.ExternalBinding.fromJson(o)
                if (b != null) map[k] = b
            }
        } catch (_: Throwable) {
        }
        return map
    }

    @JvmStatic
    fun serializeExternalMap(
        map: LinkedHashMap<String, SubtitlePreferenceStore.ExternalBinding>,
        includeLocalPath: Boolean,
    ): String {
        val arr = JSONArray()
        var count = 0
        for ((k, v) in map) {
            if (count >= SubtitlePreferenceStore.MAX_EXTERNAL_BINDINGS) break
            try {
                arr.put(v.toJson(k, includeLocalPath))
                count++
            } catch (_: Throwable) {
            }
        }
        return arr.toString()
    }

    @JvmStatic
    fun putExternalBinding(
        json: String?,
        siteKey: String?,
        videoKey: String?,
        binding: SubtitlePreferenceStore.ExternalBinding?,
    ): String {
        val k = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (k.isEmpty() || binding == null) return json ?: "[]"
        val oldMap = parseExternalMap(json)
        oldMap.remove(k)
        val out = LinkedHashMap<String, SubtitlePreferenceStore.ExternalBinding>(oldMap.size + 1)
        out[k] = binding
        out.putAll(oldMap)
        return serializeExternalMap(out, true)
    }

    @JvmStatic
    fun removeExternalBinding(json: String?, siteKey: String?, videoKey: String?): String {
        val k = SubtitlePreferenceStore.recordKey(siteKey, videoKey)
        if (k.isEmpty()) return json ?: "[]"
        val map = parseExternalMap(json)
        map.remove(k)
        return serializeExternalMap(map, true)
    }

    @JvmStatic
    fun exportSyncableExternalBindings(localJson: String?): JSONArray {
        val map = parseExternalMap(localJson)
        val arr = JSONArray()
        var count = 0
        for ((k, b) in map) {
            if (count >= SubtitlePreferenceStore.MAX_EXTERNAL_BINDINGS) break
            if (b.url.isEmpty()) continue
            try {
                arr.put(b.toJson(k, false))
                count++
            } catch (_: Throwable) {
            }
        }
        return arr
    }

    @JvmStatic
    fun mergeExternalBindingsJson(localJson: String?, remoteArr: JSONArray?): String {
        val merged = parseExternalMap(localJson)
        if (remoteArr != null) {
            for (i in 0 until remoteArr.length()) {
                val o = remoteArr.optJSONObject(i) ?: continue
                val k = o.optString("k", "").trim()
                if (k.isEmpty()) continue
                val remote = SubtitlePreferenceStore.ExternalBinding.fromJson(o) ?: continue
                if (remote.url.isEmpty()) continue
                val local = merged[k]
                if (local == null || remote.updatedAt > local.updatedAt) {
                    val preservedPath =
                        if (local != null && remote.url == local.url) local.localPath else ""
                    merged[k] =
                        SubtitlePreferenceStore.ExternalBinding(
                            remote.title,
                            remote.provider,
                            remote.url,
                            remote.format,
                            remote.langLabel,
                            preservedPath,
                            remote.delayMs,
                            remote.updatedAt,
                        )
                }
            }
        }
        return serializeExternalMap(merged, true)
    }
}
