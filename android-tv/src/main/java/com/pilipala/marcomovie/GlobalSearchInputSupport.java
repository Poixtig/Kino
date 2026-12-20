package com.pilipala.marcomovie;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;

/**
 * Search EditText (with guarded IME InputConnectionWrapper and DPAD key routing) and keyboard
 * exact/fuzzy match-mode toggle extracted from {@link GlobalSearchScreen}.
 */
final class GlobalSearchInputSupport {
    private GlobalSearchInputSupport() {}

    static EditText createSearchEditText(final GlobalSearchScreen g, final boolean tvStyle) {
        final MainActivity a = g.a;
        EditText field =
                new EditText(a, null, 0) {
                    @Override
                    public InputConnection onCreateInputConnection(EditorInfo info) {
                        InputConnection base = super.onCreateInputConnection(info);
                        if (base == null) return null;
                        final EditText owner = this;
                        return new InputConnectionWrapper(base, false) {
                            private boolean edit(GlobalSearchScreen.ImeEdit change) {
                                if (!g.current() || !g.imeActive || g.input != owner) return false;
                                g.imeConnectionDepth++;
                                try {
                                    return change.run();
                                } finally {
                                    g.imeConnectionDepth--;
                                    g.captureImeUpdate();
                                }
                            }

                            @Override
                            public boolean setComposingText(CharSequence text, int cursor) {
                                return edit(() -> super.setComposingText(text, cursor));
                            }

                            @Override
                            public boolean setComposingRegion(int start, int end) {
                                return edit(() -> super.setComposingRegion(start, end));
                            }

                            @Override
                            public boolean commitText(CharSequence text, int cursor) {
                                return edit(() -> super.commitText(text, cursor));
                            }

                            @Override
                            public boolean finishComposingText() {
                                return edit(() -> super.finishComposingText());
                            }

                            @Override
                            public boolean setSelection(int start, int end) {
                                return edit(() -> super.setSelection(start, end));
                            }

                            @Override
                            public boolean deleteSurroundingText(int before, int after) {
                                return edit(() -> super.deleteSurroundingText(before, after));
                            }
                        };
                    }

                    @Override
                    public boolean onKeyPreIme(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_BACK && g.imeActive) {
                            if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                                g.finishSystemIme(false);
                                g.hideSystemIme();
                                setCursorVisible(false);
                                setShowSoftInputOnFocus(false);
                            }
                            return true;
                        }
                        return super.onKeyPreIme(keyCode, event);
                    }

                    @Override
                    public boolean onKeyDown(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                && !g.imeActive
                                && g.tvLeftSuggestionScroll != null
                                && g.tvLeftSuggestionScroll.isShown()
                                && g.tvLeftSuggestions != null
                                && g.tvLeftSuggestions.getChildCount() > 0
                                && g.tvLeftSuggestions.getChildAt(0).requestFocus()) {
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            if (event.getRepeatCount() == 0) {
                                performClick();
                            }
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!g.imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyDown(keyCode, event);
                    }

                    @Override
                    public boolean onKeyUp(int keyCode, KeyEvent event) {
                        if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER
                                || keyCode == KeyEvent.KEYCODE_ENTER
                                || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
                            return true;
                        }
                        if (keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                                || keyCode == KeyEvent.KEYCODE_DPAD_UP
                                || (!g.imeActive
                                        && (keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                                                || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT))) {
                            return false;
                        }
                        return super.onKeyUp(keyCode, event);
                    }
                };
        field.setTextSize(tvStyle ? 14.5f : 18);
        field.setTextColor(GlobalSearchScreen.TEXT_PRIMARY);
        field.setHintTextColor(GlobalSearchScreen.TEXT_MUTED);
        field.setHint(tvStyle ? "输入片名 · 双击输入法" : "输入片名…（双击调出输入法）");
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setIncludeFontPadding(false);
        field.setTag("primary");
        field.setContentDescription("搜索内容");
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        field.setShowSoftInputOnFocus(false);
        field.setCursorVisible(false);
        field.setEllipsize(tvStyle ? TextUtils.TruncateAt.END : TextUtils.TruncateAt.START);
        field.setPadding(
                tvStyle ? a.dp(2) : a.dp(12),
                tvStyle ? 0 : a.dp(6),
                tvStyle ? a.dp(2) : a.dp(10),
                tvStyle ? 0 : a.dp(6));
        field.setBackground(tvStyle ? null : a.bg(0xff29292e, 10));
        UiCompat.setDefaultFocusHighlightEnabled(field, false);
        field.setFocusable(true);
        field.setFocusableInTouchMode(true);
        field.setClickable(true);
        final int capsuleFocusStrokePx = Math.max(2, a.dp(1.8f));
        if (tvStyle && g.tvInputCapsule != null) {
            g.tvInputCapsuleSpring =
                    FocusMotion.bindCustomSpring(
                            a,
                            g.tvInputCapsule,
                            1.022f,
                            p -> {
                                if (g.tvInputCapsuleBg != null) {
                                    g.tvInputCapsuleBg.setColor(
                                            FocusMotion.lerpColor(
                                                    GlobalSearchScreen.BG_FIELD,
                                                    GlobalSearchScreen.BG_FIELD_FOCUS,
                                                    p));
                                    g.tvInputCapsuleBg.setStroke(
                                            p > 0.25f ? capsuleFocusStrokePx : 0,
                                            FocusMotion.lerpColor(
                                                    Color.TRANSPARENT, TvV17Theme.FOCUS, p));
                                }
                                g.tvSearchGlyphFocusProgress = p;
                                if (g.tvSearchGlyph != null) g.tvSearchGlyph.invalidate();
                            });
        }
        field.setOnFocusChangeListener(
                (v, f) -> {
                    if (f) g.lastLeftFocusTag = "primary";
                    if (!f && g.imeActive) {
                        g.finishSystemIme(false);
                        field.setCursorVisible(false);
                        field.setShowSoftInputOnFocus(false);
                        g.hideSystemIme();
                    }
                    if (tvStyle) {
                        if (g.tvInputCapsuleSpring != null) {
                            g.tvInputCapsuleSpring.setFocused(f);
                        } else {
                            if (g.tvInputCapsuleBg != null) {
                                g.tvInputCapsuleBg.setColor(
                                        f
                                                ? GlobalSearchScreen.BG_FIELD_FOCUS
                                                : GlobalSearchScreen.BG_FIELD);
                                g.tvInputCapsuleBg.setStroke(
                                        f ? capsuleFocusStrokePx : 0,
                                        f ? TvV17Theme.FOCUS : Color.TRANSPARENT);
                            }
                            if (g.tvSearchGlyph != null) g.tvSearchGlyph.invalidate();
                        }
                    } else {
                        FocusMotion.style(
                                a,
                                field,
                                f,
                                0xff29292e,
                                0xff35353e,
                                10,
                                MainActivity.WHITE,
                                MainActivity.WHITE,
                                true,
                                1.01f);
                    }
                });
        field.setOnClickListener(v -> g.handleInputClick());
        field.setOnEditorActionListener(
                (v, actionId, event) -> {
                    g.finishSystemIme(true);
                    g.hideSystemIme();
                    g.submit();
                    return true;
                });
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        if (!g.current() || g.syncingInput || g.keyboard == null) return;
                        g.syncSearchInputEllipsize();
                        if (g.imeActive) {
                            if (g.imeConnectionDepth == 0) {
                                if (g.pendingImeRead != null) a.ui.removeCallbacks(g.pendingImeRead);
                                g.pendingImeRead =
                                        () -> {
                                            g.pendingImeRead = null;
                                            g.captureImeUpdate();
                                        };
                                a.ui.post(g.pendingImeRead);
                            }
                            return;
                        } else {
                            g.imeDraft.clear();
                            g.keyboard.set(s == null ? "" : s.toString());
                        }
                        g.updateAfterImeInput();
                    }
                });
        field.setOnKeyListener((v, key, event) -> g.physicalKey(key, event));
        if (tvStyle && Build.VERSION.SDK_INT >= 21) {
            field.setShowSoftInputOnFocus(false);
        }
        return field;
    }

    static Button createKeyboardMatchModeToggle(
            final GlobalSearchScreen g, final LinearLayout row) {
        final MainActivity a = g.a;
        final Button b = new Button(a);
        b.setText(g.exactMatchMode ? "精确搜索" : "模糊搜索");
        b.setTag("search-match-mode");
        b.setContentDescription("切换精确搜索或模糊搜索");
        b.setAllCaps(false);
        b.setGravity(Gravity.CENTER);
        b.setIncludeFontPadding(false);
        b.setStateListAnimator(null);
        b.setOutlineProvider(null);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(0);
        b.setMinimumHeight(0);
        b.setTextSize(11.5f);
        b.setPadding(a.dp(4), 0, a.dp(4), 0);
        final GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(a.dp(7));
        b.setBackground(bg);
        UiCompat.setDefaultFocusHighlightEnabled(b, false);
        b.setFocusable(true);
        b.setFocusableInTouchMode(true);
        b.setOnClickListener(
                v -> {
                    if (!g.current()) return;
                    b.requestFocus();
                    g.setExactMatchMode(!g.exactMatchMode);
                });
        b.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused) g.lastLeftFocusTag = "search-match-mode";
                    if (g.matchModeToggleSpring != null) {
                        g.matchModeToggleSpring.setFocused(focused);
                    }
                });
        b.setOnKeyListener(
                (v, keyCode, event) -> {
                    if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN) {
                            View prev = row.getChildAt(row.indexOfChild(v) - 1);
                            if (prev != null && prev.isFocusable()) prev.requestFocus();
                        }
                        return true;
                    }
                    if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                        if (event.getAction() == KeyEvent.ACTION_DOWN) {
                            g.focusRightFromLeft();
                        }
                        return true;
                    }
                    return g.physicalKey(keyCode, event);
                });
        final int strokePx = Math.max(1, a.dp(1.2f));
        g.matchModeToggleBg = bg;
        g.matchModeToggleSpring =
                FocusMotion.bindCustomSpring(
                        a,
                        b,
                        1.04f,
                        p -> {
                            boolean exact = g.exactMatchMode;
                            int baseFill =
                                    exact ? GlobalSearchScreen.BG_FILTER_SELECTED : 0x1effffff;
                            int baseStroke =
                                    exact ? GlobalSearchScreen.BORDER_FILTER_SELECTED : 0x26ffffff;
                            int baseText = exact ? GlobalSearchScreen.TEXT_PRIMARY : 0xffd5dce8;
                            bg.setColor(FocusMotion.lerpColor(baseFill, TvV17Theme.FOCUS, p));
                            bg.setStroke(
                                    strokePx,
                                    FocusMotion.lerpColor(baseStroke, Color.TRANSPARENT, p));
                            b.setTextColor(
                                    FocusMotion.lerpColor(
                                            baseText, GlobalSearchScreen.TEXT_ON_LIGHT, p));
                            b.setTypeface(
                                    null,
                                    (exact || p > 0.35f) ? Typeface.BOLD : Typeface.NORMAL);
                        });
        return b;
    }
}
