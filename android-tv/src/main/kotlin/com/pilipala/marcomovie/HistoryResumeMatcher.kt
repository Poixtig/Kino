/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoResumeMatcher

/**
 * Pure-JVM title, episode, and alternative-source matching logic for Watch History resume and
 * automatic cross-source failover.
 */
internal object HistoryResumeMatcher {
    class EpisodeMatch(
        @JvmField val line: Cms.Line,
        @JvmField val episode: Cms.Episode,
        @JvmField val score: Int,
    )

    @JvmStatic
    fun extractSeasonNumber(text: String?): Int = TvSeriesScraper.extractSeasonNumber(text)

    @JvmStatic
    fun extractEpisodeNumber(name: String?): Int = TvSeriesScraper.extractEpisodeNumber(name)

    @JvmStatic
    fun looksLikeMovieEpisode(name: String?): Boolean =
        KinoResumeMatcher.looksLikeMovieEpisode(name, extractEpisodeNumber(name))

    @JvmStatic
    fun matchEpisode(video: Cms.Video?, bookmark: WatchHistory.Entry?): EpisodeMatch? =
        matchEpisode(video, bookmark, alternative = false)

    @JvmStatic
    fun matchAlternativeEpisode(video: Cms.Video?, bookmark: WatchHistory.Entry?): EpisodeMatch? =
        matchEpisode(video, bookmark, alternative = true)

    private fun matchEpisode(
        video: Cms.Video?,
        bookmark: WatchHistory.Entry?,
        alternative: Boolean,
    ): EpisodeMatch? {
        if (video == null || video.lines == null || video.lines.isEmpty()) return null
        val bmLine = bookmark?.line?.trim().orEmpty()
        val bmEp = bookmark?.episode?.trim().orEmpty()
        val bmIndex = if (bookmark == null) 0 else maxOf(0, bookmark.index)
        val bmEpNum = extractEpisodeNumber(bmEp)
        var bmSeason = extractSeasonNumber(bmEp)
        if (alternative && bmSeason == 0 && bookmark != null) {
            bmSeason = extractSeasonNumber(bookmark.title)
        }
        val bmMovieLike =
            looksLikeMovieEpisode(bmEp) && bmIndex == 0 && (!alternative || bmEpNum == 0)

        var best: EpisodeMatch? = null
        for (line in video.lines) {
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue
            val sameLine = bmLine.isNotEmpty() && bmLine.equals(line.name, ignoreCase = true)
            val lineCount = line.episodes.size
            var lineBonus = if (sameLine) 25 else 0
            if (!sameLine && lineCount > 1) {
                lineBonus += 4
            }
            if (!sameLine && looksLikeNetdiskLineName(line.name)) {
                lineBonus -= 8
            }

            for (i in 0 until lineCount) {
                val ep = line.episodes[i] ?: continue
                val candName = ep.name?.trim().orEmpty()
                val candNum = extractEpisodeNumber(candName)
                val candSeason = extractSeasonNumber(candName)
                if (alternative &&
                    (!Cms.hasEpisodeTarget(ep.url) ||
                        (bmSeason > 0 && candSeason > 0 && bmSeason != candSeason) ||
                        (bmEpNum > 0 && candNum != bmEpNum))
                ) {
                    continue
                }
                var score = -1

                // 1. Exact episode name match
                if (bmEp.isNotEmpty() && bmEp.equals(candName, ignoreCase = true)) {
                    score = 120 + lineBonus
                } else if (bmEpNum > 0 && candNum == bmEpNum) {
                    // 2. Normalized episode number match (e.g. 第05集 <-> EP05 <-> S01E05 <-> 05)
                    score = 96 + lineBonus
                    if (bmSeason > 0 && candSeason > 0) {
                        score += if (bmSeason == candSeason) 10 else -45
                    }
                } else if (lineCount == 1 &&
                    (bmMovieLike || (bmEp.isEmpty() && (!alternative || bmIndex == 0)))
                ) {
                    // 3. Single-stream movie match across sources
                    score = 82 + lineBonus
                } else if (!alternative &&
                    bmIndex >= 0 &&
                    bmIndex == i &&
                    (lineCount > 1 || bmIndex == 0)
                ) {
                    // 4. Positional index fallback
                    score = (if (sameLine) 72 else 50) + lineBonus
                }

                if (score >= 40 && (best == null || score > best.score)) {
                    best = EpisodeMatch(line, ep, score)
                }
            }
        }

        if (best != null) return best

        // Final safe fallback for single-item movie entries when source renamed everything.
        if (!alternative && bmIndex == 0) {
            for (line in video.lines) {
                if (line != null && line.episodes != null && line.episodes.size == 1) {
                    return EpisodeMatch(line, line.episodes[0], 42)
                }
            }
        }
        return null
    }

    @JvmStatic
    fun scoreTitleMatch(entry: WatchHistory.Entry?, candidate: Cms.Video?): Int {
        if (entry == null || candidate == null) return 0
        val rawTarget = entry.title?.trim().orEmpty()
        val rawCand = candidate.title?.trim().orEmpty()
        if (rawTarget.isEmpty() || rawCand.isEmpty()) return 0
        val ref = Cms.Video()
        ref.title = rawTarget
        val base = TvCuratedHome.scoreSourceMatch(ref, candidate)
        return KinoResumeMatcher.adjustTitleScore(
            base,
            rawTarget,
            rawCand,
            extractSeasonNumber(rawTarget),
            extractSeasonNumber(rawCand),
        )
    }

    @JvmStatic
    fun normalizeTitle(raw: String?): String = KinoResumeMatcher.normalizeTitle(raw)

    @JvmStatic
    fun cleanSearchTitle(raw: String?): String = KinoResumeMatcher.cleanSearchTitle(raw)

    private fun looksLikeNetdiskLineName(lineName: String?): Boolean =
        KinoResumeMatcher.looksLikeNetdiskLineName(lineName)
}
