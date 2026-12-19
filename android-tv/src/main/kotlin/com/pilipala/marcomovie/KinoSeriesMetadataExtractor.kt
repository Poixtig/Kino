// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.net.URL
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.roundToLong

/**
 * Pure episode file-size/spec extraction and TMDB proxy/region normalization extracted from
 * [TvSeriesScraper] and [TvTmdbArtworkClient].
 */
object KinoSeriesMetadataExtractor {

    private val EPISODE_FILE_SIZE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])(\\d+(?:\\.\\d{1,2})?)\\s*(tb|tib|gb|gib|mb|mib)(?=$|[^a-z0-9])"
    )
    private val BRACKET_SHORT_SIZE_PATTERN: Pattern =
        Pattern.compile("(?i)[\\[【(（]\\s*(\\d+(?:\\.\\d{1,2})?)\\s*(t|g|m)\\s*[\\]】)）]")
    private val DECIMAL_SHORT_SIZE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?<![0-9]\\.)(?<![a-z0-9])(\\d{1,4}\\.\\d{1,2})\\s*(t|g|m)(?![a-z0-9])"
    )
    private val DELIMITED_SHORT_SIZE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[丨|/_\\-\\s]|^)(\\d{2,4})\\s*(m)(?=$|[^a-z0-9])|(?:[丨|])+\\s*(\\d{1,3})\\s*(g)(?=$|[^a-z0-9])"
    )
    private val URL_BYTE_PARAM_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[?&;\"'\\s]|^)(?:file_?size|fsize|size|bytes)\\s*[:=]\\s*(\\d{8,12})(?=$|[^0-9])"
    )
    private val SPIDER_EXT_SIZE_PATTERN: Pattern = Pattern.compile(
        "(?i)\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|iso|flv|wmv|rmvb)[+|*#$]+(\\d{8,12})(?=$|[+|*#$&?])"
    )
    private val URL_SCHEME_HOST_PATTERN: Pattern = Pattern.compile("(?i)^https?://[^/?#]+")
    private val STANDALONE_DV_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])dv(?:$|[^a-z0-9])")
    private val STANDALONE_HQ_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])hq(?:$|[^a-z0-9])")
    private val HIGH_FPS_PATTERN: Pattern =
        Pattern.compile("(?i)(?:(?:60|120)\\s*(?:fps|帧)|(?:^|[^a-z0-9])hfr(?:$|[^a-z0-9]))")

    // Precompiled ISO-2 word-boundary patterns for TMDB area normalization
    private val ISO_JP = Pattern.compile("\\bjp\\b")
    private val ISO_KR = Pattern.compile("\\bkr\\b")
    private val ISO_CN = Pattern.compile("\\bcn\\b")
    private val ISO_HK = Pattern.compile("\\bhk\\b")
    private val ISO_TW = Pattern.compile("\\btw\\b")
    private val ISO_US = Pattern.compile("\\busa?\\b")
    private val ISO_GB = Pattern.compile("\\b(?:uk|gb)\\b")
    private val ISO_FR = Pattern.compile("\\bfr\\b")
    private val ISO_DE = Pattern.compile("\\bde\\b")
    private val ISO_TH = Pattern.compile("\\bth\\b")
    private val ISO_IN = Pattern.compile("\\bin\\b")
    private val ISO_ES = Pattern.compile("\\bes\\b")
    private val ISO_IT = Pattern.compile("\\bit\\b")
    private val ISO_RU = Pattern.compile("\\bru\\b")
    private val ISO_CA = Pattern.compile("\\bca\\b")
    private val ISO_AU = Pattern.compile("\\bau\\b")

    private fun trimTrailingDecimalZeros(raw: String): String {
        if (raw.indexOf('.') < 0) return raw
        var end = raw.length
        while (end > 0 && raw[end - 1] == '0') end--
        if (end > 0 && raw[end - 1] == '.') end--
        return raw.substring(0, end)
    }

    @JvmStatic
    fun extractUrlSpecText(epUrl: String?): String {
        if (epUrl == null) return ""
        val trimmed = epUrl.trim()
        if (trimmed.isEmpty()) return ""
        val withoutHost = URL_SCHEME_HOST_PATTERN.matcher(trimmed).replaceFirst("")
        val decoded = MediaBadges.percentDecodeUtf8PreservePlus(withoutHost)
        return decoded?.trim().orEmpty()
    }

    @JvmStatic
    fun extractHumanReadableSizeTag(text: String?): String {
        if (text == null || text.trim().isEmpty()) return ""
        var num = ""
        var unit = ""
        val m = EPISODE_FILE_SIZE_PATTERN.matcher(text)
        if (m.find()) {
            num = m.group(1).orEmpty()
            unit = m.group(2).orEmpty()
        } else {
            val bm = BRACKET_SHORT_SIZE_PATTERN.matcher(text)
            if (bm.find()) {
                num = bm.group(1).orEmpty()
                unit = bm.group(2).orEmpty()
            } else {
                val dm = DECIMAL_SHORT_SIZE_PATTERN.matcher(text)
                if (dm.find()) {
                    num = dm.group(1).orEmpty()
                    unit = dm.group(2).orEmpty()
                } else {
                    val sm = DELIMITED_SHORT_SIZE_PATTERN.matcher(text)
                    while (sm.find()) {
                        val gNum = sm.group(1) ?: sm.group(3)
                        val gUnit = sm.group(2) ?: sm.group(4)
                        val value = TvSeriesScraper.parsePositiveInt(gNum)
                        if ("m".equals(gUnit, ignoreCase = true) && value < 25) continue
                        if ("g".equals(gUnit, ignoreCase = true) && (value <= 0 || value > 500)) continue
                        num = gNum.orEmpty()
                        unit = gUnit.orEmpty()
                        break
                    }
                }
            }
        }
        if (num.isEmpty() || unit.isEmpty()) return ""
        num = trimTrailingDecimalZeros(num)
        val u = when (unit.uppercase(Locale.ROOT)) {
            "T", "TIB" -> "TB"
            "G", "GIB" -> "GB"
            "M", "MIB" -> "MB"
            else -> unit.uppercase(Locale.ROOT)
        }
        return num + u
    }

    @JvmStatic
    fun matchByteSizeString(input: String?): String {
        if (input.isNullOrEmpty()) return ""
        val pm = URL_BYTE_PARAM_PATTERN.matcher(input)
        if (pm.find()) return pm.group(1).orEmpty()
        val em = SPIDER_EXT_SIZE_PATTERN.matcher(input)
        if (em.find()) return em.group(1).orEmpty()
        return ""
    }

    @JvmStatic
    fun formatByteSizeTag(digits: String?): String {
        if (digits.isNullOrEmpty()) return ""
        return try {
            val bytes = digits.toLong()
            if (bytes < 20_000_000L || bytes > 250_000_000_000L) return ""
            val gb = bytes / (1024.0 * 1024.0 * 1024.0)
            if (gb >= 1.0) {
                val formatted = trimTrailingDecimalZeros(String.format(Locale.US, "%.1f", gb))
                "${formatted}GB"
            } else {
                val mb = (bytes / (1024.0 * 1024.0)).roundToLong()
                if (mb >= 20L) "${mb}MB" else ""
            }
        } catch (_: NumberFormatException) {
            ""
        }
    }

    @JvmStatic
    fun extractEpisodeSizeTag(rawName: String?, epUrl: String?): String {
        val tag = extractHumanReadableSizeTag(rawName)
        if (tag.isNotEmpty()) return tag
        val urlSpec = extractUrlSpecText(epUrl)
        if (urlSpec.isEmpty()) return ""
        val urlTag = extractHumanReadableSizeTag(urlSpec)
        if (urlTag.isNotEmpty()) return urlTag
        var rawBytes = matchByteSizeString(urlSpec)
        if (rawBytes.isEmpty()) {
            rawBytes = matchByteSizeString(epUrl)
        }
        return if (rawBytes.isEmpty()) "" else formatByteSizeTag(rawBytes)
    }

    @JvmStatic
    fun detectResolutionTag(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("8k") || lower.contains("4320p") || lower.contains("7680x")) return "8K"
        if (lower.contains("4k") || lower.contains("2160p") || lower.contains("uhd") || lower.contains("3840x")) {
            return "4K"
        }
        if (lower.contains("2k") || lower.contains("1440p") || lower.contains("2560x")) return "2K"
        if (lower.contains("1080p") || lower.contains("1080i") || lower.contains("1920x") || lower.contains("fhd")) {
            return "1080P"
        }
        if (lower.contains("720p") || lower.contains("1280x")) return "720P"
        return ""
    }

    @JvmStatic
    fun extractEpisodeSpecSummary(
        rawName: String?,
        epUrl: String?,
        lineName: String?,
        noisyRawLabel: Boolean
    ): String {
        val safeRaw = rawName.orEmpty()
        val urlSpec = extractUrlSpecText(epUrl)
        if (safeRaw.trim().isEmpty() && urlSpec.isEmpty()) return ""
        val core = if (safeRaw.isEmpty()) "" else TvSeriesScraper.stripTrailingNetdiskSuffix(safeRaw, "")
        val probe = core.ifEmpty { safeRaw }
        val combinedProbe = if (urlSpec.isEmpty()) probe else "$probe $urlSpec"
        val combinedRaw = if (urlSpec.isEmpty()) safeRaw else "$safeRaw $urlSpec"

        var resolution = detectResolutionTag(combinedProbe)
        if (resolution.isEmpty() && combinedRaw != combinedProbe) {
            resolution = detectResolutionTag(combinedRaw)
        }

        val tags = ArrayList<String>()
        val hdrLower = combinedProbe.lowercase(Locale.ROOT)
        if (hdrLower.contains("杜比") ||
            hdrLower.contains("dovi") ||
            hdrLower.contains("dolby") ||
            hdrLower.contains("atmos") ||
            STANDALONE_DV_PATTERN.matcher(combinedProbe).find()
        ) {
            tags.add("杜比")
        } else if (safeRaw.contains("杜比")) {
            tags.add("杜比")
        }
        if (hdrLower.contains("hdr10+")) {
            tags.add("HDR10+")
        } else if (hdrLower.contains("hdr") || combinedProbe.contains("臻彩")) {
            tags.add("HDR")
        }
        if (hdrLower.contains("remux") ||
            hdrLower.contains("bluray") ||
            hdrLower.contains("blu-ray") ||
            hdrLower.contains("bdrip") ||
            hdrLower.contains("原盘") ||
            hdrLower.contains("bd25") ||
            hdrLower.contains("bd50") ||
            hdrLower.contains("bd66") ||
            hdrLower.contains("bd100") ||
            hdrLower.endsWith(".iso") ||
            hdrLower.contains(".iso ") ||
            hdrLower.contains(".iso?") ||
            hdrLower.contains(".iso[") ||
            hdrLower.contains(".iso(")
        ) {
            tags.add("原盘")
        }
        if (combinedProbe.contains("高码") || STANDALONE_HQ_PATTERN.matcher(combinedProbe).find()) {
            tags.add("高码")
        }
        if (HIGH_FPS_PATTERN.matcher(combinedProbe).find()) {
            tags.add("60帧")
        }
        if (hdrLower.contains("atmos") || combinedProbe.contains("全景声")) {
            tags.add("全景声")
        } else if (hdrLower.contains("truehd")) {
            tags.add("TrueHD")
        } else if (hdrLower.contains("ddp") ||
            hdrLower.contains("dd+") ||
            hdrLower.contains("eac3") ||
            hdrLower.contains("e-ac-3")
        ) {
            tags.add("DD+")
        } else if (hdrLower.contains("dts")) {
            tags.add("DTS")
        }

        val sizeTag = extractEpisodeSizeTag(safeRaw, epUrl)
        if (resolution.isEmpty() &&
            !lineName.isNullOrBlank() &&
            (sizeTag.isNotEmpty() || tags.isNotEmpty() || noisyRawLabel || urlSpec.isNotEmpty())
        ) {
            resolution = detectResolutionTag(lineName)
        }

        val summary = ArrayList<String>(5)
        if (resolution.isNotEmpty()) summary.add(resolution)
        for (t in tags) {
            if (summary.size >= 4) break
            if (!summary.contains(t)) summary.add(t)
        }
        if (sizeTag.isNotEmpty()) summary.add(sizeTag)
        if (summary.isEmpty()) return ""
        return summary.joinToString(" · ")
    }

    // -------------------------------------------------------------------------
    // TvTmdbArtworkClient proxy & area normalization
    // -------------------------------------------------------------------------

    @JvmStatic
    fun normalizeProxyBase(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        if (s.isEmpty()) return ""
        val lower = s.lowercase(Locale.ROOT)
        s = when {
            lower.startsWith("http://") -> "http://" + s.substring(7)
            lower.startsWith("https://") -> "https://" + s.substring(8)
            s.contains("://") -> return ""
            else -> "https://$s"
        }
        while (s.endsWith("/")) {
            s = s.substring(0, s.length - 1)
        }
        return try {
            val u = URL(s)
            val host = u.host?.trim().orEmpty()
            if (host.isEmpty()) return ""
            val out = StringBuilder()
                .append(u.protocol.lowercase(Locale.ROOT))
                .append("://")
                .append(host)
            if (u.port > 0 && u.port != u.defaultPort) {
                out.append(':').append(u.port)
            }
            var path = u.path
            if (!path.isNullOrEmpty() && path != "/") {
                while (path.endsWith("/")) path = path.substring(0, path.length - 1)
                out.append(path)
            }
            out.toString()
        } catch (_: Exception) {
            ""
        }
    }

    @JvmStatic
    fun normalizeAreaToIso(area: String?, genre: String?): String {
        val areaLower = area?.lowercase(Locale.ROOT).orEmpty()
        val combined = "$areaLower ${genre?.lowercase(Locale.ROOT).orEmpty()}"
        if (combined.trim().isEmpty()) return ""
        if (combined.contains("日本") || combined.contains("日剧") || combined.contains("日漫") ||
            combined.contains("japan") || ISO_JP.matcher(combined).find()
        ) return "JP"
        if (combined.contains("韩国") || combined.contains("韩剧") || combined.contains("韩漫") ||
            combined.contains("korea") || ISO_KR.matcher(combined).find()
        ) return "KR"
        if (combined.contains("中国大陆") || combined.contains("内地") || combined.contains("国产") ||
            combined.contains("陆剧") || combined.contains("国漫") || combined.contains("china") ||
            ISO_CN.matcher(combined).find()
        ) return "CN"
        if (combined.contains("香港") || combined.contains("港剧") || combined.contains("hong kong") ||
            ISO_HK.matcher(combined).find()
        ) return "HK"
        if (combined.contains("台湾") || combined.contains("台剧") || combined.contains("taiwan") ||
            ISO_TW.matcher(combined).find()
        ) return "TW"
        if (combined.contains("美国") || combined.contains("美剧") || combined.contains("united states") ||
            ISO_US.matcher(combined).find()
        ) return "US"
        if (combined.contains("英国") || combined.contains("英剧") || combined.contains("united kingdom") ||
            ISO_GB.matcher(combined).find()
        ) return "GB"
        if (combined.contains("法国") || combined.contains("france") || ISO_FR.matcher(combined).find()) return "FR"
        if (combined.contains("德国") || combined.contains("germany") || ISO_DE.matcher(combined).find()) return "DE"
        if (combined.contains("泰国") || combined.contains("泰剧") || combined.contains("thailand") ||
            ISO_TH.matcher(combined).find()
        ) return "TH"
        if (combined.contains("西班牙") || combined.contains("spain") || ISO_ES.matcher(combined).find()) return "ES"
        if (combined.contains("意大利") || combined.contains("italy") || ISO_IT.matcher(combined).find()) return "IT"
        if (combined.contains("俄罗斯") || combined.contains("russia") || ISO_RU.matcher(combined).find()) return "RU"
        if (combined.contains("加拿大") || combined.contains("canada") || ISO_CA.matcher(combined).find()) return "CA"
        if (combined.contains("澳大利亚") || combined.contains("澳洲") || combined.contains("australia") ||
            ISO_AU.matcher(combined).find()
        ) return "AU"
        // Match explicit India keywords in combined, or standalone 2-letter "in" only in area (not English genre text)
        if (combined.contains("印度") || combined.contains("india") ||
            (areaLower.isNotEmpty() && ISO_IN.matcher(areaLower).find())
        ) return "IN"
        return ""
    }
}
