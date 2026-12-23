// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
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
        if (a.isFinishing) return
        val panel = a.vertical()
        panel.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))
        val tip = a.text(
            "填写路由器或 NAS 上的 udpxy / rtp2httpd 单播代理根地址后，列表中 rtp:// 与 udp:// 运营商高清组播源将自动转为 HTTP 单播播放：",
            13f,
            MainActivity.MUTED,
        )
        panel.addView(tip)
        a.gap(panel, 10)
        val input = EditText(a)
        input.isSingleLine = true
        input.hint = "例如 http://…:4022（路由器局域网地址:端口）"
        input.setHintTextColor(TvDesignTokens.TEXT_TERTIARY)
        input.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        input.textSize = 14f
        input.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        input.background = TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        input.setOnFocusChangeListener { _, focused ->
            input.background = TvV17Surface.rounded(
                TvDesignTokens.SURFACE_GLASS_HIGH,
                a.dp(12f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                a.dp(if (focused) 2f else 1f),
            )
        }
        val current = prefs.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        if (current.isNotEmpty()) {
            input.setText(current)
            input.setSelection(current.length)
        }
        panel.addView(
            TvQrInputHelper.wrap(a, input, "组播网关地址"),
            LinearLayout.LayoutParams(-1, -2),
        )
        val builder = AppDialog.Builder(a)
            .setTitle("组播转单播网关 (udpxy)")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                try {
                    val norm = LiveQualityPolicy.normalizeUdpxyBase(raw)
                    prefs.edit().putString(Prefs.LIVE_UDPXY_URL, norm).apply()
                    LiveController.clearCatalogCache()
                    a.toast(if (norm.isEmpty()) "已关闭 udpxy 组播重写" else "已保存组播网关：$norm")
                    a.refresh()
                } catch (ex: Exception) {
                    a.toast(a.message(ex))
                }
            }
        if (current.isNotEmpty()) {
            builder.setNeutralButton("清除网关") { _, _ ->
                prefs.edit().remove(Prefs.LIVE_UDPXY_URL).apply()
                LiveController.clearCatalogCache()
                a.toast("已清除 udpxy 组播网关")
                a.refresh()
            }
        }
        builder.show()
    }

    @JvmStatic
    fun showEpgDialog(a: MainActivity?) {
        val prefs = a?.prefs ?: return
        if (a.isFinishing) return
        val panel = a.vertical()
        panel.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))
        val tip = a.text(
            "填写自定义 XMLTV 节目单地址（支持 .xml 与 .xml.gz，留空则自动读取 M3U 头部声明的 x-tvg-url）：",
            13f,
            MainActivity.MUTED,
        )
        panel.addView(tip)
        a.gap(panel, 10)
        val input = EditText(a)
        input.isSingleLine = true
        input.hint = "例如 https://…/epg.xml.gz"
        input.setHintTextColor(TvDesignTokens.TEXT_TERTIARY)
        input.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        input.textSize = 14f
        input.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        input.background = TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        input.setOnFocusChangeListener { _, focused ->
            input.background = TvV17Surface.rounded(
                TvDesignTokens.SURFACE_GLASS_HIGH,
                a.dp(12f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                a.dp(if (focused) 2f else 1f),
            )
        }
        val current = prefs.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        if (current.isNotEmpty()) {
            input.setText(current)
            input.setSelection(current.length)
        }
        panel.addView(
            TvQrInputHelper.wrap(a, input, "EPG 节目单地址"),
            LinearLayout.LayoutParams(-1, -2),
        )
        val builder = AppDialog.Builder(a)
            .setTitle("自定义 XMLTV 节目单 (EPG)")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    prefs.edit().remove(Prefs.LIVE_EPG_URL).apply()
                    LiveController.clearCatalogCache()
                    a.toast("已恢复使用列表自带 EPG")
                } else if (!Cms.isHttp(raw)) {
                    a.toast("请输入有效的 HTTP(S) XMLTV 地址")
                    return@setPositiveButton
                } else {
                    try {
                        val norm = Cms.normalizeHttp(raw)
                        prefs.edit().putString(Prefs.LIVE_EPG_URL, norm).apply()
                        LiveController.clearCatalogCache()
                        a.toast("已保存 EPG 节目单地址")
                    } catch (ex: Exception) {
                        a.toast(a.message(ex))
                        return@setPositiveButton
                    }
                }
                a.refresh()
            }
        if (current.isNotEmpty()) {
            builder.setNeutralButton("清除") { _, _ ->
                prefs.edit().remove(Prefs.LIVE_EPG_URL).apply()
                LiveController.clearCatalogCache()
                a.toast("已清除自定义 EPG")
                a.refresh()
            }
        }
        builder.show()
    }

    private fun liveDialogAction(
        a: MainActivity,
        label: String,
        primary: Boolean,
        onClick: Runnable,
    ): View {
        if (a.isTvDevice()) {
            val b = a.navButton(label, null, onClick)
            b.gravity = Gravity.CENTER
            return b
        }
        val btn = a.text(label, 13f, Color.WHITE)
        if (primary) btn.setTypeface(null, Typeface.BOLD)
        btn.gravity = Gravity.CENTER
        btn.setPadding(a.dp(14f), a.dp(11f), a.dp(14f), a.dp(11f))
        btn.background = TvV17Surface.rounded(
            if (primary) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
            a.dp(999f).toFloat(),
            if (primary) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE,
            a.dp(1f),
        )
        MobileDetailScreen.bindTouchFeedback(btn)
        btn.setOnClickListener { onClick.run() }
        return btn
    }

    @JvmStatic
    fun showLiveImportDialog(a: MainActivity?) {
        val prefs = a?.prefs ?: return
        if (a.isFinishing) return
        val panel = a.vertical()
        panel.setPadding(a.dp(4f), a.dp(6f), a.dp(4f), a.dp(4f))

        val savedList = LiveQualityPolicy.parseCustomSources(
            prefs.getString(Prefs.LIVE_SOURCES_JSON, ""),
            prefs.getString(Prefs.LIVE_URL, ""),
            prefs.getString(Prefs.LIVE_NAME, ""),
        )
        val tip = a.text(
            if (a.isTvDevice()) {
                "支持叠加导入多份 M3U / TXT (#genre#) / JSON 直播源；点击右侧二维码图标，手机扫码即可输入网址或直接上传文件："
            } else {
                "支持叠加导入多份 M3U / TXT (#genre#) / JSON 高清直播源（如 IPv6 源、组播源），同名频道将自动合并优选："
            },
            13f,
            MainActivity.MUTED,
        )
        panel.addView(tip)
        if (savedList.isNotEmpty()) {
            a.gap(panel, 6)
            val summary = StringBuilder("已添加自定义源（").append(savedList.size).append("）：")
            val previewCount = minOf(3, savedList.size)
            for (i in 0 until previewCount) {
                if (i > 0) summary.append(" · ")
                summary.append(savedList[i].name)
            }
            if (savedList.size > 3) summary.append(" …")
            panel.addView(a.text(summary.toString(), 12f, TvDesignTokens.TEXT_PRIMARY))
        }
        a.gap(panel, 10)

        val holder = arrayOfNulls<AppDialog>(1)
        val input = EditText(a)
        input.hint = "https://…/ipv6.m3u 或 #EXTM3U…（添加新直播源）"
        input.setHintTextColor(TvDesignTokens.TEXT_TERTIARY)
        input.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        input.textSize = 14f
        input.maxLines = 4
        input.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        input.background = TvV17Surface.rounded(TvDesignTokens.SURFACE_GLASS_HIGH, a.dp(12f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, a.dp(1f))
        input.setOnFocusChangeListener { _, focused ->
            input.background = TvV17Surface.rounded(
                TvDesignTokens.SURFACE_GLASS_HIGH,
                a.dp(12f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                a.dp(if (focused) 2f else 1f),
            )
        }
        panel.addView(
            TvQrInputHelper.wrapWithFileUpload(
                a,
                input,
                "直播源网址或文件",
                true,
                ".txt,.json,.m3u,.m3u8",
                "支持选择手机本地 TXT / JSON / M3U / M3U8 直播源文件直接导入电视（最大 8MB）",
                { fileName, data -> importLiveFileBytesSync(a, fileName, data) },
                { holder[0]?.dismiss() },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(panel, 12)

        panel.addView(
            liveDialogAction(
                a,
                "选择本地直播源文件 (TXT / M3U / JSON)",
                false,
                Runnable {
                    holder[0]?.dismiss()
                    pickLiveSource(a)
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(panel, 8)

        val udpxyCur = prefs.getString(Prefs.LIVE_UDPXY_URL, "").orEmpty()
        panel.addView(
            liveDialogAction(
                a,
                if (udpxyCur.isEmpty()) "配置路由器 udpxy 组播转单播网关" else "udpxy 网关：$udpxyCur",
                false,
                Runnable {
                    holder[0]?.dismiss()
                    showUdpxyDialog(a)
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(panel, 8)

        val cfg = a.config
        if (cfg != null) {
            try {
                val embedded = LiveCatalog.sources(cfg.raw, a.configOrigin)
                if (embedded.isNotEmpty()) {
                    panel.addView(
                        liveDialogAction(
                            a,
                            "管理订阅自带直播源",
                            false,
                            Runnable {
                                val feedList = a.vertical()
                                for (feed in embedded) {
                                    val id = LiveController.liveFeedId(feed)
                                    val choice = a.navButton("", "feed-$id", Runnable {})
                                    val refreshLabel = Runnable {
                                        val disabledSet = prefs.getStringSet(
                                            Prefs.TV_DISABLED_LIVE_FEEDS,
                                            emptySet(),
                                        ) ?: emptySet()
                                        val prefix = if (disabledSet.contains(id)) "已停用 · " else "已启用 · "
                                        choice.text = prefix + feed.owner + " · " + feed.name
                                    }
                                    refreshLabel.run()
                                    choice.setOnClickListener {
                                        val currentSet = prefs.getStringSet(
                                            Prefs.TV_DISABLED_LIVE_FEEDS,
                                            emptySet(),
                                        ) ?: emptySet()
                                        val disabled = HashSet<String>(currentSet)
                                        if (!disabled.remove(id)) disabled.add(id)
                                        prefs.edit()
                                            .putStringSet(Prefs.TV_DISABLED_LIVE_FEEDS, disabled)
                                            .apply()
                                        LiveController.invalidateFeedCache()
                                        refreshLabel.run()
                                    }
                                    feedList.addView(choice)
                                }
                                AppDialog.Builder(a)
                                    .setTitle("订阅自带直播源")
                                    .setView(feedList)
                                    .setPositiveButton("完成", null)
                                    .show()
                            },
                        ),
                    )
                }
            } catch (_: Exception) {
            }
        }
        val epgCur = prefs.getString(Prefs.LIVE_EPG_URL, "").orEmpty()
        panel.addView(
            liveDialogAction(
                a,
                if (epgCur.isEmpty()) "配置自定义 XMLTV 节目单 (EPG)" else "自定义 EPG：已配置",
                false,
                Runnable {
                    holder[0]?.dismiss()
                    showEpgDialog(a)
                },
            ),
            LinearLayout.LayoutParams(-1, -2),
        )

        val builder = AppDialog.Builder(a)
            .setTitle("导入或管理直播源")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setPositiveButton("添加输入内容") { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isEmpty()) {
                    a.toast("请输入直播源网址或内容")
                    return@setPositiveButton
                }
                importLiveTextOrUrl(a, raw)
            }
        if (savedList.isNotEmpty()) {
            builder.setNeutralButton("管理/移除 (${savedList.size})") { _, _ ->
                showManageCustomLiveSourcesDialog(a, savedList)
            }
        }
        holder[0] = builder.create()
        holder[0]?.show()
    }

    private fun showManageCustomLiveSourcesDialog(
        a: MainActivity,
        savedList: List<LiveQualityPolicy.CustomLiveSource>,
    ) {
        val prefs = a.prefs ?: return
        if (a.isFinishing) return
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
                if (a.isFinishing) return@post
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
                    if (a.isFinishing) return@post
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
                        if (a.isFinishing) return@post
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
                    if (a.isFinishing) return@post
                    upsertCustomLiveSource(a, savedName, savedUrl)
                    a.toast("直播源添加成功（共 $count 个频道）")
                    a.refresh()
                }
            } catch (e: Exception) {
                a.ui?.post {
                    if (a.isFinishing) return@post
                    a.toast("直播源导入失败：${a.message(e)}")
                }
            }
        }
    }
}
