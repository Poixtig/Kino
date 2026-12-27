// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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

    private val EP_SIZE_RE = Regex(
        """(?<![A-Za-z0-9])(\d+(?:\.\d+)?)\s*(TB|TiB|GB|GiB|MB|MiB|G|M|T)(?![A-Za-z0-9])""",
        RegexOption.IGNORE_CASE,
    )
    private val EP_RUNTIME_ZH_RE = Regex("""片长\s*(\d{1,4})\s*分钟""")
    private val EP_DURATION_CLOCK_RE = Regex("""\b(?:(\d{1,2}):)?(\d{1,2}):(\d{2})\b""")

    private fun formatByteSize(bytes: Long): String {
        if (bytes <= 0L) return ""
        val gib = bytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        if (gib >= 100.0) return String.format(java.util.Locale.US, "%.0f GB", gib)
        if (gib >= 10.0) return String.format(java.util.Locale.US, "%.1f GB", gib)
        if (gib >= 1.0) return String.format(java.util.Locale.US, "%.2f GB", gib)
        val mib = bytes.toDouble() / (1024.0 * 1024.0)
        if (mib >= 1.0) return String.format(java.util.Locale.US, "%.0f MB", mib)
        return ""
    }

    /** Extracts a compact file-size badge (e.g. "91.9 GB", "6.71 GB", "850 MB") for episode cards. */
    @JvmStatic
    fun extractFileSizeLabel(ep: Cms.Episode?): String {
        if (ep == null) return ""
        val media = ep.media
        for (k in arrayOf("size", "file_size", "fileSize", "bytes", "contentLength")) {
            val rawNum = media.optLong(k, -1L)
            if (rawNum > 1024L * 1024L) {
                return formatByteSize(rawNum)
            }
            val rawStr = media.optString(k, "").trim()
            if (rawStr.isNotEmpty()) {
                val asLong = rawStr.toLongOrNull()
                if (asLong != null && asLong > 1024L * 1024L) {
                    return formatByteSize(asLong)
                }
                val m = EP_SIZE_RE.find(rawStr)
                if (m != null) return formatMatchedSize(m)
            }
        }
        val details = ep.details
        if (details != null) {
            for (k in arrayOf("size", "file_size", "fileSize", "bytes")) {
                val rawNum = details.optLong(k, -1L)
                if (rawNum > 1024L * 1024L) return formatByteSize(rawNum)
            }
        }
        val name = ep.name.trim()
        if (name.isEmpty()) return ""
        val m = EP_SIZE_RE.find(name) ?: return ""
        return formatMatchedSize(m)
    }

    private fun formatMatchedSize(m: MatchResult): String {
        val value = m.groupValues[1].toDoubleOrNull() ?: return ""
        if (value <= 0.0) return ""
        val unitRaw = m.groupValues[2].uppercase(java.util.Locale.ROOT)
        val unit = when {
            unitRaw.startsWith("T") -> "TB"
            unitRaw.startsWith("G") -> "GB"
            unitRaw.startsWith("M") -> "MB"
            else -> return ""
        }
        // Avoid matching single-digit "5G" / "3G" wireless tokens unless decimal or explicit GB.
        if (unit == "GB" && unitRaw == "G" && !m.groupValues[1].contains('.') && value < 10.0) {
            return ""
        }
        return when {
            unit == "TB" -> String.format(java.util.Locale.US, "%.2f TB", value)
            unit == "GB" && value >= 100.0 -> String.format(java.util.Locale.US, "%.0f GB", value)
            unit == "GB" && value >= 10.0 -> String.format(java.util.Locale.US, "%.1f GB", value)
            unit == "GB" -> String.format(java.util.Locale.US, "%.2f GB", value)
            else -> String.format(java.util.Locale.US, "%.0f MB", value)
        }
    }

    private fun formatMinutesLabel(minutes: Int): String {
        if (minutes !in 1..600) return ""
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${h}h ${m}m"
            h > 0 -> "${h}h"
            else -> "${m}m"
        }
    }

    private fun formatDurationSeconds(totalSec: Long): String {
        if (totalSec <= 0L) return ""
        val h = totalSec / 3600L
        val m = (totalSec % 3600L) / 60L
        val s = totalSec % 60L
        return if (h > 0L) {
            String.format(java.util.Locale.US, "%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "%02d:%02d", m, s)
        }
    }

    /** Extracts a compact duration badge (e.g. "48m", "2h 14m", "45:20") for episode cards. */
    @JvmStatic
    fun extractDurationLabel(ep: Cms.Episode?, metadata: TvEpisodeMetadata?): String {
        val media = ep?.media
        if (media != null) {
            val durMs = media.optLong("durationMs", -1L)
            if (durMs >= 60_000L) return formatDurationSeconds(durMs / 1000L)
            val durSec = media.optLong("duration", -1L)
            if (durSec >= 60L) {
                return if (durSec > 36_000L) formatDurationSeconds(durSec / 1000L) else formatDurationSeconds(durSec)
            }
            val rt = media.optInt("runtime", 0)
            if (rt in 1..600) return formatMinutesLabel(rt)
        }
        val details = ep?.details
        if (details != null) {
            val rt = details.optInt("runtime", 0)
            if (rt in 1..600) return formatMinutesLabel(rt)
            val durSec = details.optLong("duration", -1L)
            if (durSec >= 60L) {
                return if (durSec > 36_000L) formatDurationSeconds(durSec / 1000L) else formatDurationSeconds(durSec)
            }
        }
        val facts = metadata?.broadcastFacts?.trim().orEmpty()
        if (facts.isNotEmpty()) {
            val m = EP_RUNTIME_ZH_RE.find(facts)
            if (m != null) {
                val mins = m.groupValues[1].toIntOrNull() ?: 0
                if (mins in 1..600) return formatMinutesLabel(mins)
            }
        }
        val name = ep?.name.orEmpty()
        if (name.isNotEmpty()) {
            val cm = EP_DURATION_CLOCK_RE.find(name)
            if (cm != null) return cm.value
        }
        return ""
    }
}
