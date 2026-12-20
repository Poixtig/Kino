// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import java.util.Locale

/**
 * Live channel drawer monogram color, logo binder, time-slot EPG formatter, and default
 * group channel lookup helpers extracted from [TvLiveChannelDrawer].
 */
internal object KinoLiveDrawerChannelUiSupport {

    @JvmStatic
    fun channelMonogramBgColor(channelName: String?): Int {
        if (channelName == null || channelName.trim().isEmpty()) return 0x26ffffff
        val u = channelName.trim().uppercase(Locale.ROOT)
        if (u.contains("CCTV") || u.contains("央视") || u.contains("CGTN")) {
            return 0x42b91c1c
        }
        if (u.contains("卫视")) {
            return 0x3e1d4ed8
        }
        if (u.contains("电影") || u.contains("影院") || u.contains("剧场") || u.contains("CHC")) {
            return 0x40b45309
        }
        if (u.contains("体育") || u.contains("NBA") || u.contains("足球") || u.contains("电竞")) {
            return 0x3e047857
        }
        return 0x28334155
    }

    @JvmStatic
    fun bindChannelLogo(
        a: MainActivity?,
        logoView: ImageView?,
        monoView: TextView?,
        logoUrl: String?,
    ) {
        if (logoView == null) return
        val cleanUrl = logoUrl?.trim() ?: ""
        logoView.setImageDrawable(null)
        logoView.visibility = View.GONE
        if (monoView != null) monoView.visibility = View.VISIBLE
        if (a == null || cleanUrl.isEmpty()) {
            if (a != null) ImageLoader.unbindBitmapTarget(a, logoView)
            return
        }
        val expectedTicket = a.generation
        ImageLoader.loadTransparentArtworkBitmap(
            a,
            cleanUrl,
            a.dp(72f),
            a.dp(72f),
            expectedTicket,
            0,
            logoView,
        ) { bmp ->
            if (a.isFinishing ||
                a.generation != expectedTicket ||
                bmp == null ||
                bmp.isRecycled ||
                bmp.width <= 0 ||
                bmp.height <= 0
            ) {
                return@loadTransparentArtworkBitmap
            }
            logoView.setImageBitmap(bmp)
            logoView.visibility = View.VISIBLE
            if (monoView != null) {
                monoView.visibility = View.GONE
            }
        }
    }

    @JvmStatic
    fun formatRecentTimeSlotEpg(
        nowProg: LiveEpgService.Program?,
        nextProg: LiveEpgService.Program?,
        inlineEpg: String?,
        inlineNextEpg: String?,
    ): String {
        if (nowProg != null && nowProg.title.isNotEmpty()) {
            val range = nowProg.timeRangeLabel()
            return if (range.isEmpty()) nowProg.title else "$range ${nowProg.title}"
        }
        if (nextProg != null && nextProg.title.isNotEmpty()) {
            val range = nextProg.timeRangeLabel()
            return if (range.isEmpty()) "即将 ${nextProg.title}" else "即将 $range ${nextProg.title}"
        }
        if (inlineEpg != null && inlineEpg.trim().isNotEmpty()) {
            return inlineEpg.trim()
        }
        if (inlineNextEpg != null && inlineNextEpg.trim().isNotEmpty()) {
            return "即将 ${inlineNextEpg.trim()}"
        }
        return ""
    }

    @JvmStatic
    fun defaultGroupChannels(
        a: MainActivity,
        rawCatalog: LiveCatalog.Catalog?,
        groupName: String?,
        playableOnly: Boolean,
    ): List<LiveCatalog.Channel>? {
        if (rawCatalog == null || groupName == null || groupName.trim().isEmpty()) {
            return null
        }
        val defaults =
            LivePreferences.buildDisplayGroups(
                rawCatalog,
                LivePreferences.loadFavorites(a),
                LivePreferences.loadBlockedGroups(a),
                "",
                emptyMap(),
            )
        for (g in defaults) {
            if (g != null && groupName == g.name) {
                if (!playableOnly) {
                    return g.channels
                }
                val filtered = ArrayList<LiveCatalog.Channel>()
                for (ch in g.channels) {
                    if (ch != null && ch.streams != null && ch.streams.isNotEmpty()) {
                        filtered.add(ch)
                    }
                }
                return filtered
            }
        }
        return null
    }
}
