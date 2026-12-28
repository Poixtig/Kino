// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.ui

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Modular Kotlin playback HUD support components extracted from PlaybackControls.java:
 * - KinoDramaSpeedSession: per-drama playback speed memory with clamping and reset semantics
 */
class KinoDramaSpeedSession {

    private var activeDramaKey: String = ""
    private var speed: Float = 1.0f

    @Synchronized
    fun onEnterDramaPlayback(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ): Float {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) {
            activeDramaKey = key
            speed = 1.0f
        }
        return speed
    }

    @Synchronized
    fun onEnterDetailPage(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ) {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) {
            activeDramaKey = ""
            speed = 1.0f
        }
    }

    @Synchronized
    fun setSpeedForDrama(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
        newSpeed: Float,
    ) {
        val clamped =
            if (newSpeed.isNaN() || newSpeed.isInfinite() || newSpeed <= 0f) {
                1.0f
            } else {
                max(0.5f, min(2.0f, newSpeed))
            }
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty()) {
            activeDramaKey = ""
            speed = 1.0f
            return
        }
        activeDramaKey = key
        speed = clamped
    }

    @Synchronized
    fun getSpeedForDrama(
        siteKey: String?,
        videoId: String?,
        rawTitle: String?,
        cleanTitle: String?,
    ): Float {
        val key = buildDramaKey(siteKey, videoId, rawTitle, cleanTitle)
        if (key.isEmpty() || key != activeDramaKey) return 1.0f
        return speed
    }

    @Synchronized
    fun reset() {
        activeDramaKey = ""
        speed = 1.0f
    }

    companion object {
        private val TITLE_STRIP_REGEX = Regex("[\\s·•:：,，.。!！?？\\-_—()（）\\[\\]【】《》]+")

        @JvmStatic
        fun buildDramaKey(
            siteKey: String?,
            videoId: String?,
            rawTitle: String?,
            cleanTitle: String?,
        ): String {
            val sKey = siteKey?.trim() ?: ""
            if (sKey == "live") return ""
            val id = videoId?.trim() ?: ""
            val placeholderId = id.isEmpty() || id == "0" || id == "1"
            val raw = rawTitle?.trim() ?: ""
            val clean = cleanTitle?.trim() ?: ""
            val titleSeed = if (clean.isNotEmpty()) clean else raw
            val normTitle = titleSeed.lowercase(Locale.ROOT).replace(TITLE_STRIP_REGEX, "")
            if (placeholderId && normTitle.isEmpty()) return ""
            return "$sKey|${if (placeholderId) "" else id}|$normTitle"
        }
    }
}
