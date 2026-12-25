// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.os.SystemClock

/**
 * TV Watch History page subsystem: single-track Jetpack Compose entry and formatting helpers.
 */
internal object TvHistoryPage {

    private fun confirmClearHistory(a: MainActivity) {
        KinoHistoryDialogAndEllipsizeSupport.confirmClearHistory(a, DialogInterface.BUTTON_NEGATIVE)
    }

    private fun manageHistoryEntry(a: MainActivity, e: WatchHistory.Entry) {
        KinoHistoryDialogAndEllipsizeSupport.manageHistoryEntry(a, e)
    }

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

    internal class HistoryOpenProfile(@JvmField val enterNs: Long) {
        @JvmField var entriesReadNs = 0L
        @JvmField var entryCount = 0
    }

    @JvmField
    @Volatile
    var lastHistoryOpenProfile: HistoryOpenProfile? = null

    @JvmStatic
    fun invalidateTvHistoryHost(a: MainActivity?) {
        a?.tvHistoryHostCache = null
    }

    @JvmStatic
    fun prewarmTvHistoryThemeAsync(activity: MainActivity?) {
        // No-op: Watch History is single-track Jetpack Compose.
    }

    @JvmStatic
    fun prewarmTvHistoryOnIdle(activity: MainActivity?) {
        // No-op: Watch History is single-track Jetpack Compose.
    }

    @JvmStatic
    fun historyPage(a: MainActivity) {
        val profile = HistoryOpenProfile(SystemClock.elapsedRealtimeNanos())
        lastHistoryOpenProfile = profile
        val entries = WatchHistory.read(a.prefs.getString(Prefs.WATCH_HISTORY, "[]"))
        profile.entriesReadNs = SystemClock.elapsedRealtimeNanos()
        profile.entryCount = entries.size
        com.poixtig.kino.compose.KinoComposeHistoryScreen.show(
            a = a,
            entries = entries,
            onOpenEntry = { entry -> CatalogScreen.resumeHistory(a, entry) },
            onManageEntry = { entry -> manageHistoryEntry(a, entry) },
            onClearAll = { confirmClearHistory(a) },
        )
    }
}
