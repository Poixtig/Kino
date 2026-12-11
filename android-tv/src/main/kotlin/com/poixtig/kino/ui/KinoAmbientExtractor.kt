package com.poixtig.kino.ui

import android.graphics.Bitmap
import android.graphics.Color
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Shared TV ambient-color and season-metadata engine decoupled from MobileDetailScreen.
 * Uses row-stride bulk pixel sampling to avoid per-pixel JNI overhead on 4K TV posters.
 */
object KinoAmbientExtractor {

    private val PALETTE = intArrayOf(
        0xff1a341e.toInt(), // Deep forest green
        0xff182638.toInt(), // Deep midnight blue
        0xff2a1d33.toInt(), // Deep plum
        0xff2e2118.toInt(), // Deep warm umber
        0xff162e2e.toInt(), // Deep teal
        0xff291c24.toInt(), // Deep burgundy
    )

    private val CLEAN_TAG_PATTERN: Pattern = Pattern.compile(
        "(?i)\\s*[\\[【(（](?:4K|2160P|1080P|720P|HD|BD|国语|粤语|中字|双语|完结|全集)[^\\]】)）]*[\\]】)）]\\s*$"
    )
    private val SEASON_CN_PATTERN: Pattern = Pattern.compile(
        "^(.+?)\\s*(?:[（(\\[【·:：\\-—]\\s*)?第\\s*([一二三四五六七八九十百零两\\d]+)\\s*([季部辑篇])(?:\\s*[)）\\]】])?\\s*$"
    )
    private val SEASON_EN_PATTERN: Pattern = Pattern.compile(
        "(?i)^(.+?)\\s*(?:[（(\\[【·:：\\-—]\\s*)?(?:Season\\s*0*(\\d{1,2})|S0*(\\d{1,2}))(?:\\s*[)）\\]】])?\\s*$"
    )
    private val SEASON_YEAR_PATTERN: Pattern = Pattern.compile(
        "^([\\u4e00-\\u9fa5A-Za-z][\\u4e00-\\u9fa5A-Za-z0-9·\\s]{1,20}?)\\s*(?:[（(\\[【·\\-]\\s*)?(20[123]\\d)\\s*[季期](?:\\s*[)）\\]】])?\\s*$"
    )

    data class SeasonInfo(
        val baseTitle: String,
        val seasonNumber: Int,
        val seasonLabel: String,
        val explicitSeason: Boolean,
    )

    @JvmStatic
    fun defaultAmbientForTitle(title: String?): Int {
        val h = title?.hashCode()?.and(0x7fffffff) ?: 0
        return PALETTE[h % PALETTE.size]
    }

    @JvmStatic
    fun extractAmbientColor(bmp: Bitmap?, fallback: Int): Int {
        if (bmp == null || bmp.isRecycled || bmp.width < 4 || bmp.height < 4) {
            return fallback
        }
        val w = bmp.width
        val h = bmp.height
        val startY = (h * 0.35f).toInt().coerceIn(0, h - 1)
        val stepX = max(1, w / 24)
        val stepY = max(1, (h - startY) / 24)
        val rowPixels = IntArray(w)
        val hsv = FloatArray(3)

        var rSum = 0L
        var gSum = 0L
        var bSum = 0L
        var weightSum = 0L

        var y = startY
        while (y < h) {
            try {
                bmp.getPixels(rowPixels, 0, w, 0, y, w, 1)
            } catch (_: Throwable) {
                return fallback
            }
            var x = 0
            while (x < w) {
                val c = rowPixels[x]
                if (Color.alpha(c) >= 128) {
                    Color.colorToHSV(c, hsv)
                    var weight = 1L + (hsv[1] * 8f).toLong()
                    if (hsv[2] > 0.12f && hsv[2] < 0.92f) weight += 3L
                    rSum += Color.red(c) * weight
                    gSum += Color.green(c) * weight
                    bSum += Color.blue(c) * weight
                    weightSum += weight
                }
                x += stepX
            }
            y += stepY
        }

        if (weightSum <= 0L) return fallback
        val r = (rSum / weightSum).toInt()
        val g = (gSum / weightSum).toInt()
        val b = (bSum / weightSum).toInt()
        Color.RGBToHSV(r, g, b, hsv)
        if (hsv[1] < 0.22f && hsv[1] > 0.04f) {
            hsv[1] = 0.28f
        } else {
            hsv[1] = min(0.65f, hsv[1] * 1.15f)
        }
        hsv[2] = max(0.18f, min(0.28f, hsv[2] * 0.42f))
        return Color.HSVToColor(hsv)
    }

    @JvmStatic
    fun parseChineseNumber(raw: String?): Int {
        if (raw.isNullOrBlank()) return 1
        val s = raw.trim()
        s.toIntOrNull()?.let { return max(1, it) }
        val digits = "零一二三四五六七八九"
        if (s == "十") return 10
        if (s.startsWith("十")) {
            val tail = digits.indexOf(s.getOrElse(1) { '零' })
            return 10 + max(0, tail)
        }
        var acc = 0
        for (c in s) {
            if (c == '十') {
                acc = if (acc == 0) 10 else acc * 10
                continue
            }
            val idx = if (c == '两') 2 else digits.indexOf(c)
            if (idx >= 0) acc = acc * 10 + idx
        }
        return if (acc > 0) acc else 1
    }

    @JvmStatic
    fun parseSeasonMeta(rawTitle: String?): SeasonInfo {
        var t = rawTitle?.trim().orEmpty()
        t = CLEAN_TAG_PATTERN.matcher(t).replaceAll("").trim()
        if (t.isEmpty() && rawTitle != null) t = rawTitle.trim()

        val m1 = SEASON_CN_PATTERN.matcher(t)
        if (m1.matches()) {
            val base = m1.group(1)?.trim().orEmpty()
            val num = parseChineseNumber(m1.group(2))
            val unit = m1.group(3) ?: "季"
            if (base.isNotEmpty()) {
                return SeasonInfo(base, num, "第 $num $unit", true)
            }
        }

        val m2 = SEASON_EN_PATTERN.matcher(t)
        if (m2.matches()) {
            val base = m2.group(1)?.trim().orEmpty()
            val numStr = m2.group(2) ?: m2.group(3)
            val num = parseChineseNumber(numStr)
            if (base.isNotEmpty()) {
                return SeasonInfo(base, num, "第 $num 季", true)
            }
        }

        val m3 = SEASON_YEAR_PATTERN.matcher(t)
        if (m3.matches()) {
            val base = m3.group(1)?.trim().orEmpty()
            val yr = parseChineseNumber(m3.group(2))
            if (base.isNotEmpty()) {
                return SeasonInfo(base, yr, "$yr 季", true)
            }
        }

        return SeasonInfo(t, 1, "第 1 季", false)
    }
}
