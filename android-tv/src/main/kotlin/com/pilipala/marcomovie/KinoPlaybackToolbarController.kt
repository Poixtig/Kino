package com.pilipala.marcomovie

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import com.pilipala.marcomovie.hud.SleepTimerSheet
import com.poixtig.kino.ui.KinoTooltipBubbleDrawable
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modular Kotlin controller for the TV playback toolbar, zero-allocation vector icon buttons,
 * floating button tooltip engine, timeline styling, dock relayout, capability-driven action
 * visibility, and D-Pad focus restoration.
 * Extracted from PlaybackControls.java in Phase L1.
 */
class KinoModernIconButton(
    private val host: PlaybackControls,
    @JvmField val kind: Int,
) : Button(host.a) {
    @JvmField var iconPadLeft: Int = 0
    @JvmField var iconDrawDiam: Int = 0

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val box = RectF()

    init {
        includeFontPadding = false
        isAllCaps = false
        UiCompat.setDefaultFocusHighlightEnabled(this, false)
    }

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val modernTv = host.modernTv
        if (!modernTv) {
            super.onDraw(c)
        }
        val cx =
            if (modernTv) {
                scrollX + w * 0.5f
            } else {
                scrollX + iconPadLeft + iconDrawDiam * 0.5f
            }
        val cy = scrollY + h * 0.5f
        val r = if (modernTv) min(w, h) * 0.5f else min(w, h) * 0.46f
        val focused = hasFocus()
        val fg = if (focused) 0xff14161b.toInt() else 0xfff3f6fb.toInt()
        val cut =
            if (focused) {
                if (modernTv) MainActivity.WHITE else 0xfff5f7fb.toInt()
            } else {
                0xff282b34.toInt()
            }

        p.reset()
        p.isAntiAlias = true
        p.color = fg
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        when (kind) {
            PlaybackControls.ICON_PLAY_PAUSE -> {
                p.style = Paint.Style.FILL
                if (host.a.playing) {
                    val bw = r * 0.14f
                    val bh = r * 0.29f
                    val gap = r * 0.105f
                    val cr = r * 0.065f
                    box.set(cx - gap - bw, cy - bh, cx - gap, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                    box.set(cx + gap, cy - bh, cx + gap + bw, cy + bh)
                    c.drawRoundRect(box, cr, cr, p)
                } else {
                    path.reset()
                    path.moveTo(cx - r * 0.17f, cy - r * 0.29f)
                    path.lineTo(cx + r * 0.29f, cy)
                    path.lineTo(cx - r * 0.17f, cy + r * 0.29f)
                    path.close()
                    p.strokeWidth = max(1.5f, r * 0.075f)
                    p.style = Paint.Style.FILL_AND_STROKE
                    c.drawPath(path, p)
                }
            }
            PlaybackControls.ICON_NEXT -> {
                p.style = Paint.Style.FILL_AND_STROKE
                p.strokeWidth = max(1.4f, r * 0.065f)
                path.reset()
                path.moveTo(cx - r * 0.27f, cy - r * 0.25f)
                path.lineTo(cx + r * 0.09f, cy)
                path.lineTo(cx - r * 0.27f, cy + r * 0.25f)
                path.close()
                c.drawPath(path, p)
                p.style = Paint.Style.FILL
                box.set(cx + r * 0.17f, cy - r * 0.27f, cx + r * 0.28f, cy + r * 0.27f)
                c.drawRoundRect(box, r * 0.055f, r * 0.055f, p)
            }
            PlaybackControls.ICON_EPISODES -> {
                val sw = max(1.8f, r * 0.095f)
                p.strokeWidth = sw
                drawEpisodeRow(c, cx, cy - r * 0.23f, r)
                drawEpisodeRow(c, cx, cy, r)
                drawEpisodeRow(c, cx, cy + r * 0.23f, r)
            }
            PlaybackControls.ICON_SUBTITLES -> {
                p.style = Paint.Style.FILL
                box.set(cx - r * 0.37f, cy - r * 0.275f, cx + r * 0.37f, cy + r * 0.275f)
                c.drawRoundRect(box, r * 0.11f, r * 0.11f, p)
                p.color = cut
                val cr = r * 0.04f
                box.set(cx - r * 0.26f, cy + r * 0.005f, cx + r * 0.09f, cy + r * 0.085f)
                c.drawRoundRect(box, cr, cr, p)
                box.set(cx + r * 0.15f, cy + r * 0.005f, cx + r * 0.26f, cy + r * 0.085f)
                c.drawRoundRect(box, cr, cr, p)
                box.set(cx - r * 0.26f, cy + r * 0.13f, cx - r * 0.01f, cy + r * 0.21f)
                c.drawRoundRect(box, cr, cr, p)
                box.set(cx + r * 0.05f, cy + r * 0.13f, cx + r * 0.26f, cy + r * 0.21f)
                c.drawRoundRect(box, cr, cr, p)
            }
            PlaybackControls.ICON_AUDIO -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(1.8f, r * 0.095f)
                c.drawLine(cx - r * 0.29f, cy - r * 0.11f, cx - r * 0.29f, cy + r * 0.11f, p)
                c.drawLine(cx - r * 0.145f, cy - r * 0.22f, cx - r * 0.145f, cy + r * 0.22f, p)
                c.drawLine(cx, cy - r * 0.33f, cx, cy + r * 0.33f, p)
                c.drawLine(cx + r * 0.145f, cy - r * 0.20f, cx + r * 0.145f, cy + r * 0.20f, p)
                c.drawLine(cx + r * 0.29f, cy - r * 0.11f, cx + r * 0.29f, cy + r * 0.11f, p)
            }
            PlaybackControls.ICON_LINES -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(1.7f, r * 0.088f)
                val xl = cx - r * 0.34f
                val xr = cx + r * 0.34f
                val kh = r * 0.095f
                drawSliderLine(c, xl, xr, cy - r * 0.23f, cx - r * 0.11f, kh)
                drawSliderLine(c, xl, xr, cy, cx + r * 0.13f, kh)
                drawSliderLine(c, xl, xr, cy + r * 0.23f, cx - r * 0.06f, kh)
            }
            PlaybackControls.ICON_SPEED -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = max(1.8f, r * 0.095f)
                box.set(cx - r * 0.35f, cy - r * 0.31f, cx + r * 0.35f, cy + r * 0.39f)
                c.drawArc(box, 155f, 230f, false, p)
                c.drawLine(cx, cy + r * 0.06f, cx + r * 0.20f, cy - r * 0.15f, p)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy + r * 0.06f, r * 0.08f, p)
            }
            PlaybackControls.ICON_SKIP_INTRO -> {
                val active = PlaybackControls.getVideoIntro(host.a, host.site, host.video) > 0
                val sw = max(1.75f, r * 0.092f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) 0xff059669.toInt() else 0xff34d399.toInt()) else fg
                path.reset()
                path.moveTo(cx - r * 0.13f, cy - r * 0.28f)
                path.lineTo(cx - r * 0.33f, cy - r * 0.28f)
                path.lineTo(cx - r * 0.33f, cy + r * 0.28f)
                path.lineTo(cx - r * 0.13f, cy + r * 0.28f)
                c.drawPath(path, p)
                p.color = if (active && !focused) 0xff6ee7b7.toInt() else fg
                c.drawLine(cx - r * 0.11f, cy, cx + r * 0.33f, cy, p)
                path.reset()
                path.moveTo(cx + r * 0.14f, cy - r * 0.18f)
                path.lineTo(cx + r * 0.33f, cy)
                path.lineTo(cx + r * 0.14f, cy + r * 0.18f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_SKIP_OUTRO -> {
                val active = PlaybackControls.getVideoOutro(host.a, host.site, host.video) > 0
                val sw = max(1.75f, r * 0.092f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                p.color = if (active) (if (focused) 0xff059669.toInt() else 0xff34d399.toInt()) else fg
                path.reset()
                path.moveTo(cx + r * 0.13f, cy - r * 0.28f)
                path.lineTo(cx + r * 0.33f, cy - r * 0.28f)
                path.lineTo(cx + r * 0.33f, cy + r * 0.28f)
                path.lineTo(cx + r * 0.13f, cy + r * 0.28f)
                c.drawPath(path, p)
                p.color = if (active && !focused) 0xff6ee7b7.toInt() else fg
                c.drawLine(cx + r * 0.11f, cy, cx - r * 0.33f, cy, p)
                path.reset()
                path.moveTo(cx - r * 0.14f, cy - r * 0.18f)
                path.lineTo(cx - r * 0.33f, cy)
                path.lineTo(cx - r * 0.14f, cy + r * 0.18f)
                c.drawPath(path, p)
            }
            PlaybackControls.ICON_CAST -> {
                val sw = max(1.75f, r * 0.09f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val left = cx - r * 0.38f
                val right = cx + r * 0.38f
                val top = cy - r * 0.28f
                val bottom = cy + r * 0.28f
                path.reset()
                path.moveTo(left, cy - r * 0.08f)
                path.lineTo(left, top)
                path.lineTo(right, top)
                path.lineTo(right, bottom)
                path.lineTo(cx + r * 0.06f, bottom)
                c.drawPath(path, p)
                box.set(left - r * 0.24f, bottom - r * 0.24f, left + r * 0.24f, bottom + r * 0.24f)
                c.drawArc(box, -90f, 90f, false, p)
                box.set(left - r * 0.40f, bottom - r * 0.40f, left + r * 0.40f, bottom + r * 0.40f)
                c.drawArc(box, -90f, 90f, false, p)
                p.style = Paint.Style.FILL
                c.drawCircle(left + r * 0.04f, bottom - r * 0.04f, max(1.4f, r * 0.065f), p)
            }
            PlaybackControls.ICON_DECODER -> {
                val sw = max(1.65f, r * 0.085f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val core = r * 0.24f
                box.set(cx - core, cy - core, cx + core, cy + core)
                c.drawRoundRect(box, r * 0.08f, r * 0.08f, p)
                val pinOut = r * 0.39f
                val pinOff = r * 0.11f
                drawChipPins(c, cx, cy, core, pinOut, -pinOff)
                drawChipPins(c, cx, cy, core, pinOut, pinOff)
                p.style = Paint.Style.FILL
                c.drawCircle(cx, cy, r * 0.065f, p)
            }
            PlaybackControls.ICON_DANMAKU -> {
                val sw = max(1.7f, r * 0.088f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.38f, cy - r * 0.28f, cx + r * 0.38f, cy + r * 0.22f)
                c.drawRoundRect(box, r * 0.13f, r * 0.13f, p)
                path.reset()
                path.moveTo(cx - r * 0.12f, cy + r * 0.22f)
                path.lineTo(cx - r * 0.22f, cy + r * 0.35f)
                path.lineTo(cx + r * 0.04f, cy + r * 0.22f)
                c.drawPath(path, p)
                c.drawLine(cx - r * 0.22f, cy - r * 0.09f, cx + r * 0.22f, cy - r * 0.09f, p)
                c.drawLine(cx - r * 0.22f, cy + r * 0.06f, cx + r * 0.08f, cy + r * 0.06f, p)
                if (host.danmuStatus.isFailure()) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) 0xffdc2626.toInt() else 0xfff87171.toInt()
                    c.drawCircle(cx + r * 0.31f, cy - r * 0.27f, r * 0.115f, p)
                } else if (host.danmaku != null && host.danmaku.enabled && host.danmakuLoaded) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) 0xff059669.toInt() else 0xff34d399.toInt()
                    c.drawCircle(cx + r * 0.31f, cy - r * 0.27f, r * 0.10f, p)
                }
            }
            PlaybackControls.ICON_TRACKS -> {
                val sw = max(1.65f, r * 0.085f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.40f, cy - r * 0.26f, cx + r * 0.06f, cy + r * 0.26f)
                c.drawRoundRect(box, r * 0.10f, r * 0.10f, p)
                c.drawLine(cx - r * 0.28f, cy + r * 0.02f, cx - r * 0.06f, cy + r * 0.02f, p)
                c.drawLine(cx - r * 0.28f, cy + r * 0.14f, cx - r * 0.13f, cy + r * 0.14f, p)
                c.drawLine(cx + r * 0.22f, cy - r * 0.22f, cx + r * 0.22f, cy + r * 0.22f, p)
                c.drawLine(cx + r * 0.36f, cy - r * 0.13f, cx + r * 0.36f, cy + r * 0.13f, p)
            }
            PlaybackControls.ICON_EPG -> {
                val sw = max(1.65f, r * 0.085f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.36f, cy - r * 0.30f, cx + r * 0.36f, cy + r * 0.30f)
                c.drawRoundRect(box, r * 0.11f, r * 0.11f, p)
                c.drawLine(cx - r * 0.36f, cy - r * 0.11f, cx + r * 0.36f, cy - r * 0.11f, p)
                c.drawLine(cx - r * 0.20f, cy + r * 0.05f, cx + r * 0.20f, cy + r * 0.05f, p)
                c.drawLine(cx - r * 0.20f, cy + r * 0.18f, cx + r * 0.06f, cy + r * 0.18f, p)
            }
            PlaybackControls.ICON_SLEEP_TIMER -> {
                val sw = max(1.65f, r * 0.085f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                box.set(cx - r * 0.33f, cy - r * 0.33f, cx + r * 0.33f, cy + r * 0.33f)
                c.drawArc(box, -60f, 290f, false, p)
                c.drawLine(cx, cy, cx, cy - r * 0.19f, p)
                c.drawLine(cx, cy, cx + r * 0.15f, cy + r * 0.07f, p)
                if (PlaybackControls.SESSION_SLEEP_TIMER.isActive()) {
                    p.style = Paint.Style.FILL
                    p.color = if (focused) 0xffd97706.toInt() else 0xfffbbf24.toInt()
                    c.drawCircle(cx + r * 0.30f, cy - r * 0.28f, r * 0.10f, p)
                }
            }
            PlaybackControls.ICON_ASPECT -> {
                val sw = max(1.65f, r * 0.085f)
                p.style = Paint.Style.STROKE
                p.strokeWidth = sw
                val hw = r * 0.38f
                val hh = r * 0.28f
                box.set(cx - hw, cy - hh, cx + hw, cy + hh)
                c.drawRoundRect(box, r * 0.08f, r * 0.08f, p)
                val tk = r * 0.13f
                val pad = r * 0.10f
                c.drawLine(cx - hw + pad, cy - hh + pad, cx - hw + pad + tk, cy - hh + pad, p)
                c.drawLine(cx - hw + pad, cy - hh + pad, cx - hw + pad, cy - hh + pad + tk, p)
                c.drawLine(cx + hw - pad, cy + hh - pad, cx + hw - pad - tk, cy + hh - pad, p)
                c.drawLine(cx + hw - pad, cy + hh - pad, cx + hw - pad, cy + hh - pad - tk, p)
            }
            else -> {
                p.style = Paint.Style.FILL
                val dr = max(1.5f, r * 0.08f)
                c.drawCircle(cx - r * 0.24f, cy, dr, p)
                c.drawCircle(cx, cy, dr, p)
                c.drawCircle(cx + r * 0.24f, cy, dr, p)
            }
        }
    }

    private fun drawEpisodeRow(c: Canvas, cx: Float, y: Float, r: Float) {
        p.style = Paint.Style.FILL
        c.drawCircle(cx - r * 0.29f, y, r * 0.068f, p)
        p.style = Paint.Style.STROKE
        c.drawLine(cx - r * 0.13f, y, cx + r * 0.31f, y, p)
    }

    private fun drawSliderLine(c: Canvas, xl: Float, xr: Float, y: Float, knobX: Float, kh: Float) {
        c.drawLine(xl, y, xr, y, p)
        c.drawLine(knobX, y - kh, knobX, y + kh, p)
    }

    private fun drawChipPins(c: Canvas, cx: Float, cy: Float, core: Float, pinOut: Float, off: Float) {
        c.drawLine(cx + off, cy - core, cx + off, cy - pinOut, p)
        c.drawLine(cx + off, cy + core, cx + off, cy + pinOut, p)
        c.drawLine(cx - core, cy + off, cx - pinOut, cy + off, p)
        c.drawLine(cx + core, cy + off, cx + pinOut, cy + off, p)
    }
}

object KinoPlaybackToolbarController {

    private fun dp(a: MainActivity, v: Int): Int = a.dp(v.toFloat())
    private fun vp(a: MainActivity, v: Float): Int = PlayerChrome.vp(a, v)

    @JvmStatic
    fun populateTvToolbarButtons(
        host: PlaybackControls,
        row: LinearLayout,
        savedToolbarOrder: String?,
        live: Boolean,
    ) {
        host.renderedTvToolbarOrder = savedToolbarOrder
        val keys = TvPlayerToolbarOrder.resolveOrder(savedToolbarOrder, host.modernTv, live)
        for (actionKey in keys) {
            addTvToolbarAction(host, row, actionKey, live)
        }
        if (!host.buttons.containsKey(TvPlayerToolbarOrder.KEY_DECODER)) {
            registerHiddenAction(host, TvPlayerToolbarOrder.KEY_DECODER, Runnable { host.decoderMenu() })
        }
        if (!host.buttons.containsKey("aspect")) {
            registerHiddenAction(host, "aspect", Runnable { host.aspect() })
        }
        if (!host.buttons.containsKey(TvPlayerToolbarOrder.KEY_SUBTITLES)) {
            registerHiddenAction(host, TvPlayerToolbarOrder.KEY_SUBTITLES, Runnable { host.subtitleQuickMenu() })
        }
    }

    @JvmStatic
    fun rebuildTvToolbarFromPrefs(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice() || host.dockOverlay == null) return
        val live = "live" == host.site.key
        val savedToolbarOrder = if (a.prefs != null) TvPlayerToolbarOrder.saved(a.prefs, live) else ""
        hideButtonTooltip(host, true)
        host.buttons.clear()
        host.lastFocusedModernButton = null
        val stagingRow = a.row()
        populateTvToolbarButtons(host, stagingRow, savedToolbarOrder, live)
        for (b in host.buttons.values) {
            b.id = UiCompat.generateViewId()
        }
        rebuildToolDock(host, host.currentMobileLandscape)
        updateLabels(host)
        val moreBtn = host.buttons[TvPlayerToolbarOrder.KEY_MORE]
        if (moreBtn != null && moreBtn.visibility == View.VISIBLE) {
            moreBtn.requestFocus()
        } else {
            focusPrimaryAction(host)
        }
    }

    private fun addTvToolbarAction(
        host: PlaybackControls,
        row: LinearLayout,
        key: String,
        live: Boolean,
    ) {
        val a = host.a
        when (key) {
            TvPlayerToolbarOrder.KEY_PLAY_PAUSE -> addModernIcon(
                host,
                row,
                "播放 / 暂停",
                TvPlayerToolbarOrder.KEY_PLAY_PAUSE,
                PlaybackControls.ICON_PLAY_PAUSE,
                Runnable {
                    if (!a.prepared && a.playerChrome != null && a.playerChrome.terminalError) {
                        host.reload(false)
                        return@Runnable
                    }
                    val wasVisible = a.controlsVisible
                    a.togglePlayback()
                    if (PlaybackController.shouldShowHudOnPauseToggle(a.isTvDevice(), wasVisible, a.playing)) {
                        a.showControls(true)
                    } else if (wasVisible && !a.playing) {
                        a.showControls(false)
                    } else if (a.playerChrome != null) {
                        a.playerChrome.update()
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_NEXT_EPISODE -> addModernIcon(
                host,
                row,
                if (live) "下台" else "下一集",
                TvPlayerToolbarOrder.KEY_NEXT_EPISODE,
                PlaybackControls.ICON_NEXT,
                Runnable {
                    if (live) {
                        a.liveStep(1)
                    } else if (!host.step(1)) {
                        host.showBubble("无下集", arrayOf("知道了"), -1, PlayerBubble.IntAction { _ -> }, "")
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_EPISODES -> addModernIcon(
                host,
                row,
                if (live) "频道" else "选集",
                TvPlayerToolbarOrder.KEY_EPISODES,
                PlaybackControls.ICON_EPISODES,
                Runnable {
                    if (live) {
                        if (a.controlsVisible) a.showControls(false)
                        a.chooseLiveChannel()
                    } else {
                        host.chooseEpisodes()
                    }
                },
            )
            TvPlayerToolbarOrder.KEY_LINES -> addModernIcon(
                host,
                row,
                if (live) "线路" else "线路 / 画质",
                TvPlayerToolbarOrder.KEY_LINES,
                PlaybackControls.ICON_LINES,
                Runnable {
                    if (live) a.chooseLiveStream() else host.chooseLine()
                },
            )
            TvPlayerToolbarOrder.KEY_DANMAKU -> addModernIcon(
                host, row, "弹幕", TvPlayerToolbarOrder.KEY_DANMAKU, PlaybackControls.ICON_DANMAKU, Runnable { host.danmaku() },
            )
            TvPlayerToolbarOrder.KEY_SPEED -> addModernIcon(
                host, row, "倍速", TvPlayerToolbarOrder.KEY_SPEED, PlaybackControls.ICON_SPEED, Runnable { host.speed() },
            )
            TvPlayerToolbarOrder.KEY_TRACKS -> addModernIcon(
                host, row, "字幕 / 音轨", TvPlayerToolbarOrder.KEY_TRACKS, PlaybackControls.ICON_TRACKS, Runnable { host.tracksCombinedMenu() },
            )
            TvPlayerToolbarOrder.KEY_ASPECT -> addModernIcon(
                host, row, "画面比例", TvPlayerToolbarOrder.KEY_ASPECT, PlaybackControls.ICON_ASPECT, Runnable { host.aspect() },
            )
            TvPlayerToolbarOrder.KEY_EPG -> addModernIcon(
                host, row, "节目单", TvPlayerToolbarOrder.KEY_EPG, PlaybackControls.ICON_EPG, Runnable { LiveController.showEpgAndCatchupDialog(a) },
            )
            TvPlayerToolbarOrder.KEY_SUBTITLES -> addModernIcon(
                host, row, "字幕", TvPlayerToolbarOrder.KEY_SUBTITLES, PlaybackControls.ICON_SUBTITLES, Runnable { host.subtitleQuickMenu() },
            )
            TvPlayerToolbarOrder.KEY_AUDIO_TRACKS -> addModernIcon(
                host, row, "音轨", TvPlayerToolbarOrder.KEY_AUDIO_TRACKS, PlaybackControls.ICON_AUDIO, Runnable { host.tracks(1) },
            )
            TvPlayerToolbarOrder.KEY_DECODER -> addModernIcon(
                host, row, "解码", TvPlayerToolbarOrder.KEY_DECODER, PlaybackControls.ICON_DECODER, Runnable { host.decoderMenu() },
            )
            TvPlayerToolbarOrder.KEY_SLEEP_TIMER -> addModernIcon(
                host, row, "定时关闭", TvPlayerToolbarOrder.KEY_SLEEP_TIMER, PlaybackControls.ICON_SLEEP_TIMER, Runnable { host.sleepTimerMenu() },
            )
            TvPlayerToolbarOrder.KEY_SKIP_INTRO -> addModernIcon(
                host, row, "片头", TvPlayerToolbarOrder.KEY_SKIP_INTRO, PlaybackControls.ICON_SKIP_INTRO, Runnable { host.skip(true) },
            )
            TvPlayerToolbarOrder.KEY_SKIP_OUTRO -> addModernIcon(
                host, row, "片尾", TvPlayerToolbarOrder.KEY_SKIP_OUTRO, PlaybackControls.ICON_SKIP_OUTRO, Runnable { host.skip(false) },
            )
            TvPlayerToolbarOrder.KEY_MORE -> addModernIcon(
                host, row, "更多", TvPlayerToolbarOrder.KEY_MORE, PlaybackControls.ICON_MORE, Runnable { host.more() },
            )
        }
    }

    @JvmStatic
    fun initButtonTooltip(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice() || a.playerChrome == null || a.playerChrome.overlay == null) return
        val modernTv = host.modernTv
        val u = PlayerChrome.modernUnit(a)
        val reducedTrans = a.prefs != null && a.prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        val arrowH = if (modernTv) vp(a, 5f) else a.dp(5f)
        val arrowHalfW = if (modernTv) u * 5f else a.dp(5f).toFloat()
        val cornerRadius = if (modernTv) u * 8.5f else a.dp(8.5f).toFloat()
        val strokeW = max(1f, if (modernTv) u * 0.75f else a.dp(0.8f).toFloat())
        val fillColor = if (reducedTrans) 0xf61d212a.toInt() else 0xec1b1f29.toInt()
        host.buttonTooltipBg = KinoTooltipBubbleDrawable(
            fillColor,
            0x3dffffff,
            strokeW,
            cornerRadius,
            arrowH.toFloat(),
            arrowHalfW,
        )
        val tip = a.text("", 12f, 0xfff5f7fb.toInt())
        tip.tag = "player-button-tooltip"
        tip.isFocusable = false
        tip.isClickable = false
        tip.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        tip.setSingleLine(true)
        tip.includeFontPadding = false
        tip.gravity = Gravity.CENTER
        if (modernTv) {
            tip.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 11.2f)
            tip.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            val padH = vp(a, 10.5f)
            val padTop = vp(a, 4.5f)
            tip.setPadding(padH, padTop, padH, padTop + arrowH)
        } else {
            tip.textSize = 12f
            tip.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            val padH = dp(a, 11)
            val padTop = dp(a, 5)
            tip.setPadding(padH, padTop, padH, padTop + arrowH)
        }
        tip.background = host.buttonTooltipBg
        UiCompat.setElevation(tip, (if (modernTv) vp(a, 14f) else dp(a, 14)).toFloat())
        tip.visibility = View.GONE
        tip.alpha = 0f
        a.playerChrome.overlay.addView(
            tip,
            FrameLayout.LayoutParams(-2, -2, Gravity.LEFT or Gravity.TOP),
        )
        host.buttonTooltip = tip
    }

    private fun tooltipLabelFor(host: PlaybackControls, key: String): String {
        val a = host.a
        val live = "live" == host.site.key
        val rate = host.effectivePlaybackSpeed()
        val introSec = if (live) 0 else PlaybackControls.getVideoIntro(a, host.site, host.video)
        val outroSec = if (live) 0 else PlaybackControls.getVideoOutro(a, host.site, host.video)
        val engineMode = if (a.prefs != null) a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) else 0
        return TvPlayerToolbarOrder.tooltipLabel(key, live, a.playing, rate, introSec, outroSec, engineMode)
    }

    @JvmStatic
    fun showButtonTooltip(host: PlaybackControls, anchor: Button?, key: String) {
        val a = host.a
        val tip = host.buttonTooltip
        if (!a.isTvDevice() ||
            tip == null ||
            a.playerChrome == null ||
            a.playerChrome.overlay == null ||
            anchor == null ||
            host.buttons[key] !== anchor ||
            !anchor.hasFocus()
        ) {
            return
        }
        if (!host.modernTv) {
            hideButtonTooltip(host, true)
            return
        }
        val pending = host.pendingTooltipHide
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
            host.pendingTooltipHide = null
        }
        if (!a.controlsVisible ||
            host.dialogOpen ||
            a.miniMode ||
            a.playerChrome.progressOnlyMode ||
            anchor.visibility != View.VISIBLE
        ) {
            hideButtonTooltip(host, true)
            return
        }
        val label = tooltipLabelFor(host, key)
        if (label.isEmpty()) {
            hideButtonTooltip(host, true)
            return
        }
        host.activeTooltipButton = anchor
        host.activeTooltipKey = key
        if (!label.contentEquals(tip.text)) {
            tip.text = label
        }
        val overlay = a.playerChrome.overlay
        if (overlay.width > 0 && anchor.width > 0 && anchor.isAttachedToWindow) {
            positionButtonTooltip(host, anchor, true)
        }
        anchor.post {
            if (a.isFinishing ||
                a.playbackControls !== host ||
                host.activeTooltipButton !== anchor ||
                !anchor.hasFocus() ||
                !a.controlsVisible ||
                host.dialogOpen ||
                a.miniMode ||
                (a.playerChrome != null && a.playerChrome.progressOnlyMode)
            ) {
                return@post
            }
            val currentTip = host.buttonTooltip ?: return@post
            positionButtonTooltip(host, anchor, currentTip.visibility != View.VISIBLE)
        }
    }

    private fun positionButtonTooltip(
        host: PlaybackControls,
        anchor: Button?,
        animateIfNewlyShown: Boolean,
    ) {
        val a = host.a
        val tip = host.buttonTooltip
        val tipBg = host.buttonTooltipBg
        if (tip == null ||
            tipBg == null ||
            a.playerChrome == null ||
            a.playerChrome.overlay == null ||
            anchor == null ||
            !anchor.isAttachedToWindow
        ) {
            return
        }
        val overlay = a.playerChrome.overlay
        val contentW = overlay.width - overlay.paddingLeft - overlay.paddingRight
        val contentH = overlay.height - overlay.paddingTop - overlay.paddingBottom
        if (contentW <= 0 || contentH <= 0 || anchor.width <= 0) return

        val modernTv = host.modernTv
        val edgeMargin = if (modernTv) vp(a, 12f) else dp(a, 12)
        val maxTipW = max(1, contentW - edgeMargin * 2)
        tip.measure(
            View.MeasureSpec.makeMeasureSpec(maxTipW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(contentH, View.MeasureSpec.AT_MOST),
        )
        val tipW = tip.measuredWidth
        val tipH = tip.measuredHeight
        if (tipW <= 0 || tipH <= 0) return

        val overlayLoc = IntArray(2)
        val anchorLoc = IntArray(2)
        overlay.getLocationInWindow(overlayLoc)
        anchor.getLocationInWindow(anchorLoc)
        var anchorTopWindowY = anchorLoc[1]
        if (!modernTv &&
            a.playerChrome.dock != null &&
            a.playerChrome.dock.visibility == View.VISIBLE &&
            a.playerChrome.dock.height > 0
        ) {
            val dockLoc = IntArray(2)
            a.playerChrome.dock.getLocationInWindow(dockLoc)
            if (dockLoc[1] > 0) {
                anchorTopWindowY = min(anchorLoc[1], dockLoc[1])
            }
        }
        val anchorCenterX = (anchorLoc[0] + anchor.width / 2) - overlayLoc[0] - overlay.paddingLeft
        val anchorTopY = anchorTopWindowY - overlayLoc[1] - overlay.paddingTop
        val gapPx = if (modernTv) vp(a, 4.5f) else dp(a, 4)
        val minArrowInset = tipBg.cornerRadius + tipBg.arrowHalfWidth
        val place = TvPlayerToolbarOrder.computeTooltipPlacement(
            contentW,
            contentH,
            anchorCenterX,
            anchorTopY,
            tipW,
            tipH,
            edgeMargin,
            gapPx,
            minArrowInset,
        )

        tipBg.setArrowCenterX(place.arrowCenterX)
        tip.invalidate()
        val lp = tip.layoutParams as FrameLayout.LayoutParams
        if (lp.leftMargin != place.left || lp.topMargin != place.top) {
            lp.leftMargin = place.left
            lp.topMargin = place.top
            tip.layoutParams = lp
        }

        val wasVisible = tip.visibility == View.VISIBLE
        tip.animate().cancel()
        if (!wasVisible) {
            tip.visibility = View.VISIBLE
            if (animateIfNewlyShown && !a.reduced) {
                tip.alpha = 0f
                tip.translationY = (if (modernTv) vp(a, 4f) else dp(a, 4)).toFloat()
                tip.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(110)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                tip.alpha = 1f
                tip.translationY = 0f
            }
        } else {
            tip.alpha = 1f
            tip.translationY = 0f
        }
    }

    @JvmStatic
    fun repositionActiveTooltipIfVisible(host: PlaybackControls) {
        val tip = host.buttonTooltip
        val btn = host.activeTooltipButton
        if (tip == null || tip.visibility != View.VISIBLE || btn == null || !btn.hasFocus()) {
            return
        }
        positionButtonTooltip(host, btn, false)
    }

    @JvmStatic
    fun scheduleHideButtonTooltip(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice() || host.buttonTooltip == null) return
        val prev = host.pendingTooltipHide
        if (prev != null && a.ui != null) {
            a.ui.removeCallbacks(prev)
        }
        val task = Runnable {
            host.pendingTooltipHide = null
            if (a.isFinishing || a.playbackControls !== host) return@Runnable
            val active = host.activeTooltipButton
            if (active != null &&
                active.hasFocus() &&
                active.visibility == View.VISIBLE &&
                a.controlsVisible &&
                !host.dialogOpen &&
                !a.miniMode &&
                (a.playerChrome == null || !a.playerChrome.progressOnlyMode)
            ) {
                return@Runnable
            }
            hideButtonTooltip(host, false)
        }
        host.pendingTooltipHide = task
        if (a.ui != null) {
            a.ui.post(task)
        } else {
            task.run()
        }
    }

    @JvmStatic
    fun hideButtonTooltip(host: PlaybackControls, immediate: Boolean) {
        val a = host.a
        val pending = host.pendingTooltipHide
        if (pending != null && a.ui != null) {
            a.ui.removeCallbacks(pending)
            host.pendingTooltipHide = null
        }
        host.activeTooltipButton = null
        host.activeTooltipKey = null
        val tip = host.buttonTooltip ?: return
        tip.animate().cancel()
        if (immediate || a.reduced || tip.visibility != View.VISIBLE) {
            tip.alpha = 0f
            tip.translationY = 0f
            tip.visibility = View.GONE
            return
        }
        val dur = 90L
        UiCompat.startWithEndAction(
            tip.animate().alpha(0f).setDuration(dur),
            tip,
            dur,
            Runnable {
                val curTip = host.buttonTooltip
                if (curTip != null && host.activeTooltipButton == null) {
                    curTip.visibility = View.GONE
                    curTip.translationY = 0f
                }
            },
        )
    }

    @JvmStatic
    fun refreshTooltipForCurrentFocus(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice() || host.buttonTooltip == null) return
        if (!host.modernTv ||
            !a.controlsVisible ||
            host.dialogOpen ||
            a.miniMode ||
            (a.playerChrome != null && a.playerChrome.progressOnlyMode)
        ) {
            hideButtonTooltip(host, true)
            return
        }
        for ((key, btn) in host.buttons) {
            if (btn != null && btn.visibility == View.VISIBLE && btn.hasFocus()) {
                showButtonTooltip(host, btn, key)
                return
            }
        }
        hideButtonTooltip(host, true)
    }

    @JvmStatic
    fun styleTvTimeline(a: MainActivity, timeline: SeekBar, focused: Boolean) {
        val u = PlayerChrome.modernUnit(a)
        val barH = max(2, (u * (if (focused) 3.8f else 2.4f)).roundToInt())
        val trackBg = GradientDrawable().apply {
            setColor(if (focused) 0x52ffffff else 0x36ffffff)
            cornerRadius = barH * 0.5f
        }
        val secBg = GradientDrawable().apply {
            setColor(0x5affffff)
            cornerRadius = barH * 0.5f
        }
        val progBg = GradientDrawable().apply {
            setColor(0xfff5f7fb.toInt())
            cornerRadius = barH * 0.5f
        }
        val layers = arrayOf<Drawable>(
            trackBg,
            ClipDrawable(secBg, Gravity.LEFT, ClipDrawable.HORIZONTAL),
            ClipDrawable(progBg, Gravity.LEFT, ClipDrawable.HORIZONTAL),
        )
        val ld = object : LayerDrawable(layers) {
            override fun onBoundsChange(bounds: Rect) {
                val cy = bounds.centerY()
                val top = cy - barH / 2
                val bottom = top + barH
                for (i in 0 until numberOfLayers) {
                    getDrawable(i).setBounds(bounds.left, top, bounds.right, bottom)
                }
            }
        }
        ld.setId(0, android.R.id.background)
        ld.setId(1, android.R.id.secondaryProgress)
        ld.setId(2, android.R.id.progress)
        val curProg = timeline.progress
        val curMax = timeline.max
        timeline.progressDrawable = ld
        if (curMax > 0) timeline.max = curMax
        timeline.progress = curProg

        val thumbSize = max(6, (u * (if (focused) 11.0f else 7.5f)).roundToInt())
        val thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(thumbSize, thumbSize)
            setColor(Color.WHITE)
            if (focused) {
                setStroke(max(1, (u * 1.6f).roundToInt()), 0x55ffffff)
            }
        }
        timeline.thumb = thumb
        timeline.thumbOffset = 0
        if (Build.VERSION.SDK_INT >= 21) {
            timeline.splitTrack = false
        }
        val padH = max(4, (u * 5.5f).roundToInt())
        timeline.setPadding(padH, 0, padH, 0)
    }

    @JvmStatic
    fun refreshPlayPauseGlyph(host: PlaybackControls) {
        val a = host.a
        val pp = host.buttons["play-pause"] ?: return
        pp.contentDescription = if (a.playing) "暂停" else "播放"
        if (a.isTvDevice() && !host.modernTv && pp is KinoModernIconButton) {
            val nextText = style1PillLabel(host, TvPlayerToolbarOrder.KEY_PLAY_PAUSE)
            if (!nextText.contentEquals(pp.text)) {
                pp.text = nextText
            }
        }
        pp.invalidate()
        if (host.modernTv && host.activeTooltipButton === pp && pp.hasFocus()) {
            showButtonTooltip(host, pp, TvPlayerToolbarOrder.KEY_PLAY_PAUSE)
        }
    }

    @JvmStatic
    fun focusPrimaryAction(host: PlaybackControls) {
        if (host.a.isTvDevice()) {
            val last = host.lastFocusedModernButton
            if (last != null && last.visibility == View.VISIBLE) {
                last.requestFocus()
                return
            }
            for (b in host.buttons.values) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    b.requestFocus()
                    return
                }
            }
        }
        for (b in host.buttons.values) {
            if (b.visibility == View.VISIBLE) {
                b.requestFocus()
                return
            }
        }
    }

    private fun hasLinesCapability(host: PlaybackControls, live: Boolean): Boolean {
        if (live) return true
        val a = host.a
        val lineCount = host.video?.lines?.size ?: 0
        var qCount = 0
        val activeEp = a.activeEpisode
        if (activeEp != null && activeEp.media != null) {
            val qs = activeEp.media.optJSONArray("qualities")
            if (qs != null) qCount = qs.length()
        }
        val localFile = "local" == (host.site?.key ?: "") ||
            (activeEp != null && NetworkSpeedMonitor.isLocalMediaUrl(activeEp.url))
        val hasCrossSource = a.config != null && a.config.sites != null && a.config.sites.isNotEmpty()
        return TvPlayerToolbarOrder.shouldShowLinesAction(live, lineCount, qCount, localFile, hasCrossSource)
    }

    private fun hasLiveEpgCapability(host: PlaybackControls, live: Boolean): Boolean {
        val a = host.a
        val session = a.liveSession
        if (!live || session == null || session.index < 0) return false
        if (session.epgGuide != null) return true
        if (a.prefs != null && (a.prefs.getString(Prefs.LIVE_EPG_URL, "") ?: "").trim().isNotEmpty()) {
            return true
        }
        val catOpts = session.catalog?.options
        if (catOpts != null) {
            if (!catOpts["epg"].isNullOrBlank() ||
                !catOpts["url-tvg"].isNullOrBlank() ||
                !catOpts["x-tvg-url"].isNullOrBlank()
            ) {
                return true
            }
        }
        val srcOpts = session.source?.options
        if (srcOpts != null && !srcOpts["epg"].isNullOrBlank()) return true
        val ch = if (session.index >= 0 && session.index < session.channels.size) {
            session.channels[session.index]
        } else {
            null
        }
        val chOpts = ch?.options
        if (chOpts != null) {
            if (!chOpts["epg"].isNullOrBlank() ||
                !chOpts["catchup"].isNullOrBlank() ||
                !chOpts["catchup-source"].isNullOrBlank()
            ) {
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun restoreToolbarFocusAfterSubmenu(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice() || !a.controlsVisible) return
        val anchor = host.menuAnchor
        if (anchor is Button &&
            anchor.isAttachedToWindow &&
            anchor.visibility == View.VISIBLE &&
            anchor.isFocusable
        ) {
            anchor.requestFocus()
            return
        }
        val lastBtn = host.lastFocusedModernButton
        if (lastBtn != null && lastBtn.isAttachedToWindow && lastBtn.visibility == View.VISIBLE) {
            lastBtn.requestFocus()
            return
        }
        val lastKey = host.lastFocusedActionKey
        if (!lastKey.isNullOrEmpty()) {
            val byKey = host.buttons[lastKey]
            if (byKey != null && byKey.isAttachedToWindow && byKey.visibility == View.VISIBLE) {
                byKey.requestFocus()
                return
            }
        }
        val allIconBtns = ArrayList<Button>()
        var prevIdx = -1
        var idx = 0
        for ((k, b) in host.buttons) {
            if (b !is KinoModernIconButton) continue
            if (b === lastBtn || k == lastKey) {
                prevIdx = idx
            }
            allIconBtns.add(b)
            idx++
        }
        if (prevIdx >= 0) {
            for (delta in 1 until allIconBtns.size) {
                val right = prevIdx + delta
                if (right < allIconBtns.size && allIconBtns[right].visibility == View.VISIBLE) {
                    allIconBtns[right].requestFocus()
                    return
                }
                val left = prevIdx - delta
                if (left >= 0 && allIconBtns[left].visibility == View.VISIBLE) {
                    allIconBtns[left].requestFocus()
                    return
                }
            }
        }
        for (b in allIconBtns) {
            if (b.visibility == View.VISIBLE) {
                b.requestFocus()
                return
            }
        }
        if (host.timeline != null && host.timeline.visibility == View.VISIBLE) {
            host.timeline.requestFocus()
        }
    }

    @JvmStatic
    fun syncModernActionVisibility(host: PlaybackControls) {
        val a = host.a
        if (!a.isTvDevice()) return
        val live = "live" == host.site.key
        val multiOrLive = live || (a.activeLine != null && a.activeLine.episodes != null && a.activeLine.episodes.size > 1)
        val prevFocused = a.currentFocus

        fun setVis(key: String, visible: Boolean) {
            val btn = host.buttons[key]
            if (btn is KinoModernIconButton) {
                btn.visibility = if (visible) View.VISIBLE else View.GONE
            }
        }

        setVis(TvPlayerToolbarOrder.KEY_NEXT_EPISODE, multiOrLive)
        setVis(TvPlayerToolbarOrder.KEY_EPISODES, multiOrLive)
        setVis(TvPlayerToolbarOrder.KEY_LINES, hasLinesCapability(host, live))
        setVis(TvPlayerToolbarOrder.KEY_SKIP_INTRO, !live)
        setVis(TvPlayerToolbarOrder.KEY_SKIP_OUTRO, !live)
        setVis(TvPlayerToolbarOrder.KEY_SPEED, !live)
        setVis(
            TvPlayerToolbarOrder.KEY_DANMAKU,
            !live && (host.modernTv || host.danmuController.playbackDanmuConfig().enabled),
        )
        setVis(TvPlayerToolbarOrder.KEY_TRACKS, !live)
        setVis(TvPlayerToolbarOrder.KEY_SUBTITLES, !live)
        setVis(TvPlayerToolbarOrder.KEY_AUDIO_TRACKS, !live)
        setVis(TvPlayerToolbarOrder.KEY_EPG, hasLiveEpgCapability(host, live))

        if (!host.modernTv && host.classicGroupDividers.isNotEmpty()) {
            val visKeys = ArrayList<String>()
            for ((k, b) in host.buttons) {
                if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                    visKeys.add(k)
                }
            }
            for (dIdx in host.classicGroupDividers.indices) {
                val div = host.classicGroupDividers[dIdx]
                val beforeK = host.classicDividerBeforeKey[dIdx]
                val afterK = host.classicDividerAfterKey[dIdx]
                val idxBefore = visKeys.indexOf(beforeK)
                val idxAfter = visKeys.indexOf(afterK)
                var showDiv = false
                if (idxBefore >= 0 && idxBefore + 1 < visKeys.size) {
                    val nextVisKey = visKeys[idxBefore + 1]
                    if (nextVisKey == afterK ||
                        (idxAfter < 0 &&
                            TvPlayerToolbarOrder.groupBucket(beforeK, live) !=
                            TvPlayerToolbarOrder.groupBucket(nextVisKey, live))
                    ) {
                        var earlierDividerAlreadyShown = false
                        for (prev in 0 until dIdx) {
                            if (host.classicGroupDividers[prev].visibility == View.VISIBLE &&
                                visKeys.indexOf(host.classicDividerBeforeKey[prev]) == idxBefore
                            ) {
                                earlierDividerAlreadyShown = true
                                break
                            }
                        }
                        showDiv = !earlierDividerAlreadyShown &&
                            TvPlayerToolbarOrder.groupBucket(beforeK, live) !=
                            TvPlayerToolbarOrder.groupBucket(nextVisKey, live)
                    }
                }
                div.visibility = if (showDiv) View.VISIBLE else View.GONE
            }
        }

        val vis = ArrayList<Button>()
        for (b in host.buttons.values) {
            if (b is KinoModernIconButton && b.visibility == View.VISIBLE) {
                vis.add(b)
            }
        }
        if (vis.isEmpty()) return

        val sleepVisible = host.sleepWarningPill != null && host.sleepWarningPill.isShowing()
        val sleepExtendId = if (host.sleepWarningPill != null) host.sleepWarningPill.getExtendButtonId() else View.NO_ID
        val progressVisible = a.playerChrome == null ||
            a.playerChrome.progress == null ||
            a.playerChrome.progress.visibility == View.VISIBLE
        val hasSeekbar = PlaybackControls.isSeekTimelineFocusable(
            live,
            host.timeline != null && host.timeline.visibility == View.VISIBLE,
            progressVisible,
        )
        for (i in vis.indices) {
            val cur = vis[i]
            val prev = vis[(i - 1 + vis.size) % vis.size]
            val nxt = vis[(i + 1) % vis.size]
            cur.nextFocusLeftId = prev.id
            cur.nextFocusRightId = nxt.id
            cur.nextFocusUpId = if (hasSeekbar) {
                host.timeline.id
            } else {
                SleepTimerSheet.resolveActionUpFocusId(sleepVisible, sleepExtendId, cur.id)
            }
            cur.nextFocusDownId = cur.id
            val isFirst = i == 0
            val isLast = i == vis.size - 1
            cur.setOnKeyListener { _, keyCode, event ->
                if (isFirst && keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (event.action == KeyEvent.ACTION_DOWN) prev.requestFocus()
                    return@setOnKeyListener true
                }
                if (isLast && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    if (event.action == KeyEvent.ACTION_DOWN) nxt.requestFocus()
                    return@setOnKeyListener true
                }
                false
            }
        }
        if (host.lastFocusedModernButton == null || host.lastFocusedModernButton.visibility != View.VISIBLE) {
            host.lastFocusedModernButton = vis[0]
        }
        if (prevFocused is KinoModernIconButton && prevFocused.visibility != View.VISIBLE) {
            restoreToolbarFocusAfterSubmenu(host)
        }
        host.timeline.nextFocusUpId = SleepTimerSheet.resolveActionUpFocusId(
            sleepVisible,
            sleepExtendId,
            host.timeline.id,
        )
        host.timeline.nextFocusDownId = host.lastFocusedModernButton.id
        refreshTooltipForCurrentFocus(host)
    }

    @JvmStatic
    fun relayout(host: PlaybackControls, mobileLandscape: Boolean) {
        if (mobileLandscape != host.currentMobileLandscape || host.dockOverlay.childCount == 0) {
            host.currentMobileLandscape = mobileLandscape
            rebuildToolDock(host, mobileLandscape)
        }
        val fsTool = host.buttons["fullscreen-tool"]
        if (fsTool != null) {
            fsTool.text = if (mobileLandscape) "竖屏" else "全屏"
        }
        if (host.a.isTvDevice()) {
            repositionActiveTooltipIfVisible(host)
        }
    }

    @JvmStatic
    fun rebuildToolDock(host: PlaybackControls, mobileLandscape: Boolean) {
        val a = host.a
        host.dockOverlay.removeAllViews()
        val tv = a.isTvDevice()
        val fsTool = host.buttons["fullscreen-tool"]
        if (fsTool != null) {
            fsTool.text = if (mobileLandscape) "竖屏" else "全屏"
        }
        if (!tv) {
            val col = a.vertical()
            col.isMotionEventSplittingEnabled = false
            col.gravity = Gravity.CENTER_HORIZONTAL
            col.clipChildren = false
            col.clipToPadding = false
            col.setPadding(dp(a, 1), dp(a, 2), dp(a, 1), dp(a, 2))
            for (b in host.buttons.values) {
                if (b.visibility == View.GONE) continue
                (b.parent as? ViewGroup)?.removeView(b)
                b.setSingleLine(true)
                b.textSize = 11f
                b.minHeight = 0
                b.minimumHeight = 0
                val padH = dp(a, 2)
                b.setPadding(padH, 0, padH, 0)
                val w = dp(a, if (mobileLandscape) 40 else 44)
                val h = dp(a, if (mobileLandscape) 30 else 33)
                val size = LinearLayout.LayoutParams(w, h)
                size.setMargins(dp(a, 1), dp(a, 2), dp(a, 1), dp(a, 2))
                col.addView(b, size)
            }
            val vScroller = object : ScrollView(a) {
                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.onInterceptTouchEvent(ev)
                }

                override fun onTouchEvent(ev: MotionEvent): Boolean {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return super.onTouchEvent(ev)
                }
            }
            vScroller.isVerticalScrollBarEnabled = false
            vScroller.isFillViewport = true
            vScroller.clipChildren = true
            vScroller.clipToPadding = true
            vScroller.addView(col, FrameLayout.LayoutParams(-1, -2))
            host.dockOverlay.addView(vScroller, LinearLayout.LayoutParams(-1, -1))
            return
        }

        val modernTv = host.modernTv
        host.classicGroupDividers.clear()
        host.classicDividerBeforeKey.clear()
        host.classicDividerAfterKey.clear()
        host.classicDockScroller = null
        val live = "live" == host.site.key
        val row = a.row()
        row.gravity = if (modernTv) (Gravity.START or Gravity.CENTER_VERTICAL) else Gravity.CENTER
        row.clipChildren = false
        row.clipToPadding = false
        val d = vp(a, 34f)
        val mH = vp(a, 4.5f)
        val mV = vp(a, if (modernTv) 3.0f else 2.0f)
        var prevKey: String? = null
        var firstModern = true
        for ((k, b) in host.buttons) {
            if (b !is KinoModernIconButton) continue
            (b.parent as? ViewGroup)?.removeView(b)
            if (!modernTv &&
                prevKey != null &&
                TvPlayerToolbarOrder.groupBucket(prevKey, live) != TvPlayerToolbarOrder.groupBucket(k, live)
            ) {
                val divider = View(a)
                divider.tag = "toolbar-group-gap"
                divider.isFocusable = false
                divider.isClickable = false
                divider.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                divider.setBackgroundColor(0x2effffff)
                val divLp = LinearLayout.LayoutParams(max(1, dp(a, 1)), vp(a, 18f))
                divLp.gravity = Gravity.CENTER_VERTICAL
                divLp.setMargins(vp(a, 6f), 0, vp(a, 6f), 0)
                row.addView(divider, divLp)
                host.classicGroupDividers.add(divider)
                host.classicDividerBeforeKey.add(prevKey)
                host.classicDividerAfterKey.add(k)
            }
            val size = if (modernTv) LinearLayout.LayoutParams(d, d) else LinearLayout.LayoutParams(-2, d)
            val leftM = if (modernTv && firstModern) 0 else mH
            size.setMargins(leftM, mV, mH, mV)
            row.addView(b, size)
            firstModern = false
            prevKey = k
        }
        if (!modernTv) {
            val hsv = HorizontalScrollView(a)
            hsv.tag = "classic-dock-scroller"
            hsv.isHorizontalScrollBarEnabled = false
            hsv.isSmoothScrollingEnabled = true
            hsv.overScrollMode = View.OVER_SCROLL_NEVER
            hsv.clipChildren = false
            hsv.clipToPadding = false
            hsv.isFocusable = false
            row.setPadding(vp(a, 6f), vp(a, 5f), vp(a, 6f), vp(a, 5f))
            hsv.addView(row, FrameLayout.LayoutParams(-2, -2))
            host.classicDockScroller = hsv
            host.dockOverlay.addView(hsv, LinearLayout.LayoutParams(-2, -2))
        } else {
            val rowLp = LinearLayout.LayoutParams(-2, -2)
            rowLp.gravity = Gravity.START or Gravity.CENTER_VERTICAL
            host.dockOverlay.addView(row, rowLp)
        }
        syncModernActionVisibility(host)
    }

    @JvmStatic
    fun registerHiddenAction(host: PlaybackControls, key: String, action: Runnable) {
        val b = host.a.button(
            key,
            key,
            Runnable {
                host.menuAnchor = host.buttons["more"]
                action.run()
            },
        )
        b.visibility = View.GONE
        host.buttons[key] = b
    }

    @JvmStatic
    fun style1PillLabel(host: PlaybackControls, key: String): String {
        val live = host.site != null && "live" == host.site.key
        val eng = if (host.a.prefs != null) host.a.prefs.getInt(Prefs.PLAYER_ENGINE, 0) else 0
        return TvPlayerToolbarOrder.classicPillLabel(key, live, host.effectivePlaybackSpeed(), host.a.playing, eng)
    }

    @JvmStatic
    fun addModernIcon(
        host: PlaybackControls,
        row: LinearLayout,
        label: String,
        key: String,
        iconKind: Int,
        action: Runnable,
    ): Button {
        val a = host.a
        val modernTv = host.modernTv
        val b = KinoModernIconButton(host, iconKind)
        b.tag = key
        b.contentDescription = label
        UiCompat.setDefaultFocusHighlightEnabled(b, false)
        b.isFocusable = true
        b.isFocusableInTouchMode = true
        b.isClickable = true
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = 0
        b.minimumHeight = 0
        val d = vp(a, 34f)
        val radiusDp = max(12, ((d * 0.5f) / a.resources.displayMetrics.density).roundToInt())
        val iconPadLeft = vp(a, 10f)
        val iconDrawDiam = vp(a, 18f)
        val pillPadLeft = iconPadLeft + iconDrawDiam + vp(a, 5f)
        val pillPadRight = vp(a, 12f)
        if (modernTv) {
            b.text = label
            b.setHorizontallyScrolling(false)
            b.gravity = Gravity.LEFT or Gravity.TOP
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, 0f)
            b.setTextColor(Color.TRANSPARENT)
            b.setPadding(0, 0, 0, 0)
        } else {
            val u = PlayerChrome.modernUnit(a)
            b.iconPadLeft = iconPadLeft
            b.iconDrawDiam = iconDrawDiam
            b.text = style1PillLabel(host, key)
            b.setSingleLine(true)
            b.setHorizontallyScrolling(false)
            b.gravity = Gravity.CENTER_VERTICAL or Gravity.LEFT
            b.setTextSize(TypedValue.COMPLEX_UNIT_PX, u * 12.2f)
            b.typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            b.setTextColor(0xfff5f7fb.toInt())
            b.setPadding(pillPadLeft, 0, pillPadRight, 0)
        }
        val idleCircle = GradientDrawable()
        idleCircle.setColor(if (modernTv) Color.TRANSPARENT else 0x26ffffff)
        idleCircle.cornerRadius = d * 0.5f
        b.background = idleCircle
        a.pressFeedback(b)
        b.setOnClickListener {
            host.menuAnchor = host.buttons[key]
            action.run()
        }
        b.setOnFocusChangeListener { _, focused ->
            if (focused) {
                host.lastFocusedModernButton = b
                host.lastFocusedActionKey = key
                host.timeline.nextFocusDownId = b.id
                if (modernTv) {
                    showButtonTooltip(host, b, key)
                } else {
                    val scroller = host.classicDockScroller
                    if (scroller != null) {
                        val targetX = max(0, b.left - (scroller.width - b.width) / 2)
                        if (a.reduced) scroller.scrollTo(targetX, 0) else scroller.smoothScrollTo(targetX, 0)
                    }
                }
            } else if (modernTv) {
                scheduleHideButtonTooltip(host)
            }
            if (modernTv) {
                FocusMotion.style(
                    a,
                    b,
                    focused,
                    Color.TRANSPARENT,
                    MainActivity.WHITE,
                    radiusDp,
                    Color.TRANSPARENT,
                    Color.TRANSPARENT,
                    false,
                    1.12f,
                )
                b.setPadding(0, 0, 0, 0)
            } else {
                FocusMotion.style(
                    a,
                    b,
                    focused,
                    0x26ffffff,
                    0xfff5f7fb.toInt(),
                    radiusDp,
                    0xfff5f7fb.toInt(),
                    0xff14161b.toInt(),
                    false,
                    1.07f,
                )
                b.setPadding(pillPadLeft, 0, pillPadRight, 0)
            }
            b.invalidate()
        }
        val mH = vp(a, if (modernTv) 5.5f else 4.5f)
        val mV = vp(a, if (modernTv) 3.0f else 2.0f)
        val size = if (modernTv) LinearLayout.LayoutParams(d, d) else LinearLayout.LayoutParams(-2, d)
        size.setMargins(mH, mV, mH, mV)
        row.addView(b, size)
        host.buttons[key] = b
        return b
    }

    @JvmStatic
    fun addClassicButton(
        host: PlaybackControls,
        row: LinearLayout,
        title: String,
        key: String,
        action: Runnable,
    ): Button {
        val a = host.a
        val b = a.button(
            title,
            key,
            Runnable {
                host.menuAnchor = host.buttons[key]
                action.run()
            },
        )
        b.setSingleLine(true)
        b.ellipsize = TextUtils.TruncateAt.END
        b.textSize = if (a.isTvDevice()) 12.5f else 13f
        b.minWidth = 0
        b.minimumWidth = 0
        b.minHeight = dp(a, 42)
        b.minimumHeight = dp(a, 42)
        b.background = a.bg(0x16ffffff, 19f)
        val padH = dp(a, if (a.isTvDevice()) 4 else 6)
        b.setPadding(padH, 0, padH, 0)
        b.setOnFocusChangeListener { _, focused ->
            if (a.isTvDevice()) {
                if (focused) showButtonTooltip(host, b, key) else scheduleHideButtonTooltip(host)
            }
            FocusMotion.style(
                a,
                b,
                focused,
                0x16ffffff,
                MainActivity.WHITE,
                19,
                MainActivity.WHITE,
                MainActivity.DARK,
                false,
                1.025f,
            )
            b.setPadding(padH, 0, padH, 0)
        }
        val btnWidth = dp(a, if (a.isTvDevice()) 58 else 68)
        val marginH = dp(a, if (a.isTvDevice()) 3 else 4)
        val size = LinearLayout.LayoutParams(btnWidth, dp(a, 42))
        size.setMargins(marginH, dp(a, 4), marginH, dp(a, 4))
        row.addView(b, size)
        host.buttons[key] = b
        return b
    }

    @JvmStatic
    fun updateLabels(host: PlaybackControls) {
        val a = host.a
        var classicPillTextChanged = false
        val rate = host.effectivePlaybackSpeed()
        val speedBtn = host.buttons["speed"]
        if (speedBtn != null) {
            if (speedBtn is KinoModernIconButton) {
                speedBtn.contentDescription = if (abs(rate - 1f) < 0.01f) "倍速" else "倍速 ${rate}×"
                if (a.isTvDevice() && !host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SPEED)
                    if (!nextLabel.contentEquals(speedBtn.text)) {
                        speedBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
            } else if (a.isTvDevice()) {
                speedBtn.text = if (abs(rate - 1f) < 0.01f) "倍速" else "${rate}×"
            } else {
                speedBtn.text = "${rate}×"
            }
        }
        val introBtn = host.buttons["skip-intro-tool"]
        if (introBtn != null) {
            val s = PlaybackControls.getVideoIntro(a, host.site, host.video)
            if (a.isTvDevice()) {
                val fmt = if (s > 0) PlaybackController.formatTime(s * 1000) else ""
                introBtn.contentDescription = if (s > 0) {
                    "片头 $fmt · 单击设当前 / 双击编辑"
                } else {
                    "片头 · 单击设当前 / 双击编辑"
                }
                if (introBtn !is KinoModernIconButton) {
                    introBtn.text = if (s > 0) "片头 $fmt" else "片头"
                } else if (!host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SKIP_INTRO)
                    if (!nextLabel.contentEquals(introBtn.text)) {
                        introBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
                introBtn.invalidate()
            } else if (introBtn is KinoModernIconButton) {
                introBtn.contentDescription = if (s > 0) "片头 ${s}s" else "片头"
                introBtn.invalidate()
            } else {
                introBtn.text = if (s > 0) "${s}s" else "片头"
            }
        }
        val outroBtn = host.buttons["skip-outro-tool"]
        if (outroBtn != null) {
            val s = PlaybackControls.getVideoOutro(a, host.site, host.video)
            if (a.isTvDevice()) {
                val fmt = if (s > 0) PlaybackController.formatTime(s * 1000) else ""
                outroBtn.contentDescription = if (s > 0) {
                    "片尾 结束前 $fmt · 单击设当前 / 双击编辑"
                } else {
                    "片尾 · 单击设当前 / 双击编辑"
                }
                if (outroBtn !is KinoModernIconButton) {
                    outroBtn.text = if (s > 0) "片尾 $fmt" else "片尾"
                } else if (!host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_SKIP_OUTRO)
                    if (!nextLabel.contentEquals(outroBtn.text)) {
                        outroBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
                outroBtn.invalidate()
            } else if (outroBtn is KinoModernIconButton) {
                outroBtn.contentDescription = if (s > 0) "片尾 ${s}s" else "片尾"
                outroBtn.invalidate()
            } else {
                outroBtn.text = if (s > 0) "${s}s" else "片尾"
            }
        }
        val decBtn = host.buttons["decoder"]
        if (decBtn != null) {
            val eng = a.prefs.getInt(Prefs.PLAYER_ENGINE, 0)
            val engLabel = when (eng) {
                3 -> "MPV"
                2 -> "IJK"
                1 -> "系统"
                else -> "Exo"
            }
            if (decBtn is KinoModernIconButton) {
                decBtn.contentDescription = "解码 · $engLabel"
                if (a.isTvDevice() && !host.modernTv) {
                    val nextLabel = style1PillLabel(host, TvPlayerToolbarOrder.KEY_DECODER)
                    if (!nextLabel.contentEquals(decBtn.text)) {
                        decBtn.text = nextLabel
                        classicPillTextChanged = true
                    }
                }
                decBtn.invalidate()
            } else {
                decBtn.text = engLabel
            }
        }
        refreshPlayPauseGlyph(host)
        if (classicPillTextChanged && a.isTvDevice() && !host.modernTv && a.playerChrome != null) {
            a.playerChrome.scheduleLayout()
        }
        val activeTip = host.activeTooltipButton
        if (host.modernTv && a.isTvDevice() && activeTip != null && activeTip.hasFocus()) {
            refreshTooltipForCurrentFocus(host)
        }
        host.danmuController.refreshDanmuBadgeIcon()
    }
}
