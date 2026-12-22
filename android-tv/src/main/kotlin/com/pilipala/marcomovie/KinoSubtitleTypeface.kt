// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface

/**
 * Shared singleton typeface loader for Kino's bundled open-source cinema subtitle & danmaku font
 * (Resource Han Rounded CN Medium / 思源柔黑 Medium, SIL OFL 1.1).
 *
 * Avoids Android TV OEM system font inconsistencies and double-bold smudging while keeping
 * onDraw() strictly zero-allocation.
 */
internal object KinoSubtitleTypeface {
    private const val ASSET_PATH = "fonts/kino_sub_rounded_medium.ttf"

    @Volatile
    private var cachedMedium: Typeface? = null

    private val fallbackMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    @JvmStatic
    fun get(context: Context?): Typeface {
        cachedMedium?.let { return it }
        synchronized(this) {
            cachedMedium?.let { return it }
            val loaded =
                try {
                    if (context != null) {
                        Typeface.createFromAsset(context.applicationContext.assets, ASSET_PATH)
                    } else {
                        null
                    }
                } catch (_: Throwable) {
                    null
                }
            val resolved = loaded ?: fallbackMedium
            cachedMedium = resolved
            return resolved
        }
    }
}
