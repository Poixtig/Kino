// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceHealthPolicySupport

import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoExecutors
import java.util.ArrayList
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
 * Shared Android TV source health verification (一键核验) and cleanup (一键清理) engine used by both
 * native TV [SourcePicker] dialogs and the LAN QR remote console ([TvRemoteConfigServer]).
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
        group: String?
    ) {
        @JvmField val key: String = key ?: ""
        @JvmField val siteId: String = siteId ?: ""
        @JvmField val name: String = name ?: ""
        @JvmField val group: String = group ?: SourcePicker.DEFAULT_GROUP
        @Volatile @JvmField var status: String = STATUS_PENDING
        @Volatile @JvmField var latencyMs: Long = -1L
        @Volatile @JvmField var detail: String? = ""

        fun copy(): VerifyItem {
            val c = VerifyItem(key, siteId, name, group)
            c.status = status
            c.latencyMs = latencyMs
            c.detail = detail
            return c
        }

        fun toJson(): JSONObject {
            val o = JSONObject()
            try {
                o.put("key", key)
                o.put("siteId", siteId)
                o.put("name", name)
                o.put("group", group)
                o.put("status", status)
                o.put("latencyMs", latencyMs)
                o.put("detail", detail ?: "")
            } catch (_: Exception) {
            }
            return o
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
        items: List<VerifyItem>
    ) {
        @JvmField val items: List<VerifyItem> = Collections.unmodifiableList(items)

        fun toJson(): JSONObject {
            val o = JSONObject()
            try {
                o.put("runId", runId)
                o.put("running", running)
                o.put("cancelled", cancelled)
                o.put("total", total)
                o.put("checked", checked)
                o.put("okCount", okCount)
                o.put("emptyCount", emptyCount)
                o.put("failCount", failCount)
                o.put("unsupportedCount", unsupportedCount)
                o.put("startedAt", startedAt)
                o.put("finishedAt", finishedAt)
                val arr = JSONArray()
                for (it in items) arr.put(it.toJson())
                o.put("items", arr)
            } catch (_: Exception) {
            }
            return o
        }
    }

    class CacheStats(
        totalBytes: Long,
        fileCount: Int,
        posterBytes: Long,
        artworkBytes: Long,
        snapshotBytes: Long
    ) {
        @JvmField val totalBytes: Long = max(0L, totalBytes)
        @JvmField val fileCount: Int = max(0, fileCount)
        @JvmField val posterBytes: Long = max(0L, posterBytes)
        @JvmField val artworkBytes: Long = max(0L, artworkBytes)
        @JvmField val snapshotBytes: Long = max(0L, snapshotBytes)

        fun toJson(): JSONObject {
            val o = JSONObject()
            try {
                o.put("totalBytes", totalBytes)
                o.put("totalLabel", formatBytes(totalBytes))
                o.put("fileCount", fileCount)
                o.put("posterBytes", posterBytes)
                o.put("artworkBytes", artworkBytes)
                o.put("snapshotBytes", snapshotBytes)
            } catch (_: Exception) {
            }
            return o
        }
    }

    class CleanResult(
        @JvmField val removedCount: Int,
        @JvmField val remainingCount: Int,
        @JvmField val freedBytes: Long,
        message: String?
    ) {
        @JvmField val message: String = message ?: ""
    }

    private val LOCK = Any()
    private val RUN_SEQ = AtomicInteger(0)
    @Volatile private var activeRunId = 0
    @Volatile private var verifyRunning = false
    @Volatile private var verifyCancelled = false
    @Volatile private var verifyStartedAt = 0L
    @Volatile private var verifyFinishedAt = 0L
    private val VERIFY_ITEMS = ArrayList<VerifyItem>()
    private val LAST_BY_KEY = ConcurrentHashMap<String, VerifyItem>()

    private fun newDaemonPool(threads: Int, prefix: String): ExecutorService =
        KinoExecutors.newBoundedPool(prefix, max(1, threads), 30L)

    private val VERIFY_COORDINATOR: ExecutorService = newDaemonPool(1, "tv-source-verify-coord")
    private val VERIFY_WORKERS: ExecutorService =
        newDaemonPool(VERIFY_CONCURRENCY, "tv-source-verify-worker")
    private val VERIFY_PROBES: ExecutorService =
        newDaemonPool(VERIFY_CONCURRENCY * 2, "tv-source-verify-probe")

    @JvmStatic
    fun formatBytes(bytes: Long): String = KinoSourceHealthPolicySupport.formatBytes(bytes)

    @JvmStatic
    fun snapshot(): VerifySnapshot {
        synchronized(LOCK) {
            var ok = 0
            var empty = 0
            var fail = 0
            var unsup = 0
            var checked = 0
            val copy = ArrayList<VerifyItem>(VERIFY_ITEMS.size)
            for (it in VERIFY_ITEMS) {
                val c = it.copy()
                copy.add(c)
                if (STATUS_PENDING != c.status) checked++
                when (c.status) {
                    STATUS_OK -> ok++
                    STATUS_EMPTY -> empty++
                    STATUS_FAIL -> fail++
                    STATUS_UNSUPPORTED -> unsup++
                }
            }
            return VerifySnapshot(
                activeRunId,
                verifyRunning,
                verifyCancelled,
                copy.size,
                checked,
                ok,
                empty,
                fail,
                unsup,
                verifyStartedAt,
                verifyFinishedAt,
                copy
            )
        }
    }

    @JvmStatic
    fun cancelVerify() {
        synchronized(LOCK) {
            if (!verifyRunning) return
            verifyCancelled = true
            verifyRunning = false
            verifyFinishedAt = System.currentTimeMillis()
            activeRunId = RUN_SEQ.incrementAndGet()
        }
    }

    @JvmStatic
    fun startVerify(a: MainActivity?, onProgress: Runnable?): VerifySnapshot {
        if (a == null || a.config == null || a.config!!.sites == null) {
            return snapshot()
        }
        val cfg = a.config
        val siteSnapshot = ArrayList<Cms.Site>(cfg!!.sites)
        val runId = RUN_SEQ.incrementAndGet()
        val freshItems = ArrayList<VerifyItem>(siteSnapshot.size)
        for (s in siteSnapshot) {
            if (s == null) continue
            freshItems.add(VerifyItem(s.key, s.siteId(), s.name, SourcePicker.siteGroup(s)))
        }
        synchronized(LOCK) {
            activeRunId = runId
            verifyRunning = freshItems.isNotEmpty()
            verifyCancelled = false
            verifyStartedAt = System.currentTimeMillis()
            verifyFinishedAt = if (verifyRunning) 0L else verifyStartedAt
            VERIFY_ITEMS.clear()
            VERIFY_ITEMS.addAll(freshItems)
            LAST_BY_KEY.clear()
        }
        if (freshItems.isEmpty()) {
            onProgress?.run()
            return snapshot()
        }

        val ctx = TvSearchContext(cfg, a.privateMode, a.engineEpoch)
        VERIFY_COORDINATOR.execute {
            val jobs = ArrayList<Future<*>>(siteSnapshot.size)
            var idx = 0
            for (site in siteSnapshot) {
                if (site == null) continue
                val item = freshItems[idx++]
                val targetSite = site
                jobs.add(
                    VERIFY_WORKERS.submit {
                        if (activeRunId != runId) return@submit
                        probeSingleSite(a, cfg!!, ctx, targetSite, item, runId)
                        if (activeRunId == runId) {
                            LAST_BY_KEY[item.key] = item.copy()
                            if (onProgress != null) {
                                try {
                                    onProgress.run()
                                } catch (_: Throwable) {
                                }
                            }
                        }
                    }
                )
            }
            for (f in jobs) {
                try {
                    f.get(SITE_VERIFY_TIMEOUT_MS + 2500L, TimeUnit.MILLISECONDS)
                } catch (_: Throwable) {
                    f.cancel(true)
                }
            }
            synchronized(LOCK) {
                if (activeRunId == runId) {
                    verifyRunning = false
                    verifyFinishedAt = System.currentTimeMillis()
                }
            }
            if (onProgress != null) {
                try {
                    onProgress.run()
                } catch (_: Throwable) {
                }
            }
        }
        return snapshot()
    }

    private fun probeSingleSite(
        a: MainActivity,
        cfg: Cms.Config,
        ctx: TvSearchContext,
        site: Cms.Site,
        item: VerifyItem,
        runId: Int
    ) {
        if (activeRunId != runId) return
        if (!SourceController.available(a, cfg, site)) {
            item.status = STATUS_UNSUPPORTED
            item.latencyMs = 0L
            item.detail = SourceController.siteSupportSummary(a, cfg, site)
            return
        }
        val startNs = System.nanoTime()
        val probe =
            VERIFY_PROBES.submit<Array<String>> {
                val eng = SourceController.engine(a, site, ctx)
                val raw = eng.home()
                if (raw.isNullOrBlank()) {
                    return@submit arrayOf(STATUS_EMPTY, "返回为空")
                }
                var catCount = 0
                var vodCount = 0
                try {
                    val cats = Cms.categories(raw)
                    catCount = cats?.size ?: 0
                } catch (_: Throwable) {
                }
                try {
                    val list = Cms.listing(raw)
                    vodCount = list?.videos?.size ?: 0
                } catch (_: Throwable) {
                }
                if (catCount > 0 || vodCount > 0) {
                    arrayOf(STATUS_OK, "分类 $catCount · 影片 $vodCount")
                } else {
                    arrayOf(STATUS_EMPTY, "无分类与片单")
                }
            }
        try {
            val outcome = probe.get(SITE_VERIFY_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            val ms = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs))
            item.status = outcome[0]
            item.latencyMs = ms
            item.detail = outcome[1]
        } catch (_: TimeoutException) {
            probe.cancel(true)
            item.status = STATUS_FAIL
            item.latencyMs = SITE_VERIFY_TIMEOUT_MS
            item.detail = "请求超时 (>${SITE_VERIFY_TIMEOUT_MS / 1000L}s)"
        } catch (err: Throwable) {
            probe.cancel(true)
            val ms = max(1L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs))
            val cause = err.cause ?: err
            var msg = SourceController.message(cause)
            if (msg.isNullOrBlank()) msg = "连接或解析失败"
            if (msg.length > 64) msg = msg.substring(0, 64) + "…"
            item.status = STATUS_FAIL
            item.latencyMs = ms
            item.detail = msg
        }
    }

    @JvmStatic
    fun collectCleanableSiteKeys(
        a: MainActivity?,
        includeEmpty: Boolean,
        includeUnsupported: Boolean
    ): List<String> =
        KinoSourceHealthPolicySupport.collectCleanableSiteKeys(
            a,
            snapshot(),
            includeEmpty,
            includeUnsupported
        )

    @JvmStatic
    fun cleanFailedSites(
        a: MainActivity?,
        includeEmpty: Boolean,
        includeUnsupported: Boolean
    ): CleanResult {
        if (a == null || a.config == null) {
            return CleanResult(0, 0, 0L, "当前未加载片源配置")
        }
        val toRemove = collectCleanableSiteKeys(a, includeEmpty, includeUnsupported)
        if (toRemove.isEmpty()) {
            return CleanResult(
                0,
                a.config!!.sites.size,
                0L,
                "未发现可清理的失效/不可用线路（可先执行一键核验）"
            )
        }
        val removed = SourcePicker.removeSitesProgrammatic(a, toRemove)
        val remaining = a.config?.sites?.size ?: 0
        return CleanResult(
            removed,
            remaining,
            0L,
            "已清理 $removed 条失效线路，剩余 $remaining 条（可在管理线路中恢复）"
        )
    }

    @JvmStatic
    fun measureCacheStats(context: Context?): CacheStats {
        val r = TvCacheManager.measure(context)
        return CacheStats(
            r.totalBytes,
            r.fileCount,
            r.posterBytes,
            r.artworkBytes,
            r.snapshotBytes
        )
    }

    @JvmStatic
    fun cleanAllCaches(a: MainActivity): CleanResult {
        val out = TvCacheManager.cleanManual(a, TvCacheManager.CATEGORY_ALL)
        return CleanResult(out.deletedFiles, 0, out.freedBytes, out.message)
    }

    @JvmStatic
    fun showVerifyDialog(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        if (a.config == null || a.config!!.sites == null || a.config!!.sites.isEmpty()) {
            a.toast("当前暂无可核验的线路")
            return
        }
        val body = a.vertical()
        body.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))

        val statusTv = a.text("正在并发核验全部线路可用性…", 14.5f, MainActivity.WHITE)
        statusTv.setTypeface(null, Typeface.BOLD)
        body.addView(statusTv)

        val summaryTv = a.text("", 12.5f, 0xffb8c5d9.toInt())
        summaryTv.setPadding(0, a.dp(6f), 0, a.dp(10f))
        body.addView(summaryTv)

        val listBox = a.vertical()
        body.addView(listBox, LinearLayout.LayoutParams(-1, -2))

        val holder = arrayOfNulls<AppDialog>(1)
        val renderSnapshot = Runnable {
            val dlg = holder[0]
            if (a.isFinishing || a.isDestroyed || dlg == null || !dlg.isShowing) return@Runnable
            val s = snapshot()
            statusTv.text =
                if (s.running) {
                    "正在核验 ${s.checked} / ${s.total} 条线路…"
                } else {
                    "核验完成（共 ${s.total} 条线路）"
                }
            summaryTv.text =
                "✓ 正常 ${s.okCount}   ·   ○ 空数据 ${s.emptyCount}   ·   ✕ 失效/超时 ${s.failCount}   ·   不可用 ${s.unsupportedCount}"
            listBox.removeAllViews()
            var shown = 0
            for (it in s.items) {
                if (STATUS_PENDING == it.status) continue
                if (shown >= 36) break
                shown++
                val row = a.row()
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(a.dp(10f), a.dp(6f), a.dp(10f), a.dp(6f))
                row.background = a.bg(0x18ffffff, 8f)
                val badge: String
                val col: Int
                when (it.status) {
                    STATUS_OK -> {
                        badge = "✓ ${it.latencyMs}ms"
                        col = 0xFFE8ECF2.toInt()
                    }
                    STATUS_EMPTY -> {
                        badge = "○ 空内容"
                        col = 0xfffcd34d.toInt()
                    }
                    STATUS_UNSUPPORTED -> {
                        badge = "— 暂不支持"
                        col = 0xff94a3b8.toInt()
                    }
                    else -> {
                        badge = "✕ 失效"
                        col = 0xfffca5a5.toInt()
                    }
                }
                val nameTv = a.text(it.name, 13f, MainActivity.WHITE)
                nameTv.setSingleLine(true)
                row.addView(nameTv, LinearLayout.LayoutParams(0, -2, 1f))
                val stTv = a.text(badge, 12f, col)
                stTv.setSingleLine(true)
                row.addView(stTv, LinearLayout.LayoutParams(-2, -2))
                val rlp = LinearLayout.LayoutParams(-1, -2)
                rlp.bottomMargin = a.dp(4f)
                listBox.addView(row, rlp)
            }
            if (s.checked > 36) {
                val more = a.text("（仅展示前 36 条，手机扫码可查看完整明细并筛选）", 11.5f, 0xff94a3b8.toInt())
                more.setPadding(a.dp(4f), a.dp(4f), 0, 0)
                listBox.addView(more)
            }
        }

        val handoffToRemote = booleanArrayOf(false)
        val dialog =
            AppDialog.Builder(a)
                .setTitle("一键核验线路")
                .setWide(true)
                .setView(body)
                .setPositiveButton("一键清理失效源") { _, _ ->
                    cancelVerify()
                    val res = cleanFailedSites(a, false, true)
                    a.toast(res.message)
                    onChanged?.run()
                }
                .setNeutralButton("手机扫码看明细") { _, _ ->
                    handoffToRemote[0] = true
                    TvRemoteConfigDialog.show(a, onChanged, "health")
                }
                .setNegativeButton("关闭") { _, _ ->
                    cancelVerify()
                    onChanged?.run()
                }
                .create()
        holder[0] = dialog
        dialog.setOnDismissListener {
            if (!handoffToRemote[0]) cancelVerify()
        }
        dialog.show()
        renderSnapshot.run()
        startVerify(a) {
            a.ui?.post(renderSnapshot)
        }
    }

    @JvmStatic
    fun showCleanDialog(a: MainActivity?, onChanged: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val stats = measureCacheStats(a)
        val cleanableFail = collectCleanableSiteKeys(a, false, true).size
        val actions =
            arrayOf(
                "清理失效与不可用线路（当前可清理 $cleanableFail 条）",
                "立即清理全部缓存（${formatBytes(stats.totalBytes)}）",
                "缓存管理：设置自动清理与缓存上限（${TvCacheManager.limitLabel(TvCacheManager.getCacheLimitMb(a))} · ${TvCacheManager.autoModeLabel(TvCacheManager.getAutoMode(a))}）",
                "清空全站搜索历史记录",
                "打开手机扫码全能配置控制台（支持勾选清理）"
            )
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("一键清理")
            .setMessage("清理失效线路不会删除订阅文件，后续可在「管理线路 → 恢复已删除的线路」随时找回。")
            .setItems(actions) { _, idx ->
                when (idx) {
                    0 -> {
                        val res = cleanFailedSites(a, false, true)
                        a.toast(res.message)
                        onChanged?.run()
                    }
                    1 -> {
                        a.worker.execute {
                            val res = cleanAllCaches(a)
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed) return@post
                                a.toast(res.message)
                                onChanged?.run()
                            }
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
