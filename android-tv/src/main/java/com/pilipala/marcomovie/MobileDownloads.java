package com.pilipala.marcomovie;

import android.view.ViewGroup;
import java.util.List;

/** Pure Android TV build no-op stub for mobile-only offline downloads UI. */
final class MobileDownloads {
    static void pick(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            String currentName) {}

    static void enqueue(
            MainActivity a,
            Cms.Site site,
            Cms.Video video,
            Cms.Line line,
            List<Cms.Episode> episodes) {}

    static void render(MainActivity a, ViewGroup container) {}
}
