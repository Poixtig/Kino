// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import android.os.SystemClock
import android.view.WindowManager
import android.widget.TextView
import java.util.AbstractMap
import java.util.IdentityHashMap
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.max
import kotlin.math.min

/** User-initiated search probes for the enabled sources in this TV profile. */
internal class TvSourceCheckDialog private constructor(
    private val a: MainActivity,
    private val prefs: SharedPreferences,
    private val config: Cms.Config,
) {
    private var context: TvSearchContext = TvSearchContext(config, a.privateMode, a.engineEpoch)
    private val sites = ArrayList<Cms.Site>()
    private val ids = IdentityHashMap<Cms.Site, String>()
    private val results = IdentityHashMap<Cms.Site, TvSourceCheck.Result>()
    private val skipped: MutableSet<String> = HashSet(TvSourceCheck.skipped(prefs))
    private var beforeQuickCheck: Set<String>? = null
    private val scope: String
    private var quickSummary: String = ""

    init {
        for (site in config.sites) {
            if (!TvSourceCheck.eligible(a, site)) continue
            sites.add(site)
            val id = a.tvSourceCheck.id(config, site)
            ids[site] = id
            results[site] = TvSourceCheck.Result.read(prefs.getString(TvSourceCheck.RESULT + id, null))
        }
        scope = TvSourceCheck.scope(ids.values)
        // Older builds synthesized empty native listings when a plugin returned no payload.
        val pass = activePass()
        for (site in sites) {
            val r = resultOf(site)
            if (r.checkedIn(pass) &&
                r.state == TvSourceCheck.State.EMPTY &&
                r.evidence.isEmpty() &&
                TvNativeCheckService.handles(site)
            ) {
                results[site] = TvSourceCheck.Result(TvSourceCheck.State.UNTESTED, 0L)
            }
        }
    }

    private fun resultOf(site: Cms.Site): TvSourceCheck.Result =
        results[site] ?: TvSourceCheck.Result(TvSourceCheck.State.UNTESTED, 0L)

    private fun activePass(): String {
        val marker = prefs.getString(TvSourceCheck.PASS, "") ?: ""
        return if (marker.startsWith("$scope/")) marker.substring(scope.length + 1) else ""
    }

    private fun lastFullReport(): String {
        val last = prefs.getString("${TvSourceCheck.PASS}_result_$scope", "") ?: ""
        return if (last.isEmpty()) "" else "$last\n"
    }

    private fun current(): Boolean =
        !a.isFinishing &&
            !a.isDestroyed &&
            context.matches(a.config, a.privateMode, a.engineEpoch)

    private fun menu() {
        if (!current()) return
        if (sites.isEmpty()) {
            a.notice("当前订阅没有已启用且支持搜索的片源。")
            return
        }
        val retry = ArrayList<Cms.Site>()
        val pass = activePass()
        var already = 0
        var measured = 0
        var normal = 0
        val counts = IntArray(TvSourceCheck.State.values().size)
        var excluded = 0
        for (s in sites) {
            val r = resultOf(s)
            val state = r.state
            counts[state.ordinal]++
            if (state != TvSourceCheck.State.UNTESTED && state != TvSourceCheck.State.BUSY) {
                measured++
            }
            if (state.responsive()) normal++
            if (r.checkedIn(pass)) already++
            if (state.failedOrTimedOut() ||
                state == TvSourceCheck.State.AUTH ||
                state == TvSourceCheck.State.BUSY
            ) {
                retry.add(s)
            }
            if (skipped.contains(ids[s])) excluded++
        }
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        val actionLabel = if (pass.isEmpty()) {
            "全量核验并去重"
        } else {
            "继续全量核验并去重 · 已测 $already/${sites.size}"
        }
        option(labels, actions, actionLabel, Runnable { startFullPass() })
        val completed = commonCompletedPass()
        if (pass.isEmpty() && completed.isNotEmpty()) {
            val nativeRetry = ArrayList<Cms.Site>()
            for (site in retry) {
                if (TvNativeCheckService.handles(site)) nativeRetry.add(site)
            }
            if (nativeRetry.isNotEmpty()) {
                option(
                    labels,
                    actions,
                    "复核异常扩展并重新筛选 · ${nativeRetry.size} 个",
                    Runnable { recheckCompleted(completed, nativeRetry) },
                )
            }
        }
        if (beforeQuickCheck != null) {
            option(labels, actions, "撤销本次一键筛选", Runnable { undoQuickCheck() })
        }
        if (retry.isNotEmpty()) {
            option(labels, actions, "复测异常源 · ${retry.size}", Runnable { start(retry) })
        }
        option(labels, actions, "查看结果 · 逐个跳过或恢复", Runnable { categories() })
        option(labels, actions, "按检测结果筛选搜索源", Runnable { filters() })
        if (excluded > 0) {
            option(
                labels,
                actions,
                "恢复本订阅全部 $excluded 个已跳过源",
                Runnable { apply(sites, false) },
            )
        }
        AppDialog.Builder(a)
            .setTitle("搜索源核验")
            .setMessage(
                KinoSourceCheckSummaryAndFormatSupport.formatMenuMessage(
                    quickSummary,
                    lastFullReport(),
                    sites.size,
                    excluded,
                    measured,
                    normal,
                    counts,
                ),
            )
            .setItems(labels.toTypedArray()) { _, i -> actions[i].run() }
            .setNegativeButton("完成", null)
            .show()
    }

    private fun filters() {
        if (!current()) return
        val failed = ArrayList<Cms.Site>()
        val unverified = ArrayList<Cms.Site>()
        var responsive = 0
        for (s in sites) {
            val state = resultOf(s).state
            if (state.responsive()) {
                if (!skipped.contains(ids[s])) responsive++
            } else if (!skipped.contains(ids[s])) {
                unverified.add(s)
                if (state.failedOrTimedOut()) failed.add(s)
            }
        }
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        if (failed.isNotEmpty()) {
            option(
                labels,
                actions,
                "跳过失败和超时 · ${failed.size} 个",
                Runnable { apply(failed, true) },
            )
        }
        if (responsive > 0 && unverified.isNotEmpty()) {
            option(
                labels,
                actions,
                "仅保留响应正常的 $responsive 个 · 跳过 ${unverified.size} 个",
                Runnable { apply(unverified, true) },
            )
        }
        if (labels.isEmpty()) {
            a.toast("当前没有可按结果批量跳过的源")
            menu()
            return
        }
        AppDialog.Builder(a)
            .setTitle("筛选全局搜索源")
            .setMessage("空列表也算响应正常。仅保留正常源时，未测、需登录及异常来源都会跳过。仍可在片库打开或在核验页恢复。")
            .setItems(labels.toTypedArray()) { _, i -> actions[i].run() }
            .setNegativeButton("返回") { _, _ -> menu() }
            .show()
    }

    private fun apply(affected: List<Cms.Site>, skip: Boolean) {
        if (!current()) return
        for (s in affected) {
            val id = ids[s] ?: continue
            if (skip) skipped.add(id) else skipped.remove(id)
        }
        clearQuickSummary()
        saveSelection()
        a.toast("${if (skip) "搜索已跳过 " else "已恢复搜索 "}${affected.size} 个源")
        menu()
    }

    private fun clearQuickSummary() {
        beforeQuickCheck = null
        quickSummary = ""
    }

    private fun undoQuickCheck() {
        val prev = beforeQuickCheck ?: return
        if (!current()) return
        for (id in ids.values) {
            if (prev.contains(id)) skipped.add(id) else skipped.remove(id)
        }
        clearQuickSummary()
        saveSelection()
        menu()
    }

    private fun saveSelection() {
        saveSelection(prefs.edit())
    }

    private fun saveSelection(edit: SharedPreferences.Editor) {
        edit.putStringSet(TvSourceCheck.SKIPPED, HashSet(skipped)).apply()
        // Search pages cached before the change must rebuild their source list on return.
        GlobalSearchScreen.invalidateContext(a)
        context = TvSearchContext(config, a.privateMode, a.engineEpoch)
    }

    private fun categories() {
        if (!current()) return
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        for (state in TvSourceCheck.State.values()) {
            val matching = ArrayList<Cms.Site>()
            for (site in sites) {
                if (resultOf(site).state == state) matching.add(site)
            }
            if (matching.isEmpty()) continue
            matching.sortWith { x, y -> resultOf(y).ms.compareTo(resultOf(x).ms) }
            option(
                labels,
                actions,
                "${state.label} · ${matching.size}",
                Runnable { details(matching, 0, -1) },
            )
        }
        AppDialog.Builder(a)
            .setTitle("按检测结果查看")
            .setItems(labels.toTypedArray()) { _, i -> actions[i].run() }
            .setNegativeButton("返回") { _, _ -> menu() }
            .show()
    }

    private fun details(matching: List<Cms.Site>, from: Int, selected: Int) {
        if (!current()) return
        val labels = ArrayList<String>()
        val actions = ArrayList<Runnable>()
        if (from > 0) {
            option(labels, actions, "上一页", Runnable { details(matching, from - PAGE, -1) })
        }
        val end = min(matching.size, from + PAGE)
        for (i in from until end) {
            val site = matching[i]
            val row = labels.size
            val result = resultOf(site)
            val id = ids[site] ?: ""
            val line = KinoSourceCheckSummaryAndFormatSupport.formatDetailRow(
                skipped.contains(id),
                SourceDisplayName.format(a, site.name),
                result.state.label,
                result.ms,
            )
            option(
                labels,
                actions,
                line,
                Runnable {
                    if (!current() || id.isEmpty()) return@Runnable
                    if (!skipped.remove(id)) skipped.add(id)
                    clearQuickSummary()
                    saveSelection()
                    details(matching, from, row)
                },
            )
        }
        if (end < matching.size) {
            option(labels, actions, "下一页", Runnable { details(matching, end, -1) })
        }
        AppDialog.Builder(a)
            .setTitle("检测结果　${from + 1}–$end / ${matching.size}")
            .setMessage("按响应耗时从长到短排列。选择一项可切换它是否参与搜索。")
            .setSingleChoiceItems(labels.toTypedArray(), selected) { _, i -> actions[i].run() }
            .setNegativeButton("返回") { _, _ -> categories() }
            .show()
    }

    private fun start(targets: List<Cms.Site>) {
        if (current() && targets.isNotEmpty()) Run("").start(targets)
    }

    private fun commonCompletedPass(): String {
        if (sites.isEmpty() || activePass().isNotEmpty() || lastFullReport().isEmpty()) return ""
        val pass = resultOf(sites[0]).pass
        for (site in sites) {
            if (!resultOf(site).checkedIn(pass)) return ""
        }
        return pass
    }

    private fun recheckCompleted(completed: String, targets: List<Cms.Site>) {
        if (!current() || completed.isEmpty() || completed != commonCompletedPass()) return
        val edit = prefs.edit().putString(TvSourceCheck.PASS, "$scope/$completed")
        for (site in targets) {
            val old = resultOf(site)
            val pending = TvSourceCheck.Result(old.state, old.ms)
            results[site] = pending
            edit.putString(TvSourceCheck.RESULT + ids[site], pending.encode())
        }
        edit.apply()
        Run(completed).start(targets)
    }

    private fun startFullPass() {
        if (!current() || sites.isEmpty()) return
        var pass = activePass()
        if (pass.isEmpty()) {
            pass = UUID.randomUUID().toString()
            prefs.edit().putString(TvSourceCheck.PASS, "$scope/$pass").apply()
        }
        val remaining = ArrayList<Cms.Site>()
        for (site in sites) {
            if (!resultOf(site).checkedIn(pass)) remaining.add(site)
        }
        if (remaining.isEmpty()) finishFullPass(pass)
        else Run(pass).start(remaining)
    }

    private fun finishFullPass(pass: String) {
        if (!current() || pass != activePass()) return
        val previous = HashSet(skipped)
        val duplicates = TvSourceCheck.finishFullPass(config, sites, ids, results, pass, skipped)
        if (duplicates < 0) {
            quickSummary = "部分源尚未发起请求，可继续核验。\n"
            menu()
            return
        }
        var kept = 0
        for (id in ids.values) {
            if (!skipped.contains(id)) kept++
        }
        clearQuickSummary()
        val edit = prefs.edit().remove(TvSourceCheck.PASS)
        val report = KinoSourceCheckSummaryAndFormatSupport.formatFullPassReport(
            sites.size,
            kept,
            duplicates,
        )
        edit.putString("${TvSourceCheck.PASS}_result_$scope", report)
        if (previous != skipped) {
            beforeQuickCheck = previous
            saveSelection(edit)
        } else {
            edit.apply()
        }
        menu()
    }

    private inner class Run(val pass: String) {
        val evidence = ConcurrentHashMap<Cms.Site, String>()
        val starts = ConcurrentHashMap<Cms.Site, Long>()
        val errors = ConcurrentHashMap<Cms.Site, TvSourceCheck.State>()
        val arrivals = ConcurrentLinkedQueue<Map.Entry<Cms.Site, TvSourceCheck.Result>>()
        val counts = IntArray(TvSourceCheck.State.values().size)
        val tick = Runnable { update() }

        @Volatile
        var stopped: Boolean = false
        var total: Int = 0
        var finished: Int = 0
        var displayed: Int = 0
        var pendingDispatches: Int = 0
        var roundArrivals: Int = 0
        var lastDraw: Long = 0L
        var progress: TextView? = null
        var progressState: androidx.compose.runtime.MutableState<String>? = null
        var dialog: android.app.Dialog? = null
        var coordinator: SearchCoordinator? = null
        var nativeWorker: Thread? = null

        fun start(targets: List<Cms.Site>) {
            quickSummary = ""
            total = if (pass.isEmpty()) targets.size else sites.size
            finished = total - targets.size
            if (pass.isNotEmpty()) {
                for (r in results.values) {
                    if (r.checkedIn(pass)) counts[r.state.ordinal]++
                }
            }
            val initialText = "已核验 $finished / $total　·　最多同时检测 $CONCURRENCY 个"
            if (a.isTvDevice()) {
                val pState = androidx.compose.runtime.mutableStateOf(initialText)
                progressState = pState
                val dlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showSourceCheckProgress(
                    a = a,
                    title = if (pass.isNotEmpty()) "全量核验并去重" else "正在核验搜索源",
                    subtitle = if (pass.isNotEmpty()) {
                        "逐个测试「西游记」，全部完成后保留正常源、跳过重复项。中途停止可续测。"
                    } else {
                        ""
                    },
                    progressState = pState,
                    onStopAndView = {
                        stop()
                        menu()
                    },
                    onDismiss = { stop() },
                )
                dialog = dlg
            } else {
                val progressView = a.text("", 15f, MainActivity.WHITE)
                progressView.text = initialText
                progress = progressView
                val box = AppDialog.Builder(a).setView(progressView)
                if (pass.isNotEmpty()) {
                    box.setTitle("全量核验并去重")
                        .setMessage("逐个测试「西游记」，全部完成后保留正常源、跳过重复项。中途停止可续测。")
                } else {
                    box.setTitle("正在核验搜索源")
                }
                val dlg = box
                    .setNegativeButton("停止并查看结果") { _, _ ->
                        stop()
                        menu()
                    }
                    .show()
                dialog = dlg
                dlg.setOnDismissListener { stop() }
                dlg.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            dispatch(targets)
            a.ui.postDelayed(tick, 250L)
        }

        fun dispatch(targets: List<Cms.Site>) {
            pendingDispatches = targets.size
            roundArrivals = 0
            val nativeSites = ArrayList<Cms.Site>()
            val localSites = ArrayList<Cms.Site>()
            for (site in targets) {
                if (TvNativeCheckService.handles(site)) nativeSites.add(site)
                else localSites.add(site)
            }
            if (nativeSites.isNotEmpty()) {
                val worker = Thread({ checkNative(nativeSites) }, "tv-native-source-check")
                worker.isDaemon = true
                nativeWorker = worker
                worker.start()
            }
            if (localSites.isEmpty()) return
            val slots = if (nativeSites.isEmpty()) CONCURRENCY else CONCURRENCY - 1
            val timeout = 8000L
            val coord = SearchCoordinator(
                this::probe,
                this::received,
                timeout,
                (localSites.size + slots - 1L) / slots * (timeout + 2000L) + 30_000L,
                1,
                slots,
            )
            coordinator = coord
            coord.start(localSites, TvSourceCheck.TERM)
        }

        fun checkNative(nativeSites: List<Cms.Site>) {
            try {
                TvNativeCheckClient(a).use { client ->
                    for (site in nativeSites) {
                        requireCurrent()
                        val result = client.search(config, site, pass)
                        requireCurrent()
                        arrivals.add(AbstractMap.SimpleImmutableEntry(site, result))
                    }
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }

        @Throws(Exception::class)
        fun probe(site: Cms.Site, query: String): List<Cms.Video> {
            starts[site] = SystemClock.elapsedRealtime()
            return try {
                requireCurrent()
                val engine = SourceController.engine(a, site, context)
                requireCurrent()
                val videos = TvSourceCheck.parse(engine.search(query, 1))
                if (pass.isNotEmpty() && site.type == 3) {
                    evidence[site] = TvSourceCheck.evidence(videos)
                }
                videos
            } catch (error: Exception) {
                errors[site] = TvSourceCheck.error(error)
                throw error
            }
        }

        @Throws(InterruptedException::class)
        fun requireCurrent() {
            if (stopped ||
                Thread.currentThread().isInterrupted ||
                !context.matches(a.config, a.privateMode, a.engineEpoch)
            ) {
                throw InterruptedException()
            }
        }

        fun received(
            site: Cms.Site,
            @Suppress("UNUSED_PARAMETER") ignored: List<Cms.Video>?,
            outcome: SearchCoordinator.Outcome,
        ) {
            if (stopped) return
            val state = KinoSourceCheckSummaryAndFormatSupport.mapOutcomeToState(outcome, errors[site])
            val start = starts.remove(site)
            val ms = if (start == null) 0L else max(1L, SystemClock.elapsedRealtime() - start)
            arrivals.add(
                AbstractMap.SimpleImmutableEntry(
                    site,
                    TvSourceCheck.Result(
                        if (start == null) TvSourceCheck.State.BUSY else state,
                        ms,
                        pass,
                        evidence.remove(site),
                    ),
                ),
            )
        }

        fun drain() {
            var edit: SharedPreferences.Editor? = null
            while (true) {
                val e = arrivals.poll() ?: break
                roundArrivals++
                if (pass.isNotEmpty() && !e.value.checkedIn(pass)) continue
                if (edit == null) edit = prefs.edit()
                results[e.key] = e.value
                edit.putString(TvSourceCheck.RESULT + ids[e.key], e.value.encode())
                counts[e.value.state.ordinal]++
                finished++
            }
            edit?.apply()
        }

        fun update() {
            if (stopped) return
            val dlg = dialog
            if (!current() || dlg == null || !dlg.isShowing) {
                stop()
                if (dlg != null && dlg.isShowing) dlg.dismiss()
                return
            }
            drain()
            if (finished == total) {
                stop()
                dlg.dismiss()
                if (pass.isEmpty()) menu()
                else finishFullPass(pass)
                return
            }
            if (pass.isNotEmpty() && roundArrivals == pendingDispatches) {
                coordinator?.close()
                val remaining = ArrayList<Cms.Site>()
                for (site in sites) {
                    if (!resultOf(site).checkedIn(pass)) remaining.add(site)
                }
                                val waitMsg = "已核验 $finished/$total；等待引擎空闲后继续剩余 ${remaining.size} 个"
                progress?.text = waitMsg
                progressState?.value = waitMsg
                pendingDispatches = -1
                a.ui.postDelayed(
                    {
                        val curDlg = dialog
                        if (stopped || !current() || curDlg == null || !curDlg.isShowing) return@postDelayed
                        dispatch(remaining)
                    },
                    3000L,
                )
            }
            val now = SystemClock.elapsedRealtime()
            if (finished != displayed && now - lastDraw >= 1250L) {
                                val progMsg = "已检测 $finished / $total　·　最多同时检测 $CONCURRENCY 个\n${summary(counts)}"
                progress?.text = progMsg
                progressState?.value = progMsg
                displayed = finished
                lastDraw = now
            }
            a.ui.postDelayed(tick, 350L)
        }

        fun stop() {
            if (stopped) return
            stopped = true
            a.ui.removeCallbacks(tick)
            coordinator?.close()
            nativeWorker?.interrupt()
            if (current()) drain()
        }
    }

    companion object {
        private const val PAGE = 16
        private const val CONCURRENCY = 3

        @JvmStatic
        fun show(a: MainActivity) {
            val cfg = a.config
            if (cfg == null) {
                a.toast("请先添加订阅")
                return
            }
            val prefs = a.prefs ?: return
            TvSourceCheckDialog(a, prefs, cfg).menu()
        }

        private fun option(
            labels: MutableList<String>,
            actions: MutableList<Runnable>,
            label: String,
            action: Runnable,
        ) {
            labels.add(label)
            actions.add(action)
        }

        private fun summary(counts: IntArray): String =
            KinoSourceCheckSummaryAndFormatSupport.formatStateSummary(counts)
    }
}
