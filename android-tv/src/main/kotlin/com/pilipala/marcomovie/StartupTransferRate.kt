// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.media.KinoStartupRateMeter

/** Observes one linear HTTP transfer during initial preparation of one progressive movie. */
internal class StartupTransferRate {
    @Volatile
    private var active: Any? = null
    private var opened: Boolean = false
    private var fileLength: Long = 0L
    private var previousWindowBps: Long = 0L
    private var lastWindowBps: Long = 0L
    private var startMs: Long = 0L
    private var lastMs: Long = -1L
    private var windowBytes: Long = 0L
    private var totalBytes: Long = 0L

    @Synchronized
    fun open(source: Any?, fullGet: Boolean, length: Long) {
        if (opened || !fullGet || length < -1L) {
            abandon()
            return
        }
        opened = true
        active = source
        fileLength = length
    }

    @Synchronized
    fun abandon() {
        opened = true
        active = null
    }

    fun observing(source: Any?): Boolean = source === active

    fun end(source: Any?) {
        if (active === source) abandon()
    }

    fun bytes(source: Any?, now: Long, count: Int) {
        if (source !== active || count <= 0) return
        synchronized(this) {
            if (active !== source) return
            if (lastMs < 0L || now < lastMs || now - lastMs > MAX_GAP_MS) {
                // Discard the first arriving block and any buffered burst after a gap.
                lastMs = now
                startMs = now
                previousWindowBps = 0L
                lastWindowBps = 0L
                windowBytes = 0L
                totalBytes = 0L
                return
            }
            windowBytes += count.toLong()
            totalBytes += count.toLong()
            lastMs = now
            if (now - startMs >= WINDOW_MS) {
                previousWindowBps = lastWindowBps
                lastWindowBps = windowBytes * 8000L / (now - startMs)
                startMs = now
                windowBytes = 0L
            }
        }
    }

    @Synchronized
    fun sustained(now: Long, reserveUs: Long, durationUs: Long, selectedBps: Long): Boolean {
        if (active == null) return false
        return KinoStartupRateMeter.isSustainedTransfer(
            now,
            lastMs,
            startMs,
            reserveUs,
            totalBytes,
            fileLength,
            durationUs,
            selectedBps,
            previousWindowBps,
            lastWindowBps,
            windowBytes,
        )
    }

    companion object {
        private const val WINDOW_MS = 300L
        private const val MAX_GAP_MS = 200L

        // Unknown full length is acceptable only with a trustworthy selected track bitrate.
        // A partial HTTP response, including an initial range capped by a proxy, is ineligible.
        @JvmStatic
        fun fullLength(headers: Map<String, List<String>>?): Long =
            KinoStartupRateMeter.parseFullLength(headers)
    }
}
