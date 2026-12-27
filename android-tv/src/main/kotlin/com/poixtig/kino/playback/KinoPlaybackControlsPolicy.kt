// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import com.poixtig.kino.*

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure playback-control decision policies extracted from [PlaybackControls] (skip tap timing,
 * skip capture clamping, marker recreation, seek target hold window, and season resolution).
 */
object KinoPlaybackControlsPolicy {

    const val SKIP_TAP_SCHEDULE_SINGLE = 0
    const val SKIP_TAP_TRIGGER_DOUBLE = 1
    const val SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE = 2

    @JvmStatic
    fun isSeekTimelineFocusable(
        live: Boolean,
        timelineVisible: Boolean,
        progressContainerVisible: Boolean
    ): Boolean = !live && timelineVisible && progressContainerVisible

    @JvmStatic
    fun decideSkipTap(
        pendingActive: Boolean,
        pendingIntro: Boolean,
        pendingAtMs: Long,
        tappedIntro: Boolean,
        nowMs: Long,
        doubleClickWindowMs: Long
    ): Int {
        if (pendingActive && pendingIntro == tappedIntro) {
            val delta = nowMs - pendingAtMs
            if (delta in 0L..doubleClickWindowMs) {
                return SKIP_TAP_TRIGGER_DOUBLE
            }
        }
        if (pendingActive && pendingIntro != tappedIntro) {
            return SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE
        }
        return SKIP_TAP_SCHEDULE_SINGLE
    }

    @JvmStatic
    fun captureSkipSecondsFromPlayback(
        intro: Boolean,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int
    ): Int {
        if (currentPlayerPosMs <= 0) return 0
        if (intro) {
            return VideoSkipStore.clampSkipSeconds(max(1, currentPlayerPosMs / 1000))
        }
        if (currentPlayerDurMs > currentPlayerPosMs) {
            val remain = (currentPlayerDurMs - currentPlayerPosMs) / 1000
            if (remain <= 0) return 1
            if (remain > VideoSkipStore.MAX_SKIP_SECONDS) return -1
            return VideoSkipStore.clampSkipSeconds(remain)
        }
        return VideoSkipStore.clampSkipSeconds(max(1, currentPlayerPosMs / 1000))
    }

    @JvmStatic
    fun resolveSkipDialogWidthPx(
        windowWidthPx: Int,
        maxWidthPx: Int,
        horizontalMarginPx: Int
    ): Int {
        val safeWin = max(240, windowWidthPx)
        val bounded = safeWin - max(0, horizontalMarginPx)
        return max(240, min(bounded, maxWidthPx))
    }

    @JvmStatic
    fun shouldRecreateMarkerHost(
        hasExisting: Boolean,
        sameEpisode: Boolean,
        sameLine: Boolean,
        valid: Boolean
    ): Boolean = !hasExisting || !sameEpisode || !sameLine || !valid

    @JvmStatic
    fun shouldEnableNativeRepeatOne(
        repeatMode: Int,
        noOutroSkip: Boolean,
        endOfEpisodeSleepMode: Boolean
    ): Boolean = repeatMode == 1 && noOutroSkip && !endOfEpisodeSleepMode

    @JvmStatic
    fun shouldCloseDetachedSegmentCache(
        hasTrackedCache: Boolean,
        viewHasSegmentCache: Boolean
    ): Boolean = hasTrackedCache && !viewHasSegmentCache

    @JvmStatic
    fun shouldHoldSeekTargetPosition(
        actualPositionMs: Int,
        seekTargetMs: Int,
        elapsedSinceSeekMs: Long,
        seekInFlight: Boolean
    ): Boolean {
        if (seekTargetMs < 0 || elapsedSinceSeekMs >= 3500L) return false
        if (abs(actualPositionMs - seekTargetMs) <= 2500) return false
        if (!seekInFlight &&
            actualPositionMs > seekTargetMs &&
            elapsedSinceSeekMs > 0L &&
            (actualPositionMs - seekTargetMs).toLong() <= max(2500L, elapsedSinceSeekMs * 2L + 500L)
        ) {
            return false
        }
        return true
    }

    @JvmStatic
    fun resolveEffectiveSeasonForPlayback(
        video: Cms.Video?,
        activeEp: Cms.Episode?,
        title: String?
    ): Int {
        val epName = activeEp?.name
        if (epName != null) {
            val fromEp = TvSeriesScraper.extractSeasonNumber(epName)
            if (fromEp > 0) return fromEp
        }
        val fromVideo = TvSeriesScraper.inferVideoSeasonNumber(video)
        if (fromVideo > 0) return fromVideo
        val sm = com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(title)
        if (sm != null && sm.seasonNumber > 0) return sm.seasonNumber
        return 1
    }
}
