// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Unified playback launch loading overlay — visually identical to [ComposePlayerLoadingCard]
 * (horizontal obsidian frosted pill + 26dp clean white circular spinner + title + live stage/speed)
 * so transitioning from stream resolution to buffering is completely seamless with zero flicker.
 */
internal class PlaybackLoading(
    a: MainActivity,
    targetVideo: Cms.Video? = null,
    targetEpisode: Cms.Episode? = null,
) : FrameLayout(a) {
    private val titleView: TextView
    private val speedView: TextView
    private val speedMonitor: NetworkSpeedMonitor

    init {
        tag = "playback-loading"
        contentDescription = "正在加载播放"
        UiCompat.setBackground(this, UiCompat.createFocusSafeColorBackground(0x52000000))
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        isFocusable = true
        isFocusableInTouchMode = true
        isClickable = true

        val pill = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(a.dp(20f), a.dp(13f), a.dp(22f), a.dp(13f))
            // Tightly hug content width instead of forcing a wide empty box on short titles
            minimumWidth = a.dp(148f)
            background = GradientDrawable().apply {
                setColor(0xF0101216.toInt())
                cornerRadius = a.dp(20f).toFloat()
                setStroke(maxOf(1, a.dp(1f)), 0x2EFFFFFF)
            }
            UiCompat.setElevation(this, 0f)
        }

        val spinnerSize = a.dp(22f)
        val spinner = ProgressBar(a).apply {
            isIndeterminate = true
            if (Build.VERSION.SDK_INT >= 21) {
                indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            }
        }
        pill.addView(
            spinner,
            LinearLayout.LayoutParams(spinnerSize, spinnerSize).apply {
                rightMargin = a.dp(14f)
            },
        )

        val textCol = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val rawTitle = buildLaunchTitle(a, targetVideo, targetEpisode)
        val displayTitle = rawTitle.ifEmpty { "正在准备播放…" }
        val adaptiveTitleSp = adaptiveLoadingTitleSp(displayTitle)
        titleView = a.text(
            displayTitle,
            adaptiveTitleSp,
            0xFFF5F7FA.toInt(),
        ).apply {
            tag = "playback-loading-title"
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = a.dp(if (a.isTvDevice()) 560f else 280f)
        }
        textCol.addView(titleView, LinearLayout.LayoutParams(-2, -2))

        speedView = a.text(
            "正在解析片源…",
            12.5f,
            0xB8CBD5E1.toInt(),
        ).apply {
            tag = "playback-loading-speed"
            fontFeatureSettings = "tnum"
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = a.dp(if (a.isTvDevice()) 560f else 280f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (Build.VERSION.SDK_INT >= 19) {
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
            }
        }
        textCol.addView(
            speedView,
            LinearLayout.LayoutParams(-2, -2).apply {
                topMargin = a.dp(3f)
            },
        )

        pill.addView(textCol, LinearLayout.LayoutParams(-2, -2))

        speedMonitor = NetworkSpeedMonitor(
            {
                val activeEp = a.activeEpisode
                if (activeEp != null && NetworkSpeedMonitor.isLocalMediaUrl(activeEp.url)) {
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
                        speedStr.isNotEmpty() -> "正在加载 · $speedStr"
                        else -> "正在加载播放…"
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
        val video = targetVideo ?: a.playbackControls?.video
        val episode = targetEpisode ?: a.activeEpisode
        val siteKey = a.playbackControls?.site?.key ?: a.playerChrome?.artworkSiteKey ?: ""
        return PlayerChromeHudAndLogoSupport.formatBoundLoadingTitle(a, siteKey, video, episode)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        speedMonitor.start()
    }

    override fun onDetachedFromWindow() {
        speedMonitor.stop()
        super.onDetachedFromWindow()
    }

    fun release() {
        speedMonitor.stop()
    }

    private fun adaptiveLoadingTitleSp(title: String): Float {
        var visualLen = 0
        for (ch in title) {
            visualLen += if (ch.code > 0x7F) 2 else 1
        }
        return when {
            visualLen <= 16 -> 18f
            visualLen <= 28 -> 16f
            visualLen <= 42 -> 14.5f
            else -> 13f
        }
    }
}
