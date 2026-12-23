// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import java.util.ArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * TV & D-pad friendly manual danmaku search dialog for long/decorated PanSou cloud filenames.
 * Searches `/api/v2/search/anime` directly, lets users pick anime -> episode cleanly using two
 * independent [TvScrollView] columns with persistent selected-anime highlight, and attaches a
 * QR phone-input button beside the query field.
 */
internal object TvDanmuSearchDialog {
    fun interface SelectionCallback {
        fun onEpisodeSelected(candidate: DanmuProvider.Candidate)
    }

    @JvmStatic
    fun computePaneHeightPx(a: MainActivity): Int {
        return KinoDanmuSearchDialogUiSupport.computePaneHeightPx(a)
    }

    @JvmStatic
    fun show(
        a: MainActivity?,
        provider: DandanplayProvider?,
        rawTitle: String?,
        episodeName: String?,
        currentEpisodeNumber: Int,
        callback: SelectionCallback?
    ): Dialog? {
        if (a == null || provider == null) return null
        if (provider.configuredOrigins.isEmpty()) {
            a.toast("尚未配置弹幕服务源，请先在「弹幕偏好设置」中填写服务地址")
            return null
        }
        if (a.isTvDevice()) {
            return com.poixtig.kino.compose.KinoComposePlaybackToolModals.showDanmuSearch(
                a = a,
                provider = provider,
                rawTitle = rawTitle,
                episodeName = episodeName,
                callback = callback,
            )
        }

        val defaultQuery = TvSeriesScraper.cleanNetdiskDanmuQuery(rawTitle, episodeName)

        val root = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = ViewGroup.LayoutParams(-1, -2)
        }

        val searchRow = a.row().apply {
            clipChildren = false
            clipToPadding = false
            gravity = Gravity.CENTER_VERTICAL
        }

        val input = EditText(a).apply {
            isSingleLine = true
            setText(defaultQuery)
            if (defaultQuery.isNotEmpty()) setSelection(defaultQuery.length)
            setTextColor(MainActivity.WHITE)
            setHintTextColor(0x88ffffff.toInt())
            hint = "输入剧名（支持网盘加长文件名自动精简）"
            textSize = 13.5f
            minHeight = a.dp(42f)
            minimumHeight = a.dp(42f)
            setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            background = a.bg(0x28ffffff, 10f)
        }

        val animeHits = ArrayList<DanmuProvider.AnimeHit>()
        val animeLabels = ArrayList<String>()
        val epHits = ArrayList<DanmuProvider.Candidate>()
        val epLabels = ArrayList<String>()
        val animeRowViews = ArrayList<TextView>()
        val epRowViews = ArrayList<TextView>()
        var selectedAnimeIndex = -1
        var matchedEpisodeIndex = -1
        val searchSeq = AtomicInteger(0)
        val episodeSeq = AtomicInteger(0)
        var activeSearchToken: DanmuProvider.CancellationToken? = null
        var activeEpisodeToken: DanmuProvider.CancellationToken? = null

        val statusLabel =
            a.text(
                if (defaultQuery.isEmpty()) {
                    "请输入影片或番剧关键词后点击「搜索」（右侧支持手机扫码输入）"
                } else {
                    "已自动清理网盘关键词，按「搜索」可修改片名并选择剧集"
                },
                12f,
                MainActivity.MUTED
            )
        statusLabel.setPadding(0, a.dp(8f), 0, a.dp(6f))

        val animeScroll = TvScrollView(a)
        val epScroll = TvScrollView(a)
        stylePaneScroll(a, animeScroll)
        stylePaneScroll(a, epScroll)

        val animeRows = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        animeScroll.addView(animeRows, FrameLayout.LayoutParams(-1, -2))

        val epRows = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        epScroll.addView(epRows, FrameLayout.LayoutParams(-1, -2))

        var dialogHolder: Dialog? = null

        fun refreshAnimeStyles() {
            for (i in animeRowViews.indices) {
                val tv = animeRowViews[i]
                val baseLabel = if (i < animeLabels.size) animeLabels[i] else ""
                applyAnimeRowStyle(a, tv, tv.hasFocus(), i == selectedAnimeIndex, baseLabel)
            }
        }

        fun renderEpisodeRows() {
            epRows.removeAllViews()
            epRowViews.clear()
            for (i in epHits.indices) {
                val pos = i
                val baseLabel = if (i < epLabels.size) epLabels[i] else ""
                val isMatched = i == matchedEpisodeIndex
                val row = TextView(a).apply {
                    id = View.generateViewId()
                    isFocusable = true
                    isFocusableInTouchMode = false
                    isClickable = true
                    textSize = 13f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(a.dp(10f), a.dp(8f), a.dp(10f), a.dp(8f))
                }
                UiCompat.setDefaultFocusHighlightEnabled(row, false)
                applyEpisodeRowStyle(a, row, false, isMatched, baseLabel)
                row.setOnFocusChangeListener { _, hasFocus ->
                    applyEpisodeRowStyle(a, row, hasFocus, isMatched, baseLabel)
                }
                row.setOnClickListener {
                    if (pos < 0 || pos >= epHits.size) return@setOnClickListener
                    val chosen = epHits[pos]
                    activeSearchToken?.cancel()
                    activeEpisodeToken?.cancel()
                    dialogHolder?.dismiss()
                    callback?.onEpisodeSelected(chosen)
                }
                row.setOnKeyListener { _, keyCode, event ->
                    if (event != null &&
                        event.action == KeyEvent.ACTION_DOWN &&
                        keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
                        animeRowViews.isNotEmpty()
                    ) {
                        val targetIdx =
                            if (selectedAnimeIndex >= 0 && selectedAnimeIndex < animeRowViews.size) {
                                selectedAnimeIndex
                            } else {
                                0
                            }
                        val target = animeRowViews[targetIdx]
                        target.requestFocus()
                        animeScroll.reveal(target)
                        true
                    } else {
                        false
                    }
                }
                val rlp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(4f) }
                epRows.addView(row, rlp)
                epRowViews.add(row)
            }
        }

        fun loadEpisodesForIndex(idx: Int) {
            if (idx < 0 || idx >= animeHits.size) return
            selectedAnimeIndex = idx
            refreshAnimeStyles()
            val hit = animeHits[idx]
            val epTicket = episodeSeq.incrementAndGet()
            activeEpisodeToken?.cancel()
            val token = DanmuProvider.CancellationToken()
            activeEpisodeToken = token
            epHits.clear()
            epLabels.clear()
            matchedEpisodeIndex = -1
            renderEpisodeRows()
            statusLabel.text = "正在读取「${hit.animeTitle}」分集弹幕列表…"
            a.worker.execute {
                try {
                    val eps = provider.listEpisodes(hit.sourceOrigin, hit.animeId, token)
                    a.ui.post {
                        if (a.isFinishing ||
                            a.isDestroyed ||
                            epTicket != episodeSeq.get() ||
                            token.isCancelled()
                        ) {
                            return@post
                        }
                        epHits.clear()
                        epLabels.clear()
                        var selectPos = -1
                        if (eps != null) {
                            for (i in eps.indices) {
                                val c = eps[i] ?: continue
                                epHits.add(c)
                                val label =
                                    if (c.episodeTitle.isEmpty()) "第${i + 1}集" else c.episodeTitle
                                epLabels.add(label)
                                if (selectPos < 0 && currentEpisodeNumber > 0) {
                                    val parsed =
                                        DandanplayProvider.extractEpisodeNum(c.episodeTitle)
                                    if (parsed == currentEpisodeNumber) {
                                        selectPos = epHits.size - 1
                                    }
                                }
                            }
                        }
                        matchedEpisodeIndex = selectPos
                        renderEpisodeRows()
                        if (epHits.isEmpty()) {
                            statusLabel.text = "「${hit.animeTitle}」暂无可用分集弹幕"
                        } else {
                            statusLabel.text =
                                "已列出「${hit.animeTitle}」共 ${epHits.size} 集 · 确认选择即可加载弹幕"
                            if (selectPos >= 0 && selectPos < epRowViews.size) {
                                val matchedView = epRowViews[selectPos]
                                epScroll.post { epScroll.reveal(matchedView) }
                            }
                        }
                    }
                } catch (err: Exception) {
                    a.ui.post {
                        if (a.isFinishing ||
                            a.isDestroyed ||
                            epTicket != episodeSeq.get() ||
                            token.isCancelled()
                        ) {
                            return@post
                        }
                        statusLabel.text = "读取分集失败：${a.message(err)}"
                    }
                }
            }
        }

        fun renderAnimeRows() {
            animeRows.removeAllViews()
            animeRowViews.clear()
            for (i in animeHits.indices) {
                val pos = i
                val baseLabel = if (i < animeLabels.size) animeLabels[i] else ""
                val row = TextView(a).apply {
                    id = View.generateViewId()
                    isFocusable = true
                    isFocusableInTouchMode = false
                    isClickable = true
                    textSize = 13f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(a.dp(10f), a.dp(8f), a.dp(10f), a.dp(8f))
                }
                UiCompat.setDefaultFocusHighlightEnabled(row, false)
                applyAnimeRowStyle(a, row, false, pos == selectedAnimeIndex, baseLabel)
                row.setOnFocusChangeListener { _, hasFocus ->
                    applyAnimeRowStyle(a, row, hasFocus, pos == selectedAnimeIndex, baseLabel)
                }
                row.setOnClickListener { loadEpisodesForIndex(pos) }
                row.setOnKeyListener { _, keyCode, event ->
                    if (event != null &&
                        event.action == KeyEvent.ACTION_DOWN &&
                        keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                        epRowViews.isNotEmpty()
                    ) {
                        val targetIdx =
                            if (matchedEpisodeIndex >= 0 && matchedEpisodeIndex < epRowViews.size) {
                                matchedEpisodeIndex
                            } else {
                                0
                            }
                        val target = epRowViews[targetIdx]
                        target.requestFocus()
                        epScroll.reveal(target)
                        true
                    } else {
                        false
                    }
                }
                val rlp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(4f) }
                animeRows.addView(row, rlp)
                animeRowViews.add(row)
            }
        }

        val runSearch = Runnable {
            val rawQ = input.text?.toString()?.trim() ?: ""
            val q = if (rawQ.isEmpty()) defaultQuery else rawQ
            if (q.isEmpty()) {
                statusLabel.text = "请先输入搜索关键词"
                return@Runnable
            }
            val ticket = searchSeq.incrementAndGet()
            episodeSeq.incrementAndGet()
            activeSearchToken?.cancel()
            activeEpisodeToken?.cancel()
            val token = DanmuProvider.CancellationToken()
            activeSearchToken = token
            animeHits.clear()
            animeLabels.clear()
            epHits.clear()
            epLabels.clear()
            selectedAnimeIndex = -1
            matchedEpisodeIndex = -1
            renderAnimeRows()
            renderEpisodeRows()
            statusLabel.text = "正在搜索弹幕库「$q」…"
            a.worker.execute {
                try {
                    val hits = provider.searchAnimes(q, token)
                    a.ui.post {
                        if (a.isFinishing ||
                            a.isDestroyed ||
                            ticket != searchSeq.get() ||
                            token.isCancelled()
                        ) {
                            return@post
                        }
                        animeHits.clear()
                        animeLabels.clear()
                        if (hits != null) {
                            for (h in hits) {
                                if (h == null) continue
                                animeHits.add(h)
                                val sb = StringBuilder(h.animeTitle)
                                if (h.typeDescription.isNotEmpty()) {
                                    sb.append(" · ").append(h.typeDescription)
                                }
                                if (h.episodeCount > 0) {
                                    sb.append(" (").append(h.episodeCount).append("集)")
                                }
                                animeLabels.add(sb.toString())
                            }
                        }
                        renderAnimeRows()
                        if (animeHits.isEmpty()) {
                            statusLabel.text = "未搜到「$q」，请尝试缩短关键词或去掉年份后重试"
                        } else {
                            statusLabel.text =
                                "找到 ${animeHits.size} 个匹配作品，请点击左侧作品查看分集"
                            if (animeRowViews.isNotEmpty()) {
                                animeRowViews[0].requestFocus()
                            }
                            loadEpisodesForIndex(0)
                        }
                    }
                } catch (err: Exception) {
                    a.ui.post {
                        if (a.isFinishing ||
                            a.isDestroyed ||
                            ticket != searchSeq.get() ||
                            token.isCancelled()
                        ) {
                            return@post
                        }
                        statusLabel.text = "搜索弹幕失败：${a.message(err)}"
                    }
                }
            }
        }

        val wrappedInput =
            TvQrInputHelper.wrap(a, input, "搜索弹幕剧名", false, false, false, runSearch)
        searchRow.addView(wrappedInput, LinearLayout.LayoutParams(0, -2, 1f))

        val searchBtn = a.button("搜索", "danmu-manual-search-btn", runSearch).apply {
            minHeight = a.dp(42f)
            minimumHeight = a.dp(42f)
        }
        val btnLp = LinearLayout.LayoutParams(-2, a.dp(42f)).apply { leftMargin = a.dp(8f) }
        searchRow.addView(searchBtn, btnLp)
        root.addView(searchRow, LinearLayout.LayoutParams(-1, -2))
        root.addView(statusLabel, LinearLayout.LayoutParams(-1, -2))

        val paneH = computePaneHeightPx(a)
        val panes = a.row().apply {
            clipChildren = false
            clipToPadding = false
        }
        val leftLp = LinearLayout.LayoutParams(0, paneH, 1f)
        val rightLp = LinearLayout.LayoutParams(0, paneH, 1.05f).apply { leftMargin = a.dp(10f) }
        panes.addView(animeScroll, leftLp)
        panes.addView(epScroll, rightLp)
        root.addView(panes, LinearLayout.LayoutParams(-1, -2))

        val dlg =
            AppDialog.Builder(a)
                .setTitle("手动搜索匹配弹幕")
                .setWide(true)
                .setDisableContentScroll(true)
                .setView(root)
                .setNegativeButton("关闭", null)
                .show()
        dlg.setOnDismissListener {
            searchSeq.incrementAndGet()
            episodeSeq.incrementAndGet()
            activeSearchToken?.cancel()
            activeEpisodeToken?.cancel()
            TvQrInputHelper.dismissActive()
        }
        dialogHolder = dlg

        if (defaultQuery.isNotEmpty()) {
            searchBtn.post(runSearch)
        } else {
            input.post { input.requestFocus() }
        }
        return dlg
    }

    private fun stylePaneScroll(a: MainActivity, sv: TvScrollView) {
        KinoDanmuSearchDialogUiSupport.stylePaneScroll(a, sv)
    }

    @JvmStatic
    fun applyAnimeRowStyle(
        a: MainActivity,
        tv: TextView,
        focused: Boolean,
        selected: Boolean,
        baseLabel: String
    ) {
        KinoDanmuSearchDialogUiSupport.applyAnimeRowStyle(a, tv, focused, selected, baseLabel)
    }

    private fun applyEpisodeRowStyle(
        a: MainActivity,
        tv: TextView,
        focused: Boolean,
        isPreMatched: Boolean,
        baseLabel: String
    ) {
        KinoDanmuSearchDialogUiSupport.applyEpisodeRowStyle(a, tv, focused, isPreMatched, baseLabel)
    }
}
