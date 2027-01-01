// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.pm.ActivityInfo
import android.os.Build
import android.view.View

/**
 * Player HUD visibility, lock-screen overlay, and auto-hide scheduling extracted from
 * [PlaybackController] with full null-safety guards on view references.
 */
internal object KinoPlaybackHudController {

    @JvmStatic
    fun setPlayerLocked(a: MainActivity?, locked: Boolean) {
        if (a == null || a.isTvDevice() || a.playerLocked == locked) return
        if (locked) {
            PlaybackController.finishSeek(a, false)
            a.playbackControls?.let { controls ->
                controls.sliderSeeking = false
                controls.touchSeeking = false
                controls.activeDialog?.let { dlg ->
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                    controls.activeDialog = null
                    controls.dialogOpen = false
                }
            }
            showControls(a, false, false)
            a.playerLocked = true
            if (Build.VERSION.SDK_INT >= 18) {
                a.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LOCKED)
            }
            setUnlockButtonVisible(a, true, true)
        } else {
            a.playerLocked = false
            a.setRequestedOrientation(
                if (a.isPortrait()) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            )
            setUnlockButtonVisible(a, false, false)
            showControls(a, true, false)
        }
    }

    @JvmStatic
    fun setUnlockButtonVisible(a: MainActivity?, visible: Boolean, autoHide: Boolean) {
        if (a == null) return
        a.hideLockButton?.let { a.ui.removeCallbacks(it) }
        a.playerChrome?.unlockPill?.let { pill ->
            pill.animate().cancel()
            pill.alpha = 1f
            pill.visibility = if (visible && a.playerLocked) View.VISIBLE else View.GONE
        }
        if (visible && autoHide && a.playerLocked) {
            val task = Runnable {
                if (a.playerLocked) {
                    setUnlockButtonVisible(a, false, false)
                }
            }
            a.hideLockButton = task
            a.ui.postDelayed(task, 3500L)
        }
    }

    @JvmStatic
    fun toggleUnlockButton(a: MainActivity?) {
        if (a == null || !a.playerLocked) return
        val currentlyVisible = a.playerChrome?.unlockPill?.visibility == View.VISIBLE
        setUnlockButtonVisible(a, !currentlyVisible, !currentlyVisible)
    }

    @JvmStatic
    fun revealLockedHint(a: MainActivity?) {
        if (a == null || !a.playerLocked) return
        setUnlockButtonVisible(a, true, true)
    }

    @JvmStatic
    fun showControls(a: MainActivity, visible: Boolean, progressOnly: Boolean) {
        if (!visible) PlaybackController.finishSeek(a, false)
        if (visible && !progressOnly) {
            a.seekGestureSerial++
            a.playerChrome?.hideLightSeekCapsuleNow()
        }
        if (visible) a.playerChrome?.cancelEpisodeHoldSwitch()
        if (a.miniMode && visible) return
        if (a.playerLocked && visible) {
            setUnlockButtonVisible(a, true, true)
            return
        }
        val changed = a.controlsVisible != visible
        a.controlsVisible = visible
        val clock = a.playClock
        val player = a.player
        if (visible && clock != null && player != null && a.prepared) {
            try {
                val rawPos = player.getCurrentPosition()
                val displayPos = a.playbackControls?.displayPosition(rawPos) ?: rawPos
                var dur = player.getDuration()
                val bookmark = a.playingBookmark
                if (dur <= 0 && bookmark != null && bookmark.duration > 0) {
                    dur = bookmark.duration
                }
                val clockText =
                    PlaybackController.formatTime(displayPos) +
                        " / " +
                        if (dur > 0) PlaybackController.formatTime(dur)
                        else if (a.isLive()) "直播" else "--:--"
                if (!clockText.contentEquals(clock.text)) {
                    clock.text = clockText
                }
            } catch (_: Exception) {
            }
        }
        val chromeForBatch = a.playerChrome
        if (chromeForBatch != null) {
            chromeForBatch.runBatchedComposeSync {
                chromeForBatch.setProgressOnlyMode(visible && progressOnly)
                a.playbackControls?.visible(visible)
                chromeForBatch.update()
            }
        } else {
            a.playbackControls?.visible(visible)
        }
        // Single-track pure Compose PlayerChrome renders the control bar; keep legacy overlay hidden.
        a.playerOverlay?.let { overlay ->
            overlay.animate().cancel()
            overlay.alpha = 0f
            overlay.visibility = View.GONE
        }
        if (visible) {
            val chrome = a.playerChrome
            chrome?.composeHudBridge?.clearExitBackPrompt()
            if (chrome != null && chrome.terminalError) {
                chrome.focusPrimaryErrorAction()
            } else if (changed && !progressOnly) {
                chrome?.composeHudBridge?.requestFocusTarget("primary_action")
            }
            chrome?.syncComposeChromeState()
            scheduleHide(a)
        } else {
            a.hideControls?.let { a.ui.removeCallbacks(it) }
            a.playerChrome?.syncComposeChromeState()
            a.root?.requestFocus()
        }
    }

    @JvmStatic
    @JvmOverloads
    fun scheduleHide(a: MainActivity, delayMs: Long = 5000L) {
        a.hideControls?.let { a.ui.removeCallbacks(it) }
        val task = Runnable {
            if (a.prepared &&
                a.playing &&
                a.playbackOutputState?.reportedStalled != true &&
                a.playerChrome?.terminalError != true &&
                a.playbackControls?.dialogOpen != true
            ) {
                showControls(a, false, false)
            }
        }
        a.hideControls = task
        a.ui.postDelayed(task, delayMs.coerceAtLeast(200L))
    }
}
