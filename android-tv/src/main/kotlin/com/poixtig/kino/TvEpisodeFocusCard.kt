// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.emby.EmbyLibrary
import com.poixtig.kino.core.KinoArtworkRuntime
import java.lang.ref.WeakReference
import java.util.LinkedHashSet
import java.util.WeakHashMap
import java.util.concurrent.Future
import java.util.concurrent.RejectedExecutionException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** One real episode per focusable tile, with still imagery independent of focus. */
internal class TvEpisodeFocusCard(
    private val host: MainActivity,
    private val site: Cms.Site?,
    private val video: Cms.Video?,
    private val line: Cms.Line?,
    private val compactGrid: Boolean = false,
) : LinearLayout(host) {

    private class Viewport(val root: View) :
        ViewTreeObserver.OnScrollChangedListener,
        ViewTreeObserver.OnGlobalLayoutListener,
        Runnable {
        val cards: LinkedHashSet<TvEpisodeFocusCard> = LinkedHashSet()
        var scheduled: Boolean = false
        var firstLayout: Boolean = true

        init {
            root.viewTreeObserver.addOnScrollChangedListener(this)
            root.viewTreeObserver.addOnGlobalLayoutListener(this)
        }

        fun schedule() {
            if (!scheduled) {
                scheduled = true
                if (firstLayout) root.postOnAnimation(this)
                else root.postDelayed(this, 110L)
            }
        }

        override fun onGlobalLayout() {
            schedule()
        }

        override fun onScrollChanged() {
            schedule()
        }

        override fun run() {
            scheduled = false
            firstLayout = false
            for (card in cards) card.updateVisibility()
        }

        fun remove(card: TvEpisodeFocusCard) {
            cards.remove(card)
            if (cards.isNotEmpty()) return
            root.removeCallbacks(this)
            val observer = root.viewTreeObserver
            if (observer.isAlive) {
                observer.removeOnScrollChangedListener(this)
                observer.removeOnGlobalLayoutListener(this)
            }
            VIEWPORTS.remove(root)
        }
    }

    private val clock = Handler(Looper.getMainLooper())
    private val media: FrameLayout
    private val art: ImageView
    private val placeholder: TextView
    private val sizeBadge: TextView
    private val durationBadge: TextView
    private val number: TextView
    private val status: TextView
    private val title: TextView
    private val summary: TextView
    private val panelDrawable = GradientDrawable()
    private val stillOwner = Any()
    private val failedImages: MutableSet<String> = LinkedHashSet()
    private val visibleBounds = Rect()
    private val screenPosition = IntArray(2)
    private var lookup: Future<*>? = null
    private var frameTask: Future<*>? = null
    private var frameJob: TvEpisodeStillFrame? = null
    private var lastStill: WeakReference<Bitmap>? = null
    private var imageTimeout: Runnable? = null
    private var viewport: Viewport? = null
    private var episode: Cms.Episode? = null
    private var scraped: TvSeriesScraper.ScrapedEpisode? = null
    private var label: String = ""
    private var statusLabel: String = ""
    private var requestedImage: String = ""
    private var lastImageUrl: String = ""
    private var info: TvEpisodeMetadata? = null
    private var epoch: Int = 0
    private var ticket: Int = 0
    private var still: Bitmap? = null
    private var loadingArtwork: Boolean = false
    private var warmFirstRow: Boolean = false
    private var lookedUp: Boolean = false
    private var frameUnavailable: Boolean = false
    private var retryFailuresAfter: Long = 0L
    private var retryMetadataAt: Long = 0L
    private var metadataAttempts: Int = 0
    private var retryMetadataPosted: Boolean = false
    private var frameReadFailed: Boolean = false
    private var sourceFrameAfter: Long = 0L
    private val retryMetadata = Runnable {
        retryMetadataPosted = false
        if (current(epoch)) {
            lookedUp = false
            startLookup()
        }
    }
    private var waitingForLookupSlot: Boolean = false
    private var waitingForFrameSlot: Boolean = false
    private val retryLookup = Runnable {
        waitingForLookupSlot = false
        startLookup()
    }
    private val retryFrame = Runnable {
        waitingForFrameSlot = false
        bindStill(epoch)
    }

    init {
        orientation = VERTICAL
        isFocusable = true
        isFocusableInTouchMode = host.isTvDevice()
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
        isClickable = true
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        accessibilityDelegate =
            object : AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(
                    source: View,
                    node: AccessibilityNodeInfo,
                ) {
                    super.onInitializeAccessibilityNodeInfo(source, node)
                    node.className = Button::class.java.name
                }
            }
        val pad = host.dp(if (compactGrid) 4f else 6f)
        setPadding(pad, pad, pad, host.dp(if (compactGrid) 5f else 8f))

        media =
            object : FrameLayout(host) {
                override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                    val w = MeasureSpec.getSize(widthSpec)
                    super.onMeasure(
                        widthSpec,
                        MeasureSpec.makeMeasureSpec(
                            max(1, (w * 9f / 16f).roundToInt()),
                            MeasureSpec.EXACTLY,
                        ),
                    )
                }
            }
        val matte = GradientDrawable()
        matte.setColor(TvDesignTokens.BG_ELEVATED)
        matte.cornerRadius = host.dp(10f).toFloat()
        media.background = matte
        media.clipToOutline = true
        addView(media, LayoutParams(-1, -2))

        art = ImageView(host)
        art.tag = "episode-preview-art"
        art.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        art.scaleType = ImageView.ScaleType.CENTER_CROP
        media.addView(art, FrameLayout.LayoutParams(-1, -1))

        placeholder = host.text("暂无本集画面", TvDesignTokens.CAPTION_META_SP, TvDesignTokens.TEXT_TERTIARY)
        placeholder.tag = "episode-card-no-art"
        placeholder.gravity = Gravity.CENTER
        media.addView(placeholder, FrameLayout.LayoutParams(-1, -1))

        val badgePadH = host.dp(5f)
        val badgePadV = host.dp(2f)
        val badgeMargin = host.dp(6f)
        fun createCornerBadge(tag: String): TextView = host.text("", if (compactGrid) 9.5f else 10.5f, 0xFFF4F6FA.toInt()).apply {
            this.tag = tag
            setTypeface(null, Typeface.BOLD)
            TvDesignTokens.applyTabularNums(this)
            includeFontPadding = false
            isSingleLine = true
            setPadding(badgePadH, badgePadV, badgePadH, badgePadV)
            background = GradientDrawable().apply {
                setColor(0xD408090D.toInt())
                cornerRadius = host.dp(5f).toFloat()
            }
            visibility = GONE
        }
        sizeBadge = createCornerBadge("episode-card-size")
        media.addView(
            sizeBadge,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
                setMargins(badgeMargin, 0, 0, badgeMargin)
            },
        )
        durationBadge = createCornerBadge("episode-card-duration")
        media.addView(
            durationBadge,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(0, 0, badgeMargin, badgeMargin)
            },
        )

        val body = host.vertical()
        body.setPadding(host.dp(if (compactGrid) 3f else 4f), host.dp(if (compactGrid) 5f else 7f), host.dp(if (compactGrid) 3f else 4f), 0)
        addView(body, LayoutParams(-1, -2))
        val labels = LinearLayout(host)
        labels.gravity = Gravity.CENTER_VERTICAL
        body.addView(labels, LayoutParams(-1, -2))
        number = field("episode-card-number", if (compactGrid) 11.5f else 12.5f, TvDesignTokens.TEXT_PRIMARY, 1)
        number.setTypeface(null, Typeface.BOLD)
        TvDesignTokens.applyTabularNums(number)
        labels.addView(number, LayoutParams(0, -2, 1f))
        status = field("episode-card-status", if (compactGrid) 10.5f else TvDesignTokens.CAPTION_META_SP, TvDesignTokens.TEXT_PRIMARY, 1)
        status.setTypeface(null, Typeface.BOLD)
        TvDesignTokens.applyTabularNums(status)
        labels.addView(status)
        title = field("episode-preview-title", if (compactGrid) 12f else 13.5f, TvDesignTokens.TEXT_PRIMARY, 1)
        title.setTypeface(null, Typeface.BOLD)
        body.addView(title, LayoutParams(-1, -2))
        summary = field("episode-preview-summary", SUMMARY_SP, TvDesignTokens.TEXT_SECONDARY, 2)
        summary.minLines = if (compactGrid) 0 else 2
        if (compactGrid) summary.visibility = GONE
        body.addView(summary, LayoutParams(-1, -2))

        panelDrawable.cornerRadius = host.dp(TvDesignTokens.RADIUS_CARD_DP.toFloat()).toFloat()
        background = panelDrawable
        applyStyle(false)
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        if (width != oldWidth) status.maxWidth = width / 3
    }

    private fun field(tag: String, sp: Float, color: Int, lines: Int): TextView {
        val view = host.text("", sp, color)
        view.tag = tag
        view.includeFontPadding = false
        view.maxLines = lines
        view.ellipsize = TextUtils.TruncateAt.END
        view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        return view
    }

    fun bindEpisode(
        next: Cms.Episode?,
        nextScraped: TvSeriesScraper.ScrapedEpisode?,
        numberLabel: String?,
        watchStatus: String?,
    ) {
        dropResources()
        episode = next
        scraped = nextScraped
        label =
            if (numberLabel.isNullOrBlank()) {
                next?.name?.trim() ?: ""
            } else {
                numberLabel.trim()
            }
        statusLabel = watchStatus?.trim() ?: ""
        info = TvEpisodeMetadata.fromSource(next)
        ticket = host.generation
        lookedUp = false
        failedImages.clear()
        lastStill = null
        lastImageUrl = ""
        retryFailuresAfter = 0L
        retryMetadataAt = 0L
        sourceFrameAfter = 0L
        metadataAttempts = 0
        frameReadFailed = false
        frameUnavailable = false
        status.text = statusLabel
        status.visibility = if (statusLabel.isEmpty()) GONE else VISIBLE
        applyMissingLayout(false)
        presentText()
        applyStyle(hasFocus())
        viewport?.schedule()
    }

    fun focusedEpisode(): Cms.Episode? = if (hasFocus()) episode else null

    fun boundEpisode(): Cms.Episode? = episode

    fun hasEpisodeOverview(): Boolean {
        val cur = info
        return cur != null && !cur.overview.isEmpty()
    }

    private fun applyStyle(focus: Boolean) {
        panelDrawable.setColor(
            when {
                focus -> 0xe61a1e29.toInt()
                statusLabel.isNotEmpty() -> 0xd4141822.toInt()
                else -> TvDesignTokens.SURFACE_GLASS_LOW
            },
        )
        panelDrawable.setStroke(
            max(1, host.dp(if (focus) 2.5f else 1f)),
            when {
                focus -> TvDesignTokens.FOCUS_RIM_WHITE
                statusLabel.isNotEmpty() -> TvDesignTokens.SELECTED_UNFOCUSED_STROKE
                else -> TvDesignTokens.STROKE_HAIRLINE
            },
        )
        status.setTextColor(
            if (statusLabel.contains("上次观看")) TvDesignTokens.TEXT_PRIMARY else TvDesignTokens.TEXT_SECONDARY,
        )
        val targetScale = if (focus && !host.reduced) 1.055f else 1f
        val targetTy = if (focus && !host.reduced) -host.dp(2f).toFloat() else 0f
        val instant = host.reduced || FocusMotion.isRapidKeyRepeatActive() || TvGlassTier.isWeakTvGpu()
        if (instant) {
            animate().cancel()
            scaleX = targetScale
            scaleY = targetScale
            translationY = targetTy
        } else {
            animate()
                .scaleX(targetScale)
                .scaleY(targetScale)
                .translationY(targetTy)
                .setDuration(140L)
                .start()
        }
        invalidate()
    }

    fun warmFirstRowArtwork() {
        warmFirstRow = true
    }

    private fun onScreen(): Boolean = getLocalVisibleRect(visibleBounds) && !visibleBounds.isEmpty

    private fun inArtworkRange(): Boolean {
        if (!isAttachedToWindow ||
            windowVisibility != VISIBLE ||
            !hasWindowFocus() ||
            !isShown ||
            width <= 0 ||
            height <= 0
        ) {
            return false
        }
        if (onScreen()) return true
        if (!warmFirstRow || host.privateMode || host.switchingPrivacy) return false
        getLocationOnScreen(screenPosition)
        getWindowVisibleDisplayFrame(visibleBounds)
        return !visibleBounds.isEmpty && screenPosition[1] >= visibleBounds.bottom
    }

    private fun updateVisibility() {
        if (episode == null || ticket != host.generation || !inArtworkRange()) {
            if (loadingArtwork) dropResources()
            return
        }
        if (!loadingArtwork &&
            retryFailuresAfter != 0L &&
            SystemClock.uptimeMillis() >= retryFailuresAfter
        ) {
            failedImages.clear()
            frameReadFailed = false
            frameUnavailable = false
            retryFailuresAfter = 0L
        }
        loadingArtwork = true
        if (frameJob != null && !onScreen()) cancelFrame()
        bindStill(epoch)
        startLookup()
        scheduleMetadataRetry()
        updateArtHint()
    }

    private fun scheduleMetadataRetry() {
        val cur = info ?: return
        if (!lookedUp || !cur.temporarilyUnavailable || metadataAttempts != 1 || retryMetadataPosted) {
            return
        }
        retryMetadataPosted = true
        clock.postAtTime(retryMetadata, retryMetadataAt)
    }

    private fun current(id: Int): Boolean =
        id == epoch &&
            loadingArtwork &&
            episode != null &&
            ticket == host.generation &&
            inArtworkRange()

    private fun startLookup() {
        val curInfo = info ?: return
        if (!current(epoch) || lookedUp || lookup != null || waitingForLookupSlot) return
        if (!curInfo.overview.isEmpty()) {
            if (!curInfo.stillUrl.isEmpty()) {
                lookedUp = true
                return
            }
            if (still != null || requestedImage.isNotEmpty()) return
        }
        val id = epoch
        val selected = episode
        val identity = scraped
        try {
            lookup =
                KinoArtworkRuntime.submitEpisodeLookup {
                    val resolved = TvEpisodeMetadata.resolve(host, site, video, selected, identity)
                    clock.post {
                        if (id != epoch) return@post
                        lookup = null
                        if (!current(id)) return@post
                        lookedUp = true
                        val publicAllowed =
                            TvEpisodeMetadata.externalAllowed(
                                host.privateMode,
                                host.switchingPrivacy,
                                host.prefs?.getBoolean(Prefs.TV_EPISODE_METADATA, true) ?: true,
                                site,
                            )
                        val nextInfo =
                            when {
                                publicAllowed -> resolved.withFallback(info)
                                site?.api?.startsWith(EmbyLibrary.PREFIX) == true -> resolved
                                else -> TvEpisodeMetadata.fromSource(selected)
                            }
                        info = nextInfo
                        if (frameJob != null && nextStillUrl(nextInfo, failedImages).isNotEmpty()) {
                            cancelFrame()
                        }
                        if (!host.privateMode &&
                            !host.switchingPrivacy &&
                            Log.isLoggable("KinoDetailPerf", Log.DEBUG)
                        ) {
                            Log.d(
                                "KinoDetailPerf",
                                "episode_meta kind=${mediaKind(selected)} facts=${nextInfo.broadcastFacts.isNotEmpty()} overview=${nextInfo.overview.isNotEmpty()} still=${nextInfo.stillUrl.isNotEmpty()} temporary=${nextInfo.temporarilyUnavailable}",
                            )
                        }
                        if (resolved.temporarilyUnavailable) {
                            retryMetadataAt = SystemClock.uptimeMillis() + 50_000L
                        }
                        scheduleMetadataRetry()
                        presentText()
                        bindStill(id)
                        updateArtHint()
                    }
                }
            metadataAttempts++
            presentText()
        } catch (_: RejectedExecutionException) {
            waitingForLookupSlot = true
            clock.postDelayed(retryLookup, 350L)
        }
    }

    private fun presentText() {
        val curInfo = info ?: return
        val displayNumber = numberLabel(label, episode, scraped)
        var official = curInfo.title
        if (official.isEmpty() && scraped != null) official = scraped!!.episodeTitle
        if (official.isEmpty() && label != displayNumber) official = label
        official = distinctTitle(displayNumber, official)
        val distinct = official.isNotEmpty()
        number.text = displayNumber
        title.text = if (distinct) official else ""
        title.visibility = if (distinct) VISIBLE else GONE
        val sz = KinoEpisodeFocusCardTextSupport.extractFileSizeLabel(episode)
        sizeBadge.text = sz
        sizeBadge.visibility = if (sz.isEmpty()) GONE else VISIBLE
        val dur = KinoEpisodeFocusCardTextSupport.extractDurationLabel(episode, curInfo)
        durationBadge.text = dur
        durationBadge.visibility = if (dur.isEmpty()) GONE else VISIBLE
        val plot = synopsisText(curInfo, !lookedUp, metadataAttempts, isSingleMovieCard())
        if (!TextUtils.equals(summary.text, plot)) summary.text = plot
        contentDescription =
            episodeHeading(displayNumber, official) +
                (if (statusLabel.isEmpty()) "" else "，$statusLabel") +
                "，" +
                summary.text
    }

    private fun isSingleMovieCard(): Boolean = line?.episodes != null && line.episodes.size <= 1

    private fun updateArtHint() {
        val curInfo = info ?: return
        if (still != null || episode == null) return
        if (lookedUp &&
            !frameUnavailable &&
            !onScreen() &&
            curInfo.overview.isEmpty() &&
            nextStillUrl(curInfo, failedImages).isEmpty() &&
            TvEpisodeStillFrame.sourceFor(site, episode, curInfo.clipUrl, host.privateMode) == null
        ) {
            frameUnavailable = true
        }
        val compact =
            collapseMissingArt(
                lookedUp,
                curInfo,
                frameUnavailable,
                frameJob != null || requestedImage.isNotEmpty(),
            )
        applyMissingLayout(compact || (media.visibility == GONE && curInfo.overview.isEmpty()))
        val isMovie = isSingleMovieCard()
        val text =
            when {
                requestedImage.isNotEmpty() || frameJob != null || !lookedUp ->
                    if (isMovie) "正在加载影片画面…" else "正在加载本集画面…"
                frameReadFailed || failedImages.isNotEmpty() ->
                    if (isMovie) "影片画面加载失败" else "本集画面加载失败"
                else -> if (isMovie) "暂无影片画面" else "暂无本集画面"
            }
        if (!TextUtils.equals(placeholder.text, text)) placeholder.text = text
    }

    private fun applyMissingLayout(compact: Boolean) {
        val visibilityVal = if (compact) GONE else VISIBLE
        if (media.visibility != visibilityVal) media.visibility = visibilityVal
        val curInfo = info
        val noText =
            compact &&
                (curInfo == null || (curInfo.overview.isEmpty() && curInfo.broadcastFacts.isEmpty()))
        summary.visibility = if (compactGrid) GONE else if (noText) GONE else VISIBLE
        val padH = if (compact) host.dp(10f) else host.dp(4f)
        val padV = if (compact) host.dp(10f) else host.dp(4f)
        val padBottom = if (compact) host.dp(10f) else host.dp(6f)
        if (paddingLeft != padH || paddingTop != padV || paddingBottom != padBottom) {
            setPadding(padH, padV, padH, padBottom)
        }
        val minHeightVal = if (compact) host.dp(54f) else 0
        if (minimumHeight != minHeightVal) minimumHeight = minHeightVal
    }

    private fun bindStill(id: Int) {
        val curInfo = info ?: return
        if (!current(id) || still != null || requestedImage.isNotEmpty() || frameJob != null) return
        var cached = lastStill?.get()
        if (cached == null) cached = TvWatchedEpisodeStill.get(host, site, video, line, episode)
        if (cached != null && !cached.isRecycled) {
            showBitmap(cached)
            return
        }
        val request =
            if (lastImageUrl.isNotEmpty() && !failedImages.contains(lastImageUrl)) {
                lastImageUrl
            } else {
                nextStillUrl(curInfo, failedImages)
            }
        if (request.isNotEmpty()) {
            requestedImage = request
            val timeoutTask = Runnable { imageResult(id, request, null) }
            imageTimeout = timeoutTask
            clock.postDelayed(timeoutTask, IMAGE_WAIT_MS.toLong())
            TvEpisodeFirstPaint.requested(this)
            ImageLoader.loadPosterBitmap(
                host,
                request,
                320,
                180,
                ticket,
                0,
                stillOwner,
                object : ImageLoader.BitmapFallbackCallback {
                    override fun onBitmap(bitmap: Bitmap?) {
                        imageResult(id, request, bitmap)
                    }

                    override fun onUnavailable() {
                        imageResult(id, request, null)
                    }
                },
            )
        } else if (!frameUnavailable && !waitingForFrameSlot && onScreen()) {
            val now = SystemClock.uptimeMillis()
            if (sourceFrameAfter == 0L) sourceFrameAfter = now + 1200L
            if (!lookedUp && now < sourceFrameAfter) {
                waitingForFrameSlot = true
                clock.postAtTime(retryFrame, sourceFrameAfter)
            } else {
                requestFrame(id)
            }
        }
    }

    private fun imageResult(id: Int, request: String, bitmap: Bitmap?) {
        if (id != epoch || request != requestedImage) return
        val timeout = imageTimeout
        if (timeout != null) clock.removeCallbacks(timeout)
        imageTimeout = null
        requestedImage = ""
        if (!current(id)) return
        if (bitmap != null && !bitmap.isRecycled) {
            lastImageUrl = request
            showBitmap(bitmap)
        } else {
            failedImages.add(request)
            retryFailuresAfter = SystemClock.uptimeMillis() + FAILURE_COOLDOWN_MS
            ImageLoader.unbindBitmapTarget(host, stillOwner)
            bindStill(id)
            startLookup()
            updateArtHint()
        }
    }

    private fun requestFrame(id: Int) {
        val curInfo = info ?: return
        val job = TvEpisodeStillFrame.forEpisode(host, site, episode, curInfo.clipUrl)
        if (job == null) {
            frameUnavailable = true
            updateArtHint()
            return
        }
        frameJob = job
        try {
            frameTask =
                KinoArtworkRuntime.submitEpisodeFrame {
                    val frame = job.read()
                    clock.post {
                        if (id != epoch || job !== frameJob) return@post
                        frameTask = null
                        frameJob = null
                        if (!current(id) || !onScreen()) return@post
                        if (frame == null || frame.isRecycled) {
                            frameUnavailable = true
                            frameReadFailed = true
                            updateArtHint()
                            retryFailuresAfter = SystemClock.uptimeMillis() + FAILURE_COOLDOWN_MS
                        } else {
                            lastImageUrl = ""
                            showBitmap(frame)
                        }
                    }
                }
            TvEpisodeFirstPaint.requested(this)
        } catch (_: RejectedExecutionException) {
            job.cancel()
            frameJob = null
            waitingForFrameSlot = true
            clock.postDelayed(retryFrame, 350L)
        }
    }

    private fun showBitmap(image: Bitmap?) {
        still = image
        if (image == null) {
            art.setImageDrawable(null)
        } else {
            applyMissingLayout(false)
            lastStill = WeakReference(image)
            art.setImageBitmap(image)
        }
        placeholder.visibility = if (image == null) VISIBLE else GONE
    }

    private fun dropResources() {
        ++epoch
        loadingArtwork = false
        clock.removeCallbacksAndMessages(null)
        retryMetadataPosted = false
        waitingForLookupSlot = false
        waitingForFrameSlot = false
        imageTimeout = null
        requestedImage = ""
        val l = lookup
        if (l != null) {
            metadataAttempts = max(0, metadataAttempts - 1)
            l.cancel(true)
            lookup = null
        }
        cancelFrame()
        ImageLoader.unbindBitmapTarget(host, stillOwner)
        showBitmap(null)
    }

    private fun cancelFrame() {
        val fj = frameJob
        if (fj != null) {
            fj.cancel()
            frameJob = null
        }
        val ft = frameTask
        if (ft != null) {
            ft.cancel(true)
            frameTask = null
        }
    }

    override fun onFocusChanged(focus: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(focus, direction, previous)
        applyStyle(focus)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val root = rootView
        var vp = VIEWPORTS[root]
        if (vp == null) {
            vp = Viewport(root)
            VIEWPORTS[root] = vp
        }
        viewport = vp
        vp.cards.add(this)
        vp.schedule()
    }

    override fun onDetachedFromWindow() {
        viewport?.remove(this)
        viewport = null
        dropResources()
        super.onDetachedFromWindow()
    }

    override fun onWindowFocusChanged(focus: Boolean) {
        super.onWindowFocusChanged(focus)
        val vp = viewport ?: return
        if (focus) vp.schedule()
        else if (loadingArtwork) dropResources()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        val vp = viewport ?: return
        if (visibility == VISIBLE) vp.schedule()
        else if (loadingArtwork) dropResources()
    }

    companion object {
        const val SUMMARY_SP: Float = 11.5f
        private const val IMAGE_WAIT_MS: Int = 6000
        private const val FAILURE_COOLDOWN_MS: Long = 60_000L
        private val VIEWPORTS = WeakHashMap<View, Viewport>()

        @JvmStatic
        fun inWarmRow(displayOffset: Int, columns: Int): Boolean =
            displayOffset >= 0 && displayOffset < min(4, columns)

        @JvmStatic
        fun mediaKind(item: Cms.Episode?): String =
            KinoEpisodeFocusCardTextSupport.mediaKind(item)

        @JvmStatic
        fun synopsisText(info: TvEpisodeMetadata?, loading: Boolean, attempts: Int): String =
            synopsisText(info, loading, attempts, false)

        @JvmStatic
        fun synopsisText(
            info: TvEpisodeMetadata?,
            loading: Boolean,
            attempts: Int,
            isMovie: Boolean,
        ): String = if (info == null) "" else KinoEpisodeFocusCardTextSupport.synopsisText(info, loading, attempts, isMovie)

        @JvmStatic
        fun collapseMissingArt(
            resolved: Boolean,
            metadata: TvEpisodeMetadata?,
            frameSourcesFinished: Boolean,
            imageRequestInFlight: Boolean,
        ): Boolean =
            KinoEpisodeFocusCardTextSupport.collapseMissingArt(
                resolved,
                metadata,
                frameSourcesFinished,
                imageRequestInFlight,
            )

        @JvmStatic
        fun numberLabel(
            label: String?,
            ep: Cms.Episode?,
            scraped: TvSeriesScraper.ScrapedEpisode?,
        ): String = KinoEpisodeFocusCardTextSupport.numberLabel(label ?: "", ep, scraped)

        @JvmStatic
        fun distinctTitle(label: String?, official: String?): String =
            KinoEpisodeFocusCardTextSupport.distinctTitle(label ?: "", official)

        @JvmStatic
        fun episodeHeading(label: String?, officialTitle: String?): String =
            KinoEpisodeFocusCardTextSupport.episodeHeading(label, officialTitle)

        @JvmStatic
        fun nextStillUrl(info: TvEpisodeMetadata?, failed: Set<String>?): String =
            if (info == null) "" else KinoEpisodeFocusCardTextSupport.nextStillUrl(info, failed ?: emptySet())
    }
}
