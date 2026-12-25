// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import com.poixtig.kino.*
import com.poixtig.kino.danmu.DanmuOwnership

import org.json.JSONObject

internal object KinoPlaybackDanmuPolicySupport {
    @JvmStatic
    fun danmuServerSignature(cfg: DanmuSettingsPanel.DanmuConfig?): String {
        if (cfg == null) return ""
        return "${cfg.serverUrls}|${cfg.appId}|${cfg.appSecret}"
    }

    @JvmStatic
    fun shouldApplyAsyncMatchResult(
        requestCfg: DanmuSettingsPanel.DanmuConfig?,
        latestCfg: DanmuSettingsPanel.DanmuConfig?,
    ): Boolean {
        if (requestCfg == null || latestCfg == null || !latestCfg.enabled) return false
        return danmuServerSignature(requestCfg) == danmuServerSignature(latestCfg)
    }

    @JvmStatic
    fun shouldStartSegmentedSessionOnConfigUpdate(
        enabled: Boolean,
        serverUrls: String?,
        hasActiveSegmentedSession: Boolean,
        hasLegacyLoadedDanmaku: Boolean,
        previousServerSignature: String?,
        nextServerSignature: String?,
    ): Boolean {
        if (!enabled || serverUrls.isNullOrBlank()) return false
        val prev = previousServerSignature ?: ""
        val next = nextServerSignature ?: ""
        val serverChanged = prev != next
        if (hasLegacyLoadedDanmaku) return serverChanged
        return !hasActiveSegmentedSession || serverChanged
    }

    @JvmStatic
    fun collectResolvedDanmakuUrls(media: JSONObject?): ArrayList<String> {
        val out = LinkedHashSet<String>()
        if (media != null) {
            val list = media.optJSONArray("danmakuList")
            if (list != null) {
                for (i in 0 until list.length()) {
                    val u = list.optString(i, "").trim()
                    if (u.isNotEmpty()) out.add(u)
                }
            }
            val primary = media.optString("danmaku", "").trim()
            if (primary.isNotEmpty()) out.add(primary)
        }
        return ArrayList(out)
    }

    @JvmStatic
    fun resolvedDanmakuSourceKind(media: JSONObject?): DanmuOwnership.SourceKind {
        return if (media != null && media.optString("_danmakuSource", "") == "plugin") {
            DanmuOwnership.SourceKind.PLUGIN_PUSH
        } else {
            DanmuOwnership.SourceKind.SOURCE_BUNDLED
        }
    }
}
