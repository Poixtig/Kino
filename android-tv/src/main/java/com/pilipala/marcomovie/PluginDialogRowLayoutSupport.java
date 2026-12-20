package com.pilipala.marcomovie;

import java.util.ArrayList;
import java.util.List;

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

/**
 * Overflow-row normalization, horizontal button bar styling, and spider drive row layout
 * extracted from {@link PluginDialogStyler}.
 */
final class PluginDialogRowLayoutSupport {
    private PluginDialogRowLayoutSupport() {}

    static void normalizeRelativeOverflowRow(
            MainActivity a, RelativeLayout row, int maxInnerW) {
        row.setMinimumWidth(0);
        row.setClipChildren(true);
        row.setClipToPadding(true);
        ViewGroup.LayoutParams rowLp = row.getLayoutParams();
        if (rowLp != null) {
            boolean nestedHorizontal =
                    row.getParent() instanceof HorizontalScrollView
                            || row.getParent() instanceof RelativeLayout
                            || (row.getParent() instanceof LinearLayout
                                    && ((LinearLayout) row.getParent()).getOrientation()
                                            == LinearLayout.HORIZONTAL);
            if (!nestedHorizontal && rowLp.width != ViewGroup.LayoutParams.MATCH_PARENT) {
                rowLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                row.setLayoutParams(rowLp);
            } else if (nestedHorizontal && rowLp.width > maxInnerW) {
                rowLp.width = maxInnerW;
                row.setLayoutParams(rowLp);
            }
        }
        if (row.getPaddingLeft() > a.dp(16) || row.getPaddingRight() > a.dp(16)) {
            row.setPadding(
                    Math.min(row.getPaddingLeft(), a.dp(12)),
                    row.getPaddingTop(),
                    Math.min(row.getPaddingRight(), a.dp(12)),
                    row.getPaddingBottom());
        }
        int capM = a.dp(10);
        int rightReserved = 0;
        View rightAnchor = null;
        int childCount = row.getChildCount();
        for (int i = 0; i < childCount; i++) {
            View c = row.getChildAt(i);
            c.setMinimumWidth(0);
            if (Math.abs(c.getTranslationX()) > a.dp(4)) c.setTranslationX(0f);
            if (Math.abs(c.getTranslationY()) > a.dp(4)) c.setTranslationY(0f);
            if (c.getVisibility() == View.GONE) continue;
            if (c.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) c.getLayoutParams();
                int lm = Math.max(0, Math.min(rlp.leftMargin, capM));
                int rm = Math.max(0, Math.min(rlp.rightMargin, capM));
                int tm = Math.max(0, rlp.topMargin);
                int bm = Math.max(0, rlp.bottomMargin);
                if (lm != rlp.leftMargin
                        || rm != rlp.rightMargin
                        || tm != rlp.topMargin
                        || bm != rlp.bottomMargin) {
                    PluginDialogStyler.applyHorizontalMargins(rlp, lm, tm, rm, bm);
                    c.setLayoutParams(rlp);
                }
                int[] rules = rlp.getRules();
                boolean alignedRight =
                        rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0
                                || rules[RelativeLayout.ALIGN_PARENT_END] != 0
                                || (childCount == 2
                                        && i == 1
                                        && (PluginDialogStyler.isPluginToggleWidget(c) || c instanceof Button));
                if (alignedRight) {
                    if (rlp.width == ViewGroup.LayoutParams.MATCH_PARENT
                            || rlp.width > maxInnerW / 2) {
                        rlp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        c.setLayoutParams(rlp);
                    }
                    if (PluginDialogStyler.isPluginToggleWidget(c) && rightAnchor == null) {
                        rightAnchor = c;
                    } else if (rightAnchor == null) {
                        rightAnchor = c;
                    }
                    int estW = c.getMeasuredWidth() > 0 ? c.getMeasuredWidth() : rlp.width;
                    if (estW <= 0) estW = PluginDialogStyler.isPluginToggleWidget(c) ? a.dp(84) : a.dp(96);
                    estW = Math.min(estW, maxInnerW / 2);
                    rightReserved = Math.max(rightReserved, estW + a.dp(10) + rm);
                }
            }
        }
        int leftBudget = Math.max(a.dp(88), maxInnerW - rightReserved);
        if (rightAnchor != null && rightAnchor.getId() == View.NO_ID) {
            rightAnchor.setId(View.generateViewId());
        }
        for (int i = 0; i < childCount; i++) {
            View c = row.getChildAt(i);
            if (c == rightAnchor || c.getVisibility() == View.GONE) continue;
            if (c.getLayoutParams() instanceof RelativeLayout.LayoutParams) {
                RelativeLayout.LayoutParams rlp = (RelativeLayout.LayoutParams) c.getLayoutParams();
                int[] rules = rlp.getRules();
                boolean alignedRight =
                        rules[RelativeLayout.ALIGN_PARENT_RIGHT] != 0
                                || rules[RelativeLayout.ALIGN_PARENT_END] != 0;
                if (!alignedRight) {
                    if (rightAnchor != null
                            && rules[RelativeLayout.LEFT_OF] == 0
                            && rules[RelativeLayout.START_OF] == 0) {
                        rlp.addRule(RelativeLayout.LEFT_OF, rightAnchor.getId());
                    }
                    if (rlp.width > leftBudget) {
                        rlp.width = leftBudget;
                    }
                    c.setLayoutParams(rlp);
                }
            }
            if (c instanceof TextView) {
                ((TextView) c).setMaxWidth(leftBudget);
            }
        }
    }

    static void clampOversizedBounds(
            MainActivity a, View v, int maxInnerW, int winH, boolean inHorizontalRow) {
        if (Math.abs(v.getTranslationX()) > a.dp(4)) {
            v.setTranslationX(0f);
        }
        if (Math.abs(v.getTranslationY()) > a.dp(4)) {
            v.setTranslationY(0f);
        }
        ViewGroup.LayoutParams lp = v.getLayoutParams();
        if (lp == null) return;
        boolean changed = false;
        int maxChildH = Math.max(a.dp(180), Math.round(winH * 0.68f));
        if (lp.width > maxInnerW) {
            lp.width = inHorizontalRow ? maxInnerW : ViewGroup.LayoutParams.MATCH_PARENT;
            changed = true;
        }
        if (lp.height > maxChildH && !(v instanceof ScrollView) && !(v instanceof ListView)) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            changed = true;
        }
        if (lp instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) lp;
            int capM = a.dp(10);
            int leftM = Math.max(0, Math.min(mlp.leftMargin, capM));
            int rightM = Math.max(0, Math.min(mlp.rightMargin, capM));
            int topM = Math.max(0, mlp.topMargin);
            int botM = Math.max(0, mlp.bottomMargin);
            if (leftM != mlp.leftMargin
                    || rightM != mlp.rightMargin
                    || topM != mlp.topMargin
                    || botM != mlp.bottomMargin) {
                PluginDialogStyler.applyHorizontalMargins(mlp, leftM, topM, rightM, botM);
                changed = true;
            }
        }
        if (changed) {
            v.setLayoutParams(lp);
        }
    }

    static boolean isFrameworkPanelName(String resName) {
        return "parentPanel".equals(resName)
                || "topPanel".equals(resName)
                || "title_template".equals(resName)
                || "contentPanel".equals(resName)
                || "scrollView".equals(resName)
                || "customPanel".equals(resName)
                || "custom".equals(resName)
                || "buttonPanel".equals(resName);
    }

    static boolean isSpiderDriveRow(LinearLayout row) {
        if (row.getOrientation() != LinearLayout.HORIZONTAL) return false;
        int count = row.getChildCount();
        if (count < 2 || count > 4) return false;
        boolean hasDriveLabel = false;
        boolean hasStatusOrButton = false;
        for (int i = 0; i < count; i++) {
            View child = row.getChildAt(i);
            if (PluginDialogStyler.isPluginToggleWidget(child)) {
                return false;
            }
            if (child instanceof TextView) {
                String t = PluginDialogStyler.textOf((TextView) child);
                if (!PluginDialogStyler.isDriveLoginBadgeLabel(t)
                        && (PluginDialogStyler.detectDriveKeyFromLabel(t) != null || t.contains("登录"))) {
                    hasDriveLabel = true;
                }
                if (PluginDialogStyler.isDriveStatusToggleLabel(t)
                        || PluginDialogStyler.isDriveLoginBadgeLabel(t)
                        || child instanceof Button) {
                    hasStatusOrButton = true;
                }
            } else if (!(child instanceof ImageView) && child.getClass() != View.class) {
                return false;
            }
        }
        return hasDriveLabel && hasStatusOrButton;
    }

    static boolean shouldPreserveFixedRowChildWidth(
            boolean isImageView,
            boolean isButtonOrInput,
            boolean isTextView,
            boolean isViewGroup,
            int lpWidthPx,
            int maxFixedBadgePx) {
        if (isImageView) return true;
        // Never stretch plain decorative Views (e.g. colored vertical accent bars, dividers,
        // spinners) to 50% width inside horizontal header rows!
        if (!isTextView && !isViewGroup) return true;
        if (!isButtonOrInput && lpWidthPx > 0 && lpWidthPx <= maxFixedBadgePx) return true;
        return false;
    }

    static boolean shouldPreserveRowWidgetWidth(View c, int lpWidthPx, int maxFixedBadgePx) {
        if (c == null) return false;
        if (PluginDialogStyler.isPluginToggleWidget(c)) return true;
        if (c instanceof TextView && !(c instanceof EditText)) {
            String t = PluginDialogStyler.textOf((TextView) c);
            if (PluginDialogStyler.isGenericToggleLabel(t)
                    || PluginDialogStyler.isDriveStatusToggleLabel(t)
                    || PluginDialogStyler.isDriveLoginBadgeLabel(t)) {
                return true;
            }
        }
        boolean isBtnOrInput =
                (c instanceof Button && !PluginDialogStyler.isPluginToggleWidget(c)) || c instanceof EditText;
        return shouldPreserveFixedRowChildWidth(
                c instanceof ImageView,
                isBtnOrInput,
                c instanceof TextView,
                c instanceof ViewGroup,
                lpWidthPx,
                maxFixedBadgePx);
    }

    static void normalizeHorizontalOverflowRow(
            MainActivity a, LinearLayout row, int maxInnerW) {
        row.setMinimumWidth(0);
        row.setWeightSum(-1f);
        row.setClipChildren(true);
        row.setClipToPadding(true);
        if (row.getPaddingLeft() > a.dp(14) || row.getPaddingRight() > a.dp(14)) {
            row.setPadding(
                    Math.min(row.getPaddingLeft(), a.dp(12)),
                    row.getPaddingTop(),
                    Math.min(row.getPaddingRight(), a.dp(12)),
                    row.getPaddingBottom());
        }
        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        if (rawLp != null) {
            boolean nestedInConstrainedParent =
                    row.getParent() instanceof HorizontalScrollView
                            || row.getParent() instanceof RelativeLayout
                            || (row.getParent() instanceof LinearLayout
                                    && ((LinearLayout) row.getParent()).getOrientation()
                                            == LinearLayout.HORIZONTAL);
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW;
            }
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams mlp = (ViewGroup.MarginLayoutParams) rawLp;
                PluginDialogStyler.applyHorizontalMargins(
                        mlp, 0, Math.max(0, mlp.topMargin), 0, Math.max(0, mlp.bottomMargin));
            }
            row.setLayoutParams(rawLp);
        }
        List<View> visible = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c.getVisibility() != View.GONE) visible.add(c);
        }
        if (visible.isEmpty()) return;
        if (visible.size() == 1) {
            View only = visible.get(0);
            only.setMinimumWidth(0);
            if (only.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) only.getLayoutParams();
                if (PluginDialogStyler.isPluginToggleWidget(only)) {
                    clp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                    clp.weight = 0f;
                    PluginDialogStyler.applyHorizontalMargins(
                            clp, 0, Math.max(0, clp.topMargin), 0, Math.max(0, clp.bottomMargin));
                    only.setLayoutParams(clp);
                } else if (clp.width > maxInnerW || (only instanceof ViewGroup && clp.width > 0)) {
                    clp.width = 0;
                    clp.weight = 1f;
                    PluginDialogStyler.applyHorizontalMargins(
                            clp, 0, Math.max(0, clp.topMargin), 0, Math.max(0, clp.bottomMargin));
                    only.setLayoutParams(clp);
                }
            }
            return;
        }
        int gap = a.dp(8);
        int maxFixedBadgePx = a.dp(64);
        boolean isTwoColWithTrailingControl =
                visible.size() == 2
                        && (visible.get(0) instanceof TextView
                                || visible.get(0) instanceof ViewGroup)
                        && !(visible.get(0) instanceof EditText)
                        && (PluginDialogStyler.isPluginToggleWidget(visible.get(1))
                                || (visible.get(1) instanceof TextView
                                        && !(visible.get(1) instanceof EditText)
                                        && (PluginDialogStyler.isGenericToggleLabel(PluginDialogStyler.textOf((TextView) visible.get(1)))
                                                || PluginDialogStyler.isDriveStatusToggleLabel(
                                                        PluginDialogStyler.textOf((TextView) visible.get(1)))
                                                || PluginDialogStyler.isDriveLoginBadgeLabel(
                                                        PluginDialogStyler.textOf((TextView) visible.get(1)))
                                                || (visible.get(1).getLayoutParams() != null
                                                        && visible.get(1).getLayoutParams().width
                                                                == ViewGroup.LayoutParams
                                                                        .WRAP_CONTENT))));
        for (int i = 0; i < visible.size(); i++) {
            View c = visible.get(i);
            c.setMinimumWidth(0);
            if (Math.abs(c.getTranslationX()) > a.dp(4)) c.setTranslationX(0f);
            if (Math.abs(c.getTranslationY()) > a.dp(4)) c.setTranslationY(0f);
            boolean isToggle = PluginDialogStyler.isPluginToggleWidget(c);
            boolean isBtnOrInput = (c instanceof Button && !isToggle) || c instanceof EditText;
            boolean isShortLabel =
                    c instanceof TextView
                            && !isToggle
                            && !isBtnOrInput
                            && PluginDialogStyler.textOf((TextView) c).length() <= 6
                            && c.getLayoutParams() != null
                            && c.getLayoutParams().width == ViewGroup.LayoutParams.WRAP_CONTENT;
            if (c instanceof TextView && !isToggle) {
                ((TextView) c).setMinWidth(0);
                if (c.getPaddingLeft() > a.dp(18) || c.getPaddingRight() > a.dp(18)) {
                    c.setPadding(
                            Math.min(c.getPaddingLeft(), a.dp(12)),
                            c.getPaddingTop(),
                            Math.min(c.getPaddingRight(), a.dp(12)),
                            c.getPaddingBottom());
                }
                if (isBtnOrInput || isShortLabel) {
                    ((TextView) c).setSingleLine(true);
                    ((TextView) c).setEllipsize(TextUtils.TruncateAt.END);
                }
                ((TextView) c).setMaxWidth(maxInnerW);
            }
            if (c.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) c.getLayoutParams();
                if (!(c instanceof TextView)
                        && !isToggle
                        && !(c instanceof ViewGroup)
                        && !(c instanceof ImageView)
                        && c.getBackground() == null
                        && (clp.width > a.dp(24) || clp.weight > 0f)) {
                    clp.width = 0;
                    clp.weight = 1f;
                    PluginDialogStyler.applyHorizontalMargins(
                            clp,
                            0,
                            Math.max(0, clp.topMargin),
                            i < visible.size() - 1 ? gap : 0,
                            Math.max(0, clp.bottomMargin));
                    c.setLayoutParams(clp);
                    continue;
                }
                if (isTwoColWithTrailingControl) {
                    if (i == 0) {
                        clp.width = 0;
                        clp.weight = 1f;
                    } else {
                        clp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                        clp.weight = 0f;
                        if (c instanceof TextView) {
                            ((TextView) c).setMaxWidth(maxInnerW / 2);
                        }
                    }
                    PluginDialogStyler.applyHorizontalMargins(
                            clp,
                            0,
                            Math.max(0, clp.topMargin),
                            i < visible.size() - 1 ? gap : 0,
                            Math.max(0, clp.bottomMargin));
                    c.setLayoutParams(clp);
                    continue;
                }
                boolean keepFixed =
                        isShortLabel || shouldPreserveRowWidgetWidth(c, clp.width, maxFixedBadgePx);
                if (keepFixed) {
                    clp.weight = 0f;
                    if (clp.width > maxInnerW / 2) {
                        clp.width = maxInnerW / 2;
                    }
                } else {
                    clp.width = 0;
                    clp.weight = 1f;
                }
                PluginDialogStyler.applyHorizontalMargins(
                        clp,
                        0,
                        Math.max(0, clp.topMargin),
                        i < visible.size() - 1 ? gap : 0,
                        Math.max(0, clp.bottomMargin));
                c.setLayoutParams(clp);
            }
        }
    }

    static boolean isPluginHorizontalButtonBar(LinearLayout row) {
        if (row.getOrientation() != LinearLayout.HORIZONTAL) return false;
        int n = row.getChildCount();
        if (n == 0 || n > 12) return false;
        int btnCount = 0;
        for (int i = 0; i < n; i++) {
            View c = row.getChildAt(i);
            int id = c.getId();
            if (id == android.R.id.button1
                    || id == android.R.id.button2
                    || id == android.R.id.button3) {
                return false;
            }
            if (PluginDialogStyler.isPluginToggleWidget(c)) {
                return false;
            }
            if (c instanceof Button) {
                btnCount++;
            } else if (c.getVisibility() == View.VISIBLE
                    && (c instanceof TextView
                            || c instanceof ViewGroup
                            || c instanceof ImageView
                            || c instanceof EditText)) {
                return false;
            }
        }
        return btnCount >= 1;
    }

    static void stylePluginHorizontalButtonBar(
            MainActivity a, LinearLayout row, int maxInnerW) {
        PluginDialogStyler.STYLED_BUTTON_ROWS.add(row);
        row.setBackgroundColor(Color.TRANSPARENT);
        row.setMinimumWidth(0);
        row.setWeightSum(-1f);
        row.setPadding(0, a.dp(6), 0, a.dp(2));
        ViewGroup.LayoutParams rawLp = row.getLayoutParams();
        if (rawLp != null) {
            boolean nestedInConstrainedParent =
                    row.getParent() instanceof HorizontalScrollView
                            || row.getParent() instanceof RelativeLayout
                            || (row.getParent() instanceof LinearLayout
                                    && ((LinearLayout) row.getParent()).getOrientation()
                                            == LinearLayout.HORIZONTAL);
            if (!nestedInConstrainedParent) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
            } else if (rawLp.width > maxInnerW) {
                rawLp.width = maxInnerW;
            }
            if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                PluginDialogStyler.applyHorizontalMargins((ViewGroup.MarginLayoutParams) rawLp, 0, 0, 0, 0);
            }
            row.setLayoutParams(rawLp);
        }

        List<Button> buttons = new ArrayList<>();
        for (int i = 0; i < row.getChildCount(); i++) {
            View c = row.getChildAt(i);
            if (c instanceof Button && !PluginDialogStyler.isPluginToggleWidget(c) && c.getVisibility() != View.GONE) {
                buttons.add((Button) c);
            } else if (!PluginDialogStyler.isPluginToggleWidget(c) && !(c instanceof Button)) {
                // Collapse fixed-width spacers that push trailing buttons off screen
                ViewGroup.LayoutParams slp = c.getLayoutParams();
                if (slp instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams lslp = (LinearLayout.LayoutParams) slp;
                    lslp.width = 0;
                    lslp.weight = 0f;
                    PluginDialogStyler.applyHorizontalMargins(lslp, 0, 0, 0, 0);
                    c.setLayoutParams(lslp);
                    c.setVisibility(View.GONE);
                }
            }
        }

        int btnH = a.dp(a.isTvDevice() ? 40 : 38);
        if (buttons.size() == 1) {
            Button only = buttons.get(0);
            row.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            only.setMinWidth(0);
            only.setMinimumWidth(0);
            only.setMaxWidth(maxInnerW);
            only.setMinHeight(a.dp(36));
            only.setMinimumHeight(a.dp(36));
            if (only.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) only.getLayoutParams();
                blp.width = ViewGroup.LayoutParams.WRAP_CONTENT;
                blp.height = a.dp(36);
                blp.weight = 0f;
                PluginDialogStyler.applyHorizontalMargins(blp, 0, 0, 0, 0);
                only.setLayoutParams(blp);
            }
            only.setPadding(a.dp(18), 0, a.dp(18), 0);
            PluginDialogStyler.applyIosActionCapsuleStyle(a, only, false);
        } else if (buttons.size() > 4) {
            // Too many buttons for a single horizontal row on TV: stack cleanly vertically!
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(Gravity.CENTER_HORIZONTAL);
            int vGap = a.dp(6);
            for (int i = 0; i < buttons.size(); i++) {
                Button b = buttons.get(i);
                b.setMinWidth(0);
                b.setMinimumWidth(0);
                b.setMaxWidth(maxInnerW);
                b.setMinHeight(btnH);
                b.setMinimumHeight(btnH);
                if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    blp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                    blp.height = btnH;
                    blp.weight = 0f;
                    PluginDialogStyler.applyHorizontalMargins(blp, 0, 0, 0, i < buttons.size() - 1 ? vGap : 0);
                    b.setLayoutParams(blp);
                }
                b.setPadding(a.dp(12), 0, a.dp(12), 0);
                PluginDialogStyler.applyIosActionCapsuleStyle(a, b, i == 0 && !isCancelLabel(PluginDialogStyler.textOf(b)));
            }
        } else if (buttons.size() > 1) {
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setWeightSum((float) buttons.size());
            int gap = a.dp(a.isTvDevice() ? 10 : 8);
            for (int i = 0; i < buttons.size(); i++) {
                Button b = buttons.get(i);
                b.setMinWidth(0);
                b.setMinimumWidth(0);
                b.setMaxWidth(maxInnerW);
                b.setMinHeight(btnH);
                b.setMinimumHeight(btnH);
                if (b.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) b.getLayoutParams();
                    blp.width = 0;
                    blp.height = btnH;
                    blp.weight = 1f;
                    PluginDialogStyler.applyHorizontalMargins(blp, 0, 0, i < buttons.size() - 1 ? gap : 0, 0);
                    b.setLayoutParams(blp);
                }
                b.setPadding(a.dp(10), 0, a.dp(10), 0);
                PluginDialogStyler.applyIosActionCapsuleStyle(a, b, i == 0 && !isCancelLabel(PluginDialogStyler.textOf(b)));
            }
        }
    }

    static boolean isCancelLabel(String text) {
        return text.contains("取消") || text.contains("关闭") || text.contains("返回");
    }

    static void styleSpiderDriveRow(MainActivity a, LinearLayout row) {
        TextView accountBtn = null;
        TextView statusBtn = null;
        for (int i = 0; i < row.getChildCount(); i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) {
                if (!(child instanceof ImageView)) {
                    child.setVisibility(View.GONE);
                    ViewGroup.LayoutParams slp = child.getLayoutParams();
                    if (slp instanceof LinearLayout.LayoutParams) {
                        LinearLayout.LayoutParams lslp = (LinearLayout.LayoutParams) slp;
                        lslp.width = 0;
                        lslp.weight = 0f;
                        child.setLayoutParams(lslp);
                    }
                }
                continue;
            }
            String label = PluginDialogStyler.textOf((TextView) child);
            if (PluginDialogStyler.isDriveStatusToggleLabel(label) || PluginDialogStyler.isDriveLoginBadgeLabel(label)) {
                if (statusBtn == null) statusBtn = (TextView) child;
            } else if (PluginDialogStyler.detectDriveKeyFromLabel(label) != null || accountBtn == null) {
                accountBtn = (TextView) child;
            }
        }
        if (accountBtn == null) return;
        String accountLabel = PluginDialogStyler.textOf(accountBtn);
        String statusLabel = statusBtn == null ? "" : PluginDialogStyler.textOf(statusBtn);
        AccountPanel.recordObservedSpiderRow(a, accountLabel, statusLabel);

        boolean loggedIn =
                accountLabel.contains("已登录")
                        || accountLabel.contains("已绑定")
                        || accountLabel.contains("已配置")
                        || statusLabel.contains("已登录")
                        || statusLabel.contains("已绑定")
                        || statusLabel.contains("已配置");
        boolean enabled = statusLabel.contains("启用中") || statusLabel.contains("已启用");
        boolean rowClickableOnly =
                a.isTvDevice()
                        && (row.hasOnClickListeners() || row.isClickable())
                        && !accountBtn.hasOnClickListeners()
                        && (statusBtn == null || !statusBtn.hasOnClickListeners());

        boolean firstPass = PluginDialogStyler.STYLED_DRIVE_ROWS.add(row);
        String rowStateKey =
                (rowClickableOnly ? "rowfocus:" : "row:") + accountLabel + "|" + statusLabel;
        Drawable existingRowBg = row.getBackground();
        if (!PluginDialogStyler.hasAppliedKey(existingRowBg, rowStateKey)) {
            if (rowClickableOnly) {
                row.setBackground(
                        PluginDialogStyler.buildStatefulPill(
                                a,
                                rowStateKey,
                                a.dp(16),
                                loggedIn ? 0xcc202d26 : 0xc4262832,
                                loggedIn ? 0x60FFFFFF : 0x26ffffff,
                                0.8f,
                                loggedIn ? 0xe0283d32 : 0xe0353a4a,
                                0xffffffff));
            } else {
                // Match iOS _buildDriveTile obsidian-slate gradient (#2E2E36 -> #1E1E24)
                PluginDialogStyler.StyledSpiderButtonBg rowCard =
                        new PluginDialogStyler.StyledSpiderButtonBg(
                                rowStateKey,
                                GradientDrawable.Orientation.TOP_BOTTOM,
                                new int[] {0xc42e2e36, 0xc41e1e24});
                rowCard.setCornerRadius(a.dp(16));
                rowCard.setStroke(
                        Math.max(1, a.dp(0.8f)),
                        (loggedIn && enabled) ? 0x7AFFFFFF : (loggedIn ? 0x48FFFFFF : 0x24ffffff));
                row.setBackground(rowCard);
            }
        }

        if (firstPass) {
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumWidth(0);
            row.setWeightSum(-1f);
            boolean tv = a.isTvDevice();
            row.setPadding(a.dp(12), a.dp(8), a.dp(10), a.dp(8));

            ViewGroup.LayoutParams rawLp = row.getLayoutParams();
            if (rawLp != null) {
                rawLp.width = ViewGroup.LayoutParams.MATCH_PARENT;
                if (rawLp instanceof ViewGroup.MarginLayoutParams) {
                    PluginDialogStyler.applyHorizontalMargins((ViewGroup.MarginLayoutParams) rawLp, 0, 0, 0, a.dp(9));
                }
                row.setLayoutParams(rawLp);
            }

            accountBtn.setMinWidth(0);
            accountBtn.setMinimumWidth(0);
            accountBtn.setMinHeight(0);
            accountBtn.setMinimumHeight(0);
            if (Math.abs(accountBtn.getTranslationX()) > a.dp(4)) accountBtn.setTranslationX(0f);
            if (accountBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams leftLp =
                        (LinearLayout.LayoutParams) accountBtn.getLayoutParams();
                leftLp.width = 0;
                leftLp.weight = 1f;
                leftLp.height = a.dp(tv ? 42 : 38);
                PluginDialogStyler.applyHorizontalMargins(leftLp, 0, 0, statusBtn != null ? a.dp(10) : 0, 0);
                accountBtn.setLayoutParams(leftLp);
            }
            accountBtn.setPadding(a.dp(12), 0, a.dp(10), 0);

            if (statusBtn != null) {
                statusBtn.setMinWidth(0);
                statusBtn.setMinimumWidth(0);
                statusBtn.setMinHeight(0);
                statusBtn.setMinimumHeight(0);
                if (Math.abs(statusBtn.getTranslationX()) > a.dp(4)) statusBtn.setTranslationX(0f);
                if (statusBtn.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                    LinearLayout.LayoutParams rightLp =
                            (LinearLayout.LayoutParams) statusBtn.getLayoutParams();
                    rightLp.width = a.dp(tv ? 88 : 74);
                    rightLp.weight = 0f;
                    rightLp.height = a.dp(tv ? 34 : 32);
                    PluginDialogStyler.applyHorizontalMargins(rightLp, 0, 0, 0, 0);
                    statusBtn.setLayoutParams(rightLp);
                }
                statusBtn.setPadding(a.dp(8), 0, a.dp(8), 0);
            }

            if (tv) {
                if (rowClickableOnly) {
                    row.setFocusable(true);
                    row.setFocusableInTouchMode(false);
                    row.setClickable(true);
                    row.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                } else {
                    if (accountBtn.hasOnClickListeners()
                            || accountBtn.isClickable()
                            || accountBtn instanceof Button) {
                        accountBtn.setFocusable(true);
                        accountBtn.setFocusableInTouchMode(false);
                    }
                    if (statusBtn != null) {
                        if (statusBtn.hasOnClickListeners()
                                || statusBtn.isClickable()
                                || statusBtn instanceof Button) {
                            statusBtn.setFocusable(true);
                            statusBtn.setFocusableInTouchMode(false);
                            if (!accountBtn.hasOnClickListeners()
                                    && PluginDialogStyler.isDriveLoginBadgeLabel(statusLabel)) {
                                final TextView targetStatus = statusBtn;
                                accountBtn.setClickable(true);
                                accountBtn.setFocusable(true);
                                accountBtn.setFocusableInTouchMode(false);
                                accountBtn.setOnClickListener(v -> targetStatus.performClick());
                            }
                        }
                    }
                }
            }
        }

        if (rowClickableOnly) {
            PluginDialogStyler.applySpiderDriveAccountButton(a, accountBtn, false);
        } else {
            PluginDialogStyler.applySpiderDriveAccountButton(a, accountBtn, true);
        }
        if (statusBtn != null) PluginDialogStyler.applySpiderDriveStatusPill(a, statusBtn);
    }

}
