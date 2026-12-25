// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

internal object KinoPhoneConfigLanAndQrSupport {
    @JvmStatic
    @Throws(Exception::class)
    fun lanAddress(): String {
        val enumIfs = NetworkInterface.getNetworkInterfaces() ?: throw IOException("No LAN address")
        val interfaces = Collections.list(enumIfs)
        interfaces.sortWith(
            Comparator { a, b ->
                val pa =
                    if (a.name.startsWith("wlan")) 0 else if (a.name.startsWith("eth")) 1 else 2
                val pb =
                    if (b.name.startsWith("wlan")) 0 else if (b.name.startsWith("eth")) 1 else 2
                pa.compareTo(pb)
            },
        )
        for (network in interfaces) {
            if (network.isUp && !network.isLoopback) {
                for (ip in Collections.list(network.inetAddresses)) {
                    if (ip is Inet4Address && ip.isSiteLocalAddress) {
                        val host = ip.hostAddress
                        if (host != null) return host
                    }
                }
            }
        }
        throw IOException("No LAN address")
    }

    @JvmStatic
    @Throws(Exception::class)
    fun renderQrBitmap(payload: String, qrSize: Int): Bitmap {
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, qrSize, qrSize)
        val pixels = IntArray(qrSize * qrSize)
        for (y in 0 until qrSize) {
            val rowOffset = y * qrSize
            for (x in 0 until qrSize) {
                pixels[rowOffset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        return Bitmap.createBitmap(pixels, qrSize, qrSize, Bitmap.Config.ARGB_8888)
    }

    @JvmStatic
    fun wrapQrQuietZone(a: com.poixtig.kino.core.KinoAppHost, qr: ImageView, qrSize: Int): View {
        val frame = FrameLayout(a.asActivity())
        val quiet = GradientDrawable()
        quiet.setColor(Color.WHITE)
        quiet.cornerRadius = a.dpPx(12f).toFloat()
        frame.background = quiet
        val pad = a.dpPx(8f)
        frame.setPadding(pad, pad, pad, pad)
        frame.addView(qr, FrameLayout.LayoutParams(qrSize, qrSize))
        return frame
    }

    @JvmStatic
    fun formatMergeToast(appendMerge: Boolean, sourceCount: Int, siteCount: Int): String {
        return if (appendMerge) {
            "已导入 $sourceCount 个源并自动分组（共 $siteCount 条线路）"
        } else {
            "已切换为新片源（共 $siteCount 条线路，旧源已保留在管理订阅源）"
        }
    }
}
