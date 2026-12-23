// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import android.view.View
import java.io.InterruptedIOException
import java.util.Locale

/**
 * Category listing fetch, multi-page local filter fallback scanning, deduplicated state merge,
 * and error recovery extracted from [HomeScreen].
 */
internal object KinoHomeCategoryLoader {

    @JvmStatic
    fun loadCategory(screen: HomeScreen, first: Boolean) {
        val snap = screen.snapshot
        if (screen.busy || snap == null) return
        val reqSite = screen.site ?: return
        val state = screen.state ?: return
        val category = if (state.category.isNullOrEmpty()) (snap.skip ?: "") else state.category
        if (category.isEmpty()) return
        screen.busy = true
        state.categoryFailed = false
        val token = ++screen.request
        val page = if (first) 1 else state.page + 1
        val definitions = screen.filterDefinitions()
        val selections = LinkedHashMap<String, String>(state.selectedFilters)
        val subMatch = VideoFilters.resolveMatchingSubCategory(
            snap.categories,
            category,
            definitions,
            selections
        )
        val effectiveCategory = subMatch?.categoryId ?: category
        val satisfiedDim = subMatch?.satisfiedDimension
        val remoteFilters = VideoFilters.remoteValues(definitions, selections, reqSite.supported())
        if (satisfiedDim != null) {
            remoteFilters.remove(satisfiedDim)
        }
        val unfilteredBaseline = if (first) state.categoryCache[category] else null
        screen.status?.visibility = if (first) View.VISIBLE else View.GONE
        screen.status?.text =
            if (selections.isEmpty()) "正在读取分类…" else "正在按筛选条件加载…"
        val moreBtn = screen.more
        if (!first && moreBtn != null && moreBtn.hasFocus() && screen.rows.isNotEmpty()) {
            val lastRow = screen.rows[screen.rows.size - 1]
            if (lastRow != null && lastRow.isNotEmpty()) {
                lastRow[0]?.requestFocus()
            }
        }
        if (moreBtn != null && (first || !moreBtn.hasFocus())) {
            moreBtn.visibility = View.GONE
        }
        val timing = DetailRequest("MovieCategoryTiming")
        val a = screen.a
        a.submitPage {
            try {
                timing.dispatched = SystemClock.elapsedRealtime()
                val engine = a.engine(reqSite)
                timing.engineReady = SystemClock.elapsedRealtime()
                val phases = LongArray(2)
                val raw = SourceGate.measured(phases) {
                    engine.category(effectiveCategory, page, remoteFilters)
                }
                timing.returned = SystemClock.elapsedRealtime()
                timing.gateWaitNanos = phases[0]
                timing.delegateNanos = phases[1]
                RequestScope.checkCurrent()
                val list = Cms.listing(raw) ?: Cms.Listing()
                val listVideos = list.videos ?: ArrayList()
                HomeScreen.clean(listVideos)
                val received = listVideos.size
                val remoteIgnored =
                    selections.isNotEmpty() &&
                        remoteFilters.isNotEmpty() &&
                        ((first &&
                            subMatch == null &&
                            unfilteredBaseline != null &&
                            VideoFilters.isIdenticalListing(
                                unfilteredBaseline.videos,
                                listVideos
                            )) ||
                            !VideoFilters.looksSourceHonored(
                                listVideos,
                                definitions,
                                selections
                            ))
                val matching = ArrayList<Cms.Video>(
                    if (remoteIgnored) {
                        VideoFilters.applyAll(listVideos, definitions, selections, satisfiedDim)
                    } else {
                        VideoFilters.applyExcluding(
                            listVideos,
                            definitions,
                            selections,
                            satisfiedDim
                        )
                    }
                )
                var resolvedPage = page
                var resolvedPageCount =
                    if (received == 0) page else Math.max(page, list.pageCount)
                val localScan =
                    selections.isNotEmpty() &&
                        (remoteIgnored ||
                            VideoFilters.hasLocalExcluding(
                                definitions,
                                selections,
                                satisfiedDim
                            ))
                var sawMetadata = VideoFilters.hasAnyFilterableMetadata(listVideos)
                var scanned = 1
                val targetMin = Math.max(screen.COLUMNS, Math.min(12, screen.COLUMNS * 2))
                while (localScan &&
                    matching.size < targetMin &&
                    received > 0 &&
                    resolvedPage < resolvedPageCount &&
                    scanned < 6
                ) {
                    val nextPage = resolvedPage + 1
                    val extraRaw = engine.category(effectiveCategory, nextPage, remoteFilters)
                    RequestScope.checkCurrent()
                    val extra = Cms.listing(extraRaw)
                    val extraVideos = extra?.videos
                    if (extra == null || extraVideos == null) {
                        resolvedPageCount = resolvedPage
                        break
                    }
                    HomeScreen.clean(extraVideos)
                    if (extraVideos.isEmpty()) {
                        resolvedPageCount = resolvedPage
                        break
                    }
                    if (!sawMetadata) {
                        sawMetadata = VideoFilters.hasAnyFilterableMetadata(extraVideos)
                    }
                    resolvedPage = nextPage
                    resolvedPageCount = Math.max(resolvedPage, extra.pageCount)
                    matching.addAll(
                        if (remoteIgnored) {
                            VideoFilters.applyAll(
                                extraVideos,
                                definitions,
                                selections,
                                satisfiedDim
                            )
                        } else {
                            VideoFilters.applyExcluding(
                                extraVideos,
                                definitions,
                                selections,
                                satisfiedDim
                            )
                        }
                    )
                    scanned++
                }
                val finalPage = resolvedPage
                val finalPageCount = resolvedPageCount
                val finalLocalFallback = localScan
                val filterNote = when {
                    selections.isEmpty() -> ""
                    subMatch != null && !localScan ->
                        "已切换至「${subMatch.categoryName}」子分类筛选"
                    remoteIgnored && !sawMetadata && matching.isEmpty() ->
                        "当前线路未响应筛选且列表缺少年代/地区信息，建议切换分类或全局搜索"
                    remoteIgnored ->
                        "片源未响应服务端筛选，已按影片资料本地筛选（已扫描至第 $finalPage 页）"
                    localScan && !sawMetadata && matching.isEmpty() ->
                        "当前线路列表未返回类型/地区/年份字段，建议切换分类或使用全局搜索"
                    localScan ->
                        (if (subMatch != null) {
                            "已按「${subMatch.categoryName}」与影片资料筛选"
                        } else {
                            "已按影片资料本地筛选"
                        }) + "（已扫描至第 $finalPage 页）"
                    else -> "已按片源筛选条件加载"
                }
                timing.parsed = SystemClock.elapsedRealtime()
                a.ui?.post {
                    if (!screen.active() || token != screen.request || reqSite !== screen.site) {
                        return@post
                    }
                    screen.busy = false
                    val previous = state.videos.size
                    val focusMore = screen.more?.hasFocus() == true
                    val ids = HashSet<String>()
                    for (v in state.videos) {
                        if (v != null && v.id != null) ids.add(v.id)
                    }
                    var added = 0
                    for (v in matching) {
                        if (v != null && v.id != null && ids.add(v.id)) {
                            state.videos.add(v)
                            added++
                        }
                    }
                    state.windowStart = 0
                    val focusIndex = previous
                    val changedWindow = false
                    val changedPageCount =
                        if (!first && added == 0 && selections.isEmpty()) {
                            finalPage
                        } else {
                            finalPageCount
                        }
                    state.page = finalPage
                    state.pages = changedPageCount
                    state.activeFilterNote = filterNote
                    state.activeFilterLocalFallback = finalLocalFallback
                    state.ready = true
                    if (first && selections.isEmpty() && state.videos.isNotEmpty()) {
                        val cached = Cms.Listing()
                        cached.videos.addAll(state.videos)
                        cached.pageCount = state.pages
                        state.categoryCache[category] = cached
                    }
                    // Keep focus on the button until the first new card exists,
                    // so focus never falls back to the category tabs at the top.
                    screen.pendingFocus =
                        if (!first && focusMore) "home-video:$focusIndex" else null
                    screen.drawGrid(!first && !changedWindow)
                    screen.content?.postOnAnimation { timing.ready() }
                    val anchor = screen.pendingSwitchAnchor
                    if (anchor != null &&
                        anchor.canApplyFocus(
                            screen.ticket,
                            screen.sourceSwitchSerial,
                            screen.site?.key ?: "",
                            screen.hasModalDialogOpen()
                        )
                    ) {
                        screen.alignSwitchAnchorIfActive(true)
                    } else if (first &&
                        a.current != null &&
                        a.current!!.focus != null &&
                        a.current!!.focus!!.startsWith("home-video:")
                    ) {
                        screen.restoreFocus()
                    }
                }
            } catch (e: Throwable) {
                val errMsg = e.message
                val cancelled =
                    token != screen.request ||
                        reqSite !== screen.site ||
                        e is InterruptedException ||
                        (e is InterruptedIOException &&
                            errMsg != null &&
                            errMsg.lowercase(Locale.US).contains("cancel"))
                if (!cancelled) {
                    AppLog.w("HomeScreen", "loadCategory failed for ${reqSite.key}", e)
                }
                a.ui?.post {
                    if (!screen.active() || token != screen.request || reqSite !== screen.site) {
                        return@post
                    }
                    screen.busy = false
                    state.categoryFailed = true
                    screen.status?.visibility = View.VISIBLE
                    screen.styleLibraryStatus(a.message(e), isError = true)
                    screen.more?.text = "重新加载"
                    screen.more?.visibility = View.VISIBLE
                    screen.wireNavigation()
                    val anchor = screen.pendingSwitchAnchor
                    if (anchor != null &&
                        anchor.canApplyFocus(
                            screen.ticket,
                            screen.sourceSwitchSerial,
                            screen.site?.key ?: "",
                            screen.hasModalDialogOpen()
                        )
                    ) {
                        screen.alignSwitchAnchorIfActive(true)
                    }
                }
            }
        }
    }
}
