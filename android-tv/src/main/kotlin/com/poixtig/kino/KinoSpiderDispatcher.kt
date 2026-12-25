// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.SpiderEngineKind
import com.poixtig.kino.core.SpiderRuntime
import com.poixtig.kino.emby.EmbyLibrary
import java.io.IOException

/**
 * Unified spider engine dispatcher and runtime bridge between [SourceController] and
 * [com.poixtig.kino.core.SpiderRuntime].
 *
 * Centralizes engine routing, QuickJS -> DRPy/WebView fallback, [QueuedSourceEngine] unwrapping,
 * engine kind classification, and lifecycle/init telemetry reporting.
 */
internal object KinoSpiderDispatcher {

    @JvmStatic
    fun unwrap(engine: SourceEngine?): SourceEngine? =
        if (engine is QueuedSourceEngine) engine.delegate else engine

    @JvmStatic
    fun classifyEngine(engine: SourceEngine?): SpiderEngineKind {
        return when (unwrap(engine)) {
            is EmbyEngine -> SpiderEngineKind.EMBY
            is AlistEngine -> SpiderEngineKind.ALIST
            is CatPawEngine -> SpiderEngineKind.CATPAW
            is HttpT4Engine -> SpiderEngineKind.HTTP_T4
            is JsonCmsEngine -> SpiderEngineKind.JSON_CMS
            is DrpyEngine -> SpiderEngineKind.DRPY
            is NativePythonEngine -> SpiderEngineKind.PYTHON
            is CspEngine -> SpiderEngineKind.CSP
            is JsEngine -> SpiderEngineKind.QUICKJS
            is WebViewJsEngine -> SpiderEngineKind.WEBVIEW_JS
            else -> SpiderEngineKind.UNKNOWN
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun createEngine(a: MainActivity, snapshot: Cms.Config?, s: Cms.Site): SourceEngine {
        val startMs = SpiderRuntime.nowMs()
        val api = s.api ?: ""
        val expCsp = a.prefs.getBoolean(Prefs.EXPERIMENTAL_CSP, true)
        var resolvedKind = SpiderEngineKind.UNKNOWN
        try {
            val raw: SourceEngine = when {
                api.startsWith(EmbyLibrary.PREFIX) -> {
                    resolvedKind = SpiderEngineKind.EMBY
                    EmbyEngine(a, s)
                }
                api.startsWith(AlistEngine.PREFIX) -> {
                    resolvedKind = SpiderEngineKind.ALIST
                    AlistEngine(a, s)
                }
                api.startsWith("catpaw://") -> {
                    resolvedKind = SpiderEngineKind.CATPAW
                    CatPawEngine(a, snapshot, s)
                }
                HttpT4Engine.eligible(s) -> {
                    resolvedKind = SpiderEngineKind.HTTP_T4
                    HttpT4Engine(s)
                }
                s.supported() -> {
                    resolvedKind = SpiderEngineKind.JSON_CMS
                    JsonCmsEngine(s)
                }
                expCsp && DrpyEngine.eligible(s) && snapshot != null -> {
                    resolvedKind = SpiderEngineKind.DRPY
                    DrpyEngine(a, snapshot, s)
                }
                expCsp && GuardEngine.eligible(s) && snapshot != null -> {
                    resolvedKind = SpiderEngineKind.GUARD
                    GuardEngine.open(a, snapshot, s) {
                        SourceController.ensureProxy(a, snapshot)
                        CspEngine(a.application, snapshot, s)
                    }
                }
                expCsp && NativePythonEngine.eligible(s) && snapshot != null -> {
                    resolvedKind = SpiderEngineKind.PYTHON
                    SourceController.ensureProxy(a, snapshot)
                    NativePythonEngine(a.application, snapshot, s)
                }
                expCsp && !JsEngine.eligible(s) && CspEngine.eligible(s) && snapshot != null -> {
                    resolvedKind = SpiderEngineKind.CSP
                    SourceController.ensureProxy(a, snapshot)
                    CspEngine(a.application, snapshot, s)
                }
                expCsp && JsEngine.eligible(s) && snapshot != null -> {
                    resolvedKind = SpiderEngineKind.QUICKJS
                    if (QuickJsNgRuntime.isEnabled(a.prefs) && QuickJsNgRuntime.isAvailable()) {
                        AppLog.i(
                            "SourceController",
                            "QuickJS-NG (${QuickJsNgRuntime.engineVersion()}) standby for ${s.key}; using CatVod JsEngine host bridge",
                        )
                    }
                    SourceController.ensureProxy(a, snapshot)
                    try {
                        JsEngine(a.application, snapshot, s)
                    } catch (rule: JsEngine.DrpyRuleDetected) {
                        resolvedKind = SpiderEngineKind.DRPY
                        DrpyEngine(a, snapshot, s, rule.source)
                    } catch (jsError: Throwable) {
                        if (a.prefs.getBoolean(Prefs.WEBVIEW_JS_FALLBACK, true) &&
                            WebViewJsEngine.shouldFallbackFromJsError(jsError)
                        ) {
                            AppLog.w(
                                "SourceController",
                                "QuickJS failed for ${s.key}, trying WebView JS fallback",
                                jsError
                            )
                            try {
                                resolvedKind = SpiderEngineKind.WEBVIEW_JS
                                WebViewJsEngine(a.application, snapshot, s)
                            } catch (_: Throwable) {
                                if (jsError is Exception) throw jsError
                                throw IOException(jsError.message, jsError)
                            }
                        } else {
                            if (jsError is Exception) throw jsError
                            throw IOException(jsError.message, jsError)
                        }
                    }
                }
                else -> throw IOException("来源需要尚未启用的扩展引擎")
            }
            val finalKind = classifyEngine(raw).let { if (it != SpiderEngineKind.UNKNOWN) it else resolvedKind }
            SpiderRuntime.recordInit(s.key, finalKind, SpiderRuntime.nowMs() - startMs, true, null)
            return raw
        } catch (err: Throwable) {
            SpiderRuntime.recordInit(s.key, resolvedKind, SpiderRuntime.nowMs() - startMs, false, err)
            throw err
        }
    }

    @JvmStatic
    fun wrapWithRuntime(siteKey: String?, raw: SourceEngine): QueuedSourceEngine {
        val kind = classifyEngine(raw)
        return QueuedSourceEngine(raw, siteKey.orEmpty(), kind)
    }
}
