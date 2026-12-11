package com.pilipala.marcomovie;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Pure-JVM title, episode, and alternative-source matching logic for Watch History resume and
 * automatic cross-source failover.
 */
final class HistoryResumeMatcher {
    private static final Pattern SEASON_EP_PATTERN =
            Pattern.compile(
                    "(?i)(?:s|season\\s*)0*(\\d{1,2})\\s*[._\\-\\s]*e(?:p)?\\.?\\s*0*(\\d{1,4})");
    private static final Pattern EXPLICIT_EP_PATTERN =
            Pattern.compile(
                    "(?i)(?:第\\s*0*(\\d{1,4})\\s*[集话話回期]|(?:^|[^a-z0-9])ep?\\.?\\s*0*(\\d{1,4})(?:$|[^a-z0-9]))");
    private static final Pattern CN_EP_PATTERN =
            Pattern.compile("第\\s*([一二三四五六七八九十百零两兩]{1,5})\\s*[集话話回期]");
    private static final Pattern SEASON_ONLY_PATTERN =
            Pattern.compile(
                    "(?i)(?:第\\s*0*(\\d{1,2})\\s*季|第\\s*([一二三四五六七八九十]{1,3})\\s*季|season\\s*0*(\\d{1,2})|(?:^|[^a-z0-9])s0*(\\d{1,2})(?:$|[^a-z0-9]))");
    private static final Pattern NOISE_NUMBERS_PATTERN =
            Pattern.compile(
                    "(?i)(?:\\b(?:2160|1080|720|480|360)p\\b|\\b(?:4k|8k|2k|10bit|8bit|hdr10|dv|h264|h265|x264|x265|hevc|avc|aac|ac3|eac3|dts|ddp5\\.?1|5\\.1|7\\.1)\\b|\\b(?:19|20)\\d{2}\\b)");
    private static final Pattern LOOSE_NUMBER_PATTERN =
            Pattern.compile("(?:^|[^0-9])0*(\\d{1,4})(?:$|[^0-9])");
    private static final Pattern TITLE_CLEAN_PATTERN =
            Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？!？【】\\[\\]()（）《》<>「」『』]+");

    static final class EpisodeMatch {
        final Cms.Line line;
        final Cms.Episode episode;
        final int score;

        EpisodeMatch(Cms.Line line, Cms.Episode episode, int score) {
            this.line = line;
            this.episode = episode;
            this.score = score;
        }
    }

    private HistoryResumeMatcher() {}

    static int extractSeasonNumber(String text) {
        return TvSeriesScraper.extractSeasonNumber(text);
    }

    static int extractEpisodeNumber(String name) {
        return TvSeriesScraper.extractEpisodeNumber(name);
    }

    static boolean looksLikeMovieEpisode(String name) {
        return com.poixtig.kino.core.KinoResumeMatcher.looksLikeMovieEpisode(
                name, extractEpisodeNumber(name));
    }

    static EpisodeMatch matchEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return matchEpisode(video, bookmark, false);
    }

    static EpisodeMatch matchAlternativeEpisode(Cms.Video video, WatchHistory.Entry bookmark) {
        return matchEpisode(video, bookmark, true);
    }

    private static EpisodeMatch matchEpisode(
            Cms.Video video, WatchHistory.Entry bookmark, boolean alternative) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return null;
        String bmLine = bookmark == null || bookmark.line == null ? "" : bookmark.line.trim();
        String bmEp = bookmark == null || bookmark.episode == null ? "" : bookmark.episode.trim();
        int bmIndex = bookmark == null ? 0 : Math.max(0, bookmark.index);
        int bmEpNum = extractEpisodeNumber(bmEp);
        int bmSeason = extractSeasonNumber(bmEp);
        if (alternative && bmSeason == 0 && bookmark != null) {
            bmSeason = extractSeasonNumber(bookmark.title);
        }
        boolean bmMovieLike = looksLikeMovieEpisode(bmEp) && bmIndex == 0 && (!alternative || bmEpNum == 0);

        EpisodeMatch best = null;
        for (Cms.Line line : video.lines) {
            if (line == null || line.episodes == null || line.episodes.isEmpty()) continue;
            boolean sameLine = !bmLine.isEmpty() && bmLine.equalsIgnoreCase(line.name);
            int lineCount = line.episodes.size();
            int lineBonus = sameLine ? 25 : 0;
            if (!sameLine && lineCount > 1) {
                lineBonus += 4;
            }
            if (!sameLine && looksLikeNetdiskLineName(line.name)) {
                lineBonus -= 8;
            }

            for (int i = 0; i < lineCount; i++) {
                Cms.Episode ep = line.episodes.get(i);
                if (ep == null) continue;
                String candName = ep.name == null ? "" : ep.name.trim();
                int candNum = extractEpisodeNumber(candName);
                int candSeason = extractSeasonNumber(candName);
                if (alternative && (!Cms.hasEpisodeTarget(ep.url)
                        || (bmSeason > 0 && candSeason > 0 && bmSeason != candSeason)
                        || (bmEpNum > 0 && candNum != bmEpNum))) continue;
                int score = -1;

                // 1. Exact episode name match
                if (!bmEp.isEmpty() && bmEp.equalsIgnoreCase(candName)) {
                    score = 120 + lineBonus;
                } else {
                    // 2. Normalized episode number match (e.g. 第05集 <-> EP05 <-> S01E05 <-> 05)
                    if (bmEpNum > 0 && candNum == bmEpNum) {
                        score = 96 + lineBonus;
                        if (bmSeason > 0 && candSeason > 0) {
                            score += (bmSeason == candSeason) ? 10 : -45;
                        }
                    } else if (lineCount == 1
                            && (bmMovieLike || (bmEp.isEmpty() && (!alternative || bmIndex == 0)))) {
                        // 3. Single-stream movie match across sources
                        score = 82 + lineBonus;
                    } else if (!alternative && bmIndex >= 0 && bmIndex == i
                            && (lineCount > 1 || bmIndex == 0)) {
                        // 4. Positional index fallback
                        score = (sameLine ? 72 : 50) + lineBonus;
                    }
                }

                if (score >= 40 && (best == null || score > best.score)) {
                    best = new EpisodeMatch(line, ep, score);
                }
            }
        }

        if (best != null) return best;

        // Final safe fallback for single-item movie entries when source renamed everything.
        if (!alternative && bmIndex == 0) {
            for (Cms.Line line : video.lines) {
                if (line != null && line.episodes != null && line.episodes.size() == 1) {
                    return new EpisodeMatch(line, line.episodes.get(0), 42);
                }
            }
        }
        return null;
    }

    static int scoreTitleMatch(WatchHistory.Entry entry, Cms.Video candidate) {
        if (entry == null || candidate == null) return 0;
        String rawTarget = entry.title == null ? "" : entry.title.trim();
        String rawCand = candidate.title == null ? "" : candidate.title.trim();
        if (rawTarget.isEmpty() || rawCand.isEmpty()) return 0;
        Cms.Video ref = new Cms.Video();
        ref.title = rawTarget;
        int base = TvCuratedHome.scoreSourceMatch(ref, candidate);
        return com.poixtig.kino.core.KinoResumeMatcher.adjustTitleScore(
                base,
                rawTarget,
                rawCand,
                extractSeasonNumber(rawTarget),
                extractSeasonNumber(rawCand));
    }

    static String normalizeTitle(String raw) {
        return com.poixtig.kino.core.KinoResumeMatcher.normalizeTitle(raw);
    }

    static String cleanSearchTitle(String raw) {
        return com.poixtig.kino.core.KinoResumeMatcher.cleanSearchTitle(raw);
    }

    private static boolean looksLikeNetdiskLineName(String lineName) {
        return com.poixtig.kino.core.KinoResumeMatcher.looksLikeNetdiskLineName(lineName);
    }

    private static int parsePositiveInt(String text) {
        if (text == null || text.isEmpty()) return -1;
        try {
            int val = Integer.parseInt(text.trim());
            return val > 0 ? val : -1;
        } catch (Exception ignored) {
            return -1;
        }
    }

    private static int parseChineseNumeral(String cn) {
        if (cn == null || cn.isEmpty()) return -1;
        int total = 0;
        int current = 0;
        for (int i = 0; i < cn.length(); i++) {
            char c = cn.charAt(i);
            int d = chineseDigit(c);
            if (d >= 0) {
                current = d;
            } else if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else {
                return -1;
            }
        }
        int result = total + current;
        return result > 0 ? result : -1;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '零':
                return 0;
            case '一':
                return 1;
            case '二':
            case '两':
            case '兩':
                return 2;
            case '三':
                return 3;
            case '四':
                return 4;
            case '五':
                return 5;
            case '六':
                return 6;
            case '七':
                return 7;
            case '八':
                return 8;
            case '九':
                return 9;
            default:
                return -1;
        }
    }
}
