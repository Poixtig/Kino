// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.platform.ComposeView
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDetailHost
import com.poixtig.kino.TvDetailScreen
import java.lang.ref.WeakReference

/**
 * Thin lifecycle host mounting [KinoComposeDetailScreen] driven by [KinoDetailStateController].
 */
internal class KinoComposeDetailBridge(
    private val host: TvDetailScreen,
    actions: TvDetailScreen.Actions,
    getCandidates: () -> List<TvDetailHost.SourceCandidate>,
    onSelectCandidate: (TvDetailHost.SourceCandidate) -> Unit,
    onSelectLine: (Int) -> Unit,
    onToggleSort: () -> Unit,
    onTriggerSeasons: () -> Unit,
    onTriggerScrape: () -> Unit,
    onTriggerAllSourceSearch: () -> Unit,
    onTriggerSwitchSource: () -> Unit,
    getTopInsetPx: () -> Int,
    getFallbackBackdrop: () -> String,
    getHeaderTitle: () -> String,
    getHeaderYear: () -> String,
    isFavoriteState: () -> Boolean,
    getPlayLabel: () -> String,
    isPlayEnabled: () -> Boolean,
) {
    companion object {
        private var activeBridgeRef: WeakReference<KinoComposeDetailBridge>? = null

        @JvmStatic
        fun onActivityWindowFocusGained(a: KinoAppHost) {
            val bridge = activeBridgeRef?.get() ?: return
            if (bridge.host.host !== a || !bridge.isMounted()) return
            bridge.notifyWindowFocusGained()
        }
    }

    val stateController: KinoDetailStateController = KinoDetailStateController(
        host = host,
        actions = actions,
        getCandidates = getCandidates,
        onSelectCandidate = onSelectCandidate,
        onSelectLine = onSelectLine,
        onToggleSort = onToggleSort,
        onTriggerSeasons = onTriggerSeasons,
        onTriggerScrape = onTriggerScrape,
        onTriggerAllSourceSearch = onTriggerAllSourceSearch,
        onTriggerSwitchSource = onTriggerSwitchSource,
        getTopInsetPx = getTopInsetPx,
        getFallbackBackdrop = getFallbackBackdrop,
        getHeaderTitle = getHeaderTitle,
        getHeaderYear = getHeaderYear,
        isFavoriteState = isFavoriteState,
        getPlayLabel = getPlayLabel,
        isPlayEnabled = isPlayEnabled,
    )
    private var composeView: ComposeView? = null
    private val windowFocusTick = mutableIntStateOf(0)

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.view && cv.visibility == View.VISIBLE && cv.isAttachedToWindow
    }

    fun notifyWindowFocusGained() {
        val cv = composeView ?: return
        cv.post {
            cv.getChildAt(0)?.requestFocus()
            windowFocusTick.intValue++
        }
    }

    fun mountIfTv() {
        val a = host.host
        if (!a.isTvDevice()) return
        activeBridgeRef = WeakReference(this)
        if (composeView != null && composeView?.parent === host.view) {
            sync()
            return
        }
        val composeActions = stateController.createActions()
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            KinoComposeDetailScreen(
                activity = a,
                state = stateController.uiState.value,
                actions = composeActions,
                windowFocusTick = windowFocusTick.intValue,
            )
        }
        cv.tag = "tv-v17-detail-compose"
        host.view.addView(cv, FrameLayout.LayoutParams(-1, -1))
        host.scroll.visibility = View.GONE
        composeView = cv
        sync()
        cv.post { cv.getChildAt(0)?.requestFocus() }
    }

    fun sync() {
        val a = host.host
        if (!a.isTvDevice() || composeView == null) return
        stateController.refreshState()
    }
}
