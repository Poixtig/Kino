package com.pilipala.marcomovie;

import android.view.View;

/**
 * Pure Android TV build no-op stub for touch-only player gesture handler.
 * All TV playback navigation is handled via 4-key D-Pad controls.
 */
final class TouchPlayerGesture {
    static TouchPlayerGesture attach(MainActivity a, View target) {
        return null;
    }

    void cancelActiveGesture() {}

    void showBriefNotice(String message) {}

    void onScreenLockRequested() {}

    void onDialogOpened() {}

    void onEpisodeSwitch() {}

    void onManualSpeedChanged() {}

    void syncRuntimeState() {}

    void updateSafeTop(int top) {}
}
