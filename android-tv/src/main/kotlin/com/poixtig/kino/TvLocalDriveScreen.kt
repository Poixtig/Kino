// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Intent
import com.poixtig.kino.compose.KinoComposeLocalDriveBridge
import kotlin.math.max

/**
 * Controller for the Compose Local USB Drive Poster Wall screen.
 * Coordinates external drive discovery, file grouping, incremental online poster scraping,
 * and SAF directory tree authorization.
 */
internal class TvLocalDriveScreen(private val a: MainActivity) {
    private var mountedDrives: List<LocalDriveScanner.DriveRoot> = emptyList()
    private var mediaItems: List<LocalMediaLibrary.LocalVideoItem> = emptyList()
    private var statusBanner: String = "正在检测已挂载的移动硬盘…"
    private var activeTicket: Int = 0
    private var scanInFlight: Boolean = false
    private var activeScanSerial: Int = 0

    private val composeBridge = KinoComposeLocalDriveBridge(
        activity = a,
        onOpenItem = { item ->
            val site = LocalMediaLibrary.localSite(item.driveLabel)
            val video = item.toCmsVideo()
            a.open(MainActivity.Screen { TvDetailHost.show(a, site, video, video) }, true)
        },
        onScanRefresh = { runDriveScan(forceRescrape = true) },
        onPickDirectory = { launchDirectoryTreePicker() },
        onBack = { a.onBackPressed() },
    )

    fun show() {
        a.renderPage("", "")
        activeTicket = a.generation
        scanInFlight = false
        mediaItems = ArrayList(LocalMediaLibrary.loadCache(a))
        composeBridge.mountIfTv()
        runDriveScan(forceRescrape = false)
    }

    private fun runDriveScan(forceRescrape: Boolean) {
        if (scanInFlight) return
        scanInFlight = true
        val ticket = activeTicket
        val scanSerial = ++activeScanSerial
        statusBanner = if (mediaItems.isNotEmpty() && !forceRescrape) {
            "正在后台刷新移动硬盘影视列表…"
        } else {
            "正在扫描已接入的移动硬盘与影视文件…"
        }
        composeBridge.update(mediaItems, mediaItems.isEmpty() || forceRescrape, statusBanner)

        a.worker.execute {
            try {
                val detected = LocalDriveScanner.discoverDrives(a)
                val scannedFiles = ArrayList<LocalDriveScanner.ScannedFile>()
                for (drive in detected) {
                    scannedFiles.addAll(LocalDriveScanner.scanDrive(a, drive))
                }

                val previousById = HashMap<String, LocalMediaLibrary.LocalVideoItem>()
                if (!forceRescrape) {
                    for (cached in LocalMediaLibrary.loadCache(a)) {
                        previousById[cached.id] = cached
                    }
                }

                val groupedItems = LocalMediaLibrary.groupScannedFiles(scannedFiles, previousById)
                LocalMediaLibrary.saveCache(a, groupedItems)

                a.ui.post {
                    if (scanSerial == activeScanSerial) scanInFlight = false
                    if (!isSessionAlive(ticket) || scanSerial != activeScanSerial) return@post
                    mountedDrives = detected
                    mediaItems = groupedItems

                    if (groupedItems.isEmpty()) {
                        statusBanner = KinoLocalDriveUiSupport.formatEmptyScanStatus(
                            a.hasFullStoragePermission(),
                            detected.size,
                        )
                        composeBridge.update(mediaItems, false, statusBanner)
                        return@post
                    }

                    val pendingScrapeCount = groupedItems.count { !it.scrapedOnline || it.posterUrl.isEmpty() }
                    if (pendingScrapeCount > 0) {
                        statusBanner =
                            "已发现 ${groupedItems.size} 部本地影视，正在自动刮削海报墙（剩余 $pendingScrapeCount 部）…"
                        composeBridge.update(mediaItems, false, statusBanner)
                        scrapeMissingPosters(groupedItems, ticket, scanSerial)
                    } else {
                        val driveCount = max(1, detected.size)
                        statusBanner =
                            "海报墙已就绪 · 共 ${groupedItems.size} 部本地影视（来自 $driveCount 个外接存储）"
                        composeBridge.update(mediaItems, false, statusBanner)
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    if (scanSerial == activeScanSerial) scanInFlight = false
                    if (!isSessionAlive(ticket) || scanSerial != activeScanSerial) return@post
                    statusBanner = "扫描硬盘失败：${a.message(err)}"
                    composeBridge.update(mediaItems, false, statusBanner)
                }
            }
        }
    }

    private fun scrapeMissingPosters(
        items: List<LocalMediaLibrary.LocalVideoItem>,
        ticket: Int,
        scanSerial: Int,
    ) {
        LocalMediaScraper.scrapeMissingAsync(
            a,
            items,
            ticket,
            a,
            object : LocalMediaScraper.ProgressCallback {
                override fun onItemScraped(
                    item: LocalMediaLibrary.LocalVideoItem,
                    completed: Int,
                    total: Int,
                ) {
                    if (!isSessionAlive(ticket) || scanSerial != activeScanSerial) return
                    statusBanner = "正在自动生成海报墙：$completed / $total"
                    composeBridge.update(ArrayList(mediaItems), false, statusBanner)
                }

                override fun onAllComplete(items: List<LocalMediaLibrary.LocalVideoItem>?) {
                    if (!isSessionAlive(ticket) || scanSerial != activeScanSerial) return
                    val finalItems = items ?: mediaItems
                    statusBanner =
                        "海报墙已就绪 · 共 ${finalItems.size} 部本地影视（点击海报即可播放或手动微调刮削）"
                    composeBridge.update(ArrayList(finalItems), false, statusBanner)
                }
            },
        )
    }

    private fun launchDirectoryTreePicker() {
        try {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
                )
            }
            a.startActivityForResult(intent, LocalDriveScanner.REQ_LOCAL_DRIVE_TREE)
        } catch (_: Throwable) {
            a.toast("当前电视系统不支持文件夹选择器，请直接开启「全部文件访问权限」后自动扫描硬盘")
            a.openTvStoragePermissionSettings()
        }
    }

    private fun isSessionAlive(ticket: Int): Boolean =
        !a.isFinishing && !a.isDestroyed && ticket == a.generation

    companion object {
        @JvmStatic
        fun onTreeSelected(a: MainActivity, data: Intent?) {
            KinoLocalDriveUiSupport.onTreeSelected(a, data)
        }
    }
}
