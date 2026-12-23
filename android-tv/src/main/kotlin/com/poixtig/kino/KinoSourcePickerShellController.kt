// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Rect
import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button

/**
 * Lightweight pill button factory, cached [SourcePicker.PickerShell] sizing/reuse,
 * and unified source picker dialog presentation extracted from [SourcePicker].
 */
internal object KinoSourcePickerShellController {

    private fun round3(v: Double): Double = Math.round(v * 1000.0) / 1000.0

    @JvmStatic
    fun createLightweightPillButton(
        a: MainActivity,
        label: String?,
        tag: String?,
        textSp: Float,
        bold: Boolean,
        padHDp: Int,
        padVDp: Int,
        minHeightDp: Int
    ): Button {
        val b = Button(a)
        b.text = label
        b.tag = tag
        b.textSize = textSp
        if (bold) b.setTypeface(null, Typeface.BOLD)
        b.setTextColor(MainActivity.WHITE)
        b.isAllCaps = false
        b.setSingleLine(true)
        b.gravity = Gravity.CENTER
        b.includeFontPadding = false
        b.stateListAnimator = null
        b.outlineProvider = null
        b.minWidth = 0
        b.minimumWidth = 0
        val minH = a.dp(minHeightDp.toFloat())
        b.minHeight = minH
        b.minimumHeight = minH
        val padH = a.dp(padHDp.toFloat())
        val padV = a.dp(padVDp.toFloat())
        b.setPadding(padH, padV, padH, padV)
        b.background = SourcePicker.makeCardDrawable(a, 0x26ffffff, 0, 0, if (bold) 12 else 10)
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = a.isTvDevice()
        return b
    }

    @JvmStatic
    fun ensureCachedShellForActivity(a: MainActivity): SourcePicker.PickerShell {
        val tv = a.isTvDevice()
        val density = Math.max(1f, a.resources.displayMetrics.density)
        val fontScale = Math.max(1f, a.resources.configuration.fontScale)
        val visRect = Rect()
        val decor = a.window?.decorView
        decor?.getWindowVisibleDisplayFrame(visRect)
        val screenW =
            if (visRect.width() > 0) {
                Math.min(a.windowWidth(), visRect.width())
            } else if (a.root != null && a.root!!.width > 0) {
                a.root!!.width
            } else {
                a.windowWidth()
            }
        val screenH =
            if (visRect.height() > 0) {
                Math.min(a.windowHeight(), visRect.height())
            } else if (a.root != null && a.root!!.height > 0) {
                a.root!!.height
            } else {
                a.windowHeight()
            }
        val marginH = Math.min(a.dp(if (tv) 48f else 20f), Math.max(0, screenW / 14))
        val panelWidth = Math.min(a.dp(if (tv) 800f else 560f), Math.max(1, screenW - marginH))
        val maxDialogH = Math.max(a.dp(220f), screenH - Math.min(a.dp(40f), screenH / 12))
        val padH = Math.min(a.dp(if (tv) 22f else 16f), Math.max(a.dp(10f), panelWidth / 16))
        val padTop = a.dp(if (tv) 16f else 14f)
        val padBottom = a.dp(if (tv) 14f else 12f)
        val innerWidth = Math.max(a.dp(180f), panelWidth - padH * 2)
        val columns = SourcePicker.computePickerColumns(innerWidth, density, fontScale, tv)
        val cardGap = a.dp(if (tv) 6f else 4f)

        var shell = SourcePicker.cachedPickerShell
        if (shell != null && shell.matches(a, panelWidth, maxDialogH, columns, fontScale, tv)) {
            return shell
        }
        if (shell != null) SourcePicker.clearCachedShell(null)
        shell = SourcePicker.PickerShell(
            a,
            panelWidth,
            maxDialogH,
            columns,
            fontScale,
            tv,
            padH,
            padTop,
            padBottom,
            innerWidth,
            cardGap
        )
        SourcePicker.cachedPickerShell = shell
        return shell
    }

    @JvmStatic
    fun showUnified(
        a: MainActivity?,
        requestedGroup: String?,
        initialTab: Int,
        origin: SourcePicker.Origin?
    ) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val tEnterNs = SystemClock.elapsedRealtimeNanos()
        val prof = SourcePicker.OpenProfile()
        prof.enterNs = tEnterNs
        SourcePicker.lastOpenProfile = prof

        if (a.sourceDialog != null && a.sourceDialog!!.isShowing) {
            try {
                a.sourceDialog!!.dismiss()
            } catch (_: Throwable) {
            }
        }

        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeSourcePickerModal.show(
                a,
                requestedGroup,
                origin,
            )
            return
        }

        val prevShell = SourcePicker.cachedPickerShell
        val shell = ensureCachedShellForActivity(a)
        val reused = prevShell != null && prevShell === shell
        prof.shellReused = reused
        val tViewsBuiltNs = SystemClock.elapsedRealtimeNanos()
        prof.dialogAndViewsMs = round3((tViewsBuiltNs - tEnterNs) / 1e6)

        shell.cancelPendingPrewarm()
        shell.activeProfile = prof
        shell.drawRecorded = false
        shell.handingOff = false
        shell.defaultFocusQrOnShow = SourcePicker.shouldDefaultFocusQrConsole(shell.tv)
        shell.skipSubsAutoFocusOnce = shell.defaultFocusQrOnShow
        shell.origin = origin
        shell.currentTab = initialTab
        shell.activeGroup = requestedGroup ?: "全部"
        shell.lastFocusedSiteKey = a.prefs?.getString(Prefs.SELECTED_SITE, "") ?: ""
        a.sourceDialog = shell.dialog
        a.activePickerOrigin = origin

        val tBindStartNs = SystemClock.elapsedRealtimeNanos()
        shell.bindLinesTab.run()
        val startLines = shell.currentTab == SourcePicker.TAB_LINES
        val wantLinesVis = if (startLines) View.VISIBLE else View.INVISIBLE
        if (shell.linesPane.visibility != wantLinesVis) {
            shell.linesPane.visibility = wantLinesVis
        }
        shell.linesPane.descendantFocusability =
            if (startLines) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
        val wantSubsVis = if (startLines) View.INVISIBLE else View.VISIBLE
        if (shell.subsPane.visibility != wantSubsVis) {
            shell.subsPane.visibility = wantSubsVis
        }
        shell.subsPane.descendantFocusability =
            if (startLines) ViewGroup.FOCUS_BLOCK_DESCENDANTS else ViewGroup.FOCUS_AFTER_DESCENDANTS
        val nextManageText = if (startLines) "管理订阅源" else "返回选线路"
        if (nextManageText != shell.lastManageBtnText) {
            shell.lastManageBtnText = nextManageText
            shell.btnManageSubs.text = nextManageText
        }
        if (shell.lastStyledTab != shell.currentTab) {
            shell.lastStyledTab = shell.currentTab
            shell.refreshTabStyles.run()
        }
        val tBindEndNs = SystemClock.elapsedRealtimeNanos()
        prof.bindLinesMs = round3((tBindEndNs - tBindStartNs) / 1e6)

        // Pre-scroll BEFORE dialog.show() ONLY when the target card is not already laid out in the
        // visible window so hot re-opens on the same site skip redundant RecyclerView relayout.
        val tScrollStartNs = SystemClock.elapsedRealtimeNanos()
        if (startLines && shell.siteAdapter.itemCount > 0) {
            val selectedKey = shell.snap?.selectedKey ?: ""
            var targetIdx = shell.siteAdapter.indexOfKey(selectedKey)
            if (targetIdx < 0) targetIdx = 0
            prof.targetPos = targetIdx
            shell.pendingFocusSitePos = if (shell.defaultFocusQrOnShow) -1 else targetIdx
            val firstVis = shell.sitesLm.findFirstCompletelyVisibleItemPosition()
            val lastVis = shell.sitesLm.findLastCompletelyVisibleItemPosition()
            val alreadyVisible =
                reused &&
                    shell.sitesRv.findViewHolderForAdapterPosition(targetIdx) != null &&
                    firstVis >= 0 &&
                    targetIdx in firstVis..lastVis
            if (!alreadyVisible) {
                shell.sitesLm.scrollToPositionWithOffset(targetIdx, 0)
            }
        } else {
            prof.targetPos = -1
            shell.pendingFocusSitePos = -1
        }
        val tScrollEndNs = SystemClock.elapsedRealtimeNanos()
        prof.preScrollMs = round3((tScrollEndNs - tScrollStartNs) / 1e6)

        val originTrigger = origin?.triggerViewRef?.get()
        shell.focusToken = TvDialogFocusCoordinator.captureAndRegister(
            a,
            shell.dialog,
            originTrigger,
            origin?.returnFocusTag
        )
        val tShowStartNs = SystemClock.elapsedRealtimeNanos()
        shell.dialog.show()
        shell.armFirstDrawAndFocusProbe(prof)
        val tShowEndNs = SystemClock.elapsedRealtimeNanos()
        prof.dialogShowMs = round3((tShowEndNs - tShowStartNs) / 1e6)
    }
}
