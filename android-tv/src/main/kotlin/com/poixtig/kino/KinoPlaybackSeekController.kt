// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.SystemClock
import android.view.KeyEvent

/**
 * Playback toggle and D-pad seek initiation/preview controller extracted from [PlaybackController],
 * fixing null-safety hazards on `playStatus`, `playClock`, and `playbackControls.timeline`.
 */
internal object KinoPlaybackSeekController {

    @JvmStatic
    fun togglePlayback(a: MainActivity) {
        val player = a.player
        if (player == null || !a.prepared) return
        val controls = a.playbackControls
        val site = controls?.site
        val siteApi = site?.api
        if (a.embyReporter == null &&
            site != null &&
            siteApi != null &&
            siteApi.startsWith(com.poixtig.kino.emby.EmbyLibrary.PREFIX)
        ) {
            a.resumeAt = -1
            PlaybackController.resolvePlayer(
                a,
                site,
                controls.video!!,
                a.activeLine,
                a.activeEpisode!!
            )
            return
        }
        try {
            if (player.isPlaying()) {
                PlaybackController.observePendingHistoryMigration(a)
                player.pause()
                a.playing = false
                a.playbackOutputState?.onPlayStateChanged(false, false, SystemClock.elapsedRealtime())
                PlaybackController.savePlaybackHistory(a, true)
                a.playStatus?.text =
                    if (a.isTvDevice()) "已暂停 · 按确认继续" else "已暂停 · 双击继续"
            } else {
                val dur = player.getDuration()
                if (dur > 0 && player.getCurrentPosition() >= dur - 300) {
                    if (controls != null) {
                        controls.recordUserSeek(0)
                    } else {
                        PlaybackController.notifyPendingHistoryMigrationSeek(a, 0)
                    }
                    player.seekTo(0)
                }
                player.start()
                a.playing = true
                PlaybackController.observePendingHistoryMigration(a)
                a.playbackOutputState?.onPlayStateChanged(true, true, SystemClock.elapsedRealtime())
                a.playStatus?.text =
                    if (a.isTvDevice()) "正在播放 · 确认暂停 · 上下键显示工具条"
                    else "正在播放 · 双击暂停 · 左右滑快进 · 上下滑调亮度音量"
            }
            com.poixtig.kino.core.KinoPlaybackStateStore.onPlaybackStatus(
                isPlaying = a.playing,
                isBuffering = false,
            )
            a.playerChrome?.update()
            a.embyReporter?.update(player.getCurrentPosition().toLong(), !a.playing)
        } catch (error: Exception) {
            AppLog.w("PlaybackController", "togglePlayback failed", error)
        }
    }

    @JvmStatic
    fun shouldUseLightSeekCapsule(
        tvDevice: Boolean,
        modernTv: Boolean,
        controlsVisible: Boolean,
        progressOnlyMode: Boolean,
    ): Boolean = tvDevice && modernTv && (!controlsVisible || progressOnlyMode)

    @JvmStatic
    fun isDedicatedSeekKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD ||
            keyCode == KeyEvent.KEYCODE_MEDIA_REWIND

    @JvmStatic
    fun beginSeek(a: MainActivity, direction: Int) {
        val player = a.player
        if (player == null || !a.prepared || player.getDuration() <= 0 || a.isLive()) return
        val startingNew = !a.seekGesture.active
        val position = if (a.seekGesture.active) a.seekGesture.target else player.getCurrentPosition()
        if (startingNew) {
            a.seekStatus = a.playStatus?.text?.toString().orEmpty()
            val chrome = a.playerChrome
            a.seekLightCapsuleMode =
                shouldUseLightSeekCapsule(
                    a.isTvDevice(),
                    chrome != null && chrome.modernTv,
                    a.controlsVisible,
                    chrome != null && chrome.progressOnlyMode
                )
        }
        a.seekGestureSerial++
        a.playerChrome?.cancelLightSeekCapsuleHide()
        a.seekGesture.begin(direction, position, player.getDuration(), SystemClock.uptimeMillis())
        if (!a.seekLightCapsuleMode) {
            PlaybackController.showControls(a, true, a.isTvDevice() && !a.controlsVisible)
            a.playbackControls?.timeline?.requestFocus()
        }
        previewSeek(a)
        a.ui.removeCallbacks(a.seekPulse)
        a.ui.postDelayed(a.seekPulse, 100L)
    }

    @JvmStatic
    fun previewSeek(a: MainActivity) {
        if (!a.seekGesture.active) return
        val controls = a.playbackControls
        controls?.updateRemoteSeekPreview(a.seekGesture)
        if (a.seekLightCapsuleMode) {
            a.playerChrome?.showLightSeekCapsule(
                a.seekGesture.direction,
                a.seekGesture.target,
                a.seekGestureSerial,
                a.generation
            )
            return
        }
        if (controls == null) return
        controls.timeline?.progress = a.seekGesture.target
        a.playClock?.text =
            PlaybackController.formatTime(a.seekGesture.target) +
                " / " +
                PlaybackController.formatTime(a.seekGesture.duration)
        val now = SystemClock.uptimeMillis()
        val seekSpeed = a.seekGesture.speed(now)
        val accel = a.seekGesture.accelerated(now)
        val msg =
            (if (a.seekGesture.direction > 0) "快进" else "快退") +
                (if (seekSpeed > 0) {
                    (if (accel) " · 加速 " else " · ") + seekSpeed + " 秒/秒"
                } else {
                    " · 15 秒"
                }) +
                " · 松开跳转"
        a.playStatus?.text = msg
        a.playerChrome?.seekHint?.text = msg
        a.playerChrome?.syncComposeProgressFast(a.seekGesture.target, a.seekGesture.duration)
    }
}
