// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.provider.Settings
import android.view.Gravity
import java.util.Locale
import java.util.regex.Pattern
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure UI layout, focus-boundary, permission-fallback, and detail-caption policies extracted from
 * [GlobalSearchScreen], [TvV17DetailScreen], [HomeScreen], and [MainActivity].
 */
object KinoUiLayoutPolicy {

    private val HEX_HASH_FILENAME_PATTERN: Pattern =
        Pattern.compile("^[0-9a-fA-F]{16,}\\.[a-z0-9]{2,5}$")

    // -------------------------------------------------------------------------
    // GlobalSearchScreen focus & search-thread policies
    // -------------------------------------------------------------------------

    @JvmStatic
    fun shouldAutoCollapseLeftPanelOnSubmit(
        tvDevice: Boolean,
        remember: Boolean,
        focusFirstOnResult: Boolean,
        hasQuery: Boolean
    ): Boolean = tvDevice && hasQuery && (remember || focusFirstOnResult)

    @JvmStatic
    fun shouldAutoCollapseOnFocusLeaveKeyboard(
        tvDevice: Boolean,
        alreadyCollapsed: Boolean,
        oldInLeftPanel: Boolean,
        newInRightPanel: Boolean
    ): Boolean = tvDevice && !alreadyCollapsed && oldInLeftPanel && newInRightPanel

    @JvmStatic
    fun shouldAutoExpandOnLeftBoundary(
        tvDevice: Boolean,
        leftCollapsed: Boolean,
        atLeftBoundary: Boolean
    ): Boolean = tvDevice && leftCollapsed && atLeftBoundary

    @JvmStatic
    fun shouldFocusRightFromLeftPanelBoundary(
        tvDevice: Boolean,
        leftCollapsed: Boolean,
        imeEditingInput: Boolean,
        hasSameRowRightSiblingInLeftPanel: Boolean
    ): Boolean = tvDevice && !leftCollapsed && !imeEditingInput && !hasSameRowRightSiblingInLeftPanel

    @JvmStatic
    fun rectanglesShareRow(aTop: Int, aBottom: Int, bTop: Int, bBottom: Int): Boolean {
        val minH = min(aBottom - aTop, bBottom - bTop)
        if (minH <= 0) return false
        val overlap = min(aBottom, bBottom) - max(aTop, bTop)
        return overlap > 0 && overlap * 4 >= minH
    }

    @JvmStatic
    fun safeSelectionIndex(requested: Int, textLength: Int): Int {
        if (textLength <= 0) return 0
        return max(0, min(textLength, requested))
    }

    @JvmStatic
    fun computeEffectiveSearchThreads(
        requestedThreads: Int,
        tvDevice: Boolean,
        lowRamTv: Boolean
    ): Int {
        val clamped = max(2, min(8, requestedThreads))
        return if (tvDevice && lowRamTv) min(clamped, 3) else clamped
    }

    @JvmStatic
    fun isLowRamMemoryClass(lowRamFlag: Boolean, memoryClassMb: Int, maxHeapBytes: Long): Boolean {
        if (lowRamFlag) return true
        if (memoryClassMb in 1..128) return true
        return maxHeapBytes > 0L && maxHeapBytes <= 128L * 1024L * 1024L
    }

    @JvmStatic
    fun collectSearchableGroups(sites: List<Cms.Site?>?): List<String> {
        val groups = ArrayList<String>()
        if (sites == null) return groups
        for (site in sites) {
            if (site == null || !site.searchable || SourceController.unsupportedRuntimeReason(site).isNotEmpty()) {
                continue
            }
            val group = SourcePicker.siteGroup(site)
            if (!groups.contains(group)) groups.add(group)
        }
        return groups
    }

    @JvmStatic
    fun filterSitesByGroup(sites: List<Cms.Site?>?, group: String?): List<Cms.Site> {
        if (sites.isNullOrEmpty()) return emptyList()
        val nonNull = sites.filterNotNull()
        val target = group?.trim().orEmpty()
        if (target.isEmpty()) return nonNull
        val filtered = nonNull.filter { target == SourcePicker.siteGroup(it) }
        return filtered.ifEmpty { nonNull }
    }

    // -------------------------------------------------------------------------
    // TvV17DetailScreen layout & caption helpers
    // -------------------------------------------------------------------------

    @JvmStatic
    fun computeDetailLogoMaxBoundsDp(windowHeightPx: Int, density: Float): IntArray {
        val safeDensity = max(1f, density)
        val heightDp = max(360f, windowHeightPx / safeDensity)
        return when {
            heightDp >= 510f -> intArrayOf(540, 118)
            heightDp >= 465f -> intArrayOf(480, 102)
            else -> intArrayOf(440, 88)
        }
    }

    @JvmStatic
    fun computeBreathingHeightPx(windowHeightPx: Int, topInsetPx: Int, density: Float): Int {
        val safeDensity = max(1f, density)
        val heightDp = max(360f, windowHeightPx / safeDensity)
        val minTopClearancePx = max(0, topInsetPx) + (12f * safeDensity).roundToInt()
        val ratio = if (heightDp >= 500f) 0.355f else 0.295f
        val targetTitleTopPx = (max(0, windowHeightPx) * ratio).roundToInt()
        val maxCapPx = ((if (heightDp >= 500f) 252f else 192f) * safeDensity).roundToInt()
        return max(minTopClearancePx, min(maxCapPx, targetTitleTopPx))
    }

    @JvmStatic
    fun computeBottomAnchoredInnerBreathingPx(
        scrollViewportH: Int,
        heroHeightPx: Int,
        minInnerGapPx: Int,
        bottomMarginPx: Int
    ): Int {
        val safeMin = max(0, minInnerGapPx)
        if (scrollViewportH <= 0 || heroHeightPx <= 0) return safeMin
        val maxInner = max(safeMin, (scrollViewportH * 0.56f).roundToInt())
        val target = scrollViewportH - heroHeightPx - max(0, bottomMarginPx)
        return max(safeMin, min(maxInner, target))
    }

    @JvmStatic
    fun computeWorkbenchFoldGapPx(
        scrollViewportH: Int,
        heroBottomPx: Int,
        minGapPx: Int,
        maxExtraGapPx: Int
    ): Int {
        val safeMin = max(0, minGapPx)
        if (scrollViewportH <= 0 || heroBottomPx <= 0) return safeMin
        val needed = scrollViewportH - heroBottomPx
        val clampedExtra = max(0, min(max(0, maxExtraGapPx), needed - safeMin))
        return safeMin + clampedExtra
    }

    @JvmStatic
    fun computeScrollCueAlpha(scrollY: Int, fadeRangePx: Int): Float {
        if (scrollY <= 0) return 1f
        val range = max(1, fadeRangePx)
        val progress = min(1f, scrollY / range.toFloat())
        val rem = 1f - progress
        return rem * rem
    }

    @JvmStatic
    fun computeScrollTopMarginPx(topInsetPx: Int): Int = max(0, topInsetPx)

    @JvmStatic
    fun computeInnerBreathingHeightPx(windowHeightPx: Int, topInsetPx: Int, density: Float): Int {
        val safeDensity = max(1f, density)
        val totalFromScreenTop = computeBreathingHeightPx(windowHeightPx, topInsetPx, safeDensity)
        val scrollTop = computeScrollTopMarginPx(topInsetPx)
        val minInnerGap = (12f * safeDensity).roundToInt()
        return max(minInnerGap, totalFromScreenTop - scrollTop)
    }

    @JvmStatic
    fun cleanSynopsisText(raw: String?): String {
        if (raw == null) return ""
        val text = raw.trim()
        return if (text.isEmpty() || TvCuratedHome.looksLikeMetadataSubtitle(text)) "" else text
    }

    @JvmStatic
    fun extractRawHttpPath(url: String?): String {
        if (url == null) return ""
        val schemeEnd = url.indexOf("://")
        if (schemeEnd < 0) return ""
        val authorityStart = schemeEnd + 3
        var end = url.length
        val queryIdx = url.indexOf('?', authorityStart)
        if (queryIdx in 0 until end) end = queryIdx
        val hashIdx = url.indexOf('#', authorityStart)
        if (hashIdx in 0 until end) end = hashIdx
        val pathStart = url.indexOf('/', authorityStart)
        if (pathStart < 0 || pathStart >= end) return ""
        return url.substring(pathStart, end)
    }

    @JvmStatic
    fun extractFilenameFromUrl(rawUrl: String?): String {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return ""
        val trimmed = rawUrl.trim()
        if (!trimmed.regionMatches(0, "http://", 0, 7, ignoreCase = true) &&
            !trimmed.regionMatches(0, "https://", 0, 8, ignoreCase = true)
        ) {
            return ""
        }
        val path = extractRawHttpPath(trimmed)
        if (path.isEmpty()) return ""
        val slash = path.lastIndexOf('/')
        val base = if (slash >= 0) path.substring(slash + 1) else path
        if (base.isEmpty()) return ""
        val decoded = MediaBadges.percentDecodeUtf8PreservePlus(base).trim()
        val lower = decoded.lowercase(Locale.ROOT)
        if (lower == "index.m3u8" ||
            lower == "playlist.m3u8" ||
            lower == "master.m3u8" ||
            lower == "video.m3u8" ||
            lower == "play.m3u8" ||
            lower == "stream.m3u8" ||
            lower == "stream.ts" ||
            lower.endsWith(".php") ||
            lower.endsWith(".html") ||
            decoded.length < 5 ||
            HEX_HASH_FILENAME_PATTERN.matcher(decoded).matches()
        ) {
            return ""
        }
        if (lower.endsWith(".mp4") ||
            lower.endsWith(".mkv") ||
            lower.endsWith(".mov") ||
            lower.endsWith(".avi") ||
            lower.endsWith(".ts") ||
            lower.endsWith(".m2ts") ||
            lower.endsWith(".iso") ||
            lower.endsWith(".flv") ||
            lower.endsWith(".webm") ||
            lower.endsWith(".m3u8")
        ) {
            return decoded
        }
        return ""
    }

    @JvmStatic
    fun formatEpisodeFileCaption(line: Cms.Line?, episode: Cms.Episode?): String {
        if (episode == null) return ""
        val lineName = line?.name?.trim().orEmpty()
        val epName = episode.name?.trim().orEmpty()
        val urlFile = extractFilenameFromUrl(episode.url)
        var display = epName
        if (urlFile.isNotEmpty() &&
            !urlFile.equals(epName, ignoreCase = true) &&
            (epName.isEmpty() ||
                epName.length <= 8 ||
                epName == "播放" ||
                epName == "正片" ||
                epName == "高清" ||
                epName.equals("HD", ignoreCase = true))
        ) {
            display = if (epName.isEmpty()) urlFile else "$epName · $urlFile"
        }
        if (display.isEmpty()) return ""
        return if (lineName.isEmpty()) display else "$lineName  ·  $display"
    }

    // -------------------------------------------------------------------------
    // HomeScreen & MainActivity policies
    // -------------------------------------------------------------------------

    @JvmStatic
    fun deferPluginLibrary(
        publicTvHome: Boolean,
        explicitSelection: Boolean,
        site: Cms.Site?
    ): Boolean = publicTvHome && !explicitSelection && (CspEngine.eligible(site) || NativePythonEngine.eligible(site))

    @JvmStatic
    fun canRestoreDeferredLibrary(
        publicTvHome: Boolean,
        config: Cms.Config?,
        selected: String?,
        interrupted: String?
    ): Boolean {
        if (config == null || selected.isNullOrEmpty() || selected != interrupted) return false
        for (candidate in config.sites) {
            if (candidate != null && selected == candidate.key) {
                return deferPluginLibrary(publicTvHome, false, candidate)
            }
        }
        return false
    }

    @JvmStatic
    fun isCategoryReturnEligible(
        focusTag: String?,
        inCategory: Boolean,
        scrolledOrPastFirstRow: Boolean
    ): Boolean {
        if (!inCategory || !scrolledOrPastFirstRow || focusTag == null) return false
        return focusTag.startsWith("home-video:") ||
            focusTag == "home-load-more" ||
            focusTag == "home-earlier"
    }

    @JvmStatic
    fun isManageAllFilesAction(action: String?): Boolean =
        "android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION" == action ||
            "android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION" == action

    @JvmStatic
    fun storagePermissionFallbackActions(sdkInt: Int): List<String> {
        val actions = ArrayList<String>(3)
        if (sdkInt >= 30) {
            actions.add("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION")
            actions.add("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION")
        }
        actions.add(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        return actions
    }

    @JvmStatic
    fun computeToastLayout(
        containerW: Int,
        dockW: Int,
        dockH: Int,
        dockGravity: Int,
        dockBottomMargin: Int,
        dockRightMargin: Int,
        dp10: Int,
        dp24: Int,
        dp32: Int,
        minWidthPx: Int,
        maxCapPx: Int
    ): IntArray {
        val safeW = max(dp32 * 4, containerW)
        var bottomMargin = dp24
        var rightMargin = 0
        if (dockW > 0 || dockH > 0) {
            val vGrav = dockGravity and Gravity.VERTICAL_GRAVITY_MASK
            val hGrav = dockGravity and Gravity.HORIZONTAL_GRAVITY_MASK
            if (vGrav == Gravity.BOTTOM) {
                bottomMargin = max(bottomMargin, dockH + dockBottomMargin + dp10)
            } else if (vGrav != Gravity.TOP &&
                hGrav == Gravity.RIGHT &&
                dockW > 0 &&
                dockW < safeW / 2
            ) {
                rightMargin = dockW + dockRightMargin + dp10
            }
        }
        val availW = max(dp32 * 3, safeW - rightMargin - dp32)
        val preferredCap = min(maxCapPx, (availW * 0.78f).roundToInt())
        val maxWidth = min(availW, max(minWidthPx, preferredCap))
        return intArrayOf(bottomMargin, rightMargin, maxWidth)
    }
}
