// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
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
 * Tiered transition engine for Detail -> Player and Poster -> Detail animations across Android TV
 * and mobile/tablet form factors (API 23+ RenderNode/hardware layers, TV lightweight fade, API 33+ AGSL).
 */
class PlayerTransitionHelper private constructor() {

    enum class Mode {
        REDUCED_FADE,
        TV_LIGHTWEIGHT,
        API33_AGSL_SHADER,
        API23_HARDWARE_RENDERNODE,
    }

    fun interface GlassFreezeCallback {
        fun setGlassFrozen(frozen: Boolean)
    }

    interface TransitionHandle {
        fun cancel()
        fun isRunning(): Boolean
    }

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

    private class OneShotFinish(
        private val animator: ValueAnimator?,
        private val cleanup: Runnable,
    ) {
        private var watchedView: View? = null
        private var detachWatcher: View.OnAttachStateChangeListener? = null
        private var completed = false

        fun attachDetachCancel(view: View?, handle: TransitionHandle?) {
            if (view == null || handle == null || completed) return
            watchedView = view
            val listener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit
                override fun onViewDetachedFromWindow(v: View) = handle.cancel()
            }
            detachWatcher = listener
            view.addOnAttachStateChangeListener(listener)
        }

        fun runOnce() {
            if (completed) return
            completed = true
            try {
                cleanup.run()
            } finally {
                val v = watchedView
                val l = detachWatcher
                if (v != null && l != null) {
                    v.removeOnAttachStateChangeListener(l)
                    watchedView = null
                    detachWatcher = null
                }
                animator?.removeAllUpdateListeners()
                animator?.removeAllListeners()
            }
        }
    }

    private class ValueAnimatorHandle(
        private val animator: ValueAnimator,
        private val finish: OneShotFinish,
    ) : TransitionHandle {
        override fun cancel() {
            if (animator.isStarted || animator.isRunning) animator.cancel()
            finish.runOnce()
        }

        override fun isRunning(): Boolean = animator.isRunning
    }

    private class AgslPortalOverlay(
        context: Context,
        private val backdrop: Bitmap,
        poster: Bitmap?,
        posterOriginPx: RectF?,
        posterRadiusPx: Float,
        safeInsetsPx: Rect?,
    ) : View(context) {
        private val shader = RuntimeShader(AGSL_PLAYER_ENTER_SOURCE)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val fallbackPixel: Bitmap?
        private val originRect: RectF? = posterOriginPx?.let { RectF(it) }
        private val originRadius: Float = max(0f, posterRadiusPx)
        private val posterReady: Boolean = poster != null && !poster.isRecycled
        private val posterW: Int
        private val posterH: Int
        private val insetLeft: Float = max(0, safeInsetsPx?.left ?: 0).toFloat()
        private val insetTop: Float = max(0, safeInsetsPx?.top ?: 0).toFloat()
        private val insetRight: Float = max(0, safeInsetsPx?.right ?: 0).toFloat()
        private val insetBottom: Float = max(0, safeInsetsPx?.bottom ?: 0).toFloat()

        private var lastW = -1
        private var lastH = -1
        private var resolvedPortal: PortalParams? = null
        private var progress = 0f
        private var disposed = false
        private var detachCancel: Runnable? = null

        init {
            isClickable = false
            isFocusable = false
            shader.setInputShader("uBackdropTex", BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            shader.setFloatUniform("uBackdropTexSize", backdrop.width.toFloat(), backdrop.height.toFloat())

            val boundPoster = if (posterReady && poster != null) {
                fallbackPixel = null
                poster
            } else {
                Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { fallbackPixel = it }
            }
            posterW = boundPoster.width
            posterH = boundPoster.height
            shader.setInputShader("uPosterTex", BitmapShader(boundPoster, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP))
            shader.setFloatUniform("uPosterTexSize", posterW.toFloat(), posterH.toFloat())
            paint.shader = shader
        }

        fun onDetachCancel(action: Runnable?) {
            detachCancel = action
        }

        fun updateProgress(value: Float) {
            progress = value.coerceIn(0f, 1f)
            invalidate()
        }

        fun dispose(recycleBackdrop: Boolean) {
            if (disposed) return
            disposed = true
            detachCancel = null
            paint.shader = null
            if (fallbackPixel != null && !fallbackPixel.isRecycled) fallbackPixel.recycle()
            if (recycleBackdrop && !backdrop.isRecycled) backdrop.recycle()
        }

        override fun onDetachedFromWindow() {
            if (!disposed) detachCancel?.run()
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            if (disposed) return
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return
            var portal = resolvedPortal
            if (portal == null || w != lastW || h != lastH) {
                lastW = w
                lastH = h
                portal = resolvePortalParams(originRect, originRadius, w.toFloat(), h.toFloat(), posterReady, posterW, posterH)
                resolvedPortal = portal
            }
            val tilt = (0.10 * sin(PI * progress)).toFloat()
            shader.setFloatUniform("uViewport", w.toFloat(), h.toFloat())
            shader.setFloatUniform("uProgress", progress)
            shader.setFloatUniform("uRecedeTilt", tilt)
            shader.setFloatUniform("uPosterOrigin", portal.originLeft, portal.originTop, portal.originWidth, portal.originHeight)
            shader.setFloatUniform("uSafePadding", insetLeft, insetTop, insetRight, insetBottom)
            shader.setFloatUniform("uPosterRadius", portal.radiusPx)
            shader.setFloatUniform("uPosterAvailable", portal.posterAvailable)
            shader.setFloatUniform("uPosterAspect", portal.posterAspect)
            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        }
    }

    private class PendingSharedBoundsHandle(
        private val detailRoot: View,
        private val heroPosterView: View,
        private val originRect: Rect,
        private val onComplete: Runnable?,
    ) : TransitionHandle, ViewTreeObserver.OnPreDrawListener, View.OnAttachStateChangeListener {
        private var observer: ViewTreeObserver? = detailRoot.viewTreeObserver
        private var runningHandle: TransitionHandle? = null
        private var settled = false

        init {
            val vto = observer
            if (vto != null && vto.isAlive) {
                vto.addOnPreDrawListener(this)
                detailRoot.addOnAttachStateChangeListener(this)
            } else {
                settled = true
                detailRoot.alpha = 1f
                onComplete?.run()
            }
        }

        private fun unbind() {
            val vto = observer
            observer = null
            if (vto != null && vto.isAlive) {
                vto.removeOnPreDrawListener(this)
            } else {
                detailRoot.viewTreeObserver?.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
            }
            detailRoot.removeOnAttachStateChangeListener(this)
        }

        override fun onPreDraw(): Boolean {
            unbind()
            if (settled) return true
            settled = true
            runningHandle = startSharedBoundsAnimator(detailRoot, heroPosterView, originRect, onComplete)
            return true
        }

        override fun onViewAttachedToWindow(v: View) = Unit

        override fun onViewDetachedFromWindow(v: View) = cancel()

        override fun cancel() {
            unbind()
            val handle = runningHandle
            if (handle != null) {
                handle.cancel()
                return
            }
            if (!settled) {
                settled = true
                detailRoot.alpha = 1f
                onComplete?.run()
            }
        }

        override fun isRunning(): Boolean = runningHandle?.isRunning() ?: !settled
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

        private val IDLE_HANDLE: TransitionHandle = object : TransitionHandle {
            override fun cancel() = Unit
            override fun isRunning(): Boolean = false
        }

        private fun launchValueAnimator(
            startVal: Float,
            endVal: Float,
            durationMs: Long,
            interpolator: TimeInterpolator,
            detachWatchView: View?,
            onUpdate: (Float) -> Unit,
            onFinish: () -> Unit,
        ): TransitionHandle {
            val animator = ValueAnimator.ofFloat(startVal, endVal).apply {
                duration = durationMs
                this.interpolator = interpolator
            }
            val finish = OneShotFinish(animator, Runnable { onFinish() })
            animator.addUpdateListener { anim -> onUpdate(anim.animatedValue as Float) }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                },
            )
            val handle = ValueAnimatorHandle(animator, finish)
            if (detachWatchView != null) finish.attachDetachCancel(detachWatchView, handle)
            try {
                animator.start()
            } catch (err: RuntimeException) {
                finish.runOnce()
                throw err
            }
            return handle
        }

        private fun resetViewTransform(view: View) {
            view.scaleX = 1f
            view.scaleY = 1f
            view.translationY = 0f
            view.alpha = 1f
        }

        private fun startAgslOverlay(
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
            val overlay = try {
                AgslPortalOverlay(overlayHost.context, backdrop, poster, posterOriginPx, posterRadiusPx, safeInsetsPx)
            } catch (_: Throwable) {
                return null
            }
            overlayHost.addView(overlay, FrameLayout.LayoutParams(-1, -1))
            detailLayer?.alpha = 0f

            val animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = MotionTokens.DURATION_TRANSITION_ENTER_MS.toLong()
                interpolator = MotionTokens.createLinearInterpolator()
            }
            val finish = OneShotFinish(
                animator,
                Runnable {
                    try {
                        onComplete?.run()
                    } finally {
                        try {
                            (overlay.parent as? ViewGroup)?.removeView(overlay)
                            overlay.dispose(ownsBackdrop)
                        } finally {
                            detailLayer?.let { resetViewTransform(it) }
                        }
                    }
                },
            )
            animator.addUpdateListener { anim -> overlay.updateProgress(anim.animatedValue as Float) }
            animator.addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) = finish.runOnce()
                    override fun onAnimationCancel(animation: Animator) = finish.runOnce()
                },
            )
            val handle = ValueAnimatorHandle(animator, finish)
            overlay.onDetachCancel { handle.cancel() }
            try {
                animator.start()
            } catch (err: RuntimeException) {
                finish.runOnce()
                throw err
            }
            return handle
        }

        @JvmStatic
        fun resolveMode(
            sdkInt: Int,
            isTvDevice: Boolean,
            reducedMotion: Boolean,
            agslAvailable: Boolean,
            hasBackdrop: Boolean,
        ): Mode = KinoPlayerTransitionMathSupport.resolveMode(sdkInt, isTvDevice, reducedMotion, agslAvailable, hasBackdrop)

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
        ): Boolean = KinoPlayerTransitionMathSupport.isBoundedPosterCardBounds(cardWidth, cardHeight, viewportWidth, viewportHeight)

        @JvmStatic
        fun isBoundedPosterCardRect(
            candidateRect: RectF?,
            viewportWidth: Float,
            viewportHeight: Float,
        ): Boolean = KinoPlayerTransitionMathSupport.isBoundedPosterCardRect(candidateRect, viewportWidth, viewportHeight)

        @JvmStatic
        fun resolvePortalParams(
            candidateOriginPx: RectF?,
            candidateRadiusPx: Float,
            viewportWidth: Float,
            viewportHeight: Float,
            posterReady: Boolean,
            posterBitmapWidth: Int,
            posterBitmapHeight: Int,
        ): PortalParams = KinoPlayerTransitionMathSupport.resolvePortalParams(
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
            var bmp: Bitmap? = null
            return try {
                bmp = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bmp)
                canvas.scale(dims[0].toFloat() / w.toFloat(), dims[1].toFloat() / h.toFloat())
                sourceView.draw(canvas)
                bmp
            } catch (_: Throwable) {
                if (bmp != null && !bmp.isRecycled) bmp.recycle()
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
            var dx = 0
            var dy = 0
            var node: View? = descendant
            while (node != null && node !== detailRoot) {
                dx += node.left
                dy += node.top
                val parent = node.parent
                if (parent is View) {
                    dx -= parent.scrollX
                    dy -= parent.scrollY
                    node = parent
                } else {
                    break
                }
            }
            outRect.set(dx, dy, dx + w, dy + h)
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
                return IDLE_HANDLE
            }
            if (reducedMotion || originRectInRoot == null || heroPosterView == null) {
                return runAlphaFade(detailRoot, 0f, 1f, MotionTokens.DURATION_FAST_MS, linear = true, restoreAfter = false, onComplete)
            }
            if (heroPosterView.width > 0 && heroPosterView.height > 0) {
                return startSharedBoundsAnimator(detailRoot, heroPosterView, originRectInRoot, onComplete)
            }
            detailRoot.alpha = 0f
            return PendingSharedBoundsHandle(detailRoot, heroPosterView, Rect(originRectInRoot), onComplete)
        }

        private fun startSharedBoundsAnimator(
            detailRoot: View,
            heroPosterView: View,
            originRect: Rect,
            onComplete: Runnable?,
        ): TransitionHandle {
            val targetW = heroPosterView.width
            val targetH = heroPosterView.height
            if (targetW <= 0 || targetH <= 0) {
                return runAlphaFade(detailRoot, 0f, 1f, MotionTokens.DURATION_FAST_MS, linear = true, restoreAfter = false, onComplete)
            }
            val targetRect = Rect()
            resolveDescendantRectInRoot(detailRoot, heroPosterView, targetRect)
            val deltas = FloatArray(4)
            computeSharedBoundsDeltas(
                originRect.left.toFloat(),
                originRect.top.toFloat(),
                originRect.right.toFloat(),
                originRect.bottom.toFloat(),
                targetRect.left.toFloat(),
                targetRect.top.toFloat(),
                targetW.toFloat(),
                targetH.toFloat(),
                deltas,
            )
            val startSx = deltas[0]
            val startSy = deltas[1]
            val startDx = deltas[2]
            val startDy = deltas[3]

            detailRoot.alpha = 0f
            heroPosterView.pivotX = targetW * 0.5f
            heroPosterView.pivotY = targetH * 0.5f
            heroPosterView.scaleX = startSx
            heroPosterView.scaleY = startSy
            heroPosterView.translationX = startDx
            heroPosterView.translationY = startDy

            return launchValueAnimator(
                startVal = 0f,
                endVal = 1f,
                durationMs = MotionTokens.DURATION_MOBILE_SHARED_BOUNDS_MS.toLong(),
                interpolator = MotionTokens.createDecelerateInterpolator(),
                detachWatchView = detailRoot,
                onUpdate = { t ->
                    val inv = 1f - t
                    detailRoot.alpha = t
                    heroPosterView.scaleX = startSx + (1f - startSx) * t
                    heroPosterView.scaleY = startSy + (1f - startSy) * t
                    heroPosterView.translationX = startDx * inv
                    heroPosterView.translationY = startDy * inv
                },
                onFinish = {
                    detailRoot.alpha = 1f
                    heroPosterView.scaleX = 1f
                    heroPosterView.scaleY = 1f
                    heroPosterView.translationX = 0f
                    heroPosterView.translationY = 0f
                    onComplete?.run()
                },
            )
        }

        @JvmStatic
        fun animateTvPageFade(
            targetView: View?,
            fadeIn: Boolean,
            reducedMotion: Boolean,
            onComplete: Runnable?,
        ): TransitionHandle {
            val duration = if (reducedMotion) MotionTokens.DURATION_FAST_MS else MotionTokens.DURATION_TV_PAGE_FADE_MS
            return runAlphaFade(
                target = targetView,
                fromAlpha = if (fadeIn) 0f else 1f,
                toAlpha = if (fadeIn) 1f else 0f,
                durationMs = duration,
                linear = reducedMotion,
                restoreAfter = false,
                onComplete = onComplete,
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
            val agslCapable = Build.VERSION.SDK_INT >= 33 && !isTvDevice && !reducedMotion
            var backdrop = optionalBackdrop
            var shouldRecycle = ownsBackdrop
            if (agslCapable && backdrop == null && detailLayer != null) {
                backdrop = captureDownsampledBackdrop(detailLayer)
                shouldRecycle = backdrop != null
            }
            var tier = resolveMode(
                Build.VERSION.SDK_INT,
                isTvDevice,
                reducedMotion,
                agslCapable,
                backdrop != null && !backdrop.isRecycled,
            )

            if (tier == Mode.API33_AGSL_SHADER && overlayHost != null && Build.VERSION.SDK_INT >= 33 && backdrop != null) {
                val handle = startAgslOverlay(
                    overlayHost,
                    detailLayer,
                    backdrop,
                    shouldRecycle,
                    optionalPosterBitmap,
                    posterOriginPx,
                    posterRadiusPx,
                    safeInsetsPx,
                    onComplete,
                )
                if (handle != null) return handle
                if (shouldRecycle && !backdrop.isRecycled) backdrop.recycle()
                tier = Mode.API23_HARDWARE_RENDERNODE
            } else if (shouldRecycle && backdrop != null && !backdrop.isRecycled) {
                backdrop.recycle()
            }

            return when (tier) {
                Mode.REDUCED_FADE -> runAlphaFade(
                    detailLayer,
                    1f,
                    0f,
                    MotionTokens.DURATION_FAST_MS,
                    linear = true,
                    restoreAfter = true,
                    onComplete = onComplete,
                )
                Mode.TV_LIGHTWEIGHT -> runTvLightweightExit(detailLayer, posterView, onComplete)
                else -> runApi23HardwareRenderNodeTransition(detailLayer, posterView, glassFreezeCallback, onComplete)
            }
        }

        private fun runAlphaFade(
            target: View?,
            fromAlpha: Float,
            toAlpha: Float,
            durationMs: Int,
            linear: Boolean,
            restoreAfter: Boolean,
            onComplete: Runnable?,
        ): TransitionHandle {
            if (target == null || durationMs <= 0) {
                try {
                    target?.alpha = toAlpha
                    onComplete?.run()
                } finally {
                    if (target != null && restoreAfter) target.alpha = 1f
                }
                return IDLE_HANDLE
            }
            target.alpha = fromAlpha
            return launchValueAnimator(
                startVal = fromAlpha,
                endVal = toAlpha,
                durationMs = durationMs.toLong(),
                interpolator = if (linear) MotionTokens.createLinearInterpolator() else MotionTokens.createDecelerateInterpolator(),
                detachWatchView = target,
                onUpdate = { v -> target.alpha = v },
                onFinish = {
                    try {
                        target.alpha = toAlpha
                        onComplete?.run()
                    } finally {
                        if (restoreAfter) target.alpha = 1f
                    }
                },
            )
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
                return IDLE_HANDLE
            }
            val animatePoster = posterView != null && posterView !== detailLayer
            val posterTarget = if (animatePoster) posterView else null
            val allowHw = shouldUseTvHardwareExitLayer(Build.VERSION.SDK_INT)
            val promoteDetail = allowHw && shouldPromoteDetailHardwareLayer(detailLayer, posterTarget)
            val promotePoster = allowHw && shouldPromotePosterHardwareLayer(detailLayer, posterTarget)
            val prevDetailLayer = detailLayer?.layerType ?: View.LAYER_TYPE_NONE
            val prevPosterLayer = posterTarget?.layerType ?: View.LAYER_TYPE_NONE
            if (promoteDetail) detailLayer?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (promotePoster) posterTarget?.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            return launchValueAnimator(
                startVal = 0f,
                endVal = 1f,
                durationMs = MotionTokens.DURATION_TV_PLAY_EXIT_MS.toLong(),
                interpolator = MotionTokens.createDecelerateInterpolator(),
                detachWatchView = detailLayer ?: posterView,
                onUpdate = { t ->
                    detailLayer?.alpha = 1f - t
                    if (posterTarget != null) {
                        val s = 1f + 0.08f * t
                        posterTarget.scaleX = s
                        posterTarget.scaleY = s
                    }
                },
                onFinish = {
                    try {
                        onComplete?.run()
                    } finally {
                        if (detailLayer != null) {
                            if (promoteDetail) detailLayer.setLayerType(prevDetailLayer, null)
                            resetViewTransform(detailLayer)
                        }
                        if (posterTarget != null) {
                            if (promotePoster) posterTarget.setLayerType(prevPosterLayer, null)
                            posterTarget.scaleX = 1f
                            posterTarget.scaleY = 1f
                            posterTarget.alpha = 1f
                        }
                    }
                },
            )
        }

        @JvmStatic
        fun runApi23HardwareRenderNodeTransition(
            detailLayer: View?,
            posterView: View?,
            glassFreezeCallback: GlassFreezeCallback?,
            onComplete: Runnable?,
        ): TransitionHandle {
            val anchorView = detailLayer ?: posterView
            if (anchorView == null) {
                onComplete?.run()
                return IDLE_HANDLE
            }
            val density = anchorView.resources.displayMetrics.density
            val maxShiftY = 18f * density
            val animatePoster = posterView != null && posterView !== detailLayer
            val posterTarget = if (animatePoster) posterView else null
            val promoteDetail = shouldPromoteDetailHardwareLayer(detailLayer, posterTarget)
            val promotePoster = shouldPromotePosterHardwareLayer(detailLayer, posterTarget)
            val prevDetailLayer = detailLayer?.layerType ?: View.LAYER_TYPE_NONE
            val prevPosterLayer = posterTarget?.layerType ?: View.LAYER_TYPE_NONE

            glassFreezeCallback?.setGlassFrozen(true)
            if (promoteDetail) detailLayer?.setLayerType(View.LAYER_TYPE_HARDWARE, null)
            if (promotePoster) posterTarget?.setLayerType(View.LAYER_TYPE_HARDWARE, null)

            return launchValueAnimator(
                startVal = 0f,
                endVal = 1f,
                durationMs = MotionTokens.DURATION_EMPHASIZED_MS.toLong(),
                interpolator = MotionTokens.createStandardInterpolator(),
                detachWatchView = detailLayer ?: posterView,
                onUpdate = { t ->
                    if (detailLayer != null) {
                        val bgScale = 1f - 0.08f * t
                        detailLayer.scaleX = bgScale
                        detailLayer.scaleY = bgScale
                        detailLayer.translationY = maxShiftY * t
                        detailLayer.alpha = 1f - t
                    }
                    if (posterTarget != null) {
                        val posterScale = 1f + 0.10f * t
                        posterTarget.scaleX = posterScale
                        posterTarget.scaleY = posterScale
                        posterTarget.alpha = if (t < 0.45f) 1f else max(0f, 1f - (t - 0.45f) / 0.40f)
                    }
                },
                onFinish = {
                    try {
                        onComplete?.run()
                    } finally {
                        try {
                            if (detailLayer != null) {
                                if (promoteDetail) detailLayer.setLayerType(prevDetailLayer, null)
                                resetViewTransform(detailLayer)
                            }
                            if (posterTarget != null) {
                                if (promotePoster) posterTarget.setLayerType(prevPosterLayer, null)
                                posterTarget.scaleX = 1f
                                posterTarget.scaleY = 1f
                                posterTarget.alpha = 1f
                            }
                        } finally {
                            glassFreezeCallback?.setGlassFrozen(false)
                        }
                    }
                },
            )
        }
    }
}
