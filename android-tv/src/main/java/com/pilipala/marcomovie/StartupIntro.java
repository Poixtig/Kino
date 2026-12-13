package com.pilipala.marcomovie;

import android.widget.FrameLayout;

/** Disabled in-app brand splash shell kept minimal for host & device probe compatibility. */
final class StartupIntro extends FrameLayout {
    private final MainActivity host;

    static void show(MainActivity host) {
        // In-app brand splash disabled per Kino minimal TV UI specification.
    }

    private StartupIntro(MainActivity host) {
        super(host);
        this.host = host;
    }

    void stopMotion() {}

    void cancel() {
        if (getParent() instanceof FrameLayout) ((FrameLayout) getParent()).removeView(this);
        if (host != null && host.startupIntro == this) host.startupIntro = null;
    }
}
