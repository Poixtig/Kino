package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Display-layer sanitizer for source/site/subscription names.
 *
 * <p>Strips decorative emojis, dingbats, variation selectors, and orphaned decorative brackets while
 * preserving the real source name and technical/type qualifiers (e.g. 4K, HDR, 网盘, 夸克, 直连, 原盘)
 * without mutating stored subscription JSON or site keys.
 */
final class SourceDisplayName {

    private SourceDisplayName() {}

    static boolean isEnabled(Context context) {
        if (context == null) return true;
        try {
            SharedPreferences prefs = context.getSharedPreferences(Prefs.FILE, Context.MODE_PRIVATE);
            return prefs == null || prefs.getBoolean(Prefs.CLEAN_SOURCE_NAMES, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    static String format(Context context, String raw) {
        if (raw == null) return "";
        if (!isEnabled(context)) return raw.trim();
        return clean(raw);
    }

    static String clean(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return "";

        StringBuilder sb = new StringBuilder(trimmed.length());
        int len = trimmed.length();
        int i = 0;
        while (i < len) {
            int cp = trimmed.codePointAt(i);
            int charCount = Character.charCount(cp);
            i += charCount;
            if (isDecorativeCodePoint(cp)) {
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != ' ') {
                    sb.append(' ');
                }
                continue;
            }
            sb.appendCodePoint(cp);
        }

        String out = collapseSpaces(sb.toString());
        // Clean empty decorative brackets left behind after stripping emojis (e.g. "【】", "()", "[]")
        out = out.replace("【】", "")
                .replace("「」", "")
                .replace("『』", "")
                .replace("()", "")
                .replace("（）", "")
                .replace("[]", "")
                .replace("<>", "");
        out = collapseSpaces(out);
        out = trimLeadingTrailingPunct(out);
        return out.isEmpty() ? trimmed : out;
    }

    private static boolean isDecorativeCodePoint(int cp) {
        // Zero-width joiners, variation selectors, keycap combining mark, skin tone modifiers
        if (cp == 0x200D || cp == 0xFE0E || cp == 0xFE0F || cp == 0x20E3) return true;
        if (cp >= 0x1F3FB && cp <= 0x1F3FF) return true;
        // Supplementary Plane emojis, symbols, pictographs, transport, flags, tags
        if (cp >= 0x1F000 && cp <= 0x1FAFF) return true;
        // Miscellaneous Symbols & Dingbats (stars, hearts, checkmarks, lightning, etc.)
        if (cp >= 0x2600 && cp <= 0x27BF) return true;
        // Misc Technical symbols used as emojis (watch, hourglass, play icons, etc.)
        if (cp >= 0x2300 && cp <= 0x23FF) return true;
        // Geometric decorative shapes & arrows commonly stuffed into source names
        if (cp >= 0x25A0 && cp <= 0x25FF) return true;
        if (cp >= 0x2B00 && cp <= 0x2BFF) return true;
        // Enclosed alphanumerics / CJK pictograph boxes
        if (cp >= 0x1F100 && cp <= 0x1F2FF) return true;
        if (cp == 0x00A9 || cp == 0x00AE || cp == 0x2122 || cp == 0x3030 || cp == 0x303D
                || cp == 0x3297 || cp == 0x3299) return true;
        return false;
    }

    private static String collapseSpaces(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        boolean lastSpace = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || c == '\u3000') {
                if (!lastSpace && sb.length() > 0) {
                    sb.append(' ');
                    lastSpace = true;
                }
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        int end = sb.length();
        while (end > 0 && sb.charAt(end - 1) == ' ') end--;
        return sb.substring(0, end);
    }

    private static String trimLeadingTrailingPunct(String s) {
        int start = 0;
        int end = s.length();
        while (start < end && isOrphanSeparator(s.charAt(start))) start++;
        while (end > start && isOrphanSeparator(s.charAt(end - 1))) end--;
        return s.substring(start, end).trim();
    }

    private static boolean isOrphanSeparator(char c) {
        return c == '|' || c == '｜' || c == '/' || c == '-' || c == '—'
                || c == '·' || c == '•' || c == ':' || c == '：' || c == ',' || c == '，';
    }
}
