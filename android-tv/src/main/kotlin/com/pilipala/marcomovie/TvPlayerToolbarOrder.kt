/* SPDX-License-Identifier: GPL-3.0-only */
package com.pilipala.marcomovie

import android.content.SharedPreferences

/**
 * Pure-Kotlin ordering, labeling, sanitization, and tooltip placement policy for the Android TV
 * playback toolbar (both Modern Floating Card and Classic Dual-Bar styles).
 *
 * Separates [ALL_KNOWN_KEYS] (all actions supported by the toolbar, including legacy standalone
 * tools) from the default display layouts ([DEFAULT_MODERN_ORDER] / [DEFAULT_CLASSIC_ORDER] /
 * Live defaults), so existing users who saved a custom `tv_player_toolbar_order` retain their
 * chosen buttons and ordering until they explicitly reset to defaults.
 */
internal object TvPlayerToolbarOrder {
    const val KEY_PLAY_PAUSE = "play-pause"
    const val KEY_NEXT_EPISODE = "next-episode"
    const val KEY_EPISODES = "episodes"
    const val KEY_SUBTITLES = "subtitles"
    const val KEY_AUDIO_TRACKS = "audio-tracks"
    const val KEY_LINES = "lines"
    const val KEY_DANMAKU = "danmaku"
    const val KEY_SPEED = "speed"
    private const val LEGACY_KEY_TRACKS = "tracks"
    const val KEY_ASPECT = "aspect"
    const val KEY_EPG = "epg"
    const val KEY_DECODER = "decoder"
    const val KEY_SLEEP_TIMER = "sleep_timer"
    const val KEY_SKIP_INTRO = "skip-intro-tool"
    const val KEY_SKIP_OUTRO = "skip-outro-tool"
    const val KEY_MORE = "more"

    const val MAX_CUSTOM_TOOLBAR_ITEMS = 14

    /**
     * Modern TV VOD default (quick-access items, left-aligned): Play · Next · Episodes · Lines ·
     * Subtitles · AudioTracks · Danmu · Speed · Aspect · SkipIntro · Decoder · SleepTimer · More.
     */
    private val DEFAULT_MODERN_ORDER: List<String> =
        listOf(
            KEY_PLAY_PAUSE,
            KEY_NEXT_EPISODE,
            KEY_EPISODES,
            KEY_LINES,
            KEY_SUBTITLES,
            KEY_AUDIO_TRACKS,
            KEY_DANMAKU,
            KEY_SPEED,
            KEY_ASPECT,
            KEY_SKIP_INTRO,
            KEY_DECODER,
            KEY_SLEEP_TIMER,
            KEY_MORE
        )

    /**
     * Classic TV VOD default, grouped visually as:
     * [Episodes, Next] | [Lines/Quality] | [Danmu, Tracks, Speed] | [More].
     */
    private val DEFAULT_CLASSIC_ORDER: List<String> =
        listOf(
            KEY_EPISODES,
            KEY_NEXT_EPISODE,
            KEY_LINES,
            KEY_DANMAKU,
            KEY_SUBTITLES,
            KEY_AUDIO_TRACKS,
            KEY_SPEED,
            KEY_MORE
        )

    /** Modern TV Live default priority: Play · Channels · Lines · EPG · Next · Aspect · Decoder · Sleep · More. */
    private val DEFAULT_MODERN_LIVE_ORDER: List<String> =
        listOf(
            KEY_PLAY_PAUSE,
            KEY_EPISODES,
            KEY_LINES,
            KEY_EPG,
            KEY_NEXT_EPISODE,
            KEY_ASPECT,
            KEY_DECODER,
            KEY_SLEEP_TIMER,
            KEY_MORE
        )

    /**
     * Classic TV Live default (5 items), grouped visually as:
     * [Channels, Next] | [Lines, EPG] | [More].
     */
    private val DEFAULT_CLASSIC_LIVE_ORDER: List<String> =
        listOf(KEY_EPISODES, KEY_NEXT_EPISODE, KEY_LINES, KEY_EPG, KEY_MORE)

    /** All VOD-compatible actions available in the toolbar editor (defaults + optional/legacy tools). */
    private val ALL_MODERN_VOD_KEYS: List<String> =
        listOf(
            KEY_PLAY_PAUSE,
            KEY_NEXT_EPISODE,
            KEY_EPISODES,
            KEY_LINES,
            KEY_SUBTITLES,
            KEY_AUDIO_TRACKS,
            KEY_DANMAKU,
            KEY_SPEED,
            KEY_ASPECT,
            KEY_SKIP_INTRO,
            KEY_DECODER,
            KEY_SLEEP_TIMER,
            KEY_MORE,
            KEY_SKIP_OUTRO
        )

    private val ALL_CLASSIC_VOD_KEYS: List<String> =
        listOf(
            KEY_EPISODES,
            KEY_NEXT_EPISODE,
            KEY_LINES,
            KEY_DANMAKU,
            KEY_SUBTITLES,
            KEY_AUDIO_TRACKS,
            KEY_SPEED,
            KEY_MORE,
            KEY_ASPECT,
            KEY_SKIP_INTRO,
            KEY_SKIP_OUTRO,
            KEY_SLEEP_TIMER,
            KEY_DECODER
        )

    private val LIVE_APPLICABLE_MODERN_KEYS: Set<String> =
        linkedSetOf(
            KEY_PLAY_PAUSE,
            KEY_EPISODES,
            KEY_LINES,
            KEY_EPG,
            KEY_NEXT_EPISODE,
            KEY_ASPECT,
            KEY_SLEEP_TIMER,
            KEY_DECODER,
            KEY_MORE
        )

    private val LIVE_APPLICABLE_CLASSIC_KEYS: Set<String> =
        linkedSetOf(
            KEY_EPISODES,
            KEY_LINES,
            KEY_EPG,
            KEY_NEXT_EPISODE,
            KEY_ASPECT,
            KEY_SLEEP_TIMER,
            KEY_DECODER,
            KEY_MORE
        )

    private val ALL_KNOWN_KEYS: Set<String> =
        LinkedHashSet<String>(ALL_MODERN_VOD_KEYS.size + 1).apply {
            addAll(ALL_MODERN_VOD_KEYS)
            add(KEY_EPG)
        }

    class TooltipPlacement(
        @JvmField val left: Int,
        @JvmField val top: Int,
        @JvmField val arrowCenterX: Float
    )

    @JvmStatic
    fun defaultOrder(modernTv: Boolean): MutableList<String> =
        ArrayList(if (modernTv) DEFAULT_MODERN_ORDER else DEFAULT_CLASSIC_ORDER)

    @JvmStatic
    fun defaultLiveOrder(modernTv: Boolean): MutableList<String> =
        ArrayList(if (modernTv) DEFAULT_MODERN_LIVE_ORDER else DEFAULT_CLASSIC_LIVE_ORDER)

    @JvmStatic
    fun availableKeys(modernTv: Boolean): MutableList<String> =
        ArrayList(if (modernTv) ALL_MODERN_VOD_KEYS else ALL_CLASSIC_VOD_KEYS)

    @JvmStatic
    fun editableKeys(modern: Boolean, live: Boolean): MutableList<String> {
        val result: MutableList<String> =
            if (live) {
                ArrayList(if (modern) LIVE_APPLICABLE_MODERN_KEYS else LIVE_APPLICABLE_CLASSIC_KEYS)
            } else {
                availableKeys(modern)
            }
        result.remove(KEY_MORE)
        if (live) result.remove(KEY_EPG)
        return result
    }

    @JvmStatic
    fun isPinnedKey(key: String?): Boolean = KEY_MORE == key

    @JvmStatic
    fun isKnownKey(key: String?): Boolean = key != null && ALL_KNOWN_KEYS.contains(key)

    @JvmStatic
    fun saved(prefs: SharedPreferences, live: Boolean): String {
        val previous = prefs.getString(Prefs.TV_PLAYER_TOOLBAR_ORDER, "") ?: ""
        return if (live) prefs.getString(Prefs.TV_LIVE_TOOLBAR_ORDER, previous) ?: previous else previous
    }

    @JvmStatic
    fun sanitize(raw: Any?): String? = Prefs.sanitizeTvToolbarOrder(raw)

    @JvmStatic
    fun resolveOrder(savedRaw: String?, modernTv: Boolean): MutableList<String> =
        resolveOrder(savedRaw, modernTv, false)

    @JvmStatic
    fun resolveOrder(savedRaw: String?, modernTv: Boolean, live: Boolean): MutableList<String> {
        if (savedRaw == null || savedRaw.trim().isEmpty()) {
            return if (live) defaultLiveOrder(modernTv) else defaultOrder(modernTv)
        }
        val allowed: Set<String> =
            if (live) {
                if (modernTv) LIVE_APPLICABLE_MODERN_KEYS else LIVE_APPLICABLE_CLASSIC_KEYS
            } else {
                LinkedHashSet(availableKeys(modernTv))
            }
        val resolved = ArrayList<String>()
        for (token in savedRaw.split(',')) {
            val key = token.trim()
            if (LEGACY_KEY_TRACKS == key) {
                if (allowed.contains(KEY_SUBTITLES) && !resolved.contains(KEY_SUBTITLES)) {
                    resolved.add(KEY_SUBTITLES)
                }
                if (allowed.contains(KEY_AUDIO_TRACKS) && !resolved.contains(KEY_AUDIO_TRACKS)) {
                    resolved.add(KEY_AUDIO_TRACKS)
                }
                continue
            }
            if (allowed.contains(key) && !resolved.contains(key)) {
                resolved.add(key)
            }
        }
        if (resolved.isEmpty()) {
            return if (live) defaultLiveOrder(modernTv) else defaultOrder(modernTv)
        }
        if (live && !resolved.contains(KEY_EPG)) {
            val afterLines = resolved.indexOf(KEY_LINES)
            if (afterLines >= 0) {
                resolved.add(afterLines + 1, KEY_EPG)
            } else {
                val moreIdx = resolved.indexOf(KEY_MORE)
                if (moreIdx >= 0) resolved.add(moreIdx, KEY_EPG)
                else resolved.add(KEY_EPG)
            }
        }
        if (!resolved.contains(KEY_MORE)) {
            resolved.add(KEY_MORE)
        }
        return resolved
    }

    /**
     * Semantic visual grouping bucket for Classic Two-Tier bottom toolbar spacing (purely visual
     * spacing/dividers; never creates focusable headers).
     */
    @JvmStatic
    fun groupBucket(key: String?, live: Boolean): Int {
        if (key == null) return 3
        if (live) {
            return when (key) {
                KEY_PLAY_PAUSE, KEY_EPISODES, KEY_NEXT_EPISODE -> 0
                KEY_LINES, KEY_EPG -> 1
                else -> 2
            }
        }
        return when (key) {
            KEY_PLAY_PAUSE, KEY_EPISODES, KEY_NEXT_EPISODE -> 0
            KEY_LINES -> 1
            KEY_DANMAKU, KEY_SUBTITLES, KEY_AUDIO_TRACKS, KEY_SPEED -> 2
            else -> 3
        }
    }

    /**
     * Determines whether the Lines/Quality action is meaningful for the current session: always
     * shown for live or multi-line/multi-quality VOD, or network VOD with cross-source switching;
     * hidden for standalone single local files without alternate lines or qualities.
     */
    @JvmStatic
    fun shouldShowLinesAction(
        live: Boolean,
        lineCount: Int,
        qualityCount: Int,
        localFile: Boolean,
        hasCrossSourceSearch: Boolean
    ): Boolean {
        if (live) return true
        if (lineCount > 1 || qualityCount > 1) return true
        return !localFile && hasCrossSourceSearch
    }

    @JvmStatic
    fun visibleOrderForSession(
        savedRaw: String?,
        modernTv: Boolean,
        live: Boolean,
        multiEpisode: Boolean
    ): MutableList<String> {
        val base = resolveOrder(savedRaw, modernTv, live)
        if (live || multiEpisode) return base
        val filtered = ArrayList<String>(base.size)
        for (key in base) {
            if (KEY_NEXT_EPISODE == key || KEY_EPISODES == key) continue
            filtered.add(key)
        }
        return filtered
    }

    @JvmStatic
    fun mergeEditedOrder(
        existingSavedRaw: String?,
        editedStyleOrder: List<String>?,
        modernTv: Boolean
    ): String {
        val normalized = resolveOrder(joinKeys(editedStyleOrder), modernTv, false)
        val activeDefaults = defaultOrder(modernTv)
        if (normalized == activeDefaults &&
            (existingSavedRaw == null ||
                existingSavedRaw.trim().isEmpty() ||
                isDefaultOrder(existingSavedRaw, !modernTv))
        ) {
            return ""
        }
        val merged = ArrayList(normalized)
        if (!modernTv && !merged.contains(KEY_PLAY_PAUSE)) {
            // Preserve play-pause for Modern TV when the user edits from Classic style.
            var insertAt = 0
            if (existingSavedRaw != null && existingSavedRaw.trim().isNotEmpty()) {
                val existingModern = resolveOrder(existingSavedRaw, true, false)
                val prevIdx = existingModern.indexOf(KEY_PLAY_PAUSE)
                if (prevIdx > 0) {
                    for (p in prevIdx - 1 downTo 0) {
                        val mIdx = merged.indexOf(existingModern[p])
                        if (mIdx >= 0) {
                            insertAt = mIdx + 1
                            break
                        }
                    }
                }
            }
            merged.add(insertAt, KEY_PLAY_PAUSE)
        }
        return joinKeys(merged)
    }

    @JvmStatic
    fun isDefaultOrder(savedRaw: String?, modernTv: Boolean): Boolean {
        if (savedRaw == null || savedRaw.trim().isEmpty()) return true
        return resolveOrder(savedRaw, modernTv, false) == defaultOrder(modernTv)
    }

    @JvmStatic
    fun moveItem(order: MutableList<String>?, fromIndex: Int, delta: Int): Boolean =
        KinoPlayerToolbarLabelAndLayoutSupport.moveItem(order, fromIndex, delta)

    @JvmStatic
    fun settingsLabel(key: String?): String =
        KinoPlayerToolbarLabelAndLayoutSupport.settingsLabel(key)

    @JvmStatic
    fun shortChipLabel(key: String?): String =
        KinoPlayerToolbarLabelAndLayoutSupport.shortChipLabel(key)

    @JvmStatic
    fun settingsSummary(savedRaw: String?, modernTv: Boolean): String =
        KinoPlayerToolbarLabelAndLayoutSupport.settingsSummary(savedRaw, modernTv)

    @JvmStatic
    fun tooltipLabel(
        key: String?,
        live: Boolean,
        playing: Boolean,
        speed: Float,
        introSec: Int,
        outroSec: Int,
        engineMode: Int
    ): String =
        KinoPlayerToolbarLabelAndLayoutSupport.tooltipLabel(
            key,
            live,
            playing,
            speed,
            introSec,
            outroSec,
            engineMode
        )

    @JvmStatic
    fun classicPillLabel(key: String?, live: Boolean, speed: Float, playing: Boolean): String =
        classicPillLabel(key, live, speed, playing, 0)

    @JvmStatic
    fun classicPillLabel(
        key: String?,
        live: Boolean,
        speed: Float,
        playing: Boolean,
        engineMode: Int
    ): String =
        KinoPlayerToolbarLabelAndLayoutSupport.classicPillLabel(
            key,
            live,
            speed,
            playing,
            engineMode
        )

    @JvmStatic
    fun computeTooltipPlacement(
        containerWidth: Int,
        containerHeight: Int,
        anchorCenterX: Int,
        anchorTopY: Int,
        bubbleWidth: Int,
        bubbleHeight: Int,
        edgeMarginPx: Int,
        gapPx: Int,
        minArrowInsetPx: Float
    ): TooltipPlacement =
        KinoPlayerToolbarLabelAndLayoutSupport.computeTooltipPlacement(
            containerWidth,
            containerHeight,
            anchorCenterX,
            anchorTopY,
            bubbleWidth,
            bubbleHeight,
            edgeMarginPx,
            gapPx,
            minArrowInsetPx
        )

    private fun joinKeys(keys: List<String>?): String =
        KinoPlayerToolbarLabelAndLayoutSupport.joinKeys(keys)
}
