// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Read the committed point using the existing gesture's budget. Times are monotonic. */
internal class TvSeekCommitWindow {
    private var started: Long = -1L
    private var expires: Long = 0L
    private var indexStarted: Boolean = false
    private var frameStarted: Boolean = false
    private var displayed: Boolean = false

    fun open(now: Long, readingIndex: Boolean, readingExactFrame: Boolean) {
        started = now
        expires = now + 2500L
        indexStarted = readingIndex
        frameStarted = readingExactFrame
        displayed = false
    }

    fun active(): Boolean = started >= 0L

    fun expired(now: Long): Boolean = active() && now >= expires

    fun expiresAt(): Long = expires

    fun startedAt(): Long = started

    fun reserve(index: Boolean, now: Long): Boolean {
        if (!active()) return true
        if (displayed || expired(now) || (if (index) indexStarted else frameStarted)) return false
        if (index) indexStarted = true else frameStarted = true
        return true
    }

    fun drew(now: Long): Boolean {
        if (!active() || displayed || expired(now)) return false
        displayed = true
        expires = minOf(started + 3000L, now + 850L)
        return true
    }

    fun clear() {
        started = -1L
    }
}
