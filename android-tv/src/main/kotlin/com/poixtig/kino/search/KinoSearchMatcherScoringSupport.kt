// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.search

import com.poixtig.kino.*

import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern

internal object KinoSearchMatcherScoringSupport {
    private val MULTI_SPACE: Pattern = Pattern.compile("\\s+")
    private val DECOR_PUNCT: Pattern =
        Pattern.compile("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。/\\\\]+")
    private val ASCII_CAM_TOKEN: Pattern =
        Pattern.compile("(?<![a-z0-9])(?:ts|tc|cam|hdtc|hdts)(?![a-z0-9])")
    private val ASCII_ISO_TOKEN: Pattern =
        Pattern.compile("(?<![a-z0-9])(?:bd-?iso|bdmv|iso)(?![a-z0-9])")
    private val ASCII_4K_TOKEN: Pattern =
        Pattern.compile("(?<![a-z0-9])(?:4k|2160p?|uhd)(?![a-z0-9])")
    private val ASCII_1080_TOKEN: Pattern =
        Pattern.compile("(?<![a-z0-9])(?:1080p?|fhd|blu-?ray|bdrip)(?![a-z0-9])")
    private val ASCII_720_TOKEN: Pattern =
        Pattern.compile("(?<![a-z0-9])(?:720p?|hdrip)(?![a-z0-9])")

    @JvmStatic
    fun normalizeStrict(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val nfkc = Normalizer.normalize(raw, Normalizer.Form.NFKC)
        val trimmed = nfkc.trim()
        if (trimmed.isEmpty()) return ""
        return MULTI_SPACE.matcher(trimmed).replaceAll(" ").lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun encodeKeyPart(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val len = raw.length
        var needsEscape = false
        for (i in 0 until len) {
            val c = raw[i]
            if (c == '%' || c == ':') {
                needsEscape = true
                break
            }
        }
        if (!needsEscape) return raw
        val sb = StringBuilder(len + 8)
        for (i in 0 until len) {
            when (val c = raw[i]) {
                '%' -> sb.append("%25")
                ':' -> sb.append("%3A")
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun decodeKeyPart(encoded: String?): String {
        if (encoded.isNullOrEmpty()) return ""
        if (encoded.indexOf('%') < 0) return encoded
        val len = encoded.length
        val sb = StringBuilder(len)
        var i = 0
        while (i < len) {
            val c = encoded[i]
            if (c == '%' && i + 2 < len) {
                val h1 = encoded[i + 1]
                val h2 = encoded[i + 2]
                if (h1 == '3' && (h2 == 'A' || h2 == 'a')) {
                    sb.append(':')
                    i += 3
                    continue
                }
                if (h1 == '2' && h2 == '5') {
                    sb.append('%')
                    i += 3
                    continue
                }
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }

    @JvmStatic
    fun normalizeCompact(raw: String?): String {
        val s = normalizeStrict(raw)
        if (s.isEmpty()) return ""
        return DECOR_PUNCT.matcher(s).replaceAll("")
    }

    private fun isOrderedSubsequence(text: String, pattern: String): Boolean {
        if (pattern.isEmpty()) return true
        var pi = 0
        val plen = pattern.length
        var i = 0
        while (i < text.length && pi < plen) {
            if (text[i] == pattern[pi]) pi++
            i++
        }
        return pi == plen
    }

    private fun matchedUniqueCharCount(text: String, pattern: String): Int {
        if (text.isEmpty() || pattern.isEmpty()) return 0
        var matched = 0
        for (i in pattern.indices) {
            if (text.indexOf(pattern[i]) >= 0) matched++
        }
        return matched
    }

    @JvmStatic
    fun matchTier(rawTitle: String?, rawQuery: String?, exactMode: Boolean): Int {
        val strictQ = normalizeStrict(rawQuery)
        if (strictQ.isEmpty()) return 1
        val strictT = normalizeStrict(rawTitle)
        if (strictT.isEmpty()) return 0
        val compactQ = normalizeCompact(strictQ)
        val compactT = normalizeCompact(strictT)
        if (compactQ.isEmpty() || compactT.isEmpty()) return 0

        if (strictT == strictQ || compactT == compactQ) return 5
        if (strictT.startsWith(strictQ) || compactT.startsWith(compactQ)) return 4
        if (strictT.contains(strictQ) || compactT.contains(compactQ)) return 3

        val tokens = strictQ.split(" ")
        if (tokens.size > 1) {
            var allTokens = true
            for (tok in tokens) {
                val ct = normalizeCompact(tok)
                if (ct.isNotEmpty() && !compactT.contains(ct)) {
                    allTokens = false
                    break
                }
            }
            if (allTokens) return 3
        }

        if (exactMode) return 0

        val variants = SearchVariants.sequelVariants(rawQuery)
        for (v in variants) {
            val cv = normalizeCompact(v)
            if (cv.isNotEmpty() && compactT.contains(cv)) return 2
        }

        if (compactQ.length >= 2 && isOrderedSubsequence(compactT, compactQ)) {
            return 2
        }

        val overlap = matchedUniqueCharCount(compactT, compactQ)
        if (compactQ.length == 1) {
            return if (overlap >= 1) 1 else 0
        }
        return if (overlap * 2 >= compactQ.length) 1 else 0
    }

    private fun combinedQualityText(site: Cms.Site?, video: Cms.Video?): String {
        val sb = StringBuilder(96)
        if (video != null) {
            if (video.title != null) sb.append(video.title).append(' ')
            if (video.remarks != null) sb.append(video.remarks).append(' ')
            if (video.tag != null) sb.append(video.tag).append(' ')
        }
        if (site != null && site.name != null) {
            sb.append(site.name)
        }
        return sb.toString().lowercase(Locale.ROOT)
    }

    @JvmStatic
    fun qualityScore(site: Cms.Site?, video: Cms.Video?): Int {
        if (video == null) return 0
        val text = combinedQualityText(site, video)
        val netdisk = site != null && site.isNetdiskSite()

        val cam =
            text.contains("枪版") ||
                text.contains("抢先") ||
                text.contains("尝鲜") ||
                ASCII_CAM_TOKEN.matcher(text).find()
        if (cam) {
            var score = -180
            if (video.poster != null && video.poster.trim().isNotEmpty()) score += 20
            return score
        }

        val isIso = text.contains("原盘") || ASCII_ISO_TOKEN.matcher(text).find()
        val isRemux = text.contains("remux") || text.contains("无损重封装")
        val is4k =
            text.contains("臻彩") ||
                text.contains("帧享") ||
                text.contains("超高清") ||
                ASCII_4K_TOKEN.matcher(text).find()
        val is1080 =
            text.contains("蓝光") ||
                text.contains("高码") ||
                text.contains("超清") ||
                ASCII_1080_TOKEN.matcher(text).find()
        val is720 = text.contains("高清") || ASCII_720_TOKEN.matcher(text).find()

        var score =
            when {
                isIso -> if (netdisk) 620 else 600
                isRemux -> if (netdisk) 540 else 520
                netdisk && is4k -> 460
                is4k -> 380
                netdisk && is1080 -> 280
                is1080 -> 220
                netdisk -> 160
                is720 -> 120
                else -> 60
            }

        if (text.contains("杜比视界") ||
            text.contains("dolby vision") ||
            text.contains("dovi") ||
            text.contains("hdr10+") ||
            text.contains("hdr vivid") ||
            text.contains("菁彩hdr")
        ) {
            score += 35
        } else if (text.contains("hdr") || text.contains("臻彩")) {
            score += 20
        }
        if (text.contains("全景声") ||
            text.contains("atmos") ||
            text.contains("truehd") ||
            text.contains("dts-hd") ||
            text.contains("dtshd")
        ) {
            score += 25
        }
        if (text.contains("60fps") ||
            text.contains("60帧") ||
            text.contains("120fps") ||
            text.contains("高帧")
        ) {
            score += 15
        }
        if (video.poster != null && video.poster.trim().isNotEmpty()) {
            score += 20
        }
        if (TvTitleNormalizer.extractYearFallback(video.year, video.title).isNotEmpty()) {
            score += 10
        }
        return score
    }

    @JvmStatic
    fun qualityBadge(site: Cms.Site?, video: Cms.Video?): String {
        if (video == null) return ""
        val text = combinedQualityText(site, video)
        val netdisk = site != null && site.isNetdiskSite()
        if (text.contains("枪版") ||
            text.contains("抢先") ||
            text.contains("尝鲜") ||
            ASCII_CAM_TOKEN.matcher(text).find()
        ) {
            return "抢先"
        }
        if (text.contains("原盘") || ASCII_ISO_TOKEN.matcher(text).find()) {
            return "原盘"
        }
        if (text.contains("remux") || text.contains("无损重封装")) {
            return "REMUX"
        }
        if (text.contains("臻彩") ||
            text.contains("帧享") ||
            text.contains("超高清") ||
            ASCII_4K_TOKEN.matcher(text).find()
        ) {
            return if (netdisk) "4K网盘" else "4K"
        }
        if (text.contains("蓝光") || text.contains("blu-ray") || text.contains("bluray")) {
            return if (netdisk) "蓝光网盘" else "蓝光"
        }
        if (text.contains("高码") || text.contains("超清") || ASCII_1080_TOKEN.matcher(text).find()) {
            return if (netdisk) "1080P网盘" else "1080P"
        }
        return if (netdisk) "网盘" else ""
    }

    @JvmStatic
    fun masterTitleKey(video: Cms.Video?): String {
        if (video == null || video.title == null) return ""
        val cleaned = TvTitleNormalizer.cleanDisplayTitle(video.title)
        val compact = normalizeCompact(cleaned)
        return if (compact.isEmpty()) normalizeCompact(video.title) else compact
    }
}
