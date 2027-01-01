// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale

/**
 * Pure-core Smart Original Audio Track selection policy modeled after Kodi/Jellyfin/Infuse:
 * 1. Resolves expected original ISO-639-1 language(s) from authoritative TMDB `original_language`
 *    first, falling back to `Cms.Video.area` region metadata (preserving co-production order).
 * 2. Normalizes ISO-639-1, ISO-639-2B (`ger`/`fre`/`chi`/`dut`/`cze`), ISO-639-2T (`deu`/`fra`/`zho`),
 *    BCP-47 subtags, and Chinese/English track titles into canonical language codes.
 * 3. Strictly penalizes commentary, Audio Description, visually-impaired, and dubbing tracks,
 *    ensuring original-language accuracy (+500) always outweighs higher-bitrate foreign dubs.
 */
object KinoOriginalAudioPolicy {

    private val ISO_ALIAS_TO_CANONICAL: Map<String, String> = mapOf(
        // German
        "de" to "de", "deu" to "de", "ger" to "de", "deutsch" to "de", "german" to "de",
        // English
        "en" to "en", "eng" to "en", "english" to "en",
        // French
        "fr" to "fr", "fra" to "fr", "fre" to "fr", "french" to "fr", "francais" to "fr",
        // Japanese
        "ja" to "ja", "jpn" to "ja", "japanese" to "ja",
        // Korean
        "ko" to "ko", "kor" to "ko", "korean" to "ko",
        // Chinese / Mandarin / Cantonese
        "zh" to "zh", "zho" to "zh", "chi" to "zh", "cmn" to "zh", "cn" to "zh",
        "mandarin" to "zh", "chinese" to "zh",
        "yue" to "yue", "cantonese" to "yue",
        // Spanish
        "es" to "es", "spa" to "es", "spanish" to "es", "espanol" to "es", "castilian" to "es",
        // Italian
        "it" to "it", "ita" to "it", "italian" to "it", "italiano" to "it",
        // Russian
        "ru" to "ru", "rus" to "ru", "russian" to "ru",
        // Portuguese
        "pt" to "pt", "por" to "pt", "portuguese" to "pt",
        // Dutch
        "nl" to "nl", "nld" to "nl", "dut" to "nl", "dutch" to "nl",
        // Nordic
        "sv" to "sv", "swe" to "sv", "swedish" to "sv",
        "da" to "da", "dan" to "da", "danish" to "da",
        "no" to "no", "nor" to "no", "nob" to "no", "nno" to "no", "norwegian" to "no",
        "fi" to "fi", "fin" to "fi", "finnish" to "fi",
        "is" to "is", "isl" to "is", "ice" to "is", "icelandic" to "is",
        // Central / Eastern European
        "pl" to "pl", "pol" to "pl", "polish" to "pl",
        "cs" to "cs", "ces" to "cs", "cze" to "cs", "czech" to "cs",
        "hu" to "hu", "hun" to "hu", "hungarian" to "hu",
        "ro" to "ro", "ron" to "ro", "rum" to "ro", "romanian" to "ro",
        "uk" to "uk", "ukr" to "uk", "ukrainian" to "uk",
        "el" to "el", "ell" to "el", "gre" to "el", "greek" to "el",
        // Middle East / South & Southeast Asia
        "tr" to "tr", "tur" to "tr", "turkish" to "tr",
        "fa" to "fa", "fas" to "fa", "per" to "fa", "persian" to "fa", "farsi" to "fa",
        "ar" to "ar", "ara" to "ar", "arabic" to "ar",
        "he" to "he", "heb" to "he", "hebrew" to "he",
        "hi" to "hi", "hin" to "hi", "hindi" to "hi",
        "ta" to "ta", "tam" to "ta", "tamil" to "ta",
        "te" to "te", "tel" to "te", "telugu" to "te",
        "th" to "th", "tha" to "th", "thai" to "th",
        "vi" to "vi", "vie" to "vi", "vietnamese" to "vi",
        "id" to "id", "ind" to "id", "indonesian" to "id",
        "ms" to "ms", "msa" to "ms", "may" to "ms", "malay" to "ms",
    )

    private val CJK_TRACK_KEYWORDS: List<Pair<String, String>> = listOf(
        "粤语" to "yue", "粵語" to "yue", "广东话" to "yue", "廣東話" to "yue", "港配" to "yue", "港粤" to "yue",
        "国语" to "zh", "國語" to "zh", "普通话" to "zh", "华语" to "zh", "華語" to "zh", "中文" to "zh", "台配" to "zh", "国配" to "zh",
        "德语" to "de", "德語" to "de", "德文" to "de",
        "英语" to "en", "英語" to "en", "英文" to "en",
        "法语" to "fr", "法語" to "fr", "法文" to "fr",
        "日语" to "ja", "日語" to "ja", "日文" to "ja",
        "韩语" to "ko", "韓語" to "ko", "韩文" to "ko", "朝鲜语" to "ko",
        "西班牙语" to "es", "西语" to "es",
        "意大利语" to "it", "意语" to "it",
        "俄语" to "ru", "俄語" to "ru", "俄文" to "ru",
        "葡萄牙语" to "pt", "葡语" to "pt",
        "荷兰语" to "nl", "荷语" to "nl",
        "瑞典语" to "sv", "丹麦语" to "da", "挪威语" to "no", "芬兰语" to "fi", "冰岛语" to "is",
        "波兰语" to "pl", "捷克语" to "cs", "匈牙利语" to "hu", "罗马尼亚语" to "ro", "乌克兰语" to "uk", "希腊语" to "el",
        "土耳其语" to "tr", "波斯语" to "fa", "阿拉伯语" to "ar", "希伯来语" to "he",
        "印地语" to "hi", "泰语" to "th", "越南语" to "vi", "印尼语" to "id", "马来语" to "ms",
    )

    private val AREA_TOKEN_TO_LANGS: List<Pair<String, List<String>>> = listOf(
        "德国" to listOf("de"), "西德" to listOf("de"), "东德" to listOf("de"), "germany" to listOf("de"), "奥地利" to listOf("de"), "austria" to listOf("de"),
        "日本" to listOf("ja"), "japan" to listOf("ja"),
        "韩国" to listOf("ko"), "南韩" to listOf("ko"), "korea" to listOf("ko"),
        "法国" to listOf("fr"), "france" to listOf("fr"),
        "西班牙" to listOf("es"), "spain" to listOf("es"), "墨西哥" to listOf("es"), "mexico" to listOf("es"), "阿根廷" to listOf("es"), "哥伦比亚" to listOf("es"), "智利" to listOf("es"),
        "意大利" to listOf("it"), "italy" to listOf("it"),
        "俄罗斯" to listOf("ru"), "苏联" to listOf("ru"), "russia" to listOf("ru"),
        "香港" to listOf("yue", "zh"), "hong kong" to listOf("yue", "zh"),
        "中国大陆" to listOf("zh"), "中国内地" to listOf("zh"), "大陆" to listOf("zh"), "内地" to listOf("zh"), "中国台湾" to listOf("zh"), "台湾" to listOf("zh"), "taiwan" to listOf("zh"), "中国" to listOf("zh"), "china" to listOf("zh"),
        "巴西" to listOf("pt"), "葡萄牙" to listOf("pt"), "brazil" to listOf("pt"), "portugal" to listOf("pt"),
        "荷兰" to listOf("nl"), "netherlands" to listOf("nl"), "比利时" to listOf("fr", "nl"),
        "瑞典" to listOf("sv"), "sweden" to listOf("sv"),
        "丹麦" to listOf("da"), "denmark" to listOf("da"),
        "挪威" to listOf("no"), "norway" to listOf("no"),
        "芬兰" to listOf("fi"), "finland" to listOf("fi"),
        "冰岛" to listOf("is"), "iceland" to listOf("is"),
        "波兰" to listOf("pl"), "poland" to listOf("pl"),
        "捷克" to listOf("cs"), "czech" to listOf("cs"),
        "匈牙利" to listOf("hu"), "hungary" to listOf("hu"),
        "罗马尼亚" to listOf("ro"), "romania" to listOf("ro"),
        "乌克兰" to listOf("uk"), "ukraine" to listOf("uk"),
        "希腊" to listOf("el"), "greece" to listOf("el"),
        "土耳其" to listOf("tr"), "turkey" to listOf("tr"),
        "伊朗" to listOf("fa"), "iran" to listOf("fa"),
        "以色列" to listOf("he"), "israel" to listOf("he"),
        "印度" to listOf("hi"), "india" to listOf("hi"),
        "泰国" to listOf("th"), "thailand" to listOf("th"),
        "越南" to listOf("vi"), "vietnam" to listOf("vi"),
        "印尼" to listOf("id"), "印度尼西亚" to listOf("id"), "indonesia" to listOf("id"),
        "美国" to listOf("en"), "英国" to listOf("en"), "加拿大" to listOf("en"), "澳大利亚" to listOf("en"), "澳洲" to listOf("en"), "新西兰" to listOf("en"), "爱尔兰" to listOf("en"),
        "usa" to listOf("en"), "uk" to listOf("en"), "united states" to listOf("en"), "united kingdom" to listOf("en"), "canada" to listOf("en"), "australia" to listOf("en"), "欧美" to listOf("en"),
    )

    private val WORD_SPLIT_REGEX = Regex("[^a-z0-9]+")
    private val AREA_SPLIT_REGEX = Regex("[/,，、·|;；\\s]+")
    private val DUB_WORD_REGEX = Regex("(?<![a-z0-9])(dub|dubbed|dubbing)(?![a-z0-9])")
    private val ORIG_WORD_REGEX = Regex("(?<![a-z0-9])(orig|original)(?![a-z0-9])")

    @JvmStatic
    fun normalizeLanguageCode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw.trim().lowercase(Locale.ROOT)
        if (cleaned == "und" || cleaned == "unknown" || cleaned == "unk" || cleaned == "mul" || cleaned == "zxx") {
            return ""
        }
        ISO_ALIAS_TO_CANONICAL[cleaned]?.let { return it }
        // Handle BCP-47 like zh-HK, zh-Hans, de-DE, en-US, pt-BR
        if (cleaned.startsWith("zh-hk") || cleaned.startsWith("zh_hk") || cleaned.startsWith("zh-yue")) {
            return "yue"
        }
        val primary = cleaned.substringBefore('-').substringBefore('_')
        return ISO_ALIAS_TO_CANONICAL[primary] ?: ""
    }

    @JvmStatic
    fun inferLanguagesFromArea(area: String?): List<String> {
        if (area.isNullOrBlank()) return emptyList()
        val out = ArrayList<String>(3)
        val parts = area.trim().split(AREA_SPLIT_REGEX)
        for (part in parts) {
            val token = part.trim().lowercase(Locale.ROOT)
            if (token.isEmpty()) continue
            for ((kw, langs) in AREA_TOKEN_TO_LANGS) {
                if (token == kw || token.contains(kw)) {
                    for (code in langs) {
                        if (code !in out) out.add(code)
                    }
                    break
                }
            }
        }
        return out
    }

    /**
     * Resolves ordered expected original ISO-639-1 language codes for the active video.
     * TMDB `original_language` always takes top precedence; `video.area` supplies fallback
     * or co-production secondary languages.
     */
    @JvmStatic
    fun resolveExpectedOriginalLanguages(
        video: Cms.Video?,
        overrideRecord: SeriesScrapeStore.OverrideRecord? = null,
        tmdbOriginalLanguage: String? = null,
    ): List<String> {
        val out = ArrayList<String>(3)
        fun addNormalized(raw: String?) {
            val code = normalizeLanguageCode(raw)
            if (code.isNotEmpty() && code !in out) out.add(code)
        }
        // Tier 1: Authoritative TMDB original_language
        addNormalized(tmdbOriginalLanguage)
        addNormalized(overrideRecord?.originalLanguage)
        addNormalized(video?.originalLanguage)

        // Tier 2: Region / area metadata (e.g. "德国 / 法国" -> ["de", "fr"])
        val areaLangs = inferLanguagesFromArea(video?.area)
        if (out.isEmpty()) {
            out.addAll(areaLangs)
        } else {
            // If TMDB says "cn" (Cantonese) or "zh" for an HK title, keep Cantonese affinity
            val primary = out[0]
            if (primary == "zh" && "yue" in areaLangs && "yue" !in out) {
                out.add("yue")
            }
            // Append distinct co-production languages only as secondary
            for (lang in areaLangs) {
                if (lang !in out && out.size < 3) out.add(lang)
            }
        }
        return out
    }

    @JvmStatic
    fun detectTrackLanguage(langCode: String?, titleOrLabel: String?): String {
        val direct = normalizeLanguageCode(langCode)
        val text = titleOrLabel?.trim().orEmpty()
        val lower = text.lowercase(Locale.ROOT)
        // Check Cantonese explicitly before generic zh since MKV often tags Cantonese as lang="chi"
        if (lower.contains("粤语") || lower.contains("粵語") || lower.contains("cantonese") || lower.contains("yue")) {
            return "yue"
        }
        if (direct.isNotEmpty()) return direct
        if (text.isEmpty()) return ""

        // Check CJK language keywords in track label/title
        for ((kw, code) in CJK_TRACK_KEYWORDS) {
            if (text.contains(kw)) return code
        }
        // Check bracketed/word ISO tokens in track label (e.g. "[ger]", "(deu)", "German 5.1")
        val tokens = lower.split(WORD_SPLIT_REGEX)
        for (tok in tokens) {
            if (tok.length < 2) continue
            // Avoid false positives on short non-language tokens like "he" in "hevc", "is", "no", "id", "hi", "it"
            if (tok.length == 2 && tok in AMBIGUOUS_TWO_LETTER_TOKENS) continue
            ISO_ALIAS_TO_CANONICAL[tok]?.let { return it }
        }
        return ""
    }

    private val AMBIGUOUS_TWO_LETTER_TOKENS = setOf(
        "he", "hi", "id", "is", "it", "no", "es", "el", "ar", "fa", "da", "fi", "ms", "ta", "te", "th", "tr", "uk", "vi",
    )

    @JvmStatic
    fun isDubbingTrack(titleOrLabel: String?): Boolean {
        if (titleOrLabel.isNullOrBlank()) return false
        val lower = titleOrLabel.lowercase(Locale.ROOT)
        return lower.contains("配音") ||
            lower.contains("国配") ||
            lower.contains("國配") ||
            lower.contains("台配") ||
            lower.contains("港配") ||
            lower.contains("英配") ||
            lower.contains("日配") ||
            lower.contains("德配") ||
            lower.contains("法配") ||
            lower.contains("voiceover") ||
            lower.contains("voice-over") ||
            DUB_WORD_REGEX.containsMatchIn(lower)
    }

    @JvmStatic
    fun isExplicitOriginalTrack(titleOrLabel: String?): Boolean {
        if (titleOrLabel.isNullOrBlank()) return false
        val lower = titleOrLabel.lowercase(Locale.ROOT)
        return lower.contains("原声") ||
            lower.contains("原聲") ||
            lower.contains("原音") ||
            ORIG_WORD_REGEX.containsMatchIn(lower)
    }

    @JvmStatic
    fun scoreAudioTrackForSmartMode(
        index: Int,
        langCode: String?,
        titleOrLabel: String?,
        codec: String?,
        channels: Int,
        isCommentaryOrAd: Boolean,
        expectedOriginalLanguages: List<String>,
    ): Int {
        var score = 0
        if (isCommentaryOrAd) score -= 800

        val detectedLang = detectTrackLanguage(langCode, titleOrLabel)
        val isDub = isDubbingTrack(titleOrLabel)
        val isOrigTag = isExplicitOriginalTrack(titleOrLabel)

        if (expectedOriginalLanguages.isNotEmpty() && detectedLang.isNotEmpty()) {
            val primary = expectedOriginalLanguages[0]
            when {
                detectedLang == primary -> score += 500
                (primary == "zh" && detectedLang == "yue") || (primary == "yue" && detectedLang == "zh") ->
                    score += 360
                expectedOriginalLanguages.size > 1 && expectedOriginalLanguages.indexOf(detectedLang) > 0 ->
                    score += 300
                else -> score -= 120
            }
        }

        if (isOrigTag && !isCommentaryOrAd) score += 80
        if (isDub && !isOrigTag) score -= 220

        // Quality tie-breakers (max +105, strictly below language match +500)
        if (channels >= 6) score += 60 else if (channels >= 2) score += 20
        val lowerCodec = (codec ?: titleOrLabel ?: "").lowercase(Locale.ROOT)
        if (lowerCodec.contains("truehd") || lowerCodec.contains("dts") || lowerCodec.contains("flac") || lowerCodec.contains("pcm")) {
            score += 45
        } else if (lowerCodec.contains("eac3") || lowerCodec.contains("e-ac-3") || lowerCodec.contains("ac3") || lowerCodec.contains("ac-3") || lowerCodec.contains("dolby")) {
            score += 20
        }

        // Slight preference for earlier track order on exact ties
        score -= index * 2
        return score
    }

    /**
     * Picks the optimal audio track index from formatted track labels (ExoPlayer / generic player)
     * in [SubtitlePreferenceStore.AUDIO_PREF_SMART] mode.
     *
     * @return track index to switch to, or `-1` if the currently selected track is already optimal.
     */
    @JvmStatic
    fun pickBestSmartAudioIndex(
        trackLabels: List<String>,
        expectedOriginalLanguages: List<String>,
        selectedIdx: Int,
    ): Int {
        if (trackLabels.size <= 1) return -1
        var bestIdx = -1
        var bestScore = Int.MIN_VALUE
        var selectedScore = Int.MIN_VALUE

        for (i in trackLabels.indices) {
            val raw = trackLabels[i]
            val clean = raw.trim().trimStart('✓', '●', '•', ' ')
            val isComm = SubtitlePreferenceStore.isCommentaryOrAdTrack(clean)
            val channels = inferChannelsFromLabel(clean)
            val score = scoreAudioTrackForSmartMode(
                index = i,
                langCode = null,
                titleOrLabel = clean,
                codec = clean,
                channels = channels,
                isCommentaryOrAd = isComm,
                expectedOriginalLanguages = expectedOriginalLanguages,
            )
            if (i == selectedIdx) selectedScore = score
            if (score > bestScore) {
                bestScore = score
                bestIdx = i
            }
        }
        if (bestIdx < 0 || bestIdx == selectedIdx) return -1
        // If we had no expected language info and current selection is already clean & nearly tied, keep it
        if (expectedOriginalLanguages.isEmpty() && selectedIdx >= 0 && selectedScore > -200 && bestScore - selectedScore < 100) {
            return -1
        }
        return bestIdx
    }

    private fun inferChannelsFromLabel(label: String): Int {
        val lower = label.lowercase(Locale.ROOT)
        return when {
            lower.contains("7.1") || lower.contains("8ch") -> 8
            lower.contains("5.1") || lower.contains("6ch") -> 6
            lower.contains("2.0") || lower.contains("2ch") || lower.contains("stereo") -> 2
            else -> 0
        }
    }
}
