// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Collections
import java.util.Comparator
import java.util.HashMap
import java.util.HashSet
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Cross-platform media specification badge parser and pure-data track fusion engine.
 *
 * Implements `shared/ui-spec/badge-rules.json` (schemaVersion 1) using only Java/JSON APIs
 * compatible with Android API 14+ and standard JVM unit checks. All emitted badges are plain-text
 * typography labels with zero trademarked graphic assets.
 */
class MediaBadges private constructor(rules: List<Rule>, comboRules: List<ComboRule>) {
    class Badge(
        @JvmField val id: String,
        @JvmField val group: String,
        @JvmField val label: String,
        @JvmField val priority: Int,
        @JvmField val style: String,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Badge) return false
            return priority == other.priority &&
                id == other.id &&
                group == other.group &&
                label == other.label &&
                style == other.style
        }

        override fun hashCode(): Int {
            var h = id.hashCode()
            h = 31 * h + label.hashCode()
            h = 31 * h + priority
            return h
        }

        override fun toString(): String = "$label($id)"
    }

    /**
     * Pure-data live track descriptor for player HUD fusion (M2 / Wave 2).
     *
     * All fields are optional; zero/null/empty values are ignored.
     */
    class TrackSpec(
        @JvmField val videoWidth: Int,
        @JvmField val videoHeight: Int,
        @JvmField val videoCodec: String?,
        @JvmField val dynamicRange: String?,
        @JvmField val audioCodec: String?,
        @JvmField val audioChannels: Int,
        @JvmField val audioChannelLayout: String?,
        @JvmField val atmos: Boolean,
    ) {
        fun toSyntheticTokens(): String {
            val sb = StringBuilder()
            when {
                videoWidth >= 7000 || videoHeight >= 4000 -> appendToken(sb, "4320p")
                videoWidth >= 3600 || videoHeight >= 2000 -> appendToken(sb, "2160p")
                videoWidth >= 2400 || videoHeight >= 1350 -> appendToken(sb, "1440p")
                videoWidth >= 1800 || videoHeight >= 1000 -> appendToken(sb, "1080p")
                videoWidth >= 1200 || videoHeight >= 700 -> appendToken(sb, "720p")
                videoWidth > 0 || videoHeight > 0 -> appendToken(sb, "480p")
            }
            appendToken(sb, dynamicRange)
            appendToken(sb, videoCodec)
            appendToken(sb, audioCodec)
            if (atmos) {
                appendToken(sb, "Atmos")
            }
            if (!audioChannelLayout.isNullOrEmpty()) {
                appendToken(sb, audioChannelLayout)
            } else if (audioChannels >= 8) {
                appendToken(sb, "7.1")
            } else if (audioChannels >= 6) {
                appendToken(sb, "5.1")
            } else if (audioChannels == 2) {
                appendToken(sb, "2.0")
            }
            return sb.toString()
        }

        private fun appendToken(sb: StringBuilder, token: String?) {
            if (token.isNullOrEmpty()) return
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(token)
        }
    }

    private class Rule(
        val id: String,
        val group: String,
        val label: String,
        regex: String,
        val priority: Int,
        val style: String,
        registerStandard: Boolean,
    ) {
        val pattern: Pattern = Pattern.compile(regex, Pattern.CASE_INSENSITIVE)
        val anyRequiredTokens: Array<String>? =
            if (registerStandard) {
                registerStandardPattern(id, regex)
            } else {
                requiredTokensForStandardRule(id, regex)
            }
        val badge = Badge(id, group, label, priority, style)

        fun couldMatch(lower: String): Boolean {
            val tokens = anyRequiredTokens ?: return true
            for (i in tokens.indices) {
                if (lower.indexOf(tokens[i]) >= 0) return true
            }
            return false
        }
    }

    private class ComboRule(
        val id: String,
        val group: String,
        val label: String,
        val requires: Array<String>,
        val consumes: Array<String>,
        val priority: Int,
        val style: String,
    ) {
        val badge = Badge(id, group, label, priority, style)
    }

    private val rules: List<Rule> = Collections.unmodifiableList(ArrayList(rules))
    private val ruleById: Map<String, Rule>
    private val comboRules: List<ComboRule>
    private val cache: LinkedHashMap<String, List<Badge>>

    init {
        val byId = HashMap<String, Rule>(rules.size * 2)
        for (i in rules.indices) {
            val r = rules[i]
            byId[r.id] = r
        }
        ruleById = Collections.unmodifiableMap(byId)
        val sortedCombos = ArrayList(comboRules)
        sortedCombos.sortWith(COMBO_ORDER)
        this.comboRules = Collections.unmodifiableList(sortedCombos)
        cache =
            object : LinkedHashMap<String, List<Badge>>(LRU_CACHE_CAPACITY, 0.75f, true) {
                override fun removeEldestEntry(
                    eldest: MutableMap.MutableEntry<String, List<Badge>>?,
                ): Boolean {
                    return size > LRU_CACHE_CAPACITY
                }
            }
    }

    fun extract(input: String?): List<Badge> {
        if (input.isNullOrEmpty()) return emptyList()
        val norm = normalize(input)
        if (norm.isEmpty()) return emptyList()
        synchronized(cache) {
            cache[norm]?.let { return it }
        }
        val matched = matchBaseRules(norm)
        val result = finalizeBadges(matched)
        synchronized(cache) {
            cache[norm] = result
        }
        return result
    }

    fun extractFromSources(vararg inputs: String?): List<Badge> {
        if (inputs.isEmpty()) return emptyList()
        val joined = StringBuilder()
        for (s in inputs) {
            if (!s.isNullOrEmpty()) {
                if (joined.isNotEmpty()) joined.append(' ')
                joined.append(s)
            }
        }
        return extract(joined.toString())
    }

    /**
     * Pure-data fusion API combining filename/line/URL sources with live player track metadata.
     *
     * When `track` provides authoritative resolution or audio channel layout, those groups override
     * filename guesses while preserving compatible tags (e.g. REMUX, platform, DV) and applying
     * comboRules across the merged set.
     */
    fun fuse(sources: Array<out String?>?, track: TrackSpec?): List<Badge> {
        val srcJoined = StringBuilder()
        if (sources != null) {
            for (s in sources) {
                if (!s.isNullOrEmpty()) {
                    if (srcJoined.isNotEmpty()) srcJoined.append(' ')
                    srcJoined.append(s)
                }
            }
        }
        val normSrc = normalize(srcJoined.toString())
        var matched: MutableSet<String> =
            if (normSrc.isEmpty()) HashSet() else matchBaseRules(normSrc)
        if (track != null) {
            val normTrack = normalize(track.toSyntheticTokens())
            if (normTrack.isNotEmpty()) {
                val trackMatched = matchBaseRules(normTrack)
                if (trackMatched.isNotEmpty()) {
                    val hasTrackRes = hasGroup(trackMatched, "resolution")
                    val hasTrackCh = hasGroup(trackMatched, "audio_channels")
                    val hasTrackVid = hasGroup(trackMatched, "video_codec")
                    val hasTrackConcreteAud = hasConcreteAudioCodec(trackMatched)
                    val trackAllowsAtmos =
                        trackMatched.contains("aud_atmos") ||
                            trackMatched.contains("aud_truehd") ||
                            trackMatched.contains("aud_ddp")
                    val hasTrackNonDvDr = hasNonDvDynamicRange(trackMatched)
                    if (hasTrackRes ||
                        hasTrackCh ||
                        hasTrackVid ||
                        hasTrackConcreteAud ||
                        hasTrackNonDvDr
                    ) {
                        val filtered = HashSet<String>()
                        for (id in matched) {
                            val r = ruleById[id] ?: continue
                            if (hasTrackRes && r.group == "resolution") continue
                            if (hasTrackCh && r.group == "audio_channels") continue
                            if (hasTrackVid && r.group == "video_codec") continue
                            if (hasTrackConcreteAud && r.group == "audio_codec") {
                                if (!(id == "aud_atmos" && trackAllowsAtmos)) continue
                            }
                            if (hasTrackNonDvDr && r.group == "dynamic_range" && id != "dr_dv") {
                                continue
                            }
                            filtered.add(id)
                        }
                        matched = filtered
                    }
                    matched.addAll(trackMatched)
                    reconcileDynamicRangeHierarchy(matched)
                }
            }
        }
        return finalizeBadges(matched)
    }

    private fun hasConcreteAudioCodec(ids: Set<String>): Boolean {
        for (id in ids) {
            if (id == "aud_atmos") continue
            val r = ruleById[id]
            if (r != null && r.group == "audio_codec") return true
        }
        return false
    }

    private fun hasNonDvDynamicRange(ids: Set<String>): Boolean {
        for (id in ids) {
            if (id == "dr_dv") continue
            val r = ruleById[id]
            if (r != null && r.group == "dynamic_range") return true
        }
        return false
    }

    private fun hasGroup(ids: Set<String>, group: String): Boolean {
        for (id in ids) {
            val r = ruleById[id]
            if (r != null && r.group == group) return true
        }
        return false
    }

    private fun matchBaseRules(norm: String): MutableSet<String> {
        val lower = norm.lowercase(Locale.ROOT)
        val matched = HashSet<String>()
        for (i in rules.indices) {
            val r = rules[i]
            if (r.couldMatch(lower) && r.pattern.matcher(norm).find()) {
                matched.add(r.id)
            }
        }
        return matched
    }

    private fun finalizeBadges(matched: MutableSet<String>): List<Badge> {
        if (matched.isEmpty()) return emptyList()
        val out = ArrayList<Badge>(matched.size)
        for (i in comboRules.indices) {
            val combo = comboRules[i]
            var allPresent = true
            for (j in combo.requires.indices) {
                if (!matched.contains(combo.requires[j])) {
                    allPresent = false
                    break
                }
            }
            if (allPresent) {
                for (j in combo.consumes.indices) {
                    matched.remove(combo.consumes[j])
                }
                out.add(combo.badge)
            }
        }
        for (id in matched) {
            ruleById[id]?.let { out.add(it.badge) }
        }
        out.sortWith(BADGE_ORDER)
        return Collections.unmodifiableList(out)
    }

    fun cacheSize(): Int = synchronized(cache) { cache.size }

    fun clearCache() {
        synchronized(cache) { cache.clear() }
    }

    companion object {
        const val MAX_INPUT_CODE_UNITS: Int = 1024
        const val LRU_CACHE_CAPACITY: Int = 256

        private val STANDARD_PATTERNS = HashMap<String, String>()
        private val STANDARD_HINTS: Map<String, Array<String>> = buildStandardHints()

        private val BADGE_ORDER =
            Comparator<Badge> { a, b ->
                if (a.priority != b.priority) {
                    if (a.priority < b.priority) -1 else 1
                } else {
                    a.id.compareTo(b.id)
                }
            }

        private val COMBO_ORDER =
            Comparator<ComboRule> { a, b ->
                if (a.priority != b.priority) {
                    if (a.priority < b.priority) -1 else 1
                } else {
                    a.id.compareTo(b.id)
                }
            }

        @Volatile
        private var defaultEngine: MediaBadges? = null

        private fun registerStandardPattern(id: String, regex: String): Array<String>? {
            synchronized(STANDARD_PATTERNS) {
                STANDARD_PATTERNS[id] = regex
            }
            return STANDARD_HINTS[id]
        }

        private fun requiredTokensForStandardRule(id: String, regex: String): Array<String>? {
            val expected = synchronized(STANDARD_PATTERNS) { STANDARD_PATTERNS[id] }
            if (expected == null || expected != regex) return null
            return STANDARD_HINTS[id]
        }

        private fun buildStandardHints(): Map<String, Array<String>> {
            val m = HashMap<String, Array<String>>(64)
            m["res_8k"] = arrayOf("8k", "4320", "fuhd")
            m["res_4k"] = arrayOf("4k", "2160", "uhd", "3840", "4096", "ultra")
            m["res_2k"] = arrayOf("2k", "1440", "qhd", "2560")
            m["res_1080p"] = arrayOf("1080", "fhd", "1920", "full")
            m["res_720p"] = arrayOf("720", "1280")
            m["res_sd"] = arrayOf("480", "576", "sd", "标清")
            m["dr_dv"] = arrayOf("dv", "dovi", "dolby", "dav1", "杜比")
            m["dr_hdr10plus"] = arrayOf("hdr10")
            m["dr_hdr10"] = arrayOf("hdr", "2084")
            m["dr_hlg"] = arrayOf("hlg", "b67")
            m["dr_hdr"] = arrayOf("hdr", "2020", "臻彩")
            m["src_remux"] = arrayOf("remux")
            m["src_bluray"] = arrayOf("blu", "bd", "brrip", "原盘")
            m["src_webdl"] = arrayOf("web")
            m["src_webrip"] = arrayOf("web")
            m["src_hdtv"] = arrayOf("hdtv", "pdtv", "dsr")
            m["aud_atmos"] = arrayOf("atmos", "joc", "ec+3", "全景声")
            m["aud_dtsx"] = arrayOf("dts")
            m["aud_truehd"] = arrayOf("true", "mlp")
            m["aud_dtshd_ma"] = arrayOf("dts")
            m["aud_dtshd"] = arrayOf("dts")
            m["aud_dts"] = arrayOf("dts")
            m["aud_ddp"] = arrayOf("dd+", "ddp", "ac", "ec", "dolby")
            m["aud_dd"] = arrayOf("dd", "ac", "dolby")
            m["aud_lpcm"] = arrayOf("pcm")
            m["aud_flac"] = arrayOf("flac")
            m["aud_opus"] = arrayOf("opus")
            m["aud_aac"] = arrayOf("aac", "mp4a")
            m["ch_7_1"] = arrayOf("7.1", "8")
            m["ch_5_1"] = arrayOf("5.1", "6")
            m["ch_2_0"] = arrayOf("2.0", "2", "stereo", "立体声", "双声道")
            m["vid_av1"] = arrayOf("av1", "av01", "dav1")
            m["vid_hevc"] = arrayOf("hevc", "265", "hev1", "hvc1")
            m["vid_vp9"] = arrayOf("vp9", "vp09")
            m["vid_avc"] = arrayOf("avc", "264")
            m["plt_nf"] = arrayOf("nf", "netflix", "nflx")
            m["plt_amzn"] = arrayOf("amzn", "amazon", "prime")
            m["plt_atvp"] = arrayOf("atvp", "aptv", "apple")
            m["plt_dsnp"] = arrayOf("dsnp", "dsny", "disney")
            m["plt_max"] = arrayOf("max")
            m["plt_hulu"] = arrayOf("hulu")
            m["plt_pcok"] = arrayOf("pcok", "peacock")
            m["plt_pmtp"] = arrayOf("pmtp", "pamp", "paramount")
            m["plt_bili"] = arrayOf("bili", "global", "b站")
            m["plt_cr"] = arrayOf("cr")
            return m
        }

        @JvmStatic
        fun getDefault(): MediaBadges {
            var engine = defaultEngine
            if (engine == null) {
                synchronized(MediaBadges::class.java) {
                    engine = defaultEngine
                    if (engine == null) {
                        engine = buildBuiltinDefault()
                        defaultEngine = engine
                    }
                }
            }
            return engine!!
        }

        @JvmStatic
        fun installDefault(engine: MediaBadges?) {
            if (engine != null) {
                defaultEngine = engine
            }
        }

        @JvmStatic
        fun loadDefaultFromStream(input: InputStream?): Boolean {
            if (input == null) return false
            return try {
                val out = ByteArrayOutputStream()
                val buf = ByteArray(4096)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
                val json = String(out.toByteArray(), StandardCharsets.UTF_8)
                installDefault(fromJson(json))
                true
            } catch (_: IOException) {
                false
            } catch (_: JSONException) {
                false
            }
        }

        @JvmStatic
        @Throws(JSONException::class)
        fun fromJson(json: String): MediaBadges {
            if (defaultEngine == null) {
                getDefault()
            }
            val root = JSONObject(json)
            val rulesArr = root.getJSONArray("rules")
            val parsedRules = ArrayList<Rule>(rulesArr.length())
            for (i in 0 until rulesArr.length()) {
                val obj = rulesArr.getJSONObject(i)
                parsedRules.add(
                    Rule(
                        obj.getString("id"),
                        obj.getString("group"),
                        obj.getString("label"),
                        obj.getString("pattern"),
                        obj.getInt("priority"),
                        obj.getString("style"),
                        false,
                    ),
                )
            }
            val comboArr = root.optJSONArray("comboRules")
            val parsedCombos = ArrayList<ComboRule>(comboArr?.length() ?: 0)
            if (comboArr != null) {
                for (i in 0 until comboArr.length()) {
                    val obj = comboArr.getJSONObject(i)
                    parsedCombos.add(
                        ComboRule(
                            obj.getString("id"),
                            obj.getString("group"),
                            obj.getString("label"),
                            toStringArray(obj.getJSONArray("requires")),
                            toStringArray(obj.getJSONArray("consumes")),
                            obj.getInt("priority"),
                            obj.getString("style"),
                        ),
                    )
                }
            }
            return MediaBadges(parsedRules, parsedCombos)
        }

        @Throws(JSONException::class)
        private fun toStringArray(arr: JSONArray): Array<String> {
            return Array(arr.length()) { i -> arr.getString(i) }
        }

        /**
         * Normalizes raw input according to `badge-rules.json` evaluationContract.normalization.
         */
        @JvmStatic
        fun normalize(input: String?): String {
            if (input.isNullOrEmpty()) return ""
            val decoded = percentDecodeUtf8PreservePlus(input)
            val len = decoded.length
            val collapsed = StringBuilder(Math.min(len, MAX_INPUT_CODE_UNITS + 16))
            var pendingSpace = false
            for (i in 0 until len) {
                val ch = decoded[i]
                if (isCollapsibleWhitespace(ch)) {
                    if (collapsed.isNotEmpty()) {
                        pendingSpace = true
                    }
                } else {
                    if (pendingSpace) {
                        collapsed.append(' ')
                        pendingSpace = false
                    }
                    collapsed.append(ch)
                }
            }
            var start = 0
            var end = collapsed.length
            while (start < end && collapsed[start] == ' ') start++
            while (end > start && collapsed[end - 1] == ' ') end--
            if (start >= end) return ""
            val maxEnd = start + MAX_INPUT_CODE_UNITS
            if (end > maxEnd) {
                end = maxEnd
                val last = collapsed[end - 1]
                if (last in '\uD800'..'\uDBFF') {
                    end--
                }
                while (end > start && collapsed[end - 1] == ' ') {
                    end--
                }
            }
            return collapsed.substring(start, end)
        }

        private fun isCollapsibleWhitespace(ch: Char): Boolean {
            return ch <= '\u0020' ||
                ch in '\u007F'..'\u00A0' ||
                ch == '\u2028' ||
                ch == '\u2029' ||
                ch == '\u3000' ||
                ch == '\uFEFF'
        }

        @JvmStatic
        fun percentDecodeUtf8PreservePlus(input: String?): String {
            if (input == null) return ""
            val pct = input.indexOf('%')
            if (pct < 0) return input
            val len = input.length
            val out = StringBuilder(len)
            out.append(input, 0, pct)
            val byteBuf = ByteArrayOutputStream(32)
            var decoder: CharsetDecoder? = null
            var i = pct
            while (i < len) {
                val ch = input[i]
                if (ch == '%' && i + 2 < len) {
                    val hi = hexDigit(input[i + 1])
                    val lo = hexDigit(input[i + 2])
                    if (hi >= 0 && lo >= 0) {
                        byteBuf.reset()
                        while (i + 2 < len && input[i] == '%') {
                            val h = hexDigit(input[i + 1])
                            val l = hexDigit(input[i + 2])
                            if (h < 0 || l < 0) break
                            byteBuf.write((h shl 4) or l)
                            i += 3
                        }
                        if (decoder == null) {
                            decoder =
                                StandardCharsets.UTF_8
                                    .newDecoder()
                                    .onMalformedInput(CodingErrorAction.REPLACE)
                                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                        } else {
                            decoder.reset()
                        }
                        try {
                            out.append(decoder.decode(ByteBuffer.wrap(byteBuf.toByteArray())))
                        } catch (_: Exception) {
                            out.append('\uFFFD')
                        }
                        continue
                    }
                }
                out.append(ch)
                i++
            }
            return out.toString()
        }

        private fun hexDigit(c: Char): Int {
            return when (c) {
                in '0'..'9' -> c - '0'
                in 'a'..'f' -> c - 'a' + 10
                in 'A'..'F' -> c - 'A' + 10
                else -> -1
            }
        }

        private fun reconcileDynamicRangeHierarchy(matched: MutableSet<String>) {
            if (matched.contains("dr_hdr10plus")) {
                matched.remove("dr_hdr10")
                matched.remove("dr_hdr")
            } else if (matched.contains("dr_hdr10") || matched.contains("dr_hlg")) {
                matched.remove("dr_hdr")
            }
        }

        @JvmStatic
        fun extractBadges(input: String?): List<Badge> = getDefault().extract(input)

        @JvmStatic
        fun extractBadgesFromSources(vararg inputs: String?): List<Badge> =
            getDefault().extractFromSources(*inputs)

        @JvmStatic
        fun fuseBadges(sources: Array<out String?>?, track: TrackSpec?): List<Badge> =
            getDefault().fuse(sources, track)

        @JvmStatic
        fun formatDotJoined(badges: List<Badge>?, maxBadges: Int): String {
            if (badges.isNullOrEmpty() || maxBadges == 0) return ""
            val limit = if (maxBadges > 0) Math.min(maxBadges, badges.size) else badges.size
            val sb = StringBuilder()
            for (i in 0 until limit) {
                if (i > 0) sb.append(" · ")
                sb.append(badges[i].label)
            }
            return sb.toString()
        }

        private fun stdRule(
            id: String,
            group: String,
            label: String,
            regex: String,
            priority: Int,
            style: String,
        ): Rule = Rule(id, group, label, regex, priority, style, true)

        private fun buildBuiltinDefault(): MediaBadges {
            val r = ArrayList<Rule>(45)
            r.add(
                stdRule(
                    "res_8k",
                    "resolution",
                    "8K",
                    "^(?!(?:^|.*[^a-z0-9])(?:2160[pi]|4k|uhd|ultra[ ._-]?hd|1440[pi]|2k|qhd|wqhd|1080[pi]|fhd|full[ ._-]?hd|720[pi]|hd720|(?:480|576)[pi]|(?:3840|4096|2560|1920|1280)[ ]*[x×][ ]*[0-9]{3,4}[pi]?|(?:720|640)[ ]*[x×][ ]*(?:480|576)[pi]?)(?![a-z0-9]))(?!.*(?:(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|[^a-z0-9])1080[ ]*(?:高码|蓝光|超清)|标清))(?!(?:^|.*[^a-z0-9/])sd(?![a-z0-9/])(?![ ._-]?cards?(?![a-z0-9])))(?:^|.*[^a-z0-9])(?:4320[pi]|8k|fuhd|7680[ ]*[x×][ ]*4320[pi]?)(?![a-z0-9])",
                    100,
                    "uhdGold",
                ),
            )
            r.add(
                stdRule(
                    "res_4k",
                    "resolution",
                    "4K",
                    "^(?!(?:^|.*[^a-z0-9])(?:1080[pi]|fhd|full[ ._-]?hd|720[pi]|hd720|(?:480|576)[pi]|(?:1920|1280)[ ]*[x×][ ]*[0-9]{3,4}[pi]?|(?:720|640)[ ]*[x×][ ]*(?:480|576)[pi]?)(?![a-z0-9]))(?!.*(?:(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|[^a-z0-9])1080[ ]*(?:高码|蓝光|超清)|标清))(?!(?:^|.*[^a-z0-9/])sd(?![a-z0-9/])(?![ ._-]?cards?(?![a-z0-9])))(?:^|.*[^a-z0-9])(?:2160[pi]|4k|uhd|ultra[ ._-]?hd|(?:3840|4096)[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9])",
                    110,
                    "uhdGold",
                ),
            )
            r.add(
                stdRule(
                    "res_2k",
                    "resolution",
                    "2K",
                    "^(?!(?:^|.*[^a-z0-9])(?:2160[pi]|4k|uhd|ultra[ ._-]?hd|1080[pi]|fhd|full[ ._-]?hd|720[pi]|hd720|(?:480|576)[pi]|(?:3840|4096|1920|1280)[ ]*[x×][ ]*[0-9]{3,4}[pi]?|(?:720|640)[ ]*[x×][ ]*(?:480|576)[pi]?)(?![a-z0-9]))(?!.*(?:(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|[^a-z0-9])1080[ ]*(?:高码|蓝光|超清)|标清))(?!(?:^|.*[^a-z0-9/])sd(?![a-z0-9/])(?![ ._-]?cards?(?![a-z0-9])))(?:^|.*[^a-z0-9])(?:1440[pi]|2k|qhd|wqhd|2560[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9])",
                    120,
                    "hdCyan",
                ),
            )
            r.add(
                stdRule(
                    "res_1080p",
                    "resolution",
                    "1080p",
                    "^(?:(?:^|.*[^a-z0-9])(?:1080[pi]|fhd|full[ ._-]?hd|1920[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9])|.*(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|.*[^a-z0-9])1080[ ]*(?:高码|蓝光|超清))",
                    130,
                    "hdCyan",
                ),
            )
            r.add(
                stdRule(
                    "res_720p",
                    "resolution",
                    "720p",
                    "^(?!(?:^|.*[^a-z0-9])(?:1080[pi]|fhd|full[ ._-]?hd|1920[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9]))(?!.*(?:(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|[^a-z0-9])1080[ ]*(?:高码|蓝光|超清)))(?:^|.*[^a-z0-9])(?:720[pi]|hd720|1280[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9])",
                    140,
                    "sdNeutral",
                ),
            )
            r.add(
                stdRule(
                    "res_sd",
                    "resolution",
                    "SD",
                    "^(?!(?:^|.*[^a-z0-9])(?:1080[pi]|fhd|full[ ._-]?hd|1920[ ]*[x×][ ]*[0-9]{3,4}[pi]?|720[pi]|hd720|1280[ ]*[x×][ ]*[0-9]{3,4}[pi]?)(?![a-z0-9]))(?!.*(?:(?:蓝光|超清|高清|极速|高码)[ ]*1080(?![a-z0-9])|(?:^|[^a-z0-9])1080[ ]*(?:高码|蓝光|超清)))(?:(?:^|.*[^a-z0-9])(?:(?:480|576)[pi]|(?:720|640)[ ]*[x×][ ]*(?:480|576)[pi]?)(?![a-z0-9])|.*标清|(?:^|.*[^a-z0-9/])sd(?![a-z0-9/])(?![ ._-]?cards?(?![a-z0-9])))",
                    150,
                    "sdNeutral",
                ),
            )
            r.add(
                stdRule(
                    "dr_dv",
                    "dynamic_range",
                    "DV",
                    "^(?:(?:^|.*[^a-z0-9])(?:dv|dovi|dolby[ ._-]?vision|(?:dvh[e1]|dav1)(?:\\.[0-9]{2}(?:\\.[0-9]{2})?)?)(?![a-z0-9])|.*杜比视界)",
                    210,
                    "visionPurple",
                ),
            )
            r.add(
                stdRule(
                    "dr_hdr10plus",
                    "dynamic_range",
                    "HDR10+",
                    "^(?:^|.*[^a-z0-9])(?:hdr10\\+(?![0-9])|hdr10[ ._-]?plus(?![a-z0-9]))",
                    220,
                    "visionPurple",
                ),
            )
            r.add(
                stdRule(
                    "dr_hdr10",
                    "dynamic_range",
                    "HDR10",
                    "^(?!(?:^|.*[^a-z0-9])(?:hdr10\\+(?![0-9])|hdr10[ ._-]?plus(?![a-z0-9])))(?:^|.*[^a-z0-9])(?:hdr10(?![a-z0-9+])(?![ ._-]?bits?(?![a-z0-9]))|hdr[ ._-]10(?![a-z0-9+])(?![ ._-]?bits?(?![a-z0-9]))|smpte[ ._-]?2084(?![a-z0-9]))",
                    230,
                    "hdrBlue",
                ),
            )
            r.add(
                stdRule(
                    "dr_hlg",
                    "dynamic_range",
                    "HLG",
                    "^(?:^|.*[^a-z0-9])(?:hlg|arib[ ._-]?std[ ._-]?b67)(?![a-z0-9])",
                    240,
                    "hdrBlue",
                ),
            )
            r.add(
                stdRule(
                    "dr_hdr",
                    "dynamic_range",
                    "HDR",
                    "^(?!(?:^|.*[^a-z0-9])(?:hdr10\\+(?![0-9])|hdr10[ ._-]?plus(?![a-z0-9])|hdr10(?![a-z0-9+])(?![ ._-]?bits?(?![a-z0-9]))|hdr[ ._-]10(?![a-z0-9+])(?![ ._-]?bits?(?![a-z0-9]))|smpte[ ._-]?2084(?![a-z0-9])|hlg(?![a-z0-9])|arib[ ._-]?std[ ._-]?b67(?![a-z0-9])|(?:non|no)[ ._-]?hdr(?![a-z0-9])))(?:(?:^|.*[^a-z0-9])(?:hdr(?:[ ._-]?vivid)?(?![a-z0-9])|hdr10[ ._-]?bits?(?![a-z0-9]))|(?=(?:^|.*[^a-z0-9])bt\\.?2020(?![a-z0-9]))(?=(?:^|.*[^a-z0-9])pq(?![a-z0-9])).*|.*臻彩)",
                    250,
                    "hdrBlue",
                ),
            )
            r.add(
                stdRule(
                    "src_remux",
                    "source_quality",
                    "REMUX",
                    "^(?:^|.*[^a-z0-9])(?:(?:bd|uhd)[ ._-]?)?remux(?![a-z0-9])",
                    310,
                    "discEmerald",
                ),
            )
            r.add(
                stdRule(
                    "src_bluray",
                    "source_quality",
                    "BluRay",
                    "^(?!(?:^|.*[^a-z0-9])(?:(?:bd|uhd)[ ._-]?)?remux(?![a-z0-9]))(?:(?:^|.*[^a-z0-9])(?:(?:blu[ ._-]?ray|bdrip|brrip|bdmv|bdiso|uhdbd|bd(?:25|50|66|100))(?![a-z0-9])|bd(?![a-z0-9])(?!://))|.*(?:蓝光原盘|原盘))",
                    320,
                    "discEmerald",
                ),
            )
            r.add(
                stdRule(
                    "src_webdl",
                    "source_quality",
                    "WEB-DL",
                    "^(?:^|.*[^a-z0-9])web[ ._-]?dl(?![a-z0-9])",
                    330,
                    "streamTeal",
                ),
            )
            r.add(
                stdRule(
                    "src_webrip",
                    "source_quality",
                    "WEBRip",
                    "^(?!(?:^|.*[^a-z0-9])web[ ._-]?dl(?![a-z0-9]))(?:^|.*[^a-z0-9])web[ ._-]?rip(?![a-z0-9])",
                    340,
                    "streamTeal",
                ),
            )
            r.add(
                stdRule(
                    "src_hdtv",
                    "source_quality",
                    "HDTV",
                    "^(?:^|.*[^a-z0-9])(?:hdtv(?:rip)?|pdtv|dsr)(?![a-z0-9])",
                    350,
                    "streamTeal",
                ),
            )
            r.add(
                stdRule(
                    "aud_atmos",
                    "audio_codec",
                    "ATMOS",
                    "^(?:(?:^|.*[^a-z0-9])(?:atmos(?![a-z0-9])|e[ ._-]?ac[ ._-]?3[ ._-]?joc(?![a-z0-9])|ec\\+3(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9]))))|.*(?:杜比)?全景声)",
                    410,
                    "spatialAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_dtsx",
                    "audio_codec",
                    "DTS:X",
                    "^(?:^|.*[^a-z0-9])dts[ ._:+-]?x(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    420,
                    "spatialAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_truehd",
                    "audio_codec",
                    "TrueHD",
                    "^(?:^|.*[^a-z0-9])(?:true[ ._-]?hd|mlp)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    430,
                    "spatialAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_dtshd_ma",
                    "audio_codec",
                    "DTS-HD MA",
                    "^(?!(?:^|.*[^a-z0-9])dts[ ._:+-]?x(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9]))))(?:^|.*[^a-z0-9])(?:dts[ ._-]?hd[ ._-]?ma|dts[ ._-]?ma|dts[ ._-]?xll)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    440,
                    "spatialAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_dtshd",
                    "audio_codec",
                    "DTS-HD",
                    "^(?!(?:^|.*[^a-z0-9])(?:dts[ ._:+-]?x|dts[ ._-]?hd[ ._-]?ma|dts[ ._-]?ma|dts[ ._-]?xll)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9]))))(?:^|.*[^a-z0-9])(?:dts[ ._-]?hd(?:[ ._-]?(?:hr|hra))?|dts[ ._-]?(?:hr|hra))(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    450,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_dts",
                    "audio_codec",
                    "DTS",
                    "^(?!(?:^|.*[^a-z0-9])(?:dts[ ._:+-]?x|dts[ ._-]?hd(?:[ ._-]?(?:ma|hr|hra))?|dts[ ._-]?(?:ma|xll|hr|hra))(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9]))))(?:^|.*[^a-z0-9])dts(?:[ ._-]?es)?(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    460,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_ddp",
                    "audio_codec",
                    "DD+",
                    "^(?:^|.*[^a-z0-9])(?:dd\\+|(?:ddp|e[ ._-]?ac[ ._-]?3|ec[ ._-]?3|ec\\+3|dolby[ ._-]?digital[ ._-]?plus)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9]))))",
                    470,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_dd",
                    "audio_codec",
                    "DD",
                    "^(?!(?:^|.*[^a-z0-9])(?:dd\\+|(?:ddp|e[ ._-]?ac[ ._-]?3|ec[ ._-]?3|ec\\+3|dolby[ ._-]?digital[ ._-]?plus)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))))(?:(?:^|.*[^a-z0-9])(?:ac[ ._-]?3|dolby[ ._-]?(?:digital|audio))(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))|(?:^|.*[^a-z0-9])dd[ ._-]?[125678]\\.[01](?![0-9])|(?:^|.*[^a-z0-9/])dd(?![a-z0-9+/]))",
                    480,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_lpcm",
                    "audio_codec",
                    "LPCM",
                    "^(?:^|.*[^a-z0-9])(?:lpcm|pcm)(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    485,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_flac",
                    "audio_codec",
                    "FLAC",
                    "^(?:^|.*[^a-z0-9])flac(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    490,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_opus",
                    "audio_codec",
                    "OPUS",
                    "^(?:^|.*[^a-z0-9])opus(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))",
                    492,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "aud_aac",
                    "audio_codec",
                    "AAC",
                    "^(?:^|.*[^a-z0-9])(?:(?:he[ ._-]?)?aac(?:[ ._-]?lc)?(?:(?![a-z0-9])|(?=[125678]\\.[01](?![0-9])))|mp4a(?:\\.40\\.[0-9]+)?(?![a-z0-9]))",
                    495,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "ch_7_1",
                    "audio_channels",
                    "7.1",
                    "^(?:(?:^|.*[^a-z0-9.]|.*(?:[a-z]|(?:19|20)[0-9]{2}|e?ac[ ._-]?3|ec[ ._+-]?3|[hx][ ._-]?26[45]|av0?1|vp0?9)\\.|.*(?:ddp|dd|aac|dts|truehd|flac|lpcm|pcm|opus))7\\.1(?:\\.[24])?(?:[ ]?ch(?:annels?)?)?(?![a-z0-9])(?![ ]*(?:gb|mb|kb|tb|gib|mib|fps|hz|khz|mhz)(?![a-z0-9]))|(?:^|.*[^a-z0-9])8[ ]*ch(?:annels?)?(?![a-z0-9]))",
                    510,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "ch_5_1",
                    "audio_channels",
                    "5.1",
                    "^(?!(?:^|.*[^a-z0-9.]|.*(?:[a-z]|(?:19|20)[0-9]{2}|e?ac[ ._-]?3|ec[ ._+-]?3|[hx][ ._-]?26[45]|av0?1|vp0?9)\\.|.*(?:ddp|dd|aac|dts|truehd|flac|lpcm|pcm|opus))7\\.1(?:\\.[24])?(?:[ ]?ch(?:annels?)?)?(?![a-z0-9])(?![ ]*(?:gb|mb|kb|tb|gib|mib|fps|hz|khz|mhz)(?![a-z0-9])))(?!(?:^|.*[^a-z0-9])8[ ]*ch(?:annels?)?(?![a-z0-9]))(?:(?:^|.*[^a-z0-9.]|.*(?:[a-z]|(?:19|20)[0-9]{2}|e?ac[ ._-]?3|ec[ ._+-]?3|[hx][ ._-]?26[45]|av0?1|vp0?9)\\.|.*(?:ddp|dd|aac|dts|truehd|flac|lpcm|pcm|opus))5\\.1(?:\\.[24])?(?:[ ]?ch(?:annels?)?)?(?![a-z0-9])(?![ ]*(?:gb|mb|kb|tb|gib|mib|fps|hz|khz|mhz)(?![a-z0-9]))|(?:^|.*[^a-z0-9])6[ ]*ch(?:annels?)?(?![a-z0-9]))",
                    520,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "ch_2_0",
                    "audio_channels",
                    "2.0",
                    "^(?!(?:^|.*[^a-z0-9.]|.*(?:[a-z]|(?:19|20)[0-9]{2}|e?ac[ ._-]?3|ec[ ._+-]?3|[hx][ ._-]?26[45]|av0?1|vp0?9)\\.|.*(?:ddp|dd|aac|dts|truehd|flac|lpcm|pcm|opus))[57]\\.1(?:\\.[24])?(?:[ ]?ch(?:annels?)?)?(?![a-z0-9])(?![ ]*(?:gb|mb|kb|tb|gib|mib|fps|hz|khz|mhz)(?![a-z0-9])))(?!(?:^|.*[^a-z0-9])[68][ ]*ch(?:annels?)?(?![a-z0-9]))(?:(?:^|.*[^a-z0-9.]|.*(?:[a-z]|(?:19|20)[0-9]{2}|e?ac[ ._-]?3|ec[ ._+-]?3|[hx][ ._-]?26[45]|av0?1|vp0?9)\\.|.*(?:ddp|dd|aac|dts|truehd|flac|lpcm|pcm|opus))2\\.0(?:[ ]?ch(?:annels?)?)?(?![a-z0-9])(?![ ]*(?:gb|mb|kb|tb|gib|mib|fps|hz|khz|mhz)(?![a-z0-9]))|(?:^|.*[^a-z0-9])(?:2[ ]*ch(?:annels?)?|stereo)(?![a-z0-9])|.*(?:立体声|双声道))",
                    530,
                    "standardAudio",
                ),
            )
            r.add(
                stdRule(
                    "vid_av1",
                    "video_codec",
                    "AV1",
                    "^(?:^|.*[^a-z0-9])(?:(?:svt[ ._-]?)?av1|(?:av01|dav1)(?:\\.[0-9a-z.]+)?)(?![a-z0-9])",
                    610,
                    "codecSlate",
                ),
            )
            r.add(
                stdRule(
                    "vid_hevc",
                    "video_codec",
                    "HEVC",
                    "^(?:^|.*[^a-z0-9])(?:hevc|[hx][ ._-]?265|h(?:ev|vc)1(?:\\.[0-9a-z.]+)?)(?![a-z0-9])",
                    620,
                    "codecSlate",
                ),
            )
            r.add(
                stdRule(
                    "vid_vp9",
                    "video_codec",
                    "VP9",
                    "^(?:^|.*[^a-z0-9])(?:vp9|vp09(?:\\.[0-9a-z.]+)?)(?![a-z0-9])",
                    630,
                    "codecSlate",
                ),
            )
            r.add(
                stdRule(
                    "vid_avc",
                    "video_codec",
                    "AVC",
                    "^(?:^|.*[^a-z0-9])(?:avc|[hx][ ._-]?264|avc1(?:\\.[0-9a-z]+)?)(?![a-z0-9])",
                    640,
                    "codecSlate",
                ),
            )
            r.add(
                stdRule(
                    "plt_nf",
                    "release_platform",
                    "NF",
                    "^(?:^|.*[^a-z0-9])(?:netflix|nflx|nf)(?![a-z0-9])",
                    710,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_amzn",
                    "release_platform",
                    "AMZN",
                    "^(?:^|.*[^a-z0-9])(?:amzn|amazon|prime[ ._-]?video)(?![a-z0-9])",
                    715,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_atvp",
                    "release_platform",
                    "ATVP",
                    "^(?:^|.*[^a-z0-9])(?:(?:atvp|aptv)(?![a-z0-9])|apple[ ._-]?tv\\+(?![a-z0-9])|apple[ ._-]?tv(?![a-z0-9+]))",
                    720,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_dsnp",
                    "release_platform",
                    "DSNP",
                    "^(?:^|.*[^a-z0-9])(?:(?:dsnp|dsny)(?![a-z0-9])|disney\\+(?![a-z0-9])|disney[ ._-]?plus(?![a-z0-9]))",
                    725,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_max",
                    "release_platform",
                    "MAX",
                    "^(?:^|.*[^a-z0-9])(?:hmax(?![a-z0-9])|hbo[ ._-]?max(?![a-z0-9])|max(?=[ ._-]+(?:2160[pi]|1080[pi]|720[pi]|4k|web[ ._-]?(?:dl|rip))(?![a-z0-9])))",
                    730,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_hulu",
                    "release_platform",
                    "HULU",
                    "^(?:^|.*[^a-z0-9])hulu(?![a-z0-9])",
                    735,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_pcok",
                    "release_platform",
                    "PCOK",
                    "^(?:^|.*[^a-z0-9])(?:pcok|peacock)(?![a-z0-9])",
                    740,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_pmtp",
                    "release_platform",
                    "PMTP",
                    "^(?:^|.*[^a-z0-9])(?:(?:pmtp|pamp)(?![a-z0-9])|paramount\\+(?![a-z0-9])|paramount[ ._-]?plus(?![a-z0-9]))",
                    745,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_bili",
                    "release_platform",
                    "BILI",
                    "^(?:(?:^|.*[^a-z0-9])(?:bili(?:bili)?|b[ ._-]?global)(?![a-z0-9])|(?:^|.*[^a-z0-9])b站(?!点))",
                    750,
                    "platformTag",
                ),
            )
            r.add(
                stdRule(
                    "plt_cr",
                    "release_platform",
                    "CR",
                    "^(?:(?:^|.*[^a-z0-9])crunchyroll(?![a-z0-9])|.*\\[cr\\]|(?:^|.*[^a-z0-9])cr(?=[ ._-]+(?:1080[pi]|720[pi]|web[ ._-]?(?:dl|rip))(?![a-z0-9])))",
                    755,
                    "platformTag",
                ),
            )

            val c = ArrayList<ComboRule>(3)
            c.add(
                ComboRule(
                    "combo_dv_atmos",
                    "dynamic_range",
                    "DV · ATMOS",
                    arrayOf("dr_dv", "aud_atmos"),
                    arrayOf("dr_dv", "aud_atmos"),
                    205,
                    "premiumCombo",
                ),
            )
            c.add(
                ComboRule(
                    "combo_dv_truehd",
                    "dynamic_range",
                    "DV · TrueHD",
                    arrayOf("dr_dv", "aud_truehd"),
                    arrayOf("dr_dv", "aud_truehd"),
                    206,
                    "premiumCombo",
                ),
            )
            c.add(
                ComboRule(
                    "combo_dv_ddp",
                    "dynamic_range",
                    "DV · DD+",
                    arrayOf("dr_dv", "aud_ddp"),
                    arrayOf("dr_dv", "aud_ddp"),
                    207,
                    "premiumCombo",
                ),
            )
            return MediaBadges(r, c)
        }
    }
}
