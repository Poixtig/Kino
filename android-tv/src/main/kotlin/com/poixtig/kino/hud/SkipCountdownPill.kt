// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.hud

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
 * 3-second cancelable intro/outro skip countdown HUD overlay with deterministic TV
 * DPAD focus ownership, playback-state guarding, and zero per-frame draw allocations.
 */
class SkipCountdownPill(context: Context, private val isTv: Boolean) : LinearLayout(context) {
    companion object {
        const val TOTAL_MS: Long = 3000L
        const val TICK_MS: Long = 100L
    }

    /** Pure-JVM countdown state machine for deterministic key routing and lifecycle tests. */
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

            @JvmStatic
            fun shouldTakeTvFocus(isTv: Boolean, hasModalDialog: Boolean): Boolean =
                KinoSkipCountdownKeyPolicySupport.shouldTakeTvFocus(isTv, hasModalDialog)

            @JvmStatic
            fun isMediaPlaybackKey(keyCode: Int): Boolean =
                KinoSkipCountdownKeyPolicySupport.isMediaPlaybackKey(keyCode)

            @JvmStatic
            fun isMenuKey(keyCode: Int): Boolean =
                KinoSkipCountdownKeyPolicySupport.isMenuKey(keyCode)

            @JvmStatic
            fun classifyTvKey(keyCode: Int): Int =
                KinoSkipCountdownKeyPolicySupport.classifyTvKey(keyCode)
        }

        var state: Int = STATE_IDLE
            private set
        var isIntro: Boolean = false
            private set
        var targetPositionMs: Int = 0
            private set
        private var startUptimeMs: Long = 0L
        var remainingMs: Long = 0L
            private set
        private var holdsTvFocus: Boolean = false
        private var heldKeyCode: Int = -1
        private var holdPaused: Boolean = false

        val isActive: Boolean
            get() = state == STATE_ACTIVE

        val remainingSecondsCeil: Int
            get() = if (remainingMs <= 0L) 0 else ((remainingMs + 999L) / 1000L).toInt()

        val progressFraction: Float
            get() = if (TOTAL_MS <= 0L) 0f else (1f - remainingMs / TOTAL_MS.toFloat()).coerceIn(0f, 1f)

        fun ownsTvFocus(): Boolean = holdsTvFocus

        fun start(intro: Boolean, targetPositionMs: Int, nowMs: Long, takeTvFocus: Boolean) {
            isIntro = intro
            this.targetPositionMs = max(0, targetPositionMs)
            startUptimeMs = nowMs
            remainingMs = TOTAL_MS
            holdsTvFocus = takeTvFocus
            heldKeyCode = -1
            holdPaused = false
            state = STATE_ACTIVE
        }

        fun guardPlaybackCondition(allowed: Boolean): Boolean {
            if (state != STATE_ACTIVE) return false
            if (!allowed) {
                reset()
                return false
            }
            return true
        }

        fun dismissOnExternalControlsOrFocusLoss(playbackAllowed: Boolean): Int {
            if (state != STATE_ACTIVE) return STATE_IDLE
            return if (playbackAllowed) {
                cancel()
                STATE_CANCELLED
            } else {
                reset()
                STATE_IDLE
            }
        }

        fun tick(nowMs: Long): Boolean {
            if (state != STATE_ACTIVE || holdPaused) return false
            val elapsed = max(0L, nowMs - startUptimeMs)
            remainingMs = max(0L, TOTAL_MS - elapsed)
            if (remainingMs <= 0L) {
                state = STATE_SKIPPED
                holdsTvFocus = false
                heldKeyCode = -1
                holdPaused = false
                return true
            }
            return false
        }

        fun handleTvKeyEvent(keyCode: Int, action: Int, repeatCount: Int): Int {
            if (state != STATE_ACTIVE) return KEY_IGNORED

            if (isMediaPlaybackKey(keyCode)) {
                return when (action) {
                    KeyEvent.ACTION_DOWN -> if (repeatCount == 0) KEY_MEDIA_PLAYBACK else KEY_CONSUMED
                    KeyEvent.ACTION_UP -> KEY_CONSUMED
                    else -> KEY_IGNORED
                }
            }

            if (isMenuKey(keyCode)) {
                return when (action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (repeatCount == 0 && heldKeyCode < 0) {
                            heldKeyCode = keyCode
                            holdPaused = true
                        }
                        KEY_CONSUMED
                    }
                    KeyEvent.ACTION_UP -> {
                        if (heldKeyCode < 0 || heldKeyCode == keyCode) {
                            heldKeyCode = -1
                            holdPaused = false
                            cancel()
                            KEY_COMMIT_MENU
                        } else {
                            KEY_CONSUMED
                        }
                    }
                    else -> KEY_IGNORED
                }
            }

            val intent = classifyTvKey(keyCode)
            if (intent == 0) return KEY_IGNORED

            return when (action) {
                KeyEvent.ACTION_DOWN -> {
                    if (repeatCount == 0 && heldKeyCode < 0) {
                        heldKeyCode = keyCode
                        holdPaused = true
                    }
                    KEY_CONSUMED
                }
                KeyEvent.ACTION_UP -> {
                    if (heldKeyCode < 0 || heldKeyCode == keyCode) {
                        heldKeyCode = -1
                        holdPaused = false
                        when (intent) {
                            1 -> {
                                skipNow()
                                KEY_COMMIT_SKIP
                            }
                            -1 -> {
                                cancel()
                                KEY_COMMIT_CANCEL
                            }
                            else -> KEY_CONSUMED
                        }
                    } else {
                        KEY_CONSUMED
                    }
                }
                else -> KEY_IGNORED
            }
        }

        fun skipNow(): Boolean {
            if (state != STATE_ACTIVE) return false
            remainingMs = 0L
            state = STATE_SKIPPED
            holdsTvFocus = false
            heldKeyCode = -1
            holdPaused = false
            return true
        }

        fun cancel(): Boolean {
            if (state != STATE_ACTIVE) return false
            remainingMs = 0L
            state = STATE_CANCELLED
            holdsTvFocus = false
            heldKeyCode = -1
            holdPaused = false
            return true
        }

        fun reset() {
            state = STATE_IDLE
            remainingMs = 0L
            holdsTvFocus = false
            heldKeyCode = -1
            holdPaused = false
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

    private class ProgressBarView(context: Context) : View(context) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33ffffff }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF2F4F8.toInt() }
        private val drawRect = RectF()
        private var progress = 0f

        fun updateFraction(fraction: Float) {
            val clamped = fraction.coerceIn(0f, 1f)
            if (abs(clamped - progress) > 0.005f) {
                progress = clamped
                invalidate()
            }
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f || h <= 0f) return
            val radius = h * 0.5f
            drawRect.set(0f, 0f, w, h)
            canvas.drawRoundRect(drawRect, radius, radius, trackPaint)
            val fillWidth = w * progress
            if (fillWidth > 0f) {
                drawRect.set(0f, 0f, min(w, max(h, fillWidth)), h)
                canvas.drawRoundRect(drawRect, radius, radius, fillPaint)
            }
        }
    }

    private val controller = Controller()
    private val titleLabel: TextView
    private val skipButton: Button
    private val cancelButton: Button
    private val progressBar: ProgressBarView

    private var callbacks: Callbacks? = null
    private var playbackGuard: PlaybackGuard? = null
    private var silentDismissListener: SilentDismissListener? = null
    private var interactionHook: Runnable? = null
    private var reducedTransparency: Boolean = false
    private var dialogOpenReported: Boolean = false
    private var primaryFocusAcquired: Boolean = false

    private val focusPrimaryTask = Runnable {
        if (controller.isActive && controller.ownsTvFocus() && visibility == View.VISIBLE) {
            skipButton.requestFocus()
        }
    }

    private val countdownTickTask = object : Runnable {
        override fun run() {
            if (!controller.isActive) return
            val guard = playbackGuard
            if (guard != null && !controller.guardPlaybackCondition(guard.canContinueCountdown())) {
                dismissSilentlyAfterGuard(controller.isIntro)
                return
            }
            val finished = controller.tick(SystemClock.uptimeMillis())
            refreshCountdownViews()
            if (finished) {
                completeWithSkip()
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
        applyContainerSurface()

        val actionRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isMotionEventSplittingEnabled = false
        }

        titleLabel = TextView(context).apply {
            tag = "player-skip-countdown-title"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 15f else 13.5f)
            setTextColor(0xfff5f5f7.toInt())
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setSingleLine(true)
            includeFontPadding = false
            if (Build.VERSION.SDK_INT >= 21) fontFeatureSettings = "tnum"
        }
        actionRow.addView(
            titleLabel,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(12f)
            },
        )

        val btnH = dp(if (isTv) 36f else 32f)
        skipButton = createButton(context, "立即跳过", primary = true).apply {
            tag = "player-skip-now"
            setOnClickListener {
                interactionHook?.run()
                completeWithSkip()
            }
        }
        actionRow.addView(
            skipButton,
            LayoutParams(LayoutParams.WRAP_CONTENT, btnH).apply { rightMargin = dp(8f) },
        )

        cancelButton = createButton(context, if (isTv) "方向键/返回取消" else "取消", primary = false).apply {
            tag = "player-skip-cancel"
            isFocusable = !isTv
            setOnClickListener {
                interactionHook?.run()
                completeWithCancel()
            }
        }
        actionRow.addView(cancelButton, LayoutParams(LayoutParams.WRAP_CONTENT, btnH))

        if (isTv) {
            skipButton.isFocusable = true
            skipButton.isFocusableInTouchMode = true
            skipButton.setOnKeyListener { _, keyCode, event ->
                if (!controller.isActive) return@setOnKeyListener false
                when (val outcome = controller.handleTvKeyEvent(keyCode, event.action, event.repeatCount)) {
                    Controller.KEY_COMMIT_SKIP -> {
                        completeWithSkip()
                        true
                    }
                    Controller.KEY_COMMIT_CANCEL -> {
                        completeWithCancel()
                        true
                    }
                    Controller.KEY_COMMIT_MENU -> {
                        completeWithMenu()
                        true
                    }
                    Controller.KEY_MEDIA_PLAYBACK -> {
                        callbacks?.onTvMediaKey(keyCode)
                        true
                    }
                    else -> outcome == Controller.KEY_CONSUMED
                }
            }
        }

        addView(actionRow, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        progressBar = ProgressBarView(context)
        addView(
            progressBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(3f)).apply { topMargin = dp(8f) },
        )

        if (Build.VERSION.SDK_INT >= 21) elevation = 0f
        visibility = View.GONE
    }

    fun setReducedTransparency(reducedTransparency: Boolean) {
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency
            applyContainerSurface()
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
        interactionHook = touchInteractionHook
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

        val takeFocus = Controller.shouldTakeTvFocus(isTv, hasModalDialog)
        primaryFocusAcquired = false
        controller.start(intro, targetPositionMs, SystemClock.uptimeMillis(), takeFocus)
        refreshCountdownViews()
        visibility = View.VISIBLE

        if (takeFocus) {
            dialogOpenReported = true
            callbacks?.onTvDialogStateChanged(true)
            skipButton.requestFocus()
            skipButton.removeCallbacks(focusPrimaryTask)
            skipButton.post(focusPrimaryTask)
        }
        removeCallbacks(countdownTickTask)
        postDelayed(countdownTickTask, TICK_MS)
    }

    fun onExternalControlsShown() {
        if (isTv && controller.isActive) {
            handleExternalInterrupt()
        }
    }

    fun syncPlaybackGuard() {
        if (!controller.isActive) return
        val guard = playbackGuard
        if (guard != null && !guard.canContinueCountdown()) {
            dismissSilently()
        }
    }

    fun dismissSilently() {
        val wasActive = controller.isActive
        val wasIntro = controller.isIntro
        clearTimersAndFocusFlag()
        controller.reset()
        visibility = View.GONE
        notifyDialogClosedIfNeeded()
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
        clearTimersAndFocusFlag()
        controller.reset()
        notifyDialogClosedIfNeeded()
        super.onDetachedFromWindow()
    }

    private fun dp(value: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (value * d).roundToInt())
    }

    private fun createButton(context: Context, label: String, primary: Boolean): Button {
        return Button(context).apply {
            text = label
            isAllCaps = false
            includeFontPadding = false
            setSingleLine(true)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 13.5f else 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(12f), 0, dp(12f), 0)
            styleActionButton(this, primary, focused = false)
            if (isTv && primary) {
                setOnFocusChangeListener { _, focused ->
                    styleActionButton(this, primary = true, focused = focused)
                    if (focused) {
                        primaryFocusAcquired = true
                    } else if (primaryFocusAcquired && controller.isActive && controller.ownsTvFocus()) {
                        handleExternalInterrupt()
                    }
                }
            }
        }
    }

    private fun styleActionButton(button: Button, primary: Boolean, focused: Boolean) {
        button.background = GradientDrawable().apply {
            cornerRadius = dp(999f).toFloat()
            when {
                focused -> {
                    setColor(0xfff5f5f7.toInt())
                    setStroke(dp(2f), 0xffffffff.toInt())
                    button.setTextColor(0xff0b0d12.toInt())
                }
                primary -> {
                    setColor(0xe61c202c.toInt())
                    setStroke(max(1, dp(1f)), 0x55ffffff)
                    button.setTextColor(0xfff5f5f7.toInt())
                }
                else -> {
                    setColor(0xb8101218.toInt())
                    setStroke(max(1, dp(1f)), 0x24ffffff)
                    button.setTextColor(0xffd2d6de.toInt())
                }
            }
        }
    }

    private fun applyContainerSurface() {
        background = GradientDrawable().apply {
            cornerRadius = dp(if (isTv) 16f else 14f).toFloat()
            setColor(if (reducedTransparency) 0xf50c0e14.toInt() else 0xe00c0e14.toInt())
            setStroke(max(1, dp(1f)), if (reducedTransparency) 0x55ffffff else 0x2effffff)
        }
    }

    private fun handleExternalInterrupt() {
        val guard = playbackGuard
        val allowed = guard == null || guard.canContinueCountdown()
        val wasIntro = controller.isIntro
        if (controller.dismissOnExternalControlsOrFocusLoss(allowed) == Controller.STATE_CANCELLED) {
            clearTimersAndFocusFlag()
            controller.reset()
            visibility = View.GONE
            notifyDialogClosedIfNeeded()
            callbacks?.onCancelled(wasIntro)
        } else {
            dismissSilentlyAfterGuard(wasIntro)
        }
    }

    private fun dismissSilentlyAfterGuard(wasIntro: Boolean) {
        clearTimersAndFocusFlag()
        visibility = View.GONE
        notifyDialogClosedIfNeeded()
        silentDismissListener?.onSilentDismiss(wasIntro)
    }

    private fun completeWithSkip() {
        clearTimersAndFocusFlag()
        val guard = playbackGuard
        if (guard != null && !guard.canContinueCountdown()) {
            val wasIntro = controller.isIntro
            controller.reset()
            visibility = View.GONE
            notifyDialogClosedIfNeeded()
            silentDismissListener?.onSilentDismiss(wasIntro)
            return
        }
        val wasIntro = controller.isIntro
        val targetPos = controller.targetPositionMs
        if (!controller.skipNow() && controller.state != Controller.STATE_SKIPPED) return
        controller.reset()
        visibility = View.GONE
        notifyDialogClosedIfNeeded()
        callbacks?.onSkipExecute(wasIntro, targetPos)
    }

    private fun completeWithCancel() {
        clearTimersAndFocusFlag()
        val wasIntro = controller.isIntro
        if (!controller.cancel() && controller.state != Controller.STATE_CANCELLED) return
        controller.reset()
        visibility = View.GONE
        notifyDialogClosedIfNeeded()
        callbacks?.onCancelled(wasIntro)
    }

    private fun completeWithMenu() {
        clearTimersAndFocusFlag()
        val wasIntro = controller.isIntro
        if (!controller.cancel() && controller.state != Controller.STATE_CANCELLED) return
        controller.reset()
        visibility = View.GONE
        notifyDialogClosedIfNeeded()
        callbacks?.onCancelled(wasIntro)
        callbacks?.onTvMenuKey()
    }

    private fun clearTimersAndFocusFlag() {
        removeCallbacks(countdownTickTask)
        skipButton.removeCallbacks(focusPrimaryTask)
        primaryFocusAcquired = false
    }

    private fun notifyDialogClosedIfNeeded() {
        if (dialogOpenReported) {
            dialogOpenReported = false
            callbacks?.onTvDialogStateChanged(false)
        }
    }

    private fun refreshCountdownViews() {
        val sec = max(1, controller.remainingSecondsCeil)
        val prefix = if (controller.isIntro) "即将跳过片头" else "即将跳过片尾"
        titleLabel.text = "$prefix · ${sec}s"
        progressBar.updateFraction(controller.progressFraction)
    }
}
