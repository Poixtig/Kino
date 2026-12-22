// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import com.poixtig.kino.ui.KinoTooltipBubbleDrawable
import kotlin.math.max
import kotlin.math.min

/**
 * TV playback toolbar floating tooltip controller.
 * Extracted from [KinoPlaybackToolbarController] in Stage 4 for focused modularity.
 */
object KinoToolbarTooltipController {

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())
    private fun vp(a: MainActivity, v: Float): Int = PlayerChrome.vp(a, v)

    @JvmStatic
    fun initButtonTooltip(host: PlaybackControls) {
        val a = host.a
        if (a.playerChrome == null || a.playerChrome!!.overlay == null) return
        val modernTv = host.modernTv
        val u = PlayerChrome.modernUnit(a)
        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val arrowH = if (modernTv) vp(a, 5f) else a.dp(5f)
        val arrowHalfW = if (modernTv) u * 5f else a.dp(5f).toFloat()
        val cornerRadius = if (modernTv) u * 8.5f else a.dp(8.5f).toFloat()
        val strokeW = max(1f, if (modernTv) u * 0.75f else a.dp(0.8f).toFloat())
        val fillColor = if (reducedTrans) 0xf61a1a20.toInt() else 0xec16161c.toInt()
        host.buttonTooltipBg = KinoTooltipBubbleDrawable(
            fillColor,
            0x3dffffff,
            strokeW,
            cornerRadius,
            arrowH.toFloat(),
            arrowHalfW,
        )
        val tip = a.text("", 12f, 0xfff5f7fb.toInt())
        tip.tag = "player-button-tooltip"
        tip.isFocusable = false
        tip.isClickable = false
        tip.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tip.setSingleLine(true)
        tip.includeFontPadding = false
        tip.gravity = Gravity.CENTER
        if (modernTv) {
            tip.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.2f)
            tip.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val padH = vp(a, 10.5f)
            val padTop = vp(a, 4.5f)
            tip.setPadding(padH, padTop, padH, padTop + arrowH)
        } else {
            tip.textSize = 12f
            tip.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            val padH = dp(a, 11)
            val padTop = dp(a, 5)
            tip.setPadding(padH, padTop, padH, padTop + arrowH)
        }
        tip.background = host.buttonTooltipBg
        UiCompat.setElevation(tip, (if (modernTv) vp(a, 14f) else dp(a, 14)).toFloat())
        tip.visibility = View.GONE
        tip.alpha = 0f
        a.playerChrome!!.overlay.addView(
            tip,
            FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP),
        )
        host.buttonTooltip = tip
    }

    private fun tooltipLabelFor(host: PlaybackControls, key: String): String {
        val a = host.a
        val live = "live" == host.site.key
        val rate = host.effectivePlaybackSpeed()
        val introSec = if (live) 0 else PlaybackControls.getVideoIntro(a, host.site, host.video)
        val outroSec = if (live) 0 else PlaybackControls.getVideoOutro(a, host.site, host.video)
        val engineMode = if (a.prefs != null) a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) else 0
        return TvPlayerToolbarOrder.tooltipLabel(key, live, a.playing, rate, introSec, outroSec, engineMode)
    }

    @JvmStatic
    fun showButtonTooltip(host: PlaybackControls, anchor: Button?, key: String) {
        val a = host.a
        val tip = host.buttonTooltip
        if (tip == null ||
            a.playerChrome == null ||
            a.playerChrome!!.overlay == null ||
            anchor == null ||
            host.buttons[key] !== anchor ||
            !anchor.hasFocus()
        ) {
            return
        }
        if (!host.modernTv) {
            hideButtonTooltip(host, true)
            return
        }
        val pending = host.pendingTooltipHide
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
            host.pendingTooltipHide = null
        }
        if (!a.controlsVisible ||
            host.dialogOpen ||
            a.miniMode ||
            a.playerChrome!!.progressOnlyMode ||
            anchor.visibility != View.VISIBLE
        ) {
            hideButtonTooltip(host, true)
            return
        }
        val label = tooltipLabelFor(host, key)
        if (label.isEmpty()) {
            hideButtonTooltip(host, true)
            return
        }
        host.activeTooltipButton = anchor
        host.activeTooltipKey = key
        if (!label.contentEquals(tip.text)) {
            tip.text = label
        }
        val overlay = a.playerChrome!!.overlay
        if (overlay.width > 0 && anchor.width > 0 && anchor.isAttachedToWindow) {
            positionButtonTooltip(host, anchor, true)
        }
        anchor.post {
            if (a.isFinishing ||
                a.playbackControls !== host ||
                host.activeTooltipButton !== anchor ||
                !anchor.hasFocus() ||
                !a.controlsVisible ||
                host.dialogOpen ||
                a.miniMode ||
                (a.playerChrome != null && a.playerChrome!!.progressOnlyMode)
            ) {
                return@post
            }
            val currentTip = host.buttonTooltip ?: return@post
            positionButtonTooltip(host, anchor, currentTip.visibility != View.VISIBLE)
        }
    }

    private fun positionButtonTooltip(
        host: PlaybackControls,
        anchor: Button?,
        animateIfNewlyShown: Boolean,
    ) {
        val a = host.a
        val tip = host.buttonTooltip
        val tipBg = host.buttonTooltipBg
        if (tip == null ||
            tipBg == null ||
            a.playerChrome == null ||
            a.playerChrome!!.overlay == null ||
            anchor == null ||
            !anchor.isAttachedToWindow
        ) {
            return
        }
        val overlay = a.playerChrome!!.overlay
        val contentW = overlay.width - overlay.paddingLeft - overlay.paddingRight
        val contentH = overlay.height - overlay.paddingTop - overlay.paddingBottom
        if (contentW <= 0 || contentH <= 0 || anchor.width <= 0) return

        val modernTv = host.modernTv
        val edgeMargin = if (modernTv) vp(a, 12f) else dp(a, 12)
        val maxTipW = max(1, contentW - edgeMargin * 2)
        tip.measure(
            View.MeasureSpec.makeMeasureSpec(maxTipW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(contentH, View.MeasureSpec.AT_MOST),
        )
        val tipW = tip.measuredWidth
        val tipH = tip.measuredHeight
        if (tipW <= 0 || tipH <= 0) return

        val overlayLoc = IntArray(2)
        val anchorLoc = IntArray(2)
        overlay.getLocationInWindow(overlayLoc)
        anchor.getLocationInWindow(anchorLoc)
        var anchorTopWindowY = anchorLoc[1]
        if (!modernTv &&
            a.playerChrome!!.dock != null &&
            a.playerChrome!!.dock.visibility == View.VISIBLE &&
            a.playerChrome!!.dock.height > 0
        ) {
            val dockLoc = IntArray(2)
            a.playerChrome!!.dock.getLocationInWindow(dockLoc)
            if (dockLoc[1] > 0) {
                anchorTopWindowY = min(anchorLoc[1], dockLoc[1])
            }
        }
        val anchorCenterX = (anchorLoc[0] + anchor.width / 2) - overlayLoc[0] - overlay.paddingLeft
        val anchorTopY = anchorTopWindowY - overlayLoc[1] - overlay.paddingTop
        val gapPx = if (modernTv) vp(a, 4.5f) else dp(a, 4)
        val minArrowInset = tipBg.cornerRadius + tipBg.arrowHalfWidth
        val place = TvPlayerToolbarOrder.computeTooltipPlacement(
            contentW,
            contentH,
            anchorCenterX,
            anchorTopY,
            tipW,
            tipH,
            edgeMargin,
            gapPx,
            minArrowInset,
        )

        tipBg.setArrowCenterX(place.arrowCenterX)
        tip.invalidate()
        val lp = tip.layoutParams as FrameLayout.LayoutParams
        if (lp.leftMargin != place.left || lp.topMargin != place.top) {
            lp.leftMargin = place.left
            lp.topMargin = place.top
            tip.layoutParams = lp
        }

        val wasVisible = tip.visibility == View.VISIBLE
        tip.animate().cancel()
        if (!wasVisible) {
            tip.visibility = View.VISIBLE
            if (animateIfNewlyShown && !a.reduced) {
                tip.alpha = 0f
                tip.translationY = (if (modernTv) vp(a, 4f) else dp(a, 4)).toFloat()
                tip.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(110)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                tip.alpha = 1f
                tip.translationY = 0f
            }
        } else {
            tip.alpha = 1f
            tip.translationY = 0f
        }
    }

    @JvmStatic
    fun repositionActiveTooltipIfVisible(host: PlaybackControls) {
        val tip = host.buttonTooltip
        val btn = host.activeTooltipButton
        if (tip == null || tip.visibility != View.VISIBLE || btn == null || !btn.hasFocus()) {
            return
        }
        positionButtonTooltip(host, btn, false)
    }

    @JvmStatic
    fun scheduleHideButtonTooltip(host: PlaybackControls) {
        val a = host.a
        if (host.buttonTooltip == null) return
        val prev = host.pendingTooltipHide
        if (prev != null && a.ui != null) {
            a.ui.removeCallbacks(prev)
        }
        val task = Runnable {
            host.pendingTooltipHide = null
            if (a.isFinishing || a.playbackControls !== host) return@Runnable
            val active = host.activeTooltipButton
            if (active != null &&
                active.hasFocus() &&
                active.visibility == View.VISIBLE &&
                a.controlsVisible &&
                !host.dialogOpen &&
                !a.miniMode &&
                (a.playerChrome == null || !a.playerChrome!!.progressOnlyMode)
            ) {
                return@Runnable
            }
            hideButtonTooltip(host, false)
        }
        host.pendingTooltipHide = task
        if (a.ui != null) {
            a.ui.post(task)
        } else {
            task.run()
        }
    }

    @JvmStatic
    fun hideButtonTooltip(host: PlaybackControls, immediate: Boolean) {
        val a = host.a
        val pending = host.pendingTooltipHide
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
            host.pendingTooltipHide = null
        }
        host.activeTooltipButton = null
        host.activeTooltipKey = null
        val tip = host.buttonTooltip ?: return
        tip.animate().cancel()
        if (immediate || a.reduced || tip.visibility != View.VISIBLE) {
            tip.alpha = 0f
            tip.translationY = 0f
            tip.visibility = View.GONE
            return
        }
        val dur = 90L
        UiCompat.startWithEndAction(
            tip.animate().alpha(0f).setDuration(dur),
            tip,
            dur,
            Runnable {
                val curTip = host.buttonTooltip
                if (curTip != null && host.activeTooltipButton == null) {
                    curTip.visibility = View.GONE
                    curTip.translationY = 0f
                }
            },
        )
    }

    @JvmStatic
    fun refreshTooltipForCurrentFocus(host: PlaybackControls) {
        val a = host.a
        if (host.buttonTooltip == null) return
        if (!host.modernTv ||
            !a.controlsVisible ||
            host.dialogOpen ||
            a.miniMode ||
            (a.playerChrome != null && a.playerChrome!!.progressOnlyMode)
        ) {
            hideButtonTooltip(host, true)
            return
        }
        for ((key, btn) in host.buttons) {
            if (btn != null && btn.visibility == View.VISIBLE && btn.hasFocus()) {
                showButtonTooltip(host, btn, key)
                return
            }
        }
        hideButtonTooltip(host, true)
    }
}
