// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.poixtig.kino.TvGlassTier
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.WeakHashMap

/**
 * Cold-start Android TV launch splash implementing pure monochrome Kinema 24 Glide (帧流滑入 · 640ms):
 * - Runs on `android.R.id.content` in parallel while HomeScreen loads data & first-screen posters.
 * - Pure Compose [Canvas] + [graphicsLayer] (zero `saveLayer`, zero bitmap decode, 60fps on weak TV GPUs).
 * - Matches `@color/window_background` (`#0E0F11`) to eliminate cold-start frame flash.
 * - Weak TV GPU gate ([TvGlassTier.isWeakTvGpu]): skips full-screen radial ambient gradient overdraw.
 * - Choreography (non-uniform wake, single Lead element):
 *   - Lead sphere glides horizontally into focus (0..600ms, CubicBezier(0.22, 1, 0.36, 1)).
 *   - Three 24fps motion crescents emerge in its wake with shrinking gaps (75ms / 130ms / 170ms).
 *   - Geometric KINO wordmark locks in cleanly on settle (240..640ms).
 * - Adaptive pacing driven by actual Home load speed:
 *   - Instant ready (<8% progress): dismisses immediately in 140ms without forcing a reveal.
 *   - Mid-reveal ready (8%..92%): smoothly accelerates remaining reveal to finish in 80–160ms,
 *     then exits in 140ms so entry is both fast and visually complete.
 *   - Slow/cold load (>92%): completes 640ms cadence, exits immediately once ready, capped at 1.8s.
 */
internal object KinoComposeLaunchSplash {

    private const val ANIM_DURATION_MS = 640
    private const val CATCHUP_MIN_MS = 80
    private const val CATCHUP_MAX_MS = 160
    private const val FADE_OUT_MS = 140
    private const val SAFETY_CEILING_MS = 1800L

    private val BG_OBSIDIAN = Color(0xFF0E0F11)
    private val INK_MONOCHROME = Color(0xFFEAECEF)

    private val CINEMA_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

    private const val PATH_C1 = "M 83.23 64.01 A 64.00 64.00 0 1 0 83.23 191.99 A 71.00 71.00 0 0 1 83.23 64.01 Z"
    private const val PATH_C2 = "M 115.23 64.01 A 64.00 64.00 0 1 0 115.23 191.99 A 71.00 71.00 0 0 1 115.23 64.01 Z"
    private const val PATH_C3 = "M 147.23 64.01 A 64.00 64.00 0 1 0 147.23 191.99 A 71.00 71.00 0 0 1 147.23 64.01 Z"

    private const val PATH_K = "M 258 82 H 275 V 123 L 316 82 H 340 L 296 126 L 344 174 H 320 L 285 139 L 275 149 V 174 H 258 Z"
    private const val PATH_I = "M 372 82 H 389 V 174 H 372 Z"
    private const val PATH_N = "M 421 174 V 82 H 438 L 476 148 V 82 H 493 V 174 H 476 L 438 108 V 174 Z"
    private const val PATH_O = "M 569 80 A 48 48 0 1 0 569 176 A 48 48 0 1 0 569 80 Z M 569 97 A 31 31 0 1 1 569 159 A 31 31 0 1 1 569 97 Z"

    private class KinemaPaths(
        val c1: Path,
        val c2: Path,
        val c3: Path,
        val k: Path,
        val i: Path,
        val n: Path,
        val o: Path,
    )

    private class SplashSession(
        val view: View,
        val contentReadyState: androidx.compose.runtime.MutableState<Boolean>,
    )

    private val activeSessions = WeakHashMap<Activity, SplashSession>()

    fun showIfNeeded(activity: KinoAppHost) {
        if (!activity.isHostAlive()) return
        val act = activity.asActivity()
        if (activeSessions.containsKey(act)) return
        val contentHost = act.window?.decorView?.findViewById<ViewGroup>(android.R.id.content) ?: return
        KinoComposeAppRoot.ensureInstalled(activity)
        val readyState = mutableStateOf(false)
        try {
            val cv = KinoComposeHostBridge.createComposeView(act) {
                val contentReady by readyState
                KinemaGlideSplashContent(
                    contentReady = contentReady,
                    onFinished = {
                        dismissImmediate(act)
                    },
                )
            }
            cv.tag = "kino-launch-splash"
            cv.isFocusable = false
            cv.isFocusableInTouchMode = false
            cv.isClickable = false
            contentHost.addView(
                cv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            activeSessions[act] = SplashSession(cv, readyState)
        } catch (_: Throwable) {
        }
    }

    fun markContentReady(activity: KinoAppHost) {
        val session = activeSessions[activity.asActivity()] ?: return
        session.contentReadyState.value = true
    }

    fun dismissImmediate(activity: Activity) {
        val session = activeSessions.remove(activity) ?: return
        try {
            (session.view.parent as? ViewGroup)?.removeView(session.view)
        } catch (_: Throwable) {
        }
    }

    private fun parseSvgPath(data: String, evenOdd: Boolean = false): Path {
        return try {
            val path = PathParser().parsePathString(data).toPath()
            if (evenOdd) {
                path.fillType = PathFillType.EvenOdd
            }
            path
        } catch (_: Throwable) {
            Path()
        }
    }

    @Composable
    private fun KinemaGlideSplashContent(
        contentReady: Boolean,
        onFinished: () -> Unit,
    ) {
        val progress = remember { Animatable(0f) }
        val exitAlpha = remember { Animatable(1f) }
        val exitScale = remember { Animatable(1f) }
        val dismissing = remember { mutableStateOf(false) }
        val weakGpu = remember { TvGlassTier.isWeakTvGpu() }

        LaunchedEffect(Unit) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = ANIM_DURATION_MS, easing = LinearEasing),
            )
        }

        // Safety ceiling: if network/home is slow or empty, never stall on splash
        LaunchedEffect(Unit) {
            delay(SAFETY_CEILING_MS)
            if (!dismissing.value) {
                dismissing.value = true
            }
        }

        // Adaptive pacing: follow actual Home load speed
        LaunchedEffect(contentReady) {
            if (contentReady && !dismissing.value) {
                val current = progress.value
                if (current in 0.08f..0.92f) {
                    val catchupMs = ((1f - current) * CATCHUP_MAX_MS.toFloat())
                        .toInt()
                        .coerceIn(CATCHUP_MIN_MS, CATCHUP_MAX_MS)
                    progress.animateTo(
                        targetValue = 1f,
                        animationSpec = tween(durationMillis = catchupMs, easing = CINEMA_EASE),
                    )
                }
                dismissing.value = true
            }
        }

        LaunchedEffect(dismissing.value) {
            if (dismissing.value) {
                coroutineScope {
                    launch {
                        exitScale.animateTo(
                            targetValue = 1.02f,
                            animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutLinearInEasing),
                        )
                    }
                    exitAlpha.animateTo(
                        targetValue = 0f,
                        animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutLinearInEasing),
                    )
                }
                onFinished()
            }
        }

        val paths = remember {
            KinemaPaths(
                c1 = parseSvgPath(PATH_C1),
                c2 = parseSvgPath(PATH_C2),
                c3 = parseSvgPath(PATH_C3),
                k = parseSvgPath(PATH_K),
                i = parseSvgPath(PATH_I),
                n = parseSvgPath(PATH_N),
                o = parseSvgPath(PATH_O, evenOdd = true),
            )
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    alpha = exitAlpha.value
                    scaleX = exitScale.value
                    scaleY = exitScale.value
                }
                .background(BG_OBSIDIAN),
            contentAlignment = Alignment.Center,
        ) {
            // Subtle monochrome ambient light behind lockup (skipped on weak TV GPUs to avoid overdraw)
            if (!weakGpu) {
                Canvas(modifier = Modifier.size(520.dp)) {
                    val glowAlpha = CINEMA_EASE.transform(progress.value.coerceIn(0f, 1f))
                    if (glowAlpha > 0.005f) {
                        val glowCenter = Offset(size.width * 0.50f, size.height * 0.50f)
                        drawCircle(
                            brush = Brush.radialGradient(
                                0.0f to INK_MONOCHROME.copy(alpha = 0.065f * glowAlpha),
                                1.0f to Color.Transparent,
                                center = glowCenter,
                                radius = size.minDimension * 0.50f,
                            ),
                            radius = size.minDimension * 0.50f,
                            center = glowCenter,
                        )
                    }
                }
            }

            // Pure monochrome Kinema 24 + KINO lockup (663 x 256 canonical viewBox)
            Canvas(modifier = Modifier.size(width = 398.dp, height = 154.dp)) {
                drawKinemaGlideLockup(progress.value, paths)
            }
        }
    }

    private fun DrawScope.drawKinemaGlideLockup(t: Float, paths: KinemaPaths) {
        val sx = size.width / 663f
        val sy = size.height / 256f

        withTransform({ scale(sx, sy, Offset.Zero) }) {
            // Symbol group: translate(32, 28) scale(0.78)
            withTransform({
                translate(left = 32f, top = 28f)
                scale(0.78f, 0.78f, Offset.Zero)
            }) {
                // Non-uniform shrinking wake delays: 75ms (0.117), 130ms (0.203), 170ms (0.266)
                drawCrescent(paths.c1, t, start = 0.117f, dur = 0.594f, startDx = -14f)
                drawCrescent(paths.c2, t, start = 0.203f, dur = 0.625f, startDx = -18f)
                drawCrescent(paths.c3, t, start = 0.266f, dur = 0.656f, startDx = -22f)

                // Lead focal sphere: 0..600ms (0.00..0.9375)
                val dotP = (t / 0.9375f).coerceIn(0f, 1f)
                val dotEase = CINEMA_EASE.transform(dotP)
                val dotAlpha = (dotP / 0.16f).coerceIn(0f, 1f)
                val dotDx = -96f * (1f - dotEase)
                val dotScale = 0.90f + 0.10f * dotEase
                if (dotAlpha > 0.005f) {
                    val pivot = Offset(178f, 128f)
                    withTransform({
                        translate(left = dotDx, top = 0f)
                        scale(dotScale, dotScale, pivot)
                    }) {
                        drawCircle(
                            color = INK_MONOCHROME.copy(alpha = dotAlpha),
                            radius = 60f,
                            center = pivot,
                        )
                    }
                }
            }

            // Geometric KINO wordmark: 240..640ms (0.375..1.00)
            if (t >= 0.375f) {
                val wp = ((t - 0.375f) / 0.625f).coerceIn(0f, 1f)
                val wEase = CINEMA_EASE.transform(wp)
                val wAlpha = wEase.coerceIn(0f, 1f)
                val wDx = -12f * (1f - wEase)
                if (wAlpha > 0.005f) {
                    val wordColor = INK_MONOCHROME.copy(alpha = wAlpha)
                    withTransform({ translate(left = wDx, top = 0f) }) {
                        drawPath(path = paths.k, color = wordColor)
                        drawPath(path = paths.i, color = wordColor)
                        drawPath(path = paths.n, color = wordColor)
                        drawPath(path = paths.o, color = wordColor)
                    }
                }
            }
        }
    }

    private fun DrawScope.drawCrescent(
        path: Path,
        t: Float,
        start: Float,
        dur: Float,
        startDx: Float,
    ) {
        if (t < start) return
        val p = ((t - start) / dur).coerceIn(0f, 1f)
        val eased = CINEMA_EASE.transform(p)
        val alpha = eased.coerceIn(0f, 1f)
        if (alpha <= 0.005f) return
        val dx = startDx * (1f - eased)
        withTransform({ translate(left = dx, top = 0f) }) {
            drawPath(path = path, color = INK_MONOCHROME.copy(alpha = alpha))
        }
    }
}
