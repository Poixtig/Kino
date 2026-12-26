// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import java.io.IOException

/**
 * TV intro/outro marker host bridging [PlaybackControls], [VideoMarkerRepository],
 * [TvMarkerTransaction], and [TvMarkerOverlay] without disturbing legacy skip records.
 */
internal class TvMarkerHost(
    @JvmField val a: MainActivity,
    @JvmField val controls: PlaybackControls,
) {
    @JvmField val context: TvSearchContext = TvSearchContext(a.config, a.privateMode, a.engineEpoch)
    @JvmField val line: Cms.Line? = a.activeLine
    @JvmField val episode: Cms.Episode? = a.activeEpisode
    @JvmField var repository: VideoMarkerRepository? = null
    @JvmField var document: VideoMarkerStore.Document? = null
    @JvmField var readFailed: Boolean = false
    @JvmField var legacyFallback: Boolean = false
    @JvmField var transaction: TvMarkerTransaction? = null
    @JvmField var overlay: TvMarkerOverlay? = null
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

    fun effective(intro: Boolean, duration: Long, legacyPosition: Long): Long {
        if (!valid()) return 0L
        if (legacyFallback) return legacyPosition
        if (readFailed) return 0L
        return try {
            val doc = ensureDocumentLoaded()
            val repo = repository ?: return 0L
            val resolved = VideoMarkerStore.effective(doc.field(repo.identity, intro), duration)
            if (resolved < 0L) legacyPosition else resolved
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
            a.current?.player == true &&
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
            a.appDialog?.isShowing != true

    fun open(event: KeyEvent?): Boolean {
        if (event == null ||
            event.action != KeyEvent.ACTION_DOWN ||
            event.repeatCount != 0 ||
            event.isCanceled ||
            !canOpen()
        ) {
            return false
        }
        val activePlayer = a.player ?: return false
        val capturedScreen = a.current
        val capturedGeneration = a.generation

        val sessionGuard = TvMarkerTransaction.Valid {
            valid() &&
                a.player === activePlayer &&
                a.current === capturedScreen &&
                a.generation == capturedGeneration &&
                a.foreground &&
                a.hasWindowFocus() &&
                a.prepared &&
                !a.miniMode &&
                a.playbackLoading == null &&
                !controls.transitioning &&
                !controls.dialogOpen &&
                a.appDialog?.isShowing != true
        }

        return try {
            val revision = ensureDocumentLoaded().revision
            val repo = repository ?: throw IOException("标记仓库未就绪")
            val tx = TvMarkerTransaction(buildPlayerAdapter(activePlayer), sessionGuard)
            transaction = tx
            openingDownTime = event.downTime

            val markerOverlay = TvMarkerOverlay(a, buildOverlayListener(repo, revision))
            overlay = markerOverlay
            a.markerHost = this
            a.root?.addView(markerOverlay, FrameLayout.LayoutParams(-1, -1))
            markerOverlay.frozen(tx.entry, tx.duration)
            markerOverlay.scopeLabel(repo.persistent)
            markerOverlay.requestFocus()
            true
        } catch (_: Exception) {
            abort()
            a.toast("暂不能标记，原记录已保留；请从片头/片尾工具查看状态")
            true
        }
    }

    fun key(event: KeyEvent?): Boolean {
        if (event == null) return false
        val activeOverlay = overlay ?: return false
        if (!valid()) {
            abort()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP && event.downTime == openingDownTime) {
            return true
        }
        if (event.keyCode in PASSTHROUGH_KEYS) return false
        activeOverlay.handleKey(event)
        return true
    }

    fun cancel() {
        try {
            transaction?.cancel()
        } catch (_: Exception) {
            a.toast("已取消标记，播放恢复失败，请手动继续")
        } finally {
            detachOverlay()
        }
    }

    fun abort() {
        transaction?.abort()
        detachOverlay()
    }

    fun inheritLegacy(intro: Boolean) {
        if (!valid()) return
        try {
            val snapshot = ensureDocumentLoaded()
            val repo = repository ?: throw IOException("标记仓库未就绪")
            if (snapshot.field(repo.identity, intro).mode != VideoMarkerStore.INHERIT) {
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
                ensureDocumentLoaded()
            } catch (_: IOException) {
                showReadFailureDialog()
                return
            }
        val repo = repository ?: return
        val field = snapshot.field(repo.identity, intro)
        val duration = a.player?.getDuration()?.toLong() ?: 0L
        val modeSummary = describeFieldMode(intro, field)

        val options = ArrayList<String>(4).apply {
            add("旧${if (intro) "片头持续秒数" else "片尾剩余秒数"}微调…")
            add("禁用此字段（旧记录不回流）")
            add("恢复使用旧字段（旧数据不改）")
            if (field.mode == VideoMarkerStore.NODE &&
                duration > field.position &&
                field.automaticPosition(duration) == 0L
            ) {
                add("确认此节点适用于当前时长")
            }
        }

        val scopeSuffix = if (repo.persistent) " · 仅存本机" else " · 当前会话"
        AppDialog.Builder(a)
            .setTitle("${if (intro) "片头" else "片尾"} · $modeSummary$scopeSuffix")
            .setItems(options.toTypedArray()) { _, which ->
                if (!valid()) return@setItems
                if (which == 0) {
                    a.toast("旧记录仍为秒；如需生效，请选择恢复使用旧字段")
                    PlaybackControls.showSkipAdjuster(
                        a,
                        controls.site,
                        controls.video,
                        intro,
                        a.player?.getCurrentPosition() ?: 0,
                        a.player?.getDuration() ?: 0,
                        controls::updateLabels,
                    )
                } else {
                    applyManagedFieldChoice(repo, snapshot.revision, intro, field, duration, which)
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    @Throws(IOException::class)
    private fun ensureDocumentLoaded(): VideoMarkerStore.Document {
        if (!valid()) throw IOException("播放上下文已改变")
        val repo = repository ?: VideoMarkerRepository.open(a, controls) { valid() }.also {
            repository = it
        }
        return document ?: repo.read().also { document = it }
    }

    private fun buildPlayerAdapter(player: PlayerEngine): TvMarkerTransaction.Player =
        object : TvMarkerTransaction.Player {
            override fun position(): Long = player.getCurrentPosition().toLong()
            override fun duration(): Long = player.getDuration().toLong()
            override fun playing(): Boolean = player.isPlaying()
            override fun pause() {
                player.pause()
                a.playing = false
            }
            override fun seek(position: Long) {
                if (position > Int.MAX_VALUE) throw IllegalArgumentException("播放器时间范围不足")
                controls.recordUserSeek(position.toInt())
                player.seekTo(position.toInt())
            }
            override fun start() {
                player.start()
                a.playing = true
            }
        }

    private fun buildOverlayListener(
        repo: VideoMarkerRepository,
        revision: Long,
    ): TvMarkerOverlay.Listener =
        object : TvMarkerOverlay.Listener {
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
                    val activeTx = transaction ?: throw IOException("标记会话已关闭")
                    activeTx.confirm(intro, position) { isIntro, selectedMs, observedMs ->
                        repo.write(
                            revision,
                            isIntro,
                            VideoMarkerStore.Field(VideoMarkerStore.NODE, selectedMs, observedMs),
                        )
                        document = repo.read()
                        val carryOverSec = computeSeriesCarryOverSeconds(isIntro, selectedMs, observedMs)
                        if (carryOverSec > 0) {
                            PlaybackControls.setVideoSkip(a, controls.site, controls.video, isIntro, carryOverSec)
                        }
                        controls.refreshMarkerPlaybackMode()
                        controls.updateLabels()
                    }
                    a.toast("已保存${if (intro) "片头" else "片尾"}标记（本剧后续剧集自动延续）")
                    detachOverlay()
                } catch (err: Exception) {
                    if (transaction?.closed == true) {
                        detachOverlay()
                        a.toast("标记已保存，播放恢复失败，请手动继续")
                        return
                    }
                    overlay?.failed("保存失败：${err.message}")
                }
            }

            override fun cancel() {
                this@TvMarkerHost.cancel()
            }
        }

    private fun detachOverlay() {
        val currentOverlay = overlay
        if (currentOverlay != null && currentOverlay.parent is ViewGroup) {
            (currentOverlay.parent as ViewGroup).removeView(currentOverlay)
        }
        overlay = null
        transaction = null
        if (a.markerHost === this) a.markerHost = null
        if (valid() && a.foreground && a.hasWindowFocus() && a.current?.player == true) {
            a.root?.requestFocus()
        }
    }

    private fun showReadFailureDialog() {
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
    }

    private fun describeFieldMode(intro: Boolean, field: VideoMarkerStore.Field): String =
        when (field.mode) {
            VideoMarkerStore.NODE -> "绝对节点 ${field.position} 毫秒"
            VideoMarkerStore.DISABLED -> "已禁用，不使用旧值"
            else -> {
                val legacyDetail =
                    if (intro) "片头 ${PlaybackControls.getVideoIntro(a, controls.site, controls.video)}"
                    else "结束前 ${PlaybackControls.getVideoOutro(a, controls.site, controls.video)}"
                "旧来源记录，待确认 · $legacyDetail 秒"
            }
        }

    private fun applyManagedFieldChoice(
        repo: VideoMarkerRepository,
        revision: Long,
        intro: Boolean,
        field: VideoMarkerStore.Field,
        duration: Long,
        choiceIndex: Int,
    ) {
        try {
            val nextField = when (choiceIndex) {
                1 -> VideoMarkerStore.Field(VideoMarkerStore.DISABLED, 0L, 0L)
                2 -> VideoMarkerStore.Field.inherit()
                else -> VideoMarkerStore.Field(VideoMarkerStore.NODE, field.position, duration)
            }
            repo.write(revision, intro, nextField)
            document = repo.read()
            legacyFallback = false
            readFailed = false
            controls.refreshMarkerPlaybackMode()
            controls.updateLabels()
        } catch (err: Exception) {
            a.notice("未更改标记：${err.message}")
        }
    }

    companion object {
        private val PASSTHROUGH_KEYS = setOf(
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_HOME,
        )

        @JvmStatic
        fun computeSeriesCarryOverSeconds(
            intro: Boolean,
            selectedMs: Long,
            observedDurationMs: Long,
        ): Int {
            if (selectedMs <= 0L) return 0
            if (intro) {
                val seconds = maxOf(1L, selectedMs / 1000L)
                return if (seconds > VideoSkipStore.MAX_SKIP_SECONDS) 0
                else VideoSkipStore.clampSkipSeconds(seconds.toInt())
            }
            if (observedDurationMs > selectedMs) {
                val remaining = (observedDurationMs - selectedMs) / 1000L
                if (remaining <= 0L) return 1
                return if (remaining > VideoSkipStore.MAX_SKIP_SECONDS) 0
                else VideoSkipStore.clampSkipSeconds(remaining.toInt())
            }
            return 0
        }
    }
}
