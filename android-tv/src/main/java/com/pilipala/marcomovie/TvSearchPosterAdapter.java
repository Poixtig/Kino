package com.pilipala.marcomovie;

import com.poixtig.kino.ui.KinoTvSearchArtTheme;
import com.poixtig.kino.ui.KinoTvSearchPosterArtView;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.*;

/**
 * DiffUtil-backed RecyclerView adapter for TV 2:3 poster wall and netdisk wide search cards,
 * extracted from {@link GlobalSearchScreen}.
 */
final class TvSearchPosterAdapter
        extends RecyclerView.Adapter<TvSearchPosterAdapter.CardHolder> {
    static final int VIEW_TYPE_POSTER = 0;
    static final int VIEW_TYPE_NETDISK_WIDE = 1;
    final List<TvSearchMatcher.Hit> items = new ArrayList<>();
    private KinoTvSearchArtTheme artTheme;
    private KinoTvSearchArtTheme netdiskThumbTheme;
    private final GlobalSearchScreen host;
    private final MainActivity a;

    TvSearchPosterAdapter(GlobalSearchScreen host) {
        this.host = host;
        this.a = host.a;
    }

    private KinoTvSearchArtTheme ensureArtTheme() {
        if (artTheme == null
                || artTheme.artW != host.tvCardPosterWidthPx
                || artTheme.artH != host.tvCardPosterHeightPx) {
            artTheme = new KinoTvSearchArtTheme(host.tvCardPosterWidthPx, host.tvCardPosterHeightPx, a.getResources().getDisplayMetrics().density, a.getResources().getDisplayMetrics().scaledDensity, GlobalSearchScreen.BG_PAGE);
        }
        return artTheme;
    }

    private KinoTvSearchArtTheme ensureNetdiskThumbTheme() {
        if (netdiskThumbTheme == null) {
            netdiskThumbTheme = new KinoTvSearchArtTheme(a.dp(74), a.dp(106), a.getResources().getDisplayMetrics().density, a.getResources().getDisplayMetrics().scaledDensity, GlobalSearchScreen.BG_PAGE);
        }
        return netdiskThumbTheme;
    }

    @Override
    public int getItemViewType(int position) {
        return VIEW_TYPE_POSTER;
    }

    void refreshThemeAndSizes(RecyclerView rv) {
        KinoTvSearchArtTheme theme = ensureArtTheme();
        if (rv == null) return;
        for (int i = 0; i < rv.getChildCount(); i++) {
            View child = rv.getChildAt(i);
            RecyclerView.ViewHolder vh = rv.getChildViewHolder(child);
            if (vh instanceof CardHolder) {
                CardHolder h = (CardHolder) vh;
                if (h.isWide) continue;
                h.posterArt.updateTheme(theme);
                ViewGroup.LayoutParams pLp = h.posterArt.getLayoutParams();
                if (pLp != null) {
                    pLp.width = host.tvCardPosterWidthPx;
                    pLp.height = host.tvCardPosterHeightPx;
                    h.posterArt.setLayoutParams(pLp);
                }
                ViewGroup.LayoutParams tLp = h.title.getLayoutParams();
                if (tLp != null) {
                    tLp.width = host.tvCardPosterWidthPx;
                    h.title.setLayoutParams(tLp);
                }
                ViewGroup.LayoutParams mLp = h.meta.getLayoutParams();
                if (mLp != null) {
                    mLp.width = host.tvCardPosterWidthPx;
                    h.meta.setLayoutParams(mLp);
                }
            }
        }
        rv.requestLayout();
    }

    void clearAll() {
        int n = items.size();
        if (n == 0) return;
        items.clear();
        notifyItemRangeRemoved(0, n);
    }

    void submitList(final List<TvSearchMatcher.Hit> next) {
        final List<TvSearchMatcher.Hit> oldList = new ArrayList<>(items);
        final List<TvSearchMatcher.Hit> newList = next == null ? Collections.emptyList() : next;
        DiffUtil.DiffResult diff =
                DiffUtil.calculateDiff(
                        new DiffUtil.Callback() {
                            @Override
                            public int getOldListSize() {
                                return oldList.size();
                            }

                            @Override
                            public int getNewListSize() {
                                return newList.size();
                            }

                            @Override
                            public boolean areItemsTheSame(int oldPos, int newPos) {
                                return oldList.get(oldPos)
                                        .stableKey()
                                        .equals(newList.get(newPos).stableKey());
                            }

                            @Override
                            public boolean areContentsTheSame(int oldPos, int newPos) {
                                TvSearchMatcher.Hit o = oldList.get(oldPos);
                                TvSearchMatcher.Hit n = newList.get(newPos);
                                return o.hitId().equals(n.hitId())
                                        && o.sourceCount == n.sourceCount
                                        && TextUtils.equals(o.qualityBadge, n.qualityBadge)
                                        && TextUtils.equals(o.video.title, n.video.title)
                                        && TextUtils.equals(o.video.year, n.video.year)
                                        && TextUtils.equals(o.video.remarks, n.video.remarks)
                                        && TextUtils.equals(o.video.tag, n.video.tag)
                                        && TextUtils.equals(o.video.poster, n.video.poster)
                                        && TextUtils.equals(o.site.name, n.site.name);
                            }
                        },
                        true);
        items.clear();
        items.addAll(newList);
        diff.dispatchUpdatesTo(this);
    }

    int indexOfTag(String fullTag) {
        if (fullTag == null) return -1;
        for (int i = 0; i < items.size(); i++) {
            if (("global-result:" + items.get(i).stableKey()).equals(fullTag)) return i;
        }
        return -1;
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    @Override
    public CardHolder onCreateViewHolder(ViewGroup parent, int viewType) {
        if (viewType == VIEW_TYPE_NETDISK_WIDE) {
            LinearLayout card = a.row();
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setClipChildren(true);
            card.setClipToPadding(false);
            card.setPadding(a.dp(10), a.dp(10), a.dp(12), a.dp(10));
            GradientDrawable wideBg = new GradientDrawable();
            wideBg.setCornerRadius(a.dp(10));
            wideBg.setColor(0xaa161c26);
            card.setBackground(wideBg);
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);

            KinoTvSearchArtTheme thumbTheme = ensureNetdiskThumbTheme();
            KinoTvSearchPosterArtView posterArt = new KinoTvSearchPosterArtView(a, thumbTheme);
            LinearLayout.LayoutParams posterLp =
                    new LinearLayout.LayoutParams(thumbTheme.artW, thumbTheme.artH);
            card.addView(posterArt, posterLp);

            LinearLayout infoCol = a.vertical();
            LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, -2, 1f);
            colLp.leftMargin = a.dp(12);
            card.addView(infoCol, colLp);

            TextView title = a.text("", 14f, 0xffeef4fc);
            title.setTypeface(null, Typeface.BOLD);
            title.setMaxLines(3);
            title.setEllipsize(TextUtils.TruncateAt.END);
            title.setLineSpacing(a.dp(1.5f), 1f);
            title.setIncludeFontPadding(false);
            infoCol.addView(title, new LinearLayout.LayoutParams(-1, -2));

            TextView specs = a.text("", 14f, 0xffd0d7e2);
            specs.setTypeface(null, Typeface.BOLD);
            specs.setMaxLines(2);
            specs.setEllipsize(TextUtils.TruncateAt.END);
            specs.setIncludeFontPadding(false);
            LinearLayout.LayoutParams specsLp = new LinearLayout.LayoutParams(-1, -2);
            specsLp.topMargin = a.dp(5);
            infoCol.addView(specs, specsLp);

            TextView meta = a.text("", 14f, GlobalSearchScreen.TEXT_MUTED);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            meta.setIncludeFontPadding(false);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(-1, -2);
            metaLp.topMargin = a.dp(4);
            infoCol.addView(meta, metaLp);

            RecyclerView.LayoutParams cellLp =
                    new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            cellLp.setMargins(a.dp(3), a.dp(2), a.dp(3), a.dp(6));
            card.setLayoutParams(cellLp);

            return new CardHolder(card, wideBg, posterArt, title, specs, meta, true);
        }

        LinearLayout card = a.vertical();
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(7));
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setClickable(true);
        UiCompat.setDefaultFocusHighlightEnabled(card, false);

        final KinoTvSearchArtTheme artTheme = ensureArtTheme();
        KinoTvSearchPosterArtView posterArt = new KinoTvSearchPosterArtView(a, artTheme);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            posterArt.setOutlineProvider(
                    new android.view.ViewOutlineProvider() {
                        @Override
                        public void getOutline(View view, android.graphics.Outline outline) {
                            int w = Math.max(1, view.getWidth());
                            int h = Math.max(1, view.getHeight());
                            outline.setRoundRect(0, 0, w, h, artTheme.cornerSizePx);
                            outline.setAlpha(0.74f);
                        }
                    });
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                posterArt.setOutlineAmbientShadowColor(0x99000000);
                posterArt.setOutlineSpotShadowColor(0xc4000000);
            }
        }
        LinearLayout.LayoutParams posterLp =
                new LinearLayout.LayoutParams(host.tvCardPosterWidthPx, host.tvCardPosterHeightPx);
        posterLp.gravity = Gravity.CENTER_HORIZONTAL;
        card.addView(posterArt, posterLp);

        TextView title = a.text("", 14.5f, 0xffd7e0ec);
        title.setTypeface(null, Typeface.BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setLineSpacing(a.dp(1.5f), 1f);
        title.setIncludeFontPadding(false);
        LinearLayout.LayoutParams titleLp =
                new LinearLayout.LayoutParams(host.tvCardPosterWidthPx, -2);
        titleLp.topMargin = a.dp(7);
        card.addView(title, titleLp);

        TextView meta = a.text("", 11.5f, GlobalSearchScreen.TEXT_MUTED);
        meta.setSingleLine(true);
        meta.setEllipsize(TextUtils.TruncateAt.END);
        meta.setIncludeFontPadding(false);
        LinearLayout.LayoutParams metaLp =
                new LinearLayout.LayoutParams(host.tvCardPosterWidthPx, -2);
        metaLp.topMargin = a.dp(3);
        card.addView(meta, metaLp);

        RecyclerView.LayoutParams cellLp =
                new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        cellLp.setMargins(0, 0, 0, a.dp(3));
        card.setLayoutParams(cellLp);

        return new CardHolder(card, null, posterArt, title, null, meta, false);
    }

    @Override
    public void onBindViewHolder(final CardHolder holder, int position) {
        final TvSearchMatcher.Hit hit = items.get(position);
        final Cms.Site site = hit.site;
        final Cms.Video video = hit.video;
        final String cardTag = "global-result:" + hit.stableKey();

        holder.boundKey = hit.stableKey();
        final int seq = ++holder.bindSeq;
        holder.itemView.setTag(cardTag);
        String displayTitle = TvTitleNormalizer.cleanDisplayTitle(video.title);
        String cardMeta = KinoSearchResultsController.formatHitMeta(hit);
        holder.title.setText(displayTitle);
        holder.meta.setText(cardMeta);
        if (holder.specs != null) {
            holder.specs.setText(host.formatNetdiskSpecLine(video));
        }
        holder.itemView.setContentDescription(displayTitle + " " + cardMeta);

        final int artW = holder.isWide ? ensureNetdiskThumbTheme().artW : host.tvCardPosterWidthPx;
        final int artH = holder.isWide ? ensureNetdiskThumbTheme().artH : host.tvCardPosterHeightPx;
        final int scope = host.searchArtworkScope;
        ImageLoader.unbindBitmapTarget(holder.posterArt);
        Bitmap cached = ImageLoader.cachedPosterBitmap(a, video.poster, artW, artH);
        holder.posterArt.setPosterBitmap(cached);
        if (cached == null && video.poster != null && !video.poster.isEmpty()) {
            ImageLoader.loadPosterBitmap(
                    a,
                    video.poster,
                    artW,
                    artH,
                    host.pageTicket,
                    scope,
                    holder.posterArt,
                    bmp -> {
                        if (host.current()
                                && holder.bindSeq == seq
                                && scope == host.searchArtworkScope
                                && !ImageLoader.isScopeCancelled(scope)) {
                            holder.posterArt.setPosterBitmap(bmp);
                        }
                    });
        }

        // Show immediate / RAM-cached Douban rating with zero background HTTP thread storm
        // during active TV remote browsing.
        String badgeLabel = "";
        if (!SourceController.isConfigOrNetdiskActionCard(site, video)) {
            double score = DoubanScoreRepository.extractImmediateScore(video);
            if (score < 2.0 && !a.privateMode) {
                String lookupKey =
                        DoubanScoreRepository.normalizeLookupKey(video.title, video.year);
                DoubanScoreRepository.CacheEntry entry =
                        DoubanScoreRepository.getCached(a, lookupKey);
                if (entry != null && entry.score >= 2.0) {
                    score = entry.score;
                }
            }
            if (score >= 2.0) {
                badgeLabel = DoubanScoreRepository.formatBadgeText(score);
            }
        }
        holder.posterArt.setBadgeText(badgeLabel);

        holder.applyFocusVisual(holder.itemView.hasFocus(), false);

        final String query = host.submitted;
        holder.itemView.setOnClickListener(
                v -> {
                    if (!host.current()) return;
                    if (!a.isSiteEnabledInMultiSource(site.key)) {
                        a.toast("该片源所属订阅已停用，请先重新启用来源");
                        return;
                    }
                    host.sourceFocus.put(host.activeFilter, cardTag);
                    host.rememberSourcePosition();
                    host.saveHistory(query);
                    a.openListing(site, video);
                });
        holder.itemView.setOnFocusChangeListener(
                (v, focused) -> {
                    if (holder.pendingPrefetch != null) {
                        v.removeCallbacks(holder.pendingPrefetch);
                        holder.pendingPrefetch = null;
                    }
                    if (focused) {
                        host.sourceFocus.put(host.activeFilter, cardTag);
                        host.deferPendingPhoneticLearn();
                        if (!a.reduced && a.isSiteEnabledInMultiSource(site.key)) {
                            Runnable prefetchTask =
                                    () -> {
                                        holder.pendingPrefetch = null;
                                        if (host.current()
                                                && v.hasFocus()
                                                && holder.bindSeq == seq
                                                && a.isSiteEnabledInMultiSource(site.key)) {
                                            SourceController.prefetchDetail(a, site, video);
                                        }
                                    };
                            holder.pendingPrefetch = prefetchTask;
                            v.postDelayed(prefetchTask, 260);
                        }
                    } else if (host.deferredRerankPending && host.tvResultRecycler != null) {
                        host.tvResultRecycler.post(
                                () -> {
                                    if (host.current()
                                            && host.deferredRerankPending
                                            && host.focusedTag(host.tvResultRecycler) == null) {
                                        host.renderTvResults();
                                    }
                                });
                    }
                    holder.applyFocusVisual(focused, !a.reduced);
                });
        holder.itemView.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                    int pos = holder.getBindingAdapterPosition();
                    if (pos == RecyclerView.NO_POSITION) return false;
                    GridLayoutManager.SpanSizeLookup ssl =
                            host.tvResultLayout != null ? host.tvResultLayout.getSpanSizeLookup() : null;
                    int spanIdx =
                            ssl != null ? ssl.getSpanIndex(pos, host.columns) : (pos % host.columns);
                    int spanSize = ssl != null ? ssl.getSpanSize(pos) : 1;
                    int groupIdx =
                            ssl != null ? ssl.getSpanGroupIndex(pos, host.columns) : (pos / host.columns);
                    if (keyCode == KeyEvent.KEYCODE_DPAD_UP && groupIdx == 0) {
                        if (host.sourceFilters != null
                                && host.sourceFilters.isShown()
                                && host.focusActiveFilterPill()) return true;
                        if (host.suggestionScroll != null
                                && host.suggestionScroll.getVisibility() == View.VISIBLE
                                && host.titleSuggestions != null) {
                            View firstSug = GlobalSearchScreen.findFirstFocusable(host.titleSuggestions);
                            if (firstSug != null) {
                                firstSug.requestFocus();
                                return true;
                            }
                        }
                        return host.focusActiveFilterPill();
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT && spanIdx == 0) {
                        return host.restoreLeftFocus();
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                            && (spanIdx + spanSize >= host.columns || pos == items.size() - 1)) {
                        return true;
                    } else if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        int lastGroup =
                                ssl != null
                                        ? ssl.getSpanGroupIndex(items.size() - 1, host.columns)
                                        : ((items.size() - 1) / host.columns);
                        if (groupIdx >= lastGroup
                                && host.moreResults != null
                                && host.moreResults.getVisibility() == View.VISIBLE) {
                            host.moreResults.requestFocus();
                            return true;
                        }
                    }
                    return false;
                });
    }

    @Override
    public void onViewRecycled(CardHolder holder) {
        super.onViewRecycled(holder);
        holder.bindSeq++;
        if (holder.pendingPrefetch != null) {
            holder.itemView.removeCallbacks(holder.pendingPrefetch);
            holder.pendingPrefetch = null;
        }
        holder.stopFocusSpring();
        ImageLoader.unbindBitmapTarget(holder.posterArt);
        holder.posterArt.clearPoster();
        holder.itemView.setOnClickListener(null);
        holder.itemView.setOnFocusChangeListener(null);
        holder.itemView.setOnKeyListener(null);
    }

    final class CardHolder extends RecyclerView.ViewHolder {
        final GradientDrawable wideBg;
        final KinoTvSearchPosterArtView posterArt;
        final TextView title;
        final TextView specs;
        final TextView meta;
        final boolean isWide;
        final MotionSpring liftProgress = new MotionSpring(0f, 17.5f, 0.002f);
        MotionLoop.Step liftStep;
        String boundKey = "";
        int bindSeq;
        Runnable pendingPrefetch;

        CardHolder(
                View itemView,
                GradientDrawable wideBg,
                KinoTvSearchPosterArtView posterArt,
                TextView title,
                TextView specs,
                TextView meta,
                boolean isWide) {
            super(itemView);
            this.wideBg = wideBg;
            this.posterArt = posterArt;
            this.title = title;
            this.specs = specs;
            this.meta = meta;
            this.isWide = isWide;
        }

        void stopFocusSpring() {
            if (liftStep != null) {
                MotionLoop.remove(liftStep);
                liftStep = null;
            }
        }

        void applyLiftProgress(float p) {
            float clamped = Math.max(0f, Math.min(1f, p));
            float scale = 1f + 0.062f * clamped;
            posterArt.setScaleX(scale);
            posterArt.setScaleY(scale);
            if (android.os.Build.VERSION.SDK_INT >= 21) {
                float tz = a.dp(4) * clamped;
                if (Math.abs(posterArt.getTranslationZ() - tz) > 0.05f) {
                    posterArt.setTranslationZ(tz);
                }
                if (Math.abs(itemView.getTranslationZ() - tz) > 0.05f) {
                    itemView.setTranslationZ(tz);
                }
            }
            posterArt.setFocusProgress(clamped);
            title.setTextColor(FocusMotion.lerpColor(0xff9aa5b5, 0xfff5f5f7, clamped));
            meta.setTextColor(FocusMotion.lerpColor(GlobalSearchScreen.TEXT_MUTED, 0xffc6d4e6, clamped));
            float ty = a.dp(4f) * clamped;
            title.setTranslationY(ty);
            meta.setTranslationY(ty);
        }

        void applyFocusVisual(boolean focused, boolean animate) {
            if (wideBg != null) {
                stopFocusSpring();
                posterArt.setArtFocused(focused);
                wideBg.setColor(focused ? 0xff1e2634 : 0xaa161c26);
                wideBg.setStroke(
                        focused ? Math.max(2, a.dp(1.8f)) : 0,
                        focused ? TvV17Theme.FOCUS : Color.TRANSPARENT);
                title.setTextColor(focused ? 0xfff5f5f7 : 0xff9aa5b5);
                if (specs != null) {
                    specs.setTextColor(focused ? 0xffe6e8ec : 0xffd0d7e2);
                }
                meta.setTextColor(focused ? 0xffc6d4e6 : GlobalSearchScreen.TEXT_MUTED);
                return;
            }
            boolean reduced = a.reduced;
            float targetP = (!reduced && focused) ? 1f : 0f;
            posterArt.animate().cancel();
            title.animate().cancel();
            meta.animate().cancel();
            if (!animate || reduced || !posterArt.isAttachedToWindow()) {
                stopFocusSpring();
                liftProgress.snap(targetP);
                applyLiftProgress(targetP);
                if (reduced && focused) {
                    posterArt.setFocusProgress(1f);
                    title.setTextColor(0xfff5f5f7);
                    meta.setTextColor(0xffc6d4e6);
                }
            } else {
                liftProgress.target(targetP);
                if (!liftProgress.step(0f)) {
                    stopFocusSpring();
                    applyLiftProgress(liftProgress.value);
                } else {
                    applyLiftProgress(liftProgress.value);
                    if (liftStep == null) {
                        liftStep =
                                dt -> {
                                    if (!posterArt.isAttachedToWindow()) {
                                        liftStep = null;
                                        return false;
                                    }
                                    boolean moving = liftProgress.step(dt);
                                    applyLiftProgress(liftProgress.value);
                                    if (!moving) liftStep = null;
                                    return moving;
                                };
                        MotionLoop.add(liftStep);
                    }
                }
            }
        }
    }
}
