// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.compose.KinoComposePlaybackToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * Entry point for the TV player toolbar ordering & visibility customizer (pure Compose).
 */
internal object TvToolbarOrderDialog {

    @JvmStatic
    fun showTvToolbarOrderDialog(a: KinoAppHost) {
        AppDialog.Builder(a)
            .setTitle("播放工具栏排列")
            .setItems(arrayOf("点播工具栏", "直播工具栏")) { _, which ->
                KinoComposePlaybackToolModals.showToolbarOrder(a, which == 1, null, null)
            }
            .show()
    }

    @JvmStatic
    fun showTvToolbarOrderDialogForPlayer(
        a: KinoAppHost,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        KinoComposePlaybackToolModals.showToolbarOrder(a, a.isLivePlaybackActive, onApplied, onBackToMore)
    }
}
