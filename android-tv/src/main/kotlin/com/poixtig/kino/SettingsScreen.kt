// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.poixtig.kino.glass.GlassworkSurface
import com.poixtig.kino.hud.PlayerHudPrefs
import java.io.IOException
import java.io.InputStream
import org.json.JSONObject

/** Remote-friendly settings. Each row changes a setting consumed by the app. */
internal class SettingsScreen(@JvmField val a: MainActivity) {
    private val composeRowScratchBody: LinearLayout by lazy { LinearLayout(a) }
    fun page(title: String, subtitle: String) { a.renderPage(title, subtitle) }
    private var composeRowSink: MutableList<com.poixtig.kino.compose.ComposeSettingRow>? = null

    fun interface AccountChoice {
        fun accept(index: Int)
    }

    fun handleTvBackToCategoryRail(): Boolean = false

    fun registerTvRightControl(control: View?) {
        // No-op: Settings is single-track Jetpack Compose.
    }

    private fun renderTvCategoryRows(catIndex: Int) {
        when (catIndex) {
            TV_CAT_SOURCES -> tvSourcesRows()
            TV_CAT_PLAYBACK -> tvPlaybackRows()
            TV_CAT_SUBTITLE_DANMU -> tvSubtitleDanmuRows()
            TV_CAT_APPEARANCE -> tvAppearanceRemoteRows()
            TV_CAT_DATA_SYNC -> tvDataSyncRows()
            TV_CAT_UPDATES -> tvUpdatesDiagRows()
            else -> tvSourcesRows()
        }
    }

    fun tvSectionHeader(title: String) {
        composeRowSink?.let { sink ->
            sink.add(com.poixtig.kino.compose.ComposeSettingRow.Section(title))
            return
        }
        val head = a.text(title, 14f, 0x99a5a5ae.toInt())
        head.tag = "settings-section:$title"
        head.setTypeface(null, Typeface.BOLD)
        head.isFocusable = false
        head.isClickable = false
        head.setPadding(a.dp(6f), a.dp(10f), a.dp(6f), a.dp(8f))
        a.body?.addView(head, LinearLayout.LayoutParams(-1, -2))
    }

    fun updateTvCategoryRenderBinding(catIndex: Int) {
        val current = a.current ?: return
        val catId = TvSettingsRegistry.specAt(catIndex).id
        current.render = Runnable { SettingsScreen(a).openTvCategoryById(catId, null, false) }
    }

    private fun tvUpdatesDiagRows() {
        val cachedProfile = com.poixtig.kino.KinoDeviceProfiler.probeCached()
        if (cachedProfile == null) {
            com.poixtig.kino.KinoDeviceProfiler.probeAsync(a) {
                com.poixtig.kino.compose.KinoComposeSettingsScreen.tryRefreshInPlace(a, TV_CAT_UPDATES)
            }
        }
        val healthDetail = cachedProfile?.let { prof ->
            val preset = com.poixtig.kino.KinoSmartAdvisor.buildPreset(prof)
            val pending = com.poixtig.kino.KinoSmartAdvisor.computeDiffs(a.hostPrefs, preset).count { it.isDifferent }
            if (pending > 0) "${prof.summaryLine} · 有 $pending 项可一键优化"
            else "${prof.summaryLine} · 已达推荐配置"
        } ?: "检测本机内存、GPU、硬解能力与插件适配度，支持一键应用推荐配置"
        link("设备体检与智能推荐", healthDetail, "settings-device-health") {
            com.poixtig.kino.compose.KinoComposeDeviceHealthModal.show(a) { a.refresh() }
        }
        val updates = UpdateManager.get(a)
        val installed = UpdateManager.installedVersion(a)
        val rel = updates.available
        val statusDetail =
            when {
                updates.busy ->
                    updates.message + if (updates.percent >= 0) " · ${updates.percent}%" else ""
                rel != null -> "发现应用新版 ${rel.version} · ${updates.message}"
                else -> "当前应用版本 $installed · ${updates.message}（刷新片源请去「片源与直播」）"
            }
        link(
            if (rel != null) {
                if (updates.ready()) "软件更新 · 立即安装 ${rel.version}" else "软件更新 · 新版 ${rel.version}"
            } else {
                "软件更新"
            },
            statusDetail,
            "settings-update-action",
        ) {
            if (updates.busy) {
                updates.cancel()
                a.refresh()
            } else if (updates.ready() || rel != null) {
                open { UpdateScreen(a).show() }
            } else {
                updates.check(true)
                open { UpdateScreen(a).show() }
            }
        }
        link("自动更新策略", UpdateScreen.modeName(updates.mode()), "settings-update-mode") {
            val modes = arrayOf("notify", "download", "off")
            AppDialog.Builder(a)
                .setTitle("软件更新方式")
                .setMessage("自动检查至少间隔六小时，仅在应用首页运行时发起。播放过程中不弹出更新窗口；安装始终由你确认。")
                .setSingleChoiceItems(
                    arrayOf("自动检查并提醒", "自动下载后提醒", "仅手动检查"),
                    modes.indexOf(updates.mode()),
                ) { _, n ->
                    updates.setMode(modes[n])
                    a.refresh()
                }
                .setNegativeButton("返回", null)
                .show()
        }
        link("运行日志", "查看本机最近异常与诊断记录", "settings-logs", Runnable(::diagnostics))
        if (!a.privateMode) {
            val pendingCrashes = CrashReportStore.loadUnsubmittedReports(a.filesDir).size
            val crashSub =
                if (pendingCrashes > 0) {
                    "待提交 $pendingCrashes 条崩溃日志 · 自动提交 GitHub Issue / 扫码导出"
                } else {
                    "闪退自动留痕，支持一键提交 GitHub Issue 或扫码导出脱敏日志"
                }
            link("崩溃日志与问题反馈", crashSub, "settings-crash-feedback") {
                CrashReportDialog.show(a, true)
            }
        }
        a.paragraph(
            "版本 $installed。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。",
        )
    }

    fun link(title: String, detail: String, key: String, action: Runnable) {
        composeRowSink?.let { sink ->
            sink.add(
                com.poixtig.kino.compose.ComposeSettingRow.Action(
                    key = key,
                    title = title,
                    subtitle = detail,
                    onClick = { action.run() },
                ),
            )
            return
        }
        // Legacy View fallback removed: Settings is single-track Jetpack Compose.
    }

    fun open(page: Runnable) {
        a.open(MainActivity.Screen(page), true)
    }

    fun show() {
        val savedCat = a.prefs?.getString(Prefs.TV_SETTINGS_LAST_CATEGORY, "") ?: ""
        val initialCatId = TvSettingsRegistry.resolveInitialHomeEntryCategory(savedCat)
        openTvCategoryById(initialCatId, null, false)
    }

    fun openTvCategoryById(
        categoryIdOrLegacy: String?,
        targetRowTag: String?,
        directEntry: Boolean,
    ) {
        val idx = TvSettingsRegistry.resolveCategoryIndex(categoryIdOrLegacy)
        if (!directEntry && a.prefs != null) {
            a.prefs
                .edit()
                .putString(
                    Prefs.TV_SETTINGS_LAST_CATEGORY,
                    TvSettingsRegistry.specAt(idx).id,
                )
                .apply()
        }
        if (targetRowTag.isNullOrBlank() &&
            com.poixtig.kino.compose.KinoComposeSettingsScreen.tryRefreshInPlace(a, idx)
        ) {
            return
        }
        a.renderDirectTvPage()
        com.poixtig.kino.compose.KinoComposeSettingsScreen.mount(
            settings = this,
            initialCategoryIndex = idx,
            targetRowTag = targetRowTag?.trim()?.ifEmpty { null },
            collectRows = { catIdx ->
                val out = ArrayList<com.poixtig.kino.compose.ComposeSettingRow>()
                val prevSink = composeRowSink
                val prevBody = a.body
                composeRowSink = out
                a.body = composeRowScratchBody
                try {
                    renderTvCategoryRows(catIdx)
                } finally {
                    composeRowScratchBody.removeAllViews()
                    composeRowSink = prevSink
                    a.body = prevBody
                }
                out
            },
        )
        updateTvCategoryRenderBinding(idx)
    }

    private fun hasConfiguredSites(): Boolean {
        val sites = a.config?.sites
        return !sites.isNullOrEmpty()
    }

    private fun tvSourcesRows() {
        val configured = hasConfiguredSites()
        if (configured) {
            link("管理订阅", "切换订阅、多源合并自动分组或管理线路", "settings-source-manager") {
                a.chooseOrImport()
            }
            link("导入订阅", "手机扫码、遥控输入或本地包（支持多行地址自动分组）", "settings-import") {
                a.importDialog()
            }
        } else {
            link("导入订阅", "手机扫码、遥控输入或本地包（首次使用请先导入配置源）", "settings-import") {
                a.importDialog()
            }
            link("管理订阅", "切换订阅、多源合并自动分组或管理线路", "settings-source-manager") {
                a.chooseOrImport()
            }
        }
        if (!a.privateMode) {
            link("片库视图", "浏览已连接的媒体库，或切换到订阅片源", "settings-library-view") {
                TvMediaLibraryPicker.chooseView(a)
            }
        }
        link("搜索源核验", "一键核验全部可搜索源，自动跳过异常和重复项", "settings-source-check") {
            TvSourceCheckDialog.show(a)
        }
        link(
            "全局手机伴侣（按需配对 · 扫码同步）",
            "按需开启并生成 128 位配对令牌，支持遥控、搜索、源/线路管理、多仓订阅与日志导出",
            "settings-qr-remote-console",
        ) {
            KinoCompanionServer.showQrDialog(a)
        }
        toggle("开机自动启用手机伴侣服务", Prefs.COMPANION_AUTO_START, false) {
            val autoStart = a.prefs.getBoolean(Prefs.COMPANION_AUTO_START, false)
            if (autoStart && !a.privateMode) {
                KinoCompanionServer.start(a)
            } else {
                KinoCompanionServer.stop()
            }
        }
        link(
            "立即刷新全部订阅源",
            SourceController.subscriptionAutoUpdateSummary(a) + "（刷新片源列表，非软件升级）",
            "settings-refresh-subs",
        ) {
            SourceController.runDailyAutoUpdateIfNeeded(a, true)
        }
        link("电视直播源", "导入或管理多份 M3U / TXT / JSON 直播源", "settings-live-import") {
            SourceController.showLiveImportDialog(a)
        }
        val epgAddr = a.prefs.getString(Prefs.LIVE_EPG_URL, "") ?: ""
        link(
            "节目单 (EPG)",
            if (epgAddr.isEmpty()) "支持 .xml / .xml.gz 节目单与回看时移（默认读取列表 x-tvg-url）" else "当前：$epgAddr",
            "settings-live-epg",
        ) {
            SourceController.showEpgDialog(a)
        }
        toggle("导入的订阅源每天自动更新", Prefs.SUBSCRIPTION_AUTO_UPDATE, true, null)
        val depotCount = a.config?.depots?.length() ?: 0
        if (depotCount > 1) {
            link(
                "切换影视仓线路",
                "当前订阅包含 $depotCount 个子仓库，点击切换",
                "settings-depots",
            ) {
                SourcePicker.showWarehouses(a)
            }
        }
        link("网盘与账号", "网盘扫码登录、凭据与网盘顺序（由配置提供）", "settings-accounts") {
            AccountPanel.show(a, null)
        }
        link("挂载 AList 网盘 / 媒体库", AlistAccounts.statusSummary(a), "settings-alist-mount") {
            AlistAccounts.openManager(a) { a.refresh() }
        }
        link("存储权限（网盘扫码 Cookie 保存）", a.storagePermissionStatusText(), "settings-storage-permission") {
            if (Build.VERSION.SDK_INT >= 30) {
                a.openTvStoragePermissionSettings()
            } else {
                a.requestRuntimeStoragePermission { a.refresh() }
            }
        }
        link("TMDB 高清剧照与官方艺术字", TvTmdbArtworkClient.statusSummary(a), "settings-tmdb-artwork") {
            TvTmdbArtworkClient.showSettingsDialog(a) { a.refresh() }
        }
        link("MDBList 多元评分", TvMdbListClient.statusSummary(a), "settings-mdblist-ratings") {
            TvMdbListClient.showSettingsDialog(a) { a.refresh() }
        }

        val buildAdvancedRows = Runnable {
            tvSectionHeader("高级")
            ints(
                "同时搜索的来源数",
                Prefs.SEARCH_THREADS,
                arrayOf("2 个 · 轻量", "4 个 · 均衡", "6 个 · 快速", "8 个 · 极速"),
                intArrayOf(2, 4, 6, 8),
                8,
            )
            ints(
                "单个来源等待时间",
                Prefs.SEARCH_TIMEOUT,
                arrayOf("6 秒 · 极速", "10 秒 · 均衡", "20 秒 · 宽松", "30 秒"),
                intArrayOf(6, 10, 20, 30),
                10,
            )
            toggle("异步 JS 源 WebView 兜底引擎", Prefs.WEBVIEW_JS_FALLBACK, true) { a.closeEngines() }
            toggle("启用来源扩展", Prefs.EXPERIMENTAL_CSP, true) { a.closeEngines() }
            toggle("仅允许 HTTPS 插件", Prefs.ONLY_ALLOW_HTTPS_PLUGINS, false) { a.closeEngines() }
            val udpxyAddr = a.prefs.getString(Prefs.LIVE_UDPXY_URL, "") ?: ""
            link(
                "组播转单播网关 (udpxy)",
                if (udpxyAddr.isEmpty()) {
                    "配置路由器 udpxy / rtp2httpd 地址播放原画 1080i50 / 4K 组播源"
                } else {
                    "当前：$udpxyAddr"
                },
                "settings-live-udpxy",
            ) {
                SourceController.showUdpxyDialog(a)
            }
            toggle("直播优先最高画质与 IPv6", Prefs.LIVE_HIGH_QUALITY, true, null)
            toggle("跨源同名频道智能聚合", Prefs.LIVE_MERGE_SOURCES, true, null)
            toggle("直播 1080i 隔行抗撕裂优化", Prefs.LIVE_DEINTERLACE_1080I, true, null)
            toggle("直播右上角常显时间", Prefs.TV_LIVE_TOP_RIGHT_CLOCK, true, null)
        }
        buildAdvancedRows.run()
    }

    private fun tvPlaybackRows() {
        toggle(
            "MPV · HDMI 音频直通",
            "仅透传 HDMI 设备声明支持的音轨；关闭后由电视解码",
            Prefs.TV_MPV_PASSTHROUGH,
            false,
            null,
        )
        // 电视端每次进入剧集默认 1.0× 原速（同剧连播保持，返回主页自动重置）
        if (kotlin.math.abs(com.poixtig.kino.core.KinoSettingsRepository.current(a).playSpeed - 1f) > 0.001f) {
            com.poixtig.kino.core.KinoSettingsRepository.setPlaySpeed(a, 1f)
        }
        toggle("内核预热", "启动后后台预加载解码与原盘代理，加快首帧起播", Prefs.PLAYER_PREWARM, true, null)
        toggle("进详情页自动播放", "进入详情页加载剧集后自动开始续播或第 1 集", Prefs.AUTO_PLAY_DETAIL, false, null)
        toggle("自动播放下一集", Prefs.AUTO_NEXT, true, null)
        ints(
            "常显片名艺术字",
            Prefs.TV_PLAYBACK_TITLE_LOGO_MODE,
            PlayerChrome.LOGO_MODES,
            intArrayOf(0, 1, 2),
            PlayerChrome.resolvePersistentLogoMode(a.prefs),
        )
        toggle(
            "纯净片源名称",
            "显示层自动屏蔽片源名中的花哨图标，仅保留源名称与规格/类型（不改原订阅数据）",
            Prefs.CLEAN_SOURCE_NAMES,
            true,
        ) {
            SourceDisplayName.refreshFromPrefs(a)
            SourcePicker.invalidatePickerCache()
        }
        ints(
            "艺术字位置",
            Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION,
            PlayerChrome.LOGO_POSITIONS,
            intArrayOf(0, 1, 2),
            0,
        )
        ints(
            "艺术字大小",
            Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE,
            PlayerChrome.LOGO_SIZES,
            intArrayOf(0, 1, 2),
            1,
        )
        toggle(
            "暂停时允许屏保",
            "开启后，暂停画面可由系统或桌面屏保接管；关闭后暂停时保持亮屏。",
            Prefs.TV_PAUSE_SCREENSAVER,
            true,
            null,
        )
        ints(
            "画面比例",
            Prefs.ASPECT,
            arrayOf("适应", "铺满", "16:9", "4:3", "裁切填充"),
            intArrayOf(0, 1, 2, 3, 4),
            0,
        )
        link(
            "跳过片头片尾",
            buildSkipSettingsSummary(),
            "setting-" + Prefs.VIDEO_SKIP_RECORDS,
            Runnable(::showUnifiedSkipSettingsMenu),
        )
        ints("循环播放", Prefs.REPEAT_MODE, arrayOf("关闭", "单集循环", "列表循环"), intArrayOf(0, 1, 2), 0)
        ints("音效", Prefs.AUDIO_EFFECT, arrayOf("原声", "影院", "人声清晰", "夜间模式"), intArrayOf(0, 1, 2, 3), 0)
        ints("音量增益（Volume Boost）", Prefs.LOUDNESS_BOOST, arrayOf("关闭 (0 dB)", "+3 dB", "+6 dB（推荐）", "+9 dB", "+12 dB", "+15 dB"), intArrayOf(0, 3, 6, 9, 12, 15), 0)
        ints("画面色彩", Prefs.PICTURE_EFFECT, arrayOf("原始", "明亮", "影院", "柔和"), intArrayOf(0, 1, 2, 3), 0)

        tvSectionHeader("兼容与缓冲")
        val playProfile = com.poixtig.kino.KinoDeviceProfiler.probeCached()
        val advisorSub = playProfile?.summaryLine ?: "自动检测电视硬件与解码能力，一键匹配缓冲、缓存与解码参数"
        link("硬件体检与一键优化", advisorSub, "settings-playback-advisor") {
            com.poixtig.kino.compose.KinoComposeDeviceHealthModal.show(a) { a.refresh() }
        }
        ints(
            "播放器内核",
            Prefs.PLAYER_ENGINE,
            arrayOf(
                "Exo (Media3 · 默认)",
                "MPV 高画质 (libmpv · HDR / Anime4K / ASS)",
                "IJK 兼容模式 (Media3 + FFmpeg)",
                "系统播放器",
            ),
            intArrayOf(0, 3, 2, 1),
            0,
        )
        ints("解码方式", Prefs.DECODER_MODE, arrayOf("自动", "硬件解码", "软件解码优先"), intArrayOf(0, 1, 2), 0)
        ints(
            "画面输出",
            Prefs.VIDEO_OUTPUT,
            arrayOf("保真输出 · HDR 与流畅度优先", "兼容输出 · 支持应用内调色"),
            intArrayOf(0, 1),
            0,
        )
        toggle("4K HDR 隧道模式", Prefs.TUNNELED_PLAYBACK, false, null)
        toggle("MPV HDR 自动峰值色调映射 (libplacebo)", Prefs.HDR_TONE_MAPPING, true, null)
        toggle("MPV Anime4K 实时超分滤镜", Prefs.ANIME4K_ENABLED, false, null)
        toggle("HLS 伪装分片实时修正代理", Prefs.HLS_PROXY_ENABLED, true, null)
        toggle("去除 m3u8 插播广告", "自动识别并跳过点播 m3u8 中混入的异源插播广告片段", Prefs.HLS_AD_STRIP, true, null)
        ints(
            "直链本地分块缓存",
            Prefs.MEDIA_CACHE_MB,
            arrayOf("关闭", "128 MB", "256 MB（默认）", "512 MB", "1024 MB"),
            intArrayOf(0, 128, 256, 512, 1024),
            256,
        )
        ints(
            "网盘传输模式",
            Prefs.NETDISK_TRANSPORT_MODE,
            arrayOf("自动（默认 · 自适应稳健/冲刺）", "稳健（6 通道 · 512 KiB）", "冲刺（8 通道 · 1 MiB）"),
            intArrayOf(0, 1, 2),
            0,
        )
        toggle("Rust 高速流媒体引擎（实验 · 异常自动回退）", Prefs.RUST_STREAM_ENGINE, false, null)
        toggle("杜比视界 P7→P8.1 实时转换（MKV / MP4）", Prefs.ISO_DV_P7_TO_P81, true, null)
        ints(
            "自动帧率匹配（AFR）",
            Prefs.AUTO_FRAME_RATE_MODE,
            arrayOf("仅无缝（默认 · 不黑屏）", "完整匹配（23.976/24/25/50Hz · 含音频防掉线）", "关闭"),
            intArrayOf(0, 1, 2),
            0,
        )
        ints(
            "网络缓冲",
            Prefs.BUFFER_SECONDS,
            arrayOf("50 秒（默认 · 均衡）", "100 秒 · 弱网预载", "150 秒 · 极限抗抖（受内存上限约束）"),
            intArrayOf(50, 100, 150),
            50,
        )
        toggle("优先使用兼容音频解码", Prefs.SOFTWARE_AUDIO, false, null)
        toggle("优先选择 AAC 音轨", Prefs.PREFER_AAC, false, null)
        link("解码组件", "查看本机已加载的音频与视频扩展", "settings-decoders") { open(Runnable(::decoders)) }
        a.paragraph(
            "看片有画无声或音画不同步时可开启「兼容音频解码」（不影响视频硬解）；部分旧电视或回音壁播放杜比多声道无声时，可开启「优先选择 AAC 音轨」。",
        )
    }

    private fun openDanmuPanelFromSettings() {
        DanmuSettingsPanel.showAppDialog(a, a.isTvDevice(), null) {
            if (!a.isFinishing && (Build.VERSION.SDK_INT < 17 || !a.isDestroyed)) {
                a.refresh()
            }
        }
    }

    private fun tvSubtitleDanmuRows() {
        toggle("自动加载片源弹幕", "片源自带弹幕可独立使用，无需配置自定义服务（以后播放沿用）", Prefs.DANMAKU_DEFAULT, true, null)
        val dmCfg = DanmuSettingsPanel.loadConfig(a, a.isTvDevice())
        val dmSummary = DanmuSettingsPanel.formatConfigSummary(dmCfg)
        link("弹幕服务与偏好", dmSummary, "setting-danmu-panel", Runnable(::openDanmuPanelFromSettings))
        val subCfg = com.poixtig.kino.core.KinoSettingsRepository.current(a)
        val subSize = subCfg.subtitleSizeSp
        val subBottom = subCfg.subtitleBottomPct
        val subStyle = subCfg.subtitleStyle
        link(
            "字幕外观与排版",
            "字号 $subSize · 高度 ${subBottom}dp · ${SubtitleOverlayView.STYLE_LABELS[subStyle]}",
            "setting-" + Prefs.SUBTITLE_SIZE,
        ) {
            PlaybackControls.showSubtitleAdjuster(a, null) { a.refresh() }
        }
        ints(
            "默认音轨偏好",
            Prefs.AUDIO_TRACK_PREFERENCE,
            arrayOf("智能原声（优先影片原声，避开解说音轨）", "优先中文 / 国语", "优先原声 / 片源默认"),
            intArrayOf(0, 1, 2),
            0,
        )
        a.paragraph("片源自带弹幕、插件推送弹幕与本地弹幕文件均可独立使用，无需配置自定义服务地址；填写自定义服务后仅在片源未提供弹幕时参与匹配。")
    }

    private fun tvAppearanceRemoteRows() {
        addTvHomeSectionsCapsuleCard()
        toggle("选集详情卡", "显示每集剧照和小结，关闭后使用原版集数按钮", Prefs.TV_EPISODE_CARDS, true, null)
        toggle(
            "在线补充分集资料",
            "公开剧集缺少资料时，查询 TMDB 或 TVmaze；个人媒体库沿用自身资料",
            Prefs.TV_EPISODE_METADATA,
            true,
            null,
        )
        link("分集资料来源", "TVmaze · CC BY-SA，查看来源与授权", "setting-episode-credits") {
            try {
                a.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://www.tvmaze.com/api#licensing")),
                )
            } catch (_: ActivityNotFoundException) {
                AppDialog.Builder(a)
                    .setTitle("TVmaze · CC BY-SA")
                    .setMessage(
                        "分集原文及剧照来源于 TVmaze。资料授权与归属：https://www.tvmaze.com/api#licensing",
                    )
                    .setPositiveButton("关闭", null)
                    .show()
            }
        }
        toggle("详情页海报背景", "关闭后直接显示剧集信息和播放操作", Prefs.TV_DETAIL_ARTWORK, true, null)
        addDockPositionRow()
        link("自定义导航栏顺序与名称", TvNavConfig.summaryLabel(a), "setting-tv-nav-custom") {
            TvNavCustomizeDialog.show(a) { a.refresh() }
        }
        addTvBackgroundStudioInline(true)
        ints(
            "播放界面样式",
            Prefs.TV_PLAYER_STYLE,
            arrayOf("极简无框影院（默认）", "专业双层无大框仪表面板"),
            intArrayOf(0, 1),
            0,
        )
        val modernPlayerStyle = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0
        link(
            "播放工具条按钮顺序",
            TvPlayerToolbarOrder.settingsSummary(
                a.prefs.getString(Prefs.TV_PLAYER_TOOLBAR_ORDER, ""),
                modernPlayerStyle,
            ),
            "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER,
            Runnable(::showTvToolbarOrderDialog),
        )
        addUiScaleRow()
        ints(
            "导航栏字体与按钮大小",
            Prefs.NAV_SCALE_PERCENT,
            arrayOf("紧凑 · 85%", "标准 · 100%", "偏大 · 115%", "大号 · 130%", "特大 · 140%"),
            intArrayOf(85, 100, 115, 130, 140),
            100,
        )
        ints(
            "每行海报",
            Prefs.HOME_COLUMNS,
            arrayOf("最多 5 张 · 舒展", "最多 6 张", "最多 7 张", "最多 8 张"),
            intArrayOf(5, 6, 7, 8),
            5,
        )
        addGlassTierRow()
        toggle("遥控焦点轻触音效", Prefs.TV_FOCUS_SOUND, true) {
            TvFocusSound.invalidateEnabledCache()
        }
        toggle("减少透明效果", Prefs.REDUCED_TRANSPARENCY, false) {
            GlassworkSurface.invalidateBackdrop(a.root)
        }
        toggle("减少动态效果", Prefs.REDUCED, false) {
            a.reduced = a.prefs.getBoolean(Prefs.REDUCED, false)
        }

        tvSectionHeader("播放页界面与提示")
        toggle("播放中右上角显示进度与时间", Prefs.TV_PLAYER_TOP_RIGHT_HUD, true, null)
        link(
            "播放中底部细进度条",
            if (PlayerHudPrefs.isSlimProgressEnabled(a)) "开启" else "关闭",
            "setting-" + PlayerHudPrefs.KEY_SLIM_PROGRESS,
        ) {
            PlayerHudPrefs.setSlimProgressEnabled(a, !PlayerHudPrefs.isSlimProgressEnabled(a))
            a.refresh()
        }
        link(
            "起播画质规格提示",
            if (PlayerHudPrefs.isStartSpecHudEnabled(a)) "开启" else "关闭",
            "setting-" + PlayerHudPrefs.KEY_START_SPEC_HUD,
        ) {
            PlayerHudPrefs.setStartSpecHudEnabled(a, !PlayerHudPrefs.isStartSpecHudEnabled(a))
            a.refresh()
        }
    }

    private fun addDockPositionRow() {
        val currentDockStyle = if (a.useLeftDock()) 1 else 0
        val dockLabels = arrayOf("顶部极简顶栏（推荐）", "左侧悬浮图标轨")
        link("首页导航栏位置", dockLabels[currentDockStyle], "setting-" + Prefs.TV_DOCK_POSITION) {
            AppDialog.Builder(a)
                .setTitle("首页导航栏位置")
                .setMessage(
                    "顶部极简无框顶栏在下滚时自动渐隐，按上键瞬间唤出；左侧悬浮图标轨未聚焦时仅展示极窄线性图标，按左键丝滑展开。",
                )
                .setSingleChoiceItems(dockLabels, currentDockStyle) { _, which ->
                    val ed = a.prefs.edit()
                    if (which == 0) {
                        ed.putInt(Prefs.TV_NAVIGATION_MODE, 0).putInt(Prefs.TV_DOCK_POSITION, 1)
                    } else {
                        ed.putInt(Prefs.TV_NAVIGATION_MODE, 1)
                    }
                    ed.apply()
                    a.refresh()
                }
                .setNegativeButton("返回", null)
                .show()
        }
    }

    private fun addUiScaleRow() {
        val currentPercent = com.poixtig.kino.core.KinoSettingsRepository.current(a).uiScalePercent
        link(
            "界面大小",
            "${TvLayoutPolicy.percent(currentPercent)}% · 按钮、文字与图标一起调整",
            "setting-ui_scale_percent",
        ) {
            val scaleLabels = arrayOf("标准 · 自动适配", "放大 · 110%", "更大 · 120%")
            val scaleValues = intArrayOf(100, 110, 120)
            val saved = com.poixtig.kino.core.KinoSettingsRepository.current(a).uiScalePercent
            val curScale =
                when (saved) {
                    120 -> 2
                    110 -> 1
                    else -> 0
                }
            AppDialog.Builder(a)
                .setTitle("界面大小")
                .setMessage("标准会自动适配屏幕分辨率。观看距离较远时可放大；选择后界面重新载入。")
                .setSingleChoiceItems(scaleLabels, curScale) { _, n ->
                    com.poixtig.kino.core.KinoSettingsRepository.setUiScalePercent(a, scaleValues[n])
                    a.recreate()
                }
                .setNegativeButton("返回", null)
                .show()
        }
    }

    private fun addGlassTierRow() {
        val savedGlassPref = TvGlassTier.clampPref(a.prefs.getInt(Prefs.TV_GLASS_TIER, 0))
        val effectiveGlass = TvGlassTier.currentTier(a)
        link(
            "界面毛玻璃质感",
            TvGlassTier.tierSummaryLabel(savedGlassPref, effectiveGlass),
            "setting-" + Prefs.TV_GLASS_TIER,
        ) {
            val labels =
                arrayOf(
                    "自动推荐（按系统版本与内存智能分级）",
                    "影院通透玻璃（多层镜面高光与静态景深）",
                    "平衡柔光玻璃（Android 6.0+ 全机型流畅）",
                    "极简高对比（省电 / 低内存盒子推荐）",
                )
            AppDialog.Builder(a)
                .setTitle("界面毛玻璃质感")
                .setMessage("为保证遥控滑动稳定 60fps，仅对导航栏、播控卡片与弹窗应用液态玻璃高光；低内存设备自动省电降级。")
                .setSingleChoiceItems(labels, savedGlassPref) { _, n ->
                    a.prefs.edit().putInt(Prefs.TV_GLASS_TIER, n).apply()
                    GlassworkSurface.invalidateBackdrop(a.root)
                    a.refresh()
                }
                .setNegativeButton("返回", null)
                .show()
        }
    }

    private fun tvDataSyncRows() {
        SettingsScreenDriveAndWallpaperSupport.tvDataSyncRows(this)
    }

    fun decoders() {
        AppDialog.Builder(a)
            .setTitle("解码组件")
            .setMessage("组件随应用安装，无需另外下载解码包。\n\n" + DecoderSupport.description())
            .setPositiveButton("确定", null)
            .show()
    }

    fun openConfigSiteHome(targetSite: Cms.Site) {
        a.prefs.edit().putString(Prefs.SELECTED_SITE, targetSite.key).apply()
        a.back.clear()
        a.open(MainActivity.Screen { a.home() }, false)
    }

    fun showAccountActionPicker(
        title: String,
        subtitle: String?,
        labels: Array<String>,
        handleChoice: AccountChoice,
    ) {
        AppDialog.Builder(a)
            .setTitle(title)
            .setItems(labels) { _, which -> handleChoice.accept(which) }
            .setNegativeButton("关闭", null)
            .show()
    }

    fun openDirectDriveConfigAction(
        targetSite: Cms.Site,
        driveKey: String,
        toggleEnableOnly: Boolean,
    ) {
        SettingsScreenDriveAndWallpaperSupport.openDirectDriveConfigAction(
            this,
            targetSite,
            driveKey,
            toggleEnableOnly,
        )
    }

    fun showDynamicVideoPicker(targetSite: Cms.Site, title: String, videos: List<Cms.Video>) {
        KinoSettingsAccountRouter.showDynamicVideoPicker(this, targetSite, title, videos)
    }

    fun openDynamicConfigCategory(targetSite: Cms.Site, cat: Cms.Category) {
        KinoSettingsAccountRouter.openDynamicConfigCategory(this, targetSite, cat)
    }

    fun openDynamicConfigSiteAction(targetSite: Cms.Site, action: String?) {
        KinoSettingsAccountRouter.openDynamicConfigSiteAction(this, targetSite, action)
    }

    @JvmOverloads
    fun accountAction(action: String, explicitConfigSite: Cms.Site? = null) {
        KinoSettingsAccountRouter.accountAction(this, action, explicitConfigSite)
    }

    fun applyTvBackgroundMode(mode: Int) {
        val clamped = Prefs.clampBgMode(mode)
        a.prefs
            .edit()
            .putInt(Prefs.TV_BG_MODE, clamped)
            .putBoolean(Prefs.WALLPAPER_ENABLED, clamped == Prefs.BG_MODE_WALLPAPER)
            .putBoolean(
                Prefs.HOME_AMBIENT,
                clamped == Prefs.BG_MODE_ADAPTIVE || clamped == Prefs.BG_MODE_GRADIENT,
            )
            .apply()
        a.refresh()
    }

    fun makeStudioPill(label: String, tag: String, active: Boolean, onClick: Runnable): Button {
        val b = a.button(label, tag, onClick)
        b.isSingleLine = true
        b.minWidth = 0
        b.minimumWidth = 0
        b.textSize = 14f
        b.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
        b.minHeight = a.dp(40f)
        b.minimumHeight = a.dp(40f)
        b.setPadding(a.dp(16f), a.dp(8f), a.dp(16f), a.dp(8f))
        val restBg = if (active) 0x36FFFFFF else 0x16FFFFFF
        val restStroke = if (active) 0x88F5F5F7.toInt() else 0x24FFFFFF
        val strokePx = maxOf(1, a.dp(1f))
        val pillBg = TvSurface.rounded(restBg, a.dp(20f).toFloat(), restStroke, strokePx)
        b.background = pillBg
        b.setTextColor(MainActivity.WHITE)
        val pillSpring =
            FocusMotion.bindCustomSpring(a, b, 1.042f) { p ->
                pillBg.setColor(FocusMotion.lerpColor(restBg, 0xfff5f5f7.toInt(), p))
                pillBg.setStroke(strokePx, FocusMotion.lerpColor(restStroke, 0xffffffff.toInt(), p))
                b.setTextColor(FocusMotion.lerpColor(MainActivity.WHITE, 0xff101013.toInt(), p))
            }
        b.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            pillSpring.setFocused(focused)
        }
        return b
    }

    private fun addTvHomeSectionsCapsuleCard() {
        if (composeRowSink != null) {
            link(
                "首页精选栏目显示",
                TvHomeSections.summaryLabel(a),
                TvHomeSections.SETTINGS_GROUP_TAG,
            ) {
                val specs = TvHomeSections.ALL_SPECS
                val labels = Array(specs.size) { i ->
                    val sp = specs[i]
                    val on = TvHomeSections.isVisible(a, sp.id)
                    if (on) "●  ${sp.title}" else "${sp.title}  ·  已隐藏"
                }
                AppDialog.Builder(a)
                    .setTitle("首页精选栏目显示")
                    .setMessage("点击任意栏目即可切换显示或隐藏（至少保留 1 个栏目）")
                    .setItems(labels) { d, which ->
                        TvDialogFocusCoordinator.safeDismiss(d)
                        if (which in specs.indices) {
                            val sp = specs[which]
                            val next = !TvHomeSections.isVisible(a, sp.id)
                            if (!TvHomeSections.setVisible(a, sp.id, next)) {
                                a.toast("至少需要保留 1 个首页栏目")
                            } else {
                                a.toast(if (next) "已开启「${sp.title}」" else "已隐藏「${sp.title}」")
                                a.refresh()
                            }
                        }
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
            return
        }
        TvAppearanceStudioSupport.addTvHomeSectionsCapsuleCard(this)
    }

    private fun addTvBackgroundStudioInline(compact: Boolean) {
        if (composeRowSink != null) {
            val mode = HomeAmbient.effectiveBgMode(a)
            val modeLabel = when (mode) {
                Prefs.BG_MODE_DARK -> "纯黑影院背景"
                Prefs.BG_MODE_WALLPAPER -> "自定义壁纸背景"
                Prefs.BG_MODE_GRADIENT -> "静态柔光渐变"
                else -> "跟随海报柔光（推荐）"
            }
            link("背景柔光与壁纸", modeLabel, "settings-wallpaper") {
                val items = arrayOf(
                    "跟随海报柔光（推荐）",
                    "静态柔光渐变",
                    "纯黑影院背景",
                    "使用自定义壁纸",
                    "从本地导入壁纸图片",
                    "通过图片网址导入壁纸",
                )
                AppDialog.Builder(a)
                    .setTitle("背景柔光与壁纸")
                    .setItems(items) { d, which ->
                        TvDialogFocusCoordinator.safeDismiss(d)
                        when (which) {
                            0 -> applyTvBackgroundMode(Prefs.BG_MODE_ADAPTIVE)
                            1 -> applyTvBackgroundMode(Prefs.BG_MODE_GRADIENT)
                            2 -> applyTvBackgroundMode(Prefs.BG_MODE_DARK)
                            3 -> applyTvBackgroundMode(Prefs.BG_MODE_WALLPAPER)
                            4 -> pick(43, "image/*", false)
                            5 -> wallpaperUrl()
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
            return
        }
        TvAppearanceStudioSupport.addTvBackgroundStudioInline(this, compact)
    }

    fun wallpaper() {
        TvAppearanceStudioSupport.wallpaper(this)
    }

    fun showTvToolbarOrderDialog() {
        TvToolbarOrderDialog.showTvToolbarOrderDialog(a)
    }

    fun showTvToolbarOrderDialogForPlayer(onApplied: Runnable?, onBackToMore: Runnable?) {
        TvToolbarOrderDialog.showTvToolbarOrderDialogForPlayer(a, onApplied, onBackToMore)
    }

    fun confirm(title: String, action: Runnable) {
        AppDialog.Builder(a)
            .setTitle(title)
            .setNegativeButton("取消", null)
            .setPositiveButton("确定") { _, _ -> action.run() }
            .show()
    }

    fun diagnostics() {
        AppLog.setAppVersion(UpdateManager.installedVersion(a))
        val rawText = AppLog.dump()
        val displayText = if (rawText.isEmpty()) "当前运行正常，暂无异常或告警记录。" else rawText
        val lineCount = if (rawText.isEmpty()) 0 else rawText.count { it == '\n' } + 1
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "settings-runtime-log")

        val card = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xF20D1118.toInt())
                cornerRadius = a.dp(20f).toFloat()
                setStroke(kotlin.math.max(1, a.dp(1.2f)), 0x30FFFFFF)
            }
            setPadding(a.dp(28f), a.dp(22f), a.dp(28f), a.dp(22f))
        }

        val headerRow = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val titleView = android.widget.TextView(a).apply {
            text = "运行日志"
            setTextColor(0xFFF8FAFC.toInt())
            textSize = 20f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = android.widget.LinearLayout.LayoutParams(
                0,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            )
        }
        val metaBadge = android.widget.TextView(a).apply {
            text = if (lineCount > 0) "共 $lineCount 行 · 上下键滚动" else "暂无异常记录"
            setTextColor(0xFF94A3B8.toInt())
            textSize = 12f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x22FFFFFF)
                cornerRadius = a.dp(99f).toFloat()
            }
            setPadding(a.dp(12f), a.dp(5f), a.dp(12f), a.dp(5f))
        }
        headerRow.addView(titleView)
        headerRow.addView(metaBadge)
        card.addView(headerRow)

        val logScroll = android.widget.ScrollView(a).apply {
            isFocusable = true
            isFocusableInTouchMode = false
            isVerticalScrollBarEnabled = true
            isSmoothScrollingEnabled = true
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF070A10.toInt())
                cornerRadius = a.dp(14f).toFloat()
                setStroke(kotlin.math.max(1, a.dp(1f)), 0x26FFFFFF)
            }
            setPadding(a.dp(18f), a.dp(14f), a.dp(18f), a.dp(14f))
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            ).apply {
                topMargin = a.dp(16f)
                bottomMargin = a.dp(18f)
            }
            setOnFocusChangeListener { v, hasFocus ->
                (v.background as? android.graphics.drawable.GradientDrawable)?.setStroke(
                    kotlin.math.max(1, a.dp(if (hasFocus) 2f else 1f)),
                    if (hasFocus) 0xCCFFFFFF.toInt() else 0x26FFFFFF,
                )
            }
        }
        val logTextView = android.widget.TextView(a).apply {
            text = displayText
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(0xFFE2E8F0.toInt())
            textSize = 11.5f
            setLineSpacing(a.dp(4f).toFloat(), 1.15f)
            setTextIsSelectable(false)
        }
        logScroll.addView(logTextView)
        card.addView(logScroll)

        val btnRow = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (logScroll.id == View.NO_ID) logScroll.id = View.generateViewId()
        fun makeActionBtn(label: String, isPrimary: Boolean, onClick: () -> Unit): android.widget.Button =
            TvNativeDialogKit.createPillButton(
                a = a,
                label = label,
                selected = false,
                primary = isPrimary,
                textSizeSp = 14.5f,
                onClick = onClick,
            ).apply {
                id = View.generateViewId()
                layoutParams = android.widget.LinearLayout.LayoutParams(0, a.dp(44f), 1f)
            }

        val exportBtn = makeActionBtn("扫码导出", false) {
            TvDialogFocusCoordinator.safeDismiss(dlg)
            CrashReportDialog.showRuntimeLogQrDialog(a)
        }
        val clearBtn = makeActionBtn("清空记录", false) {
            AppLog.clear()
            a.toast("已清空运行日志")
            TvDialogFocusCoordinator.safeDismiss(dlg)
        }
        val closeBtn = makeActionBtn("关闭", false) {
            TvDialogFocusCoordinator.safeDismiss(dlg)
        }
        exportBtn.nextFocusRightId = clearBtn.id
        clearBtn.nextFocusLeftId = exportBtn.id
        clearBtn.nextFocusRightId = closeBtn.id
        closeBtn.nextFocusLeftId = clearBtn.id
        exportBtn.nextFocusUpId = logScroll.id
        clearBtn.nextFocusUpId = logScroll.id
        closeBtn.nextFocusUpId = logScroll.id
        logScroll.nextFocusDownId = exportBtn.id
        (clearBtn.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
            marginStart = a.dp(14f)
            marginEnd = a.dp(14f)
        }
        btnRow.addView(exportBtn)
        btnRow.addView(clearBtn)
        btnRow.addView(closeBtn)
        card.addView(btnRow)

        val dlgW = (a.windowWidth() * 0.80f).toInt().coerceIn(a.dp(560f), a.dp(920f))
        val dlgH = (a.windowHeight() * 0.78f).toInt().coerceIn(a.dp(380f), a.dp(620f))
        dlg.setContentView(card, android.view.ViewGroup.LayoutParams(dlgW, dlgH))
        dlg.window?.let { w ->
            w.setWindowAnimations(0)
            w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val lp = w.attributes
            lp.dimAmount = 0.72f
            lp.width = dlgW
            lp.height = dlgH
            lp.gravity = android.view.Gravity.CENTER
            w.attributes = lp
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                w.decorView.systemUiVisibility = 5894
            }
        }
        dlg.setOnDismissListener {
            TvDialogFocusCoordinator.release(focusToken)
        }
        val actionBtns = listOf(exportBtn, clearBtn, closeBtn)
        for (btn in actionBtns) {
            btn.setOnFocusChangeListener { v, hasFocus ->
                v.isSelected = hasFocus
                if (hasFocus) {
                    for (other in actionBtns) {
                        if (other !== v) other.isSelected = false
                    }
                }
            }
        }
        dlg.setOnShowListener {
            exportBtn.isSelected = true
            exportBtn.requestFocus()
        }
        TvDialogFocusCoordinator.safeShow(dlg)
    }

    fun toggle(title: String, key: String, defaultValue: Boolean, after: Runnable?) {
        toggle(title, "", key, defaultValue, after)
    }

    fun toggle(
        title: String,
        subtitleNote: String?,
        key: String,
        defaultValue: Boolean,
        after: Runnable?,
    ) {
        val initial = a.prefs.getBoolean(key, defaultValue)
        composeRowSink?.let { sink ->
            sink.add(
                com.poixtig.kino.compose.ComposeSettingRow.Toggle(
                    key = key,
                    title = title,
                    subtitle = subtitleNote?.trim().orEmpty(),
                    checked = initial,
                    onToggle = { next ->
                        a.prefs.edit().putBoolean(key, next).apply()
                        after?.run()
                    },
                ),
            )
            return
        }
        val row = a.row()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(a.dp(22f), a.dp(18f), a.dp(22f), a.dp(18f))

        val icon =
            TvSettingControls.SettingIconView(
                a,
                TvSettingControls.SettingIconView.kindForSetting(key, title),
            )
        val iconLp = LinearLayout.LayoutParams(a.dp(36f), a.dp(36f))
        iconLp.rightMargin = a.dp(16f)
        row.addView(icon, iconLp)

        val copy = a.vertical()
        val titleView = a.text(title, 16f, MainActivity.WHITE)
        titleView.setTypeface(null, Typeface.BOLD)
        copy.addView(titleView)

        val trimmedNote = subtitleNote?.trim().orEmpty()
        val noteView: TextView? =
            if (trimmedNote.isNotEmpty()) {
                a.text(trimmedNote, 14f, 0xa8ebebf5.toInt()).also {
                    it.setPadding(0, a.dp(3f), 0, 0)
                    copy.addView(it)
                }
            } else {
                null
            }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))

        val toggleSwitch = TvSettingControls.IosSwitchView(a, initial)
        val switchLp = LinearLayout.LayoutParams(a.dp(50f), a.dp(30f))
        switchLp.leftMargin = a.dp(8f)
        row.addView(toggleSwitch, switchLp)

        row.tag = "setting-$key"
        if (Prefs.TV_EPISODE_CARDS == key) {
            row.accessibilityDelegate =
                object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(
                        v: View,
                        info: AccessibilityNodeInfo,
                    ) {
                        super.onInitializeAccessibilityNodeInfo(v, info)
                        info.className = "android.widget.Switch"
                        info.contentDescription = title
                        info.isCheckable = true
                        info.isChecked = a.prefs.getBoolean(key, defaultValue)
                    }
                }
        }
        row.id = View.generateViewId()
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        row.isClickable = true

        row.elevation = 0f
        val surface =
            if (a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)) {
                TvDesignTokens.SURFACE_GLASS_HIGH
            } else {
                TvDesignTokens.SURFACE_GLASS_LOW
            }
        val restStroke = TvDesignTokens.STROKE_HAIRLINE
        val focusStroke = TvDesignTokens.FOCUS_RIM_WHITE
        val strokePx = maxOf(1, a.dp(1f))
        val focusStrokePx = maxOf(2, a.dp(2f))
        val rowBg: GradientDrawable =
            TvSurface.rounded(surface, a.dp(14f).toFloat(), restStroke, strokePx)
        row.background = rowBg
        val tvRowSpring =
            FocusMotion.bindCustomSpring(a, row, 1.02f) { p ->
                rowBg.setColor(FocusMotion.lerpColor(surface, TvDesignTokens.FOCUS_FILL_PEARL, p))
                rowBg.setStroke(
                    if (p > 0.5f) focusStrokePx else strokePx,
                    FocusMotion.lerpColor(restStroke, focusStroke, p),
                )
                titleView.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p),
                )
                icon.setFocusProgress(p)
                noteView?.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_SECONDARY, 0xFF3E424D.toInt(), p),
                )
            }
        row.onFocusChangeListener = View.OnFocusChangeListener { _, focused ->
            tvRowSpring.setFocused(focused)
        }
        a.pressFeedback(row)
        registerTvRightControl(row)

        row.setOnClickListener {
            val current = a.prefs.getBoolean(key, defaultValue)
            val nextVal = !current
            val applyChange = Runnable {
                a.prefs.edit().putBoolean(key, nextVal).apply()
                toggleSwitch.setChecked(nextVal, !a.reduced)
                after?.run()
                if (key == Prefs.WALLPAPER_ENABLED) {
                    a.refresh()
                }
            }
            if (key == Prefs.EXPERIMENTAL_CSP && nextVal && !current) {
                confirm("运行配置源提供的扩展？请仅使用你信任的配置。", applyChange)
            } else {
                applyChange.run()
            }
        }
        val size = LinearLayout.LayoutParams(-1, -2)
        size.bottomMargin = a.dp(14f)
        a.body?.addView(row, size)
    }

    fun ints(title: String, key: String, labels: Array<String>, values: IntArray, fallback: Int) {
        val current = a.prefs.getInt(key, fallback)
        var selected = 0
        for (i in values.indices) {
            if (current == values[i]) selected = i
        }
        val choice = selected
        link(title, labels[selected], "setting-$key") {
            AppDialog.Builder(a)
                .setTitle(title)
                .setSingleChoiceItems(labels, choice) { dialog, index ->
                    a.prefs.edit().putInt(key, values[index]).apply()
                    TvDialogFocusCoordinator.safeDismiss(dialog)
                    a.refresh()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    fun pick(request: Int, mime: String, create: Boolean) {
        if (a.privateMode && (request == 45 || request == 46)) {
            a.toast("请先退出隐私空间，再导出或恢复公开备份")
            return
        }
        if ((request == 45 || request == 46) && SettingsBackupEngine.isBackupRestoreInFlight()) {
            a.toast("正在后台还原备份，请稍候…")
            return
        }
        try {
            val intent =
                Intent(if (create) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            intent.type = mime
            if (create) intent.putExtra(Intent.EXTRA_TITLE, SettingsBackupEngine.defaultBackupFileName())
            a.startActivityForResult(intent, request)
        } catch (_: Exception) {
            a.notice("电视没有文件选择器。壁纸也可以通过图片地址导入；文件导入导出需要安装文件管理器。")
        }
    }

    fun wallpaperUrl() {
        SettingsScreenDriveAndWallpaperSupport.wallpaperUrl(this)
    }

    private fun buildSkipSettingsSummary(): String {
        return SettingsScreenDriveAndWallpaperSupport.buildSkipSettingsSummary(this)
    }

    private fun showUnifiedSkipSettingsMenu() {
        SettingsScreenDriveAndWallpaperSupport.showUnifiedSkipSettingsMenu(this)
    }

    companion object {
        /**
         * Apple tvOS-style 6-category split-view settings shell backed by stable IDs in
         * [TvSettingsRegistry].
         */
        @JvmField val TV_CAT_SOURCES: Int = TvSettingsRegistry.IDX_SOURCES
        @JvmField val TV_CAT_PLAYBACK: Int = TvSettingsRegistry.IDX_PLAYBACK
        @JvmField val TV_CAT_SUBTITLE_DANMU: Int = TvSettingsRegistry.IDX_SUBTITLE_DANMU
        @JvmField val TV_CAT_APPEARANCE: Int = TvSettingsRegistry.IDX_APPEARANCE_REMOTE
        @JvmField val TV_CAT_DATA_SYNC: Int = TvSettingsRegistry.IDX_DATA_SYNC
        @JvmField val TV_CAT_UPDATES: Int = TvSettingsRegistry.IDX_UPDATES_DIAG
        @JvmField val TV_CAT_COUNT: Int = TvSettingsRegistry.CATEGORY_COUNT

        // Legacy aliases preserved for internal clarity
        @JvmField val TV_CAT_CONTENT: Int = TV_CAT_SOURCES
        @JvmField val TV_CAT_BACKUP: Int = TV_CAT_DATA_SYNC

        @JvmField val KEYS: Array<String> = Prefs.KEYS

        /** Shared backup archive byte limit delegated to [SettingsBackupEngine]. */
        @JvmField val MAX_BACKUP_BYTES: Int = SettingsBackupEngine.MAX_BACKUP_BYTES

        private val TV_LAST_ROW_TAG_BY_CAT = HashMap<String, String>()
        private val TV_LAST_ROW_IDX_BY_CAT = HashMap<String, Int>()

        @JvmStatic
        fun resetTvNavigationMemory() {
            TV_LAST_ROW_TAG_BY_CAT.clear()
            TV_LAST_ROW_IDX_BY_CAT.clear()
        }

        @JvmStatic
        fun resolveTvCategoryIndex(idOrLegacyTitle: String?): Int {
            return TvSettingsRegistry.resolveCategoryIndex(idOrLegacyTitle)
        }

        @JvmStatic
        fun tvCategorySwitchDebounceMs(reducedMotion: Boolean, rapidRepeat: Boolean): Long {
            return KinoSettingsSupport.tvCategorySwitchDebounceMs(reducedMotion, rapidRepeat)
        }

        @JvmStatic
        fun findSortCard(videos: List<Cms.Video>?): Cms.Video? {
            return KinoSettingsSupport.findSortCard(videos)
        }

        @JvmStatic
        fun findDirectDriveCard(videos: List<Cms.Video>?, driveKey: String?): Cms.Video? {
            return KinoSettingsSupport.findDirectDriveCard(videos, driveKey)
        }

        @JvmStatic
        @Throws(Exception::class)
        fun saveWallpaper(a: MainActivity, stream: InputStream?) {
            if (stream == null) throw IOException("壁纸输入流为空")
            SettingsScreenDriveAndWallpaperSupport.saveWallpaper(a, stream)
        }

        @JvmStatic
        fun result(a: MainActivity, request: Int, uri: Uri?) {
            SettingsBackupEngine.result(a, request, uri)
        }

        @JvmStatic
        @Throws(IOException::class)
        fun applyRestorablePrefsSnapshot(
            prefs: android.content.SharedPreferences,
            settings: JSONObject,
            notifyListeners: Boolean,
        ) {
            SettingsBackupEngine.applyRestorablePrefsSnapshot(prefs, settings, notifyListeners)
        }
    }
}
