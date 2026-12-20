package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Pure-Java ordering, labeling, sanitization, and tooltip placement policy for the Android TV
 * playback toolbar (both Modern Floating Card and Classic Dual-Bar styles).
 *
 * <p>Separates {@link #ALL_KNOWN_KEYS} (all actions supported by the toolbar, including legacy
 * standalone tools) from the default display layouts ({@link #DEFAULT_MODERN_ORDER} / {@link
 * #DEFAULT_CLASSIC_ORDER} / Live defaults), so existing users who saved a custom {@code
 * tv_player_toolbar_order} retain their chosen buttons and ordering until they explicitly reset to
 * defaults.
 */
final class TvPlayerToolbarOrder {
    static final String KEY_PLAY_PAUSE = "play-pause";
    static final String KEY_NEXT_EPISODE = "next-episode";
    static final String KEY_EPISODES = "episodes";
    static final String KEY_SUBTITLES = "subtitles";
    static final String KEY_AUDIO_TRACKS = "audio-tracks";
    static final String KEY_LINES = "lines";
    static final String KEY_DANMAKU = "danmaku";
    static final String KEY_SPEED = "speed";
    private static final String LEGACY_KEY_TRACKS = "tracks";
    static final String KEY_ASPECT = "aspect";
    static final String KEY_EPG = "epg";
    static final String KEY_DECODER = "decoder";
    static final String KEY_SLEEP_TIMER = "sleep_timer";
    static final String KEY_SKIP_INTRO = "skip-intro-tool";
    static final String KEY_SKIP_OUTRO = "skip-outro-tool";
    static final String KEY_MORE = "more";

    static final int MAX_CUSTOM_TOOLBAR_ITEMS = 14;

    /**
     * Modern TV VOD default (12 quick-access items, left-aligned): Play · Next · Episodes · Lines ·
     * Tracks · Danmu · Speed · Aspect · SkipIntro · Decoder · SleepTimer · More.
     */
    private static final List<String> DEFAULT_MODERN_ORDER =
            Collections.unmodifiableList(
                    Arrays.asList(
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
                            KEY_MORE));

    /**
     * Classic TV VOD default (7 items), grouped visually as:
     * [Episodes, Next] | [Lines/Quality] | [Danmu, Tracks, Speed] | [More].
     */
    private static final List<String> DEFAULT_CLASSIC_ORDER =
            Collections.unmodifiableList(
                    Arrays.asList(
                            KEY_EPISODES,
                            KEY_NEXT_EPISODE,
                            KEY_LINES,
                            KEY_DANMAKU,
                            KEY_SUBTITLES,
                            KEY_AUDIO_TRACKS,
                            KEY_SPEED,
                            KEY_MORE));

    /** Modern TV Live default priority: Play · Channels · Lines · EPG · Next · Aspect · Decoder · Sleep · More. */
    private static final List<String> DEFAULT_MODERN_LIVE_ORDER =
            Collections.unmodifiableList(
                    Arrays.asList(
                            KEY_PLAY_PAUSE,
                            KEY_EPISODES,
                            KEY_LINES,
                            KEY_EPG,
                            KEY_NEXT_EPISODE,
                            KEY_ASPECT,
                            KEY_DECODER,
                            KEY_SLEEP_TIMER,
                            KEY_MORE));

    /**
     * Classic TV Live default (5 items), grouped visually as:
     * [Channels, Next] | [Lines, EPG] | [More].
     */
    private static final List<String> DEFAULT_CLASSIC_LIVE_ORDER =
            Collections.unmodifiableList(
                    Arrays.asList(KEY_EPISODES, KEY_NEXT_EPISODE, KEY_LINES, KEY_EPG, KEY_MORE));

    /** All VOD-compatible actions available in the toolbar editor (defaults + optional/legacy tools). */
    private static final List<String> ALL_MODERN_VOD_KEYS =
            Collections.unmodifiableList(
                    Arrays.asList(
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
                            KEY_SKIP_OUTRO));

    private static final List<String> ALL_CLASSIC_VOD_KEYS =
            Collections.unmodifiableList(
                    Arrays.asList(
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
                            KEY_DECODER));

    private static final Set<String> LIVE_APPLICABLE_MODERN_KEYS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            Arrays.asList(
                                    KEY_PLAY_PAUSE,
                                    KEY_EPISODES,
                                    KEY_LINES,
                                    KEY_EPG,
                                    KEY_NEXT_EPISODE,
                                    KEY_ASPECT,
                                    KEY_SLEEP_TIMER,
                                    KEY_DECODER,
                                    KEY_MORE)));

    private static final Set<String> LIVE_APPLICABLE_CLASSIC_KEYS =
            Collections.unmodifiableSet(
                    new LinkedHashSet<>(
                            Arrays.asList(
                                    KEY_EPISODES,
                                    KEY_LINES,
                                    KEY_EPG,
                                    KEY_NEXT_EPISODE,
                                    KEY_ASPECT,
                                    KEY_SLEEP_TIMER,
                                    KEY_DECODER,
                                    KEY_MORE)));

    private static final Set<String> ALL_KNOWN_KEYS;

    static {
        LinkedHashSet<String> all = new LinkedHashSet<>();
        all.addAll(ALL_MODERN_VOD_KEYS);
        all.add(KEY_EPG);
        ALL_KNOWN_KEYS = Collections.unmodifiableSet(all);
    }

    static final class TooltipPlacement {
        final int left;
        final int top;
        final float arrowCenterX;

        TooltipPlacement(int left, int top, float arrowCenterX) {
            this.left = left;
            this.top = top;
            this.arrowCenterX = arrowCenterX;
        }
    }

    private TvPlayerToolbarOrder() {}

    static List<String> defaultOrder(boolean modernTv) {
        return new ArrayList<>(modernTv ? DEFAULT_MODERN_ORDER : DEFAULT_CLASSIC_ORDER);
    }

    static List<String> defaultLiveOrder(boolean modernTv) {
        return new ArrayList<>(modernTv ? DEFAULT_MODERN_LIVE_ORDER : DEFAULT_CLASSIC_LIVE_ORDER);
    }

    static List<String> availableKeys(boolean modernTv) {
        return new ArrayList<>(modernTv ? ALL_MODERN_VOD_KEYS : ALL_CLASSIC_VOD_KEYS);
    }

    static List<String> editableKeys(boolean modern, boolean live) {
        List<String> result =
                live
                        ? new ArrayList<>(
                                modern ? LIVE_APPLICABLE_MODERN_KEYS : LIVE_APPLICABLE_CLASSIC_KEYS)
                        : availableKeys(modern);
        result.remove(KEY_MORE);
        if (live) result.remove(KEY_EPG);
        return result;
    }

    static boolean isPinnedKey(String key) {
        return KEY_MORE.equals(key);
    }

    static boolean isKnownKey(String key) {
        return key != null && ALL_KNOWN_KEYS.contains(key);
    }

    static String saved(android.content.SharedPreferences prefs, boolean live) {
        String previous = prefs.getString(Prefs.TV_PLAYER_TOOLBAR_ORDER, "");
        return live ? prefs.getString(Prefs.TV_LIVE_TOOLBAR_ORDER, previous) : previous;
    }

    static String sanitize(Object raw) {
        return Prefs.sanitizeTvToolbarOrder(raw);
    }

    static List<String> resolveOrder(String savedRaw, boolean modernTv) {
        return resolveOrder(savedRaw, modernTv, false);
    }

    static List<String> resolveOrder(String savedRaw, boolean modernTv, boolean live) {
        if (savedRaw == null || savedRaw.trim().isEmpty()) {
            return live ? defaultLiveOrder(modernTv) : defaultOrder(modernTv);
        }
        Set<String> allowed =
                live
                        ? (modernTv ? LIVE_APPLICABLE_MODERN_KEYS : LIVE_APPLICABLE_CLASSIC_KEYS)
                        : new LinkedHashSet<>(availableKeys(modernTv));
        List<String> resolved = new ArrayList<>();
        for (String token : savedRaw.split(",")) {
            String key = token == null ? "" : token.trim();
            if (LEGACY_KEY_TRACKS.equals(key)) {
                if (allowed.contains(KEY_SUBTITLES) && !resolved.contains(KEY_SUBTITLES)) {
                    resolved.add(KEY_SUBTITLES);
                }
                if (allowed.contains(KEY_AUDIO_TRACKS) && !resolved.contains(KEY_AUDIO_TRACKS)) {
                    resolved.add(KEY_AUDIO_TRACKS);
                }
                continue;
            }
            if (allowed.contains(key) && !resolved.contains(key)) {
                resolved.add(key);
            }
        }
        if (resolved.isEmpty()) {
            return live ? defaultLiveOrder(modernTv) : defaultOrder(modernTv);
        }
        if (live && !resolved.contains(KEY_EPG)) {
            int afterLines = resolved.indexOf(KEY_LINES);
            if (afterLines >= 0) {
                resolved.add(afterLines + 1, KEY_EPG);
            } else {
                int moreIdx = resolved.indexOf(KEY_MORE);
                if (moreIdx >= 0) resolved.add(moreIdx, KEY_EPG);
                else resolved.add(KEY_EPG);
            }
        }
        if (!resolved.contains(KEY_MORE)) {
            resolved.add(KEY_MORE);
        }
        return resolved;
    }

    /**
     * Resolves the actually visible toolbar buttons for a given playback session (collapsing {@code
     * next-episode} and {@code episodes} on single-episode VOD while preserving relative order).
     */
    /**
     * Semantic visual grouping bucket for Classic Two-Tier bottom toolbar spacing (purely visual
     * spacing/dividers; never creates focusable headers).
     */
    static int groupBucket(String key, boolean live) {
        if (key == null) return 3;
        if (live) {
            if (KEY_PLAY_PAUSE.equals(key)
                    || KEY_EPISODES.equals(key)
                    || KEY_NEXT_EPISODE.equals(key)) {
                return 0;
            }
            if (KEY_LINES.equals(key) || KEY_EPG.equals(key)) {
                return 1;
            }
            return 2;
        }
        if (KEY_PLAY_PAUSE.equals(key)
                || KEY_EPISODES.equals(key)
                || KEY_NEXT_EPISODE.equals(key)) {
            return 0;
        }
        if (KEY_LINES.equals(key)) {
            return 1;
        }
        if (KEY_DANMAKU.equals(key)
                || KEY_SUBTITLES.equals(key)
                || KEY_AUDIO_TRACKS.equals(key)
                || KEY_SPEED.equals(key)) {
            return 2;
        }
        return 3;
    }

    /**
     * Determines whether the Lines/Quality action is meaningful for the current session: always
     * shown for live or multi-line/multi-quality VOD, or network VOD with cross-source switching;
     * hidden for standalone single local files without alternate lines or qualities.
     */
    static boolean shouldShowLinesAction(
            boolean live,
            int lineCount,
            int qualityCount,
            boolean localFile,
            boolean hasCrossSourceSearch) {
        if (live) return true;
        if (lineCount > 1 || qualityCount > 1) return true;
        return !localFile && hasCrossSourceSearch;
    }

    static List<String> visibleOrderForSession(
            String savedRaw, boolean modernTv, boolean live, boolean multiEpisode) {
        List<String> base = resolveOrder(savedRaw, modernTv, live);
        if (live || multiEpisode) return base;
        List<String> filtered = new ArrayList<>(base.size());
        for (String key : base) {
            if (KEY_NEXT_EPISODE.equals(key) || KEY_EPISODES.equals(key)) continue;
            filtered.add(key);
        }
        return filtered;
    }

    static String mergeEditedOrder(
            String existingSavedRaw, List<String> editedStyleOrder, boolean modernTv) {
        List<String> normalized = resolveOrder(joinKeys(editedStyleOrder), modernTv, false);
        List<String> activeDefaults = defaultOrder(modernTv);
        if (normalized.equals(activeDefaults)
                && (existingSavedRaw == null
                        || existingSavedRaw.trim().isEmpty()
                        || isDefaultOrder(existingSavedRaw, !modernTv))) {
            return "";
        }
        List<String> merged = new ArrayList<>(normalized);
        if (!modernTv && !merged.contains(KEY_PLAY_PAUSE)) {
            // Preserve play-pause for Modern TV when the user edits from Classic style.
            int insertAt = 0;
            if (existingSavedRaw != null && !existingSavedRaw.trim().isEmpty()) {
                List<String> existingModern = resolveOrder(existingSavedRaw, true, false);
                int prevIdx = existingModern.indexOf(KEY_PLAY_PAUSE);
                if (prevIdx > 0) {
                    for (int p = prevIdx - 1; p >= 0; p--) {
                        int mIdx = merged.indexOf(existingModern.get(p));
                        if (mIdx >= 0) {
                            insertAt = mIdx + 1;
                            break;
                        }
                    }
                }
            }
            merged.add(insertAt, KEY_PLAY_PAUSE);
        }
        return joinKeys(merged);
    }

    static boolean isDefaultOrder(String savedRaw, boolean modernTv) {
        if (savedRaw == null || savedRaw.trim().isEmpty()) return true;
        return resolveOrder(savedRaw, modernTv, false).equals(defaultOrder(modernTv));
    }

    static boolean moveItem(List<String> order, int fromIndex, int delta) {
        return KinoPlayerToolbarLabelAndLayoutSupport.moveItem(order, fromIndex, delta);
    }

    static String settingsLabel(String key) {
        return KinoPlayerToolbarLabelAndLayoutSupport.settingsLabel(key);
    }

    static String shortChipLabel(String key) {
        return KinoPlayerToolbarLabelAndLayoutSupport.shortChipLabel(key);
    }

    static String settingsSummary(String savedRaw, boolean modernTv) {
        return KinoPlayerToolbarLabelAndLayoutSupport.settingsSummary(savedRaw, modernTv);
    }

    static String tooltipLabel(
            String key,
            boolean live,
            boolean playing,
            float speed,
            int introSec,
            int outroSec,
            int engineMode) {
        return KinoPlayerToolbarLabelAndLayoutSupport.tooltipLabel(
                key, live, playing, speed, introSec, outroSec, engineMode);
    }

    static String classicPillLabel(String key, boolean live, float speed, boolean playing) {
        return classicPillLabel(key, live, speed, playing, 0);
    }

    static String classicPillLabel(
            String key, boolean live, float speed, boolean playing, int engineMode) {
        return KinoPlayerToolbarLabelAndLayoutSupport.classicPillLabel(
                key, live, speed, playing, engineMode);
    }

    static TooltipPlacement computeTooltipPlacement(
            int containerWidth,
            int containerHeight,
            int anchorCenterX,
            int anchorTopY,
            int bubbleWidth,
            int bubbleHeight,
            int edgeMarginPx,
            int gapPx,
            float minArrowInsetPx) {
        return KinoPlayerToolbarLabelAndLayoutSupport.computeTooltipPlacement(
                containerWidth,
                containerHeight,
                anchorCenterX,
                anchorTopY,
                bubbleWidth,
                bubbleHeight,
                edgeMarginPx,
                gapPx,
                minArrowInsetPx);
    }

    private static String joinKeys(List<String> keys) {
        return KinoPlayerToolbarLabelAndLayoutSupport.joinKeys(keys);
    }
}
