// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.glass

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Asynchronous backdrop-capturing Drawable that synthesizes a bounded liquid-glass
 * surface behind TV overlays, crossfading updates and falling back to solid tinting
 * when transparency reduction is enabled or hardware surfaces are unreadable.
 */
class GlassworkSurface private constructor(
    private val target: View,
    private val backdrop: View,
    private val radius: Float,
    private val options: Options,
) : Drawable(),
    View.OnAttachStateChangeListener,
    ViewTreeObserver.OnScrollChangedListener,
    ViewTreeObserver.OnGlobalLayoutListener {

    fun interface Options {
        fun reduceTransparency(): Boolean
    }

    /** Optional hook implemented by video surfaces to stage a readable backdrop frame. */
    interface FrameSource {
        fun prepareGlassFrame(ready: Runnable)
        fun glassFrameAdvancing(): Boolean
    }

    private object MainLooperHandler {
        val instance = Handler(Looper.getMainLooper())
    }

    companion object {
        private const val CROSSFADE_MS = 120L
        private const val SCROLL_DEBOUNCE_MS = 180L
        private const val BACKDROP_DEBOUNCE_MS = 160L
        private const val MIN_CAPTURE_INTERVAL_MS = 100L
        private const val BLOCKED_RETRY_DELAY_MS = 32L
        private const val MAX_BLOCKED_RETRIES = 24
        private const val MAX_CAPTURE_DIM = 384.0
        private const val MAX_CAPTURE_PIXELS = 24_576.0

        private val CAPTURING_FLAG = ThreadLocal<Boolean>()
        private val ACTIVE_SURFACES = ArrayList<WeakReference<GlassworkSurface>>()
        private val RENDER_EXECUTOR = ThreadPoolExecutor(
            0,
            1,
            15L,
            TimeUnit.SECONDS,
            ArrayBlockingQueue(4),
        )

        private fun uiHandler(): Handler = MainLooperHandler.instance

        @JvmStatic
        fun isCapturingBackdrop(): Boolean = CAPTURING_FLAG.get() == true

        @Suppress("DEPRECATION")
        @JvmStatic
        fun attach(target: View?, backdrop: View?, radius: Float, options: Options) {
            if (target == null || backdrop == null) return
            (target.background as? GlassworkSurface)?.let { old ->
                old.onViewDetachedFromWindow(target)
                target.removeOnAttachStateChangeListener(old)
            }
            val padLeft = target.paddingLeft
            val padTop = target.paddingTop
            val padRight = target.paddingRight
            val padBottom = target.paddingBottom

            val glass = GlassworkSurface(target, backdrop, radius, options)
            target.setBackgroundDrawable(glass)
            target.setPadding(padLeft, padTop, padRight, padBottom)
            target.addOnAttachStateChangeListener(glass)
            if (target.windowToken != null) {
                glass.onViewAttachedToWindow(target)
            }
        }

        /** Notifies attached glass surfaces sharing [root] that backdrop visuals changed. */
        @JvmStatic
        fun invalidateBackdrop(root: View?) {
            if (root == null) return
            for (idx in ACTIVE_SURFACES.size - 1 downTo 0) {
                val surface = ACTIVE_SURFACES[idx].get()
                if (surface == null || !surface.attached) {
                    ACTIVE_SURFACES.removeAt(idx)
                } else if (root === surface.backdrop || root.rootView === surface.backdrop.rootView) {
                    surface.onBackdropInvalidated()
                }
            }
        }

        /** Triggers an immediate recapture cycle for [target] if it uses a [GlassworkSurface]. */
        @JvmStatic
        fun forceRecapture(target: View?) {
            val surface = target?.background as? GlassworkSurface ?: return
            surface.blockedRetries = 0
            surface.dirty = true
            surface.lastCaptureUptimeMs = 0L
            surface.markDirtyAndSchedule()
        }

        /** Pure-JVM decision rule for retrying capture while a view is still laying out or fading in. */
        @JvmStatic
        fun shouldRetryBlockedCapture(
            attached: Boolean,
            pending: Boolean,
            dirty: Boolean,
            reduceTransparency: Boolean,
            shown: Boolean,
            alpha: Float,
            width: Int,
            height: Int,
            retryCount: Int,
        ): Boolean {
            if (!attached || pending || !dirty || reduceTransparency) return false
            val isVisibleAndMeasured = shown && alpha >= 0.01f && width > 0 && height > 0
            return !isVisibleAndMeasured && retryCount < MAX_BLOCKED_RETRIES
        }

        private fun locateFrameSource(node: View): FrameSource? {
            if (node.visibility != View.VISIBLE) return null
            if (node is FrameSource) return node
            if (node is ViewGroup) {
                for (i in 0 until node.childCount) {
                    locateFrameSource(node.getChildAt(i))?.let { return it }
                }
            }
            return null
        }

        private fun isAncestorOrSame(ancestor: View, descendant: View): Boolean {
            var cursor: View? = descendant
            while (cursor != null) {
                if (cursor === ancestor) return true
                cursor = cursor.parent as? View
            }
            return false
        }

        /** Rasterizes only ancestor backgrounds and preceding siblings so [stopView] never self-captures. */
        @Suppress("DEPRECATION")
        private fun drawBackdropLayers(canvas: Canvas, node: View, stopView: View) {
            if (node === stopView || node.visibility != View.VISIBLE || node.alpha <= 0f) return
            if (!isAncestorOrSame(node, stopView)) {
                if (node.background !is GlassworkSurface) {
                    node.draw(canvas)
                }
                return
            }
            node.background?.draw(canvas)
            if (node !is ViewGroup) return

            for (i in 0 until node.childCount) {
                val child = node.getChildAt(i)
                if (child === stopView) break
                val checkpoint = canvas.save()
                canvas.translate(
                    (child.left - node.scrollX).toFloat(),
                    (child.top - node.scrollY).toFloat(),
                )
                canvas.concat(child.matrix)
                if (child.alpha < 1f) {
                    canvas.saveLayerAlpha(
                        0f,
                        0f,
                        child.width.toFloat(),
                        child.height.toFloat(),
                        (child.alpha * 255f).toInt(),
                        Canvas.ALL_SAVE_FLAG,
                    )
                }
                drawBackdropLayers(canvas, child, stopView)
                canvas.restoreToCount(checkpoint)
                if (isAncestorOrSame(child, stopView)) break
            }
        }
    }

    private val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val boundsRect = RectF()
    private val bitmapSrcRect = RectF()
    private val shaderTransform = Matrix()
    private val targetLoc = IntArray(2)
    private val backdropLoc = IntArray(2)

    private var currentBitmap: Bitmap? = null
    private var previousBitmap: Bitmap? = null
    private var cachedShaderBitmap: Bitmap? = null
    private var cachedPrevShaderBitmap: Bitmap? = null
    private var currentShader: BitmapShader? = null
    private var previousShader: BitmapShader? = null
    private var crossfadeOriginMs = 0L

    private var rimGradient: LinearGradient? = null
    private var rimTop = Float.NaN
    private var rimBottom = Float.NaN

    private var backdropObserver: ViewTreeObserver? = null
    private var targetObserver: ViewTreeObserver? = null

    private var attached = false
    private var pending = false
    private var dirty = true
    private var scheduled = false
    private var captureGeneration = 0
    private var blockedRetries = 0
    private var drawableAlpha = 255

    private var prevWidth = -1
    private var prevHeight = -1
    private var prevLeft = Int.MIN_VALUE
    private var prevTop = Int.MIN_VALUE
    private var lastCaptureUptimeMs = 0L

    private val recaptureTask = Runnable {
        scheduled = false
        performCapture(frameReady = false)
    }

    override fun onViewAttachedToWindow(view: View) {
        if (attached) return
        attached = true
        blockedRetries = 0

        val backdropVto = backdrop.viewTreeObserver
        backdropObserver = backdropVto
        backdropVto.addOnScrollChangedListener(this)
        backdropVto.addOnGlobalLayoutListener(this)

        val targetVto = target.viewTreeObserver
        if (targetVto != null && targetVto !== backdropVto) {
            targetObserver = targetVto
            targetVto.addOnGlobalLayoutListener(this)
        }
        ACTIVE_SURFACES.add(WeakReference(this))
        markDirtyAndSchedule()
    }

    @Suppress("DEPRECATION")
    override fun onViewDetachedFromWindow(view: View) {
        attached = false
        captureGeneration++
        blockedRetries = 0
        pending = false

        currentBitmap = null
        previousBitmap = null
        cachedShaderBitmap = null
        cachedPrevShaderBitmap = null
        currentShader = null
        previousShader = null

        uiHandler().removeCallbacks(recaptureTask)
        scheduled = false

        backdropObserver?.let { vto ->
            if (vto.isAlive) {
                vto.removeOnScrollChangedListener(this)
                vto.removeGlobalOnLayoutListener(this)
            }
        }
        backdropObserver = null

        targetObserver?.let { vto ->
            if (vto.isAlive) {
                vto.removeGlobalOnLayoutListener(this)
            }
        }
        targetObserver = null

        for (idx in ACTIVE_SURFACES.size - 1 downTo 0) {
            val ref = ACTIVE_SURFACES[idx].get()
            if (ref == null || ref === this) {
                ACTIVE_SURFACES.removeAt(idx)
            }
        }
    }

    override fun onScrollChanged() {
        dirty = true
        if (!attached || options.reduceTransparency()) return
        uiHandler().removeCallbacks(recaptureTask)
        scheduled = true
        uiHandler().postDelayed(recaptureTask, SCROLL_DEBOUNCE_MS)
    }

    override fun onGlobalLayout() {
        val w = target.width
        val h = target.height
        val l = target.left
        val t = target.top
        if (w == prevWidth && h == prevHeight && l == prevLeft && t == prevTop && currentBitmap != null) {
            return
        }
        prevWidth = w
        prevHeight = h
        prevLeft = l
        prevTop = t
        markDirtyAndSchedule()
    }

    override fun draw(canvas: Canvas) {
        if (CAPTURING_FLAG.get() == true) return
        boundsRect.set(bounds)
        if (boundsRect.width() <= 0f || boundsRect.height() <= 0f) return

        val cornerRadius = min(radius, min(boundsRect.width(), boundsRect.height()) * 0.5f)
        drawPaint.style = Paint.Style.FILL

        val activeBmp = currentBitmap
        if (!options.reduceTransparency() && activeBmp != null && !activeBmp.isRecycled) {
            val elapsedMs = SystemClock.uptimeMillis() - crossfadeOriginMs
            val blend = if (crossfadeOriginMs > 0L && elapsedMs < CROSSFADE_MS) {
                max(0f, min(1f, elapsedMs / CROSSFADE_MS.toFloat()))
            } else {
                1f
            }

            if (blend < 1f) {
                drawPreviousLayer(canvas, cornerRadius)
            } else {
                previousBitmap = null
                cachedPrevShaderBitmap = null
                previousShader = null
            }

            if (cachedShaderBitmap !== activeBmp || currentShader == null) {
                cachedShaderBitmap = activeBmp
                currentShader = BitmapShader(activeBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            bitmapSrcRect.set(0f, 0f, activeBmp.width.toFloat(), activeBmp.height.toFloat())
            shaderTransform.setRectToRect(bitmapSrcRect, boundsRect, Matrix.ScaleToFit.FILL)
            currentShader?.setLocalMatrix(shaderTransform)
            drawPaint.shader = currentShader
            drawPaint.alpha = (drawableAlpha * blend).roundToInt()
            canvas.drawRoundRect(boundsRect, cornerRadius, cornerRadius, drawPaint)
            drawPaint.shader = null

            if (blend < 1f) invalidateSelf()
        } else {
            drawPaint.shader = null
            drawPaint.color = GlassworkMaterial.DARK_TINT
            drawPaint.alpha = drawableAlpha
            canvas.drawRoundRect(boundsRect, cornerRadius, cornerRadius, drawPaint)
        }

        drawSpecularRim(canvas, cornerRadius)
        scheduleCapture()
    }

    override fun setAlpha(alpha: Int) {
        drawableAlpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        drawPaint.colorFilter = filter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private fun drawPreviousLayer(canvas: Canvas, cornerRadius: Float) {
        val prevBmp = previousBitmap
        if (prevBmp != null && !prevBmp.isRecycled) {
            if (cachedPrevShaderBitmap !== prevBmp || previousShader == null) {
                cachedPrevShaderBitmap = prevBmp
                previousShader = BitmapShader(prevBmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            bitmapSrcRect.set(0f, 0f, prevBmp.width.toFloat(), prevBmp.height.toFloat())
            shaderTransform.setRectToRect(bitmapSrcRect, boundsRect, Matrix.ScaleToFit.FILL)
            previousShader?.setLocalMatrix(shaderTransform)
            drawPaint.shader = previousShader
        } else {
            drawPaint.shader = null
            drawPaint.color = GlassworkMaterial.DARK_TINT
        }
        drawPaint.alpha = drawableAlpha
        canvas.drawRoundRect(boundsRect, cornerRadius, cornerRadius, drawPaint)
    }

    private fun drawSpecularRim(canvas: Canvas, cornerRadius: Float) {
        val density = target.resources.displayMetrics.density
        if (rimGradient == null || rimTop != boundsRect.top || rimBottom != boundsRect.bottom) {
            rimTop = boundsRect.top
            rimBottom = boundsRect.bottom
            rimGradient = LinearGradient(
                0f,
                boundsRect.top,
                0f,
                boundsRect.bottom,
                intArrayOf(0x75ffffff, 0x12ffffff, 0x2effffff),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        drawPaint.shader = rimGradient
        drawPaint.alpha = drawableAlpha
        drawPaint.style = Paint.Style.STROKE
        drawPaint.strokeWidth = max(1f, density)
        val halfStroke = density * 0.5f
        boundsRect.inset(halfStroke, halfStroke)
        val insetRadius = max(0f, cornerRadius - halfStroke)
        canvas.drawRoundRect(boundsRect, insetRadius, insetRadius, drawPaint)
        drawPaint.shader = null
    }

    private fun markDirtyAndSchedule() {
        dirty = true
        invalidateSelf()
        scheduleCapture()
    }

    private fun onBackdropInvalidated() {
        dirty = true
        if (currentBitmap == null) {
            markDirtyAndSchedule()
            return
        }
        if (!attached || options.reduceTransparency()) {
            invalidateSelf()
            return
        }
        uiHandler().removeCallbacks(recaptureTask)
        scheduled = true
        uiHandler().postDelayed(recaptureTask, BACKDROP_DEBOUNCE_MS)
    }

    private fun scheduleCapture() {
        if (!attached || pending || scheduled || !dirty || options.reduceTransparency()) return
        scheduled = true
        val delayMs = if (currentBitmap == null) {
            0L
        } else {
            max(0L, MIN_CAPTURE_INTERVAL_MS - (SystemClock.uptimeMillis() - lastCaptureUptimeMs))
        }
        if (delayMs == 0L) {
            uiHandler().post(recaptureTask)
        } else {
            uiHandler().postDelayed(recaptureTask, delayMs)
        }
    }

    private fun performCapture(frameReady: Boolean) {
        if (!attached || pending || !dirty || options.reduceTransparency()) return

        val viewW = target.width
        val viewH = target.height
        if (!target.isShown || target.alpha < 0.01f || viewW <= 0 || viewH <= 0) {
            if (shouldRetryBlockedCapture(
                    attached = attached,
                    pending = pending,
                    dirty = dirty,
                    reduceTransparency = false,
                    shown = target.isShown,
                    alpha = target.alpha,
                    width = viewW,
                    height = viewH,
                    retryCount = blockedRetries,
                ) && !scheduled
            ) {
                blockedRetries++
                scheduled = true
                uiHandler().postDelayed(recaptureTask, BLOCKED_RETRY_DELAY_MS)
            }
            return
        }
        blockedRetries = 0

        val frameSource = locateFrameSource(backdrop)
        if (!frameReady && frameSource != null) {
            val token = captureGeneration
            pending = true
            try {
                frameSource.prepareGlassFrame {
                    if (!attached || captureGeneration != token) return@prepareGlassFrame
                    pending = false
                    performCapture(frameReady = true)
                }
            } catch (_: RuntimeException) {
                pending = false
                performCapture(frameReady = true)
            }
            return
        }

        val scale = min(
            1.0,
            min(
                MAX_CAPTURE_DIM / max(viewW, viewH),
                sqrt(MAX_CAPTURE_PIXELS / (viewW.toDouble() * viewH.toDouble())),
            ),
        )
        val capW = max(1, (viewW * scale).toInt())
        val capH = max(1, (viewH * scale).toInt())
        val scaleX = capW.toFloat() / viewW
        val scaleY = capH.toFloat() / viewH

        var capturedBitmap: Bitmap? = null
        try {
            capturedBitmap = Bitmap.createBitmap(capW, capH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(capturedBitmap)
            canvas.drawColor(GlassworkMaterial.DARK_TINT)
            target.getLocationOnScreen(targetLoc)
            backdrop.getLocationOnScreen(backdropLoc)
            canvas.scale(scaleX, scaleY)
            canvas.translate(
                (backdropLoc[0] - targetLoc[0]).toFloat(),
                (backdropLoc[1] - targetLoc[1]).toFloat(),
            )

            CAPTURING_FLAG.set(true)
            drawBackdropLayers(canvas, backdrop, target)

            val pixels = IntArray(capW * capH)
            capturedBitmap.getPixels(pixels, 0, capW, 0, 0, capW, capH)

            val token = captureGeneration
            val scaledDensity = target.resources.displayMetrics.density * scaleX
            pending = true
            dirty = false
            lastCaptureUptimeMs = SystemClock.uptimeMillis()

            RENDER_EXECUTOR.execute {
                var synthesized: Bitmap? = null
                try {
                    val outputPixels = GlassworkMaterial.render(
                        scene = pixels,
                        width = capW,
                        height = capH,
                        radius = radius * scaleX,
                        pixelsPerDp = scaledDensity,
                        dark = true,
                    )
                    synthesized = Bitmap.createBitmap(outputPixels, capW, capH, Bitmap.Config.ARGB_8888)
                } catch (_: Throwable) {
                    // Fallback to solid tint on OOM or kernel failure.
                } finally {
                    val finished = synthesized
                    uiHandler().post {
                        if (captureGeneration != token || !attached) return@post
                        pending = false
                        if (finished != null && finished !== currentBitmap) {
                            previousBitmap = currentBitmap
                            cachedPrevShaderBitmap = null
                            previousShader = null
                            crossfadeOriginMs = SystemClock.uptimeMillis()
                        }
                        currentBitmap = finished
                        if (frameSource != null && frameSource.glassFrameAdvancing()) {
                            dirty = true
                        }
                        invalidateSelf()
                        scheduleCapture()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            pending = false
            dirty = true
            lastCaptureUptimeMs = SystemClock.uptimeMillis()
            scheduleCapture()
        } catch (_: RuntimeException) {
            pending = false
            dirty = false
            currentBitmap = null
        } finally {
            CAPTURING_FLAG.remove()
            capturedBitmap?.recycle()
        }
    }
}
