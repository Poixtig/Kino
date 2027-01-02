// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import com.poixtig.kino.source.KinoSourceFormatAndActionSupport
import org.json.JSONArray
import org.json.JSONObject

/**
 * Structured plugin action dialogs (msg/help/webview/qrcode/menu/multiinput/input) and
 * daily subscription auto-updater extracted from [SourceController].
 */
internal object KinoSourceActionAndAutoUpdater {

    private val AUTO_UPDATE_RUNNING = AtomicBoolean(false)
    private val HTML_TAG_REGEX = Regex("<[^>]+>")
    private val WHITESPACE_REGEX = Regex("\\s+")

    private fun stripHtmlTags(raw: String): String =
        WHITESPACE_REGEX.replace(HTML_TAG_REGEX.replace(raw, " ").replace("&nbsp;", " "), " ").trim()

    @JvmStatic
    fun handleStructuredActionJson(
        a: MainActivity?,
        site: Cms.Site?,
        result: JSONObject?
    ): Boolean {
        if (a == null || a.isFinishing || a.isDestroyed) return false
        if (!SourceController.isStructuredActionJson(result)) return false
        val json = result ?: return false

        val actionId = json.optString("actionId", "").trim()
        val type = json.optString("type", "").trim().lowercase(Locale.ROOT)
        val rawTitle = json.optString("title", "").trim()
        val title = when {
            rawTitle.isNotEmpty() -> rawTitle
            site != null -> site.name
            else -> "配置中心"
        }
        val rawHtmlMsg = json.optString("htmlMsg", "").trim()
        val msg = json.optString("msg", json.optString("tip", "")).trim().ifEmpty {
            if (rawHtmlMsg.isNotEmpty()) stripHtmlTags(rawHtmlMsg) else ""
        }
        val toastText = json.optString("toast", "").trim()

        // 1. Reserved jump / utility actionIds (OK / FongMi / drpy3 protocol)
        when (actionId) {
            "__refresh__" -> {
                if (msg.isNotEmpty()) a.toast(msg) else if (toastText.isNotEmpty()) a.toast(toastText)
                SourceController.refreshCurrentConfigCategory(a, site, forceAnySite = true)
                return true
            }
            "__copy__" -> {
                val copyText = json.optString("text", json.optString("value", msg)).trim()
                if (copyText.isNotEmpty()) {
                    try {
                        val cm = a.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        cm?.setPrimaryClip(ClipData.newPlainText(title, copyText))
                        a.toast(if (msg.isNotEmpty() && msg != copyText) msg else "已复制到剪贴板")
                    } catch (_: Throwable) {
                        a.toast("复制失败")
                    }
                }
                return true
            }
            "__self_search__" -> {
                val kw = json.optString("tid", json.optString("keyword", json.optString("wd", ""))).trim()
                if (kw.isNotEmpty()) a.crossSearch(kw)
                return true
            }
            "__detail__" -> {
                val ids = json.optString("ids", json.optString("vod_id", "")).trim()
                if (ids.isNotEmpty() && site != null) {
                    val v = Cms.Video().apply {
                        id = ids
                        this.title = rawTitle.ifEmpty { ids }
                    }
                    a.openListing(site, v)
                }
                return true
            }
            "__keep__" -> {
                val notice = msg.ifEmpty { toastText }
                if (notice.isNotEmpty()) a.toast(notice)
                return true
            }
        }

        // 2. Simple toast-only response
        if ("toast" == type || (toastText.isNotEmpty() && type.isEmpty() && !json.has("option") && !json.has("input"))) {
            val out = toastText.ifEmpty { msg }
            if (out.isNotEmpty()) a.toast(out)
            return true
        }

        // 3. Message / Help / MsgBox dialogs
        if ("msg" == type || "help" == type || "msgbox" == type) {
            val body = if (msg.isEmpty()) "操作已完成" else msg
            val builder = AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(body)
            if ("msgbox" == type && actionId.isNotEmpty() && !KinoSourceFormatAndActionSupport.isReservedJumpActionId(actionId)) {
                builder.setPositiveButton("确定") { _, _ ->
                    try {
                        val payload = JSONObject().put("actionId", actionId)
                        SourceController.sourceAction(a, site, payload.toString())
                    } catch (_: Exception) {
                    }
                }
                builder.setNegativeButton("取消", null)
            } else {
                builder.setPositiveButton("知道了", null)
            }
            builder.show()
            return true
        }

        // 4. Single-select menu dialog (checked BEFORE QR/URL so menu with imageUrl isn't hijacked)
        if ("menu" == type) {
            val opts = json.optJSONArray("option")
            if (opts == null || opts.length() == 0) return false
            val labels = arrayOfNulls<String>(opts.length())
            val values = arrayOfNulls<String>(opts.length())
            val explicitActions = BooleanArray(opts.length())
            for (i in 0 until opts.length()) {
                val o = opts.optJSONObject(i)
                if (o != null) {
                    val rawLbl = o.optString("name", o.optString("title", o.optString("value", "")))
                    val selected = o.optBoolean("selected", false)
                    labels[i] = if (selected && !rawLbl.startsWith("✓")) "✓ $rawLbl" else rawLbl
                    val hasExplicitAction = o.has("action") && !o.optString("action", "").isNullOrEmpty()
                    explicitActions[i] = hasExplicitAction
                    values[i] = if (hasExplicitAction) o.optString("action", "") else o.optString("value", rawLbl)
                } else {
                    val lbl = opts.optString(i, "")
                    labels[i] = lbl
                    values[i] = lbl
                    explicitActions[i] = false
                }
            }
            AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(if (msg.isEmpty()) null else msg)
                .setItems(labels) { _, idx ->
                    if (idx < 0 || idx >= values.size) return@setItems
                    val picked = values[idx]
                    if (picked != null && picked.trim().startsWith("{")) {
                        SourceController.sourceAction(a, site, picked)
                    } else if (explicitActions[idx] && !picked.isNullOrEmpty()) {
                        SourceController.sourceAction(a, site, picked)
                    } else if (actionId.isNotEmpty()) {
                        try {
                            val payload = JSONObject()
                            payload.put("actionId", actionId)
                            payload.put("value", picked)
                            SourceController.sourceAction(a, site, payload.toString())
                        } catch (_: Exception) {
                        }
                    } else if (!picked.isNullOrEmpty()) {
                        SourceController.sourceAction(a, site, picked)
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return true
        }

        // 5. Multi-select checklist dialog (type == "select")
        if ("select" == type) {
            val opts = json.optJSONArray("option")
            if (opts == null || opts.length() == 0) return false
            val labels = ArrayList<String>(opts.length())
            val values = ArrayList<String>(opts.length())
            val initialChecked = BooleanArray(opts.length())
            for (i in 0 until opts.length()) {
                val o = opts.optJSONObject(i)
                if (o != null) {
                    val lbl = o.optString("name", o.optString("title", o.optString("value", "")))
                    labels.add(lbl)
                    values.add(o.optString("action", o.optString("value", lbl)))
                    initialChecked[i] = o.optBoolean("selected", false)
                } else {
                    val lbl = opts.optString(i, "")
                    labels.add(lbl)
                    values.add(lbl)
                    initialChecked[i] = false
                }
            }
            com.poixtig.kino.compose.KinoComposeSourceToolsModal.showMultiSelectModal(
                a = a,
                title = title,
                subtitle = msg.ifEmpty { "按确认键勾选或取消，完成后点击确定提交" },
                labels = labels,
                initialChecked = initialChecked,
                positiveLabel = "确定",
                negativeLabel = "取消",
                onConfirm = { picked ->
                    try {
                        val selectedArr = JSONArray()
                        val selectedList = ArrayList<String>()
                        for (i in picked.indices) {
                            if (picked[i] && i < values.size) {
                                selectedArr.put(values[i])
                                selectedList.add(values[i])
                            }
                        }
                        val payload = JSONObject()
                        if (actionId.isNotEmpty()) payload.put("actionId", actionId)
                        payload.put("selected", selectedArr)
                        payload.put("value", selectedList.joinToString(","))
                        SourceController.sourceAction(a, site, payload.toString())
                    } catch (_: Exception) {
                    }
                },
                onCancel = {},
            )
            return true
        }

        // 6. Multi-field form dialog (supports BOTH "input" and "option" arrays)
        if ("multiinput" == type || "multiinputx" == type) {
            val opts = json.optJSONArray("input") ?: json.optJSONArray("option")
            if (opts == null || opts.length() == 0) return false
            val fields = ArrayList<com.poixtig.kino.compose.KinoComposeDialogInputs.FormFieldSpec>()
            for (i in 0 until opts.length()) {
                val o = opts.optJSONObject(i) ?: continue
                val k = o.optString("id", o.optString("key", "field$i"))
                val lbl = o.optString("name", o.optString("title", k))
                val value = o.optString("value", o.optString("initValue", ""))
                val hint = o.optString("tip", o.optString("hint", lbl))
                fields.add(
                    com.poixtig.kino.compose.KinoComposeDialogInputs.FormFieldSpec(
                        key = k,
                        label = lbl,
                        initialValue = value,
                        placeholder = hint,
                    ),
                )
            }
            if (fields.isEmpty()) return false
            com.poixtig.kino.compose.KinoComposeDialogInputs.showMultiFieldFormModal(
                a = a,
                title = title,
                subtitle = msg,
                fields = fields,
                positiveLabel = "确定",
                negativeLabel = "取消",
                onSubmit = { values, handle ->
                    handle.dismiss()
                    try {
                        val payload = JSONObject()
                        if (actionId.isNotEmpty()) payload.put("actionId", actionId)
                        for (f in fields) {
                            payload.put(f.key, values[f.key] ?: "")
                        }
                        SourceController.sourceAction(a, site, payload.toString())
                    } catch (_: Exception) {
                    }
                },
            )
            return true
        }

        val rawUrl = json.optString("url", "").trim()
        val rawQrText = json.optString("qrcode", "").trim()
        val rawQrImg = json.optString("imageUrl", json.optString("image", "")).trim()
        val selectDataRaw = json.optString("selectData", "").trim()

        // 7. Standalone QR / WebView / Browser / Local Proxy config page (ONLY when NOT an explicit input/edit form)
        val isExplicitInput = "input" == type || "edit" == type || selectDataRaw.isNotEmpty()
        if (!isExplicitInput) {
            if (rawUrl.isNotEmpty() && TvLanConfigBridge.isLocalProxyConfigUrl(rawUrl)) {
                a.showLanProxyConfigQr(rawUrl, title)
                return true
            }
            if ("qrcode" == type ||
                "webview" == type ||
                "browser" == type ||
                "url" == type ||
                rawQrImg.isNotEmpty() ||
                rawQrText.isNotEmpty() ||
                (rawUrl.startsWith("http://") || rawUrl.startsWith("https://"))
            ) {
                showQrOrWebAction(a, site, title, msg, rawQrImg, rawQrText, rawUrl)
                return true
            }
        }

        // 8. Input / Edit dialog (with TV-friendly selectData option picker + optional QR helper)
        val idKey = json.optString("id", "value")
        val initVal = json.optString("initValue", json.optString("value", ""))
        val tip = json.optString("tip", if (msg.isEmpty()) "请输入内容" else msg)
        val submitInput: (String) -> Unit = { value ->
            try {
                val payload = JSONObject()
                if (actionId.isNotEmpty()) payload.put("actionId", actionId)
                payload.put(idKey, value)
                if ("value" != idKey) payload.put("value", value)
                SourceController.sourceAction(a, site, payload.toString())
            } catch (_: Exception) {
            }
        }
        val openManualInput = {
            com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
                a = a,
                title = title,
                subtitle = msg,
                fieldLabel = title,
                initialValue = initVal,
                placeholder = tip,
                singleLine = false,
                positiveLabel = "确定",
                negativeLabel = "取消",
                onConfirm = { value ->
                    submitInput(value)
                    true
                },
            )
        }

        val presets = KinoSourceFormatAndActionSupport.parseSelectDataOptions(selectDataRaw)
        val hasAttachedQr = rawQrImg.isNotEmpty() || rawQrText.isNotEmpty() || rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
        if (presets.isNotEmpty()) {
            val itemLabels = ArrayList<String>(presets.size + 2)
            for ((lbl, v) in presets) {
                val active = initVal.isNotEmpty() && (initVal == v || initVal == lbl)
                itemLabels.add(if (active) "✓ $lbl" else lbl)
            }
            val manualIdx = itemLabels.size
            itemLabels.add("手动输入其他值…")
            val qrIdx = if (hasAttachedQr) {
                itemLabels.add("扫码查看 / 辅助登录")
                itemLabels.size - 1
            } else {
                -1
            }
            AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(if (msg.isEmpty()) null else msg)
                .setItems(itemLabels.toTypedArray()) { _, idx ->
                    when {
                        idx in presets.indices -> submitInput(presets[idx].second)
                        idx == manualIdx -> openManualInput()
                        idx == qrIdx && qrIdx >= 0 -> showQrOrWebAction(a, site, title, msg, rawQrImg, rawQrText, rawUrl)
                    }
                }
                .setNegativeButton("取消", null)
                .show()
            return true
        }

        // If input dialog also attaches a QR/URL (e.g. scan-to-login OR paste cookie), let user choose cleanly
        if (hasAttachedQr && actionId.isEmpty() && initVal.isEmpty()) {
            showQrOrWebAction(a, site, title, msg, rawQrImg, rawQrText, rawUrl)
            return true
        }

        openManualInput()
        return true
    }

    private fun showQrOrWebAction(
        a: MainActivity,
        site: Cms.Site?,
        title: String,
        msg: String,
        rawQrImg: String,
        rawQrText: String,
        rawUrl: String,
    ) {
        val qrText = if (rawQrText.isNotEmpty()) rawQrText else rawUrl
        if (qrText.isNotEmpty() && TvLanConfigBridge.isLocalProxyConfigUrl(qrText)) {
            a.showLanProxyConfigQr(qrText, title)
            return
        }
        if (NetdiskQrBubble.tryShowForStructuredAction(a, site, title, msg, rawQrImg, qrText)) {
            return
        }
        val sz = a.dp(if (a.isTvDevice()) 188f else 212f)
        val qrBmp = if (qrText.isNotEmpty()) {
            try {
                TvQrInputHelper.renderQrBitmap(qrText, sz)
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }
        com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
            a = a,
            title = title,
            subtitle = msg,
            qrBitmap = qrBmp,
            urlDisplay = if (qrText.startsWith("http://") || qrText.startsWith("https://")) qrText else "",
            qrImageUrl = if (qrBmp == null) rawQrImg.ifEmpty { null } else null,
            footerTip = if (qrBmp != null || rawQrImg.isNotEmpty()) "手机扫码查看" else "",
            negativeLabel = "关闭",
        )
    }

    @JvmStatic
    fun runDailyAutoUpdateIfNeeded(a: MainActivity?, force: Boolean) {
        if (a == null ||
            a.privateMode ||
            a.prefs == null ||
            a.configStore == null ||
            a.worker == null ||
            a.ui == null ||
            a.isFinishing ||
            a.isDestroyed
        ) {
            return
        }
        if (!force && !a.prefs.getBoolean(Prefs.SUBSCRIPTION_AUTO_UPDATE, true)) {
            return
        }
        val now = System.currentTimeMillis()
        if (!force) {
            val lastGlobal = a.prefs.getLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, 0L)
            if (lastGlobal > 0L && !SubscriptionManager.isDueForDailyUpdate(lastGlobal, now)) {
                return
            }
        }
        if (!AUTO_UPDATE_RUNNING.compareAndSet(false, true)) {
            if (force) a.toast("正在刷新订阅源，请稍候…")
            return
        }
        if (force) {
            a.toast("正在检查并更新全部订阅源…")
        }
        val snapshotOrigin = a.configOrigin ?: ""
        val snapshotRaw = a.config?.raw ?: ""
        val library = ConfigLibrary(a.configStore.directory)
        try {
            a.worker.execute {
                try {
                    val msStore = a.multiSourceStore
                    val msSnap = msStore?.readState()
                    if (msStore != null && msSnap != null && msSnap.initialized) {
                        var checked = 0
                        var updated = 0
                        var failed = 0
                        for (sub in msSnap.subscriptions) {
                            if (!sub.enabled || sub.origin == null || !Cms.isHttp(sub.origin)) {
                                continue
                            }
                            if (!force && !SubscriptionManager.isDueForDailyUpdate(sub.lastUpdated, now)) {
                                continue
                            }
                            checked++
                            try {
                                val changed = msStore.refreshSingleSubscription(
                                    library,
                                    sub.id,
                                    { url -> SourceController.fetchImport(a, url) },
                                    now
                                )
                                if (changed) {
                                    updated++
                                } else {
                                    val latest = msStore.readState().findById(sub.id)
                                    if (latest != null && latest.lastError.isNotEmpty()) failed++
                                }
                            } catch (_: Throwable) {
                                failed++
                            }
                        }
                        val stamp = SourceController.formatShortTimestamp(now)
                        val statusText = when {
                            checked == 0 -> "$stamp · 暂无需要更新的已启用订阅"
                            updated > 0 -> "$stamp · 已更新 $updated/$checked 个已启用订阅"
                            failed == checked -> "$stamp · 检查失败（保留上次可用配置）"
                            else -> "$stamp · 已检查 $checked 个已启用订阅，均为最新"
                        }
                        if (checked == 0 || failed < checked) {
                            a.prefs.edit()
                                .putLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, now)
                                .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                .apply()
                        } else {
                            a.prefs.edit()
                                .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                                .apply()
                        }
                        if (updated > 0) {
                            val postRev = msStore.currentRevision()
                            val freshBuild = msStore.buildEffectiveConfig(
                                library,
                                a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                { cfg, site -> SourceController.available(a, cfg, site) }
                            )
                            val updCount = updated
                            a.ui.post {
                                if (a.isFinishing ||
                                    a.isDestroyed ||
                                    freshBuild.stale ||
                                    msStore.currentRevision() != postRev
                                ) {
                                    return@post
                                }
                                a.applyMultiSourceEffectiveBuild(
                                    freshBuild,
                                    false,
                                    0,
                                    0,
                                    "已自动更新 $updCount 个已启用订阅"
                                )
                            }
                        } else if (force) {
                            val finalStatus = statusText
                            a.ui.post {
                                if (!a.isFinishing && !a.isDestroyed) a.toast(finalStatus)
                            }
                        }
                        return@execute
                    }

                    val summary = SubscriptionManager.refreshDueSubscriptions(
                        library,
                        snapshotOrigin,
                        snapshotRaw,
                        now,
                        force
                    ) { url -> SourceController.fetchImport(a, url) }
                    val stamp = SourceController.formatShortTimestamp(now)
                    val statusText = when {
                        summary.checkedCount == 0 -> "$stamp · 暂无需要更新的在线订阅"
                        summary.updatedCount > 0 ->
                            "$stamp · 已更新 ${summary.updatedCount}/${summary.checkedCount} 个订阅"
                        summary.failedCount == summary.checkedCount -> "$stamp · 检查失败（请检查网络）"
                        else -> "$stamp · 已检查 ${summary.checkedCount} 个订阅，均为最新"
                    }
                    if (summary.checkedCount == 0 || summary.failedCount < summary.checkedCount) {
                        a.prefs.edit()
                            .putLong(Prefs.SUBSCRIPTION_LAST_AUTO_UPDATE, now)
                            .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                            .apply()
                    } else {
                        a.prefs.edit()
                            .putString(Prefs.SUBSCRIPTION_LAST_AUTO_STATUS, statusText)
                            .apply()
                    }

                    if (summary.activeChanged && summary.updatedActiveRaw.isNotEmpty()) {
                        val currentRaw = a.config?.raw ?: ""
                        if (a.configOrigin != snapshotOrigin || currentRaw != snapshotRaw) {
                            AppLog.i(
                                "SourceController",
                                "Active config changed during auto-update; skipping stale overwrite"
                            )
                            return@execute
                        }
                        val fresh = Cms.parseConfig(
                            summary.updatedActiveRaw,
                            summary.updatedActiveOrigin
                        )
                        a.configStore.write(fresh.raw)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed) return@post
                            if (a.configOrigin != snapshotOrigin || (a.config?.raw ?: "") != snapshotRaw) {
                                return@post
                            }
                            val playingNow = a.player != null || a.current?.player == true
                            val searchingOrConfiguring = a.searchScreen != null ||
                                a.accountDialog?.isShowing == true
                            if (!playingNow && !searchingOrConfiguring) {
                                SourcePicker.applyEdits(a, fresh, summary.updatedActiveOrigin)
                                SourceController.closeEngines(a)
                                a.config = fresh
                                a.configOrigin = summary.updatedActiveOrigin
                                if (a.current?.home == true) {
                                    a.refresh()
                                }
                                a.toast("已自动更新 ${summary.updatedCount} 个订阅源")
                            } else {
                                AppLog.i(
                                    "SourceController",
                                    "Daily subscription update saved; deferring live reload during active playback/search"
                                )
                            }
                        }
                    } else if (force) {
                        val msg = when {
                            summary.checkedCount == 0 -> "当前没有可在线刷新的 HTTP 订阅源"
                            summary.updatedCount > 0 -> "已更新 ${summary.updatedCount} 个订阅源"
                            summary.failedCount == summary.checkedCount -> "订阅刷新失败，原配置已保留"
                            else -> "全部订阅源已是最新（共检查 ${summary.checkedCount} 个）"
                        }
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.toast(msg)
                                if (a.current != null && a.current?.player != true) {
                                    a.refresh()
                                }
                            }
                        }
                    }
                } catch (err: Throwable) {
                    AppLog.w("SourceController", "Subscription auto-update failed", err)
                    if (force) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.toast("订阅刷新失败：${a.message(err)}")
                            }
                        }
                    }
                } finally {
                    AUTO_UPDATE_RUNNING.set(false)
                }
            }
        } catch (rejected: Throwable) {
            AUTO_UPDATE_RUNNING.set(false)
            AppLog.w("SourceController", "Subscription auto-update dispatch failed", rejected)
        }
    }
}
