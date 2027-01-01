// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.text.TextUtils
import android.view.View
import android.widget.Button
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.regex.Pattern

/**
 * Extracted netdisk drive card menu, embedded card filter, config center switcher, and direct
 * login route dispatcher from [AccountPanel].
 */
internal object AccountPanelDriveRoutingSupport {
    private val RX_NETDISK_ACTION_CODE: Pattern =
        Pattern.compile(
            "^(quark|uccookie|uctoken|baidu|pan115|pan189|pan139|guangya|thunder|pan123.*|quarkcookie|ucpancookie|baidupanlogin|aliyuntoken|115pancookie|pikpak|tianyilogin|ydyuncookie|panxunleiuser)$"
        )

    @JvmStatic
    fun styleTvCompatPill(a: MainActivity, item: Button, normalBg: Int, normalFg: Int) {
        UiCompat.setDefaultFocusHighlightEnabled(item, false)
        item.minWidth = 0
        item.minimumWidth = 0
        item.isSingleLine = true
        item.ellipsize = TextUtils.TruncateAt.END
        item.textSize = 14f
        val padH = a.dp(10f)
        item.setPadding(padH, 0, padH, 0)
        item.elevation = 0f
        item.background = TvSurface.rounded(normalBg, a.dp(14f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
        item.setTextColor(normalFg)
        item.onFocusChangeListener = View.OnFocusChangeListener { _, f ->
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
                1.015f
            )
        }
    }

    @JvmStatic
    fun showDriveCardMenu(
        a: MainActivity,
        driveCard: Button?,
        drive: AccountPanel.DriveSpec,
        activeSite: Cms.Site?,
        refreshDriveStates: Runnable?,
        reloadEmbeddedConfig: Runnable?
    ) {
        if (driveCard != null) {
            AccountPanel.savedTvFocusRef = WeakReference(driveCard)
        }
        val logged = AccountPanel.isDriveLoggedIn(a, drive.key)
        val isUcTv = "uc_tv" == drive.key
        val isUc = "uc" == drive.key
        val directSupported = TvNetdiskDirectQr.supports(drive.key)
        val optList = ArrayList<String>(5)
        if (isUcTv) {
            optList.add("扫码② UC TV 双端加速（免会员原画）")
        } else if (directSupported) {
            optList.add("官方直连扫码登录（推荐）")
            if (isUc) optList.add("扫码② UC TV 双端加速（免会员原画）")
        }
        if (!isUcTv) optList.add("站源弹窗扫码 / 获取二维码")
        optList.add("手机扫码粘贴 Cookie / Token")
        if (logged) optList.add("清除该网盘登录凭据")
        val options = optList.toTypedArray()
        val afterChange = Runnable {
            refreshDriveStates?.run()
            reloadEmbeddedConfig?.run()
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("${drive.providerName} · 操作选项")
            .setItems(options) { d, idx ->
                TvDialogFocusCoordinator.safeDismiss(d)
                if (idx !in options.indices) return@setItems
                val picked = options[idx]
                when {
                    picked.startsWith("扫码②") ->
                        NetdiskQrBubble.showNativeUcTvQrBubble(a, driveCard, afterChange)
                    picked.startsWith("官方直连扫码") ->
                        NetdiskQrBubble.showNativeDirectQrBubble(
                            a, driveCard, drive.key, drive.providerName, afterChange
                        )
                    picked.startsWith("站源弹窗扫码") ->
                        a.ensureStoragePermissionForNetdisk {
                            NetdiskQrBubble.arm(
                                a,
                                driveCard,
                                drive.key,
                                drive.providerName,
                                activeSite,
                                afterChange
                            )
                            dispatchDriveLoginAction(a, activeSite, drive, false)
                        }
                    picked.startsWith("手机扫码粘贴") ->
                        a.ensureStoragePermissionForNetdisk {
                            NetdiskQrBubble.showLanCookieBubble(
                                a,
                                driveCard,
                                drive.key,
                                drive.providerName,
                                afterChange
                            )
                        }
                    picked.startsWith("清除该网盘") && logged ->
                        NetdiskCookieSync.purgeDriveCredentialsEverywhere(
                            a, drive.key, afterChange
                        )
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    @JvmStatic
    fun isRedundantEmbeddedNetdiskCard(item: Cms.Video?): Boolean {
        if (item == null) return true
        val title = item.title?.trim().orEmpty()
        val act = item.action?.trim().orEmpty()
        val id = item.id?.trim().orEmpty()
        val code = if (act.isNotEmpty()) act else id
        val lowerCode = code.lowercase(Locale.ROOT)
        if ("folder".equals(item.tag, ignoreCase = true)) {
            return "网盘登录" == title || "云盘登录" == title
        }
        if ("LoginShow".equals(code, ignoreCase = true) ||
            title.contains("登入自己网盘") ||
            title.contains("登录自己网盘") ||
            title.contains("全部网盘登录") ||
            title.contains("全部云盘授权")
        ) {
            return true
        }
        val isClearAction =
            title.contains("清除") ||
                title.contains("清空") ||
                title.contains("删除") ||
                title.contains("注销")
        if (isClearAction &&
            (title.contains("Cookie", ignoreCase = true) ||
                title.contains("token", ignoreCase = true) ||
                PluginDialogStyler.detectDriveKeyFromLabel(title) != null)
        ) {
            return true
        }
        if ("panSortShow".equals(code, ignoreCase = true) ||
            "panSourceSortShow".equals(code, ignoreCase = true) ||
            "pushCkShow".equals(code, ignoreCase = true) ||
            title.contains("网盘线路前后顺序")
        ) {
            return true
        }
        if (PluginDialogStyler.detectDriveKeyFromLabel("$title $code") != null) {
            if (title.contains("扫码") ||
                title.contains("登录") ||
                title.contains("登入") ||
                title.contains("授权") ||
                title.contains("绑定") ||
                title.contains("Cookie") ||
                title.contains("Token") ||
                RX_NETDISK_ACTION_CODE.matcher(lowerCode).matches()
            ) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun isMyDriveSupportedKey(driveKey: String?): Boolean {
        if (driveKey == null) return false
        return when (driveKey.trim().lowercase(Locale.ROOT)) {
            "quark", "uc", "baidu", "ali" -> true
            else -> false
        }
    }

    @JvmStatic
    fun selectBestConfigSiteForDrive(
        allCenters: List<Cms.Site>?,
        activeSite: Cms.Site?,
        driveKey: String?
    ): Cms.Site? {
        if (activeSite != null) {
            val activeRoute = resolveDirectDriveRoute(activeSite, driveKey)
            if (!activeRoute.startsWith("unsupported:") && !activeRoute.startsWith("lan:")) {
                return activeSite
            }
        }
        if (allCenters.isNullOrEmpty()) return null
        var dynamicFallback: Cms.Site? = null
        for (candidate in allCenters) {
            if (candidate == null) continue
            val route = resolveDirectDriveRoute(candidate, driveKey)
            if (route.startsWith("direct:")) {
                return candidate
            }
            if (dynamicFallback == null &&
                !route.startsWith("unsupported:") &&
                !route.startsWith("lan:")
            ) {
                dynamicFallback = candidate
            }
        }
        return dynamicFallback
    }

    @JvmStatic
    fun showConfigCenterSwitcher(
        a: MainActivity,
        centers: List<Cms.Site>?,
        activeCenter: Cms.Site?,
        anchor: View?
    ) {
        if (centers.isNullOrEmpty()) return
        val labels = Array(centers.size) { i ->
            val c = centers[i]
            "[${SourcePicker.siteGroup(c)}] ${c.name}"
        }
        var checked = 0
        if (activeCenter != null) {
            for (i in centers.indices) {
                if (activeCenter.key == centers[i].key) {
                    checked = i
                    break
                }
            }
        }
        AppDialog.Builder(a)
            .wrapChoices()
            .setTitle("切换当前绑定的配置中心")
            .setSingleChoiceItems(labels, checked) { d, idx ->
                TvDialogFocusCoordinator.safeDismiss(d)
                if (idx !in centers.indices) return@setSingleChoiceItems
                val picked = centers[idx]
                NetdiskQrBubble.dismissActive(false)
                a.prefs?.edit()?.putString(Prefs.ACCOUNT_CONFIG_CENTER_KEY, picked.key)?.apply()
                a.toast("已绑定配置中心：${picked.name}")
                AccountPanel.show(a, anchor)
            }
            .setNegativeButton("返回") { _, _ -> AccountPanel.show(a, anchor) }
            .show()
    }

    /**
     * Resolves the direct per-drive QR login route for a given config center site without stopping
     * at the old intermediate multi-drive dialog.
     */
    @JvmStatic
    fun resolveDirectDriveRoute(configSite: Cms.Site?, driveKey: String?): String {
        var matched: AccountPanel.DriveSpec? = null
        if (driveKey != null) {
            val clean = driveKey.trim()
            for (d in AccountPanel.DRIVES) {
                if (d.key.equals(clean, ignoreCase = true)) {
                    matched = d
                    break
                }
            }
        }
        if (matched == null || configSite == null) return "lan:cookie"
        val api = configSite.api?.lowercase(Locale.ROOT).orEmpty()
        val key = configSite.key?.lowercase(Locale.ROOT).orEmpty()
        if (api.contains("panconfig") || key.contains("panconfig")) {
            return if ("LoginShow" != matched.panConfigCode) {
                "direct:${matched.panConfigCode}"
            } else {
                "dynamic:${matched.key}"
            }
        }
        if (api.contains("wexconfig") ||
            api.contains("wexokconfig") ||
            key.contains("wexconfig") ||
            key.contains("wexokconfig")
        ) {
            return "direct:${matched.wexConfigCode}"
        }
        if (api.contains("mydrive") || key.contains("mydrive")) {
            return if (isMyDriveSupportedKey(matched.key)) "forward:LoginShow" else "unsupported:mydrive"
        }
        return "dynamic:${matched.key}"
    }

    @JvmStatic
    fun dispatchDriveLoginAction(
        a: MainActivity,
        configSite: Cms.Site?,
        drive: AccountPanel.DriveSpec
    ) {
        dispatchDriveLoginAction(a, configSite, drive, false)
    }

    @JvmStatic
    fun dispatchDriveLoginAction(
        a: MainActivity,
        preferredSite: Cms.Site?,
        drive: AccountPanel.DriveSpec?,
        toggleEnableOnly: Boolean
    ) {
        if (drive == null) return
        a.ensureStoragePermissionForNetdisk {
            try {
                CspEngine.syncAllPluginActivities(a)
                val configSite = selectBestConfigSiteForDrive(
                    AccountPanel.findAllConfigCenterSites(a), preferredSite, drive.key
                )
                if (!toggleEnableOnly) NetdiskQrBubble.bindSource(a, configSite)
                val route = resolveDirectDriveRoute(configSite, drive.key)
                if (configSite == null ||
                    route.startsWith("unsupported:") ||
                    route.startsWith("lan:")
                ) {
                    PluginDialogStyler.clearDirectDriveForward()
                    if (!toggleEnableOnly && NetdiskQrBubble.fallbackActiveToLanCookieBubble(a)) {
                        return@ensureStoragePermissionForNetdisk
                    }
                    a.toast("请点击该网盘卡片扫码填写 Cookie / Token，再手动同步到片源")
                    return@ensureStoragePermissionForNetdisk
                }
                val lowerApi = configSite.api?.lowercase(Locale.ROOT).orEmpty()
                val lowerKey = configSite.key?.lowercase(Locale.ROOT).orEmpty()
                if (toggleEnableOnly &&
                    route.startsWith("direct:") &&
                    (lowerApi.contains("wexconfig") ||
                        lowerApi.contains("wexokconfig") ||
                        lowerKey.contains("wexconfig"))
                ) {
                    PluginDialogStyler.clearDirectDriveForward()
                    PluginDialogStyler.watch(a)
                    a.sourceAction(configSite, "pankaiguan")
                    return@ensureStoragePermissionForNetdisk
                }
                if (!toggleEnableOnly && route.startsWith("direct:")) {
                    PluginDialogStyler.clearDirectDriveForward()
                    PluginDialogStyler.watch(a)
                    a.sourceAction(configSite, route.substring("direct:".length))
                    return@ensureStoragePermissionForNetdisk
                }
                if (route.startsWith("dynamic:")) {
                    PluginDialogStyler.watch(a)
                    SettingsScreen(a).openDirectDriveConfigAction(
                        configSite, drive.key, toggleEnableOnly
                    )
                    return@ensureStoragePermissionForNetdisk
                }
                // MyDrive / LoginShow spiders: transparently auto-forward past the
                // intermediate multi-drive dialog straight to this drive's QR login dialog.
                PluginDialogStyler.armDirectDriveForward(a, drive.key, toggleEnableOnly)
                a.sourceAction(configSite, "LoginShow")
            } catch (t: Throwable) {
                PluginDialogStyler.clearDirectDriveForward()
                AppLog.w("AccountPanel", "dispatchDriveLoginAction failed: ${drive.key}", t)
                if (!toggleEnableOnly && NetdiskQrBubble.fallbackActiveToLanCookieBubble(a)) {
                    return@ensureStoragePermissionForNetdisk
                }
                a.notice(a.message(t))
            }
        }
    }
}
