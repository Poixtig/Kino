/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino

import android.content.Context
import com.github.catvod.crawler.Spider
import dalvik.system.DexClassLoader
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.WeakHashMap
import java.util.regex.Pattern
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import kotlin.math.min

/**
 * Restores Quark web cookie and mobile service ticket onto FTY `*Guard` (`Cloud_quark`)
 * singletons when the user has explicitly shared their Quark account with the site.
 */
internal object TvFtyQuarkSession {
    private val RX_DEX_ZIP_FILE: Pattern = Pattern.compile("(?:zip|dex) file \"([^\"]+)\"")
    private val RX_DEX_ENTRY: Pattern = Pattern.compile("classes(?:[2-9]|[1-9][0-9]+)?\\.dex")

    enum class RestoreOutcome {
        NOT_APPLICABLE,
        RESTORED_FULL,
        WEB_ONLY_NO_TICKET
    }

    private const val PAN = "com.github.catvod.spider.Pan"
    private const val CLOUD = "com.github.catvod.spider.Cloud_quark"
    private const val GUARD = "com.github.catvod.spider.BaseSpiderGuard"
    private const val MERGE_PREFIX = "Lcom/github/catvod/spider/merge/"
    private const val STRING = "Ljava/lang/String;"
    private const val KEY_QUARK_ST_VAL = "quark_st_val"
    private const val KEY_QUARK_ST_COOKIE_SHA = "quark_st_cookie_sha"
    private const val MAX_DEX_BYTES = 24 * 1024 * 1024
    private const val MAX_DEX_FILES = 8
    private val RESTORED = WeakHashMap<Any, RestoredAccount>()
    private val BINDINGS = WeakHashMap<Class<*>, Binding>()

    @JvmStatic
    fun validQuarkServiceTicket(raw: String?): Boolean =
        KinoQuarkTicketAndHashSupport.validQuarkServiceTicket(raw)

    @JvmStatic
    fun readQuarkServiceTicket(context: Context?, cookie: String?): String {
        if (context == null || cookie.isNullOrBlank()) return ""
        try {
            val sp =
                context.applicationContext.getSharedPreferences(
                    NetdiskCookieSync.VAULT_PREF_NAME,
                    Context.MODE_PRIVATE
                )
            val boundSha = sp.getString(KEY_QUARK_ST_COOKIE_SHA, "") ?: ""
            val ticket = (sp.getString(KEY_QUARK_ST_VAL, "") ?: "").trim()
            if (boundSha.isNotEmpty() &&
                boundSha == sha256Hex(cookie.trim()) &&
                validQuarkServiceTicket(ticket)
            ) {
                return ticket
            }
        } catch (_: Throwable) {
        }
        return ""
    }

    @JvmStatic
    fun saveQuarkServiceTicket(context: Context?, cookie: String?, ticket: String?) {
        if (context == null || cookie.isNullOrBlank() || ticket == null || !validQuarkServiceTicket(ticket)) {
            return
        }
        try {
            context.applicationContext
                .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_QUARK_ST_COOKIE_SHA, sha256Hex(cookie.trim()))
                .putString(KEY_QUARK_ST_VAL, ticket.trim())
                .apply()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun clearQuarkServiceTicket(context: Context?) {
        clearRestoredAccounts()
        if (context == null) return
        try {
            context.applicationContext
                .getSharedPreferences(NetdiskCookieSync.VAULT_PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_QUARK_ST_COOKIE_SHA)
                .remove(KEY_QUARK_ST_VAL)
                .apply()
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun restore(
        context: Context?,
        cookie: String?,
        site: Cms.Site?,
        spider: Any?,
        jar: File?,
        sha: String?
    ): RestoreOutcome {
        if (context == null ||
            site == null ||
            site.api == null ||
            !site.api.lowercase(Locale.ROOT).endsWith("guard") ||
            spider == null ||
            cookie.isNullOrBlank()
        ) {
            return RestoreOutcome.NOT_APPLICABLE
        }
        val cleanCookie = cookie.trim()
        return try {
            val pan = findPanClass(spider) ?: return RestoreOutcome.NOT_APPLICABLE
            var cloud: Class<*>? = null
            for (field in pan.declaredFields) {
                if (CLOUD != field.type.name) continue
                if (cloud != null) return RestoreOutcome.NOT_APPLICABLE
                cloud = field.type
            }
            if (cloud == null) return RestoreOutcome.NOT_APPLICABLE
            val loader = cloud.classLoader
            var binding: Binding?
            synchronized(BINDINGS) { binding = BINDINGS[cloud] }
            if (binding == null) {
                val contract =
                    if (loader === spider.javaClass.classLoader) jar else delegateFile(context, loader)
                binding = if (contract == null) null else find(contract)
                if (binding == null && jar != null && loader !== spider.javaClass.classLoader) {
                    binding = packagedBinding(jar)
                }
                if (binding == null) {
                    return RestoreOutcome.WEB_ONLY_NO_TICKET
                }
                synchronized(BINDINGS) { BINDINGS[cloud] = binding }
            }
            val type = Class.forName(binding.owner, false, loader)
            if (type.classLoader !== loader) return RestoreOutcome.WEB_ONLY_NO_TICKET
            val factory = type.getMethod(binding.factory)
            val web = type.getField(binding.webField)
            val mobile = type.getField(binding.mobileField)
            if (!Modifier.isStatic(factory.modifiers) ||
                factory.returnType != type ||
                web.declaringClass != type ||
                mobile.declaringClass != type ||
                !accountField(web) ||
                !accountField(mobile)
            ) {
                return RestoreOutcome.WEB_ONLY_NO_TICKET
            }
            val account = factory.invoke(null) ?: return RestoreOutcome.WEB_ONLY_NO_TICKET

            // If the plugin already holds a live mobile ticket paired with this exact web cookie,
            // capture it so subsequent reloads keep full native playback without QR prompts.
            val existingWeb = web.get(account)
            val existingMobile = mobile.get(account)
            var ticket = readQuarkServiceTicket(context, cleanCookie)
            if (ticket.isEmpty() &&
                existingWeb is String &&
                cleanCookie == existingWeb.trim() &&
                existingMobile is String &&
                validQuarkServiceTicket(existingMobile)
            ) {
                ticket = existingMobile.trim()
                saveQuarkServiceTicket(context, cleanCookie, ticket)
            }

            if (ticket.isNotEmpty()) {
                if (applyAccount(account, web, mobile, cleanCookie, ticket)) {
                    AppLog.i(
                        "CloudPlayback",
                        "FTY Quark account restored with web cookie and mobile ticket"
                    )
                    return RestoreOutcome.RESTORED_FULL
                }
            }
            applyWebOnly(account, web, cleanCookie)
            RestoreOutcome.WEB_ONLY_NO_TICKET
        } catch (_: ReflectiveOperationException) {
            RestoreOutcome.WEB_ONLY_NO_TICKET
        } catch (_: IOException) {
            RestoreOutcome.WEB_ONLY_NO_TICKET
        } catch (_: RuntimeException) {
            RestoreOutcome.WEB_ONLY_NO_TICKET
        } catch (_: LinkageError) {
            RestoreOutcome.WEB_ONLY_NO_TICKET
        }
    }

    /**
     * Reads live Quark web cookie and mobile service ticket from an initialized FTY `*Guard`
     * spider (including `csp_MyDriveGuard` which may reference `Cloud_quark` without extending
     * `Pan`). Returns `null` if unavailable or empty; never mutates state.
     */
    @JvmStatic
    fun readLiveAccount(
        context: Context?,
        spider: Any?,
        jar: File?,
        extraLoaders: Iterable<ClassLoader>?
    ): Array<String>? {
        if (context == null || spider == null) return null
        return try {
            var cloud: Class<*>? = null
            val pan = findPanClass(spider)
            if (pan != null) {
                for (field in pan.declaredFields) {
                    if (CLOUD != field.type.name) continue
                    cloud = field.type
                    break
                }
            }
            if (cloud == null) {
                val loaders = LinkedHashSet<ClassLoader>()
                spider.javaClass.classLoader?.let { loaders.add(it) }
                if (extraLoaders != null) {
                    for (cl in extraLoaders) {
                        loaders.add(cl)
                    }
                }
                for (cl in loaders) {
                    try {
                        val candidate = Class.forName(CLOUD, false, cl)
                        if (candidate.classLoader !== TvFtyQuarkSession::class.java.classLoader) {
                            cloud = candidate
                            break
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
            if (cloud == null) return null
            val loader = cloud.classLoader
            var binding: Binding?
            synchronized(BINDINGS) { binding = BINDINGS[cloud] }
            if (binding == null) {
                val contract =
                    if (loader === spider.javaClass.classLoader) jar else delegateFile(context, loader)
                binding = if (contract == null) null else find(contract)
                if (binding == null && jar != null && loader !== spider.javaClass.classLoader) {
                    binding = packagedBinding(jar)
                }
                if (binding == null && jar != null) {
                    binding = find(jar)
                }
                if (binding == null) return null
                synchronized(BINDINGS) { BINDINGS[cloud] = binding }
            }
            val type = Class.forName(binding.owner, false, loader)
            if (type.classLoader !== loader) return null
            val factory = type.getMethod(binding.factory)
            val web = type.getField(binding.webField)
            val mobile = type.getField(binding.mobileField)
            if (!Modifier.isStatic(factory.modifiers) ||
                factory.returnType != type ||
                web.declaringClass != type ||
                mobile.declaringClass != type ||
                !accountField(web) ||
                !accountField(mobile)
            ) {
                return null
            }
            val account = factory.invoke(null) ?: return null
            val rawWeb = web.get(account)
            val rawMobile = mobile.get(account)
            val webStr = if (rawWeb is String) rawWeb.trim() else ""
            val mobStr = if (rawMobile is String) rawMobile.trim() else ""
            if (webStr.isEmpty() && mobStr.isEmpty()) return null
            arrayOf(webStr, if (validQuarkServiceTicket(mobStr)) mobStr else "")
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    @Throws(IOException::class)
    fun packagedBinding(jar: File?): Binding? {
        if (jar == null || !jar.isFile) return null
        ZipFile(jar).use { outer ->
            val entry = outer.getEntry("assets/ftyshinidie.guard")
            if (entry == null || entry.size < 30 || entry.size > MAX_DEX_BYTES) {
                return null
            }
            val payload = outer.getInputStream(entry).use { input -> readDex(input, entry.size.toInt()) }
            for (i in payload.indices) {
                val b = payload[i].toInt()
                if (b == 1 || b == 2 || b == 5 || b == 6) {
                    payload[i] = (b xor 7).toByte()
                }
            }
            ZipInputStream(ByteArrayInputStream(payload)).use { input ->
                val dex = input.nextEntry
                if (dex == null || "classes.dex" != dex.name) return null
                val header = ByteArray(112)
                DataInputStream(input).readFully(header)
                val size = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN).getInt(32)
                if (size < header.size || size > MAX_DEX_BYTES) return null
                val bytes = header.copyOf(size)
                DataInputStream(input).readFully(bytes, header.size, size - header.size)
                if (input.read() != -1) return null
                return findBinding(listOf(Dex(bytes)))
            }
        }
    }

    @JvmStatic
    @Throws(IllegalAccessException::class)
    fun findPanClass(spider: Any?): Class<*>? {
        if (spider == null) return null
        var type: Class<*>? = spider.javaClass
        while (type != null) {
            if (PAN == type.name) return type
            if (GUARD == type.name) return wrappedPanClass(type, spider)
            type = type.superclass
        }
        return null
    }

    @Throws(IllegalAccessException::class)
    private fun wrappedPanClass(guard: Class<*>, wrapper: Any): Class<*>? {
        var pan: Class<*>? = null
        for (field in guard.declaredFields) {
            if (Modifier.isStatic(field.modifiers) ||
                !Spider::class.java.isAssignableFrom(field.type)
            ) {
                continue
            }
            field.isAccessible = true
            val delegate = field.get(wrapper)
            if (delegate == null || delegate === wrapper) continue
            var type: Class<*>? = delegate.javaClass
            if (type?.classLoader === guard.classLoader ||
                type?.classLoader === TvFtyQuarkSession::class.java.classLoader
            ) {
                continue
            }
            while (type != null && PAN != type.name) type = type.superclass
            if (type == null) continue
            if (pan != null) return null
            pan = type
        }
        return pan
    }

    @Throws(IOException::class)
    private fun delegateFile(context: Context, loader: ClassLoader?): File? {
        if (loader !is DexClassLoader) return null
        val filesDir = context.filesDir
        val dataDir = filesDir?.parentFile ?: return null
        val dataPath = dataDir.canonicalPath + File.separator
        var matched: File? = null
        for (path in dexLoaderPaths(loader.toString())) {
            val candidate = File(path).canonicalFile
            if (!candidate.path.startsWith(dataPath) ||
                !candidate.isFile ||
                candidate.length() < 112 ||
                candidate.length() > MAX_DEX_BYTES
            ) {
                continue
            }
            if (matched != null && matched != candidate) return null
            matched = candidate
        }
        return matched
    }

    @JvmStatic
    fun dexLoaderPaths(description: String?): MutableList<String> {
        val paths = ArrayList<String>()
        if (description == null) return paths
        val matches = RX_DEX_ZIP_FILE.matcher(description)
        while (matches.find()) {
            matches.group(1)?.let { paths.add(it) }
        }
        return paths
    }

    private fun accountField(field: Field): Boolean {
        val flags = field.modifiers
        return field.type == String::class.java &&
            !Modifier.isStatic(flags) &&
            !Modifier.isFinal(flags)
    }

    @Synchronized
    @Throws(IllegalAccessException::class)
    private fun applyAccount(
        account: Any?,
        web: Field,
        mobile: Field,
        cookie: String,
        ticket: String
    ): Boolean {
        if (account == null) return false
        val restored =
            RestoredAccount(web.name, mobile.name, sha256Hex(cookie), sha256Hex(ticket))
        RESTORED[account] = restored
        web.set(account, cookie)
        try {
            mobile.set(account, ticket)
        } catch (failed: IllegalAccessException) {
            restored.clearMatching(account)
            RESTORED.remove(account)
            throw failed
        } catch (failed: RuntimeException) {
            restored.clearMatching(account)
            RESTORED.remove(account)
            throw failed
        }
        return true
    }

    @Synchronized
    @Throws(IllegalAccessException::class)
    private fun applyWebOnly(account: Any?, web: Field, cookie: String) {
        if (account == null) return
        RESTORED[account] = RestoredAccount(web.name, "", sha256Hex(cookie), "")
        web.set(account, cookie)
    }

    @JvmStatic
    @Synchronized
    fun clearRestoredAccounts() {
        for ((account, restored) in RESTORED) {
            if (account != null) restored.clearMatching(account)
        }
        RESTORED.clear()
    }

    private class RestoredAccount(
        private val webName: String,
        private val mobileName: String,
        private val webDigest: String,
        private val mobileDigest: String
    ) {
        fun clearMatching(account: Any) {
            clearField(account, webName, webDigest)
            if (mobileName.isNotEmpty() && mobileDigest.isNotEmpty()) {
                clearField(account, mobileName, mobileDigest)
            }
        }

        private fun clearField(account: Any, name: String, digest: String) {
            try {
                val field = account.javaClass.getField(name)
                val current = field.get(account)
                if (current is String && digest == sha256Hex(current)) {
                    field.set(account, "")
                }
            } catch (_: ReflectiveOperationException) {
            } catch (_: RuntimeException) {
            }
        }
    }

    class Binding(
        @JvmField val owner: String,
        @JvmField val factory: String,
        @JvmField val webField: String,
        @JvmField val mobileField: String
    )

    @JvmStatic
    @Throws(IOException::class)
    fun find(jar: File?): Binding? {
        if (jar == null || !jar.isFile) return null
        val dexFiles = ArrayList<Dex>()
        FileInputStream(jar).use { header ->
            if (header.read() == 'd'.code && header.read() == 'e'.code && header.read() == 'x'.code) {
                val size = jar.length()
                if (size < 112 || size > MAX_DEX_BYTES) return null
                FileInputStream(jar).use { dex -> dexFiles.add(Dex(readDex(dex, size.toInt()))) }
                return findBinding(dexFiles)
            }
        }
        var total = 0
        ZipFile(jar).use { archive ->
            val entries = archive.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (!RX_DEX_ENTRY.matcher(entry.name).matches()) continue
                if (dexFiles.size == MAX_DEX_FILES ||
                    entry.size < 112 ||
                    entry.size > MAX_DEX_BYTES - total
                ) {
                    return null
                }
                val bytes =
                    archive.getInputStream(entry).use { input -> readDex(input, entry.size.toInt()) }
                total += bytes.size
                dexFiles.add(Dex(bytes))
            }
        }
        return findBinding(dexFiles)
    }

    @Throws(IOException::class)
    private fun readDex(input: InputStream, size: Int): ByteArray {
        val output = ByteArrayOutputStream(size)
        val buffer = ByteArray(8192)
        var left = size
        while (left > 0) {
            val length = input.read(buffer, 0, min(left, buffer.size))
            if (length <= 0) throw IOException("Incomplete plugin DEX")
            output.write(buffer, 0, length)
            left -= length
        }
        if (input.read() != -1) throw IOException("Plugin DEX size changed")
        return output.toByteArray()
    }

    private fun findBinding(dexFiles: List<Dex>): Binding? {
        val singletons = HashSet<String>()
        val cloudDescriptor = "L${CLOUD.replace('.', '/')};"
        for (dex in dexFiles) {
            dex.visitClass(cloudDescriptor) { _, _, code ->
                dex.visitInstructions(code) { opcode, operand ->
                    if (opcode != 0x71 && opcode != 0x77) return@visitInstructions
                    val owner = dex.methodOwner(operand)
                    if (owner.startsWith(MERGE_PREFIX) && dex.methodSignature(operand) == "()$owner") {
                        singletons.add(owner + dex.methodName(operand))
                    }
                }
            }
        }
        if (singletons.size != 1) return null
        val singleton = singletons.iterator().next()
        val end = singleton.indexOf(';') + 1
        val owner = singleton.substring(0, end)
        val webFields = HashSet<String>()
        val mobileFields = HashSet<String>()
        for (dex in dexFiles) {
            dex.visitClass(owner) { index, access, code ->
                val signature = dex.methodSignature(index)
                val isStatic = (access and Modifier.STATIC) != 0
                val fields: MutableSet<String> =
                    if (!isStatic && "(Lokhttp3/Response;$STRING)Z" == signature) {
                        webFields
                    } else if (isStatic &&
                        signature.startsWith("($owner$STRING") &&
                        signature.endsWith(")V")
                    ) {
                        mobileFields
                    } else {
                        return@visitClass
                    }
                dex.visitInstructions(code) { opcode, operand ->
                    if (opcode == 0x5b &&
                        owner == dex.fieldOwner(operand) &&
                        STRING == dex.fieldType(operand)
                    ) {
                        fields.add(dex.fieldName(operand))
                    }
                }
            }
        }
        if (webFields.size != 1 || mobileFields.size != 1 || webFields == mobileFields) {
            return null
        }
        return Binding(
            owner.substring(1, end - 1).replace('/', '.'),
            singleton.substring(end),
            webFields.iterator().next(),
            mobileFields.iterator().next()
        )
    }

    @JvmStatic
    fun sha256Hex(value: String?): String = KinoQuarkTicketAndHashSupport.sha256Hex(value)

    private class Dex @Throws(IOException::class) constructor(input: ByteArray) {
        private val bytes: ByteBuffer = ByteBuffer.wrap(input).order(ByteOrder.LITTLE_ENDIAN)

        init {
            if (bytes.getInt(0) != 0x0a786564 ||
                bytes.getInt(32) != input.size ||
                bytes.getInt(36) != 112 ||
                bytes.getInt(40) != 0x12345678
            ) {
                throw IOException("Unsupported plugin DEX")
            }
        }

        private fun item(header: Int, index: Int, width: Int): Int {
            val count = bytes.getInt(header)
            val offset = bytes.getInt(header + 4)
            val position = offset.toLong() + index.toLong() * width
            if (index < 0 || index >= count || offset < 112 || position + width > bytes.limit()) {
                throw IllegalArgumentException("Invalid DEX table")
            }
            return position.toInt()
        }

        private fun u16(offset: Int): Int = bytes.getShort(offset).toInt() and 0xffff

        private fun string(index: Int): String {
            val cursor = intArrayOf(bytes.getInt(item(56, index, 4)))
            uleb(cursor)
            val start = cursor[0]
            var end = start
            while (bytes.get(end).toInt() != 0) end++
            return String(bytes.array(), start, end - start, StandardCharsets.UTF_8)
        }

        private fun type(index: Int): String = string(bytes.getInt(item(64, index, 4)))

        fun methodOwner(index: Int): String = type(u16(item(88, index, 8)))

        fun methodName(index: Int): String = string(bytes.getInt(item(88, index, 8) + 4))

        fun fieldOwner(index: Int): String = type(u16(item(80, index, 8)))

        fun fieldType(index: Int): String = type(u16(item(80, index, 8) + 2))

        fun fieldName(index: Int): String = string(bytes.getInt(item(80, index, 8) + 4))

        fun methodSignature(index: Int): String {
            val proto = item(72, u16(item(88, index, 8) + 2), 12)
            val parameters = bytes.getInt(proto + 8)
            val result = StringBuilder("(")
            if (parameters != 0) {
                val count = bytes.getInt(parameters)
                if (count < 0 || count > 255) {
                    throw IllegalArgumentException("Invalid DEX prototype")
                }
                for (i in 0 until count) {
                    result.append(type(u16(parameters + 4 + i * 2)))
                }
            }
            return result.append(')').append(type(bytes.getInt(proto + 4))).toString()
        }

        private fun uleb(cursor: IntArray): Int {
            var value = 0
            var shift = 0
            while (shift <= 28) {
                val unit = bytes.get(cursor[0]++).toInt() and 0xff
                value = value or ((unit and 0x7f) shl shift)
                if ((unit and 0x80) == 0 && value >= 0) return value
                shift += 7
            }
            throw IllegalArgumentException("Invalid DEX index")
        }

        fun visitClass(descriptor: String, visitor: (index: Int, access: Int, code: Int) -> Unit) {
            val classes = bytes.getInt(96)
            for (i in 0 until classes) {
                val row = item(96, i, 32)
                if (descriptor != type(bytes.getInt(row))) continue
                val position = bytes.getInt(row + 24)
                if (position == 0) return
                val cursor = intArrayOf(position)
                val staticFields = uleb(cursor)
                val instanceFields = uleb(cursor)
                val directMethods = uleb(cursor)
                val virtualMethods = uleb(cursor)
                for (n in 0 until staticFields + instanceFields) {
                    uleb(cursor)
                    uleb(cursor)
                }
                visitMethods(cursor, directMethods, visitor)
                visitMethods(cursor, virtualMethods, visitor)
                return
            }
        }

        private fun visitMethods(
            cursor: IntArray,
            count: Int,
            visitor: (index: Int, access: Int, code: Int) -> Unit
        ) {
            var index = 0
            for (i in 0 until count) {
                val delta = uleb(cursor)
                if (delta > Int.MAX_VALUE - index) {
                    throw IllegalArgumentException("Invalid DEX method")
                }
                index += delta
                val access = uleb(cursor)
                val code = uleb(cursor)
                if (code != 0) visitor(index, access, code)
            }
        }

        fun visitInstructions(code: Int, visitor: (opcode: Int, operand: Int) -> Unit) {
            val count = bytes.getInt(code + 12)
            val start = code + 16
            if (count < 0 || start < 112 || start.toLong() + 2L * count > bytes.limit()) {
                throw IllegalArgumentException("Invalid DEX code item")
            }
            var pc = 0
            while (pc < count) {
                val offset = start + pc * 2
                val unit = u16(offset)
                val opcode = unit and 0xff
                val width = instructionWidth(opcode, unit, offset)
                if (width <= 0 || width > count - pc) {
                    throw IllegalArgumentException("Invalid DEX opcode")
                }
                if (opcode == 0x71 || opcode == 0x77 || opcode == 0x5b) {
                    visitor(opcode, u16(offset + 2))
                }
                pc += width
            }
        }

        private fun instructionWidth(opcode: Int, unit: Int, offset: Int): Int {
            if (opcode == 0 && unit != 0) {
                return when (unit) {
                    0x100 -> 4 + 2 * u16(offset + 2)
                    0x200 -> 2 + 4 * u16(offset + 2)
                    0x300 -> {
                        val elements = bytes.getInt(offset + 4).toLong() and 0xffffffffL
                        val length = 4L + (u16(offset + 2) * elements + 1L) / 2L
                        if (length > Int.MAX_VALUE) 0 else length.toInt()
                    }
                    else -> 0
                }
            }
            if (opcode == 0x18) return 5
            if (opcode == 0xfa || opcode == 0xfb) return 4
            if (opcode == 0x03 ||
                opcode == 0x06 ||
                opcode == 0x09 ||
                opcode == 0x14 ||
                opcode == 0x17 ||
                opcode == 0x1b ||
                opcode in 0x24..0x26 ||
                opcode in 0x2a..0x2c ||
                opcode in 0x6e..0x72 ||
                opcode in 0x74..0x78 ||
                opcode == 0xfc ||
                opcode == 0xfd
            ) {
                return 3
            }
            if (opcode == 0x02 ||
                opcode == 0x05 ||
                opcode == 0x08 ||
                opcode == 0x13 ||
                opcode == 0x15 ||
                opcode == 0x16 ||
                opcode == 0x19 ||
                opcode == 0x1a ||
                opcode == 0x1c ||
                opcode == 0x1f ||
                opcode == 0x20 ||
                opcode == 0x22 ||
                opcode == 0x23 ||
                opcode == 0x29 ||
                opcode in 0x2d..0x3d ||
                opcode in 0x44..0x6d ||
                opcode in 0x90..0xaf ||
                opcode in 0xd0..0xe2 ||
                opcode >= 0xfe
            ) {
                return 2
            }
            if (opcode <= 0x28 || opcode in 0x7b..0x8f || opcode in 0xb0..0xcf) {
                return 1
            }
            return 0
        }
    }
}
