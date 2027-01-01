// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.Dialog
import org.json.JSONArray

/**
 * Subscription action panel, site card selection routing, async multi-source mutations,
 * and per-subscription site toggle dialogs extracted from [SourcePicker].
 */
object KinoSourcePickerSubscriptionActions {

    fun interface ThrowingTask {
        @Throws(Exception::class)
        fun run()
    }

    @JvmStatic
    fun handleSiteCardSelected(
        a: MainActivity?,
        dialog: Dialog?,
        origin: SourcePicker.Origin?,
        markHandingOff: Runnable?,
        row: SourcePicker.SiteRow?,
        activeGroup: String?
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || dialog == null || row == null || row.site == null) return
        val site = row.site
        if (!row.available) {
            AppDialog.Builder(a)
                .setTitle(SourceDisplayName.format(a, site.name))
                .setMessage(SourceController.siteSupportSummary(a, a.config, site))
                .setNeutralButton("知道了", null)
                .setPositiveButton("编辑线路") { _, _ ->
                    markHandingOff?.run()
                    TvDialogFocusCoordinator.safeDismiss(dialog)
                    a.config?.let { SourceSiteManager.showEditSiteDialog(a, it, site, activeGroup) }
                }
                .setNegativeButton("删除线路") { _, _ ->
                    markHandingOff?.run()
                    TvDialogFocusCoordinator.safeDismiss(dialog)
                    if (a.isFinishing || a.isDestroyed) return@setNegativeButton
                    AppDialog.Builder(a)
                        .wrapChoices()
                        .setTitle("删除「${SourceDisplayName.format(a, site.name)}」？")
                        .setNegativeButton("取消") { _, _ -> SourcePicker.show(a, activeGroup) }
                        .setPositiveButton("删除") { _, _ ->
                            a.config?.let { SourceSiteManager.edit(a, it, site, -1, activeGroup) }
                        }
                        .show()
                }
                .show()
            return
        }
        val selected = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        val curScreen = a.current
        val currentRetained = if (curScreen != null && curScreen.home) curScreen.retainedHome else null
        val activeDisplayedKey =
            if (currentRetained != null && currentRetained.site != null) {
                currentRetained.site.key
            } else {
                selected
            }
        val siteKey = site.key ?: ""
        val retainedSnap = currentRetained?.snapshot
        val stuckEmptySameSite =
            currentRetained != null &&
                siteKey == activeDisplayedKey &&
                (retainedSnap == null || retainedSnap.videos.isEmpty())
        val action = HomeSourceSwitchAnchor.decideSiteSelectionAction(
            if (stuckEmptySameSite) "" else activeDisplayedKey,
            siteKey,
            origin != null && origin.fromRetainedHome,
            curScreen != null && curScreen.home
        )
        if (action == HomeSourceSwitchAnchor.ACTION_DISMISS_ONLY) {
            TvDialogFocusCoordinator.safeDismiss(dialog)
            return
        }
        SourcePicker.invalidatePickerCache()
        if (action == HomeSourceSwitchAnchor.ACTION_SETTINGS_COMMIT_STAY) {
            SourceSiteManager.saveSelectedSiteOnly(a, siteKey)
            if (a.activePickerOrigin === origin) a.activePickerOrigin = null
            TvDialogFocusCoordinator.safeDismiss(dialog)
            a.toast("已切换默认片源：${SourceDisplayName.format(a, site.name)}")
            return
        }
        SourceSiteManager.SITE_PERSIST_SEQ.incrementAndGet()
        if (action == HomeSourceSwitchAnchor.ACTION_IN_PLACE_HOME_SWITCH &&
            currentRetained != null &&
            currentRetained.active()
        ) {
            markHandingOff?.run()
            if (a.activePickerOrigin === origin) a.activePickerOrigin = null
            SourceSiteManager.saveSelectedSiteOnly(a, siteKey)
            TvDialogFocusCoordinator.safeDismiss(dialog)
            currentRetained.switchSiteInPlace(
                site,
                origin?.sourceRelTopPx ?: 0,
                origin?.scrollY ?: 0
            )
            return
        }
        if (HomeScreen.deferPluginLibrary(a.isTvDevice() && !a.privateMode, false, site)) {
            // Cached listings need no crash marker. The loader claims one before calling the plugin.
            SourceSiteManager.saveSelectedSiteOnly(a, siteKey)
        } else {
            SourceSiteManager.commitSelectedSiteForCrashGuard(a, siteKey)
        }
        markHandingOff?.run()
        if (a.activePickerOrigin === origin) a.activePickerOrigin = null
        TvDialogFocusCoordinator.safeDismiss(dialog)
        val home = MainActivity.Screen { a.home() }
        home.explicitlySelectedHomeSite = siteKey
        a.open(home, false)
    }

    @JvmStatic
    fun showSubscriptionActionPanel(
        a: MainActivity?,
        parentDialog: Dialog?,
        origin: SourcePicker.Origin?,
        rec: TvMultiSourceStore.SubscriptionRecord?,
        onStateChanged: Runnable?
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || a.multiSourceStore == null || a.configStore == null || rec == null) {
            return
        }
        val store = a.multiSourceStore
        val lib = ConfigLibrary(a.configStore.directory)
        val actionLabels = ArrayList<String>()
        val actionKeys = ArrayList<String>()
        actionLabels.add(if (rec.enabled) "停用此源" else "启用此源")
        actionKeys.add("toggle")
        val curState = store.readState()
        val recId = rec.id ?: ""
        val isCurrentSub = rec.enabled && recId == curState.currentSubscriptionId
        if (rec.enabled && !isCurrentSub) {
            actionLabels.add("设为当前浏览")
            actionKeys.add("set-current")
        }
        actionLabels.add("管理线路（独立启停单站）")
        actionKeys.add("manage-sites")
        val subs = curState.subscriptions
        if (subs != null && subs.size > 1) {
            var pos = -1
            for (i in 0 until subs.size) {
                val sub = subs[i]
                if (sub != null && recId == sub.id) {
                    pos = i
                    break
                }
            }
            if (pos > 0) {
                actionLabels.add("上移排序")
                actionKeys.add("move-up")
            }
            if (pos >= 0 && pos + 1 < subs.size) {
                actionLabels.add("下移排序")
                actionKeys.add("move-down")
            }
        }
        val recOrigin = rec.origin ?: ""
        if (recOrigin.isNotEmpty() && Cms.isHttp(recOrigin)) {
            actionLabels.add("刷新订阅")
            actionKeys.add("refresh")
        }
        var subDepots: JSONArray? = null
        try {
            val entryId = rec.libraryEntryId ?: ""
            var subEntry: ConfigLibrary.Entry? = null
            for (e in lib.entries()) {
                if (e != null &&
                    (entryId == e.id || (recOrigin.isNotEmpty() && recOrigin == e.origin))
                ) {
                    subEntry = e
                    break
                }
            }
            if (subEntry != null) {
                val subCfg = Cms.parseConfig(lib.raw(subEntry), recOrigin)
                if (subCfg != null && subCfg.depots != null && subCfg.depots.length() > 0) {
                    subDepots = subCfg.depots
                    actionLabels.add("切换子仓库 (${subDepots.length()})")
                    actionKeys.add("switch-depot")
                    if (subDepots.length() >= 2) {
                        actionLabels.add("合并导入多个子仓…")
                        actionKeys.add("merge-depots")
                    }
                }
            }
        } catch (_: Throwable) {
        }
        val finalSubDepots = subDepots
        actionLabels.add("重命名")
        actionKeys.add("rename")
        actionLabels.add("删除订阅")
        actionKeys.add("delete")

        val baseStatus =
            if (rec.enabled) {
                if (isCurrentSub) "状态：已启用 · 当前浏览" else "状态：已启用"
            } else {
                "状态：已停用"
            }
        val statusDesc =
            baseStatus +
                if (!rec.lastError.isNullOrEmpty()) "\n上次刷新：${rec.lastError}" else ""
        val displayName = SourceDisplayName.format(a, rec.name)

        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle(displayName)
            .setMessage(statusDesc)
            .setItems(actionLabels.toTypedArray()) { _, idx ->
                if (idx < 0 || idx >= actionKeys.size) return@setItems
                when (actionKeys[idx]) {
                    "toggle" -> {
                        val nextEnabled = !rec.enabled
                        applySubscriptionMutationAsync(
                            a,
                            store,
                            lib,
                            origin,
                            ThrowingTask { store.setSubscriptionEnabled(recId, nextEnabled) },
                            if (nextEnabled) "已启用「$displayName」" else "已停用「$displayName」",
                            onStateChanged
                        )
                    }
                    "set-current" -> {
                        applySetCurrentSubscriptionAsync(a, store, lib, origin, rec, onStateChanged)
                    }
                    "manage-sites" -> {
                        showSubscriptionSitesToggleDialog(a, store, lib, origin, rec, onStateChanged)
                    }
                    "move-up" -> {
                        applySubscriptionMutationAsync(
                            a,
                            store,
                            lib,
                            origin,
                            ThrowingTask { store.moveSubscription(recId, -1) },
                            "已上移「$displayName」",
                            onStateChanged
                        )
                    }
                    "move-down" -> {
                        applySubscriptionMutationAsync(
                            a,
                            store,
                            lib,
                            origin,
                            ThrowingTask { store.moveSubscription(recId, 1) },
                            "已下移「$displayName」",
                            onStateChanged
                        )
                    }
                    "refresh" -> {
                        a.toast("正在刷新「$displayName」…")
                        a.worker.execute {
                            try {
                                val updated = store.refreshSingleSubscription(
                                    lib,
                                    recId,
                                    { url -> SourceController.fetchImport(a, url) },
                                    System.currentTimeMillis()
                                )
                                val preferredSite =
                                    a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
                                val built = store.buildEffectiveConfig(
                                    lib,
                                    preferredSite
                                ) { cfg, st -> SourceController.available(a, cfg, st) }
                                val afterRec = store.readState().findById(recId)
                                val msg =
                                    if (afterRec != null && !afterRec.lastError.isNullOrEmpty()) {
                                        "刷新失败（已保留上次可用配置）：${afterRec.lastError}"
                                    } else if (updated) {
                                        "已刷新「$displayName」"
                                    } else {
                                        "「$displayName」已是最新"
                                    }
                                a.ui.post {
                                    if (a.isFinishing || a.isDestroyed) return@post
                                    a.applyMultiSourceEffectiveBuild(
                                        built,
                                        origin?.fromRetainedHome == true,
                                        origin?.sourceRelTopPx ?: 0,
                                        origin?.scrollY ?: 0,
                                        msg
                                    )
                                    onStateChanged?.run()
                                }
                            } catch (err: Throwable) {
                                a.ui.post {
                                    if (!a.isFinishing && !a.isDestroyed) {
                                        a.toast("刷新失败：${a.message(err)}")
                                        onStateChanged?.run()
                                    }
                                }
                            }
                        }
                    }
                    "switch-depot" -> {
                        if (finalSubDepots != null) {
                            if (parentDialog != null && parentDialog.isShowing) {
                                TvDialogFocusCoordinator.safeDismiss(parentDialog)
                            }
                            KinoSourcePickerDepotDialogs.showWarehousesForRows(
                                a,
                                finalSubDepots,
                                recId,
                                recOrigin
                            )
                        }
                    }
                    "merge-depots" -> {
                        if (finalSubDepots != null) {
                            if (parentDialog != null && parentDialog.isShowing) {
                                TvDialogFocusCoordinator.safeDismiss(parentDialog)
                            }
                            KinoSourcePickerDepotDialogs.showMergeWarehousesDialog(
                                a,
                                finalSubDepots
                            )
                        }
                    }
                    "rename" -> {
                        val currentName = rec.name ?: ""
                        com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
                            a = a,
                            title = "重命名订阅",
                            fieldLabel = "订阅名称",
                            initialValue = currentName,
                            placeholder = "输入新的订阅名称",
                            positiveLabel = "保存",
                            negativeLabel = "取消",
                            onConfirm = { nextName ->
                                if (nextName.isEmpty()) {
                                    false
                                } else {
                                    applySubscriptionMutationAsync(
                                        a,
                                        store,
                                        lib,
                                        origin,
                                        ThrowingTask { store.renameSubscription(lib, recId, nextName) },
                                        "已重命名为「$nextName」",
                                        onStateChanged,
                                    )
                                    true
                                }
                            },
                        )
                    }
                    "delete" -> {
                        AppDialog.Builder(a)
                            .setTitle("删除订阅「$displayName」？")
                            .setMessage("将永久移除该订阅文件；你的观看历史和收藏记录仍会保留。")
                            .setNegativeButton("取消", null)
                            .setPositiveButton("确认删除") { _, _ ->
                                applySubscriptionMutationAsync(
                                    a,
                                    store,
                                    lib,
                                    origin,
                                    ThrowingTask { store.deleteSubscription(lib, recId) },
                                    "已删除订阅「$displayName」",
                                    onStateChanged
                                )
                            }
                            .show()
                    }
                }
            }
            .setNegativeButton("返回", null)
            .show()
    }

    @JvmStatic
    fun applySubscriptionMutationAsync(
        a: MainActivity?,
        store: TvMultiSourceStore?,
        lib: ConfigLibrary?,
        origin: SourcePicker.Origin?,
        mutation: ThrowingTask?,
        baseToast: String,
        onStateChanged: Runnable?
    ) {
        if (a == null || store == null || lib == null || mutation == null) return
        SourceSiteManager.SITE_PERSIST_EXECUTOR.execute {
            try {
                val prevSub = store.readState().currentSubscriptionId
                mutation.run()
                val targetRev = store.currentRevision()
                val preferredSite = a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
                val built = store.buildEffectiveConfig(
                    lib,
                    preferredSite
                ) { cfg, st -> SourceController.available(a, cfg, st) }
                var toastMsg = baseToast
                if (built.enabledSubscriptionCount == 0) {
                    toastMsg = "$baseToast（当前无已启用片源）"
                } else if (built.config == null || built.config.sites.isEmpty()) {
                    toastMsg = "$baseToast（已启用订阅下暂无可用点播线路）"
                } else if (!built.resolvedCurrentSubscriptionId.isNullOrEmpty() &&
                    built.resolvedCurrentSubscriptionId != prevSub
                ) {
                    val nextSub = store.readState().findById(built.resolvedCurrentSubscriptionId)
                    if (nextSub != null) {
                        toastMsg = "$baseToast · 当前浏览已切换为「${nextSub.name}」"
                    }
                }
                val finalToast = toastMsg
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || built.stale || store.currentRevision() != targetRev) {
                        return@post
                    }
                    a.applyMultiSourceEffectiveBuild(
                        built,
                        origin?.fromRetainedHome == true,
                        origin?.sourceRelTopPx ?: 0,
                        origin?.scrollY ?: 0,
                        finalToast
                    )
                    onStateChanged?.run()
                }
            } catch (err: Throwable) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        a.notice("操作保存失败，已保留原状态：${a.message(err)}")
                    }
                }
            }
        }
    }

    @JvmStatic
    fun applySetCurrentSubscriptionAsync(
        a: MainActivity?,
        store: TvMultiSourceStore?,
        lib: ConfigLibrary?,
        origin: SourcePicker.Origin?,
        rec: TvMultiSourceStore.SubscriptionRecord?,
        onStateChanged: Runnable?
    ) {
        if (a == null || store == null || lib == null || rec == null) return
        SourceSiteManager.SITE_PERSIST_EXECUTOR.execute {
            try {
                val sites = store.listSitesInSubscription(lib, rec)
                val disabled = rec.disabledSiteKeys
                var pick: Cms.Site? = null
                if (sites != null) {
                    for (s in sites) {
                        if (s != null && (disabled == null || !disabled.contains(s.key))) {
                            pick = s
                            break
                        }
                    }
                }
                if (pick == null) {
                    a.ui.post {
                        if (!a.isFinishing && !a.isDestroyed) a.toast("该订阅内暂无可用线路")
                    }
                    return@execute
                }
                val stableKey = TvMultiSourceStore.stableSiteKey(rec.id, pick.key)
                store.setCurrentSite(stableKey, rec.id, pick.key)
                val rev = store.currentRevision()
                val preferredSite = a.prefs?.getString(Prefs.PREFERRED_SITE, "") ?: ""
                val built = store.buildEffectiveConfig(
                    lib,
                    preferredSite
                ) { cfg, st -> SourceController.available(a, cfg, st) }
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || built.stale || store.currentRevision() != rev) {
                        return@post
                    }
                    a.applyMultiSourceEffectiveBuild(
                        built,
                        origin?.fromRetainedHome == true,
                        origin?.sourceRelTopPx ?: 0,
                        origin?.scrollY ?: 0,
                        "当前浏览已切换为「${SourceDisplayName.format(a, rec.name)}」"
                    )
                    onStateChanged?.run()
                }
            } catch (err: Throwable) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        a.notice("切换当前浏览失败：${a.message(err)}")
                    }
                }
            }
        }
    }

    @JvmStatic
    fun showSubscriptionSitesToggleDialog(
        a: MainActivity?,
        store: TvMultiSourceStore?,
        lib: ConfigLibrary?,
        origin: SourcePicker.Origin?,
        rec: TvMultiSourceStore.SubscriptionRecord?,
        onStateChanged: Runnable?
    ) {
        if (a == null || store == null || lib == null || rec == null) return
        a.worker.execute {
            val sites: List<Cms.Site> = try {
                store.listSitesInSubscription(lib, rec) ?: emptyList()
            } catch (err: Throwable) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) a.toast("读取线路失败：${a.message(err)}")
                }
                return@execute
            }
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                if (sites.isEmpty()) {
                    a.toast("该订阅内暂无线路")
                    return@post
                }
                val latest = store.readState().findById(rec.id)
                val activeRec = latest ?: rec
                val disabled = activeRec.disabledSiteKeys
                val labels = Array(sites.size) { i ->
                    val s = sites[i]
                    val off = s != null && disabled != null && disabled.contains(s.key)
                    val sName = s?.name ?: ""
                    (if (off) "[已停用] " else "[已启用] ") + sName
                }
                AppDialog.Builder(a)
                    .wrapChoices()
                    .setTitle("${activeRec.name} · 管理线路")
                    .setMessage("点击单条线路可独立停用或恢复；该开关在停用并重新启用父订阅后仍会保留。")
                    .setItems(labels) { _, idx ->
                        if (idx < 0 || idx >= sites.size) return@setItems
                        val s = sites[idx] ?: return@setItems
                        val nextDisabled = disabled == null || !disabled.contains(s.key)
                        applySubscriptionMutationAsync(
                            a,
                            store,
                            lib,
                            origin,
                            ThrowingTask {
                                store.setSiteDisabled(activeRec.id, s.key, nextDisabled)
                            },
                            (if (nextDisabled) "已停用线路「" else "已启用线路「") + s.name + "」",
                            Runnable {
                                onStateChanged?.run()
                                showSubscriptionSitesToggleDialog(
                                    a,
                                    store,
                                    lib,
                                    origin,
                                    activeRec,
                                    onStateChanged
                                )
                            }
                        )
                    }
                    .setNegativeButton("返回", null)
                    .show()
            }
        }
    }
}
