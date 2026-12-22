// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface
import android.os.Build

/**
 * Shared singleton typeface loader for Kino's bundled open-source cinema subtitle & danmaku font
 * (Source Han Sans SC / Noto Sans SC Variable Font, SIL OFL 1.1, optical wght=500 Medium).
 *
 * Avoids Android TV OEM system font inconsistencies and double-bold smudging while keeping
 * onDraw() strictly zero-allocation.
 */
internal object KinoSubtitleTypeface {
    private const val ASSET_PATH = "fonts/kino_sub_sans_vf.ttf"
    private const val SUBTITLE_WEIGHT_SETTINGS = "'wght' 500"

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
                    if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Typeface.Builder(context.applicationContext.assets, ASSET_PATH)
                            .setFontVariationSettings(SUBTITLE_WEIGHT_SETTINGS)
                            .build()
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
