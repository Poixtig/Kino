package com.pilipala.marcomovie;

import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Apple TV+ inspired immersive TV detail screen with a 3-tier inline DPAD workbench.
 *
 * <p>Layout hierarchy:
 * <ul>
 *   <li>Pinned top back bar ({@code detail-back}) with legibility scrim and scale-safe inset
 *   <li>Hero stage: {@code titleSlot} ({@code detail-title-slot}, ready for {@code
 *       TvArtisticTitleView}), unified nameplate badges, synopsis, and primary action row ({@code
 *       [▶ 续播/播放] [♡ 收藏] [⚙ 片头片尾/刮削] [☰ 选季]})
 *   <li>Tier 1: Warehouse / Source capsule rail ({@code detail-warehouse-switch} + streaming {@code
 *       detail-source:<siteKey>} pills)
 *   <li>Tier 2: Play line capsule rail ({@code detail-line:<idx>}) with focus-debounce & OK
 *   <li>Tier 3: Segmented episode grid ({@code 1-50}, {@code 51-100}, {@code 正序/倒序}, {@code
 *       EqualHeightEpisodeRow})
 *   <li>Display-only cast strip and optional related multi-season shelf
 * </ul>
 */
final class TvV17DetailScreen {
    interface Actions {
        void back();

        void play();

        void episodes();

        void favorite();

        void synopsis();
    }

    interface SourceSelectListener {
        void onSelect(TvDetailHost.SourceCandidate candidate);
    }

    /**
     * Pure-JVM testable model of the 3-tier inline workbench state and deterministic DPAD focus
     * navigation chain: {@code primary <-> tier1 <-> tier2 <-> tier3_controls <-> tier3_grid}.
     */
    static final class WorkbenchState {
        static final int SECTION_BACK = -1;
        static final int SECTION_PRIMARY = 0;
        static final int SECTION_TIER1 = 1;
        static final int SECTION_TIER2 = 2;
        static final int SECTION_TIER3_CONTROLS = 3;
        static final int SECTION_TIER3_GRID = 4;

        String warehouseLabel = "默认片库";
        final List<String> sourceKeys = new ArrayList<>();
        int activeSourceIdx = -1;
        int focusedTier1Idx = 0; // 0 = warehouse pill, >= 1 = sourceKeys.get(i - 1)

        int lineCount = 0;
        int activeLineIdx = 0;
        int focusedTier2Idx = 0;

        int totalEpisodes = 0;
        int pageSize = EpisodeSelection.SMALL_PAGE_SIZE;
        int activePage = 0;
        int columns = 5;
        boolean descending = false;
        int focusedTier3ControlIdx =
                0; // 0..pageCount-1 = ranges, pageCount = order, pageCount+1 = scrape
        int focusedEpisodeIndex = 0; // index within active page [0..pageItems-1]

        int currentSection = SECTION_PRIMARY;
        int focusedPrimaryIdx =
                0; // 0 = play, 1 = favorite, 2 = all-source-search, 3 = scrape, 4 = seasons
        int primaryCount = 4;

        void setSources(List<String> keys, int activeIdx) {
            sourceKeys.clear();
            if (keys != null) sourceKeys.addAll(keys);
            activeSourceIdx =
                    (activeIdx >= 0 && activeIdx < sourceKeys.size())
                            ? activeIdx
                            : (sourceKeys.isEmpty() ? -1 : 0);
            int maxTier1 = sourceKeys.size();
            if (focusedTier1Idx > maxTier1) focusedTier1Idx = Math.max(0, maxTier1);
        }

        void bindSource(int sourceIdx, int lines, int activeLine, int episodesOnLine, int cols) {
            if (sourceIdx >= 0 && sourceIdx < sourceKeys.size()) {
                activeSourceIdx = sourceIdx;
                focusedTier1Idx = sourceIdx + 1;
            }
            lineCount = Math.max(0, lines);
            activeLineIdx = lineCount > 0 ? Math.max(0, Math.min(activeLine, lineCount - 1)) : 0;
            focusedTier2Idx = activeLineIdx;
            totalEpisodes = Math.max(0, episodesOnLine);
            pageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
            columns = Math.max(1, cols);
            activePage = EpisodeSelection.boundPage(activePage, totalEpisodes);
            focusedEpisodeIndex = 0;
            focusedTier3ControlIdx = Math.min(activePage, Math.max(0, tier3ControlCount() - 1));
        }

        void selectLine(int lineIdx, int episodesOnLine, int page, int cols) {
            if (lineCount > 0) {
                activeLineIdx = Math.max(0, Math.min(lineIdx, lineCount - 1));
                focusedTier2Idx = activeLineIdx;
            }
            totalEpisodes = Math.max(0, episodesOnLine);
            pageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
            activePage = EpisodeSelection.boundPage(page, totalEpisodes);
            columns = Math.max(1, cols);
            focusedEpisodeIndex = 0;
            focusedTier3ControlIdx = Math.min(activePage, Math.max(0, tier3ControlCount() - 1));
        }

        int pageCount() {
            return totalEpisodes <= 0 ? 0 : (totalEpisodes + pageSize - 1) / pageSize;
        }

        int rangePillCount() {
            return totalEpisodes > pageSize ? pageCount() : 0;
        }

        int tier3ControlCount() {
            if (totalEpisodes <= 0) return 0;
            return rangePillCount() + 2; // range pills (if >50) + order + scrape
        }

        int currentPageItemCount() {
            if (totalEpisodes <= 0) return 0;
            int start = activePage * pageSize;
            return Math.max(0, Math.min(pageSize, totalEpisodes - start));
        }

        String currentFocusTag() {
            if (currentSection == SECTION_BACK) return "detail-back";
            if (currentSection == SECTION_PRIMARY) {
                if (focusedPrimaryIdx == 0) return "detail-play";
                if (focusedPrimaryIdx == 1) return "detail-favorite";
                if (focusedPrimaryIdx == 2) return "detail-all-source-search";
                if (focusedPrimaryIdx == 3) return "detail-scrape-trigger";
                return "detail-seasons-trigger";
            }
            if (currentSection == SECTION_TIER1) {
                if (focusedTier1Idx <= 0 || sourceKeys.isEmpty()) return "detail-warehouse-switch";
                int idx = Math.min(focusedTier1Idx - 1, sourceKeys.size() - 1);
                return "detail-source:" + sourceKeys.get(idx);
            }
            if (currentSection == SECTION_TIER2) {
                if (lineCount <= 0) return currentFocusTagFallbackAbove(SECTION_TIER2);
                int idx = Math.max(0, Math.min(focusedTier2Idx, lineCount - 1));
                return "detail-line:" + idx;
            }
            if (currentSection == SECTION_TIER3_CONTROLS) {
                int ranges = rangePillCount();
                int idx =
                        Math.max(
                                0,
                                Math.min(
                                        focusedTier3ControlIdx,
                                        Math.max(0, tier3ControlCount() - 1)));
                if (idx < ranges) return "episodes-range:" + idx;
                if (idx == ranges) return "episodes-order";
                return "episodes-scrape";
            }
            int items = currentPageItemCount();
            if (items <= 0) return currentFocusTagFallbackAbove(SECTION_TIER3_GRID);
            int idx = Math.max(0, Math.min(focusedEpisodeIndex, items - 1));
            return "episode:" + activeLineIdx + ":" + (activePage * pageSize + idx);
        }

        private String currentFocusTagFallbackAbove(int failedSection) {
            if (failedSection > SECTION_TIER2 && lineCount > 0) {
                return "detail-line:" + Math.max(0, Math.min(activeLineIdx, lineCount - 1));
            }
            return "detail-warehouse-switch";
        }

        void moveDown() {
            if (currentSection == SECTION_BACK) {
                currentSection = SECTION_PRIMARY;
            } else if (currentSection == SECTION_PRIMARY) {
                currentSection = SECTION_TIER1;
                focusedTier1Idx =
                        activeSourceIdx >= 0 && activeSourceIdx < sourceKeys.size()
                                ? activeSourceIdx + 1
                                : 0;
            } else if (currentSection == SECTION_TIER1) {
                if (lineCount > 0) {
                    currentSection = SECTION_TIER2;
                    focusedTier2Idx = Math.max(0, Math.min(activeLineIdx, lineCount - 1));
                } else if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS;
                } else if (currentPageItemCount() > 0) {
                    currentSection = SECTION_TIER3_GRID;
                }
            } else if (currentSection == SECTION_TIER2) {
                if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS;
                    focusedTier3ControlIdx =
                            rangePillCount() > 0 ? Math.min(activePage, rangePillCount() - 1) : 0;
                } else if (currentPageItemCount() > 0) {
                    currentSection = SECTION_TIER3_GRID;
                    focusedEpisodeIndex = 0;
                }
            } else if (currentSection == SECTION_TIER3_CONTROLS) {
                if (currentPageItemCount() > 0) {
                    currentSection = SECTION_TIER3_GRID;
                    focusedEpisodeIndex = Math.min(focusedEpisodeIndex, currentPageItemCount() - 1);
                }
            } else if (currentSection == SECTION_TIER3_GRID) {
                int items = currentPageItemCount();
                int next = focusedEpisodeIndex + columns;
                if (next < items) {
                    focusedEpisodeIndex = next;
                } else {
                    int row = focusedEpisodeIndex / columns;
                    int lastRow = Math.max(0, (items - 1) / columns);
                    if (row < lastRow) {
                        focusedEpisodeIndex = items - 1;
                    }
                }
            }
        }

        void moveUp() {
            if (currentSection == SECTION_TIER3_GRID) {
                int prev = focusedEpisodeIndex - columns;
                if (prev >= 0) {
                    focusedEpisodeIndex = prev;
                } else if (tier3ControlCount() > 0) {
                    currentSection = SECTION_TIER3_CONTROLS;
                } else if (lineCount > 0) {
                    currentSection = SECTION_TIER2;
                } else {
                    currentSection = SECTION_TIER1;
                }
            } else if (currentSection == SECTION_TIER3_CONTROLS) {
                if (lineCount > 0) {
                    currentSection = SECTION_TIER2;
                } else {
                    currentSection = SECTION_TIER1;
                }
            } else if (currentSection == SECTION_TIER2) {
                currentSection = SECTION_TIER1;
            } else if (currentSection == SECTION_TIER1) {
                currentSection = SECTION_PRIMARY;
            } else if (currentSection == SECTION_PRIMARY) {
                currentSection = SECTION_BACK;
            }
        }

        void moveLeft() {
            if (currentSection == SECTION_PRIMARY) {
                focusedPrimaryIdx = Math.max(0, focusedPrimaryIdx - 1);
            } else if (currentSection == SECTION_TIER1) {
                focusedTier1Idx = Math.max(0, focusedTier1Idx - 1);
            } else if (currentSection == SECTION_TIER2) {
                focusedTier2Idx = Math.max(0, focusedTier2Idx - 1);
            } else if (currentSection == SECTION_TIER3_CONTROLS) {
                focusedTier3ControlIdx = Math.max(0, focusedTier3ControlIdx - 1);
            } else if (currentSection == SECTION_TIER3_GRID) {
                int col = focusedEpisodeIndex % columns;
                if (col > 0) focusedEpisodeIndex--;
            }
        }

        void moveRight() {
            if (currentSection == SECTION_PRIMARY) {
                focusedPrimaryIdx = Math.min(Math.max(0, primaryCount - 1), focusedPrimaryIdx + 1);
            } else if (currentSection == SECTION_TIER1) {
                focusedTier1Idx = Math.min(sourceKeys.size(), focusedTier1Idx + 1);
            } else if (currentSection == SECTION_TIER2) {
                if (lineCount > 0) focusedTier2Idx = Math.min(lineCount - 1, focusedTier2Idx + 1);
            } else if (currentSection == SECTION_TIER3_CONTROLS) {
                int max = Math.max(0, tier3ControlCount() - 1);
                focusedTier3ControlIdx = Math.min(max, focusedTier3ControlIdx + 1);
            } else if (currentSection == SECTION_TIER3_GRID) {
                int items = currentPageItemCount();
                int col = focusedEpisodeIndex % columns;
                if (col < columns - 1 && focusedEpisodeIndex + 1 < items) {
                    focusedEpisodeIndex++;
                }
            }
        }
    }

    static int[] computeDetailLogoMaxBoundsDp(int windowHeightPx, float density) {
        float safeDensity = Math.max(1f, density);
        float heightDp = Math.max(360f, windowHeightPx / safeDensity);
        if (heightDp >= 510f) return new int[] {540, 118};
        if (heightDp >= 465f) return new int[] {480, 102};
        return new int[] {440, 88};
    }

    static int computeBreathingHeightPx(int windowHeightPx, int topInsetPx, float density) {
        float safeDensity = Math.max(1f, density);
        float heightDp = Math.max(360f, windowHeightPx / safeDensity);
        int minTopClearancePx = Math.max(0, topInsetPx) + Math.round(12f * safeDensity);
        float ratio = heightDp >= 500f ? 0.355f : 0.295f;
        int targetTitleTopPx = Math.round(Math.max(0, windowHeightPx) * ratio);
        int maxCapPx = Math.round((heightDp >= 500f ? 252f : 192f) * safeDensity);
        return Math.max(minTopClearancePx, Math.min(maxCapPx, targetTitleTopPx));
    }

    static int computeBottomAnchoredInnerBreathingPx(
            int scrollViewportH, int heroHeightPx, int minInnerGapPx, int bottomMarginPx) {
        int safeMin = Math.max(0, minInnerGapPx);
        if (scrollViewportH <= 0 || heroHeightPx <= 0) return safeMin;
        int maxInner = Math.max(safeMin, Math.round(scrollViewportH * 0.56f));
        int target = scrollViewportH - heroHeightPx - Math.max(0, bottomMarginPx);
        return Math.max(safeMin, Math.min(maxInner, target));
    }

    static int computeWorkbenchFoldGapPx(
            int scrollViewportH, int heroBottomPx, int minGapPx, int maxExtraGapPx) {
        int safeMin = Math.max(0, minGapPx);
        if (scrollViewportH <= 0 || heroBottomPx <= 0) return safeMin;
        int needed = scrollViewportH - heroBottomPx;
        int clampedExtra = Math.max(0, Math.min(Math.max(0, maxExtraGapPx), needed - safeMin));
        return safeMin + clampedExtra;
    }

    static float computeScrollCueAlpha(int scrollY, int fadeRangePx) {
        if (scrollY <= 0) return 1f;
        int range = Math.max(1, fadeRangePx);
        float progress = Math.min(1f, scrollY / (float) range);
        float rem = 1f - progress;
        return rem * rem;
    }

    static int computeScrollTopMarginPx(int topInsetPx) {
        return Math.max(0, topInsetPx);
    }

    static int computeInnerBreathingHeightPx(int windowHeightPx, int topInsetPx, float density) {
        float safeDensity = Math.max(1f, density);
        int totalFromScreenTop = computeBreathingHeightPx(windowHeightPx, topInsetPx, safeDensity);
        int scrollTop = computeScrollTopMarginPx(topInsetPx);
        int minInnerGap = Math.round(12f * safeDensity);
        return Math.max(minInnerGap, totalFromScreenTop - scrollTop);
    }

    private static final int[] AVATAR_ACCENTS = {
        0xff2b4c6f, 0xff4b3a69, 0xff28544b, 0xff6b4431, 0xff3b4c63, 0xff5a374b
    };

    final FrameLayout view;
    final ImmersivePoster cover;
    final LinearLayout seasonHost;
    final FrameLayout topBarContainer;
    final View topScrim;
    final Button back;
    final Button play;
    final Button episodesBtn;
    final Button seasonsBtn;
    final Button scrapeBtn;
    final Button allSourceSearchBtn;
    final Button switchSourceBtn;
    final Button favorite;
    final TextView episodeFileView;
    final TextView historyView;
    final TextView statusView;
    final TvScrollView scroll;
    final LinearLayout content;
    final WorkbenchState workbenchState = new WorkbenchState();

    private final MainActivity host;
    private final int heroWidthPx;
    private final FrameLayout titleSlot;
    private final TextView fallbackTitleView;
    private final View breathingRoom;
    private final MediaBadgeView.BadgeFlowLayout nameplateRow;
    private final MediaBadgeView.BadgeFlowLayout ratingsRow;
    private final TextView synopsisView;
    private final Button synopsisMoreBtn;
    private final LinearLayout buttonsRow;
    private final LinearLayout scrollCueView;
    private final View scrollCueArrow;
    private android.animation.ObjectAnimator scrollCueBobAnim;

    private final LinearLayout workbenchHost;
    private final LinearLayout tier1Section;
    private final TextView tier1StatusView;
    private final HorizontalScrollView tier1Scroll;
    private final LinearLayout tier1Row;
    private final Button warehousePill;

    private final LinearLayout tier2Section;
    private final TextView tier2CountView;
    private final Button preferredLineBtn;
    private final HorizontalScrollView tier2Scroll;
    private final LinearLayout tier2Row;

    private final LinearLayout tier3Section;
    private final TextView tier3CountView;
    private final HorizontalScrollView tier3ControlScroll;
    private final LinearLayout tier3ControlStrip;
    private final LinearLayout tier3Cells;

    private static final ViewOutlineProvider OVAL_OUTLINE =
            new ViewOutlineProvider() {
                @Override
                public void getOutline(View v, Outline outline) {
                    outline.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            };

    private final LinearLayout castSection;
    private final RecyclerView castList;
    private final CastStripAdapter castAdapter;

    private int topBarSafeInsetPx;
    private View artisticTitleView;
    private String headerTitleText = "";
    private String headerSubtitleText = "";
    private String headerYearText = "";
    private String resolvedSeasonYear = "";
    private volatile TvTmdbArtworkClient.ArtworkResult resolvedTmdbArtwork;
    private volatile String cloudSkipBadgeSource = "";
    private final java.util.concurrent.ConcurrentHashMap<Integer, String> autoTmdbEpisodeTitles =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> fetchedTmdbSeasonKeys =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());
    private String headerLogoUrl = "";
    private String lastOverrideBackdrop = "";

    private Cms.Site site;
    private Cms.Video video;
    private Runnable seasonsAction;
    private Runnable scrapeAction;
    private Runnable allSourceSearchAction;
    private boolean pendingRetryBusy;
    private boolean heroRetriesSource;
    private Runnable switchSourceAction;
    private Runnable warehouseSwitchAction;
    private SourceSelectListener sourceSelectListener;
    private Runnable onLineStateChanged;
    private ImmersivePoster.SubjectDetails officialDetails;
    private int detectedSeasonCount;
    private double resolvedDouban = 0.0;
    private int resolvedRt = -1;
    private double resolvedImdb = 0.0;
    private double resolvedTmdb = 0.0;
    private int resolvedPopcorn = -1;
    private int resolvedMetacritic = -1;
    private WatchHistory.Entry currentBookmark;

    private final List<TvDetailHost.SourceCandidate> sourceCandidates = new ArrayList<>();
    private final List<Button> tier1Buttons = new ArrayList<>();
    private final List<Button> tier2Buttons = new ArrayList<>();
    private final List<Button> tier3ControlButtons = new ArrayList<>();
    private final List<List<View>> tier3GridRows = new ArrayList<>();
    private View lastFocusedEpisodeCard;
    private int activeInlineLineIdx = 0;
    private int activeInlinePage = 0;
    private long lastTier2HorizontalDpadTime = 0L;
    private int lastFocusedPrimaryId = View.NO_ID;
    private int lastFocusedTier1Id = View.NO_ID;
    private int lastFocusedTier2Id = View.NO_ID;
    private boolean suppressBackScrollOnFocus = false;
    private boolean autoPlayDetailTriggered = false;
    private boolean artworkEnabled = true;
    private Runnable syncFoldLayoutAction;

    TvV17DetailScreen(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            String verifiedBackdrop,
            boolean isFavorite,
            boolean playEnabled,
            String playLabel,
            String episodesButtonLabel,
            String episodeFileCaption,
            String historyCaption,
            Actions actions) {
        this(
                a,
                site,
                video,
                verifiedBackdrop,
                null,
                isFavorite,
                playEnabled,
                playLabel,
                episodesButtonLabel,
                episodeFileCaption,
                historyCaption,
                actions);
    }

    TvV17DetailScreen(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            String verifiedBackdrop,
            String verifiedLogoUrl,
            boolean isFavorite,
            boolean playEnabled,
            String playLabel,
            String episodesButtonLabel,
            String episodeFileCaption,
            String historyCaption,
            Actions actions) {
        if (a == null || site == null || video == null || actions == null)
            throw new IllegalArgumentException();
        this.host = a;
        this.site = site;
        this.video = video;

        boolean showArtwork = a.prefs.getBoolean(Prefs.TV_DETAIL_ARTWORK, true);
        this.artworkEnabled = showArtwork;
        int initialAmbient = MobileDetailScreen.defaultAmbientForTitle(video.title);
        view = new FrameLayout(a);
        view.setTag("tv-v17-detail");
        view.setBackgroundColor(initialAmbient);

        // Full-bleed cinema backdrop with Apple TV+ left-aligned directional vignette
        cover = new ImmersivePoster(a, "detail-cover");
        cover.immersiveMode = true;
        cover.setVideoIdentity(site.key, video);
        SeriesScrapeStore.OverrideRecord initScrapeOv =
                SeriesScrapeStore.load(a, site.key, video.id, video.title, video.year);
        if (initScrapeOv != null && !initScrapeOv.backdropUrl.isEmpty()) {
            lastOverrideBackdrop = initScrapeOv.backdropUrl;
        }
        cover.backdrop.setTag("detail-backdrop");
        cover.backdrop.leftAlignedHero = true;
        final View backdropScrollVeil = new View(a);
        backdropScrollVeil.setTag("detail-backdrop-scroll-veil");
        backdropScrollVeil.setBackgroundColor(initialAmbient);
        backdropScrollVeil.setAlpha(0f);
        backdropScrollVeil.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        cover.backdrop.ambientColor = initialAmbient;
        cover.onAmbientChanged =
                color -> {
                    view.setBackgroundColor(color);
                    backdropScrollVeil.setBackgroundColor(color);
                };
        view.addView(cover.backdrop, new FrameLayout.LayoutParams(-1, -1));
        view.addView(backdropScrollVeil, new FrameLayout.LayoutParams(-1, -1));
        view.addView(
                cover,
                new FrameLayout.LayoutParams(a.dp(260), a.dp(390), Gravity.TOP | Gravity.START));

        if (!showArtwork) {
            cover.setVisibility(View.GONE);
            cover.backdrop.setVisibility(View.GONE);
            backdropScrollVeil.setVisibility(View.GONE);
        }
        scroll = new TvScrollView(a);
        scroll.setTag("detail-scroll");
        scroll.readingMode = true;
        scroll.setFillViewport(true);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        scroll.setVerticalScrollBarEnabled(false);
        final android.view.ViewTreeObserver.OnScrollChangedListener backdropScrollSync =
                () -> {
                    int sy = scroll.getScrollY();
                    if (showArtwork) {
                        int bh = cover.backdrop.getHeight();
                        float collapseRange = bh > 0 ? bh * 0.42f : a.dp(240);
                        float progress =
                                ImmersivePoster.computeBackdropScrollProgress(sy, collapseRange);
                        float targetAlpha = Math.min(0.94f, progress * 0.94f);
                        if (Math.abs(backdropScrollVeil.getAlpha() - targetAlpha) > 0.004f) {
                            backdropScrollVeil.setAlpha(targetAlpha);
                        }
                    }
                    updateScrollCueForScrollY(sy);
                };
        scroll.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        android.view.ViewTreeObserver vto = v.getViewTreeObserver();
                        if (vto != null && vto.isAlive()) {
                            vto.removeOnScrollChangedListener(backdropScrollSync);
                            vto.addOnScrollChangedListener(backdropScrollSync);
                        }
                        updateScrollCueForScrollY(scroll.getScrollY());
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        android.view.ViewTreeObserver vto = v.getViewTreeObserver();
                        if (vto != null && vto.isAlive()) {
                            vto.removeOnScrollChangedListener(backdropScrollSync);
                        }
                        stopScrollCueBob();
                    }
                });
        if (scroll.isAttachedToWindow()) {
            try {
                android.view.ViewTreeObserver initScrollVto = scroll.getViewTreeObserver();
                if (initScrollVto != null && initScrollVto.isAlive()) {
                    initScrollVto.removeOnScrollChangedListener(backdropScrollSync);
                    initScrollVto.addOnScrollChangedListener(backdropScrollSync);
                }
            } catch (Throwable ignored) {
            }
        }
        topBarSafeInsetPx = a.dp(66);
        FrameLayout.LayoutParams scrollLp = new FrameLayout.LayoutParams(-1, -1);
        scrollLp.topMargin = computeScrollTopMarginPx(topBarSafeInsetPx);
        view.addView(scroll, scrollLp);

        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        float screenWidthDp = a.windowWidth() / density;
        int sidePadDp = heroSidePaddingDp(screenWidthDp);
        content = new TvScrollView.ViewportLinearLayout(a, scroll);
        content.setPadding(a.dp(sidePadDp), 0, a.dp(sidePadDp), a.dp(64));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        scroll.addView(content, new ScrollView.LayoutParams(-1, -2));

        // Pinned top bar + top legibility scrim above scroll (scroll clipped below
        // topBarSafeInsetPx)
        topScrim = new View(a);
        topScrim.setFocusable(false);
        topScrim.setClickable(false);
        GradientDrawable scrimBg =
                new GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        new int[] {0xba090c14, 0x55090c14, 0x00090c14});
        topScrim.setBackground(scrimBg);
        view.addView(
                topScrim,
                new FrameLayout.LayoutParams(-1, topBarSafeInsetPx + a.dp(18), Gravity.TOP));

        topBarContainer = new FrameLayout(a);
        topBarContainer.setTag("detail-top-bar");
        topBarContainer.setClipChildren(false);
        topBarContainer.setClipToPadding(false);
        topBarContainer.setPadding(a.dp(sidePadDp), a.dp(18), a.dp(sidePadDp), a.dp(10));
        back = DetailScreen.glassNavButton(a, "‹ 返回", "detail-back", false, actions::back);
        back.setId(View.generateViewId());
        topBarContainer.addView(
                back,
                new FrameLayout.LayoutParams(
                        -2, a.dp(38), Gravity.START | Gravity.CENTER_VERTICAL));
        final android.view.ViewTreeObserver.OnGlobalFocusChangeListener backFocusScrollSync =
                (oldFocus, newFocus) -> {
                    if (newFocus == back
                            && !suppressBackScrollOnFocus
                            && scroll.isAttachedToWindow()) {
                        scroll.moveTo(0);
                    }
                };
        topBarContainer.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        android.view.ViewTreeObserver vto = v.getViewTreeObserver();
                        if (vto != null && vto.isAlive()) {
                            vto.removeOnGlobalFocusChangeListener(backFocusScrollSync);
                            vto.addOnGlobalFocusChangeListener(backFocusScrollSync);
                        }
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        android.view.ViewTreeObserver vto = v.getViewTreeObserver();
                        if (vto != null && vto.isAlive()) {
                            vto.removeOnGlobalFocusChangeListener(backFocusScrollSync);
                        }
                    }
                });
        topBarContainer.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    int h = b - t;
                    if (h > 0 && h != topBarSafeInsetPx) {
                        setTopBarSafeInset(h);
                    }
                });
        view.addView(topBarContainer, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        int initialBreathingPx =
                computeInnerBreathingHeightPx(a.windowHeight(), topBarSafeInsetPx, density);
        breathingRoom = new View(a);
        breathingRoom.setTag("detail-top-breathing");
        content.addView(
                breathingRoom,
                new LinearLayout.LayoutParams(1, showArtwork ? initialBreathingPx : a.dp(12)));

        int maxHeroWidthDp = Math.max(220, Math.round(screenWidthDp) - sidePadDp * 2);
        int desiredHeroDp =
                Math.max(
                        Math.min(480, maxHeroWidthDp),
                        Math.min(760, Math.round(screenWidthDp * 0.66f)));
        heroWidthPx = a.dp(Math.min(maxHeroWidthDp, desiredHeroDp));
        LinearLayout heroColumn = a.vertical();
        heroColumn.setTag("detail-hero");
        heroColumn.setClipChildren(false);
        heroColumn.setClipToPadding(false);
        content.addView(heroColumn, new LinearLayout.LayoutParams(heroWidthPx, -2));
        scroll.pinnedTopFoldContainer = heroColumn;

        // 1. Title Slot (ready for R2 TvArtisticTitleView or fallback styled TextView)
        titleSlot = new FrameLayout(a);
        titleSlot.setTag("detail-title-slot");
        titleSlot.setClipChildren(false);
        titleSlot.setClipToPadding(false);

        fallbackTitleView = a.text(video.title == null ? "" : video.title, 42, 0xfff5f5f7);
        fallbackTitleView.setTag("detail-title");
        fallbackTitleView.setTypeface(null, Typeface.BOLD);
        fallbackTitleView.setMaxLines(2);
        fallbackTitleView.setEllipsize(TextUtils.TruncateAt.END);
        fallbackTitleView.setMaxWidth(heroWidthPx);
        fallbackTitleView.setLineSpacing(a.dp(2), 1.05f);
        if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(fallbackTitleView, a.dp(14), 0, a.dp(3), 0xb8000000);
        titleSlot.addView(
                fallbackTitleView,
                new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
        heroColumn.addView(titleSlot, new LinearLayout.LayoutParams(-1, -2));

        headerTitleText = video.title == null ? "" : video.title;
        headerSubtitleText = extractTitleSubtitle(video);
        headerYearText = video.year == null ? "" : video.year.trim();
        headerLogoUrl = verifiedLogoUrl == null ? "" : verifiedLogoUrl.trim();
        if (headerLogoUrl.isEmpty()) {
            String cachedLogo = ImmersivePoster.peekResolvedLogoUrl(a, site.key, video);
            if (cachedLogo != null && !cachedLogo.trim().isEmpty()) {
                headerLogoUrl = cachedLogo.trim();
            }
        }
        int[] detailLogoBounds = computeDetailLogoMaxBoundsDp(a.windowHeight(), density);
        TvArtisticTitleView artistic = new TvArtisticTitleView(a);
        artistic.setTag("detail-title");
        artistic.setCompactMode(false);
        artistic.setBaseTextSizeSp(42f);
        artistic.setMaxTextWidthPx(Math.max(a.dp(240), heroWidthPx - a.dp(16)));
        artistic.setMaxLogoBoundsDp(detailLogoBounds[0], detailLogoBounds[1]);
        setArtisticTitleView(artistic);
        setHeaderTitle(headerTitleText, headerSubtitleText, headerYearText, headerLogoUrl);

        // 2. Clean Metadata + Monochrome Spec Row
        nameplateRow = MediaBadgeView.createRow(a, "detail-nameplates", false);
        nameplateRow.setGapPx(a.dp(8));
        LinearLayout.LayoutParams nameplateLp = new LinearLayout.LayoutParams(-1, -2);
        nameplateLp.topMargin = a.dp(10);
        heroColumn.addView(nameplateRow, nameplateLp);

        // 2b. Dedicated Native Brand Ratings Row (IMDb / TMDB / 豆瓣 / 烂番茄 / 爆米花 / MC)
        ratingsRow = MediaBadgeView.createRow(a, "detail-ratings", false);
        ratingsRow.setGapPx(a.dp(14));
        LinearLayout.LayoutParams ratingsLp = new LinearLayout.LayoutParams(-1, -2);
        ratingsLp.topMargin = a.dp(8);
        heroColumn.addView(ratingsRow, ratingsLp);

        // 3. Plot Synopsis directly below nameplate badges, ABOVE primary action row
        String initialSynopsis = cleanSynopsisText(video.description);
        synopsisView = a.text(initialSynopsis, 13.5f, 0xd8e8edf7);
        synopsisView.setTag("detail-synopsis");
        synopsisView.setMaxLines(3);
        synopsisView.setEllipsize(TextUtils.TruncateAt.END);
        synopsisView.setLineSpacing(a.dp(2.5f), 1.15f);
        if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(synopsisView, a.dp(6), 0, a.dp(1), 0x80000000);
        synopsisView.setVisibility(initialSynopsis.isEmpty() ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams synopsisLp = new LinearLayout.LayoutParams(-1, -2);
        synopsisLp.topMargin = a.dp(10);
        heroColumn.addView(synopsisView, synopsisLp);

        synopsisMoreBtn =
                DetailScreen.glassNavButton(a, "查看完整简介 ›", "synopsis", false, actions::synopsis);
        synopsisMoreBtn.setId(View.generateViewId());
        synopsisMoreBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        synopsisMoreBtn.setMinHeight(a.dp(30));
        synopsisMoreBtn.setMinimumHeight(a.dp(30));
        synopsisMoreBtn.setPadding(a.dp(13), a.dp(4), a.dp(13), a.dp(4));
        synopsisMoreBtn.setVisibility(initialSynopsis.length() > 64 ? View.VISIBLE : View.GONE);
        synopsisMoreBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    DetailScreen.styleGlassButton(a, synopsisMoreBtn, focused, false);
                    if (focused && scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                        scroll.moveTo(0);
                    }
                });
        LinearLayout.LayoutParams moreLp = new LinearLayout.LayoutParams(-2, a.dp(30));
        moreLp.topMargin = a.dp(6);
        heroColumn.addView(synopsisMoreBtn, moreLp);

        // 4. Primary Action Row: [▶ 续播/播放] [♡ 收藏] [🔍 全源搜索] [⚙ 片头片尾/刮削] [☰ 选季]
        buttonsRow = a.row();
        buttonsRow.setTag("detail-primary-actions");
        buttonsRow.setGravity(Gravity.CENTER_VERTICAL);
        buttonsRow.setClipChildren(false);
        buttonsRow.setClipToPadding(false);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(-2, -2);
        buttonsLp.topMargin = a.dp(14);
        heroColumn.addView(buttonsRow, buttonsLp);

        play =
                DetailScreen.heroPlayButton(
                        a,
                        playLabel,
                        "detail-play",
                        () -> {
                            if (heroRetriesSource) retryPendingSource();
                            else actions.play();
                        });
        play.setId(View.generateViewId());
        play.setEnabled(playEnabled);
        play.setSingleLine(true);
        play.setEllipsize(TextUtils.TruncateAt.END);
        play.setMinWidth(a.dp(146));
        play.setMinimumWidth(a.dp(146));
        play.setMaxWidth(a.dp(226));
        play.setPadding(a.dp(22), 0, a.dp(22), 0);
        DetailScreen.styleHeroPlayButton(a, play, false);
        play.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedPrimaryId = play.getId();
                        if (scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                            scroll.moveTo(0);
                        }
                    }
                    DetailScreen.styleHeroPlayButton(a, play, focused);
                });
        buttonsRow.addView(play, new LinearLayout.LayoutParams(-2, a.dp(46)));

        favorite = a.button("♡ 收藏", "detail-favorite", actions::favorite);
        favorite.setId(View.generateViewId());
        favorite.setSingleLine(true);
        favorite.setEllipsize(TextUtils.TruncateAt.END);
        favorite.setMinWidth(0);
        favorite.setMinimumWidth(0);
        favorite.setMinHeight(a.dp(46));
        favorite.setMinimumHeight(a.dp(46));
        favorite.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        favorite.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedPrimaryId = favorite.getId();
                        if (scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                            scroll.moveTo(0);
                        }
                    }
                    styleHeartFavorite(focused, favorite.isSelected());
                });
        setFavorite(isFavorite);
        LinearLayout.LayoutParams favLp = new LinearLayout.LayoutParams(-2, a.dp(46));
        favLp.leftMargin = a.dp(10);
        buttonsRow.addView(favorite, favLp);

        allSourceSearchBtn =
                DetailScreen.glassNavButton(
                        a,
                        "全源搜索",
                        "detail-all-source-search",
                        false,
                        () -> {
                            if (allSourceSearchAction != null) {
                                allSourceSearchAction.run();
                            } else if (this.video != null
                                    && this.video.title != null
                                    && !this.video.title.trim().isEmpty()) {
                                TvDetailAllSourceSearchDialog.show(
                                        host, this.video.title, (s, v) -> host.openListing(s, v));
                            }
                        });
        allSourceSearchBtn.setId(View.generateViewId());
        allSourceSearchBtn.setCompoundDrawablesWithIntrinsicBounds(
                createVectorSearchIcon(a, a.dp(15), 0xf2ffffff), null, null, null);
        allSourceSearchBtn.setCompoundDrawablePadding(a.dp(6));
        allSourceSearchBtn.setSingleLine(true);
        allSourceSearchBtn.setEllipsize(TextUtils.TruncateAt.END);
        allSourceSearchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        allSourceSearchBtn.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10));
        DetailScreen.styleGlassButton(a, allSourceSearchBtn, false, false);
        allSourceSearchBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedPrimaryId = allSourceSearchBtn.getId();
                        if (scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                            scroll.moveTo(0);
                        }
                    }
                    DetailScreen.styleGlassButton(a, allSourceSearchBtn, focused, false);
                });
        LinearLayout.LayoutParams allSearchLp = new LinearLayout.LayoutParams(-2, a.dp(46));
        allSearchLp.leftMargin = a.dp(10);
        buttonsRow.addView(allSourceSearchBtn, allSearchLp);

        scrapeBtn =
                DetailScreen.glassNavButton(
                        a,
                        "纠偏",
                        "detail-scrape-trigger",
                        false,
                        () -> {
                            if (scrapeAction != null) scrapeAction.run();
                        });
        scrapeBtn.setId(View.generateViewId());
        scrapeBtn.setVisibility(View.GONE);
        scrapeBtn.setSingleLine(true);
        scrapeBtn.setEllipsize(TextUtils.TruncateAt.END);
        scrapeBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        scrapeBtn.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10));
        DetailScreen.styleGlassButton(a, scrapeBtn, false, false);
        scrapeBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedPrimaryId = scrapeBtn.getId();
                        if (scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                            scroll.moveTo(0);
                        }
                    }
                    DetailScreen.styleGlassButton(a, scrapeBtn, focused, false);
                });
        LinearLayout.LayoutParams scrapeBtnLp = new LinearLayout.LayoutParams(-2, a.dp(46));
        scrapeBtnLp.leftMargin = a.dp(10);
        buttonsRow.addView(scrapeBtn, scrapeBtnLp);

        seasonsBtn =
                DetailScreen.glassNavButton(
                        a,
                        "☰ 选季",
                        "detail-seasons-trigger",
                        false,
                        () -> {
                            if (seasonsAction != null) seasonsAction.run();
                        });
        seasonsBtn.setId(View.generateViewId());
        seasonsBtn.setVisibility(View.GONE);
        seasonsBtn.setSingleLine(true);
        seasonsBtn.setEllipsize(TextUtils.TruncateAt.END);
        seasonsBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        seasonsBtn.setPadding(a.dp(16), a.dp(10), a.dp(16), a.dp(10));
        DetailScreen.styleGlassButton(a, seasonsBtn, false, false);
        seasonsBtn.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedPrimaryId = seasonsBtn.getId();
                        if (scroll.getScrollY() > 0 && scroll.isAttachedToWindow()) {
                            scroll.moveTo(0);
                        }
                    }
                    DetailScreen.styleGlassButton(a, seasonsBtn, focused, false);
                });
        LinearLayout.LayoutParams seasonBtnLp = new LinearLayout.LayoutParams(-2, a.dp(46));
        seasonBtnLp.leftMargin = a.dp(10);
        buttonsRow.addView(seasonsBtn, seasonBtnLp);

        // Deprecated popup detour buttons kept GONE so inline 3-tier workbench owns
        // lines/sources/episodes
        episodesBtn =
                DetailScreen.glassNavButton(
                        a,
                        episodesButtonLabel,
                        "detail-episodes-trigger",
                        false,
                        actions::episodes);
        episodesBtn.setId(View.generateViewId());
        episodesBtn.setVisibility(View.GONE);

        switchSourceBtn =
                DetailScreen.glassNavButton(
                        a,
                        "⇄ 切换来源",
                        "detail-switch-source",
                        false,
                        () -> {
                            if (switchSourceAction != null) switchSourceAction.run();
                        });
        switchSourceBtn.setId(View.generateViewId());
        switchSourceBtn.setVisibility(View.GONE);

        // 5. Subtitle beneath primary actions showing last played route resource / progress
        episodeFileView =
                a.text(episodeFileCaption == null ? "" : episodeFileCaption, 12.5f, 0xb8ebebf5);
        episodeFileView.setTag("detail-episode-file");
        episodeFileView.setMaxLines(2);
        episodeFileView.setEllipsize(TextUtils.TruncateAt.END);
        episodeFileView.setLineSpacing(a.dp(2), 1.12f);
        if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(episodeFileView, a.dp(6), 0, a.dp(1), 0x80000000);
        episodeFileView.setVisibility(
                episodeFileView.getText().length() > 0 ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams fileLp = new LinearLayout.LayoutParams(-1, -2);
        fileLp.topMargin = a.dp(8);
        heroColumn.addView(episodeFileView, fileLp);

        historyView = a.text(historyCaption == null ? "" : historyCaption, 12, 0x9cd4dae8);
        historyView.setTag("detail-history");
        historyView.setVisibility(historyView.getText().length() > 0 ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams historyLp = new LinearLayout.LayoutParams(-1, -2);
        historyLp.topMargin = a.dp(3);
        heroColumn.addView(historyView, historyLp);

        statusView = a.text("", 12.5f, MainActivity.MUTED);
        statusView.setTag("detail-loading");
        statusView.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(-1, -2);
        statusLp.topMargin = a.dp(4);
        heroColumn.addView(statusView, statusLp);

        // 6. 3-Tier Inline Workbench (Warehouse/Sources -> Play Lines -> Segmented Episode Grid)
        // Starts cleanly below the first-fold viewport so the top fold showcases the enlarged
        // artistic title, metadata, synopsis, and the 4 primary buttons + right-side scroll cue.
        workbenchHost = a.vertical();
        workbenchHost.setTag("detail-workbench");
        workbenchHost.setClipChildren(false);
        workbenchHost.setClipToPadding(false);
        final LinearLayout.LayoutParams wbLp = new LinearLayout.LayoutParams(-1, -2);
        wbLp.topMargin = a.dp(28);
        content.addView(workbenchHost, wbLp);

        final Runnable syncWorkbenchFoldGap =
                () -> {
                    int foldH = scroll.getHeight();
                    int heroH = heroColumn.getHeight();
                    if (foldH <= 0 || heroH <= 0) return;
                    int effectiveHeroBottom = heroColumn.getBottom();
                    if (artworkEnabled) {
                        int minInnerGap = Math.max(a.dp(12), Math.round(12f * density));
                        int desiredInner =
                                computeBottomAnchoredInnerBreathingPx(
                                        foldH, heroH, minInnerGap, a.dp(14));
                        ViewGroup.LayoutParams brLp = breathingRoom.getLayoutParams();
                        if (brLp != null && Math.abs(brLp.height - desiredInner) >= a.dp(3)) {
                            brLp.height = desiredInner;
                            breathingRoom.setLayoutParams(brLp);
                            effectiveHeroBottom = desiredInner + heroH;
                        } else if (brLp != null) {
                            effectiveHeroBottom = brLp.height + heroH;
                        }
                    }
                    int desiredTop =
                            computeWorkbenchFoldGapPx(
                                    foldH, effectiveHeroBottom, a.dp(24), a.dp(120));
                    LinearLayout.LayoutParams cur =
                            (LinearLayout.LayoutParams) workbenchHost.getLayoutParams();
                    if (cur != null && Math.abs(cur.topMargin - desiredTop) >= a.dp(3)) {
                        cur.topMargin = desiredTop;
                        workbenchHost.setLayoutParams(cur);
                    }
                    boolean heroFocusedOrIdle =
                            heroColumn.hasFocus() || back.hasFocus() || view.findFocus() == null;
                    if (heroFocusedOrIdle
                            && effectiveHeroBottom <= foldH
                            && (scroll.getScrollY() > 0 || scroll.goal > 0)) {
                        scroll.moveTo(0);
                        updateScrollCueForScrollY(0);
                    }
                };
        this.syncFoldLayoutAction = syncWorkbenchFoldGap;
        heroColumn.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if ((b - t) != (ob - ot) || b != ob) {
                        heroColumn.post(syncWorkbenchFoldGap);
                    }
                });
        scroll.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, orr, ob) -> {
                    if ((b - t) != (ob - ot)) {
                        scroll.post(syncWorkbenchFoldGap);
                    }
                });

        // 7. Right-side Scroll-Down Cue ('向下滚动选集 ↓') anchored at lower-right corner,
        // smoothly fading out as soon as the user scrolls down to episodes & sources.
        scrollCueView = a.row();
        scrollCueView.setTag("detail-scroll-cue");
        scrollCueView.setGravity(Gravity.CENTER_VERTICAL);
        scrollCueView.setFocusable(false);
        scrollCueView.setClickable(false);
        scrollCueView.setClipChildren(false);
        scrollCueView.setClipToPadding(false);
        scrollCueView.setPadding(a.dp(14), a.dp(7), a.dp(14), a.dp(7));
        GradientDrawable cueBg = new GradientDrawable();
        cueBg.setColor(0x5c111622);
        cueBg.setCornerRadius(a.dp(999));
        cueBg.setStroke(Math.max(1, a.dp(1)), 0x36ffffff);
        scrollCueView.setBackground(cueBg);

        TextView cueLabel = a.text("向下滚动选集", 12f, 0xe8f5f5f7);
        cueLabel.setTag("detail-scroll-cue-label");
        cueLabel.setTypeface(null, Typeface.BOLD);
        cueLabel.setSingleLine(true);
        cueLabel.setIncludeFontPadding(false);
        if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(cueLabel, a.dp(4), 0, a.dp(1), 0x80000000);
        scrollCueView.addView(cueLabel, new LinearLayout.LayoutParams(-2, -2));

        scrollCueArrow = new ScrollCueArrowView(a);
        scrollCueArrow.setTag("detail-scroll-cue-arrow");
        LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(a.dp(13), a.dp(14));
        arrowLp.leftMargin = a.dp(6);
        scrollCueView.addView(scrollCueArrow, arrowLp);

        FrameLayout.LayoutParams cueLp =
                new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        cueLp.rightMargin = a.dp(sidePadDp);
        cueLp.bottomMargin = a.dp(14);
        view.addView(scrollCueView, cueLp);
        updateScrollCueForScrollY(0);

        // Tier 1: Warehouse & Streaming Source Capsule Rail
        tier1Section = a.vertical();
        tier1Section.setTag("detail-tier1-section");
        tier1Section.setClipChildren(false);
        tier1Section.setClipToPadding(false);
        workbenchHost.addView(tier1Section, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tier1Header = a.row();
        tier1Header.setGravity(Gravity.CENTER_VERTICAL);
        TextView tier1Title = a.text("片源仓库", 13.5f, 0xd8f5f5f7);
        tier1Title.setTypeface(null, Typeface.BOLD);
        tier1Header.addView(tier1Title, new LinearLayout.LayoutParams(-2, -2));
        tier1StatusView = a.text("", 12f, 0x99d4dae8);
        tier1StatusView.setTag("detail-tier1-status");
        tier1StatusView.setSingleLine(true);
        tier1StatusView.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams t1StatusLp = new LinearLayout.LayoutParams(0, -2, 1f);
        t1StatusLp.leftMargin = a.dp(12);
        tier1Header.addView(tier1StatusView, t1StatusLp);
        tier1Section.addView(tier1Header, new LinearLayout.LayoutParams(-1, -2));

        tier1Scroll = new HorizontalScrollView(a);
        tier1Scroll.setTag("detail-tier1-scroll");
        tier1Scroll.setHorizontalScrollBarEnabled(false);
        tier1Scroll.setClipChildren(false);
        tier1Scroll.setClipToPadding(false);
        tier1Scroll.setPadding(0, a.dp(6), 0, a.dp(8));
        tier1Row = a.row();
        tier1Row.setTag("detail-tier1-rail");
        tier1Row.setGravity(Gravity.CENTER_VERTICAL);
        tier1Row.setClipChildren(false);
        tier1Row.setClipToPadding(false);
        tier1Row.setPadding(0, a.dp(2), a.dp(24), a.dp(2));
        tier1Scroll.addView(tier1Row, new FrameLayout.LayoutParams(-2, -2));
        tier1Section.addView(tier1Scroll, new LinearLayout.LayoutParams(-1, -2));

        warehousePill =
                a.button(
                        "⌂ 换仓 · 默认片库 ▾",
                        "detail-warehouse-switch",
                        () -> {
                            if (warehouseSwitchAction != null) warehouseSwitchAction.run();
                        });
        warehousePill.setId(View.generateViewId());
        warehousePill.setSingleLine(true);
        warehousePill.setEllipsize(TextUtils.TruncateAt.END);
        warehousePill.setMaxWidth(a.dp(250));
        warehousePill.setMinWidth(0);
        warehousePill.setMinimumWidth(0);
        warehousePill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        warehousePill.setMinHeight(a.dp(40));
        warehousePill.setMinimumHeight(a.dp(40));
        styleWarehousePill(false);
        warehousePill.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) {
                        lastFocusedTier1Id = warehousePill.getId();
                        ensureHorizontalReveal(tier1Scroll, warehousePill);
                    }
                    styleWarehousePill(focused);
                });

        // Tier 2: Play Line Capsule Rail
        tier2Section = a.vertical();
        tier2Section.setTag("detail-tier2-section");
        tier2Section.setClipChildren(false);
        tier2Section.setClipToPadding(false);
        tier2Section.setVisibility(View.GONE);
        LinearLayout.LayoutParams t2SecLp = new LinearLayout.LayoutParams(-1, -2);
        t2SecLp.topMargin = a.dp(10);
        workbenchHost.addView(tier2Section, t2SecLp);

        LinearLayout tier2Header = a.row();
        tier2Header.setGravity(Gravity.CENTER_VERTICAL);
        TextView tier2Title = a.text("播放线路", 13.5f, 0xd8f5f5f7);
        tier2Title.setTypeface(null, Typeface.BOLD);
        tier2Header.addView(tier2Title);
        tier2CountView = a.text("", 12f, 0x99d4dae8);
        LinearLayout.LayoutParams t2CntLp = new LinearLayout.LayoutParams(0, -2, 1f);
        t2CntLp.leftMargin = a.dp(10);
        tier2Header.addView(tier2CountView, t2CntLp);
        preferredLineBtn =
                DetailScreen.makeCompactShelfAction(
                        a,
                        "★ 默认线路",
                        "line-preferred",
                        false,
                        () -> {
                            if (this.video == null
                                    || this.video.lines == null
                                    || this.video.lines.isEmpty()) return;
                            SourcePreferences.chooseLine(
                                    a,
                                    this.video,
                                    () -> {
                                        int targetIdx = SourcePreferences.lineIndex(a, this.video);
                                        selectInlineLine(
                                                targetIdx, 0, true, "detail-line:" + targetIdx);
                                    });
                        });
        preferredLineBtn.setId(View.generateViewId());
        tier2Header.addView(preferredLineBtn);
        tier2Section.addView(tier2Header, new LinearLayout.LayoutParams(-1, -2));

        tier2Scroll = new HorizontalScrollView(a);
        tier2Scroll.setTag("detail-tier2-scroll");
        tier2Scroll.setHorizontalScrollBarEnabled(false);
        tier2Scroll.setClipChildren(false);
        tier2Scroll.setClipToPadding(false);
        tier2Scroll.setPadding(0, a.dp(6), 0, a.dp(8));
        tier2Row = a.row();
        tier2Row.setTag("detail-tier2-rail");
        tier2Row.setGravity(Gravity.CENTER_VERTICAL);
        tier2Row.setClipChildren(false);
        tier2Row.setClipToPadding(false);
        tier2Row.setPadding(0, a.dp(2), a.dp(24), a.dp(2));
        tier2Scroll.addView(tier2Row, new FrameLayout.LayoutParams(-2, -2));
        tier2Section.addView(tier2Scroll, new LinearLayout.LayoutParams(-1, -2));

        // Tier 3: Segmented Episode Grid
        tier3Section = a.vertical();
        tier3Section.setTag("detail-tier3-episodes");
        tier3Section.setClipChildren(false);
        tier3Section.setClipToPadding(false);
        tier3Section.setVisibility(View.GONE);
        LinearLayout.LayoutParams t3SecLp = new LinearLayout.LayoutParams(-1, -2);
        t3SecLp.topMargin = a.dp(10);
        workbenchHost.addView(tier3Section, t3SecLp);

        LinearLayout tier3Header = a.row();
        tier3Header.setGravity(Gravity.CENTER_VERTICAL);
        TextView tier3Title = a.text("选集", 13.5f, 0xd8f5f5f7);
        tier3Title.setTypeface(null, Typeface.BOLD);
        tier3Header.addView(tier3Title);
        tier3CountView = a.text("", 12f, 0x99d4dae8);
        LinearLayout.LayoutParams t3CntLp = new LinearLayout.LayoutParams(0, -2, 1f);
        t3CntLp.leftMargin = a.dp(10);
        tier3Header.addView(tier3CountView, t3CntLp);
        tier3Section.addView(tier3Header, new LinearLayout.LayoutParams(-1, -2));

        tier3ControlScroll = new HorizontalScrollView(a);
        tier3ControlScroll.setTag("detail-tier3-controls-scroll");
        tier3ControlScroll.setHorizontalScrollBarEnabled(false);
        tier3ControlScroll.setClipChildren(false);
        tier3ControlScroll.setClipToPadding(false);
        tier3ControlScroll.setPadding(0, a.dp(6), 0, a.dp(8));
        tier3ControlStrip = a.row();
        tier3ControlStrip.setTag("detail-tier3-controls");
        tier3ControlStrip.setGravity(Gravity.CENTER_VERTICAL);
        tier3ControlStrip.setClipChildren(false);
        tier3ControlStrip.setClipToPadding(false);
        tier3ControlStrip.setPadding(0, a.dp(2), a.dp(24), a.dp(2));
        tier3ControlScroll.addView(tier3ControlStrip, new FrameLayout.LayoutParams(-2, -2));
        tier3Section.addView(tier3ControlScroll, new LinearLayout.LayoutParams(-1, -2));

        tier3Cells = a.vertical();
        tier3Cells.setTag("detail-tier3-grid");
        tier3Cells.setClipChildren(false);
        tier3Cells.setClipToPadding(false);
        tier3Section.addView(tier3Cells, new LinearLayout.LayoutParams(-1, -2));
        tier3Cells.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (r <= l
                            || r - l == or - ol
                            || workbenchState.totalEpisodes == 0
                            || !host.prefs.getBoolean(Prefs.TV_EPISODE_CARDS, true)
                            || DetailScreen.episodeColumns(host, r - l) == workbenchState.columns)
                        return;
                    v.post(
                            () -> {
                                if (!v.isAttachedToWindow()
                                        || !tier3Section.isShown()
                                        || DetailScreen.episodeColumns(host, v.getWidth())
                                                == workbenchState.columns) return;
                                View focused = tier3Section.findFocus();
                                String keep =
                                        focused != null && focused.getTag() instanceof String
                                                ? (String) focused.getTag()
                                                : null;
                                renderTier3Episodes(keep);
                                wireWorkbenchFocusLinks();
                                View target =
                                        keep == null ? null : tier3Section.findViewWithTag(keep);
                                if (target != null && !target.hasFocus()) target.requestFocus();
                            });
                });

        // 7. Display-Only Cast Strip
        castSection = a.vertical();
        castSection.setTag("detail-cast-section");
        castSection.setFocusable(false);
        castSection.setFocusableInTouchMode(false);
        castSection.setClickable(false);
        castSection.setClipChildren(false);
        castSection.setClipToPadding(false);
        LinearLayout.LayoutParams castSecLp = new LinearLayout.LayoutParams(-1, -2);
        castSecLp.topMargin = a.dp(24);
        content.addView(castSection, castSecLp);

        TextView castLabel = a.text("演职员", 13.5f, 0xb8ebebf5);
        castLabel.setTypeface(null, Typeface.BOLD);
        castSection.addView(castLabel, new LinearLayout.LayoutParams(-2, -2));

        castList = new RecyclerView(a);
        castList.setTag("detail-cast-strip");
        castList.setHorizontalScrollBarEnabled(false);
        castList.setOverScrollMode(View.OVER_SCROLL_NEVER);
        castList.setFocusable(false);
        castList.setFocusableInTouchMode(false);
        castList.setClickable(false);
        castList.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        castList.setClipChildren(false);
        castList.setClipToPadding(false);
        castList.setItemAnimator(null);
        castList.setItemViewCacheSize(2);
        castList.setPadding(0, a.dp(12), 0, a.dp(6));
        castList.setLayoutManager(
                new LinearLayoutManager(a, LinearLayoutManager.HORIZONTAL, false));
        castAdapter = new CastStripAdapter();
        castList.setAdapter(castAdapter);
        castSection.addView(castList, new LinearLayout.LayoutParams(-1, a.dp(128)));

        // 8. Related Multi-Season Shelf
        seasonHost = a.vertical();
        seasonHost.setTag("detail-seasons");
        seasonHost.setClipChildren(false);
        seasonHost.setClipToPadding(false);
        LinearLayout.LayoutParams seasonLp = new LinearLayout.LayoutParams(-1, -2);
        seasonLp.topMargin = a.dp(22);
        content.addView(seasonHost, seasonLp);

        refreshTier1Rail();
        rebuildInlineLineAndEpisodeTiers(null);
        wireWorkbenchFocusLinks();
        applyRatings(0.0, -1);
        rebuildNameplateBadges();
        populateCast(ImmersivePoster.parseCastNamesFallback(video.director, video.actor));

        boolean likelyTv = ImmersivePoster.likelySeries(video);
        String artwork =
                verifiedBackdrop != null && !verifiedBackdrop.trim().isEmpty()
                        ? verifiedBackdrop.trim()
                        : video.poster;
        cover.setSourceVideo(video);
        cover.setKnownBackdropUrl(video.backdrop);
        cover.setArtworkAltTitles(ImmersivePoster.collectArtworkAltTitles(video, officialDetails));
        cover.onLogoResolved =
                logoUrl -> {
                    if (logoUrl != null && !logoUrl.trim().isEmpty() && headerLogoUrl.isEmpty()) {
                        setTitleLogoUrl(logoUrl);
                    }
                };
        if (showArtwork) {
            cover.load(
                    artwork, video.title, video.year, video.actor, video.director, true, likelyTv);
        }

        fetchMdbListRatings(null, null);

        ImmersivePoster.resolveSubjectDetails(
                a,
                video,
                details -> {
                    if (details == null) return;
                    officialDetails = details;
                    if (details.doubanScore >= 2.0 || details.rtPercent > 0) {
                        applyRatings(details.doubanScore, details.rtPercent);
                    } else {
                        rebuildNameplateBadges();
                    }
                    // Anchor cross-platform ratings (IMDb/TMDB/RT/Popcorn/MC) using Douban's full metadata
                    // (year, countries, genres, originalTitle, episodesCount) whenever not yet populated
                    if (resolvedImdb < 1.0 && resolvedTmdb < 1.0 && resolvedMetacritic <= 0) {
                        fetchMdbListRatings(null, details);
                    }
                    String existingSynopsis = cleanSynopsisText(this.video.description);
                    if (!details.intro.isEmpty()
                            && (existingSynopsis.isEmpty() || existingSynopsis.length() < 18)) {
                        this.video.description = details.intro;
                        updateSynopsisText(details.intro);
                    }
                    if (!details.cast.isEmpty()) {
                        populateCast(details.cast);
                    }
                    if (!details.posterUrl.isEmpty()
                            && cover.getVisibility() == View.VISIBLE
                            && cover.backdrop.wideBitmap == null
                            && (cover.backdrop.rawBitmap == null
                                    || cover.backdrop.rawBitmap.isRecycled())) {
                        a.poster(details.posterUrl, cover.image, true);
                    }
                    if (cover.getVisibility() == View.VISIBLE) {
                        cover.retryArtworkWithEnrichedMeta(
                                this.video, officialDetails, headerLogoUrl.isEmpty());
                    }
                });
    }

    void setTopBarSafeInset(int px) {
        this.topBarSafeInsetPx = Math.max(0, px);
        float density = Math.max(1f, host.getResources().getDisplayMetrics().density);
        int targetScrollTop = computeScrollTopMarginPx(this.topBarSafeInsetPx);
        ViewGroup.LayoutParams rawScrollLp = scroll.getLayoutParams();
        if (rawScrollLp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams scrollLp = (ViewGroup.MarginLayoutParams) rawScrollLp;
            if (scrollLp.topMargin != targetScrollTop) {
                scrollLp.topMargin = targetScrollTop;
                scroll.setLayoutParams(scrollLp);
            }
        }
        int nextBreathing =
                artworkEnabled
                        ? computeInnerBreathingHeightPx(
                                host.windowHeight(), this.topBarSafeInsetPx, density)
                        : host.dp(12);
        ViewGroup.LayoutParams lp = breathingRoom.getLayoutParams();
        if (lp != null && lp.height != nextBreathing) {
            lp.height = nextBreathing;
            breathingRoom.setLayoutParams(lp);
            breathingRoom.requestLayout();
        }
        if (syncFoldLayoutAction != null) {
            scroll.post(syncFoldLayoutAction);
        }
        ViewGroup.LayoutParams scrimLp = topScrim.getLayoutParams();
        int targetScrimH = this.topBarSafeInsetPx + host.dp(18);
        if (scrimLp != null && scrimLp.height != targetScrimH) {
            scrimLp.height = targetScrimH;
            topScrim.setLayoutParams(scrimLp);
        }
    }

    FrameLayout getTitleSlot() {
        return titleSlot;
    }

    void setArtisticTitleView(View customTitleView) {
        titleSlot.removeAllViews();
        this.artisticTitleView = customTitleView;
        if (customTitleView == null) {
            titleSlot.addView(
                    fallbackTitleView,
                    new FrameLayout.LayoutParams(-2, -2, Gravity.START | Gravity.CENTER_VERTICAL));
            fallbackTitleView.setText(headerTitleText);
        } else {
            titleSlot.addView(
                    customTitleView,
                    new FrameLayout.LayoutParams(
                            heroWidthPx, -2, Gravity.START | Gravity.CENTER_VERTICAL));
            applyHeaderTitleToCustomView();
        }
    }

    void setHeaderTitle(String title, String subtitle, String year, String logoUrl) {
        this.headerTitleText = title == null ? "" : title.trim();
        this.headerSubtitleText = subtitle == null ? "" : subtitle.trim();
        this.headerYearText = year == null ? "" : year.trim();
        this.headerLogoUrl = logoUrl == null ? "" : logoUrl.trim();
        fallbackTitleView.setText(this.headerTitleText);
        applyHeaderTitleToCustomView();
    }

    void setTitleLogoUrl(String logoUrl) {
        String clean = logoUrl == null ? "" : logoUrl.trim();
        this.headerLogoUrl = clean;
        if (artisticTitleView instanceof TvArtisticTitleView) {
            ((TvArtisticTitleView) artisticTitleView).updateLogoUrl(clean);
        } else {
            applyHeaderTitleToCustomView();
        }
    }

    void refreshArtworkAfterScrapeUpdate(SeriesScrapeStore.OverrideRecord ov) {
        if (video == null) return;
        String siteK = site != null ? site.key : "";
        String nextLogo = ov != null && ov.logoUrl != null ? ov.logoUrl.trim() : "";
        String nextBackdrop = ov != null && ov.backdropUrl != null ? ov.backdropUrl.trim() : "";
        ImmersivePoster.ArtworkBundle refreshed =
                ImmersivePoster.peekResolvedArtwork(host, siteK, video);
        if (nextLogo.isEmpty() && refreshed != null && !refreshed.logoUrl.isEmpty()) {
            nextLogo = refreshed.logoUrl.trim();
        }
        if (nextBackdrop.isEmpty() && refreshed != null && !refreshed.backdropUrl.isEmpty()) {
            nextBackdrop = refreshed.backdropUrl.trim();
        }
        boolean logoChanged = !Objects.equals(nextLogo, headerLogoUrl);
        if (logoChanged) {
            setTitleLogoUrl(nextLogo);
        }
        boolean backdropChanged = !Objects.equals(nextBackdrop, lastOverrideBackdrop);
        boolean clearedOverride = ov == null && (!lastOverrideBackdrop.isEmpty() || logoChanged);
        if (backdropChanged || clearedOverride) {
            lastOverrideBackdrop = nextBackdrop;
            String targetArtwork =
                    !nextBackdrop.isEmpty()
                            ? nextBackdrop
                            : (video.poster == null ? "" : video.poster);
            boolean likelyTv = ImmersivePoster.likelySeries(video);
            cover.setVideoIdentity(siteK, video);
            cover.reloadBackdrop(
                    targetArtwork, video.title, video.year, video.actor, video.director, likelyTv);
        }
        // Immediately refresh all 5 cross-platform ratings for the newly bound scrape override
        TvMdbListClient.invalidateCache();
        TvCommunitySkipClient.clearCache();
        cloudSkipBadgeSource = "";
        resolvedSeasonYear = (ov != null && ov.year != null && ov.year.trim().matches("\\d{4}"))
                ? ov.year.trim()
                : "";
        autoTmdbEpisodeTitles.clear();
        fetchedTmdbSeasonKeys.clear();
        resolvedTmdbArtwork = null;
        resolvedImdb = 0.0;
        resolvedTmdb = 0.0;
        resolvedRt = -1;
        resolvedPopcorn = -1;
        resolvedMetacritic = -1;
        if (ov != null && ov.doubanScore >= 2.0) {
            resolvedDouban = ov.doubanScore;
        }
        rebuildNameplateBadges();
        fetchMdbListRatings(ov, officialDetails);
    }

    private void fetchMdbListRatings(
            final SeriesScrapeStore.OverrideRecord explicitOv,
            final ImmersivePoster.SubjectDetails anchorDetails) {
        if (host == null || video == null || video.title == null || video.title.trim().isEmpty()) {
            return;
        }
        final boolean hasMdbKey = TvMdbListClient.hasApiKey(host);
        final boolean hasTmdbKey = TvTmdbArtworkClient.hasValidApiKey(host);
        if (!hasMdbKey && !hasTmdbKey) return;
        final int mdbTicket = host.generation;
        final String mdbTitle = video.title;
        final String mdbYear = video.year;
        final String siteK = site == null ? "" : site.key;
        final String vidId = video.id == null ? "" : video.id;
        final boolean mdbIsTv = ImmersivePoster.likelySeries(video);
        final Cms.Video videoSnap = video;
        final int targetSeason = TvSeriesScraper.inferVideoSeasonNumber(videoSnap);
        final TvMdbListClient.AnchorMeta anchor =
                anchorDetails != null
                        ? new TvMdbListClient.AnchorMeta(
                                anchorDetails.originalTitle,
                                anchorDetails.year,
                                anchorDetails.countries,
                                anchorDetails.genres,
                                anchorDetails.episodesCount)
                        : (videoSnap != null
                                        && ((videoSnap.area != null && !videoSnap.area.trim().isEmpty())
                                                || (videoSnap.genre != null
                                                        && !videoSnap.genre.trim().isEmpty()))
                                ? new TvMdbListClient.AnchorMeta(
                                        "",
                                        mdbYear,
                                        videoSnap.area,
                                        videoSnap.genre,
                                        0)
                                : null);
        host.worker.execute(
                () -> {
                    SeriesScrapeStore.OverrideRecord ov =
                            explicitOv != null
                                    ? explicitOv
                                    : SeriesScrapeStore.load(host, siteK, vidId, mdbTitle, mdbYear);
                    SeriesScrapeStore.OverrideRecord effectiveOv = ov;
                    boolean hasExplicitTmdb =
                            effectiveOv != null
                                    && "tmdb".equalsIgnoreCase(effectiveOv.metadataSource)
                                    && effectiveOv.subjectId != null
                                    && effectiveOv.subjectId.trim().matches("\\d+");
                    String seasonYearSnap = "";
                    double seasonTmdbScoreSnap = 0.0;
                    if (effectiveOv != null && effectiveOv.year != null
                            && effectiveOv.year.trim().matches("\\d{4}")) {
                        seasonYearSnap = effectiveOv.year.trim();
                    }
                    if (hasTmdbKey) {
                        String cleanT = ImmersivePoster.normalizeTitleForBackdrop(mdbTitle);
                        String cleanY = ImmersivePoster.extractFourDigitYear(mdbYear);
                        java.util.List<String> alts =
                                (anchor != null && !anchor.originalTitle.isEmpty())
                                        ? java.util.Collections.singletonList(anchor.originalTitle)
                                        : null;
                        TvTmdbArtworkClient.ArtworkResult art =
                                TvTmdbArtworkClient.resolveArtwork(
                                        host, videoSnap, cleanT, cleanY, mdbIsTv, alts);
                        if (art != null) {
                            resolvedTmdbArtwork = art;
                            if ((targetSeason > 0 || art.seasonNumber > 0) && !art.seasonYear.isEmpty()) {
                                seasonYearSnap = art.seasonYear;
                            }
                            if ((targetSeason > 0 || art.seasonNumber > 0) && art.seasonVoteAverage >= 1.0) {
                                seasonTmdbScoreSnap = art.seasonVoteAverage;
                            }
                            if (!hasExplicitTmdb && art.tmdbId != null && art.tmdbId.trim().matches("\\d+")) {
                                SeriesScrapeStore.OverrideRecord locked = new SeriesScrapeStore.OverrideRecord();
                                locked.metadataSource = "tmdb";
                                locked.subjectId = art.tmdbId.trim();
                                locked.matchedTitle =
                                        (effectiveOv != null && !effectiveOv.matchedTitle.isEmpty())
                                                ? effectiveOv.matchedTitle
                                                : mdbTitle;
                                locked.year = !seasonYearSnap.isEmpty() ? seasonYearSnap : cleanY;
                                effectiveOv = locked;
                            }
                        }
                    }
                    final TvMdbListClient.RatingsResult mdb =
                            hasMdbKey
                                    ? TvMdbListClient.fetchRatings(
                                            host,
                                            mdbTitle,
                                            !seasonYearSnap.isEmpty() ? seasonYearSnap : mdbYear,
                                            mdbIsTv,
                                            effectiveOv,
                                            anchor)
                                    : null;
                    final String finalSeasonYear = seasonYearSnap;
                    final double finalSeasonTmdb = seasonTmdbScoreSnap;
                    boolean hasSeasonUpdates = !finalSeasonYear.isEmpty() || finalSeasonTmdb >= 1.0;
                    boolean hasArtworkSync = resolvedTmdbArtwork != null;
                    if ((mdb == null || !mdb.hasAnyScore()) && !hasSeasonUpdates && !hasArtworkSync) return;
                    host.ui.post(
                            () -> {
                                if (host.isFinishing() || host.generation != mdbTicket) return;
                                if (!finalSeasonYear.isEmpty() && !finalSeasonYear.equals(resolvedSeasonYear)) {
                                    resolvedSeasonYear = finalSeasonYear;
                                    if (video != null) video.year = finalSeasonYear;
                                    headerYearText = finalSeasonYear;
                                    applyHeaderTitleToCustomView();
                                }
                                if (mdb != null) {
                                    if (mdb.imdb >= 1.0) resolvedImdb = mdb.imdb;
                                    if (mdb.tmdb >= 1.0 && finalSeasonTmdb < 1.0) resolvedTmdb = mdb.tmdb;
                                    if (mdb.rtTomato >= 1 && mdb.rtTomato <= 100) resolvedRt = mdb.rtTomato;
                                    if (mdb.rtPopcorn >= 1 && mdb.rtPopcorn <= 100) resolvedPopcorn = mdb.rtPopcorn;
                                    if (mdb.metacritic >= 1 && mdb.metacritic <= 100) resolvedMetacritic = mdb.metacritic;
                                }
                                if (finalSeasonTmdb >= 1.0) {
                                    resolvedTmdb = finalSeasonTmdb;
                                }
                                TvTmdbArtworkClient.ArtworkResult syncedArt = resolvedTmdbArtwork;
                                if (syncedArt != null) {
                                    if (syncedArt.hasLogo()
                                            && (headerLogoUrl.isEmpty()
                                                    || !headerLogoUrl.equals(syncedArt.logoUrl))) {
                                        setTitleLogoUrl(syncedArt.logoUrl);
                                    }
                                    if (cover != null
                                            && cover.getVisibility() == View.VISIBLE
                                            && syncedArt.tmdbId != null
                                            && !syncedArt.tmdbId.trim().isEmpty()
                                            && (syncedArt.hasBackdrop()
                                                    || !syncedArt.seasonPosterUrl.isEmpty())) {
                                        cover.syncAuthoritativeTmdbArtwork(
                                                syncedArt.tmdbId,
                                                syncedArt.backdropUrl,
                                                syncedArt.seasonPosterUrl,
                                                syncedArt.logoUrl);
                                    }
                                }
                                rebuildNameplateBadges();
                                prefetchVisibleTmdbEpisodeTitles();
                                probeCloudSkipSupportBadge();
                            });
                });
    }

    private void probeCloudSkipSupportBadge() {
        final TvTmdbArtworkClient.ArtworkResult art = resolvedTmdbArtwork;
        if (host == null
                || video == null
                || art == null
                || !"tv".equals(art.mediaType)
                || !TvCommunitySkipClient.isEnabled(host)) {
            return;
        }
        final int ticket = host.generation;
        final Cms.Video videoSnap = video;
        final String siteK = site != null && site.key != null ? site.key : "";
        final String titleSnap = videoSnap.title == null ? "" : videoSnap.title;
        final String yearSnap = !resolvedSeasonYear.isEmpty()
                ? resolvedSeasonYear
                : (videoSnap.year == null ? "" : videoSnap.year);
        final int seasonSnap = art.seasonNumber > 0
                ? art.seasonNumber
                : Math.max(1, TvSeriesScraper.inferVideoSeasonNumber(videoSnap));
        host.worker.execute(
                () -> {
                    TvCommunitySkipClient.SkipWindow win =
                            TvCommunitySkipClient.peekOrProbeSeriesSupport(
                                    host, siteK, videoSnap, titleSnap, yearSnap, seasonSnap, 1);
                    if (win == null || !win.valid()) return;
                    final String src = win.source == null ? "" : win.source;
                    host.ui.post(
                            () -> {
                                if (host.isFinishing() || host.generation != ticket) return;
                                if (!src.equals(cloudSkipBadgeSource)) {
                                    cloudSkipBadgeSource = src;
                                    rebuildNameplateBadges();
                                }
                            });
                });
    }

    private void prefetchVisibleTmdbEpisodeTitles() {
        final TvTmdbArtworkClient.ArtworkResult art = resolvedTmdbArtwork;
        if (host == null
                || video == null
                || art == null
                || art.tmdbId == null
                || !art.tmdbId.trim().matches("\\d+")
                || !"tv".equals(art.mediaType)
                || video.lines == null
                || video.lines.isEmpty()) {
            return;
        }
        int lineIdx = Math.max(0, Math.min(activeInlineLineIdx, video.lines.size() - 1));
        final Cms.Line line = video.lines.get(lineIdx);
        if (line == null || line.episodes == null || line.episodes.size() <= 1) return;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title : "";
        SeriesScrapeStore.OverrideRecord stored =
                SeriesScrapeStore.load(host, siteKey, videoId, rawTitle, video.year);
        if (stored != null && !stored.officialEpisodeTitles.isEmpty()) return;

        final int totalEps = line.episodes.size();
        final int inferredS = TvSeriesScraper.inferVideoSeasonNumber(video);
        final int targetSeason = inferredS > 0 ? inferredS : art.seasonNumber;
        final int safePage = EpisodeSelection.boundPage(activeInlinePage, totalEps);
        final int epPageSize = EpisodeSelection.pageSizeFor(totalEps);
        final int pageStartEp = safePage * epPageSize + 1;
        final int pageEndEp = Math.min(totalEps, pageStartEp + epPageSize - 1);
        final TvTmdbArtworkClient.MergedSeasonPlan mergedPlan =
                targetSeason >= 2
                        ? TvTmdbArtworkClient.resolveMergedSeasonSplit(
                                art.seasonSpans, targetSeason, totalEps, video.year)
                        : null;
        final boolean crossSeasonMode =
                targetSeason <= 0
                        && art.seasonSpans != null
                        && art.seasonSpans.size() >= 2
                        && totalEps > art.seasonSpans.get(0).episodeCount;

        final java.util.LinkedHashSet<Integer> neededSeasons = new java.util.LinkedHashSet<>();
        if (mergedPlan != null) {
            neededSeasons.add(mergedPlan.tmdbSeason);
        } else if (crossSeasonMode) {
            for (int ep = pageStartEp; ep <= pageEndEp; ep++) {
                int[] mapped = TvTmdbArtworkClient.mapAbsoluteEpisodeToSeason(art.seasonSpans, ep);
                neededSeasons.add(mapped[0]);
            }
        } else {
            neededSeasons.add(targetSeason > 0 ? targetSeason : 1);
        }

        final java.util.List<Integer> toFetch = new java.util.ArrayList<>();
        for (Integer sNum : neededSeasons) {
            if (sNum == null || sNum <= 0) continue;
            String k = art.tmdbId + "#s" + sNum;
            if (fetchedTmdbSeasonKeys.add(k)) {
                toFetch.add(sNum);
            }
        }
        if (toFetch.isEmpty()) return;
        final int ticket = host.generation;
        final String tmdbId = art.tmdbId.trim();
        host.worker.execute(
                () -> {
                    boolean addedAny = false;
                    for (Integer sNum : toFetch) {
                        java.util.Map<Integer, String> titles =
                                TvTmdbArtworkClient.fetchTmdbSeasonEpisodeTitlesCached(
                                        host, tmdbId, sNum);
                        if (titles == null || titles.isEmpty()) continue;
                        if (mergedPlan != null) {
                            for (java.util.Map.Entry<Integer, String> e : titles.entrySet()) {
                                int srcEp = e.getKey() - mergedPlan.episodeOffset;
                                if (srcEp >= 1 && srcEp <= totalEps) {
                                    autoTmdbEpisodeTitles.put(srcEp, e.getValue());
                                    addedAny = true;
                                }
                            }
                        } else if (crossSeasonMode) {
                            int seasonBaseOffset = 0;
                            for (TvTmdbArtworkClient.SeasonSpan sp : art.seasonSpans) {
                                if (sp.seasonNumber == sNum) break;
                                if (sp.seasonNumber > 0) seasonBaseOffset += sp.episodeCount;
                            }
                            for (java.util.Map.Entry<Integer, String> e : titles.entrySet()) {
                                int epNum = e.getKey();
                                // Support both per-season numbering (1..61) and absolute numbering
                                int absEp =
                                        (seasonBaseOffset > 0 && epNum <= seasonBaseOffset)
                                                ? (seasonBaseOffset + epNum)
                                                : epNum;
                                if (absEp >= 1 && absEp <= totalEps) {
                                    autoTmdbEpisodeTitles.put(absEp, e.getValue());
                                    addedAny = true;
                                }
                            }
                        } else {
                            for (java.util.Map.Entry<Integer, String> e : titles.entrySet()) {
                                if (e.getKey() >= 1) {
                                    autoTmdbEpisodeTitles.put(e.getKey(), e.getValue());
                                    addedAny = true;
                                }
                            }
                        }
                    }
                    if (!addedAny) return;
                    host.ui.post(
                            () -> {
                                if (host.isFinishing() || host.generation != ticket) return;
                                renderTier3Episodes(null);
                            });
                });
    }

    private void applyHeaderTitleToCustomView() {
        if (artisticTitleView == null) return;
        if (artisticTitleView instanceof TvArtisticTitleView) {
            ((TvArtisticTitleView) artisticTitleView)
                    .setTitleContent(
                            headerTitleText, headerSubtitleText, headerYearText, headerLogoUrl);
            return;
        }
        try {
            Method m =
                    artisticTitleView
                            .getClass()
                            .getDeclaredMethod(
                                    "setTitleContent",
                                    String.class,
                                    String.class,
                                    String.class,
                                    String.class);
            m.setAccessible(true);
            m.invoke(
                    artisticTitleView,
                    headerTitleText,
                    headerSubtitleText,
                    headerYearText,
                    headerLogoUrl);
        } catch (Throwable ignored) {
        }
    }

    private static String extractTitleSubtitle(Cms.Video video) {
        if (video == null) return "";
        String sub = video.remarks == null ? "" : video.remarks.trim();
        if (sub.length() > 36) sub = "";
        return sub;
    }

    void setWarehouseControl(String warehouseLabel, Runnable onWarehouseSwitch) {
        String clean =
                warehouseLabel == null || warehouseLabel.trim().isEmpty()
                        ? "默认片库"
                        : warehouseLabel.trim();
        workbenchState.warehouseLabel = clean;
        this.warehouseSwitchAction = onWarehouseSwitch;
        warehousePill.setText("⌂ 换仓 · " + clean + " ▾");
    }

    void setPreSearchStatus(String message) {
        String text = message == null ? "" : message.trim();
        tier1StatusView.setText(text);
        tier1StatusView.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void setSourceSelectListener(SourceSelectListener listener) {
        this.sourceSelectListener = listener;
    }

    void setOnLineStateChanged(Runnable callback) {
        this.onLineStateChanged = callback;
    }

    void updateSourceCandidates(List<TvDetailHost.SourceCandidate> candidates) {
        sourceCandidates.clear();
        if (candidates != null) {
            sourceCandidates.addAll(candidates);
        }
        List<String> keys = new ArrayList<>();
        int activeIdx = -1;
        String activeKey = site != null && site.key != null ? site.key : "";
        for (int i = 0; i < sourceCandidates.size(); i++) {
            TvDetailHost.SourceCandidate cand = sourceCandidates.get(i);
            if (cand == null || cand.site == null) continue;
            String k = cand.site.key == null ? "" : cand.site.key;
            keys.add(k);
            if (!activeKey.isEmpty() && activeKey.equals(k)) {
                activeIdx = keys.size() - 1;
            }
        }
        workbenchState.setSources(keys, activeIdx);
        refreshTier1Rail();
        wireWorkbenchFocusLinks();
    }

    private void refreshTier1Rail() {
        boolean prevSuppress = suppressBackScrollOnFocus;
        suppressBackScrollOnFocus = true;
        try {
            View currentFocus = host.getCurrentFocus();
            Object prevFocusTag = currentFocus == null ? null : currentFocus.getTag();
            tier1Row.removeAllViews();
            tier1Buttons.clear();

            tier1Row.addView(warehousePill, new LinearLayout.LayoutParams(-2, aDp(40)));
            tier1Buttons.add(warehousePill);

            String activeSiteKey = site != null && site.key != null ? site.key : "";
            for (int i = 0; i < sourceCandidates.size(); i++) {
                final TvDetailHost.SourceCandidate cand = sourceCandidates.get(i);
                if (cand == null || cand.site == null) continue;
                final String sKey = cand.site.key == null ? "" : cand.site.key;
                final boolean isActive = !activeSiteKey.isEmpty() && activeSiteKey.equals(sKey);
                final String pillTag = "detail-source:" + sKey;
                final boolean isRecommended =
                        i == 0 && sourceCandidates.size() >= 2 && !cand.detailLoading;
                Button pill =
                        host.button(
                                formatSourcePillLabel(cand, isActive, isRecommended),
                                pillTag,
                                () -> {
                                    if (sourceSelectListener != null) {
                                        sourceSelectListener.onSelect(cand);
                                    }
                                });
                pill.setId(View.generateViewId());
                pill.setSingleLine(true);
                pill.setEllipsize(TextUtils.TruncateAt.END);
                pill.setMaxWidth(aDp(280));
                pill.setMinWidth(0);
                pill.setMinimumWidth(0);
                pill.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                pill.setMinHeight(aDp(40));
                pill.setMinimumHeight(aDp(40));
                pill.setSelected(isActive);
                DetailScreen.styleAppleShelfPill(host, pill, false, isActive);
                pill.setOnFocusChangeListener(
                        (v, focused) -> {
                            if (focused) {
                                lastFocusedTier1Id = pill.getId();
                                ensureHorizontalReveal(tier1Scroll, pill);
                            }
                            DetailScreen.styleAppleShelfPill(
                                    host, pill, focused, pill.isSelected());
                        });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, aDp(40));
                lp.leftMargin = aDp(10);
                tier1Row.addView(pill, lp);
                tier1Buttons.add(pill);
                if (isActive && lastFocusedTier1Id == View.NO_ID) {
                    lastFocusedTier1Id = pill.getId();
                }
            }
            if (prevFocusTag != null
                    && ("detail-warehouse-switch".equals(prevFocusTag)
                            || (prevFocusTag instanceof String
                                    && ((String) prevFocusTag).startsWith("detail-source:")))) {
                View match = tier1Row.findViewWithTag(prevFocusTag);
                if (match != null) match.requestFocus();
            }
        } finally {
            suppressBackScrollOnFocus = prevSuppress;
        }
    }

    static String formatSourcePillLabel(TvDetailHost.SourceCandidate cand, boolean isActive) {
        return formatSourcePillLabel(cand, isActive, false);
    }

    static String formatSourcePillLabel(
            TvDetailHost.SourceCandidate cand, boolean isActive, boolean isRecommended) {
        if (cand == null || cand.site == null) return "";
        StringBuilder sb = new StringBuilder();
        if (isActive) sb.append("● ");
        String cleanName = SourceDisplayName.format(cand.site.name);
        sb.append(cleanName.isEmpty() ? cand.site.key : cleanName);
        List<String> meta = new ArrayList<>();
        if (isRecommended) meta.add("推荐");
        if (cand.qualityTag != null && !cand.qualityTag.isEmpty()) meta.add(cand.qualityTag);
        if (cand.deliveryTag != null && !cand.deliveryTag.isEmpty()) meta.add(cand.deliveryTag);
        Cms.Video eff = cand.effectiveVideo();
        int epCount = cand.episodeCount();
        if (cand.detailLoading) {
            meta.add("加载中…");
        } else if (epCount > 0) {
            meta.add(epCount + "集");
        } else if (eff != null && eff.remarks != null && !eff.remarks.trim().isEmpty()) {
            String rm = eff.remarks.trim();
            if (rm.length() > 14) rm = rm.substring(0, 14);
            meta.add(rm);
        }
        if (cand.latencyMs > 0) {
            meta.add(cand.latencyMs + "ms");
        }
        if (!meta.isEmpty()) {
            sb.append(" · ");
            for (int i = 0; i < meta.size(); i++) {
                if (i > 0) sb.append(" · ");
                sb.append(meta.get(i));
            }
        }
        return sb.toString();
    }

    private void rebuildInlineLineAndEpisodeTiers(String focusTag) {
        boolean playable = video != null && video.lines != null && !video.lines.isEmpty();
        if (!playable) {
            lastFocusedEpisodeCard = null;
            tier3Cells.removeAllViews();
            tier2Section.setVisibility(View.GONE);
            tier3Section.setVisibility(View.GONE);
            tier2Buttons.clear();
            tier3ControlButtons.clear();
            tier3GridRows.clear();
            workbenchState.bindSource(workbenchState.activeSourceIdx, 0, 0, 0, 5);
            return;
        }
        int[] sel =
                TvDetailHost.initialSelection(
                        video,
                        currentBookmark,
                        host.prefs != null ? host.prefs.getString(Prefs.PREFERRED_LINE, "") : "",
                        host.current == null ? null : host.current.selection,
                        host.prefs != null
                                && host.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false));
        activeInlineLineIdx = Math.max(0, Math.min(sel[0], video.lines.size() - 1));
        activeInlinePage = Math.max(0, sel[1]);
        renderTier2Lines();
        renderTier3Episodes(focusTag);
    }

    private String focusTagAfterRefresh(Cms.Site nextSite, Cms.Video nextVideo) {
        View card = tier3Cells.findFocus();
        Cms.Episode focused =
                card instanceof TvEpisodeFocusCard
                        ? ((TvEpisodeFocusCard) card).boundEpisode()
                        : null;
        if (focused == null
                || video == null
                || activeInlineLineIdx < 0
                || activeInlineLineIdx >= video.lines.size()) return null;
        return refreshedEpisodeTag(
                site, video, video.lines.get(activeInlineLineIdx), focused, nextSite, nextVideo);
    }

    // A resolved detail may reorder episodes or renew their signed URLs. Never reuse the old
    // numeric grid tag across a source switch or when a repeated label is ambiguous.
    static String refreshedEpisodeTag(
            Cms.Site previousSite,
            Cms.Video previous,
            Cms.Line oldLine,
            Cms.Episode focused,
            Cms.Site nextSite,
            Cms.Video next) {
        if (previousSite == null
                || nextSite == null
                || previous == null
                || next == null
                || oldLine == null
                || focused == null) return null;
        if (previousSite != nextSite
                && (previousSite.key == null
                        || previousSite.key.isEmpty()
                        || !previousSite.key.equals(nextSite.key))) return null;
        if (previous != next
                && (previous.id == null || previous.id.isEmpty() || !previous.id.equals(next.id)))
            return null;
        for (Cms.Line line : next.lines) {
            if (line == null || !Objects.equals(line.name, oldLine.name)) continue;
            String prefix = "episode:" + (line.name == null ? "" : line.name) + ":";
            int labelMatches = 0, labelIndex = -1;
            for (int i = 0; i < line.episodes.size(); i++) {
                Cms.Episode episode = line.episodes.get(i);
                if (episode == focused) return prefix + i;
                if (episode == null || !Objects.equals(focused.name, episode.name)) continue;
                if (focused.url != null
                        && !focused.url.isEmpty()
                        && focused.url.equals(episode.url)) return prefix + i;
                labelMatches++;
                labelIndex = i;
            }
            if (labelMatches != 1 || focused.name == null || focused.name.isEmpty()) return null;
            for (Cms.Episode old : oldLine.episodes) {
                if (old != null && old != focused && focused.name.equals(old.name)) return null;
            }
            return prefix + labelIndex;
        }
        return null;
    }

    private void updateTier2LineSelectionInPlace() {
        for (int i = 0; i < tier2Buttons.size(); i++) {
            Button btn = tier2Buttons.get(i);
            boolean sel = i == activeInlineLineIdx;
            btn.setSelected(sel);
            CharSequence curText = btn.getText();
            if (curText != null) {
                String txt = curText.toString();
                if (sel && !txt.startsWith("● ")) {
                    btn.setText("● " + txt);
                } else if (!sel && txt.startsWith("● ")) {
                    btn.setText(txt.substring(2));
                }
            }
            DetailScreen.styleAppleShelfPill(host, btn, btn.hasFocus(), sel);
            if (sel) lastFocusedTier2Id = btn.getId();
        }
    }

    private void renderTier2Lines() {
        tier2Row.removeAllViews();
        tier2Buttons.clear();
        if (video == null || video.lines == null || video.lines.isEmpty()) {
            tier2Section.setVisibility(View.GONE);
            return;
        }
        tier2Section.setVisibility(View.VISIBLE);
        tier2CountView.setText("共 " + video.lines.size() + " 条");
        preferredLineBtn.setVisibility(video.lines.size() > 1 ? View.VISIBLE : View.GONE);

        lastFocusedTier2Id = View.NO_ID;
        for (int n = 0; n < video.lines.size(); n++) {
            final int index = n;
            final Cms.Line line = video.lines.get(n);
            if (line == null) continue;
            final boolean selected = n == activeInlineLineIdx;
            String cleanName = TvSeriesScraper.cleanLineDisplayName(line.name);
            if (cleanName.isEmpty()) cleanName = "线路 " + (n + 1);
            List<MediaBadges.Badge> lineBadges =
                    MediaBadgeView.extractForLineOnly(host, line, null);
            String spec =
                    MediaBadges.formatDotJoined(lineBadges, MediaBadgeView.LINE_PICKER_MAX_BADGES);
            int epCount = line.episodes == null ? 0 : line.episodes.size();
            StringBuilder label = new StringBuilder();
            if (selected) label.append("● ");
            label.append(cleanName);
            if (!spec.isEmpty()) label.append(" · ").append(spec);
            if (epCount > 0) label.append(" · ").append(epCount).append("集");

            final Button choice =
                    host.button(
                            label.toString(),
                            "detail-line:" + n,
                            () -> selectInlineLine(index, 0, false, "detail-line:" + index));
            choice.setId(View.generateViewId());
            choice.setSelected(selected);
            choice.setSingleLine(true);
            choice.setEllipsize(TextUtils.TruncateAt.END);
            choice.setMinWidth(0);
            choice.setMinimumWidth(0);
            choice.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            choice.setMinHeight(aDp(38));
            choice.setMinimumHeight(aDp(38));
            DetailScreen.styleAppleShelfPill(host, choice, false, selected);
            choice.setOnKeyListener(
                    (v, keyCode, event) -> {
                        FocusMotion.key(host, v, keyCode, event);
                        if (event.getAction() == KeyEvent.ACTION_DOWN
                                && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                        || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                            lastTier2HorizontalDpadTime = SystemClock.uptimeMillis();
                        }
                        return false;
                    });
            choice.setOnFocusChangeListener(
                    (v, focus) -> {
                        if (focus) {
                            lastFocusedTier2Id = choice.getId();
                            ensureHorizontalReveal(tier2Scroll, choice);
                        }
                        DetailScreen.styleAppleShelfPill(host, choice, focus, choice.isSelected());
                        if (focus
                                && host.isTvDevice()
                                && index != activeInlineLineIdx
                                && SystemClock.uptimeMillis() - lastTier2HorizontalDpadTime
                                        < 350L) {
                            choice.postDelayed(
                                    () -> {
                                        if (choice.hasFocus()
                                                && UiCompat.isAttached(choice)
                                                && index != activeInlineLineIdx) {
                                            selectInlineLine(
                                                    index, 0, true, "detail-line:" + index);
                                        }
                                    },
                                    180);
                        }
                    });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, aDp(38));
            if (!tier2Buttons.isEmpty()) lp.leftMargin = aDp(10);
            tier2Row.addView(choice, lp);
            tier2Buttons.add(choice);
            if (selected) lastFocusedTier2Id = choice.getId();
        }
    }

    private void selectInlineLine(int lineIndex, int page, boolean keepLineFocus, String focusTag) {
        if (video == null || video.lines == null || video.lines.isEmpty()) return;
        activeInlineLineIdx = Math.max(0, Math.min(lineIndex, video.lines.size() - 1));
        activeInlinePage = Math.max(0, page);
        Cms.Line line = video.lines.get(activeInlineLineIdx);
        String safeLineName = line != null && line.name != null ? line.name : "";
        int epCount = line != null && line.episodes != null ? line.episodes.size() : 0;
        if (host.current != null) {
            host.current.selection.select(
                    safeLineName, EpisodeSelection.boundPage(activeInlinePage, epCount), epCount);
        }
        // Update line caption/badges ONLY — never overwrite detail-play resume listener!
        if (currentBookmark == null
                && line != null
                && line.episodes != null
                && !line.episodes.isEmpty()) {
            String cap = formatEpisodeFileCaption(line, line.episodes.get(0));
            episodeFileView.setText(cap);
            episodeFileView.setVisibility(cap.isEmpty() ? View.GONE : View.VISIBLE);
        }
        boolean prevSuppress = suppressBackScrollOnFocus;
        suppressBackScrollOnFocus = true;
        try {
            rebuildNameplateBadges();
            boolean updatedInPlace =
                    keepLineFocus
                            && video != null
                            && video.lines != null
                            && tier2Buttons.size() == video.lines.size();
            if (updatedInPlace) {
                updateTier2LineSelectionInPlace();
            } else {
                renderTier2Lines();
            }
            renderTier3Episodes(keepLineFocus ? ("detail-line:" + activeInlineLineIdx) : focusTag);
            wireWorkbenchFocusLinks();
            if (keepLineFocus) {
                if (!updatedInPlace) {
                    View next = tier2Row.findViewWithTag("detail-line:" + activeInlineLineIdx);
                    if (next != null) next.requestFocus();
                }
            } else if (focusTag != null) {
                View next = workbenchHost.findViewWithTag(focusTag);
                if (next != null) next.requestFocus();
            }
        } finally {
            suppressBackScrollOnFocus = prevSuppress;
        }
        if (onLineStateChanged != null) {
            onLineStateChanged.run();
        }
    }

    private void renderPendingLinkActions() {
        tier3CountView.setText("该线路待补链");
        addPendingLinkAction("重试本源", "episode-pending-retry", this::retryPendingSource);
        addPendingLinkAction(
                "找其它片源",
                "episode-pending-find",
                () -> {
                    if (allSourceSearchAction != null) allSourceSearchAction.run();
                });
    }

    private void addPendingLinkAction(String text, String tag, Runnable onClick) {
        Button button = DetailScreen.makeCompactShelfAction(host, text, tag, false, onClick);
        button.setId(View.generateViewId());
        button.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) ensureHorizontalReveal(tier3ControlScroll, button);
                    DetailScreen.styleAppleShelfPill(host, button, focus, false);
                });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, aDp(34));
        if (!tier3ControlButtons.isEmpty()) params.leftMargin = aDp(8);
        tier3ControlStrip.addView(button, params);
        tier3ControlButtons.add(button);
    }

    private void retryPendingSource() {
        if (pendingRetryBusy
                || site == null
                || video == null
                || video.id == null
                || video.id.trim().isEmpty()) return;
        final Cms.Site requestedSite = site;
        final Cms.Video requestedVideo = video;
        pendingRetryBusy = true;
        setSourceLoading("正在重新读取本源…");
        SourceController.loadDetail(
                host,
                requestedSite,
                requestedVideo.id,
                next -> {
                    pendingRetryBusy = false;
                    if (site != requestedSite
                            || video != requestedVideo
                            || !UiCompat.isAttached(view)) return;
                    if (next == null) {
                        setSourceFailure("本源没有返回剧集，可以重试或查找其它片源");
                        return;
                    }
                    host.open(
                            new MainActivity.Screen(
                                    () -> host.detail(requestedSite, requestedVideo, next)),
                            false);
                },
                error -> {
                    pendingRetryBusy = false;
                    if (site == requestedSite
                            && video == requestedVideo
                            && UiCompat.isAttached(view)) setSourceFailure("本源暂时无法刷新，可以重试或查找其它片源");
                },
                true);
    }

    private void renderTier3Episodes(String focusTag) {
        lastFocusedEpisodeCard = null;
        tier3ControlStrip.removeAllViews();
        tier3ControlButtons.clear();
        tier3Cells.removeAllViews();
        tier3GridRows.clear();

        if (video == null || video.lines == null || video.lines.isEmpty()) {
            boolean pending = video != null && video.hasPendingLinkNotice;
            tier3Section.setVisibility(pending ? View.VISIBLE : View.GONE);
            if (pending) renderPendingLinkActions();
            workbenchState.selectLine(activeInlineLineIdx, 0, 0, 5);
            return;
        }
        activeInlineLineIdx = Math.max(0, Math.min(activeInlineLineIdx, video.lines.size() - 1));
        final Cms.Line line = video.lines.get(activeInlineLineIdx);
        if (line == null || line.episodes == null || line.episodes.isEmpty()) {
            tier3Section.setVisibility(View.GONE);
            workbenchState.selectLine(activeInlineLineIdx, 0, 0, 5);
            return;
        }
        tier3Section.setVisibility(View.VISIBLE);

        final String safeLineName = line.name == null ? "" : line.name;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final String videoId = video.id != null ? video.id : "";
        final String rawTitle = video.title != null ? video.title : "";
        final SeriesScrapeStore.OverrideRecord storedOverride =
                SeriesScrapeStore.load(host, siteKey, videoId, rawTitle, video.year);
        final SeriesScrapeStore.OverrideRecord scrapeOverride;
        if (!autoTmdbEpisodeTitles.isEmpty()
                && (storedOverride == null || storedOverride.officialEpisodeTitles.isEmpty())) {
            SeriesScrapeStore.OverrideRecord mergedOv =
                    storedOverride != null ? storedOverride.copy() : new SeriesScrapeStore.OverrideRecord();
            mergedOv.officialEpisodeTitles.putAll(autoTmdbEpisodeTitles);
            scrapeOverride = mergedOv;
        } else {
            scrapeOverride = storedOverride;
        }
        final TvSeriesScraper.ScrapedLine scrapedLine =
                TvSeriesScraper.scrapeLine(rawTitle, safeLineName, line.episodes, scrapeOverride);
        final boolean descending =
                host.prefs != null && host.prefs.getBoolean(Prefs.EPISODES_DESCENDING, false);
        final boolean sortByScraped =
                scrapeOverride != null && scrapeOverride.sortPreferenceExplicit
                        ? scrapeOverride.sortByScrapedEpisode
                        : scrapedLine.sourceOrderScrambled;
        final boolean hideSpecials = scrapeOverride != null && scrapeOverride.hideSpecials;
        final boolean hasOverrideOrScrambled =
                scrapeOverride != null || scrapedLine.sourceOrderScrambled;
        final List<Integer> orderedIndices =
                scrapedLine.orderedIndices(sortByScraped, hideSpecials, descending);
        final int totalEpisodes = orderedIndices.size();
        if (focusTag != null && focusTag.startsWith("episode:")) {
            for (int i = 0; i < totalEpisodes; i++) {
                if (focusTag.equals("episode:" + safeLineName + ":" + orderedIndices.get(i))) {
                    activeInlinePage = i / EpisodeSelection.pageSizeFor(totalEpisodes);
                    break;
                }
            }
        }
        final int safePage = EpisodeSelection.boundPage(activeInlinePage, totalEpisodes);
        activeInlinePage = safePage;
        if (host.current != null) {
            host.current.selection.select(safeLineName, safePage, totalEpisodes);
        }

        tier3CountView.setText(
                "共 "
                        + totalEpisodes
                        + (scrapedLine.isVarietyLine ? " 期" : " 集")
                        + (sortByScraped ? " · 智能排序" : "")
                        + (scrapeOverride != null && scrapeOverride.episodeOffset != 0
                                ? " · 偏移"
                                        + (scrapeOverride.episodeOffset > 0 ? "+" : "")
                                        + scrapeOverride.episodeOffset
                                : ""));
        if (Cms.pendingLine(line)) renderPendingLinkActions();

        final int epPageSize = EpisodeSelection.pageSizeFor(totalEpisodes);
        int start = safePage * epPageSize;
        int end = Math.min(start + epPageSize, totalEpisodes);
        prefetchVisibleTmdbEpisodeTitles();

        // Single horizontal control strip: [分页跳转 ▾] [1-50] [51-100] ... [↑ 正序 / ↓ 倒序] [✨ 剧集刮削]
        if (totalEpisodes > epPageSize) {
            final int pageCount = EpisodeSelection.pageCountFor(totalEpisodes);
            if (pageCount >= 4) {
                final String[] pageDialogLabels = new String[pageCount];
                for (int pIdx = 0; pIdx < pageCount; pIdx++) {
                    int ps = pIdx * epPageSize;
                    int pe = Math.min((pIdx + 1) * epPageSize, totalEpisodes);
                    String lbl =
                            TvSeriesScraper.formatRangeLabel(scrapedLine, orderedIndices, ps, pe);
                    if (lbl.isEmpty()) lbl = (ps + 1) + "-" + pe;
                    pageDialogLabels[pIdx] =
                            (pIdx == safePage ? "● " : "")
                                    + "第 "
                                    + (pIdx + 1)
                                    + " 页 · "
                                    + lbl;
                }
                Button jumpPageBtn =
                        DetailScreen.makeCompactShelfAction(
                                host,
                                "分页 " + (safePage + 1) + "/" + pageCount + " ▾",
                                "episodes-page-picker",
                                true,
                                () ->
                                        new AppDialog.Builder(host)
                                                .wrapChoices()
                                                .setTitle("选择集数分页（共 " + totalEpisodes + " 集）")
                                                .setItems(
                                                        pageDialogLabels,
                                                        (dlg, which) -> {
                                                            if (which >= 0 && which < pageCount) {
                                                                selectInlineLine(
                                                                        activeInlineLineIdx,
                                                                        which,
                                                                        false,
                                                                        "episodes-range:" + which);
                                                            }
                                                        })
                                                .setNegativeButton("取消", null)
                                                .show());
                jumpPageBtn.setId(View.generateViewId());
                jumpPageBtn.setOnFocusChangeListener(
                        (v, focus) -> {
                            if (focus) ensureHorizontalReveal(tier3ControlScroll, jumpPageBtn);
                            DetailScreen.styleAppleShelfPill(host, jumpPageBtn, focus, true);
                        });
                LinearLayout.LayoutParams jpLp = new LinearLayout.LayoutParams(-2, aDp(34));
                tier3ControlStrip.addView(jumpPageBtn, jpLp);
                tier3ControlButtons.add(jumpPageBtn);
            }
            for (int p = 0; p < pageCount; p++) {
                final int targetPage = p;
                int pStartIdx = p * epPageSize;
                int pEndIdx = Math.min((p + 1) * epPageSize, totalEpisodes);
                String segLabel =
                        TvSeriesScraper.formatRangeLabel(
                                scrapedLine, orderedIndices, pStartIdx, pEndIdx);
                if (segLabel.isEmpty()) segLabel = (pStartIdx + 1) + "-" + pEndIdx;
                Button seg =
                        DetailScreen.makeCompactShelfAction(
                                host,
                                segLabel,
                                "episodes-range:" + p,
                                p == safePage,
                                () ->
                                        selectInlineLine(
                                                activeInlineLineIdx,
                                                targetPage,
                                                false,
                                                "episodes-range:" + targetPage));
                seg.setId(View.generateViewId());
                seg.setOnFocusChangeListener(
                        (v, focus) -> {
                            if (focus) ensureHorizontalReveal(tier3ControlScroll, seg);
                            DetailScreen.styleAppleShelfPill(host, seg, focus, seg.isSelected());
                        });
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(-2, aDp(34));
                if (!tier3ControlButtons.isEmpty()) segLp.leftMargin = aDp(8);
                tier3ControlStrip.addView(seg, segLp);
                tier3ControlButtons.add(seg);
            }
        }

        Button orderBtn =
                DetailScreen.makeCompactShelfAction(
                        host,
                        descending ? "↓ 倒序" : "↑ 正序",
                        "episodes-order",
                        descending,
                        () -> {
                            boolean next = !descending;
                            if (host.prefs != null) {
                                host.prefs
                                        .edit()
                                        .putBoolean(Prefs.EPISODES_DESCENDING, next)
                                        .apply();
                            }
                            selectInlineLine(activeInlineLineIdx, 0, false, "episodes-order");
                        });
        orderBtn.setId(View.generateViewId());
        orderBtn.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) ensureHorizontalReveal(tier3ControlScroll, orderBtn);
                    DetailScreen.styleAppleShelfPill(host, orderBtn, focus, orderBtn.isSelected());
                });
        LinearLayout.LayoutParams orderLp = new LinearLayout.LayoutParams(-2, aDp(34));
        if (!tier3ControlButtons.isEmpty()) orderLp.leftMargin = aDp(8);
        tier3ControlStrip.addView(orderBtn, orderLp);
        tier3ControlButtons.add(orderBtn);

        Button scrapeEpBtn =
                DetailScreen.makeCompactShelfAction(
                        host,
                        "纠偏",
                        "episodes-scrape",
                        scrapeOverride != null,
                        () ->
                                TvSeriesScrapeDialog.show(
                                        host,
                                        site,
                                        video,
                                        line,
                                        () -> {
                                            SeriesScrapeStore.OverrideRecord nextOv =
                                                    SeriesScrapeStore.load(
                                                            host, siteKey, videoId, rawTitle);
                                            if (nextOv != null) {
                                                TvSeriesScrapeDialog.applyOverrideToVideo(
                                                        video, nextOv);
                                            }
                                            refreshArtworkAfterScrapeUpdate(nextOv);
                                            selectInlineLine(
                                                    activeInlineLineIdx,
                                                    0,
                                                    false,
                                                    "episodes-scrape");
                                        }));
        scrapeEpBtn.setId(View.generateViewId());
        scrapeEpBtn.setOnFocusChangeListener(
                (v, focus) -> {
                    if (focus) ensureHorizontalReveal(tier3ControlScroll, scrapeEpBtn);
                    DetailScreen.styleAppleShelfPill(
                            host, scrapeEpBtn, focus, scrapeEpBtn.isSelected());
                });
        LinearLayout.LayoutParams scrapeLp = new LinearLayout.LayoutParams(-2, aDp(34));
        scrapeLp.leftMargin = aDp(8);
        tier3ControlStrip.addView(scrapeEpBtn, scrapeLp);
        tier3ControlButtons.add(scrapeEpBtn);

        int contentWidth = tier3Cells.getWidth();
        if (contentWidth <= 0)
            contentWidth =
                    host.windowWidth() - content.getPaddingLeft() - content.getPaddingRight();
        TvCompactEpisodeGrid compact =
                TvCompactEpisodeGrid.forPage(
                        host, scrapedLine, orderedIndices, start, end, hasOverrideOrScrambled);
        final int columns =
                compact == null ? DetailScreen.episodeColumns(host, contentWidth) : compact.columns;
        workbenchState.descending = descending;
        workbenchState.selectLine(activeInlineLineIdx, totalEpisodes, safePage, columns);

        final String bookmarkedEpisode =
                currentBookmark != null && safeLineName.equals(currentBookmark.line)
                        ? currentBookmark.episode
                        : "";
        DetailScreen.EqualHeightEpisodeRow row = null;
        List<View> rowButtons = null;
        for (int i = start; i < end; i++) {
            int col = (i - start) % columns;
            if (col == 0) {
                row = new DetailScreen.EqualHeightEpisodeRow(host);
                tier3Cells.addView(row, new LinearLayout.LayoutParams(-1, -2));
                rowButtons = new ArrayList<>();
                tier3GridRows.add(rowButtons);
            }
            final int originalIndex = orderedIndices.get(i);
            final Cms.Episode episode = line.episodes.get(originalIndex);
            final TvSeriesScraper.ScrapedEpisode scrapedEp =
                    scrapedLine.atSourceIndex(originalIndex);
            View card =
                    DetailScreen.episodeCard(
                            host,
                            site,
                            video,
                            line,
                            originalIndex,
                            episode,
                            scrapedEp,
                            hasOverrideOrScrambled,
                            bookmarkedEpisode,
                            false,
                            compact,
                            (v, focused) -> {
                                if (!focused) return;
                                lastFocusedEpisodeCard = v;
                                for (Button control : tier3ControlButtons)
                                    control.setNextFocusDownId(v.getId());
                            });
            if (card instanceof TvEpisodeFocusCard
                    && totalEpisodes > 1
                    && TvEpisodeFocusCard.inWarmRow(i - start, columns))
                ((TvEpisodeFocusCard) card).warmFirstRowArtwork();
            LinearLayout.LayoutParams cell =
                    new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            cell.setMargins(col == 0 ? 0 : aDp(5), aDp(5), col == columns - 1 ? 0 : aDp(5), aDp(6));
            row.addView(card, cell);
            rowButtons.add(card);
            if (focusTag != null && focusTag.equals(card.getTag())) card.requestFocus();
        }
        if (row != null) {
            int rem = (end - start) % columns;
            if (rem > 0) {
                for (int n = rem; n < columns; n++) {
                    View spacer = new View(host);
                    LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(0, 1, 1f);
                    sp.setMargins(
                            n == 0 ? 0 : aDp(5), aDp(5), n == columns - 1 ? 0 : aDp(5), aDp(6));
                    row.addView(spacer, sp);
                }
            }
        }
    }

    private void ensureHorizontalReveal(HorizontalScrollView hsv, View target) {
        if (hsv == null || target == null) return;
        hsv.post(
                () -> {
                    int center = target.getLeft() + target.getWidth() / 2;
                    int desiredX = Math.max(0, center - hsv.getWidth() / 2);
                    if (TvGlassTier.isWeakTvGpu() || FocusMotion.isRapidKeyRepeatActive()) {
            hsv.scrollTo(desiredX, 0);
        } else {
            hsv.smoothScrollTo(desiredX, 0);
        }
                });
    }

    private int aDp(float dp) {
        return host.dp(dp);
    }

    private void wireWorkbenchFocusLinks() {
        List<Button> primaryButtons = new ArrayList<>();
        if (play.getVisibility() == View.VISIBLE && play.isEnabled()) primaryButtons.add(play);
        if (favorite.getVisibility() == View.VISIBLE) primaryButtons.add(favorite);
        if (allSourceSearchBtn.getVisibility() == View.VISIBLE)
            primaryButtons.add(allSourceSearchBtn);
        if (scrapeBtn.getVisibility() == View.VISIBLE) primaryButtons.add(scrapeBtn);
        if (seasonsBtn.getVisibility() == View.VISIBLE) primaryButtons.add(seasonsBtn);
        workbenchState.primaryCount = primaryButtons.size();

        int primaryEntryId =
                (lastFocusedPrimaryId != View.NO_ID
                                && isVisibleButton(primaryButtons, lastFocusedPrimaryId))
                        ? lastFocusedPrimaryId
                        : (play.isEnabled() && play.getVisibility() == View.VISIBLE
                                ? play.getId()
                                : favorite.getId());
        int tier1EntryId =
                (lastFocusedTier1Id != View.NO_ID
                                && isVisibleButton(tier1Buttons, lastFocusedTier1Id))
                        ? lastFocusedTier1Id
                        : (tier1Buttons.isEmpty() ? View.NO_ID : tier1Buttons.get(0).getId());
        int tier2EntryId =
                (lastFocusedTier2Id != View.NO_ID
                                && isVisibleButton(tier2Buttons, lastFocusedTier2Id))
                        ? lastFocusedTier2Id
                        : (tier2Buttons.isEmpty() ? View.NO_ID : tier2Buttons.get(0).getId());
        int tier3ControlsEntryId = resolveTier3ControlsEntryId();
        int tier3GridEntryId =
                com.poixtig.kino.ui.KinoDetailUiPolicy.resolveGridEntryId(
                        lastFocusedEpisodeCard, tier3GridRows);

        int belowBackId =
                synopsisMoreBtn.getVisibility() == View.VISIBLE
                        ? synopsisMoreBtn.getId()
                        : primaryEntryId;
        back.setNextFocusUpId(back.getId());
        back.setNextFocusLeftId(back.getId());
        back.setNextFocusRightId(back.getId());
        back.setNextFocusDownId(belowBackId);

        if (synopsisMoreBtn.getVisibility() == View.VISIBLE) {
            synopsisMoreBtn.setNextFocusUpId(back.getId());
            synopsisMoreBtn.setNextFocusDownId(primaryEntryId);
            synopsisMoreBtn.setNextFocusLeftId(synopsisMoreBtn.getId());
            synopsisMoreBtn.setNextFocusRightId(synopsisMoreBtn.getId());
        }

        int abovePrimaryId =
                synopsisMoreBtn.getVisibility() == View.VISIBLE
                        ? synopsisMoreBtn.getId()
                        : back.getId();
        int belowPrimaryId =
                tier1EntryId != View.NO_ID
                        ? tier1EntryId
                        : (tier2EntryId != View.NO_ID
                                ? tier2EntryId
                                : (tier3ControlsEntryId != View.NO_ID
                                        ? tier3ControlsEntryId
                                        : tier3GridEntryId));
        wireHorizontalRow(primaryButtons, abovePrimaryId, belowPrimaryId);

        int belowTier1Id =
                tier2EntryId != View.NO_ID
                        ? tier2EntryId
                        : (tier3ControlsEntryId != View.NO_ID
                                ? tier3ControlsEntryId
                                : tier3GridEntryId);
        wireHorizontalRow(tier1Buttons, primaryEntryId, belowTier1Id);

        int aboveTier2Id = tier1EntryId != View.NO_ID ? tier1EntryId : primaryEntryId;
        int belowTier2Id =
                tier3ControlsEntryId != View.NO_ID ? tier3ControlsEntryId : tier3GridEntryId;
        boolean prefLineVisible =
                preferredLineBtn.getVisibility() == View.VISIBLE
                        && tier2Section.getVisibility() == View.VISIBLE;
        int tier2UpTargetId = prefLineVisible ? preferredLineBtn.getId() : aboveTier2Id;
        wireHorizontalRow(tier2Buttons, tier2UpTargetId, belowTier2Id);
        if (prefLineVisible) {
            preferredLineBtn.setNextFocusUpId(
                    aboveTier2Id != View.NO_ID ? aboveTier2Id : preferredLineBtn.getId());
            preferredLineBtn.setNextFocusDownId(
                    tier2EntryId != View.NO_ID
                            ? tier2EntryId
                            : (belowTier2Id != View.NO_ID
                                    ? belowTier2Id
                                    : preferredLineBtn.getId()));
            preferredLineBtn.setNextFocusLeftId(preferredLineBtn.getId());
            preferredLineBtn.setNextFocusRightId(preferredLineBtn.getId());
        }

        int aboveTier3CtrlId = tier2EntryId != View.NO_ID ? tier2EntryId : aboveTier2Id;
        wireHorizontalRow(tier3ControlButtons, aboveTier3CtrlId, tier3GridEntryId);

        int gridTopFallbackId =
                tier3ControlsEntryId != View.NO_ID ? tier3ControlsEntryId : aboveTier3CtrlId;
        com.poixtig.kino.ui.KinoDetailUiPolicy.wireGridFocusRows(
                tier3GridRows, gridTopFallbackId);
    }

    private int resolveTier3ControlsEntryId() {
        if (tier3ControlButtons.isEmpty()) return View.NO_ID;
        String activeRangeTag = "episodes-range:" + activeInlinePage;
        for (Button b : tier3ControlButtons) {
            if (activeRangeTag.equals(b.getTag())) return b.getId();
        }
        return tier3ControlButtons.get(0).getId();
    }

    private static boolean isVisibleButton(List<Button> list, int id) {
        for (Button b : list) {
            if (b != null && b.getId() == id && b.getVisibility() == View.VISIBLE) return true;
        }
        return false;
    }

    private static void wireHorizontalRow(List<Button> row, int upId, int downId) {
        for (int i = 0; i < row.size(); i++) {
            Button b = row.get(i);
            if (b == null) continue;
            b.setNextFocusLeftId(i == 0 ? b.getId() : row.get(i - 1).getId());
            b.setNextFocusRightId(i == row.size() - 1 ? b.getId() : row.get(i + 1).getId());
            b.setNextFocusUpId(upId != View.NO_ID ? upId : b.getId());
            b.setNextFocusDownId(downId != View.NO_ID ? downId : b.getId());
        }
    }

    private void styleWarehousePill(boolean focused) {
        boolean hadBg = warehousePill.getBackground() instanceof GradientDrawable;
        GradientDrawable d = DetailScreen.reuseOrCreatePillDrawable(warehousePill, aDp(19));
        if (focused) {
            d.setColor(0xfff5f5f7);
            d.setStroke(Math.max(1, aDp(1)), 0xffffffff);
            warehousePill.setTextColor(0xff0b0e14);
            float scale = host.reduced ? 1f : 1.035f;
            DetailScreen.applyButtonFocusScale(host, warehousePill, scale, 130);
        } else {
            d.setColor(0x28ffffff);
            d.setStroke(Math.max(1, aDp(1)), 0x66ffffff);
            warehousePill.setTextColor(0xfff5f5f7);
            DetailScreen.applyButtonFocusScale(host, warehousePill, 1f, 130);
        }
        if (!hadBg) {
            warehousePill.setTypeface(null, Typeface.BOLD);
            warehousePill.setPadding(aDp(16), aDp(7), aDp(16), aDp(7));
        }
    }

    static String cleanSynopsisText(String raw) {
        if (raw == null) return "";
        String text = raw.trim();
        if (text.isEmpty() || TvCuratedHome.looksLikeMetadataSubtitle(text)) return "";
        return text;
    }

    private void updateSynopsisText(String raw) {
        String text = cleanSynopsisText(raw);
        synopsisView.setText(text);
        synopsisView.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        synopsisMoreBtn.setVisibility(text.length() > 64 ? View.VISIBLE : View.GONE);
        wireWorkbenchFocusLinks();
    }

    void setDetectedSeasonCount(int seasons) {
        if (seasons > detectedSeasonCount) {
            detectedSeasonCount = seasons;
            rebuildNameplateBadges();
        }
    }

    void setBookmark(WatchHistory.Entry bookmark) {
        String focusTag = focusTagAfterRefresh(site, video);
        this.currentBookmark = bookmark;
        rebuildNameplateBadges();
        renderTier3Episodes(focusTag);
        wireWorkbenchFocusLinks();
    }

    enum SourceHero {
        PLAY(""),
        LOADING("正在获取线路…"),
        RETRY("重试本源"),
        UNAVAILABLE("暂无可用线路");
        final String label;

        SourceHero(String label) {
            this.label = label;
        }
    }

    static SourceHero sourceHero(
            Cms.Site site, Cms.Video video, boolean hasPlayAction, boolean finished) {
        if (hasPlayAction && Cms.hasPlayableLines(video)) return SourceHero.PLAY;
        if (!finished) return SourceHero.LOADING;
        return site != null
                        && !TvCuratedHome.isCuratedSite(site)
                        && video != null
                        && video.id != null
                        && !video.id.trim().isEmpty()
                ? SourceHero.RETRY
                : SourceHero.UNAVAILABLE;
    }

    void setSourceLoading(String message) {
        setSourceRequestStatus(message, false);
    }

    void setSourceFailure(String message) {
        setSourceRequestStatus(message, true);
    }

    private void setSourceRequestStatus(String message, boolean finished) {
        setLoadingStatus(message);
        SourceHero action =
                sourceHero(site, video, play.isEnabled() && !heroRetriesSource, finished);
        if (action == SourceHero.PLAY) return;
        heroRetriesSource = action == SourceHero.RETRY;
        play.setEnabled(heroRetriesSource);
        play.setText(action.label);
        DetailScreen.styleHeroPlayButton(host, play, play.hasFocus());
        wireWorkbenchFocusLinks();
    }

    void setLoadingStatus(String message) {
        String text = message == null ? "" : message.trim();
        statusView.setText(text);
        statusView.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    void setSeasonsAction(String label, Runnable action) {
        this.seasonsAction = action;
        if (action == null || label == null || label.trim().isEmpty()) {
            seasonsBtn.setVisibility(View.GONE);
        } else {
            seasonsBtn.setText(label.trim());
            seasonsBtn.setVisibility(View.VISIBLE);
        }
        wireWorkbenchFocusLinks();
    }

    void setScrapeAction(Runnable action) {
        this.scrapeAction = action;
        scrapeBtn.setVisibility(action == null ? View.GONE : View.VISIBLE);
        wireWorkbenchFocusLinks();
    }

    void setAllSourceSearchAction(Runnable action) {
        this.allSourceSearchAction = action;
        allSourceSearchBtn.setVisibility(View.VISIBLE);
        wireWorkbenchFocusLinks();
    }

    int getActiveInlineLineIndex() {
        return activeInlineLineIdx;
    }

    int getActiveInlinePage() {
        return activeInlinePage;
    }

    /**
     * Patches the live detail screen in-place when async source detail / curated lookup / source
     * switching finishes, keeping the official backdrop and Douban enrichment completely intact with
     * zero screen flash.
     */
    void bindResolvedVideo(
            Cms.Site resolvedSite,
            Cms.Video resolvedVideo,
            WatchHistory.Entry bookmark,
            boolean isFavorite,
            String playLabel,
            String episodesButtonLabel,
            String episodeFileCaption,
            String historyCaption) {
        String focusTag =
                focusTagAfterRefresh(
                        resolvedSite == null ? site : resolvedSite,
                        resolvedVideo == null ? video : resolvedVideo);
        if (resolvedSite != null) this.site = resolvedSite;
        if (resolvedVideo != null) this.video = resolvedVideo;
        if (this.video != null) {
            cover.setVideoIdentity(this.site != null ? this.site.key : "", this.video);
            if (this.video.backdrop != null && !this.video.backdrop.trim().isEmpty()) {
                cover.setKnownBackdropUrl(this.video.backdrop);
            }
        }
        this.currentBookmark = bookmark;

        boolean playable = Cms.hasPlayableLines(this.video);
        heroRetriesSource = false;
        play.setEnabled(playable);
        play.setText(playLabel != null && !playLabel.isEmpty() ? playLabel : "► 开始播放");
        if (playable
                && !autoPlayDetailTriggered
                && host.prefs != null
                && host.prefs.getBoolean(Prefs.AUTO_PLAY_DETAIL, false)) {
            autoPlayDetailTriggered = true;
            play.postDelayed(() -> {
                if (play.isAttachedToWindow() && play.isEnabled()) {
                    play.performClick();
                }
            }, 260L);
        }
        DetailScreen.styleHeroPlayButton(host, play, play.hasFocus());
        episodesBtn.setEnabled(playable);
        episodesBtn.setVisibility(View.GONE);
        if (episodesButtonLabel != null && !episodesButtonLabel.isEmpty()) {
            episodesBtn.setText(episodesButtonLabel);
        }
        setFavorite(isFavorite);

        String continueLine =
                formatContinuePlaySubtitle(bookmark, episodeFileCaption, historyCaption);
        if (!continueLine.isEmpty()) {
            episodeFileView.setText(continueLine);
            episodeFileView.setVisibility(View.VISIBLE);
            historyView.setText("");
            historyView.setVisibility(View.GONE);
        } else {
            episodeFileView.setText(episodeFileCaption == null ? "" : episodeFileCaption);
            episodeFileView.setVisibility(
                    episodeFileView.getText().length() > 0 ? View.VISIBLE : View.GONE);
            historyView.setText(historyCaption == null ? "" : historyCaption);
            historyView.setVisibility(
                    historyView.getText().length() > 0 ? View.VISIBLE : View.GONE);
        }

        String resolvedDesc = this.video != null ? cleanSynopsisText(this.video.description) : "";
        if (!resolvedDesc.isEmpty()
                && (synopsisView.getText().length() < 18
                        || officialDetails == null
                        || officialDetails.intro.isEmpty())) {
            updateSynopsisText(resolvedDesc);
        }
        if (this.video != null
                && (officialDetails == null || officialDetails.cast.isEmpty())
                && castAdapter.getItemCount() == 0) {
            populateCast(
                    ImmersivePoster.parseCastNamesFallback(this.video.director, this.video.actor));
        }
        if (this.video != null && cover.getVisibility() == View.VISIBLE) {
            if (this.video.poster != null
                    && !this.video.poster.trim().isEmpty()
                    && (cover.backdrop.rawBitmap == null
                            || cover.backdrop.rawBitmap.isRecycled())) {
                host.poster(this.video.poster.trim(), cover.image, true);
            }
            if (this.video.backdrop != null && !this.video.backdrop.trim().isEmpty()) {
                cover.setKnownBackdropUrl(this.video.backdrop);
            }
            cover.retryArtworkWithEnrichedMeta(
                    this.video, officialDetails, headerLogoUrl.isEmpty());
        }
        rebuildInlineLineAndEpisodeTiers(focusTag);
        refreshTier1Rail();
        rebuildNameplateBadges();
        wireWorkbenchFocusLinks();
    }

    static String formatContinuePlaySubtitle(
            WatchHistory.Entry bookmark, String episodeFileCaption, String historyCaption) {
        if (bookmark == null) return "";
        String resource = episodeFileCaption == null ? "" : episodeFileCaption.trim();
        if (resource.isEmpty()) {
            String line = bookmark.line == null ? "" : bookmark.line.trim();
            String ep = bookmark.episode == null ? "" : bookmark.episode.trim();
            if (!line.isEmpty() && !ep.isEmpty()) resource = line + "  ·  " + ep;
            else if (!ep.isEmpty()) resource = ep;
            else resource = line;
        }
        if (resource.isEmpty()) return historyCaption == null ? "" : historyCaption.trim();
        String progress =
                bookmark.complete()
                        ? "已看完"
                        : PlaybackController.formatTime(bookmark.position)
                                + (bookmark.duration > 0
                                        ? " / " + PlaybackController.formatTime(bookmark.duration)
                                        : "");
        if (!progress.isEmpty()) {
            return "上次播放：" + resource + "  ·  " + progress;
        }
        return "上次播放：" + resource;
    }

    static String formatEpisodeFileCaption(Cms.Line line, Cms.Episode episode) {
        if (episode == null) return "";
        String lineName = line == null || line.name == null ? "" : line.name.trim();
        String epName = episode.name == null ? "" : episode.name.trim();
        String urlFile = extractFilenameFromUrl(episode.url);
        String display = epName;
        if (!urlFile.isEmpty()
                && !urlFile.equalsIgnoreCase(epName)
                && (epName.isEmpty()
                        || epName.length() <= 8
                        || "播放".equals(epName)
                        || "正片".equals(epName)
                        || "高清".equals(epName)
                        || "HD".equalsIgnoreCase(epName))) {
            display = epName.isEmpty() ? urlFile : (epName + " · " + urlFile);
        }
        if (display.isEmpty()) return "";
        return lineName.isEmpty() ? display : (lineName + "  ·  " + display);
    }

    static String extractFilenameFromUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        String trimmed = rawUrl.trim();
        if (!trimmed.regionMatches(true, 0, "http://", 0, 7)
                && !trimmed.regionMatches(true, 0, "https://", 0, 8)) {
            return "";
        }
        String path = extractRawHttpPath(trimmed);
        if (path.isEmpty()) return "";
        int slash = path.lastIndexOf('/');
        String base = slash >= 0 ? path.substring(slash + 1) : path;
        if (base.isEmpty()) return "";
        String decoded = MediaBadges.percentDecodeUtf8PreservePlus(base).trim();
        String lower = decoded.toLowerCase(Locale.ROOT);
        if (lower.equals("index.m3u8")
                || lower.equals("playlist.m3u8")
                || lower.equals("master.m3u8")
                || lower.equals("video.m3u8")
                || lower.equals("play.m3u8")
                || lower.equals("stream.m3u8")
                || lower.equals("stream.ts")
                || lower.endsWith(".php")
                || lower.endsWith(".html")
                || decoded.length() < 5
                || decoded.matches("^[0-9a-fA-F]{16,}\\.[a-z0-9]{2,5}$")) {
            return "";
        }
        if (lower.endsWith(".mp4")
                || lower.endsWith(".mkv")
                || lower.endsWith(".mov")
                || lower.endsWith(".avi")
                || lower.endsWith(".ts")
                || lower.endsWith(".flv")
                || lower.endsWith(".webm")
                || lower.endsWith(".m3u8")) {
            return decoded;
        }
        return "";
    }

    static String extractRawHttpPath(String url) {
        if (url == null) return "";
        int schemeEnd = url.indexOf("://");
        if (schemeEnd < 0) return "";
        int authorityStart = schemeEnd + 3;
        int end = url.length();
        int queryIdx = url.indexOf('?', authorityStart);
        if (queryIdx >= 0 && queryIdx < end) end = queryIdx;
        int hashIdx = url.indexOf('#', authorityStart);
        if (hashIdx >= 0 && hashIdx < end) end = hashIdx;
        int pathStart = url.indexOf('/', authorityStart);
        if (pathStart < 0 || pathStart >= end) return "";
        return url.substring(pathStart, end);
    }

    void updateEpisodeCaption(String caption, String buttonLabel) {
        if (caption != null) {
            String continueLine = formatContinuePlaySubtitle(currentBookmark, caption, "");
            if (!continueLine.isEmpty()) {
                episodeFileView.setText(continueLine);
                episodeFileView.setVisibility(View.VISIBLE);
                historyView.setVisibility(View.GONE);
            } else {
                episodeFileView.setText(caption);
                episodeFileView.setVisibility(caption.isEmpty() ? View.GONE : View.VISIBLE);
            }
        }
        if (buttonLabel != null && !buttonLabel.isEmpty()) {
            episodesBtn.setText(buttonLabel);
        }
        rebuildNameplateBadges();
    }

    private TextView buildNameplatePill(
            String text, int textColor, int fillColor, int strokeColor) {
        TextView pill = host.text(text, 12.5f, textColor);
        pill.setSingleLine(true);
        pill.setTypeface(null, Typeface.BOLD);
        pill.setIncludeFontPadding(false);
        pill.setPadding(host.dp(10), host.dp(4.5f), host.dp(10), host.dp(4.5f));
        pill.setBackground(MobileDetailScreen.glassBg(host, fillColor, strokeColor, 8));
        return pill;
    }

    private String lastNameplateSig = "";
    private String lastRatingsSig = "";
    private String lastPrefetchedDualKey = "";

    private void rebuildNameplateBadges() {
        if (video == null) {
            lastNameplateSig = "";
            lastRatingsSig = "";
            lastPrefetchedDualKey = "";
            nameplateRow.removeAllViews();
            ratingsRow.removeAllViews();
            nameplateRow.setVisibility(View.GONE);
            ratingsRow.setVisibility(View.GONE);
            return;
        }

        // Row 1a: Clean typographic metadata line (year · region · runtime · genre, no noisy pill boxes)
        List<String> factTokens =
                ImmersivePoster.buildOfficialFactBadges(
                        video, officialDetails, detectedSeasonCount);
        String factLine =
                com.poixtig.kino.ui.KinoDetailUiPolicy.formatFactLine(
                        factTokens, resolvedSeasonYear);

        WatchHistory.Entry bookmark = currentBookmark;
        if (bookmark == null && site != null && video.id != null) {
            for (WatchHistory.Entry entry : host.watchHistory()) {
                if (site.key.equals(entry.site) && video.id.equals(entry.id)) {
                    bookmark = entry;
                    break;
                }
            }
        }
        Cms.Line activeLine = null;
        Cms.Episode activeEpisode = null;
        if (video.lines != null && !video.lines.isEmpty()) {
            int lineIdx = Math.max(0, Math.min(activeInlineLineIdx, video.lines.size() - 1));
            activeLine = video.lines.get(lineIdx);
            if (activeLine.episodes != null && !activeLine.episodes.isEmpty()) {
                activeEpisode = activeLine.episodes.get(0);
                if (bookmark != null
                        && Objects.equals(activeLine.name, bookmark.line)
                        && bookmark.episode != null) {
                    for (Cms.Episode ep : activeLine.episodes) {
                        if (bookmark.episode.equals(ep.name)) {
                            activeEpisode = ep;
                            break;
                        }
                    }
                }
            }
        }
        if (activeLine != null && activeEpisode != null) {
            String dualKey =
                    (site != null ? site.key : "")
                            + "|"
                            + (video.id != null ? video.id : "")
                            + "|"
                            + (activeLine.name != null ? activeLine.name : "")
                            + "|"
                            + (activeEpisode.name != null ? activeEpisode.name : "")
                            + "|"
                            + (activeEpisode.url != null ? activeEpisode.url : "");
            if (!dualKey.equals(lastPrefetchedDualKey)) {
                lastPrefetchedDualKey = dualKey;
                PlaybackController.prefetchDetailDualLines(
                        host, site, video, activeLine, activeEpisode);
            }
        }

        // Row 1b: Obsidian monochrome media spec badges (up to 4, fallback to frosted pill)
        List<MediaBadges.Badge> specs =
                MediaBadgeView.extractForHero(host, video.remarks, activeLine, activeEpisode);
        StringBuilder npSig = new StringBuilder(factLine);
        if (specs != null) {
            int maxSpecs = Math.min(4, specs.size());
            for (int i = 0; i < maxSpecs; i++) {
                MediaBadges.Badge sp = specs.get(i);
                npSig.append('|').append(sp.id != null ? sp.id : sp.label);
            }
        }
        npSig.append('|').append(cloudSkipBadgeSource != null ? cloudSkipBadgeSource : "");
        String nextNpSig = npSig.toString();
        if (!nextNpSig.equals(lastNameplateSig)) {
            lastNameplateSig = nextNpSig;
            nameplateRow.removeAllViews();
            if (!factLine.isEmpty()) {
                TextView metaText = host.text(factLine, 14f, 0xf2f5f7fa);
                metaText.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
                metaText.setSingleLine(true);
                metaText.setIncludeFontPadding(false);
                if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(metaText, host.dp(5), 0, host.dp(1), 0x99000000);
                metaText.setPadding(0, host.dp(2), host.dp(6), host.dp(2));
                nameplateRow.addView(metaText, new ViewGroup.LayoutParams(-2, -2));
            }
            if (specs != null) {
                int maxSpecs = Math.min(4, specs.size());
                int badgeH = host.dp(22);
                for (int i = 0; i < maxSpecs; i++) {
                    MediaBadges.Badge sp = specs.get(i);
                    View badgeView = KinoObsidianBadges.createBadgeView(host, sp.id, badgeH);
                    if (badgeView == null) {
                        badgeView = KinoObsidianBadges.createBadgeView(host, sp.label, badgeH);
                    }
                    if (badgeView == null) {
                        badgeView = MediaBadgeView.createPill(host, sp, false, true);
                    }
                    nameplateRow.addView(
                            badgeView,
                            new ViewGroup.LayoutParams(
                                    -2,
                                    badgeView instanceof android.widget.ImageView ? badgeH : -2));
                }
            }
            if (cloudSkipBadgeSource != null && !cloudSkipBadgeSource.isEmpty()) {
                TextView skipPill =
                        buildNameplatePill("云端跳过", 0xfff2f5f7, 0x26ffffff, 0x52ffffff);
                nameplateRow.addView(skipPill, new ViewGroup.LayoutParams(-2, -2));
            }
            nameplateRow.setVisibility(nameplateRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }

        // Row 2: Authentic native brand vector rating icons + crisp bold white score text
        double db = resolvedDouban;
        if (db < 2.0) {
            db = Cms.parseValidDoubanScore(video.doubanScore);
        }
        String nextRatingsSig =
                com.poixtig.kino.ui.KinoDetailUiPolicy.buildRatingsSignature(
                        resolvedImdb,
                        resolvedTmdb,
                        db,
                        resolvedRt,
                        resolvedPopcorn,
                        resolvedMetacritic);
        if (!nextRatingsSig.equals(lastRatingsSig)) {
            lastRatingsSig = nextRatingsSig;
            ratingsRow.removeAllViews();
            if (resolvedImdb >= 1.0 && resolvedImdb <= 10.0) {
                ratingsRow.addView(
                        buildNativeRatingItem(
                                RATING_IMDB,
                                String.format(Locale.US, "%.1f", resolvedImdb),
                                "detail-imdb-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            if (resolvedTmdb >= 1.0 && resolvedTmdb <= 10.0) {
                ratingsRow.addView(
                        buildNativeRatingItem(
                                RATING_TMDB,
                                String.format(Locale.US, "%.1f", resolvedTmdb),
                                "detail-tmdb-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            if (db >= 2.0 && db <= 9.9) {
                ratingsRow.addView(
                        buildNativeRatingItem(
                                RATING_DOUBAN,
                                String.format(Locale.US, "%.1f", db),
                                "detail-douban-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            if (resolvedRt >= 1 && resolvedRt <= 100) {
                ratingsRow.addView(
                        buildNativeRatingItem(RATING_RT, resolvedRt + "%", "detail-rt-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            if (resolvedPopcorn >= 1 && resolvedPopcorn <= 100) {
                ratingsRow.addView(
                        buildNativeRatingItem(
                                RATING_POPCORN, resolvedPopcorn + "%", "detail-popcorn-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            if (resolvedMetacritic >= 1 && resolvedMetacritic <= 100) {
                ratingsRow.addView(
                        buildNativeRatingItem(
                                RATING_MC, String.valueOf(resolvedMetacritic), "detail-mc-rating"),
                        new ViewGroup.LayoutParams(-2, -2));
            }
            ratingsRow.setVisibility(ratingsRow.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }
    }

    static final int RATING_IMDB = 1;
    static final int RATING_TMDB = 2;
    static final int RATING_DOUBAN = 3;
    static final int RATING_RT = 4;
    static final int RATING_POPCORN = 5;
    static final int RATING_MC = 6;

    private LinearLayout buildNativeRatingItem(int brand, String scoreText, String tag) {
        return createRatingItem(host, brand, scoreText, tag);
    }

    static LinearLayout createRatingItem(
            MainActivity host, int brand, String scoreText, String tag) {
        LinearLayout item = host.row();
        item.setTag(tag);
        item.setGravity(Gravity.CENTER_VERTICAL);

        View icon = new NativeRatingBrandView(host, brand);
        int iconW;
        int iconH = host.dp(19);
        if (brand == RATING_IMDB) iconW = host.dp(34);
        else if (brand == RATING_TMDB) iconW = host.dp(36);
        else if (brand == RATING_MC) iconW = host.dp(24);
        else iconW = host.dp(19);
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(iconW, iconH);
        iconLp.rightMargin = host.dp(5);
        item.addView(icon, iconLp);

        TextView score = host.text(scoreText, 14.5f, 0xfff5f7fa);
        score.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        score.setSingleLine(true);
        score.setIncludeFontPadding(false);
        if (!TvGlassTier.isWeakTvGpu()) UiCompat.setShadowLayer(score, host.dp(4), 0, host.dp(1), 0x99000000);
        item.addView(score, new LinearLayout.LayoutParams(-2, -2));
        return item;
    }

    private static final class NativeRatingBrandView extends View {
        private final MainActivity a;
        private final int brand;
        private final android.graphics.Paint p =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.RectF r = new android.graphics.RectF();

        NativeRatingBrandView(MainActivity a, int brand) {
            super(a);
            this.a = a;
            this.brand = brand;
        }

        @Override
        protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float rad = a.dp(4);
            r.set(0, 0, w, h);
            p.setShader(null);
            switch (brand) {
                case RATING_IMDB:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setColor(0xfff5c518);
                    c.drawRoundRect(r, rad, rad, p);
                    drawCenteredText(c, "IMDb", 0xff0b0d12, h * 0.62f, w, h);
                    break;
                case RATING_TMDB:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setShader(
                            new android.graphics.LinearGradient(
                                    0, 0, w, 0, 0xff90cea1, 0xff01b4e4,
                                    android.graphics.Shader.TileMode.CLAMP));
                    c.drawRoundRect(r, rad, rad, p);
                    p.setShader(null);
                    drawCenteredText(c, "TMDB", 0xff0d253f, h * 0.56f, w, h);
                    break;
                case RATING_DOUBAN:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setColor(0xff00b51d);
                    c.drawRoundRect(r, rad, rad, p);
                    drawCenteredText(c, "豆", 0xffffffff, h * 0.66f, w, h);
                    break;
                case RATING_MC:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setColor(0xffffcc34);
                    c.drawRoundRect(r, rad, rad, p);
                    drawCenteredText(c, "MC", 0xffffffff, h * 0.60f, w, h);
                    break;
                case RATING_RT:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setColor(0xfffa320a);
                    c.drawOval(w * 0.08f, h * 0.22f, w * 0.92f, h * 0.96f, p);
                    p.setColor(0xff22c55e);
                    android.graphics.Path leaf = new android.graphics.Path();
                    leaf.moveTo(w * 0.50f, h * 0.06f);
                    leaf.lineTo(w * 0.66f, h * 0.26f);
                    leaf.lineTo(w * 0.50f, h * 0.22f);
                    leaf.lineTo(w * 0.34f, h * 0.26f);
                    leaf.close();
                    c.drawPath(leaf, p);
                    break;
                case RATING_POPCORN:
                    p.setStyle(android.graphics.Paint.Style.FILL);
                    p.setColor(0xfffde68a);
                    c.drawCircle(w * 0.34f, h * 0.30f, w * 0.17f, p);
                    c.drawCircle(w * 0.52f, h * 0.22f, w * 0.19f, p);
                    c.drawCircle(w * 0.68f, h * 0.32f, w * 0.16f, p);
                    p.setColor(0xffef4444);
                    android.graphics.Path bucket = new android.graphics.Path();
                    bucket.moveTo(w * 0.18f, h * 0.38f);
                    bucket.lineTo(w * 0.82f, h * 0.38f);
                    bucket.lineTo(w * 0.72f, h * 0.95f);
                    bucket.lineTo(w * 0.28f, h * 0.95f);
                    bucket.close();
                    c.drawPath(bucket, p);
                    p.setColor(0xffffffff);
                    c.drawRect(w * 0.36f, h * 0.40f, w * 0.46f, h * 0.93f, p);
                    c.drawRect(w * 0.54f, h * 0.40f, w * 0.64f, h * 0.93f, p);
                    break;
                default:
                    break;
            }
        }

        private void drawCenteredText(
                android.graphics.Canvas c, String txt, int color, float sizePx, float w, float h) {
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setColor(color);
            p.setTextSize(sizePx);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            android.graphics.Paint.FontMetrics fm = p.getFontMetrics();
            float cy = h * 0.5f - (fm.ascent + fm.descent) * 0.5f;
            c.drawText(txt, w * 0.5f, cy, p);
        }
    }

    private static android.graphics.drawable.Drawable createVectorSearchIcon(
            MainActivity a, int sizePx, int color) {
        android.graphics.drawable.Drawable d =
                new android.graphics.drawable.Drawable() {
                    private final android.graphics.Paint p =
                            new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                    @Override
                    public void draw(android.graphics.Canvas canvas) {
                        android.graphics.Rect b = getBounds();
                        float s = Math.min(b.width(), b.height());
                        if (s <= 0f) return;
                        float stroke = Math.max(1.6f, s * 0.13f);
                        p.setColor(color);
                        p.setStyle(android.graphics.Paint.Style.STROKE);
                        p.setStrokeWidth(stroke);
                        p.setStrokeCap(android.graphics.Paint.Cap.ROUND);
                        float r = s * 0.31f;
                        float cx = b.left + s * 0.43f;
                        float cy = b.top + s * 0.43f;
                        canvas.drawCircle(cx, cy, r, p);
                        float hStart = r * 0.72f;
                        canvas.drawLine(
                                cx + hStart,
                                cy + hStart,
                                b.left + s * 0.88f,
                                b.top + s * 0.88f,
                                p);
                    }
                    @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
                    @Override public void setColorFilter(android.graphics.ColorFilter cf) { p.setColorFilter(cf); }
                    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
                    @Override public int getIntrinsicWidth() { return sizePx; }
                    @Override public int getIntrinsicHeight() { return sizePx; }
                };
        d.setBounds(0, 0, sizePx, sizePx);
        return d;
    }

    static int heroSidePaddingDp(float screenWidthDp) {
        return screenWidthDp < 640f ? Math.max(20, Math.round(screenWidthDp * 0.048f)) : 56;
    }

    static int heroBreathingDp(float screenHeightDp) {
        return Math.max(72, Math.min(220, Math.round(screenHeightDp * 0.36f) - 58));
    }

    private void applyRatings(double dbScore, int rtPercent) {
        if (dbScore >= 2.0 && dbScore <= 9.9) {
            resolvedDouban = dbScore;
        }
        if (rtPercent >= 1 && rtPercent <= 100) {
            resolvedRt = rtPercent;
        }
        rebuildNameplateBadges();
    }

    private void populateCast(List<ImmersivePoster.CastMember> members) {
        if (members == null || members.isEmpty()) {
            castAdapter.submit(null);
            castSection.setVisibility(View.GONE);
            return;
        }
        castSection.setVisibility(View.VISIBLE);
        int limit = Math.min(16, members.size());
        castAdapter.submit(members.subList(0, limit));
    }

    static int castAvatarAccent(String name) {
        String safe = name == null ? "" : name;
        return AVATAR_ACCENTS[(safe.hashCode() & 0x7fffffff) % AVATAR_ACCENTS.length];
    }

    private final class CastViewHolder extends RecyclerView.ViewHolder {
        final GradientDrawable monogramBg;
        final TextView monogram;
        final ImageView photo;
        final TextView nameTv;
        final TextView roleTv;

        CastViewHolder(LinearLayout card) {
            super(card);
            card.setGravity(Gravity.CENTER_HORIZONTAL);
            card.setFocusable(false);
            card.setFocusableInTouchMode(false);
            card.setClickable(false);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            card.setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(4));

            int avatarPx = host.dp(58);
            FrameLayout avatarFrame = new FrameLayout(host);
            monogramBg = new GradientDrawable();
            monogramBg.setShape(GradientDrawable.OVAL);
            avatarFrame.setBackground(monogramBg);
            avatarFrame.setOutlineProvider(OVAL_OUTLINE);
            avatarFrame.setClipToOutline(true);

            monogram = host.text("?", 19, 0xf0ffffff);
            monogram.setTypeface(null, Typeface.BOLD);
            monogram.setGravity(Gravity.CENTER);
            avatarFrame.addView(monogram, new FrameLayout.LayoutParams(-1, -1));

            photo = new ImageView(host);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            avatarFrame.addView(photo, new FrameLayout.LayoutParams(-1, -1));

            FrameLayout ringWrap = new FrameLayout(host);
            int ringPad = host.dp(2);
            ringWrap.setPadding(ringPad, ringPad, ringPad, ringPad);
            GradientDrawable ring = new GradientDrawable();
            ring.setShape(GradientDrawable.OVAL);
            ring.setColor(0x00000000);
            ring.setStroke(Math.max(1, host.dp(1)), 0x36ffffff);
            ringWrap.setBackground(ring);
            ringWrap.addView(avatarFrame, new FrameLayout.LayoutParams(avatarPx, avatarPx));
            card.addView(
                    ringWrap,
                    new LinearLayout.LayoutParams(avatarPx + ringPad * 2, avatarPx + ringPad * 2));

            nameTv = host.text("", 12.5f, 0xeeffffff);
            nameTv.setSingleLine(true);
            nameTv.setEllipsize(TextUtils.TruncateAt.END);
            nameTv.setGravity(Gravity.CENTER);
            nameTv.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams nameLp = new LinearLayout.LayoutParams(-1, -2);
            nameLp.topMargin = host.dp(8);
            card.addView(nameTv, nameLp);

            roleTv = host.text("", 11, 0x9cd4dae6);
            roleTv.setSingleLine(true);
            roleTv.setEllipsize(TextUtils.TruncateAt.END);
            roleTv.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams roleLp = new LinearLayout.LayoutParams(-1, -2);
            roleLp.topMargin = host.dp(2);
            card.addView(roleTv, roleLp);
        }
    }

    private final class CastStripAdapter extends RecyclerView.Adapter<CastViewHolder> {
        private final List<ImmersivePoster.CastMember> items = new ArrayList<>();

        void submit(List<ImmersivePoster.CastMember> next) {
            items.clear();
            if (next != null) items.addAll(next);
            notifyDataSetChanged();
        }

        @Override
        public CastViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            LinearLayout card = host.vertical();
            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(host.dp(88), -2);
            card.setLayoutParams(lp);
            return new CastViewHolder(card);
        }

        @Override
        public void onBindViewHolder(CastViewHolder holder, int position) {
            ImmersivePoster.CastMember member = items.get(position);
            String safeName = member == null || member.name == null ? "" : member.name;
            String safeAvatar =
                    member == null || member.avatarUrl == null ? "" : member.avatarUrl;
            holder.itemView.setTag("detail-cast:" + position);
            RecyclerView.LayoutParams lp =
                    (RecyclerView.LayoutParams) holder.itemView.getLayoutParams();
            lp.leftMargin = position > 0 ? host.dp(18) : 0;
            holder.itemView.setLayoutParams(lp);

            holder.monogramBg.setColor(castAvatarAccent(safeName));
            holder.monogram.setText(
                    safeName.isEmpty() ? "?" : safeName.substring(0, Math.min(1, safeName.length())));
            holder.photo.setImageDrawable(null);
            if (!safeAvatar.isEmpty()) {
                holder.photo.setVisibility(View.VISIBLE);
                host.poster(safeAvatar, holder.photo, false);
            } else {
                holder.photo.setVisibility(View.GONE);
            }
            holder.nameTv.setText(safeName);
            if (member != null && !member.role.isEmpty()) {
                holder.roleTv.setText(member.role);
                holder.roleTv.setVisibility(View.VISIBLE);
            } else {
                holder.roleTv.setText("");
                holder.roleTv.setVisibility(View.GONE);
            }
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private void styleHeartFavorite(boolean focused, boolean selected) {
        boolean hadBg = favorite.getBackground() instanceof GradientDrawable;
        GradientDrawable d = DetailScreen.reuseOrCreatePillDrawable(favorite, host.dp(23));
        if (focused) {
            d.setColor(0xffffffff);
            d.setStroke(Math.max(1, host.dp(1.5f)), 0xffffffff);
            favorite.setTextColor(selected ? 0xffd92d20 : 0xff14161c);
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.BOLD);
                favorite.setElevation(host.dp(6));
            }
            float s = host.reduced ? 1f : 1.04f;
            DetailScreen.applyButtonFocusScale(host, favorite, s, 130);
        } else if (selected) {
            d.setColor(0x3aff3b30);
            d.setStroke(Math.max(1, host.dp(1)), 0x80ff453a);
            favorite.setTextColor(0xffff6b63);
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.BOLD);
                favorite.setElevation(0);
            }
            DetailScreen.applyButtonFocusScale(host, favorite, 1f, 130);
        } else {
            d.setColor(0x58181d28);
            d.setStroke(Math.max(1, host.dp(1)), 0x42ffffff);
            favorite.setTextColor(0xecffffff);
            if (!TvGlassTier.isWeakTvGpu()) {
                favorite.setTypeface(null, Typeface.NORMAL);
                favorite.setElevation(0);
            }
            DetailScreen.applyButtonFocusScale(host, favorite, 1f, 130);
        }
        if (!hadBg) {
            if (TvGlassTier.isWeakTvGpu()) favorite.setTypeface(null, Typeface.BOLD);
            favorite.setPadding(host.dp(18), host.dp(10), host.dp(18), host.dp(10));
        }
    }

    void setFavorite(boolean selected) {
        favorite.setText(selected ? "♥ 已收藏" : "♡ 收藏");
        favorite.setSelected(selected);
        favorite.setContentDescription(selected ? "已收藏，点击取消收藏" : "收藏");
        styleHeartFavorite(favorite.hasFocus(), selected);
    }

    private void updateScrollCueForScrollY(int scrollY) {
        if (scrollCueView == null) return;
        float alpha = computeScrollCueAlpha(scrollY, host.dp(52));
        if (alpha <= 0.02f) {
            if (scrollCueView.getVisibility() != View.INVISIBLE) {
                scrollCueView.setVisibility(View.INVISIBLE);
            }
            scrollCueView.setAlpha(0f);
            scrollCueView.setTranslationY(host.dp(10));
            stopScrollCueBob();
            return;
        }
        if (scrollCueView.getVisibility() != View.VISIBLE) {
            scrollCueView.setVisibility(View.VISIBLE);
        }
        scrollCueView.setAlpha(alpha);
        scrollCueView.setTranslationY(host.dp(10) * (1f - alpha));
        if (alpha >= 0.95f) {
            startScrollCueBob();
        } else {
            stopScrollCueBob();
        }
    }

    private void startScrollCueBob() {
        if (scrollCueArrow == null || host.reduced || TvGlassTier.isWeakTvGpu()) return;
        if (scrollCueBobAnim != null && scrollCueBobAnim.isRunning()) return;
        scrollCueBobAnim =
                android.animation.ObjectAnimator.ofFloat(
                        scrollCueArrow, View.TRANSLATION_Y, -host.dp(1.5f), host.dp(2.5f));
        scrollCueBobAnim.setDuration(900L);
        scrollCueBobAnim.setRepeatMode(android.animation.ValueAnimator.REVERSE);
        scrollCueBobAnim.setRepeatCount(android.animation.ValueAnimator.INFINITE);
        scrollCueBobAnim.setInterpolator(
                new android.view.animation.AccelerateDecelerateInterpolator());
        scrollCueBobAnim.start();
    }

    private void stopScrollCueBob() {
        if (scrollCueBobAnim != null) {
            scrollCueBobAnim.cancel();
            scrollCueBobAnim = null;
        }
        if (scrollCueArrow != null) {
            scrollCueArrow.setTranslationY(0f);
        }
    }

    private static final class ScrollCueArrowView extends View {
        private final android.graphics.Paint topPaint =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Paint bottomPaint =
                new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();

        ScrollCueArrowView(MainActivity a) {
            super(a);
            float stroke = Math.max(1.5f, a.dp(1.6f));
            topPaint.setStyle(android.graphics.Paint.Style.STROKE);
            topPaint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            topPaint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            topPaint.setStrokeWidth(stroke);
            topPaint.setColor(0x90ffffff);

            bottomPaint.setStyle(android.graphics.Paint.Style.STROKE);
            bottomPaint.setStrokeCap(android.graphics.Paint.Cap.ROUND);
            bottomPaint.setStrokeJoin(android.graphics.Paint.Join.ROUND);
            bottomPaint.setStrokeWidth(stroke);
            bottomPaint.setColor(0xf2ffffff);
        }

        @Override
        protected void onDraw(android.graphics.Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float left = w * 0.16f;
            float right = w * 0.84f;
            float mid = w * 0.5f;

            path.reset();
            path.moveTo(left, h * 0.16f);
            path.lineTo(mid, h * 0.44f);
            path.lineTo(right, h * 0.16f);
            canvas.drawPath(path, topPaint);

            path.reset();
            path.moveTo(left, h * 0.52f);
            path.lineTo(mid, h * 0.82f);
            path.lineTo(right, h * 0.52f);
            canvas.drawPath(path, bottomPaint);
        }
    }
}
