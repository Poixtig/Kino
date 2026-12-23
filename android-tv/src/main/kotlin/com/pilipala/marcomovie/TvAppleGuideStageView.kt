// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Pure-vector 60fps animated Apple TV (tvOS) interactive demonstration stage.
 */
class TvAppleGuideStageView(context: Context, private val zh: Boolean) : View(context) {

    class ChapterInfo(
        @JvmField val index: Int,
        @JvmField val buttonKey: String,
        @JvmField val chipLabel: String,
        @JvmField val headline: String,
        @JvmField val detail: String,
    )

    fun interface OnChapterChangedListener {
        fun onChapterChanged(info: ChapterInfo)
    }

    private var mode: Int = MODE_PLAYER_SHOWCASE
    private var chapter: Int = 0
    private var chapterPhase: Float = 0.25f
    private var autoCycle: Boolean = true
    private var reduceMotion: Boolean = false
    private var listener: OnChapterChangedListener? = null

    private val spotlightIdx = MotionSpring(0f, 18f, 0.004f)
    private var loopStep: MotionLoop.Step? = null

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stageRect = RectF()
    private val remoteRect = RectF()
    private val tempRect = RectF()
    private val dockRect = RectF()
    private val pillRect = RectF()
    private val calloutRect = RectF()
    private var screenBgShader: LinearGradient? = null
    private var lastShaderW: Float = -1f
    private var lastShaderH: Float = -1f

    init {
        strokePaint.style = Paint.Style.STROKE
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        isFocusable = false
        isClickable = false
    }

    fun setMode(nextMode: Int) {
        mode = nextMode
        invalidate()
    }

    fun setReducedMotion(reduced: Boolean) {
        reduceMotion = reduced
        if (reduced) {
            stopLoop()
            chapterPhase = 0.55f
            spotlightIdx.snap(chapter.toFloat())
        } else if (isAttachedToWindow) {
            startLoop()
        }
        invalidate()
    }

    fun setAutoCycle(auto: Boolean) {
        autoCycle = auto
    }

    fun setOnChapterChangedListener(l: OnChapterChangedListener?) {
        listener = l
    }

    fun getChapter(): Int = chapter

    fun setChapter(nextChapter: Int) {
        val clamped = ((nextChapter % PLAYER_CHAPTER_COUNT) + PLAYER_CHAPTER_COUNT) % PLAYER_CHAPTER_COUNT
        val changed = clamped != chapter
        chapter = clamped
        chapterPhase = if (reduceMotion) 0.55f else 0.06f
        if (reduceMotion) {
            spotlightIdx.snap(clamped.toFloat())
        } else {
            spotlightIdx.target(clamped.toFloat())
        }
        if (changed) {
            listener?.onChapterChanged(getPlayerChapter(chapter, zh))
        }
        invalidate()
    }

    fun stepChapter(delta: Int): Int {
        setChapter(chapter + delta)
        return chapter
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!reduceMotion) startLoop()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility == VISIBLE && isAttachedToWindow && !reduceMotion) {
            startLoop()
        } else {
            stopLoop()
        }
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    private fun startLoop() {
        if (loopStep != null || reduceMotion) return
        val step =
            MotionLoop.Step { dt ->
                if (!isAttachedToWindow || visibility != VISIBLE || reduceMotion) {
                    loopStep = null
                    return@Step false
                }
                chapterPhase += dt / CHAPTER_DURATION_SEC
                if (chapterPhase >= 1f) {
                    chapterPhase -= 1f
                    if (autoCycle && mode == MODE_PLAYER_SHOWCASE) {
                        chapter = (chapter + 1) % PLAYER_CHAPTER_COUNT
                        spotlightIdx.target(chapter.toFloat())
                        listener?.onChapterChanged(getPlayerChapter(chapter, zh))
                    }
                }
                spotlightIdx.step(dt)
                invalidate()
                true
            }
        loopStep = step
        MotionLoop.add(step)
    }

    private fun stopLoop() {
        val step = loopStep
        if (step != null) {
            MotionLoop.remove(step)
            loopStep = null
        }
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 8 || h <= 8) return

        val pad = dp(4f)
        val gap = dp(14f)
        val remoteW = min(dp(116f), max(dp(74f), w * 0.24f))
        val stageW = max(dp(120f), w - pad * 2f - remoteW - gap)

        stageRect.set(pad, pad, pad + stageW, h - pad)
        remoteRect.set(stageRect.right + gap, pad, w - pad, h - pad)

        if (lastShaderW != stageW || lastShaderH != stageRect.height() || screenBgShader == null) {
            lastShaderW = stageW
            lastShaderH = stageRect.height()
            screenBgShader =
                LinearGradient(
                    stageRect.left,
                    stageRect.top,
                    stageRect.right,
                    stageRect.bottom,
                    intArrayOf(0xff16161a.toInt(), 0xff1e1e22.toInt(), 0xff0e0e11.toInt()),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
        }

        if (mode == MODE_HOME_SEARCH) {
            drawHomeSearchStage(canvas)
        } else {
            drawPlayerShowcaseStage(canvas)
        }
        drawSiriRemote(canvas)
    }

    private fun drawStageBackdrop(canvas: Canvas, r: Float) {
        fillPaint.shader = screenBgShader
        fillPaint.style = Paint.Style.FILL
        canvas.drawRoundRect(stageRect, r, r, fillPaint)
        fillPaint.shader = null

        strokePaint.color = 0x36ffffff
        strokePaint.strokeWidth = max(1f, dp(1f))
        canvas.drawRoundRect(stageRect, r, r, strokePaint)
    }

    private fun drawHomeSearchStage(canvas: Canvas) {
        val r = dp(12f)
        drawStageBackdrop(canvas, r)

        val inset = dp(10f)
        val navH = dp(18f)
        pillRect.set(
            stageRect.left + inset,
            stageRect.top + inset,
            stageRect.right - inset,
            stageRect.top + inset + navH,
        )
        fillPaint.color = 0x9a16161a.toInt()
        canvas.drawRoundRect(pillRect, navH * 0.5f, navH * 0.5f, fillPaint)
        strokePaint.color = 0x34ffffff
        strokePaint.strokeWidth = max(1f, dp(0.8f))
        canvas.drawRoundRect(pillRect, navH * 0.5f, navH * 0.5f, strokePaint)

        val glide = min(1f, max(0f, chapterPhase * 3.2f))
        val pillW = pillRect.width() * 0.2f
        val lensX = pillRect.left + dp(4f) + glide * pillW * 1.15f
        tempRect.set(lensX, pillRect.top + dp(2f), lensX + pillW, pillRect.bottom - dp(2f))
        fillPaint.color = 0x52f6f6f9
        canvas.drawRoundRect(tempRect, navH * 0.45f, navH * 0.45f, fillPaint)

        val bodyTop = pillRect.bottom + dp(8f)
        val kbdW = stageRect.width() * 0.44f
        tempRect.set(
            stageRect.left + inset,
            bodyTop,
            stageRect.left + inset + kbdW,
            stageRect.bottom - inset,
        )
        fillPaint.color = 0x660e0e11
        canvas.drawRoundRect(tempRect, dp(8f), dp(8f), fillPaint)

        val chipActive = chapterPhase >= 0.42f
        pillRect.set(
            tempRect.left + dp(6f),
            tempRect.top + dp(6f),
            tempRect.right - dp(6f),
            tempRect.top + dp(20f),
        )
        fillPaint.color = if (chipActive) 0xfff5f5f7.toInt() else 0x2cffffff
        canvas.drawRoundRect(pillRect, dp(7f), dp(7f), fillPaint)
        textPaint.textSize = dp(8.5f)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.color = if (chipActive) 0xff16161a.toInt() else 0xffe5e5e8.toInt()
        canvas.drawText(
            if (zh) "联想：长相思 (▲ 直达)" else "Suggestion: CXS (1x UP)",
            pillRect.centerX(),
            pillRect.centerY() + dp(3f),
            textPaint,
        )

        val keyTop = pillRect.bottom + dp(6f)
        val keyW = (tempRect.width() - dp(16f)) / 4f
        val keyH = max(dp(10f), (tempRect.bottom - keyTop - dp(10f)) / 2f)
        val activeKey =
            when {
                chapterPhase < 0.18f -> 1
                chapterPhase < 0.30f -> 2
                chapterPhase < 0.42f -> 3
                else -> -1
            }
        for (idx in 0 until 8) {
            val row = idx / 4
            val col = idx % 4
            val kx = tempRect.left + dp(6f) + col * (keyW + dp(1.5f))
            val ky = keyTop + row * (keyH + dp(2f))
            pillRect.set(kx, ky, kx + keyW, ky + keyH)
            val lit = idx == activeKey
            fillPaint.color = if (lit) TvDesignTokens.FOCUS_FILL_PEARL else TvDesignTokens.SURFACE_GLASS_LOW
            canvas.drawRoundRect(pillRect, dp(4f), dp(4f), fillPaint)
            textPaint.textSize = dp(8f)
            textPaint.color = if (lit) TvDesignTokens.TEXT_ON_FOCUS else TvDesignTokens.TEXT_SECONDARY
            canvas.drawText(
                HOME_KEYS[idx],
                pillRect.centerX(),
                pillRect.centerY() + dp(2.8f),
                textPaint,
            )
        }

        val gridLeft = tempRect.right + dp(8f)
        val cardW = (stageRect.right - inset - gridLeft - dp(6f)) / 2f
        for (c in 0 until 2) {
            val cx = gridLeft + c * (cardW + dp(6f))
            tempRect.set(cx, bodyTop, cx + cardW, stageRect.bottom - inset)
            fillPaint.color = if (c == 0 && chipActive) 0x44ffffff else 0x22ffffff
            canvas.drawRoundRect(tempRect, dp(8f), dp(8f), fillPaint)
            if (c == 0 && chipActive) {
                strokePaint.color = 0xf4ffffff.toInt()
                strokePaint.strokeWidth = dp(1.5f)
                canvas.drawRoundRect(tempRect, dp(8f), dp(8f), strokePaint)
            }
        }
    }

    private fun drawPlayerShowcaseStage(canvas: Canvas) {
        val r = dp(14f)
        drawStageBackdrop(canvas, r)

        val inset = dp(10f)
        tempRect.set(
            stageRect.left + inset,
            stageRect.top + inset,
            stageRect.right - inset,
            stageRect.top + inset + dp(20f),
        )

        pillRect.set(tempRect.left, tempRect.top, tempRect.left + dp(28f), tempRect.top + dp(16f))
        fillPaint.color = TvDesignTokens.SURFACE_GLASS_HIGH
        canvas.drawRoundRect(pillRect, dp(4.5f), dp(4.5f), fillPaint)
        strokePaint.color = TvDesignTokens.STROKE_SPECULAR
        strokePaint.strokeWidth = max(1f, dp(0.75f))
        canvas.drawRoundRect(pillRect, dp(4.5f), dp(4.5f), strokePaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = dp(8.5f)
        textPaint.color = TvDesignTokens.TEXT_PRIMARY
        canvas.drawText("4K", pillRect.centerX(), pillRect.centerY() + dp(3f), textPaint)

        pillRect.set(
            pillRect.right + dp(5f),
            tempRect.top,
            pillRect.right + dp(72f),
            tempRect.top + dp(16f),
        )
        fillPaint.color = TvDesignTokens.SURFACE_GLASS_MID
        canvas.drawRoundRect(pillRect, dp(4.5f), dp(4.5f), fillPaint)
        strokePaint.color = TvDesignTokens.STROKE_HAIRLINE
        canvas.drawRoundRect(pillRect, dp(4.5f), dp(4.5f), strokePaint)
        textPaint.color = TvDesignTokens.TEXT_PRIMARY
        canvas.drawText("DV · ATMOS", pillRect.centerX(), pillRect.centerY() + dp(3f), textPaint)

        when (chapter) {
            2 -> {
                textPaint.textAlign = Paint.Align.LEFT
                textPaint.textSize = dp(10f)
                for (row in 0 until 2) {
                    val speedOffset = (chapterPhase + row * 0.42f) % 1f
                    val dx = stageRect.right - inset - speedOffset * (stageRect.width() - dp(70f))
                    val dy = stageRect.top + dp(46f + row * 18f)
                    textPaint.color = if (row == 0) 0xeef9f9fc.toInt() else 0xc8f5f5f7.toInt()
                    canvas.drawText(
                        if (row == 0) {
                            if (zh) "高能名场面 · 杜比视界画质绝了" else "Crisp Dolby Vision frame!"
                        } else {
                            if (zh) "前方高能注意！" else "Amazing cinematography"
                        },
                        max(stageRect.left + inset, dx),
                        dy,
                        textPaint,
                    )
                }
            }
            4 -> {
                val pW = dp(104f)
                val pH = dp(24f)
                pillRect.set(
                    stageRect.right - inset - pW,
                    stageRect.bottom - dp(76f),
                    stageRect.right - inset,
                    stageRect.bottom - dp(76f) + pH,
                )
                fillPaint.color = TvDesignTokens.GLASS_PANEL_CINEMA_TOP
                canvas.drawRoundRect(pillRect, pH * 0.5f, pH * 0.5f, fillPaint)
                strokePaint.color = TvDesignTokens.STROKE_STRONG
                strokePaint.strokeWidth = dp(1f)
                canvas.drawRoundRect(pillRect, pH * 0.5f, pH * 0.5f, strokePaint)
                val sec = max(1, 3 - (chapterPhase * 3f).toInt())
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.textSize = dp(9.5f)
                textPaint.color = TvDesignTokens.TEXT_PRIMARY
                canvas.drawText(
                    if (zh) "${sec}s 自动跳过片头" else "Skip Intro ${sec}s",
                    pillRect.centerX(),
                    pillRect.centerY() + dp(3.3f),
                    textPaint,
                )
            }
            5 -> {
                val longHold = chapterPhase in 0.35f..0.90f
                val cW = dp(if (longHold) 132f else 96f)
                val cH = dp(24f)
                pillRect.set(
                    stageRect.centerX() - cW * 0.5f,
                    stageRect.top + dp(34f),
                    stageRect.centerX() + cW * 0.5f,
                    stageRect.top + dp(34f) + cH,
                )
                fillPaint.color = 0xdc1e1e22.toInt()
                canvas.drawRoundRect(pillRect, cH * 0.5f, cH * 0.5f, fillPaint)
                strokePaint.color = if (longHold) 0xfff5f5f7.toInt() else 0x54ffffff
                strokePaint.strokeWidth = dp(1.1f)
                canvas.drawRoundRect(pillRect, cH * 0.5f, cH * 0.5f, strokePaint)
                textPaint.textAlign = Paint.Align.CENTER
                textPaint.textSize = dp(9.5f)
                textPaint.color = if (longHold) 0xfff5f5f7.toInt() else 0xfff5f5f7.toInt()
                val label =
                    if (longHold) {
                        if (zh) "⏩ ×4.0 加速预览" else "⏩ 4.0× Scrub"
                    } else {
                        if (zh) "+15s 快进" else "+15s Seek"
                    }
                canvas.drawText(label, pillRect.centerX(), pillRect.centerY() + dp(3.2f), textPaint)
            }
        }

        val dockH = dp(40f)
        dockRect.set(
            stageRect.left + inset,
            stageRect.bottom - inset - dockH,
            stageRect.right - inset,
            stageRect.bottom - inset,
        )
        fillPaint.color = 0xd41e1e22.toInt()
        canvas.drawRoundRect(dockRect, dp(12f), dp(12f), fillPaint)
        strokePaint.color = 0x38ffffff
        strokePaint.strokeWidth = max(1f, dp(1f))
        canvas.drawRoundRect(dockRect, dp(12f), dp(12f), strokePaint)

        val progRatio =
            if (chapter == 5) {
                if (chapterPhase < 0.35f) {
                    0.32f + 0.08f * (chapterPhase / 0.35f)
                } else {
                    0.40f + 0.46f * min(1f, (chapterPhase - 0.35f) / 0.55f)
                }
            } else {
                0.28f + 0.1f * chapter
            }
        val barLeft = dockRect.left + dp(10f)
        val barRight = dockRect.right - dp(10f)
        val barY = dockRect.top + dp(7f)
        fillPaint.color = 0x38ffffff
        pillRect.set(barLeft, barY, barRight, barY + dp(2.8f))
        canvas.drawRoundRect(pillRect, dp(1.4f), dp(1.4f), fillPaint)
        fillPaint.color = if (chapter == 5) 0xfff5f5f7.toInt() else 0xfff5f5f7.toInt()
        pillRect.set(
            barLeft,
            barY,
            barLeft + (barRight - barLeft) * min(0.95f, progRatio),
            barY + dp(2.8f),
        )
        canvas.drawRoundRect(pillRect, dp(1.4f), dp(1.4f), fillPaint)

        val rowTop = dockRect.top + dp(13f)
        val cellGap = dp(5f)
        val innerW = dockRect.width() - dp(16f) - cellGap * (PLAYER_CHAPTER_COUNT - 1)
        val cellW = innerW / PLAYER_CHAPTER_COUNT
        val cellH = dp(21f)
        val labels = if (zh) DOCK_LABELS_ZH else DOCK_LABELS_EN
        for (i in 0 until PLAYER_CHAPTER_COUNT) {
            val cx = dockRect.left + dp(8f) + i * (cellW + cellGap)
            val active = i == chapter
            pillRect.set(cx, rowTop, cx + cellW, rowTop + cellH)
            if (active) {
                pillRect.inset(-dp(1f), -dp(1f))
                fillPaint.color = 0xfff5f5f7.toInt()
                canvas.drawRoundRect(pillRect, cellH * 0.5f, cellH * 0.5f, fillPaint)
            } else {
                fillPaint.color = 0x22ffffff
                canvas.drawRoundRect(pillRect, cellH * 0.5f, cellH * 0.5f, fillPaint)
            }
            textPaint.textAlign = Paint.Align.CENTER
            textPaint.textSize = dp(8.5f)
            textPaint.color = if (active) 0xff16161a.toInt() else 0xd0e9e9ec.toInt()
            canvas.drawText(labels[i], pillRect.centerX(), pillRect.centerY() + dp(3f), textPaint)
        }

        val spotCenterX =
            dockRect.left + dp(8f) + spotlightIdx.value * (cellW + cellGap) + cellW * 0.5f
        val info = getPlayerChapter(chapter, zh)
        val callW = dp(92f)
        val cl =
            max(
                stageRect.left + inset,
                min(stageRect.right - inset - callW, spotCenterX - callW * 0.5f),
            )
        calloutRect.set(cl, dockRect.top - dp(26f), cl + callW, dockRect.top - dp(6f))
        fillPaint.color = TvDesignTokens.FOCUS_FILL_PEARL
        canvas.drawRoundRect(calloutRect, dp(10f), dp(10f), fillPaint)
        strokePaint.color = TvDesignTokens.FOCUS_RIM_WHITE
        strokePaint.strokeWidth = max(1f, dp(0.85f))
        canvas.drawRoundRect(calloutRect, dp(10f), dp(10f), strokePaint)
        textPaint.textSize = dp(8.8f)
        textPaint.color = TvDesignTokens.TEXT_ON_FOCUS
        canvas.drawText(
            info.chipLabel,
            calloutRect.centerX(),
            calloutRect.centerY() + dp(3f),
            textPaint,
        )
    }

    private fun drawSiriRemote(canvas: Canvas) {
        val w = remoteRect.width()
        val h = remoteRect.height()
        val bodyW = min(w * 0.88f, max(dp(58f), h * 0.44f))
        val bodyH = min(h * 0.94f, dp(174f))
        val cx = remoteRect.centerX()
        val cy = remoteRect.centerY()
        tempRect.set(cx - bodyW * 0.5f, cy - bodyH * 0.5f, cx + bodyW * 0.5f, cy + bodyH * 0.5f)

        val radius = bodyW * 0.24f
        fillPaint.color = 0xff1e1e22.toInt()
        canvas.drawRoundRect(tempRect, radius, radius, fillPaint)
        strokePaint.color = 0x66e9e9ec
        strokePaint.strokeWidth = dp(1.25f)
        canvas.drawRoundRect(tempRect, radius, radius, strokePaint)

        val ringR = bodyW * 0.34f
        val ringCx = tempRect.centerX()
        val ringCy = tempRect.top + dp(12f) + ringR
        fillPaint.color = 0xff16161a.toInt()
        canvas.drawCircle(ringCx, ringCy, ringR, fillPaint)
        strokePaint.color = 0x48ffffff
        strokePaint.strokeWidth = dp(1f)
        canvas.drawCircle(ringCx, ringCy, ringR, strokePaint)

        var pressRight = false
        var pressUp = false
        var pressOk = false
        var longHold = false
        if (mode == MODE_HOME_SEARCH) {
            pressUp = chapterPhase >= 0.40f && chapterPhase < 0.72f
            pressOk = chapterPhase >= 0.72f
        } else if (chapter == 5) {
            pressRight = chapterPhase < 0.90f
            longHold = chapterPhase in 0.35f..0.90f
        } else {
            pressRight = chapterPhase < 0.45f
            pressOk = chapterPhase in 0.45f..0.82f
        }

        val pulse = 0.5f + 0.5f * sin(chapterPhase * PI * 6.0).toFloat()
        if (pressRight) {
            val px = ringCx + ringR * 0.64f
            val py = ringCy
            fillPaint.color = if (longHold) 0xccf5f5f7.toInt() else 0x70f5f5f7
            canvas.drawCircle(px, py, dp(if (longHold) 7f + pulse * 3f else 6.5f), fillPaint)
            if (longHold) {
                strokePaint.color = 0xfff5f5f7.toInt()
                strokePaint.strokeWidth = dp(2f)
                val arcProgress = min(1f, (chapterPhase - 0.35f) / 0.55f)
                pillRect.set(
                    ringCx - ringR - dp(3f),
                    ringCy - ringR - dp(3f),
                    ringCx + ringR + dp(3f),
                    ringCy + ringR + dp(3f),
                )
                canvas.drawArc(pillRect, -45f, 360f * arcProgress, false, strokePaint)
            }
        }
        if (pressUp) {
            val px = ringCx
            val py = ringCy - ringR * 0.64f
            fillPaint.color = 0x99f5f5f7.toInt()
            canvas.drawCircle(px, py, dp(6.5f + pulse * 2f), fillPaint)
        }

        fillPaint.color = 0x88ffffff.toInt()
        canvas.drawCircle(ringCx, ringCy - ringR * 0.66f, dp(1.5f), fillPaint)
        canvas.drawCircle(ringCx, ringCy + ringR * 0.66f, dp(1.5f), fillPaint)
        fillPaint.color = if (pressRight) 0xffffffff.toInt() else 0x88ffffff.toInt()
        canvas.drawCircle(ringCx + ringR * 0.66f, ringCy, dp(1.8f), fillPaint)
        fillPaint.color = 0x88ffffff.toInt()
        canvas.drawCircle(ringCx - ringR * 0.66f, ringCy, dp(1.5f), fillPaint)

        val okR = ringR * 0.38f
        fillPaint.color = if (pressOk) 0xfff5f5f7.toInt() else 0xff1e1e22.toInt()
        canvas.drawCircle(ringCx, ringCy, okR, fillPaint)
        strokePaint.color = if (pressOk) 0xfff5f5f7.toInt() else 0x44ffffff
        strokePaint.strokeWidth = dp(if (pressOk) 1.5f else 0.9f)
        canvas.drawCircle(ringCx, ringCy, okR, strokePaint)
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.textSize = dp(6.5f)
        textPaint.color = if (pressOk) 0xff16161a.toInt() else 0xb0ffffff.toInt()
        canvas.drawText("OK", ringCx, ringCy + dp(2.3f), textPaint)

        val subY = ringCy + ringR + dp(18f)
        val subR = max(dp(7f), bodyW * 0.14f)
        val subDx = bodyW * 0.20f
        fillPaint.color = 0xff16161a.toInt()
        canvas.drawCircle(ringCx - subDx, subY, subR, fillPaint)
        canvas.drawCircle(ringCx + subDx, subY, subR, fillPaint)
        strokePaint.color = 0x36ffffff
        strokePaint.strokeWidth = dp(0.8f)
        canvas.drawCircle(ringCx - subDx, subY, subR, strokePaint)
        canvas.drawCircle(ringCx + subDx, subY, subR, strokePaint)
        textPaint.textSize = dp(7f)
        textPaint.color = 0xa0e7e7ea.toInt()
        canvas.drawText("‹", ringCx - subDx, subY + dp(2.5f), textPaint)
        canvas.drawText("☰", ringCx + subDx, subY + dp(2.5f), textPaint)

        textPaint.textSize = dp(8.5f)
        textPaint.color = 0xcce9e9ec.toInt()
        val hint =
            when {
                mode == MODE_HOME_SEARCH -> if (zh) "遥控 1× ▲ 直达联想" else "1x UP -> Suggestions"
                chapter == 5 ->
                    if (longHold) {
                        if (zh) "长按 ▶ 加速预览" else "Hold ▶ to Scrub"
                    } else {
                        if (zh) "短按 ▶ +15s" else "Tap ▶ +15s"
                    }
                else -> if (zh) "◀▶ 切换 · OK 选用" else "◀▶ Select · OK"
            }
        canvas.drawText(
            hint,
            cx,
            min(remoteRect.bottom - dp(2f), tempRect.bottom + dp(11f)),
            textPaint,
        )
    }

    companion object {
        const val MODE_HOME_SEARCH: Int = 0
        const val MODE_PLAYER_SHOWCASE: Int = 1
        const val PLAYER_CHAPTER_COUNT: Int = 6
        private const val CHAPTER_DURATION_SEC: Float = 4.0f

        private val DOCK_LABELS_ZH = arrayOf("选集", "解码", "弹幕", "音字", "跳过", "快进")
        private val DOCK_LABELS_EN = arrayOf("Eps", "Dec", "Danmu", "Sub", "Skip", "Seek")
        private val HOME_KEYS = arrayOf("A", "C", "X", "S", "Q", "Y", "N", "Z")

        @JvmStatic
        fun getPlayerChapter(index: Int, zh: Boolean): ChapterInfo {
            val i = ((index % PLAYER_CHAPTER_COUNT) + PLAYER_CHAPTER_COUNT) % PLAYER_CHAPTER_COUNT
            if (zh) {
                return when (i) {
                    0 ->
                        ChapterInfo(
                            0,
                            "episodes",
                            "选集 / 换源",
                            "选集与无缝切换线路",
                            "底部点击「选集」或「线路」，无需退出即可秒切剧集与高清晰度来源。",
                        )
                    1 ->
                        ChapterInfo(
                            1,
                            "decoder",
                            "解码 / 内核",
                            "硬解、软解与内核切换",
                            "遇到黑屏、卡顿或音画不同步时，打开「更多 / 解码」一键切 Media3 或 MPV。",
                        )
                    2 ->
                        ChapterInfo(
                            2,
                            "danmaku",
                            "弹幕",
                            "实时弹幕与样式调节",
                            "随时开关弹幕并匹配弹幕源，支持调整字号、透明度与同屏显示区域。",
                        )
                    3 ->
                        ChapterInfo(
                            3,
                            "tracks",
                            "音轨字幕",
                            "多语字幕、音轨与倍速",
                            "统一开关外挂/内嵌字幕、切换声道音轨，并可在倍速与画面铺满间随时微调。",
                        )
                    4 ->
                        ChapterInfo(
                            4,
                            "skip-intro-tool",
                            "片头 / 定时",
                            "自动跳过片头尾 & 睡眠定时",
                            "在「更多」设置一次片头片尾时间即可全剧自动跳过，并支持定时自动息屏。",
                        )
                    else ->
                        ChapterInfo(
                            5,
                            "play-pause",
                            "遥控手势",
                            "短按 ◀/▶ 步进 · 长按 ◀/▶ 加速拖动",
                            "播放时短按左右键快进/快退 15 秒；长按左右键呼出加速预览胶囊，松手即播、返回取消。",
                        )
                }
            }
            return when (i) {
                0 ->
                    ChapterInfo(
                        0,
                        "episodes",
                        "Episodes",
                        "Episodes & Instant Line Switch",
                        "Switch episodes or backup sources cleanly from the bottom dock without leaving playback.",
                    )
                1 ->
                    ChapterInfo(
                        1,
                        "decoder",
                        "Decoder",
                        "Hardware & Software Decoders",
                        "Open Decoder / More to switch between Media3 and MPV if any stream stutters or goes black.",
                    )
                2 ->
                    ChapterInfo(
                        2,
                        "danmaku",
                        "Danmaku",
                        "Live Danmaku & Appearance",
                        "Toggle danmaku on the fly and customize font scale, opacity, speed, and density.",
                    )
                3 ->
                    ChapterInfo(
                        3,
                        "tracks",
                        "Tracks",
                        "Subtitles, Audio Tracks & Speed",
                        "Switch embedded or external subtitles, multi-language audio tracks, and playback speed.",
                    )
                4 ->
                    ChapterInfo(
                        4,
                        "skip-intro-tool",
                        "Skip / Sleep",
                        "Auto Skip Intro & Sleep Timer",
                        "Mark intro/outro timestamps once to skip automatically across every episode.",
                    )
                else ->
                    ChapterInfo(
                        5,
                        "play-pause",
                        "Remote Seek",
                        "Short Left/Right 15s · Hold to Scrub",
                        "Tap Left/Right for 15s jumps; hold Left/Right for accelerated scrub preview, release to play.",
                    )
            }
        }
    }
}
