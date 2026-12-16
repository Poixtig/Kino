// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Kotlin controller for GlobalSearchScreen's TV split-pane focus tracking,
 * left-panel collapse/expand motion, poster-wall column metrics, and reminder bubble.
 */
object KinoSearchPaneController {

    @JvmStatic
    fun isSameRowRightNeighbor(container: ViewGroup?, focused: View?, cand: View?): Boolean {
        if (container == null || focused == null || cand == null || cand === focused) return false
        if (!isFocusInside(container, cand)) return false
        val aRect = Rect()
        val bRect = Rect()
        focused.getDrawingRect(aRect)
        cand.getDrawingRect(bRect)
        try {
            container.offsetDescendantRectToMyCoords(focused, aRect)
            container.offsetDescendantRectToMyCoords(cand, bRect)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return bRect.left >= aRect.left &&
            GlobalSearchScreen.rectanglesShareRow(aRect.top, aRect.bottom, bRect.top, bRect.bottom)
    }

    @JvmStatic
    fun isSameRowLeftNeighbor(container: ViewGroup?, focused: View?, cand: View?): Boolean {
        if (container == null || focused == null || cand == null || cand === focused) return false
        if (!isFocusInside(container, cand)) return false
        val aRect = Rect()
        val bRect = Rect()
        focused.getDrawingRect(aRect)
        cand.getDrawingRect(bRect)
        try {
            container.offsetDescendantRectToMyCoords(focused, aRect)
            container.offsetDescendantRectToMyCoords(cand, bRect)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return bRect.right <= aRect.right &&
            GlobalSearchScreen.rectanglesShareRow(aRect.top, aRect.bottom, bRect.top, bRect.bottom)
    }

    @JvmStatic
    fun syncSearchInputEllipsize(s: GlobalSearchScreen) {
        val input = s.input ?: return
        if (!s.a.isTvDevice()) return
        val text = input.text
        val desired = if (text == null || text.isEmpty()) {
            TextUtils.TruncateAt.END
        } else {
            TextUtils.TruncateAt.START
        }
        if (input.ellipsize != desired) {
            input.ellipsize = desired
        }
    }

    @JvmStatic
    fun recomputeTvPosterWallMetrics(s: GlobalSearchScreen, activeRightWidthDp: Float) {
        val a = s.a
        if (!a.isTvDevice() || activeRightWidthDp <= 0f || s.tvSplitHeightPx <= 0) return
        val nextColumns = GlobalSearchScreen.computeTvSearchColumns(activeRightWidthDp, s.tvFontScale)
        val rightWidthPx = a.dp(activeRightWidthDp.roundToInt().toFloat())
        s.tvResultColumnWidthPx =
            max(a.dp(92f), (rightWidthPx - a.dp(8f)) / max(1, nextColumns))
        val maxPosterH = max(a.dp(108f), s.tvSplitHeightPx - s.tvRightChromePx - s.tvCardChromePx)
        val rawPosterW = max(a.dp(76f), s.tvResultColumnWidthPx - s.tvCellOuterMarginPx - a.dp(6f))
        val cappedPosterW = max(a.dp(72f), (maxPosterH / 1.5f).roundToInt())
        val nextPosterW = min(rawPosterW, cappedPosterW)
        val nextPosterH = (nextPosterW * 1.5f).roundToInt()
        val spanChanged = nextColumns != s.columns
        val sizeChanged = nextPosterW != s.tvCardPosterWidthPx || nextPosterH != s.tvCardPosterHeightPx
        s.columns = nextColumns
        s.tvCardPosterWidthPx = nextPosterW
        s.tvCardPosterHeightPx = nextPosterH
        s.tvResultLayout?.let { layout ->
            if (spanChanged) layout.spanCount = s.columns
        }
        s.tvResultAdapter?.let { adapter ->
            if (spanChanged || sizeChanged) adapter.refreshThemeAndSizes(s.tvResultRecycler)
        }
    }

    @JvmStatic
    fun isFocusInside(group: ViewGroup?, focus: View?): Boolean {
        if (group == null || focus == null) return false
        if (focus === group) return true
        var p: ViewParent? = focus.parent
        while (p != null) {
            if (p === group) return true
            p = p.parent
        }
        return false
    }

    @JvmStatic
    fun observePaneFocus(
        s: GlobalSearchScreen,
        split: FrameLayout,
        left: ViewGroup,
        right: ViewGroup,
    ) {
        val splitFocusCollapseSync =
            ViewTreeObserver.OnGlobalFocusChangeListener { oldView, next ->
                if (s.suppressGlobalCollapseSync ||
                    !s.current() ||
                    !GlobalSearchScreen.shouldAutoCollapseOnFocusLeaveKeyboard(
                        s.a.isTvDevice(),
                        s.tvLeftCollapsed,
                        isFocusInside(left, oldView),
                        isFocusInside(right, next),
                    )
                ) {
                    return@OnGlobalFocusChangeListener
                }
                val tag = oldView?.tag
                if (tag is String) s.lastLeftFocusTag = tag
                split.post {
                    if (s.current() &&
                        s.tvLeftPanel === left &&
                        !s.tvLeftCollapsed &&
                        isFocusInside(right, s.a.currentFocus)
                    ) {
                        collapseLeftPanel(s)
                    }
                }
            }
        split.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.viewTreeObserver.addOnGlobalFocusChangeListener(splitFocusCollapseSync)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    if (v.viewTreeObserver.isAlive) {
                        v.viewTreeObserver.removeOnGlobalFocusChangeListener(splitFocusCollapseSync)
                    }
                }
            },
        )
        if (split.isAttachedToWindow) {
            split.viewTreeObserver.addOnGlobalFocusChangeListener(splitFocusCollapseSync)
        }
    }

    @JvmStatic
    fun layoutPaneProgress(s: GlobalSearchScreen, progress: Float) {
        s.splitProgress = progress
        val offset = s.a.dp(s.tvExpandedLeftWidthDp.toFloat()) + s.a.dp(s.tvExpandedSplitGapDp.toFloat())
        s.tvLeftPanel?.translationX = -offset * progress
        s.tvRightPanel?.translationX = offset * (1f - progress)
    }

    @JvmStatic
    fun finishPaneMotion(s: GlobalSearchScreen) {
        s.splitMotion?.let { anim ->
            anim.removeAllListeners()
            anim.cancel()
            s.splitMotion = null
        }
        val left = s.tvLeftPanel ?: return
        val right = s.tvRightPanel ?: return
        layoutPaneProgress(s, if (s.tvLeftCollapsed) 1f else 0f)
        left.visibility = if (s.tvLeftCollapsed) View.GONE else View.VISIBLE
        val width = if (s.tvLeftCollapsed) {
            s.tvContentWidthDp
        } else {
            s.tvContentWidthDp - s.tvExpandedLeftWidthDp - s.tvExpandedSplitGapDp
        }
        setPaneWidth(right, if (s.tvLeftCollapsed) ViewGroup.LayoutParams.MATCH_PARENT else s.a.dp(width))
        recomputeTvPosterWallMetrics(s, width)
    }

    private fun setPaneWidth(right: ViewGroup, width: Int) {
        val lp = right.layoutParams
        if (lp.width != width) {
            lp.width = width
            right.layoutParams = lp
        }
    }

    @JvmStatic
    fun animatePanes(s: GlobalSearchScreen) {
        s.splitMotion?.let { anim ->
            anim.removeAllListeners()
            anim.cancel()
            s.splitMotion = null
        }
        val left = s.tvLeftPanel ?: return
        val right = s.tvRightPanel ?: return
        left.visibility = View.VISIBLE
        left.descendantFocusability =
            if (s.tvLeftCollapsed) ViewGroup.FOCUS_BLOCK_DESCENDANTS else s.leftFocusMode
        left.importantForAccessibility =
            if (s.tvLeftCollapsed) {
                View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            } else {
                View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            }
        val target = if (s.tvLeftCollapsed) 1f else 0f
        if (s.a.reduced || !left.isLaidOut || target == s.splitProgress) {
            finishPaneMotion(s)
            return
        }
        setPaneWidth(right, ViewGroup.LayoutParams.MATCH_PARENT)
        val anim = ValueAnimator.ofFloat(s.splitProgress, target)
        anim.duration = max(1L, (235f * abs(target - s.splitProgress)).roundToInt().toLong())
        anim.interpolator = PathInterpolator(0.22f, 0.68f, 0.2f, 1f)
        anim.addUpdateListener { v -> layoutPaneProgress(s, v.animatedValue as Float) }
        anim.addListener(
            object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    s.splitMotion = null
                    finishPaneMotion(s)
                }
            },
        )
        s.splitMotion = anim
        anim.start()
    }

    @JvmStatic
    fun collapseLeftPanel(s: GlobalSearchScreen) {
        if (!s.a.isTvDevice() || s.tvLeftPanel == null || s.tvRightPanel == null) return
        if (s.tvLeftCollapsed) return
        val input = s.input
        if (s.imeActive && input != null) {
            s.finishSystemIme(false)
            s.hideSystemIme()
            input.isCursorVisible = false
            input.showSoftInputOnFocus = false
        }
        TvQrInputHelper.dismissActive()
        s.tvLeftCollapsed = true
        animatePanes(s)
        s.tvTopHint?.text = "一直按左键 / 菜单键拉起搜索  ·  确认选择  ·  返回退出"
        showCollapseReminderBubble(s)
    }

    @JvmStatic
    fun expandLeftPanel(s: GlobalSearchScreen, restoreFocus: Boolean) {
        hideCollapseReminderBubble(s, false)
        if (!s.a.isTvDevice() || s.tvLeftPanel == null || s.tvRightPanel == null) return
        if (s.tvLeftCollapsed) {
            s.tvLeftCollapsed = false
            animatePanes(s)
            s.tvTopHint?.text = "↑↓←→ 移动  ·  确认选择  ·  返回退出"
            s.filterScrollView?.post {
                val fsv = s.filterScrollView ?: return@post
                val sf = s.sourceFilters ?: return@post
                val maxScroll = max(0, sf.width - fsv.width)
                if (fsv.scrollX > maxScroll) fsv.scrollTo(maxScroll, 0)
            }
            s.suggestionScroll?.post {
                val ss = s.suggestionScroll ?: return@post
                val ts = s.titleSuggestions ?: return@post
                val maxScroll = max(0, ts.width - ss.width)
                if (ss.scrollX > maxScroll) ss.scrollTo(maxScroll, 0)
            }
        }
        if (restoreFocus) {
            s.focusNewResults = false
            focusLeftPanelTarget(s)
            val panel = s.tvLeftPanel ?: return
            panel.post {
                if (s.current() &&
                    !s.tvLeftCollapsed &&
                    panel === s.tvLeftPanel &&
                    !isFocusInside(panel, s.a.currentFocus)
                ) {
                    focusLeftPanelTarget(s)
                }
            }
        }
    }

    @JvmStatic
    fun focusRightPaneForSearch(s: GlobalSearchScreen) {
        if (!s.current()) return
        if (KinoSearchResultsController.focusSelectedResultsInternal(s)) return
        val recent = s.tvRecentContainer
        if (s.submitted.isEmpty() && recent != null && recent.visibility == View.VISIBLE) {
            val preferred = findFirstDiscoverCard(recent) ?: findFirstFocusable(recent)
            if (preferred != null && preferred.requestFocus()) return
        }
        var tab: Button? = s.filterButtons[s.activeFilter]
        if (tab == null) tab = s.filterButtons[""]
        if (tab != null && tab.isShown) {
            s.suppressFilterFocusTrack = true
            try {
                if (tab.requestFocus()) return
            } finally {
                s.suppressFilterFocusTrack = false
            }
        }
        val groupBtn = s.groupScopeBtn
        if (groupBtn != null && groupBtn.isShown) groupBtn.requestFocus()
    }

    @JvmStatic
    fun focusActiveFilterPill(s: GlobalSearchScreen): Boolean {
        if (!s.current()) return false
        var tab: Button? = s.filterButtons[s.activeFilter]
        if (tab == null || !tab.isShown) tab = s.filterButtons[""]
        if (tab != null && tab.isShown) {
            tab.requestFocus()
            scrollFilterPillIntoView(s, tab)
            return true
        }
        return false
    }

    @JvmStatic
    fun scrollFilterPillIntoView(s: GlobalSearchScreen, tab: Button?) {
        val fsv = s.filterScrollView ?: return
        if (tab == null) return
        fsv.post {
            val scrollView = s.filterScrollView ?: return@post
            if (tab.parent == null) return@post
            val scrollW = scrollView.width
            if (scrollW <= 0) return@post
            val targetX = max(0, tab.left - (scrollW - tab.width) / 2)
            scrollView.smoothScrollTo(targetX, 0)
        }
    }

    private fun showCollapseReminderBubble(s: GlobalSearchScreen) {
        val a = s.a
        val root = a.root ?: return
        if (!s.current() || !a.isTvDevice()) return
        if (s.tvCollapseBubble == null) {
            val bubble = a.text("‹  已收起搜索框 · 一直按左键或按菜单键拉起", 13f, GlobalSearchScreen.TEXT_PRIMARY)
            bubble.tag = "search-collapse-bubble"
            bubble.setTypeface(null, Typeface.BOLD)
            bubble.isSingleLine = true
            bubble.ellipsize = TextUtils.TruncateAt.END
            bubble.includeFontPadding = false
            bubble.isFocusable = false
            bubble.isClickable = false
            if (Build.VERSION.SDK_INT >= 16) {
                bubble.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            bubble.setPadding(a.dp(15f), a.dp(8f), a.dp(16f), a.dp(8f))
            val bg = GradientDrawable()
            bg.setColor(0xeb161c26.toInt())
            bg.cornerRadius = a.dp(18f).toFloat()
            bg.setStroke(max(1, a.dp(1f)), 0x36ffffff)
            bubble.background = bg
            if (Build.VERSION.SDK_INT >= 21) {
                bubble.elevation = a.dp(8f).toFloat()
            }
            val lp = FrameLayout.LayoutParams(-2, -2)
            lp.gravity = Gravity.BOTTOM or Gravity.START
            lp.leftMargin = a.dp(26f)
            lp.rightMargin = a.dp(26f)
            lp.bottomMargin = a.dp(46f)
            root.addView(bubble, lp)
            s.tvCollapseBubble = bubble
        }
        s.pendingHideCollapseBubble?.let {
            a.ui.removeCallbacks(it)
            s.pendingHideCollapseBubble = null
        }
        val bubble = s.tvCollapseBubble ?: return
        bubble.animate().cancel()
        bubble.visibility = View.VISIBLE
        bubble.bringToFront()
        if (a.reduced) {
            bubble.alpha = 1f
            bubble.translationY = 0f
        } else {
            bubble.alpha = 0f
            bubble.translationY = a.dp(8f).toFloat()
            bubble.animate().alpha(1f).translationY(0f).setDuration(180L).start()
        }
        val hideTask = Runnable {
            s.pendingHideCollapseBubble = null
            hideCollapseReminderBubble(s, !a.reduced)
        }
        s.pendingHideCollapseBubble = hideTask
        a.ui.postDelayed(hideTask, 4200L)
    }

    @JvmStatic
    fun hideCollapseReminderBubble(s: GlobalSearchScreen, animate: Boolean) {
        s.pendingHideCollapseBubble?.let { pending ->
            s.a.ui?.removeCallbacks(pending)
            s.pendingHideCollapseBubble = null
        }
        val bubble = s.tvCollapseBubble ?: return
        if (bubble.visibility != View.VISIBLE) return
        bubble.animate().cancel()
        if (animate && !s.a.reduced) {
            bubble.animate()
                .alpha(0f)
                .translationY(s.a.dp(6f).toFloat())
                .setDuration(180L)
                .withEndAction { bubble.visibility = View.GONE }
                .start()
        } else {
            bubble.alpha = 0f
            bubble.visibility = View.GONE
        }
    }

    @JvmStatic
    fun focusRightFromLeft(s: GlobalSearchScreen): Boolean {
        if (!s.current()) return false
        val a = s.a
        val cur = a.currentFocus
        val left = s.tvLeftPanel
        if (cur != null && left != null && isFocusInside(left, cur)) {
            val tag = cur.tag
            if (tag is String) s.lastLeftFocusTag = tag
        }
        var moved = false
        s.suppressGlobalCollapseSync = true
        try {
            if (s.submitted.isNotEmpty()) {
                if (KinoSearchResultsController.focusSelectedResultsInternal(s)) moved = true
                if (!moved) {
                    val tab = s.filterButtons[s.activeFilter] ?: s.filterButtons[""]
                    if (tab != null && tab.isShown && tab.requestFocus()) moved = true
                }
                if (!moved && s.suggestionScroll?.isShown == true && s.titleSuggestions != null) {
                    val first = findFirstFocusable(s.titleSuggestions)
                    if (first != null && first.requestFocus()) moved = true
                }
                if (!moved && s.tvStateContainer?.isShown == true) {
                    val target = findFirstFocusable(s.tvStateContainer)
                    if (target != null && target.requestFocus()) moved = true
                }
            } else {
                if (s.suggestionScroll?.isShown == true && s.titleSuggestions != null) {
                    val first = findFirstFocusable(s.titleSuggestions)
                    if (first != null && first.requestFocus()) moved = true
                }
                if (!moved && s.tvRecentContainer?.isShown == true) {
                    val target = findFirstDiscoverCard(s.tvRecentContainer)
                        ?: findFirstFocusable(s.tvRecentContainer)
                    if (target != null && target.requestFocus()) moved = true
                }
            }
            if (!moved && s.groupScopeBtn?.isShown == true) {
                moved = s.groupScopeBtn.requestFocus()
            }
            if (!moved && s.tvRightPanel != null) {
                val anyRight = findFirstFocusable(s.tvRightPanel)
                if (anyRight != null && anyRight.requestFocus()) moved = true
            }
        } finally {
            s.suppressGlobalCollapseSync = false
        }
        if (moved && a.isTvDevice() && !s.tvLeftCollapsed) {
            collapseLeftPanel(s)
            val rightPane = s.tvRightPanel
            rightPane?.post {
                if (s.current() &&
                    s.tvRightPanel === rightPane &&
                    !isFocusInside(rightPane, a.currentFocus)
                ) {
                    focusRightPaneForSearch(s)
                }
            }
        }
        return moved
    }

    @JvmStatic
    fun findFirstDiscoverCard(root: View?): View? {
        if (root == null || root.visibility != View.VISIBLE) return null
        val tag = root.tag
        if (root.isFocusable && tag is String) {
            if (tag.startsWith("search-history:") || tag.startsWith("search-hot:")) {
                return root
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findFirstDiscoverCard(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    @JvmStatic
    fun focusLeftPanelTarget(s: GlobalSearchScreen): Boolean {
        if (!s.current() || s.a.root == null) return false
        val tag = s.lastLeftFocusTag
        if (!tag.isNullOrEmpty()) {
            val v = s.a.root.findViewWithTag<View>(tag)
            if (v != null && v.isShown && v.isFocusable) {
                v.requestFocus()
                return true
            }
        }
        val input = s.input
        if (input != null && input.isShown) {
            input.requestFocus()
            return true
        }
        return false
    }

    @JvmStatic
    fun restoreLeftFocus(s: GlobalSearchScreen): Boolean {
        if (!s.current() || s.a.root == null) return false
        if (s.a.isTvDevice() && s.tvLeftCollapsed) {
            expandLeftPanel(s, true)
            return true
        }
        return focusLeftPanelTarget(s)
    }

    @JvmStatic
    fun findFirstFocusable(root: View?): View? {
        if (root == null || root.visibility != View.VISIBLE) return null
        if (root.isFocusable) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findFirstFocusable(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }
}
