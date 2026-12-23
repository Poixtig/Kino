// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Intent
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.ArrayList
import java.util.Date
import java.util.HashMap
import java.util.Locale

/**
 * Apple tvOS-style Local USB Hard Drive Poster Wall screen for Android TV. Automatically detects
 * mounted external drives, scans videos, groups movies & TV series, scrapes posters online (or
 * extracts offline video thumbnails), and launches native TV detail & playback screens.
 */
internal class TvLocalDriveScreen(private val a: MainActivity) {
    private var drives: List<LocalDriveScanner.DriveRoot> = ArrayList()
    private var allItems: List<LocalMediaLibrary.LocalVideoItem> = ArrayList()
    private var selectedDriveId: String = ""
    private var selectedFilter: Int = FILTER_ALL

    private var summaryBadge: TextView? = null
    private var statusLine: TextView? = null
    private var controlsHost: LinearLayout? = null
    private var gridHost: LinearLayout? = null
    private val posterViewsById = HashMap<String, ImageView>()
    private val badgeViewsById = HashMap<String, TextView>()
    private var screenTicket: Int = 0
    private val composeBridge: com.pilipala.marcomovie.compose.KinoComposeLocalDriveBridge =
        com.pilipala.marcomovie.compose.KinoComposeLocalDriveBridge(
            activity = a,
            onOpenItem = { item ->
                val site = LocalMediaLibrary.localSite(item.driveLabel)
                val video = item.toCmsVideo()
                a.open(MainActivity.Screen { TvDetailHost.show(a, site, video, video) }, true)
            },
            onScanRefresh = { startDriveScan(true) },
            onPickDirectory = { openDirectoryPicker() },
            onBack = { a.onBackPressed() },
        )

    fun show() {
        a.renderPage("", "")
        screenTicket = a.generation
        val body = a.body ?: return
        body.setPadding(a.dp(48f), a.dp(24f), a.dp(48f), a.dp(44f))

        renderHeaderBar(body)
        a.gap(body, 14)

        val controls = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        controlsHost = controls
        body.addView(controls, LinearLayout.LayoutParams(-1, -2))

        val status = a.text("正在检测已挂载的移动硬盘…", 13f, 0xb8ebebf5.toInt()).apply {
            setPadding(a.dp(4f), a.dp(10f), a.dp(4f), a.dp(12f))
        }
        statusLine = status
        body.addView(status, LinearLayout.LayoutParams(-1, -2))

        val grid = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        gridHost = grid
        body.addView(grid, LinearLayout.LayoutParams(-1, -2))

        // Load cached library immediately for instant display, then run fresh USB scan
        allItems = ArrayList(LocalMediaLibrary.loadCache(a))
        drives = LocalDriveScanner.discoverDrives(a)
        renderControlStrip()
        composeBridge.mountIfTv()
        composeBridge.update(allItems, allItems.isEmpty(), statusLine?.text?.toString().orEmpty())
        if (allItems.isNotEmpty()) {
            renderPosterWall()
        }
        startDriveScan(false)
    }

    private fun renderHeaderBar(body: LinearLayout) {
        val header = a.row()
        header.gravity = Gravity.CENTER_VERTICAL

        val heading = a.text("移动硬盘", 30f, TvV17Theme.TEXT).apply {
            setTypeface(null, Typeface.BOLD)
        }
        header.addView(heading, LinearLayout.LayoutParams(-2, -2))

        val badge = a.text("本地影视海报墙", 12f, TvDesignTokens.TEXT_SECONDARY).apply {
            setTypeface(null, Typeface.BOLD)
            setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
            background =
                TvV17Surface.rounded(
                    TvDesignTokens.SURFACE_GLASS_LOW,
                    a.dp(999f).toFloat(),
                    TvDesignTokens.STROKE_HAIRLINE,
                    maxOf(1, a.dp(1f))
                )
        }
        summaryBadge = badge
        val pillLp = LinearLayout.LayoutParams(-2, -2).apply { leftMargin = a.dp(14f) }
        header.addView(badge, pillLp)

        header.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))

        val clock = TvPageSurface.clock(a)
        header.addView(clock)
        body.addView(header, LinearLayout.LayoutParams(-1, -2))
    }

    private fun renderControlStrip() {
        val host = controlsHost ?: return
        host.removeAllViews()

        val scroll = HorizontalScrollView(a).apply {
            isHorizontalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
        }
        val row = a.row().apply {
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(a.dp(2f), a.dp(4f), a.dp(2f), a.dp(6f))
        }

        addPill(row, "全部硬盘 (${drives.size})", "local-drive:all", selectedDriveId.isEmpty()) {
            selectedDriveId = ""
            renderControlStrip()
            renderPosterWall()
        }

        for (d in drives) {
            val active = d.id == selectedDriveId
            val label =
                if (d.totalBytes > 0) {
                    "${d.label} · ${LocalDriveScanner.formatBytes(d.totalBytes)}"
                } else {
                    d.label
                }
            addPill(row, label, "local-drive:${d.id}", active) {
                selectedDriveId = d.id
                renderControlStrip()
                renderPosterWall()
            }
        }

        val sep = View(a)
        sep.setBackgroundColor(0x28ffffff)
        val sepLp = LinearLayout.LayoutParams(Math.max(1, a.dp(1f)), a.dp(22f)).apply {
            leftMargin = a.dp(6f)
            rightMargin = a.dp(14f)
        }
        row.addView(sep, sepLp)

        addPill(row, "全部", "local-filter:all", selectedFilter == FILTER_ALL) {
            selectedFilter = FILTER_ALL
            renderControlStrip()
            renderPosterWall()
        }
        addPill(row, "电影", "local-filter:movies", selectedFilter == FILTER_MOVIES) {
            selectedFilter = FILTER_MOVIES
            renderControlStrip()
            renderPosterWall()
        }
        addPill(row, "剧集", "local-filter:series", selectedFilter == FILTER_SERIES) {
            selectedFilter = FILTER_SERIES
            renderControlStrip()
            renderPosterWall()
        }

        val rescanBtn =
            addPill(row, "重新扫描", "local-action:rescan", false) { startDriveScan(true) }
        addPill(row, "添加目录", "local-action:add-dir", false) { openDirectoryPicker() }
        if (!a.hasFullStoragePermission()) {
            addPill(row, "开启存储权限", "local-action:permission", false) {
                a.openTvStoragePermissionSettings()
            }
        }

        scroll.addView(row, FrameLayout.LayoutParams(-2, -2))
        host.addView(scroll, LinearLayout.LayoutParams(-1, -2))

        if (a.tvInitialFocus == null) {
            a.tvInitialFocus = rescanBtn
        }
    }

    private fun addPill(
        parent: LinearLayout,
        label: String,
        tag: String,
        active: Boolean,
        action: Runnable
    ): Button {
        val btn = a.button(label, tag, action).apply {
            id = View.generateViewId()
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            textSize = 13f
            minHeight = a.dp(36f)
            minimumHeight = a.dp(36f)
            setPadding(a.dp(15f), a.dp(6f), a.dp(15f), a.dp(6f))
        }
        KinoLocalDriveUiSupport.stylePill(a, btn, false, active)
        btn.setOnFocusChangeListener { _, f -> KinoLocalDriveUiSupport.stylePill(a, btn, f, active) }
        val lp = LinearLayout.LayoutParams(-2, a.dp(36f)).apply { rightMargin = a.dp(8f) }
        parent.addView(btn, lp)
        return btn
    }

    private fun startDriveScan(forceRescrape: Boolean) {
        val ticket = screenTicket
        statusLine?.let {
            it.text = "正在扫描已接入的移动硬盘与影视文件…"
            it.visibility = View.VISIBLE
        }
        a.worker.execute {
            try {
                val detected = LocalDriveScanner.discoverDrives(a)
                val scanned = ArrayList<LocalDriveScanner.ScannedFile>()
                for (d in detected) {
                    scanned.addAll(LocalDriveScanner.scanDrive(a, d))
                }

                val existingMap = HashMap<String, LocalMediaLibrary.LocalVideoItem>()
                if (!forceRescrape) {
                    for (old in LocalMediaLibrary.loadCache(a)) {
                        existingMap[old.id] = old
                    }
                }

                val grouped = LocalMediaLibrary.groupScannedFiles(scanned, existingMap)
                LocalMediaLibrary.saveCache(a, grouped)

                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation) {
                        return@post
                    }
                    drives = detected
                    allItems = grouped
                    updateSummaryBadge()
                    renderControlStrip()
                    renderPosterWall()

                    if (grouped.isEmpty()) {
                        statusLine?.text =
                            KinoLocalDriveUiSupport.formatEmptyScanStatus(
                                a.hasFullStoragePermission(),
                                detected.size
                            )
                        return@post
                    }

                    var unscraped = 0
                    for (it in grouped) {
                        if (!it.scrapedOnline || it.posterUrl.isEmpty()) unscraped++
                    }
                    if (unscraped > 0) {
                        statusLine?.text =
                            "已发现 ${grouped.size} 部本地影视，正在自动刮削海报墙（剩余 $unscraped 部）…"
                        LocalMediaScraper.scrapeMissingAsync(
                            a,
                            grouped,
                            ticket,
                            a,
                            object : LocalMediaScraper.ProgressCallback {
                                override fun onItemScraped(
                                    item: LocalMediaLibrary.LocalVideoItem,
                                    completed: Int,
                                    total: Int
                                ) {
                                    if (a.isFinishing ||
                                        a.isDestroyed ||
                                        ticket != a.generation
                                    ) {
                                        return
                                    }
                                    val iv = posterViewsById[item.id]
                                    if (iv != null && item.posterUrl.isNotEmpty()) {
                                        ImageLoader.poster(a, item.posterUrl, iv, false)
                                    }
                                    val bv = badgeViewsById[item.id]
                                    if (bv != null && item.doubanScore > 0.1) {
                                        bv.text = String.format(Locale.US, "豆 %.1f", item.doubanScore)
                                        bv.visibility = View.VISIBLE
                                    }
                                    statusLine?.text = "正在自动生成海报墙：$completed / $total"
                                }

                                override fun onAllComplete(
                                    items: List<LocalMediaLibrary.LocalVideoItem>?
                                ) {
                                    if (a.isFinishing || a.isDestroyed || ticket != a.generation) {
                                        return
                                    }
                                    val count = items?.size ?: 0
                                    statusLine?.text =
                                        "海报墙已就绪 · 共 $count 部本地影视（点击海报即可播放或手动微调刮削）"
                                }
                            }
                        )
                    } else {
                        statusLine?.text =
                            "海报墙已就绪 · 共 ${grouped.size} 部本地影视（来自 ${Math.max(1, detected.size)} 个外接存储）"
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@post
                    statusLine?.text = "扫描硬盘失败：${a.message(err)}"
                }
            }
        }
    }

    private fun updateSummaryBadge() {
        summaryBadge?.text = KinoLocalDriveUiSupport.formatSummaryBadge(drives.size, allItems)
    }

    private fun filteredItems(): List<LocalMediaLibrary.LocalVideoItem> {
        return KinoLocalDriveUiSupport.filteredItems(
            allItems,
            selectedDriveId,
            selectedFilter,
            FILTER_MOVIES,
            FILTER_SERIES
        )
    }

    private fun renderPosterWall() {
        composeBridge.update(allItems, false, summaryBadge?.text?.toString().orEmpty())
        val host = gridHost ?: return
        host.removeAllViews()
        posterViewsById.clear()
        badgeViewsById.clear()

        val items = filteredItems()
        if (items.isEmpty()) {
            val emptyBox = a.vertical().apply {
                gravity = Gravity.CENTER
                setPadding(a.dp(32f), a.dp(36f), a.dp(32f), a.dp(36f))
                background =
                    TvV17Surface.rounded(
                        TvDesignTokens.SURFACE_GLASS_MID,
                        a.dp(20f).toFloat(),
                        TvDesignTokens.STROKE_HAIRLINE,
                        Math.max(1, a.dp(1f))
                    )
            }

            val title =
                a.text(
                    if (drives.isEmpty()) "请接入移动硬盘或 U 盘" else "当前筛选下暂无本地影视",
                    18f,
                    TvV17Theme.TEXT
                ).apply {
                    setTypeface(null, Typeface.BOLD)
                }
            emptyBox.addView(title)

            val sub =
                a.text(
                    "支持自动扫描 MP4 / MKV / AVI / TS / RMVB 等本地影片与外挂字幕，自动识别电影与剧集并生成高清海报墙。",
                    13.5f,
                    0xa8ebebf5.toInt()
                ).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, a.dp(10f), 0, a.dp(18f))
                }
            emptyBox.addView(sub)

            val btnRow = a.row()
            btnRow.gravity = Gravity.CENTER
            val primary =
                addPill(btnRow, "立即扫描硬盘", "local-empty-rescan", true) { startDriveScan(true) }
            addPill(btnRow, "手动选择目录", "local-empty-add", false) { openDirectoryPicker() }
            if (!a.hasFullStoragePermission()) {
                addPill(btnRow, "开启全部文件权限", "local-empty-perm", false) {
                    a.openTvStoragePermissionSettings()
                }
            }
            emptyBox.addView(btnRow, LinearLayout.LayoutParams(-2, -2))
            host.addView(emptyBox, LinearLayout.LayoutParams(-1, -2))
            a.tvInitialFocus = primary
            return
        }

        val metrics = KinoLocalDriveUiSupport.computePosterGridMetrics(a)
        val cols = metrics[0]
        val gap = metrics[1]
        val posterH = metrics[3]

        var firstCard: View? = null
        var row: LinearLayout? = null
        for (i in items.indices) {
            if (i % cols == 0) {
                row = a.row().apply {
                    gravity = Gravity.TOP
                    clipChildren = false
                    clipToPadding = false
                }
                val rlp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(20f) }
                host.addView(row, rlp)
            }
            val item = items[i]
            val card =
                KinoLocalDriveUiSupport.buildPosterCard(
                    a,
                    item,
                    posterH,
                    posterViewsById,
                    badgeViewsById
                )
            if (firstCard == null) firstCard = card
            val clp = LinearLayout.LayoutParams(0, -2, 1f)
            if (i % cols < cols - 1) clp.rightMargin = gap
            row!!.addView(card, clp)
        }
        if (row != null) {
            val rem = items.size % cols
            if (rem > 0) {
                for (k in rem until cols) {
                    val spacer = View(a)
                    val slp = LinearLayout.LayoutParams(0, 1, 1f)
                    if (k < cols - 1) slp.rightMargin = gap
                    row.addView(spacer, slp)
                }
            }
        }
        if (firstCard != null) {
            a.tvInitialFocus = firstCard
        }
    }

    private fun openDirectoryPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
            )
            a.startActivityForResult(intent, LocalDriveScanner.REQ_LOCAL_DRIVE_TREE)
        } catch (_: Throwable) {
            a.toast("当前电视系统不支持文件夹选择器，请直接开启「全部文件访问权限」后自动扫描硬盘")
            a.openTvStoragePermissionSettings()
        }
    }

    companion object {
        private const val FILTER_ALL = 0
        private const val FILTER_MOVIES = 1
        private const val FILTER_SERIES = 2

        @JvmStatic
        fun onTreeSelected(a: MainActivity, data: Intent?) {
            KinoLocalDriveUiSupport.onTreeSelected(a, data)
        }
    }
}
