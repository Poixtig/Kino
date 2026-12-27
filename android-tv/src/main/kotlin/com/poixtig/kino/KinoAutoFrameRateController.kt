// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Automatic Frame Rate (AFR) controller with HDMI audio-passthrough recovery (`androidx/media#2258`).
 *
 * Modes:
 * - [MODE_SEAMLESS] (0, default): Android 11+ seamless-only `Surface.setFrameRate` (zero HDMI blink).
 * - [MODE_FULL] (1): Full `Display.Mode` (`preferredDisplayModeId`) matching for 23.976/24/25/30/50/60fps
 *   at the current physical resolution, plus a 450ms post-switch audio passthrough recovery hook so
 *   transient HDMI hotplug audio dropouts do not lock Dolby/DTS passthrough into 2ch PCM.
 * - [MODE_OFF] (2): Never alter display or surface refresh rate.
 */
internal object KinoAutoFrameRateController {

    const val MODE_SEAMLESS = 0
    const val MODE_FULL = 1
    const val MODE_OFF = 2

    private const val AUDIO_PASSTHROUGH_SETTLE_DELAY_MS = 450L

    @JvmField
    @Volatile
    var mode: Int = MODE_SEAMLESS

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingAudioRecover: Runnable? = null
    private var appliedModeId: Int = 0

    @JvmStatic
    fun applyDisplayFrameRate(
        activity: Activity?,
        fps: Float,
        onModeSwitched: (() -> Unit)? = null,
    ) {
        if (mode != MODE_FULL) return
        if (activity == null || activity.isFinishing || activity.isDestroyed) return
        val normalized = KinoVideoOutputPolicySupport.normalizeFrameRate(fps)
        if (normalized <= 0f) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return

        val window = activity.window ?: return
        val display =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                activity.display
            } else {
                @Suppress("DEPRECATION")
                activity.windowManager?.defaultDisplay
            } ?: return

        val current = display.mode ?: return
        val supported = display.supportedModes ?: return
        if (supported.size <= 1) return

        val best = pickBestDisplayMode(current, supported, normalized) ?: return
        if (best.modeId == current.modeId || best.modeId == appliedModeId) return

        try {
            val lp = window.attributes
            if (lp.preferredDisplayModeId != best.modeId) {
                lp.preferredDisplayModeId = best.modeId
                window.attributes = lp
                appliedModeId = best.modeId
                AppLog.i(
                    "Afr",
                    "Switched display mode ${current.physicalWidth}x${current.physicalHeight}@${current.refreshRate}Hz -> " +
                        "${best.physicalWidth}x${best.physicalHeight}@${best.refreshRate}Hz for ${normalized}fps",
                )
                if (onModeSwitched != null) {
                    cancelPendingAudioRecover()
                    val task = Runnable {
                        pendingAudioRecover = null
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            onModeSwitched.invoke()
                        }
                    }
                    pendingAudioRecover = task
                    mainHandler.postDelayed(task, AUDIO_PASSTHROUGH_SETTLE_DELAY_MS)
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun restoreDisplayMode(activity: Activity?) {
        cancelPendingAudioRecover()
        if (appliedModeId == 0) return
        appliedModeId = 0
        if (activity == null || activity.isDestroyed || Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return
        try {
            val window = activity.window ?: return
            val lp = window.attributes
            if (lp.preferredDisplayModeId != 0) {
                lp.preferredDisplayModeId = 0
                window.attributes = lp
                AppLog.i("Afr", "Restored default display refresh mode")
            }
        } catch (_: Throwable) {
        }
    }

    private fun cancelPendingAudioRecover() {
        pendingAudioRecover?.let { mainHandler.removeCallbacks(it) }
        pendingAudioRecover = null
    }

    internal fun pickBestDisplayMode(
        current: Display.Mode,
        supported: Array<Display.Mode>,
        targetFps: Float,
    ): Display.Mode? {
        val targetW = current.physicalWidth
        val targetH = current.physicalHeight
        var bestMode: Display.Mode? = null
        var bestScore = Float.MAX_VALUE

        for (candidate in supported) {
            if (candidate.physicalWidth != targetW || candidate.physicalHeight != targetH) continue
            val rate = candidate.refreshRate
            if (rate <= 0f || rate < targetFps - 0.5f) continue
            val mult = (rate / targetFps).roundToInt().coerceAtLeast(1)
            if (mult > 6) continue
            val diff = abs(rate - targetFps * mult)
            // Require tight cadence match (<= 0.15Hz error per multiple, e.g. 23.976 -> 23.976/47.952/119.88)
            val tolerance = 0.08f * mult.coerceAtMost(3)
            if (diff > tolerance) continue
            // Prefer exact match (mult=1) or clean 2x/5x integer multiple with smallest cadence drift
            val multPenalty = if (mult == 1) 0f else 0.02f * mult
            val score = diff + multPenalty
            if (score < bestScore) {
                bestScore = score
                bestMode = candidate
            }
        }
        return bestMode
    }
}
