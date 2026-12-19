package com.pilipala.marcomovie;

/** Three discrete Up or Down taps in one second; holding a key or switching direction resets. */
final class HomeKeyTracker {
    private static final int DIR_NONE = 0;
    private static final int DIR_UP = 1;
    private static final int DIR_DOWN = -1;

    int dir;
    int taps;
    long first;

    boolean up(long time, int repeat) {
        return tap(DIR_UP, time, repeat);
    }

    boolean down(long time, int repeat) {
        return tap(DIR_DOWN, time, repeat);
    }

    private boolean tap(int direction, long time, int repeat) {
        if (repeat != 0) {
            reset();
            return false;
        }
        if (dir != direction || taps == 0 || time < first || time - first > 1000) {
            dir = direction;
            first = time;
            taps = 1;
            return false;
        }
        if (++taps == 3) {
            reset();
            return true;
        }
        return false;
    }

    void reset() {
        dir = DIR_NONE;
        taps = 0;
        first = 0;
    }
}
