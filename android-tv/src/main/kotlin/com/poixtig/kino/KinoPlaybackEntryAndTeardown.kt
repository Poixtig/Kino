// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.danmu.DanmuOwnership

import android.os.SystemClock
import android.view.View
import android.widget.FrameLayout
import com.poixtig.kino.core.KinoEpisodePrefetcher
import com.poixtig.kino.core.KinoMemoryGuardian
import com.poixtig.kino.media.KinoPlaybackSession
import com.poixtig.kino.media.KinoPlaybackStageTracker
import org.json.JSONObject
import kotlin.math.max

/**
 * Playback entry (`openPlayer`, `magnetPlayer`), mini-mode transitions (`minimizePlayback`,
 * `expandPlayback`), seek completion (`finishSeek`), and re-entrant-safe teardown
 * (`leavePlayback`, `releasePlayer`) extracted from [PlaybackController].
 */
internal object KinoPlaybackEntryAndTeardown {

    @JvmStatic
    fun openPlayer(a: MainActivity, s: Cms.Site?, v: Cms.Video?, e: Cms.Episode) {
        KinoMemoryGuardian.onPrepareHeavyPlayback()
        PlaybackController.clearMismatchedHistoryMigration(a, s, v)
        if (e.url != null) {
            e.url = e.url.trim()
            if (e.url.startsWith("//")) {
                e.url = "https:" + e.url
            }
            if (e.url.regionMatches(0, "webview://", 0, 10, ignoreCase = true)) {
                e.url = e.url.substring(10).trim()
                PlaybackController.resolveWebPage(a, s, v, e, "")
                return
            }
            if (a.config != null &&
                (e.url.regionMatches(0, "proxy://", 0, 8, ignoreCase = true) ||
                    e.url.contains("/proxy"))
            ) {
                try {
                    a.ensureProxy(a.config)
                } catch (_: Exception) {
                }
            }
            e.url = LocalProxy.rewrite(e.url)
        }
        if (e.url != null && e.url.startsWith("magnet:?")) {
            magnetPlayer(a, s, v, e)
            return
        }
        if (!Cms.isMedia(e.url)) {
            PlaybackController.clearPendingHistoryMigration(a)
            a.playerChrome?.setLoading(false)
            a.notice("这条剧集需要解析或使用了特殊协议，基础版尚未支持。")
            return
        }
        val activeLine = a.activeLine
        if (s != null &&
            !s.supported() &&
            activeLine != null &&
            activeLine.episodes != null &&
            !PlaybackController.isDeadGoProxyLine(activeLine)
        ) {
            val curEpIdx = activeLine.episodes.indexOf(a.activeEpisode ?: e)
            if (curEpIdx >= 0 && curEpIdx + 1 < activeLine.episodes.size) {
                val nextEp = activeLine.episodes[curEpIdx + 1]
                val nextId = nextEp?.url?.trim().orEmpty()
                val lineFlag = activeLine.name ?: ""
                if (nextId.isNotEmpty() &&
                    !nextId.regionMatches(0, "push://", 0, 7, ignoreCase = true) &&
                    !Cms.isDirectStreamUrl(LocalProxy.rewrite(nextId))
                ) {
                    KinoEpisodePrefetcher.scheduleNextEpisode(
                        s.key,
                        lineFlag,
                        nextId,
                    ) { a.engine(s).player(lineFlag, nextId) }
                }
            }
        }
        KinoPlaybackStageTracker.reset()
        val cur = a.current
        if (a.isTvDevice() && cur != null && !cur.player && !cur.home && cur.retainedSearch == null && a.root != null) {
            cur.retainedDetailRoot = a.root
            cur.retainedDetailFocus = a.currentFocus
        }
        val quiet = a.quietResolveGeneration == a.generation
        a.quietResolveGeneration = -1
        val screen = MainActivity.Screen { PlaybackController.playerPage(a, s, v, e, true, quiet) }
        screen.player = true
        a.open(screen, a.current == null || !a.current!!.player)
    }

    @JvmStatic
    fun magnetPlayer(a: MainActivity, site: Cms.Site?, video: Cms.Video?, episode: Cms.Episode) {
        a.open(
            MainActivity.Screen {
                a.renderPage(video?.title ?: "", "MAGNET PLAYBACK")
                val state = a.text("正在获取磁力文件列表…", 17f, MainActivity.MUTED)
                a.body!!.addView(state)
                val ticket = a.generation
                try {
                    a.magnetStream = MagnetStream.start(
                        a,
                        episode.url,
                        object : MagnetStream.Listener {
                            override fun progress(message: String) {
                                if (ticket == a.generation && !a.isFinishing) {
                                    state.text = message
                                }
                            }

                            override fun files(
                                files: List<MagnetStream.MediaFile>,
                                suggested: Int,
                                selection: MagnetStream.Selection,
                            ) {
                                if (ticket != a.generation || a.isFinishing) return
                                val names = Array(files.size) { i -> files[i].name }
                                AppDialog.Builder(a)
                                    .setTitle("选择要播放的视频")
                                    .setSingleChoiceItems(names, suggested) { dialog, index ->
                                        dialog.dismiss()
                                        selection.select(index)
                                    }
                                    .setNegativeButton("取消") { _, _ -> a.onBackPressed() }
                                    .setOnCancelListener { a.onBackPressed() }
                                    .show()
                            }

                            override fun ready(url: String, mime: String, name: String) {
                                if (ticket != a.generation || a.isFinishing) return
                                val resolved = Cms.Episode()
                                resolved.name = name
                                resolved.url = url
                                if (episode.headers != null) {
                                    resolved.headers.putAll(episode.headers)
                                }
                                try {
                                    val baseMedia =
                                        if (episode.media != null) {
                                            JSONObject(episode.media.toString())
                                        } else {
                                            JSONObject()
                                        }
                                    resolved.media = baseMedia.put("mimeType", mime)
                                } catch (_: Exception) {
                                }
                                if (!a.back.isEmpty()) a.current = a.back.pop()
                                openPlayer(a, site, video, resolved)
                            }

                            override fun error(message: String) {
                                if (ticket == a.generation && !a.isFinishing) {
                                    state.text = message
                                    a.addButton(a.body!!, a.button("重试", "primary", a::refresh))
                                }
                            }
                        },
                    )
                } catch (error: Throwable) {
                    AppLog.w("PlaybackController", "MagnetStream start failed", error)
                    state.text = "磁力播放初始化失败：${error.javaClass.simpleName}"
                }
            },
            true,
        )
    }

    @JvmStatic
    fun leavePlayback(a: MainActivity) {
        a.playerLocked = false
        a.hideLockButton?.let {
            a.ui.removeCallbacks(it)
            a.hideLockButton = null
        }
        if (!a.back.isEmpty()) {
            PlaybackController.releasePlayer(a)
            PlaybackController.clearPendingHistoryMigration(a)
            a.current = a.back.pop()
            a.renderReturn(a.current)
            a.restore(a.current)
        } else {
            PlaybackController.clearPendingHistoryMigration(a)
            a.onBackPressed()
        }
    }

    @JvmStatic
    fun minimizePlayback(a: MainActivity) {
        val controls = a.playbackControls
        if (controls == null || a.miniMode) return
        controls.cancelCommittedSeekPreview()
        if (a.playerLocked) {
            PlaybackController.setPlayerLocked(a, false)
        }
        a.miniMode = true
        a.playerChrome?.startSpecBanner?.setMiniModeSuppressed(true)
        PlaybackController.showControls(a, false)
        a.playerChrome?.syncClockViews()
        controls.subtitle?.visibility = View.GONE
        controls.danmaku?.visibility = View.GONE
        a.miniDetails = MiniDetails(a)
    }

    @JvmStatic
    fun expandPlayback(a: MainActivity) {
        if (!a.miniMode) return
        a.miniMode = false
        a.miniDetails?.let {
            it.remove()
            a.miniDetails = null
        }
        a.playbackLayer?.let { layer ->
            UiCompat.setClipToOutline(layer, false)
            layer.layoutParams = FrameLayout.LayoutParams(-1, -1)
        }
        a.playbackControls?.let { controls ->
            controls.subtitle?.visibility = View.VISIBLE
            controls.danmaku?.visibility = View.VISIBLE
        }
        a.playerChrome?.let { chrome ->
            chrome.startSpecBanner?.setMiniModeSuppressed(false)
            chrome.syncClockViews()
        }
        a.playbackLayer?.post {
            if (a.isFinishing) return@post
            val controls = a.playbackControls ?: return@post
            controls.resize(controls.videoWidth, controls.videoHeight)
            PlaybackController.showControls(a, true)
            controls.timeline?.requestFocus()
        }
    }

    @JvmStatic
    fun finishSeek(a: MainActivity, commit: Boolean, releasedRemoteKey: Boolean) {
        if (!a.seekGesture.active) return
        val settle = releasedRemoteKey && commit && a.isTvDevice() && a.player != null && a.prepared
        if (!settle) a.playbackControls?.cancelSeekPreview()
        val dir = a.seekGesture.direction
        a.seekGesture.advance(SystemClock.uptimeMillis())
        val target = a.seekGesture.target
        a.seekGesture.cancel()
        a.ui.removeCallbacks(a.seekPulse)
        if (commit && a.player != null && a.prepared) {
            val controls = a.playbackControls
            if (controls != null) {
                controls.recordUserSeek(target)
            } else {
                PlaybackController.notifyPendingHistoryMigrationSeek(a, target)
            }
            a.player!!.seekTo(target)
            if (settle && controls != null) {
                controls.settleSeekPreview(target, a.seekGesture.duration)
            }
            a.playingBookmark?.let { it.position = max(0, target) }
            PlaybackController.savePlaybackHistory(a, true)
        }
        val light = a.seekLightCapsuleMode
        val ser = a.seekGestureSerial
        a.seekLightCapsuleMode = false
        a.activeSeekKeyCode = 0
        if (!light) {
            a.playStatus?.text = a.seekStatus
            a.playerChrome?.seekHint?.text = ""
        }
        syncSeekHud(a, commit, target)
        if (light) {
            a.playerChrome?.let { chrome ->
                if (commit) {
                    chrome.showLightSeekCapsule(dir, target, ser, a.generation)
                    chrome.scheduleLightSeekCapsuleHide(ser, a.generation, 1100L)
                } else {
                    chrome.hideLightSeekCapsuleNow()
                }
            }
            return
        }
        if (commit) PlaybackController.scheduleHide(a)
    }

    private fun syncSeekHud(a: MainActivity, commit: Boolean, target: Int) {
        val player = a.player
        val controls = a.playbackControls
        if (player == null || !a.prepared || controls == null) return
        val position = if (commit) target else player.getCurrentPosition()
        val dur = player.getDuration()
        controls.timeline?.progress = position
        a.playClock?.text =
            "${PlaybackController.formatTime(position)} / ${PlaybackController.formatTime(dur)}"
        val displayPos = controls.displayPosition(position)
        com.poixtig.kino.core.KinoPlaybackStateStore.onProgress(
            positionMs = displayPos.toLong(),
            durationMs = dur.toLong(),
            bufferedMs = displayPos.toLong(),
        )
        a.playerChrome?.updatePlaybackHud(displayPos, dur, a.isLive())
    }

    @JvmStatic
    fun updatePlaybackScreenOn(a: MainActivity, wantsPlayback: Boolean) {
        val layer = a.playbackLayer ?: return
        val allowScreensaverOnPause = com.poixtig.kino.core.KinoSettingsRepository.current(a).tvPauseScreensaver
        layer.keepScreenOn = wantsPlayback || !allowScreensaverOnPause
    }

    @JvmStatic
    fun releasePlayer(a: MainActivity, preserveDanmuScope: Boolean) {
        com.poixtig.kino.core.KinoPlaybackStateStore.reset()
        KinoPlaybackSession.endSession(a.playbackSessionId)
        a.playbackSessionId++
        a.playbackOutputState = null
        if (!preserveDanmuScope) {
            DanmuOwnership.GLOBAL.clearActiveScope()
            a.activeDanmuContext = null
        }
        a.markerHost?.abort()
        a.seekGestureSerial++
        a.suppressBackUpAfterSeekCancel = false
        a.activeSeekKeyCode = 0
        a.playerChrome?.close()
        PlaybackController.finishSeek(a, false)
        a.hideLockButton?.let {
            a.ui.removeCallbacks(it)
            a.hideLockButton = null
        }
        a.playerLocked = false
        LiveController.cancelLiveStep(a)
        a.clearLiveNumber()
        PlaybackController.savePlaybackHistory(a, true)
        a.deferPlayingBookmarkUntilMigrationCommit = false
        PlaybackController.stopEmbySession(a)
        a.miniMode = false
        a.miniDetails?.let {
            it.remove()
            a.miniDetails = null
        }
        a.playbackControls?.close()
        a.playbackControls = null
        a.playingBookmark = null
        a.prepared = false
        a.playing = false
        val toRelease = a.player
        a.player = null
        if (toRelease != null) {
            CrashReportStore.notePlayerState(a, CrashReportStore.ExitPhase.PLAYER_RELEASE)
            try {
                toRelease.release()
            } catch (error: Exception) {
                AppLog.w("PlaybackController", "player.release failed", error)
            }
        }
        VideoOutput.setWindowHdrMode(a, false)
        KinoAutoFrameRateController.restoreDisplayMode(a)
        a.playbackLayer?.keepScreenOn = false
    }
}
