// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.SystemClock
import android.util.Log

/** Phase-only diagnostics: no source addresses, titles, IDs, or authentication data. */
internal class DetailRequest @JvmOverloads constructor(
    @JvmField val logTag: String = "MovieDetailTiming",
) {
    @JvmField val started: Long = SystemClock.elapsedRealtime()
    @JvmField var dispatched: Long = 0L
    @JvmField var engineReady: Long = 0L
    @JvmField var returned: Long = 0L
    @JvmField var parsed: Long = 0L
    @JvmField var cached: Boolean = false
    @JvmField var gateWaitNanos: Long = 0L
    @JvmField var delegateNanos: Long = 0L

    fun ready() {
        val now = SystemClock.elapsedRealtime()
        Log.i(
            logTag,
            "cache=$cached" +
                " queue_ms=${dispatched - started}" +
                " engine_ms=${engineReady - dispatched}" +
                " source_ms=${returned - engineReady}" +
                " gate_wait_ms=${gateWaitNanos / 1_000_000L}" +
                " delegate_ms=${delegateNanos / 1_000_000L}" +
                " parse_ms=${parsed - returned}" +
                " present_ms=${now - parsed}" +
                " total_ms=${now - started}",
        )
    }
}
