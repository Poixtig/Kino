// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.view.FocusFinder
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.poixtig.kino.ui.KinoSearchBeamView
import com.poixtig.kino.ui.KinoTvLeftKeyboardMetrics
import com.poixtig.kino.ui.KinoTvSearchGlyphView
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Dedicated global search page with the two-column TV layout and a local
 * remote-control keyboard.
 */
class GlobalSearchScreen(
    @JvmField val a: MainActivity,
    initialKeyword: String?
) : AutoCloseable {

    fun interface ImeEdit {
        fun run(): Boolean
    }

    @JvmField val initial: String = initialKeyword ?: ""
    @JvmField var keyboard: PinyinKeyboardModel? = null
    @JvmField var input: EditText? = null
    @JvmField var composition: TextView? = null
    @JvmField var status: TextView? = null
    @JvmField var syncingInput: Boolean = false
    @JvmField var imeActive: Boolean = false
    @JvmField var imeConnectionDepth: Int = 0
    @JvmField var pendingImeRead: Runnable? = null

    @JvmField var lastInputClickMs: Long = 0L
    @JvmField var resultPrivateMode: Boolean = false
    @JvmField var pageContext: TvSearchContext? = null
    @JvmField var contextDiscarded: Boolean = false
    @JvmField internal val pageRequests: TvSearchPageSlot = TvSearchPageSlot()
    @JvmField var pageFailureSource: String = ""
    @JvmField var pageFailureReason: String = ""
    @JvmField val searchSites: MutableList<Cms.Site> = ArrayList()
    @JvmField var excludedBySourceCheck: Int = 0
    @JvmField val sourceScroll: MutableMap<String, Int> = HashMap()
    @JvmField val sourceLimits: MutableMap<String, Int> = HashMap()
    @JvmField val sourceScrollPos: MutableMap<String, Int> = HashMap()
    @JvmField val sourceScrollOffset: MutableMap<String, Int> = HashMap()
    @JvmField val sourceFocus: MutableMap<String, String> = HashMap()
    @JvmField var pendingInputClick: Runnable? = null
    @JvmField var candidates: LinearLayout? = null
    @JvmField var keys: LinearLayout? = null
    @JvmField var resultBody: LinearLayout? = null
    @JvmField var sourceFilters: LinearLayout? = null
    @JvmField var coordinator: SearchCoordinator? = null
    @JvmField var retryCoordinator: SearchCoordinator? = null
    @JvmField internal var activeBatchHandoff: TvSearchBudget.BatchHandoff? = null
    @JvmField internal var activeRetryHandoff: TvSearchBudget.BatchHandoff? = null
    @JvmField var sourceCount: Int = 0
    @JvmField var columns: Int = 4
    @JvmField var retrySource: Button? = null
    @JvmField var closed: Boolean = false
    @JvmField var pageTicket: Int = 0
    @JvmField internal val composeBridge: com.poixtig.kino.compose.KinoComposeSearchBridge =
        com.poixtig.kino.compose.KinoComposeSearchBridge(this)
    @JvmField var searchSerial: Int = 0
    @JvmField var filterSwitchSerial: Int = 0
    @JvmField var candidatePage: Int = 0
    @JvmField var finished: Int = 0
    @JvmField var failed: Int = 0
    @JvmField var timedOut: Int = 0
    @JvmField var busy: Int = 0
    @JvmField var matched: Int = 0
    @JvmField var searchMultiSourceRev: Long = 0L
    @JvmField var activeFilter: String = ""
    @JvmField var activeSearchGroup: String = ""
    @JvmField var submitted: String = ""
    @JvmField var edited: String = ""
    @JvmField var lastLeftFocusTag: String = "primary"
    @JvmField var userMovedRightPaneFocus: Boolean = false
    @JvmField var suppressFilterFocusTrack: Boolean = false
    @JvmField var suppressGlobalCollapseSync: Boolean = false
    @JvmField var lowRamTvCached: Boolean? = null
    @JvmField var lastAllCountKey: String = ""
    @JvmField var lastAllCountValue: Int = 0
    @JvmField internal var imeDraft: TvSearchImeState = TvSearchImeState()
    @JvmField var pendingSearch: Runnable? = null
    @JvmField var pendingRender: Runnable? = null
    @JvmField var suggestionSerial: Int = 0
    @JvmField var suggestedQuery: String? = null
    @JvmField var suggestionScroll: HorizontalScrollView? = null
    @JvmField var titleSuggestions: LinearLayout? = null
    @JvmField var tvLeftSuggestionScroll: HorizontalScrollView? = null
    @JvmField var tvLeftSuggestions: LinearLayout? = null
    @JvmField var tvReservedSuggestZone: LinearLayout? = null
    @JvmField var tvPinyinSlot: FrameLayout? = null
    @JvmField var tvPinyinIdleHint: TextView? = null
    @JvmField var tvCompositionBadgeBg: GradientDrawable? = null
    @JvmField var tvLeftMetrics: KinoTvLeftKeyboardMetrics? = null
    @JvmField var filterScrollView: HorizontalScrollView? = null
    @JvmField val filterButtons: MutableMap<String, Button> = LinkedHashMap()
    @JvmField val filterBgs: MutableMap<String, GradientDrawable> = HashMap()
    @JvmField internal val filterSprings: MutableMap<String, FocusMotion.SpringHandle> = HashMap()
    @JvmField val filterNames: MutableMap<String, String> = HashMap()
    @JvmField val renderedFilterLabels: MutableMap<String, String> = HashMap()
    @JvmField val renderedFilterStates: MutableMap<String, Int> = HashMap()
    @JvmField val displayed: MutableSet<String> = LinkedHashSet()
    @JvmField val displayedItems: MutableList<TvSearchBudget.ProtectedItem> = ArrayList()
    @JvmField var resultGrid: LinearLayout? = null
    @JvmField var lastRow: LinearLayout? = null
    @JvmField var emptyResult: TextView? = null
    @JvmField var resultHint: TextView? = null
    @JvmField var tvHeaderTitle: TextView? = null
    @JvmField var tvHeaderMeta: TextView? = null
    @JvmField var tvTopHint: TextView? = null
    @JvmField var tvCollapseBubble: TextView? = null
    @JvmField internal var tvLeftPanel: TvScrollView? = null
    @JvmField var tvRightPanel: LinearLayout? = null
    @JvmField var tvInputCapsule: LinearLayout? = null
    @JvmField var tvInputCapsuleBg: GradientDrawable? = null
    @JvmField var tvSearchGlyph: View? = null
    @JvmField var pendingHideCollapseBubble: Runnable? = null
    @JvmField var tvLeftCollapsed: Boolean = false
    @JvmField var splitMotion: ValueAnimator? = null
    @JvmField var splitProgress: Float = 0f
    @JvmField var leftFocusMode: Int = 0
    @JvmField var tvContentWidthDp: Float = 0f
    @JvmField var tvFontScale: Float = 1f
    @JvmField var tvExpandedLeftWidthDp: Int = 0
    @JvmField var tvExpandedSplitGapDp: Int = 0
    @JvmField var tvSplitHeightPx: Int = 0
    @JvmField var tvRightChromePx: Int = 0
    @JvmField var tvCardChromePx: Int = 0
    @JvmField var tvCellOuterMarginPx: Int = 0
    @JvmField var moreResults: Button? = null
    @JvmField var retryAllBtn: Button? = null
    @JvmField var groupScopeBtn: Button? = null
    @JvmField var matchModeToggleBtn: Button? = null
    @JvmField var matchModeToggleBg: GradientDrawable? = null
    @JvmField internal var matchModeToggleSpring: FocusMotion.SpringHandle? = null
    @JvmField var exactMatchMode: Boolean =
        a.prefs?.getBoolean(Prefs.SEARCH_EXACT_MATCH, false) == true
    @JvmField internal var groupScopeSpring: FocusMotion.SpringHandle? = null
    @JvmField internal var tvInputCapsuleSpring: FocusMotion.SpringHandle? = null
    @JvmField var tvSearchGlyphFocusProgress: Float = 0f
    @JvmField var tvStateContainer: LinearLayout? = null
    @JvmField var tvRecentContainer: LinearLayout? = null
    @JvmField var tvFooterRow: LinearLayout? = null
    @JvmField var tvSearchBeam: KinoSearchBeamView? = null
    @JvmField internal var tvRecentScroll: TvScrollView? = null
    @JvmField var tvResultRecycler: RecyclerView? = null
    @JvmField var tvResultLayout: GridLayoutManager? = null
    @JvmField internal var tvResultAdapter: TvSearchPosterAdapter? = null
    @JvmField var shownLimit: Int = TV_INITIAL_SHOWN_LIMIT
    @JvmField var renderPasses: Int = 0
    @JvmField var searchArtworkScope: Int = 0
    @JvmField var focusNewResults: Boolean = false
    @JvmField var restoringResults: Boolean = false
    @JvmField var cacheDirty: Boolean = false
    @JvmField var globalBudgetCapped: Boolean = false
    @JvmField var pendingPaginationFocus: Boolean = false
    @JvmField var deferredRerankPending: Boolean = false
    @JvmField var pendingPaginationTargetIndex: Int = -1
    @JvmField var pendingPaginationAnchorKey: String = ""
    @JvmField var pendingPaginationPrevKeys: Set<String> = emptySet()
    @JvmField var lastCacheSnapshotMs: Long = 0L
    @JvmField var searchStartedMs: Long = 0L
    @JvmField var totalRenderUiMs: Long = 0L
    @JvmField var maxRenderUiMs: Long = 0L
    @JvmField var peakRetainedVideos: Int = 0
    @JvmField var peakInFlightImages: Int = 0
    @JvmField var searchSourceArrivals: Int = 0
    @JvmField var resultScroll: ScrollView? = null
    @JvmField var savedResultScroll: Int = 0
    @JvmField var savedRecyclerPos: Int = 0
    @JvmField var savedRecyclerOffset: Int = 0
    @JvmField var resultTime: Long = 0L
    @JvmField var resultConfig: Cms.Config? = null
    @JvmField val results: LinkedHashMap<String, SourceResult> = LinkedHashMap()
    @JvmField val posterCards: MutableMap<String, LinearLayout> = HashMap()
    @JvmField val modeButtons: MutableMap<PinyinKeyboardModel.Mode, Button> = LinkedHashMap()
    @JvmField val modeButtonBgs: MutableMap<PinyinKeyboardModel.Mode, GradientDrawable> = HashMap()
    @JvmField internal val modeButtonSprings: MutableMap<PinyinKeyboardModel.Mode, FocusMotion.SpringHandle> =
        HashMap()
    @JvmField internal var qrServer: SearchInputServer? = null
    @JvmField var qrGeneration: Int = 0
    @JvmField var qrAddress: String = ""
    @JvmField internal var qrDialog: AppDialog? = null
    @JvmField var retainedRoot: FrameLayout? = null
    @JvmField var retainedBody: LinearLayout? = null
    @JvmField var tvLeftInnerWidthPx: Int = 0
    @JvmField var tvResultColumnWidthPx: Int = 0
    @JvmField var tvCardPosterWidthPx: Int = 0
    @JvmField var tvCardPosterHeightPx: Int = 0

    @JvmField var resumeSyncNeeded: Boolean = false
    @JvmField var resumeResultsSyncNeeded: Boolean = false
    @JvmField var predictedTitle: String = ""
    @JvmField var predictedFor: String = ""
    @JvmField var visibleSourceLimit: Int = 25
    @JvmField var moreSourcesButton: Button? = null
    @JvmField val qrLock: Any = Any()

    internal class Snapshot(screen: GlobalSearchScreen) {
        val context: TvSearchContext? = screen.pageContext
        val query: String = screen.submitted
        val filter: String = screen.activeFilter
        val time: Long = screen.resultTime
        val sites: List<Cms.Site> = ArrayList(screen.searchSites)
        val results: Map<String, SourceResult> = LinkedHashMap(screen.results)
        val scroll: Map<String, Int> = HashMap(screen.sourceScroll)
        val limits: Map<String, Int> = HashMap(screen.sourceLimits)
        val scrollPos: Map<String, Int> = HashMap(screen.sourceScrollPos)
        val scrollOffset: Map<String, Int> = HashMap(screen.sourceScrollOffset)
        val focus: Map<String, String> = HashMap(screen.sourceFocus)
        val keyboard: PinyinKeyboardModel.Snapshot? = screen.keyboard?.snapshot()
        val ime: TvSearchImeState = screen.imeDraft.copy()
        val candidatePage: Int = screen.candidatePage
        val excludedByCheck: Int = screen.excludedBySourceCheck
        val exactMatch: Boolean = screen.exactMatchMode
    }

    class SourceResult {
        @JvmField val site: Cms.Site
        @JvmField val videos: List<Cms.Video>
        @JvmField val outcome: SearchCoordinator.Outcome
        @JvmField internal val pages: TvSearchPages?

        constructor(site: Cms.Site, videos: List<Cms.Video>, outcome: SearchCoordinator.Outcome) {
            this.site = site
            this.videos = videos
            this.outcome = outcome
            this.pages = null
        }

        internal constructor(
            site: Cms.Site,
            videos: List<Cms.Video>,
            outcome: SearchCoordinator.Outcome,
            pages: TvSearchPages?
        ) {
            this.site = site
            this.videos = videos
            this.outcome = outcome
            this.pages = pages
        }
    }

    fun handleBackPressed(): Boolean {
        if (closed) return false
        val dlg = qrDialog
        if (dlg != null && dlg.isShowing) {
            dlg.dismiss()
            qrDialog = null
            return true
        }
        if (TvQrInputHelper.isActive()) {
            TvQrInputHelper.dismissActive()
            return true
        }
        val inp = input
        if (imeActive && inp != null) {
            finishSystemIme(false)
            hideSystemIme()
            inp.isCursorVisible = false
            inp.showSoftInputOnFocus = false
            return true
        }
        return false
    }

    fun handleMenuKey(event: KeyEvent?): Boolean {
        if (!current() || event == null) return false
        if (event.keyCode != KeyEvent.KEYCODE_MENU) return false
        if (MainActivity.isMenuShortPress(event.action, event.isCanceled, event.flags)) {
            val recent = tvRecentContainer
            val inp = input
            if (tvLeftCollapsed) {
                expandLeftPanel(true)
            } else if (submitted.isNotEmpty() ||
                (recent != null &&
                    recent.visibility == View.VISIBLE &&
                    findFirstFocusable(recent) != null)
            ) {
                focusRightPaneForSearch()
            } else if (inp != null && inp.isShown) {
                inp.requestFocus()
            }
        }
        return true
    }

    fun hasUnrenderedResults(): Boolean {
        if (results.isEmpty()) return false
        val ranked = collectCurrentRankedHits()
        val cap = min(shownLimit, ranked.size)
        for (i in 0 until cap) {
            if (!displayed.contains(ranked[i].stableKey())) return true
        }
        return false
    }

    fun resumeOrShow() {
        val rRoot = retainedRoot
        val rBody = retainedBody
        if (rRoot != null &&
            rBody != null &&
            a.tvStage != null &&
            rRoot.parent === a.tvStage &&
            pageContext != null &&
            contextMatches() &&
            keyboard != null
        ) {
            a.preparePage(false)
            closed = false
            pageTicket = a.generation
            a.root = rRoot
            a.body = rBody
            a.scroll = null
            a.homeDock = null
            a.homeAmbient = null
            a.presentRoot(rRoot, true)
            a.watchRootLayout(rRoot)
            hideCollapseReminderBubble(false)
            updateResultHeader()
            syncTvPinyinBarVisibility()
            updateTitleSuggestions()
            val needCards = resumeResultsSyncNeeded || hasUnrenderedResults()
            val needSync = resumeSyncNeeded || needCards
            resumeSyncNeeded = false
            resumeResultsSyncNeeded = false
            if (sourceCount > 0) {
                updateStatus(sourceCount)
            }
            if (needSync) {
                renderFilters()
                if (needCards) {
                    renderResults()
                }
            }
            val targetTag = resolveResumeFocusTag()
            val rv = tvResultRecycler
            val lm = tvResultLayout
            if (rv != null && lm != null) {
                val pos = savedRecyclerPos
                val off = savedRecyclerOffset
                val adapter = tvResultAdapter
                if (pos >= 0 && adapter != null && pos < adapter.itemCount) {
                    lm.scrollToPositionWithOffset(pos, off)
                }
                if (!targetTag.isNullOrEmpty()) {
                    val immediate = rRoot.findViewWithTag<View>(targetTag)
                    if (immediate != null && immediate.isShown && immediate.isFocusable) {
                        a.tvInitialFocus = immediate
                    } else {
                        val serial = searchSerial
                        rv.post {
                            if (!current() || serial != searchSerial) return@post
                            val delayed = rRoot.findViewWithTag<View>(targetTag)
                            if (delayed != null && delayed.isShown && delayed.isFocusable) {
                                delayed.requestFocus()
                            }
                        }
                    }
                }
            } else {
                if (!targetTag.isNullOrEmpty()) {
                    val v = rRoot.findViewWithTag<View>(targetTag)
                    if (v != null && v.isShown && v.isFocusable) {
                        a.tvInitialFocus = v
                    }
                }
                val rScroll = resultScroll
                if (rScroll != null && savedResultScroll > 0) {
                    val restoreScrollY = savedResultScroll
                    val serial = searchSerial
                    rScroll.post {
                        if (current() && serial == searchSerial && resultScroll != null) {
                            resultScroll?.scrollTo(0, restoreScrollY)
                        }
                    }
                }
            }
            if (a.tvInitialFocus == null) {
                if (tvLeftCollapsed) {
                    val tab = filterButtons[activeFilter] ?: filterButtons[""]
                    if (tab != null && tab.isShown) {
                        a.tvInitialFocus = tab
                    }
                } else if (input != null) {
                    a.tvInitialFocus = input
                }
            }
            resumePendingSources()
            return
        }
        retainedRoot = null
        retainedBody = null
        show()
    }

    fun resolveResumeFocusTag(): String? {
        var targetTag = sourceFocus[activeFilter]
        if (targetTag.isNullOrEmpty() && a.current != null) {
            targetTag = a.current?.focus
        }
        return targetTag
    }

    fun show() {
        if (splitMotion != null) finishPaneMotion()
        if (pageContext != null && !contextMatches()) discardContext()
        var restoredKeyboard = keyboard?.snapshot()
        var restoredCandidatePage = candidatePage
        var restored = keyboard?.query() ?: if (contextDiscarded) "" else initial
        val saved = cache
        if (results.isEmpty() &&
            saved != null &&
            saved.context != null &&
            !a.privateMode &&
            saved.context.matches(a.config, a.privateMode, a.engineEpoch) &&
            System.currentTimeMillis() - saved.time in 0L until 7_200_000L &&
            restored.trim().isNotEmpty() &&
            restored.trim() == saved.query
        ) {
            submitted = saved.query
            restored = submitted
            restoredKeyboard = saved.keyboard
            imeDraft = saved.ime.copy()
            restoredCandidatePage = saved.candidatePage
            exactMatchMode = saved.exactMatch
            resultConfig = a.config
            resultPrivateMode = a.privateMode
            resultTime = saved.time
            results.putAll(saved.results)
            searchSites.addAll(saved.sites)
            excludedBySourceCheck = saved.excludedByCheck
            sourceCount = searchSites.size
            activeFilter = saved.filter
            sourceScroll.putAll(saved.scroll)
            sourceLimits.putAll(saved.limits)
            sourceScrollPos.putAll(saved.scrollPos)
            sourceScrollOffset.putAll(saved.scrollOffset)
            sourceFocus.putAll(saved.focus)
            shownLimit = sourceLimits[activeFilter] ?: TV_INITIAL_SHOWN_LIMIT
            savedResultScroll = sourceScroll[activeFilter] ?: 0
            savedRecyclerPos = sourceScrollPos[activeFilter] ?: 0
            savedRecyclerOffset = sourceScrollOffset[activeFilter] ?: 0
            recount()
        }
        val searchAgain = submitted.isNotEmpty() || (!contextDiscarded && initial.trim().isNotEmpty())
        val reuse =
            results.isNotEmpty() &&
                submitted == restored.trim() &&
                resultConfig === a.config &&
                resultPrivateMode == a.privateMode &&
                System.currentTimeMillis() - resultTime in 0L until 7_200_000L
        a.renderDirectTvPage()

        retainedRoot = if (a.isTvDevice()) a.root else null
        retainedBody = if (a.isTvDevice()) a.body else null
        closed = false
        edited = ""
        syncingInput = false
        imeActive = false
        lastInputClickMs = 0L
        lastLeftFocusTag = "primary"
        pendingInputClick?.let {
            a.ui.removeCallbacks(it)
            pendingInputClick = null
        }
        filterButtons.clear()
        filterBgs.clear()
        filterSprings.clear()
        filterNames.clear()
        renderedFilterLabels.clear()
        renderedFilterStates.clear()
        displayed.clear()
        displayedItems.clear()
        clearCards()
        modeButtons.clear()
        modeButtonBgs.clear()
        modeButtonSprings.clear()
        globalBudgetCapped = false
        cacheDirty = false
        resultGrid = null
        lastRow = null
        emptyResult = null
        moreResults = null
        retryAllBtn = null
        groupScopeBtn = null
        matchModeToggleBtn = null
        matchModeToggleBg = null
        matchModeToggleSpring = null
        groupScopeSpring = null
        tvResultRecycler = null
        tvResultLayout = null
        tvResultAdapter = null
        tvStateContainer = null
        tvSearchBeam?.setSearching(false)
        tvSearchBeam = null
        tvRecentContainer = null
        tvRecentScroll = null
        tvFooterRow = null
        tvHeaderTitle = null
        tvHeaderMeta = null
        tvTopHint = null
        tvLeftPanel = null
        tvRightPanel = null
        tvInputCapsule = null
        tvInputCapsuleBg = null
        tvInputCapsuleSpring = null
        tvSearchGlyphFocusProgress = 0f
        tvSearchGlyph = null
        hideCollapseReminderBubble(false)
        tvCollapseBubble = null
        tvLeftCollapsed = false
        tvLeftSuggestionScroll = null
        tvLeftSuggestions = null
        tvReservedSuggestZone = null
        tvPinyinSlot = null
        tvPinyinIdleHint = null
        tvCompositionBadgeBg = null
        tvLeftMetrics = null
        filterScrollView = null
        pageTicket = a.generation
        if (!reuse) {
            searchMultiSourceRev = 0L
        }
        pageContext = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
        // Solid opaque BG_PAGE avoids 1920x1080 full-screen GradientDrawable shader overdraw on
        // Mali-450 during RecyclerView scroll frames and matches KinoTvSearchPosterArtView corner
        // masks.
        a.root?.setBackgroundColor(BG_PAGE)
        val kb: PinyinKeyboardModel = try {
            if (!PinyinKeyboardModel.hasWarmSharedDictionary()) {
                PinyinKeyboardModel.warmSharedDictionary(
                    a.assets.open("search/pinyin-characters.tsv")
                )
            }
            PinyinKeyboardModel.warmSharedPhrases(
                a.assets.open("search/pinyin-phrases.dict.yaml"),
                a.assets.open("search/title-phrases.txt"),
            )
            PinyinKeyboardModel.fromWarmSharedDictionary()
        } catch (_: Exception) {
            a.paragraph("内置拼音字库无法读取，请重新安装完整版本。")
            return
        }
        keyboard = kb
        if (restoredKeyboard != null) kb.restore(restoredKeyboard)
        else kb.set(restored)

        buildTvAppleStyleLayout(reuse, restored, searchAgain, restoredCandidatePage)
        if (reuse) resumePendingSources()
    }

    private fun resumePendingSources() {
        if (!current() || coordinator != null || submitted.isEmpty() || finished >= sourceCount) {
            return
        }
        val pending = ArrayList<Cms.Site>()
        for (site in pendingSources(searchSites, results)) {
            if (a.isSiteEnabledInMultiSource(site.key)) {
                pending.add(site)
            } else {
                results[site.key] = SourceResult(site, emptyList(), SearchCoordinator.Outcome.BUSY)
            }
        }
        recount()
        if (pending.isNotEmpty()) {
            startSources(pending, submitted, searchSerial)
        }
        updateStatus(sourceCount)
    }

    private fun buildTvAppleStyleLayout(
        reuse: Boolean,
        restored: String,
        searchAgain: Boolean,
        restoredCandidatePage: Int
    ) {
        val dm = a.resources.displayMetrics
        val density = max(0.5f, dm.density)
        val scaledDensity = max(density, dm.scaledDensity)
        val fontScale = max(0.85f, a.resources.configuration.fontScale)
        val windowWidthDp = a.windowWidth() / density
        val windowHeightDp = a.windowHeight() / density

        val compactHeader = fontScale > 1.15f || windowHeightDp < 470f
        val outerHPadDp = if (windowWidthDp < 780f) 18 else 26
        val outerTopDp = if (compactHeader) 8 else 10
        val outerBottomDp = if (compactHeader) 8 else 10
        a.body?.setPadding(
            a.dp(outerHPadDp.toFloat()),
            a.dp(outerTopDp.toFloat()),
            a.dp(outerHPadDp.toFloat()),
            a.dp(outerBottomDp.toFloat())
        )
        a.body?.clipChildren = false
        a.body?.clipToPadding = false

        // Slim top bar ("搜索" title + private-space tag when active + frosted remote hint pill)
        val topBar = a.row()
        topBar.gravity = Gravity.CENTER_VERTICAL
        val pageTitle = a.text("搜索", 23f, TEXT_PRIMARY)
        pageTitle.setTypeface(null, Typeface.BOLD)
        pageTitle.includeFontPadding = false
        topBar.addView(pageTitle, LinearLayout.LayoutParams(-2, -2))
        if (a.privateMode) {
            val brandSub = a.text(" · 隐私空间", 11.5f, TEXT_MUTED)
            brandSub.includeFontPadding = false
            val brandLp = LinearLayout.LayoutParams(-2, -2)
            brandLp.leftMargin = a.dp(8f)
            topBar.addView(brandSub, brandLp)
        }
        val spacer = View(a)
        topBar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        val topHint = a.text("↑↓←→ 移动  ·  确认选择  ·  返回退出", 10.5f, TEXT_SECONDARY)
        topHint.includeFontPadding = false
        topHint.isSingleLine = true
        topHint.setPadding(a.dp(10f), a.dp(3f), a.dp(10f), a.dp(3f))
        val hintPillBg = GradientDrawable()
        hintPillBg.setColor(0x16ffffff)
        hintPillBg.cornerRadius = a.dp(11f).toFloat()
        topHint.background = hintPillBg
        topBar.addView(topHint, LinearLayout.LayoutParams(-2, -2))
        tvTopHint = topHint
        val topBarH = a.dp(if (compactHeader) 30f else 32f)
        val topBarGap = a.dp(if (compactHeader) 4f else 6f)
        val topBarLp = LinearLayout.LayoutParams(-1, topBarH)
        topBarLp.bottomMargin = topBarGap
        a.body?.addView(topBar, topBarLp)

        val splitHeightPx = max(
            a.dp(300f),
            a.windowHeight() - a.dp((outerTopDp + outerBottomDp).toFloat()) - topBarH - topBarGap
        )
        val splitHeightDp = max(300, floor((splitHeightPx / density).toDouble()).toInt())
        val leftMetrics = computeKinoTvLeftKeyboardMetrics(
            windowWidthDp, windowHeightDp, fontScale, splitHeightDp
        )
        tvLeftMetrics = leftMetrics

        val contentWidthDp = leftMetrics.contentWidthDp
        val leftWidthDp = leftMetrics.leftWidthDp
        val splitGapDp = leftMetrics.splitGapDp
        val rightWidthDp = max(320f, contentWidthDp - leftWidthDp - splitGapDp)

        tvContentWidthDp = contentWidthDp
        tvFontScale = fontScale
        tvExpandedLeftWidthDp = leftWidthDp
        tvExpandedSplitGapDp = splitGapDp
        tvSplitHeightPx = splitHeightPx

        columns = computeTvSearchColumns(rightWidthDp, fontScale)
        val rightWidthPx = a.dp(rightWidthDp.roundToInt().toFloat())
        val cellOuterMarginPx = a.dp(8f)
        tvCellOuterMarginPx = cellOuterMarginPx
        tvResultColumnWidthPx = max(a.dp(92f), (rightWidthPx - a.dp(8f)) / max(1, columns))

        // Reserve FULL 2 title lines + FULL 1 metadata line + focus-ring & chrome heights using
        // real scaledDensity BEFORE deriving 2:3 poster height so Row 1 metadata is 100% visible
        // in normal and focused states across 1080p, simulated 720p, and 1.3x fontScale.
        val filterBarH = a.dp(if (fontScale > 1.15f) 38f else 44f)
        val filterBarTop = a.dp(if (fontScale > 1.15f) 3f else 4f)
        val sugBarH = a.dp(if (fontScale > 1.15f) 38f else 34f)
        val sugBarBottom = a.dp(4f)
        val footerBarH = a.dp(if (fontScale > 1.15f) 36f else 40f)
        val headerLinePx = ceil((21f * scaledDensity * 1.32f).toDouble()).toInt()
        val statusLinePx = ceil((12f * scaledDensity * 1.35f).toDouble()).toInt() + a.dp(6f)
        val rvVertPadPx = a.dp(10f) + a.dp(12f)
        val rightChromePx = headerLinePx +
            filterBarH +
            filterBarTop +
            statusLinePx +
            sugBarH +
            sugBarBottom +
            footerBarH +
            rvVertPadPx
        val titleTwoLinesPx = ceil((2f * 14.5f * scaledDensity * 1.32f).toDouble()).toInt() + a.dp(6f)
        val metaOneLinePx = ceil((14f * scaledDensity * 1.45f).toDouble()).toInt() + a.dp(6f)
        val cardChromePx = a.dp((5 + 10 + 4 + 7 + 3 + 12).toFloat()) + titleTwoLinesPx + metaOneLinePx
        tvRightChromePx = rightChromePx
        tvCardChromePx = cardChromePx
        val maxPosterH = max(a.dp(108f), splitHeightPx - rightChromePx - cardChromePx)
        val rawPosterW = max(a.dp(76f), tvResultColumnWidthPx - cellOuterMarginPx - a.dp(6f))
        val cappedPosterW = max(a.dp(72f), (maxPosterH / 1.5f).roundToInt())
        tvCardPosterWidthPx = min(rawPosterW, cappedPosterW)
        tvCardPosterHeightPx = (tvCardPosterWidthPx * 1.5f).roundToInt()

        val split = object : FrameLayout(a) {
            override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
                val leftPanel = tvLeftPanel
                if (!tvLeftCollapsed &&
                    leftPanel != null &&
                    event != null &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                ) {
                    val focused = findFocus()
                    if (focused != null && isFocusInside(leftPanel, focused)) {
                        val imeEditing = imeActive && focused === input
                        val nextRight = if (imeEditing) {
                            null
                        } else {
                            FocusFinder.getInstance()
                                .findNextFocus(leftPanel, focused, View.FOCUS_RIGHT)
                        }
                        val hasSameRowRight =
                            isSameRowRightNeighbor(leftPanel, focused, nextRight)
                        if (shouldFocusRightFromLeftPanelBoundary(
                                true, tvLeftCollapsed, imeEditing, hasSameRowRight
                            )
                        ) {
                            return focusRightFromLeft()
                        }
                        if (hasSameRowRight && nextRight != null && nextRight.requestFocus()) {
                            return true
                        }
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }
        split.clipChildren = true
        split.clipToPadding = false
        a.body?.addView(split, LinearLayout.LayoutParams(-1, splitHeightPx))

        // ---- Left Input Panel (~34% width, collapsible frosted glass dock with zero Y-jitter) ----
        val leftPadHDp = leftMetrics.leftPadHDp
        val leftPadVDp = leftMetrics.leftPadVDp
        val left = a.vertical()
        left.setPadding(
            a.dp(leftPadHDp.toFloat()),
            a.dp(leftPadVDp.toFloat()),
            a.dp(leftPadHDp.toFloat()),
            a.dp(leftPadVDp.toFloat())
        )
        left.clipChildren = false
        left.clipToPadding = false
        val keyboardScroll = TvScrollView(a)
        keyboardScroll.setFocusFrameEnabled(false)
        keyboardScroll.tag = "search-keyboard-scroll"
        keyboardScroll.isVerticalScrollBarEnabled = false
        keyboardScroll.isFillViewport = false
        keyboardScroll.isFocusable = false
        keyboardScroll.isFocusableInTouchMode = false
        keyboardScroll.background = TvPageSurface.panel(a)
        keyboardScroll.clipChildren = true
        keyboardScroll.clipToPadding = true
        keyboardScroll.addView(left, FrameLayout.LayoutParams(-1, -2))
        tvLeftPanel = keyboardScroll
        leftFocusMode = keyboardScroll.descendantFocusability
        splitProgress = 0f
        split.addView(
            keyboardScroll,
            FrameLayout.LayoutParams(
                a.dp(leftWidthDp.toFloat()),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.LEFT
            )
        )

        tvLeftInnerWidthPx = max(a.dp(180f), a.dp((leftWidthDp - leftPadHDp * 2).toFloat()))

        // 1. Search Input Row: single unified focus capsule [glyph + EditText] + peer QR icon
        val inputRowH = a.dp(leftMetrics.inputRowHDp.toFloat())
        val qrBtnPx = inputRowH
        val capsuleBg = GradientDrawable()
        capsuleBg.setColor(BG_FIELD)
        capsuleBg.cornerRadius = a.dp(10f).toFloat()
        tvInputCapsuleBg = capsuleBg

        val inputCapsule = a.row()
        inputCapsule.tag = "search-input-capsule"
        inputCapsule.gravity = Gravity.CENTER_VERTICAL
        inputCapsule.setPadding(a.dp(8f), 0, a.dp(8f), 0)
        inputCapsule.background = capsuleBg
        tvInputCapsule = inputCapsule

        val searchGlyph = buildTvSearchGlyph()
        tvSearchGlyph = searchGlyph
        val glyphLp = LinearLayout.LayoutParams(a.dp(18f), a.dp(18f))
        glyphLp.rightMargin = a.dp(6f)
        inputCapsule.addView(searchGlyph, glyphLp)

        val editInput = createSearchEditText(true)
        input = editInput
        inputCapsule.addView(editInput, LinearLayout.LayoutParams(0, -1, 1f))

        val inputRow = a.row()
        inputRow.gravity = Gravity.CENTER_VERTICAL
        inputRow.clipChildren = false
        inputRow.clipToPadding = false
        inputRow.addView(inputCapsule, LinearLayout.LayoutParams(0, inputRowH, 1f))

        val qrIconBtn = buildTvQrIconButton()
        val qrLp = LinearLayout.LayoutParams(qrBtnPx, inputRowH)
        qrLp.leftMargin = a.dp(6f)
        inputRow.addView(qrIconBtn, qrLp)
        val inputRowLp = LinearLayout.LayoutParams(-1, inputRowH)
        inputRowLp.bottomMargin = a.dp(leftMetrics.inputGapDp.toFloat())
        left.addView(inputRow, inputRowLp)

        // 3. Always-Visible Constant-Height Reserved Suggestion + Pinyin Candidate Zone
        val reservedZone = a.vertical()
        reservedZone.tag = "search-reserved-suggest-zone"
        reservedZone.isFocusable = false
        reservedZone.isFocusableInTouchMode = false
        reservedZone.clipChildren = false
        reservedZone.clipToPadding = false
        reservedZone.visibility = View.VISIBLE
        tvReservedSuggestZone = reservedZone

        // 3a. Upper Sub-Slot: Quick-completion / live title suggestion capsules (ALWAYS VISIBLE)
        val leftSugScroll = HorizontalScrollView(a)
        leftSugScroll.tag = "search-left-suggestions-scroll"
        leftSugScroll.isHorizontalScrollBarEnabled = false
        leftSugScroll.isFocusable = false
        leftSugScroll.isFocusableInTouchMode = false
        leftSugScroll.clipChildren = true
        leftSugScroll.clipToPadding = true
        leftSugScroll.visibility = View.VISIBLE
        tvLeftSuggestionScroll = leftSugScroll

        val leftSugs = a.row()
        leftSugs.tag = "search-left-suggestions"
        leftSugs.gravity = Gravity.CENTER_VERTICAL
        leftSugs.isFocusable = false
        leftSugs.isFocusableInTouchMode = false
        leftSugs.clipChildren = false
        leftSugs.clipToPadding = false
        leftSugs.setPadding(a.dp(3f), 0, a.dp(6f), 0)
        tvLeftSuggestions = leftSugs
        leftSugScroll.addView(leftSugs, FrameLayout.LayoutParams(-2, -1))
        val leftSugLp = LinearLayout.LayoutParams(-1, a.dp(leftMetrics.suggestSlotHDp.toFloat()))
        leftSugLp.bottomMargin = a.dp(leftMetrics.reservedInnerGapDp.toFloat())
        reservedZone.addView(leftSugScroll, leftSugLp)

        // 3b. Lower Sub-Slot: Pinyin composition badge + horizontal candidate pills (ALWAYS VISIBLE)
        val pinyinSlot = FrameLayout(a)
        pinyinSlot.tag = "search-pinyin-slot"
        pinyinSlot.isFocusable = false
        pinyinSlot.isFocusableInTouchMode = false
        pinyinSlot.clipChildren = true
        pinyinSlot.clipToPadding = true
        pinyinSlot.setPadding(a.dp(6f), 0, a.dp(6f), 0)
        val pinyinSlotBg = GradientDrawable()
        pinyinSlotBg.setColor(0x5516161a)
        pinyinSlotBg.setStroke(max(1, a.dp(0.8f)), 0x12ffffff)
        pinyinSlotBg.cornerRadius = a.dp(9f).toFloat()
        pinyinSlot.background = pinyinSlotBg
        pinyinSlot.visibility = View.VISIBLE
        tvPinyinSlot = pinyinSlot

        val idleHint = a.text("拼音候选词", 10.5f, TEXT_MUTED)
        idleHint.tag = "search-pinyin-idle-hint"
        idleHint.isSingleLine = true
        idleHint.ellipsize = TextUtils.TruncateAt.END
        idleHint.includeFontPadding = false
        idleHint.gravity = Gravity.START or Gravity.CENTER_VERTICAL
        idleHint.alpha = 0.36f
        idleHint.isFocusable = false
        idleHint.isFocusableInTouchMode = false
        idleHint.isClickable = false
        tvPinyinIdleHint = idleHint
        pinyinSlot.addView(idleHint, FrameLayout.LayoutParams(-1, -1))

        val tvPinyinActiveRow = a.row()
        tvPinyinActiveRow.gravity = Gravity.CENTER_VERTICAL
        tvPinyinActiveRow.isFocusable = false
        tvPinyinActiveRow.isFocusableInTouchMode = false
        tvPinyinActiveRow.clipChildren = false
        tvPinyinActiveRow.clipToPadding = false

        val compBadgeBg = GradientDrawable()
        compBadgeBg.setColor(0x24ffffff)
        compBadgeBg.cornerRadius = a.dp(6f).toFloat()
        tvCompositionBadgeBg = compBadgeBg

        val compTv = a.text("", 11f, TEXT_PRIMARY)
        compTv.isSingleLine = true
        compTv.ellipsize = TextUtils.TruncateAt.START
        compTv.includeFontPadding = false
        compTv.gravity = Gravity.CENTER_VERTICAL
        compTv.isFocusable = false
        compTv.isClickable = false
        compTv.visibility = View.GONE
        composition = compTv
        val compLp = LinearLayout.LayoutParams(-2, -2)
        compLp.rightMargin = a.dp(6f)
        tvPinyinActiveRow.addView(compTv, compLp)

        val candRow = a.row()
        candRow.gravity = Gravity.CENTER_VERTICAL
        candRow.isFocusable = false
        candRow.isFocusableInTouchMode = false
        candRow.clipChildren = false
        candRow.clipToPadding = false
        candRow.visibility = View.GONE
        candidates = candRow
        tvPinyinActiveRow.addView(candRow, LinearLayout.LayoutParams(0, -1, 1f))

        pinyinSlot.addView(tvPinyinActiveRow, FrameLayout.LayoutParams(-1, -1))
        reservedZone.addView(
            pinyinSlot,
            LinearLayout.LayoutParams(-1, a.dp(leftMetrics.pinyinSlotHDp.toFloat()))
        )

        val reservedZoneLp =
            LinearLayout.LayoutParams(-1, a.dp(leftMetrics.reservedSuggestZoneHDp.toFloat()))
        reservedZoneLp.bottomMargin = a.dp(leftMetrics.reservedZoneGapDp.toFloat())
        left.addView(reservedZone, reservedZoneLp)

        // Keyboard type + Search match mode row: [拼音] [字母] [123] [模糊搜索/精确搜索]
        val kbdModeRow = a.row()
        kbdModeRow.gravity = Gravity.CENTER_VERTICAL
        kbdModeRow.clipChildren = false
        kbdModeRow.clipToPadding = false
        modeButton(kbdModeRow, "拼音", PinyinKeyboardModel.Mode.PINYIN, 0)
        modeButton(kbdModeRow, "字母", PinyinKeyboardModel.Mode.LETTERS, 0)
        modeButton(kbdModeRow, "123", PinyinKeyboardModel.Mode.NUMBERS, 0)
        val mmBtn = createKeyboardMatchModeToggle(kbdModeRow)
        matchModeToggleBtn = mmBtn
        val mmBtnH = a.dp(max(22, leftMetrics.kbdModeRowHDp - 2).toFloat())
        val mmToggleLp = LinearLayout.LayoutParams(0, mmBtnH, 1.55f)
        mmToggleLp.setMargins(a.dp(3f), a.dp(1f), a.dp(3f), a.dp(1f))
        kbdModeRow.addView(mmBtn, mmToggleLp)
        refreshMatchModeButtons()
        val kbdModeLp = LinearLayout.LayoutParams(-1, a.dp(leftMetrics.kbdModeRowHDp.toFloat()))
        kbdModeLp.bottomMargin = a.dp(leftMetrics.kbdModeGapDp.toFloat())
        left.addView(kbdModeRow, kbdModeLp)

        // 5. 6x5 Roomy On-screen Remote Keyboard (pinned cleanly in lower panel)
        val keysBox = a.vertical()
        keysBox.clipChildren = false
        keysBox.clipToPadding = false
        keys = keysBox
        left.addView(keysBox)

        // 6. Bottom Command Row: [空格 | 退格 | 清空 | 搜索]
        val cmdRow = a.row()
        cmdRow.gravity = Gravity.CENTER_VERTICAL
        cmdRow.clipChildren = false
        cmdRow.clipToPadding = false
        val cmdBtnH = a.dp(leftMetrics.cmdBtnHDp.toFloat())
        addTvCommandButton(cmdRow, "空格", "search-space", false, 0, cmdBtnH) {
            keyboard?.space()
            changed()
        }
        addTvCommandButton(cmdRow, "退格", "search-delete", false, 0, cmdBtnH) {
            keyboard?.backspace()
            changed()
        }
        addTvCommandButton(cmdRow, "清空", "search-clear", false, 0, cmdBtnH) {
            keyboard?.clear()
            changed()
        }
        addTvCommandButton(cmdRow, "搜索", "search-submit", true, 0, cmdBtnH) { submit() }
        val cmdRowLp = LinearLayout.LayoutParams(-1, cmdBtnH)
        cmdRowLp.topMargin = a.dp(leftMetrics.cmdTopGapDp.toFloat())
        left.addView(cmdRow, cmdRowLp)

        // ---- Right Content Area (~66% width; expands to 100% when left sidebar collapses) ----
        val right = object : LinearLayout(a) {
            override fun dispatchKeyEvent(event: KeyEvent?): Boolean {
                if (super.dispatchKeyEvent(event)) return true
                if (tvLeftCollapsed &&
                    event != null &&
                    event.action == KeyEvent.ACTION_DOWN &&
                    event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                ) {
                    val focused = findFocus()
                    val nextLeft = if (focused == null) {
                        null
                    } else {
                        FocusFinder.getInstance().findNextFocus(this, focused, View.FOCUS_LEFT)
                    }
                    if (shouldAutoExpandOnLeftBoundary(
                            true,
                            tvLeftCollapsed,
                            !isSameRowLeftNeighbor(this, focused, nextLeft)
                        )
                    ) {
                        return restoreLeftFocus()
                    }
                }
                return false
            }
        }
        right.orientation = LinearLayout.VERTICAL
        right.tag = "search-right-panel"
        right.clipChildren = true
        right.clipToPadding = true
        tvRightPanel = right
        split.addView(
            right,
            FrameLayout.LayoutParams(rightWidthPx, -1, Gravity.TOP or Gravity.LEFT)
        )
        layoutPaneProgress(0f)
        observePaneFocus(split, keyboardScroll, right)

        // Right Header: Apple TV bold section title + glass pill mode & count badge
        val rightHeader = a.row()
        rightHeader.gravity = Gravity.CENTER_VERTICAL
        val hdrTitle = a.text("探索与搜索", 21f, TEXT_PRIMARY)
        hdrTitle.setTypeface(null, Typeface.BOLD)
        hdrTitle.isSingleLine = true
        hdrTitle.ellipsize = TextUtils.TruncateAt.END
        hdrTitle.includeFontPadding = false
        tvHeaderTitle = hdrTitle
        rightHeader.addView(hdrTitle, LinearLayout.LayoutParams(0, -2, 1f))

        val grpBtn = makeTvActionPill("全部分组 ▾", "search-group-scope", false) {
            chooseSearchGroup()
        }
        grpBtn.textSize = 14f
        grpBtn.minWidth = a.dp(74f)
        grpBtn.minimumWidth = a.dp(74f)
        grpBtn.setPadding(a.dp(11f), 0, a.dp(11f), 0)
        grpBtn.setOnKeyListener { _, keyCode, event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) return@setOnKeyListener focusActiveFilterPill()
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) return@setOnKeyListener restoreLeftFocus()
            false
        }
        val groupIdleStrokePx = max(1, a.dp(1f))
        val grpSpring = FocusMotion.bindCustomSpring(a, grpBtn, 1.04f) { p ->
            val gbg = grpBtn.background as? GradientDrawable ?: return@bindCustomSpring
            val filteredGroup = activeSearchGroup.isNotEmpty()
            val restFill = if (filteredGroup) BG_FILTER_SELECTED else BG_FILTER
            val restStroke = if (filteredGroup) BORDER_FILTER_SELECTED else Color.TRANSPARENT
            gbg.setColor(FocusMotion.lerpColor(restFill, BG_PILL_SELECTED, p))
            gbg.setStroke(groupIdleStrokePx, FocusMotion.lerpColor(restStroke, Color.TRANSPARENT, p))
            grpBtn.setTextColor(FocusMotion.lerpColor(TEXT_PRIMARY, TEXT_ON_LIGHT, p))
        }
        groupScopeSpring = grpSpring
        grpBtn.setOnFocusChangeListener { _, focused ->
            if (focused) userMovedRightPaneFocus = true
            grpSpring.setFocused(focused)
        }
        groupScopeBtn = grpBtn
        val groupLp = LinearLayout.LayoutParams(-2, a.dp(28f))
        groupLp.leftMargin = a.dp(8f)
        rightHeader.addView(grpBtn, groupLp)
        refreshGroupScopeButton(collectAvailableSearchSites())

        val hdrMeta = a.text("", 11.5f, TEXT_SECONDARY)
        hdrMeta.isSingleLine = true
        hdrMeta.includeFontPadding = false
        hdrMeta.setPadding(a.dp(11f), a.dp(4f), a.dp(11f), a.dp(4f))
        val metaPillBg = GradientDrawable()
        metaPillBg.setColor(0x18ffffff)
        metaPillBg.cornerRadius = a.dp(12f).toFloat()
        hdrMeta.background = metaPillBg
        tvHeaderMeta = hdrMeta
        val metaLp = LinearLayout.LayoutParams(-2, -2)
        metaLp.leftMargin = a.dp(10f)
        rightHeader.addView(hdrMeta, metaLp)
        right.addView(rightHeader, LinearLayout.LayoutParams(-1, -2))

        tvSearchBeam = null

        // Horizontal Source Filter Pills
        val fScroll = HorizontalScrollView(a)
        fScroll.tag = "search-source-scroll"
        fScroll.isHorizontalScrollBarEnabled = false
        fScroll.isFocusable = false
        fScroll.isFocusableInTouchMode = false
        fScroll.clipChildren = true
        fScroll.clipToPadding = true
        val sFilters = a.row()
        sFilters.gravity = Gravity.CENTER_VERTICAL
        sFilters.clipChildren = false
        sFilters.clipToPadding = false
        sFilters.setPadding(a.dp(4f), a.dp(4f), a.dp(8f), a.dp(4f))
        sourceFilters = sFilters
        fScroll.addView(sFilters)
        fScroll.visibility = View.GONE
        filterScrollView = fScroll
        val filterScrollLp = LinearLayout.LayoutParams(-1, filterBarH)
        filterScrollLp.topMargin = filterBarTop
        right.addView(fScroll, filterScrollLp)

        // Status line
        val stTv = a.text("输入关键词，搜索已启用的片源", 12f, TEXT_MUTED)
        stTv.isSingleLine = true
        stTv.ellipsize = TextUtils.TruncateAt.END
        stTv.includeFontPadding = false
        status = stTv
        val statusLp = LinearLayout.LayoutParams(-1, -2)
        statusLp.topMargin = a.dp(2f)
        statusLp.bottomMargin = a.dp(3f)
        right.addView(stTv, statusLp)

        // Title Suggestions (public mode only, honors acceptsTitleSuggestions)
        val sScroll = HorizontalScrollView(a)
        sScroll.tag = "search-title-suggestions"
        sScroll.isHorizontalScrollBarEnabled = false
        sScroll.isFocusable = false
        sScroll.isFocusableInTouchMode = false
        sScroll.clipChildren = true
        sScroll.clipToPadding = true
        val tSugs = a.row()
        tSugs.gravity = Gravity.CENTER_VERTICAL
        tSugs.clipChildren = false
        tSugs.clipToPadding = false
        tSugs.setPadding(a.dp(4f), a.dp(3f), a.dp(8f), a.dp(3f))
        titleSuggestions = tSugs
        sScroll.addView(tSugs)
        sScroll.visibility = View.GONE
        suggestionScroll = sScroll
        val sugLp = LinearLayout.LayoutParams(-1, sugBarH)
        sugLp.topMargin = a.dp(2f)
        sugLp.bottomMargin = sugBarBottom
        right.addView(sScroll, sugLp)

        // Result Body container (also referenced by IME suspension/resume slice!)
        val rBody = a.vertical()
        rBody.clipChildren = false
        rBody.clipToPadding = false
        resultBody = rBody
        right.addView(rBody, LinearLayout.LayoutParams(-1, 0, 1f))

        // 1) Recent Searches + Trending Recommendations Scroll Container (empty query state)
        val recScroll = TvScrollView(a)
        recScroll.setFocusFrameEnabled(false)
        recScroll.tag = "tv-search-discover-scroll"
        recScroll.isVerticalScrollBarEnabled = false
        recScroll.isFocusable = false
        recScroll.isFocusableInTouchMode = false
        recScroll.clipChildren = true
        recScroll.clipToPadding = false
        tvRecentScroll = recScroll
        val recContainer = a.vertical()
        recContainer.clipChildren = false
        recContainer.clipToPadding = false
        recContainer.setPadding(a.dp(2f), a.dp(6f), a.dp(4f), a.dp(10f))
        tvRecentContainer = recContainer
        recScroll.addView(recContainer, FrameLayout.LayoutParams(-1, -2))
        rBody.addView(recScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        // 2) State container (searching / empty / all-fail / per-source error)
        val stateBox = a.vertical()
        stateBox.clipChildren = false
        stateBox.clipToPadding = false
        stateBox.setPadding(a.dp(16f), a.dp(18f), a.dp(16f), a.dp(18f))
        val stateCardBg = GradientDrawable()
        stateCardBg.setColor(BG_PANEL)
        stateCardBg.cornerRadius = a.dp(14f).toFloat()
        stateBox.background = stateCardBg
        val emptyTv = a.text("", 14f, TEXT_SECONDARY)
        emptyTv.setLineSpacing(a.dp(4f).toFloat(), 1f)
        emptyResult = emptyTv
        stateBox.addView(emptyTv, LinearLayout.LayoutParams(-1, -2))

        val stateActions = a.row()
        stateActions.gravity = Gravity.CENTER_VERTICAL
        stateActions.clipChildren = false
        stateActions.clipToPadding = false
        val stateActLp = LinearLayout.LayoutParams(-1, -2)
        stateActLp.topMargin = a.dp(14f)
        stateBox.addView(stateActions, stateActLp)

        val raBtn = makeTvActionPill("重试全部来源", "search-retry-all", true) {
            submitInternal(false, activeFilter, true)
        }
        raBtn.visibility = View.GONE
        retryAllBtn = raBtn
        val raLp = LinearLayout.LayoutParams(-2, a.dp(38f))
        raLp.rightMargin = a.dp(10f)
        stateActions.addView(raBtn, raLp)

        val rsBtn = makeTvActionPill("重新搜索此源", "search-retry-source", false) {
            retrySelected()
        }
        rsBtn.visibility = View.GONE
        retrySource = rsBtn
        stateActions.addView(rsBtn, LinearLayout.LayoutParams(-2, a.dp(38f)))

        stateBox.visibility = View.GONE
        tvStateContainer = stateBox
        val stateWrapLp = LinearLayout.LayoutParams(-1, -2)
        stateWrapLp.topMargin = a.dp(8f)
        rBody.addView(stateBox, stateWrapLp)

        // 3) RecyclerView 2:3 Poster Wall (DiffUtil incremental updates, zero flash, zero focus steal)
        val rv = RecyclerView(a)
        rv.tag = "tv-search-results-wall"
        rv.setHasFixedSize(true)
        rv.setItemViewCacheSize(8)
        rv.clipToPadding = false
        rv.clipChildren = false
        rv.itemAnimator = null
        rv.overScrollMode = View.OVER_SCROLL_NEVER
        rv.setPadding(a.dp(12f), a.dp(14f), a.dp(12f), a.dp(14f))
        val lm = GridLayoutManager(a, columns)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = 1
        }
        rv.layoutManager = lm
        val adapter = TvSearchPosterAdapter(this)
        rv.adapter = adapter
        rv.visibility = View.GONE
        tvResultRecycler = rv
        tvResultLayout = lm
        tvResultAdapter = adapter
        rBody.addView(rv, LinearLayout.LayoutParams(-1, 0, 1f))

        // 4) Compact Footer Bar (Load more / pagination / cap hint)
        val footer = a.row()
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.clipChildren = false
        footer.clipToPadding = false
        footer.setPadding(a.dp(8f), a.dp(4f), a.dp(8f), a.dp(2f))
        val moreBtn = makeTvActionPill("读取来源更多结果", "search-more-results", false) {
            triggerMoreResults()
        }
        moreBtn.visibility = View.GONE
        moreResults = moreBtn
        val mrLp = LinearLayout.LayoutParams(-2, a.dp(if (fontScale > 1.15f) 32f else 36f))
        mrLp.rightMargin = a.dp(12f)
        footer.addView(moreBtn, mrLp)

        val hintTv = a.text("", 14f, TEXT_MUTED)
        hintTv.isSingleLine = true
        hintTv.ellipsize = TextUtils.TruncateAt.END
        hintTv.visibility = View.GONE
        resultHint = hintTv
        footer.addView(hintTv, LinearLayout.LayoutParams(0, -2, 1f))
        footer.visibility = View.GONE
        tvFooterRow = footer
        rBody.addView(footer, LinearLayout.LayoutParams(-1, -2))

        resultScroll = null

        if (!a.privateMode) {
            HotTitleCatalog.ensureLoadedAsync(a) {
                if (current() && !a.privateMode) {
                    val blank = keyboard == null || TvSearchMatcher.isBlankQuery(keyboard?.query())
                    if (blank && focusedTag(tvLeftSuggestions) != null) return@ensureLoadedAsync
                    suggestedQuery = null
                    updateTitleSuggestions()
                }
            }
            TvCuratedHome.loadAsync(a) { catalog ->
                if (current() &&
                    !a.privateMode &&
                    catalog != null &&
                    catalog.live &&
                    submitted.isEmpty()
                ) {
                    val rec = tvRecentContainer
                    if (rec != null &&
                        rec.visibility == View.VISIBLE &&
                        focusedTag(rec) == null
                    ) {
                        showTvHistory()
                    }
                    val kb = keyboard
                    if (kb != null &&
                        TvSearchMatcher.isBlankQuery(kb.query()) &&
                        focusedTag(tvLeftSuggestions) == null
                    ) {
                        populateTvDefaultLeftSuggestions()
                    }
                }
            }
        }
        rebuildKeys()
        updateResultHeader()
        if (reuse) {
            edited = if (TvSearchMatcher.isBlankQuery(restored)) "" else restored.trim()
            changed()
            restoringResults = true
            renderFilters()
            renderResults()
            status?.text = "已恢复上次搜索结果 · $matched 个来源有结果"
        } else {
            changed()
            showHistory()
            if (searchAgain && !TvSearchMatcher.isBlankQuery(restored)) submit()
        }
        if (restoredCandidatePage != 0) {
            candidatePage = restoredCandidatePage
            renderCandidates()
        }
        if (tvLeftCollapsed) {
            val tab = filterButtons[activeFilter] ?: filterButtons[""]
            a.tvInitialFocus = if (tab != null && tab.isShown) tab else input
        } else {
            a.tvInitialFocus = input
        }
        composeBridge.mountIfTv()
    }

    private fun createSearchEditText(tvStyle: Boolean): EditText =
        GlobalSearchInputSupport.createSearchEditText(this, tvStyle)

    fun makeTvActionPill(
        label: String,
        tag: String,
        primary: Boolean,
        action: Runnable
    ): Button = KinoSearchControlsAndImeHelper.makeTvActionPill(this, label, tag, primary, action)

    private fun addTvCommandButton(
        row: LinearLayout,
        label: String,
        tag: String,
        accent: Boolean,
        fixedW: Int,
        heightPx: Int,
        action: Runnable
    ) {
        KinoSearchControlsAndImeHelper.addTvCommandButton(
            this, row, label, tag, accent, fixedW, heightPx, action
        )
    }

    fun syncSearchInputEllipsize() {
        KinoSearchPaneController.syncSearchInputEllipsize(this)
    }

    private fun observePaneFocus(split: FrameLayout, left: ViewGroup, right: ViewGroup) {
        KinoSearchPaneController.observePaneFocus(this, split, left, right)
    }

    private fun layoutPaneProgress(progress: Float) {
        KinoSearchPaneController.layoutPaneProgress(this, progress)
    }

    private fun finishPaneMotion() {
        KinoSearchPaneController.finishPaneMotion(this)
    }

    fun expandLeftPanel(restoreFocus: Boolean) {
        KinoSearchPaneController.expandLeftPanel(this, restoreFocus)
    }

    fun focusRightPaneForSearch() {
        KinoSearchPaneController.focusRightPaneForSearch(this)
    }

    fun focusActiveFilterPill(): Boolean =
        KinoSearchPaneController.focusActiveFilterPill(this)

    fun scrollFilterPillIntoView(tab: Button?) {
        KinoSearchPaneController.scrollFilterPillIntoView(this, tab)
    }

    private fun hideCollapseReminderBubble(animate: Boolean) {
        KinoSearchPaneController.hideCollapseReminderBubble(this, animate)
    }

    fun focusRightFromLeft(): Boolean =
        KinoSearchPaneController.focusRightFromLeft(this)

    fun restoreLeftFocus(): Boolean =
        KinoSearchPaneController.restoreLeftFocus(this)

    fun contextMatches(): Boolean =
        pageContext?.matches(a.config, a.privateMode, a.engineEpoch) == true &&
            (searchMultiSourceRev == 0L || searchMultiSourceRev == a.multiSourceRevision())

    fun current(): Boolean =
        !closed &&
            !a.isFinishing &&
            !a.switchingPrivacy &&
            pageTicket == a.generation &&
            contextMatches()

    fun deferPendingPhoneticLearn() {
        if (a.ui != null && a.pendingTitles.isNotEmpty()) {
            a.ui.removeCallbacks(a.learnPendingTitles)
            a.ui.postDelayed(a.learnPendingTitles, 3000L)
        }
    }

    fun learnSearchTitlesDeferred(videos: List<Cms.Video>?) {
        if (videos.isNullOrEmpty()) return
        a.learnTitles(videos)
        deferPendingPhoneticLearn()
    }

    private fun clearSearchResultsUi() {
        results.clear()
        clearCards()
        displayed.clear()
        displayedItems.clear()
        filterButtons.clear()
        filterBgs.clear()
        filterNames.clear()
        renderedFilterLabels.clear()
        renderedFilterStates.clear()
        globalBudgetCapped = false
        cacheDirty = false
        sourceFilters?.removeAllViews()
        filterScrollView?.visibility = View.GONE
        tvResultAdapter?.clearAll()
        resultGrid = null
    }

    private fun discardContext() {
        close()
        retainedRoot = null
        retainedBody = null
        tvCollapseBubble = null
        tvLeftCollapsed = false
        searchMultiSourceRev = 0L
        contextDiscarded = true
        submitted = ""
        edited = ""
        activeFilter = ""
        keyboard = null
        imeDraft.clear()
        input?.setText("")
        composition?.text = ""
        clearSearchResultsUi()
        searchSites.clear()
        sourceScroll.clear()
        sourceLimits.clear()
        sourceScrollPos.clear()
        sourceScrollOffset.clear()
        sourceFocus.clear()
        shownLimit = if (a.isTvDevice()) TV_INITIAL_SHOWN_LIMIT else Int.MAX_VALUE
        savedResultScroll = 0
        savedRecyclerPos = 0
        savedRecyclerOffset = 0
    }

    fun cacheResults() {
        if (contextMatches() && !a.privateMode && submitted.isNotEmpty() && results.isNotEmpty()) {
            cache = Snapshot(this)
            cacheDirty = false
            lastCacheSnapshotMs = SystemClock.elapsedRealtime()
        }
    }

    fun maybeCacheResults(force: Boolean) {
        if (!contextMatches() || a.privateMode || submitted.isEmpty() || results.isEmpty()) return
        val now = SystemClock.elapsedRealtime()
        if (force ||
            (cacheDirty && (lastCacheSnapshotMs == 0L || now - lastCacheSnapshotMs >= 1500L))
        ) {
            cacheResults()
        }
    }

    fun retainedVideoCount(): Int {
        var count = 0
        for (r in results.values) {
            count += r.videos.size
        }
        return count
    }

    private fun createKeyboardMatchModeToggle(row: LinearLayout): Button =
        GlobalSearchInputSupport.createKeyboardMatchModeToggle(this, row)

    fun refreshMatchModeButtons() {
        matchModeToggleBtn?.text = if (exactMatchMode) "精确搜索" else "模糊搜索"
        matchModeToggleSpring?.refresh()
    }

    fun setExactMatchMode(exact: Boolean) {
        if (exactMatchMode == exact) {
            refreshMatchModeButtons()
            return
        }
        exactMatchMode = exact
        a.prefs?.edit()?.putBoolean(Prefs.SEARCH_EXACT_MATCH, exact)?.apply()
        refreshMatchModeButtons()
        lastAllCountKey = ""
        shownLimit = if (a.isTvDevice()) TV_INITIAL_SHOWN_LIMIT else Int.MAX_VALUE
        if (submitted.isNotEmpty() && results.isNotEmpty()) {
            recount()
            renderTvResults()
            updateFilterLabels()
            updateStatus(sourceCount)
            cacheResults()
        } else {
            updateResultHeader()
        }
    }

    fun recount() {
        finished = results.size
        failed = 0
        timedOut = 0
        busy = 0
        matched = 0
        for (result in results.values) {
            if (result.outcome == SearchCoordinator.Outcome.RESULT && result.videos.isNotEmpty()) {
                if (submitted.isEmpty()) {
                    matched++
                } else {
                    val siteRaw = TvSearchMatcher.sourceHits(listOf(result), result.site.key)
                    if (TvSearchMatcher.filterAndRankHits(siteRaw, submitted, exactMatchMode)
                            .isNotEmpty()
                    ) {
                        matched++
                    }
                }
            }
            if (result.outcome == SearchCoordinator.Outcome.FAILED) failed++
            if (result.outcome == SearchCoordinator.Outcome.TIMEOUT) timedOut++
            if (result.outcome == SearchCoordinator.Outcome.BUSY) busy++
        }
    }

    @JvmOverloads
    fun modeButton(
        row: LinearLayout,
        title: String,
        mode: PinyinKeyboardModel.Mode,
        fixedW: Int = 0
    ) {
        KinoSearchKeyboardController.modeButton(this, row, title, mode, fixedW)
    }

    fun keyButton(
        row: LinearLayout,
        label: String,
        tag: String,
        action: Runnable,
        weight: Float
    ): Button = keyButtonFixedWidth(row, label, tag, action, weight, 0, false)

    @JvmOverloads
    fun keyButtonFixedWidth(
        row: LinearLayout,
        label: String,
        tag: String,
        action: Runnable,
        weight: Float,
        fixedW: Int,
        gridKey: Boolean = false
    ): Button = KinoSearchKeyboardController.keyButtonFixedWidth(
        this, row, label, tag, action, weight, fixedW, gridKey
    )

    fun rebuildKeys() {
        KinoSearchKeyboardController.rebuildKeys(this)
    }

    fun modeLabel(mode: PinyinKeyboardModel.Mode): String =
        KinoSearchKeyboardController.modeLabel(this, mode)

    fun handleInputClick() {
        if (!current()) return
        val now = SystemClock.uptimeMillis()
        if (TvSearchInput.isDoubleClick(lastInputClickMs, now)) {
            lastInputClickMs = 0L
            pendingInputClick?.let {
                a.ui.removeCallbacks(it)
                pendingInputClick = null
            }
            openSystemIme()
            return
        }
        lastInputClickMs = now
        pendingInputClick?.let { a.ui.removeCallbacks(it) }
        val clickTask = Runnable {
            pendingInputClick = null
            val inp = input
            if (!current() || imeActive || inp == null || !inp.hasFocus()) return@Runnable
            a.root?.findViewWithTag<View>("search-key:a")?.requestFocus()
        }
        pendingInputClick = clickTask
        a.ui.postDelayed(clickTask, TvSearchInput.DOUBLE_CLICK_MS + 1L)
    }

    fun isLowRamTv(): Boolean {
        lowRamTvCached?.let { return it }
        var lowRamFlag = false
        var memClassMb = 0
        try {
            val am = a.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                lowRamFlag = am.isLowRamDevice
                memClassMb = am.memoryClass
            }
        } catch (_: Throwable) {
        }
        val result = isLowRamMemoryClass(lowRamFlag, memClassMb, Runtime.getRuntime().maxMemory())
        lowRamTvCached = result
        return result
    }

    fun openSystemIme() {
        KinoSearchControlsAndImeHelper.openSystemIme(this)
    }

    fun suspendForIme() {
        KinoSearchControlsAndImeHelper.suspendForIme(this)
    }

    fun readImeDraft() {
        val kb = keyboard ?: return
        val inp = input ?: return
        if (!imeActive || !contextMatches()) return
        val value = inp.text ?: return
        imeDraft.update(
            value.toString(),
            BaseInputConnection.getComposingSpanStart(value),
            BaseInputConnection.getComposingSpanEnd(value),
            inp.selectionEnd,
            kb
        )
    }

    fun captureImeUpdate() {
        val kb = keyboard ?: return
        if (!current() || !imeActive || syncingInput || imeConnectionDepth != 0) return
        pendingImeRead?.let {
            a.ui.removeCallbacks(it)
            pendingImeRead = null
        }
        val previous = kb.snapshot()
        readImeDraft()
        if (imeDraft.composing()) {
            suspendForIme()
        } else {
            updateAfterImeInput(!TvSearchImeState.sameKeyboard(previous, kb.snapshot()))
        }
    }

    fun finishSystemIme(commit: Boolean) {
        val kb = keyboard ?: return
        if (!imeActive) return
        readImeDraft()
        imeActive = false
        val resetCandidates = commit || imeDraft.keyboardChanged(kb)
        if (commit) imeDraft.commit(kb) else imeDraft.close(kb)
        if (imeDraft.composing()) {
            suspendForIme()
            return
        }
        changed(resetCandidates)
    }

    fun hideSystemIme() {
        val inp = input ?: return
        try {
            val imm = a.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.hideSoftInputFromWindow(inp.windowToken, 0)
        } catch (_: Exception) {
        }
    }

    fun physicalKey(key: Int, event: KeyEvent?): Boolean {
        if (!current() || event == null) return false
        if (!imeActive && imeDraft.composing()) return false
        if (imeActive && a.currentFocus === input) {
            if (key == KeyEvent.KEYCODE_SEARCH && event.action == KeyEvent.ACTION_DOWN) {
                finishSystemIme(true)
                hideSystemIme()
                submit()
                return true
            }
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val kb = keyboard ?: return false
        if (key == KeyEvent.KEYCODE_DEL) {
            kb.backspace()
            changed()
            return true
        }
        if (key == KeyEvent.KEYCODE_SPACE) {
            kb.space()
            changed()
            return true
        }
        if (key == KeyEvent.KEYCODE_SEARCH) {
            submit()
            return true
        }
        val unicode = event.unicodeChar
        if (unicode in 32..126 &&
            key != KeyEvent.KEYCODE_DPAD_CENTER &&
            key != KeyEvent.KEYCODE_ENTER
        ) {
            kb.input(unicode.toChar().toString().lowercase(Locale.ROOT))
            changed()
            return true
        }
        return false
    }

    @JvmOverloads
    fun changed(resetCandidates: Boolean = true) {
        val inp = input ?: return
        val kb = keyboard ?: return
        if (!current()) return
        val display = if (imeDraft.composing()) {
            imeDraft.text
        } else if (kb.query().isEmpty()) {
            ""
        } else {
            kb.committed() + if (kb.composition().isEmpty()) "" else "  ${kb.composition()}"
        }
        syncingInput = true
        try {
            val currentInput = inp.text
            if (display != (currentInput?.toString() ?: "")) {
                inp.setText(display)
                val actualLen = inp.text?.length ?: 0
                try {
                    inp.setSelection(safeSelectionIndex(display?.length ?: 0, actualLen))
                } catch (_: Exception) {
                }
            }
        } finally {
            syncingInput = false
        }
        syncSearchInputEllipsize()
        updateAfterImeInput(resetCandidates)
    }

    fun syncTvPinyinBarVisibility() {
        KinoSearchKeyboardController.syncTvPinyinBarVisibility(this)
    }

    @JvmOverloads
    fun updateAfterImeInput(resetCandidates: Boolean = true) {
        val kb = keyboard ?: return
        val comp = composition ?: return
        if (!current()) return
        if (imeDraft.composing()) {
            comp.text = "输入法文字未确认，双击继续输入"
            syncTvPinyinBarVisibility()
            suspendForIme()
            return
        }
        resultBody?.visibility = View.VISIBLE
        comp.text = if (kb.composition().isEmpty()) {
            if (kb.mode() == PinyinKeyboardModel.Mode.PINYIN) {
                "输入拼音选候选字 · 双击输入框调系统输入法"
            } else {
                "直接输入字母、数字或符号 · 双击调系统输入法"
            }
        } else {
            "拼音  ${kb.composition()}"
        }
        syncTvPinyinBarVisibility()
        if (resetCandidates) candidatePage = 0
        renderCandidates()
        updateTitleSuggestions()
        scheduleSearch()
    }

    fun populateTvDefaultLeftSuggestions() {
        KinoSearchKeyboardController.populateTvDefaultLeftSuggestions(this)
    }

    fun cancelSuggestions() {
        KinoSearchKeyboardController.cancelSuggestions(this)
    }

    fun updateTitleSuggestions() {
        KinoSearchKeyboardController.updateTitleSuggestions(this)
    }

    fun acceptsTitleSuggestions(ticket: Int, query: String): Boolean =
        current() &&
            ticket == suggestionSerial &&
            !a.privateMode &&
            !imeDraft.composing() &&
            keyboard != null &&
            query == keyboard?.query()?.trim()

    fun renderCandidates() {
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = true)
            return
        }
        KinoSearchKeyboardController.renderCandidates(this)
    }

    fun effectiveSearchTerm(): String {
        val kb = keyboard ?: return ""
        if (kb.composition().isEmpty()) return kb.query().trim()
        if (predictedTitle.isNotEmpty() && kb.query().trim() == predictedFor) {
            return predictedTitle
        }
        val choices = kb.candidates()
        if (choices.isNotEmpty()) return kb.committed() + choices[0].text
        return kb.committed().trim()
    }

    fun scheduleSearch() {
        if (!current() || keyboard == null || imeDraft.composing()) return
        val rawQuery = effectiveSearchTerm()
        val query = if (TvSearchMatcher.isBlankQuery(rawQuery)) "" else rawQuery.trim()
        if (query == edited) return
        edited = query
        pendingSearch?.let { a.ui.removeCallbacks(it) }
        pendingSearch = null
        ++searchSerial
        restoringResults = false
        pendingPaginationFocus = false
        cancelWork()
        if (query != submitted) {
            cache = null
            searchSites.clear()
            sourceScroll.clear()
            sourceFocus.clear()
            sourceLimits.clear()
            sourceScrollPos.clear()
            sourceScrollOffset.clear()
            clearSearchResultsUi()
        }
        if (query.isEmpty()) {
            submitted = ""
            clearSearchResultsUi()
            updateResultHeader()
            status?.text = "输入关键词，搜索已启用的片源"
            showHistory()
            if (tvLeftCollapsed) expandLeftPanel(true)
            return
        }
        updateResultHeader()
        status?.text = "正在联想搜索 · $query"
        tvHeaderTitle?.text = "正在搜索「$query」"
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = true)
            return
        }
        val searchTask = Runnable {
            pendingSearch = null
            if (current() && keyboard != null) {
                val cur = effectiveSearchTerm()
                val trimmedCur = if (TvSearchMatcher.isBlankQuery(cur)) "" else cur.trim()
                if (query == trimmedCur) submit(false)
            }
        }
        pendingSearch = searchTask
        a.ui.postDelayed(searchTask, if (a.isTvDevice()) 380L else 650L)
    }

    @JvmOverloads
    fun submit(remember: Boolean = true) {
        submitInternal(remember, "", false)
    }

    fun noSearchSourcesMessage(): String =
        if (excludedBySourceCheck > 0) {
            "本组的 $excludedBySourceCheck 个源均已跳过，可在「设置 → 片源与直播 → 搜索源核验」恢复。"
        } else {
            "没有可搜索来源，请先导入配置并启用来源扩展。"
        }

    fun collectAvailableSearchSites(): List<Cms.Site> =
        KinoSearchGroupAndHistory.collectAvailableSearchSites(a)

    fun refreshGroupScopeButton(allAvailable: List<Cms.Site>) {
        KinoSearchGroupAndHistory.refreshGroupScopeButton(this, allAvailable)
    }

    private fun chooseSearchGroup() {
        KinoSearchGroupAndHistory.chooseSearchGroup(this)
    }

    fun submitInternal(remember: Boolean, preserveFilter: String, focusFirstOnResult: Boolean) {
        KinoSearchSubmitAndCoordinator.submitInternal(
            this, remember, preserveFilter, focusFirstOnResult
        )
    }

    fun startSources(sources: List<Cms.Site>, query: String, serial: Int) {
        KinoSearchSubmitAndCoordinator.startSources(this, sources, query, serial)
    }

    @Throws(Exception::class)
    fun searchSource(site: Cms.Site, query: String): List<Cms.Video> =
        SearchVariants.runVideos(
            query,
            listOf(query),
            TvSearchMatcher.SOURCE_VIDEOS
        ) { term -> Cms.listing(a.engine(site).search(term, 1)).videos }

    @Throws(Exception::class)
    internal fun firstPage(
        context: TvSearchContext?,
        site: Cms.Site,
        query: String,
        batches: TvSearchBudget.BatchHandoff,
        maxRetained: Int
    ): List<Cms.Video> {
        val pages = TvSearchPages.firstVideos(
            query,
            listOf(query),
            TvSearchMatcher.SOURCE_VIDEOS,
            { term, page -> fetchSearchPage(context, site, term, page) },
            maxRetained,
            0
        )
        if (!batches.put(site.key, pages)) {
            return emptyList()
        }
        return pages.videos
    }

    @Throws(Exception::class)
    fun fetchSearchPage(
        context: TvSearchContext?,
        site: Cms.Site,
        term: String,
        page: Int
    ): Cms.Listing = TvNativeCheckClient.fetchPage(a, context, site, term, page)

    fun nextPageSource(): SourceResult? = nextPageSource(collectCurrentRankedHits().size)

    fun nextPageSource(availableCount: Int): SourceResult? {
        val globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv())
        return selectNextPageSource(
            results,
            activeFilter,
            displayed.size,
            retainedVideoCount(),
            availableCount,
            shownLimit,
            globalCap
        )
    }

    fun isCurrentAllTabBudgetExhausted(availableCount: Int): Boolean {
        val globalCap = TvSearchBudget.globalCap(a.isTvDevice(), isLowRamTv())
        return isAllTabBudgetExhausted(
            activeFilter,
            displayed.size,
            retainedVideoCount(),
            availableCount,
            shownLimit,
            globalCap
        )
    }

    fun protectedBudgetItems(): List<TvSearchBudget.ProtectedItem> =
        KinoSearchLifecycleAndBudget.protectedBudgetItems(this)

    fun currentPaginationAnchorKey(): String =
        KinoSearchLifecycleAndBudget.currentPaginationAnchorKey(this)

    fun triggerMoreResults() {
        KinoSearchPaginationController.triggerMoreResults(this)
    }

    fun loadNextPage() {
        KinoSearchPaginationController.loadNextPage(this)
    }

    fun retrySelected() {
        KinoSearchPaginationController.retrySelected(this)
    }

    fun allSourcesFailed(): Boolean =
        KinoSearchLifecycleAndBudget.allSourcesFailed(this)

    fun updateResultHeader() {
        KinoSearchLifecycleAndBudget.updateResultHeader(this)
    }

    fun updateStatus(total: Int) {
        KinoSearchLifecycleAndBudget.updateStatus(this, total)
    }

    fun cancelWork() {
        KinoSearchLifecycleAndBudget.cancelWork(this)
    }

    fun clearCards() {
        KinoSearchLifecycleAndBudget.clearCards(this)
    }

    fun pruneEvictedCards() {
        KinoSearchLifecycleAndBudget.pruneEvictedCards(this)
    }

    @JvmOverloads
    fun scheduleRender(immediate: Boolean = false) {
        KinoSearchLifecycleAndBudget.scheduleRender(this, immediate)
    }

    fun renderFilters() {
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = false)
            return
        }
        KinoSearchResultsController.renderFilters(this)
    }

    fun addFilter(label: String, key: String) {
        KinoSearchResultsController.addFilter(this, label, key)
    }

    fun rememberSourcePosition() {
        KinoSearchResultsController.rememberSourcePosition(this)
    }

    fun selectFilter(key: String) {
        KinoSearchResultsController.selectFilter(this, key)
    }

    fun focusSelectedResultsInternal(): Boolean =
        KinoSearchResultsController.focusSelectedResultsInternal(this)

    fun focusCardAt(position: Int) {
        KinoSearchResultsController.focusCardAt(this, position)
    }

    fun collectCurrentRankedHits(): List<TvSearchMatcher.Hit> =
        KinoSearchResultsController.collectCurrentRankedHits(this)

    fun styleFilter(b: Button, key: String, focused: Boolean) {
        KinoSearchResultsController.styleFilter(this, b, key, focused)
    }

    fun hasVerification(): Boolean =
        KinoSearchResultsController.hasVerification(this)

    fun updateFilterLabels() {
        KinoSearchResultsController.updateFilterLabels(this)
    }

    fun resetGrid() {}

    fun renderResults() {
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = false)
            return
        }
        KinoSearchResultsController.renderTvResults(this)
    }

    fun renderTvResults() {
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = false)
            return
        }
        KinoSearchResultsController.renderTvResults(this)
    }

    fun formatCardMeta(video: Cms.Video, site: Cms.Site): String =
        KinoSearchResultsController.formatCardMeta(video, site)

    fun formatNetdiskSpecLine(video: Cms.Video): String =
        KinoSearchResultsController.formatNetdiskSpecLine(video)

    fun makeCard(site: Cms.Site, video: Cms.Video): LinearLayout =
        KinoSearchResultsController.makeCard(this, site, video)

    fun focusedTag(group: ViewGroup?): String? =
        KinoSearchResultsController.focusedTag(this, group)

    fun clean(title: String?): String =
        KinoSearchResultsController.clean(title)

    @Throws(Exception::class)
    fun ensureQrServer(forceRefresh: Boolean): String =
        TvSearchDiscoverySupport.ensureQrServer(this, forceRefresh)

    @Throws(Exception::class)
    fun createQrBitmap(content: String, sizePx: Int): Bitmap =
        TvSearchDiscoverySupport.createQrBitmap(this, content, sizePx)

    fun showQrDialog(forceRefresh: Boolean) {
        TvSearchDiscoverySupport.showQrDialog(this, forceRefresh)
    }

    fun closeQrServer() {
        TvSearchDiscoverySupport.closeQrServer(this)
    }

    fun showHistory() {
        if (composeBridge.isMounted()) {
            composeBridge.requestSync(immediate = true)
            return
        }
        TvSearchDiscoverySupport.showTvHistory(this)
    }

    private fun showTvHistory() {
        TvSearchDiscoverySupport.showTvHistory(this)
    }

    fun collectTvHotRecommendations(): List<Cms.Video> =
        TvSearchDiscoverySupport.collectTvHotRecommendations(this)

    fun history(): List<String> =
        KinoSearchGroupAndHistory.loadHistory(a, current())

    fun saveHistory(query: String) {
        KinoSearchGroupAndHistory.saveHistory(a, current(), query)
    }

    private fun buildTvSearchGlyph(): View {
        val glyph = KinoTvSearchGlyphView(a) {
            FocusMotion.lerpColor(TEXT_MUTED, TEXT_PRIMARY, tvSearchGlyphFocusProgress)
        }
        glyph.isFocusable = false
        glyph.isClickable = false
        return glyph
    }

    private fun buildTvQrIconButton(): View =
        KinoSearchGroupAndHistory.buildTvQrIconButton(this)

    private fun suspendCommon() {
        if (splitMotion != null) finishPaneMotion()
        hideCollapseReminderBubble(false)
        cancelSuggestions()
        val kb = keyboard
        if (imeActive && kb != null && contextMatches()) {
            readImeDraft()
            imeDraft.close(kb)
        }
        imeActive = false
        pendingImeRead?.let {
            a.ui.removeCallbacks(it)
            pendingImeRead = null
        }
        closed = true
        qrDialog?.let { if (it.isShowing) it.dismiss() }
        qrDialog = null
        TvQrInputHelper.dismissActive()
        closeQrServer()
        rememberSourcePosition()
        resultScroll?.let { savedResultScroll = it.scrollY }
        pendingInputClick?.let {
            a.ui.removeCallbacks(it)
            pendingInputClick = null
        }
        hideSystemIme()
        pendingSearch?.let {
            a.ui.removeCallbacks(it)
            pendingSearch = null
        }
    }

    /**
     * Suspends background search/QR activity when pushing a child Detail screen above Search on TV
     * while keeping `retainedRoot` attached in `tvStage` for fast BACK resume.
     */
    fun pauseForChildPage() {
        suspendCommon()
        val hadPendingRender = pendingRender != null
        searchSerial++
        cancelWork()
        val unrendered = hasUnrenderedResults()
        resumeSyncNeeded = hadPendingRender || unrendered
        resumeResultsSyncNeeded = hadPendingRender || unrendered
        if (matched == 0 && busy > 0) {
            cache = null
            return
        }
        cacheResults()
    }

    override fun close() {
        suspendCommon()
        tvCollapseBubble = null
        retainedRoot = null
        retainedBody = null
        resumeSyncNeeded = false
        resumeResultsSyncNeeded = false
        clearCards()
        searchSerial++
        cancelWork()
        if (contextMatches() &&
            submitted.isNotEmpty() &&
            resultConfig === a.config &&
            resultPrivateMode == a.privateMode
        ) {
            for (site in searchSites) {
                if (!results.containsKey(site.key)) {
                    results[site.key] = SourceResult(site, emptyList(), SearchCoordinator.Outcome.BUSY)
                    finished++
                    busy++
                }
            }
        }
        cacheResults()
    }

    companion object {
        // Apple TV dark static palette (zero runtime blur, sculpted glass hairlines for 3m viewing)
        @JvmField val BG_PAGE: Int = TvDesignTokens.BG_CANVAS
        private const val BG_PANEL: Int = TvDesignTokens.SURFACE_GLASS_LOW
        @JvmField val BG_FIELD: Int = TvDesignTokens.BG_ELEVATED
        @JvmField val BG_FIELD_FOCUS: Int = TvDesignTokens.SURFACE_GLASS_MID
        private const val BG_PILL_SELECTED: Int = TvDesignTokens.FOCUS_FILL_PEARL
        @JvmField val BG_KEY: Int = TvDesignTokens.SURFACE_GLASS_LOW
        @JvmField val BG_KEY_SELECTED: Int = TvDesignTokens.SELECTED_UNFOCUSED
        @JvmField val BG_FILTER: Int = TvDesignTokens.SURFACE_GLASS_LOW
        @JvmField val BG_FILTER_SELECTED: Int = TvDesignTokens.SELECTED_UNFOCUSED
        @JvmField val BORDER_FILTER_SELECTED: Int = TvDesignTokens.SELECTED_UNFOCUSED_STROKE
        @JvmField val BG_HOT_CARD: Int = TvDesignTokens.BG_ELEVATED
        @JvmField val TEXT_PRIMARY: Int = TvDesignTokens.TEXT_PRIMARY
        @JvmField val TEXT_SECONDARY: Int = TvDesignTokens.TEXT_SECONDARY
        @JvmField val TEXT_MUTED: Int = 0xFF8E96A4.toInt()
        @JvmField val TEXT_ON_LIGHT: Int = TvDesignTokens.TEXT_ON_FOCUS

        const val TV_INITIAL_SHOWN_LIMIT: Int = 24

        internal var cache: Snapshot? = null

        @JvmStatic
        fun computeTvSearchColumns(rightWidthDp: Float, fontScale: Float): Int =
            KinoTvLeftKeyboardMetrics.computeTvSearchColumns(rightWidthDp, fontScale)

        @JvmStatic
        fun computeKinoTvLeftKeyboardMetrics(
            windowWidthDp: Float,
            windowHeightDp: Float,
            fontScale: Float,
            splitHeightDp: Int
        ): KinoTvLeftKeyboardMetrics = KinoTvLeftKeyboardMetrics.compute(
            windowWidthDp, windowHeightDp, fontScale, splitHeightDp
        )

        @JvmStatic
        fun prewarmDictionaryAsync(a: MainActivity) {
            KinoSearchKeyboardController.prewarmDictionaryAsync(a)
        }

        @JvmStatic
        fun pendingSources(
            sites: List<Cms.Site>,
            completed: Map<String, SourceResult>
        ): List<Cms.Site> {
            val pending = ArrayList<Cms.Site>()
            for (site in sites) {
                if (!completed.containsKey(site.key)) pending.add(site)
            }
            return pending
        }

        @JvmStatic
        fun shouldAutoCollapseLeftPanelOnSubmit(
            tvDevice: Boolean,
            remember: Boolean,
            focusFirstOnResult: Boolean,
            hasQuery: Boolean
        ): Boolean = KinoUiLayoutPolicy.shouldAutoCollapseLeftPanelOnSubmit(
            tvDevice, remember, focusFirstOnResult, hasQuery
        )

        @JvmStatic
        fun shouldAutoCollapseOnFocusLeaveKeyboard(
            tvDevice: Boolean,
            alreadyCollapsed: Boolean,
            oldInLeftPanel: Boolean,
            newInRightPanel: Boolean
        ): Boolean = KinoUiLayoutPolicy.shouldAutoCollapseOnFocusLeaveKeyboard(
            tvDevice, alreadyCollapsed, oldInLeftPanel, newInRightPanel
        )

        @JvmStatic
        fun shouldAutoExpandOnLeftBoundary(
            tvDevice: Boolean,
            leftCollapsed: Boolean,
            atLeftBoundary: Boolean
        ): Boolean = KinoUiLayoutPolicy.shouldAutoExpandOnLeftBoundary(
            tvDevice, leftCollapsed, atLeftBoundary
        )

        @JvmStatic
        fun shouldFocusRightFromLeftPanelBoundary(
            tvDevice: Boolean,
            leftCollapsed: Boolean,
            imeEditingInput: Boolean,
            hasSameRowRightSiblingInLeftPanel: Boolean
        ): Boolean = KinoUiLayoutPolicy.shouldFocusRightFromLeftPanelBoundary(
            tvDevice, leftCollapsed, imeEditingInput, hasSameRowRightSiblingInLeftPanel
        )

        @JvmStatic
        fun rectanglesShareRow(aTop: Int, aBottom: Int, bTop: Int, bBottom: Int): Boolean =
            KinoUiLayoutPolicy.rectanglesShareRow(aTop, aBottom, bTop, bBottom)

        private fun isSameRowRightNeighbor(
            container: ViewGroup,
            focused: View?,
            cand: View?
        ): Boolean = KinoSearchPaneController.isSameRowRightNeighbor(container, focused, cand)

        private fun isSameRowLeftNeighbor(
            container: ViewGroup,
            focused: View?,
            cand: View?
        ): Boolean = KinoSearchPaneController.isSameRowLeftNeighbor(container, focused, cand)

        @JvmStatic
        fun isFocusInside(group: ViewGroup?, focus: View?): Boolean =
            KinoSearchPaneController.isFocusInside(group, focus)

        @JvmStatic
        fun findFirstDiscoverCard(root: View?): View? =
            KinoSearchPaneController.findFirstDiscoverCard(root)

        @JvmStatic
        fun findFirstFocusable(root: View?): View? =
            KinoSearchPaneController.findFirstFocusable(root)

        @JvmStatic
        fun trimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
            ) {
                cache = null
            }
        }

        @JvmStatic
        fun invalidateContext(activity: MainActivity) {
            TvSearchContext.revokeAll()
            cache = null
            activity.ui.removeCallbacks(activity.learnPendingTitles)
            activity.pendingTitles.clear()
            activity.searchScreen?.discardContext()
        }

        @JvmStatic
        fun safeSelectionIndex(requested: Int, textLength: Int): Int =
            KinoUiLayoutPolicy.safeSelectionIndex(requested, textLength)

        @JvmStatic
        fun computeEffectiveSearchThreads(
            requestedThreads: Int,
            tvDevice: Boolean,
            lowRamTv: Boolean
        ): Int = KinoUiLayoutPolicy.computeEffectiveSearchThreads(
            requestedThreads, tvDevice, lowRamTv
        )

        @JvmStatic
        fun isLowRamMemoryClass(
            lowRamFlag: Boolean,
            memoryClassMb: Int,
            maxHeapBytes: Long
        ): Boolean = KinoUiLayoutPolicy.isLowRamMemoryClass(lowRamFlag, memoryClassMb, maxHeapBytes)

        @JvmStatic
        fun collectSearchableGroups(sites: List<Cms.Site>): List<String> =
            KinoUiLayoutPolicy.collectSearchableGroups(sites)

        @JvmStatic
        fun filterSitesByGroup(sites: List<Cms.Site>, group: String): List<Cms.Site> =
            KinoUiLayoutPolicy.filterSitesByGroup(sites, group)

        @JvmStatic
        fun isAllTabBudgetExhausted(
            activeFilter: String?,
            displayedCount: Int,
            retainedCount: Int,
            availableCount: Int,
            shownLimit: Int,
            globalCap: Int
        ): Boolean {
            if (!activeFilter.isNullOrEmpty()) return false
            if (globalCap <= 0) return false
            if (displayedCount >= globalCap) return true
            return retainedCount >= globalCap && availableCount <= shownLimit
        }

        @JvmStatic
        fun selectNextPageSource(
            results: Map<String, SourceResult>,
            activeFilter: String?,
            displayedCount: Int,
            retainedCount: Int,
            availableCount: Int,
            shownLimit: Int,
            globalCap: Int
        ): SourceResult? = KinoSearchLifecycleAndBudget.selectNextPageSource(
            results,
            activeFilter,
            displayedCount,
            retainedCount,
            availableCount,
            shownLimit,
            globalCap
        )

        @JvmStatic
        fun resolvePaginationFocusIndex(
            visible: List<TvSearchMatcher.Hit>,
            prevKeys: Set<String>,
            targetIndex: Int,
            anchorKey: String?
        ): Int = KinoSearchLifecycleAndBudget.resolvePaginationFocusIndex(
            visible, prevKeys, targetIndex, anchorKey
        )

        @JvmStatic
        fun shouldApplyPaginationViewUpdate(
            requestedFilter: String?,
            currentFilter: String?,
            requestedFilterSerial: Int,
            currentFilterSerial: Int
        ): Boolean = KinoSearchPaginationController.shouldApplyPaginationViewUpdate(
            requestedFilter, currentFilter, requestedFilterSerial, currentFilterSerial
        )
    }
}
