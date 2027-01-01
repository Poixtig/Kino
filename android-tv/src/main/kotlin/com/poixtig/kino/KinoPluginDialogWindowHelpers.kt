// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.os.Build
import android.view.View
import android.view.ViewGroup
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure window ownership detection, global window enumeration, and dialog geometry helpers
 * extracted from [PluginDialogStyler].
 */
object KinoPluginDialogWindowHelpers {

    private val APP_OWNED_TAGS = setOf(
        "app-dialog",
        "source-picker",
        "detail-all-source-search-dialog",
        "tv-live-channel-drawer",
        "tv-playback-side-drawer",
        "kino-compose-view",
        "kino-launch-splash",
        "player-bubble",
        "mobile-drawer",
        "account-panel",
        "netdisk-qr-bubble",
    )

    @JvmStatic
    fun isAppOwnedTagValue(tag: Any?): Boolean {
        if (tag == null) return false
        if (tag in APP_OWNED_TAGS || TvQrInputHelper.TAG_QR_BUBBLE == tag) return true
        return tag is String && (
            tag.startsWith("kino-") ||
                tag.startsWith("compose-") ||
                tag.startsWith("tv-")
            )
    }

    @JvmStatic
    fun isInjectedHelperClass(className: String?, tag: Any?): Boolean {
        if (TvQrInputHelper.TAG_WRAPPED_INPUT == tag || TvQrInputHelper.TAG_QR_BUTTON == tag) {
            return true
        }
        return className != null && className.startsWith("com.poixtig.kino.TvQrInputHelper")
    }

    @JvmStatic
    fun containsAppOwnedMarker(v: View?, depth: Int): Boolean {
        if (v == null || depth > 8) return false
        val tag = v.tag
        if (isAppOwnedTagValue(tag)) return true
        val className = v.javaClass.name
        if (isInjectedHelperClass(className, tag)) return false
        if (className.startsWith("com.poixtig.kino.") || className.startsWith("androidx.compose.ui.platform.")) return true
        if (v is ViewGroup) {
            val n = v.childCount
            for (i in 0 until n) {
                if (containsAppOwnedMarker(v.getChildAt(i), depth + 1)) return true
            }
        }
        return false
    }

    @JvmStatic
    @Suppress("UNCHECKED_CAST")
    fun getGlobalWindowViews(): List<View> {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                val m = Class.forName("android.view.inspector.WindowInspector")
                    .getMethod("getGlobalWindowViews")
                val res = m.invoke(null)
                if (res is List<*>) {
                    return ArrayList(res as List<View>)
                }
            } catch (_: Throwable) {
            }
        }
        try {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val wmg = wmgClass.getMethod("getInstance").invoke(null)
            val viewsField = wmgClass.getDeclaredField("mViews")
            viewsField.isAccessible = true
            val raw = viewsField.get(wmg)
            if (raw is List<*>) {
                return ArrayList(raw as List<View>)
            }
        } catch (_: Throwable) {
        }
        return emptyList()
    }

    @JvmStatic
    fun resolveDialogWidthPx(winW: Int, marginH: Int, maxCap: Int): Int {
        val safeWin = max(240, winW)
        val bounded = safeWin - max(0, marginH)
        return max(200, min(bounded, maxCap))
    }

    @JvmStatic
    fun resolveMaxDialogHeightPx(winH: Int, tv: Boolean): Int {
        return max(220, (max(240, winH) * if (tv) 0.86f else 0.84f).roundToInt())
    }

    @JvmStatic
    fun resolveMaxQrSizePx(winH: Int, dpMin: Int, dpMax: Int, tv: Boolean): Int {
        val ratio = (max(1, winH) * if (tv) 0.27f else 0.30f).roundToInt()
        return min(dpMax, max(dpMin, ratio))
    }

    @JvmStatic
    fun applyHorizontalMargins(
        mlp: ViewGroup.MarginLayoutParams?,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
    ) {
        if (mlp == null) return
        mlp.marginStart = 0
        mlp.marginEnd = 0
        mlp.setMargins(left, top, right, bottom)
        mlp.marginStart = left
        mlp.marginEnd = right
    }
}
