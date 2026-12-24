// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * TV playback long-press (3s) DPAD_UP / DPAD_DOWN episode switch overlay.
 *
 * Short presses (< [Controller.HOLD_SHOW_DELAY_MS]) fall back seamlessly to the original
 * DPAD_UP / DPAD_DOWN action. Holding renders a sleek top-edge obsidian pearl pill with a
 * center-expanding symmetrical light filament so the main video area remains unobstructed.
 * Zero per-frame allocations and zero `Canvas.saveLayer` calls for API 23+ GPU safety.
 */
class EpisodeHoldSwitchOverlay(
    context: Context?,
    private val listener: Listener?,
) : View(context) {
    fun interface Listener {
        fun onCommit(direction: Int)
    }

    /** Pure-JVM testable state machine for 3-second hold-to-switch episode gestures. */
    class Controller {
        var state: Int = STATE_IDLE
            private set
        private var keyCode: Int = 0
        var direction: Int = 0
            private set
        var downTimeMs: Long = 0L
            private set
        private var startUptimeMs: Long = 0L
        var elapsedMs: Long = 0L
            private set
        private var hasTargetFlag: Boolean = false
        var targetLabel: String = ""
            private set

        val isTracking: Boolean
            get() = state != STATE_IDLE

        val isOverlayVisible: Boolean
            get() = state == STATE_HOLDING

        fun begin(
            keyCode: Int,
            downTimeMs: Long,
            nowUptimeMs: Long,
            hasTarget: Boolean,
            targetLabel: String?,
        ): Boolean {
            val dir = directionForKeyCode(keyCode)
            if (dir == 0) return false
            this.state = STATE_ARMED
            this.keyCode = keyCode
            this.direction = dir
            this.downTimeMs = downTimeMs
            this.startUptimeMs = nowUptimeMs
            this.elapsedMs = 0L
            this.hasTargetFlag = hasTarget
            this.targetLabel = targetLabel?.trim() ?: ""
            return true
        }

        fun onTick(nowUptimeMs: Long): Int {
            if (state != STATE_ARMED && state != STATE_HOLDING) {
                return TICK_NONE
            }
            elapsedMs = maxOf(0L, nowUptimeMs - startUptimeMs)
            if (elapsedMs >= HOLD_DURATION_MS) {
                elapsedMs = HOLD_DURATION_MS
                state = STATE_COMMITTED
                return TICK_COMMIT
            }
            if (elapsedMs >= HOLD_SHOW_DELAY_MS) {
                state = STATE_HOLDING
                return TICK_SHOWING
            }
            return TICK_NONE
        }

        fun onKeyUp(keyCode: Int, canceled: Boolean, nowUptimeMs: Long): Int {
            if (state == STATE_IDLE || this.keyCode != keyCode) {
                return UP_IGNORED
            }
            val prevState = state
            if (prevState == STATE_COMMITTED) {
                cancel()
                return UP_ALREADY_COMMITTED
            }
            val held = maxOf(0L, nowUptimeMs - startUptimeMs)
            cancel()
            if (!canceled && prevState == STATE_ARMED && held < HOLD_SHOW_DELAY_MS) {
                return UP_SHORT_PRESS
            }
            return UP_CANCELLED
        }

        fun cancel() {
            state = STATE_IDLE
            keyCode = 0
            direction = 0
            downTimeMs = 0L
            startUptimeMs = 0L
            elapsedMs = 0L
            hasTargetFlag = false
            targetLabel = ""
        }

        fun isTrackingKey(keyCode: Int): Boolean = state != STATE_IDLE && this.keyCode == keyCode

        fun hasTarget(): Boolean = hasTargetFlag

        /** Countdown seconds remaining: 3 -> 2 -> 1 during the 3-second hold. */
        fun countdownSeconds(): Int {
            val rem = maxOf(0L, HOLD_DURATION_MS - elapsedMs)
            if (rem <= 0L) return 0
            val sec = ((rem + 999L) / 1000L).toInt()
            return sec.coerceIn(1, 3)
        }

        /** Smooth progress fraction [0..1] across the 3-second hold duration. */
        fun progressFraction(): Float =
            (elapsedMs / HOLD_DURATION_MS.toFloat()).coerceIn(0f, 1f)

        companion object {
            const val KEYCODE_DPAD_UP: Int = 19
            const val KEYCODE_DPAD_DOWN: Int = 20

            const val DIR_PREV: Int = -1
            const val DIR_NEXT: Int = 1

            const val HOLD_SHOW_DELAY_MS: Long = 320L
            const val HOLD_DURATION_MS: Long = 3000L

            const val STATE_IDLE: Int = 0
            const val STATE_ARMED: Int = 1
            const val STATE_HOLDING: Int = 2
            const val STATE_COMMITTED: Int = 3

            const val TICK_NONE: Int = 0
            const val TICK_SHOWING: Int = 1
            const val TICK_COMMIT: Int = 2

            const val UP_IGNORED: Int = 0
            const val UP_SHORT_PRESS: Int = 1
            const val UP_CANCELLED: Int = 2
            const val UP_ALREADY_COMMITTED: Int = 3

            @JvmStatic
            fun directionForKeyCode(keyCode: Int): Int =
                when (keyCode) {
                    KEYCODE_DPAD_UP -> DIR_PREV
                    KEYCODE_DPAD_DOWN -> DIR_NEXT
                    else -> 0
                }
        }
    }

    private val controller = Controller()
    private val density: Float =
        context?.resources?.displayMetrics?.density ?: 1f
    private var reducedMotion: Boolean = false

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val progressGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)

    private val cardRect = RectF()
    private val barRect = RectF()
    private val glowRect = RectF()
    private val titleFm = Paint.FontMetrics()
    private val revealInterpolator = DecelerateInterpolator(1.6f)

    private var cachedPrimaryInput: String = ""
    private var cachedPrimaryEllipsized: String = ""
    private var cachedPrimaryMaxWidth: Float = -1f

    private fun showPillAnimated() {
        if (visibility == VISIBLE) return
        animate().cancel()
        visibility = VISIBLE
        if (reducedMotion) {
            alpha = 1f
            translationY = 0f
        } else {
            alpha = 0f
            translationY = -12f * density
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(180L)
                .setInterpolator(revealInterpolator)
                .start()
        }
    }

    private fun hidePillImmediate() {
        animate().cancel()
        alpha = 1f
        translationY = 0f
        if (visibility != GONE) {
            visibility = GONE
        }
    }

    private val frameLoop: Runnable =
        object : Runnable {
            override fun run() {
                if (!controller.isTracking) {
                    hidePillImmediate()
                    return
                }
                val tick = controller.onTick(SystemClock.uptimeMillis())
                if (tick == Controller.TICK_COMMIT) {
                    val dir = controller.direction
                    hidePillImmediate()
                    listener?.onCommit(dir)
                    return
                }
                if (tick == Controller.TICK_SHOWING) {
                    showPillAnimated()
                    invalidate()
                }
                postOnAnimation(this)
            }
        }

    init {
        tag = "player-episode-hold-switch"
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE

        KinoEpisodeHoldRendererSupport.initPaints(
            density,
            cardPaint,
            borderPaint,
            highlightPaint,
            trackPaint,
            progressGlowPaint,
            progressPaint,
            tipPaint,
            titlePaint,
            hintPaint,
        )
    }

    fun setReducedMotion(reducedMotion: Boolean) {
        this.reducedMotion = reducedMotion
    }

    fun isTracking(): Boolean = controller.isTracking

    fun isTrackingKey(keyCode: Int): Boolean = controller.isTrackingKey(keyCode)

    fun beginHold(
        keyCode: Int,
        downTimeMs: Long,
        hasTarget: Boolean,
        targetLabel: String?,
    ): Boolean {
        removeCallbacks(frameLoop)
        val now = SystemClock.uptimeMillis()
        if (!controller.begin(keyCode, downTimeMs, now, hasTarget, targetLabel)) {
            return false
        }
        cachedPrimaryInput = ""
        cachedPrimaryEllipsized = ""
        hidePillImmediate()
        postOnAnimation(frameLoop)
        return true
    }

    fun onKeyRepeat(keyCode: Int) {
        if (!controller.isTrackingKey(keyCode)) return
        val tick = controller.onTick(SystemClock.uptimeMillis())
        if (tick == Controller.TICK_COMMIT) {
            removeCallbacks(frameLoop)
            val dir = controller.direction
            hidePillImmediate()
            listener?.onCommit(dir)
        } else if (tick == Controller.TICK_SHOWING) {
            showPillAnimated()
            invalidate()
        }
    }

    fun handleKeyUp(keyCode: Int, canceled: Boolean): Int {
        val result = controller.onKeyUp(keyCode, canceled, SystemClock.uptimeMillis())
        if (result != Controller.UP_IGNORED) {
            removeCallbacks(frameLoop)
            hidePillImmediate()
        }
        return result
    }

    fun cancel() {
        removeCallbacks(frameLoop)
        controller.cancel()
        hidePillImmediate()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameLoop)
        controller.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!controller.isOverlayVisible) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val primaryRaw =
            KinoEpisodeHoldRendererSupport.resolvePrimaryRaw(
                controller.hasTarget(),
                controller.direction,
                controller.targetLabel,
            )
        val hintW = hintPaint.measureText(KinoEpisodeHoldRendererSupport.resolveHintText(controller.hasTarget()))
        val maxPrimaryWidth = (w - 44f * density - hintW).coerceAtLeast(80f * density)
        if (primaryRaw != cachedPrimaryInput || abs(maxPrimaryWidth - cachedPrimaryMaxWidth) > 0.5f) {
            cachedPrimaryInput = primaryRaw
            cachedPrimaryMaxWidth = maxPrimaryWidth
            cachedPrimaryEllipsized =
                TextUtils.ellipsize(primaryRaw, titlePaint, maxPrimaryWidth, TextUtils.TruncateAt.END)
                    .toString()
        }
        KinoEpisodeHoldRendererSupport.drawOverlay(
            canvas,
            w,
            h,
            density,
            controller,
            cardPaint,
            borderPaint,
            highlightPaint,
            trackPaint,
            progressGlowPaint,
            progressPaint,
            tipPaint,
            titlePaint,
            hintPaint,
            cardRect,
            barRect,
            glowRect,
            titleFm,
            cachedPrimaryEllipsized,
        )
    }

    companion object {
        @JvmStatic
        fun preferredWidthPx(context: Context?): Int {
            val d = context?.resources?.displayMetrics?.density ?: 1f
            return (348f * d).roundToInt()
        }

        @JvmStatic
        fun preferredHeightPx(context: Context?): Int {
            val d = context?.resources?.displayMetrics?.density ?: 1f
            return (48f * d).roundToInt()
        }

        @JvmStatic
        fun isEpisodeHoldKey(keyCode: Int): Boolean =
            keyCode == KeyEvent.KEYCODE_DPAD_UP || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
    }
}
