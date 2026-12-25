// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.Layout
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoAppHost

/**
 * TV action/command button factories and system IME open/suspend lifecycle helpers
 * extracted from [GlobalSearchScreen].
 */
internal object KinoSearchControlsAndImeHelper {

    private fun createBaseTvButton(
        a: KinoAppHost,
        label: String?,
        tag: String?,
        bold: Boolean,
        minWidthPx: Int,
        padHPx: Int,
        cornerDp: Int,
        restFill: Int
    ): Pair<Button, GradientDrawable> {
        val b = Button(a.asActivity())
        b.text = label
        b.tag = tag
        b.contentDescription = label
        b.isAllCaps = false
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
        b.outlineProvider = null
        b.isSingleLine = true
        b.minWidth = minWidthPx
        b.minimumWidth = minWidthPx
        b.minHeight = 0
        b.minimumHeight = 0
        b.textSize = 14f
        b.setTypeface(null, if (bold) Typeface.BOLD else Typeface.NORMAL)
        b.setPadding(padHPx, 0, padHPx, 0)
        val bg = GradientDrawable()
        bg.cornerRadius = a.dpPx(cornerDp.toFloat()).toFloat()
        bg.setColor(restFill)
        b.background = bg
        b.setTextColor(GlobalSearchScreen.TEXT_PRIMARY)
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.isClickable = true
        return b to bg
    }

    @JvmStatic
    fun makeTvActionPill(
        s: GlobalSearchScreen,
        label: String?,
        tag: String?,
        primary: Boolean,
        action: Runnable?
    ): Button {
        val a = s.a
        val restFill = if (primary) GlobalSearchScreen.BG_FILTER_SELECTED else GlobalSearchScreen.BG_FILTER
        val (b, bg) = createBaseTvButton(
            a = a,
            label = label,
            tag = tag,
            bold = true,
            minWidthPx = a.dp(92f),
            padHPx = a.dp(16f),
            cornerDp = 10,
            restFill = restFill
        )
        b.setOnClickListener {
            if (s.current()) action?.run()
        }
        val pillSpring = FocusMotion.bindCustomSpring(a, b, 1.04f) { p ->
            bg.setColor(FocusMotion.lerpColor(restFill, TvTheme.FOCUS, p))
            b.setTextColor(
                FocusMotion.lerpColor(
                    GlobalSearchScreen.TEXT_PRIMARY,
                    GlobalSearchScreen.TEXT_ON_LIGHT,
                    p
                )
            )
        }
        b.setOnFocusChangeListener { _, focused -> pillSpring.setFocused(focused) }
        b.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && event.action == KeyEvent.ACTION_DOWN) {
                if (b === s.retryAllBtn || b === s.retrySource || b === s.moreResults) {
                    return@setOnKeyListener s.restoreLeftFocus()
                }
            }
            if (keyCode == KeyEvent.KEYCODE_DPAD_UP && event.action == KeyEvent.ACTION_DOWN) {
                if (b === s.moreResults &&
                    s.tvResultRecycler != null &&
                    s.tvResultRecycler!!.visibility == View.VISIBLE &&
                    s.tvResultAdapter != null &&
                    s.tvResultAdapter!!.itemCount > 0
                ) {
                    s.focusCardAt(s.tvResultAdapter!!.itemCount - 1)
                    return@setOnKeyListener true
                }
                if (b === s.retryAllBtn || b === s.retrySource) {
                    return@setOnKeyListener s.focusActiveFilterPill()
                }
            }
            false
        }
        return b
    }

    @JvmStatic
    fun addTvCommandButton(
        s: GlobalSearchScreen,
        row: LinearLayout,
        label: String?,
        tag: String?,
        accent: Boolean,
        fixedW: Int,
        heightPx: Int,
        action: Runnable?
    ) {
        val a = s.a
        val restFill = if (accent) GlobalSearchScreen.BG_FILTER_SELECTED else GlobalSearchScreen.BG_KEY
        val (b, bg) = createBaseTvButton(
            a = a,
            label = label,
            tag = tag,
            bold = accent,
            minWidthPx = 0,
            padHPx = a.dp(2f),
            cornerDp = 8,
            restFill = restFill
        )
        if (Build.VERSION.SDK_INT >= 23) {
            b.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
            b.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
        }
        b.setOnClickListener {
            if (!s.current()) return@setOnClickListener
            if ("search-clear" == tag) s.imeDraft.clear()
            if (s.imeDraft.composing()) {
                a.toast("输入法文字尚未确认，请双击输入框继续或取消")
                return@setOnClickListener
            }
            action?.run()
        }
        val cmdSpring = FocusMotion.bindCustomSpring(a, b, 1.042f) { p ->
            bg.setColor(FocusMotion.lerpColor(restFill, TvTheme.FOCUS, p))
            b.setTextColor(
                FocusMotion.lerpColor(
                    GlobalSearchScreen.TEXT_PRIMARY,
                    GlobalSearchScreen.TEXT_ON_LIGHT,
                    p
                )
            )
        }
        b.setOnFocusChangeListener { _, focus ->
            if (focus && tag != null) s.lastLeftFocusTag = tag
            cmdSpring.setFocused(focus)
        }
        b.setOnKeyListener { _, keyCode, event ->
            if (accent &&
                keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                event.action == KeyEvent.ACTION_DOWN
            ) {
                return@setOnKeyListener s.focusRightFromLeft()
            }
            s.physicalKey(keyCode, event)
        }
        val halfGapPx = if (s.tvLeftMetrics != null) {
            maxOf(1, a.dp(s.tvLeftMetrics!!.cmdGapHDp / 2f))
        } else {
            a.dp(3f)
        }
        val lp = if (fixedW > 0) {
            LinearLayout.LayoutParams(fixedW, heightPx)
        } else {
            LinearLayout.LayoutParams(0, heightPx, 1f)
        }
        lp.setMargins(halfGapPx, 0, halfGapPx, 0)
        row.addView(b, lp)
    }

    @JvmStatic
    fun openSystemIme(s: GlobalSearchScreen) {
        val input = s.input ?: return
        val keyboard = s.keyboard ?: return
        if (!s.current()) return
        val a = s.a
        s.imeActive = true
        s.imeDraft.open(keyboard)
        s.syncingInput = true
        try {
            val currentText = s.imeDraft.text ?: ""
            val existingText = input.text
            if (currentText != (existingText?.toString() ?: "")) {
                input.setText(currentText)
            }
            val actualLen = input.text?.length ?: 0
            try {
                input.setSelection(
                    GlobalSearchScreen.safeSelectionIndex(s.imeDraft.selection, actualLen)
                )
            } catch (_: Exception) {
            }
            if (s.imeDraft.composing() && s.imeDraft.start >= 0 && s.imeDraft.end <= actualLen) {
                try {
                    val connection = input.onCreateInputConnection(EditorInfo())
                    connection?.setComposingRegion(s.imeDraft.start, s.imeDraft.end)
                } catch (_: Exception) {
                }
            }
        } finally {
            s.syncingInput = false
        }
        input.showSoftInputOnFocus = true
        input.isCursorVisible = true
        input.requestFocus()
        try {
            a.window?.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
            )
        } catch (_: Exception) {
        }
        try {
            val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            if (imm != null && !imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)) {
                imm.showSoftInput(input, InputMethodManager.SHOW_FORCED)
            }
        } catch (_: Throwable) {
        }
        s.composition?.text = "已调出电视输入法 · 可直接输入中文或拼音"
        s.syncTvPinyinBarVisibility()
    }

    @JvmStatic
    fun suspendForIme(s: GlobalSearchScreen) {
        s.cancelSuggestions()
        val pending = s.pendingSearch
        if (pending != null) {
            s.a.ui?.removeCallbacks(pending)
            s.pendingSearch = null
        }
        s.searchSerial++
        s.cancelWork()
        s.edited = ""
        s.status?.text = "输入法正在组词，确认后搜索"
        s.resultBody?.visibility = View.INVISIBLE
    }
}
