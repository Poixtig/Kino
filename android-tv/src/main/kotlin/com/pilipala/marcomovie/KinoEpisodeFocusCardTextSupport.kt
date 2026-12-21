// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.net.URI
import java.util.Locale
import java.util.regex.Pattern

internal object KinoEpisodeFocusCardTextSupport {
    private const val ORDINAL = "([0-9]{1,4}|[零〇一二两三四五六七八九十百千]{1,7})"
    private val NUMBER_ONLY: Pattern =
        Pattern.compile(
            "(?i)^(?:(?:第" +
                ORDINAL +
                "季|s([0-9]{1,3}))[·:：.-]?)?" +
                "(?:第" +
                ORDINAL +
                "[集话話]|(?:episode|ep|e)?([0-9]{1,4}))$",
        )
    private val RX_WS: Pattern = Pattern.compile("[\\s\u3000]+")

    @JvmStatic
    fun mediaKind(item: Cms.Episode?): String {
        if (item == null || item.url == null) return "none"
        return try {
            val uri = URI.create(item.url)
            val scheme = uri.scheme
            if (!"http".equals(scheme, ignoreCase = true) &&
                !"https".equals(scheme, ignoreCase = true)
            ) {
                return "indirect"
            }
            val path = (uri.path ?: "").lowercase(Locale.ROOT)
            when {
                path.endsWith(".m3u8") -> "hls"
                path.endsWith(".mp4") || path.endsWith(".m4v") -> "file"
                else -> "web"
            }
        } catch (_: RuntimeException) {
            "indirect"
        }
    }

    @JvmStatic
    fun synopsisText(
        info: TvEpisodeMetadata,
        loading: Boolean,
        attempts: Int,
        isMovie: Boolean,
    ): String {
        if (info.overview.isNotEmpty()) return info.overview
        if (!loading && info.broadcastFacts.isNotEmpty()) {
            val facts = info.broadcastFacts.replace(" · ", "\n")
            return facts +
                (if (facts.contains("\n")) " · " else "\n") +
                if (info.temporarilyUnavailable) {
                    "简介暂不可用"
                } else if (isMovie) {
                    "暂无影片简介"
                } else {
                    "暂无小结"
                }
        }
        if (loading) {
            if (isMovie) return if (attempts > 1) "正在重试影片资料…" else "正在加载影片资料…"
            return if (attempts > 1) "正在重试分集资料…" else "正在加载分集资料…"
        }
        if (info.temporarilyUnavailable) {
            if (isMovie) return if (attempts < 2) "影片资料暂未加载，稍后重试" else "影片资料暂不可用，可重新进入重试"
            return if (attempts < 2) "分集资料暂未加载，稍后重试" else "分集资料暂不可用，可重新进入重试"
        }
        return if (isMovie) "暂无影片简介" else "暂无本集小结"
    }

    @JvmStatic
    fun collapseMissingArt(
        resolved: Boolean,
        metadata: TvEpisodeMetadata?,
        frameSourcesFinished: Boolean,
        imageRequestInFlight: Boolean,
    ): Boolean {
        return resolved &&
            metadata != null &&
            metadata.overview.isEmpty() &&
            frameSourcesFinished &&
            !imageRequestInFlight
    }

    @JvmStatic
    fun numberLabel(
        label: String,
        ep: Cms.Episode?,
        scraped: TvSeriesScraper.ScrapedEpisode?,
    ): String {
        if (scraped != null &&
            scraped.episodeTitle.isNotEmpty() &&
            label == "${scraped.cleanDisplayLabel} · ${scraped.episodeTitle}"
        ) {
            return scraped.cleanDisplayLabel
        }
        val epDetails = ep?.details
        if (epDetails != null && (scraped == null || scraped.episodeNumber <= 0)) {
            val episode = epDetails.optInt("episode_number", -1)
            val season = epDetails.optInt("season_number", -1)
            if (episode in 1..9999 && season in -1..999) {
                if (season == 0) return "特别篇 $episode"
                return (if (season > 1) "第${season}季 · " else "") + "第${episode}集"
            }
        }
        return label
    }

    private fun ordinal(raw: String?): Int {
        if (raw.isNullOrEmpty()) return -1
        if (raw[0] in '0'..'9') return raw.toInt()
        return TvSeriesScraper.parseChineseNumeral(raw)
    }

    private fun bareNumber(text: String): IntArray? {
        val found = NUMBER_ONLY.matcher(RX_WS.matcher(text).replaceAll(""))
        if (!found.matches()) return null
        val season = ordinal(found.group(1) ?: found.group(2))
        val episode = ordinal(found.group(3) ?: found.group(4))
        return if (episode > 0) intArrayOf(season, episode) else null
    }

    @JvmStatic
    fun distinctTitle(label: String, official: String?): String {
        val extra = official?.trim() ?: ""
        if (extra.isEmpty() || label == extra) return ""
        val number = bareNumber(label)
        val other = bareNumber(extra)
        if (number != null && other != null) {
            val same = number[1] == other[1] && (other[0] == -1 || number[0] == other[0])
            return if (same) "" else extra
        }
        return if (label.contains(extra)) "" else extra
    }

    @JvmStatic
    fun episodeHeading(label: String?, officialTitle: String?): String {
        val name = label?.trim() ?: ""
        val extra = distinctTitle(name, officialTitle)
        return when {
            name.isEmpty() -> extra
            extra.isEmpty() -> name
            else -> "$name · $extra"
        }
    }

    @JvmStatic
    fun nextStillUrl(info: TvEpisodeMetadata, failed: Set<String>): String {
        val primary = info.stillUrl
        if (primary.isNotEmpty() && !failed.contains(primary)) return primary
        val alternatives = LinkedHashSet<String>()
        for (frame in info.frameUrls) {
            if (frame.isNullOrEmpty() || frame == primary || !alternatives.add(frame)) continue
            if (!failed.contains(frame)) return frame
            if (alternatives.size == 2) break
        }
        return ""
    }
}
