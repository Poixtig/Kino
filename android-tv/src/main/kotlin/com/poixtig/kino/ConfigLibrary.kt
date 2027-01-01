// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.ArrayList
import java.util.Collections
import java.util.HashMap
import java.util.HashSet
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/** Independent saved subscriptions; each retains its own base URL, spider and account settings. */
class ConfigLibrary(configDirectory: File?) {

    fun interface PrefsVisibilityProbe {
        fun areNewPrefsVisible(): Boolean
    }

    internal class ActiveRestoreState(
        val txId: String,
        var phase: String,
        val oldIndexExisted: Boolean,
        val oldStateExisted: Boolean
    ) {
        @Volatile var prefsVisibilityProbe: PrefsVisibilityProbe? = null
        @Volatile var prefsVisible: Boolean = false
        @Volatile var prefsPersisted: Boolean = false
    }

    fun interface CommitFaultInjector {
        @Throws(Exception::class)
        fun afterStep(step: String)
    }

    fun interface PrefsReplayCallback {
        @Throws(Exception::class)
        fun replayPrefs(newPrefs: JSONObject)
    }

    fun interface PrefsAppliedCheck {
        fun isTxApplied(txId: String): Boolean
    }

    /**
     * Test-only marker error that bypasses in-process rollback to simulate abrupt process death
     * mid-commit so cold-start recovery can be verified end-to-end.
     */
    class SimulatedProcessKill(message: String?) : Error(message)

    class StagedSubInput {
        @JvmField val raw: String?
        @JvmField val rawFile: File?
        @JvmField val precomputedId: String?
        @JvmField val precomputedDigest: String?
        @JvmField val precomputedDerivedKeys: Boolean
        @JvmField val origin: String
        @JvmField val name: String
        @JvmField val selected: String
        @JvmField val updatedAt: Long

        constructor(raw: String?, origin: String?, name: String?, selected: String?, updatedAt: Long) {
            this.raw = raw
            this.rawFile = null
            this.precomputedId = null
            this.precomputedDigest = null
            this.precomputedDerivedKeys = false
            this.origin = origin?.trim() ?: ""
            this.name = name ?: ""
            this.selected = selected ?: ""
            this.updatedAt = max(1L, updatedAt)
        }

        constructor(
            rawFile: File?,
            precomputedId: String?,
            precomputedDigest: String?,
            precomputedDerivedKeys: Boolean,
            origin: String?,
            name: String?,
            selected: String?,
            updatedAt: Long
        ) {
            this.raw = null
            this.rawFile = rawFile
            this.precomputedId = precomputedId
            this.precomputedDigest = precomputedDigest
            this.precomputedDerivedKeys = precomputedDerivedKeys
            this.origin = origin?.trim() ?: ""
            this.name = name ?: ""
            this.selected = selected ?: ""
            this.updatedAt = max(1L, updatedAt)
        }
    }

    class StagedRestoreBatch(
        @JvmField val directory: File,
        entries: List<Entry>,
        @JvmField val newIndexJson: String,
        @JvmField val createdFiles: List<File>
    ) {
        @JvmField val entries: List<Entry> = Collections.unmodifiableList(entries)

        /**
         * Deletes only newly created content files that are NOT referenced by the currently active
         * `subscriptions/index.json` on disk. Never deletes any content file referenced by the live
         * index.
         */
        fun cleanupCreatedFiles() {
            synchronized(LOCK) {
                val activeReferenced = readActiveIndexedContentNames(directory)
                for (f in createdFiles) {
                    if (f.isFile && !activeReferenced.contains(f.name)) {
                        f.delete()
                    }
                }
            }
        }
    }

    /**
     * Handle for a durable two-phase WAL restore transaction covering `subscriptions/index.json`,
     * `subscriptions/tv_multi_source_v1.json`, `config.json`, and preferences/watch-history replay.
     */
    class RestoreTransaction internal constructor(
        @JvmField val configDir: File,
        @JvmField val txId: String,
        private val stateRef: ActiveRestoreState?
    ) {
        private var finalized = false
        private var rolledBack = false

        fun isFinalized(): Boolean = finalized

        fun setPrefsVisible(visible: Boolean) {
            stateRef?.prefsVisible = visible
        }

        fun setPrefsVisibilityProbe(probe: PrefsVisibilityProbe?) {
            stateRef?.prefsVisibilityProbe = probe
        }

        @Throws(Exception::class)
        fun markCommittingPrefs(newPrefsJson: String?) {
            synchronized(LOCK) {
                if (finalized || rolledBack) {
                    throw IOException("还原事务状态无效，无法进入偏好写入阶段")
                }
                val dirKey = canonicalDirKey(configDir)
                val active = ACTIVE_IN_PROCESS_TX[dirKey]
                if (active == null || txId != active.txId) {
                    throw IOException("还原事务所有权已失效，无法进入偏好写入阶段")
                }
                val txDir = File(configDir, RESTORE_TX_DIR)
                val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
                if (!manifestFile.isFile) {
                    throw IOException("还原事务清单丢失，无法进入偏好写入阶段")
                }
                val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                if (txId != manifest.optString("txId", "")) {
                    throw IOException("还原事务编号不匹配，无法进入偏好写入阶段")
                }
                val hasPrefs = !newPrefsJson.isNullOrEmpty()
                if (hasPrefs && newPrefsJson != null) {
                    var persistedPrefsJson = newPrefsJson
                    try {
                        val snapObj = JSONObject(newPrefsJson)
                        snapObj.put(RESTORE_TX_META_KEY, txId)
                        persistedPrefsJson = snapObj.toString()
                    } catch (_: Throwable) {
                    }
                    writeBytesInDir(
                        txDir,
                        File(txDir, "new-prefs.json"),
                        persistedPrefsJson.toByteArray(StandardCharsets.UTF_8)
                    )
                }
                manifest.put("phase", PHASE_COMMITTING_PREFS)
                manifest.put("hasNewPrefs", hasPrefs)
                manifest.put("prefsPersisted", false)
                writeBytesInDir(
                    txDir,
                    manifestFile,
                    manifest.toString().toByteArray(StandardCharsets.UTF_8)
                )
                active.phase = PHASE_COMMITTING_PREFS
            }
            val hook = restoreCommitFaultInjector
            if (hook != null) {
                try {
                    hook.afterStep("committing_prefs")
                } catch (kill: SimulatedProcessKill) {
                    synchronized(LOCK) {
                        clearActiveRestoreIfOwnedLocked(configDir, txId)
                    }
                    throw kill
                }
            }
        }

        @Throws(Exception::class)
        fun markPrefsPersisted() {
            synchronized(LOCK) {
                if (finalized || rolledBack) {
                    throw IOException("还原事务状态无效，无法确认偏好落盘")
                }
                val dirKey = canonicalDirKey(configDir)
                val active = ACTIVE_IN_PROCESS_TX[dirKey]
                if (active == null || txId != active.txId) {
                    throw IOException("还原事务所有权已失效，无法确认偏好落盘")
                }
                val txDir = File(configDir, RESTORE_TX_DIR)
                val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
                if (manifestFile.isFile) {
                    try {
                        val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                        if (txId == manifest.optString("txId", "")) {
                            manifest.put("phase", PHASE_PREFS_PERSISTED)
                            manifest.put("prefsPersisted", true)
                            writeBytesInDir(
                                txDir,
                                manifestFile,
                                manifest.toString().toByteArray(StandardCharsets.UTF_8)
                            )
                        }
                    } catch (_: Throwable) {
                        // Even if disk manifest update fails here, SharedPreferences already
                        // atomically persisted RESTORE_TX_APPLIED_ID_PREF = txId.
                    }
                }
                active.phase = PHASE_PREFS_PERSISTED
                active.prefsVisibilityProbe = null
                active.prefsVisible = true
                active.prefsPersisted = true
            }
            val hook = restoreCommitFaultInjector
            if (hook != null) {
                try {
                    hook.afterStep("prefs_persisted")
                } catch (kill: SimulatedProcessKill) {
                    synchronized(LOCK) {
                        clearActiveRestoreIfOwnedLocked(configDir, txId)
                    }
                    throw kill
                }
            }
        }

        fun abandonFinalizeKeepForwardWal() {
            synchronized(LOCK) {
                if (finalized || rolledBack) return
                val txDir = File(configDir, RESTORE_TX_DIR)
                val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
                if (manifestFile.isFile) {
                    try {
                        val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                        if (txId == manifest.optString("txId", "") &&
                            PHASE_PREFS_PERSISTED != manifest.optString("phase", "")
                        ) {
                            manifest.put("phase", PHASE_PREFS_PERSISTED)
                            manifest.put("prefsPersisted", true)
                            writeBytesInDir(
                                txDir,
                                manifestFile,
                                manifest.toString().toByteArray(StandardCharsets.UTF_8)
                            )
                        }
                    } catch (_: Throwable) {
                    }
                }
                if (stateRef != null) {
                    stateRef.phase = PHASE_PREFS_PERSISTED
                    stateRef.prefsVisibilityProbe = null
                    stateRef.prefsVisible = true
                    stateRef.prefsPersisted = true
                }
                clearActiveRestoreIfOwnedLocked(configDir, txId)
            }
        }

        @Throws(IOException::class)
        fun finalizeCommit() {
            synchronized(LOCK) {
                if (finalized) return
                if (rolledBack) throw IOException("还原事务已回滚，无法提交")
                val dirKey = canonicalDirKey(configDir)
                val active = ACTIVE_IN_PROCESS_TX[dirKey]
                if (active == null || txId != active.txId) {
                    throw IOException("还原事务所有权已丢失，无法确认提交")
                }
                val txDir = File(configDir, RESTORE_TX_DIR)
                val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
                if (!manifestFile.isFile) {
                    throw IOException("还原事务清单已被移除，无法确认提交")
                }
                try {
                    val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                    if (txId != manifest.optString("txId", "")) {
                        throw IOException("还原事务编号不匹配，无法确认提交")
                    }
                } catch (ioe: IOException) {
                    throw ioe
                } catch (parseErr: Exception) {
                    throw IOException("还原事务清单损坏，无法确认提交", parseErr)
                }
                if (!manifestFile.delete()) {
                    throw IOException("无法清理还原事务标记")
                }
                deleteDirectoryRecursive(txDir)
                clearActiveRestoreIfOwnedLocked(configDir, txId)
                finalized = true
            }
        }

        fun rollback() {
            synchronized(LOCK) {
                if (finalized || rolledBack) return
                if (stateRef != null) {
                    stateRef.prefsVisibilityProbe = null
                    stateRef.prefsVisible = false
                }
                rollbackRestoreTransactionLocked(configDir, txId)
                clearActiveRestoreIfOwnedLocked(configDir, txId)
                rolledBack = true
            }
        }
    }

    class Entry @Throws(Exception::class) constructor(value: JSONObject) {
        @JvmField val id: String = value.getString("id")
        @JvmField val origin: String = value.getString("origin")
        @JvmField val name: String = value.getString("name")
        @JvmField val selected: String = value.optString("selected")
        @JvmField val digest: String = value.getString("digest")
        @JvmField val updated: Long = max(1L, value.optLong("updated", 1L))
        @JvmField val cleanHistory: List<String>

        init {
            if (!RX_SHA256_HEX.matcher(id).matches() || !RX_SHA256_HEX.matcher(digest).matches()) {
                throw IOException("保存的订阅索引损坏，原文件已保留")
            }
            val hist = ArrayList<String>()
            val histArr = value.optJSONArray("cleanHistory")
            if (histArr != null) {
                for (i in 0 until histArr.length()) {
                    val d = histArr.optString(i, "").trim()
                    if (RX_SHA256_HEX.matcher(d).matches() && !hist.contains(d)) {
                        hist.add(d)
                    }
                }
            }
            cleanHistory = Collections.unmodifiableList(hist)
        }
    }

    @JvmField
    val directory: File = File(configDirectory, "subscriptions")

    @Throws(Exception::class)
    private fun index(): JSONArray {
        val configDir = directory.parentFile
        recoverInterruptedRestoreIfNeeded(configDir)
        val target = File(directory, "index.json")
        var file = resolveLiveOrOldSnapshotForRead(configDir, target, "old-index.json", false)
            ?: return JSONArray()
        if (file === target && !file.exists() && File(directory, "index.json.bak").exists()) {
            file = File(directory, "index.json.bak")
        }
        if (!file.exists()) return JSONArray()
        return JSONArray(read(file, 1024 * 1024))
    }

    @Throws(Exception::class)
    fun entries(): List<Entry> {
        synchronized(LOCK) {
            val items = index()
            val out = ArrayList<Entry>(items.length())
            for (i in 0 until items.length()) {
                out.add(Entry(items.getJSONObject(i)))
            }
            return out
        }
    }

    @JvmOverloads
    @Throws(Exception::class)
    fun remember(
        raw: String?,
        origin: String?,
        name: String?,
        selected: String?,
        updatedAt: Long = System.currentTimeMillis()
    ): Entry {
        if (raw == null) throw IOException("订阅正文为空")
        val rawBytes = raw.toByteArray(StandardCharsets.UTF_8)
        if (rawBytes.size > MAX_SUBSCRIPTION_BYTES) {
            throw IOException("保存的订阅文件过大（超过 16 MB 限制），原订阅已保留")
        }
        synchronized(LOCK) {
            val source = origin?.trim() ?: ""
            val id = identity(source, raw)
            val digest = hashBytes(rawBytes)
            val stamp = max(1L, updatedAt)
            val items = index()
            var position = items.length()
            var previousEntry: Entry? = null
            for (i in 0 until items.length()) {
                val existing = Entry(items.getJSONObject(i))
                if (id == existing.id) {
                    position = i
                    previousEntry = existing
                    break
                }
            }
            val cleanHistory = JSONArray()
            val seenHistory = ArrayList<String>()
            val incomingClean = !rawJsonHasDerivedRuntimeSiteKeys(raw)
            if (incomingClean) {
                seenHistory.add(digest)
            }
            if (previousEntry != null) {
                for (d in previousEntry.cleanHistory) {
                    if (seenHistory.size >= MAX_CLEAN_HISTORY) break
                    if (!seenHistory.contains(d)) seenHistory.add(d)
                }
                if (previousEntry.cleanHistory.isEmpty() &&
                    !seenHistory.contains(previousEntry.digest) &&
                    seenHistory.size < MAX_CLEAN_HISTORY
                ) {
                    try {
                        val prevRaw = raw(previousEntry)
                        if (!rawJsonHasDerivedRuntimeSiteKeys(prevRaw)) {
                            seenHistory.add(previousEntry.digest)
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            for (d in seenHistory) cleanHistory.put(d)
            val value = JSONObject()
                .put("id", id)
                .put("origin", source)
                .put("name", name)
                .put("selected", selected ?: "")
                .put("digest", digest)
                .put("updated", stamp)
                .put("cleanHistory", cleanHistory)
            val saved = Entry(value)
            val content = content(saved)
            var createdContent = false
            if (!content.exists()) {
                writeBytes(content, rawBytes)
                createdContent = true
            } else if (!content.isFile) {
                throw IOException("无法写入订阅正文（目标不是文件）：${content.name}")
            }
            try {
                verifyContentFile(content, digest, MAX_SUBSCRIPTION_BYTES)
            } catch (verifyError: Exception) {
                if (createdContent) content.delete()
                throw verifyError
            }
            items.put(position, value)
            write(File(directory, "index.json"), items.toString())
            return saved
        }
    }

    @Throws(Exception::class)
    fun stageRestoreBatch(inputs: List<StagedSubInput>?, replaceAllEntries: Boolean): StagedRestoreBatch {
        if (inputs == null) {
            throw IOException("待还原订阅列表为空")
        }
        synchronized(LOCK) {
            recoverInterruptedRestoreIfNeeded(directory.parentFile)
            if (!directory.exists() && !directory.mkdirs()) {
                throw IOException("无法创建订阅目录")
            }
            val baseItems = if (replaceAllEntries) JSONArray() else index()
            val mergedJson = ArrayList<JSONObject>()
            val posById = HashMap<String, Int>()
            val prevById = HashMap<String, Entry>()
            for (i in 0 until baseItems.length()) {
                val obj = baseItems.getJSONObject(i)
                val existing = Entry(obj)
                posById[existing.id] = mergedJson.size
                prevById[existing.id] = existing
                mergedJson.add(obj)
            }

            val createdFiles = ArrayList<File>()
            val batchSeenIds = HashSet<String>()
            try {
                for (input in inputs) {
                    if (input.raw == null && input.rawFile == null) {
                        throw IOException("备份订阅正文为空")
                    }
                    val source = input.origin
                    var rawBytes: ByteArray? = null
                    var id: String?
                    var digest: String?
                    var hasDerived: Boolean
                    val rawFile = input.rawFile
                    if (rawFile != null) {
                        if (!rawFile.isFile || rawFile.length() <= 0L) {
                            throw IOException("暂存的备份订阅文件不可读")
                        }
                        if (rawFile.length() > MAX_SUBSCRIPTION_BYTES) {
                            throw IOException("保存的订阅文件过大（超过 16 MB 限制），原订阅已保留")
                        }
                        id = input.precomputedId
                        digest = input.precomputedDigest
                        hasDerived = input.precomputedDerivedKeys
                        if (id.isNullOrEmpty() || digest.isNullOrEmpty()) {
                            rawBytes = readRawBytes(rawFile, MAX_SUBSCRIPTION_BYTES)
                            val loaded = String(rawBytes, StandardCharsets.UTF_8)
                            id = identity(source, loaded)
                            digest = hashBytes(rawBytes)
                            hasDerived = rawJsonHasDerivedRuntimeSiteKeys(loaded)
                        }
                    } else {
                        val rawStr = input.raw ?: throw IOException("订阅正文为空，无法保存")
                        rawBytes = rawStr.toByteArray(StandardCharsets.UTF_8)
                        if (rawBytes.size > MAX_SUBSCRIPTION_BYTES) {
                            throw IOException("保存的订阅文件过大（超过 16 MB 限制），原订阅已保留")
                        }
                        id = identity(source, rawStr)
                        digest = hashBytes(rawBytes)
                        hasDerived = rawJsonHasDerivedRuntimeSiteKeys(rawStr)
                    }
                    if (!batchSeenIds.add(id)) {
                        throw IOException("备份中存在重复来源或冲突订阅 ID：$id")
                    }
                    val previousEntry = prevById[id]
                    val cleanHistory = JSONArray()
                    val seenHistory = ArrayList<String>()
                    if (!hasDerived) {
                        seenHistory.add(digest)
                    }
                    if (!replaceAllEntries && previousEntry != null) {
                        for (d in previousEntry.cleanHistory) {
                            if (seenHistory.size >= MAX_CLEAN_HISTORY) break
                            if (!seenHistory.contains(d)) seenHistory.add(d)
                        }
                    }
                    for (d in seenHistory) cleanHistory.put(d)
                    val value = JSONObject()
                        .put("id", id)
                        .put("origin", source)
                        .put("name", input.name)
                        .put("selected", input.selected)
                        .put("digest", digest)
                        .put("updated", input.updatedAt)
                        .put("cleanHistory", cleanHistory)
                    val saved = Entry(value)
                    val contentFile = content(saved)
                    if (contentFile.exists()) {
                        if (!contentFile.isFile) {
                            throw IOException("无法写入订阅正文（目标不可写）：${contentFile.absolutePath}")
                        }
                        try {
                            verifyContentFile(contentFile, digest, MAX_SUBSCRIPTION_BYTES)
                        } catch (_: Exception) {
                            if (rawFile != null) {
                                copyFileAtomicInDir(directory, rawFile, contentFile)
                            } else {
                                writeBytes(contentFile, rawBytes ?: throw IOException("订阅正文缺失，无法写入"))
                            }
                            verifyContentFile(contentFile, digest, MAX_SUBSCRIPTION_BYTES)
                        }
                    } else {
                        if (rawFile != null) {
                            copyFileAtomicInDir(directory, rawFile, contentFile)
                        } else {
                            writeBytes(contentFile, rawBytes ?: throw IOException("订阅正文缺失，无法写入"))
                        }
                        createdFiles.add(contentFile)
                        verifyContentFile(contentFile, digest, MAX_SUBSCRIPTION_BYTES)
                    }
                    val existingPos = posById[id]
                    if (existingPos != null) {
                        mergedJson[existingPos] = value
                    } else {
                        posById[id] = mergedJson.size
                        mergedJson.add(value)
                    }
                    prevById[id] = saved
                }
                val finalArr = JSONArray()
                val finalEntries = ArrayList<Entry>(mergedJson.size)
                for (o in mergedJson) {
                    finalArr.put(o)
                    finalEntries.add(Entry(o))
                }
                return StagedRestoreBatch(directory, finalEntries, finalArr.toString(), createdFiles)
            } catch (err: Throwable) {
                val activeReferenced = readActiveIndexedContentNames(directory)
                for (f in createdFiles) {
                    if (f.isFile && !activeReferenced.contains(f.name)) {
                        f.delete()
                    }
                }
                if (err is Exception) throw err
                throw IOException("备份订阅暂存失败：${err.message}", err)
            }
        }
    }

    @Throws(Exception::class)
    fun remove(id: String?): Boolean {
        if (id.isNullOrEmpty()) return false
        synchronized(LOCK) {
            val items = index()
            val kept = JSONArray()
            val removed = ArrayList<Entry>()
            val activeFiles = HashSet<String>()
            for (i in 0 until items.length()) {
                val entry = Entry(items.getJSONObject(i))
                if (id == entry.id) {
                    removed.add(entry)
                } else {
                    kept.put(items.getJSONObject(i))
                    activeFiles.add(content(entry).name)
                }
            }
            if (removed.isEmpty()) return false
            write(File(directory, "index.json"), kept.toString())
            for (r in removed) {
                val f = content(r)
                if (!activeFiles.contains(f.name)) f.delete()
            }
            return true
        }
    }

    @Throws(Exception::class)
    fun rememberIfAbsent(raw: String?, origin: String?, name: String?, selected: String?) {
        synchronized(LOCK) {
            val id = identity(origin, raw)
            for (entry in entries()) if (entry.id == id) return
            remember(raw, origin, name, selected)
        }
    }

    @Throws(Exception::class)
    fun raw(entry: Entry): String = read(content(entry), MAX_SUBSCRIPTION_BYTES, entry.digest)

    fun contentFile(entry: Entry): File = content(entry)

    private fun content(entry: Entry): File = File(directory, "${entry.id}-${entry.digest}.json")

    @Throws(Exception::class)
    private fun write(target: File, raw: String) {
        writeBytes(target, raw.toByteArray(StandardCharsets.UTF_8))
    }

    @Throws(Exception::class)
    private fun writeBytes(target: File, data: ByteArray) {
        if (!directory.exists() && !directory.mkdirs()) throw IOException("无法创建订阅目录")
        val pending = File.createTempFile("subscription-", ".tmp", directory)
        try {
            FileOutputStream(pending).use { out ->
                out.write(data)
                out.fd.sync()
            }
            if (!pending.renameTo(target)) {
                val backup = File(directory, "${target.name}.bak")
                if (!target.isFile ||
                    (backup.exists() && !backup.delete()) ||
                    !target.renameTo(backup)
                ) {
                    throw IOException("无法保存订阅，原文件已保留")
                }
                if (!pending.renameTo(target)) {
                    backup.renameTo(target)
                    throw IOException("无法保存订阅，原文件已保留")
                }
                backup.delete()
            }
        } finally {
            pending.delete()
        }
    }

    companion object {
        private val RX_SHA256_HEX = Pattern.compile("[0-9a-f]{64}")

        /** Unified single-subscription UTF-8 byte cap shared by download, parse, storage & readback. */
        const val MAX_SUBSCRIPTION_BYTES = 16 * 1024 * 1024

        /** Unified WAL preferences/history replay byte cap matching SettingsScreen.MAX_BACKUP_BYTES. */
        const val MAX_RESTORE_PREFS_BYTES = 64 * 1024 * 1024

        /** Preference key atomically persisted alongside restored settings/history. */
        const val RESTORE_TX_APPLIED_ID_PREF = "restore_tx_applied_id"

        /** Internal WAL-only metadata key embedded in `new-prefs.json` for startup replay. */
        const val RESTORE_TX_META_KEY = "__kino_restore_tx_id"

        private const val RUNTIME_SITE_KEY_SEPARATOR = "::"
        private const val MAX_CLEAN_HISTORY = 8
        private const val RESTORE_TX_DIR = "restore-tx"
        private const val RESTORE_TX_MANIFEST = "manifest.json"
        private const val PHASE_PREPARED = "PREPARED"
        private const val PHASE_COMMITTING_PREFS = "COMMITTING_PREFS"
        private const val PHASE_PREFS_PERSISTED = "PREFS_PERSISTED"
        private val LOCK = Any()

        private val ACTIVE_IN_PROCESS_TX = HashMap<String, ActiveRestoreState>()

        /** Test-only hook to simulate mid-commit write failures or interrupted commits. */
        @JvmField
        @Volatile
        var restoreCommitFaultInjector: CommitFaultInjector? = null

        @JvmStatic
        fun canonicalDirKey(configDir: File?): String {
            if (configDir == null) return ""
            return try {
                configDir.canonicalPath
            } catch (_: IOException) {
                configDir.absolutePath
            }
        }

        @JvmStatic
        fun isRestoreActiveInProcess(configDir: File?): Boolean {
            if (configDir == null) return false
            synchronized(LOCK) {
                if (ACTIVE_IN_PROCESS_TX.isEmpty()) return false
                return ACTIVE_IN_PROCESS_TX.containsKey(canonicalDirKey(configDir))
            }
        }

        @JvmStatic
        fun resolveLiveOrOldSnapshotForRead(
            configDir: File?,
            liveFile: File?,
            oldTxFileName: String,
            isStateFile: Boolean
        ): File? {
            if (configDir == null) return liveFile
            synchronized(LOCK) {
                val active = ACTIVE_IN_PROCESS_TX[canonicalDirKey(configDir)] ?: return liveFile
                var visible = active.prefsPersisted || active.prefsVisible
                if (!visible) {
                    val probe = active.prefsVisibilityProbe
                    if (probe != null) {
                        visible = try {
                            probe.areNewPrefsVisible()
                        } catch (_: Throwable) {
                            false
                        }
                    }
                }
                if (!visible) {
                    val existed = if (isStateFile) active.oldStateExisted else active.oldIndexExisted
                    if (!existed) return null
                    return File(File(configDir, RESTORE_TX_DIR), oldTxFileName)
                }
                return liveFile
            }
        }

        @JvmStatic
        fun readActiveIndexedContentNames(subsDir: File?): Set<String> {
            val referenced = HashSet<String>()
            if (subsDir == null) return referenced
            val indexTarget = File(subsDir, "index.json")
            if (!indexTarget.isFile) return referenced
            try {
                val idx = JSONArray(read(indexTarget, 1024 * 1024))
                for (i in 0 until idx.length()) {
                    val e = Entry(idx.getJSONObject(i))
                    referenced.add("${e.id}-${e.digest}.json")
                }
            } catch (_: Throwable) {
            }
            return referenced
        }

        private fun clearActiveRestoreIfOwnedLocked(configDir: File, txId: String?) {
            val dirKey = canonicalDirKey(configDir)
            val active = ACTIVE_IN_PROCESS_TX[dirKey]
            if (active != null && (txId == null || txId == active.txId)) {
                ACTIVE_IN_PROCESS_TX.remove(dirKey)
            }
        }

        @JvmStatic
        fun isDerivedRuntimeSiteKey(key: String?): Boolean {
            if (key == null) return false
            val idx = key.lastIndexOf(RUNTIME_SITE_KEY_SEPARATOR)
            if (idx <= 0 || idx + RUNTIME_SITE_KEY_SEPARATOR.length + 8 != key.length) {
                return false
            }
            val tail = key.substring(idx + RUNTIME_SITE_KEY_SEPARATOR.length)
            for (i in 0 until tail.length) {
                val c = tail[i]
                val hex = (c in '0'..'9') || (c in 'a'..'f')
                if (!hex) return false
            }
            return true
        }

        @JvmStatic
        fun rawJsonHasDerivedRuntimeSiteKeys(raw: String?): Boolean {
            if (raw == null || !raw.contains(RUNTIME_SITE_KEY_SEPARATOR)) return false
            try {
                val trimmed = stripJsonComments(raw).trim()
                if (!trimmed.startsWith("{")) return false
                val root = JSONObject(trimmed)
                val sites = root.optJSONArray("sites") ?: return false
                for (i in 0 until sites.length()) {
                    val o = sites.optJSONObject(i)
                    if (o != null && isDerivedRuntimeSiteKey(o.optString("key", ""))) {
                        return true
                    }
                }
            } catch (_: Throwable) {
            }
            return false
        }

        private fun stripJsonComments(raw: String?): String {
            if (raw.isNullOrEmpty()) return ""
            if (raw.indexOf("//") < 0 && raw.indexOf("/*") < 0) return raw
            val out = StringBuilder(raw.length)
            var inString = false
            var escaped = false
            val len = raw.length
            var i = 0
            while (i < len) {
                val c = raw[i]
                if (inString) {
                    out.append(c)
                    if (escaped) {
                        escaped = false
                    } else if (c == '\\') {
                        escaped = true
                    } else if (c == '"') {
                        inString = false
                    }
                    i++
                    continue
                }
                if (c == '"') {
                    inString = true
                    out.append(c)
                    i++
                    continue
                }
                if (c == '/' && i + 1 < len) {
                    val next = raw[i + 1]
                    if (next == '/') {
                        i += 2
                        while (i < len && raw[i] != '\n' && raw[i] != '\r') i++
                        if (i < len) out.append(raw[i])
                        i++
                        continue
                    }
                    if (next == '*') {
                        i += 2
                        while (i + 1 < len && !(raw[i] == '*' && raw[i + 1] == '/')) i++
                        i += 2
                        continue
                    }
                }
                out.append(c)
                i++
            }
            return out.toString()
        }

        @JvmStatic
        @Throws(Exception::class)
        fun hash(value: String): String = hashBytes(value.toByteArray(StandardCharsets.UTF_8))

        @JvmStatic
        @Throws(Exception::class)
        fun hashBytes(rawBytes: ByteArray): String {
            val bytes = MessageDigest.getInstance("SHA-256").digest(rawBytes)
            return digestHex(bytes)
        }

        private fun digestHex(bytes: ByteArray): String {
            val digits = "0123456789abcdef"
            val out = CharArray(bytes.size * 2)
            var i = 0
            for (b in bytes) {
                out[i++] = digits[(b.toInt() and 255) ushr 4]
                out[i++] = digits[b.toInt() and 15]
            }
            return String(out)
        }

        @JvmStatic
        fun isLocalFileOrigin(origin: String?): Boolean {
            return origin != null && origin.trim().lowercase(Locale.ROOT).startsWith("file:")
        }

        @JvmStatic
        @Throws(Exception::class)
        fun identity(origin: String?, raw: String?): String {
            return hash(
                if (origin == null || origin.trim().isEmpty()) "local:$raw"
                else "url:${origin.trim()}"
            )
        }

        @JvmStatic
        @Throws(Exception::class)
        fun beginAndWriteRestoreTransaction(
            configDir: File?,
            newIndexJson: String?,
            newMultiStateJson: String?,
            newConfigRaw: String?,
            createdContentFiles: List<File>?
        ): RestoreTransaction {
            if (configDir == null) throw IOException("配置目录不可用")
            synchronized(LOCK) {
                recoverInterruptedRestoreIfNeeded(configDir)
                val dirKey = canonicalDirKey(configDir)
                if (ACTIVE_IN_PROCESS_TX.containsKey(dirKey)) {
                    throw IOException("已有备份还原正在进行，请稍候重试")
                }
                val subsDir = File(configDir, "subscriptions")
                if (!subsDir.exists() && !subsDir.mkdirs()) {
                    throw IOException("无法创建订阅目录")
                }
                val indexTarget = File(subsDir, "index.json")
                val stateTarget = File(subsDir, "tv_multi_source_v1.json")
                val configTarget = File(configDir, "config.json")

                val txDir = File(configDir, RESTORE_TX_DIR)
                deleteDirectoryRecursive(txDir)
                if (!txDir.mkdirs()) {
                    throw IOException("无法创建备份还原事务目录")
                }

                val oldIndexExisted = indexTarget.isFile
                val oldStateExisted = stateTarget.isFile
                val oldConfigExisted = configTarget.isFile
                if (oldIndexExisted) {
                    copyFileWithSync(indexTarget, File(txDir, "old-index.json"))
                }
                if (oldStateExisted) {
                    copyFileWithSync(stateTarget, File(txDir, "old-state.json"))
                }
                if (oldConfigExisted) {
                    copyFileWithSync(configTarget, File(txDir, "old-config.json"))
                }
                if (newIndexJson != null) {
                    writeBytesInDir(
                        txDir,
                        File(txDir, "new-index.json"),
                        newIndexJson.toByteArray(StandardCharsets.UTF_8)
                    )
                }
                if (newMultiStateJson != null) {
                    writeBytesInDir(
                        txDir,
                        File(txDir, "new-state.json"),
                        newMultiStateJson.toByteArray(StandardCharsets.UTF_8)
                    )
                }
                if (newConfigRaw != null) {
                    writeBytesInDir(
                        txDir,
                        File(txDir, "new-config.json"),
                        newConfigRaw.toByteArray(StandardCharsets.UTF_8)
                    )
                }

                val createdNames = JSONArray()
                if (createdContentFiles != null) {
                    for (f in createdContentFiles) {
                        createdNames.put(f.name)
                    }
                }
                val txId = UUID.randomUUID().toString()
                val manifest = JSONObject()
                    .put("txId", txId)
                    .put("phase", PHASE_PREPARED)
                    .put("oldIndexExisted", oldIndexExisted)
                    .put("oldStateExisted", oldStateExisted)
                    .put("oldConfigExisted", oldConfigExisted)
                    .put("updateIndex", newIndexJson != null)
                    .put("updateState", newMultiStateJson != null)
                    .put("updateConfig", newConfigRaw != null)
                    .put("hasNewPrefs", false)
                    .put("createdFiles", createdNames)
                writeBytesInDir(
                    txDir,
                    File(txDir, RESTORE_TX_MANIFEST),
                    manifest.toString().toByteArray(StandardCharsets.UTF_8)
                )
                val activeState = ActiveRestoreState(txId, PHASE_PREPARED, oldIndexExisted, oldStateExisted)
                ACTIVE_IN_PROCESS_TX[dirKey] = activeState

                val hook = restoreCommitFaultInjector
                try {
                    if (newIndexJson != null) {
                        writeBytesInDir(
                            subsDir,
                            indexTarget,
                            newIndexJson.toByteArray(StandardCharsets.UTF_8)
                        )
                        hook?.afterStep("index")
                    }
                    if (newMultiStateJson != null) {
                        writeBytesInDir(
                            subsDir,
                            stateTarget,
                            newMultiStateJson.toByteArray(StandardCharsets.UTF_8)
                        )
                        hook?.afterStep("state")
                    }
                    if (newConfigRaw != null) {
                        writeBytesInDir(
                            configDir,
                            configTarget,
                            newConfigRaw.toByteArray(StandardCharsets.UTF_8)
                        )
                        hook?.afterStep("config")
                    }
                    return RestoreTransaction(configDir, txId, activeState)
                } catch (kill: SimulatedProcessKill) {
                    clearActiveRestoreIfOwnedLocked(configDir, txId)
                    throw kill
                } catch (commitErr: Throwable) {
                    rollbackRestoreTransactionLocked(configDir, txId)
                    clearActiveRestoreIfOwnedLocked(configDir, txId)
                    if (commitErr is Exception) throw commitErr
                    throw IOException("备份还原提交失败，已回滚原数据：${commitErr.message}", commitErr)
                }
            }
        }

        @JvmStatic
        @JvmOverloads
        fun recoverInterruptedRestoreIfNeeded(
            configDir: File?,
            prefsReplay: PrefsReplayCallback? = null,
            prefsAppliedCheck: PrefsAppliedCheck? = null
        ) {
            if (configDir == null || !configDir.isDirectory) return
            val txDir = File(configDir, RESTORE_TX_DIR)
            if (!txDir.exists()) return
            synchronized(LOCK) {
                if (ACTIVE_IN_PROCESS_TX.containsKey(canonicalDirKey(configDir))) {
                    return
                }
                if (!txDir.exists()) return
                val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
                if (!manifestFile.isFile) {
                    deleteDirectoryRecursive(txDir)
                    return
                }
                try {
                    val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                    val phase = manifest.optString("phase", "")
                    val txId = manifest.optString("txId", "")
                    var prefsAlreadyPersisted =
                        PHASE_PREFS_PERSISTED == phase || manifest.optBoolean("prefsPersisted", false)
                    if (!prefsAlreadyPersisted &&
                        PHASE_COMMITTING_PREFS == phase &&
                        prefsAppliedCheck != null &&
                        txId.isNotEmpty()
                    ) {
                        try {
                            if (prefsAppliedCheck.isTxApplied(txId)) {
                                prefsAlreadyPersisted = true
                            }
                        } catch (_: Throwable) {
                        }
                    }
                    if (prefsAlreadyPersisted) {
                        if (prefsReplay != null || prefsAppliedCheck != null) {
                            manifestFile.delete()
                            deleteDirectoryRecursive(txDir)
                        }
                        return
                    }
                    if (PHASE_COMMITTING_PREFS == phase) {
                        rollForwardRestoreTransactionLocked(configDir, manifest, prefsReplay)
                        return
                    }
                } catch (_: Throwable) {
                }
                rollbackRestoreTransactionLocked(configDir, null)
            }
        }

        private fun rollForwardRestoreTransactionLocked(
            configDir: File,
            manifest: JSONObject,
            prefsReplay: PrefsReplayCallback?
        ) {
            val txDir = File(configDir, RESTORE_TX_DIR)
            val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
            try {
                val needsPrefsReplay = manifest.optBoolean("hasNewPrefs", false)
                if (needsPrefsReplay && prefsReplay == null) {
                    return
                }
                val subsDir = File(configDir, "subscriptions")
                val indexTarget = File(subsDir, "index.json")
                val stateTarget = File(subsDir, "tv_multi_source_v1.json")
                val configTarget = File(configDir, "config.json")

                if (manifest.optBoolean("updateIndex", false)) {
                    val newIdx = File(txDir, "new-index.json")
                    if (newIdx.isFile) {
                        restoreOrDeleteTarget(subsDir, indexTarget, newIdx, true)
                    }
                }
                if (manifest.optBoolean("updateState", false)) {
                    val newSt = File(txDir, "new-state.json")
                    if (newSt.isFile) {
                        restoreOrDeleteTarget(subsDir, stateTarget, newSt, true)
                    }
                }
                if (manifest.optBoolean("updateConfig", false)) {
                    val newCfg = File(txDir, "new-config.json")
                    if (newCfg.isFile) {
                        restoreOrDeleteTarget(configDir, configTarget, newCfg, true)
                    }
                }
                if (needsPrefsReplay) {
                    val newPrefsFile = File(txDir, "new-prefs.json")
                    if (!newPrefsFile.isFile) {
                        throw IOException("缺少待重放的偏好快照文件")
                    }
                    val newPrefs = JSONObject(read(newPrefsFile, MAX_RESTORE_PREFS_BYTES))
                    prefsReplay?.replayPrefs(newPrefs)
                }
                manifestFile.delete()
                deleteDirectoryRecursive(txDir)
            } catch (_: Throwable) {
            }
        }

        private fun rollbackRestoreTransactionLocked(configDir: File, expectedTxId: String?) {
            val txDir = File(configDir, RESTORE_TX_DIR)
            val manifestFile = File(txDir, RESTORE_TX_MANIFEST)
            if (!manifestFile.isFile) {
                deleteDirectoryRecursive(txDir)
                return
            }
            try {
                val manifest = JSONObject(read(manifestFile, 1024 * 1024))
                if (!expectedTxId.isNullOrEmpty() && expectedTxId != manifest.optString("txId", "")) {
                    return
                }
                val subsDir = File(configDir, "subscriptions")
                val indexTarget = File(subsDir, "index.json")
                val stateTarget = File(subsDir, "tv_multi_source_v1.json")
                val configTarget = File(configDir, "config.json")

                if (manifest.optBoolean("updateIndex", true)) {
                    restoreOrDeleteTarget(
                        subsDir,
                        indexTarget,
                        File(txDir, "old-index.json"),
                        manifest.optBoolean("oldIndexExisted", false)
                    )
                }
                if (manifest.optBoolean("updateState", true)) {
                    restoreOrDeleteTarget(
                        subsDir,
                        stateTarget,
                        File(txDir, "old-state.json"),
                        manifest.optBoolean("oldStateExisted", false)
                    )
                }
                if (manifest.optBoolean("updateConfig", true)) {
                    restoreOrDeleteTarget(
                        configDir,
                        configTarget,
                        File(txDir, "old-config.json"),
                        manifest.optBoolean("oldConfigExisted", false)
                    )
                }

                val referenced = HashSet<String>()
                if (indexTarget.isFile) {
                    try {
                        val restoredIdx = JSONArray(read(indexTarget, 1024 * 1024))
                        for (i in 0 until restoredIdx.length()) {
                            val e = Entry(restoredIdx.getJSONObject(i))
                            referenced.add("${e.id}-${e.digest}.json")
                        }
                    } catch (_: Throwable) {
                    }
                }
                val created = manifest.optJSONArray("createdFiles")
                if (created != null) {
                    for (i in 0 until created.length()) {
                        val fn = created.optString(i, "").trim()
                        if (fn.isNotEmpty() && !referenced.contains(fn)) {
                            val f = File(subsDir, fn)
                            if (f.isFile) f.delete()
                        }
                    }
                }
                manifestFile.delete()
                deleteDirectoryRecursive(txDir)
            } catch (_: Throwable) {
            }
        }

        @Throws(Exception::class)
        private fun restoreOrDeleteTarget(
            parentDir: File,
            target: File,
            backupCopy: File,
            existedBefore: Boolean
        ) {
            if (existedBefore && backupCopy.isFile) {
                copyFileAtomicInDir(parentDir, backupCopy, target)
            } else if (!existedBefore) {
                if (target.isFile) target.delete()
            }
        }

        @Throws(IOException::class)
        private fun copyFileAtomicInDir(parentDir: File, src: File, target: File) {
            if (!parentDir.exists() && !parentDir.mkdirs()) {
                throw IOException("无法创建保存订阅的目录")
            }
            val pending = File.createTempFile("config-lib-", ".tmp", parentDir)
            try {
                copyFileWithSync(src, pending)
                if (!pending.renameTo(target)) {
                    val backup = File(parentDir, "${target.name}.bak")
                    if (!target.isFile ||
                        (backup.exists() && !backup.delete()) ||
                        !target.renameTo(backup)
                    ) {
                        throw IOException("无法保存订阅，原记录已保留")
                    }
                    if (!pending.renameTo(target)) {
                        backup.renameTo(target)
                        throw IOException("无法保存订阅，原记录已保留")
                    }
                    backup.delete()
                }
            } finally {
                pending.delete()
            }
        }

        @Throws(IOException::class)
        private fun copyFileWithSync(src: File, dst: File) {
            FileInputStream(src).use { input ->
                FileOutputStream(dst).use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (n > 0) out.write(buf, 0, n)
                    }
                    out.fd.sync()
                }
            }
        }

        @Throws(IOException::class)
        private fun readRawBytes(file: File, limit: Int): ByteArray {
            val len = file.length()
            if (len > limit) throw IOException("文件超过大小限制")
            val cap = max(256L, min(limit.toLong(), if (len > 0L) len else 4096L)).toInt()
            FileInputStream(file).use { input ->
                ByteArrayOutputStream(cap).use { out ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (out.size() + n > limit) throw IOException("文件超过大小限制")
                        if (n > 0) out.write(buf, 0, n)
                    }
                    return out.toByteArray()
                }
            }
        }

        private fun deleteDirectoryRecursive(dir: File?) {
            if (dir == null || !dir.exists()) return
            if (dir.isDirectory) {
                val children = dir.listFiles()
                if (children != null) {
                    for (c in children) deleteDirectoryRecursive(c)
                }
            }
            dir.delete()
        }

        @Throws(Exception::class)
        private fun writeBytesInDir(dir: File, target: File, data: ByteArray) {
            if (!dir.exists() && !dir.mkdirs()) throw IOException("无法创建目录")
            val pending = File.createTempFile("tx-", ".tmp", dir)
            try {
                FileOutputStream(pending).use { out ->
                    out.write(data)
                    out.fd.sync()
                }
                if (!pending.renameTo(target)) {
                    val backup = File(dir, "${target.name}.bak")
                    if (!target.isFile ||
                        (backup.exists() && !backup.delete()) ||
                        !target.renameTo(backup)
                    ) {
                        throw IOException("无法原子替换目标文件：${target.name}")
                    }
                    if (!pending.renameTo(target)) {
                        backup.renameTo(target)
                        throw IOException("无法原子替换目标文件：${target.name}")
                    }
                    backup.delete()
                }
            } finally {
                pending.delete()
            }
        }

        @Throws(Exception::class)
        private fun verifyContentFile(file: File, expectedDigest: String, limit: Int) {
            val fileLen = file.length()
            if (fileLen > limit) throw IOException("保存的订阅文件过大")
            val md = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileInputStream(file).use { input ->
                val buffer = ByteArray(16384)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > limit) throw IOException("保存的订阅文件过大")
                    if (n > 0) md.update(buffer, 0, n)
                }
            }
            if (digestHex(md.digest()) != expectedDigest) {
                throw IOException("保存的订阅内容回读校验失败，原文件已保留")
            }
        }

        @Throws(Exception::class)
        private fun read(file: File, limit: Int, expectedDigest: String? = null): String {
            val digest = if (expectedDigest == null) null else MessageDigest.getInstance("SHA-256")
            val fileLen = file.length()
            if (fileLen > limit) throw IOException("保存的订阅文件过大")
            val initialCap = max(256L, min(limit.toLong(), if (fileLen > 0L) fileLen else 4096L)).toInt()
            FileInputStream(file).use { input ->
                ByteArrayOutputStream(initialCap).use { out ->
                    val buffer = ByteArray(16384)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > limit) throw IOException("保存的订阅文件过大")
                        if (digest != null && n > 0) digest.update(buffer, 0, n)
                        if (n > 0) out.write(buffer, 0, n)
                    }
                    if (digest != null && digestHex(digest.digest()) != expectedDigest) {
                        throw IOException("保存的订阅内容损坏，原文件已保留")
                    }
                    return out.toString("UTF-8")
                }
            }
        }
    }
}
