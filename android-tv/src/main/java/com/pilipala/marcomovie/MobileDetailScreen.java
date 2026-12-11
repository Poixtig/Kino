package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.pilipala.glass.GlassworkSurface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * iPhone / Apple TV+ / Infuse 1:1 portrait & tablet immersive video detail screen:
 * - True full-bleed poster from physical screen top (top: 0) down to 77% of screen height
 * - Dynamic ambient color extraction from poster artwork with progressive lower frosted-glass blend
 * - Floating Liquid Glass top navigation bar (left circular back button, right independent Source
 *   selector capsule + Download/Favorite dual capsule)
 * - Centered hero typography, metadata pills, TMDB / Douban badges, expandable synopsis, and
 *   full-width white stadium Play button
 * - Independent Season selector button ("第 X 季 ⌄"), horizontal circular episode number strip, and
 *   horizontal 16:9 landscape episode preview cards.
 */
final class MobileDetailScreen {
    private MobileDetailScreen() {}

    static void bindTouchFeedback(View v) {
        v.setFocusable(false);
        v.setFocusableInTouchMode(false);
        v.setOnTouchListener(
                (view, event) -> {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        view.setAlpha(0.72f);
                    } else if (action == MotionEvent.ACTION_UP
                            || action == MotionEvent.ACTION_CANCEL) {
                        view.setAlpha(1.0f);
                    }
                    return false;
                });
    }

    static GradientDrawable glassBg(
            MainActivity a, int fillColor, int strokeColor, float radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(a.dp(radiusDp));
        gd.setStroke(Math.max(1, a.dp(0.8f)), strokeColor);
        return gd;
    }

    static int getStatusBarHeight(MainActivity a) {
        return a.statusBarHeight();
    }

    static int defaultAmbientForTitle(String title) {
        return com.poixtig.kino.ui.KinoAmbientExtractor.defaultAmbientForTitle(title);
    }

    static int extractAmbientColor(Bitmap bmp, int fallback) {
        return com.poixtig.kino.ui.KinoAmbientExtractor.extractAmbientColor(bmp, fallback);
    }

    static final class EpisodeDisplay {
        final String cleanTitle;
        final String specBadge;

        EpisodeDisplay(String cleanTitle, String specBadge) {
            this.cleanTitle = cleanTitle;
            this.specBadge = specBadge;
        }
    }

    static EpisodeDisplay parseEpisodeDisplay(String rawName, int epNumber) {
        String s = rawName == null ? "" : rawName.trim();
        int nl = s.indexOf('\n');
        if (nl >= 0) {
            s = s.substring(0, nl).trim();
        }
        s = s.replace('\r', ' ').replaceAll("\\s+", " ").trim();
        String badge = null;
        Matcher m = Pattern.compile("^\\[([^\\]]+)\\]\\s*(.*)$").matcher(s);
        if (m.matches()) {
            badge = m.group(1).trim();
            s = m.group(2).trim();
        }
        s = s.replaceAll("(?i)\\.(mkv|mp4|ts|flv|avi|mov|m3u8)$", "").trim();
        if (s.length() > 12 && s.length() % 2 == 1) {
            int half = s.length() / 2;
            if (s.charAt(half) == ' '
                    && s.substring(0, half).equalsIgnoreCase(s.substring(half + 1))) {
                s = s.substring(0, half).trim();
            }
        }
        if (s.isEmpty() || s.matches("(?i)^[Ee]?0*\\d+$")) {
            s = "E" + String.format(Locale.US, "%02d", epNumber);
        }
        return new EpisodeDisplay(s, badge);
    }

    static String formatPlayEpisodeLabel(String rawName, int epNumber) {
        EpisodeDisplay disp = parseEpisodeDisplay(rawName, epNumber);
        String clean = disp.cleanTitle == null ? "" : disp.cleanTitle.trim();
        Matcher mEp = Pattern.compile("第\\s*([一二三四五六七八九十百零两\\d]+)\\s*([集话期篇])").matcher(clean);
        if (mEp.find()) {
            return "第 " + mEp.group(1) + " " + mEp.group(2);
        }
        if (clean.matches("(?i)^[Ee]\\d+$")) {
            return "第 " + epNumber + " 集";
        }
        if (clean.length() > 10
                || clean.contains(".")
                || clean.matches(
                        "(?i).*(1080|2160|720|4k|web|h264|h265|x264|x265|ddp|aac|hdr|dv|remux|bluray).*")) {
            return "第 " + epNumber + " 集";
        }
        return clean.isEmpty() ? ("第 " + epNumber + " 集") : clean;
    }

    /**
     * Full-screen portrait backdrop canvas that renders:
     * 1. Solid ambient color matching the poster's dominant mood
     * 2. Full-bleed poster from y=0 to 77% screen height with vertical DST_IN alpha feathering
     * 3. Lower 58%..100% softened/blurred overlap transition + top 28% breathable status-bar scrim
     * 4. Smooth scroll-driven blur & veil cross-fade when scrolling down to the episode list.
     */
    static final class PortraitBackdropView extends View {
        PortraitBackdropView(android.content.Context context) {
            super(context);
        }

        Bitmap getPosterBitmap() {
            return null;
        }
    }

    static final class PosterHookImageView extends ImageView {
        PosterHookImageView(android.content.Context context) {
            super(context);
        }
    }

    static void show(MainActivity a, Cms.Site s, Cms.Video listing, Cms.Video ready) {}

    static final class SeasonMeta {
        final String baseTitle;
        final int seasonNumber;
        final String seasonLabel;
        final boolean explicit;

        SeasonMeta(String baseTitle, int seasonNumber, String seasonLabel, boolean explicit) {
            this.baseTitle = baseTitle;
            this.seasonNumber = seasonNumber;
            this.seasonLabel = seasonLabel;
            this.explicit = explicit;
        }
    }

    static int parseChineseNumber(String raw) {
        return com.poixtig.kino.ui.KinoAmbientExtractor.parseChineseNumber(raw);
    }

    static SeasonMeta parseSeasonMeta(String rawTitle) {
        com.poixtig.kino.ui.KinoAmbientExtractor.SeasonInfo info =
                com.poixtig.kino.ui.KinoAmbientExtractor.parseSeasonMeta(rawTitle);
        return new SeasonMeta(
                info.getBaseTitle(),
                info.getSeasonNumber(),
                info.getSeasonLabel(),
                info.getExplicitSeason());
    }

    static void updateRatingBadges(
            TextView doubanBadge, TextView rtBadge, Cms.Video v, double resolvedDouban) {
        updateRatingBadges(doubanBadge, rtBadge, v, resolvedDouban, -1);
    }

    static void updateRatingBadges(
            TextView doubanBadge,
            TextView rtBadge,
            Cms.Video v,
            double resolvedDouban,
            int resolvedRtPercent) {
        ImmersivePoster.Ratings local = ImmersivePoster.extractImmediateRatings(v);
        double dbScore = resolvedDouban >= 2.0 ? resolvedDouban : local.douban;
        int rtPercent = resolvedRtPercent > 0 ? resolvedRtPercent : local.rtPercent;
        boolean visChanged = false;
        if (dbScore >= 2.0 && dbScore <= 9.9) {
            doubanBadge.setText(String.format(Locale.US, "豆瓣 ★ %.1f", dbScore));
            if (doubanBadge.getVisibility() != View.VISIBLE) {
                doubanBadge.setVisibility(View.VISIBLE);
                visChanged = true;
            }
        } else {
            doubanBadge.setText("");
            if (doubanBadge.getVisibility() != View.GONE) {
                doubanBadge.setVisibility(View.GONE);
                visChanged = true;
            }
        }
        if (rtPercent >= 1 && rtPercent <= 100) {
            rtBadge.setText("烂番茄 " + rtPercent + "%");
            if (rtBadge.getVisibility() != View.VISIBLE) {
                rtBadge.setVisibility(View.VISIBLE);
                visChanged = true;
            }
        } else {
            rtBadge.setText("");
            if (rtBadge.getVisibility() != View.GONE) {
                rtBadge.setVisibility(View.GONE);
                visChanged = true;
            }
        }
        if (visChanged && doubanBadge.getParent() != null) {
            doubanBadge.getParent().requestLayout();
        }
    }

}
