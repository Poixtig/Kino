// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Window
import android.view.WindowManager
import com.poixtig.kino.core.KinoAppHost
import java.util.Locale
import kotlin.math.max

/**
 * Hardware-aware Liquid Glass tier resolver and drawable factory for Android TV (API 23+).
 * Automatically downgrades cross-window blur on low-RAM devices, weak TV GPUs, and active
 * fullscreen video playback to keep UI rendering locked at 60fps.
 */
internal object TvGlassTier {
    const val PREF_AUTO: Int = 0
    const val PREF_CINEMA: Int = 1
    const val PREF_BALANCED: Int = 2
    const val PREF_MINIMAL: Int = 3

    const val TIER_MINIMAL: Int = 0
    const val TIER_BALANCED: Int = 1
    const val TIER_CINEMA: Int = 2

    private val WEAK_GPU_SIGNATURES = arrayOf(
        "mt96", "mt58", "m73", "m76", "mstar",
        "amlogic", "meson", "mali-g52", "mali-g31", "mali-450", "g52",
    )

    @Volatile
    private var cachedWeakGpuFlag: Boolean? = null

    @JvmStatic
    fun clampPref(pref: Int): Int = pref.coerceIn(PREF_AUTO, PREF_MINIMAL)

    @JvmStatic
    fun resolveEffectiveTier(
        savedPref: Int,
        reduceTransparency: Boolean,
        isLowRam: Boolean,
        sdkInt: Int,
    ): Int = resolveEffectiveTier(savedPref, reduceTransparency, isLowRam, sdkInt, weakTvGpu = false)

    @JvmStatic
    fun resolveEffectiveTier(
        savedPref: Int,
        reduceTransparency: Boolean,
        isLowRam: Boolean,
        sdkInt: Int,
        weakTvGpu: Boolean,
    ): Int {
        if (reduceTransparency) return TIER_MINIMAL
        return when (clampPref(savedPref)) {
            PREF_MINIMAL -> TIER_MINIMAL
            PREF_CINEMA -> if (isLowRam) TIER_BALANCED else TIER_CINEMA
            PREF_BALANCED -> TIER_BALANCED
            else -> when {
                isLowRam -> TIER_MINIMAL
                weakTvGpu -> TIER_BALANCED
                sdkInt >= 31 -> TIER_CINEMA
                else -> TIER_BALANCED
            }
        }
    }

    @JvmStatic
    fun isWeakTvGpuSignature(hwLower: String?, has64BitAbi: Boolean): Boolean {
        if (!has64BitAbi) return true
        if (hwLower.isNullOrEmpty()) return false
        return WEAK_GPU_SIGNATURES.any { hwLower.contains(it) }
    }

    @JvmStatic
    fun isWeakTvGpu(): Boolean {
        cachedWeakGpuFlag?.let { return it }
        val hwInfo = buildString {
            append(Build.HARDWARE).append(' ')
            append(Build.BOARD).append(' ')
            append(Build.DEVICE).append(' ')
            append(Build.MODEL)
            if (Build.VERSION.SDK_INT >= 31) {
                append(' ').append(Build.SOC_MODEL)
            }
        }.lowercase(Locale.ROOT)
        val has64Bit = Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true
        return isWeakTvGpuSignature(hwInfo, has64Bit).also { cachedWeakGpuFlag = it }
    }

    @JvmStatic
    fun tierSummaryLabel(savedPref: Int, effectiveTier: Int): String {
        val currentLabel = when (effectiveTier) {
            TIER_CINEMA -> "影院通透"
            TIER_BALANCED -> "平衡柔光"
            else -> "极简省电"
        }
        return when (clampPref(savedPref)) {
            PREF_CINEMA -> "影院通透玻璃 · 多层镜面高光"
            PREF_BALANCED -> "平衡柔光玻璃 · 60fps 流畅"
            PREF_MINIMAL -> "极简高对比 · 省电低占用"
            else -> "自动推荐（当前：$currentLabel）"
        }
    }

    @JvmStatic
    fun currentTier(a: KinoAppHost?): Int {
        val prefs = a?.hostPrefs ?: return TIER_BALANCED
        return resolveEffectiveTier(
            savedPref = prefs.getInt(Prefs.TV_GLASS_TIER, PREF_AUTO),
            reduceTransparency = prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false),
            isLowRam = a.isLowRamTv(),
            sdkInt = Build.VERSION.SDK_INT,
            weakTvGpu = isWeakTvGpu(),
        )
    }

    @JvmStatic
    fun createLiquidCapsule(
        a: KinoAppHost?,
        radiusPx: Float,
        tier: Int,
        elevated: Boolean,
    ): Drawable {
        val (colors, rimColor, specularColor) = when (tier) {
            TIER_MINIMAL -> Triple(
                intArrayOf(TvDesignTokens.GLASS_MINIMAL_TOP, TvDesignTokens.GLASS_MINIMAL_BOTTOM),
                TvDesignTokens.STROKE_SPECULAR,
                0,
            )
            TIER_CINEMA -> Triple(
                if (elevated) {
                    intArrayOf(TvDesignTokens.GLASS_CINEMA_ELEV_TOP, TvDesignTokens.GLASS_CINEMA_ELEV_BOTTOM)
                } else {
                    intArrayOf(TvDesignTokens.GLASS_CINEMA_TOP, TvDesignTokens.GLASS_CINEMA_BOTTOM)
                },
                0x52FFFFFF,
                0x2EFFFFFF,
            )
            else -> Triple(
                if (elevated) {
                    intArrayOf(TvDesignTokens.GLASS_BALANCED_ELEV_TOP, TvDesignTokens.GLASS_BALANCED_ELEV_BOTTOM)
                } else {
                    intArrayOf(TvDesignTokens.GLASS_BALANCED_TOP, TvDesignTokens.GLASS_BALANCED_BOTTOM)
                },
                TvDesignTokens.STROKE_SPECULAR,
                0x22FFFFFF,
            )
        }
        return buildLayeredGlass(
            colors = colors,
            radiusPx = radiusPx,
            strokePx = max(1, a?.dpPx(0.95f) ?: 1),
            rimColor = rimColor,
            specularTop = specularColor,
            specularMid = 0x06FFFFFF,
        )
    }

    @JvmStatic
    fun createLiquidPanel(a: KinoAppHost?, radiusPx: Float, tier: Int): Drawable {
        val (colors, rimColor, specularColor) = when (tier) {
            TIER_MINIMAL -> Triple(
                intArrayOf(TvDesignTokens.GLASS_MINIMAL_TOP, TvDesignTokens.GLASS_MINIMAL_BOTTOM),
                TvDesignTokens.STROKE_SPECULAR,
                0,
            )
            TIER_CINEMA -> Triple(
                intArrayOf(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM),
                0x4CFFFFFF,
                0x28FFFFFF,
            )
            else -> Triple(
                intArrayOf(TvDesignTokens.GLASS_PANEL_BALANCED_TOP, TvDesignTokens.GLASS_PANEL_BALANCED_BOTTOM),
                TvDesignTokens.STROKE_SPECULAR,
                0x16FFFFFF,
            )
        }
        return buildLayeredGlass(
            colors = colors,
            radiusPx = radiusPx,
            strokePx = max(1, a?.dpPx(1f) ?: 1),
            rimColor = rimColor,
            specularTop = specularColor,
            specularMid = 0x05FFFFFF,
        )
    }

    @JvmStatic
    fun frostWindow(a: KinoAppHost?, window: Window?) {
        if (a == null ||
            window == null ||
            !a.isHostAlive() ||
            Build.VERSION.SDK_INT < 31 ||
            currentTier(a) != TIER_CINEMA ||
            a.isFullscreenVideoActive
        ) {
            return
        }
        Api31WindowBlur.apply(a, window)
    }

    @JvmStatic
    fun framelessLoadingScrim(a: KinoAppHost?): GradientDrawable =
        GradientDrawable().apply {
            gradientType = GradientDrawable.RADIAL_GRADIENT
            setGradientCenter(0.5f, 0.5f)
            gradientRadius = (a?.dpPx(84f) ?: 168).toFloat()
            colors = intArrayOf(0x7808090D, 0x3A08090D, Color.TRANSPARENT)
        }

    private fun buildLayeredGlass(
        colors: IntArray,
        radiusPx: Float,
        strokePx: Int,
        rimColor: Int,
        specularTop: Int,
        specularMid: Int,
    ): Drawable {
        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors).apply {
            cornerRadius = radiusPx
            setStroke(strokePx, rimColor)
        }
        if (specularTop == 0) return base

        val specular = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(specularTop, specularMid, Color.TRANSPARENT),
        ).apply {
            cornerRadius = max(0f, radiusPx - strokePx)
        }
        return LayerDrawable(arrayOf<Drawable>(base, specular)).apply {
            val inset = max(1, strokePx)
            setLayerInset(1, inset, inset, inset, inset)
        }
    }

    private object Api31WindowBlur {
        fun apply(a: KinoAppHost, window: Window) {
            val wm = a.asActivity().windowManager ?: return
            if (!wm.isCrossWindowBlurEnabled) return
            val attrs = window.attributes ?: return
            attrs.blurBehindRadius = a.dpPx(16f)
            attrs.flags = attrs.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            window.attributes = attrs
        }
    }
}
