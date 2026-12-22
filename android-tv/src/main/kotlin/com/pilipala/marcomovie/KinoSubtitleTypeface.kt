// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared singleton typeface loader for Kino's bundled open-source cinema subtitle & danmaku font
 * (Source Han Sans SC / Noto Sans SC Variable Font, SIL OFL 1.1).
 *
 * Caches discrete variable-font 'wght' axis instances (300..800 in steps of 50) so adjusting the
 * subtitle weight slider updates live glyph weight smoothly while keeping onDraw() zero-allocation.
 */
internal object KinoSubtitleTypeface {
    private const val ASSET_PATH = "fonts/kino_sub_sans_vf.ttf"
    private const val DEFAULT_WGHT = 700

    private val weightCache = HashMap<Int, Typeface>(12)
    private val fallbackRegular: Typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    private val fallbackMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val fallbackBold: Typeface = Typeface.create("sans-serif", Typeface.BOLD)

    /** Maps UI weight percentage (0..100, default 45) to a discrete variable font 'wght' bucket. */
    @JvmStatic
    fun weightPercentToAxis(weightPercent: Int): Int {
        val clamped = max(0, min(100, weightPercent))
        val rawAxis = 300f + (clamped / 100f) * 500f
        val snapped = (rawAxis / 50f).roundToInt() * 50
        return max(300, min(800, snapped))
    }

    @JvmStatic
    fun get(context: Context?): Typeface = getByAxisWeight(context, DEFAULT_WGHT)

    @JvmStatic
    fun get(context: Context?, weightPercent: Int): Typeface =
        getByAxisWeight(context, weightPercentToAxis(weightPercent))

    private fun fallbackForAxis(wght: Int): Typeface =
        when {
            wght >= 650 -> fallbackBold
            wght >= 450 -> fallbackMedium
            else -> fallbackRegular
        }

    private fun getByAxisWeight(context: Context?, wght: Int): Typeface {
        val bucket = max(300, min(800, (wght / 50) * 50))
        synchronized(weightCache) {
            weightCache[bucket]?.let { return it }
            val loaded =
                try {
                    if (context != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        Typeface.Builder(context.applicationContext.assets, ASSET_PATH)
                            .setFontVariationSettings("'wght' $bucket")
                            .build()
                    } else {
                        null
                    }
                } catch (_: Throwable) {
                    null
                }
            val resolved = loaded ?: fallbackForAxis(bucket)
            weightCache[bucket] = resolved
            return resolved
        }
    }
}
