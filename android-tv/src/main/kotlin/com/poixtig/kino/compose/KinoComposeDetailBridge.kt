// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
    private var pendingFocusRunnable: Runnable? = null
    private val windowFocusTick = MutableStateFlow(0)
    private var syncBatchDepth: Int = 0
    private var syncPendingInBatch: Boolean = false

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.view && cv.visibility == View.VISIBLE && cv.isAttachedToWindow
    }

    private fun scheduleSafeFocus(cv: ComposeView, bumpTick: Boolean) {
        pendingFocusRunnable?.let { cv.removeCallbacks(it) }
        val task = Runnable {
            pendingFocusRunnable = null
            val act = host.host.asActivity()
            if (act.isFinishing || act.isDestroyed || !cv.isAttachedToWindow || cv.visibility != View.VISIBLE) {
                return@Runnable
            }
            cv.requestFocus()
            cv.getChildAt(0)?.requestFocus()
            if (bumpTick) {
                windowFocusTick.update { it + 1 }
            }
        }
        pendingFocusRunnable = task
        cv.post(task)
    }

    fun notifyWindowFocusGained() {
        val cv = composeView ?: return
        scheduleSafeFocus(cv, bumpTick = true)
    }

    fun mountIfTv() {
        val a = host.host
        activeBridgeRef = WeakReference(this)
        if (composeView != null && composeView?.parent === host.view) {
            sync()
            return
        }
        val composeActions = stateController.createActions()
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            val uiState by stateController.uiState.collectAsStateWithLifecycle()
            val focusTick by windowFocusTick.collectAsStateWithLifecycle()
            KinoComposeDetailScreen(
                activity = a,
                state = uiState,
                actions = composeActions,
                windowFocusTick = focusTick,
            )
        }
        cv.tag = "tv-v17-detail-compose"
        for (i in 0 until host.view.childCount) {
            host.view.getChildAt(i).visibility = View.GONE
        }
        host.view.addView(cv, FrameLayout.LayoutParams(-1, -1))
        composeView = cv
        sync()
        scheduleSafeFocus(cv, bumpTick = false)
    }

    fun runBatchedSync(block: () -> Unit) {
        syncBatchDepth++
        try {
            block()
        } finally {
            syncBatchDepth--
            if (syncBatchDepth == 0 && syncPendingInBatch) {
                syncPendingInBatch = false
                sync()
            }
        }
    }

    fun sync() {
        if (syncBatchDepth > 0) {
            syncPendingInBatch = true
            return
        }
        if (composeView == null) return
        stateController.refreshState()
    }
}
