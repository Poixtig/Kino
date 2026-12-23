// Copyright (C) 2026 Pilipala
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

/** SurfaceView preserves the decoder's HDR output; TextureView remains an explicit fallback. */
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

    private var listener: Listener? = null
    private var current: Surface? = null
    private val texture: TextureView?
    private var surfaceView: SurfaceView? = null
    private val tvDevice: Boolean = detectTvContext(context)
    @Volatile private var hdrContent: Boolean = false
    @Volatile private var externalNativeRenderer: Boolean = false
    private var glassFrame: Bitmap? = null
    private var framePending: Boolean = false
    private var advancing: Boolean = false
    private var frameAt: Long = 0L
    private var frameGeneration: Int = 0
    private val frameWaiters = ArrayList<Runnable>()
    private val glassPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val glassDstRect = Rect()
    private var desiredFrameRate: Float = 0f
    private var appliedFrameRate: Float = -1f
    private val mainHandler = Handler(Looper.getMainLooper())

    init {
        tag = "video-output"
        isFocusable = false
        if (shouldUseTextureView(Build.VERSION.SDK_INT, tvDevice, compatible)) {
            val tv = TextureView(context)
            texture = tv
            addView(tv, LayoutParams(-1, -1))
            tv.surfaceTextureListener =
                object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        value: SurfaceTexture,
                        w: Int,
                        h: Int,
                    ) {
                        ready(Surface(value))
                    }

                    override fun onSurfaceTextureSizeChanged(
                        value: SurfaceTexture,
                        w: Int,
                        h: Int,
                    ) {
                        listener?.resized(w, h)
                    }

                    override fun onSurfaceTextureDestroyed(value: SurfaceTexture): Boolean {
                        gone()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(value: SurfaceTexture) {}
                }
        } else {
            texture = null
            val surface = SurfaceView(context)
            surfaceView = surface
            addView(surface, LayoutParams(-1, -1))
            surface.holder.addCallback(
                object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        ready(holder.surface)
                    }

                    override fun surfaceChanged(
                        holder: SurfaceHolder,
                        format: Int,
                        w: Int,
                        h: Int,
                    ) {
                        listener?.resized(w, h)
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        gone()
                    }
                },
            )
        }
    }

    fun listen(value: Listener?) {
        listener = value
        val cur = current
        if (value != null && cur != null && cur.isValid) {
            value.available(cur)
        }
    }

    private fun ready(value: Surface) {
        current = value
        appliedFrameRate = -1f
        if (desiredFrameRate > 0f) {
            applySurfaceFrameRate(value, desiredFrameRate)
        }
        listener?.available(value)
    }

    private fun gone() {
        frameGeneration++
        glassFrame = null
        framePending = false
        finishGlassFrame()
        val old = current
        current = null
        appliedFrameRate = -1f
        if (old != null && old.isValid) {
            applySurfaceFrameRate(old, 0f)
        }
        listener?.destroyed()
        if (texture != null && old != null) old.release()
    }

    fun setFrameRate(frameRate: Float) {
        val normalized = KinoVideoOutputPolicySupport.normalizeFrameRate(frameRate)
        desiredFrameRate = normalized
        val surface = current
        if (surface == null || !surface.isValid) return
        applySurfaceFrameRate(surface, normalized)
    }

    private fun applySurfaceFrameRate(surface: Surface, fps: Float) {
        appliedFrameRate =
            KinoVideoOutputPolicySupport.applySurfaceFrameRate(surface, fps, appliedFrameRate)
    }

    fun supportsPicture(): Boolean = texture != null

    fun usesSurfaceView(): Boolean = surfaceView != null

    fun setHdrContent(hdr: Boolean) {
        if (hdrContent == hdr) return
        hdrContent = hdr
        if (hdr && surfaceView != null) {
            glassFrame = null
        }
    }

    fun outputName(): String =
        if (texture == null) "SurfaceView · 保真输出" else "TextureView · 兼容输出"

    fun picture(preset: Int) {
        texture?.let { PlaybackEffects.picture(it, preset) }
    }

    fun setExternalNativeRenderer(enabled: Boolean) {
        if (externalNativeRenderer == enabled) return
        externalNativeRenderer = enabled
        if (enabled && surfaceView != null) {
            frameGeneration++
            framePending = false
            glassFrame = null
            finishGlassFrame()
        }
    }

    fun setFrameAdvancing(value: Boolean) {
        if (advancing == value) return
        advancing = value
        if (!shouldSkipSurfacePixelCopy(
                surfaceView != null,
                tvDevice,
                hdrContent,
                externalNativeRenderer,
            )
        ) {
            GlassworkSurface.invalidateBackdrop(this)
        }
    }

    override fun glassFrameAdvancing(): Boolean {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null,
                tvDevice,
                hdrContent,
                externalNativeRenderer,
            )
        ) {
            return false
        }
        return advancing && current != null
    }

    /** All visible controls share one bounded readback per 100 ms. */
    override fun prepareGlassFrame(ready: Runnable) {
        if (shouldSkipSurfacePixelCopy(
                surfaceView != null,
                tvDevice,
                hdrContent,
                externalNativeRenderer,
            )
        ) {
            glassFrame = null
            ready.run()
            return
        }
        val now = SystemClock.uptimeMillis()
        val cur = current
        if (cur == null ||
            !cur.isValid ||
            width <= 0 ||
            height <= 0 ||
            (frameAt > 0 && now - frameAt < 100)
        ) {
            ready.run()
            return
        }
        frameWaiters.add(ready)
        if (framePending) return
        framePending = true
        val token = frameGeneration
        val dims = KinoVideoOutputPolicySupport.computeGlassBitmapDims(width, height)
        val frame = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        val sv = surfaceView
        if (texture != null) {
            try {
                glassFrame = texture.getBitmap(frame)
                frameAt = now
            } catch (_: RuntimeException) {
                frame.recycle()
                glassFrame = null
            }
            frameAt = now
            framePending = false
            finishGlassFrame()
        } else if (Build.VERSION.SDK_INT >= 24 && sv != null) {
            try {
                PixelCopy.request(
                    sv,
                    frame,
                    { result ->
                        if (token != frameGeneration) {
                            frame.recycle()
                            return@request
                        }
                        glassFrame = if (result == PixelCopy.SUCCESS) frame else null
                        if (glassFrame == null) frame.recycle()
                        frameAt = SystemClock.uptimeMillis()
                        framePending = false
                        finishGlassFrame()
                    },
                    mainHandler,
                )
            } catch (_: RuntimeException) {
                frame.recycle()
                glassFrame = null
                frameAt = now
                framePending = false
                finishGlassFrame()
            }
        } else {
            frame.recycle()
            framePending = false
            finishGlassFrame()
        }
    }

    /** One reduced SDR output image from this video surface; never copies the window or overlays. */
    fun readEpisodePicture(width: Int, height: Int, callback: EpisodePicture) {
        val cur = current
        val sv = surfaceView
        if (externalNativeRenderer ||
            hdrContent ||
            cur == null ||
            !cur.isValid ||
            width <= 0 ||
            height <= 0 ||
            !isShown ||
            !hasWindowFocus() ||
            (texture == null && (sv == null || Build.VERSION.SDK_INT < 24))
        ) {
            callback.accept(null)
            return
        }
        val dims = KinoVideoOutputPolicySupport.computeEpisodeBitmapDims(width, height)
        val bitmap = Bitmap.createBitmap(dims[0], dims[1], Bitmap.Config.ARGB_8888)
        val token = frameGeneration
        try {
            if (texture != null) {
                val result = texture.getBitmap(bitmap)
                if (result !== bitmap) bitmap.recycle()
                callback.accept(result)
            } else if (Build.VERSION.SDK_INT >= 24 && sv != null) {
                PixelCopy.request(
                    sv,
                    bitmap,
                    { result ->
                        if (result == PixelCopy.SUCCESS && token == frameGeneration) {
                            callback.accept(bitmap)
                        } else {
                            bitmap.recycle()
                            callback.accept(null)
                        }
                    },
                    mainHandler,
                )
            } else {
                bitmap.recycle()
                callback.accept(null)
            }
        } catch (_: RuntimeException) {
            if (!bitmap.isRecycled) bitmap.recycle()
            callback.accept(null)
        }
    }

    private fun finishGlassFrame() {
        val callbacks = ArrayList(frameWaiters)
        frameWaiters.clear()
        for (callback in callbacks) callback.run()
    }

    override fun draw(canvas: Canvas) {
        if (GlassworkSurface.isCapturingBackdrop()) {
            val gf = glassFrame
            if (gf != null && !gf.isRecycled) {
                glassDstRect.set(0, 0, width, height)
                canvas.drawBitmap(gf, null, glassDstRect, glassPaint)
            } else {
                canvas.drawColor(GlassworkMaterial.DARK_TINT)
            }
            return
        }
        super.draw(canvas)
    }

    companion object {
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
