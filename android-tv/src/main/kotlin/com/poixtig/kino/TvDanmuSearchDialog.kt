// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import com.poixtig.kino.compose.KinoComposePlaybackToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * Entry point for manual danmaku search modal (pure Compose).
 */
internal object TvDanmuSearchDialog {
    fun interface SelectionCallback {
        fun onEpisodeSelected(candidate: DanmuProvider.Candidate)
    }

    @JvmStatic
    fun show(
        a: KinoAppHost?,
        provider: DandanplayProvider?,
        rawTitle: String?,
        episodeName: String?,
        currentEpisodeNumber: Int,
        callback: SelectionCallback?,
    ): Dialog? {
        if (a == null || provider == null) return null
        if (provider.configuredOrigins.isEmpty()) {
            a.showToast("尚未配置弹幕服务源，请先在「弹幕偏好设置」中填写服务地址")
            return null
        }
        return KinoComposePlaybackToolModals.showDanmuSearch(
            a = a,
            provider = provider,
            rawTitle = rawTitle,
            episodeName = episodeName,
            callback = callback,
        )
    }
}
