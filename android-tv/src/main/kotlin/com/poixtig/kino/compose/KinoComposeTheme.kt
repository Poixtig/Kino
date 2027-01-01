// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.core.KinoAppHost
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.TvDesignTokens

/**
 * Unified Apple TV+ x Infuse Obsidian Cinema design tokens for Jetpack Compose screens.
 * Strictly monochrome obsidian + pearl palette with zero shadow elevation (anti-blooming).
 */
internal object KinoComposeTokens {
    val BgCanvas = Color(TvDesignTokens.BG_CANVAS)
    val BgElevated = Color(TvDesignTokens.BG_ELEVATED)
    val GlassLow = Color(TvDesignTokens.SURFACE_GLASS_LOW)
    val GlassMid = Color(TvDesignTokens.SURFACE_GLASS_MID)
    val GlassHigh = Color(TvDesignTokens.SURFACE_GLASS_HIGH)
    val SurfaceGlassLow = GlassLow
    val SurfaceGlassHigh = GlassHigh
    val PanelTop = Color(TvDesignTokens.GLASS_PANEL_CINEMA_TOP)
    val PanelBottom = Color(TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM)

    val StrokeHairline = Color(TvDesignTokens.STROKE_HAIRLINE)
    val StrokeSpecular = Color(TvDesignTokens.STROKE_SPECULAR)
    val StrokeStrong = StrokeSpecular
    val FocusFillPearl = Color(TvDesignTokens.FOCUS_FILL_PEARL)
    val FocusRimWhite = Color(TvDesignTokens.FOCUS_RIM_WHITE)

    val TextPrimary = Color(TvDesignTokens.TEXT_PRIMARY)
    val TextSecondary = Color(TvDesignTokens.TEXT_SECONDARY)
    val TextMuted = Color(TvDesignTokens.TEXT_TERTIARY)
    val TextTertiary = TextMuted
    val TextOnFocus = Color(TvDesignTokens.TEXT_ON_FOCUS)

    val CinemaGold = Color(TvDesignTokens.ACCENT_HDR_GOLD)
    val StatusEmerald = Color(0xFF34D399)
    val StatusEmeraldSurface = Color(0x2634D399)
    val StatusInfoBlue = Color(0xFF93C5FD)
    val StatusWarningAmber = Color(0xFFFBBF24)
    val StatusWarningAmberDark = Color(0xFFB45309)
    val StatusWarningSurface = Color(0x28F59E0B)
    val TextSecondaryOnFocus = Color(0xB80A0C10)
    val SurfaceChipRest = Color(0x14FFFFFF)
    val SurfaceChipSelected = Color(0x28FFFFFF)
    val BorderSubtle = Color(0x24FFFFFF)
    val BorderElevated = Color(0x38FFFFFF)
    val SwitchDark = Color(0xFF0E131D)
    val SwitchTrackOn = Color(0xFFEAEFF7)

    // Unified semantic palette tokens (SSOT across Compose screens/modals/HUD)
    val IconTintDefault = Color(0xFFE6ECF5)
    val OverlayPanelSurface = Color(0xF012141B)
    val BorderMedium = Color(0x2EFFFFFF)
    val BorderBright = Color(0x3DFFFFFF)
    val TextSlateSecondary = Color(0xFFA7B3C8)
    val TextSlateMuted = Color(0xFF94A3B8)
    val TextIce = Color(0xFFE2E8F0)
    val TextMutedCool = Color(0xB8DCE3F0)
    val ObsidianDeep = Color(0xFF0A0B0F)
    val ScrimDark = Color(0xAA08090D)
    val SurfaceChipSoft = Color(0x16FFFFFF)
    val SurfacePearlBright = Color(0xFFF5F7FA)
    val SurfacePureHighlight = Color(0xF5FFFFFF)
    val StatusSuccessLight = Color(0xFF86EFAC)
    val StatusDangerLight = Color(0xFFFCA5A5)
    val StatusDangerRed = Color(0xFFFF6961)
    val StatusSuccessGreen = Color(0xFF4ADE80)
    val StatusEmeraldSoft = Color(0xCC34D399)
    val TextWhite95 = Color(0xF2FFFFFF)
    val TextWhite80 = Color(0xCCFFFFFF)
    val TextWhite70 = Color(0xB3FFFFFF)
    val TextCoolSecondary = Color(0xFFB7C2D4)
    val SurfacePearlSoft = Color(0xF2F5F7FA)
    val SurfaceChipActive = Color(0x30FFFFFF)
    val SurfaceChipHover = Color(0x26FFFFFF)
    val SurfaceChipSubtle = Color(0x1EFFFFFF)
    val SurfaceChipFaint = Color(0x18FFFFFF)
    val SurfaceGlassTint = Color(0x12FFFFFF)
    val SurfaceSlateTint = Color(0x1A94A3B8)
    val BorderFocusMuted = Color(0x55FFFFFF)
    val BorderHighlight = Color(0x44FFFFFF)
    val BorderStrong = Color(0x40FFFFFF)
    val BorderSoft = Color(0x2AFFFFFF)
    val BorderHairlineStrong = Color(0x22FFFFFF)
    val ScrimDeep = Color(0xC205070C)
    val ScrimHudDense = Color(0xB808090D)
    val ScrimHud = Color(0xAD08090D)
    val ScrimOverlay = Color(0xC808090D)

    val PanelBrush: Brush = Brush.verticalGradient(listOf(PanelTop, PanelBottom))

    // Apple TV Liquid Glass translucent surfaces & specular rim
    val LiquidGlassScrim = Color(0x8A05070A)
    val LiquidGlassPanelBrush: Brush = Brush.verticalGradient(
        listOf(
            Color(0xD616181D),
            Color(0xDE0D0F13),
        ),
    )
    val LiquidGlassNavBrush: Brush = Brush.verticalGradient(
        listOf(
            Color(TvDesignTokens.GLASS_BALANCED_ELEV_TOP),
            Color(TvDesignTokens.GLASS_BALANCED_ELEV_BOTTOM),
        ),
    )
    // Apple HIG Liquid Glass two-layer discipline:
    // Content layer uses calm opaque/solid surfaces; Liquid Glass is reserved for floating controls/nav/HUD/modals.
    val ContentSurfaceRest = Color(0xFF13161E)
    val ContentSurfaceElevated = Color(0xFF1A1E29)
    val ContentSeparator = Color(0x1AFFFFFF)

    val LiquidGlassBorderBrush: Brush = Brush.verticalGradient(
        listOf(
            Color(0x52FFFFFF),
            Color(0x1EFFFFFF),
            Color(0x0EFFFFFF),
        ),
    )
    val LiquidGlassButtonRest = Color(0x24FFFFFF)
    val LiquidGlassButtonPrimary = Color(0x38FFFFFF)

    // Four-tier concentric corner radii (8dp spatial rhythm)
    val RadiusBadge: Dp = 8.dp
    val RadiusControl: Dp = 14.dp
    val RadiusCard: Dp = 16.dp
    val RadiusModal: Dp = 26.dp
    val RadiusPill: Dp = 999.dp

    // Six-tier 10-foot TV typography scale (minimum 12sp accessibility floor, tabular numerals)
    val ScreenTitleStyle = TextStyle(
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val SectionTitleStyle = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val BodyPrimaryStyle = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Normal,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val LabelControlStyle = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val TabularTitle = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val TabularCaption = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextSecondary,
        fontFeatureSettings = "tnum",
    )

    val BadgeMicroStyle = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextSecondary,
        fontFeatureSettings = "tnum",
    )
}

/**
 * Reliable Android TV D-pad OK / Enter key handler combined with pointer click support.
 * Fires immediately on KeyDown (repeatCount == 0) and consumes the event so OK presses
 * on TV remotes never get dropped or double-triggered across Compose + native View hosts.
 */
internal fun Modifier.tvConfirmKey(
    enabled: Boolean = true,
    onClick: () -> Unit,
): Modifier = onPreviewKeyEvent { ev ->
    if (!enabled) return@onPreviewKeyEvent false
    val nativeCode = ev.nativeKeyEvent.keyCode
    val isConfirmKey = ev.key == Key.DirectionCenter ||
        ev.key == Key.Enter ||
        ev.key == Key.NumPadEnter ||
        nativeCode == android.view.KeyEvent.KEYCODE_DPAD_CENTER ||
        nativeCode == android.view.KeyEvent.KEYCODE_ENTER ||
        nativeCode == android.view.KeyEvent.KEYCODE_NUMPAD_ENTER ||
        nativeCode == android.view.KeyEvent.KEYCODE_BUTTON_A
    if (!isConfirmKey) return@onPreviewKeyEvent false
    when (ev.type) {
        KeyEventType.KeyDown -> {
            if (ev.nativeKeyEvent.repeatCount == 0) {
                onClick()
            }
            true
        }
        KeyEventType.KeyUp -> true
        else -> false
    }
}

/**
 * High-performance 60fps TV D-pad focusable obsidian glass surface.
 * Uses a SINGLE focus target (clickable includes focusable internally—never double-stacked),
 * crisp zero-shake instant border & pearl inversion, and reliable TV remote OK activation.
 */
@Composable
internal fun TvObsidianFocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    cornerRadius: Dp = KinoComposeTokens.RadiusControl,
    restColor: Color = KinoComposeTokens.GlassLow,
    restStroke: Color = KinoComposeTokens.StrokeHairline,
    invertOnFocus: Boolean = true,
    focusScale: Float = 1.035f,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    contentAlignment: Alignment = Alignment.Center,
    forceFocusedVisual: Boolean = false,
    deterministicFocus: Boolean? = null,
    onFocused: (() -> Unit)? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = remember(soundHost, onClick) {
        {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
    }
    var focused by remember { mutableStateOf(false) }
    val activeFocus = if (deterministicFocus != null) {
        deterministicFocus && enabled
    } else {
        (focused || forceFocusedVisual) && enabled
    }
    val targetBg = when {
        activeFocus && invertOnFocus -> KinoComposeTokens.FocusFillPearl
        activeFocus -> KinoComposeTokens.GlassHigh
        else -> restColor
    }
    val targetBorder = when {
        activeFocus && invertOnFocus -> Color.Transparent
        activeFocus -> KinoComposeTokens.FocusRimWhite
        else -> restStroke
    }
    val weakGpu = remember { com.poixtig.kino.TvGlassTier.isWeakTvGpu() }
    val scaleState = animateFloatAsState(
        targetValue = if (activeFocus) focusScale else 1f,
        animationSpec = if (weakGpu) snap() else spring(dampingRatio = TvDesignTokens.TV_SPRING_DAMPING, stiffness = 460f),
        label = "surfaceScale",
    )
    val borderWidth = if (activeFocus && !invertOnFocus) 2.dp else 1.dp
    val shape = remember(cornerRadius) { RoundedCornerShape(cornerRadius) }
    val interactionSource = remember { MutableInteractionSource() }

    val baseMod = modifier
        .graphicsLayer {
            val s = scaleState.value
            scaleX = s
            scaleY = s
        }
        .clip(shape)
        .background(targetBg, shape)
        .border(borderWidth, targetBorder, shape)
        .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
        .onFocusChanged { state ->
            val now = state.hasFocus
            if (now != focused) {
                focused = now
                if (now) {
                    TvFocusSound.onComposeFocusMoved(soundHost)
                    onFocused?.invoke()
                }
            }
        }
        .tvConfirmKey(enabled = enabled, onClick = onClickWithSound)
        .focusable(enabled = enabled, interactionSource = interactionSource)
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = onClickWithSound,
        )
        .padding(contentPadding)

    Box(
        modifier = baseMod,
        contentAlignment = contentAlignment,
    ) {
        content(activeFocus)
    }
}
