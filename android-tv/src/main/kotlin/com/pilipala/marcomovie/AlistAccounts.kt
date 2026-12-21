// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoExecutors
import java.util.ArrayList
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local storage and Apple TV / Mobile frosted-glass UI for mounting AList v3 media libraries.
 *
 * Persists mount entries in dedicated private `SharedPreferences` (`alist_mounts`)
 * without modifying `Prefs.KEYS`. On TV, every text input attaches [TvQrInputHelper] so
 * users can paste AList URLs and credentials from their phone via QR bubble.
 */
internal object AlistAccounts {
    const val PREFS_FILE = "alist_mounts"
    const val KEY_MOUNTS = "mounts_json"

    @JvmStatic
    fun parseMounts(rawJson: String?): MutableList<AlistEngine.MountConfig> {
        return KinoAlistAccountsCodecSupport.parseMounts(rawJson)
    }

    @JvmStatic
    fun serializeMounts(mounts: List<AlistEngine.MountConfig>?): String {
        return KinoAlistAccountsCodecSupport.serializeMounts(mounts)
    }

    @JvmStatic
    fun list(context: Context?): MutableList<AlistEngine.MountConfig> {
        if (context == null) return ArrayList()
        val sp = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
        return parseMounts(sp.getString(KEY_MOUNTS, "[]"))
    }

    @JvmStatic
    fun find(context: Context?, apiOrId: String?): AlistEngine.MountConfig? {
        val id = AlistEngine.parseMountId(apiOrId)
        if (id.isEmpty()) return null
        for (cfg in list(context)) {
            if (id == cfg.id) return cfg
        }
        return null
    }

    @JvmStatic
    fun save(context: Context?, mount: AlistEngine.MountConfig?) {
        if (context == null || mount == null) return
        val all = list(context)
        val it = all.iterator()
        while (it.hasNext()) {
            if (mount.id == it.next().id) it.remove()
        }
        all.add(0, mount)
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MOUNTS, serializeMounts(all))
            .apply()
    }

    @JvmStatic
    fun remove(context: Context?, mountId: String?) {
        if (context == null || mountId.isNullOrEmpty()) return
        val all = list(context)
        var changed = false
        val it = all.iterator()
        while (it.hasNext()) {
            if (mountId == it.next().id) {
                it.remove()
                changed = true
            }
        }
        if (changed) {
            context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MOUNTS, serializeMounts(all))
                .apply()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun toSiteJson(mount: AlistEngine.MountConfig): JSONObject {
        return KinoAlistAccountsCodecSupport.toSiteJson(mount)
    }

    @JvmStatic
    fun statusSummary(context: Context?): String {
        val mounts = list(context)
        if (mounts.isEmpty()) {
            return "挂载自建或公开 AList v3 网盘目录，支持浏览、搜索与直连播放"
        }
        if (mounts.size == 1) {
            val m = mounts[0]
            return "已挂载「${m.name}」(${m.rootPath})"
        }
        return "已挂载 ${mounts.size} 个 AList 媒体库，点击管理或添加"
    }

    @JvmStatic
    @JvmOverloads
    fun openManager(a: MainActivity?, onUpdated: Runnable? = null) {
        if (a == null) return
        val mounts = list(a)
        if (mounts.isEmpty()) {
            openEditor(a, null, onUpdated)
            return
        }
        val labels =
            Array(mounts.size + 1) { i ->
                if (i == mounts.size) {
                    "＋ 添加新的 AList 挂载"
                } else {
                    val m = mounts[i]
                    "${m.name}  (${m.baseUrl}${m.rootPath})"
                }
            }
        AppDialog.Builder(a)
            .setTitle("AList 挂载管理")
            .setItems(labels) { _, which ->
                if (which == mounts.size) {
                    openEditor(a, null, onUpdated)
                } else if (which >= 0 && which < mounts.size) {
                    showMountActions(a, mounts[which], onUpdated)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showMountActions(
        a: MainActivity,
        mount: AlistEngine.MountConfig,
        onUpdated: Runnable?
    ) {
        AppDialog.Builder(a)
            .setTitle("AList · ${mount.name}")
            .setItems(arrayOf("立即打开浏览", "编辑挂载配置", "移除此挂载")) { _, which ->
                when (which) {
                    0 -> openMountInApp(a, mount)
                    1 -> openEditor(a, mount, onUpdated)
                    2 -> {
                        remove(a, mount.id)
                        removeMountFromActiveConfig(a, mount)
                        a.toast("已移除 AList 挂载「${mount.name}」")
                        if (onUpdated != null) onUpdated.run() else a.refresh()
                    }
                }
            }
            .setNegativeButton("返回") { _, _ -> openManager(a, onUpdated) }
            .show()
    }

    @JvmStatic
    fun openEditor(
        a: MainActivity?,
        existing: AlistEngine.MountConfig?,
        onUpdated: Runnable?
    ) {
        if (a == null) return
        val form = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }

        val intro =
            a.text(
                "支持 AList v3（公网/局域网、游客模式、账号密码或 Token 登录），挂载后自动加入片源并支持目录浏览、搜索和外挂字幕。",
                13f,
                MainActivity.MUTED
            )
        intro.setLineSpacing(a.dp(3f).toFloat(), 1f)
        form.addView(intro)
        a.gap(form, 10)

        val urlInput =
            makeField(
                a,
                form,
                "AList 服务地址（必填）",
                existing?.baseUrl ?: "",
                "http://alist.example:5244",
                false,
                "AList 地址"
            )
        val pair1 =
            makeFieldPair(
                a,
                form,
                "显示名称（可选）",
                existing?.name ?: "",
                "例如：家庭影音 AList",
                false,
                "AList 名称",
                "挂载根目录（默认 /）",
                existing?.rootPath ?: "/",
                "/ 或 /电影",
                false,
                "AList 根目录"
            )
        val nameInput = pair1[0]
        val pathInput = pair1[1]
        val pair2 =
            makeFieldPair(
                a,
                form,
                "用户名（游客或 Token 可留空）",
                existing?.username ?: "",
                "admin（可选）",
                false,
                "AList 用户名",
                "登录密码（可选）",
                existing?.password ?: "",
                "登录密码（可选）",
                true,
                "AList 密码"
            )
        val userInput = pair2[0]
        val passInput = pair2[1]
        val pair3 =
            makeFieldPair(
                a,
                form,
                "永久 Token（可选，优先于密码）",
                existing?.token ?: "",
                "alist-xxxx（可选）",
                true,
                "AList Token",
                "目录访问密码（可选）",
                existing?.folderPassword ?: "",
                "文件夹密码（可选）",
                true,
                "AList 目录密码"
            )
        val tokenInput = pair3[0]
        val dirPassInput = pair3[1]

        val status = a.text("", 13f, 0xff7ac0ff.toInt()).apply {
            visibility = View.GONE
        }
        val stLp = LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6f) }
        form.addView(status, stLp)

        val dialog =
            AppDialog.Builder(a)
                .setTitle(if (existing == null) "挂载 AList 网盘 / 媒体库" else "编辑 AList 挂载")
                .setView(form)
                .setNegativeButton("取消", null)
                .setPositiveButton("测试并挂载", null)
                .create()
        dialog.show()

        val saveBtn = dialog.getButton(-1)
        saveBtn?.setOnClickListener {
            val rawUrl = urlInput.text.toString().trim()
            if (rawUrl.isEmpty()) {
                status.text = "请先填写 AList 服务地址"
                status.setTextColor(0xffff6961.toInt())
                status.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val normUrl = AlistEngine.normalizeBaseUrl(rawUrl)
            if (!Cms.isHttp(normUrl)) {
                status.text = "服务地址格式不正确，请输入 http:// 或 https:// 地址"
                status.setTextColor(0xffff6961.toInt())
                status.visibility = View.VISIBLE
                return@setOnClickListener
            }
            val candidate =
                AlistEngine.MountConfig(
                    existing?.id ?: "",
                    nameInput.text.toString().trim(),
                    normUrl,
                    pathInput.text.toString().trim(),
                    userInput.text.toString().trim(),
                    passInput.text.toString(),
                    tokenInput.text.toString().trim(),
                    dirPassInput.text.toString()
                )
            saveBtn.isEnabled = false
            status.text = "正在连接 AList 并校验目录…"
            status.setTextColor(0xff7ac0ff.toInt())
            status.visibility = View.VISIBLE
            KinoExecutors.executeIo {
                try {
                    val itemCount = AlistEngine.Client(candidate).testConnection()
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return@post
                        save(a, candidate)
                        try {
                            val siteJson = toSiteJson(candidate)
                            SourceController.mergeOrSaveConfig(
                                a,
                                Cms.parseConfig(
                                    JSONObject()
                                        .put("sites", JSONArray().put(siteJson))
                                        .toString(),
                                    ""
                                ),
                                "",
                                true
                            )
                        } catch (_: Exception) {
                        }
                        if (dialog.isShowing) {
                            dialog.dismiss()
                        }
                        a.toast("AList「${candidate.name}」挂载成功（$itemCount 项内容）")
                        if (onUpdated != null) {
                            onUpdated.run()
                        } else {
                            openMountInApp(a, candidate)
                        }
                    }
                } catch (err: Exception) {
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed || !dialog.isShowing) return@post
                        saveBtn.isEnabled = true
                        status.text = a.message(err)
                        status.setTextColor(0xffff6961.toInt())
                        status.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private fun makeFieldPair(
        a: MainActivity,
        parent: LinearLayout,
        label1: String,
        value1: String,
        hint1: String,
        password1: Boolean,
        qrLabel1: String,
        label2: String,
        value2: String,
        hint2: String,
        password2: Boolean,
        qrLabel2: String
    ): Array<EditText> {
        val row = a.row().apply {
            clipChildren = false
            clipToPadding = false
        }
        val left = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        val right = a.vertical().apply {
            clipChildren = false
            clipToPadding = false
        }
        val first = makeField(a, left, label1, value1, hint1, password1, qrLabel1)
        val second = makeField(a, right, label2, value2, hint2, password2, qrLabel2)
        val lLp = LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = a.dp(10f) }
        row.addView(left, lLp)
        row.addView(right, LinearLayout.LayoutParams(0, -2, 1f))
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
        return arrayOf(first, second)
    }

    private fun makeField(
        a: MainActivity,
        parent: LinearLayout,
        label: String,
        value: String,
        hint: String,
        password: Boolean,
        qrLabel: String
    ): EditText {
        val lbl = a.text(label, 12.5f, MainActivity.MUTED)
        val lp = LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = a.dp(6f)
            bottomMargin = a.dp(4f)
        }
        parent.addView(lbl, lp)

        val et = EditText(a).apply {
            setText(value)
            this.hint = hint
            setTextColor(MainActivity.WHITE)
            setHintTextColor(0xff8e98a8.toInt())
            isSingleLine = true
            textSize = 14f
            setPadding(a.dp(12f), a.dp(8f), a.dp(12f), a.dp(8f))
            background = a.bg(0x3a000000, 12f)
            inputType =
                if (password) {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                } else {
                    InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                }
        }
        val wrapped = TvQrInputHelper.wrap(a, et, qrLabel, false, password, false, null)
        val flp = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(2f) }
        parent.addView(wrapped, flp)
        return et
    }

    private fun openMountInApp(a: MainActivity?, mount: AlistEngine.MountConfig?) {
        if (a == null || mount == null) return
        var target = findMountSite(a, mount)
        if (target == null) {
            try {
                val siteJson = toSiteJson(mount)
                SourceController.mergeOrSaveConfig(
                    a,
                    Cms.parseConfig(
                        JSONObject().put("sites", JSONArray().put(siteJson)).toString(),
                        ""
                    ),
                    "",
                    true
                )
            } catch (_: Exception) {
            }
            target = findMountSite(a, mount)
        }
        if (target != null) {
            val chosen = target
            a.prefs.edit().putString(Prefs.SELECTED_SITE, chosen.key).apply()
            a.open(
                MainActivity.Screen {
                    a.videos(chosen, mount.rootPath, "AList · ${mount.name}", 1, null)
                },
                true
            )
        }
    }

    private fun findMountSite(a: MainActivity, mount: AlistEngine.MountConfig): Cms.Site? {
        val sites = a.config?.sites ?: return null
        val apiUri = mount.apiUri()
        for (s in sites) {
            if (s != null && apiUri == s.api) return s
        }
        return null
    }

    private fun removeMountFromActiveConfig(a: MainActivity?, mount: AlistEngine.MountConfig?) {
        val cfg = a?.config ?: return
        val sites = cfg.sites ?: return
        if (mount == null) return
        var removed = false
        val it = sites.iterator()
        while (it.hasNext()) {
            val s = it.next()
            if (s != null && (mount.apiUri() == s.api || mount.siteKey() == s.key)) {
                it.remove()
                removed = true
            }
        }
        if (removed) {
            a.closeEngines()
            val raw = cfg.raw
            if (!raw.isNullOrBlank()) {
                try {
                    val root = JSONObject(raw)
                    val jsonSites = root.optJSONArray("sites")
                    if (jsonSites != null) {
                        val filtered = JSONArray()
                        for (i in 0 until jsonSites.length()) {
                            val so = jsonSites.optJSONObject(i) ?: continue
                            val api = Cms.optSafeString(so, "api")
                            val key = Cms.optSafeString(so, "key")
                            if (mount.apiUri() != api && mount.siteKey() != key) {
                                filtered.put(so)
                            }
                        }
                        root.put("sites", filtered)
                        val updatedRaw = root.toString()
                        val origin = cfg.origin ?: ""
                        SourceController.saveConfig(a, Cms.parseConfig(updatedRaw, origin), origin)
                    }
                } catch (_: Exception) {
                }
            }
        }
    }
}
