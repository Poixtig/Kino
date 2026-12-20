package com.pilipala.marcomovie;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.ShapeDrawable;
import android.graphics.drawable.StateListDrawable;
import android.graphics.drawable.shapes.OvalShape;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.Checkable;
import android.widget.CheckedTextView;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RelativeLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Runtime iOS Liquid Glass theme and zero-overflow layout normalizer for third-party spider /
 * ConfigCenter dialogs (e.g. Pan.java LoginShow, QR scan dialogs, Cookie prompts, and netdisk
 * priority pickers). Styles Android host views without modifying or unwrapping any plugin binary,
 * and never mutates view tags.
 */
final class PluginDialogStyler {
    private static final class MainHolder {
        static final Handler INSTANCE = new Handler(Looper.getMainLooper());
    }

    private static Handler mainHandler() {
        return MainHolder.INSTANCE;
    }

    private static final Set<View> STYLED_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> STYLED_CARD_ROOTS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    static final Set<View> STYLED_DRIVE_ROWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    static final Set<View> STYLED_BUTTON_ROWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    static final Set<View> STYLED_LIST_VIEWS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    static final Set<View> STYLED_LIST_ITEMS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> AUTO_FORWARDED_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final WeakHashMap<View, Long> AUTO_FORWARDED_AT_MS = new WeakHashMap<>();
    private static final Set<View> CAPTURED_QR_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> COMPACTED_QR_DECORS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final Set<View> SCROLL_WRAPPED_CARDS =
            Collections.newSetFromMap(new WeakHashMap<View, Boolean>());
    private static final int[] WATCH_DELAYS_MS = {
        0, 40, 100, 180, 300, 480, 750, 1100, 1600, 2200, 3000, 4200, 5600, 7500, 10000
    };
    private static final long DIRECT_DRIVE_FORWARD_TTL_MS = 10000L;
    private static final long FORWARD_DISMISS_GRACE_MS = 2800L;
    private static volatile boolean continuousMonitorScheduled;

    private static String pendingForwardDriveKey;
    private static boolean pendingForwardToggleEnable;
    private static long pendingForwardExpiresAtMs;
    private static WeakReference<View> pendingDismissIntermediateDecor;

    private PluginDialogStyler() {}

    static void armDirectDriveForward(
            final MainActivity a, final String driveKey, final boolean toggleEnableOnly) {
        if (driveKey == null || driveKey.trim().isEmpty()) {
            clearDirectDriveForward();
            return;
        }
        pendingForwardDriveKey = driveKey.trim().toLowerCase(Locale.ROOT);
        pendingForwardToggleEnable = toggleEnableOnly;
        pendingForwardExpiresAtMs = SystemClock.uptimeMillis() + DIRECT_DRIVE_FORWARD_TTL_MS;
        watch(a);
    }

    static void clearDirectDriveForward() {
        pendingForwardDriveKey = null;
        pendingForwardToggleEnable = false;
        pendingForwardExpiresAtMs = 0L;
    }

    static boolean shouldExpandToMatchParent(boolean inHScroll, boolean inHorizontalLinearLayout) {
        return KinoSettingsSupport.shouldExpandToMatchParent(inHScroll, inHorizontalLinearLayout);
    }

    static String detectDriveKeyFromLabel(String text) {
        return KinoSettingsSupport.detectDriveKeyFromLabel(text);
    }

    static boolean isPluginToggleClassName(String className) {
        return KinoSettingsSupport.isPluginToggleClassName(className);
    }

    static boolean isGenericToggleLabel(String text) {
        return KinoSettingsSupport.isGenericToggleLabel(text);
    }

    static boolean isPluginToggleWidget(View v) {
        if (v == null) return false;
        return v instanceof CompoundButton
                || v instanceof CheckedTextView
                || v instanceof Checkable
                || isPluginToggleClassName(v.getClass().getName());
    }

    static boolean isDriveStatusToggleLabel(String text) {
        return KinoSettingsSupport.isDriveStatusToggleLabel(text);
    }

    static boolean isDriveLoginBadgeLabel(String text) {
        return KinoSettingsSupport.isDriveLoginBadgeLabel(text);
    }

    static boolean isDirectDriveLoginTarget(String targetDriveKey, String buttonText) {
        return KinoSettingsSupport.isDirectDriveLoginTarget(targetDriveKey, buttonText);
    }

    static void watch(final MainActivity a) {
        if (a == null) return;
        for (int delay : WATCH_DELAYS_MS) {
            mainHandler()
                    .postDelayed(
                            () -> {
                                if (!a.isFinishing() && !a.isDestroyed()) {
                                    scanAndStyleWindows(a);
                                }
                            },
                            delay);
        }
        scheduleContinuousMonitor(a);
    }

    private static void scheduleContinuousMonitor(final MainActivity a) {
        if (a == null || continuousMonitorScheduled) return;
        continuousMonitorScheduled = true;
        final long deadline = SystemClock.uptimeMillis() + 65000L;
        final Runnable ticker =
                new Runnable() {
                    @Override
                    public void run() {
                        if (a.isFinishing()
                                || a.isDestroyed()
                                || SystemClock.uptimeMillis() > deadline) {
                            continuousMonitorScheduled = false;
                            return;
                        }
                        boolean anyPlugin = scanAndStyleWindows(a);
                        boolean activeSearch =
                                a.searchScreen != null
                                        && (a.searchScreen.coordinator != null
                                                || a.searchScreen.retryCoordinator != null);
                        if (NetdiskQrBubble.isArmedOrShowing()) {
                            mainHandler().postDelayed(this, 180);
                        } else if (activeSearch) {
                            mainHandler().postDelayed(this, 300);
                        } else if (anyPlugin) {
                            mainHandler().postDelayed(this, 420);
                        } else {
                            continuousMonitorScheduled = false;
                        }
                    }
                };
        mainHandler().postDelayed(ticker, 500);
    }

    static boolean shouldSuppressUnsolicitedSearchPluginDialog(
            boolean searchScreenOpen,
            boolean accountDialogShowing,
            boolean qrBubbleActive,
            boolean qrInputActive) {
        return KinoSettingsSupport.shouldSuppressUnsolicitedSearchPluginDialog(
                searchScreenOpen, accountDialogShowing, qrBubbleActive, qrInputActive);
    }

    static boolean scanAndStyleWindows(final MainActivity a) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        try {
            if (pendingForwardDriveKey != null
                    && SystemClock.uptimeMillis() > pendingForwardExpiresAtMs) {
                clearDirectDriveForward();
            }
            View activityDecor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            List<View> views = getGlobalWindowViews();
            List<ViewGroup> pluginDecors = new ArrayList<>();
            List<ViewGroup> pluginContents = new ArrayList<>();
            for (View root : views) {
                if (root == null || root == activityDecor || !(root instanceof ViewGroup)) continue;
                if (CAPTURED_QR_DECORS.contains(root)) {
                    NetdiskQrBubble.syncCapturedWindow(a, (ViewGroup) root);
                    continue;
                }
                if (isAppOwnedWindow(root)) continue;
                Context ctx = root.getContext();
                if (!belongsToApp(ctx, a)) continue;
                ViewGroup.LayoutParams rawLp = root.getLayoutParams();
                if (rawLp instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) rawLp;
                    if (wlp.type == WindowManager.LayoutParams.TYPE_TOAST) continue;
                    if ((wlp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                }
                View content = root.findViewById(android.R.id.content);
                if (!(content instanceof ViewGroup) || ((ViewGroup) content).getChildCount() == 0) {
                    if (rawLp instanceof WindowManager.LayoutParams) {
                        int type = ((WindowManager.LayoutParams) rawLp).type;
                        boolean isSubPanel =
                                type == WindowManager.LayoutParams.TYPE_APPLICATION_PANEL
                                        || type
                                                == WindowManager.LayoutParams
                                                        .TYPE_APPLICATION_SUB_PANEL
                                        || type
                                                == WindowManager.LayoutParams
                                                        .TYPE_APPLICATION_ATTACHED_DIALOG
                                        || type == WindowManager.LayoutParams.TYPE_APPLICATION;
                        if (isSubPanel
                                && (containsQrImageView(a, root)
                                        || looksLikeQrDialog(root)
                                        || hasInteractiveOrTextPluginContent(root))) {
                            content = unwrapPopupContentRoot((ViewGroup) root);
                        } else {
                            continue;
                        }
                    } else {
                        continue;
                    }
                }
                pluginDecors.add((ViewGroup) root);
                pluginContents.add((ViewGroup) content);
            }

            boolean hasNonForwardedPluginDialog = NetdiskQrBubble.hasActiveCapturedWindow();
            for (ViewGroup decor : pluginDecors) {
                if (!AUTO_FORWARDED_DECORS.contains(decor)) {
                    hasNonForwardedPluginDialog = true;
                    break;
                }
            }

            boolean suppressForSearch =
                    shouldSuppressUnsolicitedSearchPluginDialog(
                            a.searchScreen != null,
                            a.accountDialog != null && a.accountDialog.isShowing(),
                            NetdiskQrBubble.isArmedOrShowing(),
                            TvQrInputHelper.isActive());

            long now = SystemClock.uptimeMillis();
            for (int i = 0; i < pluginDecors.size(); i++) {
                ViewGroup decor = pluginDecors.get(i);
                ViewGroup content = pluginContents.get(i);
                if (suppressForSearch) {
                    clearDirectDriveForward();
                    decor.setAlpha(0f);
                    if (decor.isAttachedToWindow()) {
                        dismissPluginDecor(decor, content);
                    }
                    continue;
                }
                if (AUTO_FORWARDED_DECORS.contains(decor)) {
                    decor.setAlpha(0f);
                    Long forwardedAt = AUTO_FORWARDED_AT_MS.get(decor);
                    boolean graceExpired =
                            forwardedAt == null || (now - forwardedAt) >= FORWARD_DISMISS_GRACE_MS;
                    if (!hasNonForwardedPluginDialog
                            && graceExpired
                            && decor.isAttachedToWindow()) {
                        dismissPluginDecor(decor, content);
                    }
                    continue;
                }
                if (containsQrImageView(a, content) || looksLikeQrDialog(content)) {
                    clearDirectDriveForward();
                    if (NetdiskQrBubble.tryCapturePluginQrWindow(a, decor, content)) {
                        CAPTURED_QR_DECORS.add(decor);
                        AccountPanel.setTvOverlaySuspended(a, false, decor);
                        continue;
                    }
                    decor.setAlpha(1f);
                    stylePluginDecor(a, decor, content);
                    continue;
                }
                if (tryAutoForwardDriveDialog(a, decor, content)) {
                    continue;
                }
                NetdiskQrBubble.hideLoadingPlaceholderIfNotCaptured();
                decor.setAlpha(1f);
                stylePluginDecor(a, decor, content);
            }
            return !pluginDecors.isEmpty() || NetdiskQrBubble.hasActiveCapturedWindow();
        } catch (Throwable t) {
            AppLog.w("PluginDialogStyler", "scanAndStyleWindows skipped", t);
            return false;
        }
    }

    static void releaseCapturedDecor(ViewGroup decor, ViewGroup content, boolean dismiss) {
        if (decor == null) return;
        CAPTURED_QR_DECORS.remove(decor);
        if (dismiss) {
            dismissPluginDecor(decor, content);
        }
    }

    static boolean hasVisibleNonQrPluginDialog(MainActivity a) {
        return hasVisibleNonQrPluginDialog(a, null);
    }

    static boolean hasVisibleNonQrPluginDialog(MainActivity a, View excludingDecor) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return false;
        try {
            View activityDecor = a.getWindow() != null ? a.getWindow().getDecorView() : null;
            for (View root : getGlobalWindowViews()) {
                if (root == null
                        || root == activityDecor
                        || root == excludingDecor
                        || !(root instanceof ViewGroup)) {
                    continue;
                }
                if (!root.isAttachedToWindow()) continue;
                if (root.getVisibility() != View.VISIBLE || root.getAlpha() <= 0.05f) continue;
                if (CAPTURED_QR_DECORS.contains(root) || AUTO_FORWARDED_DECORS.contains(root)) {
                    continue;
                }
                if (isAppOwnedWindow(root)) continue;
                if (!belongsToApp(root.getContext(), a)) continue;
                ViewGroup.LayoutParams rawLp = root.getLayoutParams();
                if (rawLp instanceof WindowManager.LayoutParams) {
                    WindowManager.LayoutParams wlp = (WindowManager.LayoutParams) rawLp;
                    if (wlp.type == WindowManager.LayoutParams.TYPE_TOAST) continue;
                    if ((wlp.flags & WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE) != 0) continue;
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    static boolean isLikelyQrDimensions(
            int viewW, int viewH, int intrinsicW, int intrinsicH, int minViewPx) {
        return KinoSettingsSupport.isLikelyQrDimensions(
                viewW, viewH, intrinsicW, intrinsicH, minViewPx);
    }

    private static boolean containsListOrInput(View v, int depth) {
        if (v == null || depth > 10) return false;
        if (v instanceof ListView || v instanceof EditText) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsListOrInput(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static boolean looksLikeQrDialog(View v) {
        if (v == null) return false;
        ImageView firstImg = findFirstContentImageView(v, 0);
        if (firstImg == null) return false;
        StringBuilder sb = new StringBuilder();
        collectTexts(v, sb, 0);
        String text = sb.toString();
        boolean hasQrHint =
                text.contains("扫码")
                        || text.contains("二维码")
                        || text.contains("扫一扫")
                        || text.contains("微信扫")
                        || text.contains("APP扫")
                        || text.contains("App扫")
                        || text.contains("手机扫");
        if (hasQrHint) return true;
        Drawable d = firstImg.getDrawable();
        return d != null
                && d.getIntrinsicWidth() >= 100
                && d.getIntrinsicHeight() >= 100
                && !containsListOrInput(v, 0);
    }

    private static void collectTexts(View v, StringBuilder sb, int depth) {
        if (v == null || depth > 12 || sb.length() > 600) return;
        if (v instanceof TextView) {
            String t = textOf((TextView) v);
            if (!t.isEmpty()) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(t);
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectTexts(vg.getChildAt(i), sb, depth + 1);
            }
        }
    }

    static ImageView findFirstContentImageView(View v, int depth) {
        if (v == null || depth > 14) return null;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            String resName = resourceEntryName(iv);
            if (!"icon".equals(resName) && iv.getId() != android.R.id.icon) {
                return iv;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ImageView found = findFirstContentImageView(vg.getChildAt(i), depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean containsQrImageView(MainActivity a, View v) {
        if (v == null) return false;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            String resName = resourceEntryName(iv);
            if (!"icon".equals(resName) && iv.getId() != android.R.id.icon) {
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                int w = lp != null && lp.width > 0 ? lp.width : iv.getMeasuredWidth();
                int h = lp != null && lp.height > 0 ? lp.height : iv.getMeasuredHeight();
                Drawable d = iv.getDrawable();
                int iw = d != null ? d.getIntrinsicWidth() : 0;
                int ih = d != null ? d.getIntrinsicHeight() : 0;
                if (isLikelyQrDimensions(w, h, iw, ih, a.dp(100))) return true;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsQrImageView(a, vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static boolean tryAutoForwardDriveDialog(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        List<LinearLayout> driveRows = new ArrayList<>();
        collectSpiderDriveRows(content, driveRows, 0);
        if (driveRows.size() < 2) {
            return false;
        }
        // Always harvest live login & enabled statuses for Level-1 AccountPanel.
        for (LinearLayout row : driveRows) {
            harvestDriveRowStatus(a, row);
        }
        final String targetKey = pendingForwardDriveKey;
        if (targetKey == null) {
            // Retire raw spider multi-drive LoginShow panel everywhere in favor of unified cards.
            decor.setAlpha(0f);
            if (decor.isAttachedToWindow()) {
                dismissPluginDecor(decor, content);
            }
            if (a.accountDialog == null || !a.accountDialog.isShowing()) {
                mainHandler().post(() -> AccountPanel.show(a, null));
            }
            return true;
        }
        final boolean toggleOnly = pendingForwardToggleEnable;
        final View targetBtn = findDriveActionView(driveRows, targetKey, toggleOnly);
        clearDirectDriveForward();
        if (targetBtn == null) {
            decor.setAlpha(0f);
            if (decor.isAttachedToWindow()) {
                dismissPluginDecor(decor, content);
            }
            if (!toggleOnly) {
                mainHandler().post(() -> NetdiskQrBubble.fallbackActiveToLanCookieBubble(a));
            } else {
                a.toast("当前配置源暂无需单独切换该网盘开关，登录即自动全局生效");
            }
            return true;
        }
        AUTO_FORWARDED_DECORS.add(decor);
        AUTO_FORWARDED_AT_MS.put(decor, SystemClock.uptimeMillis());
        pendingDismissIntermediateDecor = new WeakReference<>(decor);
        decor.setAlpha(0f);
        if (Build.VERSION.SDK_INT >= 18) {
            decor.getViewTreeObserver()
                    .addOnWindowFocusChangeListener(
                            hasFocus -> {
                                if (hasFocus && AUTO_FORWARDED_DECORS.contains(decor)) {
                                    decor.setAlpha(0f);
                                    mainHandler().post(() -> dismissPluginDecor(decor, content));
                                }
                            });
        }
        mainHandler()
                .post(
                        () -> {
                            try {
                                if (!decor.isAttachedToWindow()) return;
                                targetBtn.performClick();
                                if (toggleOnly) {
                                    mainHandler()
                                            .postDelayed(
                                                    () -> {
                                                        try {
                                                            List<LinearLayout> refreshed =
                                                                    new ArrayList<>();
                                                            collectSpiderDriveRows(
                                                                    content, refreshed, 0);
                                                            for (LinearLayout row : refreshed) {
                                                                harvestDriveRowStatus(a, row);
                                                            }
                                                            a.toast("已切换网盘启用状态");
                                                            dismissPluginDecor(decor, content);
                                                        } catch (Throwable ignored) {
                                                        }
                                                    },
                                                    260);
                                } else {
                                    watch(a);
                                }
                            } catch (Throwable t) {
                                AUTO_FORWARDED_DECORS.remove(decor);
                                AUTO_FORWARDED_AT_MS.remove(decor);
                                decor.setAlpha(1f);
                                stylePluginDecor(a, decor, content);
                            }
                        });
        return true;
    }

    private static void collectSpiderDriveRows(View v, List<LinearLayout> out, int depth) {
        if (v == null || depth > 14) return;
        if (v instanceof LinearLayout && isSpiderDriveRow((LinearLayout) v)) {
            out.add((LinearLayout) v);
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                collectSpiderDriveRows(vg.getChildAt(i), out, depth + 1);
            }
        }
    }

    private static void harvestDriveRowStatus(MainActivity a, LinearLayout row) {
        TextView accountView = null;
        TextView statusView = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            String label = textOf((TextView) child);
            if (isDriveStatusToggleLabel(label)) {
                if (statusView == null) statusView = (TextView) child;
            } else if (detectDriveKeyFromLabel(label) != null || accountView == null) {
                accountView = (TextView) child;
            }
        }
        if (accountView != null) {
            AccountPanel.recordObservedSpiderRow(
                    a, textOf(accountView), statusView == null ? "" : textOf(statusView));
        }
    }

    private static View findDriveActionView(
            List<LinearLayout> driveRows, String targetDriveKey, boolean toggleOnly) {
        for (LinearLayout row : driveRows) {
            View accountBtn = null;
            View statusBtn = null;
            boolean rowMatchesDrive = false;
            for (int i = 0; i < row.getChildCount(); i++) {
                View child = row.getChildAt(i);
                if (!(child instanceof TextView)) continue;
                String label = textOf((TextView) child);
                if (isDirectDriveLoginTarget(targetDriveKey, label)) {
                    rowMatchesDrive = true;
                    accountBtn = child;
                } else if (isDriveStatusToggleLabel(label)) {
                    statusBtn = child;
                }
            }
            if (rowMatchesDrive) {
                if (toggleOnly) {
                    return statusBtn != null ? statusBtn : accountBtn;
                }
                return accountBtn;
            }
        }
        return null;
    }

    private static boolean hasInteractiveOrTextPluginContent(View v) {
        if (v == null) return false;
        StringBuilder sb = new StringBuilder();
        collectTexts(v, sb, 0);
        if (sb.length() > 0) return true;
        return containsClickableOrList(v, 0);
    }

    private static boolean containsClickableOrList(View v, int depth) {
        if (v == null || depth > 10) return false;
        if (v instanceof Button || v instanceof ListView || v instanceof EditText) return true;
        if (v.hasOnClickListeners()) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsClickableOrList(vg.getChildAt(i), depth + 1)) return true;
            }
        }
        return false;
    }

    private static ViewGroup unwrapPopupContentRoot(ViewGroup root) {
        ViewGroup cur = root;
        for (int i = 0; i < 4 && cur != null && cur.getChildCount() == 1; i++) {
            View only = cur.getChildAt(0);
            if (!(only instanceof ViewGroup)) break;
            if (only.getClass().getName().contains("PopupWindow$")) {
                cur = (ViewGroup) only;
            } else {
                break;
            }
        }
        return cur;
    }

    private static boolean dispatchingDismissBack;

    private static void dismissPluginDecor(ViewGroup decor, ViewGroup content) {
        if (decor == null || !decor.isAttachedToWindow()) return;
        try {
            View cancel = findDismissButton(content, 0);
            if (cancel != null && cancel.isClickable()) {
                cancel.performClick();
                return;
            }
            if (tryDismissEnclosingPopupWindow(decor)) {
                return;
            }
            KeyEvent down = new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK);
            KeyEvent up = new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK);
            if (dispatchingDismissBack) return;
            dispatchingDismissBack = true;
            try {
                decor.dispatchKeyEvent(down);
                decor.dispatchKeyEvent(up);
            } finally {
                dispatchingDismissBack = false;
            }
        } catch (Throwable ignored) {
        }
    }

    private static boolean tryDismissEnclosingPopupWindow(ViewGroup decor) {
        if (decor == null || !decor.getClass().getName().contains("PopupWindow$")) {
            return false;
        }
        try {
            Field outerField = decor.getClass().getDeclaredField("this$0");
            outerField.setAccessible(true);
            Object popup = outerField.get(decor);
            if (popup instanceof android.widget.PopupWindow) {
                ((android.widget.PopupWindow) popup).dismiss();
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static View findDismissButton(View v, int depth) {
        if (v == null || depth > 12) return null;
        if (v instanceof Button && v.isEnabled()) {
            int id = v.getId();
            String label = textOf((TextView) v);
            if (id == android.R.id.button2 || isCancelLabel(label)) {
                return v;
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findDismissButton(vg.getChildAt(i), depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean belongsToApp(Context ctx, MainActivity a) {
        if (ctx == null || a == null) return false;
        try {
            return a.getPackageName().equals(ctx.getPackageName());
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean isAppOwnedWindow(View decor) {
        Object tag = decor.getTag();
        if (isAppOwnedTagValue(tag)) {
            return true;
        }
        return containsAppOwnedMarker(decor, 0);
    }

    private static boolean isAppOwnedTagValue(Object tag) {
        return KinoPluginDialogWindowHelpers.isAppOwnedTagValue(tag);
    }

    static boolean isInjectedHelperClass(String className, Object tag) {
        return KinoPluginDialogWindowHelpers.isInjectedHelperClass(className, tag);
    }

    private static boolean containsAppOwnedMarker(View v, int depth) {
        return KinoPluginDialogWindowHelpers.containsAppOwnedMarker(v, depth);
    }

    private static List<View> getGlobalWindowViews() {
        return KinoPluginDialogWindowHelpers.getGlobalWindowViews();
    }

    static int resolveDialogWidthPx(int winW, int marginH, int maxCap) {
        return KinoPluginDialogWindowHelpers.resolveDialogWidthPx(winW, marginH, maxCap);
    }

    static int resolveMaxDialogHeightPx(int winH, boolean tv) {
        return KinoPluginDialogWindowHelpers.resolveMaxDialogHeightPx(winH, tv);
    }

    static int resolveMaxQrSizePx(int winH, int dpMin, int dpMax, boolean tv) {
        return KinoPluginDialogWindowHelpers.resolveMaxQrSizePx(winH, dpMin, dpMax, tv);
    }

    static void applyHorizontalMargins(
            ViewGroup.MarginLayoutParams mlp, int left, int top, int right, int bottom) {
        KinoPluginDialogWindowHelpers.applyHorizontalMargins(mlp, left, top, right, bottom);
    }

    private static void stylePluginDecor(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        try {
            final boolean firstPass = STYLED_DECORS.add(decor);
            DisplayMetrics dm = a.getResources().getDisplayMetrics();
            int winW = a.windowWidth() > 0 ? a.windowWidth() : dm.widthPixels;
            int winH = a.windowHeight() > 0 ? a.windowHeight() : dm.heightPixels;
            final boolean tv = a.isTvDevice();
            final boolean isQrDialog =
                    containsQrImageView(a, content) || looksLikeQrDialog(content);
            final int maxDialogWidth =
                    isQrDialog
                            ? (tv
                                    ? resolveDialogWidthPx(winW, a.dp(120), a.dp(380))
                                    : resolveDialogWidthPx(winW, a.dp(36), a.dp(340)))
                            : (tv
                                    ? resolveDialogWidthPx(winW, a.dp(88), a.dp(660))
                                    : resolveDialogWidthPx(winW, a.dp(24), a.dp(408)));
            final int maxDialogHeight = resolveMaxDialogHeightPx(winH, tv);

            decor.setBackground(new ColorDrawable(Color.TRANSPARENT));
            decor.setPadding(0, 0, 0, 0);
            decor.setMinimumWidth(0);
            decor.setMinimumHeight(0);
            adjustWindowLayoutParams(a, decor, maxDialogWidth, maxDialogHeight, false);

            if (firstPass) {
                decor.addOnAttachStateChangeListener(
                        new View.OnAttachStateChangeListener() {
                            @Override
                            public void onViewAttachedToWindow(View v) {}

                            @Override
                            public void onViewDetachedFromWindow(View v) {
                                AccountPanel.setTvOverlaySuspended(a, false, v);
                                mainHandler()
                                        .post(() -> AccountPanel.setTvOverlaySuspended(a, false));
                            }
                        });
                if (Build.VERSION.SDK_INT >= 18) {
                    decor.getViewTreeObserver()
                            .addOnWindowFocusChangeListener(
                                    hasFocus -> {
                                        try {
                                            if (!hasFocus) watch(a);
                                            else if (COMPACTED_QR_DECORS.contains(decor))
                                                compactStandaloneQrDialogToSquare(
                                                        a, decor, content);
                                            else
                                                styleHierarchyPass(
                                                        a, decor, content, maxDialogWidth, winH);
                                        } catch (Throwable ignored) {
                                        }
                                    });
                }
                decor.getViewTreeObserver()
                        .addOnPreDrawListener(
                                new ViewTreeObserver.OnPreDrawListener() {
                                    private int lastMeasuredH = -1;
                                    private long lastPassUptimeMs = 0L;

                                    @Override
                                    public boolean onPreDraw() {
                                        try {
                                            if (!decor.isAttachedToWindow()) {
                                                decor.getViewTreeObserver()
                                                        .removeOnPreDrawListener(this);
                                                return true;
                                            }
                                            if (decor.getPaddingLeft() != 0
                                                    || decor.getPaddingRight() != 0) {
                                                decor.setPadding(0, 0, 0, 0);
                                            }
                                            long now = android.os.SystemClock.uptimeMillis();
                                            if (lastPassUptimeMs == 0L
                                                    || now - lastPassUptimeMs >= 240L) {
                                                lastPassUptimeMs = now;
                                                if (!COMPACTED_QR_DECORS.contains(decor)) {
                                                    refreshSpiderButtonStates(a, content);
                                                    recheckAsyncQrImages(a, content, winH);
                                                    if (containsQrImageView(a, content)
                                                            || looksLikeQrDialog(content)) {
                                                        if (NetdiskQrBubble
                                                                .tryCapturePluginQrWindow(
                                                                        a, decor, content)) {
                                                            CAPTURED_QR_DECORS.add(decor);
                                                            AccountPanel.setTvOverlaySuspended(
                                                                    a, false, decor);
                                                            return true;
                                                        }
                                                        if (tv) {
                                                            compactStandaloneQrDialogToSquare(
                                                                    a, decor, content);
                                                            return true;
                                                        }
                                                    }
                                                }
                                            }
                                            if (COMPACTED_QR_DECORS.contains(decor)) {
                                                return true;
                                            }
                                            View first = content.getChildAt(0);
                                            int curH = first != null ? first.getHeight() : 0;
                                            if (curH > maxDialogHeight
                                                    || (curH > 0
                                                            && curH != lastMeasuredH
                                                            && curH > maxDialogHeight - a.dp(12))) {
                                                lastMeasuredH = curH;
                                                enforceVerticalBounds(
                                                        a,
                                                        decor,
                                                        content,
                                                        maxDialogWidth,
                                                        maxDialogHeight);
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        return true;
                                    }
                                });
            }

            if (tv && isQrDialog) {
                compactStandaloneQrDialogToSquare(a, decor, content);
            } else {
                styleHierarchyPass(a, decor, content, maxDialogWidth, winH);
                enforceVerticalBounds(a, decor, content, maxDialogWidth, maxDialogHeight);
            }
            if (tv
                    && !CAPTURED_QR_DECORS.contains(decor)
                    && !AUTO_FORWARDED_DECORS.contains(decor)
                    && !NetdiskQrBubble.isBubblePopupShowing()) {
                AccountPanel.setTvOverlaySuspended(a, true);
            }
            if (tv) {
                if (firstPass) {
                    boolean isPopupDecor =
                            decor.findViewById(android.R.id.content) == null
                                    || decor.getClass().getName().contains("PopupWindow$");
                    if (isPopupDecor) {
                        decor.setFocusableInTouchMode(true);
                        decor.setOnKeyListener(
                                (v, keyCode, event) -> {
                                    if (!dispatchingDismissBack
                                            && keyCode == KeyEvent.KEYCODE_BACK
                                            && event.getAction() == KeyEvent.ACTION_UP) {
                                        dismissPluginDecor(decor, content);
                                        return true;
                                    }
                                    return false;
                                });
                    }
                }
                decor.post(
                        () -> {
                            try {
                                if (decor.isAttachedToWindow() && decor.findFocus() == null) {
                                    ensureInitialTvFocus(content);
                                }
                            } catch (Throwable ignored) {
                            }
                        });
            }
        } catch (Throwable t) {
            AppLog.w("PluginDialogStyler", "stylePluginDecor skipped", t);
        }
    }

    private static boolean ensureInitialTvFocus(View v) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        if (v.isFocusable()
                && v.isEnabled()
                && !(v instanceof ScrollView)
                && !(v instanceof ListView)) {
            if (v.requestFocus()) return true;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (ensureInitialTvFocus(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    // Clears FLAG_NOT_FOCUSABLE on TV windows and clamps dialog bounds via Kotlin helper.
    private static void adjustWindowLayoutParams(
            MainActivity a,
            ViewGroup decor,
            int targetWidth,
            int maxHeight,
            boolean forceClampHeight) {
        KinoPluginWindowAndCapsuleStyler.adjustWindowLayoutParams(
                a, decor, targetWidth, maxHeight, forceClampHeight);
    }

    private static boolean isAncestorOrSelf(View ancestor, View target) {
        if (ancestor == null || target == null) return false;
        View cur = target;
        while (cur != null) {
            if (cur == ancestor) return true;
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return false;
    }

    private static void pruneNonQrSiblingsAndCenter(ViewGroup node, ImageView qrIv, int depth) {
        if (node == null || qrIv == null || depth > 14) return;
        node.setBackground(new ColorDrawable(Color.TRANSPARENT));
        node.setPadding(0, 0, 0, 0);
        node.setMinimumWidth(0);
        node.setMinimumHeight(0);
        if (node instanceof LinearLayout) {
            ((LinearLayout) node).setGravity(Gravity.CENTER);
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            View child = node.getChildAt(i);
            if (!isAncestorOrSelf(child, qrIv)) {
                child.setVisibility(View.GONE);
                continue;
            }
            if (child == qrIv) continue;
            ViewGroup.LayoutParams clp = child.getLayoutParams();
            if (clp != null) {
                clp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                clp.height = ViewGroup.LayoutParams.MATCH_PARENT;
                if (clp instanceof ViewGroup.MarginLayoutParams) {
                    applyHorizontalMargins((ViewGroup.MarginLayoutParams) clp, 0, 0, 0, 0);
                }
                if (clp instanceof LinearLayout.LayoutParams) {
                    ((LinearLayout.LayoutParams) clp).weight = 0f;
                    ((LinearLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                } else if (clp instanceof FrameLayout.LayoutParams) {
                    ((FrameLayout.LayoutParams) clp).gravity = Gravity.CENTER;
                }
                child.setLayoutParams(clp);
            }
            if (child instanceof ViewGroup) {
                pruneNonQrSiblingsAndCenter((ViewGroup) child, qrIv, depth + 1);
            }
        }
    }

    private static void compactStandaloneQrDialogToSquare(
            final MainActivity a, final ViewGroup decor, final ViewGroup content) {
        if (a == null || decor == null || content == null) return;
        ImageView qrIv = findFirstContentImageView(content, 0);
        if (qrIv == null) return;
        COMPACTED_QR_DECORS.add(decor);

        final int squareSide = a.dp(212);
        final int pad = a.dp(8);
        final int qrBox = squareSide - pad * 2;

        clearAncestorsUpToDecor(content, decor);
        adjustWindowLayoutParams(a, decor, squareSide, squareSide, true);

        View firstChild = content.getChildAt(0);
        ViewGroup cardRoot = firstChild instanceof ViewGroup ? (ViewGroup) firstChild : content;
        pruneNonQrSiblingsAndCenter(cardRoot, qrIv, 0);

        ViewGroup.LayoutParams cardLp = cardRoot.getLayoutParams();
        if (cardLp != null) {
            cardLp.width = squareSide;
            cardLp.height = squareSide;
            if (cardLp instanceof ViewGroup.MarginLayoutParams) {
                applyHorizontalMargins((ViewGroup.MarginLayoutParams) cardLp, 0, 0, 0, 0);
            }
            if (cardLp instanceof FrameLayout.LayoutParams) {
                ((FrameLayout.LayoutParams) cardLp).gravity = Gravity.CENTER;
            }
            cardRoot.setLayoutParams(cardLp);
        }

        GradientDrawable squareBg = new GradientDrawable();
        squareBg.setColor(0xf5191d28);
        squareBg.setCornerRadius(a.dp(16));
        squareBg.setStroke(Math.max(1, a.dp(1)), 0x46ffffff);
        cardRoot.setBackground(
                TvGlassTier.createLiquidPanel(a, a.dp(16), TvGlassTier.currentTier(a)));
        cardRoot.setPadding(pad, pad, pad, pad);
        cardRoot.setMinimumWidth(0);
        cardRoot.setMinimumHeight(0);
        cardRoot.setClipToPadding(true);
        cardRoot.setClipChildren(true);
        cardRoot.setClipToOutline(true);
        cardRoot.setTag("plugin-dialog-card");

        qrIv.setTranslationX(0f);
        qrIv.setTranslationY(0f);
        ViewGroup.LayoutParams qlp = qrIv.getLayoutParams();
        if (qlp == null) {
            qlp = new FrameLayout.LayoutParams(qrBox, qrBox);
        }
        qlp.width = qrBox;
        qlp.height = qrBox;
        if (qlp instanceof ViewGroup.MarginLayoutParams) {
            applyHorizontalMargins((ViewGroup.MarginLayoutParams) qlp, 0, 0, 0, 0);
        }
        if (qlp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) qlp).weight = 0f;
            ((LinearLayout.LayoutParams) qlp).gravity = Gravity.CENTER;
        } else if (qlp instanceof FrameLayout.LayoutParams) {
            ((FrameLayout.LayoutParams) qlp).gravity = Gravity.CENTER;
        }
        qrIv.setLayoutParams(qlp);

        GradientDrawable qrPad = new GradientDrawable();
        qrPad.setShape(GradientDrawable.RECTANGLE);
        qrPad.setCornerRadius(a.dp(11));
        qrPad.setColor(Color.WHITE);
        qrIv.setBackground(qrPad);
        int innerPad = a.dp(5);
        qrIv.setPadding(innerPad, innerPad, innerPad, innerPad);
        qrIv.setScaleType(ImageView.ScaleType.FIT_CENTER);

        cardRoot.setFocusable(true);
        cardRoot.setFocusableInTouchMode(true);
        cardRoot.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (!dispatchingDismissBack
                            && (keyCode == KeyEvent.KEYCODE_BACK
                                    || keyCode == KeyEvent.KEYCODE_ESCAPE)
                            && event.getAction() == KeyEvent.ACTION_UP) {
                        dismissPluginDecor(decor, content);
                        return true;
                    }
                    return false;
                });
        cardRoot.post(cardRoot::requestFocus);
        cardRoot.requestLayout();
    }

    private static void enforceVerticalBounds(
            MainActivity a, ViewGroup decor, ViewGroup content, int maxWidth, int maxHeight) {
        View firstChild = content.getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return;
        ViewGroup cardRoot = (ViewGroup) firstChild;
        cardRoot.measure(
                View.MeasureSpec.makeMeasureSpec(maxWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int desiredH = Math.max(cardRoot.getMeasuredHeight(), cardRoot.getHeight());
        if (desiredH <= maxHeight) return;

        // Clamp window height and ensure the body region scrolls cleanly inside cardRoot!
        adjustWindowLayoutParams(a, decor, maxWidth, maxHeight, true);
        if (!SCROLL_WRAPPED_CARDS.add(cardRoot)) return;

        View customPanel = findChildByResName(cardRoot, "customPanel", 0);
        if (customPanel instanceof ViewGroup && !containsScrollable((ViewGroup) customPanel)) {
            wrapChildrenInScrollView(a, (ViewGroup) customPanel);
            if (customPanel.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp =
                        (LinearLayout.LayoutParams) customPanel.getLayoutParams();
                clp.height = 0;
                clp.weight = 1f;
                customPanel.setLayoutParams(clp);
            }
            return;
        }
        if (!containsScrollable(cardRoot)) {
            wrapChildrenInScrollView(a, cardRoot);
        }
    }

    private static boolean containsScrollable(View v) {
        if (v == null) return false;
        if (v instanceof ScrollView || v instanceof ListView) return true;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsScrollable(vg.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private static View findChildByResName(View v, String name, int depth) {
        if (v == null || depth > 8) return null;
        if (name.equals(resourceEntryName(v))) return v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View found = findChildByResName(vg.getChildAt(i), name, depth + 1);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void wrapChildrenInScrollView(MainActivity a, ViewGroup container) {
        if (container == null || container.getChildCount() == 0) return;
        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setFillViewport(false);
        LinearLayout inner = new LinearLayout(a);
        inner.setOrientation(LinearLayout.VERTICAL);
        List<View> moved = new ArrayList<>();
        for (int i = 0; i < container.getChildCount(); i++) {
            moved.add(container.getChildAt(i));
        }
        container.removeAllViews();
        for (View child : moved) {
            ViewGroup.LayoutParams oldLp = child.getLayoutParams();
            LinearLayout.LayoutParams newLp =
                    oldLp instanceof LinearLayout.LayoutParams
                            ? (LinearLayout.LayoutParams) oldLp
                            : new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
            inner.addView(child, newLp);
        }
        sv.addView(
                inner,
                new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        container.addView(
                sv,
                new ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private static void recheckAsyncQrImages(MainActivity a, View v, int winH) {
        if (v == null) return;
        if (v instanceof ImageView) {
            ImageView iv = (ImageView) v;
            Drawable d = iv.getDrawable();
            if (d != null && d.getIntrinsicWidth() >= 120) {
                ViewGroup.LayoutParams lp = iv.getLayoutParams();
                int maxQr =
                        resolveMaxQrSizePx(
                                winH,
                                a.dp(a.isTvDevice() ? 132 : 148),
                                a.dp(a.isTvDevice() ? 168 : 196),
                                a.isTvDevice());
                if (lp != null && (lp.width <= 0 || lp.width > maxQr || lp.height > maxQr)) {
                    styleQrOrIconImageView(a, iv, resourceEntryName(iv), winH);
                }
            }
            return;
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                recheckAsyncQrImages(a, vg.getChildAt(i), winH);
            }
        }
    }

    private static void styleHierarchyPass(
            MainActivity a, ViewGroup decor, ViewGroup content, int maxDialogWidth, int winH) {
        // Strip OEM 9-patch backgrounds, inset paddings, and margins from content up to DecorView
        clearAncestorsUpToDecor(content, decor);

        View firstChild = content.getChildAt(0);
        if (!(firstChild instanceof ViewGroup)) return;
        ViewGroup cardRoot = (ViewGroup) firstChild;

        ViewGroup.LayoutParams cardLp = cardRoot.getLayoutParams();
        if (cardLp != null) {
            boolean lpDirty = false;
            if (cardLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                cardLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                lpDirty = true;
            }
            if (cardLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) cardLp;
                if (mlp.leftMargin != 0
                        || mlp.rightMargin != 0
                        || mlp.topMargin != 0
                        || mlp.bottomMargin != 0) {
                    mlp.setMargins(0, 0, 0, 0);
                    zeroRelativeMargins(mlp);
                    lpDirty = true;
                }
            }
            if (lpDirty) cardRoot.setLayoutParams(cardLp);
        }

        if (STYLED_CARD_ROOTS.add(cardRoot)) {
            // Match iOS AppleGlassSurface obsidian-slate palette (#242429 -> #16161B)
            GradientDrawable glassCard =
                    new GradientDrawable(
                            GradientDrawable.Orientation.TOP_BOTTOM,
                            new int[] {0xf524242a, 0xf816161b});
            glassCard.setCornerRadius(a.dp(24));
            glassCard.setStroke(Math.max(1, a.dp(0.9f)), 0x34ffffff);
            cardRoot.setBackground(
                    a.isTvDevice()
                            ? TvGlassTier.createLiquidPanel(a, a.dp(24), TvGlassTier.currentTier(a))
                            : glassCard);
            boolean tv = a.isTvDevice();
            cardRoot.setPadding(
                    a.dp(tv ? 20 : 16), a.dp(tv ? 16 : 16), a.dp(tv ? 20 : 16), a.dp(tv ? 14 : 14));
            cardRoot.setMinimumWidth(0);
            cardRoot.setClipToPadding(true);
            cardRoot.setClipChildren(true);
            cardRoot.setClipToOutline(true);
            if (cardRoot.getTag() == null) {
                cardRoot.setTag("plugin-dialog-card");
            }
        }

        int maxInnerW =
                Math.max(
                        a.dp(200),
                        maxDialogWidth - cardRoot.getPaddingLeft() - cardRoot.getPaddingRight());
        styleSubtree(a, cardRoot, cardRoot, maxInnerW, winH, 0);
        styleAlertButtonBar(a, cardRoot);
        cardRoot.requestLayout();
    }

    private static void clearAncestorsUpToDecor(View start, View stop) {
        View cur = start;
        while (cur != null) {
            cur.setBackground(new ColorDrawable(Color.TRANSPARENT));
            if (cur.getPaddingLeft() != 0
                    || cur.getPaddingTop() != 0
                    || cur.getPaddingRight() != 0
                    || cur.getPaddingBottom() != 0) {
                cur.setPadding(0, 0, 0, 0);
            }
            ViewGroup.LayoutParams lp = cur.getLayoutParams();
            if (cur != stop && lp != null) {
                boolean changed = false;
                if (lp.width > 0) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.leftMargin != 0
                            || mlp.rightMargin != 0
                            || mlp.topMargin != 0
                            || mlp.bottomMargin != 0) {
                        mlp.setMargins(0, 0, 0, 0);
                        zeroRelativeMargins(mlp);
                        changed = true;
                    }
                }
                if (changed) cur.setLayoutParams(lp);
            }
            if (cur == stop || !(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
    }

    private static void zeroRelativeMargins(ViewGroup.MarginLayoutParams mlp) {
        mlp.setMarginStart(0);
        mlp.setMarginEnd(0);
    }

    private static void styleSubtree(
            final MainActivity a,
            final View v,
            final ViewGroup cardRoot,
            final int maxInnerW,
            final int winH,
            final int depth) {
        if (v == null || depth > 16) return;

        String resName = resourceEntryName(v);
        if ("titleDividerNoCustom".equals(resName)
                || "titleDivider".equals(resName)
                || "scrollIndicatorUp".equals(resName)
                || "scrollIndicatorDown".equals(resName)
                || "textSpacerNoButtons".equals(resName)
                || "textSpacerNoTitle".equals(resName)) {
            v.setVisibility(View.GONE);
            return;
        }

        if (v != cardRoot && TvQrInputHelper.TAG_WRAPPED_INPUT.equals(v.getTag())) {
            // Preserve our own wrapped QR input row intact
            return;
        }

        boolean inHScroll = v.getParent() instanceof HorizontalScrollView;
        boolean inHorizontalRow =
                v.getParent() instanceof LinearLayout
                        && ((LinearLayout) v.getParent()).getOrientation()
                                == LinearLayout.HORIZONTAL;
        boolean inRelativeRow = v.getParent() instanceof RelativeLayout;

        // Clamp oversized fixed widths/heights & excessive horizontal margins on ANY view
        if (v != cardRoot && !inHScroll) {
            suppressDecorativeOvalIfNeeded(a, v);
            if (v.getVisibility() == View.GONE) {
                return;
            }
            clampOversizedBounds(a, v, maxInnerW, winH, inHorizontalRow || inRelativeRow);
        }

        // Detect Pan.java LoginShow row: Horizontal LinearLayout containing account + status toggle
        if (v instanceof LinearLayout && isSpiderDriveRow((LinearLayout) v)) {
            styleSpiderDriveRow(a, (LinearLayout) v);
            return;
        }

        // Detect generic horizontal button row inside spider custom layouts (including cardRoot)
        if (v instanceof LinearLayout
                && !"buttonPanel".equals(resName)
                && isPluginHorizontalButtonBar((LinearLayout) v)) {
            stylePluginHorizontalButtonBar(a, (LinearLayout) v, maxInnerW);
            return;
        }

        // Detect any other horizontal LinearLayout and constrain child widths so nothing overflows
        if (v instanceof LinearLayout
                && !"buttonPanel".equals(resName)
                && ((LinearLayout) v).getOrientation() == LinearLayout.HORIZONTAL
                && ((LinearLayout) v).getChildCount() >= 1
                && !inHScroll) {
            normalizeHorizontalOverflowRow(a, (LinearLayout) v, maxInnerW);
        }

        if (v instanceof android.widget.TableLayout) {
            android.widget.TableLayout tl = (android.widget.TableLayout) v;
            tl.setShrinkAllColumns(true);
            tl.setStretchAllColumns(true);
        }

        // Normalize all intermediate ViewGroups so hardcoded widths (e.g. 500dp) or OEM AlertDialog
        // 24dp panel paddings never push child buttons past cardRoot's right edge
        if (v != cardRoot
                && v instanceof ViewGroup
                && shouldExpandToMatchParent(inHScroll, inHorizontalRow || inRelativeRow)) {
            ViewGroup.LayoutParams lp = v.getLayoutParams();
            if (lp != null) {
                boolean changed = false;
                boolean shouldFillWidth =
                        lp.width > 0
                                || v instanceof ScrollView
                                || v instanceof FrameLayout
                                || v instanceof ListView
                                || v instanceof android.widget.TableLayout
                                || (v instanceof LinearLayout
                                        && ((LinearLayout) v).getOrientation()
                                                == LinearLayout.VERTICAL)
                                || PluginDialogRowLayoutSupport.isFrameworkPanelName(resName);
                if (shouldFillWidth && lp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                    lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    changed = true;
                }
                if (lp instanceof ViewGroup.MarginLayoutParams) {
                    ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
                    if (mlp.leftMargin != 0 || mlp.rightMargin != 0) {
                        mlp.leftMargin = 0;
                        mlp.rightMargin = 0;
                        zeroRelativeMargins(mlp);
                        changed = true;
                    }
                }
                if (changed) v.setLayoutParams(lp);
            }
            v.setMinimumWidth(0);
            if (PluginDialogRowLayoutSupport.isFrameworkPanelName(resName)) {
                v.setMinimumHeight(0);
            }
            if (!(v instanceof ListView)) {
                if (v.getBackground() != null) {
                    v.setBackgroundColor(Color.TRANSPARENT);
                }
                if (v.getPaddingLeft() != 0 || v.getPaddingRight() != 0) {
                    int topP = Math.min(v.getPaddingTop(), a.dp(4));
                    int botP = Math.min(v.getPaddingBottom(), a.dp(4));
                    v.setPadding(0, topP, 0, botP);
                }
                if (v instanceof ScrollView) {
                    ((ScrollView) v).setVerticalScrollBarEnabled(false);
                }
            }
        }

        if (v instanceof ListView) {
            styleListView(a, (ListView) v, maxInnerW);
            return;
        }

        if (v instanceof ImageView) {
            styleQrOrIconImageView(a, (ImageView) v, resName, winH);
            return;
        }

        if (v instanceof EditText) {
            styleEditText(a, (EditText) v, inHScroll, inHorizontalRow || inRelativeRow);
            return;
        }

        if (isPluginToggleWidget(v)) {
            styleCompoundToggle(a, v);
            return;
        }

        if (v instanceof Button) {
            styleGenericPluginButton(a, (Button) v, inHScroll, inHorizontalRow || inRelativeRow);
            ((Button) v).setMaxWidth(maxInnerW);
            return;
        }

        if (v instanceof TextView) {
            stylePluginTextView(
                    a, (TextView) v, resName, inHScroll, inHorizontalRow || inRelativeRow);
            ((TextView) v).setMaxWidth(maxInnerW);
            return;
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            if (vg instanceof RelativeLayout && vg.getChildCount() >= 2) {
                normalizeRelativeOverflowRow(a, (RelativeLayout) vg, maxInnerW);
            }
            for (int i = 0; i < vg.getChildCount(); i++) {
                styleSubtree(a, vg.getChildAt(i), cardRoot, maxInnerW, winH, depth + 1);
            }
            if (a.isTvDevice()
                    && vg != cardRoot
                    && !(vg instanceof ScrollView)
                    && (vg.hasOnClickListeners()
                            || (vg.isClickable() && !hasFocusableDescendant(vg)))
                    && !hasFocusableDescendant(vg)) {
                vg.setFocusable(true);
                vg.setFocusableInTouchMode(false);
                if (!(vg.getBackground() instanceof StyledSpiderStateBg)
                        && !(vg.getBackground() instanceof StyledSpiderButtonBg)) {
                    vg.setBackground(
                            buildStatefulPill(
                                    a,
                                    "vg:" + System.identityHashCode(vg),
                                    a.dp(12),
                                    0x14ffffff,
                                    0x20ffffff,
                                    0.7f,
                                    0x36ffffff,
                                    0xffffffff));
                }
            }
        }
    }

    private static boolean hasFocusableDescendant(ViewGroup vg) {
        if (vg == null) return false;
        for (int i = 0; i < vg.getChildCount(); i++) {
            View c = vg.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            if (c.isFocusable() && c.isClickable()) return true;
            if (c instanceof ViewGroup && hasFocusableDescendant((ViewGroup) c)) return true;
        }
        return false;
    }

    static void normalizeRelativeOverflowRow(
            MainActivity a, android.widget.RelativeLayout row, int maxContentWidth) {
        PluginDialogRowLayoutSupport.normalizeRelativeOverflowRow(a, row, maxContentWidth);
    }

    static void clampOversizedBounds(
            MainActivity a, View v, int maxInnerW, int winH, boolean inHorizontalRow) {
        PluginDialogRowLayoutSupport.clampOversizedBounds(a, v, maxInnerW, winH, inHorizontalRow);
    }

    static boolean isSpiderDriveRow(LinearLayout row) {
        return PluginDialogRowLayoutSupport.isSpiderDriveRow(row);
    }

    static boolean shouldPreserveFixedRowChildWidth(
            boolean isImageView,
            boolean isButtonOrInput,
            boolean isTextView,
            boolean isViewGroup,
            int lpWidthPx,
            int maxFixedBadgePx) {
        return PluginDialogRowLayoutSupport.shouldPreserveFixedRowChildWidth(
                isImageView, isButtonOrInput, isTextView, isViewGroup, lpWidthPx, maxFixedBadgePx);
    }

    static boolean shouldPreserveRowWidgetWidth(View c, int lpWidthPx, int maxFixedBadgePx) {
        return PluginDialogRowLayoutSupport.shouldPreserveRowWidgetWidth(
                c, lpWidthPx, maxFixedBadgePx);
    }

    static void normalizeHorizontalOverflowRow(
            MainActivity a, LinearLayout row, int maxContentWidth) {
        PluginDialogRowLayoutSupport.normalizeHorizontalOverflowRow(a, row, maxContentWidth);
    }

    private static boolean isPluginHorizontalButtonBar(LinearLayout row) {
        return PluginDialogRowLayoutSupport.isPluginHorizontalButtonBar(row);
    }

    private static void stylePluginHorizontalButtonBar(
            MainActivity a, LinearLayout row, int maxContentWidth) {
        PluginDialogRowLayoutSupport.stylePluginHorizontalButtonBar(a, row, maxContentWidth);
    }

    static boolean isCancelLabel(String text) {
        return PluginDialogRowLayoutSupport.isCancelLabel(text);
    }

    static void styleSpiderDriveRow(MainActivity a, LinearLayout row) {
        PluginDialogRowLayoutSupport.styleSpiderDriveRow(a, row);
    }

    private static void refreshSpiderButtonStates(MainActivity a, ViewGroup root) {
        if (root == null) return;
        for (int i = 0; i < root.getChildCount(); i++) {
            View child = root.getChildAt(i);
            if (child instanceof LinearLayout && isSpiderDriveRow((LinearLayout) child)) {
                styleSpiderDriveRow(a, (LinearLayout) child);
            } else if (child instanceof LinearLayout && STYLED_BUTTON_ROWS.contains(child)) {
                int maxW = child.getWidth() > a.dp(160) ? child.getWidth() : a.dp(620);
                stylePluginHorizontalButtonBar(a, (LinearLayout) child, maxW);
            } else if (child instanceof ListView) {
                ListView lv = (ListView) child;
                int maxW = lv.getWidth() > a.dp(160) ? lv.getWidth() : a.dp(620);
                for (int j = 0; j < lv.getChildCount(); j++) {
                    styleListItem(a, lv.getChildAt(j), maxW);
                }
            } else if (isPluginToggleWidget(child)) {
                styleCompoundToggle(a, child);
            } else if (child instanceof Button) {
                Button btn = (Button) child;
                int id = btn.getId();
                if (id != android.R.id.button1
                        && id != android.R.id.button2
                        && id != android.R.id.button3) {
                    applyIosActionCapsuleStyle(a, btn, false);
                }
            } else if (child instanceof ViewGroup) {
                refreshSpiderButtonStates(a, (ViewGroup) child);
            }
        }
    }

    static final class TvToggleCapsuleDrawable extends Drawable {
        private final MainActivity activity;
        private final WeakReference<View> ownerRef;
        private final boolean hasTextLabel;
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private final RectF trackRect = new RectF();

        TvToggleCapsuleDrawable(MainActivity a, View owner, boolean hasTextLabel) {
            this.activity = a;
            this.ownerRef = new WeakReference<>(owner);
            this.hasTextLabel = hasTextLabel;
            strokePaint.setStyle(Paint.Style.STROKE);
            textPaint.setTypeface(Typeface.DEFAULT_BOLD);
            textPaint.setTextAlign(Paint.Align.CENTER);
        }

        private float dpPx(float dp) {
            if (activity != null) return Math.max(1f, activity.dp(dp));
            return Math.max(1f, dp);
        }

        @Override
        public boolean isStateful() {
            return true;
        }

        @Override
        protected boolean onStateChange(int[] state) {
            invalidateSelf();
            return true;
        }

        boolean isStateChecked() {
            int[] st = getState();
            if (st != null) {
                for (int s : st) {
                    if (s == android.R.attr.state_checked) return true;
                }
            }
            View v = ownerRef.get();
            if (v instanceof Checkable) {
                return ((Checkable) v).isChecked();
            }
            if (v instanceof TextView) {
                String t = textOf((TextView) v);
                if ("开启".equals(t)
                        || "已开启".equals(t)
                        || "启用".equals(t)
                        || "启用中".equals(t)
                        || "已启用".equals(t)
                        || "ON".equalsIgnoreCase(t)
                        || "开".equals(t)) {
                    return true;
                }
            }
            return false;
        }

        boolean isStateFocused() {
            int[] st = getState();
            if (st != null) {
                for (int s : st) {
                    if (s == android.R.attr.state_focused || s == android.R.attr.state_pressed) {
                        return true;
                    }
                }
            }
            View v = ownerRef.get();
            return v != null && (v.isFocused() || v.isPressed());
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            if (b.width() <= 0 || b.height() <= 0) return;
            boolean checked = isStateChecked();
            boolean focused = isStateFocused();
            float strokeW = dpPx(focused ? 2f : 0.8f);

            if (hasTextLabel) {
                float outerR = dpPx(12f);
                rect.set(
                        b.left + strokeW * 0.5f,
                        b.top + strokeW * 0.5f,
                        b.right - strokeW * 0.5f,
                        b.bottom - strokeW * 0.5f);
                fillPaint.setColor(focused ? 0x36ffffff : 0x18ffffff);
                canvas.drawRoundRect(rect, outerR, outerR, fillPaint);
                strokePaint.setStrokeWidth(strokeW);
                strokePaint.setColor(focused ? 0xffffffff : 0x28ffffff);
                canvas.drawRoundRect(rect, outerR, outerR, strokePaint);

                float pillW = Math.min(dpPx(74f), Math.max(dpPx(54f), b.width() * 0.28f));
                float pillH = Math.min(dpPx(28f), Math.max(dpPx(20f), b.height() - dpPx(12f)));
                float px = b.right - dpPx(10f) - pillW;
                float py = b.top + (b.height() - pillH) * 0.5f;
                trackRect.set(px, py, px + pillW, py + pillH);
                drawPillTrack(canvas, trackRect, checked, false);
            } else {
                rect.set(
                        b.left + strokeW * 0.5f,
                        b.top + strokeW * 0.5f,
                        b.right - strokeW * 0.5f,
                        b.bottom - strokeW * 0.5f);
                drawPillTrack(canvas, rect, checked, focused);
            }
        }

        private void drawPillTrack(
                Canvas canvas, RectF box, boolean checked, boolean drawFocusStroke) {
            float w = box.width();
            float h = box.height();
            float r = h * 0.5f;
            int bg;
            int strokeCol;
            if (checked) {
                bg = drawFocusStroke ? 0xFF0A84FF : 0xCC0A84FF;
                strokeCol = drawFocusStroke ? 0xffffffff : 0x8860A5FA;
            } else {
                bg = drawFocusStroke ? 0xd04f5564 : 0xa63a3a42;
                strokeCol = drawFocusStroke ? 0xffffffff : 0x38ffffff;
            }
            fillPaint.setColor(bg);
            canvas.drawRoundRect(box, r, r, fillPaint);

            strokePaint.setStrokeWidth(dpPx(drawFocusStroke ? 2f : 0.8f));
            strokePaint.setColor(strokeCol);
            canvas.drawRoundRect(box, r, r, strokePaint);

            float thumbR = Math.max(dpPx(6f), h * 0.34f);
            float pad = Math.max(dpPx(4f), (h - thumbR * 2f) * 0.5f);
            float cx = checked ? (box.right - pad - thumbR) : (box.left + pad + thumbR);
            float cy = box.centerY();
            thumbPaint.setColor(0xffffffff);
            canvas.drawCircle(cx, cy, thumbR, thumbPaint);

            textPaint.setTextSize(Math.max(dpPx(10f), Math.min(dpPx(12.5f), h * 0.40f)));
            textPaint.setColor(checked ? 0xffffffff : 0xffcbd5e1);
            String label = checked ? "开启" : "关闭";
            float textCenterX =
                    checked
                            ? ((box.left + (cx - thumbR)) * 0.5f)
                            : (((cx + thumbR) + box.right) * 0.5f);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            float textY = cy - (fm.ascent + fm.descent) * 0.5f;
            if (w >= dpPx(44f)) {
                canvas.drawText(label, textCenterX, textY, textPaint);
            }
        }

        @Override
        public void setAlpha(int alpha) {}

        @Override
        public void setColorFilter(ColorFilter colorFilter) {}

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    static void styleCompoundToggle(MainActivity a, View v) {
        KinoPluginToggleAndOvalStyler.styleCompoundToggle(a, v);
    }

    static boolean isOvalDrawable(Drawable d) {
        return KinoPluginToggleAndOvalStyler.isOvalDrawable(d);
    }

    static void suppressDecorativeOvalIfNeeded(MainActivity a, View v) {
        KinoPluginToggleAndOvalStyler.suppressDecorativeOvalIfNeeded(a, v);
    }

    static final class StyledSpiderButtonBg extends GradientDrawable {
        final String appliedKey;

        StyledSpiderButtonBg(String appliedKey) {
            this.appliedKey = appliedKey;
        }

        StyledSpiderButtonBg(String appliedKey, Orientation orientation, int[] colors) {
            super(orientation, colors);
            this.appliedKey = appliedKey;
        }
    }

    private static final class StyledSpiderStateBg extends StateListDrawable {
        final String appliedKey;

        StyledSpiderStateBg(String appliedKey, Drawable normal, Drawable focused) {
            this.appliedKey = appliedKey;
            addState(new int[] {android.R.attr.state_focused}, focused);
            addState(new int[] {android.R.attr.state_pressed}, focused);
            addState(new int[] {}, normal);
        }
    }

    static Drawable buildStatefulPill(
            MainActivity a,
            String stateKey,
            int radiusPx,
            int normalFill,
            int normalStroke,
            float normalStrokeDp,
            int focusFill,
            int focusStroke) {
        GradientDrawable normal = new GradientDrawable();
        normal.setShape(GradientDrawable.RECTANGLE);
        normal.setCornerRadius(radiusPx);
        normal.setColor(normalFill);
        if (normalStroke != 0) normal.setStroke(Math.max(1, a.dp(normalStrokeDp)), normalStroke);

        GradientDrawable focused = new GradientDrawable();
        focused.setShape(GradientDrawable.RECTANGLE);
        focused.setCornerRadius(radiusPx);
        focused.setColor(focusFill);
        focused.setStroke(Math.max(2, a.dp(2f)), focusStroke);

        return new StyledSpiderStateBg(stateKey, normal, focused);
    }

    static boolean hasAppliedKey(Drawable existing, String stateKey) {
        if (existing instanceof StyledSpiderStateBg) {
            return stateKey.equals(((StyledSpiderStateBg) existing).appliedKey);
        }
        return existing instanceof StyledSpiderButtonBg
                && stateKey.equals(((StyledSpiderButtonBg) existing).appliedKey);
    }

    static void applySpiderDriveAccountButton(
            MainActivity a, TextView btn, boolean statefulBg) {
        String label = textOf(btn);
        String stateKey = (statefulBg ? "acct:" : "acct-plain:") + label;
        if (hasAppliedKey(btn.getBackground(), stateKey)) {
            return;
        }
        boolean loggedIn = label.contains("已登录") || label.contains("已绑定") || label.contains("已配置");

        btn.setAllCaps(false);
        btn.setIncludeFontPadding(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextSize(13.5f);
        btn.setTextColor(loggedIn ? 0xffffffff : 0xe6f5f5f7);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        btn.setStateListAnimator(null);
        btn.setElevation(0f);
        if (statefulBg) {
            Drawable bg =
                    buildStatefulPill(
                            a,
                            stateKey,
                            a.dp(11),
                            loggedIn ? 0x1CFFFFFF : 0x10ffffff,
                            loggedIn ? 0x42FFFFFF : 0x16ffffff,
                            0.6f,
                            loggedIn ? 0x42FFFFFF : 0x36ffffff,
                            0xffffffff);
            btn.setBackground(bg);
        } else {
            btn.setBackground(new StyledSpiderButtonBg(stateKey));
            btn.setBackgroundColor(Color.TRANSPARENT);
        }
    }

    static void applySpiderDriveStatusPill(MainActivity a, TextView btn) {
        String label = textOf(btn);
        String stateKey = "pill:" + label;
        if (hasAppliedKey(btn.getBackground(), stateKey)) {
            return;
        }
        boolean enabled =
                label.contains("启用中")
                        || label.contains("已启用")
                        || label.contains("已登录")
                        || label.contains("已绑定")
                        || label.contains("已配置");

        Drawable bg =
                buildStatefulPill(
                        a,
                        stateKey,
                        a.dp(999),
                        enabled ? 0xCC0A84FF : 0xa63a3a42,
                        enabled ? 0x8860A5FA : 0x24ffffff,
                        0.6f,
                        enabled ? 0xFF0A84FF : 0xd04f5564,
                        0xffffffff);

        btn.setAllCaps(false);
        btn.setIncludeFontPadding(false);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setTextSize(a.isTvDevice() ? 12.5f : 11.8f);
        btn.setTextColor(enabled ? 0xffffffff : 0xd9f5f5f7);
        UiCompat.setDefaultFocusHighlightEnabled(btn, false);
        btn.setStateListAnimator(null);
        btn.setElevation(0f);
        btn.setBackground(bg);
    }

    static void applyIosActionCapsuleStyle(
            MainActivity a, TextView btn, boolean highlightPrimary) {
        KinoPluginWindowAndCapsuleStyler.applyIosActionCapsuleStyle(a, btn, highlightPrimary);
    }

    static void styleGenericPluginButton(
            MainActivity a, Button btn, boolean inHScroll, boolean inHorizontalRow) {
        KinoPluginWindowAndCapsuleStyler.styleGenericPluginButton(
                a, btn, inHScroll, inHorizontalRow);
    }

    private static void styleAlertButtonBar(MainActivity a, ViewGroup cardRoot) {
        KinoPluginDialogWidgetStyler.styleAlertButtonBar(a, cardRoot);
    }

    private static void stylePluginTextView(
            MainActivity a,
            TextView tv,
            String resName,
            boolean inHScroll,
            boolean inHorizontalRow) {
        KinoPluginDialogWidgetStyler.stylePluginTextView(a, tv, resName, inHScroll, inHorizontalRow);
    }

    private static void styleEditText(
            MainActivity a, EditText input, boolean inHScroll, boolean inHorizontalRow) {
        KinoPluginDialogWidgetStyler.styleEditText(a, input, inHScroll, inHorizontalRow);
    }

    private static void styleQrOrIconImageView(
            MainActivity a, ImageView iv, String resName, int winH) {
        KinoPluginDialogWidgetStyler.styleQrOrIconImageView(a, iv, resName, winH);
    }

    private static void styleListView(final MainActivity a, ListView lv, int maxInnerW) {
        KinoPluginDialogWidgetStyler.styleListView(a, lv, maxInnerW);
    }

    private static void styleListItem(MainActivity a, View child, int maxInnerW) {
        KinoPluginDialogWidgetStyler.styleListItem(a, child, maxInnerW);
    }

    static String textOf(TextView tv) {
        return tv == null || tv.getText() == null ? "" : tv.getText().toString().trim();
    }

    private static String resourceEntryName(View v) {
        int id = v.getId();
        if (id == View.NO_ID) return "";
        try {
            return v.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
