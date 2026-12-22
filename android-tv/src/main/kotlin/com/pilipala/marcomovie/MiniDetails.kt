// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Immersive live-video backdrop shallow detail overlay when pressing Back during TV playback.
 */
internal class MiniDetails(host: MainActivity) {
    @JvmField val a: MainActivity = host
    @JvmField val page: FrameLayout
    @JvmField val list: TvScrollView
    @JvmField val content: LinearLayout
    @JvmField val topBar: LinearLayout
    @JvmField val hit: View
    @JvmField val controls: PlaybackControls = a.playbackControls!!

    init {
        if (a.playerChrome != null && a.playerChrome!!.startSpecBanner != null) {
            a.playerChrome!!.startSpecBanner.setMiniModeSuppressed(true)
        }
        val video = controls.video
        val site = controls.site

        UiCompat.setClipToOutline(a.playbackLayer, false)
        a.playbackLayer!!.setBackgroundColor(Color.BLACK)
        a.playbackLayer!!.layoutParams = FrameLayout.LayoutParams(-1, -1)

        page = FrameLayout(a)
        page.tag = "mini-details"
        page.clipChildren = false
        page.clipToPadding = false
        page.setBackgroundColor(Color.TRANSPARENT)

        val scrim = LiveVideoScrimView()
        page.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        val cover = ImmersivePoster(a, "mini-cover")
        cover.immersiveMode = true
        val coverSize = FrameLayout.LayoutParams(a.dp(260f), a.dp(390f), Gravity.TOP or Gravity.LEFT)
        coverSize.leftMargin = -a.dp(260f)
        page.addView(cover, coverSize)
        if (video != null) {
            cover.load(video.poster, video.title, video.year, video.actor, video.director, false)
        }

        val density = a.resources.displayMetrics.density
        val initialClearancePx = computeTopBarClearancePx(0, density)

        list = TvScrollView(a)
        list.isFillViewport = true
        list.clipChildren = true
        list.clipToPadding = true
        list.isVerticalScrollBarEnabled = false
        val scrimScrollSync = ViewTreeObserver.OnScrollChangedListener { scrim.setScrollOffset(list.scrollY) }
        list.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnScrollChangedListener(scrimScrollSync)
                        vto.addOnScrollChangedListener(scrimScrollSync)
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnScrollChangedListener(scrimScrollSync)
                    }
                }
            },
        )
        try {
            val initVto = list.viewTreeObserver
            if (initVto != null && initVto.isAlive) {
                initVto.addOnScrollChangedListener(scrimScrollSync)
            }
        } catch (_: Throwable) {
        }
        val listLp = FrameLayout.LayoutParams(-1, -1)
        listLp.topMargin = initialClearancePx
        page.addView(list, listLp)

        content = a.vertical()
        content.clipChildren = false
        content.clipToPadding = false
        list.addView(content, FrameLayout.LayoutParams(-1, -2))

        val topBarScrim = View(a)
        topBarScrim.isFocusable = false
        topBarScrim.isClickable = false
        topBarScrim.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        topBarScrim.background =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xb80e0e11.toInt(), 0x5c0e0e11, 0x000e0e11),
            )
        val topScrimLp = FrameLayout.LayoutParams(-1, initialClearancePx + a.dp(18f), Gravity.TOP)
        page.addView(topBarScrim, topScrimLp)

        topBar = a.row()
        topBar.tag = "mini-top-bar"
        topBar.clipChildren = false
        topBar.clipToPadding = false
        topBar.gravity = Gravity.CENTER_VERTICAL
        topBar.setPadding(a.dp(38f), a.dp(18f), a.dp(38f), a.dp(10f))

        val back = DetailScreen.glassNavButton(a, "退出播放", "mini-back", false) { a.onBackPressed() }
        back.id = View.generateViewId()
        back.minHeight = a.dp(40f)
        topBar.addView(back, LinearLayout.LayoutParams(-2, -2))

        val topSpacer = View(a)
        topBar.addView(topSpacer, LinearLayout.LayoutParams(0, 1, 1f))

        val initialFav =
            if (site != null && video != null && a.prefs != null) {
                Favorites.contains(a.prefs.getString(Prefs.FAVORITES, "[]"), site.key, video.id)
            } else {
                false
            }
        val favorite =
            DetailScreen.glassNavButton(
                a,
                if (initialFav) "已收藏" else "加入收藏",
                "mini-favorite",
                initialFav,
            ) {}
        favorite.id = View.generateViewId()
        back.nextFocusRightId = favorite.id
        favorite.nextFocusLeftId = back.id
        DetailScreen.bindFavoriteAction(a, site, video!!, favorite)
        favorite.minHeight = a.dp(40f)
        topBar.addView(favorite, LinearLayout.LayoutParams(-2, -2))
        page.addView(topBar, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        topBar.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val h = b - t
            if (h <= 0) return@addOnLayoutChangeListener
            val nextClearance = computeTopBarClearancePx(h, density)
            if (listLp.topMargin != nextClearance) {
                listLp.topMargin = nextClearance
                list.layoutParams = listLp
                topScrimLp.height = nextClearance + a.dp(18f)
                topBarScrim.layoutParams = topScrimLp
            }
        }
        val topBarFocusSync =
            ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                if ((newFocus === back || newFocus === favorite) && a.miniMode && list.isAttachedToWindow) {
                    list.moveTo(0)
                }
            }
        topBar.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.addOnGlobalFocusChangeListener(topBarFocusSync)
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnGlobalFocusChangeListener(topBarFocusSync)
                    }
                }
            },
        )

        val screenHeightDp = a.windowHeight() / density
        val topClearanceDp =
            max(TOP_BAR_CLEARANCE_DP, (initialClearancePx / max(1f, density)).roundToInt())
        val videoShowcaseDp = computeShowcaseHeightDp(screenHeightDp, topClearanceDp)
        val videoTouchZone = View(a)
        videoTouchZone.isFocusable = false
        videoTouchZone.setOnClickListener { a.expandPlayback() }
        content.addView(videoTouchZone, LinearLayout.LayoutParams(-1, a.dp((videoShowcaseDp).toFloat())))

        val hero = a.vertical()
        hero.gravity = Gravity.LEFT
        hero.clipChildren = false
        hero.clipToPadding = false
        val side = TvV17DetailScreen.heroSidePaddingDp(a.windowWidth() / density)
        hero.setPadding(a.dp((side).toFloat()), a.dp(4f), a.dp((side).toFloat()), a.dp(28f))
        content.addView(hero, LinearLayout.LayoutParams(-1, -2))

        val currentEpName =
            when {
                controls.resolved?.name != null -> controls.resolved!!.name
                a.activeEpisode?.name != null -> a.activeEpisode!!.name
                else -> ""
            }
        if (currentEpName.isNotEmpty()) {
            val liveBadge =
                a.text((if (a.playing) "正在播放 · " else "已暂停 · ") + currentEpName, 12f, 0xfff5f5f7.toInt())
            liveBadge.isSingleLine = true
            liveBadge.ellipsize = TextUtils.TruncateAt.END
            liveBadge.maxWidth = a.dp(620f)
            liveBadge.setPadding(a.dp(12f), a.dp(4f), a.dp(12f), a.dp(4f))
            val badgeBg = GradientDrawable()
            badgeBg.cornerRadius = a.dp(14f).toFloat()
            badgeBg.setColor(0xb816161a.toInt())
            badgeBg.setStroke(max(1, a.dp(1f)), 0x38ffffff)
            liveBadge.background = badgeBg
            val badgeLp = LinearLayout.LayoutParams(-2, -2)
            badgeLp.gravity = Gravity.LEFT
            badgeLp.bottomMargin = a.dp(6f)
            hero.addView(liveBadge, badgeLp)
        }

        val titleView = TvArtisticTitleView(a)
        titleView.tag = "mini-title"
        titleView.setCompactMode(true)
        titleView.setBaseTextSizeSp(28f)
        titleView.setMaxTextWidthPx(a.dp(620f))
        val initLogo = ImmersivePoster.peekResolvedLogoUrl(a, video)
        titleView.setTitleContent(
            video?.title,
            TvArtisticTitleView.extractEnglishSubtitle(video),
            video?.year,
            initLogo,
        )
        val titleLp = LinearLayout.LayoutParams(a.dp(620f), -2)
        titleLp.gravity = Gravity.LEFT
        hero.addView(titleView, titleLp)

        val metaRow = MediaBadgeView.createRow(a, "mini-meta-row", false)
        metaRow.setGapPx(a.dp(8f))
        val pills = DetailScreen.collectMetaPills(video!!)
        for (i in pills.indices) {
            val pill = DetailScreen.makeGlassMetaPill(a, pills[i])
            metaRow.addView(pill, LinearLayout.LayoutParams(-2, -2))
        }
        val miniSpecs = MediaBadgeView.extractForHero(a, video.remarks, a.activeLine, a.activeEpisode)
        if (miniSpecs != null) {
            val maxSpecs = min(4, miniSpecs.size)
            val badgeH = a.dp(22f)
            for (i in 0 until maxSpecs) {
                val sp = miniSpecs[i]
                var bv: View? = KinoObsidianBadges.createBadgeView(a, sp.id, badgeH)
                if (bv == null) bv = KinoObsidianBadges.createBadgeView(a, sp.label, badgeH)
                if (bv != null) {
                    metaRow.addView(bv, bv.layoutParams ?: LinearLayout.LayoutParams(-2, badgeH))
                }
            }
        }
        if (metaRow.childCount > 0) {
            val metaLp = LinearLayout.LayoutParams(-1, -2)
            metaLp.gravity = Gravity.LEFT
            metaLp.topMargin = a.dp(8f)
            hero.addView(metaRow, metaLp)
        }

        val ratingRow = buildUnifiedMiniRatingRow(a, video)
        val ratingLp = LinearLayout.LayoutParams(-1, -2)
        ratingLp.gravity = Gravity.LEFT
        ratingLp.topMargin = a.dp(6f)
        hero.addView(ratingRow, ratingLp)

        var synopsisBtn: Button? = null
        if (video != null && !video.description.isNullOrEmpty()) {
            val synopsisRow = a.vertical()
            synopsisRow.gravity = Gravity.LEFT
            val synopsis = a.text(video.description, 14f, 0xdcebebf5.toInt())
            synopsis.gravity = Gravity.LEFT
            synopsis.setLineSpacing(a.dp(2f).toFloat(), 1.06f)
            synopsis.maxLines = 2
            synopsis.ellipsize = TextUtils.TruncateAt.END
            synopsis.maxWidth = a.dp(760f)
            UiCompat.setShadowLayer(synopsis, a.dp(6f).toFloat(), 0f, a.dp(1f).toFloat(), 0x88000000.toInt())
            synopsisRow.addView(synopsis, LinearLayout.LayoutParams(-2, -2))

            val moreBtn =
                DetailScreen.glassNavButton(a, "展开完整简介与演职员 ›", "mini-synopsis", false) {
                    AppDialog.Builder(a)
                        .setTitle(video.title)
                        .setMessage(DetailScreen.buildFullSynopsisMessage(video))
                        .setPositiveButton("关闭", null)
                        .show()
                }
            moreBtn.id = View.generateViewId()
            moreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            moreBtn.minHeight = a.dp(28f)
            moreBtn.minimumHeight = a.dp(28f)
            moreBtn.setPadding(a.dp(12f), a.dp(3f), a.dp(12f), a.dp(3f))
            val moreLp = LinearLayout.LayoutParams(-2, a.dp(28f))
            moreLp.topMargin = a.dp(6f)
            synopsisRow.addView(moreBtn, moreLp)
            synopsisBtn = moreBtn

            val synLp = LinearLayout.LayoutParams(-2, -2)
            synLp.gravity = Gravity.LEFT
            synLp.topMargin = a.dp(8f)
            hero.addView(synopsisRow, synLp)
        }

        val actionRow = a.row()
        actionRow.gravity = Gravity.CENTER_VERTICAL
        actionRow.clipChildren = false
        actionRow.clipToPadding = false
        val actionRowLp = LinearLayout.LayoutParams(-1, -2)
        actionRowLp.topMargin = a.dp(14f)
        hero.addView(actionRow, actionRowLp)

        val expand = DetailScreen.heroPlayButton(a, "返回全屏播放", "mini-expand") { a.expandPlayback() }
        expand.id = View.generateViewId()
        expand.isSingleLine = true
        expand.ellipsize = TextUtils.TruncateAt.END
        expand.minWidth = a.dp(168f)
        expand.minimumWidth = a.dp(168f)
        expand.setPadding(a.dp(24f), 0, a.dp(24f), 0)
        actionRow.addView(expand, LinearLayout.LayoutParams(-2, a.dp(46f)))
        hit = expand

        val hasEpisodes = video?.lines != null && video.lines.isNotEmpty()
        val activeLineIdx = if (hasEpisodes) max(0, video!!.lines.indexOf(a.activeLine)) else 0
        val episodesBtn =
            DetailScreen.glassNavButton(
                a,
                TvDetailHost.buildEpisodesButtonLabel(video, activeLineIdx),
                TAG_EPISODES_TRIGGER,
                false,
            ) {
                if (video?.lines == null || video.lines.isEmpty()) {
                    a.toast("当前内容没有可选择的剧集")
                    return@glassNavButton
                }
                val curLineIdx = max(0, video.lines.indexOf(a.activeLine))
                val curLine = video.lines[curLineIdx]
                val epIdx =
                    if (curLine?.episodes == null) 0 else max(0, curLine.episodes.indexOf(a.activeEpisode))
                val epCount = curLine?.episodes?.size ?: 0
                val pageIdx =
                    EpisodeSelection.pageFor(
                        epIdx,
                        epCount,
                        a.prefs?.getBoolean(Prefs.EPISODES_DESCENDING, false) ?: false,
                    )
                TvDetailHost.showEpisodesDialog(a, site, video, curLineIdx, pageIdx, null)
            }
        episodesBtn.id = View.generateViewId()
        episodesBtn.visibility = if (hasEpisodes) View.VISIBLE else View.GONE
        episodesBtn.isSingleLine = true
        episodesBtn.ellipsize = TextUtils.TruncateAt.END
        episodesBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        episodesBtn.setPadding(a.dp(20f), a.dp(10f), a.dp(20f), a.dp(10f))
        val epBtnLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        epBtnLp.leftMargin = a.dp(12f)
        actionRow.addView(episodesBtn, epBtnLp)

        val switchSourceBtn = TvInPlayerSourceSwitcher.buildMiniSwitchButton(a, controls)
        switchSourceBtn.id = View.generateViewId()
        val swLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        swLp.leftMargin = a.dp(12f)
        actionRow.addView(switchSourceBtn, swLp)

        var discoveredSeasons: DetailScreen.RelatedSeasons? = null
        val seasonsBtn =
            DetailScreen.glassNavButton(a, "选季", TAG_SEASONS_TRIGGER, false) {
                val seasons = discoveredSeasons
                if (seasons != null) {
                    DetailScreen.showTvSeasonsPopup(a, site, video, seasons, true)
                }
            }
        seasonsBtn.id = View.generateViewId()
        seasonsBtn.visibility = View.GONE
        seasonsBtn.isSingleLine = true
        seasonsBtn.ellipsize = TextUtils.TruncateAt.END
        seasonsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        seasonsBtn.setPadding(a.dp(18f), a.dp(10f), a.dp(18f), a.dp(10f))
        val seasonBtnLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        seasonBtnLp.leftMargin = a.dp(12f)
        actionRow.addView(seasonsBtn, seasonBtnLp)

        val routeCaption = TvV17DetailScreen.formatEpisodeFileCaption(a.activeLine, a.activeEpisode)
        if (routeCaption.isNotEmpty()) {
            val captionView = a.text("当前播放：$routeCaption", 12.5f, 0xb8ebebf5.toInt())
            captionView.isSingleLine = true
            captionView.ellipsize = TextUtils.TruncateAt.END
            UiCompat.setShadowLayer(captionView, a.dp(6f).toFloat(), 0f, a.dp(1f).toFloat(), 0x80000000.toInt())
            val capLp = LinearLayout.LayoutParams(-1, -2)
            capLp.topMargin = a.dp(10f)
            hero.addView(captionView, capLp)
        }

        val aboveActionId = synopsisBtn?.id ?: back.id
        expand.nextFocusUpId = aboveActionId
        episodesBtn.nextFocusUpId = aboveActionId
        switchSourceBtn.nextFocusUpId = aboveActionId
        seasonsBtn.nextFocusUpId = aboveActionId
        if (synopsisBtn != null) {
            synopsisBtn.nextFocusUpId = back.id
            synopsisBtn.nextFocusDownId = expand.id
            back.nextFocusDownId = synopsisBtn.id
            favorite.nextFocusDownId = synopsisBtn.id
        } else {
            back.nextFocusDownId = expand.id
            favorite.nextFocusDownId = expand.id
        }

        DetailScreen.discoverTvRelatedSeasons(a, site, video, page) { seasons ->
            if (!a.miniMode || seasons == null) return@discoverTvRelatedSeasons
            discoveredSeasons = seasons
            seasonsBtn.text = "选季 · 共 ${seasons.count()} 季"
            seasonsBtn.visibility = View.VISIBLE
        }

        val layerIdx = a.root!!.indexOfChild(a.playbackLayer)
        a.root!!.addView(page, if (layerIdx >= 0) layerIdx + 1 else 0, FrameLayout.LayoutParams(-1, -1))

        a.playbackLayer!!.post {
            if (a.miniMode) {
                controls.resize(controls.videoWidth, controls.videoHeight)
                hit.requestFocus()
                list.scrollTo(0, 0)
            }
        }
    }

    fun getContentRoot(): LinearLayout = content

    fun getTopBar(): LinearLayout = topBar

    fun remove() {
        a.root!!.removeView(page)
        if (hit.parent === a.playbackLayer) {
            a.playbackLayer!!.removeView(hit)
        }
        val hint = a.playbackLayer!!.findViewWithTag<View>("mini-hint")
        if (hint != null) a.playbackLayer!!.removeView(hint)
    }

    private inner class LiveVideoScrimView : View(a) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var scrollProgress = 0f
        private var cachedTopGrad: LinearGradient? = null
        private var cachedBottomGrad: LinearGradient? = null
        private var cachedGradH = 0

        init {
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setScrollOffset(scrollY: Int) {
            val h = height
            val range = if (h > 0) h * 0.42f else a.dp(240f).toFloat()
            val next = max(0f, min(1f, scrollY / max(1f, range)))
            if (abs(next - scrollProgress) > 0.004f) {
                scrollProgress = next
                invalidate()
            }
        }

        override fun onDraw(c: Canvas) {
            val w = width
            val h = height
            if (w <= 0 || h <= 0) return

            if (h != cachedGradH || cachedTopGrad == null || cachedBottomGrad == null) {
                cachedGradH = h
                cachedTopGrad =
                    LinearGradient(
                        0f,
                        0f,
                        0f,
                        h * 0.16f,
                        intArrayOf(0x7c000000, 0x28000000, 0x00000000),
                        floatArrayOf(0f, 0.55f, 1f),
                        Shader.TileMode.CLAMP,
                    )
                cachedBottomGrad =
                    LinearGradient(
                        0f,
                        h * 0.28f,
                        0f,
                        h.toFloat(),
                        intArrayOf(
                            0x000e0e11,
                            0x480e0e11,
                            0xb80e0e11.toInt(),
                            0xe80e0e11.toInt(),
                            0xf80e0e11.toInt(),
                        ),
                        floatArrayOf(0f, 0.28f, 0.56f, 0.80f, 1f),
                        Shader.TileMode.CLAMP,
                    )
            }

            val winH = h * 0.78f

            paint.shader = cachedTopGrad
            c.drawRect(0f, 0f, w.toFloat(), h * 0.16f, paint)
            paint.shader = null

            paint.shader = cachedBottomGrad
            c.drawRect(0f, h * 0.28f, w.toFloat(), h.toFloat(), paint)
            paint.shader = null

            if (scrollProgress > 0.005f) {
                val alpha = min(220, (scrollProgress * 220f).roundToInt())
                paint.color = Color.argb(alpha, 14, 14, 17)
                c.drawRect(0f, 0f, w.toFloat(), winH, paint)
            }
        }
    }

    companion object {
        private val RX_WHITESPACE = Pattern.compile("\\s+")
        @JvmField val INLINE_EPISODES_COLLAPSED: Boolean = true
        const val TAG_EPISODES_TRIGGER: String = "mini-episodes-trigger"
        const val TAG_SEASONS_TRIGGER: String = "mini-seasons-trigger"
        const val TOP_BAR_CLEARANCE_DP: Int = 68

        @JvmStatic
        fun computeTopBarClearancePx(measuredTopBarHeightPx: Int, density: Float): Int {
            val safeDensity = max(1f, density)
            val minPx = max(1, (TOP_BAR_CLEARANCE_DP * safeDensity).roundToInt())
            val pad = max(1, (4f * safeDensity).roundToInt())
            return if (measuredTopBarHeightPx > 0) max(minPx, measuredTopBarHeightPx + pad) else minPx
        }

        @JvmStatic
        fun computeShowcaseHeightDp(screenHeightDp: Float, topClearanceDp: Int): Int {
            val remaining = max(0f, screenHeightDp - max(0, topClearanceDp))
            return max(92, min(200, (remaining * 0.30f).roundToInt()))
        }

        private fun buildUnifiedMiniRatingRow(a: MainActivity, v: Cms.Video?): MediaBadgeView.BadgeFlowLayout {
            val row = MediaBadgeView.createRow(a, "detail-rating-row", false)
            row.setGapPx(a.dp(12f))

            val scores =
                doubleArrayOf(
                    0.0,
                    0.0,
                    Cms.parseValidDoubanScore(v?.doubanScore),
                )
            val percents = intArrayOf(-1, -1, -1)

            val render =
                Runnable {
                    row.removeAllViews()
                    val gap = a.dp(12f)
                    val addGap = {
                        if (row.childCount > 0) {
                            val last = row.getChildAt(row.childCount - 1)
                            val lp = last.layoutParams
                            if (lp is LinearLayout.LayoutParams) {
                                lp.rightMargin = gap
                            }
                        }
                    }
                    if (scores[0] in 1.0..10.0) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_IMDB,
                                String.format(Locale.US, "%.1f", scores[0]),
                                "detail-imdb-rating",
                            ),
                        )
                    }
                    if (scores[1] in 1.0..10.0) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_TMDB,
                                String.format(Locale.US, "%.1f", scores[1]),
                                "detail-tmdb-rating",
                            ),
                        )
                    }
                    if (scores[2] in 2.0..9.9) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_DOUBAN,
                                String.format(Locale.US, "%.1f", scores[2]),
                                "detail-douban-rating",
                            ),
                        )
                    }
                    if (percents[0] in 1..100) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_RT,
                                "${percents[0]}%",
                                "detail-rt-rating",
                            ),
                        )
                    }
                    if (percents[1] in 1..100) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_POPCORN,
                                "${percents[1]}%",
                                "detail-popcorn-rating",
                            ),
                        )
                    }
                    if (percents[2] in 1..100) {
                        addGap()
                        row.addView(
                            TvV17DetailScreen.createRatingItem(
                                a,
                                TvV17DetailScreen.RATING_MC,
                                percents[2].toString(),
                                "detail-mc-rating",
                            ),
                        )
                    }
                    if (v != null && !v.actor.isNullOrBlank()) {
                        var cast = RX_WHITESPACE.matcher(v.actor.trim()).replaceAll(" / ")
                        if (cast.length > 28) cast = cast.substring(0, 28) + "…"
                        val actorTv =
                            a.text((if (row.childCount > 0) "   " else "") + "主演: $cast", 13f, 0xc8d8d8e2.toInt())
                        actorTv.isSingleLine = true
                        actorTv.ellipsize = TextUtils.TruncateAt.END
                        row.addView(actorTv)
                    }
                    row.visibility = if (row.childCount > 0) View.VISIBLE else View.GONE
                }

            render.run()
            if (v != null && !v.title.isNullOrBlank()) {
                ImmersivePoster.resolveMediaRatings(a, v) { ratings ->
                    if (ratings == null) return@resolveMediaRatings
                    if (ratings.douban >= 2.0) scores[2] = ratings.douban
                    if (ratings.rtPercent > 0 && percents[0] <= 0) percents[0] = ratings.rtPercent
                    render.run()
                }
                if (TvMdbListClient.hasApiKey(a)) {
                    val ticket = a.generation
                    val isTv = ImmersivePoster.likelySeries(v)
                    a.worker.execute {
                        val ov = SeriesScrapeStore.load(a, "", v.id ?: "", v.title ?: "")
                        val mdb = TvMdbListClient.fetchRatings(a, v.title, v.year, isTv, ov)
                        if (mdb == null || !mdb.hasAnyScore()) return@execute
                        a.ui.post {
                            if (a.isFinishing || a.generation != ticket) return@post
                            if (mdb.imdb >= 1.0) scores[0] = mdb.imdb
                            if (mdb.tmdb >= 1.0) scores[1] = mdb.tmdb
                            if (mdb.rtTomato in 1..100) percents[0] = mdb.rtTomato
                            if (mdb.rtPopcorn in 1..100) percents[1] = mdb.rtPopcorn
                            if (mdb.metacritic in 1..100) percents[2] = mdb.metacritic
                            render.run()
                        }
                    }
                }
            }
            return row
        }
    }
}
