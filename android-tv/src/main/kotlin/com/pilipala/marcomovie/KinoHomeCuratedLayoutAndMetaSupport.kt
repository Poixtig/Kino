// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.KeyEvent
import java.util.Collections
import java.util.regex.Pattern
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * Pure curated-home shelf layout, hero backdrop geometry/parallax, history badge/signature,
 * metadata deduplication, and DPAD key policy helpers extracted from [HomeCuratedRenderer].
 */
internal object KinoHomeCuratedLayoutAndMetaSupport {

    private val RX_TAG_TOKENS = Pattern.compile("[,，、/|;；\\s]+")
    private const val DEFAULT_HERO_SUMMARY = "点击即可从你已添加的片源自动匹配高清线路播放"

    @JvmStatic
    fun initialDramaCards(
        count: Int,
        initialHero: Boolean,
        viewportWidth: Int,
        cardWidth: Int
    ): Int {
        if (!initialHero || viewportWidth <= 0 || cardWidth <= 0) return count
        val visible = (viewportWidth + cardWidth - 1) / cardWidth
        return minOf(count, visible + 1)
    }

    @JvmStatic
    fun deferStartupMovieShelf(
        cold: Boolean,
        firstRowPresent: Boolean,
        abovePx: Int,
        viewportHeight: Int,
        savedFocus: String?
    ): Boolean {
        return cold &&
            firstRowPresent &&
            viewportHeight > 0 &&
            abovePx >= viewportHeight &&
            (savedFocus == null || savedFocus == "home-curated-hero-play")
    }

    @JvmStatic
    fun selectCuratedRecentHistory(
        all: List<WatchHistory.Entry>?,
        privateMode: Boolean,
        maxCount: Int
    ): List<WatchHistory.Entry> {
        if (privateMode || all.isNullOrEmpty() || maxCount <= 0) {
            return Collections.emptyList()
        }
        val cap = minOf(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, maxCount)
        val picked = ArrayList<WatchHistory.Entry>(minOf(cap, all.size))
        for (e in all) {
            if (e.title == null || e.title.trim().isEmpty()) continue
            picked.add(e)
            if (picked.size >= cap) break
        }
        return picked
    }

    @JvmStatic
    fun formatCuratedHistoryBadge(e: WatchHistory.Entry?): String {
        if (e == null) return ""
        val ep = e.episode?.trim() ?: ""
        val titleTrim = e.title?.trim() ?: ""
        if (ep.isNotEmpty() && !ep.equals(titleTrim, ignoreCase = true)) {
            if (ep.length > 10) {
                val epNum = TvSeriesScraper.extractEpisodeNumber(ep)
                if (epNum > 0) {
                    return "▶ 第" + (if (epNum < 10) "0$epNum" else epNum.toString()) + "集"
                }
            }
            return "▶ $ep"
        }
        if (e.complete()) return "▶ 已看完"
        if (e.position > 0) return "▶ " + PlaybackController.formatTime(e.position)
        return "▶ 续播"
    }

    @JvmStatic
    fun buildCuratedHistorySignature(entries: List<WatchHistory.Entry>?): String {
        if (entries.isNullOrEmpty()) return ""
        val sb = StringBuilder()
        val limit = minOf(TvHomeSections.FULL_ROW_CONTINUE_WATCHING_LIMIT, entries.size)
        for (i in 0 until limit) {
            val e = entries[i] ?: continue
            sb.append(e.site ?: "")
                .append('|')
                .append(e.id ?: "")
                .append('|')
                .append(e.episode ?: "")
                .append('|')
                .append(e.position)
                .append('|')
                .append(e.duration)
                .append('|')
                .append(e.poster ?: "")
                .append(';')
        }
        return sb.toString()
    }

    @JvmStatic
    fun computeCuratedHeroHeightDp(
        winHDp: Int,
        fullBleedTvHero: Boolean,
        tvTopBar: Boolean
    ): Int {
        if (!fullBleedTvHero) return 256
        val minFloor = if (tvTopBar) 334 else 316
        return maxOf(minFloor, minOf(460, (winHDp * 0.72f).roundToInt()))
    }

    @JvmStatic
    fun computeImmersiveBackdropStageHeightDp(winHDp: Int): Int {
        if (winHDp <= 0) return 0
        val minH = ceil((winHDp * 0.88f).toDouble()).toInt()
        val maxH = floor((winHDp * 0.92f).toDouble()).toInt()
        val targetH = (winHDp * 0.915f).roundToInt()
        return maxOf(minH, minOf(maxH, targetH))
    }

    @JvmStatic
    fun shouldAllowCardAmbientFollow(
        fullBleedTvHero: Boolean,
        scrollY: Int,
        stageHeightPx: Int
    ): Boolean {
        if (!fullBleedTvHero || stageHeightPx <= 0) return true
        return scrollY >= (stageHeightPx * 0.72f).roundToInt()
    }

    @JvmStatic
    fun computeBackdropScrollAlpha(scrollY: Int, stageHeightPx: Int): Float {
        if (stageHeightPx <= 0) return 0f
        if (scrollY <= 0) return 1f
        val fadeSpan = stageHeightPx * 0.72f
        if (scrollY >= fadeSpan) return 0f
        val t = scrollY / fadeSpan
        val smooth = t * t * (3f - 2f * t)
        return maxOf(0f, minOf(1f, 1f - smooth))
    }

    @JvmStatic
    fun computeBackdropParallaxY(scrollY: Int, stageHeightPx: Int): Float {
        if (stageHeightPx <= 0 || scrollY <= 0) return 0f
        return -maxOf(0, scrollY) * 0.35f
    }

    @JvmStatic
    fun estimateCuratedHeroMaxInfoHeightDp(winHDp: Int, fullBleedTvHero: Boolean): Int {
        val compactHero = fullBleedTvHero && winHDp <= 470
        val logoMaxH = if (fullBleedTvHero) (if (compactHero) 54 else 96) else 54
        val textMaxH = if (fullBleedTvHero) (if (compactHero) 64 else 96) else 64
        val titleMaxH =
            TvArtisticTitleView.estimateMaxTitleHeightDp(logoMaxH, textMaxH, compactHero)
        return 17 + 4 + titleMaxH + 5 + 23 + 6 + 40 + 12 + 44
    }

    @JvmStatic
    fun heroVisibleForArtwork(scrollY: Int, height: Int, topLibraryRow: Boolean): Boolean {
        return computeBackdropScrollAlpha(scrollY, height) > 0.005f &&
            (!topLibraryRow || scrollY < height * 0.55f)
    }

    @JvmStatic
    fun resolveCuratedHeroLeftIndex(
        tvLeftDock: Boolean,
        currentIndex: Int,
        heroCount: Int
    ): Int {
        if (heroCount <= 1) return if (tvLeftDock) -1 else 0
        if (currentIndex > 0) return currentIndex - 1
        return if (tvLeftDock) -1 else (heroCount - 1)
    }

    @JvmStatic
    fun formatCuratedHeroMeta(item: Cms.Video?): String {
        if (item == null) return ""
        val seen = LinkedHashSet<String>()
        val meta = StringBuilder()
        val year = item.year?.trim() ?: ""
        if (year.isNotEmpty() && seen.add(ImmersivePoster.normalizeFactTokenKey(year))) {
            meta.append(year)
        }
        val area = dedupMetaField(item.area, " / ", 2, seen)
        if (area.isNotEmpty()) {
            if (meta.isNotEmpty()) meta.append(" · ")
            meta.append(area)
        }
        val genre = dedupMetaField(item.genre, " ", 3, seen)
        if (genre.isNotEmpty()) {
            if (meta.isNotEmpty()) meta.append(" · ")
            meta.append(genre)
        }
        return meta.toString()
    }

    private fun dedupMetaField(
        raw: String?,
        sep: String,
        maxItems: Int,
        seen: MutableSet<String>
    ): String {
        if (raw == null || raw.trim().isEmpty()) return ""
        val tokens = RX_TAG_TOKENS.split(raw.trim())
        val out = StringBuilder()
        var added = 0
        for (token in tokens) {
            val clean = token.trim()
            if (clean.isEmpty()) continue
            if (!seen.add(ImmersivePoster.normalizeFactTokenKey(clean))) continue
            if (out.isNotEmpty()) out.append(sep)
            out.append(clean)
            if (++added >= maxItems) break
        }
        return out.toString()
    }

    @JvmStatic
    fun formatCuratedHeroSummary(item: Cms.Video?): String {
        if (item == null) return DEFAULT_HERO_SUMMARY
        val d = item.description?.trim() ?: ""
        if (d.isNotEmpty() && !TvCuratedHome.looksLikeMetadataSubtitle(d)) {
            return d
        }
        val actor = item.actor?.trim() ?: ""
        if (actor.isNotEmpty()) {
            return "主演：$actor"
        }
        return DEFAULT_HERO_SUMMARY
    }

    @JvmStatic
    fun computeShelfScrollX(
        currentScrollX: Int,
        cardLeft: Int,
        slotStepPx: Int,
        leftMarginPx: Int,
        maxScrollX: Int
    ): Int {
        val clampedMax = maxOf(0, maxScrollX)
        val baseScroll = maxOf(0, minOf(clampedMax, currentScrollX))
        val step = maxOf(1, slotStepPx)
        val minComfort = baseScroll + leftMarginPx
        val maxComfort = baseScroll + leftMarginPx + step * 2
        if (cardLeft > maxComfort) {
            return maxOf(0, minOf(clampedMax, cardLeft - (leftMarginPx + step * 2)))
        }
        if (cardLeft < minComfort) {
            return maxOf(0, minOf(clampedMax, cardLeft - leftMarginPx))
        }
        return baseScroll
    }

    @JvmStatic
    fun acceptHeroRepeat(repeatCount: Int, elapsedMs: Long): Boolean =
        repeatCount == 0 || elapsedMs >= 140L

    @JvmStatic
    fun carouselHandlesKey(key: Int, count: Int, index: Int, leftDock: Boolean): Boolean {
        if (count <= 1) return false
        return key == KeyEvent.KEYCODE_DPAD_RIGHT ||
            (key == KeyEvent.KEYCODE_DPAD_LEFT &&
                resolveCuratedHeroLeftIndex(leftDock, index, count) >= 0)
    }

    @JvmStatic
    fun shouldEagerLoadCuratedCard(
        tvDevice: Boolean,
        scrollY: Int,
        firstShelf: Boolean,
        cardIndex: Int
    ): Boolean {
        if (!tvDevice || scrollY > 0) return true
        return firstShelf && cardIndex in 0..6
    }
}
