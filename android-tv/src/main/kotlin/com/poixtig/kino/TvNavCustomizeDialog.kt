// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost
import kotlin.math.max

/**
 * 100% Native Android View TV Navigation Bar customizer modal.
 * Uses [TvNativeDialogKit] for zero-lag hardware DPAD focus and Obsidian Glass visuals.
 */
internal object TvNavCustomizeDialog {
    @JvmField val DIALOG_MAX_WIDTH_DP: Int = 610

    @JvmStatic
    fun show(a: KinoAppHost?, onDone: Runnable?) {
        if (a == null || !a.isHostAlive()) return
        val ctx = a.asActivity()
        var modules: List<TvNavConfig.Module> = TvNavConfig.load(ctx)

        TvNativeDialogKit.showCenteredModal(
            a = a,
            diagName = "tv-nav-customize",
            title = "自定义顶部导航",
            subtitle = "调整导航栏模块顺序或隐藏非必需入口（首页与设置固定显示）",
            widthDp = DIALOG_MAX_WIDTH_DP.toFloat(),
            maxScrollFraction = 0.58f,
            bodyBuilder = { dlg, body, footer ->
                var firstRowFocus: View? = null

                fun persistAndNotify() {
                    TvNavConfig.save(ctx, modules)
                    onDone?.run()
                }

                fun rebuildList(focusKey: String? = null, focusAction: String? = null) {
                    body.removeAllViews()
                    var restoredFocus: View? = null
                    var fallbackFocus: View? = null

                    for ((idx, mod) in modules.withIndex()) {
                        val pinned = TvNavConfig.isAlwaysVisible(mod.key)
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            clipChildren = false
                            clipToPadding = false
                            background = GradientDrawable().apply {
                                cornerRadius = a.dpPx(14f).toFloat()
                                setColor(if (mod.visible) 0x1AFFFFFF else 0x0EFFFFFF)
                                setStroke(max(1, a.dpPx(1f)), 0x24FFFFFF)
                            }
                            setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(12f), a.dpPx(10f))
                        }

                        val titleView = TextView(ctx).apply {
                            val status = when {
                                pinned -> "常驻"
                                mod.visible -> "显示"
                                else -> "隐藏"
                            }
                            text = "${mod.label}  ·  $status"
                            textSize = 15f
                            setTextColor(if (mod.visible) TvNativeDialogKit.REST_TEXT else TvNativeDialogKit.MUTED_TEXT)
                            setTypeface(null, if (mod.visible) Typeface.BOLD else Typeface.NORMAL)
                        }
                        row.addView(titleView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                        if (idx > 0) {
                            val upBtn = TvNativeDialogKit.createPillButton(a, "上移", textSizeSp = 13f) {
                                modules = TvNavConfig.move(modules, idx, idx - 1)
                                persistAndNotify()
                                rebuildList(mod.key, "up")
                            }
                            row.addView(
                                upBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallbackFocus == null) fallbackFocus = upBtn
                            if (focusKey == mod.key && focusAction == "up") restoredFocus = upBtn
                        }

                        if (idx < modules.size - 1) {
                            val downBtn = TvNativeDialogKit.createPillButton(a, "下移", textSizeSp = 13f) {
                                modules = TvNavConfig.move(modules, idx, idx + 1)
                                persistAndNotify()
                                rebuildList(mod.key, "down")
                            }
                            row.addView(
                                downBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallbackFocus == null) fallbackFocus = downBtn
                            if (focusKey == mod.key && focusAction == "down") restoredFocus = downBtn
                        }

                        if (!pinned) {
                            val visBtn = TvNativeDialogKit.createPillButton(
                                a = a,
                                label = if (mod.visible) "隐藏" else "显示",
                                selected = !mod.visible,
                                textSizeSp = 13f,
                            ) {
                                modules = TvNavConfig.setVisible(modules, mod.key, !mod.visible)
                                persistAndNotify()
                                rebuildList(mod.key, "vis")
                            }
                            row.addView(
                                visBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallbackFocus == null) fallbackFocus = visBtn
                            if (focusKey == mod.key && focusAction == "vis") restoredFocus = visBtn
                        }

                        if (restoredFocus == null && focusKey == mod.key && row.childCount > 1) {
                            restoredFocus = row.getChildAt(1)
                        }

                        body.addView(
                            row,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = a.dpPx(8f)
                            },
                        )
                    }

                    firstRowFocus = restoredFocus ?: fallbackFocus
                    if (focusKey != null) {
                        firstRowFocus?.post { firstRowFocus?.requestFocus() }
                    }
                }

                rebuildList()

                val resetBtn = TvNativeDialogKit.createPillButton(a, "恢复默认", primary = false) {
                    TvNavConfig.reset(ctx)
                    modules = TvNavConfig.load(ctx)
                    onDone?.run()
                    rebuildList(modules.firstOrNull()?.key, "down")
                }
                val doneBtn = TvNativeDialogKit.createPillButton(a, "完成", primary = true) {
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                }
                footer.addView(
                    resetBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        rightMargin = a.dpPx(12f)
                    },
                )
                footer.addView(
                    doneBtn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
                )

                firstRowFocus ?: doneBtn
            },
        )
    }
}
