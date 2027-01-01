// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ComponentCallbacks2
import com.poixtig.kino.live.KinoLiveEpgKeyAndCatchupSupport

import com.poixtig.kino.media.KinoEpgRuntime
import com.poixtig.kino.media.KinoXmltvNativeBridge
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.InputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Collections
import java.util.Date
import java.util.Locale
import java.util.Objects
import java.util.TimeZone
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.logging.Logger
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin/Java XMLTV (`.xml`, `.xml.gz`, `.zip`) and DIYP/JSON per-channel EPG loader plus
 * IPTV catchup / timeshift URL builder. Keeps bounded memory by filtering programs to the active
 * replay + upcoming window.
 */
object LiveEpgService {
    init {
        KinoEpgRuntime.registerClearCacheHook { clearCache() }
    }

    @JvmStatic
    fun clearCache() {
        synchronized(CACHE) { CACHE.clear() }
        synchronized(CHANNEL_CACHE) { CHANNEL_CACHE.clear() }
    }

    @JvmStatic
    fun trimMemory(level: Int) {
        val severe =
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        if (severe) {
            clearCache()
        } else if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE
        ) {
            synchronized(CACHE) {
                while (CACHE.size > 1) {
                    val it = CACHE.entries.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
            synchronized(CHANNEL_CACHE) {
                while (CHANNEL_CACHE.size > 64) {
                    val it = CHANNEL_CACHE.entries.iterator()
                    if (!it.hasNext()) break
                    it.next()
                    it.remove()
                }
            }
        }
    }

    private const val MAX_COMPRESSED_BYTES = 12 * 1024 * 1024
    private const val MAX_XML_BYTES = 20 * 1024 * 1024
    private const val MAX_PROGRAMS = 200000
    const val CACHE_TTL_MS: Long = 30L * 60L * 1000L
    const val STALE_DISK_TTL_MS: Long = 6L * 60L * 60L * 1000L
    private const val MAX_CACHE_FILES = 4
    private val CACHE_NAME: Pattern = Pattern.compile("[a-f0-9]{40}\\.gz")
    private const val PAST_WINDOW_MS: Long = 14L * 24L * 3600L * 1000L
    private const val FUTURE_WINDOW_MS: Long = 36L * 3600L * 1000L
    private const val CHANNEL_CACHE_TTL_MS: Long = 20L * 60L * 1000L
    private const val CHANNEL_NEGATIVE_TTL_MS: Long = 5L * 60L * 1000L
    private const val XMLTV_CONNECT_TIMEOUT_MS = 5000
    private const val XMLTV_READ_TIMEOUT_MS = 10000
    private const val XMLTV_RACE_DEADLINE_MS: Long = 18000L
    private const val DIYP_CONNECT_TIMEOUT_MS = 3500
    private const val DIYP_READ_TIMEOUT_MS = 6000

    private val DIYP_ARRAY_KEYS = arrayOf("epg_data", "data", "list", "programs", "epg")
    private val DIYP_NESTED_KEYS = arrayOf("epg_data", "list", "programs", "epg")
    private val JSON_START_KEYS = arrayOf("start", "start_time", "starttime", "startTime", "s")
    private val JSON_STOP_KEYS = arrayOf("end", "stop", "end_time", "endtime", "endTime", "e")
    private val FALLBACK_CHARSETS = arrayOf("GB18030", "GBK")

    private val HHMM_FMT: ThreadLocal<SimpleDateFormat> =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.ROOT)
        }
    private val MMDD_HHMM_FMT: ThreadLocal<SimpleDateFormat> =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
        }
    private val YMD_FMT: ThreadLocal<SimpleDateFormat> =
        object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat =
                SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        }

    private val CACHE: MutableMap<String, CachedGuide> = LinkedHashMap(8, 0.75f, true)
    private val CHANNEL_CACHE: MutableMap<String, CachedChannelPrograms> =
        object : LinkedHashMap<String, CachedChannelPrograms>(128, 0.75f, true) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, CachedChannelPrograms>?,
            ): Boolean = size > 256
        }
    private val LOGGER: Logger = Logger.getLogger(LiveEpgService::class.java.name)

    private val XMLTV_TIME: Pattern =
        Pattern.compile(
            "(?i)^(\\d{4})[-/]?(\\d{2})[-/]?(\\d{2})[T\\s]?(\\d{2}):?(\\d{2}):?(\\d{2})?(?:\\s*(Z|UTC|GMT|([+-])(\\d{2}):?(\\d{2})))?",
        )
    private val XML_ENCODING_PATTERN: Pattern =
        Pattern.compile("(?i)<\\?xml[^>]*encoding\\s*=\\s*[\"']([A-Za-z0-9._-]+)[\"']")
    private val NUMERIC_ENTITY: Pattern = Pattern.compile("&#(x?[0-9A-Fa-f]+);")
    private val HHMM_PATTERN: Pattern = Pattern.compile("^(\\d{1,2}):(\\d{2})(?::(\\d{2}))?$")

    class Request(
        @JvmField val url: String,
        headers: Map<String, String>,
        @JvmField val cacheDir: File?,
    ) {
        @JvmField
        val headers: Map<String, String> = Collections.unmodifiableMap(LinkedHashMap(headers))

        override fun equals(other: Any?): Boolean {
            if (other !is Request) return false
            return url == other.url && headers == other.headers && Objects.equals(cacheDir, other.cacheDir)
        }

        override fun hashCode(): Int = Objects.hash(url, headers, cacheDir)
    }

    fun interface GuideLoad {
        @Throws(Exception::class)
        fun read(): Guide?
    }

    @JvmStatic
    fun loadGuide(readDisk: GuideLoad?, refresh: GuideLoad, publish: Flights.Subscriber) {
        var fresh: Guide? = null
        try {
            if (readDisk != null) {
                var disk: Guide? = null
                try {
                    disk = readDisk.read()
                } catch (_: Exception) {
                    // An unreadable cache still permits a network refresh.
                }
                if (disk != null) publish.receive(disk, false)
            }
            fresh = refresh.read()
        } catch (_: Exception) {
            // The last usable guide remains available when refresh fails.
        } finally {
            publish.receive(fresh, true)
        }
    }

    /** Main-thread registry. Subscribers keep their own session and source guards. */
    class Flights {
        fun interface Subscriber {
            fun receive(guide: Guide?, complete: Boolean)
        }

        private class Flight {
            val subscribers = ArrayList<Subscriber>()
            var diskSnapshot: Guide? = null
        }

        private val pending = HashMap<Request, Flight>()

        fun join(request: Request, subscriber: Subscriber): Boolean {
            val existing = pending[request]
            if (existing != null) {
                existing.subscribers.add(subscriber)
                existing.diskSnapshot?.let { subscriber.receive(it, false) }
                return false
            }
            val flight = Flight()
            flight.subscribers.add(subscriber)
            pending[request] = flight
            return true
        }

        fun publish(request: Request, guide: Guide?, complete: Boolean) {
            val flight = if (complete) pending.remove(request) else pending[request]
            if (flight == null) return
            if (!complete) flight.diskSnapshot = guide
            for (subscriber in ArrayList(flight.subscribers)) {
                subscriber.receive(guide, complete)
            }
        }
    }

    class Program(
        title: String?,
        desc: String?,
        @JvmField val startMs: Long,
        @JvmField val stopMs: Long,
    ) {
        @JvmField val title: String = title?.trim() ?: ""
        @JvmField val desc: String = desc?.trim() ?: ""

        fun isLiveAt(nowMs: Long): Boolean = startMs <= nowMs && (stopMs <= 0L || nowMs < stopMs)

        fun timeRangeLabel(): String {
            val fmt = HHMM_FMT.get() ?: SimpleDateFormat("HH:mm", Locale.ROOT)
            fmt.timeZone = TimeZone.getDefault()
            val startStr = fmt.format(Date(startMs))
            val stopStr = if (stopMs > 0L) fmt.format(Date(stopMs)) else ""
            return if (stopStr.isEmpty()) startStr else "$startStr-$stopStr"
        }

        fun dayAndTimeLabel(): String {
            val fmt = MMDD_HHMM_FMT.get() ?: SimpleDateFormat("MM-dd HH:mm", Locale.ROOT)
            fmt.timeZone = TimeZone.getDefault()
            return fmt.format(Date(startMs))
        }
    }

    class Guide {
        @Volatile
        internal var truncatedFlag: Boolean = false

        @Volatile
        private var perChannelOnDemand: Boolean = false

        fun truncated(): Boolean = truncatedFlag

        fun isPerChannelOnDemand(): Boolean = perChannelOnDemand

        fun markPerChannelOnDemand() {
            this.perChannelOnDemand = true
        }

        private val byChannelId = HashMap<String, MutableList<Program>>()
        private val idsByLowerId = HashMap<String, MutableSet<String>>()
        private val displayNamesById = HashMap<String, MutableSet<String>>()
        private val idByCanonicalName = HashMap<String, MutableSet<String>>()
        private val idByCompactName = HashMap<String, MutableSet<String>>()
        private val idByRelaxedName = HashMap<String, MutableSet<String>>()

        @Synchronized
        fun isEmpty(): Boolean = byChannelId.isEmpty()

        @Synchronized
        fun channelCount(): Int = byChannelId.size

        fun programsFor(tvgId: String?, tvgName: String?, channelName: String?): List<Program> =
            programsFor(tvgId, tvgName, channelName, 0L)

        @Synchronized
        fun programsFor(
            tvgId: String?,
            tvgName: String?,
            channelName: String?,
            nowMs: Long,
        ): List<Program> {
            // 1. Direct tvg-id match only when consistent with channel display name (prevents
            //    numeric or copy-pasted tvg-id collisions like tvg-id="5" on CCTV-5+).
            if (!tvgId.isNullOrBlank()) {
                val trimmedId = tvgId.trim()
                val idMatches = collectMatchingIdsForDirectId(trimmedId, tvgName, channelName)
                val directBest = pickBestList(idMatches, nowMs)
                if (directBest != null) return ArrayList(directBest)
            }
            val candidates = arrayOf(tvgName, channelName, tvgId)
            // 2. Canonical normalized channel name match (CCTV-5+, 东方卫视, etc.)
            for (candidate in candidates) {
                if (candidate.isNullOrBlank()) continue
                val canon = LiveQualityPolicy.canonicalChannelName(candidate).lowercase(Locale.ROOT)
                val best = pickBestList(idByCanonicalName[canon], nowMs)
                if (best != null) return ArrayList(best)
                val lowerBucket = idsByLowerId[canon]
                val exact = pickBestList(lowerBucket, nowMs)
                if (exact != null && anyIdConsistentWithName(lowerBucket, tvgName, channelName)) {
                    return ArrayList(exact)
                }
            }
            // 3. Compact alphanumeric/CJK match (traditional->simplified, punctuation stripped)
            for (candidate in candidates) {
                if (candidate.isNullOrBlank()) continue
                val compact = compactMatchKey(candidate)
                if (compact.isEmpty()) continue
                val best = pickBestList(idByCompactName[compact], nowMs)
                if (best != null) return ArrayList(best)
            }
            // 4. Relaxed alias fallback (4K simulcast 东方卫视4K->东方卫视, 重庆都市频道<->重庆都市, CQTV/BTV/SDETV)
            for (candidate in candidates) {
                if (candidate.isNullOrBlank()) continue
                val relaxed = relaxedMatchKey(candidate)
                if (relaxed.isEmpty()) continue
                val best = pickBestList(idByRelaxedName[relaxed], nowMs)
                if (best != null) return ArrayList(best)
            }
            return Collections.emptyList()
        }

        private fun collectMatchingIdsForDirectId(
            trimmedId: String,
            tvgName: String?,
            channelName: String?,
        ): Set<String> {
            val candidates = LinkedHashSet<String>()
            if (byChannelId.containsKey(trimmedId)) {
                candidates.add(trimmedId)
            }
            idsByLowerId[trimmedId.lowercase(Locale.ROOT)]?.let { candidates.addAll(it) }
            if (candidates.isEmpty()) return Collections.emptySet()
            val verified = LinkedHashSet<String>()
            for (idKey in candidates) {
                if (idConsistentWithName(idKey, tvgName, channelName)) {
                    verified.add(idKey)
                }
            }
            return verified
        }

        private fun anyIdConsistentWithName(
            ids: Set<String>?,
            tvgName: String?,
            channelName: String?,
        ): Boolean {
            if (ids.isNullOrEmpty()) return false
            for (id in ids) {
                if (idConsistentWithName(id, tvgName, channelName)) return true
            }
            return false
        }

        private fun idConsistentWithName(
            idKey: String,
            tvgName: String?,
            channelName: String?,
        ): Boolean {
            val hasReqName = !tvgName.isNullOrBlank() || !channelName.isNullOrBlank()
            if (!hasReqName) return true
            val names = displayNamesById[idKey]
            if (names.isNullOrEmpty()) return true
            for (req in arrayOf(tvgName, channelName)) {
                if (req.isNullOrBlank()) continue
                val reqCanon = LiveQualityPolicy.canonicalChannelName(req).lowercase(Locale.ROOT)
                val reqCompact = compactMatchKey(req)
                val reqRelaxed = relaxedMatchKey(req)
                for (dn in names) {
                    if (dn.isEmpty()) continue
                    val dnCanon = LiveQualityPolicy.canonicalChannelName(dn).lowercase(Locale.ROOT)
                    if (reqCanon.isNotEmpty() && reqCanon == dnCanon) return true
                    val dnCompact = compactMatchKey(dn)
                    if (reqCompact.isNotEmpty() && reqCompact == dnCompact) return true
                    val dnRelaxed = relaxedMatchKey(dn)
                    if (reqRelaxed.isNotEmpty() && reqRelaxed == dnRelaxed) return true
                }
            }
            return false
        }

        private fun pickBestList(ids: Set<String>?, nowMs: Long): List<Program>? {
            if (ids.isNullOrEmpty()) return null
            var best: List<Program>? = null
            var bestScore = Int.MIN_VALUE
            for (id in ids) {
                val list = byChannelId[id]
                if (list.isNullOrEmpty()) continue
                if (ids.size == 1 || nowMs <= 0L) {
                    if (best == null || list.size > best.size) best = list
                    continue
                }
                val score = scoreScheduleTrack(list, nowMs)
                if (score > bestScore) {
                    bestScore = score
                    best = list
                }
            }
            return best
        }

        fun currentProgram(
            tvgId: String?,
            tvgName: String?,
            channelName: String?,
            nowMs: Long,
        ): Program? {
            val list = programsFor(tvgId, tvgName, channelName, nowMs)
            for (p in list) {
                if (p.isLiveAt(nowMs)) return p
            }
            return null
        }

        fun pastPrograms(
            tvgId: String?,
            tvgName: String?,
            channelName: String?,
            nowMs: Long,
            maxDays: Int,
        ): List<Program> {
            val cutoff = nowMs - maxDays.coerceIn(1, 14) * 24L * 3600L * 1000L
            val list = programsFor(tvgId, tvgName, channelName, nowMs)
            val out = ArrayList<Program>()
            for (p in list) {
                if (p.stopMs > 0L && p.stopMs <= nowMs && p.startMs >= cutoff) {
                    out.add(p)
                }
            }
            out.sortWith { a, b -> b.startMs.compareTo(a.startMs) }
            return out
        }

        fun upcomingPrograms(
            tvgId: String?,
            tvgName: String?,
            channelName: String?,
            nowMs: Long,
            limit: Int,
        ): List<Program> {
            val list = programsFor(tvgId, tvgName, channelName, nowMs)
            val out = ArrayList<Program>()
            for (p in list) {
                if (p.startMs > nowMs) {
                    out.add(p)
                    if (out.size >= limit) break
                }
            }
            return out
        }

        @Synchronized
        fun addAlias(channelId: String?, displayName: String?) {
            addAlias(channelId, displayName, false)
        }

        @Synchronized
        fun addDisplayName(channelId: String?, displayName: String?) {
            addAlias(channelId, displayName, true)
        }

        private fun addAlias(
            channelId: String?,
            displayName: String?,
            explicitDisplayName: Boolean,
        ) {
            if (channelId.isNullOrBlank()) return
            val idKey = channelId.trim()
            registerIdKey(idKey)
            if (!displayName.isNullOrBlank()) {
                val trimmedDisplay = displayName.trim()
                if (explicitDisplayName) {
                    displayNamesById.getOrPut(idKey) { LinkedHashSet() }.add(trimmedDisplay)
                }
                indexAliasKey(idKey, trimmedDisplay)
            }
            indexAliasKey(idKey, idKey)
        }

        private fun registerIdKey(idKey: String) {
            val lower = idKey.lowercase(Locale.ROOT)
            idsByLowerId.getOrPut(lower) { LinkedHashSet() }.add(idKey)
        }

        private fun indexAliasKey(idKey: String, rawName: String) {
            val canon = LiveQualityPolicy.canonicalChannelName(rawName).lowercase(Locale.ROOT)
            if (canon.isNotEmpty()) {
                idByCanonicalName.getOrPut(canon) { LinkedHashSet() }.add(idKey)
            }
            val compact = compactMatchKey(rawName)
            if (compact.isNotEmpty()) {
                idByCompactName.getOrPut(compact) { LinkedHashSet() }.add(idKey)
            }
            val relaxed = relaxedMatchKey(rawName)
            if (relaxed.isNotEmpty()) {
                idByRelaxedName.getOrPut(relaxed) { LinkedHashSet() }.add(idKey)
            }
        }

        @Synchronized
        fun addProgram(channelId: String?, program: Program) {
            if (channelId.isNullOrBlank() || program.title.isEmpty()) return
            val idKey = channelId.trim()
            registerIdKey(idKey)
            byChannelId.getOrPut(idKey) { ArrayList() }.add(program)
            indexAliasKey(idKey, idKey)
        }

        @Synchronized
        fun mergeChannelPrograms(
            channelId: String?,
            aliases: List<String>?,
            incoming: List<Program>?,
        ) {
            if (channelId.isNullOrBlank() || incoming.isNullOrEmpty()) return
            val idKey = channelId.trim()
            registerIdKey(idKey)
            val list = byChannelId.getOrPut(idKey) { ArrayList(incoming.size) }
            val existingKeys = HashSet<String>(list.size * 2 + 1)
            for (p in list) {
                existingKeys.add("${p.startMs}|${normalizeProgramTitleKey(p.title)}")
            }
            for (p in incoming) {
                if (p.title.isEmpty() || p.startMs <= 0L) continue
                if (existingKeys.add("${p.startMs}|${normalizeProgramTitleKey(p.title)}")) {
                    list.add(p)
                }
            }
            indexAliasKey(idKey, idKey)
            if (aliases != null) {
                for (alias in aliases) {
                    if (alias.trim().isNotEmpty()) {
                        addDisplayName(idKey, alias)
                    }
                }
            }
            sortAndFillStops(list, System.currentTimeMillis())
        }

        @Synchronized
        fun finalizeSort() {
            finalizeSort(0L)
        }

        @Synchronized
        fun finalizeSort(nowMs: Long) {
            for (list in byChannelId.values) {
                sortAndFillStops(list, nowMs)
            }
        }

        companion object {
            private fun sortAndFillStops(list: MutableList<Program>?, nowMs: Long) {
                if (list.isNullOrEmpty()) return
                list.sortWith { a, b ->
                    var cmp = a.startMs.compareTo(b.startMs)
                    if (cmp != 0) return@sortWith cmp
                    val bHasStop = if (b.stopMs > b.startMs) 1L else 0L
                    val aHasStop = if (a.stopMs > a.startMs) 1L else 0L
                    cmp = bHasStop.compareTo(aHasStop)
                    if (cmp != 0) return@sortWith cmp
                    b.title.length.compareTo(a.title.length)
                }

                // 1. Remove exact or near-identical same-start duplicates
                val deduped = ArrayList<Program>(list.size)
                for (i in list.indices) {
                    val cur = list[i]
                    if (deduped.isEmpty()) {
                        deduped.add(cur)
                        continue
                    }
                    val prev = deduped[deduped.size - 1]
                    if (kotlin.math.abs(cur.startMs - prev.startMs) <= 2L * 60_000L &&
                        normalizeProgramTitleKey(cur.title) == normalizeProgramTitleKey(prev.title)
                    ) {
                        if (prev.stopMs <= prev.startMs && cur.stopMs > cur.startMs) {
                            deduped[deduped.size - 1] = cur
                        }
                        continue
                    }
                    deduped.add(cur)
                }

                // 2. De-interleave merged dual-provider schedules when significant overlaps exist
                var overlapCount = 0
                for (i in 1 until deduped.size) {
                    val prev = deduped[i - 1]
                    val cur = deduped[i]
                    if (prev.stopMs > prev.startMs && prev.stopMs - cur.startMs >= 5L * 60_000L) {
                        overlapCount++
                    }
                }
                var cleaned: List<Program> = deduped
                if (overlapCount >= 2 || (deduped.size >= 3 && overlapCount * 4 >= deduped.size)) {
                    val tracks = ArrayList<MutableList<Program>>(4)
                    for (i in deduped.indices) {
                        val p = deduped[i]
                        var bestTrack = -1
                        var bestGap = Long.MAX_VALUE
                        for (t in tracks.indices) {
                            val tr = tracks[t]
                            val last = tr[tr.size - 1]
                            val lastEnd = if (last.stopMs > last.startMs) last.stopMs else last.startMs
                            if (lastEnd <= p.startMs + 2L * 60_000L) {
                                val gap = kotlin.math.abs(p.startMs - lastEnd)
                                if (gap < bestGap) {
                                    bestGap = gap
                                    bestTrack = t
                                }
                            }
                        }
                        if (bestTrack >= 0) {
                            tracks[bestTrack].add(p)
                        } else if (tracks.size < 4) {
                            val fresh = ArrayList<Program>()
                            fresh.add(p)
                            tracks.add(fresh)
                        }
                    }
                    if (tracks.size > 1) {
                        var winner = tracks[0]
                        var bestScore = scoreScheduleTrack(winner, nowMs)
                        for (t in 1 until tracks.size) {
                            val cand = tracks[t]
                            val sc = scoreScheduleTrack(cand, nowMs)
                            if (sc > bestScore) {
                                bestScore = sc
                                winner = cand
                            }
                        }
                        cleaned = winner
                    }
                }

                list.clear()
                list.addAll(cleaned)
                for (i in 0 until list.size - 1) {
                    val cur = list[i]
                    val next = list[i + 1]
                    if (cur.stopMs <= 0L &&
                        next.startMs > cur.startMs &&
                        next.startMs - cur.startMs <= 24L * 3600L * 1000L
                    ) {
                        list[i] = Program(cur.title, cur.desc, cur.startMs, next.startMs)
                    }
                }
            }

            private fun normalizeProgramTitleKey(title: String?): String {
                if (title.isNullOrEmpty()) return ""
                val sb = StringBuilder(title.length)
                for (i in title.indices) {
                    val c = title[i]
                    if (Character.isWhitespace(c) ||
                        c == '(' ||
                        c == ')' ||
                        c == '（' ||
                        c == '）' ||
                        c == '-' ||
                        c == '_' ||
                        c == ':' ||
                        c == '：'
                    ) {
                        continue
                    }
                    sb.append(c.lowercaseChar())
                }
                return sb.toString()
            }

            private fun isGenericProgramTitle(title: String?): Boolean {
                if (title == null) return true
                val t = title.trim()
                return t.isEmpty() ||
                    t == "电视剧" ||
                    t == "电影" ||
                    t == "精彩节目" ||
                    t == "节目" ||
                    t == "暂无节目" ||
                    t == "广告" ||
                    t == "宣传片"
            }

            private fun scoreScheduleTrack(track: List<Program>?, nowMs: Long): Int {
                if (track.isNullOrEmpty()) return Int.MIN_VALUE
                var score = minOf(track.size, 80) * 4
                var coversNow = false
                var specificCount = 0
                var genericCount = 0
                var contiguousCount = 0
                var prevEnd = -1L
                for (i in track.indices) {
                    val p = track[i]
                    if (nowMs > 0L) {
                        if (!coversNow && p.isLiveAt(nowMs)) {
                            coversNow = true
                            score += 4000
                        } else if (p.startMs > nowMs && p.startMs - nowMs <= 24L * 3600L * 1000L) {
                            score += 20
                        }
                    }
                    if (isGenericProgramTitle(p.title)) genericCount++ else specificCount++
                    if (prevEnd > 0L && kotlin.math.abs(p.startMs - prevEnd) <= 2L * 60_000L) {
                        contiguousCount++
                    }
                    prevEnd = if (p.stopMs > p.startMs) p.stopMs else -1L
                }
                score += minOf(specificCount, 60) * 18 - minOf(genericCount, 40) * 16
                score += minOf(contiguousCount, 60) * 8
                return score
            }
        }
    }

    private class CachedGuide(val guide: Guide, val fetchedAt: Long)

    private class CachedChannelPrograms(val programs: List<Program>, val fetchedAt: Long)

    private class LoadedGuideBytes(val guide: Guide, val raw: ByteArray)

    @JvmStatic
    fun compactMatchKey(raw: String?): String =
        KinoLiveEpgKeyAndCatchupSupport.compactMatchKey(raw)

    @JvmStatic
    fun relaxedMatchKey(raw: String?): String =
        KinoLiveEpgKeyAndCatchupSupport.relaxedMatchKey(raw)

    @JvmStatic
    fun firstEpgUrl(catalog: LiveCatalog.Catalog?, userEpgUrl: String?): String {
        val urls = candidateEpgUrls(catalog, userEpgUrl)
        return if (urls.isEmpty()) "" else urls[0]
    }

    @JvmStatic
    fun candidateEpgUrls(catalog: LiveCatalog.Catalog?, userEpgUrl: String?): List<String> =
        KinoLiveEpgKeyAndCatchupSupport.candidateEpgUrls(catalog, userEpgUrl)

    @JvmStatic
    fun joinEpgUrls(urls: List<String>?): String =
        KinoLiveEpgKeyAndCatchupSupport.joinEpgUrls(urls)

    @JvmStatic
    fun isPerChannelEpgUrl(url: String?): Boolean =
        KinoLiveEpgKeyAndCatchupSupport.isPerChannelEpgUrl(url)

    @JvmStatic
    @Throws(Exception::class)
    fun normalizeEpgUrlForStorage(raw: String?): String =
        KinoLiveEpgKeyAndCatchupSupport.normalizeEpgUrlForStorage(raw)

    @JvmStatic
    @Throws(Exception::class)
    fun load(epgUrl: String?): Guide = load(epgUrl, System.currentTimeMillis())

    @JvmStatic
    @Throws(Exception::class)
    fun load(epgUrl: String?, nowMs: Long): Guide {
        if (epgUrl == null || !Cms.isHttp(epgUrl.trim())) {
            throw IOException("EPG 节目单地址无效")
        }
        val normUrl = Cms.normalizeHttp(epgUrl.trim())
        synchronized(CACHE) {
            val hit = CACHE[normUrl]
            if (hit != null && nowMs - hit.fetchedAt < CACHE_TTL_MS) {
                return hit.guide
            }
        }
        val rawBytes = downloadBytes(normUrl, Collections.emptyMap())
        val guide = parseXmltv(rawBytes, nowMs)
        val maxGuides = if (Runtime.getRuntime().maxMemory() <= 512L * 1024L * 1024L) 2 else 3
        synchronized(CACHE) {
            evictMemoryCacheLocked(normUrl, maxGuides, nowMs)
            CACHE[normUrl] = CachedGuide(guide, nowMs)
        }
        return guide
    }

    @JvmStatic
    fun peekMemoryCached(urlSpec: String?, nowMs: Long): Guide? {
        if (urlSpec.isNullOrBlank()) return null
        val key = urlSpec.trim()
        synchronized(CACHE) {
            val hit = CACHE[key]
            if (hit != null && nowMs - hit.fetchedAt < CACHE_TTL_MS) {
                return hit.guide
            }
        }
        return null
    }

    @JvmStatic
    fun putMemoryCached(urlSpec: String?, guide: Guide?, nowMs: Long) {
        if (urlSpec.isNullOrBlank() || guide == null || guide.isEmpty()) return
        val key = urlSpec.trim()
        val maxGuides = if (Runtime.getRuntime().maxMemory() <= 512L * 1024L * 1024L) 2 else 6
        synchronized(CACHE) {
            evictMemoryCacheLocked(key, maxGuides, nowMs)
            CACHE[key] = CachedGuide(guide, nowMs)
        }
    }

    private fun evictMemoryCacheLocked(incomingKey: String, maxGuides: Int, nowMs: Long) {
        val it = CACHE.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next().value
            if (nowMs - entry.fetchedAt >= CACHE_TTL_MS) {
                it.remove()
            }
        }
        while (CACHE.size >= maxGuides && !CACHE.containsKey(incomingKey)) {
            val eldest = CACHE.entries.iterator()
            if (!eldest.hasNext()) break
            eldest.next()
            eldest.remove()
        }
    }

    /** Reads a fresh disk snapshot. The caller can display it while a network refresh runs. */
    @JvmStatic
    @Synchronized
    fun readCached(url: String?, cacheDir: File?, nowMs: Long): Guide? =
        readCachedWithin(url, cacheDir, nowMs, CACHE_TTL_MS)

    @JvmStatic
    @Synchronized
    fun readStaleCached(url: String?, cacheDir: File?, nowMs: Long): Guide? =
        readCachedWithin(url, cacheDir, nowMs, STALE_DISK_TTL_MS)

    @JvmStatic
    @Synchronized
    fun isDiskCacheFresh(url: String?, cacheDir: File?, nowMs: Long): Boolean {
        val file = cacheFile(url, cacheDir)
        return file != null && file.isFile && (nowMs - file.lastModified()) < CACHE_TTL_MS
    }

    private fun readCachedWithin(
        url: String?,
        cacheDir: File?,
        nowMs: Long,
        maxAgeMs: Long,
    ): Guide? {
        val file = cacheFile(url, cacheDir)
        if (file == null || !file.isFile || nowMs - file.lastModified() >= maxAgeMs) return null
        return try {
            FileInputStream(file).use { input ->
                val raw = readBounded(input, MAX_COMPRESSED_BYTES)
                if (!isGzip(raw)) throw IOException("Invalid cached XMLTV compression")
                val guide = parseXmltv(raw, nowMs)
                if (guide.isEmpty() && !guide.truncated()) {
                    throw IOException("Empty cached XMLTV guide")
                }
                guide
            }
        } catch (_: IOException) {
            file.delete()
            null
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun refresh(
        urlSpec: String?,
        headers: Map<String, String>?,
        cacheDir: File?,
        nowMs: Long,
    ): Guide {
        if (urlSpec.isNullOrBlank()) throw IOException("EPG 节目单地址无效")
        val urls = ArrayList<String>()
        for (part in KinoScraperTextNormalizer.URL_LIST_SPLIT_PAT.split(urlSpec.trim())) {
            val candidate = part.trim()
            if (candidate.isNotEmpty() && Cms.isHttp(candidate)) urls.add(candidate)
        }
        if (urls.isEmpty()) throw IOException("EPG 节目单地址无效")
        if (urls.size == 1 || isPerChannelEpgUrl(urls[0])) {
            return refreshSequential(urlSpec, urls, headers, cacheDir, nowMs)
        }
        // Race up to 3 candidate XMLTV URLs concurrently so one blackholed/slow mirror never
        // blocks EPG for 10-30s when another mirror responds in <500ms.
        val xmlCandidates = ArrayList<String>()
        var sawPerChannel = false
        for (u in urls) {
            if (isPerChannelEpgUrl(u)) {
                sawPerChannel = true
                continue
            }
            try {
                xmlCandidates.add(Cms.normalizeHttp(u))
            } catch (_: Exception) {
            }
        }
        if (xmlCandidates.isEmpty()) {
            if (sawPerChannel) {
                val onDemand = Guide()
                onDemand.markPerChannelOnDemand()
                return onDemand
            }
            throw IOException("EPG 节目单地址无效")
        }
        val raceCount = minOf(3, xmlCandidates.size)
        val pool = com.poixtig.kino.core.KinoExecutors.racePool()
        val ecs = ExecutorCompletionService<LoadedGuideBytes>(pool)
        val futures = ArrayList<Future<LoadedGuideBytes>>(raceCount)
        var lastError: IOException? = null
        try {
            for (i in 0 until raceCount) {
                val targetUrl = xmlCandidates[i]
                futures.add(
                    ecs.submit {
                        val raw =
                            downloadBytes(
                                targetUrl,
                                headers,
                                XMLTV_CONNECT_TIMEOUT_MS,
                                XMLTV_READ_TIMEOUT_MS,
                            )
                        val g = parseXmltv(raw, nowMs)
                        if (g.isEmpty() && !g.truncated()) {
                            throw IOException("EPG 节目单为空或格式不受支持")
                        }
                        LoadedGuideBytes(g, raw)
                    },
                )
            }
            val raceDeadlineNs =
                System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(XMLTV_RACE_DEADLINE_MS)
            for (completed in 0 until raceCount) {
                try {
                    val remainingNs = raceDeadlineNs - System.nanoTime()
                    if (remainingNs <= 0L) {
                        if (lastError == null) lastError = IOException("EPG 节目单加载超时")
                        break
                    }
                    val done = ecs.poll(remainingNs, TimeUnit.NANOSECONDS)
                    if (done == null) {
                        if (lastError == null) lastError = IOException("EPG 节目单加载超时")
                        break
                    }
                    val loaded = done.get()
                    if (loaded != null) {
                        writeCache(cacheFile(urlSpec, cacheDir), loaded.raw, nowMs)
                        putMemoryCached(urlSpec, loaded.guide, nowMs)
                        return loaded.guide
                    }
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("EPG 加载已取消", interrupted)
                } catch (err: Exception) {
                    val cause = err.cause ?: err
                    lastError =
                        if (cause is IOException) {
                            cause
                        } else {
                            IOException("EPG 节目单加载失败", cause)
                        }
                }
            }
        } finally {
            for (f in futures) f.cancel(true)
        }
        if (xmlCandidates.size > raceCount) {
            try {
                return refreshSequential(
                    urlSpec,
                    xmlCandidates.subList(raceCount, xmlCandidates.size),
                    headers,
                    cacheDir,
                    nowMs,
                )
            } catch (err: IOException) {
                lastError = err
            }
        }
        if (sawPerChannel) {
            val onDemand = Guide()
            onDemand.markPerChannelOnDemand()
            return onDemand
        }
        throw lastError ?: IOException("EPG 节目单加载失败")
    }

    @Throws(IOException::class)
    private fun refreshSequential(
        urlSpec: String,
        urls: List<String>,
        headers: Map<String, String>?,
        cacheDir: File?,
        nowMs: Long,
    ): Guide {
        var lastError: IOException? = null
        for (candidate in urls) {
            if (isPerChannelEpgUrl(candidate)) {
                val onDemand = Guide()
                onDemand.markPerChannelOnDemand()
                return onDemand
            }
            val normalized =
                try {
                    Cms.normalizeHttp(candidate)
                } catch (invalid: Exception) {
                    lastError = IOException("EPG 节目单地址无效", invalid)
                    continue
                }
            try {
                val raw =
                    downloadBytes(
                        normalized,
                        headers,
                        XMLTV_CONNECT_TIMEOUT_MS,
                        XMLTV_READ_TIMEOUT_MS,
                    )
                val guide = parseXmltv(raw, nowMs)
                if (!guide.isEmpty() || guide.truncated()) {
                    writeCache(cacheFile(urlSpec, cacheDir), raw, nowMs)
                    putMemoryCached(urlSpec, guide, nowMs)
                    return guide
                }
                lastError = IOException("EPG 节目单为空或格式不受支持")
            } catch (err: IOException) {
                lastError = err
            }
        }
        throw lastError ?: IOException("EPG 节目单加载失败")
    }

    private fun cacheFile(url: String?, cacheDir: File?): File? {
        if (cacheDir == null || url.isNullOrBlank()) return null
        val first = KinoScraperTextNormalizer.URL_LIST_SPLIT_PAT.split(url.trim(), 2)[0].trim()
        if (!Cms.isHttp(first) || isPerChannelEpgUrl(first)) return null
        return try {
            val digest =
                MessageDigest.getInstance("SHA-1")
                    .digest(Cms.normalizeHttp(first).toByteArray(StandardCharsets.UTF_8))
            val name = StringBuilder(43)
            for (value in digest) {
                val unsigned = value.toInt() and 0xff
                name.append(Character.forDigit((unsigned ushr 4) and 15, 16))
                name.append(Character.forDigit(unsigned and 15, 16))
            }
            File(File(cacheDir, "live-epg"), "$name.gz")
        } catch (unavailable: NoSuchAlgorithmException) {
            throw IllegalStateException(unavailable)
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    private fun writeCache(file: File?, raw: ByteArray, nowMs: Long) {
        if (file == null) return
        val folder = file.parentFile ?: return
        if (!folder.isDirectory && !folder.mkdirs() && !folder.isDirectory) return
        if (file.exists() && file.lastModified() > nowMs) return
        var temp: File? = null
        try {
            temp = File.createTempFile("epg-", ".tmp", folder)
            FileOutputStream(temp).use { stream ->
                if (isGzip(raw)) {
                    stream.write(raw)
                } else {
                    GZIPOutputStream(stream).use { gzip ->
                        gzip.write(raw)
                        gzip.finish()
                    }
                }
            }
            if (temp.length() > MAX_COMPRESSED_BYTES) return
            temp.setLastModified(nowMs)
            if (!temp.renameTo(file)) {
                if (!file.exists() || file.lastModified() <= nowMs) {
                    if (file.delete()) temp.renameTo(file)
                }
            }
        } catch (_: IOException) {
            // A cache write failure still leaves the freshly parsed guide available.
        } finally {
            if (temp != null && temp.exists()) temp.delete()
            trimCache(folder)
        }
    }

    private fun trimCache(folder: File) {
        val files = folder.listFiles { _, name -> CACHE_NAME.matcher(name).matches() }
        if (files == null || files.size <= MAX_CACHE_FILES) return
        files.sortBy { it.lastModified() }
        for (i in 0 until files.size - MAX_CACHE_FILES) {
            files[i].delete()
        }
    }

    @Throws(IOException::class)
    private fun downloadBytes(
        urlStr: String,
        sourceHeaders: Map<String, String>?,
        connectTimeoutMs: Int = XMLTV_CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = XMLTV_READ_TIMEOUT_MS,
    ): ByteArray {
        Cms.ensureApi23RootTrust()
        var next = URL(urlStr)
        var forceDirect = false
        var strippedCustomHeaders = false
        val headers = LinkedHashMap<String, String>()
        headers["User-Agent"] = Cms.USER_AGENT
        if (sourceHeaders != null) {
            for ((key, value) in sourceHeaders) {
                if (key.equals("User-Agent", ignoreCase = true) ||
                    key.equals("UA", ignoreCase = true)
                ) {
                    headers["User-Agent"] = value
                } else if (key.equals("Referer", ignoreCase = true) ||
                    key.equals("Referrer", ignoreCase = true)
                ) {
                    headers["Referer"] = value
                }
            }
        }
        var hop = 0
        while (hop < 6) {
            if (Thread.currentThread().isInterrupted || RequestScope.current()?.cancelled == true) {
                throw InterruptedIOException("EPG 请求已取消")
            }
            var fallback = !forceDirect && ProxyAddress.hasActiveHttpProxy(next)
            val conn = ProxyAddress.openHttpConnection(next, forceDirect)
            conn.connectTimeout = connectTimeoutMs
            conn.readTimeout = readTimeoutMs
            conn.instanceFollowRedirects = false
            for ((k, v) in headers) {
                if (v.isNotEmpty()) {
                    conn.setRequestProperty(k, v)
                }
            }
            conn.setRequestProperty("Accept-Encoding", "gzip")
            try {
                RequestScope.attach(conn)
                val status = conn.responseCode
                if (fallback && ProxyAddress.shouldRetryDirectAfterStatus(status)) {
                    forceDirect = true
                    continue
                }
                if (status == 403 && !strippedCustomHeaders && hasForeignSourceHeaders(next, headers)) {
                    strippedCustomHeaders = true
                    headers.clear()
                    headers["User-Agent"] = Cms.USER_AGENT
                    continue
                }
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    val loc = conn.getHeaderField("Location")
                        ?: throw IOException("EPG 重定向缺少目标地址")
                    next = URL(next, loc)
                    if (!Cms.isHttp(next.toString())) throw IOException("EPG 重定向地址无效")
                    hop++
                    continue
                }
                if (status < 200 || status >= 300) {
                    fallback = false
                    throw IOException("EPG 请求失败（HTTP $status）")
                }
                BufferedInputStream(conn.inputStream).use { input ->
                    input.mark(4)
                    val b0 = input.read()
                    val b1 = input.read()
                    input.reset()
                    val compressed = (b0 == 31 && b1 == 139) || (b0 == 'P'.code && b1 == 'K'.code)
                    return readBounded(
                        input,
                        if (compressed) MAX_COMPRESSED_BYTES else MAX_XML_BYTES + 1,
                    )
                }
            } catch (error: IOException) {
                if (!fallback || Thread.currentThread().isInterrupted || RequestScope.current()?.cancelled == true) {
                    throw error
                }
                forceDirect = true
            } finally {
                RequestScope.detach(conn)
                conn.disconnect()
            }
        }
        throw IOException("EPG 重定向次数过多")
    }

    private fun hasForeignSourceHeaders(target: URL?, headers: Map<String, String>?): Boolean {
        if (target == null || headers == null) return false
        val host = target.host?.lowercase(Locale.ROOT) ?: ""
        if (host == "127.0.0.1" || host == "localhost" || host == "::1") {
            return false
        }
        val ref = headers["Referer"]
        if (!ref.isNullOrBlank()) {
            try {
                val refHost = URL(ref.trim()).host
                if (refHost == null || !refHost.equals(host, ignoreCase = true)) return true
            } catch (_: Exception) {
                return true
            }
        }
        val ua = headers["User-Agent"]
        return ua != null && ua != Cms.USER_AGENT
    }

    @Throws(IOException::class)
    private fun readBounded(input: InputStream, limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) return out.toByteArray()
            out.write(buffer, 0, count)
        }
        if (limit == MAX_COMPRESSED_BYTES && input.read() != -1) {
            throw IOException("EPG 压缩文件超过大小限制")
        }
        return out.toByteArray()
    }

    private fun isGzip(bytes: ByteArray?): Boolean =
        bytes != null &&
            bytes.size >= 2 &&
            (bytes[0].toInt() and 255) == 31 &&
            (bytes[1].toInt() and 255) == 139

    private fun isZip(bytes: ByteArray?): Boolean =
        bytes != null &&
            bytes.size >= 4 &&
            (bytes[0].toInt() and 255) == 'P'.code &&
            (bytes[1].toInt() and 255) == 'K'.code &&
            (bytes[2].toInt() and 255) == 3 &&
            (bytes[3].toInt() and 255) == 4

    /**
     * Parses plain XMLTV, GZIP-compressed `.xml.gz` (including double-gzipped), `.zip`, or JSON
     * bytes into a [Guide].
     */
    @JvmStatic
    @Throws(IOException::class)
    fun parseXmltv(rawBytes: ByteArray?, nowMs: Long): Guide {
        if (rawBytes == null || rawBytes.isEmpty()) return Guide()
        var payload: ByteArray = rawBytes
        var layer = 0
        while (layer < 2 && isGzip(payload)) {
            GZIPInputStream(ByteArrayInputStream(payload)).use { input ->
                payload = readBounded(input, MAX_XML_BYTES + 1)
            }
            layer++
        }
        if (isZip(payload)) {
            var extracted: ByteArray? = null
            ZipInputStream(ByteArrayInputStream(payload)).use { zis ->
                var entry: ZipEntry? = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory) {
                        val entryName = entry.name?.lowercase(Locale.ROOT) ?: ""
                        val data = readBounded(zis, MAX_XML_BYTES + 1)
                        if (entryName.endsWith(".xml") ||
                            entryName.endsWith(".json") ||
                            extracted == null
                        ) {
                            extracted = data
                            if (entryName.endsWith(".xml")) break
                        }
                    }
                    entry = zis.nextEntry
                }
            }
            extracted?.let { payload = it }
        }
        val truncated = payload.size > MAX_XML_BYTES
        val usableLen = minOf(payload.size, MAX_XML_BYTES)
        var guide = tryParseXmltvNativeUtf8(payload, usableLen, nowMs)
        if (guide == null) {
            val text = decodeXmlBytes(payload, usableLen)
            val firstChar = KinoScraperTextNormalizer.firstNonWhitespaceChar(text)
            guide =
                if (firstChar == '{' || firstChar == '[') {
                    parseMultiChannelJson(text.trim(), nowMs)
                } else {
                    parseXmltvString(text, nowMs)
                }
        }
        guide.truncatedFlag = truncated
        if (truncated) {
            LOGGER.warning("XMLTV programme guide exceeded 20 MiB and was truncated")
        }
        return guide
    }

    private fun tryParseXmltvNativeUtf8(bytes: ByteArray?, length: Int, nowMs: Long): Guide? {
        if (bytes == null || length <= 4) return null
        if (length >= 2) {
            val b0 = bytes[0].toInt() and 0xff
            val b1 = bytes[1].toInt() and 0xff
            if ((b0 == 0xff && b1 == 0xfe) || (b0 == 0xfe && b1 == 0xff)) return null
        }
        var offset = 0
        if (length >= 3 &&
            (bytes[0].toInt() and 0xff) == 0xef &&
            (bytes[1].toInt() and 0xff) == 0xbb &&
            (bytes[2].toInt() and 0xff) == 0xbf
        ) {
            offset = 3
        }
        val bodyLen = length - offset
        if (bodyLen <= 4) return null
        var p = offset
        while (p < length && (bytes[p].toInt() and 0xff) <= ' '.code) p++
        if (p >= length || bytes[p] == '{'.code.toByte() || bytes[p] == '['.code.toByte()) {
            return null
        }
        val headLen = minOf(bodyLen, 256)
        val prolog = String(bytes, offset, headLen, StandardCharsets.ISO_8859_1)
        val em = XML_ENCODING_PATTERN.matcher(prolog)
        if (em.find()) {
            val declared = em.group(1)?.trim().orEmpty()
            if (!declared.equals("utf-8", ignoreCase = true) &&
                !declared.equals("utf8", ignoreCase = true)
            ) {
                return null
            }
        }
        if (!KinoScraperTextNormalizer.isValidUtf8Prefix(bytes, offset, bodyLen, 65536)) {
            return null
        }
        val guide = Guide()
        val defaultTzOffsetMs = TimeZone.getDefault().getOffset(nowMs).toLong()
        val ok =
            KinoXmltvNativeBridge.tryParseXmltvUtf8(
                bytes,
                offset,
                bodyLen,
                nowMs,
                PAST_WINDOW_MS,
                FUTURE_WINDOW_MS,
                defaultTzOffsetMs,
                MAX_PROGRAMS,
                object : KinoXmltvNativeBridge.GuideSink {
                    override fun addAlias(channelId: String, alias: String) {
                        guide.addAlias(channelId, alias)
                    }

                    override fun addDisplayName(channelId: String, displayName: String) {
                        guide.addDisplayName(channelId, displayName)
                    }

                    override fun addProgram(
                        channelId: String,
                        title: String,
                        desc: String,
                        startMs: Long,
                        stopMs: Long,
                    ) {
                        guide.addProgram(channelId, Program(title, desc, startMs, stopMs))
                    }
                },
            )
        if (!ok) return null
        guide.finalizeSort(nowMs)
        return guide
    }

    private fun decodeXmlBytes(bytes: ByteArray?, length: Int): String {
        if (bytes == null || length <= 0) return ""
        if (length >= 2) {
            val b0 = bytes[0].toInt() and 0xff
            val b1 = bytes[1].toInt() and 0xff
            if (b0 == 0xff && b1 == 0xfe) {
                return String(bytes, 2, length - 2, StandardCharsets.UTF_16LE)
            }
            if (b0 == 0xfe && b1 == 0xff) {
                return String(bytes, 2, length - 2, StandardCharsets.UTF_16BE)
            }
        }
        var offset = 0
        if (length >= 3 &&
            (bytes[0].toInt() and 0xff) == 0xef &&
            (bytes[1].toInt() and 0xff) == 0xbb &&
            (bytes[2].toInt() and 0xff) == 0xbf
        ) {
            offset = 3
        }
        val headLen = minOf(length - offset, 256)
        val prolog = String(bytes, offset, headLen, StandardCharsets.ISO_8859_1)
        val em = XML_ENCODING_PATTERN.matcher(prolog)
        if (em.find()) {
            val declared = em.group(1)?.trim().orEmpty()
            if (!declared.equals("utf-8", ignoreCase = true) &&
                !declared.equals("utf8", ignoreCase = true)
            ) {
                try {
                    if (Charset.isSupported(declared)) {
                        return String(bytes, offset, length - offset, Charset.forName(declared))
                    }
                } catch (_: Exception) {
                }
            }
        }
        val bodyLen = length - offset
        if (KinoScraperTextNormalizer.isValidUtf8Prefix(bytes, offset, bodyLen, 65536)) {
            return String(bytes, offset, bodyLen, StandardCharsets.UTF_8)
        }
        for (fallback in FALLBACK_CHARSETS) {
            try {
                if (Charset.isSupported(fallback)) {
                    return String(bytes, offset, bodyLen, Charset.forName(fallback))
                }
            } catch (_: Exception) {
            }
        }
        return String(bytes, offset, bodyLen, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun parseXmltvString(xml: String?, nowMs: Long): Guide {
        val guide = Guide()
        if (xml.isNullOrEmpty()) return guide
        val minStart = nowMs - PAST_WINDOW_MS
        val maxStart = nowMs + FUTURE_WINDOW_MS

        // 1. Parse <channel id="..."> ... <display-name>...</display-name> </channel>
        var pos = 0
        val len = xml.length
        while (pos < len) {
            val chStart = indexOfTag(xml, "<channel", pos)
            if (chStart < 0) break
            val chTagEnd = xml.indexOf('>', chStart)
            if (chTagEnd < 0) break
            val selfClosing = chTagEnd > chStart && xml[chTagEnd - 1] == '/'
            val chHeaderEnd = if (selfClosing) chTagEnd - 1 else chTagEnd
            val id = extractAttrFast(xml, chStart, chHeaderEnd, "id")
            if (selfClosing) {
                if (id.isNotEmpty()) guide.addAlias(id, id)
                pos = chTagEnd + 1
                continue
            }
            val chClose = indexOfCloseTag(xml, "</channel>", chTagEnd)
            if (chClose < 0) break
            if (id.isNotEmpty()) {
                guide.addAlias(id, id)
                val inner = xml.substring(chTagEnd + 1, chClose)
                var dnPos = 0
                while (dnPos < inner.length) {
                    val dnStart = indexOfTag(inner, "<display-name", dnPos)
                    if (dnStart < 0) break
                    val dnOpenEnd = inner.indexOf('>', dnStart)
                    if (dnOpenEnd < 0) break
                    if (dnOpenEnd > dnStart && inner[dnOpenEnd - 1] == '/') {
                        dnPos = dnOpenEnd + 1
                        continue
                    }
                    val dnClose = indexOfCloseTag(inner, "</display-name>", dnOpenEnd)
                    if (dnClose < 0) break
                    val display = unescapeXml(inner.substring(dnOpenEnd + 1, dnClose)).trim()
                    if (display.isNotEmpty()) guide.addDisplayName(id, display)
                    dnPos = dnClose + 15
                }
            }
            pos = chClose + 10
        }

        // 2. Parse <programme start="..." stop="..." channel="..."> <title>...</title> ...
        pos = 0
        var kept = 0
        while (pos < len && kept < MAX_PROGRAMS) {
            val pStart = indexOfTag(xml, "<programme", pos)
            if (pStart < 0) break
            val pTagEnd = xml.indexOf('>', pStart)
            if (pTagEnd < 0) break
            if (pTagEnd > pStart && xml[pTagEnd - 1] == '/') {
                pos = pTagEnd + 1
                continue
            }
            val pClose = indexOfCloseTag(xml, "</programme>", pTagEnd)
            if (pClose < 0) break
            val startMs = parseXmltvTime(extractAttrFast(xml, pStart, pTagEnd, "start"))
            if (startMs > 0L && startMs in minStart..maxStart) {
                val channelId = extractAttrFast(xml, pStart, pTagEnd, "channel")
                if (channelId.isNotEmpty()) {
                    val stopMs = parseXmltvTime(extractAttrFast(xml, pStart, pTagEnd, "stop"))
                    val inner = xml.substring(pTagEnd + 1, pClose)
                    val title = extractFirstElementText(inner, "title")
                    if (title.isNotEmpty()) {
                        val desc = extractFirstElementText(inner, "desc")
                        guide.addProgram(channelId, Program(title, desc, startMs, stopMs))
                        kept++
                    }
                }
            }
            pos = pClose + 12
        }
        guide.finalizeSort(nowMs)
        return guide
    }

    /** Parses a DIYP / TVBox JSON EPG payload for a single channel and date. */
    @JvmStatic
    fun parseDiypJson(
        jsonText: String?,
        fallbackDateYmd: String?,
        tz: TimeZone?,
    ): List<Program> {
        if (jsonText.isNullOrBlank()) return Collections.emptyList()
        val zone = tz ?: TimeZone.getDefault()
        return try {
            val trimmed = jsonText.trim()
            var arr: JSONArray? = null
            var dateYmd = fallbackDateYmd?.trim() ?: ""
            if (trimmed.startsWith("[")) {
                arr = JSONArray(trimmed)
            } else if (trimmed.startsWith("{")) {
                val root = JSONObject(trimmed)
                val jsonDate = root.optString("date", root.optString("day", "")).trim()
                if (jsonDate.isNotEmpty()) dateYmd = jsonDate
                for (key in DIYP_ARRAY_KEYS) {
                    val cand = root.optJSONArray(key)
                    if (cand != null) {
                        arr = cand
                        break
                    }
                }
                if (arr == null) {
                    val nested = root.optJSONObject("data")
                    if (nested != null) {
                        val nestedDate = nested.optString("date", "").trim()
                        if (nestedDate.isNotEmpty()) dateYmd = nestedDate
                        for (key in DIYP_NESTED_KEYS) {
                            val cand = nested.optJSONArray(key)
                            if (cand != null) {
                                arr = cand
                                break
                            }
                        }
                    }
                }
            }
            if (arr == null || arr.length() == 0) {
                Collections.emptyList()
            } else {
                parseJsonProgramArray(arr, dateYmd, zone)
            }
        } catch (_: Exception) {
            Collections.emptyList()
        }
    }

    private fun parseMultiChannelJson(jsonText: String, nowMs: Long): Guide {
        val guide = Guide()
        val zone = TimeZone.getDefault()
        val ymdFmt = YMD_FMT.get() ?: SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        ymdFmt.timeZone = zone
        val todayYmd = ymdFmt.format(Date(if (nowMs > 0L) nowMs else System.currentTimeMillis()))
        try {
            val root = JSONObject(jsonText)
            val singleCh = root.optString("channel_name", root.optString("channel", "")).trim()
            val singleProgs = parseDiypJson(jsonText, todayYmd, zone)
            if (singleProgs.isNotEmpty() && singleCh.isNotEmpty()) {
                guide.mergeChannelPrograms(singleCh, listOf(singleCh), singleProgs)
                return guide
            }
            val keys = root.keys()
            while (keys.hasNext()) {
                val chKey = keys.next()
                val v = root.opt(chKey)
                if (v is JSONArray) {
                    val progs = parseJsonProgramArray(v, todayYmd, zone)
                    if (progs.isNotEmpty()) {
                        guide.mergeChannelPrograms(chKey, listOf(chKey), progs)
                    }
                } else if (v is JSONObject) {
                    val progs = parseDiypJson(v.toString(), todayYmd, zone)
                    if (progs.isNotEmpty()) {
                        guide.mergeChannelPrograms(chKey, listOf(chKey), progs)
                    }
                }
            }
        } catch (_: Exception) {
        }
        return guide
    }

    private fun parseJsonProgramArray(
        arr: JSONArray,
        dateYmd: String,
        zone: TimeZone,
    ): List<Program> {
        val out = ArrayList<Program>(arr.length())
        val baseDayMs = parseYmdMidnight(dateYmd, zone)
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val title =
                item.optString(
                    "title",
                    item.optString(
                        "name",
                        item.optString("program", item.optString("t", "")),
                    ),
                ).trim()
            if (title.isEmpty()) continue
            val desc = item.optString("desc", item.optString("description", "")).trim()
            val startMs = parseJsonTime(item, JSON_START_KEYS, baseDayMs, zone)
            var stopMs = parseJsonTime(item, JSON_STOP_KEYS, baseDayMs, zone)
            if (startMs <= 0L) continue
            if (stopMs > 0L && stopMs < startMs && (startMs - stopMs) <= 24L * 3600L * 1000L) {
                stopMs += 24L * 3600L * 1000L
            }
            out.add(Program(title, desc, startMs, stopMs))
        }
        out.sortWith { a, b -> a.startMs.compareTo(b.startMs) }
        for (i in 0 until out.size - 1) {
            val cur = out[i]
            val next = out[i + 1]
            if (cur.stopMs <= 0L &&
                next.startMs > cur.startMs &&
                next.startMs - cur.startMs <= 24L * 3600L * 1000L
            ) {
                out[i] = Program(cur.title, cur.desc, cur.startMs, next.startMs)
            }
        }
        return out
    }

    private fun parseYmdMidnight(dateYmd: String?, zone: TimeZone): Long {
        val cal = Calendar.getInstance(zone, Locale.ROOT)
        if (dateYmd != null) {
            val m = KinoScraperTextNormalizer.YMD_DATE_PAT.matcher(dateYmd.trim())
            if (m.find()) {
                val y = m.group(1)?.toIntOrNull()
                val mo = m.group(2)?.toIntOrNull()
                val d = m.group(3)?.toIntOrNull()
                if (y != null && mo != null && d != null) {
                    cal.clear()
                    cal.set(y, mo - 1, d, 0, 0, 0)
                    return cal.timeInMillis
                }
            }
        }
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun parseJsonTime(
        item: JSONObject,
        keys: Array<String>,
        baseDayMs: Long,
        zone: TimeZone,
    ): Long {
        for (key in keys) {
            if (!item.has(key) || item.isNull(key)) continue
            val raw = item.opt(key)
            if (raw is Number) {
                val n = raw.toLong()
                if (n > 1_000_000_000_000L) return n
                if (n > 1_000_000_000L) return n * 1000L
            }
            val s = raw.toString().trim()
            if (s.isEmpty()) continue
            if (s.length == 10 && isAllAsciiDigits(s)) return s.toLong() * 1000L
            if (s.length == 13 && isAllAsciiDigits(s)) return s.toLong()
            val hm = HHMM_PATTERN.matcher(s)
            if (hm.matches()) {
                val h = hm.group(1)?.toIntOrNull()
                val m = hm.group(2)?.toIntOrNull()
                if (h != null && m != null) {
                    val sec = hm.group(3)?.toIntOrNull() ?: 0
                    val cal = Calendar.getInstance(zone, Locale.ROOT)
                    cal.timeInMillis = baseDayMs
                    cal.add(Calendar.HOUR_OF_DAY, h)
                    cal.add(Calendar.MINUTE, m)
                    cal.add(Calendar.SECOND, sec)
                    return cal.timeInMillis
                }
            }
            val parsed = parseXmltvTime(s)
            if (parsed > 0L) return parsed
        }
        return 0L
    }

    private fun isAllAsciiDigits(s: String?): Boolean {
        if (s.isNullOrEmpty()) return false
        for (i in s.indices) {
            val c = s[i]
            if (c < '0' || c > '9') return false
        }
        return true
    }

    @JvmStatic
    fun expandPerChannelUrl(
        templateUrl: String?,
        channelQuery: String?,
        dateYmd: String?,
    ): String {
        if (templateUrl.isNullOrBlank()) return ""
        val trimmedQuery = channelQuery?.trim() ?: ""
        val encodedName =
            try {
                URLEncoder.encode(trimmedQuery, "UTF-8")
            } catch (_: Exception) {
                trimmedQuery
            }
        val ymd = dateYmd?.trim() ?: ""
        val compactYmd = ymd.replace("-", "")
        var out =
            templateUrl
                .trim()
                .replace("{name}", encodedName)
                .replace("{NAME}", encodedName)
                .replace("%7Bname%7D", encodedName)
                .replace("%7bname%7d", encodedName)
                .replace("{channel}", encodedName)
                .replace("{tvg-name}", encodedName)
                .replace("{tvg_name}", encodedName)
                .replace("{date:yyyyMMdd}", compactYmd)
                .replace("{date}", ymd)
                .replace("{DATE}", ymd)
                .replace("%7Bdate%7D", ymd)
                .replace("%7bdate%7d", ymd)
                .replace("{day}", ymd)
        if (!out.contains("ch=") && !templateUrl.contains("{")) {
            val sep = if (out.contains("?")) "&" else "?"
            out = out + sep + "ch=" + encodedName + (if (ymd.isEmpty()) "" else "&date=$ymd")
        }
        return out
    }

    @JvmStatic
    fun fetchChannelPrograms(
        templateUrl: String?,
        tvgId: String?,
        tvgName: String?,
        channelName: String?,
        dayMidnightMs: Long,
        headers: Map<String, String>?,
    ): List<Program> {
        if (templateUrl.isNullOrBlank()) return Collections.emptyList()
        val zone = TimeZone.getDefault()
        val fmt = YMD_FMT.get() ?: SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        fmt.timeZone = zone
        val dateYmd =
            fmt.format(Date(if (dayMidnightMs > 0L) dayMidnightMs else System.currentTimeMillis()))
        val canonical =
            LiveQualityPolicy.canonicalChannelName(
                if (!tvgName.isNullOrBlank()) tvgName else channelName,
            )
        val cacheKey = "${templateUrl.trim()}|${compactMatchKey(canonical)}|$dateYmd"
        val now = System.currentTimeMillis()
        synchronized(CHANNEL_CACHE) {
            val hit = CHANNEL_CACHE[cacheKey]
            if (hit != null) {
                val ttl = if (hit.programs.isEmpty()) CHANNEL_NEGATIVE_TTL_MS else CHANNEL_CACHE_TTL_MS
                if (now - hit.fetchedAt < ttl) return hit.programs
            }
        }
        val candidates = LinkedHashSet<String>()
        if (!tvgName.isNullOrBlank()) {
            candidates.add(LiveQualityPolicy.canonicalChannelName(tvgName))
            candidates.add(tvgName.trim())
        }
        if (canonical.isNotEmpty()) {
            candidates.add(canonical)
            if (canonical.startsWith("CCTV-")) {
                candidates.add(canonical.replace("CCTV-", "CCTV"))
            }
            if ((canonical.endsWith("卫视4K") || canonical.endsWith("卫视8K")) &&
                !canonical.startsWith("CCTV")
            ) {
                candidates.add(canonical.substring(0, canonical.length - 2))
            }
        }
        if (!channelName.isNullOrBlank()) {
            candidates.add(channelName.trim())
        }
        if (!tvgId.isNullOrBlank() && !isAllAsciiDigits(tvgId.trim())) {
            candidates.add(tvgId.trim())
        }

        var found: List<Program> = Collections.emptyList()
        var tried = 0
        for (queryName in candidates) {
            if (queryName.trim().isEmpty()) continue
            if (++tried > 3) break
            val reqUrl = expandPerChannelUrl(templateUrl, queryName, dateYmd)
            try {
                val raw =
                    downloadBytes(
                        Cms.normalizeHttp(reqUrl),
                        headers,
                        DIYP_CONNECT_TIMEOUT_MS,
                        DIYP_READ_TIMEOUT_MS,
                    )
                var payload = raw
                var layer = 0
                while (layer < 2 && isGzip(payload)) {
                    GZIPInputStream(ByteArrayInputStream(payload)).use { input ->
                        payload = readBounded(input, 2 * 1024 * 1024)
                    }
                    layer++
                }
                val body = decodeXmlBytes(payload, payload.size).trim()
                val parsed: List<Program> =
                    when {
                        body.startsWith("{") || body.startsWith("[") ->
                            parseDiypJson(body, dateYmd, zone)
                        body.contains("<programme") || body.contains("<PROGRAMME") -> {
                            val xmlGuide = parseXmltvString(body, now)
                            xmlGuide.programsFor(tvgId, tvgName, queryName, now)
                        }
                        else -> Collections.emptyList()
                    }
                if (parsed.isNotEmpty()) {
                    found = parsed
                    break
                }
            } catch (_: SocketTimeoutException) {
                break
            } catch (_: ConnectException) {
                break
            } catch (_: Exception) {
            }
        }
        synchronized(CHANNEL_CACHE) {
            CHANNEL_CACHE[cacheKey] = CachedChannelPrograms(found, now)
        }
        return found
    }

    /** Enriches a parsed catalog's channels with current EPG program names in place. */
    @JvmStatic
    fun applyGuideToCatalog(catalog: LiveCatalog.Catalog?, guide: Guide?, nowMs: Long): Int {
        if (catalog == null || guide == null || guide.isEmpty()) return 0
        var matched = 0
        for (g in catalog.groups) {
            for (ch in g.channels) {
                val existingEpg = ch.options["epg"]
                if (!existingEpg.isNullOrBlank()) continue
                val tvgName = ch.options["tvg-name"]
                val cur = guide.currentProgram(ch.id, tvgName, ch.name, nowMs)
                if (cur != null && cur.title.isNotEmpty()) {
                    ch.options["epg"] = "${cur.title} (${cur.timeRangeLabel()})"
                    matched++
                }
            }
        }
        return matched
    }

    @JvmStatic
    fun parseXmltvTime(raw: String?): Long {
        if (raw == null) return 0L
        val len = raw.length
        var i = 0
        while (i < len && raw[i] <= ' ') i++
        if (len - i < 12) return 0L
        // Zero-allocation fast path for standard XMLTV timestamps like "20261215103000 +0800"
        val year = readAsciiDigits(raw, i, 4)
        if (year < 1900) return parseXmltvTimeFallback(raw)
        i += 4
        if (i < len && (raw[i] == '-' || raw[i] == '/')) i++
        val month = readAsciiDigits(raw, i, 2)
        if (month < 1 || month > 12) return parseXmltvTimeFallback(raw)
        i += 2
        if (i < len && (raw[i] == '-' || raw[i] == '/')) i++
        val day = readAsciiDigits(raw, i, 2)
        if (day < 1 || day > 31) return parseXmltvTimeFallback(raw)
        i += 2
        if (i < len && (raw[i] == 'T' || raw[i] == 't' || raw[i] == ' ')) i++
        val hour = readAsciiDigits(raw, i, 2)
        if (hour < 0 || hour > 24) return parseXmltvTimeFallback(raw)
        i += 2
        if (i < len && raw[i] == ':') i++
        val min = readAsciiDigits(raw, i, 2)
        if (min < 0 || min > 59) return parseXmltvTimeFallback(raw)
        i += 2
        var sec = 0
        if (i < len && raw[i] == ':') i++
        if (i + 2 <= len && isAsciiDigit(raw[i]) && isAsciiDigit(raw[i + 1])) {
            sec = (raw[i] - '0') * 10 + (raw[i + 1] - '0')
            if (sec > 59) return parseXmltvTimeFallback(raw)
            i += 2
        }
        while (i < len && raw[i] <= ' ') i++
        val utcLikeMs =
            daysFromCivil(year, month, day) * 86_400_000L +
                ((hour * 3600L) + (min * 60L) + sec) * 1000L
        if (i >= len) {
            val tz = TimeZone.getDefault()
            return utcLikeMs - tz.getOffset(utcLikeMs - tz.rawOffset)
        }
        val tc = raw[i]
        if (tc == '+' || tc == '-') {
            val sign = if (tc == '+') 1 else -1
            i++
            val tzH = readAsciiDigits(raw, i, 2)
            if (tzH < 0 || tzH > 23) return parseXmltvTimeFallback(raw)
            i += 2
            if (i < len && raw[i] == ':') i++
            val tzM = readAsciiDigits(raw, i, 2)
            if (tzM < 0 || tzM > 59) return parseXmltvTimeFallback(raw)
            val offsetMs = sign * (tzH * 60L + tzM) * 60_000L
            return utcLikeMs - offsetMs
        }
        if (tc == 'Z' ||
            tc == 'z' ||
            raw.regionMatches(i, "UTC", 0, 3, ignoreCase = true) ||
            raw.regionMatches(i, "GMT", 0, 3, ignoreCase = true)
        ) {
            return utcLikeMs
        }
        return parseXmltvTimeFallback(raw)
    }

    private fun isAsciiDigit(c: Char): Boolean = c in '0'..'9'

    private fun readAsciiDigits(s: String, offset: Int, count: Int): Int {
        if (offset < 0 || offset + count > s.length) return -1
        var value = 0
        for (k in 0 until count) {
            val c = s[offset + k]
            if (c < '0' || c > '9') return -1
            value = value * 10 + (c - '0')
        }
        return value
    }

    private fun daysFromCivil(y: Int, m: Int, d: Int): Long {
        val yr = if (m <= 2) y - 1 else y
        val era = (if (yr >= 0) yr else yr - 399) / 400
        val yoe = yr - era * 400
        val doy = (153 * (m + if (m > 2) -3 else 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468L
    }

    private fun parseXmltvTimeFallback(raw: String): Long {
        val m = XMLTV_TIME.matcher(raw.trim())
        if (!m.find()) return 0L
        val year = m.group(1)?.toIntOrNull() ?: return 0L
        val month = (m.group(2)?.toIntOrNull() ?: return 0L) - 1
        val day = m.group(3)?.toIntOrNull() ?: return 0L
        val hour = m.group(4)?.toIntOrNull() ?: return 0L
        val min = m.group(5)?.toIntOrNull() ?: return 0L
        val sec = m.group(6)?.toIntOrNull() ?: 0
        val tzToken = m.group(7)
        val tz: TimeZone =
            if (!tzToken.isNullOrEmpty()) {
                if (tzToken.equals("Z", ignoreCase = true) ||
                    tzToken.equals("UTC", ignoreCase = true) ||
                    tzToken.equals("GMT", ignoreCase = true)
                ) {
                    TimeZone.getTimeZone("GMT+00:00")
                } else {
                    TimeZone.getTimeZone("GMT${m.group(8)}${m.group(9)}:${m.group(10)}")
                }
            } else {
                TimeZone.getDefault()
            }
        val cal = Calendar.getInstance(tz, Locale.ROOT)
        cal.clear()
        cal.set(year, month, day, hour, min, sec)
        return cal.timeInMillis
    }

    /** Checks whether a live channel declares IPTV catchup/replay support. */
    @JvmStatic
    fun supportsCatchup(channel: LiveCatalog.Channel?): Boolean =
        KinoLiveEpgKeyAndCatchupSupport.supportsCatchup(channel)

    @JvmStatic
    fun catchupDays(channel: LiveCatalog.Channel?): Int =
        KinoLiveEpgKeyAndCatchupSupport.catchupDays(channel)

    @JvmStatic
    fun buildCatchupUrl(
        liveStreamUrl: String?,
        catchupMode: String?,
        catchupSource: String?,
        startMs: Long,
        stopMs: Long,
        tz: TimeZone?,
    ): String =
        KinoLiveEpgKeyAndCatchupSupport.buildCatchupUrl(
            liveStreamUrl,
            catchupMode,
            catchupSource,
            startMs,
            stopMs,
            tz,
        )

    @JvmStatic
    fun optionIgnoreCase(map: Map<String, String>?, key: String?): String =
        KinoLiveEpgKeyAndCatchupSupport.optionIgnoreCase(map, key)

    private fun indexOfTag(xml: String, tagPrefix: String, from: Int): Int {
        val len = xml.length
        val prefixLen = tagPrefix.length
        var idx = xml.indexOf('<', from)
        while (idx >= 0 && idx + prefixLen < len) {
            if (xml.regionMatches(idx, tagPrefix, 0, prefixLen, ignoreCase = true)) {
                val c = xml[idx + prefixLen]
                if (c == ' ' || c == '>' || c == '/' || c == '\t' || c == '\r' || c == '\n') {
                    return idx
                }
            }
            idx = xml.indexOf('<', idx + 1)
        }
        return -1
    }

    private fun indexOfCloseTag(xml: String, closeTag: String, from: Int): Int {
        val len = xml.length
        val closeLen = closeTag.length
        var idx = xml.indexOf('<', from)
        while (idx >= 0 && idx + closeLen <= len) {
            if (xml.regionMatches(idx, closeTag, 0, closeLen, ignoreCase = true)) {
                return idx
            }
            idx = xml.indexOf('<', idx + 1)
        }
        return -1
    }

    private fun extractAttrFast(xml: String, tagStart: Int, tagEnd: Int, name: String): String {
        val nameLen = name.length
        var i = tagStart
        while (i < tagEnd && xml[i] != ' ' && xml[i] != '\t' && xml[i] != '\r' && xml[i] != '\n') {
            i++
        }
        while (i < tagEnd) {
            while (i < tagEnd && xml[i] <= ' ') i++
            if (i >= tagEnd) break
            val keyStart = i
            while (i < tagEnd) {
                val c = xml[i]
                if (c == '=' || c <= ' ') break
                i++
            }
            val keyLen = i - keyStart
            while (i < tagEnd && xml[i] <= ' ') i++
            if (i >= tagEnd || xml[i] != '=') continue
            i++
            while (i < tagEnd && xml[i] <= ' ') i++
            if (i >= tagEnd) break
            val quote = xml[i]
            if (quote != '"' && quote != '\'') {
                while (i < tagEnd && xml[i] > ' ') i++
                continue
            }
            val valStart = ++i
            val valEnd = xml.indexOf(quote, valStart)
            if (valEnd < 0 || valEnd > tagEnd) break
            if (keyLen == nameLen && xml.regionMatches(keyStart, name, 0, nameLen, ignoreCase = true)) {
                val raw = xml.substring(valStart, valEnd)
                return if (raw.indexOf('&') >= 0) unescapeXml(raw).trim() else raw.trim()
            }
            i = valEnd + 1
        }
        return ""
    }

    private fun extractFirstElementText(xmlFragment: String, tagName: String): String {
        val start = indexOfTag(xmlFragment, "<$tagName", 0)
        if (start < 0) return ""
        val openEnd = xmlFragment.indexOf('>', start)
        if (openEnd < 0 || (openEnd > start && xmlFragment[openEnd - 1] == '/')) return ""
        val close = indexOfCloseTag(xmlFragment, "</$tagName>", openEnd)
        if (close < 0) return ""
        return unescapeXml(xmlFragment.substring(openEnd + 1, close)).trim()
    }

    private fun unescapeXml(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        val s = raw.trim()
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            return s.substring(9, s.length - 3)
        }
        var decoded =
            s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
        if (decoded.contains("&#")) {
            val nm = NUMERIC_ENTITY.matcher(decoded)
            val sb = StringBuffer(decoded.length)
            while (nm.find()) {
                val spec = nm.group(1)
                var replaced = false
                if (spec != null) {
                    try {
                        val cp =
                            if (spec.startsWith("x") || spec.startsWith("X")) {
                                spec.substring(1).toInt(16)
                            } else {
                                spec.toInt(10)
                            }
                        if (Character.isValidCodePoint(cp)) {
                            nm.appendReplacement(
                                sb,
                                Matcher.quoteReplacement(String(Character.toChars(cp))),
                            )
                            replaced = true
                        }
                    } catch (_: Exception) {
                    }
                }
                if (!replaced) {
                    nm.appendReplacement(sb, Matcher.quoteReplacement(nm.group(0)))
                }
            }
            nm.appendTail(sb)
            decoded = sb.toString()
        }
        return decoded
    }
}
