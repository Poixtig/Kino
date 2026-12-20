/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

/**
 * Pure-JVM testable model of the 3-tier inline workbench state and deterministic DPAD focus
 * navigation chain: primary <-> tier1 <-> tier2 <-> tier3_controls <-> tier3_grid.
 */
internal open class TvV17DetailWorkbenchState {
    companion object {
        const val SECTION_BACK = -1
        const val SECTION_PRIMARY = 0
        const val SECTION_TIER1 = 1
        const val SECTION_TIER2 = 2
        const val SECTION_TIER3_CONTROLS = 3
        const val SECTION_TIER3_GRID = 4
    }

    @JvmField var warehouseLabel: String = "默认片库"
    @JvmField val sourceKeys: MutableList<String> = ArrayList()
    @JvmField var activeSourceIdx: Int = -1
    @JvmField var focusedTier1Idx: Int = 0 // 0 = warehouse pill, >= 1 = sourceKeys[i - 1]

    @JvmField var lineCount: Int = 0
    @JvmField var activeLineIdx: Int = 0
    @JvmField var focusedTier2Idx: Int = 0

    @JvmField var totalEpisodes: Int = 0
    @JvmField var pageSize: Int = EpisodeSelection.SMALL_PAGE_SIZE
    @JvmField var activePage: Int = 0
    @JvmField var columns: Int = 5
    @JvmField var descending: Boolean = false
    @JvmField var focusedTier3ControlIdx: Int = 0 // 0..pageCount-1 = ranges, pageCount = order, pageCount+1 = scrape
    @JvmField var focusedEpisodeIndex: Int = 0 // index within active page [0..pageItems-1]

    @JvmField var currentSection: Int = SECTION_PRIMARY
    @JvmField var focusedPrimaryIdx: Int = 0 // 0 = play, 1 = favorite, 2 = all-source-search, 3 = scrape, 4 = seasons
    @JvmField var primaryCount: Int = 4

    fun setSources(keys: List<String>?, activeIdx: Int) {
        sourceKeys.clear()
        if (keys != null) sourceKeys.addAll(keys)
        activeSourceIdx =
            if (activeIdx in 0 until sourceKeys.size) {
                activeIdx
            } else if (sourceKeys.isEmpty()) {
                -1
            } else {
                0
            }
        val maxTier1 = sourceKeys.size
        if (focusedTier1Idx > maxTier1) focusedTier1Idx = maxOf(0, maxTier1)
    }

    fun bindSource(sourceIdx: Int, lines: Int, activeLine: Int, episodesOnLine: Int, cols: Int) {
        if (sourceIdx in 0 until sourceKeys.size) {
            activeSourceIdx = sourceIdx
            focusedTier1Idx = sourceIdx + 1
        }
        lineCount = maxOf(0, lines)
        activeLineIdx = if (lineCount > 0) activeLine.coerceIn(0, lineCount - 1) else 0
        focusedTier2Idx = activeLineIdx
        totalEpisodes = maxOf(0, episodesOnLine)
        pageSize = maxOf(1, EpisodeSelection.pageSizeFor(totalEpisodes))
        columns = maxOf(1, cols)
        activePage = EpisodeSelection.boundPage(activePage, totalEpisodes)
        focusedEpisodeIndex = 0
        focusedTier3ControlIdx = minOf(activePage, maxOf(0, tier3ControlCount() - 1))
    }

    fun selectLine(lineIdx: Int, episodesOnLine: Int, page: Int, cols: Int) {
        if (lineCount > 0) {
            activeLineIdx = lineIdx.coerceIn(0, lineCount - 1)
            focusedTier2Idx = activeLineIdx
        }
        totalEpisodes = maxOf(0, episodesOnLine)
        pageSize = maxOf(1, EpisodeSelection.pageSizeFor(totalEpisodes))
        activePage = EpisodeSelection.boundPage(page, totalEpisodes)
        columns = maxOf(1, cols)
        focusedEpisodeIndex = 0
        focusedTier3ControlIdx = minOf(activePage, maxOf(0, tier3ControlCount() - 1))
    }

    fun pageCount(): Int {
        val safePageSize = maxOf(1, pageSize)
        return if (totalEpisodes <= 0) 0 else (totalEpisodes + safePageSize - 1) / safePageSize
    }

    fun rangePillCount(): Int = if (totalEpisodes > maxOf(1, pageSize)) pageCount() else 0

    fun tier3ControlCount(): Int = if (totalEpisodes <= 0) 0 else rangePillCount() + 2

    fun currentPageItemCount(): Int {
        if (totalEpisodes <= 0) return 0
        val safePageSize = maxOf(1, pageSize)
        val start = activePage * safePageSize
        return maxOf(0, minOf(safePageSize, totalEpisodes - start))
    }

    fun currentFocusTag(): String {
        if (currentSection == SECTION_BACK) return "detail-back"
        if (currentSection == SECTION_PRIMARY) {
            return when (focusedPrimaryIdx) {
                0 -> "detail-play"
                1 -> "detail-favorite"
                2 -> "detail-all-source-search"
                3 -> "detail-scrape-trigger"
                else -> "detail-seasons-trigger"
            }
        }
        if (currentSection == SECTION_TIER1) {
            if (focusedTier1Idx <= 0 || sourceKeys.isEmpty()) return "detail-warehouse-switch"
            val idx = minOf(focusedTier1Idx - 1, sourceKeys.size - 1)
            return "detail-source:${sourceKeys[idx]}"
        }
        if (currentSection == SECTION_TIER2) {
            if (lineCount <= 0) return currentFocusTagFallbackAbove(SECTION_TIER2)
            val idx = focusedTier2Idx.coerceIn(0, lineCount - 1)
            return "detail-line:$idx"
        }
        if (currentSection == SECTION_TIER3_CONTROLS) {
            val ranges = rangePillCount()
            val idx = focusedTier3ControlIdx.coerceIn(0, maxOf(0, tier3ControlCount() - 1))
            if (idx < ranges) return "episodes-range:$idx"
            if (idx == ranges) return "episodes-order"
            return "episodes-scrape"
        }
        val items = currentPageItemCount()
        if (items <= 0) return currentFocusTagFallbackAbove(SECTION_TIER3_GRID)
        val idx = focusedEpisodeIndex.coerceIn(0, items - 1)
        return "episode:$activeLineIdx:${activePage * maxOf(1, pageSize) + idx}"
    }

    private fun currentFocusTagFallbackAbove(failedSection: Int): String {
        if (failedSection > SECTION_TIER2 && lineCount > 0) {
            return "detail-line:${activeLineIdx.coerceIn(0, lineCount - 1)}"
        }
        return "detail-warehouse-switch"
    }

    fun moveDown() {
        when (currentSection) {
            SECTION_BACK -> currentSection = SECTION_PRIMARY
            SECTION_PRIMARY -> {
                currentSection = SECTION_TIER1
                focusedTier1Idx =
                    if (activeSourceIdx in 0 until sourceKeys.size) activeSourceIdx + 1 else 0
            }
            SECTION_TIER1 -> {
                if (lineCount > 0) {
                    currentSection = SECTION_TIER2
                    focusedTier2Idx = activeLineIdx.coerceIn(0, lineCount - 1)
                } else if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS
                } else if (currentPageItemCount() > 0) {
                    currentSection = SECTION_TIER3_GRID
                }
            }
            SECTION_TIER2 -> {
                if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS
                    focusedTier3ControlIdx =
                        if (rangePillCount() > 0) minOf(activePage, rangePillCount() - 1) else 0
                } else if (currentPageItemCount() > 0) {
                    currentSection = SECTION_TIER3_GRID
                    focusedEpisodeIndex = 0
                }
            }
            SECTION_TIER3_CONTROLS -> {
                val items = currentPageItemCount()
                if (items > 0) {
                    currentSection = SECTION_TIER3_GRID
                    focusedEpisodeIndex = minOf(focusedEpisodeIndex, items - 1)
                }
            }
            SECTION_TIER3_GRID -> {
                val items = currentPageItemCount()
                val safeCols = maxOf(1, columns)
                val next = focusedEpisodeIndex + safeCols
                if (next < items) {
                    focusedEpisodeIndex = next
                } else {
                    val row = focusedEpisodeIndex / safeCols
                    val lastRow = maxOf(0, (items - 1) / safeCols)
                    if (row < lastRow) {
                        focusedEpisodeIndex = items - 1
                    }
                }
            }
        }
    }

    fun moveUp() {
        when (currentSection) {
            SECTION_TIER3_GRID -> {
                val prev = focusedEpisodeIndex - maxOf(1, columns)
                if (prev >= 0) {
                    focusedEpisodeIndex = prev
                } else if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS
                } else if (lineCount > 0) {
                    currentSection = SECTION_TIER2
                } else {
                    currentSection = SECTION_TIER1
                }
            }
            SECTION_TIER3_CONTROLS -> {
                currentSection = if (lineCount > 0) SECTION_TIER2 else SECTION_TIER1
            }
            SECTION_TIER2 -> currentSection = SECTION_TIER1
            SECTION_TIER1 -> currentSection = SECTION_PRIMARY
            SECTION_PRIMARY -> currentSection = SECTION_BACK
        }
    }

    fun moveLeft() {
        when (currentSection) {
            SECTION_PRIMARY -> focusedPrimaryIdx = maxOf(0, focusedPrimaryIdx - 1)
            SECTION_TIER1 -> focusedTier1Idx = maxOf(0, focusedTier1Idx - 1)
            SECTION_TIER2 -> focusedTier2Idx = maxOf(0, focusedTier2Idx - 1)
            SECTION_TIER3_CONTROLS ->
                focusedTier3ControlIdx = maxOf(0, focusedTier3ControlIdx - 1)
            SECTION_TIER3_GRID -> {
                val col = focusedEpisodeIndex % maxOf(1, columns)
                if (col > 0) focusedEpisodeIndex--
            }
        }
    }

    fun moveRight() {
        when (currentSection) {
            SECTION_PRIMARY ->
                focusedPrimaryIdx = minOf(maxOf(0, primaryCount - 1), focusedPrimaryIdx + 1)
            SECTION_TIER1 ->
                focusedTier1Idx = minOf(sourceKeys.size, focusedTier1Idx + 1)
            SECTION_TIER2 -> {
                if (lineCount > 0) focusedTier2Idx = minOf(lineCount - 1, focusedTier2Idx + 1)
            }
            SECTION_TIER3_CONTROLS -> {
                val max = maxOf(0, tier3ControlCount() - 1)
                focusedTier3ControlIdx = minOf(max, focusedTier3ControlIdx + 1)
            }
            SECTION_TIER3_GRID -> {
                val items = currentPageItemCount()
                val safeCols = maxOf(1, columns)
                val col = focusedEpisodeIndex % safeCols
                if (col < safeCols - 1 && focusedEpisodeIndex + 1 < items) {
                    focusedEpisodeIndex++
                }
            }
        }
    }
}
