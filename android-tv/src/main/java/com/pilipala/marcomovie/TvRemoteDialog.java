package com.pilipala.marcomovie;

import android.app.Dialog;
import android.view.KeyEvent;

/** Includes modal windows in the TV remote's three-Back gesture. */
class TvRemoteDialog extends Dialog {
    private final MainActivity host;

    TvRemoteDialog(MainActivity host) {
        super(host);
        this.host = host;
    }

    @Override
    protected void onStart() {
        super.onStart();
        TvGlassTier.frostWindow(host, getWindow());
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (host.handleQuickExit(event)) return true;
        if (event != null
                && host.isTvDevice()
                && event.getAction() == KeyEvent.ACTION_DOWN
                && event.getRepeatCount() == 0) {
            int code = event.getKeyCode();
            if (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER) {
                TvFocusSound.onConfirmKey(host);
            } else if (code == KeyEvent.KEYCODE_BACK) {
                TvFocusSound.onBackKey(host);
            } else if (FocusMotion.isDpadDirectionKey(code)) {
                android.view.View beforeFocus = getCurrentFocus();
                android.view.View scrollAncestor =
                        beforeFocus != null
                                        && FocusMotion.isBoundaryFeedbackEligible(host, beforeFocus)
                                ? FocusMotion.findScrollableAncestor(beforeFocus)
                                : null;
                int prevX = scrollAncestor != null ? scrollAncestor.getScrollX() : 0;
                int prevY = scrollAncestor != null ? scrollAncestor.getScrollY() : 0;
                boolean handled = super.dispatchKeyEvent(event);
                if (beforeFocus != null && getCurrentFocus() == beforeFocus) {
                    boolean scrolled =
                            scrollAncestor != null
                                    && (scrollAncestor.getScrollX() != prevX
                                            || scrollAncestor.getScrollY() != prevY);
                    if (!scrolled) {
                        FocusMotion.nudgeBoundary(host, beforeFocus, code);
                    }
                }
                return handled;
            }
        }
        return super.dispatchKeyEvent(event);
    }
}
