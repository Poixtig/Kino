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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.delay
import java.util.WeakHashMap

/**
 * Cold-start Android TV launch splash implementing adaptive Light Cone Beam Reveal (02 · 柔光层次光锥):
 * - Runs on `android.R.id.content` in parallel while HomeScreen loads data & first-screen posters.
 * - Pure Compose [Canvas] + [graphicsLayer] (zero `saveLayer`, zero bitmap decode, 60fps on weak TV GPUs).
 * - Matches `@color/window_background` (`#0E0F11`) to eliminate cold-start frame flash.
 * - Adaptive pacing driven by actual Home load speed:
 *   - Instant ready (<8% progress): dismisses immediately in 140ms without forcing a reveal.
 *   - Mid-reveal ready (8%..92%): smoothly accelerates remaining beam projection to finish in 80–160ms,
 *     then exits in 140ms so entry is both fast and visually complete.
 *   - Slow/cold load (>92%): plays full 960ms cinema cadence, exits immediately once ready, capped at 1.8s.
 */
internal object KinoComposeLaunchSplash {

    private const val ANIM_DURATION_MS = 960
    private const val CATCHUP_MIN_MS = 80
    private const val CATCHUP_MAX_MS = 160
    private const val FADE_OUT_MS = 140
    private const val SAFETY_CEILING_MS = 1800L

    private val BG_OBSIDIAN = Color(0xFF0E0F11)
    private val LENS_BRIGHT = Color(0xFFFF5A47)
    private val LENS_DEEP = Color(0xFFD92E20)
    private val CONE_BRIGHT = Color(0xFFF2F4F8)
    private val CONE_MID = Color(0xFFE6EBF3)
    private val CONE_EDGE = Color(0xFFCED7E6)

    private val CINEMA_EASE = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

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
                LightConeBeamSplashContent(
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

    @Composable
    private fun LightConeBeamSplashContent(
        contentReady: Boolean,
        onFinished: () -> Unit,
    ) {
        val progress = remember { Animatable(0f) }
        val exitAlpha = remember { Animatable(1f) }
        val exitScale = remember { Animatable(1f) }
        val dismissing = remember { mutableStateOf(false) }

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
                exitScale.animateTo(
                    targetValue = 1.02f,
                    animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutLinearInEasing),
                )
            }
        }

        LaunchedEffect(dismissing.value) {
            if (dismissing.value) {
                exitAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutLinearInEasing),
                )
                onFinished()
            }
        }

        val conePath = remember { buildLightConePath() }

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
            // Subtle theater ambient glow behind the projector lens & beam (single radial gradient, zero saveLayer)
            Canvas(modifier = Modifier.size(460.dp)) {
                val t = progress.value
                val glowAlpha = when {
                    t < 0.12f -> 0f
                    t < 0.62f -> CINEMA_EASE.transform((t - 0.12f) / 0.50f) * 0.90f
                    else -> 0.90f - ((t - 0.62f) / 0.38f) * 0.14f
                }
                if (glowAlpha > 0.005f) {
                    val glowCenter = Offset(size.width * 0.44f, size.height * 0.50f)
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to LENS_DEEP.copy(alpha = 0.18f * glowAlpha),
                            0.38f to CONE_BRIGHT.copy(alpha = 0.055f * glowAlpha),
                            1.0f to Color.Transparent,
                            center = glowCenter,
                            radius = size.minDimension * 0.48f,
                        ),
                        radius = size.minDimension * 0.48f,
                        center = glowCenter,
                    )
                }
            }

            // Pure Light Cone Beam mark (no text, optically centered in 100x100 viewport)
            Canvas(modifier = Modifier.size(220.dp)) {
                drawLightConeBeamLogo(progress.value, conePath)
            }
        }
    }

    /**
     * Exact G2-continuous cubic-Bezier Light Cone silhouette in 100x100 normalized space:
     * M 41 42.6 L 71.8 26.8 C 75.2 25.1 79 27.6 79 31.4 V 68.6
     * C 79 72.4 75.2 74.9 71.8 73.2 L 41 57.4 C 39.1 56.4 38 54.5 38 52.4
     * V 47.6 C 38 45.5 39.1 43.6 41 42.6 Z
     */
    private fun buildLightConePath(): Path = Path().apply {
        moveTo(41f, 42.6f)
        lineTo(71.8f, 26.8f)
        cubicTo(75.2f, 25.1f, 79f, 27.6f, 79f, 31.4f)
        lineTo(79f, 68.6f)
        cubicTo(79f, 72.4f, 75.2f, 74.9f, 71.8f, 73.2f)
        lineTo(41f, 57.4f)
        cubicTo(39.1f, 56.4f, 38f, 54.5f, 38f, 52.4f)
        lineTo(38f, 47.6f)
        cubicTo(38f, 45.5f, 39.1f, 43.6f, 41f, 42.6f)
        close()
    }

    private fun DrawScope.drawLightConeBeamLogo(t: Float, conePath: Path) {
        val sx = size.width / 100f
        val sy = size.height / 100f
        val lensCenter = Offset(24f, 50f)
        val conePivot = Offset(38f, 50f)

        withTransform({ scale(sx, sy, Offset.Zero) }) {
            // 1. Expanding projector light cone (0.18..0.76) with left-bright -> right-soft gradient
            if (t >= 0.18f) {
                val p = ((t - 0.18f) / 0.58f).coerceIn(0f, 1f)
                val eased = CINEMA_EASE.transform(p)
                val coneAlpha = ((t - 0.18f) / 0.14f).coerceIn(0f, 1f)
                val scaleX = 0.08f + eased * 0.92f
                val scaleY = 0.68f + eased * 0.32f
                withTransform({ scale(scaleX, scaleY, conePivot) }) {
                    drawPath(
                        path = conePath,
                        brush = Brush.linearGradient(
                            0.0f to CONE_BRIGHT.copy(alpha = coneAlpha),
                            0.65f to CONE_MID.copy(alpha = 0.92f * coneAlpha),
                            1.0f to CONE_EDGE.copy(alpha = 0.72f * coneAlpha),
                            start = Offset(38f, 50f),
                            end = Offset(79f, 50f),
                        ),
                    )
                }
            }

            // 2. Subtle aperture focus ring pulse around crimson lens (0.04..0.56)
            if (t in 0.04f..0.56f) {
                val ringP = ((t - 0.04f) / 0.52f).coerceIn(0f, 1f)
                val ringAlpha = if (ringP < 0.30f) {
                    (ringP / 0.30f) * 0.52f
                } else {
                    (1f - (ringP - 0.30f) / 0.70f) * 0.52f
                }
                val ringRadius = 8.2f * (0.95f + CINEMA_EASE.transform(ringP) * 1.45f)
                if (ringAlpha > 0.008f) {
                    drawCircle(
                        color = LENS_BRIGHT.copy(alpha = ringAlpha),
                        radius = ringRadius,
                        center = lensCenter,
                        style = Stroke(width = 1.15f),
                    )
                }
            }

            // 3. Crimson projector lens dot ignition (0.00..0.34)
            val dotP = (t / 0.34f).coerceIn(0f, 1f)
            val dotEased = CINEMA_EASE.transform(dotP)
            val dotAlpha = (t / 0.16f).coerceIn(0f, 1f)
            val dotRadius = 8.2f * (0.45f + dotEased * 0.55f)
            if (dotAlpha > 0.005f) {
                val highlightCenter = Offset(
                    lensCenter.x - dotRadius * 0.24f,
                    lensCenter.y - dotRadius * 0.30f,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        0.0f to LENS_BRIGHT.copy(alpha = dotAlpha),
                        1.0f to LENS_DEEP.copy(alpha = dotAlpha),
                        center = highlightCenter,
                        radius = dotRadius * 1.35f,
                    ),
                    radius = dotRadius,
                    center = lensCenter,
                )
            }
        }
    }
}
