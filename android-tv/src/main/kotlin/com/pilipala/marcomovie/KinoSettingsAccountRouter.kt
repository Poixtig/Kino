// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.util.Locale

/**
 * Netdisk account action routing and dynamic config-site pickers extracted from [SettingsScreen]
 * with activity-destroy guards, null-safe listing/video traversal, and deduplicated picker dispatch.
 */
internal object KinoSettingsAccountRouter {

    private val PAN_CONFIG_LABELS = arrayOf(
        "夸克网盘扫码登录",
        "UC网盘 Cookie 扫码登录",
        "UC网盘 TV Token 扫码登录",
        "百度网盘扫码登录",
        "115网盘扫码登录",
        "天翼网盘扫码登录",
        "天翼网盘账号密码登录",
        "移动云盘扫码登录",
        "光鸭网盘扫码登录",
        "迅雷云盘扫码登录",
        "哔哩哔哩扫码登录",
        "123网盘账号密码设置",
        "打开完整配置中心",
    )

    private val PAN_CONFIG_CODES = arrayOf(
        "quark",
        "uccookie",
        "uctoken",
        "baidu",
        "pan115",
        "pan189",
        "pan189account",
        "pan139",
        "guangya",
        "thunder",
        "bili",
        "pan123manual",
        "__open_config__",
    )

    private val WEX_CONFIG_LABELS = arrayOf(
        "夸克网盘扫码 / Cookie 设置",
        "UC网盘扫码 / Cookie 设置①",
        "UC网盘 TV 扫码设置②",
        "阿里云盘扫码 / Token 设置",
        "百度网盘扫码登录",
        "115网盘扫码 / Cookie 设置",
        "天翼云盘账号登录",
        "移动云盘 Cookie 设置",
        "123云盘账号登录",
        "迅雷云盘账号登录",
        "哔哩哔哩扫码 / Cookie 设置",
        "网盘启用开关设置",
        "打开完整配置中心",
    )

    private val WEX_CONFIG_CODES = arrayOf(
        "quarkcookie",
        "ucpancookie",
        "uctvpancookie",
        "aliyuntoken",
        "baidupanlogin",
        "115pancookie",
        "tianyilogin",
        "ydyuncookie",
        "pan123login",
        "panxunleiuser",
        "bilicookie",
        "pankaiguan",
        "__open_config__",
    )

    private fun isActivityStale(a: MainActivity, ticket: Int): Boolean =
        a.isFinishing || a.isDestroyed || ticket != a.generation

    private fun dispatchPickerCodes(
        screen: SettingsScreen,
        targetSite: Cms.Site,
        labels: Array<String>,
        codes: Array<String>,
    ) {
        screen.showAccountActionPicker(
            "网盘扫码与账号登录",
            "选择需要扫码或配置凭据的网盘服务",
            labels,
            SettingsScreen.AccountChoice { idx ->
                if (idx < 0 || idx >= codes.size) return@AccountChoice
                val code = codes[idx]
                if ("__open_config__" == code) {
                    screen.openConfigSiteHome(targetSite)
                } else {
                    screen.a.sourceAction(targetSite, code)
                }
            },
        )
    }

    @JvmStatic
    fun showDynamicVideoPicker(
        screen: SettingsScreen,
        targetSite: Cms.Site,
        title: String?,
        videos: List<Cms.Video>?,
    ) {
        if (videos.isNullOrEmpty()) {
            screen.openConfigSiteHome(targetSite)
            return
        }
        val labels = Array(videos.size + 1) { "" }
        for (i in videos.indices) {
            val v = videos[i]
            val name = v?.title?.trim().orEmpty()
            val rem = v?.remarks?.trim().orEmpty()
            labels[i] =
                if (rem.isNotEmpty() && rem != name) {
                    "$name · $rem"
                } else {
                    name
                }
        }
        labels[videos.size] = "打开完整配置中心"
        screen.showAccountActionPicker(
            title ?: "",
            "选择需要执行的网盘配置操作",
            labels,
            SettingsScreen.AccountChoice { idx ->
                if (idx < 0 || idx > videos.size) return@AccountChoice
                if (idx == videos.size) {
                    screen.openConfigSiteHome(targetSite)
                } else {
                    val picked = videos[idx]
                    if (picked != null) {
                        screen.a.openListing(targetSite, picked)
                    } else {
                        screen.openConfigSiteHome(targetSite)
                    }
                }
            },
        )
    }

    @JvmStatic
    fun openDynamicConfigCategory(screen: SettingsScreen, targetSite: Cms.Site, cat: Cms.Category?) {
        val a = screen.a
        if (cat == null) {
            screen.openConfigSiteHome(targetSite)
            return
        }
        val ticket = a.generation
        try {
            a.worker.execute {
                try {
                    CspEngine.syncAllPluginActivities(a)
                    val eng = a.engine(targetSite)
                    val list = Cms.listing(eng.category(cat.id, 1))
                    a.ui?.post {
                        if (isActivityStale(a, ticket)) return@post
                        showDynamicVideoPicker(screen, targetSite, cat.name, list?.videos)
                    }
                } catch (_: Throwable) {
                    a.ui?.post {
                        if (isActivityStale(a, ticket)) return@post
                        screen.openConfigSiteHome(targetSite)
                    }
                }
            }
        } catch (_: Throwable) {
            screen.openConfigSiteHome(targetSite)
        }
    }

    @JvmStatic
    fun openDynamicConfigSiteAction(
        screen: SettingsScreen,
        targetSite: Cms.Site,
        action: String?,
    ) {
        val a = screen.a
        val ticket = a.generation
        val wantSort = "panSortShow" == action || "panSourceSortShow" == action
        try {
            a.worker.execute {
                try {
                    CspEngine.syncAllPluginActivities(a)
                    val eng = a.engine(targetSite)
                    val homeRaw = eng.home()
                    val cats = Cms.categories(homeRaw)
                    val homeList =
                        try {
                            Cms.listing(homeRaw)
                        } catch (_: Throwable) {
                            null
                        }
                    if (wantSort) {
                        var sortCard = SettingsScreen.findSortCard(homeList?.videos)
                        if (sortCard == null && cats != null) {
                            for (c in cats) {
                                if (c == null) continue
                                val cid = c.id?.lowercase(Locale.ROOT).orEmpty()
                                val cname = c.name.orEmpty()
                                if (cid.contains("pan") ||
                                    cid.contains("config") ||
                                    cname.contains("网盘") ||
                                    cname.contains("配置")
                                ) {
                                    try {
                                        val cl = Cms.listing(eng.category(c.id, 1))
                                        sortCard = SettingsScreen.findSortCard(cl?.videos)
                                        if (sortCard != null) break
                                    } catch (_: Throwable) {
                                    }
                                }
                            }
                        }
                        if (sortCard != null) {
                            val found = sortCard
                            a.ui?.post {
                                if (isActivityStale(a, ticket)) return@post
                                a.openListing(targetSite, found)
                            }
                            return@execute
                        }
                    }
                    if (cats != null && cats.isNotEmpty()) {
                        a.ui?.post {
                            if (isActivityStale(a, ticket)) return@post
                            val labels = Array(cats.size + 1) { "" }
                            for (i in cats.indices) {
                                labels[i] = cats[i]?.name.orEmpty()
                            }
                            labels[cats.size] = "打开完整配置中心"
                            screen.showAccountActionPicker(
                                targetSite.name ?: "",
                                "选择需要配置的网盘或功能分类",
                                labels,
                                SettingsScreen.AccountChoice { idx ->
                                    if (idx < 0 || idx > cats.size) return@AccountChoice
                                    if (idx == cats.size) {
                                        screen.openConfigSiteHome(targetSite)
                                    } else {
                                        openDynamicConfigCategory(screen, targetSite, cats[idx])
                                    }
                                },
                            )
                        }
                        return@execute
                    }
                    val homeVideos = homeList?.videos
                    if (homeVideos != null && homeVideos.isNotEmpty()) {
                        a.ui?.post {
                            if (isActivityStale(a, ticket)) return@post
                            showDynamicVideoPicker(screen, targetSite, targetSite.name, homeVideos)
                        }
                        return@execute
                    }
                    a.ui?.post {
                        if (isActivityStale(a, ticket)) return@post
                        screen.openConfigSiteHome(targetSite)
                    }
                } catch (_: Throwable) {
                    a.ui?.post {
                        if (isActivityStale(a, ticket)) return@post
                        screen.openConfigSiteHome(targetSite)
                    }
                }
            }
        } catch (_: Throwable) {
            screen.openConfigSiteHome(targetSite)
        }
    }

    @JvmStatic
    fun accountAction(screen: SettingsScreen, action: String?, explicitConfigSite: Cms.Site?) {
        val a = screen.a
        val cfg = a.config
        if (cfg != null) {
            val sites = cfg.sites ?: emptyList()
            var fallback = explicitConfigSite
            if (fallback == null) {
                fallback = AccountPanel.findConfigCenterSite(a)
            }
            if (fallback == null) {
                val currentKey = a.prefs?.getString(Prefs.SELECTED_SITE, "").orEmpty()
                if (currentKey.isNotEmpty()) {
                    for (site in sites) {
                        if (site != null &&
                            currentKey == site.key &&
                            SourceController.isDedicatedConfigSite(site)
                        ) {
                            fallback = site
                            break
                        }
                    }
                }
            }
            if (fallback == null) {
                for (site in sites) {
                    if (site == null) continue
                    if (site.api != null &&
                        site.api.lowercase(Locale.ROOT).contains("mydrive")
                    ) {
                        fallback = site
                        break
                    }
                    if (fallback == null && SourceController.isDedicatedConfigSite(site)) {
                        fallback = site
                    }
                }
            }
            if (fallback == null) {
                for (site in sites) {
                    if (site != null && SourceController.isConfigOrNetdiskSite(site)) {
                        fallback = site
                        break
                    }
                }
            }
            if (fallback != null) {
                if (!a.available(fallback)) {
                    a.notice("请先在“搜索与数据”中启用来源扩展。")
                    return
                }
                val targetSite = fallback
                val api = targetSite.api?.lowercase(Locale.ROOT).orEmpty()
                val key = targetSite.key?.lowercase(Locale.ROOT).orEmpty()
                if (api.contains("mydrive") || key.contains("mydrive")) {
                    a.ensureStoragePermissionForNetdisk(Runnable { a.sourceAction(targetSite, action) })
                    return
                }
                if (api.contains("panconfig") || key.contains("panconfig")) {
                    if ("LoginShow" == action) {
                        dispatchPickerCodes(screen, targetSite, PAN_CONFIG_LABELS, PAN_CONFIG_CODES)
                        return
                    }
                    if ("pushCkShow" == action) {
                        a.sourceAction(targetSite, "web")
                        return
                    }
                    if ("panSortShow" == action || "panSourceSortShow" == action) {
                        a.sourceAction(targetSite, "panorder")
                        return
                    }
                }
                if (api.contains("wexconfig") ||
                    api.contains("wexokconfig") ||
                    key.contains("wexconfig") ||
                    key.contains("wexokconfig")
                ) {
                    if ("panSortShow" == action || "panSourceSortShow" == action) {
                        a.sourceAction(targetSite, "panpaixu")
                        return
                    }
                    dispatchPickerCodes(screen, targetSite, WEX_CONFIG_LABELS, WEX_CONFIG_CODES)
                    return
                }
                screen.openDynamicConfigSiteAction(targetSite, action)
                return
            }
        }
        a.notice("当前配置没有提供网盘账号入口，请先导入支持网盘的配置源。")
    }
}
