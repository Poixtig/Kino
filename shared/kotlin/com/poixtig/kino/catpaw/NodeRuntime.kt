// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.catpaw

import android.content.Context
import android.os.Build
import android.os.Process
import android.system.Os
import android.system.OsConstants
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile
import org.json.JSONObject

/** One embedded Node engine for the application; subscriptions run in worker isolates. */
object NodeRuntime {
    /** The runtime cannot start on this installation; no subscription code has executed. */
    class RuntimeUnavailableException(message: String) : IOException(message)

    private const val SENTINEL_FILE = "node_boot_attempt.json"
    private val WS_REGEX = Regex("\\s+")
    private val SHA256_HEX_REGEX = Regex("[a-f0-9]{64}")

    private var started = false
    private var exited = false
    private var rootPath: String? = null

    @JvmStatic
    private external fun run(script: String, root: String, ready: String): Int

    private fun sentinelFile(context: Context?, root: String?): File? {
        if (!root.isNullOrBlank()) {
            return File(root, SENTINEL_FILE)
        }
        val files = context?.filesDir ?: return null
        return File(File(files, "catpaw"), SENTINEL_FILE)
    }

    @Suppress("DEPRECATION")
    private fun currentVersionCode(context: Context?): Long {
        if (context == null) return 0L
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0) ?: return 0L
            if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        } catch (_: Throwable) {
            0L
        }
    }

    private fun readSentinel(file: File?): JSONObject? {
        if (file == null || !file.isFile || file.length() <= 0 || file.length() > 16384) {
            return null
        }
        return try {
            FileInputStream(file).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(1024)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    if (out.size() + n > 16384) return null
                    out.write(buf, 0, n)
                }
                JSONObject(String(out.toByteArray(), charset("UTF-8")))
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun writeSentinel(file: File?, payload: JSONObject?) {
        if (file == null || payload == null) return
        try {
            val parent = file.parentFile
            if (parent != null && !parent.isDirectory) parent.mkdirs()
            FileOutputStream(file).use { out ->
                out.write(payload.toString().toByteArray(charset("UTF-8")))
                out.fd.sync()
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    @JvmOverloads
    fun isDisabledByCrashGuard(context: Context?, root: String? = null): Boolean {
        val file = sentinelFile(context, root)
        val obj = readSentinel(file) ?: return false
        val recordedVersion = obj.optLong("versionCode", -1L)
        val currentVersion = currentVersionCode(context)
        if (currentVersion > 0L && recordedVersion > 0L && recordedVersion != currentVersion) {
            return false
        }
        val state = obj.optString("state", "")
        return state == "starting" || state == "disabled"
    }

    @JvmStatic
    fun crashGuardReason(context: Context?): String {
        val file = sentinelFile(context, null)
        val obj = readSentinel(file) ?: return ""
        if (!isDisabledByCrashGuard(context, null)) return ""
        return obj.optString("reason", "native_boot_crash")
    }

    @JvmStatic
    @Synchronized
    fun resetCrashGuard(context: Context?) {
        val file = sentinelFile(context, null)
        if (file != null && file.isFile) {
            file.delete()
        }
    }

    @JvmStatic
    fun markHealthy(context: Context?, root: String?) {
        val file = sentinelFile(context, root) ?: return
        try {
            val obj = JSONObject()
            obj.put("state", "healthy")
            obj.put("versionCode", currentVersionCode(context))
            obj.put("ts", System.currentTimeMillis())
            writeSentinel(file, obj)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun checkArm32CpuFeaturesSupported(cpuInfoText: String?): Boolean {
        if (cpuInfoText.isNullOrBlank()) return true
        var sawFeaturesLine = false
        var hasNeon = false
        var hasVfpv3 = false
        for (line in cpuInfoText.split('\n')) {
            val lower = line.trim().lowercase(Locale.US)
            if (!lower.startsWith("features")) continue
            val colon = lower.indexOf(':')
            if (colon < 0) continue
            sawFeaturesLine = true
            val tokens = lower.substring(colon + 1).trim().split(WS_REGEX)
            for (token in tokens) {
                if (token == "neon" || token == "asimd") hasNeon = true
                if (token == "vfpv3" || token == "vfpv4" || token == "asimd") hasVfpv3 = true
            }
        }
        return !sawFeaturesLine || (hasNeon && hasVfpv3)
    }

    private fun isCurrentProcessArm32(): Boolean {
        try {
            if (Build.VERSION.SDK_INT >= 23 && Process.is64Bit()) {
                return false
            }
        } catch (_: Throwable) {
        }
        try {
            val abis = Build.SUPPORTED_ABIS
            if (abis != null) {
                for (abi in abis) {
                    if (abi != null && abi.startsWith("armeabi")) return true
                }
            }
        } catch (_: Throwable) {
        }
        return false
    }

    private fun readProcCpuInfo(): String {
        val cpuInfo = File("/proc/cpuinfo")
        if (!cpuInfo.isFile) return ""
        return try {
            FileInputStream(cpuInfo).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(2048)
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    if (out.size() + n > 65536) break
                    out.write(buf, 0, n)
                }
                String(out.toByteArray(), charset("UTF-8"))
            }
        } catch (_: Throwable) {
            ""
        }
    }

    @JvmStatic
    @Throws(RuntimeUnavailableException::class)
    fun recordBootAttemptOrThrow(context: Context?, root: String?) {
        val file = sentinelFile(context, root)
        val version = currentVersionCode(context)
        if (isDisabledByCrashGuard(context, root)) {
            try {
                val disabled = JSONObject()
                disabled.put("state", "disabled")
                disabled.put("versionCode", version)
                disabled.put("reason", "native_boot_crash")
                disabled.put("ts", System.currentTimeMillis())
                writeSentinel(file, disabled)
            } catch (_: Throwable) {
            }
            throw RuntimeUnavailableException(
                "检测到本机 CatPaw Node 组件上次启动异常，已自动回退到原生插件引擎",
            )
        }
        try {
            val starting = JSONObject()
            starting.put("state", "starting")
            starting.put("versionCode", version)
            starting.put("ts", System.currentTimeMillis())
            writeSentinel(file, starting)
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun start(context: Context, script: String, root: String, ready: String) {
        if (exited || (started && root != rootPath)) {
            throw IOException("请重新打开应用以启动 CatPaw")
        }
        if (started) return
        val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
        if (pageSize > 4096 && !verifiedPageSize(context, pageSize)) {
            throw RuntimeUnavailableException("当前 CatPaw 运行组件尚不支持此设备的 16 KB 内存页，请使用其他片源")
        }
        if (isCurrentProcessArm32() && !checkArm32CpuFeaturesSupported(readProcCpuInfo())) {
            throw RuntimeUnavailableException("当前设备处理器指令集不兼容 CatPaw Node 组件，已自动改用原生插件引擎")
        }
        try {
            System.loadLibrary("node")
            System.loadLibrary("kino_node")
        } catch (_: UnsatisfiedLinkError) {
            throw RuntimeUnavailableException("安装包缺少兼容的 CatPaw 本机运行组件")
        }
        recordBootAttemptOrThrow(context, root)
        File(ready).delete()
        rootPath = root
        started = true
        Thread(
            null,
            Runnable {
                try {
                    run(script, root, ready)
                } finally {
                    synchronized(NodeRuntime::class.java) {
                        exited = true
                    }
                }
            },
            "catpaw-node",
            8L * 1024L * 1024L,
        ).start()
    }

    /** Only the exact source-built libraries named by the APK's build evidence may opt in. */
    @JvmStatic
    internal fun verifiedPageSize(context: Context, pageSize: Long): Boolean {
        if (pageSize > 16384L || pageSize <= 0L) return false
        try {
            val text = context.assets.open("catpaw/runtime-capabilities.json").use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(2048)
                var n: Int
                while (input.read(buffer).also { n = it } != -1) {
                    if (bytes.size() + n > 16384) return false
                    bytes.write(buffer, 0, n)
                }
                String(bytes.toByteArray(), charset("UTF-8"))
            }
            val manifest = JSONObject(text)
            if (manifest.optInt("version") != 1 || manifest.optInt("maxPageSize") != 16384) {
                return false
            }
            val abis = manifest.getJSONObject("abis")
            val app = context.applicationInfo
            val libraries = arrayOf("libnode.so", "libkino_node.so", "libc++_shared.so")
            for (abi in Build.SUPPORTED_ABIS) {
                val hashes = abis.optJSONObject(abi) ?: continue
                var matches = true
                for (name in libraries) {
                    val expected = hashes.optString(name)
                    if (!SHA256_HEX_REGEX.matches(expected)) {
                        matches = false
                        break
                    }
                    val installed = File(app.nativeLibraryDir, name)
                    val actual = if (installed.isFile) {
                        FileInputStream(installed).use { digest(it) }
                    } else {
                        ZipFile(app.sourceDir).use { apk ->
                            val entry = apk.getEntry("lib/$abi/$name")
                            if (entry == null) {
                                matches = false
                                ""
                            } else {
                                apk.getInputStream(entry).use { digest(it) }
                            }
                        }
                    }
                    if (!matches || expected != actual) {
                        matches = false
                        break
                    }
                }
                if (matches) return true
            }
        } catch (_: Exception) {
        }
        return false
    }

    @Throws(Exception::class)
    private fun digest(input: InputStream): String {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(65536)
        var n: Int
        while (input.read(buffer).also { n = it } != -1) {
            hash.update(buffer, 0, n)
        }
        val result = StringBuilder()
        for (value in hash.digest()) {
            result.append(String.format(Locale.US, "%02x", value.toInt() and 255))
        }
        return result.toString()
    }
}
