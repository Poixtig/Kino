// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.IOException

/** TV-only bridge. Reuses the existing player and never writes legacy skip seconds. */
internal class TvMarkerHost(
    @JvmField val a: MainActivity,
    @JvmField val controls: PlaybackControls,
) {
    @JvmField val context: TvSearchContext =
        TvSearchContext(a.config, a.privateMode, a.engineEpoch)
    @JvmField val line: Cms.Line? = a.activeLine
    @JvmField val episode: Cms.Episode? = a.activeEpisode
    @JvmField var repository: VideoMarkerRepository? = null
    @JvmField var document: VideoMarkerStore.Document? = null
    @JvmField var readFailed: Boolean = false
    @JvmField var legacyFallback: Boolean = false
    @JvmField var transaction: TvMarkerTransaction? = null
    @JvmField var overlay: TvV17MarkerOverlay? = null
    @JvmField var openingDownTime: Long = -1L

    fun valid(): Boolean =
        !VideoMarkerRepository.clearing() &&
            a.playbackControls === controls &&
            a.activeLine === line &&
            a.activeEpisode === episode &&
            !a.isFinishing &&
            !a.isDestroyed &&
            !a.switchingPrivacy &&
            context.matches(a.config, a.privateMode, a.engineEpoch)

    @Throws(IOException::class)
    private fun load(): VideoMarkerStore.Document {
        if (!valid()) throw IOException("播放上下文已改变")
        var repo = repository
        if (repo == null) {
            repo = VideoMarkerRepository.open(a, controls) { valid() }
            repository = repo
        }
        var doc = document
        if (doc == null) {
            doc = repo.read()
            document = doc
        }
        return doc
    }

    fun effective(intro: Boolean, duration: Long, legacyPosition: Long): Long {
        if (!valid()) return 0L
        if (legacyFallback) return legacyPosition
        if (readFailed) return 0L
        return try {
            val doc = load()
            val repo = repository ?: return 0L
            val position = VideoMarkerStore.effective(doc.field(repo.identity, intro), duration)
            if (position < 0) legacyPosition else position
        } catch (_: IOException) {
            readFailed = true
            a.toast("新标记无法读取，已保留原记录；片头/片尾工具可选择本次使用旧模式")
            0L
        }
    }

    fun canOpen(): Boolean =
        valid() &&
            a.isTvDevice() &&
            !a.isLive() &&
            !a.isCast() &&
            a.current != null &&
            a.current!!.player &&
            !a.miniMode &&
            a.prepared &&
            a.player != null &&
            a.foreground &&
            a.hasWindowFocus() &&
            !a.controlsVisible &&
            a.playbackLoading == null &&
            !a.seekGesture.active &&
            !controls.isUserSeeking() &&
            !controls.transitioning &&
            !controls.dialogOpen &&
            (a.appDialog == null || !a.appDialog!!.isShowing)

    fun open(event: KeyEvent?): Boolean {
        if (event == null ||
            event.action != KeyEvent.ACTION_DOWN ||
            event.repeatCount != 0 ||
            event.isCanceled ||
            !canOpen()
        ) {
            return false
        }
        val player = a.player ?: return false
        val screen = a.current
        val generation = a.generation
        val owner =
            TvMarkerTransaction.Valid {
                valid() &&
                    a.player === player &&
                    a.current === screen &&
                    a.generation == generation &&
                    a.foreground &&
                    a.hasWindowFocus() &&
                    a.prepared &&
                    !a.miniMode &&
                    a.playbackLoading == null &&
                    !controls.transitioning &&
                    !controls.dialogOpen &&
                    (a.appDialog == null || !a.appDialog!!.isShowing)
            }
        try {
            val revision = load().revision
            val repo = repository ?: throw IOException("标记仓库未就绪")
            val tx =
                TvMarkerTransaction(
                    object : TvMarkerTransaction.Player {
                        override fun position(): Long = player.getCurrentPosition().toLong()

                        override fun duration(): Long = player.getDuration().toLong()

                        override fun playing(): Boolean = player.isPlaying()

                        override fun pause() {
                            player.pause()
                            a.playing = false
                        }

                        override fun seek(position: Long) {
                            if (position > Int.MAX_VALUE) {
                                throw IllegalArgumentException("播放器时间范围不足")
                            }
                            controls.recordUserSeek(position.toInt())
                            player.seekTo(position.toInt())
                        }

                        override fun start() {
                            player.start()
                            a.playing = true
                        }
                    },
                    owner,
                )
            transaction = tx
            openingDownTime = event.downTime
            val ov =
                TvV17MarkerOverlay(
                    a,
                    object : TvV17MarkerOverlay.Listener {
                        override fun preview(position: Long) {
                            try {
                                transaction?.preview(position)
                            } catch (_: Exception) {
                                abort()
                                a.toast("预览位置失败，已保持暂停")
                            }
                        }

                        override fun confirm(intro: Boolean, position: Long, duration: Long) {
                            try {
                                val currentTx = transaction ?: throw IOException("标记会话已关闭")
                                currentTx.confirm(intro, position) { head, selected, observed ->
                                    repo.write(
                                        revision,
                                        head,
                                        VideoMarkerStore.Field(
                                            VideoMarkerStore.NODE,
                                            selected,
                                            observed,
                                        ),
                                    )
                                    document = repo.read()
                                    // Propagate series-level intro/outro seconds so subsequent
                                    // episodes inherit automatically!
                                    val seriesSec =
                                        computeSeriesCarryOverSeconds(head, selected, observed)
                                    if (seriesSec > 0) {
                                        PlaybackControls.setVideoSkip(
                                            a,
                                            controls.site,
                                            controls.video,
                                            head,
                                            seriesSec,
                                        )
                                    }
                                    controls.refreshMarkerPlaybackMode()
                                    controls.updateLabels()
                                }
                                a.toast("已保存${if (intro) "片头" else "片尾"}标记（本剧后续剧集自动延续）")
                                remove()
                            } catch (failure: Exception) {
                                if (transaction?.closed == true) {
                                    remove()
                                    a.toast("标记已保存，播放恢复失败，请手动继续")
                                    return
                                }
                                overlay?.failed("保存失败：${failure.message}")
                            }
                        }

                        override fun cancel() {
                            this@TvMarkerHost.cancel()
                        }
                    },
                )
            overlay = ov
            a.markerHost = this
            a.root!!.addView(ov, FrameLayout.LayoutParams(-1, -1))
            ov.frozen(tx.entry, tx.duration)
            ov.scopeLabel(repo.persistent)
            ov.requestFocus()
            return true
        } catch (_: Exception) {
            abort()
            a.toast("暂不能标记，原记录已保留；请从片头/片尾工具查看状态")
            return true
        }
    }

    fun key(event: KeyEvent?): Boolean {
        if (event == null) return false
        val ov = overlay ?: return false
        if (!valid()) {
            abort()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.downTime == openingDownTime) {
            return true // Opening key/repeats/release belong to the opening gesture only.
        }
        val key = event.keyCode
        if (key == KeyEvent.KEYCODE_VOLUME_UP ||
            key == KeyEvent.KEYCODE_VOLUME_DOWN ||
            key == KeyEvent.KEYCODE_VOLUME_MUTE ||
            key == KeyEvent.KEYCODE_HOME
        ) {
            return false
        }
        ov.handleKey(event)
        return true
    }

    fun cancel() {
        try {
            transaction?.cancel()
        } catch (_: Exception) {
            a.toast("已取消标记，播放恢复失败，请手动继续")
        } finally {
            remove()
        }
    }

    fun abort() {
        transaction?.abort()
        remove()
    }

    private fun remove() {
        val ov = overlay
        if (ov != null && ov.parent is ViewGroup) {
            (ov.parent as ViewGroup).removeView(ov)
        }
        overlay = null
        transaction = null
        if (a.markerHost === this) a.markerHost = null
        if (valid() && a.foreground && a.hasWindowFocus() && a.current != null && a.current!!.player) {
            a.root!!.requestFocus()
        }
    }

    /**
     * Clears any per-episode v2 node/disabled override back to INHERIT so newly saved per-video
     * intro/outro skip seconds take effect immediately on the current episode as well.
     */
    fun inheritLegacy(intro: Boolean) {
        if (!valid()) return
        try {
            val snapshot = load()
            val repo = repository ?: throw IOException("标记仓库未就绪")
            val field = snapshot.field(repo.identity, intro)
            if (field.mode != VideoMarkerStore.INHERIT) {
                repo.write(snapshot.revision, intro, VideoMarkerStore.Field.inherit())
                document = repo.read()
            }
            legacyFallback = false
            readFailed = false
        } catch (_: Exception) {
            legacyFallback = true
        }
        controls.refreshMarkerPlaybackMode()
    }

    fun manage(intro: Boolean) {
        if (!valid()) return
        val snapshot =
            try {
                load()
            } catch (_: IOException) {
                AppDialog.Builder(a)
                    .setTitle("标记记录无法读取")
                    .setMessage("原文件保留，未用空数据覆盖。可仅在本次播放使用旧的剩余秒数记录。")
                    .setPositiveButton("本次使用旧模式") { _, _ ->
                        if (valid()) {
                            legacyFallback = true
                            controls.refreshMarkerPlaybackMode()
                        }
                    }
                    .setNegativeButton("关闭", null)
                    .show()
                return
            }
        val repo = repository ?: return
        val field = snapshot.field(repo.identity, intro)
        val duration = if (a.player == null) 0L else a.player!!.getDuration().toLong()
        val mode =
            when (field.mode) {
                VideoMarkerStore.NODE -> "绝对节点 ${field.position} 毫秒"
                VideoMarkerStore.DISABLED -> "已禁用，不使用旧值"
                else ->
                    "旧来源记录，待确认 · " +
                        (if (intro) {
                            "片头 ${PlaybackControls.getVideoIntro(a, controls.site, controls.video)}"
                        } else {
                            "结束前 ${PlaybackControls.getVideoOutro(a, controls.site, controls.video)}"
                        }) +
                        " 秒"
            }
        val choices = ArrayList<String>()
        choices.add("旧${if (intro) "片头持续秒数" else "片尾剩余秒数"}微调…")
        choices.add("禁用此字段（旧记录不回流）")
        choices.add("恢复使用旧字段（旧数据不改）")
        val confirmDuration =
            field.mode == VideoMarkerStore.NODE &&
                duration > field.position &&
                field.automaticPosition(duration) == 0L
        if (confirmDuration) choices.add("确认此节点适用于当前时长")
        AppDialog.Builder(a)
            .setTitle(
                "${if (intro) "片头" else "片尾"} · $mode${if (repo.persistent) " · 仅存本机" else " · 当前会话"}",
            )
            .setItems(choices.toTypedArray()) { _, w ->
                if (!valid()) return@setItems
                if (w == 0) {
                    a.toast("旧记录仍为秒；如需生效，请选择恢复使用旧字段")
                    PlaybackControls.showSkipAdjuster(
                        a,
                        controls.site,
                        controls.video,
                        intro,
                        if (a.player == null) 0 else a.player!!.getCurrentPosition(),
                        if (a.player == null) 0 else a.player!!.getDuration(),
                        controls::updateLabels,
                    )
                } else {
                    try {
                        val next =
                            when (w) {
                                1 -> VideoMarkerStore.Field(VideoMarkerStore.DISABLED, 0, 0)
                                2 -> VideoMarkerStore.Field.inherit()
                                else ->
                                    VideoMarkerStore.Field(
                                        VideoMarkerStore.NODE,
                                        field.position,
                                        duration,
                                    )
                            }
                        repo.write(snapshot.revision, intro, next)
                        document = repo.read()
                        legacyFallback = false
                        readFailed = false
                        controls.refreshMarkerPlaybackMode()
                        controls.updateLabels()
                    } catch (failure: Exception) {
                        a.notice("未更改标记：${failure.message}")
                    }
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    companion object {
        /**
         * Converts a confirmed TV marker position into series-level intro/outro skip seconds so
         * subsequent episodes of the same series automatically inherit the user's skip timing.
         */
        @JvmStatic
        fun computeSeriesCarryOverSeconds(
            intro: Boolean,
            selectedMs: Long,
            observedDurationMs: Long,
        ): Int {
            if (selectedMs <= 0L) return 0
            if (intro) {
                val sec = maxOf(1L, selectedMs / 1000L)
                if (sec > VideoSkipStore.MAX_SKIP_SECONDS) return 0
                return VideoSkipStore.clampSkipSeconds(sec.toInt())
            }
            if (observedDurationMs > selectedMs) {
                val remainSec = (observedDurationMs - selectedMs) / 1000L
                if (remainSec <= 0L) return 1
                if (remainSec > VideoSkipStore.MAX_SKIP_SECONDS) return 0
                return VideoSkipStore.clampSkipSeconds(remainSec.toInt())
            }
            return 0
        }
    }
}
