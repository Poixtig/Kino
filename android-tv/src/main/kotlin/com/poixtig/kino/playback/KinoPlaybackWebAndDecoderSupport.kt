// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.playback

import com.poixtig.kino.*

import android.widget.FrameLayout
import java.util.Collections

/**
 * Web-page media resolution, in-place switch failure handling, and decoder fallback policy
 * extracted from [PlaybackController].
 */
internal object KinoPlaybackWebAndDecoderSupport {

    @JvmStatic
    fun resolveWebPage(
        a: MainActivity,
        s: Cms.Site,
        v: Cms.Video,
        ep: Cms.Episode,
        prefix: String?,
    ) {
        val address = (prefix ?: "") + ep.url
        if (!Cms.isHttp(address)) {
            a.changingMiniEpisode = false
            PlaybackController.clearPlaybackLoading(a)
            failInPlaceSwitch(a, "解析页面地址不受支持。")
            return
        }
        val ticket = a.generation
        val serial = a.playbackResolveSerial
        try {
            val sniffRules = a.config?.rules ?: Collections.emptyList()
            val adHosts = a.config?.ads ?: Collections.emptyList()
            val clickJs = ep.media?.optString("click", "") ?: ""
            a.webResolver =
                WebResolver(
                    a,
                    address,
                    ep.headers,
                    sniffRules,
                    adHosts,
                    clickJs,
                    object : WebResolver.Listener {
                        override fun media(url: String, headers: Map<String, String>) {
                            if (ticket != a.generation || serial != a.playbackResolveSerial) return
                            a.webResolver = null
                            PlaybackController.clearPlaybackLoading(a)
                            val resolved = Cms.Episode()
                            resolved.name = ep.name
                            resolved.url = url
                            resolved.headers.putAll(headers)
                            resolved.media = ep.media
                            PlaybackController.openPlayer(a, s, v, resolved)
                        }

                        override fun failed(reason: String) {
                            if (ticket == a.generation && serial == a.playbackResolveSerial) {
                                a.changingMiniEpisode = false
                                PlaybackController.clearPlaybackLoading(a)
                                PlaybackController.stopWeb(a)
                                failInPlaceSwitch(a, reason)
                            }
                        }
                    },
                )
            val webView = a.webResolver?.view()
            if (webView != null) {
                a.playbackLoading!!.addView(webView, FrameLayout.LayoutParams(1, 1))
            }
        } catch (error: Exception) {
            AppLog.w("PlaybackController", "WebResolver init failed", error)
            a.changingMiniEpisode = false
            PlaybackController.clearPlaybackLoading(a)
            failInPlaceSwitch(a, "这台设备无法打开网页播放组件。")
        }
    }

    @JvmStatic
    fun failInPlaceSwitch(a: MainActivity, message: String) {
        a.quietResolveGeneration = -1
        PlaybackController.clearPendingHistoryMigration(a)
        a.playerChrome?.setLoading(false)
        if (a.current != null && a.current!!.player) {
            if (a.playerChrome != null && (!a.prepared || a.player == null)) {
                a.playerChrome!!.setTerminalError(message)
            }
            a.playStatus?.text = message
            PlaybackController.showControls(a, true)
        }
        a.toast(message)
    }

    @JvmStatic
    fun useAutomaticDecoderFallback(
        decoderPreference: Int,
        fallbackRequested: Boolean,
    ): Boolean = decoderPreference == 0 && fallbackRequested
}
