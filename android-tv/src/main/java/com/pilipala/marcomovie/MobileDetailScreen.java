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
        private final MainActivity a;
        private final int posterWindowHeight;
        private final int topScrimHeight;
        private int ambientColor;
        private Bitmap rawBitmap;
        private Bitmap blurredBitmap;
        private float scrollProgress = 0f;
        private int blurStartY;
        private int revision = 0;

        private final Paint bitmapPaint =
                new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint gradientPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Matrix drawMatrix = new Matrix();

        PortraitBackdropView(
                MainActivity activity,
                int posterWindowHeight,
                int topScrimHeight,
                int initAmbient) {
            super(activity);
            this.a = activity;
            this.posterWindowHeight = posterWindowHeight;
            this.topScrimHeight = topScrimHeight;
            this.ambientColor = initAmbient;
            this.blurStartY = Math.round(posterWindowHeight * 0.62f);
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void setBlurStartY(int y) {
            int clamped = Math.max(a.dp(120), Math.min(posterWindowHeight - a.dp(40), y));
            if (Math.abs(clamped - blurStartY) > a.dp(2)) {
                blurStartY = clamped;
                invalidate();
            }
        }

        void setScrollOffset(int scrollY) {
            float maxScroll = Math.max(1f, a.dp(340));
            float next = Math.max(0f, Math.min(1f, scrollY / maxScroll));
            if (Math.abs(next - scrollProgress) > 0.008f) {
                scrollProgress = next;
                invalidate();
            }
        }

        void setPosterBitmap(Bitmap bmp, Runnable onAmbientChanged) {
            this.rawBitmap = bmp;
            final int token = ++revision;
            final int gen = a.generation;
            if (bmp == null) {
                blurredBitmap = null;
                invalidate();
                return;
            }
            a.artwork.execute(
                    () -> {
                        int extracted = extractAmbientColor(bmp, ambientColor);
                        Bitmap small = Bitmap.createScaledBitmap(bmp, 84, 126, true);
                        int[] pixels = new int[84 * 126];
                        small.getPixels(pixels, 0, 84, 0, 0, 84, 126);
                        if (small != bmp) small.recycle();
                        for (int pass = 0; pass < 4; pass++) {
                            int[] next = new int[pixels.length];
                            for (int y = 0; y < 126; y++) {
                                for (int x = 0; x < 84; x++) {
                                    int r = 0, g = 0, b = 0, count = 0;
                                    for (int dy = -4; dy <= 4; dy++) {
                                        for (int dx = -4; dx <= 4; dx++) {
                                            int c =
                                                    pixels[
                                                            Math.max(0, Math.min(125, y + dy)) * 84
                                                                    + Math.max(
                                                                            0,
                                                                            Math.min(83, x + dx))];
                                            r += Color.red(c);
                                            g += Color.green(c);
                                            b += Color.blue(c);
                                            count++;
                                        }
                                    }
                                    next[y * 84 + x] = Color.rgb(r / count, g / count, b / count);
                                }
                            }
                            pixels = next;
                        }
                        final Bitmap soft =
                                Bitmap.createBitmap(pixels, 84, 126, Bitmap.Config.ARGB_8888);
                        a.ui.post(
                                () -> {
                                    if (token != revision
                                            || gen != a.generation
                                            || a.isFinishing()) {
                                        soft.recycle();
                                        return;
                                    }
                                    ambientColor = extracted;
                                    blurredBitmap = soft;
                                    if (onAmbientChanged != null) onAmbientChanged.run();
                                    invalidate();
                                });
                    });
            invalidate();
        }

        int getAmbientColor() {
            return ambientColor;
        }

        Bitmap getPosterBitmap() {
            return rawBitmap;
        }

        private void configureCenterCropMatrix(Bitmap bmp, int targetW, int targetH) {
            drawMatrix.reset();
            float bw = bmp.getWidth();
            float bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || targetW <= 0 || targetH <= 0) return;
            float scale = Math.max(targetW / bw, targetH / bh);
            float dx = (targetW - bw * scale) * 0.5f;
            // Bias slightly toward upper-center so faces and key poster artwork fill the expanded
            // upper window
            float dy = (targetH - bh * scale) * 0.26f;
            drawMatrix.setScale(scale, scale);
            drawMatrix.postTranslate(dx, dy);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            // 1. Unified Solid Ambient Canvas
            canvas.drawColor(ambientColor);

            int winH = Math.min(h, posterWindowHeight);
            int bTop = Math.max(a.dp(120), Math.min(winH - a.dp(56), blurStartY - a.dp(10)));
            int bFull = Math.min(winH, bTop + a.dp(54));

            if (rawBitmap != null && !rawBitmap.isRecycled() && winH > 0) {
                int save = canvas.saveLayer(0, 0, w, winH, null);
                configureCenterCropMatrix(rawBitmap, w, winH);
                bitmapPaint.setAlpha(255);
                canvas.drawBitmap(rawBitmap, drawMatrix, bitmapPaint);

                // Progressive Frosted-Glass Blur starting from the movie title position
                // (bTop..bFull)
                // downward so poster graphics never interfere with reading the title & content
                // below
                if (blurredBitmap != null && !blurredBitmap.isRecycled()) {
                    int blurLayer = canvas.saveLayer(0, 0, w, winH, null);
                    configureCenterCropMatrix(blurredBitmap, w, winH);
                    bitmapPaint.setAlpha(255);
                    canvas.drawBitmap(blurredBitmap, drawMatrix, bitmapPaint);

                    int topBlurAlpha = Math.round(scrollProgress * 225f);
                    int topMaskColor =
                            (Math.max(0, Math.min(255, topBlurAlpha)) << 24) | 0x00ffffff;
                    float stopTop = Math.max(0.05f, Math.min(0.88f, bTop / (float) winH));
                    float stopFull =
                            Math.max(stopTop + 0.04f, Math.min(0.96f, bFull / (float) winH));
                    maskPaint.setShader(
                            new LinearGradient(
                                    0,
                                    0,
                                    0,
                                    winH,
                                    new int[] {topMaskColor, topMaskColor, 0xffffffff, 0xffffffff},
                                    new float[] {0f, stopTop, stopFull, 1f},
                                    Shader.TileMode.CLAMP));
                    canvas.drawRect(0, 0, w, winH, maskPaint);
                    maskPaint.setShader(null);
                    canvas.restoreToCount(blurLayer);
                }

                // Intrinsic vertical alpha feathering into ambient canvas
                maskPaint.setShader(
                        new LinearGradient(
                                0,
                                0,
                                0,
                                winH,
                                new int[] {
                                    0xffffffff, 0xffffffff, 0xd9ffffff, 0x66ffffff, 0x00ffffff
                                },
                                new float[] {0f, 0.78f, 0.88f, 0.95f, 1f},
                                Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, winH, maskPaint);
                maskPaint.setShader(null);
                canvas.restoreToCount(save);
            }

            // 2. Breathable 28% Top Status-Bar Scrim
            if (topScrimHeight > 0) {
                int cTop = withAlpha(ambientColor, 72);
                int cMid = withAlpha(ambientColor, 26);
                int cBot = withAlpha(ambientColor, 0);
                gradientPaint.setShader(
                        new LinearGradient(
                                0,
                                0,
                                0,
                                topScrimHeight,
                                new int[] {cTop, cMid, cBot},
                                new float[] {0f, 0.55f, 1f},
                                Shader.TileMode.CLAMP));
                canvas.drawRect(0, 0, w, topScrimHeight, gradientPaint);
                gradientPaint.setShader(null);
            }

            // 3. Progressive Ambient Readability Gradient starting at the movie title (bTop)
            int lockTop = Math.max(0, bTop - a.dp(8));
            gradientPaint.setShader(
                    new LinearGradient(
                            0,
                            lockTop,
                            0,
                            h,
                            new int[] {
                                withAlpha(ambientColor, 0),
                                withAlpha(ambientColor, 148),
                                withAlpha(ambientColor, 226),
                                ambientColor,
                                ambientColor
                            },
                            new float[] {0f, 0.16f, 0.34f, 0.48f, 1f},
                            Shader.TileMode.CLAMP));
            canvas.drawRect(0, lockTop, w, h, gradientPaint);
            gradientPaint.setShader(null);

            // 4. Scroll Veil
            if (scrollProgress > 0.01f) {
                int veilAlpha = Math.round(scrollProgress * 98f);
                canvas.drawColor(withAlpha(ambientColor, veilAlpha));
            }
        }

        private static int withAlpha(int rgb, int alpha) {
            return (Math.max(0, Math.min(255, alpha)) << 24) | (rgb & 0x00ffffff);
        }
    }

    /**
     * Hidden ImageView hook passed to `a.poster(url, proxyImage, true)` so whenever MainActivity's
     * artwork loader finishes decoding the poster Bitmap, it feeds `PortraitBackdropView`.
     */
    static final class PosterHookImageView extends ImageView {
        private final PortraitBackdropView target;
        private final Runnable onLoaded;
        final int targetW;
        final int targetH;
        private Bitmap lockedHd;

        PosterHookImageView(MainActivity a, PortraitBackdropView target, Runnable onLoaded) {
            super(a);
            this.target = target;
            this.onLoaded = onLoaded;
            setScaleType(ScaleType.CENTER_CROP);
            this.targetW = Math.max(1080, a.windowWidth());
            this.targetH = Math.max(1620, Math.round(targetW * 1.5f));
            setLayoutParams(new FrameLayout.LayoutParams(targetW, targetH));
            layout(0, 0, targetW, targetH);
        }

        void setHdBitmap(Bitmap hdBmp) {
            if (hdBmp == null || hdBmp.isRecycled()) return;
            this.lockedHd = hdBmp;
            super.setImageBitmap(hdBmp);
            target.setPosterBitmap(hdBmp, onLoaded);
        }

        void resetHdLock() {
            this.lockedHd = null;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            if (lockedHd != null && !lockedHd.isRecycled() && bm != lockedHd) {
                return;
            }
            super.setImageBitmap(bm);
            target.setPosterBitmap(bm, onLoaded);
        }
    }

    static void refreshEpisodeStillBitmaps(View v, Bitmap hdBmp) {
        if (v == null || hdBmp == null || hdBmp.isRecycled()) return;
        if (v instanceof EpisodeStillCropView) {
            ((EpisodeStillCropView) v).setImageBitmap(hdBmp);
            return;
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                refreshEpisodeStillBitmaps(vg.getChildAt(i), hdBmp);
            }
        }
    }

    /**
     * 16:9 Episode Still ImageView that crops a subtle per-episode camera pan from the series
     * poster so each episode card in the horizontal strip has a rich cinematic 16:9 frame.
     */
    static final class EpisodeStillCropView extends ImageView {
        private final int epIndex;
        private final Matrix cropMatrix = new Matrix();

        EpisodeStillCropView(MainActivity a, int epIndex) {
            super(a);
            this.epIndex = epIndex;
            setScaleType(ScaleType.MATRIX);
        }

        @Override
        protected boolean setFrame(int l, int t, int r, int b) {
            boolean changed = super.setFrame(l, t, r, b);
            updateCropMatrix(r - l, b - t);
            return changed;
        }

        @Override
        public void setImageBitmap(Bitmap bm) {
            super.setImageBitmap(bm);
            updateCropMatrix(getWidth(), getHeight());
        }

        private void updateCropMatrix(int vw, int vh) {
            if (getDrawable() == null || vw <= 0 || vh <= 0) return;
            int dw = getDrawable().getIntrinsicWidth();
            int dh = getDrawable().getIntrinsicHeight();
            if (dw <= 0 || dh <= 0) return;
            cropMatrix.reset();
            float baseScale = Math.max((float) vw / dw, (float) vh / dh);
            float zoom = 1.04f + (epIndex % 4) * 0.03f;
            float scale = baseScale * zoom;
            float[] yAnchors = {0.22f, 0.36f, 0.50f, 0.30f, 0.44f};
            float[] xAnchors = {0.50f, 0.38f, 0.62f, 0.45f, 0.55f};
            float ax = xAnchors[epIndex % xAnchors.length];
            float ay = yAnchors[epIndex % yAnchors.length];
            float dx = (vw - dw * scale) * ax;
            float dy = (vh - dh * scale) * ay;
            cropMatrix.setScale(scale, scale);
            cropMatrix.postTranslate(dx, dy);
            setImageMatrix(cropMatrix);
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

    private static String normalizeBaseKey(String s) {
        if (s == null) return "";
        return s.toLowerCase(Locale.ROOT)
                .replaceAll("[\\s·:：\\-—_（）()【】\\[\\]《》〈〉\"“”'’!！?？,，.。]", "")
                .trim();
    }

    static void populateRelatedSeasons(
            final MainActivity a,
            final Cms.Site site,
            final Cms.Video currentVideo,
            final LinearLayout episodePanel,
            final int currentLineIdx,
            final int currentPageIdx,
            final WatchHistory.Entry remembered,
            final Map<Integer, Cms.Video> bySeason,
            final Map<Integer, String> labels) {
        if (site == null || !site.supported()) return;
        final SeasonMeta curMeta = parseSeasonMeta(currentVideo.title);
        if (!curMeta.explicit) return;
        final String baseKey = normalizeBaseKey(curMeta.baseTitle);
        if (baseKey.isEmpty()) return;
        final boolean curIsComic = SearchVariants.isComicOrShortDrama(currentVideo);
        final int ticket = a.generation;
        a.submitPage(
                () -> {
                    try {
                        List<Cms.Video> found =
                                Cms.listing(
                                                SourceController.engine(a, site)
                                                        .search(curMeta.baseTitle, 1))
                                        .videos;
                        if (found == null || found.isEmpty()) return;
                        boolean added = false;
                        for (Cms.Video cand : found) {
                            if (cand == null || cand.title == null) continue;
                            if (SearchVariants.isComicOrShortDrama(cand) != curIsComic) continue;
                            SeasonMeta candMeta = parseSeasonMeta(cand.title);
                            if (!baseKey.equals(normalizeBaseKey(candMeta.baseTitle))) continue;
                            if (!curMeta.explicit
                                    && !candMeta.explicit
                                    && !Objects.equals(cand.id, currentVideo.id)) {
                                continue;
                            }
                            if (!bySeason.containsKey(candMeta.seasonNumber)) {
                                bySeason.put(candMeta.seasonNumber, cand);
                                labels.put(candMeta.seasonNumber, candMeta.seasonLabel);
                                added = true;
                            }
                        }
                        if (!added || bySeason.size() < 2) return;
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()
                                            || a.isDestroyed()
                                            || ticket != a.generation) return;
                                    renderMobileEpisodes(
                                            a,
                                            site,
                                            currentVideo,
                                            currentLineIdx,
                                            currentPageIdx,
                                            episodePanel,
                                            remembered,
                                            bySeason,
                                            labels);
                                });
                    } catch (Exception ignored) {
                    }
                });
    }
}
