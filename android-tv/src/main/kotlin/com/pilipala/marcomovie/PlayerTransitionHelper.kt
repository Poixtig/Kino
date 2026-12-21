// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Tiered Detail -> Player and Poster -> Detail transition engine for Android Mobile/Tablet/TV.
 */
class PlayerTransitionHelper private constructor() {

    /** Resolved execution tier for Detail -> Player transitions. */
    enum class Mode {
        REDUCED_FADE,
        TV_LIGHTWEIGHT,
        API33_AGSL_SHADER,
        API23_HARDWARE_RENDERNODE,
    }

    /** Hook invoked around API 23-32 hardware transitions to pause/resume backdrop resampling. */
    fun interface GlassFreezeCallback {
        fun setGlassFrozen(frozen: Boolean)
    }

    /** Idempotent handle for cancelling an in-flight transition cleanly. */
    interface TransitionHandle {
        fun cancel()
        fun isRunning(): Boolean
    }

    /** Resolved Cinema Portal parameters passed to the API 33+ AGSL shader. */
    class PortalParams(
        @JvmField val originLeft: Float,
        @JvmField val originTop: Float,
        @JvmField val originWidth: Float,
        @JvmField val originHeight: Float,
        @JvmField val radiusPx: Float,
        @JvmField val posterAvailable: Float,
        @JvmField val posterAspect: Float,
        @JvmField val portalActive: Boolean,
    )

    private object Api33AgslRunner {
        fun start(
            overlayHost: ViewGroup,
            detailLayer: View?,
            backdrop: Bitmap,
            ownsBackdrop: Boolean,
            poster: Bitmap?,
            posterOriginPx: RectF?,
            posterRadiusPx: Float,
            safeInsetsPx: Rect?,
            onComplete: Runnable?,
        ): TransitionHandle? {
            val overlay: Api33AgslOverlay =
                try {
                    Api33AgslOverlay(
                        overlayHost.context,
                        backdrop,
                        poster,
                        posterOriginPx,
                        posterRadiusPx,
                        safeInsetsPx,
                    )
                } catch (_: Throwable) {
                    return null
                }

            overlayHost.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            detailLayer?.alpha = 0f
            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = MotionTokens.DURATION_TRANSITION_ENTER_MS.toLong()
            animator.interpolator = MotionTokens.createLinearInterpolator()
            val finish =
                AtomicFinish(animator) {
                    try {
                        onComplete?.run()
                    } finally {
                        try {
                            (overlay.parent as? ViewGroup)?.removeView(overlay)
                            overlay.release(ownsBackdrop)
                        } finally {
                            if (detailLayer != null) {
                                detailLayer.scaleX = 1f
                                detailLayer.scaleY = 1f
                                detailLayer.translationY = 0f
                                detailLayer.alpha = 1f
                            }
                        }
                    }
                }
            animator.addUpdateListener { anim -> overlay.setProgress(anim.animatedValue as Float) }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                }
            )
            val handle = AnimatorHandle(animator, finish)
            overlay.setOnDetachCancel { handle.cancel() }
            try {
                animator.start()
            } catch (error: RuntimeException) {
                finish.runOnce()
                throw error
            }
            return handle
        }
    }

    private class Api33AgslOverlay(
        context: Context,
        private val backdropBitmap: Bitmap,
        poster: Bitmap?,
        posterOriginPx: RectF?,
        posterRadiusPx: Float,
        safeInsetsPx: Rect?,
    ) : View(context) {
        private val shader = RuntimeShader(AGSL_PLAYER_ENTER_SOURCE)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val placeholderPoster: Bitmap?
        private val candidatePosterOrigin: RectF? = posterOriginPx?.let { RectF(it) }
        private val candidatePosterRadius: Float = max(0f, posterRadiusPx)
        private val hasPosterBitmap: Boolean = poster != null && !poster.isRecycled
        private val posterBitmapWidth: Int
        private val posterBitmapHeight: Int
        private val padLeft: Float = if (safeInsetsPx != null) max(0, safeInsetsPx.left).toFloat() else 0f
        private val padTop: Float = if (safeInsetsPx != null) max(0, safeInsetsPx.top).toFloat() else 0f
        private val padRight: Float = if (safeInsetsPx != null) max(0, safeInsetsPx.right).toFloat() else 0f
        private val padBottom: Float = if (safeInsetsPx != null) max(0, safeInsetsPx.bottom).toFloat() else 0f
        private var cachedViewportW = -1
        private var cachedViewportH = -1
        private var cachedPortal: PortalParams? = null
        private var progress = 0f
        private var released = false
        private var onDetachCancel: Runnable? = null

        init {
            isClickable = false
            isFocusable = false
            val backdropShader = BitmapShader(backdropBitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setInputShader("uBackdropTex", backdropShader)
            shader.setFloatUniform(
                "uBackdropTexSize",
                backdropBitmap.width.toFloat(),
                backdropBitmap.height.toFloat(),
            )

            val boundPoster: Bitmap
            if (hasPosterBitmap && poster != null) {
                boundPoster = poster
                placeholderPoster = null
            } else {
                placeholderPoster = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
                boundPoster = placeholderPoster
            }
            posterBitmapWidth = boundPoster.width
            posterBitmapHeight = boundPoster.height
            val posterShader = BitmapShader(boundPoster, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            shader.setInputShader("uPosterTex", posterShader)
            shader.setFloatUniform("uPosterTexSize", posterBitmapWidth.toFloat(), posterBitmapHeight.toFloat())
            paint.shader = shader
        }

        fun setOnDetachCancel(action: Runnable?) {
            onDetachCancel = action
        }

        fun setProgress(next: Float) {
            progress = max(0f, min(1f, next))
            invalidate()
        }

        fun release(recycleBackdrop: Boolean) {
            if (released) return
            released = true
            onDetachCancel = null
            paint.shader = null
            if (placeholderPoster != null && !placeholderPoster.isRecycled) {
                placeholderPoster.recycle()
            }
            if (recycleBackdrop && !backdropBitmap.isRecycled) {
                backdropBitmap.recycle()
            }
        }

        override fun onDetachedFromWindow() {
            val cancel = onDetachCancel
            if (cancel != null && !released) {
                cancel.run()
            }
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (released) return
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            var portal = cachedPortal
            if (portal == null || w != cachedViewportW || h != cachedViewportH) {
                cachedViewportW = w
                cachedViewportH = h
                portal =
                    resolvePortalParams(
                        candidatePosterOrigin,
                        candidatePosterRadius,
                        w.toFloat(),
                        h.toFloat(),
                        hasPosterBitmap,
                        posterBitmapWidth,
                        posterBitmapHeight,
                    )
                cachedPortal = portal
            }
            val tilt = (0.10 * sin(PI * progress)).toFloat()
            shader.setFloatUniform("uViewport", w.toFloat(), h.toFloat())
            shader.setFloatUniform("uProgress", progress)
            shader.setFloatUniform("uRecedeTilt", tilt)
            shader.setFloatUniform(
                "uPosterOrigin",
                portal.originLeft,
                portal.originTop,
                portal.originWidth,
                portal.originHeight,
            )
            shader.setFloatUniform("uSafePadding", padLeft, padTop, padRight, padBottom)
            shader.setFloatUniform("uPosterRadius", portal.radiusPx)
            shader.setFloatUniform("uPosterAvailable", portal.posterAvailable)
            shader.setFloatUniform("uPosterAspect", portal.posterAspect)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
    }

    private class DeferredSharedBoundsHandle(
        private val detailRoot: View,
        private val heroPosterView: View,
        private val originRectInRoot: Rect,
        private val onComplete: Runnable?,
    ) : TransitionHandle, ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private var observedTree: ViewTreeObserver? = detailRoot.viewTreeObserver
        private var activeHandle: TransitionHandle? = null
        private var finished = false

        init {
            val tree = observedTree
            if (tree != null && tree.isAlive) {
                tree.addOnPreDrawListener(this)
                detailRoot.addOnAttachStateChangeListener(this)
            } else {
                finished = true
                detailRoot.alpha = 1f
                onComplete?.run()
            }
        }

        private fun detachListeners() {
            val vto = observedTree
            observedTree = null
            if (vto != null && vto.isAlive) {
                vto.removeOnPreDrawListener(this)
            } else {
                val current = detailRoot.viewTreeObserver
                if (current != null && current.isAlive) {
                    current.removeOnPreDrawListener(this)
                }
            }
            detailRoot.removeOnAttachStateChangeListener(this)
        }

        override fun onPreDraw(): Boolean {
            detachListeners()
            if (finished) return true
            finished = true
            activeHandle = launchSharedBoundsAnimator(detailRoot, heroPosterView, originRectInRoot, onComplete)
            return true
        }

        override fun onViewAttachedToWindow(v: View) {}

        override fun onViewDetachedFromWindow(v: View) {
            cancel()
        }

        override fun cancel() {
            detachListeners()
            val handle = activeHandle
            if (handle != null) {
                handle.cancel()
                return
            }
            if (!finished) {
                finished = true
                detailRoot.alpha = 1f
                onComplete?.run()
            }
        }

        override fun isRunning(): Boolean = activeHandle?.isRunning() ?: !finished
    }

    private class AtomicFinish(
        private val animator: ValueAnimator?,
        private val action: Runnable,
    ) {
        private var detachWatchView: View? = null
        private var detachListener: View.OnAttachStateChangeListener? = null
        private var done = false

        fun bindDetachCancel(watchView: View?, handle: TransitionHandle?) {
            if (watchView == null || handle == null || done) return
            detachWatchView = watchView
            val listener =
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {}
                    override fun onViewDetachedFromWindow(v: View) {
                        handle.cancel()
                    }
                }
            detachListener = listener
            watchView.addOnAttachStateChangeListener(listener)
        }

        fun runOnce() {
            if (done) return
            done = true
            try {
                action.run()
            } finally {
                val wv = detachWatchView
                val dl = detachListener
                if (wv != null && dl != null) {
                    wv.removeOnAttachStateChangeListener(dl)
                    detachWatchView = null
                    detachListener = null
                }
                if (animator != null) {
                    animator.removeAllUpdateListeners()
                    animator.removeAllListeners()
                }
            }
        }
    }

    private class AnimatorHandle(
        private val animator: ValueAnimator,
        private val finish: AtomicFinish,
    ) : TransitionHandle {
        override fun cancel() {
            if (animator.isStarted || animator.isRunning) {
                animator.cancel()
            }
            finish.runOnce()
        }

        override fun isRunning(): Boolean = animator.isRunning
    }

    companion object {
        const val MAX_BACKDROP_EDGE_PX = 1080

        const val AGSL_PLAYER_ENTER_SOURCE =
            "uniform shader uBackdropTex;\n" +
                "uniform shader uPosterTex;\n" +
                "uniform float2 uViewport;\n" +
                "uniform float2 uBackdropTexSize;\n" +
                "uniform float2 uPosterTexSize;\n" +
                "uniform float uProgress;\n" +
                "uniform float uRecedeTilt;\n" +
                "uniform float4 uPosterOrigin;\n" +
                "uniform float4 uSafePadding;\n" +
                "uniform float uPosterRadius;\n" +
                "uniform float uPosterAvailable;\n" +
                "uniform float uPosterAspect;\n" +
                "half4 main(float2 fragCoord) {\n" +
                "    float2 viewport = max(uViewport, float2(1.0));\n" +
                "    float2 p = fragCoord / viewport;\n" +
                "    float progress = clamp(uProgress, 0.0, 1.0);\n" +
                "    float scaleBg = mix(1.0, 0.91, smoothstep(0.0, 0.85, progress));\n" +
                "    float perspDenom = max(0.35, 1.0 - uRecedeTilt * (p.y - 0.5));\n" +
                "    float perspX = (p.x - 0.5) / perspDenom + 0.5;\n" +
                "    float2 bgUv = (float2(perspX, p.y) - 0.5) / max(scaleBg, 0.001) + 0.5;\n" +
                "    float2 fw = float2(1.0) / viewport;\n" +
                "    float2 edgeAa = smoothstep(-fw, fw, bgUv) * (1.0 - smoothstep(1.0 - fw, 1.0 + fw, bgUv));\n" +
                "    float inBounds = mix(1.0, edgeAa.x * edgeAa.y, smoothstep(0.0, 0.05, progress));\n" +
                "    float bgDim = 1.0 - smoothstep(0.10, 0.88, progress);\n" +
                "    float2 centered = (p - 0.5) * 2.0;\n" +
                "    float vignette = 1.0 - smoothstep(0.35, 1.35, length(centered)) * (0.55 * progress);\n" +
                "    float2 bgCoord = clamp(bgUv, float2(0.0), float2(1.0)) * uBackdropTexSize;\n" +
                "    half4 bgSample = uBackdropTex.eval(bgCoord);\n" +
                "    float3 bgRgb = float3(bgSample.rgb) * inBounds * bgDim * clamp(vignette, 0.0, 1.0);\n" +
                "    float2 safeOrigin = uSafePadding.xy;\n" +
                "    float2 safeSize = max(viewport - uSafePadding.xy - uSafePadding.zw, float2(1.0));\n" +
                "    float safeAspect = safeSize.x / safeSize.y;\n" +
                "    float targetAspect = 16.0 / 9.0;\n" +
                "    float2 targetSize = safeAspect > targetAspect\n" +
                "        ? float2(safeSize.y * targetAspect, safeSize.y)\n" +
                "        : float2(safeSize.x, safeSize.x / targetAspect);\n" +
                "    float2 targetPos = safeOrigin + (safeSize - targetSize) * 0.5;\n" +
                "    float4 targetRect = float4(targetPos, targetSize);\n" +
                "    float rectT = smoothstep(0.0, 0.82, progress);\n" +
                "    float4 curRect = mix(uPosterOrigin, targetRect, rectT);\n" +
                "    float2 curSize = max(curRect.zw, float2(1.0));\n" +
                "    float maxRadius = 0.5 * min(curSize.x, curSize.y);\n" +
                "    float r = clamp(mix(uPosterRadius, 0.0, smoothstep(0.15, 0.75, progress)), 0.0, maxRadius);\n" +
                "    float2 localUv = (fragCoord - curRect.xy) / curSize;\n" +
                "    float rectAspect = curSize.x / curSize.y;\n" +
                "    float safePosterAspect = max(uPosterAspect, 0.0001);\n" +
                "    float2 coverScale = rectAspect > safePosterAspect\n" +
                "        ? float2(1.0, safePosterAspect / rectAspect)\n" +
                "        : float2(rectAspect / safePosterAspect, 1.0);\n" +
                "    float2 posterUv = clamp((localUv - 0.5) * coverScale + 0.5, float2(0.0), float2(1.0));\n" +
                "    float posterFade = 1.0 - smoothstep(0.45, 0.80, progress);\n" +
                "    float hasPoster = step(0.5, uPosterAvailable);\n" +
                "    float3 posterRgb = float3(0.0);\n" +
                "    if (uPosterAvailable > 0.5) {\n" +
                "        half4 ps = uPosterTex.eval(posterUv * uPosterTexSize);\n" +
                "        posterRgb = float3(ps.rgb) * posterFade;\n" +
                "    }\n" +
                "    float2 rectHalf = curSize * 0.5;\n" +
                "    float2 rectCenter = curRect.xy + rectHalf;\n" +
                "    float2 q = abs(fragCoord - rectCenter) - rectHalf + float2(r);\n" +
                "    float sdf = length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;\n" +
                "    float mask = 1.0 - smoothstep(-0.75, 0.75, sdf);\n" +
                "    float rimBand = (1.0 - smoothstep(0.0, 1.75, abs(sdf)))\n" +
                "        * sin(3.14159265 * progress)\n" +
                "        * (1.0 - smoothstep(0.55, 0.85, progress));\n" +
                "    float3 portalRgb = clamp(posterRgb + float3(0.16, 0.18, 0.22) * rimBand, float3(0.0), float3(1.0));\n" +
                "    float portalPresence = step(1.0, uPosterOrigin.z) * step(1.0, uPosterOrigin.w) * hasPoster;\n" +
                "    float effMask = mask * portalPresence;\n" +
                "    float4 bgPremul = float4(clamp(bgRgb, float3(0.0), float3(1.0)), 1.0);\n" +
                "    float4 fgPremul = float4(portalRgb * effMask, effMask);\n" +
                "    float4 composed = fgPremul + bgPremul * (1.0 - fgPremul.a);\n" +
                "    float handoffAlpha = 1.0 - smoothstep(0.68, 1.0, progress);\n" +
                "    return half4(half3(composed.rgb * handoffAlpha), half(handoffAlpha));\n" +
                "}\n"

        private val NO_OP_HANDLE: TransitionHandle =
            object : TransitionHandle {
                override fun cancel() {}
                override fun isRunning(): Boolean = false
            }

        @JvmStatic
        fun resolveMode(
            sdkInt: Int,
            isTvDevice: Boolean,
            reducedMotion: Boolean,
            agslAvailable: Boolean,
            hasBackdrop: Boolean,
        ): Mode =
            KinoPlayerTransitionMathSupport.resolveMode(
                sdkInt,
                isTvDevice,
                reducedMotion,
                agslAvailable,
                hasBackdrop,
            )

        @JvmStatic
        fun resolveDurationMs(mode: Mode, entering: Boolean): Int =
            KinoPlayerTransitionMathSupport.resolveDurationMs(mode, entering)

        @JvmStatic
        fun computeDownsampleSize(srcWidth: Int, srcHeight: Int, maxEdgePx: Int, outWidthHeight: IntArray) {
            KinoPlayerTransitionMathSupport.computeDownsampleSize(srcWidth, srcHeight, maxEdgePx, outWidthHeight)
        }

        @JvmStatic
        fun isBoundedPosterCardBounds(
            cardWidth: Float,
            cardHeight: Float,
            viewportWidth: Float,
            viewportHeight: Float,
        ): Boolean =
            KinoPlayerTransitionMathSupport.isBoundedPosterCardBounds(
                cardWidth,
                cardHeight,
                viewportWidth,
                viewportHeight,
            )

        @JvmStatic
        fun isBoundedPosterCardRect(
            candidateRect: RectF?,
            viewportWidth: Float,
            viewportHeight: Float,
        ): Boolean =
            KinoPlayerTransitionMathSupport.isBoundedPosterCardRect(
                candidateRect,
                viewportWidth,
                viewportHeight,
            )

        @JvmStatic
        fun resolvePortalParams(
            candidateOriginPx: RectF?,
            candidateRadiusPx: Float,
            viewportWidth: Float,
            viewportHeight: Float,
            posterReady: Boolean,
            posterBitmapWidth: Int,
            posterBitmapHeight: Int,
        ): PortalParams =
            KinoPlayerTransitionMathSupport.resolvePortalParams(
                candidateOriginPx,
                candidateRadiusPx,
                viewportWidth,
                viewportHeight,
                posterReady,
                posterBitmapWidth,
                posterBitmapHeight,
            )

        @JvmStatic
        fun computePosterCoverUv(
            fragX: Float,
            fragY: Float,
            rectLeft: Float,
            rectTop: Float,
            rectWidth: Float,
            rectHeight: Float,
            posterAspect: Float,
            outUv2: FloatArray,
        ) {
            KinoPlayerTransitionMathSupport.computePosterCoverUv(
                fragX,
                fragY,
                rectLeft,
                rectTop,
                rectWidth,
                rectHeight,
                posterAspect,
                outUv2,
            )
        }

        @JvmStatic
        fun isDescendantOf(ancestor: View?, candidate: View?): Boolean =
            KinoPlayerTransitionMathSupport.isDescendantOf(ancestor, candidate)

        @JvmStatic
        fun shouldPromoteDetailHardwareLayer(detailLayer: View?, posterView: View?): Boolean =
            KinoPlayerTransitionMathSupport.shouldPromoteDetailHardwareLayer(detailLayer, posterView)

        @JvmStatic
        fun shouldPromotePosterHardwareLayer(detailLayer: View?, posterView: View?): Boolean =
            KinoPlayerTransitionMathSupport.shouldPromotePosterHardwareLayer(detailLayer, posterView)

        @JvmStatic
        fun computePortalTargetRect(
            viewWidth: Float,
            viewHeight: Float,
            padLeft: Float,
            padTop: Float,
            padRight: Float,
            padBottom: Float,
            outRect4: FloatArray,
        ) {
            KinoPlayerTransitionMathSupport.computePortalTargetRect(
                viewWidth,
                viewHeight,
                padLeft,
                padTop,
                padRight,
                padBottom,
                outRect4,
            )
        }

        @JvmStatic
        fun captureDownsampledBackdrop(sourceView: View?): Bitmap? {
            if (sourceView == null) return null
            val w = sourceView.width
            val h = sourceView.height
            if (w <= 0 || h <= 0) return null
            val dims = IntArray(2)
            computeDownsampleSize(w, h, MAX_BACKDROP_EDGE_PX, dims)
            var bitmap: Bitmap? = null
            return try {
                bitmap = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.scale(dims[0].toFloat() / w.toFloat(), dims[1].toFloat() / h.toFloat())
                sourceView.draw(canvas)
                bitmap
            } catch (_: Throwable) {
                if (bitmap != null && !bitmap.isRecycled) bitmap.recycle()
                null
            }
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
            outScaleXYTranslateXY: FloatArray,
        ) {
            KinoPlayerTransitionMathSupport.computeSharedBoundsDeltas(
                originLeft,
                originTop,
                originRight,
                originBottom,
                targetLeftInRoot,
                targetTopInRoot,
                targetWidth,
                targetHeight,
                outScaleXYTranslateXY,
            )
        }

        @JvmStatic
        fun resolveDescendantRectInRoot(detailRoot: View?, descendant: View, outRect: Rect) {
            val w = descendant.width
            val h = descendant.height
            outRect.set(0, 0, w, h)
            if (detailRoot == null || detailRoot === descendant) return
            if (detailRoot is ViewGroup) {
                try {
                    detailRoot.offsetDescendantRectToMyCoords(descendant, outRect)
                    return
                } catch (_: IllegalArgumentException) {
                }
            }
            var offsetX = 0
            var offsetY = 0
            var cur: View? = descendant
            while (cur != null && cur !== detailRoot) {
                offsetX += cur.left
                offsetY += cur.top
                val p = cur.parent
                if (p is View) {
                    offsetX -= p.scrollX
                    offsetY -= p.scrollY
                    cur = p
                } else {
                    break
                }
            }
            outRect.set(offsetX, offsetY, offsetX + w, offsetY + h)
        }

        @JvmStatic
        fun animateSharedBoundsEnter(
            detailRoot: View?,
            heroPosterView: View?,
            originRectInRoot: Rect?,
            reducedMotion: Boolean,
            onComplete: Runnable?,
        ): TransitionHandle {
            if (detailRoot == null) {
                onComplete?.run()
                return NO_OP_HANDLE
            }
            if (reducedMotion || originRectInRoot == null || heroPosterView == null) {
                return runSimpleAlphaFade(
                    detailRoot,
                    0f,
                    1f,
                    MotionTokens.DURATION_FAST_MS,
                    true,
                    false,
                    onComplete,
                )
            }
            if (heroPosterView.width > 0 && heroPosterView.height > 0) {
                return launchSharedBoundsAnimator(detailRoot, heroPosterView, originRectInRoot, onComplete)
            }
            detailRoot.alpha = 0f
            return DeferredSharedBoundsHandle(detailRoot, heroPosterView, Rect(originRectInRoot), onComplete)
        }

        private fun launchSharedBoundsAnimator(
            detailRoot: View,
            heroPosterView: View,
            originRectInRoot: Rect,
            onComplete: Runnable?,
        ): TransitionHandle {
            val targetW = heroPosterView.width
            val targetH = heroPosterView.height
            if (targetW <= 0 || targetH <= 0) {
                return runSimpleAlphaFade(
                    detailRoot,
                    0f,
                    1f,
                    MotionTokens.DURATION_FAST_MS,
                    true,
                    false,
                    onComplete,
                )
            }
            val targetInRoot = Rect()
            resolveDescendantRectInRoot(detailRoot, heroPosterView, targetInRoot)
            val deltas = FloatArray(4)
            computeSharedBoundsDeltas(
                originRectInRoot.left.toFloat(),
                originRectInRoot.top.toFloat(),
                originRectInRoot.right.toFloat(),
                originRectInRoot.bottom.toFloat(),
                targetInRoot.left.toFloat(),
                targetInRoot.top.toFloat(),
                targetW.toFloat(),
                targetH.toFloat(),
                deltas,
            )
            val startScaleX = deltas[0]
            val startScaleY = deltas[1]
            val startDx = deltas[2]
            val startDy = deltas[3]

            detailRoot.alpha = 0f
            heroPosterView.pivotX = targetW * 0.5f
            heroPosterView.pivotY = targetH * 0.5f
            heroPosterView.scaleX = startScaleX
            heroPosterView.scaleY = startScaleY
            heroPosterView.translationX = startDx
            heroPosterView.translationY = startDy

            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = MotionTokens.DURATION_MOBILE_SHARED_BOUNDS_MS.toLong()
            animator.interpolator = MotionTokens.createDecelerateInterpolator()
            val finish =
                AtomicFinish(animator) {
                    detailRoot.alpha = 1f
                    heroPosterView.scaleX = 1f
                    heroPosterView.scaleY = 1f
                    heroPosterView.translationX = 0f
                    heroPosterView.translationY = 0f
                    onComplete?.run()
                }
            animator.addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                val inv = 1f - t
                detailRoot.alpha = t
                heroPosterView.scaleX = startScaleX + (1f - startScaleX) * t
                heroPosterView.scaleY = startScaleY + (1f - startScaleY) * t
                heroPosterView.translationX = startDx * inv
                heroPosterView.translationY = startDy * inv
            }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                }
            )
            val handle = AnimatorHandle(animator, finish)
            finish.bindDetachCancel(detailRoot, handle)
            try {
                animator.start()
            } catch (error: RuntimeException) {
                finish.runOnce()
                throw error
            }
            return handle
        }

        @JvmStatic
        fun animateTvPageFade(
            targetView: View?,
            fadeIn: Boolean,
            reducedMotion: Boolean,
            onComplete: Runnable?,
        ): TransitionHandle {
            val duration =
                if (reducedMotion) MotionTokens.DURATION_FAST_MS else MotionTokens.DURATION_TV_PAGE_FADE_MS
            return runSimpleAlphaFade(
                targetView,
                if (fadeIn) 0f else 1f,
                if (fadeIn) 1f else 0f,
                duration,
                reducedMotion,
                false,
                onComplete,
            )
        }

        @JvmStatic
        fun startDetailToPlayerTransition(
            overlayHost: ViewGroup?,
            detailLayer: View?,
            posterView: View?,
            optionalBackdrop: Bitmap?,
            ownsBackdrop: Boolean,
            optionalPosterBitmap: Bitmap?,
            posterOriginPx: RectF?,
            posterRadiusPx: Float,
            safeInsetsPx: Rect?,
            isTvDevice: Boolean,
            reducedMotion: Boolean,
            glassFreezeCallback: GlassFreezeCallback?,
            onComplete: Runnable?,
        ): TransitionHandle {
            val agslReady = Build.VERSION.SDK_INT >= 33 && !isTvDevice && !reducedMotion
            var backdrop = optionalBackdrop
            var recycleBackdrop = ownsBackdrop
            if (agslReady && backdrop == null && detailLayer != null) {
                backdrop = captureDownsampledBackdrop(detailLayer)
                recycleBackdrop = backdrop != null
            }
            var mode =
                resolveMode(
                    Build.VERSION.SDK_INT,
                    isTvDevice,
                    reducedMotion,
                    agslReady,
                    backdrop != null && !backdrop.isRecycled,
                )

            if (mode == Mode.API33_AGSL_SHADER && overlayHost != null && Build.VERSION.SDK_INT >= 33 && backdrop != null) {
                val handle =
                    Api33AgslRunner.start(
                        overlayHost,
                        detailLayer,
                        backdrop,
                        recycleBackdrop,
                        optionalPosterBitmap,
                        posterOriginPx,
                        posterRadiusPx,
                        safeInsetsPx,
                        onComplete,
                    )
                if (handle != null) {
                    return handle
                }
                if (recycleBackdrop && !backdrop.isRecycled) {
                    backdrop.recycle()
                }
                mode = Mode.API23_HARDWARE_RENDERNODE
            } else if (recycleBackdrop && backdrop != null && !backdrop.isRecycled) {
                backdrop.recycle()
            }

            if (mode == Mode.REDUCED_FADE) {
                return runSimpleAlphaFade(
                    detailLayer,
                    1f,
                    0f,
                    MotionTokens.DURATION_FAST_MS,
                    true,
                    true,
                    onComplete,
                )
            }

            if (mode == Mode.TV_LIGHTWEIGHT) {
                return runTvLightweightExit(detailLayer, posterView, onComplete)
            }

            return runApi23HardwareRenderNodeTransition(detailLayer, posterView, glassFreezeCallback, onComplete)
        }

        private fun runSimpleAlphaFade(
            target: View?,
            startAlpha: Float,
            endAlpha: Float,
            durationMs: Int,
            linear: Boolean,
            restoreAlphaAfterComplete: Boolean,
            onComplete: Runnable?,
        ): TransitionHandle {
            if (target == null || durationMs <= 0) {
                try {
                    if (target != null) target.alpha = endAlpha
                    onComplete?.run()
                } finally {
                    if (target != null && restoreAlphaAfterComplete) {
                        target.alpha = 1f
                    }
                }
                return NO_OP_HANDLE
            }
            target.alpha = startAlpha
            val animator = ValueAnimator.ofFloat(startAlpha, endAlpha)
            animator.duration = durationMs.toLong()
            animator.interpolator =
                if (linear) MotionTokens.createLinearInterpolator() else MotionTokens.createDecelerateInterpolator()
            val finish =
                AtomicFinish(animator) {
                    try {
                        target.alpha = endAlpha
                        onComplete?.run()
                    } finally {
                        if (restoreAlphaAfterComplete) {
                            target.alpha = 1f
                        }
                    }
                }
            animator.addUpdateListener { anim -> target.alpha = anim.animatedValue as Float }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                }
            )
            val handle = AnimatorHandle(animator, finish)
            finish.bindDetachCancel(target, handle)
            try {
                animator.start()
            } catch (error: RuntimeException) {
                finish.runOnce()
                throw error
            }
            return handle
        }

        @JvmStatic
        fun shouldUseTvHardwareExitLayer(sdkInt: Int): Boolean =
            !TvGlassTier.isWeakTvGpu() && KinoPlayerTransitionMathSupport.shouldUseTvHardwareExitLayer(sdkInt)

        @JvmStatic
        fun runTvLightweightExit(
            detailLayer: View?,
            posterView: View?,
            onComplete: Runnable?,
        ): TransitionHandle {
            if (detailLayer == null && posterView == null) {
                onComplete?.run()
                return NO_OP_HANDLE
            }
            val animatePoster = posterView != null && posterView !== detailLayer
            val allowHwExitLayer = shouldUseTvHardwareExitLayer(Build.VERSION.SDK_INT)
            val promoteDetailLayer =
                allowHwExitLayer && shouldPromoteDetailHardwareLayer(detailLayer, if (animatePoster) posterView else null)
            val promotePosterLayer =
                allowHwExitLayer && shouldPromotePosterHardwareLayer(detailLayer, if (animatePoster) posterView else null)
            val prevDetailLayer = detailLayer?.layerType ?: View.LAYER_TYPE_NONE
            val prevPosterLayer = if (animatePoster) posterView!!.layerType else View.LAYER_TYPE_NONE
            if (promoteDetailLayer && detailLayer != null) detailLayer.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (promotePosterLayer && posterView != null) posterView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = MotionTokens.DURATION_TV_PLAY_EXIT_MS.toLong()
            animator.interpolator = MotionTokens.createDecelerateInterpolator()
            val finish =
                AtomicFinish(animator) {
                    try {
                        onComplete?.run()
                    } finally {
                        if (detailLayer != null) {
                            if (promoteDetailLayer) detailLayer.setLayerType(prevDetailLayer, null)
                            detailLayer.scaleX = 1f
                            detailLayer.scaleY = 1f
                            detailLayer.translationY = 0f
                            detailLayer.alpha = 1f
                        }
                        if (animatePoster && posterView != null) {
                            if (promotePosterLayer) posterView.setLayerType(prevPosterLayer, null)
                            posterView.scaleX = 1f
                            posterView.scaleY = 1f
                            posterView.alpha = 1f
                        }
                    }
                }
            animator.addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                detailLayer?.alpha = 1f - t
                if (animatePoster && posterView != null) {
                    val s = 1f + 0.08f * t
                    posterView.scaleX = s
                    posterView.scaleY = s
                }
            }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                }
            )
            val handle = AnimatorHandle(animator, finish)
            finish.bindDetachCancel(detailLayer ?: posterView, handle)
            try {
                animator.start()
            } catch (error: RuntimeException) {
                finish.runOnce()
                throw error
            }
            return handle
        }

        @JvmStatic
        fun runApi23HardwareRenderNodeTransition(
            detailLayer: View?,
            posterView: View?,
            glassFreezeCallback: GlassFreezeCallback?,
            onComplete: Runnable?,
        ): TransitionHandle {
            if (detailLayer == null && posterView == null) {
                onComplete?.run()
                return NO_OP_HANDLE
            }
            val density =
                (detailLayer ?: posterView)!!.resources.displayMetrics.density
            val maxTranslateY = 18f * density
            val animatePoster = posterView != null && posterView !== detailLayer
            val promoteDetailLayer =
                shouldPromoteDetailHardwareLayer(detailLayer, if (animatePoster) posterView else null)
            val promotePosterLayer =
                shouldPromotePosterHardwareLayer(detailLayer, if (animatePoster) posterView else null)
            val prevDetailLayer = detailLayer?.layerType ?: View.LAYER_TYPE_NONE
            val prevPosterLayer = if (animatePoster) posterView!!.layerType else View.LAYER_TYPE_NONE

            glassFreezeCallback?.setGlassFrozen(true)
            if (promoteDetailLayer && detailLayer != null) detailLayer.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (promotePosterLayer && posterView != null) posterView.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            val animator = ValueAnimator.ofFloat(0f, 1f)
            animator.duration = MotionTokens.DURATION_EMPHASIZED_MS.toLong()
            animator.interpolator = MotionTokens.createStandardInterpolator()
            val finish =
                AtomicFinish(animator) {
                    try {
                        onComplete?.run()
                    } finally {
                        try {
                            if (detailLayer != null) {
                                if (promoteDetailLayer) detailLayer.setLayerType(prevDetailLayer, null)
                                detailLayer.scaleX = 1f
                                detailLayer.scaleY = 1f
                                detailLayer.translationY = 0f
                                detailLayer.alpha = 1f
                            }
                            if (animatePoster && posterView != null) {
                                if (promotePosterLayer) posterView.setLayerType(prevPosterLayer, null)
                                posterView.scaleX = 1f
                                posterView.scaleY = 1f
                                posterView.alpha = 1f
                            }
                        } finally {
                            glassFreezeCallback?.setGlassFrozen(false)
                        }
                    }
                }
            animator.addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                if (detailLayer != null) {
                    val bgScale = 1f - 0.08f * t
                    detailLayer.scaleX = bgScale
                    detailLayer.scaleY = bgScale
                    detailLayer.translationY = maxTranslateY * t
                    detailLayer.alpha = 1f - t
                }
                if (animatePoster && posterView != null) {
                    val posterScale = 1f + 0.10f * t
                    posterView.scaleX = posterScale
                    posterView.scaleY = posterScale
                    val posterAlpha = if (t < 0.45f) 1f else max(0f, 1f - (t - 0.45f) / 0.40f)
                    posterView.alpha = posterAlpha
                }
            }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                }
            )
            val handle = AnimatorHandle(animator, finish)
            finish.bindDetachCancel(detailLayer ?: posterView, handle)
            try {
                animator.start()
            } catch (error: RuntimeException) {
                finish.runOnce()
                throw error
            }
            return handle
        }
    }
}
