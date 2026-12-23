// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

/** Time-window policy shared by touch clicks and non-repeated remote confirmations. */
internal object TvSearchInput {
    const val DOUBLE_CLICK_MS = 500L

    @JvmStatic
    fun isDoubleClick(previous: Long, now: Long): Boolean =
        previous > 0L && now >= previous && now - previous <= DOUBLE_CLICK_MS
}
