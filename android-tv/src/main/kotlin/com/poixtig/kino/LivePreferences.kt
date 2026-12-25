/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.core.KinoAppHost

/**
 * Pure-Kotlin user preferences for Live TV (favorite channels, hidden/blocked groups, custom
 * channel ordering, channel filtering, and virtual group synthesis). Stored in dedicated
 * SharedPreferences ([ORDER_PREF_FILE]) for ordering so [Prefs.KEYS] stays invariant.
 */
internal object LivePreferences {
    const val FAVORITES_GROUP_NAME = "★ 收藏频道"
    const val SEARCH_GROUP_NAME = "搜索结果"
    const val ORDER_PREF_FILE = "live_channel_order"
    const val KEY_GROUP_ORDERS_JSON = "group_orders_v1"

    const val ORDER_UP = "up"
    const val ORDER_DOWN = "down"
    const val ORDER_TOP = "top"
    const val ORDER_BOTTOM = "bottom"
    const val ORDER_RESET = "reset"

    @JvmStatic
    fun stripChannelSpecTags(rawName: String?): String =
        KinoLivePreferencesCodecSupport.stripChannelSpecTags(rawName)

    @JvmStatic
    fun extractChannelSpecTags(rawName: String?): List<String> =
        KinoLivePreferencesCodecSupport.extractChannelSpecTags(rawName)

    @JvmStatic
    fun channelFavoriteKey(channel: LiveCatalog.Channel?): String =
        LiveSession.channelFavoriteKey(channel)

    @JvmStatic
    fun channelFavoriteKey(channelName: String?): String =
        LiveSession.channelFavoriteKey(channelName)

    @JvmStatic
    fun channelOrderBaseKey(channel: LiveCatalog.Channel?): String =
        LiveSession.channelOrderBaseKey(channel)

    @JvmStatic
    fun assignGroupChannelKeys(channels: List<LiveCatalog.Channel>?): List<String> =
        LiveSession.assignGroupChannelKeys(channels)

    @JvmStatic
    fun channelOrderKeyAt(channels: List<LiveCatalog.Channel>?, index: Int): String {
        if (channels == null || index < 0 || index >= channels.size) return ""
        val keys = assignGroupChannelKeys(channels)
        return if (index < keys.size) keys[index] else ""
    }

    @JvmStatic
    fun readGroupOrders(rawJson: String?): Map<String, List<String>> =
        KinoLivePreferencesCodecSupport.readGroupOrders(rawJson)

    @JvmStatic
    fun serializeGroupOrders(orders: Map<String, List<String>>?): String =
        KinoLivePreferencesCodecSupport.serializeGroupOrders(orders)

    @JvmStatic
    fun loadGroupOrders(ctx: Context?): Map<String, List<String>> {
        if (ctx == null) return emptyMap()
        return try {
            val sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE)
            readGroupOrders(sp.getString(KEY_GROUP_ORDERS_JSON, "{}"))
        } catch (_: Exception) {
            emptyMap()
        }
    }

    @JvmStatic
    fun saveGroupOrders(ctx: Context?, orders: Map<String, List<String>>?) {
        if (ctx == null) return
        try {
            val sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE)
            if (orders.isNullOrEmpty()) {
                sp.edit().remove(KEY_GROUP_ORDERS_JSON).apply()
            } else {
                sp.edit().putString(KEY_GROUP_ORDERS_JSON, serializeGroupOrders(orders)).apply()
            }
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun applyGroupChannelOrder(
        channels: List<LiveCatalog.Channel>?,
        customOrder: List<String>?,
    ): List<LiveCatalog.Channel> = LiveSession.applyGroupChannelOrder(channels, customOrder)

    @JvmStatic
    fun reorderChannelInGroup(
        currentOrders: Map<String, List<String>>?,
        groupName: String?,
        displayedChannels: List<LiveCatalog.Channel>?,
        index: Int,
        op: String?,
    ): Map<String, List<String>> =
        KinoLivePreferencesCodecSupport.reorderChannelInGroup(
            currentOrders,
            groupName,
            displayedChannels,
            index,
            op,
        )

    @JvmStatic
    fun reorderChannel(
        ctx: Context?,
        groupName: String?,
        displayedChannels: List<LiveCatalog.Channel>?,
        index: Int,
        op: String?,
    ): Int {
        val current = loadGroupOrders(ctx)
        val updated = reorderChannelInGroup(current, groupName, displayedChannels, index, op)
        saveGroupOrders(ctx, updated)
        if (displayedChannels.isNullOrEmpty()) return 0
        val last = displayedChannels.size - 1
        return when (op) {
            ORDER_UP -> maxOf(0, index - 1)
            ORDER_DOWN -> minOf(last, index + 1)
            ORDER_TOP -> 0
            ORDER_BOTTOM -> last
            else -> index.coerceIn(0, last)
        }
    }

    @JvmStatic
    fun setGroupCustomOrderKeys(
        ctx: Context?,
        groupName: String?,
        orderedKeys: List<String>?,
    ): Boolean {
        val gKey = groupName?.trim().orEmpty()
        if (ctx == null || gKey.isEmpty() || gKey == SEARCH_GROUP_NAME) return false
        val current = LinkedHashMap<String, List<String>>(loadGroupOrders(ctx))
        val clean = KinoLivePreferencesCodecSupport.cleanDistinctKeys(orderedKeys)
        if (clean.isEmpty()) current.remove(gKey) else current[gKey] = clean
        saveGroupOrders(ctx, current)
        return true
    }

    @JvmStatic
    fun readStringSet(rawJson: String?): Set<String> =
        KinoLivePreferencesCodecSupport.readStringSet(rawJson)

    @JvmStatic
    fun serializeStringSet(items: Set<String>?): String =
        KinoLivePreferencesCodecSupport.serializeStringSet(items)

    @JvmStatic
    fun isFavorite(favorites: Set<String>?, channel: LiveCatalog.Channel?): Boolean {
        if (favorites.isNullOrEmpty() || channel == null) return false
        val key = channelFavoriteKey(channel)
        return key.isNotEmpty() && favorites.contains(key)
    }

    @JvmStatic
    fun toggleFavorite(current: Set<String>?, channelName: String?): Set<String> =
        KinoLivePreferencesCodecSupport.toggleFavorite(current, channelName)

    @JvmStatic
    fun toggleBlockedGroup(current: Set<String>?, groupName: String?): Set<String> =
        KinoLivePreferencesCodecSupport.toggleBlockedGroup(current, groupName)

    @JvmStatic
    fun loadFavorites(a: KinoAppHost?): Set<String> {
        val prefs = a?.hostPrefs ?: return emptySet()
        return readStringSet(prefs.getString(Prefs.LIVE_FAVORITE_CHANNELS, "[]"))
    }

    @JvmStatic
    fun toggleFavorite(a: KinoAppHost?, channel: LiveCatalog.Channel?): Boolean {
        val prefs = a?.hostPrefs ?: return false
        if (channel == null) return false
        val cur = loadFavorites(a)
        val next = toggleFavorite(cur, channel.name)
        prefs.edit().putString(Prefs.LIVE_FAVORITE_CHANNELS, serializeStringSet(next)).apply()
        return isFavorite(next, channel)
    }

    @JvmStatic
    fun loadBlockedGroups(a: KinoAppHost?): Set<String> {
        val prefs = a?.hostPrefs ?: return emptySet()
        return readStringSet(prefs.getString(Prefs.LIVE_BLOCKED_GROUPS, "[]"))
    }

    @JvmStatic
    fun toggleBlockedGroup(a: KinoAppHost?, groupName: String?): Boolean {
        val prefs = a?.hostPrefs ?: return false
        if (groupName == null) return false
        val cur = loadBlockedGroups(a)
        val next = toggleBlockedGroup(cur, groupName)
        prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, serializeStringSet(next)).apply()
        return next.contains(groupName.trim())
    }

    @JvmStatic
    fun clearBlockedGroups(a: KinoAppHost?) {
        val prefs = a?.hostPrefs ?: return
        prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, "[]").apply()
    }

    /**
     * Applies blocked-group filtering, search filtering, custom per-group ordering, and
     * favorite-group synthesis (preserving user insertion/custom order) without mutating the
     * original cached [LiveCatalog.Catalog].
     */
    @JvmStatic
    fun buildDisplayGroups(
        raw: LiveCatalog.Catalog?,
        favorites: Set<String>?,
        blockedGroups: Set<String>?,
        searchQuery: String?,
    ): List<LiveCatalog.Group> = buildDisplayGroups(raw, favorites, blockedGroups, searchQuery, null)

    @JvmStatic
    fun buildDisplayGroups(
        raw: LiveCatalog.Catalog?,
        favorites: Set<String>?,
        blockedGroups: Set<String>?,
        searchQuery: String?,
        groupOrders: Map<String, List<String>>?,
    ): List<LiveCatalog.Group> =
        LiveSession.buildDisplayGroups(raw, favorites, blockedGroups, searchQuery, groupOrders)

    @JvmStatic
    fun openSession(
        a: KinoAppHost?,
        source: LiveCatalog.Source?,
        catalog: LiveCatalog.Catalog?,
    ): LiveSession =
        LiveSession(source, catalog, loadFavorites(a?.asActivity()), loadBlockedGroups(a?.asActivity()), loadGroupOrders(a?.asActivity()))

    @JvmStatic
    fun openSessionForChannel(
        a: KinoAppHost?,
        source: LiveCatalog.Source?,
        catalog: LiveCatalog.Catalog?,
        channel: LiveCatalog.Channel?,
    ): LiveSession =
        LiveSession.forChannel(
            source,
            catalog,
            channel,
            loadFavorites(a?.asActivity()),
            loadBlockedGroups(a?.asActivity()),
            loadGroupOrders(a?.asActivity()),
        )

    @JvmStatic
    fun refreshSession(a: KinoAppHost?, session: LiveSession?) {
        if (a == null || session == null) return
        session.refresh(loadFavorites(a.asActivity()), loadBlockedGroups(a.asActivity()), loadGroupOrders(a.asActivity()))
    }

    /** Resolves preferred initial live source index honoring the user's last selected source. */
    @JvmStatic
    fun resolveInitialSourceIndex(sources: List<LiveCatalog.Source>?, lastSourceUrl: String?): Int =
        KinoLivePreferencesCodecSupport.resolveInitialSourceIndex(sources, lastSourceUrl)

    /** Computes EPG current programme progress in [0f, 1f], or -1f when unavailable. */
    @JvmStatic
    fun computeEpgProgress(startMs: Long, stopMs: Long, nowMs: Long): Float =
        KinoLivePreferencesCodecSupport.computeEpgProgress(startMs, stopMs, nowMs)

    /** Extracts crisp 2–4 char channel badge monogram when a channel has no tvg-logo. */
    @JvmStatic
    fun channelMonogram(channelName: String?): String =
        KinoLivePreferencesCodecSupport.channelMonogram(channelName)
}
