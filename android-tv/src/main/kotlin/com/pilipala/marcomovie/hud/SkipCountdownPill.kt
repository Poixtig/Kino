// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 3-second cancelable intro/outro skip countdown overlay (player-hud-spec.md §4.4).
 *
 * On Android TV when main controls are hidden, requests focus on the primary skip button, sets
 * `dialogOpen = true` via callback, skips on Confirm/Enter, cancels immediately on any
 * directional key or Back, and restores focus cleanly on dismissal. Zero blur, zero shaders, and
 * zero per-frame draw allocations for ARM32 >= 50fps safety.
 */
class SkipCountdownPill(context: Context, private val isTv: Boolean) : LinearLayout(context) {
    companion object {
        const val TOTAL_MS: Long = 3000L
        const val TICK_MS: Long = 100L
    }

    /** Pure countdown state controller for deterministic JVM testing. */
    class Controller {
        companion object {
            const val STATE_IDLE: Int = 0
            const val STATE_ACTIVE: Int = 1
            const val STATE_SKIPPED: Int = 2
            const val STATE_CANCELLED: Int = 3

            const val KEY_IGNORED: Int = 0
            const val KEY_CONSUMED: Int = 1
            const val KEY_COMMIT_SKIP: Int = 2
            const val KEY_COMMIT_CANCEL: Int = 3
            const val KEY_COMMIT_MENU: Int = 4
            const val KEY_MEDIA_PLAYBACK: Int = 5

            /**
             * On Android TV, the skip countdown pill takes TV focus whenever no modal dialog is
             * already open—including during startup/autoplay when controls are initially visible—so OK
             * skips immediately and Back/D-pad cancel cleanly without conflicting with timeline focus.
             */
            @JvmStatic
            fun shouldTakeTvFocus(isTv: Boolean, hasModalDialog: Boolean): Boolean {
                return KinoSkipCountdownKeyPolicySupport.shouldTakeTvFocus(isTv, hasModalDialog)
            }

            @JvmStatic
            fun isMediaPlaybackKey(keyCode: Int): Boolean {
                return KinoSkipCountdownKeyPolicySupport.isMediaPlaybackKey(keyCode)
            }

            @JvmStatic
            fun isMenuKey(keyCode: Int): Boolean {
                return KinoSkipCountdownKeyPolicySupport.isMenuKey(keyCode)
            }

            /**
             * Classifies a TV remote key during active countdown.
             *
             * @return `1` = confirm skip, `-1` = cancel countdown, `0` = ignore
             */
            @JvmStatic
            fun classifyTvKey(keyCode: Int): Int {
                return KinoSkipCountdownKeyPolicySupport.classifyTvKey(keyCode)
            }
        }

        var state: Int = STATE_IDLE
            private set
        var isIntro: Boolean = false
            private set
        var targetPositionMs: Int = 0
            private set
        private var startTimeMs: Long = 0L
        var remainingMs: Long = 0L
            private set
        private var ownsTvFocus: Boolean = false
        private var pendingKeyCode: Int = -1
        private var pausedForKeyHold: Boolean = false

        val isActive: Boolean
            get() = state == STATE_ACTIVE

        val remainingSecondsCeil: Int
            get() = if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()

        val progressFraction: Float
            get() {
                if (TOTAL_MS <= 0L) return 0f
                val frac = 1f - (remainingMs / TOTAL_MS.toFloat())
                return max(0f, min(1f, frac))
            }

        fun ownsTvFocus(): Boolean = ownsTvFocus

        fun start(intro: Boolean, targetPositionMs: Int, nowMs: Long, takeTvFocus: Boolean) {
            this.isIntro = intro
            this.targetPositionMs = max(0, targetPositionMs)
            this.startTimeMs = nowMs
            this.remainingMs = TOTAL_MS
            this.ownsTvFocus = takeTvFocus
            this.pendingKeyCode = -1
            this.pausedForKeyHold = false
            this.state = STATE_ACTIVE
        }

        /**
         * Evaluates whether countdown may continue under current playback/lifecycle conditions. If
         * not allowed (paused, audio-focus loss, background, PiP, screen lock), resets silently to
         * [STATE_IDLE] (NOT [STATE_CANCELLED]) so playback resume can re-evaluate.
         */
        fun guardPlaybackCondition(allowed: Boolean): Boolean {
            if (state != STATE_ACTIVE) return false
            if (!allowed) {
                reset()
                return false
            }
            return true
        }

        /**
         * Handles external controls becoming visible or focus leaving the skip button on TV. While
         * playback is still active/allowed, cancels the countdown ([STATE_CANCELLED]) so the 1s
         * clock tick never respawns the pill or steals focus back; when playback is already
         * suspended/paused, silently resets ([STATE_IDLE]) so foreground resume can re-evaluate
         * cleanly.
         */
        fun dismissOnExternalControlsOrFocusLoss(playbackAllowed: Boolean): Int {
            if (state != STATE_ACTIVE) return STATE_IDLE
            if (playbackAllowed) {
                cancel()
                return STATE_CANCELLED
            }
            reset()
            return STATE_IDLE
        }

        /** @return `true` when countdown expires and skip should execute now. */
        fun tick(nowMs: Long): Boolean {
            if (state != STATE_ACTIVE) return false
            if (pausedForKeyHold) return false
            val elapsed = max(0L, nowMs - startTimeMs)
            remainingMs = max(0L, TOTAL_MS - elapsed)
            if (remainingMs <= 0L) {
                state = STATE_SKIPPED
                ownsTvFocus = false
                pendingKeyCode = -1
                pausedForKeyHold = false
                return true
            }
            return false
        }

        /**
         * Routes TV remote key events through the countdown without leaking long-press repeat
         * events (e.g. Back repeatCount >= 1) to Activity back/PiP handlers after dismissal, while
         * still forwarding hardware Media Play/Pause/Play and Menu keys cleanly.
         */
        fun handleTvKeyEvent(keyCode: Int, action: Int, repeatCount: Int): Int {
            if (state != STATE_ACTIVE) return KEY_IGNORED
            if (isMediaPlaybackKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN) {
                    return if (repeatCount == 0) KEY_MEDIA_PLAYBACK else KEY_CONSUMED
                }
                if (action == KeyEvent.ACTION_UP) {
                    return KEY_CONSUMED
                }
                return KEY_IGNORED
            }
            if (isMenuKey(keyCode)) {
                if (action == KeyEvent.ACTION_DOWN) {
                    if (repeatCount == 0 && pendingKeyCode < 0) {
                        pendingKeyCode = keyCode
                        pausedForKeyHold = true
                    }
                    return KEY_CONSUMED
                }
                if (action == KeyEvent.ACTION_UP) {
                    if (pendingKeyCode < 0 || pendingKeyCode == keyCode) {
                        pendingKeyCode = -1
                        pausedForKeyHold = false
                        cancel()
                        return KEY_COMMIT_MENU
                    }
                    return KEY_CONSUMED
                }
                return KEY_IGNORED
            }
            val intent = classifyTvKey(keyCode)
            if (intent == 0) return KEY_IGNORED
            if (action == KeyEvent.ACTION_DOWN) {
                if (repeatCount == 0 && pendingKeyCode < 0) {
                    pendingKeyCode = keyCode
                    pausedForKeyHold = true
                }
                return KEY_CONSUMED
            }
            if (action == KeyEvent.ACTION_UP) {
                if (pendingKeyCode < 0 || pendingKeyCode == keyCode) {
                    pendingKeyCode = -1
                    pausedForKeyHold = false
                    if (intent == 1) {
                        skipNow()
                        return KEY_COMMIT_SKIP
                    }
                    if (intent == -1) {
                        cancel()
                        return KEY_COMMIT_CANCEL
                    }
                }
                return KEY_CONSUMED
            }
            return KEY_IGNORED
        }

        fun skipNow(): Boolean {
            if (state != STATE_ACTIVE) return false
            remainingMs = 0L
            state = STATE_SKIPPED
            ownsTvFocus = false
            pendingKeyCode = -1
            pausedForKeyHold = false
            return true
        }

        fun cancel(): Boolean {
            if (state != STATE_ACTIVE) return false
            remainingMs = 0L
            state = STATE_CANCELLED
            ownsTvFocus = false
            pendingKeyCode = -1
            pausedForKeyHold = false
            return true
        }

        fun reset() {
            state = STATE_IDLE
            remainingMs = 0L
            ownsTvFocus = false
            pendingKeyCode = -1
            pausedForKeyHold = false
        }
    }

    interface Callbacks {
        fun onSkipExecute(intro: Boolean, targetPositionMs: Int)
        fun onCancelled(intro: Boolean)
        fun onTvDialogStateChanged(open: Boolean)
        fun onTvMediaKey(keyCode: Int) {}
        fun onTvMenuKey() {}
    }

    fun interface PlaybackGuard {
        fun canContinueCountdown(): Boolean
    }

    fun interface SilentDismissListener {
        fun onSilentDismiss(intro: Boolean)
    }

    private class CountdownBar(context: Context) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33ffffff }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F4F8.toInt() }
        private val rect = RectF()
        private var fraction = 0f

        fun setFraction(f: Float) {
            val clamped = max(0f, min(1f, f))
            if (abs(clamped - fraction) > 0.005f) {
                fraction = clamped
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val r = h * 0.5f
            rect.set(0f, 0f, w, h)
            canvas.drawRoundRect(rect, r, r, trackPaint)
            val fillW = w * fraction
            if (fillW > 0f) {
                rect.set(0f, 0f, min(w, max(h, fillW)), h)
                canvas.drawRoundRect(rect, r, r, fillPaint)
            }
        }
    }

    private val controller = Controller()
    private val titleView: TextView
    private val skipBtn: Button
    private val cancelBtn: Button
    private val progressBar: CountdownBar
    private var callbacks: Callbacks? = null
    private var playbackGuard: PlaybackGuard? = null
    private var silentDismissListener: SilentDismissListener? = null
    private var touchInteractionHook: Runnable? = null
    private var reducedTransparency: Boolean = false
    private var notifiedDialogOpen: Boolean = false
    private var skipBtnGainedFocus: Boolean = false

    private val focusSkipBtnRunnable = Runnable {
        if (controller.isActive && controller.ownsTvFocus() && visibility == View.VISIBLE) {
            skipBtn.requestFocus()
        }
    }

    private val tickRunnable: Runnable = object : Runnable {
        override fun run() {
            if (!controller.isActive) return
            val guard = playbackGuard
            if (guard != null && !controller.guardPlaybackCondition(guard.canContinueCountdown())) {
                dismissSilentlyAfterGuard(controller.isIntro)
                return
            }
            val expired = controller.tick(SystemClock.uptimeMillis())
            updateCountdownUi()
            if (expired) {
                finishWithSkip()
            } else {
                postDelayed(this, TICK_MS)
            }
        }
    }

    init {
        tag = "player-skip-countdown-pill"
        orientation = VERTICAL
        isMotionEventSplittingEnabled = false
        setPadding(
            dp(if (isTv) 18f else 14f),
            dp(if (isTv) 12f else 10f),
            dp(if (isTv) 18f else 14f),
            dp(if (isTv) 10f else 8f),
        )
        applySurface()

        val row = LinearLayout(context)
        row.orientation = HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.isMotionEventSplittingEnabled = false

        titleView = TextView(context)
        titleView.tag = "player-skip-countdown-title"
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 15f else 13.5f)
        titleView.setTextColor(0xfff5f5f7.toInt())
        titleView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        titleView.setSingleLine(true)
        titleView.includeFontPadding = false
        if (Build.VERSION.SDK_INT >= 21) {
            titleView.fontFeatureSettings = "tnum"
        }
        val titleLp = LayoutParams(-2, -2)
        titleLp.rightMargin = dp(12f)
        row.addView(titleView, titleLp)

        skipBtn = buildActionButton(context, "立即跳过", true)
        skipBtn.tag = "player-skip-now"
        skipBtn.setOnClickListener {
            touchInteractionHook?.run()
            finishWithSkip()
        }
        val skipLp = LayoutParams(-2, dp(if (isTv) 36f else 32f))
        skipLp.rightMargin = dp(8f)
        row.addView(skipBtn, skipLp)

        cancelBtn = buildActionButton(context, if (isTv) "方向键/返回取消" else "取消", false)
        cancelBtn.tag = "player-skip-cancel"
        cancelBtn.isFocusable = !isTv
        cancelBtn.setOnClickListener {
            touchInteractionHook?.run()
            finishWithCancel()
        }
        row.addView(cancelBtn, LayoutParams(-2, dp(if (isTv) 36f else 32f)))

        if (isTv) {
            skipBtn.isFocusable = true
            skipBtn.isFocusableInTouchMode = true
            skipBtn.setOnKeyListener { _, keyCode, event ->
                if (!controller.isActive) return@setOnKeyListener false
                val result = controller.handleTvKeyEvent(keyCode, event.action, event.repeatCount)
                when (result) {
                    Controller.KEY_COMMIT_SKIP -> {
                        finishWithSkip()
                        true
                    }
                    Controller.KEY_COMMIT_CANCEL -> {
                        finishWithCancel()
                        true
                    }
                    Controller.KEY_COMMIT_MENU -> {
                        finishWithMenu()
                        true
                    }
                    Controller.KEY_MEDIA_PLAYBACK -> {
                        callbacks?.onTvMediaKey(keyCode)
                        true
                    }
                    else -> result == Controller.KEY_CONSUMED
                }
            }
        }

        addView(row, LayoutParams(-2, -2))

        progressBar = CountdownBar(context)
        val barLp = LayoutParams(LayoutParams.MATCH_PARENT, dp(3f))
        barLp.topMargin = dp(8f)
        addView(progressBar, barLp)

        if (Build.VERSION.SDK_INT >= 21) {
            elevation = 0f
        }
        visibility = View.GONE
    }

    private fun dp(v: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (v * d).roundToInt())
    }

    private fun buildActionButton(context: Context, text: String, primary: Boolean): Button {
        val b = Button(context)
        b.text = text
        b.isAllCaps = false
        b.includeFontPadding = false
        b.setSingleLine(true)
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        b.gravity = Gravity.CENTER
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 13.5f else 12.5f)
        b.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        b.setPadding(dp(12f), 0, dp(12f), 0)
        styleButton(b, primary, false)
        if (isTv && primary) {
            b.setOnFocusChangeListener { _, focused ->
                styleButton(b, true, focused)
                if (focused) {
                    skipBtnGainedFocus = true
                } else if (skipBtnGainedFocus && controller.isActive && controller.ownsTvFocus()) {
                    dismissForExternalControlsOrFocusLoss()
                }
            }
        }
        return b
    }

    private fun styleButton(b: Button, primary: Boolean, focused: Boolean) {
        val gd = GradientDrawable()
        gd.cornerRadius = dp(999f).toFloat()
        if (focused) {
            gd.setColor(0xfff5f5f7.toInt())
            gd.setStroke(dp(2f), 0xffffffff.toInt())
            b.setTextColor(0xff0b0d12.toInt())
        } else if (primary) {
            gd.setColor(0xe61c202c.toInt())
            gd.setStroke(max(1, dp(1f)), 0x55ffffff)
            b.setTextColor(0xfff5f5f7.toInt())
        } else {
            gd.setColor(0xb8101218.toInt())
            gd.setStroke(max(1, dp(1f)), 0x24ffffff)
            b.setTextColor(0xffd2d6de.toInt())
        }
        b.background = gd
    }

    private fun applySurface() {
        val bg = GradientDrawable()
        bg.cornerRadius = dp(if (isTv) 16f else 14f).toFloat()
        bg.setColor(if (reducedTransparency) 0xf50c0e14.toInt() else 0xe00c0e14.toInt())
        bg.setStroke(max(1, dp(1f)), if (reducedTransparency) 0x55ffffff else 0x2effffff)
        background = bg
    }

    fun setReducedTransparency(reducedTransparency: Boolean) {
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency
            applySurface()
        }
    }

    fun setCallbacks(callbacks: Callbacks?) {
        this.callbacks = callbacks
    }

    fun setPlaybackGuard(playbackGuard: PlaybackGuard?) {
        this.playbackGuard = playbackGuard
    }

    fun setSilentDismissListener(silentDismissListener: SilentDismissListener?) {
        this.silentDismissListener = silentDismissListener
    }

    fun setTouchInteractionHook(touchInteractionHook: Runnable?) {
        this.touchInteractionHook = touchInteractionHook
    }

    fun isActive(): Boolean = controller.isActive

    fun isIntroActive(): Boolean = controller.isActive && controller.isIntro

    @JvmOverloads
    fun start(
        intro: Boolean,
        targetPositionMs: Int,
        controlsHidden: Boolean,
        hasModalDialog: Boolean = false,
    ) {
        if (controller.isActive) return
        val guard = playbackGuard
        if (guard != null && !guard.canContinueCountdown()) return
        val takeTvFocus = Controller.shouldTakeTvFocus(isTv, hasModalDialog)
        skipBtnGainedFocus = false
        controller.start(intro, targetPositionMs, SystemClock.uptimeMillis(), takeTvFocus)
        updateCountdownUi()
        visibility = View.VISIBLE
        if (takeTvFocus) {
            notifiedDialogOpen = true
            callbacks?.onTvDialogStateChanged(true)
            skipBtn.requestFocus()
            skipBtn.removeCallbacks(focusSkipBtnRunnable)
            skipBtn.post(focusSkipBtnRunnable)
        }
        removeCallbacks(tickRunnable)
        postDelayed(tickRunnable, TICK_MS)
    }

    /** Called when TV controls transition from hidden to visible while this pill is active. */
    fun onExternalControlsShown() {
        if (isTv && controller.isActive) {
            dismissForExternalControlsOrFocusLoss()
        }
    }

    private fun dismissForExternalControlsOrFocusLoss() {
        val guard = playbackGuard
        val playbackAllowed = guard == null || guard.canContinueCountdown()
        val wasIntro = controller.isIntro
        val outcome = controller.dismissOnExternalControlsOrFocusLoss(playbackAllowed)
        if (outcome == Controller.STATE_CANCELLED) {
            removeCallbacks(tickRunnable)
            skipBtn.removeCallbacks(focusSkipBtnRunnable)
            skipBtnGainedFocus = false
            controller.reset()
            visibility = View.GONE
            releaseTvDialogState()
            callbacks?.onCancelled(wasIntro)
        } else {
            dismissSilentlyAfterGuard(wasIntro)
        }
    }

    /** Synchronously evaluates the playback guard and silently dismisses if playback paused/lost. */
    fun syncPlaybackGuard() {
        if (!controller.isActive) return
        val guard = playbackGuard
        if (guard != null && !guard.canContinueCountdown()) {
            dismissSilently()
        }
    }

    private fun dismissSilentlyAfterGuard(wasIntro: Boolean) {
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        visibility = View.GONE
        releaseTvDialogState()
        silentDismissListener?.onSilentDismiss(wasIntro)
    }

    fun dismissSilently() {
        val wasActive = controller.isActive
        val wasIntro = controller.isIntro
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        controller.reset()
        visibility = View.GONE
        releaseTvDialogState()
        if (wasActive) {
            silentDismissListener?.onSilentDismiss(wasIntro)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != View.VISIBLE && controller.isActive) {
            dismissSilently()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (!hasWindowFocus && controller.isActive) {
            dismissSilently()
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        controller.reset()
        releaseTvDialogState()
        super.onDetachedFromWindow()
    }

    private fun finishWithSkip() {
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        val guard = playbackGuard
        if (guard != null && !guard.canContinueCountdown()) {
            val wasIntro = controller.isIntro
            controller.reset()
            visibility = View.GONE
            releaseTvDialogState()
            silentDismissListener?.onSilentDismiss(wasIntro)
            return
        }
        val wasIntro = controller.isIntro
        val target = controller.targetPositionMs
        if (!controller.skipNow() && controller.state != Controller.STATE_SKIPPED) return
        controller.reset()
        visibility = View.GONE
        releaseTvDialogState()
        callbacks?.onSkipExecute(wasIntro, target)
    }

    private fun finishWithCancel() {
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        val wasIntro = controller.isIntro
        if (!controller.cancel() && controller.state != Controller.STATE_CANCELLED) return
        controller.reset()
        visibility = View.GONE
        releaseTvDialogState()
        callbacks?.onCancelled(wasIntro)
    }

    private fun finishWithMenu() {
        removeCallbacks(tickRunnable)
        skipBtn.removeCallbacks(focusSkipBtnRunnable)
        skipBtnGainedFocus = false
        val wasIntro = controller.isIntro
        if (!controller.cancel() && controller.state != Controller.STATE_CANCELLED) return
        controller.reset()
        visibility = View.GONE
        releaseTvDialogState()
        callbacks?.onCancelled(wasIntro)
        callbacks?.onTvMenuKey()
    }

    private fun releaseTvDialogState() {
        if (notifiedDialogOpen) {
            notifiedDialogOpen = false
            callbacks?.onTvDialogStateChanged(false)
        }
    }

    private fun updateCountdownUi() {
        val sec = max(1, controller.remainingSecondsCeil)
        titleView.text = (if (controller.isIntro) "即将跳过片头" else "即将跳过片尾") + " · " + sec + "s"
        progressBar.setFraction(controller.progressFraction)
    }
}
