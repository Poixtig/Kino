// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout

internal class FavoritesScreen(@JvmField val a: MainActivity) {
    class CardLayout(
        @JvmField val columns: Int,
        @JvmField val posterWidthPx: Int,
        @JvmField val posterHeightPx: Int,
        @JvmField val cardPadHPx: Int,
        @JvmField val cellMarginHPx: Int
    )

    companion object {
        /**
         * Pure-JVM responsive grid calculator ensuring total row width never overflows at 100%,
         * 110%, or 120% UI_SCALE_PERCENT across 720p/1080p/4K displays.
         */
        @JvmStatic
        fun computeCardLayout(
            windowWidthPx: Int,
            density: Float,
            bodyHorizontalPadPx: Int,
            requestedColumns: Int
        ): CardLayout {
            val safeDensity = Math.max(0.5f, density)
            val availPx = Math.max(1, windowWidthPx - Math.max(0, bodyHorizontalPadPx))
            var columns = Math.max(4, Math.min(6, requestedColumns))
            val minCellPx = Math.round(122f * safeDensity)
            while (columns > 4 && (availPx / columns) < minCellPx) {
                columns--
            }
            val cellMarginH = Math.max(1, Math.round(5f * safeDensity))
            val cardPadH = Math.max(1, Math.round(5f * safeDensity))
            val posterWPx = Math.max(1, (availPx / columns) - cellMarginH * 2 - cardPadH * 2)
            val posterHPx = Math.round(posterWPx * 1.5f)
            return CardLayout(columns, posterWPx, posterHPx, cardPadH, cellMarginH)
        }
    }

    fun show() {
        a.renderPage("", "")
        val padHPx = a.dp(48f)
        a.body!!.setPadding(padHPx, a.dp(24f), padHPx, a.dp(36f))
        a.body!!.clipChildren = false
        a.body!!.clipToPadding = false

        val entries = Favorites.read(a.prefs.getString(Prefs.FAVORITES, "[]"))
        val rootView = a.root ?: return
        val cv = com.poixtig.kino.compose.KinoComposeHostBridge.createComposeView(a.asActivity()) {
            com.poixtig.kino.compose.KinoComposeFavoritesScreen(
                activity = a,
                entries = entries,
                privateMode = a.privateMode,
                onOpenEntry = { e -> open(e) },
                onCloudSync = { CloudSyncDialog.show(a) { a.refresh() } },
                onBack = { a.onBackPressed() },
            )
        }
        cv.tag = "favorites-compose"
        rootView.addView(cv, android.widget.FrameLayout.LayoutParams(-1, -1))
        a.scroll?.visibility = View.GONE
        a.tvInitialFocus = cv
    }

    fun open(e: Favorites.Entry) {
        if (a.isTvDevice() &&
            a.multiSourceStore != null &&
            a.configStore != null &&
            !a.privateMode
        ) {
            val msState = a.multiSourceStore.readState()
            if (msState.initialized) {
                val lib = ConfigLibrary(a.configStore.directory)
                val res = a.multiSourceStore.resolveStoredSiteKey(e.site, a.config, lib)
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_ENABLED &&
                    res.activeSite != null &&
                    a.available(res.activeSite)
                ) {
                    a.openListing(res.activeSite, e.video())
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val targetStableKey = res.stableSiteKey
                    val formattedName = SourceDisplayName.format(a, sub.name)
                    AppDialog.Builder(a)
                        .setTitle("「$formattedName」当前已停用")
                        .setMessage("这条收藏来自已停用的订阅源「$formattedName」。可重新启用来源并打开，或选择其他来源搜索。")
                        .setPositiveButton("启用来源") { _, _ ->
                            try {
                                a.multiSourceStore.setSubscriptionEnabled(sub.id, true)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, "")
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(
                                    built,
                                    false,
                                    0,
                                    0,
                                    "已重新启用「$formattedName」"
                                )
                                openMatchingSite(targetStableKey, e)
                            } catch (err: Exception) {
                                a.notice("启用来源失败：" + a.message(err))
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留收藏", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE &&
                    res.subscription != null
                ) {
                    val sub = res.subscription
                    val rawKey = res.rawSiteKey
                    val targetStableKey = res.stableSiteKey
                    AppDialog.Builder(a)
                        .setTitle("线路「" + SourceDisplayName.format(a, res.siteName) + "」已停用")
                        .setMessage("该收藏对应的线路已单独停用。可重新启用并打开，或从其他来源搜索。")
                        .setPositiveButton("启用线路") { _, _ ->
                            try {
                                a.multiSourceStore.setSiteDisabled(sub.id, rawKey, false)
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, "")
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "")
                                openMatchingSite(targetStableKey, e)
                            } catch (err: Exception) {
                                a.notice("启用线路失败：" + a.message(err))
                            }
                        }
                        .setNeutralButton("选择其他来源") { _, _ ->
                            if (!e.title.isNullOrBlank()) {
                                a.openSearch(e.title)
                            }
                        }
                        .setNegativeButton("保留收藏", null)
                        .show()
                    return
                }
                if (res.status == TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS &&
                    res.candidates.isNotEmpty()
                ) {
                    val labels =
                        Array(res.candidates.size) { i ->
                            val c = res.candidates[i]
                            c.subscription.name +
                                " · " +
                                c.siteName +
                                if (c.subscription.enabled) "" else "（已停用）"
                        }
                    AppDialog.Builder(a)
                        .setTitle("选择该收藏的来源")
                        .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
                        .setItems(labels) { _, idx ->
                            val pick = res.candidates[idx]
                            try {
                                if (!pick.subscription.enabled) {
                                    a.multiSourceStore.setSubscriptionEnabled(pick.subscription.id, true)
                                }
                                if (pick.siteDisabled) {
                                    a.multiSourceStore.setSiteDisabled(
                                        pick.subscription.id,
                                        pick.rawSiteKey,
                                        false
                                    )
                                }
                                val built =
                                    a.multiSourceStore.buildEffectiveConfig(
                                        lib,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, "")
                                    ) { cfg, st -> SourceController.available(a, cfg, st) }
                                a.applyMultiSourceEffectiveBuild(built, false, 0, 0, "")
                                openMatchingSite(pick.stableSiteKey, e)
                            } catch (err: Exception) {
                                a.notice("打开来源失败：" + a.message(err))
                            }
                        }
                        .setNegativeButton("保留收藏", null)
                        .show()
                    return
                }
            }
        }
        var found: Cms.Site? = null
        val cfg = a.config
        if (cfg != null) {
            for (s in cfg.sites) {
                if (s != null && s.key == e.site) found = s
            }
        }
        if (found == null || !a.available(found)) {
            if (cfg != null && !e.title.isNullOrBlank()) {
                AppDialog.Builder(a)
                    .setTitle("原片源不在当前订阅中")
                    .setMessage("这条收藏来自其他设备或旧订阅源，是否在当前片库中全网搜索「${e.title}」？")
                    .setPositiveButton("全网搜索") { _, _ -> a.openSearch(e.title) }
                    .setNegativeButton("保留收藏", null)
                    .show()
                return
            }
            a.notice("这个收藏的来源暂不可用，收藏仍保留。请检查配置。")
            return
        }
        a.openListing(found, e.video())
    }

    private fun openMatchingSite(targetStableKey: String?, e: Favorites.Entry) {
        val cfg = a.config ?: return
        for (s in cfg.sites) {
            if (s != null && targetStableKey == s.key && a.available(s)) {
                a.openListing(s, e.video())
                return
            }
        }
    }

    fun manage(e: Favorites.Entry) {
        AppDialog.Builder(a)
            .setTitle(e.title)
            .setItems(arrayOf("打开详情", "取消收藏")) { _, n ->
                if (n == 0) {
                    open(e)
                } else {
                    a.prefs
                        .edit()
                        .putString(
                            Prefs.FAVORITES,
                            Favorites.toggle(
                                a.prefs.getString(Prefs.FAVORITES, "[]"),
                                e.site,
                                e.video()
                            )
                        )
                        .apply()
                    CloudSyncDialog.onFavoriteToggled(a, e.site, e.id, false)
                    a.refresh()
                }
            }
            .setNegativeButton("返回", null)
            .show()
    }
}
