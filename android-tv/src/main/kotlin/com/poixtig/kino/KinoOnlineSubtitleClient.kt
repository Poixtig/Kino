// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import com.poixtig.kino.core.KinoHttpClient
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import java.util.zip.ZipInputStream
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-provider online subtitle search, automatic IMDb ID resolution, persistent local storage,
 * ZIP extraction, and UTF-8 normalization for Kino TV.
 */
object KinoOnlineSubtitleClient {
    private val SUB_SEARCH_POOL: java.util.concurrent.ExecutorService by lazy {
        com.poixtig.kino.core.KinoExecutors.newBoundedPool("kino-sub", 4, 30L)
    }

    private const val UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    private const val CONNECT_TIMEOUT_MS = 5500
    private const val READ_TIMEOUT_MS = 7000
    private const val MAX_SUBTITLE_BYTES = 12 * 1024 * 1024
    private const val MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES = 24 * 1024 * 1024
    private const val MAX_SAVED_SUB_FILES = 50
    private const val MAX_SUBTITLE_ZIP_ENTRIES = 128

    const val LANG_ALL: String = "all"
    const val LANG_CHS: String = "chs"
    const val LANG_CHT: String = "cht"
    const val LANG_BILINGUAL: String = "bilingual"
    const val LANG_ENG: String = "eng"
    const val LANG_OTHER: String = "other"

    const val PROVIDER_ALL: String = "all"
    const val PROVIDER_XUNLEI: String = "迅雷"
    const val PROVIDER_OPENSUB: String = "OpenSub"
    const val PROVIDER_SUBCAT: String = "SubtitleCat"
    const val PROVIDER_YIFY: String = "YIFY"

    private val IMDB_ID_PATTERN: Pattern = Pattern.compile("tt\\d{5,12}")
    private val SUBCAT_PAGE_LINK: Pattern =
        Pattern.compile("href=\"(subs/[^\"]+\\.html)\"[^>]*>([^<]+)<", Pattern.CASE_INSENSITIVE)
    private val SUBCAT_SRT_LINK: Pattern =
        Pattern.compile("href=\"(/subs/[^\"]+\\.srt)\"", Pattern.CASE_INSENSITIVE)
    private val YIFY_ROW: Pattern = Pattern.compile(
        "<span class=\"sub-lang\">([^<]+)</span>.*?href=\"(/subtitles/[^\"]+)\"[^>]*>(.*?)</a>",
        Pattern.CASE_INSENSITIVE or Pattern.DOTALL
    )
    private val SEASON_EP_SUFFIX: Pattern = Pattern.compile("(?i)\\s+S\\d{1,2}E\\d{1,3}.*$")
    private val HTML_TAG_PATTERN: Pattern = Pattern.compile("<[^>]+>")
    private val WHITESPACE_RUN: Pattern = Pattern.compile("\\s+")

    class ImdbHint(imdbId: String?, enTitle: String?) {
        @JvmField val imdbId: String = imdbId?.trim() ?: ""
        @JvmField val enTitle: String = enTitle?.trim() ?: ""
    }

    class Result(
        title: String?,
        langLabel: String?,
        langBucket: String?,
        format: String?,
        url: String?,
        provider: String?,
        durationMs: Long,
        @JvmField val rankScore: Int
    ) {
        @JvmField val title: String = title?.trim() ?: ""
        @JvmField val langLabel: String = langLabel?.trim() ?: ""
        @JvmField val langBucket: String = langBucket ?: LANG_OTHER
        @JvmField val format: String =
            if (format.isNullOrBlank()) "srt" else format.trim().lowercase(Locale.ROOT)
        @JvmField val url: String = url?.trim() ?: ""
        @JvmField val provider: String = provider?.trim() ?: ""
        @JvmField val durationMs: Long = max(0L, durationMs)

        fun durationMatchBadge(videoDurationMs: Long): String {
            if (videoDurationMs <= 0L || durationMs <= 0L) return ""
            val diffSec = abs(durationMs - videoDurationMs) / 1000L
            if (diffSec <= 15L) return "时长吻合"
            if (diffSec <= 90L) return "时长接近"
            return ""
        }
    }

    private class ExtractedSub(val bytes: ByteArray, val ext: String)

    @JvmStatic
    fun buildQuickQueries(
        rawTitle: String?,
        matchedTitle: String?,
        enTitle: String?,
        season: Int,
        episode: Int
    ): List<String> {
        val set = LinkedHashSet<String>()
        val m = matchedTitle?.trim() ?: ""
        val r = rawTitle?.trim() ?: ""
        val e = enTitle?.trim() ?: ""
        if (m.isNotEmpty()) set.add(m)
        if (r.isNotEmpty() && !r.equals(m, ignoreCase = true)) set.add(r)
        if (e.isNotEmpty() && !e.equals(m, ignoreCase = true) && !e.equals(r, ignoreCase = true)) {
            set.add(e)
        }
        if (season > 0 && episode > 0 && m.isNotEmpty()) {
            set.add(String.format(Locale.US, "%s S%02dE%02d", m, season, episode))
        }
        return ArrayList(set)
    }

    @JvmStatic
    fun resolveImdbHint(query: String?): ImdbHint {
        val q = query?.trim() ?: ""
        if (q.isEmpty()) return ImdbHint("", "")
        try {
            var baseTitle = SEASON_EP_SUFFIX.matcher(q).replaceAll("").trim()
            if (baseTitle.isEmpty()) baseTitle = q
            val api =
                "https://v3.sg.media-imdb.com/suggestion/x/" +
                    URLEncoder.encode(baseTitle, StandardCharsets.UTF_8.name()) +
                    ".json"
            val body = httpGetString(api, 3500, 4000)
            if (body.isEmpty()) return ImdbHint("", "")
            val root = JSONObject(body)
            val d = root.optJSONArray("d")
            if (d == null || d.length() == 0) return ImdbHint("", "")
            for (i in 0 until min(d.length(), 5)) {
                val item = d.optJSONObject(i) ?: continue
                val id = item.optString("id", "").trim()
                if (IMDB_ID_PATTERN.matcher(id).matches()) {
                    val enTitle = item.optString("l", "").trim()
                    return ImdbHint(id, enTitle)
                }
            }
        } catch (_: Throwable) {
        }
        return ImdbHint("", "")
    }

    @JvmStatic
    fun search(
        query: String?,
        imdbId: String?,
        season: Int,
        episode: Int,
        videoDurationMs: Long
    ): List<Result> {
        val cleanQuery = query?.trim() ?: ""
        var resolvedImdb = imdbId?.trim() ?: ""
        var resolvedEnTitle = ""

        if ((resolvedImdb.isEmpty() || !IMDB_ID_PATTERN.matcher(resolvedImdb).matches()) &&
            cleanQuery.isNotEmpty()
        ) {
            val hint = resolveImdbHint(cleanQuery)
            if (hint.imdbId.isNotEmpty()) resolvedImdb = hint.imdbId
            if (hint.enTitle.isNotEmpty()) resolvedEnTitle = hint.enTitle
        }
        val finalImdb = resolvedImdb
        val finalEnTitle = resolvedEnTitle

        val merged = Collections.synchronizedList(ArrayList<Result>())
        val latch = CountDownLatch(4)
        val futures = ArrayList<Future<*>>(4)

        futures.add(SUB_SEARCH_POOL.submit {
            try {
                if (cleanQuery.isNotEmpty()) {
                    val xl = searchXunlei(cleanQuery, cleanQuery, season, episode, videoDurationMs)
                    merged.addAll(xl)
                    if (xl.size < 4 &&
                        finalEnTitle.isNotEmpty() &&
                        !finalEnTitle.equals(cleanQuery, ignoreCase = true)
                    ) {
                        merged.addAll(searchXunlei(finalEnTitle, cleanQuery, season, episode, videoDurationMs))
                    }
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        })

        futures.add(SUB_SEARCH_POOL.submit {
            try {
                if (finalImdb.isNotEmpty()) {
                    merged.addAll(searchOpenSubV3(finalImdb, cleanQuery, season, episode, videoDurationMs))
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        })

        futures.add(SUB_SEARCH_POOL.submit {
            try {
                val q = finalEnTitle.ifEmpty { cleanQuery }
                if (q.isNotEmpty()) {
                    merged.addAll(searchSubtitleCat(q, cleanQuery, season, episode, videoDurationMs))
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        })

        futures.add(SUB_SEARCH_POOL.submit {
            try {
                if (finalImdb.isNotEmpty() && season <= 0 && episode <= 0) {
                    merged.addAll(searchYify(finalImdb, cleanQuery, videoDurationMs))
                }
            } catch (_: Throwable) {
            } finally {
                latch.countDown()
            }
        })

        try {
            latch.await(7500L, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            for (f in futures) {
                if (!f.isDone) f.cancel(true)
            }
        }

        val dedup = ArrayList<Result>()
        val seenUrls = HashSet<String>()
        synchronized(merged) {
            for (r in merged) {
                if (r.url.isEmpty()) continue
                if (seenUrls.add(r.url)) {
                    dedup.add(r)
                }
            }
        }
        dedup.sortWith { a, b -> b.rankScore.compareTo(a.rankScore) }
        return if (dedup.size > 80) ArrayList(dedup.subList(0, 80)) else dedup
    }

    @Throws(Exception::class)
    private fun searchXunlei(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val api =
            "https://api-shoulei-ssl.xunlei.com/oracle/subtitle?name=" +
                URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val body = httpGetString(api, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (body.isEmpty()) return out
        val root = JSONObject(body)
        val data = root.optJSONArray("data") ?: return out
        var i = 0
        while (i < data.length() && out.size < 40) {
            val item = data.optJSONObject(i)
            i++
            if (item == null) continue
            val url = item.optString("url", "").trim()
            if (url.isEmpty() || !url.startsWith("http")) continue
            val name = item.optString("name", "").trim()
            var ext = item.optString("ext", "").trim().lowercase(Locale.ROOT)
            if (ext.isEmpty()) ext = inferFormatFromUrl(url)
            if (!isSupportedTextFormat(ext)) continue
            val durMs = item.optLong("duration", 0L)
            val langs = item.optJSONArray("languages")
            val langRaw = StringBuilder()
            if (langs != null) {
                for (j in 0 until langs.length()) {
                    val l = langs.optString(j, "").trim()
                    if (l.isNotEmpty()) {
                        if (langRaw.isNotEmpty()) langRaw.append('/')
                        langRaw.append(l)
                    }
                }
            }
            val bucket = classifyLangBucket(name, langRaw.toString())
            val langLabel = displayLangLabel(bucket, langRaw.toString())
            val score = computeRankScore(bucket, ext, durMs, videoDurationMs, 25, name, queryHint, season, episode)
            val title = name.ifEmpty { "$query.$ext" }
            out.add(Result(title, langLabel, bucket, ext, url, PROVIDER_XUNLEI, durMs, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchOpenSubV3(
        imdbId: String,
        queryHint: String,
        season: Int,
        episode: Int,
        videoDurationMs: Long
    ): List<Result> {
        val out = ArrayList<Result>()
        val id = imdbId.trim()
        if (!id.startsWith("tt")) return out
        val endpoint =
            if (season > 0 && episode > 0) {
                "https://opensubtitles-v3.strem.io/subtitles/series/$id:$season:$episode.json"
            } else {
                "https://opensubtitles-v3.strem.io/subtitles/movie/$id.json"
            }
        val body = httpGetString(endpoint, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (body.isEmpty()) return out
        val root = JSONObject(body)
        val subs = root.optJSONArray("subtitles") ?: return out
        var i = 0
        while (i < subs.length() && out.size < 35) {
            val item = subs.optJSONObject(i)
            i++
            if (item == null) continue
            val url = item.optString("url", "").trim()
            if (url.isEmpty() || !url.startsWith("http")) continue
            val lang = item.optString("lang", "").trim().lowercase(Locale.ROOT)
            var fileName = item.optString("subtitleFileName", "").trim()
            if (fileName.isEmpty()) fileName = item.optString("id", "subtitle")
            var ext = inferFormatFromUrl(fileName)
            if (ext.isEmpty()) ext = "srt"
            val bucket = classifyLangBucket(fileName, lang)
            if (LANG_OTHER == bucket && out.size >= 18) continue
            val langLabel = displayLangLabel(bucket, lang)
            val score = computeRankScore(bucket, ext, 0L, videoDurationMs, 18, fileName, queryHint, season, episode)
            out.add(Result(fileName, langLabel, bucket, ext, url, PROVIDER_OPENSUB, 0L, score))
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchSubtitleCat(query: String, queryHint: String, season: Int, episode: Int, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        val searchUrl =
            "https://www.subtitlecat.com/index.php?search=" +
                URLEncoder.encode(query, StandardCharsets.UTF_8.name())
        val html = httpGetString(searchUrl, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
        if (html.isEmpty()) return out

        val m = SUBCAT_PAGE_LINK.matcher(html)
        val pages = ArrayList<Array<String>>()
        while (m.find() && pages.size < 2) {
            val rel = m.group(1)
            val title = stripHtml(m.group(2))
            if (!rel.isNullOrEmpty()) {
                pages.add(arrayOf(rel, title))
            }
        }
        for (p in pages) {
            val pageHtml =
                httpGetString("https://www.subtitlecat.com/${p[0]}", CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS)
            if (pageHtml.isEmpty()) continue
            val sm = SUBCAT_SRT_LINK.matcher(pageHtml)
            var addedForPage = 0
            while (sm.find() && addedForPage < 8) {
                val srtRel = sm.group(1)
                if (srtRel.isNullOrEmpty()) continue
                val low = srtRel.lowercase(Locale.ROOT)
                val bucket: String
                val langHint: String
                when {
                    low.contains("-zh-cn") || low.contains("-zh-hans") || low.contains("-zh.") -> {
                        bucket = LANG_CHS
                        langHint = "zh-CN"
                    }
                    low.contains("-zh-tw") || low.contains("-zh-hant") -> {
                        bucket = LANG_CHT
                        langHint = "zh-TW"
                    }
                    low.contains("-en.") || low.contains("-orig") -> {
                        bucket = LANG_ENG
                        langHint = "en"
                    }
                    else -> continue
                }
                val fullUrl = "https://www.subtitlecat.com$srtRel"
                val displayTitle = p[1].ifEmpty { query }
                val score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 14, displayTitle, queryHint, season, episode)
                out.add(
                    Result(
                        displayTitle,
                        displayLangLabel(bucket, langHint),
                        bucket,
                        "srt",
                        fullUrl,
                        PROVIDER_SUBCAT,
                        0L,
                        score
                    )
                )
                addedForPage++
            }
        }
        return out
    }

    @Throws(Exception::class)
    private fun searchYify(imdbId: String, queryHint: String, videoDurationMs: Long): List<Result> {
        val out = ArrayList<Result>()
        if (!imdbId.startsWith("tt")) return out
        val html =
            httpGetString(
                "https://yifysubtitles.ch/movie-imdb/$imdbId",
                CONNECT_TIMEOUT_MS,
                READ_TIMEOUT_MS
            )
        if (html.isEmpty()) return out
        val m = YIFY_ROW.matcher(html)
        while (m.find() && out.size < 20) {
            val lang = stripHtml(m.group(1))
            val href = m.group(2)
            val rawName = stripHtml(m.group(3))
            val lowLang = lang.lowercase(Locale.ROOT)
            if (!lowLang.contains("chinese") && !lowLang.contains("english")) continue
            if (href == null || !href.startsWith("/subtitles/")) continue
            val slug = href.substring("/subtitles/".length)
            val zipUrl = "https://yifysubtitles.ch/subtitle/$slug.zip"
            val bucket = classifyLangBucket(rawName, lang)
            val score = computeRankScore(bucket, "srt", 0L, videoDurationMs, 12, rawName, queryHint, 0, 0)
            val title = rawName.ifEmpty { slug }
            out.add(
                Result(
                    title,
                    displayLangLabel(bucket, lang),
                    bucket,
                    "srt",
                    zipUrl,
                    PROVIDER_YIFY,
                    0L,
                    score
                )
            )
        }
        return out
    }

    @JvmStatic
    fun classifyLangBucket(title: String?, langHint: String?): String =
        KinoOnlineSubtitleFormatSupport.classifyLangBucket(title, langHint)

    private fun displayLangLabel(bucket: String, rawHint: String): String =
        KinoOnlineSubtitleFormatSupport.displayLangLabel(bucket, rawHint)

    private fun computeRankScore(
        bucket: String,
        ext: String,
        subDurMs: Long,
        videoDurMs: Long,
        providerBonus: Int,
        candidateTitle: String? = null,
        queryHint: String? = null,
        season: Int = 0,
        episode: Int = 0,
    ): Int = KinoOnlineSubtitleFormatSupport.computeRankScore(
        bucket,
        ext,
        subDurMs,
        videoDurMs,
        providerBonus,
        candidateTitle,
        queryHint,
        season,
        episode,
    )

    private fun isSupportedTextFormat(ext: String): Boolean =
        KinoOnlineSubtitleFormatSupport.isSupportedTextFormat(ext)

    private fun inferFormatFromUrl(urlOrName: String?): String =
        KinoOnlineSubtitleFormatSupport.inferFormatFromUrl(urlOrName)

    @JvmStatic
    fun mimeForFormat(format: String?): String =
        KinoOnlineSubtitleFormatSupport.mimeForFormat(format)

    @JvmStatic
    fun savedSubtitleDir(ctx: Context): File {
        val dir = File(ctx.filesDir, "saved_subs")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    @JvmStatic
    @Throws(Exception::class)
    fun downloadToCache(ctx: Context, item: Result?): Uri = downloadToPersistent(ctx, item)

    @JvmStatic
    @Throws(Exception::class)
    fun downloadToPersistent(ctx: Context, item: Result?): Uri {
        if (item == null || item.url.isEmpty()) throw IllegalArgumentException("字幕地址为空")
        val raw = httpGetBytes(item.url, CONNECT_TIMEOUT_MS, READ_TIMEOUT_MS + 4000)
        if (raw.isEmpty()) throw IllegalStateException("字幕内容为空")

        var ext = item.format
        var subBytes = raw
        if (raw.size >= 4 && raw[0] == 0x50.toByte() && raw[1] == 0x4B.toByte()) {
            val ex = extractSubtitleFromZip(raw)
                ?: throw IllegalStateException("压缩包中未找到支持的字幕文件")
            subBytes = ex.bytes
            ext = ex.ext
        }
        if (ext.isEmpty() || ext == "zip") ext = "srt"

        val utf8 = normalizeSubtitleToUtf8(subBytes, ext)
        val dir = savedSubtitleDir(ctx)
        val out = File(dir, "sub_${shortHash(item.url)}.$ext")
        FileOutputStream(out).use { it.write(utf8) }
        out.setLastModified(System.currentTimeMillis())
        pruneSavedSubtitles(dir)
        return Uri.fromFile(out)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun saveUploadedSubtitle(ctx: Context, fileName: String?, rawBytes: ByteArray?): Uri {
        if (rawBytes == null || rawBytes.isEmpty()) {
            throw IllegalArgumentException("上传的字幕文件为空")
        }
        var ext = inferFormatFromUrl(fileName)
        var subBytes = rawBytes
        if (rawBytes.size >= 4 && rawBytes[0] == 0x50.toByte() && rawBytes[1] == 0x4B.toByte()) {
            val ex = extractSubtitleFromZip(rawBytes)
                ?: throw IllegalStateException("压缩包中未找到支持的字幕文件")
            subBytes = ex.bytes
            ext = ex.ext
        }
        if (ext.isEmpty() || ext == "zip") ext = "srt"
        val utf8 = normalizeSubtitleToUtf8(subBytes, ext)
        val dir = savedSubtitleDir(ctx)
        val safeKey = "${fileName ?: "upload"}_${System.currentTimeMillis()}"
        val out = File(dir, "up_${shortHash(safeKey)}.$ext")
        FileOutputStream(out).use { it.write(utf8) }
        out.setLastModified(System.currentTimeMillis())
        pruneSavedSubtitles(dir)
        return Uri.fromFile(out)
    }

    private fun pruneSavedSubtitles(dir: File) {
        try {
            val files = dir.listFiles()
            if (files == null || files.size <= MAX_SAVED_SUB_FILES) return
            files.sortWith { a, b -> a.lastModified().compareTo(b.lastModified()) }
            val removeCount = files.size - MAX_SAVED_SUB_FILES
            for (i in 0 until removeCount) {
                files[i].delete()
            }
        } catch (_: Throwable) {
        }
    }

    @Throws(Exception::class)
    private fun extractSubtitleFromZip(zipBytes: ByteArray): ExtractedSub? {
        var best: ExtractedSub? = null
        var bestScore = Int.MIN_VALUE
        var seenEntries = 0
        var totalUncompressed = 0
        val buf = ByteArray(8192)
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            while (true) {
                val entry = zis.nextEntry ?: break
                if (++seenEntries > MAX_SUBTITLE_ZIP_ENTRIES || totalUncompressed >= MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES) {
                    zis.closeEntry()
                    break
                }
                try {
                    if (entry.isDirectory) continue
                    val rawName = entry.name ?: ""
                    val name = rawName.lowercase(Locale.ROOT)
                    val baseName = name.substringAfterLast('/')
                    if (name.contains("__macosx/") || baseName.startsWith("._")) {
                        continue
                    }
                    val ext = inferFormatFromUrl(name)
                    if (ext != "srt" && ext != "ass" && ext != "ssa" && ext != "vtt") {
                        continue
                    }
                    val bos = ByteArrayOutputStream()
                    var total = 0
                    var oversized = false
                    while (true) {
                        val n = zis.read(buf)
                        if (n <= 0) break
                        total += n
                        totalUncompressed += n
                        if (total > MAX_SUBTITLE_BYTES || totalUncompressed > MAX_ZIP_TOTAL_UNCOMPRESSED_BYTES) {
                            oversized = true
                            break
                        }
                        bos.write(buf, 0, n)
                    }
                    if (oversized || total == 0) continue
                    val data = bos.toByteArray()
                    val bucket = classifyLangBucket(rawName, "")
                    val entryScore = computeRankScore(bucket, ext, 0L, 0L, 0, rawName, null, 0, 0)
                    if (best == null ||
                        entryScore > bestScore ||
                        (entryScore == bestScore && data.size > best.bytes.size)
                    ) {
                        best = ExtractedSub(data, ext)
                        bestScore = entryScore
                    }
                } finally {
                    zis.closeEntry()
                }
            }
        }
        return best
    }

    private fun shortHash(s: String): String = try {
        val md = MessageDigest.getInstance("SHA-256")
        val dig = md.digest(s.toByteArray(StandardCharsets.UTF_8))
        val sb = StringBuilder(16)
        for (i in 0 until 8) {
            sb.append(String.format(Locale.US, "%02x", dig[i].toInt() and 0xff))
        }
        sb.toString()
    } catch (_: Throwable) {
        Integer.toHexString(s.hashCode())
    }

    private fun stripHtml(s: String?): String {
        if (s == null) return ""
        val unescaped = HTML_TAG_PATTERN.matcher(s)
            .replaceAll(" ")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
        return WHITESPACE_RUN.matcher(unescaped).replaceAll(" ").trim()
    }

    @Throws(Exception::class)
    private fun httpGetString(urlStr: String, connectMs: Int, readMs: Int): String {
        val b = httpGetBytes(urlStr, connectMs, readMs)
        return String(b, StandardCharsets.UTF_8)
    }

    @Throws(Exception::class)
    private fun httpGetBytes(urlStr: String, connectMs: Int, readMs: Int): ByteArray {
        val headers = LinkedHashMap<String, String>(2)
        headers["User-Agent"] = UA
        headers["Accept"] = "*/*"
        val resp = KinoHttpClient.get(
            url = urlStr,
            headers = headers,
            connectMs = connectMs,
            readMs = readMs,
            maxBytes = MAX_SUBTITLE_BYTES,
        )
        if (!resp.isSuccessful) {
            throw IllegalStateException("HTTP ${resp.code}")
        }
        return resp.body
    }

    @JvmStatic
    fun decodeSubtitleText(raw: ByteArray?): String {
        if (raw == null || raw.isEmpty()) return ""
        if (raw.size >= 3 &&
            (raw[0].toInt() and 0xff) == 0xef &&
            (raw[1].toInt() and 0xff) == 0xbb &&
            (raw[2].toInt() and 0xff) == 0xbf
        ) {
            return String(raw, 3, raw.size - 3, StandardCharsets.UTF_8)
        }
        if (raw.size >= 2 &&
            (raw[0].toInt() and 0xff) == 0xff &&
            (raw[1].toInt() and 0xff) == 0xfe
        ) {
            return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16LE)
        }
        if (raw.size >= 2 &&
            (raw[0].toInt() and 0xff) == 0xfe &&
            (raw[1].toInt() and 0xff) == 0xff
        ) {
            return String(raw, 2, raw.size - 2, StandardCharsets.UTF_16BE)
        }
        val candidates = arrayOf("UTF-8", "GB18030", "Big5", "Shift_JIS", "ISO-8859-1")
        for (csName in candidates) {
            try {
                val dec = Charset.forName(csName)
                    .newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                return dec.decode(ByteBuffer.wrap(raw)).toString()
            } catch (_: Throwable) {
            }
        }
        return String(raw, StandardCharsets.UTF_8)
    }

    @JvmStatic
    fun normalizeSubtitleToUtf8(raw: ByteArray?, ext: String?): ByteArray =
        decodeSubtitleText(raw).toByteArray(StandardCharsets.UTF_8)

    @JvmStatic
    fun savedSubtitleSummary(ctx: Context): String {
        return try {
            val dir = savedSubtitleDir(ctx)
            val files = dir.listFiles()
            if (files == null || files.isEmpty()) return ""
            var count = 0
            var bytes = 0L
            for (f in files) {
                if (f != null && f.isFile && !f.name.startsWith("shift_")) {
                    count++
                    bytes += f.length()
                }
            }
            if (count == 0) return ""
            val kb = max(1L, bytes / 1024L)
            "已存 $count 份 · $kb KB"
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    fun clearSavedSubtitleFiles(ctx: Context, keepPath: String?): Int {
        var removed = 0
        try {
            val dir = savedSubtitleDir(ctx)
            val files = dir.listFiles() ?: return 0
            val keep = keepPath?.trim() ?: ""
            for (f in files) {
                if (f == null || !f.isFile) continue
                if (keep.isNotEmpty() && keep == f.absolutePath) continue
                if (f.delete()) removed++
            }
        } catch (_: Throwable) {
        }
        return removed
    }

    @JvmStatic
    @Throws(Exception::class)
    fun applyDelayToSavedFile(
        ctx: Context,
        sourceFile: File?,
        format: String?,
        delayMs: Long
    ): Uri {
        if (sourceFile == null || !sourceFile.isFile) {
            throw IllegalArgumentException("字幕文件不存在")
        }
        if (delayMs == 0L) return Uri.fromFile(sourceFile)
        val raw = readFileBytes(sourceFile)
        val text = decodeSubtitleText(raw)
        val shifted = shiftSubtitleTimestamps(text, format, delayMs)
        val ext = if (format.isNullOrBlank()) "srt" else format.trim().lowercase(Locale.ROOT)
        val dir = savedSubtitleDir(ctx)
        val out = File(dir, "shift_${shortHash("${sourceFile.name}_$delayMs")}.$ext")
        FileOutputStream(out).use { it.write(shifted.toByteArray(StandardCharsets.UTF_8)) }
        return Uri.fromFile(out)
    }

    @Throws(Exception::class)
    private fun readFileBytes(f: File): ByteArray {
        FileInputStream(f).use { input ->
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(16384)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > MAX_SUBTITLE_BYTES) break
                bos.write(buf, 0, n)
            }
            return bos.toByteArray()
        }
    }

    @JvmStatic
    fun shiftSubtitleTimestamps(text: String?, ext: String?, delayMs: Long): String =
        KinoOnlineSubtitleFormatSupport.shiftSubtitleTimestamps(text, ext, delayMs)
}
