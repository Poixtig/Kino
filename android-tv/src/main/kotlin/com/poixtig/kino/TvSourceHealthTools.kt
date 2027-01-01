// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.source.KinoSourceHealthPolicySupport
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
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
    const val STATUS_EMPTY: String = "empty"
    const val STATUS_FAIL: String = "fail"
    const val STATUS_UNSUPPORTED: String = "unsupported"

    const val SITE_VERIFY_TIMEOUT_MS: Long = 5000L
    private const val VERIFY_CONCURRENCY: Int = 4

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
                put("emptyCount", emptyCount)
                put("failCount", failCount)
                put("unsupportedCount", unsupportedCount)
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
                        runSiteProbe(a, cfg, searchCtx, site, item, runId)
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

    private fun runSiteProbe(
        a: MainActivity,
        cfg: Cms.Config,
        ctx: TvSearchContext,
        site: Cms.Site,
        item: VerifyItem,
        runId: Int,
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
            val raw = SourceController.engine(a, site, ctx).home()
            if (raw.isNullOrBlank()) return@submit arrayOf(STATUS_EMPTY, "返回为空")
            val cats = try { Cms.categories(raw)?.size ?: 0 } catch (_: Throwable) { 0 }
            val vods = try { Cms.listing(raw)?.videos?.size ?: 0 } catch (_: Throwable) { 0 }
            if (cats > 0 || vods > 0) arrayOf(STATUS_OK, "分类 $cats · 影片 $vods")
            else arrayOf(STATUS_EMPTY, "无分类与片单")
        }
        try {
            val res = probe.get(SITE_VERIFY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            item.status = res[0]
            item.latencyMs = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
            item.detail = res[1]
        } catch (_: TimeoutException) {
            probe.cancel(true)
            item.status = STATUS_FAIL
            item.latencyMs = SITE_VERIFY_TIMEOUT_MS
            item.detail = "请求超时 (>${SITE_VERIFY_TIMEOUT_MS / 1000L}s)"
        } catch (err: Throwable) {
            probe.cancel(true)
            val root = err.cause ?: err
            var msg = SourceController.message(root).orEmpty().ifBlank { "连接或解析失败" }
            if (msg.length > 64) msg = "${msg.substring(0, 64)}…"
            item.status = STATUS_FAIL
            item.latencyMs = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0))
            item.detail = msg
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
                    STATUS_EMPTY -> "空内容" to 1
                    STATUS_UNSUPPORTED -> "暂不支持" to 2
                    else -> "失效" to 3
                }
                rows.add(
                    com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyRowUi(
                        key = it.key,
                        name = it.name,
                        badge = badge,
                        tone = tone,
                    ),
                )
            }
            return com.poixtig.kino.compose.KinoComposeOpsToolModals.VerifyUiSnapshot(
                running = s.running,
                total = s.total,
                checked = s.checked,
                okCount = s.okCount,
                emptyCount = s.emptyCount,
                failCount = s.failCount,
                unsupportedCount = s.unsupportedCount,
                rows = rows,
            )
        }

        val uiState = androidx.compose.runtime.mutableStateOf(toUiSnapshot())
        val dlg = com.poixtig.kino.compose.KinoComposeOpsToolModals.showSourceVerifyModal(
            a = a,
            state = uiState,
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
        startVerify(a) {
            a.ui?.post {
                if (!a.isFinishing && !a.isDestroyed && dlg.isShowing) {
                    uiState.value = toUiSnapshot()
                }
            }
        }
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
