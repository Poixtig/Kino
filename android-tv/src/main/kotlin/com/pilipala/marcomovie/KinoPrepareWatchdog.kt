// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.Handler
import androidx.media3.common.PlaybackException

/**
 * Prepare-phase diagnostics and ISO Pre-PMT Fail-Fast watchdog extracted from [MoviePlayer].
 * Detects stalled ISO demuxing (0 MiB allocated with no PMT) and aborts ExoPlayer cleanly so
 * [PlaybackController] can immediately transition to MPV loopback TS.
 */
object KinoPrepareWatchdog {

    interface Host {
        fun isStillPreparing(diagTicket: Int): Boolean
        fun isActiveIsoUrl(isoUrl: String): Boolean
        fun allocatedMiB(): Int
        fun targetMiB(): Int
        fun networkSpeedKBps(): Long
        fun videoDecoderName(): String
        fun audioDecoderName(): String
        fun activeIsoUrl(): String?
        fun abortIsoExoAndFail(isoUrl: String, reasonLog: String, errorCode: Int)
    }

    /**
     * Checks whether the mounted ISO stream's pre-scanned codec/PAT-PMT header indicates an
     * ExoPlayer-incompatible stream (e.g., VC-1 or missing PAT/PMT in first 256 KiB).
     * Returns `true` if fast-fail was triggered immediately (<1s).
     */
    @JvmStatic
    fun maybeFastFailIncompatibleIso(
        mountedUrl: String?,
        mpvAvailable: Boolean,
        onFastFail: (reason: String, errorCode: Int) -> Unit
    ): Boolean {
        if (mountedUrl.isNullOrEmpty() || !mpvAvailable) return false
        if (!BlurayIsoProxy.prefersMpvForUrl(mountedUrl)) return false
        val codec = BlurayIsoProxy.videoCodecSummary(mountedUrl)
        val reason =
            "ISO Pre-Scan Fast-Fail: codec=$codec unsupported by ExoPlayer, routing directly to MPV loopback TS"
        AppLog.w("MoviePlayer", reason, null)
        BlurayIsoProxy.abort(mountedUrl)
        onFastFail(reason, PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        return true
    }

    /**
     * Schedules the 4s `stillPreparing` diagnostic log and, for ISO streams, the 10s active-stream
     * and 20s zero-alloc Pre-PMT Fail-Fast watchdogs.
     */
    @JvmStatic
    fun schedulePrepareDiagnostics(
        main: Handler,
        diagTicket: Int,
        isoUrl: String?,
        host: Host
    ) {
        main.postDelayed(
            {
                if (!host.isStillPreparing(diagTicket)) return@postDelayed
                val allocMiB = host.allocatedMiB()
                val targetMiB = host.targetMiB()
                val speedKBps = host.networkSpeedKBps()
                val pmt = if (host.activeIsoUrl() != null) {
                    BluRayTsPayloadReaderFactory.getLastPmtSummary()
                } else {
                    ""
                }
                val vdec = host.videoDecoderName().ifEmpty { "-" }
                val adec = host.audioDecoderName().ifEmpty { "-" }
                AppLog.i(
                    "PrepareDiag",
                    "stillPreparing 4s alloc=$allocMiB/${targetMiB}MiB speed=${speedKBps}KB/s" +
                        " vdec=$vdec adec=$adec" +
                        if (pmt.isEmpty()) "" else " pmt=[$pmt]"
                )
            },
            4_000L
        )

        if (isoUrl.isNullOrEmpty()) return

        val checkPrePmtStuck20s = Runnable {
            if (!host.isStillPreparing(diagTicket) || !host.isActiveIsoUrl(isoUrl)) return@Runnable
            val allocMiB = host.allocatedMiB()
            val speedKBps = host.networkSpeedKBps()
            val pmt = BluRayTsPayloadReaderFactory.getLastPmtSummary()
            if (pmt.isEmpty() && allocMiB == 0) {
                val msg =
                    "ISO Pre-PMT Fail-Fast: 20s zero-alloc (${speedKBps}KB/s), aborting ExoPlayer for fallback/MPV"
                AppLog.w("MoviePlayer", msg, null)
                host.abortIsoExoAndFail(
                    isoUrl,
                    msg,
                    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                )
            }
        }

        main.postDelayed(
            {
                if (!host.isStillPreparing(diagTicket) || !host.isActiveIsoUrl(isoUrl)) {
                    return@postDelayed
                }
                val allocMiB = host.allocatedMiB()
                val speedKBps = host.networkSpeedKBps()
                val pmt = BluRayTsPayloadReaderFactory.getLastPmtSummary()
                if (pmt.isEmpty() && allocMiB == 0 && speedKBps >= 2048L) {
                    val msg =
                        "ISO Pre-PMT Fail-Fast: 6s zero-alloc with high-speed stream (${speedKBps}KB/s), aborting ExoPlayer for fallback/MPV"
                    AppLog.w("MoviePlayer", msg, null)
                    host.abortIsoExoAndFail(
                        isoUrl,
                        msg,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                    )
                }
            },
            6_000L
        )

        main.postDelayed(
            {
                if (!host.isStillPreparing(diagTicket) || !host.isActiveIsoUrl(isoUrl)) {
                    return@postDelayed
                }
                val allocMiB = host.allocatedMiB()
                val speedKBps = host.networkSpeedKBps()
                val pmt = BluRayTsPayloadReaderFactory.getLastPmtSummary()
                if (pmt.isEmpty() && allocMiB == 0 && speedKBps >= 128L) {
                    val msg =
                        "ISO Pre-PMT Fail-Fast: 10s zero-alloc with active stream (${speedKBps}KB/s), aborting ExoPlayer for fallback/MPV"
                    AppLog.w("MoviePlayer", msg, null)
                    host.abortIsoExoAndFail(
                        isoUrl,
                        msg,
                        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                    )
                } else if (pmt.isEmpty() && allocMiB == 0) {
                    main.postDelayed(checkPrePmtStuck20s, 10_000L)
                }
            },
            10_000L
        )
    }
}
