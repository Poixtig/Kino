// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost

/**
 * Window layout clamping and iOS/tvOS action-capsule button styling extracted from
 * [PluginDialogStyler].
 */
internal object KinoPluginWindowAndCapsuleStyler {

    @JvmStatic
    fun adjustWindowLayoutParams(
        a: KinoAppHost?,
        decor: ViewGroup?,
        targetWidth: Int,
        maxHeight: Int,
        forceClampHeight: Boolean
    ) {
        if (a == null || decor == null || !a.isHostAlive()) return
        try {
            val raw = decor.layoutParams
            if (raw !is WindowManager.LayoutParams) return
            var changed = false
            if (a.isTvMode() && (raw.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) {
                raw.flags = raw.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
                changed = true
            }
            if (raw.width != targetWidth) {
                raw.width = targetWidth
                changed = true
            }
            if ((forceClampHeight && raw.height != maxHeight) || raw.height > maxHeight) {
                raw.height = maxHeight
                changed = true
            }
            if (raw.gravity != Gravity.CENTER || raw.x != 0 || raw.y != 0 || raw.horizontalMargin != 0f) {
                raw.gravity = Gravity.CENTER
                raw.x = 0
                raw.y = 0
                raw.horizontalMargin = 0f
                changed = true
            }
            if ((raw.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND) == 0 || raw.dimAmount < 0.58f) {
                raw.flags = raw.flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
                raw.dimAmount = 0.68f
                changed = true
            }
            if (changed) {
                val wm = a.asActivity().getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                wm?.updateViewLayout(decor, raw)
                decor.requestLayout()
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun applyIosActionCapsuleStyle(
        a: KinoAppHost?,
        btn: TextView?,
        highlightPrimary: Boolean
    ) {
        if (a == null || btn == null) return
        val label = PluginDialogStyler.textOf(btn)
        val stateKey = (if (highlightPrimary) "pri:" else "sec:") + label
        if (PluginDialogStyler.hasAppliedKey(btn.background, stateKey)) {
            return
        }

        val toggleOn =
            label == "开启" ||
                label == "已开启" ||
                label == "启用" ||
                label.equals("ON", ignoreCase = true)
        val toggleOff =
            label == "已关闭" ||
                label == "未启用" ||
                label == "已停用" ||
                label == "停用" ||
                label.equals("OFF", ignoreCase = true)
        val positive =
            label.contains("已登录") ||
                label.contains("启用中") ||
                label.contains("已启用") ||
                toggleOn
        val cancel = PluginDialogStyler.isCancelLabel(label) || toggleOff

        val fill: Int
        val stroke: Int
        val focusFill: Int
        val textCol: Int
        if (highlightPrimary && !cancel && !toggleOn) {
            fill = 0xfff5f5f7.toInt()
            stroke = 0x00000000
            focusFill = 0xffffffff.toInt()
            textCol = 0xff111114.toInt()
        } else if (positive) {
            fill = 0x33FFFFFF
            stroke = 0x73FFFFFF
            focusFill = 0x66FFFFFF
            textCol = 0xFFE8ECF2.toInt()
        } else if (cancel) {
            fill = 0x8c3a3a42.toInt()
            stroke = 0x26ffffff
            focusFill = 0xcc505664.toInt()
            textCol = 0xe6f5f5f7.toInt()
        } else {
            fill = 0x24ffffff
            stroke = 0x55ffffff
            focusFill = 0x3cffffff
            textCol = 0xff82c4ff.toInt()
        }

        val bg =
            PluginDialogStyler.buildStatefulPill(
                a,
                stateKey,
                a.dpPx(999f),
                fill,
                stroke,
                0.8f,
                focusFill,
                if (highlightPrimary && !cancel) 0xe6f5f5f7.toInt() else 0xffffffff.toInt()
            )

        btn.isAllCaps = false
        btn.includeFontPadding = false
        btn.isSingleLine = true
        btn.ellipsize = TextUtils.TruncateAt.END
        btn.gravity = Gravity.CENTER
        btn.setTypeface(null, Typeface.BOLD)
        btn.textSize = 13f
        btn.setTextColor(textCol)
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        btn.stateListAnimator = null
        btn.elevation = 0f
        btn.background = bg
    }

    @JvmStatic
    fun styleGenericPluginButton(
        a: KinoAppHost?,
        btn: Button?,
        inHScroll: Boolean,
        inHorizontalRow: Boolean
    ) {
        if (a == null || btn == null) return
        if (PluginDialogStyler.isPluginToggleWidget(btn)) {
            PluginDialogStyler.styleCompoundToggle(a, btn)
            return
        }
        val id = btn.id
        if (id == android.R.id.button1 ||
            id == android.R.id.button2 ||
            id == android.R.id.button3
        ) {
            return
        }
        btn.minWidth = 0
        btn.minimumWidth = 0
        btn.minHeight = a.dpPx(38f)
        btn.minimumHeight = a.dpPx(38f)
        if (PluginDialogStyler.shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            val lp = btn.layoutParams
            if (lp != null) {
                if (PluginDialogStyler.isCancelLabel(PluginDialogStyler.textOf(btn)) && a.isTvMode()) {
                    lp.width = a.dpPx(180f)
                    if (lp is LinearLayout.LayoutParams) {
                        lp.gravity = Gravity.CENTER_HORIZONTAL
                    }
                    btn.layoutParams = lp
                } else if (lp.width > 0) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    btn.layoutParams = lp
                }
            }
        }
        btn.setPadding(a.dpPx(12f), a.dpPx(6f), a.dpPx(12f), a.dpPx(6f))
        applyIosActionCapsuleStyle(a, btn, false)
    }
}
