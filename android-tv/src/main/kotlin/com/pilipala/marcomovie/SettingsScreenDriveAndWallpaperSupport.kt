// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.pilipala.marcomovie.hud.PlayerHudPrefs
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.RejectedExecutionException

/**
 * Data/sync/backup rows, direct netdisk plugin configuration routing, streaming wallpaper import,
 * and unified skip-settings menu extracted from [SettingsScreen].
 */
internal object SettingsScreenDriveAndWallpaperSupport {
    private const val MAX_WALLPAPER_BYTES = 16L * 1024 * 1024

    @JvmStatic
    fun tvDataSyncRows(s: SettingsScreen) {
        val a = s.a
        s.link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history") { s.open { a.historyPage() } }
        if (!a.privateMode) {
            s.link("多端网络同步", CloudSyncDialog.statusSummary(a), "settings-cloud-sync") {
                CloudSyncDialog.show(a) { a.refresh() }
            }
        }
        s.link("备份配置与偏好", "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态", "settings-backup") {
            s.pick(45, "application/json", true)
        }
        s.link("还原配置与偏好", "从 Kino 备份文件还原", "settings-restore") {
            s.pick(46, "application/json", false)
        }
        val localSafe = SettingsBackupEngine.lastSafeBackupFile(a)
        if (!a.privateMode && localSafe != null && localSafe.isFile && localSafe.length() > 0) {
            s.link(
                "从本机安全备份副本还原",
                "读取上次有效导出的保护副本（${SettingsBackupEngine.formatBackupSize(localSafe.length())}），防止覆盖写坏后丢数据",
                "settings-restore-safe-copy"
            ) {
                SettingsBackupEngine.restoreFromLocalSafeCopy(a)
            }
        }

        s.tvSectionHeader("缓存与重置")
        s.link("缓存管理（自动清理 / 上限 / 手动清理）", TvCacheManager.summaryText(a), "settings-cache-manager") {
            TvCacheManager.showDialog(a) { a.refresh() }
        }
        s.link("清除搜索记录", "清除最近搜索，保留网盘登录", "settings-clear-history") {
            s.confirm("清除搜索记录？") {
                a.prefs?.edit()?.remove(Prefs.GLOBAL_SEARCH_HISTORY)?.apply()
                a.refresh()
            }
        }
        s.link("重置观看历史（保留损坏备份）", "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留", "settings-reset-history") {
            s.confirm("重置观看历史（保留损坏备份）？") { resetWatchHistoryConfirmed(a) }
        }
        s.link("恢复播放与外观默认设置", "保留来源配置和网盘登录", "settings-reset") {
            s.confirm("恢复默认设置？") {
                a.prefs?.edit()?.apply {
                    for (key in SettingsScreen.KEYS) remove(key)
                    remove(Prefs.TV_PLAYER_TOOLBAR_ORDER)
                    remove(Prefs.TV_SETTINGS_LAST_CATEGORY)
                    apply()
                }
                SettingsScreen.resetTvNavigationMemory()
                TvNavConfig.reset(a)
                TvHomeSections.reset(a)
                a.reduced = false
                a.recreate()
            }
        }
    }

    @JvmStatic
    fun backupRows(s: SettingsScreen) {
        val a = s.a
        if (!a.privateMode) {
            s.link("多端网络同步", CloudSyncDialog.statusSummary(a), "settings-cloud-sync") {
                CloudSyncDialog.show(a) { a.refresh() }
            }
        }
        s.link("备份配置与偏好", "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态", "settings-backup") {
            s.pick(45, "application/json", true)
        }
        s.link("还原配置与偏好", "从 Kino 备份文件还原", "settings-restore") {
            s.pick(46, "application/json", false)
        }
        val localSafe = SettingsBackupEngine.lastSafeBackupFile(a)
        if (!a.privateMode && localSafe != null && localSafe.isFile && localSafe.length() > 0) {
            s.link(
                "从本机安全备份副本还原",
                "读取上次有效导出的保护副本（${SettingsBackupEngine.formatBackupSize(localSafe.length())}），防止覆盖写坏后丢数据",
                "settings-restore-safe-copy"
            ) {
                SettingsBackupEngine.restoreFromLocalSafeCopy(a)
            }
        }
        s.link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history") { s.open { a.historyPage() } }
        s.link("重置观看历史（保留损坏备份）", "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留", "settings-reset-history") {
            s.confirm("重置观看历史（保留损坏备份）？") { resetWatchHistoryConfirmed(a) }
        }
        s.link("清除搜索记录", "清除最近搜索，保留网盘登录", "settings-clear-history") {
            s.confirm("清除搜索记录？") {
                a.prefs?.edit()?.remove(Prefs.GLOBAL_SEARCH_HISTORY)?.apply()
                a.refresh()
            }
        }
        s.link("缓存管理（自动清理 / 上限 / 手动清理）", TvCacheManager.summaryText(a), "settings-cache-manager") {
            TvCacheManager.showDialog(a) { a.refresh() }
        }
        s.link("一键清理全部缓存", "立即释放封面、高清剧照、艺术字、片单快照与播放临时缓存", "settings-clear-images") {
            try {
                a.worker.execute {
                    val res = TvCacheManager.cleanManual(a, TvCacheManager.CATEGORY_ALL)
                    a.ui.post {
                        if (a.isFinishing) return@post
                        a.toast(res.message)
                        a.refresh()
                    }
                }
            } catch (_: RejectedExecutionException) {
            }
        }
        s.link("运行日志", "查看本机最近异常与诊断记录", "settings-logs") { s.diagnostics() }
        if (!a.privateMode) {
            val pendingCrashes = CrashReportStore.loadUnsubmittedReports(a.filesDir).size
            val crashSub =
                if (pendingCrashes > 0) {
                    "待提交 $pendingCrashes 条崩溃日志 · 自动提交 GitHub Issue / 扫码导出"
                } else {
                    "闪退自动留痕，支持一键提交 GitHub Issue 或扫码导出脱敏日志"
                }
            s.link("崩溃日志与问题反馈", crashSub, "settings-crash-feedback") {
                CrashReportDialog.show(a, true)
            }
        }
        s.link("恢复播放与外观默认设置", "保留来源配置和网盘登录", "settings-reset") {
            s.confirm("恢复默认设置？") {
                a.prefs?.edit()?.apply {
                    for (key in SettingsScreen.KEYS) remove(key)
                    remove(Prefs.TV_PLAYER_TOOLBAR_ORDER)
                    apply()
                }
                TvNavConfig.reset(a)
                TvHomeSections.reset(a)
                a.reduced = false
                a.recreate()
            }
        }
        a.paragraph(
            "Kino ${UpdateManager.installedVersion(a)} · github.com/Poixtig/Kino。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。"
        )
    }

    private fun resetWatchHistoryConfirmed(a: MainActivity) {
        val wasCorrupted =
            WatchHistory.isCorrupted() ||
                (a.prefs?.getBoolean(WatchHistory.CORRUPTED_PREF, false) ?: false)
        val prev = if (wasCorrupted) emptyList() else a.watchHistory()
        a.clearWatchHistory {
            if (!wasCorrupted) {
                CloudSyncDialog.onHistoryCleared(a, prev)
            }
            a.toast("已重置观看历史")
            a.refresh()
        }
    }

    @JvmStatic
    fun openDirectDriveConfigAction(
        s: SettingsScreen,
        targetSite: Cms.Site,
        driveKey: String,
        toggleEnableOnly: Boolean
    ) {
        val a = s.a
        val ticket = a.generation
        try {
            a.worker.execute {
                var failed = false
                try {
                    CspEngine.syncAllPluginActivities(a)
                    val eng = a.engine(targetSite)
                    val homeRaw = eng.home()
                    val cats = Cms.categories(homeRaw)
                    val homeList = try {
                        Cms.listing(homeRaw)
                    } catch (_: Exception) {
                        null
                    }
                    var matched = SettingsScreen.findDirectDriveCard(homeList?.videos, driveKey)
                    if (matched == null && cats != null) {
                        for (c in cats) {
                            val cname = c.name ?: ""
                            val cid = c.id?.lowercase(Locale.ROOT) ?: ""
                            if (driveKey == PluginDialogStyler.detectDriveKeyFromLabel(cname) ||
                                cname.contains("网盘") ||
                                cname.contains("云盘") ||
                                cname.contains("扫码") ||
                                cname.contains("登录") ||
                                cid.contains("pan") ||
                                cid.contains("config")
                            ) {
                                try {
                                    val cl = Cms.listing(eng.category(c.id, 1))
                                    matched = SettingsScreen.findDirectDriveCard(cl.videos, driveKey)
                                    if (matched != null) break
                                } catch (_: Exception) {
                                }
                            }
                        }
                    }
                    if (matched != null) {
                        val card = matched
                        a.ui.post {
                            if (a.isFinishing || ticket != a.generation) return@post
                            PluginDialogStyler.watch(a)
                            a.openListing(targetSite, card)
                        }
                        return@execute
                    }
                } catch (error: Exception) {
                    failed = true
                    AppLog.w("Settings", "direct drive config probe failed: ${error.message}")
                }
                val targetApi = targetSite.api?.lowercase(Locale.ROOT) ?: ""
                val targetKey = targetSite.key?.lowercase(Locale.ROOT) ?: ""
                val isMyDriveSpider = targetApi.contains("mydrive") || targetKey.contains("mydrive")
                val openHomeOnFallback = failed
                a.ui.post {
                    if (a.isFinishing || ticket != a.generation) return@post
                    if (!toggleEnableOnly && NetdiskQrBubble.isArmedOrShowing()) {
                        PluginDialogStyler.clearDirectDriveForward()
                        NetdiskQrBubble.fallbackActiveToLanCookieBubble(a)
                        return@post
                    }
                    if (isMyDriveSpider) {
                        PluginDialogStyler.armDirectDriveForward(a, driveKey, toggleEnableOnly)
                        a.sourceAction(targetSite, "LoginShow")
                    } else {
                        PluginDialogStyler.clearDirectDriveForward()
                        if (openHomeOnFallback) {
                            s.openConfigSiteHome(targetSite)
                        } else {
                            s.openDynamicConfigSiteAction(targetSite, "LoginShow")
                        }
                    }
                }
            }
        } catch (_: RejectedExecutionException) {
        }
    }

    @JvmStatic
    fun wallpaperUrl(s: SettingsScreen) {
        val a = s.a
        val input = AddressInput(a, "https://…/wallpaper.jpg", "")
        AppDialog.Builder(a)
            .setTitle("壁纸图片地址")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("导入") { _, _ ->
                val address = input.value()
                if (!Cms.isHttp(address)) {
                    a.notice("请输入 HTTP 或 HTTPS 图片地址。")
                    return@setPositiveButton
                }
                try {
                    a.worker.execute {
                        var connection: HttpURLConnection? = null
                        try {
                            Cms.ensureApi23RootTrust()
                            connection = ProxyAddress.openHttpConnection(URL(Cms.normalizeHttp(address)))
                            connection.connectTimeout = 15000
                            connection.readTimeout = 15000
                            val code = connection.responseCode
                            if (code !in 200..299) {
                                throw IOException("HTTP $code")
                            }
                            connection.inputStream.use { stream ->
                                saveWallpaper(a, stream)
                            }
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed) return@post
                                a.refresh()
                                a.toast("壁纸已更新")
                            }
                        } catch (_: Exception) {
                            a.ui.post {
                                if (a.isFinishing || a.isDestroyed) return@post
                                a.notice("图片无法读取，请检查图片地址和格式。")
                            }
                        } finally {
                            connection?.disconnect()
                        }
                    }
                } catch (_: RejectedExecutionException) {
                }
            }
            .show()
    }

    /**
     * Streams incoming wallpaper bytes directly to a bounded temp file (<= 16 MiB) before
     * subsampled decoding, avoiding a 16-32 MiB byte-array spike on 32-bit Android TV heaps.
     */
    @JvmStatic
    @Throws(Exception::class)
    fun saveWallpaper(a: MainActivity, stream: InputStream) {
        val rawTemp = File.createTempFile("wallpaper_raw_", ".tmp", a.filesDir)
        val encodedTemp = File.createTempFile("wallpaper_enc_", ".tmp", a.filesDir)
        var image: Bitmap? = null
        try {
            val chunk = ByteArray(8192)
            var total = 0L
            FileOutputStream(rawTemp).use { out ->
                while (true) {
                    val length = stream.read(chunk)
                    if (length == -1) break
                    total += length
                    if (total > MAX_WALLPAPER_BYTES) throw IOException("Image too large")
                    out.write(chunk, 0, length)
                }
            }
            if (total <= 0L) throw IOException("Empty image")
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(rawTemp.path, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) {
                throw IOException("Invalid image")
            }
            options.inSampleSize = 1
            while (options.outWidth / options.inSampleSize > 1920 ||
                options.outHeight / options.inSampleSize > 1080
            ) {
                options.inSampleSize *= 2
            }
            options.inJustDecodeBounds = false
            image = BitmapFactory.decodeFile(rawTemp.path, options)
                ?: throw IOException("Invalid image")
            FileOutputStream(encodedTemp).use { output ->
                if (!image.compress(Bitmap.CompressFormat.JPEG, 90, output)) {
                    throw IOException("Encoding failed")
                }
            }
            if (!encodedTemp.renameTo(File(a.filesDir, "wallpaper.jpg"))) {
                throw IOException("Unable to save wallpaper")
            }
        } finally {
            image?.recycle()
            rawTemp.delete()
            encodedTemp.delete()
        }
        a.prefs?.edit()
            ?.putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_WALLPAPER)
            ?.putBoolean(Prefs.WALLPAPER_ENABLED, true)
            ?.apply()
    }

    @JvmStatic
    fun buildSkipSettingsSummary(s: SettingsScreen): String {
        val a = s.a
        val cloudOn = TvCommunitySkipClient.isEnabled(a)
        val countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a)
        val head =
            if (cloudOn) {
                "云端自动跳过：开启 · ${PlayerHudPrefs.skipAutoModeLabel(countdownOn)}"
            } else {
                "云端自动跳过：关闭 · 仅使用本地片头片尾记录"
            }
        return "$head · 点击展开菜单"
    }

    @JvmStatic
    fun showUnifiedSkipSettingsMenu(s: SettingsScreen) {
        val a = s.a
        val cloudOn = TvCommunitySkipClient.isEnabled(a)
        val countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a)
        val skipRecordCount = PlaybackControls.countVideoSkipRecords(a)
        val v2MarkerCount = if (a.isTvDevice()) VideoMarkerRepository.count(a) else 0
        val recordSummary =
            if (a.isTvDevice()) {
                val markerText = if (v2MarkerCount < 0) "读取异常" else "$v2MarkerCount 条"
                "本剧规则 $skipRecordCount 条 · 本集打点 $markerText"
            } else {
                "已记录 $skipRecordCount 部影片"
            }
        val items = arrayOf(
            "云端自动跳过片头片尾：${if (cloudOn) "开启（默认）" else "关闭"}",
            "自动跳过方式：${PlayerHudPrefs.skipAutoModeLabel(countdownOn)}",
            "管理本地片头片尾记录（$recordSummary）"
        )
        AppDialog.Builder(a)
            .setTitle("跳过片头片尾")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        TvCommunitySkipClient.setEnabled(a, !cloudOn)
                        a.refresh()
                        showUnifiedSkipSettingsMenu(s)
                    }
                    1 -> {
                        PlayerHudPrefs.setSkipCountdownEnabled(a, !countdownOn)
                        a.refresh()
                        showUnifiedSkipSettingsMenu(s)
                    }
                    2 -> PlaybackControls.showVideoSkipRecordsDialog(a) { a.refresh() }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }
}
