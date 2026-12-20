package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.Collections;
import java.util.List;

/**
 * RecyclerView adapters, ViewHolders, item decoration, and TV focus-locking grid layout manager
 * extracted from {@link SourcePicker}.
 */
final class SourcePickerAdapters {
    private SourcePickerAdapters() {}

    static final class GapItemDecoration extends RecyclerView.ItemDecoration {
        private final int gap;

        GapItemDecoration(int gap) {
            this.gap = gap;
        }

        @Override
        public void getItemOffsets(
                Rect outRect, View view, RecyclerView parent, RecyclerView.State state) {
            outRect.set(gap, gap, gap, gap);
        }
    }

    static final class SiteViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final TextView titleView;
        final TextView statusPill;
        final TextView subView;
        final TextView hintView;
        final GradientDrawable cardBg;
        final int strokePx;
        final FocusMotion.SpringHandle focusSpring;
        final boolean tv;
        SourcePicker.SiteRow boundRow;
        String boundTitle = "";
        String boundSub = "";
        String boundBadge = "";
        boolean lastFocusedState;
        boolean visualInitialized;

        SiteViewHolder(MainActivity a, boolean tv) {
            super(a.vertical());
            this.tv = tv;
            card = (LinearLayout) itemView;
            card.setLayoutParams(
                    new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));

            strokePx = Math.max(1, a.dp(tv ? 2 : 1));
            cardBg = SourcePicker.makeCardDrawable(a, 0x1affffff, 0x26ffffff, 1, 14);

            card.setFocusable(true);
            card.setFocusableInTouchMode(tv);
            card.setClickable(true);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(
                    a.dp(tv ? 16 : 12),
                    a.dp(tv ? 12 : 10),
                    a.dp(tv ? 16 : 12),
                    a.dp(tv ? 12 : 10));
            card.setMinimumHeight(a.dp(tv ? 78 : 64));
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            card.setBackground(cardBg);

            LinearLayout headerRow = a.row();
            headerRow.setGravity(Gravity.CENTER_VERTICAL);

            titleView = a.text("", tv ? 16f : 14.5f, MainActivity.WHITE);
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            titleView.setLineSpacing(a.dp(2), 1.05f);
            SourcePicker.applyFastTextProps(titleView);
            headerRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));

            statusPill = a.text("", tv ? 11.5f : 10.5f, 0xfff5f5f7);
            statusPill.setTypeface(null, Typeface.BOLD);
            statusPill.setSingleLine(true);
            statusPill.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            statusPill.setBackground(a.bg(0x2effffff, 999));
            statusPill.setVisibility(View.GONE);
            LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(-2, -2);
            badgeLp.leftMargin = a.dp(8);
            headerRow.addView(statusPill, badgeLp);
            card.addView(headerRow, new LinearLayout.LayoutParams(-1, -2));

            LinearLayout metaRow = a.row();
            metaRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = a.dp(5);

            subView = a.text("", tv ? 12.5f : 11.5f, 0xffa6a6ad);
            subView.setSingleLine(true);
            subView.setEllipsize(TextUtils.TruncateAt.END);
            SourcePicker.applyFastTextProps(subView);
            metaRow.addView(subView, new LinearLayout.LayoutParams(0, -2, 1f));

            hintView = a.text("菜单管理", tv ? 11f : 10f, 0xffd1d1d6);
            hintView.setSingleLine(true);
            hintView.setVisibility(View.GONE);
            LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(-2, -2);
            hlp.leftMargin = a.dp(8);
            metaRow.addView(hintView, hlp);
            card.addView(metaRow, mlp);

            focusSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            card,
                            tv ? 1.022f : 1.015f,
                            p -> {
                                SourcePicker.SiteRow r = boundRow;
                                if (r == null) return;
                                int idleFill =
                                        r.current ? 0x2effffff : (tv ? 0x16ffffff : 0x1cffffff);
                                int focusFill = r.current ? 0x46ffffff : 0x32ffffff;
                                int idleStroke = r.current ? 0x99ffffff : 0x24ffffff;
                                int focusStroke = MainActivity.WHITE;
                                int idleTitle = r.available ? 0xfff5f5f7 : 0xff8e8e93;
                                int idleSub =
                                        r.current
                                                ? 0xffe5e5ea
                                                : (r.available ? 0xffa1a1a8 : 0xff787880);
                                int focusSub = r.current ? 0xffffffff : 0xffe5e5ea;
                                cardBg.setColor(FocusMotion.lerpColor(idleFill, focusFill, p));
                                cardBg.setStroke(
                                        strokePx,
                                        FocusMotion.lerpColor(idleStroke, focusStroke, p));
                                titleView.setTextColor(
                                        FocusMotion.lerpColor(idleTitle, MainActivity.WHITE, p));
                                subView.setTextColor(FocusMotion.lerpColor(idleSub, focusSub, p));
                            });
        }

        void applyVisualState(boolean focused) {
            SourcePicker.SiteRow r = boundRow;
            if (r == null) return;
            visualInitialized = true;
            lastFocusedState = focused;
            hintView.setVisibility(tv && focused ? View.VISIBLE : View.GONE);
            focusSpring.setFocused(focused);
            focusSpring.refresh();
        }
    }

    interface SiteRowListener {
        void onFocus(SourcePicker.SiteRow row, int position);

        void onClick(SourcePicker.SiteRow row);

        void onMenu(SourcePicker.SiteRow row);

        boolean onKey(SourcePicker.SiteRow row, int position, int keyCode, KeyEvent ev);
    }

    static final class SiteGridAdapter extends RecyclerView.Adapter<SiteViewHolder> {
        private final MainActivity a;
        private final boolean tv;
        private final SiteRowListener listener;
        private List<SourcePicker.SiteRow> items = Collections.emptyList();
        private boolean allGroupView = true;

        SiteGridAdapter(MainActivity a, boolean tv, SiteRowListener listener) {
            this.a = a;
            this.tv = tv;
            this.listener = listener;
            setHasStableIds(true);
        }

        void submit(List<SourcePicker.SiteRow> next, boolean allGroupView) {
            List<SourcePicker.SiteRow> resolved = next == null ? Collections.emptyList() : next;
            if (this.items == resolved && this.allGroupView == allGroupView) {
                return;
            }
            this.items = resolved;
            this.allGroupView = allGroupView;
            notifyDataSetChanged();
        }

        int indexOfKey(String siteKey) {
            if (siteKey == null || siteKey.isEmpty()) return -1;
            for (int i = 0; i < items.size(); i++) {
                if (siteKey.equals(items.get(i).key)) return i;
            }
            return -1;
        }

        @Override
        public long getItemId(int position) {
            return items.get(position).stableId;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public SiteViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            SiteViewHolder vh = new SiteViewHolder(a, tv);
            vh.card.setOnClickListener(
                    v -> {
                        if (vh.boundRow != null) listener.onClick(vh.boundRow);
                    });
            vh.card.setOnLongClickListener(
                    v -> {
                        if (vh.boundRow != null) listener.onMenu(vh.boundRow);
                        return true;
                    });
            vh.card.setOnFocusChangeListener(
                    (v, focused) -> {
                        vh.applyVisualState(focused);
                        if (focused && vh.boundRow != null) {
                            listener.onFocus(vh.boundRow, vh.getBindingAdapterPosition());
                        }
                    });
            vh.card.setOnKeyListener(
                    (v, keyCode, ev) ->
                            vh.boundRow != null
                                    && listener.onKey(
                                            vh.boundRow,
                                            vh.getBindingAdapterPosition(),
                                            keyCode,
                                            ev));
            return vh;
        }

        @Override
        public void onBindViewHolder(SiteViewHolder vh, int position) {
            SourcePicker.SiteRow row = items.get(position);
            SourcePicker.SiteRow prev = vh.boundRow;
            vh.boundRow = row;
            vh.card.setTag("source-choice:" + row.key);
            vh.card.setContentDescription(row.previewLine);
            if (!row.name.equals(vh.boundTitle)) {
                vh.boundTitle = row.name;
                vh.titleView.setText(row.name);
            }
            String badgeText =
                    row.current
                            ? "使用中"
                            : (row.preferred ? "★ 置顶" : (!row.available ? "暂不可用" : ""));
            if (!badgeText.equals(vh.boundBadge)) {
                vh.boundBadge = badgeText;
                if (badgeText.isEmpty()) {
                    vh.statusPill.setVisibility(View.GONE);
                } else {
                    vh.statusPill.setText(badgeText);
                    vh.statusPill.setVisibility(View.VISIBLE);
                }
            }
            String sub = allGroupView ? row.subtitleMultiGroup : row.subtitleSingleGroup;
            if (sub.isEmpty()) {
                if (vh.subView.getVisibility() != View.GONE) {
                    vh.subView.setVisibility(View.GONE);
                }
                vh.boundSub = "";
            } else {
                if (vh.subView.getVisibility() != View.VISIBLE) {
                    vh.subView.setVisibility(View.VISIBLE);
                }
                if (!sub.equals(vh.boundSub)) {
                    vh.boundSub = sub;
                    vh.subView.setText(sub);
                }
            }
            boolean focused = vh.card.hasFocus();
            if (!vh.visualInitialized
                    || focused != vh.lastFocusedState
                    || prev == null
                    || prev.current != row.current
                    || prev.available != row.available) {
                vh.applyVisualState(focused);
            }
        }
    }

    static final class SubscriptionViewHolder extends RecyclerView.ViewHolder {
        final LinearLayout card;
        final TextView titleView;
        final TextView metaView;
        final TextView enabledBadge;
        final GradientDrawable enabledBadgeBg;
        final TextView currentBadge;
        final GradientDrawable cardBg;
        final int strokePx;
        final FocusMotion.SpringHandle focusSpring;
        TvMultiSourceStore.SubscriptionRecord boundRec;
        boolean boundCurrent;

        SubscriptionViewHolder(MainActivity a, boolean tv, int cardGap) {
            super(new FrameLayout(a));
            FrameLayout wrap = (FrameLayout) itemView;
            wrap.setClipChildren(false);
            wrap.setClipToPadding(false);
            wrap.setPadding(cardGap, cardGap, cardGap, cardGap);
            wrap.setLayoutParams(
                    new RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT));

            strokePx = Math.max(1, a.dp(2));
            cardBg = SourcePicker.makeCardDrawable(a, 0x18ffffff, 0x2cffffff, 1, 14);

            card = a.vertical();
            card.setFocusable(true);
            card.setFocusableInTouchMode(tv);
            card.setClickable(true);
            card.setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(14));
            card.setMinimumHeight(a.dp(tv ? 112 : 92));
            UiCompat.setDefaultFocusHighlightEnabled(card, false);
            card.setBackground(cardBg);

            titleView = a.text("", tv ? 18f : 15.5f, MainActivity.WHITE);
            titleView.setTypeface(null, Typeface.BOLD);
            titleView.setMaxLines(2);
            titleView.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(titleView, new LinearLayout.LayoutParams(-1, -2));

            metaView = a.text("", tv ? 13f : 12f, 0xffb9c4cf);
            metaView.setMaxLines(2);
            metaView.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = a.dp(5);
            card.addView(metaView, mlp);

            LinearLayout statesRow = a.row();
            statesRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(-1, -2);
            srLp.topMargin = a.dp(10);

            enabledBadge = a.text("", tv ? 12.5f : 11.5f, 0xffe5e7eb);
            enabledBadge.setTypeface(null, Typeface.BOLD);
            enabledBadge.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            enabledBadgeBg = a.bg(0x26ffffff, 999);
            enabledBadge.setBackground(enabledBadgeBg);
            statesRow.addView(enabledBadge, new LinearLayout.LayoutParams(-2, -2));

            currentBadge = a.text("当前浏览", tv ? 12.5f : 11.5f, 0xffffffff);
            currentBadge.setTypeface(null, Typeface.BOLD);
            currentBadge.setPadding(a.dp(8), a.dp(2), a.dp(8), a.dp(2));
            currentBadge.setBackground(a.bg(0x38ffffff, 999));
            LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-2, -2);
            cbLp.leftMargin = a.dp(8);
            statesRow.addView(currentBadge, cbLp);

            TextView subHint = a.text("确认管理 · 菜单开关", tv ? 11f : 10f, 0xff9e9ea6);
            subHint.setSingleLine(true);
            LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(-2, -2);
            shLp.leftMargin = a.dp(10);
            statesRow.addView(subHint, shLp);

            card.addView(statesRow, srLp);
            wrap.addView(card, new FrameLayout.LayoutParams(-1, -2));

            focusSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            card,
                            1.018f,
                            p -> {
                                int idleFill = boundCurrent ? 0x2cffffff : 0x18ffffff;
                                int focusFill = boundCurrent ? 0x42ffffff : 0x30ffffff;
                                int idleStroke = boundCurrent ? 0x99ffffff : 0x2effffff;
                                cardBg.setColor(FocusMotion.lerpColor(idleFill, focusFill, p));
                                cardBg.setStroke(
                                        strokePx,
                                        FocusMotion.lerpColor(idleStroke, MainActivity.WHITE, p));
                            });
        }

        void applyVisualState(boolean focused) {
            focusSpring.setFocused(focused);
            focusSpring.refresh();
        }
    }

    interface SubscriptionCardListener {
        void onClick(TvMultiSourceStore.SubscriptionRecord rec);

        void onFocus(TvMultiSourceStore.SubscriptionRecord rec, int position);

        boolean onKey(TvMultiSourceStore.SubscriptionRecord rec, int pos, int keyCode, KeyEvent ev);
    }

    static final class SubscriptionGridAdapter
            extends RecyclerView.Adapter<SubscriptionViewHolder> {
        private final MainActivity a;
        private final boolean tv;
        private final int cardGap;
        private final SubscriptionCardListener listener;
        private List<TvMultiSourceStore.SubscriptionRecord> items = Collections.emptyList();
        private String currentSubId = "";

        SubscriptionGridAdapter(
                MainActivity a, boolean tv, int cardGap, SubscriptionCardListener listener) {
            this.a = a;
            this.tv = tv;
            this.cardGap = cardGap;
            this.listener = listener;
            setHasStableIds(true);
        }

        void submit(List<TvMultiSourceStore.SubscriptionRecord> next, String currentSubId) {
            this.items = next == null ? Collections.emptyList() : next;
            this.currentSubId = currentSubId == null ? "" : currentSubId;
            notifyDataSetChanged();
        }

        int indexOfId(String subId) {
            if (subId == null || subId.isEmpty()) return -1;
            for (int i = 0; i < items.size(); i++) {
                if (subId.equals(items.get(i).id)) return i;
            }
            return -1;
        }

        @Override
        public long getItemId(int position) {
            String id = items.get(position).id;
            if (id == null) return position;
            long h = 1125899906842597L;
            for (int i = 0; i < id.length(); i++) h = 31L * h + id.charAt(i);
            return h;
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        @Override
        public SubscriptionViewHolder onCreateViewHolder(ViewGroup parent, int viewType) {
            SubscriptionViewHolder vh = new SubscriptionViewHolder(a, tv, cardGap);
            vh.card.setOnClickListener(
                    v -> {
                        if (vh.boundRec != null) listener.onClick(vh.boundRec);
                    });
            vh.card.setOnFocusChangeListener(
                    (v, focused) -> {
                        vh.applyVisualState(focused);
                        if (focused && vh.boundRec != null) {
                            listener.onFocus(vh.boundRec, vh.getBindingAdapterPosition());
                        }
                    });
            vh.card.setOnKeyListener(
                    (v, keyCode, ev) ->
                            vh.boundRec != null
                                    && listener.onKey(
                                            vh.boundRec,
                                            vh.getBindingAdapterPosition(),
                                            keyCode,
                                            ev));
            return vh;
        }

        @Override
        public void onBindViewHolder(SubscriptionViewHolder vh, int position) {
            TvMultiSourceStore.SubscriptionRecord rec = items.get(position);
            vh.boundRec = rec;
            vh.boundCurrent = rec.enabled && rec.id != null && rec.id.equals(currentSubId);
            vh.card.setTag("sub-card:" + rec.id);
            String cleanSubName = SourceDisplayName.format(rec.name);
            vh.titleView.setText(cleanSubName.isEmpty() ? "未命名订阅" : cleanSubName);

            StringBuilder meta = new StringBuilder();
            String recoveryHint =
                    a.multiSourceStore != null ? a.multiSourceStore.recoveryHintFor(rec.id) : "";
            String warningText =
                    (rec.lastError != null && !rec.lastError.isEmpty())
                            ? rec.lastError
                            : recoveryHint;
            if (warningText != null && !warningText.isEmpty()) {
                meta.append("提示：").append(warningText);
                vh.metaView.setTextColor(0xffd1d5db);
            } else {
                vh.metaView.setTextColor(0xffb9c4cf);
                if (rec.totalSiteCount > 0) {
                    if (rec.loadedSiteCount > 0 && rec.loadedSiteCount < rec.totalSiteCount) {
                        meta.append("已载入 ")
                                .append(rec.loadedSiteCount)
                                .append(" / ")
                                .append(rec.totalSiteCount)
                                .append(" 站");
                    } else {
                        meta.append("共 ").append(rec.totalSiteCount).append(" 站");
                    }
                } else {
                    meta.append("本地已保存订阅");
                }
                if (!rec.disabledSiteKeys.isEmpty()) {
                    meta.append(" · 已单独停用 ").append(rec.disabledSiteKeys.size()).append(" 站");
                }
                String stamp = SourceController.formatShortTimestamp(rec.lastUpdated);
                if (!stamp.isEmpty()) meta.append(" · 更新 ").append(stamp);
            }
            vh.metaView.setText(meta.toString());

            vh.enabledBadge.setText(rec.enabled ? "已启用" : "已停用");
            vh.enabledBadge.setTextColor(rec.enabled ? 0xffe5e7eb : 0xffa1a8b3);
            vh.enabledBadgeBg.setColor(rec.enabled ? 0x26ffffff : 0x18ffffff);
            vh.currentBadge.setVisibility(vh.boundCurrent ? View.VISIBLE : View.GONE);

            StringBuilder desc =
                    new StringBuilder(cleanSubName.isEmpty() ? "未命名订阅" : cleanSubName);
            desc.append(" · ").append(rec.enabled ? "已启用" : "已停用");
            if (vh.boundCurrent) desc.append(" · 当前浏览");
            if (meta.length() > 0) desc.append(" · ").append(meta);
            vh.card.setContentDescription(desc.toString());
            vh.applyVisualState(vh.card.hasFocus());
        }
    }

    /**
     * Locks D-Pad DOWN/UP focus inside the RecyclerView while more rows exist below/above,
     * preventing rapid long-press bursts from outrunning async ViewHolder layout and escaping focus
     * back to the top tab bar.
     */
    static final class TvFocusLockGridLayoutManager extends GridLayoutManager {
        private RecyclerView hostRv;

        TvFocusLockGridLayoutManager(Context ctx, int spanCount) {
            super(ctx, spanCount);
        }

        void attachRecyclerView(RecyclerView rv) {
            this.hostRv = rv;
        }

        private static View resolveFocusableTarget(View itemView) {
            if (itemView == null) return null;
            if (itemView.isFocusable()) return itemView;
            if (itemView instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) itemView;
                for (int i = 0; i < vg.getChildCount(); i++) {
                    View c = vg.getChildAt(i);
                    if (c != null && c.getVisibility() == View.VISIBLE && c.isFocusable()) {
                        return c;
                    }
                }
            }
            return null;
        }

        @Override
        public View onInterceptFocusSearch(View focused, int direction) {
            if (focused != null && (direction == View.FOCUS_DOWN || direction == View.FOCUS_UP)) {
                View itemView = findContainingItemView(focused);
                if (itemView != null) {
                    int pos = getPosition(itemView);
                    int span = Math.max(1, getSpanCount());
                    int count = getItemCount();
                    if (direction == View.FOCUS_DOWN && pos >= 0 && pos + span < count) {
                        int target = Math.min(count - 1, pos + span);
                        View next = resolveFocusableTarget(findViewByPosition(target));
                        if (next != null) return next;
                        scrollToPosition(target);
                        if (hostRv != null) {
                            final int t = target;
                            hostRv.post(
                                    () -> {
                                        View v = resolveFocusableTarget(findViewByPosition(t));
                                        if (v != null) v.requestFocus();
                                    });
                        }
                        return focused;
                    }
                    if (direction == View.FOCUS_UP && pos >= span) {
                        int target = Math.max(0, pos - span);
                        View prev = resolveFocusableTarget(findViewByPosition(target));
                        if (prev != null) return prev;
                        scrollToPosition(target);
                        if (hostRv != null) {
                            final int t = target;
                            hostRv.post(
                                    () -> {
                                        View v = resolveFocusableTarget(findViewByPosition(t));
                                        if (v != null) v.requestFocus();
                                    });
                        }
                        return focused;
                    }
                }
            }
            return super.onInterceptFocusSearch(focused, direction);
        }
    }

    /** O(1) uniform span lookup so scrolling to item #185+ never walks 0..N on the UI thread. */
    static final class UniformSpanSizeLookup extends GridLayoutManager.SpanSizeLookup {
        @Override
        public int getSpanSize(int position) {
            return 1;
        }

        @Override
        public int getSpanIndex(int position, int spanCount) {
            return spanCount > 0 ? (position % spanCount) : 0;
        }

        @Override
        public int getSpanGroupIndex(int adapterPosition, int spanCount) {
            return spanCount > 0 ? (adapterPosition / spanCount) : 0;
        }
    }
}
