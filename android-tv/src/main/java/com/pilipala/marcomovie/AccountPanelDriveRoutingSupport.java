package com.pilipala.marcomovie;

import android.text.TextUtils;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Extracted netdisk drive card menu, embedded card filter, config center switcher, and direct
 * login route dispatcher from {@link AccountPanel}.
 */
final class AccountPanelDriveRoutingSupport {
    private static final Pattern RX_NETDISK_ACTION_CODE =
            Pattern.compile(
                    "^(quark|uccookie|uctoken|baidu|pan115|pan189|pan139|guangya|thunder|pan123.*|quarkcookie|ucpancookie|baidupanlogin|aliyuntoken|115pancookie|pikpak|tianyilogin|ydyuncookie|panxunleiuser)$");

    private AccountPanelDriveRoutingSupport() {}

    static void styleTvCompatPill(
            MainActivity a, android.widget.Button item, int normalBg, int normalFg) {
        UiCompat.setDefaultFocusHighlightEnabled(item, false);
        item.setMinWidth(0);
        item.setMinimumWidth(0);
        item.setSingleLine(true);
        item.setEllipsize(TextUtils.TruncateAt.END);
        item.setTextSize(14f);
        item.setPadding(a.dp(10), 0, a.dp(10), 0);
        item.setBackground(a.bg(normalBg, 14));
        item.setTextColor(normalFg);
        item.setOnFocusChangeListener(
                (v, f) ->
                        FocusMotion.style(
                                a,
                                item,
                                f,
                                normalBg,
                                MainActivity.WHITE,
                                14,
                                normalFg,
                                MainActivity.DARK,
                                false,
                                1.015f));
    }

     static void showDriveCardMenu(
            final MainActivity a,
            final android.widget.Button driveCard,
            final AccountPanel.DriveSpec drive,
            final Cms.Site activeSite,
            final Runnable refreshDriveStates,
            final Runnable reloadEmbeddedConfig) {
        if (driveCard != null) {
            AccountPanel.savedTvFocusRef = new WeakReference<>(driveCard);
        }
        final boolean logged = AccountPanel.isDriveLoggedIn(a, drive.key);
        final boolean isUcTv = "uc_tv".equals(drive.key);
        final boolean isUc = "uc".equals(drive.key);
        final boolean directSupported = TvNetdiskDirectQr.supports(drive.key);
        final java.util.List<String> optList = new java.util.ArrayList<>();
        if (isUcTv) {
            optList.add("扫码② UC TV 双端加速（免会员原画）");
        } else if (directSupported) {
            optList.add("官方直连扫码登录（推荐）");
            if (isUc) optList.add("扫码② UC TV 双端加速（免会员原画）");
        }
        if (!isUcTv) optList.add("站源弹窗扫码 / 获取二维码");
        optList.add("手机扫码粘贴 Cookie / Token");
        if (logged) optList.add("清除该网盘登录凭据");
        final String[] options = optList.toArray(new String[0]);
        Runnable afterChange =
                () -> {
                    if (refreshDriveStates != null) refreshDriveStates.run();
                    if (reloadEmbeddedConfig != null) reloadEmbeddedConfig.run();
                };
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle(drive.providerName + " · 操作选项")
                .setItems(
                        options,
                        (d, idx) -> {
                            d.dismiss();
                            String picked = options[idx];
                            if (picked.startsWith("扫码②")) {
                                NetdiskQrBubble.showNativeUcTvQrBubble(a, driveCard, afterChange);
                            } else if (picked.startsWith("官方直连扫码")) {
                                NetdiskQrBubble.showNativeDirectQrBubble(
                                        a, driveCard, drive.key, drive.providerName, afterChange);
                            } else if (picked.startsWith("站源弹窗扫码")) {
                                a.ensureStoragePermissionForNetdisk(
                                        () -> {
                                            NetdiskQrBubble.arm(
                                                    a,
                                                    driveCard,
                                                    drive.key,
                                                    drive.providerName,
                                                    activeSite,
                                                    afterChange);
                                            dispatchDriveLoginAction(a, activeSite, drive, false);
                                        });
                            } else if (picked.startsWith("手机扫码粘贴")) {
                                a.ensureStoragePermissionForNetdisk(
                                        () ->
                                                NetdiskQrBubble.showLanCookieBubble(
                                                        a,
                                                        driveCard,
                                                        drive.key,
                                                        drive.providerName,
                                                        afterChange));
                            } else if (picked.startsWith("清除该网盘") && logged) {
                                NetdiskCookieSync.purgeDriveCredentialsEverywhere(
                                        a, drive.key, afterChange);
                            }
                        })
                .setNegativeButton("取消", null)
                .show();
    }

    static boolean isRedundantEmbeddedNetdiskCard(Cms.Video item) {
        if (item == null) return true;
        String title = item.title == null ? "" : item.title.trim();
        String act = item.action == null ? "" : item.action.trim();
        String id = item.id == null ? "" : item.id.trim();
        String code = !act.isEmpty() ? act : id;
        String lowerCode = code.toLowerCase(Locale.ROOT);
        if ("folder".equalsIgnoreCase(item.tag)) {
            return "网盘登录".equals(title) || "云盘登录".equals(title);
        }
        if ("LoginShow".equalsIgnoreCase(code)
                || title.contains("登入自己网盘")
                || title.contains("登录自己网盘")
                || title.contains("全部网盘登录")
                || title.contains("全部云盘授权")) {
            return true;
        }
        boolean isClearAction =
                title.contains("清除")
                        || title.contains("清空")
                        || title.contains("删除")
                        || title.contains("注销");
        if (isClearAction
                && (title.contains("Cookie")
                        || title.contains("cookie")
                        || title.contains("token")
                        || title.contains("Token")
                        || PluginDialogStyler.detectDriveKeyFromLabel(title) != null)) {
            return true;
        }
        if ("panSortShow".equalsIgnoreCase(code)
                || "panSourceSortShow".equalsIgnoreCase(code)
                || "pushCkShow".equalsIgnoreCase(code)
                || title.contains("网盘线路前后顺序")) {
            return true;
        }
        if (PluginDialogStyler.detectDriveKeyFromLabel(title + " " + code) != null) {
            if (title.contains("扫码")
                    || title.contains("登录")
                    || title.contains("登入")
                    || title.contains("授权")
                    || title.contains("绑定")
                    || title.contains("Cookie")
                    || title.contains("Token")
                    || RX_NETDISK_ACTION_CODE.matcher(lowerCode).matches()) {
                return true;
            }
        }
        return false;
    }

    static boolean isMyDriveSupportedKey(String driveKey) {
        if (driveKey == null) return false;
        String k = driveKey.trim().toLowerCase(Locale.ROOT);
        return "quark".equals(k) || "uc".equals(k) || "baidu".equals(k) || "ali".equals(k);
    }

    static Cms.Site selectBestConfigSiteForDrive(
            java.util.List<Cms.Site> allCenters, Cms.Site activeSite, String driveKey) {
        if (activeSite != null) {
            String activeRoute = resolveDirectDriveRoute(activeSite, driveKey);
            if (!activeRoute.startsWith("unsupported:") && !activeRoute.startsWith("lan:")) {
                return activeSite;
            }
        }
        if (allCenters == null || allCenters.isEmpty()) return null;
        Cms.Site dynamicFallback = null;
        for (Cms.Site candidate : allCenters) {
            if (candidate == null) continue;
            String route = resolveDirectDriveRoute(candidate, driveKey);
            if (route.startsWith("direct:")) {
                return candidate;
            }
            if (dynamicFallback == null
                    && !route.startsWith("unsupported:")
                    && !route.startsWith("lan:")) {
                dynamicFallback = candidate;
            }
        }
        return dynamicFallback;
    }

    static void showConfigCenterSwitcher(
            final MainActivity a,
            final java.util.List<Cms.Site> centers,
            final Cms.Site activeCenter,
            final View anchor) {
        String[] labels = new String[centers.size()];
        int checked = 0;
        for (int i = 0; i < centers.size(); i++) {
            Cms.Site c = centers.get(i);
            labels[i] = "[" + SourcePicker.siteGroup(c) + "] " + c.name;
            if (activeCenter != null && activeCenter.key.equals(c.key)) checked = i;
        }
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle("切换当前绑定的配置中心")
                .setSingleChoiceItems(
                        labels,
                        checked,
                        (d, idx) -> {
                            d.dismiss();
                            Cms.Site picked = centers.get(idx);
                            NetdiskQrBubble.dismissActive(false);
                            if (a.prefs != null) {
                                a.prefs
                                        .edit()
                                        .putString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, picked.key)
                                        .apply();
                            }
                            a.toast("已绑定配置中心：" + picked.name);
                            AccountPanel.show(a, anchor);
                        })
                .setNegativeButton("返回", (d, w) -> AccountPanel.show(a, anchor))
                .show();
    }

    /**
     * Resolves the direct per-drive QR login route for a given config center site without stopping
     * at the old intermediate multi-drive dialog.
     */
    static String resolveDirectDriveRoute(Cms.Site configSite, String driveKey) {
        AccountPanel.DriveSpec matched = null;
        if (driveKey != null) {
            String clean = driveKey.trim();
            for (AccountPanel.DriveSpec d : AccountPanel.DRIVES) {
                if (d.key.equalsIgnoreCase(clean)) {
                    matched = d;
                    break;
                }
            }
        }
        if (matched == null) return "lan:cookie";
        if (configSite == null) return "lan:cookie";
        String api = configSite.api == null ? "" : configSite.api.toLowerCase(Locale.ROOT);
        String key = configSite.key == null ? "" : configSite.key.toLowerCase(Locale.ROOT);
        if (api.contains("panconfig") || key.contains("panconfig")) {
            if (!"LoginShow".equals(matched.panConfigCode)) {
                return "direct:" + matched.panConfigCode;
            }
            return "dynamic:" + matched.key;
        }
        if (api.contains("wexconfig")
                || api.contains("wexokconfig")
                || key.contains("wexconfig")
                || key.contains("wexokconfig")) {
            return "direct:" + matched.wexConfigCode;
        }
        if (api.contains("mydrive") || key.contains("mydrive")) {
            return isMyDriveSupportedKey(matched.key) ? "forward:LoginShow" : "unsupported:mydrive";
        }
        return "dynamic:" + matched.key;
    }

     static void dispatchDriveLoginAction(
            final MainActivity a, final Cms.Site configSite, final AccountPanel.DriveSpec drive) {
        dispatchDriveLoginAction(a, configSite, drive, false);
    }

     static void dispatchDriveLoginAction(
            final MainActivity a,
            final Cms.Site preferredSite,
            final AccountPanel.DriveSpec drive,
            final boolean toggleEnableOnly) {
        a.ensureStoragePermissionForNetdisk(
                () -> {
                    try {
                        CspEngine.syncAllPluginActivities(a);
                        Cms.Site configSite =
                                selectBestConfigSiteForDrive(
                                        AccountPanel.findAllConfigCenterSites(a), preferredSite, drive.key);
                        if (!toggleEnableOnly) NetdiskQrBubble.bindSource(a, configSite);
                        String route = resolveDirectDriveRoute(configSite, drive.key);
                        if (configSite == null
                                || route.startsWith("unsupported:")
                                || route.startsWith("lan:")) {
                            PluginDialogStyler.clearDirectDriveForward();
                            if (!toggleEnableOnly
                                    && NetdiskQrBubble.fallbackActiveToLanCookieBubble(a)) {
                                return;
                            }
                            a.toast("请点击该网盘卡片扫码填写 Cookie / Token，再手动同步到片源");
                            return;
                        }
                        if (toggleEnableOnly
                                && route.startsWith("direct:")
                                && (configSite.api != null
                                                && (configSite
                                                                .api
                                                                .toLowerCase(Locale.ROOT)
                                                                .contains("wexconfig")
                                                        || configSite
                                                                .api
                                                                .toLowerCase(Locale.ROOT)
                                                                .contains("wexokconfig"))
                                        || (configSite.key != null
                                                && configSite
                                                        .key
                                                        .toLowerCase(Locale.ROOT)
                                                        .contains("wexconfig")))) {
                            PluginDialogStyler.clearDirectDriveForward();
                            PluginDialogStyler.watch(a);
                            a.sourceAction(configSite, "pankaiguan");
                            return;
                        }
                        if (!toggleEnableOnly && route.startsWith("direct:")) {
                            PluginDialogStyler.clearDirectDriveForward();
                            PluginDialogStyler.watch(a);
                            a.sourceAction(configSite, route.substring("direct:".length()));
                            return;
                        }
                        if (route.startsWith("dynamic:")) {
                            PluginDialogStyler.watch(a);
                            new SettingsScreen(a)
                                    .openDirectDriveConfigAction(
                                            configSite, drive.key, toggleEnableOnly);
                            return;
                        }
                        // MyDrive / LoginShow spiders: transparently auto-forward past the
                        // intermediate multi-drive dialog straight to this drive's QR login dialog.
                        PluginDialogStyler.armDirectDriveForward(a, drive.key, toggleEnableOnly);
                        a.sourceAction(configSite, "LoginShow");
                    } catch (Throwable t) {
                        PluginDialogStyler.clearDirectDriveForward();
                        AppLog.w(
                                "AccountPanel", "dispatchDriveLoginAction failed: " + drive.key, t);
                        if (!toggleEnableOnly
                                && NetdiskQrBubble.fallbackActiveToLanCookieBubble(a)) {
                            return;
                        }
                        a.notice(a.message(t));
                    }
                });
    }
}
