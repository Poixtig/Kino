// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.widget.TextView

/**
 * Standardized 10-foot pill button with Crisp Pearl Invert focus feedback and zero dynamic elevation.
 *
 * Variants:
 * - [Variant.PRIMARY]: Solid pearl white rest fill for the single dominant action (e.g. Play/Resume).
 * - [Variant.SECONDARY]: Obsidian liquid-glass capsule with 1dp hairline border.
 * - [Variant.SUBTLE]: Borderless low-emphasis control that illuminates on D-pad focus.
 * - [Variant.DANGER]: Subtle resting state that shifts to [TvDesignTokens.ACCENT_DANGER] on focus.
 */
internal object TvGlassPillButton {
    enum class Variant { PRIMARY, SECONDARY, SUBTLE, DANGER }

    @JvmStatic
    @JvmOverloads
    fun create(
        host: MainActivity?,
        context: Context,
        label: String,
        variant: Variant = Variant.SECONDARY,
        selected: Boolean = false,
        tagName: String? = null,
        onClick: () -> Unit,
    ): TextView {
        val btn = TextView(context)
        btn.text = label
        btn.textSize = TvDesignTokens.LABEL_PILL_SP
        btn.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        btn.gravity = Gravity.CENTER
        btn.isSingleLine = true
        btn.includeFontPadding = false
        btn.isFocusable = true
        btn.isClickable = true
        btn.elevation = 0f
        if (tagName != null) btn.tag = tagName
        val padH = TvDesignTokens.dp(context, if (variant == Variant.PRIMARY) 26f else 20f)
        val padV = TvDesignTokens.dp(context, 11f)
        btn.setPadding(padH, padV, padH, padV)
        TvDesignTokens.applyTabularNums(btn)

        fun applyVisual(focused: Boolean, isSelected: Boolean) {
            val restBg = when {
                variant == Variant.PRIMARY -> TvDesignTokens.FOCUS_FILL_PEARL
                isSelected -> TvDesignTokens.SELECTED_UNFOCUSED
                variant == Variant.SUBTLE -> Color.TRANSPARENT
                else -> TvDesignTokens.SURFACE_GLASS_LOW
            }
            val activeBg = when (variant) {
                Variant.PRIMARY -> TvDesignTokens.FOCUS_GRADIENT_TOP
                Variant.DANGER -> TvDesignTokens.ACCENT_DANGER
                else -> TvDesignTokens.FOCUS_FILL_PEARL
            }
            val restFg = when {
                variant == Variant.PRIMARY -> TvDesignTokens.TEXT_ON_FOCUS
                isSelected -> TvDesignTokens.TEXT_PRIMARY
                else -> TvDesignTokens.TEXT_SECONDARY
            }
            val activeFg = if (variant == Variant.DANGER) Color.WHITE else TvDesignTokens.TEXT_ON_FOCUS
            val strokeBorder = variant != Variant.PRIMARY && (isSelected || variant == Variant.SECONDARY)
            val radius = TvDesignTokens.RADIUS_PILL_DP
            if (host != null) {
                FocusMotion.style(
                    host,
                    btn,
                    focused,
                    restBg,
                    activeBg,
                    radius,
                    restFg,
                    activeFg,
                    strokeBorder,
                    TvDesignTokens.PILL_FOCUS_SCALE,
                )
            } else {
                val bg = GradientDrawable().apply {
                    cornerRadius = TvDesignTokens.dp(context, radius.toFloat()).toFloat()
                    setColor(if (focused) activeBg else restBg)
                    if (focused || strokeBorder) {
                        val sw = maxOf(1, TvDesignTokens.dp(context, if (focused) 2f else 1f))
                        setStroke(
                            sw,
                            if (focused) TvDesignTokens.FOCUS_RIM_WHITE
                            else if (isSelected) TvDesignTokens.SELECTED_UNFOCUSED_STROKE
                            else TvDesignTokens.STROKE_HAIRLINE,
                        )
                    }
                }
                btn.background = bg
                btn.setTextColor(if (focused) activeFg else restFg)
                val sc = if (focused) TvDesignTokens.PILL_FOCUS_SCALE else 1f
                btn.scaleX = sc
                btn.scaleY = sc
            }
        }

        btn.setTag(R.id.focus_motion, null)
        applyVisual(false, selected)
        btn.setOnFocusChangeListener { _, hasFocus ->
            applyVisual(hasFocus, btn.isSelected)
        }
        btn.isSelected = selected
        btn.setOnClickListener { onClick() }
        btn.setOnKeyListener { v, keyCode, event ->
            if (host != null) FocusMotion.key(host, v, keyCode, event)
            if (event.action == KeyEvent.ACTION_UP &&
                (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                v.performClick()
                true
            } else {
                false
            }
        }
        return btn
    }

    @JvmStatic
    fun setSelectedState(host: MainActivity?, btn: TextView, selected: Boolean) {
        btn.isSelected = selected
        val focused = btn.hasFocus()
        val radius = TvDesignTokens.RADIUS_PILL_DP
        val restBg = if (selected) TvDesignTokens.SELECTED_UNFOCUSED else TvDesignTokens.SURFACE_GLASS_LOW
        val restFg = if (selected) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY
        if (host != null) {
            FocusMotion.style(
                host,
                btn,
                focused,
                restBg,
                TvDesignTokens.FOCUS_FILL_PEARL,
                radius,
                restFg,
                TvDesignTokens.TEXT_ON_FOCUS,
                true,
                TvDesignTokens.PILL_FOCUS_SCALE,
            )
        }
    }
}
