// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.DialogInterface
import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout

/**
 * TV triple-back quick-exit, exit confirmation dialog, and adaptive toast overlay controller
 * extracted from [MainActivity].
 */
internal object KinoMainToastAndExitController {

    @JvmStatic
    fun handleQuickExit(a: MainActivity?, event: KeyEvent?): Boolean {
        if (a == null || event == null) return false
        if (event.keyCode != KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                a.quickBackCount = 0
                a.ui.removeCallbacks(a.pendingExitConfirmation)
            }
            return false
        }
        if (event.action != KeyEvent.ACTION_UP || event.isCanceled) return false
        if ((a.current != null && a.current!!.player) ||
            a.playbackLoading != null ||
            (a.appDialog != null && a.appDialog!!.isShowing)
        ) {
            a.quickBackCount = 0
            return false
        }
        val now = event.eventTime
        if (now == a.lastBackUp) return false
        if (a.quickBackCount == 0 || now - a.lastBackUp > 420L || now - a.firstBackUp > 800L) {
            a.firstBackUp = now
            a.quickBackCount = 0
        }
        a.lastBackUp = now
        if (++a.quickBackCount < 3) return false
        a.quickBackCount = 0
        a.ui.removeCallbacks(a.pendingExitConfirmation)
        if (a.player != null) a.savePlaybackHistory(true)
        a.releasePlayer()
        a.exitApp()
        return true
    }

    private const val HOME_DOUBLE_BACK_EXIT_WINDOW_MS = 2000L
    @Volatile private var lastHomeExitBackMs = 0L

    @JvmStatic
    fun confirmExitApp(a: MainActivity?) {
        if (a == null || a.isFinishing) return
        a.ui.removeCallbacks(a.pendingExitConfirmation)
        val now = SystemClock.uptimeMillis()
        if (lastHomeExitBackMs > 0L && now - lastHomeExitBackMs <= HOME_DOUBLE_BACK_EXIT_WINDOW_MS) {
            lastHomeExitBackMs = 0L
            a.releasePlayer()
            a.exitApp()
            return
        }
        lastHomeExitBackMs = now
        toast(a, "再按一次返回退出 Kino")
    }

    @JvmStatic
    fun showExitConfirmation(a: MainActivity?) {
        if (a == null || a.isFinishing) return
        if (a.appDialog != null && a.appDialog!!.isShowing) return
        val dialog = AppDialog.Builder(a)
            .setTitle("退出应用")
            .setMessage("确定要退出 Kino 吗？")
            .setPositiveButton("确认退出") { _, _ ->
                a.releasePlayer()
                a.exitApp()
            }
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
        val exitBtn = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
        if (exitBtn != null) {
            if (exitBtn.id == View.NO_ID) exitBtn.id = View.generateViewId()
            val id = exitBtn.id
            exitBtn.nextFocusLeftId = id
            exitBtn.nextFocusRightId = id
            exitBtn.nextFocusUpId = id
            exitBtn.nextFocusDownId = id
            exitBtn.requestFocus()
            exitBtn.post { exitBtn.requestFocus() }
        }
    }

    @JvmStatic
    fun toast(a: MainActivity?, message: String?) {
        if (a == null || a.isFinishing || message.isNullOrBlank()) return
        val parent = a.root ?: return
        val previous = parent.findViewWithTag<View>("app-toast")
        if (previous != null && previous.parent === parent) {
            previous.animate().cancel()
            parent.removeView(previous)
        }
        val tip = a.text(message, 14.5f, MainActivity.WHITE)
        tip.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        tip.gravity = Gravity.CENTER
        tip.maxLines = 3
        tip.setLineSpacing(a.dp(2.5f).toFloat(), 1f)
        tip.setPadding(a.dp(24f), a.dp(12f), a.dp(24f), a.dp(12f))
        val pillBg = a.bg(0xee16161a.toInt(), 999f)
        pillBg.setStroke(maxOf(1, a.dp(1f)), 0x3bffffff)
        tip.background = pillBg
        UiCompat.setElevation(tip, a.dp(20f).toFloat())
        tip.tag = "app-toast"
        val size = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        val containerW = if (parent.width > 0) parent.width else a.windowWidth()
        val containerH = if (parent.height > 0) parent.height else a.windowHeight()
        var dockW = 0
        var dockH = 0
        var dockGravity = 0
        var dockBottomMargin = 0
        var dockRightMargin = 0
        val dock = parent.findViewWithTag<View>("home-dock")
        if (dock != null &&
            dock.visibility == View.VISIBLE &&
            dock.layoutParams is FrameLayout.LayoutParams
        ) {
            val rail = dock.layoutParams as FrameLayout.LayoutParams
            dockW = maxOf(dock.width, if (rail.width > 0) rail.width else 0)
            dockH = maxOf(dock.height, if (rail.height > 0) rail.height else 0)
            dockGravity = rail.gravity
            dockBottomMargin = rail.bottomMargin
            dockRightMargin = rail.rightMargin
            UiCompat.setElevation(tip, maxOf(a.dp(20f).toFloat(), dock.elevation + a.dp(4f)))
        }
        val layout = MainActivity.computeToastLayout(
            containerW,
            dockW,
            dockH,
            dockGravity,
            dockBottomMargin,
            dockRightMargin,
            a.dp(10f),
            a.dp(28f),
            a.dp(40f),
            a.dp(260f),
            a.dp(560f),
        )
        size.bottomMargin = layout[0]
        size.rightMargin = layout[1]
        val visible = Rect()
        parent.getWindowVisibleDisplayFrame(visible)
        if (parent.height > 0 && visible.bottom > 0) {
            val xy = IntArray(2)
            parent.getLocationOnScreen(xy)
            val keyboardInset = xy[1] + containerH - visible.bottom
            if (keyboardInset > a.dp(48f) && keyboardInset < containerH) {
                size.bottomMargin = maxOf(size.bottomMargin, keyboardInset + a.dp(12f))
            }
        }
        tip.maxWidth = layout[2]
        parent.addView(tip, size)
        if (!a.reduced) {
            tip.alpha = 0f
            tip.translationY = a.dp(12f).toFloat()
            tip.scaleX = 0.94f
            tip.scaleY = 0.94f
            tip.animate()
                .alpha(1f)
                .translationY(0f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(240L)
                .setInterpolator(OvershootInterpolator(1.15f))
                .start()
            a.ui.postDelayed(
                {
                    if (a.isFinishing || tip.parent !== parent || !tip.isAttachedToWindow) return@postDelayed
                    tip.animate()
                        .alpha(0f)
                        .translationY(a.dp(6f).toFloat())
                        .setDuration(180L)
                        .withEndAction {
                            if (tip.parent === parent) parent.removeView(tip)
                        }
                        .start()
                },
                2420L,
            )
        } else {
            a.ui.postDelayed(
                {
                    if (!a.isFinishing && tip.parent === parent) {
                        parent.removeView(tip)
                    }
                },
                2600L,
            )
        }
    }
}
