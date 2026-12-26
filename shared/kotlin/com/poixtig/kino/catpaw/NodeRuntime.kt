// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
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

/**
 * Lifecycle supervisor and safety gate for the embedded Node.js worker runtime.
 * Guards against incompatible 16 KB memory-page builds, ARM32 CPUs lacking NEON/VFPv3,
 * and repeated native startup crashes across app launches.
 */
object NodeRuntime {
    /** Raised when the embedded Node runtime cannot safely initialize on this device. */
    class RuntimeUnavailableException(message: String) : IOException(message)

    private const val SENTINEL_FILENAME = "node_boot_attempt.json"
    private const val MAX_SENTINEL_BYTES = 16_384
    private const val MAX_CPUINFO_BYTES = 65_536
    private const val NODE_THREAD_STACK_BYTES = 8L * 1024L * 1024L
    private const val PAGE_SIZE_4K = 4_096L
    private const val PAGE_SIZE_16K = 16_384L

    private val WHITESPACE_SPLIT = Regex("\\s+")
    private val SHA256_HEX = Regex("[a-f0-9]{64}")
    private val REQUIRED_NATIVE_LIBS = arrayOf("libnode.so", "libkino_node.so", "libc++_shared.so")

    private var launched = false
    private var terminated = false
    private var activeRootDir: String? = null

    @JvmStatic
    private external fun run(script: String, root: String, ready: String): Int

    @JvmStatic
    @JvmOverloads
    fun isDisabledByCrashGuard(context: Context?, root: String? = null): Boolean {
        val sentinel = readBootSentinel(resolveSentinelFile(context, root)) ?: return false
        val savedVersion = sentinel.optLong("versionCode", -1L)
        val appVersion = resolveAppVersionCode(context)
        if (appVersion > 0L && savedVersion > 0L && savedVersion != appVersion) {
            return false
        }
        val state = sentinel.optString("state", "")
        return state == "starting" || state == "disabled"
    }

    @JvmStatic
    fun crashGuardReason(context: Context?): String {
        val sentinel = readBootSentinel(resolveSentinelFile(context, null)) ?: return ""
        if (!isDisabledByCrashGuard(context, null)) return ""
        return sentinel.optString("reason", "native_boot_crash")
    }

    @JvmStatic
    @Synchronized
    fun resetCrashGuard(context: Context?) {
        val file = resolveSentinelFile(context, null)
        if (file != null && file.isFile) {
            file.delete()
        }
    }

    @JvmStatic
    fun markHealthy(context: Context?, root: String?) {
        val file = resolveSentinelFile(context, root) ?: return
        runCatching {
            val payload = JSONObject()
                .put("state", "healthy")
                .put("versionCode", resolveAppVersionCode(context))
                .put("ts", System.currentTimeMillis())
            writeBootSentinel(file, payload)
        }
    }

    @JvmStatic
    fun checkArm32CpuFeaturesSupported(cpuInfoText: String?): Boolean {
        if (cpuInfoText.isNullOrBlank()) return true
        var foundFeaturesHeader = false
        var supportsNeon = false
        var supportsVfpv3 = false

        for (rawLine in cpuInfoText.split('\n')) {
            val line = rawLine.trim().lowercase(Locale.US)
            if (!line.startsWith("features")) continue
            val colonIdx = line.indexOf(':')
            if (colonIdx < 0) continue
            foundFeaturesHeader = true
            for (flag in line.substring(colonIdx + 1).trim().split(WHITESPACE_SPLIT)) {
                if (flag == "neon" || flag == "asimd") supportsNeon = true
                if (flag == "vfpv3" || flag == "vfpv4" || flag == "asimd") supportsVfpv3 = true
            }
        }
        return !foundFeaturesHeader || (supportsNeon && supportsVfpv3)
    }

    @JvmStatic
    @Throws(RuntimeUnavailableException::class)
    fun recordBootAttemptOrThrow(context: Context?, root: String?) {
        val file = resolveSentinelFile(context, root)
        val versionCode = resolveAppVersionCode(context)

        if (isDisabledByCrashGuard(context, root)) {
            runCatching {
                writeBootSentinel(
                    file,
                    JSONObject()
                        .put("state", "disabled")
                        .put("versionCode", versionCode)
                        .put("reason", "native_boot_crash")
                        .put("ts", System.currentTimeMillis()),
                )
            }
            throw RuntimeUnavailableException(
                "检测到本机 CatPaw Node 组件上次启动异常，已自动回退到原生插件引擎",
            )
        }

        runCatching {
            writeBootSentinel(
                file,
                JSONObject()
                    .put("state", "starting")
                    .put("versionCode", versionCode)
                    .put("ts", System.currentTimeMillis()),
            )
        }
    }

    @JvmStatic
    @Synchronized
    @Throws(IOException::class)
    fun start(context: Context, script: String, root: String, ready: String) {
        if (terminated || (launched && root != activeRootDir)) {
            throw IOException("请重新打开应用以启动 CatPaw")
        }
        if (launched) return

        val pageSize = Os.sysconf(OsConstants._SC_PAGESIZE)
        if (pageSize > PAGE_SIZE_4K && !verifiedPageSize(context, pageSize)) {
            throw RuntimeUnavailableException("当前 CatPaw 运行组件尚不支持此设备的 16 KB 内存页，请使用其他片源")
        }
        if (isArm32Process() && !checkArm32CpuFeaturesSupported(readCpuInfoText())) {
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
        activeRootDir = root
        launched = true

        Thread(
            null,
            Runnable {
                try {
                    run(script, root, ready)
                } finally {
                    synchronized(NodeRuntime::class.java) {
                        terminated = true
                    }
                }
            },
            "catpaw-node",
            NODE_THREAD_STACK_BYTES,
        ).start()
    }

    /** Verifies APK build attestation hashes before opting into 16 KB page-size execution. */
    @JvmStatic
    internal fun verifiedPageSize(context: Context, pageSize: Long): Boolean {
        if (pageSize <= 0L || pageSize > PAGE_SIZE_16K) return false
        return runCatching {
            val manifestText = context.assets.open("catpaw/runtime-capabilities.json").use { input ->
                readBoundedUtf8(input, MAX_SENTINEL_BYTES)
            } ?: return false

            val manifest = JSONObject(manifestText)
            if (manifest.optInt("version") != 1 || manifest.optInt("maxPageSize") != PAGE_SIZE_16K.toInt()) {
                return false
            }

            val abiTable = manifest.getJSONObject("abis")
            val appInfo = context.applicationInfo
            for (abi in Build.SUPPORTED_ABIS) {
                val expectedHashes = abiTable.optJSONObject(abi) ?: continue
                if (verifyAbiNativeLibraries(appInfo.nativeLibraryDir, appInfo.sourceDir, abi, expectedHashes)) {
                    return true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun verifyAbiNativeLibraries(
        nativeLibDir: String,
        apkSourcePath: String,
        abi: String,
        expectedHashes: JSONObject,
    ): Boolean {
        for (libName in REQUIRED_NATIVE_LIBS) {
            val expected = expectedHashes.optString(libName)
            if (!SHA256_HEX.matches(expected)) return false

            val installedLib = File(nativeLibDir, libName)
            val actual = if (installedLib.isFile) {
                FileInputStream(installedLib).use { computeSha256Hex(it) }
            } else {
                ZipFile(apkSourcePath).use { apk ->
                    val entry = apk.getEntry("lib/$abi/$libName") ?: return false
                    apk.getInputStream(entry).use { computeSha256Hex(it) }
                }
            }
            if (actual != expected) return false
        }
        return true
    }

    private fun resolveSentinelFile(context: Context?, root: String?): File? {
        if (!root.isNullOrBlank()) return File(root, SENTINEL_FILENAME)
        val filesDir = context?.filesDir ?: return null
        return File(File(filesDir, "catpaw"), SENTINEL_FILENAME)
    }

    @Suppress("DEPRECATION")
    private fun resolveAppVersionCode(context: Context?): Long {
        if (context == null) return 0L
        return runCatching {
            val pkgInfo = context.packageManager.getPackageInfo(context.packageName, 0) ?: return 0L
            if (Build.VERSION.SDK_INT >= 28) pkgInfo.longVersionCode else pkgInfo.versionCode.toLong()
        }.getOrDefault(0L)
    }

    private fun readBootSentinel(file: File?): JSONObject? {
        if (file == null || !file.isFile || file.length() <= 0L || file.length() > MAX_SENTINEL_BYTES) {
            return null
        }
        return runCatching {
            FileInputStream(file).use { input ->
                val text = readBoundedUtf8(input, MAX_SENTINEL_BYTES) ?: return null
                JSONObject(text)
            }
        }.getOrNull()
    }

    private fun writeBootSentinel(file: File?, payload: JSONObject?) {
        if (file == null || payload == null) return
        runCatching {
            file.parentFile?.let { parent ->
                if (!parent.isDirectory) parent.mkdirs()
            }
            FileOutputStream(file).use { out ->
                out.write(payload.toString().toByteArray(Charsets.UTF_8))
                out.fd.sync()
            }
        }
    }

    private fun isArm32Process(): Boolean {
        val is64 = runCatching { Build.VERSION.SDK_INT >= 23 && Process.is64Bit() }.getOrDefault(false)
        if (is64) return false
        return runCatching {
            Build.SUPPORTED_ABIS?.any { it?.startsWith("armeabi") == true } == true
        }.getOrDefault(false)
    }

    private fun readCpuInfoText(): String {
        val cpuInfo = File("/proc/cpuinfo")
        if (!cpuInfo.isFile) return ""
        return runCatching {
            FileInputStream(cpuInfo).use { input ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(2_048)
                var read: Int
                while (input.read(buf).also { read = it } != -1) {
                    if (out.size() + read > MAX_CPUINFO_BYTES) break
                    out.write(buf, 0, read)
                }
                String(out.toByteArray(), Charsets.UTF_8)
            }
        }.getOrDefault("")
    }

    private fun readBoundedUtf8(input: InputStream, maxBytes: Int): String? {
        val sink = ByteArrayOutputStream()
        val buf = ByteArray(2_048)
        var read: Int
        while (input.read(buf).also { read = it } != -1) {
            if (sink.size() + read > maxBytes) return null
            sink.write(buf, 0, read)
        }
        return String(sink.toByteArray(), Charsets.UTF_8)
    }

    @Throws(Exception::class)
    private fun computeSha256Hex(input: InputStream): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(65_536)
        var read: Int
        while (input.read(buf).also { read = it } != -1) {
            md.update(buf, 0, read)
        }
        val sb = StringBuilder(64)
        for (byte in md.digest()) {
            sb.append(String.format(Locale.US, "%02x", byte.toInt() and 0xff))
        }
        return sb.toString()
    }
}
