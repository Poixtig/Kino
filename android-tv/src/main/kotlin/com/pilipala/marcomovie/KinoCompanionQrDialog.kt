// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Window
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Companion pairing QR code dialog and bitmap renderer extracted from [KinoCompanionServer]. */
internal object KinoCompanionQrDialog {

    internal fun show(a: MainActivity, url: String) {
        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = a.dp(24f)
            setPadding(pad, a.dp(20f), pad, a.dp(20f))
            background = GradientDrawable().apply {
                setColor(0xff141821.toInt())
                cornerRadius = a.dp(18f).toFloat()
                setStroke(a.dp(1f), 0x33ffffff)
            }
        }

        val title = TextView(a).apply {
            text = "Kino 手机全局伴侣"
            setTextColor(0xfff5f7fb.toInt())
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title)

        val subtitle = TextView(a).apply {
            text = "扫码一次并收藏书签，以后在电视任何页面免重扫：搜索、遥控、推送影视/直播源、焦点输入框填字全通用"
            setTextColor(0xffa7b2c6.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, a.dp(8f), 0, a.dp(14f))
        }
        root.addView(subtitle)

        if (url.isNotEmpty()) {
            val qrSize = a.dp(210f)
            val qrBmp = generateQrBitmap(url, qrSize)
            if (qrBmp != null) {
                val img = ImageView(a).apply {
                    setImageBitmap(qrBmp)
                    val p = a.dp(10f)
                    setPadding(p, p, p, p)
                    background = GradientDrawable().apply {
                        setColor(Color.WHITE)
                        cornerRadius = a.dp(12f).toFloat()
                    }
                }
                val lp = LinearLayout.LayoutParams(qrSize, qrSize).apply {
                    bottomMargin = a.dp(12f)
                }
                root.addView(img, lp)
            }
            val urlView = TextView(a).apply {
                text = url.substringBefore("?") + "（已启用配对令牌，请扫码访问）"
                setTextColor(0xFFE8ECF2.toInt())
                textSize = 15f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                isSingleLine = false
                maxLines = 3
                setPadding(0, 0, 0, a.dp(14f))
            }
            root.addView(urlView)
        } else {
            val err = TextView(a).apply {
                text = "未检测到局域网 Wi-Fi / 有线 IP，请确认电视与手机在同一网络后重试。"
                setTextColor(0xfff87171.toInt())
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, a.dp(12f), 0, a.dp(16f))
            }
            root.addView(err)
        }

        val closeBtn = Button(a).apply {
            text = "关闭（服务保持后台运行）"
            setTextColor(0xff14161b.toInt())
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(0xfff5f7fb.toInt())
                cornerRadius = a.dp(10f).toFloat()
            }
            setPadding(a.dp(22f), a.dp(10f), a.dp(22f), a.dp(10f))
            setOnClickListener { dialog.dismiss() }
        }
        root.addView(closeBtn)

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        closeBtn.requestFocus()
    }

    private fun generateQrBitmap(content: String, sizePx: Int): Bitmap? {
        return try {
            val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx)
            val w = matrix.width
            val h = matrix.height
            val pixels = IntArray(w * h)
            for (y in 0 until h) {
                val offset = y * w
                for (x in 0 until w) {
                    pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565).apply {
                setPixels(pixels, 0, w, 0, 0, w, h)
            }
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
}
