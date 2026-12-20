// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import android.view.KeyEvent

internal object KinoSkipCountdownKeyPolicySupport {
    @JvmStatic
    fun shouldTakeTvFocus(isTv: Boolean, hasModalDialog: Boolean): Boolean =
        isTv && !hasModalDialog

    @JvmStatic
    fun isMediaPlaybackKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
            keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE

    @JvmStatic
    fun isMenuKey(keyCode: Int): Boolean = keyCode == KeyEvent.KEYCODE_MENU

    @JvmStatic
    fun classifyTvKey(keyCode: Int): Int = when (keyCode) {
        KeyEvent.KEYCODE_DPAD_CENTER,
        KeyEvent.KEYCODE_ENTER,
        KeyEvent.KEYCODE_NUMPAD_ENTER -> 1
        KeyEvent.KEYCODE_BACK,
        KeyEvent.KEYCODE_ESCAPE,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN -> -1
        else -> 0
    }
}
