// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Standardized Apple TV Settings row (`54dp` height): left primary title + optional subtitle,
 * right tabular-numeral (`tnum`) current value + `›` disclosure chevron.
 */
internal object TvSettingRow {

    @JvmStatic
    @JvmOverloads
    fun create(
        host: MainActivity?,
        context: Context,
        title: String,
        subtitle: String? = null,
        valueText: String? = null,
        showChevron: Boolean = true,
        onClick: () -> Unit,
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            elevation = 0f
            minimumHeight = TvDesignTokens.dp(context, TvDesignTokens.SETTING_ROW_HEIGHT_DP.toFloat())
            val ph = TvDesignTokens.dp(context, TvDesignTokens.SPACE_MD_DP.toFloat())
            val pv = TvDesignTokens.dp(context, 10f)
            setPadding(ph, pv, ph, pv)
        }

        val leftCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val titleView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.BODY_PRIMARY_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        leftCol.addView(titleView)

        val subView = if (!subtitle.isNullOrBlank()) {
            TextView(context).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
            }.also {
                leftCol.addView(
                    it,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = TvDesignTokens.dp(context, 2f) },
                )
            }
        } else null

        row.addView(leftCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val valueView = if (!valueText.isNullOrBlank()) {
            TextView(context).apply {
                text = valueText
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.LABEL_PILL_SP)
                setTextColor(TvDesignTokens.TEXT_SECONDARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                TvDesignTokens.applyTabularNums(this)
            }.also {
                row.addView(
                    it,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { leftMargin = TvDesignTokens.dp(context, 12f) },
                )
            }
        } else null

        val chevronView = if (showChevron) {
            TextView(context).apply {
                text = "›"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                includeFontPadding = false
            }.also {
                row.addView(
                    it,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { leftMargin = TvDesignTokens.dp(context, 8f) },
                )
            }
        } else null

        fun applyVisual(focused: Boolean) {
            if (host != null) {
                FocusMotion.style(
                    host,
                    row,
                    focused,
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    TvDesignTokens.FOCUS_FILL_PEARL,
                    TvDesignTokens.RADIUS_CARD_DP,
                    TvDesignTokens.TEXT_PRIMARY,
                    TvDesignTokens.TEXT_ON_FOCUS,
                    true,
                    TvDesignTokens.ROW_FOCUS_SCALE,
                )
            } else {
                row.setBackgroundColor(if (focused) TvDesignTokens.FOCUS_FILL_PEARL else Color.TRANSPARENT)
            }
            val fg = if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY
            val subFg = if (focused) 0xA8090B0F.toInt() else TvDesignTokens.TEXT_TERTIARY
            val valFg = if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_SECONDARY
            titleView.setTextColor(fg)
            subView?.setTextColor(subFg)
            valueView?.setTextColor(valFg)
            chevronView?.setTextColor(subFg)
        }

        applyVisual(false)
        row.setOnFocusChangeListener { _, hasFocus ->
            applyVisual(hasFocus)
        }
        row.setOnClickListener { onClick() }
        row.setOnKeyListener { v, keyCode, event ->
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
        return row
    }
}
