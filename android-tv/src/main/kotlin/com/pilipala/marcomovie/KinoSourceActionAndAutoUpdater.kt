// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONObject

/**
 * Structured plugin action dialogs (msg/help/webview/qrcode/menu/multiinput/input) and
 * daily subscription auto-updater extracted from [SourceController].
 */
internal object KinoSourceActionAndAutoUpdater {

    private val AUTO_UPDATE_RUNNING = AtomicBoolean(false)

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
        val msg = json.optString("msg", json.optString("tip", "")).trim()

        if ("msg" == type || "help" == type) {
            AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(if (msg.isEmpty()) "操作已完成" else msg)
                .setPositiveButton("知道了", null)
                .show()
            return true
        }

        if ("webview" == type ||
            "url" == type ||
            ("qrcode" != type &&
                json.optString("imageUrl", "").trim().isEmpty() &&
                a.isTvDevice() &&
                TvLanConfigBridge.isLocalProxyConfigUrl(json.optString("url", "").trim()))
        ) {
            val targetUrl = json.optString("url", "").trim()
            if (TvLanConfigBridge.isLocalProxyConfigUrl(targetUrl)) {
                a.showLanProxyConfigQr(targetUrl, title)
                return true
            }
            return false
        }

        if ("qrcode" == type || json.optString("imageUrl", "").trim().isNotEmpty()) {
            val qrImgUrl = json.optString("imageUrl", "").trim()
            val qrText = json.optString("url", json.optString("qrcode", "")).trim()
            if (qrText.isNotEmpty() && TvLanConfigBridge.isLocalProxyConfigUrl(qrText)) {
                a.showLanProxyConfigQr(qrText, title)
                return true
            }
            if (NetdiskQrBubble.tryShowForStructuredAction(a, site, title, msg, qrImgUrl, qrText)) {
                return true
            }
            val box = a.vertical()
            box.gravity = Gravity.CENTER_HORIZONTAL
            if (msg.isNotEmpty()) {
                val mt = a.text(msg, 13f, 0xffd0d6e2.toInt())
                mt.gravity = Gravity.CENTER
                mt.setPadding(0, 0, 0, a.dp(10f))
                box.addView(mt)
            }
            val iv = ImageView(a)
            val sz = a.dp(if (a.isTvDevice()) 164f else 188f)
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            val frame = GradientDrawable()
            frame.setColor(0xffffffff.toInt())
            frame.cornerRadius = a.dp(14f).toFloat()
            iv.background = frame
            iv.setPadding(a.dp(8f), a.dp(8f), a.dp(8f), a.dp(8f))
            box.addView(iv, LinearLayout.LayoutParams(sz, sz))
            if (qrText.isNotEmpty()) {
                try {
                    val bmp = TvQrInputHelper.renderQrBitmap(qrText, sz)
                    if (bmp != null) iv.setImageBitmap(bmp)
                } catch (_: Exception) {
                }
            } else if (qrImgUrl.isNotEmpty()) {
                a.poster(qrImgUrl, iv)
            }
            AppDialog.Builder(a)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("关闭", null)
                .show()
            return true
        }

        if ("menu" == type) {
            val opts = json.optJSONArray("option")
            if (opts == null || opts.length() == 0) return false
            val labels = arrayOfNulls<String>(opts.length())
            val values = arrayOfNulls<String>(opts.length())
            for (i in 0 until opts.length()) {
                val o = opts.optJSONObject(i)
                if (o != null) {
                    val lbl = o.optString("name", o.optString("title", o.optString("value", "")))
                    labels[i] = lbl
                    values[i] = o.optString("action", o.optString("value", lbl))
                } else {
                    val lbl = opts.optString(i, "")
                    labels[i] = lbl
                    values[i] = lbl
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

        if ("multiinput" == type || "multiinputx" == type) {
            val opts = json.optJSONArray("option")
            if (opts == null || opts.length() == 0) return false
            val form = a.vertical()
            val keys = ArrayList<String>()
            val inputs = ArrayList<EditText>()
            for (i in 0 until opts.length()) {
                val o = opts.optJSONObject(i) ?: continue
                val k = o.optString("id", o.optString("key", "field$i"))
                val lbl = o.optString("name", k)
                val value = o.optString("value", o.optString("initValue", ""))
                val hint = o.optString("tip", lbl)
                val labelTv = a.text(lbl, 12.5f, MainActivity.MUTED)
                labelTv.setPadding(0, if (keys.isNotEmpty()) a.dp(8f) else 0, 0, a.dp(4f))
                form.addView(labelTv)
                val et = EditText(a)
                et.setText(value)
                et.hint = hint
                et.setTextColor(MainActivity.WHITE)
                et.setHintTextColor(0x88cfcfd6.toInt())
                et.isSingleLine = true
                et.setPadding(a.dp(12f), a.dp(9f), a.dp(12f), a.dp(9f))
                val bg = GradientDrawable()
                bg.setColor(0x28ffffff)
                bg.cornerRadius = a.dp(10f).toFloat()
                bg.setStroke(maxOf(1, a.dp(1f)), 0x44ffffff)
                et.background = bg
                val wrapped = TvQrInputHelper.wrap(a, et, lbl)
                form.addView(wrapped, LinearLayout.LayoutParams(-1, -2))
                keys.add(k)
                inputs.add(et)
            }
            if (keys.isEmpty()) return false
            AppDialog.Builder(a)
                .setTitle(title)
                .setMessage(if (msg.isEmpty()) null else msg)
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("确定") { _, _ ->
                    try {
                        val payload = JSONObject()
                        if (actionId.isNotEmpty()) payload.put("actionId", actionId)
                        for (i in keys.indices) {
                            val cs = inputs[i].text
                            payload.put(keys[i], cs?.toString() ?: "")
                        }
                        SourceController.sourceAction(a, site, payload.toString())
                    } catch (_: Exception) {
                    }
                }
                .show()
            return true
        }

        val idKey = json.optString("id", "value")
        val initVal = json.optString("initValue", json.optString("value", ""))
        val tip = json.optString("tip", if (msg.isEmpty()) "请输入内容" else msg)
        val form = a.vertical()
        val et = EditText(a)
        et.setText(initVal)
        et.hint = tip
        et.setTextColor(MainActivity.WHITE)
        et.setHintTextColor(0x88cfcfd6.toInt())
        et.isSingleLine = false
        et.maxLines = 4
        et.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        val bg = GradientDrawable()
        bg.setColor(0x28ffffff)
        bg.cornerRadius = a.dp(12f).toFloat()
        bg.setStroke(maxOf(1, a.dp(1f)), 0x44ffffff)
        et.background = bg
        form.addView(
            TvQrInputHelper.wrap(a, et, title),
            LinearLayout.LayoutParams(-1, -2)
        )
        AppDialog.Builder(a)
            .setTitle(title)
            .setMessage(if (msg.isEmpty()) null else msg)
            .setView(form)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ ->
                try {
                    val payload = JSONObject()
                    if (actionId.isNotEmpty()) payload.put("actionId", actionId)
                    val value = et.text?.toString() ?: ""
                    payload.put(idKey, value)
                    if ("value" != idKey) payload.put("value", value)
                    SourceController.sourceAction(a, site, payload.toString())
                } catch (_: Exception) {
                }
            }
            .show()
        return true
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
                            val playingNow = a.player != null || (a.current != null && a.current!!.player)
                            val searchingOrConfiguring = a.searchScreen != null ||
                                (a.accountDialog != null && a.accountDialog!!.isShowing)
                            if (!playingNow && !searchingOrConfiguring) {
                                SourcePicker.applyEdits(a, fresh, summary.updatedActiveOrigin)
                                SourceController.closeEngines(a)
                                a.config = fresh
                                a.configOrigin = summary.updatedActiveOrigin
                                if (a.current != null && a.current!!.home) {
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
                                if (a.current != null && !a.current!!.player) {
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
