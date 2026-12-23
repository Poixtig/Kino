// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pilipala.marcomovie.TvDesignTokens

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
    val PanelTop = Color(TvDesignTokens.GLASS_PANEL_CINEMA_TOP)
    val PanelBottom = Color(TvDesignTokens.GLASS_PANEL_CINEMA_BOTTOM)

    val StrokeHairline = Color(TvDesignTokens.STROKE_HAIRLINE)
    val StrokeSpecular = Color(TvDesignTokens.STROKE_SPECULAR)
    val FocusFillPearl = Color(TvDesignTokens.FOCUS_FILL_PEARL)
    val FocusRimWhite = Color(TvDesignTokens.FOCUS_RIM_WHITE)

    val TextPrimary = Color(TvDesignTokens.TEXT_PRIMARY)
    val TextSecondary = Color(TvDesignTokens.TEXT_SECONDARY)
    val TextMuted = Color(TvDesignTokens.TEXT_TERTIARY)
    val TextOnFocus = Color(TvDesignTokens.TEXT_ON_FOCUS)

    val PanelBrush: Brush = Brush.verticalGradient(listOf(PanelTop, PanelBottom))

    val TabularTitle = TextStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        fontFeatureSettings = "tnum",
    )

    val TabularCaption = TextStyle(
        fontSize = 12.5.sp,
        fontWeight = FontWeight.SemiBold,
        color = TextSecondary,
        fontFeatureSettings = "tnum",
    )
}

/**
 * Apple TV+ spring-physics focusable obsidian glass surface.
 * Smoothly scales on TV D-pad focus with spring damping, inverts fill to pearl white (optional),
 * and renders a crisp 2.dp pure-white specular rim with zero shadow elevation.
 */
@Composable
internal fun TvObsidianFocusSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    enabled: Boolean = true,
    cornerRadius: Dp = 14.dp,
    restColor: Color = KinoComposeTokens.GlassLow,
    restStroke: Color = KinoComposeTokens.StrokeHairline,
    invertOnFocus: Boolean = true,
    focusScale: Float = 1.03f,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused && enabled) focusScale else 1f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "tvFocusScale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            focused && enabled && invertOnFocus -> KinoComposeTokens.FocusFillPearl
            focused && enabled -> KinoComposeTokens.GlassHigh
            else -> restColor
        },
        animationSpec = tween(durationMillis = 130),
        label = "tvFocusBg",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused && enabled) KinoComposeTokens.FocusRimWhite else restStroke,
        animationSpec = tween(durationMillis = 130),
        label = "tvFocusBorder",
    )
    val borderWidth = if (focused && enabled) 2.dp else 1.dp
    val shape = RoundedCornerShape(cornerRadius)
    val interactionSource = remember { MutableInteractionSource() }

    val baseMod = modifier
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .clip(shape)
        .background(bgColor, shape)
        .border(borderWidth, borderColor, shape)
        .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
        .onFocusChanged { state -> focused = state.isFocused }
        .onPreviewKeyEvent { event ->
            if (
                enabled &&
                event.type == KeyEventType.KeyUp &&
                (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter)
            ) {
                onClick()
                true
            } else {
                false
            }
        }
        .clickable(
            enabled = enabled,
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick,
        )
        .focusable(enabled = enabled, interactionSource = interactionSource)
        .padding(contentPadding)

    Box(
        modifier = baseMod,
        contentAlignment = contentAlignment,
    ) {
        content(focused && enabled)
    }
}
