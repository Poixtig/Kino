// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

/** Local URL keyboard; hardware keyboards and paste remain available. */
internal class AddressInput @JvmOverloads constructor(
    @JvmField val a: MainActivity,
    hint: String?,
    value: String?,
    allowMultiline: Boolean = false,
) : LinearLayout(a) {
    @JvmField val input: EditText
    @JvmField var upper: Boolean = false
    @JvmField val keys: LinearLayout
    @JvmField val error: TextView

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        input = EditText(a).apply {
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
            setTextColor(MainActivity.WHITE)
            setHintTextColor(MainActivity.MUTED)
            this.hint = hint
            UiCompat.setShowSoftInputOnFocus(this, false)
            setPadding(a.dp(14f), a.dp(10f), a.dp(14f), a.dp(10f))
            background = a.bg(0xff36363e.toInt(), 16f)
            setOnFocusChangeListener { _, f ->
                FocusMotion.style(
                    a,
                    this,
                    f,
                    0xff36363e.toInt(),
                    0xff41414a.toInt(),
                    16,
                    MainActivity.WHITE,
                    MainActivity.WHITE,
                    true,
                    1.005f,
                )
            }
            setText(value)
            setSelection(length())
            isLongClickable = false
            setTextIsSelectable(false)
        }
        error = a.text("", 12f, 0xffffb4ad.toInt())
        val qrLabel = if (hint != null && hint.contains("wallpaper")) "壁纸图片地址" else "配置地址（支持多行）"
        val inputRow = TvQrInputHelper.wrap(a, input, qrLabel, allowMultiline, false, false) {
            error.text = ""
        }
        addView(
            inputRow,
            LayoutParams(
                -1,
                if (a.isTvDevice() || allowMultiline) ViewGroup.LayoutParams.WRAP_CONTENT else a.dp(48f),
            ),
        )
        addView(error)
        keys = a.vertical()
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
        if (a.isTvDevice()) {
            val chars =
                if (upper) "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789:/.-_?=&%#+@"
                else "abcdefghijklmnopqrstuvwxyz0123456789:/.-_?=&%#+@"
            var i = 0
            while (i < chars.length) {
                val row = a.row()
                keys.addView(row)
                val end = minOf(chars.length, i + 12)
                for (j in i until end) {
                    val c = chars.substring(j, j + 1)
                    key(row, c) { insert(c) }
                }
                i += 12
            }
        }
        val row = a.row()
        keys.addView(row)
        if (a.isTvDevice()) {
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
        val button: Button = a.button(label, "address-key:$label", action)
        button.textSize = 14f
        button.minWidth = 0
        button.minimumWidth = 0
        button.minHeight = 0
        button.minimumHeight = 0
        button.setPadding(a.dp(2f), 0, a.dp(2f), 0)
        button.background = a.bg(0xff37373f.toInt(), 12f)
        button.setOnFocusChangeListener { _, f ->
            FocusMotion.style(
                a,
                button,
                f,
                0xff37373f.toInt(),
                MainActivity.WHITE,
                12,
                MainActivity.WHITE,
                MainActivity.DARK,
                false,
                1.02f,
            )
        }
        val size = LayoutParams(0, a.dp(32f), 1f)
        size.setMargins(a.dp(2f), a.dp(2f), a.dp(2f), a.dp(2f))
        row.addView(button, size)
    }
}
