// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.View
import com.poixtig.kino.compose.KinoComposeAppRoot
import com.poixtig.kino.compose.KinoComposeFavoritesScreen
import com.poixtig.kino.data.KinoFavoritesRepository
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * TV Favorites screen host that mounts the Compose favorites grid and handles
 * multi-source site resolution (re-enabling disabled subscriptions/sites or
 * disambiguating duplicate site keys before opening detail pages).
 */
internal class FavoritesScreen(@JvmField val a: MainActivity) {
    class CardLayout(
        @JvmField val columns: Int,
        @JvmField val posterWidthPx: Int,
        @JvmField val posterHeightPx: Int,
        @JvmField val cardPadHPx: Int,
        @JvmField val cellMarginHPx: Int,
    )

    companion object {
        @JvmStatic
        fun computeCardLayout(
            windowWidthPx: Int,
            density: Float,
            bodyHorizontalPadPx: Int,
            requestedColumns: Int,
        ): CardLayout {
            val safeDensity = max(0.5f, density)
            val availablePx = max(1, windowWidthPx - max(0, bodyHorizontalPadPx))
            var columns = requestedColumns.coerceIn(4, 6)
            val minCellWidthPx = (122f * safeDensity).roundToInt()
            while (columns > 4 && (availablePx / columns) < minCellWidthPx) {
                columns--
            }
            val cellMargin = max(1, (5f * safeDensity).roundToInt())
            val cardPad = max(1, (5f * safeDensity).roundToInt())
            val posterW = max(1, (availablePx / columns) - cellMargin * 2 - cardPad * 2)
            val posterH = (posterW * 1.5f).roundToInt()
            return CardLayout(columns, posterW, posterH, cardPad, cellMargin)
        }
    }

    fun show() {
        a.renderPage("", "")
        val items = KinoFavoritesRepository.getAll(a)
        KinoComposeAppRoot.mountFullScreen(
            activity = a,
            tag = "favorites-compose",
        ) {
            KinoComposeFavoritesScreen(
                activity = a,
                entries = items,
                privateMode = a.privateMode,
                onOpenEntry = { entry -> open(entry) },
                onCloudSync = { CloudSyncDialog.show(a) { a.refresh() } },
                onBack = { a.onBackPressed() },
            )
        }
        a.root?.findViewWithTag<View>("favorites-compose")?.let { view ->
            a.tvInitialFocus = view
        }
    }

    fun open(e: Favorites.Entry) {
        if (handleMultiSourceOpen(e)) return

        val config = a.config
        val matchedSite = config?.sites?.lastOrNull { it != null && it.key == e.site }
        if (matchedSite == null || !a.available(matchedSite)) {
            if (config != null && !e.title.isNullOrBlank()) {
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
        a.openListing(matchedSite, e.video())
    }

    fun manage(e: Favorites.Entry) {
        AppDialog.Builder(a)
            .setTitle(e.title)
            .setItems(arrayOf("打开详情", "取消收藏")) { _, which ->
                if (which == 0) {
                    open(e)
                } else {
                    KinoFavoritesRepository.remove(a, e.site, e.id)
                    CloudSyncDialog.onFavoriteToggled(a, e.site, e.id, false)
                    a.refresh()
                }
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun handleMultiSourceOpen(entry: Favorites.Entry): Boolean {
        val store = a.multiSourceStore ?: return false
        val configStore = a.configStore ?: return false
        if (a.privateMode) return false

        val state = store.readState()
        if (!state.initialized) return false

        val library = ConfigLibrary(configStore.directory)
        val resolution = store.resolveStoredSiteKey(entry.site, a.config, library)

        when (resolution.status) {
            TvMultiSourceStore.SiteResolution.STATUS_ENABLED -> {
                val activeSite = resolution.activeSite ?: return false
                if (!a.available(activeSite)) return false
                a.openListing(activeSite, entry.video())
                return true
            }
            TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SUBSCRIPTION -> {
                val sub = resolution.subscription ?: return false
                promptReenableSubscription(store, library, sub, resolution.stableSiteKey, entry)
                return true
            }
            TvMultiSourceStore.SiteResolution.STATUS_DISABLED_SITE -> {
                val sub = resolution.subscription ?: return false
                promptReenableSite(store, library, sub, resolution, entry)
                return true
            }
            TvMultiSourceStore.SiteResolution.STATUS_AMBIGUOUS -> {
                if (resolution.candidates.isEmpty()) return false
                promptDisambiguateCandidates(store, library, resolution.candidates, entry)
                return true
            }
            else -> return false
        }
    }

    private fun promptReenableSubscription(
        store: TvMultiSourceStore,
        library: ConfigLibrary,
        sub: TvMultiSourceStore.SubscriptionRecord,
        targetStableKey: String?,
        entry: Favorites.Entry,
    ) {
        val displayName = SourceDisplayName.format(a, sub.name)
        AppDialog.Builder(a)
            .setTitle("「$displayName」当前已停用")
            .setMessage("这条收藏来自已停用的订阅源「$displayName」。可重新启用来源并打开，或选择其他来源搜索。")
            .setPositiveButton("启用来源") { _, _ ->
                try {
                    store.setSubscriptionEnabled(sub.id, true)
                    rebuildAndOpen(store, library, targetStableKey, entry, "已重新启用「$displayName」")
                } catch (err: Exception) {
                    a.notice("启用来源失败：${a.message(err)}")
                }
            }
            .setNeutralButton("选择其他来源") { _, _ ->
                if (!entry.title.isNullOrBlank()) a.openSearch(entry.title)
            }
            .setNegativeButton("保留收藏", null)
            .show()
    }

    private fun promptReenableSite(
        store: TvMultiSourceStore,
        library: ConfigLibrary,
        sub: TvMultiSourceStore.SubscriptionRecord,
        resolution: TvMultiSourceStore.SiteResolution,
        entry: Favorites.Entry,
    ) {
        val siteLabel = SourceDisplayName.format(a, resolution.siteName)
        AppDialog.Builder(a)
            .setTitle("线路「$siteLabel」已停用")
            .setMessage("该收藏对应的线路已单独停用。可重新启用并打开，或从其他来源搜索。")
            .setPositiveButton("启用线路") { _, _ ->
                try {
                    store.setSiteDisabled(sub.id, resolution.rawSiteKey, false)
                    rebuildAndOpen(store, library, resolution.stableSiteKey, entry, "")
                } catch (err: Exception) {
                    a.notice("启用线路失败：${a.message(err)}")
                }
            }
            .setNeutralButton("选择其他来源") { _, _ ->
                if (!entry.title.isNullOrBlank()) a.openSearch(entry.title)
            }
            .setNegativeButton("保留收藏", null)
            .show()
    }

    private fun promptDisambiguateCandidates(
        store: TvMultiSourceStore,
        library: ConfigLibrary,
        candidates: List<TvMultiSourceStore.SiteResolution.Candidate>,
        entry: Favorites.Entry,
    ) {
        val labels = Array(candidates.size) { idx ->
            val candidate = candidates[idx]
            val suffix = if (candidate.subscription.enabled) "" else "（已停用）"
            "${candidate.subscription.name} · ${candidate.siteName}$suffix"
        }
        AppDialog.Builder(a)
            .setTitle("选择该收藏的来源")
            .setMessage("多个订阅存在同名片源，为避免串源，请选择具体来源打开：")
            .setItems(labels) { _, idx ->
                val chosen = candidates[idx]
                try {
                    if (!chosen.subscription.enabled) {
                        store.setSubscriptionEnabled(chosen.subscription.id, true)
                    }
                    if (chosen.siteDisabled) {
                        store.setSiteDisabled(chosen.subscription.id, chosen.rawSiteKey, false)
                    }
                    rebuildAndOpen(store, library, chosen.stableSiteKey, entry, "")
                } catch (err: Exception) {
                    a.notice("打开来源失败：${a.message(err)}")
                }
            }
            .setNegativeButton("保留收藏", null)
            .show()
    }

    private fun rebuildAndOpen(
        store: TvMultiSourceStore,
        library: ConfigLibrary,
        targetStableKey: String?,
        entry: Favorites.Entry,
        toastMessage: String,
    ) {
        val built = store.buildEffectiveConfig(
            library,
            a.prefs.getString(Prefs.PREFERRED_SITE, ""),
        ) { cfg, site -> SourceController.available(a, cfg, site) }
        a.applyMultiSourceEffectiveBuild(built, false, 0, 0, toastMessage)
        openMatchingSite(targetStableKey, entry)
    }

    private fun openMatchingSite(targetStableKey: String?, entry: Favorites.Entry) {
        val sites = a.config?.sites ?: return
        for (site in sites) {
            if (site != null && site.key == targetStableKey && a.available(site)) {
                a.openListing(site, entry.video())
                return
            }
        }
    }
}
