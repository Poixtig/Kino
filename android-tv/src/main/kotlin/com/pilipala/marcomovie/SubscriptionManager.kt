// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.source.Warehouse
import java.io.IOException
import java.net.URL
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM subscription auto-update scheduler and multi-source auto-grouping merger.
 */
object SubscriptionManager {
    private val RX_SUB_INDEX_SUFFIX: Pattern = Pattern.compile("\\s*（订阅\\s*\\d+）$")
    private val RX_SOURCE_COUNT_SUFFIX: Pattern = Pattern.compile("\\s*·\\s*\\d+\\s*个片源$")
    private val RX_IPV4: Pattern = Pattern.compile("\\d+\\.\\d+\\.\\d+\\.\\d+")
    private val RX_CONFIG_EXT: Pattern = Pattern.compile("\\.(?:json|txt|js|py|m3u8?)$")

    const val AUTO_UPDATE_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
    const val META_MULTI_SOURCES: String = "_marco_multi_sources"
    const val MULTI_ORIGIN_PREFIX: String = "marco-multi://"
    const val MAX_BATCH_SOURCES: Int = 64
    const val MAX_TRANSFER_LENGTH: Int = 16384

    private val GENERIC_HOSTS: Set<String> = Collections.unmodifiableSet(
        hashSetOf(
            "raw.githubusercontent.com",
            "github.com",
            "gist.githubusercontent.com",
            "cdn.jsdelivr.net",
            "fastly.jsdelivr.net",
            "ghproxy.com",
            "mirror.ghproxy.com",
            "gh-proxy.com",
            "gitee.com",
            "gitlab.com",
            "pastebin.com",
            "localhost",
            "127.0.0.1"
        )
    )

    class ImportSpec(name: String?, url: String?) {
        @JvmField val name: String = name?.trim() ?: ""
        @JvmField val url: String = url?.trim() ?: ""
    }

    class SourceBundle(groupName: String?, origin: String?, raw: String?, updated: Long) {
        @JvmField val groupName: String = groupName?.trim() ?: ""
        @JvmField val origin: String = origin?.trim() ?: ""
        @JvmField val raw: String = raw ?: ""
        @JvmField val updated: Long = max(1L, updated)
    }

    class MultiSourceMeta(name: String?, url: String?, updated: Long) {
        @JvmField val name: String = name?.trim() ?: ""
        @JvmField val url: String = url?.trim() ?: ""
        @JvmField val updated: Long = max(1L, updated)
    }

    class MergedResult(
        @JvmField val config: Cms.Config,
        @JvmField val rawJson: String,
        @JvmField val origin: String,
        groupNames: List<String>,
        @JvmField val sourceCount: Int
    ) {
        @JvmField val groupNames: List<String> = Collections.unmodifiableList(ArrayList(groupNames))
    }

    class RefreshSummary(
        @JvmField val checkedCount: Int,
        @JvmField val updatedCount: Int,
        @JvmField val failedCount: Int,
        @JvmField val activeChanged: Boolean,
        updatedActiveRaw: String?,
        updatedActiveOrigin: String?,
        updatedNames: List<String>
    ) {
        @JvmField val updatedActiveRaw: String = updatedActiveRaw ?: ""
        @JvmField val updatedActiveOrigin: String = updatedActiveOrigin ?: ""
        @JvmField val updatedNames: List<String> = Collections.unmodifiableList(ArrayList(updatedNames))
    }

    fun interface Fetcher {
        @Throws(Exception::class)
        fun fetch(url: String): String?
    }

    private class ParsedBundle(
        val bundle: SourceBundle,
        val parsed: Cms.Config,
        val rawRoot: JSONObject,
        val groupName: String,
        val effectiveOrigin: String
    )

    private class RefreshCandidate(
        val url: String,
        name: String?,
        selected: String?,
        previousDigest: String?,
        val lastUpdated: Long
    ) {
        val name: String = name ?: ""
        val selected: String = selected ?: ""
        val previousDigest: String = previousDigest ?: ""
    }

    @JvmStatic
    fun isMergedOrigin(origin: String?): Boolean =
        origin != null && origin.trim().startsWith(MULTI_ORIGIN_PREFIX)

    @JvmStatic
    fun isDueForDailyUpdate(lastUpdatedMs: Long, nowMs: Long): Boolean {
        if (lastUpdatedMs <= 0L) return true
        if (nowMs < lastUpdatedMs) return false
        return (nowMs - lastUpdatedMs) >= AUTO_UPDATE_INTERVAL_MS
    }

    @JvmStatic
    @Throws(IOException::class)
    fun parseImportSpecsStrict(rawInput: String?): List<ImportSpec> {
        if (rawInput == null) throw IOException("请输入有效的 HTTP 或 HTTPS 配置地址")
        val trimmedAll = rawInput.trim()
        if (trimmedAll.isEmpty() || trimmedAll.length > MAX_TRANSFER_LENGTH) {
            throw IOException("配置地址为空或超出长度限制")
        }
        val normalizedNewlines = trimmedAll.replace("\r\n", "\n").replace('\r', '\n')
        val rawLines = normalizedNewlines.split('\n')
        val out = ArrayList<ImportSpec>()
        val seenUrls = LinkedHashSet<String>()
        for (rawLine in rawLines) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val segments = splitInlineUrls(line)
            for (segment in segments) {
                val spec = parseSingleSpecLine(segment)
                    ?: throw IOException("请输入有效的 HTTP 或 HTTPS 配置地址")
                if (seenUrls.add(spec.url)) {
                    if (out.size >= MAX_BATCH_SOURCES) {
                        throw IOException("单次最多同时导入 $MAX_BATCH_SOURCES 个订阅源")
                    }
                    out.add(spec)
                }
            }
        }
        if (out.isEmpty()) {
            throw IOException("请输入有效的 HTTP 或 HTTPS 配置地址")
        }
        return out
    }

    @JvmStatic
    @Throws(IOException::class)
    fun validateTransferAddressInput(rawInput: String?): String {
        val specs = parseImportSpecsStrict(rawInput)
        if (specs.size == 1 && specs[0].name.isEmpty()) {
            val only = specs[0].url
            if (only.length > 8192) throw IOException("地址过长")
            return only
        }
        val sb = StringBuilder()
        for (i in specs.indices) {
            val spec = specs[i]
            if (i > 0) sb.append('\n')
            if (spec.name.isNotEmpty()) {
                sb.append(spec.name).append(',')
            }
            sb.append(spec.url)
        }
        val result = sb.toString()
        if (result.length > MAX_TRANSFER_LENGTH) throw IOException("地址过长")
        return result
    }

    private fun splitInlineUrls(line: String): List<String> {
        val parts = ArrayList<String>()
        var start = 0
        val len = line.length
        for (i in 0 until len) {
            val c = line[i]
            if (c == ';' || c == '；') {
                val rest = line.substring(i + 1).trim().lowercase(Locale.ROOT)
                if (rest.startsWith("http://") || rest.startsWith("https://")) {
                    val piece = line.substring(start, i).trim()
                    if (piece.isNotEmpty()) parts.add(piece)
                    start = i + 1
                }
            }
        }
        val tail = line.substring(start).trim()
        if (tail.isNotEmpty()) parts.add(tail)
        return parts
    }

    private fun parseSingleSpecLine(line: String?): ImportSpec? {
        if (line == null) return null
        val trimmed = line.trim()
        if (trimmed.isEmpty() || containsControlChars(trimmed)) return null
        val httpIdx = findHttpStart(trimmed)
        if (httpIdx < 0) return null
        var label = stripLabelDelimiters(trimmed.substring(0, httpIdx).trim())
        if (label.length > 28) label = label.substring(0, 28).trim()
        val urlPart = trimmed.substring(httpIdx).trim()
        if (urlPart.length > 8192 || urlPart.indexOf(' ') >= 0 || urlPart.indexOf('\t') >= 0) {
            return null
        }
        return try {
            val parsed = URL(urlPart)
            val proto = parsed.protocol
            val host = parsed.host
            if ((proto != "http" && proto != "https") || host.isNullOrBlank()) {
                null
            } else {
                ImportSpec(label, urlPart)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findHttpStart(line: String): Int {
        val lower = line.lowercase(Locale.ROOT)
        val idxHttps = lower.indexOf("https://")
        val idxHttp = lower.indexOf("http://")
        if (idxHttps < 0) return idxHttp
        if (idxHttp < 0) return idxHttps
        return min(idxHttps, idxHttp)
    }

    private fun containsControlChars(s: String): Boolean {
        for (i in s.indices) {
            val c = s[i]
            if (c.code < 0x20 || c.code == 0x7f) return true
        }
        return false
    }

    private fun stripLabelDelimiters(label: String?): String {
        if (label.isNullOrEmpty()) return ""
        var end = label.length
        while (end > 0) {
            val c = label[end - 1]
            if (c == ',' || c == '，' || c == '|' || c == ':' || c == '：' ||
                c == '=' || c == '-' || Character.isWhitespace(c)
            ) {
                end--
            } else {
                break
            }
        }
        var start = 0
        while (start < end) {
            val c = label[start]
            if (c == '[' || c == '【' || Character.isWhitespace(c)) start++ else break
        }
        while (end > start) {
            val c = label[end - 1]
            if (c == ']' || c == '】' || Character.isWhitespace(c)) end-- else break
        }
        return label.substring(start, end).trim()
    }

    @JvmStatic
    fun cleanSubscriptionLabel(raw: String?): String {
        if (raw == null) return ""
        var s = raw.trim()
        s = RX_SUB_INDEX_SUFFIX.matcher(s).replaceFirst("")
        s = RX_SOURCE_COUNT_SUFFIX.matcher(s).replaceFirst("")
        s = s.trim()
        if (s.length > 24) s = s.substring(0, 24).trim()
        return s
    }

    @JvmStatic
    fun deriveGroupName(
        preferredName: String?,
        origin: String?,
        parsed: Cms.Config?,
        fallbackIndex: Int,
        usedNames: MutableSet<String>?
    ): String {
        var candidate = cleanSubscriptionLabel(preferredName)
        if (candidate.isEmpty() || candidate == "我的订阅" || candidate == "默认分组") {
            candidate = inferNameFromOrigin(origin)
        }
        if (candidate.isEmpty() && parsed != null && parsed.sites.isNotEmpty()) {
            candidate = inferNameFromSites(parsed.sites)
        }
        if (candidate.isEmpty()) {
            candidate = "订阅源 ${max(1, fallbackIndex)}"
        }
        if (candidate.length > 24) {
            candidate = candidate.substring(0, 24).trim()
        }
        if (usedNames == null) return candidate
        var unique = candidate
        var suffix = 2
        while (usedNames.contains(unique)) {
            unique = "$candidate ${suffix++}"
        }
        usedNames.add(unique)
        return unique
    }

    private fun inferNameFromOrigin(origin: String?): String {
        if (origin.isNullOrBlank() || !Cms.isHttp(origin)) return ""
        return try {
            val u = URL(origin.trim())
            var host = u.host?.lowercase(Locale.ROOT) ?: ""
            if (host.startsWith("www.")) host = host.substring(4)
            val path = u.path ?: ""
            val pathLabel = extractReadablePathToken(path)
            val genericHost =
                host.isEmpty() || GENERIC_HOSTS.contains(host) || RX_IPV4.matcher(host).matches()
            if (!genericHost) {
                if (pathLabel.isNotEmpty() && pathLabel.length <= 14) "$host/$pathLabel" else host
            } else {
                pathLabel.ifEmpty { host }
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun extractReadablePathToken(path: String?): String {
        if (path.isNullOrEmpty()) return ""
        val segs = path.split('/')
        for (i in segs.size - 1 downTo 0) {
            val seg = segs[i].trim()
            if (seg.isEmpty()) continue
            val stem = RX_CONFIG_EXT.matcher(seg).replaceFirst("")
            val lower = stem.lowercase(Locale.ROOT)
            if (lower.isEmpty() || lower == "api" || lower == "config" || lower == "tv" ||
                lower == "tvbox" || lower == "index" || lower == "main" || lower == "master" ||
                lower == "raw" || lower == "json" || lower == "vod"
            ) {
                continue
            }
            return stem
        }
        return ""
    }

    private fun inferNameFromSites(sites: List<Cms.Site>?): String {
        if (sites.isNullOrEmpty()) return ""
        for (s in sites) {
            val n = s.name?.trim() ?: continue
            if (n.isEmpty()) continue
            if (n.contains("豆瓣") || n.contains("配置中心") || n.contains("我的云盘") ||
                n.contains("我的网盘") || n.contains("推送")
            ) {
                continue
            }
            return n
        }
        return sites[0].name?.trim() ?: ""
    }

    @JvmStatic
    fun readMultiSourceMeta(rawJson: String?): List<MultiSourceMeta> {
        if (rawJson.isNullOrBlank()) return Collections.emptyList()
        return try {
            val clean = Cms.withoutComments(rawJson).trim()
            if (!clean.startsWith("{")) return Collections.emptyList()
            val root = JSONObject(clean)
            val arr = root.optJSONArray(META_MULTI_SOURCES)
            if (arr == null || arr.length() == 0) return Collections.emptyList()
            val out = ArrayList<MultiSourceMeta>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val url = item.optString("url", "").trim()
                val name = item.optString("name", "").trim()
                val updated = max(1L, item.optLong("updated", 1L))
                if (url.isNotEmpty() || name.isNotEmpty()) {
                    out.add(MultiSourceMeta(name, url, updated))
                }
            }
            out
        } catch (_: Exception) {
            Collections.emptyList()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun mergeSources(bundles: List<SourceBundle>?): MergedResult {
        if (bundles.isNullOrEmpty()) throw IOException("没有可合并的订阅源")
        val parsedBundles = ArrayList<ParsedBundle>()
        val usedGroups = LinkedHashSet<String>()
        for (i in bundles.indices) {
            val b = bundles[i]
            if (b.raw.isBlank()) continue
            val parsed = Cms.parseConfig(b.raw, b.origin)
            val effectiveOrigin = b.origin.ifEmpty { parsed.origin.orEmpty() }
            val groupName = deriveGroupName(b.groupName, effectiveOrigin, parsed, i + 1, usedGroups)
            val rawRoot = parseRootObjectOrEmpty(parsed.raw)
            parsedBundles.add(ParsedBundle(b, parsed, rawRoot, groupName, effectiveOrigin))
        }
        if (parsedBundles.isEmpty()) throw IOException("没有解析到有效的订阅源")

        val mergedSites = JSONArray()
        val mergedParses = JSONArray()
        val mergedRules = JSONArray()
        val mergedAds = JSONArray()
        val mergedLives = JSONArray()
        val mergedDepots = JSONArray()
        val metaArray = JSONArray()
        val groupNames = ArrayList<String>()
        val usedSiteKeys = HashSet<String>()
        val seenParseUrls = HashSet<String>()
        val seenAds = HashSet<String>()
        val seenDepotUrls = HashSet<String>()
        var firstSpider = ""
        val identityMaterial = StringBuilder()

        for (bIdx in parsedBundles.indices) {
            val pb = parsedBundles[bIdx]
            val bundleAlreadyMerged = readMultiSourceMeta(pb.bundle.raw).size >= 2
            if (!groupNames.contains(pb.groupName)) groupNames.add(pb.groupName)
            if (firstSpider.isEmpty() && !pb.parsed.spider.isNullOrEmpty()) {
                firstSpider = pb.parsed.spider
            }
            val originTag = pb.effectiveOrigin.ifEmpty { "local:${pb.groupName}:$bIdx" }
            identityMaterial.append(originTag).append('\n')
            val bundleShortHash = ConfigLibrary.hash(originTag).substring(0, 6)

            metaArray.put(
                JSONObject()
                    .put("name", pb.groupName)
                    .put("url", pb.effectiveOrigin)
                    .put("updated", pb.bundle.updated)
            )

            val rawSites = extractRawSitesArray(pb.rawRoot)
            val nonNullRawSites = ArrayList<JSONObject>()
            if (rawSites != null) {
                for (r in 0 until rawSites.length()) {
                    val obj = rawSites.optJSONObject(r)
                    if (obj != null) nonNullRawSites.add(obj)
                }
            }
            for (sIdx in pb.parsed.sites.indices) {
                val site = pb.parsed.sites[sIdx]
                val rawSite = if (sIdx < nonNullRawSites.size) nonNullRawSites[sIdx] else null
                val copy = copyJsonObject(rawSite)
                var uniqueKey = site.key
                if (!usedSiteKeys.add(uniqueKey)) {
                    uniqueKey = "${site.key}__$bundleShortHash"
                    var dup = 2
                    while (!usedSiteKeys.add(uniqueKey)) {
                        uniqueKey = "${site.key}__${bundleShortHash}_${dup++}"
                    }
                }
                val trimmedGroup = site.group?.trim() ?: ""
                val resolvedGroup =
                    if (bundleAlreadyMerged && trimmedGroup.isNotEmpty() && trimmedGroup != "默认分组") {
                        trimmedGroup
                    } else {
                        pb.groupName
                    }
                if (!groupNames.contains(resolvedGroup)) groupNames.add(resolvedGroup)
                copy.put("key", uniqueKey)
                copy.put("name", site.name)
                copy.put("group", resolvedGroup)
                copy.put("type", site.type)
                copy.put("api", site.api)
                copy.put("searchable", if (site.searchable) 1 else 0)
                val effectiveJar =
                    if (!site.jar.isNullOrEmpty()) site.jar else (pb.parsed.spider ?: "")
                if (effectiveJar.isNotEmpty()) copy.put("jar", effectiveJar)
                if (!site.playUrl.isNullOrEmpty()) copy.put("playUrl", site.playUrl)
                if (site.ext != null) copy.put("ext", site.ext)
                mergedSites.put(copy)
            }

            val depots = pb.parsed.depots
            if (depots != null && depots.length() > 0) {
                for (d in 0 until depots.length()) {
                    val dep = depots.optJSONObject(d) ?: continue
                    val depUrl = dep.optString("url", "").trim()
                    if (depUrl.isNotEmpty() && seenDepotUrls.add(depUrl)) {
                        mergedDepots.put(copyJsonObject(dep))
                    }
                }
            }

            val rawParses = pb.rawRoot.optJSONArray("parses")
            if (rawParses != null) {
                var i = 0
                while (i < rawParses.length() && mergedParses.length() < 100) {
                    val p = rawParses.optJSONObject(i)
                    i++
                    if (p == null) continue
                    val pUrl = p.optString("url", "").trim()
                    if (pUrl.isNotEmpty() && seenParseUrls.add(pUrl)) {
                        mergedParses.put(copyJsonObject(p))
                    }
                }
            }

            val rawRules = pb.rawRoot.optJSONArray("rules")
            if (rawRules != null) {
                var i = 0
                while (i < rawRules.length() && mergedRules.length() < 200) {
                    val r = rawRules.optJSONObject(i)
                    i++
                    if (r != null) mergedRules.put(copyJsonObject(r))
                }
            }

            val rawAds = pb.rawRoot.optJSONArray("ads")
            if (rawAds != null) {
                for (i in 0 until rawAds.length()) {
                    val ad = rawAds.optString(i, "").trim()
                    if (ad.isNotEmpty() && seenAds.add(ad)) mergedAds.put(ad)
                }
            }

            LiveCatalog.appendSubscriptionFeeds(
                mergedLives,
                pb.rawRoot.opt("lives"),
                pb.groupName,
                pb.effectiveOrigin,
                pb.parsed.spider
            )
        }

        val mergedRoot = JSONObject()
        if (firstSpider.isNotEmpty()) mergedRoot.put("spider", firstSpider)
        mergedRoot.put("sites", mergedSites)
        if (mergedParses.length() > 0) mergedRoot.put("parses", mergedParses)
        if (mergedRules.length() > 0) mergedRoot.put("rules", mergedRules)
        if (mergedAds.length() > 0) mergedRoot.put("ads", mergedAds)
        if (mergedLives.length() > 0) mergedRoot.put("lives", mergedLives)
        if (mergedDepots.length() > 0) mergedRoot.put(Warehouse.DEPOTS, mergedDepots)
        mergedRoot.put(META_MULTI_SOURCES, metaArray)

        val multiOrigin =
            if (parsedBundles.size == 1 && parsedBundles[0].effectiveOrigin.isNotEmpty()) {
                parsedBundles[0].effectiveOrigin
            } else {
                MULTI_ORIGIN_PREFIX + ConfigLibrary.hash(identityMaterial.toString()).substring(0, 16)
            }
        val mergedRaw = mergedRoot.toString()
        val verified = Cms.parseConfig(mergedRaw, multiOrigin)
        return MergedResult(verified, mergedRaw, multiOrigin, groupNames, parsedBundles.size)
    }

    private fun parseRootObjectOrEmpty(raw: String?): JSONObject {
        try {
            val clean = Cms.withoutComments(raw).trim()
            if (clean.startsWith("[")) return JSONObject().put("sites", JSONArray(clean))
            if (clean.startsWith("{")) return JSONObject(clean)
        } catch (_: Exception) {
        }
        return JSONObject()
    }

    private fun extractRawSitesArray(root: JSONObject?): JSONArray? {
        if (root == null) return null
        val sites = root.optJSONArray("sites")
        if (sites != null && sites.length() > 0) return sites
        if (root.has("api") && root.optString("api", "").trim().isNotEmpty()) {
            return JSONArray().put(root)
        }
        return null
    }

    private fun copyJsonObject(source: JSONObject?): JSONObject {
        if (source == null) return JSONObject()
        return try {
            JSONObject(source.toString())
        } catch (_: Exception) {
            val out = JSONObject()
            val keys = source.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                try {
                    out.put(k, source.opt(k))
                } catch (_: Exception) {
                }
            }
            out
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun refreshDueSubscriptions(
        library: ConfigLibrary?,
        activeOrigin: String?,
        activeRaw: String?,
        nowMs: Long,
        force: Boolean,
        fetcher: Fetcher?
    ): RefreshSummary {
        if (library == null || fetcher == null) {
            return RefreshSummary(0, 0, 0, false, "", "", Collections.emptyList())
        }
        val entries = library.entries()
        val byOrigin = LinkedHashMap<String, ConfigLibrary.Entry>()
        for (e in entries) {
            if (e != null && Cms.isHttp(e.origin)) {
                byOrigin[e.origin.trim()] = e
            }
        }

        val activeMembers = readMultiSourceMeta(activeRaw)
        val candidates = LinkedHashMap<String, RefreshCandidate>()
        for (e in byOrigin.values) {
            val orig = e.origin.trim()
            candidates[orig] = RefreshCandidate(orig, e.name, e.selected, e.digest, e.updated)
        }
        for (m in activeMembers) {
            if (!Cms.isHttp(m.url)) continue
            if (!candidates.containsKey(m.url)) {
                candidates[m.url] = RefreshCandidate(m.url, m.name, "", "", m.updated)
            }
        }
        val cleanActiveOrigin = activeOrigin?.trim() ?: ""
        if (Cms.isHttp(cleanActiveOrigin) && !candidates.containsKey(cleanActiveOrigin)) {
            val activeDigest =
                if (!activeRaw.isNullOrEmpty()) ConfigLibrary.hash(activeRaw) else ""
            candidates[cleanActiveOrigin] =
                RefreshCandidate(cleanActiveOrigin, "", "", activeDigest, 0L)
        }

        var checked = 0
        var updated = 0
        var failed = 0
        val updatedNames = ArrayList<String>()
        val refreshedRawByUrl = HashMap<String, String>()
        val changedUrls = HashSet<String>()

        for (c in candidates.values) {
            if (!force && !isDueForDailyUpdate(c.lastUpdated, nowMs)) continue
            checked++
            try {
                val fetched = fetcher.fetch(c.url)
                val parsed = Cms.parseConfig(fetched, c.url)
                val validRaw = parsed.raw
                val newDigest = ConfigLibrary.hash(validRaw)
                val saveName = c.name.ifEmpty { defaultConfigName(parsed) }
                library.remember(validRaw, c.url, saveName, c.selected, nowMs)
                refreshedRawByUrl[c.url] = validRaw
                if (newDigest != c.previousDigest) {
                    updated++
                    changedUrls.add(c.url)
                    updatedNames.add(cleanSubscriptionLabel(saveName))
                }
            } catch (_: Throwable) {
                failed++
            }
        }

        var activeChanged = false
        var nextActiveRaw = ""
        var nextActiveOrigin = cleanActiveOrigin

        if (activeMembers.isNotEmpty()) {
            val anyMemberChanged = activeMembers.any { changedUrls.contains(it.url) }
            if (anyMemberChanged) {
                val refreshedEntries = library.entries()
                val latestByOrigin = HashMap<String, ConfigLibrary.Entry>()
                for (e in refreshedEntries) {
                    if (e != null && !e.origin.isNullOrEmpty()) {
                        latestByOrigin[e.origin.trim()] = e
                    }
                }
                val rebuildBundles = ArrayList<SourceBundle>()
                for (m in activeMembers) {
                    var raw = refreshedRawByUrl[m.url]
                    var stamp = if (changedUrls.contains(m.url)) nowMs else m.updated
                    if (raw == null) {
                        val saved = latestByOrigin[m.url]
                        if (saved != null) {
                            try {
                                raw = library.raw(saved)
                                stamp = saved.updated
                            } catch (_: Exception) {
                            }
                        }
                    }
                    if (!raw.isNullOrBlank()) {
                        rebuildBundles.add(SourceBundle(m.name, m.url, raw, stamp))
                    }
                }
                if (rebuildBundles.isNotEmpty()) {
                    val rebuilt = mergeSources(rebuildBundles)
                    activeChanged = true
                    nextActiveRaw = rebuilt.rawJson
                    nextActiveOrigin = rebuilt.origin
                    library.remember(
                        rebuilt.rawJson,
                        rebuilt.origin,
                        mergedSubscriptionName(rebuilt.groupNames),
                        "",
                        nowMs
                    )
                }
            }
        } else if (Cms.isHttp(cleanActiveOrigin) && changedUrls.contains(cleanActiveOrigin)) {
            val newRaw = refreshedRawByUrl[cleanActiveOrigin]
            if (!newRaw.isNullOrEmpty()) {
                activeChanged = true
                nextActiveRaw = newRaw
                nextActiveOrigin = cleanActiveOrigin
            }
        }

        return RefreshSummary(
            checked,
            updated,
            failed,
            activeChanged,
            nextActiveRaw,
            nextActiveOrigin,
            updatedNames
        )
    }

    @JvmStatic
    fun defaultConfigName(config: Cms.Config?): String {
        if (config == null || config.sites.isEmpty()) return "我的订阅"
        return config.sites[0].name +
            if (config.sites.size > 1) " · ${config.sites.size} 个片源" else ""
    }

    @JvmStatic
    fun mergedSubscriptionName(groupNames: List<String>?): String {
        if (groupNames.isNullOrEmpty()) return "多源合集"
        if (groupNames.size == 1) return groupNames[0]
        val sb = StringBuilder()
        val limit = min(2, groupNames.size)
        for (i in 0 until limit) {
            if (i > 0) sb.append(" + ")
            sb.append(groupNames[i])
        }
        if (groupNames.size > limit) {
            sb.append(" 等 ").append(groupNames.size).append(" 源")
        }
        return sb.toString()
    }
}
