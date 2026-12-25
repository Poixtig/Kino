// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RelativeLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost

/**
 * Widget-level styling helpers extracted from [PluginDialogStyler]:
 * alert button bars, plugin text/title views, inputs, QR/icon image views,
 * and list views / list items.
 */
internal object KinoPluginDialogWidgetStyler {

    @JvmStatic
    fun styleAlertButtonBar(a: KinoAppHost?, cardRoot: ViewGroup?) {
        if (a == null || cardRoot == null) return
        val ids = intArrayOf(android.R.id.button3, android.R.id.button2, android.R.id.button1)
        val visibleBtns = ArrayList<Button>(3)
        var bar: ViewGroup? = null
        for (id in ids) {
            val found = cardRoot.findViewById<View>(id)
            if (found !is Button || found.visibility != View.VISIBLE) continue
            visibleBtns.add(found)
            if (bar == null && found.parent is ViewGroup) {
                bar = found.parent as ViewGroup
            }
        }
        if (visibleBtns.isEmpty()) return
        val multi = visibleBtns.size >= 2
        if (bar != null) {
            bar.setPadding(0, a.dpPx(8f), 0, 0)
            bar.setBackgroundColor(Color.TRANSPARENT)
            bar.minimumWidth = 0
            val plp = bar.layoutParams
            if (plp != null && plp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                plp.width = ViewGroup.LayoutParams.MATCH_PARENT
                bar.layoutParams = plp
            }
            if (bar is LinearLayout) {
                bar.weightSum = -1f
            }
            for (i in 0 until bar.childCount) {
                val sibling = bar.getChildAt(i) ?: continue
                if (sibling !is Button && sibling.layoutParams is LinearLayout.LayoutParams) {
                    val slp = sibling.layoutParams as LinearLayout.LayoutParams
                    slp.width = 0
                    slp.weight = if (multi) 0f else 1f
                    sibling.layoutParams = slp
                    if (multi) sibling.visibility = View.GONE
                }
            }
        }
        val verticalBar = bar is LinearLayout && bar.orientation == LinearLayout.VERTICAL
        val gap = a.dpPx(8f)
        for (i in visibleBtns.indices) {
            val b = visibleBtns[i]
            val id = b.id
            val primary = id == android.R.id.button1
            val pill = PluginDialogStyler.buildStatefulPill(
                a,
                "alert:$id",
                a.dpPx(999f),
                if (primary) TvDesignTokens.SURFACE_GLASS_MID else TvDesignTokens.SURFACE_GLASS_LOW,
                if (primary) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE,
                1f,
                TvDesignTokens.FOCUS_FILL_PEARL,
                TvDesignTokens.FOCUS_RIM_WHITE,
            )
            b.isAllCaps = false
            b.includeFontPadding = false
            b.isSingleLine = true
            b.ellipsize = TextUtils.TruncateAt.END
            b.setTypeface(null, Typeface.BOLD)
            b.textSize = 13f
            val restInk = if (primary) TvDesignTokens.TEXT_PRIMARY else 0xe6f5f5f7.toInt()
            b.setTextColor(
                ColorStateList(
                    arrayOf(
                        intArrayOf(android.R.attr.state_focused),
                        intArrayOf(android.R.attr.state_selected),
                        intArrayOf(android.R.attr.state_pressed),
                        intArrayOf(),
                    ),
                    intArrayOf(
                        TvDesignTokens.TEXT_ON_FOCUS,
                        TvDesignTokens.TEXT_ON_FOCUS,
                        TvDesignTokens.TEXT_ON_FOCUS,
                        restInk,
                    ),
                ),
            )
            b.minHeight = a.dpPx(38f)
            b.minimumHeight = a.dpPx(38f)
            b.minWidth = 0
            b.minimumWidth = 0
            val padH = a.dpPx(if (multi) 10f else 18f)
            val padV = a.dpPx(6f)
            b.setPadding(padH, padV, padH, padV)
            UiCompat.setDefaultFocusHighlightEnabled(b, false)
            b.stateListAnimator = null
            b.elevation = 0f
            b.background = pill
            val lp = b.layoutParams
            if (lp is LinearLayout.LayoutParams) {
                if (verticalBar) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    lp.weight = 0f
                    PluginDialogStyler.applyHorizontalMargins(
                        lp,
                        0,
                        if (i == 0) a.dpPx(2f) else gap,
                        0,
                        0,
                    )
                } else if (multi) {
                    lp.width = 0
                    lp.weight = 1f
                    PluginDialogStyler.applyHorizontalMargins(
                        lp,
                        if (i == 0) 0 else gap,
                        a.dpPx(2f),
                        0,
                        0,
                    )
                } else {
                    PluginDialogStyler.applyHorizontalMargins(lp, a.dpPx(8f), a.dpPx(2f), 0, 0)
                }
                b.layoutParams = lp
            } else if (lp is ViewGroup.MarginLayoutParams) {
                PluginDialogStyler.applyHorizontalMargins(lp, a.dpPx(8f), a.dpPx(2f), 0, 0)
                b.layoutParams = lp
            }
        }
    }

    @JvmStatic
    fun stylePluginTextView(
        a: KinoAppHost?,
        tv: TextView?,
        resName: String?,
        inHScroll: Boolean,
        inHorizontalRow: Boolean,
    ) {
        if (a == null || tv == null) return
        if (PluginDialogStyler.shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            val lp = tv.layoutParams
            if (lp != null && lp.width > 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                tv.layoutParams = lp
            }
        }
        val isAlertTitle = "alertTitle" == resName || tv.id == android.R.id.title
        if (isAlertTitle) {
            tv.textSize = 15f
            tv.setTypeface(null, Typeface.BOLD)
            tv.setTextColor(0xfff5f5f7.toInt())
            tv.isSingleLine = false
            tv.maxLines = 2
            tv.ellipsize = TextUtils.TruncateAt.END
            tv.setLineSpacing(a.dpPx(2f).toFloat(), 1f)
            tv.setPadding(a.dpPx(2f), a.dpPx(2f), a.dpPx(2f), a.dpPx(10f))
            return
        }
        val curColor = tv.currentTextColor
        if (Color.alpha(curColor) > 80 &&
            Color.red(curColor) < 95 &&
            Color.green(curColor) < 95 &&
            Color.blue(curColor) < 95
        ) {
            tv.setTextColor(0xe6f5f5f7.toInt())
        } else if (tv.id == android.R.id.message) {
            tv.setTextColor(0xd9ebebf5.toInt())
            tv.textSize = 13.5f
            tv.setLineSpacing(a.dpPx(3f).toFloat(), 1f)
        }
        if (a.isTvMode() && !inHScroll && (tv.hasOnClickListeners() || tv.isClickable)) {
            val label = PluginDialogStyler.textOf(tv)
            tv.isFocusable = true
            tv.isFocusableInTouchMode = false
            tv.isClickable = true
            tv.minHeight = a.dpPx(38f)
            tv.minimumHeight = a.dpPx(38f)
            tv.setPadding(a.dpPx(14f), a.dpPx(6f), a.dpPx(14f), a.dpPx(6f))
            if (!inHorizontalRow &&
                (PluginDialogStyler.isCancelLabel(label) || "确定" == label || "完成" == label)
            ) {
                val lp = tv.layoutParams
                if (lp != null) {
                    lp.width = a.dpPx(180f)
                    if (lp is LinearLayout.LayoutParams) {
                        lp.gravity = Gravity.CENTER_HORIZONTAL
                    }
                    tv.layoutParams = lp
                }
            }
            PluginDialogStyler.applyIosActionCapsuleStyle(a, tv, "确定" == label)
        }
    }

    @JvmStatic
    fun styleEditText(
        a: KinoAppHost?,
        input: EditText?,
        inHScroll: Boolean,
        inHorizontalRow: Boolean,
    ) {
        if (a == null || input == null) return
        if (PluginDialogStyler.shouldExpandToMatchParent(inHScroll, inHorizontalRow)) {
            val lp = input.layoutParams
            if (lp != null && lp.width > 0) {
                lp.width = ViewGroup.LayoutParams.MATCH_PARENT
                input.layoutParams = lp
            }
        }
        val gd = GradientDrawable()
        gd.shape = GradientDrawable.RECTANGLE
        gd.cornerRadius = a.dpPx(14f).toFloat()
        gd.setColor(0x992c2c34.toInt())
        gd.setStroke(maxOf(1, a.dpPx(0.8f)), 0x36ffffff)
        input.background = gd
        input.setTextColor(Color.WHITE)
        input.setHintTextColor(0x73ebebf5)
        input.textSize = 14f
        input.setPadding(a.dpPx(14f), a.dpPx(11f), a.dpPx(14f), a.dpPx(11f))
        if (a.isTvMode() && !inHScroll) {
            TvQrInputHelper.attachToExistingPluginEditText(a, input)
        }
    }

    @JvmStatic
    fun styleQrOrIconImageView(
        a: KinoAppHost?,
        iv: ImageView?,
        resName: String?,
        winH: Int,
    ) {
        if (a == null || iv == null) return
        if ("icon" == resName || iv.id == android.R.id.icon) {
            if (iv.drawable == null) iv.visibility = View.GONE
            return
        }
        val lp = iv.layoutParams
        val w = if (lp != null && lp.width > 0) lp.width else iv.measuredWidth
        val h = if (lp != null && lp.height > 0) lp.height else iv.measuredHeight
        val d = iv.drawable
        val iw = d?.intrinsicWidth ?: 0
        val ih = d?.intrinsicHeight ?: 0
        val likelyQr = PluginDialogStyler.isLikelyQrDimensions(w, h, iw, ih, a.dpPx(100f))
        if (likelyQr) {
            val tv = a.isTvMode()
            val maxQr = PluginDialogStyler.resolveMaxQrSizePx(
                winH,
                a.dpPx(if (tv) 132f else 148f),
                a.dpPx(if (tv) 168f else 196f),
                tv,
            )
            if (lp != null) {
                lp.width = maxQr
                lp.height = maxQr
                if (lp is LinearLayout.LayoutParams) {
                    lp.gravity = Gravity.CENTER_HORIZONTAL
                    lp.topMargin = a.dpPx(if (tv) 6f else 10f)
                    lp.bottomMargin = a.dpPx(if (tv) 6f else 10f)
                } else if (lp is FrameLayout.LayoutParams) {
                    lp.gravity = Gravity.CENTER_HORIZONTAL
                }
                iv.layoutParams = lp
            }
            val qrPad = GradientDrawable()
            qrPad.shape = GradientDrawable.RECTANGLE
            qrPad.cornerRadius = a.dpPx(16f).toFloat()
            qrPad.setColor(Color.WHITE)
            iv.background = qrPad
            val pad = a.dpPx(8f)
            iv.setPadding(pad, pad, pad, pad)
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
        }
    }

    @JvmStatic
    fun styleListView(a: KinoAppHost?, lv: ListView?, maxInnerW: Int) {
        if (a == null || lv == null) return
        if (PluginDialogStyler.STYLED_LIST_VIEWS.add(lv)) {
            lv.setBackgroundColor(Color.TRANSPARENT)
            lv.cacheColorHint = Color.TRANSPARENT
            lv.divider = ColorDrawable(0x18ffffff)
            lv.dividerHeight = 1
            lv.selector = ColorDrawable(0x1cffffff)
        }
        val rowMaxW = if (lv.width > a.dpPx(120f)) lv.width else maxInnerW
        for (i in 0 until lv.childCount) {
            styleListItem(a, lv.getChildAt(i), rowMaxW)
        }
    }

    @JvmStatic
    fun styleListItem(a: KinoAppHost?, child: View?, maxInnerW: Int) {
        if (a == null || child == null) return
        val parent = child.parent
        val inHorizontalRow =
            (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL) ||
                parent is RelativeLayout
        PluginDialogStyler.suppressDecorativeOvalIfNeeded(a, child)
        if (child.visibility == View.GONE) return
        PluginDialogStyler.clampOversizedBounds(a, child, maxInnerW, a.hostWindowHeight(), inHorizontalRow)
        if (child is LinearLayout && PluginDialogStyler.isSpiderDriveRow(child)) {
            PluginDialogStyler.styleSpiderDriveRow(a, child)
            return
        }
        if (child is LinearLayout &&
            child.orientation == LinearLayout.HORIZONTAL &&
            child.childCount >= 1
        ) {
            PluginDialogStyler.normalizeHorizontalOverflowRow(a, child, maxInnerW)
        }
        if (child is RelativeLayout && child.childCount >= 2) {
            PluginDialogStyler.normalizeRelativeOverflowRow(a, child, maxInnerW)
        }
        if (PluginDialogStyler.isPluginToggleWidget(child)) {
            PluginDialogStyler.styleCompoundToggle(a, child)
            return
        }
        if (child is Button) {
            PluginDialogStyler.styleGenericPluginButton(a, child, false, inHorizontalRow)
            child.maxWidth = maxInnerW
            return
        }
        if (child is TextView) {
            if (!PluginDialogStyler.STYLED_LIST_ITEMS.add(child)) return
            child.setTextColor(0xfff5f5f7.toInt())
            child.textSize = 14.5f
            child.minHeight = a.dpPx(46f)
            child.gravity = Gravity.CENTER_VERTICAL
            child.setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(14f), a.dpPx(10f))
        } else if (child is ViewGroup) {
            for (i in 0 until child.childCount) {
                styleListItem(a, child.getChildAt(i), maxInnerW)
            }
        }
    }
}
