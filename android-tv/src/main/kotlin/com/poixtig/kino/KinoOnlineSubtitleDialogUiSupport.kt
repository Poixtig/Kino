// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.widget.Button
import android.widget.LinearLayout
import com.poixtig.kino.core.KinoAppHost

/**
 * Filtering, pill/chip styling, and short-label helpers extracted from [TvOnlineSubtitleDialog].
 */
internal object KinoOnlineSubtitleDialogUiSupport {

    @JvmStatic
    fun filterResults(
        all: List<KinoOnlineSubtitleClient.Result>,
        providerKey: String,
        langKey: String,
    ): List<KinoOnlineSubtitleClient.Result> {
        val out = ArrayList<KinoOnlineSubtitleClient.Result>(all.size)
        for (r in all) {
            if (KinoOnlineSubtitleClient.PROVIDER_ALL != providerKey &&
                providerKey != r.provider
            ) {
                continue
            }
            if (KinoOnlineSubtitleClient.LANG_ALL != langKey &&
                langKey != r.langBucket
            ) {
                continue
            }
            out.add(r)
        }
        return out
    }

    @JvmStatic
    fun makeActionChip(a: KinoAppHost, text: String, primary: Boolean): Button {
        val b = Button(a.asActivity())
        b.isAllCaps = false
        b.text = text
        b.textSize = 12f
        b.setTextColor(0xfff5f5f7.toInt())
        b.setTypeface(null, if (primary) Typeface.BOLD else Typeface.NORMAL)
        b.minHeight = 0
        b.minimumHeight = 0
        b.minWidth = 0
        b.minimumWidth = 0
        val padH = a.dpPx(11f)
        val padV = a.dpPx(5f)
        b.setPadding(padH, padV, padH, padV)
        val bg = GradientDrawable()
        bg.cornerRadius = a.dpPx(16f).toFloat()
        bg.setColor(if (primary) 0x36ffffff else 0x18ffffff)
        bg.setStroke(a.dpPx(1f), if (primary) 0x99ffffff.toInt() else 0x2cffffff)
        b.background = bg
        b.setOnFocusChangeListener { _, hasFocus ->
            bg.setColor(
                if (hasFocus) 0x48ffffff else if (primary) 0x36ffffff else 0x18ffffff,
            )
            bg.setStroke(
                a.dpPx(if (hasFocus) 2f else 1f),
                if (hasFocus) 0xffffffff.toInt() else if (primary) 0x99ffffff.toInt() else 0x2cffffff,
            )
        }
        return b
    }

    @JvmStatic
    fun makeFilterPill(a: KinoAppHost, text: String): Button {
        val b = Button(a.asActivity())
        b.isAllCaps = false
        b.text = text
        b.textSize = 12f
        b.minHeight = 0
        b.minimumHeight = 0
        b.minWidth = 0
        b.minimumWidth = 0
        val padH = a.dpPx(11f)
        val padV = a.dpPx(5f)
        b.setPadding(padH, padV, padH, padV)
        return b
    }

    @JvmStatic
    fun stylePill(a: KinoAppHost, b: Button, selected: Boolean, focused: Boolean) {
        val bg = GradientDrawable()
        bg.cornerRadius = a.dpPx(16f).toFloat()
        if (focused) {
            bg.setColor(if (selected) 0x48ffffff else 0x30ffffff)
            bg.setStroke(a.dpPx(2f), 0xffffffff.toInt())
            b.setTextColor(0xfff5f5f7.toInt())
        } else if (selected) {
            bg.setColor(0x36ffffff)
            bg.setStroke(a.dpPx(1f), 0xb8ffffff.toInt())
            b.setTextColor(0xfff5f5f7.toInt())
        } else {
            bg.setColor(0x16ffffff)
            bg.setStroke(a.dpPx(1f), 0x28ffffff)
            b.setTextColor(0xffc7cdd8.toInt())
        }
        b.background = bg
    }

    @JvmStatic
    fun chipLp(a: KinoAppHost, leftMarginDp: Int): LinearLayout.LayoutParams {
        val lp = LinearLayout.LayoutParams(-2, -2)
        if (leftMarginDp > 0) lp.leftMargin = a.dpPx(leftMarginDp.toFloat())
        return lp
    }

    @JvmStatic
    fun trimShort(s: String?, maxLen: Int): String {
        if (s == null) return ""
        return if (s.length > maxLen) "${s.substring(0, maxLen - 1)}…" else s
    }
}
