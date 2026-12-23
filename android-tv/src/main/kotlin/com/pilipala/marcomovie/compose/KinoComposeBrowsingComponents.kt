// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateColorAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pilipala.marcomovie.ImageLoader
import com.pilipala.marcomovie.MainActivity

/**
 * Loads artwork through Kino's multi-tier [ImageLoader] (memory + disk cache + negative-host guard)
 * and renders it inside Compose with a smooth fade-in transition.
 */
@Composable
internal fun KinoPosterImage(
    activity: MainActivity,
    url: String,
    targetWidthPx: Int,
    targetHeightPx: Int,
    modifier: Modifier = Modifier,
    placeholderColor: Color = KinoComposeTokens.BgElevated,
) {
    var bitmap by remember(url) { mutableStateOf<Bitmap?>(null) }
    val ownerToken = remember(url) { Any() }

    DisposableEffect(activity, url, targetWidthPx, targetHeightPx) {
        if (url.isBlank()) {
            bitmap = null
        } else {
            ImageLoader.loadPosterBitmap(
                activity,
                url,
                targetWidthPx,
                targetHeightPx,
                activity.generation,
                0,
                ownerToken,
                object : ImageLoader.BitmapCallback {
                    override fun onBitmap(loaded: Bitmap?) {
                        if (loaded != null && !loaded.isRecycled) {
                            bitmap = loaded
                        }
                    }
                },
            )
        }
        onDispose {
            ImageLoader.unbindBitmapTarget(activity, ownerToken)
        }
    }

    val imageAlpha by animateFloatAsState(
        targetValue = if (bitmap != null) 1f else 0f,
        animationSpec = tween(durationMillis = 200),
        label = "posterAlpha",
    )

    Box(
        modifier = modifier.background(placeholderColor),
        contentAlignment = Alignment.Center,
    ) {
        val current = bitmap
        if (current != null && !current.isRecycled) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = imageAlpha },
            )
        }
    }
}

/**
 * Apple TV+ x Infuse spring-physics poster card for Home shelves, Library grids, and Search walls.
 * Features spring focus scale, flowing specular highlight rim (zero elevation / zero blooming),
 * tabular-numeral badges, and optional watch-progress bar.
 */
@Composable
internal fun TvComposePosterCard(
    activity: MainActivity,
    title: String,
    posterUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    topBadge: String = "",
    bottomBadge: String = "",
    progressFraction: Float = -1f,
    cardWidth: Dp = 148.dp,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    onKeyLeftEdge: (() -> Boolean)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "posterFocusScale",
    )
    val titleColor by animateColorAsState(
        targetValue = if (focused) KinoComposeTokens.FocusFillPearl else Color(0xFFD6D6D9),
        animationSpec = tween(durationMillis = 130),
        label = "posterTitleColor",
    )

    val shimmerPhase = if (focused) {
        val transition = rememberInfiniteTransition(label = "rimShimmer")
        transition.animateFloat(
            initialValue = -0.35f,
            targetValue = 1.35f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2200, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "rimPhase",
        ).value
    } else {
        0f
    }

    val shape = RoundedCornerShape(13.dp)
    val interactionSource = remember { MutableInteractionSource() }

    Column(
        modifier = modifier
            .width(cardWidth)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
            .onFocusChanged { state ->
                val nowFocused = state.isFocused
                if (focused != nowFocused) {
                    focused = nowFocused
                    if (nowFocused) onFocused?.invoke()
                }
            }
            .onPreviewKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown && event.key == Key.DirectionLeft && onKeyLeftEdge != null) {
                    if (onKeyLeftEdge()) return@onPreviewKeyEvent true
                }
                if (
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
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            )
            .focusable(interactionSource = interactionSource),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(0.685f)
                .clip(shape)
                .background(KinoComposeTokens.BgElevated, shape)
                .drawWithContent {
                    drawContent()
                    val strokePx = if (focused) 2.2.dp.toPx() else 1.dp.toPx()
                    val radius = CornerRadius(13.dp.toPx(), 13.dp.toPx())
                    if (focused) {
                        val sheenX = size.width * shimmerPhase
                        val rimBrush = Brush.linearGradient(
                            colors = listOf(
                                Color(0xCCFFFFFF),
                                Color(0xFFFFFFFF),
                                Color(0x88FFFFFF),
                            ),
                            start = Offset(sheenX - size.width * 0.45f, 0f),
                            end = Offset(sheenX + size.width * 0.45f, size.height),
                        )
                        drawRoundRect(
                            brush = rimBrush,
                            cornerRadius = radius,
                            style = Stroke(width = strokePx),
                        )
                    } else {
                        drawRoundRect(
                            color = KinoComposeTokens.StrokeHairline,
                            cornerRadius = radius,
                            style = Stroke(width = strokePx),
                        )
                    }
                },
        ) {
            KinoPosterImage(
                activity = activity,
                url = posterUrl,
                targetWidthPx = 300,
                targetHeightPx = 438,
                modifier = Modifier.fillMaxSize(),
            )

            // Bottom obsidian gradient for crisp badge & progress readability
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .align(Alignment.BottomCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, Color(0xD808090D)),
                        ),
                    ),
            )

            if (topBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xC808090D))
                        .border(0.75.dp, KinoComposeTokens.StrokeHairline, RoundedCornerShape(6.dp))
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                ) {
                    BasicText(
                        text = topBadge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.FocusFillPearl,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            if (bottomBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(
                            start = 7.dp,
                            end = 7.dp,
                            bottom = if (progressFraction >= 0f) 11.dp else 7.dp,
                        )
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xC40E1016))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = bottomBadge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = KinoComposeTokens.TextSecondary,
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            if (progressFraction in 0f..1f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color(0x44FFFFFF)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction.coerceIn(0.03f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(KinoComposeTokens.FocusFillPearl),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(7.dp))
        BasicText(
            text = title.ifBlank { "未命名影片" },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = 13.5.sp,
                fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                color = titleColor,
            ),
            modifier = Modifier.padding(horizontal = 2.dp),
        )
        if (subtitle.isNotBlank()) {
            Spacer(modifier = Modifier.height(2.dp))
            BasicText(
                text = subtitle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Normal,
                    color = KinoComposeTokens.TextMuted,
                    fontFeatureSettings = "tnum",
                ),
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}

/**
 * Monochrome obsidian/pearl filter & category pill chip with active dot and optional tnum badge.
 */
@Composable
internal fun TvComposeFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    countText: String = "",
    focusRequester: FocusRequester? = null,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier,
        focusRequester = focusRequester,
        cornerRadius = 999.dp,
        restColor = if (selected) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
        restStroke = if (selected) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
        invertOnFocus = true,
        focusScale = 1.04f,
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp),
    ) { focused ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(
                            if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.FocusFillPearl,
                        ),
                )
            }
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontSize = 13.sp,
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                    color = when {
                        focused -> KinoComposeTokens.TextOnFocus
                        selected -> KinoComposeTokens.TextPrimary
                        else -> KinoComposeTokens.TextSecondary
                    },
                ),
            )
            if (countText.isNotBlank()) {
                BasicText(
                    text = countText,
                    maxLines = 1,
                    style = TextStyle(
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (focused) Color(0xAA08090D) else KinoComposeTokens.TextMuted,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

internal data class ComposeHeroItem(
    val id: String,
    val title: String,
    val eyebrow: String,
    val artworkUrl: String,
    val metaLine: String,
    val scoreBadge: String,
    val description: String,
)

/**
 * Apple TV+ cinema Hero stage with full-bleed backdrop Crossfade, staggered AnimatedContent
 * typography, monochrome feather scrim (zero blur), and D-pad carousel switching.
 */
@Composable
internal fun TvComposeHeroStage(
    activity: MainActivity,
    item: ComposeHeroItem,
    totalDots: Int,
    activeDot: Int,
    topInsetDp: Dp,
    leftInsetDp: Dp,
    rightInsetDp: Dp,
    onPlayClick: () -> Unit,
    onPrevHero: () -> Unit,
    onNextHero: () -> Unit,
    onEscapeUp: () -> Unit,
    ctaFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(356.dp + topInsetDp),
    ) {
        // Full-bleed crossfading backdrop
        Crossfade(
            targetState = item.artworkUrl,
            animationSpec = tween(durationMillis = 420),
            label = "heroBackdropCrossfade",
        ) { artUrl ->
            KinoPosterImage(
                activity = activity,
                url = artUrl,
                targetWidthPx = 1280,
                targetHeightPx = 720,
                modifier = Modifier.fillMaxSize(),
                placeholderColor = KinoComposeTokens.BgCanvas,
            )
        }

        // Left cinematic feather scrim (protects title contrast)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xF508090D),
                        0.42f to Color(0xC808090D),
                        0.72f to Color(0x4008090D),
                        1.0f to Color(0x1408090D),
                    ),
                ),
        )

        // Top & bottom obsidian canvas melt scrim
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color(0xAA08090D),
                        0.26f to Color.Transparent,
                        0.68f to Color(0x8808090D),
                        1.0f to KinoComposeTokens.BgCanvas,
                    ),
                ),
        )

        // Hero metadata & primary CTA
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.64f)
                .padding(
                    start = leftInsetDp,
                    end = rightInsetDp,
                    top = topInsetDp + 16.dp,
                    bottom = 26.dp,
                ),
        ) {
            AnimatedContent(
                targetState = item,
                transitionSpec = {
                    (fadeIn(tween(240)) + slideInVertically(tween(240)) { it / 8 }) togetherWith
                        (fadeOut(tween(150)) + slideOutVertically(tween(150)) { -it / 10 })
                },
                label = "heroMetaTransition",
            ) { current ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (current.eyebrow.isNotBlank()) {
                        BasicText(
                            text = current.eyebrow,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                                color = KinoComposeTokens.TextSecondary,
                            ),
                        )
                    }

                    BasicText(
                        text = current.title.ifBlank { "精选推荐" },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 31.sp,
                            lineHeight = 36.sp,
                            fontWeight = FontWeight.Bold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                    )

                    if (current.metaLine.isNotBlank() || current.scoreBadge.isNotBlank()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (current.scoreBadge.isNotBlank()) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(KinoComposeTokens.GlassHigh)
                                        .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                ) {
                                    BasicText(
                                        text = current.scoreBadge,
                                        style = TextStyle(
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = KinoComposeTokens.FocusFillPearl,
                                            fontFeatureSettings = "tnum",
                                        ),
                                    )
                                }
                            }
                            if (current.metaLine.isNotBlank()) {
                                BasicText(
                                    text = current.metaLine,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = KinoComposeTokens.TextSecondary,
                                        fontFeatureSettings = "tnum",
                                    ),
                                )
                            }
                        }
                    }

                    if (current.description.isNotBlank()) {
                        BasicText(
                            text = current.description,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = Color(0xFFC4C7D0),
                            ),
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                TvObsidianFocusSurface(
                    onClick = onPlayClick,
                    focusRequester = ctaFocusRequester,
                    cornerRadius = 999.dp,
                    restColor = KinoComposeTokens.GlassHigh,
                    restStroke = KinoComposeTokens.StrokeSpecular,
                    invertOnFocus = true,
                    focusScale = 1.05f,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 11.dp),
                    modifier = Modifier.onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown) {
                            when (event.key) {
                                Key.DirectionLeft -> {
                                    if (totalDots > 1) {
                                        onPrevHero()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                Key.DirectionRight -> {
                                    if (totalDots > 1) {
                                        onNextHero()
                                        true
                                    } else {
                                        false
                                    }
                                }
                                Key.DirectionUp -> {
                                    onEscapeUp()
                                    true
                                }
                                else -> false
                            }
                        } else {
                            false
                        }
                    },
                ) { focused ->
                    BasicText(
                        text = "立即观看",
                        style = TextStyle(
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                        ),
                    )
                }

                if (totalDots > 1) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val dotCount = totalDots.coerceAtMost(8)
                        for (i in 0 until dotCount) {
                            val isActive = i == (activeDot % dotCount)
                            Box(
                                modifier = Modifier
                                    .width(if (isActive) 18.dp else 6.dp)
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(
                                        if (isActive) KinoComposeTokens.FocusFillPearl else Color(0x55FFFFFF),
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}
