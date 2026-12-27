// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt
import com.poixtig.kino.core.KinoAppHost

/**
 * TV Home sections capsule card, glow preset cards, and custom dual-color glow tuner dialog
 * extracted from [TvAppearanceStudioSupport].
 */
internal object KinoAppearanceStudioUiSupport {

    @JvmStatic
    fun addTvHomeSectionsCapsuleCard(host: SettingsScreen) {
        val a = host.a
        val body = a.body ?: return
        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val card = a.vertical()
        card.tag = TvHomeSections.SETTINGS_GROUP_TAG
        card.clipChildren = false
        card.clipToPadding = false
        card.setPadding(a.dp(18f), a.dp(16f), a.dp(18f), a.dp(16f))
        card.background =
            TvSurface.rounded(
                if (reducedTrans) 0xee1e1e22.toInt() else 0x991e1e22.toInt(),
                a.dp(18f).toFloat(),
                0x24ffffff,
                a.dp(1f),
            )

        val head = a.row()
        head.gravity = Gravity.CENTER_VERTICAL
        val titleView = a.text("首页展示板块", 15.5f, 0xfff5f5f7.toInt())
        titleView.setTypeface(null, Typeface.BOLD)
        head.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f))

        val countBadge = a.text(TvHomeSections.summaryLabel(a), 11.5f, TvDesignTokens.TEXT_PRIMARY)
        countBadge.fontFeatureSettings = "tnum"
        countBadge.setTypeface(null, Typeface.BOLD)
        countBadge.setSingleLine(true)
        countBadge.setPadding(a.dp(10f), a.dp(4f), a.dp(10f), a.dp(4f))
        countBadge.background = TvSurface.rounded(TvDesignTokens.SURFACE_GLASS_MID, a.dp(999f).toFloat(), TvDesignTokens.STROKE_HAIRLINE, maxOf(1, a.dp(1f)))
        head.addView(countBadge, LinearLayout.LayoutParams(-2, -2))
        card.addView(head, LinearLayout.LayoutParams(-1, -2))

        val subView =
            a.text(
                "自由控制首页各板块的显示与收起（关闭「近期热剧」并保留「未完待续」时，未完待续将自动铺满整行）",
                12f,
                0xa6eeeef1.toInt(),
            )
        subView.setPadding(0, a.dp(5f), 0, a.dp(14f))
        card.addView(subView, LinearLayout.LayoutParams(-1, -2))

        val specs = TvHomeSections.ALL_SPECS
        val cols = 2
        val totalRows = (specs.size + cols - 1) / cols
        val idleStrokePx = maxOf(1, a.dp(1f))
        for (r in 0 until totalRows) {
            val row = a.row()
            row.clipChildren = false
            row.clipToPadding = false
            var prevCapsule: LinearLayout? = null
            for (c in 0 until cols) {
                val idx = r * cols + c
                if (idx >= specs.size) {
                    val blankLp = LinearLayout.LayoutParams(0, 1, 1f)
                    if (c > 0) blankLp.leftMargin = a.dp(12f)
                    row.addView(View(a), blankLp)
                    continue
                }
                val spec = specs[idx]
                var enabled = TvHomeSections.isVisible(a, spec.id)

                val capsule = a.row()
                capsule.tag = TvHomeSections.TOGGLE_TAG_PREFIX + spec.id
                capsule.id = View.generateViewId()
                capsule.gravity = Gravity.CENTER_VERTICAL
                capsule.setPadding(a.dp(18f), a.dp(10f), a.dp(12f), a.dp(10f))
                capsule.isFocusable = true
                capsule.isFocusableInTouchMode = true
                capsule.isClickable = true
                capsule.contentDescription = "${spec.title}，${if (enabled) "已开启" else "已关闭"}"

                val nameTv = a.text(spec.title, 14f, if (enabled) 0xfff5f5f7.toInt() else 0x99d8d8db.toInt())
                nameTv.setTypeface(null, Typeface.BOLD)
                nameTv.setSingleLine(true)
                nameTv.ellipsize = TextUtils.TruncateAt.END
                capsule.addView(nameTv, LinearLayout.LayoutParams(0, -2, 1f))

                val capsuleSwitch = TvSettingControls.IosSwitchView(a, enabled)
                val swLp = LinearLayout.LayoutParams(a.dp(44f), a.dp(26f))
                swLp.leftMargin = a.dp(10f)
                capsule.addView(capsuleSwitch, swLp)

                val capBg =
                    TvSurface.rounded(
                        if (enabled) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                        a.dp(999f).toFloat(),
                        if (enabled) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE,
                        idleStrokePx,
                    )
                capsule.elevation = 0f
                capsule.background = capBg

                val capSpring =
                    FocusMotion.bindCustomSpring(a, capsule, 1.032f) { p ->
                        val baseFill = if (enabled) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
                        val baseStroke = if (enabled) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE
                        val baseText = if (enabled) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY
                        capBg.setColor(FocusMotion.lerpColor(baseFill, TvDesignTokens.FOCUS_FILL_PEARL, p))
                        capBg.setStroke(
                            if (p > 0.5f) maxOf(2, a.dp(2f)) else idleStrokePx,
                            FocusMotion.lerpColor(baseStroke, TvDesignTokens.FOCUS_RIM_WHITE, p),
                        )
                        nameTv.setTextColor(FocusMotion.lerpColor(baseText, TvDesignTokens.TEXT_ON_FOCUS, p))
                    }
                capsule.setOnFocusChangeListener { _, f -> capSpring.setFocused(f) }
                a.pressFeedback(capsule)
                capsule.setOnClickListener {
                    val next = !enabled
                    if (!TvHomeSections.setVisible(a, spec.id, next)) {
                        a.toast("至少保留 1 个首页展示板块")
                        return@setOnClickListener
                    }
                    enabled = next
                    capsuleSwitch.setChecked(next, !a.reduced)
                    capsule.contentDescription = "${spec.title}，${if (next) "已开启" else "已关闭"}"
                    capSpring.refresh()
                    countBadge.text = TvHomeSections.summaryLabel(a)
                }

                val cLp = LinearLayout.LayoutParams(0, a.dp(46f), 1f)
                if (c > 0) cLp.leftMargin = a.dp(12f)
                row.addView(capsule, cLp)
                if (c == 0) {
                    host.registerTvRightControl(capsule)
                } else if (prevCapsule != null) {
                    prevCapsule.nextFocusRightId = capsule.id
                    capsule.nextFocusLeftId = prevCapsule.id
                }
                prevCapsule = capsule
            }
            val rowLp = LinearLayout.LayoutParams(-1, -2)
            if (r + 1 < totalRows) rowLp.bottomMargin = a.dp(10f)
            card.addView(row, rowLp)
        }

        val cardLp = LinearLayout.LayoutParams(-1, -2)
        cardLp.bottomMargin = a.dp(18f)
        body.addView(card, cardLp)
    }

    @JvmStatic
    fun buildGlowPresetCard(
        host: SettingsScreen,
        index: Int,
        name: String,
        subtitle: String,
        leftColor: Int,
        rightColor: Int,
        selected: Boolean,
    ): LinearLayout {
        val a = host.a
        val card = a.vertical()
        card.clipChildren = false
        card.clipToPadding = false
        card.setPadding(a.dp(12f), a.dp(12f), a.dp(12f), a.dp(12f))
        card.tag = "tv-glow-preset:$index"
        card.id = View.generateViewId()
        card.isFocusable = true
        card.isFocusableInTouchMode = true
        card.isClickable = true
        a.pressFeedback(card)

        val previewBox = FrameLayout(a)
        val grad =
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(leftColor, rightColor),
            )
        grad.cornerRadius = a.dp(10f).toFloat()
        previewBox.background = grad
        if (selected) {
            val badge = a.text("✓ 当前", 10.5f, 0xfff5f5f7.toInt())
            badge.setTypeface(null, Typeface.BOLD)
            badge.setPadding(a.dp(8f), a.dp(2f), a.dp(8f), a.dp(2f))
            badge.background = a.bg(0xbb16161a.toInt(), 10f)
            val blp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END)
            blp.topMargin = a.dp(6f)
            blp.rightMargin = a.dp(6f)
            previewBox.addView(badge, blp)
        }
        card.addView(previewBox, LinearLayout.LayoutParams(-1, a.dp(50f)))
        a.gap(card, 9)

        val titleRow = a.row()
        titleRow.gravity = Gravity.CENTER_VERTICAL
        val dot1 = View(a)
        dot1.background = a.bg(leftColor, 6f)
        val d1 = LinearLayout.LayoutParams(a.dp(9f), a.dp(9f))
        d1.rightMargin = a.dp(5f)
        titleRow.addView(dot1, d1)
        val dot2 = View(a)
        dot2.background = a.bg(rightColor, 6f)
        val d2 = LinearLayout.LayoutParams(a.dp(9f), a.dp(9f))
        d2.rightMargin = a.dp(8f)
        titleRow.addView(dot2, d2)
        val titleView = a.text(name, 14f, 0xfff5f5f7.toInt())
        titleView.setTypeface(null, Typeface.BOLD)
        titleView.setSingleLine(true)
        titleRow.addView(titleView)
        card.addView(titleRow)

        val subView = a.text(subtitle, 11f, 0xa8eeeef1.toInt())
        subView.setSingleLine(true)
        subView.ellipsize = TextUtils.TruncateAt.END
        subView.setPadding(0, a.dp(3f), 0, 0)
        card.addView(subView)

        val restBg = if (selected) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW
        val restStroke = if (selected) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE
        val idleStrokePx = maxOf(1, a.dp(1f))
        val focusStrokePx = maxOf(2, a.dp(2f))
        val cardBg = TvSurface.rounded(restBg, a.dp(14f).toFloat(), restStroke, idleStrokePx)
        card.background = cardBg
        val cardSpring =
            FocusMotion.bindCustomSpring(a, card, 1.032f) { p ->
                cardBg.setColor(FocusMotion.lerpColor(restBg, 0xfff5f5f7.toInt(), p))
                cardBg.setStroke(
                    if (p > 0.5f) focusStrokePx else idleStrokePx,
                    FocusMotion.lerpColor(restStroke, 0xffffffff.toInt(), p),
                )
                titleView.setTextColor(FocusMotion.lerpColor(0xfff5f5f7.toInt(), 0xff101013.toInt(), p))
                subView.setTextColor(FocusMotion.lerpColor(0xa8eeeef1.toInt(), 0xff48484a.toInt(), p))
            }
        card.setOnFocusChangeListener { _, focused ->
            cardSpring.setFocused(focused)
            if (focused && a.homeAmbient != null) {
                a.homeAmbient!!.previewCustomColors(leftColor, rightColor)
            }
        }
        card.setOnClickListener {
            a.prefs
                ?.edit()
                ?.putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                ?.putInt(Prefs.TV_GLOW_PRESET, index)
                ?.putBoolean(Prefs.WALLPAPER_ENABLED, false)
                ?.putBoolean(Prefs.HOME_AMBIENT, true)
                ?.apply()
            a.refresh()
        }
        return card
    }

    @JvmStatic
    fun showCustomGlowTunerDialog(host: SettingsScreen) {
        val a = host.a
        val active = HomeAmbient.activeGradientColors(a)
        val leftHsv = FloatArray(3)
        val rightHsv = FloatArray(3)
        Color.colorToHSV(active[0], leftHsv)
        Color.colorToHSV(active[1], rightHsv)
        if (leftHsv[1] < 0.15f) leftHsv[1] = 0.55f
        if (leftHsv[2] < 0.25f) leftHsv[2] = 0.48f
        if (rightHsv[1] < 0.15f) rightHsv[1] = 0.55f
        if (rightHsv[2] < 0.25f) rightHsv[2] = 0.48f

        val panel = a.vertical()
        panel.setPadding(a.dp(6f), a.dp(4f), a.dp(6f), a.dp(4f))

        val previewBar = View(a)
        val previewDrawable =
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(active[0], active[1]),
            ).apply {
                cornerRadius = a.dp(14f).toFloat()
                setStroke(maxOf(1, a.dp(1f)), 0x44ffffff)
            }
        previewBar.background = previewDrawable
        val pLp = LinearLayout.LayoutParams(-1, a.dp(64f))
        pLp.bottomMargin = a.dp(14f)
        panel.addView(previewBar, pLp)

        val leftHueVal = a.text("", 13f, 0xd8eeeef1.toInt())
        val leftSatVal = a.text("", 13f, 0xd8eeeef1.toInt())
        val rightHueVal = a.text("", 13f, 0xd8eeeef1.toInt())
        val rightSatVal = a.text("", 13f, 0xd8eeeef1.toInt())

        val colorPair = IntArray(2)
        val syncPreview = Runnable {
            val lc = Color.HSVToColor(leftHsv)
            val rc = Color.HSVToColor(rightHsv)
            colorPair[0] = lc
            colorPair[1] = rc
            previewDrawable.colors = colorPair
            leftHueVal.text = "${leftHsv[0].roundToInt()}°"
            leftSatVal.text = "${(leftHsv[1] * 100f).roundToInt()}%"
            rightHueVal.text = "${rightHsv[0].roundToInt()}°"
            rightSatVal.text = "${(rightHsv[1] * 100f).roundToInt()}%"
            a.homeAmbient?.previewCustomColors(lc, rc)
        }

        addColorAdjustRow(
            a,
            panel,
            "左上主光 · 色相",
            leftHueVal,
            {
                leftHsv[0] = (leftHsv[0] + 345f) % 360f
                syncPreview.run()
            },
            {
                leftHsv[0] = (leftHsv[0] + 15f) % 360f
                syncPreview.run()
            },
        )
        addColorAdjustRow(
            a,
            panel,
            "左上主光 · 饱和度",
            leftSatVal,
            {
                leftHsv[1] = maxOf(0.15f, leftHsv[1] - 0.1f)
                syncPreview.run()
            },
            {
                leftHsv[1] = minOf(0.85f, leftHsv[1] + 0.1f)
                syncPreview.run()
            },
        )
        addColorAdjustRow(
            a,
            panel,
            "右下辅光 · 色相",
            rightHueVal,
            {
                rightHsv[0] = (rightHsv[0] + 345f) % 360f
                syncPreview.run()
            },
            {
                rightHsv[0] = (rightHsv[0] + 15f) % 360f
                syncPreview.run()
            },
        )
        addColorAdjustRow(
            a,
            panel,
            "右下辅光 · 饱和度",
            rightSatVal,
            {
                rightHsv[1] = maxOf(0.15f, rightHsv[1] - 0.1f)
                syncPreview.run()
            },
            {
                rightHsv[1] = minOf(0.85f, rightHsv[1] + 0.1f)
                syncPreview.run()
            },
        )

        syncPreview.run()

        AppDialog.Builder(a)
            .setTitle("自定义柔光双色")
            .setView(panel)
            .setNegativeButton("取消") { _, _ -> a.homeAmbient?.applyFromPrefs(true) }
            .setPositiveButton("应用此柔光配色") { _, _ ->
                val lc = Color.HSVToColor(leftHsv) and 0xFFFFFF
                val rc = Color.HSVToColor(rightHsv) and 0xFFFFFF
                a.prefs
                    ?.edit()
                    ?.putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_GRADIENT)
                    ?.putInt(Prefs.TV_GLOW_PRESET, HomeAmbient.PRESET_CUSTOM)
                    ?.putInt(Prefs.TV_GLOW_COLOR_LEFT, lc)
                    ?.putInt(Prefs.TV_GLOW_COLOR_RIGHT, rc)
                    ?.putBoolean(Prefs.WALLPAPER_ENABLED, false)
                    ?.putBoolean(Prefs.HOME_AMBIENT, true)
                    ?.apply()
                a.refresh()
                a.toast("自定义柔光配色已保存")
            }
            .show()
    }

    private fun addColorAdjustRow(
        a: KinoAppHost,
        parent: LinearLayout,
        label: String,
        valueText: TextView,
        onMinus: Runnable,
        onPlus: Runnable,
    ) {
        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, a.dpPx(4f), 0, a.dpPx(4f))
        val lbl = studioText(a, label, 14f, 0xfff5f5f7.toInt())
        row.addView(lbl, LinearLayout.LayoutParams(0, -2, 1f))
        val minus = a.makeNavButton("－", "tuner-minus-$label", onMinus)
        row.addView(minus, LinearLayout.LayoutParams(a.dpPx(46f), a.dpPx(36f)))
        valueText.gravity = Gravity.CENTER
        row.addView(valueText, LinearLayout.LayoutParams(a.dpPx(62f), -2))
        val plus = a.makeNavButton("＋", "tuner-plus-$label", onPlus)
        row.addView(plus, LinearLayout.LayoutParams(a.dpPx(46f), a.dpPx(36f)))
        parent.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun studioText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
