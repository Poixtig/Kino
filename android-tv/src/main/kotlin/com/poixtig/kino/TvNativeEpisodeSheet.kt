// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Objects
import kotlin.math.max
import kotlin.math.min

/**
 * 100% Native Android View Bottom Full-Width 5x2 (10 Episodes/Page) Episode Picker Sheet.
 *
 * Displays up to 10 compact 16:9 [TvEpisodeFocusCard] thumbnails in a clean 5-column x 2-row
 * grid across the bottom of the TV screen, grouped in 10-episode range pills (1-10, 11-20, ...),
 * with full 2D DPAD navigation and seamless Left/Right edge paging.
 */
internal object TvNativeEpisodeSheet {
    private const val CARDS_PER_ROW = 5
    private const val ROWS_PER_PAGE = 2
    private const val EPISODES_PER_PAGE = CARDS_PER_ROW * ROWS_PER_PAGE

    @JvmStatic
    fun show(
        a: MainActivity,
        site: Cms.Site?,
        video: Cms.Video,
        initialLine: Int,
        onDismiss: Runnable?,
    ): Dialog? {
        if (a.isFinishing || a.isDestroyed || video.lines.isEmpty()) return null
        val hidPlayerHud = a.player != null && a.controlsVisible
        if (hidPlayerHud) {
            a.showControls(false)
        }

        val dlg = TvRemoteDialog(a as android.app.Activity, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "tv-episode-sheet"
            onDispatchDpadKey = null
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var activeLineIdx = initialLine.coerceIn(0, video.lines.size - 1)
        val descending = a.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false)

        // Find bookmark for current video
        var bookmark: WatchHistory.Entry? = null
        for (entry in a.watchHistory()) {
            if (entry != null && site != null && Objects.equals(entry.site, site.key) && Objects.equals(entry.id, video.id)) {
                bookmark = entry
                break
            }
        }

        val root = FrameLayout(a).apply {
            setBackgroundColor(0x52000000)
            setOnClickListener { TvDialogFocusCoordinator.safeDismiss(dlg) }
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }

        val sheet = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            clipChildren = false
            clipToPadding = false
            background = TvNativeDialogKit.createPanelDrawable(a, 22f)
            setPadding(a.dp(22f), a.dp(16f), a.dp(22f), a.dp(16f))
        }

        // Top header bar: title + total episodes + hint
        val titleTv = TextView(a).apply {
            text = "选集"
            textSize = 18.5f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, Typeface.BOLD)
            isSingleLine = true
        }
        val subtitleTv = TextView(a).apply {
            textSize = 13f
            setTextColor(TvNativeDialogKit.MUTED_TEXT)
            isSingleLine = true
        }
        val hintTv = TextView(a).apply {
            text = "每页 10 集 · 左右翻页 · 返回关闭"
            textSize = 12f
            setTextColor(TvNativeDialogKit.MUTED_TEXT)
            isSingleLine = true
        }
        val headerRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(
                titleTv,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = a.dp(12f)
                },
            )
            addView(
                subtitleTv,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    rightMargin = a.dp(12f)
                },
            )
            addView(
                hintTv,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        sheet.addView(
            headerRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dp(8f)
            },
        )

        // Optional line switcher row (only when multiple lines exist)
        val lineScroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
            visibility = if (video.lines.size > 1) View.VISIBLE else View.GONE
        }
        val lineStrip = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        lineScroll.addView(lineStrip, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sheet.addView(
            lineScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = if (video.lines.size > 1) a.dp(6f) else 0
            },
        )

        // Range tabs row (1-10, 11-20, 21-30, ...)
        val rangeScroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            isFocusable = false
            clipToPadding = false
        }
        val rangeStrip = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        rangeScroll.addView(rangeStrip, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        sheet.addView(
            rangeScroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = a.dp(10f)
            },
        )

        // 5-column x 2-row compact 16:9 grid container
        val cardsGrid = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        sheet.addView(
            cardsGrid,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        var currentPage = 0
        var totalPages = 1
        var activeOrdered: List<Int> = emptyList()
        var activeScraped: TvSeriesScraper.ScrapedLine? = null
        var firstFocusTarget: View? = null

        fun resolvePlayingIndex(line: Cms.Line): Int {
            val controls = a.playbackControls
            if (controls != null && controls.video === video && a.activeLine === line) {
                return controls.episodeIndex()
            }
            if (bookmark != null && bookmark.line == line.name) {
                val idx = line.episodes.indexOfFirst { it.name == bookmark.episode }
                if (idx >= 0) return idx
                if (bookmark.index in line.episodes.indices) return bookmark.index
            }
            return -1
        }

        lateinit var renderPage: (pageIdx: Int, focusSlot: Int, requestFocusNow: Boolean) -> Unit

        fun loadLine(lineIdx: Int, requestFocusNow: Boolean) {
            activeLineIdx = lineIdx.coerceIn(0, video.lines.size - 1)
            val line = video.lines[activeLineIdx] ?: return
            val safeLineName = line.name ?: ""
            val siteKey = site?.key ?: ""
            val videoId = video.id ?: ""
            val rawTitle = video.title ?: ""
            val scrapeOverride = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
            val scrapedLine = TvSeriesScraper.scrapeLine(rawTitle, safeLineName, line.episodes, scrapeOverride)
            val sortByScraped =
                if (scrapeOverride != null && scrapeOverride.sortPreferenceExplicit) {
                    scrapeOverride.sortByScrapedEpisode
                } else {
                    scrapedLine.sourceOrderScrambled
                }
            val hideSpecials = scrapeOverride != null && scrapeOverride.hideSpecials
            activeScraped = scrapedLine
            activeOrdered = scrapedLine.orderedIndices(sortByScraped, hideSpecials, descending)
            val total = activeOrdered.size
            totalPages = max(1, (total + EPISODES_PER_PAGE - 1) / EPISODES_PER_PAGE)

            val officialTotal = maxOf(
                scrapeOverride?.totalEpisodes ?: 0,
                ImmersivePoster.peekResolvedArtwork(a, siteKey, video)?.seasonEpisodeCount ?: 0,
            )
            subtitleTv.text = com.poixtig.kino.core.KinoEpisodeCountFormatter.format(
                officialTotal,
                total,
                if (scrapedLine.isVarietyLine) "期" else "集",
            )

            // Rebuild line pills when multi-line
            if (video.lines.size > 1) {
                lineStrip.removeAllViews()
                for (li in video.lines.indices) {
                    val lName = video.lines[li]?.name?.trim().orEmpty().ifEmpty { "线路 ${li + 1}" }
                    val btn = TvNativeDialogKit.createPillButton(
                        a = a,
                        label = lName,
                        selected = li == activeLineIdx,
                        textSizeSp = 12.5f,
                    ) {
                        if (li != activeLineIdx) loadLine(li, requestFocusNow = true)
                    }
                    lineStrip.addView(
                        btn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            if (li > 0) leftMargin = a.dp(8f)
                        },
                    )
                }
            }

            // Pick initial page containing the currently playing episode
            val playingRawIdx = resolvePlayingIndex(line)
            val playingPos = if (playingRawIdx >= 0) activeOrdered.indexOf(playingRawIdx) else 0
            val safePos = if (playingPos >= 0) playingPos else 0
            val initPage = safePos / EPISODES_PER_PAGE
            val initSlot = safePos % EPISODES_PER_PAGE
            renderPage(initPage, initSlot, requestFocusNow)
        }

        renderPage = { pageIdx, focusSlot, requestFocusNow ->
            val line = video.lines[activeLineIdx]
            val total = activeOrdered.size
            currentPage = pageIdx.coerceIn(0, totalPages - 1)

            // Rebuild 10-episode range pills (1-10, 11-20, 21-30, ...)
            rangeStrip.removeAllViews()
            var selectedRangeBtn: Button? = null
            if (totalPages > 1) {
                rangeScroll.visibility = View.VISIBLE
                for (p in 0 until totalPages) {
                    val startNum = p * EPISODES_PER_PAGE + 1
                    val endNum = min(total, (p + 1) * EPISODES_PER_PAGE)
                    val label = if (startNum == endNum) "第${startNum}集" else "${startNum}-${endNum}"
                    val isCurPage = p == currentPage
                    val rBtn = TvNativeDialogKit.createPillButton(
                        a = a,
                        label = label,
                        selected = isCurPage,
                        textSizeSp = 12.5f,
                    ) {
                        if (p != currentPage) renderPage(p, 0, true)
                    }
                    rangeStrip.addView(
                        rBtn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            if (p > 0) leftMargin = a.dp(8f)
                        },
                    )
                    if (isCurPage) selectedRangeBtn = rBtn
                }
                selectedRangeBtn?.let { target ->
                    rangeScroll.post {
                        val scrollX = (target.left - a.dp(24f)).coerceAtLeast(0)
                        rangeScroll.smoothScrollTo(scrollX, 0)
                    }
                }
            } else {
                rangeScroll.visibility = View.GONE
            }

            // Rebuild 5x2 compact 16:9 grid (up to 10 episodes per page)
            cardsGrid.removeAllViews()
            val startIdx = currentPage * EPISODES_PER_PAGE
            val endIdx = min(total, startIdx + EPISODES_PER_PAGE)
            val pageCount = max(0, endIdx - startIdx)
            val playingRawIdx = resolvePlayingIndex(line)
            val cardViews = ArrayList<TvEpisodeFocusCard>(EPISODES_PER_PAGE)
            val rowsNeeded = if (pageCount > CARDS_PER_ROW) ROWS_PER_PAGE else 1

            for (rowIdx in 0 until rowsNeeded) {
                val rowLayout = LinearLayout(a).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    clipChildren = false
                    clipToPadding = false
                }
                for (colIdx in 0 until CARDS_PER_ROW) {
                    val slot = rowIdx * CARDS_PER_ROW + colIdx
                    val pos = startIdx + slot
                    if (pos < endIdx) {
                        val rawIdx = activeOrdered[pos]
                        val ep = line.episodes[rawIdx]
                        val sc = activeScraped?.episodes?.getOrNull(rawIdx)
                        val epNumLabel =
                            sc?.cleanDisplayLabel?.takeIf { it.isNotBlank() }
                                ?: ep.name?.trim()?.takeIf { it.isNotBlank() }
                                ?: "第${pos + 1}集"
                        val isPlaying = rawIdx == playingRawIdx
                        val watchStatus = when {
                            isPlaying && a.player != null -> "正在播放"
                            isPlaying -> "上次观看"
                            else -> ""
                        }
                        val card = TvEpisodeFocusCard(a, site, video, line, compactGrid = true).apply {
                            id = View.generateViewId()
                            bindEpisode(ep, sc, epNumLabel, watchStatus)
                            warmFirstRowArtwork()
                            setOnClickListener {
                                TvFocusSound.onConfirmKey(a)
                                TvDialogFocusCoordinator.safeDismiss(dlg)
                                if (a.player != null) {
                                    try {
                                        ep.media?.remove("_isoPlaylistId")
                                        ep.media?.remove("_isoPlaylistLabel")
                                    } catch (_: Exception) {
                                    }
                                    PlaybackControls.markSleepTimerInPlaceSwitch()
                                    a.changeEpisode(site, video, line, ep, 0)
                                } else {
                                    if (site != null) a.startPlaybackEpisode(site, video, line, ep) else a.openPlayer(site, video, ep)
                                }
                            }
                            // Seamless edge paging on DPAD Left / Right at page boundaries
                            setOnKeyListener { _, keyCode, event ->
                                if (event.action == KeyEvent.ACTION_DOWN) {
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                                        colIdx == CARDS_PER_ROW - 1 &&
                                        slot == pageCount - 1 &&
                                        currentPage < totalPages - 1
                                    ) {
                                        renderPage(currentPage + 1, 0, true)
                                        return@setOnKeyListener true
                                    }
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                                        slot == pageCount - 1 &&
                                        currentPage < totalPages - 1
                                    ) {
                                        renderPage(currentPage + 1, 0, true)
                                        return@setOnKeyListener true
                                    }
                                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                                        colIdx == 0 &&
                                        currentPage > 0
                                    ) {
                                        val prevCount = min(EPISODES_PER_PAGE, total - (currentPage - 1) * EPISODES_PER_PAGE)
                                        val targetInPrev = if (rowIdx == 1 && prevCount > CARDS_PER_ROW) {
                                            prevCount - 1
                                        } else {
                                            min(CARDS_PER_ROW - 1, max(0, prevCount - 1))
                                        }
                                        renderPage(currentPage - 1, targetInPrev, true)
                                        return@setOnKeyListener true
                                    }
                                }
                                false
                            }
                        }
                        rowLayout.addView(
                            card,
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                                if (colIdx > 0) leftMargin = a.dp(10f)
                            },
                        )
                        cardViews.add(card)
                    } else {
                        // Empty spacer to keep exact 1/5 column width (zero card stretch)
                        rowLayout.addView(
                            View(a),
                            LinearLayout.LayoutParams(0, 1, 1f).apply {
                                if (colIdx > 0) leftMargin = a.dp(10f)
                            },
                        )
                    }
                }
                cardsGrid.addView(
                    rowLayout,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (rowIdx > 0) topMargin = a.dp(10f)
                    },
                )
            }

            // Explicit 2D focus wiring between cards and top range/line strips
            val topNavAnchorId = selectedRangeBtn?.id
                ?: (rangeStrip.getChildAt(0)?.id)
                ?: (if (lineScroll.visibility == View.VISIBLE) lineStrip.getChildAt(0)?.id else null)
            for (ci in cardViews.indices) {
                val r = ci / CARDS_PER_ROW
                val c = ci % CARDS_PER_ROW
                if (c > 0) cardViews[ci].nextFocusLeftId = cardViews[ci - 1].id
                if (c < CARDS_PER_ROW - 1 && ci + 1 < cardViews.size) {
                    cardViews[ci].nextFocusRightId = cardViews[ci + 1].id
                }
                if (r == 0) {
                    if (topNavAnchorId != null) cardViews[ci].nextFocusUpId = topNavAnchorId
                    val belowIdx = ci + CARDS_PER_ROW
                    if (belowIdx < cardViews.size) {
                        cardViews[ci].nextFocusDownId = cardViews[belowIdx].id
                    } else if (cardViews.size > CARDS_PER_ROW) {
                        cardViews[ci].nextFocusDownId = cardViews.last().id
                    }
                } else {
                    val aboveIdx = ci - CARDS_PER_ROW
                    if (aboveIdx >= 0) cardViews[ci].nextFocusUpId = cardViews[aboveIdx].id
                }
            }
            if (cardViews.isNotEmpty()) {
                val firstCardId = cardViews[0].id
                for (i in 0 until rangeStrip.childCount) {
                    rangeStrip.getChildAt(i)?.nextFocusDownId = firstCardId
                }
            }

            val focusIdx = focusSlot.coerceIn(0, max(0, cardViews.lastIndex))
            val targetCard = cardViews.getOrNull(focusIdx)
            firstFocusTarget = targetCard
            if (requestFocusNow && targetCard != null) {
                targetCard.post {
                    if (dlg.isShowing) targetCard.requestFocus()
                }
            }
        }

        loadLine(activeLineIdx, requestFocusNow = false)

        root.addView(
            sheet,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
                leftMargin = a.dp(24f)
                rightMargin = a.dp(24f)
                bottomMargin = a.dp(18f)
            },
        )
        dlg.setContentView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        firstFocusTarget?.requestFocus()

        var initialFocusApplied = false
        fun ensureInitialFocus() {
            if (!dlg.isShowing) return
            val target = firstFocusTarget ?: return
            val cur = dlg.currentFocus
            if (!initialFocusApplied || cur == null || cur === root || cur === sheet) {
                target.requestFocus()
                initialFocusApplied = true
            }
        }
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "tv-episode-sheet")
        dlg.onWindowFocusGained = { ensureInitialFocus() }
        dlg.setOnShowListener { firstFocusTarget?.post { ensureInitialFocus() } }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
            if (hidPlayerHud && a.player != null && !a.isFinishing && !a.isDestroyed) {
                a.showControls(true)
            }
            onDismiss?.run()
        }
        dlg.window?.let { w ->
            w.setWindowAnimations(0)
            w.decorView.tag = "app-dialog"
            w.setBackgroundDrawable(ColorDrawable(0x00000000))
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = 5894
            }
        }
        TvDialogFocusCoordinator.safeShow(dlg)
        return dlg
    }
}
