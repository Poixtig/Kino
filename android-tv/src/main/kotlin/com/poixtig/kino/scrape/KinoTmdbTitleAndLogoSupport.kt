// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.scrape

import com.poixtig.kino.*

import java.text.Normalizer
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * TMDB title normalization, season/sequel qualifier detection, mainland release title selection,
 * and logo language ranking helpers extracted from [TvTmdbArtworkClient].
 */
internal object KinoTmdbTitleAndLogoSupport {

    private val LONG_RUNNING_TITLE_PATTERN: Pattern =
        Pattern.compile(
            "(?i)(?:年番|重制版|TV版|全集|合集|动态漫|\\b\\d{1,2}\\s*[-~—至]\\s*(?:[5-9]\\d|\\d{3,4})\\b)",
        )
    private val LONG_RUNNING_QUALIFIER_STRIP: Pattern =
        Pattern.compile(
            "(?i)[\\s·:：\\-—（(\\[【]*(?:年番\\s*\\d*|重制版|TV版|全集|合集|动态漫|特别篇|剧场合集|(?:\\d{1,2}\\s*[-~—至]\\s*\\d{2,4}\\s*[集话]?))[）)\\]】]*",
        )
    private val CN_SEASON_QUALIFIER: Pattern =
        Pattern.compile("[\\s·:：\\-—]*第\\s*[一二三四五六七八九十百零〇\\d]+\\s*[季部]")
    private val EN_SEASON_QUALIFIER: Pattern =
        Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*\\d+\\b|\\bS0?\\d{1,2}\\b)")
    private val CN_SEQUEL_SEASON_GT1: Pattern =
        Pattern.compile("第\\s*(?:[二三四五六七八九十]|[2-9]|\\d{2,})\\s*[季部]")
    private val EN_SEQUEL_SEASON_GT1: Pattern =
        Pattern.compile("(?i)\\b(?:Season\\s*(?:[2-9]|\\d{2,})|S0?(?:[2-9]|\\d{2,}))\\b")
    private val TRAILING_SEQUEL_NUM: Pattern =
        Pattern.compile(
            "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z\\s·:：\\-—]{0,28}?[\\u4e00-\\u9fa5A-Za-z])\\s*(?:([2-9])|(VIII|VII|III|IX|IV|VI|II|V))\\s*$",
        )

    @JvmStatic
    fun sanitizeAltTitles(primaryTitle: String?, raw: List<String>?): MutableList<String> {
        val out = ArrayList<String>()
        if (raw == null || raw.isEmpty()) return out
        val normPrimary = ImmersivePoster.normalizeForStrictCompare(primaryTitle)
        val seen = LinkedHashSet<String>()
        if (normPrimary.isNotEmpty()) seen.add(normPrimary)
        for (item in raw) {
            if (item == null) continue
            val clean = item.trim()
            if (clean.length < 2 || clean.length > 96) continue
            val norm = ImmersivePoster.normalizeForStrictCompare(clean)
            if (norm.length < 2 || !seen.add(norm)) continue
            out.add(clean)
            if (out.size >= 3) break
        }
        return out
    }

    @JvmStatic
    fun extractMainTitleHead(title: String?): String {
        if (title == null) return ""
        val t = title.trim()
        if (t.length < 4) return ""
        var cut = extractColonPrefix(t)
        if (cut.isEmpty()) cut = extractAnimeShortPrefix(t)
        if (cut.isEmpty()) {
            val sp = t.indexOf(' ')
            if (sp >= 2 && sp < t.length - 2) {
                val head = t.substring(0, sp).trim()
                if (containsCjk(head) && head.length >= 2) cut = head
            }
        }
        return if (cut.isEmpty()) "" else ImmersivePoster.normalizeForStrictCompare(cut)
    }

    @JvmStatic
    fun extractColonPrefix(title: String?): String {
        if (title == null) return ""
        val t = title.trim()
        for (i in t.indices) {
            val c = t[i]
            if (c == '：' || c == ':') {
                val prefix = t.substring(0, i).trim()
                return if (prefix.length >= 2) prefix else ""
            }
        }
        return ""
    }

    @JvmStatic
    fun isLongRunningTitle(title: String?): Boolean {
        return title != null && LONG_RUNNING_TITLE_PATTERN.matcher(title).find()
    }

    @JvmStatic
    fun stripLongRunningAnimeQualifiers(title: String?): String {
        if (title == null) return ""
        val t = title.trim()
        if (t.isEmpty()) return ""
        var cleaned = LONG_RUNNING_QUALIFIER_STRIP.matcher(t).replaceAll(" ")
        cleaned = KinoScraperTextNormalizer.TRAILING_ARC_PAT.matcher(cleaned).replaceAll("")
        cleaned =
            KinoScraperTextNormalizer.TRAILING_TITLE_DELIM_PAT
                .matcher(KinoScraperTextNormalizer.collapseMultiSpaces(cleaned))
                .replaceAll("")
                .trim()
        return if (cleaned.length >= 2) cleaned else ""
    }

    @JvmStatic
    fun extractAnimeShortPrefix(title: String?): String {
        if (title == null) return ""
        val t = title.trim()
        if (t.length < 5) return ""
        var cut = -1
        for (i in 2 until t.length) {
            val c = t[i]
            if (c == '～' || c == '~' || c == '：' || c == ':' || c == '—' || c == '–' ||
                c == '（' || c == '(' || c == '【' || c == '[' || c == '!' || c == '！' ||
                c == '?' || c == '？'
            ) {
                cut = i
                break
            }
            if (c == '-' && i > 2 && i + 1 < t.length && t[i - 1] == ' ' && t[i + 1] == ' ') {
                cut = i - 1
                break
            }
        }
        if (cut >= 2) {
            val prefix = t.substring(0, cut).trim()
            if (prefix.length >= 2 && prefix.length < t.length) {
                return prefix
            }
        }
        return ""
    }

    @JvmStatic
    fun isBearerToken(apiKey: String?): Boolean {
        return apiKey != null && apiKey.length > 40 && apiKey.contains(".")
    }

    @JvmStatic
    fun stripSeasonQualifier(title: String?): String {
        if (title == null) return ""
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return ""
        var working = SearchVariants.normalizeUnicodeRoman(trimmed)
        working = CN_SEASON_QUALIFIER.matcher(working).replaceAll(" ")
        working = EN_SEASON_QUALIFIER.matcher(working).replaceAll(" ")
        working =
            KinoScraperTextNormalizer.collapseMultiSpaces(
                KinoScraperTextNormalizer.TRAILING_TITLE_DELIM_PAT.matcher(working).replaceAll(""),
            ).trim()
        val trail = TRAILING_SEQUEL_NUM.matcher(working)
        if (trail.matches()) {
            val group1 = trail.group(1) ?: ""
            val candidateBase =
                KinoScraperTextNormalizer.TRAILING_TITLE_DELIM_PAT
                    .matcher(group1)
                    .replaceAll("")
                    .trim()
            if (candidateBase.length >= 2 &&
                !KinoScraperTextNormalizer.RESOLUTION_SUFFIX_PAT.matcher(candidateBase).matches()
            ) {
                working = candidateBase
            }
        }
        return if (working.length >= 2) working else trimmed
    }

    @JvmStatic
    fun hasSequelOrSeasonQualifier(title: String?): Boolean {
        if (title == null || title.trim().isEmpty()) return false
        val norm = SearchVariants.normalizeUnicodeRoman(title.trim())
        if (CN_SEQUEL_SEASON_GT1.matcher(norm).find() ||
            EN_SEQUEL_SEASON_GT1.matcher(norm).find()
        ) {
            return true
        }
        val withoutFirstSeason =
            KinoScraperTextNormalizer.EN_FIRST_SEASON_PAT
                .matcher(KinoScraperTextNormalizer.CN_FIRST_SEASON_PAT.matcher(norm).replaceAll(""))
                .replaceAll("")
                .trim()
        val stripped = stripSeasonQualifier(withoutFirstSeason)
        return stripped.isNotEmpty() && !stripped.equals(withoutFirstSeason, ignoreCase = true)
    }

    @JvmStatic
    fun containsCjk(text: String?): Boolean {
        if (text.isNullOrEmpty()) return false
        for (i in text.indices) {
            val ch = text[i]
            if (ch in '\u4e00'..'\u9fff') return true
        }
        return false
    }

    @JvmStatic
    fun titleValue(obj: JSONObject?, field: String): String {
        return if (obj == null || obj.isNull(field)) "" else obj.optString(field, "").trim()
    }

    @JvmStatic
    fun mainlandReleaseTitle(
        rows: JSONArray?,
        titleField: String,
        searchTitle: String?,
        detailTitle: String?,
    ): String {
        var mainland = ""
        if (rows != null) {
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if ("zh" != safeIso(row.optString("iso_639_1")) ||
                    "cn" != safeIso(row.optString("iso_3166_1"))
                ) {
                    continue
                }
                val title = titleValue(row.optJSONObject("data"), titleField)
                if (containsCjk(title)) return title
                if (mainland.isEmpty()) mainland = title
            }
        }
        if (containsCjk(searchTitle)) return searchTitle ?: ""
        if (containsCjk(detailTitle)) return detailTitle ?: ""
        if (mainland.isNotEmpty()) return mainland
        return if (searchTitle.isNullOrBlank()) detailTitle ?: "" else searchTitle.trim()
    }

    @JvmStatic
    fun usesOriginalEnglishTitle(
        displayed: String?,
        localized: String?,
        original: String?,
        originalLanguage: String?,
    ): Boolean {
        if ("en" != safeIso(originalLanguage)) return false
        val originalKey = englishTitleKey(original)
        return originalKey.isNotEmpty() &&
            originalKey == englishTitleKey(localized) &&
            originalKey == englishTitleKey(displayed)
    }

    @JvmStatic
    fun englishTitleKey(title: String?): String {
        if (title == null) return ""
        var normalized = Normalizer.normalize(title, Normalizer.Form.NFKD)
        normalized = CN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ")
        normalized = EN_SEASON_QUALIFIER.matcher(normalized).replaceAll(" ")
        val trimmedNorm = normalized.trim()
        if (KinoScraperTextNormalizer.NUMERIC_TITLE_PAT.matcher(trimmedNorm).matches()) {
            return trimmedNorm
        }
        val key =
            KinoScraperTextNormalizer.ALNUM_KEY_STRIP_PAT
                .matcher(normalized.lowercase(Locale.ROOT))
                .replaceAll("")
        return if (KinoScraperTextNormalizer.ENGLISH_KEY_PAT.matcher(key).matches() &&
            key != "null"
        ) {
            key
        } else {
            ""
        }
    }

    @JvmStatic
    fun logoLanguageRank(
        logo: JSONObject,
        workOriginalLanguage: String?,
        allowEnglish: Boolean,
    ): Int {
        val lang = safeIso(logo.optString("iso_639_1", "")).replace('_', '-')
        val tags = lang.split('-')
        val primary = tags[0]
        if (primary == "tw" || primary == "hk") return TvTmdbArtworkClient.LOGO_TRADITIONAL
        if (primary == "zh" || primary == "cn" || primary == "yue") {
            var region = safeIso(logo.optString("iso_3166_1", ""))
            for (i in 1 until tags.size) {
                if (tags[i] == "hans") return TvTmdbArtworkClient.LOGO_SIMPLIFIED
                if (tags[i] == "hant") return TvTmdbArtworkClient.LOGO_TRADITIONAL
                if (tags[i].length == 2) region = tags[i]
            }
            if (region == "cn" || region == "sg") return TvTmdbArtworkClient.LOGO_SIMPLIFIED
            if (region == "tw" || region == "hk" || region == "mo" || primary == "yue") {
                return TvTmdbArtworkClient.LOGO_TRADITIONAL
            }
            return TvTmdbArtworkClient.LOGO_GENERIC_CHINESE
        }
        val orig = safeIso(workOriginalLanguage)
        if (primary.isNotEmpty() && orig.isNotEmpty() && primary == orig) {
            return TvTmdbArtworkClient.LOGO_ORIGINAL_LANG
        }
        if (primary == "en") {
            return if (allowEnglish) TvTmdbArtworkClient.LOGO_ENGLISH else TvTmdbArtworkClient.LOGO_DEFAULT
        }
        return TvTmdbArtworkClient.LOGO_DEFAULT
    }

    @JvmStatic
    fun safeIso(raw: String?): String {
        if (raw == null) return ""
        val s = raw.trim().lowercase(Locale.ROOT)
        return if (s == "null" || s == "und" || s == "xx") "" else s
    }

    @JvmStatic
    fun parseYearInt(raw: String?): Int {
        if (raw.isNullOrEmpty()) return 0
        return try {
            raw.trim().toInt()
        } catch (_: NumberFormatException) {
            0
        }
    }
}
