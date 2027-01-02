/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.poixtig.kino

import com.poixtig.kino.source.Json
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONObject

/**
 * JSON & XML CMS category, video, play-line, and listing parser extracted from [Cms].
 * Precompiles all XML/HTML regex patterns to avoid thousands of repeated Pattern.compile()
 * allocations per XML CMS page.
 */
object KinoCmsVideoParser {
    private val CDATA_PATTERN = Pattern.compile("<!\\[CDATA\\[([\\s\\S]*?)\\]\\]>")
    private val HTML_TAG_PATTERN = Pattern.compile("<[^>]*>")
    private val XML_TY_PATTERN =
        Pattern.compile(
            "<ty\\b[^>]*\\bid\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</ty>",
            Pattern.CASE_INSENSITIVE,
        )
    private val XML_DD_PATTERN =
        Pattern.compile("<dd\\b([^>]*)>([\\s\\S]*?)</dd>", Pattern.CASE_INSENSITIVE)
    private val XML_FLAG_PATTERN =
        Pattern.compile("flag\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE)
    private val XML_LIST_PATTERN =
        Pattern.compile("<list\\b([^>]*)>", Pattern.CASE_INSENSITIVE)
    private val XML_PAGE_PATTERN =
        Pattern.compile("\\bpage\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE)
    private val XML_PAGECOUNT_PATTERN =
        Pattern.compile("\\bpagecount\\s*=\\s*[\"']?(\\d+)", Pattern.CASE_INSENSITIVE)
    private val XML_VIDEO_PATTERN =
        Pattern.compile("<video\\b[^>]*>([\\s\\S]*?)</video>", Pattern.CASE_INSENSITIVE)
    private val DIGITS_ONLY_REGEX = Regex("[0-9]+")
    private val DOUBAN_ID_REGEX = Regex("\\d{5,12}")
    private val NUMERIC_ID_REGEX = Regex("[1-9][0-9]{0,9}")
    private val IMDB_ID_REGEX = Regex("tt[0-9]{5,12}")
    private val ALIAS_SPLIT_REGEX = Regex("(?:\\$\\$\\$|[\\r\\n]+)")
    private val XML_TAG_CACHE = ConcurrentHashMap<String, Pattern>()

    private fun unescapeXml(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var s = text.trim()
        s =
            if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
                s.substring(9, s.length - 3).trim()
            } else {
                CDATA_PATTERN.matcher(s).replaceAll("$1")
            }
        return s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .trim()
    }

    private fun xmlTagValue(xmlBlock: String, tag: String): String {
        var pat = XML_TAG_CACHE[tag]
        if (pat == null) {
            pat = Pattern.compile("<$tag\\b[^>]*>([\\s\\S]*?)</$tag>", Pattern.CASE_INSENSITIVE)
            if (XML_TAG_CACHE.size < 64) {
                XML_TAG_CACHE[tag] = pat
            }
        }
        val m = pat.matcher(xmlBlock)
        return if (m.find()) unescapeXml(m.group(1)) else ""
    }

    @JvmStatic
    @Throws(Exception::class)
    fun categories(json: String?): List<Cms.Category> {
        if (json != null && json.trim().startsWith("<")) {
            val result = ArrayList<Cms.Category>()
            val m = XML_TY_PATTERN.matcher(json)
            while (m.find()) {
                val c = Cms.Category()
                c.id = m.group(1)?.trim() ?: ""
                c.name = unescapeXml(m.group(2))
                if (c.name.isEmpty()) c.name = c.id
                if (c.id.isNotEmpty()) result.add(c)
            }
            return result
        }
        val o = parseJsonObjectTolerant(json)
        val a = o.optJSONArray("class") ?: o.optJSONObject("data")?.optJSONArray("class")
        val result = ArrayList<Cms.Category>()
        if (a != null) {
            for (i in 0 until a.length()) {
                val j = a.optJSONObject(i) ?: continue
                val c = Cms.Category()
                c.id = Cms.optSafeString(j, "type_id", Cms.optSafeString(j, "id", "")).trim()
                val cname = Cms.optSafeString(j, "type_name", Cms.optSafeString(j, "name", "")).trim()
                c.name = if (cname.isEmpty()) c.id else cname
                if (c.id.isNotEmpty()) result.add(c)
            }
        }
        return result
    }

    @JvmStatic
    fun searchTitle(v: Cms.Video): String {
        val id = v.id
        if (id != null && id.startsWith("msearch:")) {
            val parts = id.substring(8).split("###")
            for (part in parts) {
                val text = part.trim()
                if (text.isNotEmpty() && !Cms.isHttp(text) && !DIGITS_ONLY_REGEX.matches(text)) {
                    return text
                }
            }
        }
        return v.title?.trim() ?: ""
    }

    @JvmStatic
    fun hasEpisodeTarget(raw: String?): Boolean {
        if (raw == null) return false
        val value = raw.trim()
        return value.isNotEmpty()
            && !value.equals("null", ignoreCase = true)
            && !value.equals("undefined", ignoreCase = true)
            && value != "待补链"
            && value != "待補鏈"
            && value != "失效待补链"
            && value != "失效待補鏈"
    }

    @JvmStatic
    fun pendingLinkNotice(label: String?): Boolean {
        if (label == null) return false
        return label.contains("待补链")
            || label.contains("待補鏈")
            || label.contains("等待补链")
            || label.contains("等待補鏈")
            || label.contains("补链中")
            || label.contains("補鏈中")
    }

    @JvmStatic
    fun pendingLine(line: Cms.Line?): Boolean {
        if (line == null) return false
        if (pendingLinkNotice(line.name)) return true
        if (line.episodes.isEmpty()) return false
        for (ep in line.episodes) {
            if (ep == null || !pendingLinkNotice(ep.name)) return false
        }
        return true
    }

    @JvmStatic
    fun hasReadyLines(video: Cms.Video?): Boolean {
        if (video == null) return false
        for (line in video.lines) {
            if (line == null || pendingLine(line)) continue
            for (ep in line.episodes) {
                if (ep != null && hasEpisodeTarget(ep.url)) return true
            }
        }
        return false
    }

    @JvmStatic
    fun hasPlayableLines(video: Cms.Video?): Boolean {
        if (video == null) return false
        for (line in video.lines) {
            if (line == null) continue
            for (ep in line.episodes) {
                if (ep != null && hasEpisodeTarget(ep.url)) return true
            }
        }
        return false
    }

    private fun parsePlayLines(v: Cms.Video, from: Array<String>, urls: Array<String>) {
        for (i in urls.indices) {
            val urlBlock = urls[i]
            if (urlBlock.trim().isEmpty()) continue
            val l = Cms.Line()
            l.name =
                if (i < from.size && from[i].trim().isNotEmpty()) {
                    from[i].trim()
                } else {
                    "线路 ${i + 1}"
                }
            if (pendingLinkNotice(l.name)) v.hasPendingLinkNotice = true
            for (part in urlBlock.split("#")) {
                if (part.trim().isEmpty()) continue
                val at = part.indexOf('$')
                val target = if (at >= 0) part.substring(at + 1) else part
                if (pendingLinkNotice(if (at >= 0) part.substring(0, at) else part)) {
                    v.hasPendingLinkNotice = true
                }
                if (!hasEpisodeTarget(target)) {
                    if (pendingLinkNotice(target)) v.hasPendingLinkNotice = true
                    continue
                }
                val e = Cms.Episode()
                e.name = if (at >= 0) part.substring(0, at) else "播放"
                e.url = target
                l.episodes.add(e)
            }
            if (l.episodes.isNotEmpty()) v.lines.add(l)
        }
    }

    private fun readStructuredPlayLines(video: Cms.Video, rows: JSONArray?, hasLegacy: Boolean) {
        if (rows == null) return
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            val info = row.optJSONObject("player_info")
            var name =
                Cms.optSafeString(info, "show", Cms.optSafeString(info, "from", "")).trim()
            if (name.isEmpty()) {
                name = Cms.optSafeString(row, "from", Cms.optSafeString(row, "name", "默认线路")).trim()
            }
            if (pendingLinkNotice(name)) video.hasPendingLinkNotice = true
            var line: Cms.Line? = null
            if (hasLegacy) {
                for (candidate in video.lines) {
                    if (name != candidate.name) continue
                    if (line != null) {
                        line = null
                        break
                    }
                    line = candidate
                }
                if (line == null) continue
            } else {
                val flat = if (row.opt("url") is String) row.optString("url").trim() else ""
                val previous = video.lines.size
                if (flat.isNotEmpty()) {
                    parsePlayLines(video, arrayOf(name), arrayOf(flat))
                }
                line =
                    if (video.lines.size != previous) {
                        video.lines[previous]
                    } else {
                        Cms.Line().also { it.name = name }
                    }
            }
            val attach = hasLegacy || line.episodes.isNotEmpty()
            val targets = HashMap<String, Cms.Episode?>()
            if (attach) {
                for (ep in line.episodes) {
                    targets[ep.url] = if (targets.containsKey(ep.url)) null else ep
                }
            }
            when (val urls = row.opt("urls")) {
                is JSONArray -> {
                    for (n in 0 until urls.length()) {
                        readStructuredEpisode(video, line, urls.optJSONObject(n), attach, targets)
                    }
                }
                is JSONObject -> {
                    val keys = urls.keys()
                    while (keys.hasNext()) {
                        readStructuredEpisode(
                            video,
                            line,
                            urls.optJSONObject(keys.next()),
                            attach,
                            targets,
                        )
                    }
                }
            }
            if (!attach && line.episodes.isNotEmpty()) video.lines.add(line)
        }
    }

    private fun readStructuredEpisode(
        video: Cms.Video,
        line: Cms.Line,
        item: JSONObject?,
        attach: Boolean,
        targets: MutableMap<String, Cms.Episode?>,
    ) {
        if (item == null) return
        val url = Cms.optSafeString(item, "url", "").trim()
        if (pendingLinkNotice(Cms.optSafeString(item, "name", ""))) {
            video.hasPendingLinkNotice = true
        }
        if (!hasEpisodeTarget(url)) {
            if (pendingLinkNotice(url)) video.hasPendingLinkNotice = true
            return
        }
        val ep = if (attach) targets[url] else Cms.Episode()
        if (ep == null) return
        if (attach && ep.details != null) {
            ep.details = null
            targets.remove(url)
            return
        }
        if (!attach) {
            ep.name = Cms.optSafeString(item, "name", "正片")
            ep.url = url
            line.episodes.add(ep)
        }
        ep.details = item
    }

    private fun prioritizeDirectStreamLines(v: Cms.Video?) {
        if (v == null || v.lines.size <= 1) return
        val direct = ArrayList<Cms.Line>()
        val indirect = ArrayList<Cms.Line>()
        for (l in v.lines) {
            val hasDirect =
                l.episodes.isNotEmpty()
                    && (Cms.isDirectStreamUrl(l.episodes[0].url)
                        || (l.name != null && l.name.lowercase(Locale.ROOT).contains("m3u8")))
            if (hasDirect) direct.add(l) else indirect.add(l)
        }
        if (direct.isNotEmpty() && indirect.isNotEmpty()) {
            v.lines.clear()
            v.lines.addAll(direct)
            v.lines.addAll(indirect)
        }
    }

    private fun parseExplicitAliases(j: JSONObject?, out: MutableList<String>?) {
        if (j == null || out == null) return
        val allKeys = arrayOf("explicit_aliases", "vod_aliases", "aliases", "vod_alias", "alias")
        for (key in allKeys) {
            if (j.isNull(key)) continue
            val arr = j.optJSONArray(key)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val item = arr.opt(i)
                    if (item is String) {
                        val v = item.trim()
                        if (v.isNotEmpty() && !v.equals("null", ignoreCase = true) && !out.contains(v)) {
                            out.add(v)
                        }
                    }
                }
                continue
            }
            if (key == "vod_alias" || key == "alias") {
                val raw = Cms.optSafeString(j, key, "").trim()
                if (raw.isEmpty()) continue
                val parts =
                    if (raw.contains("$$$") || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
                        raw.split(ALIAS_SPLIT_REGEX)
                    } else {
                        listOf(raw)
                    }
                for (p in parts) {
                    val v = p.trim()
                    if (v.isNotEmpty() && !v.equals("null", ignoreCase = true) && !out.contains(v)) {
                        out.add(v)
                    }
                }
            }
        }
    }

    private fun video(j: JSONObject): Cms.Video {
        val v = Cms.Video()
        v.id = Cms.optSafeString(j, "vod_id", "")
        val vTitle = Cms.optSafeString(j, "vod_name", "")
        v.title = if (vTitle.isEmpty()) "未命名影片" else vTitle
        parseExplicitAliases(j, v.aliases)
        v.poster = Cms.optSafeString(j, "vod_pic", "")
            .ifEmpty { Cms.optSafeString(j, "vod_pic_thumb", "") }
            .ifEmpty { Cms.optSafeString(j, "pic", "") }
        v.remarks = Cms.optSafeString(j, "vod_remarks", "")
        val rawActionObj = j.opt("action").takeIf { it != null && it !== JSONObject.NULL }
            ?: j.opt("vod_action").takeIf { it != null && it !== JSONObject.NULL }
        v.action = when (rawActionObj) {
            null -> ""
            is JSONObject -> rawActionObj.toString()
            else -> rawActionObj.toString().trim()
        }
        v.tag = Cms.optSafeString(j, "vod_tag", "")
        if (v.action.isEmpty() && "action".equals(v.tag, ignoreCase = true) && !v.id.isNullOrEmpty()) {
            v.action = v.id
        } else if (v.action.isEmpty() && v.id != null && v.id.trim().startsWith("{") && v.id.contains("\"actionId\"")) {
            v.action = v.id.trim()
        }
        v.year = Cms.optSafeString(j, "vod_year", "")
        v.area = Cms.optSafeString(j, "vod_area", "")
        v.genre = Cms.optSafeString(j, "vod_class", Cms.optSafeString(j, "type_name", ""))
        v.actor = Cms.optSafeString(j, "vod_actor", "")
        v.director = Cms.optSafeString(j, "vod_director", "")
        var dbVal = Cms.parseValidDoubanScore(Cms.optSafeString(j, "vod_douban_score", ""))
        if (dbVal <= 0.0) dbVal = Cms.parseValidDoubanScore(Cms.optSafeString(j, "vod_score", ""))
        if (dbVal <= 0.0) dbVal = Cms.parseValidDoubanScore(Cms.optSafeString(j, "douban_score", ""))
        if (dbVal <= 0.0) dbVal = Cms.parseValidDoubanScore(Cms.optSafeString(j, "score", ""))
        if (dbVal <= 0.0) {
            dbVal =
                Cms.parseValidDoubanScore(
                    Cms.optSafeString(j, "rating", Cms.optSafeString(j, "rate", "")),
                )
        }
        v.doubanScore = if (dbVal >= 2.0) String.format(Locale.US, "%.1f", dbVal) else ""
        val rawDbId =
            Cms.optSafeString(j, "vod_douban_id", Cms.optSafeString(j, "douban_id", "")).trim()
        v.doubanId = if (DOUBAN_ID_REGEX.matches(rawDbId)) rawDbId else ""
        val rawContent = Cms.optSafeString(j, "vod_content", "")
            .ifEmpty { Cms.optSafeString(j, "vod_blurb", "") }
            .ifEmpty { Cms.optSafeString(j, "des", "") }
        v.description =
            HTML_TAG_PATTERN
                .matcher(rawContent)
                .replaceAll(" ")
                .replace("&nbsp;", " ")
                .trim()
        val providerType = Cms.optSafeString(j, "tmdb_type", "")
        if (!"movie".equals(providerType, ignoreCase = true)) {
            var id = Cms.optSafeString(j, "tmdb_series_id", "")
            if (id.isEmpty() && "tv".equals(providerType, ignoreCase = true)) {
                id = Cms.optSafeString(j, "tmdb_id", Cms.optSafeString(j, "vod_tmdb_id", ""))
            }
            if (NUMERIC_ID_REGEX.matches(id)) v.tmdbSeriesId = id
            val maze = Cms.optSafeString(j, "tvmaze_series_id", "")
            val imdb = Cms.optSafeString(j, "imdb_series_id", "")
            val tvdb = Cms.optSafeString(j, "tvdb_series_id", "")
            if (NUMERIC_ID_REGEX.matches(maze)) v.tvmazeSeriesId = maze
            if (IMDB_ID_REGEX.matches(imdb)) v.imdbSeriesId = imdb
            if (NUMERIC_ID_REGEX.matches(tvdb)) v.tvdbSeriesId = tvdb
        }
        val rawFrom = Cms.optSafeString(j, "vod_play_from", "")
        val rawUrl = Cms.optSafeString(j, "vod_play_url", "")
            .ifEmpty { Cms.optSafeString(j, "vod_url", "") }
        v.hasPendingLinkNotice = pendingLinkNotice(rawFrom)
        if (rawUrl.isNotEmpty()) {
            parsePlayLines(
                v,
                rawFrom.split("$$$").toTypedArray(),
                rawUrl.split("$$$").toTypedArray(),
            )
        }
        readStructuredPlayLines(v, j.optJSONArray("vod_play_list"), v.lines.isNotEmpty())
        KinoLineSpecSplitter.splitMixedSpecLines(v)
        prioritizeDirectStreamLines(v)
        return v
    }

    private fun videoXml(block: String): Cms.Video {
        val v = Cms.Video()
        v.id = xmlTagValue(block, "id").ifEmpty { xmlTagValue(block, "vod_id") }
        v.title =
            xmlTagValue(block, "name")
                .ifEmpty { xmlTagValue(block, "vod_name") }
                .ifEmpty { "未命名影片" }
        v.poster = xmlTagValue(block, "pic").ifEmpty { xmlTagValue(block, "vod_pic") }
        v.remarks = xmlTagValue(block, "note").ifEmpty { xmlTagValue(block, "vod_remarks") }
        v.action = ""
        v.tag = xmlTagValue(block, "type")
        v.genre = xmlTagValue(block, "vod_class").ifEmpty { v.tag }
        v.year = xmlTagValue(block, "year")
        v.area = xmlTagValue(block, "area")
        v.actor = xmlTagValue(block, "actor")
        v.director = xmlTagValue(block, "director")
        var xmlDb = Cms.parseValidDoubanScore(xmlTagValue(block, "vod_douban_score"))
        if (xmlDb <= 0.0) xmlDb = Cms.parseValidDoubanScore(xmlTagValue(block, "douban"))
        if (xmlDb <= 0.0) xmlDb = Cms.parseValidDoubanScore(xmlTagValue(block, "score"))
        v.doubanScore = if (xmlDb >= 2.0) String.format(Locale.US, "%.1f", xmlDb) else ""
        val des = xmlTagValue(block, "des").ifEmpty { xmlTagValue(block, "vod_content") }
        v.description = HTML_TAG_PATTERN.matcher(des).replaceAll(" ").replace("&nbsp;", " ").trim()

        val ddMatcher = XML_DD_PATTERN.matcher(block)
        var lineIdx = 0
        while (ddMatcher.find()) {
            val attrs = ddMatcher.group(1) ?: ""
            val body = unescapeXml(ddMatcher.group(2))
            if (body.isEmpty()) continue
            var flag = ""
            val flagM = XML_FLAG_PATTERN.matcher(attrs)
            if (flagM.find()) flag = flagM.group(1)?.trim() ?: ""
            val subUrls = body.split("$$$").toTypedArray()
            val subFrom =
                Array(subUrls.size) { i ->
                    lineIdx++
                    if (flag.isNotEmpty()) {
                        if (subUrls.size > 1) "$flag ${i + 1}" else flag
                    } else {
                        "线路 $lineIdx"
                    }
                }
            parsePlayLines(v, subFrom, subUrls)
        }
        KinoLineSpecSplitter.splitMixedSpecLines(v)
        prioritizeDirectStreamLines(v)
        return v
    }

    @JvmStatic
    @Throws(Exception::class)
    fun listing(json: String?): Cms.Listing {
        if (json != null && json.trim().startsWith("<")) {
            val l = Cms.Listing()
            val listM = XML_LIST_PATTERN.matcher(json)
            if (listM.find()) {
                val attrs = listM.group(1) ?: ""
                val pgM = XML_PAGE_PATTERN.matcher(attrs)
                if (pgM.find()) {
                    val parsedPage = pgM.group(1)?.toIntOrNull()
                    if (parsedPage != null) {
                        l.page = maxOf(1, parsedPage)
                    }
                }
                val pcM = XML_PAGECOUNT_PATTERN.matcher(attrs)
                if (pcM.find()) {
                    val parsedCount = pcM.group(1)?.toIntOrNull()
                    if (parsedCount != null) {
                        l.pageCount = maxOf(l.page, parsedCount)
                    }
                }
            }
            val vidM = XML_VIDEO_PATTERN.matcher(json)
            while (vidM.find()) {
                if (l.videos.size >= 500) throw IOException("单页超过 500 项限制")
                val v = videoXml(vidM.group(1) ?: "")
                if (!v.id.isNullOrEmpty()) l.videos.add(v)
            }
            return l
        }
        val rootObj = parseJsonObjectTolerant(json)
        var o = rootObj
        val dataObj = rootObj.optJSONObject("data")
        if (!rootObj.has("list") && dataObj != null) {
            o = dataObj
        }
        val l = Cms.Listing()
        l.page = maxOf(1, Json.integer(o, "page", 1))
        var pc = Json.integer(o, "pagecount", 0)
        if (pc <= 0) {
            val total = Json.integer(o, "total", 0)
            val limit = Json.integer(o, "limit", 0)
            if (total > 0 && limit > 0) {
                pc = (total + limit - 1) / limit
            }
        }
        l.pageCount = maxOf(l.page, if (pc > 0) pc else l.page)
        val a = o.optJSONArray("list")
            ?: rootObj.optJSONArray("data")
            ?: o.optJSONArray("vod")
        if (a == null) {
            val isExplicitEmpty =
                o.has("list") ||
                    Json.integer(rootObj, "total", -1) == 0 ||
                    Json.integer(o, "total", -1) == 0 ||
                    Json.integer(rootObj, "code", 0) in setOf(1, 200) ||
                    rootObj.has("class")
            if (isExplicitEmpty) return l
            throw IOException("来源没有返回 JSON list")
        }
        if (a.length() > 500) throw IOException("单页超过 500 项限制")
        for (i in 0 until a.length()) {
            val j = a.optJSONObject(i)
            if (j != null) l.videos.add(video(j))
        }
        return l
    }

    @Throws(Exception::class)
    private fun parseJsonObjectTolerant(raw: String?): JSONObject {
        val text = (raw ?: "{}").trim().removePrefix("\uFEFF").trim()
        if (text.isEmpty()) return JSONObject()
        return try {
            JSONObject(text)
        } catch (_: Exception) {
            val cleaned = Cms.withoutComments(text).trim()
            val first = cleaned.indexOf('{')
            val last = cleaned.lastIndexOf('}')
            val candidate = if (first >= 0 && last > first) cleaned.substring(first, last + 1) else cleaned
            JSONObject(candidate)
        }
    }
}
