/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View

/**
 * D-pad focus graph wiring and directional key routing extracted from [HomeScreen].
 * Deduplicates grid-row wiring between incremental appends and full navigation passes and adds
 * bounds guards for empty inline-filter rows.
 */
object KinoHomeFocusNavigator {
    @JvmStatic
    fun horizontal(line: List<View>) {
        for (i in line.indices) {
            line[i].nextFocusLeftId = line[maxOf(0, i - 1)].id
            line[i].nextFocusRightId = line[minOf(line.size - 1, i + 1)].id
        }
    }

    @JvmStatic
    fun topTarget(home: HomeScreen): View? {
        val tags =
            arrayOf(
                "home-curated-hero-play",
                "home-curated-history:0",
                "home-history:0",
                "home-curated-drama:0",
                "home-tab:0",
                "source-switcher",
            )
        for (tag in tags) {
            val target = home.a.root.findViewWithTag<View>(tag)
            if (target != null && target.isShown && target.isFocusable && target.isEnabled) {
                return target
            }
        }
        return null
    }

    @JvmStatic
    fun activeCuratedShelfRows(home: HomeScreen): List<List<View>> {
        val shelfRows = ArrayList<List<View>>(4)
        if (home.curatedHistoryCards.isNotEmpty() || home.curatedDramaCards.isNotEmpty()) {
            val firstRow =
                ArrayList<View>(home.curatedHistoryCards.size + home.curatedDramaCards.size)
            firstRow.addAll(home.curatedHistoryCards)
            firstRow.addAll(home.curatedDramaCards)
            shelfRows.add(firstRow)
        }
        if (home.curatedMovieCards.isNotEmpty()) shelfRows.add(home.curatedMovieCards)
        if (home.curatedAnimeCards.isNotEmpty()) shelfRows.add(home.curatedAnimeCards)
        if (home.curatedVarietyCards.isNotEmpty()) shelfRows.add(home.curatedVarietyCards)
        return shelfRows
    }

    @JvmStatic
    fun firstVisibleCuratedFocusTarget(home: HomeScreen): View? {
        if (home.curatedHeroBtn != null && home.curatedHeroBtn.isShown) return home.curatedHeroBtn
        if (home.curatedHistoryCards.isNotEmpty()) return home.curatedHistoryCards[0]
        if (home.curatedDramaCards.isNotEmpty()) return home.curatedDramaCards[0]
        if (home.curatedMovieCards.isNotEmpty()) return home.curatedMovieCards[0]
        if (home.curatedAnimeCards.isNotEmpty()) return home.curatedAnimeCards[0]
        if (home.curatedVarietyCards.isNotEmpty()) return home.curatedVarietyCards[0]
        if (home.historyCards.isNotEmpty()) return home.historyCards[0]
        val sourceLibraryVisible =
            home.sourceLibraryHost == null || home.sourceLibraryHost.visibility == View.VISIBLE
        if (sourceLibraryVisible) {
            return if (home.tabs.isEmpty()) home.source else home.selectedTab()
        }
        return null
    }

    @JvmStatic
    fun wireGridRowsFrom(home: HomeScreen, firstRow: Int) {
        val tvLeftDock = home.a.homeDock != null && home.a.homeDock.tvLeft
        val inlineExpanded =
            home.inlineFilters != null
                && home.inlineFilters.expanded()
                && home.inlineFilters.rows.isNotEmpty()
                && home.inlineFilters.rows[home.inlineFilters.rows.size - 1].isNotEmpty()
        val inlineSummary = home.inlineFilters != null && home.inlineFilters.summaryShown()
        val lastInlineRow = if (inlineExpanded) home.inlineFilters.rows.size - 1 else -1

        for (r in maxOf(0, firstRow) until home.rows.size) {
            val row = home.rows[r]
            horizontal(row)
            for (c in row.indices) {
                val card = row[c]
                card.nextFocusUpId =
                    if (r == 0) {
                        when {
                            home.earlier.isShown -> home.earlier.id
                            inlineExpanded ->
                                (home.inlineFilters
                                    .nearest(home.inlineFilters.rows[lastInlineRow], card)?.id ?: View.NO_ID)
                            inlineSummary -> home.inlineFilters.expandButton?.id ?: home.selectedTab().id
                            else -> home.selectedTab().id
                        }
                    } else {
                        val prevRow = home.rows[r - 1]
                        prevRow[minOf(c, prevRow.size - 1)].id
                    }
                card.nextFocusDownId =
                    if (r + 1 < home.rows.size) {
                        val nextRow = home.rows[r + 1]
                        nextRow[minOf(c, nextRow.size - 1)].id
                    } else if (home.more.isShown) {
                        home.more.id
                    } else {
                        card.id
                    }
            }
            if (tvLeftDock && row.isNotEmpty()) home.a.homeDock.leftEdge(row[0], false)
        }
        val aboveGridId =
            when {
                inlineExpanded -> home.inlineFilters.rows[lastInlineRow][0].id
                inlineSummary -> home.inlineFilters.expandButton?.id ?: home.selectedTab().id
                else -> home.selectedTab().id
            }
        home.earlier.nextFocusUpId = aboveGridId
        home.earlier.nextFocusDownId =
            if (home.rows.isEmpty() || home.rows[0].isEmpty()) home.more.id else home.rows[0][0].id
        home.more.nextFocusUpId =
            if (home.rows.isEmpty() || home.rows[home.rows.size - 1].isEmpty()) {
                aboveGridId
            } else {
                home.rows[home.rows.size - 1][0].id
            }
        home.more.nextFocusDownId = home.more.id
    }

    @JvmStatic
    fun wireNavigation(home: HomeScreen, firstRow: Int) {
        val a = home.a
        val nav = a.root.findViewWithTag<View>("nav-home")
        if (nav != null && nav.id == View.NO_ID) nav.id = View.generateViewId()
        val tvLeftDock = a.homeDock != null && a.homeDock.tvLeft
        val topDockActive = !tvLeftDock && a.useTopDock() && a.homeDock != null
        val topLabeledDock = topDockActive && a.homeDock.tvTopLabeled
        val topDockHomeIdx =
            if (topDockActive && a.homeDock.items.isNotEmpty()) {
                maxOf(0, minOf(a.homeDock.homeIndex, a.homeDock.items.size - 1))
            } else {
                0
            }
        val topDockHomeId =
            if (topDockActive && a.homeDock.items.isNotEmpty()) {
                a.homeDock.items[topDockHomeIdx].id
            } else {
                View.NO_ID
            }
        val revealTopBarOnUp: View.OnKeyListener? =
            if (topLabeledDock) {
                View.OnKeyListener { _, keyCode, ev ->
                    if (ev.action == KeyEvent.ACTION_DOWN
                        && keyCode == KeyEvent.KEYCODE_DPAD_UP
                        && a.homeDock != null
                    ) {
                        a.homeDock.revealTopBarFromUp()
                        true
                    } else {
                        false
                    }
                }
            } else {
                null
            }
        val stackedHistory = !tvLeftDock && a.useBottomDock()
        val sourceLibraryVisible =
            home.sourceLibraryHost == null || home.sourceLibraryHost.visibility == View.VISIBLE

        val curatedShelfRows = activeCuratedShelfRows(home)
        val afterAllCuratedId =
            when {
                home.historyCards.isNotEmpty() -> home.historyCards[0].id
                sourceLibraryVisible -> home.source.id
                else -> View.NO_ID
            }
        val firstAfterHeroId =
            if (curatedShelfRows.isNotEmpty()) curatedShelfRows[0][0].id else afterAllCuratedId

        val heroBtn = home.curatedHeroBtn
        if (heroBtn != null) {
            heroBtn.nextFocusUpId = if (topDockHomeId != View.NO_ID) topDockHomeId else heroBtn.id
            heroBtn.setOnKeyListener(revealTopBarOnUp)
            heroBtn.nextFocusDownId =
                if (firstAfterHeroId != View.NO_ID) firstAfterHeroId else heroBtn.id
            if (tvLeftDock && home.curatedHeroIndex <= 0) {
                a.homeDock.leftEdge(heroBtn, false)
            } else {
                heroBtn.nextFocusLeftId = View.NO_ID
            }
            heroBtn.nextFocusRightId = View.NO_ID
        }

        val firstRowExists =
            home.curatedHistoryCards.isNotEmpty() || home.curatedDramaCards.isNotEmpty()
        for (s in curatedShelfRows.indices) {
            val shelfRow = curatedShelfRows[s]
            horizontal(shelfRow)
            val hasUpperShelf = s > 0
            val hasLowerShelf =
                s + 1 < curatedShelfRows.size
                    || (s == 0 && firstRowExists && home.pendingColdMovieShelf != null)
            val isTopContentRow = s == 0 && heroBtn == null
            for (i in shelfRow.indices) {
                val c = shelfRow[i]
                c.nextFocusUpId =
                    when {
                        hasUpperShelf -> {
                            val upperRow = curatedShelfRows[s - 1]
                            upperRow[minOf(i, upperRow.size - 1)].id
                        }
                        heroBtn != null -> heroBtn.id
                        topDockActive ->
                            a.homeDock.items[minOf(i, a.homeDock.items.size - 1)].id
                        else -> c.id
                    }
                c.setOnKeyListener(if (isTopContentRow) revealTopBarOnUp else null)
                c.nextFocusDownId =
                    when {
                        hasLowerShelf -> View.NO_ID
                        afterAllCuratedId != View.NO_ID -> afterAllCuratedId
                        else -> c.id
                    }
            }
            if (tvLeftDock && shelfRow.isNotEmpty()) {
                a.homeDock.leftEdge(shelfRow[0], false)
            }
        }

        val aboveHistoryId =
            when {
                curatedShelfRows.isNotEmpty() -> curatedShelfRows[curatedShelfRows.size - 1][0].id
                heroBtn != null -> heroBtn.id
                else -> View.NO_ID
            }

        horizontal(home.historyCards)
        for (i in home.historyCards.indices) {
            val card = home.historyCards[i]
            card.nextFocusUpId =
                when {
                    stackedHistory ->
                        (if (i == 0) home.allHistory else home.historyCards[i - 1]).id
                    aboveHistoryId != View.NO_ID -> aboveHistoryId
                    topDockActive ->
                        a.homeDock.items[minOf(i, a.homeDock.items.size - 1)].id
                    else -> card.id
                }
            card.setOnKeyListener(
                if (aboveHistoryId == View.NO_ID && (!stackedHistory || i == 0)) {
                    revealTopBarOnUp
                } else {
                    null
                },
            )
            card.nextFocusDownId =
                if (stackedHistory && i + 1 < home.historyCards.size) {
                    home.historyCards[i + 1].id
                } else {
                    home.source.id
                }
            if (stackedHistory) {
                card.nextFocusLeftId = card.id
                card.nextFocusRightId = card.id
            }
        }
        if (home.historyCards.isNotEmpty()) {
            val lastHistory = home.historyCards[home.historyCards.size - 1]
            if (!stackedHistory) lastHistory.nextFocusRightId = home.allHistory.id
            home.allHistory.nextFocusLeftId =
                if (stackedHistory) home.allHistory.id else lastHistory.id
            home.allHistory.nextFocusDownId =
                if (stackedHistory) home.historyCards[0].id else home.source.id
            if (aboveHistoryId != View.NO_ID) {
                home.allHistory.nextFocusUpId = aboveHistoryId
                home.allHistory.setOnKeyListener(null)
            } else if (topDockActive) {
                home.allHistory.nextFocusUpId = a.homeDock.items[a.homeDock.items.size - 1].id
                home.allHistory.setOnKeyListener(revealTopBarOnUp)
            }
        }

        val sourceUpId =
            if (home.historyCards.isEmpty()) {
                when {
                    aboveHistoryId != View.NO_ID -> aboveHistoryId
                    topDockHomeId != View.NO_ID -> topDockHomeId
                    else -> home.source.id
                }
            } else {
                home.historyCards[if (stackedHistory) home.historyCards.size - 1 else 0].id
            }
        home.source.nextFocusUpId = sourceUpId
        home.source.setOnKeyListener(
            if (home.historyCards.isEmpty() && aboveHistoryId == View.NO_ID) revealTopBarOnUp else null,
        )
        home.source.nextFocusDownId = home.selectedTab().id

        val filterToggle = home.filterToggle
        val filterToggleShown = filterToggle != null && filterToggle.isShown
        if (filterToggleShown) {
            home.source.nextFocusRightId = filterToggle.id
            filterToggle.nextFocusLeftId = home.source.id
            filterToggle.nextFocusRightId = filterToggle.id
            filterToggle.nextFocusUpId = sourceUpId
            filterToggle.setOnKeyListener(
                if (home.historyCards.isEmpty() && aboveHistoryId == View.NO_ID) {
                    revealTopBarOnUp
                } else {
                    null
                },
            )
        } else {
            home.source.nextFocusRightId = home.source.id
        }

        val libraryAction = home.libraryAction
        if (libraryAction != null && libraryAction.visibility == View.VISIBLE) {
            val previous: View = if (filterToggleShown && filterToggle != null) filterToggle else home.source
            previous.nextFocusRightId = libraryAction.id
            libraryAction.nextFocusLeftId = previous.id
            libraryAction.nextFocusRightId = libraryAction.id
            libraryAction.nextFocusUpId = sourceUpId
            libraryAction.nextFocusDownId =
                if (home.tabs.isEmpty()) libraryAction.id else home.selectedTab().id
            if (home.tabs.isEmpty()) home.source.nextFocusDownId = libraryAction.id
        }

        val contentDownId =
            when {
                home.earlier.isShown -> home.earlier.id
                home.rows.isEmpty() || home.rows[0].isEmpty() -> if (home.more.isShown) home.more.id else -1
                else -> home.rows[0][0].id
            }
        val inlineExpanded =
            home.inlineFilters != null
                && home.inlineFilters.expanded()
                && home.inlineFilters.rows.isNotEmpty()
        val inlineSummary = home.inlineFilters != null && home.inlineFilters.summaryShown()
        val firstFilterChip = if (inlineExpanded) home.inlineFilters.entryChip(0) else null
        if (filterToggleShown && filterToggle != null) {
            filterToggle.nextFocusDownId =
                firstFilterChip?.id ?: home.selectedTab().id
        }

        for (r in home.filters.lines.indices) {
            val line = home.filters.lines[r]
            horizontal(line)
            if (line.isNotEmpty() && r + 1 < home.filters.lines.size) {
                val nextLine = home.filters.lines[r + 1]
                if (nextLine.isNotEmpty()) {
                    line[line.size - 1].nextFocusRightId = nextLine[0].id
                }
            }
            if (line.isNotEmpty() && r > 0) {
                val prevLine = home.filters.lines[r - 1]
                if (prevLine.isNotEmpty()) {
                    line[0].nextFocusLeftId = prevLine[prevLine.size - 1].id
                }
            }
            for (tab in line) {
                tab.nextFocusUpId =
                    if (r == 0) {
                        home.source.id
                    } else {
                        home.filters.nearest(home.filters.lines[r - 1], tab)?.id ?: View.NO_ID
                    }
                var downId =
                    when {
                        firstFilterChip != null -> firstFilterChip.id
                        inlineSummary -> home.inlineFilters.expandButton?.id ?: home.selectedTab().id
                        contentDownId != -1 -> contentDownId
                        else -> tab.id
                    }
                if (r + 1 < home.filters.lines.size) {
                    val below = home.filters.nearest(home.filters.lines[r + 1], tab)
                    if (below != null && below.right > tab.left && below.left < tab.right) {
                        downId = below.id
                    }
                }
                tab.nextFocusDownId = downId
            }
        }

        if (inlineExpanded) {
            for (r in home.inlineFilters.rows.indices) {
                val line = home.inlineFilters.rows[r]
                horizontal(line)
                for (option in line) {
                    val filterButton = home.filters.findViewWithTag<View>("home-filters")
                    option.nextFocusUpId =
                        if (r == 0) {
                            (filterButton ?: home.selectedTab()).id
                        } else {
                            home.inlineFilters.nearest(home.inlineFilters.rows[r - 1], option)?.id ?: option.id
                        }
                    option.nextFocusDownId =
                        when {
                            r + 1 < home.inlineFilters.rows.size ->
                                home.inlineFilters.nearest(home.inlineFilters.rows[r + 1], option)?.id ?: option.id
                            home.rows.isNotEmpty() && !home.earlier.isShown ->
                                home.inlineFilters.nearest(home.rows[0], option)?.id ?: option.id
                            contentDownId == -1 -> option.id
                            else -> contentDownId
                        }
                }
            }
        } else if (inlineSummary) {
            val expBtn = home.inlineFilters.expandButton
            val rstBtn = home.inlineFilters.resetButton
            if (expBtn != null && rstBtn != null) {
                val actions = listOf<View>(expBtn, rstBtn)
                horizontal(actions)
                val summaryUpId = home.selectedTab().id
                expBtn.nextFocusUpId = summaryUpId
                expBtn.nextFocusDownId = if (contentDownId != -1) contentDownId else expBtn.id
                rstBtn.nextFocusUpId = summaryUpId
                rstBtn.nextFocusDownId = if (contentDownId != -1) contentDownId else rstBtn.id
            }
        }

        wireGridRowsFrom(home, firstRow)

        if (tvLeftDock) {
            a.homeDock.leftEdge(home.source, false)
            if (home.historyCards.isNotEmpty()) a.homeDock.leftEdge(home.historyCards[0], false)
            for (line in home.filters.lines) {
                if (line.isNotEmpty()) a.homeDock.leftEdge(line[0], false)
            }
            if (inlineExpanded) {
                for (line in home.inlineFilters.rows) {
                    if (line.isNotEmpty()) a.homeDock.leftEdge(line[0], false)
                }
            } else if (inlineSummary) {
                a.homeDock.leftEdge(home.inlineFilters.expandButton, false)
            }
            for (row in home.rows) {
                if (row.isNotEmpty()) a.homeDock.leftEdge(row[0], false)
            }
            a.homeDock.leftEdge(home.earlier, false)
            a.homeDock.leftEdge(home.more, false)
        }
    }

    @JvmStatic
    fun navigationKey(a: MainActivity, event: KeyEvent): Boolean {
        val key = event.keyCode
        if (key != KeyEvent.KEYCODE_DPAD_UP
            && key != KeyEvent.KEYCODE_DPAD_DOWN
            && key != KeyEvent.KEYCODE_DPAD_LEFT
            && key != KeyEvent.KEYCODE_DPAD_RIGHT
        ) {
            return false
        }
        val focus = a.currentFocus ?: return false
        if (a.scroll == null) return false
        var parent = focus.parent
        while (parent != null && parent !== a.scroll) parent = parent.parent
        if (parent !== a.scroll) return false
        if (event.action == KeyEvent.ACTION_DOWN
            && a.current != null
            && a.current.retainedHome != null
        ) {
            val home = a.current.retainedHome
            if (focus === home.curatedHeroBtn
                && home.activeHeroList != null
                && HomeScreen.carouselHandlesKey(
                    key,
                    home.activeHeroList.size,
                    home.curatedHeroIndex,
                    a.homeDock != null && a.homeDock.tvLeft,
                )
            ) {
                return false
            }
            home.beginNavigation()
            if (home.moveBetweenShelves(focus, key)) return true
        }
        val id =
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> focus.nextFocusUpId
                KeyEvent.KEYCODE_DPAD_DOWN -> focus.nextFocusDownId
                KeyEvent.KEYCODE_DPAD_LEFT -> focus.nextFocusLeftId
                else -> focus.nextFocusRightId
            }
        val retainedHome = a.current?.retainedHome
        val inCuratedOrHero =
            retainedHome != null && (
                focus === retainedHome.curatedHeroBtn ||
                    retainedHome.curatedHistoryCards.contains(focus) ||
                    retainedHome.curatedDramaCards.contains(focus) ||
                    retainedHome.curatedMovieCards.contains(focus) ||
                    retainedHome.curatedAnimeCards.contains(focus) ||
                    retainedHome.curatedVarietyCards.contains(focus)
            )
        val inLibraryOrFooter =
            retainedHome != null && (
                focus === retainedHome.more ||
                    retainedHome.rows.any { row -> row.contains(focus) }
            )
        if (id == View.NO_ID) {
            if (key == KeyEvent.KEYCODE_DPAD_UP && inCuratedOrHero) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (a.homeDock != null && !a.homeDock.tvLeft && a.homeDock.tvTopLabeled) {
                        a.homeDock.revealTopBarFromUp()
                    } else {
                        a.smoothHomeScroll(0)
                    }
                }
                return true
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && inLibraryOrFooter) {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    retainedHome?.maybeAutoLoadMore()
                }
                return true
            }
            return false
        }
        if (event.action != KeyEvent.ACTION_DOWN) return true
        val target = a.root.findViewById<View>(id)
        if (target == null || !target.isShown || !target.isFocusable) {
            if (key == KeyEvent.KEYCODE_DPAD_UP && inCuratedOrHero) {
                if (a.homeDock != null && !a.homeDock.tvLeft && a.homeDock.tvTopLabeled) {
                    a.homeDock.revealTopBarFromUp()
                } else {
                    a.smoothHomeScroll(0)
                }
                return true
            }
            if (key == KeyEvent.KEYCODE_DPAD_DOWN && inLibraryOrFooter) {
                retainedHome?.maybeAutoLoadMore()
                return true
            }
            return false
        }
        if (key == KeyEvent.KEYCODE_DPAD_DOWN
            && target === focus
            && a.current != null
            && a.current.retainedHome != null
        ) {
            a.current.retainedHome.maybeAutoLoadMore()
        }
        target.requestFocus()
        val tag = target.tag.toString()
        if (key == KeyEvent.KEYCODE_DPAD_UP
            && (tag == "home-curated-hero-play"
                || ((tag.startsWith("home-history:") || tag == "home-history-all")
                    && a.root.findViewWithTag<View>("home-curated-hero-play") == null)
                || (target === focus && a.scroll.scrollY < a.dp(120f)))
        ) {
            a.smoothHomeScroll(0)
        } else if (a.scroll !is TvScrollView) {
            target.requestRectangleOnScreen(
                Rect(0, -a.dp(12f), target.width, target.height + a.dp(12f)),
                false,
            )
        }
        return true
    }
}
