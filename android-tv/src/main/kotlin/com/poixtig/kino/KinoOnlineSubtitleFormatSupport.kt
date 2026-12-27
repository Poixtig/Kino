// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import java.util.regex.Matcher
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Online subtitle language classification, Bazarr/Subliminal-inspired multi-attribute ranking,
 * format inference, MIME mapping, and SRT/WebVTT/ASS timestamp shifting extracted from
 * [KinoOnlineSubtitleClient].
 */
internal object KinoOnlineSubtitleFormatSupport {

    private val ASS_CUE_PATTERN: Pattern =
        Pattern.compile(
            "(Dialogue:\\s*\\d+\\s*,\\s*)(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2})(\\s*,\\s*)(\\d{1,2}):(\\d{2}):(\\d{2})\\.(\\d{2})"
        )
    private val SRT_VTT_CUE_PATTERN: Pattern =
        Pattern.compile(
            "(\\d{2}):(\\d{2}):(\\d{2})([,.])(\\d{3})(\\s*-->\\s*)(\\d{2}):(\\d{2}):(\\d{2})([,.])(\\d{3})"
        )
    private val SE_PAIR_PATTERN: Pattern =
        Pattern.compile("(?i)(?:s(\\d{1,2})[._\\s-]*e(\\d{1,3})|\\b(\\d{1,2})x(\\d{1,3})\\b)")
    private val EP_ONLY_PATTERN: Pattern =
        Pattern.compile("(?i)(?:\\bep?(\\d{1,3})\\b|第\\s*(\\d{1,3})\\s*[集话話])")
    private val TOKEN_SPLIT_PATTERN: Pattern = Pattern.compile("[\\s._\\-/\\[\\]()]+")

    private val SOURCE_BLURAY = setOf("bluray", "bdrip", "bdremux", "remux", "uhd", "brrip", "bdmv")
    private val SOURCE_WEB = setOf("web-dl", "webdl", "webrip", "web", "nf", "netflix", "amzn", "dsnp", "atvp", "hmax")
    private val SOURCE_HDTV = setOf("hdtv", "pdtv", "dsr")
    private val SPECIAL_CUTS = setOf("imax", "extended", "director", "directors", "unrated", "remastered", "criterion", "openmatte", "theatrical")
    private val QUALITY_GROUPS = setOf(
        "官译", "官方", "特效", "精校", "校对", "蓝光", "人人", "字幕组",
        "yyets", "zimuzu", "subhd", "assrt", "frds", "cmct", "wiki", "hdchina", "chd", "mteam",
        "framestor", "flux", "ntb", "sparks", "geckos", "rovers", "cinefile"
    )
    private val LOW_QUALITY_TAGS = setOf(
        "机翻", "机器翻译", "ai翻译", "google翻译", "谷歌翻译", "deepl", "自动翻译", "生肉",
        "cam", "hdcam", "telesync", "hdts", "tc", "telecine"
    )
    private val STOP_TOKENS = setOf(
        "the", "and", "for", "with", "from", "1080p", "2160p", "720p", "4k", "hdr", "hdr10",
        "x264", "x265", "h264", "h265", "hevc", "avc", "aac", "ac3", "dts", "ddp", "atmos",
        "srt", "ass", "ssa", "vtt", "zip", "chs", "cht", "eng", "zh", "cn", "tw", "en", "sub", "subs"
    )

    @JvmStatic
    fun classifyLangBucket(title: String?, langHint: String?): String {
        val combined =
            ((title ?: "") + " " + (langHint ?: "")).lowercase(Locale.ROOT)
        val w = KinoSubtitleTrackPolicy::hasWord
        val hasChs =
            combined.contains("简体") ||
                combined.contains("简中") ||
                combined.contains("官简") ||
                combined.contains("大陆") ||
                combined.contains("zh-cn") ||
                combined.contains("zh_cn") ||
                combined.contains("zh-sg") ||
                combined.contains("zh-hans") ||
                combined.contains("hans") ||
                w(combined, "chs") ||
                w(combined, "sc") ||
                w(combined, "gb") ||
                w(combined, "gbk")
        val hasCht =
            combined.contains("繁体") ||
                combined.contains("繁體") ||
                combined.contains("繁中") ||
                combined.contains("港繁") ||
                combined.contains("台繁") ||
                combined.contains("正体") ||
                combined.contains("正體") ||
                combined.contains("zh-tw") ||
                combined.contains("zh_tw") ||
                combined.contains("zh-hk") ||
                combined.contains("zh-hant") ||
                combined.contains("hant") ||
                w(combined, "cht") ||
                w(combined, "tc") ||
                w(combined, "big5")
        val hasZhGeneric =
            combined.contains("中文") ||
                combined.contains("中字") ||
                combined.contains("chinese") ||
                w(combined, "zho") ||
                w(combined, "chi") ||
                w(combined, "cmn") ||
                w(combined, "zh")
        val hasEng =
            combined.contains("英文") ||
                combined.contains("英语") ||
                combined.contains("english") ||
                w(combined, "eng") ||
                w(combined, "en")
        val explicitBilingual =
            combined.contains("双语") ||
                combined.contains("雙語") ||
                combined.contains("双字") ||
                combined.contains("雙字") ||
                combined.contains("中英") ||
                combined.contains("英中") ||
                combined.contains("简英") ||
                combined.contains("繁英") ||
                combined.contains("中日") ||
                combined.contains("中韩") ||
                combined.contains("bilingual") ||
                combined.contains("chs&eng") ||
                combined.contains("chs+eng") ||
                combined.contains("chs.eng") ||
                combined.contains("chs_eng") ||
                combined.contains("cht&eng") ||
                combined.contains("cht+eng") ||
                combined.contains("cht.eng") ||
                combined.contains("cht_eng") ||
                combined.contains("sc+en") ||
                combined.contains("tc+en")
        if (explicitBilingual || ((hasChs || hasCht || hasZhGeneric) && hasEng)) {
            return KinoOnlineSubtitleClient.LANG_BILINGUAL
        }
        if (hasChs) return KinoOnlineSubtitleClient.LANG_CHS
        if (hasCht) return KinoOnlineSubtitleClient.LANG_CHT
        if (hasZhGeneric) return KinoOnlineSubtitleClient.LANG_CHS
        if (hasEng) return KinoOnlineSubtitleClient.LANG_ENG
        return KinoOnlineSubtitleClient.LANG_OTHER
    }

    @JvmStatic
    fun displayLangLabel(bucket: String?, rawHint: String?): String {
        if (KinoOnlineSubtitleClient.LANG_BILINGUAL == bucket) return "中英双语"
        if (KinoOnlineSubtitleClient.LANG_CHS == bucket) return "简体中文"
        if (KinoOnlineSubtitleClient.LANG_CHT == bucket) return "繁体中文"
        if (KinoOnlineSubtitleClient.LANG_ENG == bucket) return "英文"
        return if (rawHint.isNullOrEmpty()) "其他语言" else rawHint
    }

    @JvmStatic
    fun computeRankScore(
        bucket: String?,
        ext: String?,
        subDurMs: Long,
        videoDurMs: Long,
        providerBonus: Int,
    ): Int = computeRankScore(bucket, ext, subDurMs, videoDurMs, providerBonus, null, null, 0, 0)

    @JvmStatic
    fun computeRankScore(
        bucket: String?,
        ext: String?,
        subDurMs: Long,
        videoDurMs: Long,
        providerBonus: Int,
        candidateTitle: String?,
        queryHint: String?,
        season: Int,
        episode: Int,
    ): Int {
        var score = providerBonus
        score +=
            when (bucket) {
                KinoOnlineSubtitleClient.LANG_BILINGUAL -> 120
                KinoOnlineSubtitleClient.LANG_CHS -> 110
                KinoOnlineSubtitleClient.LANG_CHT -> 90
                KinoOnlineSubtitleClient.LANG_ENG -> 50
                else -> 10
            }

        score +=
            when (ext) {
                "ass", "ssa" -> 14
                "srt" -> 10
                "vtt" -> 6
                else -> 0
            }

        if (videoDurMs > 0L && subDurMs > 0L) {
            val diffSec = abs(subDurMs - videoDurMs) / 1000L
            if (diffSec <= 15L) score += 45
            else if (diffSec <= 90L) score += 20
            else if (diffSec > 300L) score -= 20
        }

        if (!candidateTitle.isNullOrBlank()) {
            score += computeTitleRelevanceDelta(candidateTitle, queryHint, season, episode)
        }
        return score
    }

    /**
     * Bazarr/Subliminal-inspired metadata matching delta: verifies season/episode agreement,
     * source tier (BluRay/REMUX vs WEB-DL vs HDTV), special cut alignment, release-group overlap,
     * and fansub/official vs machine-translation quality signals.
     */
    private fun computeTitleRelevanceDelta(
        candidateTitle: String,
        queryHint: String?,
        season: Int,
        episode: Int,
    ): Int {
        val candLow = candidateTitle.lowercase(Locale.ROOT)
        val queryLow = queryHint?.lowercase(Locale.ROOT) ?: ""
        var delta = 0

        // 1. Season / Episode exact verification for TV series
        if (season > 0 && episode > 0) {
            val seMatcher = SE_PAIR_PATTERN.matcher(candLow)
            if (seMatcher.find()) {
                val cs = (seMatcher.group(1) ?: seMatcher.group(3))?.toIntOrNull() ?: -1
                val ce = (seMatcher.group(2) ?: seMatcher.group(4))?.toIntOrNull() ?: -1
                if (cs == season && ce == episode) {
                    delta += 35
                } else if (cs > 0 && ce > 0) {
                    delta -= 60
                }
            } else {
                val epMatcher = EP_ONLY_PATTERN.matcher(candLow)
                if (epMatcher.find()) {
                    val ce = (epMatcher.group(1) ?: epMatcher.group(2))?.toIntOrNull() ?: -1
                    if (ce == episode) {
                        delta += 20
                    } else if (ce > 0) {
                        delta -= 45
                    }
                }
            }
        }

        val candTokens = tokenizeLower(candLow)
        val queryTokens = if (queryLow.isNotEmpty()) tokenizeLower(queryLow) else emptySet()

        // 2. Source tier alignment (BluRay/REMUX vs WEB-DL vs HDTV)
        val candTier = detectSourceTier(candTokens, candLow)
        val queryTier = if (queryTokens.isNotEmpty()) detectSourceTier(queryTokens, queryLow) else 0
        if (candTier != 0 && queryTier != 0) {
            delta += if (candTier == queryTier) 18 else -6
        }

        // 3. Special cut alignment (IMAX / Extended / Director's Cut / Unrated / Criterion)
        if (queryTokens.isNotEmpty()) {
            for (cut in SPECIAL_CUTS) {
                val qHas = cut in queryTokens
                val cHas = cut in candTokens
                if (qHas && cHas) {
                    delta += 16
                    break
                } else if (qHas != cHas && (cut == "extended" || cut == "director" || cut == "unrated")) {
                    delta -= 10
                    break
                }
            }
        }

        // 4. High-signal release-group / token overlap
        if (queryTokens.isNotEmpty()) {
            var overlapBonus = 0
            for (tok in queryTokens) {
                if (tok.length < 3 || tok in STOP_TOKENS) continue
                if (tok in candTokens) {
                    overlapBonus += 8
                    if (overlapBonus >= 24) break
                }
            }
            delta += overlapBonus
        }

        // 5. Fansub / official quality boost vs machine-translation / CAM penalty
        if (QUALITY_GROUPS.any { it in candTokens || (it.length >= 2 && it[0].code > 127 && candLow.contains(it)) }) {
            delta += 10
        }
        val candLowQuality =
            LOW_QUALITY_TAGS.any { it in candTokens || (it.length >= 2 && it[0].code > 127 && candLow.contains(it)) }
        val queryLowQuality =
            queryLow.isNotEmpty() &&
                LOW_QUALITY_TAGS.any { it in queryTokens || (it.length >= 2 && it[0].code > 127 && queryLow.contains(it)) }
        if (candLowQuality && !queryLowQuality) {
            delta -= 22
        }

        return delta
    }

    private fun tokenizeLower(s: String): Set<String> {
        val parts = TOKEN_SPLIT_PATTERN.split(s)
        val out = HashSet<String>(parts.size * 2)
        for (p in parts) {
            if (p.isNotEmpty()) out.add(p)
        }
        return out
    }

    private fun detectSourceTier(tokens: Set<String>, rawLow: String): Int {
        if (tokens.any { it in SOURCE_BLURAY } || rawLow.contains("blu-ray")) return 1
        if (tokens.any { it in SOURCE_WEB } || rawLow.contains("web-dl")) return 2
        if (tokens.any { it in SOURCE_HDTV }) return 3
        return 0
    }

    @JvmStatic
    fun isSupportedTextFormat(ext: String?): Boolean {
        return ext == "srt" ||
            ext == "ass" ||
            ext == "ssa" ||
            ext == "vtt" ||
            ext == "sub" ||
            ext == "zip"
    }

    @JvmStatic
    fun inferFormatFromUrl(urlOrName: String?): String {
        if (urlOrName == null) return "srt"
        var low = urlOrName.lowercase(Locale.ROOT)
        val q = low.indexOf('?')
        if (q >= 0) low = low.substring(0, q)
        return when {
            low.endsWith(".ass") -> "ass"
            low.endsWith(".ssa") -> "ssa"
            low.endsWith(".vtt") -> "vtt"
            low.endsWith(".srt") -> "srt"
            low.endsWith(".zip") -> "zip"
            else -> "srt"
        }
    }

    @JvmStatic
    fun mimeForFormat(format: String?): String {
        val f = format?.lowercase(Locale.ROOT) ?: ""
        if (f == "ass" || f == "ssa") return "text/x-ssa"
        if (f == "vtt") return "text/vtt"
        return "application/x-subrip"
    }

    @JvmStatic
    fun shiftSubtitleTimestamps(text: String?, ext: String?, delayMs: Long): String {
        if (text == null || text.isEmpty() || delayMs == 0L) return text ?: ""
        val fmt = ext?.trim()?.lowercase(Locale.ROOT) ?: "srt"
        val isAss = fmt == "ass" || fmt == "ssa"
        com.poixtig.kino.media.KinoSubtitleNativeBridge.tryShiftSubtitleTimestamps(text, isAss, delayMs)
            ?.let { return it }
        if (isAss) {
            val m = ASS_CUE_PATTERN.matcher(text)
            val sb = StringBuffer()
            while (m.find()) {
                val t1 =
                    maxOf(
                        0L,
                        (m.group(2)!!.toLong() * 3600L +
                            m.group(3)!!.toLong() * 60L +
                            m.group(4)!!.toLong()) * 1000L +
                            m.group(5)!!.toLong() * 10L +
                            delayMs,
                    )
                val t2 =
                    maxOf(
                        0L,
                        (m.group(7)!!.toLong() * 3600L +
                            m.group(8)!!.toLong() * 60L +
                            m.group(9)!!.toLong()) * 1000L +
                            m.group(10)!!.toLong() * 10L +
                            delayMs,
                    )
                val rep =
                    Matcher.quoteReplacement(
                        m.group(1)!! + formatAssTime(t1) + m.group(6)!! + formatAssTime(t2)
                    )
                m.appendReplacement(sb, rep)
            }
            m.appendTail(sb)
            return sb.toString()
        }
        val m = SRT_VTT_CUE_PATTERN.matcher(text)
        val sb = StringBuffer()
        while (m.find()) {
            val t1 =
                maxOf(
                    0L,
                    (m.group(1)!!.toLong() * 3600L +
                        m.group(2)!!.toLong() * 60L +
                        m.group(3)!!.toLong()) * 1000L +
                        m.group(5)!!.toLong() +
                        delayMs,
                )
            val t2 =
                maxOf(
                    0L,
                    (m.group(7)!!.toLong() * 3600L +
                        m.group(8)!!.toLong() * 60L +
                        m.group(9)!!.toLong()) * 1000L +
                        m.group(11)!!.toLong() +
                        delayMs,
                )
            val rep =
                Matcher.quoteReplacement(
                    formatSrtTime(t1, m.group(4)!!) +
                        m.group(6)!! +
                        formatSrtTime(t2, m.group(10)!!)
                )
            m.appendReplacement(sb, rep)
        }
        m.appendTail(sb)
        return sb.toString()
    }

    private fun formatSrtTime(ms: Long, sep: String): String {
        val h = ms / 3600000L
        val m = (ms % 3600000L) / 60000L
        val s = (ms % 60000L) / 1000L
        val rem = ms % 1000L
        return String.format(Locale.US, "%02d:%02d:%02d%s%03d", h, m, s, sep, rem)
    }

    private fun formatAssTime(ms: Long): String {
        val h = ms / 3600000L
        val m = (ms % 3600000L) / 60000L
        val s = (ms % 60000L) / 1000L
        val cs = (ms % 1000L) / 10L
        return String.format(Locale.US, "%d:%02d:%02d.%02d", h, m, s, cs)
    }
}
