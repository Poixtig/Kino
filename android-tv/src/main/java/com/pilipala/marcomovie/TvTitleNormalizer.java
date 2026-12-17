package com.pilipala.marcomovie;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java media title normalizer and release-year extractor shared across artwork, ClearLogo,
 * and public gallery lookups without initializing Android bitmap caches.
 */
final class TvTitleNormalizer {
    private static final Pattern YEAR_PATTERN = Pattern.compile("((?:19|20)\\d{2})");
    private static final Pattern MULTI_SPACE = Pattern.compile("\\s{2,}");
    private static final Pattern TITLE_LEADING_CLOUD_PREFIX =
            Pattern.compile(
                    "(?i)^\\s*(?:夸克|阿里|迅雷|百度|UC|115|天翼|移动)(?:网盘|云盘)?\\s*[:：\\-—–_|/·]+\\s*");
    private static final Pattern TITLE_NON_ESSENTIAL_BRACKETS =
            Pattern.compile(
                    "【(?![^】]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^】]*】"
                            + "|\\[(?![^\\]]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^\\]]*\\]"
                            + "|\\((?![^)]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^)]*\\)"
                            + "|（(?![^）]*(?:动态漫|漫剧|短漫|漫画|真人|第\\s*[一二三四五六七八九十2-9]+\\s*[季部]|(?i)season\\s*\\d))[^）]*）");
    private static final Pattern TITLE_STATUS_MODIFIERS =
            Pattern.compile(
                    "(?i)(?:更新至\\s*第?\\s*\\d+\\s*[集话期]?.*|更新至.*|更至\\s*第?\\s*\\d+\\s*[集话期]?.*|更新中|连载至\\s*\\d+.*|连载中?|全\\s*\\d+\\s*[集话期]|\\d+\\s*[集话期]全|共\\s*\\d+\\s*[集话期]|第\\s*\\d+\\s*[-~至到]\\s*\\d+\\s*[集话期]|(?<![A-Za-z0-9])(?:S\\d{1,2})?EP?\\d{1,3}\\s*[-~]\\s*(?:EP?)?\\d{1,3}(?![A-Za-z0-9]))");
    private static final Pattern TITLE_ASCII_TECH_MODIFIERS =
            Pattern.compile(
                    "(?i)(?<![A-Za-z0-9])("
                            + "(?:3840|2560|1920|1440|1280|720)\\s*[xX×*]\\s*(?:2160|1440|1080|720|576|480)[pi]?"
                            + "|(?:2160|1440|1080|720|576|480)[pi](?:24|25|30|50|60)?"
                            + "|(?:8|4|2)k(?:\\s*(?:hdr|max|pro|uhd))?"
                            + "|(?:24|25|30|48|50|60|120)\\s*(?:fps|hz|帧)"
                            + "|(?:8|10|12)\\s*bit"
                            + "|hdr\\s*vivid|audio\\s*vivid|dolby\\s*vision|hdr10\\+|hdr10|hdr|hlg|sdr|dovi(?:\\.p[578])?|dv|imax"
                            + "|atmos|truehd|dts(?:-?hd)?|ddp\\s*5\\.?1|ddp\\s*2\\.?0|dd\\+?\\s*5\\.?1|aac(?:\\s*2\\.?0)?|flac|eac3|ac3"
                            + "|h\\.?265|h\\.?264|x\\.?265|x\\.?264|hevc|avc|av1|vp9|avs[23]"
                            + "|web-?dl|webrip|blu-?ray|bdrip|hdrip|hdtv|dvdrip|remux|uhd|fhd|hdtc|hdts|hq|hd|bd"
                            + "|mp4|mkv|avi|flv|bdmv|bd-?iso|iso|\\d+(?:\\.\\d+)?\\s*(?:gb|gib|mb|mib)"
                            + ")(?![A-Za-z0-9])");
    private static final Pattern TITLE_CAM_MODIFIERS =
            Pattern.compile("(?i)(?<=[\\s._\\-·•—–|/+\\u4e00-\\u9fa5])(?:tc|ts|cam)(?![A-Za-z0-9])");
    private static final Pattern TITLE_CJK_LINE_MODIFIERS =
            Pattern.compile(
                    "(?i)(?:臻彩(?:视听|超高清|高清|max|pro|版)?|臻享(?:视听|超高清|4k|版)?|帧享(?:影音|超高清|4k|版)?|帧绮映画(?:max)?|菁彩(?:hdr|视听|超高清)?|极光4k|奇异果4k|"
                            + "杜比(?:视界|全景声|音效|版)?|高码率?|高帧率?|蓝光(?:原盘|高清|版)?|原盘|超高清|超清|高清(?:修复版?)?|标清|修复版|ai修复|"
                            + "未删减版?|无删减版?|完整版|加长版|未分级版?|导演剪辑版|导剪版|院线版|抢先版?|枪版|尝鲜版|珍藏版|典藏版|重制版|"
                            + "国粤双语|国英双语|国语中字|粤语中字|中英双字|中英字幕|中文字幕|双语字幕|特效字幕|硬字幕|双字|中字|简繁|简中|繁中|内封|内嵌|国语|粤语|台语|双语|多语|"
                            + "无水印|去水印|纯净版|无广告|全集|已完结|完结|大结局|"
                            + "夸克(?:网盘|资源|线路?)?|阿里云盘|阿里网盘|迅雷(?:云盘|资源)?|百度网盘|uc网盘|115网盘|天翼云盘|移动云盘|网盘资源|"
                            + "主线路|备用线路|线路\\s*\\d+)");
    private static final Pattern TITLE_DELIMITED_LINE_WORDS =
            Pattern.compile(
                    "(?i)(?<=[\\s._\\-·•—–|/+])(?:原画|原声|网盘|线路|主线|备用|专线|官采|秒播|云播|极速版?|直连|流畅|max|pro)(?=$|[\\s._\\-·•—–|/+])");
    private static final Pattern TITLE_DELIMITED_YEAR_TAIL =
            Pattern.compile("[\\s._\\-·•—–|/+]+(?:19[4-9]\\d|20[0-2]\\d|203[0-2])\\s*$");
    private static final Pattern TITLE_ATTACHED_RECENT_YEAR_TAIL =
            Pattern.compile("(?<=[\\u4e00-\\u9fa5])(?:20[2-3]\\d)\\s*$");
    private static final Pattern TITLE_DANGLING_SEPARATORS =
            Pattern.compile("^[\\s._\\-·•—–|/+,:：]+|[\\s._\\-·•—–|/+,:：]+$");
    private static final Pattern TITLE_EXTRACTABLE_YEAR =
            Pattern.compile(
                    "(?:[\\[【(（]|[\\s._\\-·•—–|/+])(19[4-9]\\d|20[0-2]\\d|203[0-2])(?=[\\]】)）]|[\\s._\\-·•—–|/+]|$)");

    private TvTitleNormalizer() {}

    static String extractFourDigitYear(String raw) {
        if (raw == null) return "";
        Matcher m = YEAR_PATTERN.matcher(raw);
        return m.find() ? m.group(1) : "";
    }

    static String extractYearFallback(String explicitYear, String rawTitle) {
        String direct = extractFourDigitYear(explicitYear);
        if (!direct.isEmpty()) return direct;
        if (rawTitle == null || rawTitle.trim().isEmpty()) return "";
        Matcher m = TITLE_EXTRACTABLE_YEAR.matcher(rawTitle);
        String found = "";
        while (m.find()) {
            found = m.group(1);
        }
        return found;
    }

    static String normalizeTitleForBackdrop(String rawTitle) {
        if (rawTitle == null) return "";
        String original = rawTitle.trim();
        if (original.isEmpty()) return "";
        String s = TITLE_LEADING_CLOUD_PREFIX.matcher(original).replaceFirst("");
        s = TITLE_NON_ESSENTIAL_BRACKETS.matcher(s).replaceAll(" ");
        String beforeModifiers = s;
        s = TITLE_STATUS_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_CJK_LINE_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_ASCII_TECH_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_CAM_MODIFIERS.matcher(s).replaceAll(" ");
        s = TITLE_DELIMITED_LINE_WORDS.matcher(s).replaceAll(" ");
        boolean strippedModifiers = !s.equals(beforeModifiers);

        // Repeat cleanup pass in case removing middle modifiers exposed trailing route words or years.
        for (int pass = 0; pass < 2; pass++) {
            s = TITLE_DANGLING_SEPARATORS.matcher(s).replaceAll("").trim();
            String withoutDelims = TITLE_DELIMITED_LINE_WORDS.matcher(s).replaceAll(" ");
            if (!withoutDelims.equals(s)) {
                strippedModifiers = true;
                s = TITLE_DANGLING_SEPARATORS.matcher(withoutDelims).replaceAll("").trim();
            }
            String withoutYear = TITLE_DELIMITED_YEAR_TAIL.matcher(s).replaceFirst("");
            if (!withoutYear.equals(s) && !withoutYear.trim().isEmpty()) {
                s = withoutYear;
            } else if (strippedModifiers) {
                String withoutAttachedYear =
                        TITLE_ATTACHED_RECENT_YEAR_TAIL.matcher(s).replaceFirst("");
                if (!withoutAttachedYear.equals(s) && !withoutAttachedYear.trim().isEmpty()) {
                    s = withoutAttachedYear;
                }
            }
        }
        s = TITLE_DANGLING_SEPARATORS.matcher(s).replaceAll("").trim();
        if (strippedModifiers && s.contains("_")) {
            s = s.replace('_', ' ');
        }
        String base = MULTI_SPACE.matcher(s).replaceAll(" ").trim();
        return base.isEmpty() ? original : base;
    }

    /** Cleans noisy TVBox/netdisk tags for crisp 10-foot poster card titles. */
    static String cleanDisplayTitle(String rawTitle) {
        if (rawTitle == null) return "";
        String cleaned = normalizeTitleForBackdrop(rawTitle);
        return cleaned.isEmpty() ? rawTitle.trim() : cleaned;
    }
}
