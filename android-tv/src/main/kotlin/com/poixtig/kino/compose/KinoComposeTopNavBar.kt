// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import com.poixtig.kino.MotionTokens
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.HomeDock
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvFocusSound
import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.min

internal data class ComposeTopNavItem(
    val key: String,
    val label: String,
    val iconKind: Int,
    val onClick: () -> Unit,
)

internal data class ComposeTopNavUiState(
    val items: List<ComposeTopNavItem>,
    val activeIndex: Int,
    val fitScale: Float,
    val topMarginDp: Int,
    val topSafeInsetDp: Int,
    val scrollCompact: Boolean,
    val idleHidden: Boolean,
    val barFocused: Boolean,
    val focusRequestToken: Int,
    val focusTargetIndex: Int,
)

/**
 * Pure Jetpack Compose host for the TV floating top navigation bar, replacing legacy View
 * inflation, ValueAnimator transitions, and DockLens drawing inside [HomeDock].
 */
internal class KinoComposeTopNavHost(
    private val activity: KinoAppHost,
    private val root: FrameLayout,
    items: List<ComposeTopNavItem>,
    private val homeIndex: Int,
    fitScale: Float,
    topMarginDp: Int,
    topSafeInsetDp: Int,
    private val onReturnToContent: () -> Unit,
) {
    private val uiState = mutableStateOf(
        ComposeTopNavUiState(
            items = items,
            activeIndex = homeIndex,
            fitScale = fitScale,
            topMarginDp = topMarginDp,
            topSafeInsetDp = topSafeInsetDp,
            scrollCompact = false,
            idleHidden = true,
            barFocused = false,
            focusRequestToken = 0,
            focusTargetIndex = homeIndex,
        ),
    )

    private var composeView: ComposeView? = null
    private val idleHideRunnable = Runnable {
        val cur = uiState.value
        if (!cur.barFocused && activity.isHostAlive()) {
            uiState.value = cur.copy(idleHidden = true)
            updateContainerFocusability(canFocus = false)
        }
    }

    fun mount(): ComposeView? {
        if (composeView != null && composeView?.parent === root) return composeView
        return try {
            val cv = KinoComposeHostBridge.createComposeView(activity.asActivity()) {
                KinoComposeTopNavBar(
                    activity = activity,
                    state = uiState.value,
                    onFocusStateChanged = ::onBarFocusChanged,
                    onReturnToContent = {
                        onBarFocusChanged(false)
                        onReturnToContent()
                    },
                )
            }
            cv.tag = "home-dock"
            val overlayHeightPx = activity.dpPx(max(112, uiState.value.topSafeInsetDp + 56).toFloat())
            root.addView(
                cv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    overlayHeightPx,
                    Gravity.TOP,
                ),
            )
            composeView = cv
            updateContainerFocusability(canFocus = false)
            cv
        } catch (t: Throwable) {
            android.util.Log.e("KinoComposeTopNav", "Compose top nav mount failed", t)
            null
        }
    }

    fun isMounted(): Boolean {
        val cv = composeView ?: return false
        return cv.parent === root
    }

    fun contains(view: View?): Boolean {
        val cv = composeView ?: return false
        if (view == null) return false
        if (view === cv) return true
        var p = view.parent
        while (p != null) {
            if (p === cv) return true
            p = p.parent
        }
        return false
    }

    fun revealAndFocus(targetIndex: Int = homeIndex) {
        val cv = composeView ?: return
        val cur = uiState.value
        if (cur.items.isEmpty()) return
        val clamped = max(0, min(targetIndex, cur.items.size - 1))
        activity.uiHandler.removeCallbacks(idleHideRunnable)
        updateContainerFocusability(canFocus = true)
        val nextToken = cur.focusRequestToken + 1
        uiState.value = cur.copy(
            idleHidden = false,
            scrollCompact = false,
            barFocused = true,
            focusTargetIndex = clamped,
            focusRequestToken = nextToken,
        )
        cv.post {
            cv.requestFocus()
        }
    }

    fun onScrollCompact(compact: Boolean) {
        val cur = uiState.value
        if (cur.barFocused) return
        if (cur.scrollCompact != compact) {
            uiState.value = cur.copy(scrollCompact = compact)
            updateContainerFocusability(canFocus = !compact && !cur.idleHidden)
        }
    }

    fun onLeftDock() {
        onBarFocusChanged(false)
    }

    fun detach() {
        activity.uiHandler.removeCallbacks(idleHideRunnable)
    }

    private fun onBarFocusChanged(focused: Boolean) {
        val cur = uiState.value
        if (cur.barFocused == focused) return
        if (focused) {
            activity.uiHandler.removeCallbacks(idleHideRunnable)
            updateContainerFocusability(canFocus = true)
            uiState.value = cur.copy(barFocused = true, idleHidden = false)
        } else {
            activity.uiHandler.removeCallbacks(idleHideRunnable)
            uiState.value = cur.copy(barFocused = false, idleHidden = true)
            updateContainerFocusability(canFocus = false)
        }
    }

    private fun scheduleIdleHide() {
        activity.uiHandler.removeCallbacks(idleHideRunnable)
        if (!uiState.value.barFocused) {
            activity.uiHandler.postDelayed(idleHideRunnable, IDLE_HIDE_DELAY_MS)
        }
    }

    private fun updateContainerFocusability(canFocus: Boolean) {
        val cv = composeView ?: return
        val desired = if (canFocus) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        if (cv.descendantFocusability != desired) {
            cv.descendantFocusability = desired
        }
    }

    companion object {
        private const val IDLE_HIDE_DELAY_MS = 3500L
    }
}

@Composable
private fun KinoComposeTopNavBar(
    activity: KinoAppHost,
    state: ComposeTopNavUiState,
    onFocusStateChanged: (Boolean) -> Unit,
    onReturnToContent: () -> Unit,
) {
    val isVisible = state.barFocused || !state.idleHidden
    val barAlpha by animateFloatAsState(
        targetValue = if (isVisible) 1f else 0f,
        animationSpec = tween(durationMillis = MotionTokens.DURATION_STANDARD_MS, easing = FastOutSlowInEasing),
        label = "topNavAlpha",
    )
    val barTranslateY by animateFloatAsState(
        targetValue = if (isVisible) 0f else -24f,
        animationSpec = spring(dampingRatio = 0.82f, stiffness = 360f),
        label = "topNavTranslateY",
    )
    val scrimAlpha by animateFloatAsState(
        targetValue = when {
            state.barFocused -> 0.64f
            isVisible -> 0.42f
            else -> 0f
        },
        animationSpec = tween(durationMillis = MotionTokens.DURATION_STANDARD_MS, easing = FastOutSlowInEasing),
        label = "topNavScrimAlpha",
    )

    val requesters = remember(state.items.size) {
        List(state.items.size) { FocusRequester() }
    }
    var focusedIndex by remember { mutableIntStateOf(-1) }

    LaunchedEffect(state.focusRequestToken) {
        if (state.focusRequestToken > 0 && state.focusTargetIndex in requesters.indices) {
            delay(16L)
            try {
                requesters[state.focusTargetIndex].requestFocus()
            } catch (_: Throwable) {
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = barAlpha },
    ) {
        // Subtle top gradient scrim so floating capsule stays legible over bright hero artwork
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height((state.topSafeInsetDp + 36).dp)
                .graphicsLayer { alpha = scrimAlpha }
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            Color(0xE808090D),
                            Color(0x9808090D),
                            Color(0x3008090D),
                            Color.Transparent,
                        ),
                    ),
                ),
        )

        // Centered Apple tvOS-style obsidian-glass floating capsule
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = state.topMarginDp.dp)
                .graphicsLayer { translationY = barTranslateY },
            contentAlignment = Alignment.TopCenter,
        ) {
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(KinoComposeTokens.LiquidGlassNavBrush)
                    .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, CircleShape)
                    .padding(horizontal = 10.dp, vertical = 5.dp)
                    .onFocusChanged { rowFocus ->
                        if (rowFocus.hasFocus) {
                            onFocusStateChanged(true)
                        } else {
                            focusedIndex = -1
                            onFocusStateChanged(false)
                        }
                    }
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val curIdx = if (focusedIndex in state.items.indices) focusedIndex else state.activeIndex
                        when (keyEvent.key) {
                            Key.DirectionDown, Key.Back, Key.Escape -> {
                                onReturnToContent()
                                true
                            }
                            Key.DirectionUp -> true
                            Key.DirectionLeft -> {
                                val next = HomeDock.wrapHorizontalIndex(curIdx, state.items.size, true)
                                if (next in requesters.indices) {
                                    try {
                                        requesters[next].requestFocus()
                                    } catch (_: Throwable) {
                                    }
                                }
                                true
                            }
                            Key.DirectionRight -> {
                                val next = HomeDock.wrapHorizontalIndex(curIdx, state.items.size, false)
                                if (next in requesters.indices) {
                                    try {
                                        requesters[next].requestFocus()
                                    } catch (_: Throwable) {
                                    }
                                }
                                true
                            }
                            else -> false
                        }
                    },
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                state.items.forEachIndexed { idx, item ->
                    val isSelected = idx == state.activeIndex
                    val isItemFocused = idx == focusedIndex
                    ComposeTopNavPill(
                        activity = activity,
                        item = item,
                        selected = isSelected,
                        focused = isItemFocused,
                        canFocus = isVisible,
                        fitScale = state.fitScale,
                        focusRequester = requesters[idx],
                        onFocusChanged = { nowFocused ->
                            if (nowFocused) {
                                focusedIndex = idx
                                onFocusStateChanged(true)
                            } else if (focusedIndex == idx) {
                                focusedIndex = -1
                            }
                        },
                        onClick = {
                            if (item.key == "nav-home") {
                                onReturnToContent()
                            } else {
                                item.onClick()
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ComposeTopNavPill(
    activity: KinoAppHost,
    item: ComposeTopNavItem,
    selected: Boolean,
    focused: Boolean,
    canFocus: Boolean,
    fitScale: Float,
    focusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 400f),
        label = "topNavPillScale",
    )
    val bgColor by animateColorAsState(
        targetValue = when {
            focused -> Color(0xF0F4F6FA)
            selected -> Color(0x2AFFFFFF)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = MotionTokens.DURATION_TV_PAGE_FADE_MS, easing = FastOutSlowInEasing),
        label = "topNavPillBg",
    )
    val borderColor by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> Color(0x48FFFFFF)
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = MotionTokens.DURATION_TV_PAGE_FADE_MS, easing = FastOutSlowInEasing),
        label = "topNavPillBorder",
    )
    val fgColor by animateColorAsState(
        targetValue = when {
            focused -> Color(0xFF0C1018)
            selected -> Color.White
            else -> Color(0xD6EFF2F8)
        },
        animationSpec = tween(durationMillis = MotionTokens.DURATION_FAST_MS, easing = FastOutSlowInEasing),
        label = "topNavPillFg",
    )
    val iconSizeDp = (15f * fitScale).coerceIn(13f, 18f).dp
    val fontSizeSp = (12.8f * fitScale).coerceIn(11.5f, 15f).sp
    val padH = (11f * fitScale).coerceIn(9f, 14f).dp
    val padV = (7f * fitScale).coerceIn(5.5f, 9f).dp

    Row(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(bgColor)
            .then(
                if (focused) {
                    Modifier.border(1.2.dp, borderColor, CircleShape)
                } else {
                    Modifier
                },
            )
            .focusRequester(focusRequester)
            .focusProperties { this.canFocus = canFocus }
            .onFocusChanged { onFocusChanged(it.isFocused) }
            .tvConfirmKey(enabled = canFocus) {
                TvFocusSound.onConfirmKey(activity)
                onClick()
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    TvFocusSound.onConfirmKey(activity)
                    onClick()
                },
            )
            .padding(horizontal = padH, vertical = padV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(modifier = Modifier.size(iconSizeDp)) {
            drawNavIcon(kind = item.iconKind, color = fgColor)
        }
        Spacer(modifier = Modifier.width((4.5f * fitScale).coerceIn(3.5f, 6f).dp))
        BasicText(
            text = item.label,
            maxLines = 1,
            style = TextStyle(
                color = fgColor,
                fontSize = fontSizeSp,
                fontWeight = FontWeight.Bold,
            ),
        )
    }
}

private fun DrawScope.drawNavIcon(kind: Int, color: Color) {
    val w = size.width
    val h = size.height
    if (w <= 0f || h <= 0f) return
    val cx = w * 0.5f
    val cy = h * 0.5f
    val r = min(w, h) * 0.43f
    val stroke = Stroke(
        width = max(1.6f, min(w, h) * 0.11f),
        cap = StrokeCap.Round,
        join = StrokeJoin.Round,
    )

    when (kind) {
        HomeDock.ICON_HOME -> {
            val roof = Path().apply {
                moveTo(cx - r * 0.88f, cy - r * 0.06f)
                lineTo(cx, cy - r * 0.84f)
                lineTo(cx + r * 0.88f, cy - r * 0.06f)
            }
            drawPath(roof, color = color, style = stroke)
            val walls = Path().apply {
                moveTo(cx - r * 0.58f, cy - r * 0.12f)
                lineTo(cx - r * 0.58f, cy + r * 0.80f)
                lineTo(cx - r * 0.18f, cy + r * 0.80f)
                lineTo(cx - r * 0.18f, cy + r * 0.26f)
                lineTo(cx + r * 0.18f, cy + r * 0.26f)
                lineTo(cx + r * 0.18f, cy + r * 0.80f)
                lineTo(cx + r * 0.58f, cy + r * 0.80f)
                lineTo(cx + r * 0.58f, cy - r * 0.12f)
            }
            drawPath(walls, color = color, style = stroke)
        }
        HomeDock.ICON_SEARCH -> {
            val lx = cx - r * 0.14f
            val ly = cy - r * 0.14f
            val lensR = r * 0.55f
            drawCircle(color = color, radius = lensR, center = Offset(lx, ly), style = stroke)
            val start = lensR * 0.72f
            drawLine(
                color = color,
                start = Offset(lx + start, ly + start),
                end = Offset(cx + r * 0.80f, cy + r * 0.80f),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round,
            )
        }
        HomeDock.ICON_LIVE -> {
            val left = cx - r * 0.84f
            val top = cy - r * 0.72f
            val rectW = r * 1.68f
            val rectH = r * 1.14f
            drawRoundRect(
                color = color,
                topLeft = Offset(left, top),
                size = Size(rectW, rectH),
                cornerRadius = CornerRadius(r * 0.22f, r * 0.22f),
                style = stroke,
            )
            val bottom = top + rectH
            val standY = cy + r * 0.80f
            drawLine(color, Offset(cx, bottom), Offset(cx, standY), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawLine(
                color,
                Offset(cx - r * 0.42f, standY),
                Offset(cx + r * 0.42f, standY),
                strokeWidth = stroke.width,
                cap = StrokeCap.Round,
            )
            val midY = (top + bottom) * 0.5f
            val tri = Path().apply {
                moveTo(cx - r * 0.15f, midY - r * 0.25f)
                lineTo(cx + r * 0.25f, midY)
                lineTo(cx - r * 0.15f, midY + r * 0.25f)
                close()
            }
            drawPath(tri, color = color)
        }
        HomeDock.ICON_FAVORITE -> {
            val heart = Path().apply {
                val topDipY = cy - r * 0.36f
                val bottomTipY = cy + r * 0.78f
                val lobePeakY = cy - r * 0.84f
                val sideX = r * 0.86f
                val sideY = cy - r * 0.16f
                moveTo(cx, bottomTipY)
                cubicTo(cx - r * 0.38f, cy + r * 0.48f, cx - sideX, cy + r * 0.18f, cx - sideX, sideY)
                cubicTo(cx - sideX, lobePeakY, cx - r * 0.24f, lobePeakY, cx, topDipY)
                cubicTo(cx + r * 0.24f, lobePeakY, cx + sideX, lobePeakY, cx + sideX, sideY)
                cubicTo(cx + sideX, cy + r * 0.18f, cx + r * 0.38f, cy + r * 0.48f, cx, bottomTipY)
                close()
            }
            drawPath(heart, color = color, style = stroke)
        }
        HomeDock.ICON_ACCOUNT -> {
            val baseY = cy + r * 0.54f
            val leftTop = cy - r * 0.08f
            val rightTop = cy - r * 0.02f
            val cloud = Path().apply {
                moveTo(cx - r * 0.52f, baseY)
                cubicTo(cx - r * 0.94f, baseY, cx - r * 0.94f, leftTop, cx - r * 0.50f, leftTop)
                cubicTo(cx - r * 0.44f, cy - r * 0.78f, cx + r * 0.36f, cy - r * 0.82f, cx + r * 0.52f, rightTop)
                cubicTo(cx + r * 0.92f, rightTop, cx + r * 0.92f, baseY, cx + r * 0.52f, baseY)
                close()
            }
            drawPath(cloud, color = color, style = stroke)
        }
        HomeDock.ICON_SETTINGS -> {
            val xLeft = cx - r * 0.82f
            val xRight = cx + r * 0.82f
            val rows = floatArrayOf(cy - r * 0.56f, cy, cy + r * 0.56f)
            val knobs = floatArrayOf(cx - r * 0.24f, cx + r * 0.30f, cx - r * 0.10f)
            val knobR = r * 0.19f
            for (i in 0..2) {
                val y = rows[i]
                val kx = knobs[i]
                drawLine(color, Offset(xLeft, y), Offset(kx - knobR, y), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawLine(color, Offset(kx + knobR, y), Offset(xRight, y), strokeWidth = stroke.width, cap = StrokeCap.Round)
                drawCircle(color = color, radius = knobR, center = Offset(kx, y), style = stroke)
            }
        }
        HomeDock.ICON_HISTORY -> {
            drawCircle(color = color, radius = r * 0.78f, center = Offset(cx, cy), style = stroke)
            drawLine(color, Offset(cx, cy), Offset(cx, cy - r * 0.44f), strokeWidth = stroke.width, cap = StrokeCap.Round)
            drawLine(color, Offset(cx, cy), Offset(cx + r * 0.34f, cy + r * 0.22f), strokeWidth = stroke.width, cap = StrokeCap.Round)
        }
        HomeDock.ICON_SOURCES -> {
            val diamond = Path().apply {
                moveTo(cx, cy - r * 0.80f)
                lineTo(cx + r * 0.82f, cy - r * 0.32f)
                lineTo(cx, cy + r * 0.14f)
                lineTo(cx - r * 0.82f, cy - r * 0.32f)
                close()
            }
            drawPath(diamond, color = color, style = stroke)
            val layer1 = Path().apply {
                moveTo(cx - r * 0.78f, cy + r * 0.16f)
                lineTo(cx, cy + r * 0.54f)
                lineTo(cx + r * 0.78f, cy + r * 0.16f)
            }
            drawPath(layer1, color = color, style = stroke)
            val layer2 = Path().apply {
                moveTo(cx - r * 0.78f, cy + r * 0.52f)
                lineTo(cx, cy + r * 0.88f)
                lineTo(cx + r * 0.78f, cy + r * 0.52f)
            }
            drawPath(layer2, color = color, style = stroke)
        }
        else -> {
            drawCircle(color = color, radius = r * 0.65f, center = Offset(cx, cy), style = stroke)
        }
    }
}
