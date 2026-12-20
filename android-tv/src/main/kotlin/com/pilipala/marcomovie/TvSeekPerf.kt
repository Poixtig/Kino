// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import android.util.Log
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Debug-only, bounded counters for one overlay. Never emit URLs or exception text. */
internal class TvSeekPerf(private val kind: String) {
    enum class Event {
        CREATED,
        REQUEST,
        COMMIT,
        COMMIT_DRAW,
        INDEX,
        SEGMENT,
        FAILURE,
        DECODED,
        DROPPED,
        BOUND,
        SHOWN,
    }

    private val counts = IntArray(Event.values().size)
    private val enabled = Log.isLoggable(TAG, Log.DEBUG)

    @Synchronized
    fun report(
        event: Event,
        code: String,
        position: Int,
        reference: Int,
        started: Long,
        width: Int,
        height: Int,
    ) {
        if (!enabled) return
        val limit = if (event == Event.FAILURE || event == Event.DROPPED) 5 else 2
        if (counts[event.ordinal] >= limit) return
        counts[event.ordinal]++
        val elapsed = if (started <= 0L) 0L else SystemClock.uptimeMillis() - started
        Log.d(
            TAG,
            "event=$event source=$kind reason=$code positionMs=$position " +
                "referenceMs=$reference elapsedMs=$elapsed width=$width height=$height",
        )
    }

    companion object {
        private const val TAG = "MarcoSeekPerf"

        @JvmStatic
        fun rejected(reason: String) {
            if (Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "event=CREATED reason=$reason")
        }

        @JvmStatic
        fun isTransient(error: Throwable): Boolean =
            error is SocketTimeoutException || "Preview deadline" == error.message

        @JvmStatic
        fun failure(error: Throwable): String {
            if (error is TvSeekStoryboard.HttpFailure) return "http_${error.status}"
            if (error is SocketTimeoutException) return "network_timeout"
            if (error is SSLException) return "tls"
            if (error is UnknownHostException) return "dns"
            if (error is ConnectException) return "connect"
            // Map only first-party, constant reasons. OS and server messages may contain sensitive URLs.
            return when (error.message) {
                "Preview cancelled" -> "cancelled"
                "Preview budget exhausted" -> "byte_budget"
                "Preview limit", "Preview deadline" -> "read_limit"
                "Invalid preview range" -> "range"
                "Preview too large" -> "size_or_encoding"
                "Incomplete preview" -> "short_response"
                "Unsupported HLS timeline" -> "unsupported_hls"
                "Incomplete or live HLS playlist", "No VOD media playlist" -> "missing_vod_or_variant"
                "Invalid HLS", "Invalid HLS variant", "Invalid HLS duration", "Invalid HLS segments" -> "invalid_index"
                "HLS segment format" -> "ts_sync"
                "Preview decoder source" -> "decoder_source"
                "Preview decoder frame" -> "decoder_frame"
                else -> "unavailable"
            }
        }
    }
}
