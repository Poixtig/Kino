// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import com.poixtig.kino.*

import org.json.JSONObject
import java.util.Locale

/**
 * Pure, testable playback engine routing and fallback state machine extracted from
 * [PlaybackController]. Centralizes 32-bit/64-bit ISO routing and guarantees that Exo->MPV
 * fallback flags stay consistent so 32-bit ISO fail-fast never re-enters an ExoPlayer dead loop.
 */
object KinoPlaybackEngineRouter {

    enum class EngineKind {
        SYSTEM,
        MPV,
        EXO
    }

    data class EngineDecision(
        val engineKind: EngineKind,
        val useMpv: Boolean,
        val preferIjk: Boolean,
        val isoPreferMpv: Boolean,
        val exoToMpvFallback: Boolean,
        val isIsoMedia: Boolean,
        val logLabel: String
    )

    @JvmStatic
    fun hasKnownNonIsoVideoExt(url: String?): Boolean {
        if (url.isNullOrEmpty()) return false
        val uLow = url.lowercase(Locale.ROOT)
        return uLow.contains(".mp4") ||
            uLow.contains(".mkv") ||
            uLow.contains(".m3u8") ||
            uLow.contains(".mpd") ||
            uLow.contains(".flv") ||
            uLow.contains(".ts") ||
            uLow.contains(".avi") ||
            uLow.contains(".mov") ||
            uLow.contains(".webm")
    }

    @JvmStatic
    fun shouldProbeExtensionlessIsoOn32Bit(
        isoAlreadyFound: Boolean,
        is64BitProc: Boolean,
        isLive: Boolean,
        engPref: Int,
        exoToMpvFallback: Boolean,
        url: String?
    ): Boolean {
        if (isoAlreadyFound || is64BitProc || isLive) return false
        if (engPref != 3 && !exoToMpvFallback) return false
        if (url.isNullOrEmpty()) return false
        return !hasKnownNonIsoVideoExt(url)
    }

    /**
     * Resolves which player engine to instantiate for the current playback attempt.
     *
     * On 32-bit processes (`!is64BitProc`), Blu-ray/DVD ISOs default to Media3/ExoPlayer via
     * loopback `BlurayIsoProxy`, UNLESS ExoPlayer has already failed over (`_exoToMpvFallback`
     * or `_isoMpvFallback`). When fallback is active, MPV is allowed and guarded inside
     * [MpvPlayer] to stream only through loopback `BlurayIsoProxy` with capped 32 MiB demuxer.
     */
    @JvmStatic
    fun resolveEngineDecision(
        media: JSONObject?,
        isIsoMedia: Boolean,
        is64BitProc: Boolean,
        engPref: Int,
        useDecoderFallback: Boolean,
        drmScheme: String?,
        mpvAvailable: Boolean,
        systemContainerUnsupported: Boolean
    ): EngineDecision {
        val m = media ?: JSONObject()
        val exoToMpvFallback = m.optBoolean("_exoToMpvFallback", false)
        val isoMpvFallback = m.optBoolean("_isoMpvFallback", false) || exoToMpvFallback
        val systemFallback = m.optBoolean("_systemFallback", false)
        val systemErrorFallback = m.optBoolean("_systemErrorFallback", false)
        val mpvFallback = m.optBoolean("_mpvFallback", false)
        val hasDrm = !drmScheme.isNullOrEmpty()

        val isoPreferMpv = isIsoMedia && is64BitProc && engPref != 1
        // 32-bit guard: keep initial ISO playback on ExoPlayer, but allow MPV once ExoPlayer
        // explicitly fails over (e.g. Pre-PMT Fail-Fast, VC-1 codec, or fatal container error).
        val blockMpvFor32BitIso = isIsoMedia && !is64BitProc && !isoMpvFallback

        val useMpv =
            !blockMpvFor32BitIso &&
                !systemFallback &&
                !useDecoderFallback &&
                !mpvFallback &&
                !hasDrm &&
                (engPref == 3 || exoToMpvFallback || isoPreferMpv) &&
                mpvAvailable

        val useSystem =
            !systemErrorFallback &&
                !systemContainerUnsupported &&
                (systemFallback || engPref == 1)

        val preferIjk =
            engPref == 2 || (engPref == 0 && m.optInt("playerType", 0) == 2)

        val engineKind = when {
            useSystem -> EngineKind.SYSTEM
            useMpv -> EngineKind.MPV
            else -> EngineKind.EXO
        }

        val logLabel = when {
            useMpv -> when {
                exoToMpvFallback -> if (isIsoMedia && !is64BitProc) "MPV(32位ISO回退)" else "MPV(Exo回退)"
                isoPreferMpv -> "MPV(ISO首选)"
                else -> "MPV"
            }
            engPref == 1 -> "System"
            engPref == 2 -> "Ijk/Exo"
            isIsoMedia -> "Exo(ISO回退)"
            else -> "Exo"
        }

        return EngineDecision(
            engineKind = engineKind,
            useMpv = useMpv,
            preferIjk = preferIjk,
            isoPreferMpv = isoPreferMpv,
            exoToMpvFallback = exoToMpvFallback,
            isIsoMedia = isIsoMedia,
            logLabel = logLabel
        )
    }

    /**
     * Atomically marks ExoPlayer->MPV fallback on [media], setting both `_exoToMpvFallback`
     * and `_isoMpvFallback` so 32-bit ISO sessions cleanly transition to MPV loopback TS.
     */
    @JvmStatic
    fun markExoToMpvFallback(media: JSONObject?) {
        if (media == null) return
        try {
            media.put("_exoToMpvFallback", true)
            media.put("_isoMpvFallback", true)
        } catch (_: Exception) {
        }
    }

    /** Clears all transient engine/output fallback flags when switching streams or qualities. */
    @JvmStatic
    fun clearFallbackFlags(media: JSONObject?) {
        if (media == null) return
        try {
            media.remove("_systemFallback")
            media.remove("_systemErrorFallback")
            media.remove("_mpvFallback")
            media.remove("_exoToMpvFallback")
            media.remove("_isoMpvFallback")
            media.remove("_videoOutputFallback")
            media.remove("_blackScreenRecoveryCount")
        } catch (_: Exception) {
        }
    }
}
