// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.compose.KinoComposePlaybackToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * Entry point for subtitle appearance & style drawer (pure Compose).
 */
internal object KinoPlaybackSubtitleStyleDrawer {

    @JvmStatic
    fun showSubtitleStyleDrawer(
        a: KinoAppHost,
        selectedIndex: Int,
        onSelect: PlayerBubble.IntAction,
    ) {
        KinoComposePlaybackToolModals.showSubtitleStyleDrawer(a, selectedIndex, onSelect)
    }
}
