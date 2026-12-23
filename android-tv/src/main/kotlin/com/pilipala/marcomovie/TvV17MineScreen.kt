// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Rect
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max
import kotlin.math.min

/** Pure Apple tvOS-style Favorites ("收藏") screen replacing the legacy "我的" hub. */
internal class TvV17MineScreen(private val a: MainActivity) {

    fun show() {
        a.renderPage("", "")
        val body = a.body ?: return
        body.setPadding(a.dp(48f), a.dp(22f), a.dp(48f), a.dp(40f))

        val rawFav = a.prefs?.getString(Prefs.FAVORITES, "[]") ?: "[]"
        val favorites = Favorites.read(rawFav)
        renderHeader(body, favorites.size)
        a.gap(body, 18)

        if (favorites.isEmpty()) {
            val empty = a.text(
                "还没有收藏的影片 · 在影片详情页点击「收藏」即可添加到这里",
                15f,
                TvV17Theme.MUTED,
            )
            empty.gravity = Gravity.CENTER
            empty.setPadding(a.dp(28f), a.dp(48f), a.dp(28f), a.dp(48f))
            empty.background = TvV17Surface.rounded(
                TvDesignTokens.SURFACE_GLASS_MID,
                a.dp(16f).toFloat(),
                TvDesignTokens.STROKE_HAIRLINE,
                max(1, a.dp(1f)),
            )
            body.addView(empty, LinearLayout.LayoutParams(-1, -2))
            return
        }

        val cols = max(4, min(6, a.windowWidth() / max(1, a.dp(176f))))
        val gapPx = a.dp(16f)
        val rv = RecyclerView(a)
        rv.tag = "favorites-grid"
        rv.isFocusable = false
        rv.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        rv.preserveFocusAfterLayout = true
        rv.itemAnimator = null
        rv.isNestedScrollingEnabled = false
        rv.clipChildren = false
        rv.clipToPadding = false
        rv.setPadding(a.dp(6f), a.dp(6f), a.dp(6f), a.dp(16f))
        rv.layoutManager = GridLayoutManager(a, cols)
        rv.addItemDecoration(
            object : RecyclerView.ItemDecoration() {
                override fun getItemOffsets(
                    outRect: Rect,
                    view: View,
                    parent: RecyclerView,
                    state: RecyclerView.State,
                ) {
                    outRect.left = gapPx / 2
                    outRect.right = gapPx / 2
                    outRect.bottom = gapPx
                }
            },
        )
        rv.adapter = FavoritesGridAdapter(favorites, FavoritesScreen(a))
        body.addView(rv, LinearLayout.LayoutParams(-1, -2))
    }

    private fun renderHeader(body: LinearLayout, favCount: Int) {
        val header = a.row()
        header.tag = "favorites-header"
        header.gravity = Gravity.CENTER_VERTICAL

        val heading = a.text("收藏", 28f, TvV17Theme.TEXT)
        heading.setTypeface(null, Typeface.BOLD)
        header.addView(heading, LinearLayout.LayoutParams(-2, -2))

        val countPill = a.text("$favCount 部", 12.5f, TvDesignTokens.TEXT_SECONDARY)
        countPill.setTypeface(null, Typeface.BOLD)
        countPill.fontFeatureSettings = "tnum"
        countPill.setPadding(a.dp(12f), a.dp(4f), a.dp(12f), a.dp(4f))
        countPill.background = TvV17Surface.rounded(
            TvDesignTokens.SURFACE_GLASS_LOW,
            a.dp(999f).toFloat(),
            TvDesignTokens.STROKE_HAIRLINE,
            max(1, a.dp(1f)),
        )
        val pillLp = LinearLayout.LayoutParams(-2, -2)
        pillLp.leftMargin = a.dp(14f)
        header.addView(countPill, pillLp)

        header.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))

        val clock = TvPageSurface.clock(a)
        header.addView(clock, LinearLayout.LayoutParams(-2, -2))
        body.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private class FavoriteHolder(
        val card: LinearLayout,
        val art: ImageView,
        val name: TextView,
    ) : RecyclerView.ViewHolder(card)

    private inner class FavoritesGridAdapter(
        private val items: List<Favorites.Entry>,
        private val handler: FavoritesScreen,
    ) : RecyclerView.Adapter<FavoriteHolder>() {

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FavoriteHolder {
            val card = a.vertical()
            card.isFocusable = true
            card.isFocusableInTouchMode = true
            card.isClickable = true
            card.clipChildren = false
            card.clipToPadding = false
            UiCompat.setDefaultFocusHighlightEnabled(card, false)
            card.setPadding(a.dp(5f), a.dp(5f), a.dp(5f), a.dp(8f))
            card.layoutParams = RecyclerView.LayoutParams(-1, -2)

            val art = ImageView(a)
            TvV17PosterCard.artwork(a, art)
            card.addView(art, LinearLayout.LayoutParams(-1, a.dp(212f)))

            val name = a.text("", 14.5f, TvV17Theme.TEXT)
            name.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            name.setSingleLine(true)
            name.ellipsize = TextUtils.TruncateAt.END
            name.setPadding(a.dp(3f), a.dp(7f), a.dp(3f), 0)
            card.addView(name)

            a.pressFeedback(card)
            TvV17PosterCard.focus(a, card, name, false, 12)
            card.setOnFocusChangeListener { _, focused ->
                TvV17PosterCard.focus(a, card, name, focused, 12)
            }
            return FavoriteHolder(card, art, name)
        }

        override fun onBindViewHolder(h: FavoriteHolder, position: Int) {
            val entry = items[position]
            h.card.tag = "mine-favorite:${entry.key()}"
            h.art.setImageDrawable(null)
            a.poster(entry.poster, h.art)
            h.name.text = entry.title
            TvV17PosterCard.focus(a, h.card, h.name, h.card.hasFocus(), 12)

            h.card.setOnClickListener { handler.open(entry) }
            h.card.setOnLongClickListener {
                handler.manage(entry)
                true
            }
            TvMenuAction.bind(h.card) { handler.manage(entry) }
        }
    }
}
