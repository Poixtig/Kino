// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** TV QR-code pairing dialog for uploading a custom home wallpaper from a phone on the same LAN. */
internal class WallpaperUploadDialog(
    @JvmField val a: MainActivity,
    @JvmField val onUploaded: Runnable?
) {
    @JvmField
    var server: WallpaperUploadServer? = null

    @JvmField
    var dialog: android.app.Dialog? = null

    @JvmField
    var companionRouteToken: String? = null

    @JvmField
    var finished: Boolean = false

    @JvmField
    val expiry = Runnable { expire() }

    fun expire() {
        val current = dialog
        if (current != null && current.isShowing) {
            current.dismiss()
            a.toast("壁纸上传二维码已过期，请重新打开")
        }
    }

    fun show() {
        try {
            val ip = PhoneConfigDialog.lanAddress()
            server = WallpaperUploadServer { imageBytes ->
                val latch = CountDownLatch(1)
                val failure = AtomicReference<Exception?>()
                SettingsScreen.saveWallpaper(a, ByteArrayInputStream(imageBytes))
                a.ui.post {
                    try {
                        val srv = server
                        val prefs = a.prefs
                        if (srv == null || srv.closed || a.isFinishing || prefs == null) {
                            throw IOException("Session closed")
                        }
                        prefs.edit()
                            .putInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_WALLPAPER)
                            .putBoolean(Prefs.WALLPAPER_ENABLED, true)
                            .apply()
                        finished = true
                        dialog?.dismiss()
                        if (onUploaded != null) onUploaded.run() else a.refresh()
                        a.toast("壁纸已上传并替换成功")
                    } catch (e: Exception) {
                        failure.set(e)
                    } finally {
                        latch.countDown()
                    }
                }
                if (!latch.await(15, TimeUnit.SECONDS)) {
                    throw IOException("Apply timeout")
                }
                val err = failure.get()
                if (err != null) throw err
            }

            if (!KinoCompanionServer.isRunning()) {
                try {
                    KinoCompanionServer.start(a)
                } catch (_: Exception) {
                }
            }
            val srv = server ?: return
            var urlStr = srv.address(ip)
            if (KinoCompanionServer.isRunning() && srv.port() > 0) {
                companionRouteToken =
                    KinoCompanionServer.registerActiveRoute("wallpaper", "上传首页壁纸", srv.port())
                val cUrl = KinoCompanionServer.currentRouteUrl("wallpaper")
                if (!cUrl.isNullOrEmpty()) urlStr = cUrl
            }
            val panel = a.vertical()
            panel.gravity = Gravity.CENTER_HORIZONTAL
            panel.setPadding(a.dp(8f), a.dp(4f), a.dp(8f), a.dp(4f))

            val note =
                a.text("请确保手机与电视连接同一 Wi-Fi，使用微信或相机扫码后从相册挑选高清图片上传。", 14f, MainActivity.MUTED)
            note.gravity = Gravity.CENTER
            panel.addView(note)
            a.gap(panel, 14)

            val qrSize =
                max(1, min(a.dp(176f), max(a.dp(136f), (a.windowHeight() * 0.30f).roundToInt())))
            val matrix = QRCodeWriter().encode(urlStr, BarcodeFormat.QR_CODE, qrSize, qrSize)
            val pixels = IntArray(qrSize * qrSize)
            for (y in 0 until qrSize) {
                val rowOffset = y * qrSize
                for (x in 0 until qrSize) {
                    pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
                }
            }
            val qrCard = a.vertical()
            qrCard.gravity = Gravity.CENTER
            qrCard.setPadding(a.dp(12f), a.dp(12f), a.dp(12f), a.dp(12f))
            qrCard.background = a.bg(Color.WHITE, 18f)
            val qrBitmap = Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888)
            if (a.isTvDevice()) {
                val created = com.poixtig.kino.compose.KinoComposeUtilityModals.showQrCard(
                    a = a,
                    title = "手机扫码上传首页壁纸",
                    subtitle = "请确保手机与电视连接同一 Wi-Fi，使用微信或相机扫码后从相册挑选高清图片上传。",
                    qrBitmap = qrBitmap,
                    urlDisplay = urlStr,
                    footerTip = "支持 JPG / PNG / WebP（≤ 16 MB）· 二维码 5 分钟内有效",
                    negativeLabel = "关闭",
                    onDismiss = {
                        a.ui.removeCallbacks(expiry)
                        if (finished) a.ui.postDelayed({ close() }, 2000) else close()
                    },
                )
                dialog = created
                a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
                return
            }
            val qr = ImageView(a)
            qr.tag = "wallpaper-upload-qr"
            qr.contentDescription = "手机扫码上传壁纸二维码"
            qr.setImageBitmap(qrBitmap)
            qrCard.addView(qr, LinearLayout.LayoutParams(qrSize, qrSize))
            panel.addView(qrCard, LinearLayout.LayoutParams(-2, -2))

            val urlView = a.text(urlStr, 12f, MainActivity.WHITE)
            urlView.typeface = Typeface.MONOSPACE
            urlView.gravity = Gravity.CENTER
            urlView.setPadding(0, a.dp(12f), 0, 0)
            panel.addView(urlView)

            val tip = a.text("支持 JPG / PNG / WebP（≤ 16 MB）· 二维码 5 分钟内有效", 12f, MainActivity.MUTED)
            tip.gravity = Gravity.CENTER
            tip.setPadding(0, a.dp(6f), 0, 0)
            panel.addView(tip)

            val created =
                AppDialog.Builder(a)
                    .setTitle("手机扫码上传首页壁纸")
                    .setView(panel)
                    .setNegativeButton("关闭", null)
                    .create()
            created.setOnDismissListener {
                a.ui.removeCallbacks(expiry)
                if (finished) a.ui.postDelayed({ close() }, 2000) else close()
            }
            dialog = created
            created.show()
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5))
        } catch (_: Exception) {
            close()
            a.notice("未能获取电视局域网地址，请检查电视 Wi-Fi 或有线网络连接后重试。")
        }
    }

    fun close() {
        a.ui.removeCallbacks(expiry)
        val token = companionRouteToken
        if (!token.isNullOrEmpty()) {
            KinoCompanionServer.clearActiveRoute(token)
            companionRouteToken = null
        }
        server?.close()
        server = null
    }
}
