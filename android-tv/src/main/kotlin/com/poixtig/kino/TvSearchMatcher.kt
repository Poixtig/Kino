// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.search.KinoSearchMatcherScoringSupport

import java.util.Collections

/** Source result order, displayable records and stable identity for the TV search pages. */
object TvSearchMatcher {

    /**
     * Strict title/query normalization:
     * - Unicode NFKC (folds full-width Latin/digits/ideographic spaces cleanly)
     * - trim leading/trailing whitespace and collapse repeated whitespace to a single space
     * - `Locale.ROOT` lowercase folding
     * - PRESERVES meaningful punctuation (e.g. `C++` vs `C`), digits, season tags, sequel
     *   numerals, editions, and subtitles
     */
    @JvmStatic
    fun normalizeStrictPublic(raw: String?): String = normalizeStrict(raw)

    @JvmStatic
    fun normalizeStrict(raw: String?): String =
        KinoSearchMatcherScoringSupport.normalizeStrict(raw)

    @JvmStatic
    fun isBlankQuery(raw: String?): Boolean = normalizeStrict(raw).isEmpty()

    @JvmStatic
    fun encodeKeyPart(raw: String?): String =
        KinoSearchMatcherScoringSupport.encodeKeyPart(raw)

    @JvmStatic
    fun decodeKeyPart(encoded: String?): String =
        KinoSearchMatcherScoringSupport.decodeKeyPart(encoded)

    @JvmStatic
    fun stableKey(siteKey: String?, vodId: String?): String =
        "${encodeKeyPart(siteKey)}:${encodeKeyPart(vodId)}"

    /** Unambiguous two-field identity for a search hit (`siteKey`, `vodId`). */
    class HitId(siteKey: String?, vodId: String?) {
        @JvmField
        val siteKey: String = siteKey ?: ""

        @JvmField
        val vodId: String = vodId ?: ""

        fun stableKey(): String = TvSearchMatcher.stableKey(siteKey, vodId)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HitId) return false
            return siteKey == other.siteKey && vodId == other.vodId
        }

        override fun hashCode(): Int = 31 * siteKey.hashCode() + vodId.hashCode()

        override fun toString(): String = stableKey()

        companion object {
            /**
             * Decodes a canonical [stableKey] containing exactly one unescaped `':'`.
             * Returns `null` for malformed or legacy unencoded multi-colon strings.
             */
            @JvmStatic
            fun parseKey(rawKey: String?): HitId? {
                if (rawKey.isNullOrEmpty()) return null
                val sep = rawKey.indexOf(':')
                if (sep <= 0 || rawKey.indexOf(':', sep + 1) >= 0) return null
                val site = decodeKeyPart(rawKey.substring(0, sep))
                val vod = decodeKeyPart(rawKey.substring(sep + 1))
                if (site.isEmpty() || vod.isEmpty()) return null
                return HitId(site, vod)
            }
        }
    }

    class Hit(
        @JvmField val site: Cms.Site,
        @JvmField val video: Cms.Video,
        sourceCount: Int,
        qualityBadge: String?,
        @JvmField val qualityScore: Int,
        masterKey: String?
    ) {
        @JvmField
        val hitId: HitId = HitId(site.key, video.id)

        @JvmField
        val sourceCount: Int = maxOf(1, sourceCount)

        @JvmField
        val qualityBadge: String = qualityBadge ?: ""

        @JvmField
        val masterKey: String = masterKey ?: ""

        constructor(site: Cms.Site, video: Cms.Video) : this(
            site,
            video,
            1,
            qualityBadge(site, video),
            qualityScore(site, video),
            ""
        )

        fun hitId(): HitId = hitId

        fun stableKey(): String = if (masterKey.isNotEmpty()) masterKey else hitId.stableKey()
    }

    private class SourceVideoOrder : SearchVariants.VideoMatch, SearchVariants.VideoRanker {
        override fun test(video: Cms.Video?): Boolean = isSourceVideo(video)

        override fun rank(videos: MutableList<Cms.Video>, siteName: String) {
            // A plain predicate would trigger the shared pipeline's fallback genre ranking.
        }
    }

    @JvmField
    internal val SOURCE_VIDEOS: SearchVariants.VideoMatch = SourceVideoOrder()

    @JvmStatic
    fun isSourceVideo(video: Cms.Video?): Boolean =
        video != null &&
            !video.id.isNullOrEmpty() &&
            !video.id.startsWith("msearch:") &&
            !video.title.isNullOrBlank()

    /** Keep source arrival order and the order supplied by each site, including same-title editions. */
    @JvmStatic
    fun sourceHits(
        sources: Iterable<GlobalSearchScreen.SourceResult>?,
        activeFilter: String?
    ): MutableList<Hit> {
        val hits = ArrayList<Hit>()
        if (sources == null) return hits
        val seen = LinkedHashSet<HitId>()
        for (group in sources) {
            if (group == null || group.site == null || group.videos == null) continue
            if (!activeFilter.isNullOrEmpty() && activeFilter != group.site.key) continue
            for (video in group.videos) {
                if (!isSourceVideo(video)) continue
                val hit = Hit(group.site, video)
                if (seen.add(hit.hitId)) hits.add(hit)
            }
        }
        return hits
    }

    @JvmStatic
    fun normalizeCompact(raw: String?): String =
        KinoSearchMatcherScoringSupport.normalizeCompact(raw)

    @JvmStatic
    fun matchTier(rawTitle: String?, rawQuery: String?, exactMode: Boolean): Int =
        KinoSearchMatcherScoringSupport.matchTier(rawTitle, rawQuery, exactMode)

    /**
     * Filters and stably ranks hits according to [exactMode].
     * Within each relevance tier, original source arrival order is strictly preserved.
     */
    @JvmStatic
    fun filterAndRankHits(
        rawHits: MutableList<Hit>?,
        rawQuery: String?,
        exactMode: Boolean
    ): MutableList<Hit> {
        if (rawHits.isNullOrEmpty()) return rawHits ?: ArrayList()
        if (isBlankQuery(rawQuery)) return rawHits

        val t5 = ArrayList<Hit>()
        val t4 = ArrayList<Hit>()
        val t3 = ArrayList<Hit>()
        val t2 = ArrayList<Hit>()
        val t1 = ArrayList<Hit>()
        val t0 = ArrayList<Hit>()

        for (h in rawHits) {
            val title = h?.video?.title ?: ""
            when (matchTier(title, rawQuery, exactMode)) {
                5 -> t5.add(h)
                4 -> t4.add(h)
                3 -> t3.add(h)
                2 -> t2.add(h)
                1 -> t1.add(h)
                else -> t0.add(h)
            }
        }

        val relevantCount = t5.size + t4.size + t3.size + t2.size + t1.size
        val out = ArrayList<Hit>(if (exactMode) relevantCount else rawHits.size)
        out.addAll(t5)
        out.addAll(t4)
        out.addAll(t3)
        if (!exactMode) {
            out.addAll(t2)
            out.addAll(t1)
            // Only keep zero-overlap CMS fallback items if no relevant hit exists at all
            if (relevantCount == 0) {
                out.addAll(t0)
            }
        }
        return out
    }

    @JvmStatic
    fun qualityScore(site: Cms.Site?, video: Cms.Video?): Int =
        KinoSearchMatcherScoringSupport.qualityScore(site, video)

    @JvmStatic
    fun qualityBadge(site: Cms.Site?, video: Cms.Video?): String =
        KinoSearchMatcherScoringSupport.qualityBadge(site, video)

    @JvmStatic
    fun masterTitleKey(video: Cms.Video?): String =
        KinoSearchMatcherScoringSupport.masterTitleKey(video)

    private class MasterGroup(
        val titleKey: String,
        var year: String,
        val firstIndex: Int,
        initialHit: Hit,
        var bestMatchTier: Int,
        var bestQualityScore: Int
    ) {
        val siteKeys: MutableSet<String> = HashSet()
        var bestHit: Hit = initialHit

        init {
            initialHit.site.key?.let { siteKeys.add(it) }
        }

        fun absorb(hit: Hit, tier: Int, score: Int, candidateYear: String) {
            hit.site.key?.let { siteKeys.add(it) }
            if (year.isEmpty() && candidateYear.isNotEmpty()) {
                year = candidateYear
            }
            if (tier > bestMatchTier) {
                bestMatchTier = tier
            }
            if (score > bestQualityScore) {
                bestQualityScore = score
                bestHit = hit
            }
        }

        fun masterKey(): String =
            if (year.isEmpty()) "master:$titleKey" else "master:$titleKey|$year"
    }

    /**
     * Folds multi-source duplicate hits sharing the same normalized title + release year into a
     * single Master Card, selecting the highest quality/media-weighted source as the default
     * recommendation and sorting stably by (relevance tier, quality score, source count, arrival).
     */
    @JvmStatic
    fun aggregateMasterHits(
        rankedHits: List<Hit>?,
        rawQuery: String?,
        exactMode: Boolean
    ): MutableList<Hit> {
        if (rankedHits.isNullOrEmpty()) return ArrayList()
        val groups = ArrayList<MasterGroup>()
        val byTitle = HashMap<String, MutableList<MasterGroup>>()
        val blankQuery = isBlankQuery(rawQuery)

        for (i in rankedHits.indices) {
            val h = rankedHits[i] ?: continue
            var titleKey = masterTitleKey(h.video)
            if (titleKey.isEmpty()) {
                titleKey = h.hitId.stableKey()
            }
            val year = TvTitleNormalizer.extractYearFallback(h.video.year, h.video.title)
            val cleanTitle = TvTitleNormalizer.cleanDisplayTitle(h.video.title)
            val tier = if (blankQuery) {
                1
            } else {
                maxOf(
                    matchTier(h.video.title, rawQuery, exactMode),
                    matchTier(cleanTitle, rawQuery, exactMode)
                )
            }
            val score = qualityScore(h.site, h.video)

            val candidates = byTitle[titleKey]
            var target: MasterGroup? = null
            if (candidates != null) {
                if (year.isNotEmpty()) {
                    for (c in candidates.indices) {
                        val g = candidates[c]
                        if (year == g.year) {
                            target = g
                            break
                        }
                    }
                    if (target == null) {
                        for (c in candidates.indices) {
                            val g = candidates[c]
                            if (g.year.isEmpty()) {
                                target = g
                                break
                            }
                        }
                    }
                } else if (candidates.isNotEmpty()) {
                    target = candidates[0]
                }
            }

            if (target != null) {
                target.absorb(h, tier, score, year)
            } else {
                val created = MasterGroup(titleKey, year, i, h, tier, score)
                groups.add(created)
                val list = candidates ?: ArrayList<MasterGroup>().also { byTitle[titleKey] = it }
                list.add(created)
            }
        }

        Collections.sort(groups) { a, b ->
            if (a.bestMatchTier != b.bestMatchTier) {
                return@sort b.bestMatchTier.compareTo(a.bestMatchTier)
            }
            if (a.bestQualityScore != b.bestQualityScore) {
                return@sort b.bestQualityScore.compareTo(a.bestQualityScore)
            }
            val countA = a.siteKeys.size
            val countB = b.siteKeys.size
            if (countA != countB) {
                return@sort countB.compareTo(countA)
            }
            a.firstIndex.compareTo(b.firstIndex)
        }

        val out = ArrayList<Hit>(groups.size)
        for (i in groups.indices) {
            val g = groups[i]
            val w = g.bestHit
            out.add(
                Hit(
                    w.site,
                    w.video,
                    maxOf(1, g.siteKeys.size),
                    qualityBadge(w.site, w.video),
                    g.bestQualityScore,
                    g.masterKey()
                )
            )
        }
        return out
    }
}
