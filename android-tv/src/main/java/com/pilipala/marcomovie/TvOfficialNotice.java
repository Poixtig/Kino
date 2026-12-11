package com.pilipala.marcomovie;

import android.content.Context;
import android.widget.LinearLayout;

/**
 * Disabled legacy author/donate/post-update notice stub.
 * All original author info, contact dialogs, donate banners, and post-update popups are removed.
 */
final class TvOfficialNotice {
    static final String KEY_FIRST_LAUNCH_NOTICE_SEEN_V1 = "tv_official_notice_seen_v1";
    static final String KEY_NOTICE_SEEN_VERSION_CODE = "tv_official_notice_seen_version_code";

    private TvOfficialNotice() {}

    static final class Controller {
        private Controller() {}

        static boolean shouldShowOnLaunch(OnboardingScreen.Store store, int installedVersionCode) {
            return false;
        }

        static void markSeen(OnboardingScreen.Store store, int installedVersionCode) {}

        static void resetForTest(OnboardingScreen.Store store) {}
    }

    static boolean shouldShowOnLaunch(Context context) {
        return false;
    }

    static void markSeen(Context context) {}

    static AppDialog showFirstLaunchDialog(final MainActivity a) {
        return null;
    }

    static AppDialog showContactAndGroupDialog(final MainActivity a) {
        return null;
    }

    static LinearLayout buildInlineDonateCard(
            final MainActivity a, String containerTag, String qrTag) {
        return new LinearLayout(a);
    }
}
