// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import com.poixtig.kino.TvDetailHost
import com.poixtig.kino.TvDetailScreen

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

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.view && cv.visibility == View.VISIBLE
    }

    fun mountIfTv() {
        val a = host.host
        if (!a.isTvDevice()) return
        if (composeView != null && composeView?.parent === host.view) {
            sync()
            return
        }
        val composeActions = stateController.createActions()
        val cv = KinoComposeHostBridge.createComposeView(a) {
            KinoComposeDetailScreen(
                activity = a,
                state = stateController.uiState.value,
                actions = composeActions,
            )
        }
        cv.tag = "tv-v17-detail-compose"
        host.view.addView(cv, FrameLayout.LayoutParams(-1, -1))
        host.scroll.visibility = View.GONE
        composeView = cv
        sync()
        cv.post { cv.requestFocus() }
    }

    fun sync() {
        val a = host.host
        if (!a.isTvDevice() || composeView == null) return
        stateController.refreshState()
    }
}
