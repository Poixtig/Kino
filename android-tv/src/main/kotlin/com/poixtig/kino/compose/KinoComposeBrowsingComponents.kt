// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import java.util.Locale
import androidx.compose.ui.platform.LocalContext
import com.poixtig.kino.TvFocusSound
import androidx.compose.animation.core.snap
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import com.poixtig.kino.MotionTokens
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.ImageView
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import com.poixtig.kino.Cms
import com.poixtig.kino.ImageLoader
import com.poixtig.kino.ImmersivePoster
import com.poixtig.kino.KinoDetailRatingBrandView
import com.poixtig.kino.KinoObsidianBadges
import com.poixtig.kino.core.KinoAppHost

import com.poixtig.kino.TvClearLogoResolver
import com.poixtig.kino.TvDetailScreen
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val POSTER_CARD_SHAPE = RoundedCornerShape(12.dp)
private val POSTER_BADGE_SHAPE = RoundedCornerShape(KinoComposeTokens.RadiusBadge)
private val POSTER_PROGRESS_SHAPE = RoundedCornerShape(2.dp)
private val SPEC_BADGE_FALLBACK_SHAPE = RoundedCornerShape(KinoComposeTokens.RadiusBadge)
private val POSTER_BOTTOM_SCRIM_BRUSH = Brush.verticalGradient(listOf(Color.Transparent, KinoComposeTokens.ScrimHudDense))

/**
 * Loads artwork through Kino's multi-tier [ImageLoader] (memory + disk cache + negative-host guard)
 * and renders it inside Compose with top-biased or centered crop and zero layout jump.
 */
@Composable
internal fun KinoPosterImage(
    activity: KinoAppHost,
    url: String,
    targetWidthPx: Int,
    targetHeightPx: Int,
    modifier: Modifier = Modifier,
    placeholderColor: Color = KinoComposeTokens.BgElevated,
    contentAlignment: Alignment = Alignment.Center,
    highRes: Boolean = false,
    onLoadResult: ((Boolean) -> Unit)? = null,
) {
    val clampedW = ImageLoader.clampTvDecodeWidth(targetWidthPx, highRes)
    val clampedH = ImageLoader.clampTvDecodeHeight(targetHeightPx, highRes)
    val cachedInitial = remember(activity, url, clampedW, clampedH, highRes) {
        if (url.isBlank()) {
            null
        } else {
            ImageLoader.cachedPosterBitmap(activity, url, clampedW, clampedH)
                ?.takeIf { !it.isRecycled }
        }
    }
    var bitmap by remember(url, clampedW, clampedH, highRes) { mutableStateOf(cachedInitial) }
    val ownerToken = remember(url, clampedW, clampedH, highRes) { Any() }

    DisposableEffect(activity, url, clampedW, clampedH, highRes) {
        if (url.isBlank()) {
            bitmap = null
            onLoadResult?.invoke(false)
        } else if (cachedInitial != null && !highRes) {
            bitmap = cachedInitial
            onLoadResult?.invoke(true)
        } else {
            val cb = object : ImageLoader.BitmapCallback {
                override fun onBitmap(loaded: Bitmap?) {
                    if (loaded != null && !loaded.isRecycled) {
                        bitmap = loaded
                        onLoadResult?.invoke(true)
                    } else {
                        onLoadResult?.invoke(false)
                    }
                }
            }
            if (highRes) {
                ImageLoader.loadBackdropBitmap(
                    activity,
                    url,
                    clampedW,
                    clampedH,
                    activity.hostGeneration,
                    0,
                    ownerToken,
                    cb,
                )
            } else {
                ImageLoader.loadPosterBitmap(
                    activity,
                    url,
                    clampedW,
                    clampedH,
                    activity.hostGeneration,
                    0,
                    ownerToken,
                    cb,
                )
            }
        }
        onDispose {
            ImageLoader.unbindBitmapTarget(activity, ownerToken)
            bitmap = null
        }
    }

    Box(
        modifier = modifier.background(placeholderColor),
        contentAlignment = contentAlignment,
    ) {
        val current = bitmap
        val currentImageBitmap = remember(current) {
            if (current != null && !current.isRecycled) current.asImageBitmap() else null
        }
        if (currentImageBitmap != null) {
            Image(
                bitmap = currentImageBitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = contentAlignment,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * Resolves and renders the official 16:9 widescreen cinema backdrop for a Home Hero title
 * using Kino's native [ImmersivePoster.loadOfficialLandscapeInto] pipeline (TMDB + Douban stills
 * + RAM/disk wide cache + official ClearLogo extraction), falling back to [video.backdrop]/[video.poster]
 * while loading.
 */
@Composable
internal fun KinoHeroBackdropImage(
    activity: KinoAppHost,
    video: Cms.Video,
    nextVideo: Cms.Video? = null,
    onLogoUrlResolved: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    contentAlignment: Alignment = Alignment.Center,
) {
    val key = "${video.id}|${video.title}|${video.year}"
    val weakGpu = com.poixtig.kino.TvGlassTier.isWeakTvGpu()
    val targetW = if (weakGpu) 1280 else 1920
    val targetH = if (weakGpu) 720 else 1080

    var settledKey by remember { mutableStateOf(key) }
    var settledVideo by remember { mutableStateOf(video) }
    var settledNextVideo by remember { mutableStateOf(nextVideo) }
    LaunchedEffect(key, video, nextVideo) {
        if (key != settledKey) {
            delay(180L)
            settledKey = key
            settledVideo = video
            settledNextVideo = nextVideo
        } else {
            settledVideo = video
            settledNextVideo = nextVideo
        }
    }

    var wideBitmap by remember(settledKey) { mutableStateOf<Bitmap?>(null) }
    val fallbackUrl = remember(settledKey) {
        settledVideo.backdrop.ifBlank { settledVideo.poster }
    }

    val bitmapSink = remember { arrayOf<((Bitmap?) -> Unit)?>(null) }
    val reusableReceiver = remember(activity) {
        object : ImageView(activity.asActivity()) {
            override fun setImageBitmap(bm: Bitmap?) {
                bitmapSink[0]?.invoke(bm)
            }
        }
    }

    DisposableEffect(activity, settledKey) {
        wideBitmap = null
        onLogoUrlResolved("")
        val seq = intArrayOf(0)
        bitmapSink[0] = { bm ->
            if (bm != null && !bm.isRecycled) {
                wideBitmap = bm
            }
        }
        val artworkCallback = object : ImmersivePoster.HeroArtworkCallback {
            override fun onHeroColors(c0: Int, c1: Int) {
                // Handled by fixed cinema scrims
            }

            override fun onHeroLogo(logoUrl: String?) {
                if (!logoUrl.isNullOrBlank()) {
                    onLogoUrlResolved(logoUrl)
                }
            }
        }
        ImmersivePoster.loadOfficialLandscapeInto(
            activity,
            settledVideo,
            reusableReceiver,
            seq,
            targetW,
            targetH,
            artworkCallback,
        )
        val next = settledNextVideo
        if (next != null && next.title != settledVideo.title) {
            ImmersivePoster.prewarmArtworkAndLogo(activity, next, targetW, targetH)
        }
        onDispose {
            seq[0]++
            bitmapSink[0] = null
        }
    }

    if (weakGpu) {
        Box(modifier = modifier) {
            val heroImageBitmap = remember(wideBitmap) {
                val bmp = wideBitmap
                if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
            }
            if (heroImageBitmap != null) {
                Image(
                    bitmap = heroImageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = contentAlignment,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (fallbackUrl.isNotBlank()) {
                KinoPosterImage(
                    activity = activity,
                    url = fallbackUrl,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    placeholderColor = KinoComposeTokens.BgCanvas,
                    contentAlignment = contentAlignment,
                    highRes = false,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().background(KinoComposeTokens.BgCanvas))
            }
        }
    } else {
        val fadeTarget = remember(settledKey, wideBitmap, fallbackUrl) {
            Triple(settledKey, wideBitmap, fallbackUrl)
        }
        Crossfade(
            targetState = fadeTarget,
            animationSpec = tween(durationMillis = MotionTokens.DURATION_TRANSITION_ENTER_MS),
            label = "heroBackdropCrossfade",
            modifier = modifier,
        ) { (_, bmp, fbUrl) ->
            val heroImageBitmap = remember(bmp) {
                if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
            }
            if (heroImageBitmap != null) {
                Image(
                    bitmap = heroImageBitmap,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = contentAlignment,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (fbUrl.isNotBlank()) {
                KinoPosterImage(
                    activity = activity,
                    url = fbUrl,
                    targetWidthPx = targetW,
                    targetHeightPx = targetH,
                    placeholderColor = KinoComposeTokens.BgCanvas,
                    contentAlignment = contentAlignment,
                    highRes = true,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Box(modifier = Modifier.fillMaxSize().background(KinoComposeTokens.BgCanvas))
            }
        }
    }
}

/**
 * Renders the extracted transparent PNG ClearLogo artistic title for a Hero movie/show,
 * falling back seamlessly to bold display typography when no ClearLogo is available.
 */
@Composable
internal fun KinoClearLogoTitle(
    activity: KinoAppHost,
    logoUrl: String,
    fallbackTitle: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    maxLogoHeight: Dp = 88.dp,
    maxLogoWidth: Dp = 420.dp,
) {
    var logoBitmap by remember(logoUrl) { mutableStateOf<Bitmap?>(null) }
    val ownerToken = remember(logoUrl) { Any() }

    DisposableEffect(activity, logoUrl) {
        if (logoUrl.isBlank()) {
            logoBitmap = null
        } else {
            ImageLoader.loadTransparentArtworkBitmap(
                activity,
                logoUrl,
                activity.dpPx(440f),
                activity.dpPx(92f),
                activity.hostGeneration,
                0,
                ownerToken,
                object : ImageLoader.BitmapCallback {
                    override fun onBitmap(loaded: Bitmap?) {
                        if (loaded != null && !loaded.isRecycled) {
                            TvClearLogoResolver.rememberCachedLogoBitmap(logoUrl, loaded)
                            logoBitmap = loaded
                        }
                    }
                },
            )
        }
        onDispose {
            ImageLoader.unbindBitmapTarget(activity, ownerToken)
        }
    }

    val bmp = logoBitmap
    val logoImageBitmap = remember(bmp) {
        if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
    }
    if (logoImageBitmap != null) {
        Image(
            bitmap = logoImageBitmap,
            contentDescription = fallbackTitle,
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            modifier = modifier
                .heightIn(
                    min = if (compact) 24.dp else 38.dp,
                    max = if (compact) 40.dp else maxLogoHeight,
                )
                .widthIn(max = if (compact) 280.dp else maxLogoWidth),
        )
    } else {
        BasicText(
            text = fallbackTitle.ifBlank { "精选推荐" },
            maxLines = if (compact) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontSize = if (compact) 18.sp else 32.sp,
                lineHeight = if (compact) 24.sp else 38.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.TextPrimary,
            ),
            modifier = modifier,
        )
    }
}

internal enum class ComposeRatingBrand {
    DOUBAN,
    IMDB,
    TMDB,
    ROTTEN_TOMATOES,
    POPCORN,
    METACRITIC,
}

@Immutable
internal data class ComposeRatingItem(
    val brand: ComposeRatingBrand,
    val scoreText: String,
)

internal fun clearNativeRatingBrandBitmapCache() {
    NativeRatingBrandBitmapCache.clear()
}

private object NativeRatingBrandBitmapCache {
    private val cache = ConcurrentHashMap<String, Bitmap>()

    fun clear() {
        cache.clear()
    }

    fun get(activity: KinoAppHost, brand: ComposeRatingBrand): Pair<Bitmap?, Dp> {
        val (nativeBrand, widthDp, heightDp) = when (brand) {
            ComposeRatingBrand.DOUBAN -> Triple(TvDetailScreen.RATING_DOUBAN, 19, 19)
            ComposeRatingBrand.IMDB -> Triple(TvDetailScreen.RATING_IMDB, 40, 19)
            ComposeRatingBrand.TMDB -> Triple(TvDetailScreen.RATING_TMDB, 46, 19)
            ComposeRatingBrand.ROTTEN_TOMATOES -> Triple(TvDetailScreen.RATING_RT, 19, 19)
            ComposeRatingBrand.POPCORN -> Triple(TvDetailScreen.RATING_POPCORN, 19, 19)
            ComposeRatingBrand.METACRITIC -> Triple(TvDetailScreen.RATING_MC, 28, 19)
        }
        val density = activity.asActivity().resources.displayMetrics.density.coerceAtLeast(1f)
        val cacheKey = "${nativeBrand}_${(density * 100).roundToInt()}"
        val existing = cache[cacheKey]
        if (existing != null && !existing.isRecycled) {
            return existing to widthDp.dp
        }
        val wPx = (widthDp * density).roundToInt().coerceAtLeast(16)
        val hPx = (heightDp * density).roundToInt().coerceAtLeast(16)
        val bmp = try {
            val view = KinoDetailRatingBrandView(activity, nativeBrand)
            view.measure(
                View.MeasureSpec.makeMeasureSpec(wPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(hPx, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, wPx, hPx)
            val out = Bitmap.createBitmap(wPx, hPx, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            view.draw(canvas)
            cache[cacheKey] = out
            out
        } catch (_: Throwable) {
            null
        }
        return bmp to widthDp.dp
    }
}

/**
 * Renders the exact official native [KinoDetailRatingBrandView] icon (Douban / IMDb / TMDB /
 * Rotten Tomatoes / Metacritic) via a density-cached Bitmap for 100% visual fidelity at 60fps.
 */
@Composable
internal fun KinoComposeRatingBadge(
    activity: KinoAppHost,
    item: ComposeRatingItem,
    modifier: Modifier = Modifier,
) {
    val (bmp, widthDp) = remember(item.brand) {
        NativeRatingBrandBitmapCache.get(activity, item.brand)
    }
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val brandImageBitmap = remember(bmp) {
            if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
        }
        if (brandImageBitmap != null) {
            Image(
                bitmap = brandImageBitmap,
                contentDescription = item.brand.name,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .width(widthDp)
                    .height(19.dp),
            )
        }
        BasicText(
            text = item.scoreText,
            style = TextStyle(
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Bold,
                color = KinoComposeTokens.SurfacePearlBright,
                fontFeatureSettings = "tnum",
            ),
        )
    }
}

private fun normalizeSpecBadgeToken(raw: String): String {
    val trimmed = raw.trim()
    return when (trimmed.lowercase(Locale.ROOT)) {
        "ch_5_1", "5_1", "5.1ch" -> "5.1"
        "ch_7_1", "7_1", "7.1ch" -> "7.1"
        "ch_2_0", "2_0", "2.0ch" -> "2.0"
        "dolby_vision", "dv" -> "Dolby Vision"
        "dolby_atmos", "atmos" -> "Dolby Atmos"
        "hdr10_plus", "hdr10+" -> "HDR10+"
        "dts_hd_ma" -> "DTS-HD MA"
        "dts_x" -> "DTS:X"
        "truehd" -> "TrueHD"
        else -> trimmed
    }
}

/**
 * Renders official 4K / HDR10+ / Dolby Vision / Atmos / DTS-HD MA / 5.1 / Blu-ray PNG/vector badges
 * directly from [KinoObsidianBadges.loadBitmap] inside Compose.
 */
@Composable
internal fun KinoComposeOfficialSpecBadge(
    activity: KinoAppHost,
    token: String,
    heightDp: Dp = 20.dp,
    modifier: Modifier = Modifier,
) {
    val displayToken = remember(token) { normalizeSpecBadgeToken(token) }
    val bmp = remember(token, displayToken) {
        KinoObsidianBadges.loadBitmap(activity.asActivity(), token, 44)
            ?: KinoObsidianBadges.loadBitmap(activity.asActivity(), displayToken, 44)
    }
    val specImageBitmap = remember(bmp) {
        if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
    }
    if (specImageBitmap != null) {
        Image(
            bitmap = specImageBitmap,
            contentDescription = displayToken,
            contentScale = ContentScale.FillHeight,
            modifier = modifier.height(heightDp),
        )
    } else {
        Box(
            modifier = modifier
                .height(heightDp)
                .clip(SPEC_BADGE_FALLBACK_SHAPE)
                .background(KinoComposeTokens.GlassMid)
                .border(0.75.dp, KinoComposeTokens.StrokeSpecular, SPEC_BADGE_FALLBACK_SHAPE)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = displayToken,
                maxLines = 1,
                style = TextStyle(
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = KinoComposeTokens.TextPrimary,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }
}

/**
 * Rock-steady 60fps Apple TV+ x Infuse Poster Card.
 * Zero scale-bounce earthquake, single focus target, instant crisp 2.5.dp pure-white focus rim,
 * and reliable TV remote OK activation.
 */
@Composable
internal fun TvComposePosterCard(
    activity: KinoAppHost,
    title: String,
    posterUrl: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp = 148.dp,
    subtitle: String = "",
    topBadge: String = "",
    topLeftBadge: String = "",
    bottomBadge: String = "",
    progressFraction: Float = -1f,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val weakGpu = remember { com.poixtig.kino.TvGlassTier.isWeakTvGpu() }
    val cardScaleState = animateFloatAsState(
        targetValue = if (focused) 1.045f else 1f,
        animationSpec = if (weakGpu) {
            snap()
        } else {
            tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing)
        },
        label = "posterCardScale",
    )
    val borderColor = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline
    val titleColor = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.TextSecondary
    val posterShape = POSTER_CARD_SHAPE
    val interactionSource = remember { MutableInteractionSource() }
    val soundHost = LocalContext.current as? KinoAppHost
    val onClickWithSound: () -> Unit = remember(soundHost, onClick) {
        {
            TvFocusSound.onConfirmKey(soundHost)
            onClick()
        }
    }

    Column(
        modifier = modifier
            .width(cardWidth)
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
            .tvConfirmKey(enabled = true, onClick = onClickWithSound)
            .focusable(interactionSource = interactionSource)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClickWithSound,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f / 1.46f)
                .graphicsLayer {
                    val s = cardScaleState.value
                    scaleX = s
                    scaleY = s
                }
                .clip(posterShape)
                .background(KinoComposeTokens.BgElevated, posterShape)
                .border(
                    width = if (focused) 2.5.dp else 1.dp,
                    color = borderColor,
                    shape = posterShape,
                ),
        ) {
            val decodeW = if (weakGpu) 220 else 300
            val decodeH = if (weakGpu) 320 else 438
            KinoPosterImage(
                activity = activity,
                url = posterUrl,
                targetWidthPx = decodeW,
                targetHeightPx = decodeH,
                modifier = Modifier.fillMaxSize(),
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp)
                    .align(Alignment.BottomCenter)
                    .background(POSTER_BOTTOM_SCRIM_BRUSH),
            )

            if (topLeftBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(7.dp)
                        .clip(POSTER_BADGE_SHAPE)
                        .background(KinoComposeTokens.ScrimOverlay)
                        .border(0.75.dp, KinoComposeTokens.StrokeHairline, POSTER_BADGE_SHAPE)
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                ) {
                    BasicText(
                        text = topLeftBadge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(0xFFE6ECF7),
                            fontFeatureSettings = "tnum",
                        ),
                    )
                }
            }

            if (topBadge.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(7.dp)
                        .clip(POSTER_BADGE_SHAPE)
                        .background(KinoComposeTokens.ScrimOverlay)
                        .border(0.75.dp, KinoComposeTokens.StrokeHairline, POSTER_BADGE_SHAPE)
                        .padding(horizontal = 6.dp, vertical = 2.5.dp),
                ) {
                    BasicText(
                        text = topBadge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 12.sp,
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
                        .clip(POSTER_BADGE_SHAPE)
                        .background(Color(0xC40E1016))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    BasicText(
                        text = bottomBadge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontSize = 12.sp,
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
                        .clip(POSTER_PROGRESS_SHAPE)
                        .background(KinoComposeTokens.BorderHighlight),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progressFraction.coerceIn(0.03f, 1f))
                            .fillMaxHeight()
                            .clip(POSTER_PROGRESS_SHAPE)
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
                    fontSize = 12.sp,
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
    forceFocusedVisual: Boolean = false,
    onFocused: (() -> Unit)? = null,
) {
    TvObsidianFocusSurface(
        onClick = onClick,
        modifier = modifier,
        focusRequester = focusRequester,
        cornerRadius = 999.dp,
        restColor = if (selected) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow,
        restStroke = if (selected) KinoComposeTokens.StrokeSpecular else KinoComposeTokens.StrokeHairline,
        invertOnFocus = true,
        focusScale = 1.035f,
        contentPadding = PaddingValues(horizontal = 15.dp, vertical = 8.dp),
        forceFocusedVisual = forceFocusedVisual,
        onFocused = onFocused,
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
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (focused) KinoComposeTokens.ScrimDark else KinoComposeTokens.TextMuted,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}

@Immutable
internal data class ComposeHeroItem(
    val id: String,
    val title: String,
    val eyebrow: String,
    val artworkUrl: String,
    val metaLine: String,
    val scoreValue: String,
    val description: String,
)
