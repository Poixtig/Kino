// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.os.SystemClock
import android.view.Gravity
import android.widget.Button

/**
 * Lightweight pill button factory and single-track Compose source picker launcher
 * extracted from [SourcePicker].
 */
internal object KinoSourcePickerShellController {

    @JvmStatic
    fun createLightweightPillButton(
        a: MainActivity,
        label: String?,
        tag: String?,
        textSp: Float,
        bold: Boolean,
        padHDp: Int,
        padVDp: Int,
        minHeightDp: Int,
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
    fun showUnified(
        a: MainActivity?,
        requestedGroup: String?,
        initialTab: Int,
        origin: SourcePicker.Origin?,
    ) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        val prof = SourcePicker.OpenProfile()
        prof.enterNs = SystemClock.elapsedRealtimeNanos()
        SourcePicker.lastOpenProfile = prof

        val existingSourceDialog = a.sourceDialog
        if (existingSourceDialog != null && existingSourceDialog.isShowing) {
            try {
                existingSourceDialog.dismiss()
            } catch (_: Throwable) {
            }
        }

        com.poixtig.kino.compose.KinoComposeSourcePickerModal.show(
            a,
            requestedGroup,
            origin,
        )
    }
}
