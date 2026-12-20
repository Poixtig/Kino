// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import java.io.InputStream;
import java.util.List;

/**
 * Plain-text typography capsule pills for media specification badges on Android TV, phone, and
 * tablet.
 *
 * <p>Uses lightweight {@link GradientDrawable} pills inside a zero-dependency wrapping flow layout
 * with zero blur/shader effects so Android TV stays >= 50fps, 100/110/120% UI scaling never clips
 * badges, and {@link Prefs#REDUCED_TRANSPARENCY} switches to high-contrast solid fills per {@code
 * shared/ui-spec/motion-tokens.json}. Zero trademarked graphic logos are ever rendered.
 */
final class MediaBadgeView {
    static final int LINE_PICKER_MAX_BADGES = 3;
    static final int HERO_MAX_BADGES = 5;

    private static volatile boolean assetAttempted;

    private MediaBadgeView() {}

    static void ensureAssetsLoaded(Context context) {
        if (assetAttempted || context == null) return;
        synchronized (MediaBadgeView.class) {
            if (assetAttempted) return;
            assetAttempted = true;
            InputStream in = null;
            try {
                in = context.getAssets().open("ui-spec/badge-rules.json");
                MediaBadges.loadDefaultFromStream(in);
            } catch (Exception ignored) {
                // Built-in rules in MediaBadges match shared/ui-spec/badge-rules.json 1:1.
            } finally {
                if (in != null) {
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
            }
        }
    }

    /**
     * Extracts per-line badges strictly from line name + representative episode (never polluted by
     * series-level {@code video.remarks}).
     */
    static List<MediaBadges.Badge> extractForLineOnly(
            Context context, Cms.Line line, Cms.Episode episode) {
        ensureAssetsLoaded(context);
        String lineName = line == null ? null : line.name;
        Cms.Episode target = episode;
        if (target == null && line != null && line.episodes != null && !line.episodes.isEmpty()) {
            target = line.episodes.get(0);
        }
        String epName = target == null ? null : target.name;
        String epUrl = target == null ? null : target.url;
        return MediaBadges.extractBadgesFromSources(lineName, epName, epUrl);
    }

    /**
     * Extracts hero badges for the active line/episode, falling back to series {@code remarks} only
     * when the active line and episode yield no spec tags.
     */
    static List<MediaBadges.Badge> extractForHero(
            Context context, String remarks, Cms.Line line, Cms.Episode episode) {
        List<MediaBadges.Badge> lineBadges = extractForLineOnly(context, line, episode);
        if (!lineBadges.isEmpty()) {
            return lineBadges;
        }
        ensureAssetsLoaded(context);
        return MediaBadges.extractBadges(remarks);
    }

    /** Wrapping zero-dependency flow container so badges wrap cleanly at 100/110/120% scale. */
    static final class BadgeFlowLayout extends ViewGroup {
        private int horizontalGapPx;
        private int verticalGapPx;
        private boolean centered;

        BadgeFlowLayout(Context context, int gapPx, boolean centered) {
            super(context);
            this.horizontalGapPx = gapPx;
            this.verticalGapPx = gapPx;
            this.centered = centered;
            setClipChildren(false);
            setClipToPadding(false);
        }

        void setGapPx(int gapPx) {
            this.horizontalGapPx = gapPx;
            this.verticalGapPx = gapPx;
        }

        void setCentered(boolean centered) {
            this.centered = centered;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int widthMode = MeasureSpec.getMode(widthMeasureSpec);
            int maxWidth =
                    widthMode == MeasureSpec.UNSPECIFIED
                            ? Integer.MAX_VALUE
                            : Math.max(
                                    0,
                                    MeasureSpec.getSize(widthMeasureSpec)
                                            - getPaddingLeft()
                                            - getPaddingRight());
            int childCount = getChildCount();
            int rowW = 0;
            int rowH = 0;
            int totalW = 0;
            int totalH = 0;
            for (int i = 0; i < childCount; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                int childWSpec =
                        widthMode == MeasureSpec.UNSPECIFIED
                                ? MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
                                : MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST);
                child.measure(childWSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();
                if (rowW > 0 && rowW + horizontalGapPx + cw > maxWidth) {
                    totalW = Math.max(totalW, rowW);
                    totalH += rowH + verticalGapPx;
                    rowW = cw;
                    rowH = ch;
                } else {
                    if (rowW > 0) rowW += horizontalGapPx;
                    rowW += cw;
                    rowH = Math.max(rowH, ch);
                }
            }
            if (rowW > 0) {
                totalW = Math.max(totalW, rowW);
                totalH += rowH;
            }
            int measuredW =
                    widthMode == MeasureSpec.EXACTLY
                            ? MeasureSpec.getSize(widthMeasureSpec)
                            : Math.min(maxWidth, totalW + getPaddingLeft() + getPaddingRight());
            int measuredH = totalH + getPaddingTop() + getPaddingBottom();
            setMeasuredDimension(
                    resolveSize(measuredW, widthMeasureSpec),
                    resolveSize(measuredH, heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int availW = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int childCount = getChildCount();
            int y = getPaddingTop();
            int i = 0;
            while (i < childCount) {
                int rowStart = i;
                int rowW = 0;
                int rowH = 0;
                while (i < childCount) {
                    View child = getChildAt(i);
                    if (child.getVisibility() == GONE) {
                        i++;
                        continue;
                    }
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    if (rowW > 0 && rowW + horizontalGapPx + cw > availW) {
                        break;
                    }
                    if (rowW > 0) rowW += horizontalGapPx;
                    rowW += cw;
                    rowH = Math.max(rowH, ch);
                    i++;
                }
                int x = getPaddingLeft() + (centered ? Math.max(0, (availW - rowW) / 2) : 0);
                for (int j = rowStart; j < i; j++) {
                    View child = getChildAt(j);
                    if (child.getVisibility() == GONE) continue;
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int cy = y + (rowH - ch) / 2;
                    child.layout(x, cy, x + cw, cy + ch);
                    x += cw + horizontalGapPx;
                }
                if (rowH > 0) {
                    y += rowH + verticalGapPx;
                }
            }
        }
    }

    static BadgeFlowLayout createRow(MainActivity a, String tag, boolean centered) {
        BadgeFlowLayout row = new BadgeFlowLayout(a, a.dp(6), centered);
        row.setTag(tag);
        row.setVisibility(View.GONE);
        return row;
    }

    static void populateRow(
            MainActivity a,
            ViewGroup container,
            List<MediaBadges.Badge> badges,
            int maxBadges,
            boolean compact,
            boolean tvStyle) {
        if (container == null) return;
        container.removeAllViews();
        if (badges == null || badges.isEmpty() || maxBadges == 0) {
            container.setVisibility(View.GONE);
            return;
        }
        int gapDp = compact ? 4 : (tvStyle ? 8 : 6);
        if (container instanceof BadgeFlowLayout) {
            ((BadgeFlowLayout) container).setGapPx(a.dp(gapDp));
        }
        int limit = maxBadges > 0 ? Math.min(maxBadges, badges.size()) : badges.size();
        for (int i = 0; i < limit; i++) {
            MediaBadges.Badge badge = badges.get(i);
            TextView pill = createPill(a, badge, compact, tvStyle);
            container.addView(pill, new ViewGroup.LayoutParams(-2, -2));
        }
        container.setVisibility(View.VISIBLE);
    }

    static TextView createPill(
            MainActivity a, MediaBadges.Badge badge, boolean compact, boolean tvStyle) {
        int[] palette = colorsForStyle(badge.style);
        boolean reduceTransparency =
                a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        int textColor = palette[0];
        int fillColor = reduceTransparency ? palette[3] : palette[1];
        int strokeColor = reduceTransparency ? ensureMinAlpha(palette[2], 0x73) : palette[2];

        // Sleek monochrome Infuse/Apple TV style spec capsules with native vector icons
        float textSp = compact ? 10.5f : (tvStyle ? 13f : 11.5f);
        float padHDp = compact ? 6.5f : (tvStyle ? 9.5f : 8f);
        float padVDp = compact ? 2.5f : (tvStyle ? 4f : 3f);
        float radiusDp = compact ? 5.5f : (tvStyle ? 6.5f : 6f);
        float strokeDp = 1.0f;
        float letterSpacing = compact ? 0.02f : 0.03f;

        TextView tv = a.text(formatBadgeDisplayLabel(badge), textSp, textColor);
        tv.setTag("media-badge:" + badge.id);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setLetterSpacing(letterSpacing);
        int padH = a.dp(padHDp);
        int padV = a.dp(padVDp);
        tv.setPadding(padH, padV, padH, padV);
        Drawable icon = createVectorGlyphForBadge(a, badge, textColor, compact, tvStyle);
        if (icon != null) {
            tv.setCompoundDrawables(icon, null, null, null);
            tv.setCompoundDrawablePadding(a.dp(compact ? 4f : 5f));
        }
        UiCompat.setBackground(tv, pillDrawable(a, fillColor, strokeColor, radiusDp, strokeDp));
        return tv;
    }

    private static String formatBadgeDisplayLabel(MediaBadges.Badge badge) {
        return KinoMediaBadgeLayoutSupport.formatBadgeDisplayLabel(badge);
    }

    private static Drawable createVectorGlyphForBadge(
            MainActivity a,
            MediaBadges.Badge badge,
            int tintColor,
            boolean compact,
            boolean tvStyle) {
        return KinoMediaBadgeLayoutSupport.createVectorGlyphForBadge(
                a, badge, tintColor, compact, tvStyle);
    }

    private static GradientDrawable pillDrawable(
            MainActivity a, int fillColor, int strokeColor, float radiusDp, float strokeDp) {
        return KinoMediaBadgeLayoutSupport.pillDrawable(
                a, fillColor, strokeColor, radiusDp, strokeDp);
    }

    private static int ensureMinAlpha(int argb, int minAlpha) {
        return KinoMediaBadgeLayoutSupport.ensureMinAlpha(argb, minAlpha);
    }

    static int[] colorsForStyle(String style) {
        return KinoMediaBadgeLayoutSupport.colorsForStyle(style);
    }
}
