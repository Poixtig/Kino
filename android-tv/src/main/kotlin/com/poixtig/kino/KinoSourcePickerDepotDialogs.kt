// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.source.Warehouse
import kotlin.math.min
import org.json.JSONArray
import org.json.JSONObject

/**
 * Legacy saved-subscription management and multi-depot warehouse switch/merge dialogs extracted
 * from [SourcePicker]. Adds defensive null-safety on config/store references and `isFinishing`
 * checks before posting dialogs onto the UI thread.
 */
internal object KinoSourcePickerDepotDialogs {

    @JvmStatic
    fun showLegacySavedConfigs(a: MainActivity?) {
        if (a == null || a.isFinishing || a.isDestroyed || a.config == null || a.configStore == null || a.prefs == null) {
            return
        }
        val previous = a.config
        val library = ConfigLibrary(a.configStore.directory)
        val previousOrigin = a.configOrigin
        val previousSelection = a.prefs.getString(Prefs.SELECTED_SITE, "")
        a.worker.execute {
            try {
                if (!TvMultiSourceStore.isEffectiveRuntimeConfig(previous, previousOrigin) &&
                    !SubscriptionManager.isMergedOrigin(previousOrigin)
                ) {
                    library.rememberIfAbsent(
                        previous?.raw ?: "",
                        previousOrigin,
                        SourceController.configName(previous),
                        previousSelection,
                    )
                }
                val entries = library.entries()
                val active = ConfigLibrary.identity(previousOrigin, previous?.raw ?: "")
                val names = arrayOfNulls<String>(entries.size)
                var selected = -1
                val mergeable = ArrayList<ConfigLibrary.Entry>()
                for (i in entries.indices) {
                    val entry = entries[i]
                    val stamp = SourceController.formatShortTimestamp(entry.updated)
                    names[i] =
                        entry.name +
                            "（订阅 " +
                            (i + 1) +
                            (if (stamp.isEmpty()) "" else " · 更新 $stamp") +
                            "）"
                    if (entry.id == active) selected = i
                    if (!SubscriptionManager.isMergedOrigin(entry.origin)) {
                        mergeable.add(entry)
                    }
                }
                val checked = selected
                a.ui.post {
                    if (a.isFinishing || a.isDestroyed || a.config !== previous) return@post
                    val builder =
                        AppDialog.Builder(a)
                            .wrapChoices()
                            .setTitle("已添加源 · ${entries.size} 个订阅")
                            .setSingleChoiceItems(names, checked) { dialog, index ->
                                dialog.dismiss()
                                val entry = entries[index]
                                if (entry.id == active) {
                                    SourcePicker.show(a)
                                    return@setSingleChoiceItems
                                }
                                a.worker.execute {
                                    try {
                                        val saved = Cms.parseConfig(library.raw(entry), entry.origin)
                                        a.ui.post {
                                            if (a.isFinishing || a.isDestroyed || a.config !== previous) return@post
                                            try {
                                                saveSelectedConfig(a, saved, entry.origin)
                                            } catch (_: Exception) {
                                                a.notice("订阅切换失败，已保留现有线路")
                                            }
                                        }
                                    } catch (_: Exception) {
                                        a.ui.post {
                                            if (!a.isFinishing && !a.isDestroyed) {
                                                a.notice("无法读取这份订阅，已保留现有线路")
                                            }
                                        }
                                    }
                                }
                            }
                            .setNegativeButton("关闭", null)
                            .setPositiveButton("立即刷新订阅") { _, _ ->
                                SourceController.runDailyAutoUpdateIfNeeded(a, true)
                            }
                    if (mergeable.size >= 2) {
                        builder.setNeutralButton("多源合并 / 删除") { _, _ ->
                            showSavedConfigsActionsDialog(a, library, entries, mergeable, active)
                        }
                    } else if (entries.size > 1) {
                        builder.setNeutralButton("删除订阅") { _, _ ->
                            showDeleteSavedConfigDialog(a, library, entries, active)
                        }
                    }
                    builder.show()
                }
            } catch (_: Exception) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) {
                        a.notice("无法读取已添加源，原订阅文件已保留")
                    }
                }
            }
        }
    }

    private fun showSavedConfigsActionsDialog(
        a: MainActivity,
        library: ConfigLibrary,
        entries: List<ConfigLibrary.Entry>,
        mergeable: List<ConfigLibrary.Entry>,
        activeId: String,
    ) {
        val actions =
            arrayOf(
                "合并多个已添加源并自动分组（${mergeable.size} 个可选）",
                "↻ 立即刷新全部在线订阅源",
                "删除不再使用的订阅源",
            )
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("订阅源管理")
            .setItems(actions) { _, idx ->
                when (idx) {
                    0 -> showMergeSavedConfigsDialog(a, mergeable)
                    1 -> SourceController.runDailyAutoUpdateIfNeeded(a, true)
                    else -> showDeleteSavedConfigDialog(a, library, entries, activeId)
                }
            }
            .setNegativeButton("返回") { _, _ -> SourcePicker.showSavedConfigs(a) }
            .show()
    }

    private fun showMergeSavedConfigsDialog(
        a: MainActivity,
        mergeable: List<ConfigLibrary.Entry>,
    ) {
        val labels = Array(mergeable.size) { i -> mergeable[i].name }
        val checked = BooleanArray(mergeable.size) { true }
        com.poixtig.kino.compose.KinoComposeSourceToolsModal.showMultiSelectModal(
            a = a,
            title = "勾选要合并自动分组的订阅源",
            subtitle = "至少勾选 2 个订阅源",
            labels = labels.toList(),
            initialChecked = checked,
            positiveLabel = "合并并自动分组",
            negativeLabel = "返回",
            onConfirm = { picked ->
                val chosen = ArrayList<ConfigLibrary.Entry>()
                for (i in picked.indices) {
                    if (picked[i]) chosen.add(mergeable[i])
                }
                if (chosen.size < 2) {
                    a.notice("请至少勾选 2 个订阅源进行合并分组")
                    return@showMultiSelectModal
                }
                SourceController.mergeSavedSubscriptions(a, chosen)
            },
            onCancel = { SourcePicker.showSavedConfigs(a) },
        )
    }

    private fun showDeleteSavedConfigDialog(
        a: MainActivity,
        library: ConfigLibrary,
        entries: List<ConfigLibrary.Entry>,
        activeId: String,
    ) {
        val deletable = ArrayList<ConfigLibrary.Entry>()
        for (e in entries) {
            if (e.id != activeId) {
                deletable.add(e)
            }
        }
        if (deletable.isEmpty()) {
            a.notice("请先切换到其他订阅源，再删除当前订阅。")
            return
        }
        val labels = Array(deletable.size) { i -> "删除 · ${deletable[i].name}" }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("选择要移除的订阅源")
            .setItems(labels) { _, idx ->
                val target = deletable[idx]
                a.worker.execute {
                    try {
                        library.remove(target.id)
                        CloudSyncDialog.onSubscriptionDeleted(a, target.id)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed) return@post
                            a.toast("已移除订阅：${target.name}")
                            SourcePicker.showSavedConfigs(a)
                        }
                    } catch (err: Exception) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.notice("删除订阅失败：${err.message}")
                            }
                        }
                    }
                }
            }
            .setNegativeButton("返回") { _, _ -> SourcePicker.showSavedConfigs(a) }
            .show()
    }

    @Throws(Exception::class)
    private fun saveSelectedConfig(a: MainActivity, saved: Cms.Config, origin: String?) {
        SourceController.saveConfig(a, saved, origin)
        SourcePicker.show(a)
    }

    @JvmStatic
    fun showWarehouses(a: MainActivity?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val previous = a.config
        val rows = previous?.depots
        if (rows == null || rows.length() == 0) {
            a.toast("当前配置没有可切换的多仓子仓库")
            return
        }
        showWarehousesForRows(a, rows, "", previous.warehouse)
    }

    @JvmStatic
    fun showWarehousesForRows(
        a: MainActivity?,
        rows: JSONArray?,
        explicitSubId: String?,
        explicitWarehouseRoot: String?,
    ) {
        if (a == null || a.isFinishing || a.isDestroyed || rows == null || rows.length() == 0) return
        val previous = a.config
        val canMergeAll = rows.length() >= 2
        val offset = if (canMergeAll) 1 else 0
        val names = arrayOfNulls<String>(rows.length() + offset)
        if (canMergeAll) {
            names[0] = "勾选多个子仓库合并并自动分组…"
        }
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i)
            names[i + offset] = row?.optString("name") ?: "子仓库 ${i + 1}"
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("切换子仓库")
            .setItems(names) { _, index ->
                if (canMergeAll && index == 0) {
                    showMergeWarehousesDialog(a, rows)
                    return@setItems
                }
                val rowIdx = index - offset
                val rowObj = rows.optJSONObject(rowIdx) ?: return@setItems
                val url = rowObj.optString("url")
                val rowSubId =
                    if (!explicitSubId.isNullOrEmpty()) explicitSubId
                    else rowObj.optString("_subId", "")
                val rowWarehouseRoot =
                    if (!explicitWarehouseRoot.isNullOrEmpty()) explicitWarehouseRoot
                    else rowObj.optString("_warehouseRoot", "")
                a.toast("正在读取子仓库…")
                a.worker.execute {
                    try {
                        val selected = Cms.parseConfig(SourceController.fetchImport(a, url), url)
                        if (a.isTvDevice() &&
                            !a.privateMode &&
                            a.multiSourceStore != null &&
                            a.configStore != null &&
                            a.multiSourceStore.readState().initialized
                        ) {
                            val lib = ConfigLibrary(a.configStore.directory)
                            a.multiSourceStore.switchSubscriptionDepot(
                                lib,
                                rowSubId,
                                rowWarehouseRoot,
                                selected,
                                System.currentTimeMillis(),
                            )
                            val built =
                                a.multiSourceStore.buildEffectiveConfig(
                                    lib,
                                    a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                    TvMultiSourceStore.SiteAvailability { cfg, st ->
                                        SourceController.available(a, cfg, st)
                                    },
                                )
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed || built.stale) return@post
                                SourcePicker.dismissActivePickerForHandoff(a)
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已切换子仓库：${rowObj.optString("name", url)}",
                                )
                            }
                            return@execute
                        }
                        val combined =
                            Warehouse.retainDirectory(
                                selected.raw,
                                selected.origin,
                                previous?.raw ?: "{}",
                                Warehouse.Decoder { raw -> JSONObject(Cms.withoutComments(raw)) },
                            )
                        val ready = Cms.parseConfig(combined, selected.origin)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed || a.config !== previous) return@post
                            try {
                                SourcePicker.dismissActivePickerForHandoff(a)
                                SourceController.saveConfig(a, ready, ready.origin)
                            } catch (_: Exception) {
                                a.notice("子仓库保存失败，请重试")
                            }
                        }
                    } catch (_: Exception) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.notice("子仓库读取失败，已保留原线路")
                            }
                        }
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun showMergeWarehousesDialog(a: MainActivity?, rows: JSONArray?) {
        if (a == null || a.isFinishing || a.isDestroyed || rows == null || rows.length() == 0) return
        val count = min(SubscriptionManager.MAX_BATCH_SOURCES, rows.length())
        val labels =
            Array(count) { i ->
                val r = rows.optJSONObject(i)
                r?.optString("name", "子仓库 ${i + 1}") ?: "子仓库 ${i + 1}"
            }
        val checked = BooleanArray(count) { i -> i < 4 }
        com.poixtig.kino.compose.KinoComposeSourceToolsModal.showMultiSelectModal(
            a = a,
            title = "勾选要合并自动分组的子仓库",
            subtitle = "至少勾选 2 个子仓库",
            labels = labels.toList(),
            initialChecked = checked,
            positiveLabel = "合并并自动分组",
            negativeLabel = "取消",
            onConfirm = { picked ->
                val specs = ArrayList<SubscriptionManager.ImportSpec>()
                for (i in 0 until count) {
                    if (i >= picked.size || !picked[i]) continue
                    val r = rows.optJSONObject(i) ?: continue
                    val u = r.optString("url", "").trim()
                    val n = r.optString("name", "").trim()
                    if (Cms.isHttp(u)) {
                        specs.add(SubscriptionManager.ImportSpec(n, u))
                    }
                }
                if (specs.size < 2) {
                    a.notice("请至少勾选 2 个子仓库")
                    return@showMultiSelectModal
                }
                a.toast("正在读取 ${specs.size} 个子仓库并自动分组…")
                a.worker.execute {
                    try {
                        val merged = SourceController.fetchAndMergeImportSpecs(a, specs, false)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed) return@post
                            try {
                                SourceController.saveConfig(a, merged.config, merged.origin)
                                a.toast("已合并 ${merged.sourceCount} 个子仓库并自动分组")
                                SourcePicker.show(a)
                            } catch (e: Exception) {
                                a.notice("合并子仓库保存失败：${a.message(e)}")
                            }
                        }
                    } catch (e: Exception) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.notice("子仓库合并失败：${a.message(e)}")
                            }
                        }
                    }
                }
            },
            onCancel = {},
        )
    }
}
