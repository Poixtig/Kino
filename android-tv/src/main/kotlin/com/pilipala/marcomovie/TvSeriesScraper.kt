// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.ceil

/**
 * Unified episode & series scraping engine for ALL Android TV media sources (subscription CMS,
 * CSP/JS/Python plugins, cloud drives, AList, Emby, and local USB hard drives).
 */
object TvSeriesScraper {
    private val RX_MIDDOT_SEP: Pattern = Pattern.compile(" · ")
    private val RX_EDGE_DELIMS: Pattern = Pattern.compile("^[-·._\\s]+|[-·._\\s]+$")
    private val RX_EP_TAIL_MARKER: Pattern =
        Pattern.compile("(?i)(?:S\\d{1,2}E\\d{1,4}.*|第\\s*\\d+\\s*[集话期].*)$")

    @JvmField
    val RX_CONTROL_CHARS: Pattern = Pattern.compile("[\\p{Cntrl}]+")

    @JvmField
    val RX_TRAILING_SEQUEL_SEP: Pattern = Pattern.compile("[\\s._\\-·•:：/]+$")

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
        @JvmField val rawName: String = rawName ?: ""
        @JvmField val specialLabel: String = specialLabel ?: ""
        @JvmField val cleanDisplayLabel: String = cleanDisplayLabel ?: ""
        @JvmField val episodeTitle: String = episodeTitle ?: ""
        @JvmField val partTag: String = partTag ?: ""
        @JvmField val variantTag: String = variantTag ?: ""
        @JvmField val dateKey: String = dateKey ?: ""
        @JvmField val dateLabel: String = dateLabel ?: ""
        @JvmField val cleanedRawLabel: String = cleanedRawLabel ?: ""
        @JvmField val specSummary: String = specSummary ?: ""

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
            sourceIndex,
            rawName,
            season,
            episodeNumber,
            endEpisodeNumber,
            isSpecial,
            specialLabel,
            cleanDisplayLabel,
            episodeTitle,
            manualOverride,
            false,
            "",
            "",
            "",
            "",
            "",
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
            sourceIndex,
            rawName,
            season,
            episodeNumber,
            endEpisodeNumber,
            isSpecial,
            specialLabel,
            cleanDisplayLabel,
            episodeTitle,
            manualOverride,
            isVarietyPeriod,
            partTag,
            variantTag,
            dateKey,
            dateLabel,
            cleanedRawLabel,
            extractEpisodeSpecSummary(rawName, "", ""),
        )

        fun withCleanDisplayLabel(newLabel: String?): ScrapedEpisode = ScrapedEpisode(
            sourceIndex,
            rawName,
            season,
            episodeNumber,
            endEpisodeNumber,
            isSpecial,
            specialLabel,
            newLabel,
            episodeTitle,
            manualOverride,
            isVarietyPeriod,
            partTag,
            variantTag,
            dateKey,
            dateLabel,
            cleanedRawLabel,
            specSummary,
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
        ) : this(
            episodes,
            sourceOrderScrambled,
            multiSeason,
            regularCount,
            specialCount,
            false,
            false,
        )

        fun atSourceIndex(sourceIndex: Int): ScrapedEpisode? {
            if (sourceIndex < 0 || sourceIndex >= episodes.size) return null
            return episodes[sourceIndex]
        }

        /**
         * Returns non-mutating ordered source indices for UI rendering. Keeps raw array order when
         * [sortByScraped] is false, or sorts by `(isSpecial, season, episodeNumber, variantRank,
         * partRank, dateKey, sourceIndex)` when true.
         */
        fun orderedIndices(
            sortByScraped: Boolean,
            hideSpecials: Boolean,
            descending: Boolean,
        ): List<Int> {
            val filtered = ArrayList<ScrapedEpisode>(episodes.size)
            for (ep in episodes) {
                if (hideSpecials && ep.isSpecial && regularCount > 0) continue
                filtered.add(ep)
            }
            if (sortByScraped) {
                filtered.sortWith { a, b ->
                    val cmp = compareScrapedOrder(a, b)
                    if (cmp != 0) cmp else a.sourceIndex.compareTo(b.sourceIndex)
                }
            }
            if (descending) {
                filtered.reverse()
            }
            val indices = ArrayList<Int>(filtered.size)
            for (ep in filtered) {
                indices.add(ep.sourceIndex)
            }
            return indices
        }
    }

    private val SEASON_EP_RANGE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*e?(?:p)?\\.?\\s*0*(\\d{1,4}))?"
    )
    private val CN_ARABIC_EP_PATTERN: Pattern =
        Pattern.compile("第\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*0*(\\d{1,4}))?\\s*([集话話回期篇章])")
    private val CN_NUMERAL_EP_PATTERN: Pattern =
        Pattern.compile("第\\s*([一二三四五六七八九十百千零〇两兩]{1,6})\\s*([集话話回期篇章])")
    private val EP_ZERO_PATTERN: Pattern =
        Pattern.compile("(?i)(?:第\\s*0+\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0+(?:$|[^0-9]))")
    private val SPECIAL_KEYWORD_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:(?:^|[^a-z0-9])(?:sp|ova|oad|pv|cm|op|ed|ncop|nced|extra|bonus|trailer|teaser|preview|behind|making)(?:\\s*\\d{0,3})(?:$|[^a-z0-9])|预告|先导|花絮|番外|特别篇|特典|总集篇|总集|幕后|彩蛋|片花|精编|定档|终极预告|主题曲|片头曲|片尾曲|小剧场|抢先看)"
    )
    private val SPECIAL_CODE_PATTERN: Pattern =
        Pattern.compile("(?i)(?:^|[^a-z0-9])(sp|ova|oad|pv|op|ed)\\s*0*(\\d{1,2})?(?:$|[^a-z0-9])")
    private val CN_SPECIAL_NUMBERED_PATTERN: Pattern = Pattern.compile(
        "(番外篇?|特别篇|特典|预告片?|花絮|先导片?|总集篇?|彩蛋)\\s*(?:第\\s*)?0*([1-9]\\d{0,2})(?=$|[^0-9a-zA-Z])"
    )
    private val SEASON_ONLY_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:第\\s*0*(\\d{1,2})\\s*季|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*季|season\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))"
    )
    private val EXPLICIT_EP_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:^|[^a-z0-9])ep?\\.?\\s*0*(\\d{1,4})(?:\\s*[-~～]\\s*e?p?\\.?\\s*0*(\\d{1,4}))?(?:$|[^a-z0-9])"
    )
    private val ATTACHED_EP_PATTERN: Pattern =
        Pattern.compile("(?i)(?:[\\u4e00-\\u9fff_\\-.\\s])ep?\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9])")

    // Match [01] / 【01】 / (第01集) / (01集) / (01), while NEVER matching single-digit copy suffixes
    // like (1) / （2） used by Quark/Baidu/OS duplicate saves.
    private val BRACKET_EP_PATTERN: Pattern = Pattern.compile(
        "(?:[\\[【]\\s*(?:第)?0*(\\d{1,4})(?:\\s*[集话話期完全])?\\s*[\\]】]|[(（]\\s*(?:第\\s*0*(\\d{1,4})(?:\\s*[集话話期])?|0*(\\d{1,4})\\s*[集话話期]|0(\\d{1,3}))\\s*[)）])"
    )
    private val VARIETY_DATE_PATTERN: Pattern =
        Pattern.compile("(?:19|20)\\d{2}[.\\-/]?\\d{2}[.\\-/]?\\d{2}\\s*期?")
    private val VARIETY_DATE_CAPTURE_PATTERN: Pattern = Pattern.compile(
        "(?<![0-9])((?:19|20)\\d{2})[.\\-/]?(0[1-9]|1[0-2])[.\\-/]?(0[1-9]|[12]\\d|3[01])(?![0-9])"
    )
    private val TRAILING_NETDISK_FOLDER_AFTER_EXT: Pattern = Pattern.compile(
        "(?i)(\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8))\\s*(?:【[^】]*】|\\[[^\\]]*\\])+$"
    )
    private val TRAILING_LENTICULAR_BLOCK: Pattern = Pattern.compile("\\s*【[^】]{2,80}】\\s*$")
    private val LEADING_SIZE_TAG_PATTERN: Pattern = Pattern.compile(
        "(?i)^\\s*[\\[【(（]\\s*\\d+(?:\\.\\d+)?\\s*(?:gb|mb|kb|gib|mib|g|m)\\s*[\\]】)）]\\s*"
    )
    private val TRAILING_COPY_COUNTER_PATTERN: Pattern = Pattern.compile(
        "\\s*[(（]\\s*[1-9]\\d?\\s*[)）]\\s*(?=(?:\\.[a-z0-9]{2,4})?$)",
        Pattern.CASE_INSENSITIVE
    )
    private val FILE_EXT_PATTERN: Pattern = Pattern.compile(
        "(?i)\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8|srt|ass|vtt)$"
    )
    private val PART_AFTER_EP_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:第\\s*(?:\\d{1,4}|[一二三四五六七八九十百千零〇两兩]{1,6})\\s*[集话話回期篇章]|ep?\\.?\\s*\\d{1,4})\\s*[._\\-·(（\\[]*\\s*(上|中|下)(?:篇|集|期|部)?(?=$|[\\s._\\-·)）\\]]|4k|8k|2k|1080|2160|720|hdr|加更|沉浸|纯享|抢先|完整|会员|花絮|幕后|彩蛋|未播|衍生|\\.)"
    )

    @JvmField
    val TECH_NOISE_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:\\d{3,4}\\s*[xX×]\\s*\\d{3,4}|(?:2160|1440|1080|720|576|480|360)[pi]|(?:2k|4k|8k)|(?:8|10|12)\\s*bit|(?:24|25|30|48|50|60|120)\\s*(?:fps|帧|hz)|hdr10\\+?|hdr|sdr|dovi(?:\\.p[578])?|dolby\\s*vision|hi10p?|bd(?:25|50|66|100)|avs[23]?|atmos|dts(?:-?hd)?|truehd|ddp\\s*5\\.?1|ddp\\s*2\\.?0|dd\\+?\\s*5\\.?1|aac\\s*2\\.?0|ac3|eac3|flac|opus|(?<![a-z0-9])(?:5\\.1|7\\.1|2\\.0)(?![a-z0-9])|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|av1|vp9|web-?dl|webrip|bluray|blu-?ray|bdrip|remux|hq|uhd|fhd|hdrip|\\d+(?:\\.\\d+)?\\s*(?:gb|mb|kb|gib|mib|mbps|kbps)|(?:^|[^0-9])v[234](?:$|[^a-z0-9])|\\.(?:mkv|mp4|m4v|avi|mov|ts|m2ts|flv|rmvb|wmv|webm|mpg|mpeg|vob|iso|strm|m3u8|srt|ass|vtt))"
    )

    @JvmField
    val YEAR_PATTERN: Pattern = Pattern.compile("(?<![0-9])(?:19[4-9]\\d|20[0-3]\\d)(?![0-9])")

    private val BRACKET_YEAR_PATTERN: Pattern =
        Pattern.compile("[\\[【(（]\\s*(?:19[4-9]\\d|20[0-3]\\d)\\s*[\\]】)）]")
    private val DELIMITED_YEAR_PATTERN: Pattern =
        Pattern.compile("(?<=[\\s._\\-])(?:19[4-9]\\d|20[0-3]\\d)(?=$|[\\s._\\-])")
    private val LOOSE_NUMBER_PATTERN: Pattern = Pattern.compile("(?<![0-9])0*(\\d{1,4})(?![0-9])")
    private val TITLE_NOISE_TAGS: Pattern = Pattern.compile(
        "(?i)(?:[\\[【(（][^\\]】)）]*(?:4k|8k|2k|1080p|2160p|720p|hdr|杜比|高码|蓝光|原盘|国语|粤语|中字|双语|字幕|更新|全\\d+集|\\d+集全|共\\d+集|完结|连载|未删减|修正|高帧|60帧|120帧|hd|bd|tc|ts)[^\\]】)）]*[\\]】)）]|更新至?\\s*第?\\s*\\d+\\s*[集话期]?|连载至?\\s*\\d+|全\\s*\\d+\\s*[集话期]|\\d+\\s*[集话期]全|共\\s*\\d+\\s*[集话期]|第\\s*\\d+\\s*集(?:完)?|国语中字|粤语中字|中英双字|蓝光原盘|4k高码|高清修复版|未删减版|完整版|抢先版|hd中字)"
    )
    private val COMPACT_CLEAN_PATTERN: Pattern =
        Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？!？【】\\[\\]()（）《》<>「」『』]+")
    private val BARE_YEAR_OR_PUNCT_PATTERN: Pattern =
        Pattern.compile("^(?:(?:19|20)\\d{2}|[0-9\\s._\\-·•&+|/]+)$")
    private val SHORT_ASCII_RELEASE_TOKEN_PATTERN: Pattern = Pattern.compile(
        "(?i)(?:^|[\\s.·•])(?:yk|edr|dv|hfr|hq|bd|hd|uhd|fhd|sdr|hdr|hevc|avc|av1|x265|x264|h265|h264|ddp|dts|web|dl|aac|iso|rip|ver)(?=$|[\\s.·•])"
    )
    private val RELEASE_GROUP_SUFFIX_PATTERN: Pattern =
        Pattern.compile("\\s*-\\s*[\\u4e00-\\u9fffA-Za-z0-9]{1,8}(?=$|\\s)")

    private val VARIANT_TAG_RULES = arrayOf(
        arrayOf("沉浸版", "沉浸版"),
        arrayOf("沉浸", "沉浸版"),
        arrayOf("加更版", "加更"),
        arrayOf("加更", "加更"),
        arrayOf("抢先版", "抢先版"),
        arrayOf("抢先看", "抢先版"),
        arrayOf("超前营业", "超前营业"),
        arrayOf("超前企划", "超前企划"),
        arrayOf("超前看", "超前看"),
        arrayOf("纯享版", "纯享版"),
        arrayOf("纯享", "纯享版"),
        arrayOf("会员版", "会员版"),
        arrayOf("vip版", "会员版"),
        arrayOf("未播版", "未播"),
        arrayOf("未播", "未播"),
        arrayOf("衍生版", "衍生"),
        arrayOf("衍生", "衍生"),
        arrayOf("陪看版", "陪看"),
        arrayOf("陪看", "陪看"),
        arrayOf("直拍", "直拍"),
        arrayOf("reaction", "Reaction"),
        arrayOf("未删减", "未删减"),
        arrayOf("无删减", "无删减"),
        arrayOf("加长版", "加长版"),
        arrayOf("导演剪辑版", "导剪版"),
        arrayOf("导剪版", "导剪版"),
        arrayOf("完整版", "完整版"),
        arrayOf("精编版", "精编版"),
        arrayOf("精编", "精编版"),
        arrayOf("先导片", "先导片"),
        arrayOf("先导", "先导"),
        arrayOf("特别篇", "特别篇"),
        arrayOf("番外", "番外"),
        arrayOf("花絮", "花絮"),
        arrayOf("幕后", "幕后"),
        arrayOf("彩蛋", "彩蛋"),
        arrayOf("特辑", "特辑"),
        arrayOf("预告", "预告"),
    )

    private val SPEC_DISAMBIG_RULES = arrayOf(
        arrayOf("4k", "4K"),
        arrayOf("2160p", "4K"),
        arrayOf("1080p", "1080P"),
        arrayOf("720p", "720P"),
        arrayOf("杜比", "杜比"),
        arrayOf("dovi", "杜比"),
        arrayOf("hdr10+", "HDR10+"),
        arrayOf("hdr", "HDR"),
        arrayOf("60fps", "60帧"),
        arrayOf("60帧", "60帧"),
        arrayOf("高码", "高码"),
        arrayOf("国语", "国语"),
        arrayOf("粤语", "粤语"),
        arrayOf("原声", "原声"),
        arrayOf("双语", "双语"),
    )

    @JvmStatic
    fun normalizeSequelNumerals(raw: String?): String {
        if (raw == null) return ""
        return raw.replace("Ⅳ", "4").replace("Ⅲ", "3").replace("Ⅱ", "2").replace("Ⅰ", "1")
    }

    @JvmStatic
    fun cleanWorkTitle(raw: String?): String {
        if (raw == null) return ""
        var s = KinoScraperTextNormalizer.replaceControlWithSpace(normalizeSequelNumerals(raw)).trim()
        s = TITLE_NOISE_TAGS.matcher(s).replaceAll(" ")
        s = BRACKET_YEAR_PATTERN.matcher(s).replaceAll(" ")
        val techTrimmed = KinoScraperTextNormalizer.collapseSpaces(
            KinoScraperTextNormalizer.replaceDotsAndUnderscores(
                TECH_NOISE_PATTERN.matcher(s).replaceAll(" ")
            )
        )
        if (techTrimmed.isNotEmpty()) {
            s = techTrimmed
        }
        // Only strip delimited release years (e.g. "三体 2023" / "三体.2023") while preserving
        // integral year titles such as "请回答1988" or "1923".
        val yearTrimmed = KinoScraperTextNormalizer.collapseSpaces(
            DELIMITED_YEAR_PATTERN.matcher(s).replaceAll(" ")
        )
        if (yearTrimmed.isNotEmpty()) {
            s = yearTrimmed
        }
        s = KinoScraperTextNormalizer.stripEmptyBracketsPadded(s)
        s = KinoScraperTextNormalizer.replaceDotsAndUnderscores(s)
        s = KinoScraperTextNormalizer.collapseSpaces(s)
        if (s.isEmpty()) {
            return KinoScraperTextNormalizer.collapseSpaces(
                KinoScraperTextNormalizer.replaceControlWithSpace(raw)
            )
        }
        return s
    }

    @JvmStatic
    fun normalizeCoreKey(raw: String?): String {
        val cleaned = cleanWorkTitle(raw)
        return COMPACT_CLEAN_PATTERN.matcher(cleaned).replaceAll("").lowercase(Locale.ROOT).trim()
    }

    @JvmStatic
    fun extractEpisodeSizeTag(rawName: String?): String = extractEpisodeSizeTag(rawName, "")

    @JvmStatic
    fun extractEpisodeSizeTag(rawName: String?, epUrl: String?): String =
        KinoSeriesMetadataExtractor.extractEpisodeSizeTag(rawName, epUrl)

    @JvmStatic
    fun extractEpisodeSpecSummary(rawName: String?): String =
        extractEpisodeSpecSummary(rawName, "", "")

    @JvmStatic
    fun extractEpisodeSpecSummary(
        rawName: String?,
        epUrl: String?,
        lineName: String?,
    ): String = KinoSeriesMetadataExtractor.extractEpisodeSpecSummary(
        rawName, epUrl, lineName, looksLikeNoisyResourceLabel(rawName)
    )

    @JvmStatic
    fun detectResolutionTag(text: String?): String =
        KinoSeriesMetadataExtractor.detectResolutionTag(text)

    private fun looksLikeNoisyResourceLabel(rawName: String?): Boolean {
        if (rawName == null) return false
        return rawName.contains("..") ||
            rawName.contains("【") ||
            TECH_NOISE_PATTERN.matcher(rawName).find()
    }

    private fun extractTrailingBalancedLenticular(s: String?): String {
        if (s == null) return ""
        val trimmed = s.trim()
        if (!trimmed.endsWith("】")) return ""
        var depth = 0
        var start = -1
        for (i in trimmed.length - 1 downTo 0) {
            val c = trimmed[i]
            if (c == '】') {
                depth++
            } else if (c == '【') {
                depth--
                if (depth == 0) {
                    start = i
                    break
                }
            }
        }
        if (start <= 0) return ""
        val len = trimmed.length - start
        return if (len in 2..140) trimmed.substring(start) else ""
    }

    /**
     * Strips trailing cloud-drive share folder tags (such as `【后会油漆（4K）(1)】` appended after
     * `.mkv`) and constant line-wide folder suffixes before parsing episode tokens.
     */
    @JvmStatic
    fun stripTrailingNetdiskSuffix(raw: String?, commonTrailingBlock: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        if (!commonTrailingBlock.isNullOrEmpty() &&
            s.endsWith(commonTrailingBlock) &&
            s.length > commonTrailingBlock.length
        ) {
            s = s.substring(0, s.length - commonTrailingBlock.length).trim()
        }
        val balanced = extractTrailingBalancedLenticular(s)
        if (balanced.isNotEmpty() && (balanced.contains("/") || balanced.indexOf('【', 1) > 0)) {
            val without = s.substring(0, s.length - balanced.length).trim()
            if (without.isNotEmpty()) s = without
        }
        s = TRAILING_NETDISK_FOLDER_AFTER_EXT.matcher(s).replaceFirst("$1").trim()
        return s
    }

    private fun detectCommonTrailingFolderBlock(episodes: List<Cms.Episode>?): String {
        if (episodes == null || episodes.size < 2) return ""
        val counts = HashMap<String, Int>()
        var nonEmpty = 0
        for (ep in episodes) {
            val nameTrim = ep?.name?.trim()
            if (nameTrim.isNullOrEmpty()) continue
            nonEmpty++
            var block = extractTrailingBalancedLenticular(nameTrim)
            if (block.isEmpty()) {
                val m = TRAILING_LENTICULAR_BLOCK.matcher(nameTrim)
                if (m.find()) block = m.group().trim()
            }
            if (block.isNotEmpty()) {
                counts[block] = (counts[block] ?: 0) + 1
            }
        }
        if (nonEmpty < 2) return ""
        val threshold = ceil(nonEmpty * 0.60).toInt()
        var best = ""
        var bestCount = 0
        for ((k, v) in counts) {
            if (v >= threshold && v > bestCount) {
                bestCount = v
                best = k
            }
        }
        return best
    }

    private fun stripCopySuffixIfOtherNumberPresent(s: String?): String {
        if (s.isNullOrEmpty()) return ""
        val m = TRAILING_COPY_COUNTER_PATTERN.matcher(s)
        if (!m.find()) return s
        val without = m.replaceFirst("").trim()
        if (without.isEmpty()) return s
        // Only strip trailing "(1)" when there is another episode/date/number token remaining.
        val probe = stripTechNoise(without)
        if (SEASON_EP_RANGE_PATTERN.matcher(without).find() ||
            CN_ARABIC_EP_PATTERN.matcher(without).find() ||
            CN_NUMERAL_EP_PATTERN.matcher(without).find() ||
            EXPLICIT_EP_PATTERN.matcher(probe).find() ||
            ATTACHED_EP_PATTERN.matcher(probe).find() ||
            VARIETY_DATE_CAPTURE_PATTERN.matcher(without).find() ||
            LOOSE_NUMBER_PATTERN.matcher(VARIETY_DATE_PATTERN.matcher(probe).replaceAll(" ")).find()
        ) {
            return without
        }
        return s
    }

    /**
     * Produces a clean, human-readable filename label stripped of size prefixes (`[4.7GB]`),
     * file extensions (`.mkv`), netdisk share folder suffixes (`【...】`), and trailing resolution
     * clutter. Used both for variety/dated fallback and for user raw-name display mode.
     */
    @JvmStatic
    fun cleanReadableEpisodeName(raw: String?, commonTrailingBlock: String?): String {
        if (raw == null) return ""
        var s = stripTrailingNetdiskSuffix(raw, commonTrailingBlock)
        s = LEADING_SIZE_TAG_PATTERN.matcher(s).replaceFirst("")
        s = FILE_EXT_PATTERN.matcher(s).replaceFirst("")
        s = stripCopySuffixIfOtherNumberPresent(s)
        s = TECH_NOISE_PATTERN.matcher(s).replaceAll(" ")
        s = KinoScraperTextNormalizer.normalizeReadableEpisodePunctuation(s)
        return s.ifEmpty { raw.trim() }
    }

    private fun extractDateInfo(core: String?): Array<String>? {
        if (core.isNullOrEmpty()) return null
        val m = VARIETY_DATE_CAPTURE_PATTERN.matcher(core)
        if (!m.find()) return null
        val y = m.group(1) ?: return null
        val mo = m.group(2) ?: return null
        val d = m.group(3) ?: return null
        return arrayOf("$y$mo$d", y, "$mo.$d")
    }

    private fun extractPartTag(core: String?): String {
        if (core.isNullOrEmpty()) return ""
        val m = PART_AFTER_EP_PATTERN.matcher(core)
        return if (m.find()) m.group(1) ?: "" else ""
    }

    private fun extractVariantTag(core: String?): String {
        if (core.isNullOrEmpty()) return ""
        val lower = core.lowercase(Locale.ROOT)
        for (rule in VARIANT_TAG_RULES) {
            if (lower.contains(rule[0])) return rule[1]
        }
        return ""
    }

    private fun hasExplicitPeriodToken(core: String?): Boolean {
        if (core.isNullOrEmpty()) return false
        val a = CN_ARABIC_EP_PATTERN.matcher(core)
        if (a.find() && "期" == a.group(3)) return true
        val n = CN_NUMERAL_EP_PATTERN.matcher(core)
        return n.find() && "期" == n.group(2)
    }

    private fun variantSortRank(variantTag: String?): Int {
        if (variantTag.isNullOrEmpty()) return 0
        return when (variantTag) {
            "完整版", "未删减", "无删减", "加长版", "导剪版" -> 1
            "沉浸版", "纯享版" -> 2
            "加更", "会员版" -> 3
            "抢先版", "超前营业", "超前企划", "超前看" -> 4
            "未播", "衍生", "陪看", "直拍", "Reaction", "精编版" -> 5
            "先导片", "先导", "特别篇", "番外", "特辑" -> 6
            "花絮", "幕后", "彩蛋", "预告" -> 7
            else -> 8
        }
    }

    private fun partSortRank(partTag: String?): Int = when (partTag) {
        "上" -> 1
        "中" -> 2
        "下" -> 3
        else -> 0
    }

    private fun compareScrapedOrder(a: ScrapedEpisode, b: ScrapedEpisode): Int {
        if (a.isSpecial != b.isSpecial) {
            return if (a.isSpecial) 1 else -1
        }
        val sa = if (a.season > 0) a.season else 1
        val sb = if (b.season > 0) b.season else 1
        if (sa != sb) return sa.compareTo(sb)
        val aHas = a.episodeNumber > 0
        val bHas = b.episodeNumber > 0
        if (aHas && bHas) {
            if (a.episodeNumber != b.episodeNumber) {
                return a.episodeNumber.compareTo(b.episodeNumber)
            }
            val va = variantSortRank(a.variantTag)
            val vb = variantSortRank(b.variantTag)
            if (va != vb) return va.compareTo(vb)
            val pa = partSortRank(a.partTag)
            val pb = partSortRank(b.partTag)
            if (pa != pb) return pa.compareTo(pb)
            if (a.dateKey.isNotEmpty() && b.dateKey.isNotEmpty()) {
                val dc = a.dateKey.compareTo(b.dateKey)
                if (dc != 0) return dc
            }
            return 0
        }
        if (aHas != bHas) return if (aHas) -1 else 1
        if (a.dateKey.isNotEmpty() && b.dateKey.isNotEmpty()) {
            val dc = a.dateKey.compareTo(b.dateKey)
            if (dc != 0) return dc
            val va = variantSortRank(a.variantTag)
            val vb = variantSortRank(b.variantTag)
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    @JvmStatic
    fun extractSeasonNumber(text: String?): Int {
        if (text.isNullOrBlank()) return -1
        val norm = normalizeSequelNumerals(stripTrailingNetdiskSuffix(text, ""))
        val se = SEASON_EP_RANGE_PATTERN.matcher(norm)
        if (se.find()) {
            return parsePositiveInt(se.group(1))
        }
        val m = SEASON_ONLY_PATTERN.matcher(norm)
        if (m.find()) {
            if (m.group(1) != null) return parsePositiveInt(m.group(1))
            if (m.group(2) != null) return parseChineseNumeral(m.group(2))
            if (m.group(3) != null) return parsePositiveInt(m.group(3))
            if (m.group(4) != null) return parsePositiveInt(m.group(4))
        }
        return -1
    }

    @JvmStatic
    fun isSpecialEpisode(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val s = stripTrailingNetdiskSuffix(raw, "")
        if (EP_ZERO_PATTERN.matcher(s).find()) return true
        // Variety entries tied to an explicit 期 keep their period identity with a variant tag
        // rather than being stripped to anonymous specials.
        if (hasExplicitPeriodToken(s)) {
            return false
        }
        // If string contains explicit SxxExx with positive episode, treat as regular unless trailer/PV.
        val se = SEASON_EP_RANGE_PATTERN.matcher(s)
        if (se.find()) {
            val sNum = parsePositiveInt(se.group(1))
            val eNum = parsePositiveInt(se.group(2))
            if (sNum == 0 || eNum == 0) return true
        }
        return SPECIAL_KEYWORD_PATTERN.matcher(s).find()
    }

    @JvmStatic
    fun extractSpecialLabel(raw: String?): String {
        if (raw == null) return "特辑"
        val s = stripTrailingNetdiskSuffix(raw, "")
        if (EP_ZERO_PATTERN.matcher(s).find()) return "第0集"
        val code = SPECIAL_CODE_PATTERN.matcher(s)
        if (code.find()) {
            val tag = (code.group(1) ?: "").uppercase(Locale.ROOT)
            val num = code.group(2)
            if (!num.isNullOrEmpty()) {
                val v = parsePositiveInt(num)
                return if (v > 0) tag + (if (v < 10) "0$v" else v.toString()) else tag
            }
            return tag
        }
        val cnSpec = CN_SPECIAL_NUMBERED_PATTERN.matcher(s)
        if (cnSpec.find()) {
            val tok = cnSpec.group(1) ?: ""
            val v = parsePositiveInt(cnSpec.group(2))
            val base = when {
                tok.startsWith("番外") -> "番外"
                tok.startsWith("预告") -> "预告"
                tok.startsWith("先导") -> "先导"
                tok.startsWith("总集") -> "总集篇"
                else -> tok
            }
            if (v > 0) return "$base$v"
        }
        if (s.contains("先导")) return "先导片"
        if (s.contains("预告")) return "预告"
        if (s.contains("花絮")) return "花絮"
        if (s.contains("番外")) return "番外"
        if (s.contains("特别篇")) return "特别篇"
        if (s.contains("特典")) return "特典"
        if (s.contains("总集")) return "总集篇"
        if (s.contains("彩蛋")) return "彩蛋"
        return "特辑"
    }

    /**
     * Strips technical metadata, file extensions, resolution dimensions, years, and season tags so
     * loose number matching never mistakes `H.265`, `60fps`, `1920x1080`, `5.1`, `2026`, or `S02`
     * for an episode number.
     */
    @JvmStatic
    fun stripTechNoise(raw: String?): String {
        if (raw == null) return ""
        var s = TECH_NOISE_PATTERN.matcher(raw).replaceAll(" ")
        s = YEAR_PATTERN.matcher(s).replaceAll(" ")
        s = SEASON_ONLY_PATTERN.matcher(s).replaceAll(" ")
        return s
    }

    /** Single-name episode number extraction (used by HistoryResumeMatcher & single-item callers). */
    @JvmStatic
    fun extractEpisodeNumber(rawName: String?): Int = extractEpisodeNumber(rawName, null)

    @JvmStatic
    fun extractEpisodeNumber(rawName: String?, constantNumbers: Set<Int>?): Int {
        if (rawName == null) return -1
        var trimmed = stripTrailingNetdiskSuffix(rawName, "")
        if (trimmed.isEmpty()) return -1
        trimmed = stripCopySuffixIfOtherNumberPresent(trimmed)
        if (isSpecialEpisode(trimmed)) return -1

        val se = SEASON_EP_RANGE_PATTERN.matcher(trimmed)
        if (se.find()) {
            val ep = parsePositiveInt(se.group(2))
            if (ep > 0) return ep
        }

        val cnAr = CN_ARABIC_EP_PATTERN.matcher(trimmed)
        if (cnAr.find()) {
            val ep = parsePositiveInt(cnAr.group(1))
            if (ep > 0) return ep
        }

        val cnNum = CN_NUMERAL_EP_PATTERN.matcher(trimmed)
        if (cnNum.find()) {
            val ep = parseChineseNumeral(cnNum.group(1))
            if (ep > 0) return ep
        }

        val stripped = stripTechNoise(trimmed)

        val exp = EXPLICIT_EP_PATTERN.matcher(stripped)
        if (exp.find()) {
            val ep = parsePositiveInt(exp.group(1))
            if (ep > 0) return ep
        }

        val att = ATTACHED_EP_PATTERN.matcher(stripped)
        if (att.find()) {
            val ep = parsePositiveInt(att.group(1))
            if (ep > 0) return ep
        }

        val br = BRACKET_EP_PATTERN.matcher(stripped)
        if (br.find()) {
            val digits = br.group(1) ?: br.group(2) ?: br.group(3) ?: br.group(4)
            val ep = parsePositiveInt(digits)
            if (ep in 1..2000) return ep
        }

        // Strip variety date tokens like 20260315 or 2026.10.22 so date digits aren't matched as episodes.
        val noDate = VARIETY_DATE_PATTERN.matcher(stripped).replaceAll(" ")
        val loose = LOOSE_NUMBER_PATTERN.matcher(noDate)
        val nums = ArrayList<Int>()
        while (loose.find()) {
            val v = parsePositiveInt(loose.group(1))
            if (v in 1..2000) {
                nums.add(v)
            }
        }
        if (nums.isEmpty()) return -1
        if (nums.size == 1) {
            val only = nums[0]
            if (constantNumbers != null && constantNumbers.contains(only)) {
                val hasWordChars = KinoScraperTextNormalizer.hasNonNumericWordChars(noDate)
                if (hasWordChars) return -1
            }
            return only
        }
        // Suppress at most ONE (leftmost) occurrence of each franchise/constant number.
        val consumedConstants = HashSet<Int>()
        var found = -1
        for (v in nums) {
            if (constantNumbers != null &&
                constantNumbers.contains(v) &&
                !consumedConstants.contains(v)
            ) {
                consumedConstants.add(v)
                continue
            }
            found = v
        }
        return found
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

        val commonTrailingBlock = detectCommonTrailingFolderBlock(episodes)
        val constantNumbers = computeConstantNumbers(seriesTitle, episodes, commonTrailingBlock)
        var seriesSeason = extractSeasonNumber(lineName)
        if (seriesSeason <= 0) seriesSeason = extractSeasonNumber(seriesTitle)
        val offset = override?.episodeOffset ?: 0
        val preferRawNames = override?.preferRawEpisodeNames == true

        val out = ArrayList<ScrapedEpisode>(episodes.size)
        val distinctSeasons = HashSet<Int>()
        val distinctDateYears = HashSet<String>()
        var regularCount = 0
        var specialCount = 0
        var varietyTokenCount = 0
        var datedCount = 0
        var nonEmptyCount = 0

        for (i in episodes.indices) {
            val ep = episodes[i]
            val raw = ep?.name?.trim() ?: ""
            val rawUrl = ep?.url?.trim() ?: ""
            val specSummary = extractEpisodeSpecSummary(raw, rawUrl, lineName)
            if (raw.isNotEmpty()) nonEmptyCount++
            val core = stripCopySuffixIfOtherNumberPresent(
                stripTrailingNetdiskSuffix(raw, commonTrailingBlock)
            )
            val readableRaw = cleanReadableEpisodeName(raw, commonTrailingBlock)
            val dateInfo = extractDateInfo(core)
            val dateKey = if (dateInfo != null) dateInfo[0] else ""
            val dateYear = if (dateInfo != null) dateInfo[1] else ""
            val dateShort = if (dateInfo != null) dateInfo[2] else ""
            if (dateKey.isNotEmpty()) {
                datedCount++
                distinctDateYears.add(dateYear)
            }
            val partTag = extractPartTag(core)
            val variantTag = extractVariantTag(core)

            val manualEp = override?.episodeNumberOverrides?.get(i)
            if (manualEp != null && manualEp > 0) {
                var season = extractSeasonNumber(core)
                if (season <= 0) season = seriesSeason
                if (season > 0) distinctSeasons.add(season)
                val periodUnit = hasExplicitPeriodToken(core)
                if (periodUnit) varietyTokenCount++
                val officialTitle = lookupOfficialEpTitle(override, manualEp)
                regularCount++
                out.add(
                    ScrapedEpisode(
                        i,
                        raw,
                        season,
                        manualEp,
                        -1,
                        false,
                        "",
                        formatEpisodeBadge(season, manualEp, -1, false, periodUnit, partTag, variantTag),
                        officialTitle,
                        true,
                        periodUnit,
                        partTag,
                        variantTag,
                        dateKey,
                        dateShort,
                        readableRaw,
                        specSummary
                    )
                )
                continue
            }

            if (isSpecialEpisode(core)) {
                specialCount++
                val spLabel = extractSpecialLabel(core)
                out.add(
                    ScrapedEpisode(
                        i,
                        raw,
                        seriesSeason,
                        -1,
                        -1,
                        true,
                        spLabel,
                        spLabel,
                        "",
                        false,
                        false,
                        "",
                        variantTag,
                        dateKey,
                        dateShort,
                        readableRaw,
                        specSummary
                    )
                )
                continue
            }

            var season = extractSeasonNumber(core)
            if (season <= 0) season = seriesSeason
            var epNum = -1
            var endEp = -1
            var periodUnit = false

            val se = SEASON_EP_RANGE_PATTERN.matcher(core)
            if (se.find()) {
                val sFound = parsePositiveInt(se.group(1))
                val eFound = parsePositiveInt(se.group(2))
                val eEnd = if (se.group(3) != null) parsePositiveInt(se.group(3)) else -1
                if (sFound > 0) season = sFound
                if (eFound > 0) epNum = eFound
                if (eEnd > epNum && eEnd - epNum <= 6) endEp = eEnd
            }
            if (epNum <= 0) {
                val cnAr = CN_ARABIC_EP_PATTERN.matcher(core)
                if (cnAr.find()) {
                    epNum = parsePositiveInt(cnAr.group(1))
                    val eEnd = if (cnAr.group(2) != null) parsePositiveInt(cnAr.group(2)) else -1
                    if (eEnd > epNum && eEnd - epNum <= 6) endEp = eEnd
                    periodUnit = "期" == cnAr.group(3)
                }
            }
            if (epNum <= 0) {
                val cnNum = CN_NUMERAL_EP_PATTERN.matcher(core)
                if (cnNum.find()) {
                    epNum = parseChineseNumeral(cnNum.group(1))
                    periodUnit = "期" == cnNum.group(2)
                }
            }
            if (epNum <= 0) {
                epNum = extractEpisodeNumber(core, constantNumbers)
            }

            if (periodUnit) varietyTokenCount++
            if (epNum > 0 && offset != 0) {
                epNum = maxOf(1, epNum + offset)
                if (endEp > 0) endEp = maxOf(epNum, endEp + offset)
            }
            if (season > 0 && epNum > 0) {
                distinctSeasons.add(season)
            }
            if (epNum > 0) {
                regularCount++
            }

            val officialTitle = if (epNum > 0) lookupOfficialEpTitle(override, epNum) else ""
            out.add(
                ScrapedEpisode(
                    i,
                    raw,
                    season,
                    epNum,
                    endEp,
                    false,
                    "",
                    raw,
                    officialTitle,
                    false,
                    periodUnit,
                    partTag,
                    variantTag,
                    dateKey,
                    dateShort,
                    readableRaw,
                    specSummary
                )
            )
        }

        val multiSeason = distinctSeasons.size >= 2
        val multiYearDates = distinctDateYears.size >= 2
        val isVarietyLine = nonEmptyCount > 0 &&
            (varietyTokenCount >= 2 ||
                (varietyTokenCount >= 1 && varietyTokenCount * 2 >= nonEmptyCount) ||
                (datedCount >= 2 && datedCount * 2 >= nonEmptyCount))

        val finalized = ArrayList<ScrapedEpisode>(out.size)
        for (item in out) {
            val usePeriodUnit = item.isVarietyPeriod || (isVarietyLine && item.episodeNumber > 0)
            val fullDateLabel = if (item.dateKey.length == 8) {
                if (multiYearDates) {
                    "${item.dateKey.substring(0, 4)}.${item.dateKey.substring(4, 6)}.${item.dateKey.substring(6, 8)}"
                } else {
                    item.dateLabel
                }
            } else {
                item.dateLabel
            }
            val cleanLabel = when {
                preferRawNames && !item.manualOverride ->
                    item.cleanedRawLabel.ifEmpty { item.rawName }
                item.isSpecial ->
                    if (fullDateLabel.isNotEmpty() && item.specialLabel.isNotEmpty()) {
                        "$fullDateLabel·${item.specialLabel}"
                    } else {
                        item.specialLabel
                    }
                item.episodeNumber > 0 ->
                    formatEpisodeBadge(
                        item.season,
                        item.episodeNumber,
                        item.endEpisodeNumber,
                        multiSeason,
                        usePeriodUnit,
                        item.partTag,
                        item.variantTag
                    )
                fullDateLabel.isNotEmpty() ->
                    formatDatedFallbackLabel(fullDateLabel, item.variantTag, item.cleanedRawLabel)
                else ->
                    synthesizeUnnumberedResourceLabel(
                        item.rawName, item.cleanedRawLabel, commonTrailingBlock
                    )
            }
            finalized.add(
                ScrapedEpisode(
                    item.sourceIndex,
                    item.rawName,
                    item.season,
                    item.episodeNumber,
                    item.endEpisodeNumber,
                    item.isSpecial,
                    item.specialLabel,
                    cleanLabel,
                    item.episodeTitle,
                    item.manualOverride,
                    usePeriodUnit,
                    item.partTag,
                    item.variantTag,
                    item.dateKey,
                    fullDateLabel,
                    item.cleanedRawLabel,
                    item.specSummary
                )
            )
        }

        disambiguateDuplicateLabels(finalized, seriesTitle)
        val scrambled = detectScrambledOrder(finalized)
        return ScrapedLine(
            finalized,
            scrambled,
            multiSeason,
            regularCount,
            specialCount,
            isVarietyLine,
            preferRawNames
        )
    }

    private fun formatDatedFallbackLabel(
        dateLabel: String,
        variantTag: String,
        cleanedRaw: String?,
    ): String {
        if (variantTag.isNotEmpty()) {
            return "$dateLabel·$variantTag"
        }
        var rest = if (cleanedRaw == null) {
            ""
        } else {
            VARIETY_DATE_PATTERN.matcher(cleanedRaw).replaceAll(" ").trim()
        }
        rest = RX_EDGE_DELIMS.matcher(rest).replaceAll("").trim()
        if (rest.isNotEmpty() && rest.length <= 10) {
            return "$dateLabel·$rest"
        }
        return "${dateLabel}期"
    }

    private fun synthesizeUnnumberedResourceLabel(
        rawName: String?,
        cleanedRaw: String?,
        commonTrailingBlock: String?,
    ): String {
        val safeRaw = rawName?.trim() ?: ""
        val candidate = cleanedRaw?.trim() ?: ""
        val noisy = looksLikeNoisyResourceLabel(safeRaw) ||
            SHORT_ASCII_RELEASE_TOKEN_PATTERN.matcher(candidate).find() ||
            RELEASE_GROUP_SUFFIX_PATTERN.matcher(candidate).find()
        if (!noisy &&
            candidate.isNotEmpty() &&
            !BARE_YEAR_OR_PUNCT_PATTERN.matcher(candidate).matches()
        ) {
            return candidate
        }
        val core = stripTrailingNetdiskSuffix(safeRaw, commonTrailingBlock)
        val qualifierProbe = "$core $candidate".lowercase(Locale.ROOT)
        val quals = ArrayList<String>(2)
        if (qualifierProbe.contains("imax")) quals.add("IMAX版")
        when {
            qualifierProbe.contains("未删减") || qualifierProbe.contains("uncut") ->
                quals.add("未删减版")
            qualifierProbe.contains("无删减") || qualifierProbe.contains("unrated") ->
                quals.add("无删减版")
            qualifierProbe.contains("导剪") || qualifierProbe.contains("director") ->
                quals.add("导剪版")
            qualifierProbe.contains("加长") || qualifierProbe.contains("extended") ->
                quals.add("加长版")
            qualifierProbe.contains("fixed") ||
                qualifierProbe.contains("修正") ||
                qualifierProbe.contains("修复") ->
                quals.add("修正版")
            qualifierProbe.contains("重映") ->
                quals.add("重映版")
        }
        when {
            qualifierProbe.contains("国粤") -> quals.add("国粤")
            qualifierProbe.contains("粤语") || qualifierProbe.contains("粤配") -> quals.add("粤语")
            qualifierProbe.contains("国语") || qualifierProbe.contains("国配") -> quals.add("国语")
        }
        if (quals.isNotEmpty()) {
            val sb = StringBuilder("正片")
            for (i in 0 until minOf(quals.size, 2)) {
                sb.append(" · ").append(quals[i])
            }
            return sb.toString()
        }
        var strippedSkeleton = DELIMITED_YEAR_PATTERN
            .matcher(RELEASE_GROUP_SUFFIX_PATTERN.matcher(candidate).replaceAll(" "))
            .replaceAll(" ")
        var prev: String
        do {
            prev = strippedSkeleton
            strippedSkeleton =
                SHORT_ASCII_RELEASE_TOKEN_PATTERN.matcher(strippedSkeleton).replaceAll(" ")
        } while (strippedSkeleton != prev)
        strippedSkeleton = KinoScraperTextNormalizer.normalizeSkeletonPunctuation(strippedSkeleton)
        if (strippedSkeleton.isEmpty() ||
            BARE_YEAR_OR_PUNCT_PATTERN.matcher(strippedSkeleton).matches()
        ) {
            return "正片"
        }
        return strippedSkeleton
    }

    /**
     * Guarantees no two episodes in the same line render indistinguishable duplicate scraped labels.
     */
    private fun disambiguateDuplicateLabels(
        list: MutableList<ScrapedEpisode>,
        seriesTitle: String?,
    ) {
        if (list.size < 2) return
        val byLabel = LinkedHashMap<String, MutableList<Int>>()
        for (i in list.indices) {
            val lbl = list[i].cleanDisplayLabel
            if (lbl.isEmpty()) continue
            byLabel.getOrPut(lbl) { ArrayList() }.add(i)
        }

        val cleanSeries = cleanWorkTitle(seriesTitle)
        for (indices in byLabel.values) {
            if (indices.size < 2) continue

            // Step 0: If every item already has a distinct specSummary, keep clean titlePart.
            val cardKeys = HashSet<String>()
            var allCardKeysDistinct = true
            for (idx in indices) {
                val ep = list[idx]
                if (ep.specSummary.isEmpty() ||
                    !cardKeys.add("${ep.cleanDisplayLabel}|${ep.specSummary}")
                ) {
                    allCardKeysDistinct = false
                    break
                }
            }
            if (allCardKeysDistinct) continue

            // Step 1: Try disambiguating by air date (e.g. "10.22" vs "10.23")
            val dates = HashSet<String>()
            var allHaveDates = true
            for (idx in indices) {
                val d = list[idx].dateLabel
                if (d.isEmpty()) allHaveDates = false else dates.add(d)
            }
            if (allHaveDates && dates.size > 1) {
                for (idx in indices) {
                    val ep = list[idx]
                    list[idx] = ep.withCleanDisplayLabel("${ep.cleanDisplayLabel} (${ep.dateLabel})")
                }
                if (allDistinctLabels(list, indices)) continue
            }

            // Step 2: Try disambiguating by spec/language tag (4K vs 1080P, 国语 vs 粤语, etc.)
            val specTags = HashMap<Int, String>()
            val uniqueSpecs = HashSet<String>()
            for (idx in indices) {
                val tag = extractSpecDisambigTag(list[idx].rawName)
                specTags[idx] = tag
                if (tag.isNotEmpty()) uniqueSpecs.add(tag)
            }
            if (uniqueSpecs.size >= 2) {
                for (idx in indices) {
                    val tag = specTags[idx]
                    if (!tag.isNullOrEmpty()) {
                        val ep = list[idx]
                        list[idx] = ep.withCleanDisplayLabel("${ep.cleanDisplayLabel}·$tag")
                    }
                }
                if (allDistinctLabels(list, indices)) continue
            }

            // Step 3: Fall back to cleaned readable raw name if non-noisy, else clean indexed cuts
            for (k in indices.indices) {
                val idx = indices[k]
                val ep = list[idx]
                if (ep.manualOverride) continue
                var readable = ep.cleanedRawLabel.ifEmpty { ep.rawName }
                if (cleanSeries.isNotEmpty() &&
                    readable.length > cleanSeries.length + 1 &&
                    readable.startsWith(cleanSeries)
                ) {
                    val trimmed = KinoScraperTextNormalizer.stripLeadingSeparators(
                        readable.substring(cleanSeries.length)
                    )
                    if (trimmed.isNotEmpty()) readable = trimmed
                }
                val usableReadable = readable.isNotEmpty() &&
                    !looksLikeNoisyResourceLabel(ep.rawName) &&
                    !BARE_YEAR_OR_PUNCT_PATTERN.matcher(readable).matches()
                if (!usableReadable) {
                    val numStr = if (k + 1 < 10) "0${k + 1}" else "${k + 1}"
                    val baseTitle = ep.cleanDisplayLabel.ifEmpty { "片源" }
                    list[idx] = ep.withCleanDisplayLabel("$baseTitle $numStr")
                } else {
                    list[idx] = ep.withCleanDisplayLabel(readable)
                }
            }
        }
    }

    private fun allDistinctLabels(list: List<ScrapedEpisode>, indices: List<Int>): Boolean {
        val seen = HashSet<String>()
        for (idx in indices) {
            if (!seen.add(list[idx].cleanDisplayLabel)) return false
        }
        return true
    }

    private fun extractSpecDisambigTag(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val lower = raw.lowercase(Locale.ROOT)
        for (rule in SPEC_DISAMBIG_RULES) {
            if (lower.contains(rule[0])) return rule[1]
        }
        return ""
    }

    private fun detectScrambledOrder(list: List<ScrapedEpisode>): Boolean {
        if (list.size < 2) return false
        val seenIdentities = HashSet<String>()
        var regularTotal = 0
        var ambiguousDuplicates = 0
        for (ep in list) {
            if (ep.isSpecial || ep.episodeNumber <= 0) continue
            regularTotal++
            val identity = "${if (ep.season > 0) ep.season else 1}:${ep.episodeNumber}:${ep.partTag}:${ep.variantTag}:${ep.dateKey}"
            if (!seenIdentities.add(identity)) {
                ambiguousDuplicates++
            }
        }
        // If >= 40% of numbered entries collide with identical identity, do NOT auto-reorder.
        if (regularTotal >= 2 && ambiguousDuplicates * 5 >= regularTotal * 2) {
            return false
        }

        var prevRegular: ScrapedEpisode? = null
        var numbered = 0
        var seenRegular = false
        var leadingSpecial = false
        for (ep in list) {
            if (ep.isSpecial) {
                if (!seenRegular) leadingSpecial = true
                continue
            }
            if (ep.episodeNumber <= 0 && ep.dateKey.isEmpty()) continue
            seenRegular = true
            if (ep.episodeNumber > 0) numbered++
            if (prevRegular != null && compareScrapedOrder(ep, prevRegular) < 0) {
                return true
            }
            prevRegular = ep
        }
        return leadingSpecial && numbered >= 2
    }

    private fun computeConstantNumbers(
        seriesTitle: String?,
        episodes: List<Cms.Episode>,
        commonTrailingBlock: String,
    ): Set<Int> {
        val constants = HashSet<Int>()
        if (!seriesTitle.isNullOrBlank()) {
            val titleNoNoise = stripTechNoise(normalizeSequelNumerals(seriesTitle))
            val tm = LOOSE_NUMBER_PATTERN.matcher(titleNoNoise)
            while (tm.find()) {
                val v = parsePositiveInt(tm.group(1))
                if (v in 1..99) constants.add(v)
            }
        }
        if (episodes.size < 3) return constants
        val docFreq = HashMap<Int, Int>()
        var nonEmpty = 0
        for (ep in episodes) {
            val epName = ep?.name
            if (epName.isNullOrBlank()) continue
            nonEmpty++
            val core = stripCopySuffixIfOtherNumberPresent(
                stripTrailingNetdiskSuffix(epName, commonTrailingBlock)
            )
            val cleaned = VARIETY_DATE_PATTERN
                .matcher(TITLE_NOISE_TAGS.matcher(stripTechNoise(core)).replaceAll(" "))
                .replaceAll(" ")
            val m = LOOSE_NUMBER_PATTERN.matcher(cleaned)
            val seenInEp = HashSet<Int>()
            var tokenCount = 0
            while (m.find()) {
                val v = parsePositiveInt(m.group(1))
                if (v in 1..2000) {
                    seenInEp.add(v)
                    tokenCount++
                }
            }
            if (tokenCount >= 2) {
                for (v in seenInEp) {
                    docFreq[v] = (docFreq[v] ?: 0) + 1
                }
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

    private fun lookupOfficialEpTitle(
        override: SeriesScrapeStore.OverrideRecord?,
        epNum: Int,
    ): String {
        if (override?.officialEpisodeTitles == null || epNum <= 0) return ""
        return override.officialEpisodeTitles[epNum]?.trim() ?: ""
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
        val pEp = if (epNum < 10) "0$epNum" else epNum.toString()
        val unit = if (isVarietyPeriod) "期" else "集"
        var base = if (showSeason && season > 0) {
            val pS = if (season < 10) "0$season" else season.toString()
            if (endEp > epNum) {
                val pEnd = if (endEp < 10) "0$endEp" else endEp.toString()
                "S${pS}E$pEp-E$pEnd"
            } else {
                "S${pS}E$pEp"
            }
        } else if (endEp > epNum) {
            val pEnd = if (endEp < 10) "0$endEp" else endEp.toString()
            "第$pEp-$pEnd$unit"
        } else {
            "第$pEp$unit"
        }
        if (!partTag.isNullOrEmpty()) {
            base += partTag
        }
        if (!variantTag.isNullOrEmpty()) {
            base = "$base·$variantTag"
        }
        return base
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
        var base = scraped.rawName
        var scrapedFormatted = false
        if (scraped.manualOverride || scraped.episodeTitle.isNotEmpty()) {
            base = scraped.displayText()
            scrapedFormatted = true
        } else if (scraped.isSpecial) {
            base = if (scraped.rawName.length > 14) {
                scraped.cleanDisplayLabel.ifEmpty { scraped.specialLabel }
            } else {
                scraped.rawName
            }
            scrapedFormatted = base != scraped.rawName
        } else if (scraped.episodeNumber > 0 || scraped.dateLabel.isNotEmpty()) {
            val noisyFilename = scraped.rawName.length > 14 ||
                scraped.rawName.contains(".") ||
                scraped.rawName.contains("【") ||
                TECH_NOISE_PATTERN.matcher(scraped.rawName).find()
            if (noisyFilename || hasOverrideOrScrambled) {
                base = scraped.cleanDisplayLabel
                scrapedFormatted = true
            }
        } else if (scraped.cleanDisplayLabel.isNotEmpty() &&
            (scraped.rawName.length > 18 ||
                scraped.rawName.contains("【") ||
                scraped.rawName.contains("..") ||
                TECH_NOISE_PATTERN.matcher(scraped.rawName).find() ||
                scraped.specSummary.isNotEmpty())
        ) {
            base = scraped.cleanDisplayLabel
            scrapedFormatted = true
        }
        var specPart = ""
        if (scrapedFormatted && scraped.specSummary.isNotEmpty()) {
            val lowerBase = base.lowercase(Locale.ROOT)
            val specSb = StringBuilder()
            for (token in RX_MIDDOT_SEP.split(scraped.specSummary)) {
                val trimmed = token.trim()
                if (trimmed.isNotEmpty() && !lowerBase.contains(trimmed.lowercase(Locale.ROOT))) {
                    if (specSb.isNotEmpty()) specSb.append(" · ")
                    specSb.append(trimmed)
                }
            }
            specPart = specSb.toString()
        }
        val titlePart = if (isBookmarked) "● $base" else base
        return arrayOf(titlePart, specPart)
    }

    @JvmStatic
    fun resolveDanmuEpisodeNumber(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
        override: SeriesScrapeStore.OverrideRecord?,
    ): Int {
        if (episodes.isNullOrEmpty()) return 0
        val safeIdx = activeIndex.coerceIn(0, episodes.size - 1)
        val active = episodes[safeIdx]
        val rawName = active?.name?.trim() ?: ""

        // Single-item movie detection
        if (episodes.size == 1 &&
            (override == null ||
                (override.episodeOffset == 0 &&
                    (override.episodeNumberOverrides == null ||
                        override.episodeNumberOverrides.isEmpty()))) &&
            HistoryResumeMatcher.looksLikeMovieEpisode(rawName) &&
            extractEpisodeNumber(rawName) <= 0
        ) {
            return 0
        }

        val scraped = scrapeLine(seriesTitle, episodes, override)
        val item = scraped.atSourceIndex(safeIdx)
        if (item != null && !item.isSpecial && item.episodeNumber > 0) {
            return item.episodeNumber
        }
        if (item != null && item.isSpecial) {
            return 0
        }
        // Fallback: count non-special episodes up to safeIdx
        var regularRank = 0
        for (i in 0..safeIdx) {
            val cand = scraped.atSourceIndex(i)
            if (cand != null && !cand.isSpecial) regularRank++
        }
        val offset = override?.episodeOffset ?: 0
        return maxOf(1, maxOf(1, regularRank) + offset)
    }

    @JvmStatic
    fun resolveDanmuSeasonNumber(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
        override: SeriesScrapeStore.OverrideRecord?,
    ): Int {
        if (!episodes.isNullOrEmpty()) {
            val safeIdx = activeIndex.coerceIn(0, episodes.size - 1)
            val scraped = scrapeLine(seriesTitle, episodes, override)
            val item = scraped.atSourceIndex(safeIdx)
            if (item != null && item.season > 0) return item.season
        }
        val effectiveTitle = if (override != null && override.matchedTitle.isNotEmpty()) {
            override.matchedTitle
        } else {
            seriesTitle
        }
        return extractSeasonNumber(effectiveTitle)
    }

    @JvmStatic
    fun isSingleMovieLine(
        seriesTitle: String?,
        episodes: List<Cms.Episode>?,
        activeIndex: Int,
    ): Boolean {
        if (episodes == null || episodes.size != 1) return false
        val ep = episodes[activeIndex.coerceIn(0, episodes.size - 1)]
        val name = ep?.name?.trim() ?: ""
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
        seriesTitle, targetLine, override, fromLine, fromEpisode, override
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
        if (targetLine == null || targetLine.episodes.isNullOrEmpty()) return null
        val targetEpisodes = targetLine.episodes
        if (fromEpisode != null && fromEpisode.name != null) {
            for (cand in targetEpisodes) {
                if (cand != null && fromEpisode.name.equals(cand.name, ignoreCase = true)) {
                    return cand
                }
            }
            val cleanFrom = KinoScraperTextNormalizer.stripAllSpaces(
                cleanReadableEpisodeName(fromEpisode.name, "")
            ).lowercase(Locale.ROOT)
            if (cleanFrom.isNotEmpty()) {
                for (cand in targetEpisodes) {
                    if (cand?.name == null) continue
                    val cleanCand = KinoScraperTextNormalizer.stripAllSpaces(
                        cleanReadableEpisodeName(cand.name, "")
                    ).lowercase(Locale.ROOT)
                    if (cleanFrom == cleanCand) {
                        return cand
                    }
                }
            }
        }
        val fromIdx = if (fromLine?.episodes != null && fromEpisode != null) {
            fromLine.episodes.indexOf(fromEpisode)
        } else {
            -1
        }
        var fromScraped: ScrapedLine? = null
        var src: ScrapedEpisode? = null
        if (fromLine != null && fromIdx >= 0) {
            fromScraped = scrapeLine(
                seriesTitle,
                fromLine.name ?: "",
                fromLine.episodes,
                fromOverride
            )
            src = fromScraped.atSourceIndex(fromIdx)
        } else if (fromEpisode != null) {
            fromScraped = scrapeLine(
                seriesTitle,
                fromLine?.name ?: "",
                listOf(fromEpisode),
                fromOverride
            )
            src = fromScraped.atSourceIndex(0)
        }
        val targetScraped = scrapeLine(
            seriesTitle,
            targetLine.name ?: "",
            targetEpisodes,
            targetOverride
        )
        if (src != null) {
            if (src.isSpecial) {
                var exactSpecial: Cms.Episode? = null
                var labelSpecial: Cms.Episode? = null
                val srcSpec = src.specialLabel.trim()
                val srcClean = src.cleanedRawLabel.trim()
                for (cand in targetScraped.episodes) {
                    if (!cand.isSpecial) continue
                    val candSpec = cand.specialLabel.trim()
                    val candClean = cand.cleanedRawLabel.trim()
                    if (srcSpec.isNotEmpty() &&
                        srcSpec.equals(candSpec, ignoreCase = true) &&
                        (src.episodeNumber <= 0 ||
                            cand.episodeNumber <= 0 ||
                            src.episodeNumber == cand.episodeNumber)
                    ) {
                        exactSpecial = targetEpisodes[cand.sourceIndex]
                        break
                    }
                    if (srcClean.isNotEmpty() &&
                        srcClean.equals(candClean, ignoreCase = true) &&
                        labelSpecial == null
                    ) {
                        labelSpecial = targetEpisodes[cand.sourceIndex]
                    }
                }
                if (exactSpecial != null) return exactSpecial
                if (labelSpecial != null) return labelSpecial
            } else if (src.dateKey.isNotEmpty()) {
                var exactDate: Cms.Episode? = null
                var fallbackDate: Cms.Episode? = null
                for (cand in targetScraped.episodes) {
                    if (cand.isSpecial || src.dateKey != cand.dateKey) continue
                    if (src.partTag == cand.partTag && src.variantTag == cand.variantTag) {
                        exactDate = targetEpisodes[cand.sourceIndex]
                        break
                    }
                    if (fallbackDate == null) {
                        fallbackDate = targetEpisodes[cand.sourceIndex]
                    }
                }
                if (exactDate != null) return exactDate
                if (fallbackDate != null) return fallbackDate
            } else if (src.episodeNumber > 0) {
                var seasonEpMatch: Cms.Episode? = null
                var fallbackEpMatch: Cms.Episode? = null
                for (cand in targetScraped.episodes) {
                    if (cand.isSpecial || cand.episodeNumber != src.episodeNumber) continue
                    val seasonOk = src.season <= 0 || cand.season <= 0 || src.season == cand.season
                    val variantAndPartExact =
                        src.partTag == cand.partTag && src.variantTag == cand.variantTag
                    if (seasonOk && variantAndPartExact) {
                        return targetEpisodes[cand.sourceIndex]
                    }
                    if (seasonOk && seasonEpMatch == null) {
                        seasonEpMatch = targetEpisodes[cand.sourceIndex]
                    }
                    if (fallbackEpMatch == null) {
                        fallbackEpMatch = targetEpisodes[cand.sourceIndex]
                    }
                }
                if (seasonEpMatch != null) return seasonEpMatch
                if (fallbackEpMatch != null) return fallbackEpMatch
            }
        }
        if (fromIdx in targetEpisodes.indices) {
            val flip = fromScraped != null &&
                fromLine?.episodes != null &&
                fromLine.episodes.size == targetEpisodes.size &&
                fromScraped.sourceOrderScrambled != targetScraped.sourceOrderScrambled
            val targetIdx = if (flip) targetEpisodes.size - 1 - fromIdx else fromIdx
            if (targetIdx in targetEpisodes.indices) {
                return targetEpisodes[targetIdx]
            }
        }
        return targetEpisodes[0]
    }

    @JvmStatic
    fun cleanLineDisplayName(rawLineName: String?): String {
        if (rawLineName == null) return ""
        var s = rawLineName.trim()
        if (s.isEmpty()) return ""
        s = KinoScraperTextNormalizer.cleanShareLineDecorators(s)
        return s.ifEmpty { rawLineName.trim() }
    }

    @JvmStatic
    fun detectSourceDeliveryTag(site: Cms.Site?, line: Cms.Line?, video: Cms.Video?): String {
        if ((site != null && site.isNetdiskSite()) ||
            PlaybackController.looksLikeNetdiskLine(site, line, "")
        ) {
            return "网盘"
        }
        if (site != null) {
            val api = site.api ?: ""
            if (api.startsWith(com.pilipala.emby.EmbyLibrary.PREFIX)) return "Emby"
            if (api.startsWith(AlistEngine.PREFIX)) return "AList"
            if (site.supported() || HttpT4Engine.eligible(site)) return "直连"
        }
        if (video?.lines != null) {
            for (l in video.lines) {
                if (l != null && PlaybackController.looksLikeNetdiskLine(site, l, "")) {
                    return "网盘"
                }
            }
        }
        return if (site != null) "直连" else ""
    }

    @JvmStatic
    fun extractLineAndSourceQualityTag(
        siteName: String?,
        remarks: String?,
        line: Cms.Line?,
    ): String {
        val probe = StringBuilder()
        if (line != null) {
            if (line.name != null) probe.append(' ').append(line.name)
            if (!line.episodes.isNullOrEmpty() && line.episodes[0] != null) {
                val ep = line.episodes[0]
                if (ep.name != null) probe.append(' ').append(ep.name)
                if (ep.url != null) probe.append(' ').append(ep.url)
            }
        }
        if (remarks != null) probe.append(' ').append(remarks)
        if (siteName != null) probe.append(' ').append(siteName)
        val text = probe.toString()
        val res = detectResolutionTag(text)
        if (res.isNotEmpty()) return res
        val lower = text.lowercase(Locale.ROOT)
        if (lower.contains("原画") || lower.contains("remux") || lower.contains("蓝光")) {
            return "原画"
        }
        if (lower.contains("杜比") || lower.contains("dolby")) {
            return "杜比"
        }
        if (lower.contains("hdr")) {
            return "HDR"
        }
        return ""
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
        if (first != null &&
            last != null &&
            !first.isSpecial &&
            !last.isSpecial &&
            first.episodeNumber > 0 &&
            last.episodeNumber > 0
        ) {
            if (scraped.multiSeason && first.season > 0 && last.season > 0) {
                return "S${first.season}E${first.episodeNumber}–S${last.season}E${last.episodeNumber}"
            }
            if (scraped.isVarietyLine) {
                return "第${first.episodeNumber}–${last.episodeNumber}期"
            }
            return "${first.episodeNumber}–${last.episodeNumber}"
        }
        return "${start + 1}–$safeEnd"
    }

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
        targetTitle,
        targetYear,
        targetIsSeries,
        targetEpisodeCount,
        candTitle,
        candYear,
        candKind,
        candEpisodeCount,
        candPosterUrl,
        candRating,
    )

    /** Strips cloud-drive share noise from title/episode names to build a clean danmaku query. */
    @JvmStatic
    fun cleanNetdiskDanmuQuery(rawTitle: String?, episodeName: String?): String {
        var candidate = cleanWorkTitle(rawTitle)
        candidate = stripCloudDriveWords(candidate)
        if ((candidate.isEmpty() || candidate.length <= 1) && episodeName != null) {
            var epBase = stripTrailingNetdiskSuffix(episodeName, "")
            epBase = FILE_EXT_PATTERN.matcher(epBase).replaceAll(" ")
            epBase = RX_EP_TAIL_MARKER.matcher(epBase).replaceAll(" ")
            val cleanedEp = stripCloudDriveWords(cleanWorkTitle(epBase))
            if (cleanedEp.isNotEmpty()) candidate = cleanedEp
        }
        return KinoScraperTextNormalizer.collapseSpaces(candidate)
    }

    @JvmStatic
    fun stripCloudDriveWords(text: String?): String =
        KinoScraperTextNormalizer.stripCloudDriveWords(text)

    class ParsedScrapeQuery(
        baseTitle: String?,
        seasonNumber: Int,
        year: String?,
        altTitle: String?,
        embeddedTmdbId: String?,
        embeddedImdbId: String?,
    ) {
        @JvmField val baseTitle: String = baseTitle?.trim() ?: ""
        @JvmField val seasonNumber: Int = maxOf(0, seasonNumber)
        @JvmField val year: String = year?.trim() ?: ""
        @JvmField val altTitle: String = altTitle?.trim() ?: ""
        @JvmField val embeddedTmdbId: String = embeddedTmdbId?.trim() ?: ""
        @JvmField val embeddedImdbId: String = embeddedImdbId?.trim() ?: ""

        constructor(baseTitle: String?, seasonNumber: Int, year: String?) :
            this(baseTitle, seasonNumber, year, "", "", "")

        fun toChineseSeasonTitle(): String {
            if (baseTitle.isEmpty() || seasonNumber <= 0) return baseTitle
            return "$baseTitle 第${toChineseNumeral(seasonNumber)}季"
        }

        fun toArabicSeasonTitle(): String {
            if (baseTitle.isEmpty() || seasonNumber <= 0) return baseTitle
            return "$baseTitle 第${seasonNumber}季"
        }
    }

    @JvmStatic
    fun toChineseNumeral(n: Int): String = TvSeriesQueryParser.toChineseNumeral(n)

    @JvmStatic
    fun toSimplifiedCjk(raw: String?): String = TvSeriesQueryParser.toSimplifiedCjk(raw)

    @JvmStatic
    fun extractEmbeddedTmdbId(raw: String?): String =
        TvSeriesQueryParser.extractEmbeddedTmdbId(raw)

    @JvmStatic
    fun extractEmbeddedImdbId(raw: String?): String =
        TvSeriesQueryParser.extractEmbeddedImdbId(raw)

    @JvmStatic
    fun truncateAtTechnicalBoundary(raw: String?): String =
        TvSeriesQueryParser.truncateAtTechnicalBoundary(raw)

    @JvmStatic
    fun splitBilingualTitle(raw: String?): Array<String> =
        TvSeriesQueryParser.splitBilingualTitle(raw)

    @JvmStatic
    fun parseScrapeQuery(raw: String?): ParsedScrapeQuery =
        TvSeriesQueryParser.parseScrapeQuery(raw)

    @JvmStatic
    fun inferVideoSeasonNumber(video: Cms.Video?): Int =
        TvSeriesQueryParser.inferVideoSeasonNumber(video)

    @JvmStatic
    fun isSameWorkSeasonMatch(
        targetBaseTitle: String?,
        targetSeason: Int,
        candTitle: String?,
    ): Boolean = TvSeriesQueryParser.isSameWorkSeasonMatch(targetBaseTitle, targetSeason, candTitle)
}
