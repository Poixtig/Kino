// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.hud

import com.pilipala.marcomovie.KinoObsidianBadges

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.Collections
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Start-of-playback media specification banner with dual-channel group-safe badge fusion and
 * anti-overlap positioning relative to the top-left back button and safe insets.
 *
 * Uses solid high-contrast rounded pills only (zero blur, zero shaders, ARM32 TV safe).
 */
class StartSpecBanner(context: Context, private val isTv: Boolean) : LinearLayout(context) {
    /** Pure-data badge descriptor for dual-channel fusion and cross-layer rendering. */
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

    /** Optional Wave 2 override hook so M1 MediaBadges can plug in without modifying M2 logic. */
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
        private var externalFusionProvider: FusionProvider? = null

        @JvmStatic
        fun setExternalFusionProvider(provider: FusionProvider?) {
            externalFusionProvider = provider
        }

        /**
         * Dual-channel group-safe badge fusion aligned with player-hud-spec.md §4.1.
         *
         * When real video dimensions (`videoWidth > 0 && videoHeight > 0`) are known, the
         * `resolution` group is derived strictly from Channel A (actual stream track / video
         * dimensions) so a low-resolution stream on a "4K" line is never mislabeled as 4K.
         */
        @JvmStatic
        fun fuseSpecBadges(
            trackBadges: List<String>?,
            videoWidth: Int,
            videoHeight: Int,
            lineName: String?,
            episodeName: String?,
        ): List<Badge> {
            val provider = externalFusionProvider
            if (provider != null) {
                val custom = provider.fuse(trackBadges, videoWidth, videoHeight, lineName, episodeName)
                if (custom != null) return custom
            }
            val trackText = StringBuilder()
            if (trackBadges != null) {
                for (b in trackBadges) {
                    val trimmed = b.trim()
                    if (trimmed.isNotEmpty()) {
                        if (trackText.isNotEmpty()) trackText.append(' ')
                        trackText.append(trimmed)
                    }
                }
            }
            val metaText = StringBuilder()
            if (!lineName.isNullOrBlank()) {
                metaText.append(lineName.trim())
            }
            if (!episodeName.isNullOrBlank()) {
                if (metaText.isNotEmpty()) metaText.append(' ')
                metaText.append(episodeName.trim())
            }

            val channelA = extractFromText(trackText.toString(), true).toMutableMap()
            val hasRealDims = videoWidth > 0 && videoHeight > 0
            if (hasRealDims) {
                val realRes = resolutionFromDimensions(videoWidth, videoHeight)
                if (realRes != null) {
                    channelA["resolution"] = realRes
                } else {
                    channelA.remove("resolution")
                }
            }
            val channelB = extractFromText(metaText.toString(), false)

            val merged = LinkedHashMap<String, Badge>()
            if (hasRealDims) {
                channelA["resolution"]?.let { merged["resolution"] = it }
            } else {
                (channelA["resolution"] ?: channelB["resolution"])?.let { merged["resolution"] = it }
            }

            for (grp in arrayOf("dynamic_range", "audio", "codec")) {
                (channelA[grp] ?: channelB[grp])?.let { merged[grp] = it }
            }

            channelB["source_quality"]?.let { merged["source_quality"] = it }

            val dr = merged["dynamic_range"]
            val aud = merged["audio"]
            if (dr != null && "dr_dv" == dr.id && aud != null && "aud_atmos" == aud.id) {
                merged.remove("dynamic_range")
                merged.remove("audio")
                merged["combo_dv_atmos"] = Badge(
                    "combo_dv_atmos",
                    "DV · ATMOS",
                    "combo",
                    18,
                    0xE61E1E22.toInt(),
                    0xF21E1E22.toInt(),
                    0x38FFFFFF,
                    0xFFF5F5F7.toInt(),
                )
            }

            val ordered = ArrayList(merged.values)
            ordered.sortWith { a, b ->
                val c = a.priority.compareTo(b.priority)
                if (c != 0) c else a.id.compareTo(b.id)
            }
            if (ordered.size > MAX_BADGES) {
                return ArrayList(ordered.subList(0, MAX_BADGES))
            }
            return ordered
        }

        private fun resolutionFromDimensions(w: Int, h: Int): Badge? {
            return KinoStartSpecBadgeExtractorSupport.resolutionFromDimensions(w, h)
        }

        private fun hasToken(lower: String, token: String): Boolean {
            return KinoStartSpecBadgeExtractorSupport.hasToken(lower, token)
        }

        private fun extractFromText(raw: String, isTrack: Boolean): Map<String, Badge> {
            return KinoStartSpecBadgeExtractorSupport.extractFromText(raw, isTrack)
        }

        /**
         * Anti-overlap margin calculation aligned with player-hud-spec.md §4.1.
         *
         * @return `IntArray(2)` `{leftMarginPx, topMarginPx}`
         */
        @JvmStatic
        fun computeSafeMargins(
            safeLeftPx: Int,
            safeTopPx: Int,
            topHeaderBottomPx: Int,
            controlsVisible: Boolean,
            density: Float,
        ): IntArray {
            return KinoStartSpecBadgeExtractorSupport.computeSafeMargins(
                safeLeftPx,
                safeTopPx,
                topHeaderBottomPx,
                controlsVisible,
                density,
            )
        }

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
    private var shownForCurrentEpisode: Boolean = false
    private var pendingReveal: Boolean = false
    private var scheduledReveal: Boolean = false
    private var activeDisplay: Boolean = false
    private var miniModeSuppressed: Boolean = false
    private var topControlsVisible: Boolean = false
    private var safeLeftPx: Int = 0
    private var safeTopPx: Int = 0
    private var topHeaderBottomPx: Int = 0
    private val latestBadgesList = ArrayList<Badge>()

    private val showRunnable = Runnable { revealNow() }
    private val hideRunnable = Runnable { fadeOutNow() }

    init {
        tag = "player-start-spec-banner"
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isFocusable = false
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        val padH = dp(if (isTv) 12f else 10f)
        val padV = dp(if (isTv) 7f else 6f)
        setPadding(padH, padV, padH, padV)
        applySurface()
        visibility = View.GONE
        alpha = 0f
    }

    private fun dp(v: Float): Int {
        val d = resources?.displayMetrics?.density ?: 1f
        return max(1, (v * d).roundToInt())
    }

    private fun applySurface() {
        val bg = GradientDrawable()
        bg.cornerRadius = dp(if (isTv) 10f else 9f).toFloat()
        bg.setColor(if (reducedTransparency) 0xf51e1e22.toInt() else 0xd916161a.toInt())
        bg.setStroke(max(1, dp(1f)), if (reducedTransparency) 0x73ffffff else 0x2bffffff)
        background = bg
    }

    fun setAccessibilityFlags(reducedMotion: Boolean, reducedTransparency: Boolean) {
        this.reducedMotion = reducedMotion
        if (this.reducedTransparency != reducedTransparency) {
            this.reducedTransparency = reducedTransparency
            applySurface()
            renderPills(latestBadgesList)
        }
    }

    fun setMiniModeSuppressed(suppressed: Boolean) {
        this.miniModeSuppressed = suppressed
        if (suppressed) {
            if (scheduledReveal) {
                pendingReveal = true
            }
            cancel()
        }
    }

    fun isMiniModeSuppressed(): Boolean = miniModeSuppressed

    fun updateSafeLayout(safeLeft: Int, safeTop: Int, topHeaderBottom: Int) {
        this.safeLeftPx = max(0, safeLeft)
        this.safeTopPx = max(0, safeTop)
        this.topHeaderBottomPx = max(0, topHeaderBottom)
        applyLayoutMargins()
    }

    fun onControlsVisibilityChanged(controlsVisible: Boolean) {
        this.topControlsVisible = controlsVisible
        if (miniModeSuppressed) {
            cancel()
            return
        }
        if (controlsVisible) {
            if (activeDisplay) {
                cancel()
            } else if (scheduledReveal) {
                removeCallbacks(showRunnable)
                scheduledReveal = false
                pendingReveal = true
            }
        } else {
            applyLayoutMargins()
            if (!controlsVisible && pendingReveal && !miniModeSuppressed && latestBadgesList.isNotEmpty()) {
                pendingReveal = false
                renderPills(latestBadgesList)
                removeCallbacks(showRunnable)
                removeCallbacks(hideRunnable)
                scheduledReveal = true
                postDelayed(showRunnable, DELAY_MS)
            }
        }
    }

    fun resetEpisode() {
        shownForCurrentEpisode = false
        pendingReveal = false
        scheduledReveal = false
        latestBadgesList.clear()
        cancel()
    }

    fun cancel() {
        removeCallbacks(showRunnable)
        removeCallbacks(hideRunnable)
        animate().withEndAction(null).cancel()
        scheduledReveal = false
        activeDisplay = false
        visibility = View.GONE
        alpha = 0f
    }

    override fun onDetachedFromWindow() {
        cancel()
        super.onDetachedFromWindow()
    }

    val latestBadges: List<Badge>
        get() = Collections.unmodifiableList(latestBadgesList)

    /**
     * Triggers the start-of-playback spec banner once per episode after 350ms when video dimensions
     * are valid and the HUD setting is enabled.
     */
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
        this.topControlsVisible = controlsVisible
        this.miniModeSuppressed = miniMode
        if (miniMode) {
            cancel()
        }
        if (videoWidth <= 0 || videoHeight <= 0) return
        val badges = fuseSpecBadges(trackBadges, videoWidth, videoHeight, lineName, episodeName)
        latestBadgesList.clear()
        latestBadgesList.addAll(badges)
        if (shownForCurrentEpisode || !enabled || liveStream || miniMode || badges.isEmpty()) {
            return
        }
        shownForCurrentEpisode = true
        renderPills(badges)
        removeCallbacks(showRunnable)
        removeCallbacks(hideRunnable)
        scheduledReveal = false
        if (shouldDeferReveal(controlsVisible)) {
            pendingReveal = true
            return
        }
        pendingReveal = false
        scheduledReveal = true
        postDelayed(showRunnable, DELAY_MS)
    }

    private fun renderPills(badges: List<Badge>) {
        removeAllViews()
        val gap = dp(if (isTv) 8f else 6f)
        val padH = dp(if (isTv) 10f else 8f)
        val padV = dp(if (isTv) 4f else 3f)
        val corner = dp(if (isTv) 7f else 6f).toFloat()
        val textSp = if (isTv) 13.5f else 12f
        val badgeH = dp(if (isTv) 24f else 20f)
        var rendered = 0
        for (i in badges.indices) {
            val b = badges[i]
            val tokens = KinoObsidianBadges.expandBadgeTokens(b.label)
            var matchedAny = false
            for (tok in tokens) {
                val img = KinoObsidianBadges.createBadgeView(context, tok, badgeH)
                if (img != null) {
                    val imgLp = LayoutParams(img.layoutParams?.width ?: -2, badgeH)
                    if (rendered > 0) imgLp.leftMargin = gap
                    addView(img, imgLp)
                    rendered++
                    matchedAny = true
                }
            }
            if (!matchedAny) {
                val tv = TextView(context)
                tv.text = b.label
                tv.setTextColor(0xFFF5F5F7.toInt())
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
                tv.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                tv.setSingleLine(true)
                tv.includeFontPadding = false
                tv.gravity = Gravity.CENTER
                tv.setPadding(padH, padV, padH, padV)
                val pillBg = GradientDrawable()
                pillBg.cornerRadius = corner
                pillBg.setColor(if (reducedTransparency) 0xF21E1E22.toInt() else 0xE61E1E22.toInt())
                pillBg.setStroke(max(1, dp(if (isTv) 1.2f else 1f)), 0x38FFFFFF)
                tv.background = pillBg
                val lp = LayoutParams(-2, -2)
                if (rendered > 0) lp.leftMargin = gap
                addView(tv, lp)
                rendered++
            }
        }
    }

    private fun applyLayoutMargins() {
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val d = resources?.displayMetrics?.density ?: 1f
        val margins = computeSafeMargins(safeLeftPx, safeTopPx, topHeaderBottomPx, topControlsVisible, d)
        if (lp.leftMargin != margins[0] || lp.topMargin != margins[1]) {
            lp.leftMargin = margins[0]
            lp.topMargin = margins[1]
            layoutParams = lp
        }
    }

    private fun revealNow() {
        scheduledReveal = false
        if (miniModeSuppressed) {
            pendingReveal = true
            cancel()
            return
        }
        if (latestBadgesList.isEmpty()) return
        if (shouldDeferReveal(topControlsVisible)) {
            pendingReveal = true
            return
        }
        pendingReveal = false
        applyLayoutMargins()
        activeDisplay = true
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
        removeCallbacks(hideRunnable)
        postDelayed(hideRunnable, DISPLAY_MS)
    }

    private fun fadeOutNow() {
        activeDisplay = false
        animate().cancel()
        val dur = if (reducedMotion) REDUCED_FADE_MS else FADE_OUT_MS
        animate()
            .alpha(0f)
            .setDuration(dur)
            .setInterpolator(LinearInterpolator())
            .withEndAction {
                if (!activeDisplay) visibility = View.GONE
            }
            .start()
    }
}
