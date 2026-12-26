// Copyright (C) 2026 Poixtig / Kino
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
 * Top-edge pill overlay for 3-second DPAD_UP / DPAD_DOWN hold-to-switch episode gestures.
 * Short taps under [Controller.HOLD_SHOW_DELAY_MS] fall back to normal navigation without
 * showing the HUD. Uses preallocated paints/rects with zero per-frame allocations.
 */
class EpisodeHoldSwitchOverlay(
    context: Context?,
    private val listener: Listener?,
) : View(context) {
    fun interface Listener {
        fun onCommit(direction: Int)
    }

    /** Deterministic state machine tracking hold timing, reveal threshold, and commit/cancel transitions. */
    class Controller {
        var state: Int = STATE_IDLE
            private set
        private var trackedKeyCode: Int = 0
        var direction: Int = 0
            private set
        var downTimeMs: Long = 0L
            private set
        private var pressStartMs: Long = 0L
        var elapsedMs: Long = 0L
            private set
        private var targetAvailable: Boolean = false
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
            val resolvedDir = directionForKeyCode(keyCode)
            if (resolvedDir == 0) return false
            state = STATE_ARMED
            trackedKeyCode = keyCode
            direction = resolvedDir
            this.downTimeMs = downTimeMs
            pressStartMs = nowUptimeMs
            elapsedMs = 0L
            targetAvailable = hasTarget
            this.targetLabel = targetLabel?.trim().orEmpty()
            return true
        }

        fun onTick(nowUptimeMs: Long): Int {
            if (state != STATE_ARMED && state != STATE_HOLDING) return TICK_NONE
            elapsedMs = maxOf(0L, nowUptimeMs - pressStartMs)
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
            if (state == STATE_IDLE || trackedKeyCode != keyCode) return UP_IGNORED
            val priorState = state
            if (priorState == STATE_COMMITTED) {
                cancel()
                return UP_ALREADY_COMMITTED
            }
            val heldDuration = maxOf(0L, nowUptimeMs - pressStartMs)
            cancel()
            return if (!canceled && priorState == STATE_ARMED && heldDuration < HOLD_SHOW_DELAY_MS) {
                UP_SHORT_PRESS
            } else {
                UP_CANCELLED
            }
        }

        fun cancel() {
            state = STATE_IDLE
            trackedKeyCode = 0
            direction = 0
            downTimeMs = 0L
            pressStartMs = 0L
            elapsedMs = 0L
            targetAvailable = false
            targetLabel = ""
        }

        fun isTrackingKey(keyCode: Int): Boolean = state != STATE_IDLE && trackedKeyCode == keyCode

        fun hasTarget(): Boolean = targetAvailable

        fun countdownSeconds(): Int {
            val remaining = maxOf(0L, HOLD_DURATION_MS - elapsedMs)
            if (remaining <= 0L) return 0
            return ((remaining + 999L) / 1000L).toInt().coerceIn(1, 3)
        }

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
            fun directionForKeyCode(keyCode: Int): Int = when (keyCode) {
                KEYCODE_DPAD_UP -> DIR_PREV
                KEYCODE_DPAD_DOWN -> DIR_NEXT
                else -> 0
            }
        }
    }

    private val controller = Controller()
    private val density: Float = context?.resources?.displayMetrics?.density ?: 1f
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
    private val titleMetrics = Paint.FontMetrics()
    private val enterInterpolator = DecelerateInterpolator(1.6f)

    private var cachedRawTitle: String = ""
    private var cachedEllipsizedTitle: String = ""
    private var cachedMaxTitleWidth: Float = -1f

    private val frameTick = object : Runnable {
        override fun run() {
            if (!controller.isTracking) {
                hideImmediately()
                return
            }
            when (controller.onTick(SystemClock.uptimeMillis())) {
                Controller.TICK_COMMIT -> {
                    val dir = controller.direction
                    hideImmediately()
                    listener?.onCommit(dir)
                    return
                }
                Controller.TICK_SHOWING -> {
                    revealOverlay()
                    invalidate()
                }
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
        removeCallbacks(frameTick)
        if (!controller.begin(keyCode, downTimeMs, SystemClock.uptimeMillis(), hasTarget, targetLabel)) {
            return false
        }
        cachedRawTitle = ""
        cachedEllipsizedTitle = ""
        hideImmediately()
        postOnAnimation(frameTick)
        return true
    }

    fun onKeyRepeat(keyCode: Int) {
        if (!controller.isTrackingKey(keyCode)) return
        when (controller.onTick(SystemClock.uptimeMillis())) {
            Controller.TICK_COMMIT -> {
                removeCallbacks(frameTick)
                val dir = controller.direction
                hideImmediately()
                listener?.onCommit(dir)
            }
            Controller.TICK_SHOWING -> {
                revealOverlay()
                invalidate()
            }
        }
    }

    fun handleKeyUp(keyCode: Int, canceled: Boolean): Int {
        val outcome = controller.onKeyUp(keyCode, canceled, SystemClock.uptimeMillis())
        if (outcome != Controller.UP_IGNORED) {
            removeCallbacks(frameTick)
            hideImmediately()
        }
        return outcome
    }

    fun cancel() {
        removeCallbacks(frameTick)
        controller.cancel()
        hideImmediately()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(frameTick)
        controller.cancel()
        animate().cancel()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        if (!controller.isOverlayVisible) return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        val rawTitle = KinoEpisodeHoldRendererSupport.resolvePrimaryRaw(
            controller.hasTarget(),
            controller.direction,
            controller.targetLabel,
        )
        val hintWidth = hintPaint.measureText(
            KinoEpisodeHoldRendererSupport.resolveHintText(controller.hasTarget()),
        )
        val availableTitleW = (w - 44f * density - hintWidth).coerceAtLeast(80f * density)
        if (rawTitle != cachedRawTitle || abs(availableTitleW - cachedMaxTitleWidth) > 0.5f) {
            cachedRawTitle = rawTitle
            cachedMaxTitleWidth = availableTitleW
            cachedEllipsizedTitle = TextUtils.ellipsize(
                rawTitle,
                titlePaint,
                availableTitleW,
                TextUtils.TruncateAt.END,
            ).toString()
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
            titleMetrics,
            cachedEllipsizedTitle,
        )
    }

    private fun revealOverlay() {
        if (visibility == VISIBLE) return
        animate().cancel()
        visibility = VISIBLE
        if (reducedMotion) {
            alpha = 1f
            translationY = 0f
            return
        }
        alpha = 0f
        translationY = -12f * density
        animate()
            .alpha(1f)
            .translationY(0f)
            .setDuration(180L)
            .setInterpolator(enterInterpolator)
            .start()
    }

    private fun hideImmediately() {
        animate().cancel()
        alpha = 1f
        translationY = 0f
        if (visibility != GONE) {
            visibility = GONE
        }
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
