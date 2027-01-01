// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Per-series subtitle & audio track memory and smart first-open auto-selection keyed by
 * `(siteKey, videoKey)`.
 *
 * When a user picks a subtitle or audio track (or explicitly turns subtitles off) on one episode
 * of a series, subsequent episodes of the same series automatically match and apply that choice by
 * exact label, episode-number-stripped template, language/script bucket, or track index fallback.
 *
 * When no series memory exists yet, [pickBestSubtitleTrack] and [pickBestAudioTrack] automatically
 * select the best Chinese subtitle and clean playable audio track so users do not have to adjust
 * tracks manually on every new drama or MKV release.
 *
 * In Privacy Space, records stay strictly in memory for the current session and are cleared on
 * exit.
 */
internal object SubtitlePreferenceStore {
    const val MAX_ENTRIES = 300
    const val AUDIO_PREF_SMART = 0
    const val AUDIO_PREF_CHINESE = 1
    const val AUDIO_PREF_ORIGINAL = 2
    const val MAX_EXTERNAL_BINDINGS = 120

    private val PRIVATE_RECORDS = LinkedHashMap<String, Selection>()
    private val PRIVATE_AUDIO_RECORDS = LinkedHashMap<String, Selection>()
    private val PRIVATE_EXTERNAL_BINDINGS = LinkedHashMap<String, ExternalBinding>()

    class Selection {
        @JvmField val disabled: Boolean
        @JvmField val trackIndex: Int
        @JvmField val label: String
        @JvmField val template: String
        @JvmField val langBucket: String

        constructor(disabled: Boolean, trackIndex: Int, label: String?) {
            this.disabled = disabled
            this.trackIndex = if (disabled) -2 else maxOf(0, trackIndex)
            this.label = cleanLabel(label)
            this.template = normalizeTemplate(this.label)
            this.langBucket = detectLangBucket(this.label)
        }

        internal constructor(
            disabled: Boolean,
            trackIndex: Int,
            label: String?,
            template: String?,
            langBucket: String?
        ) {
            this.disabled = disabled
            this.trackIndex = if (disabled) -2 else maxOf(0, trackIndex)
            this.label = label ?: ""
            this.template = template ?: ""
            this.langBucket = langBucket ?: ""
        }

        @Throws(Exception::class)
        fun toJson(key: String?): JSONObject {
            val o = JSONObject()
            o.put("k", key)
            o.put("off", disabled)
            o.put("idx", trackIndex)
            o.put("lbl", label)
            o.put("tpl", template)
            o.put("lang", langBucket)
            return o
        }

        companion object {
            @JvmStatic
            fun fromJson(o: JSONObject?): Selection? {
                if (o == null) return null
                val off = o.optBoolean("off", false)
                val idx = o.optInt("idx", if (off) -2 else 0)
                val lbl = o.optString("lbl", "")
                val tpl = o.optString("tpl", normalizeTemplate(lbl))
                val lang = o.optString("lang", detectLangBucket(lbl))
                return Selection(off, idx, lbl, tpl, lang)
            }
        }
    }

    class ExternalBinding(
        title: String?,
        provider: String?,
        url: String?,
        format: String?,
        langLabel: String?,
        localPath: String?,
        @JvmField val delayMs: Long,
        updatedAt: Long
    ) {
        @JvmField val title: String = title?.trim().orEmpty()
        @JvmField val provider: String = provider?.trim().orEmpty()
        @JvmField val url: String = url?.trim().orEmpty()
        @JvmField val format: String =
            format?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT) ?: "srt"
        @JvmField val langLabel: String = langLabel?.trim().orEmpty()
        @JvmField val localPath: String = localPath?.trim().orEmpty()
        @JvmField val updatedAt: Long = if (updatedAt > 0L) updatedAt else System.currentTimeMillis()

        constructor(
            title: String?,
            provider: String?,
            url: String?,
            format: String?,
            langLabel: String?,
            localPath: String?,
            updatedAt: Long
        ) : this(title, provider, url, format, langLabel, localPath, 0L, updatedAt)

        fun withDelay(newDelayMs: Long): ExternalBinding =
            ExternalBinding(
                title, provider, url, format, langLabel, localPath, newDelayMs, System.currentTimeMillis()
            )

        @Throws(Exception::class)
        fun toJson(key: String?, includeLocalPath: Boolean): JSONObject {
            val o = JSONObject()
            o.put("k", key)
            o.put("t", title)
            o.put("p", provider)
            o.put("u", url)
            o.put("f", format)
            o.put("l", langLabel)
            if (delayMs != 0L) o.put("dm", delayMs)
            if (includeLocalPath && localPath.isNotEmpty()) o.put("lp", localPath)
            o.put("ts", updatedAt)
            return o
        }

        companion object {
            @JvmStatic
            fun fromJson(o: JSONObject?): ExternalBinding? {
                if (o == null) return null
                val title = o.optString("t", "")
                val provider = o.optString("p", "")
                val url = o.optString("u", "")
                val format = o.optString("f", "srt")
                val langLabel = o.optString("l", "")
                val localPath = o.optString("lp", "")
                val dm = o.optLong("dm", 0L)
                val ts = o.optLong("ts", 0L)
                if (url.isEmpty() && localPath.isEmpty()) return null
                return ExternalBinding(title, provider, url, format, langLabel, localPath, dm, ts)
            }
        }
    }

    @JvmStatic
    fun recordKey(siteKey: String?, videoKey: String?): String =
        VideoSkipStore.recordKey(siteKey, videoKey)

    @JvmStatic
    fun cleanLabel(raw: String?): String = KinoSubtitleTrackPolicy.cleanLabel(raw)

    /** Removes episode numbers so e.g. `Show.S01E01.chs.ass` matches `Show.S01E02.chs.ass`. */
    @JvmStatic
    fun normalizeTemplate(rawLabel: String?): String =
        KinoSubtitleTrackPolicy.normalizeTemplate(rawLabel)

    @JvmStatic
    fun detectLangBucket(rawLabel: String?): String =
        KinoSubtitleTrackPolicy.detectLangBucket(rawLabel)

    @JvmStatic
    fun isCommentaryOrAdTrack(rawLabel: String?): Boolean =
        KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(rawLabel)

    @JvmStatic
    fun isForcedSubtitle(rawLabel: String?): Boolean =
        KinoSubtitleTrackPolicy.isForcedSubtitle(rawLabel)

    @JvmStatic
    fun isSdhSubtitle(rawLabel: String?): Boolean =
        KinoSubtitleTrackPolicy.isSdhSubtitle(rawLabel)

    /**
     * Automatically chooses the best Chinese subtitle track on first open when the user has not yet
     * saved a per-series preference.
     *
     * @return target track index to select, or `-1` if no better Chinese track should be forced.
     */
    @JvmStatic
    fun pickBestSubtitleTrack(trackLabels: List<String>?): Int {
        if (trackLabels.isNullOrEmpty()) return -1
        var bestIdx = -1
        var bestScore = Int.MIN_VALUE
        var selectedIdx = -1
        var selectedScore = Int.MIN_VALUE

        for (i in trackLabels.indices) {
            val raw = trackLabels[i]
            val selected = raw != null && raw.trim().startsWith("✓")
            val clean = cleanLabel(raw)
            val lowerClean = clean.lowercase(Locale.ROOT)
            val bucket = detectLangBucket(clean)
            var score = when (bucket) {
                "zh-hans-bi" -> 135
                "zh-hans" -> 115
                "zh-hant-bi" -> 102
                "zh" -> 95
                "zh-hant" -> 88
                else -> if (clean.contains("外挂") ||
                    lowerClean.endsWith(".srt") ||
                    lowerClean.endsWith(".ass") ||
                    lowerClean.endsWith(".vtt")
                ) {
                    // External subtitles bundled with a source are almost always intended for display.
                    if (bucket.isEmpty()) 70 else 15
                } else {
                    0
                }
            }
            if (score > 0) {
                if (clean.contains("外挂") || lowerClean.contains("external")) {
                    score += 12
                }
                if (isCommentaryOrAdTrack(clean)) score -= 85
                if (isForcedSubtitle(clean)) score -= 40
                if (isSdhSubtitle(clean)) score -= 22
            }
            if (selected) {
                selectedIdx = i
                selectedScore = score
            }
            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        if (bestIdx < 0 || bestScore < 40) return -1
        if (selectedIdx == bestIdx) return -1
        // If a clean Chinese track is already selected and nearly tied, avoid unnecessary switch.
        if (selectedIdx >= 0 && selectedScore >= 85 && bestScore - selectedScore < 15) {
            return -1
        }
        return bestIdx
    }

    /**
     * Automatically chooses the best audio track on first open when the user has not saved a
     * per-series audio override.
     *
     * @param audioPrefMode [AUDIO_PREF_SMART], [AUDIO_PREF_CHINESE], or [AUDIO_PREF_ORIGINAL].
     * @return track index to select, or `-1` to keep the player's current selection.
     */
    @JvmStatic
    @JvmOverloads
    fun pickBestAudioTrack(
        trackLabels: List<String>?,
        audioPrefMode: Int,
        expectedOriginalLanguages: List<String> = emptyList(),
    ): Int {
        if (trackLabels.isNullOrEmpty()) return -1
        val n = trackLabels.size
        var selectedIdx = -1
        for (i in 0 until n) {
            val raw = trackLabels[i]
            if (raw != null && raw.trim().startsWith("✓")) {
                selectedIdx = i
                break
            }
        }
        if (n == 1) {
            return if (selectedIdx == 0) -1 else 0
        }

        val selectedUnwanted =
            selectedIdx >= 0 && isCommentaryOrAdTrack(trackLabels[selectedIdx])

        if (audioPrefMode == AUDIO_PREF_CHINESE) {
            val bestZh = findBestMandarinOrChineseAudio(trackLabels)
            if (bestZh >= 0 && bestZh != selectedIdx) return bestZh
            if (selectedIdx < 0 || selectedUnwanted) {
                val clean = findFirstCleanAudio(trackLabels)
                return if (clean != selectedIdx) clean else -1
            }
            return -1
        }

        if (audioPrefMode == AUDIO_PREF_ORIGINAL) {
            if (selectedIdx < 0 || selectedUnwanted) {
                val clean = findFirstCleanAudio(trackLabels)
                return if (clean != selectedIdx) clean else -1
            }
            return -1
        }

        // AUDIO_PREF_SMART:
        // Use KinoOriginalAudioPolicy (TMDB original_language + region metadata + ISO-639-1/2B/2T
        // normalization) so foreign films never default to an English/Chinese dub or commentary track.
        val smartIdx = KinoOriginalAudioPolicy.pickBestSmartAudioIndex(
            trackLabels = trackLabels,
            expectedOriginalLanguages = expectedOriginalLanguages,
            selectedIdx = selectedIdx,
        )
        if (smartIdx >= 0) return smartIdx
        if (selectedIdx < 0 || selectedUnwanted) {
            val clean = findFirstCleanAudio(trackLabels)
            return if (clean != selectedIdx) clean else -1
        }
        return -1
    }

    private fun findBestMandarinOrChineseAudio(trackLabels: List<String>): Int =
        KinoSubtitleTrackAndBindingSupport.findBestMandarinOrChineseAudio(trackLabels)

    private fun findFirstCleanAudio(trackLabels: List<String>): Int {
        for (i in trackLabels.indices) {
            if (!isCommentaryOrAdTrack(trackLabels[i])) return i
        }
        return if (trackLabels.isEmpty()) -1 else 0
    }

    /**
     * Resolves the track index to select on the next episode.
     *
     * @return `-2` to disable subtitles, `>= 0` for a matched track index, or `-1` when no
     *     preference applies.
     */
    @JvmStatic
    fun matchTrackIndex(saved: Selection?, trackLabels: List<String>?): Int =
        KinoSubtitleTrackAndBindingSupport.matchTrackIndex(saved, trackLabels)

    private fun parseMap(rawJson: String?): MutableMap<String, Selection> =
        KinoSubtitleTrackAndBindingSupport.parseMap(rawJson)

    private fun serializeMap(map: MutableMap<String, Selection>): String =
        KinoSubtitleTrackAndBindingSupport.serializeMap(map)

    @JvmStatic
    fun read(rawJson: String?, siteKey: String?, videoKey: String?): Selection? {
        val key = recordKey(siteKey, videoKey)
        if (key.isEmpty()) return null
        return parseMap(rawJson)[key]
    }

    @JvmStatic
    fun write(rawJson: String?, siteKey: String?, videoKey: String?, selection: Selection?): String {
        val key = recordKey(siteKey, videoKey)
        if (key.isEmpty() || selection == null) {
            return rawJson ?: "[]"
        }
        val map = parseMap(rawJson)
        map.remove(key)
        map[key] = selection
        return serializeMap(map)
    }

    @JvmStatic
    fun remove(rawJson: String?, siteKey: String?, videoKey: String?): String {
        val key = recordKey(siteKey, videoKey)
        if (key.isEmpty()) return rawJson ?: "[]"
        val map = parseMap(rawJson)
        if (map.remove(key) == null) return rawJson ?: "[]"
        return serializeMap(map)
    }

    private fun <V> putBounded(map: LinkedHashMap<String, V>, key: String, value: V, limit: Int) {
        map.remove(key)
        map[key] = value
        while (map.size > limit) {
            val it = map.keys.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
    }

    @JvmStatic
    @Synchronized
    fun getPrivate(siteKey: String?, videoKey: String?): Selection? {
        val key = recordKey(siteKey, videoKey)
        return if (key.isEmpty()) null else PRIVATE_RECORDS[key]
    }

    @JvmStatic
    @Synchronized
    fun setPrivate(siteKey: String?, videoKey: String?, selection: Selection?) {
        val key = recordKey(siteKey, videoKey)
        if (key.isEmpty() || selection == null) return
        putBounded(PRIVATE_RECORDS, key, selection, MAX_ENTRIES)
    }

    @JvmStatic
    @Synchronized
    fun getPrivateAudio(siteKey: String?, videoKey: String?): Selection? {
        val key = recordKey(siteKey, videoKey)
        return if (key.isEmpty()) null else PRIVATE_AUDIO_RECORDS[key]
    }

    @JvmStatic
    @Synchronized
    fun setPrivateAudio(siteKey: String?, videoKey: String?, selection: Selection?) {
        val key = recordKey(siteKey, videoKey)
        if (key.isEmpty() || selection == null) return
        putBounded(PRIVATE_AUDIO_RECORDS, key, selection, MAX_ENTRIES)
    }

    @JvmStatic
    @Synchronized
    fun removePrivateAudio(siteKey: String?, videoKey: String?) {
        val key = recordKey(siteKey, videoKey)
        if (key.isNotEmpty()) PRIVATE_AUDIO_RECORDS.remove(key)
    }

    @JvmStatic
    @Synchronized
    fun clearPrivateRecords() {
        PRIVATE_RECORDS.clear()
        PRIVATE_AUDIO_RECORDS.clear()
    }

    @JvmStatic
    @Synchronized
    fun getPrivateExternalBinding(siteKey: String?, videoKey: String?): ExternalBinding? =
        PRIVATE_EXTERNAL_BINDINGS[recordKey(siteKey, videoKey)]

    @JvmStatic
    @Synchronized
    fun setPrivateExternalBinding(siteKey: String?, videoKey: String?, b: ExternalBinding?) {
        val k = recordKey(siteKey, videoKey)
        if (k.isEmpty()) return
        if (b == null) {
            PRIVATE_EXTERNAL_BINDINGS.remove(k)
        } else {
            putBounded(PRIVATE_EXTERNAL_BINDINGS, k, b, MAX_EXTERNAL_BINDINGS)
        }
    }

    @JvmStatic
    @Synchronized
    fun clearPrivateExternalBindings() {
        PRIVATE_EXTERNAL_BINDINGS.clear()
    }

    @JvmStatic
    fun getExternalBinding(json: String?, siteKey: String?, videoKey: String?): ExternalBinding? {
        val k = recordKey(siteKey, videoKey)
        if (k.isEmpty()) return null
        return KinoSubtitleTrackAndBindingSupport.parseExternalMap(json)[k]
    }

    @JvmStatic
    fun putExternalBinding(
        json: String?,
        siteKey: String?,
        videoKey: String?,
        b: ExternalBinding?
    ): String = KinoSubtitleTrackAndBindingSupport.putExternalBinding(json, siteKey, videoKey, b)

    @JvmStatic
    fun removeExternalBinding(json: String?, siteKey: String?, videoKey: String?): String =
        KinoSubtitleTrackAndBindingSupport.removeExternalBinding(json, siteKey, videoKey)

    @JvmStatic
    fun exportSyncableExternalBindings(localJson: String?): JSONArray =
        KinoSubtitleTrackAndBindingSupport.exportSyncableExternalBindings(localJson)

    @JvmStatic
    fun mergeExternalBindingsJson(localJson: String?, remoteArr: JSONArray?): String =
        KinoSubtitleTrackAndBindingSupport.mergeExternalBindingsJson(localJson, remoteArr)
}
