package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * History card theme, custom Canvas card view, ViewHolder, poster queue item, and grid adapter
 * extracted from {@link TvHistoryPage}.
 */
final class TvHistoryGridSupport {
    private TvHistoryGridSupport() {}

    static final class TvHistoryCardTheme {
        final int cardW;
        final int cardH;
        final int padH;
        final int padTop;
        final int padBottom;
        final int artW;
        final int artH;
        final int marginH;
        final int marginTop;
        final int marginBottom;
        final float cardRadius;
        final float artRadius;
        final float badgeRadius;
        final float trackRadius;
        final int badgePadH;
        final int badgePadV;
        final int badgeMargin;
        final int overlayPadH;
        final int overlayPadBottom;
        final int trackH;
        final int trackTopGap;
        final int barInnerW;
        final int titleTopGap;
        final int subTopGap;
        final float titleBaselineOffset;
        final float titleLineH;
        final float subBaselineOffset;
        final float badgeBaselineOffset;
        final float badgeBoxH;
        final float progBaselineOffset;
        final float ellipsisTitleW;
        final float ellipsisSubW;
        final float ellipsisBadgeW;
        final float ellipsisProgW;
        final float ellipsisFallbackW;
        final float safeUpperTitleCharW;
        final float safeUpperSubCharW;
        final float safeUpperProgCharW;
        final float safeUpperBadgeCharW;
        final int scrimH;

        final Paint focusBgPaint = new Paint();
        final Paint focusRingFillPaint = new Paint();
        final Paint focusRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint placeholderBgPaint = new Paint();
        private volatile Bitmap scrimBitmap;
        final int cornerSizePx;
        final int cardCornerSizePx;
        final float focusStrokePx;
        private volatile Bitmap normalCornerAtlas;
        private volatile Bitmap focusedCornerAtlas;
        private volatile Bitmap focusCardCornerAtlas;
        private final java.util.concurrent.atomic.AtomicBoolean bitmapsPreparing =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final Rect cornerSrcTl = new Rect();
        final Rect cornerSrcTr = new Rect();
        final Rect cornerSrcBl = new Rect();
        final Rect cornerSrcBr = new Rect();
        final Rect cardCornerSrcTl = new Rect();
        final Rect cardCornerSrcTr = new Rect();
        final Rect cardCornerSrcBl = new Rect();
        final Rect cardCornerSrcBr = new Rect();
        final TextPaint headerEyePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint headerTitlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint headerSummaryPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final int headerTotalH;
        final float headerEyeBaseline;
        final float headerTitleBaseline;
        final float headerSummaryBaseline;
        final float headerSummaryLeft;
        final Paint badgeBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint trackPaint = new Paint();
        final Paint fillPaint = new Paint();
        final TextPaint fallbackPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint badgeTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint progTextPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint titlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint subPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Paint posterIdleStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint posterFocusStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final float titleTextSize;
        final float subTextSize;
        final float progTextSize;
        final float badgeTextSize;
        final float liftZPx;
        final boolean reducedMotion;

        TvHistoryCardTheme(MainActivity a, int cardW, int artW, int artH) {
            this.cardW = cardW;
            this.artW = artW;
            this.artH = artH;
            this.liftZPx = a.dp(4);
            this.reducedMotion = FocusMotion.isReducedMotion(a);
            this.padH = a.dp(5);
            this.padTop = a.dp(5);
            this.padBottom = a.dp(8);
            this.marginH = a.dp(4);
            this.marginTop = a.dp(5);
            this.marginBottom = a.dp(14);
            this.cardRadius = a.dp(14);
            this.artRadius = a.dp(10);
            this.badgeRadius = a.dp(6);
            this.trackRadius = a.dp(2);
            this.badgePadH = a.dp(7);
            this.badgePadV = a.dp(3);
            this.badgeMargin = a.dp(6);
            this.overlayPadH = a.dp(8);
            this.overlayPadBottom = a.dp(7);
            this.trackH = Math.max(2, a.dp(3.5f));
            this.trackTopGap = a.dp(4);
            this.barInnerW = Math.max(a.dp(6), artW - overlayPadH * 2);
            this.titleTopGap = a.dp(8);
            this.subTopGap = a.dp(2);
            this.scrimH = Math.min(artH, a.dp(56));

            float scaledDensity = a.getResources().getDisplayMetrics().scaledDensity;
            this.badgeTextSize = 10.5f * scaledDensity;
            this.progTextSize = 10.5f * scaledDensity;
            this.titleTextSize = 13f * scaledDensity;
            this.subTextSize = 11f * scaledDensity;
            fallbackPaint.setColor(0x55ffffff);
            fallbackPaint.setTextSize(13f * scaledDensity);
            fallbackPaint.setTextAlign(Paint.Align.CENTER);

            badgeTextPaint.setColor(0xffedf1f7);
            badgeTextPaint.setTextSize(this.badgeTextSize);

            progTextPaint.setColor(0xfff3f5f9);
            progTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
            progTextPaint.setTextSize(this.progTextSize);

            titlePaint.setColor(MainActivity.WHITE);
            titlePaint.setTextSize(this.titleTextSize);

            subPaint.setColor(MainActivity.MUTED);
            subPaint.setTextSize(this.subTextSize);

            Paint.FontMetrics fmTitle = titlePaint.getFontMetrics();
            Paint.FontMetrics fmSub = subPaint.getFontMetrics();
            Paint.FontMetrics fmBadge = badgeTextPaint.getFontMetrics();
            Paint.FontMetrics fmProg = progTextPaint.getFontMetrics();
            this.titleLineH = fmTitle.descent - fmTitle.ascent;
            int titleH = (int) Math.ceil(this.titleLineH);
            int subH = (int) Math.ceil(fmSub.descent - fmSub.ascent);
            this.titleBaselineOffset = -fmTitle.ascent;
            this.subBaselineOffset = -fmSub.ascent;
            this.badgeBaselineOffset = -fmBadge.ascent;
            this.badgeBoxH = (fmBadge.descent - fmBadge.ascent) + badgePadV * 2;
            this.progBaselineOffset = -fmProg.descent;
            float ellipsisRatio = titlePaint.measureText("…") / Math.max(1f, this.titleTextSize);
            this.ellipsisTitleW = ellipsisRatio * this.titleTextSize;
            this.ellipsisSubW = ellipsisRatio * this.subTextSize;
            this.ellipsisBadgeW = ellipsisRatio * this.badgeTextSize;
            this.ellipsisProgW = ellipsisRatio * this.progTextSize * 1.08f;
            this.ellipsisFallbackW = this.ellipsisTitleW;
            float wideRatio =
                    Math.max(titlePaint.measureText("W"), titlePaint.measureText("宽"))
                            / Math.max(1f, this.titleTextSize);
            this.safeUpperTitleCharW = wideRatio * this.titleTextSize * 1.08f;
            this.safeUpperSubCharW = wideRatio * this.subTextSize * 1.08f;
            this.safeUpperProgCharW = wideRatio * this.progTextSize * 1.14f;
            this.safeUpperBadgeCharW = wideRatio * this.badgeTextSize * 1.08f;
            this.cardH = padTop + artH + titleTopGap + titleH + subTopGap + subH + padBottom;

            focusBgPaint.setStyle(Paint.Style.FILL);
            focusBgPaint.setColor(0xff29292f);

            this.focusStrokePx = Math.max(2f, a.dp(1.9f));
            focusRingFillPaint.setStyle(Paint.Style.FILL);
            focusRingFillPaint.setColor(0xf4ffffff);

            focusRingPaint.setStyle(Paint.Style.STROKE);
            focusRingPaint.setColor(0xf4ffffff);
            focusRingPaint.setStrokeWidth(this.focusStrokePx);

            posterIdleStrokePaint.setStyle(Paint.Style.STROKE);
            posterIdleStrokePaint.setStrokeWidth(Math.max(1f, a.dp(0.8f)));
            posterIdleStrokePaint.setColor(0x1cffffff);

            posterFocusStrokePaint.setStyle(Paint.Style.STROKE);
            posterFocusStrokePaint.setStrokeWidth(this.focusStrokePx);
            posterFocusStrokePaint.setColor(0xfff5f5f7);

            placeholderBgPaint.setStyle(Paint.Style.FILL);
            placeholderBgPaint.setColor(0xff202530);

            headerEyePaint.setColor(0x998aa0c0);
            headerEyePaint.setTextSize(11f * scaledDensity);
            headerTitlePaint.setColor(MainActivity.WHITE);
            headerTitlePaint.setTypeface(Typeface.DEFAULT_BOLD);
            headerTitlePaint.setTextSize(26f * scaledDensity);
            headerSummaryPaint.setColor(MainActivity.MUTED);
            headerSummaryPaint.setTextSize(13f * scaledDensity);
            Paint.FontMetrics fmEye = headerEyePaint.getFontMetrics();
            Paint.FontMetrics fmHead = headerTitlePaint.getFontMetrics();
            Paint.FontMetrics fmSum = headerSummaryPaint.getFontMetrics();
            float eyeH = fmEye.descent - fmEye.ascent;
            float headH = fmHead.descent - fmHead.ascent;
            this.headerEyeBaseline = 0f;
            float headTop = a.dp(4);
            this.headerTitleBaseline = headTop - fmHead.ascent;
            this.headerSummaryBaseline =
                    headTop + (headH - (fmSum.descent - fmSum.ascent)) * 0.55f - fmSum.ascent;
            this.headerSummaryLeft = headerTitlePaint.measureText("观看历史") + a.dp(18);
            this.headerTotalH = Math.max(a.dp(48), (int) Math.ceil(headTop + headH + a.dp(6)));

            this.cornerSizePx = Math.max(2, (int) Math.ceil(artRadius));
            cornerSrcTl.set(0, 0, cornerSizePx, cornerSizePx);
            cornerSrcTr.set(cornerSizePx, 0, cornerSizePx * 2, cornerSizePx);
            cornerSrcBl.set(0, cornerSizePx, cornerSizePx, cornerSizePx * 2);
            cornerSrcBr.set(cornerSizePx, cornerSizePx, cornerSizePx * 2, cornerSizePx * 2);
            this.cardCornerSizePx = Math.max(4, (int) Math.ceil(cardRadius));
            cardCornerSrcTl.set(0, 0, cardCornerSizePx, cardCornerSizePx);
            cardCornerSrcTr.set(cardCornerSizePx, 0, cardCornerSizePx * 2, cardCornerSizePx);
            cardCornerSrcBl.set(0, cardCornerSizePx, cardCornerSizePx, cardCornerSizePx * 2);
            cardCornerSrcBr.set(
                    cardCornerSizePx, cardCornerSizePx, cardCornerSizePx * 2, cardCornerSizePx * 2);
            // Scrim & corner atlas are built lazily when the first poster arrives (or during idle
            // prewarm) so completely cold Frame 1 does zero offscreen Bitmap software rendering.

            badgeBgPaint.setStyle(Paint.Style.FILL);
            badgeBgPaint.setColor(0xd814171f);

            trackPaint.setStyle(Paint.Style.FILL);
            trackPaint.setColor(0x3affffff);

            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(0xfff5f7fb);
        }

        Bitmap peekScrimBitmap() {
            Bitmap b = scrimBitmap;
            return (b != null && !b.isRecycled()) ? b : null;
        }

        Bitmap peekCornerAtlas(boolean focused) {
            Bitmap b = focused ? focusedCornerAtlas : normalCornerAtlas;
            return (b != null && !b.isRecycled()) ? b : null;
        }

        Bitmap peekFocusCardCornerAtlas() {
            Bitmap b = focusCardCornerAtlas;
            return (b != null && !b.isRecycled()) ? b : null;
        }

        Bitmap ensureFocusCardCornerAtlas() {
            Bitmap existing = focusCardCornerAtlas;
            if (existing != null && !existing.isRecycled()) return existing;
            try {
                int full = cardCornerSizePx * 2;
                Bitmap sheet = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(sheet);
                float hs = focusStrokePx * 0.5f;
                Paint bgP = new Paint(Paint.ANTI_ALIAS_FLAG);
                bgP.setStyle(Paint.Style.FILL);
                bgP.setColor(0xff29292f);
                c.drawRoundRect(new RectF(0f, 0f, full, full), cardRadius, cardRadius, bgP);
                Paint stP = new Paint(Paint.ANTI_ALIAS_FLAG);
                stP.setStyle(Paint.Style.STROKE);
                stP.setStrokeWidth(focusStrokePx);
                stP.setColor(0xf4ffffff);
                c.drawRoundRect(
                        new RectF(hs, hs, full - hs, full - hs), cardRadius, cardRadius, stP);
                focusCardCornerAtlas = sheet;
                return sheet;
            } catch (OutOfMemoryError | RuntimeException ignored) {
                return null;
            }
        }

        void prepareBitmapsAsync(final MainActivity a) {
            if (peekScrimBitmap() != null
                    && peekCornerAtlas(false) != null
                    && peekCornerAtlas(true) != null
                    && peekFocusCardCornerAtlas() != null) {
                return;
            }
            if (a == null || !bitmapsPreparing.compareAndSet(false, true)) return;
            try {
                a.artwork.execute(
                        () -> {
                            try {
                                ensureFocusCardCornerAtlas();
                                ensureScrimBitmap();
                                ensureCornerAtlas(false);
                                ensureCornerAtlas(true);
                                a.ui.post(
                                        () -> {
                                            if (a.isFinishing()
                                                    || a.isDestroyed()) {
                                                return;
                                            }
                                            TvHistoryPage.TvHistoryPageHost host =
                                                    a.tvHistoryHostCache
                                                                    instanceof TvHistoryPage.TvHistoryPageHost
                                                            ? (TvHistoryPage.TvHistoryPageHost)
                                                                    a.tvHistoryHostCache
                                                            : (TvHistoryPage.tvHistoryHostRef == null
                                                                    ? null
                                                                    : TvHistoryPage.tvHistoryHostRef.get());
                                            if (host != null
                                                    && host.root != null
                                                    && host.root.getVisibility() == View.VISIBLE
                                                    && host.grid != null) {
                                                // Only invalidate visible cards that already drew
                                                // a poster, staggered 1 per frame so we never
                                                // cause a 12-card Record View#draw burst.
                                                final int[] idx = {0};
                                                final Runnable tick =
                                                        new Runnable() {
                                                            @Override
                                                            public void run() {
                                                                if (a.isFinishing()
                                                                        || host.grid == null) {
                                                                    return;
                                                                }
                                                                while (idx[0]
                                                                        < host.grid
                                                                                .getChildCount()) {
                                                                    View ch =
                                                                            host.grid.getChildAt(
                                                                                    idx[0]++);
                                                                    if (ch
                                                                                    instanceof
                                                                                    TvHistoryCardView
                                                                            && ((TvHistoryCardView)
                                                                                                    ch)
                                                                                            .posterBitmap
                                                                                    != null) {
                                                                        ch.invalidate();
                                                                        host.grid.postDelayed(
                                                                                this, 48L);
                                                                        return;
                                                                    }
                                                                }
                                                            }
                                                        };
                                                host.grid.postDelayed(tick, 48L);
                                            }
                                        });
                            } catch (OutOfMemoryError | RuntimeException ignored) {
                            } finally {
                                bitmapsPreparing.set(false);
                            }
                        });
            } catch (OutOfMemoryError | RuntimeException ignored) {
                bitmapsPreparing.set(false);
            }
        }

        Bitmap ensureScrimBitmap() {
            Bitmap existing = scrimBitmap;
            if (existing != null && !existing.isRecycled()) return existing;
            try {
                if (scrimH > 0) {
                    Bitmap b = Bitmap.createBitmap(4, scrimH, Bitmap.Config.ARGB_8888);
                    Canvas sc = new Canvas(b);
                    Paint sp = new Paint();
                    sp.setStyle(Paint.Style.FILL);
                    sp.setShader(
                            new LinearGradient(
                                    0f,
                                    0f,
                                    0f,
                                    scrimH,
                                    new int[] {0x00000000, 0xaa0e1016, 0xeb0b0d12},
                                    new float[] {0f, 0.55f, 1f},
                                    Shader.TileMode.CLAMP));
                    sc.drawRect(0f, 0f, 4f, scrimH, sp);
                    scrimBitmap = b;
                }
            } catch (OutOfMemoryError | RuntimeException ignored) {
                scrimBitmap = null;
            }
            return scrimBitmap;
        }

        Bitmap ensureCornerAtlas(boolean focused) {
            if (focused) {
                Bitmap existing = focusedCornerAtlas;
                if (existing == null || existing.isRecycled()) {
                    existing = buildCornerAtlas(cornerSizePx, artRadius, 0xff29292f);
                    focusedCornerAtlas = existing;
                }
                return existing;
            }
            Bitmap existing = normalCornerAtlas;
            if (existing == null || existing.isRecycled()) {
                existing = buildCornerAtlas(cornerSizePx, artRadius, TvV17Theme.BACKGROUND);
                normalCornerAtlas = existing;
            }
            return existing;
        }

        void subTextWarmup() {
            subPaint.measureText("00:00 / 01:23:45 第1集 观看至");
            badgeTextPaint.measureText("第01集 正片 全");
            titlePaint.measureText("影片");
        }

        private static Bitmap buildCornerAtlas(int size, float radius, int bgColor) {
            if (size <= 0 || radius <= 0.5f) return null;
            try {
                // Single 2*size x 2*size atlas holds all 4 antialiased corner cutouts (TL/TR/BL/BR)
                // so Mali-450 uploads 1 tiny texture instead of 4 separate 20x20 textures.
                int full = size * 2;
                Bitmap sheet = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(sheet);
                c.drawColor(bgColor);
                Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
                clear.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.CLEAR));
                c.drawRoundRect(new RectF(0f, 0f, full, full), radius, radius, clear);
                return sheet;
            } catch (OutOfMemoryError | RuntimeException ignored) {
                return null;
            }
        }
    }


    static final class TvHistoryCardView extends View {
        static final float HISTORY_FOCUS_SCALE = 1.060f;
        final TvHistoryCardTheme t;
        final Paint posterPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        final Rect posterSrcRect = new Rect();
        final RectF cardRect = new RectF();
        final RectF ringRect = new RectF();
        final RectF artRect = new RectF();
        final RectF artIdleStrokeRect = new RectF();
        final RectF artStrokeRect = new RectF();
        final RectF scrimRect = new RectF();
        final RectF badgeRect = new RectF();
        final RectF trackRect = new RectF();
        final RectF fillRect = new RectF();
        final RectF cornerDstTl = new RectF();
        final RectF cornerDstTr = new RectF();
        final RectF cornerDstBl = new RectF();
        final RectF cornerDstBr = new RectF();
        final RectF cardCornerDstTl = new RectF();
        final RectF cardCornerDstTr = new RectF();
        final RectF cardCornerDstBl = new RectF();
        final RectF cardCornerDstBr = new RectF();
        final MotionSpring focusProgress = new MotionSpring(0f, 17.5f, 0.002f);
        MotionLoop.Step focusStep;
        float currentFocusP;

        Bitmap posterBitmap;
        boolean hasPosterSrcRect;
        boolean hasPosterUrl;
        String fallbackRaw = "影片";
        String fallbackText = "影片";
        boolean fallbackMeasured;
        String titleText = "";
        String subText = "";
        String epText = "";
        String progText = "";
        float badgeTextW;
        int fillWidthPx;
        boolean cardFocused;
        boolean hasDrawnOnce;
        int adapterPosition = -1;
        TvHistoryPage.HistoryOpenProfile openProfile;

        TvHistoryCardView(MainActivity a, TvHistoryCardTheme theme) {
            super(a);
            this.t = theme;
            setId(View.generateViewId());
            setFocusable(true);
            setFocusableInTouchMode(true);
            setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(this, false);
            setOutlineProvider(null);

            float halfStroke = t.focusRingPaint.getStrokeWidth() * 0.5f;
            cardRect.set(0f, 0f, t.cardW, t.cardH);
            ringRect.set(halfStroke, halfStroke, t.cardW - halfStroke, t.cardH - halfStroke);
            artRect.set(t.padH, t.padTop, t.padH + t.artW, t.padTop + t.artH);
            float hIdle = t.posterIdleStrokePaint.getStrokeWidth() * 0.5f;
            artIdleStrokeRect.set(
                    artRect.left + hIdle,
                    artRect.top + hIdle,
                    artRect.right - hIdle,
                    artRect.bottom - hIdle);
            float hFocus = t.focusStrokePx * 0.5f;
            artStrokeRect.set(
                    artRect.left + hFocus,
                    artRect.top + hFocus,
                    artRect.right - hFocus,
                    artRect.bottom - hFocus);
            setPivotX(artRect.centerX());
            setPivotY(artRect.centerY());
            float cs = t.cornerSizePx;
            cornerDstTl.set(artRect.left, artRect.top, artRect.left + cs, artRect.top + cs);
            cornerDstTr.set(artRect.right - cs, artRect.top, artRect.right, artRect.top + cs);
            cornerDstBl.set(artRect.left, artRect.bottom - cs, artRect.left + cs, artRect.bottom);
            cornerDstBr.set(artRect.right - cs, artRect.bottom - cs, artRect.right, artRect.bottom);
            float ccs = t.cardCornerSizePx;
            cardCornerDstTl.set(0f, 0f, ccs, ccs);
            cardCornerDstTr.set(t.cardW - ccs, 0f, t.cardW, ccs);
            cardCornerDstBl.set(0f, t.cardH - ccs, ccs, t.cardH);
            cardCornerDstBr.set(t.cardW - ccs, t.cardH - ccs, t.cardW, t.cardH);
            scrimRect.set(artRect.left, artRect.bottom - t.scrimH, artRect.right, artRect.bottom);
            float trackTop = artRect.bottom - t.overlayPadBottom - t.trackH;
            trackRect.set(
                    artRect.left + t.overlayPadH,
                    trackTop,
                    artRect.left + t.overlayPadH + t.barInnerW,
                    trackTop + t.trackH);
        }

        void bindData(
                int pos,
                TvHistoryPage.HistoryOpenProfile profile,
                String cacheKey,
                String fallback,
                String title,
                String sub,
                String ep,
                String prog,
                int fillPx,
                Bitmap cachedPoster,
                boolean hasPosterUrl) {
            this.adapterPosition = pos;
            this.openProfile = profile;
            this.hasPosterUrl = hasPosterUrl;
            this.fallbackRaw = fallback == null ? "影片" : fallback;
            this.fallbackMeasured = false;
            final long tm0 = profile != null ? SystemClock.elapsedRealtimeNanos() : 0L;
            TvHistoryPage.PreparedHistoryText prep = TvHistoryPage.obtainPreparedText(t, cacheKey, title, sub, ep, prog);
            if (profile != null) {
                profile.textMeasureTotalNs += (SystemClock.elapsedRealtimeNanos() - tm0);
            }
            this.titleText = prep.titleText;
            this.subText = prep.subText;
            this.progText = prep.progText;
            this.epText = prep.epText;
            this.badgeTextW = prep.badgeTextW;
            if (!this.epText.isEmpty()) {
                float boxW = badgeTextW + t.badgePadH * 2;
                badgeRect.set(
                        artRect.right - t.badgeMargin - boxW,
                        artRect.top + t.badgeMargin,
                        artRect.right - t.badgeMargin,
                        artRect.top + t.badgeMargin + t.badgeBoxH);
            }
            this.fillWidthPx = Math.max(0, Math.min(t.barInnerW, fillPx));
            if (this.fillWidthPx > 0) {
                fillRect.set(
                        trackRect.left,
                        trackRect.top,
                        trackRect.left + this.fillWidthPx,
                        trackRect.bottom);
            }
            setContentDescription(prep.contentDesc);
            final long sh0 = profile != null ? SystemClock.elapsedRealtimeNanos() : 0L;
            applyPosterBitmapInternal(cachedPoster);
            if (profile != null) {
                profile.shaderApplyTotalNs += (SystemClock.elapsedRealtimeNanos() - sh0);
            }
            stopFocusSpring();
            cardFocused = hasFocus();
            float initialP = (cardFocused && !t.reducedMotion) ? 1f : 0f;
            focusProgress.snap(initialP);
            applyFocusProgress(initialP, false);
            invalidate();
        }

        void setPosterBitmap(Bitmap bmp) {
            if (this.posterBitmap == bmp) return;
            applyPosterBitmapInternal(bmp);
            invalidate();
        }

        private void applyPosterBitmapInternal(Bitmap bmp) {
            if (bmp == null || bmp.isRecycled()) {
                this.posterBitmap = null;
                this.hasPosterSrcRect = false;
                return;
            }
            int bw = bmp.getWidth();
            int bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0) {
                this.posterBitmap = null;
                this.hasPosterSrcRect = false;
                return;
            }
            this.posterBitmap = bmp;
            float targetRatio = artRect.width() / Math.max(1f, artRect.height());
            float bmpRatio = (float) bw / (float) bh;
            if (bmpRatio > targetRatio) {
                int cropW = Math.max(1, Math.min(bw, Math.round(bh * targetRatio)));
                int left = (bw - cropW) / 2;
                posterSrcRect.set(left, 0, left + cropW, bh);
            } else {
                int cropH =
                        Math.max(1, Math.min(bh, Math.round(bw / Math.max(0.01f, targetRatio))));
                int top = (bh - cropH) / 2;
                posterSrcRect.set(0, top, bw, top + cropH);
            }
            this.hasPosterSrcRect = true;
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            setMeasuredDimension(t.cardW, t.cardH);
        }

        private void stopFocusSpring() {
            if (focusStep != null) {
                MotionLoop.remove(focusStep);
                focusStep = null;
            }
        }

        private void applyFocusProgress(float p, boolean redraw) {
            currentFocusP = Math.max(0f, Math.min(1f, p));
            float s = 1f + (HISTORY_FOCUS_SCALE - 1f) * currentFocusP;
            setScaleX(s);
            setScaleY(s);
            float wantZ = t.liftZPx * currentFocusP;
            if (Math.abs(getTranslationZ() - wantZ) > 0.05f) {
                setTranslationZ(wantZ);
            }
            if (redraw && hasDrawnOnce) {
                invalidate();
            }
        }

        @Override
        protected void onDetachedFromWindow() {
            stopFocusSpring();
            super.onDetachedFromWindow();
        }

        @Override
        protected void onFocusChanged(
                boolean gainFocus, int direction, android.graphics.Rect previouslyFocusedRect) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect);
            cardFocused = gainFocus;
            if (gainFocus
                    && adapterPosition == 0
                    && openProfile != null
                    && openProfile.firstCardFocusedMonoNs == 0L) {
                openProfile.firstCardFocusedNs = SystemClock.elapsedRealtimeNanos();
                openProfile.firstCardFocusedMonoNs = System.nanoTime();
                Object tg = getTag();
                if (tg instanceof String) openProfile.firstCardTag = (String) tg;
                try {
                    View rv = getRootView();
                    android.view.ViewParent vp = rv != null ? rv.getParent() : null;
                    if (vp != null) {
                        openProfile.firstCardWindowIdentity =
                                "ViewRootImpl@" + Integer.toHexString(System.identityHashCode(vp));
                    }
                } catch (RuntimeException ignored) {
                }
            }
            float targetP = (!t.reducedMotion && gainFocus) ? 1f : 0f;
            if (!hasDrawnOnce || !isAttachedToWindow() || t.reducedMotion) {
                stopFocusSpring();
                focusProgress.snap(targetP);
                applyFocusProgress(targetP, hasDrawnOnce);
                return;
            }
            focusProgress.target(targetP);
            if (!focusProgress.step(0f)) {
                stopFocusSpring();
                applyFocusProgress(focusProgress.value, true);
                return;
            }
            applyFocusProgress(focusProgress.value, true);
            if (focusStep == null) {
                focusStep =
                        dt -> {
                            if (!isAttachedToWindow()) {
                                focusStep = null;
                                return false;
                            }
                            boolean moving = focusProgress.step(dt);
                            applyFocusProgress(focusProgress.value, true);
                            if (!moving) focusStep = null;
                            return moving;
                        };
                MotionLoop.add(focusStep);
            }
        }

        @Override
        protected void onDraw(Canvas canvas) {
            boolean drewPoster = false;
            if (posterBitmap != null && !posterBitmap.isRecycled() && hasPosterSrcRect) {
                canvas.drawBitmap(posterBitmap, posterSrcRect, artRect, posterPaint);
                drewPoster = true;
            } else {
                // Pure solid GPU quad on Frame 1 avoids per-card rounded-rect path tessellation.
                canvas.drawRect(artRect, t.placeholderBgPaint);
                if (!hasPosterUrl) {
                    if (!fallbackMeasured) {
                        fallbackMeasured = true;
                        fallbackText =
                                TvHistoryPage.fastEllipsize(
                                        fallbackRaw,
                                        t.fallbackPaint,
                                        t.titleTextSize,
                                        t.artW - t.overlayPadH * 2,
                                        t.ellipsisFallbackW);
                    }
                    canvas.drawText(
                            fallbackText, artRect.centerX(), artRect.centerY(), t.fallbackPaint);
                }
            }
            if (drewPoster) {
                Bitmap scrim = t.peekScrimBitmap();
                if (scrim != null) {
                    canvas.drawBitmap(scrim, null, scrimRect, null);
                }
                Bitmap cornerAtlas = t.peekCornerAtlas(false);
                if (cornerAtlas != null) {
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcTl, cornerDstTl, null);
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcTr, cornerDstTr, null);
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcBl, cornerDstBl, null);
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcBr, cornerDstBr, null);
                }
            }
            if (!epText.isEmpty()) {
                canvas.drawRect(badgeRect, t.badgeBgPaint);
                canvas.drawText(
                        epText,
                        badgeRect.left + t.badgePadH,
                        badgeRect.top + t.badgePadV + t.badgeBaselineOffset,
                        t.badgeTextPaint);
            }
            float progBaseline = trackRect.top - t.trackTopGap + t.progBaselineOffset;
            canvas.drawText(progText, trackRect.left, progBaseline, t.progTextPaint);
            canvas.drawRect(trackRect, t.trackPaint);
            if (fillWidthPx > 0) {
                canvas.drawRect(fillRect, t.fillPaint);
            }
            float effectiveP = t.reducedMotion ? (cardFocused ? 1f : 0f) : currentFocusP;
            if (hasDrawnOnce) {
                float maxR = Math.min(artStrokeRect.width(), artStrokeRect.height()) * 0.5f;
                if (effectiveP < 0.995f) {
                    float idleR =
                            Math.max(
                                    0f,
                                    Math.min(
                                            t.artRadius
                                                    - t.posterIdleStrokePaint.getStrokeWidth()
                                                            * 0.5f,
                                            maxR));
                    t.posterIdleStrokePaint.setAlpha(Math.round(0x1c * (1f - effectiveP * 0.7f)));
                    canvas.drawRoundRect(artIdleStrokeRect, idleR, idleR, t.posterIdleStrokePaint);
                }
                if (effectiveP > 0.005f) {
                    float focusR =
                            Math.max(0f, Math.min(t.artRadius - t.focusStrokePx * 0.5f, maxR));
                    t.posterFocusStrokePaint.setAlpha(Math.round(246f * effectiveP));
                    canvas.drawRoundRect(artStrokeRect, focusR, focusR, t.posterFocusStrokePaint);
                }
            } else if (cardFocused) {
                float sw = t.focusStrokePx;
                canvas.drawRect(
                        artRect.left,
                        artRect.top,
                        artRect.right,
                        artRect.top + sw,
                        t.focusRingFillPaint);
                canvas.drawRect(
                        artRect.left,
                        artRect.bottom - sw,
                        artRect.right,
                        artRect.bottom,
                        t.focusRingFillPaint);
                canvas.drawRect(
                        artRect.left,
                        artRect.top,
                        artRect.left + sw,
                        artRect.bottom,
                        t.focusRingFillPaint);
                canvas.drawRect(
                        artRect.right - sw,
                        artRect.top,
                        artRect.right,
                        artRect.bottom,
                        t.focusRingFillPaint);
            }
            int prevTitleColor = t.titlePaint.getColor();
            t.titlePaint.setColor(FocusMotion.lerpColor(0xff9aa4b4, 0xfff5f5f7, effectiveP));
            float titleTop = artRect.bottom + t.titleTopGap;
            canvas.drawText(
                    titleText, artRect.left + 2f, titleTop + t.titleBaselineOffset, t.titlePaint);
            t.titlePaint.setColor(prevTitleColor);
            float subTop = titleTop + t.titleLineH + t.subTopGap;
            canvas.drawText(subText, artRect.left + 2f, subTop + t.subBaselineOffset, t.subPaint);
            hasDrawnOnce = true;
        }
    }

    static final class TvHistoryCardHolder extends RecyclerView.ViewHolder {
        final TvHistoryCardView card;
        WatchHistory.Entry bound;
        int bindSeq;

        TvHistoryCardHolder(TvHistoryCardView card) {
            super(card);
            this.card = card;
        }
    }

    static final class PendingPosterLoad {
        final TvHistoryCardHolder holder;
        final int bindSeq;
        final String url;
        final Bitmap readyBitmap;

        PendingPosterLoad(TvHistoryCardHolder holder, int bindSeq, String url, Bitmap readyBitmap) {
            this.holder = holder;
            this.bindSeq = bindSeq;
            this.url = url;
            this.readyBitmap = readyBitmap;
        }
    }

    static final class TvHistoryGridAdapter
            extends RecyclerView.Adapter<TvHistoryCardHolder> {
        private final MainActivity a;
        private List<WatchHistory.Entry> entries;
        private final TvHistoryCardTheme theme;
        private final int columns;
        private int pageTicket;
        private TvHistoryPage.HistoryOpenProfile profile;
        private final List<PendingPosterLoad> deferredPosters = new ArrayList<>();
        private final List<PendingPosterLoad> readyPosterApplyQueue = new ArrayList<>();
        private boolean readyPosterDrainScheduled;
        private WeakReference<RecyclerView> activeGridRef;
        private boolean firstFrameRendered;
        private boolean prewarmMode;
        private int visibleLimit = Integer.MAX_VALUE;
        private boolean stagingRows;
        String pendingFreshFocusTag;

        void onGridLayoutCompleted(GridLayoutManager lm) {
            String tag = pendingFreshFocusTag;
            if (tag == null || a.generation != pageTicket || lm == null) return;
            View c0 = lm.findViewByPosition(0);
            if (c0 instanceof TvHistoryCardView
                    && tag.equals(c0.getTag())
                    && c0.isAttachedToWindow()) {
                pendingFreshFocusTag = null;
                a.tvInitialFocus = c0;
                a.autoFocus = c0;
                if (!c0.hasFocus()) {
                    c0.requestFocus();
                }
            }
        }

        TvHistoryGridAdapter(
                MainActivity a,
                List<WatchHistory.Entry> entries,
                TvHistoryCardTheme theme,
                int columns,
                int pageTicket,
                TvHistoryPage.HistoryOpenProfile profile) {
            this.a = a;
            this.entries = entries;
            this.theme = theme;
            this.columns = Math.max(1, columns);
            this.pageTicket = pageTicket;
            this.profile = profile;
        }

        void rebindSession(int nextTicket, TvHistoryPage.HistoryOpenProfile nextProfile) {
            this.pageTicket = nextTicket;
            this.profile = nextProfile;
            this.deferredPosters.clear();
            this.readyPosterApplyQueue.clear();
            this.readyPosterDrainScheduled = false;
            this.firstFrameRendered = false;
            this.prewarmMode = false;
            this.visibleLimit = Integer.MAX_VALUE;
            this.stagingRows = false;
        }

        void rebindSession(
                List<WatchHistory.Entry> nextEntries,
                int nextTicket,
                TvHistoryPage.HistoryOpenProfile nextProfile,
                RecyclerView grid) {
            this.entries = nextEntries;
            this.activeGridRef = grid != null ? new WeakReference<>(grid) : null;
            rebindSession(nextTicket, nextProfile);
            if (grid != null && nextEntries != null) {
                for (int c = 0, cnt = grid.getChildCount(); c < cnt; c++) {
                    View child = grid.getChildAt(c);
                    RecyclerView.ViewHolder vh = grid.getChildViewHolder(child);
                    if (vh instanceof TvHistoryCardHolder) {
                        int pos = grid.getChildAdapterPosition(child);
                        if (pos >= 0 && pos < nextEntries.size()) {
                            ((TvHistoryCardHolder) vh).bound = nextEntries.get(pos);
                        }
                    }
                }
            }
        }

        void replaceEntries(
                List<WatchHistory.Entry> nextEntries,
                int nextTicket,
                TvHistoryPage.HistoryOpenProfile nextProfile) {
            replaceEntries(nextEntries, nextTicket, nextProfile, false);
        }

        void replaceEntries(
                List<WatchHistory.Entry> nextEntries,
                int nextTicket,
                TvHistoryPage.HistoryOpenProfile nextProfile,
                boolean stageRowOne) {
            this.entries = nextEntries;
            this.pageTicket = nextTicket;
            this.profile = nextProfile;
            this.deferredPosters.clear();
            this.readyPosterApplyQueue.clear();
            this.readyPosterDrainScheduled = false;
            this.firstFrameRendered = false;
            this.prewarmMode = false;
            int initialColdBatch = 1;
            if (stageRowOne && nextEntries != null && nextEntries.size() > initialColdBatch) {
                // On cold unprewarmed first open, lay out card_01 immediately on Frame 1 so
                // focus lands instantly and the switch frame stays well under 50 ms even before
                // JIT warms up, then hydrate the remaining visible cards 1 per frame.
                this.visibleLimit = initialColdBatch;
                this.stagingRows = true;
            } else {
                this.visibleLimit = Integer.MAX_VALUE;
                this.stagingRows = false;
            }
            notifyDataSetChanged();
        }

        void finishStagingImmediately() {
            if (!stagingRows) return;
            int total = entries == null ? 0 : entries.size();
            int prev = Math.min(total, visibleLimit);
            stagingRows = false;
            visibleLimit = Integer.MAX_VALUE;
            if (total > prev) {
                notifyItemRangeInserted(prev, total - prev);
            }
        }

        void replaceEntriesForPrewarm(List<WatchHistory.Entry> nextEntries, int nextTicket) {
            this.entries = nextEntries;
            this.pageTicket = nextTicket;
            this.profile = null;
            this.deferredPosters.clear();
            this.readyPosterApplyQueue.clear();
            this.readyPosterDrainScheduled = false;
            this.firstFrameRendered = false;
            this.prewarmMode = true;
            this.visibleLimit = Integer.MAX_VALUE;
            this.stagingRows = false;
            notifyDataSetChanged();
        }

        void queueDeferredPoster(TvHistoryCardHolder h, int seq, String url) {
            queueDeferredPoster(h, seq, url, null);
        }

        void queueDeferredPoster(TvHistoryCardHolder h, int seq, String url, Bitmap readyBitmap) {
            if ((url == null || url.isEmpty()) && readyBitmap == null) return;
            if (firstFrameRendered) {
                applyOrDispatchPoster(h, seq, url, readyBitmap);
            } else {
                deferredPosters.add(new PendingPosterLoad(h, seq, url, readyBitmap));
            }
        }

        void flushDeferredPosters(final RecyclerView grid) {
            this.activeGridRef = grid != null ? new WeakReference<>(grid) : null;
            firstFrameRendered = true;
            if (stagingRows && grid != null) {
                // Serialize Row-2 hydration FIRST; drain deferred poster textures AFTER Row 2
                // finishes so holder creation and Mali-450 texture upload never collide in one
                // frame.
                scheduleRowHydrationStep(grid, pageTicket);
                return;
            } else if (stagingRows) {
                finishStagingImmediately();
            }
            drainDeferredPostersNow(grid);
        }

        private void drainDeferredPostersNow(final RecyclerView grid) {
            if (deferredPosters.isEmpty()) return;
            final List<PendingPosterLoad> batch = new ArrayList<>(deferredPosters);
            deferredPosters.clear();
            // Upload deferred posters 1 card/frame on postOnAnimation so Mali-450 never spikes
            // >=50 ms on Frame 2..13 when posters arrive.
            final int waveSize = 1;
            if (grid != null) {
                scheduleDeferredWave(grid, batch, 0, waveSize);
            } else {
                for (int i = 0; i < batch.size(); i++) {
                    PendingPosterLoad item = batch.get(i);
                    applyOrDispatchPoster(item.holder, item.bindSeq, item.url, item.readyBitmap);
                }
            }
        }

        private void scheduleRowHydrationStep(final RecyclerView grid, final int expectedTicket) {
            grid.postDelayed(
                    () -> {
                        if (!stagingRows || a.isFinishing() || a.generation != expectedTicket) {
                            return;
                        }
                        int total = entries == null ? 0 : entries.size();
                        int prev = Math.min(total, visibleLimit);
                        if (prev >= total) {
                            stagingRows = false;
                            visibleLimit = Integer.MAX_VALUE;
                            drainDeferredPostersNow(grid);
                            return;
                        }
                        int targetRowOne = Math.min(total, columns);
                        int targetRowTwo = Math.min(total, columns * 2);
                        int next;
                        if (prev < targetRowOne) {
                            next = Math.min(targetRowOne, prev + 1);
                            visibleLimit = next;
                            notifyItemRangeInserted(prev, next - prev);
                            scheduleRowHydrationStep(grid, expectedTicket);
                        } else if (prev < targetRowTwo) {
                            // Hydrate Row 2 spaced across >=2 VSyncs so Mali-450 SwapChain never
                            // queues.
                            next = Math.min(targetRowTwo, prev + 1);
                            visibleLimit = next;
                            notifyItemRangeInserted(prev, next - prev);
                            scheduleRowHydrationStep(grid, expectedTicket);
                        } else {
                            // Row 1 & Row 2 are now visible; expose all remaining offscreen items
                            // at once (RecyclerView will not create offscreen holders), then begin
                            // spaced poster uploads.
                            stagingRows = false;
                            visibleLimit = Integer.MAX_VALUE;
                            notifyItemRangeInserted(prev, total - prev);
                            grid.postDelayed(
                                    () -> {
                                        if (!a.isFinishing() && a.generation == expectedTicket) {
                                            drainDeferredPostersNow(grid);
                                        }
                                    },
                                    56L);
                        }
                    },
                    42L);
        }

        private void scheduleDeferredWave(
                final RecyclerView grid,
                final List<PendingPosterLoad> batch,
                final int start,
                final int waveSize) {
            grid.postDelayed(
                    () -> {
                        if (a.isFinishing() || a.generation != pageTicket) return;
                        int end = Math.min(batch.size(), start + waveSize);
                        for (int i = start; i < end; i++) {
                            PendingPosterLoad item = batch.get(i);
                            applyOrDispatchPoster(
                                    item.holder, item.bindSeq, item.url, item.readyBitmap);
                        }
                        if (end < batch.size()) {
                            scheduleDeferredWave(grid, batch, end, waveSize);
                        }
                    },
                    52L);
        }

        private void enqueueReadyPosterApply(
                final TvHistoryCardHolder h, final int seq, final Bitmap bmp) {
            if (h.bindSeq != seq || bmp == null || bmp.isRecycled()) return;
            readyPosterApplyQueue.add(new PendingPosterLoad(h, seq, "", bmp));
            if (readyPosterDrainScheduled) return;
            readyPosterDrainScheduled = true;
            RecyclerView grid = activeGridRef == null ? null : activeGridRef.get();
            Runnable drain =
                    new Runnable() {
                        @Override
                        public void run() {
                            readyPosterDrainScheduled = false;
                            if (a.isFinishing() || a.generation != pageTicket) {
                                readyPosterApplyQueue.clear();
                                return;
                            }
                            int applied = 0;
                            while (!readyPosterApplyQueue.isEmpty() && applied < 1) {
                                PendingPosterLoad next = readyPosterApplyQueue.remove(0);
                                if (next.holder.bindSeq == next.bindSeq
                                        && next.readyBitmap != null
                                        && !next.readyBitmap.isRecycled()) {
                                    next.holder.card.setPosterBitmap(next.readyBitmap);
                                    applied++;
                                }
                            }
                            if (!readyPosterApplyQueue.isEmpty()) {
                                readyPosterDrainScheduled = true;
                                RecyclerView g = activeGridRef == null ? null : activeGridRef.get();
                                if (g != null && g.isAttachedToWindow()) {
                                    g.postDelayed(this, 52L);
                                } else {
                                    a.ui.postDelayed(this, 52L);
                                }
                            }
                        }
                    };
            if (grid != null && grid.isAttachedToWindow()) {
                grid.postDelayed(drain, 52L);
            } else {
                a.ui.postDelayed(drain, 52L);
            }
        }

        private void applyOrDispatchPoster(
                final TvHistoryCardHolder h,
                final int seq,
                final String url,
                final Bitmap readyBitmap) {
            if (h.bindSeq != seq) return;
            if (readyBitmap != null && !readyBitmap.isRecycled()) {
                h.card.setPosterBitmap(readyBitmap);
                return;
            }
            dispatchPosterLoad(h, seq, url);
        }

        private void dispatchPosterLoad(
                final TvHistoryCardHolder h, final int seq, final String url) {
            if (url == null || url.isEmpty() || h.bindSeq != seq) return;
            ImageLoader.loadPosterBitmap(
                    a,
                    url,
                    theme.artW,
                    theme.artH,
                    pageTicket,
                    bmp -> {
                        if (h.bindSeq == seq && bmp != null && !bmp.isRecycled()) {
                            enqueueReadyPosterApply(h, seq, bmp);
                        }
                    });
        }

        @Override
        public int getItemCount() {
            int n = entries == null ? 0 : entries.size();
            return Math.min(n, visibleLimit);
        }

        @Override
        public TvHistoryCardHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            final long t0 = SystemClock.elapsedRealtimeNanos();
            final TvHistoryCardHolder holder = TvHistoryPage.createTvHistoryCardHolder(a, theme);
            if (profile != null) {
                profile.holdersCreated++;
                profile.createHoldersTotalNs += (SystemClock.elapsedRealtimeNanos() - t0);
            }
            return holder;
        }

        @Override
        public void onBindViewHolder(TvHistoryCardHolder h, int i) {
            final long t0 = SystemClock.elapsedRealtimeNanos();
            final WatchHistory.Entry e = entries.get(i);
            final TvHistoryCardView card = h.card;
            h.bound = e;
            final int seq = ++h.bindSeq;
            card.setTag("history:" + e.key());
            String titleText = (e.title == null || e.title.isEmpty()) ? "未命名影片" : e.title;
            String fallbackText = (e.title == null || e.title.isEmpty()) ? "影片" : e.title;
            String ep = e.episode == null ? "" : e.episode.trim();
            float ratio =
                    e.complete()
                            ? 1f
                            : e.duration > 0
                                    ? Math.max(.04f, Math.min(1f, (float) e.position / e.duration))
                                    : (e.position > 0 ? .18f : 0f);
            int fillPx = ratio > 0f ? Math.max(a.dp(4), Math.round(theme.barInnerW * ratio)) : 0;

            final long p0 = SystemClock.elapsedRealtimeNanos();
            Bitmap cached = ImageLoader.cachedPosterBitmap(a, e.poster, theme.artW, theme.artH);
            if (profile != null) {
                profile.posterCacheHitTotalNs += (SystemClock.elapsedRealtimeNanos() - p0);
            }
            String subSummary = TvHistoryPage.historyTimeSummary(e);
            String progBadge = TvHistoryPage.historyProgressBadge(e);
            String cacheKey =
                    TvHistoryPage.historyCardTextCacheKey(e, theme, titleText, ep, subSummary, progBadge);
            // During occluded Home prewarm or unprewarmed cold Frame 1, defer poster texture
            // uploads out of Frame 1 (prewarm leaves posterBitmap null so Frame-1 swap uploads at
            // most 1 texture, and staged cold open defers all Frame-1 posters to Frame 2's
            // 2-card micro-waves) to eliminate Mali-450 SyncStart/SwapBuffers >=50 ms spikes.
            boolean hasPosterUrl = e.poster != null && !e.poster.isEmpty();
            boolean deferColdBitmap = prewarmMode || (!firstFrameRendered && cached != null);
            card.bindData(
                    i,
                    profile,
                    cacheKey,
                    fallbackText,
                    titleText,
                    subSummary,
                    ep,
                    progBadge,
                    fillPx,
                    deferColdBitmap ? null : cached,
                    hasPosterUrl);
            if (!prewarmMode) {
                if (deferColdBitmap) {
                    if (profile != null) profile.posterDeferredCount++;
                    queueDeferredPoster(h, seq, e.poster, cached);
                } else if (cached != null) {
                    if (profile != null) profile.posterCacheHits++;
                } else if (e.poster != null && !e.poster.isEmpty()) {
                    if (profile != null) profile.posterDeferredCount++;
                    queueDeferredPoster(h, seq, e.poster, null);
                }
                if (i == 0) a.tvInitialFocus = card;
            }
            if (profile != null) {
                profile.holdersBound++;
                profile.bindHoldersTotalNs += (SystemClock.elapsedRealtimeNanos() - t0);
            }
        }

        @Override
        public void onViewRecycled(TvHistoryCardHolder h) {
            h.bindSeq++;
            h.bound = null;
            h.card.stopFocusSpring();
            h.card.setPosterBitmap(null);
            h.card.openProfile = null;
            h.card.hasDrawnOnce = false;
        }
    }
}
