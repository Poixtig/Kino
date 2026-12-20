// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.net.TrafficStats
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.util.Locale
import kotlin.math.roundToLong

/**
 * Lightweight, lifecycle-safe real-time network speed monitor for playback loading & buffering
 * overlays. Prefers active player-engine byte throughput when available (MPV `cache-speed`,
 * ExoPlayer/Media3 `TransferListener`) and seamlessly falls back to [TrafficStats]
 * UID RX deltas so pre-player URL resolution, live streams, and SystemPlayer all report live speed.
 */
internal class NetworkSpeedMonitor(
    private val rateSource: RateSource?,
    private val listener: Listener?,
) {
    fun interface RateSource {
        /** Returns active player bytes/sec or `-1` to fall back to UID TrafficStats. */
        fun engineBytesPerSec(): Long
    }

    fun interface Listener {
        fun onSpeedUpdated(bytesPerSec: Long, formatted: String)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var running = false
    private var lastUidRxBytes = -1L
    private var lastSampleTimeMs = -1L
    private var smoothedRate = -1L

    private val ticker = object : Runnable {
        override fun run() {
            if (!running) return
            sampleAndDispatch()
            if (running) {
                handler.postDelayed(this, SAMPLE_INTERVAL_MS)
            }
        }
    }

    fun start() {
        if (running) return
        running = true
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        lastUidRxBytes = readUidRxBytesSafe()
        smoothedRate = -1L
        listener?.onSpeedUpdated(0L, formatSpeedLabel(0L))
        handler.removeCallbacks(ticker)
        handler.postDelayed(ticker, SAMPLE_INTERVAL_MS)
    }

    /** Clears previous playback session rate immediately without stopping active sampling. */
    fun resetSession() {
        lastSampleTimeMs = SystemClock.elapsedRealtime()
        lastUidRxBytes = readUidRxBytesSafe()
        smoothedRate = -1L
        listener?.onSpeedUpdated(0L, formatSpeedLabel(0L))
        if (running) {
            handler.removeCallbacks(ticker)
            handler.postDelayed(ticker, SAMPLE_INTERVAL_MS)
        }
    }

    fun stop() {
        running = false
        handler.removeCallbacks(ticker)
        lastUidRxBytes = -1L
        lastSampleTimeMs = -1L
        smoothedRate = -1L
    }

    fun isRunning(): Boolean = running

    fun sampleAndDispatch() {
        val now = SystemClock.elapsedRealtime()
        var rawRate = -1L

        if (rateSource != null) {
            try {
                val eng = rateSource.engineBytesPerSec()
                if (eng >= 0L) rawRate = eng
            } catch (_: Exception) {
            }
        }

        val curUidBytes = readUidRxBytesSafe()
        if (rawRate < 0L && curUidBytes >= 0L && lastUidRxBytes >= 0L && lastSampleTimeMs > 0L) {
            val dt = now - lastSampleTimeMs
            val delta = curUidBytes - lastUidRxBytes
            val uidRate = computeRateBytesPerSec(delta, dt)
            if (uidRate >= 0L) {
                rawRate = uidRate
            }
        }
        lastSampleTimeMs = now
        lastUidRxBytes = if (curUidBytes >= 0L) curUidBytes else -1L

        val displayRate = if (rawRate >= 0L) {
            smoothedRate = smoothRate(smoothedRate, rawRate)
            maxOf(0L, smoothedRate)
        } else {
            // Sample missing/unavailable or counter reset: reset smoothing and report 0 KB/s
            // immediately instead of freezing stale speed from earlier samples or sessions.
            smoothedRate = -1L
            0L
        }
        listener?.onSpeedUpdated(displayRate, formatSpeedLabel(displayRate))
    }

    companion object {
        const val SAMPLE_INTERVAL_MS = 600L

        /** Returns true for clearly local media paths/URIs that perform no network transfer. */
        @JvmStatic
        fun isLocalMediaUrl(url: String?): Boolean {
            if (url == null) return false
            val trimmed = url.trim()
            if (trimmed.isEmpty()) return false
            val lower = trimmed.lowercase(Locale.ROOT)
            return lower.startsWith("file:") ||
                lower.startsWith("content:") ||
                lower.startsWith("android.resource:") ||
                trimmed.startsWith("/")
        }

        private fun readUidRxBytesSafe(): Long = try {
            val rx = TrafficStats.getUidRxBytes(Process.myUid())
            if (rx >= 0L) rx else -1L
        } catch (_: Exception) {
            -1L
        }

        /** Pure-JVM rate helper returning bytes/sec or -1 on invalid intervals. */
        @JvmStatic
        fun computeRateBytesPerSec(deltaBytes: Long, deltaMs: Long): Long {
            if (deltaMs <= 0L || deltaBytes < 0L) return -1L
            return ((deltaBytes * 1000.0) / deltaMs.toDouble()).roundToLong()
        }

        /** Exponential smoothing favoring quick ramp-up while avoiding noisy jumps. */
        @JvmStatic
        fun smoothRate(previous: Long, current: Long): Long {
            if (current < 0L) return -1L
            if (previous < 0L) return current
            if (current == 0L) return if (previous < 2048L) 0L else (previous * 0.35).roundToLong()
            return (previous * 0.35 + current * 0.65).roundToLong()
        }

        /** Formats a raw bytes/sec value into crisp fixed-unit human text; unknown/zero renders 0 KB/s. */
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
    }
}
