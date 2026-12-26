// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.glass

import com.poixtig.kino.media.KinoPixelNativeBridge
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

/**
 * Software liquid-glass material synthesizer with edge chromatic refraction and
 * adaptive WCAG >= 4.5 contrast tinting. Implements the Glasswork optical model
 * (MIT-licensed reference algorithm; see THIRD_PARTY_NOTICES.md).
 */
object GlassworkMaterial {
    const val DARK_TINT: Int = 0xff1e1e22.toInt()
    const val DARK_INK: Int = 0xffd1d1da.toInt()

    private const val LIGHT_TINT: Int = 0xffffffff.toInt()
    private const val LIGHT_INK: Int = 0xff1d1d1f.toInt()
    private const val MAX_PIXEL_BUDGET: Long = 65_536L
    private const val MIN_WCAG_CONTRAST: Double = 4.5

    private val SRGB_TO_LINEAR = DoubleArray(256) { level ->
        val normalized = level / 255.0
        if (normalized <= 0.03928) {
            normalized / 12.92
        } else {
            ((normalized + 0.055) / 1.055).pow(2.4)
        }
    }

    @JvmStatic
    fun luminance(color: Int): Double {
        val r = SRGB_TO_LINEAR[(color ushr 16) and 0xff]
        val g = SRGB_TO_LINEAR[(color ushr 8) and 0xff]
        val b = SRGB_TO_LINEAR[color and 0xff]
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    @JvmStatic
    fun contrast(a: Int, b: Int): Double {
        val la = luminance(a)
        val lb = luminance(b)
        val lighter = max(la, lb)
        val darker = min(la, lb)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /**
     * Synthesizes an opaque ARGB surface buffer matching the requested bounds.
     * Delegates to the native Rust pixel kernel when available, falling back to
     * the pure-Kotlin separable Gaussian + SDF lens refraction pass.
     */
    @JvmStatic
    fun render(
        scene: IntArray,
        width: Int,
        height: Int,
        radius: Float,
        pixelsPerDp: Float,
        dark: Boolean,
    ): IntArray {
        val pixelCount = width.toLong() * height.toLong()
        if (width <= 0 || height <= 0 || pixelCount > MAX_PIXEL_BUDGET || scene.size != width * height) {
            throw IllegalArgumentException("Glasswork capture dimensions exceed budget")
        }

        KinoPixelNativeBridge
            .tryRenderGlasswork(scene, width, height, radius, pixelsPerDp, dark)
            ?.let { return it }

        val stats = analyzeBackdrop(scene, width, height, dark)
        val blurred = separableGaussianBlur(scene, width, height, max(0.35, 2.0 * pixelsPerDp))
        val refracted = IntArray(scene.size)

        val halfW = width * 0.5
        val halfH = height * 0.5
        val cornerRadius = min(radius.toDouble(), min(halfW, halfH))
        val rimWidth = max(1.0, min(40.0 * pixelsPerDp, min(width, height) / 3.5))

        var maxChannel = 0
        var minChannel = 255

        for (y in 0 until height) {
            val ly = y + 0.5 - halfH
            val qy = abs(ly) - halfH + cornerRadius
            val ay = max(qy, 0.0)
            val signY = sign(ly)

            for (x in 0 until width) {
                val lx = x + 0.5 - halfW
                val qx = abs(lx) - halfW + cornerRadius
                val ax = max(qx, 0.0)

                val cornerDist = sqrt(ax * ax + ay * ay)
                val edgeDepth = cornerRadius - cornerDist - min(max(qx, qy), 0.0)
                val nx = if (cornerDist > 0.0) ax / cornerDist else if (qx > qy) 1.0 else 0.0
                val ny = if (cornerDist > 0.0) ay / cornerDist else if (qx > qy) 0.0 else 1.0

                val rimFactor = clamp01(1.0 - edgeDepth / rimWidth).pow(2.6)
                val bend = rimWidth * 1.1 * rimFactor
                val dx = -sign(lx) * nx * bend
                val dy = -signY * ny * bend

                val r = bilinearChannel(blurred, width, height, x + dx * 1.15, y + dy * 1.15, 16)
                val g = bilinearChannel(blurred, width, height, x + dx, y + dy, 8)
                val b = bilinearChannel(blurred, width, height, x + dx * 0.85, y + dy * 0.85, 0)

                val luma = 0.213 * r + 0.715 * g + 0.072 * b
                val outR = toByteChannel((luma + (r - luma) * stats.saturation) * stats.brightness)
                val outG = toByteChannel((luma + (g - luma) * stats.saturation) * stats.brightness)
                val outB = toByteChannel((luma + (b - luma) * stats.saturation) * stats.brightness)

                refracted[y * width + x] = packOpaqueRgb(outR, outG, outB)
                maxChannel = max(maxChannel, max(outR, max(outG, outB)))
                minChannel = min(minChannel, min(outR, min(outG, outB)))
            }
        }

        val tintColor = if (dark) DARK_TINT else LIGHT_TINT
        val inkColor = if (dark) DARK_INK else LIGHT_INK
        val extremeColor = if (dark) {
            packOpaqueRgb(maxChannel, maxChannel, maxChannel)
        } else {
            packOpaqueRgb(minChannel, minChannel, minChannel)
        }

        val baseAlpha = if (dark) 0.16 + 0.22 * stats.density else 0.06 + 0.16 * stats.density
        val finalAlpha = resolveAccessibleAlpha(extremeColor, tintColor, inkColor, baseAlpha)

        for (i in refracted.indices) {
            refracted[i] = blendRgb(refracted[i], tintColor, finalAlpha)
        }
        return refracted
    }

    private data class BackdropMetrics(
        val density: Double,
        val saturation: Double,
        val brightness: Double,
    )

    private fun analyzeBackdrop(scene: IntArray, width: Int, height: Int, dark: Boolean): BackdropMetrics {
        val lumaGrid = DoubleArray(15)
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0

        for (row in 0 until 3) {
            val sy = min(height - 1, (height * (0.24 + 0.26 * row)).toInt())
            val rowOffset = sy * width
            for (col in 0 until 5) {
                val sx = min(width - 1, (width * (0.18 + 0.16 * col)).toInt())
                val pixel = scene[rowOffset + sx]
                val r = (pixel ushr 16) and 0xff
                val g = (pixel ushr 8) and 0xff
                val b = pixel and 0xff
                sumR += r
                sumG += g
                sumB += b
                lumaGrid[row * 5 + col] = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            }
        }

        Arrays.sort(lumaGrid)
        var trimmedMean = 0.0
        for (i in 2 until 13) trimmedMean += lumaGrid[i]
        trimmedMean /= 11.0

        val textureSpread = lumaGrid[14] - lumaGrid[0]
        val chromaSpread = (max(sumR, max(sumG, sumB)) - min(sumR, min(sumG, sumB))) / (15.0 * 255.0)
        val proximity = if (dark) {
            smoothstep((trimmedMean - 0.12) / 0.4)
        } else {
            smoothstep((0.8 - trimmedMean) / 0.35)
        }
        val density = clamp01(proximity * 0.55 + textureSpread * 0.7 + chromaSpread * 0.3)
        val saturation = (if (dark) 1.6 else 1.8) * clampRange(1.0 - chromaSpread * 0.75, 0.45, 1.0)
        val brightness = if (dark) 0.8 else 1.06
        return BackdropMetrics(density, saturation, brightness)
    }

    private fun resolveAccessibleAlpha(
        worstBackdrop: Int,
        tint: Int,
        ink: Int,
        initialAlpha: Double,
    ): Double {
        if (contrast(ink, blendRgb(worstBackdrop, tint, initialAlpha)) >= MIN_WCAG_CONTRAST) {
            return initialAlpha
        }
        var lo = initialAlpha
        var hi = 0.9
        repeat(16) {
            val mid = (lo + hi) * 0.5
            if (contrast(ink, blendRgb(worstBackdrop, tint, mid)) >= MIN_WCAG_CONTRAST) {
                hi = mid
            } else {
                lo = mid
            }
        }
        return hi
    }

    private fun bilinearChannel(
        pixels: IntArray,
        width: Int,
        height: Int,
        xPos: Double,
        yPos: Double,
        shift: Int,
    ): Double {
        val cx = clampRange(xPos, 0.0, (width - 1).toDouble())
        val cy = clampRange(yPos, 0.0, (height - 1).toDouble())
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(width - 1, x0 + 1)
        val y1 = min(height - 1, y0 + 1)
        val fx = cx - x0
        val fy = cy - y0

        val row0 = y0 * width
        val row1 = y1 * width
        val top = ((pixels[row0 + x0] ushr shift) and 0xff) * (1.0 - fx) +
            ((pixels[row0 + x1] ushr shift) and 0xff) * fx
        val bottom = ((pixels[row1 + x0] ushr shift) and 0xff) * (1.0 - fx) +
            ((pixels[row1 + x1] ushr shift) and 0xff) * fx
        return top * (1.0 - fy) + bottom * fy
    }

    private fun separableGaussianBlur(input: IntArray, width: Int, height: Int, sigma: Double): IntArray {
        val radius = min(8, max(1, ceil(sigma * 3.0).toInt()))
        val kernel = DoubleArray(radius * 2 + 1)
        val invTwoSigmaSq = 1.0 / (2.0 * sigma * sigma)
        var weightSum = 0.0
        for (tap in -radius..radius) {
            val w = exp(-(tap * tap) * invTwoSigmaSq)
            kernel[tap + radius] = w
            weightSum += w
        }
        for (i in kernel.indices) kernel[i] /= weightSum

        val horizontal = IntArray(input.size)
        val output = IntArray(input.size)

        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                var accR = 0.0
                var accG = 0.0
                var accB = 0.0
                for (tap in -radius..radius) {
                    val sx = clampInt(x + tap, 0, width - 1)
                    val pixel = input[rowBase + sx]
                    val w = kernel[tap + radius]
                    accR += ((pixel ushr 16) and 0xff) * w
                    accG += ((pixel ushr 8) and 0xff) * w
                    accB += (pixel and 0xff) * w
                }
                horizontal[rowBase + x] = packOpaqueRgb(
                    toByteChannel(accR),
                    toByteChannel(accG),
                    toByteChannel(accB),
                )
            }
        }

        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                var accR = 0.0
                var accG = 0.0
                var accB = 0.0
                for (tap in -radius..radius) {
                    val sy = clampInt(y + tap, 0, height - 1)
                    val pixel = horizontal[sy * width + x]
                    val w = kernel[tap + radius]
                    accR += ((pixel ushr 16) and 0xff) * w
                    accG += ((pixel ushr 8) and 0xff) * w
                    accB += (pixel and 0xff) * w
                }
                output[rowBase + x] = packOpaqueRgb(
                    toByteChannel(accR),
                    toByteChannel(accG),
                    toByteChannel(accB),
                )
            }
        }
        return output
    }

    private fun blendRgb(base: Int, overlay: Int, alpha: Double): Int {
        val inv = 1.0 - alpha
        val r = toByteChannel(((base ushr 16) and 0xff) * inv + ((overlay ushr 16) and 0xff) * alpha)
        val g = toByteChannel(((base ushr 8) and 0xff) * inv + ((overlay ushr 8) and 0xff) * alpha)
        val b = toByteChannel((base and 0xff) * inv + (overlay and 0xff) * alpha)
        return packOpaqueRgb(r, g, b)
    }

    private fun packOpaqueRgb(r: Int, g: Int, b: Int): Int =
        (0xff000000.toInt()) or (r shl 16) or (g shl 8) or b

    private fun toByteChannel(value: Double): Int = clampRange(value, 0.0, 255.0).roundToInt()

    private fun clampRange(value: Double, minVal: Double, maxVal: Double): Double =
        max(minVal, min(maxVal, value))

    private fun clamp01(value: Double): Double = clampRange(value, 0.0, 1.0)

    private fun clampInt(value: Int, minVal: Int, maxVal: Int): Int =
        max(minVal, min(maxVal, value))

    private fun smoothstep(edge: Double): Double {
        val t = clamp01(edge)
        return t * t * (3.0 - 2.0 * t)
    }
}
