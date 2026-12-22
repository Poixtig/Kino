// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.view.animation.Interpolator
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import java.util.Collections
import java.util.LinkedHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Cross-platform motion timings, curves, physical spring presets, accessibility substitutions,
 * badge metrics/palettes, and aurora constants mirroring `shared/ui-spec/motion-tokens.json`
 * (schemaVersion 2).
 */
public object MotionTokens {
    const val SCHEMA_VERSION: Int = 2

    // --- durationsMs ---
    const val DURATION_INSTANT_MS: Int = 0
    const val DURATION_MICRO_MS: Int = 90
    const val DURATION_REDUCED_HUD_FADE_MS: Int = 120
    const val DURATION_FAST_MS: Int = 150
    const val DURATION_WINDOWS_ROUTE_EXIT_MS: Int = 150
    const val DURATION_TV_PAGE_FADE_MS: Int = 180
    const val DURATION_WINDOWS_ROUTE_ENTER_MS: Int = 185
    const val DURATION_STANDARD_MS: Int = 220
    const val DURATION_TV_PLAY_EXIT_MS: Int = 220
    const val DURATION_MOBILE_SHARED_BOUNDS_MS: Int = 280
    const val DURATION_TRANSITION_EXIT_MS: Int = 300
    const val DURATION_EMPHASIZED_MS: Int = 320
    const val DURATION_TRANSITION_ENTER_MS: Int = 420
    const val DURATION_LOGO_LOOP_MS: Int = 1600
    const val DURATION_AURORA_CYCLE_MS: Int = 16000

    // --- hudTimersMs ---
    const val HUD_START_SPEC_FADE_IN_MS: Int = 180
    const val HUD_START_SPEC_DISPLAY_MS: Int = 3000
    const val HUD_START_SPEC_FADE_OUT_MS: Int = 240
    const val HUD_DESKTOP_CURSOR_IDLE_HIDE_MS: Int = 2500
    const val HUD_TOUCH_CONTROLS_IDLE_HIDE_MS: Int = 4000
    const val HUD_SKIP_COUNTDOWN_TOTAL_MS: Int = 3000
    const val HUD_TOUCH_HOLD_SPEED_BOOST_THRESHOLD_MS: Int = 350
    const val HUD_TOUCH_HOLD_FAST_FORWARD_THRESHOLD_MS: Int = 350
    const val HUD_DESKTOP_HOLD_FAST_FORWARD_THRESHOLD_MS: Int = 280
    const val HUD_TV_HOLD_FAST_FORWARD_THRESHOLD_MS: Int = 500
    const val HUD_DANMU_SEEK_DEBOUNCE_MS: Int = 180
    const val HUD_TRANSITION_CAPTURE_BUDGET_MS: Int = 16

    // --- gestureThresholds ---
    const val GESTURE_TOUCH_SLOP_DP: Float = 12f
    const val GESTURE_DOUBLE_TAP_TIMEOUT_MS: Int = 260
    const val GESTURE_DOUBLE_TAP_SLOP_DP: Float = 42f
    const val GESTURE_MULTI_TAP_SEEK_WINDOW_MS: Int = 650
    const val GESTURE_EDGE_BACK_GUARD_DP: Float = 24f
    const val GESTURE_SYSTEM_VERTICAL_GUARD_DP: Float = 28f
    const val GESTURE_SPEED_SLIDE_STEP_DP: Float = 36f
    const val GESTURE_TOUCH_SWIPE_LOCK_THRESHOLD_DP: Float = 48f
    const val GESTURE_TOUCH_SWIPE_LOCK_RELEASE_HYSTERESIS_DP: Float = 36f

    @JvmField
    val GESTURE_SPEED_BOOST_DETENTS: FloatArray = floatArrayOf(1.25f, 1.5f, 2.0f, 3.0f)
    const val GESTURE_DEFAULT_BOOST_SPEED: Float = 2.0f

    // --- ios26PlayerGlassMetrics ---
    const val IOS26_TOP_CAPSULE_HEIGHT_PT: Float = 40f
    const val IOS26_TOP_CAPSULE_RADIUS_PT: Float = 20f
    const val IOS26_CENTER_PRIMARY_BUTTON_SIZE_PT: Float = 76f
    const val IOS26_CENTER_SECONDARY_BUTTON_SIZE_PT: Float = 56f
    const val IOS26_SCRUBBER_TRACK_IDLE_HEIGHT_PT: Float = 5f
    const val IOS26_SCRUBBER_TRACK_EXPANDED_HEIGHT_PT: Float = 10f
    const val IOS26_DOCK_CAPSULE_RADIUS_PT: Float = 22f
    const val IOS26_MAX_PRIMARY_DOCK_ACTIONS: Int = 7

    // --- curves ---
    @JvmField val CURVE_STANDARD: FloatArray = floatArrayOf(0.2f, 0.0f, 0.0f, 1.0f)
    @JvmField val CURVE_DECELERATE: FloatArray = floatArrayOf(0.05f, 0.7f, 0.1f, 1.0f)
    @JvmField val CURVE_ACCELERATE: FloatArray = floatArrayOf(0.3f, 0.0f, 0.8f, 0.15f)
    @JvmField val CURVE_LINEAR: FloatArray = floatArrayOf(0.0f, 0.0f, 1.0f, 1.0f)

    @JvmStatic
    fun createStandardInterpolator(): Interpolator {
        return PathInterpolator(
            CURVE_STANDARD[0],
            CURVE_STANDARD[1],
            CURVE_STANDARD[2],
            CURVE_STANDARD[3]
        )
    }

    @JvmStatic
    fun createDecelerateInterpolator(): Interpolator {
        return PathInterpolator(
            CURVE_DECELERATE[0],
            CURVE_DECELERATE[1],
            CURVE_DECELERATE[2],
            CURVE_DECELERATE[3]
        )
    }

    @JvmStatic
    fun createLinearInterpolator(): Interpolator {
        return LinearInterpolator()
    }

    // --- springs ---
    public class SpringPreset(
        @JvmField val response: Float,
        @JvmField val dampingRatio: Float,
        @JvmField val mass: Float,
        @JvmField val stiffness: Float,
        @JvmField val viscousDamping: Float,
        @JvmField val motionSpringFrequency: Float
    )

    /** Reusable zero-allocation spring state for [stepUnderdampedSpring]. */
    public class SpringState(
        @JvmField var value: Float,
        @JvmField var velocity: Float
    ) {
        fun reset(nextValue: Float, nextVelocity: Float) {
            value = nextValue
            velocity = nextVelocity
        }
    }

    @JvmField
    val SPRING_TV_FOCUS: SpringPreset =
        SpringPreset(0.21f, 1.0f, 1.0f, 895.2f, 59.84f, 30.0f)

    @JvmField
    val SPRING_PRESS_FEEDBACK: SpringPreset =
        SpringPreset(0.16f, 1.0f, 1.0f, 1542.13f, 78.54f, 40.0f)

    @JvmField
    val SPRING_HUD_POPUP: SpringPreset =
        SpringPreset(0.28f, 0.86f, 1.0f, 503.55f, 38.6f, 22.44f)

    @JvmField
    val SPRING_PLAYER_TRANSITION: SpringPreset =
        SpringPreset(0.42f, 0.92f, 1.0f, 223.8f, 27.53f, 14.96f)

    @JvmStatic
    fun omegaRadPerSec(response: Double): Double = (2.0 * PI) / response

    @JvmStatic
    fun computeStiffness(mass: Double, response: Double): Double {
        val omega = omegaRadPerSec(response)
        return mass * omega * omega
    }

    @JvmStatic
    fun computeViscousDamping(dampingRatio: Double, stiffness: Double, mass: Double): Double {
        return 2.0 * dampingRatio * sqrt(stiffness * mass)
    }

    /**
     * Zero-dependency analytical damped-harmonic spring integrator supporting underdamped
     * (`dampingRatio < 1.0`), critically damped (`== 1.0`), and overdamped (`> 1.0`) presets
     * without `androidx.dynamicanimation`.
     *
     * @return `true` while still moving beyond [tolerance], `false` once settled.
     */
    @JvmStatic
    fun stepUnderdampedSpring(
        state: SpringState,
        target: Float,
        preset: SpringPreset,
        dtSeconds: Float,
        tolerance: Float
    ): Boolean {
        val omega = sqrt((preset.stiffness / max(preset.mass, 1e-6f)).toDouble())
        val zeta = max(0.0, preset.dampingRatio.toDouble())
        val tol = max(1e-6, tolerance.toDouble())
        if (dtSeconds <= 0f) {
            return abs(state.value - target) > tol || abs(state.velocity) > tol * omega
        }
        val dt = dtSeconds.toDouble()
        val x0 = (state.value - target).toDouble()
        val v0 = state.velocity.toDouble()
        val nextX: Double
        val nextV: Double

        if (abs(zeta - 1.0) < 1e-5) {
            val coupling = v0 + omega * x0
            val decay = exp(-omega * dt)
            nextX = target + (x0 + coupling * dt) * decay
            nextV = (v0 - omega * coupling * dt) * decay
        } else if (zeta < 1.0) {
            val omegaD = omega * sqrt(1.0 - zeta * zeta)
            val decay = exp(-zeta * omega * dt)
            val a = x0
            val b = (v0 + zeta * omega * x0) / omegaD
            val c = cos(omegaD * dt)
            val s = sin(omegaD * dt)
            nextX = target + decay * (a * c + b * s)
            nextV =
                decay *
                    ((b * omegaD - a * zeta * omega) * c - (a * omegaD + b * zeta * omega) * s)
        } else {
            val root = sqrt(zeta * zeta - 1.0)
            val r1 = -omega * (zeta - root)
            val r2 = -omega * (zeta + root)
            val c1 = (v0 - r2 * x0) / (r1 - r2)
            val c2 = x0 - c1
            val e1 = exp(r1 * dt)
            val e2 = exp(r2 * dt)
            nextX = target + c1 * e1 + c2 * e2
            nextV = c1 * r1 * e1 + c2 * r2 * e2
        }

        state.value = nextX.toFloat()
        state.velocity = nextV.toFloat()
        val moving = abs(state.value - target) > tol || abs(state.velocity) > tol * omega
        if (!moving) {
            state.value = target
            state.velocity = 0f
        }
        return moving
    }

    // --- accessibilitySubstitutions.reduceMotion ---
    const val REDUCE_MOTION_TRANSITION_MODE: String = "crossFade"
    const val REDUCE_MOTION_TRANSITION_DURATION_MS: Int = 150
    const val REDUCE_MOTION_TRANSITION_CURVE: String = "linear"
    const val REDUCE_MOTION_TRANSITION_SCALE: Float = 1.0f
    const val REDUCE_MOTION_TRANSITION_SHADER_ENABLED: Boolean = false

    const val REDUCE_MOTION_TV_FOCUS_MODE: String = "snap"
    const val REDUCE_MOTION_TV_FOCUS_DURATION_MS: Int = 0
    const val REDUCE_MOTION_TV_FOCUS_SCALE: Float = 1.0f
    const val REDUCE_MOTION_TV_FOCUS_KEEP_STROKE_AND_FILL: Boolean = true

    const val REDUCE_MOTION_HUD_MODE: String = "opacityOnly"
    const val REDUCE_MOTION_HUD_DURATION_MS: Int = 120
    const val REDUCE_MOTION_HUD_CURVE: String = "linear"
    const val REDUCE_MOTION_HUD_TRANSLATE_DP: Float = 0f

    const val REDUCE_MOTION_AURORA_MODE: String = "staticFrame"
    const val REDUCE_MOTION_AURORA_FROZEN_TIME_SEC: Float = 0.0f
    const val REDUCE_MOTION_AURORA_TICKER_RUNNING: Boolean = false

    const val REDUCE_MOTION_LOGO_MODE: String = "staticBreathingAlpha"
    const val REDUCE_MOTION_LOGO_CYCLE_MS: Int = 1600
    const val REDUCE_MOTION_LOGO_MIN_ALPHA: Float = 0.72f
    const val REDUCE_MOTION_LOGO_MAX_ALPHA: Float = 1.0f

    // --- accessibilitySubstitutions.reduceTransparency ---
    const val REDUCE_TRANSPARENCY_GLASS_SURFACE_FILL_ARGB: Int = 0xF51E1E22.toInt()
    const val REDUCE_TRANSPARENCY_HUD_BACKDROP_FILL_ARGB: Int = 0xEB16161A.toInt()
    const val REDUCE_TRANSPARENCY_USE_BADGE_SOLID_FILL: Boolean = true
    const val REDUCE_TRANSPARENCY_MIN_BORDER_ALPHA: Float = 0.45f
    const val REDUCE_TRANSPARENCY_DISABLE_SHADER_REFRACTION: Boolean = true

    // --- scaleTokens ---
    const val ANDROID_UI_SCALE_100: Float = 1.0f
    const val ANDROID_UI_SCALE_110: Float = 1.1f
    const val ANDROID_UI_SCALE_120: Float = 1.2f
    const val FLUTTER_TEXT_SCALE_CLAMP_MIN: Float = 0.85f
    const val FLUTTER_TEXT_SCALE_CLAMP_MAX: Float = 1.35f

    const val TV_FOCUS_POSTER_SCALE: Float = 1.05f
    const val TV_FOCUS_PILL_SCALE: Float = 1.06f
    const val TV_FOCUS_REDUCED_SCALE: Float = 1.0f
    const val TV_FOCUS_STROKE_WIDTH_DP: Float = 2.0f
    const val TV_FOCUS_STROKE_ARGB: Int = 0xFFF5F5F7.toInt()

    public class BadgeMetrics(
        @JvmField val height: Float,
        @JvmField val paddingHorizontal: Float,
        @JvmField val paddingVertical: Float,
        @JvmField val cornerRadius: Float,
        @JvmField val iosConcentricRadius: Float,
        @JvmField val borderWidth: Float,
        @JvmField val fontSize: Float,
        @JvmField val fontWeight: Int,
        @JvmField val letterSpacing: Float,
        @JvmField val gap: Float
    )

    @JvmField
    val BADGE_METRICS_COMPACT: BadgeMetrics =
        BadgeMetrics(20f, 6f, 2f, 5f, 999f, 1.0f, 11f, 600, 0.3f, 4f)

    @JvmField
    val BADGE_METRICS_START_SPEC: BadgeMetrics =
        BadgeMetrics(24f, 8f, 3f, 6f, 999f, 1.0f, 12f, 700, 0.35f, 6f)

    @JvmField
    val BADGE_METRICS_TV: BadgeMetrics =
        BadgeMetrics(28f, 10f, 4f, 7f, -1f, 1.5f, 14f, 700, 0.4f, 8f)

    public class BadgeStyle(
        @JvmField val fillArgb: Int,
        @JvmField val strokeArgb: Int,
        @JvmField val textArgb: Int,
        @JvmField val solidFillArgb: Int,
        @JvmField val focusedFillArgb: Int,
        @JvmField val focusedStrokeArgb: Int,
        @JvmField val focusedTextArgb: Int
    )

    @JvmField
    val BADGE_STYLES: Map<String, BadgeStyle> =
        Collections.unmodifiableMap(
            LinkedHashMap<String, BadgeStyle>().apply {
                put(
                    "uhdGold",
                    BadgeStyle(
                        0x2EFFFFFF,
                        0x42FFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "hdCyan",
                    BadgeStyle(
                        0x29FFFFFF,
                        0x42FFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "sdNeutral",
                    BadgeStyle(
                        0x33787884,
                        0x4DEBEBF5,
                        0xFFD1D1DA.toInt(),
                        0xEB25252B.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "premiumCombo",
                    BadgeStyle(
                        0x33FFFFFF,
                        0x4DFFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "visionPurple",
                    BadgeStyle(
                        0x2EFFFFFF,
                        0x42FFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "hdrBlue",
                    BadgeStyle(
                        0x2EFFFFFF,
                        0x42FFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "discEmerald",
                    BadgeStyle(
                        0x29FFFFFF,
                        0x5CFFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "streamTeal",
                    BadgeStyle(
                        0x26FFFFFF,
                        0x3DFFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "spatialAudio",
                    BadgeStyle(
                        0x2EFFFFFF,
                        0x42FFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB1E1E22.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "standardAudio",
                    BadgeStyle(
                        0x38787884,
                        0x3BFFFFFF,
                        0xFFF5F5F7.toInt(),
                        0xEB28282E.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "codecSlate",
                    BadgeStyle(
                        0x29787884,
                        0x29FFFFFF,
                        0xFFD1D1DA.toInt(),
                        0xEB222228.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
                put(
                    "platformTag",
                    BadgeStyle(
                        0x2E36363D,
                        0x45FFFFFF,
                        0xFFEBEBF5.toInt(),
                        0xEB28282E.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFFF5F5F7.toInt(),
                        0xFF101013.toInt()
                    )
                )
            }
        )

    const val LITE_BADGE_SEPARATOR: String = " · "
    const val LITE_BADGE_META_TEXT_ARGB: Int = 0xFFF5F5F7.toInt()
    const val LITE_BADGE_CHIP_IDLE_TEXT_ARGB: Int = 0xFFEEEEF2.toInt()
    const val LITE_BADGE_CHIP_SELECTED_FILL_ARGB: Int = 0xFF0A84FF.toInt()
    const val LITE_BADGE_CHIP_FOCUSED_FILL_ARGB: Int = 0xFFF5F5F7.toInt()
    const val LITE_BADGE_CHIP_FOCUSED_TEXT_ARGB: Int = 0xFF101013.toInt()
    const val LITE_BADGE_MAX_INLINE: Int = 4

    // --- auroraPalette ---
    const val AURORA_BASE_CANVAS_ARGB: Int = 0xFF09090C.toInt()
    const val AURORA_WAVE_BLUE_ARGB: Int = 0xFF0A84FF.toInt()
    const val AURORA_WAVE_TEAL_ARGB: Int = 0xFF5AC8FA.toInt()
    const val AURORA_WAVE_INDIGO_ARGB: Int = 0xFF5E5CE6.toInt()
    const val AURORA_WAVE_PURPLE_ARGB: Int = 0xFFBF5AF2.toInt()
    const val AURORA_TIME_RATE_RAD_PER_SEC: Float = 0.38f
    const val AURORA_DEFAULT_STRENGTH: Float = 0.62f

    /** Exact wrap period (`2000 * pi`) specified by `transitions-spec.md` §2.2. */
    const val AURORA_WRAP_PERIOD_SEC: Double = 6283.1853

    @JvmStatic
    fun wrapAuroraElapsedSeconds(rawSec: Double): Float {
        if (rawSec.isNaN() || rawSec.isInfinite()) return 0f
        var mod = rawSec % AURORA_WRAP_PERIOD_SEC
        if (mod < 0.0) mod += AURORA_WRAP_PERIOD_SEC
        return mod.toFloat()
    }
}
