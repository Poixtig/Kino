// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.source.KinoSourceHealthPolicySupport
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException
import javax.net.ssl.SSLException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max
import org.json.JSONArray
import org.json.JSONObject

/**
 * Concurrent Android TV source health verifier and cleanup coordinator shared by native TV
 * dialogs and the LAN companion console.
 */
internal object TvSourceHealthTools {
    const val STATUS_PENDING: String = "pending"
    const val STATUS_OK: String = "ok"
    const val STATUS_TIMEOUT: String = "timeout"
    const val STATUS_EMPTY: String = "empty"
    const val STATUS_FAIL: String = "fail"
    const val STATUS_UNSUPPORTED: String = "unsupported"

    const val SITE_VERIFY_TIMEOUT_MS: Long = 6000L
    const val SITE_RECHECK_TIMEOUT_MS: Long = 9000L
    private const val VERIFY_CONCURRENCY: Int = 4
    private const val RECHECK_CONCURRENCY: Int = 2
    private val HTTP_STATUS_REGEX = Regex("\\b(403|404|410|500|502|503|504)\\b")

    class VerifyItem(
        key: String?,
        siteId: String?,
        name: String?,
        group: String?,
    ) {
        @JvmField val key: String = key.orEmpty()
        @JvmField val siteId: String = siteId.orEmpty()
        @JvmField val name: String = name.orEmpty()
        @JvmField val group: String = group ?: SourcePicker.DEFAULT_GROUP
        @Volatile @JvmField var status: String = STATUS_PENDING
        @Volatile @JvmField var latencyMs: Long = -1L
        @Volatile @JvmField var detail: String? = ""

        fun copy(): VerifyItem = VerifyItem(key, siteId, name, group).also {
            it.status = status
            it.latencyMs = latencyMs
            it.detail = detail
        }

        fun toJson(): JSONObject = JSONObject().apply {
            try {
                put("key", key)
                put("siteId", siteId)
                put("name", name)
                put("group", group)
                put("status", status)
                put("latencyMs", latencyMs)
                put("detail", detail.orEmpty())
            } catch (_: Exception) {
            }
        }
    }

    class VerifySnapshot(
        @JvmField val runId: Int,
        @JvmField val running: Boolean,
        @JvmField val cancelled: Boolean,
        @JvmField val total: Int,
        @JvmField val checked: Int,
        @JvmField val okCount: Int,
        @JvmField val emptyCount: Int,
        @JvmField val failCount: Int,
        @JvmField val unsupportedCount: Int,
        @JvmField val startedAt: Long,
        @JvmField val finishedAt: Long,
        items: List<VerifyItem>,
        @JvmField val timeoutCount: Int = 0,
        @JvmField val recheckMode: Boolean = false,
        @JvmField val recheckTotal: Int = 0,
        @JvmField val recheckChecked: Int = 0,
        @JvmField val recheckRound: Int = 0,
    ) {
        @JvmField val items: List<VerifyItem> = Collections.unmodifiableList(items)

        fun toJson(): JSONObject = JSONObject().apply {
            try {
                put("runId", runId)
                put("running", running)
                put("cancelled", cancelled)
                put("total", total)
                put("checked", checked)
                put("okCount", okCount)
                put("timeoutCount", timeoutCount)
                put("emptyCount", emptyCount)
                put("failCount", failCount)
                put("unsupportedCount", unsupportedCount)
                put("recheckMode", recheckMode)
                put("recheckRound", recheckRound)
                put("startedAt", startedAt)
                put("finishedAt", finishedAt)
                val arr = JSONArray()
                for (entry in items) arr.put(entry.toJson())
                put("items", arr)
            } catch (_: Exception) {
            }
        }
    }

    class CacheStats(
        totalBytes: Long,
        fileCount: Int,
        posterBytes: Long,
        artworkBytes: Long,
        snapshotBytes: Long,
    ) {
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val fileCount: Int = max(0, fileCount)
        @JvmField val posterBytes: Long = max(0L, posterBytes)
        @JvmField val artworkBytes: Long = max(0L, artworkBytes)
        @JvmField val snapshotBytes: Long = max(0L, snapshotBytes)

        fun toJson(): JSONObject = JSONObject().apply {
            try {
                put("totalBytes", totalBytes)
                put("totalLabel", formatBytes(totalBytes))
                put("fileCount", fileCount)
                put("posterBytes", posterBytes)
                put("artworkBytes", artworkBytes)
                put("snapshotBytes", snapshotBytes)
            } catch (_: Exception) {
            }
        }
    }

    class CleanResult(
        @JvmField val removedCount: Int,
        @JvmField val remainingCount: Int,
        @JvmField val freedBytes: Long,
        message: String?,
    ) {
        @JvmField val message: String = message.orEmpty()
    }

    private val STATE_LOCK = Any()
    private val RUN_COUNTER = AtomicInteger(0)
    @Volatile private var activeRunId = 0
    @Volatile private var verifyRunning = false
    @Volatile private var verifyCancelled = false
    @Volatile private var verifyStartedAt = 0L
    @Volatile private var verifyFinishedAt = 0L
    @Volatile private var verifyRecheckMode = false
    @Volatile private var verifyRecheckTotal = 0
    @Volatile private var verifyRecheckChecked = 0
    @Volatile private var verifyRecheckRound = 0
    private val VERIFY_ITEMS = ArrayList<VerifyItem>()
    private val LAST_BY_KEY = ConcurrentHashMap<String, VerifyItem>()

    private val COORDINATOR_POOL: ExecutorService by lazy { KinoExecutors.newBoundedPool("kino-verify-coord", 1, 30L) }
    private val WORKER_POOL: ExecutorService by lazy { KinoExecutors.newBoundedPool("kino-verify-worker", VERIFY_CONCURRENCY, 30L) }
    private val PROBE_POOL: ExecutorService by lazy { KinoExecutors.newBoundedPool("kino-verify-probe", VERIFY_CONCURRENCY * 2, 30L) }

    @JvmStatic
    fun formatBytes(bytes: Long): String = KinoSourceHealthPolicySupport.formatBytes(bytes)

    @JvmStatic
    fun snapshot(): VerifySnapshot = synchronized(STATE_LOCK) {
        var ok = 0
        var timeout = 0
        var empty = 0
        var fail = 0
        var unsupported = 0
        var checked = 0
        val copied = ArrayList<VerifyItem>(VERIFY_ITEMS.size)
        for (entry in VERIFY_ITEMS) {
            val snap = entry.copy()
            copied.add(snap)
            if (snap.status != STATUS_PENDING) checked++
            when (snap.status) {
                STATUS_OK -> ok++
                STATUS_TIMEOUT -> timeout++
                STATUS_EMPTY -> empty++
                STATUS_FAIL -> fail++
                STATUS_UNSUPPORTED -> unsupported++
            }
        }
        VerifySnapshot(
            activeRunId,
            verifyRunning,
            verifyCancelled,
            copied.size,
            checked,
            ok,
            empty,
            fail,
            unsupported,
            verifyStartedAt,
            verifyFinishedAt,
            copied,
            timeoutCount = timeout,
            recheckMode = verifyRecheckMode,
            recheckTotal = verifyRecheckTotal,
            recheckChecked = verifyRecheckChecked,
            recheckRound = verifyRecheckRound,
        )
    }

    @JvmStatic
    fun cancelVerify() {
        synchronized(STATE_LOCK) {
            if (!verifyRunning) return
            verifyCancelled = true
            verifyRunning = false
            verifyFinishedAt = System.currentTimeMillis()
            activeRunId = RUN_COUNTER.incrementAndGet()
        }
    }

    @JvmStatic
    fun startVerify(a: MainActivity?, onProgress: Runnable?): VerifySnapshot {
        val cfg = a?.config ?: return snapshot()
        val sites = cfg.sites ?: return snapshot()
        val siteList = ArrayList<Cms.Site>(sites)
        val runId = RUN_COUNTER.incrementAndGet()
        val items = ArrayList<VerifyItem>(siteList.size)
        for (s in siteList) {
            if (s != null) items.add(VerifyItem(s.key, s.siteId(), s.name, SourcePicker.siteGroup(s)))
        }
        synchronized(STATE_LOCK) {
            activeRunId = runId
            verifyRunning = items.isNotEmpty()
            verifyCancelled = false
            verifyStartedAt = System.currentTimeMillis()
            verifyFinishedAt = if (verifyRunning) 0L else verifyStartedAt
            verifyRecheckMode = false
            verifyRecheckTotal = 0
            verifyRecheckChecked = 0
            verifyRecheckRound = 0
            VERIFY_ITEMS.clear()
            VERIFY_ITEMS.addAll(items)
            LAST_BY_KEY.clear()
        }
        if (items.isEmpty()) {
            onProgress?.run()
            return snapshot()
        }

        val searchCtx = TvSearchContext(cfg, a.privateMode, a.engineEpoch)
        COORDINATOR_POOL.execute {
            val futures = ArrayList<Future<*>>(items.size)
            var idx = 0
            for (site in siteList) {
                if (site == null) continue
                val item = items[idx++]
                futures.add(
                    WORKER_POOL.submit {
                        if (activeRunId != runId) return@submit
                        runSiteProbe(a, cfg, searchCtx, site, item, runId, SITE_VERIFY_TIMEOUT_MS, false)
                        if (activeRunId == runId) {
                            LAST_BY_KEY[item.key] = item.copy()
                            notifyProgressSafe(onProgress)
                        }
                    },
                )
            }
            for (f in futures) {
                try {
                    f.get(SITE_VERIFY_TIMEOUT_MS + 2500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                    f.cancel(true)
                }
            }
            synchronized(STATE_LOCK) {
                if (activeRunId == runId) {
                    verifyRunning = false
                    verifyFinishedAt = System.currentTimeMillis()
                }
            }
            notifyProgressSafe(onProgress)
        }
        return snapshot()
    }

    private fun notifyProgressSafe(callback: Runnable?) {
        if (callback == null) return
        try {
            callback.run()
        } catch (_: Throwable) {
        }
    }

    /**
     * Re-verifies only abnormal sources (TIMEOUT / FAIL / EMPTY) using reduced concurrency (2)
     * and a relaxed 9s timeout so transient network congestion does not cause false positives.
     */
    @JvmStatic
    fun recheckAbnormal(a: MainActivity?, onProgress: Runnable?): VerifySnapshot {
        val cfg = a?.config ?: return snapshot()
        val sites = cfg.sites ?: return snapshot()
        val siteByKey = HashMap<String, Cms.Site>(sites.size)
        for (s in sites) {
            if (s != null) siteByKey[s.key] = s
        }
        val targets = ArrayList<Pair<Cms.Site, VerifyItem>>()
        val runId = RUN_COUNTER.incrementAndGet()
        synchronized(STATE_LOCK) {
            for (entry in VERIFY_ITEMS) {
                if (entry.status == STATUS_TIMEOUT || entry.status == STATUS_FAIL || entry.status == STATUS_EMPTY) {
                    val site = siteByKey[entry.key] ?: continue
                    targets.add(site to entry)
                }
            }
            if (targets.isEmpty()) {
                return snapshot()
            }
            activeRunId = runId
            verifyRunning = true
            verifyCancelled = false
            verifyStartedAt = System.currentTimeMillis()
            verifyFinishedAt = 0L
            verifyRecheckMode = true
            verifyRecheckTotal = targets.size
            verifyRecheckChecked = 0
            verifyRecheckRound += 1
            for ((_, item) in targets) {
                item.status = STATUS_PENDING
                item.detail = "复核中…"
            }
        }
        notifyProgressSafe(onProgress)
        val searchCtx = TvSearchContext(cfg, a.privateMode, a.engineEpoch)
        val recheckDone = AtomicInteger(0)
        COORDINATOR_POOL.execute {
            val sem = java.util.concurrent.Semaphore(RECHECK_CONCURRENCY)
            val futures = ArrayList<Future<*>>(targets.size)
            for ((site, item) in targets) {
                futures.add(
                    WORKER_POOL.submit {
                        if (activeRunId != runId) return@submit
                        sem.acquire()
                        try {
                            if (activeRunId != runId) return@submit
                            runSiteProbe(a, cfg, searchCtx, site, item, runId, SITE_RECHECK_TIMEOUT_MS, true)
                            if (activeRunId == runId) {
                                verifyRecheckChecked = recheckDone.incrementAndGet()
                                LAST_BY_KEY[item.key] = item.copy()
                                notifyProgressSafe(onProgress)
                            }
                        } finally {
                            sem.release()
                        }
                    },
                )
            }
            for (f in futures) {
                try {
                    f.get(SITE_RECHECK_TIMEOUT_MS + 3500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                    f.cancel(true)
                }
            }
            synchronized(STATE_LOCK) {
                if (activeRunId == runId) {
                    verifyRunning = false
                    verifyFinishedAt = System.currentTimeMillis()
                }
            }
            notifyProgressSafe(onProgress)
        }
        return snapshot()
    }

    private fun isTimeoutError(err: Throwable?): Boolean {
        var cur: Throwable? = err
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is TimeoutException || cur is SocketTimeoutException || cur is InterruptedIOException) {
                return true
            }
            val msg = cur.message.orEmpty().lowercase(Locale.ROOT)
            if (msg.contains("timed out") || msg.contains("timeout") || msg.contains("超时")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun conciseErrorReason(err: Throwable?): String {
        val root = err?.cause ?: err
        val raw = SourceController.message(root).orEmpty().ifBlank { root?.message.orEmpty() }
        val lower = raw.lowercase(Locale.ROOT)
        return when {
            root is UnknownHostException || lower.contains("unable to resolve host") || lower.contains("nodename") -> "域名解析失败"
            root is ConnectException || lower.contains("failed to connect") || lower.contains("connection refused") -> "连接被拒"
            root is SSLException || lower.contains("ssl") || lower.contains("certificate") -> "证书/TLS 异常"
            HTTP_STATUS_REGEX.containsMatchIn(raw) -> {
                val code = HTTP_STATUS_REGEX.find(raw)?.value ?: "异常"
                "HTTP $code"
            }
            lower.contains("json") || lower.contains("syntax") || lower.contains("parse") -> "返回解析失败"
            raw.isNotBlank() -> if (raw.length > 28) "${raw.substring(0, 28)}…" else raw
            else -> "连接或解析失败"
        }
    }

    private fun runSiteProbe(
        a: MainActivity,
        cfg: Cms.Config,
        ctx: TvSearchContext,
        site: Cms.Site,
        item: VerifyItem,
        runId: Int,
        timeoutMs: Long,
        isRecheck: Boolean,
    ) {
        if (activeRunId != runId) return
        if (!SourceController.available(a, cfg, site)) {
            item.status = STATUS_UNSUPPORTED
            item.latencyMs = 0L
            item.detail = SourceController.siteSupportSummary(a, cfg, site)
            return
        }
        val t0 = System.nanoTime()
        val probe = PROBE_POOL.submit<Array<String>> {
            val eng = SourceController.engine(a, site, ctx)
            val raw = eng.home()
            if (!raw.isNullOrBlank()) {
                val cats = try { Cms.categories(raw)?.size ?: 0 } catch (_: Throwable) { 0 }
                val vods = try { Cms.listing(raw)?.videos?.size ?: 0 } catch (_: Throwable) { 0 }
                if (cats > 0 || vods > 0) {
                    return@submit arrayOf(STATUS_OK, "分类 $cats · 影片 $vods")
                }
            }
            // Stage 2: Search-only spider rescue (netdisk/magnet/PanSou sites often have empty home())
            if (site.searchable) {
                val searchRaw = try { eng.search("庆余年", 1) } catch (_: Throwable) { "" }
                if (!searchRaw.isNullOrBlank()) {
                    val hits = try { Cms.listing(searchRaw)?.videos?.size ?: 0 } catch (_: Throwable) { 0 }
                    if (hits > 0) {
                        return@submit arrayOf(STATUS_OK, "搜索可用 · 命中 $hits")
                    }
                }
            }
            if (raw.isNullOrBlank()) arrayOf(STATUS_EMPTY, "接口返回为空")
            else arrayOf(STATUS_EMPTY, "无分类与片单")
        }
        try {
            val res = probe.get(timeoutMs, TimeUnit.MILLISECONDS)
            item.status = res[0]
            item.latencyMs = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
            item.detail = res[1]
        } catch (err: Throwable) {
            probe.cancel(true)
            val elapsed = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
            if (isTimeoutError(err)) {
                item.status = STATUS_TIMEOUT
                item.latencyMs = timeoutMs
                val sec = timeoutMs / 1000L
                item.detail = if (isRecheck) "复核仍超时 (>${sec}s)" else "响应超时 (>${sec}s)"
            } else {
                item.status = STATUS_FAIL
                item.latencyMs = elapsed
                item.detail = conciseErrorReason(err)
            }
        }
    }

    @JvmStatic
    fun collectCleanableSiteKeys(
        a: MainActivity?,
        includeEmpty: Boolean,
        includeUnsupported: Boolean,
    ): List<String> = KinoSourceHealthPolicySupport.collectCleanableSiteKeys(
        a,
        snapshot(),
        includeEmpty,
        includeUnsupported,
    )

    @JvmStatic
    fun cleanFailedSites(
        a: MainActivity?,
        includeEmpty: Boolean,
        includeUnsupported: Boolean,
    ): CleanResult {
        val cfg = a?.config ?: return CleanResult(0, 0, 0L, "当前未加载片源配置")
        val keys = collectCleanableSiteKeys(a, includeEmpty, includeUnsupported)
        if (keys.isEmpty()) {
            return CleanResult(0, cfg.sites.size, 0L, "未发现可清理的失效/不可用线路（可先执行一键核验）")
        }
        val removed = SourcePicker.removeSitesProgrammatic(a, keys)
        val remaining = a.config?.sites?.size ?: 0
        return CleanResult(removed, remaining, 0L, "已清理 $removed 条失效线路，剩余 $remaining 条（可在管理线路中恢复）")
    }

    @JvmStatic
    fun measureCacheStats(context: Context?): CacheStats {
        val r = TvCacheManager.measure(context)
        return CacheStats(r.totalBytes, r.fileCount, r.posterBytes, r.artworkBytes, r.snapshotBytes)
    }

    @JvmStatic
    fun cleanAllCaches(a: MainActivity): CleanResult {
        val out = TvCacheManager.cleanManual(a, TvCacheManager.CATEGORY_ALL)
        return CleanResult(out.deletedFiles, 0, out.freedBytes, out.message)
    }

    @JvmStatic
    fun showVerifyDialog(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val sites = a.config?.sites
        if (sites.isNullOrEmpty()) {
            a.toast("当前暂无可核验的线路")
            return
        }
        fun toUiSnapshot(): com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyUiSnapshot {
            val s = snapshot()
            val rows = ArrayList<com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyRowUi>(s.items.size)
            for (it in s.items) {
                if (it.status == STATUS_PENDING) continue
                val (badge, tone) = when (it.status) {
                    STATUS_OK -> "${it.latencyMs}ms" to 0
                    STATUS_TIMEOUT -> "超时" to 4
                    STATUS_EMPTY -> "空数据" to 1
                    STATUS_UNSUPPORTED -> "不支持" to 2
                    else -> "失效" to 3
                }
                rows.add(
                    com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyRowUi(
                        key = it.key,
                        name = it.name,
                        detail = it.detail.orEmpty(),
                        badge = badge,
                        tone = tone,
                    ),
                )
            }
            return com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyUiSnapshot(
                running = s.running,
                recheckMode = s.recheckMode,
                recheckRound = s.recheckRound,
                total = if (s.recheckMode && s.recheckTotal > 0) s.recheckTotal else s.total,
                checked = if (s.recheckMode && s.recheckTotal > 0) s.recheckChecked else s.checked,
                totalSites = s.total,
                okCount = s.okCount,
                timeoutCount = s.timeoutCount,
                emptyCount = s.emptyCount,
                failCount = s.failCount,
                unsupportedCount = s.unsupportedCount,
                rows = rows,
            )
        }

        val uiState = androidx.compose.runtime.mutableStateOf(toUiSnapshot())
        var dlgRef: android.app.Dialog? = null
        val pushProgress = Runnable {
            a.ui?.post {
                val d = dlgRef
                if (!a.isFinishing && !a.isDestroyed && d != null && d.isShowing) {
                    uiState.value = toUiSnapshot()
                }
            }
        }
        val dlg = com.poixtig.kino.compose.KinoComposeOpsToolModals.showSourceVerifyModal(
            a = a,
            state = uiState,
            onRecheckAbnormal = {
                val cur = snapshot()
                if (cur.running) {
                    a.toast("正在核验中，请稍候")
                } else if (cur.timeoutCount + cur.failCount + cur.emptyCount <= 0) {
                    a.toast("当前没有需要复核的异常线路")
                } else {
                    recheckAbnormal(a, pushProgress)
                    uiState.value = toUiSnapshot()
                }
            },
            onCleanFailed = {
                cancelVerify()
                a.toast(cleanFailedSites(a, false, true).message)
                onChanged?.run()
            },
            onOpenRemoteHealth = {
                TvRemoteConfigDialog.show(a, onChanged, "health")
            },
            onDismissed = { handedOff ->
                if (!handedOff) {
                    cancelVerify()
                    onChanged?.run()
                }
            },
        )
        dlgRef = dlg
        startVerify(a, pushProgress)
    }

    @JvmStatic
    fun showCleanDialog(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val stats = measureCacheStats(a)
        val cleanable = collectCleanableSiteKeys(a, false, true).size
        val actions = arrayOf(
            "清理失效与不可用线路（当前可清理 $cleanable 条）",
            "立即清理全部缓存（${formatBytes(stats.totalBytes)}）",
            "缓存管理：设置自动清理与缓存上限（${TvCacheManager.limitLabel(TvCacheManager.getCacheLimitMb(a))} · ${TvCacheManager.autoModeLabel(TvCacheManager.getAutoMode(a))}）",
            "清空全站搜索历史记录",
            "打开手机扫码全能配置控制台（支持勾选清理）",
        )
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("一键清理")
            .setMessage("清理失效线路不会删除订阅文件，后续可在「管理线路 → 恢复已删除的线路」随时找回。")
            .setItems(actions) { _, idx ->
                when (idx) {
                    0 -> {
                        a.toast(cleanFailedSites(a, false, true).message)
                        onChanged?.run()
                    }
                    1 -> a.worker.execute {
                        val res = cleanAllCaches(a)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed) return@post
                            a.toast(res.message)
                            onChanged?.run()
                        }
                    }
                    2 -> TvCacheManager.showDialog(a, onChanged)
                    3 -> {
                        a.prefs?.edit()?.remove(Prefs.GLOBAL_SEARCH_HISTORY)?.apply()
                        a.toast("已清空搜索历史记录")
                        onChanged?.run()
                    }
                    else -> TvRemoteConfigDialog.show(a, onChanged)
                }
            }
            .setNegativeButton("返回", null)
            .show()
    }
}
