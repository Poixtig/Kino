// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.SharedPreferences

/** Binds one TV playback session to its own space's preview setting. */
internal class TvSeekPreviewPreference(
    private val prefs: SharedPreferences,
    private val change: Change,
) : SharedPreferences.OnSharedPreferenceChangeListener {

    fun interface Change {
        fun setEnabled(enabled: Boolean)
    }

    private var enabled: Boolean = false
    private var closed: Boolean = false

    init {
        prefs.registerOnSharedPreferenceChangeListener(this)
        refresh()
    }

    override fun onSharedPreferenceChanged(source: SharedPreferences?, key: String?) {
        if (!closed && (key == null || Prefs.TV_SEEK_PREVIEW == key)) {
            refresh()
        }
    }

    private fun refresh() {
        val next = prefs.getBoolean(Prefs.TV_SEEK_PREVIEW, true)
        if (enabled != next) {
            enabled = next
            change.setEnabled(next)
        }
    }

    fun close() {
        if (closed) return
        closed = true
        prefs.unregisterOnSharedPreferenceChangeListener(this)
        if (enabled) change.setEnabled(false)
    }
}
