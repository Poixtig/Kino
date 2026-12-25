// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.backup.KinoBackupFileIoSupport
import com.poixtig.kino.backup.KinoBackupJsonAndValidationSupport
import com.poixtig.kino.backup.SettingsBackupJsonCodec

import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Modular streaming backup export, validation, WAL-backed restore, and preference snapshot engine
 * extracted from [SettingsScreen] (Phase E3).
 */
object SettingsBackupEngine {

    @JvmField
    val KEYS: Array<String> = Prefs.KEYS

    /**
     * Unified archive capacity limit shared by backup export and backup restore so any valid
     * multi-subscription backup that exports cleanly is guaranteed readable on restore.
     */
    const val MAX_BACKUP_BYTES: Int = 64 * 1024 * 1024

    private const val BACKUP_RECOVERY_DIR = "backup-recovery"
    private const val LAST_SAFE_BACKUP_NAME = "last-safe-backup.json"

    private val EXPORT_DATA_KEYS = arrayOf(
        Prefs.SELECTED_SITE,
        Prefs.TV_PLAYER_TOOLBAR_ORDER,
        Prefs.LIVE_UDPXY_URL,
        Prefs.LIVE_EPG_URL,
        Prefs.LIVE_SOURCES_JSON,
        Prefs.WATCH_HISTORY,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY,
    )

    private val BOOKMARK_VALIDATE_KEYS = arrayOf(
        Prefs.WATCH_HISTORY,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY,
    )

    @JvmStatic
    fun defaultBackupFileName(): String = KinoSettingsSupport.defaultBackupFileName()

    @JvmStatic
    fun formatBackupSize(bytes: Long): String = KinoSettingsSupport.formatBackupSize(bytes)

    @JvmStatic
    fun lastSafeBackupFile(a: MainActivity?): File? {
        val dir = a?.configStore?.directory ?: return null
        return File(File(dir, BACKUP_RECOVERY_DIR), LAST_SAFE_BACKUP_NAME)
    }

    @Throws(IOException::class)
    private fun resolveBackupTempDir(a: MainActivity?, requested: File?): File {
        var dir = requested
        if (dir == null && a?.configStore?.directory != null) {
            dir = File(a.configStore.directory, "backup-tmp")
        }
        if (dir == null) {
            dir = File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        }
        if (!dir.exists() && !dir.mkdirs()) {
            throw IOException("无法创建备份临时目录")
        }
        return dir
    }

    private fun deleteDirectoryQuietly(dir: File?) {
        if (dir == null || !dir.exists()) return
        val children = dir.listFiles()
        if (children != null) {
            for (c in children) c.delete()
        }
        dir.delete()
    }

    /**
     * Streams a complete validated backup archive directly into a temporary file on disk,
     * serializing one subscription at a time and enforcing [MAX_BACKUP_BYTES] on exact UTF-8
     * bytes. Verifies the staged file structurally via streaming readback before returning so low-
     * memory TVs (low-memory Android TV heap) can export up to 64 MiB archives safely.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupToTempFile(a: MainActivity, tempDir: File?): File {
        val dir = resolveBackupTempDir(a, tempDir)
        val staged = File.createTempFile("kino-backup-", ".tmp", dir)
        try {
            FileOutputStream(staged).use { fos ->
                SettingsBackupJsonCodec.BoundedJsonStreamWriter(fos, MAX_BACKUP_BYTES).use { w ->
                    w.writeAscii(
                        "{\"format\":\"Kino-1\",\"schema\":\"kino-backup\",\"version\":1"
                    )
                    w.writeAscii(",\"origin\":")
                    w.writeJsonString(a.configOrigin ?: "")
                    w.writeAscii(",\"configOrigin\":")
                    w.writeJsonString(a.configOrigin ?: "")
                    w.writeAscii(",\"config\":")
                    val cfgRaw = a.config?.raw
                    if (cfgRaw != null) {
                        val cleanRaw = Cms.withoutComments(cfgRaw).trim()
                        var wroteObj = false
                        if (cleanRaw.startsWith("{") && cleanRaw.endsWith("}")) {
                            if (cleanRaw.length <= 2 * 1024 * 1024) {
                                try {
                                    val cfgObj = JSONObject(cleanRaw)
                                    w.writeUtf8Raw(cfgObj.toString())
                                    wroteObj = true
                                } catch (_: Exception) {
                                }
                            } else if (isStructurallyValidJsonObjectString(cleanRaw)) {
                                w.writeUtf8Raw(cleanRaw)
                                wroteObj = true
                            }
                        }
                        if (!wroteObj) {
                            w.writeJsonString(cfgRaw)
                        }
                    } else {
                        w.writeAscii("null")
                    }

                    w.writeAscii(",\"settings\":{")
                    var firstSetting = true
                    var allPrefs: Map<String, *>? = null
                    val prefs = a.prefs
                    if (prefs != null) {
                        for (key in KEYS) {
                            if (prefs.contains(key)) {
                                if (allPrefs == null) allPrefs = prefs.all
                                val value = allPrefs?.get(key)
                                if (value != null) {
                                    if (!firstSetting) w.writeByte(','.code)
                                    firstSetting = false
                                    w.writeJsonString(key)
                                    w.writeByte(':'.code)
                                    w.writeJsonValue(value)
                                }
                            }
                        }
                        for (dataKey in EXPORT_DATA_KEYS) {
                            val sqliteJson: String? = try {
                                when (dataKey) {
                                    Prefs.WATCH_HISTORY -> com.poixtig.kino.data.KinoWatchHistoryRepository.exportJson(a)
                                    Prefs.FAVORITES -> com.poixtig.kino.data.KinoFavoritesRepository.exportJson(a)
                                    Prefs.GLOBAL_SEARCH_HISTORY -> com.poixtig.kino.data.KinoSearchHistoryRepository.exportJson(a)
                                    else -> null
                                }
                            } catch (_: Throwable) {
                                null
                            }
                            val rawVal = sqliteJson ?: if (prefs.contains(dataKey)) (prefs.getString(dataKey, "") ?: "") else null
                            if (rawVal != null) {
                                val clean = Prefs.sanitizeUserData(dataKey, rawVal)
                                if (clean != null) {
                                    if (!firstSetting) w.writeByte(','.code)
                                    firstSetting = false
                                    w.writeJsonString(dataKey)
                                    w.writeByte(':'.code)
                                    w.writeJsonString(clean)
                                }
                            }
                        }
                        val savedLiveUrl = prefs.getString(Prefs.LIVE_URL, "") ?: ""
                        if (Cms.isHttp(savedLiveUrl)) {
                            if (!firstSetting) w.writeByte(','.code)
                            firstSetting = false
                            w.writeJsonString(Prefs.LIVE_URL)
                            w.writeByte(':'.code)
                            w.writeJsonString(Cms.normalizeHttp(savedLiveUrl))
                            w.writeByte(','.code)
                            w.writeJsonString(Prefs.LIVE_NAME)
                            w.writeByte(':'.code)
                            w.writeJsonString(prefs.getString(Prefs.LIVE_NAME, "自定义直播源") ?: "自定义直播源")
                        }
                    }

                    val configStore = a.configStore
                    if (configStore != null) {
                        val lib = ConfigLibrary(configStore.directory)
                        val entries = lib.entries()
                        val exportedIds = HashSet<String>()
                        val exportedOrigins = HashSet<String>()
                        if (entries.isNotEmpty()) {
                            if (!firstSetting) w.writeByte(','.code)
                            firstSetting = false
                            w.writeAscii("\"saved_subscriptions\":[")
                            for (i in entries.indices) {
                                val entry = entries[i]
                                val label = if (entry.name.isNullOrBlank()) entry.id else entry.name.trim()
                                var rawSub: String?
                                try {
                                    rawSub = lib.raw(entry)
                                    validateSavedSubscriptionPayload(rawSub, entry.origin, label)
                                } catch (memberErr: Exception) {
                                    throw IOException(
                                        "无法导出备份：订阅「$label」正文损坏或不可读，原备份文件已保留",
                                        memberErr
                                    )
                                }
                                if (i > 0) w.writeByte(','.code)
                                w.writeAscii("{\"id\":")
                                w.writeJsonString(entry.id)
                                w.writeAscii(",\"name\":")
                                w.writeJsonString(entry.name)
                                w.writeAscii(",\"url\":")
                                w.writeJsonString(entry.origin)
                                w.writeAscii(",\"rawContent\":")
                                w.writeJsonString(rawSub)
                                w.writeAscii(",\"enabled\":true,\"isPrivate\":false}")
                                exportedIds.add(entry.id)
                                val entryOrigin = entry.origin?.trim()
                                if (!entryOrigin.isNullOrEmpty()) {
                                    exportedOrigins.add(entryOrigin)
                                }
                                exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub))
                                // Release each raw subscription immediately before reading the next.
                                rawSub = null
                            }
                            w.writeByte(']'.code)
                        }
                        if (a.isTvDevice() && a.multiSourceStore != null) {
                            val msJson = a.multiSourceStore.exportStateJsonStrict()
                            if (msJson != null) {
                                val validated = TvMultiSourceStore.validateBackupStateJson(msJson)
                                if (validated.initialized) {
                                    for (rec in validated.subscriptions) {
                                        val matched =
                                            (rec.libraryEntryId.isNotEmpty() && exportedIds.contains(rec.libraryEntryId)) ||
                                                (rec.origin.isNotEmpty() && exportedOrigins.contains(rec.origin))
                                        if (!matched) {
                                            val recLabel = if (rec.name.isEmpty()) rec.id else rec.name
                                            throw IOException(
                                                "无法导出备份：多源订阅「$recLabel」缺少对应原文，原备份文件已保留"
                                            )
                                        }
                                    }
                                }
                                if (!firstSetting) w.writeByte(','.code)
                                firstSetting = false
                                w.writeAscii("\"tv_multi_source_state\":")
                                w.writeUtf8Raw(msJson.toString())
                            }
                        }
                    }
                    w.writeAscii("}}")
                    w.flush()
                    fos.fd.sync()
                }
            }
            verifyStagedBackupFile(staged, MAX_BACKUP_BYTES)
            return staged
        } catch (err: Throwable) {
            staged.delete()
            if (err is Exception) throw err
            throw IOException("导出备份失败：${err.message}", err)
        }
    }

    private fun isStructurallyValidJsonObjectString(text: String?): Boolean =
        KinoSettingsSupport.isStructurallyValidJsonObjectString(text)

    /** Streaming structural & size readback check for a staged backup temp file (zero DOM heap). */
    @JvmStatic
    @Throws(IOException::class)
    fun verifyStagedBackupFile(file: File?, maxBytes: Int): Long =
        KinoBackupFileIoSupport.verifyStagedBackupFile(file, maxBytes)

    @JvmStatic
    @Throws(IOException::class)
    fun encodeBackupBytes(backup: JSONObject?): ByteArray =
        KinoBackupFileIoSupport.encodeBackupBytes(backup, MAX_BACKUP_BYTES)

    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupBytes(a: MainActivity): ByteArray {
        val staged = exportBackupToTempFile(a, null)
        try {
            val len = staged.length()
            if (len > MAX_BACKUP_BYTES) {
                throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
            }
            // Allocate ONE exact-sized byte[] after streaming temp file releases all member buffers
            // so even 56+ MiB exports stay cleanly within low-memory Android TV heaps.
            val data = ByteArray(len.toInt())
            var offset = 0
            FileInputStream(staged).use { input ->
                while (offset < data.size) {
                    val n = input.read(data, offset, minOf(65536, data.size - offset))
                    if (n < 0) break
                    offset += n
                }
            }
            if (offset != data.size) {
                throw IOException("读取暂存备份文件不完整")
            }
            return data
        } finally {
            staged.delete()
        }
    }

    interface BackupExportDestination {
        @Throws(IOException::class)
        fun openExistingForRead(): InputStream?

        @Throws(IOException::class)
        fun openForWrite(): OutputStream?

        fun directLocalFileOrNull(): File?

        fun supportsSiblingNewDocument(): Boolean

        @Throws(IOException::class)
        fun openSiblingNewDocumentForWrite(suggestedName: String?): OutputStream?
    }

    class BackupExportOutcome(
        @JvmField val exportedBytes: Long,
        @JvmField val wroteSiblingDocument: Boolean,
        @JvmField val preservedExistingBeforeWrite: Boolean,
        @JvmField val localSafeCopy: File?,
    )

    @Throws(IOException::class)
    private fun streamFileToOutput(src: File, out: OutputStream) {
        KinoBackupFileIoSupport.streamFileToOutput(src, out)
    }

    @Throws(IOException::class)
    private fun atomicMoveOrCopyToFile(src: File, target: File) {
        KinoBackupFileIoSupport.atomicMoveOrCopyToFile(src, target)
    }

    @Throws(IOException::class)
    private fun atomicCopyToFile(src: File, target: File) {
        KinoBackupFileIoSupport.atomicCopyToFile(src, target)
    }

    private enum class ExistingDestStatus {
        CONFIRMED_EMPTY,
        CAPTURED_EXISTING,
        UNREADABLE_OR_UNKNOWN,
    }

    private class ExistingDestProbe(
        val status: ExistingDestStatus,
        val tempRollbackMirror: File?,
        val byteCount: Long,
    ) {
        fun cleanupMirror() {
            if (tempRollbackMirror != null && tempRollbackMirror.isFile) {
                tempRollbackMirror.delete()
            }
        }
    }

    /**
     * Checks whether [file] passes the exact same formal streaming restore preflight used by
     * real restore. Guarantees that `last-safe-backup.json` can NEVER be overwritten by an
     * unrelated or malformed JSON file.
     */
    @JvmStatic
    fun isRestorableBackupFile(a: MainActivity?, file: File?): Boolean {
        if (file == null || !file.isFile) return false
        val len = file.length()
        if (len <= 2L || len > MAX_BACKUP_BYTES) return false
        val tvMulti = a == null || (a.isTvDevice() && a.multiSourceStore != null && a.configStore != null)
        return try {
            FileInputStream(file).use { input ->
                val plan = readAndValidateBackupStream(input, tvMulti)
                plan.cleanupTempFiles()
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Probes an existing export destination before any truncating write. Strictly distinguishes:
     * - [ExistingDestStatus.CONFIRMED_EMPTY]: opened cleanly and read 0 bytes.
     * - [ExistingDestStatus.CAPTURED_EXISTING]: read >0 bytes into a temporary rollback mirror file.
     * - [ExistingDestStatus.UNREADABLE_OR_UNKNOWN]: provider refused read, returned null, errored
     *   mid-read, or exceeded [MAX_BACKUP_BYTES]. Caller MUST NOT truncate.
     */
    private fun probeExistingDestination(
        dest: BackupExportDestination?,
        recoveryDir: File?,
    ): ExistingDestProbe {
        if (dest == null) {
            return ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L)
        }
        val tmpDir = recoveryDir ?: File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        if (!tmpDir.exists()) tmpDir.mkdirs()
        var mirror: File? = null
        return try {
            dest.openExistingForRead().use { existing ->
                if (existing == null) {
                    return ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L)
                }
                mirror = File.createTempFile("rollback-mirror-", ".tmp", tmpDir)
                var total = 0L
                val buf = ByteArray(65536)
                FileOutputStream(mirror).use { out ->
                    var n: Int
                    while (existing.read(buf).also { n = it } >= 0) {
                        if (n > 0) {
                            total += n
                            if (total > MAX_BACKUP_BYTES) {
                                mirror!!.delete()
                                return ExistingDestProbe(
                                    ExistingDestStatus.UNREADABLE_OR_UNKNOWN,
                                    null,
                                    0L
                                )
                            }
                            out.write(buf, 0, n)
                        }
                    }
                    out.fd.sync()
                }
                if (total == 0L) {
                    mirror!!.delete()
                    ExistingDestProbe(ExistingDestStatus.CONFIRMED_EMPTY, null, 0L)
                } else {
                    ExistingDestProbe(ExistingDestStatus.CAPTURED_EXISTING, mirror, total)
                }
            }
        } catch (_: Throwable) {
            mirror?.delete()
            ExistingDestProbe(ExistingDestStatus.UNREADABLE_OR_UNKNOWN, null, 0L)
        }
    }

    @Throws(IOException::class)
    private fun writeSiblingNewDocument(dest: BackupExportDestination, staged: File) {
        var sibOut: OutputStream? = null
        try {
            sibOut = dest.openSiblingNewDocumentForWrite(defaultBackupFileName())
                ?: throw IOException("无法创建新备份文档")
            streamFileToOutput(staged, sibOut)
            sibOut.flush()
            sibOut.close()
            sibOut = null
        } catch (err: Throwable) {
            if (sibOut != null) {
                try {
                    sibOut.close()
                } catch (_: Throwable) {
                }
            }
            if (err is IOException) throw err
            throw IOException("写入新备份文档失败，原备份文件未改动：${err.message}", err)
        }
    }

    /**
     * Formal production export flow:
     * 1. Streams & validates the complete new backup into a local temp file BEFORE opening target.
     * 2. For direct local files, uses atomic temp+fsync+rename and updates [lastSafeBackupFile].
     * 3. For SAF / document providers: probes existing content, protects against unreadable targets,
     *    separates rollback mirror from `last-safe-backup.json`, and rolls back on write failure.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupToDestination(
        a: MainActivity,
        dest: BackupExportDestination?,
    ): BackupExportOutcome {
        if (dest == null) throw IOException("目标备份位置不可用")
        val staged = exportBackupToTempFile(a, null)
        val safeCopy = lastSafeBackupFile(a)
        val recoveryDir = safeCopy?.parentFile
        var probe: ExistingDestProbe? = null
        try {
            val exportedBytes = staged.length()
            val directFile = dest.directLocalFileOrNull()
            if (directFile != null) {
                atomicCopyToFile(staged, directFile)
                if (safeCopy != null) {
                    try {
                        atomicMoveOrCopyToFile(staged, safeCopy)
                    } catch (_: Throwable) {
                    }
                }
                return BackupExportOutcome(exportedBytes, false, false, safeCopy)
            }

            probe = probeExistingDestination(dest, recoveryDir)

            if (probe.status == ExistingDestStatus.UNREADABLE_OR_UNKNOWN) {
                if (dest.supportsSiblingNewDocument()) {
                    writeSiblingNewDocument(dest, staged)
                    if (safeCopy != null && isRestorableBackupFile(a, staged)) {
                        try {
                            atomicMoveOrCopyToFile(staged, safeCopy)
                        } catch (_: Throwable) {
                        }
                    }
                    return BackupExportOutcome(exportedBytes, true, false, safeCopy)
                }
                throw IOException("无法读取目标备份文件以确认是否安全覆盖，已中止写入以保护原文件；请另存为新文件或更换文件管理器")
            }

            val mirrorFile = probe.tempRollbackMirror
            val capturedExisting =
                probe.status == ExistingDestStatus.CAPTURED_EXISTING &&
                    mirrorFile != null &&
                    mirrorFile.isFile
            val capturedExistingRestorable =
                capturedExisting && isRestorableBackupFile(a, mirrorFile)

            if (capturedExistingRestorable && safeCopy != null && mirrorFile != null) {
                try {
                    atomicCopyToFile(mirrorFile, safeCopy)
                } catch (_: Throwable) {
                }
            }

            if (capturedExisting && dest.supportsSiblingNewDocument()) {
                writeSiblingNewDocument(dest, staged)
                if (safeCopy != null) {
                    try {
                        atomicMoveOrCopyToFile(staged, safeCopy)
                    } catch (_: Throwable) {
                    }
                }
                return BackupExportOutcome(exportedBytes, true, capturedExistingRestorable, safeCopy)
            }

            var out: OutputStream? = null
            try {
                out = dest.openForWrite() ?: throw IOException("无法写入目标备份文件")
                streamFileToOutput(staged, out)
                out.flush()
                out.close()
                out = null
            } catch (writeOrCloseErr: Throwable) {
                if (out != null) {
                    try {
                        out.close()
                    } catch (_: Throwable) {
                    }
                }
                var restoredTarget = false
                if (capturedExisting && mirrorFile != null && mirrorFile.isFile) {
                    var rb: OutputStream? = null
                    try {
                        rb = dest.openForWrite()
                        if (rb != null) {
                            streamFileToOutput(mirrorFile, rb)
                            rb.flush()
                            rb.close()
                            rb = null
                            restoredTarget = true
                        }
                    } catch (_: Throwable) {
                        if (rb != null) {
                            try {
                                rb.close()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
                val hasValidSafeCopy = isRestorableBackupFile(a, safeCopy)
                val detail = if (writeOrCloseErr.message == null) "" else "：${writeOrCloseErr.message}"
                if (restoredTarget && hasValidSafeCopy) {
                    throw IOException(
                        if (capturedExistingRestorable) {
                            "备份写入失败$detail；已自动恢复原备份文件，且本机保留安全副本"
                        } else {
                            "备份写入失败$detail；已自动恢复目标文件，本机上次有效备份副本未受影响，可在设置页直接还原"
                        },
                        writeOrCloseErr
                    )
                }
                if (restoredTarget) {
                    throw IOException("备份写入失败$detail；已自动恢复目标原文件", writeOrCloseErr)
                }
                if (hasValidSafeCopy) {
                    throw IOException(
                        "备份写入失败$detail；目标文件可能不完整，本机已保留上次有效备份副本，可在设置页直接还原",
                        writeOrCloseErr
                    )
                }
                if (writeOrCloseErr is IOException) throw writeOrCloseErr
                throw IOException("备份写入失败$detail", writeOrCloseErr)
            }

            if (safeCopy != null) {
                try {
                    atomicMoveOrCopyToFile(staged, safeCopy)
                } catch (_: Throwable) {
                }
            }
            return BackupExportOutcome(exportedBytes, false, capturedExistingRestorable, safeCopy)
        } finally {
            probe?.cleanupMirror()
            staged.delete()
        }
    }

    private fun isConfirmedEmptyContentUri(a: MainActivity?, uri: Uri?): Boolean {
        if (a == null || uri == null) return false
        var cursor: Cursor? = null
        try {
            cursor = a.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.SIZE),
                null,
                null,
                null
            )
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0) == 0L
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
        return false
    }

    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupToUri(a: MainActivity, uri: Uri?): BackupExportOutcome {
        if (uri == null) throw IOException("未选择备份保存位置")
        val localFile = if ("file".equals(uri.scheme, ignoreCase = true) && uri.path != null) {
            File(uri.path!!)
        } else {
            null
        }
        return exportBackupToDestination(
            a,
            object : BackupExportDestination {
                @Throws(IOException::class)
                override fun openExistingForRead(): InputStream {
                    return try {
                        val input = a.contentResolver.openInputStream(uri)
                        if (input == null) {
                            if (isConfirmedEmptyContentUri(a, uri)) {
                                return ByteArrayInputStream(ByteArray(0))
                            }
                            throw IOException("无法读取目标文档以确认内容")
                        }
                        input
                    } catch (e: FileNotFoundException) {
                        if (isConfirmedEmptyContentUri(a, uri)) {
                            ByteArrayInputStream(ByteArray(0))
                        } else {
                            throw IOException("目标文档暂不可读，已中止覆盖", e)
                        }
                    } catch (e: SecurityException) {
                        throw IOException("无权读取目标文档以确认是否为空", e)
                    }
                }

                @Throws(IOException::class)
                override fun openForWrite(): OutputStream? =
                    a.contentResolver.openOutputStream(uri, "wt")

                override fun directLocalFileOrNull(): File? = localFile

                override fun supportsSiblingNewDocument(): Boolean = false

                @Throws(IOException::class)
                override fun openSiblingNewDocumentForWrite(suggestedName: String?): OutputStream {
                    throw IOException("不支持同目录新建文档")
                }
            }
        )
    }

    @JvmField
    val BACKUP_RESTORE_EXECUTOR: Executor =
        KinoLanServerRuntime.openSession("kino-backup-restore", 1, 16)

    @JvmField
    val BACKUP_RESTORE_IN_FLIGHT: AtomicBoolean = AtomicBoolean(false)

    /** Package-private test hook invoked strictly during Stage 3 (post-commit UI refresh). */
    @JvmField
    @Volatile
    var restoreUiRefreshHookForTest: Runnable? = null

    @JvmStatic
    fun isBackupRestoreInFlight(): Boolean = BACKUP_RESTORE_IN_FLIGHT.get()

    class BackupRestoreMetrics(
        @JvmField val entrySource: String?,
        @JvmField val preflightMs: Long,
        @JvmField val commitMs: Long,
        @JvmField val commitThread: String?,
        @JvmField val uiPublishMs: Long,
        @JvmField val uiThread: String?,
        @JvmField val committed: Boolean,
        @JvmField val error: String?,
        @JvmField val uiRefreshError: String?,
    )

    fun interface BackupRestoreObserver {
        fun onComplete(metrics: BackupRestoreMetrics)
    }

    @JvmField
    @Volatile
    var lastRestoreObserverForTest: BackupRestoreObserver? = null

    class BackupRestoreCommitResult(
        @JvmField val committed: Boolean,
        @JvmField val useMulti: Boolean,
        @JvmField val built: TvMultiSourceStore.EffectiveBuild?,
        @JvmField val legacyConfig: Cms.Config?,
        @JvmField val origin: String?,
        @JvmField val settings: JSONObject?,
        @JvmField val commitMs: Long,
        @JvmField val workerThread: String?,
    ) {
        @JvmField
        var uiRefreshError: Throwable? = null
    }

    /**
     * Runs backup restore commit asynchronously on the dedicated serial `kino-backup-restore`
     * worker thread, guarding against repeated/concurrent confirmation taps while keeping the TV
     * main thread responsive for remote input during staging, hashing, WAL commit, and
     * effective-config rebuild.
     */
    @JvmStatic
    fun startAsyncBackupRestore(
        a: MainActivity,
        plan: BackupRestorePlan,
        preflightMs: Long,
        entrySource: String?,
        failureNotice: String?,
        observer: BackupRestoreObserver?,
    ): Boolean = KinoBackupRestoreCoordinator.startAsyncBackupRestore(
        a, plan, preflightMs, entrySource, failureNotice, observer
    )

    @JvmStatic
    fun restoreFromLocalSafeCopy(a: MainActivity) {
        restoreFromLocalSafeCopy(a, null)
    }

    @JvmStatic
    fun restoreFromLocalSafeCopy(a: MainActivity, observer: BackupRestoreObserver?) {
        if (isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…")
            return
        }
        val safeCopy = lastSafeBackupFile(a)
        if (safeCopy == null || !safeCopy.isFile || safeCopy.length() <= 0) {
            a.notice("未找到可恢复的本机安全备份副本。")
            return
        }
        BACKUP_RESTORE_EXECUTOR.execute {
            val preflightStartNs = System.nanoTime()
            try {
                val plan = FileInputStream(safeCopy).use { input ->
                    readAndValidateBackupStream(
                        input,
                        a.isTvDevice() && a.multiSourceStore != null && a.configStore != null
                    )
                }
                val preflightMs = maxOf(0L, (System.nanoTime() - preflightStartNs) / 1_000_000L)
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) {
                        plan.cleanupTempFiles()
                        return@post
                    }
                    val confirmed = AtomicBoolean(false)
                    val dlg = AppDialog.Builder(a)
                        .setTitle("从本机安全副本还原？")
                        .setMessage("将恢复上次有效导出时保存的完整配置、订阅与偏好。网盘账号保持不变。")
                        .setNegativeButton("取消") { _, _ ->
                            if (confirmed.compareAndSet(false, true)) {
                                plan.cleanupTempFiles()
                            }
                        }
                        .setPositiveButton("立即还原") { _, _ ->
                            if (!confirmed.compareAndSet(false, true)) return@setPositiveButton
                            startAsyncBackupRestore(
                                a,
                                plan,
                                preflightMs,
                                "local-safe-copy",
                                "安全副本无法还原，当前数据未改动。",
                                observer
                            )
                        }
                        .show()
                    dlg.setOnDismissListener {
                        val ui = a.ui
                        if (ui != null) {
                            ui.post {
                                if (confirmed.compareAndSet(false, true)) {
                                    plan.cleanupTempFiles()
                                }
                            }
                        } else if (confirmed.compareAndSet(false, true)) {
                            plan.cleanupTempFiles()
                        }
                    }
                }
            } catch (error: Exception) {
                AppLog.w("Settings", "read local safe backup failed", error)
                val detail = error.message
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    a.notice(
                        if (!detail.isNullOrBlank()) detail.trim() else "本机安全副本读取失败。"
                    )
                }
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun readBackupJson(input: InputStream?): JSONObject =
        KinoBackupJsonAndValidationSupport.readBackupJson(input, MAX_BACKUP_BYTES.toLong())

    @Throws(Exception::class)
    private fun validateSavedSubscriptionPayload(rawSub: String?, origin: String?, label: String?) {
        KinoBackupJsonAndValidationSupport.validateSavedSubscriptionPayload(rawSub, origin, label)
    }

    class SpooledSubscription(
        declaredId: String?,
        @JvmField val canonicalId: String?,
        @JvmField val digest: String?,
        name: String?,
        url: String?,
        @JvmField val rawFile: File?,
        @JvmField val hasDerivedKeys: Boolean,
    ) {
        @JvmField
        val declaredId: String = declaredId ?: ""

        @JvmField
        val name: String = name ?: ""

        @JvmField
        val url: String = url ?: ""
    }

    class BackupRestorePlan(
        @JvmField val origin: String?,
        @JvmField val configJson: String?,
        @JvmField val legacyConfig: Cms.Config?,
        @JvmField val settings: JSONObject?,
        @JvmField val savedSubscriptions: JSONArray?,
        @JvmField val spooledSubscriptions: List<SpooledSubscription>?,
        @JvmField val spoolTempDir: File?,
        @JvmField val multiSourceState: JSONObject?,
    ) {
        constructor(
            origin: String?,
            configJson: String?,
            legacyConfig: Cms.Config?,
            settings: JSONObject?,
            savedSubscriptions: JSONArray?,
            multiSourceState: JSONObject?,
        ) : this(
            origin,
            configJson,
            legacyConfig,
            settings,
            savedSubscriptions,
            null,
            null,
            multiSourceState
        )

        fun usesMultiSourceRestore(): Boolean = multiSourceState != null

        fun savedSubscriptionCount(): Int {
            if (spooledSubscriptions != null) return spooledSubscriptions.size
            return savedSubscriptions?.length() ?: 0
        }

        fun cleanupTempFiles() {
            if (spooledSubscriptions != null) {
                for (s in spooledSubscriptions) {
                    if (s.rawFile != null && s.rawFile.isFile) {
                        s.rawFile.delete()
                    }
                }
            }
            deleteDirectoryQuietly(spoolTempDir)
        }
    }

    /**
     * Streaming, low-memory equivalent of `validateBackupForRestore(readBackupJson(in),
     * tvMultiSourceCapable)` for memory-constrained Android TVs. Spools each
     * `saved_subscriptions[i].rawContent` to a private temp file and validates subscriptions one at
     * a time so peak heap stays under ~25 MiB even for 64 MiB archives containing CJK preferences.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun readAndValidateBackupStream(
        input: InputStream?,
        tvMultiSourceCapable: Boolean,
    ): BackupRestorePlan {
        if (input == null) throw IOException("无法打开备份文件")
        val tmpBase = File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        if (!tmpBase.exists()) tmpBase.mkdirs()
        val spooledArchive = File.createTempFile("kino-backup-stream-", ".tmp", tmpBase)
        val stageDir = File(
            tmpBase,
            "kino-backup-plan-${System.nanoTime()}-${UUID.randomUUID().toString().substring(0, 8)}"
        )
        if (!stageDir.mkdirs()) {
            spooledArchive.delete()
            throw IOException("无法创建备份还原暂存目录")
        }
        var spooledSubs: MutableList<SpooledSubscription>? = null
        var succeeded = false
        try {
            var total = 0L
            val buf = ByteArray(65536)
            FileOutputStream(spooledArchive).use { out ->
                var n: Int
                while (input.read(buf).also { n = it } >= 0) {
                    if (n > 0) {
                        total += n
                        if (total > MAX_BACKUP_BYTES) {
                            throw IOException("响应超过大小限制")
                        }
                        out.write(buf, 0, n)
                    }
                }
            }
            if (total <= 0L) throw IOException("备份文件为空")

            val rootMeta = JSONObject()
            var settings: JSONObject? = null
            val savedByCanonicalId = LinkedHashMap<String, SpooledSubscription>()
            val canonicalIdByOrigin = HashMap<String, String>()
            val seenDeclaredIds = HashSet<String>()
            val seenOrigins = HashSet<String>()

            BufferedReader(
                InputStreamReader(FileInputStream(spooledArchive), StandardCharsets.UTF_8),
                65536
            ).use { br ->
                val jr = SettingsBackupJsonCodec.BackupStreamReader(br)
                if (jr.peekTokenChar() != '{'.code) throw IOException("备份文件格式无效")
                jr.expect('{')
                if (jr.peekTokenChar() != '}'.code) {
                    while (true) {
                        val key = jr.readString()
                        jr.expect(':')
                        if ("settings" == key) {
                            val sc = jr.peekTokenChar()
                            if (sc == 'n'.code) {
                                jr.readValue()
                                settings = null
                            } else if (sc == '{'.code) {
                                jr.expect('{')
                                val settingsObj = JSONObject()
                                settings = settingsObj
                                if (jr.peekTokenChar() != '}'.code) {
                                    while (true) {
                                        val sk = jr.readString()
                                        jr.expect(':')
                                        if ("saved_subscriptions" == sk) {
                                            val arrChar = jr.peekTokenChar()
                                            if (arrChar == 'n'.code) {
                                                jr.readValue()
                                                spooledSubs = null
                                            } else if (arrChar == '['.code) {
                                                jr.expect('[')
                                                val subsList = ArrayList<SpooledSubscription>()
                                                spooledSubs = subsList
                                                if (jr.peekTokenChar() != ']'.code) {
                                                    var idx = 0
                                                    while (true) {
                                                        if (jr.peekTokenChar() != '{'.code) {
                                                            throw IOException("备份中的第 ${idx + 1} 条订阅项无效")
                                                        }
                                                        jr.expect('{')
                                                        var subId = ""
                                                        var subOrigin = ""
                                                        var subName = ""
                                                        var rawFile: File? = null
                                                        if (jr.peekTokenChar() != '}'.code) {
                                                            while (true) {
                                                                val fk = jr.readString()
                                                                jr.expect(':')
                                                                if ("rawContent" == fk) {
                                                                    if (jr.peekTokenChar() == '"'.code) {
                                                                        val targetFile = File(stageDir, "sub-$idx.json")
                                                                        rawFile = targetFile
                                                                        jr.streamStringToFile(
                                                                            targetFile,
                                                                            ConfigLibrary.MAX_SUBSCRIPTION_BYTES.toLong()
                                                                        )
                                                                    } else {
                                                                        val rv = jr.readValue()
                                                                        if (rv != null && rv !== JSONObject.NULL) {
                                                                            val targetFile = File(stageDir, "sub-$idx.json")
                                                                            rawFile = targetFile
                                                                            val b = rv.toString().toByteArray(StandardCharsets.UTF_8)
                                                                            if (b.size > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
                                                                                throw IOException("订阅正文超过 16 MB 限制")
                                                                            }
                                                                            FileOutputStream(targetFile).use { fos ->
                                                                                fos.write(b)
                                                                            }
                                                                        }
                                                                    }
                                                                } else {
                                                                    val fv = jr.readValue()
                                                                    val sv = if (fv == null || fv === JSONObject.NULL) "" else fv.toString()
                                                                    when (fk) {
                                                                        "id" -> subId = sv.trim()
                                                                        "url" -> subOrigin = sv.trim()
                                                                        "name" -> subName = sv.trim()
                                                                    }
                                                                }
                                                                val fn = jr.peekTokenChar()
                                                                if (fn == ','.code) {
                                                                    jr.readRawChar()
                                                                } else if (fn == '}'.code) {
                                                                    jr.readRawChar()
                                                                    break
                                                                } else {
                                                                    throw IOException("备份订阅对象格式无效")
                                                                }
                                                            }
                                                        } else {
                                                            jr.readRawChar()
                                                        }
                                                        val label = if (subName.isEmpty()) "#${idx + 1}" else subName
                                                        if (rawFile == null || !rawFile.isFile || rawFile.length() <= 0L) {
                                                            throw IOException("订阅正文为空：$label")
                                                        }
                                                        // Validate ONE subscription at a time and release its String immediately!
                                                        var subBytes: ByteArray? = readFileBytesBounded(
                                                            rawFile,
                                                            ConfigLibrary.MAX_SUBSCRIPTION_BYTES
                                                        )
                                                        var subRaw: String? = String(subBytes!!, StandardCharsets.UTF_8)
                                                        val digest = ConfigLibrary.hashBytes(subBytes)
                                                        subBytes = null
                                                        validateSavedSubscriptionPayload(subRaw, subOrigin, label)
                                                        val canonicalId = ConfigLibrary.identity(subOrigin, subRaw)
                                                        val hasDerived = ConfigLibrary.rawJsonHasDerivedRuntimeSiteKeys(subRaw)
                                                        subRaw = null
                                                        if (subId.isNotEmpty() && subId != canonicalId) {
                                                            throw IOException(
                                                                "备份中的第 ${idx + 1} 条订阅声明 ID 与来源地址冲突：$label"
                                                            )
                                                        }
                                                        if (subId.isNotEmpty() && !seenDeclaredIds.add(subId)) {
                                                            throw IOException("备份中的订阅正文存在重复 ID：$subId")
                                                        }
                                                        if (subOrigin.isNotEmpty() && !seenOrigins.add(subOrigin)) {
                                                            throw IOException("备份中的订阅正文存在重复来源地址：$subOrigin")
                                                        }
                                                        val entry = SpooledSubscription(
                                                            subId,
                                                            canonicalId,
                                                            digest,
                                                            subName,
                                                            subOrigin,
                                                            rawFile,
                                                            hasDerived
                                                        )
                                                        if (savedByCanonicalId.put(canonicalId, entry) != null) {
                                                            throw IOException("备份中的订阅正文存在身份冲突：$label")
                                                        }
                                                        if (subOrigin.isNotEmpty()) {
                                                            canonicalIdByOrigin[subOrigin] = canonicalId
                                                        }
                                                        subsList.add(entry)
                                                        idx++
                                                        val an = jr.peekTokenChar()
                                                        if (an == ','.code) {
                                                            jr.readRawChar()
                                                        } else if (an == ']'.code) {
                                                            jr.readRawChar()
                                                            break
                                                        } else {
                                                            throw IOException("备份订阅列表格式无效")
                                                        }
                                                    }
                                                } else {
                                                    jr.readRawChar()
                                                }
                                            } else {
                                                throw IOException("备份中的 saved_subscriptions 格式无效")
                                            }
                                        } else {
                                            settingsObj.put(sk, jr.readValue())
                                        }
                                        val sn = jr.peekTokenChar()
                                        if (sn == ','.code) {
                                            jr.readRawChar()
                                        } else if (sn == '}'.code) {
                                            jr.readRawChar()
                                            break
                                        } else {
                                            throw IOException("备份设置对象格式无效")
                                        }
                                    }
                                } else {
                                    jr.readRawChar()
                                }
                            } else {
                                jr.readValue()
                            }
                        } else {
                            rootMeta.put(key, jr.readValue())
                        }
                        val rn = jr.peekTokenChar()
                        if (rn == ','.code) {
                            jr.readRawChar()
                        } else if (rn == '}'.code) {
                            jr.readRawChar()
                            break
                        } else {
                            throw IOException("备份根对象格式无效")
                        }
                    }
                } else {
                    jr.readRawChar()
                }
            }

            if (!Prefs.isBackupObject(
                    rootMeta.optString("format", null),
                    rootMeta.optString("schema", null),
                    rootMeta.optInt("version", 0)
                )
            ) {
                throw IOException("Invalid backup")
            }
            val origin = if (rootMeta.has("origin") && rootMeta.optString("origin").isNotEmpty()) {
                rootMeta.optString("origin", "")
            } else {
                rootMeta.optString("configOrigin", "")
            }
            val configJson: String? = if (!rootMeta.has("config") || rootMeta.isNull("config")) {
                null
            } else {
                Prefs.extractBackupConfigJson(rootMeta.opt("config"))
                    ?: throw IOException("Invalid backup config")
            }
            if (settings != null) {
                validateBookmarkSettings(settings!!)
            }
            var rawMsState: JSONObject? = null
            if (tvMultiSourceCapable &&
                settings != null &&
                settings!!.has("tv_multi_source_state") &&
                !settings!!.isNull("tv_multi_source_state")
            ) {
                val msObj = settings!!.opt("tv_multi_source_state")
                if (msObj !is JSONObject) {
                    throw IOException("备份中的 tv_multi_source_state 格式无效")
                }
                rawMsState = msObj
            }
            var validatedMsState: JSONObject? = null
            if (rawMsState != null) {
                val parsedState = TvMultiSourceStore.validateBackupStateJson(rawMsState)
                if (parsedState.initialized) {
                    if (configJson != null) {
                        val trimmedCfg = Cms.withoutComments(configJson).trim()
                        if (!trimmedCfg.startsWith("{")) throw IOException("Invalid backup config")
                        JSONObject(trimmedCfg)
                    }
                    val claimedCanonicalIds = HashSet<String>()
                    val seenStateOrigins = HashSet<String>()
                    for (rec in parsedState.subscriptions) {
                        val recLabel = if (rec.name.isEmpty()) rec.id else rec.name
                        if (rec.origin.isNotEmpty() && !seenStateOrigins.add(rec.origin)) {
                            throw IOException("备份中的多源状态存在重复来源地址：${rec.origin}")
                        }
                        val matchedCanonicalId = when {
                            rec.libraryEntryId.isNotEmpty() && savedByCanonicalId.containsKey(rec.libraryEntryId) ->
                                rec.libraryEntryId
                            rec.origin.isNotEmpty() && canonicalIdByOrigin.containsKey(rec.origin) ->
                                canonicalIdByOrigin[rec.origin]
                            else -> null
                        } ?: throw IOException("备份中的多源订阅缺少对应原文：$recLabel")
                        if (rec.libraryEntryId.isNotEmpty() && rec.libraryEntryId != matchedCanonicalId) {
                            throw IOException("备份中的多源状态 ID 与订阅正文身份冲突：$recLabel")
                        }
                        val matchedSub = savedByCanonicalId[matchedCanonicalId]
                        val matchedOrigin = matchedSub?.url ?: ""
                        if (rec.origin.isNotEmpty() && matchedOrigin.isNotEmpty() && rec.origin != matchedOrigin) {
                            throw IOException("备份中的多源状态来源地址与正文不一致：$recLabel")
                        }
                        if (!claimedCanonicalIds.add(matchedCanonicalId)) {
                            throw IOException("备份中的多源状态与订阅正文存在一对多冲突：$recLabel")
                        }
                    }
                    validatedMsState = rawMsState
                }
            }
            var legacyConfig: Cms.Config? = null
            if (validatedMsState == null) {
                legacyConfig = if (configJson == null) null else Cms.parseConfig(configJson, origin)
            } else if (configJson != null) {
                try {
                    legacyConfig = Cms.parseConfig(configJson, origin)
                } catch (_: IOException) {
                }
            }
            val plan = BackupRestorePlan(
                origin,
                configJson,
                legacyConfig,
                settings,
                null,
                spooledSubs,
                stageDir,
                validatedMsState
            )
            succeeded = true
            return plan
        } finally {
            spooledArchive.delete()
            if (!succeeded) {
                spooledSubs?.forEach { s ->
                    if (s.rawFile != null && s.rawFile.isFile) {
                        s.rawFile.delete()
                    }
                }
                deleteDirectoryQuietly(stageDir)
            }
        }
    }

    @Throws(Exception::class)
    private fun validateBookmarkSettings(settings: JSONObject) {
        for (key in BOOKMARK_VALIDATE_KEYS) {
            if (!settings.has(key)) continue
            val rows = JSONArray(settings.get(key).toString())
            for (i in 0 until rows.length()) {
                if (Prefs.GLOBAL_SEARCH_HISTORY == key) {
                    if (rows.get(i) !is String) throw IOException("Invalid search history")
                } else {
                    val item = rows.getJSONObject(i)
                    if (item.optString("id").isEmpty() || item.optString("site").isEmpty()) {
                        throw IOException("Invalid bookmark")
                    }
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun readFileBytesBounded(file: File, maxBytes: Int): ByteArray =
        KinoBackupFileIoSupport.readFileBytesBounded(file, maxBytes)

    @JvmStatic
    @Throws(Exception::class)
    fun buildBackupJson(a: MainActivity): JSONObject {
        var exportedConfig: Any = JSONObject.NULL
        val cfgRaw = a.config?.raw
        if (cfgRaw != null) {
            exportedConfig = try {
                val cleanRaw = Cms.withoutComments(cfgRaw).trim()
                if (cleanRaw.startsWith("{")) JSONObject(cleanRaw) else cfgRaw
            } catch (_: Exception) {
                cfgRaw
            }
        }
        val backup = JSONObject()
            .put("format", "Kino-1")
            .put("schema", "kino-backup")
            .put("version", 1)
            .put("origin", a.configOrigin)
            .put("configOrigin", a.configOrigin)
            .put("config", exportedConfig)
        val settings = JSONObject()
        val prefs = a.prefs
        if (prefs != null) {
            val allPrefs = prefs.all
            for (key in KEYS) {
                if (prefs.contains(key)) {
                    settings.put(key, allPrefs[key])
                }
            }
            for (dataKey in EXPORT_DATA_KEYS) {
                if (prefs.contains(dataKey)) {
                    val clean = Prefs.sanitizeUserData(dataKey, prefs.getString(dataKey, "") ?: "")
                    if (clean != null) settings.put(dataKey, clean)
                }
            }
            val savedLiveUrl = prefs.getString(Prefs.LIVE_URL, "") ?: ""
            if (Cms.isHttp(savedLiveUrl)) {
                settings.put(Prefs.LIVE_URL, Cms.normalizeHttp(savedLiveUrl))
                settings.put(Prefs.LIVE_NAME, prefs.getString(Prefs.LIVE_NAME, "自定义直播源"))
            }
        }
        val configStore = a.configStore
        if (configStore != null) {
            val lib = ConfigLibrary(configStore.directory)
            val entries = lib.entries()
            val subs = JSONArray()
            val exportedIds = HashSet<String>()
            val exportedOrigins = HashSet<String>()
            for (entry in entries) {
                val label = if (entry.name.isNullOrBlank()) entry.id else entry.name.trim()
                val rawSub: String
                try {
                    rawSub = lib.raw(entry)
                    validateSavedSubscriptionPayload(rawSub, entry.origin, label)
                } catch (memberErr: Exception) {
                    throw IOException("无法导出备份：订阅「$label」正文损坏或不可读，原备份文件已保留", memberErr)
                }
                subs.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("url", entry.origin)
                        .put("rawContent", rawSub)
                        .put("enabled", true)
                        .put("isPrivate", false)
                )
                exportedIds.add(entry.id)
                val entryOrigin = entry.origin?.trim()
                if (!entryOrigin.isNullOrEmpty()) {
                    exportedOrigins.add(entryOrigin)
                }
                exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub))
            }
            if (subs.length() > 0) {
                settings.put("saved_subscriptions", subs)
            }
            if (a.isTvDevice() && a.multiSourceStore != null) {
                val msJson = a.multiSourceStore.exportStateJsonStrict()
                if (msJson != null) {
                    val validated = TvMultiSourceStore.validateBackupStateJson(msJson)
                    if (validated.initialized) {
                        for (rec in validated.subscriptions) {
                            val matched =
                                (rec.libraryEntryId.isNotEmpty() && exportedIds.contains(rec.libraryEntryId)) ||
                                    (rec.origin.isNotEmpty() && exportedOrigins.contains(rec.origin))
                            if (!matched) {
                                val recLabel = if (rec.name.isEmpty()) rec.id else rec.name
                                throw IOException("无法导出备份：多源订阅「$recLabel」缺少对应原文，原备份文件已保留")
                            }
                        }
                    }
                    settings.put("tv_multi_source_state", msJson)
                }
            }
        }
        backup.put("settings", settings)
        return backup
    }

    /**
     * Strictly validates a backup payload BEFORE touching any existing user configuration or prefs.
     * Supports legitimate TV multi-source empty-VOD backups (all subscriptions disabled, or enabled
     * parent with zero enabled VOD lines) by validating every raw saved subscription and every
     * multi-source state record (including non-empty unique IDs), while preserving strict non-empty
     * sites validation for ordinary single-source backups.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun validateBackupForRestore(
        backup: JSONObject?,
        tvMultiSourceCapable: Boolean,
    ): BackupRestorePlan {
        if (backup == null ||
            !Prefs.isBackupObject(
                backup.optString("format", null),
                backup.optString("schema", null),
                backup.optInt("version", 0)
            )
        ) {
            throw IOException("Invalid backup")
        }
        val origin = if (backup.has("origin") && backup.optString("origin").isNotEmpty()) {
            backup.optString("origin", "")
        } else {
            backup.optString("configOrigin", "")
        }
        val configJson: String? = if (!backup.has("config") || backup.isNull("config")) {
            null
        } else {
            Prefs.extractBackupConfigJson(backup.opt("config"))
                ?: throw IOException("Invalid backup config")
        }
        val settings = backup.optJSONObject("settings")
        val savedSubscriptions: JSONArray? =
            if (settings != null &&
                settings.has("saved_subscriptions") &&
                !settings.isNull("saved_subscriptions")
            ) {
                val rawSavedObj = settings.opt("saved_subscriptions")
                if (rawSavedObj !is JSONArray) {
                    throw IOException("备份中的 saved_subscriptions 格式无效")
                }
                rawSavedObj
            } else {
                null
            }
        val savedByCanonicalId = LinkedHashMap<String, JSONObject>()
        val canonicalIdByOrigin = HashMap<String, String>()
        val seenDeclaredIds = HashSet<String>()
        val seenOrigins = HashSet<String>()
        if (savedSubscriptions != null) {
            for (i in 0 until savedSubscriptions.length()) {
                val sub = savedSubscriptions.optJSONObject(i)
                    ?: throw IOException("备份中的第 ${i + 1} 条订阅项无效")
                val subRaw = sub.optString("rawContent", "")
                val subOrigin = sub.optString("url", "").trim()
                val subName = sub.optString("name", "").trim()
                val label = if (subName.isEmpty()) "#${i + 1}" else subName
                validateSavedSubscriptionPayload(subRaw, subOrigin, label)
                val canonicalId = ConfigLibrary.identity(subOrigin, subRaw)
                val subId = sub.optString("id", "").trim()
                if (subId.isNotEmpty() && subId != canonicalId) {
                    throw IOException("备份中的第 ${i + 1} 条订阅声明 ID 与来源地址冲突：$label")
                }
                if (subId.isNotEmpty() && !seenDeclaredIds.add(subId)) {
                    throw IOException("备份中的订阅正文存在重复 ID：$subId")
                }
                if (subOrigin.isNotEmpty() && !seenOrigins.add(subOrigin)) {
                    throw IOException("备份中的订阅正文存在重复来源地址：$subOrigin")
                }
                if (savedByCanonicalId.put(canonicalId, sub) != null) {
                    throw IOException("备份中的订阅正文存在身份冲突：$label")
                }
                if (subOrigin.isNotEmpty()) {
                    canonicalIdByOrigin[subOrigin] = canonicalId
                }
            }
        }
        if (settings != null) {
            validateBookmarkSettings(settings)
        }

        var rawMsState: JSONObject? = null
        if (tvMultiSourceCapable &&
            settings != null &&
            settings.has("tv_multi_source_state") &&
            !settings.isNull("tv_multi_source_state")
        ) {
            val msObj = settings.opt("tv_multi_source_state")
            if (msObj !is JSONObject) {
                throw IOException("备份中的 tv_multi_source_state 格式无效")
            }
            rawMsState = msObj
        }
        var validatedMsState: JSONObject? = null
        if (rawMsState != null) {
            val parsedState = TvMultiSourceStore.validateBackupStateJson(rawMsState)
            if (parsedState.initialized) {
                if (configJson != null) {
                    val trimmedCfg = Cms.withoutComments(configJson).trim()
                    if (!trimmedCfg.startsWith("{")) throw IOException("Invalid backup config")
                    JSONObject(trimmedCfg)
                }
                val claimedCanonicalIds = HashSet<String>()
                val seenStateOrigins = HashSet<String>()
                for (rec in parsedState.subscriptions) {
                    val recLabel = if (rec.name.isEmpty()) rec.id else rec.name
                    if (rec.origin.isNotEmpty() && !seenStateOrigins.add(rec.origin)) {
                        throw IOException("备份中的多源状态存在重复来源地址：${rec.origin}")
                    }
                    val matchedCanonicalId = when {
                        rec.libraryEntryId.isNotEmpty() && savedByCanonicalId.containsKey(rec.libraryEntryId) ->
                            rec.libraryEntryId
                        rec.origin.isNotEmpty() && canonicalIdByOrigin.containsKey(rec.origin) ->
                            canonicalIdByOrigin[rec.origin]
                        else -> null
                    } ?: throw IOException("备份中的多源订阅缺少对应原文：$recLabel")
                    if (rec.libraryEntryId.isNotEmpty() && rec.libraryEntryId != matchedCanonicalId) {
                        throw IOException("备份中的多源状态 ID 与订阅正文身份冲突：$recLabel")
                    }
                    val matchedSub = savedByCanonicalId[matchedCanonicalId]
                    val matchedOrigin = matchedSub?.optString("url", "")?.trim() ?: ""
                    if (rec.origin.isNotEmpty() && matchedOrigin.isNotEmpty() && rec.origin != matchedOrigin) {
                        throw IOException("备份中的多源状态来源地址与正文不一致：$recLabel")
                    }
                    if (!claimedCanonicalIds.add(matchedCanonicalId)) {
                        throw IOException("备份中的多源状态与订阅正文存在一对多冲突：$recLabel")
                    }
                }
                validatedMsState = rawMsState
            }
        }

        var legacyConfig: Cms.Config? = null
        if (validatedMsState == null) {
            legacyConfig = if (configJson == null) null else Cms.parseConfig(configJson, origin)
        } else if (configJson != null) {
            try {
                legacyConfig = Cms.parseConfig(configJson, origin)
            } catch (_: IOException) {
                // Zero-VOD multi-source state is valid; runtime config will be rebuilt from raw subs.
            }
        }
        return BackupRestorePlan(
            origin, configJson, legacyConfig, settings, savedSubscriptions, validatedMsState
        )
    }

    /**
     * Stages subscription files (Phase 1) and atomically commits files + preferences inside a
     * durable WAL transaction (Phase 2). Safe to run entirely on a background worker thread (no
     * View/UI calls).
     */
    @JvmStatic
    @Throws(Exception::class)
    fun commitBackupRestoreOnWorker(
        a: MainActivity,
        plan: BackupRestorePlan?,
    ): BackupRestoreCommitResult {
        if (plan == null) throw IOException("还原计划为空")
        val startNs = System.nanoTime()
        val workerName = Thread.currentThread().name
        val lib = if (a.configStore != null) ConfigLibrary(a.configStore.directory) else null
        var stagedBatch: ConfigLibrary.StagedRestoreBatch? = null
        val useMulti = plan.usesMultiSourceRestore() &&
            a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null

        // Stage 1: pre-commit staging of immutable subscription content files.
        if (plan.spooledSubscriptions != null && lib != null) {
            val inputs = ArrayList<ConfigLibrary.StagedSubInput>(plan.spooledSubscriptions.size)
            val now = System.currentTimeMillis()
            for (idx in plan.spooledSubscriptions.indices) {
                val sub = plan.spooledSubscriptions[idx]
                if (sub.rawFile == null || !sub.rawFile.isFile) {
                    throw IOException("备份订阅暂存文件缺失")
                }
                inputs.add(
                    ConfigLibrary.StagedSubInput(
                        sub.rawFile,
                        sub.canonicalId,
                        sub.digest,
                        sub.hasDerivedKeys,
                        sub.url,
                        if (sub.name.isEmpty()) "已恢复的订阅" else sub.name,
                        "",
                        now + idx
                    )
                )
            }
            stagedBatch = lib.stageRestoreBatch(inputs, useMulti)
        } else if (plan.savedSubscriptions != null && lib != null) {
            val inputs = ArrayList<ConfigLibrary.StagedSubInput>(plan.savedSubscriptions.length())
            val now = System.currentTimeMillis()
            for (idx in 0 until plan.savedSubscriptions.length()) {
                val sub = plan.savedSubscriptions.optJSONObject(idx) ?: throw IOException("备份订阅项无效")
                val subRaw = sub.optString("rawContent", "")
                if (subRaw.trim().isEmpty()) throw IOException("备份订阅正文为空")
                inputs.add(
                    ConfigLibrary.StagedSubInput(
                        subRaw,
                        sub.optString("url", ""),
                        sub.optString("name", "已恢复的订阅"),
                        "",
                        now + idx
                    )
                )
            }
            stagedBatch = lib.stageRestoreBatch(inputs, useMulti)
        }

        // Stage 2: WAL-guarded file + preference commit.
        var tx: ConfigLibrary.RestoreTransaction? = null
        var prefsPersisted = false
        var committed = false
        try {
            if (useMulti && lib != null) {
                val stagedEntries = stagedBatch?.entries ?: lib.entries()
                val stagedState = a.multiSourceStore.prepareBackupRestore(
                    stagedEntries, plan.multiSourceState
                )
                val preferred = a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
                val avail = if (a.ui != null) {
                    TvMultiSourceStore.SiteAvailability { cfg, st ->
                        SourceController.available(a, cfg, st)
                    }
                } else {
                    null
                }
                val built = a.multiSourceStore.buildEffectiveConfigFromSnapshot(
                    lib, stagedEntries, stagedState, preferred, avail
                )
                val newStateJson = stagedState.toJson().toString()
                val newConfigRaw = built?.config?.raw

                tx = ConfigLibrary.beginAndWriteRestoreTransaction(
                    a.configStore.directory,
                    stagedBatch?.newIndexJson,
                    newStateJson,
                    newConfigRaw,
                    stagedBatch?.createdFiles
                )
                val prefsSnap = buildRestorablePrefsJson(plan.settings)
                tx.markCommittingPrefs(prefsSnap?.toString())
                restoreSettingsPreferencesOnly(a, plan.settings, tx)
                prefsPersisted = true
                tx.markPrefsPersisted()
                tx.finalizeCommit()
                committed = true
                a.multiSourceStore.invalidateCache()
                val commitMs = maxOf(0L, (System.nanoTime() - startNs) / 1_000_000L)
                return BackupRestoreCommitResult(
                    true,
                    true,
                    built,
                    null,
                    if (built != null) built.effectiveOrigin else plan.origin,
                    plan.settings,
                    commitMs,
                    workerName
                )
            }

            if (a.configStore != null &&
                (stagedBatch != null || plan.legacyConfig?.raw != null)
            ) {
                tx = ConfigLibrary.beginAndWriteRestoreTransaction(
                    a.configStore.directory,
                    stagedBatch?.newIndexJson,
                    null,
                    plan.legacyConfig?.raw,
                    stagedBatch?.createdFiles
                )
                val prefsSnap = buildRestorablePrefsJson(plan.settings)
                tx.markCommittingPrefs(prefsSnap?.toString())
            }
            restoreSettingsPreferencesOnly(a, plan.settings, tx)
            prefsPersisted = true
            if (tx != null) {
                tx.markPrefsPersisted()
                tx.finalizeCommit()
            }
            committed = true
            a.multiSourceStore?.invalidateCache()
            val commitMs = maxOf(0L, (System.nanoTime() - startNs) / 1_000_000L)
            return BackupRestoreCommitResult(
                true,
                false,
                null,
                plan.legacyConfig,
                plan.origin,
                plan.settings,
                commitMs,
                workerName
            )
        } catch (kill: ConfigLibrary.SimulatedProcessKill) {
            // Deliberately keep WAL on disk to exercise cold-start crash recovery.
            throw kill
        } catch (err: Throwable) {
            if (!committed) {
                if (prefsPersisted) {
                    tx?.abandonFinalizeKeepForwardWal()
                } else if (tx != null) {
                    tx.rollback()
                } else {
                    stagedBatch?.cleanupCreatedFiles()
                }
                a.multiSourceStore?.invalidateCache()
            }
            if (err is Exception) throw err
            throw IOException("备份还原失败，已保留原数据：${err.message}", err)
        }
    }

    /**
     * Stage 3: post-commit runtime & UI publication. Committed disk state is NEVER rolled back or
     * cleaned up if UI refresh fails; any refresh error is caught, logged, and returned so callers
     * can report it cleanly while preserving the newly committed data.
     */
    @JvmStatic
    fun publishBackupRestoreUi(
        a: MainActivity,
        result: BackupRestoreCommitResult,
        oldScale: Int,
    ): Throwable? = KinoBackupRestoreCoordinator.publishBackupRestoreUi(a, result, oldScale)

    /**
     * Synchronous facade used by tests and direct callers: executes Stage 1 + Stage 2 atomically,
     * then executes Stage 3 UI publication in a separate try/catch so a post-commit UI refresh
     * error can never roll back or delete committed subscription files.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun applyBackupRestore(
        a: MainActivity,
        plan: BackupRestorePlan?,
    ): TvMultiSourceStore.EffectiveBuild? {
        val res = commitBackupRestoreOnWorker(a, plan)
        publishBackupRestoreUi(a, res, -1)
        return res.built
    }

    @JvmStatic
    fun result(a: MainActivity, request: Int, uri: Uri?) {
        result(a, request, uri, null)
    }

    @JvmStatic
    fun result(
        a: MainActivity,
        request: Int,
        uri: Uri?,
        observer: BackupRestoreObserver?,
    ) {
        if (a.privateMode && (request == 45 || request == 46)) return
        if ((request == 45 || request == 46) && isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…")
            return
        }
        val executor = if (request == 46) BACKUP_RESTORE_EXECUTOR else a.worker
        executor.execute {
            try {
                if (request == 44) {
                    if (uri == null) throw IOException("未选择壁纸文件")
                    a.contentResolver.openInputStream(uri).use { input ->
                        SettingsScreen.saveWallpaper(a, input)
                    }
                } else if (request == 45) {
                    exportBackupToUri(a, uri)
                } else if (request == 46) {
                    if (uri == null) throw IOException("未选择备份文件")
                    val preflightStartNs = System.nanoTime()
                    val plan = a.contentResolver.openInputStream(uri).use { input ->
                        readAndValidateBackupStream(
                            input,
                            a.isTvDevice() && a.multiSourceStore != null && a.configStore != null
                        )
                    }
                    val preflightMs = maxOf(0L, (System.nanoTime() - preflightStartNs) / 1_000_000L)
                    a.ui?.post {
                        if (a.isFinishing || a.isDestroyed) {
                            plan.cleanupTempFiles()
                            return@post
                        }
                        val confirmed = AtomicBoolean(false)
                        val dlg = AppDialog.Builder(a)
                            .setTitle("还原备份？")
                            .setMessage("将替换本机来源配置与外观、播放偏好。网盘账号保持不变。")
                            .setNegativeButton("取消") { _, _ ->
                                if (confirmed.compareAndSet(false, true)) {
                                    plan.cleanupTempFiles()
                                }
                            }
                            .setPositiveButton("还原") { _, _ ->
                                if (!confirmed.compareAndSet(false, true)) return@setPositiveButton
                                startAsyncBackupRestore(
                                    a,
                                    plan,
                                    preflightMs,
                                    "external-file",
                                    "备份无法还原，当前数据未改动。",
                                    observer
                                )
                            }
                            .show()
                        dlg.setOnDismissListener {
                            val ui = a.ui
                            if (ui != null) {
                                ui.post {
                                    if (confirmed.compareAndSet(false, true)) {
                                        plan.cleanupTempFiles()
                                    }
                                }
                            } else if (confirmed.compareAndSet(false, true)) {
                                plan.cleanupTempFiles()
                            }
                        }
                    }
                    return@execute
                }
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    a.refresh()
                    a.toast(if (request == 45) "备份已保存" else "壁纸已更新")
                }
            } catch (error: Exception) {
                AppLog.w("Settings", "file result $request failed", error)
                val detail = error.message
                val msg = if (!detail.isNullOrBlank()) {
                    detail.trim()
                } else {
                    "文件无法处理。请检查文件格式与可用存储空间。"
                }
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    a.notice(msg)
                }
            }
        }
    }

    @JvmField
    val RESTORE_DATA_KEYS: Array<String> = arrayOf(
        Prefs.SELECTED_SITE,
        Prefs.TV_PLAYER_TOOLBAR_ORDER,
        Prefs.LIVE_UDPXY_URL,
        Prefs.LIVE_EPG_URL,
        Prefs.LIVE_SOURCES_JSON,
        Prefs.LIVE_URL,
        Prefs.LIVE_NAME,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY,
    )

    @JvmStatic
    fun buildRestorablePrefsJson(settings: JSONObject?): JSONObject? =
        KinoBackupPrefsRestorer.buildRestorablePrefsJson(settings)

    @JvmStatic
    @Throws(IOException::class)
    fun applyRestorablePrefsSnapshot(
        prefs: SharedPreferences?,
        settings: JSONObject?,
        syncCommit: Boolean,
    ) {
        KinoBackupPrefsRestorer.applyRestorablePrefsSnapshot(prefs, settings, syncCommit, null)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun applyRestorablePrefsSnapshot(
        prefs: SharedPreferences?,
        settings: JSONObject?,
        syncCommit: Boolean,
        tx: ConfigLibrary.RestoreTransaction?,
    ) {
        KinoBackupPrefsRestorer.applyRestorablePrefsSnapshot(prefs, settings, syncCommit, tx)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun restoreSettingsPreferencesOnly(a: MainActivity, settings: JSONObject?) {
        KinoBackupPrefsRestorer.restoreSettingsPreferencesOnly(a, settings, null)
    }

    @JvmStatic
    @Throws(IOException::class)
    fun restoreSettingsPreferencesOnly(
        a: MainActivity,
        settings: JSONObject?,
        tx: ConfigLibrary.RestoreTransaction?,
    ) {
        KinoBackupPrefsRestorer.restoreSettingsPreferencesOnly(a, settings, tx)
    }
}
