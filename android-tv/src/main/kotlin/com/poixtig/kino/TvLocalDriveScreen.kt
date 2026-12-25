// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Intent
import java.util.ArrayList
import java.util.HashMap

/**
 * Single-track Jetpack Compose Local USB Hard Drive Poster Wall controller.
 * Detects mounted external drives, scans videos, groups movies & TV series, scrapes posters online,
 * and pushes state directly to [com.poixtig.kino.compose.KinoComposeLocalDriveBridge].
 */
internal class TvLocalDriveScreen(private val a: MainActivity) {
    private var drives: List<LocalDriveScanner.DriveRoot> = ArrayList()
    private var allItems: List<LocalMediaLibrary.LocalVideoItem> = ArrayList()
    private var statusText: String = "正在检测已挂载的移动硬盘…"
    private var screenTicket: Int = 0

    private val composeBridge: com.poixtig.kino.compose.KinoComposeLocalDriveBridge =
        com.poixtig.kino.compose.KinoComposeLocalDriveBridge(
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
        allItems = ArrayList(LocalMediaLibrary.loadCache(a))
        drives = LocalDriveScanner.discoverDrives(a)
        statusText =
            if (allItems.isNotEmpty()) {
                KinoLocalDriveUiSupport.formatSummaryBadge(drives.size, allItems)
            } else {
                "正在检测已挂载的移动硬盘…"
            }
        composeBridge.mountIfTv()
        composeBridge.update(allItems, allItems.isEmpty(), statusText)
        startDriveScan(false)
    }

    private fun startDriveScan(forceRescrape: Boolean) {
        val ticket = screenTicket
        statusText = "正在扫描已接入的移动硬盘与影视文件…"
        composeBridge.update(allItems, true, statusText)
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

                    if (grouped.isEmpty()) {
                        statusText =
                            KinoLocalDriveUiSupport.formatEmptyScanStatus(
                                a.hasFullStoragePermission(),
                                detected.size,
                            )
                        composeBridge.update(allItems, false, statusText)
                        return@post
                    }

                    var unscraped = 0
                    for (it in grouped) {
                        if (!it.scrapedOnline || it.posterUrl.isEmpty()) unscraped++
                    }
                    if (unscraped > 0) {
                        statusText =
                            "已发现 ${grouped.size} 部本地影视，正在自动刮削海报墙（剩余 $unscraped 部）…"
                        composeBridge.update(allItems, false, statusText)
                        LocalMediaScraper.scrapeMissingAsync(
                            a,
                            grouped,
                            ticket,
                            a,
                            object : LocalMediaScraper.ProgressCallback {
                                override fun onItemScraped(
                                    item: LocalMediaLibrary.LocalVideoItem,
                                    completed: Int,
                                    total: Int,
                                ) {
                                    if (a.isFinishing ||
                                        a.isDestroyed ||
                                        ticket != a.generation
                                    ) {
                                        return
                                    }
                                    statusText = "正在自动生成海报墙：$completed / $total"
                                    composeBridge.update(ArrayList(allItems), false, statusText)
                                }

                                override fun onAllComplete(
                                    items: List<LocalMediaLibrary.LocalVideoItem>?,
                                ) {
                                    if (a.isFinishing || a.isDestroyed || ticket != a.generation) {
                                        return
                                    }
                                    val count = items?.size ?: allItems.size
                                    statusText =
                                        "海报墙已就绪 · 共 $count 部本地影视（点击海报即可播放或手动微调刮削）"
                                    composeBridge.update(
                                        ArrayList(items ?: allItems),
                                        false,
                                        statusText,
                                    )
                                }
                            },
                        )
                    } else {
                        statusText =
                            "海报墙已就绪 · 共 ${grouped.size} 部本地影视（来自 ${Math.max(1, detected.size)} 个外接存储）"
                        composeBridge.update(allItems, false, statusText)
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || ticket != a.generation) return@post
                    statusText = "扫描硬盘失败：${a.message(err)}"
                    composeBridge.update(allItems, false, statusText)
                }
            }
        }
    }

    private fun openDirectoryPicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            intent.addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
            a.startActivityForResult(intent, LocalDriveScanner.REQ_LOCAL_DRIVE_TREE)
        } catch (_: Throwable) {
            a.toast("当前电视系统不支持文件夹选择器，请直接开启「全部文件访问权限」后自动扫描硬盘")
            a.openTvStoragePermissionSettings()
        }
    }

    companion object {
        @JvmStatic
        fun onTreeSelected(a: MainActivity, data: Intent?) {
            KinoLocalDriveUiSupport.onTreeSelected(a, data)
        }
    }
}
