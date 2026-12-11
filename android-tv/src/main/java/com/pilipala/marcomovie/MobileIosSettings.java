package com.pilipala.marcomovie;

import android.view.ViewGroup;

/** Pure Android TV build no-op stub for mobile-only settings shell. */
final class MobileIosSettings {
    static boolean navigateBack(MainActivity a) {
        return false;
    }

    static boolean hasSubPage() {
        return false;
    }

    static void resetToRoot() {}

    static void render(
            MainActivity a, ViewGroup container, Cms.Site currentSite, MobileShell shell) {}

    static void render(
            MainActivity a,
            ViewGroup container,
            Cms.Site currentSite,
            MobileShell shell,
            int slideDirection) {}
}
