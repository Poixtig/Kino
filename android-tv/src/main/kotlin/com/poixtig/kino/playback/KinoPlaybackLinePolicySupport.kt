// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import com.poixtig.kino.*

import java.util.Locale
import java.util.regex.Pattern

/**
 * Pure playback line classification, cloud-drive family extraction, auto-hop policy,
 * and episode/line identity helpers extracted from [PlaybackResolver].
 */
internal object KinoPlaybackLinePolicySupport {

    private val GO_PROXY_BRAND_PAT =
        Pattern.compile(".*(?:夸克|夸父|UC|优汐|阿里|百度|嘟嘟|115|123|天翼|移动|迅雷)\\s*GO.*")
    private val WS_STRIP_PAT = Pattern.compile("\\s+")
    private val STABLE_EPISODE_ID_KEYS =
        arrayOf("episode_id", "episodeId", "file_id", "fileId", "fid", "share_file_id")

    @JvmStatic
    fun looksLikeNetdiskLine(s: Cms.Site?, line: Cms.Line?, url: String?): Boolean {
        val combined =
            ((s?.name ?: "") +
                " " +
                (s?.api ?: "") +
                " " +
                (line?.name ?: "") +
                " " +
                (url ?: ""))
                .lowercase(Locale.ROOT)
        return combined.contains("原画") ||
            combined.contains("原畫") ||
            combined.contains("网盘") ||
            combined.contains("云盘") ||
            combined.contains("百度") ||
            combined.contains("摆渡") ||
            combined.contains("夸克") ||
            combined.contains("夸父") ||
            combined.contains("阿里") ||
            combined.contains("天翼") ||
            combined.contains("移动") ||
            combined.contains("优汐") ||
            combined.contains("嘟嘟") ||
            combined.contains("迅雷") ||
            combined.contains("雷鲸") ||
            combined.contains("玩偶") ||
            combined.contains("盘他") ||
            combined.contains("扫码") ||
            combined.contains("115") ||
            combined.contains("123") ||
            combined.contains("uc") ||
            combined.contains("pan") ||
            combined.contains("quark") ||
            combined.contains("baidu") ||
            combined.contains("wogg") ||
            combined.contains("bpanso") ||
            combined.contains("dudu") ||
            combined.contains("youxi") ||
            combined.contains("qr") ||
            combined.contains("/proxy/play")
    }

    @JvmStatic
    fun isQrOrAuthPromptLine(line: Cms.Line?, ep: Cms.Episode?): Boolean {
        val combined =
            ((line?.name ?: "") +
                " " +
                (ep?.name ?: "") +
                " " +
                (ep?.url ?: ""))
                .lowercase(Locale.ROOT)
        return combined.contains("扫码") ||
            combined.contains("二维码") ||
            combined.contains("qr-required") ||
            combined.contains("qrcode") ||
            combined.contains("登录") ||
            combined.contains("登入") ||
            combined.contains("授权")
    }

    @JvmStatic
    fun isGoProxyLineName(lineName: String?): Boolean {
        if (lineName == null || lineName.trim().isEmpty()) return false
        val upper = lineName.trim().uppercase(Locale.ROOT)
        return upper.contains("GO原画") ||
            upper.contains("GO原畫") ||
            upper.contains("GOPROXY") ||
            upper.contains("ALIPROXY") ||
            GO_PROXY_BRAND_PAT.matcher(upper).matches()
    }

    @JvmStatic
    fun extractCloudDriveFamily(text: String?): String {
        if (text == null || text.trim().isEmpty()) return ""
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.contains("夸克") || lower.contains("夸父") || lower.contains("quark")) {
            return "quark"
        }
        if (lower.contains("uc") || lower.contains("优汐") || lower.contains("youxi")) {
            return "uc"
        }
        if (lower.contains("百度") ||
            lower.contains("摆渡") ||
            lower.contains("嘟嘟") ||
            lower.contains("baidu") ||
            lower.contains("dudu")
        ) {
            return "baidu"
        }
        if (lower.contains("阿里") || lower.contains("阿狸") || lower.contains("ali")) {
            return "ali"
        }
        if (lower.contains("115")) return "115"
        if (lower.contains("123")) return "123"
        if (lower.contains("天翼") || lower.contains("189")) return "189"
        if (lower.contains("移动") || lower.contains("139")) return "139"
        if (lower.contains("迅雷") || lower.contains("雷鲸") || lower.contains("thunder")) {
            return "thunder"
        }
        return ""
    }

    @JvmStatic
    fun canAutoHopToLine(s: Cms.Site?, candidateLine: Cms.Line?, candidateEp: Cms.Episode?): Boolean {
        if (candidateLine == null || candidateEp == null) return false
        return !looksLikeNetdiskLine(s, candidateLine, candidateEp.url)
    }

    @JvmStatic
    fun canAutoHopToLine(
        s: Cms.Site?,
        failedLine: Cms.Line?,
        candidateLine: Cms.Line?,
        candidateEp: Cms.Episode?
    ): Boolean {
        if (candidateLine == null || candidateEp == null) return false
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false
        if (canAutoHopToLine(s, candidateLine, candidateEp)) return true
        if (failedLine == null || candidateLine === failedLine) return false
        val failedFam = extractCloudDriveFamily(failedLine.name)
        val candFam = extractCloudDriveFamily(candidateLine.name)
        return failedFam.isNotEmpty() &&
            failedFam == candFam &&
            !isGoProxyLineName(candidateLine.name)
    }

    @JvmStatic
    fun canAutoHopCrossDriveFallback(
        s: Cms.Site?,
        failedLine: Cms.Line?,
        candidateLine: Cms.Line?,
        candidateEp: Cms.Episode?
    ): Boolean {
        if (failedLine == null ||
            candidateLine == null ||
            candidateLine === failedLine ||
            candidateEp == null
        ) {
            return false
        }
        if (isQrOrAuthPromptLine(candidateLine, candidateEp)) return false
        if (isGoProxyLineName(candidateLine.name)) return false
        val failedFam = extractCloudDriveFamily(failedLine.name)
        val candFam = extractCloudDriveFamily(candidateLine.name)
        return failedFam.isNotEmpty() && candFam.isNotEmpty() && failedFam != candFam
    }

    @JvmStatic
    fun extractStableEpisodeId(ep: Cms.Episode?): String {
        if (ep == null || ep.media == null) return ""
        for (key in STABLE_EPISODE_ID_KEYS) {
            val value = Cms.optSafeString(ep.media, key, "").trim()
            if (value.isNotEmpty()) return "$key:$value"
        }
        return ""
    }

    @JvmStatic
    fun normalizeLineIdentity(name: String?): String {
        if (name == null) return ""
        return WS_STRIP_PAT.matcher(name.trim()).replaceAll("").lowercase(Locale.ROOT)
    }
}
