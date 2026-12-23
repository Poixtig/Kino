// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Filtering, status formatting, grid sizing, poster card construction, and SAF tree persistence
 * helpers extracted from [TvLocalDriveScreen].
 */
internal object KinoLocalDriveUiSupport {

    @JvmStatic
    fun stylePill(a: MainActivity, btn: Button, focused: Boolean, active: Boolean) {
        val bg = when {
            focused -> TvDesignTokens.FOCUS_FILL_PEARL
            active -> TvDesignTokens.SURFACE_GLASS_HIGH
            else -> TvDesignTokens.SURFACE_GLASS_LOW
        }
        val stroke = when {
            focused -> TvDesignTokens.FOCUS_RIM_WHITE
            active -> TvDesignTokens.STROKE_STRONG
            else -> TvDesignTokens.STROKE_HAIRLINE
        }
        val strokePx = maxOf(1, a.dp(if (focused) 2f else 1f))
        val existing = btn.background as? GradientDrawable
        if (existing != null) {
            existing.setColor(bg)
            existing.setStroke(strokePx, stroke)
        } else {
            btn.background = TvV17Surface.rounded(bg, a.dp(18f).toFloat(), stroke, strokePx)
        }
        btn.setTextColor(
            when {
                focused -> TvDesignTokens.TEXT_ON_FOCUS
                active -> TvDesignTokens.TEXT_PRIMARY
                else -> TvDesignTokens.TEXT_SECONDARY
            }
        )
        val scale = if (focused) (if (a.reduced) 1f else 1.035f) else 1f
        btn.scaleX = scale
        btn.scaleY = scale
        UiCompat.setElevation(btn, 0f)
    }

    @JvmStatic
    fun formatSummaryBadge(
        driveCount: Int,
        allItems: List<LocalMediaLibrary.LocalVideoItem>,
    ): String {
        var movies = 0
        var series = 0
        for (item in allItems) {
            if (item.isSeries) series++ else movies++
        }
        return "$driveCount 个硬盘 · ${allItems.size} 部（电影 $movies / 剧集 $series）"
    }

    @JvmStatic
    fun formatEmptyScanStatus(hasFullPerm: Boolean, driveCount: Int): String =
        when {
            !hasFullPerm -> "未读取到硬盘文件：请先点击「开启存储权限」或「添加目录」授权访问移动硬盘。"
            driveCount == 0 -> "暂未检测到外接移动硬盘 / U 盘。插入后点击「重新扫描」，或点击「添加目录」手动选取。"
            else -> "已检测到 $driveCount 个外接硬盘，但未找到大于 10MB 的常见视频文件。"
        }

    @JvmStatic
    fun filteredItems(
        allItems: List<LocalMediaLibrary.LocalVideoItem>,
        selectedDriveId: String,
        selectedFilter: Int,
        filterMovies: Int,
        filterSeries: Int,
    ): MutableList<LocalMediaLibrary.LocalVideoItem> {
        val list = ArrayList<LocalMediaLibrary.LocalVideoItem>(allItems.size)
        for (item in allItems) {
            if (selectedDriveId.isNotEmpty() && selectedDriveId != item.driveId) continue
            if (selectedFilter == filterMovies && item.isSeries) continue
            if (selectedFilter == filterSeries && !item.isSeries) continue
            list.add(item)
        }
        return list
    }

    @JvmStatic
    fun computePosterGridMetrics(a: MainActivity): IntArray {
        val density = maxOf(1f, a.resources.displayMetrics.density)
        val cols = TvLayoutPolicy.homeColumns(a.windowWidth() / density, 6).coerceIn(4, 7)
        val gap = a.dp(16f)
        val posterW = maxOf(a.dp(120f), (a.windowWidth() - a.dp(96f) - gap * (cols - 1)) / cols)
        val posterH = (posterW * 1.48f).roundToInt()
        return intArrayOf(cols, gap, posterW, posterH)
    }

    @JvmStatic
    fun buildPosterCard(
        a: MainActivity,
        item: LocalMediaLibrary.LocalVideoItem,
        posterH: Int,
        posterViewsById: MutableMap<String, ImageView>,
        badgeViewsById: MutableMap<String, TextView>,
    ): View {
        val card = a.vertical()
        card.tag = "local-card:${item.id}"
        card.isFocusable = true
        card.isFocusableInTouchMode = true
        card.isClickable = true
        card.clipChildren = false
        card.clipToPadding = false
        UiCompat.setDefaultFocusHighlightEnabled(card, false)

        val artFrame = FrameLayout(a)
        val poster = ImageView(a)
        TvV17PosterCard.artwork(a, poster)
        if (item.posterUrl.isNotEmpty()) {
            ImageLoader.poster(a, item.posterUrl, poster, false)
        }
        posterViewsById[item.id] = poster
        artFrame.addView(poster, FrameLayout.LayoutParams(-1, -1))

        val scrim = View(a)
        scrim.background =
            GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xd80e0e11.toInt(), 0x440e0e11, 0x00080b10),
            )
        artFrame.addView(scrim, FrameLayout.LayoutParams(-1, a.dp(56f), Gravity.BOTTOM))

        val ratingBadge =
            a.text(
                if (item.doubanScore > 0.1) String.format(Locale.US, "豆 %.1f", item.doubanScore) else "",
                10.5f,
                0xfffbbf24.toInt(),
            )
        ratingBadge.setTypeface(null, Typeface.BOLD)
        ratingBadge.setPadding(a.dp(6f), a.dp(2f), a.dp(6f), a.dp(2f))
        ratingBadge.background = TvV17Surface.rounded(0xcc16161a.toInt(), a.dp(6f).toFloat(), 0x44fbbf24, 1)
        ratingBadge.visibility = if (item.doubanScore > 0.1) View.VISIBLE else View.GONE
        val ratLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
        ratLp.topMargin = a.dp(7f)
        ratLp.rightMargin = a.dp(7f)
        artFrame.addView(ratingBadge, ratLp)
        badgeViewsById[item.id] = ratingBadge

        val kindBadge = a.text(if (item.isSeries) "剧集" else "电影", 10f, Color.WHITE)
        kindBadge.setTypeface(null, Typeface.BOLD)
        kindBadge.setPadding(a.dp(6f), a.dp(2f), a.dp(6f), a.dp(2f))
        kindBadge.background =
            TvV17Surface.rounded(
                if (item.isSeries) 0xccf5f5f7.toInt() else 0xccf5f5f7.toInt(),
                a.dp(6f).toFloat(),
                0,
                0,
            )
        val kindLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START)
        kindLp.topMargin = a.dp(7f)
        kindLp.leftMargin = a.dp(7f)
        artFrame.addView(kindBadge, kindLp)

        if (item.remarks.isNotEmpty()) {
            val rem = a.text(item.remarks, 11f, 0xe8f5f5f7.toInt())
            rem.setSingleLine(true)
            rem.ellipsize = TextUtils.TruncateAt.END
            rem.setPadding(a.dp(8f), a.dp(3f), a.dp(8f), a.dp(6f))
            artFrame.addView(rem, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }

        card.addView(artFrame, LinearLayout.LayoutParams(-1, posterH))

        val titleTv = a.text(item.title, 13.5f, TvV17Theme.TEXT)
        titleTv.setTypeface(null, Typeface.BOLD)
        titleTv.setSingleLine(true)
        titleTv.ellipsize = TextUtils.TruncateAt.END
        titleTv.setPadding(a.dp(2f), a.dp(8f), a.dp(2f), 0)
        card.addView(titleTv)

        val meta =
            (if (item.year.isNotEmpty()) "${item.year} · " else "") +
                (item.driveLabel.ifEmpty { "移动硬盘" })
        val metaTv = a.text(meta, 11f, 0x99eeeef1.toInt())
        metaTv.setSingleLine(true)
        metaTv.ellipsize = TextUtils.TruncateAt.END
        metaTv.setPadding(a.dp(2f), a.dp(2f), a.dp(2f), 0)
        card.addView(metaTv)

        card.setOnFocusChangeListener { _, focused -> TvV17PosterCard.focus(a, card, titleTv, focused) }
        card.setOnClickListener {
            val site = LocalMediaLibrary.localSite(item.driveLabel)
            val video = item.toCmsVideo()
            a.open(MainActivity.Screen { TvDetailHost.show(a, site, video, video) }, true)
        }
        return card
    }

    @JvmStatic
    fun onTreeSelected(a: MainActivity?, data: Intent?) {
        if (a == null || data == null) return
        val treeUri = data.data ?: return
        try {
            val flags =
                data.flags and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= 19) {
                a.contentResolver.takePersistableUriPermission(
                    treeUri,
                    if (flags == 0) Intent.FLAG_GRANT_READ_URI_PERMISSION else flags,
                )
            }
        } catch (_: Throwable) {
        }
        LocalDriveScanner.addPersistedTreeUri(a, treeUri.toString())
        a.toast("已添加硬盘目录，正在重新扫描…")
        a.open(MainActivity.Screen { TvLocalDriveScreen(a).show() }, false)
    }
}
