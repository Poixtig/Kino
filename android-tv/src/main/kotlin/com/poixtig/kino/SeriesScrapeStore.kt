// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.scrape.KinoSeriesScrapeStoreCodecSupport

import android.content.Context
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.min
import org.json.JSONException
import org.json.JSONObject

/**
 * Persistent per-series scraping overrides (stored in its own `series_scrape_overrides`
 * SharedPreferences file so [Prefs.KEYS] stays untouched). Applies across ALL sources:
 * subscription CMS/plugins, cloud drives, AList, Emby, and local USB hard drives.
 */
public object SeriesScrapeStore {
    private const val PREF_FILE: String = "series_scrape_overrides"
    private const val PREF_KEY: String = "records_v1"
    private const val MAX_ENTRIES: Int = 300

    public class OverrideRecord {
        @JvmField var key: String = ""
        @JvmField var matchedTitle: String = ""
        @JvmField var metadataSource: String = ""
        @JvmField var subjectId: String = ""
        @JvmField var posterUrl: String = ""
        @JvmField var backdropUrl: String = ""
        @JvmField var logoUrl: String = ""
        // 0.7.6 checked the language, but did not check the public regional gallery.
        internal var previousScreenedLogoUrl: String = ""
        internal var loadedBinding: OverrideRecord? = null
        // Pre-0.7.6 bindings stored automatic picks without a language check.
        internal var legacyLogoUrl: String = ""
        internal var logoOwnerKey: String = ""
        @JvmField var synopsis: String = ""
        @JvmField var year: String = ""
        @JvmField var doubanScore: Double = 0.0
        @JvmField var totalEpisodes: Int = 0
        @JvmField var episodeOffset: Int = 0
        @JvmField var sortByScrapedEpisode: Boolean = false
        @JvmField var sortPreferenceExplicit: Boolean = false
        @JvmField var hideSpecials: Boolean = false
        @JvmField var preferRawEpisodeNames: Boolean = false
        @JvmField var danmuTitleOverride: String = ""
        @JvmField var danmuAnimeId: String = ""
        @JvmField var danmuOrigin: String = ""
        @JvmField var updatedAt: Long = 0L
        @JvmField val episodeNumberOverrides: MutableMap<Int, Int> = LinkedHashMap()
        @JvmField val officialEpisodeTitles: MutableMap<Int, String> = LinkedHashMap()
        @JvmField val danmuEpisodeIdOverrides: MutableMap<Int, String> = LinkedHashMap()

        fun isEmpty(): Boolean =
            matchedTitle.isEmpty() &&
                posterUrl.isEmpty() &&
                backdropUrl.isEmpty() &&
                logoUrl.isEmpty() &&
                previousScreenedLogoUrl.isEmpty() &&
                legacyLogoUrl.isEmpty() &&
                synopsis.isEmpty() &&
                episodeOffset == 0 &&
                !sortPreferenceExplicit &&
                !hideSpecials &&
                !preferRawEpisodeNames &&
                danmuTitleOverride.isEmpty() &&
                danmuAnimeId.isEmpty() &&
                episodeNumberOverrides.isEmpty() &&
                officialEpisodeTitles.isEmpty() &&
                danmuEpisodeIdOverrides.isEmpty()

        fun copy(): OverrideRecord {
            val c = OverrideRecord()
            c.key = key
            c.matchedTitle = matchedTitle
            c.metadataSource = metadataSource
            c.subjectId = subjectId
            c.posterUrl = posterUrl
            c.backdropUrl = backdropUrl
            c.logoUrl = logoUrl
            c.previousScreenedLogoUrl = previousScreenedLogoUrl
            c.loadedBinding = loadedBinding
            c.legacyLogoUrl = legacyLogoUrl
            c.logoOwnerKey = logoOwnerKey
            c.synopsis = synopsis
            c.year = year
            c.doubanScore = doubanScore
            c.totalEpisodes = totalEpisodes
            c.episodeOffset = episodeOffset
            c.sortByScrapedEpisode = sortByScrapedEpisode
            c.sortPreferenceExplicit = sortPreferenceExplicit
            c.hideSpecials = hideSpecials
            c.preferRawEpisodeNames = preferRawEpisodeNames
            c.danmuTitleOverride = danmuTitleOverride
            c.danmuAnimeId = danmuAnimeId
            c.danmuOrigin = danmuOrigin
            c.updatedAt = updatedAt
            c.episodeNumberOverrides.putAll(episodeNumberOverrides)
            c.officialEpisodeTitles.putAll(officialEpisodeTitles)
            c.danmuEpisodeIdOverrides.putAll(danmuEpisodeIdOverrides)
            return c
        }

        @Throws(JSONException::class)
        fun toJson(): JSONObject {
            val obj = JSONObject()
            obj.put("key", key)
            if (matchedTitle.isNotEmpty()) obj.put("matchedTitle", matchedTitle)
            if (metadataSource.isNotEmpty()) obj.put("metadataSource", metadataSource)
            if (subjectId.isNotEmpty()) obj.put("subjectId", subjectId)
            if (posterUrl.isNotEmpty()) obj.put("posterUrl", posterUrl)
            if (backdropUrl.isNotEmpty()) obj.put("backdropUrl", backdropUrl)
            if (logoUrl.isNotEmpty()) obj.put("catalogTitleLogoUrl", logoUrl)
            if (previousScreenedLogoUrl.isNotEmpty()) {
                obj.put("screenedTitleLogoUrl", previousScreenedLogoUrl)
            }
            if (legacyLogoUrl.isNotEmpty()) obj.put("logoUrl", legacyLogoUrl)
            if (logoOwnerKey.isNotEmpty()) obj.put("logoOwnerKey", logoOwnerKey)
            if (synopsis.isNotEmpty()) obj.put("synopsis", synopsis)
            if (year.isNotEmpty()) obj.put("year", year)
            if (doubanScore > 0) obj.put("doubanScore", doubanScore)
            if (totalEpisodes > 0) obj.put("totalEpisodes", totalEpisodes)
            if (episodeOffset != 0) obj.put("episodeOffset", episodeOffset)
            if (sortPreferenceExplicit) {
                obj.put("sortByScrapedEpisode", sortByScrapedEpisode)
                obj.put("sortPreferenceExplicit", true)
            }
            if (hideSpecials) obj.put("hideSpecials", true)
            if (preferRawEpisodeNames) obj.put("preferRawEpisodeNames", true)
            if (danmuTitleOverride.isNotEmpty()) obj.put("danmuTitleOverride", danmuTitleOverride)
            if (danmuAnimeId.isNotEmpty()) obj.put("danmuAnimeId", danmuAnimeId)
            if (danmuOrigin.isNotEmpty()) obj.put("danmuOrigin", danmuOrigin)
            obj.put("updatedAt", updatedAt)
            if (episodeNumberOverrides.isNotEmpty()) {
                val map = JSONObject()
                for ((k, v) in episodeNumberOverrides) {
                    map.put(k.toString(), v)
                }
                obj.put("episodeNumberOverrides", map)
            }
            if (officialEpisodeTitles.isNotEmpty()) {
                val map = JSONObject()
                for ((k, v) in officialEpisodeTitles) {
                    map.put(k.toString(), v)
                }
                obj.put("officialEpisodeTitles", map)
            }
            if (danmuEpisodeIdOverrides.isNotEmpty()) {
                val map = JSONObject()
                for ((k, v) in danmuEpisodeIdOverrides) {
                    map.put(k.toString(), v)
                }
                obj.put("danmuEpisodeIdOverrides", map)
            }
            return obj
        }

        companion object {
            @JvmStatic
            fun fromJson(key: String?, obj: JSONObject?): OverrideRecord? {
                if (obj == null) return null
                val r = OverrideRecord()
                r.key = safeStr(obj, "key", key ?: "")
                r.matchedTitle = safeStr(obj, "matchedTitle", "")
                r.metadataSource = safeStr(obj, "metadataSource", "")
                r.subjectId = safeStr(obj, "subjectId", "")
                r.posterUrl = safeStr(obj, "posterUrl", "")
                r.backdropUrl = safeStr(obj, "backdropUrl", "")
                r.logoUrl = safeStr(obj, "catalogTitleLogoUrl", "")
                r.previousScreenedLogoUrl =
                    if (r.logoUrl.isEmpty()) safeStr(obj, "screenedTitleLogoUrl", "") else ""
                r.legacyLogoUrl = safeStr(obj, "logoUrl", "")
                r.logoOwnerKey = safeStr(obj, "logoOwnerKey", "")
                r.synopsis = safeStr(obj, "synopsis", "")
                r.year = safeStr(obj, "year", "")
                r.doubanScore = obj.optDouble("doubanScore", 0.0)
                if (r.doubanScore.isNaN()) r.doubanScore = 0.0
                r.totalEpisodes = max(0, obj.optInt("totalEpisodes", 0))
                r.episodeOffset = max(-500, min(500, obj.optInt("episodeOffset", 0)))
                r.sortPreferenceExplicit = obj.optBoolean("sortPreferenceExplicit", false)
                r.sortByScrapedEpisode = obj.optBoolean("sortByScrapedEpisode", false)
                r.hideSpecials = obj.optBoolean("hideSpecials", false)
                r.preferRawEpisodeNames = obj.optBoolean("preferRawEpisodeNames", false)
                r.danmuTitleOverride = safeStr(obj, "danmuTitleOverride", "")
                r.danmuAnimeId = safeStr(obj, "danmuAnimeId", "")
                r.danmuOrigin = safeStr(obj, "danmuOrigin", "")
                r.updatedAt = obj.optLong("updatedAt", 0L)

                val epOv = obj.optJSONObject("episodeNumberOverrides")
                if (epOv != null) {
                    val it = epOv.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        try {
                            val idx = k.toInt()
                            val v = epOv.optInt(k, -1)
                            if (idx >= 0 && v > 0) r.episodeNumberOverrides[idx] = v
                        } catch (_: NumberFormatException) {
                        }
                    }
                }
                val titles = obj.optJSONObject("officialEpisodeTitles")
                if (titles != null) {
                    val it = titles.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        try {
                            val epNum = k.toInt()
                            val title = safeStr(titles, k, "")
                            if (epNum > 0 && title.isNotEmpty()) {
                                r.officialEpisodeTitles[epNum] = title
                            }
                        } catch (_: NumberFormatException) {
                        }
                    }
                }
                val epDanmu = obj.optJSONObject("danmuEpisodeIdOverrides")
                if (epDanmu != null) {
                    val it = epDanmu.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        try {
                            val epIdx = k.toInt()
                            val bound = safeStr(epDanmu, k, "")
                            if (epIdx >= 0 && bound.isNotEmpty()) {
                                r.danmuEpisodeIdOverrides[epIdx] = bound
                            }
                        } catch (_: NumberFormatException) {
                        }
                    }
                }
                return r
            }
        }
    }

    private val LOCK = Any()
    private var cache: LinkedHashMap<String, OverrideRecord>? = null

    @JvmStatic
    fun primaryKey(siteKey: String?, videoId: String?): String =
        KinoSeriesScrapeStoreCodecSupport.primaryKey(siteKey, videoId)

    @JvmStatic
    fun titleKey(title: String?): String = KinoSeriesScrapeStoreCodecSupport.titleKey(title)

    @JvmStatic
    fun load(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?
    ): OverrideRecord? = load(context, siteKey, videoId, title, "")

    @JvmStatic
    fun load(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        year: String?
    ): OverrideRecord? {
        if (context == null) return null
        synchronized(LOCK) {
            val map = ensureLoadedLocked(context)
            val pk = primaryKey(siteKey, videoId)
            var found = if (pk.isEmpty()) null else map[pk]
            if (found != null) {
                val copy = found.copy()
                copy.loadedBinding = found
                return copy
            }
            val cleanSite = siteKey?.trim() ?: ""
            val cleanVid = videoId?.trim() ?: ""
            if (cleanSite.isEmpty() && cleanVid.isNotEmpty()) {
                val suffix = "::$cleanVid"
                var byId: OverrideRecord? = null
                var ambiguous = false
                for ((k, v) in map) {
                    if (k.startsWith("item:") && k.endsWith(suffix)) {
                        if (byId != null) ambiguous = true
                        byId = v
                    }
                }
                if (byId != null) {
                    val copy = byId.copy()
                    copy.legacyLogoUrl = ""
                    copy.previousScreenedLogoUrl = ""
                    if (ambiguous) copy.logoUrl = ""
                    return copy
                }
            }
            val tk = titleKey(title)
            found = if (tk.isEmpty()) null else map[tk]
            if (found == null) return null
            // Guard against cross-season pollution (e.g. switching from S01 to S02 in Seasons picker)
            val reqSeason = TvSeriesScraper.parseScrapeQuery(title).seasonNumber
            val foundSeason = TvSeriesScraper.parseScrapeQuery(found.matchedTitle).seasonNumber
            if (reqSeason != foundSeason && (reqSeason >= 2 || foundSeason >= 2)) {
                return null
            }
            val reqYearGuard = DoubanScoreRepository.extractYear(year)
            val foundYearGuard = DoubanScoreRepository.extractYear(found.year)
            if (reqYearGuard.isNotEmpty() &&
                foundYearGuard.isNotEmpty() &&
                reqYearGuard != foundYearGuard
            ) {
                return null
            }
            val copy = found.copy()
            copy.legacyLogoUrl = ""
            copy.previousScreenedLogoUrl = ""
            val owner = map[copy.logoOwnerKey]
            val requestedYear = DoubanScoreRepository.extractYear(year)
            if (owner == null ||
                requestedYear.isEmpty() ||
                requestedYear != DoubanScoreRepository.extractYear(owner.year) ||
                owner.logoUrl != copy.logoUrl
            ) {
                copy.logoUrl = ""
            }
            return copy
        }
    }

    @JvmStatic
    fun previousScreenedLogo(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        year: String?
    ): String {
        val pk = primaryKey(siteKey, videoId)
        if (context == null || pk.isEmpty()) return ""
        synchronized(LOCK) {
            val map = ensureLoadedLocked(context)
            val record = map[pk]
            if (record == null ||
                record.previousScreenedLogoUrl.isEmpty() ||
                !matchesLogoBindingLocked(map, record, title, year)
            ) {
                return ""
            }
            return record.previousScreenedLogoUrl
        }
    }

    private fun matchesLogoBindingLocked(
        map: LinkedHashMap<String, OverrideRecord>,
        record: OverrideRecord,
        title: String?,
        year: String?
    ): Boolean {
        val requested = titleKey(title)
        val requestedYear = DoubanScoreRepository.extractYear(year)
        val boundYear = DoubanScoreRepository.extractYear(record.year)
        if (requested.isEmpty() ||
            (requestedYear.isNotEmpty() && boundYear.isNotEmpty() && requestedYear != boundYear)
        ) {
            return false
        }
        if (requested == titleKey(record.matchedTitle)) return true
        // 0.7.6 wrote a separate raw-title index for aliases and artwork-only bindings.
        val alias = map[requested]
        return alias != null &&
            record.previousScreenedLogoUrl.isNotEmpty() &&
            record.previousScreenedLogoUrl == alias.previousScreenedLogoUrl &&
            (alias.matchedTitle.isEmpty() || record.matchedTitle == alias.matchedTitle)
    }

    // Only the resolver supplies screenedUrl after selecting an image for the work. An
    // unlabelled pre-0.7.6 URL can graduate only if it is the exact independently selected URL.
    @JvmStatic
    fun confirmResolvedLogo(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        year: String?,
        screenedUrl: String?
    ) {
        val pk = primaryKey(siteKey, videoId)
        if (context == null || pk.isEmpty() || screenedUrl.isNullOrEmpty()) return
        synchronized(LOCK) {
            val map = ensureLoadedLocked(context)
            val record = map[pk]
            if (record == null || record.logoUrl.isNotEmpty()) return
            val legacyMatch = screenedUrl == record.legacyLogoUrl
            val previousMatch =
                record.previousScreenedLogoUrl.isNotEmpty() &&
                    matchesLogoBindingLocked(map, record, title, year)
            if (!legacyMatch && !previousMatch) return
            record.logoUrl = screenedUrl
            record.legacyLogoUrl = ""
            record.previousScreenedLogoUrl = ""
            syncTitleArtworkLocked(map, titleKey(title), record)
            syncTitleArtworkLocked(map, titleKey(record.matchedTitle), record)
            persistLocked(context, map)
        }
    }

    @JvmStatic
    fun save(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        record: OverrideRecord?
    ) {
        if (context == null || record == null) return
        var pk = primaryKey(siteKey, videoId)
        val tk = titleKey(title)
        if (pk.isEmpty()) pk = tk
        if (pk.isEmpty()) return
        var backdropChanged = false
        var prevMatchedTitle = ""
        var prevYear = ""
        synchronized(LOCK) {
            val map = ensureLoadedLocked(context)
            val prev = map[pk]
            val binding = record.loadedBinding
            if (binding != null && pk == binding.key && !sameWork(prev, binding)) return
            if (prev != null) {
                prevMatchedTitle = prev.matchedTitle
                prevYear = prev.year
            }
            if (record.isEmpty()) {
                backdropChanged = prev != null && prev.backdropUrl.isNotEmpty()
                map.remove(pk)
                if (tk.isNotEmpty() && tk != pk) map.remove(tk)
                val prevMtk = titleKey(prevMatchedTitle)
                if (prevMtk.isNotEmpty() && prevMtk != pk) map.remove(prevMtk)
            } else {
                val copy = record.copy()
                copy.loadedBinding = null
                val sameBinding = pk == record.key && sameWork(prev, copy)
                if (!sameBinding &&
                    prev != null &&
                    copy.logoUrl == prev.logoUrl &&
                    pk == record.key
                ) {
                    copy.logoUrl = ""
                }
                if (sameBinding &&
                    prev != null &&
                    prev.logoUrl.isNotEmpty() &&
                    (copy.previousScreenedLogoUrl.isNotEmpty() ||
                        copy.legacyLogoUrl == prev.logoUrl) &&
                    copy.logoUrl.isEmpty()
                ) {
                    copy.logoUrl = prev.logoUrl
                }
                if (!sameBinding || copy.logoUrl.isNotEmpty()) {
                    copy.legacyLogoUrl = ""
                    copy.previousScreenedLogoUrl = ""
                }
                copy.key = pk
                copy.updatedAt = System.currentTimeMillis()
                backdropChanged =
                    if (prev == null) copy.backdropUrl.isNotEmpty()
                    else prev.backdropUrl != copy.backdropUrl
                putLocked(map, pk, copy)
                if (!pk.startsWith("title:")) {
                    if (copy.backdropUrl.isNotEmpty() || copy.logoUrl.isNotEmpty()) {
                        syncTitleArtworkLocked(map, tk, copy)
                        syncTitleArtworkLocked(map, titleKey(copy.matchedTitle), copy)
                    } else if (prev != null &&
                        (prev.backdropUrl.isNotEmpty() || prev.logoUrl.isNotEmpty())
                    ) {
                        clearTitleArtworkLocked(map, tk)
                        clearTitleArtworkLocked(map, titleKey(prevMatchedTitle))
                    }
                }
            }
            persistLocked(context, map)
        }
        ImmersivePoster.clearBundleCache()
        if (backdropChanged) {
            val effectiveYear = record.year.ifEmpty { prevYear }
            val effectiveMatched = record.matchedTitle.ifEmpty { prevMatchedTitle }
            ImmersivePoster.evictWideArtworkCache(context, title, effectiveYear, effectiveMatched)
        }
    }

    private fun sameWork(left: OverrideRecord?, right: OverrideRecord?): Boolean =
        left != null &&
            right != null &&
            left.subjectId == right.subjectId &&
            left.metadataSource == right.metadataSource &&
            left.matchedTitle == right.matchedTitle &&
            left.year == right.year

    @JvmStatic
    fun saveArtworkOverride(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        backdropUrl: String?,
        logoUrl: String?
    ) {
        if (context == null) return
        val cleanBackdrop = backdropUrl?.trim() ?: ""
        val cleanLogo = logoUrl?.trim() ?: ""
        if (cleanBackdrop.isEmpty() && cleanLogo.isEmpty()) return
        val existing = load(context, siteKey, videoId, title)
        val rec = existing ?: OverrideRecord()
        var changed = false
        if (cleanBackdrop.isNotEmpty() && cleanBackdrop != rec.backdropUrl) {
            rec.backdropUrl = cleanBackdrop
            changed = true
        }
        if (cleanLogo.isNotEmpty() && cleanLogo != rec.logoUrl) {
            rec.logoUrl = cleanLogo
            changed = true
        }
        var needsTitleIndex = false
        val pk = primaryKey(siteKey, videoId)
        val tk = titleKey(title)
        if (pk.isNotEmpty() && tk.isNotEmpty()) {
            synchronized(LOCK) {
                val map = ensureLoadedLocked(context)
                val titleEntry = map[tk]
                if (titleEntry == null ||
                    (cleanBackdrop.isNotEmpty() && cleanBackdrop != titleEntry.backdropUrl) ||
                    (cleanLogo.isNotEmpty() && cleanLogo != titleEntry.logoUrl)
                ) {
                    needsTitleIndex = true
                }
            }
        }
        if (changed || needsTitleIndex) {
            save(context, siteKey, videoId, title, rec)
        }
    }

    @JvmStatic
    fun remove(context: Context?, siteKey: String?, videoId: String?, title: String?) {
        if (context == null) return
        var changed = false
        var prevMatchedTitle = ""
        var prevYear = ""
        synchronized(LOCK) {
            val map = ensureLoadedLocked(context)
            val pk = primaryKey(siteKey, videoId)
            val tk = titleKey(title)
            if (pk.isNotEmpty()) {
                val prev = map.remove(pk)
                if (prev != null) {
                    changed = true
                    prevMatchedTitle = prev.matchedTitle
                    prevYear = prev.year
                }
            }
            if (tk.isNotEmpty()) {
                val prevTitle = map.remove(tk)
                if (prevTitle != null) {
                    changed = true
                    if (prevMatchedTitle.isEmpty()) prevMatchedTitle = prevTitle.matchedTitle
                    if (prevYear.isEmpty()) prevYear = prevTitle.year
                }
            }
            val mtk = titleKey(prevMatchedTitle)
            if (mtk.isNotEmpty() && map.remove(mtk) != null) changed = true
            val cleanSite = siteKey?.trim() ?: ""
            val cleanVid = videoId?.trim() ?: ""
            if (cleanSite.isEmpty() && cleanVid.isNotEmpty()) {
                val suffix = "::$cleanVid"
                val it = map.entries.iterator()
                while (it.hasNext()) {
                    val e = it.next()
                    val k = e.key
                    if (k.startsWith("item:") && k.endsWith(suffix)) {
                        val v = e.value
                        if (prevMatchedTitle.isEmpty()) prevMatchedTitle = v.matchedTitle
                        if (prevYear.isEmpty()) prevYear = v.year
                        it.remove()
                        changed = true
                    }
                }
            }
            if (changed) persistLocked(context, map)
        }
        if (changed) {
            ImmersivePoster.clearBundleCache()
            ImmersivePoster.evictWideArtworkCache(context, title, prevYear, prevMatchedTitle)
        }
    }

    private fun putLocked(
        map: LinkedHashMap<String, OverrideRecord>,
        key: String,
        copy: OverrideRecord
    ) {
        map.remove(key)
        map[key] = copy
        while (map.size > MAX_ENTRIES) {
            val it = map.keys.iterator()
            if (!it.hasNext()) break
            it.next()
            it.remove()
        }
    }

    private fun syncTitleArtworkLocked(
        map: LinkedHashMap<String, OverrideRecord>,
        tk: String?,
        src: OverrideRecord?
    ) {
        if (tk.isNullOrEmpty() || src == null) return
        if (src.backdropUrl.isEmpty() && src.logoUrl.isEmpty()) return
        val existing = map[tk]
        val titleRec = existing?.copy() ?: OverrideRecord()
        titleRec.key = tk
        if (src.backdropUrl.isNotEmpty()) titleRec.backdropUrl = src.backdropUrl
        if (src.logoUrl.isNotEmpty() || src.key == titleRec.logoOwnerKey) {
            titleRec.logoUrl = src.logoUrl
            titleRec.previousScreenedLogoUrl = ""
            titleRec.logoOwnerKey = if (src.logoUrl.isEmpty()) "" else src.key
        }
        if (titleRec.matchedTitle.isEmpty() && src.matchedTitle.isNotEmpty()) {
            titleRec.matchedTitle = src.matchedTitle
        }
        if (titleRec.year.isEmpty() && src.year.isNotEmpty()) {
            titleRec.year = src.year
        }
        titleRec.updatedAt = System.currentTimeMillis()
        putLocked(map, tk, titleRec)
    }

    private fun clearTitleArtworkLocked(
        map: LinkedHashMap<String, OverrideRecord>,
        tk: String?
    ) {
        if (tk.isNullOrEmpty()) return
        val existing = map[tk] ?: return
        existing.backdropUrl = ""
        existing.logoUrl = ""
        existing.previousScreenedLogoUrl = ""
        existing.logoOwnerKey = ""
        existing.legacyLogoUrl = ""
        if (existing.isEmpty()) {
            map.remove(tk)
        } else {
            putLocked(map, tk, existing)
        }
    }

    @JvmStatic
    fun parseMapJson(raw: String?): Map<String, OverrideRecord> =
        KinoSeriesScrapeStoreCodecSupport.parseMapJson(raw)

    @JvmStatic
    fun serializeMapJson(map: Map<String, OverrideRecord>?): String =
        KinoSeriesScrapeStoreCodecSupport.serializeMapJson(map)

    private fun ensureLoadedLocked(context: Context): LinkedHashMap<String, OverrideRecord> {
        cache?.let { return it }
        val loaded = try {
            com.poixtig.kino.data.KinoSeriesScrapeRepository.loadAll(context)
        } catch (_: Throwable) {
            val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            LinkedHashMap(parseMapJson(sp.getString(PREF_KEY, "")))
        }
        cache = loaded
        return loaded
    }

    private fun persistLocked(context: Context, map: LinkedHashMap<String, OverrideRecord>) {
        try {
            com.poixtig.kino.data.KinoSeriesScrapeRepository.persistDiff(context, map)
        } catch (_: Throwable) {
            val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            sp.edit().putString(PREF_KEY, serializeMapJson(map)).apply()
        }
    }

    private fun safeStr(obj: JSONObject, key: String, fallback: String): String =
        com.poixtig.kino.core.KinoJsonCodec.optSafeString(obj, key, fallback)
}
