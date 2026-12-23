// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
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

/** Bounded backdrop capture for API 14+. Unreadable video/hardware surfaces use the tint fallback. */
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

    /** Implemented by a native video view; older clients need no PixelCopy API reference. */
    interface FrameSource {
        fun prepareGlassFrame(ready: Runnable)
        fun glassFrameAdvancing(): Boolean
    }

    private object MainHolder {
        val INSTANCE = Handler(Looper.getMainLooper())
    }

    companion object {
        private const val CROSSFADE_DURATION_MS = 120L
        private val CAPTURING = ThreadLocal<Boolean>()
        private val SURFACES = ArrayList<WeakReference<GlassworkSurface>>()
        private val WORK = ThreadPoolExecutor(0, 1, 15, TimeUnit.SECONDS, ArrayBlockingQueue(4))

        private fun mainHandler(): Handler = MainHolder.INSTANCE

        @JvmStatic
        fun isCapturingBackdrop(): Boolean = CAPTURING.get() == true

        @Suppress("DEPRECATION")
        @JvmStatic
        fun attach(target: View?, backdrop: View?, radius: Float, options: Options) {
            if (target == null || backdrop == null) return
            val existingBg = target.background
            if (existingBg is GlassworkSurface) {
                existingBg.onViewDetachedFromWindow(target)
                target.removeOnAttachStateChangeListener(existingBg)
            }
            val l = target.paddingLeft
            val t = target.paddingTop
            val r = target.paddingRight
            val b = target.paddingBottom
            val surface = GlassworkSurface(target, backdrop, radius, options)
            target.setBackgroundDrawable(surface)
            target.setPadding(l, t, r, b)
            target.addOnAttachStateChangeListener(surface)
            if (target.windowToken != null) surface.onViewAttachedToWindow(target)
        }

        /** Call when an asynchronously loaded image or ambient background changes. UI thread only. */
        @JvmStatic
        fun invalidateBackdrop(root: View?) {
            if (root == null) return
            for (i in SURFACES.size - 1 downTo 0) {
                val s = SURFACES[i].get()
                if (s == null || !s.attached) {
                    SURFACES.removeAt(i)
                } else if (root === s.backdrop || root.rootView === s.backdrop.rootView) {
                    s.backdropChanged()
                }
            }
        }

        /** Forces an immediate recapture for a specific glass view (e.g. after dialog entrance). */
        @JvmStatic
        fun forceRecapture(target: View?) {
            val surface = target?.background as? GlassworkSurface ?: return
            surface.retryCount = 0
            surface.dirty = true
            surface.lastCapture = 0L
            surface.changed()
        }

        /** Pure-JVM helper determining whether capture should retry instead of abandoning silently. */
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
            val ready = shown && alpha >= 0.01f && width > 0 && height > 0
            return !ready && retryCount < 24
        }

        private fun findFrameSource(view: View): FrameSource? {
            if (view.visibility != View.VISIBLE) return null
            if (view is FrameSource) return view
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    val found = findFrameSource(view.getChildAt(i))
                    if (found != null) return found
                }
            }
            return null
        }

        private fun contains(parent: View, child: View): Boolean {
            var at: View? = child
            while (at != null) {
                if (at === parent) return true
                at = at.parent as? View
            }
            return false
        }

        /** Ancestor backgrounds and earlier siblings only: never rasterize the target's text into glass. */
        @Suppress("DEPRECATION")
        private fun drawBehind(canvas: Canvas, view: View, stop: View) {
            if (view === stop || view.visibility != View.VISIBLE || view.alpha <= 0f) return
            if (!contains(view, stop)) {
                if (view.background !is GlassworkSurface) view.draw(canvas)
                return
            }
            view.background?.draw(canvas)
            if (view !is ViewGroup) return
            for (i in 0 until view.childCount) {
                val child = view.getChildAt(i)
                if (child === stop) break
                val save = canvas.save()
                canvas.translate(
                    (child.left - view.scrollX).toFloat(),
                    (child.top - view.scrollY).toFloat(),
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
                drawBehind(canvas, child, stop)
                canvas.restoreToCount(save)
                if (contains(child, stop)) break
            }
        }
    }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val srcRect = RectF()
    private val shaderMatrix = Matrix()
    private val screen = IntArray(2)
    private val base = IntArray(2)
    private var material: Bitmap? = null
    private var prevMaterial: Bitmap? = null
    private var shaderBitmap: Bitmap? = null
    private var prevShaderBitmap: Bitmap? = null
    private var materialShader: BitmapShader? = null
    private var prevMaterialShader: BitmapShader? = null
    private var crossfadeStartMs = 0L
    private var bevelShader: LinearGradient? = null
    private var bevelTop = Float.NaN
    private var bevelBottom = Float.NaN
    private var observer: ViewTreeObserver? = null
    private var targetObserver: ViewTreeObserver? = null
    private var attached = false
    private var pending = false
    private var dirty = true
    private var scheduled = false
    private var generation = 0
    private var retryCount = 0
    private var opacity = 255
    private var lastW = -1
    private var lastH = -1
    private var lastL = Int.MIN_VALUE
    private var lastT = Int.MIN_VALUE
    private var lastCapture = 0L

    private val refresh = Runnable {
        scheduled = false
        capture(false)
    }

    override fun onViewAttachedToWindow(view: View) {
        if (attached) return
        attached = true
        retryCount = 0
        val vto = backdrop.viewTreeObserver
        observer = vto
        vto.addOnScrollChangedListener(this)
        vto.addOnGlobalLayoutListener(this)
        val tvto = target.viewTreeObserver
        if (tvto != null && tvto !== vto) {
            targetObserver = tvto
            tvto.addOnGlobalLayoutListener(this)
        }
        SURFACES.add(WeakReference(this))
        changed()
    }

    @Suppress("DEPRECATION")
    override fun onViewDetachedFromWindow(view: View) {
        attached = false
        generation++
        retryCount = 0
        pending = false
        material = null
        prevMaterial = null
        shaderBitmap = null
        prevShaderBitmap = null
        materialShader = null
        prevMaterialShader = null
        mainHandler().removeCallbacks(refresh)
        scheduled = false
        observer?.let { obs ->
            if (obs.isAlive) {
                obs.removeOnScrollChangedListener(this)
                obs.removeGlobalOnLayoutListener(this)
            }
        }
        observer = null
        targetObserver?.let { obs ->
            if (obs.isAlive) {
                obs.removeGlobalOnLayoutListener(this)
            }
        }
        targetObserver = null
        for (i in SURFACES.size - 1 downTo 0) {
            val s = SURFACES[i].get()
            if (s == null || s === this) SURFACES.removeAt(i)
        }
    }

    override fun onScrollChanged() {
        dirty = true
        if (!attached || options.reduceTransparency()) return
        mainHandler().removeCallbacks(refresh)
        scheduled = true
        mainHandler().postDelayed(refresh, 180L)
    }

    override fun onGlobalLayout() {
        val w = target.width
        val h = target.height
        val l = target.left
        val t = target.top
        if (w == lastW && h == lastH && l == lastL && t == lastT && material != null) return
        lastW = w
        lastH = h
        lastL = l
        lastT = t
        changed()
    }

    private fun changed() {
        dirty = true
        invalidateSelf()
        schedule()
    }

    private fun backdropChanged() {
        dirty = true
        if (material == null) {
            changed()
            return
        }
        if (!attached || options.reduceTransparency()) {
            invalidateSelf()
            return
        }
        mainHandler().removeCallbacks(refresh)
        scheduled = true
        mainHandler().postDelayed(refresh, 160L)
    }

    private fun schedule() {
        if (!attached || pending || scheduled || !dirty || options.reduceTransparency()) return
        scheduled = true
        val delayMs = if (material == null) {
            0L
        } else {
            max(0L, 100L - (SystemClock.uptimeMillis() - lastCapture))
        }
        if (delayMs == 0L) {
            mainHandler().post(refresh)
        } else {
            mainHandler().postDelayed(refresh, delayMs)
        }
    }

    private fun capture(framePrepared: Boolean) {
        if (!attached || pending || !dirty || options.reduceTransparency()) return
        val w = target.width
        val h = target.height
        if (!target.isShown || target.alpha < 0.01f || w <= 0 || h <= 0) {
            if (shouldRetryBlockedCapture(
                    attached,
                    pending,
                    dirty,
                    false,
                    target.isShown,
                    target.alpha,
                    w,
                    h,
                    retryCount,
                ) && !scheduled
            ) {
                retryCount++
                scheduled = true
                mainHandler().postDelayed(refresh, 32L)
            }
            return
        }
        retryCount = 0
        val frames = findFrameSource(backdrop)
        if (!framePrepared && frames != null) {
            val token = generation
            pending = true
            try {
                frames.prepareGlassFrame {
                    if (!attached || generation != token) return@prepareGlassFrame
                    pending = false
                    capture(true)
                }
            } catch (_: RuntimeException) {
                pending = false
                capture(true)
            }
            return
        }
        val scale = min(1.0, min(384.0 / max(w, h), sqrt(24576.0 / (w.toDouble() * h))))
        val width = max(1, (w * scale).toInt())
        val height = max(1, (h * scale).toInt())
        val sx = width.toFloat() / w
        var scene: Bitmap? = null
        try {
            scene = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(scene)
            canvas.drawColor(GlassworkMaterial.DARK_TINT)
            target.getLocationOnScreen(screen)
            backdrop.getLocationOnScreen(base)
            canvas.scale(sx, height.toFloat() / h)
            canvas.translate((base[0] - screen[0]).toFloat(), (base[1] - screen[1]).toFloat())
            CAPTURING.set(true)
            drawBehind(canvas, backdrop, target)
            val pixels = IntArray(width * height)
            scene.getPixels(pixels, 0, width, 0, 0, width, height)
            val token = generation
            val density = target.resources.displayMetrics.density * sx
            pending = true
            dirty = false
            lastCapture = SystemClock.uptimeMillis()
            WORK.execute {
                var result: Bitmap? = null
                try {
                    val rendered = GlassworkMaterial.render(pixels, width, height, radius * sx, density, true)
                    result = Bitmap.createBitmap(rendered, width, height, Bitmap.Config.ARGB_8888)
                } catch (_: Throwable) {
                } finally {
                    val ready = result
                    mainHandler().post {
                        if (generation != token || !attached) return@post
                        pending = false
                        if (ready != null && ready !== material) {
                            prevMaterial = material
                            prevShaderBitmap = null
                            prevMaterialShader = null
                            crossfadeStartMs = SystemClock.uptimeMillis()
                        }
                        material = ready
                        if (frames != null && frames.glassFrameAdvancing()) dirty = true
                        invalidateSelf()
                        schedule()
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
            pending = false
            dirty = true
            lastCapture = SystemClock.uptimeMillis()
            schedule()
        } catch (_: RuntimeException) {
            pending = false
            dirty = false
            material = null
        } finally {
            CAPTURING.remove()
            scene?.recycle()
        }
    }

    override fun draw(canvas: Canvas) {
        if (CAPTURING.get() == true) return
        rect.set(bounds)
        if (rect.width() <= 0f || rect.height() <= 0f) return
        val corner = min(radius, min(rect.width(), rect.height()) / 2f)
        paint.style = Paint.Style.FILL
        val curMaterial = material
        if (!options.reduceTransparency() && curMaterial != null && !curMaterial.isRecycled) {
            val elapsed = SystemClock.uptimeMillis() - crossfadeStartMs
            val fade = if (crossfadeStartMs > 0L && elapsed < CROSSFADE_DURATION_MS) {
                max(0f, min(1f, elapsed / CROSSFADE_DURATION_MS.toFloat()))
            } else {
                1f
            }
            if (fade < 1f) {
                val prev = prevMaterial
                if (prev != null && !prev.isRecycled) {
                    if (prevShaderBitmap !== prev || prevMaterialShader == null) {
                        prevShaderBitmap = prev
                        prevMaterialShader = BitmapShader(prev, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    }
                    srcRect.set(0f, 0f, prev.width.toFloat(), prev.height.toFloat())
                    shaderMatrix.setRectToRect(srcRect, rect, Matrix.ScaleToFit.FILL)
                    prevMaterialShader?.setLocalMatrix(shaderMatrix)
                    paint.shader = prevMaterialShader
                } else {
                    paint.shader = null
                    paint.color = GlassworkMaterial.DARK_TINT
                }
                paint.alpha = opacity
                canvas.drawRoundRect(rect, corner, corner, paint)
            } else {
                prevMaterial = null
                prevShaderBitmap = null
                prevMaterialShader = null
            }
            if (shaderBitmap !== curMaterial || materialShader == null) {
                shaderBitmap = curMaterial
                materialShader = BitmapShader(curMaterial, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
            srcRect.set(0f, 0f, curMaterial.width.toFloat(), curMaterial.height.toFloat())
            shaderMatrix.setRectToRect(srcRect, rect, Matrix.ScaleToFit.FILL)
            materialShader?.setLocalMatrix(shaderMatrix)
            paint.shader = materialShader
            paint.alpha = (opacity * fade).roundToInt()
            canvas.drawRoundRect(rect, corner, corner, paint)
            paint.shader = null
            if (fade < 1f) invalidateSelf()
        } else {
            paint.shader = null
            paint.color = GlassworkMaterial.DARK_TINT
            paint.alpha = opacity
            canvas.drawRoundRect(rect, corner, corner, paint)
        }
        val px = target.resources.displayMetrics.density
        if (bevelShader == null || bevelTop != rect.top || bevelBottom != rect.bottom) {
            bevelTop = rect.top
            bevelBottom = rect.bottom
            bevelShader = LinearGradient(
                0f,
                rect.top,
                0f,
                rect.bottom,
                intArrayOf(0x75ffffff, 0x12ffffff, 0x2effffff),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        paint.shader = bevelShader
        paint.alpha = opacity
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = max(1f, px)
        rect.inset(px / 2f, px / 2f)
        canvas.drawRoundRect(rect, max(0f, corner - px / 2f), max(0f, corner - px / 2f), paint)
        paint.shader = null
        schedule()
    }

    override fun setAlpha(alpha: Int) {
        opacity = alpha
        invalidateSelf()
    }

    override fun setColorFilter(filter: ColorFilter?) {
        paint.colorFilter = filter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Android Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
