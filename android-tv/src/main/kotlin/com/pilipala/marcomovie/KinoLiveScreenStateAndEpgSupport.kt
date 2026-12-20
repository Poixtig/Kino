// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import kotlin.math.roundToInt

internal object KinoLiveScreenStateAndEpgSupport {
    internal data class InspectorEpgState(
        @JvmField val nowLabel: String,
        @JvmField val nowTitle: String,
        @JvmField val showProgress: Boolean,
        @JvmField val progressWidthPx: Int,
    )

    @JvmStatic
    fun resolveActiveGroupIndex(
        groups: List<LiveCatalog.Group>?,
        preferredGroupName: String?,
        fallbackIdx: Int,
    ): Int {
        if (groups.isNullOrEmpty()) return 0
        if (!preferredGroupName.isNullOrEmpty()) {
            for (i in groups.indices) {
                val g = groups[i]
                if (g != null && preferredGroupName == g.name) return i
            }
        }
        return fallbackIdx.coerceIn(0, groups.size - 1)
    }

    @JvmStatic
    fun isReorderStillValid(
        displayGroups: List<LiveCatalog.Group>?,
        activeGroupIdx: Int,
        activeGroupName: String?,
        prevGroupName: String?,
        reorderChannelKey: String?,
    ): Boolean {
        if (displayGroups.isNullOrEmpty() || activeGroupIdx !in displayGroups.indices) return false
        if (LivePreferences.SEARCH_GROUP_NAME == activeGroupName) return false
        if (!prevGroupName.isNullOrEmpty() && prevGroupName != activeGroupName) return false
        if (reorderChannelKey.isNullOrEmpty()) return false
        val group = displayGroups[activeGroupIdx] ?: return false
        return LivePreferences.assignGroupChannelKeys(group.channels).contains(reorderChannelKey)
    }

    @JvmStatic
    fun findPageForChannelKey(
        channels: List<LiveCatalog.Channel>?,
        targetKey: String?,
        pageSize: Int,
    ): Int {
        if (channels.isNullOrEmpty() || targetKey.isNullOrEmpty() || pageSize <= 0) return -1
        val keys = LivePreferences.assignGroupChannelKeys(channels)
        for (i in keys.indices) {
            if (targetKey == keys[i]) return i / pageSize
        }
        return -1
    }

    @JvmStatic
    fun formatInspectorEpgState(
        liveProg: LiveEpgService.Program?,
        epgNow: String?,
        nowMs: Long,
        trackWidthPx: Int,
        minFillPx: Int,
    ): InspectorEpgState {
        if (liveProg != null && !liveProg.title.isNullOrEmpty()) {
            val progress = LivePreferences.computeEpgProgress(liveProg.startMs, liveProg.stopMs, nowMs)
            val showProgress = progress >= 0f
            val fillWidth = if (showProgress) {
                maxOf(minFillPx, (trackWidthPx * progress).roundToInt())
            } else {
                0
            }
            return InspectorEpgState(
                nowLabel = "正在播出 · ${liveProg.timeRangeLabel()}",
                nowTitle = liveProg.title,
                showProgress = showProgress,
                progressWidthPx = fillWidth,
            )
        }
        val trimmedNow = epgNow?.trim() ?: ""
        if (trimmedNow.isNotEmpty()) {
            return InspectorEpgState(
                nowLabel = "正在播出",
                nowTitle = trimmedNow,
                showProgress = false,
                progressWidthPx = 0,
            )
        }
        return InspectorEpgState(
            nowLabel = "当前状态",
            nowTitle = "实时直播中",
            showProgress = false,
            progressWidthPx = 0,
        )
    }

    @JvmStatic
    fun formatInspectorNextEpg(nextXmltv: LiveEpgService.Program?, nextEpg: String?): String {
        if (nextXmltv != null && !nextXmltv.title.isNullOrEmpty()) {
            val range = nextXmltv.timeRangeLabel() ?: ""
            return if (range.isEmpty()) nextXmltv.title else "$range ${nextXmltv.title}"
        }
        return nextEpg?.trim() ?: ""
    }

    @JvmStatic
    fun truncateLabel(text: String?, max: Int): String {
        if (text == null) return ""
        val t = text.trim()
        return if (t.length <= max || max <= 1) t else t.substring(0, max - 1) + "…"
    }
}
