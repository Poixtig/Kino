// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Activity
import android.app.Dialog
import android.view.KeyEvent
import com.poixtig.kino.core.KinoAppHost

/** Includes modal windows in the TV remote's three-Back gesture and deterministic DPAD key routing. */
internal open class TvRemoteDialog : Dialog {
    private val host: KinoAppHost

    constructor(host: KinoAppHost) : super(host.asActivity()) {
        this.host = host
    }

    constructor(host: KinoAppHost, themeResId: Int) : super(host.asActivity(), themeResId) {
        this.host = host
    }

    constructor(activity: Activity) : this(activity as KinoAppHost)

    constructor(activity: Activity, themeResId: Int) : this(activity as KinoAppHost, themeResId)

    @JvmField var onWindowFocusGained: (() -> Unit)? = null
    @JvmField var onDispatchDpadKey: ((KeyEvent) -> Boolean)? = null
    @JvmField var diagName: String = "dialog"

    override fun onStart() {
        super.onStart()
        TvGlassTier.frostWindow(host, window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            val inTouch = runCatching { window?.decorView?.isInTouchMode }.getOrNull()
            AppLog.i("TvFocusDiag", "dialog_focus name=$diagName inTouch=$inTouch")
            onWindowFocusGained?.invoke()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (host.handleQuickExitKey(event)) return true
        if (host.isTvMode() &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0
        ) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    TvFocusSound.onConfirmKey(host)
                KeyEvent.KEYCODE_BACK ->
                    TvFocusSound.onBackKey(host)
            }
        }
        val keyInterceptor = onDispatchDpadKey
        if (host.isTvMode() && keyInterceptor != null) {
            if (keyInterceptor.invoke(event)) {
                window?.decorView?.postInvalidateOnAnimation()
                return true
            }
        }
        if (host.isTvMode() &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            FocusMotion.isDpadDirectionKey(event.keyCode)
        ) {
            // Never nudge/shake the dialog root window at list boundaries (prevents fullscreen scrim jitter).
            return super.dispatchKeyEvent(event)
        }
        return super.dispatchKeyEvent(event)
    }
}
