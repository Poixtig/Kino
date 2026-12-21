// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.res.ColorStateList
import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.util.LruCache
import android.util.StateSet
import android.view.View
import android.view.ViewPropertyAnimator
import android.widget.EditText
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.min

/** Runtime UI helpers (minSdkVersion = 23). */
internal object UiCompat {

    @JvmStatic
    fun equals(a: Any?, b: Any?): Boolean = a === b || (a != null && a == b)

    @JvmStatic
    fun isAttached(view: View?): Boolean = view != null && view.isAttachedToWindow

    @JvmStatic
    fun isLaidOut(view: View?): Boolean = view != null && view.isLaidOut

    @JvmStatic
    fun setBackground(view: View?, drawable: Drawable?) {
        view?.background = drawable
    }

    @JvmStatic
    fun setClipToOutline(view: View?, clipToOutline: Boolean) {
        view?.clipToOutline = clipToOutline
    }

    @JvmStatic
    fun supportsDefaultFocusHighlightApi(sdkInt: Int): Boolean = sdkInt >= 26

    /**
     * Disables Android API 26+ automatic `defaultFocusHighlight` (the translucent gray
     * RippleDrawable drawn in `View.draw()` after `dispatchDraw()`) on views that either should
     * stay visually pure (such as the full-screen player root) or draw their own custom focus
     * highlight.
     */
    @JvmStatic
    fun setDefaultFocusHighlightEnabled(view: View?, enabled: Boolean) {
        if (view != null && supportsDefaultFocusHighlightApi(Build.VERSION.SDK_INT)) {
            view.defaultFocusHighlightEnabled = enabled
        }
    }

    /**
     * Builds an explicit focus-stateful solid color background (`state_focused` + default) so
     * `Drawable#hasFocusStateSpecified()` is `true` even on OEM TV ROMs that ignore
     * `defaultFocusHighlightEnabled`.
     */
    @JvmStatic
    fun createFocusSafeColorBackground(color: Int): Drawable {
        val bg = StateListDrawable()
        bg.addState(intArrayOf(android.R.attr.state_focused), ColorDrawable(color))
        bg.addState(StateSet.WILD_CARD, ColorDrawable(color))
        return bg
    }

    @JvmStatic
    fun setElevation(view: View?, elevation: Float) {
        if (view != null && view.elevation != elevation) {
            view.elevation = elevation
        }
    }

    @JvmStatic
    fun safeShadowRadius(sdkInt: Int, radius: Float): Float {
        if (sdkInt <= 23 || radius.isNaN() || radius <= 0f) {
            return 0f
        }
        return min(radius, 25f)
    }

    /**
     * Guards against API <= 23 RenderScript `ScriptIntrinsicBlur` crashes on `TextView` shadow
     * radii and clamps modern hardware-accelerated radii to the 25px RS limit.
     */
    @JvmStatic
    fun setShadowLayer(view: TextView?, radius: Float, dx: Float, dy: Float, color: Int) {
        if (view == null) return
        val safe = safeShadowRadius(Build.VERSION.SDK_INT, radius)
        if (safe <= 0f) {
            view.setShadowLayer(0f, 0f, 0f, 0)
        } else {
            view.setShadowLayer(safe, dx, dy, color)
        }
    }

    @JvmStatic
    fun generateViewId(): Int = View.generateViewId()

    @JvmStatic
    fun setShowSoftInputOnFocus(input: EditText?, show: Boolean) {
        input?.showSoftInputOnFocus = show
    }

    @JvmStatic
    fun tintSeekBar(bar: SeekBar?, progressColor: Int, thumbColor: Int) {
        if (bar != null) {
            bar.progressTintList = ColorStateList.valueOf(progressColor)
            bar.thumbTintList = ColorStateList.valueOf(thumbColor)
        }
    }

    @JvmStatic
    fun postOnAnimation(view: View?, action: Runnable?) {
        if (view != null && action != null) {
            view.postOnAnimation(action)
        }
    }

    @JvmStatic
    fun startWithEndAction(
        animator: ViewPropertyAnimator?,
        @Suppress("UNUSED_PARAMETER") hostView: View?,
        @Suppress("UNUSED_PARAMETER") durationMs: Long,
        endAction: Runnable?,
    ) {
        animator?.withEndAction(endAction)?.start()
    }

    @JvmStatic
    fun setLayerPaint(view: View?, paint: Paint?) {
        view?.setLayerPaint(paint)
    }

    @JvmStatic
    fun <K, V> trimCache(cache: LruCache<K, V>?, maxSize: Int) {
        cache?.trimToSize(maxSize)
    }
}
