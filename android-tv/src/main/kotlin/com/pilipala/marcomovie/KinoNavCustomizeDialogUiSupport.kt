// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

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
        a: MainActivity,
        module: TvNavConfig.Module,
        onConfirm: MainActivity.Done<String>?,
    ) {
        val box = a.vertical()
        val input = EditText(a)
        input.setText(module.label)
        input.hint = "默认：${module.defaultLabel}（最多 ${TvNavConfig.MAX_LABEL_LEN} 字）"
        input.setTextColor(MainActivity.WHITE)
        input.setHintTextColor(0x88cfcfd6.toInt())
        input.setSingleLine(true)
        input.filters = arrayOf<InputFilter>(InputFilter.LengthFilter(TvNavConfig.MAX_LABEL_LEN))
        input.setPadding(a.dp(12f), a.dp(10f), a.dp(12f), a.dp(10f))
        val bg = GradientDrawable()
        bg.setColor(0x28ffffff)
        bg.cornerRadius = a.dp(12f).toFloat()
        bg.setStroke(maxOf(1, a.dp(1f)), 0x44ffffff)
        input.background = bg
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
    fun styleRowBtn(a: MainActivity, btn: Button, focused: Boolean, grabbed: Boolean) {
        val bg = GradientDrawable()
        bg.cornerRadius = a.dp(10f).toFloat()
        when {
            focused -> {
                bg.setColor(if (grabbed) 0xFFF2F4F8.toInt() else TvV17Theme.FOCUS)
                btn.setTextColor(TvV17Theme.FOCUS_TEXT)
            }
            grabbed -> {
                bg.setColor(0x40FFFFFF)
                bg.setStroke(maxOf(1, a.dp(1.2f)), 0xAAFFFFFF.toInt())
                btn.setTextColor(0xffffffff.toInt())
            }
            else -> {
                bg.setColor(0x4a1b222e)
                btn.setTextColor(TvV17Theme.TEXT)
            }
        }
        btn.background = bg
    }

    @JvmStatic
    fun styleSwitchCapsule(a: MainActivity, wrap: View, focused: Boolean) {
        if (focused) {
            val ring = GradientDrawable()
            ring.setColor(0x28ffffff)
            ring.cornerRadius = a.dp(999f).toFloat()
            ring.setStroke(maxOf(2, a.dp(1.6f)), 0xfff5f5f7.toInt())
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
        a: MainActivity,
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
        val r = a.dp(10f).toFloat()
        bounds.set(0f, 0f, w, h)

        bgPaint.style = Paint.Style.FILL
        bgPaint.color = if (focused) TvV17Theme.FOCUS else 0x4a1b222e
        c.drawRoundRect(bounds, r, r, bgPaint)

        if (!focused) {
            strokePaint.strokeWidth = maxOf(1f, a.dp(0.9f).toFloat())
            strokePaint.color = 0x20ffffff
            val inset = strokePaint.strokeWidth * 0.5f
            bounds.set(inset, inset, w - inset, h - inset)
            c.drawRoundRect(bounds, r, r, strokePaint)
        }

        val side = minOf(w, h)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val u = side * 0.25f

        iconPaint.strokeWidth = maxOf(1.8f, side * 0.062f)
        iconPaint.color = if (focused) TvV17Theme.FOCUS_TEXT else 0xdce2ebf7.toInt()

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
