// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.widget.Button
import kotlin.math.abs
import kotlin.math.max
import com.poixtig.kino.core.KinoAppHost

/**
 * Favorite toggle binding and monochrome liquid-glass pill button styling helpers extracted from
 * [DetailScreen].
 */
internal object KinoDetailGlassButtonSupport {

    @JvmStatic
    fun toggleFavorite(a: KinoAppHost, site: Cms.Site, video: Cms.Video): Boolean {
        a.hostPrefs
            .edit()
            .putString(
                Prefs.FAVORITES,
                Favorites.toggle(a.hostPrefs.getString(Prefs.FAVORITES, "[]"), site.key, video),
            )
            .apply()
        val selected =
            Favorites.contains(a.hostPrefs.getString(Prefs.FAVORITES, "[]"), site.key, video.id)
        CloudSyncDialog.onFavoriteToggled(a, site.key, video.id, selected)
        return selected
    }

    @JvmStatic
    fun bindFavoriteAction(a: KinoAppHost, s: Cms.Site, v: Cms.Video, favorite: Button) {
        val isFav = Favorites.contains(a.hostPrefs.getString(Prefs.FAVORITES, "[]"), s.key, v.id)
        favorite.text = if (isFav) "♥ 已收藏" else "♡ 加入收藏"
        styleGlassButton(a, favorite, favorite.hasFocus(), isFav)
        favorite.setOnClickListener {
            val nowFav = toggleFavorite(a, s, v)
            favorite.text = if (nowFav) "♥ 已收藏" else "♡ 加入收藏"
            styleGlassButton(a, favorite, favorite.hasFocus(), nowFav)
        }
        favorite.setOnFocusChangeListener { _, focus ->
            val nowFav =
                Favorites.contains(a.hostPrefs.getString(Prefs.FAVORITES, "[]"), s.key, v.id)
            styleGlassButton(a, favorite, focus, nowFav)
        }
    }

    @JvmStatic
    fun glassNavButton(
        a: KinoAppHost,
        label: String,
        tag: String?,
        activeAccent: Boolean,
        action: Runnable,
    ): Button {
        val b = a.makeHostButton(label, tag, action)
        b.isSingleLine = true
        b.ellipsize = TextUtils.TruncateAt.END
        b.minWidth = 0
        b.minimumWidth = 0
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        val minH = a.dpPx(36f)
        b.minHeight = minH
        b.minimumHeight = minH
        val padH = a.dpPx(16f)
        val padV = a.dpPx(6f)
        b.setPadding(padH, padV, padH, padV)
        b.clipToOutline = false
        b.outlineProvider = null
        styleGlassButton(a, b, false, activeAccent)
        b.setOnFocusChangeListener { _, focus -> styleGlassButton(a, b, focus, activeAccent) }
        b.addOnLayoutChangeListener { _, _, t, _, bot, _, _, _, _ ->
            val h = bot - t
            val bg = b.background
            if (h > 0 && bg is GradientDrawable) {
                bg.cornerRadius = h / 2f
            }
        }
        return b
    }

    @JvmStatic
    fun reuseOrCreatePillDrawable(b: View, cornerRadius: Float): GradientDrawable {
        val existing = b.background
        if (existing is GradientDrawable) {
            existing.cornerRadius = cornerRadius
            return existing
        }
        FocusMotion.unclipAncestors(b)
        val gd = GradientDrawable()
        gd.shape = GradientDrawable.RECTANGLE
        gd.cornerRadius = cornerRadius
        b.background = gd
        return gd
    }

    @JvmStatic
    fun applyButtonFocusScale(a: KinoAppHost, b: View, targetScale: Float, durationMs: Int) {
        val instant =
            a.isReducedMotion ||
                durationMs <= 0 ||
                FocusMotion.isRapidKeyRepeatActive() ||
                TvGlassTier.isWeakTvGpu()
        if (instant) {
            b.animate().cancel()
            if (abs(b.scaleX - targetScale) > 0.001f) b.scaleX = targetScale
            if (abs(b.scaleY - targetScale) > 0.001f) b.scaleY = targetScale
        } else {
            b.animate().scaleX(targetScale).scaleY(targetScale).setDuration(durationMs.toLong()).start()
        }
    }

    @JvmStatic
    fun styleGlassButton(a: KinoAppHost, b: Button, focused: Boolean, activeAccent: Boolean) {
        val hadBg = b.background is GradientDrawable
        val pl = if (b.paddingLeft > 0) b.paddingLeft else a.dpPx(16f)
        val pt = if (b.paddingTop > 0) b.paddingTop else a.dpPx(6f)
        val pr = if (b.paddingRight > 0) b.paddingRight else a.dpPx(16f)
        val pb = if (b.paddingBottom > 0) b.paddingBottom else a.dpPx(6f)
        val h = if (b.height > 0) b.height else b.minimumHeight
        val d = reuseOrCreatePillDrawable(b, if (h > 0) h / 2f else a.dpPx(19f).toFloat())
        if (focused) {
            d.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            d.setStroke(max(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            b.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            val scale = if (a.isReducedMotion) 1f else TvDesignTokens.PILL_FOCUS_SCALE
            applyButtonFocusScale(a, b, scale, 130)
            if (Build.VERSION.SDK_INT >= 21) {
                b.elevation = 0f
            }
        } else {
            d.setColor(if (activeAccent) TvDesignTokens.SELECTED_UNFOCUSED else TvDesignTokens.SURFACE_GLASS_LOW)
            d.setStroke(
                max(1, a.dpPx(1f)),
                if (activeAccent) TvDesignTokens.SELECTED_UNFOCUSED_STROKE else TvDesignTokens.STROKE_HAIRLINE,
            )
            b.setTextColor(if (activeAccent) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY)
            applyButtonFocusScale(a, b, 1f, 130)
            if (Build.VERSION.SDK_INT >= 21) {
                b.elevation = 0f
            }
        }
        if (!hadBg) {
            b.setPadding(pl, pt, pr, pb)
        }
    }
}
