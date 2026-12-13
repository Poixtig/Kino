package com.pilipala.marcomovie;

import android.graphics.Rect;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

/** Pure Apple tvOS-style Favorites ("收藏") screen replacing the legacy "我的" hub. */
final class TvV17MineScreen {
    private final MainActivity a;

    TvV17MineScreen(MainActivity activity) {
        a = activity;
    }

    void show() {
        a.renderPage("", "");
        if (a.body != null) {
            a.body.setPadding(a.dp(48), a.dp(22), a.dp(48), a.dp(40));
        }

        List<Favorites.Entry> favorites = Favorites.read(a.prefs.getString(Prefs.FAVORITES, "[]"));
        renderHeader(favorites.size());
        a.gap(a.body, 18);

        if (favorites.isEmpty()) {
            TextView empty =
                    a.text("还没有收藏的影片 · 在影片详情页点击「收藏」即可添加到这里", 15f, TvV17Theme.MUTED);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(a.dp(28), a.dp(48), a.dp(28), a.dp(48));
            empty.setBackground(
                    TvV17Surface.rounded(TvV17Theme.SURFACE_CARD, a.dp(16), 0x22ffffff, a.dp(1)));
            a.body.addView(empty, new LinearLayout.LayoutParams(-1, -2));
            return;
        }

        int cols = Math.max(4, Math.min(6, a.windowWidth() / Math.max(1, a.dp(176))));
        final int gapPx = a.dp(16);
        RecyclerView rv = new RecyclerView(a);
        rv.setTag("favorites-grid");
        rv.setFocusable(false);
        rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        rv.setPreserveFocusAfterLayout(true);
        rv.setItemAnimator(null);
        rv.setNestedScrollingEnabled(false);
        rv.setClipChildren(false);
        rv.setClipToPadding(false);
        rv.setPadding(a.dp(6), a.dp(6), a.dp(6), a.dp(16));
        rv.setLayoutManager(new GridLayoutManager(a, cols));
        rv.addItemDecoration(
                new RecyclerView.ItemDecoration() {
                    @Override
                    public void getItemOffsets(
                            Rect outRect,
                            View view,
                            RecyclerView parent,
                            RecyclerView.State state) {
                        outRect.left = gapPx / 2;
                        outRect.right = gapPx / 2;
                        outRect.bottom = gapPx;
                    }
                });
        rv.setAdapter(new FavoritesGridAdapter(favorites, new FavoritesScreen(a)));
        a.body.addView(rv, new LinearLayout.LayoutParams(-1, -2));
    }

    private void renderHeader(int favCount) {
        LinearLayout header = a.row();
        header.setTag("favorites-header");
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView heading = a.text("收藏", 28, TvV17Theme.TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(-2, -2));

        TextView countPill =
                a.text(favCount + " 部", 12.5f, 0xccebebf5);
        countPill.setTypeface(null, Typeface.BOLD);
        countPill.setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(4));
        countPill.setBackground(
                TvV17Surface.rounded(0x1cffffff, a.dp(999), 0x28ffffff, a.dp(1)));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(-2, -2);
        pillLp.leftMargin = a.dp(14);
        header.addView(countPill, pillLp);

        header.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView clock = TvPageSurface.clock(a);
        header.addView(clock, new LinearLayout.LayoutParams(-2, -2));
        a.body.addView(header, new LinearLayout.LayoutParams(-1, -2));
    }

    private final class FavoriteHolder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final ImageView art;
        final TextView name;

        FavoriteHolder(LinearLayout card, ImageView art, TextView name) {
            super(card);
            this.card = card;
            this.art = art;
            this.name = name;
        }
    }

    private final class FavoritesGridAdapter extends RecyclerView.Adapter<FavoriteHolder> {
        private final List<Favorites.Entry> items;
        private final FavoritesScreen handler;

        FavoritesGridAdapter(List<Favorites.Entry> items, FavoritesScreen handler) {
            this.items = items;
            this.handler = handler;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public FavoriteHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            LinearLayout card = a.vertical();
            card.setFocusable(true);
            card.setFocusableInTouchMode(true);
            card.setClickable(true);
            card.setClipChildren(false);
            card.setClipToPadding(false);
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            card.setPadding(a.dp(5), a.dp(5), a.dp(5), a.dp(8));
            card.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));

            ImageView art = new ImageView(a);
            TvV17PosterCard.artwork(a, art);
            card.addView(art, new LinearLayout.LayoutParams(-1, a.dp(212)));

            TextView name = a.text("", 14.5f, TvV17Theme.TEXT);
            name.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            name.setSingleLine(true);
            name.setEllipsize(TextUtils.TruncateAt.END);
            name.setPadding(a.dp(3), a.dp(7), a.dp(3), 0);
            card.addView(name);

            a.pressFeedback(card);
            TvV17PosterCard.focus(a, card, name, false, 12);
            card.setOnFocusChangeListener(
                    (v, focused) -> TvV17PosterCard.focus(a, card, name, focused, 12));
            return new FavoriteHolder(card, art, name);
        }

        @Override
        public void onBindViewHolder(FavoriteHolder h, int position) {
            final Favorites.Entry entry = items.get(position);
            h.card.setTag("mine-favorite:" + entry.key());
            h.art.setImageDrawable(null);
            a.poster(entry.poster, h.art);
            h.name.setText(entry.title == null ? "" : entry.title);
            TvV17PosterCard.focus(a, h.card, h.name, h.card.hasFocus(), 12);

            h.card.setOnClickListener(v -> handler.open(entry));
            h.card.setOnLongClickListener(
                    v -> {
                        handler.manage(entry);
                        return true;
                    });
            TvMenuAction.bind(h.card, () -> handler.manage(entry));
        }
    }
}
