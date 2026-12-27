// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.format.DateFormat
import android.text.style.ReplacementSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.hud.EpisodeHoldSwitchOverlay
import com.poixtig.kino.hud.PlayerHudPrefs
import com.poixtig.kino.hud.SlimProgressBar
import com.poixtig.kino.hud.StartSpecBanner
import com.poixtig.kino.media.KinoPlaybackStageTracker
import java.util.Collections

/** Three independent floating regions with one visibility/focus owner. */
internal class PlayerChrome @JvmOverloads constructor(
    host: MainActivity,
    video: Cms.Video?,
    episode: Cms.Episode?,
    live: Boolean,
    siteKey: String? = "",
    automaticEpisode: Boolean = false
) {

    /**
     * Pure-JVM state holder separating initial loading, first-frame waiting, mid-playback
     * buffering, and terminal stalled error so 1Hz UI clock refreshes never clobber active
     * buffering percentages or overwrite a terminal black-screen failure back into waiting.
     */
    class OverlayState {
        @JvmField var loading: Boolean = true
        @JvmField var waitingForFirstFrame: Boolean = false
        @JvmField var buffering: Boolean = false
        @JvmField var bufferingPercent: Int = -1
        @JvmField var terminalError: Boolean = false
        @JvmField var loadingHeadline: String = ""
        @JvmField var statusText: String = ""
        @JvmField var controlsMustStayVisible: Boolean = false

        fun resetForEpisodeSwitch() {
            loading = true
            waitingForFirstFrame = false
            buffering = false
            bufferingPercent = -1
            terminalError = false
            loadingHeadline = "正在切换剧集…"
            statusText = "正在加载播放…"
            controlsMustStayVisible = false
        }

        fun setLoading(value: Boolean) {
            loading = value
            if (!value) {
                waitingForFirstFrame = false
            }
        }

        fun setTerminalError(message: String?) {
            terminalError = true
            controlsMustStayVisible = true
            loading = false
            waitingForFirstFrame = false
            buffering = false
            bufferingPercent = -1
            if (!message.isNullOrEmpty()) {
                statusText = message
            }
        }

        fun setWaitingForFirstFrame(waiting: Boolean, prepared: Boolean) {
            if (waiting && terminalError) return
            waitingForFirstFrame = waiting
            if (waiting) {
                loading = true
                loadingHeadline = "解码就绪，等待首帧画面…"
            } else if (prepared) {
                loading = false
            }
        }

        fun setBuffering(active: Boolean, percent: Int, prepared: Boolean) {
            if (terminalError && active) return
            buffering = active
            bufferingPercent = if (active) percent else -1
            if (active && prepared) {
                loadingHeadline =
                    if (percent in 0 until 100) "正在缓冲 $percent%" else "正在缓冲…"
            }
        }

        fun applyOutputOverlayMode(
            mode: PlaybackOutputState.UiOverlayMode?,
            stalledMessage: String?,
            prepared: Boolean
        ) {
            if (mode == null) return
            when (mode) {
                PlaybackOutputState.UiOverlayMode.INITIAL_LOADING -> {
                    terminalError = false
                    controlsMustStayVisible = false
                    loading = true
                    waitingForFirstFrame = false
                }
                PlaybackOutputState.UiOverlayMode.WAITING_FIRST_FRAME -> {
                    if (!terminalError) {
                        setWaitingForFirstFrame(true, prepared)
                    }
                }
                PlaybackOutputState.UiOverlayMode.PLAYBACK_BUFFERING -> {
                    terminalError = false
                    controlsMustStayVisible = false
                    waitingForFirstFrame = false
                    loading = false
                }
                PlaybackOutputState.UiOverlayMode.READY_CLEAN -> {
                    terminalError = false
                    controlsMustStayVisible = false
                    waitingForFirstFrame = false
                    loading = false
                }
                PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR -> {
                    terminalError = true
                    controlsMustStayVisible = true
                    loading = false
                    waitingForFirstFrame = false
                    buffering = false
                    bufferingPercent = -1
                    if (!stalledMessage.isNullOrEmpty()) {
                        statusText = stalledMessage
                    }
                }
            }
        }

        fun shouldShowSpinner(
            prepared: Boolean,
            blockingLoad: Boolean,
            miniMode: Boolean
        ): Boolean {
            if (terminalError || blockingLoad || miniMode) return false
            return (loading && (!prepared || waitingForFirstFrame)) || (buffering && prepared)
        }

        fun shouldShowTvStatus(prepared: Boolean, playing: Boolean): Boolean =
            loading || buffering || terminalError || !prepared || !playing
    }

    @JvmField val a: MainActivity = host
    @JvmField val modernTv: Boolean = host.prefs.getInt(Prefs.TV_PLAYER_STYLE, 0) == 0
    @JvmField val isLiveStream: Boolean = live
    @JvmField val overlay: FrameLayout
    @JvmField val topShade: View
    @JvmField val bottomShade: View
    @JvmField val dock: LinearLayout
    @JvmField val progress: LinearLayout
    @JvmField val heading: LinearLayout
    @JvmField val actionHost: LinearLayout?
    @JvmField val badgeRow: LinearLayout
    @JvmField val modernHeaderRow: LinearLayout?
    @JvmField val modernProgressRow: LinearLayout?
    @JvmField val mobileSpecBadgeRow: LinearLayout? = null
    @JvmField val loadingPill: LinearLayout
    @JvmField val loadingTitleText: TextView
    @JvmField val errorCard: LinearLayout
    @JvmField val errorTitleView: TextView
    @JvmField val errorDetailView: TextView
    @JvmField val errorHintView: TextView
    @JvmField val errorRetryBtn: Button
    @JvmField val errorSwitchLineBtn: Button
    @JvmField val errorDecoderBtn: Button
    @JvmField val errorLogBtn: Button
    @JvmField val centerRow: LinearLayout? = null
    @JvmField val topActions: LinearLayout? = null
    @JvmField val tvTopRightHud: LinearLayout
    @JvmField val startSpecBanner: StartSpecBanner
    @JvmField val slimProgressBar: SlimProgressBar
    @JvmField val episodeHoldOverlay: EpisodeHoldSwitchOverlay
    @JvmField val firstPlayGestureHintSlot: FrameLayout
    @JvmField val loadingIndicatorSlot: FrameLayout
    @JvmField val brandLoader: BrandLogoLoaderView
    @JvmField val sleepHudPill: TextView
    @JvmField val hudProgressView: TextView
    @JvmField var lastSleepHudText: String = ""
    @JvmField val hudDivider: View
    @JvmField val backBtn: Button? = null
    @JvmField val lockBtn: FrameLayout? = null
    @JvmField val unlockPill: LinearLayout? = null
    @JvmField val rewindBtn: TextView? = null
    @JvmField val forwardBtn: TextView? = null
    @JvmField val loadingText: TextView
    @JvmField val loadingSubText: TextView
    @JvmField val loadingSpeedText: TextView
    @JvmField val episodeLabel: TextView
    @JvmField val titleView: TextView
    @JvmField val seekHint: TextView
    @JvmField val wallClock: TextView
    @JvmField val persistentClock: TextView
    @JvmField val cardTitleView: TextView?
    @JvmField val modernEpisodeLabel: TextView?
    @JvmField val style1ResolutionSubline: TextView?
    @JvmField val persistentTitleLogo: TvArtisticTitleView?
    @JvmField val artworkSiteKey: String? = siteKey
    @JvmField var persistentLogoEnabled: Boolean = false
    @JvmField val automaticEpisode: Boolean = automaticEpisode
    @JvmField var quietStartup: Boolean = automaticEpisode
    @JvmField val fsBtn: Button? = null
    @JvmField val state: KinoStateGlyph
    @JvmField val tvMinimalPauseBadge: View
    @JvmField val resolution: TextView
    @JvmField val chromeVideo: Cms.Video? = video
    @JvmField val loadingSpeedMonitor: NetworkSpeedMonitor
    @JvmField var hudLogoSerial: Int = 0
    @JvmField var resolvedClearLogoUrl: String = ""
    private var chromeInitComplete: Boolean = false
    @JvmField internal val composeHudBridge: com.poixtig.kino.compose.KinoComposePlayerHudBridge =
        com.poixtig.kino.compose.KinoComposePlayerHudBridge(host)

    @JvmField val overlayState: OverlayState = OverlayState()
    @JvmField var loading: Boolean = true
    @JvmField var waitingForFirstFrame: Boolean = false
    @JvmField var buffering: Boolean = false
    @JvmField var bufferingPercent: Int = -1
    @JvmField var terminalError: Boolean = false
    @JvmField var progressOnlyMode: Boolean = false
    @JvmField var hdrSurfaceActive: Boolean = false
    @JvmField val windowInsets: Rect = Rect()
    @JvmField var layoutPending: Boolean = false
    @JvmField var lastBadgeSignature: String = ""
    @JvmField var lastWallClock: String = ""
    @JvmField var lastPersistentClockText: String = ""
    @JvmField var lastWallClockText: String = ""
    @JvmField var lastHudProgressKey: String = ""
    @JvmField var lastVideoWidth: Int = 0
    @JvmField var lastVideoHeight: Int = 0

    @JvmField var loadingPillCompactCornerMode: Boolean = false
    @JvmField var persistentLogoMode: Int = 0
    @JvmField var videoFillsScreen: Boolean = true
    @JvmField var lastVideoScreenW: Int = 0
    @JvmField var lastVideoScreenH: Int = 0
    @JvmField var lastVideoRenderedW: Int = 0
    @JvmField var lastVideoRenderedH: Int = 0
    @JvmField var cornerEligible: Boolean = false
    @JvmField var manualHudShown: Boolean = false
    @JvmField val fadeCorner: Runnable = Runnable { fadeCornerTitle() }

    private var tvTouchBack: Button? = null
    private var tvTouchActive: Boolean = false
    private var pendingLightSeekHide: Runnable? = null
    private var lightSeekCapsuleActive: Boolean = false
    private var pendingBufferingShow: Runnable? = null
    private var pendingBufferingPercent: Int = -1
    private val persistentClockTicker: Runnable
    private val relayoutSafeRect: Rect = Rect()
    private val relayoutVisibleRect: Rect = Rect()
    private val endsAtFormatter: java.text.SimpleDateFormat =
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
    private var cachedScrapeTitleKey: String = ""
    private var cachedDisplayTitle: String = ""
    private var cachedEpisodeTagKey: String = ""
    private var cachedEpisodeTag: String = ""
    private var cachedBadgesKey: String = ""
    private var cachedBadges: List<String> = emptyList()
    private var cachedToolbarItems: List<com.poixtig.kino.compose.KinoComposePlayerToolbarItem> = emptyList()
    private var cachedEndsAtMinute: Long = -1L
    private var cachedEndsAtStr: String = ""
    private var composeSyncBatchDepth: Int = 0
    private var composeSyncPendingInBatch: Boolean = false
    private var composeSyncPendingPosMs: Int = -1
    private var composeSyncPendingDurMs: Int = -1

    init {
        overlay = FrameLayout(a)
        overlay.tag = "player-chrome"
        overlay.isMotionEventSplittingEnabled = false
        overlay.clipChildren = true
        overlay.clipToPadding = true
        overlay.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) scheduleLayout()
        }

        topShade = View(a)
        topShade.background = GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xa6000000.toInt(), 0x52000000, 0x00000000)
        )
        val u = modernUnit(a)
        overlay.addView(topShade, FrameLayout.LayoutParams(-1, vp(a, 128f), Gravity.TOP))

        bottomShade = View(a)
        bottomShade.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xc4000000.toInt(), 0x86000000.toInt(), 0x36000000, 0x00000000)
        )
        overlay.addView(
            bottomShade,
            FrameLayout.LayoutParams(-1, vp(a, if (modernTv) 286f else 228f), Gravity.BOTTOM)
        )

        heading = a.vertical()
        heading.tag = "player-heading"
        heading.isMotionEventSplittingEnabled = false
        heading.clipChildren = false
        heading.clipToPadding = false

        val line = a.activeLine?.name ?: ""
        val siteName = activeSiteName()
        val initialHeaderTitle =
            if (a.isTvDevice() && !modernTv) {
                formatStyle1HeaderTitle(video?.title ?: "", episode?.name ?: "", siteName, line)
            } else {
                video?.title ?: ""
            }
        val titleRow = a.row()
        titleRow.gravity = Gravity.CENTER_VERTICAL
        titleView = a.text(
            decodeDisplayEntities(initialHeaderTitle),
            if (a.isPortrait()) 20f else 26f,
            MainActivity.WHITE
        )
        titleView.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * if (modernTv) 20.5f else 21.0f)
        titleView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        titleView.includeFontPadding = false
        applyPlayerShadow(titleView, u * 3.2f, 0f, u * 1.2f, 0xba000000.toInt())
        if (modernTv) {
            titleView.visibility = View.GONE
        }
        titleView.isSingleLine = true
        titleView.ellipsize = TextUtils.TruncateAt.END
        val titleLp =
            if (a.isTvDevice()) LinearLayout.LayoutParams(0, -2, 1f)
            else LinearLayout.LayoutParams(-2, -2)
        titleLp.rightMargin = vp(a, 16f)
        titleRow.addView(titleView, titleLp)

        resolution = a.text("分辨率读取中", 11f, 0xffeeeef2.toInt())
        resolution.tag = "player-resolution"
        resolution.isSingleLine = true
        resolution.ellipsize = TextUtils.TruncateAt.END
        resolution.setPadding(a.dp(9f), a.dp(3f), a.dp(9f), a.dp(3f))
        resolution.background = chromeSurface(TvDesignTokens.SURFACE_GLASS_MID, 10f, TvDesignTokens.STROKE_SPECULAR)
        resolution.visibility = View.GONE
        titleRow.addView(resolution, LinearLayout.LayoutParams(-2, -2))
        if (modernTv) {
            titleRow.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
        }

        lastWallClock = formatWallTime()
        wallClock = a.text("", 15f, 0xcaf0f4fb.toInt())
        wallClock.tag = "player-wall-clock"
        wallClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 15.0f)
        wallClock.typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
        wallClock.fontFeatureSettings = "tnum"
        wallClock.letterSpacing = 0.055f
        wallClock.includeFontPadding = false
        wallClock.isSingleLine = true
        applyPlayerShadow(wallClock, u * 2.2f, 0f, u * 0.8f, 0x88000000.toInt())
        wallClock.text = styledWallTime(lastWallClock)
        titleRow.addView(wallClock, LinearLayout.LayoutParams(-2, -2))

        heading.addView(titleRow, LinearLayout.LayoutParams(-1, -2))
        badgeRow = a.row()
        badgeRow.tag = "player-badges"
        badgeRow.gravity = Gravity.CENTER_VERTICAL

        if (!modernTv) {
            val resSub = a.text("", 11f, 0xa8e2e8f2.toInt())
            resSub.tag = "player-resolution-subline"
            resSub.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.2f)
            resSub.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            resSub.fontFeatureSettings = "tnum"
            resSub.includeFontPadding = false
            resSub.isSingleLine = true
            applyPlayerShadow(resSub, u * 2.0f, 0f, u * 0.9f, 0xaa000000.toInt())
            resSub.visibility = View.GONE
            val resSubLp = LinearLayout.LayoutParams(-2, -2)
            resSubLp.topMargin = vp(a, 5f)
            heading.addView(resSub, resSubLp)
            style1ResolutionSubline = resSub

            val headBadgeLp = LinearLayout.LayoutParams(-1, -2)
            headBadgeLp.topMargin = vp(a, 6f)
            heading.addView(badgeRow, headBadgeLp)
            renderBadgePills(buildHudBadgeLabels(null, 0, 0, line, episode?.name ?: "", live))
        } else {
            style1ResolutionSubline = null
        }

        episodeLabel = a.text(
            (episode?.name ?: "") + if (line.isEmpty()) "" else "  ·  $line",
            14f,
            0xffdddddf.toInt()
        )
        episodeLabel.tag = "player-episode"
        episodeLabel.isSingleLine = true
        episodeLabel.ellipsize = TextUtils.TruncateAt.END
        episodeLabel.setPadding(0, a.dp(6f), 0, 0)
        episodeLabel.visibility = View.GONE
        heading.addView(episodeLabel)

        a.playStatus = a.text("正在加载所选剧集…", 12f, MainActivity.MUTED)
        a.playStatus!!.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.5f)
        a.playStatus!!.setPadding(0, vp(a, 5f), 0, 0)
        applyPlayerShadow(a.playStatus, u * 2.4f, 0f, u * 1.0f, 0x99000000.toInt())
        heading.addView(a.playStatus)

        val top = FrameLayout.LayoutParams(-1, -2, Gravity.TOP)
        val width = a.windowWidth()
        val initialCardW = maxOf(vp(a, 280f), minOf(vp(a, 880f), Math.round(width * 0.88f)))
        val sideMargin =
            if (a.isPortrait()) a.dp(20f)
            else if (modernTv) maxOf(vp(a, 24f), (width - initialCardW) / 2)
            else a.dp(44f)
        top.setMargins(sideMargin, if (modernTv) vp(a, 22f) else a.dp(24f), sideMargin, 0)
        overlay.addView(heading, top)

        if (modernTv) {
            dock = a.vertical()
            dock.tag = "player-dock"
            dock.isMotionEventSplittingEnabled = false
            dock.setPadding(vp(a, 4f), vp(a, 6f), vp(a, 4f), vp(a, 4f))
            dock.clipChildren = false
            dock.clipToPadding = false
            dock.clipToOutline = false
            dock.background = null
            UiCompat.setElevation(dock, 0f)
            FocusMotion.applyZeroShadowOutline(dock)

            val mHeader = a.vertical()
            mHeader.clipChildren = false
            mHeader.clipToPadding = false
            modernHeaderRow = mHeader

            val modernTitleTopRow = a.row()
            modernTitleTopRow.gravity = Gravity.BOTTOM
            modernTitleTopRow.clipChildren = false
            modernTitleTopRow.clipToPadding = false

            val modernTitleSlot = a.row()
            modernTitleSlot.gravity = Gravity.START or Gravity.BOTTOM
            modernTitleSlot.clipChildren = false
            modernTitleSlot.clipToPadding = false

            val ctView = a.text(formatCardTitle(video, episode), 16.0f, 0xfff5f5f7.toInt())
            ctView.tag = "player-card-title"
            ctView.isSingleLine = true
            ctView.ellipsize = TextUtils.TruncateAt.END
            modernTitleSlot.addView(ctView, LinearLayout.LayoutParams(-2, -2))
            cardTitleView = ctView

            val ctLp = LinearLayout.LayoutParams(0, -2, 1f)
            ctLp.rightMargin = vp(a, 14f)
            modernTitleTopRow.addView(modernTitleSlot, ctLp)

            badgeRow.gravity = Gravity.CENTER_VERTICAL or Gravity.RIGHT
            val modernBadgeLp = LinearLayout.LayoutParams(-2, -2)
            modernBadgeLp.bottomMargin = vp(a, 4f)
            modernTitleTopRow.addView(badgeRow, modernBadgeLp)
            renderBadgePills(buildHudBadgeLabels(null, 0, 0, line, episode?.name ?: "", live))

            val titleTopLp = LinearLayout.LayoutParams(-1, -2)
            titleTopLp.bottomMargin = vp(a, 8f)
            mHeader.addView(modernTitleTopRow, titleTopLp)

            val mEp = a.text("", 12.5f, 0xe6e5e5ea.toInt())
            mEp.tag = "player-modern-episode"
            mEp.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.5f)
            mEp.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            mEp.includeFontPadding = false
            mEp.isSingleLine = false
            mEp.maxLines = 2
            mEp.setLineSpacing(u * 2.5f, 1f)
            mEp.ellipsize = TextUtils.TruncateAt.END
            applyPlayerShadow(mEp, u * 2.5f, 0f, u * 1.0f, 0xb8000000.toInt())
            val epTagLp = LinearLayout.LayoutParams(-1, -2)
            epTagLp.leftMargin = vp(a, 2f)
            epTagLp.bottomMargin = vp(a, 4f)
            mEp.visibility = View.GONE
            mHeader.addView(mEp, epTagLp)
            modernEpisodeLabel = mEp

            dock.addView(mHeader, LinearLayout.LayoutParams(-1, -2))

            val mProgRow = a.row()
            mProgRow.gravity = Gravity.CENTER_VERTICAL
            mProgRow.clipChildren = false
            mProgRow.clipToPadding = false
            modernProgressRow = mProgRow

            progress = a.vertical()
            progress.tag = "player-progress"
            progress.isMotionEventSplittingEnabled = false
            progress.clipChildren = false
            progress.clipToPadding = false
            progress.visibility = if (live) View.GONE else View.VISIBLE
            mProgRow.addView(progress, LinearLayout.LayoutParams(0, -2, 1f))
            if (live) {
                mProgRow.addView(View(a), LinearLayout.LayoutParams(0, 1, 1f))
            }

            seekHint = a.text("", 11f, 0xfff5f5f7.toInt())
            seekHint.tag = "player-seek-hint"
            seekHint.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.0f)
            seekHint.includeFontPadding = false
            seekHint.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            seekHint.setPadding(vp(a, 10f), 0, vp(a, 8f), 0)
            applyPlayerShadow(seekHint, u * 2.5f, 0f, u * 1f, 0xaa000000.toInt())
            seekHint.visibility = View.GONE
            mProgRow.addView(seekHint, LinearLayout.LayoutParams(-2, -2))

            a.playClock = a.text(if (live) "直播" else "--:-- / --:--", 11.5f, 0xffeaf0fa.toInt())
            a.playClock!!.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.5f)
            a.playClock!!.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            a.playClock!!.fontFeatureSettings = "tnum"
            a.playClock!!.includeFontPadding = false
            a.playClock!!.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            applyPlayerShadow(a.playClock, u * 2.5f, 0f, u * 1f, 0xaa000000.toInt())
            if (!live) {
                a.playClock!!.setPadding(vp(a, 10f), 0, 0, 0)
            }
            mProgRow.addView(a.playClock, LinearLayout.LayoutParams(-2, -2))
            val progRowLp = LinearLayout.LayoutParams(-1, -2)
            progRowLp.topMargin = vp(a, 10f)
            progRowLp.bottomMargin = vp(a, 4f)
            dock.addView(mProgRow, progRowLp)

            val actHost = a.row()
            actHost.tag = "player-action-host"
            actHost.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            actHost.clipChildren = false
            actHost.clipToPadding = false
            val actionHostLp = LinearLayout.LayoutParams(-1, -2)
            actionHostLp.topMargin = vp(a, 8f)
            dock.addView(actHost, actionHostLp)
            actionHost = actHost

            val dockLp = FrameLayout.LayoutParams(
                initialCardW, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            dockLp.bottomMargin = vp(a, 22f)
            overlay.addView(dock, dockLp)
        } else {
            modernHeaderRow = null
            modernProgressRow = null
            actionHost = null
            cardTitleView = null
            modernEpisodeLabel = null

            progress = a.vertical()
            progress.tag = "player-progress"
            progress.isMotionEventSplittingEnabled = false
            progress.clipChildren = false
            progress.clipToPadding = false
            val clockRow = a.row()
            a.playClock = a.text("--:-- / --:--", 12f, MainActivity.WHITE)
            if (a.isTvDevice()) {
                a.playClock!!.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12f)
                a.playClock!!.fontFeatureSettings = "tnum"
                a.playClock!!.includeFontPadding = false
                applyPlayerShadow(a.playClock, u * 2.4f, 0f, u * 1f, 0xaa000000.toInt())
            }
            a.playClock!!.gravity = Gravity.LEFT or Gravity.CENTER_VERTICAL
            a.playClock!!.setPadding(a.dp(6f), 0, a.dp(12f), vp(a, 5f))
            clockRow.addView(a.playClock, LinearLayout.LayoutParams(0, -2, 1f))
            seekHint = a.text("", 12f, 0xffe5e7eb.toInt())
            seekHint.tag = "player-seek-hint"
            if (a.isTvDevice()) {
                seekHint.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.5f)
                seekHint.includeFontPadding = false
                applyPlayerShadow(seekHint, u * 2.4f, 0f, u * 1f, 0xaa000000.toInt())
            }
            seekHint.gravity = Gravity.RIGHT or Gravity.CENTER_VERTICAL
            seekHint.setPadding(a.dp(8f), 0, a.dp(6f), vp(a, 5f))
            seekHint.visibility = View.GONE
            clockRow.addView(seekHint, LinearLayout.LayoutParams(-2, -2))
            progress.addView(clockRow, LinearLayout.LayoutParams(-1, -2))

            val track = FrameLayout.LayoutParams(
                minOf(vp(a, 880f), maxOf(vp(a, 280f), width - vp(a, 56f))),
                -2,
                Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            )
            track.bottomMargin = vp(a, 82f)
            progress.visibility = if (live) View.GONE else View.VISIBLE
            overlay.addView(progress, track)

            dock = a.vertical()
            dock.tag = "player-dock"
            dock.isMotionEventSplittingEnabled = false
            if (a.isTvDevice()) {
                dock.setPadding(vp(a, 4f), vp(a, 4f), vp(a, 4f), vp(a, 4f))
                dock.clipChildren = false
                dock.clipToPadding = false
                dock.clipToOutline = false
                dock.background = null
                UiCompat.setElevation(dock, 0f)
                FocusMotion.applyZeroShadowOutline(dock)
            }
            val dockLp = FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
            dockLp.bottomMargin = vp(a, 18f)
            overlay.addView(dock, dockLp)
        }

        state = KinoStateGlyph(a)
        state.tag = "player-state"
        state.isFocusable = false
        state.visibility = View.GONE
        state.setOnClickListener {
            a.togglePlayback()
            a.showControls(true)
        }
        overlay.addView(state, FrameLayout.LayoutParams(a.dp(72f), a.dp(72f), Gravity.CENTER))

        if (!live) {
            val logo = TvArtisticTitleView(a)
            logo.tag = "player-persistent-title-logo"
            logo.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            logo.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            logo.setAnimateLogoArrival(false)
            logo.visibility = View.GONE
            logo.setStyleVariant(TvArtisticTitleView.STYLE_GILDED)
            a.playbackLayer!!.addView(logo)
            persistentTitleLogo = logo
            applyPersistentLogoSettings()
        } else {
            persistentTitleLogo = null
        }
        bindPlaybackArtisticTitle(video, episode)
        a.playbackLayer!!.addView(overlay, FrameLayout.LayoutParams(-1, -1))

        loadingPill = LinearLayout(a)
        loadingPill.visibility = View.GONE
        loadingPill.orientation = LinearLayout.VERTICAL
        loadingPill.tag = "player-loading"
        loadingPill.contentDescription = "正在加载播放"
        loadingPill.gravity = Gravity.CENTER_HORIZONTAL
        loadingPill.setPadding(a.dp(24f), a.dp(18f), a.dp(24f), a.dp(18f))
        loadingPill.minimumWidth = a.dp(if (a.isTvDevice()) 288f else 228f)
        loadingPill.background = chromeSurface(TvDesignTokens.SURFACE_GLASS_HIGH, 18f, TvDesignTokens.STROKE_SPECULAR)
        UiCompat.setElevation(loadingPill, 0f)

        val initialTitle = PlayerChromeHudAndLogoSupport.formatBoundLoadingTitle(a, artworkSiteKey, video, episode).trim()
        loadingTitleText = a.text(initialTitle, if (a.isTvDevice()) 15f else 13.5f, 0xfff5f5f7.toInt())
        loadingTitleText.tag = "player-loading-title"
        loadingTitleText.typeface = Typeface.DEFAULT_BOLD
        loadingTitleText.includeFontPadding = false
        loadingTitleText.isSingleLine = true
        loadingTitleText.ellipsize = TextUtils.TruncateAt.END
        loadingTitleText.maxWidth = a.dp(if (a.isTvDevice()) 300f else 220f)
        loadingTitleText.gravity = Gravity.CENTER
        loadingTitleText.visibility = if (initialTitle.isEmpty()) View.GONE else View.VISIBLE
        loadingPill.addView(loadingTitleText, LinearLayout.LayoutParams(-2, -2))

        val loaderW = a.dp(if (a.isTvDevice()) 240f else 184f)
        val loaderH = a.dp(if (a.isTvDevice()) 10f else 8f)
        loadingIndicatorSlot = FrameLayout(a)
        loadingIndicatorSlot.tag = "player-loading-indicator-slot"
        brandLoader = BrandLogoLoaderView(a)
        brandLoader.tag = "player-loading-logo"
        brandLoader.setStyle(BrandLogoLoaderView.Style.WIDESCREEN_FILAMENTS)
        brandLoader.setReducedMotion(a.reduced)
        brandLoader.setActive(true)
        loadingIndicatorSlot.addView(
            brandLoader, FrameLayout.LayoutParams(loaderW, loaderH, Gravity.CENTER)
        )
        val loaderLp = LinearLayout.LayoutParams(loaderW, loaderH)
        loaderLp.topMargin = if (initialTitle.isEmpty()) 0 else a.dp(14f)
        loadingPill.addView(loadingIndicatorSlot, loaderLp)

        loadingText = a.text(resolveInitialLoadingHeadline(episode), 14.5f, MainActivity.WHITE)
        loadingSubText = a.text(
            initialTitle,
            12f,
            0xffaeaeb2.toInt()
        )

        loadingSpeedText = a.text(
            NetworkSpeedMonitor.formatSpeedLabel(0L),
            if (a.isTvDevice()) 14f else 12f,
            0xffe5e5ea.toInt()
        )
        loadingSpeedText.tag = "player-loading-speed"
        loadingSpeedText.fontFeatureSettings = "tnum"
        loadingSpeedText.includeFontPadding = false
        loadingSpeedText.isSingleLine = true
        loadingSpeedText.ellipsize = TextUtils.TruncateAt.END
        applyPlayerShadow(
            loadingSpeedText, a.dp(4f).toFloat(), 0f, a.dp(1.5f).toFloat(), 0xcc000000.toInt()
        )
        loadingSpeedText.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        loadingSpeedText.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_NONE
        val spdLp = LinearLayout.LayoutParams(-2, -2)
        spdLp.topMargin = a.dp(10f)
        loadingPill.addView(loadingSpeedText, spdLp)

        loadingSpeedMonitor = NetworkSpeedMonitor(
            {
                if (a.activeEpisode != null && NetworkSpeedMonitor.isLocalMediaUrl(a.activeEpisode!!.url)) {
                    0L
                } else {
                    a.player?.networkSpeedBytesPerSec() ?: -1L
                }
            },
            { _, formatted ->
                val stage = KinoPlaybackStageTracker.currentBannerText()
                val speedStr = formatted?.trim() ?: ""
                if (a.prepared) {
                    KinoPlaybackStageTracker.clearStage()
                }
                if (a.prepared && overlayState.buffering) {
                    var bufPrefix =
                        if (overlayState.bufferingPercent in 0 until 100) {
                            "正在缓冲 ${overlayState.bufferingPercent}%"
                        } else {
                            "正在缓冲"
                        }
                    if (KinoPlaybackStageTracker.isRateLimited()) {
                        bufPrefix = "疑似限速 · $bufPrefix"
                    }
                    loadingSpeedText.text =
                        if (speedStr.isEmpty()) bufPrefix else "$bufPrefix · $speedStr"
                } else if (!a.prepared && stage.isNotEmpty()) {
                    loadingSpeedText.text =
                        if (speedStr.isEmpty()) stage else "$stage · $speedStr"
                } else {
                    loadingSpeedText.text = speedStr
                }
                syncComposeChromeState()
            }
        )
        loadingPill.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    if (a.playerChrome === this@PlayerChrome) {
                        update()
                    }
                }

                override fun onViewDetachedFromWindow(v: View) {
                    loadingSpeedMonitor.stop()
                    brandLoader.setActive(false)
                    cancelLightSeekCapsuleHide()
                }
            }
        )

        applyLoadingCardBounds(a.windowWidth())
        a.playbackLayer!!.addView(loadingPill, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        errorCard = a.vertical()
        errorCard.tag = "player-error-panel"
        errorCard.gravity = Gravity.CENTER_HORIZONTAL
        errorCard.clipChildren = false
        errorCard.clipToPadding = false
        errorCard.setPadding(a.dp(22f), a.dp(18f), a.dp(22f), a.dp(16f))
        errorCard.background =
            if (a.isTvDevice()) {
                TvGlassTier.createLiquidPanel(a, a.dp(22f).toFloat(), TvGlassTier.currentTier(a))
            } else {
                chromeSurface(TvDesignTokens.GLASS_PANEL_CINEMA_TOP, TvDesignTokens.RADIUS_MODAL_DP.toFloat(), TvDesignTokens.STROKE_SPECULAR)
            }
        UiCompat.setElevation(errorCard, 0f)

        errorTitleView = a.text("播放失败", if (a.isTvDevice()) 16.5f else 15.5f, MainActivity.WHITE)
        errorTitleView.tag = "player-error-title"
        errorTitleView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        errorTitleView.gravity = Gravity.CENTER
        errorCard.addView(errorTitleView, LinearLayout.LayoutParams(-2, -2))

        errorDetailView = a.text("", if (a.isTvDevice()) 13f else 12.5f, 0xffd4d4dc.toInt())
        errorDetailView.tag = "player-error-detail"
        errorDetailView.gravity = Gravity.CENTER
        errorDetailView.maxLines = 3
        errorDetailView.ellipsize = TextUtils.TruncateAt.END
        errorDetailView.maxWidth = a.dp(if (a.isTvDevice()) 420f else 300f)
        val errDetailLp = LinearLayout.LayoutParams(-2, -2)
        errDetailLp.topMargin = a.dp(6f)
        errDetailLp.bottomMargin = a.dp(14f)
        errorCard.addView(errorDetailView, errDetailLp)

        val errorBtnRow = a.row()
        errorBtnRow.gravity = Gravity.CENTER
        errorBtnRow.clipChildren = false
        errorBtnRow.clipToPadding = false

        errorRetryBtn = buildErrorPanelButton("重试", "error-retry") {
            a.playbackControls?.reload(false)
        }
        errorSwitchLineBtn =
            buildErrorPanelButton("换线", "error-switch-line") { onErrorSwitchLineClick() }
        errorDecoderBtn =
            buildErrorPanelButton("切换解码", "error-decoder") { onErrorDecoderClick() }
        errorLogBtn = buildErrorPanelButton("扫码导日志", "error-log-qr") { onErrorLogQrClick() }
        errorBtnRow.addView(errorRetryBtn, LinearLayout.LayoutParams(-2, a.dp(40f)))
        for (btn in arrayOf(errorSwitchLineBtn, errorDecoderBtn, errorLogBtn)) {
            val lp = LinearLayout.LayoutParams(-2, a.dp(40f))
            lp.leftMargin = a.dp(10f)
            errorBtnRow.addView(btn, lp)
        }
        errorCard.addView(errorBtnRow, LinearLayout.LayoutParams(-2, -2))

        errorHintView = a.text(
            if (a.isTvDevice()) "方向键选择操作 · 按返回键退出播放" else "点击下方操作重试或切换",
            14f,
            0xb8d0d7e6.toInt()
        )
        errorHintView.gravity = Gravity.CENTER
        val errHintLp = LinearLayout.LayoutParams(-2, -2)
        errHintLp.topMargin = a.dp(10f)
        errorCard.addView(errorHintView, errHintLp)
        errorCard.visibility = View.GONE
        overlay.addView(errorCard, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))

        tvMinimalPauseBadge = KinoMinimalPauseBadge(a)
        tvMinimalPauseBadge.tag = "player-minimal-pause"
        tvMinimalPauseBadge.isFocusable = false
        tvMinimalPauseBadge.isClickable = false
        tvMinimalPauseBadge.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tvMinimalPauseBadge.visibility = View.GONE
        val badgeSize = vp(a, 54f)
        a.playbackLayer!!.addView(
            tvMinimalPauseBadge, FrameLayout.LayoutParams(badgeSize, badgeSize, Gravity.CENTER)
        )

        val initialPersistentTime = formatWallTime()
        tvTopRightHud = a.row()
        tvTopRightHud.tag = "player-tv-top-right-hud"
        tvTopRightHud.gravity = Gravity.CENTER_VERTICAL
        tvTopRightHud.isFocusable = false
        tvTopRightHud.isClickable = false
        tvTopRightHud.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tvTopRightHud.background = null
        tvTopRightHud.setPadding(0, 0, 0, 0)

        sleepHudPill = a.text("", HUD_PROGRESS_SIZE_U, 0xfffbbf24.toInt())
        sleepHudPill.tag = "player-sleep-countdown"
        sleepHudPill.isFocusable = false
        sleepHudPill.isClickable = false
        sleepHudPill.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_PROGRESS_SIZE_U)
        sleepHudPill.typeface = Typeface.create(HUD_PROGRESS_FONT_FAMILY, Typeface.BOLD)
        sleepHudPill.fontFeatureSettings = "tnum"
        sleepHudPill.letterSpacing = 0.025f
        sleepHudPill.includeFontPadding = false
        sleepHudPill.isSingleLine = true
        applyPlayerShadow(sleepHudPill, u * 3.2f, 0f, u * 1.0f, 0xc0000000.toInt())
        sleepHudPill.visibility = View.GONE
        val sleepHudLp = LinearLayout.LayoutParams(-2, -2)
        sleepHudLp.rightMargin = vp(a, 10f)
        tvTopRightHud.addView(sleepHudPill, sleepHudLp)

        hudProgressView = a.text("", HUD_PROGRESS_SIZE_U, 0xd6dce6f4.toInt())
        hudProgressView.tag = "player-hud-progress"
        hudProgressView.isFocusable = false
        hudProgressView.isClickable = false
        hudProgressView.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_PROGRESS_SIZE_U)
        hudProgressView.typeface = Typeface.create(HUD_PROGRESS_FONT_FAMILY, Typeface.NORMAL)
        hudProgressView.fontFeatureSettings = "tnum"
        hudProgressView.letterSpacing = 0.025f
        hudProgressView.includeFontPadding = false
        hudProgressView.isSingleLine = true
        applyPlayerShadow(hudProgressView, u * 3.2f, 0f, u * 1.0f, 0xc0000000.toInt())
        val initElapsed =
            if (live) "LIVE"
            else PlaybackController.formatTime(a.playingBookmark?.position ?: 0)
        val initTotal =
            if (live) ""
            else if (a.playingBookmark != null && a.playingBookmark!!.duration > 0) {
                PlaybackController.formatTime(a.playingBookmark!!.duration)
            } else {
                "--:--"
            }
        lastHudProgressKey = "$initElapsed/$initTotal"
        hudProgressView.text = formatTvHudProgress(initElapsed, initTotal)
        if (live) {
            hudProgressView.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            hudProgressView.setTextColor(0xffffffff.toInt())
            hudProgressView.setPadding(vp(a, 9f), vp(a, 2f), vp(a, 9f), vp(a, 2f))
            hudProgressView.background = chromeSurface(0xe6ac2437.toInt(), 7f, 0x60ffffff)
        }
        tvTopRightHud.addView(hudProgressView, LinearLayout.LayoutParams(-2, -2))

        hudDivider = View(a)
        val divBg = GradientDrawable()
        divBg.setColor(0x52ffffff)
        divBg.cornerRadius = u * 1f
        hudDivider.background = divBg
        val divLp = LinearLayout.LayoutParams(maxOf(1, Math.round(u * 1f)), vp(a, 12.5f))
        divLp.leftMargin = vp(a, 10f)
        divLp.rightMargin = vp(a, 10f)
        tvTopRightHud.addView(hudDivider, divLp)

        persistentClock = a.text("", HUD_CLOCK_SIZE_U, 0xfaffffff.toInt())
        persistentClock.tag = "player-persistent-clock"
        persistentClock.isFocusable = false
        persistentClock.isClickable = false
        persistentClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_CLOCK_SIZE_U)
        persistentClock.typeface = Typeface.create(HUD_CLOCK_FONT_FAMILY, Typeface.BOLD)
        persistentClock.fontFeatureSettings = "tnum"
        persistentClock.letterSpacing = 0.04f
        persistentClock.includeFontPadding = false
        persistentClock.isSingleLine = true
        applyPlayerShadow(persistentClock, u * 3.8f, 0f, u * 1.2f, 0xd4000000.toInt())
        persistentClock.text = styledWallTime(initialPersistentTime)
        tvTopRightHud.addView(persistentClock, LinearLayout.LayoutParams(-2, -2))

        tvTopRightHud.visibility = View.GONE
        val hudLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.RIGHT)
        hudLp.topMargin = vp(a, 20f)
        hudLp.rightMargin = vp(a, 28f)
        a.playbackLayer!!.addView(tvTopRightHud, hudLp)
        composeHudBridge.setChromeCallbacks(
            com.poixtig.kino.compose.KinoComposePlayerChromeCallbacks(
                onTogglePlayPause = {
                    if (!a.prepared && terminalError) {
                        a.playbackControls?.reload(false)
                    } else {
                        val wasVisible = a.controlsVisible
                        a.togglePlayback()
                        if (PlaybackController.shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                            a.showControls(true)
                        } else if (wasVisible && !a.playing) {
                            a.showControls(false)
                        } else {
                            update()
                        }
                    }
                },
                onSeekStep = { dir ->
                    val player = a.player
                    if (!isLiveStream && player != null && a.prepared) {
                        val dur = player.getDuration()
                        if (dur > 0) {
                            val cur = player.getCurrentPosition()
                            val target = maxOf(0, minOf(dur, cur + dir * 15000))
                            player.seekTo(target)
                            updatePlaybackHud(target, dur, false)
                            syncComposeChromeState()
                        }
                    }
                },
                onToolbarAction = { key ->
                    val controls = a.playbackControls
                    if (controls != null) {
                        val btn = controls.buttons[key]
                        if (btn != null && btn.callOnClick()) {
                            // Handled directly via registered toolbar action listener
                        } else {
                            when (key) {
                                TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> {
                                    val wasVisible = a.controlsVisible
                                    a.togglePlayback()
                                    if (PlaybackController.shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                                        a.showControls(true)
                                    } else if (wasVisible && !a.playing) {
                                        a.showControls(false)
                                    } else {
                                        update()
                                    }
                                }
                                TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> {
                                    if (isLiveStream) a.liveStep(1) else controls.step(1)
                                }
                                TvPlayerToolbarOrder.KEY_EPISODES -> {
                                    if (isLiveStream) {
                                        if (a.controlsVisible) a.showControls(false)
                                        a.chooseLiveChannel()
                                    } else {
                                        controls.chooseEpisodes()
                                    }
                                }
                                TvPlayerToolbarOrder.KEY_LINES -> {
                                    if (isLiveStream) a.chooseLiveStream() else controls.chooseLine()
                                }
                                TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> controls.tracks(1)
                                TvPlayerToolbarOrder.KEY_SUBTITLES -> controls.subtitleQuickMenu()
                                TvPlayerToolbarOrder.KEY_SPEED -> controls.speed()
                                TvPlayerToolbarOrder.KEY_DANMAKU -> controls.danmaku()
                                TvPlayerToolbarOrder.KEY_ASPECT -> controls.aspect()
                                TvPlayerToolbarOrder.KEY_EPG -> LiveController.showEpgAndCatchupDialog(a)
                                TvPlayerToolbarOrder.KEY_DECODER -> controls.decoderMenu()
                                TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> controls.sleepTimerMenu()
                                TvPlayerToolbarOrder.KEY_SKIP_INTRO, TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> controls.openMergedSkipPanel()
                                TvPlayerToolbarOrder.KEY_MORE -> controls.more()
                            }
                        }
                    }
                    syncComposeChromeState()
                },
                onErrorRetry = { errorRetryBtn.performClick() },
                onErrorSwitchLine = { errorSwitchLineBtn.performClick() },
                onErrorDecoder = { errorDecoderBtn.performClick() },
                onErrorLogQr = { errorLogBtn.performClick() },
                onUserInteraction = {
                    if (a.controlsVisible) {
                        PlaybackController.scheduleHide(a)
                    }
                },
            )
        )
        composeHudBridge.mount(a.playbackLayer!!)
        chromeInitComplete = true
        syncComposeChromeState()

        persistentClockTicker = object : Runnable {
            override fun run() {
                if (!persistentClock.isAttachedToWindow || a.playerChrome !== this@PlayerChrome) {
                    return
                }
                syncClockViews()
                persistentClock.postDelayed(this, 15000L)
            }
        }
        persistentClock.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeCallbacks(persistentClockTicker)
                    v.postDelayed(persistentClockTicker, 15000L)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    v.removeCallbacks(persistentClockTicker)
                }
            }
        )

        a.playerOverlay = overlay
        a.controlsVisible = !automaticEpisode
        if (automaticEpisode) overlay.visibility = View.GONE

        val reducedTransparency = a.prefs?.getBoolean(Prefs.REDUCED_TRANSPARENCY, false) ?: false
        startSpecBanner = StartSpecBanner(a, a.isTvDevice())
        startSpecBanner.setAccessibilityFlags(a.reduced, reducedTransparency)
        val specLp = FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.LEFT)
        specLp.leftMargin = a.dp(16f)
        specLp.topMargin = a.dp(16f)
        a.playbackLayer!!.addView(startSpecBanner, specLp)

        slimProgressBar = SlimProgressBar(a, a.isTvDevice())
        slimProgressBar.setReducedMotion(a.reduced)
        a.playbackLayer!!.addView(
            slimProgressBar,
            FrameLayout.LayoutParams(
                -1, SlimProgressBar.preferredHeightPx(a, a.isTvDevice()), Gravity.BOTTOM
            )
        )



        episodeHoldOverlay = EpisodeHoldSwitchOverlay(a) { direction ->
            if (a.isFinishing || a.playerChrome !== this || a.playbackControls == null) return@EpisodeHoldSwitchOverlay
            if (a.playbackControls!!.step(direction)) {
                a.toast(if (direction < 0) "正在切换上一集" else "正在切换下一集")
            } else {
                a.toast(if (direction < 0) "已经是第一集" else "已经是最后一集")
            }
        }
        episodeHoldOverlay.setReducedMotion(a.reduced)
        a.playbackLayer!!.addView(
            episodeHoldOverlay,
            FrameLayout.LayoutParams(
                EpisodeHoldSwitchOverlay.preferredWidthPx(a),
                EpisodeHoldSwitchOverlay.preferredHeightPx(a),
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            ).apply {
                topMargin = a.dp(22)
            }
        )

        firstPlayGestureHintSlot = FrameLayout(a)
        firstPlayGestureHintSlot.tag = "player-first-play-gesture-hint-slot"
        firstPlayGestureHintSlot.isFocusable = false
        firstPlayGestureHintSlot.isClickable = false
        firstPlayGestureHintSlot.visibility = View.GONE
        a.playbackLayer!!.addView(firstPlayGestureHintSlot, FrameLayout.LayoutParams(-1, -1))

        heading.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (l != ol || t != ot || r != or || b != ob) {
                syncStartSpecBannerSafeLayout(null)
            }
        }
        dock.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (b - t != ob - ot) scheduleLayout()
        }
        progress.addOnLayoutChangeListener { _, _, t, _, b, _, ot, _, ob ->
            if (b - t != ob - ot) scheduleLayout()
        }
        scheduleLayout()
    }

    fun chromeSurface(color: Int, radiusDp: Float, strokeColor: Int): GradientDrawable {
        val d = a.bg(color, radiusDp)
        if (strokeColor != 0) {
            d.setStroke(maxOf(1, a.dp(1f)), strokeColor)
        }
        return d
    }

    fun formatWallTime(): String =
        DateFormat.format("HH:mm", System.currentTimeMillis()).toString()

    fun styledWallTime(raw: String?): CharSequence {
        if (raw == null) return ""
        val colon = raw.indexOf(':')
        if (colon < 0) return raw
        val sp = SpannableString(raw)
        sp.setSpan(WALL_TIME_COLON_SPAN, colon, colon + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sp
    }

    private fun activeSiteName(): String =
        if (a.playbackControls?.site?.name != null) {
            SourceDisplayName.format(a, a.playbackControls!!.site.name)
        } else {
            ""
        }

    private fun formatCardTitle(video: Cms.Video?, episode: Cms.Episode?): String =
        PlayerChromeHudAndLogoSupport.formatCardTitle(this, video, episode)

    private fun bindPlaybackArtisticTitle(video: Cms.Video?, episode: Cms.Episode?) {
        PlayerChromeHudAndLogoSupport.bindPlaybackArtisticTitle(this, video, episode)
    }

    private fun renderBadgePills(badges: List<String>) {
        PlayerChromeHudAndLogoSupport.renderBadgePills(this, badges)
    }

    private fun syncStartSpecBannerSafeLayout(safeRect: Rect?) {
        val safeLeft = safeRect?.left ?: overlay.paddingLeft
        val safeTop = safeRect?.top ?: overlay.paddingTop
        val headingVisible = heading.visibility != View.GONE
        val laidOutBottom = heading.bottom
        var topMargin = 0
        val hLp = heading.layoutParams
        if (hLp is FrameLayout.LayoutParams) {
            topMargin = hLp.topMargin
        }
        if (headingVisible && laidOutBottom <= 0 && heading.measuredHeight <= 0) {
            val availW = overlay.width - overlay.paddingLeft - overlay.paddingRight
            if (availW > 0) {
                val hSide = if (hLp is FrameLayout.LayoutParams) hLp.leftMargin + hLp.rightMargin else 0
                val maxW = maxOf(1, availW - hSide)
                heading.measure(
                    View.MeasureSpec.makeMeasureSpec(maxW, View.MeasureSpec.AT_MOST),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
            }
        }
        val measuredHeight = heading.measuredHeight
        val headingBottomPx =
            resolveHeadingBottomPx(laidOutBottom, safeTop, topMargin, measuredHeight, headingVisible)
        startSpecBanner.updateSafeLayout(safeLeft, safeTop, headingBottomPx)
    }

    private fun onErrorSwitchLineClick() {
        a.playbackControls?.openLinePickerFromError(errorSwitchLineBtn)
    }

    private fun onErrorLogQrClick() {
        CrashReportDialog.showRuntimeLogQrDialog(a)
    }

    private fun onErrorDecoderClick() {
        val pc = a.playbackControls ?: return
        pc.menuAnchor = errorDecoderBtn
        pc.decoderMenu()
    }

    fun enableTvTouch(playbackLayer: FrameLayout) {
        val back = DetailScreen.glassNavButton(a, "‹ 返回", "tv-touch-player-back", false) {
            if (a.playerLocked || a.playbackLoading != null) {
                a.onBackPressed()
            } else if (a.isLive() || a.isCast() || terminalError) {
                a.leavePlayback()
            } else {
                a.minimizePlayback()
            }
        }
        back.isFocusable = false
        back.visibility = View.GONE
        val position = FrameLayout.LayoutParams(-2, a.dp(44f), Gravity.TOP or Gravity.LEFT)
        position.setMargins(a.dp(26f), a.dp(24f), 0, 0)
        overlay.addView(back, position)
        tvTouchBack = back

        val touchTarget = View(a)
        touchTarget.tag = "tv-player-touch-target"
        touchTarget.isFocusable = false
        touchTarget.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        playbackLayer.addView(
            touchTarget,
            playbackLayer.indexOfChild(overlay),
            FrameLayout.LayoutParams(-1, -1)
        )
        touchTarget.setOnClickListener {
            if (a.miniMode) {
                a.expandPlayback()
            } else {
                val show = !tvTouchActive || !a.controlsVisible || progressOnlyMode
                if (a.playerLocked) {
                    PlaybackController.toggleUnlockButton(a)
                    return@setOnClickListener
                }
                tvTouchActive = true
                a.showControls(show)
                updateTvTouchBack()
            }
        }
    }

    private fun updateTvTouchBack() {
        tvTouchBack?.visibility =
            if (tvTouchActive && a.controlsVisible && !progressOnlyMode && !a.miniMode) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    private fun buildErrorPanelButton(label: String, tag: String, action: Runnable): Button {
        val btn = a.button(label, tag, action)
        btn.id = UiCompat.generateViewId()
        btn.isSingleLine = true
        btn.textSize = if (a.isTvDevice()) 13.5f else 13f
        btn.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        val minW = a.dp(if (a.isTvDevice()) 88f else 76f)
        btn.minWidth = minW
        btn.minimumWidth = minW
        btn.minHeight = a.dp(38f)
        btn.minimumHeight = a.dp(38f)
        btn.setPadding(a.dp(16f), 0, a.dp(16f), 0)
        btn.gravity = Gravity.CENTER
        UiCompat.setDefaultFocusHighlightEnabled(btn, false)
        btn.background = chromeSurface(TvDesignTokens.SURFACE_GLASS_LOW, 19f, TvDesignTokens.STROKE_HAIRLINE)
        btn.setTextColor(TvDesignTokens.TEXT_PRIMARY)
        btn.elevation = 0f
        btn.setOnFocusChangeListener { _, focused ->
            FocusMotion.style(
                a,
                btn,
                focused,
                TvDesignTokens.SURFACE_GLASS_LOW,
                TvDesignTokens.FOCUS_FILL_PEARL,
                19,
                TvDesignTokens.TEXT_PRIMARY,
                TvDesignTokens.TEXT_ON_FOCUS,
                false,
                1.04f
            )
            btn.background = chromeSurface(
                if (focused) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW,
                19f,
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE
            )
            if (focused) {
                (btn.background as? GradientDrawable)?.setStroke(maxOf(2, a.dp(2f)), TvDesignTokens.FOCUS_RIM_WHITE)
            }
            btn.elevation = 0f
            btn.setPadding(a.dp(16f), 0, a.dp(16f), 0)
        }
        return btn
    }

    fun syncErrorPanel() {
        KinoPlayerChromeErrorAndLoadingHelper.syncErrorPanel(this)
        // Pure Compose PlayerChrome renders the terminal error card; suppress legacy View card.
        errorCard.visibility = View.GONE
        syncComposeChromeState()
    }

    fun isErrorCardFocused(@Suppress("UNUSED_PARAMETER") v: View?): Boolean =
        terminalError && composeHudBridge.isErrorCardActive()

    fun focusPrimaryErrorAction() {
        syncErrorPanel()
        if (terminalError && !a.miniMode) {
            composeHudBridge.requestFocusTarget("error")
        }
    }

    private fun syncLoadingPillPlacement(compactCorner: Boolean) {
        KinoPlayerChromeErrorAndLoadingHelper.syncLoadingPillPlacement(this, compactCorner)
    }

    fun scheduleLayout() {
        if (layoutPending) return
        layoutPending = true
        overlay.post {
            layoutPending = false
            if (a.playerChrome === this) relayout()
        }
    }

    fun relayout() {
        val measuredWidth = overlay.width
        val measuredHeight = overlay.height
        if (measuredWidth <= 0 || measuredHeight <= 0) return
        val portrait = measuredWidth < measuredHeight
        val safe = relayoutSafeRect
        val visible = relayoutVisibleRect
        safe.set(0, 0, measuredWidth, measuredHeight)
        if (overlay.getLocalVisibleRect(visible)) safe.intersect(visible)
        safe.left = maxOf(0, minOf(measuredWidth, safe.left))
        safe.top = maxOf(0, minOf(measuredHeight, safe.top))
        safe.right = maxOf(safe.left, minOf(measuredWidth, safe.right))
        safe.bottom = maxOf(safe.top, minOf(measuredHeight, safe.bottom))
        overlay.setPadding(
            safe.left, safe.top, measuredWidth - safe.right, measuredHeight - safe.bottom
        )

        val hudLp = tvTopRightHud.layoutParams
        if (hudLp is FrameLayout.LayoutParams) {
            val nextTop = maxOf(vp(a, 20f), safe.top + vp(a, 18f))
            val nextRight = maxOf(vp(a, 28f), (measuredWidth - safe.right) + vp(a, 26f))
            if (hudLp.gravity != (Gravity.TOP or Gravity.RIGHT) ||
                hudLp.topMargin != nextTop ||
                hudLp.rightMargin != nextRight
            ) {
                hudLp.gravity = Gravity.TOP or Gravity.RIGHT
                hudLp.topMargin = nextTop
                hudLp.rightMargin = nextRight
                tvTopRightHud.layoutParams = hudLp
            }
            val u = modernUnit(a)
            sleepHudPill.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_PROGRESS_SIZE_U)
            hudProgressView.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_PROGRESS_SIZE_U)
            persistentClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * HUD_CLOCK_SIZE_U)
        }
        a.playbackControls?.updateSafeTop(safe.top)

        val width = safe.width()
        val height = safe.height()
        titleView.setTextSize(
            TypedValue.COMPLEX_UNIT_PX,
            modernUnit(a) * if (modernTv) 20.5f else 21.0f
        )
        episodeLabel.textSize = 13.5f
        episodeLabel.visibility = View.GONE
        if (a.playStatus != null) {
            val showStatusOnCompact = !a.prepared && !loading
            a.playStatus!!.visibility =
                if (showStatusOnCompact) {
                    View.VISIBLE
                } else if (a.isTvDevice() && a.prepared && a.playing && !loading) {
                    View.GONE
                } else {
                    View.VISIBLE
                }
        }
        fsBtn?.text = if (portrait) "⛶ 全屏横屏" else "⛶ 退出全屏"

        val u = modernUnit(a)
        wallClock.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 15.0f)
        if (modernTv) {
            cardTitleView?.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 16.0f)
            modernEpisodeLabel?.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.5f)
            a.playClock?.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.5f)
            seekHint.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.0f)
            dock.setPadding(vp(a, 4f), vp(a, 6f), vp(a, 4f), vp(a, 4f))
            val cardWidth = maxOf(vp(a, 280f), minOf(vp(a, 880f), Math.round(width * 0.88f)))
            place(dock, cardWidth, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, vp(a, 22f))
            val side = maxOf(vp(a, 24f), (width - cardWidth) / 2)
            place(heading, -1, -2, Gravity.TOP, side, minOf(vp(a, 22f), height / 8), side, 0)
        } else {
            dock.setPadding(vp(a, 4f), vp(a, 4f), vp(a, 4f), vp(a, 4f))
            val dockBottom = vp(a, 18f)
            val maxDockW = maxOf(vp(a, 280f), width - vp(a, 48f))
            dock.measure(
                View.MeasureSpec.makeMeasureSpec(maxDockW, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val dockW = if (dock.measuredWidth > 0) minOf(maxDockW, dock.measuredWidth) else -2
            place(dock, dockW, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, 0, 0, 0, dockBottom)
            val trackWidth = maxOf(vp(a, 280f), minOf(vp(a, 880f), width - vp(a, 56f)))
            val left = maxOf(0, (width - trackWidth) / 2)
            val progressHeight = maxOf(progress.measuredHeight, vp(a, 44f))
            val dockH = maxOf(dock.measuredHeight, vp(a, 44f))
            var bottom = if (progressOnlyMode) vp(a, 24f) else dockBottom + dockH + vp(a, 16f)
            bottom = maxOf(0, minOf(bottom, height - progressHeight))
            place(progress, trackWidth, -2, Gravity.BOTTOM or Gravity.LEFT, left, 0, left, bottom)
            place(heading, -1, -2, Gravity.TOP, left, minOf(vp(a, 22f), height / 8), left, 0)
        }
        syncStartSpecBannerSafeLayout(safe)
        a.playbackControls?.relayout(false)
        applyLoadingCardBounds(width)
    }

    private fun applyLoadingCardBounds(containerWidth: Int) {
        KinoPlayerChromeErrorAndLoadingHelper.applyLoadingCardBounds(this, containerWidth)
    }

    fun setLoadingStatus(headline: String?, subtitle: String?) {
        KinoPlayerChromeErrorAndLoadingHelper.setLoadingStatus(this, headline, subtitle)
        syncComposeChromeState()
    }

    fun resetLoadingSpeedSession() {
        KinoPlayerChromeErrorAndLoadingHelper.resetLoadingSpeedSession(this)
    }

    fun cancelLightSeekCapsuleHide() {
        val pending = pendingLightSeekHide
        pendingLightSeekHide = null
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
        }
    }

    fun showLightSeekCapsule(direction: Int, targetMs: Int, seekSerial: Int, generation: Int) {
        if (a.generation != generation) return
        cancelLightSeekCapsuleHide()
        lightSeekCapsuleActive = false
        // Apple TV+ Time Needle (TvSeekTimeNeedle) owns the seek indicator & slim lightRail.
    }

    fun scheduleLightSeekCapsuleHide(seekSerial: Int, generation: Int, delayMs: Long) {
        if (a.ui == null) return
        cancelLightSeekCapsuleHide()
        val task = Runnable {
            pendingLightSeekHide = null
            if (a.generation != generation || a.seekGestureSerial != seekSerial || a.seekGesture.active) {
                return@Runnable
            }
            lightSeekCapsuleActive = false
            }
        pendingLightSeekHide = task
        a.ui.postDelayed(task, maxOf(200L, delayMs))
    }

    fun hideLightSeekCapsuleNow() {
        cancelLightSeekCapsuleHide()
        lightSeekCapsuleActive = false
    }

    private fun place(
        view: View,
        width: Int,
        height: Int,
        gravity: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int
    ) {
        val p = view.layoutParams as FrameLayout.LayoutParams
        if (p.width == width &&
            p.height == height &&
            p.gravity == gravity &&
            p.leftMargin == left &&
            p.topMargin == top &&
            p.rightMargin == right &&
            p.bottomMargin == bottom
        ) {
            return
        }
        p.width = width
        p.height = height
        p.gravity = gravity
        p.setMargins(left, top, right, bottom)
        view.layoutParams = p
    }

    fun syncTvScrubCapsule() {
        // Legacy side scrub capsule & frame preview removed;
        // TvSeekTimeNeedle owns the Apple TV+ hairline time needle above the timeline.
    }

    private fun renderMobileInlineSpecBadges(badges: List<StartSpecBanner.Badge>?) {
        PlayerChromeHudAndLogoSupport.renderMobileInlineSpecBadges(this, badges)
    }

    fun resolution(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            lastVideoWidth = width
            lastVideoHeight = height
            style1ResolutionSubline?.let { subline ->
                val sub = formatResolutionSubline(width, height)
                subline.text = sub
                subline.visibility = if (sub.isEmpty()) View.GONE else View.VISIBLE
            }
        }
        if (a.player != null && a.prepared) {
            resolution.text = a.player!!.videoResolution()
        } else {
            resolution.text = if (width > 0 && height > 0) "$width × $height" else "分辨率未知"
        }
        val trackBadges =
            if (a.player != null && a.prepared) a.player!!.mediaBadges()
            else Collections.emptyList()
        val lineName = a.activeLine?.name ?: ""
        val epName = a.activeEpisode?.name ?: ""
        renderBadgePills(
            buildHudBadgeLabels(
                trackBadges, lastVideoWidth, lastVideoHeight, lineName, epName, isLiveStream
            )
        )
        if (width > 0 && height > 0) {
            startSpecBanner.setMiniModeSuppressed(a.miniMode)
            val specEnabled = !a.isTvDevice() && !automaticEpisode && PlayerHudPrefs.isStartSpecHudEnabled(a)
            if (a.isTvDevice()) {
                startSpecBanner.cancel()
                startSpecBanner.visibility = View.GONE
            }
            startSpecBanner.scheduleIfReady(
                trackBadges,
                width,
                height,
                lineName,
                epName,
                specEnabled,
                isLiveStream,
                a.miniMode,
                a.controlsVisible
            )
            renderMobileInlineSpecBadges(startSpecBanner.latestBadges)
        }
    }

    private fun mirrorOverlayFields() {
        loading = overlayState.loading
        waitingForFirstFrame = overlayState.waitingForFirstFrame
        buffering = overlayState.buffering
        bufferingPercent = overlayState.bufferingPercent
        terminalError = overlayState.terminalError
    }

    fun setLoading(value: Boolean) {
        overlayState.setLoading(value)
        mirrorOverlayFields()
        update()
    }

    fun setTerminalError(message: String?) {
        overlayState.setTerminalError(message)
        mirrorOverlayFields()
        if (a.playStatus != null && overlayState.statusText.isNotEmpty()) {
            a.playStatus!!.text = overlayState.statusText
        }
        update()
        focusPrimaryErrorAction()
    }

    fun setWaitingForFirstFrame(waiting: Boolean) {
        if (waiting && overlayState.terminalError) return
        if (overlayState.waitingForFirstFrame == waiting && (!waiting || overlayState.loading)) return
        overlayState.setWaitingForFirstFrame(waiting, a.prepared)
        mirrorOverlayFields()
        if (waiting) {
            setLoadingStatus(overlayState.loadingHeadline, null)
        }
        update()
    }

    fun setBuffering(active: Boolean, percent: Int) {
        if (!active) {
            val pending = pendingBufferingShow
            pendingBufferingShow = null
            if (pending != null && a.ui != null) {
                a.ui.removeCallbacks(pending)
            }
            overlayState.setBuffering(false, percent, a.prepared)
            mirrorOverlayFields()
            update()
            return
        }
        if (a.prepared && !overlayState.buffering && !overlayState.terminalError && a.ui != null) {
            pendingBufferingPercent = percent
            if (pendingBufferingShow == null) {
                val task = Runnable {
                    pendingBufferingShow = null
                    if (a.isFinishing || a.playerChrome !== this@PlayerChrome || overlayState.terminalError) {
                        return@Runnable
                    }
                    overlayState.setBuffering(true, pendingBufferingPercent, a.prepared)
                    mirrorOverlayFields()
                    setLoadingStatus(overlayState.loadingHeadline, null)
                    update()
                }
                pendingBufferingShow = task
                a.ui.postDelayed(task, 350L)
            }
            return
        }
        overlayState.setBuffering(true, percent, a.prepared)
        mirrorOverlayFields()
        if (a.prepared && !overlayState.terminalError) {
            setLoadingStatus(overlayState.loadingHeadline, null)
        }
        update()
    }

    fun applyOutputOverlayMode(
        mode: PlaybackOutputState.UiOverlayMode?,
        stalledMessage: String?
    ) {
        val wasWaiting = overlayState.waitingForFirstFrame
        overlayState.applyOutputOverlayMode(mode, stalledMessage, a.prepared)
        mirrorOverlayFields()
        if (mode == PlaybackOutputState.UiOverlayMode.WAITING_FIRST_FRAME &&
            (!wasWaiting || loadingText.text.isEmpty())
        ) {
            setLoadingStatus(overlayState.loadingHeadline, null)
        } else if (mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR &&
            a.playStatus != null &&
            overlayState.statusText.isNotEmpty() &&
            !overlayState.statusText.contentEquals(a.playStatus!!.text)
        ) {
            a.playStatus!!.text = overlayState.statusText
        }
        update()
        if (mode == PlaybackOutputState.UiOverlayMode.RECOVERY_STALLED_ERROR) {
            focusPrimaryErrorAction()
        }
    }

    fun setHdrSurfaceActive(active: Boolean) {
        if (hdrSurfaceActive == active) return
        hdrSurfaceActive = active
        update()
    }

    fun cancelEpisodeHoldSwitch() {
        episodeHoldOverlay.cancel()
    }

    fun switchEpisode(episode: Cms.Episode?, line: Cms.Line?) {
        cancelEpisodeHoldSwitch()
        a.seekGestureSerial++
        hideLightSeekCapsuleNow()
        resetLoadingSpeedSession()
        hdrSurfaceActive = false
        PlaybackControls.markSleepTimerInPlaceSwitch()
        startSpecBanner.resetEpisode()
        mobileSpecBadgeRow?.let {
            it.removeAllViews()
            it.visibility = View.GONE
        }
        a.playbackControls?.resetEpisodeTransientState()
        val lineName = line?.name ?: ""
        val epName = episode?.name ?: ""
        val siteName = activeSiteName()
        lastVideoWidth = 0
        lastVideoHeight = 0
        lastBadgeSignature = ""
        style1ResolutionSubline?.let {
            it.text = ""
            it.visibility = View.GONE
        }
        episodeLabel.text = epName + if (lineName.isEmpty()) "" else "  ·  $lineName"
        if (!modernTv) {
            titleView.text = formatStyle1HeaderTitle(chromeVideo?.title ?: "", epName, siteName, lineName)
        }
        cardTitleView?.text = formatCardTitle(chromeVideo, episode)
        bindPlaybackArtisticTitle(chromeVideo, episode)
        renderBadgePills(buildHudBadgeLabels(null, 0, 0, lineName, epName, isLiveStream))
        resolution.text = "分辨率读取中"
        val loadingSub = PlayerChromeHudAndLogoSupport.formatBoundLoadingTitle(a, artworkSiteKey, chromeVideo, episode)
        if (a.playStatus != null) a.playStatus!!.text = "正在加载播放…"
        setLoadingStatus("正在切换剧集…", loadingSub)
        overlayState.resetForEpisodeSwitch()
        mirrorOverlayFields()
        update()
    }

    fun setProgressOnlyMode(progressOnly: Boolean) {
        val resolved = resolveProgressOnlyMode(progressOnly, PlayerHudPrefs.isSlimProgressEnabled(a))
        if (progressOnlyMode == resolved) return
        progressOnlyMode = resolved
        val otherVis = if (resolved) View.INVISIBLE else View.VISIBLE
        topShade.visibility = otherVis
        heading.visibility = otherVis
        if (modernTv) {
            dock.visibility = View.VISIBLE
            modernHeaderRow?.visibility = if (resolved) View.GONE else View.VISIBLE
            modernProgressRow?.visibility = View.VISIBLE
            actionHost?.visibility = if (resolved) View.GONE else View.VISIBLE
            actionHost?.alpha = if (resolved) 0.28f else 1f
        } else {
            dock.visibility = otherVis
            lockBtn?.visibility = otherVis
        }
        seekHint.visibility = if (resolved && !modernTv) View.VISIBLE else View.GONE
        if (!modernTv) {
            scheduleLayout()
        }
        update()
        a.playbackControls?.visible(a.controlsVisible)
    }

    @JvmOverloads
    fun updatePlaybackHud(
        displayPosMs: Int,
        durationMs: Int,
        live: Boolean,
        syncCompose: Boolean = true,
    ) {
        val suppressLiveHud =
            shouldSuppressLiveHudRedraws(a.isTvDevice(), hdrSurfaceActive, a.controlsVisible)
        if (suppressLiveHud) {
            slimProgressBar.setActiveVisible(false)
        } else {
            slimProgressBar.setProgress(displayPosMs, durationMs)
            syncSlimProgressVisibility(durationMs, live)
        }
        if (syncCompose) {
            syncComposeProgressFast(displayPosMs = displayPosMs, durationMs = durationMs)
        }
        val hudEnabled = a.prefs.getBoolean(
            if (isLiveStream) Prefs.TV_LIVE_TOP_RIGHT_CLOCK else Prefs.TV_PLAYER_TOP_RIGHT_HUD,
            true
        )
        if (!shouldShowTvTopRightHud(true, hudEnabled, a.miniMode, a.controlsVisible)) return
        val elapsed: String
        val total: String
        if (isLiveStream) {
            elapsed = "LIVE"
            total = ""
        } else {
            elapsed = PlaybackController.formatTime(maxOf(0, displayPosMs))
            total = if (durationMs > 0) PlaybackController.formatTime(durationMs) else "--:--"
        }
        val key = "$elapsed/$total"
        if (shouldRefreshHudText(lastHudProgressKey, key, hudProgressView.length() > 0)) {
            lastHudProgressKey = key
            hudProgressView.text = formatTvHudProgress(elapsed, total)
        }
    }

    private fun syncSlimProgressVisibility(durationMs: Int, live: Boolean) {
        slimProgressBar.setReducedMotion(a.reduced)
        val suppressLiveHud =
            shouldSuppressLiveHudRedraws(a.isTvDevice(), hdrSurfaceActive, a.controlsVisible)
        val showSlim =
            !suppressLiveHud &&
                !(a.seekGesture.active && a.seekLightCapsuleMode) &&
                shouldShowSlimProgressBar(
                    a.controlsVisible,
                    a.miniMode,
                    live,
                    a.prepared,
                    durationMs,
                    PlayerHudPrefs.isSlimProgressEnabled(a)
                )
        // Pure Compose renders the slim bottom progress bar.
        slimProgressBar.setActiveVisible(false)
    }

    private fun isEffectivePersistentLogo(): Boolean =
        PlayerChromeHudAndLogoSupport.isEffectivePersistentLogo(this)

    fun updateVideoScreenCoverage(fillsScreen: Boolean) {
        if (videoFillsScreen == fillsScreen) return
        videoFillsScreen = fillsScreen
        persistentLogoEnabled = isEffectivePersistentLogo()
        cornerEligible = false
        syncPersistentLogoVisibility()
    }

    fun updateVideoLayoutMetrics(screenW: Int, screenH: Int, renderedW: Int, renderedH: Int) {
        if (screenW == lastVideoScreenW &&
            screenH == lastVideoScreenH &&
            renderedW == lastVideoRenderedW &&
            renderedH == lastVideoRenderedH
        ) {
            return
        }
        lastVideoScreenW = screenW
        lastVideoScreenH = screenH
        lastVideoRenderedW = renderedW
        lastVideoRenderedH = renderedH
        applyPersistentLogoSettings()
    }

    fun applyPersistentLogoSettings() {
        PlayerChromeHudAndLogoSupport.applyPersistentLogoSettings(this)
    }

    fun close() {
        val pending = pendingBufferingShow
        pendingBufferingShow = null
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
        }
        persistentClock.removeCallbacks(persistentClockTicker)
        cancelEpisodeHoldSwitch()
        hideLightSeekCapsuleNow()
        loadingSpeedMonitor.stop()
        startSpecBanner.cancel()
        persistentTitleLogo?.let {
            it.removeCallbacks(fadeCorner)
            it.animate().cancel()
        }
    }

    private fun fadeCornerTitle() {
        PlayerChromeHudAndLogoSupport.fadeCornerTitle(this)
    }

    private fun syncPersistentLogoVisibility() {
        PlayerChromeHudAndLogoSupport.syncPersistentLogoVisibility(this)
    }

    fun syncClockViews(syncCompose: Boolean = true) {
        PlayerChromeHudAndLogoSupport.syncClockViews(this)
        tvTopRightHud.visibility = View.GONE
        if (syncCompose) {
            syncComposeChromeState()
        }
    }

    fun syncSleepHudPill(elapsedMs: Long) {
        PlayerChromeHudAndLogoSupport.syncSleepHudPill(this, elapsedMs)
        syncComposeChromeState()
    }

    fun update() {
        updateTvTouchBack()
        if (a.prepared && !overlayState.waitingForFirstFrame) {
            overlayState.loading = false
        }
        mirrorOverlayFields()
        syncClockViews(syncCompose = false)
        a.playbackControls?.let {
            it.syncSkipCountdownLifecycle()
            it.syncDanmuPlaybackState()
        }
        startSpecBanner.setMiniModeSuppressed(a.miniMode)
        if (!a.miniMode) {
            startSpecBanner.onControlsVisibilityChanged(a.controlsVisible)
        }
        val dur = if (a.player != null && a.prepared) a.player!!.getDuration() else 0
        syncSlimProgressVisibility(dur, isLiveStream)
        syncTvScrubCapsule()
        val showSpinner =
            !quietStartup &&
                overlayState.shouldShowSpinner(a.prepared, a.playbackLoading != null, a.miniMode)
        syncLoadingPillPlacement(a.prepared && overlayState.buffering)
        // Pure Compose PlayerChrome renders loading/buffering and pause indicators.
        loadingPill.visibility = View.GONE
        if (showSpinner) loadingSpeedMonitor.start() else loadingSpeedMonitor.stop()
        brandLoader.setReducedMotion(a.reduced)
        brandLoader.setActive(false)
        tvMinimalPauseBadge.visibility = View.GONE
        overlay.visibility = View.GONE

        if (!a.controlsVisible && !loading && !buffering && !terminalError && a.prepared) {
            syncComposeChromeState()
            return
        }
        if (a.player != null && a.prepared) {
            val res = a.player!!.videoResolution()
            if (!res.contentEquals(resolution.text)) {
                resolution.text = res
            }
            if (overlay.visibility == View.VISIBLE) {
                val lineName = a.activeLine?.name ?: ""
                val epName = a.activeEpisode?.name ?: ""
                renderBadgePills(
                    buildHudBadgeLabels(
                        a.player!!.mediaBadges(),
                        lastVideoWidth,
                        lastVideoHeight,
                        lineName,
                        epName,
                        isLiveStream
                    )
                )
            }
        }
        if (!modernTv && a.activeEpisode != null) {
            val lineName = a.activeLine?.name ?: ""
            val siteName = activeSiteName()
            val expectedStyle1 = formatStyle1HeaderTitle(
                chromeVideo?.title ?: "", a.activeEpisode!!.name, siteName, lineName
            )
            val decodedStyle1 = decodeDisplayEntities(expectedStyle1)
            if (!decodedStyle1.contentEquals(titleView.text)) {
                titleView.text = decodedStyle1
            }
        }
        if (a.playStatus != null) {
            a.playStatus!!.visibility =
                if (overlayState.shouldShowTvStatus(a.prepared, a.playing)) View.VISIBLE else View.GONE
        }
        a.playbackControls?.refreshPlayPauseGlyph()
        syncErrorPanel()
        val stateVis =
            if (showSpinner || terminalError) {
                View.GONE
            } else if (progressOnlyMode) {
                View.INVISIBLE
            } else if (a.isTvDevice() && a.prepared && a.playing) {
                View.GONE
            } else {
                View.VISIBLE
            }
        if (overlay.visibility == View.VISIBLE) {
            state.visibility = stateVis
            centerRow?.visibility = stateVis
            state.contentDescription =
                if (!a.prepared) "正在准备" else if (a.playing) "正在播放，确认暂停" else "已暂停，确认继续"
            state.invalidate()
        }
        syncComposeChromeState()
    }

    fun runBatchedComposeSync(block: () -> Unit) {
        composeSyncBatchDepth++
        try {
            block()
        } finally {
            composeSyncBatchDepth--
            if (composeSyncBatchDepth == 0 && composeSyncPendingInBatch) {
                val p = composeSyncPendingPosMs
                val d = composeSyncPendingDurMs
                composeSyncPendingInBatch = false
                composeSyncPendingPosMs = -1
                composeSyncPendingDurMs = -1
                syncComposeChromeState(displayPosMs = p, durationMs = d)
            }
        }
    }

    private fun formatRemainingFast(remMs: Int): String {
        val sec = remMs / 1000
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) {
            String.format(java.util.Locale.US, "-%d:%02d:%02d", h, m, s)
        } else {
            String.format(java.util.Locale.US, "-%02d:%02d", m, s)
        }
    }

    private fun formatEndsAtCached(remMs: Int): String {
        val endMillis = System.currentTimeMillis() + remMs.toLong()
        val minuteBucket = endMillis / 60_000L
        if (minuteBucket == cachedEndsAtMinute && cachedEndsAtStr.isNotEmpty()) {
            return cachedEndsAtStr
        }
        val formatted = runCatching {
            "预计 ${endsAtFormatter.format(java.util.Date(endMillis))} 结束"
        }.getOrDefault("")
        cachedEndsAtMinute = minuteBucket
        cachedEndsAtStr = formatted
        return formatted
    }

    /**
     * Zero-I/O, zero-toolbar-allocation progress tick fast path called every 500ms-1000ms during
     * playback and every 100ms during D-Pad fast-forward/rewind scrubbing.
     */
    fun syncComposeProgressFast(displayPosMs: Int, durationMs: Int) {
        if (!chromeInitComplete) return
        if (composeSyncBatchDepth > 0) {
            composeSyncPendingInBatch = true
            if (displayPosMs >= 0) composeSyncPendingPosMs = displayPosMs
            if (durationMs >= 0) composeSyncPendingDurMs = durationMs
            return
        }
        val pos = maxOf(0, displayPosMs)
        var dur = durationMs
        if (dur <= 0) {
            val bmDur = a.playingBookmark?.duration ?: 0
            if (bmDur > 0) dur = bmDur
        }
        val controls = a.playbackControls
        val buffered = if (controls != null && dur > 0 && controls.timeline.max > 0) {
            ((controls.timeline.secondaryProgress.toLong() * dur.toLong()) / controls.timeline.max.toLong()).toInt()
                .coerceIn(0, dur)
        } else {
            pos
        }
        val elapsedStr = if (isLiveStream) "LIVE" else PlaybackController.formatTime(pos)
        val totalStr = if (isLiveStream) "" else if (dur > 0) PlaybackController.formatTime(dur) else "--:--"
        val topRightProg = if (isLiveStream) "LIVE" else "$elapsedStr / $totalStr"
        val remMs = if (!isLiveStream && dur > 0) (dur - pos).coerceAtLeast(0) else 0
        val remainingStr = if (a.controlsVisible && !isLiveStream && dur > 0) formatRemainingFast(remMs) else ""
        val endsAtStr = if (a.controlsVisible && !isLiveStream && dur > 0) formatEndsAtCached(remMs) else ""
        composeHudBridge.updateProgressOnly(
            com.poixtig.kino.compose.KinoComposePlayerProgressState(
                positionMs = pos,
                durationMs = dur,
                bufferedMs = buffered,
                elapsedText = elapsedStr,
                totalText = totalStr,
                remainingText = remainingStr,
                endsAtText = endsAtStr,
                topRightProgressText = topRightProg,
            )
        )
    }

    fun syncComposeChromeState(displayPosMs: Int = -1, durationMs: Int = -1) {
        if (!chromeInitComplete) return
        if (composeSyncBatchDepth > 0) {
            composeSyncPendingInBatch = true
            if (displayPosMs >= 0) composeSyncPendingPosMs = displayPosMs
            if (durationMs >= 0) composeSyncPendingDurMs = durationMs
            return
        }
        val player = a.player
        val controls = a.playbackControls
        val pos = if (displayPosMs >= 0) {
            displayPosMs
        } else if (player != null && a.prepared) {
            try {
                controls?.displayPosition(player.getCurrentPosition()) ?: player.getCurrentPosition()
            } catch (_: Throwable) {
                0
            }
        } else {
            0
        }
        var dur = if (durationMs >= 0) {
            durationMs
        } else if (player != null && a.prepared) {
            try {
                player.getDuration()
            } catch (_: Throwable) {
                0
            }
        } else {
            0
        }
        if (dur <= 0) {
            val bmDur = a.playingBookmark?.duration ?: 0
            if (bmDur > 0) dur = bmDur
        }
        val buffered = if (controls != null && dur > 0 && controls.timeline.max > 0) {
            ((controls.timeline.secondaryProgress.toLong() * dur.toLong()) / controls.timeline.max.toLong()).toInt()
                .coerceIn(0, dur)
        } else {
            pos
        }
        val elapsedStr = if (isLiveStream) "LIVE" else PlaybackController.formatTime(maxOf(0, pos))
        val totalStr = if (isLiveStream) "" else if (dur > 0) PlaybackController.formatTime(dur) else "--:--"

        val hudEnabled = a.prefs?.getBoolean(
            if (isLiveStream) Prefs.TV_LIVE_TOP_RIGHT_CLOCK else Prefs.TV_PLAYER_TOP_RIGHT_HUD,
            true
        ) ?: true
        val suppressLiveHud = shouldSuppressLiveHudRedraws(a.isTvDevice(), hdrSurfaceActive, a.controlsVisible)
        val showTopRightHud = shouldShowTvTopRightHud(true, hudEnabled, a.miniMode, a.controlsVisible)
        val showSlim =
            !suppressLiveHud &&
                !(a.seekGesture.active && a.seekLightCapsuleMode) &&
                shouldShowSlimProgressBar(
                    a.controlsVisible,
                    a.miniMode,
                    isLiveStream,
                    a.prepared,
                    dur,
                    PlayerHudPrefs.isSlimProgressEnabled(a)
                )
        val showSpinner =
            !quietStartup &&
                overlayState.shouldShowSpinner(a.prepared, a.playbackLoading != null, a.miniMode)
        val showMinimalPause =
            a.prepared &&
                !a.playing &&
                !a.controlsVisible &&
                !showSpinner &&
                !terminalError &&
                !a.miniMode &&
                a.playbackLoading == null
        val showError = terminalError && !a.miniMode

        val rawTitle = chromeVideo?.title?.trim().orEmpty()
        val epName = a.activeEpisode?.name?.trim().orEmpty()
        val scrapeKey = "${if (isLiveStream) 1 else 0}|$artworkSiteKey|${chromeVideo?.id.orEmpty()}|$rawTitle|${chromeVideo?.year.orEmpty()}|$epName"
        val displayTitle = if (scrapeKey == cachedScrapeTitleKey && cachedDisplayTitle.isNotEmpty()) {
            cachedDisplayTitle
        } else {
            val boundScrape =
                if (!isLiveStream) SeriesScrapeStore.load(a, artworkSiteKey, chromeVideo?.id, rawTitle, chromeVideo?.year)
                else null
            val boundMatchedTitle = boundScrape?.matchedTitle?.trim().orEmpty()
            val resolved = decodeDisplayEntities(
                boundMatchedTitle.ifEmpty { rawTitle }.ifEmpty { epName }
            )
            cachedScrapeTitleKey = scrapeKey
            cachedDisplayTitle = resolved
            resolved
        }
        val epTagKey = "${chromeVideo?.id.orEmpty()}|$epName|${a.activeEpisode?.url.orEmpty()}"
        val epTag = if (epTagKey == cachedEpisodeTagKey) {
            cachedEpisodeTag
        } else {
            val resolved = PlayerChromeHudAndLogoSupport.formatEpisodeTagOnly(this, chromeVideo, a.activeEpisode)
            cachedEpisodeTagKey = epTagKey
            cachedEpisodeTag = resolved
            resolved
        }
        val lineName = a.activeLine?.name?.trim().orEmpty()
        val siteLineCaption = ""
        val badges = if (a.controlsVisible || cachedBadges.isEmpty()) {
            val mediaBadges = if (player != null && a.prepared) {
                runCatching { player.mediaBadges() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
            val bKey = "${if (isLiveStream) 1 else 0}|$lastVideoWidth|$lastVideoHeight|$lineName|$epName|${mediaBadges.joinToString(",")}"
            if (bKey == cachedBadgesKey) {
                cachedBadges
            } else {
                val rawBadges = if (player != null && a.prepared) {
                    runCatching {
                        buildHudBadgeLabels(
                            mediaBadges,
                            lastVideoWidth,
                            lastVideoHeight,
                            lineName,
                            epName,
                            isLiveStream
                        )
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }
                val computed = LinkedHashSet<String>(8).apply {
                    for (raw in rawBadges) {
                        if (raw.isBlank()) continue
                        val expanded = KinoObsidianBadges.expandBadgeTokens(raw)
                        if (expanded.isNotEmpty()) {
                            for (tok in expanded) {
                                if (tok.isNotBlank() && size < 7) add(tok)
                            }
                        } else if (size < 7) {
                            add(raw.trim())
                        }
                    }
                }.toList()
                cachedBadgesKey = bKey
                cachedBadges = computed
                computed
            }
        } else {
            cachedBadges
        }
        val errTitle = runCatching { errorTitleView.text?.toString() }.getOrNull().orEmpty()
        val hasAltLines = controls?.hasAlternativeLines() == true
        val recError = KinoPlayerChromeErrorAndLoadingHelper.resolveRecommendedErrorActionKey(errTitle, hasAltLines)

        val toolbarItems = if (a.controlsVisible || cachedToolbarItems.isEmpty()) {
            buildComposeToolbarItems(controls).also { cachedToolbarItems = it }
        } else {
            cachedToolbarItems
        }
        val topRightProg = if (isLiveStream) "LIVE" else "$elapsedStr / $totalStr"

        val remMs = if (!isLiveStream && dur > 0) (dur - pos).coerceAtLeast(0) else 0
        val remainingStr = if (a.controlsVisible && !isLiveStream && dur > 0) formatRemainingFast(remMs) else ""
        val endsAtStr = if (a.controlsVisible && !isLiveStream && dur > 0) formatEndsAtCached(remMs) else "" 
        composeHudBridge.updateChromeState { prev ->
            prev.copy(
                controlsVisible = a.controlsVisible,
                progressOnlyMode = progressOnlyMode,
                dialogOpen = controls?.dialogOpen == true,
                miniMode = a.miniMode,
                isPlaying = a.playing,
                isPrepared = a.prepared,
                isLive = isLiveStream,
                title = displayTitle,
                clearLogoUrl = resolvedClearLogoUrl,
                episodeTag = epTag,
                siteLineCaption = siteLineCaption,
                resolutionLabel = runCatching { resolution.text?.toString() }.getOrNull().orEmpty(),
                badges = badges,
                wallClock = lastWallClock.ifBlank { formatWallTime() },
                showTopRightHud = showTopRightHud,
                topRightProgressText = topRightProg,
                sleepHudLabel = lastSleepHudText,
                positionMs = pos,
                durationMs = dur,
                bufferedMs = buffered,
                elapsedText = elapsedStr,
                totalText = totalStr,
                remainingText = remainingStr,
                endsAtText = endsAtStr,
                showSlimProgress = showSlim,
                showMinimalPause = showMinimalPause,
                showSpinner = showSpinner,
                spinnerCompactCorner = loadingPillCompactCornerMode,
                loadingHeadline = runCatching { loadingTitleText.text?.toString() }.getOrNull().orEmpty(),
                loadingSubtitle = runCatching { loadingSubText.text?.toString() }.getOrNull().orEmpty(),
                loadingSpeedText = runCatching { loadingSpeedText.text?.toString() }.getOrNull().orEmpty(),
                showError = showError,
                errorTitle = errTitle,
                errorDetail = runCatching { errorDetailView.text?.toString() }.getOrNull().orEmpty(),
                hasAltLines = controls?.hasAlternativeLines() == true,
                showLogQr = true,
                recommendedErrorAction = recError,
                toolbarItems = toolbarItems,
            )
        }
    }

    private fun buildComposeToolbarItems(
        controls: PlaybackControls?,
    ): List<com.poixtig.kino.compose.KinoComposePlayerToolbarItem> {
        if (controls == null) return emptyList()
        val savedOrder = a.prefs?.let { TvPlayerToolbarOrder.saved(it, isLiveStream) }
        val baseKeys = TvPlayerToolbarOrder.resolveOrder(savedOrder, true, isLiveStream)
        val keys = if (lastSleepHudText.isNotBlank() && !baseKeys.contains(TvPlayerToolbarOrder.KEY_SLEEP_TIMER)) {
            val m = baseKeys.toMutableList()
            val moreIdx = m.indexOf(TvPlayerToolbarOrder.KEY_MORE)
            if (moreIdx >= 0) m.add(moreIdx, TvPlayerToolbarOrder.KEY_SLEEP_TIMER) else m.add(TvPlayerToolbarOrder.KEY_SLEEP_TIMER)
            m
        } else {
            baseKeys
        }
        val out = ArrayList<com.poixtig.kino.compose.KinoComposePlayerToolbarItem>(keys.size)
        for (key in keys) {
            val btn = controls.buttons[key] ?: continue
            if (btn.visibility != View.VISIBLE) continue
            val label = when (key) {
                TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> if (a.playing) "暂停" else "播放"
                TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> if (isLiveStream) "下台" else "下一集"
                TvPlayerToolbarOrder.KEY_EPISODES -> if (isLiveStream) "频道" else "选集"
                TvPlayerToolbarOrder.KEY_LINES -> "线路"
                TvPlayerToolbarOrder.KEY_DANMAKU -> "弹幕"
                TvPlayerToolbarOrder.KEY_SPEED -> {
                    val spd = com.poixtig.kino.core.KinoSettingsRepository.current(a).playSpeed
                    if (kotlin.math.abs(spd - 1f) > 0.01f) "${String.format("%.2g", spd)}×" else "倍速"
                }
                TvPlayerToolbarOrder.KEY_ASPECT -> "画面比例"
                TvPlayerToolbarOrder.KEY_EPG -> "节目单"
                TvPlayerToolbarOrder.KEY_SUBTITLES -> "字幕"
                TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> "音轨"
                TvPlayerToolbarOrder.KEY_DECODER -> "解码"
                TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> if (lastSleepHudText.isNotBlank()) lastSleepHudText else "定时关闭"
                TvPlayerToolbarOrder.KEY_SKIP_INTRO, TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> "跳过片头"
                TvPlayerToolbarOrder.KEY_MORE -> "更多"
                else -> btn.contentDescription?.toString()?.takeIf { it.isNotBlank() } ?: key
            }
            val active = when (key) {
                TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> !a.playing
                TvPlayerToolbarOrder.KEY_SPEED ->
                    kotlin.math.abs(com.poixtig.kino.core.KinoSettingsRepository.current(a).playSpeed - 1f) > 0.01f
                TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> lastSleepHudText.isNotBlank()
                else -> false
            }
            out.add(com.poixtig.kino.compose.KinoComposePlayerToolbarItem(key = key, label = label, active = active))
        }
        return out
    }

    companion object {
        const val TV_TOP_RIGHT_HUD_FRAMELESS: Boolean = true
        const val HUD_PROGRESS_FONT_FAMILY: String = "sans-serif-light"
        const val HUD_CLOCK_FONT_FAMILY: String = "sans-serif-condensed"
        const val HUD_PROGRESS_SIZE_U: Float = 12.2f
        const val HUD_CLOCK_SIZE_U: Float = 16.5f

        @JvmField val LOGO_MODES: Array<String> = arrayOf("关闭", "自适应（非铺满常显）", "始终常显")
        @JvmField val LOGO_MODE_SHORT: Array<String> = arrayOf("关闭", "自适应", "常显")
        @JvmField val LOGO_POSITIONS: Array<String> = arrayOf("左上角", "左下角", "右下角")
        @JvmField val LOGO_SIZES: Array<String> = arrayOf("小", "中", "大")

        private val WALL_TIME_COLON_SPAN: ReplacementSpan = object : ReplacementSpan() {
            override fun getSize(
                paint: Paint,
                text: CharSequence?,
                start: Int,
                end: Int,
                fm: Paint.FontMetricsInt?
            ): Int = Math.round(paint.measureText(":") * 1.15f)

            override fun draw(
                canvas: Canvas,
                text: CharSequence?,
                start: Int,
                end: Int,
                x: Float,
                top: Int,
                y: Int,
                bottom: Int,
                paint: Paint
            ) {
                val w = Math.round(paint.measureText(":") * 1.15f).toFloat()
                val cx = x + w * 0.5f
                val capH = -paint.ascent() * 0.74f
                val cy = y - capH * 0.5f
                val gap = capH * 0.24f
                val r = maxOf(1.2f, paint.textSize * 0.058f)
                val prevStyle = paint.style
                paint.style = Paint.Style.FILL
                canvas.drawCircle(cx, cy - gap, r, paint)
                canvas.drawCircle(cx, cy + gap, r, paint)
                paint.style = prevStyle
            }
        }

        @JvmStatic
        fun resolvePersistentLogoMode(prefs: SharedPreferences?): Int {
            if (prefs == null) return 2
            if (prefs.contains(Prefs.TV_PLAYBACK_TITLE_LOGO_MODE)) {
                val m = prefs.getInt(Prefs.TV_PLAYBACK_TITLE_LOGO_MODE, 2)
                return if (m in 0..2) m else 2
            }
            return if (prefs.getBoolean(Prefs.TV_PLAYBACK_TITLE_LOGO_ENABLED, true)) 2 else 0
        }

        @JvmStatic
        fun modernUnit(a: MainActivity): Float {
            val w = maxOf(1, a.windowWidth())
            val h = maxOf(1, a.windowHeight())
            return minOf(maxOf(w, h) / 960f, minOf(w, h) / 540f)
        }

        @JvmStatic
        fun vp(a: MainActivity, v: Float): Int = maxOf(1, Math.round(v * modernUnit(a)))

        @JvmStatic
        fun formatTvHudProgress(elapsed: String?, total: String?): CharSequence =
            KinoPlayerChromeHudFormatters.formatTvHudProgress(elapsed, total)

        @JvmStatic
        fun formatStyle1HeaderTitle(
            videoTitle: String?,
            episodeName: String?,
            siteName: String?,
            lineName: String?
        ): String = KinoPlayerChromeSupport.formatStyle1HeaderTitle(
            videoTitle, episodeName, siteName, lineName
        )

        @JvmStatic
        fun resolveHeadingBottomPx(
            laidOutBottom: Int,
            safeTop: Int,
            topMargin: Int,
            measuredHeight: Int,
            headingVisible: Boolean
        ): Int = KinoPlayerChromeHudFormatters.resolveHeadingBottomPx(
            laidOutBottom, safeTop, topMargin, measuredHeight, headingVisible
        )

        @JvmStatic
        fun buildHudBadgeLabels(
            trackBadges: List<String>?,
            videoW: Int,
            videoH: Int,
            lineName: String?,
            epName: String?,
            live: Boolean
        ): List<String> = KinoPlayerChromeHudFormatters.buildHudBadgeLabels(
            trackBadges, videoW, videoH, lineName, epName, live
        )

        @JvmStatic
        fun formatResolutionSubline(width: Int, height: Int): String =
            KinoPlayerChromeSupport.formatResolutionSubline(width, height)

        @JvmStatic
        fun resolveLoadingCardMaxWidthPx(
            containerWidth: Int,
            sideMarginPx: Int,
            minWidthPx: Int,
            maxCapPx: Int
        ): Int = KinoPlayerChromeSupport.resolveLoadingCardMaxWidthPx(
            containerWidth, sideMarginPx, minWidthPx, maxCapPx
        )

        @JvmStatic
        fun decodeDisplayEntities(raw: String?): String =
            KinoPlayerChromeSupport.decodeDisplayEntities(raw)

        @JvmStatic
        fun formatLoadingSubtitle(videoTitle: String?, episodeName: String?): String =
            KinoPlayerChromeSupport.formatLoadingSubtitle(videoTitle, episodeName)

        private fun resolveInitialLoadingHeadline(episode: Cms.Episode?): String =
            KinoPlayerChromeErrorAndLoadingHelper.resolveInitialLoadingHeadline(episode)

        @JvmStatic
        fun shouldSuppressLiveHudRedraws(
            tvDevice: Boolean,
            hdrSurfaceActive: Boolean,
            controlsVisible: Boolean
        ): Boolean = KinoPlayerChromeSupport.shouldSuppressLiveHudRedraws(
            tvDevice, hdrSurfaceActive, controlsVisible
        )

        @JvmStatic
        fun shouldShowTvTopRightHud(
            tvDevice: Boolean,
            hudEnabled: Boolean,
            miniMode: Boolean,
            controlsVisible: Boolean
        ): Boolean = KinoPlayerChromeSupport.shouldShowTvTopRightHud(
            tvDevice, hudEnabled, miniMode, controlsVisible
        )

        @JvmStatic
        fun resolveProgressOnlyMode(
            requestedProgressOnly: Boolean,
            slimProgressEnabled: Boolean
        ): Boolean = KinoPlayerChromeSupport.resolveProgressOnlyMode(
            requestedProgressOnly, slimProgressEnabled
        )

        @JvmStatic
        fun shouldShowSlimProgressBar(
            controlsVisible: Boolean,
            miniMode: Boolean,
            live: Boolean,
            prepared: Boolean,
            durationMs: Int,
            slimProgressEnabled: Boolean
        ): Boolean = KinoPlayerChromeSupport.shouldShowSlimProgressBar(
            controlsVisible, miniMode, live, prepared, durationMs, slimProgressEnabled
        )

        @JvmStatic
        fun shouldBringTopRightHudToFront(
            showHud: Boolean,
            wasHudHidden: Boolean,
            suppressLiveHud: Boolean,
            isTopMost: Boolean
        ): Boolean = KinoPlayerChromeSupport.shouldBringTopRightHudToFront(
            showHud, wasHudHidden, suppressLiveHud, isTopMost
        )

        @JvmStatic
        fun shouldRefreshHudText(
            previous: String?,
            current: String?,
            hasDisplayedText: Boolean
        ): Boolean = KinoPlayerChromeSupport.shouldRefreshHudText(previous, current, hasDisplayedText)

        @JvmStatic
        fun logoOption(value: Int, fallback: Int): Int =
            KinoPlayerChromeSupport.logoOption(value, fallback)

        @JvmStatic
        fun logoGravity(position: Int): Int =
            KinoPlayerChromeSupport.logoGravity(position)
    }

    private fun applyPlayerShadow(
        view: TextView?,
        radius: Float,
        dx: Float,
        dy: Float,
        color: Int,
    ) {
        if (view != null && !TvGlassTier.isWeakTvGpu()) {
            UiCompat.setShadowLayer(view, radius, dx, dy, color)
        }
    }
}

