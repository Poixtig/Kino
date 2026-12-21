// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Typeface
import android.view.Gravity
import android.widget.LinearLayout
import java.io.File

/**
 * TV Home sections capsule, background glow studio, custom glow color tuner, and wallpaper
 * settings UI extracted from [SettingsScreen].
 */
internal object TvAppearanceStudioSupport {
    private val MODE_LABELS = arrayOf("封面自适应柔光", "自定义柔光渐变", "图片壁纸", "纯深色")
    private val MODE_VALUES = intArrayOf(
        Prefs.BG_MODE_ADAPTIVE,
        Prefs.BG_MODE_GRADIENT,
        Prefs.BG_MODE_WALLPAPER,
        Prefs.BG_MODE_DARK
    )
    private val STRENGTH_LABELS = arrayOf("柔和微光", "标准柔光", "浓郁流光")
    private val STRENGTH_VALUES = intArrayOf(35, 75, 100)

    @JvmStatic
    fun addTvHomeSectionsCapsuleCard(host: SettingsScreen) {
        KinoAppearanceStudioUiSupport.addTvHomeSectionsCapsuleCard(host)
    }

    @JvmStatic
    fun addTvBackgroundStudioInline(host: SettingsScreen, compact: Boolean) {
        val a = host.a ?: return
        val prefs = a.prefs ?: return
        val body = a.body ?: return
        val mode = HomeAmbient.effectiveBgMode(a)
        val currentPreset = Prefs.clampGlowPreset(prefs.getInt(Prefs.TV_GLOW_PRESET, 0))
        val currentStrength = prefs.getInt(Prefs.TV_AMBIENT_PERCENT, 75)

        // Card 1: Background Mode Selector + Strength Controls
        val studioCard = a.vertical()
        studioCard.clipChildren = false
        studioCard.clipToPadding = false
        studioCard.setPadding(a.dp(18f), a.dp(16f), a.dp(18f), a.dp(16f))
        studioCard.background = TvV17Surface.rounded(0x991a1f29.toInt(), a.dp(18f).toFloat(), 0x24ffffff, a.dp(1f))

        val modeHeader = a.text("背景渲染模式", 15f, MainActivity.WHITE)
        modeHeader.setTypeface(null, Typeface.BOLD)
        studioCard.addView(modeHeader)
        val modeSub = a.text("选择封面自适应柔光、自定义柔光渐变或手机扫码上传壁纸，切换即时生效", 12f, 0xa6ebebf5.toInt())
        modeSub.setPadding(0, a.dp(4f), 0, a.dp(12f))
        studioCard.addView(modeSub)

        val modeRow = a.row()
        modeRow.clipChildren = false
        modeRow.clipToPadding = false
        for (i in MODE_LABELS.indices) {
            val targetMode = MODE_VALUES[i]
            val pill = host.makeStudioPill(
                MODE_LABELS[i],
                "tv-bg-mode:$targetMode",
                mode == targetMode
            ) {
                if (targetMode == Prefs.BG_MODE_WALLPAPER &&
                    !File(a.filesDir, "wallpaper.jpg").exists()
                ) {
                    WallpaperUploadDialog(a) { a.refresh() }.show()
                    return@makeStudioPill
                }
                host.applyTvBackgroundMode(targetMode)
            }
            val lp = LinearLayout.LayoutParams(-2, a.dp(40f))
            if (i > 0) lp.leftMargin = a.dp(10f)
            modeRow.addView(pill, lp)
            if (i == 0) host.registerTvRightControl(pill)
        }
        studioCard.addView(modeRow, LinearLayout.LayoutParams(-1, -2))

        // Strength pills when glow is active
        if (mode == Prefs.BG_MODE_ADAPTIVE || mode == Prefs.BG_MODE_GRADIENT) {
            a.gap(studioCard, 14)
            val strengthRow = a.row()
            strengthRow.clipChildren = false
            strengthRow.clipToPadding = false
            val sLabel = a.text("柔光浓度", 13.5f, 0xc8ebebf5.toInt())
            val slp = LinearLayout.LayoutParams(-2, -2)
            slp.rightMargin = a.dp(14f)
            strengthRow.addView(sLabel, slp)
            val activeIdx = when {
                currentStrength <= 50 -> 0
                currentStrength <= 85 -> 1
                else -> 2
            }
            for (i in STRENGTH_LABELS.indices) {
                val value = STRENGTH_VALUES[i]
                val sb = host.makeStudioPill(
                    STRENGTH_LABELS[i],
                    "tv-glow-strength:$value",
                    activeIdx == i
                ) {
                    prefs.edit().putInt(Prefs.TV_AMBIENT_PERCENT, value).apply()
                    a.homeAmbient?.setStrength(Prefs.tvAmbientStrength(value))
                    a.refresh()
                }
                val lp = LinearLayout.LayoutParams(-2, a.dp(36f))
                if (i > 0) lp.leftMargin = a.dp(8f)
                strengthRow.addView(sb, lp)
                if (i == 0) host.registerTvRightControl(sb)
            }
            studioCard.addView(strengthRow, LinearLayout.LayoutParams(-1, -2))
        }

        val studioLp = LinearLayout.LayoutParams(-1, -2)
        studioLp.bottomMargin = a.dp(20f)
        body.addView(studioCard, studioLp)

        // Card 2: Apple TV Soft Glow Preset Grid (2x3) + Custom Color Tuner
        if (!compact || mode == Prefs.BG_MODE_GRADIENT) {
            val themeCard = a.vertical()
            themeCard.clipChildren = false
            themeCard.clipToPadding = false
            themeCard.setPadding(a.dp(22f), a.dp(20f), a.dp(22f), a.dp(20f))
            themeCard.background =
                TvV17Surface.rounded(0x991a1f29.toInt(), a.dp(18f).toFloat(), 0x24ffffff, a.dp(1f))

            val themeHead = a.row()
            themeHead.gravity = Gravity.CENTER_VERTICAL
            val themeTitle = a.text("客厅全局渐变柔光主题", 15.5f, MainActivity.WHITE)
            themeTitle.setTypeface(null, Typeface.BOLD)
            themeHead.addView(themeTitle, LinearLayout.LayoutParams(0, -2, 1f))
            val customBtn = host.makeStudioPill(
                "自定义颜色调节",
                "tv-glow-custom-tuner",
                mode == Prefs.BG_MODE_GRADIENT && currentPreset == HomeAmbient.PRESET_CUSTOM
            ) {
                KinoAppearanceStudioUiSupport.showCustomGlowTunerDialog(host)
            }
            themeHead.addView(customBtn, LinearLayout.LayoutParams(-2, a.dp(38f)))
            themeCard.addView(themeHead, LinearLayout.LayoutParams(-1, -2))
            a.gap(themeCard, 16)

            for (r in 0 until 2) {
                val gridRow = a.row()
                gridRow.clipChildren = false
                gridRow.clipToPadding = false
                for (c in 0 until 3) {
                    val idx = r * 3 + c
                    if (idx >= HomeAmbient.PRESET_NAMES.size) continue
                    val isSelected = mode == Prefs.BG_MODE_GRADIENT && currentPreset == idx
                    val swatch = KinoAppearanceStudioUiSupport.buildGlowPresetCard(
                        host,
                        idx,
                        HomeAmbient.PRESET_NAMES[idx],
                        HomeAmbient.PRESET_SUBTITLES[idx],
                        HomeAmbient.PRESET_LEFT[idx],
                        HomeAmbient.PRESET_RIGHT[idx],
                        isSelected
                    )
                    val lp = LinearLayout.LayoutParams(0, -2, 1f)
                    if (c < 2) lp.rightMargin = a.dp(14f)
                    gridRow.addView(swatch, lp)
                    if (c == 0) host.registerTvRightControl(swatch)
                }
                val rowLp = LinearLayout.LayoutParams(-1, -2)
                if (r == 0) rowLp.bottomMargin = a.dp(14f)
                themeCard.addView(gridRow, rowLp)
            }

            val themeLp = LinearLayout.LayoutParams(-1, -2)
            themeLp.bottomMargin = a.dp(20f)
            body.addView(themeCard, themeLp)
        }
    }

    @JvmStatic
    fun wallpaper(host: SettingsScreen) {
        val a = host.a ?: return
        host.page("首页壁纸", "支持手机扫码上传本地高清图片、Apple TV 柔光渐变主题、自定义双色调节与剧集封面色调自适应。")
        if (a.isTvDevice()) {
            addTvBackgroundStudioInline(host, false)
            host.link(
                "手机扫码上传替换壁纸",
                "同一 Wi-Fi 下手机扫码，直接从相册选图传到电视",
                "wallpaper-qr-upload"
            ) {
                WallpaperUploadDialog(a) { a.refresh() }.show()
            }
        }
        host.link("选择本地图片", "JPG、PNG、WebP", "wallpaper-file") {
            host.pick(44, "image/*", false)
        }
        host.link("从图片地址导入", "输入你自己的 HTTP / HTTPS 图片地址", "wallpaper-url") {
            host.wallpaperUrl()
        }
        host.ints(
            "壁纸压暗",
            Prefs.WALLPAPER_DIM,
            arrayOf("轻 · 40%", "适中 · 60%", "深 · 80%"),
            intArrayOf(40, 60, 80),
            60
        )
        host.link(
            "切换为封面自适应柔光",
            "跟随首页选中的剧集封面主色调自动渲染柔光背景",
            "wallpaper-reset"
        ) {
            host.applyTvBackgroundMode(Prefs.BG_MODE_ADAPTIVE)
        }
        if (File(a.filesDir, "wallpaper.jpg").exists()) {
            host.link(
                "启用已保存的图片壁纸",
                "使用上次上传或导入的图片",
                "wallpaper-enable"
            ) {
                host.applyTvBackgroundMode(Prefs.BG_MODE_WALLPAPER)
            }
        }
    }
}
