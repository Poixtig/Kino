/* SPDX-License-Identifier: GPL-3.0-only */
package com.pilipala.marcomovie

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * History card theme, custom Canvas card view, ViewHolder, poster queue item, and grid adapter
 * extracted from [TvHistoryPage].
 */
internal object TvHistoryGridSupport {

    class TvHistoryCardTheme(a: MainActivity, @JvmField val cardW: Int, @JvmField val artW: Int, @JvmField val artH: Int) {
        @JvmField val cardH: Int
        @JvmField val padH: Int = a.dp(5f)
        @JvmField val padTop: Int = a.dp(5f)
        @JvmField val padBottom: Int = a.dp(8f)
        @JvmField val marginH: Int = a.dp(4f)
        @JvmField val marginTop: Int = a.dp(5f)
        @JvmField val marginBottom: Int = a.dp(14f)
        @JvmField val cardRadius: Float = a.dp(14f).toFloat()
        @JvmField val artRadius: Float = a.dp(10f).toFloat()
        @JvmField val badgeRadius: Float = a.dp(6f).toFloat()
        @JvmField val trackRadius: Float = a.dp(2f).toFloat()
        @JvmField val badgePadH: Int = a.dp(7f)
        @JvmField val badgePadV: Int = a.dp(3f)
        @JvmField val badgeMargin: Int = a.dp(6f)
        @JvmField val overlayPadH: Int = a.dp(8f)
        @JvmField val overlayPadBottom: Int = a.dp(7f)
        @JvmField val trackH: Int = max(2, a.dp(3.5f))
        @JvmField val trackTopGap: Int = a.dp(4f)
        @JvmField val barInnerW: Int = max(a.dp(6f), artW - overlayPadH * 2)
        @JvmField val titleTopGap: Int = a.dp(8f)
        @JvmField val subTopGap: Int = a.dp(2f)
        @JvmField val titleBaselineOffset: Float
        @JvmField val titleLineH: Float
        @JvmField val subBaselineOffset: Float
        @JvmField val badgeBaselineOffset: Float
        @JvmField val badgeBoxH: Float
        @JvmField val progBaselineOffset: Float
        @JvmField val ellipsisTitleW: Float
        @JvmField val ellipsisSubW: Float
        @JvmField val ellipsisBadgeW: Float
        @JvmField val ellipsisProgW: Float
        @JvmField val ellipsisFallbackW: Float
        @JvmField val safeUpperTitleCharW: Float
        @JvmField val safeUpperSubCharW: Float
        @JvmField val safeUpperProgCharW: Float
        @JvmField val safeUpperBadgeCharW: Float
        @JvmField val scrimH: Int = min(artH, a.dp(56f))

        @JvmField val focusBgPaint = Paint()
        @JvmField val focusRingFillPaint = Paint()
        @JvmField val focusRingPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val placeholderBgPaint = Paint()
        @Volatile
        private var scrimBitmap: Bitmap? = null
        @JvmField val cornerSizePx: Int
        @JvmField val cardCornerSizePx: Int
        @JvmField val focusStrokePx: Float = max(2f, a.dp(1.9f).toFloat())
        @Volatile
        private var normalCornerAtlas: Bitmap? = null
        @Volatile
        private var focusedCornerAtlas: Bitmap? = null
        @Volatile
        private var focusCardCornerAtlas: Bitmap? = null
        private val bitmapsPreparing = AtomicBoolean(false)
        @JvmField val cornerSrcTl = Rect()
        @JvmField val cornerSrcTr = Rect()
        @JvmField val cornerSrcBl = Rect()
        @JvmField val cornerSrcBr = Rect()
        @JvmField val cardCornerSrcTl = Rect()
        @JvmField val cardCornerSrcTr = Rect()
        @JvmField val cardCornerSrcBl = Rect()
        @JvmField val cardCornerSrcBr = Rect()
        @JvmField val headerEyePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val headerTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val headerSummaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val headerTotalH: Int
        @JvmField val headerEyeBaseline: Float = 0f
        @JvmField val headerTitleBaseline: Float
        @JvmField val headerSummaryBaseline: Float
        @JvmField val headerSummaryLeft: Float
        @JvmField val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val trackPaint = Paint()
        @JvmField val fillPaint = Paint()
        @JvmField val fallbackPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val progTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val posterIdleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val posterFocusStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        @JvmField val titleTextSize: Float
        @JvmField val subTextSize: Float
        @JvmField val progTextSize: Float
        @JvmField val badgeTextSize: Float
        @JvmField val liftZPx: Float = a.dp(4f).toFloat()
        @JvmField val reducedMotion: Boolean = FocusMotion.isReducedMotion(a)

        init {
            val scaledDensity = a.resources.displayMetrics.scaledDensity
            badgeTextSize = 10.5f * scaledDensity
            progTextSize = 10.5f * scaledDensity
            titleTextSize = 13f * scaledDensity
            subTextSize = 11f * scaledDensity

            fallbackPaint.color = 0x55ffffff
            fallbackPaint.textSize = 13f * scaledDensity
            fallbackPaint.textAlign = Paint.Align.CENTER

            badgeTextPaint.color = 0xfff1f1f4.toInt()
            badgeTextPaint.textSize = badgeTextSize

            progTextPaint.color = 0xfff5f5f8.toInt()
            progTextPaint.typeface = Typeface.DEFAULT_BOLD
            progTextPaint.textSize = progTextSize

            titlePaint.color = MainActivity.WHITE
            titlePaint.textSize = titleTextSize

            subPaint.color = MainActivity.MUTED
            subPaint.textSize = subTextSize

            val fmTitle = titlePaint.fontMetrics
            val fmSub = subPaint.fontMetrics
            val fmBadge = badgeTextPaint.fontMetrics
            val fmProg = progTextPaint.fontMetrics
            titleLineH = fmTitle.descent - fmTitle.ascent
            val titleH = ceil(titleLineH.toDouble()).toInt()
            val subH = ceil((fmSub.descent - fmSub.ascent).toDouble()).toInt()
            titleBaselineOffset = -fmTitle.ascent
            subBaselineOffset = -fmSub.ascent
            badgeBaselineOffset = -fmBadge.ascent
            badgeBoxH = (fmBadge.descent - fmBadge.ascent) + badgePadV * 2
            progBaselineOffset = -fmProg.descent

            val ellipsisRatio = titlePaint.measureText("…") / max(1f, titleTextSize)
            ellipsisTitleW = ellipsisRatio * titleTextSize
            ellipsisSubW = ellipsisRatio * subTextSize
            ellipsisBadgeW = ellipsisRatio * badgeTextSize
            ellipsisProgW = ellipsisRatio * progTextSize * 1.08f
            ellipsisFallbackW = ellipsisTitleW

            val wideRatio =
                max(titlePaint.measureText("W"), titlePaint.measureText("宽")) / max(1f, titleTextSize)
            safeUpperTitleCharW = wideRatio * titleTextSize * 1.08f
            safeUpperSubCharW = wideRatio * subTextSize * 1.08f
            safeUpperProgCharW = wideRatio * progTextSize * 1.14f
            safeUpperBadgeCharW = wideRatio * badgeTextSize * 1.08f
            cardH = padTop + artH + titleTopGap + titleH + subTopGap + subH + padBottom

            focusBgPaint.style = Paint.Style.FILL
            focusBgPaint.color = 0xff1e1e22.toInt()

            focusRingFillPaint.style = Paint.Style.FILL
            focusRingFillPaint.color = 0xf4ffffff.toInt()

            focusRingPaint.style = Paint.Style.STROKE
            focusRingPaint.color = 0xf4ffffff.toInt()
            focusRingPaint.strokeWidth = focusStrokePx

            posterIdleStrokePaint.style = Paint.Style.STROKE
            posterIdleStrokePaint.strokeWidth = max(1f, a.dp(0.8f).toFloat())
            posterIdleStrokePaint.color = 0x1cffffff

            posterFocusStrokePaint.style = Paint.Style.STROKE
            posterFocusStrokePaint.strokeWidth = focusStrokePx
            posterFocusStrokePaint.color = 0xfff5f5f7.toInt()

            placeholderBgPaint.style = Paint.Style.FILL
            placeholderBgPaint.color = 0xff1e1e22.toInt()

            headerEyePaint.color = 0x99f5f5f7.toInt()
            headerEyePaint.textSize = 11f * scaledDensity
            headerTitlePaint.color = MainActivity.WHITE
            headerTitlePaint.typeface = Typeface.DEFAULT_BOLD
            headerTitlePaint.textSize = 26f * scaledDensity
            headerSummaryPaint.color = MainActivity.MUTED
            headerSummaryPaint.textSize = 13f * scaledDensity
            val fmHead = headerTitlePaint.fontMetrics
            val fmSum = headerSummaryPaint.fontMetrics
            val headH = fmHead.descent - fmHead.ascent
            val headTop = a.dp(4f).toFloat()
            headerTitleBaseline = headTop - fmHead.ascent
            headerSummaryBaseline =
                headTop + (headH - (fmSum.descent - fmSum.ascent)) * 0.55f - fmSum.ascent
            headerSummaryLeft = headerTitlePaint.measureText("观看历史") + a.dp(18f)
            headerTotalH = max(a.dp(48f), ceil((headTop + headH + a.dp(6f)).toDouble()).toInt())

            cornerSizePx = max(2, ceil(artRadius.toDouble()).toInt())
            cornerSrcTl.set(0, 0, cornerSizePx, cornerSizePx)
            cornerSrcTr.set(cornerSizePx, 0, cornerSizePx * 2, cornerSizePx)
            cornerSrcBl.set(0, cornerSizePx, cornerSizePx, cornerSizePx * 2)
            cornerSrcBr.set(cornerSizePx, cornerSizePx, cornerSizePx * 2, cornerSizePx * 2)
            cardCornerSizePx = max(4, ceil(cardRadius.toDouble()).toInt())
            cardCornerSrcTl.set(0, 0, cardCornerSizePx, cardCornerSizePx)
            cardCornerSrcTr.set(cardCornerSizePx, 0, cardCornerSizePx * 2, cardCornerSizePx)
            cardCornerSrcBl.set(0, cardCornerSizePx, cardCornerSizePx, cardCornerSizePx * 2)
            cardCornerSrcBr.set(
                cardCornerSizePx,
                cardCornerSizePx,
                cardCornerSizePx * 2,
                cardCornerSizePx * 2
            )

            badgeBgPaint.style = Paint.Style.FILL
            badgeBgPaint.color = 0xd816161a.toInt()

            trackPaint.style = Paint.Style.FILL
            trackPaint.color = 0x3affffff

            fillPaint.style = Paint.Style.FILL
            fillPaint.color = 0xfff7f7fa.toInt()
        }

        fun peekScrimBitmap(): Bitmap? {
            val b = scrimBitmap
            return if (b != null && !b.isRecycled) b else null
        }

        fun peekCornerAtlas(focused: Boolean): Bitmap? {
            val b = if (focused) focusedCornerAtlas else normalCornerAtlas
            return if (b != null && !b.isRecycled) b else null
        }

        fun peekFocusCardCornerAtlas(): Bitmap? {
            val b = focusCardCornerAtlas
            return if (b != null && !b.isRecycled) b else null
        }

        fun ensureFocusCardCornerAtlas(): Bitmap? {
            val existing = focusCardCornerAtlas
            if (existing != null && !existing.isRecycled) return existing
            return try {
                val full = cardCornerSizePx * 2
                val sheet = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
                val c = Canvas(sheet)
                val hs = focusStrokePx * 0.5f
                val bgP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = 0xff1e1e22.toInt()
                }
                c.drawRoundRect(RectF(0f, 0f, full.toFloat(), full.toFloat()), cardRadius, cardRadius, bgP)
                val stP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = focusStrokePx
                    color = 0xf4ffffff.toInt()
                }
                c.drawRoundRect(
                    RectF(hs, hs, full - hs, full - hs),
                    cardRadius,
                    cardRadius,
                    stP
                )
                focusCardCornerAtlas = sheet
                sheet
            } catch (_: OutOfMemoryError) {
                null
            } catch (_: RuntimeException) {
                null
            }
        }

        fun prepareBitmapsAsync(a: MainActivity?) {
            if (peekScrimBitmap() != null &&
                peekCornerAtlas(false) != null &&
                peekCornerAtlas(true) != null &&
                peekFocusCardCornerAtlas() != null
            ) {
                return
            }
            if (a == null || !bitmapsPreparing.compareAndSet(false, true)) return
            try {
                a.artwork.execute {
                    try {
                        ensureFocusCardCornerAtlas()
                        ensureScrimBitmap()
                        ensureCornerAtlas(false)
                        ensureCornerAtlas(true)
                        a.ui.post {
                            if (a.isFinishing || a.isDestroyed) return@post
                            val host =
                                (a.tvHistoryHostCache as? TvHistoryPage.TvHistoryPageHost)
                                    ?: TvHistoryPage.tvHistoryHostRef?.get()
                            if (host != null &&
                                host.root != null &&
                                host.root.visibility == View.VISIBLE &&
                                host.grid != null
                            ) {
                                val idx = intArrayOf(0)
                                val tick =
                                    object : Runnable {
                                        override fun run() {
                                            if (a.isFinishing || host.grid == null) return
                                            while (idx[0] < host.grid.childCount) {
                                                val ch = host.grid.getChildAt(idx[0]++)
                                                if (ch is TvHistoryCardView && ch.posterBitmap != null) {
                                                    ch.invalidate()
                                                    host.grid.postDelayed(this, 48L)
                                                    return
                                                }
                                            }
                                        }
                                    }
                                host.grid.postDelayed(tick, 48L)
                            }
                        }
                    } catch (_: OutOfMemoryError) {
                    } catch (_: RuntimeException) {
                    } finally {
                        bitmapsPreparing.set(false)
                    }
                }
            } catch (_: OutOfMemoryError) {
                bitmapsPreparing.set(false)
            } catch (_: RuntimeException) {
                bitmapsPreparing.set(false)
            }
        }

        fun ensureScrimBitmap(): Bitmap? {
            val existing = scrimBitmap
            if (existing != null && !existing.isRecycled) return existing
            try {
                if (scrimH > 0) {
                    val b = Bitmap.createBitmap(4, scrimH, Bitmap.Config.ARGB_8888)
                    val sc = Canvas(b)
                    val sp = Paint().apply {
                        style = Paint.Style.FILL
                        shader =
                            LinearGradient(
                                0f,
                                0f,
                                0f,
                                scrimH.toFloat(),
                                intArrayOf(0x00000000, 0xaa0e0e11.toInt(), 0xeb0e0e11.toInt()),
                                floatArrayOf(0f, 0.55f, 1f),
                                Shader.TileMode.CLAMP
                            )
                    }
                    sc.drawRect(0f, 0f, 4f, scrimH.toFloat(), sp)
                    scrimBitmap = b
                }
            } catch (_: OutOfMemoryError) {
                scrimBitmap = null
            } catch (_: RuntimeException) {
                scrimBitmap = null
            }
            return scrimBitmap
        }

        fun ensureCornerAtlas(focused: Boolean): Bitmap? {
            if (focused) {
                var existing = focusedCornerAtlas
                if (existing == null || existing.isRecycled) {
                    existing = buildCornerAtlas(cornerSizePx, artRadius, 0xff1e1e22.toInt())
                    focusedCornerAtlas = existing
                }
                return existing
            }
            var existing = normalCornerAtlas
            if (existing == null || existing.isRecycled) {
                existing = buildCornerAtlas(cornerSizePx, artRadius, TvV17Theme.BACKGROUND)
                normalCornerAtlas = existing
            }
            return existing
        }

        fun subTextWarmup() {
            subPaint.measureText("00:00 / 01:23:45 第1集 观看至")
            badgeTextPaint.measureText("第01集 正片 全")
            titlePaint.measureText("影片")
        }

        companion object {
            private fun buildCornerAtlas(size: Int, radius: Float, bgColor: Int): Bitmap? {
                if (size <= 0 || radius <= 0.5f) return null
                return try {
                    val full = size * 2
                    val sheet = Bitmap.createBitmap(full, full, Bitmap.Config.ARGB_8888)
                    val c = Canvas(sheet)
                    c.drawColor(bgColor)
                    val clear = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                    }
                    c.drawRoundRect(
                        RectF(0f, 0f, full.toFloat(), full.toFloat()),
                        radius,
                        radius,
                        clear
                    )
                    sheet
                } catch (_: OutOfMemoryError) {
                    null
                } catch (_: RuntimeException) {
                    null
                }
            }
        }
    }

    class TvHistoryCardView(a: MainActivity, @JvmField val t: TvHistoryCardTheme) : View(a) {
        @JvmField val posterPaint = Paint(Paint.FILTER_BITMAP_FLAG)
        @JvmField val posterSrcRect = Rect()
        @JvmField val cardRect = RectF()
        @JvmField val ringRect = RectF()
        @JvmField val artRect = RectF()
        @JvmField val artIdleStrokeRect = RectF()
        @JvmField val artStrokeRect = RectF()
        @JvmField val scrimRect = RectF()
        @JvmField val badgeRect = RectF()
        @JvmField val trackRect = RectF()
        @JvmField val fillRect = RectF()
        @JvmField val cornerDstTl = RectF()
        @JvmField val cornerDstTr = RectF()
        @JvmField val cornerDstBl = RectF()
        @JvmField val cornerDstBr = RectF()
        @JvmField val cardCornerDstTl = RectF()
        @JvmField val cardCornerDstTr = RectF()
        @JvmField val cardCornerDstBl = RectF()
        @JvmField val cardCornerDstBr = RectF()
        @JvmField val focusProgress = MotionSpring(0f, 17.5f, 0.002f)
        @JvmField var focusStep: MotionLoop.Step? = null
        @JvmField var currentFocusP: Float = 0f

        @JvmField var posterBitmap: Bitmap? = null
        @JvmField var hasPosterSrcRect: Boolean = false
        @JvmField var hasPosterUrl: Boolean = false
        @JvmField var fallbackRaw: String = "影片"
        @JvmField var fallbackText: String = "影片"
        @JvmField var fallbackMeasured: Boolean = false
        @JvmField var titleText: String = ""
        @JvmField var subText: String = ""
        @JvmField var epText: String = ""
        @JvmField var progText: String = ""
        @JvmField var badgeTextW: Float = 0f
        @JvmField var fillWidthPx: Int = 0
        @JvmField var cardFocused: Boolean = false
        @JvmField var hasDrawnOnce: Boolean = false
        @JvmField var adapterPosition: Int = -1
        @JvmField var openProfile: TvHistoryPage.HistoryOpenProfile? = null

        init {
            id = generateViewId()
            isFocusable = true
            isFocusableInTouchMode = true
            isClickable = true
            UiCompat.setDefaultFocusHighlightEnabled(this, false)
            outlineProvider = null

            val halfStroke = t.focusRingPaint.strokeWidth * 0.5f
            cardRect.set(0f, 0f, t.cardW.toFloat(), t.cardH.toFloat())
            ringRect.set(halfStroke, halfStroke, t.cardW - halfStroke, t.cardH - halfStroke)
            artRect.set(
                t.padH.toFloat(),
                t.padTop.toFloat(),
                (t.padH + t.artW).toFloat(),
                (t.padTop + t.artH).toFloat()
            )
            val hIdle = t.posterIdleStrokePaint.strokeWidth * 0.5f
            artIdleStrokeRect.set(
                artRect.left + hIdle,
                artRect.top + hIdle,
                artRect.right - hIdle,
                artRect.bottom - hIdle
            )
            val hFocus = t.focusStrokePx * 0.5f
            artStrokeRect.set(
                artRect.left + hFocus,
                artRect.top + hFocus,
                artRect.right - hFocus,
                artRect.bottom - hFocus
            )
            pivotX = artRect.centerX()
            pivotY = artRect.centerY()
            val cs = t.cornerSizePx.toFloat()
            cornerDstTl.set(artRect.left, artRect.top, artRect.left + cs, artRect.top + cs)
            cornerDstTr.set(artRect.right - cs, artRect.top, artRect.right, artRect.top + cs)
            cornerDstBl.set(artRect.left, artRect.bottom - cs, artRect.left + cs, artRect.bottom)
            cornerDstBr.set(artRect.right - cs, artRect.bottom - cs, artRect.right, artRect.bottom)
            val ccs = t.cardCornerSizePx.toFloat()
            cardCornerDstTl.set(0f, 0f, ccs, ccs)
            cardCornerDstTr.set(t.cardW - ccs, 0f, t.cardW.toFloat(), ccs)
            cardCornerDstBl.set(0f, t.cardH - ccs, ccs, t.cardH.toFloat())
            cardCornerDstBr.set(t.cardW - ccs, t.cardH - ccs, t.cardW.toFloat(), t.cardH.toFloat())
            scrimRect.set(artRect.left, artRect.bottom - t.scrimH, artRect.right, artRect.bottom)
            val trackTop = artRect.bottom - t.overlayPadBottom - t.trackH
            trackRect.set(
                artRect.left + t.overlayPadH,
                trackTop,
                artRect.left + t.overlayPadH + t.barInnerW,
                trackTop + t.trackH
            )
        }

        fun bindData(
            pos: Int,
            profile: TvHistoryPage.HistoryOpenProfile?,
            cacheKey: String?,
            fallback: String?,
            title: String?,
            sub: String?,
            ep: String?,
            prog: String?,
            fillPx: Int,
            cachedPoster: Bitmap?,
            hasPosterUrl: Boolean
        ) {
            adapterPosition = pos
            openProfile = profile
            this.hasPosterUrl = hasPosterUrl
            fallbackRaw = fallback ?: "影片"
            fallbackMeasured = false
            val tm0 = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            val prep = TvHistoryPage.obtainPreparedText(t, cacheKey, title, sub, ep, prog)
            if (profile != null) {
                profile.textMeasureTotalNs += (SystemClock.elapsedRealtimeNanos() - tm0)
            }
            titleText = prep.titleText
            subText = prep.subText
            progText = prep.progText
            epText = prep.epText
            badgeTextW = prep.badgeTextW
            if (epText.isNotEmpty()) {
                val boxW = badgeTextW + t.badgePadH * 2
                badgeRect.set(
                    artRect.right - t.badgeMargin - boxW,
                    artRect.top + t.badgeMargin,
                    artRect.right - t.badgeMargin,
                    artRect.top + t.badgeMargin + t.badgeBoxH
                )
            }
            fillWidthPx = max(0, min(t.barInnerW, fillPx))
            if (fillWidthPx > 0) {
                fillRect.set(
                    trackRect.left,
                    trackRect.top,
                    trackRect.left + fillWidthPx,
                    trackRect.bottom
                )
            }
            contentDescription = prep.contentDesc
            val sh0 = if (profile != null) SystemClock.elapsedRealtimeNanos() else 0L
            applyPosterBitmapInternal(cachedPoster)
            if (profile != null) {
                profile.shaderApplyTotalNs += (SystemClock.elapsedRealtimeNanos() - sh0)
            }
            stopFocusSpring()
            cardFocused = hasFocus()
            val initialP = if (cardFocused && !t.reducedMotion) 1f else 0f
            focusProgress.snap(initialP)
            applyFocusProgress(initialP, false)
            invalidate()
        }

        fun setPosterBitmap(bmp: Bitmap?) {
            if (posterBitmap === bmp) return
            applyPosterBitmapInternal(bmp)
            invalidate()
        }

        private fun applyPosterBitmapInternal(bmp: Bitmap?) {
            if (bmp == null || bmp.isRecycled) {
                posterBitmap = null
                hasPosterSrcRect = false
                return
            }
            val bw = bmp.width
            val bh = bmp.height
            if (bw <= 0 || bh <= 0) {
                posterBitmap = null
                hasPosterSrcRect = false
                return
            }
            posterBitmap = bmp
            val targetRatio = artRect.width() / max(1f, artRect.height())
            val bmpRatio = bw.toFloat() / bh.toFloat()
            if (bmpRatio > targetRatio) {
                val cropW = max(1, min(bw, (bh * targetRatio).roundToInt()))
                val left = (bw - cropW) / 2
                posterSrcRect.set(left, 0, left + cropW, bh)
            } else {
                val cropH = max(1, min(bh, (bw / max(0.01f, targetRatio)).roundToInt()))
                val top = (bh - cropH) / 2
                posterSrcRect.set(0, top, bw, top + cropH)
            }
            hasPosterSrcRect = true
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(t.cardW, t.cardH)
        }

        internal fun stopFocusSpring() {
            focusStep?.let {
                MotionLoop.remove(it)
                focusStep = null
            }
        }

        private fun applyFocusProgress(p: Float, redraw: Boolean) {
            currentFocusP = max(0f, min(1f, p))
            val s = 1f + (HISTORY_FOCUS_SCALE - 1f) * currentFocusP
            scaleX = s
            scaleY = s
            val wantZ = t.liftZPx * currentFocusP
            if (abs(translationZ - wantZ) > 0.05f) {
                translationZ = wantZ
            }
            if (redraw && hasDrawnOnce) {
                invalidate()
            }
        }

        override fun onDetachedFromWindow() {
            stopFocusSpring()
            super.onDetachedFromWindow()
        }

        override fun onFocusChanged(
            gainFocus: Boolean,
            direction: Int,
            previouslyFocusedRect: Rect?
        ) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            cardFocused = gainFocus
            val prof = openProfile
            if (gainFocus &&
                adapterPosition == 0 &&
                prof != null &&
                prof.firstCardFocusedMonoNs == 0L
            ) {
                prof.firstCardFocusedNs = SystemClock.elapsedRealtimeNanos()
                prof.firstCardFocusedMonoNs = System.nanoTime()
                val tg = tag
                if (tg is String) prof.firstCardTag = tg
                try {
                    val vp = rootView?.parent
                    if (vp != null) {
                        prof.firstCardWindowIdentity =
                            "ViewRootImpl@${Integer.toHexString(System.identityHashCode(vp))}"
                    }
                } catch (_: RuntimeException) {
                }
            }
            val targetP = if (!t.reducedMotion && gainFocus) 1f else 0f
            if (!hasDrawnOnce || !isAttachedToWindow || t.reducedMotion) {
                stopFocusSpring()
                focusProgress.snap(targetP)
                applyFocusProgress(targetP, hasDrawnOnce)
                return
            }
            focusProgress.target(targetP)
            if (!focusProgress.step(0f)) {
                stopFocusSpring()
                applyFocusProgress(focusProgress.value, true)
                return
            }
            applyFocusProgress(focusProgress.value, true)
            if (focusStep == null) {
                val step =
                    MotionLoop.Step { dt ->
                        if (!isAttachedToWindow) {
                            focusStep = null
                            return@Step false
                        }
                        val moving = focusProgress.step(dt)
                        applyFocusProgress(focusProgress.value, true)
                        if (!moving) focusStep = null
                        moving
                    }
                focusStep = step
                MotionLoop.add(step)
            }
        }

        override fun onDraw(canvas: Canvas) {
            var drewPoster = false
            val bmp = posterBitmap
            if (bmp != null && !bmp.isRecycled && hasPosterSrcRect) {
                canvas.drawBitmap(bmp, posterSrcRect, artRect, posterPaint)
                drewPoster = true
            } else {
                // Pure solid GPU quad on Frame 1 avoids per-card rounded-rect path tessellation.
                canvas.drawRect(artRect, t.placeholderBgPaint)
                if (!hasPosterUrl) {
                    if (!fallbackMeasured) {
                        fallbackMeasured = true
                        fallbackText =
                            TvHistoryPage.fastEllipsize(
                                fallbackRaw,
                                t.fallbackPaint,
                                t.titleTextSize,
                                (t.artW - t.overlayPadH * 2).toFloat(),
                                t.ellipsisFallbackW
                            )
                    }
                    canvas.drawText(
                        fallbackText,
                        artRect.centerX(),
                        artRect.centerY(),
                        t.fallbackPaint
                    )
                }
            }
            if (drewPoster) {
                val scrim = t.peekScrimBitmap()
                if (scrim != null) {
                    canvas.drawBitmap(scrim, null, scrimRect, null)
                }
                val cornerAtlas = t.peekCornerAtlas(false)
                if (cornerAtlas != null) {
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcTl, cornerDstTl, null)
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcTr, cornerDstTr, null)
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcBl, cornerDstBl, null)
                    canvas.drawBitmap(cornerAtlas, t.cornerSrcBr, cornerDstBr, null)
                }
            }
            if (epText.isNotEmpty()) {
                canvas.drawRect(badgeRect, t.badgeBgPaint)
                canvas.drawText(
                    epText,
                    badgeRect.left + t.badgePadH,
                    badgeRect.top + t.badgePadV + t.badgeBaselineOffset,
                    t.badgeTextPaint
                )
            }
            val progBaseline = trackRect.top - t.trackTopGap + t.progBaselineOffset
            canvas.drawText(progText, trackRect.left, progBaseline, t.progTextPaint)
            canvas.drawRect(trackRect, t.trackPaint)
            if (fillWidthPx > 0) {
                canvas.drawRect(fillRect, t.fillPaint)
            }
            val effectiveP = if (t.reducedMotion) (if (cardFocused) 1f else 0f) else currentFocusP
            if (hasDrawnOnce) {
                val maxR = min(artStrokeRect.width(), artStrokeRect.height()) * 0.5f
                if (effectiveP < 0.995f) {
                    val idleR =
                        max(
                            0f,
                            min(
                                t.artRadius - t.posterIdleStrokePaint.strokeWidth * 0.5f,
                                maxR
                            )
                        )
                    t.posterIdleStrokePaint.alpha = (0x1c * (1f - effectiveP * 0.7f)).roundToInt()
                    canvas.drawRoundRect(artIdleStrokeRect, idleR, idleR, t.posterIdleStrokePaint)
                }
                if (effectiveP > 0.005f) {
                    val focusR = max(0f, min(t.artRadius - t.focusStrokePx * 0.5f, maxR))
                    t.posterFocusStrokePaint.alpha = (246f * effectiveP).roundToInt()
                    canvas.drawRoundRect(artStrokeRect, focusR, focusR, t.posterFocusStrokePaint)
                }
            } else if (cardFocused) {
                val sw = t.focusStrokePx
                canvas.drawRect(artRect.left, artRect.top, artRect.right, artRect.top + sw, t.focusRingFillPaint)
                canvas.drawRect(artRect.left, artRect.bottom - sw, artRect.right, artRect.bottom, t.focusRingFillPaint)
                canvas.drawRect(artRect.left, artRect.top, artRect.left + sw, artRect.bottom, t.focusRingFillPaint)
                canvas.drawRect(artRect.right - sw, artRect.top, artRect.right, artRect.bottom, t.focusRingFillPaint)
            }
            val prevTitleColor = t.titlePaint.color
            t.titlePaint.color =
                FocusMotion.lerpColor(0xffa6a6a9.toInt(), 0xfff5f5f7.toInt(), effectiveP)
            val titleTop = artRect.bottom + t.titleTopGap
            canvas.drawText(titleText, artRect.left + 2f, titleTop + t.titleBaselineOffset, t.titlePaint)
            t.titlePaint.color = prevTitleColor
            val subTop = titleTop + t.titleLineH + t.subTopGap
            canvas.drawText(subText, artRect.left + 2f, subTop + t.subBaselineOffset, t.subPaint)
            hasDrawnOnce = true
        }

        companion object {
            const val HISTORY_FOCUS_SCALE = 1.060f
        }
    }

    class TvHistoryCardHolder(@JvmField val card: TvHistoryCardView) : RecyclerView.ViewHolder(card) {
        @JvmField var bound: WatchHistory.Entry? = null
        @JvmField var bindSeq: Int = 0
    }

    class PendingPosterLoad(
        @JvmField val holder: TvHistoryCardHolder,
        @JvmField val bindSeq: Int,
        @JvmField val url: String?,
        @JvmField val readyBitmap: Bitmap?
    )

    class TvHistoryGridAdapter(
        private val a: MainActivity,
        private var entries: List<WatchHistory.Entry>?,
        private val theme: TvHistoryCardTheme,
        columns: Int,
        private var pageTicket: Int,
        private var profile: TvHistoryPage.HistoryOpenProfile?
    ) : RecyclerView.Adapter<TvHistoryCardHolder>() {
        private val columns: Int = max(1, columns)
        private val deferredPosters = ArrayList<PendingPosterLoad>()
        private val readyPosterApplyQueue = ArrayList<PendingPosterLoad>()
        private var readyPosterDrainScheduled = false
        private var activeGridRef: WeakReference<RecyclerView>? = null
        private var firstFrameRendered = false
        private var prewarmMode = false
        private var visibleLimit = Int.MAX_VALUE
        private var stagingRows = false
        @JvmField var pendingFreshFocusTag: String? = null

        fun onGridLayoutCompleted(lm: GridLayoutManager?) {
            val tag = pendingFreshFocusTag
            if (tag == null || a.generation != pageTicket || lm == null) return
            val c0 = lm.findViewByPosition(0)
            if (c0 is TvHistoryCardView && tag == c0.tag && c0.isAttachedToWindow) {
                pendingFreshFocusTag = null
                a.tvInitialFocus = c0
                a.autoFocus = c0
                if (!c0.hasFocus()) {
                    c0.requestFocus()
                }
            }
        }

        fun rebindSession(nextTicket: Int, nextProfile: TvHistoryPage.HistoryOpenProfile?) {
            pageTicket = nextTicket
            profile = nextProfile
            deferredPosters.clear()
            readyPosterApplyQueue.clear()
            readyPosterDrainScheduled = false
            firstFrameRendered = false
            prewarmMode = false
            visibleLimit = Int.MAX_VALUE
            stagingRows = false
        }

        fun rebindSession(
            nextEntries: List<WatchHistory.Entry>?,
            nextTicket: Int,
            nextProfile: TvHistoryPage.HistoryOpenProfile?,
            grid: RecyclerView?
        ) {
            entries = nextEntries
            activeGridRef = if (grid != null) WeakReference(grid) else null
            rebindSession(nextTicket, nextProfile)
            if (grid != null && nextEntries != null) {
                for (c in 0 until grid.childCount) {
                    val child = grid.getChildAt(c)
                    val vh = grid.getChildViewHolder(child)
                    if (vh is TvHistoryCardHolder) {
                        val pos = grid.getChildAdapterPosition(child)
                        if (pos in nextEntries.indices) {
                            vh.bound = nextEntries[pos]
                        }
                    }
                }
            }
        }

        fun replaceEntries(
            nextEntries: List<WatchHistory.Entry>?,
            nextTicket: Int,
            nextProfile: TvHistoryPage.HistoryOpenProfile?
        ) {
            replaceEntries(nextEntries, nextTicket, nextProfile, false)
        }

        fun replaceEntries(
            nextEntries: List<WatchHistory.Entry>?,
            nextTicket: Int,
            nextProfile: TvHistoryPage.HistoryOpenProfile?,
            stageRowOne: Boolean
        ) {
            entries = nextEntries
            pageTicket = nextTicket
            profile = nextProfile
            deferredPosters.clear()
            readyPosterApplyQueue.clear()
            readyPosterDrainScheduled = false
            firstFrameRendered = false
            prewarmMode = false
            val initialColdBatch = 1
            if (stageRowOne && nextEntries != null && nextEntries.size > initialColdBatch) {
                visibleLimit = initialColdBatch
                stagingRows = true
            } else {
                visibleLimit = Int.MAX_VALUE
                stagingRows = false
            }
            notifyDataSetChanged()
        }

        fun finishStagingImmediately() {
            if (!stagingRows) return
            val total = entries?.size ?: 0
            val prev = min(total, visibleLimit)
            stagingRows = false
            visibleLimit = Int.MAX_VALUE
            if (total > prev) {
                notifyItemRangeInserted(prev, total - prev)
            }
        }

        fun replaceEntriesForPrewarm(nextEntries: List<WatchHistory.Entry>?, nextTicket: Int) {
            entries = nextEntries
            pageTicket = nextTicket
            profile = null
            deferredPosters.clear()
            readyPosterApplyQueue.clear()
            readyPosterDrainScheduled = false
            firstFrameRendered = false
            prewarmMode = true
            visibleLimit = Int.MAX_VALUE
            stagingRows = false
            notifyDataSetChanged()
        }

        fun queueDeferredPoster(h: TvHistoryCardHolder, seq: Int, url: String?) {
            queueDeferredPoster(h, seq, url, null)
        }

        fun queueDeferredPoster(
            h: TvHistoryCardHolder,
            seq: Int,
            url: String?,
            readyBitmap: Bitmap?
        ) {
            if (url.isNullOrEmpty() && readyBitmap == null) return
            if (firstFrameRendered) {
                applyOrDispatchPoster(h, seq, url, readyBitmap)
            } else {
                deferredPosters.add(PendingPosterLoad(h, seq, url, readyBitmap))
            }
        }

        fun flushDeferredPosters(grid: RecyclerView?) {
            activeGridRef = if (grid != null) WeakReference(grid) else null
            firstFrameRendered = true
            if (stagingRows && grid != null) {
                scheduleRowHydrationStep(grid, pageTicket)
                return
            } else if (stagingRows) {
                finishStagingImmediately()
            }
            drainDeferredPostersNow(grid)
        }

        private fun drainDeferredPostersNow(grid: RecyclerView?) {
            if (deferredPosters.isEmpty()) return
            val batch = ArrayList(deferredPosters)
            deferredPosters.clear()
            val waveSize = 1
            if (grid != null) {
                scheduleDeferredWave(grid, batch, 0, waveSize)
            } else {
                for (item in batch) {
                    applyOrDispatchPoster(item.holder, item.bindSeq, item.url, item.readyBitmap)
                }
            }
        }

        private fun scheduleRowHydrationStep(grid: RecyclerView, expectedTicket: Int) {
            grid.postDelayed(
                {
                    if (!stagingRows || a.isFinishing || a.generation != expectedTicket) return@postDelayed
                    val total = entries?.size ?: 0
                    val prev = min(total, visibleLimit)
                    if (prev >= total) {
                        stagingRows = false
                        visibleLimit = Int.MAX_VALUE
                        drainDeferredPostersNow(grid)
                        return@postDelayed
                    }
                    val targetRowOne = min(total, columns)
                    val targetRowTwo = min(total, columns * 2)
                    if (prev < targetRowOne) {
                        val next = min(targetRowOne, prev + 1)
                        visibleLimit = next
                        notifyItemRangeInserted(prev, next - prev)
                        scheduleRowHydrationStep(grid, expectedTicket)
                    } else if (prev < targetRowTwo) {
                        val next = min(targetRowTwo, prev + 1)
                        visibleLimit = next
                        notifyItemRangeInserted(prev, next - prev)
                        scheduleRowHydrationStep(grid, expectedTicket)
                    } else {
                        stagingRows = false
                        visibleLimit = Int.MAX_VALUE
                        notifyItemRangeInserted(prev, total - prev)
                        grid.postDelayed(
                            {
                                if (!a.isFinishing && a.generation == expectedTicket) {
                                    drainDeferredPostersNow(grid)
                                }
                            },
                            56L
                        )
                    }
                },
                42L
            )
        }

        private fun scheduleDeferredWave(
            grid: RecyclerView,
            batch: List<PendingPosterLoad>,
            start: Int,
            waveSize: Int
        ) {
            grid.postDelayed(
                {
                    if (a.isFinishing || a.generation != pageTicket) return@postDelayed
                    val end = min(batch.size, start + waveSize)
                    for (i in start until end) {
                        val item = batch[i]
                        applyOrDispatchPoster(item.holder, item.bindSeq, item.url, item.readyBitmap)
                    }
                    if (end < batch.size) {
                        scheduleDeferredWave(grid, batch, end, waveSize)
                    }
                },
                52L
            )
        }

        private fun enqueueReadyPosterApply(h: TvHistoryCardHolder, seq: Int, bmp: Bitmap?) {
            if (h.bindSeq != seq || bmp == null || bmp.isRecycled) return
            readyPosterApplyQueue.add(PendingPosterLoad(h, seq, "", bmp))
            if (readyPosterDrainScheduled) return
            readyPosterDrainScheduled = true
            val grid = activeGridRef?.get()
            val drain =
                object : Runnable {
                    override fun run() {
                        readyPosterDrainScheduled = false
                        if (a.isFinishing || a.generation != pageTicket) {
                            readyPosterApplyQueue.clear()
                            return
                        }
                        var applied = 0
                        while (readyPosterApplyQueue.isNotEmpty() && applied < 1) {
                            val next = readyPosterApplyQueue.removeAt(0)
                            if (next.holder.bindSeq == next.bindSeq &&
                                next.readyBitmap != null &&
                                !next.readyBitmap.isRecycled
                            ) {
                                next.holder.card.setPosterBitmap(next.readyBitmap)
                                applied++
                            }
                        }
                        if (readyPosterApplyQueue.isNotEmpty()) {
                            readyPosterDrainScheduled = true
                            val g = activeGridRef?.get()
                            if (g != null && g.isAttachedToWindow) {
                                g.postDelayed(this, 52L)
                            } else {
                                a.ui.postDelayed(this, 52L)
                            }
                        }
                    }
                }
            if (grid != null && grid.isAttachedToWindow) {
                grid.postDelayed(drain, 52L)
            } else {
                a.ui.postDelayed(drain, 52L)
            }
        }

        private fun applyOrDispatchPoster(
            h: TvHistoryCardHolder,
            seq: Int,
            url: String?,
            readyBitmap: Bitmap?
        ) {
            if (h.bindSeq != seq) return
            if (readyBitmap != null && !readyBitmap.isRecycled) {
                h.card.setPosterBitmap(readyBitmap)
                return
            }
            dispatchPosterLoad(h, seq, url)
        }

        private fun dispatchPosterLoad(h: TvHistoryCardHolder, seq: Int, url: String?) {
            if (url.isNullOrEmpty() || h.bindSeq != seq) return
            ImageLoader.loadPosterBitmap(a, url, theme.artW, theme.artH, pageTicket) { bmp ->
                if (h.bindSeq == seq && bmp != null && !bmp.isRecycled) {
                    enqueueReadyPosterApply(h, seq, bmp)
                }
            }
        }

        override fun getItemCount(): Int {
            val n = entries?.size ?: 0
            return min(n, visibleLimit)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TvHistoryCardHolder {
            val t0 = SystemClock.elapsedRealtimeNanos()
            val holder = TvHistoryPage.createTvHistoryCardHolder(a, theme)
            profile?.let {
                it.holdersCreated++
                it.createHoldersTotalNs += (SystemClock.elapsedRealtimeNanos() - t0)
            }
            return holder
        }

        override fun onBindViewHolder(h: TvHistoryCardHolder, i: Int) {
            val list = entries
            if (list == null || i < 0 || i >= list.size) return
            val t0 = SystemClock.elapsedRealtimeNanos()
            val e = list[i]
            val card = h.card
            h.bound = e
            val seq = ++h.bindSeq
            card.tag = "history:${e.key()}"
            val titleText = if (e.title.isNullOrEmpty()) "未命名影片" else e.title
            val fallbackText = if (e.title.isNullOrEmpty()) "影片" else e.title
            val ep = e.episode?.trim() ?: ""
            val ratio =
                if (e.complete()) {
                    1f
                } else if (e.duration > 0) {
                    max(0.04f, min(1f, e.position.toFloat() / e.duration.toFloat()))
                } else if (e.position > 0) {
                    0.18f
                } else {
                    0f
                }
            val fillPx = if (ratio > 0f) max(a.dp(4f), (theme.barInnerW * ratio).roundToInt()) else 0

            val p0 = SystemClock.elapsedRealtimeNanos()
            val cached = ImageLoader.cachedPosterBitmap(a, e.poster, theme.artW, theme.artH)
            profile?.let { it.posterCacheHitTotalNs += (SystemClock.elapsedRealtimeNanos() - p0) }
            val subSummary = TvHistoryPage.historyTimeSummary(e)
            val progBadge = TvHistoryPage.historyProgressBadge(e)
            val cacheKey =
                TvHistoryPage.historyCardTextCacheKey(e, theme, titleText, ep, subSummary, progBadge)
            val hasPosterUrl = !e.poster.isNullOrEmpty()
            val deferColdBitmap = prewarmMode || (!firstFrameRendered && cached != null)
            card.bindData(
                i,
                profile,
                cacheKey,
                fallbackText,
                titleText,
                subSummary,
                ep,
                progBadge,
                fillPx,
                if (deferColdBitmap) null else cached,
                hasPosterUrl
            )
            if (!prewarmMode) {
                if (deferColdBitmap) {
                    profile?.let { it.posterDeferredCount++ }
                    queueDeferredPoster(h, seq, e.poster, cached)
                } else if (cached != null) {
                    profile?.let { it.posterCacheHits++ }
                } else if (!e.poster.isNullOrEmpty()) {
                    profile?.let { it.posterDeferredCount++ }
                    queueDeferredPoster(h, seq, e.poster, null)
                }
                if (i == 0) a.tvInitialFocus = card
            }
            profile?.let {
                it.holdersBound++
                it.bindHoldersTotalNs += (SystemClock.elapsedRealtimeNanos() - t0)
            }
        }

        override fun onViewRecycled(h: TvHistoryCardHolder) {
            h.bindSeq++
            h.bound = null
            h.card.stopFocusSpring()
            h.card.setPosterBitmap(null)
            h.card.openProfile = null
            h.card.hasDrawnOnce = false
        }
    }
}
