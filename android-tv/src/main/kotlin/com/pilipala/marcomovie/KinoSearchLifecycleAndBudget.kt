// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.ViewGroup
import com.poixtig.kino.ui.KinoTvSearchPosterArtView
import java.util.Collections

/**
 * Search budget protection, pagination focus anchor resolution, status header formatting,
 * card eviction/cleanup, and coalesced render scheduling extracted from [GlobalSearchScreen].
 */
object KinoSearchLifecycleAndBudget {

    @JvmStatic
    fun selectNextPageSource(
        results: Map<String, GlobalSearchScreen.SourceResult>?,
        activeFilter: String?,
        displayedCount: Int,
        retainedCount: Int,
        availableCount: Int,
        shownLimit: Int,
        globalCap: Int
    ): GlobalSearchScreen.SourceResult? {
        if (results == null || results.isEmpty()) return null
        if (GlobalSearchScreen.isAllTabBudgetExhausted(
                activeFilter,
                displayedCount,
                retainedCount,
                availableCount,
                shownLimit,
                globalCap
            )
        ) {
            return null
        }
        val filter = activeFilter ?: ""
        for (result in results.values) {
            if (result != null &&
                (filter.isEmpty() || (result.site != null && filter == result.site.key)) &&
                result.pages != null &&
                result.pages.hasMore()
            ) {
                return result
            }
        }
        return null
    }

    @JvmStatic
    fun protectedBudgetItems(screen: GlobalSearchScreen): List<TvSearchBudget.ProtectedItem> {
        val items = ArrayList<TvSearchBudget.ProtectedItem>(screen.displayedItems.size + 2)
        items.addAll(screen.displayedItems)
        val wallFocused = screen.focusedTag(screen.tvResultRecycler)
        addFocusedProtectedItem(screen, items, wallFocused)
        val savedFocused = screen.sourceFocus[screen.activeFilter]
        if (savedFocused != null && savedFocused != wallFocused) {
            addFocusedProtectedItem(screen, items, savedFocused)
        }
        return items
    }

    @JvmStatic
    fun addFocusedProtectedItem(
        screen: GlobalSearchScreen,
        out: MutableList<TvSearchBudget.ProtectedItem>,
        cardTag: String?
    ) {
        if (cardTag == null || !cardTag.startsWith("global-result:")) return
        val rawKey = cardTag.substring("global-result:".length)
        if (rawKey.isEmpty()) return
        val adapter = screen.tvResultAdapter
        if (adapter != null) {
            val idx = adapter.indexOfTag(cardTag)
            if (idx >= 0 && idx < adapter.items.size) {
                val hit = adapter.items[idx]
                if (hit != null && hit.site != null && hit.video != null) {
                    out.add(TvSearchBudget.ProtectedItem(hit.site.key, hit.video.id))
                    return
                }
            }
        }
        val parsed = TvSearchMatcher.HitId.parseKey(rawKey)
        if (parsed != null) {
            val sr = screen.results[parsed.siteKey]
            val videos = sr?.videos
            if (videos != null) {
                for (v in videos) {
                    if (v != null && parsed.vodId == v.id) {
                        out.add(TvSearchBudget.ProtectedItem(parsed.siteKey, parsed.vodId))
                        return
                    }
                }
            }
            if (rawKey.indexOf('%') >= 0) {
                return
            }
        }
        for ((siteKey, sr) in screen.results) {
            val videos = sr?.videos
            if (siteKey.isNullOrEmpty() ||
                videos == null ||
                rawKey.length <= siteKey.length + 1 ||
                !rawKey.startsWith(siteKey) ||
                rawKey[siteKey.length] != ':'
            ) {
                continue
            }
            val candidateVodId = rawKey.substring(siteKey.length + 1)
            for (v in videos) {
                if (v != null && candidateVodId == v.id) {
                    out.add(TvSearchBudget.ProtectedItem(siteKey, candidateVodId))
                    return
                }
            }
        }
    }

    @JvmStatic
    fun currentPaginationAnchorKey(screen: GlobalSearchScreen): String {
        val focused = screen.focusedTag(screen.tvResultRecycler)
        if (focused != null && focused.startsWith("global-result:")) {
            return focused.substring("global-result:".length)
        }
        val saved = screen.sourceFocus[screen.activeFilter]
        if (saved != null && saved.startsWith("global-result:")) {
            return saved.substring("global-result:".length)
        }
        var last = ""
        for (key in screen.displayed) {
            last = key
        }
        return last
    }

    @JvmStatic
    fun resolvePaginationFocusIndex(
        visible: List<TvSearchMatcher.Hit>?,
        prevKeys: Set<String>?,
        targetIndex: Int,
        anchorKey: String?
    ): Int {
        if (visible == null || visible.isEmpty()) return -1
        val before = prevKeys ?: Collections.emptySet()
        val start = Math.max(0, Math.min(targetIndex, visible.size))
        for (i in start until visible.size) {
            val hit = visible[i]
            if (hit != null && !before.contains(hit.stableKey())) {
                return i
            }
        }
        for (i in 0 until start) {
            val hit = visible[i]
            if (hit != null && !before.contains(hit.stableKey())) {
                return i
            }
        }
        if (!anchorKey.isNullOrEmpty()) {
            for (i in visible.indices) {
                val hit = visible[i]
                if (hit != null && anchorKey == hit.stableKey()) {
                    return i
                }
            }
        }
        return Math.max(0, Math.min(visible.size - 1, if (start > 0) start - 1 else 0))
    }

    @JvmStatic
    fun allSourcesFailed(screen: GlobalSearchScreen): Boolean {
        if (screen.sourceCount <= 0 || screen.finished < screen.sourceCount) return false
        var healthy = 0
        for (r in screen.results.values) {
            if (r != null &&
                (r.outcome == SearchCoordinator.Outcome.RESULT ||
                    r.outcome == SearchCoordinator.Outcome.EMPTY)
            ) {
                healthy++
            }
        }
        return healthy == 0 && screen.results.isNotEmpty()
    }

    @JvmStatic
    fun updateResultHeader(screen: GlobalSearchScreen) {
        val headerTitle = screen.tvHeaderTitle
        val headerMeta = screen.tvHeaderMeta
        if (headerTitle == null || headerMeta == null) return
        val modeTag = if (screen.exactMatchMode) "精确搜索" else "模糊搜索"
        if (screen.submitted.isNullOrEmpty()) {
            headerTitle.text = "探索与搜索"
            headerMeta.text = "全源 · $modeTag"
            return
        }
        headerTitle.text = "“${screen.submitted}” 的结果"
        val count = screen.collectCurrentRankedHits().size
        val countPrefix = if (screen.activeFilter.isNullOrEmpty()) "聚合最优 " else ""
        val suffix =
            if (screen.finished < screen.sourceCount) {
                if (count > 0) {
                    "$countPrefix$count 项 · 已响应 ${screen.finished}/${screen.sourceCount} 源"
                } else {
                    "正在搜索 ${screen.finished}/${screen.sourceCount} 源…"
                }
            } else {
                "$countPrefix$count 项"
            }
        headerMeta.text = "$modeTag · $suffix"
    }

    @JvmStatic
    fun updateStatus(screen: GlobalSearchScreen, total: Int) {
        updateResultHeader(screen)
        val sb = StringBuilder()
        sb.append("搜索 · ")
        sb.append(if (screen.finished == total) "已完成" else "搜索中")
        sb.append(' ').append(screen.finished).append('/').append(total)
        sb.append(" 来源 · ").append(screen.matched).append(" 个命中")
        if (screen.timedOut > 0) sb.append(" · ").append(screen.timedOut).append(" 超时")
        if (screen.failed > 0) sb.append(" · ").append(screen.failed).append(" 失败")
        if (screen.busy > 0) sb.append(" · ").append(screen.busy).append(" 未完成")
        var verification = 0
        for (result in screen.results.values) {
            if (result != null && result.outcome == SearchCoordinator.Outcome.VERIFICATION_REQUIRED) {
                verification++
            }
        }
        if (verification > 0) sb.append(" · ").append(verification).append(" 需验证")
        val text = sb.toString()
        val statusView = screen.status
        if (statusView != null) {
            val prev = statusView.text
            if (prev == null || text != prev.toString()) {
                statusView.text = text
            }
        }
    }

    @JvmStatic
    fun cancelWork(screen: GlobalSearchScreen) {
        screen.tvSearchBeam?.setSearching(false)
        screen.pageRequests.cancel()
        screen.pageFailureSource = ""
        screen.pageFailureReason = ""
        screen.activeBatchHandoff?.close()
        screen.activeBatchHandoff = null
        screen.activeRetryHandoff?.close()
        screen.activeRetryHandoff = null
        screen.retryCoordinator?.close()
        screen.retryCoordinator = null
        screen.coordinator?.close()
        screen.coordinator = null
        val pending = screen.pendingRender
        if (pending != null) {
            screen.a?.ui?.removeCallbacks(pending)
            screen.pendingRender = null
        }
    }

    @JvmStatic
    fun clearCards(screen: GlobalSearchScreen) {
        for (card in screen.posterCards.values) {
            if (card != null) {
                TvV17PosterCard.unbindCard(card)
                card.setOnClickListener(null)
                card.setOnKeyListener(null)
                card.setOnFocusChangeListener(null)
            }
        }
        screen.posterCards.clear()
        val recycler = screen.tvResultRecycler
        if (recycler != null) {
            for (i in 0 until recycler.childCount) {
                val child = recycler.getChildAt(i)
                if (child is ViewGroup && child.childCount > 0) {
                    val art = child.getChildAt(0)
                    if (art is KinoTvSearchPosterArtView) {
                        art.clearPoster()
                    }
                }
                TvV17PosterCard.unbindCard(child)
            }
        }
        if (screen.searchArtworkScope != 0) {
            ImageLoader.cancelScope(screen.a, screen.searchArtworkScope)
        }
        screen.searchArtworkScope = ImageLoader.newScope()
    }

    @JvmStatic
    fun pruneEvictedCards(screen: GlobalSearchScreen) {
        if (screen.posterCards.isEmpty()) return
        val liveKeys = HashSet<String>()
        for (r in screen.results.values) {
            val videos = r?.videos ?: continue
            val site = r.site ?: continue
            for (i in 0 until videos.size) {
                val v = videos[i]
                if (v != null) {
                    liveKeys.add(TvSearchMatcher.stableKey(site.key, v.id))
                }
            }
        }
        var displayedEvicted = false
        val it = screen.posterCards.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (!liveKeys.contains(entry.key)) {
                val card = entry.value
                if (card != null) {
                    TvV17PosterCard.unbindCard(card)
                    card.setOnClickListener(null)
                    card.setOnKeyListener(null)
                    card.setOnFocusChangeListener(null)
                }
                it.remove()
                if (screen.displayed.contains(entry.key)) displayedEvicted = true
            }
        }
        if (displayedEvicted && screen.resultGrid != null) {
            screen.resetGrid()
        }
    }

    @JvmStatic
    fun scheduleRender(screen: GlobalSearchScreen, immediate: Boolean) {
        val ui = screen.a?.ui ?: return
        val prev = screen.pendingRender
        if (prev != null) {
            if (!immediate) return
            ui.removeCallbacks(prev)
        }
        val serial = screen.searchSerial
        val runnable = Runnable {
            screen.pendingRender = null
            if (!screen.current() || serial != screen.searchSerial) return@Runnable
            if (screen.sourceCount > 0) screen.updateStatus(screen.sourceCount)
            screen.renderFilters()
            screen.renderResults()
        }
        screen.pendingRender = runnable
        val coalesceMs =
            if (screen.a.isTvDevice() && (screen.isLowRamTv() || screen.searchSites.size >= 24)) {
                180L
            } else {
                90L
            }
        if (immediate) {
            ui.post(runnable)
        } else {
            ui.postDelayed(runnable, coalesceMs)
        }
    }
}
