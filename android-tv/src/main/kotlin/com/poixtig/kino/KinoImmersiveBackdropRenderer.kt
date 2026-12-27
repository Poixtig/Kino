// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Build

/**
 * Immersive detail backdrop canvas renderer (non-immersive fallback, widescreen hero with
 * frosted-glass lower blur and scroll blur, portrait ambient showcase with directional feathering,
 * and vignette/scrim overlays) extracted from [ImmersivePoster.Backdrop].
 */
object KinoImmersiveBackdropRenderer {
    @Volatile private var cachedHeroComposite: Bitmap? = null
    @Volatile private var cachedHeroCompositeKey: Long = 0L

    @JvmStatic
    fun trimMemory() {
        val old = cachedHeroComposite
        cachedHeroComposite = null
        cachedHeroCompositeKey = 0L
        if (old != null && !old.isRecycled) {
            runCatching { old.recycle() }
        }
    }


    @JvmStatic
    fun drawBackdrop(poster: ImmersivePoster, view: ImmersivePoster.Backdrop, c: Canvas) {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0) return

        val bg = if (poster.immersiveMode) view.ambientColor else 0xff101013.toInt()
        c.drawColor(bg)

        if (!poster.immersiveMode) {
            val bmp = view.bitmap
            if (bmp == null || bmp.isRecycled) return
            view.paint.alpha = 135
            view.nonImmersiveDst.set(-w * 0.05f, -h * 0.15f, w * 1.05f, h * 1.15f)
            c.drawBitmap(bmp, null, view.nonImmersiveDst, view.paint)
            view.paint.alpha = 255
            return
        }

        val winH = if (view.leftAlignedHero) h * 0.88f else h * 0.80f
        var horizontalHero: Bitmap? = null
        val wideBmp = view.wideBitmap
        val rawBmp = view.rawBitmap
        if (wideBmp != null && !wideBmp.isRecycled) {
            horizontalHero = wideBmp
        } else if (rawBmp != null &&
            !rawBmp.isRecycled &&
            rawBmp.width >= rawBmp.height * 1.45f
        ) {
            horizontalHero = rawBmp
        }

        // Always reset shader scrim paint alpha to opaque 255 before drawing directional
        // vignettes and gradients so scroll veil never leaks low alpha across redraws.
        view.veilPaint.shader = null
        view.veilPaint.color = 0xffffffff.toInt()
        view.veilPaint.alpha = 255

        if (horizontalHero != null) {
            drawHorizontalHero(poster, view, c, w, h, winH, horizontalHero)
        } else {
            drawDominantAmbientPlaceholder(view, c, w, h, winH, bg)
        }

        val r = Color.red(bg)
        val g = Color.green(bg)
        val b = Color.blue(bg)
        view.ensureCachedShaders(w, h, winH, bg)

        // Apple TV+ cinema directional left vignette for left-aligned hero typography
        val leftVignette = view.cachedLeftVignette
        if (view.leftAlignedHero && leftVignette != null) {
            view.veilPaint.alpha = 255
            view.veilPaint.shader = leftVignette
            c.drawRect(0f, 0f, w * 0.75f, h.toFloat(), view.veilPaint)
            view.veilPaint.shader = null
        }

        // Top floating navigation bar subtle legibility scrim
        view.veilPaint.alpha = 255
        view.veilPaint.shader = view.cachedTopScrim
        c.drawRect(0f, 0f, w.toFloat(), h * 0.16f, view.veilPaint)
        view.veilPaint.shader = null

        // Bottom lock-in gradient into ambientColor so the episode shelf sits on a pure surface
        val fadeStart = if (view.leftAlignedHero) winH * 0.42f else winH * 0.46f
        view.veilPaint.alpha = 255
        view.veilPaint.shader = view.cachedBottomLock
        c.drawRect(0f, fadeStart, w.toFloat(), winH + 2f, view.veilPaint)
        view.veilPaint.shader = null

        // Scroll-driven ambient veil when user scrolls down into the episode grid (uses
        // dedicated scrollVeilPaint so veilPaint's shader alpha is NEVER mutated).
        if (view.scrollProgress > 0.005f) {
            val veilAlpha = Math.min(240, Math.round(view.scrollProgress * 240f))
            view.scrollVeilPaint.color = Color.argb(veilAlpha, r, g, b)
            c.drawRect(0f, 0f, w.toFloat(), winH, view.scrollVeilPaint)
        }
    }

    private fun drawHorizontalHero(
        poster: ImmersivePoster,
        view: ImmersivePoster.Backdrop,
        c: Canvas,
        w: Int,
        h: Int,
        winH: Float,
        hero: Bitmap
    ) {
        if (hero.isRecycled || w <= 0 || h <= 0 || winH <= 0f) return
        val bw = hero.width
        val bh = hero.height
        if (bw <= 0 || bh <= 0) return

        // Proportional widescreen framing: never stretches aspect ratio (scaleX == scaleY)
        val scale = Math.max(w.toFloat() / bw, winH / bh)
        val dw = bw * scale
        val dh = bh * scale
        val dx = (w - dw) * 0.5f
        val dy = (winH - dh) * 0.22f
        view.dstRect.set(dx, dy, dx + dw, dy + dh)

        val wideBlur = view.wideBlurredBitmap
        val blurred =
            if (wideBlur != null && !wideBlur.isRecycled) wideBlur else view.bitmap

        if (ImmersivePoster.useLightweightBackdropDraw(
                Build.VERSION.SDK_INT,
                poster.a.isReducedMotion,
                ImmersivePoster.lowRamBudget || poster.a.isTvMode() || TvGlassTier.isWeakTvGpu()
            )
        ) {
            val clip = c.save()
            c.clipRect(0f, 0f, w.toFloat(), winH)
            view.paint.alpha = 255
            c.drawBitmap(hero, null, view.dstRect, view.paint)
            if (blurred != null && !blurred.isRecycled && view.scrollProgress > 0.01f) {
                val scrollBlurAlpha = Math.min(220, Math.round(view.scrollProgress * 220f))
                view.paint.alpha = scrollBlurAlpha
                c.drawBitmap(blurred, null, view.dstRect, view.paint)
                view.paint.alpha = 255
            }
            c.restoreToCount(clip)
            return
        }

        val winHInt = Math.max(1, Math.round(winH))
        val cacheKey =
            (System.identityHashCode(hero).toLong() shl 32) xor
                (System.identityHashCode(blurred).toLong() and 0xffffffffL) xor
                (w.toLong() shl 16) xor winHInt.toLong()
        var composite = cachedHeroComposite
        if (composite == null || composite.isRecycled || cachedHeroCompositeKey != cacheKey) {
            composite = try {
                val out = Bitmap.createBitmap(w, winHInt, Bitmap.Config.ARGB_8888)
                val oc = Canvas(out)
                view.paint.alpha = 255
                oc.drawBitmap(hero, null, view.dstRect, view.paint)
                if (blurred != null && !blurred.isRecycled) {
                    val blurTop = winH * 0.50f
                    val blurStripH = Math.max(1, winHInt - Math.floor(blurTop.toDouble()).toInt())
                    val blurStrip = Bitmap.createBitmap(w, blurStripH, Bitmap.Config.ARGB_8888)
                    val bc = Canvas(blurStrip)
                    bc.translate(0f, -blurTop)
                    bc.drawBitmap(blurred, null, view.dstRect, view.paint)
                    view.maskPaint.shader = LinearGradient(
                        0f,
                        blurTop,
                        0f,
                        winH,
                        intArrayOf(
                            0x00ffffff,
                            0x90ffffff.toInt(),
                            0xedffffff.toInt(),
                            0xffffffff.toInt()
                        ),
                        floatArrayOf(0f, 0.35f, 0.72f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    bc.drawRect(0f, blurTop, w.toFloat(), winH, view.maskPaint)
                    view.maskPaint.shader = null
                    oc.drawBitmap(blurStrip, 0f, blurTop, null)
                    blurStrip.recycle()
                }
                view.maskPaint.shader = LinearGradient(
                    0f,
                    0f,
                    0f,
                    winH,
                    intArrayOf(
                        0xffffffff.toInt(),
                        0xffffffff.toInt(),
                        0xd8ffffff.toInt(),
                        0x58ffffff,
                        0x00ffffff
                    ),
                    floatArrayOf(0f, 0.58f, 0.76f, 0.91f, 1f),
                    Shader.TileMode.CLAMP
                )
                oc.drawRect(0f, 0f, w.toFloat(), winH, view.maskPaint)
                view.maskPaint.shader = null
                cachedHeroComposite?.let { old -> if (!old.isRecycled && old !== out) old.recycle() }
                cachedHeroComposite = out
                cachedHeroCompositeKey = cacheKey
                out
            } catch (_: OutOfMemoryError) {
                null
            }
        }

        if (composite != null && !composite.isRecycled) {
            c.drawBitmap(composite, 0f, 0f, null)
        } else {
            val clip = c.save()
            c.clipRect(0f, 0f, w.toFloat(), winH)
            view.paint.alpha = 255
            c.drawBitmap(hero, null, view.dstRect, view.paint)
            c.restoreToCount(clip)
        }
        if (blurred != null && !blurred.isRecycled && view.scrollProgress > 0.01f) {
            val clip = c.save()
            c.clipRect(0f, 0f, w.toFloat(), winH)
            val scrollBlurAlpha = Math.min(230, Math.round(view.scrollProgress * 230f))
            view.paint.alpha = scrollBlurAlpha
            c.drawBitmap(blurred, null, view.dstRect, view.paint)
            view.paint.alpha = 255
            c.restoreToCount(clip)
        }
    }

    private fun drawDominantAmbientPlaceholder(
        view: ImmersivePoster.Backdrop,
        c: Canvas,
        w: Int,
        h: Int,
        winH: Float,
        bg: Int
    ) {
        val r = Color.red(bg)
        val g = Color.green(bg)
        val b = Color.blue(bg)
        val highlight = Color.argb(
            110,
            Math.min(255, r + 38),
            Math.min(255, g + 44),
            Math.min(255, b + 58)
        )
        val mid = Color.argb(
            72,
            Math.min(255, r + 18),
            Math.min(255, g + 22),
            Math.min(255, b + 32)
        )
        val radius = Math.max(1f, Math.max(w, h) * 0.75f)
        view.veilPaint.shader = RadialGradient(
            w * 0.72f,
            winH * 0.28f,
            radius,
            intArrayOf(highlight, mid, Color.argb(0, r, g, b)),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w.toFloat(), winH, view.veilPaint)
        view.veilPaint.shader = null

        // When only a vertical/square poster is available (either while 16:9 HD backdrop is
        // still resolving or for titles with zero 16:9 artwork), compose a non-stretched
        // right-framed cinema showcase with smooth ambient edge feathering (never a blank void).
        val rawBmp = view.rawBitmap
        val portrait = if (rawBmp != null && !rawBmp.isRecycled) rawBmp else null
        if (portrait != null && portrait.width > 0 && portrait.height > 0) {
            val bw = portrait.width
            val bh = portrait.height
            val maxZoneW = if (view.leftAlignedHero) w * 0.48f else w * 0.46f
            val maxZoneH = winH * 0.96f
            val scale = Math.min(maxZoneW / bw, maxZoneH / bh)
            val dw = bw * scale
            val dh = bh * scale
            val rightEdge = if (view.leftAlignedHero) w * 0.965f else w * 0.5f + dw * 0.5f
            val dx = Math.max(if (view.leftAlignedHero) w * 0.48f else 0f, rightEdge - dw)
            val dy = Math.max(0f, (winH - dh) * 0.28f)
            view.dstRect.set(dx, dy, dx + dw, dy + dh)

            val clip = c.save()
            c.clipRect(0f, 0f, w.toFloat(), winH)
            view.paint.alpha = 232
            c.drawBitmap(portrait, null, view.dstRect, view.paint)
            view.paint.alpha = 255

            // Softly feather the left edge of the portrait into the cinema stage
            val featherL = Math.max(dw * 0.34f, w * 0.08f)
            view.veilPaint.alpha = 255
            view.veilPaint.shader = LinearGradient(
                dx - 2f,
                0f,
                dx + featherL,
                0f,
                intArrayOf(
                    Color.argb(255, r, g, b),
                    Color.argb(176, r, g, b),
                    Color.argb(0, r, g, b)
                ),
                floatArrayOf(0f, 0.42f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(dx - 2f, dy - 2f, dx + featherL, dy + dh + 2f, view.veilPaint)

            // Softly feather the right edge into the viewport margin
            val featherR = Math.max(dw * 0.16f, w * 0.03f)
            view.veilPaint.shader = LinearGradient(
                dx + dw - featherR,
                0f,
                dx + dw + 2f,
                0f,
                intArrayOf(
                    Color.argb(0, r, g, b),
                    Color.argb(150, r, g, b),
                    Color.argb(255, r, g, b)
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(dx + dw - featherR, dy - 2f, dx + dw + 2f, dy + dh + 2f, view.veilPaint)

            // Softly feather the bottom edge of the portrait into ambientColor
            val featherB = Math.max(dh * 0.32f, winH * 0.16f)
            view.veilPaint.shader = LinearGradient(
                0f,
                dy + dh - featherB,
                0f,
                dy + dh + 2f,
                intArrayOf(
                    Color.argb(0, r, g, b),
                    Color.argb(170, r, g, b),
                    Color.argb(255, r, g, b)
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawRect(dx - 2f, dy + dh - featherB, dx + dw + 2f, dy + dh + 2f, view.veilPaint)
            view.veilPaint.shader = null
            c.restoreToCount(clip)
        }
    }
}
