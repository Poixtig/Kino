// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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

/** Companion pairing QR code dialog with multi-NIC switcher and live phone connection status. */
internal object KinoCompanionQrDialog {

    internal fun show(a: MainActivity, url: String) {
        show(a, if (url.isNotEmpty()) listOf(url) else emptyList())
    }

    internal fun show(a: MainActivity, urls: List<String>) {
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeUtilityModals.showCompanionQr(a, urls, ::generateQrBitmap)
            return
        }
        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = a.dp(24f)
            setPadding(pad, a.dp(20f), pad, a.dp(20f))
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM),
            ).apply {
                cornerRadius = a.dp(TvDesignTokens.RADIUS_MODAL_DP).toFloat()
                setStroke(maxOf(1, a.dp(1f)), TvDesignTokens.STROKE_HAIRLINE)
            }
        }

        val title = TextView(a).apply {
            text = "手机全局伴侣"
            setTextColor(0xfff5f5f7.toInt())
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        root.addView(title)

        val subtitle = TextView(a).apply {
            text = "扫码一次即可在手机端遥控、导出运行日志、推送影视/直播源或同步输入文字"
            setTextColor(0xffa1a1aa.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, a.dp(8f), 0, a.dp(14f))
        }
        root.addView(subtitle)

        val openedAtMs = System.currentTimeMillis()
        var currentIdx = 0
        var qrImageView: ImageView? = null
        var urlView: TextView? = null
        var statusView: TextView? = null
        var switchBtn: Button? = null
        val qrSize = a.dp(210f)

        fun renderCurrentUrl() {
            if (urls.isEmpty()) return
            val targetUrl = urls[currentIdx % urls.size]
            val bmp = generateQrBitmap(targetUrl, qrSize)
            if (bmp != null) {
                qrImageView?.setImageBitmap(bmp)
            }
            val displayBase = targetUrl.substringBefore("?")
            val nicHint = if (urls.size > 1) "（网卡 ${currentIdx + 1}/${urls.size} · 已启用配对令牌）" else "（已启用配对令牌，请扫码访问）"
            urlView?.text = displayBase + nicHint
            switchBtn?.text = "切换网卡地址 (${currentIdx + 1}/${urls.size})"
        }

        if (urls.isNotEmpty()) {
            val img = ImageView(a).apply {
                val p = a.dp(10f)
                setPadding(p, p, p, p)
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    cornerRadius = a.dp(12f).toFloat()
                }
            }
            qrImageView = img
            val lp = LinearLayout.LayoutParams(qrSize, qrSize).apply {
                bottomMargin = a.dp(12f)
            }
            root.addView(img, lp)

            val uv = TextView(a).apply {
                setTextColor(0xffe5e5ea.toInt())
                textSize = 14.5f
                typeface = Typeface.MONOSPACE
                gravity = Gravity.CENTER
                isSingleLine = false
                maxLines = 3
                setPadding(0, 0, 0, a.dp(6f))
            }
            urlView = uv
            root.addView(uv)

            val sv = TextView(a).apply {
                text = "等待手机扫码连接 · 请确认与电视在同一 Wi-Fi / 路由器下"
                setTextColor(0xff9898a0.toInt())
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, a.dp(14f))
            }
            statusView = sv
            root.addView(sv)

            renderCurrentUrl()
        } else {
            val err = TextView(a).apply {
                text = "未检测到局域网 Wi-Fi / 有线 IP，请确认电视与手机在同一网络后重试。"
                setTextColor(TvDesignTokens.TEXT_PRIMARY)
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(0, a.dp(12f), 0, a.dp(16f))
            }
            root.addView(err)
        }

        val btnRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        fun styleDialogBtn(btn: Button, focused: Boolean) {
            btn.elevation = 0f
            btn.setTextColor(if (focused) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_PRIMARY)
            btn.background = TvSurface.rounded(
                if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dp(10f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                if (focused) maxOf(2, a.dp(2f)) else maxOf(1, a.dp(1f)),
            )
            btn.scaleX = if (focused) 1.03f else 1f
            btn.scaleY = if (focused) 1.03f else 1f
        }

        if (urls.size > 1) {
            val sb = Button(a).apply {
                text = "切换网卡地址 (1/${urls.size})"
                textSize = 13.5f
                typeface = Typeface.DEFAULT_BOLD
                isFocusable = true
                UiCompat.setDefaultFocusHighlightEnabled(this, false)
                setPadding(a.dp(16f), a.dp(10f), a.dp(16f), a.dp(10f))
                styleDialogBtn(this, false)
                setOnFocusChangeListener { _, f -> styleDialogBtn(this, f) }
                setOnClickListener {
                    currentIdx = (currentIdx + 1) % urls.size
                    renderCurrentUrl()
                }
            }
            switchBtn = sb
            val slp = LinearLayout.LayoutParams(-2, -2).apply {
                rightMargin = a.dp(12f)
            }
            btnRow.addView(sb, slp)
        }

        val closeBtn = Button(a).apply {
            text = "关闭（服务保持后台运行）"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            setPadding(a.dp(22f), a.dp(10f), a.dp(22f), a.dp(10f))
            styleDialogBtn(this, true)
            setOnFocusChangeListener { _, f -> styleDialogBtn(this, f) }
            setOnClickListener { dialog.dismiss() }
        }
        btnRow.addView(closeBtn)
        root.addView(btnRow)

        val pollStatus = object : Runnable {
            override fun run() {
                if (!dialog.isShowing || a.isFinishing || a.isDestroyed) return
                val last = KinoCompanionServer.lastClientConnectedAt()
                if (last >= openedAtMs) {
                    statusView?.text = "手机已连接 · 局域网通道正常"
                    statusView?.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                    statusView?.typeface = Typeface.DEFAULT_BOLD
                }
                a.ui.postDelayed(this, 1200L)
            }
        }
        dialog.setOnDismissListener {
            a.ui.removeCallbacks(pollStatus)
        }

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        closeBtn.requestFocus()
        if (urls.isNotEmpty()) {
            a.ui.postDelayed(pollStatus, 1200L)
        }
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
