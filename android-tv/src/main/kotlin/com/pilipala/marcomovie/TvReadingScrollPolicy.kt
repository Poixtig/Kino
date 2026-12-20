// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Read prose by almost one viewport while preserving two lines of visual context. */
internal object TvReadingScrollPolicy {
    @JvmStatic
    fun step(viewport: Int, lineHeight: Int, minimum: Int): Int {
        if (viewport <= 0) return 0
        val line = maxOf(1, lineHeight)
        val lines = maxOf(1, viewport / line - 2)
        return minOf(viewport, maxOf(minOf(minimum, viewport), lines * line))
    }
}
