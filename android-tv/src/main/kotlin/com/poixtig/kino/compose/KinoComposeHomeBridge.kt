// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import com.poixtig.kino.HomeScreen

/**
 * Single-track Jetpack Compose lifecycle host mounting [KinoComposeHomeScreen] driven by
 * [KinoHomeStateController] directly beneath [com.poixtig.kino.HomeDock] in
 * [com.poixtig.kino.core.KinoAppHost.hostRootView].
 */
internal class KinoComposeHomeBridge(private val host: HomeScreen) {
    val stateController: KinoHomeStateController = KinoHomeStateController(host)
    private var composeView: ComposeView? = null
    private var syncBatchDepth: Int = 0
    private var syncPendingInBatch: Boolean = false
    private var pendingResumeFocus: Runnable? = null

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.a.root && cv.visibility == View.VISIBLE
    }

    fun rememberFocusKey(key: String, force: Boolean = false) {
        stateController.rememberFocusKey(key, force)
    }

    fun mountIfTv() {
        val a = host.a
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            sync()
            return
        }
        val actions = stateController.createActions(onKeepFocus = ::keepFocusOnKey)
        val scroll = a.scroll
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            val uiState by stateController.uiState.collectAsStateWithLifecycle()
            KinoComposeHomeScreen(
                activity = a,
                state = uiState,
                actions = actions,
            )
        }
        cv.tag = "primary"
        val insertIdx = if (scroll != null) root.indexOfChild(scroll) else -1
        if (insertIdx >= 0) {
            root.addView(cv, insertIdx, FrameLayout.LayoutParams(-1, -1))
        } else {
            root.addView(cv, FrameLayout.LayoutParams(-1, -1))
        }
        scroll?.visibility = View.GONE
        composeView = cv
        sync()
    }

    private fun keepFocusOnKey(key: String) {
        val cv = composeView ?: return
        stateController.prepareKeepFocus(key)
        cv.post {
            if (!cv.hasFocus()) {
                cv.requestFocus()
            }
            stateController.commitFocusRestore(key)
        }
    }

    fun runBatchedSync(block: () -> Unit) {
        syncBatchDepth++
        try {
            block()
        } finally {
            syncBatchDepth--
            if (syncBatchDepth == 0 && syncPendingInBatch) {
                syncPendingInBatch = false
                if (composeView != null) {
                    stateController.refreshState()
                }
            }
        }
    }

    fun sync() {
        if (composeView == null) return
        if (syncBatchDepth > 0) {
            syncPendingInBatch = true
            return
        }
        stateController.refreshState()
    }

    fun requestFocusOnResume() {
        val cv = composeView ?: return
        pendingResumeFocus?.let { cv.removeCallbacks(it) }
        pendingResumeFocus = null
        val targetKey = stateController.snapshotFocusKeyForResume()
        stateController.commitFocusRestore(targetKey)
        cv.post {
            if (host.active() && !host.hasModalDialogOpen() && host.a.homeDock?.hasFocus() != true && !cv.hasFocus()) {
                stateController.commitFocusRestore(targetKey)
            }
        }
        val delayed = Runnable {
            pendingResumeFocus = null
            if (host.active() &&
                !host.hasModalDialogOpen() &&
                host.a.homeDock?.hasFocus() != true &&
                cv.isAttachedToWindow &&
                cv.visibility == View.VISIBLE &&
                !cv.hasFocus()
            ) {
                cv.requestFocus()
                stateController.commitFocusRestore(targetKey)
            }
        }
        pendingResumeFocus = delayed
        cv.postDelayed(delayed, 140L)
    }
}
