// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import com.poixtig.kino.media.KinoIsoEngine
import java.util.Locale

/**
 * Media3 track-label formatting (audio/subtitle labels with Blu-ray ISO metadata enrichment and
 * PGS feature tags) and compact track-summary logging extracted from [MoviePlayer].
 */
internal object KinoMovieTrackFormatter {

    @JvmStatic
    fun buildTrackLabels(
        tracks: Tracks?,
        type: Int,
        activeIsoMountedUrl: String?,
    ): MutableList<String> {
        val out = ArrayList<String>()
        if (tracks == null) return out
        val isoMeta: List<KinoIsoEngine.IsoStreamMeta> =
            when (type) {
                C.TRACK_TYPE_AUDIO -> KinoIsoEngine.getAudioMetadata(activeIsoMountedUrl)
                C.TRACK_TYPE_TEXT -> KinoIsoEngine.getSubtitleMetadata(activeIsoMountedUrl)
                else -> emptyList()
            }
        for (group in tracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                val supported = group.isTrackSupported(i, true)
                if (!supported && type != C.TRACK_TYPE_AUDIO) continue
                val trackOrd = out.size
                val f = group.getTrackFormat(i)
                var meta: KinoIsoEngine.IsoStreamMeta? = null
                var orphanIsoPid = false
                val fid = f.id
                val hasExplicitPids = isoMeta.any { it.pid > 0 }
                var parsedPid = -1
                if (isoMeta.isNotEmpty() && fid != null) {
                    try {
                        val idPart =
                            (if (fid.contains("/")) fid.substring(fid.lastIndexOf('/') + 1) else fid).trim()
                        parsedPid =
                            if (idPart.startsWith("0x", ignoreCase = true)) {
                                idPart.substring(2).toInt(16)
                            } else {
                                idPart.toInt()
                            }
                        for (m in isoMeta) {
                            if (m.pid == parsedPid) {
                                meta = m
                                break
                            }
                        }
                    } catch (_: NumberFormatException) {
                    }
                }
                if (meta == null) {
                    if (hasExplicitPids && parsedPid > 0 && type == C.TRACK_TYPE_TEXT) {
                        // PID is present in M2TS PMT but absent from this MPLS STN_table:
                        // do not misassign another subtitle track's language by ordinal index.
                        orphanIsoPid = true
                    } else if (trackOrd < isoMeta.size) {
                        meta = isoMeta[trackOrd]
                    }
                }
                val rawLbl = f.label?.trim().orEmpty()
                var langName = MoviePlayer.readableLanguage(f.language)
                if (langName.isEmpty() && meta != null) {
                    langName = MoviePlayer.readableLanguage(meta.languageCode)
                }
                val fallbackLabel = if (type == C.TRACK_TYPE_AUDIO) "音轨 ${trackOrd + 1}" else "字幕 ${trackOrd + 1}"
                var label = KinoSubtitleTrackPolicy.localizeTrackBaseLabel(
                    rawTitle = rawLbl,
                    langName = langName,
                    isAudio = type == C.TRACK_TYPE_AUDIO,
                    fallbackLabel = fallbackLabel,
                )
                if (type == C.TRACK_TYPE_AUDIO) {
                    val rawLower = rawLbl.lowercase(Locale.ROOT)
                    val roleTag =
                        when {
                            (f.roleFlags and C.ROLE_FLAG_DESCRIBES_VIDEO) != 0 ||
                                rawLower.contains("descript") || rawLbl.contains("口述") || rawLbl.contains("视障") -> "口述影像"
                            (f.roleFlags and C.ROLE_FLAG_COMMENTARY) != 0 ||
                                KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(rawLbl) -> "评论音轨"
                            meta != null && meta.role.isNotEmpty() -> meta.role
                            else -> ""
                        }
                    if (roleTag.isNotEmpty() && !label.contains(roleTag) && !label.contains("评论")) {
                        label += " · $roleTag"
                    }
                    val codec =
                        if (meta != null && meta.codecName.isNotEmpty()) meta.codecName
                        else KinoMediaCodecFormatter.detailedAudioCodec(f.sampleMimeType, f.codecs, rawLbl)
                    if (codec.isNotEmpty() && !label.contains(codec)) {
                        label += " · $codec"
                    }
                    val ch =
                        when {
                            f.channelCount > 0 -> MoviePlayer.formatChannelLayout(f.channelCount)
                            !meta?.channelLayout.isNullOrEmpty() -> meta?.channelLayout.orEmpty()
                            else -> KinoMediaCodecFormatter.parseChannelLayoutString(rawLbl)
                        }
                    if (ch.isNotEmpty() && !label.contains(ch)) {
                        label += " · $ch"
                    }
                    if (f.sampleRate >= 96000) {
                        val khz = "${f.sampleRate / 1000}kHz"
                        if (!label.contains(khz)) label += " · $khz"
                    }
                    if (!supported && !label.contains("兼容解码")) {
                        label += " (需兼容解码)"
                    }
                } else if (type == C.TRACK_TYPE_TEXT) {
                    val pgsFlags = BluRayTsPayloadReaderFactory.getPgsFeatureFlags(fid)
                    if (((f.selectionFlags and C.SELECTION_FLAG_FORCED) != 0 ||
                            (pgsFlags and BluRayTsPayloadReaderFactory.PGS_FLAG_FORCED) != 0) &&
                        !label.contains("强制")
                    ) {
                        label += " (强制)"
                    }
                    val pgsFeat = BluRayTsPayloadReaderFactory.describePgsFeatures(fid)
                    if (pgsFeat.isNotEmpty() && !label.contains(pgsFeat)) {
                        label += " ($pgsFeat)"
                    }
                    if (KinoSubtitleTrackPolicy.isForcedSubtitle(rawLbl) && !label.contains("强制")) {
                        label += " (强制)"
                    }
                    if (((f.roleFlags and (C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND or C.ROLE_FLAG_TRANSCRIBES_DIALOG or C.ROLE_FLAG_CAPTION)) != 0 ||
                            KinoSubtitleTrackPolicy.isSdhSubtitle(rawLbl)) &&
                        !label.contains("听障") &&
                        !label.contains("SDH")
                    ) {
                        label += " (听障)"
                    }
                    if (((f.roleFlags and C.ROLE_FLAG_COMMENTARY) != 0 ||
                            KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(rawLbl)) &&
                        !label.contains("评论")
                    ) {
                        label += " (评论)"
                    }
                    val subMime = f.sampleMimeType?.lowercase(Locale.ROOT).orEmpty()
                    val subTag =
                        when {
                            MimeTypes.APPLICATION_PGS == subMime || subMime.contains("pgs") ->
                                "PGS 图形字幕"
                            subMime.contains("vobsub") || subMime.contains("dvd") ->
                                "VobSub 图形字幕"
                            MimeTypes.APPLICATION_DVBSUBS == subMime || subMime.contains("dvb") ->
                                "DVB 图形字幕"
                            subMime.contains("textst") ->
                                "TextST 字幕"
                            MimeTypes.TEXT_SSA == subMime ||
                                subMime.contains("ssa") ||
                                subMime.contains("ass") ||
                                subMime.contains("substation") -> "ASS 特效字幕"
                            MimeTypes.APPLICATION_SUBRIP == subMime ||
                                subMime.contains("subrip") -> "SRT 字幕"
                            MimeTypes.TEXT_VTT == subMime -> "VTT 字幕"
                            subMime.contains("ttml") -> "TTML 字幕"
                            subMime.contains("tx3g") -> "MP4 字幕"
                            subMime.contains("cea-608") || subMime.contains("cea-708") -> "CC 隐藏字幕"
                            meta != null && meta.codecName.isNotEmpty() -> meta.codecName
                            else -> ""
                        }
                    if (orphanIsoPid && !label.contains("扩展轨")) {
                        label += " · 扩展轨"
                    }
                    if (subTag.isNotEmpty() && !label.contains(subTag) && !label.contains("PGS")) {
                        label += " · $subTag"
                    }
                }
                out.add((if (group.isTrackSelected(i)) "✓ " else "") + label)
            }
        }
        if (type == C.TRACK_TYPE_TEXT && out.size > 1) {
            MoviePlayer.disambiguateDuplicateTrackLabels(out)
        }
        return out
    }

    @JvmStatic
    fun logMediaTrackSummary(tracks: Tracks?) {
        if (tracks == null) return
        try {
            val vInfo = StringBuilder()
            val aInfo = StringBuilder()
            val tInfo = StringBuilder()
            var aCount = 0
            var tCount = 0
            for (g in tracks.groups) {
                val type = g.type
                for (i in 0 until g.length) {
                    val f = g.getTrackFormat(i)
                    if (type == C.TRACK_TYPE_VIDEO && vInfo.isEmpty()) {
                        vInfo.append(f.width).append('x').append(f.height)
                        if (f.frameRate > 0) {
                            vInfo.append('@').append(String.format(Locale.US, "%.2f", f.frameRate))
                        }
                        if (f.sampleMimeType != null) vInfo.append(' ').append(f.sampleMimeType)
                        if (!f.codecs.isNullOrEmpty()) vInfo.append('(').append(f.codecs).append(')')
                        if (f.bitrate > 0) vInfo.append(' ').append(f.bitrate / 1000).append("kbps")
                    } else if (type == C.TRACK_TYPE_AUDIO) {
                        aCount++
                        if (aCount <= 4) {
                            if (aInfo.isNotEmpty()) aInfo.append(',')
                            val m = f.sampleMimeType?.replace("audio/", "") ?: "?"
                            aInfo.append(m).append('/').append(f.channelCount).append("ch")
                            if (!f.language.isNullOrEmpty()) aInfo.append(':').append(f.language)
                        }
                    } else if (type == C.TRACK_TYPE_TEXT) {
                        tCount++
                        if (tCount <= 8) {
                            if (tInfo.isNotEmpty()) tInfo.append(',')
                            val pidSuffix = f.id?.let { id ->
                                val tail = if (id.contains("/")) id.substring(id.lastIndexOf('/') + 1) else id
                                if (tail.isNotEmpty()) "#$tail:" else ""
                            }.orEmpty()
                            tInfo.append(pidSuffix).append(if (!f.language.isNullOrEmpty()) f.language else "und")
                        }
                    }
                }
            }
            AppLog.i(
                "MediaInfo",
                "tracks video=[$vInfo] audio($aCount)=[$aInfo] text($tCount)=[$tInfo]"
            )
        } catch (_: Throwable) {
        }
    }
}
