// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.view.View
import android.widget.FrameLayout
import androidx.compose.ui.platform.ComposeView
import com.poixtig.kino.HomeScreen

/**
 * Thin lifecycle host mounting [KinoComposeHomeScreen] driven by [KinoHomeStateController]
 * directly beneath [com.poixtig.kino.HomeDock] in [com.poixtig.kino.core.KinoAppHost.hostRootView].
 */
internal class KinoComposeHomeBridge(private val host: HomeScreen) {
    val stateController: KinoHomeStateController = KinoHomeStateController(host)
    private var composeView: ComposeView? = null

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === host.a.root && cv.visibility == View.VISIBLE
    }

    fun rememberFocusKey(key: String, force: Boolean = false) {
        stateController.rememberFocusKey(key, force)
    }

    fun mountIfTv() {
        val a = host.a
        if (!a.isTvDevice()) return
        val root = a.root ?: return
        if (composeView != null && composeView?.parent === root) {
            sync()
            return
        }
        val actions = stateController.createActions(onKeepFocus = ::keepFocusOnKey)
        val scroll = a.scroll
        var cv: ComposeView? = null
        try {
            cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
                KinoComposeHomeScreen(
                    activity = a,
                    state = stateController.uiState.value,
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
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeHome", "Compose Home mount failed; falling back to legacy view", t)
            if (cv != null && cv.parent === root) {
                root.removeView(cv)
            }
            composeView = null
            scroll?.visibility = View.VISIBLE
        }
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

    fun sync() {
        val a = host.a
        if (!a.isTvDevice() || composeView == null) return
        stateController.refreshState()
    }

    fun requestFocusOnResume() {
        val cv = composeView ?: return
        val targetKey = stateController.snapshotFocusKeyForResume()
        // Commit target focus restore directly without calling cv.requestFocus() first;
        // premature root focus jumps to Hero CTA, scrolls Home to top, then bounces back.
        stateController.commitFocusRestore(targetKey)
        cv.post {
            if (!cv.hasFocus()) {
                stateController.commitFocusRestore(targetKey)
            }
        }
        cv.postDelayed(
            {
                if (cv.isAttachedToWindow && cv.visibility == View.VISIBLE && !cv.hasFocus()) {
                    cv.requestFocus()
                    stateController.commitFocusRestore(targetKey)
                }
            },
            140L,
        )
    }
}
