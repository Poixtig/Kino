// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.widget.Button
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
        if (a == null || a.isFinishing || a.isDestroyed) return
        val rows = listOf(
            com.poixtig.kino.compose.KinoComposeOpsToolModals.LiveActionRow(
                id = "onboarding-qr-import",
                title = "手机扫码导入与配置",
                badge = "推荐",
                highlighted = true,
            ),
            com.poixtig.kino.compose.KinoComposeOpsToolModals.LiveActionRow(
                id = "onboarding-text-import",
                title = "遥控器输入 / 粘贴链接导入",
                badge = "输入",
                highlighted = false,
            ),
            com.poixtig.kino.compose.KinoComposeOpsToolModals.LiveActionRow(
                id = "onboarding-manage-subs",
                title = "进入多仓与订阅管理",
                badge = "管理",
                highlighted = false,
            ),
        )
        var dlgRef: android.app.Dialog? = null
        dlgRef = com.poixtig.kino.compose.KinoComposeOpsToolModals.showLiveActionListModal(
            a = a,
            title = "先导入你的片源吧",
            buildSummary = {
                "当前还未添加影视订阅或接口。推荐用手机扫码一次性推送多个源链接，也可以直接用遥控器粘贴地址或导入本地配置文件。"
            },
            buildRows = { rows },
            onRowClick = { idx, _ ->
                TvDialogFocusCoordinator.safeDismiss(dlgRef)
                when (idx) {
                    0 -> TvRemoteConfigDialog.show(
                        a,
                        Runnable { if (a.config != null) a.refresh() },
                        "subs",
                    )
                    1 -> a.importDialog()
                    2 -> SourcePicker.showManageSubscriptions(a)
                }
            },
            negativeLabel = "稍后配置（进入订阅页）",
            onCancel = {
                if (a.config == null && !a.isFinishing && !a.isDestroyed) {
                    SourcePicker.showManageSubscriptions(a)
                }
            },
        )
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
