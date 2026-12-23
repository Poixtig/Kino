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
 * Standardized Apple TV+ centered obsidian modal sheet builder (`26dp` radius, `1dp` specular rim,
 * `50dp` high-contrast selectable list rows with Crisp Pearl Invert focus).
 */
internal object TvModalSheet {

    @JvmStatic
    fun createContainer(
        host: MainActivity?,
        context: Context,
        title: String,
        subtitle: String? = null,
    ): LinearLayout {
        val tier = TvGlassTier.currentTier(host)
        val radiusPx = TvDesignTokens.dp(context, TvDesignTokens.RADIUS_MODAL_DP.toFloat()).toFloat()
        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 0f
            background = TvGlassTier.createLiquidPanel(host, radiusPx, tier)
            val pad = TvDesignTokens.dp(context, TvDesignTokens.SPACE_XL_DP.toFloat())
            setPadding(pad, pad, pad, pad)
        }
        val titleView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.TITLE_SECTION_SP)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(TvDesignTokens.TEXT_PRIMARY)
            includeFontPadding = false
        }
        sheet.addView(titleView)
        if (!subtitle.isNullOrBlank()) {
            val subView = TextView(context).apply {
                text = subtitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                includeFontPadding = false
            }
            sheet.addView(
                subView,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = TvDesignTokens.dp(context, 4f) },
            )
        }
        return sheet
    }

    @JvmStatic
    @JvmOverloads
    fun createRow(
        host: MainActivity?,
        context: Context,
        title: String,
        detail: String? = null,
        trailing: String? = null,
        selected: Boolean = false,
        destructive: Boolean = false,
        onClick: () -> Unit,
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            isClickable = true
            elevation = 0f
            minimumHeight = TvDesignTokens.dp(context, TvDesignTokens.MODAL_ROW_HEIGHT_DP.toFloat())
            val ph = TvDesignTokens.dp(context, TvDesignTokens.SPACE_MD_DP.toFloat())
            val pv = TvDesignTokens.dp(context, 10f)
            setPadding(ph, pv, ph, pv)
        }
        val textCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        val titleView = TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.BODY_PRIMARY_SP)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (selected) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
        }
        textCol.addView(titleView)

        val detailView = if (!detail.isNullOrBlank()) {
            TextView(context).apply {
                text = detail
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                TvDesignTokens.applyTabularNums(this)
            }.also {
                textCol.addView(
                    it,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = TvDesignTokens.dp(context, 2f) },
                )
            }
        } else null

        row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        val trailingView = if (!trailing.isNullOrBlank()) {
            TextView(context).apply {
                text = trailing
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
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

        fun applyVisual(focused: Boolean) {
            val restBg = if (selected) TvDesignTokens.SELECTED_UNFOCUSED else Color.TRANSPARENT
            val activeBg = if (destructive) TvDesignTokens.ACCENT_DANGER else TvDesignTokens.FOCUS_FILL_PEARL
            val activeFg = if (destructive) Color.WHITE else TvDesignTokens.TEXT_ON_FOCUS
            val restFg = if (selected) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY
            if (host != null) {
                FocusMotion.style(
                    host,
                    row,
                    focused,
                    restBg,
                    activeBg,
                    TvDesignTokens.RADIUS_CARD_DP,
                    restFg,
                    activeFg,
                    selected && !focused,
                    TvDesignTokens.ROW_FOCUS_SCALE,
                )
            }
            titleView.setTextColor(if (focused) activeFg else restFg)
            detailView?.setTextColor(
                if (focused) (if (destructive) 0xD9FFFFFF.toInt() else 0xA8090B0F.toInt())
                else TvDesignTokens.TEXT_TERTIARY,
            )
            trailingView?.setTextColor(
                if (focused) activeFg else TvDesignTokens.TEXT_TERTIARY,
            )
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
