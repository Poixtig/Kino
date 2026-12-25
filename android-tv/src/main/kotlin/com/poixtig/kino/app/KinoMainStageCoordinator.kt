// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.app

import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.poixtig.kino.*

/**
 * Manages persistent TV stage root presentation, occluded back-stack root retention
 * (Home, Search, Detail, and pre-warmed History roots), and direct TV split-pane hosting.
 */
internal object KinoMainStageCoordinator {

    fun attachPrewarmedHistoryRoot(a: MainActivity, historyRoot: FrameLayout?) {
        val stage = a.tvStage
        if (a.privateMode || historyRoot == null || stage == null) return
        val old = a.retainedHistoryRoot
        if (old != null && old !== historyRoot) {
            if (old.parent === stage && old !== a.root) {
                stage.removeView(old)
            }
        }
        a.retainedHistoryRoot = historyRoot
        if (historyRoot.parent == null) {
            historyRoot.visibility = View.VISIBLE
            historyRoot.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            historyRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            stage.addView(historyRoot, 0, FrameLayout.LayoutParams(-1, -1))
        }
    }

    /**
     * Measures and lays out an occluded pre-warmed TV history root in place without disturbing
     * TvStageLayout.activeRoot or invalidating Home's hardware RenderNodes.
     */
    fun layoutPrewarmedHistoryRoot(a: MainActivity, historyRoot: FrameLayout?) {
        val stage = a.tvStage
        if (a.privateMode || historyRoot == null || stage == null) return
        if (historyRoot.parent !== stage || stage.activeRoot === historyRoot) return
        val w = stage.width
        val h = stage.height
        if (w <= 0 || h <= 0) return
        val wSpec = View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)
        historyRoot.measure(wSpec, hSpec)
        historyRoot.layout(0, 0, w, h)
    }

    fun detachRetainedHistoryRoot(a: MainActivity) {
        val old = a.retainedHistoryRoot
        a.retainedHistoryRoot = null
        a.tvHistoryHostCache = null
        if (old != null && old !== a.root) {
            (old.parent as? ViewGroup)?.removeView(old)
        }
    }

    fun hasRetainedHomeInBackStack(a: MainActivity): Boolean = retainedHomeRootInBackStack(a) != null

    fun retainedHomeRootInBackStack(a: MainActivity): FrameLayout? {
        for (s in a.back) {
            val retainedRoot = if (s != null && s.home) s.retainedHome?.retainedRoot else null
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    fun retainedSearchRootInBackStack(a: MainActivity): FrameLayout? {
        for (s in a.back) {
            val retainedRoot = s?.retainedSearch?.retainedRoot
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    fun retainedDetailRootInBackStack(a: MainActivity): FrameLayout? {
        for (s in a.back) {
            val retainedRoot = s?.retainedDetailRoot
            if (retainedRoot != null) return retainedRoot
        }
        return null
    }

    fun isSearchRetainedInBackStack(a: MainActivity, screen: GlobalSearchScreen?): Boolean {
        if (screen == null) return false
        for (s in a.back) {
            if (s != null && s.retainedSearch === screen && screen.retainedRoot != null) {
                return true
            }
        }
        return false
    }

    private fun occludeOrRemoveStageSiblings(
        stage: MainActivitySurfaceSupport.TvStageLayout,
        skipRoot: FrameLayout?,
        keepHome: FrameLayout?,
        keepSearch: FrameLayout?,
        keepHistory: FrameLayout?,
        keepDetail: FrameLayout? = null
    ) {
        for (i in stage.childCount - 1 downTo 0) {
            val child = stage.getChildAt(i)
            if (skipRoot != null && child === skipRoot) continue
            if ((keepHome != null && child === keepHome) ||
                (keepSearch != null && child === keepSearch) ||
                (keepHistory != null && child === keepHistory) ||
                (keepDetail != null && child === keepDetail)
            ) {
                if (child is ViewGroup && child.descendantFocusability != ViewGroup.FOCUS_BLOCK_DESCENDANTS) {
                    child.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                }
                if (child.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS) {
                    child.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                }
            } else {
                stage.removeViewAt(i)
            }
        }
    }

    private fun activateStageRoot(nextRoot: FrameLayout) {
        if (nextRoot.visibility != View.VISIBLE) {
            nextRoot.visibility = View.VISIBLE
        }
        if (nextRoot.descendantFocusability != ViewGroup.FOCUS_AFTER_DESCENDANTS) {
            nextRoot.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        if (nextRoot.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_AUTO) {
            nextRoot.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        }
    }

    fun presentRoot(a: MainActivity, nextRoot: FrameLayout?, preserveRetainedHome: Boolean) {
        if (nextRoot == null) return
        val stage = a.ensureTvStage()
        val keepHome = if (preserveRetainedHome) retainedHomeRootInBackStack(a) else null
        val keepSearch = if (preserveRetainedHome) retainedSearchRootInBackStack(a) else null
        val keepDetail = retainedDetailRootInBackStack(a)
        val keepHistoryAllowed =
            !a.privateMode && a.retainedHistoryRoot != null && (a.current == null || !a.current!!.player)
        val keepHistory = if (keepHistoryAllowed) a.retainedHistoryRoot else null
        if (nextRoot.parent === stage) {
            occludeOrRemoveStageSiblings(stage, nextRoot, keepHome, keepSearch, keepHistory, keepDetail)
            activateStageRoot(nextRoot)
            stage.setActiveRoot(nextRoot)
            return
        }
        occludeOrRemoveStageSiblings(stage, null, keepHome, keepSearch, keepHistory, keepDetail)
        (nextRoot.parent as? ViewGroup)?.removeView(nextRoot)
        activateStageRoot(nextRoot)
        stage.setActiveRoot(nextRoot)
        stage.addView(nextRoot, FrameLayout.LayoutParams(-1, -1))
    }

    fun renderDirectTvPage(a: MainActivity) {
        a.preparePage(false)
        val nextRoot = a.newGlassBackdropRoot()
        a.root = nextRoot
        nextRoot.clipChildren = false
        nextRoot.clipToPadding = false
        nextRoot.setBackgroundColor(TvTheme.BACKGROUND)
        a.homeAmbient = null
        a.scroll = null
        a.homeDock = null
        val nextBody = a.vertical()
        a.body = nextBody
        nextBody.clipChildren = false
        nextBody.clipToPadding = false
        nextRoot.addView(nextBody, FrameLayout.LayoutParams(-1, -1))
        presentRoot(a, nextRoot, a.isTvDevice() && hasRetainedHomeInBackStack(a))
        a.watchRootLayout(nextRoot)
    }

    fun presentDirectTvRoot(
        a: MainActivity,
        existingRoot: FrameLayout,
        existingBody: LinearLayout,
        attachLayoutWatcher: Boolean
    ) {
        a.preparePage(false)
        a.root = existingRoot
        a.homeAmbient = null
        a.scroll = null
        a.homeDock = null
        a.body = existingBody
        presentRoot(a, existingRoot, a.isTvDevice() && hasRetainedHomeInBackStack(a))
        if (attachLayoutWatcher) {
            a.watchRootLayout(existingRoot)
        }
    }

    fun pauseOccludedHomeAnimations(a: MainActivity) {
        a.homeAmbient?.setStagePaused(true)
        (a.scroll as? TvScrollView)?.cancelMotion()
    }
}
