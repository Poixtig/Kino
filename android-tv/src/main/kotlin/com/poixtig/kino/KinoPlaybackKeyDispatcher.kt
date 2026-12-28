// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.KeyEvent
import com.poixtig.kino.hud.EpisodeHoldSwitchOverlay

/**
 * TV remote / media key dispatcher for active playback extracted from [PlaybackController].
 *
 * <p>Fixes null-focus matching hazard where `focus == null` could match `a.root == null` or
 * `playbackControls.timeline == null` during focus transitions.
 */
internal object KinoPlaybackKeyDispatcher {

    /**
     * Policy for HUD visibility on TV pause/resume toggle: clicking pause on TV keeps the frame
     * clean without popping up top/bottom toolbars or timeline HUD.
     */
    @JvmStatic
    fun shouldShowHudOnPauseToggle(
        tvDevice: Boolean,
        controlsAlreadyVisible: Boolean,
        nowPlaying: Boolean,
    ): Boolean = !tvDevice

    @JvmStatic
    fun dispatchPlaybackKey(a: MainActivity?, event: KeyEvent?): Boolean {
        if (a == null || event == null) return false
        val controls = a.playbackControls
        val current = a.current
        if (current == null ||
            !current.player ||
            a.miniMode ||
            (controls != null && controls.dialogOpen)
        ) {
            return false
        }
        if (controls != null && controls.isFirstPlayGuideShowing()) {
            return controls.handleFirstPlayGuideKey(event)
        }
        val key = event.keyCode
        val chrome = a.playerChrome
        val holdOverlay = chrome?.episodeHoldOverlay
        if (holdOverlay != null) {
            if (holdOverlay.isTracking() && !holdOverlay.isTrackingKey(key)) {
                holdOverlay.cancel()
            }
            if (EpisodeHoldSwitchOverlay.isEpisodeHoldKey(key)) {
                val action = event.action
                val eligibleHold =
                    !a.isLive() &&
                        !a.isCast() &&
                        a.prepared &&
                        a.markerHost == null &&
                        !a.seekGesture.active &&
                        (!a.controlsVisible || (chrome != null && chrome.progressOnlyMode)) &&
                        (controls == null || !controls.isSkipCountdownActive())
                if (action == KeyEvent.ACTION_DOWN) {
                    if (event.repeatCount == 0 && eligibleHold) {
                        val dir = EpisodeHoldSwitchOverlay.Controller.directionForKeyCode(key)
                        val hasTarget = controls != null && controls.hasAdjacentEpisode(dir)
                        val targetName = controls?.peekAdjacentEpisodeName(dir) ?: ""
                        if (holdOverlay.beginHold(key, event.downTime, hasTarget, targetName)) {
                            return true
                        }
                    } else if (holdOverlay.isTrackingKey(key)) {
                        holdOverlay.onKeyRepeat(key)
                        return true
                    }
                } else if (action == KeyEvent.ACTION_UP && holdOverlay.isTrackingKey(key)) {
                    val upResult = holdOverlay.handleKeyUp(key, event.isCanceled)
                    if (upResult == EpisodeHoldSwitchOverlay.Controller.UP_SHORT_PRESS) {
                        PlaybackController.showControls(a, true, false)
                        controls?.focusPrimaryAction()
                    }
                    return true
                }
            }
        }
        if (!a.seekGesture.active && chrome != null && chrome.composeHudBridge.isInteractiveHudActive()) {
            if (chrome.composeHudBridge.dispatchTvKey(event)) {
                return true
            }
        }
        val focus = a.currentFocus
        if (chrome != null && chrome.isErrorCardFocused(focus)) {
            return false
        }
        val focusOnPlayerSurfaceOrTimeline =
            focus != null && (focus === a.root || focus === controls?.timeline)
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        if (key == KeyEvent.KEYCODE_BACK) {
            if (down) {
                if (a.seekGesture.active) {
                    PlaybackController.finishSeek(a, false)
                    a.suppressBackUpAfterSeekCancel = true
                    return true
                }
                if (a.suppressBackUpAfterSeekCancel) {
                    if (event.repeatCount > 0) {
                        return true
                    }
                    a.suppressBackUpAfterSeekCancel = false
                }
            } else if (up && a.suppressBackUpAfterSeekCancel) {
                a.suppressBackUpAfterSeekCancel = false
                return true
            }
        }
        val dedicatedSeek = PlaybackController.isDedicatedSeekKey(key)
        val horizontal =
            key == KeyEvent.KEYCODE_DPAD_LEFT ||
                key == KeyEvent.KEYCODE_DPAD_RIGHT ||
                dedicatedSeek
        if (a.seekGesture.active && !horizontal && down) {
            PlaybackController.finishSeek(a, key != KeyEvent.KEYCODE_BACK)
        }
        val confirm = key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
        if (confirm && (!a.controlsVisible || focusOnPlayerSurfaceOrTimeline)) {
            if (down && event.repeatCount == 0) {
                if (controls != null && controls.tryUndoAutoIntroSkipOnOk()) {
                    return true
                }
                if (!a.prepared && chrome != null && chrome.terminalError && controls != null) {
                    controls.reload(false)
                    return true
                }
                val wasVisible = a.controlsVisible
                PlaybackController.togglePlayback(a)
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    PlaybackController.showControls(a, true)
                } else {
                    if (wasVisible && !a.playing) {
                        PlaybackController.showControls(a, false)
                    } else {
                        chrome?.update()
                    }
                }
            }
            return true
        }
        if (key == KeyEvent.KEYCODE_MENU && !a.isLive() && controls != null) {
            if (down && event.repeatCount == 0) {
                controls.openEpisodesMenu()
            }
            return true
        }
        if ((!a.controlsVisible || (chrome != null && chrome.progressOnlyMode)) &&
            key == KeyEvent.KEYCODE_DPAD_UP
        ) {
            if (down && event.repeatCount == 0) {
                if (!a.isLive() && controls != null) {
                    controls.openEpisodesMenu()
                } else {
                    PlaybackController.showControls(a, true, false)
                    controls?.focusPrimaryAction()
                }
            }
            return true
        }
        if ((!a.controlsVisible || (chrome != null && chrome.progressOnlyMode)) &&
            (key == KeyEvent.KEYCODE_DPAD_DOWN || key == KeyEvent.KEYCODE_MENU)
        ) {
            if (down) {
                PlaybackController.showControls(a, true, false)
                controls?.focusPrimaryAction()
            }
            return true
        }
        if (a.controlsVisible && key == KeyEvent.KEYCODE_MENU) {
            if (down && event.repeatCount == 0) {
                if (focus != null && controls != null && focus === controls.timeline) {
                    controls.focusPrimaryAction()
                } else {
                    PlaybackController.showControls(a, false)
                }
            }
            return true
        }
        if (horizontal &&
            !a.isLive() &&
            (a.seekGesture.active ||
                dedicatedSeek ||
                !a.controlsVisible ||
                focusOnPlayerSurfaceOrTimeline ||
                (chrome != null && chrome.composeHudBridge.isTimelineFocused()))
        ) {
            val direction =
                if (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_MEDIA_REWIND) -1
                else 1
            if (down) {
                if ((!a.seekGesture.active && event.repeatCount == 0) ||
                    (a.seekGesture.active &&
                        a.seekGesture.direction != direction &&
                        event.repeatCount == 0)
                ) {
                    a.activeSeekKeyCode = key
                    PlaybackController.beginSeek(a, direction)
                }
            } else if (up &&
                a.seekGesture.active &&
                a.seekGesture.direction == direction &&
                (a.activeSeekKeyCode == 0 || a.activeSeekKeyCode == key)
            ) {
                PlaybackController.finishSeekFromRemoteKey(a, event)
            }
            return true
        }
        if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
            key == KeyEvent.KEYCODE_MEDIA_PLAY ||
            key == KeyEvent.KEYCODE_MEDIA_PAUSE
        ) {
            if (down && event.repeatCount == 0) {
                val wasVisible = a.controlsVisible
                if (key == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                    (key == KeyEvent.KEYCODE_MEDIA_PLAY && !a.playing) ||
                    (key == KeyEvent.KEYCODE_MEDIA_PAUSE && a.playing)
                ) {
                    PlaybackController.togglePlayback(a)
                }
                if (shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                    PlaybackController.showControls(a, true)
                } else {
                    if (wasVisible && !a.playing) {
                        PlaybackController.showControls(a, false)
                    } else {
                        chrome?.update()
                    }
                }
            }
            return true
        }
        if (a.controlsVisible && down) PlaybackController.scheduleHide(a)
        return false
    }
}
