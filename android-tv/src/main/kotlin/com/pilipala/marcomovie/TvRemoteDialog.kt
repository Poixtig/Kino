// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.view.KeyEvent

/** Includes modal windows in the TV remote's three-Back gesture. */
internal open class TvRemoteDialog(private val host: MainActivity) : Dialog(host) {
    override fun onStart() {
        super.onStart()
        TvGlassTier.frostWindow(host, window)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (host.handleQuickExit(event)) return true
        if (host.isTvDevice() &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            val code = event.keyCode
            when {
                code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ->
                    TvFocusSound.onConfirmKey(host)
                code == KeyEvent.KEYCODE_BACK ->
                    TvFocusSound.onBackKey(host)
                FocusMotion.isDpadDirectionKey(code) -> {
                    val beforeFocus = currentFocus
                    val scrollAncestor =
                        if (beforeFocus != null && FocusMotion.isBoundaryFeedbackEligible(host, beforeFocus)) {
                            FocusMotion.findScrollableAncestor(beforeFocus)
                        } else {
                            null
                        }
                    val prevX = scrollAncestor?.scrollX ?: 0
                    val prevY = scrollAncestor?.scrollY ?: 0
                    val handled = super.dispatchKeyEvent(event)
                    if (beforeFocus != null && currentFocus === beforeFocus) {
                        val scrolled =
                            scrollAncestor != null &&
                                (scrollAncestor.scrollX != prevX || scrollAncestor.scrollY != prevY)
                        if (!scrolled) {
                            FocusMotion.nudgeBoundary(host, beforeFocus, code)
                        }
                    }
                    return handled
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
