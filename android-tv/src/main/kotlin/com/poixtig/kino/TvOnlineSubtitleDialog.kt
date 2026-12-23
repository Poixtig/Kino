// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.Locale
import kotlin.math.min

/**
 * TMDB-scrape-style online subtitle search, multi-provider filtering, 1-click best-match,
 * phone QR file upload, and instant session-cached switching modal for Kino TV.
 *
 * Uses Kino's monochrome frosted liquid glass aesthetic (zero pictorial emojis, crisp white
 * focus ring, D-pad friendly navigation).
 */
internal object TvOnlineSubtitleDialog {
    interface Callback {
        fun onMounted(
            picked: KinoOnlineSubtitleClient.Result,
            localUri: Uri,
            mime: String,
            fromPhoneUpload: Boolean
        )

        fun onClearSaved()
    }

    private class CachedSession(
        val query: String,
        val results: List<KinoOnlineSubtitleClient.Result>
    )

    // Small bounded in-memory cache so reopening the dialog on the same video is instant (0ms).
    private val SESSION_CACHE: MutableMap<String, CachedSession> =
        object : LinkedHashMap<String, CachedSession>(8, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CachedSession>
            ): Boolean = size > 12
        }

    @JvmStatic
    fun show(
        a: MainActivity?,
        videoCacheKey: String?,
        initialQuery: String?,
        quickQueries: List<String>?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        currentSaved: SubtitlePreferenceStore.ExternalBinding?,
        callback: Callback?
    ) {
        if (a == null || a.isFinishing || a.isDestroyed) return

        val cacheKey = videoCacheKey?.trim() ?: ""
        val cached = if (cacheKey.isEmpty()) {
            null
        } else {
            synchronized(SESSION_CACHE) { SESSION_CACHE[cacheKey] }
        }
        val defaultQuery = if (cached != null && cached.query.isNotEmpty()) {
            cached.query
        } else {
            initialQuery?.trim() ?: ""
        }
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposePlaybackToolModals.showOnlineSubtitle(
                a = a,
                initialQuery = defaultQuery,
                quickQueries = quickQueries,
                imdbId = imdbId,
                season = season,
                episode = episode,
                videoDurationMs = videoDurationMs,
                currentSaved = currentSaved,
                callback = callback,
            )
            return
        }

        val root = a.vertical()
        root.layoutParams = LinearLayout.LayoutParams(-1, -2)
        root.setPadding(a.dp(4f), a.dp(2f), a.dp(4f), a.dp(4f))

        var dlgRef: AppDialog? = null
        var downloading = false
        val statusTv = a.text("准备搜索在线字幕…", 12.5f, 0xffc7cdd8.toInt())
        statusTv.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))

        // 1. Search input row (with QR keyword input + phone local subtitle upload)
        val searchRow = a.row()
        searchRow.gravity = Gravity.CENTER_VERTICAL
        val input = EditText(a).apply {
            setSingleLine(true)
            setText(defaultQuery)
            hint = "输入片名关键词，或点右侧扫码从手机传字幕"
            setTextColor(MainActivity.WHITE)
            setHintTextColor(0x88ffffff.toInt())
            textSize = 14f
            setPadding(a.dp(14f), a.dp(9f), a.dp(14f), a.dp(9f))
            background = a.bg(TvDesignTokens.SURFACE_GLASS_LOW, 12f).apply {
                setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
            }
        }
        val inLp = LinearLayout.LayoutParams(0, -2, 1f).apply {
            rightMargin = a.dp(10f)
        }

        val uploadListener = RemoteInputServer.FileListener { fileName, data ->
            val savedUri = KinoOnlineSubtitleClient.saveUploadedSubtitle(a, fileName, data)
            val lowerName = fileName?.lowercase(Locale.ROOT) ?: ""
            val ext = when {
                lowerName.endsWith(".ass") -> "ass"
                lowerName.endsWith(".vtt") -> "vtt"
                else -> "srt"
            }
            val mime = KinoOnlineSubtitleClient.mimeForFormat(ext)
            val cleanName = if (fileName.isNullOrBlank()) "手机上传字幕.$ext" else fileName.trim()
            val uploaded = KinoOnlineSubtitleClient.Result(
                cleanName,
                "手机上传",
                KinoOnlineSubtitleClient.LANG_ALL,
                ext,
                "",
                "手机上传",
                0L,
                999
            )
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                dlgRef?.dismiss()
                callback?.onMounted(uploaded, savedUri, mime, true)
            }
            "已上传并挂载字幕：$cleanName"
        }

        searchRow.addView(
            TvQrInputHelper.wrapWithFileUpload(
                a,
                input,
                "在线字幕搜索或手机上传",
                false,
                ".srt,.ass,.ssa,.vtt,.zip",
                "可输入片名关键词，或直接上传本地 .srt / .ass / .vtt / .zip 字幕文件",
                uploadListener,
                null
            ),
            inLp
        )

        val searchBtn = makeActionChip(a, "搜索", true)
        searchBtn.setPadding(a.dp(16f), a.dp(9f), a.dp(16f), a.dp(9f))
        searchRow.addView(searchBtn, LinearLayout.LayoutParams(-2, -2))
        root.addView(searchRow, LinearLayout.LayoutParams(-1, -2))

        // State holders
        var activeProvider = KinoOnlineSubtitleClient.PROVIDER_ALL
        var activeLang = KinoOnlineSubtitleClient.LANG_ALL
        var searchSeq = 0
        val allResults = ArrayList<KinoOnlineSubtitleClient.Result>()
        val listContainer = a.vertical()
        var renderListRef: (() -> Unit)? = null
        var executeSearchRef: (() -> Unit)? = null

        // 2. Quick keyword chips + 1-click actions row
        val quickScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val actionRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(2f), a.dp(6f), a.dp(2f), a.dp(4f))
        }

        val smartPickBtn = makeActionChip(a, "一键匹配最佳", true)
        actionRow.addView(smartPickBtn, chipLp(a, 0))

        val refreshBtn = makeActionChip(a, "重新搜索", false)
        actionRow.addView(refreshBtn, chipLp(a, 6))

        if (currentSaved != null) {
            val clearBtn = makeActionChip(a, "清除本片记忆", false)
            clearBtn.setOnClickListener {
                dlgRef?.dismiss()
                callback?.onClearSaved()
            }
            actionRow.addView(clearBtn, chipLp(a, 6))
        }

        val savedStats = KinoOnlineSubtitleClient.savedSubtitleSummary(a)
        if (savedStats.isNotEmpty()) {
            val pruneBtn = makeActionChip(a, "清理缓存($savedStats)", false)
            pruneBtn.setOnClickListener {
                val keep = currentSaved?.localPath ?: ""
                val removed = KinoOnlineSubtitleClient.clearSavedSubtitleFiles(a, keep)
                pruneBtn.visibility = View.GONE
                statusTv.text = if (removed > 0) {
                    "已清理 $removed 份本地旧字幕缓存（保留当前挂载字幕）"
                } else {
                    "没有可清理的旧字幕缓存"
                }
            }
            actionRow.addView(pruneBtn, chipLp(a, 6))
        }

        if (!quickQueries.isNullOrEmpty()) {
            val count = min(quickQueries.size, 4)
            for (i in 0 until count) {
                val qChip = quickQueries[i]
                if (qChip.isBlank()) continue
                val label = if (qChip.length > 14) "${qChip.substring(0, 13)}…" else qChip
                val qb = makeActionChip(a, "搜: $label", false)
                qb.setOnClickListener {
                    input.setText(qChip)
                    executeSearchRef?.invoke()
                }
                actionRow.addView(qb, chipLp(a, 6))
            }
        }
        quickScroll.addView(actionRow)
        root.addView(quickScroll, LinearLayout.LayoutParams(-1, -2))

        // 3. Provider filter pills row
        val providerSpecs = arrayOf(
            arrayOf(KinoOnlineSubtitleClient.PROVIDER_ALL, "全部来源"),
            arrayOf(KinoOnlineSubtitleClient.PROVIDER_XUNLEI, "迅雷"),
            arrayOf(KinoOnlineSubtitleClient.PROVIDER_OPENSUB, "OpenSub"),
            arrayOf(KinoOnlineSubtitleClient.PROVIDER_SUBCAT, "SubtitleCat"),
            arrayOf(KinoOnlineSubtitleClient.PROVIDER_YIFY, "YIFY")
        )
        val providerButtons = ArrayList<Button>()
        val provScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val provRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(2f), a.dp(3f), a.dp(2f), a.dp(3f))
        }

        // 4. Language filter pills row
        val langSpecs = arrayOf(
            arrayOf(KinoOnlineSubtitleClient.LANG_ALL, "全部语言"),
            arrayOf(KinoOnlineSubtitleClient.LANG_CHS, "简体"),
            arrayOf(KinoOnlineSubtitleClient.LANG_CHT, "繁体"),
            arrayOf(KinoOnlineSubtitleClient.LANG_BILINGUAL, "双语"),
            arrayOf(KinoOnlineSubtitleClient.LANG_ENG, "英文")
        )
        val langButtons = ArrayList<Button>()
        val langScroll = HorizontalScrollView(a).apply { isHorizontalScrollBarEnabled = false }
        val langRow = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(2f), a.dp(3f), a.dp(2f), a.dp(4f))
        }

        val updatePillStyles: () -> Unit = {
            for (i in providerButtons.indices) {
                val key = providerSpecs[i][0]
                val cnt = if (KinoOnlineSubtitleClient.PROVIDER_ALL == key) {
                    allResults.size
                } else {
                    var c = 0
                    for (r in allResults) {
                        if (key == r.provider) c++
                    }
                    c
                }
                val b = providerButtons[i]
                b.text = if (cnt > 0) "${providerSpecs[i][1]} $cnt" else providerSpecs[i][1]
                stylePill(a, b, key == activeProvider, b.hasFocus())
            }
            for (i in langButtons.indices) {
                val sel = langSpecs[i][0] == activeLang
                val b = langButtons[i]
                stylePill(a, b, sel, b.hasFocus())
            }
        }

        for (i in providerSpecs.indices) {
            val key = providerSpecs[i][0]
            val b = makeFilterPill(a, providerSpecs[i][1])
            b.setOnFocusChangeListener { _, _ -> updatePillStyles() }
            b.setOnClickListener {
                activeProvider = key
                updatePillStyles()
                renderListRef?.invoke()
            }
            providerButtons.add(b)
            provRow.addView(b, chipLp(a, if (i == 0) 0 else 6))
        }
        provScroll.addView(provRow)
        root.addView(provScroll, LinearLayout.LayoutParams(-1, -2))

        for (i in langSpecs.indices) {
            val key = langSpecs[i][0]
            val b = makeFilterPill(a, langSpecs[i][1])
            b.setOnFocusChangeListener { _, _ -> updatePillStyles() }
            b.setOnClickListener {
                activeLang = key
                updatePillStyles()
                renderListRef?.invoke()
            }
            langButtons.add(b)
            langRow.addView(b, chipLp(a, if (i == 0) 0 else 6))
        }
        langScroll.addView(langRow)
        root.addView(langScroll, LinearLayout.LayoutParams(-1, -2))
        updatePillStyles()

        // 5. Status bar
        root.addView(statusTv, LinearLayout.LayoutParams(-1, -2))

        // 6. Scrollable candidate list
        val scroll = ScrollView(a).apply { isVerticalScrollBarEnabled = true }
        listContainer.setPadding(a.dp(2f), a.dp(2f), a.dp(2f), a.dp(4f))
        scroll.addView(listContainer, LinearLayout.LayoutParams(-1, -2))
        root.addView(scroll, LinearLayout.LayoutParams(-1, a.dp(300f)))

        // Helper to download and mount a chosen result
        val mountItem: (KinoOnlineSubtitleClient.Result?) -> Unit = { item ->
            if (item != null && !downloading) {
                downloading = true
                statusTv.text = "正在下载并保存挂载：${item.title}…"
                com.poixtig.kino.core.KinoExecutors.executeIo {
                    try {
                        val subUri = KinoOnlineSubtitleClient.downloadToPersistent(a, item)
                        val mime = KinoOnlineSubtitleClient.mimeForFormat(item.format)
                        a.ui.post {
                            downloading = false
                            if (a.isFinishing || a.isDestroyed) return@post
                            dlgRef?.dismiss()
                            callback?.onMounted(item, subUri, mime, false)
                        }
                    } catch (err: Throwable) {
                        a.ui.post {
                            downloading = false
                            if (a.isFinishing || a.isDestroyed) return@post
                            statusTv.text = "字幕下载失败，请换一条重试：${err.message ?: "未知错误"}"
                        }
                    }
                }
            }
        }

        smartPickBtn.setOnClickListener {
            var filtered = filterResults(allResults, activeProvider, activeLang)
            if (filtered.isEmpty()) filtered = allResults
            if (filtered.isEmpty()) {
                statusTv.text = "暂无可匹配字幕，请先搜索或修改片名关键词"
                return@setOnClickListener
            }
            mountItem(filtered[0])
        }

        renderListRef = {
            updatePillStyles()
            listContainer.removeAllViews()
            val filtered = filterResults(allResults, activeProvider, activeLang)
            if (filtered.isEmpty()) {
                statusTv.text = if (allResults.isEmpty()) {
                    "未找到匹配的在线字幕，可点击上方快捷词、修改片名或扫码上传本地字幕"
                } else {
                    "当前筛选条件下无字幕，可切换上方来源或语言胶囊"
                }
            } else {
                val savedHint = if (currentSaved != null && currentSaved.title.isNotEmpty()) {
                    " · 已记忆: ${trimShort(currentSaved.title, 16)}"
                } else {
                    ""
                }
                val syncBadge = if (!a.privateMode && CloudSyncDialog.isConfigured(a)) {
                    "云同步已开启 · 选中自动上传"
                } else {
                    "仅本地记忆（可在设置开 WebDAV 云同步）"
                }
                statusTv.text =
                    "共 ${allResults.size} 条（显示 ${filtered.size} 条）· $syncBadge$savedHint"

                val mountedUrl = currentSaved?.url ?: ""
                for (item in filtered) {
                    val isCurrent = mountedUrl.isNotEmpty() && mountedUrl == item.url

                    val card = a.vertical().apply {
                        isFocusable = true
                        isClickable = true
                        setPadding(a.dp(12f), a.dp(9f), a.dp(12f), a.dp(9f))
                    }
                    val cardBg = GradientDrawable().apply {
                        setColor(if (isCurrent) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW)
                        cornerRadius = a.dp(10f).toFloat()
                        setStroke(maxOf(1, a.dp(1f)), if (isCurrent) TvDesignTokens.STROKE_STRONG else TvDesignTokens.STROKE_HAIRLINE)
                    }
                    card.background = cardBg
                    UiCompat.setElevation(card, 0f)
                    card.setOnFocusChangeListener { _, hasFocus ->
                        cardBg.setColor(
                            when {
                                hasFocus -> 0xe61a1e29.toInt()
                                isCurrent -> TvDesignTokens.SURFACE_GLASS_HIGH
                                else -> TvDesignTokens.SURFACE_GLASS_LOW
                            }
                        )
                        cardBg.setStroke(
                            maxOf(1, a.dp(if (hasFocus) 2f else 1f)),
                            when {
                                hasFocus -> TvDesignTokens.FOCUS_RIM_WHITE
                                isCurrent -> TvDesignTokens.STROKE_STRONG
                                else -> TvDesignTokens.STROKE_HAIRLINE
                            }
                        )
                    }

                    val titlePrefix = if (isCurrent) "✓ 当前已挂载 · " else ""
                    val titleTv = a.text(titlePrefix + item.title, 13.5f, MainActivity.WHITE).apply {
                        setTypeface(null, Typeface.BOLD)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    card.addView(titleTv, LinearLayout.LayoutParams(-1, -2))

                    val meta = StringBuilder()
                    if (item.provider.isNotEmpty()) {
                        meta.append('[').append(item.provider).append("] ")
                    }
                    meta.append(if (item.langLabel.isEmpty()) "未知语言" else item.langLabel)
                    meta.append(" · ").append(item.format.uppercase(Locale.ROOT))
                    val matchBadge = item.durationMatchBadge(videoDurationMs)
                    if (matchBadge.isNotEmpty()) {
                        meta.append(" · ").append(matchBadge)
                    }
                    val metaTv = a.text(meta.toString(), 12f, 0xffc7cdd8.toInt()).apply {
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val mLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(3f) }
                    card.addView(metaTv, mLp)

                    card.setOnClickListener { mountItem(item) }

                    val cLp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(6f) }
                    listContainer.addView(card, cLp)
                }
                if (listContainer.childCount > 0) {
                    val first = listContainer.getChildAt(0)
                    first.post { first.requestFocus() }
                }
            }
        }

        executeSearchRef = {
            val q = input.text?.toString()?.trim() ?: ""
            if (q.isEmpty() && imdbId.isNullOrBlank()) {
                statusTv.text = "请输入片名关键词后点击「搜索」，或扫码上传本地字幕"
            } else {
                val seq = ++searchSeq
                allResults.clear()
                listContainer.removeAllViews()
                updatePillStyles()
                statusTv.text = "正在并发检索「$q」（迅雷 / OpenSub / SubtitleCat / YIFY）…"
                com.poixtig.kino.core.KinoExecutors.executeIo {
                    val found = KinoOnlineSubtitleClient.search(
                        q, imdbId, season, episode, videoDurationMs
                    )
                    if (cacheKey.isNotEmpty() && found.isNotEmpty()) {
                        synchronized(SESSION_CACHE) {
                            SESSION_CACHE[cacheKey] = CachedSession(q, found)
                        }
                    }
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed || seq != searchSeq) return@post
                        allResults.clear()
                        allResults.addAll(found)
                        renderListRef?.invoke()
                    }
                }
            }
        }

        searchBtn.setOnClickListener { executeSearchRef?.invoke() }
        refreshBtn.setOnClickListener { executeSearchRef?.invoke() }
        input.setOnEditorActionListener { _, _, _ ->
            executeSearchRef?.invoke()
            true
        }

        val b = AppDialog.Builder(a)
            .setTitle("在线搜索与管理字幕")
            .setWide(true)
            .setView(root)
            .setNegativeButton("关闭", null)
        dlgRef = b.show()

        // Instant display from session cache if reopening on the same video
        if (cached != null && cached.results.isNotEmpty()) {
            allResults.addAll(cached.results)
            renderListRef?.invoke()
        } else if (defaultQuery.isNotEmpty() || !imdbId.isNullOrBlank()) {
            executeSearchRef?.invoke()
        }
    }

    private fun filterResults(
        all: List<KinoOnlineSubtitleClient.Result>,
        providerKey: String,
        langKey: String
    ): List<KinoOnlineSubtitleClient.Result> =
        KinoOnlineSubtitleDialogUiSupport.filterResults(all, providerKey, langKey)

    private fun makeActionChip(a: MainActivity, text: String, primary: Boolean): Button =
        KinoOnlineSubtitleDialogUiSupport.makeActionChip(a, text, primary)

    private fun makeFilterPill(a: MainActivity, text: String): Button =
        KinoOnlineSubtitleDialogUiSupport.makeFilterPill(a, text)

    private fun stylePill(a: MainActivity, b: Button, selected: Boolean, focused: Boolean) {
        KinoOnlineSubtitleDialogUiSupport.stylePill(a, b, selected, focused)
    }

    private fun chipLp(a: MainActivity, leftMarginDp: Int): LinearLayout.LayoutParams =
        KinoOnlineSubtitleDialogUiSupport.chipLp(a, leftMarginDp)

    private fun trimShort(s: String, max: Int): String =
        KinoOnlineSubtitleDialogUiSupport.trimShort(s, max)
}
