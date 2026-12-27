// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.delay
import java.util.WeakHashMap

/**
 * Cold-start Android TV launch splash implementing Cinema Beam Reveal (方案 1 · 影院光束点亮):
 * - Runs on `android.R.id.content` in parallel while HomeScreen loads data & first-screen posters.
 * - Pure Compose [Canvas] + [graphicsLayer] (zero `saveLayer`, zero bitmap decode, 60fps on weak TV GPUs).
 * - Dismisses smoothly once both the 1.4s reveal finishes AND Home content signals readiness
 *   (with a 2.6s safety ceiling so slow/offline cold starts never stall).
 */
internal object KinoComposeLaunchSplash {

    private const val ANIM_DURATION_MS = 1400
    private const val FADE_OUT_MS = 360
    private const val MAX_WAIT_READY_MS = 1200L

    private val BG_OBSIDIAN = Color(0xFF0E0F11)
    private val KINO_RED = Color(0xFFD8391F)
    private val KINO_CREAM = Color(0xFFF4F1E5)
    private val KINO_SLATE = Color(0xFF2B343D)

    private class SplashSession(
        val view: View,
        val contentReadyState: androidx.compose.runtime.MutableState<Boolean>,
    )

    private val activeSessions = WeakHashMap<Activity, SplashSession>()

    @JvmStatic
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
                CinemaBeamSplashContent(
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

    @JvmStatic
    fun markContentReady(activity: KinoAppHost) {
        val session = activeSessions[activity.asActivity()] ?: return
        session.contentReadyState.value = true
    }

    @JvmStatic
    fun dismissImmediate(activity: Activity) {
        val session = activeSessions.remove(activity) ?: return
        try {
            (session.view.parent as? ViewGroup)?.removeView(session.view)
        } catch (_: Throwable) {
        }
    }

    @Composable
    private fun CinemaBeamSplashContent(
        contentReady: Boolean,
        onFinished: () -> Unit,
    ) {
        val progress = remember { Animatable(0f) }
        val exitAlpha = remember { Animatable(1f) }
        val exitScale = remember { Animatable(1f) }
        val animDone = remember { mutableStateOf(false) }
        val dismissing = remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = ANIM_DURATION_MS, easing = LinearEasing),
            )
            animDone.value = true
            // Safety ceiling: if network/home is slow or empty, dismiss anyway after MAX_WAIT_READY_MS
            delay(MAX_WAIT_READY_MS)
            if (!dismissing.value) {
                dismissing.value = true
            }
        }

        LaunchedEffect(animDone.value, contentReady) {
            if (animDone.value && contentReady && !dismissing.value) {
                delay(120L)
                dismissing.value = true
            }
        }

        LaunchedEffect(dismissing.value) {
            if (dismissing.value) {
                exitScale.animateTo(
                    targetValue = 1.03f,
                    animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutSlowInEasing),
                )
            }
        }

        LaunchedEffect(dismissing.value) {
            if (dismissing.value) {
                exitAlpha.animateTo(
                    targetValue = 0f,
                    animationSpec = tween(durationMillis = FADE_OUT_MS, easing = FastOutSlowInEasing),
                )
                onFinished()
            }
        }

        val paths = remember { buildKinoLogoPaths() }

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
            // Soft ambient cinema glow behind the projector logo (pure radial gradient, zero saveLayer)
            Canvas(modifier = Modifier.size(420.dp)) {
                val t = progress.value
                val glowAlpha = when {
                    t < 0.14f -> 0f
                    t < 0.55f -> easeOutCubic((t - 0.14f) / 0.41f) * 0.92f
                    else -> 0.92f - ((t - 0.55f) / 0.45f) * 0.18f
                }
                if (glowAlpha > 0.005f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            0.0f to KINO_RED.copy(alpha = 0.22f * glowAlpha),
                            0.42f to KINO_CREAM.copy(alpha = 0.06f * glowAlpha),
                            1.0f to Color.Transparent,
                            center = center,
                            radius = size.minDimension * 0.5f,
                        ),
                        radius = size.minDimension * 0.5f,
                        center = center,
                    )
                }
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                // Exact 3-layer Kino projector logo animated in Canvas draw phase
                Canvas(modifier = Modifier.size(196.dp)) {
                    drawCinemaBeamLogo(progress.value, paths)
                }

                Spacer(modifier = Modifier.height(8.dp))

                // KINO wordmark fades in & rises gently during 0.44..0.80
                BasicText(
                    text = "K I N O",
                    style = TextStyle(
                        color = KINO_CREAM,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 6.sp,
                    ),
                    modifier = Modifier.graphicsLayer {
                        val t = progress.value
                        val w = ((t - 0.44f) / 0.36f).coerceIn(0f, 1f)
                        val eased = easeOutCubic(w)
                        alpha = eased
                        translationY = (1f - eased) * 14f
                    },
                )
            }
        }
    }

    private class KinoLogoPaths(
        val reel: Path,
        val body: Path,
        val rearViewfinder: Path,
        val frontHood: Path,
        val beam: Path,
    )

    private fun buildKinoLogoPaths(): KinoLogoPaths {
        fun poly(vararg pts: Float): Path = Path().apply {
            moveTo(pts[0], pts[1])
            var i = 2
            while (i + 1 < pts.size) {
                lineTo(pts[i], pts[i + 1])
                i += 2
            }
            close()
        }
        return KinoLogoPaths(
            reel = poly(
                281f, 121f, 334f, 135f, 360f, 184f, 344f, 234f,
                295f, 258f, 242f, 244f, 222f, 196f, 238f, 144f,
            ),
            body = poly(144f, 255f, 349f, 252f, 349f, 380f, 147f, 380f),
            rearViewfinder = poly(115f, 274f, 146f, 282f, 146f, 320f, 115f, 326f),
            frontHood = poly(347f, 278f, 398f, 262f, 398f, 358f, 347f, 338f),
            beam = poly(
                149f, 141f, 348f, 282f, 266f, 283f, 265f, 319f,
                333f, 390f, 249f, 390f, 119f, 170f,
            ),
        )
    }

    private fun DrawScope.drawCinemaBeamLogo(t: Float, paths: KinoLogoPaths) {
        val sx = size.width / 512f
        val sy = size.height / 512f
        val orbPivot = Offset(135f, 156f)

        withTransform({ scale(sx, sy, Offset.Zero) }) {
            // 1. Dark slate projector silhouette (0.28..0.68)
            val projPhase = ((t - 0.28f) / 0.40f).coerceIn(0f, 1f)
            if (projPhase > 0.005f) {
                val pe = easeOutCubic(projPhase)
                val dx = (1f - pe) * -8f
                val dy = (1f - pe) * -6f
                val pScale = 0.96f + pe * 0.04f
                withTransform({
                    translate(dx, dy)
                    scale(pScale, pScale, Offset(265f, 260f))
                }) {
                    val col = KINO_SLATE.copy(alpha = pe)
                    drawPath(paths.reel, color = col)
                    drawPath(paths.body, color = col)
                    drawPath(paths.rearViewfinder, color = col)
                    drawPath(paths.frontHood, color = col)
                }
            }

            // 2. Warm ivory-cream notched projector light beam (0.16..0.72)
            if (t >= 0.16f) {
                val beamAlpha = ((t - 0.16f) / 0.08f).coerceIn(0f, 1f)
                val beamScale = when {
                    t < 0.58f -> {
                        val p = easeOutQuint((t - 0.16f) / 0.42f)
                        0.06f + p * 0.955f
                    }
                    t < 0.72f -> {
                        val p = (t - 0.58f) / 0.14f
                        1.015f - p * 0.015f
                    }
                    else -> 1f
                }
                withTransform({ scale(beamScale, beamScale, orbPivot) }) {
                    drawPath(paths.beam, color = KINO_CREAM.copy(alpha = beamAlpha))
                }
            }

            // 3. Vermilion orb expanding focus ring (0.00..0.55)
            if (t in 0.02f..0.58f) {
                val ringP = ((t - 0.02f) / 0.53f).coerceIn(0f, 1f)
                val ringAlpha = if (ringP < 0.34f) {
                    (ringP / 0.34f) * 0.65f
                } else {
                    (1f - (ringP - 0.34f) / 0.66f) * 0.65f
                }
                val ringScale = 0.8f + easeOutCubic(ringP) * 1.8f
                if (ringAlpha > 0.01f) {
                    drawCircle(
                        color = KINO_RED.copy(alpha = ringAlpha),
                        radius = 22.5f * ringScale,
                        center = orbPivot,
                        style = Stroke(width = 2.5f),
                    )
                }
            }

            // 4. Vermilion red aperture orb (0.00..0.30)
            val orbAlpha = (t / 0.18f).coerceIn(0f, 1f)
            val orbScale = when {
                t < 0.18f -> 0.35f + easeOutCubic(t / 0.18f) * 0.79f
                t < 0.30f -> 1.14f - easeOutCubic((t - 0.18f) / 0.12f) * 0.14f
                else -> 1f
            }
            if (orbAlpha > 0.005f) {
                drawCircle(
                    color = KINO_RED.copy(alpha = orbAlpha),
                    radius = 22.5f * orbScale,
                    center = orbPivot,
                )
            }
        }
    }

    private fun easeOutCubic(x: Float): Float {
        val inv = 1f - x.coerceIn(0f, 1f)
        return 1f - inv * inv * inv
    }

    private fun easeOutQuint(x: Float): Float {
        val inv = 1f - x.coerceIn(0f, 1f)
        return 1f - inv * inv * inv * inv * inv
    }
}
