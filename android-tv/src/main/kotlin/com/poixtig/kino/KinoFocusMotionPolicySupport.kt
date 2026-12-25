// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Outline
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.AbsListView
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * Pure color interpolation, ancestor unclipping, zero-shadow outline, focus scale/stroke policy,
 * and boundary eligibility helpers extracted from [FocusMotion].
 */
internal object KinoFocusMotionPolicySupport {
    private var tvZeroShadowOutline: ViewOutlineProvider? = null

    @JvmStatic
    fun isDpadDirectionKey(keyCode: Int): Boolean =
        keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
            keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
            keyCode == KeyEvent.KEYCODE_DPAD_UP ||
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN

    @JvmStatic
    fun isBoundaryFeedbackEligible(a: KinoAppHost?, focused: View?): Boolean {
        if (a == null || focused == null || !focused.isAttachedToWindow) return false
        if (a.isInHiddenFullscreenPlayback) return false
        if (focused is EditText || focused is SeekBar || focused is WebView) return false
        return true
    }

    @JvmStatic
    fun findScrollableAncestor(view: View?): View? {
        if (view == null) return null
        var p = view.parent
        while (p is View) {
            if (p is ScrollView ||
                p is HorizontalScrollView ||
                p is AbsListView ||
                p.canScrollVertically(1) ||
                p.canScrollVertically(-1) ||
                p.canScrollHorizontally(1) ||
                p.canScrollHorizontally(-1)
            ) {
                return p
            }
            p = p.parent
        }
        return null
    }

    @JvmStatic
    fun applyZeroShadowOutline(view: View?) {
        if (view == null) return
        try {
            var provider = tvZeroShadowOutline
            if (provider == null) {
                provider =
                    object : ViewOutlineProvider() {
                        override fun getOutline(v: View, outline: Outline) {
                            outline.setRect(0, 0, v.width, v.height)
                            outline.alpha = 0f
                        }
                    }
                tvZeroShadowOutline = provider
            }
            if (view.outlineProvider !== provider) {
                view.outlineProvider = provider
            }
            if (view.elevation != 0f) {
                view.elevation = 0f
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun lerpColor(start: Int, end: Int, fraction: Float): Int {
        if (start == end || fraction <= 0f) return start
        if (fraction >= 1f) return end
        val a0 = (start ushr 24) and 0xff
        val r0 = (start ushr 16) and 0xff
        val g0 = (start ushr 8) and 0xff
        val b0 = start and 0xff
        val a1 = (end ushr 24) and 0xff
        val r1 = (end ushr 16) and 0xff
        val g1 = (end ushr 8) and 0xff
        val b1 = end and 0xff
        return ((a0 + ((a1 - a0) * fraction).roundToInt()) shl 24) or
            ((r0 + ((r1 - r0) * fraction).roundToInt()) shl 16) or
            ((g0 + ((g1 - g0) * fraction).roundToInt()) shl 8) or
            (b0 + ((b1 - b0) * fraction).roundToInt())
    }

    @JvmStatic
    fun hasDirectScrollChild(g: ViewGroup): Boolean {
        for (i in 0 until g.childCount) {
            val c = g.getChildAt(i)
            if (c is ScrollView ||
                c is HorizontalScrollView ||
                "scroll-viewport-clip" == c.tag
            ) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun unclipAncestors(view: View?) {
        if (view == null) return
        var p = view.parent
        while (p is ViewGroup) {
            val tag = p.tag
            if (p is ScrollView ||
                p is HorizontalScrollView ||
                p.clipToOutline ||
                "scroll-viewport-clip" == tag ||
                "player-dock" == tag ||
                "app-dialog" == tag ||
                "source-picker" == tag ||
                "account-panel" == tag ||
                "plugin-dialog-card" == tag ||
                "netdisk-qr-bubble" == tag ||
                "search-right-panel" == tag ||
                "search-keyboard-scroll" == tag
            ) {
                break
            }
            if (!hasDirectScrollChild(p)) {
                if (p.clipChildren) p.clipChildren = false
                if (p.clipToPadding) p.clipToPadding = false
            }
            p = p.parent
        }
    }

    @JvmStatic
    fun resolveScale(gain: Float, emphasis: Float, compression: Float, reduced: Boolean): Float {
        if (reduced) return MotionTokens.TV_FOCUS_REDUCED_SCALE
        val f = emphasis.coerceIn(0f, 1f)
        val p = compression.coerceIn(0f, 1f)
        return (1f + (gain - 1f) * f) * (1f - 0.03f * p)
    }

    @JvmStatic
    fun resolveStrokeColor(border: Boolean, emphasis: Float, reduced: Boolean): Int {
        val f = emphasis.coerceIn(0f, 1f)
        if (reduced) {
            return if (f >= 0.5f) MotionTokens.TV_FOCUS_STROKE_ARGB else 0x00f5f5f7
        }
        return if (border) lerpColor(0x00f5f5f7, MotionTokens.TV_FOCUS_STROKE_ARGB, f) else 0x00f5f5f7
    }

    @JvmStatic
    fun resolveEffectiveGain(a: KinoAppHost?, view: View, gain: Float): Float {
        if (a == null) return gain
        if (gain <= 1.001f) return 1f
        if ("home-curated-hero-play" == view.tag) return maxOf(gain, 1.055f)
        val w = view.width
        if (w >= a.dpPx(360f)) return minOf(maxOf(gain, 1.024f), 1.034f)
        if (w >= a.dpPx(160f)) return minOf(maxOf(gain, 1.045f), 1.062f)
        return minOf(maxOf(gain, 1.052f), 1.072f)
    }

    @JvmStatic
    fun resolveActiveTextColor(view: View, active: Int, activeText: Int): Int {
        if (view is TextView && Color.alpha(active) > 220) {
            val light =
                Color.red(active) * 0.299f +
                    Color.green(active) * 0.587f +
                    Color.blue(active) * 0.114f
            val darkText = 0xff101013.toInt()
            val whiteText = 0xfff5f5f7.toInt()
            return if (light > 150f) {
                darkText
            } else if (activeText == darkText) {
                whiteText
            } else {
                activeText
            }
        }
        return activeText
    }
}
