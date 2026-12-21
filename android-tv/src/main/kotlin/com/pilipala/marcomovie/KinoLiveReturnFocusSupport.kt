// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/**
 * Live-screen return-focus channel matching helpers extracted from [TvV17LiveScreen].
 */
internal object KinoLiveReturnFocusSupport {

    @JvmStatic
    fun findChannelGroupAndOrderKey(
        groups: List<LiveCatalog.Group>?,
        preferredGroup: String,
        channel: LiveCatalog.Channel,
    ): Array<String> {
        var matchedGroup = ""
        var matchedOrderKey = ""
        if (groups != null) {
            if (preferredGroup.isNotEmpty()) {
                for (g in groups) {
                    if (g != null && preferredGroup == g.name) {
                        val idx = g.channels.indexOf(channel)
                        if (idx >= 0) {
                            matchedGroup = g.name ?: "" ?: "" ?: ""
                            matchedOrderKey = LivePreferences.channelOrderKeyAt(g.channels, idx)
                            break
                        }
                    }
                }
            }
            if (matchedGroup.isEmpty()) {
                for (g in groups) {
                    if (g == null || LivePreferences.SEARCH_GROUP_NAME == g.name) continue
                    val idx = g.channels.indexOf(channel)
                    if (idx >= 0) {
                        matchedGroup = g.name ?: ""
                        matchedOrderKey = LivePreferences.channelOrderKeyAt(g.channels, idx)
                        break
                    }
                }
            }
        }
        if (matchedGroup.isEmpty()) matchedGroup = preferredGroup
        return arrayOf(matchedGroup, matchedOrderKey)
    }

    @JvmStatic
    fun resolveReturnFocus(
        displayGroups: List<LiveCatalog.Group>?,
        state: TvV17LiveScreen.ReturnFocusState?,
    ): TvV17LiveScreen.ReturnFocusMatch? {
        if (displayGroups.isNullOrEmpty() || state == null) return null
        if (state.groupName.isNotEmpty()) {
            for (gIdx in displayGroups.indices) {
                val g = displayGroups[gIdx]
                if (g == null || state.groupName != g.name) continue
                val hit = matchChannelInGroup(gIdx, g, state, true)
                if (hit != null) return hit
                break
            }
        }
        for (gIdx in displayGroups.indices) {
            val g = displayGroups[gIdx]
            if (g == null || LivePreferences.SEARCH_GROUP_NAME == g.name) continue
            if (state.groupName.isNotEmpty() && state.groupName == g.name) continue
            val hit = matchChannelInGroup(gIdx, g, state, false)
            if (hit != null) return hit
        }
        return null
    }

    @JvmStatic
    fun matchChannelInGroup(
        gIdx: Int,
        group: LiveCatalog.Group?,
        state: TvV17LiveScreen.ReturnFocusState,
        allowOrderKey: Boolean,
    ): TvV17LiveScreen.ReturnFocusMatch? {
        val channels = group?.channels
        if (channels.isNullOrEmpty()) return null
        val keys = LivePreferences.assignGroupChannelKeys(channels)
        if (allowOrderKey && state.channelOrderKey.isNotEmpty()) {
            for (i in keys.indices) {
                if (state.channelOrderKey == keys[i]) {
                    return TvV17LiveScreen.ReturnFocusMatch(gIdx, group.name, i, keys[i])
                }
            }
        }
        if (state.firstStreamUrl.isNotEmpty()) {
            for (i in channels.indices) {
                val ch = channels[i] ?: continue
                val streams = ch.streams ?: continue
                for (st in streams) {
                    if (st != null && state.firstStreamUrl == st.url) {
                        val key = if (i < keys.size) keys[i] else ""
                        return TvV17LiveScreen.ReturnFocusMatch(gIdx, group.name, i, key)
                    }
                }
            }
        }
        if (state.channelId.isNotEmpty() && state.channelName.isNotEmpty()) {
            for (i in channels.indices) {
                val ch = channels[i]
                if (ch != null && state.channelId == ch.id && state.channelName == ch.name) {
                    val key = if (i < keys.size) keys[i] else ""
                    return TvV17LiveScreen.ReturnFocusMatch(gIdx, group.name, i, key)
                }
            }
        }
        if (state.channelName.isNotEmpty()) {
            for (i in channels.indices) {
                val ch = channels[i]
                if (ch != null && state.channelName == ch.name) {
                    val key = if (i < keys.size) keys[i] else ""
                    return TvV17LiveScreen.ReturnFocusMatch(gIdx, group.name, i, key)
                }
            }
        }
        return null
    }
}
