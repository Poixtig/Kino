// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.util.LruCache
import android.os.Handler
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import android.view.KeyEvent
import android.app.Dialog
import android.widget.Button

/**
 * Decoupled Android TV host contract replacing direct [com.poixtig.kino.MainActivity] references
 * across Compose modals, feature controllers, and focus/navigation coordinators.
 *
 * [com.poixtig.kino.MainActivity] implements this interface directly so existing call sites remain
 * 100% source-compatible during incremental modularization.
 */
interface KinoAppHost {
    fun asActivity(): Activity

    val appContext: Context
        get() = asActivity().applicationContext

    val uiHandler: Handler

    val workerExecutor: ExecutorService

    val artworkExecutor: ExecutorService

    val artworkRequestList: MutableList<Future<*>>

    val bitmapCache: LruCache<String, Bitmap>

    val hostPrefs: SharedPreferences

    val isPrivateMode: Boolean

    val isReducedMotion: Boolean

    val hostGeneration: Int

    val hostEngineEpoch: Int

    val hostRootView: FrameLayout?

    val hostScrollView: ScrollView?

    val hostBodyView: LinearLayout?

    val isInHiddenFullscreenPlayback: Boolean

    val isFullscreenVideoActive: Boolean
        get() = false

    val isSwitchingPrivacy: Boolean
        get() = false

    fun isLowRamTv(): Boolean = false

    fun handleQuickExitKey(event: KeyEvent?): Boolean = false

    val isPlaybackPrepared: Boolean
        get() = false

    val isPlaybackPlaying: Boolean
        get() = false

    val isLivePlaybackActive: Boolean
        get() = false

    val activeAccountDialog: Dialog?
        get() = null

    val activeAppDialog: Dialog?
        get() = null

    fun setActiveAppDialog(dialog: Dialog?) {}

    fun clearActiveAppDialog(dialog: Dialog) {}

    fun makeHostButton(label: String?, tag: String?, action: Runnable?): Button

    fun makeNavButton(label: String?, tag: String?, action: Runnable): Button

    fun attachPressFeedback(view: View) {}

    fun ensureCompanionServerStarted() {}

    fun clearHomeDataCache() {}

    fun subscriptionRecoveryHint(subId: String?): String = ""

    fun isHostAlive(): Boolean {
        val act = asActivity()
        return !act.isFinishing && !act.isDestroyed
    }

    fun isTvMode(): Boolean = true

    fun dpPx(value: Float): Int

    fun hostWindowWidth(): Int

    fun hostWindowHeight(): Int

    fun showToast(message: String?)

    fun refreshActiveScreen()

    fun navigateBack()

    fun setTvInitialFocusView(view: View?)

    fun findVisibleFocusableByTag(root: View?, tag: String): View?
}
