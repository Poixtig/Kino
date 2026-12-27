// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import android.graphics.Bitmap
import android.graphics.Color
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min

/**
 * Shared TV ambient-color and season-metadata engine for Android TV detail and poster surfaces.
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
        val stepX = max(1, w / 28)
        val stepY = max(1, h / 28)
        val rowPixels = IntArray(w)
        val startY = (h * 0.12f).toInt().coerceIn(0, h - 1)
        val endY = (h * 0.94f).toInt().coerceIn(startY + 1, h)
        val estCols = (w + stepX - 1) / stepX
        val estRows = (endY - startY + stepY - 1) / stepY
        val sampled = IntArray(estCols * estRows)
        var sCount = 0
        var sy = startY
        while (sy < endY) {
            try {
                bmp.getPixels(rowPixels, 0, w, 0, sy, w, 1)
            } catch (_: Throwable) {
                return fallback
            }
            var sx = 0
            while (sx < w && sCount < sampled.size) {
                sampled[sCount++] = rowPixels[sx]
                sx += stepX
            }
            sy += stepY
        }
        if (sCount == 0) return fallback
        val compactSamples = if (sCount == sampled.size) sampled else sampled.copyOf(sCount)
        com.poixtig.kino.media.KinoPixelNativeBridge
            .tryExtractAmbientColor(compactSamples, fallback)
            ?.let { return it }

        val hsv = FloatArray(3)

        // Melo-inspired 24-hue-bucket dominant color extraction (instant, accurate static cinema tint)
        val buckets = 24
        val bucketWeight = FloatArray(buckets)
        val bucketR = FloatArray(buckets)
        val bucketG = FloatArray(buckets)
        val bucketB = FloatArray(buckets)
        var neutralR = 0f
        var neutralG = 0f
        var neutralB = 0f
        var neutralW = 0f

        var idxSample = 0
        while (idxSample < sCount) {
            run {
                val c = compactSamples[idxSample]
                if (Color.alpha(c) >= 180) {
                    val r = Color.red(c)
                    val g = Color.green(c)
                    val b = Color.blue(c)
                    Color.RGBToHSV(r, g, b, hsv)
                    val sat = hsv[1]
                    val value = hsv[2]
                    if (value > 0.08f && value < 0.94f) {
                        if (sat >= 0.14f) {
                            val idx = ((hsv[0] / 15f).toInt().coerceIn(0, buckets - 1))
                            val weight = (0.35f + sat * 2.4f) * (0.4f + (1f - kotlin.math.abs(value - 0.52f)))
                            bucketWeight[idx] += weight
                            bucketR[idx] += r * weight
                            bucketG[idx] += g * weight
                            bucketB[idx] += b * weight
                        } else {
                            neutralR += r
                            neutralG += g
                            neutralB += b
                            neutralW += 1f
                        }
                    }
                }
            }
            idxSample += 1
        }

        var bestIdx = -1
        var bestWeight = 0f
        for (i in 0 until buckets) {
            if (bucketWeight[i] > bestWeight) {
                bestWeight = bucketWeight[i]
                bestIdx = i
            }
        }
        val rr: Int
        val gg: Int
        val bb: Int
        if (bestIdx >= 0 && bestWeight > 0.5f) {
            rr = (bucketR[bestIdx] / bestWeight).toInt().coerceIn(0, 255)
            gg = (bucketG[bestIdx] / bestWeight).toInt().coerceIn(0, 255)
            bb = (bucketB[bestIdx] / bestWeight).toInt().coerceIn(0, 255)
        } else if (neutralW > 0f) {
            rr = (neutralR / neutralW).toInt().coerceIn(0, 255)
            gg = (neutralG / neutralW).toInt().coerceIn(0, 255)
            bb = (neutralB / neutralW).toInt().coerceIn(0, 255)
        } else {
            return fallback
        }
        Color.RGBToHSV(rr, gg, bb, hsv)
        hsv[1] = if (hsv[1] < 0.08f) hsv[1] else max(0.24f, min(0.52f, hsv[1] * 0.92f))
        hsv[2] = max(0.14f, min(0.22f, hsv[2] * 0.36f))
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
