// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.text.InputFilter
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoAppHost

/**
 * Navigation customizer dialog formatting, rename prompt, focus styling, and pencil icon
 * drawing helpers extracted from [TvNavCustomizeDialog].
 */
internal object KinoNavCustomizeDialogUiSupport {

    @JvmStatic
    fun findModuleByKey(
        mods: List<TvNavConfig.Module>?,
        key: String?,
    ): TvNavConfig.Module? {
        if (mods == null || key == null) return null
        for (m in mods) {
            if (m != null && key == m.key) return m
        }
        return null
    }

    @JvmStatic
    fun formatRowTitle(idx: Int, m: TvNavConfig.Module, isGrabbed: Boolean): String {
        return "${idx + 1}  ${m.label}" +
            (if (m.isCustomizedName()) "（${m.defaultLabel}）" else "") +
            (if (isGrabbed) "  · 排序中 ↑↓" else "")
    }

    @JvmStatic
    fun showRenameDialog(
        a: KinoAppHost,
        module: TvNavConfig.Module,
        onConfirm: ((String) -> Unit)?,
    ) {
        val box = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        val input = EditText(a.asActivity())
        input.setText(module.label)
        input.hint = "默认：${module.defaultLabel}（最多 ${TvNavConfig.MAX_LABEL_LEN} 字）"
        input.setTextColor(0xfff5f5f7.toInt())
        input.setHintTextColor(0x88cfcfd6.toInt())
        input.setSingleLine(true)
        input.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(TvNavConfig.MAX_LABEL_LEN))
        input.setPadding(a.dpPx(12f), a.dpPx(10f), a.dpPx(12f), a.dpPx(10f))
        fun styleInput(focused: Boolean) {
            input.background = TvSurface.rounded(
                if (focused) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dpPx(12f).toFloat(),
                if (focused) TvDesignTokens.STROKE_SPECULAR else TvDesignTokens.STROKE_HAIRLINE,
                if (focused) maxOf(2, a.dpPx(1.5f)) else maxOf(1, a.dpPx(1f)),
            )
        }
        styleInput(false)
        input.setOnFocusChangeListener { _, f -> styleInput(f) }
        val wrapped = TvQrInputHelper.wrap(a, input, "修改「${module.defaultLabel}」显示名称")
        box.addView(wrapped, LinearLayout.LayoutParams(-1, -2))

        AppDialog.Builder(a)
            .setTitle("修改「${module.defaultLabel}」名称")
            .setMessage("留空将自动恢复为默认名称「${module.defaultLabel}」。")
            .setView(box)
            .setNegativeButton("取消", null)
            .setPositiveButton("保存") { _, _ ->
                val value = input.text?.toString() ?: ""
                if (onConfirm != null) {
                    try {
                        onConfirm.accept(value)
                    } catch (_: Exception) {
                    }
                }
            }
            .show()
    }

    @JvmStatic
    fun styleRowBtn(a: KinoAppHost, btn: Button, focused: Boolean, grabbed: Boolean) {
        btn.elevation = 0f
        val bg = GradientDrawable()
        bg.cornerRadius = a.dpPx(10f).toFloat()
        when {
            focused -> {
                bg.setColor(TvDesignTokens.FOCUS_FILL_PEARL)
                bg.setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
                btn.setTextColor(TvDesignTokens.TEXT_ON_FOCUS)
            }
            grabbed -> {
                bg.setColor(TvDesignTokens.SURFACE_GLASS_HIGH)
                bg.setStroke(maxOf(2, a.dpPx(1.5f)), TvDesignTokens.FOCUS_RIM_WHITE)
                btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            }
            else -> {
                bg.setColor(TvDesignTokens.SURFACE_GLASS_LOW)
                bg.setStroke(maxOf(1, a.dpPx(1f)), TvDesignTokens.STROKE_HAIRLINE)
                btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
            }
        }
        btn.background = bg
    }

    @JvmStatic
    fun styleSwitchCapsule(a: KinoAppHost, wrap: View, focused: Boolean) {
        wrap.elevation = 0f
        if (focused) {
            val ring = GradientDrawable()
            ring.setColor(TvDesignTokens.SURFACE_GLASS_HIGH)
            ring.cornerRadius = a.dpPx(999f).toFloat()
            ring.setStroke(maxOf(2, a.dpPx(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            wrap.background = ring
            wrap.scaleX = 1.06f
            wrap.scaleY = 1.06f
        } else {
            wrap.background = null
            wrap.scaleX = 1f
            wrap.scaleY = 1f
        }
    }

    @JvmStatic
    fun drawEditIcon(
        a: KinoAppHost,
        c: Canvas,
        w: Float,
        h: Float,
        focused: Boolean,
        bgPaint: Paint,
        strokePaint: Paint,
        iconPaint: Paint,
        bounds: RectF,
        pencilPath: Path,
    ) {
        if (w <= 0f || h <= 0f) return
        val r = a.dpPx(10f).toFloat()
        bounds.set(0f, 0f, w, h)

        bgPaint.style = Paint.Style.FILL
        bgPaint.color = if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW
        c.drawRoundRect(bounds, r, r, bgPaint)

        if (!focused) {
            strokePaint.strokeWidth = maxOf(1f, a.dpPx(1f).toFloat())
            strokePaint.color = TvDesignTokens.STROKE_HAIRLINE
            val inset = strokePaint.strokeWidth * 0.5f
            bounds.set(inset, inset, w - inset, h - inset)
            c.drawRoundRect(bounds, r, r, strokePaint)
        }

        val side = minOf(w, h)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val u = side * 0.25f

        iconPaint.strokeWidth = maxOf(1.8f, side * 0.062f)
        iconPaint.color = if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY

        pencilPath.reset()
        pencilPath.moveTo(cx - u * 0.85f, cy + u * 0.82f)
        pencilPath.lineTo(cx - u * 0.62f, cy + u * 0.16f)
        pencilPath.lineTo(cx + u * 0.44f, cy - u * 0.90f)
        pencilPath.lineTo(cx + u * 0.90f, cy - u * 0.44f)
        pencilPath.lineTo(cx - u * 0.16f, cy + u * 0.62f)
        pencilPath.close()
        c.drawPath(pencilPath, iconPaint)

        c.drawLine(cx + u * 0.18f, cy - u * 0.64f, cx + u * 0.64f, cy - u * 0.18f, iconPaint)
        c.drawLine(cx + u * 0.12f, cy + u * 0.86f, cx + u * 0.92f, cy + u * 0.86f, iconPaint)
    }
}
