package com.pilipala.marcomovie;

import java.util.regex.Pattern;

import android.view.*;
import android.widget.*;

import java.util.*;

/**
 * Combined subtitle/audio track menus and per-series track preference memory extracted from
 * {@link PlaybackControls}.
 */
final class PlaybackTrackController {
    private static final java.util.regex.Pattern RX_SXXEXX = java.util.regex.Pattern.compile("(?i)S(\\d{1,2})E(\\d{1,3})");
    private static final Pattern RX_CHECK_PREFIX = Pattern.compile("^✓\\s*");
    private static final Pattern RX_IMDB_ID = Pattern.compile("tt[0-9]{5,12}");
    private String autoMountedExternalKey = "";
    private final PlaybackControls host;
    private final MainActivity a;

    PlaybackTrackController(PlaybackControls host) {
        this.host = host;
        this.a = host.a;
    }

    void subtitleQuickMenu() {
        List<String> rawTracks =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(3)
                        : Collections.emptyList();
        List<String> labels = new ArrayList<>();
        labels.add("关闭字幕");
        int selectedIdx = 0;
        for (int k = 0; k < rawTracks.size(); k++) {
            String raw = rawTracks.get(k);
            if (raw != null && raw.startsWith("✓")) {
                selectedIdx = 1 + k;
                raw = RX_CHECK_PREFIX.matcher(raw).replaceFirst("");
            }
            labels.add(raw);
        }
        final int trackEnd = labels.size();
        labels.add("字幕大小与位置（播放中预览 · 以后播放沿用）");
        labels.add("字幕颜色与样式 · " + host.subtitleStyleLabel() + "（以后播放沿用）");
        final String curSiteKey = host.site != null && host.site.key != null ? host.site.key : "";
        final String curVideoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        final SubtitlePreferenceStore.ExternalBinding activeExt =
                readExternalSubtitleBinding(curSiteKey, curVideoKey);
        final boolean hasExtDelayOption = activeExt != null && !activeExt.localPath.isEmpty();

        labels.add("在线搜索 / 扫码传字幕…（4 源聚合）");
        if (hasExtDelayOption) {
            String delayStr = formatDelayLabel(activeExt.delayMs);
            labels.add("外挂字幕时间轴微调 · 当前 " + delayStr + "（提前 / 延后）");
        }
        labels.add("导入字幕文件…（本集）");
        String menuTitle = "字幕（本剧记忆）";
        if (a.player instanceof MoviePlayer && rawTracks.size() <= 1) {
            menuTitle = rawTracks.isEmpty()
                    ? "字幕（本源无内嵌字幕 · 可在线搜索）"
                    : "字幕（本源仅内嵌 1 条 · 可在线搜索）";
        }
        host.choose(
                menuTitle,
                labels.toArray(new String[0]),
                selectedIdx,
                i -> {
                    if (i == 0) {
                        selectAndRememberSubtitle(-2, null);
                    } else if (i < trackEnd) {
                        selectAndRememberSubtitle(i - 1, labels.get(i));
                    } else if (i == trackEnd) {
                        PlaybackControls.showSubtitleAdjuster(a, host.subtitle, host::applySubtitleStyle);
                    } else if (i == trackEnd + 1) {
                        int cur = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
                        host.choose(
                                "字幕颜色与样式（以后播放沿用）",
                                SubtitleOverlayView.STYLE_LABELS,
                                cur,
                                sIdx -> {
                                    a.prefs.edit().putInt(Prefs.SUBTITLE_STYLE, sIdx).apply();
                                    host.applySubtitleStyle();
                                },
                                this::subtitleQuickMenu);
                    } else if (i == trackEnd + 2) {
                        searchOnlineSubtitles(this::subtitleQuickMenu);
                    } else if (hasExtDelayOption && i == trackEnd + 3) {
                        showExternalSubtitleDelayMenu(curSiteKey, curVideoKey, activeExt);
                    } else {
                        a.pickSubtitle();
                    }
                });
    }

    void tracks(int type) {
        if (type == 3) {
            subtitleQuickMenu();
            return;
        }
        if (a.player == null || !a.prepared) {
            host.message("请等待视频开始播放。");
            return;
        }
        List<String> tracks = a.player.trackLabels(type);
        List<String> labels = new ArrayList<>();
        int selectedIdx = 0;
        final boolean singleAudioOnly = type == 1 && tracks.size() == 1;
        if (singleAudioOnly) {
            String clean =
                    tracks.get(0) == null ? "默认音轨" : RX_CHECK_PREFIX.matcher(tracks.get(0)).replaceFirst("");
            labels.add("当前音轨 · " + clean);
            selectedIdx = 0;
        } else {
            labels.add("自动选择默认音轨");
            for (int k = 0; k < tracks.size(); k++) {
                String raw = tracks.get(k);
                if (raw != null && raw.startsWith("✓")) {
                    selectedIdx = 1 + k;
                    raw = RX_CHECK_PREFIX.matcher(raw).replaceFirst("");
                }
                labels.add(raw);
            }
        }
        final int trackOptionCount = labels.size();
        int audioPref = a.prefs.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0);
        String audioPrefText =
                audioPref == SubtitlePreferenceStore.AUDIO_PREF_CHINESE
                        ? "优先中文 / 国语"
                        : audioPref == SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL
                                ? "优先原声 / 默认"
                                : "智能默认";
        labels.add("自动选轨策略：" + audioPrefText + "（以后播放沿用）");
        boolean swAudio = a.prefs.getBoolean(Prefs.SOFTWARE_AUDIO, false);
        labels.add("兼容音频解码：" + (swAudio ? "已开启" : "关闭") + "（以后播放沿用）");
        labels.add("音效模式 · 设置（以后播放沿用）");
        host.choose(
                "音轨（本剧记忆）",
                labels.toArray(new String[0]),
                selectedIdx,
                i -> {
                    if (i < trackOptionCount) {
                        if (singleAudioOnly) return;
                        if (type == 1) {
                            if (i == 0) {
                                selectAndRememberAudio(-1, null);
                            } else {
                                String picked = labels.get(i);
                                if (picked != null && picked.contains("需兼容解码") && !swAudio) {
                                    saveSeriesAudioPreference(i - 1, picked.replace(" (需兼容解码)", ""));
                                    a.prefs.edit().putBoolean(Prefs.SOFTWARE_AUDIO, true).apply();
                                    a.toast("已自动开启兼容音频解码并切换音轨…");
                                    host.reload(true);
                                    return;
                                }
                                selectAndRememberAudio(i - 1, picked);
                            }
                        } else if (a.player != null) {
                            a.player.selectTrack(type, i == 0 ? -1 : i - 1);
                        }
                    } else if (i == trackOptionCount) {
                        int nextPref = (audioPref + 1) % 3;
                        a.prefs.edit().putInt(Prefs.AUDIO_TRACK_PREFERENCE, nextPref).apply();
                        String nextName =
                                nextPref == SubtitlePreferenceStore.AUDIO_PREF_CHINESE
                                        ? "优先中文 / 国语"
                                        : nextPref == SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL
                                                ? "优先原声 / 默认"
                                                : "智能默认";
                        a.toast("自动选轨策略已切换为：" + nextName);
                        host.audioPrefAppliedForEpisode = false;
                        applyPreferredAudioIfNeeded();
                    } else if (i == trackOptionCount + 1) {
                        a.prefs.edit().putBoolean(Prefs.SOFTWARE_AUDIO, !swAudio).apply();
                        host.reload(true);
                    } else {
                        host.soundEffect(() -> tracks(type));
                    }
                });
    }

    private SubtitlePreferenceStore.Selection readSeriesSubtitlePreference() {
        if (host.site == null || "live".equals(host.site.key)) return null;
        String videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        if (videoKey.isEmpty()) return null;
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivate(host.site.key, videoKey);
        }
        if (a.prefs == null) return null;
        return SubtitlePreferenceStore.read(
                a.prefs.getString(Prefs.VIDEO_SUBTITLE_RECORDS, "[]"), host.site.key, videoKey);
    }

    private void saveSeriesSubtitlePreference(int trackIndex, String rawLabel) {
        if (host.site == null || "live".equals(host.site.key)) return;
        String videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        if (videoKey.isEmpty()) return;
        SubtitlePreferenceStore.Selection sel =
                trackIndex == -2
                        ? new SubtitlePreferenceStore.Selection(true, -2, "")
                        : new SubtitlePreferenceStore.Selection(false, trackIndex, rawLabel);
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivate(host.site.key, videoKey, sel);
            return;
        }
        if (a.prefs == null) return;
        String updated =
                SubtitlePreferenceStore.write(
                        a.prefs.getString(Prefs.VIDEO_SUBTITLE_RECORDS, "[]"),
                        host.site.key,
                        videoKey,
                        sel);
        a.prefs.edit().putString(Prefs.VIDEO_SUBTITLE_RECORDS, updated).apply();
    }

    void selectAndRememberSubtitle(int trackIndex, String rawLabel) {
        host.subtitlePrefAppliedForEpisode = true;
        if (a.player != null && a.prepared) {
            a.player.selectTrack(3, trackIndex);
        }
        saveSeriesSubtitlePreference(trackIndex, rawLabel);
    }

    private SubtitlePreferenceStore.Selection readSeriesAudioPreference() {
        if (host.site == null || "live".equals(host.site.key)) return null;
        String videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        if (videoKey.isEmpty()) return null;
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivateAudio(host.site.key, videoKey);
        }
        if (a.prefs == null) return null;
        return SubtitlePreferenceStore.read(
                a.prefs.getString(Prefs.VIDEO_AUDIO_RECORDS, "[]"), host.site.key, videoKey);
    }

    private void saveSeriesAudioPreference(int trackIndex, String rawLabel) {
        if (host.site == null || "live".equals(host.site.key)) return;
        String videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        if (videoKey.isEmpty()) return;
        if (trackIndex < 0) {
            if (a.privateMode) {
                SubtitlePreferenceStore.removePrivateAudio(host.site.key, videoKey);
            } else if (a.prefs != null) {
                String updated =
                        SubtitlePreferenceStore.remove(
                                a.prefs.getString(Prefs.VIDEO_AUDIO_RECORDS, "[]"),
                                host.site.key,
                                videoKey);
                a.prefs.edit().putString(Prefs.VIDEO_AUDIO_RECORDS, updated).apply();
            }
            return;
        }
        SubtitlePreferenceStore.Selection sel =
                new SubtitlePreferenceStore.Selection(false, trackIndex, rawLabel);
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateAudio(host.site.key, videoKey, sel);
            return;
        }
        if (a.prefs == null) return;
        String updated =
                SubtitlePreferenceStore.write(
                        a.prefs.getString(Prefs.VIDEO_AUDIO_RECORDS, "[]"),
                        host.site.key,
                        videoKey,
                        sel);
        a.prefs.edit().putString(Prefs.VIDEO_AUDIO_RECORDS, updated).apply();
    }

    void selectAndRememberAudio(int trackIndex, String rawLabel) {
        host.audioPrefAppliedForEpisode = true;
        saveSeriesAudioPreference(trackIndex, rawLabel);
        if (a.player != null && a.prepared) {
            a.player.selectTrack(1, trackIndex);
            if (trackIndex < 0) {
                host.audioPrefAppliedForEpisode = false;
                applyPreferredAudioIfNeeded();
            }
        }
    }

    void onPlayerTextTracksChanged() {
        applyRememberedSubtitleIfNeeded();
    }

    void onPlayerAudioTracksChanged() {
        applyPreferredAudioIfNeeded();
    }

    void applyRememberedSubtitleIfNeeded() {
        if (host.subtitlePrefAppliedForEpisode
                || a.player == null
                || host.site == null
                || "live".equals(host.site.key)) return;
        if (tryAutoMountSavedExternalSubtitle()) {
            return;
        }
        SubtitlePreferenceStore.Selection saved = readSeriesSubtitlePreference();
        if (saved != null && saved.disabled) {
            host.subtitlePrefAppliedForEpisode = true;
            a.player.selectTrack(3, -2);
            return;
        }
        List<String> labels = a.player.trackLabels(3);
        if (labels == null || labels.isEmpty()) {
            // Tracks may arrive asynchronously after onPrepared (e.g. MKV parse / external SRT).
            return;
        }
        if (saved != null) {
            int matched = SubtitlePreferenceStore.matchTrackIndex(saved, labels);
            if (matched >= 0) {
                host.subtitlePrefAppliedForEpisode = true;
                String current = labels.get(matched);
                if (current == null || !current.trim().startsWith("✓")) {
                    a.player.selectTrack(3, matched);
                    notifyAutoTrackSelection("本剧记忆字幕", current);
                }
            }
            return;
        }
        // First open of a series without saved preference: automatically pick the best Chinese
        // subtitle so multi-language MKV / Web-DL releases do not require manual switching.
        host.subtitlePrefAppliedForEpisode = true;
        int autoSub = SubtitlePreferenceStore.pickBestSubtitleTrack(labels);
        if (autoSub >= 0) {
            String current = labels.get(autoSub);
            if (current == null || !current.trim().startsWith("✓")) {
                a.player.selectTrack(3, autoSub);
                notifyAutoTrackSelection("字幕", current);
            }
        }
    }

    private void notifyAutoTrackSelection(String kind, String rawLabel) {
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        String clean = rawLabel == null ? "" : RX_CHECK_PREFIX.matcher(rawLabel).replaceFirst("").trim();
        if (clean.length() > 24) clean = clean.substring(0, 23) + "…";
        String msg = clean.isEmpty() ? ("已自动匹配" + kind) : ("已自动匹配" + kind + " · " + clean);
        a.toast(msg);
    }

    void applyPreferredAudioIfNeeded() {
        if (host.audioPrefAppliedForEpisode
                || a.player == null
                || host.site == null
                || "live".equals(host.site.key)) return;
        List<String> labels = a.player.trackLabels(1);
        if (labels == null || labels.isEmpty()) {
            return;
        }
        SubtitlePreferenceStore.Selection saved = readSeriesAudioPreference();
        if (saved != null && !saved.disabled) {
            int matched = SubtitlePreferenceStore.matchTrackIndex(saved, labels);
            if (matched >= 0) {
                host.audioPrefAppliedForEpisode = true;
                String current = labels.get(matched);
                if (current == null || !current.trim().startsWith("✓")) {
                    a.player.selectTrack(1, matched);
                    notifyAutoTrackSelection("本剧记忆音轨", current);
                }
                return;
            }
        }
        host.audioPrefAppliedForEpisode = true;
        int prefMode =
                a.prefs != null
                        ? a.prefs.getInt(
                                Prefs.AUDIO_TRACK_PREFERENCE,
                                SubtitlePreferenceStore.AUDIO_PREF_SMART)
                        : SubtitlePreferenceStore.AUDIO_PREF_SMART;
        if (prefMode == SubtitlePreferenceStore.AUDIO_PREF_SMART
                && a.player instanceof MoviePlayer
                && ((MoviePlayer) a.player).didAutoSwitch32BitAudio()) {
            return;
        }
        int autoAudio = SubtitlePreferenceStore.pickBestAudioTrack(labels, prefMode);
        if (autoAudio >= 0) {
            String current = labels.get(autoAudio);
            if (current == null || !current.trim().startsWith("✓")) {
                a.player.selectTrack(1, autoAudio);
                notifyAutoTrackSelection("音轨", current);
            }
        }
    }

    private void searchOnlineSubtitles(Runnable back) {
        if (a.player == null || !a.prepared) {
            a.toast("请等待视频开始播放");
            return;
        }
        String rawTitle =
                host.video != null && host.video.title != null ? host.video.title.trim() : "";
        String query = TvSeriesScraper.cleanWorkTitle(rawTitle);
        if (query.isEmpty()) query = rawTitle;
        if (query.isEmpty() && a.activeEpisode != null && a.activeEpisode.name != null) {
            query = TvSeriesScraper.cleanWorkTitle(a.activeEpisode.name.trim());
        }
        String imdbId = "";
        int season = 0;
        int episode = 0;
        try {
            String siteKey = host.site != null && host.site.key != null ? host.site.key : "";
            String videoId = host.video != null && host.video.id != null ? host.video.id : "";
            SeriesScrapeStore.OverrideRecord ov =
                    SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
            if (ov != null) {
                if (ov.matchedTitle != null && !ov.matchedTitle.trim().isEmpty()) {
                    query = TvSeriesScraper.cleanWorkTitle(ov.matchedTitle.trim());
                }
                // SeriesScrapeStore.OverrideRecord stores matchedTitle; imdbSeriesId lives on Cms.Video
            }
            if (host.video != null) {
                if (host.video.imdbSeriesId != null && RX_IMDB_ID.matcher(host.video.imdbSeriesId).matches()) {
                    imdbId = host.video.imdbSeriesId.trim();
                }
                TvSeriesScraper.ParsedScrapeQuery parsed = TvSeriesScraper.parseScrapeQuery(rawTitle);
                if (parsed.seasonNumber > 0) season = parsed.seasonNumber;
                if (season <= 0) season = TvSeriesScraper.inferVideoSeasonNumber(host.video);
            }
            if (a.activeEpisode != null && a.activeEpisode.name != null) {
                java.util.regex.Matcher m = RX_SXXEXX.matcher(a.activeEpisode.name);
                if (m.find()) {
                    season = Integer.parseInt(m.group(1));
                    episode = Integer.parseInt(m.group(2));
                }
            }
        } catch (Throwable ignored) {
        }
        if (season > 0 && episode > 0 && !query.toUpperCase(Locale.ROOT).contains("S0") && !query.toUpperCase(Locale.ROOT).contains("S1")) {
            query = query + String.format(Locale.US, " S%02dE%02d", season, episode);
        }
        long videoDurationMs = 0L;
        try {
            int dur = a.player.getDuration();
            if (dur > 0) videoDurationMs = dur;
        } catch (Throwable ignored) {
        }
        String matchedClean = "";
        try {
            String siteKey = host.site != null && host.site.key != null ? host.site.key : "";
            String videoId = host.video != null && host.video.id != null ? host.video.id : "";
            SeriesScrapeStore.OverrideRecord ov2 =
                    SeriesScrapeStore.load(a, siteKey, videoId, rawTitle);
            if (ov2 != null && ov2.matchedTitle != null) {
                matchedClean = TvSeriesScraper.cleanWorkTitle(ov2.matchedTitle.trim());
            }
        } catch (Throwable ignored) {
        }
        List<String> quickQueries =
                KinoOnlineSubtitleClient.buildQuickQueries(
                        TvSeriesScraper.cleanWorkTitle(rawTitle), matchedClean, "", season, episode);
        final String siteKeyFinal = host.site != null && host.site.key != null ? host.site.key : "";
        final String videoKeyFinal = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        final String cacheKey = siteKeyFinal + "|" + videoKeyFinal;
        final SubtitlePreferenceStore.ExternalBinding currentSaved =
                readExternalSubtitleBinding(siteKeyFinal, videoKeyFinal);

        TvOnlineSubtitleDialog.show(
                a,
                cacheKey,
                query,
                quickQueries,
                imdbId,
                season,
                episode,
                videoDurationMs,
                currentSaved,
                new TvOnlineSubtitleDialog.Callback() {
                    @Override
                    public void onMounted(
                            KinoOnlineSubtitleClient.Result picked,
                            android.net.Uri subUri,
                            String mime,
                            boolean fromPhoneUpload) {
                        if (a.player == null || a.isFinishing()) return;
                        autoMountedExternalKey = cacheKey;
                        host.subtitlePrefAppliedForEpisode = true;
                        a.player.addExternalSubtitle(subUri, picked.title, mime);
                        String localPath =
                                subUri != null && "file".equals(subUri.getScheme())
                                        ? subUri.getPath()
                                        : "";
                        SubtitlePreferenceStore.ExternalBinding binding =
                                new SubtitlePreferenceStore.ExternalBinding(
                                        picked.title,
                                        picked.provider,
                                        picked.url,
                                        picked.format,
                                        picked.langLabel,
                                        localPath,
                                        System.currentTimeMillis());
                        saveExternalSubtitleBinding(siteKeyFinal, videoKeyFinal, binding);
                        if (fromPhoneUpload) {
                            a.toast("已保存并挂载手机上传字幕：" + picked.title);
                        } else if (!a.privateMode && CloudSyncDialog.isConfigured(a)) {
                            a.toast("已挂载并自动同步字幕：" + picked.langLabel);
                        } else {
                            a.toast("已保存并挂载字幕：" + picked.langLabel);
                        }
                    }

                    @Override
                    public void onClearSaved() {
                        clearExternalSubtitleBinding(siteKeyFinal, videoKeyFinal);
                        autoMountedExternalKey = "";
                        a.toast("已清除本片外挂字幕记忆");
                    }
                });
    }

    private SubtitlePreferenceStore.ExternalBinding readExternalSubtitleBinding(
            String siteKey, String videoKey) {
        if (siteKey == null || siteKey.isEmpty() || "live".equals(siteKey)) return null;
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivateExternalBinding(siteKey, videoKey);
        }
        return SubtitlePreferenceStore.getExternalBinding(
                a.prefs.getString(Prefs.VIDEO_EXTERNAL_SUBTITLES, "[]"), siteKey, videoKey);
    }

    private void saveExternalSubtitleBinding(
            String siteKey, String videoKey, SubtitlePreferenceStore.ExternalBinding binding) {
        if (siteKey == null || siteKey.isEmpty() || "live".equals(siteKey) || binding == null) {
            return;
        }
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateExternalBinding(siteKey, videoKey, binding);
            return;
        }
        String updated =
                SubtitlePreferenceStore.putExternalBinding(
                        a.prefs.getString(Prefs.VIDEO_EXTERNAL_SUBTITLES, "[]"),
                        siteKey,
                        videoKey,
                        binding);
        a.prefs.edit().putString(Prefs.VIDEO_EXTERNAL_SUBTITLES, updated).apply();
        if (!binding.url.isEmpty()) {
            CloudSyncDialog.scheduleAutoPush(a, true);
        }
    }

    private void clearExternalSubtitleBinding(String siteKey, String videoKey) {
        if (siteKey == null || siteKey.isEmpty() || "live".equals(siteKey)) return;
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateExternalBinding(siteKey, videoKey, null);
            return;
        }
        String updated =
                SubtitlePreferenceStore.removeExternalBinding(
                        a.prefs.getString(Prefs.VIDEO_EXTERNAL_SUBTITLES, "[]"),
                        siteKey,
                        videoKey);
        a.prefs.edit().putString(Prefs.VIDEO_EXTERNAL_SUBTITLES, updated).apply();
        CloudSyncDialog.scheduleAutoPush(a, true);
    }

    private boolean tryAutoMountSavedExternalSubtitle() {
        if (host.site == null || host.site.key == null || "live".equals(host.site.key)) {
            return false;
        }
        final String siteKey = host.site.key;
        final String videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode);
        final String cacheKey = siteKey + "|" + videoKey;
        if (cacheKey.equals(autoMountedExternalKey)) {
            return false;
        }
        final SubtitlePreferenceStore.ExternalBinding saved =
                readExternalSubtitleBinding(siteKey, videoKey);
        if (saved == null) return false;
        autoMountedExternalKey = cacheKey;
        host.subtitlePrefAppliedForEpisode = true;
        final String mime = KinoOnlineSubtitleClient.mimeForFormat(saved.format);

        if (!saved.localPath.isEmpty()) {
            java.io.File f = new java.io.File(saved.localPath);
            if (f.isFile() && f.length() > 0L) {
                android.net.Uri mountUri = android.net.Uri.fromFile(f);
                if (saved.delayMs != 0L) {
                    try {
                        mountUri =
                                KinoOnlineSubtitleClient.applyDelayToSavedFile(
                                        a, f, saved.format, saved.delayMs);
                    } catch (Throwable ignored) {
                    }
                }
                a.player.addExternalSubtitle(mountUri, saved.title, mime);
                notifyAutoTrackSelection("记忆外挂字幕", saved.title);
                return true;
            }
        }
        if (!saved.url.isEmpty()) {
            final KinoOnlineSubtitleClient.Result refetch =
                    new KinoOnlineSubtitleClient.Result(
                            saved.title,
                            saved.langLabel,
                            KinoOnlineSubtitleClient.LANG_ALL,
                            saved.format,
                            saved.url,
                            saved.provider,
                            0L,
                            100);
            com.poixtig.kino.core.KinoExecutors.executeIo(
                    () -> {
                        try {
                            android.net.Uri subUri =
                                    KinoOnlineSubtitleClient.downloadToPersistent(a, refetch);
                            String newPath =
                                    subUri != null && "file".equals(subUri.getScheme())
                                            ? subUri.getPath()
                                            : "";
                            SubtitlePreferenceStore.ExternalBinding refreshed =
                                    new SubtitlePreferenceStore.ExternalBinding(
                                            saved.title,
                                            saved.provider,
                                            saved.url,
                                            saved.format,
                                            saved.langLabel,
                                            newPath,
                                            saved.updatedAt);
                            a.ui.post(
                                    () -> {
                                        if (a.isFinishing()
                                                || a.isDestroyed()
                                                || a.player == null) {
                                            return;
                                        }
                                        saveExternalSubtitleBinding(siteKey, videoKey, refreshed);
                                        a.player.addExternalSubtitle(subUri, saved.title, mime);
                                        notifyAutoTrackSelection("云同步字幕", saved.title);
                                    });
                        } catch (Throwable ignored) {
                        }
                    });
            return true;
        }
        return false;
    }

    private static String formatDelayLabel(long delayMs) {
        if (delayMs == 0L) return "0.0s";
        double sec = delayMs / 1000.0;
        return String.format(Locale.US, "%+.1fs", sec);
    }

    private void showExternalSubtitleDelayMenu(
            final String siteKey,
            final String videoKey,
            final SubtitlePreferenceStore.ExternalBinding binding) {
        if (binding == null || binding.localPath.isEmpty() || a.player == null) return;
        final long[] offsets = {-2000L, -1000L, -500L, 0L, 500L, 1000L, 2000L};
        final String[] opts = {
            "提前 2.0 秒（-2.0s）",
            "提前 1.0 秒（-1.0s）",
            "提前 0.5 秒（-0.5s）",
            "恢复原始时间轴（0.0s）",
            "延后 0.5 秒（+0.5s）",
            "延后 1.0 秒（+1.0s）",
            "延后 2.0 秒（+2.0s）",
        };
        int curIdx = 3;
        for (int i = 0; i < offsets.length; i++) {
            if (offsets[i] == binding.delayMs) {
                curIdx = i;
                break;
            }
        }
        host.choose(
                "外挂字幕时间轴微调（当前 " + formatDelayLabel(binding.delayMs) + "）",
                opts,
                curIdx,
                idx -> {
                    final long targetDelay = offsets[idx];
                    final SubtitlePreferenceStore.ExternalBinding updated =
                            binding.withDelay(targetDelay);
                    saveExternalSubtitleBinding(siteKey, videoKey, updated);
                    com.poixtig.kino.core.KinoExecutors.executeIo(
                            () -> {
                                try {
                                    android.net.Uri shiftedUri =
                                            KinoOnlineSubtitleClient.applyDelayToSavedFile(
                                                    a,
                                                    new java.io.File(binding.localPath),
                                                    binding.format,
                                                    targetDelay);
                                    String mime =
                                            KinoOnlineSubtitleClient.mimeForFormat(binding.format);
                                    a.ui.post(
                                            () -> {
                                                if (a.isFinishing()
                                                        || a.isDestroyed()
                                                        || a.player == null) {
                                                    return;
                                                }
                                                a.player.addExternalSubtitle(
                                                        shiftedUri, binding.title, mime);
                                                a.toast(
                                                        "字幕时间轴已调整："
                                                                + formatDelayLabel(targetDelay));
                                            });
                                } catch (Throwable err) {
                                    a.ui.post(() -> a.toast("字幕时间轴调整失败：" + err.getMessage()));
                                }
                            });
                },
                this::subtitleQuickMenu);
    }

}
