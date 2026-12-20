// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shared precompiled regex registry and low-allocation text normalization helpers for
 * {@link TvSeriesScraper}, {@link ImmersiveMetadataScraper}, {@link TvClearLogoResolver},
 * {@link TvTmdbArtworkClient}, {@link DandanplayProvider}, and {@link LiveEpgService}.
 */
final class KinoScraperTextNormalizer {

    private KinoScraperTextNormalizer() {}

    // Shared whitespace / punctuation / cleanup patterns
    private static final Pattern CNTRL_PAT = Pattern.compile("[\\p{Cntrl}]+");
    private static final Pattern ASCII_CNTRL_PAT = Pattern.compile("[\\u0000-\\u001f]");
    private static final Pattern MULTI_WS_PAT = Pattern.compile("\\s+");
    private static final Pattern MULTI_SPACE_2_PAT = Pattern.compile("\\s{2,}");
    private static final Pattern DOTS_UNDERSCORES_PAT = Pattern.compile("[._]+");
    private static final Pattern UNDERSCORES_PAT = Pattern.compile("[_]+");
    private static final Pattern EMPTY_BRACKETS_PADDED_PAT =
            Pattern.compile("\\s*[\\[【(（]\\s*[\\]】)）]\\s*");
    private static final Pattern EMPTY_BRACKETS_PAT =
            Pattern.compile("[\\[【(（]\\s*[\\]】)）]");
    private static final Pattern MULTI_DOT_SEP_PAT = Pattern.compile("(?:\\s*[.·•]+\\s*){2,}");
    private static final Pattern ANY_DOT_SEP_PAT = Pattern.compile("(?:\\s*[.·•]+\\s*)+");
    private static final Pattern PADDED_DOT_PAT = Pattern.compile("\\s*\\.\\s*");
    private static final Pattern PADDED_AMP_PAT = Pattern.compile("\\s*&\\s*");
    private static final Pattern TRAILING_HYPHEN_PAT = Pattern.compile("\\s*-\\s*(?=-|$)");
    private static final Pattern EDGE_PUNCT_EP_PAT =
            Pattern.compile("^\\s*[-·._]+\\s*|\\s*[-·._]+\\s*$");
    private static final Pattern EDGE_PUNCT_SKEL_PAT =
            Pattern.compile("^\\s*[-·._&]+\\s*|\\s*[-·._&]+\\s*$");
    private static final Pattern EDGE_PUNCT_LINE_PAT =
            Pattern.compile("^\\s*[-·|]+\\s*|\\s*[-·|]+\\s*$");
    private static final Pattern EDGE_PUNCT_BASE_PAT =
            Pattern.compile("^[\\s._\\-·•:：/]+|[\\s._\\-·•:：/]+$");
    private static final Pattern LEADING_SEP_PAT = Pattern.compile("^[\\s._\\-·:：]+");
    private static final Pattern TRAILING_CUT_SEP_PAT =
            Pattern.compile("[\\s._\\-·•:：/\\[【(（]+$");
    private static final Pattern TRAILING_BILINGUAL_DELIM_PAT =
            Pattern.compile("[\\s\\-:：/]+$");
    private static final Pattern TRAILING_LENTICULAR_PAT = Pattern.compile("【[^】]{4,}】$");
    private static final Pattern TRAILING_SHARE_BRACKET_PAT =
            Pattern.compile("\\s*\\[[^\\]]*(?:网盘|分享|盘|目录|合集)[^\\]]*]\\s*$");
    private static final Pattern NON_WORD_PUNCT_PAT = Pattern.compile("[0-9\\s\\p{Punct}_\\-]+");
    private static final Pattern CLOUD_DRIVE_WORDS_PAT =
            Pattern.compile(
                    "(?i)(?:阿里云?盘|夸克网盘|夸克资源|夸克|百度云?网?盘|迅雷云?盘|115网盘|UC网盘|原盘|高码率?|杜比视界|臻彩|蓝光|全集|合集|内封字幕|外挂字幕|中英字幕|特效字幕|国粤双语)");
    private static final Pattern HTML_TAG_PAT = Pattern.compile("<[^>]*>");
    private static final Pattern FOUR_DIGIT_YEAR_PAT = Pattern.compile("((?:19|20)\\d{2})");
    private static final Pattern COMPACT_PUNCT_PAT =
            Pattern.compile("[\\s\\p{Punct}·•—–：:，,。！？【】（）《》「」『』]+");
    private static final Pattern DANDAN_TITLE_NOISE_PAT =
            Pattern.compile(
                    "(?i)(?:[\\[【(（][^\\]】)）]*(?:4k|8k|2k|1080p|2160p|720p|hdr|杜比|蓝光|国语|粤语|中字|更新|全\\d+集|完结|连载|hd|bd)[^\\]】)）]*[\\]】)）]|更新至?\\s*\\d+\\s*[集话期]?|全\\s*\\d+\\s*[集话期])");

    // Precompiled patterns for ImmersiveMetadataScraper
    static final Pattern DOUBAN_SCORE_TEXT_PAT =
            Pattern.compile(
                    "(?:豆瓣(?:评分)?|Douban(?:\\s*评分)?|评分)\\s*[:：为是]?\\s*([2-9]\\.[0-9]|10\\.0)\\s*分?",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern RT_PERCENT_TEXT_PAT =
            Pattern.compile(
                    "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n，。；！？]{0,8}|Tomatometer[^0-9%\\n]{0,18}|Rotten\\s*Tomatoes[^0-9%\\n]{0,24})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer)",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern WORD_YEAR_PAT = Pattern.compile("\\b((?:19|20)\\d{2})\\b");

    static final Pattern BING_ALGO_BLOCK_PAT =
            Pattern.compile("<li\\s+class=\"b_algo\"[\\s\\S]*?</li>", Pattern.CASE_INSENSITIVE);

    static final Pattern BING_RT_PAT =
            Pattern.compile(
                    "(?:烂番茄(?:新鲜度|指数|好评率|评分|口碑)?[^0-9%\\n，。；！？]{0,8}|Rotten\\s*Tomatoes[^0-9%\\n]{0,28}|Tomatometer[^0-9%\\n]{0,22})\\s*(\\d{1,3})\\s*%|(\\d{1,3})\\s*%\\s*(?:的)?(?:烂番茄|新鲜度|Tomatometer|on\\s+Rotten\\s+Tomatoes)",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern DIRECT_PCT_PAT = Pattern.compile("\\b(\\d{1,3})%");

    static final Pattern BING_DOUBAN_PAT =
            Pattern.compile(
                    "(?:豆瓣(?:评分)?|Douban[^0-9\\n]{0,16})\\s*[:：为是]?\\s*([2-9]\\.[0-9])\\s*分?",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern DOUBAN_SUBJECT_ITEM_PAT =
            Pattern.compile(
                    "<a\\s+href=\"/movie/subject/(\\d+)/\"[^>]*>([\\s\\S]*?)</a>",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern DOUBAN_SUBJECT_TITLE_PAT =
            Pattern.compile(
                    "<span\\s+class=\"subject-title\"[^>]*>([^<]+)</span>",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern HTML_IMG_SRC_PAT = Pattern.compile("src=\"(https?://[^\"]+)\"");

    static final Pattern DOUBAN_RATING_ATTR_PAT =
            Pattern.compile("data-rating=\"([0-9.]+)\"|<span[^>]*>([2-9]\\.[0-9]|10\\.0)(?:分)?</span>");

    static final Pattern META_DESC_PAT =
            Pattern.compile(
                    "<meta\\s+name=\"description\"\\s+content=\"([^\"]+)\"",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern STANDALONE_YEAR_PAT =
            Pattern.compile("(?<!\\d)(19\\d{2}|20\\d{2})(?!\\d)");

    static final Pattern CAST_SPLIT_PAT = Pattern.compile("[,，、/|;；]+");

    static final Pattern TAG_SPLIT_PAT = Pattern.compile("[/,，、;；\\s]+");

    // Precompiled patterns for TvClearLogoResolver
    static final Pattern TRADITIONAL_LOGO_PAT =
            Pattern.compile(
                    "(?:繁體|繁体|zh[-_]Hant|traditional\\s+Chinese)", Pattern.CASE_INSENSITIVE);

    // Precompiled patterns for TvTmdbArtworkClient
    static final Pattern TRAILING_ARC_PAT =
            Pattern.compile("[\\s·:：\\-—]+(?:[^\\s·:：\\-—]{2,8}篇)$");

    static final Pattern TRAILING_TITLE_DELIM_PAT = Pattern.compile("[\\s·:：\\-—]+$");

    static final Pattern GENERIC_SEASON_NAME_PAT =
            Pattern.compile(
                    "(?i)^(?:第\\s*[\\d一二三四五六七八九十]+\\s*[季部期]|season\\s*\\d+|特别篇|specials?)$");

    static final Pattern ARC_SPLIT_PAT = Pattern.compile("[/、|•]+");

    static final Pattern RESOLUTION_SUFFIX_PAT = Pattern.compile("(?i).*(?:1080|720|2160|4k)$");

    static final Pattern CN_FIRST_SEASON_PAT =
            Pattern.compile("[\\s·:：\\-—]*第\\s*[一1]\\s*[季部]");

    static final Pattern EN_FIRST_SEASON_PAT =
            Pattern.compile("(?i)[\\s·:：\\-—]*(?:\\bSeason\\s*0*1\\b|\\bS0*1\\b)");

    static final Pattern NUMERIC_TITLE_PAT = Pattern.compile("[0-9][0-9 :./-]*");

    static final Pattern ALNUM_KEY_STRIP_PAT = Pattern.compile("[\\p{M}\\p{P}\\p{S}\\s]+");

    static final Pattern ENGLISH_KEY_PAT = Pattern.compile("[a-z0-9]*[a-z][a-z0-9]*");

    // Precompiled patterns for DandanplayProvider & LiveEpgService
    static final Pattern XML_DANMU_FALLBACK_PAT =
            Pattern.compile(
                    "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</d>",
                    Pattern.CASE_INSENSITIVE);

    static final Pattern LINE_SPLIT_PAT = Pattern.compile("\\r?\\n");

    static final Pattern YMD_DATE_PAT = Pattern.compile("(\\d{4})[-/.]?(\\d{2})[-/.]?(\\d{2})");

    static final Pattern FLUSSONIC_PLAYLIST_PAT =
            Pattern.compile("/(?:index|video|playlist)\\.m3u8");

    static final Pattern URL_LIST_SPLIT_PAT = Pattern.compile("[,\\s]+");

    // Hot text-normalization helpers

    static String collapseSpaces(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return MULTI_WS_PAT.matcher(raw).replaceAll(" ").trim();
    }

    static String collapseMultiSpaces(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return MULTI_SPACE_2_PAT.matcher(raw).replaceAll(" ");
    }

    static String stripAllSpaces(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return MULTI_WS_PAT.matcher(raw).replaceAll("");
    }

    static String replaceControlWithSpace(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return CNTRL_PAT.matcher(raw).replaceAll(" ");
    }

    static String stripAsciiControl(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return ASCII_CNTRL_PAT.matcher(raw).replaceAll("");
    }

    static String replaceDotsAndUnderscores(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return DOTS_UNDERSCORES_PAT.matcher(raw).replaceAll(" ");
    }

    static String stripEmptyBracketsPadded(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return EMPTY_BRACKETS_PADDED_PAT.matcher(raw).replaceAll(" ");
    }

    static String normalizeReadableEpisodePunctuation(String raw) {
        String s = EMPTY_BRACKETS_PAT.matcher(raw).replaceAll(" ");
        s = UNDERSCORES_PAT.matcher(s).replaceAll(" ");
        s = MULTI_DOT_SEP_PAT.matcher(s).replaceAll(" · ");
        s = PADDED_DOT_PAT.matcher(s).replaceAll(" ");
        s = PADDED_AMP_PAT.matcher(s).replaceAll(" ");
        s = TRAILING_HYPHEN_PAT.matcher(s).replaceAll(" ");
        s = EDGE_PUNCT_EP_PAT.matcher(s).replaceAll("");
        return MULTI_WS_PAT.matcher(s).replaceAll(" ").trim();
    }

    static String normalizeSkeletonPunctuation(String raw) {
        String s = ANY_DOT_SEP_PAT.matcher(raw).replaceAll(" ");
        s = EDGE_PUNCT_SKEL_PAT.matcher(s).replaceAll("");
        return MULTI_WS_PAT.matcher(s).replaceAll(" ").trim();
    }

    static String stripLeadingSeparators(String raw) {
        return LEADING_SEP_PAT.matcher(raw).replaceAll("").trim();
    }

    static String stripTrailingCutSeparators(String raw) {
        return TRAILING_CUT_SEP_PAT.matcher(raw).replaceAll("").trim();
    }

    static String stripTrailingBilingualDelim(String raw) {
        return TRAILING_BILINGUAL_DELIM_PAT.matcher(raw).replaceAll("").trim();
    }

    static String stripEdgeBaseSeparators(String raw) {
        return EDGE_PUNCT_BASE_PAT.matcher(raw).replaceAll("").trim();
    }

    static String cleanShareLineDecorators(String raw) {
        String s = raw;
        String withoutLenticular = TRAILING_LENTICULAR_PAT.matcher(s).replaceAll("").trim();
        if (!withoutLenticular.isEmpty()) s = withoutLenticular;
        s = TRAILING_SHARE_BRACKET_PAT.matcher(s).replaceAll("").trim();
        s = EDGE_PUNCT_LINE_PAT.matcher(s).replaceAll("").trim();
        return MULTI_WS_PAT.matcher(s).replaceAll(" ");
    }

    static String stripCloudDriveWords(String text) {
        if (text == null || text.isEmpty()) return "";
        String stripped = CLOUD_DRIVE_WORDS_PAT.matcher(text).replaceAll(" ");
        return MULTI_WS_PAT.matcher(stripped).replaceAll(" ").trim();
    }

    static boolean hasNonNumericWordChars(String raw) {
        if (raw == null || raw.isEmpty()) return false;
        return !NON_WORD_PUNCT_PAT.matcher(raw).replaceAll("").isEmpty();
    }

    static String stripHtmlSnippet(String rawHtml) {
        if (rawHtml == null || rawHtml.isEmpty()) return "";
        String nativeStripped =
                com.poixtig.kino.media.KinoHtmlNativeBridge.tryStripHtmlSnippet(rawHtml);
        if (nativeStripped != null) return nativeStripped;
        String noTags =
                HTML_TAG_PAT
                        .matcher(rawHtml)
                        .replaceAll(" ")
                        .replace("&nbsp;", " ")
                        .replace('\u3000', ' ')
                        .replace('\u00A0', ' ')
                        .replace("&quot;", "\"")
                        .replace("&amp;", "&")
                        .replace("&#39;", "'")
                        .replace("&middot;", "·");
        return MULTI_WS_PAT.matcher(noTags).replaceAll(" ").trim();
    }

    static String extractFourDigitYear(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        Matcher m = FOUR_DIGIT_YEAR_PAT.matcher(raw);
        if (m.find()) {
            String g = m.group(1);
            return g != null ? g : "";
        }
        return "";
    }

    static String normalizeCompactKey(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return COMPACT_PUNCT_PAT.matcher(raw.toLowerCase(Locale.ROOT)).replaceAll("");
    }

    static String cleanDandanplayTitle(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String noCtrl = CNTRL_PAT.matcher(raw).replaceAll(" ");
        String stripped = DANDAN_TITLE_NOISE_PAT.matcher(noCtrl).replaceAll(" ");
        String cleaned = MULTI_WS_PAT.matcher(stripped).replaceAll(" ").trim();
        return cleaned.isEmpty() ? MULTI_WS_PAT.matcher(noCtrl).replaceAll(" ").trim() : cleaned;
    }

    static boolean containsStandaloneCjkToken(String haystack, String token) {
        if (haystack == null || haystack.isEmpty() || token == null || token.isEmpty()) {
            return false;
        }
        int tLen = token.length();
        int hLen = haystack.length();
        int from = 0;
        while (from <= hLen - tLen) {
            int idx = haystack.indexOf(token, from);
            if (idx < 0) return false;
            boolean leftOk = idx == 0 || !isCjkChar(haystack.charAt(idx - 1));
            int rightIdx = idx + tLen;
            boolean rightOk = rightIdx >= hLen || !isCjkChar(haystack.charAt(rightIdx));
            if (leftOk && rightOk) return true;
            from = idx + 1;
        }
        return false;
    }

    static boolean isAllCjk(String s) {
        if (s == null || s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!isCjkChar(s.charAt(i))) return false;
        }
        return true;
    }

    private static boolean isCjkChar(char ch) {
        return ch >= '\u4e00' && ch <= '\u9fff';
    }

    static String removeCaseInsensitiveLiteral(String text, String literal) {
        if (text == null || text.isEmpty() || literal == null || literal.isEmpty()) {
            return text != null ? text : "";
        }
        int litLen = literal.length();
        int textLen = text.length();
        if (litLen > textLen) return text;
        StringBuilder sb = null;
        int i = 0;
        while (i <= textLen - litLen) {
            if (text.regionMatches(true, i, literal, 0, litLen)) {
                if (sb == null) {
                    sb = new StringBuilder(textLen);
                    sb.append(text, 0, i);
                }
                i += litLen;
            } else {
                if (sb != null) sb.append(text.charAt(i));
                i++;
            }
        }
        if (sb == null) return text;
        if (i < textLen) sb.append(text, i, textLen);
        return sb.toString();
    }

    static char firstNonWhitespaceChar(String text) {
        if (text == null || text.isEmpty()) return '\u0000';
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c > ' ') return c;
        }
        return '\u0000';
    }

    static boolean isValidUtf8Prefix(byte[] bytes, int offset, int length, int maxScanBytes) {
        int end = Math.min(bytes.length, offset + Math.min(length, maxScanBytes));
        int i = offset;
        while (i < end) {
            int b0 = bytes[i] & 0xFF;
            if (b0 < 0x80) {
                i++;
            } else if (b0 >= 0xC2 && b0 <= 0xDF) {
                if (i + 1 >= end) break;
                int b1 = bytes[i + 1] & 0xFF;
                if ((b1 & 0xC0) != 0x80) return false;
                i += 2;
            } else if (b0 >= 0xE0 && b0 <= 0xEF) {
                if (i + 2 >= end) break;
                int b1 = bytes[i + 1] & 0xFF;
                int b2 = bytes[i + 2] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80) return false;
                if (b0 == 0xE0 && b1 < 0xA0) return false;
                if (b0 == 0xED && b1 >= 0xA0) return false;
                i += 3;
            } else if (b0 >= 0xF0 && b0 <= 0xF4) {
                if (i + 3 >= end) break;
                int b1 = bytes[i + 1] & 0xFF;
                int b2 = bytes[i + 2] & 0xFF;
                int b3 = bytes[i + 3] & 0xFF;
                if ((b1 & 0xC0) != 0x80 || (b2 & 0xC0) != 0x80 || (b3 & 0xC0) != 0x80) {
                    return false;
                }
                if (b0 == 0xF0 && b1 < 0x90) return false;
                if (b0 == 0xF4 && b1 >= 0x90) return false;
                i += 4;
            } else {
                return false;
            }
        }
        return true;
    }

    static String csvField(String csv, int fieldIndex) {
        if (csv == null || csv.isEmpty() || fieldIndex < 0) return "";
        int cur = 0;
        int start = 0;
        int len = csv.length();
        while (cur < fieldIndex) {
            int comma = csv.indexOf(',', start);
            if (comma < 0) return "";
            start = comma + 1;
            cur++;
        }
        int comma = csv.indexOf(',', start);
        int end = comma < 0 ? len : comma;
        int s = start;
        int e = end;
        while (s < e && csv.charAt(s) <= ' ') s++;
        while (e > s && csv.charAt(e - 1) <= ' ') e--;
        return s < e ? csv.substring(s, e) : "";
    }
}
