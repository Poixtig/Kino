// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Horizontal scrollable capsule filter rail with explicit active-tab tracking and D-pad focus
 * memory so moving up/down between filters and poster grids never drops focus.
 */
internal class TvFilterRail(
    private val host: MainActivity?,
    context: Context,
) : HorizontalScrollView(context) {
    private val row = LinearLayout(context)
    private val buttons = ArrayList<TextView>()
    private var selectedIndex: Int = 0
    private var lastFocusedIndex: Int = 0
    private var targetDownId: Int = View.NO_ID
    private var onSelectListener: ((Int, String) -> Unit)? = null

    init {
        isHorizontalScrollBarEnabled = false
        clipToPadding = false
        clipChildren = false
        overScrollMode = OVER_SCROLL_NEVER
        elevation = 0f
        val padH = TvDesignTokens.dp(context, TvDesignTokens.SAFE_HORIZONTAL_DP.toFloat())
        val padV = TvDesignTokens.dp(context, 6f)
        setPadding(padH, padV, padH, padV)

        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.clipChildren = false
        row.clipToPadding = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setOnFilterSelected(listener: (index: Int, label: String) -> Unit) {
        onSelectListener = listener
    }

    fun setNextDownTargetId(viewId: Int) {
        targetDownId = viewId
        for (btn in buttons) {
            btn.nextFocusDownId = viewId
        }
    }

    fun setItems(items: List<String>, activeIdx: Int = 0) {
        row.removeAllViews()
        buttons.clear()
        selectedIndex = activeIdx.coerceIn(0, maxOf(0, items.size - 1))
        lastFocusedIndex = selectedIndex
        val gap = TvDesignTokens.dp(context, TvDesignTokens.SPACE_SM_DP.toFloat())
        for (i in items.indices) {
            val label = items[i]
            val btn = TvGlassPillButton.create(
                host = host,
                context = context,
                label = label,
                variant = TvGlassPillButton.Variant.SECONDARY,
                selected = (i == selectedIndex),
                tagName = "filter-pill:$i",
            ) {
                selectIndex(i, notify = true)
            }
            btn.id = View.generateViewId()
            if (targetDownId != View.NO_ID) btn.nextFocusDownId = targetDownId
            val origFocus = btn.onFocusChangeListener
            btn.setOnFocusChangeListener { v, hasFocus ->
                origFocus?.onFocusChange(v, hasFocus)
                if (hasFocus) {
                    lastFocusedIndex = i
                    TvGlassPillButton.setSelectedState(host, btn, i == selectedIndex)
                }
            }
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            if (i > 0) lp.leftMargin = gap
            row.addView(btn, lp)
            buttons.add(btn)
        }
        // Explicitly link horizontal focus chain for predictable single-axis D-pad traversal.
        for (i in buttons.indices) {
            if (i > 0) buttons[i].nextFocusLeftId = buttons[i - 1].id
            if (i + 1 < buttons.size) buttons[i].nextFocusRightId = buttons[i + 1].id
        }
    }

    fun selectIndex(index: Int, notify: Boolean = false) {
        if (index !in buttons.indices) return
        val prev = selectedIndex
        selectedIndex = index
        if (prev in buttons.indices && prev != index) {
            TvGlassPillButton.setSelectedState(host, buttons[prev], false)
        }
        TvGlassPillButton.setSelectedState(host, buttons[index], true)
        if (notify) onSelectListener?.invoke(index, buttons[index].text.toString())
    }

    fun requestRememberedFocus(): Boolean {
        val target = buttons.getOrNull(lastFocusedIndex) ?: buttons.getOrNull(selectedIndex) ?: return false
        return target.requestFocus()
    }
}
