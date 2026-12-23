// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * TV category pane switching and TV link-row construction extracted from [SettingsScreen].
 */
internal object KinoSettingsCategoryAndRowHelper {

    @JvmStatic
    fun switchTvCategoryInPlace(
        screen: SettingsScreen?,
        requestedCatIndex: Int,
        moveFocusToRight: Boolean
    ) {
        if (screen == null) return
        val a = screen.a ?: return
        if (screen.tvRightHost == null || a.isFinishing || a.isDestroyed) return

        val catIndex =
            if (requestedCatIndex < 0 || requestedCatIndex >= SettingsScreen.TV_CAT_COUNT) {
                SettingsScreen.TV_CAT_SOURCES
            } else {
                requestedCatIndex
            }
        val targetScroll = screen.ensureTvCategoryScroll(catIndex, true) ?: return
        val changed = (catIndex != screen.tvSelectedCategory) || screen.tvActiveScroll !== targetScroll
        if (changed) {
            val prevSelected = screen.tvSelectedCategory
            val prevScroll = screen.tvActiveScroll
            if (prevScroll != null && prevScroll !== targetScroll) {
                prevScroll.cancelMotion()
                prevScroll.alpha = 0f
                prevScroll.visibility = View.INVISIBLE
                prevScroll.isFocusable = false
                prevScroll.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            screen.tvSelectedCategory = catIndex
            screen.tvActiveCategoryButton = screen.tvCategoryViews.get(catIndex)
            screen.tvActiveScroll = targetScroll
            a.scroll = targetScroll
            a.body = screen.tvCategoryPanes[catIndex]
            if (targetScroll.scrollY != 0) targetScroll.scrollTo(0, 0)
            targetScroll.visibility = View.VISIBLE
            targetScroll.isFocusable = true
            targetScroll.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            targetScroll.alpha = 1f

            if (!screen.tvDirectEntryMode && a.prefs != null && a.ui != null) {
                screen.pendingCategoryPrefWrite?.let { a.ui.removeCallbacks(it) }
                val catId = TvSettingsRegistry.specAt(catIndex).id
                val writeTask =
                    Runnable {
                        screen.pendingCategoryPrefWrite = null
                        if (!a.isFinishing && !a.isDestroyed && a.prefs != null) {
                            a.prefs.edit().putString(Prefs.TV_SETTINGS_LAST_CATEGORY, catId).apply()
                        }
                    }
                screen.pendingCategoryPrefWrite = writeTask
                a.ui.postDelayed(writeTask, 350L)
            }
            screen.syncTvCategoryRightFocusLink(catIndex)
            val prevRef = screen.tvCategoryRefreshers.get(prevSelected)
            if (prevRef != null && prevSelected != catIndex) prevRef.run()
            val currRef = screen.tvCategoryRefreshers.get(catIndex)
            currRef?.run()
            screen.updateTvCategoryRenderBinding(catIndex)
        }
        val targetControl = screen.resolveTargetRightControl(catIndex)
        if (moveFocusToRight && targetControl != null) {
            targetControl.requestFocus()
        }
    }

    @JvmStatic
    fun addLinkRow(
        screen: SettingsScreen?,
        title: String?,
        detail: String?,
        key: String?,
        action: Runnable?
    ) {
        if (screen == null) return
        val a = screen.a ?: return
        val body = a.body ?: return

        val row = a.row()
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(a.dp(22f), a.dp(18f), a.dp(22f), a.dp(18f))

        val icon =
            MobileShell.SettingIconView(
                a,
                MobileShell.SettingIconView.kindForSetting(key, title)
            )
        val iconLp = LinearLayout.LayoutParams(a.dp(36f), a.dp(36f))
        iconLp.rightMargin = a.dp(16f)
        row.addView(icon, iconLp)

        val inlineValue = !detail.isNullOrEmpty() && detail.length <= 20
        val copy = a.vertical()
        val titleView = a.text(title, 16f, MainActivity.WHITE)
        titleView.setTypeface(null, Typeface.BOLD)
        copy.addView(titleView)

        val caption: TextView? =
            if (!inlineValue && !detail.isNullOrEmpty()) {
                a.text(detail, 14f, 0xa8ebebf5.toInt()).also {
                    it.setPadding(0, a.dp(3f), 0, 0)
                    copy.addView(it)
                }
            } else {
                null
            }
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))

        val rightValue: TextView? =
            if (inlineValue) {
                a.text(detail, 14f, 0xb8ebebf5.toInt()).also {
                    it.isSingleLine = true
                    it.setPadding(a.dp(10f), 0, a.dp(8f), 0)
                    row.addView(it)
                }
            } else {
                null
            }

        val chevron = a.text("›", 22f, 0x88ebebf5.toInt())
        row.addView(chevron)
        row.tag = key
        row.id = View.generateViewId()
        row.isFocusable = true
        row.isFocusableInTouchMode = true
        row.isClickable = true

        row.elevation = 0f
        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val surface = if (reducedTrans) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
        val restStroke = TvDesignTokens.STROKE_HAIRLINE
        val focusStroke = TvDesignTokens.FOCUS_RIM_WHITE
        val strokePx = maxOf(1, a.dp(1f))
        val focusStrokePx = maxOf(2, a.dp(2f))
        val rowBg = TvV17Surface.rounded(surface, a.dp(14f).toFloat(), restStroke, strokePx)
        row.background = rowBg

        val tvRowSpring =
            FocusMotion.bindCustomSpring(a, row, 1.02f) { p ->
                rowBg.setColor(FocusMotion.lerpColor(surface, TvDesignTokens.FOCUS_FILL_PEARL, p))
                rowBg.setStroke(
                    if (p > 0.5f) focusStrokePx else strokePx,
                    FocusMotion.lerpColor(restStroke, focusStroke, p),
                )
                titleView.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_PRIMARY, TvDesignTokens.TEXT_ON_FOCUS, p)
                )
                caption?.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_SECONDARY, 0xFF3E424D.toInt(), p)
                )
                rightValue?.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_SECONDARY, 0xFF2C303A.toInt(), p)
                )
                chevron.setTextColor(
                    FocusMotion.lerpColor(TvDesignTokens.TEXT_TERTIARY, 0xFF525866.toInt(), p)
                )
                icon.setFocusProgress(p)
            }

        row.setOnFocusChangeListener { _, focused -> tvRowSpring.setFocused(focused) }
        a.pressFeedback(row)
        screen.registerTvRightControl(row)
        row.setOnClickListener { action?.run() }

        val size = LinearLayout.LayoutParams(-1, -2)
        size.bottomMargin = a.dp(14f)
        body.addView(row, size)
    }
}
