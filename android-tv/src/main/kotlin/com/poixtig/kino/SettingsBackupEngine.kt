// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.provider.OpenableColumns
import com.poixtig.kino.backup.KinoBackupFileIoSupport
import com.poixtig.kino.backup.KinoBackupJsonAndValidationSupport
import com.poixtig.kino.backup.SettingsBackupJsonCodec
import com.poixtig.kino.core.KinoLanServerRuntime
import com.poixtig.kino.data.KinoFavoritesRepository
import com.poixtig.kino.data.KinoSearchHistoryRepository
import com.poixtig.kino.data.KinoWatchHistoryRepository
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
 * Streaming settings & subscription backup engine with bounded memory footprint,
 * destination rollback protection, and WAL-backed transactional restore.
 */
object SettingsBackupEngine {

    @JvmField
    val KEYS: Array<String> = Prefs.KEYS

    const val MAX_BACKUP_BYTES: Int = 64 * 1024 * 1024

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

    @JvmField
    val BACKUP_RESTORE_EXECUTOR: Executor =
        KinoLanServerRuntime.openSession("kino-backup-restore", 1, 16)

    @JvmField
    val BACKUP_RESTORE_IN_FLIGHT: AtomicBoolean = AtomicBoolean(false)

    @JvmField
    @Volatile
    var restoreUiRefreshHookForTest: Runnable? = null

    @JvmField
    @Volatile
    var lastRestoreObserverForTest: BackupRestoreObserver? = null

    private const val RECOVERY_FOLDER = "backup-recovery"
    private const val SAFE_BACKUP_FILENAME = "last-safe-backup.json"
    private const val IO_BUFFER_SIZE = 65536
    private const val INLINE_CONFIG_PARSE_LIMIT = 2 * 1024 * 1024

    private val EXPORT_USER_DATA_KEYS = arrayOf(
        Prefs.SELECTED_SITE,
        Prefs.TV_PLAYER_TOOLBAR_ORDER,
        Prefs.LIVE_UDPXY_URL,
        Prefs.LIVE_EPG_URL,
        Prefs.LIVE_SOURCES_JSON,
        Prefs.WATCH_HISTORY,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY,
    )

    private val BOOKMARK_VALIDATION_KEYS = arrayOf(
        Prefs.WATCH_HISTORY,
        Prefs.FAVORITES,
        Prefs.GLOBAL_SEARCH_HISTORY,
    )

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

    class SpooledSubscription(
        declaredId: String?,
        @JvmField val canonicalId: String?,
        @JvmField val digest: String?,
        name: String?,
        url: String?,
        @JvmField val rawFile: File?,
        @JvmField val hasDerivedKeys: Boolean,
    ) {
        @JvmField val declaredId: String = declaredId.orEmpty()
        @JvmField val name: String = name.orEmpty()
        @JvmField val url: String = url.orEmpty()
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
            origin, configJson, legacyConfig, settings, savedSubscriptions, null, null, multiSourceState,
        )

        fun usesMultiSourceRestore(): Boolean = multiSourceState != null

        fun savedSubscriptionCount(): Int =
            spooledSubscriptions?.size ?: savedSubscriptions?.length() ?: 0

        fun cleanupTempFiles() {
            spooledSubscriptions?.forEach { sub ->
                if (sub.rawFile != null && sub.rawFile.isFile) sub.rawFile.delete()
            }
            removeDirQuietly(spoolTempDir)
        }
    }

    private enum class DestinationProbeState {
        CONFIRMED_EMPTY,
        CAPTURED_EXISTING,
        UNREADABLE_OR_UNKNOWN,
    }

    private class DestinationProbe(
        val state: DestinationProbeState,
        val rollbackMirror: File?,
        val byteCount: Long,
    ) {
        fun dispose() {
            if (rollbackMirror != null && rollbackMirror.isFile) rollbackMirror.delete()
        }
    }

    @JvmStatic
    fun defaultBackupFileName(): String = KinoSettingsSupport.defaultBackupFileName()

    @JvmStatic
    fun formatBackupSize(bytes: Long): String = KinoSettingsSupport.formatBackupSize(bytes)

    @JvmStatic
    fun lastSafeBackupFile(a: MainActivity?): File? {
        val baseDir = a?.configStore?.directory ?: return null
        return File(File(baseDir, RECOVERY_FOLDER), SAFE_BACKUP_FILENAME)
    }

    @JvmStatic
    fun isBackupRestoreInFlight(): Boolean = BACKUP_RESTORE_IN_FLIGHT.get()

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
    fun readBackupJson(input: InputStream?): JSONObject =
        KinoBackupJsonAndValidationSupport.readBackupJson(input, MAX_BACKUP_BYTES.toLong())

    @JvmStatic
    fun startAsyncBackupRestore(
        a: MainActivity,
        plan: BackupRestorePlan,
        preflightMs: Long,
        entrySource: String?,
        failureNotice: String?,
        observer: BackupRestoreObserver?,
    ): Boolean = KinoBackupRestoreCoordinator.startAsyncBackupRestore(
        a, plan, preflightMs, entrySource, failureNotice, observer,
    )

    @JvmStatic
    fun publishBackupRestoreUi(
        a: MainActivity,
        result: BackupRestoreCommitResult,
        oldScale: Int,
    ): Throwable? = KinoBackupRestoreCoordinator.publishBackupRestoreUi(a, result, oldScale)

    @JvmStatic
    @Throws(Exception::class)
    fun applyBackupRestore(
        a: MainActivity,
        plan: BackupRestorePlan?,
    ): TvMultiSourceStore.EffectiveBuild? {
        val committed = commitBackupRestoreOnWorker(a, plan)
        publishBackupRestoreUi(a, committed, -1)
        return committed.built
    }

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

    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupToTempFile(a: MainActivity, tempDir: File?): File {
        val workDir = resolveStagingDir(a, tempDir)
        val stagedFile = File.createTempFile("kino-backup-", ".tmp", workDir)
        try {
            FileOutputStream(stagedFile).use { fos ->
                SettingsBackupJsonCodec.BoundedJsonStreamWriter(fos, MAX_BACKUP_BYTES).use { writer ->
                    writer.writeAscii("{\"format\":\"Kino-1\",\"schema\":\"kino-backup\",\"version\":1")
                    writer.writeAscii(",\"origin\":")
                    writer.writeJsonString(a.configOrigin.orEmpty())
                    writer.writeAscii(",\"configOrigin\":")
                    writer.writeJsonString(a.configOrigin.orEmpty())
                    writer.writeAscii(",\"config\":")
                    writeExportedConfigField(writer, a.config?.raw)

                    writer.writeAscii(",\"settings\":{")
                    var needComma = false
                    needComma = writeExportedPrefsSection(a, writer, needComma)
                    writeExportedLibrarySection(a, writer, needComma)
                    writer.writeAscii("}}")
                    writer.flush()
                    fos.fd.sync()
                }
            }
            verifyStagedBackupFile(stagedFile, MAX_BACKUP_BYTES)
            return stagedFile
        } catch (err: Throwable) {
            stagedFile.delete()
            if (err is Exception) throw err
            throw IOException("导出备份失败：${err.message}", err)
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupBytes(a: MainActivity): ByteArray {
        val staged = exportBackupToTempFile(a, null)
        try {
            val size = staged.length()
            if (size > MAX_BACKUP_BYTES) {
                throw IOException("备份文件超过 64 MB 上限，无法导出，原备份文件已保留")
            }
            val bytes = ByteArray(size.toInt())
            var pos = 0
            FileInputStream(staged).use { fis ->
                while (pos < bytes.size) {
                    val read = fis.read(bytes, pos, minOf(IO_BUFFER_SIZE, bytes.size - pos))
                    if (read < 0) break
                    pos += read
                }
            }
            if (pos != bytes.size) throw IOException("读取暂存备份文件不完整")
            return bytes
        } finally {
            staged.delete()
        }
    }

    @JvmStatic
    fun isRestorableBackupFile(a: MainActivity?, file: File?): Boolean {
        if (file == null || !file.isFile) return false
        val len = file.length()
        if (len <= 2L || len > MAX_BACKUP_BYTES) return false
        val multiCapable = a == null || (a.isTvDevice() && a.multiSourceStore != null && a.configStore != null)
        return try {
            FileInputStream(file).use { fis ->
                val plan = readAndValidateBackupStream(fis, multiCapable)
                plan.cleanupTempFiles()
                true
            }
        } catch (_: Throwable) {
            false
        }
    }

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
        var probe: DestinationProbe? = null
        try {
            val exportedSize = staged.length()
            val directFile = dest.directLocalFileOrNull()
            if (directFile != null) {
                KinoBackupFileIoSupport.atomicCopyToFile(staged, directFile)
                updateSafeCopyQuietly(staged, safeCopy)
                return BackupExportOutcome(exportedSize, false, false, safeCopy)
            }

            probe = probeDestination(dest, recoveryDir)
            if (probe.state == DestinationProbeState.UNREADABLE_OR_UNKNOWN) {
                if (dest.supportsSiblingNewDocument()) {
                    writeSiblingDocument(dest, staged)
                    if (safeCopy != null && isRestorableBackupFile(a, staged)) {
                        updateSafeCopyQuietly(staged, safeCopy)
                    }
                    return BackupExportOutcome(exportedSize, true, false, safeCopy)
                }
                throw IOException("无法读取目标备份文件以确认是否安全覆盖，已中止写入以保护原文件；请另存为新文件或更换文件管理器")
            }

            val mirror = probe.rollbackMirror
            val hasExisting = probe.state == DestinationProbeState.CAPTURED_EXISTING &&
                mirror != null && mirror.isFile
            val existingIsRestorable = hasExisting && isRestorableBackupFile(a, mirror)

            if (existingIsRestorable && safeCopy != null && mirror != null) {
                try {
                    KinoBackupFileIoSupport.atomicCopyToFile(mirror, safeCopy)
                } catch (_: Throwable) {
                }
            }

            if (hasExisting && dest.supportsSiblingNewDocument()) {
                writeSiblingDocument(dest, staged)
                updateSafeCopyQuietly(staged, safeCopy)
                return BackupExportOutcome(exportedSize, true, existingIsRestorable, safeCopy)
            }

            writeToDestinationWithRollback(a, dest, staged, mirror, hasExisting, existingIsRestorable, safeCopy)
            updateSafeCopyQuietly(staged, safeCopy)
            return BackupExportOutcome(exportedSize, false, existingIsRestorable, safeCopy)
        } finally {
            probe?.dispose()
            staged.delete()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun exportBackupToUri(a: MainActivity, uri: Uri?): BackupExportOutcome {
        if (uri == null) throw IOException("未选择备份保存位置")
        val uriPath = uri.path
        val directLocal = if ("file".equals(uri.scheme, ignoreCase = true) && uriPath != null) {
            File(uriPath)
        } else {
            null
        }
        return exportBackupToDestination(
            a,
            object : BackupExportDestination {
                @Throws(IOException::class)
                override fun openExistingForRead(): InputStream {
                    return try {
                        val stream = a.contentResolver.openInputStream(uri)
                        if (stream == null) {
                            if (isEmptyContentDocument(a, uri)) return ByteArrayInputStream(ByteArray(0))
                            throw IOException("无法读取目标文档以确认内容")
                        }
                        stream
                    } catch (e: FileNotFoundException) {
                        if (isEmptyContentDocument(a, uri)) ByteArrayInputStream(ByteArray(0))
                        else throw IOException("目标文档暂不可读，已中止覆盖", e)
                    } catch (e: SecurityException) {
                        throw IOException("无权读取目标文档以确认是否为空", e)
                    }
                }

                @Throws(IOException::class)
                override fun openForWrite(): OutputStream? = a.contentResolver.openOutputStream(uri, "wt")

                override fun directLocalFileOrNull(): File? = directLocal

                override fun supportsSiblingNewDocument(): Boolean = false

                @Throws(IOException::class)
                override fun openSiblingNewDocumentForWrite(suggestedName: String?): OutputStream {
                    throw IOException("不支持同目录新建文档")
                }
            },
        )
    }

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
        if (safeCopy == null || !safeCopy.isFile || safeCopy.length() <= 0L) {
            a.notice("未找到可恢复的本机安全备份副本。")
            return
        }
        BACKUP_RESTORE_EXECUTOR.execute {
            val t0 = System.nanoTime()
            try {
                val plan = FileInputStream(safeCopy).use { fis ->
                    readAndValidateBackupStream(
                        fis,
                        a.isTvDevice() && a.multiSourceStore != null && a.configStore != null,
                    )
                }
                val preflightMs = maxOf(0L, (System.nanoTime() - t0) / 1_000_000L)
                promptAndStartRestore(
                    a = a,
                    plan = plan,
                    preflightMs = preflightMs,
                    title = "从本机安全副本还原？",
                    message = "将恢复上次有效导出时保存的完整配置、订阅与偏好。网盘账号保持不变。",
                    positiveLabel = "立即还原",
                    entrySource = "local-safe-copy",
                    failureNotice = "安全副本无法还原，当前数据未改动。",
                    observer = observer,
                )
            } catch (err: Exception) {
                AppLog.w("Settings", "read local safe backup failed", err)
                val msg = err.message?.trim()?.takeIf { it.isNotEmpty() } ?: "本机安全副本读取失败。"
                a.ui?.post {
                    if (!a.isFinishing && !a.isDestroyed) a.notice(msg)
                }
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun readAndValidateBackupStream(
        input: InputStream?,
        tvMultiSourceCapable: Boolean,
    ): BackupRestorePlan {
        if (input == null) throw IOException("无法打开备份文件")
        val tmpRoot = File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        if (!tmpRoot.exists()) tmpRoot.mkdirs()
        val rawArchive = File.createTempFile("kino-backup-stream-", ".tmp", tmpRoot)
        val stageDir = File(
            tmpRoot,
            "kino-backup-plan-${System.nanoTime()}-${UUID.randomUUID().toString().substring(0, 8)}",
        )
        if (!stageDir.mkdirs()) {
            rawArchive.delete()
            throw IOException("无法创建备份还原暂存目录")
        }

        var spooledList: MutableList<SpooledSubscription>? = null
        var ok = false
        try {
            spoolInputBounded(input, rawArchive)
            val rootMeta = JSONObject()
            var settingsObj: JSONObject? = null
            val byCanonicalId = LinkedHashMap<String, SpooledSubscription>()
            val canonicalByOrigin = HashMap<String, String>()
            val seenIds = HashSet<String>()
            val seenOrigins = HashSet<String>()

            BufferedReader(
                InputStreamReader(FileInputStream(rawArchive), StandardCharsets.UTF_8),
                IO_BUFFER_SIZE,
            ).use { br ->
                val reader = SettingsBackupJsonCodec.BackupStreamReader(br)
                if (reader.peekTokenChar() != '{'.code) throw IOException("备份文件格式无效")
                reader.expect('{')
                if (reader.peekTokenChar() != '}'.code) {
                    while (true) {
                        val key = reader.readString()
                        reader.expect(':')
                        if (key == "settings") {
                            val token = reader.peekTokenChar()
                            when (token) {
                                'n'.code -> {
                                    reader.readValue()
                                    settingsObj = null
                                }
                                '{'.code -> {
                                    val parsedSettings = parseSettingsStream(
                                        reader = reader,
                                        stageDir = stageDir,
                                        byCanonicalId = byCanonicalId,
                                        canonicalByOrigin = canonicalByOrigin,
                                        seenIds = seenIds,
                                        seenOrigins = seenOrigins,
                                    )
                                    settingsObj = parsedSettings.first
                                    spooledList = parsedSettings.second
                                }
                                else -> {
                                    reader.readValue()
                                }
                            }
                        } else {
                            rootMeta.put(key, reader.readValue())
                        }
                        when (reader.peekTokenChar()) {
                            ','.code -> reader.readRawChar()
                            '}'.code -> {
                                reader.readRawChar()
                                break
                            }
                            else -> throw IOException("备份根对象格式无效")
                        }
                    }
                } else {
                    reader.readRawChar()
                }
            }

            if (!Prefs.isBackupObject(
                    rootMeta.optString("format", null),
                    rootMeta.optString("schema", null),
                    rootMeta.optInt("version", 0),
                )
            ) {
                throw IOException("Invalid backup")
            }

            val origin = rootMeta.optString("origin", "").ifEmpty { rootMeta.optString("configOrigin", "") }
            val configJson = if (!rootMeta.has("config") || rootMeta.isNull("config")) {
                null
            } else {
                Prefs.extractBackupConfigJson(rootMeta.opt("config")) ?: throw IOException("Invalid backup config")
            }

            settingsObj?.let { validateBookmarks(it) }
            val validatedMs = validateMultiSourceBlock(
                tvMultiSourceCapable = tvMultiSourceCapable,
                settings = settingsObj,
                configJson = configJson,
                originResolver = { id -> byCanonicalId[id]?.url.orEmpty() },
                hasCanonicalId = { id -> byCanonicalId.containsKey(id) },
                canonicalIdForOrigin = { url -> canonicalByOrigin[url] },
            )

            val legacyConfig = parseLegacyConfigIfNeeded(configJson, origin, validatedMs != null)
            val plan = BackupRestorePlan(
                origin, configJson, legacyConfig, settingsObj, null, spooledList, stageDir, validatedMs,
            )
            ok = true
            return plan
        } finally {
            rawArchive.delete()
            if (!ok) {
                spooledList?.forEach { sub ->
                    if (sub.rawFile != null && sub.rawFile.isFile) sub.rawFile.delete()
                }
                removeDirQuietly(stageDir)
            }
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun buildBackupJson(a: MainActivity): JSONObject {
        val cfgRaw = a.config?.raw
        val exportedConfig: Any = if (cfgRaw != null) {
            try {
                val clean = Cms.withoutComments(cfgRaw).trim()
                if (clean.startsWith("{")) JSONObject(clean) else cfgRaw
            } catch (_: Exception) {
                cfgRaw
            }
        } else {
            JSONObject.NULL
        }

        val root = JSONObject()
            .put("format", "Kino-1")
            .put("schema", "kino-backup")
            .put("version", 1)
            .put("origin", a.configOrigin)
            .put("configOrigin", a.configOrigin)
            .put("config", exportedConfig)

        val settings = JSONObject()
        val prefs = a.prefs
        if (prefs != null) {
            val all = prefs.all
            for (k in KEYS) {
                if (prefs.contains(k)) settings.put(k, all[k])
            }
            for (dk in EXPORT_USER_DATA_KEYS) {
                if (prefs.contains(dk)) {
                    val clean = Prefs.sanitizeUserData(dk, prefs.getString(dk, "").orEmpty())
                    if (clean != null) settings.put(dk, clean)
                }
            }
            val liveUrl = prefs.getString(Prefs.LIVE_URL, "").orEmpty()
            if (Cms.isHttp(liveUrl)) {
                settings.put(Prefs.LIVE_URL, Cms.normalizeHttp(liveUrl))
                settings.put(Prefs.LIVE_NAME, prefs.getString(Prefs.LIVE_NAME, "自定义直播源"))
            }
        }

        val store = a.configStore
        if (store != null) {
            val lib = ConfigLibrary(store.directory)
            val entries = lib.entries()
            val subsArray = JSONArray()
            val exportedIds = HashSet<String>()
            val exportedOrigins = HashSet<String>()
            for (entry in entries) {
                val label = entry.name?.trim()?.takeIf { it.isNotEmpty() } ?: entry.id
                val rawSub = try {
                    lib.raw(entry).also {
                        KinoBackupJsonAndValidationSupport.validateSavedSubscriptionPayload(it, entry.origin, label)
                    }
                } catch (err: Exception) {
                    throw IOException("无法导出备份：订阅「$label」正文损坏或不可读，原备份文件已保留", err)
                }
                subsArray.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("name", entry.name)
                        .put("url", entry.origin)
                        .put("rawContent", rawSub)
                        .put("enabled", true)
                        .put("isPrivate", false),
                )
                exportedIds.add(entry.id)
                entry.origin?.trim()?.takeIf { it.isNotEmpty() }?.let { exportedOrigins.add(it) }
                exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub))
            }
            if (subsArray.length() > 0) settings.put("saved_subscriptions", subsArray)
            if (a.isTvDevice() && a.multiSourceStore != null) {
                val msJson = a.multiSourceStore.exportStateJsonStrict()
                if (msJson != null) {
                    verifyMultiSourceReferences(msJson, exportedIds, exportedOrigins)
                    settings.put("tv_multi_source_state", msJson)
                }
            }
        }
        root.put("settings", settings)
        return root
    }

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
                backup.optInt("version", 0),
            )
        ) {
            throw IOException("Invalid backup")
        }
        val origin = backup.optString("origin", "").ifEmpty { backup.optString("configOrigin", "") }
        val configJson = if (!backup.has("config") || backup.isNull("config")) {
            null
        } else {
            Prefs.extractBackupConfigJson(backup.opt("config")) ?: throw IOException("Invalid backup config")
        }

        val settings = backup.optJSONObject("settings")
        val savedSubs: JSONArray? = if (settings != null &&
            settings.has("saved_subscriptions") &&
            !settings.isNull("saved_subscriptions")
        ) {
            val raw = settings.opt("saved_subscriptions")
            if (raw !is JSONArray) throw IOException("备份中的 saved_subscriptions 格式无效")
            raw
        } else {
            null
        }

        val byCanonicalId = LinkedHashMap<String, JSONObject>()
        val canonicalByOrigin = HashMap<String, String>()
        val seenIds = HashSet<String>()
        val seenOrigins = HashSet<String>()
        if (savedSubs != null) {
            for (i in 0 until savedSubs.length()) {
                val sub = savedSubs.optJSONObject(i) ?: throw IOException("备份中的第 ${i + 1} 条订阅项无效")
                val rawSub = sub.optString("rawContent", "")
                val subOrigin = sub.optString("url", "").trim()
                val subName = sub.optString("name", "").trim()
                val label = subName.ifEmpty { "#${i + 1}" }
                KinoBackupJsonAndValidationSupport.validateSavedSubscriptionPayload(rawSub, subOrigin, label)
                val canonicalId = ConfigLibrary.identity(subOrigin, rawSub)
                val declaredId = sub.optString("id", "").trim()
                if (declaredId.isNotEmpty() && declaredId != canonicalId) {
                    throw IOException("备份中的第 ${i + 1} 条订阅声明 ID 与来源地址冲突：$label")
                }
                if (declaredId.isNotEmpty() && !seenIds.add(declaredId)) {
                    throw IOException("备份中的订阅正文存在重复 ID：$declaredId")
                }
                if (subOrigin.isNotEmpty() && !seenOrigins.add(subOrigin)) {
                    throw IOException("备份中的订阅正文存在重复来源地址：$subOrigin")
                }
                if (byCanonicalId.put(canonicalId, sub) != null) {
                    throw IOException("备份中的订阅正文存在身份冲突：$label")
                }
                if (subOrigin.isNotEmpty()) canonicalByOrigin[subOrigin] = canonicalId
            }
        }
        settings?.let { validateBookmarks(it) }

        val validatedMs = validateMultiSourceBlock(
            tvMultiSourceCapable = tvMultiSourceCapable,
            settings = settings,
            configJson = configJson,
            originResolver = { id -> byCanonicalId[id]?.optString("url", "")?.trim().orEmpty() },
            hasCanonicalId = { id -> byCanonicalId.containsKey(id) },
            canonicalIdForOrigin = { url -> canonicalByOrigin[url] },
        )
        val legacyConfig = parseLegacyConfigIfNeeded(configJson, origin, validatedMs != null)
        return BackupRestorePlan(origin, configJson, legacyConfig, settings, savedSubs, validatedMs)
    }

    @JvmStatic
    @Throws(Exception::class)
    fun commitBackupRestoreOnWorker(
        a: MainActivity,
        plan: BackupRestorePlan?,
    ): BackupRestoreCommitResult {
        if (plan == null) throw IOException("还原计划为空")
        val startNs = System.nanoTime()
        val threadName = Thread.currentThread().name
        val lib = a.configStore?.let { ConfigLibrary(it.directory) }
        val useMulti = plan.usesMultiSourceRestore() &&
            a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null

        val stagedBatch = stageSubscriptionFiles(lib, plan, useMulti)

        var tx: ConfigLibrary.RestoreTransaction? = null
        var prefsSaved = false
        var committed = false
        try {
            if (useMulti && lib != null) {
                val stagedEntries = stagedBatch?.entries ?: lib.entries()
                val stagedState = a.multiSourceStore.prepareBackupRestore(stagedEntries, plan.multiSourceState)
                val preferred = a.prefs?.getString(Prefs.PREFERRED_SITE, "").orEmpty()
                val avail = if (a.ui != null) {
                    TvMultiSourceStore.SiteAvailability { cfg, st -> SourceController.available(a, cfg, st) }
                } else {
                    null
                }
                val built = a.multiSourceStore.buildEffectiveConfigFromSnapshot(
                    lib, stagedEntries, stagedState, preferred, avail,
                )
                tx = ConfigLibrary.beginAndWriteRestoreTransaction(
                    a.configStore.directory,
                    stagedBatch?.newIndexJson,
                    stagedState.toJson().toString(),
                    built?.config?.raw,
                    stagedBatch?.createdFiles,
                )
                tx.markCommittingPrefs(buildRestorablePrefsJson(plan.settings)?.toString())
                restoreSettingsPreferencesOnly(a, plan.settings, tx)
                prefsSaved = true
                tx.markPrefsPersisted()
                tx.finalizeCommit()
                committed = true
                a.multiSourceStore.invalidateCache()
                val elapsedMs = maxOf(0L, (System.nanoTime() - startNs) / 1_000_000L)
                return BackupRestoreCommitResult(
                    true, true, built, null,
                    built?.effectiveOrigin ?: plan.origin,
                    plan.settings, elapsedMs, threadName,
                )
            }

            if (a.configStore != null && (stagedBatch != null || plan.legacyConfig?.raw != null)) {
                tx = ConfigLibrary.beginAndWriteRestoreTransaction(
                    a.configStore.directory,
                    stagedBatch?.newIndexJson,
                    null,
                    plan.legacyConfig?.raw,
                    stagedBatch?.createdFiles,
                )
                tx.markCommittingPrefs(buildRestorablePrefsJson(plan.settings)?.toString())
            }
            restoreSettingsPreferencesOnly(a, plan.settings, tx)
            prefsSaved = true
            tx?.let {
                it.markPrefsPersisted()
                it.finalizeCommit()
            }
            committed = true
            a.multiSourceStore?.invalidateCache()
            val elapsedMs = maxOf(0L, (System.nanoTime() - startNs) / 1_000_000L)
            return BackupRestoreCommitResult(
                true, false, null, plan.legacyConfig, plan.origin, plan.settings, elapsedMs, threadName,
            )
        } catch (kill: ConfigLibrary.SimulatedProcessKill) {
            throw kill
        } catch (err: Throwable) {
            if (!committed) {
                when {
                    prefsSaved -> tx?.abandonFinalizeKeepForwardWal()
                    tx != null -> tx.rollback()
                    else -> stagedBatch?.cleanupCreatedFiles()
                }
                a.multiSourceStore?.invalidateCache()
            }
            if (err is Exception) throw err
            throw IOException("备份还原失败，已保留原数据：${err.message}", err)
        }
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
        val exec = if (request == 46) BACKUP_RESTORE_EXECUTOR else a.worker
        exec.execute {
            try {
                when (request) {
                    44 -> {
                        if (uri == null) throw IOException("未选择壁纸文件")
                        a.contentResolver.openInputStream(uri).use { SettingsScreen.saveWallpaper(a, it) }
                    }
                    45 -> exportBackupToUri(a, uri)
                    46 -> {
                        if (uri == null) throw IOException("未选择备份文件")
                        val t0 = System.nanoTime()
                        val plan = a.contentResolver.openInputStream(uri).use { input ->
                            readAndValidateBackupStream(
                                input,
                                a.isTvDevice() && a.multiSourceStore != null && a.configStore != null,
                            )
                        }
                        val preflightMs = maxOf(0L, (System.nanoTime() - t0) / 1_000_000L)
                        promptAndStartRestore(
                            a = a,
                            plan = plan,
                            preflightMs = preflightMs,
                            title = "还原备份？",
                            message = "将替换本机来源配置与外观、播放偏好。网盘账号保持不变。",
                            positiveLabel = "还原",
                            entrySource = "external-file",
                            failureNotice = "备份无法还原，当前数据未改动。",
                            observer = observer,
                        )
                        return@execute
                    }
                }
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    a.refresh()
                    a.toast(if (request == 45) "备份已保存" else "壁纸已更新")
                }
            } catch (err: Exception) {
                AppLog.w("Settings", "file result $request failed", err)
                val msg = err.message?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "文件无法处理。请检查文件格式与可用存储空间。"
                a.ui?.post {
                    if (!a.isFinishing && !a.isDestroyed) a.notice(msg)
                }
            }
        }
    }

    private fun resolveStagingDir(a: MainActivity?, requested: File?): File {
        val dir = requested
            ?: a?.configStore?.directory?.let { File(it, "backup-tmp") }
            ?: File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建备份临时目录")
        return dir
    }

    private fun removeDirQuietly(dir: File?) {
        if (dir == null || !dir.exists()) return
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }

    private fun writeExportedConfigField(
        writer: SettingsBackupJsonCodec.BoundedJsonStreamWriter,
        cfgRaw: String?,
    ) {
        if (cfgRaw == null) {
            writer.writeAscii("null")
            return
        }
        val clean = Cms.withoutComments(cfgRaw).trim()
        var wroteObject = false
        if (clean.startsWith("{") && clean.endsWith("}")) {
            if (clean.length <= INLINE_CONFIG_PARSE_LIMIT) {
                try {
                    writer.writeUtf8Raw(JSONObject(clean).toString())
                    wroteObject = true
                } catch (_: Exception) {
                }
            } else if (KinoSettingsSupport.isStructurallyValidJsonObjectString(clean)) {
                writer.writeUtf8Raw(clean)
                wroteObject = true
            }
        }
        if (!wroteObject) writer.writeJsonString(cfgRaw)
    }

    private fun writeExportedPrefsSection(
        a: MainActivity,
        writer: SettingsBackupJsonCodec.BoundedJsonStreamWriter,
        initialComma: Boolean,
    ): Boolean {
        var comma = initialComma
        val prefs = a.prefs ?: return comma
        var allPrefs: Map<String, *>? = null
        for (key in KEYS) {
            if (prefs.contains(key)) {
                if (allPrefs == null) allPrefs = prefs.all
                val v = allPrefs?.get(key) ?: continue
                if (comma) writer.writeByte(','.code)
                comma = true
                writer.writeJsonString(key)
                writer.writeByte(':'.code)
                writer.writeJsonValue(v)
            }
        }
        for (dk in EXPORT_USER_DATA_KEYS) {
            val dbJson = try {
                when (dk) {
                    Prefs.WATCH_HISTORY -> KinoWatchHistoryRepository.exportJson(a)
                    Prefs.FAVORITES -> KinoFavoritesRepository.exportJson(a)
                    Prefs.GLOBAL_SEARCH_HISTORY -> KinoSearchHistoryRepository.exportJson(a)
                    else -> null
                }
            } catch (_: Throwable) {
                null
            }
            val raw = dbJson ?: if (prefs.contains(dk)) prefs.getString(dk, "").orEmpty() else null
            if (raw != null) {
                val clean = Prefs.sanitizeUserData(dk, raw)
                if (clean != null) {
                    if (comma) writer.writeByte(','.code)
                    comma = true
                    writer.writeJsonString(dk)
                    writer.writeByte(':'.code)
                    writer.writeJsonString(clean)
                }
            }
        }
        val savedLiveUrl = prefs.getString(Prefs.LIVE_URL, "").orEmpty()
        if (Cms.isHttp(savedLiveUrl)) {
            if (comma) writer.writeByte(','.code)
            comma = true
            writer.writeJsonString(Prefs.LIVE_URL)
            writer.writeByte(':'.code)
            writer.writeJsonString(Cms.normalizeHttp(savedLiveUrl))
            writer.writeByte(','.code)
            writer.writeJsonString(Prefs.LIVE_NAME)
            writer.writeByte(':'.code)
            writer.writeJsonString(prefs.getString(Prefs.LIVE_NAME, "自定义直播源") ?: "自定义直播源")
        }
        return comma
    }

    private fun writeExportedLibrarySection(
        a: MainActivity,
        writer: SettingsBackupJsonCodec.BoundedJsonStreamWriter,
        initialComma: Boolean,
    ) {
        var comma = initialComma
        val store = a.configStore ?: return
        val lib = ConfigLibrary(store.directory)
        val entries = lib.entries()
        val exportedIds = HashSet<String>()
        val exportedOrigins = HashSet<String>()
        if (entries.isNotEmpty()) {
            if (comma) writer.writeByte(','.code)
            comma = true
            writer.writeAscii("\"saved_subscriptions\":[")
            for (i in entries.indices) {
                val entry = entries[i]
                val label = entry.name?.trim()?.takeIf { it.isNotEmpty() } ?: entry.id
                var rawSub: String? = try {
                    lib.raw(entry).also {
                        KinoBackupJsonAndValidationSupport.validateSavedSubscriptionPayload(it, entry.origin, label)
                    }
                } catch (err: Exception) {
                    throw IOException("无法导出备份：订阅「$label」正文损坏或不可读，原备份文件已保留", err)
                }
                if (i > 0) writer.writeByte(','.code)
                writer.writeAscii("{\"id\":")
                writer.writeJsonString(entry.id)
                writer.writeAscii(",\"name\":")
                writer.writeJsonString(entry.name)
                writer.writeAscii(",\"url\":")
                writer.writeJsonString(entry.origin)
                writer.writeAscii(",\"rawContent\":")
                writer.writeJsonString(rawSub)
                writer.writeAscii(",\"enabled\":true,\"isPrivate\":false}")
                exportedIds.add(entry.id)
                entry.origin?.trim()?.takeIf { it.isNotEmpty() }?.let { exportedOrigins.add(it) }
                exportedIds.add(ConfigLibrary.identity(entry.origin, rawSub))
                rawSub = null
            }
            writer.writeByte(']'.code)
        }
        if (a.isTvDevice() && a.multiSourceStore != null) {
            val msJson = a.multiSourceStore.exportStateJsonStrict() ?: return
            verifyMultiSourceReferences(msJson, exportedIds, exportedOrigins)
            if (comma) writer.writeByte(','.code)
            writer.writeAscii("\"tv_multi_source_state\":")
            writer.writeUtf8Raw(msJson.toString())
        }
    }

    private fun verifyMultiSourceReferences(
        msJson: JSONObject,
        exportedIds: Set<String>,
        exportedOrigins: Set<String>,
    ) {
        val validated = TvMultiSourceStore.validateBackupStateJson(msJson)
        if (!validated.initialized) return
        for (rec in validated.subscriptions) {
            val found = (rec.libraryEntryId.isNotEmpty() && exportedIds.contains(rec.libraryEntryId)) ||
                (rec.origin.isNotEmpty() && exportedOrigins.contains(rec.origin))
            if (!found) {
                val label = rec.name.ifEmpty { rec.id }
                throw IOException("无法导出备份：多源订阅「$label」缺少对应原文，原备份文件已保留")
            }
        }
    }

    private fun probeDestination(dest: BackupExportDestination?, recoveryDir: File?): DestinationProbe {
        if (dest == null) return DestinationProbe(DestinationProbeState.UNREADABLE_OR_UNKNOWN, null, 0L)
        val tmpDir = recoveryDir ?: File(System.getProperty("java.io.tmpdir", ".") ?: ".")
        if (!tmpDir.exists()) tmpDir.mkdirs()
        var mirror: File? = null
        return try {
            dest.openExistingForRead().use { existing ->
                if (existing == null) return DestinationProbe(DestinationProbeState.UNREADABLE_OR_UNKNOWN, null, 0L)
                mirror = File.createTempFile("rollback-mirror-", ".tmp", tmpDir)
                var total = 0L
                val buf = ByteArray(IO_BUFFER_SIZE)
                FileOutputStream(mirror).use { out ->
                    var n: Int
                    while (existing.read(buf).also { n = it } >= 0) {
                        if (n > 0) {
                            total += n
                            if (total > MAX_BACKUP_BYTES) {
                                mirror?.delete()
                                return DestinationProbe(DestinationProbeState.UNREADABLE_OR_UNKNOWN, null, 0L)
                            }
                            out.write(buf, 0, n)
                        }
                    }
                    out.fd.sync()
                }
                if (total == 0L) {
                    mirror?.delete()
                    DestinationProbe(DestinationProbeState.CONFIRMED_EMPTY, null, 0L)
                } else {
                    DestinationProbe(DestinationProbeState.CAPTURED_EXISTING, mirror, total)
                }
            }
        } catch (_: Throwable) {
            mirror?.delete()
            DestinationProbe(DestinationProbeState.UNREADABLE_OR_UNKNOWN, null, 0L)
        }
    }

    private fun writeSiblingDocument(dest: BackupExportDestination, staged: File) {
        var out: OutputStream? = null
        try {
            out = dest.openSiblingNewDocumentForWrite(defaultBackupFileName())
                ?: throw IOException("无法创建新备份文档")
            KinoBackupFileIoSupport.streamFileToOutput(staged, out)
            out.flush()
            out.close()
            out = null
        } catch (err: Throwable) {
            closeQuietly(out)
            if (err is IOException) throw err
            throw IOException("写入新备份文档失败，原备份文件未改动：${err.message}", err)
        }
    }

    private fun writeToDestinationWithRollback(
        a: MainActivity,
        dest: BackupExportDestination,
        staged: File,
        mirror: File?,
        hasExisting: Boolean,
        existingIsRestorable: Boolean,
        safeCopy: File?,
    ) {
        var out: OutputStream? = null
        try {
            out = dest.openForWrite() ?: throw IOException("无法写入目标备份文件")
            KinoBackupFileIoSupport.streamFileToOutput(staged, out)
            out.flush()
            out.close()
            out = null
        } catch (writeErr: Throwable) {
            closeQuietly(out)
            var rolledBack = false
            if (hasExisting && mirror != null && mirror.isFile) {
                var rbOut: OutputStream? = null
                try {
                    rbOut = dest.openForWrite()
                    if (rbOut != null) {
                        KinoBackupFileIoSupport.streamFileToOutput(mirror, rbOut)
                        rbOut.flush()
                        rbOut.close()
                        rbOut = null
                        rolledBack = true
                    }
                } catch (_: Throwable) {
                    closeQuietly(rbOut)
                }
            }
            val safeCopyValid = isRestorableBackupFile(a, safeCopy)
            val detail = writeErr.message?.let { "：$it" }.orEmpty()
            when {
                rolledBack && safeCopyValid -> throw IOException(
                    if (existingIsRestorable) {
                        "备份写入失败$detail；已自动恢复原备份文件，且本机保留安全副本"
                    } else {
                        "备份写入失败$detail；已自动恢复目标文件，本机上次有效备份副本未受影响，可在设置页直接还原"
                    },
                    writeErr,
                )
                rolledBack -> throw IOException("备份写入失败$detail；已自动恢复目标原文件", writeErr)
                safeCopyValid -> throw IOException(
                    "备份写入失败$detail；目标文件可能不完整，本机已保留上次有效备份副本，可在设置页直接还原",
                    writeErr,
                )
                writeErr is IOException -> throw writeErr
                else -> throw IOException("备份写入失败$detail", writeErr)
            }
        }
    }

    private fun updateSafeCopyQuietly(staged: File, safeCopy: File?) {
        if (safeCopy == null) return
        try {
            KinoBackupFileIoSupport.atomicMoveOrCopyToFile(staged, safeCopy)
        } catch (_: Throwable) {
        }
    }

    private fun closeQuietly(out: OutputStream?) {
        if (out == null) return
        try {
            out.close()
        } catch (_: Throwable) {
        }
    }

    private fun isEmptyContentDocument(a: MainActivity?, uri: Uri?): Boolean {
        if (a == null || uri == null) return false
        var cursor: Cursor? = null
        try {
            cursor = a.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) {
                return cursor.getLong(0) == 0L
            }
        } catch (_: Throwable) {
        } finally {
            try {
                cursor?.close()
            } catch (_: Throwable) {
            }
        }
        return false
    }

    private fun spoolInputBounded(input: InputStream, destFile: File) {
        var total = 0L
        val buf = ByteArray(IO_BUFFER_SIZE)
        FileOutputStream(destFile).use { out ->
            var n: Int
            while (input.read(buf).also { n = it } >= 0) {
                if (n > 0) {
                    total += n
                    if (total > MAX_BACKUP_BYTES) throw IOException("响应超过大小限制")
                    out.write(buf, 0, n)
                }
            }
        }
        if (total <= 0L) throw IOException("备份文件为空")
    }

    private fun parseSettingsStream(
        reader: SettingsBackupJsonCodec.BackupStreamReader,
        stageDir: File,
        byCanonicalId: MutableMap<String, SpooledSubscription>,
        canonicalByOrigin: MutableMap<String, String>,
        seenIds: MutableSet<String>,
        seenOrigins: MutableSet<String>,
    ): Pair<JSONObject, MutableList<SpooledSubscription>?> {
        reader.expect('{')
        val settingsObj = JSONObject()
        var spooledSubs: MutableList<SpooledSubscription>? = null
        if (reader.peekTokenChar() == '}'.code) {
            reader.readRawChar()
            return Pair(settingsObj, null)
        }
        while (true) {
            val key = reader.readString()
            reader.expect(':')
            if (key == "saved_subscriptions") {
                spooledSubs = parseSavedSubscriptionsStream(
                    reader, stageDir, byCanonicalId, canonicalByOrigin, seenIds, seenOrigins,
                )
            } else {
                settingsObj.put(key, reader.readValue())
            }
            when (reader.peekTokenChar()) {
                ','.code -> reader.readRawChar()
                '}'.code -> {
                    reader.readRawChar()
                    break
                }
                else -> throw IOException("备份设置对象格式无效")
            }
        }
        return Pair(settingsObj, spooledSubs)
    }

    private fun parseSavedSubscriptionsStream(
        reader: SettingsBackupJsonCodec.BackupStreamReader,
        stageDir: File,
        byCanonicalId: MutableMap<String, SpooledSubscription>,
        canonicalByOrigin: MutableMap<String, String>,
        seenIds: MutableSet<String>,
        seenOrigins: MutableSet<String>,
    ): MutableList<SpooledSubscription>? {
        val next = reader.peekTokenChar()
        if (next == 'n'.code) {
            reader.readValue()
            return null
        }
        if (next != '['.code) throw IOException("备份中的 saved_subscriptions 格式无效")
        reader.expect('[')
        val list = ArrayList<SpooledSubscription>()
        if (reader.peekTokenChar() == ']'.code) {
            reader.readRawChar()
            return list
        }
        var idx = 0
        while (true) {
            if (reader.peekTokenChar() != '{'.code) throw IOException("备份中的第 ${idx + 1} 条订阅项无效")
            reader.expect('{')
            var subId = ""
            var subOrigin = ""
            var subName = ""
            var rawFile: File? = null
            if (reader.peekTokenChar() != '}'.code) {
                while (true) {
                    val fk = reader.readString()
                    reader.expect(':')
                    if (fk == "rawContent") {
                        if (reader.peekTokenChar() == '"'.code) {
                            val target = File(stageDir, "sub-$idx.json")
                            rawFile = target
                            reader.streamStringToFile(target, ConfigLibrary.MAX_SUBSCRIPTION_BYTES.toLong())
                        } else {
                            val value = reader.readValue()
                            if (value != null && value !== JSONObject.NULL) {
                                val target = File(stageDir, "sub-$idx.json")
                                rawFile = target
                                val bytes = value.toString().toByteArray(StandardCharsets.UTF_8)
                                if (bytes.size > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
                                    throw IOException("订阅正文超过 16 MB 限制")
                                }
                                FileOutputStream(target).use { it.write(bytes) }
                            }
                        }
                    } else {
                        val fv = reader.readValue()
                        val str = if (fv == null || fv === JSONObject.NULL) "" else fv.toString()
                        when (fk) {
                            "id" -> subId = str.trim()
                            "url" -> subOrigin = str.trim()
                            "name" -> subName = str.trim()
                        }
                    }
                    when (reader.peekTokenChar()) {
                        ','.code -> reader.readRawChar()
                        '}'.code -> {
                            reader.readRawChar()
                            break
                        }
                        else -> throw IOException("备份订阅对象格式无效")
                    }
                }
            } else {
                reader.readRawChar()
            }

            val label = subName.ifEmpty { "#${idx + 1}" }
            if (rawFile == null || !rawFile.isFile || rawFile.length() <= 0L) {
                throw IOException("订阅正文为空：$label")
            }
            val readBytes =
                KinoBackupFileIoSupport.readFileBytesBounded(rawFile, ConfigLibrary.MAX_SUBSCRIPTION_BYTES)
            var rawBytes: ByteArray? = readBytes
            var rawText: String? = String(readBytes, StandardCharsets.UTF_8)
            val digest = ConfigLibrary.hashBytes(readBytes)
            rawBytes = null
            KinoBackupJsonAndValidationSupport.validateSavedSubscriptionPayload(rawText, subOrigin, label)
            val canonicalId = ConfigLibrary.identity(subOrigin, rawText)
            val hasDerived = ConfigLibrary.rawJsonHasDerivedRuntimeSiteKeys(rawText)
            rawText = null

            if (subId.isNotEmpty() && subId != canonicalId) {
                throw IOException("备份中的第 ${idx + 1} 条订阅声明 ID 与来源地址冲突：$label")
            }
            if (subId.isNotEmpty() && !seenIds.add(subId)) {
                throw IOException("备份中的订阅正文存在重复 ID：$subId")
            }
            if (subOrigin.isNotEmpty() && !seenOrigins.add(subOrigin)) {
                throw IOException("备份中的订阅正文存在重复来源地址：$subOrigin")
            }
            val spooled = SpooledSubscription(subId, canonicalId, digest, subName, subOrigin, rawFile, hasDerived)
            if (byCanonicalId.put(canonicalId, spooled) != null) {
                throw IOException("备份中的订阅正文存在身份冲突：$label")
            }
            if (subOrigin.isNotEmpty()) canonicalByOrigin[subOrigin] = canonicalId
            list.add(spooled)
            idx++
            when (reader.peekTokenChar()) {
                ','.code -> reader.readRawChar()
                ']'.code -> {
                    reader.readRawChar()
                    break
                }
                else -> throw IOException("备份订阅列表格式无效")
            }
        }
        return list
    }

    private fun validateBookmarks(settings: JSONObject) {
        for (key in BOOKMARK_VALIDATION_KEYS) {
            if (!settings.has(key)) continue
            val rows = JSONArray(settings.get(key).toString())
            for (i in 0 until rows.length()) {
                if (key == Prefs.GLOBAL_SEARCH_HISTORY) {
                    if (rows.get(i) !is String) throw IOException("Invalid search history")
                } else {
                    val row = rows.getJSONObject(i)
                    if (row.optString("id").isEmpty() || row.optString("site").isEmpty()) {
                        throw IOException("Invalid bookmark")
                    }
                }
            }
        }
    }

    private fun validateMultiSourceBlock(
        tvMultiSourceCapable: Boolean,
        settings: JSONObject?,
        configJson: String?,
        originResolver: (String) -> String,
        hasCanonicalId: (String) -> Boolean,
        canonicalIdForOrigin: (String) -> String?,
    ): JSONObject? {
        if (!tvMultiSourceCapable ||
            settings == null ||
            !settings.has("tv_multi_source_state") ||
            settings.isNull("tv_multi_source_state")
        ) {
            return null
        }
        val msObj = settings.opt("tv_multi_source_state")
        if (msObj !is JSONObject) throw IOException("备份中的 tv_multi_source_state 格式无效")
        val parsed = TvMultiSourceStore.validateBackupStateJson(msObj)
        if (!parsed.initialized) return null

        if (configJson != null) {
            val trimmed = Cms.withoutComments(configJson).trim()
            if (!trimmed.startsWith("{")) throw IOException("Invalid backup config")
            JSONObject(trimmed)
        }
        val claimedIds = HashSet<String>()
        val seenOrigins = HashSet<String>()
        for (rec in parsed.subscriptions) {
            val label = rec.name.ifEmpty { rec.id }
            if (rec.origin.isNotEmpty() && !seenOrigins.add(rec.origin)) {
                throw IOException("备份中的多源状态存在重复来源地址：${rec.origin}")
            }
            val matchedId = when {
                rec.libraryEntryId.isNotEmpty() && hasCanonicalId(rec.libraryEntryId) -> rec.libraryEntryId
                rec.origin.isNotEmpty() -> canonicalIdForOrigin(rec.origin)
                else -> null
            } ?: throw IOException("备份中的多源订阅缺少对应原文：$label")
            if (rec.libraryEntryId.isNotEmpty() && rec.libraryEntryId != matchedId) {
                throw IOException("备份中的多源状态 ID 与订阅正文身份冲突：$label")
            }
            val matchedOrigin = originResolver(matchedId)
            if (rec.origin.isNotEmpty() && matchedOrigin.isNotEmpty() && rec.origin != matchedOrigin) {
                throw IOException("备份中的多源状态来源地址与正文不一致：$label")
            }
            if (!claimedIds.add(matchedId)) {
                throw IOException("备份中的多源状态与订阅正文存在一对多冲突：$label")
            }
        }
        return msObj
    }

    private fun parseLegacyConfigIfNeeded(
        configJson: String?,
        origin: String,
        hasMultiSource: Boolean,
    ): Cms.Config? {
        if (configJson == null) return null
        if (!hasMultiSource) return Cms.parseConfig(configJson, origin)
        return try {
            Cms.parseConfig(configJson, origin)
        } catch (_: IOException) {
            null
        }
    }

    private fun stageSubscriptionFiles(
        lib: ConfigLibrary?,
        plan: BackupRestorePlan,
        useMulti: Boolean,
    ): ConfigLibrary.StagedRestoreBatch? {
        if (lib == null) return null
        val now = System.currentTimeMillis()
        val spooled = plan.spooledSubscriptions
        if (spooled != null) {
            val inputs = ArrayList<ConfigLibrary.StagedSubInput>(spooled.size)
            for (i in spooled.indices) {
                val sub = spooled[i]
                if (sub.rawFile == null || !sub.rawFile.isFile) throw IOException("备份订阅暂存文件缺失")
                inputs.add(
                    ConfigLibrary.StagedSubInput(
                        sub.rawFile,
                        sub.canonicalId,
                        sub.digest,
                        sub.hasDerivedKeys,
                        sub.url,
                        sub.name.ifEmpty { "已恢复的订阅" },
                        "",
                        now + i,
                    ),
                )
            }
            return lib.stageRestoreBatch(inputs, useMulti)
        }
        val savedArr = plan.savedSubscriptions ?: return null
        val inputs = ArrayList<ConfigLibrary.StagedSubInput>(savedArr.length())
        for (i in 0 until savedArr.length()) {
            val sub = savedArr.optJSONObject(i) ?: throw IOException("备份订阅项无效")
            val raw = sub.optString("rawContent", "")
            if (raw.trim().isEmpty()) throw IOException("备份订阅正文为空")
            inputs.add(
                ConfigLibrary.StagedSubInput(
                    raw,
                    sub.optString("url", ""),
                    sub.optString("name", "已恢复的订阅"),
                    "",
                    now + i,
                ),
            )
        }
        return lib.stageRestoreBatch(inputs, useMulti)
    }

    private fun promptAndStartRestore(
        a: MainActivity,
        plan: BackupRestorePlan,
        preflightMs: Long,
        title: String,
        message: String,
        positiveLabel: String,
        entrySource: String,
        failureNotice: String,
        observer: BackupRestoreObserver?,
    ) {
        a.ui?.post {
            if (a.isFinishing || a.isDestroyed) {
                plan.cleanupTempFiles()
                return@post
            }
            val handled = AtomicBoolean(false)
            val dlg = AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(message)
                .setNegativeButton("取消") { _, _ ->
                    if (handled.compareAndSet(false, true)) plan.cleanupTempFiles()
                }
                .setPositiveButton(positiveLabel) { _, _ ->
                    if (!handled.compareAndSet(false, true)) return@setPositiveButton
                    startAsyncBackupRestore(a, plan, preflightMs, entrySource, failureNotice, observer)
                }
                .show()
            dlg.setOnDismissListener {
                val ui = a.ui
                if (ui != null) {
                    ui.post {
                        if (handled.compareAndSet(false, true)) plan.cleanupTempFiles()
                    }
                } else if (handled.compareAndSet(false, true)) {
                    plan.cleanupTempFiles()
                }
            }
        }
    }
}
