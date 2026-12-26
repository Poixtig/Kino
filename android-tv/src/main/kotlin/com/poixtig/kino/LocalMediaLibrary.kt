// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.media.KinoNfoNativeBridge
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.LinkedHashMap
import java.util.Locale
import java.util.regex.Pattern
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Local USB storage library organizer: groups scanned files into movies and episodic series,
 * merges Kodi/Emby `.nfo` metadata, converts entries into [Cms.Video], and persists an atomic
 * bounded JSON snapshot on disk.
 */
internal object LocalMediaLibrary {
    const val LOCAL_SITE_KEY = "local_drive"
    private const val CACHE_FILE = "local-drive-library-v1.json"
    private const val MAX_NFO_BYTES = 512 * 1024
    private const val MAX_CACHE_BYTES = 8 * 1024 * 1024

    private val SEASON_DIR_RX: Pattern = Pattern.compile(
        "(?i)^(?:season\\s*\\d{1,2}|s0*\\d{1,2}|第\\s*[0-9一二三四五六七八九十]+\\s*季|specials?)$",
    )
    private val YEAR_RX: Pattern = Pattern.compile("(?<![0-9])(19[4-9]\\d|20[0-3]\\d)(?![0-9])")
    private val RELEASE_CUT_RX: Pattern = Pattern.compile(
        "(?i)(?:[.\\s_\\-\\[\\(](?:2160p|1080p|720p|480p|4k|8k|hdr|hdr10|dv|dovi|web-?dl|webrip|bluray|blu-?ray|bdrip|remux|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|aac|ddp|dts|atmos|60fps|10bit|国语|粤语|中字|双语|complete|s0*\\d{1,2}e0*\\d{1,3}).*$)",
    )
    private val NFO_TITLE_RX: Pattern = Pattern.compile("(?is)<title>\\s*([^<]+?)\\s*</title>")
    private val NFO_YEAR_RX: Pattern = Pattern.compile("(?is)<year>\\s*(\\d{4})\\s*</year>")
    private val NFO_PLOT_RX: Pattern = Pattern.compile("(?is)<plot>\\s*([^<]+?)\\s*</plot>")
    private val NFO_RATING_RX: Pattern = Pattern.compile("(?is)<rating>\\s*([0-9.]+)\\s*</rating>")

    class LocalEpisode(
        name: String?,
        uri: String?,
        sizeBytes: Long,
        @JvmField val season: Int,
        @JvmField val episodeNumber: Int,
        subtitleUris: List<String>?,
    ) {
        @JvmField val name: String = name.orEmpty()
        @JvmField val uri: String = uri.orEmpty()
        @JvmField val sizeBytes: Long = sizeBytes.coerceAtLeast(0L)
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
            val video = Cms.Video()
            video.id = id
            video.title = if (title.isEmpty()) rawTitle else title
            video.poster = posterUrl
            video.year = year
            video.description = synopsis
            video.tag = if (isSeries) "本地剧集" else "本地电影"
            video.remarks = remarks
            if (doubanScore > 0.1) {
                video.doubanScore = String.format(Locale.US, "%.1f", doubanScore)
            }
            val line = Cms.Line()
            line.name = if (driveLabel.isEmpty()) "移动硬盘" else driveLabel
            for (ep in episodes) {
                val ce = Cms.Episode()
                ce.name = ep.name
                ce.url = ep.uri
                attachLocalSubtitles(ce, ep.subtitleUris)
                line.episodes.add(ce)
            }
            video.lines.add(line)
            return video
        }

        private fun attachLocalSubtitles(episode: Cms.Episode, subtitleUris: List<String>) {
            if (subtitleUris.isEmpty()) return
            try {
                val array = JSONArray()
                val cap = minOf(6, subtitleUris.size)
                for (idx in 0 until cap) {
                    val uri = subtitleUris[idx]
                    if (uri.isBlank()) continue
                    val label = subDisplayName(uri)
                    val lang = if (SubtitlePreferenceStore.detectLangBucket(label).startsWith("zh")) "zh" else "und"
                    array.put(
                        JSONObject()
                            .put("name", "本地字幕 · $label")
                            .put("url", uri)
                            .put("language", lang),
                    )
                }
                if (array.length() > 0) {
                    episode.media.put("subtitles", array)
                }
            } catch (_: JSONException) {
            }
        }
    }

    @JvmStatic
    fun localSite(driveLabel: String?): Cms.Site = Cms.Site().apply {
        key = LOCAL_SITE_KEY
        name = if (driveLabel.isNullOrBlank()) "移动硬盘" else driveLabel.trim()
        api = "local://drive"
        type = 0
        searchable = false
    }

    @JvmStatic
    fun isSeasonFolderName(name: String?): Boolean =
        name != null && SEASON_DIR_RX.matcher(name.trim()).matches()

    @JvmStatic
    fun extractCleanMediaTitle(raw: String?): String {
        if (raw == null) return ""
        val stripped = LocalDriveScanner.stripExtension(raw).trim()
        val cut = RELEASE_CUT_RX.matcher(stripped).replaceFirst("")
        val noYear = YEAR_RX.matcher(cut).replaceAll(" ")
        val cleaned = TvSeriesScraper.cleanWorkTitle(noYear)
        return cleaned.ifEmpty { stripped }
    }

    @JvmStatic
    fun extractYear(raw: String?): String {
        if (raw == null) return ""
        val matcher = YEAR_RX.matcher(raw)
        var lastYear = ""
        while (matcher.find()) {
            lastYear = matcher.group(1).orEmpty()
        }
        return lastYear
    }

    @JvmStatic
    fun detectQualityTag(raw: String?): String =
        KinoLocalMediaLibraryCodecSupport.detectQualityTag(raw)

    @JvmStatic
    fun groupScannedFiles(
        files: List<LocalDriveScanner.ScannedFile>?,
        existingById: Map<String, LocalVideoItem>?,
    ): List<LocalVideoItem> {
        if (files.isNullOrEmpty()) return Collections.emptyList()
        val buckets = LinkedHashMap<String, MutableList<LocalDriveScanner.ScannedFile>>()
        for (file in files) {
            val key = bucketKeyFor(file)
            val group = buckets[key] ?: ArrayList<LocalDriveScanner.ScannedFile>().also { buckets[key] = it }
            group.add(file)
        }
        val items = ArrayList<LocalVideoItem>(buckets.size)
        for ((bucketKey, group) in buckets) {
            when {
                group.size == 1 -> items.add(createMovieItem(group[0], existingById))
                isSeriesBucket(group) -> items.add(createSeriesItem(bucketKey, group, existingById))
                else -> group.forEach { items.add(createMovieItem(it, existingById)) }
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

    private fun bucketKeyFor(file: LocalDriveScanner.ScannedFile): String {
        if (isSeasonFolderName(file.folderName) && file.parentFolderName.isNotEmpty()) {
            val sep = maxOf(file.folderPath.lastIndexOf('/'), file.folderPath.lastIndexOf('\\'))
            if (sep > 0) return "${file.driveId}::${file.folderPath.substring(0, sep)}"
        }
        return "${file.driveId}::${file.folderPath}"
    }

    private fun isSeriesBucket(group: List<LocalDriveScanner.ScannedFile>): Boolean {
        var episodic = 0
        for (file in group) {
            if (isSeasonFolderName(file.folderName)) return true
            if (TvSeriesScraper.extractEpisodeNumber(file.fileName) > 0 ||
                TvSeriesScraper.isSpecialEpisode(file.fileName)
            ) {
                episodic++
            }
        }
        return episodic >= 2 && episodic * 2 >= group.size
    }

    private fun createMovieItem(
        file: LocalDriveScanner.ScannedFile,
        existingById: Map<String, LocalVideoItem>?,
    ): LocalVideoItem {
        val item = LocalVideoItem().apply {
            id = "local_${shortHash(file.mediaUri)}"
            driveId = file.driveId
            driveLabel = file.driveLabel
            folderPath = file.folderPath
            rawTitle = LocalDriveScanner.stripExtension(file.fileName)
            title = extractCleanMediaTitle(file.fileName)
            isSeries = false
            year = extractYear(file.fileName).ifEmpty { extractYear(file.folderName) }
            posterUrl = file.localPosterUri
            backdropUrl = file.localFanartUri
            lastModified = file.lastModified
        }
        val quality = detectQualityTag(file.fileName)
        val sizeText = if (file.sizeBytes > 0L) LocalDriveScanner.formatBytes(file.sizeBytes) else ""
        item.remarks = when {
            quality.isNotEmpty() && sizeText.isNotEmpty() -> "$quality · $sizeText"
            quality.isNotEmpty() -> quality
            else -> sizeText
        }
        item.episodes.add(LocalEpisode(item.rawTitle, file.mediaUri, file.sizeBytes, -1, -1, file.subtitleUris))
        mergeNfoFromDisk(item, file.nfoPath)
        mergePreviousScrape(item, existingById)
        return item
    }

    private fun createSeriesItem(
        bucketKey: String,
        group: List<LocalDriveScanner.ScannedFile>,
        existingById: Map<String, LocalVideoItem>?,
    ): LocalVideoItem {
        val head = group[0]
        val showFolder = when {
            isSeasonFolderName(head.folderName) && head.parentFolderName.isNotEmpty() -> head.parentFolderName
            head.folderName.isNotBlank() -> head.folderName
            else -> extractCleanMediaTitle(head.fileName)
        }
        val item = LocalVideoItem().apply {
            id = "local_${shortHash(bucketKey)}"
            driveId = head.driveId
            driveLabel = head.driveLabel
            folderPath = head.folderPath
            rawTitle = showFolder.trim()
            title = extractCleanMediaTitle(showFolder).ifEmpty { rawTitle }
            isSeries = true
            year = extractYear(showFolder)
            lastModified = head.lastModified
        }

        val rawEpisodes = ArrayList<Cms.Episode>(group.size)
        var nfoPath = ""
        var quality = ""
        for (file in group) {
            if (file.lastModified > item.lastModified) item.lastModified = file.lastModified
            if (item.posterUrl.isEmpty() && file.localPosterUri.isNotEmpty()) item.posterUrl = file.localPosterUri
            if (item.backdropUrl.isEmpty() && file.localFanartUri.isNotEmpty()) item.backdropUrl = file.localFanartUri
            if (nfoPath.isEmpty() && file.nfoPath.isNotEmpty()) nfoPath = file.nfoPath
            if (quality.isEmpty()) quality = detectQualityTag(file.fileName)
            rawEpisodes.add(
                Cms.Episode().apply {
                    name = LocalDriveScanner.stripExtension(file.fileName)
                    url = file.mediaUri
                },
            )
        }

        val scraped = TvSeriesScraper.scrapeLine(item.title, rawEpisodes, null)
        for (idx in scraped.orderedIndices(true, false, false)) {
            val file = group[idx]
            val meta = scraped.atSourceIndex(idx)
            item.episodes.add(
                LocalEpisode(
                    LocalDriveScanner.stripExtension(file.fileName),
                    file.mediaUri,
                    file.sizeBytes,
                    meta?.season ?: -1,
                    meta?.episodeNumber ?: -1,
                    file.subtitleUris,
                ),
            )
        }

        val count = if (scraped.regularCount > 0) scraped.regularCount else item.episodes.size
        item.remarks = if (quality.isNotEmpty()) "$quality · 共 $count 集" else "共 $count 集"
        mergeNfoFromDisk(item, nfoPath)
        mergePreviousScrape(item, existingById)
        return item
    }

    @JvmStatic
    fun parseNfoInto(item: LocalVideoItem?, nfoXml: String?) {
        if (item == null || nfoXml.isNullOrBlank()) return
        val nativeFields = KinoNfoNativeBridge.tryParseNfoMetadata(nfoXml)
        if (nativeFields != null && nativeFields.size >= 4) {
            if (nativeFields[0].isNotEmpty()) item.title = nativeFields[0]
            if (nativeFields[1].isNotEmpty()) item.year = nativeFields[1]
            if (nativeFields[2].isNotEmpty()) item.synopsis = nativeFields[2]
            nativeFields[3].toDoubleOrNull()?.takeIf { it > 0.0 && it <= 10.0 }?.let { item.doubanScore = it }
            return
        }
        NFO_TITLE_RX.matcher(nfoXml).takeIf { it.find() }?.group(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            item.title = it
        }
        NFO_YEAR_RX.matcher(nfoXml).takeIf { it.find() }?.group(1)?.trim()?.let { item.year = it }
        NFO_PLOT_RX.matcher(nfoXml).takeIf { it.find() }?.group(1)?.trim()?.takeIf { it.isNotEmpty() }?.let {
            item.synopsis = it
        }
        NFO_RATING_RX.matcher(nfoXml).takeIf { it.find() }?.group(1)?.trim()?.toDoubleOrNull()
            ?.takeIf { it > 0.0 && it <= 10.0 }
            ?.let { item.doubanScore = it }
    }

    private fun readBounded(file: File, maxBytes: Int): ByteArray? {
        if (!file.exists() || !file.canRead()) return null
        val size = file.length()
        if (size <= 0L || size > maxBytes.toLong()) return null
        return try {
            FileInputStream(file).use { stream ->
                val out = ByteArrayOutputStream(minOf(size.toInt(), 64 * 1024))
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = stream.read(buf)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) return null
                    out.write(buf, 0, read)
                }
                if (total == 0) null else out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun mergeNfoFromDisk(item: LocalVideoItem, nfoPath: String?) {
        if (nfoPath.isNullOrEmpty()) return
        val bytes = readBounded(File(nfoPath), MAX_NFO_BYTES) ?: return
        parseNfoInto(item, String(bytes, StandardCharsets.UTF_8))
    }

    private fun mergePreviousScrape(item: LocalVideoItem, existingById: Map<String, LocalVideoItem>?) {
        val prev = existingById?.get(item.id) ?: return
        if (item.posterUrl.isEmpty() && prev.posterUrl.isNotEmpty()) item.posterUrl = prev.posterUrl
        if (item.backdropUrl.isEmpty() && prev.backdropUrl.isNotEmpty()) item.backdropUrl = prev.backdropUrl
        if (item.synopsis.isEmpty() && prev.synopsis.isNotEmpty()) item.synopsis = prev.synopsis
        if (item.year.isEmpty() && prev.year.isNotEmpty()) item.year = prev.year
        if (item.doubanScore <= 0.1 && prev.doubanScore > 0.1) item.doubanScore = prev.doubanScore
        if (prev.title.isNotEmpty() && prev.scrapedOnline) item.title = prev.title
        item.scrapedOnline = prev.scrapedOnline
    }

    @JvmStatic
    fun loadCache(context: Context?): List<LocalVideoItem> {
        if (context == null) return Collections.emptyList()
        val bytes = readBounded(File(context.filesDir, CACHE_FILE), MAX_CACHE_BYTES)
            ?: return Collections.emptyList()
        return parseLibraryJson(String(bytes, StandardCharsets.UTF_8))
    }

    @JvmStatic
    fun saveCache(context: Context?, items: List<LocalVideoItem>?) {
        if (context == null || items == null) return
        val payload = serializeLibraryJson(items).toByteArray(StandardCharsets.UTF_8)
        val target = File(context.filesDir, CACHE_FILE)
        val staging = File(context.filesDir, "$CACHE_FILE.tmp")
        try {
            FileOutputStream(staging).use { out ->
                out.write(payload)
                out.flush()
            }
        } catch (_: Exception) {
            staging.delete()
            return
        }
        if (!staging.renameTo(target)) {
            try {
                FileOutputStream(target).use { out ->
                    out.write(payload)
                    out.flush()
                }
            } catch (_: Exception) {
            }
            staging.delete()
        }
    }

    @JvmStatic
    fun serializeLibraryJson(items: List<LocalVideoItem>?): String =
        KinoLocalMediaLibraryCodecSupport.serializeLibraryJson(items)

    @JvmStatic
    fun parseLibraryJson(raw: String?): List<LocalVideoItem> =
        KinoLocalMediaLibraryCodecSupport.parseLibraryJson(raw)

    private fun subDisplayName(uri: String): String =
        KinoLocalMediaLibraryCodecSupport.subDisplayName(uri)

    @JvmStatic
    fun shortHash(input: String?): String =
        KinoLocalMediaLibraryCodecSupport.shortHash(input)
}
