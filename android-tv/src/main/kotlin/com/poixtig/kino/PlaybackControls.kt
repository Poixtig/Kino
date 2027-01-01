// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.playback.KinoPlaybackControlsPolicy
import com.poixtig.kino.danmu.DanmuOwnership

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import com.poixtig.kino.hud.PlaybackStateProbe
import com.poixtig.kino.hud.PlayerHudPrefs
import com.poixtig.kino.hud.SkipCountdownPill
import com.poixtig.kino.hud.SleepTimerSheet
import com.poixtig.kino.ui.KinoDramaSpeedSession
import java.util.ArrayList
import java.util.HashSet
import java.util.LinkedHashMap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Independent TV playback controls. Every visible action is wired to playback state. */
public class PlaybackControls internal constructor(
    host: MainActivity,
    overlay: LinearLayout?,
    progress: LinearLayout,
    texture: VideoOutput,
    s: Cms.Site,
    v: Cms.Video?,
    ep: Cms.Episode?
) {
    @JvmField val a: MainActivity = host
    @JvmField internal val danmuController: PlaybackDanmuController = PlaybackDanmuController(this)
    @JvmField internal val trackController: PlaybackTrackController = PlaybackTrackController(this)
    private var sliderCancelled = false
    @JvmField val modernTv: Boolean
    @JvmField val site: Cms.Site = s
    @JvmField val video: Cms.Video? = v
    @JvmField val resolved: Cms.Episode? = ep
    @JvmField var playWhenPrepared = true
    @JvmField val dockOverlay: LinearLayout?
    @JvmField val timeline: SeekBar
    @JvmField internal val subtitle: SubtitleOverlayView
    @JvmField internal val surface: VideoOutput = texture
    @JvmField internal val effects: PlaybackEffects = PlaybackEffects()
    @JvmField internal val danmaku: DanmakuView
    @JvmField val danmuOwner: DanmuOwnership.RequestContext
    @JvmField val danmuStatus: DanmuOwnership.EpisodeStatus = DanmuOwnership.EpisodeStatus()
    @JvmField var danmakuLoaded = false
    @JvmField var danmuSegmentCache: DanmuSegmentCache? = null
    @JvmField var danmuMatchToken: DanmuProvider.CancellationToken? = null
    @JvmField var activeDanmuCandidate: DanmuProvider.Candidate? = null
    @JvmField var danmuSessionSerial = 0
    @JvmField var danmuLoadSerial = 0
    @JvmField var activeDanmuServerSignature = ""
    @JvmField var lastObservedDanmuServerSignature = ""
    private var lastDanmuTvSeeking = false
    private var lastDanmuPlaying = false
    private var lastDanmuSpeed = 1f
    private var tvFirstPlayGuide: TvFirstPlayGuideOverlay? = null
    @JvmField var currentMobileLandscape = false
    @JvmField val buttons: MutableMap<String, Button> = LinkedHashMap()
    @JvmField var renderedTvToolbarOrder: String? = null
    @JvmField var lastFocusedModernButton: Button? = null
    @JvmField var lastFocusedActionKey = ""
    @JvmField var classicDockScroller: HorizontalScrollView? = null
    @JvmField val classicGroupDividers: MutableList<View> = ArrayList()
    @JvmField val classicDividerBeforeKey: MutableList<String> = ArrayList()
    @JvmField val classicDividerAfterKey: MutableList<String> = ArrayList()
    @JvmField var activeDialog: Dialog? = null
    @JvmField var sourceWarmCoordinator: SearchCoordinator? = null
    @JvmField val scannedSwitchSites: MutableSet<String> = HashSet()
    @JvmField internal var sourceWarmListener: TvInPlayerSourceSwitcher.WarmListener? = null
    @JvmField var menuAnchor: View? = null
    @JvmField var lastSubtitle = ""
    @JvmField var dialogOpen = false
    @JvmField var transitioning = false
    private var markerState: TvMarkerHost? = null
    private val markerTail = TvMarkerTailGate()
    private var markerObservedPlayer: MoviePlayer? = null
    @JvmField var pendingSkipTapActive = false
    @JvmField var pendingSkipTapIntro = false
    @JvmField var pendingSkipTapAtMs = 0L
    @JvmField var pendingSkipTapRunnable: Runnable? = null

    class TvDramaSpeedSession {
        private val delegate = KinoDramaSpeedSession()

        private fun cleanTitle(video: Cms.Video?): String =
            if (video == null) "" else HistoryResumeMatcher.cleanSearchTitle(video.title)

        fun onEnterDramaPlayback(site: Cms.Site?, video: Cms.Video?): Float =
            delegate.onEnterDramaPlayback(
                site?.key,
                video?.id,
                video?.title,
                cleanTitle(video)
            )

        fun onEnterDetailPage(site: Cms.Site?, video: Cms.Video?) {
            delegate.onEnterDetailPage(
                site?.key,
                video?.id,
                video?.title,
                cleanTitle(video)
            )
        }

        fun setSpeedForDrama(site: Cms.Site?, video: Cms.Video?, newSpeed: Float) {
            delegate.setSpeedForDrama(
                site?.key,
                video?.id,
                video?.title,
                cleanTitle(video),
                newSpeed
            )
        }

        fun getSpeedForDrama(site: Cms.Site?, video: Cms.Video?): Float =
            delegate.getSpeedForDrama(
                site?.key,
                video?.id,
                video?.title,
                cleanTitle(video)
            )

        fun reset() {
            delegate.reset()
        }
    }

    @JvmField val skipCountdownPill: SkipCountdownPill?
    @JvmField val sleepWarningPill: SleepTimerSheet.WarningPill?
    @JvmField var introAutoSkipCancelledForEpisode = false
    @JvmField var outroSkipCancelledForEpisode = false
    @JvmField var pendingIntroSkipMs = 0
    @JvmField var introSkipUndoUntilUptimeMs = 0L
    @JvmField var introSkipUndoPill: LinearLayout?
    @JvmField var introSkipUndoLabel: TextView?
    @JvmField val hideIntroSkipUndoRunnable: Runnable = Runnable { hideIntroSkipUndoBanner() }
    @JvmField var cloudSkipNoticePill: LinearLayout? = null
    @JvmField var cloudSkipNoticeLabel: TextView? = null
    @JvmField val hideCloudSkipNoticeRunnable: Runnable = Runnable { hideCloudSkipNoticePill() }
    private var lastControlsVisibleForSkip = false
    @JvmField @Volatile var communityIntroStartSec = 0
    @JvmField @Volatile var communityIntroSec = 0
    @JvmField @Volatile var communityOutroSec = 0
    @JvmField @Volatile var communitySkipSource = ""
    @JvmField @Volatile var communitySkipConfidence = TvCommunitySkipClient.CONFIDENCE_HIGH
    @JvmField @Volatile var communitySkipManualOnly = false
    @JvmField @Volatile var communitySkipDurationRejected = false
    @JvmField @Volatile var communitySkipQuerying = false
    @JvmField @Volatile var communitySkipQueryCompleted = false
    @JvmField @Volatile var communitySkipCheckedSources = ""
    @JvmField @Volatile var communitySkipResolvedDurSec = 0
    @JvmField var communityIntroTriggeredForEpisode = false
    @JvmField var introSkipUndoReturnMs = 0
    @JvmField var communitySkipSerial = 0

    /** Reserved Wave 2 danmu mount hook (null in Wave 1; preserves existing DanmakuView). */
    @JvmField var danmuMountHook: Runnable? = null

    @JvmField var subtitlePrefAppliedForEpisode = false
    @JvmField var audioPrefAppliedForEpisode = false
    private var tvMuteHintShownForEpisode = false

    @JvmField var touchSeeking = false
    @JvmField var sliderSeeking = false
    @JvmField var lastSeekTimeMs = 0L
    @JvmField var lastSeekTargetMs = -1
    @JvmField var pendingResumeMs = 0
    @JvmField var pendingResumeIsIntro = false
    @JvmField var videoWidth = 0
    @JvmField var videoHeight = 0

    init {
        if ("live" == s.key) {
            TV_DRAMA_SPEED_SESSION.reset()
        } else {
            TV_DRAMA_SPEED_SESSION.onEnterDramaPlayback(s, v)
        }
        val prefs = a.prefs
        if (abs(com.poixtig.kino.core.KinoSettingsRepository.current(a).playSpeed - 1f) > 0.001f) {
            com.poixtig.kino.core.KinoSettingsRepository.setPlaySpeed(a, 1f)
        }
        val preservedSleep = preserveSleepTimerForInPlaceSwitch
        preserveSleepTimerForInPlaceSwitch = false
        SESSION_SLEEP_TIMER.onNewPlaybackSession(preservedSleep, SystemClock.elapsedRealtime())
        lastControlsVisibleForSkip = a.controlsVisible
        modernTv = com.poixtig.kino.core.KinoSettingsRepository.current(a).tvPlayerStyle == 0
        danmuOwner =
            a.activeDanmuContext
                ?: PlaybackController.ensureDanmuContext(
                    a,
                    s,
                    v,
                    a.activeLine,
                    a.activeEpisode ?: ep
                )
        danmuStatus.reset(currentEpisodeDisplayLabel())
        dockOverlay =
            if (modernTv && host.playerChrome?.actionHost != null) {
                host.playerChrome?.actionHost
            } else {
                overlay
            }
        dockOverlay?.isMotionEventSplittingEnabled = false
        danmaku =
            DanmakuView(
                a,
                object : DanmakuView.Clock {
                    override fun position(): Int = a.player?.getCurrentPosition() ?: 0
                    override fun playing(): Boolean = a.player?.isPlaying() == true
                }
            )
        danmaku.tag = "danmaku-view"
        subtitle = SubtitleOverlayView(a)
        subtitle.setUserDefaultStyle()
        subtitle.setPadding(a.dp(40f), 0, a.dp(40f), a.dp(12f))
        val caption = FrameLayout.LayoutParams(-1, -1, Gravity.BOTTOM)
        caption.bottomMargin = a.dp(168f)
        mountMediaOverlaysInZOrder(
            a.playbackLayer,
            danmaku,
            FrameLayout.LayoutParams(-1, -1),
            subtitle,
            caption
        )
        val initialDanmuCfg = playbackDanmuConfig()
        lastObservedDanmuServerSignature = danmuServerSignature(initialDanmuCfg)
        danmaku.applyConfig(initialDanmuCfg)
        applySubtitleStyle()
        val reducedTransparency = com.poixtig.kino.core.KinoSettingsRepository.current(a).reducedTransparency
        skipCountdownPill = SkipCountdownPill(a, true)
        skipCountdownPill.setReducedTransparency(reducedTransparency)
        skipCountdownPill.setPlaybackGuard { canRunSkipCountdown() }
        skipCountdownPill.setTouchInteractionHook {}
        skipCountdownPill.setSilentDismissListener { wasIntro ->
            if (!wasIntro && !outroSkipCancelledForEpisode) {
                // Allow TV outro skip to cleanly re-evaluate when foreground playback
                // resumes after pause/call/background without marking user-cancelled.
                markerTail.reset()
            }
        }
        skipCountdownPill.setCallbacks(
            object : SkipCountdownPill.Callbacks {
                override fun onSkipExecute(intro: Boolean, targetPositionMs: Int) {
                    if (intro) pendingIntroSkipMs = 0
                    executeSkipAction(intro, targetPositionMs)
                }

                override fun onCancelled(intro: Boolean) {
                    if (intro) {
                        pendingIntroSkipMs = 0
                    } else {
                        outroSkipCancelledForEpisode = true
                    }
                }

                override fun onTvDialogStateChanged(open: Boolean) {
                    if (open) {
                        dialogOpen = true
                    } else if (activeDialog?.isShowing != true) {
                        dialogOpen = false
                        if (a.isTvDevice()) {
                            val curFocus = a.currentFocus
                            val focusStillOnSkip =
                                curFocus == null ||
                                    curFocus === skipCountdownPill ||
                                    (curFocus.parent != null && curFocus.parent.parent === skipCountdownPill)
                            if (focusStillOnSkip) {
                                if (a.controlsVisible) {
                                    timeline.requestFocus()
                                } else {
                                    a.root?.requestFocus()
                                }
                            }
                            if (a.controlsVisible && a.playing) {
                                a.scheduleHide()
                            }
                        }
                    }
                }

                override fun onTvMediaKey(keyCode: Int) {
                    if (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                        (keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && !a.playing) ||
                        (keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && a.playing)
                    ) {
                        a.togglePlayback()
                    }
                    a.showControls(true)
                }

                override fun onTvMenuKey() {
                    a.showControls(true)
                    focusPrimaryAction()
                }
            }
        )
        val initialSkipTopMargin = computeTopRightSkipMarginPx()
        val skipLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
        skipLp.rightMargin = a.dp(28f)
        skipLp.topMargin = initialSkipTopMargin
        a.playbackLayer?.addView(skipCountdownPill, skipLp)

        val undoPill = LinearLayout(a)
        undoPill.orientation = LinearLayout.HORIZONTAL
        undoPill.gravity = Gravity.CENTER_VERTICAL
        undoPill.isFocusable = false
        undoPill.isFocusableInTouchMode = false
        undoPill.isClickable = true
        undoPill.visibility = View.GONE
        undoPill.setPadding(a.dp(16f), a.dp(9f), a.dp(16f), a.dp(9f))
        val undoBg = GradientDrawable()
        undoBg.setColor(if (reducedTransparency) 0xE612151C.toInt() else 0xD8151821.toInt())
        undoBg.cornerRadius = a.dp(20f).toFloat()
        undoBg.setStroke(max(1, a.dp(1f)), 0x30FFFFFF)
        undoPill.background = undoBg
        val undoLabel = TextView(a)
        undoLabel.setTextColor(0xF2F5F7FA.toInt())
        undoLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        undoLabel.isSingleLine = true
        undoLabel.text = if (a.isTvDevice()) "已跳过片头 · 按 OK 从头看" else "已跳过片头 · 点此从头看"
        undoPill.addView(undoLabel)
        undoPill.setOnClickListener { undoAutoIntroSkipToStart() }
        val undoLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
        undoLp.rightMargin = a.dp(28f)
        undoLp.topMargin = initialSkipTopMargin
        a.playbackLayer?.addView(undoPill, undoLp)
        introSkipUndoPill = undoPill
        introSkipUndoLabel = undoLabel

        val noticePill = LinearLayout(a)
        noticePill.orientation = LinearLayout.HORIZONTAL
        noticePill.gravity = Gravity.CENTER_VERTICAL
        noticePill.isFocusable = false
        noticePill.isFocusableInTouchMode = false
        noticePill.isClickable = false
        noticePill.visibility = View.GONE
        noticePill.setPadding(a.dp(15f), a.dp(8f), a.dp(15f), a.dp(8f))
        val noticeBg = GradientDrawable()
        noticeBg.setColor(if (reducedTransparency) 0xE612151C.toInt() else 0xD4151821.toInt())
        noticeBg.cornerRadius = a.dp(20f).toFloat()
        noticeBg.setStroke(max(1, a.dp(1f)), 0x55F5C451)
        noticePill.background = noticeBg
        val noticeLabel = TextView(a)
        noticeLabel.setTextColor(0xF2F5F7FA.toInt())
        noticeLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
        noticeLabel.isSingleLine = true
        noticeLabel.ellipsize = TextUtils.TruncateAt.END
        noticeLabel.maxWidth = a.dp(380f)
        noticePill.addView(noticeLabel)
        val noticeLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
        noticeLp.rightMargin = a.dp(28f)
        noticeLp.topMargin = initialSkipTopMargin
        a.playbackLayer?.addView(noticePill, noticeLp)
        cloudSkipNoticePill = noticePill
        cloudSkipNoticeLabel = noticeLabel

        sleepWarningPill =
            SleepTimerSheet.WarningPill(
                a,
                a.isTvDevice(),
                {
                    SESSION_SLEEP_TIMER.extend15Minutes(SystemClock.elapsedRealtime())
                    hideSleepWarning()
                    a.playerChrome?.syncSleepHudPill(SystemClock.elapsedRealtime())
                    a.toast("定时关闭已延长 15 分钟")
                },
                {
                    SESSION_SLEEP_TIMER.cancel()
                    hideSleepWarning()
                    a.playerChrome?.syncSleepHudPill(0L)
                    a.toast("已取消定时关闭")
                }
            )
        sleepWarningPill.setReducedTransparency(reducedTransparency)
        sleepWarningPill.setTouchInteractionHook {}
        val sleepLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL)
        val initialSafeTop = a.playerChrome?.windowInsets?.top ?: 0
        sleepLp.topMargin =
            SleepTimerSheet.computeWarningTopMarginPx(
                a.isTvDevice(),
                initialSafeTop,
                a.resources.displayMetrics.density
            )
        a.playbackLayer?.addView(sleepWarningPill, sleepLp)

        timeline = SeekBar(a)
        timeline.tag = "timeline"
        timeline.setBackgroundColor(Color.TRANSPARENT)
        UiCompat.setDefaultFocusHighlightEnabled(timeline, false)
        timeline.isFocusable = true
        if (a.isTvDevice()) {
            if (Build.VERSION.SDK_INT >= 29) {
                timeline.minHeight = 0
            }
            timeline.minimumHeight = 0
            styleModernTimeline(false)
            timeline.setOnFocusChangeListener { _, focused -> styleModernTimeline(focused) }
            timeline.keyProgressIncrement = 15000
            progress.addView(
                timeline,
                LinearLayout.LayoutParams(-1, PlayerChrome.vp(a, if (modernTv) 15f else 18f))
            )
            // SeekBar reports ACTION_CANCEL through the same stop callback as ACTION_UP.
            timeline.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) sliderCancelled = false
                if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    sliderCancelled = true
                    cancelSeekPreview()
                }
                false
            }
        }
        timeline.setOnSeekBarChangeListener(
            object : SeekBar.OnSeekBarChangeListener {
                override fun onStartTrackingTouch(b: SeekBar) {
                    sliderSeeking = true
                    onDanmuSeekInitiated()
                    a.finishSeek(false)
                    val activePlayer = if (a.prepared) a.player else null
                    if (activePlayer != null) {
                        updateTouchSeekPreview(b.progress, activePlayer.getDuration())
                    }
                    a.scheduleHide()
                }

                override fun onStopTrackingTouch(b: SeekBar) {
                    val wasDragging = sliderSeeking
                    sliderSeeking = false
                    cancelSeekPreview()
                    val commit = !sliderCancelled
                    sliderCancelled = false
                    val player = a.player
                    if (wasDragging && commit && a.prepared && player != null) {
                        val target = b.progress
                        if (communityIntroSec > 5 && target < communityIntroSec * 1000 - 2000) {
                            introAutoSkipCancelledForEpisode = true
                        }
                        recordUserSeek(target)
                        player.seekTo(target)
                        val dur = player.getDuration()
                        if (dur > 0) {
                            a.playClock?.text =
                                "${PlaybackController.formatTime(target)} / ${PlaybackController.formatTime(dur)}"
                        }
                    } else if (wasDragging) {
                        onDanmuSeekSettled(
                            if (player != null && a.prepared) player.getCurrentPosition().toLong() else 0L
                        )
                    }
                    a.scheduleHide()
                }

                override fun onProgressChanged(b: SeekBar, position: Int, user: Boolean) {
                    val player = a.player
                    if (user && a.prepared && player != null) {
                        if (sliderSeeking) {
                            val dur = player.getDuration()
                            updateTouchSeekPreview(position, dur)
                            if (dur > 0) {
                                a.playClock?.text =
                                    "${PlaybackController.formatTime(position)} / ${PlaybackController.formatTime(dur)}"
                            }
                        } else {
                            val dur = player.getDuration()
                            if (communityIntroSec > 5 && position < communityIntroSec * 1000 - 2000) {
                                introAutoSkipCancelledForEpisode = true
                            }
                            recordUserSeek(position)
                            player.seekTo(position)
                        }
                        a.scheduleHide()
                    }
                }
            }
        )
        currentMobileLandscape = false
        val row = a.row()
        val live = "live" == site.key
        val savedToolbarOrder = if (prefs != null) TvPlayerToolbarOrder.saved(prefs, live) else ""
        if (a.isTvDevice()) {
            populateTvToolbarButtons(row, savedToolbarOrder, live)
        }
        timeline.id = UiCompat.generateViewId()
        for (i in 0 until row.childCount) {
            val child = row.getChildAt(i)
            if (child is Button) child.id = UiCompat.generateViewId()
        }
        rebuildToolDock(false)
        updateLabels()
    }

    fun firstPlayGestureHintSlot(): FrameLayout? = a.playerChrome?.firstPlayGestureHintSlot

    fun updateSafeTop(safeTopPx: Int) {
        sleepWarningPill?.updateSafeTop(safeTopPx)
    }

    private fun hideSleepWarning() {
        val pill = sleepWarningPill ?: return
        val hadFocus = pill.hasFocus()
        pill.hide()
        syncSleepWarningTvFocusLinks(false)
        if (hadFocus) {
            if (a.controlsVisible) {
                restoreToolbarFocusAfterSubmenu()
            } else {
                a.root?.requestFocus()
            }
        }
    }

    private fun syncSleepWarningTvFocusLinks(warningVisible: Boolean) {
        val pill = sleepWarningPill ?: return
        val warningExtendId = pill.getExtendButtonId()
        val live = a.isLive()
        val progressVisible =
            a.playerChrome?.progress == null ||
                a.playerChrome?.progress?.visibility == View.VISIBLE
        val hasTimeline =
            isSeekTimelineFocusable(
                live,
                timeline.visibility == View.VISIBLE,
                progressVisible
            )
        if (hasTimeline) {
            timeline.nextFocusUpId =
                SleepTimerSheet.resolveActionUpFocusId(warningVisible, warningExtendId, timeline.id)
            for (b in buttons.values) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    b.nextFocusUpId = timeline.id
                }
            }
            if (warningVisible) {
                pill.setDownFocusTargetId(timeline.id)
            }
        } else {
            for (b in buttons.values) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    b.nextFocusUpId =
                        SleepTimerSheet.resolveActionUpFocusId(warningVisible, warningExtendId, b.id)
                }
            }
            if (warningVisible) {
                val lastBtn = lastFocusedModernButton
                val downId =
                    if (lastBtn != null && lastBtn.visibility == View.VISIBLE) {
                        lastBtn.id
                    } else {
                        View.NO_ID
                    }
                pill.setDownFocusTargetId(downId)
            }
        }
    }

    fun canRunSkipCountdown(): Boolean {
        val inPip = Build.VERSION.SDK_INT >= 24 && a.isInPictureInPictureMode
        val snap =
            if (a.prepared) a.player?.let { PlaybackStateProbe.inspect(it) } else null
        val playbackIntended = PlaybackStateProbe.isPlaybackIntended(a.playing, snap)
        val activeDialogShowing = activeDialog?.isShowing == true
        return PlaybackStateProbe.canRunSkipCountdown(
            a.foreground,
            a.miniMode,
            inPip,
            a.playerLocked,
            a.prepared,
            playbackIntended,
            transitioning,
            activeDialogShowing
        )
    }

    fun syncSkipCountdownLifecycle() {
        skipCountdownPill?.syncPlaybackGuard()
    }

    private fun cancelSourceWarmup() {
        sourceWarmCoordinator?.close()
        sourceWarmCoordinator = null
        sourceWarmListener = null
    }

    fun onSwitchingAway() {
        cancelSourceWarmup()
        danmuLoadSerial++
        closeSegmentedDanmuSession()
        danmaku.clearAll()
        danmakuLoaded = false
        danmuStatus.reset(currentEpisodeDisplayLabel())
    }

    fun currentEpisodeDisplayLabel(): String {
        val ep = a.activeEpisode ?: resolved
        val epName = ep?.name?.trim()
        if (!epName.isNullOrEmpty()) return epName
        val idx = episodeIndex()
        return if (idx >= 0) "第 ${idx + 1} 集" else "当前剧集"
    }

    fun isDanmuOwnerStillActive(ownerSnap: DanmuOwnership.RequestContext?): Boolean =
        ownerSnap != null &&
            DanmuOwnership.GLOBAL.isCurrentOwner(ownerSnap) &&
            a.playbackControls === this &&
            !danmaku.closed

    fun resetEpisodeTransientState() {
        cancelPendingSkipTap()
        resetMarkers()
        introAutoSkipCancelledForEpisode = false
        outroSkipCancelledForEpisode = false
        hideIntroSkipUndoBanner()
        subtitlePrefAppliedForEpisode = false
        audioPrefAppliedForEpisode = false
        tvMuteHintShownForEpisode = false
        pendingIntroSkipMs = 0
        pendingResumeMs = 0
        pendingResumeIsIntro = false
        communityIntroStartSec = 0
        communityIntroSec = 0
        communityOutroSec = 0
        communitySkipSource = ""
        communitySkipConfidence = TvCommunitySkipClient.CONFIDENCE_HIGH
        communitySkipManualOnly = false
        communitySkipDurationRejected = false
        communitySkipQuerying = false
        communitySkipQueryCompleted = false
        communitySkipCheckedSources = ""
        communitySkipResolvedDurSec = 0
        communityIntroTriggeredForEpisode = false
        introSkipUndoReturnMs = 0
        communitySkipSerial++
        skipCountdownPill?.dismissSilently()
        hideCloudSkipNoticePill()
        danmuLoadSerial++
        closeSegmentedDanmuSession()
        danmaku.clearAll()
        danmakuLoaded = false
        danmuStatus.reset(currentEpisodeDisplayLabel())
        hideFirstPlayGestureHint()
    }

    fun cancelPendingSkipTap() {
        val r = pendingSkipTapRunnable
        if (r != null) {
            a.ui.removeCallbacks(r)
        }
        pendingSkipTapRunnable = null
        pendingSkipTapActive = false
    }

    internal fun markers(): TvMarkerHost {
        val current = markerState
        if (current == null || shouldRecreateMarkerHost(
                true,
                current.episode === a.activeEpisode,
                current.line === a.activeLine,
                current.valid()
            )
        ) {
            current?.abort()
            val created = TvMarkerHost(a, this)
            markerState = created
            markerTail.reset()
            return created
        }
        return current
    }

    fun resetMarkers() {
        markerState?.abort()
        markerState = null
        markerTail.reset()
    }

    fun refreshMarkerPlaybackMode() {
        val player = a.player
        if (player != null && a.prepared && !a.isLive() && !a.isCast()) {
            val repeatMode = com.poixtig.kino.core.KinoSettingsRepository.current(a).repeatMode
            player.setRepeatOne(
                shouldEnableNativeRepeatOne(repeatMode, outroPosition(player.getDuration()) == 0L)
            )
        }
    }

    fun startsFromBeginning(): Boolean {
        if (a.resumeAt > 0 || (a.playingBookmark?.position ?: 0) > 0) {
            return false
        }
        return a.resumeAt < 0 || introPosition(0) == 0
    }

    fun introPosition(duration: Int): Int {
        if (!PlayerHudPrefs.isSkipIntroEnabled(a)) return 0
        val manual = getVideoIntro(a, site, video)
        val autoSec =
            if (manual > 0) {
                manual
            } else if (!communitySkipManualOnly && communityIntroStartSec <= 3) {
                communityIntroSec
            } else {
                0
            }
        val legacy = autoSec * 1000
        return if (!a.isLive() && !a.isCast()) {
            min(Int.MAX_VALUE.toLong(), markers().effective(true, duration.toLong(), legacy.toLong())).toInt()
        } else {
            legacy
        }
    }

    fun outroPosition(duration: Int): Long {
        if (!PlayerHudPrefs.isSkipOutroEnabled(a)) return 0L
        val effectiveDur =
            if (duration > 0) duration.toLong() else (a.player?.getDuration()?.toLong() ?: 0L)
        val manual = getVideoOutro(a, site, video)
        val tail = (if (manual > 0) manual else if (!communitySkipManualOnly) communityOutroSec else 0) * 1000L
        val legacy = if (tail > 0L && tail < effectiveDur) effectiveDur - tail else 0L
        return if (!a.isLive() && !a.isCast()) {
            markers().effective(false, effectiveDur, legacy)
        } else {
            legacy
        }
    }

    private fun resolveCommunitySkipIfNeeded(durationMs: Int) {
        PlaybackSkipCoordinator.resolveCommunitySkipIfNeeded(this, durationMs)
    }

    fun isUserSeeking(): Boolean = touchSeeking || sliderSeeking

    private fun maybeLearnSeriesIntroFromSeek(fromMs: Int, toMs: Int) {
        PlaybackSkipCoordinator.maybeLearnSeriesIntroFromSeek(this, fromMs, toMs)
    }

    fun recordUserSeek(targetMs: Int) {
        val prevPosMs =
            if (a.prepared) a.player?.getCurrentPosition() ?: -1 else -1
        lastSeekTimeMs = SystemClock.uptimeMillis()
        lastSeekTargetMs = max(0, targetMs)
        maybeLearnSeriesIntroFromSeek(prevPosMs, lastSeekTargetMs)
        PlaybackController.notifyPendingHistoryMigrationSeek(a, lastSeekTargetMs)
        timeline.progress = lastSeekTargetMs
        onDanmuSeekSettled(lastSeekTargetMs.toLong())
    }

    fun onDanmuSeekInitiated() {
        danmaku.onSeekInitiated()
    }

    fun onDanmuSeekSettled(targetRawPositionMs: Long) {
        danmaku.onSeekSettled(max(0L, targetRawPositionMs))
    }

    fun onDanmuPlaySpeedChanged(speed: Float) {
        if (speed <= 0f) return
        lastDanmuSpeed = speed
        danmaku.setPlaySpeed(speed)
    }

    fun syncDanmuPlaybackState() {
        if (danmaku.closed) return
        reconcileDetachedSegmentedDanmuSession()
        val tvSeeking = a.seekGesture.active
        val player = a.player
        if (tvSeeking && !lastDanmuTvSeeking) {
            onDanmuSeekInitiated()
        } else if (!tvSeeking && lastDanmuTvSeeking) {
            val pos = if (player != null && a.prepared) player.getCurrentPosition().toLong() else 0L
            onDanmuSeekSettled(pos)
        }
        lastDanmuTvSeeking = tvSeeking

        if (player != null && a.prepared) {
            val speed = player.getSpeed()
            if (speed > 0f && abs(speed - lastDanmuSpeed) > 0.01f) {
                onDanmuPlaySpeedChanged(speed)
            }
        }

        val nowPlaying = a.playing && player != null && a.prepared
        if (nowPlaying != lastDanmuPlaying) {
            lastDanmuPlaying = nowPlaying
            if (danmaku.enabled) {
                if (danmaku.hasSegmentCache() && player != null && a.prepared) {
                    danmuSegmentCache?.onPlaybackTick(player.getCurrentPosition().toLong(), nowPlaying)
                }
                danmaku.invalidate()
            }
        }
    }

    private fun reconcileDetachedSegmentedDanmuSession() {
        if (shouldCloseDetachedSegmentCache(danmuSegmentCache != null, danmaku.hasSegmentCache())) {
            closeSegmentedDanmuSession()
        }
    }

    fun closeSegmentedDanmuSession() {
        danmuSessionSerial++
        danmuMatchToken?.cancel()
        danmuMatchToken = null
        activeDanmuCandidate = null
        activeDanmuServerSignature = ""
        val cache = danmuSegmentCache
        danmuSegmentCache = null
        danmaku.detachSegmentCache()
        cache?.close()
    }

    fun loadLocalDanmakuText(text: String) {
        val loadSer = ++danmuLoadSerial
        val ownerSnap = danmuOwner
        closeSegmentedDanmuSession()
        danmuStatus.markLoading(DanmuOwnership.SourceKind.LOCAL_FILE)
        danmaku.enabled(true)
        danmaku.loadText(
            text,
            object : DanmakuView.Listener {
                override fun loaded(count: Int) {
                    if (loadSer != danmuLoadSerial || !isDanmuOwnerStillActive(ownerSnap)) return
                    danmakuLoaded = count > 0
                    if (count > 0) {
                        DanmuOwnership.GLOBAL.markConfirmedDanmuMounted(ownerSnap)
                        danmuStatus.markLoaded(DanmuOwnership.SourceKind.LOCAL_FILE, count, "", "")
                    } else {
                        danmuStatus.markNoComments(DanmuOwnership.SourceKind.LOCAL_FILE, "", "")
                    }
                    a.toast("已加载 $count 条弹幕")
                }

                override fun error(message: String) {
                    if (loadSer != danmuLoadSerial || !isDanmuOwnerStillActive(ownerSnap)) return
                    danmakuLoaded = false
                    danmuStatus.markParseError(DanmuOwnership.SourceKind.LOCAL_FILE, message)
                    a.notice(message)
                }
            }
        )
    }

    private fun maybeShowFirstPlayGestureHint() {
        if (a.isLive() || a.isCast() || a.miniMode || a.playerLocked || transitioning) return
        val slot = firstPlayGestureHintSlot() ?: return
        if (a.isTvDevice()) {
            val store = TvFirstPlayGuideOverlay.SharedPrefsStore(a)
            if (!TvFirstPlayGuideOverlay.shouldShowOnce(store)) return
            if (tvFirstPlayGuide == null) {
                tvFirstPlayGuide =
                    TvFirstPlayGuideOverlay(
                        a,
                        store,
                        { key -> buttons[key] },
                        {
                            firstPlayGestureHintSlot()?.visibility = View.GONE
                            focusPrimaryAction()
                        }
                    )
                slot.addView(tvFirstPlayGuide, FrameLayout.LayoutParams(-1, -1))
            }
            a.showControls(true)
            slot.isFocusable = true
            slot.visibility = View.VISIBLE
            tvFirstPlayGuide?.showAnimated()
            return
        }
        slot.visibility = View.GONE
    }

    fun isFirstPlayGuideShowing(): Boolean =
        tvFirstPlayGuide?.visibility == View.VISIBLE

    fun handleFirstPlayGuideKey(event: KeyEvent?): Boolean {
        val guide = tvFirstPlayGuide
        if (guide == null || guide.visibility != View.VISIBLE || event == null) return false
        return guide.dispatchKeyEvent(event)
    }

    private fun hideFirstPlayGestureHint() {
        tvFirstPlayGuide?.hideImmediate()
        firstPlayGestureHintSlot()?.visibility = View.GONE
    }

    fun displayPosition(actualPositionMs: Int): Int {
        if (lastSeekTargetMs >= 0) {
            val elapsed = SystemClock.uptimeMillis() - lastSeekTimeMs
            val seekInFlight = a.player?.isSeekInFlight() == true
            if (shouldHoldSeekTargetPosition(actualPositionMs, lastSeekTargetMs, elapsed, seekInFlight)) {
                return lastSeekTargetMs
            }
            if (!seekInFlight) {
                lastSeekTargetMs = -1
            }
        }
        return actualPositionMs
    }

    private fun populateTvToolbarButtons(row: LinearLayout, savedToolbarOrder: String, live: Boolean) {
        KinoPlaybackToolbarController.populateTvToolbarButtons(this, row, savedToolbarOrder, live)
    }

    /** Rebuilds the TV toolbar buttons in-place after custom order changes without interrupting playback. */
    fun rebuildTvToolbarFromPrefs() {
        KinoPlaybackToolbarController.rebuildTvToolbarFromPrefs(this)
    }

    fun effectivePlaybackSpeed(): Float {
        if ("live" == site.key) return 1.0f
        return TV_DRAMA_SPEED_SESSION.getSpeedForDrama(site, video)
    }

    internal fun updateRemoteSeekPreview(gesture: SeekGesture) {
        // Unified single-track Compose HUD owns all seek previews.
    }

    fun settleSeekPreview(target: Int, duration: Int) {
        // Unified single-track Compose HUD owns seek settle & fade-out.
    }

    fun cancelCommittedSeekPreview() {
        // No-op: unified Compose HUD handles seek state directly.
    }

    fun updateTouchSeekPreview(target: Int, duration: Int) {
        // Unified single-track Compose HUD owns all seek previews.
    }

    fun cancelSeekPreview() {
        // No-op: unified Compose HUD handles seek preview dismissal.
    }

    private fun styleModernTimeline(focused: Boolean) {
        styleTvTimeline(a, timeline, focused)
    }

    fun refreshPlayPauseGlyph() {
        KinoPlaybackToolbarController.refreshPlayPauseGlyph(this)
    }

    fun focusPrimaryAction() {
        a.playerChrome?.syncComposeChromeState()
        a.playerChrome?.composeHudBridge?.requestFocusTarget("primary_action")
    }

    fun restoreToolbarFocusAfterSubmenu() {
        a.playerChrome?.composeHudBridge?.requestFocusTarget("primary_action")
    }

    fun syncModernActionVisibility() {
        KinoPlaybackToolbarController.syncModernActionVisibility(this)
    }

    fun relayout(mobileLandscape: Boolean) {
        KinoPlaybackToolbarController.relayout(this, mobileLandscape)
    }

    private fun rebuildToolDock(mobileLandscape: Boolean) {
        KinoPlaybackToolbarController.rebuildToolDock(this, mobileLandscape)
    }

    fun registerHiddenAction(key: String, action: Runnable) {
        KinoPlaybackToolbarController.registerHiddenAction(this, key, action)
    }

    fun addModernIcon(
        row: LinearLayout,
        label: String,
        key: String,
        iconKind: Int,
        action: Runnable
    ): Button = KinoPlaybackToolbarController.addModernIcon(this, row, label, key, iconKind, action)

    fun add(row: LinearLayout, title: String, key: String, action: Runnable): Button =
        KinoPlaybackToolbarController.addClassicButton(this, row, title, key, action)

    fun lineIndex(): Int {
        val active = a.activeLine ?: return -1
        return video?.lines?.indexOf(active) ?: -1
    }

    fun episodeIndex(): Int {
        val episodes = a.activeLine?.episodes ?: return -1
        val active = a.activeEpisode ?: return -1
        val exact = episodes.indexOf(active)
        if (exact >= 0) return exact
        val activeUrl = active.url?.trim().orEmpty()
        val activeName = active.name?.trim().orEmpty()
        for (i in episodes.indices) {
            val cand = episodes[i] ?: continue
            val cUrl = cand.url?.trim().orEmpty()
            val cName = cand.name?.trim().orEmpty()
            if (activeUrl.isNotEmpty() && activeUrl == cUrl && (activeName.isEmpty() || activeName == cName)) {
                return i
            }
        }
        if (activeName.isNotEmpty()) {
            for (i in episodes.indices) {
                val cand = episodes[i] ?: continue
                if (activeName == cand.name?.trim().orEmpty()) {
                    return i
                }
            }
        }
        return -1
    }

    fun hasAlternativeLines(): Boolean {
        if ("live" == site.key) {
            val live = a.liveSession
            if (live != null && live.index >= 0 && live.index < live.channels.size) {
                val ch = live.channels[live.index]
                if (ch?.streams != null && ch.streams.size > 1) return true
            }
        }
        if (video?.lines != null && video.lines.size > 1) return true
        val qualities = resolved?.media?.optJSONArray("qualities")
        return qualities != null && qualities.length() > 1
    }

    fun openLinePickerFromError(anchorView: View?) {
        if (anchorView != null) {
            menuAnchor = anchorView
        }
        if ("live" == site.key) {
            a.chooseLiveStream()
        } else {
            chooseLine()
        }
    }

    internal fun choose(
        title: String,
        labels: Array<String>,
        selected: Int,
        action: PlayerBubble.IntAction,
    ) {
        showBubble(title, labels, selected, action, "", null)
    }

    internal fun choose(
        title: String,
        labels: Array<String>,
        selected: Int,
        action: PlayerBubble.IntAction,
        onCancelBack: Runnable?,
    ) {
        showBubble(title, labels, selected, action, "", onCancelBack)
    }

    @JvmOverloads
    fun message(text: String, onCancelBack: Runnable? = null) {
        showBubble("播放提示", arrayOf("完成"), -1, PlayerBubble.IntAction {}, text, onCancelBack)
    }

    @JvmOverloads
    internal fun showBubble(
        title: String,
        labels: Array<String>,
        selected: Int,
        action: PlayerBubble.IntAction,
        message: String,
        onCancelBack: Runnable? = null
    ) {
        val rows = ArrayList<PlayerBubble.Row>(labels.size)
        for (i in labels.indices) {
            val raw = labels[i]
            val checked = (i == selected) || raw.startsWith("✓")
            rows.add(PlayerBubble.Row.item(i, raw, checked))
        }
        showStructuredBubble(title, "", rows, selected, action, message, false, onCancelBack)
    }

    internal fun showStructuredBubble(
        title: String,
        statusBanner: String,
        rows: List<PlayerBubble.Row>,
        initialFocusActionIndex: Int,
        action: PlayerBubble.IntAction,
        message: String,
        forceShowHeading: Boolean,
        onCancelBack: Runnable?
    ) {
        TvDialogFocusCoordinator.safeDismiss(activeDialog)
        activeDialog = null
        skipCountdownPill?.dismissSilently()
        hideIntroSkipUndoBanner()
        if (menuAnchor == null || !UiCompat.isAttached(menuAnchor)) {
            menuAnchor = buttons["more"]
        }
        dialogOpen = true
        a.hideControls?.let { a.ui.removeCallbacks(it) }
        a.playerChrome?.syncComposeChromeState()
        val holder = arrayOfNulls<Dialog>(1)
        holder[0] =
            PlayerBubble.showStructured(
                a,
                menuAnchor,
                title,
                statusBanner,
                rows,
                initialFocusActionIndex,
                action,
                {
                    if (activeDialog === holder[0]) {
                        activeDialog = null
                        dialogOpen = false
                        a.playerChrome?.syncComposeChromeState()
                        a.scheduleHide()
                        a.ui.post {
                            if (a.playbackControls === this && !dialogOpen) {
                                restoreToolbarFocusAfterSubmenu()
                            }
                        }
                    }
                },
                message,
                forceShowHeading,
                onCancelBack
            )
        activeDialog = holder[0]
    }

    fun chooseEpisodes() {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodes(this)
    }

    fun chooseEpisodePage(line: Cms.Line, page: Int) {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodePage(this, line, page)
    }

    fun chooseEpisodeGroupList(line: Cms.Line, currentGroup: Int) {
        KinoPlaybackEpisodeAndLineMenus.chooseEpisodeGroupList(this, line, currentGroup)
    }

    @JvmOverloads
    fun chooseLine(onCancelBack: Runnable? = null) {
        if ("live" != site.key) {
            TvInPlayerSourceSwitcher.chooseLineOrSource(a, this, onCancelBack)
            return
        }
        KinoPlaybackEpisodeAndLineMenus.chooseLineBubble(this, onCancelBack)
    }

    fun hasAdjacentEpisode(direction: Int): Boolean = peekAdjacentEpisode(direction) != null

    fun peekAdjacentEpisodeName(direction: Int): String =
        peekAdjacentEpisode(direction)?.name?.trim().orEmpty()

    private fun resolveActiveLineAndNextIndex(direction: Int): Pair<Cms.Line, Int>? {
        val i = episodeIndex()
        val l = lineIndex()
        val lines = video?.lines
        if (l < 0 || i < 0 || lines == null || l >= lines.size) return null
        val line = lines[l] ?: return null
        val episodes = line.episodes
        if (episodes == null || episodes.isEmpty()) return null
        var next = i + direction
        if (com.poixtig.kino.core.KinoSettingsRepository.current(a).repeatMode == 2) {
            next = ((next % episodes.size) + episodes.size) % episodes.size
        }
        if (next < 0 || next >= episodes.size) return null
        return line to next
    }

    private fun peekAdjacentEpisode(direction: Int): Cms.Episode? {
        val (line, next) = resolveActiveLineAndNextIndex(direction) ?: return null
        return line.episodes[next]
    }

    fun isSkipCountdownActive(): Boolean = skipCountdownPill != null && skipCountdownPill.isActive()

    fun computeTopRightSkipMarginPx(): Int {
        val safeTop = a.playerChrome?.windowInsets?.top ?: 0
        if (a.controlsVisible) {
            return safeTop + a.dp(76f)
        }
        val topRightHudEnabled = a.prefs?.getBoolean(
            if (a.isLive()) Prefs.TV_LIVE_TOP_RIGHT_CLOCK else Prefs.TV_PLAYER_TOP_RIGHT_HUD,
            true,
        ) ?: true
        return safeTop + a.dp(if (topRightHudEnabled) 56f else 24f)
    }

    fun syncTopRightSkipOverlayMargins() {
        val targetTop = computeTopRightSkipMarginPx()
        fun applyTop(v: View?) {
            val lp = v?.layoutParams as? FrameLayout.LayoutParams ?: return
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop
                v.layoutParams = lp
            }
        }
        applyTop(skipCountdownPill)
        applyTop(introSkipUndoPill)
        applyTop(cloudSkipNoticePill)
    }

    fun showCloudSkipNoticePill(message: String) {
        val pill = cloudSkipNoticePill ?: return
        val label = cloudSkipNoticeLabel ?: return
        if (a.miniMode || isSkipCountdownActive() || isIntroSkipUndoActive()) return
        a.ui.removeCallbacks(hideCloudSkipNoticeRunnable)
        syncTopRightSkipOverlayMargins()
        label.text = "✦ $message"
        pill.visibility = View.VISIBLE
        a.ui.postDelayed(hideCloudSkipNoticeRunnable, 3400L)
    }

    fun hideCloudSkipNoticePill() {
        a.ui.removeCallbacks(hideCloudSkipNoticeRunnable)
        cloudSkipNoticePill?.visibility = View.GONE
    }

    private fun showIntroSkipUndoBanner() {
        PlaybackSkipCoordinator.showIntroSkipUndoBanner(this)
    }

    fun hideIntroSkipUndoBanner() {
        PlaybackSkipCoordinator.hideIntroSkipUndoBanner(this)
    }

    fun isIntroSkipUndoActive(): Boolean = PlaybackSkipCoordinator.isIntroSkipUndoActive(this)

    fun tryUndoAutoIntroSkipOnOk(): Boolean = PlaybackSkipCoordinator.tryUndoAutoIntroSkipOnOk(this)

    private fun undoAutoIntroSkipToStart() {
        PlaybackSkipCoordinator.undoAutoIntroSkipToStart(this)
    }

    private fun hasNextEpisode(): Boolean {
        val i = episodeIndex()
        val l = lineIndex()
        val lines = video?.lines
        if (l < 0 || i < 0 || lines == null || l >= lines.size) return false
        val line = lines[l] ?: return false
        val episodes = line.episodes
        if (episodes == null || episodes.isEmpty()) return false
        if (com.poixtig.kino.core.KinoSettingsRepository.current(a).repeatMode == 2) return episodes.size > 1
        return i + 1 < episodes.size
    }

    @JvmOverloads
    fun step(direction: Int, automatic: Boolean = false): Boolean {
        val (line, next) = resolveActiveLineAndNextIndex(direction) ?: return false
        val targetEp = line.episodes[next]
        transitioning = true
        resetEpisodeTransientState()
        markSleepTimerInPlaceSwitch()
        if (automatic && direction > 0) {
            val nextName = targetEp?.name?.trim().orEmpty()
            a.toast(if (nextName.isEmpty()) "即将连播下一集" else "即将连播下一集 · $nextName")
        }
        PlaybackController.changeEpisode(a, site, video, line, targetEp, 0, automatic)
        return true
    }

    fun reload(preserve: Boolean) {
        val position =
            if (preserve && a.prepared) a.player?.getCurrentPosition() ?: 0 else 0
        markSleepTimerInPlaceSwitch()
        if (a.activeLine != null && a.activeEpisode != null) {
            a.changeEpisode(site, video, a.activeLine, a.activeEpisode, position)
        } else {
            a.resumeAt = position
            a.playerPage(site, video, resolved)
        }
    }

    fun speed() {
        KinoPlaybackEngineMenus.speed(this)
    }

    @JvmOverloads
    fun aspect(onCancelBack: Runnable? = null) {
        KinoPlaybackEngineMenus.aspect(this, onCancelBack)
    }

    fun openExternalPlayer() {
        KinoPlaybackEngineMenus.openExternalPlayer(this)
    }

    @JvmOverloads
    fun engine(onCancelBack: Runnable? = null) {
        KinoPlaybackEngineMenus.engine(this, onCancelBack)
    }

    @JvmOverloads
    fun output(onCancelBack: Runnable? = null) {
        KinoPlaybackEngineMenus.output(this, onCancelBack)
    }

    @JvmOverloads
    fun decoder(onCancelBack: Runnable? = null) {
        KinoPlaybackEngineMenus.decoder(this, onCancelBack)
    }

    @JvmOverloads
    fun decoderMenu(onCancelBack: Runnable? = null) {
        KinoPlaybackEngineMenus.decoderMenu(this, onCancelBack)
    }

    private fun startSegmentedDanmuSession(config: DanmuSettingsPanel.DanmuConfig, showUserFeedback: Boolean) {
        danmuController.startSegmentedDanmuSession(config, showUserFeedback)
    }

    private fun playbackDanmuConfig(): DanmuSettingsPanel.DanmuConfig =
        danmuController.playbackDanmuConfig()

    fun openDanmuSettingsPanel() {
        danmuController.openDanmuSettingsPanel()
    }

    fun openManualDanmuSearchDialog(onCancelBack: Runnable?) {
        danmuController.openManualDanmuSearchDialog(onCancelBack)
    }

    fun bindManualDanmuCandidate(cand: DanmuProvider.Candidate) {
        danmuController.bindManualDanmuCandidate(cand)
    }

    fun danmaku() {
        danmuController.danmaku()
    }

    fun danmaku(onCancelBack: Runnable?) {
        danmuController.danmaku(onCancelBack)
    }

    @Throws(Exception::class)
    private fun applyPlayerAudioEffects(preset: Int, boostDb: Int) {
        val player = a.player ?: throw IllegalStateException()
        if (player.supportsInAppAudioEffects()) {
            effects.close()
            player.applyInAppAudioEffect(preset)
            player.applyInAppLoudnessBoost(boostDb)
            return
        }
        if (player is MpvPlayer) {
            effects.close()
            player.applyLoudnessBoost(boostDb)
            if (preset != 0) throw IllegalStateException("MPV 引擎暂不使用系统音效接口")
            return
        }
        if (PlaybackEffects.shouldUsePlatformAudioFx(false, false)) {
            effects.audio(player.getAudioSessionId(), preset)
            effects.applyLoudness(player.getAudioSessionId(), boostDb)
        }
    }

    private fun warnIfTvSystemAudioMuted() {
        if (a.isCast() || tvMuteHintShownForEpisode) return
        try {
            val am = a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val muted = Build.VERSION.SDK_INT >= 23 && am.isStreamMute(AudioManager.STREAM_MUSIC)
            if (muted || vol <= 0) {
                tvMuteHintShownForEpisode = true
                a.toast("电视当前处于静音或音量为 0，请按遥控器音量+恢复声音")
            }
        } catch (_: Throwable) {
        }
    }

    fun volumeBoostSummary(): String {
        val db = com.poixtig.kino.core.KinoSettingsRepository.current(a).loudnessBoost.coerceIn(0, 15)
        return if (db <= 0) "关闭" else "+$db dB"
    }

    @JvmOverloads
    fun volumeBoost(onCancelBack: Runnable? = null) {
        val levels = intArrayOf(0, 3, 6, 9, 12, 15)
        val labels = arrayOf(
            "关闭（0 dB · 原声响度）",
            "轻度增强（+3 dB）",
            "标准增强（+6 dB · 推荐）",
            "较强增强（+9 dB）",
            "强力增强（+12 dB）",
            "最大增强（+15 dB）",
        )
        val curDb = com.poixtig.kino.core.KinoSettingsRepository.current(a).loudnessBoost.coerceIn(0, 15)
        var selected = 0
        var bestDiff = Int.MAX_VALUE
        for (i in levels.indices) {
            val diff = kotlin.math.abs(levels[i] - curDb)
            if (diff < bestDiff) {
                bestDiff = diff
                selected = i
            }
        }
        choose(
            "音量增益 · 当前 ${volumeBoostSummary()}（即时生效）",
            labels,
            selected,
            PlayerBubble.IntAction { i ->
                val targetDb = levels[i.coerceIn(0, levels.lastIndex)]
                val preset = com.poixtig.kino.core.KinoSettingsRepository.current(a).audioEffect
                com.poixtig.kino.core.KinoSettingsRepository.setLoudnessBoost(a, targetDb)
                try {
                    applyPlayerAudioEffects(preset, targetDb)
                    a.toast(if (targetDb <= 0) "已关闭音量增益" else "音量增益已调至 +$targetDb dB")
                } catch (_: Exception) {
                    a.toast(if (targetDb <= 0) "已关闭音量增益（下次播放生效）" else "已保存音量增益 +$targetDb dB")
                }
            },
            onCancelBack,
        )
    }

    @JvmOverloads
    fun soundEffect(onCancelBack: Runnable? = null) {
        choose(
            "音效（以后播放沿用）",
            arrayOf("原声", "影院", "人声清晰", "夜间模式"),
            com.poixtig.kino.core.KinoSettingsRepository.current(a).audioEffect,
            PlayerBubble.IntAction { i ->
                try {
                    val boost = com.poixtig.kino.core.KinoSettingsRepository.current(a).loudnessBoost
                    applyPlayerAudioEffects(i, boost)
                    com.poixtig.kino.core.KinoSettingsRepository.setAudioEffect(a, i)
                } catch (_: Exception) {
                    message("这台设备当前音轨未提供可用音效接口。", onCancelBack)
                }
            },
            onCancelBack
        )
    }

    @JvmOverloads
    fun pictureEffect(onCancelBack: Runnable? = null) {
        choose(
            "画面色彩（以后播放沿用）",
            arrayOf("原始画面", "明亮", "影院", "柔和"),
            com.poixtig.kino.core.KinoSettingsRepository.current(a).pictureEffect,
            PlayerBubble.IntAction { i ->
                if (i > 0 && !surface.supportsPicture()) {
                    message(
                        "当前使用保真输出，保留原始色彩。需要应用内调色时，可在“播放器与解码”选择兼容输出；HDR 内容建议保持保真输出。",
                        onCancelBack
                    )
                    return@IntAction
                }
                PlaybackEffects.picture(surface, i)
                com.poixtig.kino.core.KinoSettingsRepository.setPictureEffect(a, i)
            },
            onCancelBack
        )
    }

    fun close() {
        cancelSourceWarmup()
        cancelPendingSkipTap()
        markerObservedPlayer?.setOnSeekPositionListener(null)
        markerObservedPlayer = null
        // Drop unidentified-media session markers with their owning player controls.
        resetMarkers()
        surface.setFrameAdvancing(false)
        TvDialogFocusCoordinator.safeDismiss(activeDialog)
        activeDialog = null
        com.poixtig.kino.compose.KinoComposePlaybackDrawer.dismissIfShowing()
        skipCountdownPill?.dismissSilently()
        hideIntroSkipUndoBanner()
        hideSleepWarning()
        val preserveSleep =
            preserveSleepTimerForInPlaceSwitch &&
                !a.isFinishing &&
                (Build.VERSION.SDK_INT < 17 || !a.isDestroyed)
        val suspended = a.stoppedTvPlayback?.screen === a.current
        SESSION_SLEEP_TIMER.onPlayerSessionClosed(preserveSleep || suspended)
        if (preserveSleep) {
            // If an in-place switch was aborted or left playback before constructing a replacement
            // PlaybackControls, clear the sleep timer on the very next UI frame.
            a.ui.post {
                if (a.playbackControls == null || a.current?.player != true) {
                    clearSleepTimerOnLeave()
                }
            }
        } else {
            preserveSleepTimerForInPlaceSwitch = false
        }
        effects.close()
        danmuLoadSerial++
        closeSegmentedDanmuSession()
        hideFirstPlayGestureHint()
        danmaku.close()
    }

    fun applySubtitleStyle() {
        val cfg = com.poixtig.kino.core.KinoSettingsRepository.current(a)
        val size = cfg.subtitleSizeSp
        val bottomDp = cfg.subtitleBottomPct
        val stylePreset = cfg.subtitleStyle
        val weight = cfg.subtitleWeight
        val offsetX = cfg.subtitleOffsetX
        subtitle.applyStylePreset(stylePreset, weight)
        subtitle.setSubtitleSizeValue(size)
        subtitle.setSubtitleBottomDp(bottomDp)
        subtitle.setHorizontalOffsetPercent(offsetX)
        (a.player as? MpvPlayer)?.applySubtitleAppearance(size, weight, bottomDp, stylePreset)
        danmaku.setSubtitleBottomClearanceDp(bottomDp + 28f)
        visible(a.controlsVisible)
    }

    fun subtitleStyleLabel(): String {
        val style = com.poixtig.kino.core.KinoSettingsRepository.current(a).subtitleStyle
        return SubtitleOverlayView.STYLE_LABELS[style]
    }

    fun subtitleStyleShortLabel(): String {
        val style = com.poixtig.kino.core.KinoSettingsRepository.current(a).subtitleStyle
        return SubtitleOverlayView.styleShortName(style)
    }

    fun subtitleQuickMenu() {
        trackController.subtitleQuickMenu()
    }

    fun tracks(type: Int) {
        trackController.tracks(type)
    }

    fun skip(intro: Boolean) {
        PlaybackSkipCoordinator.skip(this, intro)
    }

    @JvmOverloads
    fun openMergedSkipPanel(onCancelBack: Runnable? = null) {
        PlaybackSkipCoordinator.openMergedSkipPanel(this, onCancelBack)
    }

    fun skipMenuSummary(): String = PlaybackSkipCoordinator.skipMenuSummary(this)

    private fun buildCloudRecognitionHeader(): String =
        PlaybackSkipCoordinator.buildCloudRecognitionHeader(this)

    @JvmOverloads
    fun repeat(onCancelBack: Runnable? = null) {
        choose(
            "循环播放（以后播放沿用）",
            arrayOf("关闭", "单集循环", "列表循环"),
            com.poixtig.kino.core.KinoSettingsRepository.current(a).repeatMode,
            PlayerBubble.IntAction { i ->
                com.poixtig.kino.core.KinoSettingsRepository.setRepeatMode(a, i)
                a.player?.let { player ->
                    player.setRepeatOne(
                        shouldEnableNativeRepeatOne(
                            i,
                            if (a.isTvDevice()) {
                                outroPosition(player.getDuration()) == 0L
                            } else {
                                getVideoOutro(a, site, video) == 0
                            }
                        )
                    )
                }
                updateLabels()
            },
            onCancelBack
        )
    }

    @JvmOverloads
    fun sleepTimerMenu(onCancelBack: Runnable? = null) {
        val now = SystemClock.elapsedRealtime()
        choose(
            "定时关闭（${SESSION_SLEEP_TIMER.summaryLabel(now)}）",
            SleepTimerSheet.PRESET_LABELS,
            SESSION_SLEEP_TIMER.getMode(),
            PlayerBubble.IntAction { idx ->
                val t = SystemClock.elapsedRealtime()
                SESSION_SLEEP_TIMER.selectPreset(idx, t)
                sleepWarningPill?.hide()
                a.playerChrome?.syncSleepHudPill(t)
                refreshMarkerPlaybackMode()
                buttons[TvPlayerToolbarOrder.KEY_SLEEP_TIMER]?.invalidate()
                a.toast(
                    if (idx == SleepTimerSheet.MODE_OFF) {
                        "已关闭定时停止"
                    } else {
                        "已开启定时关闭：${SleepTimerSheet.PRESET_LABELS[idx]}"
                    }
                )
            },
            onCancelBack
        )
    }

    fun triggerSleepExpiry() {
        sleepWarningPill?.hide()
        skipCountdownPill?.dismissSilently()
        if (a.prepared) {
            try {
                a.player?.pause()
            } catch (_: Exception) {
            }
        }
        a.playing = false
        a.playbackLayer?.keepScreenOn = false
        a.playerChrome?.syncSleepHudPill(0L)
        a.playStatus?.text = "定时关闭已触发 · 已停止播放"
        a.toast("定时关闭已到点，已停止播放")
        if (!a.isFinishing && !a.isDestroyed) {
            a.leavePlayback()
        }
    }

    private fun executeSkipAction(intro: Boolean, targetPositionMs: Int) {
        PlaybackSkipCoordinator.executeSkipAction(this, intro, targetPositionMs)
    }

    fun openEpisodesMenu() {
        if (a.isLive()) return
        if (a.controlsVisible) {
            PlaybackController.showControls(a, false)
        }
        val l = lineIndex()
        val lines = video?.lines
        if (l >= 0 && lines != null && l < lines.size) {
            val line = lines[l]
            if (line?.episodes != null && line.episodes.size > 1) {
                chooseEpisodes()
                return
            }
        }
        if (lines != null && lines.size > 1) {
            chooseLine()
            return
        }
        PlaybackController.showControls(a, true, false)
        focusPrimaryAction()
    }

    @JvmOverloads
    fun more(initialFocusActionIndex: Int = 0) {
        KinoPlaybackMoreMenu.more(this, initialFocusActionIndex)
    }

    fun updateLabels() {
        KinoPlaybackToolbarController.updateLabels(this)
    }

    fun skipLabel(seconds: Int): String = if (seconds == 0) "关闭" else a.time(seconds * 1000)

    fun applyExternalDanmaku(rawUrl: String?) {
        danmuController.applyExternalDanmaku(rawUrl)
    }

    fun applyExternalDanmaku(rawUrl: String?, pushOwner: DanmuOwnership.RequestContext?) {
        danmuController.applyExternalDanmaku(rawUrl, pushOwner)
    }

    private fun collectResolvedDanmakuUrls(): List<String> =
        danmuController.collectResolvedDanmakuUrls()

    private fun loadDanmakuCandidateChain(candidates: List<String>, index: Int, showUserError: Boolean) {
        danmuController.loadDanmakuCandidateChain(candidates, index, showUserError)
    }

    fun retryCurrentEpisodeDanmu(showFeedback: Boolean) {
        danmuController.retryCurrentEpisodeDanmu(showFeedback)
    }

    fun selectAndRememberSubtitle(trackIndex: Int, rawLabel: String?) {
        trackController.selectAndRememberSubtitle(trackIndex, rawLabel)
    }

    fun selectAndRememberAudio(trackIndex: Int, rawLabel: String?) {
        trackController.selectAndRememberAudio(trackIndex, rawLabel)
    }

    fun onPlayerTextTracksChanged() {
        trackController.onPlayerTextTracksChanged()
    }

    fun onPlayerAudioTracksChanged() {
        trackController.onPlayerAudioTracksChanged()
    }

    private fun applyRememberedSubtitleIfNeeded() {
        trackController.applyRememberedSubtitleIfNeeded()
    }

    private fun applyPreferredAudioIfNeeded() {
        trackController.applyPreferredAudioIfNeeded()
    }

    fun prepared() {
        resetEpisodeTransientState()
        val player = a.player ?: return
        if (!a.isLive() && !a.isCast()) {
            markerObservedPlayer = player
            player.setOnSeekPositionListener { cbPlayer, actualPosition ->
                if (a.playbackControls === this &&
                    a.player === player &&
                    cbPlayer === player &&
                    markerObservedPlayer === player
                ) {
                    markerTail.observe(actualPosition)
                }
            }
        }
        if (resolved?.media?.optString("danmaku").orEmpty().isEmpty()) {
            val recentDm = CspEngine.consumeRecentPluginDanmaku(danmuOwner, 25000L)
            if (recentDm.isNotEmpty()) {
                applyExternalDanmaku(recentDm, danmuOwner)
            }
        }
        val prefs = a.prefs
        val dmCandidates = collectResolvedDanmakuUrls()
        if (playbackDanmuConfig().enabled &&
            com.poixtig.kino.core.KinoSettingsRepository.current(a).danmakuDefault &&
            !danmakuLoaded &&
            dmCandidates.isNotEmpty()
        ) {
            loadDanmakuCandidateChain(dmCandidates, 0, false)
        } else if (!danmakuLoaded && !a.isLive() && !a.isCast()) {
            val dmCfg = playbackDanmuConfig()
            danmaku.applyConfig(dmCfg)
            if (dmCfg.enabled && dmCfg.serverUrls.isNotEmpty()) {
                startSegmentedDanmuSession(dmCfg, false)
            }
        }
        danmuMountHook?.run()
        val initCfg = com.poixtig.kino.core.KinoSettingsRepository.current(a)
        PlaybackEffects.picture(surface, initCfg.pictureEffect)
        try {
            applyPlayerAudioEffects(
                initCfg.audioEffect,
                initCfg.loudnessBoost
            )
        } catch (_: Throwable) {
        }
        warnIfTvSystemAudioMuted()
        var duration = player.getDuration()
        val bmDuration = a.playingBookmark?.duration ?: 0
        if (duration <= 0 && bmDuration > 0) {
            duration = bmDuration
        }
        timeline.isEnabled = duration > 0
        timeline.max = if (duration > 0) duration else 100
        if (duration <= 0) timeline.progress = 0
        timeline.keyProgressIncrement = 15000
        val explicitRestart = a.resumeAt < 0
        val historyResume = a.resumeAt > 0
        val seek =
            if ("live" == site.key || explicitRestart) {
                0
            } else if (historyResume) {
                a.resumeAt
            } else {
                introPosition(duration)
            }
        a.resumeAt = 0
        if (seek > 0) {
            if (duration > 0) {
                if (seek < duration - 1000) {
                    pendingResumeMs = 0
                    pendingResumeIsIntro = false
                    if (!historyResume &&
                        !a.miniMode &&
                        skipCountdownPill != null &&
                        PlayerHudPrefs.isSkipCountdownEnabled(a)
                    ) {
                        pendingIntroSkipMs = seek
                        val hasModalDialog = activeDialog?.isShowing == true
                        if (canRunSkipCountdown()) {
                            hideCloudSkipNoticePill(); syncTopRightSkipOverlayMargins(); skipCountdownPill.start(true, seek, !a.controlsVisible, hasModalDialog)
                        }
                    } else {
                        recordUserSeek(seek)
                        player.seekTo(seek)
                        if (historyResume) {
                            a.toast("已为您续播至 ${PlaybackController.formatTime(seek)}")
                        } else if (!introAutoSkipCancelledForEpisode) {
                            showIntroSkipUndoBanner()
                        }
                    }
                }
            } else {
                pendingResumeMs = seek
                pendingResumeIsIntro = !historyResume
                if (historyResume) {
                    a.toast("已为您续播至 ${PlaybackController.formatTime(seek)}")
                }
            }
        }
        if ("live" == site.key) {
            player.setSpeed(1.0f)
        } else {
            val speed = effectivePlaybackSpeed()
            if (player.javaClass != MoviePlayer::class.java || player.getSpeed() != speed) {
                player.setSpeed(speed)
            }
            onDanmuPlaySpeedChanged(speed)
            player.setRepeatOne(
                shouldEnableNativeRepeatOne(
                    com.poixtig.kino.core.KinoSettingsRepository.current(a).repeatMode,
                    if (a.isTvDevice()) {
                        outroPosition(duration) == 0L
                    } else {
                        getVideoOutro(a, site, video) == 0
                    }
                )
            )
        }
        updateLabels()
        syncModernActionVisibility()
        refreshPlayPauseGlyph()
        applyRememberedSubtitleIfNeeded()
        applyPreferredAudioIfNeeded()
        resolveCommunitySkipIfNeeded(duration)
        if (!subtitlePrefAppliedForEpisode || !audioPrefAppliedForEpisode) {
            a.ui.postDelayed(
                {
                    if (a.playbackControls === this && a.player === player && a.prepared) {
                        applyRememberedSubtitleIfNeeded()
                        applyPreferredAudioIfNeeded()
                    }
                },
                750L
            )
        }
        if (a.playerChrome?.automaticEpisode != true) {
            maybeShowFirstPlayGestureHint()
        }
    }

    private fun tickSleepTimer() {
        if (!SESSION_SLEEP_TIMER.isActive()) {
            hideSleepWarning()
            a.playerChrome?.syncSleepHudPill(0L)
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (SESSION_SLEEP_TIMER.tick(now)) {
            triggerSleepExpiry()
            return
        }
        val chrome = a.playerChrome
        if (chrome != null &&
            !PlayerChrome.shouldSuppressLiveHudRedraws(
                a.isTvDevice(),
                chrome.hdrSurfaceActive,
                a.controlsVisible
            )
        ) {
            chrome.syncSleepHudPill(now)
        }
        val pill = sleepWarningPill ?: return
        if (SESSION_SLEEP_TIMER.shouldShowPreExpiryWarning(now)) {
            val wasShowing = pill.isShowing()
            val secLeft = (SESSION_SLEEP_TIMER.remainingMs(now) + 999L) / 1000L
            pill.showCountdownSeconds(secLeft)
            if (!wasShowing) {
                syncSleepWarningTvFocusLinks(true)
                if (!dialogOpen &&
                    (activeDialog?.isShowing != true) &&
                    a.markerHost == null &&
                    !a.seekGesture.active &&
                    (skipCountdownPill == null || !skipCountdownPill.isActive())
                ) {
                    if (!a.controlsVisible) {
                        a.showControls(true)
                    }
                    pill.requestInitialTvFocus()
                }
            }
        } else {
            hideSleepWarning()
        }
    }

    fun tick() {
        syncDanmuPlaybackState()
        syncSkipCountdownLifecycle()
        tickSleepTimer()
        if (a.markerHost != null || a.seekGesture.active) return
        if ("live" == site.key) return
        val player = a.player
        if (player == null || !a.prepared || isUserSeeking()) return
        var duration = player.getDuration()
        val bmDuration = a.playingBookmark?.duration ?: 0
        if (duration <= 0 && bmDuration > 0) {
            duration = bmDuration
        }
        if (pendingResumeMs > 0 && duration > 0) {
            val target = pendingResumeMs
            val isIntroPending = pendingResumeIsIntro
            pendingResumeMs = 0
            pendingResumeIsIntro = false
            val curPosNow = player.getCurrentPosition()
            if (target < duration - 1000) {
                if (isIntroPending) {
                    if (curPosNow < target - 1000) {
                        if (!a.miniMode &&
                            skipCountdownPill != null &&
                            PlayerHudPrefs.isSkipCountdownEnabled(a)
                        ) {
                            pendingIntroSkipMs = target
                        } else {
                            recordUserSeek(target)
                            player.seekTo(target)
                        }
                    }
                } else if (curPosNow < min(target - 2000, 5000)) {
                    recordUserSeek(target)
                    player.seekTo(target)
                }
            }
        }
        val actualPosition = player.getCurrentPosition()
        reconcileDetachedSegmentedDanmuSession()
        if (danmaku.enabled && danmaku.hasSegmentCache()) {
            danmuSegmentCache?.onPlaybackTick(actualPosition.toLong(), player.isPlaying())
        }
        val position = displayPosition(actualPosition)
        com.poixtig.kino.core.KinoPlaybackStateStore.onProgress(
            positionMs = position.toLong(),
            durationMs = duration.toLong(),
            bufferedMs = position.toLong(),
        )
        if (a.controlsVisible) {
            syncTimelineView(position, duration)
        }
        if (!transitioning &&
            duration > 60_000 &&
            communitySkipResolvedDurSec == 0 &&
            !communitySkipQuerying &&
            communitySkipQueryCompleted &&
            TvCommunitySkipClient.isEnabled(a)
        ) {
            resolveCommunitySkipIfNeeded(duration)
        }
        if (!transitioning &&
            PlayerHudPrefs.isSkipIntroEnabled(a) &&
            !introAutoSkipCancelledForEpisode &&
            !communityIntroTriggeredForEpisode &&
            getVideoIntro(a, site, video) <= 0 &&
            (communityIntroStartSec > 3 || communitySkipManualOnly) &&
            communityIntroSec > communityIntroStartSec + 3 &&
            duration > 0
        ) {
            val startMs = communityIntroStartSec * 1000
            val targetMs = communityIntroSec * 1000
            if (actualPosition in startMs until (targetMs - 2000) && targetMs < duration - 5000) {
                communityIntroTriggeredForEpisode = true
                introSkipUndoReturnMs = startMs
                val useCountdown =
                    communitySkipManualOnly || PlayerHudPrefs.isSkipCountdownEnabled(a)
                if (!a.miniMode &&
                    skipCountdownPill != null &&
                    useCountdown &&
                    canRunSkipCountdown()
                ) {
                    pendingIntroSkipMs = targetMs
                    val hasModalDialog = activeDialog?.isShowing == true
                    hideCloudSkipNoticePill(); syncTopRightSkipOverlayMargins(); skipCountdownPill.start(true, targetMs, !a.controlsVisible, hasModalDialog)
                } else if (!communitySkipManualOnly) {
                    recordUserSeek(targetMs)
                    player.seekTo(targetMs)
                    showIntroSkipUndoBanner()
                }
            }
        }
        if (pendingIntroSkipMs > 0 && duration > 0) {
            if (actualPosition >= pendingIntroSkipMs - 1000 || pendingIntroSkipMs >= duration - 1000) {
                pendingIntroSkipMs = 0
            } else if (skipCountdownPill != null &&
                !skipCountdownPill.isActive() &&
                PlayerHudPrefs.isSkipCountdownEnabled(a) &&
                canRunSkipCountdown()
            ) {
                val hasModalDialog = activeDialog?.isShowing == true
                hideCloudSkipNoticePill(); syncTopRightSkipOverlayMargins(); skipCountdownPill.start(true, pendingIntroSkipMs, !a.controlsVisible, hasModalDialog)
            }
        }
        val tailNode = outroPosition(duration)
        markerTail.node(tailNode)
        markerTail.observe(actualPosition.toLong())
        if (!transitioning &&
            !outroSkipCancelledForEpisode &&
            canRunSkipCountdown() &&
            duration > 0 &&
            tailNode > 0L &&
            tailNode < duration &&
            (if (a.isTvDevice()) markerTail.take(actualPosition.toLong()) else position >= tailNode)
        ) {
            if (!a.miniMode &&
                skipCountdownPill != null &&
                PlayerHudPrefs.isSkipCountdownEnabled(a)
            ) {
                if (!skipCountdownPill.isActive()) {
                    val hasModalDialog = activeDialog?.isShowing == true
                    hideCloudSkipNoticePill(); syncTopRightSkipOverlayMargins(); skipCountdownPill.start(
                        false,
                        tailNode.toInt(),
                        !a.controlsVisible,
                        hasModalDialog
                    )
                }
            } else {
                executeSkipAction(false, tailNode.toInt())
            }
        } else if (!transitioning &&
            !outroSkipCancelledForEpisode &&
            !a.miniMode &&
            a.isTvDevice() &&
            tailNode <= 0L &&
            duration >= 180_000 &&
            actualPosition > 0 &&
            duration - actualPosition <= 20_000 &&
            duration - actualPosition > 3_000 &&
            com.poixtig.kino.core.KinoSettingsRepository.current(a).autoNext &&
            !SESSION_SLEEP_TIMER.isEndOfEpisodeMode() &&
            hasNextEpisode() &&
            skipCountdownPill != null &&
            !skipCountdownPill.isActive() &&
            PlayerHudPrefs.isSkipCountdownEnabled(a) &&
            canRunSkipCountdown()
        ) {
            val hasModalDialog = activeDialog?.isShowing == true
            hideCloudSkipNoticePill(); syncTopRightSkipOverlayMargins(); skipCountdownPill.start(false, duration, !a.controlsVisible, hasModalDialog)
        }
    }

    fun completed() {
        if (SESSION_SLEEP_TIMER.onEpisodeCompleted()) {
            triggerSleepExpiry()
            return
        }
        val endCfg = com.poixtig.kino.core.KinoSettingsRepository.current(a)
        val autoNext = endCfg.autoNext
        val repeatList = endCfg.repeatMode == 2
        if (!transitioning && (autoNext || repeatList) && step(1, true)) return
        a.showControls(true)
        a.playStatus?.text = "播放结束 · 按确认重播"
    }

    fun resize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        a.playerChrome?.resolution(width, height)
        if (width <= 0 || height <= 0) return
        val layer = a.playbackLayer ?: return
        val screenW = layer.width
        val screenH = layer.height
        if (screenW <= 0 || screenH <= 0) {
            layer.post {
                if (a.playbackControls === this &&
                    videoWidth > 0 &&
                    videoHeight > 0 &&
                    layer.width > 0 &&
                    layer.height > 0
                ) {
                    resize(videoWidth, videoHeight)
                }
            }
            return
        }
        var w = screenW
        var h = screenH
        val mode = com.poixtig.kino.core.KinoSettingsRepository.current(a).aspectMode
        val ratio =
            when (mode) {
                2 -> 16f / 9f
                3 -> 4f / 3f
                else -> width.toFloat() / height.toFloat()
            }
        if (mode != 1) {
            if (mode == 4) {
                if (w.toFloat() / h > ratio) h = (w / ratio).roundToInt()
                else w = (h * ratio).roundToInt()
            } else if (w.toFloat() / h > ratio) {
                w = (h * ratio).roundToInt()
            } else {
                h = (w / ratio).roundToInt()
            }
        }
        surface.setLayoutParams(FrameLayout.LayoutParams(w, h, Gravity.CENTER))
        a.playerChrome?.updateVideoLayoutMetrics(screenW, screenH, w, h)
    }

    private fun syncTimelineView(position: Int, duration: Int) {
        if (duration > 0) {
            if (!timeline.isEnabled) timeline.isEnabled = true
            val maxVal = max(duration, position)
            if (timeline.max != maxVal) timeline.max = maxVal
            val clamped = max(0, min(position, maxVal))
            if (timeline.progress != clamped) {
                timeline.progress = clamped
            }
        } else {
            if (timeline.isEnabled) timeline.isEnabled = false
            if (timeline.max != 100) timeline.max = 100
            if (timeline.progress != 0) timeline.progress = 0
        }
    }

    fun visible(visible: Boolean) {
        val prefs = a.prefs
        if (visible &&
            a.isTvDevice() &&
            a.playbackControls === this &&
            !dialogOpen &&
            renderedTvToolbarOrder != null &&
            prefs != null &&
            renderedTvToolbarOrder != TvPlayerToolbarOrder.saved(prefs, a.isLive())
        ) {
            rebuildTvToolbarFromPrefs()
        }
        val player = a.player
        if (visible && player != null && a.prepared && !isUserSeeking() && "live" != site.key) {
            var dur = player.getDuration()
            val bmDuration = a.playingBookmark?.duration ?: 0
            if (dur <= 0 && bmDuration > 0) {
                dur = bmDuration
            }
            val pos = displayPosition(player.getCurrentPosition())
            syncTimelineView(pos, dur)
        }
        syncTopRightSkipOverlayMargins()
        if (visible && !lastControlsVisibleForSkip && skipCountdownPill != null && skipCountdownPill.isActive()) {
            skipCountdownPill.onExternalControlsShown()
        }
        lastControlsVisibleForSkip = visible
        val bottomDp = com.poixtig.kino.core.KinoSettingsRepository.current(a).subtitleBottomPct
        val basePx = a.dp(bottomDp.toFloat())
        val lp = subtitle.layoutParams as? FrameLayout.LayoutParams
        if (lp != null && lp.bottomMargin != basePx) {
            lp.bottomMargin = basePx
            subtitle.layoutParams = lp
        }
        val progressOnly = a.playerChrome?.progressOnlyMode == true
        if (a.isTvDevice()) {
            if (!modernTv || !visible || progressOnly || dialogOpen || a.miniMode) {
            } else {
            }
        }
        if (subtitle.isPreviewActive()) {
            subtitle.translationY = 0f
            return
        }
        val targetPx =
            if (visible) {
                a.dp(
                    (if (progressOnly) {
                        max(if (modernTv) 104 else 82, bottomDp + 16)
                    } else {
                        max(if (modernTv) 176 else 168, bottomDp + 24)
                    }).toFloat()
                )
            } else {
                basePx
            }
        subtitle.translationY = -(targetPx - basePx).toFloat()
        a.playerChrome?.syncComposeChromeState()
    }

    companion object {
        const val ICON_PLAY_PAUSE = 0
        const val ICON_NEXT = 1
        const val ICON_EPISODES = 2
        const val ICON_SUBTITLES = 3
        const val ICON_AUDIO = 4
        const val ICON_LINES = 5
        const val ICON_SPEED = 6
        const val ICON_MORE = 7
        const val ICON_SKIP_INTRO = 8
        const val ICON_SKIP_OUTRO = 9
        const val ICON_DECODER = 11
        const val ICON_DANMAKU = 12
        const val ICON_EPG = 14
        const val ICON_SLEEP_TIMER = 15
        const val ICON_ASPECT = 16

        const val SKIP_DOUBLE_CLICK_MS = 420L
        const val SKIP_TAP_SCHEDULE_SINGLE = 1
        const val SKIP_TAP_TRIGGER_DOUBLE = 2
        const val SKIP_TAP_FLUSH_OTHER_AND_SCHEDULE = 3
        const val INTRO_SKIP_UNDO_WINDOW_MS = 3000L
        const val EPISODE_GROUP_SIZE = 50

        // Session-scoped sleep timer (cold-start default OFF; persists across in-place episode
        // transitions within the same playback session, cleared on exit/destroy/new playback session).
        @JvmField val SESSION_SLEEP_TIMER: SleepTimerSheet.Controller = SleepTimerSheet.Controller()
        private var preserveSleepTimerForInPlaceSwitch = false

        /**
         * Session-scoped playback speed for TV: keeps user-adjusted speed across continuous episode/line
         * switches within the same drama, and automatically resets to 1.0x when returning to Home or
         * opening a different drama.
         */
        @JvmField val TV_DRAMA_SPEED_SESSION: TvDramaSpeedSession = TvDramaSpeedSession()

        @JvmField val SUBTITLE_SIZES = intArrayOf(28, 33, 38, 46, 56)
        @JvmField val SUBTITLE_SIZE_LABELS = arrayOf("极小", "小", "标准", "大", "超大")
        @JvmField val SUBTITLE_BOTTOMS = intArrayOf(12, 36, 56, 80, 112, 148)
        @JvmField val SUBTITLE_BOTTOM_LABELS = arrayOf("贴底", "标准", "略高", "中下", "偏高", "较高")

        @JvmStatic
        fun resetTvSessionSpeed() {
            TV_DRAMA_SPEED_SESSION.reset()
        }

        @JvmStatic
        fun markSleepTimerInPlaceSwitch() {
            preserveSleepTimerForInPlaceSwitch = true
        }

        @JvmStatic
        fun clearSleepTimerOnLeave() {
            preserveSleepTimerForInPlaceSwitch = false
            SESSION_SLEEP_TIMER.cancel()
        }

        @JvmStatic
        fun isSeekTimelineFocusable(
            live: Boolean,
            timelineVisible: Boolean,
            progressContainerVisible: Boolean
        ): Boolean =
            KinoPlaybackControlsPolicy.isSeekTimelineFocusable(
                live,
                timelineVisible,
                progressContainerVisible
            )

        private fun findDanmakuOverlayIndex(playbackLayer: ViewGroup?): Int {
            if (playbackLayer == null) return -1
            var found = -1
            for (i in 0 until playbackLayer.childCount) {
                val child = playbackLayer.getChildAt(i)
                if (child is DanmakuView || "danmaku-view" == child.tag) {
                    found = i
                }
            }
            return found
        }

        /**
         * Enforces strict playback layer Z-order: Video surface (0) -> DanmakuView (1) ->
         * SubtitleOverlayView (2) -> HUD overlays (3+), ensuring subtitles always render above danmaku.
         */
        @JvmStatic
        fun mountMediaOverlaysInZOrder(
            playbackLayer: ViewGroup?,
            danmakuView: View?,
            danmakuLp: ViewGroup.LayoutParams?,
            subtitleView: View?,
            subtitleLp: ViewGroup.LayoutParams?
        ) {
            if (playbackLayer == null) return
            if (danmakuView != null) {
                (danmakuView.parent as? ViewGroup)?.removeView(danmakuView)
                val danmakuIndex = min(1, playbackLayer.childCount)
                if (danmakuLp != null) {
                    playbackLayer.addView(danmakuView, danmakuIndex, danmakuLp)
                } else {
                    playbackLayer.addView(danmakuView, danmakuIndex)
                }
            }
            if (subtitleView != null) {
                (subtitleView.parent as? ViewGroup)?.removeView(subtitleView)
                val subtitleIndex =
                    if (danmakuView != null) {
                        val dmIdx = playbackLayer.indexOfChild(danmakuView)
                        if (dmIdx >= 0) dmIdx + 1 else min(2, playbackLayer.childCount)
                    } else {
                        val existingDmIdx = findDanmakuOverlayIndex(playbackLayer)
                        if (existingDmIdx >= 0) existingDmIdx + 1 else min(1, playbackLayer.childCount)
                    }
                if (subtitleLp != null) {
                    playbackLayer.addView(subtitleView, subtitleIndex, subtitleLp)
                } else {
                    playbackLayer.addView(subtitleView, subtitleIndex)
                }
            }
        }

        @JvmStatic
        fun decideSkipTap(
            pendingActive: Boolean,
            pendingIntro: Boolean,
            pendingAtMs: Long,
            tappedIntro: Boolean,
            nowMs: Long
        ): Int =
            KinoPlaybackControlsPolicy.decideSkipTap(
                pendingActive,
                pendingIntro,
                pendingAtMs,
                tappedIntro,
                nowMs,
                SKIP_DOUBLE_CLICK_MS
            )

        @JvmStatic
        fun captureSkipSecondsFromPlayback(
            intro: Boolean,
            currentPlayerPosMs: Int,
            currentPlayerDurMs: Int
        ): Int =
            KinoPlaybackControlsPolicy.captureSkipSecondsFromPlayback(
                intro,
                currentPlayerPosMs,
                currentPlayerDurMs
            )

        @JvmStatic
        fun resolveSkipDialogWidthPx(
            windowWidthPx: Int,
            maxWidthPx: Int,
            horizontalMarginPx: Int
        ): Int =
            KinoPlaybackControlsPolicy.resolveSkipDialogWidthPx(
                windowWidthPx,
                maxWidthPx,
                horizontalMarginPx
            )

        @JvmStatic
        fun shouldRecreateMarkerHost(
            hasExisting: Boolean,
            sameEpisode: Boolean,
            sameLine: Boolean,
            valid: Boolean
        ): Boolean =
            KinoPlaybackControlsPolicy.shouldRecreateMarkerHost(
                hasExisting,
                sameEpisode,
                sameLine,
                valid
            )

        @JvmStatic
        fun shouldEnableNativeRepeatOne(repeatMode: Int, noOutroSkip: Boolean): Boolean =
            KinoPlaybackControlsPolicy.shouldEnableNativeRepeatOne(
                repeatMode,
                noOutroSkip,
                SESSION_SLEEP_TIMER.isEndOfEpisodeMode()
            )

        @JvmStatic
        fun resolveEffectiveSeasonForPlayback(
            video: Cms.Video?,
            activeEp: Cms.Episode?,
            title: String?
        ): Int = KinoPlaybackControlsPolicy.resolveEffectiveSeasonForPlayback(video, activeEp, title)

        @JvmStatic
        fun shouldCloseDetachedSegmentCache(
            hasTrackedCache: Boolean,
            viewHasSegmentCache: Boolean
        ): Boolean =
            KinoPlaybackControlsPolicy.shouldCloseDetachedSegmentCache(
                hasTrackedCache,
                viewHasSegmentCache
            )

        @JvmStatic
        fun shouldHoldSeekTargetPosition(
            actualPositionMs: Int,
            seekTargetMs: Int,
            elapsedSinceSeekMs: Long,
            seekInFlight: Boolean
        ): Boolean =
            KinoPlaybackControlsPolicy.shouldHoldSeekTargetPosition(
                actualPositionMs,
                seekTargetMs,
                elapsedSinceSeekMs,
                seekInFlight
            )

        @JvmStatic
        fun styleTvTimeline(a: MainActivity, timeline: SeekBar, focused: Boolean) {
            KinoPlaybackToolbarController.styleTvTimeline(a, timeline, focused)
        }

        @JvmStatic
        fun danmuServerSignature(cfg: DanmuSettingsPanel.DanmuConfig?): String =
            PlaybackDanmuController.danmuServerSignature(cfg)

        @JvmStatic
        fun shouldApplyAsyncMatchResult(
            requestCfg: DanmuSettingsPanel.DanmuConfig?,
            latestCfg: DanmuSettingsPanel.DanmuConfig?
        ): Boolean = PlaybackDanmuController.shouldApplyAsyncMatchResult(requestCfg, latestCfg)

        @JvmStatic
        fun shouldStartSegmentedSessionOnConfigUpdate(
            enabled: Boolean,
            serverUrls: String?,
            hasActiveSegmentedSession: Boolean,
            hasLegacyLoadedDanmaku: Boolean,
            previousServerSignature: String?,
            nextServerSignature: String?
        ): Boolean =
            PlaybackDanmuController.shouldStartSegmentedSessionOnConfigUpdate(
                enabled,
                serverUrls,
                hasActiveSegmentedSession,
                hasLegacyLoadedDanmaku,
                previousServerSignature,
                nextServerSignature
            )

        @JvmStatic
        internal fun showSubtitleStyleDrawer(
            a: MainActivity,
            selectedIndex: Int,
            onSelect: PlayerBubble.IntAction
        ) {
            PlaybackDialogs.showSubtitleStyleDrawer(a, selectedIndex, onSelect)
        }

        @JvmStatic
        internal fun showSubtitleAdjuster(
            a: MainActivity,
            liveSub: SubtitleOverlayView?,
            onChanged: Runnable?
        ) {
            PlaybackDialogs.showSubtitleAdjuster(a, liveSub, onChanged)
        }

        @JvmStatic
        fun getVideoIntro(a: MainActivity, site: Cms.Site?, video: Cms.Video?): Int =
            PlaybackDialogs.getVideoIntro(a, site, video)

        @JvmStatic
        fun getVideoOutro(a: MainActivity, site: Cms.Site?, video: Cms.Video?): Int =
            PlaybackDialogs.getVideoOutro(a, site, video)

        @JvmStatic
        fun setVideoSkip(
            a: MainActivity,
            site: Cms.Site?,
            video: Cms.Video?,
            intro: Boolean,
            seconds: Int
        ) {
            PlaybackDialogs.setVideoSkip(a, site, video, intro, seconds)
        }

        @JvmStatic
        fun countVideoSkipRecords(a: MainActivity): Int = PlaybackDialogs.countVideoSkipRecords(a)

        @JvmStatic
        fun clearVideoSkipRecords(a: MainActivity, onChanged: Runnable?) {
            PlaybackDialogs.clearVideoSkipRecords(a, onChanged)
        }

        @JvmStatic
        fun showSkipAdjuster(
            a: MainActivity,
            intro: Boolean,
            currentPlayerPosMs: Int,
            currentPlayerDurMs: Int,
            onChanged: Runnable?
        ) {
            PlaybackDialogs.showSkipAdjuster(
                a,
                intro,
                currentPlayerPosMs,
                currentPlayerDurMs,
                onChanged
            )
        }

        @JvmStatic
        fun showVideoSkipRecordsDialog(a: MainActivity, onChanged: Runnable?) {
            PlaybackDialogs.showVideoSkipRecordsDialog(a, onChanged)
        }

        @JvmStatic
        fun showSkipAdjuster(
            a: MainActivity,
            site: Cms.Site?,
            video: Cms.Video?,
            intro: Boolean,
            currentPlayerPosMs: Int,
            currentPlayerDurMs: Int,
            onChanged: Runnable?
        ) {
            PlaybackDialogs.showSkipAdjuster(
                a,
                site,
                video,
                intro,
                currentPlayerPosMs,
                currentPlayerDurMs,
                onChanged
            )
        }
    }
}
