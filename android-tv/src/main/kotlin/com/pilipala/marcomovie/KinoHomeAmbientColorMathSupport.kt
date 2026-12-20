// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.roundToInt

internal object KinoHomeAmbientColorMathSupport {
    private const val FALLBACK_LEFT = 0xff1e4d7a.toInt()
    private const val FALLBACK_RIGHT = 0xff3b3268.toInt()

    @JvmStatic
    fun computeScrollReveal(scrollY: Int, heroHeightPx: Int): Float {
        if (heroHeightPx <= 0) return 1f
        val start = heroHeightPx * 0.12f
        val end = heroHeightPx * 0.82f
        if (scrollY <= start) return 0.68f
        if (scrollY >= end) return 1f
        val t = (scrollY - start) / (end - start)
        val smooth = t * t * (3f - 2f * t)
        return 0.68f + 0.32f * smooth
    }

    @JvmStatic
    fun softenAccentForGlow(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 1.12f).coerceIn(0.38f, 0.92f)
        hsv[2] = (hsv[2] * 1.15f).coerceIn(0.52f, 0.84f)
        return Color.HSVToColor(hsv)
    }

    @JvmStatic
    fun harmonizeSecondary(primary: Int, secondary: Int): Int {
        val h1 = FloatArray(3)
        val h2 = FloatArray(3)
        Color.colorToHSV(primary, h1)
        Color.colorToHSV(secondary, h2)
        var diff = abs(h1[0] - h2[0])
        if (diff > 180f) diff = 360f - diff
        if (diff < 26f) {
            h2[0] = (h1[0] + 36f) % 360f
            h2[1] = h2[1].coerceIn(0.46f, 0.92f)
            h2[2] = (h1[2] * 0.94f).coerceIn(0.54f, 0.82f)
            return Color.HSVToColor(h2)
        }
        return secondary
    }

    @JvmStatic
    fun deriveTertiary(primary: Int, secondary: Int): Int {
        val blended = mix(primary, secondary, 0.5f)
        val hsv = FloatArray(3)
        Color.colorToHSV(blended, hsv)
        hsv[0] = (hsv[0] + 332f) % 360f
        hsv[1] = (hsv[1] * 1.08f).coerceIn(0.48f, 0.94f)
        hsv[2] = (hsv[2] * 1.04f).coerceIn(0.56f, 0.86f)
        return Color.HSVToColor(hsv)
    }

    @JvmStatic
    fun sampleDominantBand(
        bitmap: Bitmap,
        side: Int,
        yStartFrac: Float,
        yEndFrac: Float,
        rows: Int,
    ): Int {
        val half = if (side == 0) 0 else 1
        val bw = bitmap.width
        val bh = bitmap.height
        if (bw <= 0 || bh <= 0) return if (half == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        val binW = DoubleArray(12)
        val binR = DoubleArray(12)
        val binG = DoubleArray(12)
        val binB = DoubleArray(12)
        var neutralR = 0.0
        var neutralG = 0.0
        var neutralB = 0.0
        var neutralW = 0.0
        val hsv = FloatArray(3)
        val yStart = (bh * yStartFrac).roundToInt().coerceIn(0, bh - 1)
        val yEnd = (bh * yEndFrac).roundToInt().coerceIn(yStart + 1, bh)
        val bandH = maxOf(1, yEnd - yStart)
        val xMargin = maxOf(0, bw / 24)
        val xSpan = maxOf(1, bw / 2 - xMargin)
        val xBase = if (half == 0) xMargin else bw / 2
        for (y in 0 until rows) {
            val py = minOf(bh - 1, yStart + (y * 2 + 1) * bandH / (rows * 2))
            for (x in 0 until 14) {
                val px = minOf(bw - 1, xBase + (x * 2 + 1) * xSpan / 28)
                val c = bitmap.getPixel(px, py)
                if (Color.alpha(c) < 160) continue
                Color.colorToHSV(c, hsv)
                val h = hsv[0]
                val s = hsv[1]
                val v = hsv[2]
                if (v < 0.09f || (v > 0.95f && s < 0.12f)) continue
                if (s < 0.14f) {
                    val nw = 0.2 + (1.0 - abs(v - 0.45)) * 0.4
                    neutralR += Color.red(c) * nw
                    neutralG += Color.green(c) * nw
                    neutralB += Color.blue(c) * nw
                    neutralW += nw
                    continue
                }
                var bin = ((h / 30f).toInt()) % 12
                if (bin < 0) bin += 12
                val midLum = maxOf(0.25, 1.0 - abs(v - 0.52) * 0.85)
                val w = (0.15 + s * s * 3.2) * midLum
                binW[bin] += w
                binR[bin] += Color.red(c) * w
                binG[bin] += Color.green(c) * w
                binB[bin] += Color.blue(c) * w
            }
        }
        var bestBin = -1
        var bestScore = 0.0
        for (i in 0 until 12) {
            val cluster = binW[i] + 0.35 * binW[(i + 11) % 12] + 0.35 * binW[(i + 1) % 12]
            if (cluster > bestScore) {
                bestScore = cluster
                bestBin = i
            }
        }
        val rSum: Double
        val gSum: Double
        val bSum: Double
        val wSum: Double
        if (bestBin >= 0 && binW[bestBin] > 0.05) {
            val prev = (bestBin + 11) % 12
            val next = (bestBin + 1) % 12
            rSum = binR[bestBin] + binR[prev] * 0.45 + binR[next] * 0.45
            gSum = binG[bestBin] + binG[prev] * 0.45 + binG[next] * 0.45
            bSum = binB[bestBin] + binB[prev] * 0.45 + binB[next] * 0.45
            wSum = binW[bestBin] + binW[prev] * 0.45 + binW[next] * 0.45
        } else if (neutralW > 0.0) {
            rSum = neutralR
            gSum = neutralG
            bSum = neutralB
            wSum = neutralW
        } else {
            return if (half == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        }
        Color.colorToHSV(
            Color.rgb(
                minOf(255, (rSum / wSum).toInt()),
                minOf(255, (gSum / wSum).toInt()),
                minOf(255, (bSum / wSum).toInt()),
            ),
            hsv,
        )
        if (hsv[1] > 0.08f) {
            hsv[1] = (hsv[1] * 1.08f).coerceIn(0.28f, 0.78f)
        }
        val maxV = if (hsv[1] < 0.38f) 0.44f else 0.54f
        hsv[2] = (0.30f + hsv[2] * 0.28f).coerceIn(0.30f, maxV)
        return Color.HSVToColor(hsv)
    }

    @JvmStatic
    fun sample(bitmap: Bitmap?, side: Int): Int {
        if (bitmap == null || bitmap.isRecycled) {
            return if (side == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        }
        return try {
            sampleDominantBand(bitmap, side, 0.08f, 0.92f, 18)
        } catch (_: Throwable) {
            if (side == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        }
    }

    @JvmStatic
    fun sampleHeroBottomEdge(bitmap: Bitmap?, side: Int): Int {
        val half = if (side == 0) 0 else 1
        if (bitmap == null || bitmap.isRecycled) {
            return if (half == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        }
        return try {
            sampleDominantBand(bitmap, half, 0.52f, 0.95f, 14)
        } catch (_: Throwable) {
            if (half == 0) FALLBACK_LEFT else FALLBACK_RIGHT
        }
    }

    @JvmStatic
    fun mix(from: Int, to: Int, f: Float): Int {
        val t = f.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(from) + (Color.red(to) - Color.red(from)) * t).roundToInt(),
            (Color.green(from) + (Color.green(to) - Color.green(from)) * t).roundToInt(),
            (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).roundToInt(),
        )
    }

    @JvmStatic
    fun cubicEaseOut(t: Float): Float {
        val x = t.coerceIn(0f, 1f)
        return x * x * x * (x * (x * 6f - 15f) + 10f)
    }
}
