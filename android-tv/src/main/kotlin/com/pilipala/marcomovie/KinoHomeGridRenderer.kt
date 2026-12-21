// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * Extracted from [HomeScreen] (Phase Z):
 * Home grid batch rendering, poster memory trimming/restoration, pending focus resolution,
 * pagination button state, and poster card construction with null-safe casts and bounds guards.
 */
internal object KinoHomeGridRenderer {

    @JvmStatic
    fun clean(videos: MutableList<Cms.Video>?) {
        if (videos == null || videos.isEmpty()) return
        val ids = HashSet<String>(videos.size)
        val it = videos.iterator()
        while (it.hasNext()) {
            val v = it.next()
            val id = v?.id?.trim()
            if (id.isNullOrEmpty() || !ids.add(v.id)) {
                it.remove()
            }
        }
    }

    @JvmStatic
    fun cancelGrid(h: HomeScreen) {
        h.gridEpoch++
        val pending = h.pendingGrid
        if (pending != null) {
            h.a.ui?.removeCallbacks(pending)
            h.content?.removeCallbacks(pending)
        }
        h.pendingGrid = null
    }

    @JvmStatic
    fun clearGrid(h: HomeScreen) {
        val content = h.content
        if (content != null) {
            for (i in 0 until content.childCount) {
                val row = content.getChildAt(i) as? ViewGroup ?: continue
                for (j in 0 until row.childCount) {
                    val card = row.getChildAt(j) as? ViewGroup ?: continue
                    if (card.childCount > 0) card.getChildAt(0).tag = null
                }
            }
            content.removeAllViews()
        }
        h.rows.clear()
        h.lastPosterTrimRow = -1
    }

    @JvmStatic
    fun windowSize(h: HomeScreen): Int {
        val cap = if (h.a != null && h.a.isTvDevice()) 120 else HomeScreen.MAX_RETAINED_CARDS
        val cols = maxOf(1, h.COLUMNS)
        return maxOf(cols, (cap / cols) * cols)
    }

    @JvmStatic
    fun windowEnd(h: HomeScreen): Int = h.state?.videos?.size ?: 0

    @JvmStatic
    fun showWindow(h: HomeScreen, start: Int) {
        val st = h.state ?: return
        if (h.busy || start < 0 || start >= st.videos.size) return
        st.windowStart = start
        h.pendingFocus = "home-video:$start"
        h.a.current?.let { it.focus = h.pendingFocus }
        drawGrid(h, false)
        h.a.smoothHomeScroll(0)
    }

    @JvmStatic
    fun drawGrid(h: HomeScreen, append: Boolean) {
        cancelGrid(h)
        val st = h.state ?: return
        var existing = st.windowStart
        for (row in h.rows) existing += row.size
        if (!append) {
            clearGrid(h)
            existing = st.windowStart
        }
        updateEarlier(h)
        val end = windowEnd(h)
        if (existing in 0 until end) {
            h.a.learnTitles(st.videos.subList(existing, end))
        }
        val hasFilters = !st.selectedFilters.isEmpty()
        val status = h.status
        if (status != null) {
            if (!hasFilters) {
                status.text = "这个分类暂无内容，可切换其他分类或使用全局搜索。"
                status.visibility = if (st.videos.isEmpty()) View.VISIBLE else View.GONE
            } else if (st.videos.isEmpty()) {
                val note = st.activeFilterNote?.trim().orEmpty()
                status.text = if (note.isEmpty()) {
                    "当前已读取的影片没有匹配结果，可继续加载下一页或调整筛选条件。"
                } else {
                    "$note · 暂无匹配影片，可点击下方继续筛选或调整条件。"
                }
                status.visibility = View.VISIBLE
            } else {
                val note = st.activeFilterNote?.trim().orEmpty()
                status.text = if (note.isEmpty()) {
                    "已筛选出 ${st.videos.size} 部影片"
                } else {
                    "$note · 已匹配 ${st.videos.size} 部影片"
                }
                status.visibility = View.VISIBLE
            }
        }
        // Hiding the focused button would hand focus to the first tab and jump to the top.
        val more = h.more
        if (more != null && (h.pendingFocus == null || !more.hasFocus())) {
            more.visibility = View.GONE
        }
        appendCards(h, existing, h.gridEpoch, !append)
    }

    @JvmStatic
    fun resolvePendingFocus(h: HomeScreen, finished: Boolean) {
        val pending = h.pendingFocus ?: return
        var target: View? = h.a.root?.findViewWithTag(pending)
        if (target == null && finished && h.rows.isNotEmpty()) {
            val last = h.rows[h.rows.size - 1]
            target = if (last.isEmpty()) null else last[0]
        }
        if (target == null) return
        h.pendingFocus = null
        val card = target
        if (card.isLaidOut) {
            card.requestFocus()
        } else {
            card.addOnLayoutChangeListener(
                object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        v: View,
                        l: Int,
                        t: Int,
                        r: Int,
                        b: Int,
                        ol: Int,
                        ot: Int,
                        or: Int,
                        ob: Int,
                    ) {
                        v.removeOnLayoutChangeListener(this)
                        if (h.active() && v.isAttachedToWindow) v.requestFocus()
                        if (h.pendingGrid == null) updateMore(h)
                    }
                }
            )
        }
    }

    @JvmStatic
    fun updateEarlier(h: HomeScreen) {
        val earlier = h.earlier
        if (earlier != null && !earlier.hasFocus()) {
            earlier.visibility = View.GONE
        }
    }

    @JvmStatic
    fun updateMore(h: HomeScreen) {
        updateEarlier(h)
        val more = h.more ?: return
        val st = h.state
        if (st != null && (st.categoryFailed || (!st.ready && "重新加载" == more.text?.toString()))) {
            if ("重新加载" != more.text?.toString()) more.text = "重新加载"
            if (more.visibility != View.VISIBLE) more.visibility = View.VISIBLE
            return
        }
        if (!more.hasFocus() && more.visibility != View.GONE) {
            more.visibility = View.GONE
        }
    }

    @JvmStatic
    fun updateFilterContinueButton(h: HomeScreen) {
        val st = h.state ?: return
        val more = h.more ?: return
        if (st.categoryFailed) return
        val cols = maxOf(1, h.COLUMNS)
        if (st.ready &&
            !st.selectedFilters.isEmpty() &&
            st.page < st.pages &&
            st.videos.size < maxOf(cols, minOf(12, cols * 2))
        ) {
            more.text = "继续筛选下一页"
            more.visibility = View.VISIBLE
        }
    }

    @JvmStatic
    fun renderedWindowComplete(h: HomeScreen): Boolean {
        val st = h.state ?: return true
        var rendered = 0
        for (row in h.rows) rendered += row.size
        return rendered >= windowEnd(h) - st.windowStart
    }

    @JvmStatic
    fun maybeAutoLoadMore(h: HomeScreen) {
        val st = h.state ?: return
        if (!h.active() ||
            h.busy ||
            !st.ready ||
            st.categoryFailed ||
            h.snapshot == null ||
            !renderedWindowComplete(h)
        ) {
            return
        }
        if (st.page < st.pages) {
            h.loadCategory(false)
        }
    }

    @JvmStatic
    fun findCardPoster(card: View?): ImageView? {
        val vg = card as? ViewGroup ?: return null
        if (vg.childCount == 0) return null
        val first = vg.getChildAt(0)
        if (first is ImageView) return first
        if (first is ViewGroup) {
            for (i in 0 until first.childCount) {
                val child = first.getChildAt(i)
                if (child is ImageView) return child
            }
        }
        return null
    }

    @JvmStatic
    fun trimAndRestoreGridPosters(h: HomeScreen, centerRow: Int) {
        if (h.rows.size <= 24 || centerRow == h.lastPosterTrimRow) return
        h.lastPosterTrimRow = centerRow
        val restoreMin = maxOf(0, centerRow - 6)
        val restoreMax = minOf(h.rows.size - 1, centerRow + 6)
        val keepMin = maxOf(0, centerRow - 12)
        val keepMax = minOf(h.rows.size - 1, centerRow + 12)
        for (r in 0 until h.rows.size) {
            val inRestore = r in restoreMin..restoreMax
            val outOfKeep = r < keepMin || r > keepMax
            if (!inRestore && !outOfKeep) continue
            val row = h.rows[r]
            for (c in 0 until row.size) {
                val art = findCardPoster(row[c]) ?: continue
                if (outOfKeep) {
                    if (art.drawable != null) {
                        art.setImageDrawable(null)
                    }
                } else if (art.drawable == null && art.tag is String) {
                    h.a.poster(art.tag as String, art)
                }
            }
        }
    }

    @JvmStatic
    fun appendCards(h: HomeScreen, start: Int, epoch: Int, restore: Boolean) {
        h.pendingGrid = null
        val st = h.state ?: return
        val content = h.content ?: return
        if (!h.active() || epoch != h.gridEpoch) return
        val cols = maxOf(1, h.COLUMNS)
        var end = start
        val tvOffscreenInitial = start == 0 && (h.a.scroll == null || h.a.scroll!!.scrollY == 0)
        val batchCount = when {
            tvOffscreenInitial -> minOf(cols, 3)
            start == 0 -> maxOf(cols * 2, 10)
            else -> maxOf(cols, 5)
        }
        val budgetNs = when {
            tvOffscreenInitial -> 4_000_000L
            start == 0 -> 12_000_000L
            else -> 5_000_000L
        }
        val batchStarted = System.nanoTime()
        val totalEnd = windowEnd(h)
        var index = start
        while (index < totalEnd && index < start + batchCount) {
            val column = index % cols
            val row: LinearLayout
            val focusRow: MutableList<View>
            if (column == 0 || content.childCount == 0 || h.rows.isEmpty()) {
                row = h.a.row()
                row.gravity = Gravity.TOP
                row.clipChildren = false
                row.clipToPadding = false
                row.setPadding(0, h.a.dp(6f), 0, h.a.dp(22f))
                content.addView(row)
                focusRow = ArrayList()
                h.rows.add(focusRow)
                for (c in 0 until cols) {
                    val cell = LinearLayout.LayoutParams(0, -2, 1f)
                    cell.rightMargin = h.a.dp(
                        if (c == cols - 1) 0f else if (h.a.isTvDevice()) 18f else 14f
                    )
                    row.addView(View(h.a), cell)
                }
            } else {
                val lastRow = content.getChildAt(content.childCount - 1) as? LinearLayout ?: break
                val lastFocusRow = h.rows.lastOrNull() ?: break
                row = lastRow
                focusRow = lastFocusRow
            }
            if (column >= row.childCount) break
            val size = row.getChildAt(column).layoutParams
            row.removeViewAt(column)
            val cardView = card(h, st.videos[index], index)
            row.addView(cardView, column, size)
            focusRow.add(cardView)
            end = index + 1
            index++
            if (System.nanoTime() - batchStarted >= budgetNs) break
        }
        if (end < totalEnd) {
            h.wireGridRowsFrom(maxOf(0, (start - st.windowStart) / cols - 1))
            resolvePendingFocus(h, false)
            val next = end
            val nextBatch = Runnable { appendCards(h, next, epoch, restore) }
            h.pendingGrid = nextBatch
            content.postOnAnimation {
                if (h.active() && epoch == h.gridEpoch) h.a.ui?.post(nextBatch)
            }
        } else {
            val firstAffectedRow = maxOf(0, (start - st.windowStart) / cols - 1)
            h.wireNavigation(firstAffectedRow)
            resolvePendingFocus(h, true)
            updateMore(h)
            updateFilterContinueButton(h)
            h.wireGridRowsFrom(firstAffectedRow)
            val curFocus = h.a.current?.focus
            if (restore && curFocus != null && curFocus.startsWith("home-video:")) {
                h.restoreFocus()
            }
        }
    }

    @JvmStatic
    fun card(h: HomeScreen, video: Cms.Video, index: Int): View {
        val a = h.a
        val card = a.vertical()
        val cardWPx = a.dp(h.posterWidth.toFloat())
        val cardHPx = a.dp(h.posterWidth * 1.5f)
        if (a.isTvDevice()) {
            TvV17PosterCard.padHomePoster(a, card, cardWPx, cardHPx)
        } else {
            val pad = a.dp(4f)
            card.setPadding(pad, pad, pad, pad)
        }
        card.gravity = Gravity.CENTER_HORIZONTAL
        card.clipChildren = false
        card.clipToPadding = false

        val art: ImageView = h.AmbientPoster()
        if (a.isTvDevice()) {
            TvV17PosterCard.artwork(a, art)
        } else {
            art.scaleType = ImageView.ScaleType.CENTER_CROP
            art.background = a.bg(0xff25252d.toInt(), 10f)
            art.clipToOutline = true
        }
        val showDoubanBadge = !SourceController.isConfigOrNetdiskActionCard(h.site, video)
        val artWrap = TvV17PosterCard.wrapArtworkWithDoubanBadge(a, art, video, showDoubanBadge)
        val artLp = art.layoutParams
        if (artLp != null) {
            artLp.width = cardWPx
            artLp.height = cardHPx
            art.layoutParams = artLp
        }
        card.addView(artWrap, LinearLayout.LayoutParams(cardWPx, cardHPx))
        a.poster(video.poster, art)

        val rawTitle = video.title.orEmpty()
        val displayTitle = if (a.isTvDevice()) TvTitleNormalizer.cleanDisplayTitle(rawTitle) else rawTitle
        val title = a.text(displayTitle, if (a.isTvDevice()) 15f else 13f, 0xffc8d0dc.toInt())
        h.single(title)
        title.setPadding(a.dp(2f), a.dp(7f), a.dp(2f), 0)
        card.addView(title, LinearLayout.LayoutParams(-1, a.dp(if (a.isTvDevice()) 31f else 27f)))
        h.focusable(card, "home-video:$index")
        if (a.isTvDevice()) {
            TvV17PosterCard.focus(a, card, title, false)
        } else {
            h.outline(card, false, 13, Color.TRANSPARENT)
        }
        card.contentDescription = rawTitle
        card.setOnClickListener {
            TvEpisodeFirstPaint.fromClick {
                ImmersivePoster.primePendingDetailArtwork(a, video)
                a.openListing(h.site, video)
            }
        }
        val pendingCardPrefetch = arrayOfNulls<Runnable>(1)
        card.setOnFocusChangeListener { v, f ->
            pendingCardPrefetch[0]?.let { prev ->
                v.removeCallbacks(prev)
                pendingCardPrefetch[0] = null
            }
            if (a.isTvDevice()) {
                TvV17PosterCard.focus(a, card, title, f)
            } else {
                h.outline(card, f, 13, Color.TRANSPARENT)
                title.setTextColor(if (f) Color.WHITE else 0xffc8c8d0.toInt())
            }
            if (f) {
                if (!FocusMotion.isRapidKeyRepeatActive()) {
                    h.maybeFollowCardAmbient(art)
                }
                h.collapseFiltersForBrowsing()
                val isFirstLibRow = h.rows.isNotEmpty() && h.rows[0].contains(v)
                if (h.fullBleedTvHero &&
                    h.heroBackdropStageHeightPx > 0 &&
                    isFirstLibRow &&
                    !SourceController.isConfigOrNetdiskActionCard(h.site, video)
                ) {
                    val siteName = h.site?.name?.trim().orEmpty()
                    val libEyebrow = if (siteName.isNotEmpty()) {
                        "片库 · ${SourceDisplayName.format(a, siteName)}"
                    } else {
                        "片库"
                    }
                    h.scheduleHeroPreview(v, video, libEyebrow, true)
                }
                val windowStart = h.state?.windowStart ?: 0
                val localRow = (index - windowStart) / maxOf(1, h.COLUMNS)
                if (localRow >= maxOf(1, h.rows.size - 3)) {
                    maybeAutoLoadMore(h)
                }
                trimAndRestoreGridPosters(h, localRow)
                if (a.scroll !is TvScrollView) {
                    v.requestRectangleOnScreen(
                        Rect(0, -a.dp(8f), v.width, v.height + a.dp(10f)),
                        false,
                    )
                }
                if (!a.reduced) {
                    val task = Runnable {
                        pendingCardPrefetch[0] = null
                        if (v.hasFocus() &&
                            h.active() &&
                            !h.navigationBusy &&
                            !FocusMotion.isRapidKeyRepeatActive()
                        ) {
                            SourceController.prefetchDetail(a, h.site, video)
                        }
                    }
                    pendingCardPrefetch[0] = task
                    v.postDelayed(task, if (a.isTvDevice()) 420L else 260L)
                }
            } else if (h.heroPreviewAnchorView === v) {
                h.cancelHeroPreview()
            }
        }
        val amb = h.ambient
        if (index == 0 &&
            amb != null &&
            (amb.wanted?.isAttachedToWindow != true)
        ) {
            h.maybeFollowCardAmbient(art)
        }
        return card
    }
}
