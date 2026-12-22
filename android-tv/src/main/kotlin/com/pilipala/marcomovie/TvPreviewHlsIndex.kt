// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.IOException
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

/** Public HLS VOD only. Timing comes from the declared durations, including discontinuities. */
internal class TvPreviewHlsIndex {
    class Segment(
        @JvmField val start: Int,
        @JvmField val end: Int,
        @JvmField val uri: URI?,
    )

    @JvmField
    val segments: MutableList<Segment> = ArrayList()
    private var variant: URI? = null
    private var variantRate: Long = Long.MAX_VALUE
    private var variantHasVideo: Boolean = false

    private fun considerVariant(attrs: String, u: URI) {
        val rate = BANDWIDTH.matcher(attrs)
        if (!rate.find()) return
        val bandwidth = try {
            rate.group(1)?.toLong() ?: return
        } catch (_: NumberFormatException) {
            return
        }
        val codecs = CODECS.matcher(attrs)
        val hasCodecs = codecs.find()
        val video = if (hasCodecs) (codecs.group(1) ?: "").lowercase(Locale.ROOT) else ""
        val hasVideo =
            attrs.contains("RESOLUTION=") ||
                video.contains("avc") ||
                video.contains("hvc") ||
                video.contains("hev") ||
                video.contains("av01") ||
                video.contains("vp09") ||
                video.contains("mp4v") ||
                video.contains("dvh")
        if (bandwidth <= 0L || (hasCodecs && !hasVideo) || (!hasVideo && variantHasVideo)) return
        if (variant == null || (hasVideo && !variantHasVideo) || bandwidth < variantRate) {
            variant = u
            variantRate = bandwidth
            variantHasVideo = hasVideo
        }
    }

    fun at(ms: Long): Segment? {
        var lo = 0
        var hi = segments.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val s = segments[mid]
            if (ms < s.start) {
                hi = mid - 1
            } else if (ms >= s.end) {
                lo = mid + 1
            } else {
                return if (s.uri == null) null else s
            }
        }
        return null
    }

    fun matchesPlaybackDuration(playerMs: Int): Boolean {
        if (segments.isEmpty()) return false
        val end = segments[segments.size - 1].end
        // A proxy may have removed ad periods from the playing timeline. Never show an unaligned
        // shot.
        return playerMs > 0 &&
            abs(end.toLong() - playerMs) <= max(3000, min(12000, end / 40))
    }

    companion object {
        private val RX_LINE_SPLIT: Pattern = Pattern.compile("\\r?\\n")
        private const val MAX_INDEX = 256 * 1024
        private val BANDWIDTH: Pattern = Pattern.compile("(?:^|,)BANDWIDTH=([0-9]+)(?:,|$)")
        private val CODECS: Pattern = Pattern.compile("(?:^|,)CODECS=\"([^\"]+)\"")

        @JvmStatic
        fun publicIndex(address: String?, headers: Map<String, String>?): URI? {
            if (address == null) return null
            return try {
                val uri = URI.create(address)
                val scheme = uri.scheme ?: return null
                if (!("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) ||
                    uri.host == null ||
                    uri.userInfo != null ||
                    uri.rawFragment != null
                ) {
                    return null
                }
                val rawPath = uri.path ?: ""
                val path = rawPath.lowercase(Locale.ROOT)
                val lowerUrl = address.lowercase(Locale.ROOT)
                if (path.endsWith(".m3u8") || lowerUrl.contains(".m3u8?") || lowerUrl.contains(".m3u8&")) {
                    uri
                } else {
                    null
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun resolveHlsUri(base: URI, raw: String): URI? {
            return try {
                val resolved = base.resolve(raw)
                val scheme = resolved.scheme ?: return null
                if (!("http".equals(scheme, ignoreCase = true) || "https".equals(scheme, ignoreCase = true)) ||
                    resolved.host == null ||
                    resolved.userInfo != null
                ) {
                    null
                } else {
                    resolved
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        @JvmStatic
        @Throws(IOException::class)
        fun load(uri: URI, budget: TvPreviewRangeFile.Budget): TvPreviewHlsIndex {
            var playlist = read(uri, budget)
            val v = playlist.variant
            if (v != null) playlist = read(v, budget)
            if (playlist.segments.isEmpty()) throw IOException("No VOD media playlist")
            return playlist
        }

        @Throws(IOException::class)
        private fun read(uri: URI, budget: TvPreviewRangeFile.Budget): TvPreviewHlsIndex =
            parse(
                uri,
                String(TvSeekStoryboard.download(uri, MAX_INDEX, budget), StandardCharsets.UTF_8),
            )

        @JvmStatic
        @Throws(IOException::class)
        fun parse(base: URI, doc: String): TvPreviewHlsIndex {
            val list = TvPreviewHlsIndex()
            if (doc.length > MAX_INDEX) throw IOException("Large HLS index")
            val lines = RX_LINE_SPLIT.split(doc.trim())
            if (lines.isEmpty() || lines[0].replace("\uFEFF", "").trim() != "#EXTM3U") {
                throw IOException("Invalid HLS")
            }
            var timeUs = 0L
            var durationUs = -1L
            var ended = false
            var master = false
            var gap = false
            var attrs: String? = null
            for (i in 1 until lines.size) {
                val s = lines[i].trim()
                if (s.isEmpty()) continue
                if ((s.startsWith("#EXT-X-KEY:") && s != "#EXT-X-KEY:METHOD=NONE") ||
                    s.startsWith("#EXT-X-SESSION-KEY") ||
                    s.startsWith("#EXT-X-BYTERANGE") ||
                    s.startsWith("#EXT-X-MAP") ||
                    s.startsWith("#EXT-X-I-FRAMES-ONLY") ||
                    s.startsWith("#EXT-X-SKIP") ||
                    s.startsWith("#EXT-X-PART:")
                ) {
                    throw IOException("Unsupported HLS timeline")
                }
                if (s == "#EXT-X-ENDLIST") {
                    ended = true
                    continue
                }
                if (s == "#EXT-X-GAP") {
                    gap = true
                    continue
                }
                if (s.startsWith("#EXT-X-STREAM-INF:")) {
                    if (attrs != null || list.segments.isNotEmpty()) {
                        throw IOException("Invalid HLS variant")
                    }
                    attrs = s.substring(18)
                    master = true
                    continue
                }
                if (s.startsWith("#EXTINF:")) {
                    if (master || ended || durationUs != -1L) {
                        throw IOException("Invalid HLS duration")
                    }
                    val comma = s.indexOf(',')
                    try {
                        val sec = s.substring(8, if (comma < 0) s.length else comma).toDouble()
                        if (!(sec > 0.0 && sec <= Int.MAX_VALUE / 1000.0)) {
                            throw NumberFormatException()
                        }
                        durationUs = (sec * 1_000_000.0).roundToLong()
                    } catch (_: NumberFormatException) {
                        throw IOException("Invalid HLS duration")
                    }
                    continue
                }
                if (s.startsWith("#")) continue
                var uri: URI? = resolveHlsUri(base, s)
                if (uri != null && uri.fragment != null) uri = null
                if (attrs != null) {
                    if (uri != null) list.considerVariant(attrs, uri)
                    attrs = null
                    continue
                }
                if (ended || durationUs < 1000L || list.segments.size >= 8192) {
                    throw IOException("Invalid HLS segments")
                }
                val start = ((timeUs + 500L) / 1000L).toInt()
                timeUs += durationUs
                if (timeUs > Int.MAX_VALUE.toLong() * 1000L) {
                    throw IOException("Long HLS playlist")
                }
                // Keep gaps in the time map. Unsafe or excessively long segments never become a
                // preview.
                list.segments.add(
                    Segment(
                        start,
                        ((timeUs + 500L) / 1000L).toInt(),
                        if (gap || durationUs > 30_000_000L) null else uri,
                    ),
                )
                durationUs = -1L
                gap = false
            }
            if (durationUs >= 0L ||
                attrs != null ||
                if (master) list.variant == null else (!ended || list.segments.isEmpty())
            ) {
                throw IOException("Incomplete or live HLS playlist")
            }
            return list
        }
    }
}
