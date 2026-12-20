// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Browse position is independent of the last episode actually played. */
internal class EpisodeSelection {
    @JvmField var line: String = ""
    @JvmField var page: Int = 0
    @JvmField var selected: Boolean = false

    fun select(name: String, group: Int, count: Int) {
        line = name
        page = boundPage(group, count)
        selected = true
    }

    companion object {
        const val SMALL_PAGE_THRESHOLD = 100
        const val SMALL_PAGE_SIZE = 10
        const val LARGE_PAGE_SIZE = 20

        /** <= 100 episodes: 10 per page; > 100 episodes: 20 per page. */
        @JvmStatic
        fun pageSizeFor(count: Int): Int =
            if (count > SMALL_PAGE_THRESHOLD) LARGE_PAGE_SIZE else SMALL_PAGE_SIZE

        @JvmStatic
        fun pageCountFor(count: Int): Int {
            if (count <= 0) return 0
            val size = pageSizeFor(count)
            return (count + size - 1) / size
        }

        @JvmStatic
        fun boundPage(page: Int, count: Int): Int {
            val size = pageSizeFor(count)
            return maxOf(0, minOf(page, maxOf(0, (count - 1) / size)))
        }

        @JvmStatic
        fun pageFor(originalIndex: Int, count: Int, descending: Boolean): Int {
            val index = maxOf(0, minOf(originalIndex, maxOf(0, count - 1)))
            return (if (descending) maxOf(0, count - 1 - index) else index) / pageSizeFor(count)
        }
    }
}
