package com.pilipala.marcomovie;

import android.graphics.*;
import android.util.LruCache;
import android.view.*;
import android.widget.*;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Immersive full-bleed TV hero backdrop & poster engine.
 *
 * <p>Combines:
 *
 * <ul>
 *   <li>Strictly verified 16:9 HD horizontal poster / official still resolution (Douban Rexxar
 *       official subject stills and Bilibili PGC horizontal covers verified against exact title,
 *       release year, and cast/director) so TV backgrounds use genuine widescreen HD artwork with
 *       zero poster mismatch.
 *   <li>Non-stretched vertical poster fallback (scaled strictly by height with feathered side edges
 *       over an ambient color aura) when only a vertical poster is available.
 *   <li>Mobile-style progressive lower frosted-glass blur, dynamic ambient color extraction, and
 *       scroll-driven blur/veil transition.
 * </ul>
 */
public final class ImmersivePoster extends FrameLayout {
    interface AmbientListener {
        void onAmbientChanged(int color);
    }

    static final class Ratings {
        final double douban;
        final int rtPercent;
        final long fetchedAtMs;

        Ratings(double douban, int rtPercent, long fetchedAtMs) {
            this.douban = douban;
            this.rtPercent = rtPercent;
            this.fetchedAtMs = fetchedAtMs;
        }
    }

    public static final class CastMember {
        final String name;
        final String role;
        final String avatarUrl;
        final boolean director;

        CastMember(String name, String role, String avatarUrl, boolean director) {
            this.name = name == null ? "" : name.trim();
            this.role = role == null ? "" : role.trim();
            this.avatarUrl = avatarUrl == null ? "" : avatarUrl.trim();
            this.director = director;
        }
    }

    public static final class SubjectDetails {
        final String year;
        final String countries;
        final int episodesCount;
        final int seasonsCount;
        final String duration;
        final String genres;
        final String intro;
        final String posterUrl;
        final double doubanScore;
        final int rtPercent;
        final java.util.List<CastMember> cast;
        final long fetchedAtMs;
        final String originalTitle;

        SubjectDetails(
                String year,
                String countries,
                int episodesCount,
                String duration,
                String genres,
                String intro,
                String posterUrl,
                double doubanScore,
                int rtPercent,
                java.util.List<CastMember> cast,
                long fetchedAtMs) {
            this(
                    year,
                    countries,
                    episodesCount,
                    0,
                    duration,
                    genres,
                    intro,
                    posterUrl,
                    doubanScore,
                    rtPercent,
                    cast,
                    fetchedAtMs,
                    "");
        }

        SubjectDetails(
                String year,
                String countries,
                int episodesCount,
                int seasonsCount,
                String duration,
                String genres,
                String intro,
                String posterUrl,
                double doubanScore,
                int rtPercent,
                java.util.List<CastMember> cast,
                long fetchedAtMs) {
            this(
                    year,
                    countries,
                    episodesCount,
                    seasonsCount,
                    duration,
                    genres,
                    intro,
                    posterUrl,
                    doubanScore,
                    rtPercent,
                    cast,
                    fetchedAtMs,
                    "");
        }

        SubjectDetails(
                String year,
                String countries,
                int episodesCount,
                int seasonsCount,
                String duration,
                String genres,
                String intro,
                String posterUrl,
                double doubanScore,
                int rtPercent,
                java.util.List<CastMember> cast,
                long fetchedAtMs,
                String originalTitle) {
            this.year = year == null ? "" : year.trim();
            this.countries = countries == null ? "" : countries.trim();
            this.episodesCount = Math.max(0, episodesCount);
            this.seasonsCount = Math.max(0, seasonsCount);
            this.duration = duration == null ? "" : duration.trim();
            this.genres = genres == null ? "" : genres.trim();
            this.intro = intro == null ? "" : intro.trim();
            this.posterUrl = posterUrl == null ? "" : posterUrl.trim();
            this.doubanScore = doubanScore;
            this.rtPercent = rtPercent;
            this.cast =
                    cast == null
                            ? java.util.Collections.emptyList()
                            : java.util.Collections.unmodifiableList(
                                    new java.util.ArrayList<>(cast));
            this.fetchedAtMs = fetchedAtMs;
            this.originalTitle = originalTitle == null ? "" : originalTitle.trim();
        }
    }

    static final int WIDE_MEM_CACHE_MAX_BYTES = 10 * 1024 * 1024;
    static final int PORTRAIT_HD_MEM_CACHE_MAX_BYTES = 8 * 1024 * 1024;
    static final int MAX_DISK_IMAGE_BYTES = 8 * 1024 * 1024;

    public static final class ArtworkBundle {
        final String backdropUrl;
        final String logoUrl;
        final int leftColor;
        final int rightColor;
        final long resolvedAtMs;
        final String sourceTag;

        ArtworkBundle(
                String backdropUrl,
                String logoUrl,
                int leftColor,
                int rightColor,
                long resolvedAtMs) {
            this(backdropUrl, logoUrl, leftColor, rightColor, resolvedAtMs, "");
        }

        ArtworkBundle(
                String backdropUrl,
                String logoUrl,
                int leftColor,
                int rightColor,
                long resolvedAtMs,
                String sourceTag) {
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.leftColor = leftColor;
            this.rightColor = rightColor;
            this.resolvedAtMs = resolvedAtMs;
            this.sourceTag = sourceTag == null ? "" : sourceTag.trim();
        }

        boolean isTmdbAuthoritative() {
            return sourceTag.startsWith("tmdb:");
        }
    }

    private static LruCache<String, Bitmap> newByteBoundedBitmapCache(int maxBytes) {
        return new LruCache<String, Bitmap>(maxBytes) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                if (value == null || value.isRecycled()) return 1;
                return Math.max(1, value.getByteCount());
            }
        };
    }

    static final LruCache<String, Bitmap> WIDE_MEM_CACHE =
            newByteBoundedBitmapCache(WIDE_MEM_CACHE_MAX_BYTES);
    static final LruCache<String, Bitmap> PORTRAIT_HD_MEM_CACHE =
            newByteBoundedBitmapCache(PORTRAIT_HD_MEM_CACHE_MAX_BYTES);
    static final LruCache<String, ArtworkBundle> ARTWORK_BUNDLE_CACHE = new LruCache<>(128);
    static final java.util.concurrent.ConcurrentHashMap<String, ArtworkBundle>
            ARTWORK_BUNDLE_PERSIST_MAP = new java.util.concurrent.ConcurrentHashMap<>();
    static final String ARTWORK_BUNDLE_FILE = "tv_artwork_bundle_v1.json";
    static final long ARTWORK_BUNDLE_TTL_MS = 7L * 24L * 3600L * 1000L;
    static final long ARTWORK_BUNDLE_FALLBACK_TTL_MS = 6L * 3600L * 1000L;
    static volatile File bundlePersistDir;
    static final java.util.concurrent.atomic.AtomicBoolean bundlePersistScheduled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    static final java.util.concurrent.ConcurrentHashMap<String, Boolean> WIDE_DISK_INDEX =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean wideDiskIndexReady = false;
    private static final java.util.concurrent.atomic.AtomicBoolean wideDiskIndexScheduled =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    static final SingleFlight<ResolvedWideResult> ARTWORK_RACE_FLIGHT = new SingleFlight<>();
    static volatile boolean lowRamBudget = false;
    static volatile boolean lowRamDecodeBudget = false;

    static void putArtworkBundle(
            String key, ArtworkBundle bundle, android.content.Context ctx, boolean persist) {
        KinoImmersiveArtworkCacheStore.putArtworkBundle(key, bundle, ctx, persist);
    }

    static void deletePersistedBundleFile(File dir) {
        KinoImmersiveArtworkCacheStore.deletePersistedBundleFile(dir);
    }

    static String encodeArtworkBundlesJson(java.util.Map<String, ArtworkBundle> snapshot) {
        return KinoDetailMatchingPolicy.encodeArtworkBundlesJson(snapshot);
    }

    static java.util.Map<String, ArtworkBundle> parseArtworkBundlesJson(String raw, long nowMs) {
        return KinoDetailMatchingPolicy.parseArtworkBundlesJson(
                raw, nowMs, ARTWORK_BUNDLE_TTL_MS, ARTWORK_BUNDLE_FALLBACK_TTL_MS);
    }

    static void loadPersistedBundles(File cacheDir) {
        KinoImmersiveArtworkCacheStore.loadPersistedBundles(cacheDir);
    }

    static void schedulePersistBundles(android.content.Context ctx) {
        KinoImmersiveArtworkCacheStore.schedulePersistBundles(ctx);
    }

    static void clearBundleCache() {
        KinoImmersiveArtworkCacheStore.clearBundleCache();
    }

    static void clearArtworkCaches() {
        KinoImmersiveArtworkCacheStore.clearArtworkCaches();
    }

    static void mergeResolvedLogoIntoBundle(String cleanTitle, String cleanYear, String logoUrl) {
        KinoImmersiveArtworkCacheStore.mergeResolvedLogoIntoBundle(cleanTitle, cleanYear, logoUrl);
    }

    static void evictWideArtworkCache(
            android.content.Context context, String title, String year, String matchedTitle) {
        KinoImmersiveArtworkCacheStore.evictWideArtworkCache(context, title, year, matchedTitle);
    }

    static boolean isLowRamArtworkBudget(int memoryClassMb) {
        return KinoDetailMatchingPolicy.isLowRamArtworkBudget(memoryClassMb);
    }

    /**
     * API 23 (Android 6.0.1) low-RAM Mali-450 TV GPUs (e.g., MiTV OS 1.3.130) crash RenderThread or
     * hit EGL_OUT_OF_MEMORY on nested 1080p {@code Canvas.saveLayer} + {@code DST_IN} offscreen FBO
     * allocations during detail-card navigation. Use direct clipped canvas + ambient gradient
     * feathering instead.
     */
    static boolean useLightweightBackdropDraw(int sdkInt, boolean reducedMotion) {
        return KinoDetailMatchingPolicy.useLightweightBackdropDraw(sdkInt, reducedMotion);
    }

    static boolean useLightweightBackdropDraw(
            int sdkInt, boolean reducedMotion, boolean tvOrLowRam) {
        return useLightweightBackdropDraw(sdkInt, reducedMotion) || tvOrLowRam;
    }

    static void applyMemoryBudget(int memoryClassMb) {
        KinoImmersiveArtworkCacheStore.applyMemoryBudget(memoryClassMb);
    }

    static void trimMemory(int level) {
        KinoImmersiveArtworkCacheStore.trimMemory(level);
    }


    static final java.util.concurrent.ExecutorService HERO_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.heroPool();
    static volatile java.util.concurrent.Future<?> activeHeroFuture;
    static final java.util.concurrent.ExecutorService HD_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.hdBackdropPool();
    static final java.util.concurrent.ExecutorService PREWARM_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.heroPrewarmPool();
    private static final java.util.concurrent.ExecutorService RACE_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.raceProbePool();
    static final java.util.concurrent.ExecutorService SUB_PROBE_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.subProbePool();
    static final java.util.concurrent.ExecutorService RATING_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.ratingPool();
    private static volatile boolean legacyCachePurged = false;

    static void ensureArtworkPoolCapacity(java.util.concurrent.ExecutorService pool) {
        ImageLoader.ensureArtworkPoolCapacity(pool);
    }


    final MainActivity a;
    final Art image;
    final Backdrop backdrop;
    boolean immersiveMode = true;
    int revision;
    int hdRevision;
    String currentAddress = "";
    String currentBackdrop = "";
    String currentTitle = "";
    String currentYear = "";
    String currentActor = "";
    String currentDirector = "";
    String currentSiteKey = "";
    String currentVideoId = "";
    private Cms.Video sourceVideo;

    void setSourceVideo(Cms.Video video) {
        this.sourceVideo = video;
        if (video != null) {
            if (video.id != null && !video.id.trim().isEmpty()) {
                this.currentVideoId = video.id.trim();
            }
            String dbId = extractDirectDoubanId(video);
            if (!dbId.isEmpty()) this.currentDoubanId = dbId;
        }
    }
    boolean currentLikelyTv = false;
    java.util.List<String> currentAltTitles = java.util.Collections.emptyList();
    AmbientListener onAmbientChanged;
    LogoListener onLogoResolved;

    private String currentDoubanId = "";
    private volatile String currentBackdropSourceTag = "";

    void setVideoIdentity(String siteKey, Cms.Video video) {
        String videoId = video.id;
        currentDoubanId = extractDirectDoubanId(video);
        this.currentSiteKey = siteKey == null ? "" : siteKey.trim();
        this.currentVideoId = videoId == null ? "" : videoId.trim();
    }

    void setKnownBackdropUrl(String backdropUrl) {
        this.currentBackdrop = backdropUrl == null ? "" : backdropUrl.trim();
    }

    void setArtworkAltTitles(java.util.List<String> altTitles) {
        if (altTitles == null || altTitles.isEmpty()) {
            this.currentAltTitles = java.util.Collections.emptyList();
            return;
        }
        java.util.List<String> copy = new java.util.ArrayList<>();
        for (String s : altTitles) {
            if (s != null && !s.trim().isEmpty()) {
                copy.add(s.trim());
            }
        }
        this.currentAltTitles =
                copy.isEmpty()
                        ? java.util.Collections.emptyList()
                        : java.util.Collections.unmodifiableList(copy);
    }

    ImmersivePoster(MainActivity host, String tag) {
        super(host);
        a = host;
        setTag(tag);
        setFocusable(false);
        setClickable(false);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        backdrop = new Backdrop();
        TextView placeholder = a.text("暂无封面", 14, MainActivity.MUTED);
        placeholder.setGravity(Gravity.CENTER);
        addView(placeholder, new LayoutParams(-1, -1));
        image = new Art();
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        addView(image, new LayoutParams(-1, -1));
        purgeLegacyMismatchedCacheAsync();
    }

    static void prewarmDiskIndexAsync(android.content.Context context) {
        if (context == null || wideDiskIndexReady) return;
        if (!wideDiskIndexScheduled.compareAndSet(false, true)) return;
        final android.content.Context appCtx = context.getApplicationContext();
        HD_POOL.execute(
                () -> {
                    try {
                        // Warm system CJK serif typeface off the main UI thread
                        TvArtisticTitleView.resolveArtisticTypeface();
                        File dir = appCtx.getCacheDir();
                        loadPersistedBundles(dir);
                        File[] files = dir == null ? null : dir.listFiles();
                        if (files == null) {
                            wideDiskIndexReady = true;
                            return;
                        }
                        for (File f : files) {
                            String name = f.getName();
                            if (name.startsWith("tv_wide_v1_")
                                    || name.startsWith("tv_wide_v2_")
                                    || name.startsWith("tv_wide_v3_")
                                    || name.startsWith("tv_wide_v4_")
                                    || name.startsWith("tv_wide_v5_")
                                    || name.startsWith("tv_wide_v6_")) {
                                f.delete();
                            } else if (name.startsWith("tv_wide_v7_")
                                    && name.endsWith(".img")
                                    && f.isFile()
                                    && f.length() > 8192L) {
                                WIDE_DISK_INDEX.put(name, Boolean.TRUE);
                            }
                        }
                        wideDiskIndexReady = true;
                    } catch (Exception ignored) {
                    }
                });
    }

    private void purgeLegacyMismatchedCacheAsync() {
        if (legacyCachePurged) return;
        legacyCachePurged = true;
        prewarmDiskIndexAsync(a);
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (immersiveMode) {
            // In immersive TV mode, the full-bleed Backdrop view renders the hero artwork.
            // Keep this view's bounds for layout/decode policies without drawing a boxed card.
            return;
        }
        super.dispatchDraw(canvas);
    }

    void load(String address) {
        load(address, currentTitle, currentYear, currentActor, currentDirector, false);
    }

    void load(String address, String title) {
        load(address, title, currentYear, currentActor, currentDirector, false);
    }

    void load(
            String address,
            String title,
            String year,
            String actor,
            String director,
            boolean resolveWide) {
        load(address, title, year, actor, director, resolveWide, false);
    }

    void load(
            String address,
            String title,
            String year,
            String actor,
            String director,
            boolean resolveWide,
            boolean likelyTvSeries) {
        String nextAddress = address == null ? "" : address.trim();
        String nextTitle = title == null ? "" : title.trim();
        boolean titleChanged = !nextTitle.isEmpty() && !Objects.equals(nextTitle, currentTitle);
        if (titleChanged
                || (backdrop.wideBitmap == null
                        && !nextAddress.isEmpty()
                        && !Objects.equals(nextAddress, currentAddress))) {
            backdrop.wideBitmap = null;
            backdrop.wideBlurredBitmap = null;
            currentBackdropSourceTag = "";
            backdrop.invalidate();
        }
        currentAddress = nextAddress;
        if (!nextTitle.isEmpty()) currentTitle = nextTitle;
        if (year != null && !year.trim().isEmpty()) currentYear = extractFourDigitYear(year);
        if (actor != null && !actor.trim().isEmpty()) currentActor = actor.trim();
        if (director != null && !director.trim().isEmpty()) currentDirector = director.trim();
        currentLikelyTv = likelyTvSeries;

        a.poster(currentAddress, image, true);
        if (resolveWide && !currentTitle.isEmpty()) {
            resolveHdBackdrop(
                    currentTitle,
                    currentYear,
                    currentActor,
                    currentDirector,
                    currentAddress,
                    likelyTvSeries,
                    currentAltTitles);
        }
    }

    /**
     * Retries artwork / ClearLogo resolution ONLY when genuinely new metadata arrives (e.g. a
     * 4-digit year, multi-episode series signal, Douban original title, or English release
     * filename) without cancelling an already-running identical fetch or wiping a loaded backdrop.
     */
    void retryArtworkWithEnrichedMeta(
            Cms.Video video, SubjectDetails officialDetails, boolean needsLogo) {
        if (video == null || currentTitle.isEmpty()) return;
        String nextYear = extractFourDigitYear(video.year);
        if (nextYear.isEmpty() && officialDetails != null) {
            nextYear = extractFourDigitYear(officialDetails.year);
        }
        boolean nextLikelyTv =
                currentLikelyTv
                        || likelySeries(video)
                        || (officialDetails != null && officialDetails.episodesCount > 1);
        java.util.List<String> nextAlts = collectArtworkAltTitles(video, officialDetails);
        boolean yearImproved = !nextYear.isEmpty() && !nextYear.equals(currentYear);
        String subjectId = extractDirectDoubanId(video);
        boolean subjectImproved = !subjectId.isEmpty() && !subjectId.equals(currentDoubanId);
        if (subjectImproved) currentDoubanId = subjectId;
        boolean tvImproved = nextLikelyTv && !currentLikelyTv;
        boolean altsImproved = false;
        if (!nextAlts.isEmpty()) {
            java.util.Set<String> existing = new java.util.LinkedHashSet<>(currentAltTitles);
            for (String alt : nextAlts) {
                if (!existing.contains(alt)) {
                    altsImproved = true;
                    break;
                }
            }
        }
        if (yearImproved) currentYear = nextYear;
        if (tvImproved) currentLikelyTv = true;
        if (altsImproved) setArtworkAltTitles(nextAlts);

        boolean needsBackdrop = backdrop.wideBitmap == null || backdrop.wideBitmap.isRecycled();
        if (!needsBackdrop && !needsLogo) return;
        if (!yearImproved && !tvImproved && !altsImproved && !subjectImproved) return;

        if (needsBackdrop) {
            resolveHdBackdrop(
                    currentTitle,
                    currentYear,
                    video.actor != null && !video.actor.trim().isEmpty()
                            ? video.actor.trim()
                            : currentActor,
                    video.director != null && !video.director.trim().isEmpty()
                            ? video.director.trim()
                            : currentDirector,
                    currentAddress,
                    currentLikelyTv,
                    currentAltTitles);
        } else if (needsLogo && onLogoResolved != null) {
            String cleanTitle = normalizeTitleForBackdrop(currentTitle);
            if (!cleanTitle.isEmpty()) {
                final Cms.Video stub = new Cms.Video();
                stub.id = currentVideoId;
                stub.doubanId = currentDoubanId;
                stub.title = currentTitle;
                stub.year = currentYear;
                stub.poster = currentAddress;
                stub.backdrop = currentBackdrop;
                stub.tag = (video.tag != null && !video.tag.trim().isEmpty())
                        ? video.tag : (currentLikelyTv ? "剧集" : "电影");
                stub.genre = video.genre;
                stub.area = video.area;
                stub.remarks = video.remarks;
                if (video.lines != null) stub.lines.addAll(video.lines);
                launchAsyncClearLogoBackfill(
                        a,
                        stub,
                        currentSiteKey,
                        cleanTitle,
                        currentYear,
                        currentLikelyTv,
                        a.generation,
                        null,
                        hdRevision,
                        null,
                        onLogoResolved,
                        this,
                        currentAltTitles);
            }
        }
    }

    static void invalidateCachedBackdrop(android.content.Context ctx, String rawTitle, String rawYear) {
        String cleanTitle = normalizeTitleForBackdrop(rawTitle);
        if (cleanTitle.isEmpty()) return;
        String cleanYear = extractFourDigitYear(rawYear);
        String[] keys =
                cleanYear.isEmpty()
                        ? new String[] {wideCacheKey(cleanTitle, "")}
                        : new String[] {
                            wideCacheKey(cleanTitle, cleanYear), wideCacheKey(cleanTitle, "")
                        };
        for (String key : keys) {
            WIDE_MEM_CACHE.remove(key);
            ARTWORK_BUNDLE_CACHE.remove(key);
            String fn = wideDiskFileName(key);
            WIDE_DISK_INDEX.remove(fn);
            if (ctx != null) {
                try {
                    File f = new File(ctx.getCacheDir(), fn);
                    if (f.isFile()) f.delete();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    void reloadBackdrop(
            String address,
            String title,
            String year,
            String actor,
            String director,
            boolean likelyTvSeries) {
        invalidateCachedBackdrop(a, title, year);
        backdrop.wideBitmap = null;
        backdrop.wideBlurredBitmap = null;
        currentBackdropSourceTag = "";
        backdrop.invalidate();
        load(address, title, year, actor, director, true, likelyTvSeries);
    }

    void soften(Bitmap bitmap) {
        final int token = ++revision;
        final int generation = a.generation;
        if (bitmap == null) {
            backdrop.rawBitmap = null;
            backdrop.bitmap = null;
            backdrop.invalidate();
            return;
        }
        backdrop.rawBitmap = bitmap;
        backdrop.invalidate();
        HD_POOL.execute(
                () -> {
                    try {
                        if (bitmap.isRecycled()) return;
                        final int extractedAmbient =
                                MobileDetailScreen.extractAmbientColor(bitmap, 0xff090c14);
                        Bitmap blurred = createSoftenedBitmap(bitmap, 72, 108, 3, 3);
                        a.ui.post(
                                () -> {
                                    if (token != revision
                                            || generation != a.generation
                                            || a.isFinishing()) {
                                        return;
                                    }
                                    backdrop.rawBitmap = bitmap;
                                    backdrop.bitmap = blurred;
                                    if (backdrop.wideBitmap == null) {
                                        backdrop.ambientColor = extractedAmbient;
                                        if (onAmbientChanged != null) {
                                            onAmbientChanged.onAmbientChanged(extractedAmbient);
                                        }
                                    }
                                    backdrop.invalidate();
                                });
                    } catch (Throwable ignored) {
                    }
                });
    }

    private static Bitmap createSoftenedBitmap(
            Bitmap source, int targetW, int targetH, int passes, int radius) {
        if (source == null || source.isRecycled()) return null;
        // Never alter or recycle the shared image-cache bitmap.
        Bitmap small = Bitmap.createScaledBitmap(source, targetW, targetH, true);
        int[] src = new int[targetW * targetH];
        small.getPixels(src, 0, targetW, 0, 0, targetW, targetH);
        if (small != source) small.recycle();
        int[] tmp = new int[src.length];
        int window = radius * 2 + 1;
        for (int pass = 0; pass < passes; pass++) {
            // Fast separable 1D horizontal blur
            for (int y = 0; y < targetH; y++) {
                int row = y * targetW;
                int rSum = 0, gSum = 0, bSum = 0;
                for (int dx = -radius; dx <= radius; dx++) {
                    int c = src[row + Math.max(0, Math.min(targetW - 1, dx))];
                    rSum += (c >> 16) & 0xff;
                    gSum += (c >> 8) & 0xff;
                    bSum += c & 0xff;
                }
                for (int x = 0; x < targetW; x++) {
                    tmp[row + x] =
                            0xff000000
                                    | ((rSum / window) << 16)
                                    | ((gSum / window) << 8)
                                    | (bSum / window);
                    int addX = Math.min(targetW - 1, x + radius + 1);
                    int subX = Math.max(0, x - radius);
                    int addC = src[row + addX];
                    int subC = src[row + subX];
                    rSum += ((addC >> 16) & 0xff) - ((subC >> 16) & 0xff);
                    gSum += ((addC >> 8) & 0xff) - ((subC >> 8) & 0xff);
                    bSum += (addC & 0xff) - (subC & 0xff);
                }
            }
            // Fast separable 1D vertical blur
            for (int x = 0; x < targetW; x++) {
                int rSum = 0, gSum = 0, bSum = 0;
                for (int dy = -radius; dy <= radius; dy++) {
                    int c = tmp[Math.max(0, Math.min(targetH - 1, dy)) * targetW + x];
                    rSum += (c >> 16) & 0xff;
                    gSum += (c >> 8) & 0xff;
                    bSum += c & 0xff;
                }
                for (int y = 0; y < targetH; y++) {
                    src[y * targetW + x] =
                            0xff000000
                                    | ((rSum / window) << 16)
                                    | ((gSum / window) << 8)
                                    | (bSum / window);
                    int addY = Math.min(targetH - 1, y + radius + 1);
                    int subY = Math.max(0, y - radius);
                    int addC = tmp[addY * targetW + x];
                    int subC = tmp[subY * targetW + x];
                    rSum += ((addC >> 16) & 0xff) - ((subC >> 16) & 0xff);
                    gSum += ((addC >> 8) & 0xff) - ((subC >> 8) & 0xff);
                    bSum += (addC & 0xff) - (subC & 0xff);
                }
            }
        }
        return Bitmap.createBitmap(src, targetW, targetH, Bitmap.Config.ARGB_8888);
    }

    static String extractFourDigitYear(String raw) {
        return KinoImmersiveTitleParser.extractFourDigitYear(raw);
    }

    static String normalizeTitleForBackdrop(String rawTitle) {
        return TvTitleNormalizer.normalizeTitleForBackdrop(rawTitle);
    }

    static String extractSequelPrefixBeforeSubtitle(String s) {
        return KinoImmersiveTitleParser.extractSequelPrefixBeforeSubtitle(s);
    }

    static String normalizeForStrictCompare(String s) {
        return KinoImmersiveTitleParser.normalizeForStrictCompare(s);
    }

    public interface HeroColorsCallback {
        void onHeroColors(int leftColor, int rightColor);
    }

    public interface LogoListener {
        void onLogoResolved(String logoUrl);
    }

    public interface HeroArtworkCallback extends HeroColorsCallback {
        default void onHeroLogo(String logoUrl) {}
    }

    static float computeHighKeyFactorFromLuma(double avgLuma) {
        return KinoImmersiveTitleParser.computeHighKeyFactorFromLuma(avgLuma);
    }

    static String extractDirectDoubanId(Cms.Video item) {
        return KinoImmersiveTitleParser.extractDirectDoubanId(item);
    }

    static String[] extractEmbyArtworkUrls(String posterUrl) {
        return KinoImmersiveTitleParser.extractEmbyArtworkUrls(posterUrl);
    }

    static String wideCacheKey(String cleanTitle, String cleanYear) {
        return (cleanTitle + "#" + cleanYear).toLowerCase(Locale.ROOT);
    }

    static String wideDiskFileName(String cacheKey) {
        return "tv_wide_v7_" + Integer.toHexString(cacheKey.hashCode()) + ".img";
    }

    private static final java.util.concurrent.ExecutorService CURATED_PORTRAIT_POOL =
            com.poixtig.kino.core.KinoArtworkRuntime.curatedPortraitPool();

    static void loadCuratedPortrait(
            MainActivity a, Cms.Video item, ImageView target, int generation) {
        String title = normalizeTitleForBackdrop(item.title);
        if (title.isEmpty()) return;
        String year = extractFourDigitYear(item.year);
        CURATED_PORTRAIT_POOL.execute(
                () -> {
                    if (generation != a.generation || a.isFinishing() || a.privateMode) return;
                    String poster = TmdbArtwork.findPortrait(a, title, year, likelySeries(item));
                    if (poster.isEmpty()) {
                        for (ImmersiveMetadataScraper.DoubanCandidate candidate : ImmersiveMetadataScraper.findVerifiedDoubanSubjects(title, year)) {
                            if (candidate.imgUrl.isEmpty()) continue;
                            poster = candidate.imgUrl;
                            break;
                        }
                    }
                    if (poster.isEmpty()) return;
                    String address = poster;
                    a.ui.post(
                            () -> {
                                if (generation != a.generation
                                        || !target.isAttachedToWindow()
                                        || target.getDrawable() != null) return;
                                ImageLoader.loadPosterBitmap(
                                        a,
                                        address,
                                        target.getWidth(),
                                        target.getHeight(),
                                        generation,
                                        0,
                                        target,
                                        bitmap -> {
                                            if (generation == a.generation
                                                    && target.isAttachedToWindow()
                                                    && target.getDrawable() == null)
                                                target.setImageBitmap(bitmap);
                                        });
                            });
                });
    }

    static boolean likelySeries(Cms.Video item) {
        return KinoImmersiveTitleParser.likelySeries(item);
    }

    static String extractEnglishTitleFromVideo(Cms.Video v) {
        return KinoImmersiveTitleParser.extractEnglishTitleFromVideo(v);
    }

    static String extractEnglishTitleFromFilename(String rawName) {
        return KinoImmersiveTitleParser.extractEnglishTitleFromFilename(rawName);
    }

    static java.util.List<String> collectArtworkAltTitles(Cms.Video v, SubjectDetails details) {
        return KinoImmersiveTitleParser.collectArtworkAltTitles(v, details);
    }

    static boolean hasWideBackdropInCache(Cms.Video item) {
        if (item == null || item.title == null) return false;
        String cleanTitle = normalizeTitleForBackdrop(item.title);
        if (cleanTitle.isEmpty()) return false;
        String cleanYear = extractFourDigitYear(item.year);
        String cacheKey = wideCacheKey(cleanTitle, cleanYear);
        Bitmap cached = WIDE_MEM_CACHE.get(cacheKey);
        if ((cached == null || cached.isRecycled()) && !cleanYear.isEmpty()) {
            cached = WIDE_MEM_CACHE.get(wideCacheKey(cleanTitle, ""));
        }
        return cached != null && !cached.isRecycled();
    }


    static ArtworkBundle peekResolvedArtwork(android.content.Context context, Cms.Video item) {
        return peekResolvedArtwork(context, "", item);
    }

    static ArtworkBundle peekMemoryArtwork(Cms.Video item) {
        if (item == null || item.title == null) return null;
        String title = normalizeTitleForBackdrop(item.title);
        return cachedArtworkBundle(title, extractFourDigitYear(item.year));
    }

    private static ArtworkBundle cachedArtworkBundle(String title, String year) {
        ArtworkBundle bundle = ARTWORK_BUNDLE_CACHE.get(wideCacheKey(title, year));
        if (bundle != null || year.isEmpty()) return bundle;
        ArtworkBundle yearless = ARTWORK_BUNDLE_CACHE.get(wideCacheKey(title, ""));
        if (yearless == null || yearless.backdropUrl.isEmpty()) return null;
        // A remake can share the source title and have a different mainland release name.
        return new ArtworkBundle(
                yearless.backdropUrl,
                "",
                yearless.leftColor,
                yearless.rightColor,
                yearless.resolvedAtMs);
    }

    static ArtworkBundle peekResolvedArtwork(
            android.content.Context context, String siteKey, Cms.Video item) {
        if (item == null || item.title == null) return null;
        String cleanTitle = normalizeTitleForBackdrop(item.title);
        if (cleanTitle.isEmpty()) return null;
        String cleanYear = extractFourDigitYear(item.year);
        String key = wideCacheKey(cleanTitle, cleanYear);
        ArtworkBundle bundle = cachedArtworkBundle(cleanTitle, cleanYear);
        if (context != null) {
            SeriesScrapeStore.OverrideRecord ov =
                    SeriesScrapeStore.load(context, siteKey, item.id, item.title, item.year);
            if (ov != null && (!ov.backdropUrl.isEmpty() || !ov.logoUrl.isEmpty())) {
                String effBackdrop =
                        !ov.backdropUrl.isEmpty()
                                ? ov.backdropUrl
                                : (bundle != null ? bundle.backdropUrl : "");
                String effLogo =
                        !ov.logoUrl.isEmpty() ? ov.logoUrl : (bundle != null ? bundle.logoUrl : "");
                if (bundle == null
                        || !effBackdrop.equals(bundle.backdropUrl)
                        || !effLogo.equals(bundle.logoUrl)) {
                    int left =
                            bundle != null && bundle.leftColor != 0
                                    ? bundle.leftColor
                                    : MobileDetailScreen.defaultAmbientForTitle(item.title);
                    int right = bundle != null && bundle.rightColor != 0 ? bundle.rightColor : left;
                    bundle =
                            new ArtworkBundle(
                                    effBackdrop, effLogo, left, right, System.currentTimeMillis());
                    ARTWORK_BUNDLE_CACHE.put(key, bundle);
                }
            }
        }
        if (bundle == null || bundle.logoUrl.isEmpty()) {
            String cachedLogo =
                    TvClearLogoResolver.peekCachedLogoUrl(context, cleanTitle, cleanYear);
            if (!cachedLogo.isEmpty()) {
                int left =
                        bundle != null && bundle.leftColor != 0
                                ? bundle.leftColor
                                : MobileDetailScreen.defaultAmbientForTitle(item.title);
                int right = bundle != null && bundle.rightColor != 0 ? bundle.rightColor : left;
                String bd = bundle != null ? bundle.backdropUrl : "";
                bundle = new ArtworkBundle(bd, cachedLogo, left, right, System.currentTimeMillis());
                ARTWORK_BUNDLE_CACHE.put(key, bundle);
            }
        }
        return bundle;
    }

    static String peekResolvedLogoUrl(android.content.Context context, Cms.Video item) {
        return peekResolvedLogoUrl(context, "", item);
    }

    static String peekResolvedLogoUrl(
            android.content.Context context, String siteKey, Cms.Video item) {
        ArtworkBundle b = peekResolvedArtwork(context, siteKey, item);
        return b == null ? "" : b.logoUrl;
    }

    static void putResolvedArtworkBundle(
            String cleanTitle, String cleanYear, ArtworkBundle bundle) {
        if (cleanTitle == null || cleanTitle.trim().isEmpty() || bundle == null) return;
        ARTWORK_BUNDLE_CACHE.put(
                wideCacheKey(cleanTitle.trim(), extractFourDigitYear(cleanYear)), bundle);
    }

    static ArtworkBundle primePendingDetailArtwork(
            android.content.Context context, Cms.Video item) {
        if (context == null || item == null) return null;
        ArtworkBundle existing = peekResolvedArtwork(context, item);
        if (existing != null && (!existing.backdropUrl.isEmpty() || !existing.logoUrl.isEmpty())) {
            return existing;
        }
        String[] emby = extractEmbyArtworkUrls(item.poster);
        if (emby != null) {
            String cleanTitle = normalizeTitleForBackdrop(item.title);
            String cleanYear = extractFourDigitYear(item.year);
            if (!cleanTitle.isEmpty()) {
                int def = MobileDetailScreen.defaultAmbientForTitle(item.title);
                ArtworkBundle bundle =
                        new ArtworkBundle(emby[0], "", def, def, System.currentTimeMillis());
                putResolvedArtworkBundle(cleanTitle, cleanYear, bundle);
                return bundle;
            }
        }
        return existing;
    }

    static void prewarmOfficialLandscape(MainActivity a, Cms.Video item) {
        prewarmOfficialLandscape(a, item, 0, 0);
    }

    static void prewarmOfficialLandscape(
            MainActivity a, Cms.Video item, int viewWidthPx, int viewHeightPx) {
        prewarmArtworkAndLogo(a, item, viewWidthPx, viewHeightPx);
    }

    static void prewarmArtworkAndLogo(
            MainActivity a, Cms.Video item, int viewWidthPx, int viewHeightPx) {
        KinoImmersiveLandscapeLoader.prewarmArtworkAndLogo(a, item, viewWidthPx, viewHeightPx);
    }

    private static void launchAsyncClearLogoBackfill(
            final MainActivity a,
            final Cms.Video item,
            final String siteKey,
            final String cleanTitle,
            final String cleanYear,
            final boolean likelyTvSeries,
            final int generation,
            final int[] requestSeq,
            final int token,
            final HeroArtworkCallback heroCallback,
            final LogoListener directLogoListener,
            final ImmersivePoster detailOwner) {
        KinoImmersiveLandscapeLoader.launchAsyncClearLogoBackfill(
                a,
                item,
                siteKey,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                generation,
                requestSeq,
                token,
                heroCallback,
                directLogoListener,
                detailOwner,
                null);
    }

    private static void launchAsyncClearLogoBackfill(
            final MainActivity a,
            final Cms.Video item,
            final String siteKey,
            final String cleanTitle,
            final String cleanYear,
            final boolean likelyTvSeries,
            final int generation,
            final int[] requestSeq,
            final int token,
            final HeroArtworkCallback heroCallback,
            final LogoListener directLogoListener,
            final ImmersivePoster detailOwner,
            final java.util.List<String> altTitles) {
        KinoImmersiveLandscapeLoader.launchAsyncClearLogoBackfill(
                a,
                item,
                siteKey,
                cleanTitle,
                cleanYear,
                likelyTvSeries,
                generation,
                requestSeq,
                token,
                heroCallback,
                directLogoListener,
                detailOwner,
                altTitles);
    }

    static void loadOfficialLandscapeInto(
            MainActivity a,
            Cms.Video item,
            ImageView target,
            int[] requestSeq,
            int viewWidthPx,
            int viewHeightPx,
            HeroColorsCallback colorsCallback) {
        KinoImmersiveLandscapeLoader.loadOfficialLandscapeInto(
                a, item, target, requestSeq, viewWidthPx, viewHeightPx, colorsCallback);
    }

    static void loadOfficialLandscapeInto(
            MainActivity a,
            Cms.Video item,
            ImageView target,
            int[] requestSeq,
            int preAssignedToken,
            int viewWidthPx,
            int viewHeightPx,
            HeroColorsCallback colorsCallback) {
        KinoImmersiveLandscapeLoader.loadOfficialLandscapeInto(
                a,
                item,
                target,
                requestSeq,
                preAssignedToken,
                viewWidthPx,
                viewHeightPx,
                colorsCallback);
    }

    static final class ResolvedWideResult {
        final Bitmap wide;
        final String backdropUrl;
        final String logoUrl;
        final int leftColor;
        final int rightColor;
        final String sourceTag;

        ResolvedWideResult(
                Bitmap wide, String backdropUrl, String logoUrl, int leftColor, int rightColor) {
            this(wide, backdropUrl, logoUrl, leftColor, rightColor, "");
        }

        ResolvedWideResult(
                Bitmap wide,
                String backdropUrl,
                String logoUrl,
                int leftColor,
                int rightColor,
                String sourceTag) {
            this.wide = wide;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.leftColor = leftColor;
            this.rightColor = rightColor;
            this.sourceTag = sourceTag == null ? "" : sourceTag.trim();
        }
    }

    interface ByteSource {
        byte[] fetch(String url);
    }

    interface WideDecoder<B> {
        B decode(byte[] bytes);
    }

    static final class PriorityArtworkSelection<B> {
        final B wide;
        final byte[] bytes;
        final String backdropUrl;
        final String logoUrl;
        final boolean fromOverride;

        PriorityArtworkSelection(
                B wide, byte[] bytes, String backdropUrl, String logoUrl, boolean fromOverride) {
            this.wide = wide;
            this.bytes = bytes;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.fromOverride = fromOverride;
        }
    }

    static String wideFlightKey(
            String cleanTitle, String cleanYear, String embyKey, String overrideBackdrop) {
        String base =
                wideCacheKey(
                        cleanTitle == null ? "" : cleanTitle, cleanYear == null ? "" : cleanYear);
        String emby = embyKey == null ? "" : embyKey.trim().toLowerCase(Locale.ROOT);
        String ov =
                overrideBackdrop == null ? "" : overrideBackdrop.trim().toLowerCase(Locale.ROOT);
        if (emby.isEmpty() && ov.isEmpty()) {
            return base;
        }
        return base + "#" + emby + "#" + ov;
    }

    static <B> PriorityArtworkSelection<B> resolveOverrideOrEmby(
            String overrideBackdrop,
            String overrideLogo,
            String[] embyUrls,
            ByteSource overrideFetcher,
            ByteSource embyFetcher,
            WideDecoder<B> wideDecoder) {
        String logo = overrideLogo == null ? "" : overrideLogo.trim();
        String ovBackdrop = overrideBackdrop == null ? "" : overrideBackdrop.trim();

        // Tier 0b: Explicit SeriesScrapeStore override takes precedence over Emby /Images/Backdrop
        if (!ovBackdrop.isEmpty() && overrideFetcher != null && wideDecoder != null) {
            byte[] ovBytes = overrideFetcher.fetch(ovBackdrop);
            B decoded = wideDecoder.decode(ovBytes);
            if (decoded != null) {
                return new PriorityArtworkSelection<>(decoded, ovBytes, ovBackdrop, logo, true);
            }
        }

        // Emby's default Logo endpoint supplies no language information.
        if (embyUrls != null && embyUrls.length > 0 && embyFetcher != null && wideDecoder != null) {
            byte[] bData = embyFetcher.fetch(embyUrls[0]);
            B decoded = wideDecoder.decode(bData);
            if (decoded != null) {
                return new PriorityArtworkSelection<>(decoded, bData, embyUrls[0], logo, false);
            }
        }
        return null;
    }

    static ResolvedWideResult resolveWideBitmapAndBundle(
            MainActivity a,
            Cms.Video item,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries) {
        return resolveWideBitmapAndBundle(a, item, "", cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static ResolvedWideResult resolveWideBitmapAndBundle(
            MainActivity a,
            Cms.Video item,
            String siteKey,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries) {
        return resolveWideBitmapAndBundle(
                a, item, siteKey, cleanTitle, cleanYear, likelyTvSeries, null);
    }

    static ResolvedWideResult resolveWideBitmapAndBundle(
            MainActivity a,
            Cms.Video item,
            String siteKey,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            LogoListener earlyLogoListener) {
        return resolveWideBitmapAndBundle(
                a, item, siteKey, cleanTitle, cleanYear, likelyTvSeries, earlyLogoListener, null);
    }

    static ResolvedWideResult resolveWideBitmapAndBundle(
            MainActivity a,
            Cms.Video item,
            String siteKey,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            LogoListener earlyLogoListener,
            java.util.List<String> altTitles) {
        final java.util.List<String> mergedAlts = mergeArtworkAltTitles(item, altTitles);
        final String cacheKey = wideCacheKey(cleanTitle, cleanYear);
        final String fileName = wideDiskFileName(cacheKey);
        final File diskFile = new File(a.getCacheDir(), fileName);

        String overrideLogo = "";
        String overrideBackdrop = "";

        // Tier 0: Saved SeriesScrapeStore override (backdropUrl + logoUrl)
        SeriesScrapeStore.OverrideRecord ov =
                SeriesScrapeStore.load(a, siteKey, item.id, item.title, item.year);
        if (ov != null) {
            if (!ov.logoUrl.isEmpty()) overrideLogo = ov.logoUrl;
            if (!ov.backdropUrl.isEmpty()) overrideBackdrop = ov.backdropUrl;
        }

        String resolvedLogo = overrideLogo;
        String resolvedBackdrop = overrideBackdrop;

        // When an explicit manual scrape overrideBackdrop is bound, ONLY trust memory/disk cache
        // if ARTWORK_BUNDLE_CACHE confirms the cached bitmap actually came from that exact URL.
        // Otherwise bypass stale cache so the new overrideBackdrop ALWAYS wins immediately.
        ArtworkBundle existingBundle = ARTWORK_BUNDLE_CACHE.get(cacheKey);
        boolean staleNonTmdbFallback =
                overrideBackdrop.isEmpty()
                        && TvTmdbArtworkClient.hasValidApiKey(a)
                        && existingBundle != null
                        && !existingBundle.isTmdbAuthoritative()
                        && (System.currentTimeMillis() - existingBundle.resolvedAtMs)
                                > ARTWORK_BUNDLE_FALLBACK_TTL_MS;
        boolean overrideMatchesCache =
                !staleNonTmdbFallback
                        && (overrideBackdrop.isEmpty()
                                || (existingBundle != null
                                        && overrideBackdrop.equals(existingBundle.backdropUrl)));

        // Check memory cache first (only when consistent with overrideBackdrop)
        Bitmap wide = null;
        if (overrideMatchesCache) {
            wide = WIDE_MEM_CACHE.get(cacheKey);
            if ((wide == null || wide.isRecycled())
                    && !cleanYear.isEmpty()
                    && overrideBackdrop.isEmpty()) {
                wide = WIDE_MEM_CACHE.get(wideCacheKey(cleanTitle, ""));
            }

            // Check explicit landscape disk cache (tv_wide_v7_*)
            if (wide == null || wide.isRecycled()) {
                boolean mayExistOnDisk =
                        !wideDiskIndexReady || Boolean.TRUE.equals(WIDE_DISK_INDEX.get(fileName));
                if (mayExistOnDisk && diskFile.isFile() && diskFile.length() > 8192L) {
                    wide = decodeWideBytes(readFileBytes(diskFile));
                    if (wide != null) {
                        WIDE_MEM_CACHE.put(cacheKey, wide);
                        WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
                    } else {
                        diskFile.delete();
                        WIDE_DISK_INDEX.remove(fileName);
                    }
                }
            }
        }

        // Check ImageLoader disk cache ONLY for an explicit landscape backdropUrl (validated >=
        // 1.45f)
        String itemBackdropNorm =
                item != null && item.backdrop != null
                        ? TvCuratedHome.normalizeDoubanImageUrl(item.backdrop, true)
                        : "";
        if ((wide == null || wide.isRecycled()) && !resolvedBackdrop.isEmpty()) {
            byte[] cachedBackdrop = ImageLoader.readDiskCachedPoster(a, resolvedBackdrop);
            if (cachedBackdrop != null) {
                Bitmap decoded = decodeWideBytes(cachedBackdrop);
                if (decoded != null) {
                    wide = decoded;
                    WIDE_MEM_CACHE.put(cacheKey, wide);
                }
            }
        }
        if ((wide == null || wide.isRecycled())
                && resolvedBackdrop.isEmpty()
                && !itemBackdropNorm.isEmpty()) {
            byte[] cachedItemBd = ImageLoader.readDiskCachedPoster(a, itemBackdropNorm);
            if (cachedItemBd != null) {
                Bitmap decoded = decodeWideBytes(cachedItemBd);
                if (decoded != null) {
                    wide = decoded;
                    resolvedBackdrop = itemBackdropNorm;
                    WIDE_MEM_CACHE.put(cacheKey, wide);
                }
            }
        }

        if (wide != null && !wide.isRecycled()) {
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
            }
            // If TMDB key is configured and we don't have a ClearLogo yet, fetch ClearLogo quickly
            if (resolvedLogo.isEmpty() && TvTmdbArtworkClient.hasValidApiKey(a)) {
                TvTmdbArtworkClient.ArtworkResult tmdb =
                        TvTmdbArtworkClient.resolveArtwork(
                                a, item, cleanTitle, cleanYear, likelyTvSeries, mergedAlts);
                if (tmdb != null && tmdb.hasLogo()) {
                    resolvedLogo = tmdb.logoUrl;
                    TvClearLogoResolver.rememberExternalLogoUrl(
                            cleanTitle, cleanYear, resolvedLogo);
                    TvClearLogoResolver.cacheExternalLogoAsync(
                            a, cleanTitle, cleanYear, resolvedLogo);
                    if (earlyLogoListener != null) {
                        earlyLogoListener.onLogoResolved(resolvedLogo);
                    }
                }
            }
            int c0 = HomeAmbient.sample(wide, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(wide, 1));
            String cachedTag = existingBundle != null ? existingBundle.sourceTag : "";
            putArtworkBundle(
                    cacheKey,
                    new ArtworkBundle(
                            resolvedBackdrop,
                            resolvedLogo,
                            c0,
                            c1,
                            System.currentTimeMillis(),
                            cachedTag),
                    a,
                    true);
            return new ResolvedWideResult(wide, resolvedBackdrop, resolvedLogo, c0, c1, cachedTag);
        }

        final String[] embyUrls = extractEmbyArtworkUrls(item.poster);
        final String embyKey = embyUrls != null && embyUrls.length > 0 ? embyUrls[0] : "";
        final String altKey = mergedAlts.isEmpty() ? "" : mergedAlts.get(0);
        final String flightKey =
                wideFlightKey(cleanTitle, cleanYear, embyKey, overrideBackdrop)
                        + (altKey.isEmpty() ? "" : ("#alt:" + altKey.toLowerCase(Locale.ROOT)));
        final String initialLogo = overrideLogo;
        final String initialBackdrop = overrideBackdrop;
        try {
            return ARTWORK_RACE_FLIGHT.get(
                    flightKey,
                    () ->
                            resolveWideUncached(
                                    a,
                                    item,
                                    cleanTitle,
                                    cleanYear,
                                    likelyTvSeries,
                                    cacheKey,
                                    fileName,
                                    diskFile,
                                    embyUrls,
                                    initialBackdrop,
                                    initialLogo,
                                    earlyLogoListener,
                                    mergedAlts));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static java.util.List<String> mergeArtworkAltTitles(
            Cms.Video item, java.util.List<String> explicitAlts) {
        java.util.Set<String> out = new java.util.LinkedHashSet<>();
        if (explicitAlts != null) {
            for (String s : explicitAlts) {
                if (s != null && !s.trim().isEmpty()) out.add(s.trim());
            }
        }
        java.util.List<String> fromItem = collectArtworkAltTitles(item, null);
        if (!fromItem.isEmpty()) out.addAll(fromItem);
        return out.isEmpty() ? java.util.Collections.emptyList() : new java.util.ArrayList<>(out);
    }

    private static ResolvedWideResult resolveWideUncached(
            MainActivity a,
            Cms.Video item,
            String cleanTitle,
            String cleanYear,
            boolean likelyTvSeries,
            String cacheKey,
            String fileName,
            File diskFile,
            String[] embyUrls,
            String overrideBackdrop,
            String overrideLogo,
            LogoListener earlyLogoListener,
            java.util.List<String> altTitles) {
        String resolvedLogo = overrideLogo == null ? "" : overrideLogo;
        String resolvedBackdrop = overrideBackdrop == null ? "" : overrideBackdrop;

        ArtworkBundle recheckBundle = ARTWORK_BUNDLE_CACHE.get(cacheKey);
        boolean recheckAllowed =
                resolvedBackdrop.isEmpty()
                        || (recheckBundle != null
                                && resolvedBackdrop.equals(recheckBundle.backdropUrl));
        Bitmap memRecheck = recheckAllowed ? WIDE_MEM_CACHE.get(cacheKey) : null;
        if (memRecheck != null && !memRecheck.isRecycled()) {
            if (recheckBundle != null) {
                String effLogo =
                        !resolvedLogo.isEmpty()
                                ? resolvedLogo
                                : (!recheckBundle.logoUrl.isEmpty()
                                        ? recheckBundle.logoUrl
                                        : TvClearLogoResolver.peekCachedLogoUrl(
                                                a, cleanTitle, cleanYear));
                return new ResolvedWideResult(
                        memRecheck,
                        recheckBundle.backdropUrl,
                        effLogo,
                        recheckBundle.leftColor,
                        recheckBundle.rightColor);
            }
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
            }
            int c0 = HomeAmbient.sample(memRecheck, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(memRecheck, 1));
            return new ResolvedWideResult(memRecheck, resolvedBackdrop, resolvedLogo, c0, c1);
        }

        // Keep an explicit binding's backdrop ahead of the media server's backdrop.
        PriorityArtworkSelection<Bitmap> directHit =
                resolveOverrideOrEmby(
                        resolvedBackdrop,
                        resolvedLogo,
                        embyUrls,
                        url -> ImmersiveMetadataScraper.downloadImageBytes(a, url, 2400),
                        url -> TvTmdbArtworkClient.fetchImageBytes(a, url, 2000, 2400),
                        ImmersivePoster::decodeWideBytes);
        if (directHit != null && directHit.wide != null && !directHit.wide.isRecycled()) {
            writeFileBytesAtomically(diskFile, directHit.bytes);
            WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
            WIDE_MEM_CACHE.put(cacheKey, directHit.wide);
            resolvedBackdrop = directHit.backdropUrl;
            resolvedLogo = directHit.logoUrl;
            if (resolvedLogo.isEmpty()) {
                resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
            }
            if (resolvedLogo.isEmpty() && TvTmdbArtworkClient.hasValidApiKey(a)) {
                TvTmdbArtworkClient.ArtworkResult tmdb =
                        TvTmdbArtworkClient.resolveArtwork(
                                a, item, cleanTitle, cleanYear, likelyTvSeries, altTitles);
                if (tmdb != null && tmdb.hasLogo()) {
                    resolvedLogo = tmdb.logoUrl;
                    TvClearLogoResolver.rememberExternalLogoUrl(
                            cleanTitle, cleanYear, resolvedLogo);
                }
            }
            int c0 = HomeAmbient.sample(directHit.wide, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(directHit.wide, 1));
            putArtworkBundle(
                    cacheKey,
                    new ArtworkBundle(
                            resolvedBackdrop, resolvedLogo, c0, c1, System.currentTimeMillis()),
                    a,
                    true);
            return new ResolvedWideResult(directHit.wide, resolvedBackdrop, resolvedLogo, c0, c1);
        }

        // Tier 1 + Tier 3 Concurrent Race:
        // Race item.backdrop IN PARALLEL with TMDB (when key configured) + Douban (W/R) + Bilibili
        // PGC so a slow or portrait-rejected item.backdrop never stalls Douban/Bilibili!
        final boolean hasTmdbKey = TvTmdbArtworkClient.hasValidApiKey(a);
        String itemBackdrop =
                item != null && item.backdrop != null
                        ? TvCuratedHome.normalizeDoubanImageUrl(item.backdrop, true)
                        : "";
        boolean validItemBackdrop =
                !itemBackdrop.isEmpty()
                        && Cms.isHttp(itemBackdrop)
                        && !TvClearLogoResolver.isPersonOrAvatarImageUrl(itemBackdrop);

        String directDoubanId = extractDirectDoubanId(item);
        java.util.concurrent.CompletionService<CandidateWideHit> race =
                new java.util.concurrent.ExecutorCompletionService<>(RACE_POOL);
        java.util.List<java.util.concurrent.Future<CandidateWideHit>> futures =
                new java.util.ArrayList<>(5);

        final java.util.concurrent.atomic.AtomicReference<String> earlyTmdbLogo =
                new java.util.concurrent.atomic.AtomicReference<>("");
        java.util.concurrent.Future<CandidateWideHit> tmdbFuture = null;
        if (hasTmdbKey) {
            tmdbFuture =
                    race.submit(
                            () -> {
                                TvTmdbArtworkClient.ArtworkResult tmdb =
                                        TvTmdbArtworkClient.resolveArtwork(
                                                a,
                                                item,
                                                cleanTitle,
                                                cleanYear,
                                                likelyTvSeries,
                                                altTitles);
                                if (tmdb == null) return null;
                                if (tmdb.hasLogo()) {
                                    earlyTmdbLogo.compareAndSet("", tmdb.logoUrl);
                                    TvClearLogoResolver.rememberExternalLogoUrl(
                                            cleanTitle, cleanYear, tmdb.logoUrl);
                                    TvClearLogoResolver.cacheExternalLogoAsync(
                                            a, cleanTitle, cleanYear, tmdb.logoUrl);
                                    if (earlyLogoListener != null) {
                                        earlyLogoListener.onLogoResolved(tmdb.logoUrl);
                                    }
                                }
                                String tmdbTag =
                                        tmdb.tmdbId != null && !tmdb.tmdbId.isEmpty()
                                                ? ("tmdb:" + tmdb.tmdbId)
                                                : "tmdb";
                                String tmdbImgUrl = tmdb.hasBackdrop()
                                        ? tmdb.backdropUrl
                                        : tmdb.seasonPosterUrl;
                                if (!tmdbImgUrl.isEmpty()) {
                                    byte[] data =
                                            TvTmdbArtworkClient.fetchImageBytes(
                                                    a, tmdbImgUrl, 2400, 3000);
                                    Bitmap bmp = decodeWideBytes(data);
                                    if (bmp == null && !Thread.currentThread().isInterrupted()) {
                                        // One tolerant retry on the verified TMDB image before
                                        // ever falling back to Douban/CMS fuzzy sources.
                                        data =
                                                TvTmdbArtworkClient.fetchImageBytes(
                                                        a, tmdbImgUrl, 3200, 4500);
                                        bmp = decodeWideBytes(data);
                                    }
                                    if (bmp != null) {
                                        return new CandidateWideHit(
                                                1, tmdbImgUrl, tmdb.logoUrl, data, bmp, tmdbTag);
                                    }
                                }
                                if (tmdb.hasLogo()) {
                                    return new CandidateWideHit(1, "", tmdb.logoUrl, null, null, tmdbTag);
                                }
                                return null;
                            });
            futures.add(tmdbFuture);
        }
        // Direct TMDB binding: when TMDB key is available, resolve TMDB synchronously first
        // so Douban/item.backdrop never flash first and jump to TMDB afterward.
        CandidateWideHit bestWideHit = null;
        if (hasTmdbKey && tmdbFuture != null) {
            try {
                CandidateWideHit tmdbHit =
                        tmdbFuture.get(5500L, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (tmdbHit != null) {
                    if (!tmdbHit.logoUrl.isEmpty() && resolvedLogo.isEmpty()) {
                        resolvedLogo = tmdbHit.logoUrl;
                    }
                    if (tmdbHit.wide != null && !tmdbHit.wide.isRecycled()) {
                        bestWideHit = tmdbHit;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        if (bestWideHit == null && validItemBackdrop) {
            final String directBdUrl = itemBackdrop;
            final int directPrio = hasTmdbKey ? 2 : 1;
            futures.add(
                    race.submit(
                            () -> {
                                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, directBdUrl, 1900);
                                Bitmap bmp = decodeWideBytes(data);
                                if (bmp != null) {
                                    return new CandidateWideHit(
                                            directPrio, directBdUrl, "", data, bmp);
                                }
                                return null;
                            }));
        }

        if (bestWideHit == null) {
        // Way A: Douban official W/R (direct ID skips subject_suggest; W/R probed in parallel!)
        futures.add(
                race.submit(
                        () -> {
                            Set<String> cands = new LinkedHashSet<>();
                            if (!directDoubanId.isEmpty()) {
                                ImmersiveMetadataScraper.collectDoubanOfficialPhotosById(
                                        directDoubanId, likelyTvSeries, cands);
                            } else {
                                ImmersiveMetadataScraper.collectVerifiedDoubanOfficialLandscape(
                                        cleanTitle,
                                        cleanYear,
                                        item.actor == null ? "" : item.actor,
                                        item.director == null ? "" : item.director,
                                        likelyTvSeries,
                                        cands);
                            }
                            return downloadFirstValidWideParallel(a, cands, 2, 1600, 3);
                        }));

        // Way B: Bilibili PGC horizontal_cover
        futures.add(
                race.submit(
                        () -> {
                            Set<String> cands = new LinkedHashSet<>();
                            ImmersiveMetadataScraper.collectVerifiedBilibiliHorizontalCovers(cleanTitle, cleanYear, cands);
                            return downloadFirstValidWideParallel(a, cands, 3, 1600, 2);
                        }));

        }
        long raceBudgetMs = hasTmdbKey ? 1800L : 2100L;
        long deadlineNs =
                System.nanoTime()
                        + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(raceBudgetMs);
        try {
            for (int i = 0; i < futures.size(); i++) {
                long remNs = deadlineNs - System.nanoTime();
                if (remNs <= 0L) break;
                java.util.concurrent.Future<CandidateWideHit> done =
                        race.poll(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (done == null) break;
                try {
                    CandidateWideHit hit = done.get();
                    if (hit != null) {
                        if (!hit.logoUrl.isEmpty() && resolvedLogo.isEmpty()) {
                            resolvedLogo = hit.logoUrl;
                        }
                        if (hit.wide != null && !hit.wide.isRecycled()) {
                            if (bestWideHit == null) {
                                bestWideHit = hit;
                            } else if (hit.priority < bestWideHit.priority) {
                                if (bestWideHit.wide != null
                                        && !bestWideHit.wide.isRecycled()
                                        && bestWideHit.wide != hit.wide) {
                                    bestWideHit.wide.recycle();
                                }
                                bestWideHit = hit;
                            } else if (hit.wide != bestWideHit.wide) {
                                hit.wide.recycle();
                            }
                        }
                    }
                    if (resolvedLogo.isEmpty()) {
                        String earlyLogo = earlyTmdbLogo.get();
                        if (earlyLogo != null && !earlyLogo.isEmpty()) {
                            resolvedLogo = earlyLogo;
                        }
                    }
                    if (bestWideHit != null
                            && (!hasTmdbKey
                                    || bestWideHit.priority == 1
                                    || (tmdbFuture != null && tmdbFuture.isDone()))) {
                        break;
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (java.util.concurrent.Future<CandidateWideHit> f : futures) {
                f.cancel(f != tmdbFuture);
            }
        }
        if (resolvedLogo.isEmpty()) {
            String earlyLogo = earlyTmdbLogo.get();
            if (earlyLogo != null && !earlyLogo.isEmpty()) {
                resolvedLogo = earlyLogo;
            }
        }

        // 1-hop Douban->TMDB cross-title bridge: when Chinese title alone missed TMDB backdrop or
        // ClearLogo, reuse Douban's verified foreign/original subTitle to query TMDB once.
        if (hasTmdbKey
                && (bestWideHit == null || resolvedLogo.isEmpty())
                && !Thread.currentThread().isInterrupted()) {
            java.util.List<String> doubanAlts = new java.util.ArrayList<>();
            java.util.Set<String> alreadyTried = new java.util.LinkedHashSet<>();
            if (altTitles != null) alreadyTried.addAll(altTitles);
            java.util.List<ImmersiveMetadataScraper.DoubanCandidate> dbCands =
                    ImmersiveMetadataScraper.findVerifiedDoubanSubjects(cleanTitle, cleanYear);
            for (ImmersiveMetadataScraper.DoubanCandidate cand : dbCands) {
                if (cand != null && !cand.subTitle.isEmpty() && alreadyTried.add(cand.subTitle)) {
                    doubanAlts.add(cand.subTitle);
                    if (doubanAlts.size() >= 2) break;
                }
            }
            if (!doubanAlts.isEmpty()) {
                TvTmdbArtworkClient.ArtworkResult tmdbAlt =
                        TvTmdbArtworkClient.resolveArtwork(
                                a, item, cleanTitle, cleanYear, likelyTvSeries, doubanAlts);
                if (tmdbAlt != null) {
                    if (resolvedLogo.isEmpty() && tmdbAlt.hasLogo()) {
                        resolvedLogo = tmdbAlt.logoUrl;
                        TvClearLogoResolver.rememberExternalLogoUrl(
                                cleanTitle, cleanYear, resolvedLogo);
                        TvClearLogoResolver.cacheExternalLogoAsync(
                                a, cleanTitle, cleanYear, resolvedLogo);
                        if (earlyLogoListener != null) {
                            earlyLogoListener.onLogoResolved(resolvedLogo);
                        }
                    }
                    if (bestWideHit == null && tmdbAlt.hasBackdrop()) {
                        byte[] data =
                                TvTmdbArtworkClient.fetchImageBytes(
                                        a, tmdbAlt.backdropUrl, 2400, 3000);
                        Bitmap bmp = decodeWideBytes(data);
                        if (bmp != null) {
                            String altTag =
                                    tmdbAlt.tmdbId != null && !tmdbAlt.tmdbId.isEmpty()
                                            ? ("tmdb:" + tmdbAlt.tmdbId)
                                            : "tmdb";
                            bestWideHit =
                                    new CandidateWideHit(
                                            1, tmdbAlt.backdropUrl, resolvedLogo, data, bmp, altTag);
                        }
                    }
                }
            }
        }

        // Secondary fallback (Tier 3a): Douban clean 16:9 stills (type=S) ONLY if W/R & Bilibili
        // yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted()) {
            Set<String> stillCands = new LinkedHashSet<>();
            if (!directDoubanId.isEmpty()) {
                ImmersiveMetadataScraper.collectDoubanStillsById(directDoubanId, likelyTvSeries, stillCands);
            } else {
                ImmersiveMetadataScraper.collectVerifiedDoubanStillsFallback(
                        cleanTitle, cleanYear, likelyTvSeries, stillCands);
            }
            for (String u : stillCands) {
                if (Thread.currentThread().isInterrupted()) break;
                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, 2000);
                Bitmap bmp = decodeWideBytes(data);
                if (bmp != null) {
                    bestWideHit = new CandidateWideHit(4, u, resolvedLogo, data, bmp);
                    break;
                }
            }
        }

        // Tier 3b fallback: Parallel Bing China key-free HD landscape stills ONLY after official
        // Douban & Bilibili yielded none
        if (bestWideHit == null && !Thread.currentThread().isInterrupted()) {
            Set<String> bingCands = new LinkedHashSet<>();
            ImmersiveMetadataScraper.collectBingLandscapeFallback(cleanTitle, cleanYear, bingCands);
            CandidateWideHit bingHit = downloadFirstValidWideParallel(a, bingCands, 5, 1800, 3);
            if (bingHit != null && bingHit.wide != null && !bingHit.wide.isRecycled()) {
                bestWideHit =
                        new CandidateWideHit(
                                5, bingHit.backdropUrl, resolvedLogo, bingHit.bytes, bingHit.wide);
            }
        }

        if (resolvedLogo.isEmpty()) {
            resolvedLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
        }

        if (bestWideHit != null && bestWideHit.wide != null && !bestWideHit.wide.isRecycled()) {
            writeFileBytesAtomically(diskFile, bestWideHit.bytes);
            WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
            WIDE_MEM_CACHE.put(cacheKey, bestWideHit.wide);
            resolvedBackdrop = bestWideHit.backdropUrl;
            int c0 = HomeAmbient.sample(bestWideHit.wide, 0);
            int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(bestWideHit.wide, 1));
            String hitSourceTag =
                    !bestWideHit.sourceTag.isEmpty() ? bestWideHit.sourceTag : "fallback";
            putArtworkBundle(
                    cacheKey,
                    new ArtworkBundle(
                            resolvedBackdrop,
                            resolvedLogo,
                            c0,
                            c1,
                            System.currentTimeMillis(),
                            hitSourceTag),
                    a,
                    true);
            return new ResolvedWideResult(
                    bestWideHit.wide, resolvedBackdrop, resolvedLogo, c0, c1, hitSourceTag);
        }

        if (!resolvedLogo.isEmpty()) {
            int def = MobileDetailScreen.defaultAmbientForTitle(item.title);
            putArtworkBundle(
                    cacheKey,
                    new ArtworkBundle("", resolvedLogo, def, def, System.currentTimeMillis()),
                    a,
                    true);
            return new ResolvedWideResult(null, "", resolvedLogo, def, def);
        }
        return null;
    }

    private static CandidateWideHit downloadFirstValidWideParallel(
            final MainActivity a,
            Set<String> candidates,
            final int priority,
            final int perReqTimeoutMs,
            int maxConcurrent) {
        if (candidates == null || candidates.isEmpty() || Thread.currentThread().isInterrupted()) {
            return null;
        }
        java.util.List<String> urls = new java.util.ArrayList<>(Math.max(1, maxConcurrent));
        for (String u : candidates) {
            if (u != null && !u.trim().isEmpty()) {
                urls.add(u.trim());
                if (urls.size() >= Math.max(1, maxConcurrent)) break;
            }
        }
        if (urls.isEmpty()) return null;
        if (urls.size() == 1) {
            String u = urls.get(0);
            byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, perReqTimeoutMs);
            Bitmap bmp = decodeWideBytes(data);
            return bmp != null ? new CandidateWideHit(priority, u, "", data, bmp) : null;
        }
        java.util.concurrent.CompletionService<CandidateWideHit> cs =
                new java.util.concurrent.ExecutorCompletionService<>(SUB_PROBE_POOL);
        java.util.List<java.util.concurrent.Future<CandidateWideHit>> futs =
                new java.util.ArrayList<>(urls.size());
        for (final String u : urls) {
            futs.add(
                    cs.submit(
                            () -> {
                                if (Thread.currentThread().isInterrupted()) return null;
                                byte[] data = ImmersiveMetadataScraper.downloadImageBytes(a, u, perReqTimeoutMs);
                                Bitmap bmp = decodeWideBytes(data);
                                return bmp != null
                                        ? new CandidateWideHit(priority, u, "", data, bmp)
                                        : null;
                            }));
        }
        CandidateWideHit winner = null;
        long deadlineNs =
                System.nanoTime()
                        + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(
                                perReqTimeoutMs + 400L);
        try {
            for (int i = 0; i < futs.size(); i++) {
                long remNs = deadlineNs - System.nanoTime();
                if (remNs <= 0L) break;
                java.util.concurrent.Future<CandidateWideHit> done =
                        cs.poll(remNs, java.util.concurrent.TimeUnit.NANOSECONDS);
                if (done == null) break;
                try {
                    CandidateWideHit hit = done.get();
                    if (hit != null && hit.wide != null && !hit.wide.isRecycled()) {
                        if (winner == null) {
                            winner = hit;
                            break;
                        } else {
                            hit.wide.recycle();
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (java.util.concurrent.Future<CandidateWideHit> f : futs) {
                if (!f.isDone()) {
                    f.cancel(true);
                } else if (winner != null) {
                    try {
                        CandidateWideHit extra = f.get();
                        if (extra != null
                                && extra != winner
                                && extra.wide != null
                                && !extra.wide.isRecycled()
                                && extra.wide != winner.wide) {
                            extra.wide.recycle();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return winner;
    }

    private static final class CandidateWideHit {
        final int priority;
        final String backdropUrl;
        final String logoUrl;
        final byte[] bytes;
        final Bitmap wide;
        final String sourceTag;

        CandidateWideHit(
                int priority, String backdropUrl, String logoUrl, byte[] bytes, Bitmap wide) {
            this(priority, backdropUrl, logoUrl, bytes, wide, "");
        }

        CandidateWideHit(
                int priority,
                String backdropUrl,
                String logoUrl,
                byte[] bytes,
                Bitmap wide,
                String sourceTag) {
            this.priority = priority;
            this.backdropUrl = backdropUrl == null ? "" : backdropUrl;
            this.logoUrl = logoUrl == null ? "" : logoUrl;
            this.bytes = bytes;
            this.wide = wide;
            this.sourceTag = sourceTag == null ? "" : sourceTag.trim();
        }
    }

    void resolveHdBackdrop(
            String rawTitle,
            String rawYear,
            String rawActor,
            String rawDirector,
            String posterUrl,
            boolean likelyTvSeries) {
        resolveHdBackdrop(
                rawTitle,
                rawYear,
                rawActor,
                rawDirector,
                posterUrl,
                likelyTvSeries,
                currentAltTitles);
    }

    void resolveHdBackdrop(
            String rawTitle,
            String rawYear,
            String rawActor,
            String rawDirector,
            String posterUrl,
            boolean likelyTvSeries,
            java.util.List<String> altTitles) {
        final String cleanTitle = normalizeTitleForBackdrop(rawTitle);
        if (cleanTitle.isEmpty()) return;
        // Skip synthetic fixture URLs during unit/device probes so offline fixtures remain
        // deterministic
        if (posterUrl != null && posterUrl.contains("fixture.test")) return;
        if ("选集响应样本".equals(cleanTitle) || "独立调度".equals(cleanTitle)) return;

        final String cleanYear = extractFourDigitYear(rawYear);
        final String cacheKey = wideCacheKey(cleanTitle, cleanYear);
        final String siteKeySnap = currentSiteKey;
        final String videoIdSnap = currentVideoId;
        final String backdropSnap = currentBackdrop;
        final java.util.List<String> altTitlesSnap =
                altTitles == null || altTitles.isEmpty()
                        ? java.util.Collections.emptyList()
                        : new java.util.ArrayList<>(altTitles);
        final Cms.Video srcSnap = sourceVideo;
        final Cms.Video stub = new Cms.Video();
        stub.id = videoIdSnap;
        stub.doubanId = currentDoubanId;
        stub.title = rawTitle;
        stub.year = rawYear;
        stub.actor = rawActor;
        stub.director = rawDirector;
        stub.poster = posterUrl;
        stub.backdrop = backdropSnap;
        stub.tag = (srcSnap != null && srcSnap.tag != null && !srcSnap.tag.trim().isEmpty())
                ? srcSnap.tag : (likelyTvSeries ? "剧集" : "电影");
        if (srcSnap != null) {
            stub.genre = srcSnap.genre;
            stub.area = srcSnap.area;
            stub.remarks = srcSnap.remarks;
            if (srcSnap.lines != null) stub.lines.addAll(srcSnap.lines);
        }

        Bitmap memCached = WIDE_MEM_CACHE.get(cacheKey);
        if (memCached == null && !cleanYear.isEmpty()) {
            memCached = WIDE_MEM_CACHE.get(wideCacheKey(cleanTitle, ""));
        }
        if (memCached != null && !memCached.isRecycled()) {
            applyWideBitmap(memCached);
            final int logoToken = ++hdRevision;
            final int generation = a.generation;
            ArtworkBundle cachedBundle = peekResolvedArtwork(a, siteKeySnap, stub);
            String resolvedLogo = cachedBundle != null ? cachedBundle.logoUrl : "";
            if (!resolvedLogo.isEmpty() && onLogoResolved != null) {
                final String readyLogo = resolvedLogo;
                a.ui.post(
                        () -> {
                            if (logoToken == hdRevision
                                    && generation == a.generation
                                    && !a.isFinishing()
                                    && onLogoResolved != null) {
                                onLogoResolved.onLogoResolved(readyLogo);
                            }
                        });
            } else if (onLogoResolved != null) {
                launchAsyncClearLogoBackfill(
                        a,
                        stub,
                        siteKeySnap,
                        cleanTitle,
                        cleanYear,
                        likelyTvSeries,
                        generation,
                        null,
                        logoToken,
                        null,
                        onLogoResolved,
                        this,
                        altTitlesSnap);
            }
            return;
        }
        if (backdrop.wideBitmap != null
                && !backdrop.wideBitmap.isRecycled()
                && Objects.equals(rawTitle == null ? "" : rawTitle.trim(), currentTitle)) {
            if (onLogoResolved != null) {
                ArtworkBundle cachedBundle = peekResolvedArtwork(a, siteKeySnap, stub);
                if (cachedBundle == null || cachedBundle.logoUrl.isEmpty()) {
                    launchAsyncClearLogoBackfill(
                            a,
                            stub,
                            siteKeySnap,
                            cleanTitle,
                            cleanYear,
                            likelyTvSeries,
                            a.generation,
                            null,
                            hdRevision,
                            null,
                            onLogoResolved,
                            this,
                            altTitlesSnap);
                }
            }
            return;
        }
        final int token = ++hdRevision;
        final int generation = a.generation;
        // Fast-path: deliver disk/RAM cached ClearLogo immediately before waiting on backdrop I/O!
        String quickDetailLogo = TvClearLogoResolver.peekCachedLogoUrl(a, cleanTitle, cleanYear);
        if (!quickDetailLogo.isEmpty() && onLogoResolved != null) {
            final String readyQuickLogo = quickDetailLogo;
            a.ui.post(
                    () -> {
                        if (token == hdRevision
                                && generation == a.generation
                                && !a.isFinishing()
                                && onLogoResolved != null) {
                            onLogoResolved.onLogoResolved(readyQuickLogo);
                        }
                    });
        } else if (onLogoResolved != null && !TvTmdbArtworkClient.hasValidApiKey(a)) {
            launchAsyncClearLogoBackfill(
                    a,
                    stub,
                    siteKeySnap,
                    cleanTitle,
                    cleanYear,
                    likelyTvSeries,
                    generation,
                    null,
                    token,
                    null,
                    onLogoResolved,
                    this,
                    altTitlesSnap);
        }
        final LogoListener earlyDetailLogoCb =
                onLogoResolved == null
                        ? null
                        : earlyUrl -> {
                            if (earlyUrl == null || earlyUrl.isEmpty()) return;
                            a.ui.post(
                                    () -> {
                                        if (token == hdRevision
                                                && generation == a.generation
                                                && !a.isFinishing()
                                                && onLogoResolved != null) {
                                            onLogoResolved.onLogoResolved(earlyUrl);
                                        }
                                    });
                        };
        HD_POOL.execute(
                () -> {
                    if (token != hdRevision || generation != a.generation) return;
                    try {
                        SeriesScrapeStore.OverrideRecord ovCheck =
                                SeriesScrapeStore.load(
                                        a, siteKeySnap, videoIdSnap, rawTitle, cleanYear);
                        boolean hasBackdropOverride =
                                ovCheck != null && !ovCheck.backdropUrl.isEmpty();
                        // Also check if posterUrl itself is an explicit landscape URL cached on
                        // disk
                        if (posterUrl != null
                                && !posterUrl.isEmpty()
                                && (!hasBackdropOverride
                                        || posterUrl.trim().equals(ovCheck.backdropUrl))) {
                            byte[] cachedDirect = ImageLoader.readDiskCachedPoster(a, posterUrl);
                            Bitmap directWide = decodeWideBytes(cachedDirect);
                            if (directWide != null) {
                                WIDE_MEM_CACHE.put(cacheKey, directWide);
                                postWideBitmap(directWide, token, generation);
                                String directLogo =
                                        ovCheck != null && !ovCheck.logoUrl.isEmpty()
                                                ? ovCheck.logoUrl
                                                : TvClearLogoResolver.peekCachedLogoUrl(
                                                        a, cleanTitle, cleanYear);
                                if (!directLogo.isEmpty() && onLogoResolved != null) {
                                    final String readyLogo = directLogo;
                                    a.ui.post(
                                            () -> {
                                                if (token == hdRevision
                                                        && generation == a.generation
                                                        && !a.isFinishing()
                                                        && onLogoResolved != null) {
                                                    onLogoResolved.onLogoResolved(readyLogo);
                                                }
                                            });
                                } else if (onLogoResolved != null) {
                                    launchAsyncClearLogoBackfill(
                                            a,
                                            stub,
                                            siteKeySnap,
                                            cleanTitle,
                                            cleanYear,
                                            likelyTvSeries,
                                            generation,
                                            null,
                                            token,
                                            null,
                                            onLogoResolved,
                                            this,
                                            altTitlesSnap);
                                }
                                return;
                            }
                        }
                        ResolvedWideResult res =
                                resolveWideBitmapAndBundle(
                                        a,
                                        stub,
                                        siteKeySnap,
                                        cleanTitle,
                                        cleanYear,
                                        likelyTvSeries,
                                        earlyDetailLogoCb,
                                        altTitlesSnap);
                        if (res != null && res.wide != null && !res.wide.isRecycled()) {
                            postWideBitmap(res.wide, token, generation, res.sourceTag);
                        }
                        String resolvedLogo = res != null ? res.logoUrl : "";
                        if (!resolvedLogo.isEmpty() && onLogoResolved != null) {
                            final String readyLogo = resolvedLogo;
                            a.ui.post(
                                    () -> {
                                        if (token == hdRevision
                                                && generation == a.generation
                                                && !a.isFinishing()
                                                && onLogoResolved != null) {
                                            onLogoResolved.onLogoResolved(readyLogo);
                                        }
                                    });
                        } else if (onLogoResolved != null) {
                            launchAsyncClearLogoBackfill(
                                    a,
                                    stub,
                                    siteKeySnap,
                                    cleanTitle,
                                    cleanYear,
                                    likelyTvSeries,
                                    generation,
                                    null,
                                    token,
                                    null,
                                    onLogoResolved,
                                    this,
                                    altTitlesSnap);
                        }
                    } catch (Throwable ignored) {
                    }
                });
    }

    private void postWideBitmap(Bitmap wide, int token, int generation) {
        postWideBitmap(wide, token, generation, null);
    }

    private void postWideBitmap(Bitmap wide, int token, int generation, String sourceTag) {
        final int ambient = MobileDetailScreen.extractAmbientColor(wide, 0xff090c14);
        final Bitmap softWide = createSoftenedBitmap(wide, 96, 54, 3, 2);
        a.ui.post(
                () -> {
                    if (token != hdRevision || generation != a.generation || a.isFinishing()) {
                        return;
                    }
                    backdrop.wideBitmap = wide;
                    backdrop.wideBlurredBitmap = softWide;
                    backdrop.ambientColor = ambient;
                    if (sourceTag != null && !sourceTag.isEmpty()) {
                        currentBackdropSourceTag = sourceTag;
                    }
                    if (onAmbientChanged != null) {
                        onAmbientChanged.onAmbientChanged(ambient);
                    }
                    backdrop.invalidate();
                });
    }

    /**
     * Single-Source-of-Truth backdrop hot-swap: once the detail screen has resolved an
     * authoritative TMDB entry (matching ClearLogo & episode metadata), unconditionally replace
     * any mismatched CMS/Douban/stale fallback backdrop and overwrite the disk/RAM bundle cache.
     */
    void syncAuthoritativeTmdbArtwork(
            final String tmdbId,
            final String backdropUrl,
            final String seasonPosterUrl,
            final String logoUrl) {
        if (tmdbId == null || tmdbId.trim().isEmpty()) return;
        final String expectedTag = "tmdb:" + tmdbId.trim();
        if (expectedTag.equals(currentBackdropSourceTag)
                && backdrop.wideBitmap != null
                && !backdrop.wideBitmap.isRecycled()) {
            return;
        }
        final String primaryUrl = backdropUrl == null ? "" : backdropUrl.trim();
        final String secondaryUrl = seasonPosterUrl == null ? "" : seasonPosterUrl.trim();
        if (primaryUrl.isEmpty() && secondaryUrl.isEmpty()) return;
        final String cleanTitle = normalizeTitleForBackdrop(currentTitle);
        final String cleanYear = currentYear == null ? "" : currentYear;
        final String safeLogo = logoUrl == null ? "" : logoUrl.trim();
        final int token = ++hdRevision;
        final int generation = a.generation;
        HD_POOL.execute(
                () -> {
                    if (token != hdRevision || generation != a.generation || a.isFinishing()) {
                        return;
                    }
                    try {
                        String chosenUrl = primaryUrl;
                        byte[] data =
                                !primaryUrl.isEmpty()
                                        ? TvTmdbArtworkClient.fetchImageBytes(
                                                a, primaryUrl, 3200, 4800)
                                        : null;
                        Bitmap wide = decodeWideBytes(data);
                        if (wide == null && !secondaryUrl.isEmpty() && !secondaryUrl.equals(primaryUrl)) {
                            byte[] secData =
                                    TvTmdbArtworkClient.fetchImageBytes(
                                            a, secondaryUrl, 3200, 4500);
                            wide = decodeWideBytes(secData);
                            if (wide != null) {
                                data = secData;
                                chosenUrl = secondaryUrl;
                            }
                        }
                        if (token != hdRevision || generation != a.generation || a.isFinishing()) {
                            return;
                        }
                        if (wide != null && !wide.isRecycled()) {
                            if (!cleanTitle.isEmpty()) {
                                String cacheKey = wideCacheKey(cleanTitle, cleanYear);
                                String fileName = wideDiskFileName(cacheKey);
                                File diskFile = new File(a.getCacheDir(), fileName);
                                if (data != null && data.length > 0) {
                                    writeFileBytesAtomically(diskFile, data);
                                    WIDE_DISK_INDEX.put(fileName, Boolean.TRUE);
                                }
                                WIDE_MEM_CACHE.put(cacheKey, wide);
                                int c0 = HomeAmbient.sample(wide, 0);
                                int c1 = HomeAmbient.harmonizeSecondary(c0, HomeAmbient.sample(wide, 1));
                                putArtworkBundle(
                                        cacheKey,
                                        new ArtworkBundle(
                                                chosenUrl,
                                                safeLogo,
                                                c0,
                                                c1,
                                                System.currentTimeMillis(),
                                                expectedTag),
                                        a,
                                        true);
                            }
                            postWideBitmap(wide, token, generation, expectedTag);
                        } else if (!secondaryUrl.isEmpty()) {
                            a.ui.post(
                                    () -> {
                                        if (token != hdRevision
                                                || generation != a.generation
                                                || a.isFinishing()) {
                                            return;
                                        }
                                        if (backdrop.wideBitmap == null
                                                || backdrop.wideBitmap.isRecycled()
                                                || !expectedTag.equals(currentBackdropSourceTag)) {
                                            backdrop.wideBitmap = null;
                                            backdrop.wideBlurredBitmap = null;
                                            currentBackdropSourceTag = expectedTag;
                                            backdrop.invalidate();
                                            a.poster(secondaryUrl, image, true);
                                        }
                                    });
                        }
                    } catch (Throwable ignored) {
                    }
                });
    }

    private void applyWideBitmap(Bitmap wide) {
        backdrop.wideBitmap = wide;
        HD_POOL.execute(
                () -> {
                    try {
                        if (wide == null || wide.isRecycled()) return;
                        final int ambient =
                                MobileDetailScreen.extractAmbientColor(wide, 0xff090c14);
                        final Bitmap softWide = createSoftenedBitmap(wide, 96, 54, 3, 2);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()) return;
                                    backdrop.wideBlurredBitmap = softWide;
                                    backdrop.ambientColor = ambient;
                                    if (onAmbientChanged != null) {
                                        onAmbientChanged.onAmbientChanged(ambient);
                                    }
                                    backdrop.invalidate();
                                });
                    } catch (Throwable ignored) {
                    }
                });
        backdrop.invalidate();
    }

    static Bitmap decodeWideBytes(byte[] bytes) {
        return KinoImmersiveImageCodec.decodeWideBytes(bytes);
    }

    static int wideDecodeWidth(int w, int h, boolean low) {
        return KinoImmersiveImageCodec.wideDecodeWidth(w, h, low);
    }

    static double heroFitScore(int w, int h, int frameW, int frameH) {
        return KinoImmersiveImageCodec.heroFitScore(w, h, frameW, frameH);
    }

    static boolean recentlyReviewedHeroPhoto(String subjectId, long now) {
        return KinoImmersiveImageCodec.recentlyReviewedHeroPhoto(subjectId, now);
    }

    static void finishHeroPhotoReview(String subjectId, long now, boolean stillCurrent) {
        KinoImmersiveImageCodec.finishHeroPhotoReview(subjectId, now, stillCurrent);
    }

    static void improveCuratedHeroAfterDisplay(
            MainActivity a,
            Cms.Video item,
            ImageView target,
            int[] seq,
            int token,
            int generation,
            int frameW,
            int frameH,
            Bitmap displayed,
            String cacheKey,
            HeroColorsCallback colors) {
        KinoImmersiveImageCodec.improveCuratedHeroAfterDisplay(
                a, item, target, seq, token, generation, frameW, frameH, displayed, cacheKey, colors);
    }

    static byte[] readFileBytes(File f) {
        return KinoImmersiveImageCodec.readFileBytes(f);
    }

    static void writeFileBytesAtomically(File target, byte[] data) {
        KinoImmersiveImageCodec.writeFileBytesAtomically(target, data);
    }

    static void resolveHdPortraitPoster(
            final MainActivity a,
            final String rawTitle,
            final String rawYear,
            final String rawActor,
            final String rawDirector,
            final String rawPosterUrl,
            final MainActivity.Done<Bitmap> onResolved) {
        KinoImmersiveImageCodec.resolveHdPortraitPoster(
                a, rawTitle, rawYear, rawActor, rawDirector, rawPosterUrl, true, onResolved);
    }

    static void resolveHdPortraitPoster(
            final MainActivity a,
            final String rawTitle,
            final String rawYear,
            final String rawActor,
            final String rawDirector,
            final String rawPosterUrl,
            final boolean allowThirdPartyLookup,
            final MainActivity.Done<Bitmap> onResolved) {
        KinoImmersiveImageCodec.resolveHdPortraitPoster(
                a,
                rawTitle,
                rawYear,
                rawActor,
                rawDirector,
                rawPosterUrl,
                allowThirdPartyLookup,
                onResolved);
    }

    // --- Metadata, ratings, subject details & artwork scraper delegates (ImmersiveMetadataScraper) ---

    static double extractDoubanScoreFromText(String text) {
        return ImmersiveMetadataScraper.extractDoubanScoreFromText(text);
    }

    static int extractRtPercentFromText(String text) {
        return ImmersiveMetadataScraper.extractRtPercentFromText(text);
    }

    static int extractRtPercentFromBingHtml(
            String html, String rawTitle, String englishTitle, int targetYear) {
        return ImmersiveMetadataScraper.extractRtPercentFromBingHtml(
                html, rawTitle, englishTitle, targetYear);
    }

    static double extractDoubanScoreFromBingHtml(String html, String rawTitle, int targetYear) {
        return ImmersiveMetadataScraper.extractDoubanScoreFromBingHtml(html, rawTitle, targetYear);
    }

    static String localizedTitleForWebLogo(
            Cms.Video item, String title, String year, boolean series) {
        return ImmersiveMetadataScraper.localizedTitleForWebLogo(item, title, year, series);
    }

    static Ratings extractImmediateRatings(Cms.Video v) {
        return ImmersiveMetadataScraper.extractImmediateRatings(v);
    }

    static void resolveMediaRatings(
            final MainActivity a, final Cms.Video v, final MainActivity.Done<Ratings> onResolved) {
        ImmersiveMetadataScraper.resolveMediaRatings(a, v, onResolved);
    }

    static SubjectDetails parseDoubanSubjectJson(String subjectJson, String creditsJson) {
        return ImmersiveMetadataScraper.parseDoubanSubjectJson(subjectJson, creditsJson);
    }

    static String normalizeFactTokenKey(String raw) {
        return ImmersiveMetadataScraper.normalizeFactTokenKey(raw);
    }

    static String formatOfficialFactLine(Cms.Video v, SubjectDetails official) {
        return ImmersiveMetadataScraper.formatOfficialFactLine(v, official);
    }

    static java.util.List<CastMember> parseCastNamesFallback(String director, String actor) {
        return ImmersiveMetadataScraper.parseCastNamesFallback(director, actor);
    }

    static java.util.List<String> buildOfficialFactBadges(
            Cms.Video v, SubjectDetails official, int detectedSeasonCount) {
        return ImmersiveMetadataScraper.buildOfficialFactBadges(v, official, detectedSeasonCount);
    }

    static void resolveSubjectDetails(
            final MainActivity a,
            final Cms.Video v,
            final MainActivity.Done<SubjectDetails> onResolved) {
        ImmersiveMetadataScraper.resolveSubjectDetails(a, v, onResolved);
    }

    static int scoreLandscapePhoto(int w, int h, String desc, String photoType) {
        return ImmersiveMetadataScraper.scoreLandscapePhoto(w, h, desc, photoType);
    }

    static java.util.List<String> extractBestDoubanLandscapeUrls(
            String photosJson, String photoType) {
        return ImmersiveMetadataScraper.extractBestDoubanLandscapeUrls(photosJson, photoType);
    }

    static boolean matchesBingLandscapeCaption(
            String rawCap,
            String cleanTitle,
            int targetYear,
            boolean wantMotionComic,
            String imageUrl) {
        return ImmersiveMetadataScraper.matchesBingLandscapeCaption(
                rawCap, cleanTitle, targetYear, wantMotionComic, imageUrl);
    }

    final class Art extends ImageView {
        final Paint mask = new Paint(3);

        Art() {
            super(a);
        }

        @Override
        public void setImageBitmap(Bitmap b) {
            super.setImageBitmap(b);
            soften(b);
        }

        private final PorterDuffXfermode dstInMode =
                new PorterDuffXfermode(PorterDuff.Mode.DST_IN);
        private LinearGradient cachedHorizGrad;
        private LinearGradient cachedVertGrad;
        private int cachedGradW;
        private int cachedGradH;

        @Override
        protected void onDraw(Canvas canvas) {
            if (immersiveMode || getDrawable() == null) return;
            if (useLightweightBackdropDraw(android.os.Build.VERSION.SDK_INT, a.reduced)) {
                super.onDraw(canvas);
                return;
            }
            int w = getWidth();
            int h = getHeight();
            if (w != cachedGradW || h != cachedGradH || cachedHorizGrad == null || cachedVertGrad == null) {
                cachedGradW = w;
                cachedGradH = h;
                cachedHorizGrad =
                        new LinearGradient(
                                0,
                                0,
                                w,
                                0,
                                new int[] {0x00ffffff, 0xffffffff, 0xffffffff, 0x00ffffff},
                                new float[] {0, .07f, .78f, 1},
                                Shader.TileMode.CLAMP);
                cachedVertGrad =
                        new LinearGradient(
                                0,
                                0,
                                0,
                                h,
                                new int[] {0x00ffffff, 0xffffffff, 0xffffffff, 0x00ffffff},
                                new float[] {0, .06f, .86f, 1},
                                Shader.TileMode.CLAMP);
            }
            int save = canvas.saveLayer(0, 0, w, h, null);
            super.onDraw(canvas);
            mask.setXfermode(dstInMode);
            mask.setShader(cachedHorizGrad);
            canvas.drawRect(0, 0, w, h, mask);
            mask.setShader(cachedVertGrad);
            canvas.drawRect(0, 0, w, h, mask);
            mask.setXfermode(null);
            mask.setShader(null);
            canvas.restoreToCount(save);
        }
    }

    static float computeBackdropScrollProgress(int scrollY, float collapseRange) {
        return Math.max(0f, Math.min(1f, scrollY / Math.max(1f, collapseRange)));
    }

    public final class Backdrop extends View {
        Bitmap bitmap;
        Bitmap rawBitmap;
        Bitmap wideBitmap;
        Bitmap wideBlurredBitmap;
        int ambientColor = 0xff090c14;
        float scrollProgress = 0f;
        boolean leftAlignedHero = false;
        final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final Paint maskPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint veilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint scrollVeilPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final RectF dstRect = new RectF();
        final RectF wingRect = new RectF();
        private int cachedShaderW = -1;
        private int cachedShaderH = -1;
        private int cachedShaderBg = 0;
        private boolean cachedShaderLeftAligned = false;
        LinearGradient cachedLeftVignette;
        LinearGradient cachedTopScrim;
        LinearGradient cachedBottomLock;

        Backdrop() {
            super(a);
            setTag("detail-backdrop");
            setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            maskPaint.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        }

        void ensureCachedShaders(int w, int h, float winH, int bg) {
            if (cachedShaderW == w
                    && cachedShaderH == h
                    && cachedShaderBg == bg
                    && cachedShaderLeftAligned == leftAlignedHero
                    && cachedTopScrim != null
                    && cachedBottomLock != null) {
                return;
            }
            cachedShaderW = w;
            cachedShaderH = h;
            cachedShaderBg = bg;
            cachedShaderLeftAligned = leftAlignedHero;
            int r = Color.red(bg);
            int g = Color.green(bg);
            int b = Color.blue(bg);
            cachedLeftVignette =
                    leftAlignedHero
                            ? new LinearGradient(
                                    0,
                                    0,
                                    w * 0.74f,
                                    0,
                                    new int[] {
                                        Color.argb(236, r, g, b),
                                        Color.argb(204, r, g, b),
                                        Color.argb(122, r, g, b),
                                        Color.argb(28, r, g, b),
                                        Color.argb(0, r, g, b)
                                    },
                                    new float[] {0f, 0.30f, 0.56f, 0.82f, 1f},
                                    Shader.TileMode.CLAMP)
                            : null;
            cachedTopScrim =
                    new LinearGradient(
                            0,
                            0,
                            0,
                            h * 0.16f,
                            new int[] {0x70000000, 0x24000000, 0x00000000},
                            new float[] {0f, 0.55f, 1f},
                            Shader.TileMode.CLAMP);
            float fadeStart = leftAlignedHero ? winH * 0.42f : winH * 0.46f;
            cachedBottomLock =
                    new LinearGradient(
                            0,
                            fadeStart,
                            0,
                            winH,
                            new int[] {
                                Color.argb(0, r, g, b),
                                Color.argb(104, r, g, b),
                                Color.argb(220, r, g, b),
                                Color.argb(255, r, g, b)
                            },
                            new float[] {0f, 0.44f, 0.80f, 1f},
                            Shader.TileMode.CLAMP);
        }

        void setScrollOffset(int scrollY) {
            int h = getHeight();
            float collapseRange = h > 0 ? h * 0.42f : a.dp(240);
            float next = computeBackdropScrollProgress(scrollY, collapseRange);
            boolean boundarySnap =
                    (next == 0f && scrollProgress != 0f) || (next == 1f && scrollProgress != 1f);
            if (boundarySnap || Math.abs(next - scrollProgress) > 0.004f) {
                scrollProgress = next;
                invalidate();
            }
        }

        final RectF nonImmersiveDst = new RectF();

        @Override
        protected void onDraw(Canvas c) {
            KinoImmersiveBackdropRenderer.drawBackdrop(ImmersivePoster.this, this, c);
        }
    }
}
