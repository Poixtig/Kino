// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.live

import com.poixtig.kino.*

import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

internal object KinoLiveControllerPolicySupport {
    @JvmStatic
    fun catalogCacheKey(
        epoch: Int,
        selectionKey: String?,
        udpxy: String?,
        preferHq: Boolean,
        epg: String?,
    ): String {
        val url = selectionKey ?: ""
        return "$epoch|$url|${udpxy ?: ""}|$preferHq|${epg ?: ""}"
    }

    @JvmStatic
    fun liveFeedId(source: LiveCatalog.Source): String {
        val identity = "${source.origin}\n${source.name}\n${source.url}"
        return UUID.nameUUIDFromBytes(identity.toByteArray(StandardCharsets.UTF_8)).toString()
    }

    @JvmStatic
    fun streamLabelsFor(
        udpxy: String?,
        metricsRaw: String?,
        channel: LiveCatalog.Channel?,
    ): Array<String> {
        if (channel == null || channel.streams.isEmpty()) return emptyArray()
        val safeUdpxy = udpxy ?: ""
        val metrics = LiveQualityPolicy.parseMetrics(metricsRaw ?: "")
        return Array(channel.streams.size) { index ->
            LiveQualityPolicy.formatStreamDisplayLabel(
                index,
                channel.streams[index],
                safeUdpxy,
                metrics,
            )
        }
    }

    @JvmStatic
    fun isPlayableLiveUrl(rawUrl: String?): Boolean {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false
        val u = rawUrl.trim()
        if (u.regionMatches(0, "webview://", 0, 10, ignoreCase = true)) return true
        if (LiveQualityPolicy.isEmbyLiveUrl(u)) return true
        return Cms.isMedia(LocalProxy.rewrite(u))
    }

    @JvmStatic
    fun isDirectExoLiveUrl(rawUrl: String?): Boolean {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false
        if (LiveQualityPolicy.isEmbyLiveUrl(rawUrl)) return true
        val rewritten = LocalProxy.rewrite(rawUrl.trim()) ?: return false
        val lower = rewritten.trim().lowercase(Locale.ROOT)
        return lower.startsWith("http://") ||
            lower.startsWith("https://") ||
            lower.startsWith("rtsp://") ||
            lower.startsWith("rtsps://") ||
            lower.startsWith("udp://") ||
            lower.startsWith("rtp://")
    }

    @JvmStatic
    fun resolveLivePlayerType(
        source: LiveCatalog.Source?,
        channel: LiveCatalog.Channel?,
        stream: LiveCatalog.Stream?,
    ): Int {
        val candidates =
            arrayOf(
                stream?.options?.get("playerType"),
                channel?.options?.get("playerType"),
                source?.options?.get("playerType"),
            )
        for (valStr in candidates) {
            if (!valStr.isNullOrBlank()) {
                val parsed = valStr.trim().toIntOrNull()
                if (parsed != null) return parsed
            }
        }
        return 0
    }
}
