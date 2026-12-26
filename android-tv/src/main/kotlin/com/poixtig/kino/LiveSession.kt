// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.IdentityHashMap
import java.util.Locale

/**
 * Maintains the deterministic display order and flat playback sequence for live TV channels,
 * keeping cross-group zapping and numeric tuning synchronized with favorites, hidden groups,
 * and per-group custom ordering.
 */
class LiveSession @JvmOverloads constructor(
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
    @JvmField var digits: String = ""

    private var queuedTarget: LiveCatalog.Channel? = null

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
        val rawCatalog = catalog ?: return
        if (rawCatalog.groups == null) return

        val displayed = buildDisplayGroups(rawCatalog, favorites, blockedGroups, "", groupOrders)
        val seenInstances = IdentityHashMap<LiveCatalog.Channel, Unit>()

        for (group in displayed) {
            val sourceChannels = group.channels ?: continue
            val playableGroup = LiveCatalog.Group().apply { name = group.name }
            for (channel in sourceChannels) {
                if (channel == null || channel.streams.isNullOrEmpty()) continue
                playableGroup.channels.add(channel)
                if (seenInstances.put(channel, Unit) == null) {
                    channels.add(channel)
                }
            }
            if (playableGroup.channels.isNotEmpty()) {
                groups.add(playableGroup)
            }
        }
    }

    fun refresh(
        favorites: Set<String>?,
        blockedGroups: Set<String>?,
        groupOrders: Map<String, List<String>>?,
    ) {
        val activeChannel = channels.getOrNull(index)
        rebuild(favorites, blockedGroups, groupOrders)
        if (activeChannel != null) {
            val sameInstanceIdx = channels.indexOf(activeChannel)
            if (sameInstanceIdx >= 0) {
                index = sameInstanceIdx
                return
            }
            val activeKey = channelFavoriteKey(activeChannel)
            if (activeKey.isNotEmpty()) {
                val keyMatchIdx = channels.indexOfFirst { channelFavoriteKey(it) == activeKey }
                if (keyMatchIdx >= 0) {
                    index = keyMatchIdx
                    return
                }
            }
        }
        index = if (channels.isEmpty()) -1 else index.coerceIn(0, channels.lastIndex)
    }

    fun step(direction: Int): Int = resolveStepIndex(index, direction)

    fun queueStep(direction: Int): Boolean {
        val baseIdx = queuedTarget?.let { channels.indexOf(it) }?.takeIf { it >= 0 } ?: index
        val nextIdx = resolveStepIndex(baseIdx, direction)
        queuedTarget = channels.getOrNull(nextIdx)
        return queuedTarget != null
    }

    fun takeQueuedStep(): Int {
        val target = queuedTarget
        queuedTarget = null
        return if (target == null) -1 else channels.indexOf(target)
    }

    fun digit(digit: Int): Boolean {
        if (digit !in 0..9) return false
        val maxDigits = maxOf(1, channels.size).toString().length
        val prefix = if (digits.length >= maxDigits) "" else digits
        digits = prefix + digit
        return true
    }

    fun selectedNumber(): Int {
        val parsed = digits.toIntOrNull() ?: return -1
        return if (parsed in 1..channels.size) parsed - 1 else -1
    }

    fun clear() {
        digits = ""
    }

    private fun resolveStepIndex(origin: Int, delta: Int): Int {
        val total = channels.size
        if (total == 0) return -1
        if (origin < 0) return if (delta < 0) total - 1 else 0
        return ((origin + delta) % total + total) % total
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
            require(source != null && catalog != null && channel != null) { "直播目录已失效" }
            val session = LiveSession(source, catalog, favorites, blockedGroups, groupOrders)
            val resolvedIndex = session.channels.indexOf(channel)
            require(resolvedIndex >= 0) { "频道不在当前直播目录中" }
            session.index = resolvedIndex
            return session
        }

        @JvmStatic
        fun channelFavoriteKey(channel: LiveCatalog.Channel?): String =
            channel?.let { channelFavoriteKey(it.name) } ?: ""

        @JvmStatic
        fun channelFavoriteKey(channelName: String?): String {
            if (channelName == null) return ""
            val canonical = LiveQualityPolicy.canonicalChannelName(channelName)?.trim()
            val resolved = if (canonical.isNullOrEmpty()) channelName.trim() else canonical
            return resolved.lowercase(Locale.ROOT)
        }

        @JvmStatic
        fun channelOrderBaseKey(channel: LiveCatalog.Channel?): String {
            if (channel == null) return ""
            val trimmed = channel.name?.trim()?.lowercase(Locale.ROOT).orEmpty()
            return trimmed.ifEmpty { channelFavoriteKey(channel) }
        }

        @JvmStatic
        fun assignGroupChannelKeys(channels: List<LiveCatalog.Channel>?): List<String> {
            if (channels.isNullOrEmpty()) return emptyList()
            val baseCounts = HashMap<String, Int>(channels.size)
            for (ch in channels) {
                val base = channelOrderBaseKey(ch)
                baseCounts[base] = (baseCounts[base] ?: 0) + 1
            }

            val usedKeys = HashSet<String>(channels.size)
            return channels.map { ch ->
                val base = channelOrderBaseKey(ch)
                val disambiguated =
                    if ((baseCounts[base] ?: 0) > 1) {
                        val suffix = disambiguationSuffix(ch)
                        if (suffix.isNotEmpty()) "$base|$suffix" else base
                    } else {
                        base
                    }
                var uniqueKey = disambiguated
                var sequence = 1
                while (!usedKeys.add(uniqueKey)) {
                    sequence += 1
                    uniqueKey = "$disambiguated#$sequence"
                }
                uniqueKey
            }
        }

        @JvmStatic
        fun applyGroupChannelOrder(
            channels: List<LiveCatalog.Channel>?,
            customOrder: List<String>?,
        ): List<LiveCatalog.Channel> {
            if (channels.isNullOrEmpty()) return ArrayList()
            if (customOrder.isNullOrEmpty()) return ArrayList(channels)

            val keys = assignGroupChannelKeys(channels)
            val remaining = LinkedHashMap<String, LiveCatalog.Channel>(channels.size)
            for (i in channels.indices) {
                remaining[keys[i]] = channels[i]
            }

            val result = ArrayList<LiveCatalog.Channel>(channels.size)
            for (key in customOrder) {
                val matched = remaining.remove(key)
                if (matched != null) result.add(matched)
            }
            result.addAll(remaining.values)
            return result
        }

        @JvmStatic
        fun buildDisplayGroups(
            raw: LiveCatalog.Catalog?,
            favorites: Set<String>?,
            blockedGroups: Set<String>?,
            searchQuery: String?,
            groupOrders: Map<String, List<String>>?,
        ): List<LiveCatalog.Group> {
            val rawGroups = raw?.groups
            if (rawGroups.isNullOrEmpty()) return ArrayList()

            val normalizedQuery = searchQuery?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val favKeys = favorites ?: emptySet()
            val hiddenGroups = blockedGroups ?: emptySet()
            val orders = groupOrders ?: emptyMap()

            if (normalizedQuery.isNotEmpty()) {
                return listOf(buildSearchGroup(rawGroups, hiddenGroups, normalizedQuery))
            }

            val favMatches = LinkedHashMap<String, LiveCatalog.Channel>()
            val visibleGroups = ArrayList<LiveCatalog.Group>(rawGroups.size)

            for (group in rawGroups) {
                if (group == null || group.channels.isNullOrEmpty()) continue
                val trimmedName = group.name?.trim().orEmpty()
                if (trimmedName.isNotEmpty() && trimmedName in hiddenGroups) continue

                val ordered = applyGroupChannelOrder(group.channels, orders[trimmedName])
                val copyGroup = LiveCatalog.Group().apply {
                    name = group.name
                    channels.addAll(ordered)
                }
                visibleGroups.add(copyGroup)

                if (favKeys.isNotEmpty()) {
                    collectFavoriteCandidates(ordered, favKeys, favMatches)
                }
            }

            val output = ArrayList<LiveCatalog.Group>(visibleGroups.size + 1)
            buildFavoritesGroup(favKeys, favMatches, orders[FAVORITES_GROUP_NAME])?.let {
                output.add(it)
            }
            output.addAll(visibleGroups)
            return output
        }

        private fun disambiguationSuffix(channel: LiveCatalog.Channel?): String {
            if (channel == null) return ""
            val id = channel.id?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (id.isNotEmpty()) return id
            val firstUrl = channel.streams?.firstOrNull()?.url ?: return ""
            return LiveQualityPolicy.metricKey(firstUrl)
        }

        private fun buildSearchGroup(
            rawGroups: List<LiveCatalog.Group?>,
            hiddenGroups: Set<String>,
            query: String,
        ): LiveCatalog.Group {
            val searchGroup = LiveCatalog.Group().apply { name = SEARCH_GROUP_NAME }
            val seen = HashSet<String>()
            for (group in rawGroups) {
                val list = group?.channels ?: continue
                val groupName = group.name?.trim().orEmpty()
                if (groupName.isNotEmpty() && groupName in hiddenGroups) continue
                for (ch in list) {
                    val chName = ch?.name ?: continue
                    val epgName = ch.options?.get("epg")
                    val matched =
                        chName.lowercase(Locale.ROOT).contains(query) ||
                            (epgName != null && epgName.lowercase(Locale.ROOT).contains(query))
                    if (matched && seen.add("${channelFavoriteKey(ch)}|$chName")) {
                        searchGroup.channels.add(ch)
                    }
                }
            }
            return searchGroup
        }

        private fun collectFavoriteCandidates(
            orderedChannels: List<LiveCatalog.Channel>,
            favKeys: Set<String>,
            favMatches: MutableMap<String, LiveCatalog.Channel>,
        ) {
            for (ch in orderedChannels) {
                val key = channelFavoriteKey(ch)
                if (key.isEmpty() || key !in favKeys) continue
                val existing = favMatches[key]
                val existingUnplayable = existing == null || existing.streams.isNullOrEmpty()
                val currentPlayable = !ch.streams.isNullOrEmpty()
                if (existing == null || (existingUnplayable && currentPlayable)) {
                    favMatches[key] = ch
                }
            }
        }

        private fun buildFavoritesGroup(
            favKeys: Set<String>,
            favMatches: Map<String, LiveCatalog.Channel>,
            customFavOrder: List<String>?,
        ): LiveCatalog.Group? {
            if (favKeys.isEmpty() || favMatches.isEmpty()) return null
            val picked = ArrayList<LiveCatalog.Channel>()
            for (favKey in favKeys) {
                val matched = favMatches[favKey] ?: favMatches[channelFavoriteKey(favKey)]
                if (matched != null && matched !in picked) {
                    picked.add(matched)
                }
            }
            if (picked.isEmpty()) return null
            val orderedFavs = applyGroupChannelOrder(picked, customFavOrder)
            return LiveCatalog.Group().apply {
                name = FAVORITES_GROUP_NAME
                channels.addAll(orderedFavs)
            }
        }
    }
}
