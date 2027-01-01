// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.net.Uri
import com.poixtig.kino.core.KinoExecutors
import java.io.File
import java.util.Collections
import java.util.Locale
import java.util.regex.Pattern

/**
 * Combined subtitle/audio track menus and per-series track preference memory extracted from
 * [PlaybackControls].
 */
internal class PlaybackTrackController(private val host: PlaybackControls) {
    private var autoMountedExternalKey: String = ""
    private val a: MainActivity = host.a

    fun subtitleQuickMenu() {
        val activePlayer = a.player
        val rawTracks: List<String> =
            if (activePlayer != null && a.prepared) activePlayer.trackLabels(3) else Collections.emptyList()
        val labels = ArrayList<String>()
        labels.add("关闭字幕")
        var selectedIdx = 0
        for (k in rawTracks.indices) {
            var raw = rawTracks[k]
            if (raw != null && raw.startsWith("✓")) {
                selectedIdx = 1 + k
                raw = RX_CHECK_PREFIX.matcher(raw).replaceFirst("")
            }
            labels.add(raw)
        }
        val trackEnd = labels.size
        labels.add("字幕外观与排版")
        val curSiteKey = host.site?.key ?: ""
        val curVideoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        val activeExt = readExternalSubtitleBinding(curSiteKey, curVideoKey)
        val hasExtDelayOption = activeExt != null && !activeExt.localPath.isNullOrEmpty()
        val mpvPlayer = a.player as? MpvPlayer
        val hasMpvDelayOption = !hasExtDelayOption && mpvPlayer != null && a.prepared

        labels.add("在线搜索 / 扫码传字幕…（4 源聚合）")
        if (hasExtDelayOption && activeExt != null) {
            val delayStr = formatDelayLabel(activeExt.delayMs)
            labels.add("字幕时间轴微调 · 当前 $delayStr（±0.5s）")
        } else if (hasMpvDelayOption && mpvPlayer != null) {
            val delayStr = formatDelayLabel(mpvPlayer.getSubtitleDelayMs())
            labels.add("字幕时间轴微调 · 当前 $delayStr（±0.5s 实时）")
        }
        labels.add("导入字幕文件…（本集）")
        var menuTitle = "字幕（本剧记忆）"
        val mp = a.player as? MoviePlayer
        if (mp != null && rawTracks.size <= 1) {
            val posMs = runCatching { mp.getCurrentPosition().toLong() }.getOrDefault(0L)
            menuTitle =
                if (rawTracks.isEmpty()) {
                    if (posMs < 2500L) {
                        "字幕（正在解析内嵌字幕 · 可在线搜索）"
                    } else {
                        "字幕（本源无内嵌字幕 · 可在线搜索）"
                    }
                } else {
                    "字幕（本源仅内嵌 1 条 · 可在线搜索）"
                }
        }
        host.choose(
            menuTitle,
            labels.toTypedArray(),
            selectedIdx,
        ) { i ->
            when {
                i == 0 -> selectAndRememberSubtitle(-2, null)
                i < trackEnd -> selectAndRememberSubtitle(i - 1, labels[i])
                i == trackEnd -> PlaybackControls.showSubtitleAdjuster(a, host.subtitle) { host.applySubtitleStyle() }
                i == trackEnd + 1 -> searchOnlineSubtitles { subtitleQuickMenu() }
                hasExtDelayOption && i == trackEnd + 2 ->
                    showExternalSubtitleDelayMenu(curSiteKey, curVideoKey, activeExt, 2)
                hasMpvDelayOption && mpvPlayer != null && i == trackEnd + 2 ->
                    showMpvSubtitleDelayStepper(mpvPlayer, 2)
                else -> a.pickSubtitle()
            }
        }
    }

    fun tracks(type: Int) {
        if (type == 3) {
            subtitleQuickMenu()
            return
        }
        val player = a.player
        if (player == null || !a.prepared) {
            host.message("请等待视频开始播放。")
            return
        }
        val tracks = player.trackLabels(type)
        val labels = ArrayList<String>()
        var selectedIdx = 0
        val singleAudioOnly = type == 1 && tracks.size == 1
        if (singleAudioOnly) {
            val first = tracks[0]
            val clean = if (first == null) "默认音轨" else RX_CHECK_PREFIX.matcher(first).replaceFirst("")
            labels.add("当前音轨 · $clean")
            selectedIdx = 0
        } else {
            labels.add("自动选择默认音轨")
            for (k in tracks.indices) {
                var raw = tracks[k]
                if (raw != null && raw.startsWith("✓")) {
                    selectedIdx = 1 + k
                    raw = RX_CHECK_PREFIX.matcher(raw).replaceFirst("")
                }
                labels.add(raw)
            }
        }
        val trackOptionCount = labels.size
        val audioPref = a.prefs?.getInt(Prefs.AUDIO_TRACK_PREFERENCE, 0) ?: 0
        val audioPrefText =
            when (audioPref) {
                SubtitlePreferenceStore.AUDIO_PREF_CHINESE -> "优先中文 / 国语"
                SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL -> "优先原声 / 默认"
                else -> "智能默认"
            }
        labels.add("自动选轨策略：$audioPrefText（以后播放沿用）")
        val swAudio = a.prefs?.getBoolean(Prefs.SOFTWARE_AUDIO, false) ?: false
        labels.add("兼容音频解码：${if (swAudio) "已开启" else "关闭"}（以后播放沿用）")
        labels.add("音量增益 · ${host.volumeBoostSummary()}（以后播放沿用）")
        labels.add("音效模式 · 设置（以后播放沿用）")
        host.choose(
            "音轨（本剧记忆）",
            labels.toTypedArray(),
            selectedIdx,
        ) { i ->
            when {
                i < trackOptionCount -> {
                    if (singleAudioOnly) return@choose
                    if (type == 1) {
                        if (i == 0) {
                            selectAndRememberAudio(-1, null)
                        } else {
                            val picked = labels[i]
                            if (picked != null && picked.contains("需兼容解码") && !swAudio) {
                                saveSeriesAudioPreference(i - 1, picked.replace(" (需兼容解码)", ""))
                                a.prefs?.edit()?.putBoolean(Prefs.SOFTWARE_AUDIO, true)?.apply()
                                a.toast("已自动开启兼容音频解码并切换音轨…")
                                host.reload(true)
                                return@choose
                            }
                            selectAndRememberAudio(i - 1, picked)
                        }
                    } else {
                        a.player?.selectTrack(type, if (i == 0) -1 else i - 1)
                    }
                }
                i == trackOptionCount -> {
                    val nextPref = (audioPref + 1) % 3
                    a.prefs?.edit()?.putInt(Prefs.AUDIO_TRACK_PREFERENCE, nextPref)?.apply()
                    val nextName =
                        when (nextPref) {
                            SubtitlePreferenceStore.AUDIO_PREF_CHINESE -> "优先中文 / 国语"
                            SubtitlePreferenceStore.AUDIO_PREF_ORIGINAL -> "优先原声 / 默认"
                            else -> "智能默认"
                        }
                    a.toast("自动选轨策略已切换为：$nextName")
                    host.audioPrefAppliedForEpisode = false
                    applyPreferredAudioIfNeeded()
                }
                i == trackOptionCount + 1 -> {
                    a.prefs?.edit()?.putBoolean(Prefs.SOFTWARE_AUDIO, !swAudio)?.apply()
                    host.reload(true)
                }
                i == trackOptionCount + 2 -> host.volumeBoost { tracks(type) }
                else -> host.soundEffect { tracks(type) }
            }
        }
    }

    private fun readSeriesSubtitlePreference(): SubtitlePreferenceStore.Selection? {
        val site = host.site ?: return null
        if ("live" == site.key) return null
        val videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        if (videoKey.isEmpty()) return null
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivate(site.key, videoKey)
        }
        return com.poixtig.kino.data.KinoTrackPreferenceRepository.getSubtitle(a, site.key, videoKey)
    }

    private fun saveSeriesSubtitlePreference(trackIndex: Int, rawLabel: String?) {
        val site = host.site ?: return
        if ("live" == site.key) return
        val videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        if (videoKey.isEmpty()) return
        val sel =
            if (trackIndex == -2) {
                SubtitlePreferenceStore.Selection(true, -2, "")
            } else {
                SubtitlePreferenceStore.Selection(false, trackIndex, rawLabel)
            }
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivate(site.key, videoKey, sel)
            return
        }
        com.poixtig.kino.data.KinoTrackPreferenceRepository.putSubtitle(a, site.key, videoKey, sel)
    }

    fun selectAndRememberSubtitle(trackIndex: Int, rawLabel: String?) {
        host.subtitlePrefAppliedForEpisode = true
        val activePlayer = a.player
        if (activePlayer != null && a.prepared) {
            activePlayer.selectTrack(3, trackIndex)
        }
        saveSeriesSubtitlePreference(trackIndex, rawLabel)
    }

    private fun readSeriesAudioPreference(): SubtitlePreferenceStore.Selection? {
        val site = host.site ?: return null
        if ("live" == site.key) return null
        val videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        if (videoKey.isEmpty()) return null
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivateAudio(site.key, videoKey)
        }
        return com.poixtig.kino.data.KinoTrackPreferenceRepository.getAudio(a, site.key, videoKey)
    }

    private fun saveSeriesAudioPreference(trackIndex: Int, rawLabel: String?) {
        val site = host.site ?: return
        if ("live" == site.key) return
        val videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        if (videoKey.isEmpty()) return
        if (trackIndex < 0) {
            if (a.privateMode) {
                SubtitlePreferenceStore.removePrivateAudio(site.key, videoKey)
            } else {
                com.poixtig.kino.data.KinoTrackPreferenceRepository.removeAudio(a, site.key, videoKey)
            }
            return
        }
        val sel = SubtitlePreferenceStore.Selection(false, trackIndex, rawLabel)
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateAudio(site.key, videoKey, sel)
            return
        }
        com.poixtig.kino.data.KinoTrackPreferenceRepository.putAudio(a, site.key, videoKey, sel)
    }

    fun selectAndRememberAudio(trackIndex: Int, rawLabel: String?) {
        host.audioPrefAppliedForEpisode = true
        saveSeriesAudioPreference(trackIndex, rawLabel)
        val activePlayer = a.player
        if (activePlayer != null && a.prepared) {
            activePlayer.selectTrack(1, trackIndex)
            if (trackIndex < 0) {
                host.audioPrefAppliedForEpisode = false
                applyPreferredAudioIfNeeded()
            }
        }
    }

    fun onPlayerTextTracksChanged() {
        applyRememberedSubtitleIfNeeded()
    }

    fun onPlayerAudioTracksChanged() {
        applyPreferredAudioIfNeeded()
    }

    fun applyRememberedSubtitleIfNeeded() {
        val player = a.player
        val site = host.site
        if (host.subtitlePrefAppliedForEpisode || player == null || site == null || "live" == site.key) {
            return
        }
        if (tryAutoMountSavedExternalSubtitle()) {
            return
        }
        val saved = readSeriesSubtitlePreference()
        if (saved != null && saved.disabled) {
            host.subtitlePrefAppliedForEpisode = true
            player.selectTrack(3, -2)
            return
        }
        val labels = player.trackLabels(3)
        if (labels == null || labels.isEmpty()) {
            return
        }
        if (saved != null) {
            val matched = SubtitlePreferenceStore.matchTrackIndex(saved, labels)
            if (matched >= 0) {
                host.subtitlePrefAppliedForEpisode = true
                val current = labels[matched]
                if (current == null || !current.trim().startsWith("✓")) {
                    player.selectTrack(3, matched)
                    notifyAutoTrackSelection("本剧记忆字幕", current)
                }
            }
            return
        }
        host.subtitlePrefAppliedForEpisode = true
        val autoSub = SubtitlePreferenceStore.pickBestSubtitleTrack(labels)
        if (autoSub >= 0) {
            val current = labels[autoSub]
            if (current == null || !current.trim().startsWith("✓")) {
                player.selectTrack(3, autoSub)
                notifyAutoTrackSelection("字幕", current)
            }
        }
    }

    private fun notifyAutoTrackSelection(kind: String, rawLabel: String?) {
        if (a.isFinishing || a.isDestroyed) return
        var clean =
            if (rawLabel == null) "" else RX_CHECK_PREFIX.matcher(rawLabel).replaceFirst("").trim()
        if (clean.length > 24) clean = clean.substring(0, 23) + "…"
        val msg = if (clean.isEmpty()) "已自动匹配$kind" else "已自动匹配$kind · $clean"
        a.toast(msg)
    }

    fun applyPreferredAudioIfNeeded() {
        val player = a.player
        val site = host.site
        if (host.audioPrefAppliedForEpisode || player == null || site == null || "live" == site.key) {
            return
        }
        val labels = player.trackLabels(1)
        if (labels == null || labels.isEmpty()) {
            return
        }
        val saved = readSeriesAudioPreference()
        if (saved != null && !saved.disabled) {
            val matched = SubtitlePreferenceStore.matchTrackIndex(saved, labels)
            if (matched >= 0) {
                host.audioPrefAppliedForEpisode = true
                val current = labels[matched]
                if (current == null || !current.trim().startsWith("✓")) {
                    player.selectTrack(1, matched)
                    notifyAutoTrackSelection("本剧记忆音轨", current)
                }
                return
            }
        }
        host.audioPrefAppliedForEpisode = true
        val prefMode =
            a.prefs?.getInt(
                Prefs.AUDIO_TRACK_PREFERENCE,
                SubtitlePreferenceStore.AUDIO_PREF_SMART,
            ) ?: SubtitlePreferenceStore.AUDIO_PREF_SMART
        if (prefMode == SubtitlePreferenceStore.AUDIO_PREF_SMART &&
            player is MoviePlayer &&
            player.didAutoSwitch32BitAudio()
        ) {
            return
        }
        val video = host.video
        val ov = try {
            SeriesScrapeStore.load(a, site.key, video?.id ?: "", video?.title ?: "")
        } catch (_: Throwable) {
            null
        }
        val tmdbId = when {
            ov != null && "tmdb".equals(ov.metadataSource, ignoreCase = true) && ov.subjectId.isNotBlank() -> ov.subjectId
            video != null && video.tmdbSeriesId.isNotBlank() -> video.tmdbSeriesId
            else -> ""
        }
        val cachedTmdbOrigLang = TvTmdbArtworkClient.peekCachedOriginalLanguage(tmdbId)
        val expectedOrigLangs = KinoOriginalAudioPolicy.resolveExpectedOriginalLanguages(
            video = video,
            overrideRecord = ov,
            tmdbOriginalLanguage = cachedTmdbOrigLang,
        )
        if (player is MpvPlayer) {
            player.setExpectedOriginalAudioLanguages(expectedOrigLangs)
        }
        val autoAudio = SubtitlePreferenceStore.pickBestAudioTrack(labels, prefMode, expectedOrigLangs)
        if (autoAudio >= 0) {
            val current = labels[autoAudio]
            if (current == null || !current.trim().startsWith("✓")) {
                player.selectTrack(1, autoAudio)
                notifyAutoTrackSelection("音轨", current)
            }
        }
    }

    private fun searchOnlineSubtitles(back: Runnable) {
        val player = a.player
        if (player == null || !a.prepared) {
            a.toast("请等待视频开始播放")
            return
        }
        val rawTitle = host.video?.title?.trim() ?: ""
        var query = TvSeriesScraper.cleanWorkTitle(rawTitle)
        if (query.isEmpty()) query = rawTitle
        val epName = a.activeEpisode?.name
        if (query.isEmpty() && epName != null) {
            query = TvSeriesScraper.cleanWorkTitle(epName.trim())
        }
        var imdbId = ""
        var season = 0
        var episode = 0
        var matchedClean = ""
        try {
            val siteKey = host.site?.key ?: ""
            val videoId = host.video?.id ?: ""
            val ov = SeriesScrapeStore.load(a, siteKey, videoId, rawTitle)
            if (ov?.matchedTitle != null && ov.matchedTitle.trim().isNotEmpty()) {
                matchedClean = TvSeriesScraper.cleanWorkTitle(ov.matchedTitle.trim())
                query = matchedClean
            }
            val video = host.video
            if (video != null) {
                if (video.imdbSeriesId != null && RX_IMDB_ID.matcher(video.imdbSeriesId).matches()) {
                    imdbId = video.imdbSeriesId.trim()
                }
                val parsed = TvSeriesScraper.parseScrapeQuery(rawTitle)
                if (parsed.seasonNumber > 0) season = parsed.seasonNumber
                if (season <= 0) season = TvSeriesScraper.inferVideoSeasonNumber(video)
            }
            val epName = a.activeEpisode?.name
            if (epName != null) {
                val m = RX_SXXEXX.matcher(epName)
                if (m.find()) {
                    season = m.group(1)?.toInt() ?: season
                    episode = m.group(2)?.toInt() ?: episode
                }
            }
        } catch (_: Throwable) {
        }
        val upperQuery = query.uppercase(Locale.ROOT)
        if (season > 0 && episode > 0 && !upperQuery.contains("S0") && !upperQuery.contains("S1")) {
            query += String.format(Locale.US, " S%02dE%02d", season, episode)
        }
        var videoDurationMs = 0L
        try {
            val dur = player.getDuration()
            if (dur > 0) videoDurationMs = dur.toLong()
        } catch (_: Throwable) {
        }
        val quickQueries =
            KinoOnlineSubtitleClient.buildQuickQueries(
                TvSeriesScraper.cleanWorkTitle(rawTitle),
                matchedClean,
                "",
                season,
                episode,
            )
        val siteKeyFinal = host.site?.key ?: ""
        val videoKeyFinal = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        val cacheKey = "$siteKeyFinal|$videoKeyFinal"
        val currentSaved = readExternalSubtitleBinding(siteKeyFinal, videoKeyFinal)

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
            object : TvOnlineSubtitleDialog.Callback {
                override fun onMounted(
                    picked: KinoOnlineSubtitleClient.Result,
                    subUri: Uri,
                    mime: String,
                    fromPhoneUpload: Boolean,
                ) {
                    val curPlayer = a.player
                    if (curPlayer == null || a.isFinishing || a.isDestroyed) return
                    autoMountedExternalKey = cacheKey
                    host.subtitlePrefAppliedForEpisode = true
                    curPlayer.addExternalSubtitle(subUri, picked.title, mime)
                    val localPath = if ("file" == subUri.scheme) subUri.path ?: "" else ""
                    val binding =
                        SubtitlePreferenceStore.ExternalBinding(
                            picked.title,
                            picked.provider,
                            picked.url,
                            picked.format,
                            picked.langLabel,
                            localPath,
                            System.currentTimeMillis(),
                        )
                    saveExternalSubtitleBinding(siteKeyFinal, videoKeyFinal, binding)
                    when {
                        fromPhoneUpload -> a.toast("已保存并挂载手机上传字幕：${picked.title}")
                        !a.privateMode && CloudSyncDialog.isConfigured(a) ->
                            a.toast("已挂载并自动同步字幕：${picked.langLabel}")
                        else -> a.toast("已保存并挂载字幕：${picked.langLabel}")
                    }
                }

                override fun onClearSaved() {
                    clearExternalSubtitleBinding(siteKeyFinal, videoKeyFinal)
                    autoMountedExternalKey = ""
                    a.toast("已清除本片外挂字幕记忆")
                }
            },
        )
    }

    private fun readExternalSubtitleBinding(
        siteKey: String?,
        videoKey: String,
    ): SubtitlePreferenceStore.ExternalBinding? {
        if (siteKey.isNullOrEmpty() || "live" == siteKey) return null
        if (a.privateMode) {
            return SubtitlePreferenceStore.getPrivateExternalBinding(siteKey, videoKey)
        }
        return com.poixtig.kino.data.KinoTrackPreferenceRepository.getExternalBinding(a, siteKey, videoKey)
    }

    private fun saveExternalSubtitleBinding(
        siteKey: String?,
        videoKey: String,
        binding: SubtitlePreferenceStore.ExternalBinding?,
    ) {
        if (siteKey.isNullOrEmpty() || "live" == siteKey || binding == null) {
            return
        }
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateExternalBinding(siteKey, videoKey, binding)
            return
        }
        com.poixtig.kino.data.KinoTrackPreferenceRepository.putExternalBinding(a, siteKey, videoKey, binding)
        if (!binding.url.isNullOrEmpty()) {
            CloudSyncDialog.scheduleAutoPush(a, true)
        }
    }

    private fun clearExternalSubtitleBinding(siteKey: String?, videoKey: String) {
        if (siteKey.isNullOrEmpty() || "live" == siteKey) return
        if (a.privateMode) {
            SubtitlePreferenceStore.setPrivateExternalBinding(siteKey, videoKey, null)
            return
        }
        com.poixtig.kino.data.KinoTrackPreferenceRepository.removeExternalBinding(a, siteKey, videoKey)
        CloudSyncDialog.scheduleAutoPush(a, true)
    }

    private fun tryAutoMountSavedExternalSubtitle(): Boolean {
        val siteKey = host.site?.key
        if (siteKey.isNullOrEmpty() || "live" == siteKey) {
            return false
        }
        val videoKey = VideoSkipStore.videoKeyFrom(host.video, a.activeEpisode)
        val cacheKey = "$siteKey|$videoKey"
        if (cacheKey == autoMountedExternalKey) {
            return false
        }
        val saved = readExternalSubtitleBinding(siteKey, videoKey) ?: return false
        autoMountedExternalKey = cacheKey
        host.subtitlePrefAppliedForEpisode = true
        val mime = KinoOnlineSubtitleClient.mimeForFormat(saved.format)

        if (!saved.localPath.isNullOrEmpty()) {
            val f = File(saved.localPath)
            if (f.isFile && f.length() > 0L) {
                var mountUri = Uri.fromFile(f)
                if (saved.delayMs != 0L) {
                    try {
                        mountUri =
                            KinoOnlineSubtitleClient.applyDelayToSavedFile(
                                a,
                                f,
                                saved.format,
                                saved.delayMs,
                            )
                    } catch (_: Throwable) {
                    }
                }
                a.player?.addExternalSubtitle(mountUri, saved.title, mime)
                notifyAutoTrackSelection("记忆外挂字幕", saved.title)
                return true
            }
        }
        if (!saved.url.isNullOrEmpty()) {
            val refetch =
                KinoOnlineSubtitleClient.Result(
                    saved.title,
                    saved.langLabel,
                    KinoOnlineSubtitleClient.LANG_ALL,
                    saved.format,
                    saved.url,
                    saved.provider,
                    0L,
                    100,
                )
            KinoExecutors.executeIo {
                try {
                    val subUri = KinoOnlineSubtitleClient.downloadToPersistent(a, refetch)
                    val newPath =
                        if (subUri != null && "file" == subUri.scheme) subUri.path ?: "" else ""
                    val refreshed =
                        SubtitlePreferenceStore.ExternalBinding(
                            saved.title,
                            saved.provider,
                            saved.url,
                            saved.format,
                            saved.langLabel,
                            newPath,
                            saved.updatedAt,
                        )
                    a.ui.post {
                        val activePlayer = a.player
                        if (a.isFinishing || a.isDestroyed || activePlayer == null) {
                            return@post
                        }
                        saveExternalSubtitleBinding(siteKey, videoKey, refreshed)
                        activePlayer.addExternalSubtitle(subUri, saved.title, mime)
                        notifyAutoTrackSelection("云同步字幕", saved.title)
                    }
                } catch (_: Throwable) {
                }
            }
            return true
        }
        return false
    }

    private fun showExternalSubtitleDelayMenu(
        siteKey: String,
        videoKey: String,
        binding: SubtitlePreferenceStore.ExternalBinding?,
        initialFocus: Int = 2,
    ) {
        if (binding == null || binding.localPath.isNullOrEmpty() || a.player == null) return
        val deltas = longArrayOf(-2000L, -500L, 0L, 500L, 2000L)
        val opts =
            arrayOf(
                "提前 2.0 秒（-2.0s）",
                "提前 0.5 秒（-0.5s · 连续微调）",
                "归零恢复原始时间轴（0.0s）",
                "延后 0.5 秒（+0.5s · 连续微调）",
                "延后 2.0 秒（+2.0s）",
            )
        host.choose(
            "外挂字幕时间轴微调 · 当前 ${formatDelayLabel(binding.delayMs)}",
            opts,
            initialFocus.coerceIn(0, opts.lastIndex),
            { idx ->
                val targetDelay =
                    if (idx == 2) 0L else (binding.delayMs + deltas[idx]).coerceIn(-10000L, 10000L)
                val updated = binding.withDelay(targetDelay)
                saveExternalSubtitleBinding(siteKey, videoKey, updated)
                KinoExecutors.executeIo {
                    try {
                        val shiftedUri =
                            KinoOnlineSubtitleClient.applyDelayToSavedFile(
                                a,
                                File(binding.localPath),
                                binding.format,
                                targetDelay,
                            )
                        val mime = KinoOnlineSubtitleClient.mimeForFormat(binding.format)
                        a.ui.post {
                            val activePlayer = a.player
                            if (a.isFinishing || a.isDestroyed || activePlayer == null) {
                                return@post
                            }
                            activePlayer.addExternalSubtitle(shiftedUri, binding.title, mime)
                            a.toast("字幕时间轴：${formatDelayLabel(targetDelay)}")
                            showExternalSubtitleDelayMenu(siteKey, videoKey, updated, idx)
                        }
                    } catch (err: Throwable) {
                        a.ui.post {
                            if (!a.isFinishing && !a.isDestroyed) {
                                a.toast("字幕时间轴调整失败：${err.message}")
                            }
                        }
                    }
                }
            },
            { subtitleQuickMenu() },
        )
    }

    private fun showMpvSubtitleDelayStepper(mpv: MpvPlayer, initialFocus: Int = 2) {
        if (a.player !== mpv || !a.prepared) return
        val curDelay = mpv.getSubtitleDelayMs()
        val deltas = longArrayOf(-2000L, -500L, 0L, 500L, 2000L)
        val opts =
            arrayOf(
                "提前 2.0 秒（-2.0s）",
                "提前 0.5 秒（-0.5s · 连续微调）",
                "归零恢复原始时间轴（0.0s）",
                "延后 0.5 秒（+0.5s · 连续微调）",
                "延后 2.0 秒（+2.0s）",
            )
        host.choose(
            "字幕时间轴实时微调 · 当前 ${formatDelayLabel(curDelay)}",
            opts,
            initialFocus.coerceIn(0, opts.lastIndex),
            { idx ->
                val targetDelay =
                    if (idx == 2) 0L else (curDelay + deltas[idx]).coerceIn(-10000L, 10000L)
                mpv.setSubtitleDelayMs(targetDelay)
                a.toast("字幕时间轴：${formatDelayLabel(targetDelay)}")
                showMpvSubtitleDelayStepper(mpv, idx)
            },
            { subtitleQuickMenu() },
        )
    }

    companion object {
        private val RX_SXXEXX = Pattern.compile("(?i)S(\\d{1,2})E(\\d{1,3})")
        private val RX_CHECK_PREFIX = Pattern.compile("^✓\\s*")
        private val RX_IMDB_ID = Pattern.compile("tt[0-9]{5,12}")

        private fun formatDelayLabel(delayMs: Long): String {
            if (delayMs == 0L) return "0.0s"
            val sec = delayMs / 1000.0
            return String.format(Locale.US, "%+.1fs", sec)
        }
    }
}
