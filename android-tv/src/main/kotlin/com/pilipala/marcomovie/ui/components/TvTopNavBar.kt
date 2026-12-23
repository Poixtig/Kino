// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView

/**
 * Brand-text-free floating Liquid Glass top navigation bar (Apple TV+ / Infuse 8 style).
 *
 * Strictly forbids rendering `"Kino"` / `"KINO"` text anywhere in the bar — brand identity is
 * limited to an optional pure-graphic icon slot on the far left, centered capsule navigation items,
 * and a right-aligned tabular-numeral (`tnum`) clock with a subtle status indicator dot.
 */
internal class TvTopNavBar(
    private val host: MainActivity?,
    context: Context,
) : LinearLayout(context) {

    val brandIconView: ImageView
    val navCapsule: LinearLayout
    val statusDot: View
    val clockView: TextClock
    private val navButtons = ArrayList<TextView>()
    private var selectedIndex: Int = 0
    private var onNavSelected: ((Int, String) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        clipToPadding = false
        elevation = 0f
        val padH = TvDesignTokens.dp(context, TvDesignTokens.SAFE_HORIZONTAL_DP.toFloat())
        val padV = TvDesignTokens.dp(context, 16f)
        setPadding(padH, padV, padH, TvDesignTokens.dp(context, 10f))

        // Left pure-graphic icon slot (zero brand text)
        brandIconView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            elevation = 0f
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconSize = TvDesignTokens.dp(context, 28f)
        addView(brandIconView, LayoutParams(iconSize, iconSize))

        val leftSpacer = View(context)
        addView(leftSpacer, LayoutParams(0, 1, 1f))

        // Centered floating obsidian glass capsule holding navigation destinations
        val tier = TvGlassTier.currentTier(host)
        navCapsule = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            elevation = 0f
            background = TvGlassTier.createLiquidCapsule(
                host,
                TvDesignTokens.dp(context, TvDesignTokens.RADIUS_PILL_DP.toFloat()).toFloat(),
                tier,
                elevated = true,
            )
            val ph = TvDesignTokens.dp(context, 6f)
            val pv = TvDesignTokens.dp(context, 4f)
            setPadding(ph, pv, ph, pv)
        }
        addView(navCapsule, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))

        val rightSpacer = View(context)
        addView(rightSpacer, LayoutParams(0, 1, 1f))

        val rightMeta = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = View(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(TvDesignTokens.ACCENT_LIVE_DOT)
            }
            visibility = GONE
        }
        val dotSize = TvDesignTokens.dp(context, 7f)
        rightMeta.addView(
            statusDot,
            LayoutParams(dotSize, dotSize).apply {
                rightMargin = TvDesignTokens.dp(context, 8f)
            },
        )
        clockView = TextClock(context).apply {
            format24Hour = "HH:mm"
            format12Hour = "HH:mm"
            textSize = TvDesignTokens.LABEL_PILL_SP
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(TvDesignTokens.TEXT_SECONDARY)
            includeFontPadding = false
            TvDesignTokens.applyTabularNums(this)
        }
        rightMeta.addView(clockView)
        addView(rightMeta, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
    }

    fun setOnNavSelected(listener: (index: Int, label: String) -> Unit) {
        onNavSelected = listener
    }

    fun setItems(items: List<String>, activeIndex: Int = 0) {
        navCapsule.removeAllViews()
        navButtons.clear()
        selectedIndex = activeIndex.coerceIn(0, maxOf(0, items.size - 1))
        val gap = TvDesignTokens.dp(context, 4f)
        for (i in items.indices) {
            val btn = TvGlassPillButton.create(
                host = host,
                context = context,
                label = items[i],
                variant = TvGlassPillButton.Variant.SUBTLE,
                selected = (i == selectedIndex),
                tagName = "top-nav:$i",
            ) {
                selectIndex(i, notify = true)
            }
            btn.id = View.generateViewId()
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            if (i > 0) lp.leftMargin = gap
            navCapsule.addView(btn, lp)
            navButtons.add(btn)
        }
        for (i in navButtons.indices) {
            if (i > 0) navButtons[i].nextFocusLeftId = navButtons[i - 1].id
            if (i + 1 < navButtons.size) navButtons[i].nextFocusRightId = navButtons[i + 1].id
        }
    }

    fun selectIndex(index: Int, notify: Boolean = false) {
        if (index !in navButtons.indices) return
        val prev = selectedIndex
        selectedIndex = index
        if (prev in navButtons.indices && prev != index) {
            TvGlassPillButton.setSelectedState(host, navButtons[prev], false)
        }
        TvGlassPillButton.setSelectedState(host, navButtons[index], true)
        if (notify) onNavSelected?.invoke(index, navButtons[index].text.toString())
    }

    fun setStatusDotColor(visible: Boolean, color: Int = TvDesignTokens.ACCENT_LIVE_DOT) {
        statusDot.visibility = if (visible) VISIBLE else GONE
        (statusDot.background as? GradientDrawable)?.setColor(color)
    }

    fun setNextDownTargetId(viewId: Int) {
        for (btn in navButtons) btn.nextFocusDownId = viewId
    }
}
