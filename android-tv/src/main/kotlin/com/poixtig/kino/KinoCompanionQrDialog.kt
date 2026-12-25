// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import com.poixtig.kino.core.KinoAppHost

/** Companion pairing QR code dialog with multi-NIC switcher and live phone connection status. */
internal object KinoCompanionQrDialog {

    internal fun show(a: KinoAppHost, url: String) {
        show(a, if (url.isNotEmpty()) listOf(url) else emptyList())
    }

    internal fun show(a: KinoAppHost, urls: List<String>) {
        com.poixtig.kino.compose.KinoComposeUtilityModals.showCompanionQr(a, urls, ::generateQrBitmap)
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
