// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.Objects
import kotlin.math.max
import kotlin.math.min

/**
 * Pure detail-screen playback labels, episode selection, placeholder/netdisk ID checks, and
 * listing-metadata fallback merging extracted from [TvDetailHost].
 */
object KinoDetailMetadataAndPlaybackLabelSupport {

    private val NETDISK_SHARE_MARKERS = arrayOf(
        "pan.quark.cn",
        "aliyundrive.com",
        "alipan.com",
        "pan.baidu.com",
        "uc.cn",
        "cloud.189.cn",
        "123pan.com",
        "pan.xunlei.com",
    )

    @JvmStatic
    fun formatHistoryCaption(
        a: MainActivity,
        bookmark: WatchHistory.Entry?,
        episodeFileCaption: String?,
    ): String {
        if (bookmark == null) return ""
        val progress = if (bookmark.complete()) {
            "已看完"
        } else {
            PlaybackController.formatTime(bookmark.position) +
                if (bookmark.duration > 0) " / " + PlaybackController.formatTime(bookmark.duration) else ""
        }
        val ep = bookmark.episode?.trim() ?: ""
        if (ep.isNotEmpty() && episodeFileCaption != null && episodeFileCaption.contains(ep)) {
            return "上次观看进度 · $progress"
        }
        return "上次观看 · " + a.historyLabel(bookmark)
    }

    @JvmStatic
    fun primaryPlayLabel(bm: WatchHistory.Entry?): String {
        if (bm == null) return "► 开始播放"
        var ep = bm.episode?.trim() ?: ""
        if (ep.length > 10) ep = ep.substring(0, 9) + "…"
        if (bm.complete()) {
            return if (ep.isEmpty()) "► 重新播放" else "► 重播 · $ep"
        }
        return if (ep.isEmpty()) "► 继续播放" else "► 继续 · $ep"
    }

    @JvmStatic
    fun resolveActiveEpisode(line: Cms.Line?, bookmark: WatchHistory.Entry?): Cms.Episode? {
        val episodes = line?.episodes
        if (episodes == null || episodes.isEmpty()) return null
        if (bookmark != null && Objects.equals(line.name, bookmark.line) && bookmark.episode != null) {
            for (ep in episodes) {
                if (ep != null && !Cms.pendingLinkNotice(ep.name) && Cms.hasEpisodeTarget(ep.url) && bookmark.episode == ep.name) {
                    return ep
                }
            }
            val bmNum = TvSeriesScraper.extractEpisodeNumber(bookmark.episode)
            if (bmNum > 0) {
                for (ep in episodes) {
                    if (ep != null && !Cms.pendingLinkNotice(ep.name) && Cms.hasEpisodeTarget(ep.url) &&
                        TvSeriesScraper.extractEpisodeNumber(ep.name) == bmNum
                    ) {
                        return ep
                    }
                }
            }
        }
        for (ep in episodes) {
            if (ep != null && !Cms.pendingLinkNotice(ep.name) && Cms.hasEpisodeTarget(ep.url)) {
                return ep
            }
        }
        return episodes[0]
    }

    @JvmStatic
    fun resolveHistoryFallbackBookmark(
        matchedBookmark: WatchHistory.Entry?,
        pendingFallback: WatchHistory.Entry?,
        site: Cms.Site?,
        video: Cms.Video?,
    ): WatchHistory.Entry? {
        if (PlaybackController.matchesHistoryFallbackBookmark(matchedBookmark, site, video)) {
            return matchedBookmark
        }
        if (PlaybackController.matchesHistoryFallbackBookmark(pendingFallback, site, video)) {
            return pendingFallback
        }
        return null
    }

    @JvmStatic
    fun isGenericPlaceholderVodId(id: String?): Boolean {
        if (id == null) return true
        val trimmed = id.trim()
        return trimmed.isEmpty() || "0" == trimmed || "1" == trimmed
    }

    @JvmStatic
    fun looksLikeNetdiskShareId(id: String?): Boolean {
        if (id == null) return false
        val lower = id.trim().lowercase(Locale.ROOT)
        if (lower.startsWith("push://")) return true
        for (m in NETDISK_SHARE_MARKERS) {
            if (lower.contains(m)) return true
        }
        return false
    }

    @JvmStatic
    fun mergeListingFallback(target: Cms.Video?, fallback: Cms.Video?, sameSourceItem: Boolean) {
        if (target == null || fallback == null) return
        val fallbackId = fallback.id?.trim() ?: ""
        if (sameSourceItem &&
            fallbackId.isNotEmpty() &&
            (isGenericPlaceholderVodId(target.id) ||
                (looksLikeNetdiskShareId(fallbackId) && !looksLikeNetdiskShareId(target.id)))
        ) {
            target.id = fallbackId
        }
        if (target.title.isNullOrEmpty()) target.title = fallback.title
        if (target.poster.isNullOrEmpty()) target.poster = fallback.poster
        if (target.year.isNullOrEmpty()) target.year = fallback.year
        if (target.area.isNullOrEmpty()) target.area = fallback.area
        if (target.tag.isNullOrEmpty()) target.tag = fallback.tag
        if (target.remarks.isNullOrEmpty()) target.remarks = fallback.remarks
        if (target.doubanScore.isNullOrEmpty()) target.doubanScore = fallback.doubanScore
        if (target.description == null || target.description.trim().isEmpty()) {
            target.description = fallback.description
        }
        if (target.actor == null || target.actor.trim().isEmpty()) target.actor = fallback.actor
        if (target.director == null || target.director.trim().isEmpty()) {
            target.director = fallback.director
        }
        val lines = target.lines
        if (lines != null) {
            val it = lines.iterator()
            while (it.hasNext()) {
                val line = it.next()
                if (line == null || line.episodes == null || line.episodes.isEmpty()) it.remove()
            }
        }
    }

    @JvmStatic
    fun buildEpisodesButtonLabel(video: Cms.Video?, lineIdx: Int): String {
        val lines = video?.lines
        if (lines == null || lines.isEmpty()) return "☰ 选集"
        val line = lines[max(0, min(lineIdx, lines.size - 1))]
        val epCount = line?.episodes?.size ?: 0
        val lineCount = lines.size
        if (epCount <= 1 && lineCount > 1) return "☰ 选线路 ($lineCount)"
        if (epCount > 1 && lineCount > 1) return "☰ 选集与线路 · $epCount 集"
        if (epCount > 1) return "☰ 选集 · $epCount 集"
        return "☰ 线路与片源"
    }
}
