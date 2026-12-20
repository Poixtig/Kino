// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

internal object TvSeekPreviewGeometry {
    /** Leave room for the timestamp, the node and its gap; retain the 16:9 image aspect ratio. */
    @JvmStatic
    fun width(preferred: Int, safeWidth: Int, safeTop: Int, nodeTop: Int, gap: Int, caption: Int): Int {
        val above = maxOf(0, nodeTop - gap - safeTop - caption)
        return maxOf(0, minOf(minOf(preferred, safeWidth), (above * 16L / 9L).toInt()))
    }

    @JvmStatic
    fun left(center: Int, width: Int, safeLeft: Int, safeRight: Int): Int =
        maxOf(safeLeft, minOf(center - width / 2, safeRight - width))
}
