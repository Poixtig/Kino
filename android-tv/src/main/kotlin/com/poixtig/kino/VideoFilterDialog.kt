// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.compose.KinoComposePlaybackToolModals
import com.poixtig.kino.core.KinoAppHost

/** Entry point for multi-dimension video filter modal (pure Compose). */
internal object VideoFilterDialog {
    @JvmStatic
    fun show(
        a: KinoAppHost?,
        definitions: List<VideoFilters.Definition>?,
        selections: MutableMap<String, String>?,
        changed: Runnable?,
    ) {
        if (a == null || definitions.isNullOrEmpty()) return
        val activeSelections: MutableMap<String, String> = selections ?: LinkedHashMap()
        KinoComposePlaybackToolModals.showVideoFilter(a, definitions, activeSelections, changed)
    }
}
