// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.emby.EmbyLibrary
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.ceil

/**
 * Unified TV series & episode scraping engine across subscription CMS, plugins, cloud drives,
 * AList, Emby, and local storage.
 */
object TvSeriesScraper {

    @JvmField
    val RX_CONTROL_CHARS: Pattern = Pattern.compile("[\\p{Cntrl}]+")

    @JvmField
    val RX_TRAILING_SEQUEL_SEP: Pattern = Pattern.compile("[\\s._\\-·•:：/]+$")

    @JvmField
    val TECH_NOISE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:\\d{3,4}\\s*[xX×]\\s*\\d{3,4}|(?:2160|1440|1080|720|576|480|360)[pi]|(?:2k|4k|8k)|(?:8|10|12)\\s*bit|(?:24|25|30|48|50|60|120)\\s*(?:fps|帧|hz)|hdr10\\+?|hdr|sdr|dovi(?:\\.p[578])?|dolby\\s*vision|hi10p?|bd(?:25|50|66|100)|avs[23]?|atmos|dts(?:-?hd)?|truehd|ddp\\s*5\\.?1|ddp\\s*2\\.?0|dd\\+?\\s*5\\.?1|aac\\s*2\\.?0|ac3|eac3|flac|opus|(?<![a-z0-9])(?:5\\.1|7\\.1|2\\.0)(?![a-z0-9])|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|av1|vp9|web-?dl|webrip|bluray|blu-?ray|bdrip|remux|hq|uhd|fhd|hdrip|\\d+(?:\\.\\d+)?\\s*(?:gb|mb|kb|gib|mib|mbps|kbps)|(?:^|[^0-9])v[234](?:$|[^a-z0-9])|\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8|srt|ass|vtt))"
    )

    @JvmField
    val YEAR_PATTERN: Pattern = Pattern.compile("(?<![0-9])(?:19[4-9]\\d|20[0-3]\\d)(?![0-9])")

    private val MIDDOT_SPLIT_PATTERN: Pattern = Pattern.compile(" · ")
    private val EDGE_DELIM_PATTERN: Pattern = Pattern.compile("^[-·._\\s]+|[-·._\\s]+$")
    private val EP_TAIL_PATTERN: Pattern =
        Pattern.compile("(?i)(?:S\\d{1,2}E\\d{1,4}.*|第\\s*\\d+\\s*[集话期].*)$")

    private val SEASON_EP_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*e?(?:p)?\\.?\\s*0*(\\d{1,4}))?"
    )
    private val CN_ARABIC_PATTERN: Pattern =
        Pattern.compile("第\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*0*(\\d{1,4}))?\\s*([集话話回期篇章])")
    private val CN_NUMERAL_PATTERN: Pattern =
        Pattern.compile("第\\s*([一二三四五六七八九十百千零〇两兩]{1,6})\\s*([集话話回期篇章])")
    private val ZERO_EP_PATTERN: Pattern =
        Pattern.compile("(?i)(?:第\\s*0+\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0+(?:$|[^0-9]))")
    private val SPECIAL_WORD_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:(?:^|[^a-z0-9])(?:sp|ova|oad|pv|cm|op|ed|ncop|nced|extra|bonus|trailer|teaser|preview|behind|making)(?:\\s*\\d{0,3})(?:$|[^a-z0-9])|预告|先导|花絮|番外|特别篇|特典|总集篇|总集|幕后|彩蛋|片花|精编|定档|终极预告|主题曲|片头曲|片尾曲|小剧场|抢先看)"
    )
    private val SPECIAL_TAG_CODE_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])(sp|ova|oad|pv|op|ed)\\s*0*(\\d{1,2})?(?:$|[^a-z0-9])")
    private val CN_SPECIAL_NUM_PATTERN: Pattern = Pattern.compile(
        "(番外篇?|特别篇|特典|预告片?|花絮|先导片?|总集篇?|彩蛋)\\s*(?:第\\s*)?0*([1-9]\\d{0,2})(?=$|[^0-9a-zA-Z])"
    )
    private val SEASON_TAG_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:第\\s*0*(\\d{1,2})\\s*季|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*季|season\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))"
    )
    private val EXPLICIT_EP_TOKEN: Pattern = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])ep?\\.?\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*e?p?\\.?\\s*0*(\\d{1,4}))?(?:$|[^a-z0-9])"
    )
    private val ATTACHED_EP_TOKEN: Pattern =
        Pattern.compile("(?i)(?:[\\u4e00-\\u9fff_\\-.\\s])ep?\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9])")
    private val BRACKETED_EP_TOKEN: Pattern = Pattern.compile(
        "(?:[\\[【]\\s*(?:第)?0*(\\d{1,4})(?:\\s*[集话話期完全])?\\s*[\\]】]|[(（]\\s*(?:第\\s*0*(\\d{1,4})(?:\\s*[集话話期])?|0*(\\d{1,4})\\s*[集话話期]|0(\\d{1,3}))\\s*[)）])"
    )
    private val DATE_TOKEN_PATTERN: Pattern =
        Pattern.compile("(?:19|20)\\d{2}[.\\-/]?\\d{2}[.\\-/]?\\d{2}\\s*期?")
    private val DATE_CAPTURE_PATTERN: Pattern = Pattern.compile(
        "(?<![0-9])((?:19|20)\\d{2})[.\\-/]?(0[1-9]|1[0-2])[.\\-/]?(0[1-9]|[12]\\d|3[01])(?![0-9])"
    )
    private val POST_EXT_FOLDER_PATTERN: Pattern = Pattern.compile(
        "(?i)(\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8))\\s*(?:【[^】]*】|\\[[^\\]]*\\])+$"
    )
    private val TAIL_LENTICULAR_PATTERN: Pattern = Pattern.compile("\\s*【[^】]{2,80}】\\s*$")
    private val HEAD_SIZE_TAG_PATTERN: Pattern = Pattern.compile(
        "(?i)^\\s*[\\[【(（]\\s*\\d+(?:\\.\\d+)?\\s*(?:gb|mb|kb|gib|mib|g|m)\\s*[\\]】)）]\\s*"
    )
    private val COPY_COUNTER_PATTERN: Pattern = Pattern.compile(
        "\\s*[(（]\\s*[1-9]\\d?\\s*[)）]\\s*(?=(?:\\.[a-z0-9]{2,4})?$)",
        Pattern.CASE_INSENSITIVE,
    )
    private val MEDIA_EXT_PATTERN: Pattern = Pattern.compile(
        "(?i)\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8|srt|ass|vtt)$"
    )
    private val PART_SUFFIX_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:第\\s*(?:\\d{1,4}|[一二三四五六七八九十百千零〇两兩]{1,6})\\s*[集话話回期篇章]|ep?\\.?\\s*\\d{1,4})\\s*[._\\-·(（\\[]*\\s*(上|中|下)(?:篇|集|期|部)?(?=$|[\\s._\\-·)）\\]]|4k|8k|2k|1080|2160|720|hdr|加更|沉浸|纯享|抢先|完整|会员|花絮|幕后|彩蛋|未播|衍生|\\.)"
    )
    private val BRACKETED_YEAR_PATTERN: Pattern =
        Pattern.compile("[\\[【(（]\\s*(?:19[4-9]\\d|20[0-3]\\d)\\s*[\\]】)）]")
    private val SEPARATED_YEAR_PATTERN: Pattern =
        Pattern.compile("(?<=[\\s._\\-])(?:19[4-9]\\d|20[0-3]\\d)(?=$|[\\s._\\-])")
    private val BARE_NUMBER_PATTERN: Pattern = Pattern.compile("(?<![0-9])0*(\\d{1,4})(?![0-9])")
    private val TITLE_CLUTTER_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:[\\[【(（][^\\]】)）]*(?:4k|8k|2k|1080p|2160p|720p|hdr|杜比|高码|蓝光|原盘|国语|粤语|中字|双语|字幕|更新|全\\d+集|\\d+集全|共\\d+集|完结|连载|未删减|修正|高帧|60帧|120帧|hd|bd|tc|ts)[^\\]】)）]*[\\]】)）]|更新至?\\s*第?\\s*\\d+\\s*[集话期]?|连载至?\\s*\\d+|全\\s*\\d+\\s*[集话期]|\\d+\\s*[集话期]全|共\\s*\\d+\\s*[集话期]|第\\s*\\d+\\s*集(?:完)?|国语中字|粤语中字|中英双字|蓝光原盘|4k高码|高清修复版|未删减版|完整版|抢先版|hd中字)"
    )
    private val CORE_KEY_STRIP_PATTERN: Pattern =
        Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？!？【】\\[\\]()（）《》<>「」『』]+")
    private val YEAR_OR_SYMBOL_ONLY_PATTERN: Pattern =
        Pattern.compile("^(?:(?:19|20)\\d{2}|[0-9\\s._\\-·•&+|/]+)$")
    private val RELEASE_TOKEN_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:^|[\\s.·•])(?:yk|edr|dv|hfr|hq|bd|hd|uhd|fhd|sdr|hdr|hevc|avc|av1|x265|x264|h265|h264|ddp|dts|web|dl|aac|iso|rip|ver)(?=$|[\\s.·•])"
    )
    private val GROUP_SUFFIX_PATTERN: Pattern =
        Pattern.compile("\\s*-\\s*[\\u4e00-\\u9fffA-Za-z0-9]{1,8}(?=$|\\s)")

    private val VARIANT_RULES = arrayOf(
        "沉浸版" to "沉浸版", "沉浸" to "沉浸版", "加更版" to "加更", "加更" to "加更",
        "抢先版" to "抢先版", "抢先看" to "抢先版", "超前营业" to "超前营业", "超前企划" to "超前企划",
        "超前看" to "超前看", "纯享版" to "纯享版", "纯享" to "纯享版", "会员版" to "会员版",
        "vip版" to "会员版", "未播版" to "未播", "未播" to "未播", "衍生版" to "衍生",
        "衍生" to "衍生", "陪看版" to "陪看", "陪看" to "陪看", "直拍" to "直拍",
        "reaction" to "Reaction", "未删减" to "未删减", "无删减" to "无删减", "加长版" to "加长版",
        "导演剪辑版" to "导剪版", "导剪版" to "导剪版", "完整版" to "完整版", "精编版" to "精编版",
        "精编" to "精编版", "先导片" to "先导片", "先导" to "先导", "特别篇" to "特别篇",
        "番外" to "番外", "花絮" to "花絮", "幕后" to "幕后", "彩蛋" to "彩蛋",
        "特辑" to "特辑", "预告" to "预告",
    )

    private val SPEC_TAG_RULES = arrayOf(
        "4k" to "4K", "2160p" to "4K", "1080p" to "1080P", "720p" to "720P",
        "杜比" to "杜比", "dovi" to "杜比", "hdr10+" to "HDR10+", "hdr" to "HDR",
        "60fps" to "60帧", "60帧" to "60帧", "高码" to "高码", "国语" to "国语",
        "粤语" to "粤语", "原声" to "原声", "双语" to "双语",
    )

    enum class WorkForm {
        REGULAR,
        MOTION_COMIC,
        AUDIO_BOOK,
        RECAP,
        GAME,
    }

    class ScrapedEpisode(
        @JvmField val sourceIndex: Int,
        rawName: String?,
        @JvmField val season: Int,
        @JvmField val episodeNumber: Int,
        @JvmField val endEpisodeNumber: Int,
        @JvmField val isSpecial: Boolean,
        specialLabel: String?,
        cleanDisplayLabel: String?,
        episodeTitle: String?,
        @JvmField val manualOverride: Boolean,
        @JvmField val isVarietyPeriod: Boolean,
        partTag: String?,
        variantTag: String?,
        dateKey: String?,
        dateLabel: String?,
        cleanedRawLabel: String?,
        specSummary: String?,
    ) {
        @JvmField val rawName: String = rawName.orEmpty()
        @JvmField val specialLabel: String = specialLabel.orEmpty()
        @JvmField val cleanDisplayLabel: String = cleanDisplayLabel.orEmpty()
        @JvmField val episodeTitle: String = episodeTitle.orEmpty()
        @JvmField val partTag: String = partTag.orEmpty()
        @JvmField val variantTag: String = variantTag.orEmpty()
        @JvmField val dateKey: String = dateKey.orEmpty()
        @JvmField val dateLabel: String = dateLabel.orEmpty()
        @JvmField val cleanedRawLabel: String = cleanedRawLabel.orEmpty()
        @JvmField val specSummary: String = specSummary.orEmpty()

        constructor(
            sourceIndex: Int,
            rawName: String?,
            season: Int,
            episodeNumber: Int,
            endEpisodeNumber: Int,
            isSpecial: Boolean,
            specialLabel: String?,
            cleanDisplayLabel: String?,
            episodeTitle: String?,
            manualOverride: Boolean,
        ) : this(
            sourceIndex, rawName, season, episodeNumber, endEpisodeNumber,
            isSpecial, specialLabel, cleanDisplayLabel, episodeTitle, manualOverride,
            false, "", "", "", "", "",
        )

        constructor(
            sourceIndex: Int,
            rawName: String?,
            season: Int,
            episodeNumber: Int,
            endEpisodeNumber: Int,
            isSpecial: Boolean,
            specialLabel: String?,
            cleanDisplayLabel: String?,
            episodeTitle: String?,
            manualOverride: Boolean,
            isVarietyPeriod: Boolean,
            partTag: String?,
            variantTag: String?,
            dateKey: String?,
            dateLabel: String?,
            cleanedRawLabel: String?,
        ) : this(
            sourceIndex, rawName, season, episodeNumber, endEpisodeNumber,
            isSpecial, specialLabel, cleanDisplayLabel, episodeTitle, manualOverride,
            isVarietyPeriod, partTag, variantTag, dateKey, dateLabel, cleanedRawLabel,
            extractEpisodeSpecSummary(rawName, "", ""),
        )

        fun withCleanDisplayLabel(newLabel: String?): ScrapedEpisode = ScrapedEpisode(
            sourceIndex, rawName, season, episodeNumber, endEpisodeNumber,
            isSpecial, specialLabel, newLabel, episodeTitle, manualOverride,
            isVarietyPeriod, partTag, variantTag, dateKey, dateLabel, cleanedRawLabel, specSummary,
        )

        fun displayText(): String {
            if (episodeTitle.isNotEmpty() && episodeNumber > 0 && !isSpecial) {
                return "$cleanDisplayLabel · $episodeTitle"
            }
            return cleanDisplayLabel.ifEmpty { rawName }
        }
    }

    class ScrapedLine(
        @JvmField val episodes: List<ScrapedEpisode>,
        @JvmField val sourceOrderScrambled: Boolean,
        @JvmField val multiSeason: Boolean,
        @JvmField val regularCount: Int,
        @JvmField val specialCount: Int,
        @JvmField val isVarietyLine: Boolean,
        @JvmField val preferRawNames: Boolean,
    ) {
        constructor(
            episodes: List<ScrapedEpisode>,
            sourceOrderScrambled: Boolean,
            multiSeason: Boolean,
            regularCount: Int,
            specialCount: Int,
        ) : this(episodes, sourceOrderScrambled, multiSeason, regularCount, specialCount, false, false)

        fun atSourceIndex(sourceIndex: Int): ScrapedEpisode? =
            if (sourceIndex in episodes.indices) episodes[sourceIndex] else null

        fun orderedIndices(
            sortByScraped: Boolean,
            hideSpecials: Boolean,
            descending: Boolean,
        ): List<Int> {
            val items = ArrayList<ScrapedEpisode>(episodes.size)
            for (ep in episodes) {
                if (hideSpecials && ep.isSpecial && regularCount > 0) continue
                items.add(ep)
            }
            if (sortByScraped) {
                items.sortWith { a, b ->
                    val c = compareEpisodes(a, b)
                    if (c != 0) c else a.sourceIndex.compareTo(b.sourceIndex)
                }
            }
            if (descending) items.reverse()
            return items.map { it.sourceIndex }
        }
    }

    class ParsedScrapeQuery(
        baseTitle: String?,
        seasonNumber: Int,
        year: String?,
        altTitle: String?,
        embeddedTmdbId: String?,
        embeddedImdbId: String?,
    ) {
        @JvmField val baseTitle: String = baseTitle?.trim().orEmpty()
        @JvmField val seasonNumber: Int = maxOf(0, seasonNumber)
        @JvmField val year: String = year?.trim().orEmpty()
        @JvmField val altTitle: String = altTitle?.trim().orEmpty()
        @JvmField val embeddedTmdbId: String = embeddedTmdbId?.trim().orEmpty()
        @JvmField val embeddedImdbId: String = embeddedImdbId?.trim().orEmpty()

        constructor(baseTitle: String?, seasonNumber: Int, year: String?) :
            this(baseTitle, seasonNumber, year, "", "", "")

        fun toChineseSeasonTitle(): String =
            if (baseTitle.isEmpty() || seasonNumber <= 0) baseTitle
            else "$baseTitle 第${toChineseNumeral(seasonNumber)}季"

        fun toArabicSeasonTitle(): String =
            if (baseTitle.isEmpty() || seasonNumber <= 0) baseTitle
            else "$baseTitle 第${seasonNumber}季"
    }

    @JvmStatic
    fun normalizeSequelNumerals(raw: String?): String =
        raw?.replace("Ⅳ", "4")?.replace("Ⅲ", "3")?.replace("Ⅱ", "2")?.replace("Ⅰ", "1").orEmpty()

    @JvmStatic
    fun cleanWorkTitle(raw: String?): String {
        if (raw == null) return ""
        var text = KinoScraperTextNormalizer.replaceControlWithSpace(normalizeSequelNumerals(raw)).trim()
        text = TITLE_CLUTTER_PATTERN.matcher(text).replaceAll(" ")
        text = BRACKETED_YEAR_PATTERN.matcher(text).replaceAll(" ")
        val withoutTech = KinoScraperTextNormalizer.collapseSpaces(
            KinoScraperTextNormalizer.replaceDotsAndUnderscores(TECH_NOISE_PATTERN.matcher(text).replaceAll(" "))
        )
        if (withoutTech.isNotEmpty()) text = withoutTech
        val withoutYear = KinoScraperTextNormalizer.collapseSpaces(
            SEPARATED_YEAR_PATTERN.matcher(text).replaceAll(" ")
        )
        if (withoutYear.isNotEmpty()) text = withoutYear
        text = KinoScraperTextNormalizer.collapseSpaces(
            KinoScraperTextNormalizer.replaceDotsAndUnderscores(
                KinoScraperTextNormalizer.stripEmptyBracketsPadded(text)
            )
        )
        return text.ifEmpty {
            KinoScraperTextNormalizer.collapseSpaces(KinoScraperTextNormalizer.replaceControlWithSpace(raw))
        }
    }

    @JvmStatic
    fun normalizeCoreKey(raw: String?): String =
        CORE_KEY_STRIP_PATTERN.matcher(cleanWorkTitle(raw)).replaceAll("").lowercase(Locale.ROOT).trim()

    @JvmStatic
    fun extractEpisodeSizeTag(rawName: String?): String = extractEpisodeSizeTag(rawName, "")

    @JvmStatic
    fun extractEpisodeSizeTag(rawName: String?, epUrl: String?): String =
        KinoSeriesMetadataExtractor.extractEpisodeSizeTag(rawName, epUrl)

    @JvmStatic
    fun extractEpisodeSpecSummary(rawName: String?): String = extractEpisodeSpecSummary(rawName, "", "")

    @JvmStatic
    fun extractEpisodeSpecSummary(rawName: String?, epUrl: String?, lineName: String?): String =
        KinoSeriesMetadataExtractor.extractEpisodeSpecSummary(
            rawName, epUrl, lineName, isNoisyResourceName(rawName),
        )

    @JvmStatic
    fun detectResolutionTag(text: String?): String =
        KinoSeriesMetadataExtractor.detectResolutionTag(text)

    @JvmStatic
    fun stripTrailingNetdiskSuffix(raw: String?, commonTrailingBlock: String?): String {
        if (raw == null) return ""
        var text = raw.trim()
        if (!commonTrailingBlock.isNullOrEmpty() &&
            text.endsWith(commonTrailingBlock) &&
            text.length > commonTrailingBlock.length
        ) {
            text = text.substring(0, text.length - commonTrailingBlock.length).trim()
        }
        val balanced = findTrailingLenticularBlock(text)
        if (balanced.isNotEmpty() && (balanced.contains("/") || balanced.indexOf('【', 1) > 0)) {
            val trimmed = text.substring(0, text.length - balanced.length).trim()
            if (trimmed.isNotEmpty()) text = trimmed
        }
        return POST_EXT_FOLDER_PATTERN.matcher(text).replaceFirst("$1").trim()
    }

    @JvmStatic
    fun cleanReadableEpisodeName(raw: String?, commonTrailingBlock: String?): String {
        if (raw == null) return ""
        var text = stripTrailingNetdiskSuffix(raw, commonTrailingBlock)
        text = HEAD_SIZE_TAG_PATTERN.matcher(text).replaceFirst("")
        text = MEDIA_EXT_PATTERN.matcher(text).replaceFirst("")
        text = stripDuplicateCopyCounter(text)
        text = TECH_NOISE_PATTERN.matcher(text).replaceAll(" ")
        text = KinoScraperTextNormalizer.normalizeReadableEpisodePunctuation(text)
        return text.ifEmpty { raw.trim() }
    }

    @JvmStatic
    fun extractSeasonNumber(text: String?): Int {
        if (text.isNullOrBlank()) return -1
        val norm = normalizeSequelNumerals(stripTrailingNetdiskSuffix(text, ""))
        val se = SEASON_EP_PATTERN.matcher(norm)
        if (se.find()) return parsePositiveInt(se.group(1))
        val m = SEASON_TAG_PATTERN.matcher(norm)
        if (m.find()) {
            m.group(1)?.let { return parsePositiveInt(it) }
            m.group(2)?.let { return parseChineseNumeral(it) }
            m.group(3)?.let { return parsePositiveInt(it) }
            m.group(4)?.let { return parsePositiveInt(it) }
        }
        return -1
    }

    @JvmStatic
    fun isSpecialEpisode(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val cleaned = stripTrailingNetdiskSuffix(raw, "")
        if (ZERO_EP_PATTERN.matcher(cleaned).find()) return true
        if (containsPeriodUnit(cleaned)) return false
        val se = SEASON_EP_PATTERN.matcher(cleaned)
        if (se.find()) {
            if (parsePositiveInt(se.group(1)) == 0 || parsePositiveInt(se.group(2)) == 0) return true
        }
        return SPECIAL_WORD_PATTERN.matcher(cleaned).find()
    }

    @JvmStatic
    fun extractSpecialLabel(raw: String?): String {
        if (raw == null) return "特辑"
        val cleaned = stripTrailingNetdiskSuffix(raw, "")
        if (ZERO_EP_PATTERN.matcher(cleaned).find()) return "第0集"
        val code = SPECIAL_TAG_CODE_PATTERN.matcher(cleaned)
        if (code.find()) {
            val tag = code.group(1).orEmpty().uppercase(Locale.ROOT)
            val num = code.group(2)
            if (!num.isNullOrEmpty()) {
                val n = parsePositiveInt(num)
                return if (n > 0) tag + if (n < 10) "0$n" else n.toString() else tag
            }
            return tag
        }
        val cn = CN_SPECIAL_NUM_PATTERN.matcher(cleaned)
        if (cn.find()) {
            val token = cn.group(1).orEmpty()
            val n = parsePositiveInt(cn.group(2))
            val base = when {
                token.startsWith("番外") -> "番外"
                token.startsWith("预告") -> "预告"
                token.startsWith("先导") -> "先导"
                token.startsWith("总集") -> "总集篇"
                else -> token
            }
            if (n > 0) return "$base$n"
        }
        return when {
            cleaned.contains("先导") -> "先导片"
            cleaned.contains("预告") -> "预告"
            cleaned.contains("花絮") -> "花絮"
            cleaned.contains("番外") -> "番外"
            cleaned.contains("特别篇") -> "特别篇"
            cleaned.contains("特典") -> "特典"
            cleaned.contains("总集") -> "总集篇"
            cleaned.contains("彩蛋") -> "彩蛋"
            else -> "特辑"
        }
    }

    @JvmStatic
    fun stripTechNoise(raw: String?): String {
        if (raw == null) return ""
        var text = TECH_NOISE_PATTERN.matcher(raw).replaceAll(" ")
        text = YEAR_PATTERN.matcher(text).replaceAll(" ")
        text = SEASON_TAG_PATTERN.matcher(text).replaceAll(" ")
        return text
    }

    @JvmStatic
    fun extractEpisodeNumber(rawName: String?): Int = extractEpisodeNumber(rawName, null)

    @JvmStatic
    fun extractEpisodeNumber(rawName: String?, constantNumbers: Set<Int>?): Int {
        if (rawName == null) return -1
        var text = stripTrailingNetdiskSuffix(rawName, "")
        if (text.isEmpty()) return -1
        text = stripDuplicateCopyCounter(text)
        if (isSpecialEpisode(text)) return -1

        SEASON_EP_PATTERN.matcher(text).let { m ->
            if (m.find()) parsePositiveInt(m.group(2)).takeIf { it > 0 }?.let { return it }
        }
        CN_ARABIC_PATTERN.matcher(text).let { m ->
            if (m.find()) parsePositiveInt(m.group(1)).takeIf { it > 0 }?.let { return it }
        }
        CN_NUMERAL_PATTERN.matcher(text).let { m ->
            if (m.find()) parseChineseNumeral(m.group(1)).takeIf { it > 0 }?.let { return it }
        }

        val stripped = stripTechNoise(text)
        EXPLICIT_EP_TOKEN.matcher(stripped).let { m ->
            if (m.find()) parsePositiveInt(m.group(1)).takeIf { it > 0 }?.let { return it }
        }
        ATTACHED_EP_TOKEN.matcher(stripped).let { m ->
            if (m.find()) parsePositiveInt(m.group(1)).takeIf { it > 0 }?.let { return it }
        }
        BRACKETED_EP_TOKEN.matcher(stripped).let { m ->
            if (m.find()) {
                val digits = m.group(1) ?: m.group(2) ?: m.group(3) ?: m.group(4)
                val ep = parsePositiveInt(digits)
                if (ep in 1..2000) return ep
            }
        }

        val withoutDates = DATE_TOKEN_PATTERN.matcher(stripped).replaceAll(" ")
        val nums = ArrayList<Int>()
        val loose = BARE_NUMBER_PATTERN.matcher(withoutDates)
        while (loose.find()) {
            val n = parsePositiveInt(loose.group(1))
            if (n in 1..2000) nums.add(n)
        }
        if (nums.isEmpty()) return -1
        if (nums.size == 1) {
            val only = nums[0]
            if (constantNumbers != null && constantNumbers.contains(only) &&
                KinoScraperTextNormalizer.hasNonNumericWordChars(withoutDates)
            ) {
                return -1
            }
            return only
        }
        val consumed = HashSet<Int>()
        var chosen = -1
        for (n in nums) {
            if (constantNumbers != null && constantNumbers.contains(n) && consumed.add(n)) continue
            chosen = n
        }
        return chosen
    }

    @JvmStatic
    fun scrapeLine(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        override: SeriesScrapeStore.OverrideRecord?,
    ): ScrapedLine = scrapeLine(seriesTitle, "", episodes, override)

    @JvmStatic
    fun scrapeLine(
        seriesTitle: String?,
        lineName: String?,
        episodes: List<Cms.Episode>?,
        override: SeriesScrapeStore.OverrideRecord?,
    ): ScrapedLine {
        if (episodes.isNullOrEmpty()) {
            return ScrapedLine(emptyList(), false, false, 0, 0, false, false)
        }

        val commonBlock = findCommonTrailingBlock(episodes)
        val constantNums = collectConstantNumbers(seriesTitle, episodes, commonBlock)
        val defaultSeason = extractSeasonNumber(lineName).takeIf { it > 0 } ?: extractSeasonNumber(seriesTitle)
        val epOffset = override?.episodeOffset ?: 0
        val preferRaw = override?.preferRawEpisodeNames == true

        val draft = ArrayList<ScrapedEpisode>(episodes.size)
        val seasonsSeen = HashSet<Int>()
        val dateYearsSeen = HashSet<String>()
        var regularCount = 0
        var specialCount = 0
        var periodCount = 0
        var datedCount = 0
        var nonEmptyCount = 0

        for (i in episodes.indices) {
            val ep = episodes[i]
            val raw = ep?.name?.trim().orEmpty()
            val url = ep?.url?.trim().orEmpty()
            val spec = extractEpisodeSpecSummary(raw, url, lineName)
            if (raw.isNotEmpty()) nonEmptyCount++

            val core = stripDuplicateCopyCounter(stripTrailingNetdiskSuffix(raw, commonBlock))
            val readable = cleanReadableEpisodeName(raw, commonBlock)
            val dateTriple = parseDateToken(core)
            val dateKey = dateTriple?.get(0).orEmpty()
            val dateYear = dateTriple?.get(1).orEmpty()
            val dateShort = dateTriple?.get(2).orEmpty()
            if (dateKey.isNotEmpty()) {
                datedCount++
                dateYearsSeen.add(dateYear)
            }
            val partTag = parsePartTag(core)
            val variantTag = parseVariantTag(core)

            val manualNum = override?.episodeNumberOverrides?.get(i)
            if (manualNum != null && manualNum > 0) {
                val season = extractSeasonNumber(core).takeIf { it > 0 } ?: defaultSeason
                if (season > 0) seasonsSeen.add(season)
                val isPeriod = containsPeriodUnit(core)
                if (isPeriod) periodCount++
                regularCount++
                draft.add(
                    ScrapedEpisode(
                        i, raw, season, manualNum, -1, false, "",
                        formatEpisodeBadge(season, manualNum, -1, false, isPeriod, partTag, variantTag),
                        resolveOfficialTitle(override, manualNum),
                        true, isPeriod, partTag, variantTag, dateKey, dateShort, readable, spec,
                    ),
                )
                continue
            }

            if (isSpecialEpisode(core)) {
                specialCount++
                val spLabel = extractSpecialLabel(core)
                draft.add(
                    ScrapedEpisode(
                        i, raw, defaultSeason, -1, -1, true, spLabel, spLabel, "",
                        false, false, "", variantTag, dateKey, dateShort, readable, spec,
                    ),
                )
                continue
            }

            var season = extractSeasonNumber(core).takeIf { it > 0 } ?: defaultSeason
            var epNum = -1
            var endEp = -1
            var isPeriod = false

            val se = SEASON_EP_PATTERN.matcher(core)
            if (se.find()) {
                parsePositiveInt(se.group(1)).takeIf { it > 0 }?.let { season = it }
                parsePositiveInt(se.group(2)).takeIf { it > 0 }?.let { epNum = it }
                val eEnd = se.group(3)?.let { parsePositiveInt(it) } ?: -1
                if (eEnd > epNum && eEnd - epNum <= 6) endEp = eEnd
            }
            if (epNum <= 0) {
                val cnAr = CN_ARABIC_PATTERN.matcher(core)
                if (cnAr.find()) {
                    epNum = parsePositiveInt(cnAr.group(1))
                    val eEnd = cnAr.group(2)?.let { parsePositiveInt(it) } ?: -1
                    if (eEnd > epNum && eEnd - epNum <= 6) endEp = eEnd
                    isPeriod = cnAr.group(3) == "期"
                }
            }
            if (epNum <= 0) {
                val cnNum = CN_NUMERAL_PATTERN.matcher(core)
                if (cnNum.find()) {
                    epNum = parseChineseNumeral(cnNum.group(1))
                    isPeriod = cnNum.group(2) == "期"
                }
            }
            if (epNum <= 0) {
                epNum = extractEpisodeNumber(core, constantNums)
            }

            if (isPeriod) periodCount++
            if (epNum > 0 && epOffset != 0) {
                epNum = maxOf(1, epNum + epOffset)
                if (endEp > 0) endEp = maxOf(epNum, endEp + epOffset)
            }
            if (season > 0 && epNum > 0) seasonsSeen.add(season)
            if (epNum > 0) regularCount++

            val officialTitle = if (epNum > 0) resolveOfficialTitle(override, epNum) else ""
            draft.add(
                ScrapedEpisode(
                    i, raw, season, epNum, endEp, false, "", raw, officialTitle,
                    false, isPeriod, partTag, variantTag, dateKey, dateShort, readable, spec,
                ),
            )
        }

        val multiSeason = seasonsSeen.size >= 2
        val multiYearDates = dateYearsSeen.size >= 2
        val isVariety = nonEmptyCount > 0 && (
            periodCount >= 2 ||
                (periodCount >= 1 && periodCount * 2 >= nonEmptyCount) ||
                (datedCount >= 2 && datedCount * 2 >= nonEmptyCount)
            )

        val result = ArrayList<ScrapedEpisode>(draft.size)
        for (item in draft) {
            val usePeriod = item.isVarietyPeriod || (isVariety && item.episodeNumber > 0)
            val fullDate = if (item.dateKey.length == 8 && multiYearDates) {
                "${item.dateKey.substring(0, 4)}.${item.dateKey.substring(4, 6)}.${item.dateKey.substring(6, 8)}"
            } else {
                item.dateLabel
            }
            val label = when {
                preferRaw && !item.manualOverride -> item.cleanedRawLabel.ifEmpty { item.rawName }
                item.isSpecial ->
                    if (fullDate.isNotEmpty() && item.specialLabel.isNotEmpty()) "$fullDate·${item.specialLabel}"
                    else item.specialLabel
                item.episodeNumber > 0 -> formatEpisodeBadge(
                    item.season, item.episodeNumber, item.endEpisodeNumber,
                    multiSeason, usePeriod, item.partTag, item.variantTag,
                )
                fullDate.isNotEmpty() -> buildDatedFallbackLabel(fullDate, item.variantTag, item.cleanedRawLabel)
                else -> buildUnnumberedLabel(item.rawName, item.cleanedRawLabel, commonBlock)
            }
            result.add(
                ScrapedEpisode(
                    item.sourceIndex, item.rawName, item.season, item.episodeNumber, item.endEpisodeNumber,
                    item.isSpecial, item.specialLabel, label, item.episodeTitle, item.manualOverride,
                    usePeriod, item.partTag, item.variantTag, item.dateKey, fullDate,
                    item.cleanedRawLabel, item.specSummary,
                ),
            )
        }

        resolveDuplicateLabels(result, seriesTitle)
        val scrambled = isOrderScrambled(result)
        return ScrapedLine(result, scrambled, multiSeason, regularCount, specialCount, isVariety, preferRaw)
    }

    @JvmStatic
    fun formatEpisodeBadge(season: Int, epNum: Int, endEp: Int, showSeason: Boolean): String =
        formatEpisodeBadge(season, epNum, endEp, showSeason, false, "", "")

    @JvmStatic
    fun formatEpisodeBadge(
        season: Int,
        epNum: Int,
        endEp: Int,
        showSeason: Boolean,
        isVarietyPeriod: Boolean,
        partTag: String?,
        variantTag: String?,
    ): String {
        if (epNum <= 0) return ""
        val epPad = if (epNum < 10) "0$epNum" else epNum.toString()
        val unit = if (isVarietyPeriod) "期" else "集"
        var badge = when {
            showSeason && season > 0 -> {
                val sPad = if (season < 10) "0$season" else season.toString()
                if (endEp > epNum) {
                    val endPad = if (endEp < 10) "0$endEp" else endEp.toString()
                    "S${sPad}E$epPad-E$endPad"
                } else {
                    "S${sPad}E$epPad"
                }
            }
            endEp > epNum -> {
                val endPad = if (endEp < 10) "0$endEp" else endEp.toString()
                "第$epPad-$endPad$unit"
            }
            else -> "第$epPad$unit"
        }
        if (!partTag.isNullOrEmpty()) badge += partTag
        if (!variantTag.isNullOrEmpty()) badge = "$badge·$variantTag"
        return badge
    }

    @JvmStatic
    fun formatGridEpisodeLabel(
        scraped: ScrapedEpisode?,
        isBookmarked: Boolean,
        hasOverrideOrScrambled: Boolean,
    ): String {
        val parts = formatGridEpisodeCardParts(scraped, isBookmarked, hasOverrideOrScrambled)
        if (parts[0].isEmpty()) return ""
        return if (parts[1].isEmpty()) parts[0] else "${parts[0]} · ${parts[1]}"
    }

    @JvmStatic
    fun formatGridEpisodeCardParts(
        scraped: ScrapedEpisode?,
        isBookmarked: Boolean,
        hasOverrideOrScrambled: Boolean,
    ): Array<String> {
        if (scraped == null) return arrayOf("", "")
        var title = scraped.rawName
        var reformatted = false
        when {
            scraped.manualOverride || scraped.episodeTitle.isNotEmpty() -> {
                title = scraped.displayText()
                reformatted = true
            }
            scraped.isSpecial -> {
                title = if (scraped.rawName.length > 14) {
                    scraped.cleanDisplayLabel.ifEmpty { scraped.specialLabel }
                } else {
                    scraped.rawName
                }
                reformatted = title != scraped.rawName
            }
            scraped.episodeNumber > 0 || scraped.dateLabel.isNotEmpty() -> {
                val noisy = scraped.rawName.length > 14 ||
                    scraped.rawName.contains(".") ||
                    scraped.rawName.contains("【") ||
                    TECH_NOISE_PATTERN.matcher(scraped.rawName).find()
                if (noisy || hasOverrideOrScrambled) {
                    title = scraped.cleanDisplayLabel
                    reformatted = true
                }
            }
            scraped.cleanDisplayLabel.isNotEmpty() && (
                scraped.rawName.length > 18 ||
                    scraped.rawName.contains("【") ||
                    scraped.rawName.contains("..") ||
                    TECH_NOISE_PATTERN.matcher(scraped.rawName).find() ||
                    scraped.specSummary.isNotEmpty()
                ) -> {
                title = scraped.cleanDisplayLabel
                reformatted = true
            }
        }

        var spec = ""
        if (reformatted && scraped.specSummary.isNotEmpty()) {
            val lowerTitle = title.lowercase(Locale.ROOT)
            val sb = StringBuilder()
            for (tok in MIDDOT_SPLIT_PATTERN.split(scraped.specSummary)) {
                val trimmed = tok.trim()
                if (trimmed.isNotEmpty() && !lowerTitle.contains(trimmed.lowercase(Locale.ROOT))) {
                    if (sb.isNotEmpty()) sb.append(" · ")
                    sb.append(trimmed)
                }
            }
            spec = sb.toString()
        }
        return arrayOf(if (isBookmarked) "● $title" else title, spec)
    }

    @JvmStatic
    fun resolveDanmuEpisodeNumber(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
        override: SeriesScrapeStore.OverrideRecord?,
    ): Int {
        if (episodes.isNullOrEmpty()) return 0
        val idx = activeIndex.coerceIn(0, episodes.size - 1)
        val raw = episodes[idx]?.name?.trim().orEmpty()
        if (episodes.size == 1 &&
            (override == null ||
                (override.episodeOffset == 0 && override.episodeNumberOverrides.isNullOrEmpty())) &&
            HistoryResumeMatcher.looksLikeMovieEpisode(raw) &&
            extractEpisodeNumber(raw) <= 0
        ) {
            return 0
        }
        val scraped = scrapeLine(seriesTitle, episodes, override)
        val ep = scraped.atSourceIndex(idx)
        if (ep != null && !ep.isSpecial && ep.episodeNumber > 0) return ep.episodeNumber
        if (ep != null && ep.isSpecial) return 0
        var rank = 0
        for (i in 0..idx) {
            val item = scraped.atSourceIndex(i)
            if (item != null && !item.isSpecial) rank++
        }
        return maxOf(1, maxOf(1, rank) + (override?.episodeOffset ?: 0))
    }

    @JvmStatic
    fun resolveDanmuSeasonNumber(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
        override: SeriesScrapeStore.OverrideRecord?,
    ): Int {
        if (!episodes.isNullOrEmpty()) {
            val idx = activeIndex.coerceIn(0, episodes.size - 1)
            val ep = scrapeLine(seriesTitle, episodes, override).atSourceIndex(idx)
            if (ep != null && ep.season > 0) return ep.season
        }
        val title = override?.matchedTitle?.takeIf { it.isNotEmpty() } ?: seriesTitle
        return extractSeasonNumber(title)
    }

    @JvmStatic
    fun isSingleMovieLine(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
    ): Boolean {
        if (episodes == null || episodes.size != 1) return false
        val name = episodes[activeIndex.coerceIn(0, episodes.size - 1)]?.name?.trim().orEmpty()
        return HistoryResumeMatcher.looksLikeMovieEpisode(name) && extractEpisodeNumber(name) <= 0
    }

    @JvmStatic
    fun findMatchingEpisodeAcrossLines(
        seriesTitle: String?,
        targetLine: Cms.Line?,
        fromLine: Cms.Line?,
        fromEpisode: Cms.Episode?,
        override: SeriesScrapeStore.OverrideRecord?,
    ): Cms.Episode? = findMatchingEpisodeAcrossSources(
        seriesTitle, targetLine, override, fromLine, fromEpisode, override,
    )

    @JvmStatic
    fun findMatchingEpisodeAcrossSources(
        seriesTitle: String?,
        targetLine: Cms.Line?,
        targetOverride: SeriesScrapeStore.OverrideRecord?,
        fromLine: Cms.Line?,
        fromEpisode: Cms.Episode?,
        fromOverride: SeriesScrapeStore.OverrideRecord?,
    ): Cms.Episode? {
        val targetEps = targetLine?.episodes
        if (targetEps.isNullOrEmpty()) return null

        val fromName = fromEpisode?.name
        if (fromName != null) {
            targetEps.firstOrNull { it != null && fromName.equals(it.name, ignoreCase = true) }
                ?.let { return it }
            val cleanFrom = KinoScraperTextNormalizer.stripAllSpaces(
                cleanReadableEpisodeName(fromName, "")
            ).lowercase(Locale.ROOT)
            if (cleanFrom.isNotEmpty()) {
                for (cand in targetEps) {
                    val cname = cand?.name ?: continue
                    val cleanCand = KinoScraperTextNormalizer.stripAllSpaces(
                        cleanReadableEpisodeName(cname, "")
                    ).lowercase(Locale.ROOT)
                    if (cleanFrom == cleanCand) return cand
                }
            }
        }

        val fromIdx = if (fromLine?.episodes != null && fromEpisode != null) {
            fromLine.episodes.indexOf(fromEpisode)
        } else {
            -1
        }
        val fromScraped: ScrapedLine?
        val src: ScrapedEpisode?
        if (fromLine != null && fromIdx >= 0) {
            fromScraped = scrapeLine(seriesTitle, fromLine.name.orEmpty(), fromLine.episodes, fromOverride)
            src = fromScraped.atSourceIndex(fromIdx)
        } else if (fromEpisode != null) {
            fromScraped = scrapeLine(seriesTitle, fromLine?.name.orEmpty(), listOf(fromEpisode), fromOverride)
            src = fromScraped.atSourceIndex(0)
        } else {
            fromScraped = null
            src = null
        }

        val targetScraped = scrapeLine(seriesTitle, targetLine.name.orEmpty(), targetEps, targetOverride)
        if (src != null) {
            when {
                src.isSpecial -> {
                    var exact: Cms.Episode? = null
                    var byClean: Cms.Episode? = null
                    val srcSpec = src.specialLabel.trim()
                    val srcClean = src.cleanedRawLabel.trim()
                    for (cand in targetScraped.episodes) {
                        if (!cand.isSpecial) continue
                        if (srcSpec.isNotEmpty() &&
                            srcSpec.equals(cand.specialLabel.trim(), ignoreCase = true) &&
                            (src.episodeNumber <= 0 || cand.episodeNumber <= 0 || src.episodeNumber == cand.episodeNumber)
                        ) {
                            exact = targetEps[cand.sourceIndex]
                            break
                        }
                        if (srcClean.isNotEmpty() &&
                            srcClean.equals(cand.cleanedRawLabel.trim(), ignoreCase = true) &&
                            byClean == null
                        ) {
                            byClean = targetEps[cand.sourceIndex]
                        }
                    }
                    if (exact != null) return exact
                    if (byClean != null) return byClean
                }
                src.dateKey.isNotEmpty() -> {
                    var exact: Cms.Episode? = null
                    var fallback: Cms.Episode? = null
                    for (cand in targetScraped.episodes) {
                        if (cand.isSpecial || src.dateKey != cand.dateKey) continue
                        if (src.partTag == cand.partTag && src.variantTag == cand.variantTag) {
                            exact = targetEps[cand.sourceIndex]
                            break
                        }
                        if (fallback == null) fallback = targetEps[cand.sourceIndex]
                    }
                    if (exact != null) return exact
                    if (fallback != null) return fallback
                }
                src.episodeNumber > 0 -> {
                    var seasonMatch: Cms.Episode? = null
                    var fallbackMatch: Cms.Episode? = null
                    for (cand in targetScraped.episodes) {
                        if (cand.isSpecial || cand.episodeNumber != src.episodeNumber) continue
                        val seasonOk = src.season <= 0 || cand.season <= 0 || src.season == cand.season
                        if (seasonOk && src.partTag == cand.partTag && src.variantTag == cand.variantTag) {
                            return targetEps[cand.sourceIndex]
                        }
                        if (seasonOk && seasonMatch == null) seasonMatch = targetEps[cand.sourceIndex]
                        if (fallbackMatch == null) fallbackMatch = targetEps[cand.sourceIndex]
                    }
                    if (seasonMatch != null) return seasonMatch
                    if (fallbackMatch != null) return fallbackMatch
                }
            }
        }

        if (fromIdx in targetEps.indices) {
            val flip = fromScraped != null &&
                fromLine?.episodes?.size == targetEps.size &&
                fromScraped.sourceOrderScrambled != targetScraped.sourceOrderScrambled
            val mappedIdx = if (flip) targetEps.size - 1 - fromIdx else fromIdx
            if (mappedIdx in targetEps.indices) return targetEps[mappedIdx]
        }
        return targetEps[0]
    }

    @JvmStatic
    fun cleanLineDisplayName(rawLineName: String?): String {
        val trimmed = rawLineName?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        return KinoScraperTextNormalizer.cleanShareLineDecorators(trimmed).ifEmpty { trimmed }
    }

    @JvmStatic
    fun detectSourceDeliveryTag(site: Cms.Site?, line: Cms.Line?, video: Cms.Video?): String {
        if ((site != null && site.isNetdiskSite()) || PlaybackController.looksLikeNetdiskLine(site, line, "")) {
            return "网盘"
        }
        if (site != null) {
            val api = site.api.orEmpty()
            if (api.startsWith(EmbyLibrary.PREFIX)) return "Emby"
            if (api.startsWith(AlistEngine.PREFIX)) return "AList"
            if (site.supported() || HttpT4Engine.eligible(site)) return "直连"
        }
        video?.lines?.forEach { l ->
            if (l != null && PlaybackController.looksLikeNetdiskLine(site, l, "")) return "网盘"
        }
        return if (site != null) "直连" else ""
    }

    @JvmStatic
    fun extractLineAndSourceQualityTag(
        siteName: String?,
        remarks: String?,
        line: Cms.Line?,
    ): String {
        val sb = StringBuilder()
        if (line != null) {
            line.name?.let { sb.append(' ').append(it) }
            line.episodes?.firstOrNull()?.let { ep ->
                ep.name?.let { sb.append(' ').append(it) }
                ep.url?.let { sb.append(' ').append(it) }
            }
        }
        remarks?.let { sb.append(' ').append(it) }
        siteName?.let { sb.append(' ').append(it) }
        val text = sb.toString()
        val res = detectResolutionTag(text)
        if (res.isNotEmpty()) return res
        val lower = text.lowercase(Locale.ROOT)
        return when {
            lower.contains("原画") || lower.contains("remux") || lower.contains("蓝光") -> "原画"
            lower.contains("杜比") || lower.contains("dolby") -> "杜比"
            lower.contains("hdr") -> "HDR"
            else -> ""
        }
    }

    @JvmStatic
    fun formatRangeLabel(
        scraped: ScrapedLine?,
        orderedIndices: List<Int>?,
        start: Int,
        end: Int,
    ): String {
        if (orderedIndices.isNullOrEmpty() || start >= end) return ""
        val safeEnd = minOf(end, orderedIndices.size)
        val first = scraped?.atSourceIndex(orderedIndices[start])
        val last = scraped?.atSourceIndex(orderedIndices[safeEnd - 1])
        if (first != null && last != null &&
            !first.isSpecial && !last.isSpecial &&
            first.episodeNumber > 0 && last.episodeNumber > 0
        ) {
            return when {
                scraped.multiSeason && first.season > 0 && last.season > 0 ->
                    "S${first.season}E${first.episodeNumber}–S${last.season}E${last.episodeNumber}"
                scraped.isVarietyLine -> "第${first.episodeNumber}–${last.episodeNumber}期"
                else -> "${first.episodeNumber}–${last.episodeNumber}"
            }
        }
        return "${start + 1}–$safeEnd"
    }

    @JvmStatic
    fun cleanNetdiskDanmuQuery(rawTitle: String?, episodeName: String?): String {
        var query = stripCloudDriveWords(cleanWorkTitle(rawTitle))
        if (query.length <= 1 && episodeName != null) {
            var ep = stripTrailingNetdiskSuffix(episodeName, "")
            ep = MEDIA_EXT_PATTERN.matcher(ep).replaceAll(" ")
            ep = EP_TAIL_PATTERN.matcher(ep).replaceAll(" ")
            val cleaned = stripCloudDriveWords(cleanWorkTitle(ep))
            if (cleaned.isNotEmpty()) query = cleaned
        }
        return KinoScraperTextNormalizer.collapseSpaces(query)
    }

    @JvmStatic
    fun stripCloudDriveWords(text: String?): String =
        KinoScraperTextNormalizer.stripCloudDriveWords(text)

    @JvmStatic
    fun parsePositiveInt(digits: String?): Int = TvSeriesQueryParser.parsePositiveInt(digits)

    @JvmStatic
    fun parseChineseNumeral(cn: String?): Int = TvSeriesQueryParser.parseChineseNumeral(cn)

    @JvmStatic
    fun scoreMetadataCandidate(
        targetTitle: String?,
        targetYear: String?,
        targetIsSeries: Boolean,
        targetEpisodeCount: Int,
        candTitle: String?,
        candYear: String?,
        candKind: String?,
        candEpisodeCount: Int,
        candPosterUrl: String?,
        candRating: Double,
    ): Int = TvSeriesQueryParser.scoreMetadataCandidate(
        targetTitle, targetYear, targetIsSeries, targetEpisodeCount,
        candTitle, candYear, candKind, candEpisodeCount, candPosterUrl, candRating,
    )

    @JvmStatic
    fun toChineseNumeral(n: Int): String = TvSeriesQueryParser.toChineseNumeral(n)

    @JvmStatic
    fun toSimplifiedCjk(raw: String?): String = TvSeriesQueryParser.toSimplifiedCjk(raw)

    @JvmStatic
    fun extractEmbeddedTmdbId(raw: String?): String = TvSeriesQueryParser.extractEmbeddedTmdbId(raw)

    @JvmStatic
    fun extractEmbeddedImdbId(raw: String?): String = TvSeriesQueryParser.extractEmbeddedImdbId(raw)

    @JvmStatic
    fun truncateAtTechnicalBoundary(raw: String?): String =
        TvSeriesQueryParser.truncateAtTechnicalBoundary(raw)

    @JvmStatic
    fun splitBilingualTitle(raw: String?): Array<String> =
        TvSeriesQueryParser.splitBilingualTitle(raw)

    @JvmStatic
    fun parseScrapeQuery(raw: String?): ParsedScrapeQuery = TvSeriesQueryParser.parseScrapeQuery(raw)

    @JvmStatic
    fun inferVideoSeasonNumber(video: Cms.Video?): Int =
        TvSeriesQueryParser.inferVideoSeasonNumber(video)

    @JvmStatic
    fun isSameWorkSeasonMatch(
        targetBaseTitle: String?,
        targetSeason: Int,
        candTitle: String?,
    ): Boolean = TvSeriesQueryParser.isSameWorkSeasonMatch(targetBaseTitle, targetSeason, candTitle)

    private fun isNoisyResourceName(rawName: String?): Boolean {
        if (rawName == null) return false
        return rawName.contains("..") || rawName.contains("【") || TECH_NOISE_PATTERN.matcher(rawName).find()
    }

    private fun findTrailingLenticularBlock(text: String?): String {
        val trimmed = text?.trim().orEmpty()
        if (!trimmed.endsWith("】")) return ""
        var depth = 0
        var start = -1
        for (i in trimmed.length - 1 downTo 0) {
            when (trimmed[i]) {
                '】' -> depth++
                '【' -> {
                    depth--
                    if (depth == 0) {
                        start = i
                        break
                    }
                }
            }
        }
        if (start <= 0) return ""
        val len = trimmed.length - start
        return if (len in 2..140) trimmed.substring(start) else ""
    }

    private fun findCommonTrailingBlock(episodes: List<Cms.Episode>?): String {
        if (episodes == null || episodes.size < 2) return ""
        val freq = HashMap<String, Int>()
        var nonEmpty = 0
        for (ep in episodes) {
            val name = ep?.name?.trim().orEmpty()
            if (name.isEmpty()) continue
            nonEmpty++
            var block = findTrailingLenticularBlock(name)
            if (block.isEmpty()) {
                val m = TAIL_LENTICULAR_PATTERN.matcher(name)
                if (m.find()) block = m.group().trim()
            }
            if (block.isNotEmpty()) freq[block] = (freq[block] ?: 0) + 1
        }
        if (nonEmpty < 2) return ""
        val minCount = ceil(nonEmpty * 0.60).toInt()
        var best = ""
        var bestCount = 0
        for ((k, v) in freq) {
            if (v >= minCount && v > bestCount) {
                best = k
                bestCount = v
            }
        }
        return best
    }

    private fun stripDuplicateCopyCounter(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        val m = COPY_COUNTER_PATTERN.matcher(text)
        if (!m.find()) return text
        val stripped = m.replaceFirst("").trim()
        if (stripped.isEmpty()) return text
        val probe = stripTechNoise(stripped)
        val hasOtherToken = SEASON_EP_PATTERN.matcher(stripped).find() ||
            CN_ARABIC_PATTERN.matcher(stripped).find() ||
            CN_NUMERAL_PATTERN.matcher(stripped).find() ||
            EXPLICIT_EP_TOKEN.matcher(probe).find() ||
            ATTACHED_EP_TOKEN.matcher(probe).find() ||
            DATE_CAPTURE_PATTERN.matcher(stripped).find() ||
            BARE_NUMBER_PATTERN.matcher(DATE_TOKEN_PATTERN.matcher(probe).replaceAll(" ")).find()
        return if (hasOtherToken) stripped else text
    }

    private fun parseDateToken(core: String?): Array<String>? {
        if (core.isNullOrEmpty()) return null
        val m = DATE_CAPTURE_PATTERN.matcher(core)
        if (!m.find()) return null
        val y = m.group(1) ?: return null
        val mo = m.group(2) ?: return null
        val d = m.group(3) ?: return null
        return arrayOf("$y$mo$d", y, "$mo.$d")
    }

    private fun parsePartTag(core: String?): String {
        if (core.isNullOrEmpty()) return ""
        val m = PART_SUFFIX_PATTERN.matcher(core)
        return if (m.find()) m.group(1).orEmpty() else ""
    }

    private fun parseVariantTag(core: String?): String {
        if (core.isNullOrEmpty()) return ""
        val lower = core.lowercase(Locale.ROOT)
        for ((needle, tag) in VARIANT_RULES) {
            if (lower.contains(needle)) return tag
        }
        return ""
    }

    private fun containsPeriodUnit(core: String?): Boolean {
        if (core.isNullOrEmpty()) return false
        val a = CN_ARABIC_PATTERN.matcher(core)
        if (a.find() && a.group(3) == "期") return true
        val n = CN_NUMERAL_PATTERN.matcher(core)
        return n.find() && n.group(2) == "期"
    }

    private fun variantRank(tag: String?): Int = when (tag) {
        null, "" -> 0
        "完整版", "未删减", "无删减", "加长版", "导剪版" -> 1
        "沉浸版", "纯享版" -> 2
        "加更", "会员版" -> 3
        "抢先版", "超前营业", "超前企划", "超前看" -> 4
        "未播", "衍生", "陪看", "直拍", "Reaction", "精编版" -> 5
        "先导片", "先导", "特别篇", "番外", "特辑" -> 6
        "花絮", "幕后", "彩蛋", "预告" -> 7
        else -> 8
    }

    private fun partRank(tag: String?): Int = when (tag) {
        "上" -> 1
        "中" -> 2
        "下" -> 3
        else -> 0
    }

    private fun compareEpisodes(a: ScrapedEpisode, b: ScrapedEpisode): Int {
        if (a.isSpecial != b.isSpecial) return if (a.isSpecial) 1 else -1
        val sa = if (a.season > 0) a.season else 1
        val sb = if (b.season > 0) b.season else 1
        if (sa != sb) return sa.compareTo(sb)
        val aHas = a.episodeNumber > 0
        val bHas = b.episodeNumber > 0
        if (aHas && bHas) {
            if (a.episodeNumber != b.episodeNumber) return a.episodeNumber.compareTo(b.episodeNumber)
            val vr = variantRank(a.variantTag).compareTo(variantRank(b.variantTag))
            if (vr != 0) return vr
            val pr = partRank(a.partTag).compareTo(partRank(b.partTag))
            if (pr != 0) return pr
            if (a.dateKey.isNotEmpty() && b.dateKey.isNotEmpty()) {
                val dr = a.dateKey.compareTo(b.dateKey)
                if (dr != 0) return dr
            }
            return 0
        }
        if (aHas != bHas) return if (aHas) -1 else 1
        if (a.dateKey.isNotEmpty() && b.dateKey.isNotEmpty()) {
            val dr = a.dateKey.compareTo(b.dateKey)
            if (dr != 0) return dr
            val vr = variantRank(a.variantTag).compareTo(variantRank(b.variantTag))
            if (vr != 0) return vr
        }
        return 0
    }

    private fun buildDatedFallbackLabel(dateLabel: String, variantTag: String, cleanedRaw: String?): String {
        if (variantTag.isNotEmpty()) return "$dateLabel·$variantTag"
        val rest = EDGE_DELIM_PATTERN.matcher(
            cleanedRaw?.let { DATE_TOKEN_PATTERN.matcher(it).replaceAll(" ").trim() }.orEmpty()
        ).replaceAll("").trim()
        return if (rest.isNotEmpty() && rest.length <= 10) "$dateLabel·$rest" else "${dateLabel}期"
    }

    private fun buildUnnumberedLabel(rawName: String?, cleanedRaw: String?, commonBlock: String?): String {
        val raw = rawName?.trim().orEmpty()
        val candidate = cleanedRaw?.trim().orEmpty()
        val noisy = isNoisyResourceName(raw) ||
            RELEASE_TOKEN_PATTERN.matcher(candidate).find() ||
            GROUP_SUFFIX_PATTERN.matcher(candidate).find()
        if (!noisy && candidate.isNotEmpty() && !YEAR_OR_SYMBOL_ONLY_PATTERN.matcher(candidate).matches()) {
            return candidate
        }
        val probe = "${stripTrailingNetdiskSuffix(raw, commonBlock)} $candidate".lowercase(Locale.ROOT)
        val tags = ArrayList<String>(2)
        if (probe.contains("imax")) tags.add("IMAX版")
        when {
            probe.contains("未删减") || probe.contains("uncut") -> tags.add("未删减版")
            probe.contains("无删减") || probe.contains("unrated") -> tags.add("无删减版")
            probe.contains("导剪") || probe.contains("director") -> tags.add("导剪版")
            probe.contains("加长") || probe.contains("extended") -> tags.add("加长版")
            probe.contains("fixed") || probe.contains("修正") || probe.contains("修复") -> tags.add("修正版")
            probe.contains("重映") -> tags.add("重映版")
        }
        when {
            probe.contains("国粤") -> tags.add("国粤")
            probe.contains("粤语") || probe.contains("粤配") -> tags.add("粤语")
            probe.contains("国语") || probe.contains("国配") -> tags.add("国语")
        }
        if (tags.isNotEmpty()) {
            val sb = StringBuilder("正片")
            for (i in 0 until minOf(tags.size, 2)) sb.append(" · ").append(tags[i])
            return sb.toString()
        }
        var skeleton = SEPARATED_YEAR_PATTERN.matcher(
            GROUP_SUFFIX_PATTERN.matcher(candidate).replaceAll(" ")
        ).replaceAll(" ")
        while (true) {
            val next = RELEASE_TOKEN_PATTERN.matcher(skeleton).replaceAll(" ")
            if (next == skeleton) break
            skeleton = next
        }
        skeleton = KinoScraperTextNormalizer.normalizeSkeletonPunctuation(skeleton)
        return if (skeleton.isEmpty() || YEAR_OR_SYMBOL_ONLY_PATTERN.matcher(skeleton).matches()) "正片" else skeleton
    }

    private fun resolveDuplicateLabels(items: MutableList<ScrapedEpisode>, seriesTitle: String?) {
        if (items.size < 2) return
        val groups = LinkedHashMap<String, MutableList<Int>>()
        for (i in items.indices) {
            val lbl = items[i].cleanDisplayLabel
            if (lbl.isNotEmpty()) groups.getOrPut(lbl) { ArrayList() }.add(i)
        }
        val cleanSeries = cleanWorkTitle(seriesTitle)
        for (idxs in groups.values) {
            if (idxs.size < 2) continue

            val cardKeys = HashSet<String>()
            var distinctWithSpec = true
            for (i in idxs) {
                val ep = items[i]
                if (ep.specSummary.isEmpty() || !cardKeys.add("${ep.cleanDisplayLabel}|${ep.specSummary}")) {
                    distinctWithSpec = false
                    break
                }
            }
            if (distinctWithSpec) continue

            val dates = HashSet<String>()
            var allDated = true
            for (i in idxs) {
                val d = items[i].dateLabel
                if (d.isEmpty()) allDated = false else dates.add(d)
            }
            if (allDated && dates.size > 1) {
                for (i in idxs) {
                    val ep = items[i]
                    items[i] = ep.withCleanDisplayLabel("${ep.cleanDisplayLabel} (${ep.dateLabel})")
                }
                if (areLabelsUnique(items, idxs)) continue
            }

            val specMap = HashMap<Int, String>()
            val uniqueSpecs = HashSet<String>()
            for (i in idxs) {
                val tag = findSpecTag(items[i].rawName)
                specMap[i] = tag
                if (tag.isNotEmpty()) uniqueSpecs.add(tag)
            }
            if (uniqueSpecs.size >= 2) {
                for (i in idxs) {
                    val tag = specMap[i]
                    if (!tag.isNullOrEmpty()) {
                        val ep = items[i]
                        items[i] = ep.withCleanDisplayLabel("${ep.cleanDisplayLabel}·$tag")
                    }
                }
                if (areLabelsUnique(items, idxs)) continue
            }

            for (pos in idxs.indices) {
                val i = idxs[pos]
                val ep = items[i]
                if (ep.manualOverride) continue
                var readable = ep.cleanedRawLabel.ifEmpty { ep.rawName }
                if (cleanSeries.isNotEmpty() &&
                    readable.length > cleanSeries.length + 1 &&
                    readable.startsWith(cleanSeries)
                ) {
                    val tail = KinoScraperTextNormalizer.stripLeadingSeparators(
                        readable.substring(cleanSeries.length)
                    )
                    if (tail.isNotEmpty()) readable = tail
                }
                val usable = readable.isNotEmpty() &&
                    !isNoisyResourceName(ep.rawName) &&
                    !YEAR_OR_SYMBOL_ONLY_PATTERN.matcher(readable).matches()
                items[i] = if (usable) {
                    ep.withCleanDisplayLabel(readable)
                } else {
                    val num = if (pos + 1 < 10) "0${pos + 1}" else "${pos + 1}"
                    ep.withCleanDisplayLabel("${ep.cleanDisplayLabel.ifEmpty { "片源" }} $num")
                }
            }
        }
    }

    private fun areLabelsUnique(items: List<ScrapedEpisode>, idxs: List<Int>): Boolean {
        val seen = HashSet<String>()
        for (i in idxs) if (!seen.add(items[i].cleanDisplayLabel)) return false
        return true
    }

    private fun findSpecTag(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val lower = raw.lowercase(Locale.ROOT)
        for ((needle, tag) in SPEC_TAG_RULES) {
            if (lower.contains(needle)) return tag
        }
        return ""
    }

    private fun isOrderScrambled(items: List<ScrapedEpisode>): Boolean {
        if (items.size < 2) return false
        val seenIds = HashSet<String>()
        var regularTotal = 0
        var dupCount = 0
        for (ep in items) {
            if (ep.isSpecial || ep.episodeNumber <= 0) continue
            regularTotal++
            val id = "${if (ep.season > 0) ep.season else 1}:${ep.episodeNumber}:${ep.partTag}:${ep.variantTag}:${ep.dateKey}"
            if (!seenIds.add(id)) dupCount++
        }
        if (regularTotal >= 2 && dupCount * 5 >= regularTotal * 2) return false

        var prev: ScrapedEpisode? = null
        var numbered = 0
        var seenRegular = false
        var leadingSpecial = false
        for (ep in items) {
            if (ep.isSpecial) {
                if (!seenRegular) leadingSpecial = true
                continue
            }
            if (ep.episodeNumber <= 0 && ep.dateKey.isEmpty()) continue
            seenRegular = true
            if (ep.episodeNumber > 0) numbered++
            if (prev != null && compareEpisodes(ep, prev) < 0) return true
            prev = ep
        }
        return leadingSpecial && numbered >= 2
    }

    private fun collectConstantNumbers(
        seriesTitle: String?,
        episodes: List<Cms.Episode>,
        commonBlock: String,
    ): Set<Int> {
        val constants = HashSet<Int>()
        if (!seriesTitle.isNullOrBlank()) {
            val m = BARE_NUMBER_PATTERN.matcher(stripTechNoise(normalizeSequelNumerals(seriesTitle)))
            while (m.find()) {
                val n = parsePositiveInt(m.group(1))
                if (n in 1..99) constants.add(n)
            }
        }
        if (episodes.size < 3) return constants
        val docFreq = HashMap<Int, Int>()
        var nonEmpty = 0
        for (ep in episodes) {
            val name = ep?.name
            if (name.isNullOrBlank()) continue
            nonEmpty++
            val core = stripDuplicateCopyCounter(stripTrailingNetdiskSuffix(name, commonBlock))
            val cleaned = DATE_TOKEN_PATTERN.matcher(
                TITLE_CLUTTER_PATTERN.matcher(stripTechNoise(core)).replaceAll(" ")
            ).replaceAll(" ")
            val m = BARE_NUMBER_PATTERN.matcher(cleaned)
            val seen = HashSet<Int>()
            var tokens = 0
            while (m.find()) {
                val n = parsePositiveInt(m.group(1))
                if (n in 1..2000) {
                    seen.add(n)
                    tokens++
                }
            }
            if (tokens >= 2) {
                for (n in seen) docFreq[n] = (docFreq[n] ?: 0) + 1
            }
        }
        if (nonEmpty >= 3) {
            val threshold = ceil(nonEmpty * 0.80).toInt()
            for ((k, v) in docFreq) {
                if (v >= threshold) constants.add(k)
            }
        }
        return constants
    }

    private fun resolveOfficialTitle(override: SeriesScrapeStore.OverrideRecord?, epNum: Int): String =
        if (epNum > 0) override?.officialEpisodeTitles?.get(epNum)?.trim().orEmpty() else ""
}
