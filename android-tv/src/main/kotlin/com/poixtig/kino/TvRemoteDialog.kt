// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import android.view.KeyEvent

/** Includes modal windows in the TV remote's three-Back gesture. */
internal open class TvRemoteDialog(private val host: MainActivity) : Dialog(host) {
    @JvmField var onWindowFocusGained: (() -> Unit)? = null

    override fun onStart() {
        super.onStart()
        TvGlassTier.frostWindow(host, window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            onWindowFocusGained?.invoke()
        }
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
                    // Never nudge/shake the dialog root window at list boundaries (prevents fullscreen scrim jitter).
                    return super.dispatchKeyEvent(event)
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }
}
