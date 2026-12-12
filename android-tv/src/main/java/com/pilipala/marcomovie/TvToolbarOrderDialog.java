package com.pilipala.marcomovie;

import android.graphics.*;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

import com.pilipala.marcomovie.hud.PlayerHudPrefs;

/**
 * TV player toolbar button ordering and visibility customizer dialog extracted from
 * {@link SettingsScreen}.
 */
final class TvToolbarOrderDialog {
    private TvToolbarOrderDialog() {}

    static void showTvToolbarOrderDialog(final MainActivity a) {
        new AppDialog.Builder(a)
                .setTitle("播放工具栏排列")
                .setItems(
                        new String[] {"点播工具栏", "直播工具栏"},
                        (d, which) ->
                                showTvToolbarOrderDialogInternal(a, false, which == 1, null, null))
                .show();
    }

    static void showTvToolbarOrderDialogForPlayer(
            final MainActivity a, Runnable onApplied, Runnable onBackToMore) {
        showTvToolbarOrderDialogInternal(a, true, a.isLive(), onApplied, onBackToMore);
    }

    private static void showTvToolbarOrderDialogInternal(
            final MainActivity a,
            final boolean fromPlayer,
            final boolean live,
            final Runnable onApplied,
            final Runnable onBackToMore) {
        final boolean modernStyle = a.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0;
        final boolean reducedTrans = a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        final String orderKey = live ? Prefs.TV_LIVE_TOOLBAR_ORDER : Prefs.TV_PLAYER_TOOLBAR_ORDER;
        final String initialSaved = TvPlayerToolbarOrder.saved(a.prefs, live);
        final java.util.List<String> order =
                TvPlayerToolbarOrder.resolveOrder(initialSaved, modernStyle, live);
        if (order.isEmpty()) return;

        final View returnFocus = a.getCurrentFocus();
        final String[] grabbedKey = {null};
        final int[] focusedSlot = {0};
        final boolean[] changed = {false};

        final android.app.Dialog dialog = new TvRemoteDialog(a);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);

        LinearLayout panel = a.vertical();
        panel.setTag("tv-toolbar-order-dialog");
        panel.setClipChildren(false);
        panel.setClipToPadding(false);
        panel.setPadding(a.dp(24), a.dp(20), a.dp(24), a.dp(18));
        panel.setBackground(TvGlassTier.createLiquidPanel(a, a.dp(24), TvGlassTier.currentTier(a)));

        LinearLayout titleRow = a.row();
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView titleView = a.text("播放工具条按钮排列", 20, MainActivity.WHITE);
        titleView.setTypeface(null, Typeface.BOLD);
        titleRow.addView(titleView, new LinearLayout.LayoutParams(0, -2, 1f));
        TextView stylePill = a.text(modernStyle ? "极简无框影院" : "专业双层无大框仪表面板", 11.5f, 0xd8d8e6ff);
        stylePill.setTypeface(null, Typeface.BOLD);
        stylePill.setPadding(a.dp(10), a.dp(4), a.dp(10), a.dp(4));
        stylePill.setBackground(TvV17Surface.rounded(0x28ffffff, a.dp(999), 0x38ffffff, a.dp(1)));
        titleRow.addView(stylePill, new LinearLayout.LayoutParams(-2, -2));
        panel.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));

        TextView subtitle = a.text("◀ ▶ 直接左移/右移 · 确认键抓起调序 · 下方可增减按钮或恢复默认", 12.5f, 0xb2ebebf5);
        subtitle.setPadding(0, a.dp(5), 0, a.dp(12));
        panel.addView(subtitle, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout previewBox = a.vertical();
        previewBox.setPadding(a.dp(12), a.dp(9), a.dp(12), a.dp(10));
        previewBox.setBackground(TvV17Surface.rounded(0x7a0d1118, a.dp(14), 0x22ffffff, a.dp(1)));
        TextView previewHeading = a.text("实时预览（从左到右）", 11f, 0x99ebebf5);
        previewHeading.setPadding(a.dp(2), 0, 0, a.dp(7));
        previewBox.addView(previewHeading);

        final HorizontalScrollView previewScroller = new HorizontalScrollView(a);
        previewScroller.setHorizontalScrollBarEnabled(false);
        previewScroller.setFocusable(false);
        previewScroller.setFillViewport(true);
        final LinearLayout previewStrip = a.row();
        previewStrip.setTag("tv-toolbar-order-preview");
        previewStrip.setGravity(Gravity.CENTER_VERTICAL);
        previewScroller.addView(previewStrip, new FrameLayout.LayoutParams(-2, -2));
        previewBox.addView(previewScroller, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams prevBoxLp = new LinearLayout.LayoutParams(-1, -2);
        prevBoxLp.bottomMargin = a.dp(12);
        panel.addView(previewBox, prevBoxLp);

        final LinearLayout listContainer = a.vertical();
        listContainer.setClipChildren(false);
        listContainer.setClipToPadding(false);
        listContainer.setPadding(a.dp(4), a.dp(4), a.dp(4), a.dp(4));

        final java.util.List<LinearLayout> rowViews = new java.util.ArrayList<>();
        final java.util.List<TextView> indexBadges = new java.util.ArrayList<>();
        final java.util.List<TextView> nameViews = new java.util.ArrayList<>();
        final java.util.List<TextView> hintViews = new java.util.ArrayList<>();
        final java.util.List<TextView> previewChips = new java.util.ArrayList<>();

        final Runnable persistOrder =
                () -> {
                    String existing = TvPlayerToolbarOrder.saved(a.prefs, live);
                    String merged =
                            TvPlayerToolbarOrder.mergeEditedOrder(existing, order, modernStyle);
                    android.content.SharedPreferences.Editor edit = a.prefs.edit();
                    if (!live && !a.prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER))
                        edit.putString(Prefs.TV_LIVE_TOOLBAR_ORDER, existing);
                    edit.putString(orderKey, merged).apply();
                    changed[0] = true;
                };

        final Button[] footerBtnRefs = new Button[3];

        final Runnable syncAll =
                () -> {
                    int n = order.size();
                    int focusedRowIdx = -1;
                    for (int i = 0; i < n && i < rowViews.size(); i++) {
                        String key = order.get(i);
                        boolean grabbed = key.equals(grabbedKey[0]);
                        LinearLayout rowView = rowViews.get(i);
                        TextView badgeView = indexBadges.get(i);
                        TextView nameView = nameViews.get(i);
                        TextView hintView = hintViews.get(i);
                        TextView chipView = previewChips.get(i);
                        boolean focused = rowView.hasFocus();
                        if (focused) focusedRowIdx = i;

                        rowView.setTag("toolbar-order-row:" + key);
                        badgeView.setText(String.valueOf(i + 1));
                        nameView.setText(TvPlayerToolbarOrder.settingsLabel(key));

                        String hintText;
                        if (grabbed) {
                            hintText = "● 移动中 · ▲▼◀▶ 调序 · 确认放下";
                        } else if (focused) {
                            if (i == 0) {
                                hintText = "确认抓起 · 右移 ▶";
                            } else if (i == n - 1) {
                                hintText = "◀ 左移 · 确认抓起";
                            } else {
                                hintText = "◀ 左移 · 确认抓起 · 右移 ▶";
                            }
                        } else {
                            hintText =
                                    (i > 0 ? "◀ " : "   ")
                                            + "第 "
                                            + (i + 1)
                                            + " 位"
                                            + (i < n - 1 ? " ▶" : "   ");
                        }
                        hintView.setText(hintText);

                        int nextRowState = grabbed ? 2 : (focused ? 1 : 0);
                        if (nextRowState == 2) {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            0xff0a84ff, a.dp(13), 0x9980c2ff, a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x38ffffff, a.dp(999), 0, 0));
                            badgeView.setTextColor(MainActivity.WHITE);
                            nameView.setTextColor(MainActivity.WHITE);
                            hintView.setTextColor(0xeef5f7fb);
                        } else if (nextRowState == 1) {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            0xfff5f5f7, a.dp(13), 0xffffffff, a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x1f101013, a.dp(999), 0, 0));
                            badgeView.setTextColor(0xff101013);
                            nameView.setTextColor(0xff101013);
                            hintView.setTextColor(0xff48484a);
                        } else {
                            rowView.setBackground(
                                    TvV17Surface.rounded(
                                            reducedTrans ? 0xee202632 : 0x8a202632,
                                            a.dp(13),
                                            0x20ffffff,
                                            a.dp(1)));
                            badgeView.setBackground(
                                    TvV17Surface.rounded(0x24ffffff, a.dp(999), 0, 0));
                            badgeView.setTextColor(0xdcebebf5);
                            nameView.setTextColor(MainActivity.WHITE);
                            hintView.setTextColor(0x99ebebf5);
                        }

                        chipView.setText((i + 1) + " " + TvPlayerToolbarOrder.shortChipLabel(key));
                        if (nextRowState == 2) {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0xff0a84ff, a.dp(999), 0x9980c2ff, a.dp(1)));
                            chipView.setTextColor(MainActivity.WHITE);
                            chipView.setTypeface(null, Typeface.BOLD);
                        } else if (nextRowState == 1) {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0xfff5f5f7, a.dp(999), 0xffffffff, a.dp(1)));
                            chipView.setTextColor(0xff101013);
                            chipView.setTypeface(null, Typeface.BOLD);
                        } else {
                            chipView.setBackground(
                                    TvV17Surface.rounded(
                                            0x26ffffff, a.dp(999), 0x1effffff, a.dp(1)));
                            chipView.setTextColor(0xdcebebf5);
                            chipView.setTypeface(null, Typeface.NORMAL);
                        }
                    }
                    if (!previewChips.isEmpty()) {
                        int activeIdx =
                                focusedRowIdx >= 0
                                        ? focusedRowIdx
                                        : Math.max(
                                                0,
                                                Math.min(previewChips.size() - 1, focusedSlot[0]));
                        final TextView activeChip = previewChips.get(activeIdx);
                        previewScroller.post(
                                () -> {
                                    int chipCenter =
                                            activeChip.getLeft() + activeChip.getWidth() / 2;
                                    int targetScroll =
                                            Math.max(
                                                    0, chipCenter - previewScroller.getWidth() / 2);
                                    previewScroller.smoothScrollTo(targetScroll, 0);
                                });
                    }
                };

        final Runnable rebuildSlots =
                () -> {
                    previewStrip.removeAllViews();
                    listContainer.removeAllViews();
                    rowViews.clear();
                    indexBadges.clear();
                    nameViews.clear();
                    hintViews.clear();
                    previewChips.clear();
                    int n = order.size();
                    for (int i = 0; i < n; i++) {
                        TextView chip = a.text("", 11.5f, 0xdcebebf5);
                        chip.setSingleLine(true);
                        chip.setIncludeFontPadding(false);
                        chip.setGravity(Gravity.CENTER);
                        chip.setPadding(a.dp(9), a.dp(5), a.dp(9), a.dp(5));
                        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
                        if (i > 0) clp.leftMargin = a.dp(6);
                        previewStrip.addView(chip, clp);
                        previewChips.add(chip);
                    }
                    for (int i = 0; i < n; i++) {
                        final int slot = i;
                        LinearLayout row = a.row();
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(a.dp(14), a.dp(9), a.dp(14), a.dp(9));
                        row.setId(UiCompat.generateViewId());
                        row.setFocusable(true);
                        row.setFocusableInTouchMode(true);
                        row.setClickable(true);
                        UiCompat.setDefaultFocusHighlightEnabled(row, false);

                        TextView badge = a.text(String.valueOf(i + 1), 12.5f, 0xdcebebf5);
                        badge.setTypeface(null, Typeface.BOLD);
                        badge.setGravity(Gravity.CENTER);
                        badge.setIncludeFontPadding(false);
                        LinearLayout.LayoutParams bLp =
                                new LinearLayout.LayoutParams(a.dp(26), a.dp(26));
                        bLp.rightMargin = a.dp(12);
                        row.addView(badge, bLp);

                        TextView name = a.text("", 15f, MainActivity.WHITE);
                        name.setTypeface(null, Typeface.BOLD);
                        name.setSingleLine(true);
                        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        row.addView(name, new LinearLayout.LayoutParams(0, -2, 1f));

                        TextView hint = a.text("", 12f, 0x99ebebf5);
                        hint.setSingleLine(true);
                        hint.setPadding(a.dp(10), 0, 0, 0);
                        row.addView(hint, new LinearLayout.LayoutParams(-2, -2));

                        rowViews.add(row);
                        indexBadges.add(badge);
                        nameViews.add(name);
                        hintViews.add(hint);

                        row.setOnFocusChangeListener(
                                (v, focused) -> {
                                    if (focused) focusedSlot[0] = slot;
                                    syncAll.run();
                                });
                        row.setOnClickListener(
                                v -> {
                                    if (slot >= order.size()) return;
                                    String key = order.get(slot);
                                    grabbedKey[0] = key.equals(grabbedKey[0]) ? null : key;
                                    syncAll.run();
                                });
                        row.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (slot >= order.size()) return false;
                                    boolean down =
                                            event.getAction() == android.view.KeyEvent.ACTION_DOWN;
                                    boolean isGrabbed = order.get(slot).equals(grabbedKey[0]);
                                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT
                                            || (isGrabbed
                                                    && keyCode
                                                            == android.view.KeyEvent
                                                                    .KEYCODE_DPAD_UP)) {
                                        if (down
                                                && TvPlayerToolbarOrder.moveItem(order, slot, -1)) {
                                            persistOrder.run();
                                            focusedSlot[0] = slot - 1;
                                            rowViews.get(slot - 1).requestFocus();
                                            syncAll.run();
                                        }
                                        return true;
                                    }
                                    if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT
                                            || (isGrabbed
                                                    && keyCode
                                                            == android.view.KeyEvent
                                                                    .KEYCODE_DPAD_DOWN)) {
                                        if (down && TvPlayerToolbarOrder.moveItem(order, slot, 1)) {
                                            persistOrder.run();
                                            focusedSlot[0] = slot + 1;
                                            rowViews.get(slot + 1).requestFocus();
                                            syncAll.run();
                                        }
                                        return true;
                                    }
                                    return false;
                                });

                        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(-1, a.dp(46));
                        rLp.bottomMargin = a.dp(6);
                        listContainer.addView(row, rLp);
                    }
                    Button doneRef = footerBtnRefs[2];
                    for (int i = 0; i < rowViews.size(); i++) {
                        rowViews.get(i)
                                .setNextFocusUpId(
                                        i == 0
                                                ? rowViews.get(0).getId()
                                                : rowViews.get(i - 1).getId());
                        rowViews.get(i)
                                .setNextFocusDownId(
                                        i == rowViews.size() - 1
                                                ? (doneRef != null
                                                        ? doneRef.getId()
                                                        : rowViews.get(i).getId())
                                                : rowViews.get(i + 1).getId());
                    }
                    if (!rowViews.isEmpty()) {
                        int lastId = rowViews.get(rowViews.size() - 1).getId();
                        for (Button fb : footerBtnRefs) {
                            if (fb != null) fb.setNextFocusUpId(lastId);
                        }
                    }
                    syncAll.run();
                };

        LinearLayout footer = a.row();
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setClipChildren(false);
        footer.setClipToPadding(false);

        final Button toggleActionsBtn =
                a.navButton(
                        "增减按钮",
                        "toolbar-order-toggle-actions",
                        () -> {
                            grabbedKey[0] = null;
                            final java.util.List<String> pool =
                                    TvPlayerToolbarOrder.editableKeys(modernStyle, live);
                            LinearLayout choices = a.vertical();
                            for (String chosen : pool) {
                                final Button choice =
                                        a.navButton("", "toolbar-choice-" + chosen, () -> {});
                                Runnable update =
                                        () ->
                                                choice.setText(
                                                        (order.contains(chosen)
                                                                        ? "已显示 · "
                                                                        : "添加 · ")
                                                                + TvPlayerToolbarOrder
                                                                        .settingsLabel(chosen));
                                update.run();
                                choices.addView(choice);
                                choice.setOnClickListener(
                                        button -> {
                                            if (order.contains(chosen)) {
                                                if (order.size() <= 2) {
                                                    a.toast("主栏至少需保留 2 个按钮");
                                                    return;
                                                }
                                                order.remove(chosen);
                                            } else {
                                                if (order.size()
                                                        >= TvPlayerToolbarOrder
                                                                .MAX_CUSTOM_TOOLBAR_ITEMS) {
                                                    a.toast("主栏最多显示 12 个按钮，请先移除不常用项");
                                                    return;
                                                }
                                                int moreIdx =
                                                        order.indexOf(
                                                                TvPlayerToolbarOrder.KEY_MORE);
                                                if (moreIdx >= 0) order.add(moreIdx, chosen);
                                                else order.add(chosen);
                                            }
                                            persistOrder.run();
                                            focusedSlot[0] =
                                                    Math.min(
                                                            focusedSlot[0],
                                                            Math.max(0, order.size() - 1));
                                            rebuildSlots.run();
                                            update.run();
                                        });
                            }
                            new AppDialog.Builder(a)
                                    .setTitle("添加或移除主栏按钮")
                                    .setView(choices)
                                    .setPositiveButton("完成", null)
                                    .show();
                        });
        final Button resetBtn =
                a.navButton(
                        "恢复默认顺序",
                        "toolbar-order-reset",
                        () -> {
                            grabbedKey[0] = null;
                            order.clear();
                            order.addAll(TvPlayerToolbarOrder.resolveOrder("", modernStyle, live));
                            android.content.SharedPreferences.Editor edit = a.prefs.edit();
                            if (!live && !a.prefs.contains(Prefs.TV_LIVE_TOOLBAR_ORDER)) {
                                edit.putString(
                                        Prefs.TV_LIVE_TOOLBAR_ORDER,
                                        TvPlayerToolbarOrder.saved(a.prefs, false));
                            }
                            edit.putString(orderKey, "").apply();
                            changed[0] = true;
                            focusedSlot[0] = 0;
                            rebuildSlots.run();
                            if (!rowViews.isEmpty()) rowViews.get(0).requestFocus();
                            a.toast("已恢复新版默认按钮顺序");
                        });
        final Button doneBtn = a.navButton("完成", "toolbar-order-done", dialog::dismiss);

        footerBtnRefs[0] = toggleActionsBtn;
        footerBtnRefs[1] = resetBtn;
        footerBtnRefs[2] = doneBtn;

        for (final Button fb : footerBtnRefs) {
            fb.setId(UiCompat.generateViewId());
            UiCompat.setDefaultFocusHighlightEnabled(fb, false);
            fb.setOnFocusChangeListener(
                    (v, f) -> {
                        if (f && grabbedKey[0] != null) {
                            grabbedKey[0] = null;
                            syncAll.run();
                        }
                        FocusMotion.style(
                                a,
                                fb,
                                f,
                                0xff282832,
                                MainActivity.WHITE,
                                19,
                                0xffe6e6ee,
                                MainActivity.DARK,
                                false,
                                1.02f);
                    });
        }
        toggleActionsBtn.setNextFocusDownId(toggleActionsBtn.getId());
        toggleActionsBtn.setNextFocusLeftId(doneBtn.getId());
        toggleActionsBtn.setNextFocusRightId(resetBtn.getId());
        resetBtn.setNextFocusDownId(resetBtn.getId());
        resetBtn.setNextFocusLeftId(toggleActionsBtn.getId());
        resetBtn.setNextFocusRightId(doneBtn.getId());
        doneBtn.setNextFocusDownId(doneBtn.getId());
        doneBtn.setNextFocusLeftId(resetBtn.getId());
        doneBtn.setNextFocusRightId(toggleActionsBtn.getId());

        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        tLp.rightMargin = a.dp(8);
        footer.addView(toggleActionsBtn, tLp);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(0, a.dp(42), 1f);
        resetLp.rightMargin = a.dp(8);
        footer.addView(resetBtn, resetLp);
        footer.addView(doneBtn, new LinearLayout.LayoutParams(0, a.dp(42), 1f));

        TvScrollView scroller = new TvScrollView(a);
        scroller.setFocusFrameEnabled(false);
        scroller.setVerticalScrollBarEnabled(false);
        scroller.addView(listContainer, new ScrollView.LayoutParams(-1, -2));

        FrameLayout viewport =
                new FrameLayout(a) {
                    @Override
                    protected void dispatchDraw(Canvas c) {
                        int save = c.save();
                        c.clipRect(0, 0, getWidth(), getHeight());
                        super.dispatchDraw(c);
                        c.restoreToCount(save);
                    }
                };
        viewport.setTag("scroll-viewport-clip");
        viewport.setClipChildren(true);
        viewport.setClipToPadding(true);
        viewport.addView(scroller, new FrameLayout.LayoutParams(-1, -1));

        int screenW = a.root != null && a.root.getWidth() > 0 ? a.root.getWidth() : a.windowWidth();
        int screenH =
                a.root != null && a.root.getHeight() > 0 ? a.root.getHeight() : a.windowHeight();
        int width = Math.min(a.dp(720), Math.max(a.dp(240), screenW - a.dp(48)));
        int naturalListH = Math.max(order.size(), 6) * a.dp(52) + a.dp(8);
        int defaultViewportH = a.dp(260);
        panel.addView(viewport, new LinearLayout.LayoutParams(-1, defaultViewportH));
        a.gap(panel, 12);
        panel.addView(footer, new LinearLayout.LayoutParams(-1, -2));

        rebuildSlots.run();
        panel.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int chromeH = Math.max(0, panel.getMeasuredHeight() - defaultViewportH);
        int outerMarginY = a.dp(44);
        int maxDialogH = Math.max(a.dp(160), screenH - outerMarginY);
        int maxListH = AppDialog.computeMaxContentHeight(screenH, chromeH, outerMarginY, a.dp(110));
        boolean needOuterScroll = maxListH < a.dp(96);
        int resolvedListH =
                needOuterScroll
                        ? Math.min(naturalListH, a.dp(200))
                        : Math.max(a.dp(72), Math.min(naturalListH, maxListH));
        viewport.setLayoutParams(new LinearLayout.LayoutParams(-1, resolvedListH));

        dialog.setOnKeyListener(
                (d, keyCode, event) -> {
                    if (grabbedKey[0] != null
                            && (keyCode == android.view.KeyEvent.KEYCODE_BACK
                                    || keyCode == android.view.KeyEvent.KEYCODE_ESCAPE)) {
                        if (event.getAction() == android.view.KeyEvent.ACTION_UP) {
                            grabbedKey[0] = null;
                            syncAll.run();
                        }
                        return true;
                    }
                    return false;
                });

        dialog.setOnDismissListener(
                d -> {
                    if (fromPlayer) {
                        if (changed[0] && onApplied != null) {
                            onApplied.run();
                        } else if (onBackToMore != null) {
                            onBackToMore.run();
                        }
                        return;
                    }
                    if (changed[0]) {
                        if (a.current != null) {
                            a.current.focus = "setting-" + Prefs.TV_PLAYER_TOOLBAR_ORDER;
                        }
                        a.refresh();
                    } else if (returnFocus != null && UiCompat.isAttached(returnFocus)) {
                        returnFocus.requestFocus();
                    }
                });

        if (needOuterScroll) {
            TvScrollView outer = new TvScrollView(a);
            outer.setVerticalScrollBarEnabled(false);
            outer.addView(panel, new android.widget.ScrollView.LayoutParams(width, -2));
            dialog.setContentView(
                    outer, new android.view.ViewGroup.LayoutParams(width, maxDialogH));
        } else {
            dialog.setContentView(panel);
        }
        dialog.show();
        android.view.Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawableResource(android.R.color.transparent);
            w.setLayout(width, needOuterScroll ? maxDialogH : -2);
            w.setGravity(Gravity.CENTER);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            android.view.WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.dimAmount = 0.56f;
            w.setAttributes(attrs);
            w.getDecorView().setSystemUiVisibility(5894);
        }
        if (!rowViews.isEmpty()) {
            rowViews.get(0).requestFocus();
            rowViews.get(0)
                    .post(
                            () -> {
                                if (!rowViews.isEmpty()) rowViews.get(0).requestFocus();
                            });
        }
    }
}
