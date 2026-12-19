// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import androidx.media3.common.C
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import com.poixtig.kino.media.KinoAudioPolicy

/**
 * ExoPlayer extractor flag assembly and 32-bit compatible audio auto-downgrade helper extracted
 * from [MoviePlayer].
 */
object KinoExoBufferFactory {

    @JvmStatic
    fun buildTsExtractorFlags(ijkMode: Boolean, isIsoMounted: Boolean): Int {
        var tsFlags = DefaultTsPayloadReaderFactory.FLAG_ENABLE_HDMV_DTS_AUDIO_STREAMS
        if (ijkMode || isIsoMounted) {
            tsFlags = tsFlags or
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or
                DefaultTsPayloadReaderFactory.FLAG_IGNORE_SPLICE_INFO_STREAM
            if (ijkMode && !isIsoMounted) {
                tsFlags = tsFlags or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            }
        }
        return tsFlags
    }

    /**
     * On 32-bit TVs, if ExoPlayer auto-selected a heavy lossless audio track (TrueHD / DTS-HD /
     * MLP) while a same-language compatible track (AC3 / EAC3 / DTS core / AAC) exists, switches
     * to the compatible track to prevent 32-bit audio OOM/stutter.
     *
     * Returns `true` if a switch was applied.
     */
    @JvmStatic
    fun tryAutoSwitch32BitCompatibleAudio(
        exo: ExoPlayer?,
        tracks: Tracks?,
        preferAac: Boolean,
        is64BitProc: Boolean
    ): Boolean {
        if (exo == null || tracks == null || preferAac || is64BitProc) return false

        var selectedHeavyLossless = false
        var selectedLang: String? = null
        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                if (g.isTrackSelected(i)) {
                    val f = g.getTrackFormat(i)
                    if (KinoAudioPolicy.isHeavyLosslessMime(f.sampleMimeType)) {
                        selectedHeavyLossless = true
                        selectedLang = f.language
                    }
                }
            }
        }
        if (!selectedHeavyLossless) return false

        var bestGroup: TrackGroup? = null
        var bestIdx = -1
        var bestScore = -1
        val hasKnownSelectedLang = KinoAudioPolicy.hasKnownLanguage(selectedLang)

        for (g in tracks.groups) {
            if (g.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until g.length) {
                val f = g.getTrackFormat(i)
                val excludedRole =
                    C.ROLE_FLAG_COMMENTARY or
                        C.ROLE_FLAG_DESCRIBES_VIDEO or
                        C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND
                if ((f.roleFlags and excludedRole) != 0) continue
                if (f.label != null && SubtitlePreferenceStore.isCommentaryOrAdTrack(f.label)) {
                    continue
                }
                val sameLang = KinoAudioPolicy.isSameLanguage(selectedLang, f.language)
                if (hasKnownSelectedLang && !sameLang) {
                    // Never switch away from the movie's original language onto a different dub.
                    continue
                }
                var score = KinoAudioPolicy.compatible32BitScore(f.sampleMimeType)
                if (score < 0) continue
                if (sameLang) score += 100
                if (score > bestScore) {
                    bestScore = score
                    bestGroup = g.mediaTrackGroup
                    bestIdx = i
                }
            }
        }

        val targetGroup = bestGroup ?: return false
        if (bestIdx < 0) return false

        val nextParams = exo.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(targetGroup, bestIdx))
            .build()
        exo.trackSelectionParameters = nextParams
        val switchedMime = targetGroup.getFormat(bestIdx).sampleMimeType ?: "unknown"
        AppLog.i(
            "PlaybackRoute",
            "32bit audio auto-switch lossless->compatible idx=$bestIdx mime=$switchedMime"
        )
        return true
    }
}
