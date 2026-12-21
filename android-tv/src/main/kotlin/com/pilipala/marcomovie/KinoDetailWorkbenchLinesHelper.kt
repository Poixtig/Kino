// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout

/**
 * Tier-2 line rendering, in-place line selection, pending-link retry actions,
 * episode tag matching, and null-safe horizontal focus-row wiring extracted from
 * [TvV17DetailScreen].
 */
internal object KinoDetailWorkbenchLinesHelper {

    @JvmStatic
    fun refreshedEpisodeTag(
        previousSite: Cms.Site?,
        previous: Cms.Video?,
        oldLine: Cms.Line?,
        focused: Cms.Episode?,
        nextSite: Cms.Site?,
        next: Cms.Video?
    ): String? {
        if (previousSite == null ||
            nextSite == null ||
            previous == null ||
            next == null ||
            oldLine == null ||
            focused == null
        ) {
            return null
        }
        if (previousSite !== nextSite &&
            (previousSite.key.isNullOrEmpty() || previousSite.key != nextSite.key)
        ) {
            return null
        }
        if (previous !== next &&
            (previous.id.isNullOrEmpty() || previous.id != next.id)
        ) {
            return null
        }
        val nextLines = next.lines ?: return null
        for (line in nextLines) {
            if (line == null || line.name != oldLine.name) continue
            val episodes = line.episodes ?: continue
            val prefix = "episode:${line.name ?: ""}:"
            var labelMatches = 0
            var labelIndex = -1
            for (i in episodes.indices) {
                val episode = episodes[i]
                if (episode === focused) return "$prefix$i"
                if (episode == null || focused.name != episode.name) continue
                if (!focused.url.isNullOrEmpty() && focused.url == episode.url) {
                    return "$prefix$i"
                }
                labelMatches++
                labelIndex = i
            }
            if (labelMatches != 1 || focused.name.isNullOrEmpty()) return null
            val oldEpisodes = oldLine.episodes
            if (oldEpisodes != null) {
                for (old in oldEpisodes) {
                    if (old != null && old !== focused && focused.name == old.name) return null
                }
            }
            return "$prefix$labelIndex"
        }
        return null
    }

    @JvmStatic
    fun updateTier2LineSelectionInPlace(s: TvV17DetailScreen) {
        val host = s.host ?: return
        val activeTag = "detail-line:${s.activeInlineLineIdx}"
        for (i in s.tier2Buttons.indices) {
            val btn = s.tier2Buttons[i] ?: continue
            val sel = activeTag == btn.tag || (btn.tag == null && i == s.activeInlineLineIdx)
            btn.isSelected = sel
            val curText = btn.text
            if (curText != null) {
                val txt = curText.toString()
                if (sel && !txt.startsWith("● ")) {
                    btn.text = "● $txt"
                } else if (!sel && txt.startsWith("● ")) {
                    btn.text = txt.substring(2)
                }
            }
            DetailScreen.styleAppleShelfPill(host, btn, btn.hasFocus(), sel)
            if (sel) s.lastFocusedTier2Id = btn.id
        }
    }

    @JvmStatic
    fun renderTier2Lines(s: TvV17DetailScreen) {
        val host = s.host ?: return
        s.tier2Row.removeAllViews()
        s.tier2Buttons.clear()
        val video = s.video
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            s.tier2Section.visibility = View.GONE
            return
        }
        s.tier2Section.visibility = View.VISIBLE
        s.tier2CountView.text = "共 ${video.lines.size} 条"
        s.preferredLineBtn.visibility = if (video.lines.size > 1) View.VISIBLE else View.GONE

        s.lastFocusedTier2Id = View.NO_ID
        for (n in video.lines.indices) {
            val index = n
            val line = video.lines[n] ?: continue
            val selected = n == s.activeInlineLineIdx
            var cleanName = TvSeriesScraper.cleanLineDisplayName(line.name)
            if (cleanName.isEmpty()) cleanName = "线路 ${n + 1}"
            val lineBadges = MediaBadgeView.extractForLineOnly(host, line, null)
            val spec = MediaBadges.formatDotJoined(lineBadges, MediaBadgeView.LINE_PICKER_MAX_BADGES)
            val epCount = line.episodes?.size ?: 0
            val label = StringBuilder()
            if (selected) label.append("● ")
            label.append(cleanName)
            if (spec.isNotEmpty()) label.append(" · ").append(spec)
            if (epCount > 0) label.append(" · ").append(epCount).append("集")

            val choice = host.button(
                label.toString(),
                "detail-line:$n"
            ) { selectInlineLine(s, index, 0, false, "detail-line:$index") }
            choice.id = View.generateViewId()
            choice.isSelected = selected
            choice.isSingleLine = true
            choice.ellipsize = TextUtils.TruncateAt.END
            choice.minWidth = 0
            choice.minimumWidth = 0
            choice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            val h38 = host.dp(38f)
            choice.minHeight = h38
            choice.minimumHeight = h38
            DetailScreen.styleAppleShelfPill(host, choice, false, selected)
            choice.setOnKeyListener { v, keyCode, event ->
                FocusMotion.key(host, v, keyCode, event)
                if (event.action == KeyEvent.ACTION_DOWN &&
                    (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)
                ) {
                    s.lastTier2HorizontalDpadTime = SystemClock.uptimeMillis()
                }
                false
            }
            choice.setOnFocusChangeListener { _, focus ->
                if (focus) {
                    s.lastFocusedTier2Id = choice.id
                    s.ensureHorizontalReveal(s.tier2Scroll, choice)
                }
                DetailScreen.styleAppleShelfPill(host, choice, focus, choice.isSelected)
                if (focus &&
                    host.isTvDevice() &&
                    index != s.activeInlineLineIdx &&
                    SystemClock.uptimeMillis() - s.lastTier2HorizontalDpadTime < 350L
                ) {
                    choice.postDelayed(
                        {
                            if (!host.isFinishing &&
                                !host.isDestroyed &&
                                choice.hasFocus() &&
                                UiCompat.isAttached(choice) &&
                                index != s.activeInlineLineIdx
                            ) {
                                selectInlineLine(s, index, 0, true, "detail-line:$index")
                            }
                        },
                        180L
                    )
                }
            }
            val lp = LinearLayout.LayoutParams(-2, h38)
            if (s.tier2Buttons.isNotEmpty()) lp.leftMargin = host.dp(10f)
            s.tier2Row.addView(choice, lp)
            s.tier2Buttons.add(choice)
            if (selected) s.lastFocusedTier2Id = choice.id
        }
    }

    @JvmStatic
    fun selectInlineLine(
        s: TvV17DetailScreen,
        lineIndex: Int,
        page: Int,
        keepLineFocus: Boolean,
        focusTag: String?
    ) {
        val host = s.host ?: return
        val video = s.video
        if (video == null || video.lines == null || video.lines.isEmpty()) return
        s.activeInlineLineIdx = lineIndex.coerceIn(0, video.lines.size - 1)
        s.activeInlinePage = maxOf(0, page)
        val line = video.lines[s.activeInlineLineIdx]
        val safeLineName = line?.name ?: ""
        val epCount = line?.episodes?.size ?: 0
        if (host.current != null) {
            host.current!!.selection.select(
                safeLineName,
                EpisodeSelection.boundPage(s.activeInlinePage, epCount),
                epCount
            )
        }
        // Update line caption/badges ONLY — never overwrite detail-play resume listener!
        if (s.currentBookmark == null && line != null && !line.episodes.isNullOrEmpty()) {
            val cap = TvV17DetailScreen.formatEpisodeFileCaption(line, line.episodes[0])
            s.episodeFileView.text = cap
            s.episodeFileView.visibility = if (cap.isEmpty()) View.GONE else View.VISIBLE
        }
        val prevSuppress = s.suppressBackScrollOnFocus
        s.suppressBackScrollOnFocus = true
        try {
            s.rebuildNameplateBadges()
            val updatedInPlace = keepLineFocus &&
                s.tier2Buttons.isNotEmpty() &&
                s.tier2Row.findViewWithTag<View>("detail-line:${s.activeInlineLineIdx}") != null
            if (updatedInPlace) {
                updateTier2LineSelectionInPlace(s)
            } else {
                renderTier2Lines(s)
            }
            s.renderTier3Episodes(
                if (keepLineFocus) "detail-line:${s.activeInlineLineIdx}" else focusTag
            )
            s.invokeWireWorkbenchFocusLinks()
            if (keepLineFocus) {
                if (!updatedInPlace) {
                    val next = s.tier2Row.findViewWithTag<View>("detail-line:${s.activeInlineLineIdx}")
                    next?.requestFocus()
                }
            } else if (focusTag != null) {
                val next = s.workbenchHost.findViewWithTag<View>(focusTag)
                next?.requestFocus()
            }
        } finally {
            s.suppressBackScrollOnFocus = prevSuppress
        }
        s.onLineStateChanged?.run()
    }

    @JvmStatic
    fun renderPendingLinkActions(s: TvV17DetailScreen) {
        s.tier3CountView.text = "该线路待补链"
        addPendingLinkAction(s, "重试本源", "episode-pending-retry") { retryPendingSource(s) }
        addPendingLinkAction(s, "找其它片源", "episode-pending-find") {
            s.allSourceSearchAction?.run()
        }
    }

    private fun addPendingLinkAction(
        s: TvV17DetailScreen,
        text: String,
        tag: String,
        onClick: Runnable
    ) {
        val host = s.host ?: return
        val button = DetailScreen.makeCompactShelfAction(host, text, tag, false, onClick)
        button.id = View.generateViewId()
        button.setOnFocusChangeListener { _, focus ->
            if (focus) s.ensureHorizontalReveal(s.tier3ControlScroll, button)
            DetailScreen.styleAppleShelfPill(host, button, focus, false)
        }
        val params = LinearLayout.LayoutParams(-2, host.dp(34f))
        if (s.tier3ControlButtons.isNotEmpty()) params.leftMargin = host.dp(8f)
        s.tier3ControlStrip.addView(button, params)
        s.tier3ControlButtons.add(button)
    }

    @JvmStatic
    fun retryPendingSource(s: TvV17DetailScreen) {
        val host = s.host ?: return
        val requestedSite = s.site
        val requestedVideo = s.video
        if (s.pendingRetryBusy ||
            requestedSite == null ||
            requestedVideo == null ||
            requestedVideo.id.isNullOrBlank()
        ) {
            return
        }
        s.pendingRetryBusy = true
        s.setSourceLoading("正在重新读取本源…")
        SourceController.loadDetail(
            host,
            requestedSite,
            requestedVideo.id,
            { next ->
                s.pendingRetryBusy = false
                if (host.isFinishing ||
                    host.isDestroyed ||
                    s.site !== requestedSite ||
                    s.video !== requestedVideo ||
                    !UiCompat.isAttached(s.view)
                ) {
                    return@loadDetail
                }
                if (next == null) {
                    s.setSourceFailure("本源没有返回剧集，可以重试或查找其它片源")
                    return@loadDetail
                }
                host.open(
                    MainActivity.Screen { host.detail(requestedSite, requestedVideo, next) },
                    false
                )
            },
            {
                s.pendingRetryBusy = false
                if (!host.isFinishing &&
                    !host.isDestroyed &&
                    s.site === requestedSite &&
                    s.video === requestedVideo &&
                    UiCompat.isAttached(s.view)
                ) {
                    s.setSourceFailure("本源暂时无法刷新，可以重试或查找其它片源")
                }
            },
            true
        )
    }

    @JvmStatic
    fun wireHorizontalRow(row: List<Button?>?, upId: Int, downId: Int) {
        if (row.isNullOrEmpty()) return
        val valid = row.filterNotNull()
        for (i in valid.indices) {
            val b = valid[i]
            b.nextFocusLeftId = if (i == 0) b.id else valid[i - 1].id
            b.nextFocusRightId = if (i == valid.lastIndex) b.id else valid[i + 1].id
            b.nextFocusUpId = if (upId != View.NO_ID) upId else b.id
            b.nextFocusDownId = if (downId != View.NO_ID) downId else b.id
        }
    }
}
