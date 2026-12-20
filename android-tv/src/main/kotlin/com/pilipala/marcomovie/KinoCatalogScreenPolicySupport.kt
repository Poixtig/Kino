// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

internal object KinoCatalogScreenPolicySupport {
    @JvmStatic
    fun listingCacheKey(
        engineEpoch: Long,
        site: Cms.Site?,
        cat: String?,
        page: Int,
        search: String?,
    ): String {
        val sk = site?.key ?: ""
        val ck = cat ?: ""
        val qk = search ?: ""
        return "$engineEpoch|$sk|$ck|$page|$qk"
    }

    @JvmStatic
    fun formatHistoryLabel(entry: WatchHistory.Entry?): String {
        if (entry == null) return ""
        val ep = entry.episode?.trim() ?: ""
        val prog = when {
            entry.complete() -> "已看完"
            entry.duration > 0 && entry.position > 0 && entry.duration > entry.position ->
                TvHistoryPage.formatRemainingShort(entry.duration - entry.position)
            else ->
                PlaybackController.formatTime(entry.position) +
                    if (entry.duration > 0) " / ${PlaybackController.formatTime(entry.duration)}" else ""
        }
        return if (ep.isEmpty()) prog else "$ep · $prog"
    }

    @JvmStatic
    fun formatAlternativeSearchStatus(title: String?, finishedCount: Int, totalCount: Int): String {
        return "正在匹配《${title ?: ""}》其他片源（$finishedCount/$totalCount）…"
    }

    @JvmStatic
    fun shouldCreateHistoryMigration(
        bookmark: WatchHistory.Entry?,
        siteKey: String?,
        hasPendingMigration: Boolean,
    ): Boolean {
        if (bookmark == null || siteKey.isNullOrEmpty() || hasPendingMigration) return false
        val oldSite = bookmark.site
        val oldId = bookmark.id
        return !oldSite.isNullOrEmpty() && siteKey != oldSite && !oldId.isNullOrEmpty()
    }
}
