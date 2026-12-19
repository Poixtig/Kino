// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.text.TextUtils
import androidx.media3.common.C
import com.poixtig.kino.media.KinoIsoEngine
import org.json.JSONObject
import java.util.Locale
import kotlin.math.max

/**
 * Media badge generation, HDMI passthrough capability probing, smart audio/subtitle auto-selection,
 * and track label formatting extracted from [MpvPlayer].
 */
internal object KinoMpvTrackAndBadgeSupport {

    @JvmStatic
    fun buildMediaBadges(
        width: Int,
        height: Int,
        videoCodec: String?,
        audioCodec: String?,
        videoGamma: String?,
        hwdecCurrent: String?,
        anime4kActive: Boolean,
    ): List<String> {
        val out = ArrayList<String>(4)
        val longEdge = max(width, height)
        val tier = when {
            longEdge >= 3800 -> "4K"
            longEdge >= 2500 -> "2K"
            longEdge >= 1900 -> "1080P"
            longEdge >= 1200 -> "720P"
            width > 0 && height > 0 -> "${height}P"
            else -> ""
        }
        if (tier.isNotEmpty()) out.add(tier)

        val vc = videoCodec?.trim()?.lowercase(Locale.ROOT) ?: ""
        val g = videoGamma?.trim()?.lowercase(Locale.ROOT) ?: ""
        when {
            vc.contains("dolby") || vc.contains("dovi") || vc.contains("dvhe") || vc.contains("dvh1") ->
                out.add("DOLBY VISION")
            g.contains("hlg") || g.contains("arib-std-b67") -> out.add("HLG HDR")
            g.contains("pq") || g.contains("smpte2084") || g.contains("st2084") -> out.add("HDR10")
            vc.contains("hevc") || vc.contains("h.265") || vc.contains("h265") -> out.add("HEVC")
            vc.contains("h.264") || vc.contains("h264") || vc.contains("avc") -> out.add("H.264")
            vc.contains("av1") || vc.contains("av01") -> out.add("AV1")
            vc.contains("vp9") -> out.add("VP9")
            vc.contains("mpeg4") || vc.contains("mp4v") -> out.add("MPEG4")
        }

        val ac = audioCodec?.trim()?.lowercase(Locale.ROOT) ?: ""
        when {
            ac.contains("eac3") || ac.contains("ec-3") -> out.add("DD+")
            ac.contains("ac3") || ac.contains("ac-3") -> out.add("DOLBY AUDIO")
            ac.contains("truehd") -> out.add("TRUEHD")
            ac.contains("dts-hd") || ac.contains("dtshd") -> out.add("DTS-HD")
            ac.contains("dts") -> out.add("DTS")
            ac.contains("flac") -> out.add("FLAC")
            ac.contains("opus") -> out.add("OPUS")
            ac.contains("aac") || ac.contains("mp4a") -> out.add("AAC")
            ac.contains("mp3") -> out.add("MP3")
        }

        val hw = hwdecCurrent?.trim()?.lowercase(Locale.ROOT) ?: ""
        when {
            anime4kActive -> out.add("MPV Anime4K")
            hw == "no" -> out.add("MPV 软解")
            else -> out.add("MPV 播放")
        }
        return out
    }

    @JvmStatic
    fun hdmiPassthroughFormats(audio: AudioManager?): String {
        if (audio == null) return ""
        val devices = try {
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        } catch (_: Throwable) {
            return ""
        } ?: return ""
        val supported = LinkedHashSet<String>()
        for (out in devices) {
            if (out == null) continue
            val type = out.type
            if (type != AudioDeviceInfo.TYPE_HDMI &&
                type != AudioDeviceInfo.TYPE_HDMI_ARC &&
                type != AudioDeviceInfo.TYPE_HDMI_EARC
            ) {
                continue
            }
            val encodings = try {
                out.encodings
            } catch (_: Throwable) {
                null
            } ?: continue
            for (encoding in encodings) {
                when (encoding) {
                    AudioFormat.ENCODING_AC3 -> supported.add("ac3")
                    AudioFormat.ENCODING_E_AC3, AudioFormat.ENCODING_E_AC3_JOC -> supported.add("eac3")
                    AudioFormat.ENCODING_DTS -> supported.add("dts")
                    AudioFormat.ENCODING_DTS_HD -> supported.add("dts-hd")
                    AudioFormat.ENCODING_DOLBY_TRUEHD -> supported.add("truehd")
                }
            }
        }
        return TextUtils.join(",", supported)
    }

    /**
     * Picks the best MPV audio track ID (`aid`) to switch to, or returns `-1` if the currently
     * selected track is already optimal.
     */
    @JvmStatic
    fun selectPreferredAudioTrackId(
        audioTracks: List<JSONObject>,
        activeIsoMountedUrl: String?,
        prefMode: Int,
    ): Int {
        if (audioTracks.size <= 1) return -1
        val isoAudio = KinoIsoEngine.getAudioMetadata(activeIsoMountedUrl)
        var currentAid = -1
        var bestAid = -1
        var bestScore = Int.MIN_VALUE
        for (i in audioTracks.indices) {
            val tr = audioTracks[i]
            val id = tr.optInt("id", -1)
            if (id <= 0) continue
            if (tr.optBoolean("selected", false)) currentAid = id
            val title = tr.optString("title", "").lowercase(Locale.ROOT)
            var lang = tr.optString("lang", "").lowercase(Locale.ROOT)
            val codec = tr.optString("codec", "").lowercase(Locale.ROOT)
            val visualImpaired = tr.optBoolean("visual-impaired", false)
            val ch = tr.optInt("demux-channel-count", 0)
            val demuxId = tr.optInt("demux-id", -1)
            val meta = matchIsoMeta(isoAudio, demuxId, i)
            if (lang.isEmpty() && meta != null) lang = meta.languageCode.lowercase(Locale.ROOT)
            val role = meta?.role?.lowercase(Locale.ROOT) ?: ""

            var score = 0
            val isAdOrComm = visualImpaired ||
                title.contains("comment") ||
                title.contains("descript") ||
                title.contains("visual") ||
                title.contains("narrat") ||
                title.contains("视障") ||
                title.contains("口述") ||
                title.contains("解说") ||
                title.contains("评论") ||
                role.isNotEmpty()
            if (isAdOrComm) score -= 800
            if (ch >= 6) score += 60 else if (ch >= 2) score += 20
            if (codec.contains("truehd") || codec.contains("dts") || codec.contains("flac") || codec.contains("pcm")) {
                score += 45
            } else if (codec.contains("eac3") || codec.contains("ac3")) {
                score += 20
            }
            val isChinese = lang.startsWith("zh") ||
                lang.startsWith("chi") ||
                lang.startsWith("zho") ||
                lang.startsWith("cmn") ||
                title.contains("国语") ||
                title.contains("中文") ||
                title.contains("mandarin")
            if (prefMode == 1 && isChinese) score += 120
            if (prefMode == 2 && i == 0 && !isAdOrComm) score += 80
            score -= i * 2
            if (score > bestScore) {
                bestScore = score
                bestAid = id
            }
        }
        return if (bestAid > 0 && bestAid != currentAid) bestAid else -1
    }

    /**
     * Two-pass smart subtitle selector: avoids order-dependent switching between two non-Chinese
     * tracks when a subtitle is already selected, while always upgrading to Chinese if available.
     */
    @JvmStatic
    fun selectPreferredSubtitleTrackId(
        subTracks: List<JSONObject>,
        activeIsoMountedUrl: String?,
    ): Int {
        if (subTracks.isEmpty()) return -1
        val isoSub = KinoIsoEngine.getSubtitleMetadata(activeIsoMountedUrl)
        var anySelected = false
        var selectedIsCn = false
        var currentSid = -1
        val isCnFlags = BooleanArray(subTracks.size)
        val scores = IntArray(subTracks.size)

        for (i in subTracks.indices) {
            val tr = subTracks[i]
            val id = tr.optInt("id", -1)
            if (id <= 0) continue
            val title = tr.optString("title", "").lowercase(Locale.ROOT)
            var lang = tr.optString("lang", "").lowercase(Locale.ROOT)
            val demuxId = tr.optInt("demux-id", -1)
            val meta = matchIsoMeta(isoSub, demuxId, i)
            if (lang.isEmpty() && meta != null) lang = meta.languageCode.lowercase(Locale.ROOT)

            val isCn = lang.startsWith("zh") ||
                lang.startsWith("chi") ||
                lang.startsWith("zho") ||
                lang.contains("chs") ||
                lang.contains("cht") ||
                title.contains("中") ||
                title.contains("简") ||
                title.contains("繁") ||
                title.contains("chs") ||
                title.contains("cht")
            isCnFlags[i] = isCn
            if (tr.optBoolean("selected", false)) {
                anySelected = true
                currentSid = id
                if (isCn) selectedIsCn = true
            }
            var score = if (isCn) 200 else 10
            if (title.contains("简") || title.contains("chs") || lang.contains("hans")) score += 30
            if (title.contains("双语")) score += 20
            if (tr.optBoolean("forced", false)) score -= 40
            if (tr.optBoolean("hearing-impaired", false)) score -= 20
            scores[i] = score
        }

        if (anySelected && selectedIsCn) return -1

        var bestSid = -1
        var bestScore = Int.MIN_VALUE
        for (i in subTracks.indices) {
            val id = subTracks[i].optInt("id", -1)
            if (id <= 0) continue
            if (!isCnFlags[i] && anySelected) continue
            if (scores[i] > bestScore) {
                bestScore = scores[i]
                bestSid = id
            }
        }
        return if (bestSid > 0 && bestSid != currentSid) bestSid else -1
    }

    @JvmStatic
    fun formatTrackLabels(
        type: Int,
        tracks: List<JSONObject>,
        activeIsoMountedUrl: String?,
    ): List<String> {
        val labels = ArrayList<String>(tracks.size)
        val isoMeta = when (type) {
            C.TRACK_TYPE_AUDIO -> KinoIsoEngine.getAudioMetadata(activeIsoMountedUrl)
            C.TRACK_TYPE_TEXT -> KinoIsoEngine.getSubtitleMetadata(activeIsoMountedUrl)
            else -> emptyList()
        }
        for (i in tracks.indices) {
            val t = tracks[i]
            val selected = t.optBoolean("selected", false)
            val title = t.optString("title", "").trim()
            val langRaw = t.optString("lang", "").trim()
            val codecRaw = t.optString("codec", "").trim()
            val decoderDesc = t.optString("codec-desc", "").trim()
            val demuxId = t.optInt("demux-id", -1)
            val meta = matchIsoMeta(isoMeta, demuxId, i)

            var label: String
            when (type) {
                C.TRACK_TYPE_VIDEO -> {
                    val w = t.optInt("demux-w", 0)
                    val h = t.optInt("demux-h", 0)
                    label = if (w > 0 && h > 0) "${w}×${h}" else "视频轨 ${i + 1}"
                    if (codecRaw.isNotEmpty()) label += " · ${codecRaw.uppercase(Locale.ROOT)}"
                }
                C.TRACK_TYPE_AUDIO -> {
                    var langName = MoviePlayer.readableLanguage(langRaw)
                    if (langName.isEmpty() && meta != null) {
                        langName = MoviePlayer.readableLanguage(meta.languageCode)
                    }
                    label = when {
                        title.isNotEmpty() && langName.isNotEmpty() && !title.contains(langName) ->
                            "$langName · $title"
                        title.isNotEmpty() -> title
                        langName.isNotEmpty() -> langName
                        else -> "音轨 ${i + 1}"
                    }
                    val lowerTitle = title.lowercase(Locale.ROOT)
                    val isVisualImpaired = t.optBoolean("visual-impaired", false) ||
                        lowerTitle.contains("descript") ||
                        title.contains("视障") ||
                        title.contains("口述")
                    val isCommentary = lowerTitle.contains("comment") ||
                        title.contains("评论") ||
                        (meta != null && meta.role.isNotEmpty())
                    if (isVisualImpaired && !label.contains("口述") && !label.contains("视障")) {
                        label += " (口述影像)"
                    } else if (isCommentary && !label.contains("评论")) {
                        label += " (评论轨)"
                    }
                    var prettyCodec =
                        if (meta != null && meta.codecName.isNotEmpty()) {
                            meta.codecName
                        } else {
                            MoviePlayer.detailedAudioCodec(codecRaw, decoderDesc)
                        }
                    if (prettyCodec.isEmpty() && codecRaw.isNotEmpty()) {
                        prettyCodec = codecRaw.uppercase(Locale.ROOT)
                    }
                    if ((lowerTitle.contains("atmos") || decoderDesc.lowercase(Locale.ROOT).contains("atmos")) &&
                        !prettyCodec.contains("Atmos")
                    ) {
                        prettyCodec += " Atmos"
                    }
                    if (prettyCodec.isNotEmpty() && !label.contains(prettyCodec)) {
                        label += " · $prettyCodec"
                    }
                    val ch = t.optInt("demux-channel-count", 0)
                    val chStr =
                        if (ch > 0) {
                            MoviePlayer.formatChannelLayout(ch)
                        } else {
                            meta?.channelLayout ?: ""
                        }
                    if (chStr.isNotEmpty() && !label.contains(chStr)) {
                        label += " · $chStr"
                    }
                }
                else -> {
                    var langName = MoviePlayer.readableLanguage(langRaw)
                    if (langName.isEmpty() && meta != null) {
                        langName = MoviePlayer.readableLanguage(meta.languageCode)
                    }
                    label = when {
                        title.isNotEmpty() && langName.isNotEmpty() && !title.contains(langName) ->
                            "$langName · $title"
                        title.isNotEmpty() -> title
                        langName.isNotEmpty() -> langName
                        else -> "字幕 ${i + 1}"
                    }
                    if (t.optBoolean("forced", false) && !label.contains("强制")) {
                        label += " (强制)"
                    }
                    if (t.optBoolean("hearing-impaired", false) && !label.contains("听障")) {
                        label += " (听障)"
                    }
                    val lowerCodec = codecRaw.lowercase(Locale.ROOT)
                    val subFmt = when {
                        lowerCodec.contains("pgs") -> "PGS 图形字幕"
                        lowerCodec.contains("ass") -> "ASS 特效字幕"
                        lowerCodec.contains("dvd") -> "DVD 图形字幕"
                        meta != null && meta.codecName.isNotEmpty() -> meta.codecName
                        else -> codecRaw.uppercase(Locale.ROOT)
                    }
                    if (subFmt.isNotEmpty() && !label.contains(subFmt)) {
                        label += " · $subFmt"
                    }
                }
            }
            labels.add((if (selected) "✓ " else "") + label)
        }
        if (type == C.TRACK_TYPE_TEXT && labels.size > 1) {
            MoviePlayer.disambiguateDuplicateTrackLabels(labels)
        }
        return labels
    }

    private fun matchIsoMeta(
        isoList: List<KinoIsoEngine.IsoStreamMeta>,
        demuxId: Int,
        index: Int,
    ): KinoIsoEngine.IsoStreamMeta? {
        if (isoList.isEmpty()) return null
        if (demuxId > 0) {
            for (m in isoList) {
                if (m.pid == demuxId) return m
            }
        }
        return if (index in isoList.indices) isoList[index] else null
    }
}
