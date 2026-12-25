// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.Uri
import com.poixtig.kino.compose.KinoComposePlaybackToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * Entry point for online subtitle search & phone QR upload modal (pure Compose).
 */
internal object TvOnlineSubtitleDialog {
    interface Callback {
        fun onMounted(
            picked: KinoOnlineSubtitleClient.Result,
            localUri: Uri,
            mime: String,
            fromPhoneUpload: Boolean,
        )

        fun onClearSaved()
    }

    @JvmStatic
    fun show(
        a: KinoAppHost?,
        videoCacheKey: String?,
        initialQuery: String?,
        quickQueries: List<String>?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long,
        currentSaved: SubtitlePreferenceStore.ExternalBinding?,
        callback: Callback?,
    ) {
        if (a == null || !a.isHostAlive()) return
        KinoComposePlaybackToolModals.showOnlineSubtitle(
            a = a,
            initialQuery = initialQuery?.trim().orEmpty(),
            quickQueries = quickQueries,
            imdbId = imdbId,
            season = season,
            episode = episode,
            videoDurationMs = videoDurationMs,
            currentSaved = currentSaved,
            callback = callback,
        )
    }
}
