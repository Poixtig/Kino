// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost

/** A local marking transaction. Player control, persistence and global key routing belong to A. */
internal class TvMarkerOverlay(a: KinoAppHost, private val listener: Listener) : FrameLayout(a.asActivity()) {
    interface Listener {
        fun confirm(intro: Boolean, selectedTimeMs: Long, durationMs: Long)
        fun cancel()
        fun preview(selectedTimeMs: Long)
    }

    /** No clock or player reference: only a frozen position and explicit adjustments can change it. */
    internal class State {
        @JvmField var frozen: Boolean = false
        @JvmField var closed: Boolean = false
        @JvmField var intro: Boolean = false
        @JvmField var editingTime: Boolean = false
        @JvmField var entryPositionMs: Long = 0L
        @JvmField var selectedTimeMs: Long = 0L
        @JvmField var durationMs: Long = 0L
        internal var pendingActionKey: Int = -1
        private var pendingDownTime: Long = -1L

        fun freeze(positionMs: Long, durationMs: Long): Boolean {
            if (frozen || closed) return false
            frozen = true
            this.durationMs = maxOf(0L, durationMs)
            entryPositionMs = maxOf(0L, positionMs)
            selectedTimeMs = entryPositionMs
            intro = durationMs <= 0L || entryPositionMs < durationMs / 2L
            return true
        }

        fun canConfirm(): Boolean =
            frozen && !closed && selectedTimeMs > 0L && (durationMs <= 0L || selectedTimeMs < durationMs)

        fun adjust(deltaMs: Long) {
            if (!frozen || closed) return
            val max = if (durationMs > 0L) durationMs - 1L else Long.MAX_VALUE
            selectedTimeMs = when {
                deltaMs > 0L && deltaMs > max - selectedTimeMs -> max
                deltaMs < 0L && deltaMs < -selectedTimeMs -> 0L
                else -> selectedTimeMs + deltaMs
            }.coerceIn(0L, max)
        }

        @JvmOverloads
        fun key(
            key: Int,
            action: Int,
            repeat: Int,
            canceled: Boolean,
            downTime: Long = 0L,
        ): Int {
            if (key == KeyEvent.KEYCODE_MENU ||
                key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                key == KeyEvent.KEYCODE_MEDIA_PLAY ||
                key == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                key == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
                key == KeyEvent.KEYCODE_MEDIA_REWIND
            ) {
                if (action == KeyEvent.ACTION_DOWN) pendingActionKey = -1
                return HANDLED
            }
            if (key != KeyEvent.KEYCODE_BACK &&
                key != KeyEvent.KEYCODE_DPAD_LEFT &&
                key != KeyEvent.KEYCODE_DPAD_RIGHT &&
                key != KeyEvent.KEYCODE_DPAD_UP &&
                key != KeyEvent.KEYCODE_DPAD_DOWN &&
                key != KeyEvent.KEYCODE_DPAD_CENTER &&
                key != KeyEvent.KEYCODE_ENTER &&
                key != KeyEvent.KEYCODE_NUMPAD_ENTER
            ) {
                if (action == KeyEvent.ACTION_DOWN) pendingActionKey = -1
                return UNHANDLED
            }
            if (closed) return HANDLED
            val actionKey =
                key == KeyEvent.KEYCODE_BACK ||
                    key == KeyEvent.KEYCODE_DPAD_CENTER ||
                    key == KeyEvent.KEYCODE_ENTER ||
                    key == KeyEvent.KEYCODE_NUMPAD_ENTER
            if (actionKey) {
                if (action == KeyEvent.ACTION_DOWN && repeat == 0) {
                    if (canceled || pendingActionKey != -1) {
                        pendingActionKey = -1
                    } else {
                        pendingActionKey = key
                        pendingDownTime = downTime
                    }
                } else if (action == KeyEvent.ACTION_DOWN &&
                    (canceled || pendingActionKey != key || pendingDownTime != downTime)
                ) {
                    pendingActionKey = -1
                } else if (action == KeyEvent.ACTION_UP) {
                    val commit =
                        pendingActionKey == key && pendingDownTime == downTime && !canceled
                    pendingActionKey = -1
                    if (commit && key == KeyEvent.KEYCODE_BACK) {
                        closed = true
                        return CANCEL
                    }
                    if (commit && !editingTime && canConfirm()) {
                        closed = true
                        return CONFIRM
                    }
                }
            } else if (action == KeyEvent.ACTION_DOWN) {
                pendingActionKey = -1
                if (frozen && !canceled) {
                    when {
                        key == KeyEvent.KEYCODE_DPAD_DOWN -> editingTime = true
                        key == KeyEvent.KEYCODE_DPAD_UP -> editingTime = false
                        editingTime -> adjust(if (key == KeyEvent.KEYCODE_DPAD_LEFT) -10000L else 10000L)
                        repeat == 0 -> intro = key == KeyEvent.KEYCODE_DPAD_LEFT
                    }
                }
            }
            return HANDLED
        }

        companion object {
            const val UNHANDLED: Int = 0
            const val HANDLED: Int = 1
            const val CONFIRM: Int = 2
            const val CANCEL: Int = 3
        }
    }

    @JvmField
    val state: State = State()

    private val status: TextView
    private val choices: TextView
    private val hint: TextView
    private val progress: ProgressBar
    private var scopeNote: String = ""

    init {
        tag = "tv-v17-marker"
        UiCompat.setBackground(this, UiCompat.createFocusSafeColorBackground(Color.TRANSPARENT))
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        isFocusable = true
        isFocusableInTouchMode = true
        val card = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        card.setPadding(a.dpPx(22f), a.dpPx(12f), a.dpPx(22f), a.dpPx(12f))
        card.background =
            TvSurface.rounded(0xe61b2528.toInt(), a.dpPx(25f).toFloat(), 0x33ffffff, a.dpPx(1f))
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.RIGHT or Gravity.BOTTOM)
        lp.setMargins(a.dpPx(32f), 0, a.dpPx(48f), a.dpPx(78f))
        addView(card, lp)
        status = markerText(a, "正在暂停…", 15f, TvTheme.MUTED)
        card.addView(status)
        choices = markerText(a, "片头结束     片尾开始", 20f, TvTheme.TEXT)
        choices.setTypeface(null, Typeface.BOLD)
        val choiceLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        choiceLp.topMargin = a.dpPx(6f)
        card.addView(choices, choiceLp)
        progress = ProgressBar(a.asActivity(), null, android.R.attr.progressBarStyleHorizontal)
        progress.max = 1000
        progress.isFocusable = false
        val progressLp = LinearLayout.LayoutParams(a.dpPx(340f), a.dpPx(8f))
        progressLp.topMargin = a.dpPx(10f)
        card.addView(progress, progressLp)
        hint = markerText(a, "← → 选择    ↓ 调整时间    OK 记录    返回 取消", 12f, TvTheme.MUTED)
        val hintLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        hintLp.topMargin = a.dpPx(8f)
        card.addView(hint, hintLp)
    }

    /** Call once after the host has paused and observed the frozen player position. */
    fun frozen(positionMs: Long, durationMs: Long) {
        if (state.freeze(positionMs, durationMs)) render()
    }

    /** The host routes keys only while this overlay owns input, before global playback handlers. */
    fun handleKey(event: KeyEvent): Boolean {
        val before = state.selectedTimeMs
        val result =
            state.key(
                event.keyCode,
                event.action,
                event.repeatCount,
                event.isCanceled,
                event.downTime,
            )
        if (result == State.UNHANDLED) return false
        if (before != state.selectedTimeMs) listener.preview(state.selectedTimeMs)
        when {
            result == State.CONFIRM ->
                listener.confirm(state.intro, state.selectedTimeMs, state.durationMs)
            result == State.CANCEL -> listener.cancel()
            state.frozen && !state.closed -> render()
        }
        return true
    }

    fun failed(message: String) {
        state.closed = false
        state.pendingActionKey = -1
        render()
        status.text = "$message · 保持暂停，可重试或返回"
    }

    fun scopeLabel(persistent: Boolean) {
        scopeNote = if (persistent) " · 本集本线路，仅存本机" else " · 仅当前会话"
        contentDescription = scopeNote
        render()
    }

    private fun render() {
        val time = PlaybackController.formatTime(minOf(Int.MAX_VALUE.toLong(), state.selectedTimeMs).toInt())
        status.text = "已暂停  $time$scopeNote"
        choices.text =
            (if (state.intro) "● " else "○ ") +
                "片头结束     " +
                (if (!state.intro) "● " else "○ ") +
                "片尾开始"
        val percent =
            if (state.durationMs > 0L) {
                (1000.0 * state.selectedTimeMs / state.durationMs).toInt().coerceIn(0, 1000)
            } else {
                0
            }
        progress.progress = percent
        progress.contentDescription = "标记时间 $time"
        hint.text = when {
            state.editingTime -> "← → 调整 10 秒    ↑ 返回选择    返回 取消"
            state.durationMs <= 0L -> "时长未知，仅记录节点，不能自动跳片尾    ↓ 调整    OK 记录    返回 取消"
            else -> "← → 选择    ↓ 调整时间    OK 记录    返回 取消"
        }
        if (!state.canConfirm() && state.durationMs > 0L) {
            hint.text = "请选择片内时间    ↓ 调整时间    返回 取消"
        }
    }

    private fun markerText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
