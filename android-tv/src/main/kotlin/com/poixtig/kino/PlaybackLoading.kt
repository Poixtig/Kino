// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Current-page playback launch feedback (Scheme B — Clean Liquid Frosted Obsidian Capsule,
 * zero English brand wordmark: title + 4dp luminous sweep bar + live stage & speed,
 * elevation = 0f for smooth 32-bit TV GPU performance).
 */
internal class PlaybackLoading(
    a: MainActivity,
    targetVideo: Cms.Video? = null,
    targetEpisode: Cms.Episode? = null,
) : FrameLayout(a) {
    private val titleView: TextView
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
            setPadding(a.dp(24f), a.dp(18f), a.dp(24f), a.dp(18f))
            minimumWidth = a.dp(if (a.isTvDevice()) 288f else 228f)
            background = GradientDrawable().apply {
                setColor(0xD8141418.toInt())
                cornerRadius = a.dp(18f).toFloat()
                setStroke(maxOf(1, a.dp(1f)), 0x2EFFFFFF)
            }
            UiCompat.setElevation(this, 0f)
        }

        val rawTitle = buildLaunchTitle(a, targetVideo, targetEpisode)
        titleView = a.text(
            rawTitle,
            if (a.isTvDevice()) 15f else 13.5f,
            0xFFF5F5F7.toInt(),
        ).apply {
            tag = "playback-loading-title"
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = a.dp(if (a.isTvDevice()) 300f else 220f)
            gravity = Gravity.CENTER
            visibility = if (rawTitle.isEmpty()) View.GONE else View.VISIBLE
        }
        pill.addView(titleView, LinearLayout.LayoutParams(-2, -2))

        val loaderW = a.dp(if (a.isTvDevice()) 240f else 184f)
        val loaderH = a.dp(if (a.isTvDevice()) 10f else 8f)
        loader = BrandLogoLoaderView(a).apply {
            tag = "playback-loading-logo"
            setStyle(BrandLogoLoaderView.Style.WIDESCREEN_FILAMENTS)
            setReducedMotion(a.reduced)
            setActive(true)
        }
        val loaderLp = LinearLayout.LayoutParams(loaderW, loaderH).apply {
            topMargin = if (rawTitle.isEmpty()) 0 else a.dp(14f)
        }
        pill.addView(loader, loaderLp)

        speedView = a.text(
            "正在解析片源…",
            if (a.isTvDevice()) 12.5f else 11.5f,
            0xFFE5E5EA.toInt(),
        ).apply {
            tag = "playback-loading-speed"
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = a.dp(if (a.isTvDevice()) 300f else 220f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (Build.VERSION.SDK_INT >= 19) {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }
        }
        val spdLp = LinearLayout.LayoutParams(-2, -2).apply {
            topMargin = a.dp(12f)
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
            { _, formatted ->
                val stage = com.poixtig.kino.media.KinoPlaybackStageTracker.currentBannerText()
                val speedStr = formatted?.trim() ?: ""
                speedView.text =
                    when {
                        stage.isNotEmpty() && a.player != null && speedStr.isNotEmpty() -> "$stage · $speedStr"
                        stage.isNotEmpty() -> stage
                        a.player == null -> "正在解析片源…"
                        else -> speedStr
                    }
            },
        )

        addView(pill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
    }

    private fun buildLaunchTitle(
        a: MainActivity,
        targetVideo: Cms.Video?,
        targetEpisode: Cms.Episode?,
    ): String {
        val vTitle = (targetVideo?.title ?: a.playbackControls?.video?.title)?.trim().orEmpty()
        val rawEp = (targetEpisode?.name ?: a.activeEpisode?.name)?.trim().orEmpty()
        val epName = rawEp.replace(Regex("^\\[\\s*[0-9.]+\\s*(?:GB|MB|KB|TB|G|M)\\s*]\\s*", RegexOption.IGNORE_CASE), "").trim()
        if (vTitle.isEmpty()) return epName
        if (epName.isEmpty() || vTitle.equals(epName, ignoreCase = true) || epName.equals("正片", ignoreCase = true)) {
            return vTitle
        }
        return "$vTitle · $epName"
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        loader.setActive(true)
        speedMonitor.start()
    }

    override fun onDetachedFromWindow() {
        speedMonitor.stop()
        loader.setActive(false)
        super.onDetachedFromWindow()
    }

    fun release() {
        speedMonitor.stop()
        loader.setActive(false)
    }
}
