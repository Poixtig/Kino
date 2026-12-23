// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.glass

import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

/** CPU counterpart of Glasswork glass.css, lens.js and adapt.js (MIT, see notices). */
object GlassworkMaterial {
    const val DARK_TINT: Int = 0xff1e1e22.toInt()
    const val DARK_INK: Int = 0xffd1d1da.toInt()
    private val LINEAR = DoubleArray(256) { i ->
        val c = i / 255.0
        if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    @JvmStatic
    fun luminance(color: Int): Double {
        return 0.2126 * LINEAR[(color shr 16) and 255] +
            0.7152 * LINEAR[(color shr 8) and 255] +
            0.0722 * LINEAR[color and 255]
    }

    @JvmStatic
    fun contrast(a: Int, b: Int): Double {
        val x = luminance(a)
        val y = luminance(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    private fun clamp(v: Double, minVal: Double, maxVal: Double): Double = max(minVal, min(maxVal, v))

    private fun channel(v: Double): Int = clamp(v, 0.0, 255.0).roundToInt()

    private fun smooth(xIn: Double): Double {
        val x = clamp(xIn, 0.0, 1.0)
        return x * x * (3.0 - 2.0 * x)
    }

    private fun rgb(r: Double, g: Double, b: Double): Int {
        return (0xff000000.toInt()) or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    private fun mix(a: Int, b: Int, alpha: Double): Int {
        return rgb(
            ((a shr 16) and 255) * (1.0 - alpha) + ((b shr 16) and 255) * alpha,
            ((a shr 8) and 255) * (1.0 - alpha) + ((b shr 8) and 255) * alpha,
            (a and 255) * (1.0 - alpha) + (b and 255) * alpha,
        )
    }

    /** Returns an opaque, bounded-size material image; the UI clips its existing round shape. */
    @JvmStatic
    fun render(
        scene: IntArray,
        width: Int,
        height: Int,
        radius: Float,
        pixelsPerDp: Float,
        dark: Boolean,
    ): IntArray {
        if (width <= 0 ||
            height <= 0 ||
            width * height.toLong() > 65536L ||
            scene.size != width * height
        ) {
            throw IllegalArgumentException("Glasswork capture dimensions exceed budget")
        }
        com.poixtig.kino.media.KinoPixelNativeBridge
            .tryRenderGlasswork(scene, width, height, radius, pixelsPerDp, dark)
            ?.let { return it }
        val samples = DoubleArray(15)
        var red = 0.0
        var green = 0.0
        var blue = 0.0
        for (y in 0 until 3) {
            for (x in 0 until 5) {
                val c = scene[
                    min(height - 1, (height * (0.24 + 0.26 * y)).toInt()) * width +
                        min(width - 1, (width * (0.18 + 0.16 * x)).toInt()),
                ]
                red += ((c shr 16) and 255).toDouble()
                green += ((c shr 8) and 255).toDouble()
                blue += (c and 255).toDouble()
                samples[y * 5 + x] =
                    (0.299 * ((c shr 16) and 255) + 0.587 * ((c shr 8) and 255) + 0.114 * (c and 255)) / 255.0
            }
        }
        Arrays.sort(samples)
        var mean = 0.0
        for (i in 2 until 13) mean += samples[i] / 11.0
        val texture = samples[14] - samples[0]
        val chroma = (max(red, max(green, blue)) - min(red, min(green, blue))) / (15.0 * 255.0)
        val near = if (dark) smooth((mean - 0.12) / 0.4) else smooth((0.8 - mean) / 0.35)
        val density = clamp(near * 0.55 + texture * 0.7 + chroma * 0.3, 0.0, 1.0)
        val saturation = (if (dark) 1.6 else 1.8) * clamp(1.0 - chroma * 0.75, 0.45, 1.0)
        val brightness = if (dark) 0.8 else 1.06
        val blurred = blur(scene, width, height, max(0.35, 2.0 * pixelsPerDp))
        val output = IntArray(scene.size)
        val halfW = width / 2.0
        val halfH = height / 2.0
        val corner = min(radius.toDouble(), min(halfW, halfH))
        val rim = max(1.0, min(40.0 * pixelsPerDp, min(width, height) / 3.5))
        var brightest = 0
        var darkest = 255
        for (y in 0 until height) {
            for (x in 0 until width) {
                val lx = x + 0.5 - halfW
                val ly = y + 0.5 - halfH
                val qx = abs(lx) - halfW + corner
                val qy = abs(ly) - halfH + corner
                val ax = max(qx, 0.0)
                val ay = max(qy, 0.0)
                val length = sqrt(ax * ax + ay * ay)
                val depth = corner - length - min(max(qx, qy), 0.0)
                val nx = if (length > 0.0) ax / length else if (qx > qy) 1.0 else 0.0
                val ny = if (length > 0.0) ay / length else if (qx > qy) 0.0 else 1.0
                val bend = rim * 1.1 * clamp(1.0 - depth / rim, 0.0, 1.0).pow(2.6)
                val dx = -sign(lx) * nx * bend
                val dy = -sign(ly) * ny * bend
                val r = sample(blurred, width, height, x + dx * 1.15, y + dy * 1.15, 16)
                val g = sample(blurred, width, height, x + dx, y + dy, 8)
                val b = sample(blurred, width, height, x + dx * 0.85, y + dy * 0.85, 0)
                val l = 0.213 * r + 0.715 * g + 0.072 * b
                val color = rgb(
                    (l + (r - l) * saturation) * brightness,
                    (l + (g - l) * saturation) * brightness,
                    (l + (b - l) * saturation) * brightness,
                )
                output[y * width + x] = color
                var shift = 0
                while (shift <= 16) {
                    val c = (color shr shift) and 255
                    brightest = max(brightest, c)
                    darkest = min(darkest, c)
                    shift += 8
                }
            }
        }
        val tint = if (dark) DARK_TINT else 0xffffffff.toInt()
        val ink = if (dark) DARK_INK else 0xff1d1d1f.toInt()
        val worst = if (dark) rgb(brightest.toDouble(), brightest.toDouble(), brightest.toDouble())
        else rgb(darkest.toDouble(), darkest.toDouble(), darkest.toDouble())
        var alpha = if (dark) 0.16 + 0.22 * density else 0.06 + 0.16 * density
        if (contrast(ink, mix(worst, tint, alpha)) < 4.5) {
            var low = alpha
            var high = 0.9
            for (i in 0 until 16) {
                val mid = (low + high) / 2.0
                if (contrast(ink, mix(worst, tint, mid)) >= 4.5) high = mid else low = mid
            }
            alpha = high
        }
        for (i in output.indices) output[i] = mix(output[i], tint, alpha)
        return output
    }

    private fun sample(pixels: IntArray, w: Int, h: Int, xIn: Double, yIn: Double, channel: Int): Double {
        val x = clamp(xIn, 0.0, (w - 1).toDouble())
        val y = clamp(yIn, 0.0, (h - 1).toDouble())
        val x0 = x.toInt()
        val y0 = y.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val fx = x - x0
        val fy = y - y0
        val a = ((pixels[y0 * w + x0] shr channel) and 255) * (1.0 - fx) +
            ((pixels[y0 * w + x1] shr channel) and 255) * fx
        val b = ((pixels[y1 * w + x0] shr channel) and 255) * (1.0 - fx) +
            ((pixels[y1 * w + x1] shr channel) and 255) * fx
        return a * (1.0 - fy) + b * fy
    }

    private fun blur(input: IntArray, w: Int, h: Int, sigma: Double): IntArray {
        val radius = min(8, max(1, ceil(sigma * 3.0).toInt()))
        val weights = DoubleArray(radius * 2 + 1)
        var total = 0.0
        for (i in -radius..radius) {
            weights[i + radius] = exp(-i * i / (2.0 * sigma * sigma))
            total += weights[i + radius]
        }
        for (i in weights.indices) weights[i] /= total
        val temp = IntArray(input.size)
        val out = IntArray(input.size)
        for (pass in 0 until 2) {
            val src = if (pass == 0) input else temp
            val dst = if (pass == 0) temp else out
            for (y in 0 until h) {
                for (x in 0 until w) {
                    var r = 0.0
                    var g = 0.0
                    var b = 0.0
                    for (n in -radius..radius) {
                        val xx = if (pass == 0) max(0, min(w - 1, x + n)) else x
                        val yy = if (pass == 0) y else max(0, min(h - 1, y + n))
                        val c = src[yy * w + xx]
                        val weight = weights[n + radius]
                        r += ((c shr 16) and 255) * weight
                        g += ((c shr 8) and 255) * weight
                        b += (c and 255) * weight
                    }
                    dst[y * w + x] = rgb(r, g, b)
                }
            }
        }
        return out
    }
}
