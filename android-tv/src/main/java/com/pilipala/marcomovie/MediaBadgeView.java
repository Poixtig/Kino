// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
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

    private static final int FOCUSED_FILL_ARGB = 0xfff5f5f7;
    private static final int FOCUSED_STROKE_ARGB = 0xfff5f5f7;
    private static final int FOCUSED_TEXT_ARGB = 0xff101013;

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

    private static boolean isDolbyBadge(MediaBadges.Badge badge) {
        if (badge == null) return false;
        String id = badge.id == null ? "" : badge.id.toLowerCase(java.util.Locale.ROOT);
        String label = badge.label == null ? "" : badge.label.toLowerCase(java.util.Locale.ROOT);
        return id.contains("dolby")
                || id.contains("dv")
                || id.contains("atmos")
                || id.contains("truehd")
                || id.contains("ddp")
                || id.contains("eac3")
                || label.contains("dolby")
                || label.contains("杜比")
                || label.contains("atmos")
                || label.contains("truehd")
                || label.contains("dv");
    }

    private static boolean isChannelBadge(MediaBadges.Badge badge) {
        if (badge == null || badge.label == null) return false;
        String l = badge.label.trim();
        return "5.1".equals(l)
                || "7.1".equals(l)
                || "2.0".equals(l)
                || "5.1ch".equalsIgnoreCase(l)
                || "7.1ch".equalsIgnoreCase(l)
                || "channels".equals(badge.group);
    }

    private static String formatBadgeDisplayLabel(MediaBadges.Badge badge) {
        if (badge == null || badge.label == null) return "";
        String raw = badge.label.trim();
        if ("杜比视界".equals(raw)) return "Dolby VISION";
        if ("杜比全景声".equals(raw)) return "Dolby ATMOS";
        if ("DV · ATMOS".equalsIgnoreCase(raw)) return "Dolby VISION · ATMOS";
        return raw;
    }

    private static Drawable createVectorGlyphForBadge(
            MainActivity a,
            MediaBadges.Badge badge,
            int tintColor,
            boolean compact,
            boolean tvStyle) {
        if (isDolbyBadge(badge)) {
            int h = a.dp(compact ? 10f : (tvStyle ? 12.5f : 11f));
            int w = Math.round(h * 1.42f);
            Drawable d = new DoubleDGlyphDrawable(tintColor);
            d.setBounds(0, 0, w, h);
            return d;
        }
        if (isChannelBadge(badge)) {
            int h = a.dp(compact ? 10f : (tvStyle ? 12.5f : 11f));
            int w = Math.round(h * 1.15f);
            Drawable d = new SpeakerGlyphDrawable(tintColor);
            d.setBounds(0, 0, w, h);
            return d;
        }
        return null;
    }

    /** Crisp monochrome Double-D vector glyph matching Infuse / Apple TV dark spec badges. */
    private static final class DoubleDGlyphDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path leftD = new Path();
        private final Path rightD = new Path();
        private final RectF oval = new RectF();

        DoubleDGlyphDrawable(int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.FILL);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) return;
            float gap = Math.max(1f, w * 0.08f);
            float halfW = (w - gap) * 0.5f;
            float r = h * 0.48f;

            leftD.reset();
            leftD.moveTo(b.left, b.top);
            leftD.lineTo(b.left + halfW - r * 0.45f, b.top);
            oval.set(b.left + halfW - r * 1.05f, b.top, b.left + halfW, b.bottom);
            leftD.arcTo(oval, -90f, 180f, false);
            leftD.lineTo(b.left, b.bottom);
            leftD.close();

            float rx = b.left + halfW + gap;
            rightD.reset();
            rightD.moveTo(b.right, b.top);
            rightD.lineTo(rx + r * 0.45f, b.top);
            oval.set(rx, b.top, rx + r * 1.05f, b.bottom);
            rightD.arcTo(oval, -90f, -180f, false);
            rightD.lineTo(b.right, b.bottom);
            rightD.close();

            canvas.drawPath(leftD, paint);
            canvas.drawPath(rightD, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            paint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    /** Crisp monochrome speaker + sound-wave glyph for 5.1 / 7.1 channel badges. */
    private static final class SpeakerGlyphDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path cone = new Path();
        private final RectF arcBox = new RectF();

        SpeakerGlyphDrawable(int color) {
            fillPaint.setColor(color);
            fillPaint.setStyle(Paint.Style.FILL);
            strokePaint.setColor(color);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            if (w <= 0 || h <= 0) return;
            cone.reset();
            cone.moveTo(b.left + w * 0.04f, b.top + h * 0.34f);
            cone.lineTo(b.left + w * 0.28f, b.top + h * 0.34f);
            cone.lineTo(b.left + w * 0.56f, b.top + h * 0.14f);
            cone.lineTo(b.left + w * 0.56f, b.bottom - h * 0.14f);
            cone.lineTo(b.left + w * 0.28f, b.bottom - h * 0.34f);
            cone.lineTo(b.left + w * 0.04f, b.bottom - h * 0.34f);
            cone.close();
            canvas.drawPath(cone, fillPaint);

            strokePaint.setStrokeWidth(Math.max(1f, h * 0.11f));
            float cx = b.left + w * 0.58f;
            float cy = b.top + h * 0.5f;
            float r1 = h * 0.22f;
            arcBox.set(cx - r1, cy - r1, cx + r1, cy + r1);
            canvas.drawArc(arcBox, -42f, 84f, false, strokePaint);
            float r2 = h * 0.38f;
            arcBox.set(cx - r2, cy - r2, cx + r2, cy + r2);
            canvas.drawArc(arcBox, -45f, 90f, false, strokePaint);
        }

        @Override
        public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter colorFilter) {
            fillPaint.setColorFilter(colorFilter);
            strokePaint.setColorFilter(colorFilter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    private static GradientDrawable pillDrawable(
            MainActivity a, int fillColor, int strokeColor, float radiusDp, float strokeDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(a.dp(radiusDp));
        gd.setStroke(Math.max(1, a.dp(strokeDp)), strokeColor);
        return gd;
    }

    private static int ensureMinAlpha(int argb, int minAlpha) {
        int alpha = Math.max((argb >>> 24) & 0xff, minAlpha);
        return (alpha << 24) | (argb & 0x00ffffff);
    }

    /**
     * Returns {@code {textArgb, fillArgb, strokeArgb, solidFillArgb}} locked 1:1 with {@code
     * shared/ui-spec/motion-tokens.json#badgeStyles}.
     */
    static int[] colorsForStyle(String style) {
        // Unified monochrome Infuse / Apple TV charcoal-frosted spec badges (zero garish neon)
        if ("uhdGold".equals(style)
                || "premiumCombo".equals(style)
                || "visionPurple".equals(style)
                || "hdrBlue".equals(style)
                || "spatialAudio".equals(style)) {
            return new int[] {0xfff5f5f7, 0xd42c2d33, 0x30ffffff, 0xf224252a};
        }
        if ("platformTag".equals(style)) {
            return new int[] {0xffe8e8ed, 0xc826272d, 0x28ffffff, 0xee202126};
        }
        return new int[] {0xffededf2, 0xcc292a30, 0x28ffffff, 0xf0222328};
    }
}
