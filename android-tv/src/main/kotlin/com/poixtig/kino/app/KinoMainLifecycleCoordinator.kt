// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.app

import android.content.ComponentCallbacks2
import android.os.SystemClock
import com.poixtig.kino.*

/**
 * Extracted Activity lifecycle coordinator for [MainActivity] (Phase 4 modularization).
 * Owns foreground/background transitions, companion/LAN server teardown, privacy-space
 * ephemeral state cleanup, playback suspension, and exit cloud-sync triggers.
 */
internal object KinoMainLifecycleCoordinator {
    private var lastSyncedActivityHash: Int = 0
    private var lastPauseHistorySaveUptimeMs: Long = 0L

    @JvmStatic
    fun onStart(a: MainActivity) {
        MainActivity.activeActivity = a
        a.foreground = true
        a.playbackOutputState?.onForegroundChanged(true, SystemClock.elapsedRealtime())
        CspEngine.syncAllPluginActivities(a)
        lastSyncedActivityHash = System.identityHashCode(a)
        if (!a.layoutReady) {
            a.scheduleDeferredTvBackgroundServices()
        }
        UpdateManager.get(a).listen {
            a.updateScreen?.refresh()
            if (a.foreground &&
                a.current != null &&
                a.current!!.home &&
                a.appDialog == null &&
                UpdateManager.get(a).consumeNotice()
            ) {
                a.toast("发现新版，可在设置 → 软件更新查看")
            }
        }
        a.ui.removeCallbacks(a.automaticUpdate)
        a.ui.postDelayed(a.automaticUpdate, 4000)
    }

    @JvmStatic
    fun onResume(a: MainActivity) {
        MainActivity.activeActivity = a
        a.foreground = true
        a.startupResumed = true
        a.openStartupHomeIfResumed()
        PlaybackController.restoreStoppedPlayback(a)
        a.playbackOutputState?.onForegroundChanged(true, SystemClock.elapsedRealtime())
        val actHash = System.identityHashCode(a)
        if (lastSyncedActivityHash != actHash) {
            CspEngine.syncAllPluginActivities(a)
            lastSyncedActivityHash = actHash
        }
        if (a.layoutReady && !a.privateMode) {
            SourceController.runDailyAutoUpdateIfNeeded(a, false)
        }
    }

    @JvmStatic
    fun onPause(a: MainActivity) {
        a.codecWarmupAllowed = false
        a.playbackControls?.cancelCommittedSeekPreview()
        a.startupResumed = false
        MainActivity.clearStartupBootGuard(a.cacheDir)
        a.cancelActiveTransition()
        a.markerHost?.abort()
        a.playerChrome?.cancelEpisodeHoldSwitch()
        a.savePlaybackHistory(true)
        lastPauseHistorySaveUptimeMs = SystemClock.uptimeMillis()
    }

    @JvmStatic
    fun onStopBeforeSuper(a: MainActivity) {
        MainActivity.clearStartupBootGuard(a.cacheDir)
        a.cancelActiveTransition()
        PrivacySpace.cancelPrompt(a)
        a.playerChrome?.cancelEpisodeHoldSwitch()
        a.finishSeek(false)
        if (a.playbackLoading != null) {
            a.pendingHistoryMigration = null
            a.clearPlaybackLoading()
            a.cancelPageRequests()
            a.stopWeb()
        }
        UpdateManager.get(a).listen(null)
        a.ui.removeCallbacks(a.automaticUpdate)
        a.phoneConfig?.let { session ->
            session.close()
            session.dialog?.dismiss()
        }
        CrashReportDialog.closeActiveShareSession()
        if (a.isFinishing || a.privateMode) {
            KinoCompanionServer.stopIfOwner(a)
        }
        TvQrInputHelper.dismissActive()
        a.searchScreen?.let { ss ->
            ss.closeQrServer()
            if (ss.qrDialog != null && ss.qrDialog!!.isShowing) {
                ss.qrDialog!!.dismiss()
            }
        }
        LiveController.cancelLiveStep(a)
        a.clearLiveNumber()
        if (SystemClock.uptimeMillis() - lastPauseHistorySaveUptimeMs >= 1_500L) {
            a.savePlaybackHistory(true)
        }
        if (a.layoutReady && a.isFinishing && !a.privateMode && !a.switchingPrivacy) {
            CloudSyncDialog.pushOnExit(a)
        }
        a.foreground = false
        a.playbackOutputState?.let { st ->
            val nowMs = SystemClock.elapsedRealtime()
            st.onForegroundChanged(false, nowMs)
            st.onPlayStateChanged(false, false, nowMs)
        }
    }

    @JvmStatic
    fun onStopAfterSuper(a: MainActivity) {
        PlaybackController.suspendStoppedPlayback(a)
        val p = a.player
        if (p != null) {
            try {
                p.pause()
                a.playing = false
                a.embyReporter?.update(p.getCurrentPosition().toLong(), true)
                a.playStatus?.text = "已暂停 · 按确认继续"
            } catch (e: Exception) {
                AppLog.w("MainActivity", "pause player onStop failed", e)
            }
        }
    }

    @JvmStatic
    fun onDestroyBeforeSuper(a: MainActivity) {
        KinoCompanionServer.stopIfOwner(a)
        CloudSyncDialog.cancel(a)
        if (a.privateMode && !a.switchingPrivacy) {
            VideoMarkerRepository.clearPrivate()
            if (a.isFinishing) {
                VideoSkipStore.clearPrivateRecords()
                SubtitlePreferenceStore.clearPrivateRecords()
                PrivacySpace.active = false
            }
        }
        if (MainActivity.activeActivity === a) MainActivity.activeActivity = null
        a.cancelActiveTransition()
        a.clearPlaybackLoading()
        TvQrInputHelper.dismissActive()
        SourcePicker.clearCachedShell(a)
        a.detachRetainedHistoryRoot()
        a.phoneConfig?.close()
        TvLanConfigBridge.disarm()
        a.pendingStartupHome = null
        a.searchScreen?.close()
        a.stopWeb()
        a.stopMagnet()
        a.generation++
        a.releasePlayer()
        a.pendingHistoryMigration = null
        if (a.layoutReady && !a.privateMode && !a.switchingPrivacy && (a.isFinishing || MainActivity.activeActivity == null)) {
            CloudSyncDialog.pushOnExit(a)
        }
        a.closeEngines()
        a.cancelArtwork()
        a.cancelPageRequests()
        a.details.shutdownNow()
        a.startupSourceThread?.interrupt()
        a.worker.shutdownNow()
        a.artwork.shutdownNow()
        a.phoneticWork.shutdownNow()
        a.ui.removeCallbacksAndMessages(null)
        a.images.evictAll()
        ImmersivePoster.trimMemory(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        MainActivity.clearStartupBootGuard(a.cacheDir)
    }
}
