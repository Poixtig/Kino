/* SPDX-License-Identifier: GPL-3.0-only */
package com.poixtig.kino

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * Overflow-row normalization, horizontal button bar styling, and spider drive row layout
 * extracted from [PluginDialogStyler].
 */
internal object PluginDialogRowLayoutSupport {

    @JvmStatic
    fun normalizeRelativeOverflowRow(a: KinoAppHost, row: RelativeLayout, maxInnerW: Int) {
        row.minimumWidth = 0
        row.clipChildren = true
        row.clipToPadding = true
        val rowLp = row.layoutParams
        if (rowLp != null) {
            val parent = row.parent
            val nestedHorizontal =
                parent is HorizontalScrollView ||
                    parent is RelativeLayout ||
                    (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL)
            if (!nestedHorizontal && rowLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                rowLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                row.layoutParams = rowLp
            } else if (nestedHorizontal && rowLp.width > maxInnerW) {
                rowLp.width = maxInnerW
                row.layoutParams = rowLp
            }
        }
        if (row.paddingLeft > a.dpPx(16f) || row.paddingRight > a.dpPx(16f)) {
            row.setPadding(
                min(row.paddingLeft, a.dpPx(12f)),
                row.paddingTop,
                min(row.paddingRight, a.dpPx(12f)),
                row.paddingBottom
            )
        }
        val capM = a.dpPx(10f)
        var rightReserved = 0
        var rightAnchor: View? = null
        val childCount = row.childCount
        for (i in 0 until childCount) {
            val c = row.getChildAt(i)
            c.minimumWidth = 0
            if (abs(c.translationX) > a.dpPx(4f)) c.translationX = 0f
            if (abs(c.translationY) > a.dpPx(4f)) c.translationY = 0f
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams
            if (lp is RelativeLayout.LayoutParams) {
                val lm = max(0, min(lp.leftMargin, capM))
                val rm = max(0, min(lp.rightMargin, capM))
                val tm = max(0, lp.topMargin)
                val bm = max(0, lp.bottomMargin)
                if (lm != lp.leftMargin ||
                    rm != lp.rightMargin ||
                    tm != lp.topMargin ||
                    bm != lp.bottomMargin
                ) {
                    PluginDialogStyler.applyHorizontalMargins(lp, lm, tm, rm, bm)
                    c.layoutParams = lp
                }
                val rules = lp.rules
                val alignedRight =
                    rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0 ||
                        rules[RelativeLayout.ALIGN_PARENT_END] != 0 ||
                        (childCount == 2 &&
                            i == 1 &&
                            (PluginDialogStyler.isPluginToggleWidget(c) || c is Button))
                if (alignedRight) {
                    if (lp.width == ViewGroup.LayoutParams.MATCH_PARENT || lp.width > maxInnerW / 2) {
                        lp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                        c.layoutParams = lp
                    }
                    if (rightAnchor == null) {
                        rightAnchor = c
                    }
                    var estW = if (c.measuredWidth > 0) c.measuredWidth else lp.width
                    if (estW <= 0) {
                        estW = if (PluginDialogStyler.isPluginToggleWidget(c)) a.dpPx(84f) else a.dpPx(96f)
                    }
                    estW = min(estW, maxInnerW / 2)
                    rightReserved = max(rightReserved, estW + a.dpPx(10f) + rm)
                }
            }
        }
        val leftBudget = max(a.dpPx(88f), maxInnerW - rightReserved)
        if (rightAnchor != null && rightAnchor.id == View.NO_ID) {
            rightAnchor.id = View.generateViewId()
        }
        for (i in 0 until childCount) {
            val c = row.getChildAt(i)
            if (c === rightAnchor || c.visibility == View.GONE) continue
            val lp = c.layoutParams
            if (lp is RelativeLayout.LayoutParams) {
                val rules = lp.rules
                val alignedRight =
                    rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0 ||
                        rules[RelativeLayout.ALIGN_PARENT_END] != 0
                if (!alignedRight) {
                    if (rightAnchor != null &&
                        rules[RelativeLayout.LEFT_OF] == 0 &&
                        rules[RelativeLayout.START_OF] == 0
                    ) {
                        lp.addRule(RelativeLayout.LEFT_OF, rightAnchor.id)
                    }
                    if (lp.width > leftBudget) {
                        lp.width = leftBudget
                    }
                    c.layoutParams = lp
                }
            }
            if (c is TextView) {
                c.maxWidth = leftBudget
            }
        }
    }

    @JvmStatic
    fun clampOversizedBounds(
        a: KinoAppHost,
        v: View,
        maxInnerW: Int,
        winH: Int,
        inHorizontalRow: Boolean
    ) {
        if (abs(v.translationX) > a.dpPx(4f)) {
            v.translationX = 0f
        }
        if (abs(v.translationY) > a.dpPx(4f)) {
            v.translationY = 0f
        }
        val lp = v.layoutParams ?: return
        var changed = false
        val maxChildH = max(a.dpPx(180f), (winH * 0.68f).roundToInt())
        if (lp.width > maxInnerW) {
            lp.width = if (inHorizontalRow) maxInnerW else ViewGroup.LayoutParams.MATCH_PARENT
            changed = true
        }
        if (lp.height > maxChildH && v !is ScrollView && v !is ListView) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT
            changed = true
        }
        if (lp is ViewGroup.MarginLayoutParams) {
            val capM = a.dpPx(10f)
            val leftM = max(0, min(lp.leftMargin, capM))
            val rightM = max(0, min(lp.rightMargin, capM))
            val topM = max(0, lp.topMargin)
            val botM = max(0, lp.bottomMargin)
            if (leftM != lp.leftMargin ||
                rightM != lp.rightMargin ||
                topM != lp.topMargin ||
                botM != lp.bottomMargin
            ) {
                PluginDialogStyler.applyHorizontalMargins(lp, leftM, topM, rightM, botM)
                changed = true
            }
        }
        if (changed) {
            v.layoutParams = lp
        }
    }

    @JvmStatic
    fun isFrameworkPanelName(resName: String?): Boolean =
        when (resName) {
            "parentPanel",
            "topPanel",
            "title_template",
            "contentPanel",
            "scrollView",
            "customPanel",
            "custom",
            "buttonPanel" -> true
            else -> false
        }

    @JvmStatic
    fun isSpiderDriveRow(row: LinearLayout): Boolean {
        if (row.orientation != LinearLayout.HORIZONTAL) return false
        val count = row.childCount
        if (count < 2 || count > 4) return false
        var hasDriveLabel = false
        var hasStatusOrButton = false
        for (i in 0 until count) {
            val child = row.getChildAt(i)
            if (PluginDialogStyler.isPluginToggleWidget(child)) {
                return false
            }
            if (child is TextView) {
                val t = PluginDialogStyler.textOf(child)
                if (!PluginDialogStyler.isDriveLoginBadgeLabel(t) &&
                    (PluginDialogStyler.detectDriveKeyFromLabel(t) != null || t.contains("登录"))
                ) {
                    hasDriveLabel = true
                }
                if (PluginDialogStyler.isDriveStatusToggleLabel(t) ||
                    PluginDialogStyler.isDriveLoginBadgeLabel(t) ||
                    child is Button
                ) {
                    hasStatusOrButton = true
                }
            } else if (child !is ImageView && child.javaClass != View::class.java) {
                return false
            }
        }
        return hasDriveLabel && hasStatusOrButton
    }

    @JvmStatic
    fun shouldPreserveFixedRowChildWidth(
        isImageView: Boolean,
        isButtonOrInput: Boolean,
        isTextView: Boolean,
        isViewGroup: Boolean,
        lpWidthPx: Int,
        maxFixedBadgePx: Int
    ): Boolean {
        if (isImageView) return true
        // Never stretch plain decorative Views (e.g. colored vertical accent bars, dividers,
        // spinners) to 50% width inside horizontal header rows!
        if (!isTextView && !isViewGroup) return true
        if (!isButtonOrInput && lpWidthPx > 0 && lpWidthPx <= maxFixedBadgePx) return true
        return false
    }

    @JvmStatic
    fun shouldPreserveRowWidgetWidth(c: View?, lpWidthPx: Int, maxFixedBadgePx: Int): Boolean {
        if (c == null) return false
        if (PluginDialogStyler.isPluginToggleWidget(c)) return true
        if (c is TextView && c !is EditText) {
            val t = PluginDialogStyler.textOf(c)
            if (PluginDialogStyler.isGenericToggleLabel(t) ||
                PluginDialogStyler.isDriveStatusToggleLabel(t) ||
                PluginDialogStyler.isDriveLoginBadgeLabel(t)
            ) {
                return true
            }
        }
        val isBtnOrInput =
            (c is Button && !PluginDialogStyler.isPluginToggleWidget(c)) || c is EditText
        return shouldPreserveFixedRowChildWidth(
            c is ImageView,
            isBtnOrInput,
            c is TextView,
            c is ViewGroup,
            lpWidthPx,
            maxFixedBadgePx
        )
    }

    @JvmStatic
    fun normalizeHorizontalOverflowRow(a: KinoAppHost, row: LinearLayout, maxInnerW: Int) {
        row.minimumWidth = 0
        row.weightSum = -1f
        row.clipChildren = true
        row.clipToPadding = true
        if (row.paddingLeft > a.dpPx(14f) || row.paddingRight > a.dpPx(14f)) {
            row.setPadding(
                min(row.paddingLeft, a.dpPx(12f)),
                row.paddingTop,
                min(row.paddingRight, a.dpPx(12f)),
                row.paddingBottom
            )
        }
        val rawLp = row.layoutParams
        if (rawLp != null) {
            val parent = row.parent
            val nestedInConstrainedParent =
                parent is HorizontalScrollView ||
                    parent is RelativeLayout ||
                    (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL)
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW
            }
            if (rawLp is ViewGroup.MarginLayoutParams) {
                PluginDialogStyler.applyHorizontalMargins(
                    rawLp,
                    0,
                    max(0, rawLp.topMargin),
                    0,
                    max(0, rawLp.bottomMargin)
                )
            }
            row.layoutParams = rawLp
        }
        val visible = ArrayList<View>(row.childCount)
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c.visibility != View.GONE) visible.add(c)
        }
        if (visible.isEmpty()) return
        if (visible.size == 1) {
            val only = visible[0]
            only.minimumWidth = 0
            val clp = only.layoutParams
            if (clp is LinearLayout.LayoutParams) {
                if (PluginDialogStyler.isPluginToggleWidget(only)) {
                    clp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                    clp.weight = 0f
                    PluginDialogStyler.applyHorizontalMargins(
                        clp,
                        0,
                        max(0, clp.topMargin),
                        0,
                        max(0, clp.bottomMargin)
                    )
                    only.layoutParams = clp
                } else if (clp.width > maxInnerW || (only is ViewGroup && clp.width > 0)) {
                    clp.width = 0
                    clp.weight = 1f
                    PluginDialogStyler.applyHorizontalMargins(
                        clp,
                        0,
                        max(0, clp.topMargin),
                        0,
                        max(0, clp.bottomMargin)
                    )
                    only.layoutParams = clp
                }
            }
            return
        }
        val gap = a.dpPx(8f)
        val maxFixedBadgePx = a.dpPx(64f)
        val isTwoColWithTrailingControl =
            visible.size == 2 &&
                (visible[0] is TextView || visible[0] is ViewGroup) &&
                visible[0] !is EditText &&
                (PluginDialogStyler.isPluginToggleWidget(visible[1]) ||
                    (visible[1] is TextView &&
                        visible[1] !is EditText &&
                        run {
                            val secondText = PluginDialogStyler.textOf(visible[1] as TextView)
                            PluginDialogStyler.isGenericToggleLabel(secondText) ||
                                PluginDialogStyler.isDriveStatusToggleLabel(secondText) ||
                                PluginDialogStyler.isDriveLoginBadgeLabel(secondText) ||
                                (visible[1].layoutParams != null &&
                                    visible[1].layoutParams.width == ViewGroup.LayoutParams.WRAP_CONTENT)
                        }))
        for (i in visible.indices) {
            val c = visible[i]
            c.minimumWidth = 0
            if (abs(c.translationX) > a.dpPx(4f)) c.translationX = 0f
            if (abs(c.translationY) > a.dpPx(4f)) c.translationY = 0f
            val isToggle = PluginDialogStyler.isPluginToggleWidget(c)
            val isBtnOrInput = (c is Button && !isToggle) || c is EditText
            val isShortLabel =
                c is TextView &&
                    !isToggle &&
                    !isBtnOrInput &&
                    PluginDialogStyler.textOf(c).length <= 6 &&
                    c.layoutParams != null &&
                    c.layoutParams.width == ViewGroup.LayoutParams.WRAP_CONTENT
            if (c is TextView && !isToggle) {
                c.minWidth = 0
                if (c.paddingLeft > a.dpPx(18f) || c.paddingRight > a.dpPx(18f)) {
                    c.setPadding(
                        min(c.paddingLeft, a.dpPx(12f)),
                        c.paddingTop,
                        min(c.paddingRight, a.dpPx(12f)),
                        c.paddingBottom
                    )
                }
                if (isBtnOrInput || isShortLabel) {
                    c.setSingleLine(true)
                    c.ellipsize = TextUtils.TruncateAt.END
                }
                c.maxWidth = maxInnerW
            }
            val clp = c.layoutParams
            if (clp is LinearLayout.LayoutParams) {
                if (c !is TextView &&
                    !isToggle &&
                    c !is ViewGroup &&
                    c !is ImageView &&
                    c.background == null &&
                    (clp.width > a.dpPx(24f) || clp.weight > 0f)
                ) {
                    clp.width = 0
                    clp.weight = 1f
                    PluginDialogStyler.applyHorizontalMargins(
                        clp,
                        0,
                        max(0, clp.topMargin),
                        if (i < visible.size - 1) gap else 0,
                        max(0, clp.bottomMargin)
                    )
                    c.layoutParams = clp
                    continue
                }
                if (isTwoColWithTrailingControl) {
                    if (i == 0) {
                        clp.width = 0
                        clp.weight = 1f
                    } else {
                        clp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                        clp.weight = 0f
                        if (c is TextView) {
                            c.maxWidth = maxInnerW / 2
                        }
                    }
                    PluginDialogStyler.applyHorizontalMargins(
                        clp,
                        0,
                        max(0, clp.topMargin),
                        if (i < visible.size - 1) gap else 0,
                        max(0, clp.bottomMargin)
                    )
                    c.layoutParams = clp
                    continue
                }
                val keepFixed =
                    isShortLabel || shouldPreserveRowWidgetWidth(c, clp.width, maxFixedBadgePx)
                if (keepFixed) {
                    clp.weight = 0f
                    if (clp.width > maxInnerW / 2) {
                        clp.width = maxInnerW / 2
                    }
                } else {
                    clp.width = 0
                    clp.weight = 1f
                }
                PluginDialogStyler.applyHorizontalMargins(
                    clp,
                    0,
                    max(0, clp.topMargin),
                    if (i < visible.size - 1) gap else 0,
                    max(0, clp.bottomMargin)
                )
                c.layoutParams = clp
            }
        }
    }

    @JvmStatic
    fun isPluginHorizontalButtonBar(row: LinearLayout): Boolean {
        if (row.orientation != LinearLayout.HORIZONTAL) return false
        val n = row.childCount
        if (n == 0 || n > 12) return false
        var btnCount = 0
        for (i in 0 until n) {
            val c = row.getChildAt(i)
            val id = c.id
            if (id == android.R.id.button1 ||
                id == android.R.id.button2 ||
                id == android.R.id.button3
            ) {
                return false
            }
            if (PluginDialogStyler.isPluginToggleWidget(c)) {
                return false
            }
            if (c is Button) {
                btnCount++
            } else if (c.visibility == View.VISIBLE &&
                (c is TextView || c is ViewGroup || c is ImageView || c is EditText)
            ) {
                return false
            }
        }
        return btnCount >= 1
    }

    @JvmStatic
    fun stylePluginHorizontalButtonBar(a: KinoAppHost, row: LinearLayout, maxInnerW: Int) {
        PluginDialogStyler.STYLED_BUTTON_ROWS.add(row)
        row.setBackgroundColor(Color.TRANSPARENT)
        row.minimumWidth = 0
        row.weightSum = -1f
        row.setPadding(0, a.dpPx(6f), 0, a.dpPx(2f))
        val rawLp = row.layoutParams
        if (rawLp != null) {
            val parent = row.parent
            val nestedInConstrainedParent =
                parent is HorizontalScrollView ||
                    parent is RelativeLayout ||
                    (parent is LinearLayout && parent.orientation == LinearLayout.HORIZONTAL)
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW
            }
            if (rawLp is ViewGroup.MarginLayoutParams) {
                PluginDialogStyler.applyHorizontalMargins(rawLp, 0, 0, 0, 0)
            }
            row.layoutParams = rawLp
        }

        val buttons = ArrayList<Button>()
        for (i in 0 until row.childCount) {
            val c = row.getChildAt(i)
            if (c is Button &&
                !PluginDialogStyler.isPluginToggleWidget(c) &&
                c.visibility != View.GONE
            ) {
                buttons.add(c)
            } else if (!PluginDialogStyler.isPluginToggleWidget(c) && c !is Button) {
                // Collapse fixed-width spacers that push trailing buttons off screen
                val slp = c.layoutParams
                if (slp is LinearLayout.LayoutParams) {
                    slp.width = 0
                    slp.weight = 0f
                    PluginDialogStyler.applyHorizontalMargins(slp, 0, 0, 0, 0)
                    c.layoutParams = slp
                    c.visibility = View.GONE
                }
            }
        }

        val btnH = a.dpPx(if (a.isTvMode()) 40f else 38f)
        if (buttons.size == 1) {
            val only = buttons[0]
            row.gravity = Gravity.END or Gravity.CENTER_VERTICAL
            only.minWidth = 0
            only.minimumWidth = 0
            only.maxWidth = maxInnerW
            only.minHeight = a.dpPx(36f)
            only.minimumHeight = a.dpPx(36f)
            val blp = only.layoutParams
            if (blp is LinearLayout.LayoutParams) {
                blp.width = ViewGroup.LayoutParams.WRAP_CONTENT
                blp.height = a.dpPx(36f)
                blp.weight = 0f
                PluginDialogStyler.applyHorizontalMargins(blp, 0, 0, 0, 0)
                only.layoutParams = blp
            }
            only.setPadding(a.dpPx(18f), 0, a.dpPx(18f), 0)
            PluginDialogStyler.applyIosActionCapsuleStyle(a, only, false)
        } else if (buttons.size > 4) {
            // Too many buttons for a single horizontal row on TV: stack cleanly vertically!
            row.orientation = LinearLayout.VERTICAL
            row.gravity = Gravity.CENTER_HORIZONTAL
            val vGap = a.dpPx(6f)
            for (i in buttons.indices) {
                val b = buttons[i]
                b.minWidth = 0
                b.minimumWidth = 0
                b.maxWidth = maxInnerW
                b.minHeight = btnH
                b.minimumHeight = btnH
                val blp = b.layoutParams
                if (blp is LinearLayout.LayoutParams) {
                    blp.width = ViewGroup.LayoutParams.MATCH_PARENT
                    blp.height = btnH
                    blp.weight = 0f
                    PluginDialogStyler.applyHorizontalMargins(
                        blp,
                        0,
                        0,
                        0,
                        if (i < buttons.size - 1) vGap else 0
                    )
                    b.layoutParams = blp
                }
                b.setPadding(a.dpPx(12f), 0, a.dpPx(12f), 0)
                PluginDialogStyler.applyIosActionCapsuleStyle(
                    a,
                    b,
                    i == 0 && !isCancelLabel(PluginDialogStyler.textOf(b))
                )
            }
        } else if (buttons.size > 1) {
            row.gravity = Gravity.CENTER_VERTICAL
            row.weightSum = buttons.size.toFloat()
            val gap = a.dpPx(if (a.isTvMode()) 10f else 8f)
            for (i in buttons.indices) {
                val b = buttons[i]
                b.minWidth = 0
                b.minimumWidth = 0
                b.maxWidth = maxInnerW
                b.minHeight = btnH
                b.minimumHeight = btnH
                val blp = b.layoutParams
                if (blp is LinearLayout.LayoutParams) {
                    blp.width = 0
                    blp.height = btnH
                    blp.weight = 1f
                    PluginDialogStyler.applyHorizontalMargins(
                        blp,
                        0,
                        0,
                        if (i < buttons.size - 1) gap else 0,
                        0
                    )
                    b.layoutParams = blp
                }
                b.setPadding(a.dpPx(10f), 0, a.dpPx(10f), 0)
                PluginDialogStyler.applyIosActionCapsuleStyle(
                    a,
                    b,
                    i == 0 && !isCancelLabel(PluginDialogStyler.textOf(b))
                )
            }
        }
    }

    @JvmStatic
    fun isCancelLabel(text: String?): Boolean =
        text != null && (text.contains("取消") || text.contains("关闭") || text.contains("返回"))

    @JvmStatic
    fun styleSpiderDriveRow(a: KinoAppHost, row: LinearLayout) {
        var accountBtn: TextView? = null
        var statusBtn: TextView? = null
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child !is TextView) {
                if (child !is ImageView) {
                    child.visibility = View.GONE
                    val slp = child.layoutParams
                    if (slp is LinearLayout.LayoutParams) {
                        slp.width = 0
                        slp.weight = 0f
                        child.layoutParams = slp
                    }
                }
                continue
            }
            val label = PluginDialogStyler.textOf(child)
            if (PluginDialogStyler.isDriveStatusToggleLabel(label) ||
                PluginDialogStyler.isDriveLoginBadgeLabel(label)
            ) {
                if (statusBtn == null) statusBtn = child
            } else if (PluginDialogStyler.detectDriveKeyFromLabel(label) != null || accountBtn == null) {
                accountBtn = child
            }
        }
        val acct = accountBtn ?: return
        val accountLabel = PluginDialogStyler.textOf(acct)
        val statusLabel = if (statusBtn == null) "" else PluginDialogStyler.textOf(statusBtn)
        AccountPanel.recordObservedSpiderRow(a, accountLabel, statusLabel)

        val loggedIn =
            accountLabel.contains("已登录") ||
                accountLabel.contains("已绑定") ||
                accountLabel.contains("已配置") ||
                statusLabel.contains("已登录") ||
                statusLabel.contains("已绑定") ||
                statusLabel.contains("已配置")
        val enabled = statusLabel.contains("启用中") || statusLabel.contains("已启用")
        val rowClickableOnly =
            a.isTvMode() &&
                (row.hasOnClickListeners() || row.isClickable) &&
                !acct.hasOnClickListeners() &&
                (statusBtn == null || !statusBtn.hasOnClickListeners())

        val firstPass = PluginDialogStyler.STYLED_DRIVE_ROWS.add(row)
        val rowStateKey =
            (if (rowClickableOnly) "rowfocus:" else "row:") + accountLabel + "|" + statusLabel
        val existingRowBg = row.background
        if (!PluginDialogStyler.hasAppliedKey(existingRowBg, rowStateKey)) {
            if (rowClickableOnly) {
                row.background =
                    PluginDialogStyler.buildStatefulPill(
                        a,
                        rowStateKey,
                        a.dpPx(16f),
                        if (loggedIn) 0xcc202d26.toInt() else 0xc4262832.toInt(),
                        if (loggedIn) 0x60FFFFFF else 0x26ffffff,
                        0.8f,
                        if (loggedIn) 0xe0283d32.toInt() else 0xe0353a4a.toInt(),
                        0xffffffff.toInt()
                    )
            } else {
                // Match iOS _buildDriveTile obsidian-slate gradient (#2E2E36 -> #1E1E24)
                val rowCard =
                    PluginDialogStyler.StyledSpiderButtonBg(
                        rowStateKey,
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(0xc42e2e36.toInt(), 0xc41e1e24.toInt())
                    )
                rowCard.cornerRadius = a.dpPx(16f).toFloat()
                rowCard.setStroke(
                    max(1, a.dpPx(0.8f)),
                    if (loggedIn && enabled) 0x7AFFFFFF else if (loggedIn) 0x48FFFFFF else 0x24ffffff
                )
                row.background = rowCard
            }
        }

        if (firstPass) {
            row.gravity = Gravity.CENTER_VERTICAL
            row.minimumWidth = 0
            row.weightSum = -1f
            val tv = a.isTvMode()
            row.setPadding(a.dpPx(12f), a.dpPx(8f), a.dpPx(10f), a.dpPx(8f))

            val rawLp = row.layoutParams
            if (rawLp != null) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT
                if (rawLp is ViewGroup.MarginLayoutParams) {
                    PluginDialogStyler.applyHorizontalMargins(rawLp, 0, 0, 0, a.dpPx(9f))
                }
                row.layoutParams = rawLp
            }

            acct.minWidth = 0
            acct.minimumWidth = 0
            acct.minHeight = 0
            acct.minimumHeight = 0
            if (abs(acct.translationX) > a.dpPx(4f)) acct.translationX = 0f
            val leftLp = acct.layoutParams
            if (leftLp is LinearLayout.LayoutParams) {
                leftLp.width = 0
                leftLp.weight = 1f
                leftLp.height = a.dpPx(if (tv) 42f else 38f)
                PluginDialogStyler.applyHorizontalMargins(
                    leftLp,
                    0,
                    0,
                    if (statusBtn != null) a.dpPx(10f) else 0,
                    0
                )
                acct.layoutParams = leftLp
            }
            acct.setPadding(a.dpPx(12f), 0, a.dpPx(10f), 0)

            if (statusBtn != null) {
                statusBtn.minWidth = 0
                statusBtn.minimumWidth = 0
                statusBtn.minHeight = 0
                statusBtn.minimumHeight = 0
                if (abs(statusBtn.translationX) > a.dpPx(4f)) statusBtn.translationX = 0f
                val rightLp = statusBtn.layoutParams
                if (rightLp is LinearLayout.LayoutParams) {
                    rightLp.width = a.dpPx(if (tv) 88f else 74f)
                    rightLp.weight = 0f
                    rightLp.height = a.dpPx(if (tv) 34f else 32f)
                    PluginDialogStyler.applyHorizontalMargins(rightLp, 0, 0, 0, 0)
                    statusBtn.layoutParams = rightLp
                }
                statusBtn.setPadding(a.dpPx(8f), 0, a.dpPx(8f), 0)
            }

            if (tv) {
                if (rowClickableOnly) {
                    row.isFocusable = true
                    row.isFocusableInTouchMode = false
                    row.isClickable = true
                    row.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                } else {
                    if (acct.hasOnClickListeners() || acct.isClickable || acct is Button) {
                        acct.isFocusable = true
                        acct.isFocusableInTouchMode = false
                    }
                    if (statusBtn != null &&
                        (statusBtn.hasOnClickListeners() || statusBtn.isClickable || statusBtn is Button)
                    ) {
                        statusBtn.isFocusable = true
                        statusBtn.isFocusableInTouchMode = false
                        if (!acct.hasOnClickListeners() &&
                            PluginDialogStyler.isDriveLoginBadgeLabel(statusLabel)
                        ) {
                            val targetStatus = statusBtn
                            acct.isClickable = true
                            acct.isFocusable = true
                            acct.isFocusableInTouchMode = false
                            acct.setOnClickListener { targetStatus.performClick() }
                        }
                    }
                }
            }
        }

        PluginDialogStyler.applySpiderDriveAccountButton(a, acct, !rowClickableOnly)
        if (statusBtn != null) PluginDialogStyler.applySpiderDriveStatusPill(a, statusBtn)
    }
}
