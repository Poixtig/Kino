// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** Current-page playback feedback; never creates a navigation destination. */
internal class PlaybackLoading(a: MainActivity) : FrameLayout(a) {
    private val loader: BrandLogoLoaderView
    private val speedView: TextView
    private val speedMonitor: NetworkSpeedMonitor

    init {
        tag = "playback-loading"
        contentDescription = "正在加载播放"
        UiCompat.setBackground(this, UiCompat.createFocusSafeColorBackground(0x66000000))
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true

        val pill = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(a.dp(28f), a.dp(22f), a.dp(28f), a.dp(20f))
            background = TvGlassTier.framelessLoadingScrim(a)
            UiCompat.setElevation(this, 0f)
        }

        val loaderW = a.dp(if (a.isTvDevice()) 192f else 142f)
        val loaderH = a.dp(if (a.isTvDevice()) 36f else 30f)
        loader = BrandLogoLoaderView(a).apply {
            tag = "playback-loading-logo"
            setStyle(BrandLogoLoaderView.Style.WIDESCREEN_FILAMENTS)
            setReducedMotion(a.reduced)
            setActive(true)
        }
        pill.addView(loader, LinearLayout.LayoutParams(loaderW, loaderH))

        speedView = a.text(
            NetworkSpeedMonitor.formatSpeedLabel(0L),
            if (a.isTvDevice()) 13f else 12f,
            0xffe5e5ea.toInt(),
        ).apply {
            tag = "playback-loading-speed"
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            UiCompat.setShadowLayer(this, a.dp(4f).toFloat(), 0f, a.dp(1.5f).toFloat(), 0xcc000000.toInt())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (Build.VERSION.SDK_INT >= 19) {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }
        }
        val spdLp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = a.dp(10f)
        }
        pill.addView(speedView, spdLp)

        speedMonitor = NetworkSpeedMonitor(
            {
                if (a.activeEpisode != null && NetworkSpeedMonitor.isLocalMediaUrl(a.activeEpisode!!.url)) {
                    0L
                } else {
                    a.player?.networkSpeedBytesPerSec() ?: -1L
                }
            },
            { _, formatted -> speedView.text = formatted },
        )

        addView(pill, LayoutParams(-2, -2, Gravity.CENTER))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loader.setActive(visibility == View.VISIBLE)
        if (visibility == View.VISIBLE) speedMonitor.start()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        val vis = visibility == View.VISIBLE && isAttachedToWindow
        loader.setActive(vis)
        if (vis) speedMonitor.start() else speedMonitor.stop()
    }

    override fun onDetachedFromWindow() {
        loader.setActive(false)
        speedMonitor.stop()
        super.onDetachedFromWindow()
    }
}
