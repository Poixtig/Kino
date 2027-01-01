// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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
        val out = ArrayList<String>(6)
        val longEdge = max(width, height)
        val tier = when {
            longEdge >= 7200 -> "8K"
            longEdge >= 3600 -> "4K"
            longEdge >= 2400 -> "2K"
            longEdge >= 1800 -> "1080P"
            longEdge >= 1200 -> "720P"
            width > 0 && height > 0 -> "${height}P"
            else -> ""
        }
        if (tier.isNotEmpty()) out.add(tier)

        val vc = videoCodec?.trim()?.lowercase(Locale.ROOT) ?: ""
        val g = videoGamma?.trim()?.lowercase(Locale.ROOT) ?: ""
        // Dynamic range (independent from video codec so DV/HDR + HEVC/AV1 both emit cleanly)
        when {
            vc.contains("dolby") || vc.contains("dovi") || vc.contains("dvhe") || vc.contains("dvh1") ->
                out.add("DOLBY VISION")
            g.contains("hdr10+") || g.contains("hdr10plus") -> out.add("HDR10+")
            g.contains("vivid") -> out.add("HDR VIVID")
            g.contains("hlg") || g.contains("arib-std-b67") -> out.add("HLG")
            g.contains("pq") || g.contains("smpte2084") || g.contains("st2084") -> out.add("HDR10")
        }
        // Video codec
        when {
            vc.contains("vvc") || vc.contains("h.266") || vc.contains("h266") -> out.add("VVC")
            vc.contains("av1") || vc.contains("av01") -> out.add("AV1")
            vc.contains("hevc") || vc.contains("h.265") || vc.contains("h265") -> out.add("HEVC")
            vc.contains("h.264") || vc.contains("h264") || vc.contains("avc") -> out.add("H.264")
            vc.contains("vp9") || vc.contains("vp09") -> out.add("VP9")
        }

        val ac = audioCodec?.trim()?.lowercase(Locale.ROOT) ?: ""
        when {
            ac.contains("atmos") || ac.contains("eac3-joc") || ac.contains("joc") -> out.add("ATMOS")
            ac.contains("truehd") || ac.contains("mlp") -> out.add("TRUEHD")
            ac.contains("dts:x") || ac.contains("dts-x") || ac.contains("dtsx") -> out.add("DTS:X")
            (ac.contains("dts-hd") || ac.contains("dtshd")) && (ac.contains("ma") || ac.contains("master")) -> out.add("DTS-HD MA")
            (ac.contains("dts-hd") || ac.contains("dtshd")) && (ac.contains("hr") || ac.contains("high res")) -> out.add("DTS-HD HR")
            ac.contains("dts-hd") || ac.contains("dtshd") -> out.add("DTS-HD")
            ac.contains("dts") -> out.add("DTS")
            ac.contains("av3a") || ac.contains("audio vivid") -> out.add("AUDIO VIVID")
            ac.contains("ac-4") || ac.contains("ac4") -> out.add("AC-4")
            ac.contains("eac3") || ac.contains("ec-3") -> out.add("DD+")
            ac.contains("ac3") || ac.contains("ac-3") -> out.add("DD")
            ac.contains("flac") -> out.add("FLAC")
            ac.contains("alac") -> out.add("ALAC")
            ac.contains("pcm") -> out.add("LPCM")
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
                    AudioFormat.ENCODING_DTS_HD, 27 -> supported.add("dts-hd") // 27 = ENCODING_DTS_UHD_P1 (API 33+)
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
    @JvmOverloads
    fun selectPreferredAudioTrackId(
        audioTracks: List<JSONObject>,
        activeIsoMountedUrl: String?,
        prefMode: Int,
        expectedOriginalLanguages: List<String> = emptyList(),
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

            val isAdOrComm = visualImpaired ||
                KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(title) ||
                title.contains("narrat") ||
                role.isNotEmpty()
            var score = if (prefMode == SubtitlePreferenceStore.AUDIO_PREF_SMART) {
                KinoOriginalAudioPolicy.scoreAudioTrackForSmartMode(
                    index = i,
                    langCode = lang,
                    titleOrLabel = title,
                    codec = codec,
                    channels = ch,
                    isCommentaryOrAd = isAdOrComm,
                    expectedOriginalLanguages = expectedOriginalLanguages,
                )
            } else {
                var s = 0
                if (isAdOrComm) s -= 800
                if (ch >= 6) s += 60 else if (ch >= 2) s += 20
                if (codec.contains("truehd") || codec.contains("dts") || codec.contains("flac") || codec.contains("pcm")) {
                    s += 45
                } else if (codec.contains("eac3") || codec.contains("ac3")) {
                    s += 20
                }
                val isChinese = lang.startsWith("zh") ||
                    lang.startsWith("chi") ||
                    lang.startsWith("zho") ||
                    lang.startsWith("cmn") ||
                    lang.startsWith("yue") ||
                    title.contains("国语") ||
                    title.contains("國語") ||
                    title.contains("普通话") ||
                    title.contains("华语") ||
                    title.contains("華語") ||
                    title.contains("粤语") ||
                    title.contains("粵語") ||
                    title.contains("台配") ||
                    title.contains("港配") ||
                    title.contains("中文") ||
                    title.contains("mandarin") ||
                    title.contains("cantonese")
                if (prefMode == 1 && isChinese) s += 120
                if (prefMode == 2 && i == 0 && !isAdOrComm) s += 80
                s - i * 2
            }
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

            val bucket = KinoSubtitleTrackPolicy.detectLangBucket("$lang $title")
            val isCn = bucket.startsWith("zh")
            val isForced = tr.optBoolean("forced", false) || KinoSubtitleTrackPolicy.isForcedSubtitle(title)
            val isSdh = tr.optBoolean("hearing-impaired", false) || KinoSubtitleTrackPolicy.isSdhSubtitle(title)
            val isComm = KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(title)
            isCnFlags[i] = isCn
            if (tr.optBoolean("selected", false)) {
                anySelected = true
                currentSid = id
                if (isCn && !isForced && !isComm) selectedIsCn = true
            }
            var score = if (isCn) 200 else 10
            if (bucket == "zh-hans-bi") score += 45
            else if (bucket == "zh-hans") score += 35
            else if (bucket == "zh-hant-bi") score += 28
            else if (bucket == "zh-hant") score += 20
            if (isForced) score -= 90
            if (isComm) score -= 120
            if (isSdh) score -= 20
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
                    label = KinoSubtitleTrackPolicy.localizeTrackBaseLabel(
                        rawTitle = title,
                        langName = langName,
                        isAudio = true,
                        fallbackLabel = "音轨 ${i + 1}",
                    )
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
                            KinoMediaCodecFormatter.detailedAudioCodec(codecRaw, decoderDesc, title)
                        }
                    if (prettyCodec.isEmpty() && codecRaw.isNotEmpty()) {
                        prettyCodec = codecRaw.uppercase(Locale.ROOT)
                    }
                    if ((lowerTitle.contains("atmos") || decoderDesc.lowercase(Locale.ROOT).contains("atmos")) &&
                        !prettyCodec.contains("Atmos") && !prettyCodec.contains("全景声")
                    ) {
                        prettyCodec += " 全景声"
                    }
                    if (prettyCodec.isNotEmpty() && !label.contains(prettyCodec)) {
                        label += " · $prettyCodec"
                    }
                    val ch = t.optInt("demux-channel-count", 0)
                    val chRaw = t.optString("demux-channels", "")
                    val chStr = when {
                        KinoMediaCodecFormatter.parseChannelLayoutString(chRaw).isNotEmpty() ->
                            KinoMediaCodecFormatter.parseChannelLayoutString(chRaw)
                        ch > 0 -> MoviePlayer.formatChannelLayout(ch)
                        else -> meta?.channelLayout ?: ""
                    }
                    if (chStr.isNotEmpty() && !label.contains(chStr)) {
                        label += " · $chStr"
                    }
                    val sr = t.optInt("demux-samplerate", 0)
                    if (sr >= 96000) {
                        val khz = "${sr / 1000}kHz"
                        if (!label.contains(khz)) label += " · $khz"
                    }
                }
                else -> {
                    val isExternal = t.optBoolean("external", false)
                    val extFile = t.optString("external-filename", "").trim()
                    val extBase = if (extFile.isNotEmpty()) extFile.substringAfterLast('/').substringAfterLast('\\') else ""
                    var langName = MoviePlayer.readableLanguage(langRaw)
                    if (langName.isEmpty() && meta != null) {
                        langName = MoviePlayer.readableLanguage(meta.languageCode)
                    }
                    val clueText = "$title $extBase"
                    if (langName.isEmpty() && clueText.isNotBlank()) {
                        langName = when (KinoSubtitleTrackPolicy.detectLangBucket(clueText)) {
                            "zh-hans-bi" -> "简英双语"
                            "zh-hant-bi" -> "繁英双语"
                            "zh-hans" -> "简体中文"
                            "zh-hant" -> "繁体中文"
                            "zh-yue" -> "粤语"
                            "zh" -> "中文"
                            "en" -> "英语"
                            "ja" -> "日语"
                            "ko" -> "韩语"
                            else -> ""
                        }
                    }
                    val displayTitle = if (title.isNotEmpty()) title else extBase
                    label = KinoSubtitleTrackPolicy.localizeTrackBaseLabel(
                        rawTitle = displayTitle,
                        langName = langName,
                        isAudio = false,
                        fallbackLabel = "字幕 ${i + 1}",
                    )
                    if (isExternal && !label.contains("外挂")) {
                        label = "外挂 · $label"
                    }
                    if ((t.optBoolean("forced", false) || KinoSubtitleTrackPolicy.isForcedSubtitle(clueText)) &&
                        !label.contains("强制")
                    ) {
                        label += " (强制)"
                    }
                    if ((t.optBoolean("hearing-impaired", false) || KinoSubtitleTrackPolicy.isSdhSubtitle(clueText)) &&
                        !label.contains("听障") && !label.contains("SDH")
                    ) {
                        label += " (听障)"
                    }
                    if (KinoSubtitleTrackPolicy.isCommentaryOrAdTrack(clueText) && !label.contains("评论")) {
                        label += " (评论)"
                    }
                    val lowerCodec = codecRaw.lowercase(Locale.ROOT)
                    val subFmt = when {
                        lowerCodec.contains("pgs") -> "PGS 图形字幕"
                        lowerCodec.contains("ass") || lowerCodec.contains("ssa") || lowerCodec.contains("substation") -> "ASS 特效字幕"
                        lowerCodec.contains("subrip") || lowerCodec == "srt" -> "SRT 字幕"
                        lowerCodec.contains("webvtt") || lowerCodec == "vtt" -> "VTT 字幕"
                        lowerCodec.contains("dvd") || lowerCodec.contains("vobsub") -> "VobSub 图形字幕"
                        lowerCodec.contains("dvb") -> "DVB 图形字幕"
                        lowerCodec.contains("mov_text") || lowerCodec.contains("tx3g") -> "MP4 字幕"
                        lowerCodec.contains("608") || lowerCodec.contains("708") || lowerCodec.contains("arib") -> "CC 隐藏字幕"
                        lowerCodec.contains("sami") -> "SAMI 字幕"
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
