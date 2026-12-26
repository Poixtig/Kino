// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.widget.FrameLayout
import com.poixtig.kino.glass.GlassworkMaterial
import com.poixtig.kino.glass.GlassworkSurface

/**
 * Video surface host preferring [SurfaceView] for HDR/DV fidelity on TV, with [TextureView]
 * available as an explicit compatibility fallback, frame-rate matching, and throttled backdrop
 * frame readback for glass surfaces.
 */
internal class VideoOutput(
    context: Context,
    compatible: Boolean,
) : FrameLayout(context), GlassworkSurface.FrameSource {
    interface Listener {
        fun available(surface: Surface)
        fun resized(width: Int, height: Int) {}
        fun destroyed()
    }

    fun interface EpisodePicture {
        fun accept(bitmap: Bitmap?)
    }

    private var surfaceListener: Listener? = null
    private var activeSurface: Surface? = null
    private val textureView: TextureView?
    private val surfaceView: SurfaceView?
    private val isTvDevice: Boolean = detectTvContext(context)

    @Volatile private var hdrContent: Boolean = false
    @Volatile private var externalNativeRenderer: Boolean = false

    private var backdropBitmap: Bitmap? = null
    private var backdropCopyPending: Boolean = false
    private var frameAdvancing: Boolean = false
    private var lastBackdropCaptureMs: Long = 0L
    private var surfaceGeneration: Int = 0
    private val pendingBackdropWaiters = ArrayList<Runnable>()
    private val backdropPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val backdropDestRect = Rect()
    private var targetFrameRate: Float = 0f
    private var appliedFrameRate: Float = -1f
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        tag = "video-output"
        isFocusable = false
        if (shouldUseTextureView(Build.VERSION.SDK_INT, isTvDevice, compatible)) {
            surfaceView = null
            textureView = TextureView(context).also { tv ->
                addView(tv, LayoutParams(-1, -1))
                tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                        onSurfaceReady(Surface(st))
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                        surfaceListener?.resized(w, h)
                    }
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        onSurfaceLost()
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
            }
        } else {
            textureView = null
            surfaceView = SurfaceView(context).also { sv ->
                addView(sv, LayoutParams(-1, -1))
                sv.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        onSurfaceReady(holder.surface)
                    }
                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                        surfaceListener?.resized(w, h)
                    }
                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        onSurfaceLost()
                    }
                })
            }
        }
    }

    fun listen(value: Listener?) {
        surfaceListener = value
        val surface = activeSurface
        if (value != null && surface != null && surface.isValid) {
            value.available(surface)
        }
    }

    fun setFrameRate(frameRate: Float) {
        val normalized = KinoVideoOutputPolicySupport.normalizeFrameRate(frameRate)
        targetFrameRate = normalized
        val surface = activeSurface
        if (surface != null && surface.isValid) {
            applySurfaceFrameRate(surface, normalized)
        }
    }

    fun supportsPicture(): Boolean = textureView != null

    fun usesSurfaceView(): Boolean = surfaceView != null

    fun setHdrContent(hdr: Boolean) {
        if (hdrContent == hdr) return
        hdrContent = hdr
        if (hdr && surfaceView != null) {
            backdropBitmap = null
        }
    }

    fun outputName(): String =
        if (textureView == null) "SurfaceView · 保真输出" else "TextureView · 兼容输出"

    fun picture(preset: Int) {
        textureView?.let { PlaybackEffects.picture(it, preset) }
    }

    fun setExternalNativeRenderer(enabled: Boolean) {
        if (externalNativeRenderer == enabled) return
        externalNativeRenderer = enabled
        if (enabled && surfaceView != null) {
            surfaceGeneration += 1
            backdropCopyPending = false
            backdropBitmap = null
            flushBackdropWaiters()
        }
    }

    fun setFrameAdvancing(value: Boolean) {
        if (frameAdvancing == value) return
        frameAdvancing = value
        if (!shouldSkipPixelCopy()) {
            GlassworkSurface.invalidateBackdrop(this)
        }
    }

    override fun glassFrameAdvancing(): Boolean =
        !shouldSkipPixelCopy() && frameAdvancing && activeSurface != null

    override fun prepareGlassFrame(ready: Runnable) {
        if (shouldSkipPixelCopy()) {
            backdropBitmap = null
            ready.run()
            return
        }
        val now = SystemClock.uptimeMillis()
        val surface = activeSurface
        if (surface == null ||
            !surface.isValid ||
            width <= 0 ||
            height <= 0 ||
            (lastBackdropCaptureMs > 0L && now - lastBackdropCaptureMs < BACKDROP_THROTTLE_MS)
        ) {
            ready.run()
            return
        }
        pendingBackdropWaiters.add(ready)
        if (backdropCopyPending) return
        backdropCopyPending = true

        val token = surfaceGeneration
        val dims = KinoVideoOutputPolicySupport.computeGlassBitmapDims(width, height)
        val bitmap = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        when {
            textureView != null -> {
                backdropBitmap = try {
                    textureView.getBitmap(bitmap)
                } catch (_: RuntimeException) {
                    bitmap.recycle()
                    null
                }
                lastBackdropCaptureMs = now
                backdropCopyPending = false
                flushBackdropWaiters()
            }
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && surfaceView != null -> {
                try {
                    PixelCopy.request(
                        surfaceView,
                        bitmap,
                        { status ->
                            if (token != surfaceGeneration) {
                                bitmap.recycle()
                                return@request
                            }
                            if (status == PixelCopy.SUCCESS) {
                                backdropBitmap = bitmap
                            } else {
                                bitmap.recycle()
                                backdropBitmap = null
                            }
                            lastBackdropCaptureMs = SystemClock.uptimeMillis()
                            backdropCopyPending = false
                            flushBackdropWaiters()
                        },
                        mainHandler,
                    )
                } catch (_: RuntimeException) {
                    bitmap.recycle()
                    backdropBitmap = null
                    lastBackdropCaptureMs = now
                    backdropCopyPending = false
                    flushBackdropWaiters()
                }
            }
            else -> {
                bitmap.recycle()
                backdropCopyPending = false
                flushBackdropWaiters()
            }
        }
    }

    fun readEpisodePicture(width: Int, height: Int, callback: EpisodePicture) {
        val surface = activeSurface
        val sv = surfaceView
        if (externalNativeRenderer ||
            hdrContent ||
            surface == null ||
            !surface.isValid ||
            width <= 0 ||
            height <= 0 ||
            !isShown ||
            !hasWindowFocus() ||
            (textureView == null && (sv == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.N))
        ) {
            callback.accept(null)
            return
        }
        val dims = KinoVideoOutputPolicySupport.computeEpisodeBitmapDims(width, height)
        val bitmap = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        val token = surfaceGeneration
        try {
            when {
                textureView != null -> {
                    val captured = textureView.getBitmap(bitmap)
                    if (captured !== bitmap) bitmap.recycle()
                    callback.accept(captured)
                }
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && sv != null -> {
                    PixelCopy.request(
                        sv,
                        bitmap,
                        { status ->
                            if (status == PixelCopy.SUCCESS && token == surfaceGeneration) {
                                callback.accept(bitmap)
                            } else {
                                bitmap.recycle()
                                callback.accept(null)
                            }
                        },
                        mainHandler,
                    )
                }
                else -> {
                    bitmap.recycle()
                    callback.accept(null)
                }
            }
        } catch (_: RuntimeException) {
            if (!bitmap.isRecycled) bitmap.recycle()
            callback.accept(null)
        }
    }

    override fun draw(canvas: Canvas) {
        if (GlassworkSurface.isCapturingBackdrop()) {
            val frame = backdropBitmap
            if (frame != null && !frame.isRecycled) {
                backdropDestRect.set(0, 0, width, height)
                canvas.drawBitmap(frame, null, backdropDestRect, backdropPaint)
            } else {
                canvas.drawColor(GlassworkMaterial.DARK_TINT)
            }
            return
        }
        super.draw(canvas)
    }

    private fun onSurfaceReady(surface: Surface) {
        activeSurface = surface
        appliedFrameRate = -1f
        if (targetFrameRate > 0f) {
            applySurfaceFrameRate(surface, targetFrameRate)
        }
        surfaceListener?.available(surface)
    }

    private fun onSurfaceLost() {
        surfaceGeneration += 1
        backdropBitmap = null
        backdropCopyPending = false
        flushBackdropWaiters()

        val previous = activeSurface
        activeSurface = null
        appliedFrameRate = -1f
        if (previous != null && previous.isValid) {
            applySurfaceFrameRate(previous, 0f)
        }
        surfaceListener?.destroyed()
        if (textureView != null && previous != null) previous.release()
    }

    private fun applySurfaceFrameRate(surface: Surface, fps: Float) {
        appliedFrameRate =
            KinoVideoOutputPolicySupport.applySurfaceFrameRate(surface, fps, appliedFrameRate)
    }

    private fun shouldSkipPixelCopy(): Boolean =
        shouldSkipSurfacePixelCopy(surfaceView != null, isTvDevice, hdrContent, externalNativeRenderer)

    private fun flushBackdropWaiters() {
        val snapshot = ArrayList(pendingBackdropWaiters)
        pendingBackdropWaiters.clear()
        for (task in snapshot) task.run()
    }

    companion object {
        private const val BACKDROP_THROTTLE_MS: Long = 100L

        @JvmStatic
        fun detectTvContext(context: Context?): Boolean =
            KinoVideoOutputPolicySupport.detectTvContext(context)

        @JvmStatic
        fun displaySupportsHdr(context: Context?): Boolean =
            KinoVideoOutputPolicySupport.displaySupportsHdr(context)

        @JvmStatic
        fun displaySupportsWideColorGamut(context: Context?): Boolean =
            KinoVideoOutputPolicySupport.displaySupportsWideColorGamut(context)

        @JvmStatic
        fun shouldRequestWindowHdrColorMode(
            sdkInt: Int,
            tvDevice: Boolean,
            hdrSurfaceActive: Boolean,
            displaySupportsHdr: Boolean,
            displayWideColorGamut: Boolean,
        ): Boolean =
            KinoVideoOutputPolicySupport.shouldRequestWindowHdrColorMode(
                sdkInt,
                tvDevice,
                hdrSurfaceActive,
                displaySupportsHdr,
                displayWideColorGamut,
            )

        @JvmStatic
        fun setWindowHdrMode(activity: Activity?, enableHdr: Boolean) {
            KinoVideoOutputPolicySupport.setWindowHdrMode(activity, enableHdr)
        }

        @JvmStatic
        fun shouldUseTextureView(sdkInt: Int, tvDevice: Boolean, compatible: Boolean): Boolean =
            KinoVideoOutputPolicySupport.shouldUseTextureView(sdkInt, tvDevice, compatible)

        @JvmStatic
        fun shouldSkipSurfacePixelCopy(
            hasSurfaceView: Boolean,
            tvDevice: Boolean,
            hdrContent: Boolean,
            externalNativeRenderer: Boolean,
        ): Boolean =
            KinoVideoOutputPolicySupport.shouldSkipSurfacePixelCopy(
                hasSurfaceView,
                tvDevice,
                hdrContent,
                externalNativeRenderer,
            )
    }
}
