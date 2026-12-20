// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** One tail action per observed pass; only actual player positions can re-arm it. */
internal class TvMarkerTailGate {
    private var node: Long = 0L
    private var triggered: Boolean = false

    fun reset() {
        node = 0L
        triggered = false
    }

    fun node(value: Long) {
        if (node != value) {
            node = value
            triggered = false
        }
    }

    fun observe(actualPosition: Long) {
        if (node > 0L && actualPosition >= 0L && actualPosition < node) {
            triggered = false
        }
    }

    fun take(actualPosition: Long): Boolean {
        observe(actualPosition)
        if (node <= 0L || actualPosition < node || triggered) return false
        triggered = true
        return true
    }
}
