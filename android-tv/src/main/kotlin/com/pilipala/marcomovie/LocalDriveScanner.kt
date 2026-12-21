// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.LinkedHashMap
import java.util.Locale
import kotlin.math.max
import org.json.JSONArray

/**
 * Multi-strategy external USB hard drive / U-disk discovery and bounded recursive media scanner for
 * Android TV (API 23–35). Supports direct filesystem mounts ([StorageManager],
 * `getExternalFilesDirs`, `/proc/self/mounts`) plus SAF `ACTION_OPEN_DOCUMENT_TREE` persisted tree
 * URIs.
 */
internal object LocalDriveScanner {
    const val REQ_LOCAL_DRIVE_TREE: Int = 48
    private const val PREF_FILE: String = "local_drive_library"
    private const val PREF_CUSTOM_TREES: String = "custom_tree_uris_v1"
    private const val MAX_SCAN_DEPTH: Int = 6
    private const val MAX_SCAN_FILES: Int = 8000
    private const val MIN_VIDEO_BYTES: Long = 10L * 1024L * 1024L // 10 MB skips ads/samples

    private val VIDEO_EXTENSIONS: Set<String> =
        setOf(
            "mp4", "mkv", "avi", "mov", "ts", "m2ts", "flv", "rmvb", "rm", "wmv",
            "webm", "m4v", "mpg", "mpeg", "vob", "3gp", "f4v", "strm", "iso"
        )
    private val SUBTITLE_EXTENSIONS: Set<String> = setOf("srt", "ass", "ssa", "vtt", "sup")
    private val IMAGE_EXTENSIONS: Set<String> = setOf("jpg", "jpeg", "png", "webp")

    private val SAF_PROJECTION: Array<String> =
        arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED
        )

    private class SafVideoEntry(
        val name: String,
        val uriStr: String,
        val size: Long,
        val mod: Long
    )

    class DriveRoot(
        id: String?,
        label: String?,
        path: String?,
        treeUri: String?,
        totalBytes: Long,
        freeBytes: Long,
        @JvmField val removable: Boolean
    ) {
        @JvmField val id: String = id ?: ""
        @JvmField val label: String = label ?: ""
        @JvmField val path: String = path ?: "" // filesystem path (empty if SAF tree)
        @JvmField val treeUri: String = treeUri ?: "" // SAF tree URI string (empty if filesystem)
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val freeBytes: Long = max(0L, freeBytes)

        fun isSafTree(): Boolean = path.isEmpty() && treeUri.isNotEmpty()

        fun subtitle(): String {
            if (totalBytes > 0) {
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
        subtitleUris: List<String>?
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

    /** Discovers all mounted USB / removable drives plus any user-persisted SAF folders. */
    @JvmStatic
    fun discoverDrives(context: Context?): List<DriveRoot> {
        val byKey = LinkedHashMap<String, DriveRoot>()
        var primaryInternalPath = ""
        try {
            val ext = Environment.getExternalStorageDirectory()
            if (ext != null) primaryInternalPath = ext.canonicalPath
        } catch (_: Exception) {
        }

        // 1. StorageManager.getStorageVolumes() (API 24+)
        if (context != null && Build.VERSION.SDK_INT >= 24) {
            try {
                val sm = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
                val volumes = sm?.storageVolumes
                if (volumes != null) {
                    for (vol in volumes) {
                        if (vol == null || vol.isPrimary) continue
                        val state = vol.state
                        if (state != null && Environment.MEDIA_MOUNTED != state) continue
                        val dir = resolveStorageVolumeDir(vol)
                        if (dir == null || !dir.exists() || !dir.isDirectory) continue
                        val canonical = safeCanonical(dir)
                        if (canonical == primaryInternalPath) continue
                        var desc = vol.getDescription(context)
                        if (desc.isNullOrBlank()) {
                            desc = "移动硬盘 (${dir.name})"
                        }
                        addFileDrive(byKey, canonical, desc.trim(), vol.isRemovable)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // 2. Context.getExternalFilesDirs(null) root extraction
        if (context != null) {
            try {
                val dirs = context.getExternalFilesDirs(null)
                if (dirs != null) {
                    for (i in 1 until dirs.size) {
                        val f = dirs[i] ?: continue
                        val abs = f.absolutePath
                        val idx = abs.indexOf("/Android/data/")
                        if (idx > 0) {
                            val root = File(abs.substring(0, idx))
                            if (root.exists() && root.isDirectory) {
                                val canonical = safeCanonical(root)
                                if (canonical != primaryInternalPath &&
                                    !byKey.containsKey(canonical)
                                ) {
                                    addFileDrive(
                                        byKey,
                                        canonical,
                                        "外接硬盘 · ${root.name}",
                                        true
                                    )
                                }
                            }
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }

        // 3. /proc/self/mounts scan for USB volumes on OEM TV boxes
        val mountsText = readMountsFile()
        for (mp in parseProcMounts(mountsText)) {
            val dir = File(mp)
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            val canonical = safeCanonical(dir)
            if (canonical == primaryInternalPath || byKey.containsKey(canonical)) continue
            addFileDrive(byKey, canonical, "移动硬盘 · ${dir.name}", true)
        }

        // 4. Direct scan of /storage children (catches OEM TV ROMs hiding /proc/mounts)
        val storageChildren = File("/storage").listFiles()
        if (storageChildren != null) {
            for (child in storageChildren) {
                if (child == null || !child.isDirectory || !child.canRead()) continue
                val abs = child.absolutePath
                if (!isCandidateExternalMountPath(abs)) continue
                val canonical = safeCanonical(child)
                if (canonical == primaryInternalPath || byKey.containsKey(canonical)) continue
                addFileDrive(byKey, canonical, "移动硬盘 · ${child.name}", true)
            }
        }

        // 5. User-added SAF document tree URIs
        if (context != null) {
            for (treeUriStr in loadPersistedTreeUris(context)) {
                val label = "授权目录 · ${extractTreeLabel(treeUriStr)}"
                val id = "saf:$treeUriStr"
                byKey[id] = DriveRoot(id, label, "", treeUriStr, 0L, 0L, true)
            }
        }

        return ArrayList(byKey.values)
    }

    private fun addFileDrive(
        byKey: MutableMap<String, DriveRoot>,
        canonicalPath: String,
        label: String,
        removable: Boolean
    ) {
        var total = 0L
        var free = 0L
        try {
            val stat = StatFs(canonicalPath)
            total = stat.totalBytes
            free = stat.availableBytes
        } catch (_: Throwable) {
        }
        val id = "fs:$canonicalPath"
        byKey[canonicalPath] = DriveRoot(id, label, canonicalPath, "", total, free, removable)
    }

    private fun resolveStorageVolumeDir(vol: StorageVolume): File? {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                val m = StorageVolume::class.java.getMethod("getDirectory")
                val res = m.invoke(vol)
                if (res is File) return res
            } catch (_: Throwable) {
            }
        }
        try {
            val m = StorageVolume::class.java.getMethod("getPath")
            val res = m.invoke(vol)
            if (res is String && res.trim().isNotEmpty()) {
                return File(res)
            }
        } catch (_: Throwable) {
        }
        return null
    }

    private fun safeCanonical(f: File): String =
        try {
            f.canonicalPath
        } catch (_: Exception) {
            f.absolutePath
        }

    private fun readMountsFile(): String {
        for (path in arrayOf("/proc/self/mounts", "/proc/mounts")) {
            val f = File(path)
            if (!f.exists() || !f.canRead()) continue
            val sb = StringBuilder()
            try {
                BufferedReader(FileReader(f)).use { br ->
                    var lines = 0
                    while (lines < 512) {
                        val line = br.readLine() ?: break
                        sb.append(line).append('\n')
                        lines++
                    }
                }
                return sb.toString()
            } catch (_: Exception) {
            }
        }
        return ""
    }

    @JvmStatic
    fun loadPersistedTreeUris(context: Context?): List<String> {
        val out = ArrayList<String>()
        if (context == null) return out
        val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
        val raw = sp.getString(PREF_CUSTOM_TREES, "")
        if (raw.isNullOrBlank()) return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val u = arr.optString(i, "").trim()
                if (u.isNotEmpty() && !out.contains(u)) out.add(u)
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun addPersistedTreeUri(context: Context?, uriStr: String?) {
        if (context == null || uriStr.isNullOrBlank()) return
        val trimmed = uriStr.trim()
        val cur = ArrayList(loadPersistedTreeUris(context))
        if (!cur.contains(trimmed)) {
            cur.add(trimmed)
            val arr = JSONArray()
            for (u in cur) arr.put(u)
            val sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            sp.edit().putString(PREF_CUSTOM_TREES, arr.toString()).apply()
        }
    }

    private fun extractTreeLabel(treeUriStr: String): String {
        try {
            val uri = Uri.parse(treeUriStr)
            val docId = DocumentsContract.getTreeDocumentId(uri)
            if (!docId.isNullOrBlank()) {
                val slash = docId.lastIndexOf('/')
                if (slash >= 0 && slash < docId.length - 1) {
                    return docId.substring(slash + 1)
                }
                return docId.replace(":", " ")
            }
        } catch (_: Throwable) {
        }
        return "外接目录"
    }

    /** Scans a single drive (either filesystem path or SAF document tree) for video files. */
    @JvmStatic
    fun scanDrive(context: Context?, drive: DriveRoot?): List<ScannedFile> {
        val out = ArrayList<ScannedFile>()
        if (drive == null) return out
        val counter = intArrayOf(0)
        if (drive.isSafTree()) {
            if (context != null) {
                val treeUri = Uri.parse(drive.treeUri)
                val rootDocId = DocumentsContract.getTreeDocumentId(treeUri)
                scanSafFolder(
                    context,
                    drive,
                    treeUri,
                    rootDocId,
                    drive.label,
                    drive.label,
                    "",
                    0,
                    counter,
                    out
                )
            }
        } else {
            val root = File(drive.path)
            if (root.exists() && root.isDirectory) {
                scanFsFolder(drive, root, "", 0, counter, out)
            }
        }
        return out
    }

    private fun scanFsFolder(
        drive: DriveRoot,
        dir: File,
        parentName: String,
        depth: Int,
        counter: IntArray,
        out: MutableList<ScannedFile>
    ) {
        if (depth > MAX_SCAN_DEPTH || counter[0] >= MAX_SCAN_FILES) return
        val children = dir.listFiles()
        if (children == null || children.isEmpty()) return

        val videos = ArrayList<File>()
        val subs = ArrayList<File>()
        val subDirs = ArrayList<File>()
        val imagesByBase = HashMap<String, File>()
        val nfosByBase = HashMap<String, File>()
        var folderPoster: File? = null
        var folderFanart: File? = null
        var folderNfo: File? = null

        for (child in children) {
            if (child == null) continue
            val name = child.name
            if (child.isDirectory) {
                if (!isIgnoredDirectoryName(name)) {
                    subDirs.add(child)
                }
                continue
            }
            if (!child.isFile || !child.canRead()) continue
            val ext = extensionOf(name)
            val baseLower = stripExtension(name).lowercase(Locale.ROOT)
            if (VIDEO_EXTENSIONS.contains(ext)) {
                val len = child.length()
                if ("strm" != ext && len > 0 && len < MIN_VIDEO_BYTES) {
                    continue
                }
                val lower = name.lowercase(Locale.ROOT)
                if (lower.contains("sample.") || lower.startsWith("sample-")) continue
                videos.add(child)
            } else if (SUBTITLE_EXTENSIONS.contains(ext)) {
                subs.add(child)
            } else if (IMAGE_EXTENSIONS.contains(ext)) {
                imagesByBase[baseLower] = child
                if (baseLower == "poster" ||
                    baseLower == "cover" ||
                    baseLower == "folder" ||
                    baseLower == "movie"
                ) {
                    if (folderPoster == null || baseLower == "poster") folderPoster = child
                } else if (baseLower == "fanart" ||
                    baseLower == "backdrop" ||
                    baseLower == "landscape"
                ) {
                    folderFanart = child
                }
            } else if ("nfo" == ext) {
                nfosByBase[baseLower] = child
                if (baseLower == "tvshow" || baseLower == "movie") {
                    folderNfo = child
                }
            }
        }

        // Also check common "Subs" subfolder for sibling subtitles
        for (sd in subDirs) {
            val sdLower = sd.name.lowercase(Locale.ROOT)
            if (sdLower == "subs" || sdLower == "subtitles" || sdLower == "sub") {
                val subFiles = sd.listFiles()
                if (subFiles != null) {
                    for (sf in subFiles) {
                        if (sf != null && sf.isFile && isSubtitleFileName(sf.name)) {
                            subs.add(sf)
                        }
                    }
                }
            }
        }

        val folderPath = dir.absolutePath
        val folderName = dir.name
        for (v in videos) {
            if (counter[0] >= MAX_SCAN_FILES) break
            counter[0]++
            val baseLower = stripExtension(v.name).lowercase(Locale.ROOT)
            val poster =
                imagesByBase["$baseLower-poster"] ?: imagesByBase[baseLower] ?: folderPoster
            val fanart = imagesByBase["$baseLower-fanart"] ?: folderFanart
            val nfo = nfosByBase[baseLower] ?: folderNfo

            val matchedSubs = matchSubtitlesForVideo(v.name, subs)
            out.add(
                ScannedFile(
                    drive.id,
                    drive.label,
                    v.name,
                    folderPath,
                    folderName,
                    parentName,
                    Uri.fromFile(v).toString(),
                    v.length(),
                    v.lastModified(),
                    if (poster != null) Uri.fromFile(poster).toString() else "",
                    if (fanart != null) Uri.fromFile(fanart).toString() else "",
                    nfo?.absolutePath ?: "",
                    matchedSubs
                )
            )
        }

        for (sd in subDirs) {
            if (counter[0] >= MAX_SCAN_FILES) break
            val sdLower = sd.name.lowercase(Locale.ROOT)
            if (sdLower == "subs" || sdLower == "subtitles") continue
            scanFsFolder(drive, sd, folderName, depth + 1, counter, out)
        }
    }

    private fun matchSubtitlesForVideo(videoName: String, subs: List<File>?): List<String> {
        if (subs.isNullOrEmpty()) return Collections.emptyList()
        val baseLower = stripExtension(videoName).lowercase(Locale.ROOT)
        val epNum = TvSeriesScraper.extractEpisodeNumber(videoName)
        val exact = ArrayList<String>()
        val byEp = ArrayList<String>()
        for (s in subs) {
            val sBase = stripExtension(s.name).lowercase(Locale.ROOT)
            if (sBase == baseLower || sBase.startsWith("$baseLower.")) {
                exact.add(Uri.fromFile(s).toString())
            } else if (epNum > 0 && TvSeriesScraper.extractEpisodeNumber(s.name) == epNum) {
                byEp.add(Uri.fromFile(s).toString())
            }
        }
        return if (exact.isNotEmpty()) exact else byEp
    }

    private fun scanSafFolder(
        context: Context,
        drive: DriveRoot,
        treeUri: Uri,
        docId: String,
        folderPath: String,
        folderName: String,
        parentName: String,
        depth: Int,
        counter: IntArray,
        out: MutableList<ScannedFile>
    ) {
        if (depth > MAX_SCAN_DEPTH || counter[0] >= MAX_SCAN_FILES) return
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        val subDirs = ArrayList<Array<String>>()
        val videos = ArrayList<SafVideoEntry>()
        val imagesByBase = HashMap<String, String>()
        var folderPoster = ""
        var folderFanart = ""

        var cursor: Cursor? = null
        try {
            cursor =
                context.contentResolver.query(childrenUri, SAF_PROJECTION, null, null, null)
            if (cursor == null) return
            while (cursor.moveToNext()) {
                val childDocId = cursor.getString(0)
                val name = cursor.getString(1)
                val mime = cursor.getString(2)
                val size = cursor.getLong(3)
                val mod = cursor.getLong(4)
                if (childDocId == null || name == null) continue
                if (DocumentsContract.Document.MIME_TYPE_DIR == mime) {
                    if (!isIgnoredDirectoryName(name)) {
                        subDirs.add(arrayOf(childDocId, name))
                    }
                    continue
                }
                val ext = extensionOf(name)
                val baseLower = stripExtension(name).lowercase(Locale.ROOT)
                val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, childDocId)
                if (VIDEO_EXTENSIONS.contains(ext)) {
                    if ("strm" != ext && size > 0 && size < MIN_VIDEO_BYTES) continue
                    videos.add(SafVideoEntry(name, docUri.toString(), size, mod))
                } else if (IMAGE_EXTENSIONS.contains(ext)) {
                    imagesByBase[baseLower] = docUri.toString()
                    if (baseLower == "poster" || baseLower == "cover" || baseLower == "folder") {
                        if (folderPoster.isEmpty() || baseLower == "poster") {
                            folderPoster = docUri.toString()
                        }
                    } else if (baseLower == "fanart" || baseLower == "backdrop") {
                        folderFanart = docUri.toString()
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            if (cursor != null) {
                try {
                    cursor.close()
                } catch (_: Throwable) {
                }
            }
        }

        for (v in videos) {
            if (counter[0] >= MAX_SCAN_FILES) break
            counter[0]++
            val baseLower = stripExtension(v.name).lowercase(Locale.ROOT)
            val poster =
                imagesByBase["$baseLower-poster"] ?: imagesByBase[baseLower] ?: folderPoster
            out.add(
                ScannedFile(
                    drive.id,
                    drive.label,
                    v.name,
                    folderPath,
                    folderName,
                    parentName,
                    v.uriStr,
                    v.size,
                    v.mod,
                    poster,
                    folderFanart,
                    "",
                    Collections.emptyList()
                )
            )
        }

        for (sd in subDirs) {
            if (counter[0] >= MAX_SCAN_FILES) break
            scanSafFolder(
                context,
                drive,
                treeUri,
                sd[0],
                "$folderPath/${sd[1]}",
                sd[1],
                folderName,
                depth + 1,
                counter,
                out
            )
        }
    }
}
