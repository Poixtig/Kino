package com.pilipala.marcomovie;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Series/movie scrape query parser, bilingual title splitter, Traditional-to-Simplified CJK
 * normalizer, numeral converter, and metadata candidate scorer extracted from
 * {@link TvSeriesScraper}.
 */
final class TvSeriesQueryParser {

    private TvSeriesQueryParser() {}

    static int parsePositiveInt(String digits) {
        if (digits == null || digits.isEmpty()) return -1;
        try {
            int val = Integer.parseInt(digits.trim());
            return val > 0 ? val : -1;
        } catch (NumberFormatException ignored) {
            return -1;
        }
    }

    static int parseChineseNumeral(String cn) {
        if (cn == null || cn.trim().isEmpty()) return -1;
        String s = cn.trim();
        int total = 0;
        int current = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            int digit = chineseDigit(c);
            if (digit >= 0) {
                current = digit;
            } else if (c == '十') {
                total += (current == 0 ? 1 : current) * 10;
                current = 0;
            } else if (c == '百') {
                total += (current == 0 ? 1 : current) * 100;
                current = 0;
            } else if (c == '千') {
                total += (current == 0 ? 1 : current) * 1000;
                current = 0;
            } else {
                return -1;
            }
        }
        total += current;
        return total > 0 ? total : -1;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '零':
            case '〇':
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

    /** Utility used by interactive search to deduplicate candidate queries. */
    /**
     * Unified candidate scorer shared by local media scraping, manual Douban/Bangumi search
     * ranking, and score lookups to minimize wrong-season / partial-title mismatches.
     */
    static int scoreMetadataCandidate(
            String rawTitle,
            String targetYear,
            boolean targetIsSeries,
            int targetEpisodeCount,
            String candTitle,
            String candYear,
            String candKind,
            int candEpisodeCount,
            String candPosterUrl,
            double candRating) {
        if (candTitle == null || candTitle.trim().isEmpty()) return -1000;
        String cleanTarget = TvSeriesScraper.normalizeCoreKey(rawTitle);
        String cleanCand = TvSeriesScraper.normalizeCoreKey(candTitle);
        if (cleanTarget.isEmpty() || cleanCand.isEmpty()) return -1000;
        int score = 0;
        if (cleanTarget.equals(cleanCand)) {
            score += 100;
        } else if (cleanCand.contains(cleanTarget) || cleanTarget.contains(cleanCand)) {
            int minLen = Math.min(cleanCand.length(), cleanTarget.length());
            int maxLen = Math.max(cleanCand.length(), cleanTarget.length());
            if (minLen * 2 >= maxLen) {
                score += 55 - Math.min(25, (maxLen - minLen) * 4);
            } else {
                score -= 20;
            }
        } else {
            score -= 60;
        }
        int tSeason = TvSeriesScraper.extractSeasonNumber(rawTitle);
        int cSeason = TvSeriesScraper.extractSeasonNumber(candTitle);
        if (tSeason > 0 && cSeason > 0) {
            score += (tSeason == cSeason) ? 30 : -45;
        } else if (tSeason > 1 && cSeason <= 0) {
            score -= 20;
        }
        String ty = targetYear == null ? "" : targetYear.trim();
        String cy = candYear == null ? "" : candYear.trim();
        if (!ty.isEmpty() && !cy.isEmpty()) {
            if (ty.equals(cy)) {
                score += 25;
            } else {
                try {
                    int diff = Math.abs(Integer.parseInt(ty) - Integer.parseInt(cy));
                    score -= (diff <= 1) ? 8 : 25;
                } catch (NumberFormatException ignored) {
                    score -= 15;
                }
            }
        }
        if (candKind != null && !candKind.isEmpty()) {
            if (targetIsSeries && "tv".equals(candKind)) score += 15;
            else if (!targetIsSeries && "movie".equals(candKind)) score += 15;
            else if (targetIsSeries && "movie".equals(candKind)) score -= 18;
        }
        if (targetIsSeries && targetEpisodeCount > 1 && candEpisodeCount > 0) {
            if (candEpisodeCount == targetEpisodeCount) score += 15;
            else if (Math.abs(candEpisodeCount - targetEpisodeCount) <= 2) score += 8;
            else if (candEpisodeCount < Math.max(1, targetEpisodeCount / 3)) score -= 12;
        }
        if (candPosterUrl != null && !candPosterUrl.trim().isEmpty()) score += 5;
        if (candRating > 1.0) score += 3;
        return score;
    }

    private static final Pattern SCRAPE_SEASON_STRIP_PATTERN =
            Pattern.compile(
                    "(?i)(?:[\\[【(（]\\s*)?(?:第\\s*0*(\\d{1,2})\\s*[季部期]|第\\s*([一二三四五六七八九十两兩]{1,3})\\s*[季部期]|season\\s*[._\\-]?\\s*0*(\\d{1,2})|(\\d{1,2})(?:st|nd|rd|th)\\s*season|part\\s*[._\\-]?\\s*0*(\\d{1,2})|(?:^|[\\s._\\-\\[【(（])s0*(\\d{1,2})(?:\\s*e\\d{1,4}(?:\\s*[-~～]\\s*e?\\d{1,4})?)?(?=$|[\\s._\\-\\]】)）]))(?:\\s*[\\]】)）])?");
    private static final Pattern SCRAPE_ROMAN_SEASON_PATTERN =
            Pattern.compile("(?:^|[\\s._\\-·:：])(Ⅱ|Ⅲ|Ⅳ|Ⅴ|Ⅵ|Ⅶ|Ⅷ|II|III|IV)(?=$|[\\s._\\-\\[【(（])");
    private static final Pattern SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN =
            Pattern.compile("([\\u4e00-\\u9fff]{2,})\\s*([2-9])(?=$|[\\s._\\-\\[【(（])");
    private static final Pattern SCRAPE_MULTI_SEASON_RANGE_PATTERN =
            Pattern.compile(
                    "(?i)(?:s0*\\d{1,2}\\s*[-~～]\\s*s?0*\\d{1,2}|全\\s*\\d{1,2}\\s*季|第\\s*\\d{1,2}\\s*[-~～]\\s*\\d{1,2}\\s*季)");
    private static final Pattern SCRAPE_SIZE_TAIL_PATTERN =
            Pattern.compile(
                    "(?i)(?:[\\[【(（]\\s*\\d+(?:\\.\\d+)?\\s*(?:tb|tib|gb|gib|mb|mib|t|g|m)\\s*[\\]】)）]|(?:^|[\\s._\\-])\\d+(?:\\.\\d+)?\\s*(?:tb|tib|gb|gib|mb|mib|g)(?=$|[\\s._\\-]))");
    private static final Pattern SCRAPE_EP_RANGE_TAIL_PATTERN =
            Pattern.compile(
                    "(?i)(?:第\\s*0*\\d{1,4}\\s*[-~～]\\s*0*\\d{1,4}\\s*[集话期]|ep?\\.?\\s*0*\\d{1,4}\\s*[-~～]\\s*e?p?\\.?\\s*0*\\d{1,4}|全\\s*\\d{1,4}\\s*[集话期])");

    static String toChineseNumeral(int n) {
        if (n <= 0) return "";
        String[] digits = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九"};
        if (n < 10) return digits[n];
        if (n == 10) return "十";
        if (n < 20) return "十" + digits[n - 10];
        if (n < 100) {
            int tens = n / 10;
            int ones = n % 10;
            return digits[tens] + "十" + (ones == 0 ? "" : digits[ones]);
        }
        return String.valueOf(n);
    }

    /**
     * Parses a raw title (including large netdisk/ISO/BDMV release names with trailing seasons and
     * file sizes) into a clean base title (safe for TMDB search), detected season number (1..99 or
     * 0 if absent/multi-season pack), and optional 4-digit year.
     */
    private static final Pattern EMBEDDED_TMDB_ID_PATTERN =
            Pattern.compile("(?i)(?:[\\[【({]\\s*)?tmdb(?:id)?\\s*[:=_-]\\s*(\\d{2,9})(?:\\s*[\\]】)}])?");
    private static final Pattern EMBEDDED_IMDB_ID_PATTERN =
            Pattern.compile("(?i)(?:[\\[【({]\\s*(?:imdb(?:id)?\\s*[:=_-]\\s*)?)?(tt\\d{7,9})(?:\\s*[\\]】)}])?");
    private static final Pattern TECH_BOUNDARY_TRUNCATE_PATTERN =
            Pattern.compile(
                    "(?i)(?:^|[\\s._\\-\\[【(（/])(?:2160p|1080p|1080i|720p|480p|4k|uhd|bdremux|remux|bluray|blu-ray|bdrip|web-dl|webdl|webrip|hdtv|hdr10\\+?|dolby[\\s._-]*vision|truehd|atmos|dts-hd|ddp\\d?\\.?\\d?|eac3|ac3|x265|x264|h\\.?265|h\\.?264|hevc|av1|10bit|60fps|国粤双语|国英双语|国台双语|中文字幕|简繁字幕|简繁中字|内封字幕|内嵌字幕|无删减|未删减|高码率|蓝光原盘|原盘|bdmv)(?=$|[\\s._\\-\\]】)）/+])");
    private static final Pattern BILINGUAL_NOISE_LATIN_PATTERN =
            Pattern.compile("(?i)^(?:tv|bd|hd|uhd|4k|iso|hq|dv|hdr|sdr|mp4|mkv|ts|ova|oad|sp|ep?\\d+|s\\d+(?:e\\d+)?|part\\s*\\d*|season\\s*\\d*|ii|iii|iv|v|vi|vii|viii|end|fin|the|and|of)$");
    private static final Pattern BILINGUAL_CJK_FIRST_PATTERN =
            Pattern.compile("^([\\u4e00-\\u9fff][\\u4e00-\\u9fff0-9\\s·•:：\\-—]{0,32}[\\u4e00-\\u9fff0-9])[\\s/｜|·\\-—:：]+([A-Za-z][A-Za-z0-9'’:,&\\s\\-]{2,60})$");
    private static final Pattern BILINGUAL_EN_FIRST_PATTERN =
            Pattern.compile("^([A-Za-z][A-Za-z0-9'’:,&\\s\\-]{2,60})[\\s/｜|·\\-—:：]+([\\u4e00-\\u9fff][\\u4e00-\\u9fff0-9\\s·•:：\\-—]{0,32}[\\u4e00-\\u9fff0-9])$");
    private static final Pattern RX_TRAILING_EN_SEP =
            Pattern.compile("[\\s\\-:：/]+$");
    private static final String TRAD_CJK_CHARS =
            "國體戰記傳劍龍夢戀愛歲華風雲氣機開關門時間無雙絕殺滅號點電影視劇萬與為東車長馬鳥魚齊紅藍綠黃銀鐵鋼鏡錄園場島嶺峽灣漢滿歐亞蘇蘭羅薩爾瑪麗傑學術師醫俠盜賊聖靈屍淚聲響聽說話語讀寫畫圖書報紙網線絡極樂終結復聯護衛隊際進擊咒迴鍊魂偵慶餘瑯琊飆節權遊戲紙怪魷葬蓮藥宮飯籃監獄鏈鋸諜過輝讓職轉從異命運紀殼尋動幽貓懸穀豬螢蟲贖別艦這個單養鬧寶萊塢彈飛球哪津擲熱燙馳條娃足產逃賭縱橫倩傲邪樣洩墮專掃葉導區劃亮潛朝義滸樓寓兒驚殘燼陳蒼訣墨藏凡陸穹噬遮牧詭兇隱默端";
    private static final String SIMP_CJK_CHARS =
            "国体战记传剑龙梦恋爱岁华风云气机开关门时间无双绝杀灭号点电影视剧万与为东车长马鸟鱼齐红蓝绿黄银铁钢镜录园场岛岭峡湾汉满欧亚苏兰罗萨尔玛丽杰学术师医侠盗贼圣灵尸泪声响听说话语读写画图书报纸网线络极乐终结复联护卫队际进击咒回链魂侦庆余琅琊飙节权游戏纸怪鱿葬莲药宫饭篮监狱链锯谍过辉让职转从异命运纪壳寻动幽猫悬谷猪萤虫赎别舰这个单养闹宝莱坞弹飞球哪津掷热烫驰条娃足产逃赌纵横倩傲邪样泄堕专扫叶导区划亮潜朝义浒楼寓儿惊残烬陈苍诀墨藏凡陆穹噬遮牧诡凶隐默端";

    static String toSimplifiedCjk(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = null;
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            int idx = c >= 0x4E00 && c <= 0x9FFF ? TRAD_CJK_CHARS.indexOf(c) : -1;
            if (idx >= 0 && idx < SIMP_CJK_CHARS.length()) {
                if (sb == null) {
                    sb = new StringBuilder(len);
                    sb.append(raw, 0, i);
                }
                sb.append(SIMP_CJK_CHARS.charAt(idx));
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : raw;
    }

    static String extractEmbeddedTmdbId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        Matcher m = EMBEDDED_TMDB_ID_PATTERN.matcher(raw);
        return m.find() ? m.group(1).trim() : "";
    }

    static String extractEmbeddedImdbId(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        Matcher m = EMBEDDED_IMDB_ID_PATTERN.matcher(raw);
        return m.find() ? m.group(1).toLowerCase(Locale.ROOT).trim() : "";
    }

    static String truncateAtTechnicalBoundary(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        Matcher m = TECH_BOUNDARY_TRUNCATE_PATTERN.matcher(raw);
        if (m.find()) {
            int cut = m.start();
            if (cut >= 2) {
                int end = cut;
                while (end > 0) {
                    char ch = raw.charAt(end - 1);
                    if (Character.isWhitespace(ch)
                            || "._-·•:：/[【(（".indexOf(ch) >= 0) {
                        end--;
                    } else {
                        break;
                    }
                }
                String left = raw.substring(0, end).trim();
                if (left.length() >= 2) {
                    return left;
                }
            }
        }
        return raw;
    }

    static String[] splitBilingualTitle(String raw) {
        if (raw == null || raw.trim().isEmpty()) return new String[] {"", ""};
        StringBuilder norm = new StringBuilder(raw.length());
        boolean prevSp = true;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '.' || ch == '_' || Character.isWhitespace(ch)) {
                if (!prevSp) {
                    norm.append(' ');
                    prevSp = true;
                }
            } else {
                norm.append(ch);
                prevSp = false;
            }
        }
        int nLen = norm.length();
        if (nLen > 0 && norm.charAt(nLen - 1) == ' ') norm.setLength(nLen - 1);
        String s = norm.toString();
        boolean hasCjk = false;
        boolean hasLatin = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) hasCjk = true;
            else if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')) hasLatin = true;
        }
        if (!hasCjk || !hasLatin) return new String[] {s, ""};
        Matcher cjkFirst = BILINGUAL_CJK_FIRST_PATTERN.matcher(s);
        if (cjkFirst.find()) {
            String cn = cjkFirst.group(1).trim();
            String enRaw = cjkFirst.group(2);
            int enEnd = enRaw.length();
            while (enEnd > 0) {
                char ch = enRaw.charAt(enEnd - 1);
                if (Character.isWhitespace(ch) || "-:：/".indexOf(ch) >= 0) enEnd--;
                else break;
            }
            String en = enRaw.substring(0, enEnd).trim();
            if (cn.length() >= 2
                    && en.length() >= 3
                    && !BILINGUAL_NOISE_LATIN_PATTERN.matcher(en).matches()) {
                return new String[] {cn, en};
            }
        }
        Matcher enFirst = BILINGUAL_EN_FIRST_PATTERN.matcher(s);
        if (enFirst.find()) {
            String en = RX_TRAILING_EN_SEP.matcher(enFirst.group(1)).replaceAll("").trim();
            String cn = enFirst.group(2).trim();
            if (cn.length() >= 2
                    && en.length() >= 3
                    && !BILINGUAL_NOISE_LATIN_PATTERN.matcher(en).matches()) {
                return new String[] {cn, en};
            }
        }
        return new String[] {s, ""};
    }

    static TvSeriesScraper.ParsedScrapeQuery parseScrapeQuery(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new TvSeriesScraper.ParsedScrapeQuery("", 0, "");
        }
        String embeddedTmdbId = extractEmbeddedTmdbId(raw);
        String embeddedImdbId = extractEmbeddedImdbId(raw);
        String strippedIds = EMBEDDED_TMDB_ID_PATTERN.matcher(raw).replaceAll(" ");
        strippedIds = EMBEDDED_IMDB_ID_PATTERN.matcher(strippedIds).replaceAll(" ");
        String s =
                TvSeriesScraper.RX_CONTROL_CHARS
                        .matcher(TvSeriesScraper.normalizeSequelNumerals(TvSeriesScraper.stripTrailingNetdiskSuffix(strippedIds, "")))
                        .replaceAll(" ")
                        .trim();
        String year = "";
        Matcher ym = TvSeriesScraper.YEAR_PATTERN.matcher(s);
        while (ym.find()) {
            year = ym.group();
        }
        boolean multiSeasonPack = SCRAPE_MULTI_SEASON_RANGE_PATTERN.matcher(s).find();
        int season = 0;
        if (!multiSeasonPack) {
            int ext = TvSeriesScraper.extractSeasonNumber(s);
            if (ext > 0) {
                season = ext;
            } else {
                Matcher sm = SCRAPE_SEASON_STRIP_PATTERN.matcher(s);
                if (sm.find()) {
                    if (sm.group(1) != null) season = parsePositiveInt(sm.group(1));
                    else if (sm.group(2) != null) season = parseChineseNumeral(sm.group(2));
                    else if (sm.group(3) != null) season = parsePositiveInt(sm.group(3));
                    else if (sm.group(4) != null) season = parsePositiveInt(sm.group(4));
                    else if (sm.group(5) != null) season = parsePositiveInt(sm.group(5));
                    else if (sm.group(6) != null) season = parsePositiveInt(sm.group(6));
                }
            }
            if (season <= 0) {
                Matcher rm = SCRAPE_ROMAN_SEASON_PATTERN.matcher(s);
                if (rm.find()) {
                    String r = rm.group(1);
                    if ("Ⅱ".equals(r) || "II".equals(r)) season = 2;
                    else if ("Ⅲ".equals(r) || "III".equals(r)) season = 3;
                    else if ("Ⅳ".equals(r) || "IV".equals(r)) season = 4;
                    else if ("Ⅴ".equals(r) || "V".equals(r)) season = 5;
                    else if ("Ⅵ".equals(r) || "VI".equals(r)) season = 6;
                    else if ("Ⅶ".equals(r) || "VII".equals(r)) season = 7;
                    else if ("Ⅷ".equals(r) || "VIII".equals(r)) season = 8;
                }
            }
            if (season <= 0) {
                String cleanNoTech = TvSeriesScraper.TECH_NOISE_PATTERN.matcher(s).replaceAll(" ").trim();
                Matcher dm = SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN.matcher(cleanNoTech);
                if (dm.find()) {
                    season = parsePositiveInt(dm.group(2));
                }
            }
        }
        String base = truncateAtTechnicalBoundary(s);
        base = SCRAPE_MULTI_SEASON_RANGE_PATTERN.matcher(base).replaceAll(" ");
        base = SCRAPE_EP_RANGE_TAIL_PATTERN.matcher(base).replaceAll(" ");
        base = SCRAPE_SIZE_TAIL_PATTERN.matcher(base).replaceAll(" ");
        base = SCRAPE_SEASON_STRIP_PATTERN.matcher(base).replaceAll(" ");
        base = SCRAPE_ROMAN_SEASON_PATTERN.matcher(base).replaceAll(" ");
        base = TvSeriesScraper.cleanWorkTitle(base);
        if (season >= 2 && season <= 9) {
            Matcher trailStrip = SCRAPE_TRAILING_SEQUEL_DIGIT_PATTERN.matcher(base);
            if (trailStrip.find() && parsePositiveInt(trailStrip.group(2)) == season) {
                String stripped = TvSeriesScraper.RX_TRAILING_SEQUEL_SEP.matcher(trailStrip.group(1)).replaceAll("").trim();
                if (stripped.length() >= 2) {
                    base = stripped;
                }
            }
        }
        base = TvSeriesScraper.stripCloudDriveWords(base);
        base = KinoScraperTextNormalizer.stripEdgeBaseSeparators(base);
        String[] split = splitBilingualTitle(base);
        base = split[0];
        String altTitle = split[1];
        if (base.isEmpty()) {
            base = TvSeriesScraper.cleanWorkTitle(strippedIds);
        }
        return new TvSeriesScraper.ParsedScrapeQuery(
                base, Math.max(0, season), year, altTitle, embeddedTmdbId, embeddedImdbId);
    }

    /**
     * Infers the true season number for a {@link Cms.Video} from three signals in priority order:
     * (1) video title, (2) active/primary line name, and (3) majority vote across episode filenames
     * (requiring >=60% agreement and >=2 episodes when not a multi-season pack).
     */
    static int inferVideoSeasonNumber(Cms.Video video) {
        if (video == null) return 0;
        TvSeriesScraper.ParsedScrapeQuery fromTitle = parseScrapeQuery(video.title);
        if (fromTitle.seasonNumber > 0) return fromTitle.seasonNumber;
        if (video.lines == null || video.lines.isEmpty()) return 0;
        for (Cms.Line line : video.lines) {
            if (line == null) continue;
            TvSeriesScraper.ParsedScrapeQuery fromLine = parseScrapeQuery(line.name);
            if (fromLine.seasonNumber > 0) return fromLine.seasonNumber;
            if (line.episodes == null || line.episodes.isEmpty()) continue;
            Map<Integer, Integer> counts = new HashMap<>();
            int scanned = Math.min(line.episodes.size(), 16);
            int totalWithSeason = 0;
            for (int i = 0; i < scanned; i++) {
                Cms.Episode ep = line.episodes.get(i);
                if (ep == null || ep.name == null) continue;
                int sNum = TvSeriesScraper.extractSeasonNumber(ep.name);
                if (sNum > 0) {
                    counts.put(sNum, (counts.containsKey(sNum) ? counts.get(sNum) : 0) + 1);
                    totalWithSeason++;
                }
            }
            if (counts.size() == 1 && totalWithSeason >= 1) {
                return counts.keySet().iterator().next();
            }
            if (totalWithSeason >= 2) {
                int bestS = 0;
                int bestCnt = 0;
                for (Map.Entry<Integer, Integer> entry : counts.entrySet()) {
                    if (entry.getValue() > bestCnt) {
                        bestCnt = entry.getValue();
                        bestS = entry.getKey();
                    }
                }
                if (bestS > 0 && bestCnt * 10 >= totalWithSeason * 6) {
                    return bestS;
                }
            }
        }
        return 0;
    }

    /**
     * Checks whether a candidate title (e.g. Douban "庆余年 第二季") refers to the exact same work
     * and season as {@code (targetBaseTitle, targetSeason)}, normalizing Arabic/Chinese/Sxx/Season
     * notations while preventing cross-season mismatches (e.g. S02 vs S01).
     */
    static boolean isSameWorkSeasonMatch(
            String targetBaseTitle, int targetSeason, String candTitle) {
        if (targetBaseTitle == null || targetBaseTitle.trim().isEmpty()) return false;
        if (candTitle == null || candTitle.trim().isEmpty()) return false;
        TvSeriesScraper.ParsedScrapeQuery cand = parseScrapeQuery(candTitle);
        String wantCore = TvSeriesScraper.normalizeCoreKey(targetBaseTitle);
        String candCore = TvSeriesScraper.normalizeCoreKey(cand.baseTitle);
        if (wantCore.isEmpty() || candCore.isEmpty() || !wantCore.equals(candCore)) {
            return false;
        }
        if (targetSeason >= 2) {
            return cand.seasonNumber == targetSeason;
        }
        if (targetSeason == 1) {
            return cand.seasonNumber == 0 || cand.seasonNumber == 1;
        }
        return true;
    }
}
