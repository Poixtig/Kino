// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import com.poixtig.kino.compose.KinoComposeDialogInputs
import com.poixtig.kino.core.KinoExecutors
import com.poixtig.kino.core.KinoJsonCodec
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local mount store and TV dialog manager for AList v3 media libraries.
 * Stores mount configs in dedicated private [PREFS_FILE] preferences and attaches
 * [TvQrInputHelper] to every input field for phone-assisted URL and credential entry.
 */
internal object AlistAccounts {
    const val PREFS_FILE: String = "alist_mounts"
    const val KEY_MOUNTS: String = "mounts_json"

    @JvmStatic
    fun parseMounts(rawJson: String?): MutableList<AlistEngine.MountConfig> =
        KinoAlistAccountsCodecSupport.parseMounts(rawJson)

    @JvmStatic
    fun serializeMounts(mounts: List<AlistEngine.MountConfig>?): String =
        KinoAlistAccountsCodecSupport.serializeMounts(mounts)

    @JvmStatic
    fun list(context: Context?): MutableList<AlistEngine.MountConfig> {
        if (context == null) return ArrayList()
        val raw = context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .getString(KEY_MOUNTS, "[]")
        return parseMounts(raw)
    }

    @JvmStatic
    fun find(context: Context?, apiOrId: String?): AlistEngine.MountConfig? {
        val targetId = AlistEngine.parseMountId(apiOrId)
        if (targetId.isEmpty()) return null
        return list(context).firstOrNull { it.id == targetId }
    }

    @JvmStatic
    fun save(context: Context?, mount: AlistEngine.MountConfig?) {
        if (context == null || mount == null) return
        val updated = list(context).apply {
            removeAll { it.id == mount.id }
            add(0, mount)
        }
        context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_MOUNTS, serializeMounts(updated))
            .apply()
    }

    @JvmStatic
    fun remove(context: Context?, mountId: String?) {
        if (context == null || mountId.isNullOrEmpty()) return
        val updated = list(context)
        if (updated.removeAll { it.id == mountId }) {
            context.getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_MOUNTS, serializeMounts(updated))
                .apply()
        }
    }

    @JvmStatic
    @Throws(Exception::class)
    fun toSiteJson(mount: AlistEngine.MountConfig): JSONObject =
        KinoAlistAccountsCodecSupport.toSiteJson(mount)

    @JvmStatic
    fun statusSummary(context: Context?): String {
        val mounts = list(context)
        return when (mounts.size) {
            0 -> "挂载自建或公开 AList v3 网盘目录，支持浏览、搜索与直连播放"
            1 -> "已挂载「${mounts[0].name}」(${mounts[0].rootPath})"
            else -> "已挂载 ${mounts.size} 个 AList 媒体库，点击管理或添加"
        }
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
        val items = Array(mounts.size + 1) { idx ->
            if (idx == mounts.size) "＋ 添加新的 AList 挂载"
            else "${mounts[idx].name}  (${mounts[idx].baseUrl}${mounts[idx].rootPath})"
        }
        AppDialog.Builder(a)
            .setTitle("AList 挂载管理")
            .setItems(items) { _, which ->
                when {
                    which == mounts.size -> openEditor(a, null, onUpdated)
                    which in mounts.indices -> openMountActions(a, mounts[which], onUpdated)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    @JvmStatic
    fun openEditor(
        a: MainActivity?,
        existing: AlistEngine.MountConfig?,
        onUpdated: Runnable?,
    ) {
        if (a == null) return
        val fields = listOf(
            KinoComposeDialogInputs.FormFieldSpec(
                key = "url",
                label = "AList 服务地址（必填）",
                initialValue = existing?.baseUrl.orEmpty(),
                placeholder = "http://alist.example:5244",
                password = false,
                halfWidth = false,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "name",
                label = "显示名称（可选）",
                initialValue = existing?.name.orEmpty(),
                placeholder = "例如：家庭影音 AList",
                password = false,
                halfWidth = true,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "rootPath",
                label = "挂载根目录（默认 /）",
                initialValue = existing?.rootPath ?: "/",
                placeholder = "/ 或 /电影",
                password = false,
                halfWidth = true,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "username",
                label = "用户名（游客或 Token 可留空）",
                initialValue = existing?.username.orEmpty(),
                placeholder = "admin（可选）",
                password = false,
                halfWidth = true,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "password",
                label = "登录密码（可选）",
                initialValue = existing?.password.orEmpty(),
                placeholder = "登录密码（可选）",
                password = true,
                halfWidth = true,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "token",
                label = "永久 Token（可选，优先于密码）",
                initialValue = existing?.token.orEmpty(),
                placeholder = "alist-xxxx（可选）",
                password = true,
                halfWidth = true,
            ),
            KinoComposeDialogInputs.FormFieldSpec(
                key = "folderPassword",
                label = "目录访问密码（可选）",
                initialValue = existing?.folderPassword.orEmpty(),
                placeholder = "文件夹密码（可选）",
                password = true,
                halfWidth = true,
            ),
        )

        var dialogRef: android.app.Dialog? = null
        dialogRef = KinoComposeDialogInputs.showMultiFieldFormModal(
            a = a,
            title = if (existing == null) "挂载 AList 网盘 / 媒体库" else "编辑 AList 挂载",
            subtitle = "支持 AList v3（公网/局域网、游客模式、账号密码或 Token 登录），挂载后自动加入片源并支持目录浏览、搜索和外挂字幕。",
            fields = fields,
            positiveLabel = "测试并挂载",
            negativeLabel = "取消",
            onSubmit = { values, handle ->
                val rawUrl = (values["url"] ?: "").trim()
                if (rawUrl.isEmpty()) {
                    handle.setError("请先填写 AList 服务地址")
                    return@showMultiFieldFormModal
                }
                val normalizedUrl = AlistEngine.normalizeBaseUrl(rawUrl)
                if (!Cms.isHttp(normalizedUrl)) {
                    handle.setError("服务地址格式不正确，请输入 http:// 或 https:// 地址")
                    return@showMultiFieldFormModal
                }

                val candidate = AlistEngine.MountConfig(
                    existing?.id.orEmpty(),
                    (values["name"] ?: "").trim(),
                    normalizedUrl,
                    (values["rootPath"] ?: "").trim(),
                    (values["username"] ?: "").trim(),
                    values["password"] ?: "",
                    (values["token"] ?: "").trim(),
                    values["folderPassword"] ?: "",
                )
                handle.setLoading("正在连接 AList 并校验目录…")

                KinoExecutors.executeIo {
                    try {
                        val itemCount = AlistEngine.Client(candidate).testConnection()
                        a.ui.post {
                            val dlg = dialogRef
                            if (a.isFinishing || a.isDestroyed || dlg == null || !dlg.isShowing) return@post
                            save(a, candidate)
                            mergeMountIntoConfig(a, candidate)
                            handle.dismiss()
                            a.toast("AList「${candidate.name}」挂载成功（$itemCount 项内容）")
                            if (onUpdated != null) onUpdated.run() else openMountInApp(a, candidate)
                        }
                    } catch (err: Exception) {
                        a.ui.post {
                            val dlg = dialogRef
                            if (a.isFinishing || a.isDestroyed || dlg == null || !dlg.isShowing) return@post
                            handle.setError(a.message(err))
                        }
                    }
                }
            },
        )
    }

    private fun openMountActions(
        a: MainActivity,
        mount: AlistEngine.MountConfig,
        onUpdated: Runnable?,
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

    private fun mergeMountIntoConfig(a: MainActivity, mount: AlistEngine.MountConfig) {
        try {
            val payload = JSONObject().put("sites", JSONArray().put(toSiteJson(mount))).toString()
            SourceController.mergeOrSaveConfig(a, Cms.parseConfig(payload, ""), "", true)
        } catch (_: Exception) {
        }
    }

    private fun openMountInApp(a: MainActivity?, mount: AlistEngine.MountConfig?) {
        if (a == null || mount == null) return
        var site = findMountSite(a, mount)
        if (site == null) {
            mergeMountIntoConfig(a, mount)
            site = findMountSite(a, mount)
        }
        if (site != null) {
            val chosen = site
            a.prefs.edit().putString(Prefs.SELECTED_SITE, chosen.key).apply()
            a.open(
                MainActivity.Screen {
                    a.videos(chosen, mount.rootPath, "AList · ${mount.name}", 1, null)
                },
                true,
            )
        }
    }

    private fun findMountSite(a: MainActivity, mount: AlistEngine.MountConfig): Cms.Site? {
        val targetApi = mount.apiUri()
        return a.config?.sites?.firstOrNull { it != null && it.api == targetApi }
    }

    private fun removeMountFromActiveConfig(a: MainActivity?, mount: AlistEngine.MountConfig?) {
        val cfg = a?.config ?: return
        val sites = cfg.sites ?: return
        if (mount == null) return
        val apiUri = mount.apiUri()
        val siteKey = mount.siteKey()
        val removed = sites.removeAll { it != null && (it.api == apiUri || it.key == siteKey) }
        if (!removed) return

        a.closeEngines()
        val root = KinoJsonCodec.parseObjectOrNull(cfg.raw) ?: return
        val jsonSites = root.optJSONArray("sites") ?: return
        try {
            val kept = JSONArray()
            for (i in 0 until jsonSites.length()) {
                val obj = jsonSites.optJSONObject(i) ?: continue
                val api = KinoJsonCodec.optSafeString(obj, "api")
                val key = KinoJsonCodec.optSafeString(obj, "key")
                if (api != apiUri && key != siteKey) kept.put(obj)
            }
            root.put("sites", kept)
            val origin = cfg.origin.orEmpty()
            SourceController.saveConfig(a, Cms.parseConfig(root.toString(), origin), origin)
        } catch (_: Exception) {
        }
    }
}
