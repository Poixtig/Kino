// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Periodic playback network throughput sampler. Prefers player-reported bytes/sec
 * (Media3 TransferListener / libmpv cache-speed) and falls back to per-UID [TrafficStats]
 * RX deltas during URL resolution or system-player playback.
 */
internal class NetworkSpeedMonitor(
    private val rateSource: RateSource?,
    private val listener: Listener?,
) {
    fun interface RateSource {
        /** Returns active player bytes/sec or `-1` when unavailable. */
        fun engineBytesPerSec(): Long
    }

    fun interface Listener {
        fun onSpeedUpdated(bytesPerSec: Long, formatted: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var active = false
    private var prevRxBytes = -1L
    private var prevSampleMs = -1L
    private var ewmaBytesPerSec = -1L

    private val pollTask = object : Runnable {
        override fun run() {
            if (!active) return
            sampleAndDispatch()
            if (active) {
                mainHandler.postDelayed(this, SAMPLE_INTERVAL_MS)
            }
        }
    }

    fun start() {
        if (active) return
        active = true
        prevSampleMs = SystemClock.elapsedRealtime()
        prevRxBytes = readAppRxBytes()
        ewmaBytesPerSec = -1L
        listener?.onSpeedUpdated(0L, formatSpeedLabel(0L))
        mainHandler.removeCallbacks(pollTask)
        mainHandler.postDelayed(pollTask, SAMPLE_INTERVAL_MS)
    }

    fun resetSession() {
        prevSampleMs = SystemClock.elapsedRealtime()
        prevRxBytes = readAppRxBytes()
        ewmaBytesPerSec = -1L
        listener?.onSpeedUpdated(0L, formatSpeedLabel(0L))
        if (active) {
            mainHandler.removeCallbacks(pollTask)
            mainHandler.postDelayed(pollTask, SAMPLE_INTERVAL_MS)
        }
    }

    fun stop() {
        active = false
        mainHandler.removeCallbacks(pollTask)
        prevRxBytes = -1L
        prevSampleMs = -1L
        ewmaBytesPerSec = -1L
    }

    fun isRunning(): Boolean = active

    fun sampleAndDispatch() {
        val nowMs = SystemClock.elapsedRealtime()
        var instantRate = rateSource?.let { source ->
            runCatching { source.engineBytesPerSec() }.getOrDefault(-1L)
        }?.takeIf { it >= 0L } ?: -1L

        val currentRx = readAppRxBytes()
        if (instantRate < 0L && currentRx >= 0L && prevRxBytes >= 0L && prevSampleMs > 0L) {
            val uidRate = computeRateBytesPerSec(currentRx - prevRxBytes, nowMs - prevSampleMs)
            if (uidRate >= 0L) instantRate = uidRate
        }
        prevSampleMs = nowMs
        prevRxBytes = if (currentRx >= 0L) currentRx else -1L

        val reportedRate = if (instantRate >= 0L) {
            ewmaBytesPerSec = smoothRate(ewmaBytesPerSec, instantRate)
            max(0L, ewmaBytesPerSec)
        } else {
            ewmaBytesPerSec = -1L
            0L
        }
        listener?.onSpeedUpdated(reportedRate, formatSpeedLabel(reportedRate))
    }

    companion object {
        const val SAMPLE_INTERVAL_MS = 600L

        @JvmStatic
        fun isLocalMediaUrl(url: String?): Boolean {
            val trimmed = url?.trim().orEmpty()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase(Locale.ROOT)
            return lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("android.resource:") ||
                trimmed.startsWith("/")
        }

        @JvmStatic
        fun computeRateBytesPerSec(deltaBytes: Long, deltaMs: Long): Long {
            if (deltaMs <= 0L || deltaBytes < 0L) return -1L
            return ((deltaBytes * 1000.0) / deltaMs.toDouble()).roundToLong()
        }

        @JvmStatic
        fun smoothRate(previous: Long, current: Long): Long {
            if (current < 0L) return -1L
            if (previous < 0L) return current
            if (current == 0L) {
                return if (previous < 2048L) 0L else (previous * 0.35).roundToLong()
            }
            return (previous * 0.35 + current * 0.65).roundToLong()
        }

        @JvmStatic
        fun formatSpeed(bytesPerSec: Long): String {
            if (bytesPerSec <= 0L) return "0 KB/s"
            if (bytesPerSec < 1024L) return "$bytesPerSec B/s"
            val kb = bytesPerSec / 1024.0
            if (kb < 1024.0) return String.format(Locale.US, "%.0f KB/s", kb)
            val mb = kb / 1024.0
            if (mb < 1024.0) return String.format(Locale.US, "%.1f MB/s", mb)
            return String.format(Locale.US, "%.2f GB/s", mb / 1024.0)
        }

        @JvmStatic
        fun formatSpeedLabel(bytesPerSec: Long): String = "实时网速 ${formatSpeed(bytesPerSec)}"

        private fun readAppRxBytes(): Long =
            runCatching { TrafficStats.getUidRxBytes(Process.myUid()).takeIf { it >= 0L } ?: -1L }
                .getOrDefault(-1L)
    }
}
