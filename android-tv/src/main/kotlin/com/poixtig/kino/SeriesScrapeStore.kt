// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.core.KinoJsonCodec
import com.poixtig.kino.data.KinoSeriesScrapeRepository
import com.poixtig.kino.scrape.KinoSeriesScrapeStoreCodecSupport
import org.json.JSONException
import org.json.JSONObject
import java.util.LinkedHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Persistent per-series metadata, artwork, episode-numbering, and danmu override store.
 *
 * Persists via [KinoSeriesScrapeRepository] with SharedPreferences fallback, bounded to
 * [MAX_ENTRIES] LRU records and synchronized with [ImmersivePoster] artwork caches.
 */
object SeriesScrapeStore {
    private const val PREF_FILE = "series_scrape_overrides"
    private const val PREF_KEY = "records_v1"
    private const val MAX_ENTRIES = 300

    class OverrideRecord {
        @JvmField var key: String = ""
        @JvmField var matchedTitle: String = ""
        @JvmField var metadataSource: String = ""
        @JvmField var subjectId: String = ""
        @JvmField var originalLanguage: String = ""
        @JvmField var contentRating: String = ""
        @JvmField var posterUrl: String = ""
        @JvmField var backdropUrl: String = ""
        @JvmField var logoUrl: String = ""
        internal var previousScreenedLogoUrl: String = ""
        internal var loadedBinding: OverrideRecord? = null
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

        fun copy(): OverrideRecord =
            OverrideRecord().also { dst ->
                dst.key = key
                dst.matchedTitle = matchedTitle
                dst.metadataSource = metadataSource
                dst.subjectId = subjectId
                dst.originalLanguage = originalLanguage
                dst.contentRating = contentRating
                dst.posterUrl = posterUrl
                dst.backdropUrl = backdropUrl
                dst.logoUrl = logoUrl
                dst.previousScreenedLogoUrl = previousScreenedLogoUrl
                dst.loadedBinding = loadedBinding
                dst.legacyLogoUrl = legacyLogoUrl
                dst.logoOwnerKey = logoOwnerKey
                dst.synopsis = synopsis
                dst.year = year
                dst.doubanScore = doubanScore
                dst.totalEpisodes = totalEpisodes
                dst.episodeOffset = episodeOffset
                dst.sortByScrapedEpisode = sortByScrapedEpisode
                dst.sortPreferenceExplicit = sortPreferenceExplicit
                dst.hideSpecials = hideSpecials
                dst.preferRawEpisodeNames = preferRawEpisodeNames
                dst.danmuTitleOverride = danmuTitleOverride
                dst.danmuAnimeId = danmuAnimeId
                dst.danmuOrigin = danmuOrigin
                dst.updatedAt = updatedAt
                dst.episodeNumberOverrides.putAll(episodeNumberOverrides)
                dst.officialEpisodeTitles.putAll(officialEpisodeTitles)
                dst.danmuEpisodeIdOverrides.putAll(danmuEpisodeIdOverrides)
            }

        @Throws(JSONException::class)
        fun toJson(): JSONObject =
            JSONObject().apply {
                put("key", key)
                if (matchedTitle.isNotEmpty()) put("matchedTitle", matchedTitle)
                if (metadataSource.isNotEmpty()) put("metadataSource", metadataSource)
                if (subjectId.isNotEmpty()) put("subjectId", subjectId)
                if (originalLanguage.isNotEmpty()) put("originalLanguage", originalLanguage)
                if (contentRating.isNotEmpty()) put("contentRating", contentRating)
                if (posterUrl.isNotEmpty()) put("posterUrl", posterUrl)
                if (backdropUrl.isNotEmpty()) put("backdropUrl", backdropUrl)
                if (logoUrl.isNotEmpty()) put("catalogTitleLogoUrl", logoUrl)
                if (previousScreenedLogoUrl.isNotEmpty()) {
                    put("screenedTitleLogoUrl", previousScreenedLogoUrl)
                }
                if (legacyLogoUrl.isNotEmpty()) put("logoUrl", legacyLogoUrl)
                if (logoOwnerKey.isNotEmpty()) put("logoOwnerKey", logoOwnerKey)
                if (synopsis.isNotEmpty()) put("synopsis", synopsis)
                if (year.isNotEmpty()) put("year", year)
                if (doubanScore > 0.0) put("doubanScore", doubanScore)
                if (totalEpisodes > 0) put("totalEpisodes", totalEpisodes)
                if (episodeOffset != 0) put("episodeOffset", episodeOffset)
                if (sortPreferenceExplicit) {
                    put("sortByScrapedEpisode", sortByScrapedEpisode)
                    put("sortPreferenceExplicit", true)
                }
                if (hideSpecials) put("hideSpecials", true)
                if (preferRawEpisodeNames) put("preferRawEpisodeNames", true)
                if (danmuTitleOverride.isNotEmpty()) put("danmuTitleOverride", danmuTitleOverride)
                if (danmuAnimeId.isNotEmpty()) put("danmuAnimeId", danmuAnimeId)
                if (danmuOrigin.isNotEmpty()) put("danmuOrigin", danmuOrigin)
                put("updatedAt", updatedAt)
                if (episodeNumberOverrides.isNotEmpty()) {
                    put("episodeNumberOverrides", JSONObject().apply {
                        for ((k, v) in episodeNumberOverrides) put(k.toString(), v)
                    })
                }
                if (officialEpisodeTitles.isNotEmpty()) {
                    put("officialEpisodeTitles", JSONObject().apply {
                        for ((k, v) in officialEpisodeTitles) put(k.toString(), v)
                    })
                }
                if (danmuEpisodeIdOverrides.isNotEmpty()) {
                    put("danmuEpisodeIdOverrides", JSONObject().apply {
                        for ((k, v) in danmuEpisodeIdOverrides) put(k.toString(), v)
                    })
                }
            }

        companion object {
            @JvmStatic
            fun fromJson(key: String?, obj: JSONObject?): OverrideRecord? {
                if (obj == null) return null
                val rec = OverrideRecord().apply {
                    this.key = optStr(obj, "key", key ?: "")
                    matchedTitle = optStr(obj, "matchedTitle", "")
                    metadataSource = optStr(obj, "metadataSource", "")
                    subjectId = optStr(obj, "subjectId", "")
                    originalLanguage = optStr(obj, "originalLanguage", "")
                    contentRating = optStr(obj, "contentRating", "")
                    posterUrl = optStr(obj, "posterUrl", "")
                    backdropUrl = optStr(obj, "backdropUrl", "")
                    logoUrl = optStr(obj, "catalogTitleLogoUrl", "")
                    previousScreenedLogoUrl =
                        if (logoUrl.isEmpty()) optStr(obj, "screenedTitleLogoUrl", "") else ""
                    legacyLogoUrl = optStr(obj, "logoUrl", "")
                    logoOwnerKey = optStr(obj, "logoOwnerKey", "")
                    synopsis = optStr(obj, "synopsis", "")
                    year = optStr(obj, "year", "")
                    doubanScore = obj.optDouble("doubanScore", 0.0).takeUnless { it.isNaN() } ?: 0.0
                    totalEpisodes = max(0, obj.optInt("totalEpisodes", 0))
                    episodeOffset = max(-500, min(500, obj.optInt("episodeOffset", 0)))
                    sortPreferenceExplicit = obj.optBoolean("sortPreferenceExplicit", false)
                    sortByScrapedEpisode = obj.optBoolean("sortByScrapedEpisode", false)
                    hideSpecials = obj.optBoolean("hideSpecials", false)
                    preferRawEpisodeNames = obj.optBoolean("preferRawEpisodeNames", false)
                    danmuTitleOverride = optStr(obj, "danmuTitleOverride", "")
                    danmuAnimeId = optStr(obj, "danmuAnimeId", "")
                    danmuOrigin = optStr(obj, "danmuOrigin", "")
                    updatedAt = obj.optLong("updatedAt", 0L)
                }

                obj.optJSONObject("episodeNumberOverrides")?.let { mapObj ->
                    val keys = mapObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val idx = k.toIntOrNull() ?: continue
                        val mapped = mapObj.optInt(k, -1)
                        if (idx >= 0 && mapped > 0) rec.episodeNumberOverrides[idx] = mapped
                    }
                }
                obj.optJSONObject("officialEpisodeTitles")?.let { mapObj ->
                    val keys = mapObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val epNum = k.toIntOrNull() ?: continue
                        val epTitle = optStr(mapObj, k, "")
                        if (epNum > 0 && epTitle.isNotEmpty()) {
                            rec.officialEpisodeTitles[epNum] = epTitle
                        }
                    }
                }
                obj.optJSONObject("danmuEpisodeIdOverrides")?.let { mapObj ->
                    val keys = mapObj.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        val epIdx = k.toIntOrNull() ?: continue
                        val episodeId = optStr(mapObj, k, "")
                        if (epIdx >= 0 && episodeId.isNotEmpty()) {
                            rec.danmuEpisodeIdOverrides[epIdx] = episodeId
                        }
                    }
                }
                return rec
            }
        }
    }

    private val lock = Any()
    private var memoryCache: LinkedHashMap<String, OverrideRecord>? = null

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
        title: String?,
    ): OverrideRecord? = load(context, siteKey, videoId, title, "")

    @JvmStatic
    fun load(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        year: String?,
    ): OverrideRecord? {
        if (context == null) return null
        synchronized(lock) {
            val store = loadStoreLocked(context)
            val pk = primaryKey(siteKey, videoId)
            if (pk.isNotEmpty()) {
                store[pk]?.let { direct ->
                    return direct.copy().also { it.loadedBinding = direct }
                }
            }

            val cleanSite = siteKey?.trim() ?: ""
            val cleanVid = videoId?.trim() ?: ""
            if (cleanSite.isEmpty() && cleanVid.isNotEmpty()) {
                val suffix = "::$cleanVid"
                var matched: OverrideRecord? = null
                var ambiguous = false
                for ((entryKey, entryVal) in store) {
                    if (entryKey.startsWith("item:") && entryKey.endsWith(suffix)) {
                        if (matched != null) ambiguous = true
                        matched = entryVal
                    }
                }
                if (matched != null) {
                    return matched.copy().apply {
                        legacyLogoUrl = ""
                        previousScreenedLogoUrl = ""
                        if (ambiguous) logoUrl = ""
                    }
                }
            }

            val tk = titleKey(title)
            val byTitle = if (tk.isEmpty()) null else store[tk]
            if (byTitle == null) return null

            val requestedSeason = TvSeriesScraper.parseScrapeQuery(title).seasonNumber
            val storedSeason = TvSeriesScraper.parseScrapeQuery(byTitle.matchedTitle).seasonNumber
            if (requestedSeason != storedSeason && (requestedSeason >= 2 || storedSeason >= 2)) {
                return null
            }

            val requestedYear = DoubanScoreRepository.extractYear(year)
            val storedYear = DoubanScoreRepository.extractYear(byTitle.year)
            if (requestedYear.isNotEmpty() && storedYear.isNotEmpty() && requestedYear != storedYear) {
                return null
            }

            val copy = byTitle.copy().apply {
                legacyLogoUrl = ""
                previousScreenedLogoUrl = ""
            }
            val owner = store[copy.logoOwnerKey]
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
        year: String?,
    ): String {
        val pk = primaryKey(siteKey, videoId)
        if (context == null || pk.isEmpty()) return ""
        synchronized(lock) {
            val store = loadStoreLocked(context)
            val rec = store[pk] ?: return ""
            if (rec.previousScreenedLogoUrl.isEmpty() ||
                !isLogoBindingCompatibleLocked(store, rec, title, year)
            ) {
                return ""
            }
            return rec.previousScreenedLogoUrl
        }
    }

    @JvmStatic
    fun confirmResolvedLogo(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        year: String?,
        screenedUrl: String?,
    ) {
        val pk = primaryKey(siteKey, videoId)
        if (context == null || pk.isEmpty() || screenedUrl.isNullOrEmpty()) return
        synchronized(lock) {
            val store = loadStoreLocked(context)
            val rec = store[pk] ?: return
            if (rec.logoUrl.isNotEmpty()) return
            val matchesLegacy = screenedUrl == rec.legacyLogoUrl
            val matchesPrevious =
                rec.previousScreenedLogoUrl.isNotEmpty() &&
                    isLogoBindingCompatibleLocked(store, rec, title, year)
            if (!matchesLegacy && !matchesPrevious) return
            rec.logoUrl = screenedUrl
            rec.legacyLogoUrl = ""
            rec.previousScreenedLogoUrl = ""
            propagateTitleArtworkLocked(store, titleKey(title), rec)
            propagateTitleArtworkLocked(store, titleKey(rec.matchedTitle), rec)
            persistStoreLocked(context, store)
        }
    }

    @JvmStatic
    fun save(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        record: OverrideRecord?,
    ) {
        if (context == null || record == null) return
        val tk = titleKey(title)
        val pk = primaryKey(siteKey, videoId).ifEmpty { tk }
        if (pk.isEmpty()) return

        var backdropChanged = false
        var prevMatchedTitle = ""
        var prevYear = ""

        synchronized(lock) {
            val store = loadStoreLocked(context)
            val prev = store[pk]
            val bound = record.loadedBinding
            if (bound != null && pk == bound.key && !matchesSameWork(prev, bound)) return
            if (prev != null) {
                prevMatchedTitle = prev.matchedTitle
                prevYear = prev.year
            }

            if (record.isEmpty()) {
                backdropChanged = prev != null && prev.backdropUrl.isNotEmpty()
                store.remove(pk)
                if (tk.isNotEmpty() && tk != pk) store.remove(tk)
                val prevMatchedKey = titleKey(prevMatchedTitle)
                if (prevMatchedKey.isNotEmpty() && prevMatchedKey != pk) {
                    store.remove(prevMatchedKey)
                }
            } else {
                val copy = record.copy().apply { loadedBinding = null }
                val sameWork = pk == record.key && matchesSameWork(prev, copy)
                if (!sameWork &&
                    prev != null &&
                    copy.logoUrl == prev.logoUrl &&
                    pk == record.key
                ) {
                    copy.logoUrl = ""
                }
                if (sameWork &&
                    prev != null &&
                    prev.logoUrl.isNotEmpty() &&
                    (copy.previousScreenedLogoUrl.isNotEmpty() || copy.legacyLogoUrl == prev.logoUrl) &&
                    copy.logoUrl.isEmpty()
                ) {
                    copy.logoUrl = prev.logoUrl
                }
                if (!sameWork || copy.logoUrl.isNotEmpty()) {
                    copy.legacyLogoUrl = ""
                    copy.previousScreenedLogoUrl = ""
                }
                copy.key = pk
                copy.updatedAt = System.currentTimeMillis()
                backdropChanged =
                    if (prev == null) copy.backdropUrl.isNotEmpty()
                    else prev.backdropUrl != copy.backdropUrl
                upsertLruLocked(store, pk, copy)

                if (!pk.startsWith("title:")) {
                    if (copy.backdropUrl.isNotEmpty() || copy.logoUrl.isNotEmpty()) {
                        propagateTitleArtworkLocked(store, tk, copy)
                        propagateTitleArtworkLocked(store, titleKey(copy.matchedTitle), copy)
                    } else if (prev != null &&
                        (prev.backdropUrl.isNotEmpty() || prev.logoUrl.isNotEmpty())
                    ) {
                        clearTitleArtworkLocked(store, tk)
                        clearTitleArtworkLocked(store, titleKey(prevMatchedTitle))
                    }
                }
            }
            persistStoreLocked(context, store)
        }

        ImmersivePoster.clearBundleCache()
        if (backdropChanged) {
            val yearArg = record.year.ifEmpty { prevYear }
            val matchedArg = record.matchedTitle.ifEmpty { prevMatchedTitle }
            ImmersivePoster.evictWideArtworkCache(context, title, yearArg, matchedArg)
        }
    }

    @JvmStatic
    fun saveArtworkOverride(
        context: Context?,
        siteKey: String?,
        videoId: String?,
        title: String?,
        backdropUrl: String?,
        logoUrl: String?,
    ) {
        if (context == null) return
        val backdrop = backdropUrl?.trim() ?: ""
        val logo = logoUrl?.trim() ?: ""
        if (backdrop.isEmpty() && logo.isEmpty()) return

        val record = load(context, siteKey, videoId, title) ?: OverrideRecord()
        var modified = false
        if (backdrop.isNotEmpty() && backdrop != record.backdropUrl) {
            record.backdropUrl = backdrop
            modified = true
        }
        if (logo.isNotEmpty() && logo != record.logoUrl) {
            record.logoUrl = logo
            modified = true
        }

        var needsTitleSync = false
        val pk = primaryKey(siteKey, videoId)
        val tk = titleKey(title)
        if (pk.isNotEmpty() && tk.isNotEmpty()) {
            synchronized(lock) {
                val titleRec = loadStoreLocked(context)[tk]
                if (titleRec == null ||
                    (backdrop.isNotEmpty() && backdrop != titleRec.backdropUrl) ||
                    (logo.isNotEmpty() && logo != titleRec.logoUrl)
                ) {
                    needsTitleSync = true
                }
            }
        }
        if (modified || needsTitleSync) {
            save(context, siteKey, videoId, title, record)
        }
    }

    @JvmStatic
    fun remove(context: Context?, siteKey: String?, videoId: String?, title: String?) {
        if (context == null) return
        var modified = false
        var prevMatchedTitle = ""
        var prevYear = ""

        synchronized(lock) {
            val store = loadStoreLocked(context)
            val pk = primaryKey(siteKey, videoId)
            val tk = titleKey(title)
            if (pk.isNotEmpty()) {
                store.remove(pk)?.let { removed ->
                    modified = true
                    prevMatchedTitle = removed.matchedTitle
                    prevYear = removed.year
                }
            }
            if (tk.isNotEmpty()) {
                store.remove(tk)?.let { removed ->
                    modified = true
                    if (prevMatchedTitle.isEmpty()) prevMatchedTitle = removed.matchedTitle
                    if (prevYear.isEmpty()) prevYear = removed.year
                }
            }
            val matchedKey = titleKey(prevMatchedTitle)
            if (matchedKey.isNotEmpty() && store.remove(matchedKey) != null) {
                modified = true
            }
            val cleanSite = siteKey?.trim() ?: ""
            val cleanVid = videoId?.trim() ?: ""
            if (cleanSite.isEmpty() && cleanVid.isNotEmpty()) {
                val suffix = "::$cleanVid"
                val iter = store.entries.iterator()
                while (iter.hasNext()) {
                    val entry = iter.next()
                    if (entry.key.startsWith("item:") && entry.key.endsWith(suffix)) {
                        if (prevMatchedTitle.isEmpty()) prevMatchedTitle = entry.value.matchedTitle
                        if (prevYear.isEmpty()) prevYear = entry.value.year
                        iter.remove()
                        modified = true
                    }
                }
            }
            if (modified) persistStoreLocked(context, store)
        }

        if (modified) {
            ImmersivePoster.clearBundleCache()
            ImmersivePoster.evictWideArtworkCache(context, title, prevYear, prevMatchedTitle)
        }
    }

    @JvmStatic
    fun parseMapJson(raw: String?): Map<String, OverrideRecord> =
        KinoSeriesScrapeStoreCodecSupport.parseMapJson(raw)

    @JvmStatic
    fun serializeMapJson(map: Map<String, OverrideRecord>?): String =
        KinoSeriesScrapeStoreCodecSupport.serializeMapJson(map)

    private fun isLogoBindingCompatibleLocked(
        store: LinkedHashMap<String, OverrideRecord>,
        record: OverrideRecord,
        title: String?,
        year: String?,
    ): Boolean {
        val requestedKey = titleKey(title)
        val reqYear = DoubanScoreRepository.extractYear(year)
        val recYear = DoubanScoreRepository.extractYear(record.year)
        if (requestedKey.isEmpty() ||
            (reqYear.isNotEmpty() && recYear.isNotEmpty() && reqYear != recYear)
        ) {
            return false
        }
        if (requestedKey == titleKey(record.matchedTitle)) return true
        val alias = store[requestedKey]
        return alias != null &&
            record.previousScreenedLogoUrl.isNotEmpty() &&
            record.previousScreenedLogoUrl == alias.previousScreenedLogoUrl &&
            (alias.matchedTitle.isEmpty() || record.matchedTitle == alias.matchedTitle)
    }

    private fun matchesSameWork(a: OverrideRecord?, b: OverrideRecord?): Boolean =
        a != null &&
            b != null &&
            a.subjectId == b.subjectId &&
            a.metadataSource == b.metadataSource &&
            a.matchedTitle == b.matchedTitle &&
            a.year == b.year

    private fun upsertLruLocked(
        store: LinkedHashMap<String, OverrideRecord>,
        key: String,
        record: OverrideRecord,
    ) {
        store.remove(key)
        store[key] = record
        while (store.size > MAX_ENTRIES) {
            val iter = store.keys.iterator()
            if (!iter.hasNext()) break
            iter.next()
            iter.remove()
        }
    }

    private fun propagateTitleArtworkLocked(
        store: LinkedHashMap<String, OverrideRecord>,
        tk: String?,
        src: OverrideRecord?,
    ) {
        if (tk.isNullOrEmpty() || src == null) return
        if (src.backdropUrl.isEmpty() && src.logoUrl.isEmpty()) return
        val target = store[tk]?.copy() ?: OverrideRecord()
        target.key = tk
        if (src.backdropUrl.isNotEmpty()) target.backdropUrl = src.backdropUrl
        if (src.logoUrl.isNotEmpty() || src.key == target.logoOwnerKey) {
            target.logoUrl = src.logoUrl
            target.previousScreenedLogoUrl = ""
            target.logoOwnerKey = if (src.logoUrl.isEmpty()) "" else src.key
        }
        if (target.matchedTitle.isEmpty() && src.matchedTitle.isNotEmpty()) {
            target.matchedTitle = src.matchedTitle
        }
        if (target.year.isEmpty() && src.year.isNotEmpty()) {
            target.year = src.year
        }
        target.updatedAt = System.currentTimeMillis()
        upsertLruLocked(store, tk, target)
    }

    private fun clearTitleArtworkLocked(
        store: LinkedHashMap<String, OverrideRecord>,
        tk: String?,
    ) {
        if (tk.isNullOrEmpty()) return
        val existing = store[tk] ?: return
        existing.backdropUrl = ""
        existing.logoUrl = ""
        existing.previousScreenedLogoUrl = ""
        existing.logoOwnerKey = ""
        existing.legacyLogoUrl = ""
        if (existing.isEmpty()) {
            store.remove(tk)
        } else {
            upsertLruLocked(store, tk, existing)
        }
    }

    private fun loadStoreLocked(context: Context): LinkedHashMap<String, OverrideRecord> {
        memoryCache?.let { return it }
        val loaded =
            try {
                KinoSeriesScrapeRepository.loadAll(context)
            } catch (_: Throwable) {
                val raw = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                    .getString(PREF_KEY, "")
                LinkedHashMap(parseMapJson(raw))
            }
        memoryCache = loaded
        return loaded
    }

    private fun persistStoreLocked(context: Context, store: LinkedHashMap<String, OverrideRecord>) {
        try {
            KinoSeriesScrapeRepository.persistDiff(context, store)
        } catch (_: Throwable) {
            context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(PREF_KEY, serializeMapJson(store))
                .apply()
        }
    }

    private fun optStr(obj: JSONObject, key: String, fallback: String): String =
        KinoJsonCodec.optSafeString(obj, key, fallback)
}
