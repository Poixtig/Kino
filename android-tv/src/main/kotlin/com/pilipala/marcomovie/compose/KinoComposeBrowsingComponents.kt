// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie.compose

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pilipala.marcomovie.ImageLoader
import com.pilipala.marcomovie.KinoObsidianBadges
import com.pilipala.marcomovie.MainActivity

/**
 * Loads artwork through Kino's multi-tier [ImageLoader] (memory + disk cache + negative-host guard)
 * and renders it inside Compose with top-biased or centered crop and zero layout jump.
 */
@Composable
internal fun KinoPosterImage(
    activity: MainActivity,
    url: String,
    targetWidthPx: Int,
    targetHeightPx: Int,
    modifier: Modifier = Modifier,
    placeholderColor: Color = KinoComposeTokens.BgElevated,
    contentAlignment: Alignment = Alignment.Center,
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

    Box(
        modifier = modifier.background(placeholderColor),
        contentAlignment = contentAlignment,
    ) {
        val current = bitmap
        if (current != null && !current.isRecycled) {
            Image(
                bitmap = current.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = contentAlignment,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

internal enum class ComposeRatingBrand {
    DOUBAN,
    IMDB,
    TMDB,
    ROTTEN_TOMATOES,
}

internal data class ComposeRatingItem(
    val brand: ComposeRatingBrand,
    val scoreText: String,
)

/**
 * 1:1 Compose recreation of [com.pilipala.marcomovie.KinoDetailCustomViews.createRatingItem]:
 * official green Douban mark, gold IMDb pill, teal TMDB pill, and crimson Rotten Tomatoes badge.
 */
@Composable
internal fun KinoComposeRatingBadge(
    item: ComposeRatingItem,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (item.brand) {
            ComposeRatingBrand.DOUBAN -> {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xFF00B51D)),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "豆",
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                        ),
                    )
                }
            }

            ComposeRatingBrand.IMDB -> {
                Box(
                    modifier = Modifier
                        .height(20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFFF5C518))
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "IMDb",
                        style = TextStyle(
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Black,
                            color = Color(0xFF0A0A0A),
                        ),
                    )
                }
            }

            ComposeRatingBrand.TMDB -> {
                Box(
                    modifier = Modifier
                        .height(20.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFF01D277))
                        .padding(horizontal = 5.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "TMDB",
                        style = TextStyle(
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Black,
                            color = Color(0xFF081C24),
                        ),
                    )
                }
            }

            ComposeRatingBrand.ROTTEN_TOMATOES -> {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(Color(0xFFFA320A)),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = "RT",
                        style = TextStyle(
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Black,
                            color = Color.White,
                        ),
                    )
                }
            }
        }

        BasicText(
            text = item.scoreText,
            style = TextStyle(
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFFF5F7FA),
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

/**
 * Renders official 4K / HDR10+ / Dolby Vision / Atmos / DTS-HD MA / Blu-ray PNG/vector badges
 * directly from [KinoObsidianBadges.loadBitmap] inside Compose.
 */
@Composable
internal fun KinoComposeOfficialSpecBadge(
    activity: MainActivity,
    token: String,
    heightDp: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    val bmp = remember(token) {
        KinoObsidianBadges.loadBitmap(activity, token, 44)
    }
    if (bmp != null && !bmp.isRecycled) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = token,
            contentScale = ContentScale.FillHeight,
            modifier = modifier.height(heightDp),
        )
    } else {
        Box(
            modifier = modifier
                .height(heightDp)
                .clip(RoundedCornerShape(5.dp))
                .background(KinoComposeTokens.GlassMid)
                .border(0.75.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(5.dp))
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = token,
                maxLines = 1,
                style = TextStyle(
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextPrimary,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

/**
 * 60fps Apple TV+ x Infuse Poster Card.
 * Single focus target (zero duplicate focusable), zero infinite animation overhead,
 * crisp 2.dp pure-white focus rim, and smooth GPU-layer scale without layout shift.
 */
@Composable
internal fun TvComposePosterCard(
    activity: MainActivity,
    title: String,
    posterUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 148.dp,
    subtitle: String = "",
    topBadge: String = "",
    bottomBadge: String = "",
    progressFraction: Float = -1f,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.06f else 1f,
        animationSpec = tween(durationMillis = 95),
        label = "posterScale",
    )
    val titleColor = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.TextSecondary
    val posterShape = RoundedCornerShape(12.dp)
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
                val now = state.hasFocus
                if (now != focused) {
                    focused = now
                    if (now) onFocused?.invoke()
                }
            }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f / 1.46f)
                .clip(posterShape)
                .background(KinoComposeTokens.BgElevated, posterShape)
                .border(
                    width = if (focused) 2.5.dp else 1.dp,
                    color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline,
                    shape = posterShape,
                ),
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
                    .height(52.dp)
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
    val scoreValue: String,
    val description: String,
)
