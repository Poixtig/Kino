// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.hud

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
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Session-scoped playback sleep timer state machine and 30-second pre-expiry warning pill.
 * Supports duration presets (15–90m) and end-of-episode stop without blur or shaders.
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
    val PRESET_LABELS: Array<String> = arrayOf(
        "关闭（默认）",
        "15 分钟后停止",
        "30 分钟后停止",
        "45 分钟后停止",
        "60 分钟后停止",
        "90 分钟后停止",
        "播完本集后停止",
    )

    private val VIEW_ID_SEQ = AtomicInteger(0x4d300000)

    @JvmStatic
    fun computeWarningTopMarginPx(tv: Boolean, safeTopPx: Int, density: Float): Int {
        val d = if (density > 0f) density else 1f
        val baseMargin = max(1, ((if (tv) 24f else 18f) * d).roundToInt())
        if (tv) return baseMargin
        return max(baseMargin, max(0, safeTopPx) + baseMargin)
    }

    @JvmStatic
    fun resolveActionUpFocusId(
        warningVisible: Boolean,
        warningExtendBtnId: Int,
        fallbackUpId: Int,
    ): Int = if (warningVisible && warningExtendBtnId != View.NO_ID) {
        warningExtendBtnId
    } else {
        fallbackUpId
    }

    private fun allocateViewId(): Int =
        if (Build.VERSION.SDK_INT >= 17) View.generateViewId() else VIEW_ID_SEQ.getAndIncrement()

    /** Pure-JVM sleep timer state controller. */
    class Controller {
        private var currentMode: Int = MODE_OFF
        private var expireAtMs: Long = -1L
        private var hasExpired: Boolean = false

        fun getMode(): Int = currentMode

        fun isActive(): Boolean = currentMode != MODE_OFF && !hasExpired

        fun isEndOfEpisodeMode(): Boolean = currentMode == MODE_END_OF_EPISODE && !hasExpired

        fun isExpired(): Boolean = hasExpired

        fun selectPreset(presetMode: Int, nowMs: Long) {
            hasExpired = false
            val validMode = if (presetMode in MODE_OFF..MODE_END_OF_EPISODE) presetMode else MODE_OFF
            currentMode = validMode
            val minutes = minutesForMode(validMode)
            expireAtMs = if (minutes > 0L) nowMs + minutes * 60_000L else -1L
        }

        fun cancel() {
            currentMode = MODE_OFF
            expireAtMs = -1L
            hasExpired = false
        }

        fun onPlayerSessionClosed(preserveForInPlaceSwitch: Boolean) {
            if (!preserveForInPlaceSwitch) cancel()
        }

        fun onNewPlaybackSession(preserveFromInPlaceSwitch: Boolean, nowMs: Long) {
            if (!preserveFromInPlaceSwitch) {
                cancel()
                return
            }
            if (isActive() && expireAtMs >= 0L && nowMs >= expireAtMs) {
                cancel()
            }
        }

        fun extend15Minutes(nowMs: Long) {
            if (currentMode == MODE_OFF) {
                selectPreset(MODE_15M, nowMs)
                return
            }
            hasExpired = false
            if (currentMode == MODE_END_OF_EPISODE) {
                currentMode = MODE_15M
                expireAtMs = nowMs + EXTEND_STEP_MS
            } else {
                expireAtMs = max(nowMs, expireAtMs) + EXTEND_STEP_MS
            }
        }

        fun remainingMs(nowMs: Long): Long {
            if (!isActive() || expireAtMs < 0L) return -1L
            return max(0L, expireAtMs - nowMs)
        }

        fun shouldShowPreExpiryWarning(nowMs: Long): Boolean {
            val rem = remainingMs(nowMs)
            return rem in 1L..WARNING_WINDOW_MS
        }

        fun tick(nowMs: Long): Boolean {
            if (!isActive() || expireAtMs < 0L) return false
            if (nowMs >= expireAtMs) {
                hasExpired = true
                currentMode = MODE_OFF
                expireAtMs = -1L
                return true
            }
            return false
        }

        fun onEpisodeCompleted(): Boolean {
            if (!isEndOfEpisodeMode()) return false
            hasExpired = true
            currentMode = MODE_OFF
            expireAtMs = -1L
            return true
        }

        fun summaryLabel(nowMs: Long): String {
            if (!isActive()) return "关闭"
            if (currentMode == MODE_END_OF_EPISODE) return "播完本集"
            val rem = remainingMs(nowMs)
            if (rem <= 0L) return "即将停止"
            val totalSec = (rem + 999L) / 1000L
            if (totalSec < 60L) return "剩 $totalSec 秒"
            val totalMin = (totalSec + 59L) / 60L
            return "剩 $totalMin 分钟"
        }

        fun formatLivePillLabel(nowMs: Long): String {
            if (!isActive()) return ""
            if (currentMode == MODE_END_OF_EPISODE) return "定时 · 本集后停"
            val rem = remainingMs(nowMs)
            if (rem <= 0L) return "定时 · 00:00"
            val totalSec = (rem + 999L) / 1000L
            val hours = totalSec / 3600L
            val minutes = (totalSec % 3600L) / 60L
            val seconds = totalSec % 60L
            return if (hours > 0L) {
                String.format(Locale.ROOT, "定时 %d:%02d:%02d", hours, minutes, seconds)
            } else {
                String.format(Locale.ROOT, "定时 %02d:%02d", minutes, seconds)
            }
        }

        companion object {
            @JvmStatic
            fun minutesForMode(mode: Int): Long = when (mode) {
                MODE_15M -> 15L
                MODE_30M -> 30L
                MODE_45M -> 45L
                MODE_60M -> 60L
                MODE_90M -> 90L
                else -> 0L
            }
        }
    }

    /** Pre-expiry countdown pill allowing immediate +15m extension or cancellation. */
    class WarningPill(
        context: Context,
        private val isTv: Boolean,
        onExtend: Runnable?,
        onCancel: Runnable?,
    ) : LinearLayout(context) {
        private val countdownLabel: TextView
        private val extendButton: Button
        private val cancelButton: Button
        private var interactionHook: Runnable? = null
        private var reducedTransparency: Boolean = false
        private var safeTopPx: Int = 0

        private val focusExtendTask = Runnable {
            if (visibility == View.VISIBLE) {
                extendButton.requestFocus()
            }
        }

        init {
            tag = "player-sleep-warning-pill"
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isMotionEventSplittingEnabled = false
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            updateBackgroundSurface()

            countdownLabel = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isTv) 14f else 12.5f)
                setTextColor(0xfff5f5f7.toInt())
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                isSingleLine = true
                includeFontPadding = false
                if (Build.VERSION.SDK_INT >= 21) {
                    fontFeatureSettings = "tnum"
                }
            }
            addView(
                countdownLabel,
                LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = dp(10f)
                },
            )

            val btnHeight = dp(if (isTv) 34f else 30f)
            extendButton = buildPillButton(context, "+15 分钟", emphasized = true).apply {
                id = allocateViewId()
                tag = "player-sleep-extend"
                setOnClickListener {
                    interactionHook?.run()
                    onExtend?.run()
                }
            }
            addView(
                extendButton,
                LayoutParams(LayoutParams.WRAP_CONTENT, btnHeight).apply { rightMargin = dp(6f) },
            )

            cancelButton = buildPillButton(context, "取消", emphasized = false).apply {
                id = allocateViewId()
                tag = "player-sleep-cancel"
                setOnClickListener {
                    interactionHook?.run()
                    onCancel?.run()
                }
            }
            addView(cancelButton, LayoutParams(LayoutParams.WRAP_CONTENT, btnHeight))

            if (isTv) {
                extendButton.nextFocusLeftId = cancelButton.id
                extendButton.nextFocusRightId = cancelButton.id
                extendButton.nextFocusUpId = extendButton.id
                cancelButton.nextFocusLeftId = extendButton.id
                cancelButton.nextFocusRightId = extendButton.id
                cancelButton.nextFocusUpId = cancelButton.id
            }

            if (Build.VERSION.SDK_INT >= 21) elevation = 0f
            visibility = View.GONE
        }

        fun setTouchInteractionHook(touchInteractionHook: Runnable?) {
            interactionHook = touchInteractionHook
        }

        fun getExtendButtonId(): Int = extendButton.id

        fun getCancelButtonId(): Int = cancelButton.id

        fun getExtendButton(): Button = extendButton

        fun getCancelButton(): Button = cancelButton

        fun isShowing(): Boolean = visibility == View.VISIBLE

        fun setDownFocusTargetId(targetId: Int) {
            if (!isTv) return
            extendButton.nextFocusDownId = targetId
            cancelButton.nextFocusDownId = targetId
        }

        fun requestInitialTvFocus() {
            if (!isTv || visibility != View.VISIBLE) return
            extendButton.removeCallbacks(focusExtendTask)
            extendButton.requestFocus()
            extendButton.post(focusExtendTask)
        }

        fun updateSafeTop(safeTopPx: Int) {
            this.safeTopPx = max(0, safeTopPx)
            val lp = layoutParams as? FrameLayout.LayoutParams ?: return
            val density = resources?.displayMetrics?.density ?: 1f
            val targetTop = computeWarningTopMarginPx(isTv, this.safeTopPx, density)
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop
                layoutParams = lp
            }
        }

        fun setReducedTransparency(reducedTransparency: Boolean) {
            if (this.reducedTransparency != reducedTransparency) {
                this.reducedTransparency = reducedTransparency
                updateBackgroundSurface()
            }
        }

        fun showCountdownSeconds(secondsLeft: Long) {
            countdownLabel.text = "定时关闭 · 剩余 ${max(1L, secondsLeft)} 秒"
            if (visibility != View.VISIBLE) {
                visibility = View.VISIBLE
            }
        }

        fun hide() {
            extendButton.removeCallbacks(focusExtendTask)
            if (visibility != View.GONE) {
                visibility = View.GONE
            }
        }

        override fun onDetachedFromWindow() {
            extendButton.removeCallbacks(focusExtendTask)
            super.onDetachedFromWindow()
        }

        private fun dp(value: Float): Int {
            val d = resources?.displayMetrics?.density ?: 1f
            return max(1, (value * d).roundToInt())
        }

        private fun buildPillButton(context: Context, labelText: String, emphasized: Boolean): Button {
            return Button(context).apply {
                text = labelText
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
                applyButtonVisual(this, emphasized, focused = false)
                if (isTv) {
                    setOnFocusChangeListener { _, hasFocus ->
                        applyButtonVisual(this, emphasized, hasFocus)
                    }
                }
            }
        }

        private fun applyButtonVisual(button: Button, emphasized: Boolean, focused: Boolean) {
            val existing = button.background as? GradientDrawable
            val drawable = existing ?: GradientDrawable()
            drawable.cornerRadius = dp(999f).toFloat()
            when {
                focused -> {
                    drawable.setColor(0xfff5f5f7.toInt())
                    drawable.setStroke(dp(2f), 0xffffffff.toInt())
                    button.setTextColor(0xff0b0d12.toInt())
                }
                emphasized -> {
                    drawable.setColor(0xe61c202c.toInt())
                    drawable.setStroke(max(1, dp(1f)), 0x55ffffff)
                    button.setTextColor(0xfff5f5f7.toInt())
                }
                else -> {
                    drawable.setColor(0xb8101218.toInt())
                    drawable.setStroke(max(1, dp(1f)), 0x24ffffff)
                    button.setTextColor(0xffd2d6de.toInt())
                }
            }
            if (existing == null) button.background = drawable
        }

        private fun updateBackgroundSurface() {
            val existing = background as? GradientDrawable
            val drawable = existing ?: GradientDrawable()
            drawable.cornerRadius = dp(999f).toFloat()
            drawable.setColor(if (reducedTransparency) 0xf50c0e14.toInt() else 0xe00c0e14.toInt())
            drawable.setStroke(max(1, dp(1f)), 0x2effffff)
            if (existing == null) background = drawable
        }
    }
}
