// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.animation.ObjectAnimator
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Apple TV+ inspired immersive TV detail screen with a 3-tier inline DPAD workbench.
 *
 * Layout hierarchy:
 * - Pinned top back bar (`detail-back`) with legibility scrim and scale-safe inset
 * - Hero stage: `titleSlot` (`detail-title-slot`, ready for `TvArtisticTitleView`), unified
 *   nameplate badges, synopsis, and primary action row (`[▶ 续播/播放] [♡ 收藏] [⚙ 片头片尾/刮削] [☰ 选季]`)
 * - Tier 1: Warehouse / Source capsule rail (`detail-warehouse-switch` + streaming
 *   `detail-source:<siteKey>` pills)
 * - Tier 2: Play line capsule rail (`detail-line:<idx>`) with focus-debounce & OK
 * - Tier 3: Segmented episode grid (`1-50`, `51-100`, `正序/倒序`, `EqualHeightEpisodeRow`)
 * - Display-only cast strip and optional related multi-season shelf
 */
internal class TvDetailScreen(
    a: MainActivity,
    site: Cms.Site,
    video: Cms.Video,
    verifiedBackdrop: String?,
    verifiedLogoUrl: String?,
    isFavorite: Boolean,
    playEnabled: Boolean,
    playLabel: String?,
    episodesButtonLabel: String?,
    episodeFileCaption: String?,
    historyCaption: String?,
    actions: Actions,
) {
    constructor(
        a: MainActivity,
        site: Cms.Site,
        video: Cms.Video,
        verifiedBackdrop: String?,
        isFavorite: Boolean,
        playEnabled: Boolean,
        playLabel: String?,
        episodesButtonLabel: String?,
        episodeFileCaption: String?,
        historyCaption: String?,
        actions: Actions,
    ) : this(
        a,
        site,
        video,
        verifiedBackdrop,
        null,
        isFavorite,
        playEnabled,
        playLabel,
        episodesButtonLabel,
        episodeFileCaption,
        historyCaption,
        actions,
    )

    interface Actions {
        fun back()
        fun play()
        fun episodes()
        fun favorite()
        fun synopsis()
    }

    fun interface SourceSelectListener {
        fun onSelect(candidate: TvDetailHost.SourceCandidate)
    }

    /**
     * Pure-JVM testable model of the 3-tier inline workbench state and deterministic DPAD focus
     * navigation chain: `primary <-> tier1 <-> tier2 <-> tier3_controls <-> tier3_grid`.
     */
    internal class WorkbenchState : TvDetailWorkbenchState()

    enum class SourceHero(@JvmField val label: String) {
        PLAY(""),
        LOADING("正在获取线路…"),
        RETRY("重试本源"),
        UNAVAILABLE("暂无可用线路"),
    }

    @JvmField val view: FrameLayout
    @JvmField val cover: ImmersivePoster
    @JvmField val seasonHost: LinearLayout
    @JvmField val topBarContainer: FrameLayout
    @JvmField val topScrim: View
    @JvmField val back: Button
    @JvmField val play: Button
    @JvmField val episodesBtn: Button
    @JvmField val seasonsBtn: Button
    @JvmField val scrapeBtn: Button
    @JvmField val allSourceSearchBtn: Button
    @JvmField val switchSourceBtn: Button
    @JvmField val favorite: Button
    @JvmField val episodeFileView: TextView
    @JvmField val historyView: TextView
    @JvmField val statusView: TextView
    @JvmField val scroll: TvScrollView
    @JvmField val content: LinearLayout
    @JvmField val workbenchState: WorkbenchState = WorkbenchState()

    @JvmField val host: MainActivity = a
    private val heroWidthPx: Int
    private val titleSlot: FrameLayout
    private val fallbackTitleView: TextView
    private val breathingRoom: View
    @JvmField val nameplateRow: MediaBadgeView.BadgeFlowLayout
    @JvmField val ratingsRow: MediaBadgeView.BadgeFlowLayout
    private val synopsisView: TextView
    private val synopsisMoreBtn: Button
    private val buttonsRow: LinearLayout
    private val scrollCueView: LinearLayout
    private val scrollCueArrow: View
    private var scrollCueBobAnim: ObjectAnimator? = null

    @JvmField val workbenchHost: LinearLayout
    private val tier1Section: LinearLayout
    private val tier1StatusView: TextView
    private val tier1Scroll: HorizontalScrollView
    private val tier1Row: LinearLayout
    private val warehousePill: Button

    @JvmField val tier2Section: LinearLayout
    @JvmField val tier2CountView: TextView
    @JvmField val preferredLineBtn: Button
    @JvmField val tier2Scroll: HorizontalScrollView
    @JvmField val tier2Row: LinearLayout

    private val tier3Section: LinearLayout
    @JvmField val tier3CountView: TextView
    @JvmField val tier3ControlScroll: HorizontalScrollView
    @JvmField val tier3ControlStrip: LinearLayout
    private val tier3Cells: LinearLayout

    private val castSection: LinearLayout

    private var topBarSafeInsetPx: Int
    private var artisticTitleView: View? = null
    private var headerTitleText: String = ""
    private var headerSubtitleText: String = ""
    @JvmField var headerYearText: String = ""
    @JvmField var resolvedSeasonYear: String = ""
    @Volatile @JvmField var resolvedTmdbArtwork: TvTmdbArtworkClient.ArtworkResult? = null
    @Volatile @JvmField var cloudSkipBadgeSource: String = ""
    @JvmField val autoTmdbEpisodeTitles: ConcurrentHashMap<Int, String> = ConcurrentHashMap()
    @JvmField val fetchedTmdbSeasonKeys: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())
    @JvmField var headerLogoUrl: String = ""
    @JvmField var scrapeRevision: Int = 0
    @JvmField var composeHistoryCaption: String = ""
    @JvmField var composeStatusCaption: String = ""
    @JvmField var composePreSearchCaption: String = ""
    private var lastOverrideBackdrop: String = ""

    @JvmField var site: Cms.Site = site
    @JvmField var video: Cms.Video = video
    private var seasonsAction: Runnable? = null
    private var scrapeAction: Runnable? = null
    @JvmField var allSourceSearchAction: Runnable? = null
    @JvmField var pendingRetryBusy: Boolean = false
    private var heroRetriesSource: Boolean = false
    private var switchSourceAction: Runnable? = null
    private var warehouseSwitchAction: Runnable? = null
    private var sourceSelectListener: SourceSelectListener? = null
    @JvmField var onLineStateChanged: Runnable? = null
    @JvmField var officialDetails: ImmersivePoster.SubjectDetails? = null
    @JvmField var lockedScrapeOverride: SeriesScrapeStore.OverrideRecord? = null
    @JvmField var detectedSeasonCount: Int = 0
    @JvmField var detectedIsMovieSeries: Boolean = false
    @JvmField var resolvedDouban: Double = 0.0
    @JvmField var resolvedRt: Int = -1
    @JvmField var resolvedImdb: Double = 0.0
    @JvmField var resolvedTmdb: Double = 0.0
    @JvmField var resolvedPopcorn: Int = -1
    @JvmField var resolvedMetacritic: Int = -1
    @JvmField var resolvedContentRating: String = ""
    @JvmField var currentBookmark: WatchHistory.Entry? = null

    private val sourceCandidates: MutableList<TvDetailHost.SourceCandidate> = ArrayList()
    private val tier1Buttons: MutableList<Button> = ArrayList()
    @JvmField val tier2Buttons: MutableList<Button> = ArrayList()
    @JvmField val tier3ControlButtons: MutableList<Button> = ArrayList()
    private val tier3GridRows: MutableList<MutableList<View>> = ArrayList()
    private var lastFocusedEpisodeCard: View? = null
    @JvmField var activeInlineLineIdx: Int = 0
    @JvmField var activeInlinePage: Int = 0
    @JvmField var lastTier2HorizontalDpadTime: Long = 0L
    private var lastFocusedPrimaryId: Int = View.NO_ID
    private var lastFocusedTier1Id: Int = View.NO_ID
    @JvmField var lastFocusedTier2Id: Int = View.NO_ID
    @JvmField var suppressBackScrollOnFocus: Boolean = false
    private var autoPlayDetailTriggered: Boolean = false
    private var artworkEnabled: Boolean = true
    private var syncFoldLayoutAction: Runnable? = null

    @JvmField var lastNameplateSig: String = ""
    @JvmField var lastRatingsSig: String = ""
    @JvmField var lastPrefetchedDualKey: String = ""
    @JvmField var mdbEnrichInFlight: Boolean = false
    @JvmField var mdbEnrichTicket: Int = -1
    @JvmField var pendingMdbAnchorDetails: ImmersivePoster.SubjectDetails? = null
    @JvmField internal val composeBridge: com.poixtig.kino.compose.KinoComposeDetailBridge =
        com.poixtig.kino.compose.KinoComposeDetailBridge(
            host = this,
            actions = actions,
            getCandidates = { sourceCandidates.toList() },
            onSelectCandidate = { c -> sourceSelectListener?.onSelect(c) },
            onSelectLine = { lineIdx -> selectInlineLine(lineIdx, 0, false, null) },
            onToggleSort = {
                workbenchState.descending = !workbenchState.descending
                renderTier3Episodes(null)
            },
            onTriggerSeasons = { seasonsAction?.run() },
            onTriggerScrape = { scrapeAction?.run() },
            onTriggerAllSourceSearch = { allSourceSearchAction?.run() },
            onTriggerSwitchSource = { switchSourceAction?.run() },
            getTopInsetPx = { topBarSafeInsetPx },
            getFallbackBackdrop = { verifiedBackdrop?.trim().orEmpty() },
            getHeaderTitle = { headerTitleText },
            getHeaderYear = { headerYearText },
            isFavoriteState = { favorite.isSelected },
            getPlayLabel = { play.text?.toString().orEmpty() },
            isPlayEnabled = { play.isEnabled },
        )

    init {
        val showArtwork = a.prefs.getBoolean(Prefs.TV_DETAIL_ARTWORK, true)
        this.artworkEnabled = showArtwork
        val initialAmbient = com.poixtig.kino.ui.KinoAmbientExtractor.defaultAmbientForTitle(video.title)
        view = FrameLayout(a)
        view.tag = "tv-v17-detail"
        view.setBackgroundColor(initialAmbient)

        // Full-bleed cinema backdrop with Apple TV+ left-aligned directional vignette
        cover = ImmersivePoster(a, "detail-cover")
        cover.immersiveMode = true
        cover.setVideoIdentity(site.key, video)
        val initScrapeOv = SeriesScrapeStore.load(a, site.key, video.id, video.title, video.year)
        if (initScrapeOv != null && initScrapeOv.backdropUrl.isNotEmpty()) {
            lastOverrideBackdrop = initScrapeOv.backdropUrl
        }
        cover.backdrop.tag = "detail-backdrop"
        cover.backdrop.leftAlignedHero = true
        val backdropScrollVeil = View(a)
        backdropScrollVeil.tag = "detail-backdrop-scroll-veil"
        backdropScrollVeil.setBackgroundColor(initialAmbient)
        backdropScrollVeil.alpha = 0f
        backdropScrollVeil.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        cover.backdrop.ambientColor = initialAmbient
        cover.onAmbientChanged = ImmersivePoster.AmbientListener { color ->
            view.setBackgroundColor(color)
            backdropScrollVeil.setBackgroundColor(color)
        }
        view.addView(cover.backdrop, FrameLayout.LayoutParams(-1, -1))
        view.addView(backdropScrollVeil, FrameLayout.LayoutParams(-1, -1))
        view.addView(
            cover,
            FrameLayout.LayoutParams(a.dp(260f), a.dp(390f), Gravity.TOP or Gravity.START),
        )

        if (!showArtwork) {
            cover.visibility = View.GONE
            cover.backdrop.visibility = View.GONE
            backdropScrollVeil.visibility = View.GONE
        }
        scroll = TvScrollView(a)
        scroll.tag = "detail-scroll"
        scroll.readingMode = true
        scroll.isFillViewport = true
        scroll.clipChildren = false
        scroll.clipToPadding = false
        scroll.isVerticalScrollBarEnabled = false
        val backdropScrollSync = ViewTreeObserver.OnScrollChangedListener {
            val sy = scroll.scrollY
            if (showArtwork) {
                val bh = cover.backdrop.height
                val collapseRange = if (bh > 0) bh * 0.42f else a.dp(240f).toFloat()
                val progress = ImmersivePoster.computeBackdropScrollProgress(sy, collapseRange)
                val targetAlpha = minOf(0.94f, progress * 0.94f)
                if (abs(backdropScrollVeil.alpha - targetAlpha) > 0.004f) {
                    backdropScrollVeil.alpha = targetAlpha
                }
            }
            updateScrollCueForScrollY(sy)
        }
        scroll.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnScrollChangedListener(backdropScrollSync)
                        vto.addOnScrollChangedListener(backdropScrollSync)
                    }
                    updateScrollCueForScrollY(scroll.scrollY)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnScrollChangedListener(backdropScrollSync)
                    }
                    stopScrollCueBob()
                }
            },
        )
        if (scroll.isAttachedToWindow) {
            try {
                val initScrollVto = scroll.viewTreeObserver
                if (initScrollVto != null && initScrollVto.isAlive) {
                    initScrollVto.removeOnScrollChangedListener(backdropScrollSync)
                    initScrollVto.addOnScrollChangedListener(backdropScrollSync)
                }
            } catch (_: Throwable) {
            }
        }
        topBarSafeInsetPx = a.dp(66f)
        val scrollLp = FrameLayout.LayoutParams(-1, -1)
        scrollLp.topMargin = computeScrollTopMarginPx(topBarSafeInsetPx)
        view.addView(scroll, scrollLp)

        val density = maxOf(1f, a.resources.displayMetrics.density)
        val screenWidthDp = a.windowWidth() / density
        val sidePadDp = heroSidePaddingDp(screenWidthDp)
        content = TvScrollView.ViewportLinearLayout(a, scroll)
        content.setPadding(a.dp(sidePadDp.toFloat()), 0, a.dp(sidePadDp.toFloat()), a.dp(64f))
        content.clipChildren = false
        content.clipToPadding = false
        scroll.addView(content, FrameLayout.LayoutParams(-1, -2))

        // Pinned top bar + top legibility scrim above scroll (scroll clipped below topBarSafeInsetPx)
        topScrim = View(a)
        topScrim.isFocusable = false
        topScrim.isClickable = false
        topScrim.background =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xba090c14.toInt(), 0x55090c14, 0x00090c14),
            )
        view.addView(
            topScrim,
            FrameLayout.LayoutParams(-1, topBarSafeInsetPx + a.dp(18f), Gravity.TOP),
        )

        topBarContainer = FrameLayout(a)
        topBarContainer.tag = "detail-top-bar"
        topBarContainer.clipChildren = false
        topBarContainer.clipToPadding = false
        topBarContainer.setPadding(
            a.dp(sidePadDp.toFloat()),
            a.dp(18f),
            a.dp(sidePadDp.toFloat()),
            a.dp(10f),
        )
        back = DetailScreen.glassNavButton(a, "‹ 返回", "detail-back", false) { actions.back() }
        back.id = View.generateViewId()
        topBarContainer.addView(
            back,
            FrameLayout.LayoutParams(-2, a.dp(38f), Gravity.START or Gravity.CENTER_VERTICAL),
        )
        val backFocusScrollSync = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
            if (newFocus === back && !suppressBackScrollOnFocus && scroll.isAttachedToWindow) {
                scroll.moveTo(0)
            }
        }
        topBarContainer.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnGlobalFocusChangeListener(backFocusScrollSync)
                        vto.addOnGlobalFocusChangeListener(backFocusScrollSync)
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    val vto = v.viewTreeObserver
                    if (vto != null && vto.isAlive) {
                        vto.removeOnGlobalFocusChangeListener(backFocusScrollSync)
                    }
                }
            },
        )
        topBarContainer.addOnLayoutChangeListener { _, _, t, _, b, _, _, _, _ ->
            val h = b - t
            if (h > 0 && h != topBarSafeInsetPx) {
                setTopBarSafeInset(h)
            }
        }
        view.addView(topBarContainer, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))

        val initialBreathingPx =
            computeInnerBreathingHeightPx(a.windowHeight(), topBarSafeInsetPx, density)
        breathingRoom = View(a)
        breathingRoom.tag = "detail-top-breathing"
        content.addView(
            breathingRoom,
            LinearLayout.LayoutParams(1, if (showArtwork) initialBreathingPx else a.dp(12f)),
        )

        val maxHeroWidthDp = maxOf(220, screenWidthDp.roundToInt() - sidePadDp * 2)
        val desiredHeroDp =
            maxOf(minOf(480, maxHeroWidthDp), minOf(760, (screenWidthDp * 0.66f).roundToInt()))
        heroWidthPx = a.dp(minOf(maxHeroWidthDp, desiredHeroDp).toFloat())
        val heroColumn = a.vertical()
        heroColumn.tag = "detail-hero"
        heroColumn.clipChildren = false
        heroColumn.clipToPadding = false
        content.addView(heroColumn, LinearLayout.LayoutParams(heroWidthPx, -2))
        scroll.pinnedTopFoldContainer = heroColumn

        // 1. Title Slot (ready for R2 TvArtisticTitleView or fallback styled TextView)
        titleSlot = FrameLayout(a)
        titleSlot.tag = "detail-title-slot"
        titleSlot.clipChildren = false
        titleSlot.clipToPadding = false

        fallbackTitleView = a.text(video.title ?: "", 42f, 0xfff5f5f7.toInt())
        fallbackTitleView.tag = "detail-title"
        fallbackTitleView.setTypeface(null, Typeface.BOLD)
        fallbackTitleView.maxLines = 2
        fallbackTitleView.ellipsize = TextUtils.TruncateAt.END
        fallbackTitleView.maxWidth = heroWidthPx
        fallbackTitleView.setLineSpacing(a.dp(2f).toFloat(), 1.05f)
        if (!TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(
                fallbackTitleView,
                a.dp(14f).toFloat(),
                0f,
                a.dp(3f).toFloat(),
                0xb8000000.toInt(),
            )
        }
        titleSlot.addView(
            fallbackTitleView,
            FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL),
        )
        heroColumn.addView(titleSlot, LinearLayout.LayoutParams(-1, -2))

        headerTitleText = video.title ?: ""
        headerSubtitleText = extractTitleSubtitle(video)
        headerYearText = video.year?.trim().orEmpty()
        headerLogoUrl = verifiedLogoUrl?.trim().orEmpty()
        if (headerLogoUrl.isEmpty()) {
            val cachedLogo = ImmersivePoster.peekResolvedLogoUrl(a, site.key, video)
            if (!cachedLogo.isNullOrBlank()) {
                headerLogoUrl = cachedLogo.trim()
            }
        }
        val detailLogoBounds = computeDetailLogoMaxBoundsDp(a.windowHeight(), density)
        val artistic = TvArtisticTitleView(a)
        artistic.tag = "detail-title"
        artistic.setCompactMode(false)
        artistic.setBaseTextSizeSp(42f)
        artistic.setMaxTextWidthPx(maxOf(a.dp(240f), heroWidthPx - a.dp(16f)))
        artistic.setMaxLogoBoundsDp(detailLogoBounds[0], detailLogoBounds[1])
        setArtisticTitleView(artistic)
        setHeaderTitle(headerTitleText, headerSubtitleText, headerYearText, headerLogoUrl)

        // 2. Clean Metadata + Monochrome Spec Row
        nameplateRow = MediaBadgeView.createRow(a, "detail-nameplates", false)
        nameplateRow.setGapPx(a.dp(8f))
        val nameplateLp = LinearLayout.LayoutParams(-1, -2)
        nameplateLp.topMargin = a.dp(10f)
        heroColumn.addView(nameplateRow, nameplateLp)

        // 2b. Dedicated Native Brand Ratings Row (IMDb / TMDB / 豆瓣 / 烂番茄 / 爆米花 / MC)
        ratingsRow = MediaBadgeView.createRow(a, "detail-ratings", false)
        ratingsRow.setGapPx(a.dp(14f))
        val ratingsLp = LinearLayout.LayoutParams(-1, -2)
        ratingsLp.topMargin = a.dp(8f)
        heroColumn.addView(ratingsRow, ratingsLp)

        // 3. Plot Synopsis directly below nameplate badges, ABOVE primary action row
        val initialSynopsis = cleanSynopsisText(video.description)
        synopsisView = a.text(initialSynopsis, 14.5f, 0xe0eef2f9.toInt())
        synopsisView.tag = "detail-synopsis"
        synopsisView.maxLines = 3
        synopsisView.ellipsize = TextUtils.TruncateAt.END
        synopsisView.setLineSpacing(a.dp(3.5f).toFloat(), 1.2f)
        if (!TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(
                synopsisView,
                a.dp(6f).toFloat(),
                0f,
                a.dp(1f).toFloat(),
                0x80000000.toInt(),
            )
        }
        synopsisView.visibility = if (initialSynopsis.isEmpty()) View.GONE else View.VISIBLE
        val synopsisLp = LinearLayout.LayoutParams(-1, -2)
        synopsisLp.topMargin = a.dp(10f)
        heroColumn.addView(synopsisView, synopsisLp)

        synopsisMoreBtn =
            DetailScreen.glassNavButton(a, "查看完整简介 ›", "synopsis", false) { actions.synopsis() }
        synopsisMoreBtn.id = View.generateViewId()
        synopsisMoreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        synopsisMoreBtn.minHeight = a.dp(30f)
        synopsisMoreBtn.minimumHeight = a.dp(30f)
        synopsisMoreBtn.setPadding(a.dp(13f), a.dp(4f), a.dp(13f), a.dp(4f))
        synopsisMoreBtn.visibility = if (initialSynopsis.length > 64) View.VISIBLE else View.GONE
        synopsisMoreBtn.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            DetailScreen.styleGlassButton(a, synopsisMoreBtn, focused, false)
            if (focused && scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                scroll.moveTo(0)
            }
        }
        val moreLp = LinearLayout.LayoutParams(-2, a.dp(30f))
        moreLp.topMargin = a.dp(6f)
        heroColumn.addView(synopsisMoreBtn, moreLp)

        // 4. Primary Action Row: [▶ 续播/播放] [♡ 收藏] [🔍 全源搜索] [⚙ 片头片尾/刮削] [☰ 选季]
        buttonsRow = a.row()
        buttonsRow.tag = "detail-primary-actions"
        buttonsRow.gravity = Gravity.CENTER_VERTICAL
        buttonsRow.clipChildren = false
        buttonsRow.clipToPadding = false
        val buttonsLp = LinearLayout.LayoutParams(-2, -2)
        buttonsLp.topMargin = a.dp(14f)
        heroColumn.addView(buttonsRow, buttonsLp)

        play =
            DetailScreen.heroPlayButton(a, playLabel ?: "", "detail-play") {
                if (heroRetriesSource) retryPendingSource() else actions.play()
            }
        play.id = View.generateViewId()
        play.isEnabled = playEnabled
        play.isSingleLine = true
        play.ellipsize = TextUtils.TruncateAt.END
        play.minWidth = a.dp(146f)
        play.minimumWidth = a.dp(146f)
        play.maxWidth = a.dp(226f)
        play.setPadding(a.dp(22f), 0, a.dp(22f), 0)
        DetailScreen.styleHeroPlayButton(a, play, false)
        play.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedPrimaryId = play.id
                if (scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                    scroll.moveTo(0)
                }
            }
            DetailScreen.styleHeroPlayButton(a, play, focused)
        }
        buttonsRow.addView(play, LinearLayout.LayoutParams(-2, a.dp(46f)))

        favorite = a.button("♡ 收藏", "detail-favorite") { actions.favorite() }
        favorite.id = View.generateViewId()
        favorite.isSingleLine = true
        favorite.ellipsize = TextUtils.TruncateAt.END
        favorite.minWidth = 0
        favorite.minimumWidth = 0
        favorite.minHeight = a.dp(46f)
        favorite.minimumHeight = a.dp(46f)
        favorite.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        favorite.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedPrimaryId = favorite.id
                if (scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                    scroll.moveTo(0)
                }
            }
            styleHeartFavorite(focused, favorite.isSelected)
        }
        setFavorite(isFavorite)
        val favLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        favLp.leftMargin = a.dp(10f)
        buttonsRow.addView(favorite, favLp)

        allSourceSearchBtn =
            DetailScreen.glassNavButton(a, "全源搜索", "detail-all-source-search", false) {
                val customAction = allSourceSearchAction
                if (customAction != null) {
                    customAction.run()
                } else {
                    val vTitle = this.video.title?.trim().orEmpty()
                    if (vTitle.isNotEmpty()) {
                        TvDetailAllSourceSearchDialog.show(host, vTitle) { s, v ->
                            host.openListing(s, v)
                        }
                    }
                }
            }
        allSourceSearchBtn.id = View.generateViewId()
        val searchIconRest = KinoDetailCustomViews.createVectorSearchIcon(a.dp(15f), TvDesignTokens.TEXT_PRIMARY)
        val searchIconFocus = KinoDetailCustomViews.createVectorSearchIcon(a.dp(15f), TvDesignTokens.TEXT_ON_FOCUS)
        allSourceSearchBtn.setCompoundDrawablesWithIntrinsicBounds(searchIconRest, null, null, null)
        allSourceSearchBtn.compoundDrawablePadding = a.dp(6f)
        allSourceSearchBtn.isSingleLine = true
        allSourceSearchBtn.ellipsize = TextUtils.TruncateAt.END
        allSourceSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        allSourceSearchBtn.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
        DetailScreen.styleGlassButton(a, allSourceSearchBtn, false, false)
        allSourceSearchBtn.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedPrimaryId = allSourceSearchBtn.id
                if (scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                    scroll.moveTo(0)
                }
            }
            allSourceSearchBtn.setCompoundDrawablesWithIntrinsicBounds(
                if (focused) searchIconFocus else searchIconRest,
                null,
                null,
                null,
            )
            DetailScreen.styleGlassButton(a, allSourceSearchBtn, focused, false)
        }
        val allSearchLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        allSearchLp.leftMargin = a.dp(10f)
        buttonsRow.addView(allSourceSearchBtn, allSearchLp)

        scrapeBtn =
            DetailScreen.glassNavButton(a, "纠偏", "detail-scrape-trigger", false) {
                scrapeAction?.run()
            }
        scrapeBtn.id = View.generateViewId()
        scrapeBtn.visibility = View.GONE
        scrapeBtn.isSingleLine = true
        scrapeBtn.ellipsize = TextUtils.TruncateAt.END
        scrapeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        scrapeBtn.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
        DetailScreen.styleGlassButton(a, scrapeBtn, false, false)
        scrapeBtn.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedPrimaryId = scrapeBtn.id
                if (scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                    scroll.moveTo(0)
                }
            }
            DetailScreen.styleGlassButton(a, scrapeBtn, focused, false)
        }
        val scrapeBtnLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        scrapeBtnLp.leftMargin = a.dp(10f)
        buttonsRow.addView(scrapeBtn, scrapeBtnLp)

        seasonsBtn =
            DetailScreen.glassNavButton(a, "☰ 选季", "detail-seasons-trigger", false) {
                seasonsAction?.run()
            }
        seasonsBtn.id = View.generateViewId()
        seasonsBtn.visibility = View.GONE
        seasonsBtn.isSingleLine = true
        seasonsBtn.ellipsize = TextUtils.TruncateAt.END
        seasonsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        seasonsBtn.setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
        DetailScreen.styleGlassButton(a, seasonsBtn, false, false)
        seasonsBtn.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedPrimaryId = seasonsBtn.id
                if (scroll.scrollY > 0 && scroll.isAttachedToWindow) {
                    scroll.moveTo(0)
                }
            }
            DetailScreen.styleGlassButton(a, seasonsBtn, focused, false)
        }
        val seasonBtnLp = LinearLayout.LayoutParams(-2, a.dp(46f))
        seasonBtnLp.leftMargin = a.dp(10f)
        buttonsRow.addView(seasonsBtn, seasonBtnLp)

        // Deprecated popup detour buttons kept GONE so inline 3-tier workbench owns lines/sources/episodes
        episodesBtn =
            DetailScreen.glassNavButton(
                a,
                episodesButtonLabel ?: "",
                "detail-episodes-trigger",
                false,
            ) {
                actions.episodes()
            }
        episodesBtn.id = View.generateViewId()
        episodesBtn.visibility = View.GONE

        switchSourceBtn =
            DetailScreen.glassNavButton(a, "⇄ 切换来源", "detail-switch-source", false) {
                switchSourceAction?.run()
            }
        switchSourceBtn.id = View.generateViewId()
        switchSourceBtn.visibility = View.GONE

        // 5. Subtitle beneath primary actions showing last played route resource / progress
        episodeFileView = a.text(episodeFileCaption ?: "", 12.5f, 0xb8ebebf5.toInt())
        episodeFileView.tag = "detail-episode-file"
        episodeFileView.maxLines = 2
        episodeFileView.ellipsize = TextUtils.TruncateAt.END
        episodeFileView.setLineSpacing(a.dp(2f).toFloat(), 1.12f)
        if (!TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(
                episodeFileView,
                a.dp(6f).toFloat(),
                0f,
                a.dp(1f).toFloat(),
                0x80000000.toInt(),
            )
        }
        episodeFileView.visibility =
            if (episodeFileView.text.isNotEmpty()) View.VISIBLE else View.GONE
        val fileLp = LinearLayout.LayoutParams(-1, -2)
        fileLp.topMargin = a.dp(8f)
        heroColumn.addView(episodeFileView, fileLp)

        historyView = a.text(historyCaption ?: "", 12f, 0x9cd4dae8.toInt())
        historyView.tag = "detail-history"
        historyView.visibility = if (historyView.text.isNotEmpty()) View.VISIBLE else View.GONE
        val historyLp = LinearLayout.LayoutParams(-1, -2)
        historyLp.topMargin = a.dp(3f)
        heroColumn.addView(historyView, historyLp)

        statusView = a.text("", 12.5f, MainActivity.MUTED)
        statusView.tag = "detail-loading"
        statusView.visibility = View.GONE
        val statusLp = LinearLayout.LayoutParams(-1, -2)
        statusLp.topMargin = a.dp(4f)
        heroColumn.addView(statusView, statusLp)

        // 6. 3-Tier Inline Workbench (Warehouse/Sources -> Play Lines -> Segmented Episode Grid)
        workbenchHost = a.vertical()
        workbenchHost.tag = "detail-workbench"
        workbenchHost.clipChildren = false
        workbenchHost.clipToPadding = false
        val wbLp = LinearLayout.LayoutParams(-1, -2)
        wbLp.topMargin = a.dp(28f)
        content.addView(workbenchHost, wbLp)

        val syncWorkbenchFoldGap = Runnable {
            val foldH = scroll.height
            val heroH = heroColumn.height
            if (foldH <= 0 || heroH <= 0) return@Runnable
            var effectiveHeroBottom = heroColumn.bottom
            if (artworkEnabled) {
                val minInnerGap = maxOf(a.dp(12f), (12f * density).roundToInt())
                val desiredInner =
                    computeBottomAnchoredInnerBreathingPx(foldH, heroH, minInnerGap, a.dp(14f))
                val brLp = breathingRoom.layoutParams
                if (brLp != null && abs(brLp.height - desiredInner) >= a.dp(3f)) {
                    brLp.height = desiredInner
                    breathingRoom.layoutParams = brLp
                    effectiveHeroBottom = desiredInner + heroH
                } else if (brLp != null) {
                    effectiveHeroBottom = brLp.height + heroH
                }
            }
            val desiredTop =
                computeWorkbenchFoldGapPx(foldH, effectiveHeroBottom, a.dp(24f), a.dp(120f))
            val cur = workbenchHost.layoutParams as? LinearLayout.LayoutParams
            if (cur != null && abs(cur.topMargin - desiredTop) >= a.dp(3f)) {
                cur.topMargin = desiredTop
                workbenchHost.layoutParams = cur
            }
            val heroFocusedOrIdle =
                heroColumn.hasFocus() || back.hasFocus() || view.findFocus() == null
            if (heroFocusedOrIdle &&
                effectiveHeroBottom <= foldH &&
                (scroll.scrollY > 0 || scroll.goal > 0)
            ) {
                scroll.moveTo(0)
                updateScrollCueForScrollY(0)
            }
        }
        this.syncFoldLayoutAction = syncWorkbenchFoldGap
        heroColumn.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if ((b - t) != (ob - ot) || b != ob) {
                heroColumn.post(syncWorkbenchFoldGap)
            }
        }
        scroll.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if ((b - t) != (ob - ot)) {
                scroll.post(syncWorkbenchFoldGap)
            }
        }

        // 7. Right-side Scroll-Down Cue ('向下滚动选集 ↓') anchored at lower-right corner
        scrollCueView = a.row()
        scrollCueView.tag = "detail-scroll-cue"
        scrollCueView.gravity = Gravity.CENTER_VERTICAL
        scrollCueView.isFocusable = false
        scrollCueView.isClickable = false
        scrollCueView.clipChildren = false
        scrollCueView.clipToPadding = false
        scrollCueView.setPadding(a.dp(14f), a.dp(7f), a.dp(14f), a.dp(7f))
        val cueBg = GradientDrawable()
        cueBg.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
        cueBg.cornerRadius = a.dp(999f).toFloat()
        cueBg.setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
        scrollCueView.background = cueBg

        val cueLabel = a.text("向下滚动选集", TvDesignTokens.CAPTION_META_SP, TvDesignTokens.TEXT_PRIMARY)
        cueLabel.tag = "detail-scroll-cue-label"
        cueLabel.setTypeface(null, Typeface.BOLD)
        cueLabel.isSingleLine = true
        cueLabel.includeFontPadding = false
        if (!TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(
                cueLabel,
                a.dp(4f).toFloat(),
                0f,
                a.dp(1f).toFloat(),
                0x80000000.toInt(),
            )
        }
        scrollCueView.addView(cueLabel, LinearLayout.LayoutParams(-2, -2))

        scrollCueArrow = KinoScrollCueArrowView(a)
        scrollCueArrow.tag = "detail-scroll-cue-arrow"
        val arrowLp = LinearLayout.LayoutParams(a.dp(13f), a.dp(14f))
        arrowLp.leftMargin = a.dp(6f)
        scrollCueView.addView(scrollCueArrow, arrowLp)

        val cueLp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END)
        cueLp.rightMargin = a.dp(sidePadDp.toFloat())
        cueLp.bottomMargin = a.dp(14f)
        view.addView(scrollCueView, cueLp)
        updateScrollCueForScrollY(0)

        // Tier 1: Warehouse & Streaming Source Capsule Rail
        tier1Section = a.vertical()
        tier1Section.tag = "detail-tier1-section"
        tier1Section.clipChildren = false
        tier1Section.clipToPadding = false
        workbenchHost.addView(tier1Section, LinearLayout.LayoutParams(-1, -2))

        val tier1Header = a.row()
        tier1Header.gravity = Gravity.CENTER_VERTICAL
        val tier1Title = a.text("片源仓库", 13.5f, 0xd8f5f5f7.toInt())
        tier1Title.setTypeface(null, Typeface.BOLD)
        tier1Header.addView(tier1Title, LinearLayout.LayoutParams(-2, -2))
        tier1StatusView = a.text("", 12f, 0x99d4dae8.toInt())
        tier1StatusView.tag = "detail-tier1-status"
        tier1StatusView.isSingleLine = true
        tier1StatusView.ellipsize = TextUtils.TruncateAt.END
        val t1StatusLp = LinearLayout.LayoutParams(0, -2, 1f)
        t1StatusLp.leftMargin = a.dp(12f)
        tier1Header.addView(tier1StatusView, t1StatusLp)
        tier1Section.addView(tier1Header, LinearLayout.LayoutParams(-1, -2))

        tier1Scroll = HorizontalScrollView(a)
        tier1Scroll.tag = "detail-tier1-scroll"
        tier1Scroll.isHorizontalScrollBarEnabled = false
        tier1Scroll.clipChildren = false
        tier1Scroll.clipToPadding = false
        tier1Scroll.setPadding(0, a.dp(6f), 0, a.dp(8f))
        tier1Row = a.row()
        tier1Row.tag = "detail-tier1-rail"
        tier1Row.gravity = Gravity.CENTER_VERTICAL
        tier1Row.clipChildren = false
        tier1Row.clipToPadding = false
        tier1Row.setPadding(0, a.dp(2f), a.dp(24f), a.dp(2f))
        tier1Scroll.addView(tier1Row, FrameLayout.LayoutParams(-2, -2))
        tier1Section.addView(tier1Scroll, LinearLayout.LayoutParams(-1, -2))

        warehousePill =
            a.button("⌂ 换仓 · 默认片库 ▾", "detail-warehouse-switch") {
                warehouseSwitchAction?.run()
            }
        warehousePill.id = View.generateViewId()
        warehousePill.isSingleLine = true
        warehousePill.ellipsize = TextUtils.TruncateAt.END
        warehousePill.maxWidth = a.dp(250f)
        warehousePill.minWidth = 0
        warehousePill.minimumWidth = 0
        warehousePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        warehousePill.minHeight = a.dp(40f)
        warehousePill.minimumHeight = a.dp(40f)
        warehousePill.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            if (focused) {
                lastFocusedTier1Id = warehousePill.id
                ensureHorizontalReveal(tier1Scroll, warehousePill)
            }
        }

        // Tier 2: Play Line Capsule Rail
        tier2Section = a.vertical()
        tier2Section.tag = "detail-tier2-section"
        tier2Section.clipChildren = false
        tier2Section.clipToPadding = false
        tier2Section.visibility = View.GONE
        val t2SecLp = LinearLayout.LayoutParams(-1, -2)
        t2SecLp.topMargin = a.dp(10f)
        workbenchHost.addView(tier2Section, t2SecLp)

        val tier2Header = a.row()
        tier2Header.gravity = Gravity.CENTER_VERTICAL
        val tier2Title = a.text("播放线路", 13.5f, 0xd8f5f5f7.toInt())
        tier2Title.setTypeface(null, Typeface.BOLD)
        tier2Header.addView(tier2Title)
        tier2CountView = a.text("", 12f, 0x99d4dae8.toInt())
        val t2CntLp = LinearLayout.LayoutParams(0, -2, 1f)
        t2CntLp.leftMargin = a.dp(10f)
        tier2Header.addView(tier2CountView, t2CntLp)
        preferredLineBtn =
            DetailScreen.makeCompactShelfAction(a, "★ 默认线路", "line-preferred", false) {
                if (this.video.lines.isNullOrEmpty()) return@makeCompactShelfAction
                SourcePreferences.chooseLine(a, this.video) {
                    val targetIdx = SourcePreferences.lineIndex(a, this.video)
                    selectInlineLine(targetIdx, 0, true, "detail-line:$targetIdx")
                }
            }
        preferredLineBtn.id = View.generateViewId()
        tier2Header.addView(preferredLineBtn)
        tier2Section.addView(tier2Header, LinearLayout.LayoutParams(-1, -2))

        tier2Scroll = HorizontalScrollView(a)
        tier2Scroll.tag = "detail-tier2-scroll"
        tier2Scroll.isHorizontalScrollBarEnabled = false
        tier2Scroll.clipChildren = false
        tier2Scroll.clipToPadding = false
        tier2Scroll.setPadding(0, a.dp(6f), 0, a.dp(8f))
        tier2Row = a.row()
        tier2Row.tag = "detail-tier2-rail"
        tier2Row.gravity = Gravity.CENTER_VERTICAL
        tier2Row.clipChildren = false
        tier2Row.clipToPadding = false
        tier2Row.setPadding(0, a.dp(2f), a.dp(24f), a.dp(2f))
        tier2Scroll.addView(tier2Row, FrameLayout.LayoutParams(-2, -2))
        tier2Section.addView(tier2Scroll, LinearLayout.LayoutParams(-1, -2))

        // Tier 3: Segmented Episode Grid
        tier3Section = a.vertical()
        tier3Section.tag = "detail-tier3-episodes"
        tier3Section.clipChildren = false
        tier3Section.clipToPadding = false
        tier3Section.visibility = View.GONE
        val t3SecLp = LinearLayout.LayoutParams(-1, -2)
        t3SecLp.topMargin = a.dp(10f)
        workbenchHost.addView(tier3Section, t3SecLp)

        val tier3Header = a.row()
        tier3Header.gravity = Gravity.CENTER_VERTICAL
        val tier3Title = a.text("选集", 13.5f, 0xd8f5f5f7.toInt())
        tier3Title.setTypeface(null, Typeface.BOLD)
        tier3Header.addView(tier3Title)
        tier3CountView = a.text("", 12f, 0x99d4dae8.toInt())
        val t3CntLp = LinearLayout.LayoutParams(0, -2, 1f)
        t3CntLp.leftMargin = a.dp(10f)
        tier3Header.addView(tier3CountView, t3CntLp)
        tier3Section.addView(tier3Header, LinearLayout.LayoutParams(-1, -2))

        tier3ControlScroll = HorizontalScrollView(a)
        tier3ControlScroll.tag = "detail-tier3-controls-scroll"
        tier3ControlScroll.isHorizontalScrollBarEnabled = false
        tier3ControlScroll.clipChildren = false
        tier3ControlScroll.clipToPadding = false
        tier3ControlScroll.setPadding(0, a.dp(6f), 0, a.dp(8f))
        tier3ControlStrip = a.row()
        tier3ControlStrip.tag = "detail-tier3-controls"
        tier3ControlStrip.gravity = Gravity.CENTER_VERTICAL
        tier3ControlStrip.clipChildren = false
        tier3ControlStrip.clipToPadding = false
        tier3ControlStrip.setPadding(0, a.dp(2f), a.dp(24f), a.dp(2f))
        tier3ControlScroll.addView(tier3ControlStrip, FrameLayout.LayoutParams(-2, -2))
        tier3Section.addView(tier3ControlScroll, LinearLayout.LayoutParams(-1, -2))

        tier3Cells = a.vertical()
        tier3Cells.tag = "detail-tier3-grid"
        tier3Cells.clipChildren = false
        tier3Cells.clipToPadding = false
        tier3Section.addView(tier3Cells, LinearLayout.LayoutParams(-1, -2))
        tier3Cells.addOnLayoutChangeListener { v, l, _, r, _, ol, _, orr, _ ->
            if (r <= l ||
                r - l == orr - ol ||
                workbenchState.totalEpisodes == 0 ||
                !host.prefs.getBoolean(Prefs.TV_EPISODE_CARDS, true) ||
                DetailScreen.episodeColumns(host, r - l) == workbenchState.columns
            ) {
                return@addOnLayoutChangeListener
            }
            v.post {
                if (!v.isAttachedToWindow ||
                    !tier3Section.isShown ||
                    DetailScreen.episodeColumns(host, v.width) == workbenchState.columns
                ) {
                    return@post
                }
                val focused = tier3Section.findFocus()
                val keep = focused?.tag as? String
                renderTier3Episodes(keep)
                wireWorkbenchFocusLinks()
                val target = if (keep == null) null else tier3Section.findViewWithTag<View>(keep)
                if (target != null && !target.hasFocus()) target.requestFocus()
            }
        }

        // 7. Display-Only Cast Strip
        castSection = a.vertical()
        castSection.tag = "detail-cast-section"
        castSection.isFocusable = false
        castSection.isFocusableInTouchMode = false
        castSection.isClickable = false
        castSection.clipChildren = false
        castSection.clipToPadding = false
        val castSecLp = LinearLayout.LayoutParams(-1, -2)
        castSecLp.topMargin = a.dp(24f)
        content.addView(castSection, castSecLp)

        val castLabel = a.text("演职员", 13.5f, 0xb8ebebf5.toInt())
        castLabel.setTypeface(null, Typeface.BOLD)
        castSection.addView(castLabel, LinearLayout.LayoutParams(-2, -2))


        // 8. Related Multi-Season Shelf
        seasonHost = a.vertical()
        seasonHost.tag = "detail-seasons"
        seasonHost.clipChildren = false
        seasonHost.clipToPadding = false
        val seasonLp = LinearLayout.LayoutParams(-1, -2)
        seasonLp.topMargin = a.dp(22f)
        content.addView(seasonHost, seasonLp)

        refreshTier1Rail()
        rebuildInlineLineAndEpisodeTiers(null)
        wireWorkbenchFocusLinks()
        applyRatings(0.0, -1)
        rebuildNameplateBadges()
        populateCast(ImmersivePoster.parseCastNamesFallback(video.director, video.actor))

        val likelyTv = ImmersivePoster.likelySeries(video)
        val artwork =
            if (!verifiedBackdrop.isNullOrBlank()) verifiedBackdrop.trim() else video.poster
        cover.setSourceVideo(video)
        cover.setKnownBackdropUrl(video.backdrop)
        cover.setArtworkAltTitles(ImmersivePoster.collectArtworkAltTitles(video, officialDetails))
        cover.onLogoResolved = ImmersivePoster.LogoListener { logoUrl ->
            val tmdbLocked = resolvedTmdbArtwork?.tmdbId?.isNotBlank() == true
            if (!tmdbLocked && !logoUrl.isNullOrBlank() && headerLogoUrl.isEmpty()) {
                setTitleLogoUrl(logoUrl)
            }
        }
        composeBridge.mountIfTv()
        if (showArtwork && cover.visibility == View.VISIBLE) {
            cover.load(artwork, video.title, video.year, video.actor, video.director, true, likelyTv)
        }

        fetchMdbListRatings(null, null)

        ImmersivePoster.resolveSubjectDetails(a, video) { details ->
            if (details == null || host.isFinishing || host.isDestroyed) return@resolveSubjectDetails
            officialDetails = details
            if (details.doubanScore >= 2.0 || details.rtPercent > 0) {
                applyRatings(details.doubanScore, details.rtPercent)
            } else {
                rebuildNameplateBadges()
            }
            // Anchor cross-platform ratings (IMDb/TMDB/RT/Popcorn/MC) using Douban's full metadata
            if (resolvedImdb < 1.0 && resolvedTmdb < 1.0 && resolvedMetacritic <= 0) {
                fetchMdbListRatings(null, details)
            }
            val hasAuthoritativeTmdbOverview =
                resolvedTmdbArtwork?.overview?.isNotBlank() == true
            val existingSynopsis = cleanSynopsisText(this.video.description)
            if (!hasAuthoritativeTmdbOverview &&
                details.intro.isNotEmpty() &&
                (existingSynopsis.isEmpty() || existingSynopsis.length < 18)
            ) {
                this.video.description = details.intro
                updateSynopsisText(details.intro)
            }
            if (details.cast.isNotEmpty()) {
                populateCast(details.cast)
            }
            if (details.posterUrl.isNotEmpty() &&
                cover.visibility == View.VISIBLE &&
                cover.backdrop.wideBitmap == null &&
                (cover.backdrop.rawBitmap.let { it == null || it.isRecycled })
            ) {
                a.poster(details.posterUrl, cover.image, true)
            }
            val tmdbArtworkLocked =
                resolvedTmdbArtwork?.let {
                    it.tmdbId.isNotBlank() && (it.hasBackdrop() || it.seasonPosterUrl.isNotEmpty())
                } == true
            if (cover.visibility == View.VISIBLE && !tmdbArtworkLocked) {
                cover.retryArtworkWithEnrichedMeta(
                    this.video,
                    officialDetails,
                    headerLogoUrl.isEmpty(),
                )
            }
        }
    }

    fun setTopBarSafeInset(px: Int) {
        this.topBarSafeInsetPx = maxOf(0, px)
        val density = maxOf(1f, host.resources.displayMetrics.density)
        val targetScrollTop = computeScrollTopMarginPx(this.topBarSafeInsetPx)
        val rawScrollLp = scroll.layoutParams
        if (rawScrollLp is ViewGroup.MarginLayoutParams && rawScrollLp.topMargin != targetScrollTop) {
            rawScrollLp.topMargin = targetScrollTop
            scroll.layoutParams = rawScrollLp
        }
        val nextBreathing =
            if (artworkEnabled) {
                computeInnerBreathingHeightPx(host.windowHeight(), this.topBarSafeInsetPx, density)
            } else {
                host.dp(12f)
            }
        val lp = breathingRoom.layoutParams
        if (lp != null && lp.height != nextBreathing) {
            lp.height = nextBreathing
            breathingRoom.layoutParams = lp
            breathingRoom.requestLayout()
        }
        syncFoldLayoutAction?.let { scroll.post(it) }
        val scrimLp = topScrim.layoutParams
        val targetScrimH = this.topBarSafeInsetPx + host.dp(18f)
        if (scrimLp != null && scrimLp.height != targetScrimH) {
            scrimLp.height = targetScrimH
            topScrim.layoutParams = scrimLp
        }
    }

    fun getTitleSlot(): FrameLayout = titleSlot

    fun setArtisticTitleView(customTitleView: View?) {
        titleSlot.removeAllViews()
        this.artisticTitleView = customTitleView
        if (customTitleView == null) {
            titleSlot.addView(
                fallbackTitleView,
                FrameLayout.LayoutParams(-2, -2, Gravity.START or Gravity.CENTER_VERTICAL),
            )
            fallbackTitleView.text = headerTitleText
        } else {
            titleSlot.addView(
                customTitleView,
                FrameLayout.LayoutParams(heroWidthPx, -2, Gravity.START or Gravity.CENTER_VERTICAL),
            )
            applyHeaderTitleToCustomView()
        }
    }

    fun setHeaderTitle(title: String?, subtitle: String?, year: String?, logoUrl: String?) {
        this.headerTitleText = title?.trim().orEmpty()
        this.headerSubtitleText = subtitle?.trim().orEmpty()
        this.headerYearText = year?.trim().orEmpty()
        this.headerLogoUrl = logoUrl?.trim().orEmpty()
        fallbackTitleView.text = this.headerTitleText
        composeBridge.sync()
        applyHeaderTitleToCustomView()
    }

    fun setTitleLogoUrl(logoUrl: String?) {
        val clean = logoUrl?.trim().orEmpty()
        this.headerLogoUrl = clean
        val custom = artisticTitleView
        if (custom is TvArtisticTitleView) {
            custom.updateLogoUrl(clean)
        } else {
            applyHeaderTitleToCustomView()
        }
        composeBridge.sync()
    }

    fun refreshArtworkAfterScrapeUpdate(ov: SeriesScrapeStore.OverrideRecord?) {
        composeBridge.runBatchedSync {
            refreshArtworkAfterScrapeUpdateInternal(ov)
        }
    }

    private fun refreshArtworkAfterScrapeUpdateInternal(ov: SeriesScrapeStore.OverrideRecord?) {
        val siteK = site.key ?: ""
        ImmersivePoster.invalidateCachedBackdrop(host, video.title, video.year)
        TvEpisodeMetadata.clearCache()
        var nextLogo = ov?.logoUrl?.trim().orEmpty()
        var nextBackdrop = ov?.backdropUrl?.trim().orEmpty()
        val refreshed = if (ov == null) ImmersivePoster.peekResolvedArtwork(host, siteK, video) else null
        if (nextLogo.isEmpty() && refreshed != null && refreshed.logoUrl.isNotEmpty()) {
            nextLogo = refreshed.logoUrl.trim()
        }
        if (nextBackdrop.isEmpty() && refreshed != null && refreshed.backdropUrl.isNotEmpty()) {
            nextBackdrop = refreshed.backdropUrl.trim()
        }
        val logoChanged = nextLogo != headerLogoUrl
        if (logoChanged) {
            setTitleLogoUrl(nextLogo)
        }
        val backdropChanged = nextBackdrop != lastOverrideBackdrop
        val clearedOverride = ov == null && (lastOverrideBackdrop.isNotEmpty() || logoChanged)
        if (backdropChanged || clearedOverride) {
            lastOverrideBackdrop = nextBackdrop
            if (cover.visibility == View.VISIBLE) {
                val targetArtwork =
                    if (nextBackdrop.isNotEmpty()) nextBackdrop else video.poster ?: ""
                val likelyTv = ImmersivePoster.likelySeries(video)
                cover.setVideoIdentity(siteK, video)
                cover.reloadBackdrop(
                    targetArtwork,
                    video.title,
                    video.year,
                    video.actor,
                    video.director,
                    likelyTv,
                )
            }
        }
        // Immediately refresh all 5 cross-platform ratings for the newly bound scrape override
        TvMdbListClient.invalidateCache()
        TvCommunitySkipClient.clearCache()
        cloudSkipBadgeSource = ""
        val ovYear = ov?.year?.trim().orEmpty()
        resolvedSeasonYear = if (ovYear.isNotEmpty() && RX_YEAR4.matcher(ovYear).matches()) ovYear else ""
        autoTmdbEpisodeTitles.clear()
        fetchedTmdbSeasonKeys.clear()
        resolvedTmdbArtwork = null
        resolvedImdb = 0.0
        resolvedTmdb = 0.0
        resolvedRt = -1
        resolvedPopcorn = -1
        resolvedMetacritic = -1
        resolvedContentRating = ""
        if (ov != null && ov.doubanScore >= 2.0) {
            resolvedDouban = ov.doubanScore
        }
        if (ov != null) {
            if (ov.matchedTitle.isNotBlank()) {
                headerTitleText = ov.matchedTitle.trim()
                fallbackTitleView.text = headerTitleText
            }
            if (ovYear.isNotEmpty()) {
                headerYearText = ovYear
            }
            if (ov.synopsis.isNotBlank()) {
                video.description = ov.synopsis.trim()
            }
            if (ov.backdropUrl.isNotBlank()) {
                video.backdrop = ov.backdropUrl.trim()
            }
        }
        scrapeRevision++
        mdbEnrichInFlight = false
        pendingMdbAnchorDetails = null
        com.poixtig.kino.compose.clearComposeEpisodeMetaCache()
        rebuildNameplateBadges()
        composeBridge.sync()
        fetchMdbListRatings(ov, officialDetails)
    }

    private fun fetchMdbListRatings(
        explicitOv: SeriesScrapeStore.OverrideRecord?,
        anchorDetails: ImmersivePoster.SubjectDetails?,
    ) {
        KinoDetailMetadataEnricher.fetchMdbListRatings(this, explicitOv, anchorDetails)
    }

    fun probeCloudSkipSupportBadge() {
        KinoDetailMetadataEnricher.probeCloudSkipSupportBadge(this)
    }

    private fun prefetchVisibleTmdbEpisodeTitles() {
        KinoDetailMetadataEnricher.prefetchVisibleTmdbEpisodeTitles(this)
    }

    fun applyHeaderTitleToCustomView() {
        val custom = artisticTitleView ?: return
        if (custom is TvArtisticTitleView) {
            custom.setTitleContent(headerTitleText, headerSubtitleText, headerYearText, headerLogoUrl)
            return
        }
        try {
            val m =
                custom.javaClass.getDeclaredMethod(
                    "setTitleContent",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                )
            m.isAccessible = true
            m.invoke(custom, headerTitleText, headerSubtitleText, headerYearText, headerLogoUrl)
        } catch (_: Throwable) {
        }
    }

    fun setWarehouseControl(warehouseLabel: String?, onWarehouseSwitch: Runnable?) {
        val clean = if (warehouseLabel.isNullOrBlank()) "默认片库" else warehouseLabel.trim()
        workbenchState.warehouseLabel = clean
        this.warehouseSwitchAction = onWarehouseSwitch
        warehousePill.text = "⌂ 换仓 · $clean ▾"
    }

    fun setPreSearchStatus(message: String?) {
        val text = message?.trim().orEmpty()
        composePreSearchCaption = text
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = false)
            return
        }
        tier1StatusView.text = text
        tier1StatusView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setSourceSelectListener(listener: SourceSelectListener?) {
        this.sourceSelectListener = listener
    }

    fun setOnLineStateChanged(callback: Runnable?) {
        this.onLineStateChanged = callback
    }

    fun updateSourceCandidates(candidates: List<TvDetailHost.SourceCandidate>?) {
        sourceCandidates.clear()
        if (candidates != null) {
            sourceCandidates.addAll(candidates)
        }
        val keys = ArrayList<String>(sourceCandidates.size)
        var activeIdx = -1
        val activeKey = site.key ?: ""
        for (i in sourceCandidates.indices) {
            val cand = sourceCandidates[i]
            val candSite = cand.site ?: continue
            val k = candSite.key ?: ""
            keys.add(k)
            if (activeKey.isNotEmpty() && activeKey == k) {
                activeIdx = keys.size - 1
            }
        }
        workbenchState.setSources(keys, activeIdx)
        wireWorkbenchFocusLinks()
        composeBridge.requestSync(immediate = false)
    }

    private fun refreshTier1Rail() {
        composeBridge.sync()
    }

    private fun rebuildInlineLineAndEpisodeTiers(focusTag: String?) {
        val playable = !video.lines.isNullOrEmpty()
        if (!playable) {
            lastFocusedEpisodeCard = null
            tier3Cells.removeAllViews()
            tier2Section.visibility = View.GONE
            tier3Section.visibility = View.GONE
            tier2Buttons.clear()
            tier3ControlButtons.clear()
            tier3GridRows.clear()
            workbenchState.bindSource(workbenchState.activeSourceIdx, 0, 0, 0, 5)
            return
        }
        val sel =
            TvDetailHost.initialSelection(
                video,
                currentBookmark,
                host.prefs?.getString(Prefs.PREFERRED_LINE, "") ?: "",
                host.current?.selection,
                host.prefs != null && host.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false),
            )
        activeInlineLineIdx = maxOf(0, minOf(sel[0], video.lines.size - 1))
        activeInlinePage = maxOf(0, sel[1])
        renderTier3Episodes(focusTag)
    }

    private fun focusTagAfterRefresh(nextSite: Cms.Site, nextVideo: Cms.Video): String? {
        val card = tier3Cells.findFocus()
        val focused = (card as? TvEpisodeFocusCard)?.boundEpisode() ?: return null
        if (activeInlineLineIdx !in video.lines.indices) return null
        return refreshedEpisodeTag(
            site,
            video,
            video.lines[activeInlineLineIdx],
            focused,
            nextSite,
            nextVideo,
        )
    }

    private fun renderTier2Lines() {
        composeBridge.sync()
    }

    private fun selectInlineLine(
        lineIndex: Int,
        page: Int,
        keepLineFocus: Boolean,
        focusTag: String?,
    ) {
        KinoDetailWorkbenchLinesHelper.selectInlineLine(this, lineIndex, page, keepLineFocus, focusTag)
    }

    private fun renderPendingLinkActions() {
        KinoDetailWorkbenchLinesHelper.renderPendingLinkActions(this)
    }

    private fun retryPendingSource() {
        KinoDetailWorkbenchLinesHelper.retryPendingSource(this)
    }

    fun invokeWireWorkbenchFocusLinks() {
        wireWorkbenchFocusLinks()
    }

    fun renderTier3Episodes(focusTag: String?) {
        composeBridge.sync()
    }

    fun ensureHorizontalReveal(hsv: HorizontalScrollView?, target: View?) {
        if (hsv == null || target == null) return
        hsv.post {
            val center = target.left + target.width / 2
            val desiredX = maxOf(0, center - hsv.width / 2)
            if (TvGlassTier.isWeakTvGpu() || FocusMotion.isRapidKeyRepeatActive()) {
                hsv.scrollTo(desiredX, 0)
            } else {
                hsv.smoothScrollTo(desiredX, 0)
            }
        }
    }

    private fun aDp(dp: Float): Int = host.dp(dp)

    private fun wireWorkbenchFocusLinks() {}

    internal fun updateSynopsisText(raw: String?) {
        val text = cleanSynopsisText(raw)
        synopsisView.text = text
        synopsisView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        synopsisMoreBtn.visibility = if (text.length > 64) View.VISIBLE else View.GONE
        wireWorkbenchFocusLinks()
    }

    fun setDetectedSeasonCount(seasons: Int, isMovieSeries: Boolean = false) {
        val changed = detectedIsMovieSeries != isMovieSeries || seasons > detectedSeasonCount
        detectedIsMovieSeries = isMovieSeries
        if (seasons > detectedSeasonCount) {
            detectedSeasonCount = seasons
            rebuildNameplateBadges()
        }
        if (changed && composeBridge.isMounted()) {
            composeBridge.sync()
        }
    }

    fun setBookmark(bookmark: WatchHistory.Entry?) {
        val focusTag = focusTagAfterRefresh(site, video)
        this.currentBookmark = bookmark
        rebuildNameplateBadges()
        renderTier3Episodes(focusTag)
        wireWorkbenchFocusLinks()
    }

    fun setSourceLoading(message: String?) {
        setSourceRequestStatus(message, false)
    }

    fun setSourceFailure(message: String?) {
        setSourceRequestStatus(message, true)
    }

    private fun setSourceRequestStatus(message: String?, finished: Boolean) {
        val action = sourceHero(site, video, play.isEnabled && !heroRetriesSource, finished)
        if (action != SourceHero.PLAY) {
            heroRetriesSource = action == SourceHero.RETRY
            play.isEnabled = heroRetriesSource
            play.text = action.label
            DetailScreen.styleHeroPlayButton(host, play, play.hasFocus())
            wireWorkbenchFocusLinks()
        }
        setLoadingStatus(message)
    }

    fun setLoadingStatus(message: String?) {
        val text = message?.trim().orEmpty()
        composeStatusCaption = text
        if (composeBridge.isMounted()) {
            composeBridge.sync()
            return
        }
        statusView.text = text
        statusView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
    }

    fun setSeasonsAction(label: String?, action: Runnable?) {
        this.seasonsAction = action
        if (action == null || label.isNullOrBlank()) {
            seasonsBtn.visibility = View.GONE
        } else {
            seasonsBtn.text = label.trim()
            seasonsBtn.visibility = View.VISIBLE
        }
        wireWorkbenchFocusLinks()
    }

    fun setScrapeAction(action: Runnable?) {
        this.scrapeAction = action
        scrapeBtn.visibility = if (action == null) View.GONE else View.VISIBLE
        wireWorkbenchFocusLinks()
    }

    fun setAllSourceSearchAction(action: Runnable?) {
        this.allSourceSearchAction = action
        allSourceSearchBtn.visibility = View.VISIBLE
        wireWorkbenchFocusLinks()
    }

    fun getActiveInlineLineIndex(): Int = activeInlineLineIdx

    fun getActiveInlinePage(): Int = activeInlinePage

    /**
     * Patches the live detail screen in-place when async source detail / curated lookup / source
     * switching finishes, keeping the official backdrop and Douban enrichment completely intact with
     * zero screen flash.
     */
    fun bindResolvedVideo(
        resolvedSite: Cms.Site?,
        resolvedVideo: Cms.Video?,
        bookmark: WatchHistory.Entry?,
        isFavorite: Boolean,
        playLabel: String?,
        episodesButtonLabel: String?,
        episodeFileCaption: String?,
        historyCaption: String?,
    ) {
        composeBridge.runBatchedSync {
            updateInternal(
                resolvedSite,
                resolvedVideo,
                bookmark,
                isFavorite,
                playLabel,
                episodesButtonLabel,
                episodeFileCaption,
                historyCaption,
            )
        }
    }

    private fun updateInternal(
        resolvedSite: Cms.Site?,
        resolvedVideo: Cms.Video?,
        bookmark: WatchHistory.Entry?,
        isFavorite: Boolean,
        playLabel: String?,
        episodesButtonLabel: String?,
        episodeFileCaption: String?,
        historyCaption: String?,
    ) {
        val focusTag = focusTagAfterRefresh(resolvedSite ?: site, resolvedVideo ?: video)
        if (resolvedSite != null) this.site = resolvedSite
        if (resolvedVideo != null) this.video = resolvedVideo
        cover.setVideoIdentity(this.site.key ?: "", this.video)
        val knownBackdrop = this.video.backdrop?.trim().orEmpty()
        if (knownBackdrop.isNotEmpty()) {
            cover.setKnownBackdropUrl(knownBackdrop)
        }
        this.currentBookmark = bookmark

        val playable = Cms.hasPlayableLines(this.video)
        heroRetriesSource = false
        play.isEnabled = playable
        play.text = if (!playLabel.isNullOrEmpty()) playLabel else "► 开始播放"
        composeBridge.sync()
        if (playable &&
            !autoPlayDetailTriggered &&
            host.prefs != null &&
            host.prefs.getBoolean(Prefs.AUTO_PLAY_DETAIL, false)
        ) {
            autoPlayDetailTriggered = true
            play.postDelayed(
                {
                    if (!host.isFinishing && !host.isDestroyed && play.isAttachedToWindow && play.isEnabled) {
                        play.performClick()
                    }
                },
                260L,
            )
        }
        DetailScreen.styleHeroPlayButton(host, play, play.hasFocus())
        episodesBtn.isEnabled = playable
        episodesBtn.visibility = View.GONE
        if (!episodesButtonLabel.isNullOrEmpty()) {
            episodesBtn.text = episodesButtonLabel
        }
        setFavorite(isFavorite)

        val continueLine =
            formatContinuePlaySubtitle(bookmark, episodeFileCaption, historyCaption)
        if (continueLine.isNotEmpty()) {
            episodeFileView.text = continueLine
            episodeFileView.visibility = View.VISIBLE
            historyView.text = ""
            historyView.visibility = View.GONE
        } else {
            episodeFileView.text = episodeFileCaption ?: ""
            episodeFileView.visibility =
                if (episodeFileView.text.isNotEmpty()) View.VISIBLE else View.GONE
            historyView.text = historyCaption ?: ""
            historyView.visibility = if (historyView.text.isNotEmpty()) View.VISIBLE else View.GONE
        }

        val resolvedDesc = cleanSynopsisText(this.video.description)
        val curOfficial = officialDetails
        if (resolvedDesc.isNotEmpty() &&
            (synopsisView.text.length < 18 ||
                curOfficial == null ||
                curOfficial.intro.isEmpty())
        ) {
            updateSynopsisText(resolvedDesc)
        }
        if ((curOfficial == null || curOfficial.cast.isEmpty()) &&
            true
        ) {
            populateCast(
                ImmersivePoster.parseCastNamesFallback(this.video.director, this.video.actor),
            )
        }
        if (cover.visibility == View.VISIBLE) {
            val hasValidBackdrop = cover.backdrop.rawBitmap.let { it != null && !it.isRecycled }
            val posterUrl = this.video.poster?.trim().orEmpty()
            if (posterUrl.isNotEmpty() && !hasValidBackdrop) {
                host.poster(posterUrl, cover.image, true)
            }
            if (knownBackdrop.isNotEmpty() && !hasValidBackdrop) {
                cover.setKnownBackdropUrl(knownBackdrop)
            }
            // Preserve already-locked canonical official artwork across source switches
            if (officialDetails == null || !hasValidBackdrop || headerLogoUrl.isEmpty()) {
                cover.retryArtworkWithEnrichedMeta(this.video, officialDetails, headerLogoUrl.isEmpty())
            }
        }
        rebuildInlineLineAndEpisodeTiers(focusTag)
        refreshTier1Rail()
        rebuildNameplateBadges()
        wireWorkbenchFocusLinks()
    }

    fun updateEpisodeCaption(caption: String?, buttonLabel: String?) {
        if (caption != null) {
            val continueLine = formatContinuePlaySubtitle(currentBookmark, caption, "")
            composeHistoryCaption = if (continueLine.isNotEmpty()) continueLine else caption
            if (!composeBridge.isMounted()) {
                if (continueLine.isNotEmpty()) {
                    episodeFileView.text = continueLine
                    episodeFileView.visibility = View.VISIBLE
                    historyView.visibility = View.GONE
                } else {
                    episodeFileView.text = caption
                    episodeFileView.visibility = if (caption.isEmpty()) View.GONE else View.VISIBLE
                }
            }
        }
        if (!buttonLabel.isNullOrEmpty()) {
            episodesBtn.text = buttonLabel
        }
        rebuildNameplateBadges()
    }

    fun buildNameplatePill(
        text: String,
        textColor: Int,
        fillColor: Int,
        strokeColor: Int,
    ): TextView {
        val pill = host.text(text, 12.5f, textColor)
        pill.isSingleLine = true
        pill.setTypeface(null, Typeface.BOLD)
        pill.includeFontPadding = false
        pill.setPadding(host.dp(10f), host.dp(4.5f), host.dp(10f), host.dp(4.5f))
        pill.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(fillColor)
            cornerRadius = host.dpPx(8f).toFloat()
            setStroke(kotlin.math.max(1, host.dpPx(0.8f)), strokeColor)
        }
        return pill
    }

    fun rebuildNameplateBadges() {
        composeBridge.sync()
    }

    fun buildNativeRatingItem(brand: Int, scoreText: String, tag: String): LinearLayout {
        return createRatingItem(host, brand, scoreText, tag)
    }

    private fun applyRatings(dbScore: Double, rtPercent: Int) {
        if (dbScore in 2.0..9.9) {
            resolvedDouban = dbScore
        }
        if (rtPercent in 1..100) {
            resolvedRt = rtPercent
        }
        rebuildNameplateBadges()
        composeBridge.sync()
    }

    private fun populateCast(members: List<ImmersivePoster.CastMember>?) {
        composeBridge.sync()
    }

    private fun styleHeartFavorite(focused: Boolean, selected: Boolean) {
        val hadBg = favorite.background is GradientDrawable
        val d = DetailScreen.reuseOrCreatePillDrawable(favorite, host.dp(23f).toFloat())
        if (focused) {
            d.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
            d.setStroke(maxOf(2, host.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            favorite.setTextColor(if (selected) 0xffd92d20.toInt() else TvDesignTokens.TEXT_ON_FOCUS)
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.BOLD)
                favorite.elevation = 0f
            }
            val s = if (host.reduced) 1f else TvDesignTokens.PILL_FOCUS_SCALE
            DetailScreen.applyButtonFocusScale(host, favorite, s, 130)
        } else if (selected) {
            d.setColor(0x36ff3b30)
            d.setStroke(maxOf(1, host.dp(1.25f)), 0x80ff453a.toInt())
            favorite.setTextColor(0xffff7a72.toInt())
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.BOLD)
                favorite.elevation = 0f
            }
            DetailScreen.applyButtonFocusScale(host, favorite, 1f, 130)
        } else {
            d.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
            d.setStroke(maxOf(1, host.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
            favorite.setTextColor(TvDesignTokens.TEXT_SECONDARY)
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.NORMAL)
                favorite.elevation = 0f
            }
            DetailScreen.applyButtonFocusScale(host, favorite, 1f, 130)
        }
        if (!hadBg) {
            if (TvGlassTier.isWeakTvGpu()) favorite.setTypeface(null, Typeface.BOLD)
            favorite.setPadding(host.dp(18f), host.dp(10f), host.dp(18f), host.dp(10f))
        }
    }

    fun setFavorite(selected: Boolean) {
        favorite.text = if (selected) "♥ 已收藏" else "♡ 收藏"
        favorite.isSelected = selected
        favorite.contentDescription = if (selected) "已收藏，点击取消收藏" else "收藏"
        styleHeartFavorite(favorite.hasFocus(), selected)
        composeBridge.sync()
    }

    private fun updateScrollCueForScrollY(scrollY: Int) {}

    private fun startScrollCueBob() {}

    private fun stopScrollCueBob() {}

    companion object {
        private val RX_YEAR4: Pattern = Pattern.compile("\\d{4}")
        private val SCROLL_CUE_INTERPOLATOR = AccelerateDecelerateInterpolator()

        const val RATING_IMDB: Int = 1
        const val RATING_TMDB: Int = 2
        const val RATING_DOUBAN: Int = 3
        const val RATING_RT: Int = 4
        const val RATING_POPCORN: Int = 5
        const val RATING_MC: Int = 6

        @JvmStatic
        fun computeDetailLogoMaxBoundsDp(windowHeightPx: Int, density: Float): IntArray {
            return KinoUiLayoutPolicy.computeDetailLogoMaxBoundsDp(windowHeightPx, density)
        }

        @JvmStatic
        fun computeBreathingHeightPx(windowHeightPx: Int, topInsetPx: Int, density: Float): Int {
            return KinoUiLayoutPolicy.computeBreathingHeightPx(windowHeightPx, topInsetPx, density)
        }

        @JvmStatic
        fun computeBottomAnchoredInnerBreathingPx(
            scrollViewportH: Int,
            heroHeightPx: Int,
            minInnerGapPx: Int,
            bottomMarginPx: Int,
        ): Int {
            return KinoUiLayoutPolicy.computeBottomAnchoredInnerBreathingPx(
                scrollViewportH,
                heroHeightPx,
                minInnerGapPx,
                bottomMarginPx,
            )
        }

        @JvmStatic
        fun computeWorkbenchFoldGapPx(
            scrollViewportH: Int,
            heroBottomPx: Int,
            minGapPx: Int,
            maxExtraGapPx: Int,
        ): Int {
            return KinoUiLayoutPolicy.computeWorkbenchFoldGapPx(
                scrollViewportH,
                heroBottomPx,
                minGapPx,
                maxExtraGapPx,
            )
        }

        @JvmStatic
        fun computeScrollCueAlpha(scrollY: Int, fadeRangePx: Int): Float {
            return KinoUiLayoutPolicy.computeScrollCueAlpha(scrollY, fadeRangePx)
        }

        @JvmStatic
        fun computeScrollTopMarginPx(topInsetPx: Int): Int {
            return KinoUiLayoutPolicy.computeScrollTopMarginPx(topInsetPx)
        }

        @JvmStatic
        fun computeInnerBreathingHeightPx(windowHeightPx: Int, topInsetPx: Int, density: Float): Int {
            return KinoUiLayoutPolicy.computeInnerBreathingHeightPx(windowHeightPx, topInsetPx, density)
        }

        private fun extractTitleSubtitle(video: Cms.Video): String {
            return KinoDetailScreenFormatSupport.extractTitleSubtitle(video)
        }

        @JvmStatic
        @JvmOverloads
        fun formatSourcePillLabel(
            cand: TvDetailHost.SourceCandidate?,
            isActive: Boolean,
            isRecommended: Boolean = false,
        ): String {
            return KinoDetailScreenFormatSupport.formatSourcePillLabel(cand, isActive, isRecommended)
        }

        // A resolved detail may reorder episodes or renew their signed URLs. Never reuse the old
        // numeric grid tag across a source switch or when a repeated label is ambiguous.
        @JvmStatic
        fun refreshedEpisodeTag(
            previousSite: Cms.Site?,
            previous: Cms.Video?,
            oldLine: Cms.Line?,
            focused: Cms.Episode?,
            nextSite: Cms.Site?,
            next: Cms.Video?,
        ): String? {
            return KinoDetailWorkbenchLinesHelper.refreshedEpisodeTag(
                previousSite,
                previous,
                oldLine,
                focused,
                nextSite,
                next,
            )
        }

        private fun isVisibleButton(list: List<Button>, id: Int): Boolean {
            for (b in list) {
                if (b.id == id && b.visibility == View.VISIBLE) return true
            }
            return false
        }

        private fun wireHorizontalRow(row: List<Button>, upId: Int, downId: Int) {
            KinoDetailWorkbenchLinesHelper.wireHorizontalRow(row, upId, downId)
        }

        @JvmStatic
        fun cleanSynopsisText(raw: String?): String {
            return KinoUiLayoutPolicy.cleanSynopsisText(raw)
        }

        @JvmStatic
        fun sourceHero(
            site: Cms.Site?,
            video: Cms.Video?,
            hasPlayAction: Boolean,
            finished: Boolean,
        ): SourceHero {
            if (hasPlayAction && Cms.hasPlayableLines(video)) return SourceHero.PLAY
            if (!finished) return SourceHero.LOADING
            return if (site != null &&
                !TvCuratedHome.isCuratedSite(site) &&
                video != null &&
                !video.id.isNullOrBlank()
            ) {
                SourceHero.RETRY
            } else {
                SourceHero.UNAVAILABLE
            }
        }

        @JvmStatic
        fun formatContinuePlaySubtitle(
            bookmark: WatchHistory.Entry?,
            episodeFileCaption: String?,
            historyCaption: String?,
        ): String {
            return KinoDetailScreenFormatSupport.formatContinuePlaySubtitle(
                bookmark,
                episodeFileCaption,
                historyCaption,
            )
        }

        @JvmStatic
        fun formatEpisodeFileCaption(line: Cms.Line?, episode: Cms.Episode?): String {
            return KinoUiLayoutPolicy.formatEpisodeFileCaption(line, episode)
        }

        @JvmStatic
        fun extractFilenameFromUrl(rawUrl: String?): String {
            return KinoUiLayoutPolicy.extractFilenameFromUrl(rawUrl)
        }

        @JvmStatic
        fun extractRawHttpPath(url: String?): String {
            return KinoUiLayoutPolicy.extractRawHttpPath(url)
        }

        @JvmStatic
        fun createRatingItem(
            host: MainActivity,
            brand: Int,
            scoreText: String,
            tag: String,
        ): LinearLayout {
            return KinoDetailCustomViews.createRatingItem(host, brand, scoreText, tag)
        }

        @JvmStatic
        fun heroSidePaddingDp(screenWidthDp: Float): Int {
            return KinoDetailScreenFormatSupport.heroSidePaddingDp(screenWidthDp)
        }

        @JvmStatic
        fun heroBreathingDp(screenHeightDp: Float): Int {
            return KinoDetailScreenFormatSupport.heroBreathingDp(screenHeightDp)
        }

        @JvmStatic
        fun castAvatarAccent(name: String?): Int {
            return KinoDetailCustomViews.castAvatarAccent(name)
        }
    }
}
