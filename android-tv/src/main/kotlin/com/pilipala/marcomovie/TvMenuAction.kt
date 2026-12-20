// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.KeyEvent
import android.view.View

/** A MENU action requires a matched, uncancelled release and uninterrupted focus. */
internal object TvMenuAction {
    internal class Release {
        @JvmField var downTime: Long = -1L

        fun reset() {
            downTime = -1L
        }

        fun key(action: Int, repeat: Int, time: Long, canceled: Boolean): Boolean {
            if (action == KeyEvent.ACTION_DOWN && repeat == 0) downTime = time
            if (action != KeyEvent.ACTION_UP) return false
            val commit = downTime >= 0L && downTime == time && !canceled
            reset()
            return commit
        }
    }

    @JvmStatic
    fun bind(view: View, action: Runnable) {
        val release = Release()
        val previous = view.onFocusChangeListener
        view.setOnFocusChangeListener { v, focused ->
            if (!focused) release.reset()
            previous?.onFocusChange(v, focused)
        }
        view.setOnKeyListener { v, key, event ->
            if (key != KeyEvent.KEYCODE_MENU) {
                release.reset()
                return@setOnKeyListener false
            }
            if (!v.hasFocus() || !v.isShown) {
                release.reset()
                return@setOnKeyListener true
            }
            if (release.key(event.action, event.repeatCount, event.downTime, event.isCanceled)) {
                action.run()
            }
            true
        }
    }
}
