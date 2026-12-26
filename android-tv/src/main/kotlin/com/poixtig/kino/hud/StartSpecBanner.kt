// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.hud

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.KinoObsidianBadges
import java.util.Collections
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Brief start-of-playback specification badge banner that fuses real video/audio stream
 * metadata with source labels, positioning itself clear of top OSD controls.
 */
class StartSpecBanner(context: Context, private val isTv: Boolean) : LinearLayout(context) {
    class Badge(
        @JvmField val id: String,
        @JvmField val label: String,
        @JvmField val group: String,
        @JvmField val priority: Int,
        @JvmField val fillArgb: Int,
        @JvmField val solidFillArgb: Int,
        @JvmField val strokeArgb: Int,
        @JvmField val textArgb: Int,
    )

    fun interface FusionProvider {
        fun fuse(
            trackBadges: List<String>?,
            videoWidth: Int,
            videoHeight: Int,
            lineName: String?,
            episodeName: String?,
        ): List<Badge>?
    }

    companion object {
        const val DELAY_MS: Long = 350L
        const val FADE_IN_MS: Long = 180L
        const val DISPLAY_MS: Long = 3000L
        const val FADE_OUT_MS: Long = 240L
        const val REDUCED_FADE_MS: Long = 120L
        const val MAX_BADGES: Int = 5

        @Volatile
        private var customFusionProvider: FusionProvider? = null

        @JvmStatic
        fun setExternalFusionProvider(provider: FusionProvider?) {
            customFusionProvider = provider
        }

        /**
         * Fuses Channel A (decoded stream tracks and actual pixel dimensions) with Channel B
         * (line/episode metadata), keeping real resolution authoritative whenever dimensions exist.
         */
        @JvmStatic
        fun fuseSpecBadges(
            trackBadges: List<String>?,
            videoWidth: Int,
            videoHeight: Int,
            lineName: String?,
            episodeName: String?,
        ): List<Badge> {
            customFusionProvider?.fuse(trackBadges, videoWidth, videoHeight, lineName, episodeName)
                ?.let { return it }

            val trackText = trackBadges
                ?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                ?.joinToString(" ")
                .orEmpty()

            val metaParts = ArrayList<String>(2)
            lineName?.trim()?.takeIf(String::isNotEmpty)?.let { metaParts.add(it) }
            episodeName?.trim()?.takeIf(String::isNotEmpty)?.let { metaParts.add(it) }
            val metaText = metaParts.joinToString(" ")

            val streamMap = KinoStartSpecBadgeExtractorSupport.extractFromText(trackText, true).toMutableMap()
            val hasDimensions = videoWidth > 0 && videoHeight > 0
            if (hasDimensions) {
                val dimBadge = KinoStartSpecBadgeExtractorSupport.resolutionFromDimensions(videoWidth, videoHeight)
                if (dimBadge != null) {
                    streamMap["resolution"] = dimBadge
                } else {
                    streamMap.remove("resolution")
                }
            }
            val metaMap = KinoStartSpecBadgeExtractorSupport.extractFromText(metaText, false)

            val combined = LinkedHashMap<String, Badge>()
            val resolvedRes = if (hasDimensions) {
                streamMap["resolution"]
            } else {
                streamMap["resolution"] ?: metaMap["resolution"]
            }
            if (resolvedRes != null) combined["resolution"] = resolvedRes

            for (groupKey in arrayOf("dynamic_range", "audio", "codec")) {
                (streamMap[groupKey] ?: metaMap[groupKey])?.let { combined[groupKey] = it }
            }
            metaMap["source_quality"]?.let { combined["source_quality"] = it }

            val dynamicRange = combined["dynamic_range"]
            val audio = combined["audio"]
            if (dynamicRange?.id == "dr_dv" && audio?.id == "aud_atmos") {
                combined.remove("dynamic_range")
                combined.remove("audio")
                combined["combo_dv_atmos"] = Badge(
                    id = "combo_dv_atmos",
                    label = "DV · ATMOS",
                    group = "combo",
                    priority = 18,
                    fillArgb = 0xE61E1E22.toInt(),
                    solidFillArgb = 0xF21E1E22.toInt(),
                    strokeArgb = 0x38FFFFFF,
                    textArgb = 0xFFF5F5F7.toInt(),
                )
            }

            val sorted = ArrayList(combined.values)
            sorted.sortWith { a, b ->
                val cmp = a.priority.compareTo(b.priority)
                if (cmp != 0) cmp else a.id.compareTo(b.id)
            }
            return if (sorted.size > MAX_BADGES) ArrayList(sorted.subList(0, MAX_BADGES)) else sorted
        }

        @JvmStatic
        fun computeSafeMargins(
            safeLeftPx: Int,
            safeTopPx: Int,
            topHeaderBottomPx: Int,
            controlsVisible: Boolean,
            density: Float,
        ): IntArray = KinoStartSpecBadgeExtractorSupport.computeSafeMargins(
            safeLeftPx,
            safeTopPx,
            topHeaderBottomPx,
            controlsVisible,
            density,
        )

        @JvmStatic
        fun shouldDeferReveal(topControlsVisible: Boolean): Boolean = topControlsVisible

        @JvmStatic
        fun shouldRevealOnControlsHidden(
            controlsVisible: Boolean,
            pendingReveal: Boolean,
            hasBadges: Boolean,
            miniModeSuppressed: Boolean,
        ): Boolean = !controlsVisible && pendingReveal && hasBadges && !miniModeSuppressed
    }

    private var reducedMotion: Boolean = false
    private var reducedTransparency: Boolean = false
    private var shownThisEpisode: Boolean = false
    private var deferredReveal: Boolean = false
    private var revealQueued: Boolean = false
    private var currentlyVisible: Boolean = false
    private var miniModeSuppressed: Boolean = false
    private var topControlsVisible: Boolean = false

    private var safeLeftPx: Int = 0
    private var safeTopPx: Int = 0
    private var topHeaderBottomPx: Int = 0
    private val activeBadges = ArrayList<Badge>()

    private val revealTask = Runnable { showBannerNow() }
    private val dismissTask = Runnable { hideBannerAnimated() }

    init {
        tag = "player-start-spec-banner"
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO

        val padX = dp(if (isTv) 12f else 10f)
        val padY = dp(if (isTv) 7f else 6f)
        setPadding(padX, padY, padX, padY)
        updateSurfaceDrawable()
        visibility = View.GONE
        alpha = 0f
    }

    val latestBadges: List<Badge>
        get() = Collections.unmodifiableList(activeBadges)

    fun setAccessibilityFlags(reducedMotion: Boolean, reducedTransparency: Boolean) {
        this.reducedMotion = reducedMotion
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency
            updateSurfaceDrawable()
            rebuildBadgeViews(activeBadges)
        }
    }

    fun setMiniModeSuppressed(suppressed: Boolean) {
        miniModeSuppressed = suppressed
        if (suppressed) {
            if (revealQueued) deferredReveal = true
            cancel()
        }
    }

    fun isMiniModeSuppressed(): Boolean = miniModeSuppressed

    fun updateSafeLayout(safeLeft: Int, safeTop: Int, topHeaderBottom: Int) {
        safeLeftPx = max(0, safeLeft)
        safeTopPx = max(0, safeTop)
        topHeaderBottomPx = max(0, topHeaderBottom)
        refreshMargins()
    }

    fun onControlsVisibilityChanged(controlsVisible: Boolean) {
        topControlsVisible = controlsVisible
        if (miniModeSuppressed) {
            cancel()
            return
        }
        if (controlsVisible) {
            if (currentlyVisible) {
                cancel()
            } else if (revealQueued) {
                removeCallbacks(revealTask)
                revealQueued = false
                deferredReveal = true
            }
            return
        }

        refreshMargins()
        if (shouldRevealOnControlsHidden(controlsVisible, deferredReveal, activeBadges.isNotEmpty(), miniModeSuppressed)) {
            deferredReveal = false
            rebuildBadgeViews(activeBadges)
            removeCallbacks(revealTask)
            removeCallbacks(dismissTask)
            revealQueued = true
            postDelayed(revealTask, DELAY_MS)
        }
    }

    fun resetEpisode() {
        shownThisEpisode = false
        deferredReveal = false
        revealQueued = false
        activeBadges.clear()
        cancel()
    }

    fun cancel() {
        removeCallbacks(revealTask)
        removeCallbacks(dismissTask)
        animate().withEndAction(null).cancel()
        revealQueued = false
        currentlyVisible = false
        visibility = View.GONE
        alpha = 0f
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    fun scheduleIfReady(
        trackBadges: List<String>?,
        videoWidth: Int,
        videoHeight: Int,
        lineName: String?,
        episodeName: String?,
        enabled: Boolean,
        liveStream: Boolean,
        miniMode: Boolean,
        controlsVisible: Boolean,
    ) {
        topControlsVisible = controlsVisible
        miniModeSuppressed = miniMode
        if (miniMode) cancel()
        if (videoWidth <= 0 || videoHeight <= 0) return

        val badges = fuseSpecBadges(trackBadges, videoWidth, videoHeight, lineName, episodeName)
        activeBadges.clear()
        activeBadges.addAll(badges)
        if (shownThisEpisode || !enabled || liveStream || miniMode || badges.isEmpty()) return

        shownThisEpisode = true
        rebuildBadgeViews(badges)
        removeCallbacks(revealTask)
        removeCallbacks(dismissTask)
        revealQueued = false

        if (shouldDeferReveal(controlsVisible)) {
            deferredReveal = true
            return
        }
        deferredReveal = false
        revealQueued = true
        postDelayed(revealTask, DELAY_MS)
    }

    private fun dp(value: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (value * d).roundToInt())
    }

    private fun updateSurfaceDrawable() {
        background = GradientDrawable().apply {
            cornerRadius = dp(if (isTv) 10f else 9f).toFloat()
            setColor(if (reducedTransparency) 0xf51e1e22.toInt() else 0xd916161a.toInt())
            setStroke(max(1, dp(1f)), if (reducedTransparency) 0x73ffffff else 0x2bffffff)
        }
    }

    private fun rebuildBadgeViews(badges: List<Badge>) {
        removeAllViews()
        val gapPx = dp(if (isTv) 6.5f else 5.5f)
        val padX = dp(if (isTv) 10f else 8f)
        val padY = dp(if (isTv) 4f else 3f)
        val cornerPx = dp(if (isTv) 7f else 6f).toFloat()
        val textSp = if (isTv) 13.5f else 12f
        val iconHeightPx = dp(if (isTv) 24f else 20f)
        var addedCount = 0

        for (badge in badges) {
            var matchedOfficial = false
            for (token in KinoObsidianBadges.expandBadgeTokens(badge.label)) {
                val badgeView = KinoObsidianBadges.createBadgeView(context, token, iconHeightPx) ?: continue
                val lp = LayoutParams(badgeView.layoutParams?.width ?: LayoutParams.WRAP_CONTENT, iconHeightPx)
                if (addedCount > 0) lp.leftMargin = gapPx
                addView(badgeView, lp)
                addedCount++
                matchedOfficial = true
            }
            if (!matchedOfficial) {
                val chip = TextView(context).apply {
                    text = badge.label
                    setTextColor(0xFFF5F5F7.toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setSingleLine(true)
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    setPadding(padX, padY, padX, padY)
                    background = GradientDrawable().apply {
                        cornerRadius = cornerPx
                        setColor(if (reducedTransparency) 0xCC1E1E22.toInt() else 0x00000000)
                        setStroke(max(1, dp(if (isTv) 1.1f else 1f)), 0x76F5F5F7)
                    }
                }
                val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
                if (addedCount > 0) lp.leftMargin = gapPx
                addView(chip, lp)
                addedCount++
            }
        }
    }

    private fun refreshMargins() {
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val density = resources?.displayMetrics?.density ?: 1f
        val margins = computeSafeMargins(safeLeftPx, safeTopPx, topHeaderBottomPx, topControlsVisible, density)
        if (lp.leftMargin != margins[0] || lp.topMargin != margins[1]) {
            lp.leftMargin = margins[0]
            lp.topMargin = margins[1]
            layoutParams = lp
        }
    }

    private fun showBannerNow() {
        revealQueued = false
        if (miniModeSuppressed) {
            deferredReveal = true
            cancel()
            return
        }
        if (activeBadges.isEmpty()) return
        if (shouldDeferReveal(topControlsVisible)) {
            deferredReveal = true
            return
        }

        deferredReveal = false
        refreshMargins()
        currentlyVisible = true
        animate().cancel()
        visibility = View.VISIBLE
        alpha = 0f

        if (reducedMotion) {
            translationY = 0f
            animate()
                .alpha(1f)
                .setDuration(REDUCED_FADE_MS)
                .setInterpolator(LinearInterpolator())
                .withEndAction(null)
                .start()
        } else {
            translationY = -dp(6f).toFloat()
            animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(FADE_IN_MS)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction(null)
                .start()
        }

        removeCallbacks(dismissTask)
        postDelayed(dismissTask, DISPLAY_MS)
    }

    private fun hideBannerAnimated() {
        currentlyVisible = false
        animate().cancel()
        val duration = if (reducedMotion) REDUCED_FADE_MS else FADE_OUT_MS
        animate()
            .alpha(0f)
            .setDuration(duration)
            .setInterpolator(LinearInterpolator())
            .withEndAction {
                if (!currentlyVisible) visibility = View.GONE
            }
            .start()
    }
}
