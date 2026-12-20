// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.emby.EmbyLibrary
import java.util.TreeSet

/** TV library entry points independent of the currently enabled subscription. */
internal object TvMediaLibraryPicker {
    @JvmStatic
    fun chooseView(a: MainActivity) {
        if (a.privateMode) return
        AppDialog.Builder(a)
            .setTitle("片库视图")
            .setItems(arrayOf("媒体库", "订阅片源")) { _, i ->
                if (i == 0) show(a)
                else SourcePicker.showManageSubscriptions(a)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    @JvmStatic
    fun embySites(activeSites: List<Cms.Site>, localAccountKeys: Set<String>): List<Cms.Site> {
        val sites = LinkedHashMap<String, Cms.Site>()
        for (site in activeSites) {
            if (site != null && accountReference(site.api) && !sites.containsKey(site.api)) {
                sites[site.api] = site
            }
        }
        var unnamed = 0
        for (api in TreeSet(localAccountKeys)) {
            if (!accountReference(api) || sites.containsKey(api)) continue
            val id = api.substring(EmbyLibrary.PREFIX.length)
            val site = Cms.Site()
            site.key = "emby_$id"
            site.api = api
            site.type = 1
            site.name = "Emby 媒体库 ${++unnamed}"
            sites[api] = site
        }
        return ArrayList(sites.values)
    }

    private fun accountReference(api: String?): Boolean =
        api != null && api.startsWith(EmbyLibrary.PREFIX) && api.length > EmbyLibrary.PREFIX.length

    @JvmStatic
    fun show(a: MainActivity) {
        if (a.privateMode) return
        val labels = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()
        val localKeys = a.getSharedPreferences("emby.accounts", 0).all.keys
        val current = a.config?.sites ?: emptyList()
        for (site in embySites(current, localKeys)) {
            val connected = localKeys.contains(site.api)
            val name = if (site.name.isNullOrBlank()) "Emby 媒体库" else site.name
            labels.add(if (connected) name else "$name · 需在电视登录")
            actions.add(if (connected) { { browse(a, site, "", name) } } else { { EmbyEngine.connect(a) } })
        }
        val mounts = HashSet<String>()
        for (mount in AlistAccounts.list(a)) {
            val site = Cms.Site()
            site.api = mount.apiUri()
            mounts.add(site.api)
            site.key = mount.siteKey()
            site.type = 4
            site.name = "AList · ${mount.name}"
            labels.add(site.name)
            actions.add { browse(a, site, mount.rootPath, site.name) }
        }
        for (site in current) {
            if (site != null && site.api != null && site.api.startsWith(AlistEngine.PREFIX) && mounts.add(site.api)) {
                val name = if (site.name.isNullOrBlank()) "AList" else site.name
                labels.add("$name · 需在电视挂载")
                actions.add { AlistAccounts.openManager(a) }
            }
        }
        labels.add("本地与移动硬盘")
        actions.add { a.open(MainActivity.Screen { TvLocalDriveScreen(a).show() }, true) }
        labels.add("连接 Emby（在此电视登录）")
        actions.add { EmbyEngine.connect(a) }
        labels.add("管理 AList 网盘")
        actions.add { AlistAccounts.openManager(a) }
        labels.add("切换到订阅片源")
        actions.add { SourcePicker.showManageSubscriptions(a) }
        AppDialog.Builder(a)
            .setTitle("媒体库")
            .wrapChoices()
            .setItems(labels.toTypedArray()) { _, i -> actions[i]() }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun browse(a: MainActivity, site: Cms.Site, root: String, title: String) {
        a.open(MainActivity.Screen { a.videos(site, root, title, 1, null) }, true)
    }
}
