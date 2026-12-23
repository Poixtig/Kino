// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Two-column labeled metadata list (inspired by Wholphin #1563 & Moonfin TV) for detail screens
 * so Director, Cast, Genres, Runtime, and Media Specs stay cleanly aligned at 10-foot distance
 * without competing for inline width.
 */
internal object TvMetadataTable {

    @JvmStatic
    fun create(context: Context, entries: List<Pair<String, String>>, labelWidthDp: Float = 96f): LinearLayout {
        val table = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            elevation = 0f
        }
        val labelW = TvDesignTokens.dp(context, labelWidthDp)
        val rowGap = TvDesignTokens.dp(context, 6f)
        for ((label, rawValue) in entries) {
            val value = rawValue.trim()
            if (label.isBlank() || value.isEmpty()) continue
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
            }
            val labelView = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.CAPTION_META_SP)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(TvDesignTokens.TEXT_TERTIARY)
                includeFontPadding = false
            }
            val valView = TextView(context).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TvDesignTokens.BODY_PRIMARY_SP)
                setTextColor(TvDesignTokens.TEXT_SECONDARY)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                includeFontPadding = false
                TvDesignTokens.applyTabularNums(this)
            }
            row.addView(labelView, LinearLayout.LayoutParams(labelW, LinearLayout.LayoutParams.WRAP_CONTENT))
            row.addView(
                valView,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    leftMargin = TvDesignTokens.dp(context, 12f)
                },
            )
            table.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { if (table.childCount > 0) topMargin = rowGap },
            )
        }
        return table
    }
}
