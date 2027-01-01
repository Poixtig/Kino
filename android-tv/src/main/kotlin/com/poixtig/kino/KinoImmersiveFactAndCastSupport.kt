// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * Douban/RottenTomatoes score extraction, cast parsing, official fact badge assembly,
 * and landscape photo scoring extracted from [ImmersiveMetadataScraper].
 */
internal object KinoImmersiveFactAndCastSupport {

    private val REJECTED_PHOTO_KEYWORDS =
        arrayOf(
            "花絮",
            "发布会",
            "开机",
            "杀青",
            "路透",
            "首映",
            "宣传",
            "访谈",
            "采访",
            "幕后",
            "片场",
            "工作照",
            "现场",
            "截图",
            "字幕",
            "合影",
            "签名",
            "红毯",
            "颁奖",
            "活动",
            "粉丝",
            "杂志",
            "写真",
            "动图",
            "表情包",
            "gif",
            "meme",
            "behind the scenes",
            "premiere",
            "press",
            "interview",
            "event",
            "backstage",
        )

    private val OFFICIAL_POSTER_KEYWORDS =
        arrayOf(
            "海报",
            "壁纸",
            "横版",
            "横屏",
            "官方",
            "主视觉",
            "概念",
            "终极",
            "定档",
            "剧集海报",
            "poster",
            "wallpaper",
            "key art",
            "banner",
        )

    @JvmStatic
    fun extractDoubanScoreFromText(text: String?): Double {
        if (text.isNullOrEmpty()) return 0.0
        val clean = text.replace('\u3000', ' ').replace('\u00A0', ' ')
        val m = KinoScraperTextNormalizer.DOUBAN_SCORE_TEXT_PAT.matcher(clean)
        if (m.find()) {
            try {
                val g = m.group(1) ?: return 0.0
                val v = g.toDouble()
                if (v in 2.0..9.9) return v
            } catch (_: NumberFormatException) {
            }
        }
        return 0.0
    }

    @JvmStatic
    fun extractRtPercentFromText(text: String?): Int {
        if (text.isNullOrEmpty()) return -1
        val clean = text.replace('\u3000', ' ').replace('\u00A0', ' ')
        val m = KinoScraperTextNormalizer.RT_PERCENT_TEXT_PAT.matcher(clean)
        if (m.find()) {
            val grp = m.group(1) ?: m.group(2)
            if (grp != null) {
                try {
                    val pct = grp.toInt()
                    if (pct in 1..100) return pct
                } catch (_: NumberFormatException) {
                }
            }
        }
        return -1
    }

    @JvmStatic
    fun joinJsonStringArray(arr: JSONArray?, sep: String, maxItems: Int): String {
        if (arr == null || arr.length() == 0) return ""
        val sb = StringBuilder()
        val seen = LinkedHashSet<String>()
        var count = 0
        for (i in 0 until arr.length()) {
            if (count >= maxItems) break
            val s = arr.optString(i, "").trim()
            if (s.isEmpty() || !seen.add(normalizeFactTokenKey(s))) continue
            if (sb.isNotEmpty()) sb.append(sep)
            sb.append(s)
            count++
        }
        return sb.toString()
    }

    @JvmStatic
    fun normalizeFactTokenKey(raw: String?): String {
        if (raw == null) return ""
        val s = raw.trim().lowercase(Locale.ROOT)
        if (s == "大陆" || s == "内地" || s == "国产" || s == "中国内地") {
            return "中国大陆"
        }
        if (s == "香港") return "中国香港"
        if (s == "台湾") return "中国台湾"
        return s
    }

    @JvmStatic
    fun appendDoubanPeopleArray(
        arr: JSONArray?,
        isDirector: Boolean,
        out: MutableList<ImmersivePoster.CastMember>,
        seen: MutableSet<String>,
    ) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            if (out.size >= 16) break
            val p = arr.optJSONObject(i) ?: continue
            val m = parseDoubanPersonObject(p, isDirector)
            if (m != null && m.name.isNotEmpty() && seen.add(m.name)) {
                out.add(m)
            }
        }
    }

    @JvmStatic
    fun parseDoubanPersonObject(
        p: JSONObject,
        isDirector: Boolean,
    ): ImmersivePoster.CastMember? {
        val name = p.optString("name", "").trim()
        if (name.isEmpty()) return null
        var role = p.optString("character", "").trim()
        if (role.isEmpty()) {
            val roles = p.optJSONArray("roles")
            if (roles != null && roles.length() > 0) {
                role = roles.optString(0, "").trim()
            }
        }
        if (role.startsWith("饰 ") || role.startsWith("饰:")) {
            role = role.substring(2).trim()
        }
        if (role.isEmpty()) {
            role = if (isDirector) "导演" else "演员"
        }
        var avatarUrl = ""
        val avatar = p.optJSONObject("avatar")
        if (avatar != null) {
            avatarUrl = avatar.optString("normal", "").trim()
            if (avatarUrl.isEmpty()) avatarUrl = avatar.optString("large", "").trim()
        }
        if (avatarUrl.isEmpty()) {
            avatarUrl = p.optString("cover_url", "").trim()
        }
        if (avatarUrl.contains("celebrity-default") || avatarUrl.contains("personage-default")) {
            avatarUrl = ""
        }
        avatarUrl = normalizeCoverUrl(avatarUrl)
        return ImmersivePoster.CastMember(name, role, avatarUrl, isDirector)
    }

    @JvmStatic
    fun parseCastNamesFallback(
        director: String?,
        actor: String?,
    ): MutableList<ImmersivePoster.CastMember> {
        val out = ArrayList<ImmersivePoster.CastMember>()
        val seen = LinkedHashSet<String>()
        addSplitCast(director, "导演", true, out, seen, 3)
        addSplitCast(actor, "主演", false, out, seen, 12)
        return out
    }

    @JvmStatic
    fun addSplitCast(
        raw: String?,
        role: String,
        isDirector: Boolean,
        out: MutableList<ImmersivePoster.CastMember>,
        seen: MutableSet<String>,
        maxAdd: Int,
    ) {
        if (raw == null || raw.trim().isEmpty()) return
        val parts = KinoScraperTextNormalizer.CAST_SPLIT_PAT.split(raw)
        var added = 0
        for (part in parts) {
            val name = part.trim()
            if (name.isEmpty() || name == "未知" || name == "暂无" || name == "内详") {
                continue
            }
            if (seen.add(name)) {
                out.add(ImmersivePoster.CastMember(name, role, "", isDirector))
                if (++added >= maxAdd) break
            }
        }
    }

    @JvmStatic
    fun isRedundantRegionCategoryLabel(token: String?): Boolean {
        return token == "国产剧" ||
            token == "大陆剧" ||
            token == "内地剧" ||
            token == "港剧" ||
            token == "港台剧" ||
            token == "台剧" ||
            token == "美剧" ||
            token == "欧美剧" ||
            token == "韩剧" ||
            token == "日韩剧" ||
            token == "日剧" ||
            token == "英剧" ||
            token == "泰剧"
    }

    @JvmStatic
    fun buildOfficialFactBadges(
        v: Cms.Video?,
        official: ImmersivePoster.SubjectDetails?,
        detectedSeasons: Int,
    ): MutableList<String> {
        val parts = ArrayList<String>()
        val seenTokens = LinkedHashSet<String>()
        val videoYear = if (v == null) "" else ImmersivePoster.extractFourDigitYear(v.year)
        val officialYear =
            if (official != null) ImmersivePoster.extractFourDigitYear(official.year) else ""
        var year = if (officialYear.isNotEmpty()) officialYear else videoYear
        if (v != null && videoYear.isNotEmpty() && officialYear.isNotEmpty()) {
            val inferredS = TvSeriesScraper.inferVideoSeasonNumber(v)
            try {
                val vy = videoYear.toInt()
                val oy = officialYear.toInt()
                if (inferredS >= 2 && oy + 1 < vy) {
                    year = videoYear
                }
            } catch (_: NumberFormatException) {
            }
        }
        if (year.isNotEmpty() && seenTokens.add(normalizeFactTokenKey(year))) {
            parts.add(year)
        }

        val rawRegion =
            if (official != null && official.countries.isNotEmpty()) {
                official.countries
            } else if (v == null || v.area == null) {
                ""
            } else {
                v.area.trim()
            }
        if (rawRegion.isNotEmpty()) {
            val rParts = KinoScraperTextNormalizer.TAG_SPLIT_PAT.split(rawRegion)
            val rBuf = StringBuilder()
            var rAdded = 0
            for (r in rParts) {
                val clean = r.trim()
                if (clean.isEmpty()) continue
                if (!seenTokens.add(normalizeFactTokenKey(clean))) continue
                if (rBuf.isNotEmpty()) rBuf.append(" / ")
                rBuf.append(clean)
                if (++rAdded >= 2) break
            }
            if (rBuf.isNotEmpty()) parts.add(rBuf.toString())
        }

        val seasons = maxOf(official?.seasonsCount ?: 0, maxOf(0, detectedSeasons))
        if (seasons > 1) {
            parts.add("共 $seasons 季")
        }

        var maxEp = 0
        if (v != null && v.lines != null && v.lines.isNotEmpty()) {
            for (line in v.lines) {
                if (line != null && line.episodes != null && line.episodes.size > maxEp) {
                    maxEp = line.episodes.size
                }
            }
        }
        val officialEpCount = official?.episodesCount ?: 0
        var episodeOrDuration = ""
        if (officialEpCount > 0) {
            episodeOrDuration = com.poixtig.kino.core.KinoEpisodeCountFormatter.format(officialEpCount, maxEp)
        } else if (maxEp > 1) {
            episodeOrDuration = com.poixtig.kino.core.KinoEpisodeCountFormatter.format(0, maxEp)
        } else if (v != null && v.lines != null && v.lines.isNotEmpty()) {
            episodeOrDuration =
                when {
                    official != null && official.duration.isNotEmpty() -> official.duration
                    v.remarks != null && v.remarks.trim().isNotEmpty() -> v.remarks.trim()
                    else -> ""
                }
        } else if (official != null && official.duration.isNotEmpty()) {
            episodeOrDuration = official.duration
        } else if (v != null && v.remarks != null && v.remarks.trim().isNotEmpty()) {
            episodeOrDuration = v.remarks.trim()
        }
        if (episodeOrDuration.isNotEmpty() &&
            seenTokens.add(normalizeFactTokenKey(episodeOrDuration))
        ) {
            parts.add(episodeOrDuration)
        }

        val genreText =
            when {
                official != null && official.genres.isNotEmpty() -> official.genres
                v != null && v.genre != null && v.genre.trim().isNotEmpty() -> v.genre.trim()
                v == null || v.tag == null -> ""
                else -> v.tag.trim()
            }
        val hasRegionBadge = rawRegion.isNotEmpty()
        if (genreText.isNotEmpty()) {
            val gParts = KinoScraperTextNormalizer.TAG_SPLIT_PAT.split(genreText)
            val gBuf = StringBuilder()
            var gAdded = 0
            for (g in gParts) {
                val clean = g.trim()
                if (clean.isEmpty()) continue
                if (hasRegionBadge && isRedundantRegionCategoryLabel(clean)) continue
                val normKey = normalizeFactTokenKey(clean)
                if (!seenTokens.add(normKey)) continue
                if (gBuf.isNotEmpty()) gBuf.append(" / ")
                gBuf.append(clean)
                if (++gAdded >= 2) break
            }
            if (gBuf.isNotEmpty()) parts.add(gBuf.toString())
        }
        return parts
    }

    @JvmStatic
    fun formatOfficialFactLine(
        v: Cms.Video?,
        official: ImmersivePoster.SubjectDetails?,
    ): String {
        val parts = buildOfficialFactBadges(v, official, 0)
        val joined = StringBuilder()
        for (i in parts.indices) {
            if (i > 0) joined.append("  ·  ")
            joined.append(parts[i])
        }
        return joined.toString()
    }

    @JvmStatic
    fun scoreLandscapePhoto(w: Int, h: Int, desc: String?, photoType: String?): Int {
        if (w < 800 || h < 420) return -1
        val ar = w.toFloat() / h
        if (ar < 1.45f || ar > 2.45f) return -1
        val low = desc?.trim()?.lowercase(Locale.ROOT) ?: ""
        if (low.isNotEmpty()) {
            for (kw in REJECTED_PHOTO_KEYWORDS) {
                if (low.contains(kw)) return -1
            }
        }
        var score =
            when {
                "W".equals(photoType, ignoreCase = true) -> 140
                "R".equals(photoType, ignoreCase = true) -> 120
                "H".equals(photoType, ignoreCase = true) -> 110
                else -> 55
            }

        score +=
            when {
                w >= 1920 -> 36
                w >= 1280 -> 24
                w >= 1000 -> 12
                else -> 0
            }

        val arDiff = abs(ar - 1.778f)
        score +=
            when {
                arDiff <= 0.14f -> 28
                arDiff <= 0.28f -> 14
                arDiff > 0.45f -> -12
                else -> 0
            }

        if (low.isNotEmpty()) {
            for (kw in OFFICIAL_POSTER_KEYWORDS) {
                if (low.contains(kw)) {
                    score += 20
                    break
                }
            }
        }
        return score
    }

    @JvmStatic
    fun parseYearInt(y: String?): Int {
        if (y.isNullOrEmpty()) return 0
        return try {
            y.trim().toInt()
        } catch (_: Exception) {
            0
        }
    }

    @JvmStatic
    fun normalizeCoverUrl(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var url = raw.trim()
        if (url.startsWith("//")) {
            url = "https:$url"
        } else if (url.startsWith("http://")) {
            url = "https://" + url.substring(7)
        }
        if (url.contains("img9.doubanio.com")) {
            url = url.replace("img9.doubanio.com", "img3.doubanio.com")
        }
        val at = url.indexOf('@')
        if (at > 0) url = url.substring(0, at)
        return url
    }
}
