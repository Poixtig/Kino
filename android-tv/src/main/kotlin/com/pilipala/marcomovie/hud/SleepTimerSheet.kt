// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Session-scoped sleep timer controller and pre-expiry warning banner (player-hud-spec.md §4.5).
 *
 * Cold-start default is OFF. Supports 15m / 30m / 60m / 90m / End-of-Episode presets, a 30s
 * pre-expiry warning banner with "+15m" extension or cancel, and zero blur/shaders for ARM32 TV.
 */
object SleepTimerSheet {
    const val MODE_OFF = 0
    const val MODE_15M = 1
    const val MODE_30M = 2
    const val MODE_45M = 3
    const val MODE_60M = 4
    const val MODE_90M = 5
    const val MODE_END_OF_EPISODE = 6

    const val WARNING_WINDOW_MS = 30_000L
    const val EXTEND_STEP_MS = 15L * 60_000L

    @JvmField
    val PRESET_LABELS: Array<String> =
        arrayOf(
            "关闭（默认）",
            "15 分钟后停止",
            "30 分钟后停止",
            "45 分钟后停止",
            "60 分钟后停止",
            "90 分钟后停止",
            "播完本集后停止"
        )

    private val FALLBACK_VIEW_ID = AtomicInteger(0x4d300000)

    /** Computes the top margin for the pre-expiry warning pill respecting mobile safe.top inset. */
    @JvmStatic
    fun computeWarningTopMarginPx(tv: Boolean, safeTopPx: Int, density: Float): Int {
        val d = if (density > 0f) density else 1f
        val base = Math.max(1, Math.round((if (tv) 24f else 18f) * d))
        if (tv) return base
        return Math.max(base, Math.max(0, safeTopPx) + base)
    }

    /**
     * Resolves `nextFocusUpId` for TV playback actions so D-pad Up reaches the 30s sleep
     * warning pill whenever visible instead of locking focus onto the action row itself.
     */
    @JvmStatic
    fun resolveActionUpFocusId(
        warningVisible: Boolean,
        warningExtendBtnId: Int,
        fallbackUpId: Int
    ): Int {
        return if (warningVisible && warningExtendBtnId != View.NO_ID) {
            warningExtendBtnId
        } else {
            fallbackUpId
        }
    }

    private fun nextViewId(): Int {
        return if (Build.VERSION.SDK_INT >= 17) {
            View.generateViewId()
        } else {
            FALLBACK_VIEW_ID.getAndIncrement()
        }
    }

    /** Pure-JVM sleep timer state controller for deterministic unit checks. */
    class Controller {
        private var mode: Int = MODE_OFF
        private var deadlineMs: Long = -1L
        private var expired: Boolean = false

        fun getMode(): Int = mode

        fun isActive(): Boolean = mode != MODE_OFF && !expired

        fun isEndOfEpisodeMode(): Boolean = mode == MODE_END_OF_EPISODE && !expired

        fun isExpired(): Boolean = expired

        fun selectPreset(presetMode: Int, nowMs: Long) {
            expired = false
            val clamped =
                if (presetMode < MODE_OFF || presetMode > MODE_END_OF_EPISODE) MODE_OFF else presetMode
            mode = clamped
            val minutes = minutesForMode(clamped)
            deadlineMs = if (minutes > 0L) nowMs + minutes * 60_000L else -1L
        }

        fun cancel() {
            mode = MODE_OFF
            deadlineMs = -1L
            expired = false
        }

        /**
         * Clears the session-scoped sleep timer when exiting playback unless an in-place episode or
         * line switch is actively transitioning to the next player instance.
         */
        fun onPlayerSessionClosed(preserveForInPlaceSwitch: Boolean) {
            if (!preserveForInPlaceSwitch) {
                cancel()
            }
        }

        /**
         * Guards a newly opened playback session so an abandoned or already-expired timer from a
         * previous session can never immediately pause a newly opened video.
         */
        fun onNewPlaybackSession(preserveFromInPlaceSwitch: Boolean, nowMs: Long) {
            if (!preserveFromInPlaceSwitch) {
                cancel()
                return
            }
            if (isActive() && deadlineMs >= 0L && nowMs >= deadlineMs) {
                cancel()
            }
        }

        fun extend15Minutes(nowMs: Long) {
            if (mode == MODE_OFF) {
                selectPreset(MODE_15M, nowMs)
                return
            }
            expired = false
            if (mode == MODE_END_OF_EPISODE) {
                mode = MODE_15M
                deadlineMs = nowMs + EXTEND_STEP_MS
            } else {
                val base = Math.max(nowMs, deadlineMs)
                deadlineMs = base + EXTEND_STEP_MS
            }
        }

        fun remainingMs(nowMs: Long): Long {
            if (!isActive() || deadlineMs < 0L) return -1L
            return Math.max(0L, deadlineMs - nowMs)
        }

        fun shouldShowPreExpiryWarning(nowMs: Long): Boolean {
            val rem = remainingMs(nowMs)
            return rem > 0L && rem <= WARNING_WINDOW_MS
        }

        /** Returns `true` if the countdown just reached zero and playback should pause. */
        fun tick(nowMs: Long): Boolean {
            if (!isActive() || deadlineMs < 0L) return false
            if (nowMs >= deadlineMs) {
                expired = true
                mode = MODE_OFF
                deadlineMs = -1L
                return true
            }
            return false
        }

        /** Returns `true` if end-of-episode sleep mode should stop playback now. */
        fun onEpisodeCompleted(): Boolean {
            if (isEndOfEpisodeMode()) {
                expired = true
                mode = MODE_OFF
                deadlineMs = -1L
                return true
            }
            return false
        }

        fun summaryLabel(nowMs: Long): String {
            if (!isActive()) return "关闭"
            if (mode == MODE_END_OF_EPISODE) return "播完本集"
            val rem = remainingMs(nowMs)
            if (rem <= 0L) return "即将停止"
            val sec = (rem + 999L) / 1000L
            if (sec < 60L) return "剩 $sec 秒"
            val min = (sec + 59L) / 60L
            return "剩 $min 分钟"
        }

        fun formatLivePillLabel(nowMs: Long): String {
            if (!isActive()) return ""
            if (mode == MODE_END_OF_EPISODE) return "定时 · 本集后停"
            val rem = remainingMs(nowMs)
            if (rem <= 0L) return "定时 · 00:00"
            val sec = (rem + 999L) / 1000L
            val h = sec / 3600L
            val m = (sec % 3600L) / 60L
            val s = sec % 60L
            return if (h > 0L) {
                String.format(Locale.ROOT, "定时 %d:%02d:%02d", h, m, s)
            } else {
                String.format(Locale.ROOT, "定时 %02d:%02d", m, s)
            }
        }

        companion object {
            @JvmStatic
            fun minutesForMode(mode: Int): Long =
                when (mode) {
                    MODE_15M -> 15L
                    MODE_30M -> 30L
                    MODE_45M -> 45L
                    MODE_60M -> 60L
                    MODE_90M -> 90L
                    else -> 0L
                }
        }
    }

    /** Lightweight pre-expiry warning banner shown in the final 30 seconds. */
    class WarningPill(
        context: Context,
        private val isTv: Boolean,
        onExtend: Runnable?,
        onCancel: Runnable?
    ) : LinearLayout(context) {
        private val label: TextView
        private val extendBtn: Button
        private val cancelBtn: Button
        private var touchInteractionHook: Runnable? = null
        private var reducedTransparency: Boolean = false
        private var safeTopPx: Int = 0
        private val focusExtendBtnRunnable = Runnable {
            if (visibility == View.VISIBLE) {
                extendBtn.requestFocus()
            }
        }

        init {
            tag = "player-sleep-warning-pill"
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isMotionEventSplittingEnabled = false
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            applySurface()

            label = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 12.5f)
                setTextColor(0xfff5f5f7.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                isSingleLine = true
                includeFontPadding = false
                if (Build.VERSION.SDK_INT >= 21) {
                    fontFeatureSettings = "tnum"
                }
            }
            val lblLp = LayoutParams(-2, -2).apply { rightMargin = dp(10f) }
            addView(label, lblLp)

            extendBtn = makeButton(context, "+15 分钟", true).apply {
                id = nextViewId()
                tag = "player-sleep-extend"
                setOnClickListener {
                    touchInteractionHook?.run()
                    onExtend?.run()
                }
            }
            val extLp = LayoutParams(-2, dp(if (isTv) 34f else 30f)).apply { rightMargin = dp(6f) }
            addView(extendBtn, extLp)

            cancelBtn = makeButton(context, "取消", false).apply {
                id = nextViewId()
                tag = "player-sleep-cancel"
                setOnClickListener {
                    touchInteractionHook?.run()
                    onCancel?.run()
                }
            }
            addView(cancelBtn, LayoutParams(-2, dp(if (isTv) 34f else 30f)))

            if (isTv) {
                extendBtn.nextFocusLeftId = cancelBtn.id
                extendBtn.nextFocusRightId = cancelBtn.id
                extendBtn.nextFocusUpId = extendBtn.id
                cancelBtn.nextFocusLeftId = extendBtn.id
                cancelBtn.nextFocusRightId = extendBtn.id
                cancelBtn.nextFocusUpId = cancelBtn.id
            }

            if (Build.VERSION.SDK_INT >= 21) {
                elevation = 0f
            }
            visibility = View.GONE
        }

        fun setTouchInteractionHook(touchInteractionHook: Runnable?) {
            this.touchInteractionHook = touchInteractionHook
        }

        fun getExtendButtonId(): Int = extendBtn.id

        fun getCancelButtonId(): Int = cancelBtn.id

        fun getExtendButton(): Button = extendBtn

        fun getCancelButton(): Button = cancelBtn

        fun isShowing(): Boolean = visibility == View.VISIBLE

        fun setDownFocusTargetId(targetId: Int) {
            if (!isTv) return
            extendBtn.nextFocusDownId = targetId
            cancelBtn.nextFocusDownId = targetId
        }

        fun requestInitialTvFocus() {
            if (!isTv || visibility != View.VISIBLE) return
            extendBtn.removeCallbacks(focusExtendBtnRunnable)
            extendBtn.requestFocus()
            extendBtn.post(focusExtendBtnRunnable)
        }

        fun updateSafeTop(safeTopPx: Int) {
            this.safeTopPx = Math.max(0, safeTopPx)
            val lp = layoutParams as? FrameLayout.LayoutParams ?: return
            val d = resources?.displayMetrics?.density ?: 1f
            val nextTop = computeWarningTopMarginPx(isTv, this.safeTopPx, d)
            if (lp.topMargin != nextTop) {
                lp.topMargin = nextTop
                layoutParams = lp
            }
        }

        private fun dp(v: Float): Int {
            val d = resources?.displayMetrics?.density ?: 1f
            return Math.max(1, Math.round(v * d))
        }

        private fun makeButton(context: Context, text: String, primary: Boolean): Button {
            return Button(context).apply {
                this.text = text
                isAllCaps = false
                includeFontPadding = false
                isSingleLine = true
                minWidth = 0
                minimumWidth = 0
                minHeight = 0
                minimumHeight = 0
                gravity = Gravity.CENTER
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 13f else 12f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(dp(10f), 0, dp(10f), 0)
                isFocusable = isTv
                isFocusableInTouchMode = isTv
                styleButton(this, primary, false)
                if (isTv) {
                    setOnFocusChangeListener { _, f -> styleButton(this, primary, f) }
                }
            }
        }

        private fun styleButton(b: Button, primary: Boolean, focused: Boolean) {
            val existing = b.background as? GradientDrawable
            val gd = existing ?: GradientDrawable()
            gd.cornerRadius = dp(999f).toFloat()
            when {
                focused -> {
                    gd.setColor(0xfff5f5f7.toInt())
                    gd.setStroke(dp(2f), 0xffffffff.toInt())
                    b.setTextColor(0xff0b0d12.toInt())
                }
                primary -> {
                    gd.setColor(0xe61c202c.toInt())
                    gd.setStroke(Math.max(1, dp(1f)), 0x55ffffff)
                    b.setTextColor(0xfff5f5f7.toInt())
                }
                else -> {
                    gd.setColor(0xb8101218.toInt())
                    gd.setStroke(Math.max(1, dp(1f)), 0x24ffffff)
                    b.setTextColor(0xffd2d6de.toInt())
                }
            }
            if (existing == null) b.background = gd
        }

        private fun applySurface() {
            val existing = background as? GradientDrawable
            val gd = existing ?: GradientDrawable()
            gd.cornerRadius = dp(999f).toFloat()
            gd.setColor(if (reducedTransparency) 0xf50c0e14.toInt() else 0xe00c0e14.toInt())
            gd.setStroke(Math.max(1, dp(1f)), 0x2effffff)
            if (existing == null) background = gd
        }

        fun setReducedTransparency(reducedTransparency: Boolean) {
            if (this.reducedTransparency != reducedTransparency) {
                this.reducedTransparency = reducedTransparency
                applySurface()
            }
        }

        fun showCountdownSeconds(secondsLeft: Long) {
            label.text = "定时关闭 · 剩余 ${Math.max(1L, secondsLeft)} 秒"
            if (visibility != View.VISIBLE) {
                visibility = View.VISIBLE
            }
        }

        fun hide() {
            extendBtn.removeCallbacks(focusExtendBtnRunnable)
            if (visibility != View.GONE) {
                visibility = View.GONE
            }
        }

        override fun onDetachedFromWindow() {
            extendBtn.removeCallbacks(focusExtendBtnRunnable)
            super.onDetachedFromWindow()
        }
    }
}
