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
        // Fallback for AES-128 encrypted segments or non-aligned TS payloads hidden behind
        // fake PNG/JPEG/GIF/BMP/WebP image headers where raw 0x47 sync bytes are absent.
        return findDisguisedImagePayloadOffset(buf, limit)
    }

    @JvmStatic
    fun findDisguisedImagePayloadOffset(buf: ByteArray?, length: Int): Int {
        if (buf == null || length < 16) return 0
        val limit = min(buf.size, min(length, PROBE_LIMIT))
        val b0 = buf[0].toInt() and 0xFF
        val b1 = buf[1].toInt() and 0xFF
        val b2 = buf[2].toInt() and 0xFF
        val b3 = buf[3].toInt() and 0xFF

        // PNG: 89 50 4E 47 0D 0A 1A 0A -> walk chunks to IEND tail (or oversized private chunk)
        if (limit >= 24 && b0 == 0x89 && b1 == 0x50 && b2 == 0x4E && b3 == 0x47 &&
            (buf[4].toInt() and 0xFF) == 0x0D && (buf[5].toInt() and 0xFF) == 0x0A &&
            (buf[6].toInt() and 0xFF) == 0x1A && (buf[7].toInt() and 0xFF) == 0x0A
        ) {
            var pos = 8
            var privatePayloadOff = 0
            while (pos + 12 <= limit) {
                val chunkLen = ((buf[pos].toInt() and 0xFF) shl 24) or
                    ((buf[pos + 1].toInt() and 0xFF) shl 16) or
                    ((buf[pos + 2].toInt() and 0xFF) shl 8) or
                    (buf[pos + 3].toInt() and 0xFF)
                if (chunkLen < 0) break
                val t0 = buf[pos + 4].toInt() and 0xFF
                val t1 = buf[pos + 5].toInt() and 0xFF
                val t2 = buf[pos + 6].toInt() and 0xFF
                val t3 = buf[pos + 7].toInt() and 0xFF
                // IEND chunk: payload starts immediately after the 4-byte CRC
                if (t0 == 0x49 && t1 == 0x45 && t2 == 0x4E && t3 == 0x44) {
                    val afterIend = pos + 12 + chunkLen
                    if (afterIend in 12 until limit) return afterIend
                    break
                }
                // Oversized ancillary chunk (e.g. roUd) carrying raw media payload
                val isAncillary = (t0 and 0x20) != 0
                if (isAncillary && chunkLen >= 32 * 1024 && privatePayloadOff == 0) {
                    privatePayloadOff = pos + 8
                }
                val next = pos.toLong() + 12L + chunkLen.toLong()
                if (next <= pos.toLong() || next > limit.toLong()) {
                    if (privatePayloadOff > 0) return privatePayloadOff
                    break
                }
                pos = next.toInt()
            }
            if (privatePayloadOff > 0 && privatePayloadOff < limit) return privatePayloadOff
            return 0
        }

        // JPEG: FF D8 FF -> locate EOI (FF D9) followed by appended media bytes
        if (b0 == 0xFF && b1 == 0xD8 && b2 == 0xFF) {
            var pos = 2
            while (pos + 1 < limit) {
                if ((buf[pos].toInt() and 0xFF) == 0xFF && (buf[pos + 1].toInt() and 0xFF) == 0xD9) {
                    val afterEoi = pos + 2
                    if (afterEoi in 16 until limit && (limit - afterEoi) >= 16) {
                        return afterEoi
                    }
                }
                pos++
            }
            return 0
        }

        // BMP: 42 4D + little-endian 32-bit file size at offset 2
        if (b0 == 0x42 && b1 == 0x4D && limit >= 54) {
            val bmpSize = (buf[2].toInt() and 0xFF) or
                ((buf[3].toInt() and 0xFF) shl 8) or
                ((buf[4].toInt() and 0xFF) shl 16) or
                ((buf[5].toInt() and 0xFF) shl 24)
            if (bmpSize in 54 until limit && (limit - bmpSize) >= 16) {
                return bmpSize
            }
            return 0
        }

        // WebP / RIFF: "RIFF" + le32 size + "WEBP"
        if (limit >= 20 && b0 == 0x52 && b1 == 0x49 && b2 == 0x46 && b3 == 0x46 &&
            buf[8].toInt() == 0x57 && buf[9].toInt() == 0x45 &&
            buf[10].toInt() == 0x42 && buf[11].toInt() == 0x50
        ) {
            val riffSize = (buf[4].toInt() and 0xFF) or
                ((buf[5].toInt() and 0xFF) shl 8) or
                ((buf[6].toInt() and 0xFF) shl 16) or
                ((buf[7].toInt() and 0xFF) shl 24)
            val total = 8L + (riffSize.toLong() and 0xFFFFFFFFL)
            if (total in 20L until limit.toLong() && (limit.toLong() - total) >= 16L) {
                return total.toInt()
            }
            return 0
        }

        // GIF87a / GIF89a: locate 0x3B trailer near the head (tiny decoy GIF <= 64 KiB)
        if (limit >= 32 && b0 == 0x47 && b1 == 0x49 && b2 == 0x46 && b3 == 0x38 &&
            (buf[4].toInt() == 0x37 || buf[4].toInt() == 0x39) && buf[5].toInt() == 0x61
        ) {
            val gifScanEnd = min(limit - 16, 64 * 1024)
            for (i in 13 until gifScanEnd) {
                if ((buf[i].toInt() and 0xFF) == 0x3B) {
                    val afterGif = i + 1
                    if ((limit - afterGif) >= 16) return afterGif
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
