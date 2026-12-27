// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import java.lang.reflect.Method
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import com.poixtig.kino.core.KinoAppHost

/**
 * Display capability queries, HDR window color mode policy, Surface frame-rate reflection, and
 * bounded readback sizing helpers extracted from [VideoOutput].
 */
internal object KinoVideoOutputPolicySupport {
    @Volatile
    private var frameRateMethodResolved = false
    private var surfaceSetFrameRate31: Method? = null
    private var surfaceSetFrameRate30: Method? = null

    @JvmStatic
    fun detectTvContext(context: Context?): Boolean {
        if (context is KinoAppHost) return context.isTvMode()
        if (context == null) return false
        return try {
            val ui = context.getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager
            if (ui != null && ui.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION) {
                return true
            }
            val pm = context.packageManager
            pm != null && pm.hasSystemFeature("android.software.leanback")
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun displaySupportsHdr(context: Context?): Boolean {
        if (context == null || Build.VERSION.SDK_INT < 24) return false
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
            @Suppress("DEPRECATION")
            val display = wm.defaultDisplay ?: return false
            val caps = display.hdrCapabilities ?: return false
            val types = caps.supportedHdrTypes
            types != null && types.isNotEmpty()
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun displaySupportsWideColorGamut(context: Context?): Boolean {
        if (context == null || Build.VERSION.SDK_INT < 26) return false
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
            @Suppress("DEPRECATION")
            val display = wm.defaultDisplay
            display != null && display.isWideColorGamut
        } catch (_: Throwable) {
            false
        }
    }

    @JvmStatic
    fun shouldRequestWindowHdrColorMode(
        sdkInt: Int,
        tvDevice: Boolean,
        hdrSurfaceActive: Boolean,
        displaySupportsHdr: Boolean,
        displayWideColorGamut: Boolean,
    ): Boolean {
        if (sdkInt < 26 || !hdrSurfaceActive || !displaySupportsHdr) return false
        if (tvDevice) return false
        return displayWideColorGamut
    }

    @JvmStatic
    fun setWindowHdrMode(activity: Activity?, enableHdr: Boolean) {
        if (activity == null || Build.VERSION.SDK_INT < 26) return
        try {
            val window = activity.window ?: return
            val wantHdr =
                shouldRequestWindowHdrColorMode(
                    Build.VERSION.SDK_INT,
                    detectTvContext(activity),
                    enableHdr,
                    displaySupportsHdr(activity),
                    displaySupportsWideColorGamut(activity),
                )
            val desired = if (wantHdr) 2 else 0
            val attrs = window.attributes
            if (attrs != null && attrs.colorMode != desired) {
                window.colorMode = desired
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun shouldUseTextureView(sdkInt: Int, tvDevice: Boolean, compatible: Boolean): Boolean =
        compatible || (!tvDevice && sdkInt < 24)

    @JvmStatic
    fun shouldSkipSurfacePixelCopy(
        hasSurfaceView: Boolean,
        tvDevice: Boolean,
        hdrContent: Boolean,
        externalNativeRenderer: Boolean,
    ): Boolean = hasSurfaceView && (tvDevice || hdrContent || externalNativeRenderer)

    @JvmStatic
    fun normalizeFrameRate(frameRate: Float): Float =
        if (frameRate.isNaN() || frameRate.isInfinite() || frameRate <= 0f || frameRate > 240f) {
            0f
        } else {
            frameRate
        }

    @JvmStatic
    fun applySurfaceFrameRate(surface: Surface?, fps: Float, appliedFrameRate: Float): Float {
        if (KinoAutoFrameRateController.mode == KinoAutoFrameRateController.MODE_OFF && fps > 0f) {
            return appliedFrameRate
        }
        if (Build.VERSION.SDK_INT < 30 || surface == null || !surface.isValid) return appliedFrameRate
        if (appliedFrameRate >= 0f && abs(appliedFrameRate - fps) < 0.01f) return appliedFrameRate
        resolveFrameRateMethods()
        return try {
            val m31 = surfaceSetFrameRate31
            val m30 = surfaceSetFrameRate30
            if (Build.VERSION.SDK_INT >= 31 && m31 != null) {
                val compatibility = if (fps > 0f) 1 else 0
                val strategy =
                    if (fps > 0f && KinoAutoFrameRateController.mode == KinoAutoFrameRateController.MODE_FULL) 1 else 0
                m31.invoke(surface, fps, compatibility, strategy)
                fps
            } else if (m30 != null) {
                val compatibility = if (fps > 0f) 1 else 0
                m30.invoke(surface, fps, compatibility)
                fps
            } else {
                appliedFrameRate
            }
        } catch (_: Throwable) {
            appliedFrameRate
        }
    }

    private fun resolveFrameRateMethods() {
        if (frameRateMethodResolved) return
        frameRateMethodResolved = true
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                surfaceSetFrameRate31 =
                    Surface::class.java.getMethod(
                        "setFrameRate",
                        Float::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
            }
        } catch (_: Throwable) {
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                surfaceSetFrameRate30 =
                    Surface::class.java.getMethod(
                        "setFrameRate",
                        Float::class.javaPrimitiveType,
                        Int::class.javaPrimitiveType,
                    )
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun computeGlassBitmapDims(width: Int, height: Int): IntArray {
        val scale =
            minOf(
                1.0,
                minOf(
                    320.0 / maxOf(width, height),
                    sqrt(57600.0 / (width.toDouble() * height.toDouble())),
                ),
            )
        return intArrayOf(maxOf(1, (width * scale).toInt()), maxOf(1, (height * scale).toInt()))
    }

    @JvmStatic
    fun computeEpisodeBitmapDims(width: Int, height: Int): IntArray {
        val scale = minOf(1.0, minOf(240.0 / width, 135.0 / height))
        return intArrayOf(
            maxOf(1, (width * scale).roundToInt()),
            maxOf(1, (height * scale).roundToInt()),
        )
    }
}
