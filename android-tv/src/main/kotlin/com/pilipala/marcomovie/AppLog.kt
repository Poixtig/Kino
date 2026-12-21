// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.ArrayList
import java.util.Date
import java.util.Locale

/**
 * Bounded in-memory diagnostic ring buffer that works both on Android (forwarding to logcat) and in
 * offline JVM tests without requiring the Android framework jar at runtime.
 */
object AppLog {
    const val CAPACITY: Int = 4000

    private val ENTRIES: ArrayDeque<String> = ArrayDeque(CAPACITY)
    private val TIME_FMT: SimpleDateFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val FULL_TIME_FMT: SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    @Volatile
    private var appVersion: String = ""

    private val ANDROID_INFO: Method?
    private val ANDROID_WARN: Method?

    init {
        var info: Method? = null
        var warn: Method? = null
        try {
            val log = Class.forName("android.util.Log")
            info = log.getMethod("i", String::class.java, String::class.java)
            warn = log.getMethod("w", String::class.java, String::class.java, Throwable::class.java)
        } catch (_: Throwable) {
        }
        ANDROID_INFO = info
        ANDROID_WARN = warn
    }

    @JvmStatic
    fun setAppVersion(version: String?) {
        if (!version.isNullOrEmpty()) {
            appVersion = version
        }
    }

    @JvmStatic
    fun i(tag: String?, message: String?) {
        record("I", tag, message, null)
        val infoMethod = ANDROID_INFO ?: return
        try {
            infoMethod.invoke(null, safeTag(tag), message ?: "")
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    @JvmOverloads
    fun w(tag: String?, message: String?, error: Throwable? = null) {
        record("W", tag, message, error)
        val warnMethod = ANDROID_WARN ?: return
        try {
            warnMethod.invoke(null, safeTag(tag), message ?: "", error)
        } catch (_: Throwable) {
        }
    }

    private fun safeTag(tag: String?): String = if (tag.isNullOrEmpty()) "Kino" else tag

    private fun record(level: String, tag: String?, message: String?, error: Throwable?) {
        val ts = synchronized(TIME_FMT) { TIME_FMT.format(Date()) }
        val line = StringBuilder(112)
        line.append(ts)
            .append(' ')
            .append(level)
            .append('/')
            .append(safeTag(tag))
            .append(": ")
            .append(message ?: "")
        if (error != null) {
            line.append(" (").append(error.javaClass.simpleName)
            val detail = error.message
            if (!detail.isNullOrEmpty()) {
                line.append(": ").append(detail)
            }
            line.append(')')
        }
        synchronized(ENTRIES) {
            while (ENTRIES.size >= CAPACITY) {
                ENTRIES.pollFirst()
            }
            ENTRIES.addLast(line.toString())
        }
    }

    @JvmStatic
    fun entries(): List<String> = synchronized(ENTRIES) { ArrayList(ENTRIES) }

    @JvmStatic
    @JvmOverloads
    fun dump(includeDeviceInfo: Boolean = true): String {
        val snapshot = entries()
        val nowStr = synchronized(FULL_TIME_FMT) { FULL_TIME_FMT.format(Date()) }
        val out = StringBuilder(snapshot.size * 80 + 160)
        out.append("=== Kino 运行诊断日志 ===\n")
        val ver = appVersion
        if (ver.isNotEmpty()) {
            out.append("应用版本: ").append(ver).append('\n')
        }
        out.append("导出时间: ").append(nowStr)
            .append(" · 共 ").append(snapshot.size).append(" 条\n")
        if (includeDeviceInfo) {
            try {
                out.append("系统环境: Android ")
                    .append(android.os.Build.VERSION.RELEASE)
                    .append(" (API ")
                    .append(android.os.Build.VERSION.SDK_INT)
                    .append(")")
                try {
                    val buildCls = Class.forName("android.os.Build")
                    val mfg = buildCls.getField("MANUFACTURER").get(null)
                    val mdl = buildCls.getField("MODEL").get(null)
                    val abisObj = buildCls.getField("SUPPORTED_ABIS").get(null)
                    val abi =
                        if (abisObj is Array<*> && abisObj.isNotEmpty()) {
                            abisObj[0]?.toString() ?: ""
                        } else {
                            ""
                        }
                    if (mfg != null || mdl != null) {
                        out.append(" · ")
                            .append(mfg ?: "")
                            .append(' ')
                            .append(mdl ?: "")
                    }
                    if (abi.isNotEmpty()) {
                        out.append(" · ABI=").append(abi)
                    }
                } catch (_: Throwable) {
                }
                out.append("\n")
            } catch (_: Throwable) {
            }
            try {
                val rt = Runtime.getRuntime()
                val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
                val totalMb = rt.totalMemory() / (1024L * 1024L)
                val maxMb = rt.maxMemory() / (1024L * 1024L)
                val pct = if (maxMb > 0L) ((usedMb * 100L) / maxMb).toInt() else 0
                out.append("堆内存状态: ")
                    .append(usedMb)
                    .append(" / ")
                    .append(totalMb)
                    .append(" / ")
                    .append(maxMb)
                    .append(" MiB (")
                    .append(pct)
                    .append("%)\n")
            } catch (_: Throwable) {
            }
        }
        out.append("========================\n")
        for (i in snapshot.indices) {
            if (i > 0) out.append('\n')
            out.append(snapshot[i])
        }
        return out.toString()
    }

    @JvmStatic
    fun clear() {
        synchronized(ENTRIES) {
            ENTRIES.clear()
        }
    }
}
