// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import com.poixtig.kino.*

internal object KinoSourceCheckSummaryAndFormatSupport {
    @JvmStatic
    fun formatStateSummary(counts: IntArray): String {
        val parts = ArrayList<String>()
        for (state in TvSourceCheck.State.values()) {
            val n = counts[state.ordinal]
            if (n > 0) parts.add("${state.label} $n")
        }
        return parts.joinToString("　")
    }

    @JvmStatic
    fun formatMenuMessage(
        quickSummary: String,
        lastFullReport: String,
        totalSites: Int,
        excluded: Int,
        measured: Int,
        normal: Int,
        counts: IntArray,
    ): String {
        return quickSummary +
            lastFullReport +
            "可核验 $totalSites　·　当前参与搜索 ${totalSites - excluded}\n" +
            "已核验 $measured　·　正常响应 $normal　·　尚未核验 ${totalSites - measured}\n" +
            formatStateSummary(counts)
    }

    @JvmStatic
    fun formatDetailRow(
        isSkipped: Boolean,
        displayName: String,
        stateLabel: String,
        ms: Long,
    ): String {
        val prefix = if (isSkipped) "已跳过" else "参与搜索"
        val base = "$prefix　$displayName · $stateLabel"
        return if (ms > 0L) "$base · $ms ms" else base
    }

    @JvmStatic
    fun formatFullPassReport(totalSites: Int, kept: Int, duplicates: Int): String {
        val excludedAbnormal = totalSites - kept - duplicates
        return "上次全量核验 $totalSites · 排除非正常 $excludedAbnormal · 去重 $duplicates · 保留 $kept"
    }

    @JvmStatic
    fun mapOutcomeToState(
        outcome: SearchCoordinator.Outcome,
        errorState: TvSourceCheck.State?,
    ): TvSourceCheck.State {
        return when (outcome) {
            SearchCoordinator.Outcome.RESULT -> TvSourceCheck.State.HIT
            SearchCoordinator.Outcome.EMPTY -> TvSourceCheck.State.EMPTY
            SearchCoordinator.Outcome.BUSY -> TvSourceCheck.State.BUSY
            SearchCoordinator.Outcome.TIMEOUT -> TvSourceCheck.State.TIMEOUT
            SearchCoordinator.Outcome.VERIFICATION_REQUIRED -> TvSourceCheck.State.AUTH
            else -> errorState ?: TvSourceCheck.State.FAILED
        }
    }
}
