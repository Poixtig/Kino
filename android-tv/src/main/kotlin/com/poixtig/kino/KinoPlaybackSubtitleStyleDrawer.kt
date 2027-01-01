// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoAppHost

/**
 * 100% Native Android View subtitle appearance & style drawer.
 * Uses [TvNativeDialogKit] for zero-lag hardware DPAD focus and Obsidian Glass visuals.
 */
internal object KinoPlaybackSubtitleStyleDrawer {

    @JvmStatic
    fun showSubtitleStyleDrawer(
        a: KinoAppHost,
        selectedIndex: Int,
        onSelect: PlayerBubble.IntAction,
    ) {
        if (!a.isHostAlive()) return
        val labels = SubtitleOverlayView.STYLE_LABELS
        val safeSelected = selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))

        TvNativeDialogKit.showRightDrawer(
            a = a,
            diagName = "subtitle-style-drawer",
            title = "字幕外观与样式",
            subtitle = "选择字幕配色与描边预设，立即生效",
            widthDp = 420f,
            contentBuilder = { dlg, container ->
                var initialFocus: View? = null
                for (idx in labels.indices) {
                    val isCur = idx == safeSelected
                    val btn = TvNativeDialogKit.createRowButton(
                        a = a,
                        label = labels[idx],
                        selected = isCur,
                    ) {
                        onSelect.accept(idx)
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                    }
                    container.addView(
                        btn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = a.dpPx(8f)
                        },
                    )
                    if (isCur || initialFocus == null) {
                        initialFocus = btn
                    }
                }
                initialFocus
            },
        )
    }
}
