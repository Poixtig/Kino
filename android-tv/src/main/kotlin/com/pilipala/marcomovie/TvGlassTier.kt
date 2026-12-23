// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.view.Window
import android.view.WindowManager
import java.util.Locale

/**
 * Tiered Apple TV (tvOS) Liquid Glass surface & frameless loading scrim factory tailored for Android
 * 6.0+ TVs (API 23+). Never forces expensive per-frame backdrop capture on low-RAM boxes or during
 * fullscreen video playback.
 */
internal object TvGlassTier {
    const val PREF_AUTO: Int = 0
    const val PREF_CINEMA: Int = 1
    const val PREF_BALANCED: Int = 2
    const val PREF_MINIMAL: Int = 3

    const val TIER_MINIMAL: Int = 0
    const val TIER_BALANCED: Int = 1
    const val TIER_CINEMA: Int = 2

    @Volatile
    private var cachedWeakTvGpu: Boolean? = null

    @JvmStatic
    fun clampPref(pref: Int): Int = pref.coerceIn(PREF_AUTO, PREF_MINIMAL)

    /** Pure-JVM glass tier resolver deterministic across API levels, RAM classes, and prefs. */
    @JvmStatic
    fun resolveEffectiveTier(
        savedPref: Int,
        reduceTransparency: Boolean,
        isLowRam: Boolean,
        sdkInt: Int,
    ): Int = resolveEffectiveTier(savedPref, reduceTransparency, isLowRam, sdkInt, false)

    /**
     * Extended resolver that also caps AUTO mode to TIER_BALANCED on weak single-core TV GPUs
     * (e.g. Mali-G52 MC1 on entry/mid-tier TV SoCs) so 4K cross-window Gaussian blur never stalls UI frames.
     */
    @JvmStatic
    fun resolveEffectiveTier(
        savedPref: Int,
        reduceTransparency: Boolean,
        isLowRam: Boolean,
        sdkInt: Int,
        weakTvGpu: Boolean,
    ): Int {
        if (reduceTransparency) return TIER_MINIMAL
        val pref = clampPref(savedPref)
        if (pref == PREF_MINIMAL) return TIER_MINIMAL
        if (pref == PREF_CINEMA) return if (isLowRam) TIER_BALANCED else TIER_CINEMA
        if (pref == PREF_BALANCED) return TIER_BALANCED
        if (isLowRam) return TIER_MINIMAL
        if (weakTvGpu) return TIER_BALANCED
        return if (sdkInt >= 31) TIER_CINEMA else TIER_BALANCED
    }

    /** Pure-JVM helper for weak TV GPU / 32-bit TV SoC detection. */
    @JvmStatic
    fun isWeakTvGpuSignature(hwLower: String?, has64BitAbi: Boolean): Boolean {
        if (!has64BitAbi) return true
        if (hwLower.isNullOrEmpty()) return false
        return hwLower.contains("mt96") ||
            hwLower.contains("mt58") ||
            hwLower.contains("m73") ||
            hwLower.contains("m76") ||
            hwLower.contains("mstar") ||
            hwLower.contains("amlogic") ||
            hwLower.contains("meson") ||
            hwLower.contains("mali-g52") ||
            hwLower.contains("mali-g31") ||
            hwLower.contains("mali-450") ||
            hwLower.contains("g52")
    }

    @JvmStatic
    fun isWeakTvGpu(): Boolean {
        val cached = cachedWeakTvGpu
        if (cached != null) return cached
        var hw = "${Build.HARDWARE} ${Build.BOARD} ${Build.DEVICE} ${Build.MODEL}".lowercase(Locale.US)
        if (Build.VERSION.SDK_INT >= 31) {
            hw = "$hw ${Build.SOC_MODEL.toString().lowercase(Locale.US)}"
        }
        val has64BitAbi =
            Build.SUPPORTED_64_BIT_ABIS != null && Build.SUPPORTED_64_BIT_ABIS.isNotEmpty()
        val weak = isWeakTvGpuSignature(hw, has64BitAbi)
        cachedWeakTvGpu = weak
        return weak
    }

    @JvmStatic
    fun tierSummaryLabel(savedPref: Int, effectiveTier: Int): String {
        val pref = clampPref(savedPref)
        val activeName =
            when (effectiveTier) {
                TIER_CINEMA -> "影院通透"
                TIER_BALANCED -> "平衡柔光"
                else -> "极简省电"
            }
        return when (pref) {
            PREF_CINEMA -> "影院通透玻璃 · 多层镜面高光"
            PREF_BALANCED -> "平衡柔光玻璃 · 60fps 流畅"
            PREF_MINIMAL -> "极简高对比 · 省电低占用"
            else -> "自动推荐（当前：$activeName）"
        }
    }

    @JvmStatic
    fun currentTier(a: MainActivity?): Int {
        val prefs = a?.prefs ?: return TIER_BALANCED
        val pref = prefs.getInt(Prefs.TV_GLASS_TIER, PREF_AUTO)
        val reduceTrans = prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        return resolveEffectiveTier(
            pref,
            reduceTrans,
            a.isLowRamTv(),
            Build.VERSION.SDK_INT,
            isWeakTvGpu(),
        )
    }

    /**
     * Multi-layer specular Liquid Glass capsule drawable for TV top nav, player HUD dock, and
     * floating action pills. Layer 1 adds a crisp top specular rim over the tinted glass body.
     */
    @JvmStatic
    fun createLiquidCapsule(
        a: MainActivity?,
        radiusPx: Float,
        tier: Int,
        elevated: Boolean,
    ): Drawable {
        val baseColors: IntArray
        val rimColor: Int
        val specularTop: Int
        when (tier) {
            TIER_MINIMAL -> {
                baseColors = intArrayOf(TvDesignTokens.GLASS_MINIMAL_TOP, TvDesignTokens.GLASS_MINIMAL_BOTTOM)
                rimColor = TvDesignTokens.STROKE_SPECULAR
                specularTop = 0
            }
            TIER_CINEMA -> {
                baseColors =
                    if (elevated) {
                        intArrayOf(TvDesignTokens.GLASS_CINEMA_ELEV_TOP, TvDesignTokens.GLASS_CINEMA_ELEV_BOTTOM)
                    } else {
                        intArrayOf(TvDesignTokens.GLASS_CINEMA_TOP, TvDesignTokens.GLASS_CINEMA_BOTTOM)
                    }
                rimColor = 0x52FFFFFF
                specularTop = 0x2EFFFFFF
            }
            else -> {
                baseColors =
                    if (elevated) {
                        intArrayOf(TvDesignTokens.GLASS_BALANCED_ELEV_TOP, TvDesignTokens.GLASS_BALANCED_ELEV_BOTTOM)
                    } else {
                        intArrayOf(TvDesignTokens.GLASS_BALANCED_TOP, TvDesignTokens.GLASS_BALANCED_BOTTOM)
                    }
                rimColor = TvDesignTokens.STROKE_SPECULAR
                specularTop = 0x22FFFFFF
            }
        }

        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors)
        base.cornerRadius = radiusPx
        val strokePx = maxOf(1, a?.dp(0.95f) ?: 1)
        base.setStroke(strokePx, rimColor)

        if (specularTop == 0) {
            return base
        }

        val highlight =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(specularTop, 0x06FFFFFF, Color.TRANSPARENT),
            )
        highlight.cornerRadius = maxOf(0f, radiusPx - strokePx)

        val layered = LayerDrawable(arrayOf<Drawable>(base, highlight))
        val inset = maxOf(1, strokePx)
        layered.setLayerInset(1, inset, inset, inset, inset)
        return layered
    }

    @JvmStatic
    fun frostWindow(a: MainActivity?, window: Window?) {
        if (a == null ||
            window == null ||
            a.isFinishing ||
            a.isDestroyed ||
            Build.VERSION.SDK_INT < 31 ||
            currentTier(a) != TIER_CINEMA
        ) return
        // Never run 4K cross-window Gaussian blur on top of active fullscreen video decoding.
        if (a.current != null && a.current!!.player && !a.miniMode && a.player != null) return
        FrostApi31.apply(a, window)
    }

    private object FrostApi31 {
        fun apply(a: MainActivity, window: Window) {
            val wm = a.windowManager ?: return
            if (!wm.isCrossWindowBlurEnabled) return
            val attrs = window.attributes ?: return
            attrs.blurBehindRadius = a.dp(16f)
            attrs.flags = attrs.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
            window.attributes = attrs
        }
    }

    /** Liquid Glass surface for modal dialogs, playback error panels, and guide cards. */
    @JvmStatic
    fun createLiquidPanel(a: MainActivity?, radiusPx: Float, tier: Int): Drawable {
        val baseColors: IntArray
        val rimColor: Int
        val specularTop: Int
        when (tier) {
            TIER_MINIMAL -> {
                baseColors = intArrayOf(TvDesignTokens.GLASS_MINIMAL_TOP, TvDesignTokens.GLASS_MINIMAL_BOTTOM)
                rimColor = TvDesignTokens.STROKE_SPECULAR
                specularTop = 0
            }
            TIER_CINEMA -> {
                baseColors = intArrayOf(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM)
                rimColor = 0x4CFFFFFF
                specularTop = 0x28FFFFFF
            }
            else -> {
                baseColors = intArrayOf(TvDesignTokens.GLASS_PANEL_BALANCED_TOP, TvDesignTokens.GLASS_PANEL_BALANCED_BOTTOM)
                rimColor = TvDesignTokens.STROKE_SPECULAR
                specularTop = 0x16FFFFFF
            }
        }

        val base = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, baseColors)
        base.cornerRadius = radiusPx
        val strokePx = maxOf(1, a?.dp(1f) ?: 1)
        base.setStroke(strokePx, rimColor)
        if (specularTop == 0) {
            return base
        }

        val highlight =
            GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(specularTop, 0x05FFFFFF, Color.TRANSPARENT),
            )
        highlight.cornerRadius = maxOf(0f, radiusPx - strokePx)
        val layered = LayerDrawable(arrayOf<Drawable>(base, highlight))
        layered.setLayerInset(1, strokePx, strokePx, strokePx, strokePx)
        return layered
    }

    /**
     * Borderless soft radial vignette behind the centered playback loader — removes the awkward
     * rectangular outline while preserving speed text readability on bright frames.
     */
    @JvmStatic
    fun framelessLoadingScrim(a: MainActivity?): GradientDrawable {
        val radial = GradientDrawable()
        radial.gradientType = GradientDrawable.RADIAL_GRADIENT
        radial.setGradientCenter(0.5f, 0.5f)
        radial.gradientRadius = (a?.dp(84f) ?: 168).toFloat()
        radial.colors = intArrayOf(0x7808090D, 0x3A08090D, Color.TRANSPARENT)
        return radial
    }
}
