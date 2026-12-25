// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.compose.KinoComposeSystemToolModals
import com.poixtig.kino.core.KinoAppHost

/**
 * Entry point for the TV Navigation Bar customizer modal (pure Compose).
 */
internal object TvNavCustomizeDialog {
    @JvmField val DIALOG_MAX_WIDTH_DP: Int = 610

    @JvmStatic
    fun show(a: KinoAppHost?, onDone: Runnable?) {
        if (a == null || !a.isHostAlive()) return
        KinoComposeSystemToolModals.showNavCustomize(a, onDone)
    }
}
