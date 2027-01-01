// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.app.Dialog
import android.widget.FrameLayout
import com.poixtig.kino.AccountPanel
import com.poixtig.kino.Cms
import com.poixtig.kino.LiveCatalog
import com.poixtig.kino.LiveSession
import com.poixtig.kino.SourcePicker
import com.poixtig.kino.TvSearchContext

/**
 * Playback & live-TV host contract decoupling playback/live Compose overlays
 * from concrete [com.poixtig.kino.MainActivity].
 */
interface KinoPlaybackHost : KinoAppHost {
    fun getVideoSkipSeconds(site: Cms.Site?, video: Cms.Video?, intro: Boolean): Int

    fun setVideoSkipSeconds(site: Cms.Site?, video: Cms.Video?, intro: Boolean, seconds: Int)

    fun attachPlaybackSubmenuDialog(dlg: Dialog): Boolean

    fun detachPlaybackSubmenuDialog(dlg: Dialog)

    fun isPlaybackActiveForVideo(video: Cms.Video?): Boolean

    fun isAnyPlaybackActive(): Boolean

    fun switchPlaybackEpisode(site: Cms.Site, video: Cms.Video, line: Cms.Line, episode: Cms.Episode)

    fun startPlaybackEpisode(site: Cms.Site, video: Cms.Video, line: Cms.Line, episode: Cms.Episode)

    val activeLiveSession: LiveSession?

    fun beginLiveDrawerOverlay()

    fun endLiveDrawerOverlay()

    fun refreshLiveSession(session: LiveSession)

    fun loadLiveFavorites(): Set<String>

    fun toggleLiveFavorite(channel: LiveCatalog.Channel): Boolean

    fun ensureLiveEpgGuideAsync(session: LiveSession, onUpdated: () -> Unit)

    fun playLiveChannel(source: LiveCatalog.Source, channel: LiveCatalog.Channel, stream: LiveCatalog.Stream?)

    fun chooseLiveStream()

    fun showLiveOrderQrDialog(groupName: String, channels: List<LiveCatalog.Channel>, onUpdated: () -> Unit)
}

/**
 * Library, history, cross-source search, and cloud/account host contract decoupling
 * Compose library & account modals from concrete [com.poixtig.kino.MainActivity].
 */
interface KinoLibraryHost : KinoAppHost {
    val currentConfig: Cms.Config?

    fun presentRootView(nextRoot: FrameLayout?, preserveRetainedHome: Boolean)

    fun openVideoListing(site: Cms.Site, video: Cms.Video)

    fun showCloudSyncDialog(onSynced: () -> Unit)

    fun removeWatchHistoryEntry(key: String, onRemoved: () -> Unit)

    fun notifyHistoryDeleted(key: String)

    fun collectUserSearchableSites(): List<Cms.Site>

    fun fetchAllSourceSearchPage(
        searchContext: TvSearchContext,
        site: Cms.Site,
        keyword: String,
        page: Int,
    ): Cms.Listing

    fun armLanAccountBridge()

    fun showDriveAccountMenu(spec: AccountPanel.DriveSpec, onRefreshed: () -> Unit)

    fun showNetdiskRemoteConfig(onRefreshed: () -> Unit)

    fun isDriveAccountLoggedIn(specKey: String): Boolean

    fun registerActiveAccountDialog(dlg: Dialog)

    fun clearActiveAccountDialog(dlg: Dialog)
}

/**
 * Source-picker & depot management host contract decoupling [com.poixtig.kino.compose.KinoComposeSourcePickerModal]
 * from concrete [com.poixtig.kino.MainActivity].
 */
interface KinoSourceHost : KinoAppHost {
    val currentConfig: Cms.Config?

    fun obtainSourcePickerSnapshot(): SourcePicker.PickerSnapshot

    fun reorderSourceSites(ordered: List<String>): Boolean

    fun removeSourceSites(sites: List<String>): Int

    fun setSourceSitesGroup(sites: List<String>, group: String): Int

    fun togglePrimarySourceSite(site: Cms.Site): Boolean

    fun addPrimarySourceSites(siteKeys: List<String>): Int

    fun clearPrimarySourceSites(): Int

    fun handleSourceSiteSelected(
        dlg: Dialog,
        origin: SourcePicker.Origin?,
        row: SourcePicker.SiteRow,
        activeGroup: String,
    )

    fun showSourceReorderDialog()

    fun showSourceCleanDialog(onDone: () -> Unit)

    fun showSourceVerifyDialog(onDone: () -> Unit)

    fun openImportSourceModal()

    fun showSourceWarehousesDialog()

    fun showLegacySavedConfigsDialog()


    fun listRemovedSources(): List<Pair<String, String>>

    fun restoreRemovedSource(siteIdOrNullForAll: String?): Int

    fun registerActiveSourceDialog(dlg: Dialog)

    fun clearActiveSourceDialog(dlg: Dialog)
}
