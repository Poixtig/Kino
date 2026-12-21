// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Rect
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import kotlin.math.max
import kotlin.math.min

/**
 * Curated home-shelf vertical focus alignment and cross-shelf navigation extracted from
 * [HomeScreen]. Guards `focus` and `a.scroll` against null during fast exit/teardown.
 */
internal object KinoHomeShelfNavigator {

    private fun shelfViewport(card: View?): HomeScreen.CuratedShelfViewport? {
        var parent = card?.parent
        while (parent is View) {
            if (parent is HomeScreen.CuratedShelfViewport) return parent
            parent = parent.parent
        }
        return null
    }

    private fun considerShelf(
        cards: List<View>,
        column: HomeScreen.ShelfColumn<View>,
        initialViewportLeft: Int,
        initialViewportRight: Int,
        xy: IntArray,
    ) {
        if (cards.isEmpty()) return
        var viewportLeft = initialViewportLeft
        var viewportRight = initialViewportRight
        val viewport = shelfViewport(cards[0])
        if (viewport != null) {
            viewport.getLocationOnScreen(xy)
            viewportLeft = max(viewportLeft, xy[0])
            viewportRight = min(viewportRight, xy[0] + viewport.width)
        }
        for (card in cards) {
            if (card.width == 0 || !card.isShown || !card.isEnabled || !card.isFocusable) {
                continue
            }
            card.getLocationOnScreen(xy)
            column.consider(card, xy[0], xy[0] + card.width, viewportLeft, viewportRight)
        }
    }

    @JvmStatic
    fun moveBetweenShelves(home: HomeScreen, focus: View?, key: Int): Boolean {
        if (focus == null) return false
        if (key != KeyEvent.KEYCODE_DPAD_DOWN && key != KeyEvent.KEYCODE_DPAD_UP) return false
        val sequence = ++home.shelfKeySequence
        val down = key == KeyEvent.KEYCODE_DPAD_DOWN
        if (down && (home.curatedHistoryCards.contains(focus) || home.curatedDramaCards.contains(focus))) {
            home.completeColdMovieShelf()
        }
        val shelfRows = home.activeCuratedShelfRows()
        var currentIdx = -1
        for (i in shelfRows.indices) {
            if (shelfRows[i].contains(focus)) {
                currentIdx = i
                break
            }
        }
        if (currentIdx < 0) return false
        val targetIdx = if (down) currentIdx + 1 else currentIdx - 1
        if (targetIdx < 0 || targetIdx >= shelfRows.size) return false

        val targetRow = shelfRows[targetIdx]
        if (targetRow.isEmpty()) return false
        val targetIsSplitFirstRow =
            targetIdx == 0 &&
                home.curatedHistoryCards.isNotEmpty() &&
                home.curatedDramaCards.isNotEmpty()
        val first = targetRow[0]
        if (first.width == 0) {
            val tree = first.viewTreeObserver
            tree.addOnPreDrawListener(
                object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        val currentTree = first.viewTreeObserver
                        if (tree.isAlive) tree.removeOnPreDrawListener(this)
                        else if (currentTree.isAlive) currentTree.removeOnPreDrawListener(this)
                        if (sequence == home.shelfKeySequence &&
                            home.active() &&
                            home.a.current != null &&
                            home.a.current!!.retainedHome === home &&
                            focus.hasFocus() &&
                            first.isAttachedToWindow
                        ) {
                            focusAdjacentShelfRow(home, focus, targetRow, targetIsSplitFirstRow)
                        }
                        return true
                    }
                }
            )
        } else {
            focusAdjacentShelfRow(home, focus, targetRow, targetIsSplitFirstRow)
        }
        return true
    }

    private fun focusAdjacentShelfRow(
        home: HomeScreen,
        focus: View,
        targetRow: List<View>,
        targetIsSplitFirstRow: Boolean,
    ) {
        val scroll = home.a.scroll ?: return
        val xy = IntArray(2)
        scroll.getLocationOnScreen(xy)
        val left = xy[0]
        val right = left + scroll.width
        var sourceLeft = left
        var sourceRight = right
        val from = shelfViewport(focus)
        if (from != null) {
            from.getLocationOnScreen(xy)
            sourceLeft = max(left, xy[0])
            sourceRight = min(right, xy[0] + from.width)
        }
        focus.getLocationOnScreen(xy)
        val column = HomeScreen.ShelfColumn<View>(xy[0], xy[0] + focus.width, sourceLeft, sourceRight)
        if (targetIsSplitFirstRow) {
            considerShelf(home.curatedHistoryCards, column, left, right, xy)
            considerShelf(home.curatedDramaCards, column, left, right, xy)
        } else {
            considerShelf(targetRow, column, left, right, xy)
        }
        val target = column.target ?: return
        from?.holdPosition?.run()
        val to = shelfViewport(target)
        to?.holdPosition?.run()
        home.crossShelfTarget = target
        try {
            if (target.requestFocus() && scroll !is TvScrollView) {
                target.requestRectangleOnScreen(
                    Rect(0, -home.a.dp(12f), target.width, target.height + home.a.dp(12f)),
                    false,
                )
            }
        } finally {
            home.crossShelfTarget = null
        }
    }
}
