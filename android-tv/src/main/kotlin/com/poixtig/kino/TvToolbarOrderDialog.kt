// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.min

/**
 * TV player toolbar button ordering and visibility customizer dialog extracted from
 * [SettingsScreen].
 */
internal object TvToolbarOrderDialog {

    @JvmStatic
    fun showTvToolbarOrderDialog(a: MainActivity) {
        AppDialog.Builder(a)
            .setTitle("播放工具栏排列")
            .setItems(arrayOf("点播工具栏", "直播工具栏")) { _, which ->
                showTvToolbarOrderDialogInternal(a, false, which == 1, null, null)
            }
            .show()
    }

    @JvmStatic
    fun showTvToolbarOrderDialogForPlayer(
        a: MainActivity,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        showTvToolbarOrderDialogInternal(a, true, a.isLive(), onApplied, onBackToMore)
    }

    private fun showTvToolbarOrderDialogInternal(
        a: MainActivity,
        fromPlayer: Boolean,
        live: Boolean,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        val prefs = a.prefs ?: return
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposePlaybackToolModals.showToolbarOrder(a, live, onApplied, onBackToMore)
            return
        }
        val modernStyle = prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0
        val reducedTrans = prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val orderKey = if (live) Prefs.TV_LIVE_TOOLBAR_ORDER else Prefs.TV_PLAYER_TOOLBAR_ORDER
        val initialSaved = TvPlayerToolbarOrder.saved(prefs, live)
        val order: MutableList<String> =
            TvPlayerToolbarOrder.resolveOrder(initialSaved, modernStyle, live)
        if (order.isEmpty()) return

        val returnFocus = a.currentFocus
        var grabbedKey: String? = null
        var focusedSlot = 0
        var changed = false

        val dialog = TvRemoteDialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val panel = a.vertical()
        panel.tag = "tv-toolbar-order-dialog"
        panel.clipChildren = false
        panel.clipToPadding = false
        panel.setPadding(a.dp(24f), a.dp(20f), a.dp(24f), a.dp(18f))
        panel.background = TvGlassTier.createLiquidPanel(a, a.dp(24f).toFloat(), TvGlassTier.currentTier(a))

        val titleRow = a.row()
        titleRow.gravity = Gravity.CENTER_VERTICAL
        val titleView = a.text("播放工具条按钮排列", 20f, MainActivity.WHITE)
        titleView.setTypeface(null, Typeface.BOLD)
        titleRow.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))
        val stylePill = a.text(
            if (modernStyle) "极简无框影院" else "专业双层无大框仪表面板",
            11.5f,
            TvDesignTokens.TEXT_PRIMARY,
        )
        stylePill.setTypeface(null, Typeface.BOLD)
        stylePill.setPadding(a.dp(10f), a.dp(4f), a.dp(10f), a.dp(4f))
        stylePill.background = TvSurface.rounded(
            TvDesignTokens.SURFACE_GLASS_MID,
            a.dp(999f).toFloat(),
            TvDesignTokens.STROKE_HAIRLINE,
            a.dp(1f),
        )
        titleRow.addView(stylePill, LinearLayout.LayoutParams(-2, -2))
        panel.addView(titleRow, LinearLayout.LayoutParams(-1, -2))

        val subtitle = a.text(
            "◀ ▶ 直接左移/右移 · 确认键抓起调序 · 下方可增减按钮或恢复默认",
            12.5f,
            0xb2ebebf5.toInt(),
        )
        subtitle.setPadding(0, a.dp(5f), 0, a.dp(12f))
        panel.addView(subtitle, LinearLayout.LayoutParams(-1, -2))

        val previewBox = a.vertical()
        previewBox.setPadding(a.dp(12f), a.dp(9f), a.dp(12f), a.dp(10f))
        previewBox.background = TvSurface.rounded(
            TvDesignTokens.SURFACE_GLASS_LOW,
            a.dp(14f).toFloat(),
            TvDesignTokens.STROKE_HAIRLINE,
            a.dp(1f),
        )
        val previewHeading = a.text("实时预览（从左到右）", 11f, 0x99ebebf5.toInt())
        previewHeading.setPadding(a.dp(2f), 0, 0, a.dp(7f))
        previewBox.addView(previewHeading)

        val previewScroller = HorizontalScrollView(a)
        previewScroller.isHorizontalScrollBarEnabled = false
        previewScroller.isFocusable = false
        previewScroller.isFillViewport = true
        val previewStrip = a.row()
        previewStrip.tag = "tv-toolbar-order-preview"
        previewStrip.gravity = Gravity.CENTER_VERTICAL
        previewScroller.addView(previewStrip, FrameLayout.LayoutParams(-2, -2))
        previewBox.addView(previewScroller, LinearLayout.LayoutParams(-1, -2))
        val prevBoxLp = LinearLayout.LayoutParams(-1, -2)
        prevBoxLp.bottomMargin = a.dp(12f)
        panel.addView(previewBox, prevBoxLp)

        val listContainer = a.vertical()
        listContainer.clipChildren = false
        listContainer.clipToPadding = false
        listContainer.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(4f))

        val rowViews = ArrayList<LinearLayout>()
        val indexBadges = ArrayList<TextView>()
        val nameViews = ArrayList<TextView>()
        val hintViews = ArrayList<TextView>()
        val previewChips = ArrayList<TextView>()

        val persistOrder = {
            val existing = TvPlayerToolbarOrder.saved(prefs, live)
            val merged = TvPlayerToolbarOrder.mergeEditedOrder(existing, order, modernStyle)
            val edit = prefs.edit()
            if (!live && !prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER)) {
                edit.putString(Prefs.TV_LIVE_TOOLBAR_ORDER, existing)
            }
            edit.putString(orderKey, merged).apply()
            changed = true
        }

        val footerBtnRefs = arrayOfNulls<Button>(3)

        val syncAll = {
            val n = order.size
            var focusedRowIdx = -1
            var i = 0
            while (i < n && i < rowViews.size) {
                val key = order[i]
                val grabbed = key == grabbedKey
                val rowView = rowViews[i]
                val badgeView = indexBadges[i]
                val nameView = nameViews[i]
                val hintView = hintViews[i]
                val chipView = previewChips[i]
                val focused = rowView.hasFocus()
                if (focused) focusedRowIdx = i

                rowView.tag = "toolbar-order-row:$key"
                badgeView.text = (i + 1).toString()
                nameView.text = TvPlayerToolbarOrder.settingsLabel(key)
                hintView.text =
                    KinoToolbarOrderDialogUiSupport.buildRowHint(i, n, focused, grabbed)
                KinoToolbarOrderDialogUiSupport.styleRowAndChip(
                    a,
                    rowView,
                    badgeView,
                    nameView,
                    hintView,
                    chipView,
                    i,
                    key,
                    focused,
                    grabbed,
                    reducedTrans,
                )
                i++
            }
            if (previewChips.isNotEmpty()) {
                val activeIdx = if (focusedRowIdx >= 0) {
                    focusedRowIdx
                } else {
                    max(0, min(previewChips.size - 1, focusedSlot))
                }
                val activeChip = previewChips[activeIdx]
                previewScroller.post {
                    val chipCenter = activeChip.left + activeChip.width / 2
                    val targetScroll = max(0, chipCenter - previewScroller.width / 2)
                    previewScroller.smoothScrollTo(targetScroll, 0)
                }
            }
        }

        val rebuildSlots = {
            previewStrip.removeAllViews()
            listContainer.removeAllViews()
            rowViews.clear()
            indexBadges.clear()
            nameViews.clear()
            hintViews.clear()
            previewChips.clear()
            val n = order.size
            for (i in 0 until n) {
                val chip = a.text("", 11.5f, 0xdcebebf5.toInt())
                chip.setSingleLine(true)
                chip.includeFontPadding = false
                chip.gravity = Gravity.CENTER
                chip.setPadding(a.dp(9f), a.dp(5f), a.dp(9f), a.dp(5f))
                val clp = LinearLayout.LayoutParams(-2, -2)
                if (i > 0) clp.leftMargin = a.dp(6f)
                previewStrip.addView(chip, clp)
                previewChips.add(chip)
            }
            for (i in 0 until n) {
                val slot = i
                val row = a.row()
                row.gravity = Gravity.CENTER_VERTICAL
                row.setPadding(a.dp(14f), a.dp(9f), a.dp(14f), a.dp(9f))
                row.id = UiCompat.generateViewId()
                row.isFocusable = true
                row.isFocusableInTouchMode = true
                row.isClickable = true
                UiCompat.setDefaultFocusHighlightEnabled(row, false)

                val badge = a.text((i + 1).toString(), 12.5f, 0xdcebebf5.toInt())
                badge.setTypeface(null, Typeface.BOLD)
                badge.gravity = Gravity.CENTER
                badge.includeFontPadding = false
                val bLp = LinearLayout.LayoutParams(a.dp(26f), a.dp(26f))
                bLp.rightMargin = a.dp(12f)
                row.addView(badge, bLp)

                val name = a.text("", 15f, MainActivity.WHITE)
                name.setTypeface(null, Typeface.BOLD)
                name.setSingleLine(true)
                name.ellipsize = TextUtils.TruncateAt.END
                row.addView(name, LinearLayout.LayoutParams(0, -2, 1f))

                val hint = a.text("", 12f, 0x99ebebf5.toInt())
                hint.setSingleLine(true)
                hint.setPadding(a.dp(10f), 0, 0, 0)
                row.addView(hint, LinearLayout.LayoutParams(-2, -2))

                rowViews.add(row)
                indexBadges.add(badge)
                nameViews.add(name)
                hintViews.add(hint)

                row.setOnFocusChangeListener { _, focused ->
                    if (focused) focusedSlot = slot
                    syncAll()
                }
                row.setOnClickListener {
                    if (slot >= order.size) return@setOnClickListener
                    val key = order[slot]
                    grabbedKey = if (key == grabbedKey) null else key
                    syncAll()
                }
                row.setOnKeyListener { _, keyCode, event ->
                    if (slot >= order.size) return@setOnKeyListener false
                    val down = event.action == KeyEvent.ACTION_DOWN
                    val isGrabbed = order[slot] == grabbedKey
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                        (isGrabbed && keyCode == KeyEvent.KEYCODE_DPAD_UP)
                    ) {
                        if (down && TvPlayerToolbarOrder.moveItem(order, slot, -1)) {
                            persistOrder()
                            val prev = slot - 1
                            if (prev in 0 until rowViews.size) {
                                focusedSlot = prev
                                rowViews[prev].requestFocus()
                            }
                            syncAll()
                        }
                        return@setOnKeyListener true
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                        (isGrabbed && keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
                    ) {
                        if (down && TvPlayerToolbarOrder.moveItem(order, slot, 1)) {
                            persistOrder()
                            val next = slot + 1
                            if (next in 0 until rowViews.size) {
                                focusedSlot = next
                                rowViews[next].requestFocus()
                            }
                            syncAll()
                        }
                        return@setOnKeyListener true
                    }
                    false
                }

                val rLp = LinearLayout.LayoutParams(-1, a.dp(46f))
                rLp.bottomMargin = a.dp(6f)
                listContainer.addView(row, rLp)
            }
            val doneRef = footerBtnRefs[2]
            for (i in rowViews.indices) {
                rowViews[i].nextFocusUpId =
                    if (i == 0) rowViews[0].id else rowViews[i - 1].id
                rowViews[i].nextFocusDownId = if (i == rowViews.size - 1) {
                    doneRef?.id ?: rowViews[i].id
                } else {
                    rowViews[i + 1].id
                }
            }
            if (rowViews.isNotEmpty()) {
                val lastId = rowViews[rowViews.size - 1].id
                for (fb in footerBtnRefs) {
                    fb?.nextFocusUpId = lastId
                }
            }
            syncAll()
        }

        val footer = a.row()
        footer.gravity = Gravity.CENTER_VERTICAL
        footer.clipChildren = false
        footer.clipToPadding = false

        val toggleActionsBtn = a.navButton("增减按钮", "toolbar-order-toggle-actions") {
            grabbedKey = null
            val pool = TvPlayerToolbarOrder.editableKeys(modernStyle, live)
            val choices = a.vertical()
            for (chosen in pool) {
                val choice = a.navButton("", "toolbar-choice-$chosen") {}
                val update = {
                    val prefix = if (order.contains(chosen)) "已显示 · " else "添加 · "
                    choice.text = prefix + TvPlayerToolbarOrder.settingsLabel(chosen)
                }
                update()
                choices.addView(choice)
                choice.setOnClickListener {
                    if (order.contains(chosen)) {
                        if (order.size <= 2) {
                            a.toast("主栏至少需保留 2 个按钮")
                            return@setOnClickListener
                        }
                        order.remove(chosen)
                    } else {
                        if (order.size >= TvPlayerToolbarOrder.MAX_CUSTOM_TOOLBAR_ITEMS) {
                            a.toast("主栏最多显示 12 个按钮，请先移除不常用项")
                            return@setOnClickListener
                        }
                        val moreIdx = order.indexOf(TvPlayerToolbarOrder.KEY_MORE)
                        if (moreIdx >= 0) order.add(moreIdx, chosen)
                        else order.add(chosen)
                    }
                    persistOrder()
                    focusedSlot = min(focusedSlot, max(0, order.size - 1))
                    rebuildSlots()
                    update()
                }
            }
            AppDialog.Builder(a)
                .setTitle("添加或移除主栏按钮")
                .setView(choices)
                .setPositiveButton("完成", null)
                .show()
        }
        val resetBtn = a.navButton("恢复默认顺序", "toolbar-order-reset") {
            grabbedKey = null
            order.clear()
            order.addAll(TvPlayerToolbarOrder.resolveOrder("", modernStyle, live))
            val edit = prefs.edit()
            if (!live && !prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER)) {
                edit.putString(
                    Prefs.TV_LIVE_TOOLBAR_ORDER,
                    TvPlayerToolbarOrder.saved(prefs, false),
                )
            }
            edit.putString(orderKey, "").apply()
            changed = true
            focusedSlot = 0
            rebuildSlots()
            if (rowViews.isNotEmpty()) rowViews[0].requestFocus()
            a.toast("已恢复新版默认按钮顺序")
        }
        val doneBtn = a.navButton("完成", "toolbar-order-done") { dialog.dismiss() }

        footerBtnRefs[0] = toggleActionsBtn
        footerBtnRefs[1] = resetBtn
        footerBtnRefs[2] = doneBtn

        for (fb in footerBtnRefs) {
            if (fb == null) continue
            fb.id = UiCompat.generateViewId()
            UiCompat.setDefaultFocusHighlightEnabled(fb, false)
            fb.setOnFocusChangeListener { _, focused ->
                if (focused && grabbedKey != null) {
                    grabbedKey = null
                    syncAll()
                }
                KinoToolbarOrderDialogUiSupport.styleFooterButton(a, fb, focused)
            }
        }
        toggleActionsBtn.nextFocusDownId = toggleActionsBtn.id
        toggleActionsBtn.nextFocusLeftId = doneBtn.id
        toggleActionsBtn.nextFocusRightId = resetBtn.id
        resetBtn.nextFocusDownId = resetBtn.id
        resetBtn.nextFocusLeftId = toggleActionsBtn.id
        resetBtn.nextFocusRightId = doneBtn.id
        doneBtn.nextFocusDownId = doneBtn.id
        doneBtn.nextFocusLeftId = resetBtn.id
        doneBtn.nextFocusRightId = toggleActionsBtn.id

        val tLp = LinearLayout.LayoutParams(0, a.dp(42f), 1f)
        tLp.rightMargin = a.dp(8f)
        footer.addView(toggleActionsBtn, tLp)
        val resetLp = LinearLayout.LayoutParams(0, a.dp(42f), 1f)
        resetLp.rightMargin = a.dp(8f)
        footer.addView(resetBtn, resetLp)
        footer.addView(doneBtn, LinearLayout.LayoutParams(0, a.dp(42f), 1f))

        val scroller = TvScrollView(a)
        scroller.setFocusFrameEnabled(false)
        scroller.isVerticalScrollBarEnabled = false
        scroller.addView(listContainer, FrameLayout.LayoutParams(-1, -2))

        val viewport = KinoToolbarOrderDialogUiSupport.createClippedViewport(a, scroller)

        val screenW = if (a.root != null && a.root!!.width > 0) a.root!!.width else a.windowWidth()
        val screenH = if (a.root != null && a.root!!.height > 0) a.root!!.height else a.windowHeight()
        val width = min(a.dp(720f), max(a.dp(240f), screenW - a.dp(48f)))
        val naturalListH = max(order.size, 6) * a.dp(52f) + a.dp(8f)
        val defaultViewportH = a.dp(260f)
        panel.addView(viewport, LinearLayout.LayoutParams(-1, defaultViewportH))
        a.gap(panel, 12)
        panel.addView(footer, LinearLayout.LayoutParams(-1, -2))

        rebuildSlots()
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val chromeH = max(0, panel.measuredHeight - defaultViewportH)
        val outerMarginY = a.dp(44f)
        val maxDialogH = max(a.dp(160f), screenH - outerMarginY)
        val maxListH = AppDialog.computeMaxContentHeight(screenH, chromeH, outerMarginY, a.dp(110f))
        val needOuterScroll = maxListH < a.dp(96f)
        val resolvedListH = if (needOuterScroll) {
            min(naturalListH, a.dp(200f))
        } else {
            max(a.dp(72f), min(naturalListH, maxListH))
        }
        viewport.layoutParams = LinearLayout.LayoutParams(-1, resolvedListH)

        dialog.setOnKeyListener { _, keyCode, event ->
            if (grabbedKey != null &&
                (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE)
            ) {
                if (event.action == KeyEvent.ACTION_UP) {
                    grabbedKey = null
                    syncAll()
                }
                return@setOnKeyListener true
            }
            false
        }

        dialog.setOnDismissListener {
            if (fromPlayer) {
                if (changed && onApplied != null) {
                    onApplied.run()
                } else {
                    onBackToMore?.run()
                }
                return@setOnDismissListener
            }
            if (changed) {
                a.current?.focus = "setting-${Prefs.TV_PLAYER_TOOLBAR_ORDER}"
                a.refresh()
            } else if (returnFocus != null && UiCompat.isAttached(returnFocus)) {
                returnFocus.requestFocus()
            }
        }

        if (needOuterScroll) {
            val outer = TvScrollView(a)
            outer.isVerticalScrollBarEnabled = false
            outer.addView(panel, FrameLayout.LayoutParams(width, -2))
            dialog.setContentView(outer, ViewGroup.LayoutParams(width, maxDialogH))
        } else {
            dialog.setContentView(panel)
        }
        dialog.show()
        KinoToolbarOrderDialogUiSupport.applyDialogWindowChrome(
            dialog,
            width,
            maxDialogH,
            needOuterScroll,
        )
        if (rowViews.isNotEmpty()) {
            rowViews[0].requestFocus()
            rowViews[0].post {
                if (rowViews.isNotEmpty()) rowViews[0].requestFocus()
            }
        }
    }
}
