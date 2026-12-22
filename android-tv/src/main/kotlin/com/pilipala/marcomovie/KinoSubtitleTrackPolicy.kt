// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale
import java.util.regex.Pattern

/**
 * Subtitle & audio track label normalization, language bucket detection, commentary/forced/SDH
 * classification, and audio tie-breaking policy extracted from [SubtitlePreferenceStore].
 */
internal object KinoSubtitleTrackPolicy {

    private val EPISODE_TOKEN_PATTERN: Pattern =
        Pattern.compile("(?i)(?:s\\d{1,2}e\\d{1,4}|ep?\\d{1,4}|第\\s*\\d{1,4}\\s*[集话期]|\\b\\d{2,4}\\b)")
    private val SPACE_COLLAPSE_PATTERN: Pattern = Pattern.compile("[\\s._-]+")

    @JvmStatic
    fun cleanLabel(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        if (s.startsWith("✓")) {
            s = s.substring(1).trim()
        }
        return s
    }

    @JvmStatic
    fun normalizeTemplate(rawLabel: String?): String {
        var s = cleanLabel(rawLabel).lowercase(Locale.ROOT)
        if (s.isEmpty()) return ""
        s = EPISODE_TOKEN_PATTERN.matcher(s).replaceAll(" ")
        s = SPACE_COLLAPSE_PATTERN.matcher(s).replaceAll(" ").trim()
        return s
    }

    @JvmStatic
    fun detectLangBucket(rawLabel: String?): String {
        val s = cleanLabel(rawLabel).lowercase(Locale.ROOT)
        if (s.isEmpty()) return ""
        if (s.contains("粤语") ||
            s.contains("粵語") ||
            s.contains("粤") ||
            s.contains("粵") ||
            s.contains("cantonese") ||
            hasWord(s, "yue")
        ) {
            return "zh-yue"
        }
        val hasBilingual =
            s.contains("双语") ||
                s.contains("雙語") ||
                s.contains("中外") ||
                s.contains("中英") ||
                s.contains("英中") ||
                s.contains("简英") ||
                s.contains("英简") ||
                s.contains("繁英") ||
                s.contains("英繁") ||
                s.contains("简日") ||
                s.contains("日中") ||
                s.contains("中日") ||
                s.contains("简韩") ||
                s.contains("中韩") ||
                s.contains("韩中") ||
                s.contains("简法") ||
                s.contains("中法") ||
                s.contains("双字") ||
                s.contains("雙字") ||
                s.contains("bilingual") ||
                s.contains("chs&eng") ||
                s.contains("chs+eng") ||
                s.contains("chs.eng") ||
                s.contains("chs_eng") ||
                s.contains("chs/eng") ||
                s.contains("chs\\eng") ||
                s.contains("chs-eng") ||
                s.contains("chs eng") ||
                s.contains("cht&eng") ||
                s.contains("cht+eng") ||
                s.contains("cht.eng") ||
                s.contains("cht_eng") ||
                s.contains("cht/eng") ||
                s.contains("cht\\eng") ||
                s.contains("cht-eng") ||
                s.contains("cht eng") ||
                s.contains("sc+en") ||
                s.contains("sc&en") ||
                s.contains("sc_en") ||
                s.contains("sc.en") ||
                s.contains("sc/en") ||
                s.contains("sc\\en") ||
                s.contains("sc-en") ||
                s.contains("tc+en") ||
                s.contains("tc&en") ||
                s.contains("tc_en") ||
                s.contains("tc.en") ||
                s.contains("tc/en") ||
                s.contains("tc\\en") ||
                s.contains("tc-en") ||
                s.contains("zh+en") ||
                s.contains("zh_en") ||
                s.contains("zh.en") ||
                s.contains("zh/en") ||
                s.contains("zh\\en") ||
                s.contains("chi+eng") ||
                s.contains("chi/eng") ||
                s.contains("chi\\eng") ||
                s.contains("简繁双语") ||
                s.contains("简繁") ||
                s.contains("chs_cht") ||
                s.contains("chs&cht") ||
                s.contains("特效双语") ||
                s.contains("繁日") ||
                s.contains("中德") ||
                s.contains("中俄") ||
                s.contains("中西")
        val hasSimp =
            s.contains("简") ||
                s.contains("簡") ||
                s.contains("simplified") ||
                s.contains("zh-cn") ||
                s.contains("zh_cn") ||
                s.contains("zh-hans") ||
                s.contains("hans") ||
                s.contains("zh-sg") ||
                s.contains("zh_sg") ||
                s.contains("大陆") ||
                s.contains("官简") ||
                s.contains("国配") ||
                s.contains("chi-hans") ||
                s.contains("zho-cn") ||
                hasWord(s, "chs") ||
                hasWord(s, "sc") ||
                hasWord(s, "gb") ||
                hasWord(s, "gbk") ||
                hasWord(s, "gb2312")
        val hasTrad =
            s.contains("繁") ||
                s.contains("traditional") ||
                s.contains("zh-tw") ||
                s.contains("zh_tw") ||
                s.contains("zh-hk") ||
                s.contains("zh-hant") ||
                s.contains("hant") ||
                s.contains("zh_hk") ||
                s.contains("zh-mo") ||
                s.contains("zh_mo") ||
                s.contains("港版") ||
                s.contains("台版") ||
                s.contains("港繁") ||
                s.contains("台繁") ||
                s.contains("台配") ||
                s.contains("chi-hant") ||
                s.contains("zho-tw") ||
                s.contains("正体") ||
                s.contains("正體") ||
                hasWord(s, "cht") ||
                hasWord(s, "tc") ||
                hasWord(s, "big5")
        if (hasBilingual && hasTrad) return "zh-hant-bi"
        if (hasBilingual) return "zh-hans-bi"
        if (hasSimp) return "zh-hans"
        if (hasTrad) return "zh-hant"
        if (s.contains("中文") ||
            s.contains("中字") ||
            s.contains("国语") ||
            s.contains("國語") ||
            s.contains("普通话") ||
            s.contains("華語") ||
            s.contains("华语") ||
            s.contains("mandarin") ||
            s.contains("chinese") ||
            hasWord(s, "zh") ||
            hasWord(s, "chi") ||
            hasWord(s, "zho") ||
            hasWord(s, "cmn")
        ) {
            return "zh"
        }
        if (s.contains("英文") ||
            s.contains("英语") ||
            s.contains("英語") ||
            s.contains("english") ||
            hasWord(s, "en") ||
            hasWord(s, "eng")
        ) {
            return "en"
        }
        if (s.contains("日文") ||
            s.contains("日语") ||
            s.contains("日語") ||
            s.contains("japanese") ||
            hasWord(s, "ja") ||
            hasWord(s, "jpn") ||
            hasWord(s, "jp")
        ) {
            return "ja"
        }
        if (s.contains("韩文") ||
            s.contains("韩语") ||
            s.contains("韓語") ||
            s.contains("korean") ||
            hasWord(s, "ko") ||
            hasWord(s, "kor")
        ) {
            return "ko"
        }
        if (s.contains("法语") ||
            s.contains("french") ||
            hasWord(s, "fr") ||
            hasWord(s, "fre") ||
            hasWord(s, "fra")
        ) {
            return "fr"
        }
        if (s.contains("德语") ||
            s.contains("german") ||
            hasWord(s, "de") ||
            hasWord(s, "ger") ||
            hasWord(s, "deu")
        ) {
            return "de"
        }
        if (s.contains("西班牙") || s.contains("spanish") || hasWord(s, "es") || hasWord(s, "spa")) {
            return "es"
        }
        if (s.contains("俄语") || s.contains("russian") || hasWord(s, "ru") || hasWord(s, "rus")) {
            return "ru"
        }
        if (s.contains("阿拉伯") || s.contains("arabic") || hasWord(s, "ar") || hasWord(s, "ara")) {
            return "ar"
        }
        if (s.contains("泰语") || s.contains("thai") || hasWord(s, "th") || hasWord(s, "tha")) {
            return "th"
        }
        if (s.contains("越南") || s.contains("vietnamese") || hasWord(s, "vi") || hasWord(s, "vie")) {
            return "vi"
        }
        if (s.contains("意大利") || s.contains("italian") || hasWord(s, "it") || hasWord(s, "ita")) {
            return "it"
        }
        if (s.contains("葡萄牙") || s.contains("portuguese") || hasWord(s, "pt") || hasWord(s, "por")) {
            return "pt"
        }
        if (s.contains("印地") || s.contains("hindi") || hasWord(s, "hi") || hasWord(s, "hin")) {
            return "hi"
        }
        return ""
    }

    @JvmStatic
    fun isCommentaryOrAdTrack(rawLabel: String?): Boolean {
        val s = cleanLabel(rawLabel).lowercase(Locale.ROOT)
        if (s.isEmpty()) return false
        return s.contains("commentary") ||
            s.contains("director") ||
            s.contains("评论") ||
            s.contains("評論") ||
            s.contains("导评") ||
            s.contains("導評") ||
            s.contains("解说") ||
            s.contains("解說") ||
            s.contains("旁白") ||
            s.contains("口述") ||
            s.contains("audio description") ||
            s.contains("descriptive") ||
            s.contains("视觉描述") ||
            s.contains("视觉辅助") ||
            s.contains("视障") ||
            s.contains("盲人") ||
            s.contains("visual impaired") ||
            s.contains("visually impaired") ||
            s.contains("制作人") ||
            hasWord(s, "ad")
    }

    @JvmStatic
    fun isForcedSubtitle(rawLabel: String?): Boolean {
        val s = cleanLabel(rawLabel).lowercase(Locale.ROOT)
        if (s.isEmpty()) return false
        return s.contains("forced") ||
            s.contains("强制") ||
            s.contains("強制") ||
            s.contains("signs") ||
            s.contains("songs") ||
            s.contains("招牌") ||
            s.contains("仅特效") ||
            s.contains("karaoke") ||
            s.contains("歌词") ||
            s.contains("仅标题") ||
            s.contains("signs & songs") ||
            s.contains("only signs")
    }

    @JvmStatic
    fun isSdhSubtitle(rawLabel: String?): Boolean {
        val s = cleanLabel(rawLabel).lowercase(Locale.ROOT)
        if (s.isEmpty()) return false
        return hasWord(s, "sdh") ||
            hasWord(s, "cc") ||
            s.contains("hearing") ||
            s.contains("听障") ||
            s.contains("聽障") ||
            s.contains("closed caption") ||
            hasWord(s, "hoh")
    }

    @JvmStatic
    fun audioQualityTieBreaker(clean: String): Int {
        val lower = clean.lowercase(Locale.ROOT)
        var bonus = 0
        if (lower.contains("国语") || lower.contains("國語") || lower.contains("普通话")) bonus += 8
        if (lower.contains("atmos") || lower.contains("全景声")) bonus += 7
        else if (lower.contains("truehd") || lower.contains("dts:x") || lower.contains("dts-hd ma")) bonus += 6
        else if (lower.contains("audio vivid") || lower.contains("flac") || lower.contains("lpcm")) bonus += 5
        if (lower.contains("7.1") || lower.contains("8 声道")) bonus += 4
        else if (lower.contains("5.1") || lower.contains("6 声道")) bonus += 3
        return bonus
    }

    @JvmStatic
    fun hasWord(lower: String, word: String): Boolean {
        var idx = lower.indexOf(word)
        while (idx >= 0) {
            val leftOk = idx == 0 || !isAsciiLetterOrDigit(lower[idx - 1])
            val end = idx + word.length
            val rightOk = end >= lower.length || !isAsciiLetterOrDigit(lower[end])
            if (leftOk && rightOk) return true
            idx = lower.indexOf(word, idx + 1)
        }
        return false
    }

    @JvmStatic
    fun bucketDisplayName(bucket: String, isAudio: Boolean): String =
        when (bucket) {
            "zh-hans-bi" -> "简英双语"
            "zh-hant-bi" -> "繁英双语"
            "zh-hans" -> if (isAudio) "国语" else "简体中文"
            "zh-hant" -> if (isAudio) "国语" else "繁体中文"
            "zh-yue" -> "粤语"
            "zh" -> if (isAudio) "国语" else "中文"
            "en" -> "英语"
            "ja" -> "日语"
            "ko" -> "韩语"
            "fr" -> "法语"
            "de" -> "德语"
            "es" -> "西班牙语"
            "it" -> "意大利语"
            "pt" -> "葡萄牙语"
            "ru" -> "俄语"
            "ar" -> "阿拉伯语"
            "hi" -> "印地语"
            "th" -> "泰语"
            "vi" -> "越南语"
            else -> ""
        }

    /**
     * Converts raw MKV/ISO ripper track titles (e.g. `ENG.DTS.HD.MA.5.1`, `ENG.COMMENTARY`,
     * `chs\eng`, `English (SDH)`) into crisp, localized Chinese labels while preserving
     * human-authored CJK track names verbatim.
     */
    @JvmStatic
    fun localizeTrackBaseLabel(
        rawTitle: String?,
        langName: String?,
        isAudio: Boolean,
        fallbackLabel: String,
    ): String {
        val raw = cleanLabel(rawTitle)
        val lang = langName?.trim().orEmpty()
        val hasCjk = raw.any { it.code in 0x4E00..0x9FFF }
        if (hasCjk) {
            if (lang.isEmpty()) return raw
            val rawBucket = detectLangBucket(raw)
            val langBucket = detectLangBucket(lang)
            return if (raw.contains(lang) || (rawBucket.isNotEmpty() && rawBucket == langBucket)) {
                raw
            } else {
                "$lang · $raw"
            }
        }
        val titleBucket = if (raw.isNotEmpty()) detectLangBucket(raw) else ""
        val langBucket = if (lang.isNotEmpty()) detectLangBucket(lang) else ""
        val effectiveBucket = when {
            titleBucket.isNotEmpty() -> titleBucket
            langBucket.isNotEmpty() -> langBucket
            else -> ""
        }
        val cnLang = when {
            effectiveBucket.isNotEmpty() -> bucketDisplayName(effectiveBucket, isAudio)
            lang.isNotEmpty() -> lang
            else -> ""
        }
        if (cnLang.isNotEmpty()) {
            return cnLang
        }
        if (raw.isNotEmpty()) {
            return raw
        }
        return fallbackLabel
    }

    private fun isAsciiLetterOrDigit(c: Char): Boolean {
        return (c in 'a'..'z') || (c in '0'..'9')
    }
}
