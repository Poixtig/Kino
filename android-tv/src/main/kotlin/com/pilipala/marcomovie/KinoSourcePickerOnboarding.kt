// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * First-launch onboarding dialog and monochrome vector toolbar icons extracted from [SourcePicker].
 * Reuses cached [Path] instances inside custom [Drawable]s to avoid per-frame allocations during
 * TV focus transitions.
 */
internal object KinoSourcePickerOnboarding {

    @JvmStatic
    fun showWelcomeOnboarding(a: MainActivity?) {
        if (a == null || a.isFinishing) return
        val root = a.vertical()
        root.setPadding(a.dp(24f), a.dp(18f), a.dp(24f), a.dp(18f))

        val badge: TextView = a.text("首次配置向导", TvDesignTokens.CAPTION_META_SP, TvDesignTokens.TEXT_TERTIARY)
        badge.setTypeface(null, Typeface.BOLD)
        root.addView(badge)

        val headline: TextView = a.text("先导入你的片源吧", 20f, TvDesignTokens.TEXT_PRIMARY)
        headline.setTypeface(null, Typeface.BOLD)
        val hlLp = LinearLayout.LayoutParams(-1, -2)
        hlLp.topMargin = a.dp(6f)
        root.addView(headline, hlLp)

        val desc: TextView =
            a.text(
                "当前还未添加影视订阅或接口。推荐用手机扫码一次性推送多个源链接，也可以直接用遥控器粘贴地址或导入本地配置文件。",
                13.5f,
                0xffcfcfd6.toInt(),
            )
        desc.setLineSpacing(a.dp(3f).toFloat(), 1.0f)
        val descLp = LinearLayout.LayoutParams(-1, -2)
        descLp.topMargin = a.dp(8f)
        descLp.bottomMargin = a.dp(16f)
        root.addView(desc, descLp)

        val holder = arrayOfNulls<AppDialog>(1)
        val btnQr =
            SourcePicker.createLightweightPillButton(
                a,
                "手机扫码导入与配置（推荐）",
                "onboarding-qr-import",
                15f,
                true,
                18,
                12,
                48,
            )
        val btnInput =
            SourcePicker.createLightweightPillButton(
                a,
                "遥控器输入 / 粘贴链接导入",
                "onboarding-text-import",
                14.5f,
                false,
                18,
                11,
                46,
            )
        val btnManage =
            SourcePicker.createLightweightPillButton(
                a,
                "进入多仓与订阅管理",
                "onboarding-manage-subs",
                14f,
                false,
                18,
                10,
                44,
            )

        val btns = arrayOf(btnQr, btnInput, btnManage)
        for (i in btns.indices) {
            val b = btns[i]
            val primary = i == 0
            b.gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            val blp = LinearLayout.LayoutParams(-1, -2)
            if (i > 0) blp.topMargin = a.dp(10f)
            root.addView(b, blp)
            applyOnboardingButtonStyle(a, b, false, primary)
            b.setOnFocusChangeListener { _, hasFocus ->
                applyOnboardingButtonStyle(a, b, hasFocus, primary)
            }
        }

        btnQr.setOnClickListener {
            holder[0]?.dismiss()
            TvRemoteConfigDialog.show(
                a,
                Runnable {
                    if (a.config != null) a.refresh()
                },
                "subs",
            )
        }
        btnInput.setOnClickListener {
            holder[0]?.dismiss()
            a.importDialog()
        }
        btnManage.setOnClickListener {
            holder[0]?.dismiss()
            SourcePicker.showManageSubscriptions(a)
        }

        val dialog =
            AppDialog.Builder(a)
                .setTitle("开始配置片源")
                .setView(root)
                .setNegativeButton("稍后配置（进入订阅页）") { _, _ ->
                    if (a.config == null && !a.isFinishing) {
                        SourcePicker.showManageSubscriptions(a)
                    }
                }
                .create()
        holder[0] = dialog
        dialog.show()
        btnQr.post { btnQr.requestFocus() }
    }

    private fun applyOnboardingButtonStyle(
        a: MainActivity,
        b: Button?,
        focused: Boolean,
        primary: Boolean,
    ) {
        if (b == null) return
        val gd = GradientDrawable()
        gd.cornerRadius = a.dp(12f).toFloat()
        if (focused) {
            gd.setColor(MainActivity.WHITE)
            gd.setStroke(a.dp(1f), MainActivity.WHITE)
            b.setTextColor(0xff0b0f14.toInt())
        } else {
            gd.setColor(if (primary) 0x33ffffff else 0x1effffff)
            gd.setStroke(max(1, a.dp(1f)), if (primary) 0x66ffffff else 0x33ffffff)
            b.setTextColor(0xfff4f6fa.toInt())
        }
        b.background = gd
    }

    /** Pure-code monochrome shield-check vector icon for 一键核验 (zero emoji). */
    @JvmStatic
    fun createVerifyVectorIcon(ctx: Context?, tintColor: Int): Drawable {
        val d =
            if (ctx != null && ctx.resources != null) {
                max(1f, ctx.resources.displayMetrics.density)
            } else {
                2f
            }
        val size = max(16, (15f * d).roundToInt())
        val dr =
            object : Drawable() {
                private val p =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        strokeWidth = max(1.6f, 1.55f * d)
                        this.color = tintColor
                    }
                private val shield = Path()
                private val check = Path()
                private var lastLeft = Int.MIN_VALUE
                private var lastTop = Int.MIN_VALUE
                private var lastWidth = -1
                private var lastHeight = -1

                override fun draw(c: Canvas) {
                    val b = bounds
                    val bw = b.width()
                    val bh = b.height()
                    if (bw <= 0 || bh <= 0) return
                    if (b.left != lastLeft ||
                        b.top != lastTop ||
                        bw != lastWidth ||
                        bh != lastHeight
                    ) {
                        lastLeft = b.left
                        lastTop = b.top
                        lastWidth = bw
                        lastHeight = bh
                        val w = bw.toFloat()
                        val h = bh.toFloat()
                        val ox = b.left.toFloat()
                        val oy = b.top.toFloat()

                        shield.rewind()
                        shield.moveTo(ox + w * 0.50f, oy + h * 0.10f)
                        shield.lineTo(ox + w * 0.84f, oy + h * 0.24f)
                        shield.lineTo(ox + w * 0.84f, oy + h * 0.52f)
                        shield.quadTo(
                            ox + w * 0.84f,
                            oy + h * 0.78f,
                            ox + w * 0.50f,
                            oy + h * 0.90f,
                        )
                        shield.quadTo(
                            ox + w * 0.16f,
                            oy + h * 0.78f,
                            ox + w * 0.16f,
                            oy + h * 0.52f,
                        )
                        shield.lineTo(ox + w * 0.16f, oy + h * 0.24f)
                        shield.close()

                        check.rewind()
                        check.moveTo(ox + w * 0.34f, oy + h * 0.52f)
                        check.lineTo(ox + w * 0.46f, oy + h * 0.64f)
                        check.lineTo(ox + w * 0.68f, oy + h * 0.39f)
                    }
                    c.drawPath(shield, p)
                    c.drawPath(check, p)
                }

                override fun setAlpha(alpha: Int) {
                    p.alpha = alpha
                }

                override fun setColorFilter(cf: ColorFilter?) {
                    p.colorFilter = cf
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

                override fun getIntrinsicWidth(): Int = size

                override fun getIntrinsicHeight(): Int = size
            }
        dr.setBounds(0, 0, size, size)
        return dr
    }

    /** Pure-code monochrome broom/sweep vector icon for 一键清理 (zero emoji). */
    @JvmStatic
    fun createCleanupVectorIcon(ctx: Context?, tintColor: Int): Drawable {
        val d =
            if (ctx != null && ctx.resources != null) {
                max(1f, ctx.resources.displayMetrics.density)
            } else {
                2f
            }
        val size = max(16, (15f * d).roundToInt())
        val dr =
            object : Drawable() {
                private val p =
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        strokeWidth = max(1.6f, 1.55f * d)
                        this.color = tintColor
                    }
                private val fan = Path()
                private var lastLeft = Int.MIN_VALUE
                private var lastTop = Int.MIN_VALUE
                private var lastWidth = -1
                private var lastHeight = -1

                override fun draw(c: Canvas) {
                    val b = bounds
                    val bw = b.width()
                    val bh = b.height()
                    if (bw <= 0 || bh <= 0) return
                    val w = bw.toFloat()
                    val h = bh.toFloat()
                    val ox = b.left.toFloat()
                    val oy = b.top.toFloat()
                    // Diagonal broom handle
                    c.drawLine(ox + w * 0.80f, oy + h * 0.14f, ox + w * 0.44f, oy + h * 0.50f, p)
                    // Collar bar
                    c.drawLine(ox + w * 0.30f, oy + h * 0.42f, ox + w * 0.56f, oy + h * 0.68f, p)
                    // Bristle fan (cached by bounds)
                    if (b.left != lastLeft ||
                        b.top != lastTop ||
                        bw != lastWidth ||
                        bh != lastHeight
                    ) {
                        lastLeft = b.left
                        lastTop = b.top
                        lastWidth = bw
                        lastHeight = bh
                        fan.rewind()
                        fan.moveTo(ox + w * 0.30f, oy + h * 0.42f)
                        fan.lineTo(ox + w * 0.14f, oy + h * 0.72f)
                        fan.lineTo(ox + w * 0.36f, oy + h * 0.86f)
                        fan.lineTo(ox + w * 0.56f, oy + h * 0.68f)
                    }
                    c.drawPath(fan, p)
                    // Inner bristle line
                    c.drawLine(ox + w * 0.38f, oy + h * 0.56f, ox + w * 0.25f, oy + h * 0.79f, p)
                }

                override fun setAlpha(alpha: Int) {
                    p.alpha = alpha
                }

                override fun setColorFilter(cf: ColorFilter?) {
                    p.colorFilter = cf
                }

                @Suppress("OVERRIDE_DEPRECATION")
                override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

                override fun getIntrinsicWidth(): Int = size

                override fun getIntrinsicHeight(): Int = size
            }
        dr.setBounds(0, 0, size, size)
        return dr
    }

    @JvmStatic
    fun attachTopToolVectorIcon(
        a: MainActivity?,
        button: Button?,
        isVerify: Boolean,
        focused: Boolean,
    ) {
        if (a == null || button == null) return
        val color = if (focused) 0xff0b0f14.toInt() else 0xfff4f6fa.toInt()
        val icon =
            if (isVerify) createVerifyVectorIcon(a, color) else createCleanupVectorIcon(a, color)
        button.setCompoundDrawables(icon, null, null, null)
        button.compoundDrawablePadding = a.dp(6f)
    }
}
