// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import com.poixtig.kino.glass.GlassworkSurface
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import com.poixtig.kino.core.KinoAppHost

/**
 * Dynamic, luminous ambient aurora field for TV and Home backdrops.
 */
internal class HomeAmbient(host: KinoAppHost) : View(host.asActivity()) {
    @JvmField val a: KinoAppHost = host
    @JvmField val colors: LruCache<String, IntArray> = LruCache(64)

    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orb1Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orb2Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orb3Paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cacheRenderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cacheDrawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val cacheCrossfadePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dstRect = RectF()
    private var cachedPrevBitmap: Bitmap? = null
    private var cachedCurrBitmap: Bitmap? = null
    private var cachedScratchA: Bitmap? = null
    private var cachedScratchB: Bitmap? = null
    private var cachedBitmapDirty = true

    @JvmField var wanted: ImageView? = null
    @JvmField var pending: Runnable? = null

    @JvmField var left: Int = TvDesignTokens.AMBIENT_DEFAULT_LEFT
    @JvmField var right: Int = TvDesignTokens.AMBIENT_DEFAULT_RIGHT
    @JvmField var applied: Int = 0
    @Volatile @JvmField var strength: Float = 1f
    @Volatile @JvmField var adaptivePosterMode: Boolean = true
    @JvmField var appearanceRevision: Int = 0

    private var startLeft: Int = left
    private var startRight: Int = right
    private var startMid: Int = deriveTertiary(left, right)
    private var targetMid: Int = deriveTertiary(left, right)
    private var curLeft: Int = left
    private var curRight: Int = right
    private var curMid: Int = targetMid
    @JvmField var morphProgress: Float = 1f
    private var phase: Float = 0f
    private var frameAccum: Float = 0f
    private var shadersDirty: Boolean = true
    private var lastBaseW: Int = -1
    private var lastBaseH: Int = -1
    @JvmField var loopRunning: Boolean = false
    private var stagePaused: Boolean = false
    private var navigationPaused: Boolean = false
    private var hasDeferredColors: Boolean = false
    private var deferredLeft: Int = 0
    private var deferredRight: Int = 0
    private var scrollReveal: Float = 1f

    private val driftStep = MotionLoop.Step { dt -> advanceDrift(dt) }

    init {
        tag = "home-ambient"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        applyFromPrefs(false)
    }

    fun followHeroColors(first: Int, second: Int) {
        wanted = null
        val p = pending
        if (p != null) {
            removeCallbacks(p)
            pending = null
        }
        if (!adaptivePosterMode) return
        transition(first, second)
    }

    fun setScrollReveal(reveal: Float) {
        val clamped = max(0f, min(1f, reveal))
        if (abs(clamped - scrollReveal) < 0.004f) return
        scrollReveal = clamped
        alpha = clamped
    }

    private fun advanceDrift(dt: Float): Boolean {
        if (!shouldAnimate()) {
            loopRunning = false
            return false
        }
        val tv = a.isTvMode()
        val morphing = morphProgress < 1f
        if (morphing) {
            morphProgress = min(1f, morphProgress + dt / MORPH_SECONDS)
            val eased = cubicEaseOut(morphProgress)
            curLeft = mix(startLeft, left, eased)
            curRight = mix(startRight, right, eased)
            curMid = mix(startMid, targetMid, eased)
            if (!tv) {
                shadersDirty = true
                if (morphProgress >= 1f && a.hostRootView != null) {
                    GlassworkSurface.invalidateBackdrop(a.hostRootView)
                }
            } else if (morphProgress >= 1f) {
                cachedPrevBitmap = null
            }
        }
        if (tv) {
            invalidate()
            if (morphProgress >= 1f) {
                loopRunning = false
                return false
            }
            return true
        }
        phase += dt
        if (phase > 6283.185f) phase -= 6283.185f
        frameAccum += dt
        val interval = if (morphing) 0.016f else 0.032f
        if (morphing || frameAccum >= interval) {
            frameAccum = 0f
            invalidate()
        }
        return true
    }

    fun applyFromPrefs(animate: Boolean) {
        val mode = effectiveBgMode(a)
        strength =
            if (a.isTvMode()) {
                Prefs.tvAmbientStrength(a.hostPrefs.getInt(Prefs.TV_AMBIENT_PERCENT, 75) ?: 75)
            } else {
                1f
            }
        adaptivePosterMode = (mode == Prefs.BG_MODE_ADAPTIVE)
        if (mode == Prefs.BG_MODE_WALLPAPER || mode == Prefs.BG_MODE_DARK) {
            visibility = GONE
            syncMotionLoop()
            return
        }
        visibility = VISIBLE
        if (mode == Prefs.BG_MODE_GRADIENT) {
            val pair = activeGradientColors(a)
            val c0 = softenAccentForGlow(pair[0])
            val c1 = harmonizeSecondary(c0, softenAccentForGlow(pair[1]))
            if (animate) {
                transition(c0, c1)
            } else {
                snapColors(c0, c1)
            }
        } else {
            shadersDirty = true
            cachedBitmapDirty = true
            invalidate()
            val curWanted = wanted
            if (curWanted != null) posterReady(curWanted)
        }
        syncMotionLoop()
    }

    fun previewCustomColors(leftColor: Int, rightColor: Int) {
        adaptivePosterMode = false
        visibility = VISIBLE
        val c0 = softenAccentForGlow(leftColor)
        val c1 = harmonizeSecondary(c0, softenAccentForGlow(rightColor))
        transition(c0, c1)
        syncMotionLoop()
    }

    fun follow(image: ImageView?) {
        if (wanted === image) return
        wanted = image
        if (adaptivePosterMode && image != null) posterReady(image)
    }

    fun posterReady(image: ImageView?) {
        if (navigationPaused || !adaptivePosterMode || image == null || image !== wanted) return
        val prev = pending
        if (prev != null) removeCallbacks(prev)
        val task =
            Runnable {
                pending = null
                if (!adaptivePosterMode || image !== wanted || !isAttachedToWindow) return@Runnable
                val drawable = image.drawable as? BitmapDrawable ?: return@Runnable
                val bitmap = drawable.bitmap
                if (bitmap == null || bitmap.isRecycled) return@Runnable
                val key = image.tag.toString()
                val cached = colors.get(key)
                if (cached != null) {
                    transition(cached[0], cached[1])
                    return@Runnable
                }
                if (a.isReducedMotion) {
                    val c0 = sample(bitmap, 0)
                    val c1 = harmonizeSecondary(c0, sample(bitmap, 1))
                    colors.put(key, intArrayOf(c0, c1))
                    transition(c0, c1)
                    return@Runnable
                }
                val revision = appearanceRevision
                a.artworkExecutor.execute {
                    try {
                        if (bitmap.isRecycled) return@execute
                        val c0 = sample(bitmap, 0)
                        val c1 = harmonizeSecondary(c0, sample(bitmap, 1))
                        colors.put(key, intArrayOf(c0, c1))
                        post {
                            if (adaptivePosterMode &&
                                image === wanted &&
                                isAttachedToWindow &&
                                revision == appearanceRevision
                            ) {
                                transition(c0, c1)
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        pending = task
        postDelayed(task, if (a.isReducedMotion) 0L else if (a.isTvMode()) 260L else 80L)
    }

    fun setStrength(value: Float) {
        val next = max(0f, min(1f, value))
        if (strength == next) return
        strength = next
        appearanceRevision++
        shadersDirty = true
        cachedBitmapDirty = true
        invalidate()
        syncMotionLoop()
        val curWanted = wanted
        if (adaptivePosterMode && curWanted != null) posterReady(curWanted)
    }

    private fun snapColors(first: Int, second: Int) {
        left = first
        right = second
        targetMid = deriveTertiary(first, second)
        curLeft = left
        startLeft = left
        curRight = right
        startRight = right
        curMid = targetMid
        startMid = targetMid
        morphProgress = 1f
        shadersDirty = true
        cachedBitmapDirty = true
        cachedPrevBitmap = null
        invalidate()
    }

    fun transition(first: Int, second: Int) {
        if (navigationPaused) {
            deferredLeft = first
            deferredRight = second
            hasDeferredColors = true
            return
        }
        if (left == first && right == second) {
            if (a.isReducedMotion && morphProgress < 1f) {
                snapColors(first, second)
                syncMotionLoop()
            }
            return
        }
        applied++
        startLeft = curLeft
        startRight = curRight
        startMid = curMid
        left = first
        right = second
        targetMid = deriveTertiary(first, second)
        if (a.isReducedMotion) {
            snapColors(first, second)
            syncMotionLoop()
            return
        }
        if (a.isTvMode()) {
            cachedPrevBitmap = cachedCurrBitmap
            cachedCurrBitmap = renderCachedField(left, right)
            cachedBitmapDirty = false
        }
        morphProgress = 0f
        syncMotionLoop()
        invalidate()
    }

    private fun acquireTvScratchBitmap(): Bitmap {
        val scratchA = cachedScratchA
        if (scratchA == null || scratchA.isRecycled) {
            val fresh = Bitmap.createBitmap(TV_CACHE_W, TV_CACHE_H, Bitmap.Config.ARGB_8888)
            cachedScratchA = fresh
            return fresh
        }
        if (cachedCurrBitmap === scratchA) {
            var scratchB = cachedScratchB
            if (scratchB == null || scratchB.isRecycled) {
                scratchB = Bitmap.createBitmap(TV_CACHE_W, TV_CACHE_H, Bitmap.Config.ARGB_8888)
                cachedScratchB = scratchB
            }
            return scratchB
        }
        return scratchA
    }

    private fun renderCachedField(first: Int, second: Int): Bitmap? {
        val eff = effectiveStrength()
        val mid = deriveTertiary(first, second)
        val b =
            try {
                acquireTvScratchBitmap()
            } catch (_: Throwable) {
                return null
            }
        b.eraseColor(0xff08090d.toInt())
        val c = Canvas(b)
        val p = cacheRenderPaint
        p.shader =
            LinearGradient(
                0f,
                0f,
                TV_CACHE_W.toFloat(),
                TV_CACHE_H.toFloat(),
                mix(0xff0a0c11.toInt(), first, eff * 0.18f),
                mix(0xff07080c.toInt(), second, eff * 0.13f),
                Shader.TileMode.CLAMP,
            )
        c.drawRect(0f, 0f, TV_CACHE_W.toFloat(), TV_CACHE_H.toFloat(), p)
        if (strength > 0.005f) {
            p.shader = makeOrbShader(first, eff, 96, 52, 18)
            drawOrb(c, TV_CACHE_W * 0.22f, TV_CACHE_H * 0.18f, TV_CACHE_W * 0.66f, TV_CACHE_H * 0.80f, p)
            p.shader = makeOrbShader(second, eff, 84, 44, 14)
            drawOrb(c, TV_CACHE_W * 0.80f, TV_CACHE_H * 0.36f, TV_CACHE_W * 0.62f, TV_CACHE_H * 0.78f, p)
            p.shader = makeOrbShader(mid, eff, 64, 32, 10)
            drawOrb(c, TV_CACHE_W * 0.48f, TV_CACHE_H * 0.82f, TV_CACHE_W * 0.56f, TV_CACHE_H * 0.68f, p)
        }
        p.shader =
            LinearGradient(
                0f,
                0f,
                0f,
                TV_CACHE_H.toFloat(),
                intArrayOf(0x3607080c, 0x1807080c, 0x9a07080c.toInt()),
                floatArrayOf(0f, 0.45f, 1f),
                Shader.TileMode.CLAMP,
            )
        c.drawRect(0f, 0f, TV_CACHE_W.toFloat(), TV_CACHE_H.toFloat(), p)
        p.shader = null
        return b
    }

    private fun effectiveStrength(): Float {
        if (strength <= 0.005f) return 0f
        return min(1f, strength.toDouble().pow(0.72).toFloat())
    }

    private fun rebuildShaders(w: Int, h: Int) {
        val eff = effectiveStrength()
        val baseTop = mix(0xff0a0c11.toInt(), curLeft, eff * 0.18f)
        val baseBottom = mix(0xff07080c.toInt(), curRight, eff * 0.13f)
        basePaint.shader =
            LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), baseTop, baseBottom, Shader.TileMode.CLAMP)

        orb1Paint.shader = makeOrbShader(curLeft, eff, 96, 52, 18)
        orb2Paint.shader = makeOrbShader(curRight, eff, 84, 44, 14)
        orb3Paint.shader = makeOrbShader(curMid, eff, 64, 32, 10)

        lastBaseW = w
        lastBaseH = h
        shadersDirty = false
    }

    fun field(first: Int, second: Int): Bitmap {
        val w = 240
        val h = 135
        val eff = effectiveStrength()
        val mid = deriveTertiary(first, second)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader =
            LinearGradient(
                0f,
                0f,
                w.toFloat(),
                h.toFloat(),
                mix(0xff0a0c11.toInt(), first, eff * 0.18f),
                mix(0xff07080c.toInt(), second, eff * 0.13f),
                Shader.TileMode.CLAMP,
            )
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)

        p.shader = makeOrbShader(first, eff, 96, 52, 18)
        drawOrb(c, w * 0.22f, h * 0.18f, w * 0.66f, h * 0.80f, p)
        p.shader = makeOrbShader(second, eff, 84, 44, 14)
        drawOrb(c, w * 0.80f, h * 0.36f, w * 0.62f, h * 0.78f, p)
        p.shader = makeOrbShader(mid, eff, 64, 32, 10)
        drawOrb(c, w * 0.46f, h * 0.84f, w * 0.60f, h * 0.74f, p)
        return b
    }

    private fun shouldAnimate(): Boolean {
        if (navigationPaused ||
            stagePaused ||
            !isAttachedToWindow ||
            visibility != VISIBLE ||
            windowVisibility != VISIBLE ||
            a.isReducedMotion ||
            strength <= 0.01f
        ) {
            return false
        }
        if (a.isTvMode()) {
            return morphProgress < 1f
        }
        return true
    }

    fun setNavigationPaused(paused: Boolean) {
        if (navigationPaused == paused) return
        navigationPaused = paused
        if (paused) {
            val prev = pending
            if (prev != null) removeCallbacks(prev)
            pending = null
            if (morphProgress < 1f) {
                morphProgress = 1f
                curLeft = left
                curRight = right
                curMid = targetMid
                cachedPrevBitmap = null
                invalidate()
            }
        } else if (!stagePaused && isAttachedToWindow) {
            val curWanted = wanted
            if (curWanted != null) {
                posterReady(curWanted)
            } else if (hasDeferredColors) {
                transition(deferredLeft, deferredRight)
            }
        }
        hasDeferredColors = false
        syncMotionLoop()
    }

    fun setStagePaused(paused: Boolean) {
        if (stagePaused == paused) return
        stagePaused = paused
        if (paused) {
            val prev = pending
            if (prev != null) {
                removeCallbacks(prev)
                pending = null
            }
            if (morphProgress < 1f) {
                morphProgress = 1f
                curLeft = left
                curRight = right
                curMid = targetMid
                cachedPrevBitmap = null
            }
        }
        syncMotionLoop()
    }

    private fun syncMotionLoop() {
        if (shouldAnimate()) {
            if (!loopRunning) {
                loopRunning = true
                frameAccum = 0f
                MotionLoop.add(driftStep)
            }
        } else if (loopRunning) {
            loopRunning = false
            MotionLoop.remove(driftStep)
        }
    }

    override fun hasOverlappingRendering(): Boolean {
        if (a.isTvMode()) {
            val prev = cachedPrevBitmap
            return morphProgress < 1f && prev != null && !prev.isRecycled
        }
        return super.hasOverlappingRendering()
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (a.isTvMode()) {
            var curr = cachedCurrBitmap
            if (cachedBitmapDirty || curr == null || curr.isRecycled) {
                curr = renderCachedField(left, right)
                cachedCurrBitmap = curr
                cachedBitmapDirty = false
            }
            if (curr == null || curr.isRecycled) {
                c.drawColor(0xff0b0e16.toInt())
                return
            }
            dstRect.set(0f, 0f, w.toFloat(), h.toFloat())
            val prev = cachedPrevBitmap
            if (morphProgress < 1f && prev != null && !prev.isRecycled) {
                c.drawBitmap(prev, null, dstRect, cacheDrawPaint)
                cacheCrossfadePaint.alpha =
                    max(0, min(255, (cubicEaseOut(morphProgress) * 255f).roundToInt()))
                c.drawBitmap(curr, null, dstRect, cacheCrossfadePaint)
            } else {
                c.drawBitmap(curr, null, dstRect, cacheDrawPaint)
            }
            return
        }
        if (shadersDirty || w != lastBaseW || h != lastBaseH) {
            rebuildShaders(w, h)
        }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), basePaint)
        if (strength <= 0.005f) return

        val t = if (a.isReducedMotion) 0f else phase

        val cx1 = w * (0.24f + 0.16f * sin(t * 0.52).toFloat())
        val cy1 = h * (0.22f + 0.15f * cos(t * 0.41).toFloat())
        val rx1 = w * (0.68f + 0.09f * sin(t * 0.63).toFloat())
        val ry1 = h * (0.86f + 0.10f * cos(t * 0.47).toFloat())
        drawOrb(c, cx1, cy1, rx1, ry1, orb1Paint)

        val cx2 = w * (0.78f + 0.15f * cos(t * 0.46 + 1.3).toFloat())
        val cy2 = h * (0.46f + 0.18f * sin(t * 0.37 + 0.7).toFloat())
        val rx2 = w * (0.66f + 0.10f * cos(t * 0.54).toFloat())
        val ry2 = h * (0.84f + 0.11f * sin(t * 0.42 + 0.4).toFloat())
        drawOrb(c, cx2, cy2, rx2, ry2, orb2Paint)

        val cx3 = w * (0.46f + 0.22f * sin(t * 0.34 + 2.4).toFloat())
        val cy3 = h * (0.84f + 0.13f * cos(t * 0.49 + 1.1).toFloat())
        val rx3 = w * (0.60f + 0.09f * sin(t * 0.44 + 0.5).toFloat())
        val ry3 = h * (0.74f + 0.10f * cos(t * 0.38).toFloat())
        drawOrb(c, cx3, cy3, rx3, ry3, orb3Paint)
    }

    override fun setVisibility(visibility: Int) {
        super.setVisibility(visibility)
        syncMotionLoop()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        syncMotionLoop()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncMotionLoop()
    }

    override fun onDetachedFromWindow() {
        val prev = pending
        if (prev != null) removeCallbacks(prev)
        pending = null
        if (loopRunning) {
            loopRunning = false
            MotionLoop.remove(driftStep)
        }
        cachedPrevBitmap = null
        cachedCurrBitmap = null
        cachedBitmapDirty = true
        wanted = null
        super.onDetachedFromWindow()
    }

    companion object {
        const val PRESET_CUSTOM: Int = 6

        @JvmField
        val PRESET_NAMES: Array<String> =
            arrayOf("极光青翠", "暮色流光", "深海晨雾", "暖金影院", "星云紫夜", "冰川银雾")

        @JvmField
        val PRESET_SUBTITLES: Array<String> =
            arrayOf(
                "翡翠湖光与晴空柔雾",
                "鸢尾紫霞与玫瑰晚风",
                "冰川海湾与蔚蓝天际",
                "胡桃木暖灯与胶片琥珀",
                "深空星尘与极夜紫罗兰",
                "通透银灰与克制微光",
            )

        @JvmField
        val PRESET_LEFT: IntArray =
            intArrayOf(
                0xff162933.toInt(),
                0xff251e35.toInt(),
                0xff142434.toInt(),
                0xff2f2217.toInt(),
                0xff1e1c32.toInt(),
                0xff222a36.toInt(),
            )

        @JvmField
        val PRESET_RIGHT: IntArray =
            intArrayOf(
                0xff111d29.toInt(),
                0xff1c1624.toInt(),
                0xff101c26.toInt(),
                0xff221714.toInt(),
                0xff151a2a.toInt(),
                0xff181f29.toInt(),
            )

        private const val ORB_UNIT: Float = 100f
        const val MORPH_SECONDS: Float = 0.95f
        private const val TV_CACHE_W: Int = 320
        private const val TV_CACHE_H: Int = 180

        @JvmStatic
        fun computeScrollReveal(scrollY: Int, heroHeightPx: Int): Float =
            KinoHomeAmbientColorMathSupport.computeScrollReveal(scrollY, heroHeightPx)

        @JvmStatic
        fun effectiveBgMode(host: KinoAppHost?): Int {
            val prefs = host?.hostPrefs ?: return Prefs.BG_MODE_ADAPTIVE
            return Prefs.resolveTvBgMode(
                prefs.contains(Prefs.TV_BG_MODE),
                prefs.getInt(Prefs.TV_BG_MODE, Prefs.BG_MODE_ADAPTIVE),
                prefs.getBoolean(Prefs.WALLPAPER_ENABLED, false),
                prefs.getBoolean(Prefs.HOME_AMBIENT, true),
            )
        }

        @JvmStatic
        fun activeGradientColors(host: KinoAppHost?): IntArray {
            val prefs = host?.hostPrefs ?: return intArrayOf(PRESET_LEFT[0], PRESET_RIGHT[0])
            val preset = Prefs.clampGlowPreset(prefs.getInt(Prefs.TV_GLOW_PRESET, 0))
            if (preset == PRESET_CUSTOM) {
                val l =
                    0xff000000.toInt() or
                        Prefs.clampRgb24(prefs.getInt(Prefs.TV_GLOW_COLOR_LEFT, PRESET_LEFT[0] and 0xFFFFFF))
                val r =
                    0xff000000.toInt() or
                        Prefs.clampRgb24(prefs.getInt(Prefs.TV_GLOW_COLOR_RIGHT, PRESET_RIGHT[0] and 0xFFFFFF))
                return intArrayOf(l, r)
            }
            val idx = max(0, min(PRESET_LEFT.size - 1, preset))
            return intArrayOf(PRESET_LEFT[idx], PRESET_RIGHT[idx])
        }

        @JvmStatic
        fun activeBackgroundSummary(host: KinoAppHost?): String {
            val mode = effectiveBgMode(host)
            if (mode == Prefs.BG_MODE_WALLPAPER) return "自定义图片壁纸"
            if (mode == Prefs.BG_MODE_DARK) return "纯深色影院"
            if (mode == Prefs.BG_MODE_GRADIENT) {
                val preset =
                    if (host?.hostPrefs == null) {
                        0
                    } else {
                        Prefs.clampGlowPreset(host.hostPrefs.getInt(Prefs.TV_GLOW_PRESET, 0))
                    }
                return if (preset == PRESET_CUSTOM) {
                    "动态柔光渐变 · 自定义双色"
                } else {
                    "动态柔光渐变 · ${PRESET_NAMES[min(PRESET_NAMES.size - 1, preset)]}"
                }
            }
            return "封面色调动态自适应柔光"
        }

        @JvmStatic
        fun softenAccentForGlow(color: Int): Int =
            KinoHomeAmbientColorMathSupport.softenAccentForGlow(color)

        @JvmStatic
        fun harmonizeSecondary(primary: Int, secondary: Int): Int =
            KinoHomeAmbientColorMathSupport.harmonizeSecondary(primary, secondary)

        @JvmStatic
        fun deriveTertiary(primary: Int, secondary: Int): Int =
            KinoHomeAmbientColorMathSupport.deriveTertiary(primary, secondary)

        @JvmStatic
        fun sample(bitmap: Bitmap?, side: Int): Int =
            KinoHomeAmbientColorMathSupport.sample(bitmap, side)

        @JvmStatic
        fun sampleHeroBottomEdge(bitmap: Bitmap?, side: Int): Int =
            KinoHomeAmbientColorMathSupport.sampleHeroBottomEdge(bitmap, side)

        @JvmStatic
        fun mix(from: Int, to: Int, f: Float): Int =
            KinoHomeAmbientColorMathSupport.mix(from, to, f)

        private fun cubicEaseOut(t: Float): Float =
            KinoHomeAmbientColorMathSupport.cubicEaseOut(t)

        private fun makeOrbShader(
            color: Int,
            eff: Float,
            coreAlpha: Int,
            midAlpha: Int,
            outerAlpha: Int,
        ): RadialGradient {
            val r = Color.red(color)
            val g = Color.green(color)
            val b = Color.blue(color)
            return RadialGradient(
                0f,
                0f,
                ORB_UNIT,
                intArrayOf(
                    Color.argb(min(255, (coreAlpha * eff).roundToInt()), r, g, b),
                    Color.argb(min(255, (midAlpha * eff).roundToInt()), r, g, b),
                    Color.argb(min(255, (outerAlpha * eff).roundToInt()), r, g, b),
                    0x00000000,
                ),
                floatArrayOf(0f, 0.38f, 0.72f, 1f),
                Shader.TileMode.CLAMP,
            )
        }

        private fun drawOrb(c: Canvas, cx: Float, cy: Float, rx: Float, ry: Float, paint: Paint) {
            c.save()
            c.translate(cx, cy)
            c.scale(rx / ORB_UNIT, ry / ORB_UNIT)
            c.drawRect(-ORB_UNIT, -ORB_UNIT, ORB_UNIT, ORB_UNIT, paint)
            c.restore()
        }
    }
}
