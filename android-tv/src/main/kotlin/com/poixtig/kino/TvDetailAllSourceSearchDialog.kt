// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap

/**
 * Compact, scaled-down Global Search popup dialog launched from every TV detail screen's
 * `⌕ 全源搜索` action button.
 *
 * Runs concurrent multi-source search via [SearchCoordinator] + [TvSearchMatcher] across all
 * enabled searchable sites, streaming live source filter capsules and a grid of landscape result
 * cards directly in a floating TV modal without leaving the detail context.
 */
internal object TvDetailAllSourceSearchDialog {
    internal fun interface OnResultSelected {
        fun onSelected(site: Cms.Site, video: Cms.Video)
    }

    private const val BG_DIALOG: Int = TvDesignTokens.GLASS_PANEL_CINEMA_TOP
    private const val BORDER_DIALOG: Int = TvDesignTokens.STROKE_SPECULAR
    private const val BG_PILL: Int = TvDesignTokens.SURFACE_GLASS_LOW
    private const val BG_PILL_SELECTED: Int = TvDesignTokens.SURFACE_GLASS_HIGH
    private const val BORDER_PILL_SELECTED: Int = TvDesignTokens.STROKE_STRONG
    private const val BG_CARD: Int = TvDesignTokens.SURFACE_GLASS_LOW
    private const val TEXT_PRIMARY: Int = TvDesignTokens.TEXT_PRIMARY
    private const val TEXT_SECONDARY: Int = TvDesignTokens.TEXT_SECONDARY
    private const val TEXT_MUTED: Int = TvDesignTokens.TEXT_TERTIARY
    private const val TEXT_ON_LIGHT: Int = TvDesignTokens.TEXT_ON_FOCUS

    @JvmStatic
    fun cleanPopupSearchQuery(rawTitle: String?): String {
        return KinoDetailAllSourceSearchSupport.cleanPopupSearchQuery(rawTitle)
    }

    @JvmStatic
    fun computePopupColumns(dialogWidthDp: Float, fontScale: Float): Int {
        return KinoDetailAllSourceSearchSupport.computePopupColumns(dialogWidthDp, fontScale)
    }

    @JvmStatic
    fun computeDialogBoundsPx(screenW: Int, screenH: Int): IntArray {
        return KinoDetailAllSourceSearchSupport.computeDialogBoundsPx(screenW, screenH)
    }

    internal class ResultCardSize(
        gridWidth: Int,
        columns: Int,
        density: Float,
        fontScale: Float,
    ) {
        @JvmField val inset: Int = Math.max(1, Math.round(5f * density))
        @JvmField val gap: Int = Math.max(2, Math.round(7f * density))
        @JvmField val width: Int = Math.max(1, gridWidth / Math.max(1, columns) - gap)
        @JvmField val height: Int
        @JvmField val focusScale: Float
        @JvmField val posterWidth: Int
        @JvmField val posterHeight: Int

        init {
            // At large text sizes reserve room for two title lines, a release line and a source.
            val textHeight = Math.round((58f * Math.max(1f, fontScale) + 4f) * density)
            height = Math.max(Math.round(width / 1.98f), textHeight + inset * 2)
            // Even while two focus animations overlap, keep at least 3dp between their edges.
            focusScale = 1f + Math.min(0.025f, 4f * density / Math.max(width, height))
            val textSpace = Math.round(7f * density) + Math.ceil((52f * fontScale * density).toDouble()).toInt()
            posterWidth =
                Math.max(
                    1,
                    Math.min(
                        width - inset * 2 - textSpace,
                        Math.min(
                            Math.round((height - inset * 2) * 2f / 3f),
                            Math.round(width * 0.34f),
                        ),
                    ),
                )
            posterHeight = Math.min(height - inset * 2, Math.round(posterWidth * 1.5f))
        }
    }

    @JvmStatic
    fun resultSourceLabel(site: Cms.Site?): String {
        return KinoDetailAllSourceSearchSupport.resultSourceLabel(site)
    }

    @JvmStatic
    fun resultMeta(video: Cms.Video?): String {
        if (video == null) return ""
        return KinoDetailAllSourceSearchSupport.resultMeta(video)
    }

    @JvmStatic
    fun formatPopupStatus(
        finished: Int,
        total: Int,
        matchedSources: Int,
        totalHits: Int,
    ): String {
        return KinoDetailAllSourceSearchSupport.formatPopupStatus(
            finished,
            total,
            matchedSources,
            totalHits,
        )
    }

    @JvmStatic
    fun show(
        a: com.poixtig.kino.core.KinoLibraryHost?,
        rawTitle: String?,
        callback: OnResultSelected?,
    ): Dialog? {
        if (a == null || a.asActivity().isFinishing) return null
        val query = cleanPopupSearchQuery(rawTitle)
        if (query.isEmpty()) {
            a.showToast("缺少片名，无法发起全源搜索")
            return null
        }
        return com.poixtig.kino.compose.KinoComposeAllSourceSearchModal.show(
            a,
            query,
            callback,
        )
    }
}
