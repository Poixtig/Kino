// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Three discrete Up or Down taps in one second; holding a key or switching direction resets. */
internal class HomeKeyTracker {
    @JvmField var dir: Int = DIR_NONE
    @JvmField var taps: Int = 0
    @JvmField var first: Long = 0L

    fun up(time: Long, repeat: Int): Boolean = tap(DIR_UP, time, repeat)

    fun down(time: Long, repeat: Int): Boolean = tap(DIR_DOWN, time, repeat)

    private fun tap(direction: Int, time: Long, repeat: Int): Boolean {
        if (repeat != 0) {
            reset()
            return false
        }
        if (dir != direction || taps == 0 || time < first || time - first > 1000L) {
            dir = direction
            first = time
            taps = 1
            return false
        }
        if (++taps == 3) {
            reset()
            return true
        }
        return false
    }

    fun reset() {
        dir = DIR_NONE
        taps = 0
        first = 0L
    }

    companion object {
        private const val DIR_NONE = 0
        private const val DIR_UP = 1
        private const val DIR_DOWN = -1
    }
}
