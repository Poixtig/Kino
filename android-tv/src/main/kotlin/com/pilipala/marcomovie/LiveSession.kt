// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.IdentityHashMap
import java.util.Locale

/**
 * Pure-Kotlin stable catalogue order for cross-group channel stepping and numeric tuning, aligned
 * 1:1 with favorite ordering, custom per-group ordering, and blocked-group filters.
 */
internal class LiveSession @JvmOverloads constructor(
    @JvmField val source: LiveCatalog.Source?,
    @JvmField val catalog: LiveCatalog.Catalog?,
    favorites: Set<String>? = null,
    blockedGroups: Set<String>? = null,
    groupOrders: Map<String, List<String>>? = null,
) {
    @JvmField val groups: MutableList<LiveCatalog.Group> = ArrayList()
    @JvmField val channels: MutableList<LiveCatalog.Channel> = ArrayList()
    @JvmField @Volatile var epgGuide: LiveEpgService.Guide? = null
    @JvmField var index: Int = -1
    private var pendingStep: LiveCatalog.Channel? = null
    @JvmField var digits: String = ""

    init {
        rebuild(favorites, blockedGroups, groupOrders)
    }

    fun rebuild(
        favorites: Set<String>?,
        blockedGroups: Set<String>?,
        groupOrders: Map<String, List<String>>?,
    ) {
        groups.clear()
        channels.clear()
        val cat = catalog
        if (cat == null || cat.groups == null) return
        val display = buildDisplayGroups(cat, favorites, blockedGroups, "", groupOrders)
        val seen = IdentityHashMap<LiveCatalog.Channel, Boolean>()
        for (g in display) {
            if (g == null || g.channels == null) continue
            val playable = LiveCatalog.Group()
            playable.name = g.name
            for (ch in g.channels) {
                if (ch != null && ch.streams != null && ch.streams.isNotEmpty()) {
                    playable.channels.add(ch)
                    if (seen.put(ch, true) == null) {
                        channels.add(ch)
                    }
                }
            }
            if (playable.channels.isNotEmpty()) {
                groups.add(playable)
            }
        }
    }

    fun refresh(
        favorites: Set<String>?,
        blockedGroups: Set<String>?,
        groupOrders: Map<String, List<String>>?,
    ) {
        val current = if (index >= 0 && index < channels.size) channels[index] else null
        rebuild(favorites, blockedGroups, groupOrders)
        if (current != null) {
            val exact = channels.indexOf(current)
            if (exact >= 0) {
                index = exact
                return
            }
            val curKey = channelFavoriteKey(current)
            if (curKey.isNotEmpty()) {
                for (i in channels.indices) {
                    if (curKey == channelFavoriteKey(channels[i])) {
                        index = i
                        return
                    }
                }
            }
        }
        index = if (channels.isEmpty()) -1 else index.coerceIn(0, channels.size - 1)
    }

    fun step(direction: Int): Int = stepFrom(index, direction)

    fun queueStep(direction: Int): Boolean {
        val pending = pendingStep
        val pendingIndex = if (pending == null) -1 else channels.indexOf(pending)
        val next = stepFrom(if (pendingIndex < 0) index else pendingIndex, direction)
        pendingStep = if (next < 0) null else channels[next]
        return pendingStep != null
    }

    fun takeQueuedStep(): Int {
        val pending = pendingStep
        val target = if (pending == null) -1 else channels.indexOf(pending)
        pendingStep = null
        return target
    }

    private fun stepFrom(current: Int, direction: Int): Int {
        if (channels.isEmpty()) return -1
        if (current < 0) return if (direction < 0) channels.size - 1 else 0
        val n = channels.size
        return ((current + direction) % n + n) % n
    }

    fun digit(digit: Int): Boolean {
        if (digit < 0 || digit > 9) return false
        val max = maxOf(1, channels.size).toString().length
        if (digits.length >= max) digits = ""
        digits += digit
        return true
    }

    fun selectedNumber(): Int {
        val n = digits.toIntOrNull() ?: return -1
        return if (n > 0 && n <= channels.size) n - 1 else -1
    }

    fun clear() {
        digits = ""
    }

    companion object {
        const val FAVORITES_GROUP_NAME: String = "★ 收藏频道"
        const val SEARCH_GROUP_NAME: String = "搜索结果"

        @JvmStatic
        @JvmOverloads
        fun forChannel(
            source: LiveCatalog.Source?,
            catalog: LiveCatalog.Catalog?,
            channel: LiveCatalog.Channel?,
            favorites: Set<String>? = null,
            blockedGroups: Set<String>? = null,
            groupOrders: Map<String, List<String>>? = null,
        ): LiveSession {
            if (source == null || catalog == null || channel == null) {
                throw IllegalArgumentException("直播目录已失效")
            }
            val session = LiveSession(source, catalog, favorites, blockedGroups, groupOrders)
            session.index = session.channels.indexOf(channel)
            if (session.index < 0) throw IllegalArgumentException("频道不在当前直播目录中")
            return session
        }

        @JvmStatic
        fun channelFavoriteKey(channel: LiveCatalog.Channel?): String {
            if (channel == null) return ""
            return channelFavoriteKey(channel.name)
        }

        @JvmStatic
        fun channelFavoriteKey(channelName: String?): String {
            if (channelName == null) return ""
            val canon = LiveQualityPolicy.canonicalChannelName(channelName)
            val clean = if (canon == null || canon.trim().isEmpty()) channelName.trim() else canon.trim()
            return clean.lowercase(Locale.ROOT)
        }

        @JvmStatic
        fun channelOrderBaseKey(channel: LiveCatalog.Channel?): String {
            if (channel == null) return ""
            val raw = channel.name?.trim()?.lowercase(Locale.ROOT) ?: ""
            return if (raw.isEmpty()) channelFavoriteKey(channel) else raw
        }

        @JvmStatic
        fun assignGroupChannelKeys(channels: List<LiveCatalog.Channel>?): List<String> {
            if (channels.isNullOrEmpty()) return emptyList()
            val counts = HashMap<String, Int>(channels.size)
            for (ch in channels) {
                val base = channelOrderBaseKey(ch)
                counts[base] = (counts[base] ?: 0) + 1
            }
            val keys = ArrayList<String>(channels.size)
            val used = LinkedHashSet<String>(channels.size)
            for (ch in channels) {
                val base = channelOrderBaseKey(ch)
                val count = counts[base] ?: 0
                var candidate = base
                if (count > 1) {
                    var disambig = ""
                    if (ch != null && !ch.id.isNullOrBlank()) {
                        disambig = ch.id.trim().lowercase(Locale.ROOT)
                    } else if (ch != null && !ch.streams.isNullOrEmpty()) {
                        val first = ch.streams[0]
                        if (first != null && first.url != null) {
                            disambig = LiveQualityPolicy.metricKey(first.url)
                        }
                    }
                    if (disambig.isNotEmpty()) {
                        candidate = "$base|$disambig"
                    }
                }
                var unique = candidate
                var seq = 1
                while (!used.add(unique)) {
                    unique = "$candidate#${++seq}"
                }
                keys.add(unique)
            }
            return keys
        }

        @JvmStatic
        fun applyGroupChannelOrder(
            channels: List<LiveCatalog.Channel>?,
            customOrder: List<String>?,
        ): List<LiveCatalog.Channel> {
            if (channels.isNullOrEmpty()) return ArrayList()
            if (customOrder.isNullOrEmpty()) return ArrayList(channels)
            val keys = assignGroupChannelKeys(channels)
            val byKey = LinkedHashMap<String, LiveCatalog.Channel>(channels.size)
            for (i in channels.indices) {
                byKey[keys[i]] = channels[i]
            }
            val ordered = ArrayList<LiveCatalog.Channel>(channels.size)
            for (key in customOrder) {
                if (key == null) continue
                val hit = byKey.remove(key)
                if (hit != null) ordered.add(hit)
            }
            ordered.addAll(byKey.values)
            return ordered
        }

        @JvmStatic
        fun buildDisplayGroups(
            raw: LiveCatalog.Catalog?,
            favorites: Set<String>?,
            blockedGroups: Set<String>?,
            searchQuery: String?,
            groupOrders: Map<String, List<String>>?,
        ): List<LiveCatalog.Group> {
            val out = ArrayList<LiveCatalog.Group>()
            if (raw == null || raw.groups.isNullOrEmpty()) return out
            val q = searchQuery?.trim()?.lowercase(Locale.ROOT) ?: ""
            val favSet = favorites ?: emptySet()
            val blockedSet = blockedGroups ?: emptySet()
            val orders = groupOrders ?: emptyMap()

            if (q.isNotEmpty()) {
                val searchGroup = LiveCatalog.Group()
                searchGroup.name = SEARCH_GROUP_NAME
                val seen = LinkedHashSet<String>()
                for (g in raw.groups) {
                    if (g == null || g.channels == null) continue
                    val gName = g.name?.trim() ?: ""
                    if (gName.isNotEmpty() && blockedSet.contains(gName)) continue
                    for (ch in g.channels) {
                        if (ch == null || ch.name == null) continue
                        val epg = ch.options?.get("epg")
                        val matchName = ch.name.lowercase(Locale.ROOT).contains(q)
                        val matchEpg = epg != null && epg.lowercase(Locale.ROOT).contains(q)
                        if (matchName || matchEpg) {
                            val key = "${channelFavoriteKey(ch)}|${ch.name}"
                            if (seen.add(key)) {
                                searchGroup.channels.add(ch)
                            }
                        }
                    }
                }
                out.add(searchGroup)
                return out
            }

            val favByKey = LinkedHashMap<String, LiveCatalog.Channel>()
            val visible = ArrayList<LiveCatalog.Group>(raw.groups.size)

            for (g in raw.groups) {
                if (g == null || g.channels.isNullOrEmpty()) continue
                val gName = g.name?.trim() ?: ""
                if (gName.isNotEmpty() && blockedSet.contains(gName)) continue

                val orderedGroup = LiveCatalog.Group()
                orderedGroup.name = g.name
                orderedGroup.channels.addAll(applyGroupChannelOrder(g.channels, orders[gName]))
                visible.add(orderedGroup)

                if (favSet.isNotEmpty()) {
                    for (ch in orderedGroup.channels) {
                        if (ch == null) continue
                        val key = channelFavoriteKey(ch)
                        if (key.isNotEmpty() && favSet.contains(key)) {
                            val prev = favByKey[key]
                            val prevEmpty = prev == null || prev.streams.isNullOrEmpty()
                            val curPlayable = !ch.streams.isNullOrEmpty()
                            if (prev == null || (prevEmpty && curPlayable)) {
                                favByKey[key] = ch
                            }
                        }
                    }
                }
            }
            if (favSet.isNotEmpty() && favByKey.isNotEmpty()) {
                val favGroup = LiveCatalog.Group()
                favGroup.name = FAVORITES_GROUP_NAME
                for (favKey in favSet) {
                    val hit = favByKey[favKey] ?: favByKey[channelFavoriteKey(favKey)]
                    if (hit != null && !favGroup.channels.contains(hit)) {
                        favGroup.channels.add(hit)
                    }
                }
                if (favGroup.channels.isNotEmpty()) {
                    val orderedFavs =
                        applyGroupChannelOrder(favGroup.channels, orders[FAVORITES_GROUP_NAME])
                    favGroup.channels.clear()
                    favGroup.channels.addAll(orderedFavs)
                    out.add(favGroup)
                }
            }
            out.addAll(visible)
            return out
        }
    }
}
