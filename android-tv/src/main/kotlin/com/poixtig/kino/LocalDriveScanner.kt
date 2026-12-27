// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import org.json.JSONArray
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.util.Collections
import java.util.Locale
import kotlin.math.max

/**
 * Discovers removable USB drives and user-authorized SAF document trees on Android TV (API 23–35)
 * and performs bounded recursive media scanning for videos, subtitles, artwork, and NFO sidecars.
 */
internal object LocalDriveScanner {
    const val REQ_LOCAL_DRIVE_TREE: Int = 48

    private const val PREF_FILE = "local_drive_library"
    private const val PREF_CUSTOM_TREES = "custom_tree_uris_v1"
    private const val MAX_SCAN_DEPTH = 6
    private const val MAX_SCAN_FILES = 8000
    private const val MIN_VIDEO_BYTES = 10L * 1024L * 1024L
    private const val MAX_MOUNTS_LINES = 512

    private val VIDEO_EXTS = setOf(
        "mp4", "mkv", "avi", "mov", "ts", "m2ts", "flv", "rmvb", "rm", "wmv",
        "webm", "m4v", "mpg", "mpeg", "vob", "3gp", "f4v", "strm", "iso",
    )
    private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt", "sup")
    private val IMAGE_EXTS = setOf("jpg", "jpeg", "png", "webp")
    private val POSTER_BASENAMES = setOf("poster", "cover", "folder", "movie")
    private val FANART_BASENAMES = setOf("fanart", "backdrop", "landscape")
    private val SUBS_DIR_NAMES = setOf("subs", "subtitles", "sub")

    private val SAF_COLUMNS = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE,
        DocumentsContract.Document.COLUMN_SIZE,
        DocumentsContract.Document.COLUMN_LAST_MODIFIED,
    )

    private data class SafVideo(
        val name: String,
        val uri: String,
        val size: Long,
        val lastModified: Long,
    )

    class DriveRoot(
        id: String?,
        label: String?,
        path: String?,
        treeUri: String?,
        totalBytes: Long,
        freeBytes: Long,
        @JvmField val removable: Boolean,
    ) {
        @JvmField val id: String = id ?: ""
        @JvmField val label: String = label ?: ""
        @JvmField val path: String = path ?: ""
        @JvmField val treeUri: String = treeUri ?: ""
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val freeBytes: Long = max(0L, freeBytes)

        fun isSafTree(): Boolean = path.isEmpty() && treeUri.isNotEmpty()

        fun subtitle(): String {
            if (totalBytes > 0L) {
                return "可用 ${formatBytes(freeBytes)} / 共 ${formatBytes(totalBytes)}"
            }
            return if (isSafTree()) "手动授权目录" else path
        }
    }

    class ScannedFile(
        driveId: String?,
        driveLabel: String?,
        fileName: String?,
        folderPath: String?,
        folderName: String?,
        parentFolderName: String?,
        mediaUri: String?,
        sizeBytes: Long,
        @JvmField val lastModified: Long,
        localPosterUri: String?,
        localFanartUri: String?,
        nfoPath: String?,
        subtitleUris: List<String>?,
    ) {
        @JvmField val driveId: String = driveId ?: ""
        @JvmField val driveLabel: String = driveLabel ?: ""
        @JvmField val fileName: String = fileName ?: ""
        @JvmField val folderPath: String = folderPath ?: ""
        @JvmField val folderName: String = folderName ?: ""
        @JvmField val parentFolderName: String = parentFolderName ?: ""
        @JvmField val mediaUri: String = mediaUri ?: ""
        @JvmField val sizeBytes: Long = max(0L, sizeBytes)
        @JvmField val localPosterUri: String = localPosterUri ?: ""
        @JvmField val localFanartUri: String = localFanartUri ?: ""
        @JvmField val nfoPath: String = nfoPath ?: ""
        @JvmField val subtitleUris: List<String> = subtitleUris ?: Collections.emptyList()
    }

    @JvmStatic
    fun isVideoFileName(name: String?): Boolean =
        KinoLocalDrivePathAndMountSupport.isVideoFileName(name)

    @JvmStatic
    fun isSubtitleFileName(name: String?): Boolean =
        KinoLocalDrivePathAndMountSupport.isSubtitleFileName(name)

    @JvmStatic
    fun isIgnoredDirectoryName(name: String?): Boolean =
        KinoLocalDrivePathAndMountSupport.isIgnoredDirectoryName(name)

    @JvmStatic
    fun extensionOf(name: String?): String =
        KinoLocalDrivePathAndMountSupport.extensionOf(name)

    @JvmStatic
    fun stripExtension(name: String?): String =
        KinoLocalDrivePathAndMountSupport.stripExtension(name)

    @JvmStatic
    fun formatBytes(bytes: Long): String =
        KinoLocalDrivePathAndMountSupport.formatBytes(bytes)

    @JvmStatic
    fun parseProcMounts(mountsContent: String?): List<String> =
        KinoLocalDrivePathAndMountSupport.parseProcMounts(mountsContent)

    @JvmStatic
    fun isCandidateExternalMountPath(rawPath: String?): Boolean =
        KinoLocalDrivePathAndMountSupport.isCandidateExternalMountPath(rawPath)

    @JvmStatic
    fun discoverDrives(context: Context?): List<DriveRoot> {
        val discovered = LinkedHashMap<String, DriveRoot>()
        val internalRoot = resolvePrimaryInternalPath()

        if (context != null) {
            discoverFromStorageManager(context, internalRoot, discovered)
            discoverFromExternalFilesDirs(context, internalRoot, discovered)
        }
        discoverFromProcMounts(internalRoot, discovered)
        discoverFromStorageDirectory(internalRoot, discovered)
        if (context != null) {
            for (treeUri in loadPersistedTreeUris(context)) {
                val id = "saf:$treeUri"
                discovered[id] =
                    DriveRoot(id, "授权目录 · ${resolveTreeDisplayName(treeUri)}", "", treeUri, 0L, 0L, true)
            }
        }
        return ArrayList(discovered.values)
    }

    @JvmStatic
    fun loadPersistedTreeUris(context: Context?): List<String> {
        if (context == null) return emptyList()
        val raw = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .getString(PREF_CUSTOM_TREES, "")
        if (raw.isNullOrBlank()) return emptyList()
        val uris = ArrayList<String>()
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val entry = arr.optString(i, "").trim()
                if (entry.isNotEmpty() && !uris.contains(entry)) uris.add(entry)
            }
        } catch (_: Exception) {
        }
        return uris
    }

    @JvmStatic
    fun addPersistedTreeUri(context: Context?, uriStr: String?) {
        if (context == null || uriStr.isNullOrBlank()) return
        val normalized = uriStr.trim()
        val current = ArrayList(loadPersistedTreeUris(context))
        if (current.contains(normalized)) return
        current.add(normalized)
        val arr = JSONArray()
        for (item in current) arr.put(item)
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(PREF_CUSTOM_TREES, arr.toString())
            .apply()
    }

    @JvmStatic
    fun scanDrive(context: Context?, drive: DriveRoot?): List<ScannedFile> {
        val results = ArrayList<ScannedFile>()
        if (drive == null) return results
        val count = intArrayOf(0)
        if (drive.isSafTree()) {
            if (context != null) {
                val treeUri = Uri.parse(drive.treeUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                scanSafTree(
                    context = context,
                    drive = drive,
                    treeUri = treeUri,
                    documentId = rootDocId,
                    folderPath = drive.label,
                    folderName = drive.label,
                    parentFolderName = "",
                    depth = 0,
                    counter = count,
                    out = results,
                )
            }
        } else {
            val root = File(drive.path)
            if (root.exists() && root.isDirectory) {
                scanFilesystemDir(drive, root, "", 0, count, HashSet(), results)
            }
        }
        return results
    }

    private fun resolvePrimaryInternalPath(): String =
        try {
            Environment.getExternalStorageDirectory()?.canonicalPath ?: ""
        } catch (_: Exception) {
            ""
        }

    private fun discoverFromStorageManager(
        context: Context,
        internalRoot: String,
        out: MutableMap<String, DriveRoot>,
    ) {
        if (Build.VERSION.SDK_INT < 24) return
        try {
            val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return
            for (volume in sm.storageVolumes) {
                if (volume == null || volume.isPrimary) continue
                val state = volume.state
                if (state != null && state != Environment.MEDIA_MOUNTED) continue
                val dir = resolveVolumeDirectory(volume) ?: continue
                if (!dir.exists() || !dir.isDirectory) continue
                val canonical = canonicalPathOrAbsolute(dir)
                if (canonical == internalRoot) continue
                val label = volume.getDescription(context)?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "移动硬盘 (${dir.name})"
                registerFsDrive(out, canonical, label, volume.isRemovable)
            }
        } catch (_: Throwable) {
        }
    }

    private fun discoverFromExternalFilesDirs(
        context: Context,
        internalRoot: String,
        out: MutableMap<String, DriveRoot>,
    ) {
        try {
            val dirs = context.getExternalFilesDirs(null) ?: return
            for (i in 1 until dirs.size) {
                val appDir = dirs[i] ?: continue
                val markerIdx = appDir.absolutePath.indexOf("/Android/data/")
                if (markerIdx <= 0) continue
                val volumeRoot = File(appDir.absolutePath.substring(0, markerIdx))
                if (!volumeRoot.exists() || !volumeRoot.isDirectory) continue
                val canonical = canonicalPathOrAbsolute(volumeRoot)
                if (canonical != internalRoot && !out.containsKey(canonical)) {
                    registerFsDrive(out, canonical, "外接硬盘 · ${volumeRoot.name}", true)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun discoverFromProcMounts(
        internalRoot: String,
        out: MutableMap<String, DriveRoot>,
    ) {
        val mounts = readProcMounts()
        for (mountPoint in parseProcMounts(mounts)) {
            val dir = File(mountPoint)
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            val canonical = canonicalPathOrAbsolute(dir)
            if (canonical == internalRoot || out.containsKey(canonical)) continue
            registerFsDrive(out, canonical, "移动硬盘 · ${dir.name}", true)
        }
    }

    private fun discoverFromStorageDirectory(
        internalRoot: String,
        out: MutableMap<String, DriveRoot>,
    ) {
        val children = File("/storage").listFiles() ?: return
        for (child in children) {
            if (child == null || !child.isDirectory || !child.canRead()) continue
            if (!isCandidateExternalMountPath(child.absolutePath)) continue
            val canonical = canonicalPathOrAbsolute(child)
            if (canonical == internalRoot || out.containsKey(canonical)) continue
            registerFsDrive(out, canonical, "移动硬盘 · ${child.name}", true)
        }
    }

    private fun registerFsDrive(
        out: MutableMap<String, DriveRoot>,
        canonicalPath: String,
        label: String,
        removable: Boolean,
    ) {
        var total = 0L
        var free = 0L
        try {
            val stat = StatFs(canonicalPath)
            total = stat.totalBytes
            free = stat.availableBytes
        } catch (_: Throwable) {
        }
        out[canonicalPath] =
            DriveRoot("fs:$canonicalPath", label, canonicalPath, "", total, free, removable)
    }

    private fun resolveVolumeDirectory(volume: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val res = StorageVolume::class.java.getMethod("getDirectory").invoke(volume)
                if (res is File) return res
            } catch (_: Throwable) {
            }
        }
        try {
            val res = StorageVolume::class.java.getMethod("getPath").invoke(volume)
            if (res is String && res.isNotBlank()) return File(res)
        } catch (_: Throwable) {
        }
        return null
    }

    private fun canonicalPathOrAbsolute(file: File): String =
        try {
            file.canonicalPath
        } catch (_: Exception) {
            file.absolutePath
        }

    private fun readProcMounts(): String {
        for (path in arrayOf("/proc/self/mounts", "/proc/mounts")) {
            val file = File(path)
            if (!file.exists() || !file.canRead()) continue
            try {
                BufferedReader(FileReader(file)).use { reader ->
                    val sb = StringBuilder()
                    var count = 0
                    while (count < MAX_MOUNTS_LINES) {
                        val line = reader.readLine() ?: break
                        sb.append(line).append('\n')
                        count++
                    }
                    return sb.toString()
                }
            } catch (_: Exception) {
            }
        }
        return ""
    }

    private fun resolveTreeDisplayName(treeUriStr: String): String {
        try {
            val docId = DocumentsContract.getTreeDocumentId(Uri.parse(treeUriStr))
            if (!docId.isNullOrBlank()) {
                val slash = docId.lastIndexOf('/')
                if (slash in 0 until docId.length - 1) return docId.substring(slash + 1)
                return docId.replace(":", " ")
            }
        } catch (_: Throwable) {
        }
        return "外接目录"
    }

    private fun scanFilesystemDir(
        drive: DriveRoot,
        dir: File,
        parentFolderName: String,
        depth: Int,
        counter: IntArray,
        visitedDirs: MutableSet<String>,
        out: MutableList<ScannedFile>,
    ) {
        if (depth > MAX_SCAN_DEPTH || counter[0] >= MAX_SCAN_FILES) return
        val canonicalDir = canonicalPathOrAbsolute(dir)
        if (!visitedDirs.add(canonicalDir)) return
        val entries = dir.listFiles()
        if (entries.isNullOrEmpty()) return

        // Detect Blu-ray BDMV folder layout (MovieDir/BDMV/STREAM/*.m2ts) and emit only the main feature
        val bdmvStreamDir = File(File(dir, "BDMV"), "STREAM")
        if (bdmvStreamDir.exists() && bdmvStreamDir.isDirectory) {
            val mainM2ts = bdmvStreamDir.listFiles()
                ?.filter { it != null && it.isFile && extensionOf(it.name) == "m2ts" && it.length() >= MIN_VIDEO_BYTES }
                ?.maxByOrNull { it.length() }
            if (mainM2ts != null && counter[0] < MAX_SCAN_FILES) {
                counter[0]++
                var dirPoster: File? = null
                var dirFanart: File? = null
                var dirNfo: File? = null
                val subs = ArrayList<File>()
                for (entry in entries) {
                    if (entry == null || !entry.isFile || !entry.canRead()) continue
                    val ext = extensionOf(entry.name)
                    val stem = stripExtension(entry.name).lowercase(Locale.ROOT)
                    when {
                        SUBTITLE_EXTS.contains(ext) -> subs.add(entry)
                        IMAGE_EXTS.contains(ext) && POSTER_BASENAMES.contains(stem) ->
                            if (dirPoster == null || stem == "poster") dirPoster = entry
                        IMAGE_EXTS.contains(ext) && FANART_BASENAMES.contains(stem) ->
                            dirFanart = entry
                        ext == "nfo" && (stem == "movie" || stem == "tvshow" || dirNfo == null) ->
                            dirNfo = entry
                    }
                }
                out.add(
                    ScannedFile(
                        driveId = drive.id,
                        driveLabel = drive.label,
                        fileName = "${dir.name}.m2ts",
                        folderPath = dir.absolutePath,
                        folderName = dir.name,
                        parentFolderName = parentFolderName,
                        mediaUri = Uri.fromFile(mainM2ts).toString(),
                        sizeBytes = mainM2ts.length(),
                        lastModified = mainM2ts.lastModified(),
                        localPosterUri = dirPoster?.let { Uri.fromFile(it).toString() } ?: "",
                        localFanartUri = dirFanart?.let { Uri.fromFile(it).toString() } ?: "",
                        nfoPath = dirNfo?.absolutePath ?: "",
                        subtitleUris = subs.map { Uri.fromFile(it).toString() },
                    ),
                )
                return
            }
        }

        val videos = ArrayList<File>()
        val subtitles = ArrayList<File>()
        val subDirs = ArrayList<File>()
        val imagesByStem = HashMap<String, File>()
        val nfosByStem = HashMap<String, File>()
        var dirPoster: File? = null
        var dirFanart: File? = null
        var dirNfo: File? = null

        for (entry in entries) {
            if (entry == null) continue
            val name = entry.name
            if (entry.isDirectory) {
                if (!isIgnoredDirectoryName(name)) subDirs.add(entry)
                continue
            }
            if (!entry.isFile || !entry.canRead()) continue
            val ext = extensionOf(name)
            val stem = stripExtension(name).lowercase(Locale.ROOT)
            when {
                VIDEO_EXTS.contains(ext) -> {
                    val bytes = entry.length()
                    if (ext != "strm" && bytes in 1L until MIN_VIDEO_BYTES) continue
                    val lower = name.lowercase(Locale.ROOT)
                    if (lower.contains("sample.") || lower.startsWith("sample-")) continue
                    videos.add(entry)
                }
                SUBTITLE_EXTS.contains(ext) -> subtitles.add(entry)
                IMAGE_EXTS.contains(ext) -> {
                    imagesByStem[stem] = entry
                    if (POSTER_BASENAMES.contains(stem)) {
                        if (dirPoster == null || stem == "poster") dirPoster = entry
                    } else if (FANART_BASENAMES.contains(stem)) {
                        dirFanart = entry
                    }
                }
                ext == "nfo" -> {
                    nfosByStem[stem] = entry
                    if (stem == "tvshow" || stem == "movie") dirNfo = entry
                }
            }
        }

        // Gather external subtitles from sibling Subs/Subtitles directories
        for (subDir in subDirs) {
            if (SUBS_DIR_NAMES.contains(subDir.name.lowercase(Locale.ROOT))) {
                subDir.listFiles()?.forEach { subFile ->
                    if (subFile != null && subFile.isFile && isSubtitleFileName(subFile.name)) {
                        subtitles.add(subFile)
                    }
                }
            }
        }

        val folderPath = dir.absolutePath
        val folderName = dir.name
        for (video in videos) {
            if (counter[0] >= MAX_SCAN_FILES) break
            counter[0]++
            val stem = stripExtension(video.name).lowercase(Locale.ROOT)
            val poster = imagesByStem["$stem-poster"] ?: imagesByStem[stem] ?: dirPoster
            val fanart = imagesByStem["$stem-fanart"] ?: dirFanart
            val nfo = nfosByStem[stem] ?: dirNfo
            out.add(
                ScannedFile(
                    driveId = drive.id,
                    driveLabel = drive.label,
                    fileName = video.name,
                    folderPath = folderPath,
                    folderName = folderName,
                    parentFolderName = parentFolderName,
                    mediaUri = Uri.fromFile(video).toString(),
                    sizeBytes = video.length(),
                    lastModified = video.lastModified(),
                    localPosterUri = poster?.let { Uri.fromFile(it).toString() } ?: "",
                    localFanartUri = fanart?.let { Uri.fromFile(it).toString() } ?: "",
                    nfoPath = nfo?.absolutePath ?: "",
                    subtitleUris = matchSubtitles(video.name, subtitles),
                ),
            )
        }

        for (subDir in subDirs) {
            if (counter[0] >= MAX_SCAN_FILES) break
            val lower = subDir.name.lowercase(Locale.ROOT)
            if (SUBS_DIR_NAMES.contains(lower) || lower == "bdmv" || lower == "certificate") continue
            scanFilesystemDir(drive, subDir, folderName, depth + 1, counter, visitedDirs, out)
        }
    }

    private fun matchSubtitles(videoName: String, subtitles: List<File>): List<String> {
        if (subtitles.isEmpty()) return Collections.emptyList()
        val pairs = ArrayList<Pair<String, String>>(subtitles.size)
        for (sub in subtitles) {
            pairs.add(sub.name to Uri.fromFile(sub).toString())
        }
        return matchSubtitlePairs(videoName, pairs)
    }

    private fun matchSubtitlePairs(videoName: String, subtitles: List<Pair<String, String>>): List<String> {
        if (subtitles.isEmpty()) return Collections.emptyList()
        val videoStem = stripExtension(videoName).lowercase(Locale.ROOT)
        val epNumber = TvSeriesScraper.extractEpisodeNumber(videoName)
        val exact = ArrayList<String>()
        val episodeMatched = ArrayList<String>()
        for ((subName, subUri) in subtitles) {
            val subStem = stripExtension(subName).lowercase(Locale.ROOT)
            if (subStem == videoStem || subStem.startsWith("$videoStem.")) {
                exact.add(subUri)
            } else if (epNumber > 0 && TvSeriesScraper.extractEpisodeNumber(subName) == epNumber) {
                episodeMatched.add(subUri)
            }
        }
        return if (exact.isNotEmpty()) exact else episodeMatched
    }

    private fun scanSafTree(
        context: Context,
        drive: DriveRoot,
        treeUri: Uri,
        documentId: String,
        folderPath: String,
        folderName: String,
        parentFolderName: String,
        depth: Int,
        counter: IntArray,
        out: MutableList<ScannedFile>,
    ) {
        if (depth > MAX_SCAN_DEPTH || counter[0] >= MAX_SCAN_FILES) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId)
        val subDirs = ArrayList<Pair<String, String>>()
        val videos = ArrayList<SafVideo>()
        val subtitles = ArrayList<Pair<String, String>>()
        val imagesByStem = HashMap<String, String>()
        var dirPoster = ""
        var dirFanart = ""

        try {
            context.contentResolver.query(childrenUri, SAF_COLUMNS, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val childId = cursor.getString(0) ?: continue
                    val name = cursor.getString(1) ?: continue
                    val mime = cursor.getString(2)
                    val size = cursor.getLong(3)
                    val modified = cursor.getLong(4)

                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (!isIgnoredDirectoryName(name)) subDirs.add(childId to name)
                        continue
                    }
                    val ext = extensionOf(name)
                    val stem = stripExtension(name).lowercase(Locale.ROOT)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childId).toString()
                    if (VIDEO_EXTS.contains(ext)) {
                        if (ext != "strm" && size in 1L until MIN_VIDEO_BYTES) continue
                        val lower = name.lowercase(Locale.ROOT)
                        if (lower.contains("sample.") || lower.startsWith("sample-")) continue
                        videos.add(SafVideo(name, docUri, size, modified))
                    } else if (SUBTITLE_EXTS.contains(ext)) {
                        subtitles.add(name to docUri)
                    } else if (IMAGE_EXTS.contains(ext)) {
                        imagesByStem[stem] = docUri
                        if (POSTER_BASENAMES.contains(stem)) {
                            if (dirPoster.isEmpty() || stem == "poster") dirPoster = docUri
                        } else if (FANART_BASENAMES.contains(stem)) {
                            dirFanart = docUri
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }

        // Gather external subtitles from sibling Subs/Subtitles directories in SAF trees
        for ((subDirId, subDirName) in subDirs) {
            if (!SUBS_DIR_NAMES.contains(subDirName.lowercase(Locale.ROOT))) continue
            try {
                val subChildrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, subDirId)
                context.contentResolver.query(subChildrenUri, SAF_COLUMNS, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val cid = c.getString(0) ?: continue
                        val cname = c.getString(1) ?: continue
                        if (isSubtitleFileName(cname)) {
                            val subUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, cid).toString()
                            subtitles.add(cname to subUri)
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        for (video in videos) {
            if (counter[0] >= MAX_SCAN_FILES) break
            counter[0]++
            val stem = stripExtension(video.name).lowercase(Locale.ROOT)
            val poster = imagesByStem["$stem-poster"] ?: imagesByStem[stem] ?: dirPoster
            val fanart = imagesByStem["$stem-fanart"] ?: dirFanart
            out.add(
                ScannedFile(
                    driveId = drive.id,
                    driveLabel = drive.label,
                    fileName = video.name,
                    folderPath = folderPath,
                    folderName = folderName,
                    parentFolderName = parentFolderName,
                    mediaUri = video.uri,
                    sizeBytes = video.size,
                    lastModified = video.lastModified,
                    localPosterUri = poster,
                    localFanartUri = fanart,
                    nfoPath = "",
                    subtitleUris = matchSubtitlePairs(video.name, subtitles),
                ),
            )
        }

        for ((childId, childName) in subDirs) {
            if (counter[0] >= MAX_SCAN_FILES) break
            val lower = childName.lowercase(Locale.ROOT)
            if (SUBS_DIR_NAMES.contains(lower) || lower == "certificate") continue
            scanSafTree(
                context = context,
                drive = drive,
                treeUri = treeUri,
                documentId = childId,
                folderPath = "$folderPath/$childName",
                folderName = childName,
                parentFolderName = folderName,
                depth = depth + 1,
                counter = counter,
                out = out,
            )
        }
    }
}
