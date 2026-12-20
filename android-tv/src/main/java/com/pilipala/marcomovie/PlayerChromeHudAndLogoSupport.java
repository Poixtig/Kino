package com.pilipala.marcomovie;

import com.pilipala.marcomovie.hud.StartSpecBanner;

import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Artistic title/logo binding, spec badge pill rendering, persistent corner logo lifecycle, and
 * wall-clock / sleep-timer HUD synchronization extracted from {@link PlayerChrome}.
 */
final class PlayerChromeHudAndLogoSupport {
    private PlayerChromeHudAndLogoSupport() {}

    static String formatCardTitle(PlayerChrome c, Cms.Video video, Cms.Episode episode) {
        String base = video != null && video.title != null ? video.title.trim() : "";
        String ep = episode != null && episode.name != null ? episode.name.trim() : "";
        boolean multi =
                c.a.activeLine != null
                        && c.a.activeLine.episodes != null
                        && c.a.activeLine.episodes.size() > 1;
        if (!ep.isEmpty() && !ep.equalsIgnoreCase(base)) {
            if (multi
                    || (!"正片".equals(ep)
                            && !"HD".equalsIgnoreCase(ep)
                            && !"4K".equalsIgnoreCase(ep)
                            && !"1080P".equalsIgnoreCase(ep)
                            && !"超清".equals(ep))) {
                return base.isEmpty() ? ep : base + " · " + ep;
            }
        }
        return base.isEmpty() ? ep : base;
    }

    static String formatEpisodeTagOnly(PlayerChrome c, Cms.Video video, Cms.Episode episode) {
        String base = video != null && video.title != null ? video.title.trim() : "";
        String ep = episode != null && episode.name != null ? episode.name.trim() : "";
        if (ep.isEmpty() || ep.equalsIgnoreCase(base)) return "";
        boolean multi =
                c.a.activeLine != null
                        && c.a.activeLine.episodes != null
                        && c.a.activeLine.episodes.size() > 1;
        if (!multi && KinoPlayerChromeSupport.isGenericEpisodeLabel(ep)) return "";
        return ep;
    }

    static void bindPlaybackArtisticTitle(PlayerChrome c, Cms.Video video, Cms.Episode episode) {
        final MainActivity a = c.a;
        final int serial = ++c.hudLogoSerial;
        TvArtisticTitleView target = c.persistentTitleLogo;
        String base = video != null && video.title != null ? video.title.trim() : "";
        String epTag = formatEpisodeTagOnly(c, video, episode);
        String rawDisplayTitle = PlayerChrome.decodeDisplayEntities(!base.isEmpty() ? base : epTag);
        String cleanedDisplayTitle =
                !c.isLiveStream
                        ? TvTitleNormalizer.cleanDisplayTitle(rawDisplayTitle)
                        : rawDisplayTitle;
        String displayTitle =
                cleanedDisplayTitle != null && !cleanedDisplayTitle.trim().isEmpty()
                        ? cleanedDisplayTitle.trim()
                        : rawDisplayTitle;
        epTag = PlayerChrome.decodeDisplayEntities(epTag);
        String cleanedEp =
                !c.isLiveStream ? TvTitleNormalizer.cleanDisplayTitle(epTag) : epTag;
        if (c.modernEpisodeLabel != null) {
            boolean duplicateMovieName =
                    !c.isLiveStream
                            && cleanedEp != null
                            && cleanedEp.trim().equalsIgnoreCase(displayTitle);
            boolean showEp =
                    !epTag.isEmpty()
                            && !epTag.equalsIgnoreCase(displayTitle)
                            && !epTag.equalsIgnoreCase(rawDisplayTitle)
                            && !duplicateMovieName;
            c.modernEpisodeLabel.setSingleLine(true);
            c.modernEpisodeLabel.setEllipsize(TextUtils.TruncateAt.END);
            c.modernEpisodeLabel.setText(showEp ? epTag : "");
            c.modernEpisodeLabel.setVisibility(showEp ? View.VISIBLE : View.GONE);
        }
        if (target == null) return;
        String yearStr = video != null && video.year != null ? video.year : "";
        String cleanYear = TvArtisticTitleView.extractFourDigitYear(yearStr);
        String cleanTitle = ImmersivePoster.normalizeTitleForBackdrop(displayTitle);
        String cachedLogo =
                (!c.isLiveStream && !cleanTitle.isEmpty())
                        ? ImmersivePoster.peekResolvedLogoUrl(a, c.artworkSiteKey, video)
                        : "";
        target.setTitleContent(displayTitle, "", cleanYear, cachedLogo);
        if (!c.isLiveStream && cachedLogo.isEmpty() && !cleanTitle.isEmpty()) {
            final int ticket = a.generation;
            final Cms.Video itemSnap = video;
            final boolean likelySeries =
                    (a.activeLine != null
                                    && a.activeLine.episodes != null
                                    && a.activeLine.episodes.size() > 1)
                            || (video != null
                                    && video.lines != null
                                    && !video.lines.isEmpty()
                                    && video.lines.get(0) != null
                                    && video.lines.get(0).episodes != null
                                    && video.lines.get(0).episodes.size() > 1);
            TvClearLogoResolver.LOGO_POOL.execute(
                    () -> {
                        String resolved = "";
                        try {
                            resolved =
                                    TvClearLogoResolver.resolveClearLogoSync(
                                            a.getApplicationContext(),
                                            c.artworkSiteKey,
                                            itemSnap,
                                            cleanTitle,
                                            cleanYear,
                                            likelySeries);
                        } catch (Exception ignored) {
                        }
                        if (resolved == null || resolved.isEmpty()) return;
                        final String finalLogo = resolved;
                        a.ui.post(
                                () -> {
                                    if (serial != c.hudLogoSerial
                                            || ticket != a.generation
                                            || a.isFinishing()
                                            || a.playerChrome != c) {
                                        return;
                                    }
                                    target.updateLogoUrl(finalLogo);
                                });
                    });
        }
    }

    static void renderBadgePills(PlayerChrome c, List<String> badges) {
        if (c.badgeRow == null) return;
        MainActivity a = c.a;
        float u = PlayerChrome.modernUnit(a);
        StringBuilder sig = new StringBuilder();
        sig.append(Math.round(u * 100)).append(':').append(c.modernTv ? '0' : '1').append(':');
        for (int i = 0; i < badges.size(); i++) {
            if (i > 0) sig.append('|');
            sig.append(badges.get(i));
        }
        String nextSig = sig.toString();
        if (nextSig.equals(c.lastBadgeSignature)) return;
        c.lastBadgeSignature = nextSig;
        c.badgeRow.removeAllViews();
        float badgeUnit = u * (c.modernTv ? 0.96f : 1.12f);
        int gapPx = Math.round(u * (c.modernTv ? 9.5f : 12.0f));
        int obsidianH = Math.round(badgeUnit * 22f);
        LinkedHashSet<String> expanded = new LinkedHashSet<>();
        for (int i = 0; i < badges.size(); i++) {
            String label = badges.get(i);
            if (label == null || label.isEmpty()) continue;
            for (String token : KinoObsidianBadges.expandBadgeTokens(label)) {
                if (token != null && !token.isEmpty()) expanded.add(token);
            }
        }
        int addedIdx = 0;
        for (String token : expanded) {
            View badge = KinoObsidianBadges.createBadgeView(a, token, obsidianH);
            if (badge == null) {
                badge = new TvSpecBadgeView(a, token, badgeUnit);
            }
            LinearLayout.LayoutParams lp =
                    new LinearLayout.LayoutParams(
                            -2, badge instanceof ImageView ? obsidianH : -2);
            if (addedIdx > 0) lp.leftMargin = gapPx;
            c.badgeRow.addView(badge, lp);
            addedIdx++;
        }
    }

    static void renderMobileInlineSpecBadges(PlayerChrome c, List<StartSpecBanner.Badge> badges) {
        if (c.mobileSpecBadgeRow == null) return;
        MainActivity a = c.a;
        c.mobileSpecBadgeRow.removeAllViews();
        if (badges == null || badges.isEmpty()) {
            c.mobileSpecBadgeRow.setVisibility(View.GONE);
            return;
        }
        boolean solid = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false);
        int limit = Math.min(3, badges.size());
        for (int i = 0; i < limit; i++) {
            StartSpecBanner.Badge b = badges.get(i);
            TextView pill = a.text(b.label, 10.5f, b.textArgb);
            pill.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
            pill.setSingleLine(true);
            pill.setIncludeFontPadding(false);
            pill.setGravity(Gravity.CENTER);
            pill.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(2));
            GradientDrawable bg = a.bg(solid ? b.solidFillArgb : b.fillArgb, 5);
            bg.setStroke(Math.max(1, a.dp(1)), b.strokeArgb);
            pill.setBackground(bg);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) lp.leftMargin = a.dp(4);
            c.mobileSpecBadgeRow.addView(pill, lp);
        }
        c.mobileSpecBadgeRow.setVisibility(View.VISIBLE);
    }

    static boolean isEffectivePersistentLogo(PlayerChrome c) {
        if (c.persistentLogoMode == 2) return true;
        if (c.persistentLogoMode == 1) return !c.videoFillsScreen;
        return false;
    }

    static void applyPersistentLogoSettings(PlayerChrome c) {
        if (c.persistentTitleLogo == null) return;
        MainActivity a = c.a;
        boolean wasEnabled = c.persistentLogoEnabled;
        c.persistentLogoMode = PlayerChrome.resolvePersistentLogoMode(a.prefs);
        int position =
                PlayerChrome.logoOption(
                        a.prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_POSITION, 0), 0);
        int size =
                PlayerChrome.logoOption(
                        a.prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_SIZE, 1), 1);
        float density = Math.max(1f, a.getResources().getDisplayMetrics().density);
        KinoPlayerChromeSupport.ArtisticTitleBarLayout barLayout =
                KinoPlayerChromeSupport.computeArtisticTitleBarLayout(
                        c.lastVideoScreenW,
                        c.lastVideoScreenH,
                        c.lastVideoRenderedW,
                        c.lastVideoRenderedH,
                        size,
                        density);
        if (c.lastVideoScreenW > 0 && c.lastVideoScreenH > 0) {
            c.videoFillsScreen = !barLayout.getHasUsableBar();
        }
        c.persistentLogoEnabled = isEffectivePersistentLogo(c);
        c.persistentTitleLogo.setMaxLogoBoundsPx(
                barLayout.getMaxLogoWidthPx(), barLayout.getMaxLogoHeightPx());
        c.persistentTitleLogo.setMaxTextWidthPx(barLayout.getMaxTextWidthPx());
        c.persistentTitleLogo.setMaxTextHeightPx(barLayout.getMaxTextHeightPx());
        FrameLayout.LayoutParams params =
                new FrameLayout.LayoutParams(-2, -2, PlayerChrome.logoGravity(position));
        int mx = barLayout.getMarginHorizontalPx();
        int my = barLayout.getMarginVerticalPx();
        params.setMargins(mx, my, mx, my);
        c.persistentTitleLogo.setLayoutParams(params);
        if (c.persistentLogoEnabled != wasEnabled) c.cornerEligible = false;
        syncPersistentLogoVisibility(c);
    }

    static void fadeCornerTitle(PlayerChrome c) {
        MainActivity a = c.a;
        if (a == null || a.playerChrome != c || c.persistentTitleLogo == null) return;
        if (!c.cornerEligible || isEffectivePersistentLogo(c)) return;
        if (a.reduced) {
            c.persistentTitleLogo.setVisibility(View.GONE);
        } else {
            c.persistentTitleLogo
                    .animate()
                    .alpha(0f)
                    .setDuration(250)
                    .withEndAction(
                            () -> {
                                if (c.persistentTitleLogo != null
                                        && !isEffectivePersistentLogo(c)) {
                                    c.persistentTitleLogo.setVisibility(View.GONE);
                                }
                            })
                    .start();
        }
    }

    static void syncPersistentLogoVisibility(PlayerChrome c) {
        if (c.persistentTitleLogo == null) return;
        MainActivity a = c.a;
        if (a.controlsVisible && a.playerChrome == c) c.manualHudShown = true;
        boolean effectivePersist = isEffectivePersistentLogo(c);
        c.persistentLogoEnabled = effectivePersist;
        boolean eligible =
                effectivePersist
                        && !a.controlsVisible
                        && a.prepared
                        && !c.quietStartup
                        && !a.miniMode
                        && (android.os.Build.VERSION.SDK_INT < 24
                                || !a.isInPictureInPictureMode());
        if (eligible == c.cornerEligible) {
            if (!eligible && c.persistentTitleLogo.getVisibility() != View.GONE) {
                c.persistentTitleLogo.removeCallbacks(c.fadeCorner);
                c.persistentTitleLogo.animate().cancel();
                c.persistentTitleLogo.setVisibility(View.GONE);
            } else if (eligible
                    && (c.persistentTitleLogo.getVisibility() != View.VISIBLE
                            || c.persistentTitleLogo.getAlpha() < 0.99f)) {
                c.persistentTitleLogo.removeCallbacks(c.fadeCorner);
                c.persistentTitleLogo.animate().cancel();
                c.persistentTitleLogo.setVisibility(View.VISIBLE);
                c.persistentTitleLogo.setAlpha(1f);
            }
            return;
        }
        c.cornerEligible = eligible;
        c.persistentTitleLogo.removeCallbacks(c.fadeCorner);
        c.persistentTitleLogo.animate().cancel();
        c.persistentTitleLogo.setVisibility(eligible ? View.VISIBLE : View.GONE);
        if (!eligible) return;
        c.persistentTitleLogo.setAlpha(a.reduced ? 1f : 0f);
        if (!a.reduced) c.persistentTitleLogo.animate().alpha(1f).setDuration(250).start();
    }

    static void syncClockViews(PlayerChrome c) {
        syncPersistentLogoVisibility(c);
        MainActivity a = c.a;
        String now = c.formatWallTime();
        boolean timeChanged = !now.equals(c.lastWallClock);
        if (timeChanged) {
            c.lastWallClock = now;
        }
        if (a.isTvDevice()) {
            boolean hudEnabled = a.prefs.getBoolean(Prefs.TV_PLAYER_TOP_RIGHT_HUD, true);
            boolean showHud =
                    PlayerChrome.shouldShowTvTopRightHud(
                            true, hudEnabled, a.miniMode, a.controlsVisible);
            boolean suppressLiveHud =
                    PlayerChrome.shouldSuppressLiveHudRedraws(
                            true, c.hdrSurfaceActive, a.controlsVisible);
            if (c.tvTopRightHud != null) {
                int targetVis = showHud ? View.VISIBLE : View.GONE;
                boolean wasHudHidden = c.tvTopRightHud.getVisibility() != View.VISIBLE;
                if (c.tvTopRightHud.getVisibility() != targetVis) {
                    c.tvTopRightHud.setVisibility(targetVis);
                }
                if (showHud) {
                    boolean isTopMost =
                            a.playbackLayer != null
                                    && a.playbackLayer.getChildCount() > 0
                                    && a.playbackLayer.getChildAt(
                                                    a.playbackLayer.getChildCount() - 1)
                                            == c.tvTopRightHud;
                    if (PlayerChrome.shouldBringTopRightHudToFront(
                            showHud, wasHudHidden, suppressLiveHud, isTopMost)) {
                        c.tvTopRightHud.bringToFront();
                    }
                    boolean needsInitialProgress =
                            wasHudHidden
                                    || (c.hudProgressView != null
                                            && c.hudProgressView.length() == 0);
                    if (a.player != null && a.prepared && needsInitialProgress) {
                        int rawPos = a.player.getCurrentPosition();
                        int displayPos =
                                a.playbackControls != null
                                        ? a.playbackControls.displayPosition(rawPos)
                                        : rawPos;
                        c.updatePlaybackHud(displayPos, a.player.getDuration(), c.isLiveStream);
                    }
                }
            }
            if (showHud
                    && c.persistentClock != null
                    && PlayerChrome.shouldRefreshHudText(
                            c.lastPersistentClockText, now, c.persistentClock.length() > 0)) {
                c.lastPersistentClockText = now;
                c.persistentClock.setText(c.styledWallTime(now));
            }
            if (showHud && !suppressLiveHud) {
                syncSleepHudPill(c, android.os.SystemClock.elapsedRealtime());
            }
            if (c.wallClock != null) {
                if (a.controlsVisible && hudEnabled) {
                    if (!now.equals(c.lastWallClockText) || c.wallClock.getText().length() == 0) {
                        c.lastWallClockText = now;
                        c.wallClock.setText(c.styledWallTime(now));
                    }
                    if (c.wallClock.getVisibility() != View.VISIBLE) {
                        c.wallClock.setVisibility(View.VISIBLE);
                    }
                } else if (c.wallClock.getVisibility() != View.GONE) {
                    c.wallClock.setVisibility(View.GONE);
                }
            }
            return;
        }
        boolean alwaysShow =
                !a.miniMode && a.prefs.getBoolean(Prefs.PLAYER_ALWAYS_SHOW_CLOCK, false);
        if (c.persistentClock != null) {
            if (timeChanged || c.persistentClock.getText().length() == 0) {
                c.persistentClock.setText(c.styledWallTime(now));
            }
            c.persistentClock.setVisibility(alwaysShow ? View.VISIBLE : View.GONE);
        }
        if (c.wallClock != null) {
            if (timeChanged) {
                c.wallClock.setText(c.styledWallTime(now));
            }
            c.wallClock.setVisibility(alwaysShow ? View.GONE : View.VISIBLE);
        }
    }

    static void syncSleepHudPill(PlayerChrome c, long elapsedMs) {
        if (c.sleepHudPill == null) return;
        String label = PlaybackControls.SESSION_SLEEP_TIMER.formatLivePillLabel(elapsedMs);
        if (label.isEmpty()) {
            c.lastSleepHudText = "";
            if (c.sleepHudPill.getVisibility() != View.GONE) {
                c.sleepHudPill.setVisibility(View.GONE);
            }
            return;
        }
        if (!label.equals(c.lastSleepHudText)) {
            c.lastSleepHudText = label;
            c.sleepHudPill.setText(label);
        }
        if (c.sleepHudPill.getVisibility() != View.VISIBLE) {
            c.sleepHudPill.setVisibility(View.VISIBLE);
        }
    }
}
