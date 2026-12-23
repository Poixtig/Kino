// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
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

/** Copies an imported package into its own immutable directory after validating its entry point. */
internal class LocalSourcePackage {
    @JvmField
    val config: Cms.Config?
    @JvmField
    val origin: String
    @JvmField
    val liveChannels: Int

    private constructor(root: File, entry: File) {
        origin = Cms.fileUri(entry)
        val text = FileInputStream(entry).use { Cms.read(it, Cms.MAX_JSON) }
        if (playlist(entry)) {
            val live = LiveCatalog.parse(text, origin, null)
            for (group in live.groups) {
                for (channel in group.channels) {
                    if (channel.logo.isNotEmpty()) checkLocal(root, channel.logo)
                    for (stream in channel.streams) checkLocal(root, stream.url)
                }
            }
            liveChannels = live.channelCount()
            config = null
            return
        }
        val parsedConfig = Cms.parseConfig(text, origin)
        config = parsedConfig
        liveChannels = 0
        checkLocal(root, parsedConfig.spider)
        var pythonChecked = false
        for (site in parsedConfig.sites) {
            checkLocal(root, site.api)
            checkLocal(root, site.jar)
            val extStr = site.ext as? String
            if (extStr != null) checkLocal(root, extStr)
            if (!pythonChecked
                && site.api.startsWith("file:")
                && site.api.lowercase(Locale.ROOT).endsWith(".py")
            ) {
                readPythonPackage(root, File(URI(site.api)))
                pythonChecked = true
            }
            val isDrpy = "csp_Drpy".equals(site.api, ignoreCase = true)
                || "csp_LocalRule.js".equals(site.api, ignoreCase = true)
            if (isDrpy
                && extStr != null
                && !Cms.looksLikeDrpyRule(extStr)
                && !extStr.trim().startsWith("{")
            ) {
                checkLocal(root, Cms.resolve(origin, extStr))
            }
            if (isDrpy && site.ext is JSONObject) {
                val rule = (site.ext as JSONObject).opt("rule") as? String
                if (rule != null
                    && !Cms.looksLikeDrpyRule(rule)
                    && !rule.trim().startsWith("{")
                ) {
                    checkLocal(root, Cms.resolve(origin, rule))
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

    /** An immutable snapshot of this imported package, never the application files directory. */
    class PythonPackage @Throws(IOException::class) constructor(
        @JvmField val entry: String,
        files: Map<String, ByteArray>
    ) {
        @JvmField
        val source: String
        @JvmField
        val files: Map<String, ByteArray> = Collections.unmodifiableMap(files)
        @JvmField
        val modules: Map<String, String>

        init {
            val entryBytes = files[entry] ?: throw IOException("Python 本地包缺少入口")
            source = pythonText(entryBytes)
            val directory = if (entry.contains("/")) {
                entry.substring(0, entry.lastIndexOf('/') + 1)
            } else {
                ""
            }
            val imported = LinkedHashMap<String, String>()
            for ((key, value) in files) {
                if (!key.startsWith(directory)) continue
                val relative = key.substring(directory.length)
                if (RX_PY_REL_PATH.matcher(relative).matches()) {
                    imported[relative] = pythonText(value)
                }
            }
            modules = Collections.unmodifiableMap(imported)
        }
    }

    companion object {
        private val RX_INVALID_PACKAGE_ENTRY: Pattern =
            Pattern.compile("[\\\\:'\"\\x00-\\x1f\\x7f\\u2028\\u2029]")
        private val RX_MD5_DELIM: Pattern = Pattern.compile(";md5;")
        private val RX_SAFE_FILENAME: Pattern = Pattern.compile("[^\\p{L}\\p{N}._-]")
        private val RX_PY_REL_PATH: Pattern = Pattern.compile("(?:[A-Za-z_]\\w*/)*[A-Za-z_]\\w*\\.py")
        private val RX_HEX_64: Pattern = Pattern.compile("[a-f0-9]{64}")
        private val RX_SCRIPT_EXT: Pattern = Pattern.compile(".*\\.(js|mjs|py)")
        private val RX_LIVE_EXT: Pattern = Pattern.compile(".*\\.(txt|m3u|m3u8)")
        private val RX_TRAILING_EXT: Pattern = Pattern.compile("\\.[^.]+$")
        private val PYTHON_SPIDER: Pattern = Pattern.compile("(?m)^class[ \t]+Spider[ \t]*[(:]")

        private val CONFIG_ENTRY_NAMES =
            listOf("config.json", "tv.json", "api.json", "index.json", "main.json")
        private val SCRIPT_ENTRY_STEMS = listOf("main", "index", "spider")
        private val CATPAW_CONFIG_CANDIDATES = arrayOf("index.config.js", "index.config.cjs")

        const val MAX_DOCUMENT_BYTES: Int = 28 * 1024 * 1024

        private val ALWAYS = ImportGuard {}
        private val FILE_INSTALL_LOCK = Any()
        private val PACKAGE_OPEN_LOCK = Any()

        /** Parses a local picker document or a file explicitly selected on the paired phone. */
        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean
        ): LocalSourcePackage = fromDocument(null, filesDir, displayName, bytes, origin, preferLive, ALWAYS)

        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean,
            guard: ImportGuard
        ): LocalSourcePackage = fromDocument(null, filesDir, displayName, bytes, origin, preferLive, guard)

        @JvmStatic
        @Throws(Exception::class)
        fun fromDocument(
            context: Context?,
            filesDir: File,
            displayName: String?,
            bytes: ByteArray?,
            origin: String,
            preferLive: Boolean,
            guard: ImportGuard
        ): LocalSourcePackage {
            if (bytes == null || bytes.isEmpty() || bytes.size > MAX_DOCUMENT_BYTES) {
                throw IOException("文件为空或超过 28 MB")
            }
            val rawName = (displayName ?: "").replace('\\', '/')
            var name = File(rawName).name
            val lower = name.lowercase(Locale.ROOT)
            val isZip = bytes.size >= 4
                && bytes[0] == 'P'.code.toByte()
                && bytes[1] == 'K'.code.toByte()
                && bytes[2] == 3.toByte()
                && bytes[3] == 4.toByte()
            if (lower.endsWith(".zip") || (isZip && !lower.endsWith(".jar"))) {
                return open(context, filesDir, bytes, origin, guard)
            }
            val text = Cms.document(bytes)
            if (context != null && com.poixtig.kino.emby.CheckedScript.isBundle(text)) {
                guard.check()
                val installedJson = com.poixtig.kino.catpaw.CatPawHost(context).install(text, null)
                return LocalSourcePackage(Cms.parseConfig(installedJson, origin), origin, 0)
            }
            if (preferLive || playlist(File(name))) {
                try {
                    return savePlaylist(filesDir, text, guard)
                } catch (error: Exception) {
                    if (preferLive) throw error
                }
            }
            val python = Cms.looksLikePySpider(text, name)
            if (python || Cms.looksLikeJsSpider(text, name)) {
                val suffix = if (python) ".py" else ".js"
                if (!script(File(name))) name += suffix
                var safe = RX_SAFE_FILENAME.matcher(name).replaceAll("_")
                if (safe.toByteArray(StandardCharsets.UTF_8).size > 210) safe = "spider$suffix"
                val source = text.toByteArray(StandardCharsets.UTF_8)
                val dir = File(File(filesDir, "local_spiders"), digest(source))
                val entry = File(dir, safe)
                val scriptOrigin = Cms.fileUri(entry)
                val parsed = Cms.parseConfig(text, scriptOrigin)
                installFile(entry, source, guard)
                return LocalSourcePackage(parsed, scriptOrigin, 0)
            }
            return try {
                LocalSourcePackage(Cms.parseConfig(text, origin), origin, 0)
            } catch (parseError: Exception) {
                try {
                    savePlaylist(filesDir, text, guard)
                } catch (_: Exception) {
                    throw parseError
                }
            }
        }

        @Throws(Exception::class)
        private fun savePlaylist(filesDir: File, text: String, guard: ImportGuard): LocalSourcePackage {
            val channels = LiveCatalog.parse(text, "", null).channelCount()
            if (channels <= 0) throw IOException("播放列表为空")
            val data = text.toByteArray(StandardCharsets.UTF_8)
            val entry = File(filesDir, "custom_live_${digest(data)}.txt")
            installFile(entry, data, guard)
            return LocalSourcePackage(null, Cms.fileUri(entry), channels)
        }

        @Throws(IOException::class)
        private fun installFile(file: File, bytes: ByteArray, guard: ImportGuard) {
            synchronized(FILE_INSTALL_LOCK) {
                guard.check()
                if (file.isFile) return
                val parent = file.parentFile ?: throw IOException("无法创建导入目录")
                if (!parent.isDirectory && !parent.mkdirs()) throw IOException("无法创建导入目录")
                val stage = File.createTempFile("import-", ".tmp", parent)
                try {
                    FileOutputStream(stage).use { it.write(bytes) }
                    guard.check()
                    if (!stage.renameTo(file)) throw IOException("无法保存导入文件")
                } finally {
                    stage.delete()
                }
            }
        }

        @Throws(Exception::class)
        private fun digest(bytes: ByteArray): String {
            val sb = StringBuilder(64)
            for (b in MessageDigest.getInstance("SHA-256").digest(bytes)) {
                sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
            }
            return sb.toString()
        }

        /** Return null for standalone/remote sources; only an installed SHA-256 package grants data. */
        @JvmStatic
        @Throws(Exception::class)
        fun pythonPackage(filesDir: File, address: String?): PythonPackage? {
            if (address == null || !address.startsWith("file:")) return null
            val store = File(filesDir, "source-packages").canonicalFile
            val requested = File(URI(address)).absoluteFile
            val entry = requested.canonicalFile
            val prefix = store.path + File.separator
            if (!entry.path.startsWith(prefix)) {
                if (requested.path.startsWith(prefix)) throw IOException("Python 本地包路径越界")
                return null
            }
            val relative = entry.path.substring(prefix.length)
            val separator = relative.indexOf(File.separatorChar)
            if (separator < 0 || !RX_HEX_64.matcher(relative.substring(0, separator)).matches()) {
                throw IOException("Python 本地包标识无效")
            }
            val root = File(store, relative.substring(0, separator)).canonicalFile
            if (root.parentFile != store) throw IOException("Python 本地包路径越界")
            return readPythonPackage(root, entry)
        }

        @Throws(IOException::class)
        private fun readPythonPackage(packageRoot: File, source: File): PythonPackage {
            val root = packageRoot.canonicalFile
            val entry = source.canonicalFile
            if (!entry.isFile || !entry.path.startsWith(root.path + File.separator)) {
                throw IOException("Python 本地包缺少入口或入口越界")
            }
            val files = LinkedHashMap<String, ByteArray>()
            collectPythonFiles(root, root, files, IntArray(2))
            val relative = root.toURI().relativize(entry.toURI()).path
            if (!files.containsKey(relative)) throw IOException("Python 本地包缺少入口")
            return PythonPackage(relative, files)
        }

        @Throws(IOException::class)
        private fun collectPythonFiles(
            root: File,
            directory: File,
            files: MutableMap<String, ByteArray>,
            counts: IntArray
        ) {
            val children = directory.listFiles() ?: throw IOException("无法读取 Python 本地包目录")
            children.sortWith(compareBy { it.name })
            val rootPrefix = root.path + File.separator
            for (child in children) {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedIOException("Python 本地包读取已取消")
                }
                if (++counts[0] > 2048) throw IOException("Python 本地包目录数量超过限制")
                val canonical = child.canonicalFile
                if (canonical != child.absoluteFile || !canonical.path.startsWith(rootPrefix)) {
                    throw IOException("Python 本地包不允许链接或包外文件")
                }
                var relative = root.toURI().relativize(canonical.toURI()).path
                if (relative.endsWith("/")) relative = relative.substring(0, relative.length - 1)
                if (relative.isEmpty()
                    || relative.length > 512
                    || RX_INVALID_PACKAGE_ENTRY.matcher(relative).find()
                ) {
                    throw IOException("Python 本地包文件名无效")
                }
                for (component in relative.split('/')) {
                    if (component.isEmpty() || component == "." || component == "..") {
                        throw IOException("Python 本地包路径无效")
                    }
                }
                if (canonical.isDirectory) {
                    collectPythonFiles(root, canonical, files, counts)
                    continue
                }
                if (!canonical.isFile || files.size >= 256) {
                    throw IOException("Python 本地包最多支持 256 个文件")
                }
                FileInputStream(canonical).use { input ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = input.read(buffer)
                        if (n == -1) break
                        if (Thread.currentThread().isInterrupted) {
                            throw InterruptedIOException("Python 本地包读取已取消")
                        }
                        counts[1] += n
                        if (out.size() + n > 2 * 1024 * 1024 || counts[1] > 6 * 1024 * 1024) {
                            throw IOException("Python 本地包单文件限 2 MiB、总计限 6 MiB")
                        }
                        out.write(buffer, 0, n)
                    }
                    files[relative] = out.toByteArray()
                }
            }
        }

        @Throws(IOException::class)
        private fun pythonText(bytes: ByteArray): String =
            StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()

        @Throws(Exception::class)
        private fun checkLocal(root: File, address: String?) {
            if (address == null || !address.startsWith("file:")) return
            val resource = File(URI(RX_MD5_DELIM.split(address, 2)[0])).canonicalFile
            if (!resource.path.startsWith(root.canonicalPath + File.separator) || !resource.isFile) {
                throw IOException("本地包缺少资源或引用了包外文件")
            }
        }

        private fun rank(entry: File): Int {
            val index = CONFIG_ENTRY_NAMES.indexOf(entry.name.lowercase(Locale.ROOT))
            return if (index < 0) CONFIG_ENTRY_NAMES.size else index
        }

        private fun script(file: File): Boolean =
            RX_SCRIPT_EXT.matcher(file.name.lowercase(Locale.ROOT)).matches()

        private fun playlist(file: File): Boolean =
            RX_LIVE_EXT.matcher(file.name.lowercase(Locale.ROOT)).matches()

        private fun scriptRank(file: File): Int {
            val stem = RX_TRAILING_EXT.matcher(file.name.lowercase(Locale.ROOT)).replaceFirst("")
            val r = SCRIPT_ENTRY_STEMS.indexOf(stem)
            return if (r < 0) SCRIPT_ENTRY_STEMS.size else r
        }

        @Throws(IOException::class)
        private fun chooseEntry(files: List<File>): File {
            val json = ArrayList<File>()
            val configs = ArrayList<File>()
            val scripts = ArrayList<File>()
            val playlists = ArrayList<File>()
            for (file in files) {
                if (file.name.lowercase(Locale.ROOT).endsWith(".json")) {
                    json.add(file)
                    if (configuration(file)) configs.add(file)
                }
                if (script(file)) scripts.add(file)
                if (playlist(file)) playlists.add(file)
            }
            configs.sortWith(compareBy { rank(it) })
            scripts.sortWith(compareBy { scriptRank(it) })
            // An explicitly named JSON config takes precedence over script helpers.
            if (configs.isNotEmpty()) {
                if (configs.size > 1 && rank(configs[0]) == rank(configs[1])) {
                    throw IOException("本地包含多个同名 JSON 入口")
                }
                return configs[0]
            }
            // A named script may include JSON data beside it without making that data
            // the subscription entry. Ambiguous script entries are never guessed.
            if (scripts.isNotEmpty()) {
                if (scripts.size > 1 && scriptRank(scripts[0]) == scriptRank(scripts[1])) {
                    var spider: File? = null
                    for (candidate in scripts) {
                        if (!candidate.name.lowercase(Locale.ROOT).endsWith(".py")) continue
                        val source = FileInputStream(candidate).use { Cms.read(it, Cms.MAX_JSON) }
                        if (!PYTHON_SPIDER.matcher(source).find()) continue
                        if (spider != null) {
                            throw IOException("本地包含多个 Python Spider，请用 config.json 指定片源")
                        }
                        spider = candidate
                    }
                    if (spider != null && scriptRank(scripts[0]) == SCRIPT_ENTRY_STEMS.size) {
                        return spider
                    }
                    throw IOException("本地包需要唯一的脚本入口，例如 main.py 或 index.js")
                }
                return scripts[0]
            }
            if (json.size == 1) return json[0]
            if (json.isNotEmpty()) throw IOException("本地包需要唯一的 JSON 入口，例如 config.json")
            if (playlists.size == 1) return playlists[0]
            throw IOException("本地包需要明确的 JSON、JS、PY 或单播放列表入口")
        }

        @Throws(IOException::class)
        private fun configuration(file: File): Boolean {
            return try {
                val parsed = FileInputStream(file).use { input ->
                    JSONTokener(Cms.withoutComments(Cms.read(input, Cms.MAX_JSON))).nextValue()
                }
                when (parsed) {
                    is JSONArray -> Cms.isSiteArray(parsed)
                    is JSONObject -> parsed.optJSONArray("sites") != null
                        || parsed.optString("api").isNotEmpty()
                        || com.poixtig.kino.source.Warehouse.isCatalog(parsed)
                    else -> false
                }
            } catch (_: JSONException) {
                false
            }
        }

        @JvmStatic
        @Throws(Exception::class)
        fun open(filesDir: File, bytes: ByteArray): LocalSourcePackage =
            open(null, filesDir, bytes, "", ALWAYS)

        @Throws(Exception::class)
        private fun open(
            context: Context?,
            filesDir: File,
            bytes: ByteArray,
            origin: String?,
            guard: ImportGuard
        ): LocalSourcePackage {
            synchronized(PACKAGE_OPEN_LOCK) {
                if (bytes.size > MAX_DOCUMENT_BYTES) throw IOException("本地包超过 28 MB")
                val store = File(filesDir, "source-packages")
                if (!store.isDirectory && !store.mkdirs()) throw IOException("无法创建本地包目录")
                val installed = File(store, digest(bytes))
                val stage = File(store, "import-${UUID.randomUUID()}")
                if (!stage.mkdir()) throw IOException("无法准备本地包")
                val entries = ArrayList<File>()
                try {
                    val stageCanonical = stage.canonicalFile
                    val prefix = stageCanonical.path + File.separator
                    var size = 0L
                    var count = 0
                    ZipInputStream(ByteArrayInputStream(bytes)).use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            val entry = input.nextEntry ?: break
                            guard.check()
                            val name = entry.name.replace('\\', '/')
                            val segments = name.split('/')
                            if (++count > 2048
                                || name.startsWith("/")
                                || name.contains(":")
                                || segments.contains("..")
                            ) {
                                throw IOException("本地包目录或文件数量无效")
                            }
                            val dest = File(stage, name).canonicalFile
                            if (entry.isDirectory && dest == stageCanonical) continue
                            if (!dest.path.startsWith(prefix)) throw IOException("本地包路径无效")
                            if (entry.isDirectory) continue
                            val parent = dest.parentFile
                            if (parent == null
                                || (!parent.isDirectory && !parent.mkdirs())
                                || !dest.createNewFile()
                            ) {
                                throw IOException("本地包文件重复或路径无效")
                            }
                            FileOutputStream(dest).use { out ->
                                while (true) {
                                    val n = input.read(buffer)
                                    if (n == -1) break
                                    size += n
                                    if (size > 48L * 1024 * 1024) {
                                        throw IOException("本地包解压超过 48 MB")
                                    }
                                    out.write(buffer, 0, n)
                                }
                            }
                            if (!segments.contains("__MACOSX") && !dest.name.startsWith("._")) {
                                entries.add(dest)
                            }
                        }
                    }
                    val entry = chooseEntry(entries)
                    val entryLower = entry.name.lowercase(Locale.ROOT)
                    if (context != null
                        && (entryLower.endsWith(".js")
                            || entryLower.endsWith(".cjs")
                            || entryLower.endsWith(".mjs"))
                    ) {
                        val maybeBundle = readUtf8Capped(entry, 16 * 1024 * 1024)
                        if (com.poixtig.kino.emby.CheckedScript.isBundle(maybeBundle)) {
                            guard.check()
                            val cfgText = readSiblingCatPawConfig(entry.parentFile)
                            val installedJson =
                                com.poixtig.kino.catpaw.CatPawHost(context).install(maybeBundle, cfgText)
                            val effOrigin = origin ?: ""
                            return LocalSourcePackage(
                                Cms.parseConfig(installedJson, effOrigin),
                                effOrigin,
                                0
                            )
                        }
                    }
                    // Entries were canonicalized and checked against this exact prefix during extraction.
                    // Keep the public origin spelling stable even on TVs where /data/user/0 aliases
                    // /data/data.
                    val relative = entry.path.substring(prefix.length)
                    LocalSourcePackage(stage, entry)
                    guard.check()
                    if (!installed.isDirectory && !stage.renameTo(installed)) {
                        throw IOException("无法保存本地包")
                    }
                    return LocalSourcePackage(installed, File(installed, relative))
                } finally {
                    discard(stage)
                }
            }
        }

        @Throws(IOException::class)
        private fun readUtf8Capped(file: File?, maxBytes: Int): String {
            if (file == null || !file.isFile || file.length() > maxBytes) return ""
            return FileInputStream(file).use { Cms.read(it, maxBytes) }
        }

        private fun readSiblingCatPawConfig(dir: File?): String? {
            if (dir == null || !dir.isDirectory) return null
            for (candidate in CATPAW_CONFIG_CANDIDATES) {
                val f = File(dir, candidate)
                if (f.isFile && f.length() > 0 && f.length() <= 2 * 1024 * 1024) {
                    try {
                        return readUtf8Capped(f, 2 * 1024 * 1024)
                    } catch (_: IOException) {
                    }
                }
            }
            return null
        }

        private fun discard(file: File) {
            val children = file.listFiles()
            if (children != null) {
                for (child in children) discard(child)
            }
            file.delete()
        }
    }
}
