// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Intent
import android.os.Build

/**
 * Status formatting and SAF tree persistence helpers for [TvLocalDriveScreen].
 */
internal object KinoLocalDriveUiSupport {

    @JvmStatic
    fun formatSummaryBadge(
        driveCount: Int,
        allItems: List<LocalMediaLibrary.LocalVideoItem>,
    ): String {
        var movies = 0
        var series = 0
        for (item in allItems) {
            if (item.isSeries) series++ else movies++
        }
        return "$driveCount 个硬盘 · ${allItems.size} 部（电影 $movies / 剧集 $series）"
    }

    @JvmStatic
    fun formatEmptyScanStatus(hasFullPerm: Boolean, driveCount: Int): String =
        when {
            !hasFullPerm -> "未读取到硬盘文件：请先点击「开启存储权限」或「选择目录」授权访问移动硬盘。"
            driveCount == 0 -> "暂未检测到外接移动硬盘 / U 盘。插入后点击「扫描硬盘」，或点击「选择目录」手动选取。"
            else -> "已检测到 $driveCount 个外接硬盘，但未找到大于 10MB 的常见视频文件。"
        }

    @JvmStatic
    fun onTreeSelected(a: MainActivity?, data: Intent?) {
        if (a == null || data == null) return
        val treeUri = data.data ?: return
        try {
            val flags =
                data.flags and
                    (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            if (Build.VERSION.SDK_INT >= 19) {
                a.contentResolver.takePersistableUriPermission(
                    treeUri,
                    if (flags == 0) Intent.FLAG_GRANT_READ_URI_PERMISSION else flags,
                )
            }
        } catch (_: Throwable) {
        }
        LocalDriveScanner.addPersistedTreeUri(a, treeUri.toString())
        a.toast("已添加硬盘目录，正在重新扫描…")
        a.open(MainActivity.Screen { TvLocalDriveScreen(a).show() }, false)
    }
}
