// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
// Legacy Hero View classes removed; Compose renders Home Hero natively.
import java.io.File
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt
import org.json.JSONObject

/** Recent history above one category-based, vertically browsed library. */
internal class HomeScreen(@JvmField val a: MainActivity, @JvmField var site: Cms.Site) {

    private var navigationUntil: Long = 0L
    @JvmField var navigationBusy: Boolean = false
    @JvmField var viewportPostersDeferred: Boolean = false
    private var deferredFocusWork: Runnable? = null

    // Legacy HomeCuratedRenderer removed; Compose Home owns curated rendering.
    @JvmField internal val composeBridge: com.poixtig.kino.compose.KinoComposeHomeBridge =
        com.poixtig.kino.compose.KinoComposeHomeBridge(this)
    @JvmField val COLUMNS: Int
    @JvmField val navScale: Float
    @JvmField var sourceSwitchSerial: Long = 0L
    @JvmField var pendingSwitchAnchor: HomeSourceSwitchAnchor? = null
    @JvmField val tabIds: MutableMap<View, String> = HashMap()
    @JvmField val historyCards: MutableList<View> = ArrayList()
    @JvmField val tabs: MutableList<View> = ArrayList()
    @JvmField val rows: MutableList<MutableList<View>> = ArrayList()
    @JvmField var historyHost: LinearLayout? = null
    @JvmField var content: LinearLayout? = null
    @JvmField var curatedHost: LinearLayout? = null
    @JvmField var curatedHeroBtn: View? = null
    @JvmField var curatedHeroHeightPx: Int = 0
    @JvmField var heroBackdropStage: View? = null
    @JvmField var heroAmbientPlaceholder: View? = null
    @JvmField var heroArt: ImageView? = null
    @JvmField var heroFeatherScrim: View? = null
    @JvmField var heroBackdropStageHeightPx: Int = 0
    @JvmField var heroEyebrowView: TextView? = null
    @JvmField var heroArtisticTitle: TvArtisticTitleView? = null
    @JvmField var heroMetaRow: LinearLayout? = null
    @JvmField var heroMetaTv: TextView? = null
    @JvmField var heroScorePill: TextView? = null
    @JvmField var heroDescTv: TextView? = null
    @JvmField var heroDotsRow: LinearLayout? = null
    @JvmField var heroSwipeHint: TextView? = null
    @JvmField var heroSyncLeftEdge: Runnable? = null
    @JvmField var activeHeroList: List<Cms.Video>? = null
    @JvmField var activeHeroDisplayKey: String = ""
    @JvmField var heroPreviewActive: Boolean = false
    @JvmField var pendingHeroPreview: Runnable? = null
    @JvmField var deferredHeroDisplay: Runnable? = null
    @JvmField var heroPreviewAnchorView: View? = null
    @JvmField val heroPreviewToken: IntArray = IntArray(1)
    @JvmField var lastHeroAmbientC0: Int = 0
    @JvmField var lastHeroAmbientC1: Int = 0
    @JvmField val heroBottomEdgeColors: WeakHashMap<Bitmap, IntArray> = WeakHashMap()
    @JvmField val heroImageToken: IntArray = IntArray(1)
    @JvmField var pendingHeroLoad: Runnable? = null
    @JvmField var pendingHeroPrewarm: Runnable? = null
    @JvmField var pendingColdMovieShelf: Runnable? = null
    @JvmField var crossShelfTarget: View? = null
    @JvmField var shelfKeySequence: Int = 0
    @JvmField var tvContentLeftPadPx: Int = 0
    @JvmField var tvContentRightPadPx: Int = 0
    @JvmField var tvHeroHiddenTopPadDp: Int = 0
    @JvmField var fullBleedTvHero: Boolean = false
    @JvmField val curatedHistoryCards: MutableList<View> = ArrayList()
    @JvmField val curatedDramaCards: MutableList<View> = ArrayList()
    @JvmField val curatedMovieCards: MutableList<View> = ArrayList()
    @JvmField val curatedAnimeCards: MutableList<View> = ArrayList()
    @JvmField val curatedVarietyCards: MutableList<View> = ArrayList()
    @JvmField var curatedFirstShelfHost: LinearLayout? = null
    @JvmField var sourceLibraryHost: LinearLayout? = null
    @JvmField var lastCuratedHistorySig: String = ""
    @JvmField var curatedCatalog: TvCuratedHome.Catalog? = null
    @JvmField var curatedHeroIndex: Int = 0
    @JvmField var categoryScroll: HorizontalScrollView? = null
    @JvmField var filters: CategoryFlow? = null
    @JvmField var inlineFilters: InlineFilters? = null
    @JvmField var ambient: HomeAmbient? = null
    @JvmField var status: TextView? = null
    @JvmField var composeStatusMessage: String = ""
    @JvmField var composeErrorDetail: String = ""
    @JvmField var libraryErrorCard: LinearLayout? = null
    @JvmField var libraryErrorDetail: TextView? = null
    @JvmField var libraryRetryBtn: TextView? = null
    @JvmField var librarySwitchBtn: TextView? = null
    @JvmField var source: TextView? = null
    @JvmField var filterToggle: TextView? = null
    @JvmField var more: TextView? = null
    @JvmField var earlier: TextView? = null
    @JvmField var allHistory: TextView? = null
    @JvmField var libraryAction: TextView? = null
    @JvmField var ticket: Int = 0
    @JvmField var request: Int = 0
    @JvmField var posterWidth: Int = 0
    @JvmField var gridEpoch: Int = 0
    @JvmField var lastPosterTrimRow: Int = -1
    @JvmField var pendingGrid: Runnable? = null
    @JvmField var pendingTabSwitch: Runnable? = null

    /** Tag of the card that should take focus once drawn after "加载更多". */
    @JvmField var pendingFocus: String? = null

    @JvmField var busy: Boolean = false
    @JvmField var buildingTabs: Boolean = false
    @JvmField var applyingFilters: Boolean = false
    @JvmField var snapshot: Snapshot? = null
    @JvmField var state: State? = null
    @JvmField var retainedRoot: FrameLayout? = null
    @JvmField var retainedBody: LinearLayout? = null
    @JvmField var retainedScroll: ScrollView? = null
    @JvmField var retainedDock: HomeDock? = null
    @JvmField var retainedWidth: Int = 0
    @JvmField var retainedHeight: Int = 0
    @JvmField var retainedEngineEpoch: Int = 0
    @JvmField var retainedFontScale: Float = 0f
    @JvmField var retainedAppearance: Map<String, Any?>? = null

    @JvmField var pendingAnchorLayoutListener: ViewTreeObserver.OnGlobalLayoutListener? = null
    @JvmField var pendingAnchorLayoutHost: View? = null

    private val tmpVisibleRect = Rect()
    private val anchorTargetLoc = IntArray(2)
    private val anchorScrollLoc = IntArray(2)

    init {
        navScale = Prefs.clampNavScale(a.prefs.getInt(Prefs.NAV_SCALE_PERCENT, 100)) / 100f
        val rawCols =
            TvLayoutPolicy.responsiveHomeColumns(
                a.windowWidth() / a.resources.displayMetrics.density,
                a.prefs.getInt(Prefs.HOME_COLUMNS, 5),
                a.formFactor,
                a.isPortrait(),
            )
        COLUMNS = if (a.isTvDevice()) minOf(6, maxOf(4, rawCols)) else rawCols
    }

    class Snapshot(
        @JvmField val videos: MutableList<Cms.Video>,
        @JvmField val categories: MutableList<Cms.Category>,
        @JvmField val skip: String,
        @JvmField val pages: Int,
    ) {
        @JvmField var time: Long = System.currentTimeMillis()
        @JvmField var filterSchema: String = "{}"
        @JvmField var recommendationsPending: Boolean = false
    }

    /** Navigation-entry state survives detail/back without changing the active category. */
    class State(@JvmField var site: String) {
        @JvmField var category: String = ""
        @JvmField var engineEpoch: Int = 0
        @JvmField var videos: MutableList<Cms.Video> = ArrayList()
        @JvmField var page: Int = 1
        @JvmField var pages: Int = 1
        @JvmField var windowStart: Int = 0
        @JvmField var ready: Boolean = false
        @JvmField var initialized: Boolean = false
        @JvmField var filtersExpanded: Boolean = false
        @JvmField var library: Boolean = false
        @JvmField var categoryFailed: Boolean = false
        @JvmField var activeFilterNote: String = ""
        @JvmField var activeFilterLocalFallback: Boolean = false
        @JvmField var homeScroll: Int = 0
        @JvmField var libraryScroll: Int = 0
        @JvmField var homeFocus: String? = null
        @JvmField var libraryFocus: String? = null
        @JvmField var snapshot: Snapshot? = null
        @JvmField val selectedFilters: MutableMap<String, String> = LinkedHashMap()
        @JvmField val categoryCache: MutableMap<String, Cms.Listing> = HashMap()
    }

    class StartupCache(
        @JvmField val siteKey: String,
        @JvmField val curated: TvCuratedHome.Catalog,
        @JvmField val library: Snapshot?,
    )

    open class CuratedShelfViewport(activity: MainActivity) : HorizontalScrollView(activity) {
        @JvmField var holdPosition: Runnable? = null
        @JvmField var pendingCards: Runnable? = null

        fun completePendingCards() {
            val fill = pendingCards
            pendingCards = null
            fill?.run()
        }
    }

    // Pure horizontal geometry. The destination row can be vertically below the screen;
    // intersecting with its actual horizontal viewport keeps offscreen posters out of the search.
    class ShelfColumn<T>(left: Int, right: Int, clipLeft: Int, clipRight: Int) {
        @JvmField val left: Int = maxOf(clipLeft, minOf(clipRight, left))
        @JvmField val right: Int = maxOf(clipLeft, minOf(clipRight, right))
        @JvmField var target: T? = null
        private var bestDistance: Int = Int.MAX_VALUE
        private var bestOverlap: Int = -1
        private var bestReadable: Boolean = false

        fun consider(candidate: T, left: Int, right: Int, clipLeft: Int, clipRight: Int) {
            val visibleLeft = maxOf(left, clipLeft)
            val visibleRight = minOf(right, clipRight)
            if (visibleLeft >= visibleRight) return
            val readable = (visibleRight - visibleLeft) * 2 >= right - left
            val distance = abs((this.left + this.right) - (visibleLeft + visibleRight))
            val overlap = maxOf(0, minOf(this.right, visibleRight) - maxOf(this.left, visibleLeft))
            val nearer =
                distance < bestDistance || (distance == bestDistance && overlap > bestOverlap)
            if (target == null || (readable && !bestReadable) || (readable == bestReadable && nearer)) {
                target = candidate
                bestReadable = readable
                bestDistance = distance
                bestOverlap = overlap
            }
        }
    }

    // A single trailing callback for a burst, not a posted task or a tree walk for every frame.
    private val settleNavigation: Runnable =
        object : Runnable {
            override fun run() {
                if (!navigationBusy) return
                val remaining = navigationUntil - SystemClock.uptimeMillis()
                if (remaining > 0 && active()) {
                    a.ui.postDelayed(this, remaining)
                    return
                }
                navigationBusy = false
                val work = deferredFocusWork
                deferredFocusWork = null
                val scan = viewportPostersDeferred
                viewportPostersDeferred = false
                if (!active() || a.current == null || a.current!!.retainedHome !== this@HomeScreen) {
                    return
                }
                val sy = a.scroll?.scrollY ?: 0
                syncBackdropScrollState(sy)
                ambient?.let { amb ->
                    amb.setNavigationPaused(false)
                    amb.setScrollReveal(HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx))
                    if (fullBleedTvHero &&
                        lastHeroAmbientC0 != 0 &&
                        !shouldAllowCardAmbientFollow(true, sy, heroBackdropStageHeightPx)
                    ) {
                        amb.followHeroColors(lastHeroAmbientC0, lastHeroAmbientC1)
                    }
                }
                work?.run()
                if (scan && curatedHost != null) resumeVisibleMissingPosters(curatedHost)
                if (content != null) resumeVisibleMissingPosters(content)
            }
        }

    fun isNavigating(): Boolean = navigationBusy

    fun beginNavigation() {
        if (!active()) return
        navigationUntil = SystemClock.uptimeMillis() + NAVIGATION_QUIET_MS
        if (navigationBusy) return
        navigationBusy = true
        ambient?.setNavigationPaused(true)
        a.ui.postDelayed(settleNavigation, NAVIGATION_QUIET_MS)
    }

    fun finishFocusedWork(owner: View, work: Runnable) {
        if (!navigationBusy) {
            if (active() && owner.hasFocus()) work.run()
            return
        }
        deferredFocusWork = Runnable {
            if (active() && owner.hasFocus() && owner.isShown) work.run()
        }
    }

    fun active(): Boolean = ticket == a.generation && !a.isFinishing

    fun show() {
        val startupCache = a.startupHomeCache
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed()
        }
        a.renderPage("", "", true)
        ambient = a.homeAmbient
        ticket = a.generation
        a.current?.home = true
        var st = a.current?.homeState
        if (st == null || site.key != st.site || st.engineEpoch != a.engineEpoch) {
            st = State(site.key).also { it.engineEpoch = a.engineEpoch }
            a.current?.homeState = st
        }
        state = st

        val tvLeftDock = a.homeDock != null && a.homeDock!!.tvLeft
        val tvTopBar = a.homeDock != null && a.homeDock!!.tvTopLabeled
        val bottomDock = !tvLeftDock && a.useBottomDock()
        val rightPadDp =
            if (a.isTvDevice()) {
                maxOf(48, a.homeDock?.sideMarginDp ?: 48)
            } else {
                a.homeDock?.sideMarginDp ?: 44
            }
        val bottomPadDp = maxOf(86, (50f * navScale).roundToInt() + 36)
        val density = maxOf(0.5f, a.resources.displayMetrics.density)
        val leftPadDp =
            if (tvLeftDock) {
                val dock = a.homeDock
                if (dock != null) {
                    maxOf(64, (dock.contentLeftInsetPx() / density).roundToInt())
                } else {
                    maxOf(64, (46f * navScale).roundToInt() + 18)
                }
            } else {
                rightPadDp
            }
        val topPadDp = if (tvTopBar) a.homeDock?.topOverlayInsetDp() ?: 84 else 28
        tvHeroHiddenTopPadDp = topPadDp
        fullBleedTvHero = !a.privateMode && (tvTopBar || tvLeftDock)
        tvContentLeftPadPx =
            if (tvLeftDock && a.homeDock != null) {
                a.homeDock!!.contentLeftInsetPx()
            } else {
                a.dp(leftPadDp.toFloat())
            }
        tvContentRightPadPx = a.dp(rightPadDp.toFloat())
        if (bottomDock) {
            a.body!!.setPadding(a.dp(18f), a.dp(16f), a.dp(18f), a.dp(bottomPadDp.toFloat()))
        } else if (fullBleedTvHero) {
            a.body!!.setPadding(0, 0, 0, a.dp(48f))
        } else {
            a.body!!.setPadding(
                a.dp(leftPadDp.toFloat()),
                a.dp(topPadDp.toFloat()),
                a.dp(rightPadDp.toFloat()),
                a.dp(48f),
            )
        }
        a.body!!.clipChildren = false
        a.body!!.clipToPadding = false
        KinoObsidianBadges.prewarmCommonAsync(a)
        a.body!!.background = null
        a.scroll!!.clipChildren = false
        a.scroll!!.background = null

        val width = a.windowWidth() / a.resources.displayMetrics.density
        val marginDp = if (bottomDock) 36 else leftPadDp + rightPadDp
        posterWidth = maxOf(48, ((width - marginDp - (COLUMNS - 1) * 18) / COLUMNS).toInt() - 8)
        curatedHeroHeightPx = 0
        heroBackdropStageHeightPx = 0
        if (tvLeftDock && !fullBleedTvHero) {
            val homeTitle = a.text("首页", 28f, MainActivity.WHITE)
            homeTitle.setTypeface(null, Typeface.BOLD)
            a.body!!.addView(homeTitle)
            a.gap(a.body!!, 18)
        }

        val tvScroller = if (a.isTvDevice() && a.scroll is TvScrollView) a.scroll as TvScrollView else null
        if (!a.privateMode) {
            val cHost: LinearLayout =
                if (tvScroller != null) TvScrollView.ViewportLinearLayout(a, tvScroller) else a.vertical()
            curatedHost = cHost
            cHost.tag = "home-curated-host"
            cHost.background = null
            cHost.clipChildren = false
            cHost.clipToPadding = false
            a.body!!.addView(cHost, LinearLayout.LayoutParams(-1, -2))
            val initialCatalog = startupCache?.curated ?: TvCuratedHome.peekOrSeed(a)
            curatedCatalog = initialCatalog
            val curatedStart = SystemClock.elapsedRealtime()
            renderCuratedSection(initialCatalog)
            if (!a.layoutReady) {
                a.startupCuratedBuildMs = SystemClock.elapsedRealtime() - curatedStart
                a.startupDramaCards = curatedDramaCards.size
            }
            val curatedTicket = ticket
            if (!initialCatalog.live || initialCatalog.stale) {
                val refreshCurated = Runnable {
                    if (!active() ||
                        curatedTicket != ticket ||
                        a.current == null ||
                        !a.current!!.home ||
                        hasModalDialogOpen()
                    ) {
                        return@Runnable
                    }
                    TvCuratedHome.loadAsync(a) { fresh ->
                        val applyFresh =
                            object : Runnable {
                                override fun run() {
                                    if (!active() ||
                                        curatedTicket != ticket ||
                                        fresh == null ||
                                        a.current == null ||
                                        !a.current!!.home ||
                                        hasModalDialogOpen()
                                    ) {
                                        return
                                    }
                                    if (busy || navigationBusy) {
                                        a.ui.postDelayed(this, 220L)
                                        return
                                    }
                                    val curCat = curatedCatalog
                                    if (!fresh.live && curCat != null && !curCat.live) {
                                        return
                                    }
                                    if (curCat != null &&
                                        curCat.live &&
                                        (fresh === curCat || TvCuratedHome.sameCatalogVisuals(curCat, fresh))
                                    ) {
                                        curatedCatalog = fresh
                                        return
                                    }
                                    val curF = a.currentFocus
                                    val curTag = curF?.tag as? String
                                    val restoreCuratedTag =
                                        if (curTag != null && curTag.startsWith("home-curated-")) curTag else null
                                    curatedCatalog = fresh
                                    renderCuratedSection(fresh)
                                    wireNavigation()
                                    val host = curatedHost
                                    val anchor = pendingSwitchAnchor
                                    if (restoreCuratedTag != null && host != null) {
                                        if (anchor == null || anchor.consumed || anchor.userMovedFocus) {
                                            val match = host.findViewWithTag<View>(restoreCuratedTag)
                                            if (match != null && match.isShown) {
                                                match.requestFocus()
                                            } else {
                                                val fallback = firstVisibleCuratedFocusTarget()
                                                if (fallback != null && fallback.isShown) {
                                                    fallback.requestFocus()
                                                }
                                            }
                                        }
                                    } else if (anchor != null &&
                                        anchor.canApplyFocus(
                                            ticket,
                                            sourceSwitchSerial,
                                            site.key,
                                            hasModalDialogOpen(),
                                        )
                                    ) {
                                        alignSwitchAnchorIfActive(false)
                                    }
                                }
                            }
                        applyFresh.run()
                    }
                }
                val refreshDelay = curatedCatalogRefreshDelayMs(initialCatalog.live, initialCatalog.stale)
                if (refreshDelay <= 0L) {
                    a.ui.post(refreshCurated)
                } else {
                    a.ui.postDelayed(refreshCurated, refreshDelay)
                }
            }
        }

        val belowHeroWrap: LinearLayout =
            if (fullBleedTvHero) {
                (if (tvScroller != null) TvScrollView.ViewportLinearLayout(a, tvScroller) else a.vertical()).also {
                    it.background = null
                    it.clipChildren = false
                    it.clipToPadding = false
                    it.setPadding(tvContentLeftPadPx, 0, tvContentRightPadPx, 0)
                    a.body!!.addView(it, LinearLayout.LayoutParams(-1, -2))
                }
            } else {
                a.body!!
            }

        val hHost = a.vertical()
        historyHost = hHost
        hHost.background = null
        hHost.clipChildren = false
        hHost.clipToPadding = false
        belowHeroWrap.addView(hHost, LinearLayout.LayoutParams(-1, -2))
        historySection()

        val libraryParent = a.vertical()
        sourceLibraryHost = libraryParent
        libraryParent.tag = "home-source-library-host"
        libraryParent.background = null
        libraryParent.clipChildren = false
        libraryParent.clipToPadding = false
        val showSourceLibrary = TvHomeSections.isVisible(a, TvHomeSections.ID_SOURCE_LIBRARY)
        libraryParent.visibility = if (showSourceLibrary) View.VISIBLE else View.GONE
        belowHeroWrap.addView(libraryParent, LinearLayout.LayoutParams(-1, -2))

        val heading = a.row()
        heading.background = null
        heading.gravity = Gravity.CENTER_VERTICAL
        heading.clipChildren = false
        heading.clipToPadding = false
        heading.setPadding(0, a.dp(10f), 0, a.dp(14f))
        val title = a.text("片库", 24f, TvDesignTokens.TEXT_PRIMARY)
        title.setTypeface(null, Typeface.BOLD)
        heading.addView(title, LinearLayout.LayoutParams(-2, -2))

        val formattedSiteName = SourceDisplayName.format(a, site.name)
        val srcPill = pill(formattedSiteName, "source-switcher") { a.chooseSources() }
        source = srcPill
        val pillPadH = a.dp((14f * navScale).roundToInt().toFloat())
        srcPill.setPadding(pillPadH, 0, pillPadH, 0)
        srcPill.compoundDrawablePadding = a.dp(9f)
        srcPill.onFocusChangeListener = View.OnFocusChangeListener { _, f -> styleSource(f) }
        styleSource(false)
        srcPill.maxWidth = a.dp((220f * maxOf(1f, navScale)).roundToInt().toFloat())
        srcPill.contentDescription = "当前线路：$formattedSiteName，按确认键切换"
        val sourceSize = LinearLayout.LayoutParams(-2, a.dp((38f * navScale).roundToInt().toFloat()))
        sourceSize.leftMargin = a.dp(14f)
        heading.addView(srcPill, sourceSize)

        val fToggle = pill("筛选", "home-filters", Runnable(::showFilters))
        filterToggle = fToggle
        fToggle.setPadding(pillPadH, 0, pillPadH, 0)
        UiCompat.setDefaultFocusHighlightEnabled(fToggle, false)
        fToggle.onFocusChangeListener = View.OnFocusChangeListener { _, f -> styleFilterToggle(f) }
        styleFilterToggle(false)
        fToggle.visibility =
            if (SourceController.isConfigOrNetdiskSite(site)) View.GONE else View.VISIBLE
        val filterSize = LinearLayout.LayoutParams(-2, a.dp((38f * navScale).roundToInt().toFloat()))
        filterSize.leftMargin = a.dp(10f)
        heading.addView(fToggle, filterSize)

        val libAction = pill("打开片库", "home-open-source-library", Runnable(::openSourceLibrary))
        libraryAction = libAction
        libAction.visibility = View.GONE
        heading.addView(libAction, LinearLayout.LayoutParams(filterSize))

        libraryParent.addView(heading)

        val flow = CategoryFlow(a, Runnable(::wireNavigation))
        filters = flow
        flow.setPadding(0, a.dp(2f), 0, a.dp(8f))
        val catScroll = HorizontalScrollView(a)
        categoryScroll = catScroll
        catScroll.tag = "home-category-scroll"
        catScroll.background = null
        catScroll.isHorizontalScrollBarEnabled = false
        catScroll.overScrollMode = View.OVER_SCROLL_NEVER
        catScroll.isFocusable = false
        catScroll.clipToPadding = false
        catScroll.addView(flow, FrameLayout.LayoutParams(-2, -2))
        libraryParent.addView(catScroll, LinearLayout.LayoutParams(-1, -2))

        val inFilters = InlineFilters(this)
        inlineFilters = inFilters
        libraryParent.addView(inFilters, LinearLayout.LayoutParams(-1, -2))

        val statusTv = a.text("正在整理片单…", 14f, TvDesignTokens.TEXT_SECONDARY)
        status = statusTv
        statusTv.setPadding(a.dp(4f), a.dp(12f), a.dp(4f), a.dp(12f))
        val statusLp = LinearLayout.LayoutParams(-2, -2)
        statusLp.topMargin = a.dp(6f)
        statusLp.bottomMargin = a.dp(8f)
        libraryParent.addView(statusTv, statusLp)

        val errCard = a.vertical().apply {
            tag = "home-library-error-card"
            visibility = View.GONE
            clipChildren = false
            clipToPadding = false
            setPadding(a.dp(24f), a.dp(20f), a.dp(24f), a.dp(20f))
            background = TvSurface.rounded(
                TvDesignTokens.SURFACE_GLASS_MID,
                a.dp(22f).toFloat(),
                TvDesignTokens.STROKE_SPECULAR,
                maxOf(1, a.dp(1f)),
            )
        }
        val errTitle = a.text("当前来源暂时无法加载", 17f, TvDesignTokens.TEXT_PRIMARY).apply {
            setTypeface(null, Typeface.BOLD)
        }
        errCard.addView(errTitle, LinearLayout.LayoutParams(-2, -2))
        val errDetail = a.text("", 13.5f, TvDesignTokens.TEXT_SECONDARY).apply {
            setLineSpacing(a.dp(3f).toFloat(), 1f)
        }
        val errDetailLp = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = a.dp(8f)
            bottomMargin = a.dp(16f)
        }
        errCard.addView(errDetail, errDetailLp)
        val errActions = a.row().apply {
            clipChildren = false
            clipToPadding = false
        }
        val retryBtn = pill("重试加载", "home-library-retry") {
            val curState = state
            if (snapshot == null || curState == null || curState.category.isEmpty()) {
                loadHome()
            } else {
                loadCategory(true)
            }
        }
        retryBtn.id = View.generateViewId()
        retryBtn.setPadding(a.dp(20f), 0, a.dp(20f), 0)
        val switchBtn = pill("切换来源", "home-library-switch-source") { a.chooseSources() }
        switchBtn.id = View.generateViewId()
        switchBtn.setPadding(a.dp(20f), 0, a.dp(20f), 0)
        retryBtn.nextFocusRightId = switchBtn.id
        switchBtn.nextFocusLeftId = retryBtn.id
        val errBtnH = a.dp(42f)
        errActions.addView(retryBtn, LinearLayout.LayoutParams(-2, errBtnH))
        val swLp = LinearLayout.LayoutParams(-2, errBtnH).apply { leftMargin = a.dp(12f) }
        errActions.addView(switchBtn, swLp)
        errCard.addView(errActions, LinearLayout.LayoutParams(-2, -2))
        val errCardLp = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = a.dp(10f)
            bottomMargin = a.dp(16f)
        }
        libraryParent.addView(errCard, errCardLp)
        libraryErrorCard = errCard
        libraryErrorDetail = errDetail
        libraryRetryBtn = retryBtn
        librarySwitchBtn = switchBtn

        val earlierBtn =
            pill("查看前面的影片", "home-earlier") {
                val curState = state ?: return@pill
                showWindow(maxOf(0, curState.windowStart - windowSize()))
            }
        earlier = earlierBtn
        earlierBtn.visibility = View.GONE
        libraryParent.addView(earlierBtn, LinearLayout.LayoutParams(a.dp(180f), a.dp(40f)))

        val contentHost: LinearLayout =
            if (tvScroller != null) TvScrollView.ViewportLinearLayout(a, tvScroller) else a.vertical()
        content = contentHost
        contentHost.background = null
        contentHost.clipChildren = false
        contentHost.clipToPadding = false
        if (a.isTvDevice()) {
            contentHost.minimumHeight = maxOf(a.dp(420f), a.windowHeight() - a.dp(96f))
        }
        libraryParent.addView(contentHost)

        val moreBtn =
            pill("加载更多", "home-load-more") {
                val snap = snapshot
                val curState = state
                if (snap == null || (snap.recommendationsPending && curState?.category.isNullOrEmpty())) {
                    loadHome()
                    return@pill
                }
                loadCategory(curState == null || !curState.ready)
            }
        more = moreBtn
        val footer = a.row()
        footer.clipChildren = false
        footer.clipToPadding = false
        footer.gravity = Gravity.CENTER
        footer.setPadding(0, a.dp(14f), 0, a.dp(8f))
        footer.addView(moreBtn, LinearLayout.LayoutParams(a.dp(180f), a.dp(40f)))
        libraryParent.addView(footer)
        moreBtn.visibility = View.GONE

        var lastHomeScrollY = Int.MIN_VALUE
        val homeScrollListener = ViewTreeObserver.OnScrollChangedListener {
            val scroller = a.scroll ?: return@OnScrollChangedListener
            if (!active()) return@OnScrollChangedListener
            val sy = scroller.scrollY
            // Window-wide notifications include every horizontal shelf animation.
            if (sy == lastHomeScrollY) return@OnScrollChangedListener
            val scrolling = lastHomeScrollY != Int.MIN_VALUE
            lastHomeScrollY = sy
            if (scrolling) beginNavigation()
            a.homeDock?.onScrollY(sy)
            syncBackdropScrollState(sy)
            val amb = ambient
            if (amb != null && !navigationBusy) {
                amb.setScrollReveal(HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx))
                if (fullBleedTvHero &&
                    lastHeroAmbientC0 != 0 &&
                    !shouldAllowCardAmbientFollow(true, sy, heroBackdropStageHeightPx) &&
                    amb.wanted != null
                ) {
                    amb.followHeroColors(lastHeroAmbientC0, lastHeroAmbientC1)
                }
            }
            if (curatedHost != null && scrolling) viewportPostersDeferred = true
            if (sy <= 0) return@OnScrollChangedListener
            val child = scroller.getChildAt(0) ?: return@OnScrollChangedListener
            val diff = child.bottom - (scroller.height + sy)
            if (diff <= a.dp(260f)) {
                maybeAutoLoadMore()
            }
        }
        wireNavigation()

        val homeFocusListener: ViewTreeObserver.OnGlobalFocusChangeListener? =
            if (a.root == null) {
                null
            } else {
                ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
                    val anchor = pendingSwitchAnchor
                    if (!active() || anchor == null || anchor.consumed) return@OnGlobalFocusChangeListener
                    if (hasModalDialogOpen()) return@OnGlobalFocusChangeListener
                    if (newFocus != null && newFocus !== source && newFocus !== a.root) {
                        anchor.markUserMovedFocus()
                    }
                }
            }
        a.scroll!!.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    val scrollVto = v.viewTreeObserver
                    if (scrollVto != null && scrollVto.isAlive) {
                        scrollVto.removeOnScrollChangedListener(homeScrollListener)
                        scrollVto.addOnScrollChangedListener(homeScrollListener)
                    }
                    if (homeFocusListener != null && a.root != null) {
                        val rootVto = a.root!!.viewTreeObserver
                        if (rootVto != null && rootVto.isAlive) {
                            rootVto.removeOnGlobalFocusChangeListener(homeFocusListener)
                            rootVto.addOnGlobalFocusChangeListener(homeFocusListener)
                        }
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    a.ui.removeCallbacks(settleNavigation)
                    deferredFocusWork = null
                    navigationBusy = false
                    viewportPostersDeferred = false
                    ambient?.setNavigationPaused(false)
                    lastHomeScrollY = Int.MIN_VALUE
                    val scrollVto = v.viewTreeObserver
                    if (scrollVto != null && scrollVto.isAlive) {
                        scrollVto.removeOnScrollChangedListener(homeScrollListener)
                    }
                    if (homeFocusListener != null && a.root != null) {
                        val rootVto = a.root!!.viewTreeObserver
                        if (rootVto != null && rootVto.isAlive) {
                            rootVto.removeOnGlobalFocusChangeListener(homeFocusListener)
                        }
                    }
                    detachPendingAnchorLayoutListener()
                    cancelHeroPreview()
                    pendingHeroLoad?.let {
                        a.ui.removeCallbacks(it)
                        pendingHeroLoad = null
                    }
                    pendingHeroPrewarm?.let {
                        a.ui.removeCallbacks(it)
                        pendingHeroPrewarm = null
                    }
                }
            },
        )
        try {
            val initScrollVto = a.scroll!!.viewTreeObserver
            if (initScrollVto != null && initScrollVto.isAlive) {
                initScrollVto.addOnScrollChangedListener(homeScrollListener)
            }
        } catch (_: Throwable) {
        }
        if (homeFocusListener != null && a.root != null) {
            try {
                val initRootVto = a.root!!.viewTreeObserver
                if (initRootVto != null && initRootVto.isAlive) {
                    initRootVto.addOnGlobalFocusChangeListener(homeFocusListener)
                }
            } catch (_: Throwable) {
            }
        }

        retainedRoot = a.root
        retainedBody = a.body
        retainedScroll = a.scroll
        retainedDock = a.homeDock
        retainedWidth = a.windowWidth()
        retainedHeight = a.windowHeight()
        retainedFontScale = a.resources.configuration.fontScale
        retainedEngineEpoch = a.engineEpoch
        retainedAppearance = appearance()
        a.current?.retainedHome = this
        composeBridge.mountIfTv()

        if (a.isTvDevice()) {
            SourcePicker.prewarmForHomeIdle(a)
            CatalogScreen.prewarmTvHistoryOnIdle(a)
        }
        val explicitSelection =
            a.current != null && site.key == a.current!!.explicitlySelectedHomeSite
        a.current?.explicitlySelectedHomeSite = null
        val deferred =
            !showSourceLibrary || deferPluginLibrary(curatedHost != null, explicitSelection, site)
        val saved = st.snapshot ?: a.homeData[site.key]
        if (saved != null && (st.snapshot != null || System.currentTimeMillis() - saved.time < 300_000L)) {
            snapshot = saved
            renderSnapshot(!deferred)
            if (deferred && needsLibraryRefresh(saved, true)) offerSourceLibrary()
            return
        }
        if ((!a.reduced || deferred) && (site.api == null || !site.api.contains("fixture.test"))) {
            val disk =
                if (startupCache != null && site.key == startupCache.siteKey) {
                    startupCache.library
                } else {
                    readDiskSnapshot(a, site.key)
                }
            if (disk != null && disk.videos.isNotEmpty()) {
                snapshot = disk
                a.homeData[site.key] = disk
                renderSnapshot(!deferred)
                if (needsLibraryRefresh(disk, a.isTvDevice())) {
                    if (deferred) offerSourceLibrary() else refreshHomeSilently()
                }
                return
            }
        }
        if (deferred) offerSourceLibrary() else loadHome()
    }

    private fun offerSourceLibrary() {
        if (snapshot == null) {
            status?.visibility = View.GONE
            filterToggle?.visibility = View.GONE
            if (a.current != null && a.current!!.focus == null) {
                val initial = firstVisibleCuratedFocusTarget()
                if (initial?.tag != null) {
                    a.current!!.focus = initial.tag.toString()
                    restoreFocus()
                }
            }
        }
        val libAction = libraryAction
        if (libAction != null) {
            libAction.text = if (snapshot == null || state?.ready != true) "打开片库" else "刷新片库"
            libAction.visibility = View.VISIBLE
        }
        wireNavigation()
    }

    private fun openSourceLibrary() {
        val libAction = libraryAction ?: return
        if (!active() || busy || libAction.visibility != View.VISIBLE) return
        if (libAction.hasFocus()) source?.requestFocus()
        libAction.visibility = View.GONE
        filterToggle?.visibility =
            if (SourceController.isConfigOrNetdiskSite(site)) View.GONE else View.VISIBLE
        wireNavigation()
        val snap = snapshot
        val st = state
        if (snap == null || snap.recommendationsPending) {
            loadHome()
        } else if (st != null && !st.ready && st.category.isNotEmpty()) {
            loadCategory(true)
        } else {
            refreshHomeSilently()
        }
    }

    fun hasModalDialogOpen(): Boolean {
        return (a.sourceDialog != null && a.sourceDialog!!.isShowing) ||
            (a.appDialog != null && a.appDialog!!.isShowing) ||
            (a.accountDialog != null && a.accountDialog!!.isShowing)
    }

    fun viewTopInScrollContent(target: View?): Int {
        val scroller = a.scroll
        if (target == null || scroller == null || scroller.childCount == 0) return 0
        val scrollChild = scroller.getChildAt(0)
        var top = 0
        var cur: View? = target
        while (cur != null && cur !== scrollChild) {
            top += cur.top
            cur = cur.parent as? View
        }
        return top
    }

    fun measureAnchorRelTopPx(target: View?): Int {
        val scroller = a.scroll ?: return 0
        if (target == null) return 0
        target.getLocationOnScreen(anchorTargetLoc)
        scroller.getLocationOnScreen(anchorScrollLoc)
        return anchorTargetLoc[1] - anchorScrollLoc[1]
    }

    fun detachPendingAnchorLayoutListener() {
        val listener = pendingAnchorLayoutListener
        val host = pendingAnchorLayoutHost
        if (listener != null && host != null) {
            try {
                host.viewTreeObserver.removeOnGlobalLayoutListener(listener)
            } catch (_: Throwable) {
            }
        }
        pendingAnchorLayoutListener = null
        pendingAnchorLayoutHost = null
    }

    fun alignSwitchAnchorIfActive(consumeAfterAlign: Boolean) {
        HomeScreenSwitchAndTabSupport.alignSwitchAnchorIfActive(this, consumeAfterAlign)
    }

    fun switchSiteInPlace(nextSite: Cms.Site, anchorRelTopPx: Int, fallbackScrollY: Int) {
        HomeScreenSwitchAndTabSupport.switchSiteInPlace(this, nextSite, anchorRelTopPx, fallbackScrollY)
    }

    fun refreshHomeSilently() {
        val token = request
        val reqSite = site
        a.submitPage {
            commitLoadingSite(a, reqSite.key)
            try {
                val engine = libraryEngine(reqSite)
                val raw = libraryHome(engine)
                RequestScope.checkCurrent()
                val categories = Cms.categories(raw)
                var list = parseHomeListing(raw)
                clean(list.videos)
                if (list.videos.isEmpty()) {
                    try {
                        traceSourcePhase("recommendations_begin")
                        list = Cms.listing(engine.homeVideos())
                        traceSourcePhase("recommendations_ready")
                        clean(list.videos)
                    } catch (_: Throwable) {
                    }
                }
                RequestScope.checkCurrent()
                var skip = ""
                if (list.videos.isEmpty() && categories.isNotEmpty()) {
                    skip = categories[0].id
                    traceSourcePhase("category_begin")
                    list = Cms.listing(engine.category(skip, 1))
                    traceSourcePhase("category_ready")
                    clean(list.videos)
                }
                if (list.videos.isEmpty() && categories.isEmpty()) return@submitPage
                RequestScope.checkCurrent()
                val fresh = Snapshot(list.videos, ArrayList(categories), skip, list.pageCount)
                fresh.filterSchema = raw
                writeDiskSnapshot(a, reqSite.key, fresh)
                a.ui.post {
                    a.homeData[reqSite.key] = fresh
                    val curSnap = snapshot
                    if (!active() || curSnap == null || reqSite !== site) return@post
                    val st = state
                    val onDefaultTab =
                        !busy &&
                            token == request &&
                            st != null &&
                            st.category.isEmpty() &&
                            st.page == 1
                    if (onDefaultTab && st != null) {
                        val changed = !sameSnapshotContent(curSnap, fresh)
                        snapshot = fresh
                        st.snapshot = fresh
                        if (changed) {
                            st.ready = false
                            renderSnapshot()
                        } else if (inlineFilters != null) {
                            inlineFilters?.render()
                            updateFilterToggle()
                            wireNavigation()
                        }
                    } else {
                        curSnap.filterSchema = fresh.filterSchema
                        if (inlineFilters != null) {
                            inlineFilters?.render()
                            updateFilterToggle()
                            wireNavigation()
                        }
                    }
                }
            } catch (_: Throwable) {
            } finally {
                commitLoadingSite(a, "")
            }
        }
    }

    fun appearance(): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>(APPEARANCE_KEYS.size + 2)
        val prefs = a.prefs.all
        for (key in APPEARANCE_KEYS) {
            values[key] = prefs[key]
        }
        values["tv_nav_custom"] = TvNavConfig.signature(a)
        values["tv_home_sections"] = TvHomeSections.signature(a)
        return values
    }

    /** Reattach the exact home tree after detail/playback, without a catalogue request. */
    fun resume(): Boolean {
        val rRoot = retainedRoot ?: return false
        val st = state ?: return false
        if ((!st.ready && !(snapshot == null && libraryAction?.visibility == View.VISIBLE)) ||
            busy ||
            retainedWidth != a.windowWidth() ||
            retainedHeight != a.windowHeight() ||
            retainedFontScale != a.resources.configuration.fontScale ||
            retainedEngineEpoch != a.engineEpoch ||
            appearance() != retainedAppearance ||
            site.key != (a.prefs.getString(Prefs.SELECTED_SITE, "") ?: "")
        ) {
            return false
        }
        if (a.isTvDevice()) {
            PlaybackControls.resetTvSessionSpeed()
        }
        a.preparePage(true)
        ticket = a.generation
        request++
        cancelGrid()
        a.root = rRoot
        a.body = retainedBody
        a.scroll = retainedScroll
        a.homeDock = retainedDock
        a.homeAmbient = ambient
        ambient?.let { amb ->
            amb.setStagePaused(false)
            if (!navigationBusy) amb.setNavigationPaused(false)
        }
        val alreadyAttached = rRoot.isAttachedToWindow
        a.presentRoot(rRoot, false)
        completeColdMovieShelf()
        val resumeTicket = ticket
        val deferReturnRebuilds = !alreadyAttached && a.isTvDevice()
        var deferredHistoryScheduled = false
        if (!deferReturnRebuilds) {
            historySection()
        }
        var curatedFirstShelfRebuilt = false
        val firstShelf = curatedFirstShelfHost
        val curCat = curatedCatalog
        if (!a.privateMode && firstShelf != null && curCat != null) {
            val showHistory = TvHomeSections.isVisible(a, TvHomeSections.ID_CONTINUE_WATCHING)
            val showDramas = TvHomeSections.isVisible(a, TvHomeSections.ID_HOT_DRAMAS)
            val hasDramas = showDramas && !curCat.hotDramas.isNullOrEmpty()
            val expandFullRow =
                TvHomeSections.shouldExpandContinueWatchingFullRow(showHistory, showDramas, hasDramas)
            val maxHistoryCards = TvHomeSections.maxContinueWatchingCards(expandFullRow)
            val recentEntries =
                if (showHistory) {
                    selectCuratedRecentHistory(a.watchHistory(), a.privateMode, maxHistoryCards)
                } else {
                    emptyList()
                }
            val nextSig =
                (if (expandFullRow) "F:" else "S:") + buildCuratedHistorySignature(recentEntries)
            if (nextSig != lastCuratedHistorySig) {
                if (deferReturnRebuilds) {
                    deferredHistoryScheduled = true
                    rRoot.postDelayed(
                        {
                            if (!active() || resumeTicket != ticket) return@postDelayed
                            val curF = a.currentFocus
                            var focusInFirstShelf = false
                            var focusTag: Any? = null
                            val host = curatedFirstShelfHost
                            if (curF != null && host != null) {
                                var vp = curF.parent
                                while (vp is View) {
                                    if (vp === host) {
                                        focusInFirstShelf = true
                                        focusTag = curF.tag
                                        break
                                    }
                                    vp = vp.parent
                                }
                            }
                            historySection()
                            val catNow = curatedCatalog
                            if (catNow != null && host != null) {
                                renderCuratedFirstShelfRow(catNow.hotDramas)
                                wireNavigation()
                                if (focusInFirstShelf) {
                                    val restored =
                                        if (focusTag != null) host.findViewWithTag<View>(focusTag) else null
                                    if (restored != null && restored.isShown && restored.isFocusable) {
                                        restored.requestFocus()
                                    } else {
                                        val avail = ArrayList<View>()
                                        host.addFocusables(avail, View.FOCUS_FORWARD)
                                        if (avail.isNotEmpty()) avail[0].requestFocus()
                                    }
                                }
                            }
                        },
                        280L,
                    )
                } else {
                    renderCuratedFirstShelfRow(curCat.hotDramas)
                    curatedFirstShelfRebuilt = true
                }
            }
            if (TvCuratedHome.isMemoryCatalogStale()) {
                val resumeCuratedTicket = ticket
                TvCuratedHome.loadAsync(a) { fresh ->
                    if (!active() ||
                        resumeCuratedTicket != ticket ||
                        fresh == null ||
                        !fresh.live ||
                        a.current == null ||
                        !a.current!!.home ||
                        hasModalDialogOpen()
                    ) {
                        return@loadAsync
                    }
                    val existingCat = curatedCatalog
                    if (existingCat != null &&
                        existingCat.live &&
                        TvCuratedHome.sameCatalogVisuals(existingCat, fresh)
                    ) {
                        curatedCatalog = fresh
                        return@loadAsync
                    }
                    val curF = a.currentFocus
                    val curTag = curF?.tag as? String
                    val restoreTag =
                        if (curTag != null && curTag.startsWith("home-curated-")) curTag else null
                    curatedCatalog = fresh
                    renderCuratedSection(fresh)
                    wireNavigation()
                    if (restoreTag != null) {
                        val match = curatedHost?.findViewWithTag<View>(restoreTag)
                        if (match != null && match.isShown) match.requestFocus()
                    }
                }
            }
        }
        var drawn = st.windowStart
        for (row in rows) drawn += row.size
        val appended = drawn < windowEnd()
        if (appended) {
            if ((alreadyAttached || deferReturnRebuilds) && rows.size >= 2) {
                val resumeDrawn = drawn
                val resumeEpoch = gridEpoch
                rRoot.postOnAnimation {
                    if (active() && resumeEpoch == gridEpoch) {
                        appendCards(resumeDrawn, resumeEpoch, true)
                    }
                }
            } else {
                appendCards(drawn, gridEpoch, true)
            }
        }
        if (deferReturnRebuilds && !deferredHistoryScheduled) {
            rRoot.postDelayed(
                {
                    if (active() && resumeTicket == ticket) {
                        historySection()
                    }
                },
                280L,
            )
        }
        if (!alreadyAttached) {
            rRoot.post {
                if (active() && resumeTicket == ticket) {
                    resumeVisibleMissingPosters(rRoot)
                }
            }
        }
        rRoot.postDelayed(
            {
                if (active() && resumeTicket == ticket) {
                    resumeMissingPosters(rRoot)
                }
            },
            if (alreadyAttached) 850L else 360L,
        )
        updateMore()
        updateFilterContinueButton()
        if (curatedFirstShelfRebuilt || (appended && !(alreadyAttached && rows.size >= 2))) {
            wireNavigation()
        }
        a.scroll?.let { scroller ->
            val sy = scroller.scrollY
            a.homeDock?.syncScrollYImmediate(sy)
            syncBackdropScrollState(sy)
            ambient?.setScrollReveal(HomeAmbient.computeScrollReveal(sy, curatedHeroHeightPx))
        }
        val current = a.current
        if (alreadyAttached && a.isTvDevice() && current != null) {
            val scroller = a.scroll
            if (scroller != null && scroller.scrollY != current.scroll) {
                scroller.scrollTo(0, current.scroll)
                a.homeDock?.syncScrollYImmediate(current.scroll)
                syncBackdropScrollState(current.scroll)
                ambient?.setScrollReveal(
                    HomeAmbient.computeScrollReveal(current.scroll, curatedHeroHeightPx),
                )
            }
            val focusTag = current.focus
            if (focusTag != null) {
                var target = rRoot.findViewWithTag<View>(focusTag)
                if (target != null && (!target.isShown || !target.isFocusable || !target.isEnabled)) {
                    target = MainActivity.findVisibleFocusableByTag(rRoot, focusTag)
                }
                if (target != null) {
                    if (!target.hasFocus()) target.requestFocus()
                    a.autoFocus = target
                }
            }
        }
        composeBridge.sync()
        composeBridge.requestFocusOnResume()
        return true
    }

    fun resumeVisibleMissingPosters(rootView: View?) {
        if (rootView == null) return
        if (navigationBusy) {
            viewportPostersDeferred = true
            return
        }
        resumeVisibleMissingPostersWalk(rootView, tmpVisibleRect)
    }

    private fun resumeVisibleMissingPostersWalk(view: View?, vis: Rect) {
        if (view == null || view.visibility != View.VISIBLE) return
        if (view is ImageView) {
            if (view is AmbientPoster && view.curatedItem != null) {
                if (view.needsCuratedArt() && view.getGlobalVisibleRect(vis)) {
                    view.requestCuratedArt()
                }
                return
            }
            val tag = view.tag as? String
            if (view.drawable == null && tag != null && view.getGlobalVisibleRect(vis)) {
                a.poster(tag, view)
            }
            return
        }
        if (view is ViewGroup) {
            if (!view.getGlobalVisibleRect(vis)) return
            for (i in 0 until view.childCount) {
                resumeVisibleMissingPostersWalk(view.getChildAt(i), vis)
            }
        }
    }

    fun resumeMissingPosters(view: View?) {
        if (view is ImageView && view.drawable == null) {
            val tag = view.tag as? String
            if (tag != null) {
                a.poster(tag, view)
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                resumeMissingPosters(view.getChildAt(i))
            }
        }
    }

    fun loadHome() {
        if (busy) return
        val reqSite = site
        busy = true
        status?.visibility = View.VISIBLE
        styleLibraryStatus("正在整理片单…", isError = false)
        more?.visibility = View.GONE
        val reqGeneration = ticket
        val token = ++request
        a.loadingGuard.claim(reqSite.key, reqGeneration, token.toLong())
        a.prefs?.edit()?.putString(Prefs.LOADING_SITE, reqSite.key ?: "")?.apply()
        a.submitPage {
            if (a.loadingGuard.isOwner(reqSite.key, reqGeneration, token.toLong())) {
                commitLoadingSite(a, reqSite.key)
            }
            try {
                val engine = libraryEngine(reqSite)
                val raw = libraryHome(engine)
                RequestScope.checkCurrent()
                val categories = Cms.categories(raw)
                var list = parseHomeListing(raw)
                clean(list.videos)
                if (list.videos.isEmpty() &&
                    categories.isNotEmpty() &&
                    !SourceController.isConfigOrNetdiskSite(reqSite)
                ) {
                    val navigation = Snapshot(ArrayList(), ArrayList(categories), "", 1)
                    navigation.filterSchema = raw
                    navigation.recommendationsPending = true
                    a.ui.post {
                        if (!active() || token != request || reqSite !== site) return@post
                        snapshot = navigation
                        renderSnapshot()
                        styleLibraryStatus("正在读取推荐…", isError = false)
                    }
                }
                if (list.videos.isEmpty()) {
                    try {
                        traceSourcePhase("recommendations_begin")
                        list = Cms.listing(engine.homeVideos())
                        traceSourcePhase("recommendations_ready")
                        clean(list.videos)
                    } catch (_: Throwable) {
                    }
                }
                RequestScope.checkCurrent()
                var skip = ""
                if (list.videos.isEmpty() && categories.isNotEmpty()) {
                    skip = categories[0].id
                    traceSourcePhase("category_begin")
                    list = Cms.listing(engine.category(skip, 1))
                    traceSourcePhase("category_ready")
                    clean(list.videos)
                }
                val result = Snapshot(list.videos, ArrayList(categories), skip, list.pageCount)
                RequestScope.checkCurrent()
                result.filterSchema = raw
                if ((!a.reduced ||
                        deferPluginLibrary(a.isTvDevice() && !a.privateMode, false, reqSite)) &&
                    (reqSite.api == null || !reqSite.api.contains("fixture.test"))
                ) {
                    a.worker.execute { writeDiskSnapshot(a, reqSite.key, result) }
                }
                a.ui.post {
                    if (a.loadingGuard.releaseIfOwner(reqSite.key, reqGeneration, token.toLong())) {
                        a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply()
                    }
                    if (!active() || token != request || reqSite !== site) return@post
                    busy = false
                    snapshot = result
                    a.homeData[reqSite.key] = result
                    renderSnapshot()
                }
            } catch (e: Throwable) {
                AppLog.w("HomeScreen", "loadHome failed for " + reqSite.key, e)
                a.ui.post {
                    if (a.loadingGuard.releaseIfOwner(reqSite.key, reqGeneration, token.toLong())) {
                        a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply()
                    }
                    if (!active() || token != request || reqSite !== site) return@post
                    busy = false
                    styleLibraryStatus(a.message(e), isError = true)
                    more?.text = "重新加载"
                    more?.visibility = View.VISIBLE
                    wireNavigation()
                    val anchor = pendingSwitchAnchor
                    if (anchor != null &&
                        anchor.canApplyFocus(
                            ticket,
                            sourceSwitchSerial,
                            site.key,
                            hasModalDialogOpen(),
                        )
                    ) {
                        alignSwitchAnchorIfActive(true)
                    } else if (source != null &&
                        source!!.isShown &&
                        (anchor == null || !anchor.userMovedFocus)
                    ) {
                        source!!.requestFocus()
                    }
                }
            }
        }
    }

    @Throws(Exception::class)
    private fun libraryEngine(selected: Cms.Site): SourceEngine {
        traceSourcePhase("engine_begin")
        val engine = a.engine(selected)
        traceSourcePhase("engine_ready")
        return engine
    }

    @Throws(Exception::class)
    private fun libraryHome(engine: SourceEngine): String {
        traceSourcePhase("home_begin")
        val result = engine.home()
        traceSourcePhase("home_ready")
        return result
    }

    fun openCuratedCard(item: Cms.Video) {
        TvEpisodeFirstPaint.fromClick {
            val art = ImmersivePoster.primePendingDetailArtwork(a, item)
            TvDetailHost.openCurated(a, item, art?.backdropUrl, art?.logoUrl)
        }
    }

    private fun renderCuratedSection(catalog: TvCuratedHome.Catalog) {
        composeBridge.sync()
    }

    fun completeColdMovieShelf() {}

    private fun renderCuratedFirstShelfRow(hotDramas: List<Cms.Video>?) {
        composeBridge.sync()
    }

    fun syncBackdropScrollState(scrollY: Int) {}

    fun maybeFollowCardAmbient(art: ImageView) {}

    fun cancelHeroPreview() {}

    fun scheduleHeroPreview(item: Cms.Video, eyebrowLabel: String) {}

    fun scheduleHeroPreview(
        anchorView: View?,
        item: Cms.Video,
        eyebrowLabel: String,
        requireTopLibraryScrollZone: Boolean,
    ) {}

    fun historySection() {}

    @JvmOverloads
    fun renderSnapshot(allowSourceRequest: Boolean = true) {
        if (a.loadingGuard.releaseIfSiteMatches(site.key, ticket)) {
            a.prefs.edit().putString(Prefs.LOADING_SITE, "").apply()
        }
        val st = state ?: return
        val snap = snapshot ?: return
        st.snapshot = snap
        val first = !st.initialized
        if (first) {
            st.initialized = true
            if (SourceController.isConfigOrNetdiskSite(site) && snap.skip.isNotEmpty()) {
                st.category = snap.skip
                if (snap.videos.isNotEmpty()) {
                    val initial = Cms.Listing()
                    initial.videos.addAll(snap.videos)
                    initial.pageCount = snap.pages
                    st.categoryCache[snap.skip] = initial
                }
            } else {
                st.category = ""
            }
        }
        buildTabs()
        val anchor = pendingSwitchAnchor
        val switchAnchorActive =
            anchor != null &&
                anchor.canApplyFocus(ticket, sourceSwitchSerial, site.key, hasModalDialogOpen())
        if (switchAnchorActive) {
            a.current?.focus = "source-switcher"
        } else if (first && a.current != null && a.current!!.focus == null) {
            var initial = firstVisibleCuratedFocusTarget()
            if (initial == null) {
                initial = if (historyCards.isNotEmpty()) historyCards[0] else selectedTab()
            }
            if (initial?.tag != null) {
                a.current!!.focus = initial.tag.toString()
                restoreFocus()
            }
        }
        if (st.ready) {
            drawGrid(false)
            if (switchAnchorActive) {
                alignSwitchAnchorIfActive(!snap.recommendationsPending)
            } else {
                restoreFocus()
            }
        } else if (!allowSourceRequest && !canRenderCachedCategory(st, snap)) {
            status?.visibility = View.GONE
            offerSourceLibrary()
        } else {
            choose(st.category, false)
            if (switchAnchorActive) {
                alignSwitchAnchorIfActive(!snap.recommendationsPending && st.ready)
            }
        }
        composeBridge.sync()
    }

    fun reloadCurrentCategory() {
        val st = state ?: return
        if (!active()) return
        a.homeData.remove(site.key)
        st.categoryCache.clear()
        val snap = snapshot
        if (st.category.isEmpty() && snap != null && snap.skip.isNotEmpty()) {
            st.category = snap.skip
        }
        if (st.category.isEmpty()) {
            a.refresh()
            return
        }
        st.ready = false
        busy = false
        choose(st.category, false)
    }

    fun buildTabs() {
        if (composeBridge.isMounted()) {
            composeBridge.sync()
            return
        }
        val flow = filters ?: return
        val snap = snapshot ?: return
        val st = state ?: return
        buildingTabs = true
        flow.removeAllViews()
        flow.lines.clear()
        tabs.clear()
        tabIds.clear()
        val configSite = SourceController.isConfigOrNetdiskSite(site)
        var tabIdx = 0
        if (!configSite || snap.skip.isEmpty()) {
            addTab("推荐", "", tabIdx++)
        }
        val visible = minOf(128, snap.categories.size)
        for (i in 0 until visible) {
            val c = snap.categories[i]
            addTab(c.name, c.id, tabIdx++)
        }
        if (snap.categories.size > visible) {
            val extra =
                pill("更多分类  ⌄", "home-category-more") {
                    val names = Array(snap.categories.size) { "" }
                    var selected = -1
                    for (i in names.indices) {
                        val c = snap.categories[i]
                        names[i] = c.name
                        if (c.id == st.category) selected = i
                    }
                    AppDialog.Builder(a)
                        .setTitle("选择分类")
                        .wrapChoices()
                        .setSingleChoiceItems(names, selected) { _, n ->
                            choose(snap.categories[n].id, true)
                        }
                        .setNegativeButton("关闭", null)
                        .show()
                }
            extra.onFocusChangeListener = View.OnFocusChangeListener { _, _ -> updateTabs() }
            addTabView(extra)
        }
        updateTabs()
        wireNavigation()
        buildingTabs = false
    }

    fun filterDefinitions(): List<VideoFilters.Definition> {
        val st = state ?: return emptyList()
        val snap = snapshot ?: return emptyList()
        var category = st.category
        if (category.isEmpty() && snap.categories.isNotEmpty()) {
            category = snap.categories[0].id
        }
        val cachedCat = st.categoryCache[category]
        val pool =
            if (cachedCat != null && cachedCat.videos.isNotEmpty()) {
                cachedCat.videos
            } else if (st.selectedFilters.isEmpty() && st.videos.isNotEmpty()) {
                st.videos
            } else {
                snap.videos
            }
        val definitions = VideoFilters.definitions(snap.filterSchema, category, pool)
        if (site.supported()) {
            for (def in definitions) {
                if (!VideoFilters.allowedKey(def.key)) def.remote = false
            }
        }
        return definitions
    }

    fun styleFilterToggle(focused: Boolean) {
        val toggle = filterToggle ?: return
        val hasActive = state != null && state!!.selectedFilters.isNotEmpty()
        val idleFill = if (hasActive) TvDesignTokens.SELECTED_UNFOCUSED else TvDesignTokens.SURFACE_GLASS_LOW
        val focusFill = TvDesignTokens.FOCUS_FILL_PEARL
        FocusMotion.style(
            a,
            toggle,
            focused,
            idleFill,
            focusFill,
            TvDesignTokens.RADIUS_PILL_DP,
            if (hasActive) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY,
            TvDesignTokens.TEXT_ON_FOCUS,
            true,
            TvDesignTokens.PILL_FOCUS_SCALE,
        )
    }

    fun updateFilterToggle() {
        if (composeBridge.isMounted()) {
            composeBridge.sync()
            return
        }
        val toggle = filterToggle ?: return
        val st = state ?: return
        val show = !SourceController.isConfigOrNetdiskSite(site)
        toggle.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        val base =
            if (st.selectedFilters.isEmpty()) "筛选" else "筛选 · ${st.selectedFilters.size}"
        toggle.text = base
        toggle.contentDescription = "$base，按确认键${if (st.filtersExpanded) "收起筛选" else "展开筛选"}"
        styleFilterToggle(toggle.hasFocus())
    }

    fun returnLibraryToCategories(): Boolean {
        if (!active() || a.root == null || a.scroll == null) return false
        val focus = a.currentFocus
        val tag = focus?.tag?.toString() ?: ""
        if (!tag.startsWith("home-video:") && tag != "home-load-more" && tag != "home-earlier") {
            return false
        }
        val category = selectedTab() ?: return false
        if (!category.isShown || !category.requestFocus()) return false
        if (a.current != null && category.tag != null) {
            a.current!!.focus = category.tag.toString()
        }
        a.smoothHomeScroll(0)
        category.requestRectangleOnScreen(Rect(0, 0, category.width, category.height), true)
        return true
    }

    fun returnCuratedToTop(): Boolean {
        if (!active() || a.root == null || a.scroll == null) return false
        val focus = a.currentFocus
        val tag = focus?.tag?.toString() ?: ""
        val scrolledDown = a.scroll!!.scrollY > a.dp(48f)
        val inLowerShelf =
            tag.startsWith("home-history") ||
                tag.startsWith("home-shelf-") ||
                tag.startsWith("home-curated-card") ||
                tag.startsWith("home-drama:") ||
                tag.startsWith("home-video:")
        if (!scrolledDown && !inLowerShelf) return false
        val target = firstVisibleCuratedFocusTarget() ?: topTarget() ?: return false
        if (target === focus && !scrolledDown) return false
        a.smoothHomeScroll(0)
        if (target.isShown && target.requestFocus()) {
            if (a.current != null && target.tag != null) {
                a.current!!.focus = target.tag.toString()
            }
        }
        return true
    }

    fun isFocusAboveLibrary(): Boolean {
        if (!active() || a.root == null) return false
        val focus = a.currentFocus ?: return false
        if (a.homeDock != null && a.homeDock!!.topMode && a.homeDock!!.contains(focus)) return true
        val tag = focus.tag?.toString() ?: ""
        return tag.startsWith("home-curated-") ||
            tag.startsWith("home-history") ||
            tag.startsWith("home-shelf-") ||
            tag == "home-curated-hero-play"
    }

    fun jumpToLibraryFromAbove(): Boolean {
        val libHost = sourceLibraryHost
        if (!active() || a.root == null || a.scroll == null) return false
        if (libHost == null || libHost.visibility != View.VISIBLE) return false
        if (!isFocusAboveLibrary()) return false
        var target = selectedTab()
        if (target == null || !target.isShown || !target.isFocusable) target = source
        if (target == null || !target.isShown || !target.isFocusable) target = libraryAction
        if (target == null || !target.isShown || !target.isFocusable) return false
        if (!target.requestFocus()) return false
        if (a.current != null && target.tag != null) {
            a.current!!.focus = target.tag.toString()
        }
        var hostTop = 0
        var cursor: View? = libHost
        while (cursor != null && cursor !== a.scroll) {
            hostTop += cursor.top
            cursor = cursor.parent as? View
        }
        val topInset =
            if (a.homeDock != null && !a.homeDock!!.tvLeft && a.homeDock!!.topMode) {
                a.homeDock!!.topSafeInsetPx()
            } else {
                a.dp(16f)
            }
        a.smoothHomeScroll(maxOf(0, hostTop - topInset))
        return true
    }

    fun returnHomeToLibraryTop(): Boolean {
        val scroller = a.scroll
        if (!active() || a.root == null || scroller == null) return false
        if (isFocusAboveLibrary()) return false
        val scrolled = scroller.scrollY > 0
        val focus = a.currentFocus
        val tag = focus?.tag?.toString() ?: ""
        val inLibraryContent =
            tag.startsWith("home-video:") || tag == "home-load-more" || tag == "home-earlier"
        if (!scrolled && !inLibraryContent) return false
        a.smoothHomeScroll(0)
        var target = selectedTab()
        if (target == null || !target.isShown) target = libraryAction
        if (target != null && target.isShown && target.requestFocus()) {
            if (a.current != null && target.tag != null) {
                a.current!!.focus = target.tag.toString()
            }
            return true
        }
        if (a.homeDock != null && a.homeDock!!.topMode) {
            a.homeDock!!.focusFromMenuKey()
            return true
        }
        return scrolled
    }

    fun canReturnToCategoriesOnUp(): Boolean {
        val st = state
        if (!active() || st == null || st.category.isEmpty()) return false
        val focus = a.currentFocus
        val tagObj = focus?.tag ?: return false
        val tag = tagObj.toString()
        val scrolled = a.scroll != null && a.scroll!!.scrollY > 0
        var pastFirstRow = false
        if (tag.startsWith("home-video:")) {
            val idx = tag.substring("home-video:".length).toIntOrNull()
            if (idx != null) pastFirstRow = idx >= maxOf(1, COLUMNS)
        } else if (tag == "home-load-more") {
            pastFirstRow = true
        }
        return isCategoryReturnEligible(tag, true, scrolled || pastFirstRow)
    }

    fun showFilters() {
        HomeScreenSwitchAndTabSupport.showFilters(this)
    }

    fun applyFilters() {
        HomeScreenSwitchAndTabSupport.applyFilters(this)
    }

    fun addTab(label: String, id: String, index: Int) {
        HomeScreenSwitchAndTabSupport.addTab(this, label, id, index)
    }

    fun addTabView(button: TextView) {
        HomeScreenSwitchAndTabSupport.addTabView(this, button)
    }

    fun styleTab(b: TextView) {
        HomeScreenSwitchAndTabSupport.styleTab(this, b)
    }

    fun styleCategory(b: TextView, selected: Boolean) {
        HomeScreenSwitchAndTabSupport.styleCategory(this, b, selected)
    }

    fun scrollCategoryIntoView(tab: View) {
        HomeScreenSwitchAndTabSupport.scrollCategoryIntoView(this, tab)
    }

    fun collapseFiltersForBrowsing() {
        HomeScreenSwitchAndTabSupport.collapseFiltersForBrowsing(this)
    }

    fun updateTabs() {
        if (composeBridge.isMounted()) {
            composeBridge.sync()
            return
        }
        HomeScreenSwitchAndTabSupport.updateTabs(this)
    }

    fun selectedTab(): View? {
        for (v in tabs) {
            if (tabIds.containsKey(v) && v.isSelected) return v
        }
        for (v in tabs) {
            if ("home-category-more" == v.tag && v.isSelected) return v
        }
        return if (tabs.isEmpty()) source else tabs[0]
    }

    fun choose(category: String, user: Boolean) {
        val st = state ?: return
        if (category == st.category && (st.ready || busy)) return
        a.cancelPageRequests()
        request++
        busy = false
        st.categoryFailed = false
        val categoryChanged = st.category != category
        if (categoryChanged) {
            st.selectedFilters.clear()
            st.activeFilterNote = ""
            st.activeFilterLocalFallback = false
        }
        if (st.selectedFilters.isEmpty()) {
            st.activeFilterNote = ""
            st.activeFilterLocalFallback = false
        }
        st.category = category
        if (a.isTvDevice()) {
            if (category.isEmpty() || SourceController.isConfigOrNetdiskSite(site) || categoryChanged) {
                st.filtersExpanded = false
            }
        }
        st.ready = false
        st.videos.clear()
        st.windowStart = 0
        st.page = 1
        st.pages = 1
        pendingFocus = null
        pendingTabSwitch?.let {
            a.ui.removeCallbacks(it)
            pendingTabSwitch = null
        }
        cancelGrid()
        val scroller = a.scroll
        val contentHost = content
        if (scroller != null && contentHost != null) {
            var contentTop = contentHost.top
            if (contentHost.isAttachedToWindow) {
                try {
                    tmpVisibleRect.setEmpty()
                    scroller.offsetDescendantRectToMyCoords(contentHost, tmpVisibleRect)
                    contentTop = tmpVisibleRect.top
                } catch (_: IllegalArgumentException) {
                }
            }
            val minNeeded =
                maxOf(
                    a.dp(420f),
                    maxOf(
                        scroller.height - a.dp(80f),
                        scroller.scrollY + scroller.height - contentTop + a.dp(24f),
                    ),
                )
            if (contentHost.minimumHeight < minNeeded) {
                contentHost.minimumHeight = minNeeded
            }
        }
        clearGrid()
        more?.visibility = View.GONE
        updateTabs()
        wireNavigation()
        if (user && !composeBridge.isMounted()) {
            val tab = selectedTab()
            if (tab != null) {
                if (a.current != null) {
                    a.current!!.focus = tab.tag.toString()
                }
                if (!tab.hasFocus()) {
                    (a.scroll as? TvScrollView)?.suppressNextReveal = true
                    tab.requestFocus()
                }
                scrollCategoryIntoView(tab)
            }
        }
        composeBridge.sync()
        val snap = snapshot
        if (category.isEmpty() && snap != null && snap.recommendationsPending) {
            loadHome()
        } else if (category.isEmpty() && snap != null) {
            st.videos.addAll(VideoFilters.apply(snap.videos, filterDefinitions(), st.selectedFilters))
            st.pages = if (snap.skip.isEmpty()) 1 else snap.pages
            st.ready = true
            drawGrid(false)
            if (!user) restoreFocus()
        } else if (st.selectedFilters.isEmpty() && st.categoryCache.containsKey(category)) {
            val cached = st.categoryCache[category]
            if (cached != null) {
                st.videos.addAll(cached.videos)
                st.pages = maxOf(1, cached.pageCount)
                st.ready = true
                drawGrid(false)
                if (!user) restoreFocus()
            } else {
                loadCategory(true)
            }
        } else {
            loadCategory(true)
        }
    }

    fun loadCategory(first: Boolean) {
        KinoHomeCategoryLoader.loadCategory(this, first)
    }

    fun cancelGrid() {
        gridEpoch++
        val pending = pendingGrid
        if (pending != null) {
            a.ui?.removeCallbacks(pending)
            content?.removeCallbacks(pending)
        }
        pendingGrid = null
    }

    fun clearGrid() {
        libraryErrorCard?.visibility = View.GONE
        content?.removeAllViews()
        rows.clear()
        lastPosterTrimRow = -1
    }

    fun windowSize(): Int {
        val cap = if (a.isTvDevice()) 120 else MAX_RETAINED_CARDS
        val cols = maxOf(1, COLUMNS)
        return maxOf(cols, (cap / cols) * cols)
    }

    fun windowEnd(): Int = state?.videos?.size ?: 0

    fun showWindow(start: Int) {
        val st = state ?: return
        if (busy || start < 0 || start >= st.videos.size) return
        st.windowStart = start
        pendingFocus = "home-video:$start"
        a.current?.let { it.focus = pendingFocus }
        drawGrid(false)
    }

    fun drawGrid(append: Boolean) {
        cancelGrid()
        val st = state ?: return
        if (!append) clearGrid()
        if (st.videos.isNotEmpty()) {
            a.learnTitles(st.videos)
        }
        val hasFilters = st.selectedFilters.isNotEmpty()
        composeStatusMessage = when {
            !hasFilters && st.videos.isEmpty() -> "这个分类暂无内容，可切换其他分类或使用全局搜索。"
            hasFilters && st.videos.isEmpty() -> {
                val note = st.activeFilterNote?.trim().orEmpty()
                if (note.isEmpty()) "当前已读取的影片没有匹配结果，可继续加载下一页或调整筛选条件。"
                else "$note · 暂无匹配影片，可点击下方继续筛选或调整条件。"
            }
            hasFilters -> {
                val note = st.activeFilterNote?.trim().orEmpty()
                if (note.isEmpty()) "已筛选出 ${st.videos.size} 部影片"
                else "$note · 已匹配 ${st.videos.size} 部影片"
            }
            else -> ""
        }
        composeBridge.sync()
    }

    fun resolvePendingFocus(finished: Boolean) {
        if (finished) pendingFocus = null
    }

    fun updateEarlier() {
        // Handled natively by Compose LazyColumn virtualization.
    }

    fun updateMore() {
        composeBridge.sync()
    }

    fun updateFilterContinueButton() {
        composeBridge.sync()
    }

    fun renderedWindowComplete(): Boolean = true

    fun maybeAutoLoadMore() {
        // Handled natively by Compose pagination triggers.
    }

    fun trimAndRestoreGridPosters(centerRow: Int) {
        lastPosterTrimRow = centerRow
    }

    fun appendCards(start: Int, epoch: Int, restore: Boolean) {
        composeBridge.sync()
    }

    fun outline(view: View, focused: Boolean, radius: Int, color: Int) {
        FocusMotion.style(
            a,
            view,
            focused,
            color,
            color,
            radius,
            MainActivity.WHITE,
            MainActivity.WHITE,
            true,
            if (view is TextView) 1.02f else 1.035f,
        )
    }

    fun single(text: TextView) {
        text.isSingleLine = true
        text.ellipsize = TextUtils.TruncateAt.END
    }

    fun focusable(view: View, tag: String) {
        view.tag = tag
        view.id = View.generateViewId()
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.isClickable = true
        a.pressFeedback(view)
    }

    fun pill(label: String, tag: String, action: Runnable): TextView {
        val b = a.text(label, 12f * navScale, MainActivity.WHITE)
        single(b)
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        val padH = a.dp((15f * navScale).roundToInt().toFloat())
        val radius = (18f * navScale).roundToInt()
        b.setPadding(padH, 0, padH, 0)
        focusable(b, tag)
        b.setOnClickListener { action.run() }
        FocusMotion.style(
            a,
            b,
            false,
            TvDesignTokens.SURFACE_GLASS_LOW,
            TvDesignTokens.FOCUS_FILL_PEARL,
            TvDesignTokens.RADIUS_PILL_DP,
            TvDesignTokens.TEXT_PRIMARY,
            TvDesignTokens.TEXT_ON_FOCUS,
            true,
            TvDesignTokens.PILL_FOCUS_SCALE,
        )
        b.onFocusChangeListener = View.OnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                b,
                f,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                TvDesignTokens.RADIUS_PILL_DP,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                true,
                TvDesignTokens.PILL_FOCUS_SCALE,
            )
        }
        return b
    }

    fun horizontal(line: List<View>) {
        KinoHomeFocusNavigator.horizontal(line)
    }

    /** A visible target for three-Up and return restoration. */
    fun topTarget(): View? = KinoHomeFocusNavigator.topTarget(this)

    fun wireGridRowsFrom(firstRow: Int) {
        KinoHomeFocusNavigator.wireGridRowsFrom(this, firstRow)
    }

    fun activeCuratedShelfRows(): List<List<View>> = KinoHomeFocusNavigator.activeCuratedShelfRows(this)

    private fun firstVisibleCuratedFocusTarget(): View? =
        KinoHomeFocusNavigator.firstVisibleCuratedFocusTarget(this)

    @JvmOverloads
    fun wireNavigation(firstRow: Int = 0) {
        if (composeBridge.isMounted()) return
        KinoHomeFocusNavigator.wireNavigation(this, firstRow)
    }

    fun moveBetweenShelves(focus: View, key: Int): Boolean =
        KinoHomeShelfNavigator.moveBetweenShelves(this, focus, key)

    fun styleLibraryStatus(text: String, isError: Boolean) {
        if (isError) {
            composeErrorDetail = text.ifBlank { "网络请求失败或来源暂无响应" }
            composeStatusMessage = ""
        } else {
            composeErrorDetail = ""
            composeStatusMessage = text
        }
        if (composeBridge.isMounted()) {
            composeBridge.sync()
            return
        }
        val st = status ?: return
        st.text = text
        val card = libraryErrorCard
        if (isError && card != null) {
            st.visibility = View.GONE
            libraryErrorDetail?.text = text
            card.visibility = View.VISIBLE
            wireNavigation()
        } else {
            card?.visibility = View.GONE
            st.setTextColor(TvDesignTokens.TEXT_SECONDARY)
            st.setPadding(a.dp(4f), a.dp(12f), a.dp(4f), a.dp(12f))
            st.background = null
        }
    }

    fun styleSource(focused: Boolean) {
        val src = source ?: return
        FocusMotion.style(
            a,
            src,
            focused,
            TvDesignTokens.SURFACE_GLASS_LOW,
            TvDesignTokens.FOCUS_FILL_PEARL,
            TvDesignTokens.RADIUS_PILL_DP,
            TvDesignTokens.TEXT_PRIMARY,
            TvDesignTokens.TEXT_ON_FOCUS,
            true,
            TvDesignTokens.PILL_FOCUS_SCALE,
        )
        src.compoundDrawables[2]?.setColorFilter(
            if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY,
            android.graphics.PorterDuff.Mode.SRC_IN,
        )
    }

    inner class AmbientPoster : ImageView(a), ImageLoader.FocusSizedPoster {
        @JvmField var curatedItem: Cms.Video? = null
        private var requestedGeneration: Int = Int.MIN_VALUE
        private var requestedAt: Long = 0L
        private var portraitFallbackDeferred: Boolean = false
        private val visibleRect = Rect()

        override fun reservesFocusPixels(): Boolean = curatedItem != null

        fun needsCuratedArt(): Boolean {
            return (requestedGeneration != a.generation || portraitFallbackDeferred) &&
                curatedItem != null &&
                drawable == null
        }

        fun requestFocusedCuratedArt() {
            // Permit a fresh attempt on a later visit to an empty tile. Rebinding an in-flight
            // poster changes its bind token and discards the bitmap already being decoded.
            if (drawable == null && SystemClock.uptimeMillis() - requestedAt >= 10_000L) {
                requestedGeneration = Int.MIN_VALUE
            }
            requestCuratedArt()
        }

        fun requestCuratedArt() {
            if (!needsCuratedArt()) return
            val item = curatedItem ?: return
            val generation = a.generation
            if (requestedGeneration == generation && portraitFallbackDeferred) {
                requestVisibleFallback(generation)
                return
            }
            portraitFallbackDeferred = false
            requestedGeneration = generation
            requestedAt = SystemClock.uptimeMillis()
            val src = item.poster?.trim().orEmpty()
            if (src.isNotEmpty()) a.poster(src, this)
            postDelayed({ requestVisibleFallback(generation) }, if (src.isEmpty()) 0L else 1600L)
        }

        private fun requestVisibleFallback(generation: Int) {
            if (generation != a.generation || drawable != null) return
            val item = curatedItem ?: return
            portraitFallbackDeferred =
                navigationBusy || !isShown || !getGlobalVisibleRect(visibleRect)
            if (portraitFallbackDeferred) {
                // A visible-range scan reopens this request on return, without restarting the
                // source image.
                if (navigationBusy) viewportPostersDeferred = true
                return
            }
            ImmersivePoster.loadCuratedPortrait(a, item, this, generation)
        }

        override fun setImageBitmap(bitmap: Bitmap?) {
            super.setImageBitmap(bitmap)
            ambient?.posterReady(this)
        }
    }

    /** Late home data must not pull focus back once the user has moved it (dock, account panel). */
    fun restoreFocus() {
        a.ui.post {
            val current = a.current ?: return@post
            if (!active()) return@post
            val anchor = pendingSwitchAnchor
            if (anchor != null && anchor.userMovedFocus) return@post
            if (anchor != null &&
                anchor.canApplyFocus(ticket, sourceSwitchSerial, site.key, hasModalDialogOpen())
            ) {
                alignSwitchAnchorIfActive(false)
                return@post
            }
            val saved =
                if (current.focus == null) null else a.root!!.findViewWithTag<View>(current.focus)
            val now = a.currentFocus
            if (saved != null &&
                saved.isShown &&
                saved.isFocusable &&
                (now == null || now === a.autoFocus || now === saved)
            ) {
                saved.requestFocus()
                a.autoFocus = saved
                a.scroll!!.scrollTo(0, current.scroll)
                syncBackdropScrollState(current.scroll)
                ambient?.setScrollReveal(
                    HomeAmbient.computeScrollReveal(current.scroll, curatedHeroHeightPx),
                )
            }
        }
    }

    companion object {
        const val MAX_RETAINED_CARDS: Int = 360
        const val HERO_CROSSFADE_DURATION_MS: Long = 360L
        const val HERO_FOCUS_DEBOUNCE_MS: Long = 180L
        private const val NAVIGATION_QUIET_MS: Long = 110L
        const val CURATED_HISTORY_SHELF_TITLE: String = "未完待续"

        @JvmField val BOTTOM_FEATHER_POSITIONS: FloatArray = floatArrayOf(0.0f, 0.72f, 0.90f, 1.0f)
        @JvmField val BOTTOM_FEATHER_ALPHAS: FloatArray = floatArrayOf(0.0f, 0.0f, 0.65f, 1.0f)

        private val APPEARANCE_KEYS =
            arrayOf(
                Prefs.HOME_COLUMNS,
                Prefs.HOME_ROWS,
                Prefs.HOME_SECTIONS,
                Prefs.HOME_AMBIENT,
                Prefs.WALLPAPER_ENABLED,
                Prefs.WALLPAPER_DIM,
                Prefs.REDUCED,
                Prefs.REDUCED_TRANSPARENCY,
                Prefs.UI_SCALE_PERCENT,
                Prefs.NAV_SCALE_PERCENT,
                Prefs.TV_DOCK_POSITION,
                Prefs.TV_NAVIGATION_MODE,
                Prefs.TV_AMBIENT_PERCENT,
                Prefs.TV_BG_MODE,
                Prefs.TV_GLOW_PRESET,
                Prefs.TV_GLOW_COLOR_LEFT,
                Prefs.TV_GLOW_COLOR_RIGHT,
            )

        @JvmStatic
        fun readStartupCache(activity: MainActivity, siteKey: String): StartupCache {
            return StartupCache(
                siteKey,
                TvCuratedHome.peekOrSeed(activity),
                readDiskSnapshot(activity, siteKey),
            )
        }

        // The public TV shelves are independent of the selected source's native plugin.
        @JvmStatic
        fun deferPluginLibrary(
            publicTvHome: Boolean,
            explicitSelection: Boolean,
            site: Cms.Site?,
        ): Boolean {
            return KinoUiLayoutPolicy.deferPluginLibrary(publicTvHome, explicitSelection, site)
        }

        @JvmStatic
        fun canRestoreDeferredLibrary(
            publicTvHome: Boolean,
            config: Cms.Config?,
            selected: String?,
            interrupted: String?,
        ): Boolean {
            return KinoUiLayoutPolicy.canRestoreDeferredLibrary(
                publicTvHome,
                config,
                selected,
                interrupted,
            )
        }

        @JvmStatic
        fun needsLibraryRefresh(cached: Snapshot?, tv: Boolean): Boolean {
            return KinoHomeSnapshotStore.needsLibraryRefresh(cached, tv)
        }

        @JvmStatic
        fun parseHomeListing(raw: String?): Cms.Listing {
            if (raw.isNullOrBlank()) return Cms.Listing()
            try {
                val trimmed = raw.trim()
                if (trimmed.startsWith("<")) {
                    return Cms.listing(raw)
                }
                if (JSONObject(raw).has("list")) {
                    return Cms.listing(raw)
                }
            } catch (_: Throwable) {
            }
            return Cms.Listing()
        }

        /** Compare every displayed or actionable value, including later cards and category metadata. */
        @JvmStatic
        fun sameSnapshotContent(old: Snapshot?, fresh: Snapshot?): Boolean {
            return KinoHomeSnapshotStore.sameSnapshotContent(old, fresh)
        }

        private fun commitLoadingSite(a: MainActivity?, siteKey: String?) {
            a?.prefs?.edit()?.putString(Prefs.LOADING_SITE, siteKey ?: "")?.apply()
        }

        private fun traceSourcePhase(phase: String) {
            if (Log.isLoggable("KinoSourceBoot", Log.DEBUG)) {
                Log.d("KinoSourceBoot", phase)
            }
        }

        private fun snapshotCacheFile(a: MainActivity, siteKey: String): File? {
            return KinoHomeSnapshotStore.snapshotCacheFile(a, siteKey)
        }

        private fun writeDiskSnapshot(a: MainActivity, siteKey: String, snap: Snapshot) {
            KinoHomeSnapshotStore.writeDiskSnapshot(a, siteKey, snap)
        }

        @JvmStatic
        fun readDiskSnapshot(a: MainActivity, siteKey: String): Snapshot? {
            return KinoHomeSnapshotStore.readDiskSnapshot(a, siteKey)
        }

        @JvmStatic
        fun selectCuratedRecentHistory(
            all: List<WatchHistory.Entry>?,
            privateMode: Boolean,
        ): List<WatchHistory.Entry> {
            return KinoHomeCuratedLayoutAndMetaSupport.selectCuratedRecentHistory(all, privateMode, 2)
        }

        @JvmStatic
        fun selectCuratedRecentHistory(
            all: List<WatchHistory.Entry>?,
            privateMode: Boolean,
            maxCount: Int,
        ): List<WatchHistory.Entry> {
            return KinoHomeCuratedLayoutAndMetaSupport.selectCuratedRecentHistory(all, privateMode, maxCount)
        }

        @JvmStatic
        fun buildCuratedHistorySignature(entries: List<WatchHistory.Entry>?): String {
            return KinoHomeCuratedLayoutAndMetaSupport.buildCuratedHistorySignature(entries)
        }

        @JvmStatic
        fun shouldAllowCardAmbientFollow(
            fullBleedTvHero: Boolean,
            scrollY: Int,
            stageHeightPx: Int,
        ): Boolean {
            return KinoHomeCuratedLayoutAndMetaSupport.shouldAllowCardAmbientFollow(
                fullBleedTvHero,
                scrollY,
                stageHeightPx,
            )
        }

        @JvmStatic
        fun curatedCatalogRefreshDelayMs(live: Boolean, stale: Boolean): Long = 0L

        @JvmStatic
        fun carouselHandlesKey(key: Int, count: Int, index: Int, leftDock: Boolean): Boolean {
            return KinoHomeCuratedLayoutAndMetaSupport.carouselHandlesKey(key, count, index, leftDock)
        }

        @JvmStatic
        fun canRenderCachedCategory(state: State, snapshot: Snapshot): Boolean {
            return if (state.category.isEmpty()) {
                !snapshot.recommendationsPending
            } else {
                state.selectedFilters.isEmpty() && state.categoryCache.containsKey(state.category)
            }
        }

        @JvmStatic
        fun isCategoryReturnEligible(
            focusTag: String?,
            inCategory: Boolean,
            scrolledOrPastFirstRow: Boolean,
        ): Boolean {
            return KinoUiLayoutPolicy.isCategoryReturnEligible(
                focusTag,
                inCategory,
                scrolledOrPastFirstRow,
            )
        }

        @JvmStatic
        fun clean(videos: MutableList<Cms.Video>?) {
            if (videos == null || videos.isEmpty()) return
            val ids = HashSet<String>(videos.size)
            val it = videos.iterator()
            while (it.hasNext()) {
                val v = it.next()
                val id = v.id.trim()
                if (id.isEmpty() || !ids.add(v.id)) {
                    it.remove()
                }
            }
        }

        @JvmStatic
        fun navigationKey(a: MainActivity, event: KeyEvent?): Boolean {
            if (event == null) return false
            return KinoHomeFocusNavigator.navigationKey(a, event)
        }
    }
}
