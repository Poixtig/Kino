// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.emby.CheckedScript
import com.poixtig.kino.source.Warehouse
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.regex.Pattern
import java.util.zip.ZipInputStream

/**
 * Validates, extracts, and installs local source packages (ZIP archives, JSON configs, Python/JS
 * spiders, CatPaw bundles, and live playlists) into content-addressed immutable directories.
 */
internal class LocalSourcePackage {
    @JvmField val config: Cms.Config?
    @JvmField val origin: String
    @JvmField val liveChannels: Int

    private constructor(root: File, entry: File) {
        origin = Cms.fileUri(entry)
        val body = FileInputStream(entry).use { Cms.read(it, Cms.MAX_JSON) }
        if (isPlaylistFile(entry)) {
            val catalog = LiveCatalog.parse(body, origin, null)
            for (group in catalog.groups) {
                for (ch in group.channels) {
                    if (ch.logo.isNotEmpty()) verifyInsideRoot(root, ch.logo)
                    for (stream in ch.streams) verifyInsideRoot(root, stream.url)
                }
            }
            liveChannels = catalog.channelCount()
            config = null
            return
        }

        val parsed = Cms.parseConfig(body, origin)
        config = parsed
        liveChannels = 0
        verifyInsideRoot(root, parsed.spider)
        var verifiedPython = false
        for (site in parsed.sites) {
            verifyInsideRoot(root, site.api)
            verifyInsideRoot(root, site.jar)
            val extText = site.ext as? String
            if (extText != null) verifyInsideRoot(root, extText)
            if (!verifiedPython &&
                site.api.startsWith("file:") &&
                site.api.lowercase(Locale.ROOT).endsWith(".py")
            ) {
                loadPythonSnapshot(root, File(URI(site.api)))
                verifiedPython = true
            }
            val isDrpy =
                site.api.equals("csp_Drpy", ignoreCase = true) ||
                    site.api.equals("csp_LocalRule.js", ignoreCase = true)
            if (isDrpy &&
                extText != null &&
                !Cms.looksLikeDrpyRule(extText) &&
                !extText.trim().startsWith("{")
            ) {
                verifyInsideRoot(root, Cms.resolve(origin, extText))
            }
            if (isDrpy && site.ext is JSONObject) {
                val ruleRef = (site.ext as JSONObject).opt("rule") as? String
                if (ruleRef != null &&
                    !Cms.looksLikeDrpyRule(ruleRef) &&
                    !ruleRef.trim().startsWith("{")
                ) {
                    verifyInsideRoot(root, Cms.resolve(origin, ruleRef))
                }
            }
        }
    }

    private constructor(config: Cms.Config?, origin: String, liveChannels: Int) {
        this.config = config
        this.origin = origin
        this.liveChannels = liveChannels
    }

    fun interface ImportGuard {
        @Throws(IOException::class)
        fun check()
    }

    class PythonPackage @Throws(IOException::class) constructor(
        @JvmField val entry: String,
        files: Map<String, ByteArray>,
    ) {
        @JvmField val source: String
        @JvmField val files: Map<String, ByteArray> = Collections.unmodifiableMap(files)
        @JvmField val modules: Map<String, String>

        init {
            val entryBytes = files[entry] ?: throw IOException("Python 本地包缺少入口")
            source = decodeStrictUtf8(entryBytes)
            val baseDir = entry.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
            val pyModules = LinkedHashMap<String, String>()
            for ((path, payload) in files) {
                if (!path.startsWith(baseDir)) continue
                val rel = path.substring(baseDir.length)
                if (PY_RELATIVE_PATH.matcher(rel).matches()) {
                    pyModules[rel] = decodeStrictUtf8(payload)
                }
            }
            modules = Collections.unmodifiableMap(pyModules)
        }
    }

    companion object {
        private val FORBIDDEN_ENTRY_CHARS =
            Pattern.compile("[\\\\:'\"\\x00-\\x1f\\x7f\\u2028\\u2029]")
        private val MD5_SEPARATOR = Pattern.compile(";md5;")
        private val UNSAFE_FILENAME_CHARS = Pattern.compile("[^\\p{L}\\p{N}._-]")
        private val PY_RELATIVE_PATH = Pattern.compile("(?:[A-Za-z_]\\w*/)*[A-Za-z_]\\w*\\.py")
        private val SHA256_HEX = Pattern.compile("[a-f0-9]{64}")
        private val SCRIPT_EXT_PAT = Pattern.compile(".*\\.(js|mjs|py)")
        private val PLAYLIST_EXT_PAT = Pattern.compile(".*\\.(txt|m3u|m3u8)")
        private val EXT_SUFFIX_PAT = Pattern.compile("\\.[^.]+$")
        private val PYTHON_SPIDER_CLASS = Pattern.compile("(?m)^class[ \t]+Spider[ \t]*[(:]")

        private val PREFERRED_CONFIGS =
            listOf("config.json", "tv.json", "api.json", "index.json", "main.json")
        private val PREFERRED_SCRIPT_STEMS = listOf("main", "index", "spider")
        private val CATPAW_CONFIG_FILES = arrayOf("index.config.js", "index.config.cjs")

        const val MAX_DOCUMENT_BYTES: Int = 28 * 1024 * 1024
        private const val MAX_ARCHIVE_UNPACKED_BYTES = 48L * 1024 * 1024
        private const val MAX_ARCHIVE_ENTRIES = 2048
        private const val MAX_PY_FILE_BYTES = 2 * 1024 * 1024
        private const val MAX_PY_TOTAL_BYTES = 6 * 1024 * 1024
        private const val MAX_PY_FILES = 256
        private const val MAX_CATPAW_BUNDLE_BYTES = 16 * 1024 * 1024
        private const val MAX_CATPAW_CFG_BYTES = 2 * 1024 * 1024

        private val NOOP_GUARD = ImportGuard {}
        private val FILE_LOCK = Any()
        private val ARCHIVE_LOCK = Any()

        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean,
        ): LocalSourcePackage =
            fromDocument(null, filesDir, displayName, bytes, origin, preferLive, NOOP_GUARD)

        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean,
            guard: ImportGuard,
        ): LocalSourcePackage =
            fromDocument(null, filesDir, displayName, bytes, origin, preferLive, guard)

        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            context: Context?,
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean,
            guard: ImportGuard,
        ): LocalSourcePackage {
            if (bytes == null || bytes.isEmpty() || bytes.size > MAX_DOCUMENT_BYTES) {
                throw IOException("文件为空或超过 28 MB")
            }
            var baseName = File((displayName ?: "").replace('\\', '/')).name
            val lower = baseName.lowercase(Locale.ROOT)
            val hasZipMagic =
                bytes.size >= 4 &&
                    bytes[0] == 'P'.code.toByte() &&
                    bytes[1] == 'K'.code.toByte() &&
                    bytes[2] == 3.toByte() &&
                    bytes[3] == 4.toByte()
            if (lower.endsWith(".zip") || (hasZipMagic && !lower.endsWith(".jar"))) {
                return openArchive(context, filesDir, bytes, origin, guard)
            }

            val text = Cms.document(bytes)
            if (context != null && CheckedScript.isBundle(text)) {
                guard.check()
                val installedJson = com.poixtig.kino.catpaw.CatPawHost(context).install(text, null)
                return LocalSourcePackage(Cms.parseConfig(installedJson, origin), origin, 0)
            }

            if (preferLive || isPlaylistFile(File(baseName))) {
                try {
                    return persistPlaylist(filesDir, text, guard)
                } catch (err: Exception) {
                    if (preferLive) throw err
                }
            }

            val isPy = Cms.looksLikePySpider(text, baseName)
            if (isPy || Cms.looksLikeJsSpider(text, baseName)) {
                val ext = if (isPy) ".py" else ".js"
                if (!isScriptFile(File(baseName))) baseName += ext
                var sanitized = UNSAFE_FILENAME_CHARS.matcher(baseName).replaceAll("_")
                if (sanitized.toByteArray(StandardCharsets.UTF_8).size > 210) {
                    sanitized = "spider$ext"
                }
                val encoded = text.toByteArray(StandardCharsets.UTF_8)
                val targetDir = File(File(filesDir, "local_spiders"), sha256Hex(encoded))
                val entryFile = File(targetDir, sanitized)
                val scriptOrigin = Cms.fileUri(entryFile)
                val parsed = Cms.parseConfig(text, scriptOrigin)
                atomicInstall(entryFile, encoded, guard)
                return LocalSourcePackage(parsed, scriptOrigin, 0)
            }

            return try {
                LocalSourcePackage(Cms.parseConfig(text, origin), origin, 0)
            } catch (configError: Exception) {
                try {
                    persistPlaylist(filesDir, text, guard)
                } catch (_: Exception) {
                    throw configError
                }
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun pythonPackage(filesDir: File, address: String?): PythonPackage? {
            if (address == null || !address.startsWith("file:")) return null
            val packageStore = File(filesDir, "source-packages").canonicalFile
            val requested = File(URI(address)).absoluteFile
            val resolved = requested.canonicalFile
            val storePrefix = packageStore.path + File.separator
            if (!resolved.path.startsWith(storePrefix)) {
                if (requested.path.startsWith(storePrefix)) throw IOException("Python 本地包路径越界")
                return null
            }
            val relPath = resolved.path.substring(storePrefix.length)
            val slashIdx = relPath.indexOf(File.separatorChar)
            if (slashIdx < 0 || !SHA256_HEX.matcher(relPath.substring(0, slashIdx)).matches()) {
                throw IOException("Python 本地包标识无效")
            }
            val packageRoot = File(packageStore, relPath.substring(0, slashIdx)).canonicalFile
            if (packageRoot.parentFile != packageStore) throw IOException("Python 本地包路径越界")
            return loadPythonSnapshot(packageRoot, resolved)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun open(filesDir: File, bytes: ByteArray): LocalSourcePackage =
            openArchive(null, filesDir, bytes, "", NOOP_GUARD)

        @Throws(Exception::class)
        private fun persistPlaylist(
            filesDir: File,
            text: String,
            guard: ImportGuard,
        ): LocalSourcePackage {
            val channelCount = LiveCatalog.parse(text, "", null).channelCount()
            if (channelCount <= 0) throw IOException("播放列表为空")
            val payload = text.toByteArray(StandardCharsets.UTF_8)
            val target = File(filesDir, "custom_live_${sha256Hex(payload)}.txt")
            atomicInstall(target, payload, guard)
            return LocalSourcePackage(null, Cms.fileUri(target), channelCount)
        }

        @Throws(IOException::class)
        private fun atomicInstall(target: File, bytes: ByteArray, guard: ImportGuard) {
            synchronized(FILE_LOCK) {
                guard.check()
                if (target.isFile) return
                val parent = target.parentFile ?: throw IOException("无法创建导入目录")
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("无法创建导入目录")
                val tmp = File.createTempFile("import-", ".tmp", parent)
                try {
                    FileOutputStream(tmp).use { it.write(bytes) }
                    guard.check()
                    if (!tmp.renameTo(target)) throw IOException("无法保存导入文件")
                } finally {
                    tmp.delete()
                }
            }
        }

        @Throws(Exception::class)
        private fun sha256Hex(bytes: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            val out = StringBuilder(digest.size * 2)
            for (b in digest) {
                out.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
            }
            return out.toString()
        }

        @Throws(IOException::class)
        private fun loadPythonSnapshot(packageRoot: File, entryFile: File): PythonPackage {
            val root = packageRoot.canonicalFile
            val entry = entryFile.canonicalFile
            if (!entry.isFile || !entry.path.startsWith(root.path + File.separator)) {
                throw IOException("Python 本地包缺少入口或入口越界")
            }
            val collected = LinkedHashMap<String, ByteArray>()
            walkPythonTree(root, root, collected, IntArray(2))
            val relEntry = root.toURI().relativize(entry.toURI()).path
            if (!collected.containsKey(relEntry)) throw IOException("Python 本地包缺少入口")
            return PythonPackage(relEntry, collected)
        }

        @Throws(IOException::class)
        private fun walkPythonTree(
            root: File,
            currentDir: File,
            collected: MutableMap<String, ByteArray>,
            counters: IntArray,
        ) {
            val children = currentDir.listFiles() ?: throw IOException("无法读取 Python 本地包目录")
            children.sortWith(compareBy { it.name })
            val rootPrefix = root.path + File.separator
            for (child in children) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Python 本地包读取已取消")
                }
                if (++counters[0] > MAX_ARCHIVE_ENTRIES) {
                    throw IOException("Python 本地包目录数量超过限制")
                }
                val canonical = child.canonicalFile
                if (canonical != child.absoluteFile || !canonical.path.startsWith(rootPrefix)) {
                    throw IOException("Python 本地包不允许链接或包外文件")
                }
                var rel = root.toURI().relativize(canonical.toURI()).path
                if (rel.endsWith("/")) rel = rel.dropLast(1)
                if (rel.isEmpty() || rel.length > 512 || FORBIDDEN_ENTRY_CHARS.matcher(rel).find()) {
                    throw IOException("Python 本地包文件名无效")
                }
                for (part in rel.split('/')) {
                    if (part.isEmpty() || part == "." || part == "..") {
                        throw IOException("Python 本地包路径无效")
                    }
                }
                if (canonical.isDirectory) {
                    walkPythonTree(root, canonical, collected, counters)
                    continue
                }
                if (!canonical.isFile || collected.size >= MAX_PY_FILES) {
                    throw IOException("Python 本地包最多支持 256 个文件")
                }
                FileInputStream(canonical).use { input ->
                    val sink = ByteArrayOutputStream()
                    val buf = ByteArray(8192)
                    while (true) {
                        val n = input.read(buf)
                        if (n == -1) break
                        if (Thread.currentThread().isInterrupted) {
                            throw InterruptedIOException("Python 本地包读取已取消")
                        }
                        counters[1] += n
                        if (sink.size() + n > MAX_PY_FILE_BYTES || counters[1] > MAX_PY_TOTAL_BYTES) {
                            throw IOException("Python 本地包单文件限 2 MiB、总计限 6 MiB")
                        }
                        sink.write(buf, 0, n)
                    }
                    collected[rel] = sink.toByteArray()
                }
            }
        }

        @Throws(IOException::class)
        private fun decodeStrictUtf8(bytes: ByteArray): String =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()

        @Throws(Exception::class)
        private fun verifyInsideRoot(root: File, address: String?) {
            if (address == null || !address.startsWith("file:")) return
            val target = File(URI(MD5_SEPARATOR.split(address, 2)[0])).canonicalFile
            if (!target.path.startsWith(root.canonicalPath + File.separator) || !target.isFile) {
                throw IOException("本地包缺少资源或引用了包外文件")
            }
        }

        private fun configPriority(file: File): Int {
            val idx = PREFERRED_CONFIGS.indexOf(file.name.lowercase(Locale.ROOT))
            return if (idx < 0) PREFERRED_CONFIGS.size else idx
        }

        private fun scriptPriority(file: File): Int {
            val stem = EXT_SUFFIX_PAT.matcher(file.name.lowercase(Locale.ROOT)).replaceFirst("")
            val idx = PREFERRED_SCRIPT_STEMS.indexOf(stem)
            return if (idx < 0) PREFERRED_SCRIPT_STEMS.size else idx
        }

        private fun isScriptFile(file: File): Boolean =
            SCRIPT_EXT_PAT.matcher(file.name.lowercase(Locale.ROOT)).matches()

        private fun isPlaylistFile(file: File): Boolean =
            PLAYLIST_EXT_PAT.matcher(file.name.lowercase(Locale.ROOT)).matches()

        @Throws(IOException::class)
        private fun selectArchiveEntry(files: List<File>): File {
            val jsonFiles = ArrayList<File>()
            val configFiles = ArrayList<File>()
            val scriptFiles = ArrayList<File>()
            val playlistFiles = ArrayList<File>()

            for (file in files) {
                if (file.name.lowercase(Locale.ROOT).endsWith(".json")) {
                    jsonFiles.add(file)
                    if (isValidConfigJson(file)) configFiles.add(file)
                }
                if (isScriptFile(file)) scriptFiles.add(file)
                if (isPlaylistFile(file)) playlistFiles.add(file)
            }

            configFiles.sortWith(compareBy { configPriority(it) })
            scriptFiles.sortWith(compareBy { scriptPriority(it) })

            if (configFiles.isNotEmpty()) {
                if (configFiles.size > 1 &&
                    configPriority(configFiles[0]) == configPriority(configFiles[1])
                ) {
                    throw IOException("本地包含多个同名 JSON 入口")
                }
                return configFiles[0]
            }

            if (scriptFiles.isNotEmpty()) {
                if (scriptFiles.size > 1 &&
                    scriptPriority(scriptFiles[0]) == scriptPriority(scriptFiles[1])
                ) {
                    var spiderFile: File? = null
                    for (candidate in scriptFiles) {
                        if (!candidate.name.lowercase(Locale.ROOT).endsWith(".py")) continue
                        val code = FileInputStream(candidate).use { Cms.read(it, Cms.MAX_JSON) }
                        if (!PYTHON_SPIDER_CLASS.matcher(code).find()) continue
                        if (spiderFile != null) {
                            throw IOException("本地包含多个 Python Spider，请用 config.json 指定片源")
                        }
                        spiderFile = candidate
                    }
                    if (spiderFile != null &&
                        scriptPriority(scriptFiles[0]) == PREFERRED_SCRIPT_STEMS.size
                    ) {
                        return spiderFile
                    }
                    throw IOException("本地包需要唯一的脚本入口，例如 main.py 或 index.js")
                }
                return scriptFiles[0]
            }

            if (jsonFiles.size == 1) return jsonFiles[0]
            if (jsonFiles.isNotEmpty()) throw IOException("本地包需要唯一的 JSON 入口，例如 config.json")
            if (playlistFiles.size == 1) return playlistFiles[0]
            throw IOException("本地包需要明确的 JSON、JS、PY 或单播放列表入口")
        }

        @Throws(IOException::class)
        private fun isValidConfigJson(file: File): Boolean {
            return try {
                val parsed =
                    FileInputStream(file).use { input ->
                        JSONTokener(Cms.withoutComments(Cms.read(input, Cms.MAX_JSON))).nextValue()
                    }
                when (parsed) {
                    is JSONArray -> Cms.isSiteArray(parsed)
                    is JSONObject ->
                        parsed.optJSONArray("sites") != null ||
                            parsed.optString("api").isNotEmpty() ||
                            Warehouse.isCatalog(parsed)
                    else -> false
                }
            } catch (_: JSONException) {
                false
            }
        }

        @Throws(Exception::class)
        private fun openArchive(
            context: Context?,
            filesDir: File,
            bytes: ByteArray,
            origin: String?,
            guard: ImportGuard,
        ): LocalSourcePackage {
            synchronized(ARCHIVE_LOCK) {
                if (bytes.size > MAX_DOCUMENT_BYTES) throw IOException("本地包超过 28 MB")
                val store = File(filesDir, "source-packages")
                if (!store.isDirectory && !store.mkdirs()) throw IOException("无法创建本地包目录")
                val installedDir = File(store, sha256Hex(bytes))
                val stagingDir = File(store, "import-${UUID.randomUUID()}")
                if (!stagingDir.mkdir()) throw IOException("无法准备本地包")

                val extracted = ArrayList<File>()
                try {
                    val stageCanon = stagingDir.canonicalFile
                    val stagePrefix = stageCanon.path + File.separator
                    var unpackedBytes = 0L
                    var entryCount = 0

                    ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val zipEntry = zis.nextEntry ?: break
                            guard.check()
                            val normalized = zipEntry.name.replace('\\', '/')
                            val parts = normalized.split('/')
                            if (++entryCount > MAX_ARCHIVE_ENTRIES ||
                                normalized.startsWith("/") ||
                                normalized.contains(":") ||
                                parts.contains("..")
                            ) {
                                throw IOException("本地包目录或文件数量无效")
                            }
                            val dest = File(stagingDir, normalized).canonicalFile
                            if (zipEntry.isDirectory && dest == stageCanon) continue
                            if (!dest.path.startsWith(stagePrefix)) {
                                throw IOException("本地包路径无效")
                            }
                            if (zipEntry.isDirectory) continue
                            val parent = dest.parentFile
                            if (parent == null ||
                                (!parent.isDirectory && !parent.mkdirs()) ||
                                !dest.createNewFile()
                            ) {
                                throw IOException("本地包文件重复或路径无效")
                            }
                            FileOutputStream(dest).use { out ->
                                while (true) {
                                    val n = zis.read(buf)
                                    if (n == -1) break
                                    unpackedBytes += n
                                    if (unpackedBytes > MAX_ARCHIVE_UNPACKED_BYTES) {
                                        throw IOException("本地包解压超过 48 MB")
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                            if (!parts.contains("__MACOSX") && !dest.name.startsWith("._")) {
                                extracted.add(dest)
                            }
                        }
                    }

                    val entry = selectArchiveEntry(extracted)
                    val entryLower = entry.name.lowercase(Locale.ROOT)
                    if (context != null &&
                        (entryLower.endsWith(".js") ||
                            entryLower.endsWith(".cjs") ||
                            entryLower.endsWith(".mjs"))
                    ) {
                        val maybeBundle = readCappedUtf8(entry, MAX_CATPAW_BUNDLE_BYTES)
                        if (CheckedScript.isBundle(maybeBundle)) {
                            guard.check()
                            val cfgText = findSiblingCatPawConfig(entry.parentFile)
                            val installedJson =
                                com.poixtig.kino.catpaw.CatPawHost(context).install(maybeBundle, cfgText)
                            val effectiveOrigin = origin ?: ""
                            return LocalSourcePackage(
                                Cms.parseConfig(installedJson, effectiveOrigin),
                                effectiveOrigin,
                                0,
                            )
                        }
                    }

                    val relPath = entry.path.substring(stagePrefix.length)
                    LocalSourcePackage(stagingDir, entry)
                    guard.check()
                    if (!installedDir.isDirectory && !stagingDir.renameTo(installedDir)) {
                        throw IOException("无法保存本地包")
                    }
                    return LocalSourcePackage(installedDir, File(installedDir, relPath))
                } finally {
                    deleteRecursively(stagingDir)
                }
            }
        }

        @Throws(IOException::class)
        private fun readCappedUtf8(file: File?, limitBytes: Int): String {
            if (file == null || !file.isFile || file.length() > limitBytes) return ""
            return FileInputStream(file).use { Cms.read(it, limitBytes) }
        }

        private fun findSiblingCatPawConfig(dir: File?): String? {
            if (dir == null || !dir.isDirectory) return null
            for (name in CATPAW_CONFIG_FILES) {
                val candidate = File(dir, name)
                if (candidate.isFile &&
                    candidate.length() in 1L..MAX_CATPAW_CFG_BYTES.toLong()
                ) {
                    try {
                        return readCappedUtf8(candidate, MAX_CATPAW_CFG_BYTES)
                    } catch (_: IOException) {
                    }
                }
            }
            return null
        }

        private fun deleteRecursively(target: File) {
            target.listFiles()?.forEach { deleteRecursively(it) }
            target.delete()
        }
    }
}
