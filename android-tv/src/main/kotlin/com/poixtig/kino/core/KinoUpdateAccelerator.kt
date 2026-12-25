// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/**
 * Coroutine-powered mirror speed racer and low-speed circuit breaker for Kino updates.
 * Concurrently probes candidate mirrors with a 64 KB Range request and ranks them by
 * measured throughput so slow or degraded proxies never stall APK downloads.
 */
object KinoUpdateAccelerator {

    private const val PROBE_RANGE_BYTES = 65535
    private const val PROBE_CONNECT_TIMEOUT_MS = 2_200
    private const val PROBE_READ_TIMEOUT_MS = 2_400
    private const val TOTAL_RACE_TIMEOUT_MS = 3_600L

    private data class ProbeResult(
        val url: String,
        val originalIndex: Int,
        val bytesPerSec: Long,
        val ok: Boolean,
    )

    @JvmStatic
    fun rankMirrorsBySpeed(candidates: Array<String>?): Array<String> {
        if (candidates == null || candidates.size <= 1) {
            return candidates ?: emptyArray()
        }
        val ranked = runBlocking {
            withTimeoutOrNull(TOTAL_RACE_TIMEOUT_MS) {
                candidates.mapIndexed { idx, url ->
                    async(Dispatchers.IO) { probeMirror(url, idx) }
                }.awaitAll()
            }
        } ?: return candidates

        return ranked.sortedWith(
            compareByDescending<ProbeResult> { it.ok }
                .thenByDescending { it.bytesPerSec }
                .thenBy { it.originalIndex },
        ).map { it.url }.toTypedArray()
    }

    private fun probeMirror(url: String, idx: Int): ProbeResult {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val req = Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", "Kino-Updater/1.0")
                .header("Accept-Encoding", "identity")
                .header("Range", "bytes=0-$PROBE_RANGE_BYTES")
                .build()
            val client = KinoHttpClient.withTimeouts(
                connectMs = PROBE_CONNECT_TIMEOUT_MS,
                readMs = PROBE_READ_TIMEOUT_MS,
                followRedirects = true,
            )
            val call = client.newCall(req)
            call.execute().use { resp ->
                val code = resp.code
                if (code != 200 && code != 206) {
                    return ProbeResult(url, idx, 0L, false)
                }
                val body = resp.body ?: return ProbeResult(url, idx, 0L, false)
                val buf = ByteArray(16 * 1024)
                var total = 0L
                body.byteStream().use { input ->
                    while (total < 64 * 1024) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                    }
                }
                if (total >= 64 * 1024) {
                    call.cancel()
                }
                val elapsedMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
                val bps = (total * 1000L) / elapsedMs
                ProbeResult(url, idx, bps, total >= 4096L)
            }
        } catch (_: Throwable) {
            ProbeResult(url, idx, 0L, false)
        }
    }

    /**
     * Tracks sliding-window download throughput and trips when a mirror stays below
     * [minBytesPerSec] for consecutive windows after initial warmup.
     */
    class SlowMirrorGuard(
        private val minBytesPerSec: Long = 120L * 1024L,
        private val warmupMs: Long = 5_000L,
        private val windowMs: Long = 4_000L,
        private val maxSlowWindows: Int = 2,
    ) {
        private val startMs = SystemClock.elapsedRealtime()
        private var windowStartMs = startMs
        private var windowBytes = 0L
        private var slowWindows = 0
        private var lastProgressMs = startMs
        @JvmField var lastMeasuredKbps: Long = 0L

        fun recordBytes(bytesRead: Int): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (bytesRead > 0) {
                windowBytes += bytesRead
                lastProgressMs = now
            }
            if (now - lastProgressMs >= 10_000L) {
                return true
            }
            val elapsedWindow = now - windowStartMs
            if (elapsedWindow >= windowMs) {
                val bps = (windowBytes * 1000L) / elapsedWindow.coerceAtLeast(1L)
                lastMeasuredKbps = bps / 1024L
                if (now - startMs >= warmupMs) {
                    if (bps < minBytesPerSec) {
                        slowWindows++
                    } else {
                        slowWindows = 0
                    }
                }
                windowStartMs = now
                windowBytes = 0L
                return slowWindows >= maxSlowWindows
            }
            return false
        }
    }
}
