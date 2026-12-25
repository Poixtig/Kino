// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.scrape

import com.poixtig.kino.*

import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure series-scrape status summary, video override application, anime detection,
 * candidate season scoring, and optional year extraction helpers extracted from
 * [TvSeriesScrapeDialog].
 */
internal object KinoSeriesScrapeDialogSupport {

    private val RX_SCRAPE_YEAR =
        Pattern.compile("(?<![0-9])(19[4-9]\\d|20[0-3]\\d)(?![0-9])")

    @JvmStatic
    fun buildStatusSummary(
        rawTitle: String?,
        episodes: List<Cms.Episode>,
        scraped: TvSeriesScraper.ScrapedLine,
        record: SeriesScrapeStore.OverrideRecord
    ): String {
        val msg = StringBuilder()
        msg.append("作品：")
            .append(
                if (record.matchedTitle.isEmpty()) {
                    TvSeriesScraper.cleanWorkTitle(rawTitle)
                } else {
                    record.matchedTitle
                }
            )
        if (record.metadataSource.isNotEmpty()) {
            msg.append("（已刮削：")
                .append(if (record.metadataSource == "bangumi") "Bangumi" else "豆瓣")
                .append("）")
        }
        msg.append("\n当前线路：共 ")
            .append(episodes.size)
            .append(" 项（识别正片 ")
            .append(scraped.regularCount)
            .append(if (scraped.isVarietyLine) " 期" else " 集")
        if (scraped.specialCount > 0) {
            msg.append("，特辑/预告 ").append(scraped.specialCount).append(" 项")
        }
        msg.append("）")
        if (scraped.isVarietyLine) {
            msg.append(" · 综艺/分期模式")
        }
        if (scraped.sourceOrderScrambled) {
            msg.append(" · 检测到片源乱序")
        }
        if (record.episodeOffset != 0) {
            msg.append("\n集数偏移：")
                .append(if (record.episodeOffset > 0) "+" else "")
                .append(record.episodeOffset)
        }
        if (record.danmuAnimeId.isNotEmpty()) {
            msg.append("\n已绑定弹幕番剧：")
                .append(
                    if (record.danmuTitleOverride.isEmpty()) {
                        record.danmuAnimeId
                    } else {
                        record.danmuTitleOverride
                    }
                )
        }
        return msg.toString()
    }

    @JvmStatic
    fun applyOverrideToVideo(video: Cms.Video?, record: SeriesScrapeStore.OverrideRecord?) {
        if (video == null || record == null) return
        if (record.posterUrl.isNotEmpty()) video.poster = record.posterUrl
        if (record.synopsis.isNotEmpty()) video.description = record.synopsis
        if (record.year.isNotEmpty()) video.year = record.year
        if (record.doubanScore > 0.1) {
            video.doubanScore = String.format(Locale.US, "%.1f", record.doubanScore)
        }
    }

    @JvmStatic
    fun isAnimeHint(site: Cms.Site?, video: Cms.Video?): Boolean {
        val sb = StringBuilder()
        if (site?.name != null) sb.append(site.name).append(' ')
        if (video != null) {
            if (video.genre != null) sb.append(video.genre).append(' ')
            if (video.tag != null) sb.append(video.tag).append(' ')
            if (video.remarks != null) sb.append(video.remarks).append(' ')
            if (video.title != null) sb.append(video.title)
        }
        val text = sb.toString().lowercase(Locale.ROOT)
        return text.contains("动漫") ||
            text.contains("番剧") ||
            text.contains("动画") ||
            text.contains("日漫") ||
            text.contains("国漫") ||
            text.contains("anime") ||
            text.contains("bangumi") ||
            text.contains("ova")
    }

    @JvmStatic
    fun scoreCandidateWithSeason(
        scoringQuery: String?,
        baseTitle: String?,
        targetSeason: Int,
        targetYear: String?,
        preferAnime: Boolean,
        c: TvSeriesScrapeDialog.MediaCandidate
    ): Int {
        var s =
            TvSeriesScraper.scoreMetadataCandidate(
                if (c.source == "tmdb") baseTitle else scoringQuery,
                targetYear,
                true,
                0,
                c.title,
                c.year,
                c.kind,
                c.totalEpisodes,
                c.posterUrl,
                c.score
            )
        if (targetSeason >= 2) {
            if (c.source == "douban" &&
                TvSeriesScraper.isSameWorkSeasonMatch(baseTitle, targetSeason, c.title)
            ) {
                s += 45
            } else if (c.source == "tmdb" &&
                c.kind != "movie" &&
                TvSeriesScraper.normalizeCoreKey(baseTitle) ==
                    TvSeriesScraper.normalizeCoreKey(c.title)
            ) {
                s += 30
            }
        }
        if (preferAnime) {
            if (c.source == "bangumi" || c.kind == "anime") s += 35
        }
        if (c.source == "tmdb" && c.posterUrl.isNotEmpty()) s += 8
        if (c.source == "douban" && c.score >= 2.0) s += 8
        return s
    }

    @JvmStatic
    fun extractOptionalYear(raw: String?): String {
        if (raw == null) return ""
        val m = RX_SCRAPE_YEAR.matcher(raw)
        var found = ""
        while (m.find()) {
            found = m.group(1) ?: ""
        }
        return found
    }
}
