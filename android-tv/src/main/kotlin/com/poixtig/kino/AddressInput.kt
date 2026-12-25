// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.KinoAppHost
import android.graphics.drawable.GradientDrawable

/** Local URL keyboard; hardware keyboards and paste remain available. */
internal class AddressInput @JvmOverloads constructor(
    @JvmField val a: KinoAppHost,
    hint: String?,
    value: String?,
    allowMultiline: Boolean = false,
) : LinearLayout(a.asActivity()) {
    @JvmField val input: EditText
    @JvmField var upper: Boolean = false
    @JvmField val keys: LinearLayout
    @JvmField val error: TextView

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        input = EditText(a.asActivity()).apply {
            tag = "address-input"
            if (allowMultiline) {
                isSingleLine = false
                minLines = 1
                maxLines = 4
                inputType =
                    InputType.TYPE_CLASS_TEXT or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        InputType.TYPE_TEXT_VARIATION_URI
            } else {
                isSingleLine = true
                inputType = 17
            }
            textSize = 16f
            setTextColor(0xfff5f5f7.toInt())
            setHintTextColor(0xffa1a1aa.toInt())
            this.hint = hint
            UiCompat.setShowSoftInputOnFocus(this, false)
            setPadding(a.dpPx(14f), a.dpPx(10f), a.dpPx(14f), a.dpPx(10f))
            background = addrBg(a, 0xff36363e.toInt(), 16f)
            setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    this,
                    f,
                    0xff36363e.toInt(),
                    0xff41414a.toInt(),
                    16,
                    0xfff5f5f7.toInt(),
                    0xfff5f5f7.toInt(),
                    true,
                    1.005f,
                )
            }
            setText(value)
            setSelection(length())
            isLongClickable = false
            setTextIsSelectable(false)
        }
        error = addrText(a, "", 12f, 0xffffb4ad.toInt())
        val qrLabel = if (hint != null && hint.contains("wallpaper")) "壁纸图片地址" else "配置地址（支持多行）"
        val inputRow = TvQrInputHelper.wrap(a, input, qrLabel, allowMultiline, false, false) {
            error.text = ""
        }
        addView(
            inputRow,
            LayoutParams(
                -1,
                if (a.isTvMode() || allowMultiline) ViewGroup.LayoutParams.WRAP_CONTENT else a.dpPx(48f),
            ),
        )
        addView(error)
        keys = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.VERTICAL }
        addView(keys)
        rebuild(allowMultiline)
    }

    fun value(): String = input.text.toString().trim()

    fun invalid(message: String) {
        error.text = message
        input.requestFocus()
    }

    fun insert(text: String) {
        val x = maxOf(0, input.selectionStart)
        val y = maxOf(0, input.selectionEnd)
        input.text.replace(minOf(x, y), maxOf(x, y), text)
        error.text = ""
    }

    @JvmOverloads
    fun rebuild(allowMultiline: Boolean = false) {
        keys.removeAllViews()
        if (a.isTvMode()) {
            val chars =
                if (upper) "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789:/.-_?=&%#+@"
                else "abcdefghijklmnopqrstuvwxyz0123456789:/.-_?=&%#+@"
            var i = 0
            while (i < chars.length) {
                val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
                keys.addView(row)
                val end = minOf(chars.length, i + 12)
                for (j in i until end) {
                    val c = chars.substring(j, j + 1)
                    key(row, c) { insert(c) }
                }
                i += 12
            }
        }
        val row = LinearLayout(a.asActivity()).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        keys.addView(row)
        if (a.isTvMode()) {
            key(row, "大小写") {
                upper = !upper
                rebuild(allowMultiline)
                keys.getChildAt(0)?.requestFocus()
            }
        }
        key(row, "https://") { insert("https://") }
        if (allowMultiline) {
            key(row, "换行") { insert("\n") }
        }
        key(row, "删除") {
            val pos = maxOf(0, input.selectionStart)
            if (pos > 0) input.text.delete(pos - 1, pos)
        }
        key(row, "清空") { input.setText("") }
    }

    fun key(row: LinearLayout, label: String, action: Runnable) {
        val button: Button = a.makeHostButton(label, "address-key:$label", action)
        button.textSize = 14f
        button.minWidth = 0
        button.minimumWidth = 0
        button.minHeight = 0
        button.minimumHeight = 0
        button.setPadding(a.dpPx(2f), 0, a.dpPx(2f), 0)
        button.background = addrBg(a, 0xff37373f.toInt(), 12f)
        button.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                button,
                f,
                0xff37373f.toInt(),
                0xfff5f5f7.toInt(),
                12,
                0xfff5f5f7.toInt(),
                0xff101013.toInt(),
                false,
                1.02f,
            )
        }
        val size = LayoutParams(0, a.dpPx(32f), 1f)
        size.setMargins(a.dpPx(2f), a.dpPx(2f), a.dpPx(2f), a.dpPx(2f))
        row.addView(button, size)
    }

    private fun addrBg(host: KinoAppHost, color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = host.dpPx(radius).toFloat()
        }

    private fun addrText(host: KinoAppHost, s: String?, size: Float, color: Int): TextView =
        TextView(host.asActivity()).apply {
            text = s
            setTextColor(color)
            textSize = size
            fontFeatureSettings = "kern"
        }
}
