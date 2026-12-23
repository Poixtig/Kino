// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.ui.KinoHeroAmbientPlaceholderView
import com.poixtig.kino.ui.KinoHeroBackdropStageView
import com.poixtig.kino.ui.KinoHeroCoverImageView
import com.poixtig.kino.ui.KinoHeroFeatherScrimView
import java.util.Collections

/**
 * TV Curated Home hero carousel, backdrop stage, ambient preview, and horizontal shelf renderer
 * extracted from [HomeScreen].
 */
internal class HomeCuratedRenderer(private val host: HomeScreen) {
    private val a: MainActivity = host.a

    private fun interface ShelfCardBuilder {
        fun append(index: Int)
    }

    fun renderCuratedSection(catalog: TvCuratedHome.Catalog?) {
        val curatedHost = host.curatedHost ?: return
        if (catalog == null) return
        cancelHeroPreview()
        host.pendingColdMovieShelf = null
        curatedHost.removeAllViews()
        host.curatedHeroBtn = null
        host.curatedHeroHeightPx = 0
        host.heroEyebrowView = null
        host.heroArtisticTitle = null
        host.heroMetaRow = null
        host.heroMetaTv = null
        host.heroScorePill = null
        host.heroDescTv = null
        host.heroDotsRow = null
        host.heroSwipeHint = null
        host.heroSyncLeftEdge = null
        host.activeHeroList = null
        host.activeHeroDisplayKey = ""
        host.heroPreviewActive = false
        host.curatedHistoryCards.clear()
        host.curatedDramaCards.clear()
        host.curatedMovieCards.clear()
        host.curatedAnimeCards.clear()
        host.curatedVarietyCards.clear()
        host.curatedFirstShelfHost = null

        val showHero = TvHomeSections.isVisible(a, TvHomeSections.ID_HERO)
        val showMovies = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_MOVIES)
        val showAnime = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_ANIME)
        val showVariety = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_VARIETY)

        if (showHero && catalog.hero.isNotEmpty()) {
            if (host.curatedHeroIndex < 0 || host.curatedHeroIndex >= catalog.hero.size) {
                host.curatedHeroIndex = 0
            }
            val heroView = buildCuratedHeroCard(catalog.hero)
            val heroH = heroItemHeightPx()
            curatedHost.addView(heroView, LinearLayout.LayoutParams(-1, heroH))
            a.gap(curatedHost, if (host.fullBleedTvHero) 4 else 20)
        } else {
            detachBackdropStageFromRoot()
            if (host.fullBleedTvHero && host.tvHeroHiddenTopPadDp > 0) {
                a.gap(curatedHost, host.tvHeroHiddenTopPadDp)
            }
        }
        val firstShelfHost = a.vertical().apply {
            tag = "home-curated-first-shelf-host"
            background = null
            clipChildren = false
            clipToPadding = false
        }
        host.curatedFirstShelfHost = firstShelfHost
        curatedHost.addView(firstShelfHost, LinearLayout.LayoutParams(-1, -2))
        renderCuratedFirstShelfRow(catalog.hotDramas)
        if (firstShelfHost.childCount > 0) {
            a.gap(curatedHost, 18)
        }
        if (showMovies && catalog.hotMovies.isNotEmpty()) {
            // The regular hero and the first playable shelf are fully wired on the initial frame.
            // Hold only a physically below-fold row. Reserve its space; a fast Down key
            // installs the actual focus targets synchronously before following the remote link.
            val minAbovePx = (if (showHero) heroItemHeightPx() else 0) +
                a.dp(Math.max(122, Math.min(156, host.posterWidth)) * 1.46f)
            val defer = deferStartupMovieShelf(
                a.startupContentAt == 0L && !a.layoutReady,
                host.curatedHeroBtn != null && host.curatedDramaCards.isNotEmpty(),
                minAbovePx,
                a.windowHeight(),
                a.current?.focus
            )
            if (defer) {
                val slot = a.vertical().apply {
                    clipChildren = false
                    clipToPadding = false
                    minimumHeight = a.dp(Math.max(122, Math.min(156, host.posterWidth)) * 1.46f + 84f)
                }
                curatedHost.addView(slot, LinearLayout.LayoutParams(-1, -2))
                val fill = Runnable {
                    slot.minimumHeight = 0
                    buildCuratedShelf(
                        slot,
                        "热门电影",
                        "home-curated-movie",
                        catalog.hotMovies,
                        host.curatedMovieCards,
                        false
                    )
                    host.wireNavigation()
                }
                host.pendingColdMovieShelf = fill
                afterFirstDraw(slot) {
                    if (host.pendingColdMovieShelf === fill) completeColdMovieShelf()
                }
            } else {
                buildCuratedShelf(
                    curatedHost,
                    "热门电影",
                    "home-curated-movie",
                    catalog.hotMovies,
                    host.curatedMovieCards,
                    false
                )
            }
            a.gap(curatedHost, 22)
        }
        if (showAnime && !catalog.hotAnime.isNullOrEmpty()) {
            buildCuratedShelf(
                curatedHost,
                "热门动漫",
                "home-curated-anime",
                catalog.hotAnime,
                host.curatedAnimeCards,
                false
            )
            a.gap(curatedHost, 22)
        }
        if (showVariety && !catalog.hotVariety.isNullOrEmpty()) {
            buildCuratedShelf(
                curatedHost,
                "热门综艺",
                "home-curated-variety",
                catalog.hotVariety,
                host.curatedVarietyCards,
                false
            )
            a.gap(curatedHost, 22)
        }
        val sy = a.scroll?.scrollY ?: 0
        syncBackdropScrollState(sy)
        host.ambient?.setScrollReveal(HomeAmbient.computeScrollReveal(sy, host.curatedHeroHeightPx))
    }

    private fun afterFirstDraw(targetView: View, task: Runnable) {
        targetView.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
            var posted = false

            override fun onDraw() {
                if (posted) return
                posted = true
                val tree = targetView.viewTreeObserver
                a.ui.post {
                    if (tree.isAlive) tree.removeOnDrawListener(this)
                    task.run()
                }
            }
        })
    }

    private fun heroItemHeightPx(): Int =
        if (host.curatedHeroHeightPx > 0) host.curatedHeroHeightPx else a.dp(256f)

    fun completeColdMovieShelf() {
        if (host.pendingColdMovieShelf == null ||
            !host.active() ||
            a.current == null ||
            a.current!!.retainedHome !== host ||
            !a.current!!.home
        ) return
        val fill = host.pendingColdMovieShelf
        host.pendingColdMovieShelf = null
        fill?.run()
    }

    fun renderCuratedFirstShelfRow(hotDramas: List<Cms.Video>?) {
        val firstHost = host.curatedFirstShelfHost ?: return
        firstHost.removeAllViews()
        host.curatedHistoryCards.clear()
        host.curatedDramaCards.clear()

        val showHistory = TvHomeSections.isVisible(a, TvHomeSections.ID_CONTINUE_WATCHING)
        val showDramas = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_DRAMAS)
        val hasDramas = showDramas && !hotDramas.isNullOrEmpty()
        val expandHistoryFullRow = TvHomeSections.shouldExpandContinueWatchingFullRow(
            showHistory, showDramas, hasDramas
        )
        val maxHistoryCards = TvHomeSections.maxContinueWatchingCards(expandHistoryFullRow)
        val recent = if (showHistory) {
            selectCuratedRecentHistory(a.watchHistory(), a.privateMode, maxHistoryCards)
        } else {
            Collections.emptyList()
        }
        host.lastCuratedHistorySig =
            (if (expandHistoryFullRow) "F:" else "S:") + buildCuratedHistorySignature(recent)

        if (recent.isEmpty()) {
            if (hasDramas) {
                buildCuratedShelf(
                    firstHost,
                    "近期热剧",
                    "home-curated-drama",
                    hotDramas!!,
                    host.curatedDramaCards,
                    true,
                    false
                )
            }
            return
        }

        if (!hasDramas) {
            buildCuratedHistoryShelfBlock(firstHost, recent, true)
            return
        }

        val splitRow = a.row().apply {
            tag = "home-curated-first-split"
            clipChildren = false
            clipToPadding = false
            gravity = Gravity.TOP
        }

        val historyCol = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        buildCuratedHistoryShelfBlock(historyCol, recent, false)
        splitRow.addView(historyCol, LinearLayout.LayoutParams(-2, -2))

        val cardW = Math.max(122, Math.min(156, host.posterWidth))
        val dividerCol = a.vertical().apply {
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val dividerLine = View(a).apply {
            setBackgroundColor(0x26ffffff)
        }
        val divLp = LinearLayout.LayoutParams(
            Math.max(1, a.dp(1f)),
            a.dp(Math.round(cardW * 1.46f * 0.72f).toFloat())
        ).apply {
            topMargin = a.dp(50f)
            leftMargin = a.dp(8f)
            rightMargin = a.dp(10f)
        }
        dividerCol.addView(dividerLine, divLp)
        splitRow.addView(dividerCol, LinearLayout.LayoutParams(-2, -2))

        val dramaCol = a.vertical().apply {
            clipChildren = true
            clipToPadding = true
        }
        buildCuratedShelf(
            dramaCol, "近期热剧", "home-curated-drama", hotDramas!!, host.curatedDramaCards, true, true
        )
        splitRow.addView(dramaCol, LinearLayout.LayoutParams(0, -2, 1f))

        firstHost.addView(splitRow, LinearLayout.LayoutParams(-1, -2))
    }

    private fun buildCuratedHistoryShelfBlock(
        parent: LinearLayout,
        entries: List<WatchHistory.Entry>?,
        standalone: Boolean
    ) {
        if (entries.isNullOrEmpty()) return
        val header = a.row().apply {
            minimumHeight = a.dp(26f)
            gravity = Gravity.CENTER_VERTICAL
            if (host.fullBleedTvHero) {
                setPadding(
                    host.tvContentLeftPadPx,
                    0,
                    if (standalone) host.tvContentRightPadPx else a.dp(6f),
                    0
                )
            }
        }
        val h = a.text(HomeScreen.CURATED_HISTORY_SHELF_TITLE, 18.5f, MainActivity.WHITE).apply {
            setTypeface(null, Typeface.BOLD)
        }
        host.single(h)
        header.addView(h)
        if (entries.size >= 2 || standalone) {
            val sub = a.text("  ·  直达上次进度", 12f, 0x99eeeef1.toInt())
            host.single(sub)
            header.addView(sub)
        }
        parent.addView(header, LinearLayout.LayoutParams(-2, -2))
        a.gap(parent, 10)

        val strip = a.row().apply {
            clipChildren = false
            clipToPadding = false
        }
        val leftPad = if (host.fullBleedTvHero) host.tvContentLeftPadPx else a.dp(2f)
        val rightPad = if (standalone) {
            if (host.fullBleedTvHero) host.tvContentRightPadPx else a.dp(12f)
        } else {
            a.dp(10f)
        }
        strip.setPadding(leftPad, a.dp(8f), rightPad, a.dp(10f))
        val plannedScrollX = intArrayOf(0)
        val shelfScrollSpring = MotionSpring(0f, 18.5f, 0.35f)
        val shelfScrollStep = arrayOfNulls<MotionLoop.Step>(1)
        val fullRowHsv: HomeScreen.CuratedShelfViewport? = if (standalone) {
            object : HomeScreen.CuratedShelfViewport(a) {
                override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int = 0
            }.apply {
                tag = "home-curated-history-fullrow-scroll"
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                clipChildren = false
                clipToPadding = false
                isFocusable = false
                holdPosition = Runnable {
                    shelfScrollStep[0]?.let {
                        MotionLoop.remove(it)
                        shelfScrollStep[0] = null
                    }
                    plannedScrollX[0] = scrollX
                    shelfScrollSpring.snap(plannedScrollX[0].toFloat())
                }
                strip.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {}
                    override fun onViewDetachedFromWindow(v: View) {
                        shelfScrollStep[0]?.let {
                            MotionLoop.remove(it)
                            shelfScrollStep[0] = null
                        }
                    }
                })
                addView(strip, FrameLayout.LayoutParams(-2, -2))
                parent.addView(this, LinearLayout.LayoutParams(-1, -2))
            }
        } else {
            parent.addView(strip, LinearLayout.LayoutParams(-2, -2))
            null
        }

        val cardW = Math.max(122, Math.min(156, host.posterWidth))
        val cardWPx = a.dp(cardW.toFloat())
        val cardH = a.dp(cardW * 1.46f)
        val radiusPx = a.dp(TvDesignTokens.RADIUS_CARD_DP.toFloat())
        val count = if (standalone) {
            Math.min(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, entries.size)
        } else {
            Math.min(2, entries.size)
        }
        for (i in 0 until count) {
            val entry = entries[i]
            val card = a.vertical().apply {
                TvV17PosterCard.padHomePoster(a, this, cardWPx, cardH)
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }

            val artWrap = FrameLayout(a).apply {
                background = TvV17Surface.rounded(
                    0xff1e1e22.toInt(), radiusPx.toFloat(), Color.TRANSPARENT, 0
                )
                clipToOutline = true
            }

            val art = host.AmbientPoster()
            TvV17PosterCard.artwork(a, art)
            artWrap.addView(art, FrameLayout.LayoutParams(cardWPx, cardH))
            a.poster(entry.poster, art)

            // Subtle dark bottom scrim + sleek episode / timestamp pill + 3dp resume progress bar
            val bottomScrim = View(a).apply {
                background = GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x000b0e14, 0x940e0e11.toInt(), 0xde0e0e11.toInt())
                )
            }
            artWrap.addView(bottomScrim, FrameLayout.LayoutParams(-1, a.dp(56f), Gravity.BOTTOM))

            val badgeBg = GradientDrawable().apply {
                setColor(0xb816161a.toInt())
                cornerRadius = a.dp(6f).toFloat()
                setStroke(Math.max(1, a.dp(0.8f)), 0x38ffffff)
            }
            val badge = a.text(formatCuratedHistoryBadge(entry), 10.5f, 0xfff5f5f7.toInt()).apply {
                setTypeface(null, Typeface.BOLD)
                host.single(this)
                includeFontPadding = false
                setPadding(a.dp(7f), a.dp(3f), a.dp(7f), a.dp(3f))
                background = badgeBg
            }
            val badgeLp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                leftMargin = a.dp(8f)
                rightMargin = a.dp(8f)
                bottomMargin = a.dp(10f)
            }
            artWrap.addView(badge, badgeLp)

            val progressRatio = when {
                entry.complete() -> 1f
                entry.duration > 0 -> Math.max(
                    0.06f,
                    Math.min(1f, entry.position / entry.duration.toFloat())
                )
                entry.position > 0 -> 0.25f
                else -> 0f
            }
            if (progressRatio > 0f) {
                val bar = TvPlayedProgressBar(a).apply {
                    progress = progressRatio
                }
                val barInset = a.dp(TvDesignTokens.PROGRESS_INSET_DP)
                artWrap.addView(
                    bar,
                    FrameLayout.LayoutParams(-1, Math.max(2, a.dp(TvDesignTokens.PROGRESS_HEIGHT_DP)), Gravity.BOTTOM).apply {
                        leftMargin = barInset
                        rightMargin = barInset
                        bottomMargin = barInset
                    },
                )
            }

            card.addView(artWrap, LinearLayout.LayoutParams(cardWPx, cardH))

            val name = a.text(entry.title ?: "", 13f, 0xffd6d6d9.toInt()).apply {
                host.single(this)
                setPadding(a.dp(2f), a.dp(7f), a.dp(2f), 0)
            }
            card.addView(name, LinearLayout.LayoutParams(-1, a.dp(26f)))

            host.focusable(card, "home-curated-history:$i")
            TvV17PosterCard.focus(a, card, name, false)
            card.contentDescription = "${entry.title ?: ""} · ${formatCuratedHistoryBadge(entry)}"
            card.setOnClickListener { a.resumeHistory(entry) }
            val pendingPrefetch = arrayOfNulls<Runnable>(1)
            card.setOnFocusChangeListener { v, f ->
                TvV17PosterCard.focus(a, card, name, f)
                pendingPrefetch[0]?.let {
                    v.removeCallbacks(it)
                    pendingPrefetch[0] = null
                }
                if (f) {
                    maybeFollowCardAmbient(art)
                } else if (host.heroPreviewAnchorView === v) {
                    cancelHeroPreview()
                }
                if (f && !entry.title.isNullOrBlank()) {
                    val histStub = buildCuratedHistoryHeroStub(entry)
                    val histBadge = formatCuratedHistoryBadge(entry)
                    val histEyebrow = if (histBadge.isEmpty()) {
                        HomeScreen.CURATED_HISTORY_SHELF_TITLE
                    } else {
                        "${HomeScreen.CURATED_HISTORY_SHELF_TITLE} · ${histBadge.replace("▶ ", "")}"
                    }
                    scheduleHeroPreview(v, histStub, histEyebrow, false)
                }
                if (f && fullRowHsv != null && host.crossShelfTarget !== v) {
                    val stepPx = if (strip.childCount >= 2 &&
                        strip.getChildAt(1).left > strip.getChildAt(0).left
                    ) {
                        strip.getChildAt(1).left - strip.getChildAt(0).left
                    } else {
                        v.width + a.dp(16f)
                    }
                    val maxScroll = Math.max(0, strip.width - fullRowHsv.width)
                    val refScroll = if (maxScroll == 0) 0 else Math.min(plannedScrollX[0], maxScroll)
                    val targetX = computeShelfScrollX(refScroll, v.left, stepPx, leftPad, maxScroll)
                    if (targetX != plannedScrollX[0] || shelfScrollStep[0] != null) {
                        plannedScrollX[0] = targetX
                        if (a.reduced) {
                            shelfScrollStep[0]?.let {
                                MotionLoop.remove(it)
                                shelfScrollStep[0] = null
                            }
                            shelfScrollSpring.snap(targetX.toFloat())
                            fullRowHsv.scrollTo(targetX, 0)
                        } else {
                            if (shelfScrollStep[0] == null) {
                                shelfScrollSpring.snap(fullRowHsv.scrollX.toFloat())
                            }
                            shelfScrollSpring.target(targetX.toFloat())
                            if (shelfScrollStep[0] == null && shelfScrollSpring.step(0f)) {
                                shelfScrollStep[0] = MotionLoop.Step { dt ->
                                    if (!fullRowHsv.isAttachedToWindow) {
                                        shelfScrollStep[0] = null
                                        return@Step false
                                    }
                                    val moving = shelfScrollSpring.step(dt)
                                    fullRowHsv.scrollTo(
                                        Math.max(
                                            0,
                                            Math.min(
                                                Math.max(0, strip.width - fullRowHsv.width),
                                                Math.round(shelfScrollSpring.value)
                                            )
                                        ),
                                        0
                                    )
                                    if (!moving) shelfScrollStep[0] = null
                                    moving
                                }
                                shelfScrollStep[0]?.let { MotionLoop.add(it) }
                            }
                        }
                    }
                }
                if (f && !a.reduced) {
                    val task = Runnable {
                        pendingPrefetch[0] = null
                        if (v.hasFocus() && host.active() && !host.navigationBusy) {
                            CatalogScreen.prefetchHistoryEntry(a, entry)
                        }
                    }
                    pendingPrefetch[0] = task
                    v.postDelayed(task, 200L)
                }
            }
            val lp = LinearLayout.LayoutParams(-2, -2)
            if (i + 1 < count) lp.rightMargin = a.dp(16f)
            strip.addView(card, lp)
            host.curatedHistoryCards.add(card)
        }
    }

    private fun heroVisibleForArtwork(topLibraryRow: Boolean): Boolean {
        val scrollY = a.scroll?.scrollY ?: 0
        return !host.fullBleedTvHero ||
            heroVisibleForArtwork(scrollY, host.heroBackdropStageHeightPx, topLibraryRow)
    }

    fun syncBackdropScrollState(scrollY: Int) {
        val stage = host.heroBackdropStage ?: return
        var alpha = computeBackdropScrollAlpha(scrollY, host.heroBackdropStageHeightPx)
        var parallaxY = computeBackdropParallaxY(scrollY, host.heroBackdropStageHeightPx)
        // Group alpha on the large layered hero allocates a full offscreen target on older HWUI.
        // During travel draw its normal opaque composition or cull it; restore exact art on idle.
        if (host.navigationBusy && (Build.VERSION.SDK_INT <= 28 || TvGlassTier.isWeakTvGpu())) {
            alpha = if (alpha >= 0.5f) 1f else 0f
            parallaxY = 0f
        }
        if (alpha > 0.005f && stage.translationY != parallaxY) {
            stage.translationY = parallaxY
        }
        if (stage.alpha != alpha) stage.alpha = alpha
        val desiredVis = if (alpha <= 0.005f) View.INVISIBLE else View.VISIBLE
        if (stage.visibility != desiredVis) {
            stage.visibility = desiredVis
        }
        if (host.deferredHeroDisplay != null &&
            !host.navigationBusy &&
            desiredVis == View.VISIBLE &&
            host.active() &&
            a.current != null &&
            a.current!!.home
        ) {
            val display = host.deferredHeroDisplay
            host.deferredHeroDisplay = null
            display?.run()
        }
    }

    fun maybeFollowCardAmbient(art: ImageView?) {
        val ambient = host.ambient ?: return
        if (art == null) return
        val sy = a.scroll?.scrollY ?: 0
        if (shouldAllowCardAmbientFollow(host.fullBleedTvHero, sy, host.heroBackdropStageHeightPx)) {
            ambient.follow(art)
        }
    }

    private fun buildCuratedHistoryHeroStub(entry: WatchHistory.Entry): Cms.Video {
        val stub = Cms.Video()
        stub.id = entry.id ?: ""
        stub.title = entry.title ?: ""
        stub.poster = entry.poster ?: ""
        val badge = formatCuratedHistoryBadge(entry)
        stub.remarks = badge
        val desc = StringBuilder()
        if (badge.isNotEmpty()) {
            desc.append("上次观看至 ").append(badge.replace("▶ ", ""))
        }
        if (entry.duration > 0 && entry.position > 0 && !entry.complete()) {
            if (desc.isNotEmpty()) desc.append(" · ")
            desc.append(PlaybackController.formatTime(entry.position))
                .append(" / ")
                .append(PlaybackController.formatTime(entry.duration))
        }
        val entryLine = entry.line
        if (!entryLine.isNullOrBlank()) {
            if (desc.isNotEmpty()) desc.append(" · ")
            desc.append(entryLine.trim())
        }
        stub.description = if (desc.isNotEmpty()) desc.toString() else "点击卡片即可直接从上次观看进度继续播放"
        return stub
    }

    private fun detachBackdropStageFromRoot() {
        host.heroBackdropStage?.let { stage ->
            (stage.parent as? ViewGroup)?.removeView(stage)
            host.heroBackdropStage = null
        }
        a.root?.let { root ->
            var stale = root.findViewWithTag<View>("home-immersive-backdrop-stage")
            while (stale != null) {
                root.removeView(stale)
                stale = root.findViewWithTag("home-immersive-backdrop-stage")
            }
        }
        host.heroBackdropStageHeightPx = 0
        host.heroAmbientPlaceholder = null
        host.heroArt = null
        host.heroFeatherScrim = null
    }

    private fun mountOrReuseFullBleedBackdropStage(stageHeightPx: Int) {
        host.heroBackdropStageHeightPx = Math.max(0, stageHeightPx)
        val root = a.root ?: return
        val existing = host.heroBackdropStage
        if (existing != null && existing.parent === root) {
            val lp = existing.layoutParams
            if (lp is FrameLayout.LayoutParams) {
                if (lp.width != FrameLayout.LayoutParams.MATCH_PARENT ||
                    lp.height != stageHeightPx ||
                    lp.gravity != Gravity.TOP
                ) {
                    lp.width = FrameLayout.LayoutParams.MATCH_PARENT
                    lp.height = stageHeightPx
                    lp.gravity = Gravity.TOP
                    existing.layoutParams = lp
                }
            }
            val scrollIdx = if (a.scroll != null) root.indexOfChild(a.scroll) else -1
            val stageIdx = root.indexOfChild(existing)
            if (scrollIdx >= 0 && stageIdx > scrollIdx) {
                root.removeView(existing)
                root.addView(
                    existing,
                    Math.max(0, root.indexOfChild(a.scroll)),
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT, stageHeightPx, Gravity.TOP
                    )
                )
            }
            if (host.heroArt?.currentBitmap() != null) {
                fadeOutHeroPlaceholder()
            }
            return
        }
        detachBackdropStageFromRoot()
        host.heroBackdropStageHeightPx = Math.max(0, stageHeightPx)
        val stage = KinoHeroBackdropStageView(a, true).apply {
            tag = "home-immersive-backdrop-stage"
        }

        val placeholder = KinoHeroAmbientPlaceholderView(a)
        stage.addView(placeholder, FrameLayout.LayoutParams(-1, -1))

        val cover = KinoHeroCoverImageView(
            a,
            a.reduced,
            HomeScreen.HERO_CROSSFADE_DURATION_MS,
            MotionTokens.createDecelerateInterpolator()
        ).apply {
            tag = "home-hero-cover"
            setBitmapListener { fadeOutHeroPlaceholder() }
        }
        stage.addView(cover, FrameLayout.LayoutParams(-1, -1))

        val scrim = KinoHeroFeatherScrimView(a)
        stage.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        val stageLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, stageHeightPx, Gravity.TOP
        )
        val scrollIdx = if (a.scroll != null) root.indexOfChild(a.scroll) else -1
        if (scrollIdx >= 0) {
            root.addView(stage, Math.max(0, scrollIdx), stageLp)
        } else {
            root.addView(stage, stageLp)
        }
        host.heroBackdropStage = stage
        host.heroAmbientPlaceholder = placeholder
        host.heroArt = cover
        host.heroFeatherScrim = scrim
    }

    private fun fadeOutHeroPlaceholder() {
        val placeholder = host.heroAmbientPlaceholder
        if (placeholder == null || placeholder.visibility != View.VISIBLE) return
        if (a.reduced || !placeholder.isShown) {
            placeholder.animate().cancel()
            placeholder.alpha = 0f
            placeholder.visibility = View.GONE
            return
        }
        placeholder.animate().cancel()
        placeholder.animate()
            .alpha(0f)
            .setDuration(220L)
            .withEndAction {
                if (placeholder === host.heroAmbientPlaceholder) {
                    placeholder.visibility = View.GONE
                }
            }
            .start()
    }

    fun cancelHeroPreview() {
        host.heroPreviewToken[0]++
        host.pendingHeroPreview?.let {
            a.ui.removeCallbacks(it)
            host.pendingHeroPreview = null
        }
        host.heroPreviewAnchorView = null
        host.deferredHeroDisplay = null
    }

    fun scheduleHeroPreview(item: Cms.Video?, eyebrowLabel: String?) {
        scheduleHeroPreview(a.currentFocus, item, eyebrowLabel, false)
    }

    fun scheduleHeroPreview(
        anchorView: View?,
        item: Cms.Video?,
        eyebrowLabel: String?,
        requireTopLibraryScrollZone: Boolean
    ) {
        if (!host.fullBleedTvHero || host.heroBackdropStageHeightPx <= 0 || item == null) return
        if (item.title.isNullOrBlank()) return
        cancelHeroPreview()
        host.heroPreviewAnchorView = anchorView
        val previewTicket = host.ticket
        val token = host.heroPreviewToken[0]
        val task = object : Runnable {
            override fun run() {
                host.pendingHeroPreview = null
                if (!host.active() ||
                    previewTicket != host.ticket ||
                    token != host.heroPreviewToken[0] ||
                    a.current == null ||
                    !a.current!!.home ||
                    host.hasModalDialogOpen()
                ) return
                if (anchorView != null && !anchorView.hasFocus()) return
                if (host.navigationBusy || !heroVisibleForArtwork(requireTopLibraryScrollZone)) {
                    // Only the latest focused card is kept. Scroll settlement or return to
                    // the visible hero rechecks its generation, owner and library cutoff.
                    host.deferredHeroDisplay = this
                    return
                }
                bindHeroDisplay(item, eyebrowLabel, true, true, 1, null, -1)
            }
        }
        if (heroVisibleForArtwork(requireTopLibraryScrollZone)) {
            host.pendingHeroPreview = task
            a.ui.postDelayed(task, HomeScreen.HERO_FOCUS_DEBOUNCE_MS)
        } else {
            host.deferredHeroDisplay = task
        }
    }

    private fun restoreCuratedHeroItem(animateText: Boolean) {
        val list = host.activeHeroList
        if (list.isNullOrEmpty()) return
        val idx = Math.max(0, Math.min(list.size - 1, host.curatedHeroIndex))
        host.curatedHeroIndex = idx
        val heroItem = list[idx]
        bindHeroDisplay(
            heroItem,
            TvCuratedHome.heroEyebrowFor(heroItem),
            false,
            animateText,
            -1,
            list,
            idx
        )
    }

    private fun sampleHeroBottomEdgeCached(bmp: Bitmap?): IntArray? {
        if (bmp == null || bmp.isRecycled) return null
        host.heroBottomEdgeColors[bmp]?.let { return it }
        return try {
            val c0 = HomeAmbient.sampleHeroBottomEdge(bmp, 0)
            val c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sampleHeroBottomEdge(bmp, 1))
            intArrayOf(c0, c1).also { host.heroBottomEdgeColors[bmp] = it }
        } catch (_: Throwable) {
            null
        }
    }

    private fun bindHeroDisplay(
        item: Cms.Video?,
        eyebrowText: String?,
        isPreview: Boolean,
        animateText: Boolean,
        slideDir: Int,
        carouselForPrewarm: List<Cms.Video>?,
        carouselIdx: Int
    ) {
        val titleView = host.heroArtisticTitle ?: return
        if (item == null || host.heroArt == null) return
        val carouselFocused = !isPreview && host.curatedHeroBtn?.hasFocus() == true
        if (host.fullBleedTvHero &&
            ((host.navigationBusy && !carouselFocused) || !heroVisibleForArtwork(false))
        ) {
            host.deferredHeroDisplay = Runnable {
                bindHeroDisplay(
                    item, eyebrowText, isPreview, animateText, slideDir, carouselForPrewarm, carouselIdx
                )
            }
            return
        }
        host.deferredHeroDisplay = null
        val label = if (!eyebrowText.isNullOrBlank()) {
            eyebrowText.trim()
        } else {
            TvCuratedHome.heroEyebrowFor(item)
        }
        val nextKey = buildHeroDisplayKey(item, label)
        if (nextKey == host.activeHeroDisplayKey && host.heroPreviewActive == isPreview) {
            val ambient = host.ambient
            if (ambient != null && host.lastHeroAmbientC0 != 0 && !host.hasModalDialogOpen()) {
                val sy = a.scroll?.scrollY ?: 0
                if (!shouldAllowCardAmbientFollow(host.fullBleedTvHero, sy, host.heroBackdropStageHeightPx)) {
                    ambient.followHeroColors(host.lastHeroAmbientC0, host.lastHeroAmbientC1)
                }
            }
            return
        }
        host.activeHeroDisplayKey = nextKey
        host.heroPreviewActive = isPreview

        val heroSub = TvArtisticTitleView.extractEnglishSubtitle(item)
        val cachedArt = ImmersivePoster.peekMemoryArtwork(item)
        host.heroAmbientPlaceholder?.let { placeholder ->
            val heroBase = MobileDetailScreen.defaultAmbientForTitle(item.title)
            placeholder.setColors(heroBase, HomeAmbient.harmonizeSecondary(heroBase, 0xff1e1e22.toInt()))
            if (cachedArt != null && cachedArt.leftColor != 0) {
                placeholder.setColors(cachedArt.leftColor, cachedArt.rightColor)
            }
        }
        host.heroEyebrowView?.text = label
        titleView.setTitleContent(
            item.title, heroSub, item.year, cachedArt?.logoUrl ?: ""
        )
        host.heroMetaTv?.let { metaTv ->
            var meta = formatCuratedHeroMeta(item)
            if (meta.isEmpty() && !item.remarks.isNullOrBlank()) {
                meta = item.remarks.trim()
            }
            metaTv.text = meta
        }
        host.heroScorePill?.let { scorePill ->
            if (!item.doubanScore.isNullOrEmpty()) {
                scorePill.text = "评分 ${item.doubanScore}"
                scorePill.visibility = View.VISIBLE
            } else {
                scorePill.visibility = View.GONE
            }
        }
        host.heroDescTv?.text = formatCuratedHeroSummary(item)
        if (!isPreview) {
            host.heroSyncLeftEdge?.run()
            val dotsRow = host.heroDotsRow
            val activeList = host.activeHeroList
            if (dotsRow != null && activeList != null) {
                val activeDotIdx = if (carouselIdx >= 0) {
                    carouselIdx
                } else {
                    Math.max(0, Math.min(activeList.size - 1, host.curatedHeroIndex))
                }
                updateHeroDots(activeDotIdx, activeList.size)
                dotsRow.alpha = 1f
            }
            host.heroSwipeHint?.alpha = 1f
        } else {
            host.heroDotsRow?.alpha = 0.42f
            host.heroSwipeHint?.alpha = 0.45f
        }

        if (animateText && !a.reduced) {
            val offsetPx = (slideDir * a.dp(if (isPreview) 6f else 10f)).toFloat()
            val textViews = arrayOf(
                host.heroEyebrowView, host.heroArtisticTitle, host.heroMetaRow, host.heroDescTv
            )
            for (tv in textViews) {
                if (tv == null) continue
                tv.animate().cancel()
                tv.alpha = if (isPreview) 0.35f else 1f
                tv.translationX = offsetPx
                tv.animate()
                    .alpha(1f)
                    .translationX(0f)
                    .setDuration(if (isPreview) 190L else 120L)
                    .setInterpolator(MotionTokens.createDecelerateInterpolator())
                    .start()
            }
        }

        val heroTargetW = a.windowWidth()
        val heroTargetH = if (host.fullBleedTvHero && host.heroBackdropStageHeightPx > 0) {
            host.heroBackdropStageHeightPx
        } else if (host.curatedHeroHeightPx > 0) {
            host.curatedHeroHeightPx
        } else {
            a.dp(256f)
        }
        val heroTicket = host.ticket
        val reqToken = ++host.heroImageToken[0]
        host.pendingHeroLoad?.let {
            a.ui.removeCallbacks(it)
            host.pendingHeroLoad = null
        }
        host.pendingHeroPrewarm?.let {
            a.ui.removeCallbacks(it)
            host.pendingHeroPrewarm = null
        }
        val targetArt = host.heroArt
        val targetPlaceholder = host.heroAmbientPlaceholder
        val targetTitle = host.heroArtisticTitle
        if (host.composeBridge.isMounted()) return
        val loadHeroNow = Runnable {
            if (!host.active() || host.composeBridge.isMounted() ||
                heroTicket != host.ticket ||
                reqToken != host.heroImageToken[0] ||
                a.current == null ||
                !a.current!!.home ||
                host.hasModalDialogOpen()
            ) return@Runnable
            if (targetArt == null) return@Runnable
            ImmersivePoster.loadOfficialLandscapeInto(
                a,
                item,
                targetArt,
                host.heroImageToken,
                reqToken,
                heroTargetW,
                heroTargetH,
                object : ImmersivePoster.HeroArtworkCallback {
                    override fun onHeroColors(c0: Int, c1: Int) {
                        if (!host.active() ||
                            heroTicket != host.ticket ||
                            reqToken != host.heroImageToken[0]
                        ) return
                        var effC0 = c0
                        var effC1 = c1
                        val curBmp = targetArt?.currentBitmap()
                        if (curBmp != null && !curBmp.isRecycled) {
                            val sampled = sampleHeroBottomEdgeCached(curBmp)
                            if (sampled != null) {
                                effC0 = sampled[0]
                                effC1 = sampled[1]
                            }
                        }
                        host.lastHeroAmbientC0 = effC0
                        host.lastHeroAmbientC1 = effC1
                        targetPlaceholder?.setColors(effC0, effC1)
                        val ambient = host.ambient
                        if (ambient != null && !host.hasModalDialogOpen()) {
                            val sy = a.scroll?.scrollY ?: 0
                            val allowHeroColor = if (host.fullBleedTvHero) {
                                !shouldAllowCardAmbientFollow(true, sy, host.heroBackdropStageHeightPx)
                            } else {
                                sy < heroTargetH / 3
                            }
                            if (allowHeroColor) {
                                ambient.followHeroColors(effC0, effC1)
                            }
                        }
                    }

                    override fun onHeroLogo(logoUrl: String?) {
                        if (host.active() &&
                            heroTicket == host.ticket &&
                            reqToken == host.heroImageToken[0] &&
                            targetTitle != null &&
                            !logoUrl.isNullOrEmpty()
                        ) {
                            targetTitle.updateLogoUrl(logoUrl)
                        }
                    }
                }
            )
        }
        // Paint the new title and indicator first. A newer input can supersede this lookup.
        host.pendingHeroLoad = loadHeroNow
        a.ui.post(loadHeroNow)
        if (carouselForPrewarm != null && carouselForPrewarm.size > 1 && carouselIdx >= 0) {
            val size = carouselForPrewarm.size
            val direction = if (slideDir < 0) -1 else 1
            val nextHero = carouselForPrewarm[(carouselIdx + direction + size) % size]
            val prewarm = Runnable {
                if (!host.active() ||
                    heroTicket != host.ticket ||
                    reqToken != host.heroImageToken[0] ||
                    a.current == null ||
                    !a.current!!.home ||
                    host.hasModalDialogOpen()
                ) return@Runnable
                if (!host.navigationBusy && heroVisibleForArtwork(false)) {
                    ImmersivePoster.prewarmArtworkAndLogo(a, nextHero, heroTargetW, heroTargetH)
                }
            }
            host.pendingHeroPrewarm = prewarm
            a.ui.postDelayed(prewarm, 420L)
        }
    }

    private fun updateHeroDots(index: Int, count: Int) {
        val dotsRow = host.heroDotsRow ?: return
        if (dotsRow.childCount != count) {
            dotsRow.removeAllViews()
            for (i in 0 until count) {
                val dot = View(a).apply {
                    background = a.bg(0x58ffffff, 999f)
                }
                val lp = LinearLayout.LayoutParams(a.dp(6f), a.dp(5f))
                if (i > 0) lp.leftMargin = a.dp(5f)
                dotsRow.addView(dot, lp)
            }
        }
        for (i in 0 until count) {
            val dot = dotsRow.getChildAt(i)
            val selected = i == index
            if (dot.isSelected == selected) continue
            dot.isSelected = selected
            dot.background = a.bg(if (selected) 0xffffffff.toInt() else 0x58ffffff, 999f)
            val lp = dot.layoutParams as LinearLayout.LayoutParams
            lp.width = a.dp(if (selected) 20f else 6f)
            dot.layoutParams = lp
        }
    }

    private fun buildCuratedHeroCard(heroList: List<Cms.Video>): View {
        val density = Math.max(0.5f, a.resources.displayMetrics.density)
        val winHDp = Math.round(a.windowHeight() / density)
        val tvTopBar = a.homeDock != null && a.homeDock!!.tvTopLabeled
        val heroHeightDp = computeCuratedHeroHeightDp(winHDp, host.fullBleedTvHero, tvTopBar)
        host.curatedHeroHeightPx = if (host.fullBleedTvHero) a.dp(heroHeightDp.toFloat()) else 0

        val hero = FrameLayout(a).apply {
            tag = "home-curated-hero"
        }
        if (!host.fullBleedTvHero) {
            detachBackdropStageFromRoot()
            hero.clipToOutline = true
            val fallbackBg = GradientDrawable().apply {
                setColor(0xff16161a.toInt())
                cornerRadius = a.dp(20f).toFloat()
            }
            hero.background = fallbackBg

            val artLayer = KinoHeroBackdropStageView(a, false).apply {
                clipToOutline = true
            }
            hero.addView(artLayer, FrameLayout.LayoutParams(-1, -1))

            val placeholder = KinoHeroAmbientPlaceholderView(a)
            artLayer.addView(placeholder, FrameLayout.LayoutParams(-1, -1))

            val cover = KinoHeroCoverImageView(
                a,
                a.reduced,
                HomeScreen.HERO_CROSSFADE_DURATION_MS,
                MotionTokens.createDecelerateInterpolator()
            ).apply {
                tag = "home-hero-cover"
                setBitmapListener { fadeOutHeroPlaceholder() }
            }
            artLayer.addView(cover, FrameLayout.LayoutParams(-1, -1))

            val scrim = KinoHeroFeatherScrimView(a)
            artLayer.addView(scrim, FrameLayout.LayoutParams(-1, -1))

            host.heroAmbientPlaceholder = placeholder
            host.heroArt = cover
            host.heroFeatherScrim = scrim
        } else {
            hero.background = null
            val stageHeightDp = computeImmersiveBackdropStageHeightDp(winHDp)
            mountOrReuseFullBleedBackdropStage(a.dp(stageHeightDp.toFloat()))
        }
        hero.layoutParams = LinearLayout.LayoutParams(-1, a.dp(heroHeightDp.toFloat()))

        val info = a.vertical().apply {
            background = null
            gravity = Gravity.BOTTOM or Gravity.START
            setPadding(
                if (host.fullBleedTvHero) host.tvContentLeftPadPx else a.dp(30f),
                a.dp(if (host.fullBleedTvHero) (if (tvTopBar) 70f else 24f) else 20f),
                if (host.fullBleedTvHero) host.tvContentRightPadPx else a.dp(30f),
                a.dp(if (host.fullBleedTvHero) 26f else 20f)
            )
            clipChildren = false
            clipToPadding = false
        }

        val initialHero = if (heroList.isEmpty()) {
            null
        } else {
            heroList[Math.max(0, Math.min(heroList.size - 1, host.curatedHeroIndex))]
        }
        val eyebrow = a.text(TvCuratedHome.heroEyebrowFor(initialHero), 12f, 0xdcf5f5f8.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
            UiCompat.setShadowLayer(this, a.dp(6f).toFloat(), 0f, a.dp(1f).toFloat(), 0xb0000000.toInt())
        }
        info.addView(eyebrow)
        a.gap(info, 5)

        val compactHero = host.fullBleedTvHero && winHDp <= 470
        val logoMaxW = if (host.fullBleedTvHero) (if (compactHero) 400 else 480) else 360
        val logoMaxH = if (host.fullBleedTvHero) (if (compactHero) 54 else 96) else 54
        val textMaxH = if (host.fullBleedTvHero) (if (compactHero) 64 else 96) else 64
        val artisticTitle = TvArtisticTitleView(a).apply {
            tag = "home-hero-title"
            setAnimateLogoArrival(false)
            setCompactMode(compactHero)
            setBaseTextSizeSp(if (host.fullBleedTvHero) (if (compactHero) 30f else 38f) else 26f)
            setMaxTextWidthPx(a.dp(580f))
            setMaxLogoBoundsDp(logoMaxW, logoMaxH)
            setMaxTextHeightDp(textMaxH)
        }
        info.addView(artisticTitle, LinearLayout.LayoutParams(a.dp(580f), -2))
        a.gap(info, 6)

        val metaRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val metaTv = a.text("", 14f, 0xe8eeeef1.toInt()).apply {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            UiCompat.setShadowLayer(this, a.dp(6f).toFloat(), 0f, a.dp(1f).toFloat(), 0xaa000000.toInt())
        }
        metaRow.addView(metaTv)

        val scorePill = a.text("", 12f, 0xff16161a.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
            isSingleLine = true
            setPadding(a.dp(9f), a.dp(2.5f), a.dp(9f), a.dp(2.5f))
            background = a.bg(0xf2f5f5f7.toInt(), 8f)
        }
        val scoreLp = LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = a.dp(10f)
        }
        metaRow.addView(scorePill, scoreLp)
        info.addView(metaRow, LinearLayout.LayoutParams(-2, -2))
        a.gap(info, 6)

        val descTv = a.text("", 13.5f, 0xd8e6e6e9.toInt()).apply {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setLineSpacing(a.dp(2f).toFloat(), 1.05f)
            UiCompat.setShadowLayer(this, a.dp(6f).toFloat(), 0f, a.dp(1f).toFloat(), 0xa8000000.toInt())
        }
        info.addView(descTv, LinearLayout.LayoutParams(a.dp(520f), -2))
        a.gap(info, 12)

        val actionRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
        }

        val playBtn = a.text("详情", 15f, 0xfff5f5f7.toInt()).apply {
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(a.dp(34f), 0, a.dp(34f), 0)
            host.focusable(this, "home-curated-hero-play")
            background = TvV17Surface.rounded(
                0x701e1e22, a.dp(22f).toFloat(), 0x66ffffff, Math.max(1, a.dp(1.25f))
            )
            setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    this,
                    f,
                    0x701e1e22,
                    0xffffffff.toInt(),
                    999,
                    0xfff5f5f7.toInt(),
                    0xff0e0e11.toInt(),
                    false,
                    1.055f
                )
                if (f) {
                    cancelHeroPreview()
                    restoreCuratedHeroItem(host.heroPreviewActive)
                }
            }
        }
        actionRow.addView(playBtn, LinearLayout.LayoutParams(-2, a.dp(44f)))

        val dotsRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val dotsLp = LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = a.dp(18f)
        }
        actionRow.addView(dotsRow, dotsLp)

        val swipeHint = a.text("◀ ▶ 切换热门", 11.5f, 0xaaeeeef1.toInt())
        val shLp = LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = a.dp(14f)
        }
        actionRow.addView(swipeHint, shLp)

        info.addView(actionRow, LinearLayout.LayoutParams(-2, -2))
        hero.addView(info, FrameLayout.LayoutParams(-1, -1))

        val syncHeroLeftEdge = Runnable {
            val tvLeftDock = a.homeDock != null && a.homeDock!!.tvLeft
            if (tvLeftDock && host.curatedHeroIndex <= 0) {
                a.homeDock!!.leftEdge(playBtn, false)
            } else {
                playBtn.nextFocusLeftId = View.NO_ID
            }
            swipeHint.text = if (tvLeftDock && host.curatedHeroIndex <= 0) "◀ 导航  ·  ▶ 切换热门" else "◀ ▶ 切换热门"
        }

        host.heroEyebrowView = eyebrow
        host.heroArtisticTitle = artisticTitle
        host.heroMetaRow = metaRow
        host.heroMetaTv = metaTv
        host.heroScorePill = scorePill
        host.heroDescTv = descTv
        host.heroDotsRow = dotsRow
        host.heroSwipeHint = swipeHint
        host.heroSyncLeftEdge = syncHeroLeftEdge
        host.activeHeroList = heroList
        host.activeHeroDisplayKey = ""
        host.heroPreviewActive = false

        val lastBoundHeroIdx = intArrayOf(-1)
        val lastSlideDir = intArrayOf(1)
        val lastHeroKeyTime = LongArray(1)
        val bindHero = Runnable {
            if (heroList.isEmpty()) return@Runnable
            val idx = Math.max(0, Math.min(heroList.size - 1, host.curatedHeroIndex))
            val switchingHero = (lastBoundHeroIdx[0] >= 0 && lastBoundHeroIdx[0] != idx) ||
                host.heroPreviewActive
            lastBoundHeroIdx[0] = idx
            host.curatedHeroIndex = idx
            val heroItem = heroList[idx]
            bindHeroDisplay(
                heroItem,
                TvCuratedHome.heroEyebrowFor(heroItem),
                false,
                switchingHero,
                lastSlideDir[0],
                heroList,
                idx
            )
        }

        playBtn.setOnClickListener {
            if (heroList.isEmpty()) return@setOnClickListener
            val idx = Math.max(0, Math.min(heroList.size - 1, host.curatedHeroIndex))
            host.openCuratedCard(heroList[idx])
        }
        playBtn.setOnKeyListener { _, keyCode, ev ->
            if (ev.action == KeyEvent.ACTION_DOWN &&
                keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                a.homeDock != null &&
                a.homeDock!!.tvTopLabeled &&
                a.useTopDock()
            ) {
                a.homeDock!!.revealTopBarFromUp()
                return@setOnKeyListener true
            }
            if (ev.action == KeyEvent.ACTION_DOWN &&
                heroList.size > 1 &&
                (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
            ) {
                val tvLeftDock = a.homeDock != null && a.homeDock!!.tvLeft
                val now = ev.eventTime
                if (!acceptHeroRepeat(ev.repeatCount, now - lastHeroKeyTime[0])) {
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    val next = resolveCuratedHeroLeftIndex(
                        tvLeftDock, host.curatedHeroIndex, heroList.size
                    )
                    if (next < 0) return@setOnKeyListener false
                    host.curatedHeroIndex = next
                    lastSlideDir[0] = -1
                } else {
                    host.curatedHeroIndex = (host.curatedHeroIndex + 1) % heroList.size
                    lastSlideDir[0] = 1
                }
                cancelHeroPreview()
                lastHeroKeyTime[0] = now
                bindHero.run()
                return@setOnKeyListener true
            }
            false
        }

        val dragStart = FloatArray(2)
        host.heroArt?.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragStart[0] = event.x
                    dragStart[1] = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - dragStart[0]
                    val dy = event.y - dragStart[1]
                    if (Math.abs(dx) >= a.dp(44f) &&
                        Math.abs(dx) > Math.abs(dy) &&
                        heroList.size > 1
                    ) {
                        lastSlideDir[0] = if (dx < 0) 1 else -1
                        host.curatedHeroIndex =
                            (host.curatedHeroIndex + lastSlideDir[0] + heroList.size) % heroList.size
                        bindHero.run()
                    }
                    true
                }
                else -> true
            }
        }
        host.curatedHeroBtn = playBtn
        bindHero.run()
        return hero
    }

    private fun buildCuratedShelf(
        parent: LinearLayout,
        headingText: String,
        tagPrefix: String,
        items: List<Cms.Video>,
        outCards: MutableList<View>,
        firstShelf: Boolean,
        embeddedRight: Boolean = false
    ) {
        val header = a.row().apply {
            minimumHeight = a.dp(26f)
            gravity = Gravity.CENTER_VERTICAL
            val headerLeftPad = if (embeddedRight) a.dp(8f) else host.tvContentLeftPadPx
            if (host.fullBleedTvHero) {
                setPadding(headerLeftPad, 0, host.tvContentRightPadPx, 0)
            } else if (embeddedRight) {
                setPadding(headerLeftPad, 0, 0, 0)
            }
        }
        val h = a.text(headingText, 18.5f, MainActivity.WHITE).apply {
            setTypeface(null, Typeface.BOLD)
            host.single(this)
        }
        header.addView(h)
        val sub = a.text("  ·  点击查看详情与片源", 12f, 0x99eeeef1.toInt()).apply {
            host.single(this)
        }
        header.addView(sub)
        parent.addView(header, LinearLayout.LayoutParams(-1, -2))
        a.gap(parent, 10)

        val shelfOverscanPx = a.dp(48f)
        val shelfRange = intArrayOf(Int.MIN_VALUE, Int.MIN_VALUE)
        val stripRef = arrayOfNulls<LinearLayout>(1)
        val hsv = object : HomeScreen.CuratedShelfViewport(a) {
            override fun computeScrollDeltaToGetChildRectOnScreen(rect: Rect): Int = 0

            override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
                super.onScrollChanged(l, t, oldl, oldt)
                val s = stripRef[0]
                if (l == oldl || s == null || width <= 0) return
                host.beginNavigation()
                val visLeft = l - shelfOverscanPx
                val visRight = l + width + shelfOverscanPx
                var first = -1
                var last = -1
                for (i in 0 until s.childCount) {
                    val c = s.getChildAt(i)
                    if (c.visibility == View.GONE) continue
                    if (c.right < visLeft || c.left > visRight) continue
                    if (first < 0) first = i
                    last = i
                }
                if (first != shelfRange[0] || last != shelfRange[1]) {
                    shelfRange[0] = first
                    shelfRange[1] = last
                    s.invalidate()
                    host.resumeVisibleMissingPosters(s)
                }
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipChildren = false
            clipToPadding = false
            isFocusable = false
        }

        val leftPad = if (embeddedRight) {
            a.dp(8f)
        } else if (host.fullBleedTvHero) {
            host.tvContentLeftPadPx
        } else {
            a.dp(2f)
        }
        val strip = object : LinearLayout(a) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                super.onLayout(changed, l, t, r, b)
                shelfRange[0] = Int.MIN_VALUE
                shelfRange[1] = Int.MIN_VALUE
            }

            override fun dispatchDraw(canvas: Canvas) {
                val vw = hsv.width
                if (vw <= 0) {
                    super.dispatchDraw(canvas)
                    return
                }
                val sx = hsv.scrollX
                val visLeft = sx - shelfOverscanPx
                val visRight = sx + vw + shelfOverscanPx
                val drawTime = drawingTime
                var first = -1
                var last = -1
                for (i in 0 until childCount) {
                    val c = getChildAt(i)
                    if (c.visibility == View.GONE) continue
                    if (c.right < visLeft || c.left > visRight) continue
                    if (first < 0) first = i
                    last = i
                    drawChild(canvas, c, drawTime)
                }
                shelfRange[0] = first
                shelfRange[1] = last
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(
                leftPad,
                a.dp(8f),
                if (host.fullBleedTvHero) host.tvContentRightPadPx else a.dp(12f),
                a.dp(10f)
            )
        }
        stripRef[0] = strip
        hsv.addView(strip, FrameLayout.LayoutParams(-2, -2))
        parent.addView(hsv, LinearLayout.LayoutParams(-1, -2))

        val plannedScrollX = intArrayOf(0)
        val shelfScrollSpring = MotionSpring(0f, 18.5f, 0.35f)
        val shelfScrollStep = arrayOfNulls<MotionLoop.Step>(1)
        hsv.holdPosition = Runnable {
            shelfScrollStep[0]?.let {
                MotionLoop.remove(it)
                shelfScrollStep[0] = null
            }
            plannedScrollX[0] = hsv.scrollX
            shelfScrollSpring.snap(plannedScrollX[0].toFloat())
        }
        strip.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                shelfScrollStep[0]?.let {
                    MotionLoop.remove(it)
                    shelfScrollStep[0] = null
                }
            }
        })
        val cardW = Math.max(122, Math.min(156, host.posterWidth))
        val cardWPx = a.dp(cardW.toFloat())
        val cardHPx = a.dp(cardW * 1.46f)
        val count = Math.min(14, items.size)
        val initialHero = firstShelf &&
            !a.layoutReady &&
            host.curatedHeroBtn != null &&
            a.current != null &&
            (a.current!!.focus == null || a.current!!.focus == "home-curated-hero-play")
        val initialCount = initialDramaCards(count, initialHero, a.windowWidth(), cardWPx)
        val cardBuilder = ShelfCardBuilder { i ->
            val itemIdx = i
            val item = items[i]
            val card = a.vertical().apply {
                TvV17PosterCard.padHomePoster(a, this, cardWPx, cardHPx)
                gravity = Gravity.CENTER_HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }

            val artWrap = FrameLayout(a)
            val art = host.AmbientPoster()
            art.curatedItem = item
            TvV17PosterCard.artwork(a, art)
            artWrap.addView(art, FrameLayout.LayoutParams(cardWPx, cardHPx))
            TvV17PosterCard.attachDoubanBadge(a, artWrap, item)
            card.addView(artWrap, LinearLayout.LayoutParams(cardWPx, cardHPx))
            val curScrollY = a.scroll?.scrollY ?: 0
            if (shouldEagerLoadCuratedCard(a.isTvDevice(), curScrollY, firstShelf, i)) {
                art.requestCuratedArt()
            }

            val name = a.text(item.title, 13f, 0xffd6d6d9.toInt()).apply {
                host.single(this)
                setPadding(a.dp(2f), a.dp(7f), a.dp(2f), 0)
            }
            card.addView(name, LinearLayout.LayoutParams(-1, a.dp(26f)))

            host.focusable(card, "$tagPrefix:$i")
            TvV17PosterCard.focus(a, card, name, false)
            card.contentDescription = item.title
            card.setOnClickListener { host.openCuratedCard(item) }
            val prewarmNearby = Runnable {
                if (!host.active() || !card.hasFocus()) return@Runnable
                for (iNext in itemIdx + 1 until Math.min(count, itemIdx + 3)) {
                    val next = items[iNext]
                    if (next.poster != null) {
                        ImageLoader.preloadDiskCachedPoster(
                            a,
                            next.poster,
                            TvV17PosterCard.focusedArtPixels(cardWPx),
                            TvV17PosterCard.focusedArtPixels(cardHPx)
                        )
                    }
                }
            }
            card.setOnFocusChangeListener { v, f ->
                TvV17PosterCard.focus(a, card, name, f)
                v.removeCallbacks(prewarmNearby)
                if (f) {
                    if (itemIdx >= initialCount - 2) hsv.completePendingCards()
                    art.requestFocusedCuratedArt()
                    maybeFollowCardAmbient(art)
                    scheduleHeroPreview(v, item, headingText, false)
                    if (host.navigationBusy) host.finishFocusedWork(v, prewarmNearby)
                    else v.postDelayed(prewarmNearby, HomeScreen.HERO_FOCUS_DEBOUNCE_MS)
                } else if (host.heroPreviewAnchorView === v) {
                    cancelHeroPreview()
                }
                if (f && host.crossShelfTarget !== v) {
                    val stepPx = if (strip.childCount >= 2 &&
                        strip.getChildAt(1).left > strip.getChildAt(0).left
                    ) {
                        strip.getChildAt(1).left - strip.getChildAt(0).left
                    } else {
                        v.width + a.dp(16f)
                    }
                    val maxScroll = Math.max(0, strip.width - hsv.width)
                    val refScroll = if (maxScroll == 0) 0 else Math.min(plannedScrollX[0], maxScroll)
                    val targetX = computeShelfScrollX(refScroll, v.left, stepPx, leftPad, maxScroll)
                    if (targetX != plannedScrollX[0] || shelfScrollStep[0] != null) {
                        plannedScrollX[0] = targetX
                        if (a.reduced) {
                            shelfScrollStep[0]?.let {
                                MotionLoop.remove(it)
                                shelfScrollStep[0] = null
                            }
                            shelfScrollSpring.snap(targetX.toFloat())
                            hsv.scrollTo(targetX, 0)
                        } else {
                            if (shelfScrollStep[0] == null) {
                                shelfScrollSpring.snap(hsv.scrollX.toFloat())
                            }
                            shelfScrollSpring.target(targetX.toFloat())
                            if (shelfScrollStep[0] == null && shelfScrollSpring.step(0f)) {
                                shelfScrollStep[0] = MotionLoop.Step { dt ->
                                    if (!hsv.isAttachedToWindow) {
                                        shelfScrollStep[0] = null
                                        return@Step false
                                    }
                                    val moving = shelfScrollSpring.step(dt)
                                    hsv.scrollTo(
                                        Math.max(
                                            0,
                                            Math.min(
                                                Math.max(0, strip.width - hsv.width),
                                                Math.round(shelfScrollSpring.value)
                                            )
                                        ),
                                        0
                                    )
                                    if (!moving) shelfScrollStep[0] = null
                                    moving
                                }
                                shelfScrollStep[0]?.let { MotionLoop.add(it) }
                            }
                        }
                    }
                }
            }
            val ambientWanted = host.ambient?.wanted
            if (i == 0 && host.ambient != null &&
                (ambientWanted == null || !ambientWanted.isAttachedToWindow)
            ) {
                maybeFollowCardAmbient(art)
            }
            val lp = LinearLayout.LayoutParams(-2, -2)
            if (i + 1 < count) lp.rightMargin = a.dp(16f)
            strip.addView(card, lp)
            outCards.add(card)
        }
        for (i in 0 until initialCount) cardBuilder.append(i)
        if (initialCount < count) {
            hsv.pendingCards = Runnable {
                if (!host.active() ||
                    !hsv.isAttachedToWindow ||
                    a.current == null ||
                    !a.current!!.home ||
                    a.current!!.retainedHome !== host
                ) return@Runnable
                for (i in initialCount until count) cardBuilder.append(i)
                host.wireNavigation()
            }
            afterFirstDraw(hsv) {
                if (hsv.isAttachedToWindow &&
                    host.active() &&
                    a.current != null &&
                    a.current!!.retainedHome === host
                ) {
                    hsv.completePendingCards()
                }
            }
        }
        hsv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (host.active()) host.resumeVisibleMissingPosters(strip)
        }
        if (a.isTvDevice() && (a.scroll == null || a.scroll!!.scrollY == 0)) {
            val shelfTicket = host.ticket
            val hydrateTask = Runnable {
                if (!host.active() ||
                    shelfTicket != host.ticket ||
                    a.current == null ||
                    !a.current!!.home ||
                    host.hasModalDialogOpen()
                ) return@Runnable
                host.resumeVisibleMissingPosters(strip)
            }
            val hydrateDelay = curatedShelfHydrateDelayMs(firstShelf)
            if (hydrateDelay <= 0L) {
                strip.post(hydrateTask)
            } else {
                a.ui.postDelayed(hydrateTask, hydrateDelay)
            }
        }
    }

    companion object {
        @JvmStatic
        fun initialDramaCards(
            count: Int,
            initialHero: Boolean,
            viewportWidth: Int,
            cardWidth: Int
        ): Int = KinoHomeCuratedLayoutAndMetaSupport.initialDramaCards(
            count, initialHero, viewportWidth, cardWidth
        )

        @JvmStatic
        fun deferStartupMovieShelf(
            cold: Boolean,
            firstRowPresent: Boolean,
            abovePx: Int,
            viewportHeight: Int,
            savedFocus: String?
        ): Boolean = KinoHomeCuratedLayoutAndMetaSupport.deferStartupMovieShelf(
            cold, firstRowPresent, abovePx, viewportHeight, savedFocus
        )

        @JvmStatic
        @JvmOverloads
        fun selectCuratedRecentHistory(
            all: List<WatchHistory.Entry>?,
            privateMode: Boolean,
            maxCount: Int = 2
        ): List<WatchHistory.Entry> =
            KinoHomeCuratedLayoutAndMetaSupport.selectCuratedRecentHistory(all, privateMode, maxCount)

        @JvmStatic
        fun formatCuratedHistoryBadge(e: WatchHistory.Entry?): String =
            KinoHomeCuratedLayoutAndMetaSupport.formatCuratedHistoryBadge(e)

        @JvmStatic
        fun buildCuratedHistorySignature(entries: List<WatchHistory.Entry>?): String =
            KinoHomeCuratedLayoutAndMetaSupport.buildCuratedHistorySignature(entries)

        @JvmStatic
        fun computeCuratedHeroHeightDp(
            winHDp: Int,
            fullBleedTvHero: Boolean,
            tvTopBar: Boolean
        ): Int = KinoHomeCuratedLayoutAndMetaSupport.computeCuratedHeroHeightDp(
            winHDp, fullBleedTvHero, tvTopBar
        )

        @JvmStatic
        fun computeImmersiveBackdropStageHeightDp(winHDp: Int): Int =
            KinoHomeCuratedLayoutAndMetaSupport.computeImmersiveBackdropStageHeightDp(winHDp)

        @JvmStatic
        fun computeBottomFeatherAlpha(yNorm: Float): Float =
            KinoHeroBackdropStageView.computeBottomFeatherAlpha(yNorm)

        @JvmStatic
        fun shouldAllowCardAmbientFollow(
            fullBleedTvHero: Boolean,
            scrollY: Int,
            stageHeightPx: Int
        ): Boolean = KinoHomeCuratedLayoutAndMetaSupport.shouldAllowCardAmbientFollow(
            fullBleedTvHero, scrollY, stageHeightPx
        )

        @JvmStatic
        fun computeBackdropScrollAlpha(scrollY: Int, stageHeightPx: Int): Float =
            KinoHomeCuratedLayoutAndMetaSupport.computeBackdropScrollAlpha(scrollY, stageHeightPx)

        @JvmStatic
        fun computeBackdropParallaxY(scrollY: Int, stageHeightPx: Int): Float =
            KinoHomeCuratedLayoutAndMetaSupport.computeBackdropParallaxY(scrollY, stageHeightPx)

        @JvmStatic
        fun estimateCuratedHeroMaxInfoHeightDp(
            winHDp: Int,
            fullBleedTvHero: Boolean
        ): Int = KinoHomeCuratedLayoutAndMetaSupport.estimateCuratedHeroMaxInfoHeightDp(
            winHDp, fullBleedTvHero
        )

        @JvmStatic
        fun heroVisibleForArtwork(
            scrollY: Int,
            height: Int,
            topLibraryRow: Boolean
        ): Boolean = KinoHomeCuratedLayoutAndMetaSupport.heroVisibleForArtwork(
            scrollY, height, topLibraryRow
        )

        private fun buildHeroDisplayKey(item: Cms.Video?, eyebrowText: String?): String {
            if (item == null) return ""
            return "${eyebrowText ?: ""}|${item.id ?: ""}|${item.title ?: ""}|${item.year ?: ""}"
        }

        @JvmStatic
        fun resolveCuratedHeroLeftIndex(
            tvLeftDock: Boolean,
            currentIndex: Int,
            heroCount: Int
        ): Int = KinoHomeCuratedLayoutAndMetaSupport.resolveCuratedHeroLeftIndex(
            tvLeftDock, currentIndex, heroCount
        )

        @JvmStatic
        fun formatCuratedHeroMeta(item: Cms.Video?): String =
            KinoHomeCuratedLayoutAndMetaSupport.formatCuratedHeroMeta(item)

        @JvmStatic
        fun formatCuratedHeroSummary(item: Cms.Video?): String =
            KinoHomeCuratedLayoutAndMetaSupport.formatCuratedHeroSummary(item)

        @JvmStatic
        fun computeShelfScrollX(
            currentScrollX: Int,
            cardLeft: Int,
            slotStepPx: Int,
            leftMarginPx: Int,
            maxScrollX: Int
        ): Int = KinoHomeCuratedLayoutAndMetaSupport.computeShelfScrollX(
            currentScrollX, cardLeft, slotStepPx, leftMarginPx, maxScrollX
        )

        @JvmStatic
        fun curatedCatalogRefreshDelayMs(live: Boolean, stale: Boolean): Long = 0L

        @JvmStatic
        fun acceptHeroRepeat(repeatCount: Int, elapsedMs: Long): Boolean =
            KinoHomeCuratedLayoutAndMetaSupport.acceptHeroRepeat(repeatCount, elapsedMs)

        @JvmStatic
        fun carouselHandlesKey(
            key: Int,
            count: Int,
            index: Int,
            leftDock: Boolean
        ): Boolean = KinoHomeCuratedLayoutAndMetaSupport.carouselHandlesKey(
            key, count, index, leftDock
        )

        @JvmStatic
        fun shouldEagerLoadCuratedCard(
            tvDevice: Boolean,
            scrollY: Int,
            firstShelf: Boolean,
            cardIndex: Int
        ): Boolean = KinoHomeCuratedLayoutAndMetaSupport.shouldEagerLoadCuratedCard(
            tvDevice, scrollY, firstShelf, cardIndex
        )

        @JvmStatic
        fun curatedShelfHydrateDelayMs(firstShelf: Boolean): Long = 0L
    }
}
