// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

/**
 * Thread-safe live playback stage & netdisk rate-limit telemetry shared between
 * media engines (MoviePlayer, KinoIsoEngine, NetdiskRangeReadAhead) and PlayerChrome.
 */
object KinoPlaybackStageTracker {
    @Volatile
    private var stageLabel: String = ""

    @Volatile
    private var rateLimited: Boolean = false

    @Volatile
    private var rateLimitHint: String = ""

    @JvmStatic
    fun reset() {
        stageLabel = ""
        rateLimited = false
        rateLimitHint = ""
    }

    @JvmStatic
    fun setStage(label: String?) {
        stageLabel = label?.trim().orEmpty()
    }

    @JvmStatic
    fun clearStage() {
        stageLabel = ""
    }

    @JvmStatic
    fun markRateLimited(hint: String?) {
        rateLimited = true
        rateLimitHint = hint?.trim().takeUnless { it.isNullOrEmpty() }
            ?: "当前夸克线路疑似限速，建议切换线路"
    }

    @JvmStatic
    fun isRateLimited(): Boolean = rateLimited

    @JvmStatic
    fun currentRateLimitHint(): String = rateLimitHint

    @JvmStatic
    fun currentBannerText(): String {
        val stage = stageLabel
        if (stage.isNotEmpty()) return stage
        return if (rateLimited) rateLimitHint else ""
    }
}
