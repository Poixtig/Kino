// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import com.dokar.quickjs.QuickJs
import com.poixtig.kino.core.SpiderEngineKind
import com.poixtig.kino.core.SpiderOp
import com.poixtig.kino.core.SpiderRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicReference

/**
 * Opt-in QuickJS-NG second JS engine backend (`io.github.dokar3:quickjs-kt-android`).
 *
 * Runs alongside the default legacy QuickJS wrapper (`libquickjs-android-wrapper.so`) with
 * zero `.so` filename collision (`libquickjs.so`, 16 KB page-aligned on arm64-v8a).
 * Gated behind [Prefs.QUICKJS_NG_BACKEND] (default `false`) so existing CatVod/DRPy spiders
 * and `//bb` QuickJS bytecode keep full compatibility while ES2023+ scripts and probes can
 * opt into QuickJS-NG with built-in native evaluation timeouts and memory caps.
 */
object QuickJsNgRuntime {
    private const val DEFAULT_TIMEOUT_MS: Long = 15_000L
    private const val DEFAULT_MEMORY_LIMIT_BYTES: Long = 64L * 1024L * 1024L
    private val cachedVersion = AtomicReference<String?>(null)

    @JvmStatic
    fun isEnabled(prefs: SharedPreferences?): Boolean =
        prefs?.getBoolean(Prefs.QUICKJS_NG_BACKEND, false) == true

    @JvmStatic
    fun engineVersion(): String {
        cachedVersion.get()?.let { return it }
        val resolved = try {
            QuickJs.create(Dispatchers.IO).use { qjs ->
                qjs.version.ifBlank { "quickjs-ng" }
            }
        } catch (_: Throwable) {
            "unavailable"
        }
        cachedVersion.compareAndSet(null, resolved)
        return cachedVersion.get() ?: resolved
    }

    @JvmStatic
    fun isAvailable(): Boolean = engineVersion() != "unavailable"

    @JvmStatic
    fun shouldPreferForSource(prefs: SharedPreferences?, source: String?): Boolean {
        if (!isEnabled(prefs)) return false
        if (!isAvailable()) return false
        if (source != null && JsEngine.isQuickJsBytecode(source)) return false
        return true
    }

    @JvmStatic
    @JvmOverloads
    fun evaluateScript(
        code: String,
        filename: String = "eval.js",
        asModule: Boolean = false,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
        memoryLimitBytes: Long = DEFAULT_MEMORY_LIMIT_BYTES,
        modules: Map<String, String> = emptyMap(),
        siteKey: String? = null,
    ): String? {
        val startMs = SpiderRuntime.nowMs()
        return try {
            val result: Any? = QuickJs.create(Dispatchers.IO).use { qjs ->
                qjs.memoryLimit = memoryLimitBytes.coerceAtLeast(8L * 1024L * 1024L)
                qjs.evaluationTimeoutMillis = timeoutMs.coerceAtLeast(1_000L)
                for ((modName, modCode) in modules) {
                    qjs.addModule(modName, modCode)
                }
                runBlocking {
                    qjs.evaluate<Any?>(code, filename, asModule)
                }
            }
            SpiderRuntime.recordCall(
                siteKey = siteKey,
                kind = SpiderEngineKind.QUICKJS_NG,
                op = SpiderOp.ACTION,
                elapsedMs = SpiderRuntime.nowMs() - startMs,
                success = true,
                error = null,
            )
            result?.toString()
        } catch (err: Throwable) {
            SpiderRuntime.recordCall(
                siteKey = siteKey,
                kind = SpiderEngineKind.QUICKJS_NG,
                op = SpiderOp.ACTION,
                elapsedMs = SpiderRuntime.nowMs() - startMs,
                success = false,
                error = err,
            )
            throw err
        }
    }
}
