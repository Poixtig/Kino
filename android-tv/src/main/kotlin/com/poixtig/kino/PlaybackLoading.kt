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
            setPadding(a.dp(22f), a.dp(16f), a.dp(22f), a.dp(16f))
            minimumWidth = a.dp(if (a.isTvDevice()) 260f else 220f)
            background = GradientDrawable().apply {
                setColor(0xE80D1118.toInt())
                cornerRadius = a.dp(18f).toFloat()
                setStroke(maxOf(1, a.dp(1f)), 0x26FFFFFF)
            }
            UiCompat.setElevation(this, 0f)
        }

        val spinnerSize = a.dp(26f)
        val spinner = ProgressBar(a).apply {
            isIndeterminate = true
            if (Build.VERSION.SDK_INT >= 21) {
                indeterminateTintList = ColorStateList.valueOf(0xFFFFFFFF.toInt())
            }
        }
        pill.addView(
            spinner,
            LinearLayout.LayoutParams(spinnerSize, spinnerSize).apply {
                rightMargin = a.dp(16f)
            },
        )

        val textCol = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val rawTitle = buildLaunchTitle(a, targetVideo, targetEpisode)
        titleView = a.text(
            rawTitle.ifEmpty { "正在准备播放…" },
            15f,
            0xFFF5F7FA.toInt(),
        ).apply {
            tag = "playback-loading-title"
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
            setSingleLine(true)
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = a.dp(if (a.isTvDevice()) 360f else 230f)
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
            maxWidth = a.dp(if (a.isTvDevice()) 360f else 230f)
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
        speedMonitor.start()
    }

    override fun onDetachedFromWindow() {
        speedMonitor.stop()
        super.onDetachedFromWindow()
    }

    fun release() {
        speedMonitor.stop()
    }
}
