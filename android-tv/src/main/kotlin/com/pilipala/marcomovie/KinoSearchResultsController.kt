// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.SystemClock
import android.text.Layout
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import java.util.Collections
import java.util.Locale

/**
 * Modular Kotlin controller for GlobalSearchScreen right-pane source filter pills,
 * ranked hit projection, TV poster wall rendering, pagination focus preservation,
 * empty/error state binding, and search poster card metadata/views.
 * Extracted from GlobalSearchScreen.java in Phase L2.
 */
private val REMARKS_DATE_TIME_REGEX = Regex("^(\\d{4}-\\d{2}-\\d{2})\\s+\\d{2}:\\d{2}(?::\\d{2})?$")
private val EMOJI_STRIP_REGEX = Regex("[\\p{So}\\p{Cs}]")

object KinoSearchResultsController {

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())

    @JvmStatic
    fun renderFilters(s: GlobalSearchScreen) {
        val sourceFilters = s.sourceFilters ?: return
        val a = s.a
        if (!s.filterButtons.containsKey("")) {
            addFilter(s, "全部", "")
        }
        if (s.filterButtons.size == 1) {
            s.visibleSourceLimit = 25
        }
        var addedNow = 0
        val maxPerPass = if (a.isTvDevice()) 16 else Int.MAX_VALUE
        var moreFiltersPending = false
        if (s.activeFilter.isNotEmpty() && !s.filterButtons.containsKey(s.activeFilter)) {
            for (site in s.searchSites) {
                if (s.activeFilter == site.key) {
                    addFilter(s, clean(site.name), site.key)
                    break
                }
            }
        }
        for (source in s.results.values) {
            if (source.videos == null || source.videos.isEmpty()) continue
            if (!s.filterButtons.containsKey(source.site.key)) {
                if (addedNow >= maxPerPass || (a.isTvDevice() && s.filterButtons.size >= s.visibleSourceLimit)) {
                    moreFiltersPending = true
                    break
                }
                addFilter(s, clean(source.site.name), source.site.key)
                addedNow++
            }
        }
        updateFilterLabels(s)
        val atLimit = a.isTvDevice() && moreFiltersPending && s.filterButtons.size >= s.visibleSourceLimit
        if (atLimit) {
            val existingMore = s.moreSourcesButton
            if (existingMore == null || existingMore.parent !== sourceFilters) {
                val btn = a.button("更多来源", "search-filter-more") {
                    val firstNew = s.filterButtons.size
                    s.visibleSourceLimit += 24
                    renderFilters(s)
                    if (sourceFilters.childCount > firstNew) {
                        sourceFilters.getChildAt(firstNew).requestFocus()
                    }
                }
                s.moreSourcesButton = btn
                sourceFilters.addView(btn, LinearLayout.LayoutParams(-2, -1))
            }
        } else {
            val existingMore = s.moreSourcesButton
            if (existingMore != null && existingMore.parent === sourceFilters) {
                sourceFilters.removeView(existingMore)
                s.moreSourcesButton = null
            }
        }
        if (moreFiltersPending && !atLimit && s.pendingRender == null) {
            val serial = s.searchSerial
            val task = Runnable {
                s.pendingRender = null
                if (s.current() && serial == s.searchSerial) {
                    renderFilters(s)
                    renderTvResults(s)
                }
            }
            s.pendingRender = task
            a.ui.post(task)
        }
    }

    @JvmStatic
    fun addFilter(s: GlobalSearchScreen, label: String, key: String) {
        val a = s.a
        val sourceFilters = s.sourceFilters ?: return
        val b: Button
        if (a.isTvDevice()) {
            b = Button(a)
            b.text = label
            b.tag = "search-filter:$key"
            b.isAllCaps = false
            b.includeFontPadding = false
            b.stateListAnimator = null
            b.outlineProvider = null
            if (Build.VERSION.SDK_INT >= 23) {
                b.breakStrategy = Layout.BREAK_STRATEGY_SIMPLE
                b.hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            }
            val pillBg = GradientDrawable()
            pillBg.cornerRadius = dp(a, 16).toFloat()
            pillBg.setColor(GlobalSearchScreen.BG_FILTER)
            b.background = pillBg
            s.filterBgs[key] = pillBg
            val idleStrokePx = kotlin.math.max(1, dp(a, 1))
            val filterSpring = FocusMotion.bindCustomSpring(a, b, 1.04f) { p ->
                val selected = key == s.activeFilter
                val baseFill = if (selected) GlobalSearchScreen.BG_FILTER_SELECTED else GlobalSearchScreen.BG_FILTER
                val baseStroke = if (selected) GlobalSearchScreen.BORDER_FILTER_SELECTED else Color.TRANSPARENT
                val baseText = if (selected) GlobalSearchScreen.TEXT_PRIMARY else GlobalSearchScreen.TEXT_SECONDARY
                pillBg.setColor(FocusMotion.lerpColor(baseFill, TvV17Theme.FOCUS, p))
                pillBg.setStroke(
                    if (selected) idleStrokePx else 0,
                    FocusMotion.lerpColor(baseStroke, Color.TRANSPARENT, p),
                )
                b.setTextColor(FocusMotion.lerpColor(baseText, GlobalSearchScreen.TEXT_ON_LIGHT, p))
            }
            s.filterSprings[key] = filterSpring
            UiCompat.setDefaultFocusHighlightEnabled(b, false)
            b.isFocusable = true
            b.isFocusableInTouchMode = true
            b.setOnClickListener {
                if (!s.current()) return@setOnClickListener
                if (key != s.activeFilter) {
                    selectFilter(s, key)
                } else {
                    focusSelectedResultsInternal(s)
                }
            }
        } else {
            b = a.button(label, "search-filter:$key") { selectFilter(s, key) }
        }
        b.textSize = if (a.isTvDevice()) 14f else 12f
        b.minWidth = dp(a, 58)
        b.minimumWidth = dp(a, 58)
        b.minHeight = 0
        b.minimumHeight = 0
        b.setPadding(dp(a, 14), 0, dp(a, 14), 0)
        b.setSingleLine(true)
        b.ellipsize = null
        b.gravity = Gravity.CENTER
        b.contentDescription = label
        b.setOnFocusChangeListener { _, focus ->
            if (focus && !s.suppressFilterFocusTrack) {
                s.userMovedRightPaneFocus = true
            }
            if (focus && a.isTvDevice()) {
                s.scrollFilterPillIntoView(b)
            }
            styleFilter(s, b, key, focus)
        }
        if (a.isTvDevice()) {
            b.setOnKeyListener { v, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    keyCode == KeyEvent.KEYCODE_DPAD_UP
                ) {
                    s.userMovedRightPaneFocus = true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                    if (s.groupScopeBtn != null && s.groupScopeBtn!!.visibility == View.VISIBLE) {
                        s.groupScopeBtn!!.requestFocus()
                    }
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                    if (s.suggestionScroll != null &&
                        s.suggestionScroll!!.visibility == View.VISIBLE &&
                        s.titleSuggestions != null
                    ) {
                        val firstSug = GlobalSearchScreen.findFirstFocusable(s.titleSuggestions)
                        if (firstSug != null) {
                            firstSug.requestFocus()
                            return@setOnKeyListener true
                        }
                    }
                    focusSelectedResultsInternal(s)
                    return@setOnKeyListener true
                }
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                    (key.isEmpty() || sourceFilters.indexOfChild(v) == 0)
                ) {
                    return@setOnKeyListener s.restoreLeftFocus()
                }
                false
            }
        }
        val size = LinearLayout.LayoutParams(-2, dp(a, if (a.isTvDevice()) 36 else 32))
        size.setMargins(dp(a, 2), 0, dp(a, 7), 0)
        val moreBtn = s.moreSourcesButton
        val beforeMore = if (moreBtn == null) -1 else sourceFilters.indexOfChild(moreBtn)
        sourceFilters.addView(b, beforeMore, size)
        s.filterButtons[key] = b
        s.filterNames[key] = label
        styleFilter(s, b, key, false)
    }

    @JvmStatic
    fun rememberSourcePosition(s: GlobalSearchScreen) {
        s.sourceLimits[s.activeFilter] = s.shownLimit
        val recycler = s.tvResultRecycler
        val layout = s.tvResultLayout
        if (recycler != null && layout != null) {
            val firstPos = layout.findFirstVisibleItemPosition()
            if (firstPos >= 0) {
                val child = layout.findViewByPosition(firstPos)
                val topOff = if (child == null) 0 else child.top - recycler.paddingTop
                s.sourceScrollPos[s.activeFilter] = firstPos
                s.sourceScrollOffset[s.activeFilter] = topOff
                s.savedRecyclerPos = firstPos
                s.savedRecyclerOffset = topOff
            }
            val tag = focusedTag(s, recycler)
            if (tag != null) s.sourceFocus[s.activeFilter] = tag
            return
        }
        val scroll = s.resultScroll ?: return
        s.sourceScroll[s.activeFilter] = scroll.scrollY
        val tag = focusedTag(s, s.resultGrid)
        if (tag != null) s.sourceFocus[s.activeFilter] = tag
    }

    @JvmStatic
    fun selectFilter(s: GlobalSearchScreen, key: String) {
        if (!s.current() || key == s.activeFilter) return
        rememberSourcePosition(s)
        s.focusNewResults = false
        s.pendingPaginationFocus = false
        s.deferredRerankPending = false
        s.displayed.clear()
        s.displayedItems.clear()
        s.filterSwitchSerial++
        s.activeFilter = key
        s.shownLimit = s.sourceLimits[key] ?: 24
        updateFilterLabels(s)
        s.updateResultHeader()
        renderTvResults(s)
        if (key.isNotEmpty()) {
            val selected = s.results[key]
            if (selected != null &&
                selected.videos.isEmpty() &&
                selected.pages != null &&
                selected.pages.hasMore()
            ) {
                s.loadNextPage()
            }
        }
        val recycler = s.tvResultRecycler
        val layout = s.tvResultLayout
        if (recycler != null && layout != null) {
            val pos = s.sourceScrollPos[key] ?: 0
            val off = s.sourceScrollOffset[key] ?: 0
            val serial = s.searchSerial
            recycler.post {
                val adapter = s.tvResultAdapter
                if (s.current() &&
                    serial == s.searchSerial &&
                    key == s.activeFilter &&
                    adapter != null &&
                    pos < adapter.itemCount
                ) {
                    layout.scrollToPositionWithOffset(pos, off)
                }
            }
        } else if (s.resultScroll != null) {
            val scrollY = s.sourceScroll[key] ?: 0
            val serial = s.searchSerial
            s.resultScroll!!.post {
                if (s.current() && serial == s.searchSerial && key == s.activeFilter) {
                    s.resultScroll!!.scrollTo(0, scrollY)
                }
            }
        }
    }

    @JvmStatic
    fun focusSelectedResultsInternal(s: GlobalSearchScreen): Boolean {
        if (!s.current()) return false
        val tag = s.sourceFocus[s.activeFilter]
        val recycler = s.tvResultRecycler
        if (recycler != null && recycler.visibility == View.VISIBLE) {
            if (!tag.isNullOrEmpty()) {
                val target = recycler.findViewWithTag<View>(tag)
                if (target != null && target.isShown && target.requestFocus()) return true
                val idx = s.tvResultAdapter?.indexOfTag(tag) ?: -1
                if (idx >= 0) {
                    focusCardAt(s, idx)
                    return true
                }
            }
            if ((s.tvResultAdapter?.itemCount ?: 0) > 0) {
                focusCardAt(s, 0)
                return true
            }
        } else {
            var target: View? = if (tag == null) null else s.a.root!!.findViewWithTag(tag)
            if (target == null && s.displayed.isNotEmpty()) {
                target = s.posterCards[s.displayed.iterator().next()]
            }
            if (target != null && target.isShown && target.requestFocus()) return true
        }
        if (s.retryAllBtn != null && s.retryAllBtn!!.isShown && s.retryAllBtn!!.requestFocus()) return true
        if (s.retrySource != null && s.retrySource!!.isShown && s.retrySource!!.requestFocus()) return true
        return s.moreResults != null && s.moreResults!!.isShown && s.moreResults!!.requestFocus()
    }

    @JvmStatic
    fun focusCardAt(s: GlobalSearchScreen, position: Int) {
        val recycler = s.tvResultRecycler ?: return
        val layout = s.tvResultLayout ?: return
        val adapter = s.tvResultAdapter ?: return
        if (position < 0 || position >= adapter.itemCount) return
        val vh = recycler.findViewHolderForAdapterPosition(position)
        if (vh != null && vh.itemView.isShown) {
            vh.itemView.requestFocus()
            return
        }
        layout.scrollToPositionWithOffset(position, dp(s.a, 8))
        val serial = s.searchSerial
        recycler.post {
            if (!s.current() || serial != s.searchSerial) return@post
            val bound = recycler.findViewHolderForAdapterPosition(position)
            if (bound != null) {
                bound.itemView.requestFocus()
            } else {
                recycler.post {
                    if (!s.current() || serial != s.searchSerial) return@post
                    val retryBound = recycler.findViewHolderForAdapterPosition(position)
                    retryBound?.itemView?.requestFocus()
                }
            }
        }
    }

    @JvmStatic
    fun styleFilter(s: GlobalSearchScreen, b: Button, key: String, focused: Boolean) {
        val selected = key == s.activeFilter
        val stateBits = (if (selected) 1 else 0) or (if (focused) 2 else 0)
        val prevState = s.renderedFilterStates[key]
        if (prevState != null && prevState == stateBits) return
        s.renderedFilterStates[key] = stateBits
        b.isSelected = selected
        b.setTypeface(null, if (selected || focused) Typeface.BOLD else Typeface.NORMAL)
        val a = s.a
        if (a.isTvDevice()) {
            val sh = s.filterSprings[key]
            if (sh != null) {
                if (sh.focused != focused) sh.setFocused(focused) else sh.refresh()
                return
            }
            val bg = s.filterBgs[key]
            if (bg != null) {
                when {
                    focused -> {
                        bg.setColor(TvV17Theme.FOCUS)
                        bg.setStroke(0, Color.TRANSPARENT)
                    }
                    selected -> {
                        bg.setColor(GlobalSearchScreen.BG_FILTER_SELECTED)
                        bg.setStroke(kotlin.math.max(1, a.dp(1.2f)), GlobalSearchScreen.BORDER_FILTER_SELECTED)
                    }
                    else -> {
                        bg.setColor(GlobalSearchScreen.BG_FILTER)
                        bg.setStroke(0, Color.TRANSPARENT)
                    }
                }
            }
            b.setTextColor(
                when {
                    focused -> GlobalSearchScreen.TEXT_ON_LIGHT
                    selected -> GlobalSearchScreen.TEXT_PRIMARY
                    else -> GlobalSearchScreen.TEXT_SECONDARY
                },
            )
        }
    }

    @JvmStatic
    fun hasVerification(s: GlobalSearchScreen): Boolean {
        for (result in s.results.values) {
            if (result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) return true
        }
        return false
    }

    @JvmStatic
    fun collectCurrentRankedHits(s: GlobalSearchScreen): List<TvSearchMatcher.Hit> {
        return collectRankedHitsForFilter(s, s.activeFilter)
    }

    internal fun collectRankedHitsForFilter(
        s: GlobalSearchScreen,
        filterKey: String?,
    ): List<TvSearchMatcher.Hit> {
        if (s.submitted.isEmpty() || s.results.isEmpty()) return emptyList()
        val rawHits = TvSearchMatcher.sourceHits(s.results.values, filterKey)
        val ranked = TvSearchMatcher.filterAndRankHits(rawHits, s.submitted, s.exactMatchMode)
        val hits = if (filterKey.isNullOrEmpty()) {
            TvSearchMatcher.aggregateMasterHits(ranked, s.submitted, s.exactMatchMode)
        } else {
            ranked
        }
        if (filterKey.isNullOrEmpty()) {
            s.lastAllCountKey = "${s.searchSerial}|${s.searchSourceArrivals}|${s.results.size}|${s.exactMatchMode}"
            s.lastAllCountValue = hits.size
        }
        return hits
    }

    @JvmStatic
    fun updateFilterLabels(s: GlobalSearchScreen) {
        var totalVideos = -1
        val expectedCountKey = "${s.searchSerial}|${s.searchSourceArrivals}|${s.results.size}|${s.exactMatchMode}"
        val a = s.a
        for ((key, b) in s.filterButtons) {
            if (a.isTvDevice()) {
                val suffix = if (key.isEmpty()) {
                    if (totalVideos < 0) {
                        totalVideos = if (expectedCountKey == s.lastAllCountKey) {
                            s.lastAllCountValue
                        } else {
                            collectRankedHitsForFilter(s, "").size
                        }
                    }
                    when {
                        s.finished < s.sourceCount -> if (totalVideos > 0) " $totalVideos" else " · 搜索中"
                        totalVideos == 0 && (s.failed > 0 || s.timedOut > 0 || s.busy > 0 || hasVerification(s)) -> " 0"
                        else -> " $totalVideos"
                    }
                } else {
                    val result = s.results[key]
                    val hasMore = result?.pages?.hasMore() == true
                    val siteCount =
                        if (result == null || result.videos == null || result.videos.isEmpty()) {
                            0
                        } else {
                            collectRankedHitsForFilter(s, key).size
                        }
                    when {
                        result == null -> " · 搜索中"
                        result.outcome == SearchCoordinator.Outcome.RESULT ||
                            result.outcome == SearchCoordinator.Outcome.EMPTY -> {
                            if (hasMore) {
                                if (siteCount == 0) " · 待加载" else " $siteCount+"
                            } else {
                                " $siteCount"
                            }
                        }
                        result.outcome == SearchCoordinator.Outcome.TIMEOUT -> " · 超时"
                        result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED -> " · 验证"
                        result.outcome == SearchCoordinator.Outcome.BUSY -> " · 未完成"
                        else -> " · 失败"
                    }
                }
                val fullText = (s.filterNames[key] ?: "") + suffix
                if (fullText != s.renderedFilterLabels[key]) {
                    s.renderedFilterLabels[key] = fullText
                    b.text = fullText
                }
            }
            styleFilter(s, b, key, b.hasFocus())
        }
    }

    @JvmStatic
    fun renderTvResults(s: GlobalSearchScreen) {
        val recycler = s.tvResultRecycler ?: return
        val adapter = s.tvResultAdapter ?: return
        val a = s.a
        val renderStart = SystemClock.elapsedRealtime()
        val isActivelySearching = s.retryCoordinator != null || (s.submitted.isNotEmpty() && s.sourceCount > 0 && s.finished < s.sourceCount)
        s.tvSearchBeam?.setSearching(isActivelySearching)
        if (s.submitted.isEmpty()) {
            s.deferredRerankPending = false
            recycler.visibility = View.GONE
            s.tvStateContainer?.visibility = View.GONE
            s.tvFooterRow?.visibility = View.GONE
            s.filterScrollView?.visibility = View.GONE
            s.updateResultHeader()
            return
        }
        s.tvRecentScroll?.visibility = View.GONE
        s.tvRecentContainer?.visibility = View.GONE
        if (s.filterButtons.isEmpty() && s.sourceCount > 0) renderFilters(s)
        s.renderPasses++

        val currentWallFocusTag = focusedTag(s, recycler)
        val hadWallFocus = currentWallFocusTag != null
        val currentWallFocusKey = if (hadWallFocus && currentWallFocusTag!!.startsWith("global-result:")) {
            currentWallFocusTag.substring("global-result:".length)
        } else {
            ""
        }
        val preserveFocusedPosition =
            hadWallFocus && !s.restoringResults && !s.pendingPaginationFocus && !s.focusNewResults

        val ranked = collectRankedHitsForFilter(s, s.activeFilter)
        val available = ranked.size
        val showCount = kotlin.math.min(available, s.shownLimit)
        val visible = projectVisibleHits(
            ranked,
            s.shownLimit,
            ArrayList(s.displayed),
            currentWallFocusKey,
            preserveFocusedPosition,
        )
        s.deferredRerankPending =
            preserveFocusedPosition && showCount > 0 && !sameHitOrder(visible, ranked, showCount)

        s.displayed.clear()
        s.displayedItems.clear()
        for (hit in visible) {
            s.displayed.add(hit.stableKey())
            if (hit.site != null && hit.video != null) {
                s.displayedItems.add(TvSearchBudget.ProtectedItem(hit.site.key, hit.video.id))
            }
        }

        adapter.submitList(visible)

        if (visible.isEmpty()) {
            recycler.visibility = View.GONE
            s.tvStateContainer?.visibility = View.VISIBLE
            bindEmptyOrErrorState(s)
        } else {
            s.tvStateContainer?.visibility = View.GONE
            recycler.visibility = View.VISIBLE
            if (s.restoringResults) {
                s.restoringResults = false
                val targetTag = s.resolveResumeFocusTag()
                if (s.savedRecyclerPos >= 0 && s.savedRecyclerPos < visible.size) {
                    s.tvResultLayout?.scrollToPositionWithOffset(s.savedRecyclerPos, s.savedRecyclerOffset)
                }
                if (!targetTag.isNullOrEmpty()) {
                    val idx = adapter.indexOfTag(targetTag)
                    if (idx >= 0) focusCardAt(s, idx)
                }
            } else if (s.pendingPaginationFocus) {
                s.pendingPaginationFocus = false
                val targetIdx = GlobalSearchScreen.resolvePaginationFocusIndex(
                    visible,
                    s.pendingPaginationPrevKeys,
                    s.pendingPaginationTargetIndex,
                    s.pendingPaginationAnchorKey,
                )
                s.pendingPaginationPrevKeys = Collections.emptySet()
                s.pendingPaginationTargetIndex = -1
                s.pendingPaginationAnchorKey = ""
                if (targetIdx >= 0 && targetIdx < visible.size) {
                    s.sourceFocus[s.activeFilter] = "global-result:${visible[targetIdx].stableKey()}"
                    focusCardAt(s, targetIdx)
                }
            } else if (s.focusNewResults) {
                s.focusNewResults = false
                val filterFocusedByUser = s.userMovedRightPaneFocus ||
                    (s.sourceFilters != null &&
                        s.sourceFilters!!.findFocus() != null &&
                        s.sourceFilters!!.findFocus() !== s.filterButtons[""]) ||
                    (s.groupScopeBtn != null && s.groupScopeBtn!!.hasFocus())
                if (!filterFocusedByUser) {
                    focusCardAt(s, 0)
                }
            } else if (hadWallFocus) {
                val idx = adapter.indexOfTag(currentWallFocusTag)
                if (idx >= 0 && recycler.findFocus() == null) {
                    focusCardAt(s, idx)
                }
            }
        }

        val localMore = available > s.shownLimit
        val allTabBudgetExhausted = s.isCurrentAllTabBudgetExhausted(available)
        val next = s.nextPageSource(available)
        val showMoreBtn = localMore || next != null
        s.moreResults!!.visibility = if (showMoreBtn) View.VISIBLE else View.GONE
        s.moreResults!!.isEnabled = s.pageRequests.get() == null || localMore
        s.moreResults!!.text = when {
            s.pageRequests.get() != null -> "正在读取更多结果…"
            localMore -> "展开更多结果（还有 ${available - s.shownLimit} 项）"
            next != null && next.site.key == s.pageFailureSource -> "${s.pageFailureReason} · 重试"
            else -> "读取来源更多结果"
        }

        var limited = false
        var anySourceHasMore = false
        for (r in s.results.values) {
            if ((s.activeFilter.isEmpty() || s.activeFilter == r.site.key) && r.pages != null) {
                if (r.pages.limited) limited = true
                if (r.pages.hasMore()) anySourceHasMore = true
            }
        }
        val showHint =
            !localMore && next == null && (allTabBudgetExhausted || s.finished >= s.sourceCount) && visible.isNotEmpty()
        val currentGlobalCap = TvSearchBudget.globalCap(a.isTvDevice(), s.isLowRamTv())
        s.resultHint!!.text = when {
            allTabBudgetExhausted && anySourceHasMore ->
                "已达全部结果内存上限（$currentGlobalCap 条），请切换到顶部具体来源继续加载更多"
            s.globalBudgetCapped && s.activeFilter.isEmpty() ->
                "已按电视内存上限保留精选结果，可切换来源继续查找"
            limited -> "当前来源已达内存保留上限，请缩小关键词"
            else -> "已显示全部匹配结果"
        }
        s.resultHint!!.visibility = if (showHint) View.VISIBLE else View.GONE
        s.tvFooterRow!!.visibility = if (showMoreBtn || showHint) View.VISIBLE else View.GONE

        s.updateResultHeader()
        val renderElapsed = SystemClock.elapsedRealtime() - renderStart
        s.totalRenderUiMs += renderElapsed
        if (renderElapsed > s.maxRenderUiMs) s.maxRenderUiMs = renderElapsed
    }

    private fun projectVisibleHits(
        ranked: List<TvSearchMatcher.Hit>,
        shownLimit: Int,
        prevDisplayedKeys: List<String>,
        currentWallFocusKey: String,
        preserveFocusedPosition: Boolean,
    ): List<TvSearchMatcher.Hit> {
        val limit = kotlin.math.min(ranked.size, kotlin.math.max(0, shownLimit))
        if (limit == 0) return emptyList()
        if (!preserveFocusedPosition || prevDisplayedKeys.isEmpty() || currentWallFocusKey.isEmpty()) {
            return ArrayList(ranked.subList(0, limit))
        }
        val byKey = LinkedHashMap<String, TvSearchMatcher.Hit>(ranked.size)
        for (hit in ranked) {
            byKey[hit.stableKey()] = hit
        }
        if (!byKey.containsKey(currentWallFocusKey)) {
            return ArrayList(ranked.subList(0, limit))
        }
        val out = ArrayList<TvSearchMatcher.Hit>(limit)
        val seen = HashSet<String>(limit)
        for (key in prevDisplayedKeys) {
            if (out.size >= limit) break
            val hit = byKey[key]
            if (hit != null && seen.add(key)) {
                out.add(hit)
            }
        }
        for (hit in ranked) {
            if (out.size >= limit) break
            val key = hit.stableKey()
            if (seen.add(key)) {
                out.add(hit)
            }
        }
        return out
    }

    private fun sameHitOrder(
        a: List<TvSearchMatcher.Hit>,
        b: List<TvSearchMatcher.Hit>,
        count: Int,
    ): Boolean {
        if (a.size < count || b.size < count) return false
        for (i in 0 until count) {
            if (a[i].stableKey() != b[i].stableKey()) return false
        }
        return true
    }

    @JvmStatic
    fun bindEmptyOrErrorState(s: GlobalSearchScreen) {
        val selected = s.results[s.activeFilter]
        val selectedDeferred = selected?.pages?.hasMore() == true
        val allFailed = s.activeFilter.isEmpty() && s.allSourcesFailed()
        val doneAll = s.finished >= s.sourceCount && s.sourceCount > 0

        var showRetryAll = false
        var showRetryOne = false

        when {
            s.sourceCount == 0 -> s.emptyResult!!.text = s.noSearchSourcesMessage()
            s.activeFilter.isNotEmpty() -> {
                when {
                    selected == null -> s.emptyResult!!.text = "正在等待此来源的搜索结果…"
                    selectedDeferred -> s.emptyResult!!.text =
                        if (s.pageRequests.get() != null) "正在读取此来源的后续分页…" else "当前页已过滤无关项，此来源仍有后续分页可继续查找。"
                    selected.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED -> {
                        s.emptyResult!!.text = "此片源搜索需要完成网站验证码，暂时无法返回结果。可切换其他来源或重试。"
                        showRetryOne = true
                    }
                    selected.outcome == SearchCoordinator.Outcome.FAILED -> {
                        s.emptyResult!!.text = "此源请求失败或返回无效响应，并非确认无内容。可重试或切换其他来源。"
                        showRetryOne = true
                    }
                    selected.outcome == SearchCoordinator.Outcome.TIMEOUT -> {
                        s.emptyResult!!.text = "此源搜索超时，可单独重试。"
                        showRetryOne = true
                    }
                    selected.outcome == SearchCoordinator.Outcome.BUSY -> {
                        s.emptyResult!!.text = "此源尚未完成，可单独重试。"
                        showRetryOne = true
                    }
                    else -> {
                        val rawSiteCount = selected.videos?.size ?: 0
                        s.emptyResult!!.text =
                            if (s.exactMatchMode && rawSiteCount > 0) {
                                "精确模式下此来源无匹配“${s.submitted}”的结果（已过滤 $rawSiteCount 条模糊项），可在左侧切换「模糊搜索」查看。"
                            } else {
                                "此来源已响应，但没有与“${s.submitted}”相关的结果。"
                            }
                        showRetryOne = true
                    }
                }
            }
            !doneAll -> {
                s.emptyResult!!.text = "正在搜索全部 ${s.sourceCount} 个来源（已完成 ${s.finished}/${s.sourceCount}）…"
            }
            allFailed -> {
                s.emptyResult!!.text = "全部可用来源请求失败或超时，并非确认没有内容。请检查网络后重试。"
                showRetryAll = true
            }
            s.nextPageSource() != null -> {
                s.emptyResult!!.text = "当前页没有可展示的结果，可继续查看后续分页。"
            }
            else -> {
                val rawTotal = TvSearchMatcher.sourceHits(s.results.values, "").size
                s.emptyResult!!.text =
                    if (s.exactMatchMode && rawTotal > 0) {
                        "精确模式下未找到完全匹配“${s.submitted}”的结果（已过滤 $rawTotal 条模糊结果），可在左侧切换「模糊搜索」查看。"
                    } else {
                        "未找到与“${s.submitted}”相关的片源结果，可尝试更换或缩短关键词。"
                    }
            }
        }

        s.retryAllBtn?.visibility = if (showRetryAll) View.VISIBLE else View.GONE
        if (s.retrySource != null) {
            s.retrySource!!.visibility = if (showRetryOne) View.VISIBLE else View.GONE
            s.retrySource!!.isEnabled = s.retryCoordinator == null
        }
    }

    @JvmStatic
    fun formatHitMeta(hit: TvSearchMatcher.Hit?): String {
        if (hit == null) return ""
        val badge = hit.qualityBadge?.trim().orEmpty()
        if (hit.sourceCount > 1) {
            val sb = StringBuilder()
            if (badge.isNotEmpty()) sb.append(badge)
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append(hit.sourceCount).append("个源")
            val year = TvTitleNormalizer.extractYearFallback(hit.video?.year, hit.video?.title)
            val sourceName = clean(hit.site?.name)
            if (year.isNotEmpty()) {
                sb.append(" · ").append(year)
                if (badge.isEmpty() && sourceName.isNotEmpty()) {
                    sb.append(" · ").append(sourceName)
                }
            } else if (sourceName.isNotEmpty()) {
                sb.append(" · ").append(sourceName)
            }
            return sb.toString()
        }
        val base = formatCardMeta(hit.video, hit.site)
        if (badge.isNotEmpty() && !base.lowercase(Locale.ROOT).contains(badge.lowercase(Locale.ROOT))) {
            return if (base.isEmpty()) badge else "$badge · $base"
        }
        return base
    }

    @JvmStatic
    fun formatCardMeta(video: Cms.Video?, site: Cms.Site?): String {
        val sourceName = clean(site?.name)
        val year = video?.year?.trim().orEmpty()
        val rawRemarks = video?.remarks?.trim().orEmpty()
        val remarks = rawRemarks.replace(REMARKS_DATE_TIME_REGEX, "$1")
        val sb = StringBuilder()
        if (remarks.isNotEmpty()) sb.append(remarks)
        if (site != null && site.isNetdiskSite() && video != null) {
            val lowerRemarks = remarks.lowercase(Locale.ROOT)
            val combined = ((video.title ?: "") + " " + (video.tag ?: "")).lowercase(Locale.ROOT)
            val quality = when {
                (combined.contains("4k") || combined.contains("2160")) &&
                    !lowerRemarks.contains("4k") &&
                    !lowerRemarks.contains("2160") -> "4K"
                (combined.contains("原盘") || combined.contains("iso") || combined.contains("bdmv")) &&
                    !lowerRemarks.contains("原盘") -> "原盘"
                (combined.contains("hdr") || combined.contains("臻彩")) &&
                    !lowerRemarks.contains("hdr") &&
                    !lowerRemarks.contains("臻彩") -> "HDR"
                (combined.contains("杜比") || combined.contains("dovi")) &&
                    !lowerRemarks.contains("杜比") -> "杜比"
                else -> ""
            }
            if (quality.isNotEmpty()) {
                if (sb.isNotEmpty()) sb.append(" · ")
                sb.append(quality)
            }
        }
        if (year.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append(year)
        }
        if (sourceName.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append(" · ")
            sb.append(sourceName)
        }
        return sb.toString()
    }

    @JvmStatic
    fun formatNetdiskSpecLine(video: Cms.Video?): String {
        if (video == null) return ""
        val tags = LinkedHashSet<String>()
        val remarks = video.remarks?.trim().orEmpty()
        if (remarks.isNotEmpty()) tags.add(remarks)
        val combined = ((video.title ?: "") + " " + remarks + " " + (video.tag ?: "")).lowercase(Locale.ROOT)
        if (combined.contains("4k") || combined.contains("2160")) tags.add("4K超清")
        if (combined.contains("原盘") || combined.contains("iso") || combined.contains("bdmv")) tags.add("原盘")
        if (combined.contains("remux")) tags.add("REMUX")
        if (combined.contains("高码")) tags.add("高码率")
        if (combined.contains("臻彩") || combined.contains("hdr10")) tags.add("HDR")
        if (combined.contains("杜比") || combined.contains("dovi") || combined.contains("atmos")) {
            tags.add("杜比视界/全景声")
        }
        if (combined.contains("60fps") || combined.contains("60帧") || combined.contains("高帧")) {
            tags.add("60帧")
        }
        if (tags.isEmpty()) return "网盘资源（点击查看目录文件）"
        return tags.joinToString(" · ")
    }

    @JvmStatic
    fun makeCard(s: GlobalSearchScreen, site: Cms.Site, video: Cms.Video): LinearLayout {
        val a = s.a
        val card = a.vertical()
        card.setPadding(dp(a, 4), dp(a, 4), dp(a, 4), dp(a, 8))
        val poster = ImageView(a)
        if (a.isTvDevice()) {
            TvV17PosterCard.artwork(a, poster)
        } else {
            poster.scaleType = ImageView.ScaleType.CENTER_CROP
            poster.background = a.bg(0xff25252a.toInt(), 9f)
            poster.clipToOutline = true
        }
        val posterWidth = 110
        val posterSize = LinearLayout.LayoutParams(dp(a, posterWidth), dp(a, posterWidth * 3 / 2))
        posterSize.gravity = Gravity.CENTER_HORIZONTAL
        val badge = !SourceController.isConfigOrNetdiskActionCard(site, video)
        val scope = s.searchArtworkScope
        val posterWrap = TvV17PosterCard.wrapArtworkWithDoubanBadge(a, poster, video, badge, scope)
        card.addView(posterWrap, posterSize)
        ImageLoader.poster(a, video.poster, poster, false, scope)
        val title = a.text(video.title, 14f, MainActivity.WHITE)
        title.maxLines = 2
        title.ellipsize = TextUtils.TruncateAt.END
        title.setPadding(dp(a, 2), dp(a, 6), 0, 0)
        card.addView(title)
        val origin = a.text(formatCardMeta(video, site), 11f, MainActivity.MUTED)
        origin.setSingleLine(true)
        origin.ellipsize = TextUtils.TruncateAt.END
        card.addView(origin)
        val cardResultKey = TvSearchMatcher.stableKey(site.key, video.id)
        card.tag = "global-result:$cardResultKey"
        card.isFocusable = a.isTvDevice()
        card.isFocusableInTouchMode = a.isTvDevice()
        card.isClickable = true
        if (a.isTvDevice()) TvV17PosterCard.focus(a, card, title, false)
        a.pressFeedback(card)
        val query = s.submitted
        card.setOnClickListener {
            if (!s.current()) return@setOnClickListener
            if (!a.isSiteEnabledInMultiSource(site.key)) {
                a.toast("该片源所属订阅已停用，请先重新启用来源")
                return@setOnClickListener
            }
            s.saveHistory(query)
            a.openListing(site, video)
        }
        card.setOnFocusChangeListener { _, selected ->
            if (selected) s.sourceFocus[s.activeFilter] = card.tag.toString()
            if (a.isTvDevice()) {
                TvV17PosterCard.focus(a, card, title, selected)
            } else {
                FocusMotion.style(
                    a,
                    card,
                    selected,
                    Color.TRANSPARENT,
                    0xff393940.toInt(),
                    11,
                    MainActivity.WHITE,
                    MainActivity.WHITE,
                    true,
                    1.035f,
                )
            }
        }
        return card
    }

    @JvmStatic
    fun focusedTag(s: GlobalSearchScreen, group: ViewGroup?): String? {
        if (group == null) return null
        val focus = s.a.currentFocus
        if (focus == null || focus.tag == null) return null
        var parent: View? = focus
        while (parent != null) {
            if (parent === group) return focus.tag.toString()
            parent = parent.parent as? View
        }
        return null
    }

    @JvmStatic
    fun clean(title: String?): String {
        return title?.replace(EMOJI_STRIP_REGEX, "")?.replace('┃', ' ')?.trim() ?: "来源"
    }
}
