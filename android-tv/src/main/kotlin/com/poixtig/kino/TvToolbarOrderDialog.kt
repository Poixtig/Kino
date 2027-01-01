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
 * 100% Native Android View TV player toolbar ordering & visibility customizer.
 * Uses [TvNativeDialogKit] for zero-lag hardware DPAD focus and Obsidian Glass visuals.
 */
internal object TvToolbarOrderDialog {

    @JvmStatic
    fun showTvToolbarOrderDialog(a: KinoAppHost) {
        AppDialog.Builder(a)
            .setTitle("播放工具栏排列")
            .setItems(arrayOf("点播工具栏", "直播工具栏")) { _, which ->
                showNativeToolbarOrder(a, live = which == 1, onApplied = null, onBackToMore = null)
            }
            .show()
    }

    @JvmStatic
    fun showTvToolbarOrderDialogForPlayer(
        a: KinoAppHost,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        showNativeToolbarOrder(a, live = a.isLivePlaybackActive, onApplied = onApplied, onBackToMore = onBackToMore)
    }

    private fun showNativeToolbarOrder(
        a: KinoAppHost,
        live: Boolean,
        onApplied: Runnable?,
        onBackToMore: Runnable?,
    ) {
        if (!a.isHostAlive()) return
        val ctx = a.asActivity()
        val prefs = a.hostPrefs
        val modernStyle = prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0
        val orderKey = if (live) Prefs.TV_LIVE_TOOLBAR_ORDER else Prefs.TV_PLAYER_TOOLBAR_ORDER
        val pool = TvPlayerToolbarOrder.editableKeys(modernStyle, live)
        val items = ArrayList<String>(
            TvPlayerToolbarOrder.resolveOrder(TvPlayerToolbarOrder.saved(prefs, live), modernStyle, live),
        )

        fun persist() {
            val existing = TvPlayerToolbarOrder.saved(prefs, live)
            val merged = TvPlayerToolbarOrder.mergeEditedOrder(existing, items, modernStyle)
            val edit = prefs.edit()
            if (live && existing.isNotEmpty()) {
                edit.putString(Prefs.TV_LIVE_TOOLBAR_ORDER, existing)
            }
            edit.putString(orderKey, merged).apply()
            onApplied?.run()
        }

        TvNativeDialogKit.showCenteredModal(
            a = a,
            diagName = "tv-toolbar-order",
            title = if (live) "直播工具栏排列" else "播放工具栏排列",
            subtitle = "调整底部播放栏图标顺序，或添加/隐藏常用功能",
            widthDp = 660f,
            maxScrollFraction = 0.58f,
            bodyBuilder = { dlg, body, footer ->
                var initialFocus: View? = null

                fun rebuild(focusKey: String? = null, focusAction: String? = null) {
                    body.removeAllViews()
                    var restored: View? = null
                    var fallback: View? = null

                    for ((idx, key) in items.withIndex()) {
                        val pinned = TvPlayerToolbarOrder.isPinnedKey(key)
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            clipChildren = false
                            clipToPadding = false
                            background = GradientDrawable().apply {
                                cornerRadius = a.dpPx(14f).toFloat()
                                setColor(0x1AFFFFFF)
                                setStroke(max(1, a.dpPx(1f)), 0x24FFFFFF)
                            }
                            setPadding(a.dpPx(14f), a.dpPx(9f), a.dpPx(12f), a.dpPx(9f))
                        }
                        row.addView(
                            TextView(ctx).apply {
                                text = "${idx + 1}. ${TvPlayerToolbarOrder.settingsLabel(key)}" + if (pinned) "  ·  固定" else ""
                                textSize = 14.5f
                                setTextColor(TvNativeDialogKit.REST_TEXT)
                                setTypeface(null, Typeface.BOLD)
                            },
                            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                        )

                        if (idx > 0) {
                            val upBtn = TvNativeDialogKit.createPillButton(a, "上移", textSizeSp = 13f) {
                                if (TvPlayerToolbarOrder.moveItem(items, idx, -1)) {
                                    persist()
                                    rebuild(key, "up")
                                }
                            }
                            row.addView(
                                upBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallback == null) fallback = upBtn
                            if (focusKey == key && focusAction == "up") restored = upBtn
                        }

                        if (idx < items.size - 1) {
                            val downBtn = TvNativeDialogKit.createPillButton(a, "下移", textSizeSp = 13f) {
                                if (TvPlayerToolbarOrder.moveItem(items, idx, 1)) {
                                    persist()
                                    rebuild(key, "down")
                                }
                            }
                            row.addView(
                                downBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallback == null) fallback = downBtn
                            if (focusKey == key && focusAction == "down") restored = downBtn
                        }

                        if (!pinned && items.size > 2) {
                            val rmBtn = TvNativeDialogKit.createPillButton(a, "隐藏", textSizeSp = 13f) {
                                items.removeAt(idx)
                                persist()
                                rebuild(items.getOrNull(idx.coerceAtMost(items.lastIndex)), "down")
                            }
                            row.addView(
                                rmBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    leftMargin = a.dpPx(6f)
                                },
                            )
                            if (fallback == null) fallback = rmBtn
                        }

                        if (restored == null && focusKey == key && row.childCount > 1) {
                            restored = row.getChildAt(1)
                        }

                        body.addView(
                            row,
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                bottomMargin = a.dpPx(7f)
                            },
                        )
                    }

                    val hidden = pool.filter { it !in items }
                    if (hidden.isNotEmpty()) {
                        body.addView(
                            TextView(ctx).apply {
                                text = "已隐藏功能（点击重新加入工具栏）"
                                textSize = 13f
                                setTextColor(TvNativeDialogKit.MUTED_TEXT)
                            },
                            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                topMargin = a.dpPx(10f)
                                bottomMargin = a.dpPx(8f)
                            },
                        )
                        var chipRow: LinearLayout? = null
                        for ((hi, hKey) in hidden.withIndex()) {
                            if (hi % 4 == 0) {
                                chipRow = LinearLayout(ctx).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.START or Gravity.CENTER_VERTICAL
                                    clipChildren = false
                                    clipToPadding = false
                                }
                                body.addView(
                                    chipRow,
                                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                        bottomMargin = a.dpPx(8f)
                                    },
                                )
                            }
                            val addBtn = TvNativeDialogKit.createPillButton(
                                a = a,
                                label = "+ ${TvPlayerToolbarOrder.settingsLabel(hKey)}",
                                textSizeSp = 13f,
                            ) {
                                if (items.size < TvPlayerToolbarOrder.MAX_CUSTOM_TOOLBAR_ITEMS && hKey !in items) {
                                    val insertAt = items.indexOf(TvPlayerToolbarOrder.KEY_MORE).let { if (it >= 0) it else items.size }
                                    items.add(insertAt, hKey)
                                    persist()
                                    rebuild(hKey, "up")
                                }
                            }
                            chipRow?.addView(
                                addBtn,
                                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                                    if (hi % 4 != 0) leftMargin = a.dpPx(8f)
                                },
                            )
                        }
                    }

                    initialFocus = restored ?: fallback
                    if (focusKey != null) {
                        initialFocus?.post { initialFocus?.requestFocus() }
                    }
                }

                rebuild()

                if (onBackToMore != null) {
                    val backBtn = TvNativeDialogKit.createPillButton(a, "返回更多", primary = false) {
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onBackToMore.run()
                    }
                    footer.addView(
                        backBtn,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            rightMargin = a.dpPx(12f)
                        },
                    )
                }

                val resetBtn = TvNativeDialogKit.createPillButton(a, "恢复默认", primary = false) {
                    items.clear()
                    items.addAll(
                        if (live) TvPlayerToolbarOrder.defaultLiveOrder(modernStyle)
                        else TvPlayerToolbarOrder.defaultOrder(modernStyle),
                    )
                    prefs.edit().remove(orderKey).apply()
                    onApplied?.run()
                    rebuild(items.firstOrNull(), "down")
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

                initialFocus ?: doneBtn
            },
        )
    }
}
