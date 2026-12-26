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
 * 100% Native Android View Bottom Full-Width 4-Card 16:9 Episode Picker Sheet.
 *
 * Displays exactly 4 complete, unclipped 16:9 [TvEpisodeFocusCard] thumbnails in a single
 * horizontal row across the bottom of the TV screen, with seamless Left/Right edge paging,
 * top range pills, and multi-line switching. Zero AppDialog narrow-box clipping and zero
 * redundant bottom Close button.
 */
internal object TvNativeEpisodeSheet {
    private const val CARDS_PER_ROW = 4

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
            setOnClickListener { if (dlg.isShowing) dlg.dismiss() }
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
            setPadding(a.dp(24f), a.dp(18f), a.dp(24f), a.dp(20f))
        }

        // Top header bar: title + line info + "返回关闭"
        val titleTv = TextView(a).apply {
            text = "选集"
            textSize = 19f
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
            text = "左右键翻页 · 返回关闭"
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
                bottomMargin = a.dp(10f)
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
                bottomMargin = if (video.lines.size > 1) a.dp(8f) else 0
            },
        )

        // Range tabs row (1-4, 5-8, 9-12, ...)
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
                bottomMargin = a.dp(12f)
            },
        )

        // Single full-width horizontal row of EXACTLY 4 complete 16:9 TvEpisodeFocusCards
        val cardsRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            clipChildren = false
            clipToPadding = false
        }
        sheet.addView(
            cardsRow,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )

        var currentPage = 0
        var totalPages = 1
        var activeOrdered: List<Int> = emptyList()
        var activeScraped: TvSeriesScraper.ScrapedLine? = null
        var firstFocusTarget: View? = null

        fun resolvePlayingIndex(line: Cms.Line): Int {
            if (a.playbackControls != null && a.playbackControls!!.video === video && a.activeLine === line) {
                return a.playbackControls!!.episodeIndex()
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
            totalPages = max(1, (total + CARDS_PER_ROW - 1) / CARDS_PER_ROW)

            subtitleTv.text = if (safeLineName.isNotEmpty()) "$safeLineName · 共 $total 集" else "共 $total 集"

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
            val initPage = safePos / CARDS_PER_ROW
            val initSlot = safePos % CARDS_PER_ROW
            renderPage(initPage, initSlot, requestFocusNow)
        }

        renderPage = { pageIdx, focusSlot, requestFocusNow ->
            val line = video.lines[activeLineIdx]
            val total = activeOrdered.size
            currentPage = pageIdx.coerceIn(0, totalPages - 1)

            // Rebuild range pills (hide if only 1 page of <= 4 episodes)
            rangeStrip.removeAllViews()
            if (totalPages > 1) {
                rangeScroll.visibility = View.VISIBLE
                var selectedRangeBtn: Button? = null
                for (p in 0 until totalPages) {
                    val startNum = p * CARDS_PER_ROW + 1
                    val endNum = min(total, (p + 1) * CARDS_PER_ROW)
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

            // Rebuild 4 complete 16:9 cards
            cardsRow.removeAllViews()
            val startIdx = currentPage * CARDS_PER_ROW
            val endIdx = min(total, startIdx + CARDS_PER_ROW)
            val playingRawIdx = resolvePlayingIndex(line)
            val cardViews = ArrayList<TvEpisodeFocusCard>(CARDS_PER_ROW)

            for (slot in 0 until CARDS_PER_ROW) {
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
                    val card = TvEpisodeFocusCard(a, site, video, line).apply {
                        id = View.generateViewId()
                        bindEpisode(ep, sc, epNumLabel, watchStatus)
                        warmFirstRowArtwork()
                        setOnClickListener {
                            TvFocusSound.onConfirmKey(a)
                            if (dlg.isShowing) dlg.dismiss()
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
                        // Seamless edge paging on DPAD Left / Right
                        setOnKeyListener { _, keyCode, event ->
                            if (event.action == KeyEvent.ACTION_DOWN) {
                                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && slot == endIdx - startIdx - 1 && currentPage < totalPages - 1) {
                                    renderPage(currentPage + 1, 0, true)
                                    return@setOnKeyListener true
                                }
                                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && slot == 0 && currentPage > 0) {
                                    val prevEndCount = min(CARDS_PER_ROW, total - (currentPage - 1) * CARDS_PER_ROW)
                                    renderPage(currentPage - 1, max(0, prevEndCount - 1), true)
                                    return@setOnKeyListener true
                                }
                            }
                            false
                        }
                    }
                    cardsRow.addView(
                        card,
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (slot > 0) leftMargin = a.dp(14f)
                        },
                    )
                    cardViews.add(card)
                } else {
                    // Empty spacer to keep the remaining cards at exact 1/4 width (zero stretch!)
                    cardsRow.addView(
                        View(a),
                        LinearLayout.LayoutParams(0, 1, 1f).apply {
                            if (slot > 0) leftMargin = a.dp(14f)
                        },
                    )
                }
            }

            // Explicit horizontal focus chain between cards
            for (ci in cardViews.indices) {
                if (ci > 0) cardViews[ci].nextFocusLeftId = cardViews[ci - 1].id
                if (ci < cardViews.lastIndex) cardViews[ci].nextFocusRightId = cardViews[ci + 1].id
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
                leftMargin = a.dp(28f)
                rightMargin = a.dp(28f)
                bottomMargin = a.dp(22f)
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
            if (hidPlayerHud && a.player != null && !a.isFinishing) {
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
        dlg.show()
        return dlg
    }
}
