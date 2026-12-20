// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.RectF
import android.view.View
import kotlin.math.roundToInt

/**
 * Pure transition tier selection, portal geometry, BoxFit.cover UV projection,
 * shared-bounds delta math, and hardware-layer eligibility helpers extracted
 * from [PlayerTransitionHelper].
 */
internal object KinoPlayerTransitionMathSupport {

    @JvmStatic
    fun resolveMode(
        sdkInt: Int,
        isTvDevice: Boolean,
        reducedMotion: Boolean,
        agslAvailable: Boolean,
        hasBackdrop: Boolean
    ): PlayerTransitionHelper.Mode {
        if (reducedMotion) return PlayerTransitionHelper.Mode.REDUCED_FADE
        if (isTvDevice) return PlayerTransitionHelper.Mode.TV_LIGHTWEIGHT
        if (sdkInt >= 33 && agslAvailable && hasBackdrop) {
            return PlayerTransitionHelper.Mode.API33_AGSL_SHADER
        }
        return PlayerTransitionHelper.Mode.API23_HARDWARE_RENDERNODE
    }

    @JvmStatic
    fun resolveDurationMs(mode: PlayerTransitionHelper.Mode, entering: Boolean): Int {
        return when (mode) {
            PlayerTransitionHelper.Mode.REDUCED_FADE -> MotionTokens.DURATION_FAST_MS
            PlayerTransitionHelper.Mode.TV_LIGHTWEIGHT -> MotionTokens.DURATION_TV_PLAY_EXIT_MS
            PlayerTransitionHelper.Mode.API33_AGSL_SHADER ->
                if (entering) {
                    MotionTokens.DURATION_TRANSITION_ENTER_MS
                } else {
                    MotionTokens.DURATION_TRANSITION_EXIT_MS
                }
            PlayerTransitionHelper.Mode.API23_HARDWARE_RENDERNODE ->
                if (entering) {
                    MotionTokens.DURATION_EMPHASIZED_MS
                } else {
                    MotionTokens.DURATION_TRANSITION_EXIT_MS
                }
        }
    }

    @JvmStatic
    fun computeDownsampleSize(
        srcWidth: Int,
        srcHeight: Int,
        maxEdgePx: Int,
        outWidthHeight: IntArray
    ) {
        val w = maxOf(1, srcWidth)
        val h = maxOf(1, srcHeight)
        val cap = maxOf(1, maxEdgePx)
        val longest = maxOf(w, h)
        if (longest <= cap) {
            outWidthHeight[0] = w
            outWidthHeight[1] = h
            return
        }
        val scale = cap.toFloat() / longest.toFloat()
        outWidthHeight[0] = maxOf(1, (w * scale).roundToInt())
        outWidthHeight[1] = maxOf(1, (h * scale).roundToInt())
    }

    @JvmStatic
    fun isBoundedPosterCardBounds(
        cardWidth: Float,
        cardHeight: Float,
        viewportWidth: Float,
        viewportHeight: Float
    ): Boolean {
        if (viewportWidth <= 1f || viewportHeight <= 1f) return false
        if (cardWidth <= 1f || cardHeight <= 1f) return false
        val widthRatio = cardWidth / viewportWidth
        val heightRatio = cardHeight / viewportHeight
        val areaRatio = (cardWidth * cardHeight) / (viewportWidth * viewportHeight)
        if (widthRatio >= 0.85f && heightRatio >= 0.60f) return false
        if (areaRatio >= 0.65f) return false
        return true
    }

    @JvmStatic
    fun isBoundedPosterCardRect(
        candidateRect: RectF?,
        viewportWidth: Float,
        viewportHeight: Float
    ): Boolean {
        if (candidateRect == null) return false
        return isBoundedPosterCardBounds(
            candidateRect.width(),
            candidateRect.height(),
            viewportWidth,
            viewportHeight
        )
    }

    @JvmStatic
    fun resolvePortalParams(
        candidateOriginPx: RectF?,
        candidateRadiusPx: Float,
        viewportWidth: Float,
        viewportHeight: Float,
        posterReady: Boolean,
        posterBitmapWidth: Int,
        posterBitmapHeight: Int
    ): PlayerTransitionHelper.PortalParams {
        if (!posterReady ||
            candidateOriginPx == null ||
            !isBoundedPosterCardRect(candidateOriginPx, viewportWidth, viewportHeight)
        ) {
            return PlayerTransitionHelper.PortalParams(0f, 0f, 0f, 0f, 0f, 0f, 2f / 3f, false)
        }
        val aspect =
            if (posterBitmapWidth > 0 && posterBitmapHeight > 0) {
                posterBitmapWidth.toFloat() / posterBitmapHeight.toFloat()
            } else {
                2f / 3f
            }
        return PlayerTransitionHelper.PortalParams(
            candidateOriginPx.left,
            candidateOriginPx.top,
            candidateOriginPx.width(),
            candidateOriginPx.height(),
            maxOf(0f, candidateRadiusPx),
            1f,
            aspect,
            true
        )
    }

    @JvmStatic
    fun computePosterCoverUv(
        fragX: Float,
        fragY: Float,
        rectLeft: Float,
        rectTop: Float,
        rectWidth: Float,
        rectHeight: Float,
        posterAspect: Float,
        outUv2: FloatArray
    ) {
        val safeW = maxOf(1f, rectWidth)
        val safeH = maxOf(1f, rectHeight)
        val localU = (fragX - rectLeft) / safeW
        val localV = (fragY - rectTop) / safeH
        val rectAspect = safeW / safeH
        val safePosterAspect = maxOf(posterAspect, 0.0001f)
        val coverScaleX = if (rectAspect > safePosterAspect) 1f else (rectAspect / safePosterAspect)
        val coverScaleY = if (rectAspect > safePosterAspect) (safePosterAspect / rectAspect) else 1f
        val u = (localU - 0.5f) * coverScaleX + 0.5f
        val v = (localV - 0.5f) * coverScaleY + 0.5f
        outUv2[0] = maxOf(0f, minOf(1f, u))
        outUv2[1] = maxOf(0f, minOf(1f, v))
    }

    @JvmStatic
    fun isDescendantOf(ancestor: View?, candidate: View?): Boolean {
        if (ancestor == null || candidate == null || ancestor === candidate) return false
        var p = candidate.parent
        while (p is View) {
            if (p === ancestor) return true
            p = p.parent
        }
        return false
    }

    @JvmStatic
    fun shouldPromoteDetailHardwareLayer(detailLayer: View?, posterView: View?): Boolean {
        if (detailLayer == null) return false
        if (posterView == null || posterView === detailLayer) return true
        return !isDescendantOf(detailLayer, posterView)
    }

    @JvmStatic
    fun shouldPromotePosterHardwareLayer(detailLayer: View?, posterView: View?): Boolean {
        if (posterView == null || posterView === detailLayer) return false
        if (detailLayer != null && isDescendantOf(posterView, detailLayer)) return false
        return true
    }

    @JvmStatic
    fun computePortalTargetRect(
        viewWidth: Float,
        viewHeight: Float,
        padLeft: Float,
        padTop: Float,
        padRight: Float,
        padBottom: Float,
        outRect4: FloatArray
    ) {
        val safeW = maxOf(1f, viewWidth - padLeft - padRight)
        val safeH = maxOf(1f, viewHeight - padTop - padBottom)
        val targetAspect = 16f / 9f
        val tw: Float
        val th: Float
        if (safeW / safeH > targetAspect) {
            th = safeH
            tw = safeH * targetAspect
        } else {
            tw = safeW
            th = safeW / targetAspect
        }
        outRect4[0] = padLeft + (safeW - tw) * 0.5f
        outRect4[1] = padTop + (safeH - th) * 0.5f
        outRect4[2] = tw
        outRect4[3] = th
    }

    @JvmStatic
    fun computeSharedBoundsDeltas(
        originLeft: Float,
        originTop: Float,
        originRight: Float,
        originBottom: Float,
        targetLeftInRoot: Float,
        targetTopInRoot: Float,
        targetWidth: Float,
        targetHeight: Float,
        outScaleXYTranslateXY: FloatArray
    ) {
        val safeTargetW = maxOf(1f, targetWidth)
        val safeTargetH = maxOf(1f, targetHeight)
        val originW = maxOf(1f, originRight - originLeft)
        val originH = maxOf(1f, originBottom - originTop)
        val originCx = (originLeft + originRight) * 0.5f
        val originCy = (originTop + originBottom) * 0.5f
        val targetCx = targetLeftInRoot + safeTargetW * 0.5f
        val targetCy = targetTopInRoot + safeTargetH * 0.5f
        outScaleXYTranslateXY[0] = maxOf(0.2f, originW / safeTargetW)
        outScaleXYTranslateXY[1] = maxOf(0.2f, originH / safeTargetH)
        outScaleXYTranslateXY[2] = originCx - targetCx
        outScaleXYTranslateXY[3] = originCy - targetCy
    }

    @JvmStatic
    fun shouldUseTvHardwareExitLayer(sdkInt: Int): Boolean =
        sdkInt > 23 && !TvGlassTier.isWeakTvGpu()
}
