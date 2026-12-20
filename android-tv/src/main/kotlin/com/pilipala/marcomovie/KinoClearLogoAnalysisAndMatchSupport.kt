// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.TvClearLogoResolver.ClearLogoInspection
import java.net.URL
import java.util.Locale
import java.util.regex.Pattern

internal object KinoClearLogoAnalysisAndMatchSupport {
    private val BING_CARD_ATTR_PATTERN: Pattern =
        Pattern.compile(
            "m=(?:\"(\\{[^\"<>]*?\\})\"|'(\\{[^'<>]*?\\})'|&quot;(\\{[^\"<>]*?\\})&quot;)",
        )
    private val BING_T_ESCAPED_PATTERN: Pattern =
        Pattern.compile("&quot;t&quot;\\s*:\\s*&quot;([^&]{1,160})&quot;")
    private val BING_T_RAW_PATTERN: Pattern =
        Pattern.compile("\"t\"\\s*:\\s*\"([^\"\\\\]{1,160})\"")
    private val BING_MURL_ESCAPED_PATTERN: Pattern =
        Pattern.compile("&quot;murl&quot;\\s*:\\s*&quot;(https?://[^&\"']+)&quot;")
    private val BING_MURL_RAW_PATTERN: Pattern =
        Pattern.compile("\"murl\"\\s*:\\s*\"(https?://[^\"'\\\\]+)\"")
    private val BING_OIP_PATTERN: Pattern =
        Pattern.compile("OIP(?:-C)?\\.([A-Za-z0-9_-]+)")
    private val PORTRAIT_OIP_SUFFIX: Pattern =
        Pattern.compile("Ha[KNLMP][A-Za-z0-9]$")
    private val BOOK_QUOTE_PATTERN: Pattern =
        Pattern.compile("《([^》]{1,28})》")
    private val REJECTED_WATERMARK_PATTERN: Pattern =
        Pattern.compile(
            "(?i)(?:CCTV|央视|卫视|爱奇艺|腾讯视频|优酷|芒果|哔哩哔哩|bilibili|台标|频道|" +
                "头像|表情包|壁纸|素材|模板|千图|昵图|包图|花瓣|站酷|千库|摄图|设图|稿定|" +
                "图怪兽|手抄报|PPT|水印|二维码|公众号|自拍|周边|手游|海报设计|展板|易拉宝)",
        )
    private val ENGLISH_LOGO: Pattern =
        Pattern.compile("(?i)(?:英文|英语|英語|\\bEnglish\\b)")
    private val OTHER_LANGUAGE_LOGO: Pattern =
        Pattern.compile(
            "(?i)(?:日文|韩文|韓文|俄文|法文|德文|西班牙文|意大利文|\\b(?:Japanese|Korean|Russian|French|German|Spanish|Italian)\\b)",
        )
    private val CHINESE_LOGO: Pattern =
        Pattern.compile(
            "(?i)(?:简体|簡體|简中|繁体|繁體|中文|汉字|漢字|\\bChinese\\b|zh[-_](?:Hans|Hant|CN|TW))",
        )
    private val SIMPLIFIED_LOGO: Pattern =
        Pattern.compile("(?i)(?:简体|簡體|简中|zh[-_](?:Hans|CN)|simplified\\s+Chinese)")
    private val TITLE_LETTERING: Pattern =
        Pattern.compile(
            "(?:片名|剧名)(?:透明|免抠|高清|官方|中文)?(?:手写|题字|書法|书法|字标|字標|艺术字|藝術字)|(?:手写|手寫|书法|書法|艺术字|藝術字)(?:片名|剧名)",
        )
    private val LOGO_HINT_PATTERN: Pattern =
        Pattern.compile("(?i)(?:logo|片名|剧名|标题|艺术字|透明|png|免抠|官宣|字标)")

    @JvmStatic
    fun hasBingCardAttrs(html: String?): Boolean {
        if (html.isNullOrEmpty()) return false
        return BING_CARD_ATTR_PATTERN.matcher(html).find()
    }

    @JvmStatic
    fun inspectClearLogoPixels(pixels: IntArray?, w: Int, h: Int): ClearLogoInspection {
        if (pixels == null ||
            w < TvClearLogoResolver.MIN_LOGO_WIDTH ||
            h < TvClearLogoResolver.MIN_LOGO_HEIGHT ||
            pixels.size < w * h
        ) {
            return ClearLogoInspection.rejected("too_small", 0f, false)
        }

        val cornerW = minOf(8, maxOf(1, w / 10))
        val cornerH = minOf(8, maxOf(1, h / 10))
        var borderTotal = 0
        var borderTransparent = 0

        for (y in 0 until h) {
            val outerY = y < 4 || y >= h - 4
            val cornerY = y < cornerH || y >= h - cornerH
            val row = y * w
            if (!outerY && !cornerY) {
                for (x in 0 until 4) {
                    borderTotal++
                    if (((pixels[row + x] ushr 24) and 0xff) <= 24) borderTransparent++
                }
                for (x in (w - 4) until w) {
                    borderTotal++
                    if (((pixels[row + x] ushr 24) and 0xff) <= 24) borderTransparent++
                }
            } else {
                for (x in 0 until w) {
                    val inOuter = outerY || x < 4 || x >= w - 4
                    val inCorner = cornerY && (x < cornerW || x >= w - cornerW)
                    if (inOuter || inCorner) {
                        borderTotal++
                        if (((pixels[row + x] ushr 24) and 0xff) <= 24) borderTransparent++
                    }
                }
            }
        }

        val borderTransparentRatio =
            if (borderTotal > 0) borderTransparent / borderTotal.toFloat() else 0f
        val checkerboard = detectCheckerboardPixels(pixels, w, h)
        if (checkerboard) {
            return ClearLogoInspection.rejected("checkerboard", borderTransparentRatio, true)
        }
        if (borderTransparentRatio < TvClearLogoResolver.MIN_BORDER_TRANSPARENT_RATIO) {
            return ClearLogoInspection.rejected("opaque_border", borderTransparentRatio, false)
        }

        var minX = w
        var minY = h
        var maxX = -1
        var maxY = -1
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val alpha = (pixels[row + x] ushr 24) and 0xff
                if (alpha > 24) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (maxX < minX || maxY < minY) {
            return ClearLogoInspection.rejected("empty", borderTransparentRatio, false)
        }

        val contentW = maxX - minX + 1
        val contentH = maxY - minY + 1
        if (contentW < TvClearLogoResolver.MIN_LOGO_WIDTH ||
            contentH < TvClearLogoResolver.MIN_LOGO_HEIGHT
        ) {
            return ClearLogoInspection(
                false,
                "trimmed_too_small",
                borderTransparentRatio,
                false,
                minX,
                minY,
                maxX,
                maxY,
                contentW,
                contentH,
                contentW / maxOf(1, contentH).toFloat(),
                0f,
                1f,
                false,
            )
        }

        val trimmedAr = contentW / contentH.toFloat()
        if (trimmedAr < TvClearLogoResolver.MIN_TRIMMED_ASPECT_RATIO ||
            trimmedAr > TvClearLogoResolver.MAX_TRIMMED_ASPECT_RATIO
        ) {
            return ClearLogoInspection(
                false,
                "bad_aspect_ratio",
                borderTransparentRatio,
                false,
                minX,
                minY,
                maxX,
                maxY,
                contentW,
                contentH,
                trimmedAr,
                0f,
                1f,
                false,
            )
        }

        var strokePixels = 0
        var opaqueInkPixels = 0
        var lumaSum = 0.0
        for (y in minY..maxY) {
            val row = y * w
            for (x in minX..maxX) {
                val argb = pixels[row + x]
                val alpha = (argb ushr 24) and 0xff
                if (alpha > 40) {
                    strokePixels++
                    if (alpha > 80) {
                        val r = (argb ushr 16) and 0xff
                        val g = (argb ushr 8) and 0xff
                        val b = argb and 0xff
                        lumaSum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                        opaqueInkPixels++
                    }
                }
            }
        }

        val strokeRatio = strokePixels / maxOf(1, contentW * contentH).toFloat()
        val avgLuma = if (opaqueInkPixels > 0) (lumaSum / opaqueInkPixels).toFloat() else 1.0f
        val darkInk = opaqueInkPixels > 0 && avgLuma < TvClearLogoResolver.DARK_INK_LUMA_THRESHOLD

        if (strokeRatio < TvClearLogoResolver.MIN_STROKE_RATIO ||
            strokeRatio > TvClearLogoResolver.MAX_STROKE_RATIO
        ) {
            return ClearLogoInspection(
                false,
                "bad_stroke_density",
                borderTransparentRatio,
                false,
                minX,
                minY,
                maxX,
                maxY,
                contentW,
                contentH,
                trimmedAr,
                strokeRatio,
                avgLuma,
                darkInk,
            )
        }

        return ClearLogoInspection(
            true,
            "",
            borderTransparentRatio,
            false,
            minX,
            minY,
            maxX,
            maxY,
            contentW,
            contentH,
            trimmedAr,
            strokeRatio,
            avgLuma,
            darkInk,
        )
    }

    private fun classifyCheckerTone(argb: Int): Int {
        val a = (argb ushr 24) and 0xff
        if (a <= 24) return 0
        val r = (argb ushr 16) and 0xff
        val g = (argb ushr 8) and 0xff
        val b = argb and 0xff
        val maxC = maxOf(r, maxOf(g, b))
        val minC = minOf(r, minOf(g, b))
        if (maxC - minC > 18) return 0
        val avg = (r + g + b) / 3
        if (avg >= 235) return 2
        if (avg in 180..220) return 1
        return 0
    }

    @JvmStatic
    fun detectCheckerboardPixels(pixels: IntArray?, w: Int, h: Int): Boolean {
        if (pixels == null || w < 16 || h < 16 || pixels.size < w * h) return false
        val rowStep = maxOf(1, h / 32)
        val colStep = maxOf(1, w / 48)

        var totalGray = 0
        var totalWhite = 0
        var totalOpaque = 0
        var alternatingRows = 0
        var borderAlternatingLines = 0

        var y = 0
        while (y < h) {
            val row = y * w
            var prevTone = 0
            var prevRunLen = 0
            var curTone = 0
            var curRunLen = 0
            var transitions = 0

            for (x in 0 until w) {
                val argb = pixels[row + x]
                if (((argb ushr 24) and 0xff) > 24) totalOpaque++
                val tone = classifyCheckerTone(argb)
                if (tone == 1) totalGray++ else if (tone == 2) totalWhite++

                if (tone == curTone) {
                    curRunLen++
                } else {
                    if (curTone != 0 &&
                        prevTone != 0 &&
                        curTone != prevTone &&
                        curRunLen in 2..48 &&
                        prevRunLen in 2..48
                    ) {
                        transitions++
                    }
                    if (curTone != 0) {
                        prevTone = curTone
                        prevRunLen = curRunLen
                    } else if (tone == 0) {
                        prevTone = 0
                        prevRunLen = 0
                    }
                    curTone = tone
                    curRunLen = 1
                }
            }
            if (curTone != 0 &&
                prevTone != 0 &&
                curTone != prevTone &&
                curRunLen in 2..48 &&
                prevRunLen in 2..48
            ) {
                transitions++
            }
            if (transitions >= 3) {
                alternatingRows++
                if (y < 4 || y >= h - 4) borderAlternatingLines++
            }
            y += rowStep
        }

        var alternatingCols = 0
        var singleFlipCols = 0
        var x = 0
        while (x < w) {
            var prevTone = 0
            var prevRunLen = 0
            var curTone = 0
            var curRunLen = 0
            var transitions = 0

            for (yy in 0 until h) {
                val tone = classifyCheckerTone(pixels[yy * w + x])
                if (tone == curTone) {
                    curRunLen++
                } else {
                    if (curTone != 0 &&
                        prevTone != 0 &&
                        curTone != prevTone &&
                        curRunLen in 2..48 &&
                        prevRunLen in 2..48
                    ) {
                        transitions++
                    }
                    if (curTone != 0) {
                        prevTone = curTone
                        prevRunLen = curRunLen
                    } else if (tone == 0) {
                        prevTone = 0
                        prevRunLen = 0
                    }
                    curTone = tone
                    curRunLen = 1
                }
            }
            if (curTone != 0 &&
                prevTone != 0 &&
                curTone != prevTone &&
                curRunLen in 2..48 &&
                prevRunLen in 2..48
            ) {
                transitions++
            }
            if (transitions >= 2) {
                alternatingCols++
                if (x < 4 || x >= w - 4) borderAlternatingLines++
            } else if (transitions >= 1) {
                singleFlipCols++
            }
            x += colStep
        }

        if (borderAlternatingLines >= 2 && totalGray >= 16 && totalWhite >= 16) {
            return true
        }
        if (totalGray < 24 || totalWhite < 24 || totalOpaque <= 0) {
            return false
        }
        val balance = minOf(totalGray, totalWhite) / maxOf(totalGray, totalWhite).toFloat()
        val checkerShare = (totalGray + totalWhite) / totalOpaque.toFloat()
        if (alternatingRows >= 3 &&
            alternatingCols >= 3 &&
            balance >= 0.20f &&
            checkerShare >= 0.20f
        ) {
            return true
        }
        return alternatingRows >= 6 &&
            (alternatingCols + singleFlipCols) >= 6 &&
            balance >= 0.30f &&
            checkerShare >= 0.45f
    }

    @JvmStatic
    fun isDarkInkPixels(pixels: IntArray?, w: Int, h: Int): Boolean {
        if (pixels == null || w <= 0 || h <= 0 || pixels.size < w * h) return false
        var opaqueCount = 0
        var lumaSum = 0.0
        val step = if (w * h > 160_000) 2 else 1
        var y = 0
        while (y < h) {
            val row = y * w
            var x = 0
            while (x < w) {
                val argb = pixels[row + x]
                val alpha = (argb ushr 24) and 0xff
                if (alpha > 80) {
                    val r = (argb ushr 16) and 0xff
                    val g = (argb ushr 8) and 0xff
                    val b = argb and 0xff
                    lumaSum += (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
                    opaqueCount++
                }
                x += step
            }
            y += step
        }
        return opaqueCount > 0 && (lumaSum / opaqueCount) < TvClearLogoResolver.DARK_INK_LUMA_THRESHOLD
    }

    @JvmStatic
    fun isAllowedArtworkCdnHost(rawUrl: String?): Boolean {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false
        return try {
            val host = URL(rawUrl.trim()).host ?: return false
            val lower = host.lowercase(Locale.ROOT)
            lower == "tse1-mm.cn.bing.net" ||
                lower == "tse2-mm.cn.bing.net" ||
                lower == "tse3-mm.cn.bing.net" ||
                lower == "tse4-mm.cn.bing.net" ||
                lower == "img1.doubanio.com" ||
                lower == "img2.doubanio.com" ||
                lower == "img3.doubanio.com" ||
                lower == "i0.hdslb.com" ||
                lower == "i1.hdslb.com" ||
                lower == "i2.hdslb.com" ||
                lower == "lain.bgm.tv" ||
                lower == "image.tmdb.org"
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun isPersonOrAvatarImageUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrEmpty()) return false
        val lower = rawUrl.trim().lowercase(Locale.ROOT)
        return lower.contains("/view/personage/") ||
            lower.contains("/personage/") ||
            lower.contains("/view/celebrity/") ||
            lower.contains("/celebrity/") ||
            lower.contains("/avatar/") ||
            lower.contains("/icon/u") ||
            lower.contains("lain.bgm.tv/pic/crt/") ||
            lower.contains("lain.bgm.tv/pic/user/") ||
            lower.contains("huya.com") ||
            lower.contains("douyucdn.cn")
    }

    @JvmStatic
    fun normalizeCandidateImageUrl(rawUrl: String?): String {
        if (rawUrl == null) return ""
        var url = rawUrl.trim().replace("\\/", "/")
        if (url.isEmpty()) return ""
        if (url.startsWith("//")) url = "https:$url"
        if (url.contains("img9.doubanio.com")) {
            url = url.replace("img9.doubanio.com", "img3.doubanio.com")
        }
        return url
    }

    @JvmStatic
    fun parseBingClearLogoCandidates(
        html: String?,
        targetTitle: String?,
        allowEnglish: Boolean,
        simplifiedOnly: Boolean,
    ): List<String> {
        val out = ArrayList<String>()
        if (html.isNullOrEmpty() || targetTitle == null || targetTitle.trim().isEmpty()) {
            return out
        }
        val cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(targetTitle)
        if (cleanTitle.isEmpty()) return out
        val normTarget = ImmersivePoster.normalizeForStrictCompare(cleanTitle)
        val strippedBase = TvTmdbArtworkClient.stripSeasonQualifier(cleanTitle)
        val normBase = ImmersivePoster.normalizeForStrictCompare(strippedBase)
        if (normTarget.isEmpty() && normBase.isEmpty()) return out

        val simplified = LinkedHashSet<String>()
        val prioritized = LinkedHashSet<String>()
        val secondary = LinkedHashSet<String>()

        val cm = BING_CARD_ATTR_PATTERN.matcher(html)
        while (cm.find()) {
            val cardAttr = cm.group(1) ?: cm.group(2) ?: cm.group(3)
            if (cardAttr.isNullOrEmpty()) continue

            val caption = extractBingAttrField(cardAttr, BING_T_ESCAPED_PATTERN, BING_T_RAW_PATTERN)
            if (caption.isEmpty()) continue
            if (!matchesClearLogoCaption(caption, cleanTitle, normTarget, normBase, allowEnglish)) {
                continue
            }
            val explicitlySimplified =
                SIMPLIFIED_LOGO
                    .matcher(KinoScraperTextNormalizer.removeCaseInsensitiveLiteral(caption, cleanTitle))
                    .find() &&
                    !KinoScraperTextNormalizer.TRADITIONAL_LOGO_PAT.matcher(caption).find()
            if (simplifiedOnly && !explicitlySimplified) continue

            val rawMurl =
                normalizeCandidateImageUrl(
                    extractBingAttrField(cardAttr, BING_MURL_ESCAPED_PATTERN, BING_MURL_RAW_PATTERN),
                )
            if (rawMurl.isNotEmpty() && isPersonOrAvatarImageUrl(rawMurl)) {
                continue
            }

            val hasLogoHint = LOGO_HINT_PATTERN.matcher(caption).find()
            val bucket =
                when {
                    explicitlySimplified -> simplified
                    hasLogoHint -> prioritized
                    else -> secondary
                }

            if (rawMurl.isNotEmpty() &&
                !rawMurl.lowercase(Locale.ROOT).endsWith(".svg") &&
                isAllowedArtworkCdnHost(rawMurl)
            ) {
                bucket.add(rawMurl)
            }

            val oipMatcher = BING_OIP_PATTERN.matcher(cardAttr)
            if (oipMatcher.find()) {
                val fullId = oipMatcher.group(0)
                val coreId = oipMatcher.group(1)
                if (coreId != null && !PORTRAIT_OIP_SUFFIX.matcher(coreId).find()) {
                    bucket.add("https://tse1-mm.cn.bing.net/th/id/$fullId?o=7&pid=1.7")
                }
            }
        }

        val merged = LinkedHashSet<String>()
        merged.addAll(simplified)
        merged.addAll(prioritized)
        merged.addAll(secondary)
        for (u in merged) {
            out.add(u)
            if (out.size >= 12) break
        }
        return out
    }

    private fun extractBingAttrField(cardAttr: String, escaped: Pattern, raw: Pattern): String {
        var m = escaped.matcher(cardAttr)
        if (m.find()) {
            return unescapeHtmlBasic(m.group(1))
        }
        m = raw.matcher(cardAttr)
        if (m.find()) {
            return unescapeHtmlBasic(m.group(1))
        }
        return ""
    }

    private fun unescapeHtmlBasic(raw: String?): String {
        if (raw == null) return ""
        return KinoScraperTextNormalizer.stripAsciiControl(
            raw.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">"),
        ).trim()
    }

    @JvmStatic
    fun matchesClearLogoCaption(
        caption: String?,
        cleanTitle: String,
        normTarget: String,
        normBase: String,
        allowEnglish: Boolean,
    ): Boolean {
        if (caption == null || caption.trim().isEmpty()) return false
        val cap = caption.trim()
        if (REJECTED_WATERMARK_PATTERN.matcher(cap).find()) {
            return false
        }
        val description = KinoScraperTextNormalizer.removeCaseInsensitiveLiteral(cap, cleanTitle)
        if (OTHER_LANGUAGE_LOGO.matcher(description).find()) return false
        if (!allowEnglish &&
            (ENGLISH_LOGO.matcher(description).find() ||
                !(CHINESE_LOGO.matcher(description).find() ||
                    (TvTmdbArtworkClient.containsCjk(cleanTitle) &&
                        cap.contains("《$cleanTitle》") &&
                        TITLE_LETTERING.matcher(description).find())))
        ) {
            return false
        }
        val normCap = ImmersivePoster.normalizeForStrictCompare(cap)
        if (normCap.isEmpty()) return false

        val titleMatch =
            (normTarget.isNotEmpty() && normCap.contains(normTarget)) ||
                (normBase.isNotEmpty() && normBase.length >= 2 && normCap.contains(normBase))
        if (!titleMatch) {
            return false
        }

        val qm = BOOK_QUOTE_PATTERN.matcher(cap)
        var hasAnyQuote = false
        var matchedQuote = false
        val shortTitle = normTarget.length <= 3
        while (qm.find()) {
            val qt = qm.group(1)
            if (qt == null || qt.trim().isEmpty()) continue
            hasAnyQuote = true
            val normQt = ImmersivePoster.normalizeForStrictCompare(qt)
            val normQtBase =
                ImmersivePoster.normalizeForStrictCompare(
                    TvTmdbArtworkClient.stripSeasonQualifier(qt),
                )
            if (shortTitle) {
                if ((normTarget.isNotEmpty() && (normQt == normTarget || normQtBase == normTarget)) ||
                    (normBase.isNotEmpty() &&
                        normBase.length >= 2 &&
                        (normQt == normBase || normQtBase == normBase))
                ) {
                    matchedQuote = true
                    break
                }
            } else if ((normTarget.isNotEmpty() &&
                    (normQt == normTarget ||
                        normQt.contains(normTarget) ||
                        normTarget.contains(normQt))) ||
                (normBase.isNotEmpty() &&
                    normBase.length >= 2 &&
                    (normQt == normBase ||
                        normQt.contains(normBase) ||
                        normBase.contains(normQt)))
            ) {
                matchedQuote = true
                break
            }
        }
        if (hasAnyQuote && !matchedQuote) {
            return false
        }

        if (cleanTitle.length <= 2) {
            val quoted =
                cap.contains("《$cleanTitle》") ||
                    cap.contains("「$cleanTitle」") ||
                    cap.contains("【$cleanTitle】") ||
                    cap.contains("\"$cleanTitle\"")
            val hasLogoOrWorkCtx =
                LOGO_HINT_PATTERN.matcher(cap).find() ||
                    cap.contains("电影") ||
                    cap.contains("电视") ||
                    cap.contains("剧") ||
                    cap.contains("动漫") ||
                    cap.contains("动画")
            if (!quoted && !hasLogoOrWorkCtx) return false
        }
        return true
    }
}
