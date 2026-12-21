// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.DialogInterface
import android.text.TextPaint

/**
 * Watch history confirmation/management dialogs and glyph-accurate fast text ellipsize
 * helpers extracted from [TvHistoryPage].
 */
internal object KinoHistoryDialogAndEllipsizeSupport {

    @JvmStatic
    fun confirmClearHistory(
        a: MainActivity,
        defaultFocusButton: Int = DialogInterface.BUTTON_NEGATIVE,
    ) {
        AppDialog.Builder(a)
            .setTitle("清空观看历史？")
            .setMessage("仅清除本机观看记录，配置、片源与账号均不受影响。")
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(defaultFocusButton)
            .setPositiveButton("清空") { _, _ ->
                val wasCorrupted =
                    WatchHistory.isCorrupted() ||
                        a.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false)
                val prev = if (wasCorrupted) emptyList() else a.watchHistory()
                a.clearWatchHistory {
                    if (!wasCorrupted) {
                        CloudSyncDialog.onHistoryCleared(a, prev)
                    }
                    a.refresh()
                }
            }
            .show()
    }

    @JvmStatic
    fun manageHistoryEntry(a: MainActivity, e: WatchHistory.Entry) {
        val title = if (e.title.isNullOrEmpty()) "观看记录" else e.title
        AppDialog.Builder(a)
            .setTitle(title)
            .setItems(arrayOf("继续观看", "移除此记录")) { _, n ->
                if (n == 0) {
                    CatalogScreen.resumeHistory(a, e)
                } else {
                    val entryKey = e.key()
                    val removedTitle =
                        val entryTitle = e.title?.trim().orEmpty()
                        if (entryTitle.isEmpty()) {
                            "该条"
                        } else {
                            "《$entryTitle》"
                        }
                    a.removeWatchHistory(entryKey) {
                        CloudSyncDialog.onHistoryDeleted(a, entryKey)
                        a.toast("已移除${removedTitle}观看记录")
                        a.refresh()
                    }
                }
            }
            .setNegativeButton("返回", null)
            .show()
    }

    @JvmStatic
    fun fastEllipsize(
        text: String?,
        paint: TextPaint,
        maxWidthPx: Float,
        ellipsisWidthPx: Float,
    ): String {
        if (text.isNullOrEmpty() || maxWidthPx <= 0f) return ""
        val len = text.length
        val fit = paint.breakText(text, 0, len, true, maxWidthPx, null)
        if (fit >= len) return text
        if (fit <= 1) return "…"
        val avail = maxWidthPx - ellipsisWidthPx
        if (avail <= 1f) return "…"
        val trim = paint.breakText(text, 0, fit, true, avail, null)
        if (trim <= 0) return "…"
        return text.substring(0, trim) + "…"
    }

    @JvmStatic
    fun isStandardBmpString(text: String): Boolean {
        for (i in text.indices) {
            val c = text[i]
            if (c < '\u0020' || c > '\u9FFF') return false
        }
        return true
    }

    @JvmStatic
    fun fastEllipsizeBounded(
        text: String?,
        paint: TextPaint,
        maxWidthPx: Float,
        ellipsisWidthPx: Float,
        safeUpperCharW: Float,
    ): String {
        if (text.isNullOrEmpty() || maxWidthPx <= 0f) return ""
        if (safeUpperCharW > 0f &&
            text.length * safeUpperCharW <= maxWidthPx &&
            isStandardBmpString(text)
        ) {
            return text
        }
        return fastEllipsize(text, paint, maxWidthPx, ellipsisWidthPx)
    }
}
