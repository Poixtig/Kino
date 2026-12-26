// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.os.SystemClock
import com.poixtig.kino.compose.KinoComposeHistoryScreen
import com.poixtig.kino.data.KinoWatchHistoryRepository

/**
 * Watch History entry coordinator for Android TV, routing directly to the Compose history screen.
 */
internal object TvHistoryPage {

    internal class HistoryOpenProfile(@JvmField val enterNs: Long) {
        @JvmField var entriesReadNs: Long = 0L
        @JvmField var entryCount: Int = 0
    }

    @JvmField
    @Volatile
    var lastHistoryOpenProfile: HistoryOpenProfile? = null

    @JvmStatic
    fun formatRemainingShort(remainingMs: Int): String =
        KinoHistoryTextAndFormatSupport.formatRemainingShort(remainingMs)

    @JvmStatic
    fun historyProgressBadge(e: WatchHistory.Entry?): String =
        if (e == null) "" else KinoHistoryTextAndFormatSupport.historyProgressBadge(e)

    @JvmStatic
    fun historyTimeSummary(e: WatchHistory.Entry?): String =
        if (e == null) "" else KinoHistoryTextAndFormatSupport.historyTimeSummary(e)

    @JvmStatic
    fun historyEntriesFingerprint(entries: List<WatchHistory.Entry>?): String =
        KinoHistoryTextAndFormatSupport.historyEntriesFingerprint(entries)

    @JvmStatic
    fun invalidateTvHistoryHost(a: MainActivity?) {
        a?.tvHistoryHostCache = null
    }

    @JvmStatic
    fun prewarmTvHistoryThemeAsync(activity: MainActivity?) = Unit

    @JvmStatic
    fun prewarmTvHistoryOnIdle(activity: MainActivity?) = Unit

    @JvmStatic
    fun historyPage(a: MainActivity) {
        val profile = HistoryOpenProfile(SystemClock.elapsedRealtimeNanos())
        lastHistoryOpenProfile = profile
        val historyEntries = KinoWatchHistoryRepository.getAll(a)
        profile.entriesReadNs = SystemClock.elapsedRealtimeNanos()
        profile.entryCount = historyEntries.size
        KinoComposeHistoryScreen.show(
            a = a,
            entries = historyEntries,
            onOpenEntry = { entry -> CatalogScreen.resumeHistory(a, entry) },
            onManageEntry = { entry -> KinoHistoryDialogAndEllipsizeSupport.manageHistoryEntry(a, entry) },
            onClearAll = {
                KinoHistoryDialogAndEllipsizeSupport.confirmClearHistory(a, DialogInterface.BUTTON_NEGATIVE)
            },
        )
    }
}
