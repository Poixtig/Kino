package com.pilipala.marcomovie;

import android.view.*;
import android.widget.*;

import java.util.*;

/**
 * Combined subtitle/audio track menus and per-series track preference memory extracted from
 * {@link PlaybackControls}.
 */
final class PlaybackTrackController {
    private final PlaybackControls host;
    private final MainActivity a;

    PlaybackTrackController(PlaybackControls host) {
        this.host = host;
        this.a = host.a;
    }

    void tracksCombinedMenu() {
        tracksCombinedMenu(0, null);
    }

    void tracksCombinedMenu(int initialFocusIndex, Runnable onCancelBack) {
        List<String> rawSubs =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(3)
                        : Collections.emptyList();
        List<String> rawAudios =
                (a.player != null && a.prepared)
                        ? a.player.trackLabels(1)
                        : Collections.emptyList();

        List<PlayerBubble.Row> rows = new ArrayList<>();
        final List<String> subCleanLabels = new ArrayList<>();
        int nextIdx = 0;

        // Section 1: Subtitles
        rows.add(PlayerBubble.Row.header("字幕（本剧记忆）"));
        boolean anySubChecked = false;
        for (String raw : rawSubs) {
            if (raw != null && raw.startsWith("✓")) {
                anySubChecked = true;
                break;
            }
        }
        final int subOffIdx = nextIdx++;
        rows.add(PlayerBubble.Row.item(subOffIdx, "关闭字幕", !anySubChecked));
        final int subTrackStart = nextIdx;
        int activeSubIdx = subOffIdx;
        for (int k = 0; k < rawSubs.size(); k++) {
            String raw = rawSubs.get(k);
            boolean checked = raw != null && raw.startsWith("✓");
            String clean = raw == null ? "" : raw.replaceFirst("^✓\\s*", "");
            subCleanLabels.add(clean);
            if (checked) activeSubIdx = nextIdx;
            rows.add(PlayerBubble.Row.item(nextIdx++, clean, checked));
        }
        final int subTrackEnd = nextIdx;
        final int subAdjustIdx = nextIdx++;
        rows.add(PlayerBubble.Row.item(subAdjustIdx, "字幕大小与位置（播放中预览 · 以后播放沿用）", false));
        final int subStyleIdx = nextIdx++;
        rows.add(
                PlayerBubble.Row.item(
                        subStyleIdx, "字幕样式 · " + host.subtitleStyleLabel() + "（以后播放沿用）", false));
        final int subOnlineIdx = nextIdx++;
        rows.add(PlayerBubble.Row.item(subOnlineIdx, "在线搜索字幕…（OpenSubtitles）", false));
        final int subImportIdx = nextIdx++;
        rows.add(PlayerBubble.Row.item(subImportIdx, "导入字幕文件…（本集）", false));

        // Section 2: Audio tracks
        rows.add(PlayerBubble.Row.header("音轨（本剧记忆）"));
        final List<String> audioCleanLabels = new ArrayList<>();
        final int audioAutoIdx;
        final int audioTrackStart;
        final int audioTrackEnd;
        final boolean singleAudioOnly = rawAudios.size() == 1;
        if (rawAudios.isEmpty()) {
            audioAutoIdx = -1;
            audioTrackStart = nextIdx;
            audioTrackEnd = nextIdx;
            rows.add(
                    PlayerBubble.Row.item(
                            nextIdx++,
                            (a.player != null && a.prepared) ? "当前音轨 · 默认音轨" : "等待视频就绪后读取音轨",
                            true));
        } else if (singleAudioOnly) {
            audioAutoIdx = -1;
            String clean =
                    rawAudios.get(0) == null ? "默认音轨" : rawAudios.get(0).replaceFirst("^✓\\s*", "");
            audioCleanLabels.add(clean);
            audioTrackStart = nextIdx;
            rows.add(PlayerBubble.Row.item(nextIdx++, "当前音轨 · " + clean, true));
            audioTrackEnd = nextIdx;
        } else {
            boolean anyAudioChecked = false;
            for (String raw : rawAudios) {
                if (raw != null && raw.startsWith("✓")) {
                    anyAudioChecked = true;
                    break;
                }
            }
            audioAutoIdx = nextIdx++;
            rows.add(PlayerBubble.Row.item(audioAutoIdx, "自动选择默认音轨", !anyAudioChecked));
            audioTrackStart = nextIdx;
            for (int k = 0; k < rawAudios.size(); k++) {
                String raw = rawAudios.get(k);
                boolean checked = raw != null && raw.startsWith("✓");
                String clean = raw == null ? "" : raw.replaceFirst("^✓\\s*", "");
                audioCleanLabels.add(clean);
                rows.add(PlayerBubble.Row.item(nextIdx++, clean, checked));
            }
            audioTrackEnd = nextIdx;
        }
        int audioPref = a.prefs.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0);
        String audioPrefText =
                audioPref == SubtitlePreferenceStore.AUDIO_PREF_CHINESE
                        ? "优先中文 / 国语"
                        : audioPref == SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL
                                ? "优先原声 / 默认"
                                : "智能默认";
        final int audioPrefIdx = nextIdx++;
        rows.add(
                PlayerBubble.Row.item(
                        audioPrefIdx, "自动选轨策略 · " + audioPrefText + "（以后播放沿用）", false));

        int focusTarget = initialFocusIndex > 0 ? initialFocusIndex : activeSubIdx;
        host.showStructuredBubble(
                "字幕 / 音轨",
                a.player instanceof MpvPlayer && !((MpvPlayer) a.player).hasTrackSnapshot()
                        ? "正在读取轨道，稍后可重新打开"
                        : "",
                rows,
                focusTarget,
                i -> {
                    if (i == subOffIdx) {
                        selectAndRememberSubtitle(-2, null);
                    } else if (i >= subTrackStart && i < subTrackEnd) {
                        int k = i - subTrackStart;
                        selectAndRememberSubtitle(k, subCleanLabels.get(k));
                    } else if (i == subAdjustIdx) {
                        PlaybackControls.showSubtitleAdjuster(a, host.subtitle, host::applySubtitleStyle);
                    } else if (i == subStyleIdx) {
                        int cur = Prefs.clampSubtitleStyle(a.prefs.getInt(Prefs.SUBTITLE_STYLE, 0));
                        host.choose(
                                "字幕样式（以后播放沿用）",
                                SubtitleOverlayView.STYLE_LABELS,
                                cur,
                                sIdx -> {
                                    a.prefs.edit().putInt(Prefs.SUBTITLE_STYLE, sIdx).apply();
                                    host.applySubtitleStyle();
                                },
                                () -> tracksCombinedMenu(subStyleIdx, onCancelBack));
                    } else if (i == subOnlineIdx) {
                        searchOnlineSubtitles(() -> tracksCombinedMenu(subOnlineIdx, onCancelBack));
                    } else if (i == subImportIdx) {
                        a.pickSubtitle();
                    } else if (audioAutoIdx >= 0 && i == audioAutoIdx) {
                        selectAndRememberAudio(-1, null);
                    } else if (i >= audioTrackStart && i < audioTrackEnd) {
                        if (!singleAudioOnly) {
                            int k = i - audioTrackStart;
                            selectAndRememberAudio(k, audioCleanLabels.get(k));
                        }
                    } else if (i == audioPrefIdx) {
                        int nextPref = (audioPref + 1) % 3;
                        a.prefs.edit().putInt(Prefs.AUDIO_TRACK_PREFERENCE, nextPref).apply();
                        String nextName =
                                nextPref == SubtitlePreferenceStore.AUDIO_PREF_CHINESE
                                        ? "优先中文 / 国语"
                                        : nextPref == SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL
                                                ? "优先原声 / 默认"
                                                : "智能默认";
                        a.toast("自动选轨策略已切换为：" + nextName + "（以后播放沿用）");
                        host.audioPrefAppliedForEpisode = false;
                        applyPreferredAudioIfNeeded();
                    }
                },
                "",
                true,
                onCancelBack);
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
                raw = raw.replaceFirst("^✓\\s*", "");
            }
            labels.add(raw);
        }
        final int trackEnd = labels.size();
        labels.add("字幕大小与位置（播放中预览 · 以后播放沿用）");
        labels.add("字幕颜色与样式 · " + host.subtitleStyleLabel() + "（以后播放沿用）");
        labels.add("在线搜索字幕…（OpenSubtitles）");
        labels.add("导入字幕文件…（本集）");
        host.choose(
                "字幕（本剧记忆）",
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
                    tracks.get(0) == null ? "默认音轨" : tracks.get(0).replaceFirst("^✓\\s*", "");
            labels.add("当前音轨 · " + clean);
            selectedIdx = 0;
        } else {
            labels.add("自动选择默认音轨");
            for (int k = 0; k < tracks.size(); k++) {
                String raw = tracks.get(k);
                if (raw != null && raw.startsWith("✓")) {
                    selectedIdx = 1 + k;
                    raw = raw.replaceFirst("^✓\\s*", "");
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
                                selectAndRememberAudio(i - 1, labels.get(i));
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
                || !a.prepared
                || host.site == null
                || "live".equals(host.site.key)) return;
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
                }
            }
            return;
        }
        // First open of a series without saved preference: automatically pick the best Chinese
        // subtitle so multi-language MKV / Web-DL releases do not require manual switching.
        host.subtitlePrefAppliedForEpisode = true;
        int autoSub = SubtitlePreferenceStore.pickBestSubtitleTrack(labels);
        if (autoSub >= 0) {
            a.player.selectTrack(3, autoSub);
        }
    }

    void applyPreferredAudioIfNeeded() {
        if (host.audioPrefAppliedForEpisode
                || a.player == null
                || !a.prepared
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
        int autoAudio = SubtitlePreferenceStore.pickBestAudioTrack(labels, prefMode);
        if (autoAudio >= 0) {
            a.player.selectTrack(1, autoAudio);
        }
    }

    private void searchOnlineSubtitles(Runnable back) {
        if (a.player == null || !a.prepared) {
            a.toast("请等待视频开始播放");
            return;
        }
        String query = a.activeVideo != null && a.activeVideo.title != null
                ? a.activeVideo.title.trim()
                : "";
        if (query.isEmpty() && a.activeEpisode != null && a.activeEpisode.name != null) {
            query = a.activeEpisode.name.trim();
        }
        if (query.isEmpty()) {
            a.toast("当前影片缺少片名，请先使用导入字幕文件");
            return;
        }
        final String finalQuery = query;
        a.toast("正在搜索在线字幕…");
        com.poixtig.kino.core.KinoExecutors.executeIo(
                () -> {
                    List<KinoOnlineSubtitleClient.Result> results =
                            KinoOnlineSubtitleClient.search(finalQuery, "");
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) return;
                                if (results.isEmpty()) {
                                    a.toast("未找到匹配的在线字幕，可尝试本地导入");
                                    if (back != null) back.run();
                                    return;
                                }
                                String[] items = new String[results.size()];
                                for (int i = 0; i < results.size(); i++) {
                                    items[i] = results.get(i).displayLabel();
                                }
                                host.choose(
                                        "在线字幕 · " + finalQuery,
                                        items,
                                        0,
                                        idx -> {
                                            KinoOnlineSubtitleClient.Result picked = results.get(idx);
                                            a.toast("正在下载并挂载字幕…");
                                            com.poixtig.kino.core.KinoExecutors.executeIo(
                                                    () -> {
                                                        try {
                                                            android.net.Uri subUri =
                                                                    KinoOnlineSubtitleClient.downloadToCache(a, picked);
                                                            String mime =
                                                                    KinoOnlineSubtitleClient.mimeForFormat(picked.format);
                                                            a.ui.post(
                                                                    () -> {
                                                                        if (a.player != null && !a.isFinishing()) {
                                                                            a.player.addExternalSubtitle(subUri, picked.title, mime);
                                                                            a.toast("已挂载在线字幕：" + picked.langLabel);
                                                                        }
                                                                    });
                                                        } catch (Throwable err) {
                                                            a.ui.post(() -> a.toast("字幕下载失败：" + err.getMessage()));
                                                        }
                                                    });
                                        },
                                        back);
                            });
                });
    }
}
