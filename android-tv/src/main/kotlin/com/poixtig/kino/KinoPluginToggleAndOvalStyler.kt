// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckedTextView
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Compound toggle / custom plugin switch capsule styling and decorative stray-oval suppression
 * extracted from [PluginDialogStyler].
 */
object KinoPluginToggleAndOvalStyler {

    private fun applyToggleTextViewStyle(a: com.poixtig.kino.core.KinoAppHost, tv: TextView, hasLabel: Boolean) {
        if (!hasLabel) {
            val pillW = a.dpPx(76f)
            val pillH = a.dpPx(32f)
            tv.setTextColor(Color.TRANSPARENT)
            tv.minWidth = pillW
            tv.minimumWidth = pillW
            tv.minHeight = pillH
            tv.minimumHeight = pillH
            tv.setPadding(0, 0, 0, 0)
            val lp = tv.layoutParams
            if (lp != null) {
                lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                lp.height = pillH
                if (lp is LinearLayout.LayoutParams) {
                    lp.weight = 0f
                    lp.gravity = Gravity.CENTER_VERTICAL
                }
                tv.layoutParams = lp
            }
        } else {
            tv.setTextColor(0xfff5f5f7.toInt())
            tv.textSize = 13.5f
            tv.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            tv.setPadding(a.dpPx(14f), a.dpPx(8f), a.dpPx(92f), a.dpPx(8f))
            tv.minHeight = a.dpPx(42f)
            tv.minimumHeight = a.dpPx(42f)
        }
    }

    @JvmStatic
    fun styleCompoundToggle(a: com.poixtig.kino.core.KinoAppHost?, v: View?) {
        if (a == null || v == null) return
        if (v is CompoundButton) {
            val label = PluginDialogStyler.textOf(v)
            val hasLabel = label.isNotEmpty() && !PluginDialogStyler.isGenericToggleLabel(label)
            v.buttonDrawable = ColorDrawable(Color.TRANSPARENT)
            if (v is Switch) {
                val empty = GradientDrawable()
                empty.setColor(Color.TRANSPARENT)
                empty.setSize(0, 0)
                v.thumbDrawable = empty
                v.trackDrawable = empty
                v.showText = false
            }
            applyToggleTextViewStyle(a, v, hasLabel)
            if (v.background !is PluginDialogStyler.TvToggleCapsuleDrawable) {
                v.background = PluginDialogStyler.TvToggleCapsuleDrawable(a, v, hasLabel)
            }
            UiCompat.setDefaultFocusHighlightEnabled(v, false)
            v.stateListAnimator = null
            UiCompat.setElevation(v, 0f)
            v.isFocusable = true
            v.isFocusableInTouchMode = false
            return
        }
        if (v is CheckedTextView) {
            v.checkMarkDrawable = ColorDrawable(Color.TRANSPARENT)
            applyToggleTextViewStyle(a, v, true)
            if (v.background !is PluginDialogStyler.TvToggleCapsuleDrawable) {
                v.background = PluginDialogStyler.TvToggleCapsuleDrawable(a, v, true)
            }
            UiCompat.setDefaultFocusHighlightEnabled(v, false)
            v.isFocusable = true
            v.isFocusableInTouchMode = false
            return
        }
        if (PluginDialogStyler.isPluginToggleClassName(v.javaClass.name)) {
            var hasLabel = false
            if (v is TextView) {
                val label = PluginDialogStyler.textOf(v)
                hasLabel = label.isNotEmpty() && !PluginDialogStyler.isGenericToggleLabel(label)
                applyToggleTextViewStyle(a, v, hasLabel)
            }
            if (v.background !is PluginDialogStyler.TvToggleCapsuleDrawable) {
                v.background = PluginDialogStyler.TvToggleCapsuleDrawable(a, v, hasLabel)
            }
            UiCompat.setDefaultFocusHighlightEnabled(v, false)
            v.stateListAnimator = null
            UiCompat.setElevation(v, 0f)
            v.isFocusable = true
            v.isFocusableInTouchMode = false
        }
    }

    @JvmStatic
    fun isOvalDrawable(d: Drawable?): Boolean {
        if (d == null) return false
        if (d is ShapeDrawable) {
            return d.shape is OvalShape
        }
        if (d is GradientDrawable) {
            if (Build.VERSION.SDK_INT >= 24) {
                try {
                    return d.shape == GradientDrawable.OVAL
                } catch (_: Throwable) {
                }
            }
            try {
                val stateField = GradientDrawable::class.java.getDeclaredField("mGradientState")
                stateField.isAccessible = true
                val gs = stateField.get(d)
                if (gs != null) {
                    val shapeField = gs.javaClass.getDeclaredField("mShape")
                    shapeField.isAccessible = true
                    val shape = shapeField.get(gs)
                    if (shape is Int) {
                        return shape == GradientDrawable.OVAL
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return false
    }

    @JvmStatic
    fun suppressDecorativeOvalIfNeeded(a: com.poixtig.kino.core.KinoAppHost?, v: View?) {
        if (a == null || v == null) return
        if (v is Button || v is CompoundButton || v is EditText || v is ViewGroup) {
            return
        }
        if (v is ImageView && v.drawable != null) {
            return
        }
        if (v is TextView && PluginDialogStyler.textOf(v).isNotEmpty()) return
        if (v.isClickable || v.hasOnClickListeners() || v.isFocusable) return
        if (!isOvalDrawable(v.background)) return

        val lp = v.layoutParams
        val w = if (lp != null && lp.width > 0) lp.width else v.width
        val h = if (lp != null && lp.height > 0) lp.height else v.height
        val largeOval = w >= a.dpPx(20f) || h >= a.dpPx(20f)
        val offsetOval = Math.abs(v.translationX) > 0.5f || Math.abs(v.translationY) > 0.5f
        var negMargin = false
        var bottomRightGravity = false
        if (lp is ViewGroup.MarginLayoutParams) {
            negMargin =
                lp.leftMargin < 0 ||
                    lp.rightMargin < 0 ||
                    lp.topMargin < 0 ||
                    lp.bottomMargin < 0
        }
        if (lp is FrameLayout.LayoutParams) {
            val g = lp.gravity
            val bottom = (g and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM
            val right =
                (g and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.RIGHT ||
                    (g and Gravity.HORIZONTAL_GRAVITY_MASK) == Gravity.END
            bottomRightGravity = bottom && right
        }
        if (largeOval || offsetOval || negMargin || bottomRightGravity) {
            v.visibility = View.GONE
            if (lp != null) {
                lp.width = 0
                lp.height = 0
                v.layoutParams = lp
            }
        }
    }
}
