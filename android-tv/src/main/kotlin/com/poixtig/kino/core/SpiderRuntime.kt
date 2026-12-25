// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.serialization.Serializable
import android.os.SystemClock
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Canonical classification of every spider/source engine runtime supported by Kino.
 * Lives in `core/` with zero dependency on Android UI or root-package classes.
 */
@Serializable
enum class SpiderEngineKind(
    val code: String,
    val label: String,
    val requiresLocalProxy: Boolean,
    val isExternalRuntime: Boolean,
) {
    EMBY("emby", "Emby", false, false),
    ALIST("alist", "AList", false, false),
    CATPAW("catpaw", "CatPaw", false, false),
    HTTP_T4("t4", "HTTP T4", false, false),
    JSON_CMS("cms", "JSON CMS", false, false),
    DRPY("drpy", "DRPy", false, true),
    GUARD("guard", "Guard CSP", true, true),
    PYTHON("python", "Native Python", true, true),
    CSP("csp", "CSP JAR", true, true),
    QUICKJS("quickjs", "QuickJS", true, true),
    QUICKJS_NG("quickjs_ng", "QuickJS-NG", true, true),
    WEBVIEW_JS("webview_js", "WebView JS", true, true),
    UNKNOWN("unknown", "Unknown", false, false),
}

/** Standard lifecycle and data-plane operations executed through a spider engine. */
@Serializable
enum class SpiderOp(val code: String) {
    INIT("init"),
    HOME("home"),
    HOME_VIDEOS("home_videos"),
    CATEGORY("category"),
    DETAIL("detail"),
    SEARCH("search"),
    PLAYER("player"),
    LIVE_CONTENT("live_content"),
    ACTION("action"),
    DETAIL_ACTION("detail_action"),
    CLOSE("close"),
}

/** Recent spider failure record kept in a bounded ring buffer for diagnostics. */
@Serializable
data class SpiderFailureEvent(
    val timestampMs: Long,
    val siteKey: String,
    val kind: SpiderEngineKind,
    val op: SpiderOp,
    val elapsedMs: Long,
    val errorClass: String,
    val errorMessage: String,
)

/** Per-site runtime telemetry snapshot. */
@Serializable
data class SpiderSiteMetrics(
    val siteKey: String,
    val kind: SpiderEngineKind,
    val calls: Long,
    val failures: Long,
    val slowCalls: Long,
    val avgElapsedMs: Long,
    val maxElapsedMs: Long,
    val lastError: String,
)

/** Point-in-time snapshot of the unified spider runtime. */
@Serializable
data class SpiderRuntimeSnapshot(
    val activeEngines: Int,
    val activeByKind: Map<SpiderEngineKind, Int>,
    val totalInits: Long,
    val initFailures: Long,
    val totalCalls: Long,
    val callFailures: Long,
    val slowCalls: Long,
    val lruEvictions: Long,
    val wedgedEvictions: Long,
    val epochResets: Long,
    val recentFailures: List<SpiderFailureEvent>,
    val topSites: List<SpiderSiteMetrics>,
)

/**
 * Unified runtime telemetry, lifecycle registry, slow-call observer, and diagnostic reporter
 * shared across all Kino spider engines (CSP, QuickJS, DRPy, WebView JS, Native Python,
 * Guard, CatPaw, AList, Emby, HTTP T4, and JSON CMS).
 */
object SpiderRuntime {
    const val SLOW_CALL_THRESHOLD_MS: Long = 3_000L
    private const val MAX_RECENT_FAILURES: Int = 24
    private const val MAX_TRACKED_SITES: Int = 96

    private class MutableSiteCounter(
        @Volatile var kind: SpiderEngineKind,
    ) {
        val calls = AtomicLong(0L)
        val failures = AtomicLong(0L)
        val slowCalls = AtomicLong(0L)
        val totalElapsedMs = AtomicLong(0L)
        val maxElapsedMs = AtomicLong(0L)

        @Volatile
        var lastError: String = ""

        fun record(nextKind: SpiderEngineKind, elapsedMs: Long, success: Boolean, err: String) {
            if (nextKind != SpiderEngineKind.UNKNOWN) kind = nextKind
            calls.incrementAndGet()
            val clamped = if (elapsedMs < 0L) 0L else elapsedMs
            totalElapsedMs.addAndGet(clamped)
            var prevMax = maxElapsedMs.get()
            while (clamped > prevMax && !maxElapsedMs.compareAndSet(prevMax, clamped)) {
                prevMax = maxElapsedMs.get()
            }
            if (clamped >= SLOW_CALL_THRESHOLD_MS) {
                slowCalls.incrementAndGet()
            }
            if (!success) {
                failures.incrementAndGet()
                lastError = err
            }
        }
    }

    private val activeEngines = ConcurrentHashMap<String, SpiderEngineKind>()
    private val siteCounters = ConcurrentHashMap<String, MutableSiteCounter>()
    private val recentFailuresLock = Any()
    private val recentFailures = ArrayDeque<SpiderFailureEvent>(MAX_RECENT_FAILURES)

    private val totalInits = AtomicLong(0L)
    private val initFailures = AtomicLong(0L)
    private val totalCalls = AtomicLong(0L)
    private val callFailures = AtomicLong(0L)
    private val slowCalls = AtomicLong(0L)
    private val lruEvictions = AtomicLong(0L)
    private val wedgedEvictions = AtomicLong(0L)
    private val epochResets = AtomicLong(0L)

    @JvmStatic
    fun nowMs(): Long = SystemClock.elapsedRealtime()

    @JvmStatic
    fun registerActiveEngine(siteKey: String?, kind: SpiderEngineKind) {
        val key = siteKey?.trim().orEmpty()
        if (key.isEmpty()) return
        activeEngines[key] = kind
    }

    @JvmStatic
    fun unregisterActiveEngine(siteKey: String?) {
        val key = siteKey?.trim().orEmpty()
        if (key.isEmpty()) return
        activeEngines.remove(key)
    }

    @JvmStatic
    fun recordInit(
        siteKey: String?,
        kind: SpiderEngineKind,
        elapsedMs: Long,
        success: Boolean,
        error: Throwable? = null,
    ) {
        totalInits.incrementAndGet()
        if (!success) {
            initFailures.incrementAndGet()
            appendFailure(siteKey, kind, SpiderOp.INIT, elapsedMs, error)
        } else {
            registerActiveEngine(siteKey, kind)
        }
    }

    @JvmStatic
    fun recordCall(
        siteKey: String?,
        kind: SpiderEngineKind,
        op: SpiderOp,
        elapsedMs: Long,
        success: Boolean,
        error: Throwable? = null,
    ) {
        totalCalls.incrementAndGet()
        val clamped = if (elapsedMs < 0L) 0L else elapsedMs
        if (clamped >= SLOW_CALL_THRESHOLD_MS) {
            slowCalls.incrementAndGet()
        }
        val errSummary = if (success) "" else summarizeError(error)
        if (!success) {
            callFailures.incrementAndGet()
            appendFailure(siteKey, kind, op, clamped, error)
        }
        val key = siteKey?.trim().orEmpty()
        if (key.isNotEmpty()) {
            if (siteCounters.size >= MAX_TRACKED_SITES && !siteCounters.containsKey(key)) {
                trimLowestTrafficCounter()
            }
            val counter = siteCounters[key] ?: run {
                val created = MutableSiteCounter(kind)
                siteCounters.putIfAbsent(key, created) ?: created
            }
            counter.record(kind, clamped, success, errSummary)
        }
    }

    @JvmStatic
    fun recordEviction(siteKey: String?, reason: String) {
        unregisterActiveEngine(siteKey)
        when (reason) {
            "wedged" -> wedgedEvictions.incrementAndGet()
            "lru" -> lruEvictions.incrementAndGet()
        }
    }

    @JvmStatic
    fun resetForEpoch() {
        epochResets.incrementAndGet()
        activeEngines.clear()
    }

    @JvmStatic
    fun snapshot(): SpiderRuntimeSnapshot {
        val byKind = LinkedHashMap<SpiderEngineKind, Int>()
        for (k in activeEngines.values) {
            byKind[k] = (byKind[k] ?: 0) + 1
        }
        val failuresCopy = synchronized(recentFailuresLock) {
            ArrayList(recentFailures)
        }
        val top = siteCounters.entries
            .map { (k, c) ->
                val calls = c.calls.get()
                val avg = if (calls > 0L) c.totalElapsedMs.get() / calls else 0L
                SpiderSiteMetrics(
                    siteKey = k,
                    kind = c.kind,
                    calls = calls,
                    failures = c.failures.get(),
                    slowCalls = c.slowCalls.get(),
                    avgElapsedMs = avg,
                    maxElapsedMs = c.maxElapsedMs.get(),
                    lastError = c.lastError,
                )
            }
            .sortedByDescending { it.calls }
            .take(12)
        return SpiderRuntimeSnapshot(
            activeEngines = activeEngines.size,
            activeByKind = byKind,
            totalInits = totalInits.get(),
            initFailures = initFailures.get(),
            totalCalls = totalCalls.get(),
            callFailures = callFailures.get(),
            slowCalls = slowCalls.get(),
            lruEvictions = lruEvictions.get(),
            wedgedEvictions = wedgedEvictions.get(),
            epochResets = epochResets.get(),
            recentFailures = failuresCopy,
            topSites = top,
        )
    }

    @JvmStatic
    @JvmOverloads
    fun snapshotJson(pretty: Boolean = false): String =
        KinoSerialization.encodeToString(SpiderRuntimeSnapshot.serializer(), snapshot(), pretty)

    @JvmStatic
    fun formatDiagnosticSummary(): String {
        val snap = snapshot()
        val sb = StringBuilder(256)
        sb.append("active=").append(snap.activeEngines)
        if (snap.activeByKind.isNotEmpty()) {
            sb.append(" [")
            var first = true
            for ((k, v) in snap.activeByKind) {
                if (!first) sb.append(", ")
                sb.append(k.code).append(':').append(v)
                first = false
            }
            sb.append(']')
        }
        sb.append(" inits=").append(snap.totalInits)
            .append(" (fail=").append(snap.initFailures).append(')')
            .append(" calls=").append(snap.totalCalls)
            .append(" (fail=").append(snap.callFailures)
            .append(", slow=").append(snap.slowCalls).append(')')
            .append(" evict(lru=").append(snap.lruEvictions)
            .append(", wedged=").append(snap.wedgedEvictions)
            .append(", resets=").append(snap.epochResets).append(')')
        return sb.toString()
    }

    private fun appendFailure(
        siteKey: String?,
        kind: SpiderEngineKind,
        op: SpiderOp,
        elapsedMs: Long,
        error: Throwable?,
    ) {
        val ev = SpiderFailureEvent(
            timestampMs = System.currentTimeMillis(),
            siteKey = siteKey?.trim().orEmpty(),
            kind = kind,
            op = op,
            elapsedMs = if (elapsedMs < 0L) 0L else elapsedMs,
            errorClass = error?.javaClass?.simpleName ?: "UnknownError",
            errorMessage = summarizeError(error),
        )
        synchronized(recentFailuresLock) {
            if (recentFailures.size >= MAX_RECENT_FAILURES) {
                recentFailures.removeFirst()
            }
            recentFailures.addLast(ev)
        }
    }

    private fun summarizeError(error: Throwable?): String {
        if (error == null) return ""
        val msg = error.message?.trim().orEmpty()
        val raw = if (msg.isEmpty()) error.javaClass.simpleName else "${error.javaClass.simpleName}: $msg"
        return if (raw.length > 160) raw.substring(0, 160) else raw
    }

    private fun trimLowestTrafficCounter() {
        var minKey: String? = null
        var minCalls = Long.MAX_VALUE
        for ((k, v) in siteCounters) {
            val c = v.calls.get()
            if (c < minCalls) {
                minCalls = c
                minKey = k
            }
        }
        if (minKey != null) {
            siteCounters.remove(minKey)
        }
    }
}
