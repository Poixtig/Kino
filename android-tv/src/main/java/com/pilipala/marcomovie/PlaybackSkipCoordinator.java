package com.pilipala.marcomovie;

import com.pilipala.marcomovie.hud.PlayerHudPrefs;

import android.view.KeyEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Community skip resolution, seek-based intro learning, intro-skip undo banner, and merged skip
 * control panel extracted from {@link PlaybackControls}.
 */
final class PlaybackSkipCoordinator {
    static final int MAX_INTRO_LEARN_CANDIDATES = 64;
    private static final Map<String, int[]> INTRO_LEARN_CANDIDATES =
            new LinkedHashMap<String, int[]>(32, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, int[]> eldest) {
                    return size() > MAX_INTRO_LEARN_CANDIDATES;
                }
            };

    private PlaybackSkipCoordinator() {}

    static void resolveCommunitySkipIfNeeded(final PlaybackControls c, final int durationMs) {
        final MainActivity a = c.a;
        final Cms.Site site = c.site;
        final Cms.Video video = c.video;
        if (a == null || video == null || a.isLive() || a.isCast()) return;
        if (!TvCommunitySkipClient.isEnabled(a)) return;
        if (PlaybackControls.getVideoIntro(a, site, video) > 0
                && PlaybackControls.getVideoOutro(a, site, video) > 0) return;
        final int epIdx = c.episodeIndex();
        int parsedEp =
                (a.activeEpisode != null && a.activeEpisode.name != null)
                        ? TvSeriesScraper.extractEpisodeNumber(a.activeEpisode.name)
                        : 0;
        if (parsedEp <= 0) parsedEp = epIdx >= 0 ? (epIdx + 1) : 1;
        // Note: TvCommunitySkipClient.resolve() applies SeriesScrapeStore.episodeOffset once.
        final int epNumber = parsedEp;
        final int seq = ++c.communitySkipSerial;
        final MoviePlayer owner = a.player;
        final String title = video.title == null ? "" : video.title;
        final String year = video.year == null ? "" : video.year;
        final int durSec = durationMs > 0 ? (durationMs / 1000) : 0;
        final String siteKey = site != null && site.key != null ? site.key : "";
        final Cms.Episode activeEpSnap = a.activeEpisode;
        final TvCommunitySkipClient.SkipWindow chapterWin =
                owner != null
                        ? TvCommunitySkipClient.resolveFromChapters(owner.getChapters(), durSec)
                        : null;
        c.communitySkipQuerying = true;
        c.communitySkipResolvedDurSec = durSec;
        a.worker.execute(
                () -> {
                    int seasonNum =
                            PlaybackControls.resolveEffectiveSeasonForPlayback(
                                    video, activeEpSnap, title);
                    final TvCommunitySkipClient.SkipWindow win =
                            TvCommunitySkipClient.resolve(
                                    a,
                                    siteKey,
                                    video,
                                    title,
                                    year,
                                    seasonNum,
                                    epNumber,
                                    durSec,
                                    chapterWin);
                    a.ui.post(
                            () -> {
                                if (a.isFinishing()
                                        || a.playbackControls != c
                                        || a.player != owner
                                        || !a.prepared
                                        || seq != c.communitySkipSerial) {
                                    return;
                                }
                                c.communitySkipQuerying = false;
                                c.communitySkipQueryCompleted = true;
                                if (win != null && !win.checkedSources.isEmpty()) {
                                    c.communitySkipCheckedSources = win.checkedSources;
                                }
                                if (win == null || !win.valid()) {
                                    c.communitySkipDurationRejected =
                                            win != null && win.durationRejected;
                                    return;
                                }
                                boolean firstMatchToast = c.communitySkipSource.isEmpty();
                                c.communitySkipDurationRejected = false;
                                c.communitySkipSource = win.source == null ? "" : win.source;
                                c.communitySkipConfidence = win.confidence;
                                c.communitySkipManualOnly = win.isManualPromptOnly();
                                if (win.introEndSec > 5 && win.introEndSec > win.introStartSec + 3) {
                                    c.communityIntroStartSec = Math.max(0, win.introStartSec);
                                    c.communityIntroSec = win.introEndSec;
                                }
                                if (firstMatchToast && !a.miniMode) {
                                    StringBuilder toastMsg =
                                            new StringBuilder("云端跳过已就绪 · ")
                                                    .append(c.communitySkipSource);
                                    if (c.communityIntroSec > 5) {
                                        toastMsg.append(" · 片头 ")
                                                .append(
                                                        TvCommunitySkipClient.formatRange(
                                                                c.communityIntroStartSec,
                                                                c.communityIntroSec));
                                    }
                                    if (c.communitySkipManualOnly) {
                                        toastMsg.append("（轻度偏差，仅手动提示）");
                                    }
                                    a.toast(toastMsg.toString());
                                }
                                if (PlayerHudPrefs.isSkipIntroEnabled(a)
                                        && !c.introAutoSkipCancelledForEpisode
                                        && !c.communityIntroTriggeredForEpisode
                                        && PlaybackControls.getVideoIntro(a, site, video) <= 0
                                        && c.communityIntroSec > 5
                                        && c.communityIntroSec > c.communityIntroStartSec + 3) {
                                    int curPos = a.player.getCurrentPosition();
                                    int startMs = c.communityIntroStartSec * 1000;
                                    int targetMs = c.communityIntroSec * 1000;
                                    // Trigger whenever playback is inside the intro window with >=5s left
                                    boolean inSkipWindowNow =
                                            c.communityIntroStartSec <= 3
                                                    ? (curPos >= 0 && curPos < targetMs - 5000)
                                                    : (curPos >= startMs
                                                            && curPos < targetMs - 2000);
                                    if (inSkipWindowNow
                                            && (durationMs <= 0 || targetMs < durationMs - 5000)) {
                                        c.communityIntroTriggeredForEpisode = true;
                                        c.introSkipUndoReturnMs =
                                                c.communityIntroStartSec > 3 ? startMs : 0;
                                        boolean useCountdown =
                                                c.communitySkipManualOnly
                                                        || PlayerHudPrefs.isSkipCountdownEnabled(a);
                                        if (!a.miniMode
                                                && c.skipCountdownPill != null
                                                && useCountdown
                                                && c.canRunSkipCountdown()) {
                                            c.pendingIntroSkipMs = targetMs;
                                            boolean hasModalDialog =
                                                    c.activeDialog != null
                                                            && c.activeDialog.isShowing();
                                            c.skipCountdownPill.start(
                                                    true,
                                                    targetMs,
                                                    !a.controlsVisible,
                                                    hasModalDialog);
                                        } else if (!c.communitySkipManualOnly) {
                                            c.recordUserSeek(targetMs);
                                            a.player.seekTo(targetMs);
                                            showIntroSkipUndoBanner(c);
                                        }
                                    }
                                }
                                if (PlaybackControls.getVideoOutro(a, site, video) <= 0
                                        && win.outroLeadSec > 5) {
                                    c.communityOutroSec = win.outroLeadSec;
                                    c.refreshMarkerPlaybackMode();
                                }
                            });
                });
    }

    static void maybeLearnSeriesIntroFromSeek(PlaybackControls c, int fromMs, int toMs) {
        MainActivity a = c.a;
        Cms.Site site = c.site;
        Cms.Video video = c.video;
        if (a == null || site == null || video == null || a.isLive() || a.isCast()) return;
        if (a.activeLine == null
                || a.activeLine.episodes == null
                || a.activeLine.episodes.size() < 2) return;
        if (PlaybackControls.getVideoIntro(a, site, video) > 0) return;
        int deltaMs = toMs - fromMs;
        boolean startIntro = fromMs >= 0 && fromMs <= 35_000 && toMs >= 45_000 && toMs <= 240_000;
        boolean coldOpenIntro =
                fromMs > 35_000 && fromMs <= 600_000 && deltaMs >= 50_000 && deltaMs <= 180_000;
        if (!startIntro && !coldOpenIntro) return;
        int epIdx = a.activeEpisode != null ? a.activeLine.episodes.indexOf(a.activeEpisode) : -1;
        if (epIdx < 0) return;
        int targetSec = toMs / 1000;
        String key = (site.key == null ? "" : site.key) + "|" + (video.id == null ? "" : video.id);
        int learnedSec = -1;
        synchronized (INTRO_LEARN_CANDIDATES) {
            int[] prev = INTRO_LEARN_CANDIDATES.get(key);
            if (prev != null && prev.length == 2 && prev[0] != epIdx) {
                int diff = Math.abs(prev[1] - targetSec);
                if (diff <= 15) {
                    learnedSec = VideoSkipStore.clampSkipSeconds((prev[1] + targetSec) / 2);
                    INTRO_LEARN_CANDIDATES.remove(key);
                }
            }
            if (learnedSec < 0) {
                INTRO_LEARN_CANDIDATES.put(key, new int[] {epIdx, targetSec});
            }
        }
        if (learnedSec >= 0) {
            PlaybackControls.setVideoSkip(a, site, video, true, learnedSec);
            c.refreshMarkerPlaybackMode();
            c.updateLabels();
            a.toast(
                    "已智能记忆本剧片头 "
                            + PlaybackController.formatTime(learnedSec * 1000)
                            + "，后续剧集将自动跳过");
        }
    }

    static void showIntroSkipUndoBanner(PlaybackControls c) {
        MainActivity a = c.a;
        if (a == null
                || a.miniMode
                || c.introSkipUndoPill == null
                || c.introSkipUndoLabel == null) {
            return;
        }
        if (a.ui != null) {
            a.ui.removeCallbacks(c.hideIntroSkipUndoRunnable);
        }
        boolean returnToColdOpenEnd = c.introSkipUndoReturnMs > 0;
        String rangeSuffix =
                (c.communityIntroSec > c.communityIntroStartSec + 3
                                && PlaybackControls.getVideoIntro(a, c.site, c.video) <= 0)
                        ? (" "
                                + TvCommunitySkipClient.formatRange(
                                        c.communityIntroStartSec, c.communityIntroSec))
                        : "";
        c.introSkipUndoLabel.setText(
                a.isTvDevice()
                        ? (returnToColdOpenEnd
                                ? ("已跳过片头" + rangeSuffix + " · 3 秒内按 OK 返回")
                                : ("已跳过片头" + rangeSuffix + " · 3 秒内按 OK 从头看"))
                        : (returnToColdOpenEnd
                                ? ("已跳过片头" + rangeSuffix + " · 点此返回")
                                : ("已跳过片头" + rangeSuffix + " · 点此从头看")));
        c.introSkipUndoPill.setVisibility(View.VISIBLE);
        c.introSkipUndoPill.bringToFront();
        c.introSkipUndoUntilUptimeMs =
                android.os.SystemClock.uptimeMillis() + PlaybackControls.INTRO_SKIP_UNDO_WINDOW_MS;
        if (a.ui != null) {
            a.ui.postDelayed(
                    c.hideIntroSkipUndoRunnable, PlaybackControls.INTRO_SKIP_UNDO_WINDOW_MS);
        }
    }

    static void hideIntroSkipUndoBanner(PlaybackControls c) {
        c.introSkipUndoUntilUptimeMs = 0L;
        if (c.a != null && c.a.ui != null) {
            c.a.ui.removeCallbacks(c.hideIntroSkipUndoRunnable);
        }
        if (c.introSkipUndoPill != null) {
            c.introSkipUndoPill.setVisibility(View.GONE);
        }
    }

    static boolean isIntroSkipUndoActive(PlaybackControls c) {
        return c.introSkipUndoPill != null
                && c.introSkipUndoPill.getVisibility() == View.VISIBLE
                && c.introSkipUndoUntilUptimeMs > 0L
                && android.os.SystemClock.uptimeMillis() <= c.introSkipUndoUntilUptimeMs
                && c.a != null
                && c.a.prepared
                && c.a.player != null;
    }

    static boolean tryUndoAutoIntroSkipOnOk(PlaybackControls c) {
        if (!isIntroSkipUndoActive(c)) return false;
        undoAutoIntroSkipToStart(c);
        return true;
    }

    static void undoAutoIntroSkipToStart(PlaybackControls c) {
        hideIntroSkipUndoBanner(c);
        c.introAutoSkipCancelledForEpisode = true;
        c.pendingIntroSkipMs = 0;
        MainActivity a = c.a;
        if (a == null || a.player == null || !a.prepared) return;
        int returnMs = Math.max(0, c.introSkipUndoReturnMs);
        c.introSkipUndoReturnMs = 0;
        c.recordUserSeek(returnMs);
        a.player.seekTo(returnMs);
        if (!a.player.isPlaying()) {
            a.player.start();
            a.playing = true;
        }
        a.toast(returnMs > 0 ? "已返回片头起点" : "已从头播放片头");
    }

    static void skip(PlaybackControls c, boolean intro) {
        MainActivity a = c.a;
        if (!a.isLive() && !a.isCast()) {
            long now = android.os.SystemClock.uptimeMillis();
            int decision =
                    PlaybackControls.decideSkipTap(
                            c.pendingSkipTapActive,
                            c.pendingSkipTapIntro,
                            c.pendingSkipTapAtMs,
                            intro,
                            now);
            if (decision == PlaybackControls.SKIP_TAP_TRIGGER_DOUBLE) {
                c.cancelPendingSkipTap();
                openSkipEditDialog(c, intro);
                return;
            }
            if (decision == PlaybackControls.SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE) {
                boolean prevIntro = c.pendingSkipTapIntro;
                c.cancelPendingSkipTap();
                applyDirectSkipCurrentTime(c, prevIntro);
            } else {
                c.cancelPendingSkipTap();
            }
            c.pendingSkipTapActive = true;
            c.pendingSkipTapIntro = intro;
            c.pendingSkipTapAtMs = now;
            final boolean targetIntro = intro;
            c.pendingSkipTapRunnable =
                    () -> {
                        c.pendingSkipTapRunnable = null;
                        c.pendingSkipTapActive = false;
                        if (a.isFinishing() || a.playbackControls != c) return;
                        applyDirectSkipCurrentTime(c, targetIntro);
                    };
            a.ui.postDelayed(c.pendingSkipTapRunnable, PlaybackControls.SKIP_DOUBLE_CLICK_MS);
            return;
        }
        openSkipEditDialog(c, intro);
    }

    static void applyDirectSkipCurrentTime(PlaybackControls c, boolean intro) {
        MainActivity a = c.a;
        if (c.site == null || c.video == null || a.player == null || !a.prepared) {
            a.toast("播放尚未就绪，双击" + (intro ? "片头" : "片尾") + "可手动编辑");
            return;
        }
        int curPos = a.player.getCurrentPosition();
        int curDur = a.player.getDuration();
        if (curPos <= 0) {
            a.toast("当前播放时间无效，双击" + (intro ? "片头" : "片尾") + "可手动编辑");
            return;
        }
        int sec = PlaybackControls.captureSkipSecondsFromPlayback(intro, curPos, curDur);
        if (sec < 0) {
            a.toast("当前距片尾超过 20 分钟，请临近片尾再单击，或双击手动编辑");
            return;
        }
        PlaybackControls.setVideoSkip(a, c.site, c.video, intro, sec);
        if (!a.isLive() && !a.isCast()) {
            c.markers().inheritLegacy(intro);
        }
        c.refreshMarkerPlaybackMode();
        c.updateLabels();
        if (intro) {
            a.toast(
                    "已设本剧片头为 "
                            + PlaybackController.formatTime(sec * 1000)
                            + "（后续剧集自动延续，双击可编辑）");
        } else {
            a.toast(
                    "已设本剧片尾为结束前 "
                            + PlaybackController.formatTime(sec * 1000)
                            + "（后续剧集自动延续，双击可编辑）");
        }
    }

    static void openSkipEditDialog(PlaybackControls c, boolean intro) {
        MainActivity a = c.a;
        int curPos = a.player != null && a.prepared ? a.player.getCurrentPosition() : 0;
        int curDur = a.player != null && a.prepared ? a.player.getDuration() : 0;
        PlaybackControls.showSkipAdjuster(
                a,
                c.site,
                c.video,
                intro,
                curPos,
                curDur,
                () -> {
                    if (!a.isLive() && !a.isCast()) {
                        c.markers().inheritLegacy(intro);
                    }
                    c.refreshMarkerPlaybackMode();
                    c.updateLabels();
                });
    }

    static String skipMenuSummary(PlaybackControls c) {
        boolean cloudOn = TvCommunitySkipClient.isEnabled(c.a);
        boolean countdownOn = PlayerHudPrefs.isSkipCountdownEnabled(c.a);
        if (!cloudOn) return "云端自动跳过已关闭";
        return countdownOn ? "云端开启 · 3 秒倒计时" : "云端开启 · 静默跳过";
    }

    static String buildCloudRecognitionHeader(PlaybackControls c) {
        if (!TvCommunitySkipClient.isEnabled(c.a)) {
            return "云端跳过已关闭（可在下方开启）";
        }
        boolean hasIntro =
                c.communityIntroSec > 5 && c.communityIntroSec > c.communityIntroStartSec + 3;
        boolean hasOutro = c.communityOutroSec > 5;
        if (hasIntro || hasOutro) {
            StringBuilder sb = new StringBuilder("云端已命中");
            if (c.communitySkipSource != null && !c.communitySkipSource.isEmpty()) {
                sb.append("（").append(c.communitySkipSource);
                if (c.communitySkipManualOnly) {
                    sb.append(" · 轻度时长偏差，仅手动提示");
                } else {
                    sb.append(" · 时长校验通过");
                }
                sb.append("）");
            }
            if (hasIntro) {
                sb.append(" · 片头 ")
                        .append(
                                TvCommunitySkipClient.formatRange(
                                        c.communityIntroStartSec, c.communityIntroSec));
            }
            if (hasOutro) {
                sb.append(" · 片尾结束前 ").append(TvCommunitySkipClient.formatSec(c.communityOutroSec));
            }
            return sb.toString();
        }
        if (c.communitySkipQuerying) {
            return "云端跳过 · 正在并发查询 SkipDB / IntroDB / TheIntroDB...";
        }
        if (c.communitySkipDurationRejected) {
            return "云端版本时长不匹配，已自动拦截（防误跳）";
        }
        if (c.communitySkipQueryCompleted) {
            String checked =
                    c.communitySkipCheckedSources != null
                                    && !c.communitySkipCheckedSources.isEmpty()
                            ? c.communitySkipCheckedSources
                            : "SkipDB · IntroDB · TheIntroDB";
            return "云端暂未收录（已查 " + checked + "）· 可下方手动打点";
        }
        return "云端跳过已开启 · 等待本集片源信息就绪";
    }

    static void openMergedSkipPanel(PlaybackControls c, Runnable onCancelBack) {
        MainActivity a = c.a;
        List<PlayerBubble.Row> rows = new ArrayList<>();
        int idx = 0;
        final boolean introOn = PlayerHudPrefs.isSkipIntroEnabled(a);
        final boolean outroOn = PlayerHudPrefs.isSkipOutroEnabled(a);
        final boolean cloudOn = TvCommunitySkipClient.isEnabled(a);
        String cloudHeader = buildCloudRecognitionHeader(c);
        if (!cloudHeader.isEmpty()) {
            rows.add(PlayerBubble.Row.header(cloudHeader));
        }
        rows.add(PlayerBubble.Row.header("跳过开关（静默跳过 · 3 秒内按 OK 返回）"));
        final int introToggleIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        introToggleIdx,
                        "跳过片头 · " + (introOn ? "已开启" : "已关闭"),
                        introOn));
        final int outroToggleIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        outroToggleIdx,
                        "跳过片尾 · " + (outroOn ? "已开启" : "已关闭"),
                        outroOn));
        final int cloudIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        cloudIdx, "云端跳过 · " + (cloudOn ? "已开启" : "已关闭"), cloudOn));
        rows.add(PlayerBubble.Row.header("手动时间编辑（按剧记忆，各集自动延续）"));
        final int introIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        introIdx,
                        "编辑片头时间 · "
                                + c.skipLabel(PlaybackControls.getVideoIntro(a, c.site, c.video)),
                        PlaybackControls.getVideoIntro(a, c.site, c.video) > 0));
        final int outroIdx = idx++;
        rows.add(
                PlayerBubble.Row.item(
                        outroIdx,
                        "编辑片尾时间 · "
                                + c.skipLabel(PlaybackControls.getVideoOutro(a, c.site, c.video)),
                        PlaybackControls.getVideoOutro(a, c.site, c.video) > 0));
        final int markerIdx;
        if (!a.isLive() && !a.isCast()) {
            rows.add(PlayerBubble.Row.header("本集本线路精准打点"));
            markerIdx = idx++;
            rows.add(PlayerBubble.Row.item(markerIdx, "打开本集精准片头 / 片尾打点", false));
        } else {
            markerIdx = -1;
        }
        c.showStructuredBubble(
                "跳过片头",
                "",
                rows,
                0,
                i -> {
                    if (i == introToggleIdx) {
                        boolean next = !introOn;
                        PlayerHudPrefs.setSkipIntroEnabled(a, next);
                        c.refreshMarkerPlaybackMode();
                        c.updateLabels();
                        openMergedSkipPanel(c, onCancelBack);
                    } else if (i == outroToggleIdx) {
                        boolean next = !outroOn;
                        PlayerHudPrefs.setSkipOutroEnabled(a, next);
                        c.refreshMarkerPlaybackMode();
                        c.updateLabels();
                        openMergedSkipPanel(c, onCancelBack);
                    } else if (i == cloudIdx) {
                        boolean next = !cloudOn;
                        TvCommunitySkipClient.setEnabled(a, next);
                        if (next && a.prepared && a.player != null) {
                            resolveCommunitySkipIfNeeded(c, a.player.getDuration());
                        }
                        openMergedSkipPanel(c, onCancelBack);
                    } else if (i == introIdx) {
                        openSkipEditDialog(c, true);
                    } else if (i == outroIdx) {
                        openSkipEditDialog(c, false);
                    } else if (markerIdx >= 0 && i == markerIdx) {
                        if (!a.prepared || a.player == null) {
                            a.toast("请等待视频开始播放后再打点");
                            return;
                        }
                        a.showControls(false);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.playbackControls != c) return;
                                    long now = android.os.SystemClock.uptimeMillis();
                                    KeyEvent syntheticDown =
                                            new KeyEvent(
                                                    now,
                                                    now,
                                                    KeyEvent.ACTION_DOWN,
                                                    KeyEvent.KEYCODE_DPAD_UP,
                                                    0);
                                    if (!c.markers().open(syntheticDown)) {
                                        a.toast("当前暂无法打开精准打点");
                                    }
                                });
                    }
                },
                "",
                true,
                onCancelBack);
    }

    static void executeSkipAction(PlaybackControls c, boolean intro, int targetPositionMs) {
        MainActivity a = c.a;
        if (a.player == null || !a.prepared || c.transitioning || !c.canRunSkipCountdown()) return;
        if (intro) {
            int duration = a.player.getDuration();
            if (duration > 0 && targetPositionMs > 0 && targetPositionMs < duration - 1000) {
                c.recordUserSeek(targetPositionMs);
                a.player.seekTo(targetPositionMs);
                a.toast("已跳过片头");
            }
            return;
        }
        if (PlaybackControls.SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
            c.triggerSleepExpiry();
            return;
        }
        int duration = a.player.getDuration();
        long tailNode = c.outroPosition(duration);
        if (a.prefs.getInt(Prefs.REPEAT_MODE, 0) == 1) {
            int target = c.introPosition(duration);
            if (tailNode > 0 && target >= tailNode) {
                target = 0;
            }
            c.recordUserSeek(target);
            a.player.seekTo(target);
        } else if (!c.step(1, true)) {
            c.transitioning = true;
            a.player.pause();
            a.playing = false;
            a.playStatus.setText("已跳过片尾");
            a.showControls(true);
        }
    }
}
