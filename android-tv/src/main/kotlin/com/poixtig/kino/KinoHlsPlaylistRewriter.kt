// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.net.URI
import java.net.URL
import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.math.min

/**
 * Pure HLS playlist rewriting, MPEG-TS sync-byte offset probing, URL resolution, and conservative
 * VOD ad-block stripping extracted from [HlsStreamProxy].
 *
 * Precompiles all regexes, parses the playlist base [URL] once per rewrite pass, and avoids
 * per-segment allocations on large VOD M3U8 playlists.
 */
object KinoHlsPlaylistRewriter {
    private const val PROBE_LIMIT = 256 * 1024
    private const val TS_PACKET_SIZE = 188
    private val URI_ATTR: Pattern = Pattern.compile("URI=\"([^\"]+)\"")
    private val EXTINF_DURATION: Pattern = Pattern.compile("^#EXTINF:([0-9]+(?:\\.[0-9]+)?)")
    private val DIGITS_REGEX = Regex("[0-9]+")

    private class SegmentBlock {
        val lines = ArrayList<String>()
        var segmentCount = 0
        var durationSec = 0.0
        var adUrlHint = false
        var hostPathPrefix = ""
    }

    private fun stripQueryAndFragment(url: String): String {
        val q = url.indexOf('?')
        val h = url.indexOf('#')
        val cut = when {
            q >= 0 && h >= 0 -> min(q, h)
            q >= 0 -> q
            h >= 0 -> h
            else -> -1
        }
        return if (cut >= 0) url.substring(0, cut) else url
    }

    private fun parseBaseUrl(baseUrl: String?): URL? {
        if (baseUrl.isNullOrEmpty()) return null
        return try {
            URL(baseUrl)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveWithBase(parsedBase: URL?, relative: String?): String {
        if (relative == null) return ""
        val trimmed = relative.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        if (parsedBase == null) return trimmed
        return try {
            URL(parsedBase, trimmed).toString()
        } catch (_: Exception) {
            trimmed
        }
    }

    @JvmStatic
    fun findTsSyncOffset(buf: ByteArray?, length: Int): Int {
        if (buf == null || length <= 0) return 0
        val limit = min(buf.size, min(length, PROBE_LIMIT))
        if (limit >= TS_PACKET_SIZE + 1) {
            val nativeOff = com.poixtig.kino.media.KinoHlsNativeBridge.tryFindTsSyncOffset(buf, limit)
            if (nativeOff > 0) return nativeOff
            if (nativeOff == 0 && (buf[0].toInt() and 0xFF) == 0x47) return 0
        }
        if (limit >= TS_PACKET_SIZE * 2 + 1) {
            val maxStart = limit - TS_PACKET_SIZE * 2 - 1
            for (i in 0..maxStart) {
                if ((buf[i].toInt() and 0xFF) == 0x47 &&
                    (buf[i + TS_PACKET_SIZE].toInt() and 0xFF) == 0x47 &&
                    (buf[i + TS_PACKET_SIZE * 2].toInt() and 0xFF) == 0x47
                ) {
                    return i
                }
            }
        }
        if (limit >= TS_PACKET_SIZE + 1) {
            val maxStart = limit - TS_PACKET_SIZE - 1
            for (i in 0..maxStart) {
                if ((buf[i].toInt() and 0xFF) == 0x47 &&
                    (buf[i + TS_PACKET_SIZE].toInt() and 0xFF) == 0x47
                ) {
                    return i
                }
            }
        }
        return 0
    }

    @JvmStatic
    fun resolveUrl(baseUrl: String?, relative: String?): String {
        if (relative == null) return ""
        val trimmed = relative.trim()
        if (trimmed.isEmpty()) return ""
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val parsedBase = parseBaseUrl(baseUrl) ?: return trimmed
        return resolveWithBase(parsedBase, trimmed)
    }

    @JvmStatic
    fun rewritePlaylist(
        content: String?,
        baseUrl: String?,
        stripAds: Boolean,
        rewriter: HlsStreamProxy.LinkRewriter,
    ): String {
        if (content == null) return ""
        val parsedBase = parseBaseUrl(baseUrl)
        val effectiveContent =
            if (stripAds) {
                com.poixtig.kino.media.KinoHlsNativeBridge.tryStripVodAds(content, baseUrl)
            } else {
                null
            }
        var lines: List<String> = (effectiveContent ?: content).lineSequence().toList()
        if (stripAds && effectiveContent == null) {
            lines = stripDiscontinuityAdsInternal(lines, parsedBase)
        }
        val out = StringBuilder(content.length + 512)
        var nextIsVariantPlaylist = false
        for (i in lines.indices) {
            val line = lines[i]
            val trimmed = line.trim()
            if (i > 0) out.append('\n')
            if (trimmed.isEmpty()) {
                out.append(line)
                continue
            }
            if (trimmed.startsWith("#")) {
                if (trimmed.startsWith("#EXT-X-STREAM-INF")) {
                    nextIsVariantPlaylist = true
                }
                if (trimmed.contains("URI=\"")) {
                    val isMediaPlaylistTag =
                        trimmed.startsWith("#EXT-X-MEDIA") ||
                            trimmed.startsWith("#EXT-X-I-FRAME-STREAM-INF")
                    val m = URI_ATTR.matcher(line)
                    val sb = StringBuffer()
                    while (m.find()) {
                        val rawUri = m.group(1) ?: ""
                        val resolved = resolveWithBase(parsedBase, rawUri)
                        val isPlaylist =
                            isMediaPlaylistTag &&
                                resolved.lowercase(Locale.ROOT).contains(".m3u")
                        val replacement =
                            if (Cms.isHttp(resolved)) {
                                rewriter.rewrite(resolved, isPlaylist, !isPlaylist)
                            } else {
                                rawUri
                            }
                        m.appendReplacement(
                            sb,
                            Matcher.quoteReplacement("URI=\"$replacement\""),
                        )
                    }
                    m.appendTail(sb)
                    out.append(sb)
                } else {
                    out.append(line)
                }
            } else {
                val resolved = resolveWithBase(parsedBase, trimmed)
                if (Cms.isHttp(resolved)) {
                    val isPlaylist =
                        nextIsVariantPlaylist ||
                            stripQueryAndFragment(resolved)
                                .lowercase(Locale.ROOT)
                                .endsWith(".m3u8")
                    out.append(rewriter.rewrite(resolved, isPlaylist, false))
                } else {
                    out.append(line)
                }
                nextIsVariantPlaylist = false
            }
        }
        return out.toString()
    }

    @JvmStatic
    fun stripDiscontinuityAds(lines: List<String>?, baseUrl: String?): List<String> {
        if (lines == null) return emptyList()
        return stripDiscontinuityAdsInternal(lines, parseBaseUrl(baseUrl))
    }

    private fun stripDiscontinuityAdsInternal(lines: List<String>, parsedBase: URL?): List<String> {
        var isVod = false
        var hasDiscontinuity = false
        for (line in lines) {
            val t = line.trim()
            if ("#EXT-X-ENDLIST" == t || "#EXT-X-PLAYLIST-TYPE:VOD" == t) {
                isVod = true
            } else if ("#EXT-X-DISCONTINUITY" == t) {
                hasDiscontinuity = true
            }
        }
        if (!isVod) return lines
        if (!hasDiscontinuity) return stripMinorityClusterAdsInternal(lines, parsedBase)

        val header = ArrayList<String>()
        val footer = ArrayList<String>()
        val blocks = ArrayList<SegmentBlock>()
        var current: SegmentBlock? = null
        var inFooter = false
        var pendingDuration = 0.0

        for (line in lines) {
            val t = line.trim()
            if ("#EXT-X-ENDLIST" == t) {
                inFooter = true
                footer.add(line)
                continue
            }
            if (inFooter) {
                footer.add(line)
                continue
            }
            if ("#EXT-X-DISCONTINUITY" == t) {
                current = SegmentBlock()
                blocks.add(current)
                pendingDuration = 0.0
                continue
            }
            val isSegmentMeta =
                t.startsWith("#EXTINF:") ||
                    t.startsWith("#EXT-X-BYTERANGE:") ||
                    t.startsWith("#EXT-X-PROGRAM-DATE-TIME:")
            if (current == null && (isSegmentMeta || (t.isNotEmpty() && !t.startsWith("#")))) {
                current = SegmentBlock()
                blocks.add(current)
            }
            if (current == null) {
                header.add(line)
                continue
            }
            current.lines.add(line)
            if (t.startsWith("#EXTINF:")) {
                val m = EXTINF_DURATION.matcher(t)
                if (m.find()) {
                    pendingDuration = m.group(1)?.toDoubleOrNull() ?: 0.0
                }
            } else if (t.isNotEmpty() && !t.startsWith("#")) {
                current.segmentCount++
                current.durationSec += pendingDuration
                pendingDuration = 0.0
                val resolved = resolveWithBase(parsedBase, t)
                if (current.hostPathPrefix.isEmpty()) {
                    current.hostPathPrefix = urlPrefixSignature(resolved)
                }
                if (!current.adUrlHint) {
                    val lower = resolved.lowercase(Locale.ROOT)
                    if (lower.contains("/ad/") ||
                        lower.contains("/ads/") ||
                        lower.contains("adjump") ||
                        lower.contains("advert") ||
                        lower.contains("_ad_") ||
                        lower.contains("-ad-")
                    ) {
                        current.adUrlHint = true
                    }
                }
            }
        }
        if (blocks.size < 2) return lines

        val prefixDurations = LinkedHashMap<String, Double>()
        var totalDuration = 0.0
        for (b in blocks) {
            totalDuration += b.durationSec
            if (b.hostPathPrefix.isNotEmpty()) {
                val prev = prefixDurations[b.hostPathPrefix] ?: 0.0
                prefixDurations[b.hostPathPrefix] = prev + b.durationSec
            }
        }
        if (totalDuration <= 0.0) return lines

        var dominantPrefix = ""
        var dominantDuration = -1.0
        for ((prefix, dur) in prefixDurations) {
            if (dur > dominantDuration) {
                dominantDuration = dur
                dominantPrefix = prefix
            }
        }

        val kept = ArrayList<SegmentBlock>()
        var removedDuration = 0.0
        for (i in blocks.indices) {
            val b = blocks[i]
            val shortBlock = b.segmentCount in 1..20 && b.durationSec <= 60.0
            val foreignPrefix =
                dominantPrefix.isNotEmpty() &&
                    b.hostPathPrefix.isNotEmpty() &&
                    dominantPrefix != b.hostPathPrefix
            val likelyAd = shortBlock && (b.adUrlHint || (i > 0 && foreignPrefix))
            if (likelyAd) {
                removedDuration += b.durationSec
            } else {
                kept.add(b)
            }
        }
        if (kept.isEmpty() || removedDuration <= 0.0 || removedDuration > totalDuration * 0.40) {
            return stripMinorityClusterAdsInternal(lines, parsedBase)
        }
        val rebuilt = ArrayList<String>(lines.size)
        rebuilt.addAll(header)
        for (i in kept.indices) {
            if (i > 0) rebuilt.add("#EXT-X-DISCONTINUITY")
            rebuilt.addAll(kept[i].lines)
        }
        rebuilt.addAll(footer)
        return rebuilt
    }

    @JvmStatic
    fun stripMinorityClusterAds(lines: List<String>?, baseUrl: String?): List<String> {
        if (lines == null || lines.size < 20) return lines ?: emptyList()
        return stripMinorityClusterAdsInternal(lines, parseBaseUrl(baseUrl))
    }

    private fun stripMinorityClusterAdsInternal(lines: List<String>, parsedBase: URL?): List<String> {
        if (lines.size < 20) return lines
        val header = ArrayList<String>()
        val footer = ArrayList<String>()
        val segLines = ArrayList<List<String>>()
        val segSigs = ArrayList<String>()
        val segDurs = ArrayList<Double>()
        val pending = ArrayList<String>()
        var pendingDur = 0.0
        var seenFirstSeg = false

        for (line in lines) {
            val t = line.trim()
            if (t.isEmpty()) continue
            if (t.startsWith("#")) {
                if ("#EXT-X-ENDLIST" == t) {
                    footer.add(line)
                } else if (!seenFirstSeg &&
                    !t.startsWith("#EXTINF:") &&
                    !t.startsWith("#EXT-X-BYTERANGE") &&
                    !t.startsWith("#EXT-X-PROGRAM-DATE-TIME")
                ) {
                    header.add(line)
                } else {
                    if (t.startsWith("#EXTINF:")) {
                        val comma = t.indexOf(',')
                        val num =
                            if (comma > 8) t.substring(8, comma).trim() else t.substring(8).trim()
                        pendingDur = num.toDoubleOrNull() ?: 0.0
                    }
                    pending.add(line)
                }
            } else {
                seenFirstSeg = true
                val entry = ArrayList<String>(pending.size + 1)
                entry.addAll(pending)
                entry.add(line)
                pending.clear()
                segLines.add(entry)
                segDurs.add(if (pendingDur > 0.0) pendingDur else 4.0)
                pendingDur = 0.0
                val resolved = resolveWithBase(parsedBase, t)
                segSigs.add(segmentStemSignature(resolved))
            }
        }
        val n = segLines.size
        if (n < 15) return lines

        val counts = LinkedHashMap<String, Int>()
        var totalDur = 0.0
        for (i in 0 until n) {
            val sig = segSigs[i]
            counts[sig] = (counts[sig] ?: 0) + 1
            totalDur += segDurs[i]
        }
        var dominant = ""
        var dominantCount = 0
        for ((sig, count) in counts) {
            if (count > dominantCount) {
                dominantCount = count
                dominant = sig
            }
        }
        if (dominant.isEmpty() || dominantCount * 100 < n * 75) return lines

        val drop = BooleanArray(n)
        var removedDur = 0.0
        var removedCount = 0
        var i = 0
        while (i < n) {
            if (dominant == segSigs[i]) {
                i++
                continue
            }
            val start = i
            var runDur = 0.0
            while (i < n && dominant != segSigs[i]) {
                runDur += segDurs[i]
                i++
            }
            val runLen = i - start
            if (runLen in 1..12 && runDur <= 45.0) {
                for (k in start until i) drop[k] = true
                removedDur += runDur
                removedCount += runLen
            }
        }
        if (removedCount == 0 || removedDur > totalDur * 0.20 || removedCount * 100 > n * 15) {
            return lines
        }
        val rebuilt = ArrayList<String>(lines.size)
        rebuilt.addAll(header)
        var hadKeptBefore = false
        var skippedSinceLastKept = false
        for (idx in 0 until n) {
            if (drop[idx]) {
                if (hadKeptBefore) skippedSinceLastKept = true
                continue
            }
            if (skippedSinceLastKept) {
                rebuilt.add("#EXT-X-DISCONTINUITY")
                skippedSinceLastKept = false
            }
            rebuilt.addAll(segLines[idx])
            hadKeptBefore = true
        }
        rebuilt.addAll(footer)
        return rebuilt
    }

    private fun segmentStemSignature(url: String): String {
        return try {
            val u = URI(url)
            val host = u.host?.lowercase(Locale.ROOT) ?: ""
            val path = u.path ?: "/"
            val slash = path.lastIndexOf('/')
            val dir = if (slash > 0) path.substring(0, slash) else "/"
            val file = if (slash >= 0) path.substring(slash + 1) else path
            val dot = file.lastIndexOf('.')
            val stem = if (dot > 0) file.substring(0, dot) else file
            val normalizedStem = DIGITS_REGEX.replace(stem, "#")
            "$host$dir/$normalizedStem"
        } catch (_: Exception) {
            ""
        }
    }

    private fun urlPrefixSignature(url: String): String {
        return try {
            val u = URI(url)
            val host = u.host?.lowercase(Locale.ROOT) ?: ""
            val path = u.path ?: "/"
            val slash = path.lastIndexOf('/')
            val dir = if (slash > 0) path.substring(0, slash) else "/"
            "$host$dir"
        } catch (_: Exception) {
            ""
        }
    }
}
