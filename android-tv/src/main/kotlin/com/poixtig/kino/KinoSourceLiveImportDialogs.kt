// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.io.File
import java.io.FileOutputStream
import java.net.URI

/**
 * Live TV source import, custom source management, udpxy gateway, and XMLTV EPG dialogs
 * extracted from [SourceController].
 */
internal object KinoSourceLiveImportDialogs {

    @JvmStatic
    fun pickLiveSource(a: MainActivity?) {
        if (a == null) return
        SourceController.pickDocument(a, 47, "这台设备没有文件选择器，请使用网址或剪贴板导入直播源。")
    }

    @JvmStatic
    fun upsertCustomLiveSource(a: MainActivity?, name: String?, url: String?) {
        val prefs = a?.prefs ?: return
        val cleanUrl = url?.trim().orEmpty()
        if (cleanUrl.isEmpty()) return
        val list = LiveQualityPolicy.parseCustomSources(
            prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
            prefs.getString(Prefs.LIVE_URL, ""),
            prefs.getString(Prefs.LIVE_NAME, ""),
        )
        val cleanName = name?.trim().takeUnless { it.isNullOrEmpty() } ?: "自定义直播源"
        val updated = ArrayList<LiveQualityPolicy.CustomLiveSource>()
        updated.add(LiveQualityPolicy.CustomLiveSource(cleanName, cleanUrl))
        for (item in list) {
            if (item.url != cleanUrl && updated.size < 16) {
                updated.add(item)
            }
        }
        prefs.edit()
            .putString(Prefs.LIVE_SOURCES_JSON, LiveQualityPolicy.encodeCustomSources(updated))
            .putString(Prefs.LIVE_URL, updated[0].url)
            .putString(Prefs.LIVE_NAME, updated[0].name)
            .apply()
        LiveController.clearCatalogCache()
    }

    @JvmStatic
    fun showUdpxyDialog(a: MainActivity?) {
        val prefs = a?.prefs ?: return
        if (a.isFinishing || a.isDestroyed) return
        val current = prefs.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
            a = a,
            title = "组播转单播网关 (udpxy)",
            subtitle = "填写路由器或 NAS 上的 udpxy / rtp2httpd 单播代理根地址后，列表中 rtp:// 与 udp:// 运营商高清组播源将自动转为 HTTP 单播播放：",
            fieldLabel = "组播网关地址",
            initialValue = current,
            placeholder = "例如 http://…:4022（路由器局域网地址:端口）",
            positiveLabel = "保存",
            negativeLabel = "取消",
            neutralLabel = if (current.isNotEmpty()) "清除网关" else null,
            onNeutral = if (current.isNotEmpty()) {
                {
                    prefs.edit().remove(Prefs.LIVE_UDPXY_URL).apply()
                    LiveController.clearCatalogCache()
                    a.toast("已清除 udpxy 组播网关")
                    a.refresh()
                }
            } else {
                null
            },
            onConfirm = { raw ->
                try {
                    val norm = LiveQualityPolicy.normalizeUdpxyBase(raw)
                    prefs.edit().putString(Prefs.LIVE_UDPXY_URL, norm).apply()
                    LiveController.clearCatalogCache()
                    a.toast(if (norm.isEmpty()) "已关闭 udpxy 组播重写" else "已保存组播网关：$norm")
                    a.refresh()
                    true
                } catch (ex: Exception) {
                    a.toast(a.message(ex))
                    false
                }
            },
        )
    }

    @JvmStatic
    fun showEpgDialog(a: MainActivity?) {
        val prefs = a?.prefs ?: return
        if (a.isFinishing || a.isDestroyed) return
        val current = prefs.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
            a = a,
            title = "自定义 XMLTV 节目单 (EPG)",
            subtitle = "填写自定义 XMLTV 节目单地址（支持 .xml 与 .xml.gz，留空则自动读取 M3U 头部声明的 x-tvg-url）：",
            fieldLabel = "EPG 节目单地址",
            initialValue = current,
            placeholder = "例如 https://…/epg.xml.gz",
            positiveLabel = "保存",
            negativeLabel = "取消",
            neutralLabel = if (current.isNotEmpty()) "清除" else null,
            onNeutral = if (current.isNotEmpty()) {
                {
                    prefs.edit().remove(Prefs.LIVE_EPG_URL).apply()
                    LiveController.clearCatalogCache()
                    a.toast("已清除自定义 EPG")
                    a.refresh()
                }
            } else {
                null
            },
            onConfirm = { raw ->
                if (raw.isEmpty()) {
                    prefs.edit().remove(Prefs.LIVE_EPG_URL).apply()
                    LiveController.clearCatalogCache()
                    a.toast("已恢复使用列表自带 EPG")
                    a.refresh()
                    true
                } else if (!Cms.isHttp(raw)) {
                    a.toast("请输入有效的 HTTP(S) XMLTV 地址")
                    false
                } else {
                    try {
                        val norm = Cms.normalizeHttp(raw)
                        prefs.edit().putString(Prefs.LIVE_EPG_URL, norm).apply()
                        LiveController.clearCatalogCache()
                        a.toast("已保存 EPG 节目单地址")
                        a.refresh()
                        true
                    } catch (ex: Exception) {
                        a.toast(a.message(ex))
                        false
                    }
                }
            },
        )
    }

    private fun showLiveQrUploadModal(a: MainActivity) {
        if (a.isFinishing || a.isDestroyed) return
        try {
            val ip = PhoneConfigDialog.lanAddress()
            val spec = RemoteInputServer.FieldSpec(
                "扫码 · 直播源网址或文件",
                "https://…/ipv6.m3u 或 #EXTM3U…",
                "",
                true,
                false,
                false,
                RemoteInputServer.DEFAULT_MAX_CHARS,
                ".txt,.json,.m3u,.m3u8",
                "支持选择手机本地 TXT / JSON / M3U / M3U8 直播源文件直接导入电视（最大 8MB）",
            )
            var qrDlg: android.app.Dialog? = null
            var routeToken = ""
            val server = RemoteInputServer(
                spec,
                { text, clear ->
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed) return@post
                        val raw = if (clear || text == null) "" else text.trim()
                        if (raw.isNotEmpty()) {
                            TvDialogFocusCoordinator.safeDismiss(qrDlg)
                            importLiveTextOrUrl(a, raw)
                        }
                    }
                },
                RemoteInputServer.FileListener { fileName, data ->
                    val msg = importLiveFileBytesSync(a, fileName, data)
                    a.ui.post {
                        if (a.isFinishing || a.isDestroyed) return@post
                        TvDialogFocusCoordinator.safeDismiss(qrDlg)
                    }
                    msg
                },
            )
            var url = server.address(ip)
            if (!KinoCompanionServer.isRunning()) {
                try {
                    a.ensureCompanionServerStarted()
                } catch (_: Throwable) {
                }
            }
            if (KinoCompanionServer.isRunning() && server.port() > 0) {
                routeToken = KinoCompanionServer.registerActiveRoute("input", "直播源导入", server.port())
                val cUrl = KinoCompanionServer.currentRouteUrl("input")
                if (!cUrl.isNullOrEmpty()) url = cUrl
            }
            val sz = a.dp(if (a.isTvDevice()) 188f else 212f)
            val bmp = try {
                TvQrInputHelper.renderQrBitmap(url, sz)
            } catch (_: Exception) {
                null
            }
            qrDlg = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                a = a,
                title = "手机扫码导入直播源",
                subtitle = "手机同 Wi-Fi 扫码后可直接粘贴直播源网址，或上传本地 TXT / M3U / JSON 文件（最大 8MB）",
                qrBitmap = bmp,
                urlDisplay = url,
                footerTip = "支持网址输入与文件直传",
                negativeLabel = "关闭",
                keepScreenOn = true,
                onDismiss = {
                    if (routeToken.isNotEmpty()) {
                        KinoCompanionServer.clearActiveRoute(routeToken)
                    }
                    try {
                        server.close()
                    } catch (_: Throwable) {
                    }
                },
            )
        } catch (_: Exception) {
            a.toast("未检测到局域网连接，请确认电视已连网")
        }
    }

    private fun showEmbeddedLiveFeedsModal(a: MainActivity, embedded: List<LiveCatalog.Source>) {
        val prefs = a.prefs ?: return
        if (a.isFinishing || a.isDestroyed || embedded.isEmpty()) return
        val disabledSet = prefs.getStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, emptySet()) ?: emptySet()
        val ids = embedded.map { LiveController.liveFeedId(it) }
        val labels = embedded.map { "${it.owner} · ${it.name}" }
        val initialChecked = BooleanArray(embedded.size) { idx -> !disabledSet.contains(ids[idx]) }
        com.poixtig.kino.compose.KinoComposeSourceToolsModal.showMultiSelectModal(
            a = a,
            title = "订阅自带直播源",
            subtitle = "勾选启用，取消勾选即停用对应直播源",
            labels = labels,
            initialChecked = initialChecked,
            positiveLabel = "保存",
            negativeLabel = "取消",
            onConfirm = { picked ->
                val nextDisabled = HashSet<String>(disabledSet)
                for (i in ids.indices) {
                    val enabled = i < picked.size && picked[i]
                    if (enabled) nextDisabled.remove(ids[i]) else nextDisabled.add(ids[i])
                }
                prefs.edit().putStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, nextDisabled).apply()
                LiveController.invalidateFeedCache()
                a.toast("已更新订阅自带直播源状态")
                a.refresh()
            },
            onCancel = {},
        )
    }

    @JvmStatic
    fun showLiveImportDialog(a: MainActivity?) {
        val prefs = a?.prefs ?: return
        if (a.isFinishing || a.isDestroyed) return
        val savedList = LiveQualityPolicy.parseCustomSources(
            prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
            prefs.getString(Prefs.LIVE_URL, ""),
            prefs.getString(Prefs.LIVE_NAME, ""),
        )
        val subtitleSb = StringBuilder(
            "支持叠加导入多份 M3U / TXT (#genre#) / JSON 高清直播源，同名频道将自动合并优选。",
        )
        if (savedList.isNotEmpty()) {
            subtitleSb.append("\n已添加自定义源（").append(savedList.size).append("）：")
            val previewCount = minOf(3, savedList.size)
            for (i in 0 until previewCount) {
                if (i > 0) subtitleSb.append(" · ")
                subtitleSb.append(savedList[i].name)
            }
            if (savedList.size > 3) subtitleSb.append(" …")
        }

        var dlgRef: android.app.Dialog? = null
        val actions = ArrayList<Pair<String, () -> Unit>>()
        actions.add(
            "手机扫码上传直播源文件 / 输入网址" to {
                TvDialogFocusCoordinator.safeDismiss(dlgRef)
                showLiveQrUploadModal(a)
            },
        )
        actions.add(
            "选择本地直播源文件 (TXT / M3U / JSON)" to {
                TvDialogFocusCoordinator.safeDismiss(dlgRef)
                pickLiveSource(a)
            },
        )
        val udpxyCur = prefs.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        actions.add(
            (if (udpxyCur.isEmpty()) "配置路由器 udpxy 组播转单播网关" else "udpxy 网关：$udpxyCur") to {
                TvDialogFocusCoordinator.safeDismiss(dlgRef)
                showUdpxyDialog(a)
            },
        )
        val cfg = a.config
        if (cfg != null) {
            try {
                val embedded = LiveCatalog.sources(cfg.raw, a.configOrigin)
                if (embedded.isNotEmpty()) {
                    actions.add(
                        "管理订阅自带直播源（${embedded.size}）" to {
                            showEmbeddedLiveFeedsModal(a, embedded)
                        },
                    )
                }
            } catch (_: Exception) {
            }
        }
        val epgCur = prefs.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        actions.add(
            (if (epgCur.isEmpty()) "配置自定义 XMLTV 节目单 (EPG)" else "自定义 EPG：已配置") to {
                TvDialogFocusCoordinator.safeDismiss(dlgRef)
                showEpgDialog(a)
            },
        )

        dlgRef = com.poixtig.kino.compose.KinoComposeDialogInputs.showTextInputModal(
            a = a,
            title = "导入或管理直播源",
            subtitle = subtitleSb.toString(),
            fieldLabel = "直播源网址或 M3U/TXT 内容",
            initialValue = "",
            placeholder = "https://…/ipv6.m3u 或 #EXTM3U…（添加新直播源）",
            singleLine = false,
            positiveLabel = "添加输入内容",
            negativeLabel = "取消",
            neutralLabel = if (savedList.isNotEmpty()) "管理/移除 (${savedList.size})" else null,
            onNeutral = if (savedList.isNotEmpty()) {
                { showManageCustomLiveSourcesDialog(a, savedList) }
            } else {
                null
            },
            extraActions = actions,
            onConfirm = { raw ->
                if (raw.isEmpty()) {
                    a.toast("请输入直播源网址或内容")
                    false
                } else {
                    importLiveTextOrUrl(a, raw)
                    true
                }
            },
        )
    }

    private fun showManageCustomLiveSourcesDialog(
        a: MainActivity,
        savedList: List<LiveQualityPolicy.CustomLiveSource>,
    ) {
        val prefs = a.prefs ?: return
        if (a.isFinishing || a.isDestroyed) return
        val labels = Array(savedList.size + 1) { idx ->
            if (idx < savedList.size) "移除 · ${savedList[idx].name}" else "清空全部自定义直播源"
        }
        AppDialog.Builder(a)
            .setTitle("管理已添加的直播源")
            .setItems(labels) { _, idx ->
                if (idx == savedList.size) {
                    prefs.edit()
                        .remove(Prefs.LIVE_SOURCES_JSON)
                        .remove(Prefs.LIVE_URL)
                        .remove(Prefs.LIVE_NAME)
                        .apply()
                    LiveController.clearCatalogCache()
                    a.toast("已清空自定义直播源")
                } else if (idx in savedList.indices) {
                    val next = ArrayList(savedList)
                    val removed = next.removeAt(idx)
                    val ed = prefs.edit()
                    if (next.isEmpty()) {
                        ed.remove(Prefs.LIVE_SOURCES_JSON)
                            .remove(Prefs.LIVE_URL)
                            .remove(Prefs.LIVE_NAME)
                    } else {
                        ed.putString(
                            Prefs.LIVE_SOURCES_JSON,
                            LiveQualityPolicy.encodeCustomSources(next),
                        )
                            .putString(Prefs.LIVE_URL, next[0].url)
                            .putString(Prefs.LIVE_NAME, next[0].name)
                    }
                    ed.apply()
                    LiveController.clearCatalogCache()
                    a.toast("已移除：${removed.name}")
                }
                a.refresh()
            }
            .setNegativeButton("返回", null)
            .show()
    }

    @JvmStatic
    fun stripFileExtension(fileName: String?): String {
        val safe = RemoteInputServer.sanitizeFileName(fileName)
        val dot = safe.lastIndexOf('.')
        val base = if (dot > 0) safe.substring(0, dot).trim() else safe.trim()
        return if (base.isEmpty()) "本地直播" else base
    }

    @JvmStatic
    @Throws(Exception::class)
    fun importLiveFileBytesSync(a: MainActivity?, fileName: String?, rawBytes: ByteArray?): String {
        if (a == null) throw IllegalStateException("页面已关闭")
        if (rawBytes == null || rawBytes.isEmpty()) {
            throw IllegalArgumentException("上传的文件为空")
        }
        if (rawBytes.size > LiveCatalog.MAX_BYTES) {
            throw IllegalArgumentException("文件超过 8MB 大小限制")
        }
        val safeName = RemoteInputServer.sanitizeFileName(fileName)
        val baseName = stripFileExtension(safeName)
        val text = Cms.document(rawBytes)
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            throw IllegalArgumentException("文件内容为空或无法识别编码")
        }

        // 1. Single HTTP(S) live URL stored inside a .txt file
        if (!trimmed.contains("\n") && Cms.isHttp(trimmed)) {
            val norm = Cms.normalizeHttp(trimmed)
            val src = LiveCatalog.Source()
            src.name = baseName
            src.url = norm
            src.origin = norm
            src.headers["User-Agent"] = Cms.USER_AGENT
            val cat = LiveCatalog.load(src)
            val count = cat.channelCount()
            if (count <= 0) {
                throw IllegalArgumentException("网址中未解析到有效直播频道")
            }
            val savedName = "$baseName (${count}台)"
            a.ui?.post {
                if (a.isFinishing || a.isDestroyed) return@post
                upsertCustomLiveSource(a, savedName, norm)
                a.toast("已导入 $safeName（共 $count 个频道）")
                a.refresh()
            }
            return "已导入 $safeName（共 $count 个频道）"
        }

        // 2. Direct M3U / M3U8 / TXT (#genre#) / channel-list JSON
        var parseErr: Exception? = null
        try {
            val cat = LiveCatalog.parse(trimmed, "", null)
            val count = cat.channelCount()
            if (count > 0) {
                val filesDir = a.filesDir ?: throw IllegalStateException("本地存储目录不可用")
                var suffix = LiveQualityPolicy.metricKey(trimmed)
                if (suffix.length > 8) suffix = suffix.substring(0, 8)
                val liveFile = File(filesDir, "custom_live_$suffix.txt")
                FileOutputStream(liveFile).use { out ->
                    out.write(trimmed.toByteArray(Charsets.UTF_8))
                }
                val savedUrl = Cms.fileUri(liveFile)
                val savedName = "$baseName (${count}台)"
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    upsertCustomLiveSource(a, savedName, savedUrl)
                    a.toast("已导入 $safeName（共 $count 个频道）")
                    a.refresh()
                }
                return "已导入 $safeName（共 $count 个频道）"
            }
        } catch (e: Exception) {
            parseErr = e
        }

        // 3. TVBox-style JSON manifest containing a "lives" array of remote live URLs
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            try {
                val manifestSources = LiveCatalog.sources(trimmed, "")
                val validHttp = ArrayList<LiveCatalog.Source>()
                for (s in manifestSources) {
                    if (s != null && s.url != null && Cms.isHttp(s.url)) {
                        validHttp.add(s)
                    }
                }
                if (validHttp.isNotEmpty()) {
                    a.ui?.post {
                        if (a.isFinishing || a.isDestroyed) return@post
                        for (i in validHttp.size - 1 downTo 0) {
                            val s = validHttp[i]
                            val label = s.name?.trim().takeUnless { it.isNullOrEmpty() } ?: baseName
                            upsertCustomLiveSource(a, label, s.url)
                        }
                        a.toast("已导入 $safeName（共 ${validHttp.size} 个直播源）")
                        a.refresh()
                    }
                    return "已导入 $safeName（共 ${validHttp.size} 个直播源）"
                }
            } catch (_: Exception) {
            }
        }

        val errMsg = parseErr?.message
        throw IllegalArgumentException(
            if (errMsg != null) {
                "未识别到有效直播源：$errMsg"
            } else {
                "未在文件中识别到有效的 M3U / TXT / JSON 直播频道"
            },
        )
    }

    @JvmStatic
    fun importLiveTextOrUrl(a: MainActivity?, rawInput: String?) {
        if (a == null) return
        val text = rawInput?.trim().orEmpty()
        if (text.isEmpty()) {
            a.toast("请输入直播源网址或内容")
            return
        }
        a.toast("正在读取并校验直播源…")
        a.worker.execute {
            try {
                val savedUrl: String
                val savedName: String
                val count: Int
                if (Cms.isHttp(text)) {
                    val norm = Cms.normalizeHttp(text)
                    val src = LiveCatalog.Source()
                    src.name = "自定义直播源"
                    src.url = norm
                    src.origin = norm
                    src.headers["User-Agent"] = Cms.USER_AGENT
                    val cat = LiveCatalog.load(src)
                    count = cat.channelCount()
                    if (count <= 0) {
                        throw IllegalArgumentException("网址中未解析到有效直播频道")
                    }
                    savedUrl = norm
                    val hostLabel = try {
                        URI(norm).host.orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    savedName = "${if (hostLabel.isNotEmpty()) hostLabel else "自定义直播"} (${count}台)"
                } else {
                    val cat = LiveCatalog.parse(text, "", null)
                    count = cat.channelCount()
                    if (count <= 0) {
                        throw IllegalArgumentException("未解析到有效直播频道")
                    }
                    val filesDir = a.filesDir ?: throw IllegalStateException("本地存储目录不可用")
                    var suffix = LiveQualityPolicy.metricKey(text)
                    if (suffix.length > 8) suffix = suffix.substring(0, 8)
                    val liveFile = File(filesDir, "custom_live_$suffix.txt")
                    FileOutputStream(liveFile).use { out ->
                        out.write(text.toByteArray(Charsets.UTF_8))
                    }
                    savedUrl = Cms.fileUri(liveFile)
                    savedName = "本地直播 (${count}台)"
                }
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    upsertCustomLiveSource(a, savedName, savedUrl)
                    a.toast("直播源添加成功（共 $count 个频道）")
                    a.refresh()
                }
            } catch (e: Exception) {
                a.ui?.post {
                    if (a.isFinishing || a.isDestroyed) return@post
                    a.toast("直播源导入失败：${a.message(e)}")
                }
            }
        }
    }
}
