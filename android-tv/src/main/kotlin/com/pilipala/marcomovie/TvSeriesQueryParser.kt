// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs

/**
 * Series/movie scrape query parser, bilingual title splitter, Traditional-to-Simplified CJK
 * normalizer, numeral converter, and metadata candidate scorer extracted from [TvSeriesScraper].
 */
internal object TvSeriesQueryParser {
    private val CHINESE_DIGITS = arrayOf("零", "一", "二", "三", "四", "五", "六", "七", "八", "九")

    private val SCRAPE_SEASON_STRIP_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[\\[【(（]\\s*)?(?:第\\s*0*(\\d{1,2})\\s*[季部期]|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*[季部期]|season\\s*[._\\-]?\\s*0*(\\d{1,2})|(\\d{1,2})(?:st|nd|rd|th)\\s*season|part\\s*[._\\-]?\\s*0*(\\d{1,2})|(?:^|[\\s._\\-\\[【(（])s0*(\\d{1,2})(?:\\s*e\\d{1,4}(?:\\s*[-~～]\\s*e?\\d{1,4})?)?(?=$|[\\s._\\-\\]】)）]))(?:\\s*[\\]】)）])?"
    )
    private val SCRAPE_ROMAN_SEASON_PATTERN: Pattern = Pattern.compile(
        "(?:^|[\\s._\\-·:：])(Ⅱ|Ⅲ|Ⅳ|Ⅴ|Ⅵ|Ⅶ|Ⅷ|II|III|IV)(?=$|[\\s._\\-\\[【(（])"
    )
    private val SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN: Pattern = Pattern.compile(
        "([\\u4e00-\\u9fff]{2,})\\s*([2-9])(?=$|[\\s._\\-\\[【(（])"
    )
    private val SCRAPE_MULTI_SEASON_RANGE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:s0*\\d{1,2}\\s*[-~～]\\s*s?0*\\d{1,2}|全\\s*\\d{1,2}\\s*季|第\\s*\\d{1,2}\\s*[-~～]\\s*\\d{1,2}\\s*季)"
    )
    private val SCRAPE_SIZE_TAIL_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[\\[【(（]\\s*\\d+(?:\\.\\d+)?\\s*(?:tb|tib|gb|gib|mb|mib|t|g|m)\\s*[\\]】)）]|(?:^|[\\s._\\-])\\d+(?:\\.\\d+)?\\s*(?:tb|tib|gb|gib|mb|mib|g)(?=$|[\\s._\\-]))"
    )
    private val SCRAPE_EP_RANGE_TAIL_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:第\\s*0*\\d{1,4}\\s*[-~～]\\s*0*\\d{1,4}\\s*[集话期]|ep?\\.?\\s*0*\\d{1,4}\\s*[-~～]\\s*e?p?\\.?\\s*0*\\d{1,4}|全\\s*\\d{1,4}\\s*[集话期])"
    )
    private val EMBEDDED_TMDB_ID_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[\\[【({]\\s*)?tmdb(?:id)?\\s*[:=_-]\\s*(\\d{2,9})(?:\\s*[\\]】)}])?"
    )
    private val EMBEDDED_IMDB_ID_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[\\[【({]\\s*(?:imdb(?:id)?\\s*[:=_-]\\s*)?)?(tt\\d{7,9})(?:\\s*[\\]】)}])?"
    )
    private val TECH_BOUNDARY_TRUNCATE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:^|[\\s._\\-\\[【(（/])(?:2160p|1080p|1080i|720p|480p|4k|uhd|bdremux|remux|bluray|blu-ray|bdrip|web-dl|webdl|webrip|hdtv|hdr10\\+?|dolby[\\s._-]*vision|truehd|atmos|dts-hd|ddp\\d?\\.?\\d?|eac3|ac3|x265|x264|h\\.?265|h\\.?264|hevc|av1|10bit|60fps|国粤双语|国英双语|国台双语|中文字幕|简繁字幕|简繁中字|内封字幕|内嵌字幕|无删减|未删减|高码率|蓝光原盘|原盘|bdmv)(?=$|[\\s._\\-\\]】)）/+])"
    )
    private val BILINGUAL_NOISE_LATIN_PATTERN: Pattern = Pattern.compile(
        "(?i)^(?:tv|bd|hd|uhd|4k|iso|hq|dv|hdr|sdr|mp4|mkv|ts|ova|oad|sp|ep?\\d+|s\\d+(?:e\\d+)?|part\\s*\\d*|season\\s*\\d*|ii|iii|iv|v|vi|vii|viii|end|fin|the|and|of)$"
    )
    private val BILINGUAL_CJK_FIRST_PATTERN: Pattern = Pattern.compile(
        "^([\\u4e00-\\u9fff][\\u4e00-\\u9fff0-9\\s·•:：\\-—]{0,32}[\\u4e00-\\u9fff0-9])[\\s/｜|·\\-—:：]+([A-Za-z][A-Za-z0-9'’:,&\\s\\-]{2,60})$"
    )
    private val BILINGUAL_EN_FIRST_PATTERN: Pattern = Pattern.compile(
        "^([A-Za-z][A-Za-z0-9'’:,&\\s\\-]{2,60})[\\s/｜|·\\-—:：]+([\\u4e00-\\u9fff][\\u4e00-\\u9fff0-9\\s·•:：\\-—]{0,32}[\\u4e00-\\u9fff0-9])$"
    )
    private val RX_TRAILING_EN_SEP: Pattern = Pattern.compile("[\\s\\-:：/]+$")

    private const val TRAD_CJK_CHARS =
        "國體戰記傳劍龍夢戀愛歲華風雲氣機開關門時間無雙絕殺滅號點電影視劇萬與為東車長馬鳥魚齊紅藍綠黃銀鐵鋼鏡錄園場島嶺峽灣漢滿歐亞蘇蘭羅薩爾瑪麗傑學術師醫俠盜賊聖靈屍淚聲響聽說話語讀寫畫圖書報紙網線絡極樂終結復聯護衛隊際進擊咒迴鍊魂偵慶餘瑯琊飆節權遊戲紙怪魷葬蓮藥宮飯籃監獄鏈鋸諜過輝讓職轉從異命運紀殼尋動幽貓懸穀豬螢蟲贖別艦這個單養鬧寶萊塢彈飛球哪津擲熱燙馳條娃足產逃賭縱橫倩傲邪樣洩墮專掃葉導區劃亮潛朝義滸樓寓兒驚殘燼陳蒼訣墨藏凡陸穹噬遮牧詭兇隱默端"
    private const val SIMP_CJK_CHARS =
        "国体战记传剑龙梦恋爱岁华风云气机开关门时间无双绝杀灭号点电影视剧万与为东车长马鸟鱼齐红蓝绿黄银铁钢镜录园场岛岭峡湾汉满欧亚苏兰罗萨尔玛丽杰学术师医侠盗贼圣灵尸泪声响听说话语读写画图书报纸网线络极乐终结复联护卫队际进击咒回链魂侦庆余琅琊飙节权游戏纸怪鱿葬莲药宫饭篮监狱链锯谍过辉让职转从异命运纪壳寻动幽猫悬谷猪萤虫赎别舰这个单养闹宝莱坞弹飞球哪津掷热烫驰条娃足产逃赌纵横倩傲邪样泄堕专扫叶导区划亮潜朝义浒楼寓儿惊残烬陈苍诀墨藏凡陆穹噬遮牧诡凶隐默端"

    @JvmStatic
    fun parsePositiveInt(digits: String?): Int {
        if (digits.isNullOrEmpty()) return -1
        return try {
            val v = digits.trim().toInt()
            if (v > 0) v else -1
        } catch (_: NumberFormatException) {
            -1
        }
    }

    @JvmStatic
    fun parseChineseNumeral(cn: String?): Int {
        if (cn.isNullOrBlank()) return -1
        val s = cn.trim()
        var total = 0
        var current = 0
        for (i in s.indices) {
            val c = s[i]
            val digit = chineseDigit(c)
            when {
                digit >= 0 -> current = digit
                c == '十' -> {
                    total += (if (current == 0) 1 else current) * 10
                    current = 0
                }
                c == '百' -> {
                    total += (if (current == 0) 1 else current) * 100
                    current = 0
                }
                c == '千' -> {
                    total += (if (current == 0) 1 else current) * 1000
                    current = 0
                }
                else -> return -1
            }
        }
        total += current
        return if (total > 0) total else -1
    }

    private fun chineseDigit(c: Char): Int = when (c) {
        '零', '〇' -> 0
        '一' -> 1
        '二', '两', '兩' -> 2
        '三' -> 3
        '四' -> 4
        '五' -> 5
        '六' -> 6
        '七' -> 7
        '八' -> 8
        '九' -> 9
        else -> -1
    }

    /**
     * Unified candidate scorer shared by local media scraping, manual Douban/Bangumi search
     * ranking, and score lookups to minimize wrong-season / partial-title mismatches.
     */
    @JvmStatic
    fun scoreMetadataCandidate(
        rawTitle: String?,
        targetYear: String?,
        targetIsSeries: Boolean,
        targetEpisodeCount: Int,
        candTitle: String?,
        candYear: String?,
        candKind: String?,
        candEpisodeCount: Int,
        candPosterUrl: String?,
        candRating: Double
    ): Int {
        if (candTitle.isNullOrBlank()) return -1000
        val cleanTarget = TvSeriesScraper.normalizeCoreKey(rawTitle)
        val cleanCand = TvSeriesScraper.normalizeCoreKey(candTitle)
        if (cleanTarget.isEmpty() || cleanCand.isEmpty()) return -1000
        var score = 0
        score += when {
            cleanTarget == cleanCand -> 100
            cleanCand.contains(cleanTarget) || cleanTarget.contains(cleanCand) -> {
                val minLen = minOf(cleanCand.length, cleanTarget.length)
                val maxLen = maxOf(cleanCand.length, cleanTarget.length)
                if (minLen * 2 >= maxLen) 55 - minOf(25, (maxLen - minLen) * 4) else -20
            }
            else -> -60
        }
        val tSeason = TvSeriesScraper.extractSeasonNumber(rawTitle)
        val cSeason = TvSeriesScraper.extractSeasonNumber(candTitle)
        if (tSeason > 0 && cSeason > 0) {
            score += if (tSeason == cSeason) 30 else -45
        } else if (tSeason > 1 && cSeason <= 0) {
            score -= 20
        }
        val ty = targetYear?.trim().orEmpty()
        val cy = candYear?.trim().orEmpty()
        if (ty.isNotEmpty() && cy.isNotEmpty()) {
            if (ty == cy) {
                score += 25
            } else {
                try {
                    val diff = abs(ty.toInt() - cy.toInt())
                    score -= if (diff <= 1) 8 else 25
                } catch (_: NumberFormatException) {
                    score -= 15
                }
            }
        }
        if (!candKind.isNullOrEmpty()) {
            when {
                targetIsSeries && "tv" == candKind -> score += 15
                !targetIsSeries && "movie" == candKind -> score += 15
                targetIsSeries && "movie" == candKind -> score -= 18
            }
        }
        if (targetIsSeries && targetEpisodeCount > 1 && candEpisodeCount > 0) {
            when {
                candEpisodeCount == targetEpisodeCount -> score += 15
                abs(candEpisodeCount - targetEpisodeCount) <= 2 -> score += 8
                candEpisodeCount < maxOf(1, targetEpisodeCount / 3) -> score -= 12
            }
        }
        if (!candPosterUrl.isNullOrBlank()) score += 5
        if (candRating > 1.0) score += 3
        return score
    }

    @JvmStatic
    fun toChineseNumeral(n: Int): String {
        if (n <= 0) return ""
        if (n < 10) return CHINESE_DIGITS[n]
        if (n == 10) return "十"
        if (n < 20) return "十${CHINESE_DIGITS[n - 10]}"
        if (n < 100) {
            val tens = n / 10
            val ones = n % 10
            return "${CHINESE_DIGITS[tens]}十${if (ones == 0) "" else CHINESE_DIGITS[ones]}"
        }
        return n.toString()
    }

    @JvmStatic
    fun toSimplifiedCjk(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var sb: StringBuilder? = null
        val len = raw.length
        for (i in 0 until len) {
            val c = raw[i]
            val idx = if (c in '\u4E00'..'\u9FFF') TRAD_CJK_CHARS.indexOf(c) else -1
            if (idx >= 0 && idx < SIMP_CJK_CHARS.length) {
                if (sb == null) {
                    sb = StringBuilder(len)
                    sb.append(raw, 0, i)
                }
                sb.append(SIMP_CJK_CHARS[idx])
            } else {
                sb?.append(c)
            }
        }
        return sb?.toString() ?: raw
    }

    @JvmStatic
    fun extractEmbeddedTmdbId(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val m = EMBEDDED_TMDB_ID_PATTERN.matcher(raw)
        return if (m.find()) m.group(1)?.trim().orEmpty() else ""
    }

    @JvmStatic
    fun extractEmbeddedImdbId(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val m = EMBEDDED_IMDB_ID_PATTERN.matcher(raw)
        return if (m.find()) m.group(1)?.lowercase(Locale.ROOT)?.trim().orEmpty() else ""
    }

    @JvmStatic
    fun truncateAtTechnicalBoundary(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val m = TECH_BOUNDARY_TRUNCATE_PATTERN.matcher(raw)
        if (m.find()) {
            val cut = m.start()
            if (cut >= 2) {
                var end = cut
                while (end > 0) {
                    val ch = raw[end - 1]
                    if (ch.isWhitespace() || "._-·•:：/[【(（".indexOf(ch) >= 0) {
                        end--
                    } else {
                        break
                    }
                }
                val left = raw.substring(0, end).trim()
                if (left.length >= 2) return left
            }
        }
        return raw
    }

    @JvmStatic
    fun splitBilingualTitle(raw: String?): Array<String> {
        if (raw.isNullOrBlank()) return arrayOf("", "")
        val norm = StringBuilder(raw.length)
        var prevSp = true
        for (i in raw.indices) {
            val ch = raw[i]
            if (ch == '.' || ch == '_' || ch.isWhitespace()) {
                if (!prevSp) {
                    norm.append(' ')
                    prevSp = true
                }
            } else {
                norm.append(ch)
                prevSp = false
            }
        }
        val nLen = norm.length
        if (nLen > 0 && norm[nLen - 1] == ' ') norm.setLength(nLen - 1)
        val s = norm.toString()
        var hasCjk = false
        var hasLatin = false
        for (i in s.indices) {
            val c = s[i]
            if (c in '\u4E00'..'\u9FFF') hasCjk = true
            else if (c in 'A'..'Z' || c in 'a'..'z') hasLatin = true
        }
        if (!hasCjk || !hasLatin) return arrayOf(s, "")
        val cjkFirst = BILINGUAL_CJK_FIRST_PATTERN.matcher(s)
        if (cjkFirst.find()) {
            val cn = cjkFirst.group(1)?.trim().orEmpty()
            val enRaw = cjkFirst.group(2).orEmpty()
            var enEnd = enRaw.length
            while (enEnd > 0) {
                val ch = enRaw[enEnd - 1]
                if (ch.isWhitespace() || "-:：/".indexOf(ch) >= 0) enEnd-- else break
            }
            val en = enRaw.substring(0, enEnd).trim()
            if (cn.length >= 2 &&
                en.length >= 3 &&
                !BILINGUAL_NOISE_LATIN_PATTERN.matcher(en).matches()
            ) {
                return arrayOf(cn, en)
            }
        }
        val enFirst = BILINGUAL_EN_FIRST_PATTERN.matcher(s)
        if (enFirst.find()) {
            val en = RX_TRAILING_EN_SEP.matcher(enFirst.group(1).orEmpty()).replaceAll("").trim()
            val cn = enFirst.group(2)?.trim().orEmpty()
            if (cn.length >= 2 &&
                en.length >= 3 &&
                !BILINGUAL_NOISE_LATIN_PATTERN.matcher(en).matches()
            ) {
                return arrayOf(cn, en)
            }
        }
        return arrayOf(s, "")
    }

    @JvmStatic
    fun parseScrapeQuery(raw: String?): TvSeriesScraper.ParsedScrapeQuery {
        if (raw.isNullOrBlank()) {
            return TvSeriesScraper.ParsedScrapeQuery("", 0, "")
        }
        val embeddedTmdbId = extractEmbeddedTmdbId(raw)
        val embeddedImdbId = extractEmbeddedImdbId(raw)
        var strippedIds = EMBEDDED_TMDB_ID_PATTERN.matcher(raw).replaceAll(" ")
        strippedIds = EMBEDDED_IMDB_ID_PATTERN.matcher(strippedIds).replaceAll(" ")
        val s = TvSeriesScraper.RX_CONTROL_CHARS
            .matcher(
                TvSeriesScraper.normalizeSequelNumerals(
                    TvSeriesScraper.stripTrailingNetdiskSuffix(strippedIds, "")
                )
            )
            .replaceAll(" ")
            .trim()
        var year = ""
        val ym = TvSeriesScraper.YEAR_PATTERN.matcher(s)
        while (ym.find()) {
            year = ym.group()
        }
        val multiSeasonPack = SCRAPE_MULTI_SEASON_RANGE_PATTERN.matcher(s).find()
        var season = 0
        if (!multiSeasonPack) {
            val ext = TvSeriesScraper.extractSeasonNumber(s)
            if (ext > 0) {
                season = ext
            } else {
                val sm = SCRAPE_SEASON_STRIP_PATTERN.matcher(s)
                if (sm.find()) {
                    season = when {
                        sm.group(1) != null -> parsePositiveInt(sm.group(1))
                        sm.group(2) != null -> parseChineseNumeral(sm.group(2))
                        sm.group(3) != null -> parsePositiveInt(sm.group(3))
                        sm.group(4) != null -> parsePositiveInt(sm.group(4))
                        sm.group(5) != null -> parsePositiveInt(sm.group(5))
                        sm.group(6) != null -> parsePositiveInt(sm.group(6))
                        else -> 0
                    }
                }
            }
            if (season <= 0) {
                val rm = SCRAPE_ROMAN_SEASON_PATTERN.matcher(s)
                if (rm.find()) {
                    season = when (rm.group(1)) {
                        "Ⅱ", "II" -> 2
                        "Ⅲ", "III" -> 3
                        "Ⅳ", "IV" -> 4
                        "Ⅴ", "V" -> 5
                        "Ⅵ", "VI" -> 6
                        "Ⅶ", "VII" -> 7
                        "Ⅷ", "VIII" -> 8
                        else -> 0
                    }
                }
            }
            if (season <= 0) {
                val cleanNoTech = TvSeriesScraper.TECH_NOISE_PATTERN.matcher(s).replaceAll(" ").trim()
                val dm = SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN.matcher(cleanNoTech)
                if (dm.find()) {
                    season = parsePositiveInt(dm.group(2))
                }
            }
        }
        var base = truncateAtTechnicalBoundary(s)
        base = SCRAPE_MULTI_SEASON_RANGE_PATTERN.matcher(base).replaceAll(" ")
        base = SCRAPE_EP_RANGE_TAIL_PATTERN.matcher(base).replaceAll(" ")
        base = SCRAPE_SIZE_TAIL_PATTERN.matcher(base).replaceAll(" ")
        base = SCRAPE_SEASON_STRIP_PATTERN.matcher(base).replaceAll(" ")
        base = SCRAPE_ROMAN_SEASON_PATTERN.matcher(base).replaceAll(" ")
        base = TvSeriesScraper.cleanWorkTitle(base)
        if (season in 2..9) {
            val trailStrip = SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN.matcher(base)
            if (trailStrip.find() && parsePositiveInt(trailStrip.group(2)) == season) {
                val stripped = TvSeriesScraper.RX_TRAILING_SEQUEL_SEP
                    .matcher(trailStrip.group(1).orEmpty())
                    .replaceAll("")
                    .trim()
                if (stripped.length >= 2) base = stripped
            }
        }
        base = TvSeriesScraper.stripCloudDriveWords(base)
        base = KinoScraperTextNormalizer.stripEdgeBaseSeparators(base)
        val split = splitBilingualTitle(base)
        base = split[0]
        val altTitle = split[1]
        if (base.isEmpty()) {
            base = TvSeriesScraper.cleanWorkTitle(strippedIds)
        }
        return TvSeriesScraper.ParsedScrapeQuery(
            base, maxOf(0, season), year, altTitle, embeddedTmdbId, embeddedImdbId
        )
    }

    /**
     * Infers the true season number for a [Cms.Video] from three signals in priority order:
     * (1) video title, (2) active/primary line name, and (3) majority vote across episode filenames
     * (requiring >=60% agreement and >=2 episodes when not a multi-season pack).
     */
    @JvmStatic
    fun inferVideoSeasonNumber(video: Cms.Video?): Int {
        if (video == null) return 0
        val fromTitle = parseScrapeQuery(video.title)
        if (fromTitle.seasonNumber > 0) return fromTitle.seasonNumber
        val lines = video.lines
        if (lines.isNullOrEmpty()) return 0
        for (line in lines) {
            if (line == null) continue
            val fromLine = parseScrapeQuery(line.name)
            if (fromLine.seasonNumber > 0) return fromLine.seasonNumber
            val episodes = line.episodes
            if (episodes.isNullOrEmpty()) continue
            val counts = HashMap<Int, Int>()
            val scanned = minOf(episodes.size, 16)
            var totalWithSeason = 0
            for (i in 0 until scanned) {
                val ep = episodes[i]
                if (ep == null || ep.name == null) continue
                val sNum = TvSeriesScraper.extractSeasonNumber(ep.name)
                if (sNum > 0) {
                    counts[sNum] = (counts[sNum] ?: 0) + 1
                    totalWithSeason++
                }
            }
            if (counts.size == 1 && totalWithSeason >= 1) {
                return counts.keys.iterator().next()
            }
            if (totalWithSeason >= 2) {
                var bestS = 0
                var bestCnt = 0
                for ((k, v) in counts) {
                    if (v > bestCnt) {
                        bestCnt = v
                        bestS = k
                    }
                }
                if (bestS > 0 && bestCnt * 10 >= totalWithSeason * 6) {
                    return bestS
                }
            }
        }
        return 0
    }

    /**
     * Checks whether a candidate title refers to the exact same work and season as
     * `(targetBaseTitle, targetSeason)`, normalizing Arabic/Chinese/Sxx/Season notations while
     * preventing cross-season mismatches (e.g. S02 vs S01).
     */
    @JvmStatic
    fun isSameWorkSeasonMatch(
        targetBaseTitle: String?,
        targetSeason: Int,
        candTitle: String?
    ): Boolean {
        if (targetBaseTitle.isNullOrBlank() || candTitle.isNullOrBlank()) return false
        val cand = parseScrapeQuery(candTitle)
        val wantCore = TvSeriesScraper.normalizeCoreKey(targetBaseTitle)
        val candCore = TvSeriesScraper.normalizeCoreKey(cand.baseTitle)
        if (wantCore.isEmpty() || candCore.isEmpty() || wantCore != candCore) {
            return false
        }
        if (targetSeason >= 2) return cand.seasonNumber == targetSeason
        if (targetSeason == 1) return cand.seasonNumber == 0 || cand.seasonNumber == 1
        return true
    }
}
