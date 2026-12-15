package com.pilipala.marcomovie;

/** Browse position is independent of the last episode actually played. */
final class EpisodeSelection {
    static final int SMALL_PAGE_THRESHOLD = 100;
    static final int SMALL_PAGE_SIZE = 10;
    static final int LARGE_PAGE_SIZE = 20;

    String line = "";
    int page;
    boolean selected;

    void select(String name, int group, int count) {
        line = name;
        page = boundPage(group, count);
        selected = true;
    }

    /** <= 100 episodes: 10 per page; > 100 episodes: 20 per page. */
    static int pageSizeFor(int count) {
        return count > SMALL_PAGE_THRESHOLD ? LARGE_PAGE_SIZE : SMALL_PAGE_SIZE;
    }

    static int pageCountFor(int count) {
        if (count <= 0) return 0;
        int size = pageSizeFor(count);
        return (count + size - 1) / size;
    }

    static int boundPage(int page, int count) {
        int size = pageSizeFor(count);
        return Math.max(0, Math.min(page, Math.max(0, (count - 1) / size)));
    }

    static int pageFor(int originalIndex, int count, boolean descending) {
        int index = Math.max(0, Math.min(originalIndex, Math.max(0, count - 1)));
        return (descending ? Math.max(0, count - 1 - index) : index) / pageSizeFor(count);
    }
}
