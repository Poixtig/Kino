// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.live

import com.poixtig.kino.*

import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Live TV preference codecs, channel spec-tag parsing, ordering transforms, EPG progress, and
 * monogram helpers extracted from [LivePreferences].
 */
internal object KinoLivePreferencesCodecSupport {
    private val RX_EMPTY_BRACKETS = Pattern.compile("[\\[【(（]\\s*[\\]】)）]")
    private val RX_TRAIL_SEP = Pattern.compile("\\s*[-_|/·]+\\s*$")
    private val RX_MULTI_WS = Pattern.compile("\\s{2,}")
    private val CHANNEL_SPEC_TAG_PATTERN =
        Pattern.compile(
            "(?i)(?:\\b(?:3840x2160|2560x1440|1920x1080|1280x720|2160p|1080p|1080i|720p|576i|480p|4k|8k|uhd|fhd|hd|hevc|h\\.?265|h\\.?264|hdr10\\+?|hdr|hlg|60fps|50fps|30fps|25fps|50p|60p|25p)\\b|隔行|逐行|超清|高清|蓝光|原画|高码)"
        )

    @JvmStatic
    fun stripChannelSpecTags(rawName: String?): String {
        if (rawName == null) return ""
        var cleaned = CHANNEL_SPEC_TAG_PATTERN.matcher(rawName).replaceAll(" ")
        cleaned = RX_EMPTY_BRACKETS.matcher(cleaned).replaceAll("")
        cleaned = RX_TRAIL_SEP.matcher(cleaned).replaceAll("")
        cleaned = RX_MULTI_WS.matcher(cleaned).replaceAll(" ").trim()
        return cleaned.ifEmpty { rawName.trim() }
    }

    @JvmStatic
    fun extractChannelSpecTags(rawName: String?): MutableList<String> {
        val out = ArrayList<String>()
        if (rawName.isNullOrEmpty()) return out
        val m = CHANNEL_SPEC_TAG_PATTERN.matcher(rawName)
        val seen = LinkedHashSet<String>()
        while (m.find()) {
            val tok = m.group().trim()
            if (tok.isNotEmpty() && seen.add(tok.uppercase(Locale.ROOT))) {
                out.add(tok)
            }
        }
        return out
    }

    @JvmStatic
    fun readGroupOrders(rawJson: String?): MutableMap<String, MutableList<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        if (rawJson.isNullOrBlank()) return out
        try {
            val obj = JSONObject(rawJson)
            val it = obj.keys()
            while (it.hasNext()) {
                val gName = it.next() ?: continue
                val cleanGroup = gName.trim()
                if (cleanGroup.isEmpty() || LivePreferences.SEARCH_GROUP_NAME == cleanGroup) continue
                val arr = obj.optJSONArray(gName)
                if (arr == null || arr.length() == 0) continue
                val keys = ArrayList<String>(arr.length())
                val seen = LinkedHashSet<String>(arr.length())
                for (i in 0 until arr.length()) {
                    val k = arr.optString(i, "").trim()
                    if (k.isNotEmpty() && seen.add(k)) keys.add(k)
                }
                if (keys.isNotEmpty()) out[cleanGroup] = keys
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun serializeGroupOrders(orders: Map<String, List<String>>?): String {
        val obj = JSONObject()
        if (orders != null) {
            for ((rawName, keys) in orders) {
                val gName = rawName?.trim() ?: ""
                if (gName.isEmpty() ||
                    LivePreferences.SEARCH_GROUP_NAME == gName ||
                    keys.isNullOrEmpty()
                ) {
                    continue
                }
                val arr = JSONArray()
                val seen = LinkedHashSet<String>(keys.size)
                for (k in keys) {
                    val clean = k?.trim()
                    if (!clean.isNullOrEmpty() && seen.add(clean)) arr.put(clean)
                }
                if (arr.length() > 0) {
                    try {
                        obj.put(gName, arr)
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return obj.toString()
    }

    @JvmStatic
    fun reorderChannelInGroup(
        currentOrders: Map<String, List<String>>?,
        groupName: String?,
        displayedChannels: List<LiveCatalog.Channel>?,
        index: Int,
        op: String?,
    ): MutableMap<String, MutableList<String>> {
        val next = LinkedHashMap<String, MutableList<String>>()
        if (currentOrders != null) {
            for ((k, v) in currentOrders) {
                if (k != null && v != null) next[k] = ArrayList(v)
            }
        }
        val gKey = groupName?.trim() ?: ""
        if (gKey.isEmpty() || LivePreferences.SEARCH_GROUP_NAME == gKey) return next
        if (LivePreferences.ORDER_RESET == op) {
            next.remove(gKey)
            return next
        }
        if (displayedChannels.isNullOrEmpty() || index < 0 || index >= displayedChannels.size) {
            return next
        }
        val keys = ArrayList(LiveSession.assignGroupChannelKeys(displayedChannels))
        when (op) {
            LivePreferences.ORDER_UP -> if (index > 0) Collections.swap(keys, index, index - 1)
            LivePreferences.ORDER_DOWN ->
                if (index + 1 < keys.size) Collections.swap(keys, index, index + 1)
            LivePreferences.ORDER_TOP ->
                if (index > 0) {
                    val moved = keys.removeAt(index)
                    keys.add(0, moved)
                }
            LivePreferences.ORDER_BOTTOM ->
                if (index + 1 < keys.size) {
                    val moved = keys.removeAt(index)
                    keys.add(moved)
                }
        }
        next[gKey] = keys
        return next
    }

    @JvmStatic
    fun cleanDistinctKeys(orderedKeys: List<String>?): MutableList<String> {
        if (orderedKeys.isNullOrEmpty()) return ArrayList(0)
        val clean = ArrayList<String>(orderedKeys.size)
        val seen = LinkedHashSet<String>(orderedKeys.size)
        for (k in orderedKeys) {
            val t = k?.trim()
            if (!t.isNullOrEmpty() && seen.add(t)) clean.add(t)
        }
        return clean
    }

    @JvmStatic
    fun readStringSet(rawJson: String?): MutableSet<String> {
        val out = LinkedHashSet<String>()
        if (rawJson.isNullOrBlank()) return out
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "").trim()
                if (v.isNotEmpty()) out.add(v)
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun serializeStringSet(items: Set<String>?): String {
        val arr = JSONArray()
        if (items != null) {
            for (item in items) {
                val trimmed = item?.trim()
                if (!trimmed.isNullOrEmpty()) arr.put(trimmed)
            }
        }
        return arr.toString()
    }

    @JvmStatic
    fun toggleFavorite(current: Set<String>?, channelName: String?): MutableSet<String> {
        val next = LinkedHashSet<String>()
        if (current != null) next.addAll(current)
        val key = LiveSession.channelFavoriteKey(channelName)
        if (key.isNotEmpty()) {
            if (!next.remove(key)) next.add(key)
        }
        return next
    }

    @JvmStatic
    fun toggleBlockedGroup(current: Set<String>?, groupName: String?): MutableSet<String> {
        val next = LinkedHashSet<String>()
        if (current != null) next.addAll(current)
        val key = groupName?.trim() ?: ""
        if (key.isNotEmpty() &&
            LivePreferences.FAVORITES_GROUP_NAME != key &&
            LivePreferences.SEARCH_GROUP_NAME != key
        ) {
            if (!next.remove(key)) next.add(key)
        }
        return next
    }

    @JvmStatic
    fun resolveInitialSourceIndex(sources: List<LiveCatalog.Source>?, lastSourceUrl: String?): Int {
        if (sources.isNullOrEmpty()) return 0
        val wanted = lastSourceUrl?.trim()
        if (!wanted.isNullOrEmpty()) {
            for (i in sources.indices) {
                val s = sources[i]
                if (s != null && (wanted == s.selectionKey() || wanted == s.url)) return i
            }
        }
        return 0
    }

    @JvmStatic
    fun computeEpgProgress(startMs: Long, stopMs: Long, nowMs: Long): Float {
        if (startMs <= 0L || stopMs <= startMs || nowMs < startMs) return -1f
        val ratio = (nowMs - startMs).toFloat() / (stopMs - startMs).toFloat()
        return ratio.coerceIn(0f, 1f)
    }

    @JvmStatic
    fun channelMonogram(channelName: String?): String {
        val clean = channelName?.trim() ?: ""
        if (clean.isEmpty()) return "TV"
        val upper = clean.uppercase(Locale.ROOT)
        if (upper.startsWith("CCTV")) {
            val digits = StringBuilder(2)
            var i = 4
            while (i < upper.length && digits.length < 2) {
                val c = upper[i]
                when {
                    c in '0'..'9' -> digits.append(c)
                    c == '+' -> {
                        digits.append('+')
                        break
                    }
                    digits.isNotEmpty() -> break
                }
                i++
            }
            return if (digits.isNotEmpty()) "C$digits" else "CCTV"
        }
        val compact = StringBuilder(2)
        var i = 0
        while (i < clean.length && compact.length < 2) {
            val c = clean[i]
            if (!Character.isWhitespace(c) && c != '-' && c != '_' && c != '[' && c != '【') {
                compact.append(c)
            }
            i++
        }
        return if (compact.isNotEmpty()) compact.toString().uppercase(Locale.ROOT) else "TV"
    }
}
