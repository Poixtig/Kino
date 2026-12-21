// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import com.poixtig.kino.media.KinoNfoNativeBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.ArrayList
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local USB hard drive media library: smart movie/series grouping, Kodi/Emby `.nfo` parsing,
 * integration with [TvSeriesScraper], conversion into standard [Cms.Video] objects for
 * native playback/detail screens, and atomic JSON disk cache.
 */
internal object LocalMediaLibrary {
    const val LOCAL_SITE_KEY = "local_drive"
    private const val CACHE_FILE = "local-drive-library-v1.json"

    private val SEASON_DIR_PATTERN: Pattern =
        Pattern.compile(
            "(?i)^(?:season\\s*\\d{1,2}|s0*\\d{1,2}|第\\s*[0-9一二三四五六七八九十]+\\s*季|specials?)$"
        )
    private val YEAR_PATTERN: Pattern =
        Pattern.compile("(?<![0-9])(19[4-9]\\d|20[0-3]\\d)(?![0-9])")
    private val RELEASE_SPLIT_PATTERN: Pattern =
        Pattern.compile(
            "(?i)(?:[.\\s_\\-\\[\\(](?:2160p|1080p|720p|480p|4k|8k|hdr|hdr10|dv|dovi|web-?dl|webrip|bluray|blu-?ray|bdrip|remux|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|aac|ddp|dts|atmos|60fps|10bit|国语|粤语|中字|双语|complete|s0*\\d{1,2}e0*\\d{1,3}).*$)"
        )
    private val NFO_TITLE: Pattern = Pattern.compile("(?is)<title>\\s*([^<]+?)\\s*</title>")
    private val NFO_YEAR: Pattern = Pattern.compile("(?is)<year>\\s*(\\d{4})\\s*</year>")
    private val NFO_PLOT: Pattern = Pattern.compile("(?is)<plot>\\s*([^<]+?)\\s*</plot>")
    private val NFO_RATING: Pattern = Pattern.compile("(?is)<rating>\\s*([0-9.]+)\\s*</rating>")

    class LocalEpisode(
        name: String?,
        uri: String?,
        sizeBytes: Long,
        @JvmField val season: Int,
        @JvmField val episodeNumber: Int,
        subtitleUris: List<String>?
    ) {
        @JvmField val name: String = name ?: ""
        @JvmField val uri: String = uri ?: ""
        @JvmField val sizeBytes: Long = Math.max(0L, sizeBytes)
        @JvmField val subtitleUris: List<String> = subtitleUris ?: Collections.emptyList()
    }

    class LocalVideoItem {
        @JvmField var id: String = ""
        @JvmField var driveId: String = ""
        @JvmField var driveLabel: String = ""
        @JvmField var folderPath: String = ""
        @JvmField var title: String = ""
        @JvmField var rawTitle: String = ""
        @JvmField var isSeries: Boolean = false
        @JvmField var posterUrl: String = ""
        @JvmField var backdropUrl: String = ""
        @JvmField var year: String = ""
        @JvmField var synopsis: String = ""
        @JvmField var doubanScore: Double = 0.0
        @JvmField var remarks: String = ""
        @JvmField var scrapedOnline: Boolean = false
        @JvmField var lastModified: Long = 0L
        @JvmField val episodes: MutableList<LocalEpisode> = ArrayList()

        fun toCmsVideo(): Cms.Video {
            val v = Cms.Video()
            v.id = id
            v.title = if (title.isEmpty()) rawTitle else title
            v.poster = posterUrl
            v.year = year
            v.description = synopsis
            v.tag = if (isSeries) "本地剧集" else "本地电影"
            v.remarks = remarks
            if (doubanScore > 0.1) {
                v.doubanScore = String.format(Locale.US, "%.1f", doubanScore)
            }
            val line = Cms.Line()
            line.name = if (driveLabel.isEmpty()) "移动硬盘" else driveLabel
            for (ep in episodes) {
                val ce = Cms.Episode()
                ce.name = ep.name
                ce.url = ep.uri
                if (ep.subtitleUris.isNotEmpty()) {
                    try {
                        val subArr = JSONArray()
                        val limit = Math.min(6, ep.subtitleUris.size)
                        for (i in 0 until limit) {
                            val subUri = ep.subtitleUris[i]
                            if (subUri.isBlank()) continue
                            val displayName = subDisplayName(subUri)
                            val langBucket = SubtitlePreferenceStore.detectLangBucket(displayName)
                            val lang = if (langBucket.startsWith("zh")) "zh" else "und"
                            subArr.put(
                                JSONObject()
                                    .put("name", "本地字幕 · $displayName")
                                    .put("url", subUri)
                                    .put("language", lang)
                            )
                        }
                        if (subArr.length() > 0) {
                            ce.media.put("subtitles", subArr)
                        }
                    } catch (_: JSONException) {
                    }
                }
                line.episodes.add(ce)
            }
            v.lines.add(line)
            return v
        }
    }

    @JvmStatic
    fun localSite(driveLabel: String?): Cms.Site {
        val site = Cms.Site()
        site.key = LOCAL_SITE_KEY
        site.name = if (driveLabel.isNullOrBlank()) "移动硬盘" else driveLabel.trim()
        site.api = "local://drive"
        site.type = 0
        site.searchable = false
        return site
    }

    @JvmStatic
    fun isSeasonFolderName(name: String?): Boolean {
        return name != null && SEASON_DIR_PATTERN.matcher(name.trim()).matches()
    }

    @JvmStatic
    fun extractCleanMediaTitle(raw: String?): String {
        if (raw == null) return ""
        var s = LocalDriveScanner.stripExtension(raw).trim()
        s = RELEASE_SPLIT_PATTERN.matcher(s).replaceFirst("")
        s = YEAR_PATTERN.matcher(s).replaceAll(" ")
        s = TvSeriesScraper.cleanWorkTitle(s)
        return if (s.isEmpty()) LocalDriveScanner.stripExtension(raw).trim() else s
    }

    @JvmStatic
    fun extractYear(raw: String?): String {
        if (raw == null) return ""
        val m = YEAR_PATTERN.matcher(raw)
        var found = ""
        while (m.find()) {
            found = m.group(1) ?: ""
        }
        return found
    }

    @JvmStatic
    fun detectQualityTag(raw: String?): String {
        return KinoLocalMediaLibraryCodecSupport.detectQualityTag(raw)
    }

    /**
     * Pure-JVM smart grouping of scanned USB files into Movies and TV Series.
     */
    @JvmStatic
    fun groupScannedFiles(
        files: List<LocalDriveScanner.ScannedFile>?,
        existingById: Map<String, LocalVideoItem>?
    ): List<LocalVideoItem> {
        if (files.isNullOrEmpty()) return Collections.emptyList()

        val buckets = LinkedHashMap<String, MutableList<LocalDriveScanner.ScannedFile>>()
        for (f in files) {
            val bucketKey = resolveBucketKey(f)
            var list = buckets[bucketKey]
            if (list == null) {
                list = ArrayList()
                buckets[bucketKey] = list
            }
            list.add(f)
        }

        val items = ArrayList<LocalVideoItem>()
        for ((key, group) in buckets) {
            if (group.size == 1) {
                items.add(buildSingleMovieItem(group[0], existingById))
            } else if (looksLikeSeriesBucket(group)) {
                items.add(buildSeriesItem(key, group, existingById))
            } else {
                // Flat movie folder: treat each file as an independent movie card!
                for (f in group) {
                    items.add(buildSingleMovieItem(f, existingById))
                }
            }
        }

        items.sortWith { a, b ->
            if (a.isSeries != b.isSeries) {
                if (a.isSeries) -1 else 1
            } else {
                a.title.compareTo(b.title, ignoreCase = true)
            }
        }
        return items
    }

    private fun resolveBucketKey(f: LocalDriveScanner.ScannedFile): String {
        if (isSeasonFolderName(f.folderName) && f.parentFolderName.isNotEmpty()) {
            val lastSlash = Math.max(f.folderPath.lastIndexOf('/'), f.folderPath.lastIndexOf('\\'))
            if (lastSlash > 0) {
                return "${f.driveId}::${f.folderPath.substring(0, lastSlash)}"
            }
        }
        return "${f.driveId}::${f.folderPath}"
    }

    private fun looksLikeSeriesBucket(group: List<LocalDriveScanner.ScannedFile>): Boolean {
        var episodeMarked = 0
        var insideSeasonDir = false
        for (f in group) {
            if (isSeasonFolderName(f.folderName)) insideSeasonDir = true
            if (TvSeriesScraper.extractEpisodeNumber(f.fileName) > 0 ||
                TvSeriesScraper.isSpecialEpisode(f.fileName)
            ) {
                episodeMarked++
            }
        }
        if (insideSeasonDir) return true
        return episodeMarked >= 2 && (episodeMarked * 2 >= group.size)
    }

    private fun buildSingleMovieItem(
        f: LocalDriveScanner.ScannedFile,
        existingById: Map<String, LocalVideoItem>?
    ): LocalVideoItem {
        val item = LocalVideoItem()
        item.id = "local_${shortHash(f.mediaUri)}"
        item.driveId = f.driveId
        item.driveLabel = f.driveLabel
        item.folderPath = f.folderPath
        item.rawTitle = LocalDriveScanner.stripExtension(f.fileName)
        item.title = extractCleanMediaTitle(f.fileName)
        item.isSeries = false
        item.year = extractYear(f.fileName)
        if (item.year.isEmpty()) item.year = extractYear(f.folderName)
        item.posterUrl = f.localPosterUri
        item.backdropUrl = f.localFanartUri
        item.lastModified = f.lastModified

        val qual = detectQualityTag(f.fileName)
        val sizeStr = if (f.sizeBytes > 0) LocalDriveScanner.formatBytes(f.sizeBytes) else ""
        item.remarks =
            when {
                qual.isNotEmpty() && sizeStr.isNotEmpty() -> "$qual · $sizeStr"
                qual.isNotEmpty() -> qual
                else -> sizeStr
            }

        item.episodes.add(
            LocalEpisode(item.rawTitle, f.mediaUri, f.sizeBytes, -1, -1, f.subtitleUris)
        )

        applyNfoMetadata(item, f.nfoPath)
        mergeCachedScrape(item, existingById)
        return item
    }

    private fun buildSeriesItem(
        bucketKey: String,
        group: List<LocalDriveScanner.ScannedFile>,
        existingById: Map<String, LocalVideoItem>?
    ): LocalVideoItem {
        val first = group[0]
        var showDirName =
            if (isSeasonFolderName(first.folderName) && first.parentFolderName.isNotEmpty()) {
                first.parentFolderName
            } else {
                first.folderName
            }
        if (showDirName.isNullOrBlank()) {
            showDirName = extractCleanMediaTitle(first.fileName)
        }

        val item = LocalVideoItem()
        item.id = "local_${shortHash(bucketKey)}"
        item.driveId = first.driveId
        item.driveLabel = first.driveLabel
        item.folderPath = first.folderPath
        item.rawTitle = showDirName.trim()
        item.title = extractCleanMediaTitle(showDirName)
        if (item.title.isEmpty()) item.title = item.rawTitle
        item.isSeries = true
        item.year = extractYear(showDirName)
        item.lastModified = first.lastModified

        val rawEps = ArrayList<Cms.Episode>(group.size)
        var localPoster = ""
        var localFanart = ""
        var nfoPath = ""
        var bestQual = ""
        for (f in group) {
            if (f.lastModified > item.lastModified) item.lastModified = f.lastModified
            if (localPoster.isEmpty() && f.localPosterUri.isNotEmpty()) {
                localPoster = f.localPosterUri
            }
            if (localFanart.isEmpty() && f.localFanartUri.isNotEmpty()) {
                localFanart = f.localFanartUri
            }
            if (nfoPath.isEmpty() && f.nfoPath.isNotEmpty()) nfoPath = f.nfoPath
            if (bestQual.isEmpty()) bestQual = detectQualityTag(f.fileName)
            val ce = Cms.Episode()
            ce.name = LocalDriveScanner.stripExtension(f.fileName)
            ce.url = f.mediaUri
            rawEps.add(ce)
        }
        item.posterUrl = localPoster
        item.backdropUrl = localFanart

        val scraped = TvSeriesScraper.scrapeLine(item.title, rawEps, null)
        val order = scraped.orderedIndices(true, false, false)
        for (idx in order) {
            val f = group[idx]
            val se = scraped.atSourceIndex(idx)
            val s = se?.season ?: -1
            val epNum = se?.episodeNumber ?: -1
            item.episodes.add(
                LocalEpisode(
                    LocalDriveScanner.stripExtension(f.fileName),
                    f.mediaUri,
                    f.sizeBytes,
                    s,
                    epNum,
                    f.subtitleUris
                )
            )
        }

        val epCount = if (scraped.regularCount > 0) scraped.regularCount else item.episodes.size
        item.remarks =
            if (bestQual.isNotEmpty()) "$bestQual · 共 $epCount 集" else "共 $epCount 集"

        applyNfoMetadata(item, nfoPath)
        mergeCachedScrape(item, existingById)
        return item
    }

    @JvmStatic
    fun parseNfoInto(item: LocalVideoItem?, nfoXml: String?) {
        if (item == null || nfoXml.isNullOrBlank()) return
        val nativeParsed = KinoNfoNativeBridge.tryParseNfoMetadata(nfoXml)
        if (nativeParsed != null && nativeParsed.size >= 4) {
            if (nativeParsed[0].isNotEmpty()) item.title = nativeParsed[0]
            if (nativeParsed[1].isNotEmpty()) item.year = nativeParsed[1]
            if (nativeParsed[2].isNotEmpty()) item.synopsis = nativeParsed[2]
            if (nativeParsed[3].isNotEmpty()) {
                try {
                    val r = nativeParsed[3].toDouble()
                    if (r > 0 && r <= 10.0) item.doubanScore = r
                } catch (_: NumberFormatException) {
                }
            }
            return
        }
        val mt = NFO_TITLE.matcher(nfoXml)
        if (mt.find()) {
            val t = mt.group(1)?.trim() ?: ""
            if (t.isNotEmpty()) item.title = t
        }
        val my = NFO_YEAR.matcher(nfoXml)
        if (my.find()) item.year = my.group(1)?.trim() ?: ""
        val mp = NFO_PLOT.matcher(nfoXml)
        if (mp.find()) {
            val p = mp.group(1)?.trim() ?: ""
            if (p.isNotEmpty()) item.synopsis = p
        }
        val mr = NFO_RATING.matcher(nfoXml)
        if (mr.find()) {
            try {
                val r = (mr.group(1)?.trim() ?: "").toDouble()
                if (r > 0 && r <= 10.0) item.doubanScore = r
            } catch (_: NumberFormatException) {
            }
        }
    }

    private fun readFileBytesBounded(file: File, maxBytes: Int): ByteArray? {
        if (!file.exists() || !file.canRead()) return null
        val len = file.length()
        if (len <= 0L || len > maxBytes.toLong()) return null
        return try {
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream(Math.min(len.toInt(), 64 * 1024))
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
                if (total == 0) null else out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun applyNfoMetadata(item: LocalVideoItem, nfoPath: String?) {
        if (nfoPath.isNullOrEmpty()) return
        val data = readFileBytesBounded(File(nfoPath), 512 * 1024) ?: return
        parseNfoInto(item, String(data, StandardCharsets.UTF_8))
    }

    private fun mergeCachedScrape(
        item: LocalVideoItem,
        existingById: Map<String, LocalVideoItem>?
    ) {
        if (existingById == null) return
        val prev = existingById[item.id] ?: return
        if (item.posterUrl.isEmpty() && prev.posterUrl.isNotEmpty()) item.posterUrl = prev.posterUrl
        if (item.backdropUrl.isEmpty() && prev.backdropUrl.isNotEmpty()) {
            item.backdropUrl = prev.backdropUrl
        }
        if (item.synopsis.isEmpty() && prev.synopsis.isNotEmpty()) item.synopsis = prev.synopsis
        if (item.year.isEmpty() && prev.year.isNotEmpty()) item.year = prev.year
        if (item.doubanScore <= 0.1 && prev.doubanScore > 0.1) item.doubanScore = prev.doubanScore
        if (prev.title.isNotEmpty() && prev.scrapedOnline) item.title = prev.title
        item.scrapedOnline = prev.scrapedOnline
    }

    @JvmStatic
    fun loadCache(context: Context?): List<LocalVideoItem> {
        if (context == null) return Collections.emptyList()
        val buf = readFileBytesBounded(File(context.filesDir, CACHE_FILE), 8 * 1024 * 1024)
            ?: return Collections.emptyList()
        return parseLibraryJson(String(buf, StandardCharsets.UTF_8))
    }

    @JvmStatic
    fun saveCache(context: Context?, items: List<LocalVideoItem>?) {
        if (context == null || items == null) return
        val bytes = serializeLibraryJson(items).toByteArray(StandardCharsets.UTF_8)
        val target = File(context.filesDir, CACHE_FILE)
        val tmp = File(context.filesDir, "$CACHE_FILE.tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
            }
        } catch (_: Exception) {
            tmp.delete()
            return
        }
        if (!tmp.renameTo(target)) {
            // Fallback overwrite on devices where rename over existing fails
            try {
                FileOutputStream(target).use { out ->
                    out.write(bytes)
                    out.flush()
                }
            } catch (_: Exception) {
            }
            tmp.delete()
        }
    }

    @JvmStatic
    fun serializeLibraryJson(items: List<LocalVideoItem>?): String {
        return KinoLocalMediaLibraryCodecSupport.serializeLibraryJson(items)
    }

    @JvmStatic
    fun parseLibraryJson(raw: String?): List<LocalVideoItem> {
        return KinoLocalMediaLibraryCodecSupport.parseLibraryJson(raw)
    }

    private fun subDisplayName(uri: String): String {
        return KinoLocalMediaLibraryCodecSupport.subDisplayName(uri)
    }

    @JvmStatic
    fun shortHash(input: String?): String {
        return KinoLocalMediaLibraryCodecSupport.shortHash(input)
    }
}
