package com.pilipala.marcomovie;

import com.pilipala.marcomovie.hud.PlayerHudPrefs;

import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Data/sync/backup rows, direct netdisk plugin configuration routing, streaming wallpaper import,
 * and unified skip-settings menu extracted from {@link SettingsScreen}.
 */
final class SettingsScreenDriveAndWallpaperSupport {
    private static final int MAX_WALLPAPER_BYTES = 16 * 1024 * 1024;

    private SettingsScreenDriveAndWallpaperSupport() {}

    static void tvDataSyncRows(SettingsScreen s) {
        MainActivity a = s.a;
        s.link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history", () -> s.open(a::historyPage));
        if (!a.privateMode) {
            s.link(
                    "多端网络同步",
                    CloudSyncDialog.statusSummary(a),
                    "settings-cloud-sync",
                    () -> CloudSyncDialog.show(a, a::refresh));
        }
        s.link(
                "备份配置与偏好",
                "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态",
                "settings-backup",
                () -> s.pick(45, "application/json", true));
        s.link(
                "还原配置与偏好",
                "从 Kino 备份文件还原",
                "settings-restore",
                () -> s.pick(46, "application/json", false));
        File localSafe = SettingsBackupEngine.lastSafeBackupFile(a);
        if (!a.privateMode && localSafe != null && localSafe.isFile() && localSafe.length() > 0) {
            s.link(
                    "从本机安全备份副本还原",
                    "读取上次有效导出的保护副本（"
                            + SettingsBackupEngine.formatBackupSize(localSafe.length())
                            + "），防止覆盖写坏后丢数据",
                    "settings-restore-safe-copy",
                    () -> SettingsBackupEngine.restoreFromLocalSafeCopy(a));
        }

        s.tvSectionHeader("缓存与重置");
        s.link(
                "缓存管理（自动清理 / 上限 / 手动清理）",
                TvCacheManager.summaryText(a),
                "settings-cache-manager",
                () -> TvCacheManager.showDialog(a, a::refresh));
        s.link(
                "清除搜索记录",
                "清除最近搜索，保留网盘登录",
                "settings-clear-history",
                () ->
                        s.confirm(
                                "清除搜索记录？",
                                () -> {
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    a.refresh();
                                }));
        s.link(
                "重置观看历史（保留损坏备份）",
                "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留",
                "settings-reset-history",
                () ->
                        s.confirm(
                                "重置观看历史（保留损坏备份）？",
                                () -> resetWatchHistoryConfirmed(a)));
        s.link(
                "恢复播放与外观默认设置",
                "保留来源配置和网盘登录",
                "settings-reset",
                () ->
                        s.confirm(
                                "恢复默认设置？",
                                () -> {
                                    SharedPreferences.Editor edit = a.prefs.edit();
                                    for (String key : SettingsScreen.KEYS) edit.remove(key);
                                    edit.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER);
                                    edit.remove(Prefs.TV_SETTINGS_LAST_CATEGORY);
                                    edit.apply();
                                    SettingsScreen.resetTvNavigationMemory();
                                    TvNavConfig.reset(a);
                                    TvHomeSections.reset(a);
                                    a.reduced = false;
                                    a.recreate();
                                }));
    }

    static void backupRows(SettingsScreen s) {
        MainActivity a = s.a;
        if (!a.privateMode) {
            s.link(
                    "多端网络同步",
                    CloudSyncDialog.statusSummary(a),
                    "settings-cloud-sync",
                    () -> CloudSyncDialog.show(a, a::refresh));
        }
        s.link(
                "备份配置与偏好",
                "导出配置与偏好，请妥善保管；不含插件单独保存的登录状态",
                "settings-backup",
                () -> s.pick(45, "application/json", true));
        s.link(
                "还原配置与偏好",
                "从 Kino 备份文件还原",
                "settings-restore",
                () -> s.pick(46, "application/json", false));
        File localSafe = SettingsBackupEngine.lastSafeBackupFile(a);
        if (!a.privateMode && localSafe != null && localSafe.isFile() && localSafe.length() > 0) {
            s.link(
                    "从本机安全备份副本还原",
                    "读取上次有效导出的保护副本（"
                            + SettingsBackupEngine.formatBackupSize(localSafe.length())
                            + "），防止覆盖写坏后丢数据",
                    "settings-restore-safe-copy",
                    () -> SettingsBackupEngine.restoreFromLocalSafeCopy(a));
        }
        s.link("观看历史", "查看、继续播放或删除本机观看记录", "settings-history", () -> s.open(a::historyPage));
        s.link(
                "重置观看历史（保留损坏备份）",
                "清空本机观看记录并解除损坏锁定，已生成的本地备份继续保留",
                "settings-reset-history",
                () ->
                        s.confirm(
                                "重置观看历史（保留损坏备份）？",
                                () -> resetWatchHistoryConfirmed(a)));
        s.link(
                "清除搜索记录",
                "清除最近搜索，保留网盘登录",
                "settings-clear-history",
                () ->
                        s.confirm(
                                "清除搜索记录？",
                                () -> {
                                    a.prefs.edit().remove(Prefs.GLOBAL_SEARCH_HISTORY).apply();
                                    a.refresh();
                                }));
        s.link(
                "缓存管理（自动清理 / 上限 / 手动清理）",
                TvCacheManager.summaryText(a),
                "settings-cache-manager",
                () -> TvCacheManager.showDialog(a, a::refresh));
        s.link(
                "一键清理全部缓存",
                "立即释放封面、高清剧照、艺术字、片单快照与播放临时缓存",
                "settings-clear-images",
                () ->
                        a.worker.execute(
                                () -> {
                                    TvCacheManager.CleanOutcome res =
                                            TvCacheManager.cleanManual(
                                                    a, TvCacheManager.CATEGORY_ALL);
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()) return;
                                                a.toast(res.message);
                                                a.refresh();
                                            });
                                }));
        s.link("运行日志", "查看本机最近异常与诊断记录", "settings-logs", s::diagnostics);
        if (!a.privateMode) {
            int pendingCrashes = CrashReportStore.loadUnsubmittedReports(a.getFilesDir()).size();
            String crashSub =
                    pendingCrashes > 0
                            ? ("待提交 " + pendingCrashes + " 条崩溃日志 · 自动提交 GitHub Issue / 扫码导出")
                            : "闪退自动留痕，支持一键提交 GitHub Issue 或扫码导出脱敏日志";
            s.link(
                    "崩溃日志与问题反馈",
                    crashSub,
                    "settings-crash-feedback",
                    () -> CrashReportDialog.show(a, true));
        }
        s.link(
                "恢复播放与外观默认设置",
                "保留来源配置和网盘登录",
                "settings-reset",
                () ->
                        s.confirm(
                                "恢复默认设置？",
                                () -> {
                                    SharedPreferences.Editor edit = a.prefs.edit();
                                    for (String key : SettingsScreen.KEYS) edit.remove(key);
                                    edit.remove(Prefs.TV_PLAYER_TOOLBAR_ORDER);
                                    edit.apply();
                                    TvNavConfig.reset(a);
                                    TvHomeSections.reset(a);
                                    a.reduced = false;
                                    a.recreate();
                                }));
        a.paragraph(
                "Kino "
                        + UpdateManager.installedVersion(a)
                        + " · github.com/Poixtig/Kino。本产品仅为播放与内容管理工具，不含任何影视资源；内容与配置请自行合法获取。");
    }

    private static void resetWatchHistoryConfirmed(MainActivity a) {
        final boolean wasCorrupted =
                WatchHistory.isCorrupted()
                        || a.prefs.getBoolean(WatchHistory.CORRUPTED_PREF, false);
        final List<WatchHistory.Entry> prev =
                wasCorrupted ? Collections.emptyList() : a.watchHistory();
        a.clearWatchHistory(
                () -> {
                    if (!wasCorrupted) {
                        CloudSyncDialog.onHistoryCleared(a, prev);
                    }
                    a.toast("已重置观看历史");
                    a.refresh();
                });
    }

    static void openDirectDriveConfigAction(
            SettingsScreen s, Cms.Site targetSite, String driveKey, boolean toggleEnableOnly) {
        MainActivity a = s.a;
        final int ticket = a.generation;
        a.worker.execute(
                () -> {
                    boolean failed = false;
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        SourceEngine eng = a.engine(targetSite);
                        String homeRaw = eng.home();
                        List<Cms.Category> cats = Cms.categories(homeRaw);
                        Cms.Listing homeList = null;
                        try {
                            homeList = Cms.listing(homeRaw);
                        } catch (Exception ignored) {
                        }
                        Cms.Video matched =
                                SettingsScreen.findDirectDriveCard(
                                        homeList != null ? homeList.videos : null, driveKey);
                        if (matched == null && cats != null) {
                            for (Cms.Category c : cats) {
                                String cname = c.name == null ? "" : c.name;
                                String cid =
                                        c.id == null ? "" : c.id.toLowerCase(Locale.ROOT);
                                if (driveKey.equals(
                                                PluginDialogStyler.detectDriveKeyFromLabel(cname))
                                        || cname.contains("网盘")
                                        || cname.contains("云盘")
                                        || cname.contains("扫码")
                                        || cname.contains("登录")
                                        || cid.contains("pan")
                                        || cid.contains("config")) {
                                    try {
                                        Cms.Listing cl = Cms.listing(eng.category(c.id, 1));
                                        matched =
                                                SettingsScreen.findDirectDriveCard(
                                                        cl.videos, driveKey);
                                        if (matched != null) break;
                                    } catch (Exception ignored) {
                                    }
                                }
                            }
                        }
                        if (matched != null) {
                            final Cms.Video card = matched;
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing() || ticket != a.generation) return;
                                        PluginDialogStyler.watch(a);
                                        a.openListing(targetSite, card);
                                    });
                            return;
                        }
                    } catch (Exception error) {
                        failed = true;
                        AppLog.w("Settings", "direct drive config probe failed: " + error.getMessage());
                    }
                    String targetApi =
                            targetSite.api == null ? "" : targetSite.api.toLowerCase(Locale.ROOT);
                    String targetKey =
                            targetSite.key == null ? "" : targetSite.key.toLowerCase(Locale.ROOT);
                    final boolean isMyDriveSpider =
                            targetApi.contains("mydrive") || targetKey.contains("mydrive");
                    final boolean openHomeOnFallback = failed;
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || ticket != a.generation) return;
                                if (!toggleEnableOnly && NetdiskQrBubble.isArmedOrShowing()) {
                                    PluginDialogStyler.clearDirectDriveForward();
                                    NetdiskQrBubble.fallbackActiveToLanCookieBubble(a);
                                    return;
                                }
                                if (isMyDriveSpider) {
                                    PluginDialogStyler.armDirectDriveForward(
                                            a, driveKey, toggleEnableOnly);
                                    a.sourceAction(targetSite, "LoginShow");
                                } else {
                                    PluginDialogStyler.clearDirectDriveForward();
                                    if (openHomeOnFallback) {
                                        s.openConfigSiteHome(targetSite);
                                    } else {
                                        s.openDynamicConfigSiteAction(targetSite, "LoginShow");
                                    }
                                }
                            });
                });
    }

    static void wallpaperUrl(SettingsScreen s) {
        MainActivity a = s.a;
        AddressInput input = new AddressInput(a, "https://…/wallpaper.jpg", "");
        new AppDialog.Builder(a)
                .setTitle("壁纸图片地址")
                .setView(input)
                .setNegativeButton("取消", null)
                .setPositiveButton(
                        "导入",
                        (d, i) -> {
                            String address = input.value();
                            if (!Cms.isHttp(address)) {
                                a.notice("请输入 HTTP 或 HTTPS 图片地址。");
                                return;
                            }
                            a.worker.execute(
                                    () -> {
                                        try {
                                            HttpURLConnection connection =
                                                    (HttpURLConnection)
                                                            new URL(Cms.normalizeHttp(address))
                                                                    .openConnection();
                                            connection.setConnectTimeout(15000);
                                            connection.setReadTimeout(15000);
                                            try (InputStream stream = connection.getInputStream()) {
                                                saveWallpaper(a, stream);
                                            } finally {
                                                connection.disconnect();
                                            }
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing() || a.isDestroyed())
                                                            return;
                                                        a.refresh();
                                                        a.toast("壁纸已更新");
                                                    });
                                        } catch (Exception error) {
                                            a.ui.post(
                                                    () -> {
                                                        if (a.isFinishing() || a.isDestroyed())
                                                            return;
                                                        a.notice("图片无法读取，请检查图片地址和格式。");
                                                    });
                                        }
                                    });
                        })
                .show();
    }

    /**
     * Streams incoming wallpaper bytes directly to a bounded temp file (<= 16 MiB) before
     * subsampled decoding, avoiding a 16-32 MiB byte-array spike on 32-bit Android TV heaps.
     */
    static void saveWallpaper(MainActivity a, InputStream stream) throws Exception {
        File rawTemp = new File(a.getFilesDir(), "wallpaper_raw.tmp");
        File encodedTemp = new File(a.getFilesDir(), "wallpaper.tmp");
        Bitmap image = null;
        try {
            byte[] chunk = new byte[8192];
            long total = 0L;
            try (OutputStream out = new FileOutputStream(rawTemp)) {
                int length;
                while ((length = stream.read(chunk)) != -1) {
                    total += length;
                    if (total > MAX_WALLPAPER_BYTES) throw new IOException("Image too large");
                    out.write(chunk, 0, length);
                }
            }
            if (total <= 0L) throw new IOException("Empty image");
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(rawTemp.getPath(), options);
            if (options.outWidth <= 0 || options.outHeight <= 0)
                throw new IOException("Invalid image");
            options.inSampleSize = 1;
            while (options.outWidth / options.inSampleSize > 1920
                    || options.outHeight / options.inSampleSize > 1080) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            image = BitmapFactory.decodeFile(rawTemp.getPath(), options);
            if (image == null) throw new IOException("Invalid image");
            try (OutputStream output = new FileOutputStream(encodedTemp)) {
                if (!image.compress(Bitmap.CompressFormat.JPEG, 90, output)) {
                    throw new IOException("Encoding failed");
                }
            }
            if (!encodedTemp.renameTo(new File(a.getFilesDir(), "wallpaper.jpg"))) {
                throw new IOException("Unable to save wallpaper");
            }
        } finally {
            if (image != null) image.recycle();
            rawTemp.delete();
            encodedTemp.delete();
        }
        a.prefs
                .edit()
                .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_WALLPAPER)
                .putBoolean(Prefs.WALLPAPER_ENABLED, true)
                .apply();
    }

    static String buildSkipSettingsSummary(SettingsScreen s) {
        MainActivity a = s.a;
        boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a);
        String head =
                cloudOn
                        ? ("云端自动跳过：开启 · " + PlayerHudPrefs.skipAutoModeLabel(countdownOn))
                        : "云端自动跳过：关闭 · 仅使用本地片头片尾记录";
        return head + " · 点击展开菜单";
    }

    static void showUnifiedSkipSettingsMenu(SettingsScreen s) {
        MainActivity a = s.a;
        boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(a);
        int skipRecordCount = PlaybackControls.countVideoSkipRecords(a);
        int v2MarkerCount = a.isTvDevice() ? VideoMarkerRepository.count(a) : 0;
        String recordSummary =
                a.isTvDevice()
                        ? ("本剧规则 "
                                + skipRecordCount
                                + " 条 · 本集打点 "
                                + (v2MarkerCount < 0 ? "读取异常" : v2MarkerCount + " 条"))
                        : ("已记录 " + skipRecordCount + " 部影片");
        String[] items =
                new String[] {
                    "云端自动跳过片头片尾：" + (cloudOn ? "开启（默认）" : "关闭"),
                    "自动跳过方式：" + PlayerHudPrefs.skipAutoModeLabel(countdownOn),
                    "管理本地片头片尾记录（" + recordSummary + "）"
                };
        new AppDialog.Builder(a)
                .setTitle("跳过片头片尾")
                .setItems(
                        items,
                        (d, which) -> {
                            if (which == 0) {
                                TvCommunitySkipClient.setEnabled(a, !cloudOn);
                                a.refresh();
                                showUnifiedSkipSettingsMenu(s);
                            } else if (which == 1) {
                                PlayerHudPrefs.setSkipCountdownEnabled(a, !countdownOn);
                                a.refresh();
                                showUnifiedSkipSettingsMenu(s);
                            } else if (which == 2) {
                                PlaybackControls.showVideoSkipRecordsDialog(a, a::refresh);
                            }
                        })
                .setNegativeButton("关闭", null)
                .show();
    }
}
