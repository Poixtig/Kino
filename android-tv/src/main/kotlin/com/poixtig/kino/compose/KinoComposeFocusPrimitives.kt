// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import kotlinx.coroutines.CancellationException
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalInputModeManager

/**
 * Frame-synchronized focus request replacing fixed-ms `delay()` guesses.
 * Waits for Compose layout/attachment via [withFrameNanos] and stops as soon
 * as focus is granted.
 */
internal fun InputModeManager.ensureTvKeyboardMode() {
    runCatching { requestInputMode(InputMode.Keyboard) }
}

@Composable
internal fun KinoEnsureTvKeyboardModeOnWindowFocus() {
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inputModeManager = LocalInputModeManager.current
    LaunchedEffect(windowFocused) {
        if (windowFocused) {
            inputModeManager.ensureTvKeyboardMode()
        }
    }
}

internal suspend fun FocusRequester.requestFocusFrameSynced(
    maxFrames: Int = 6,
    isFocused: (() -> Boolean)? = null,
): Boolean {
    val limit = maxFrames.coerceAtLeast(1)
    for (attempt in 0 until limit) {
        withFrameNanos { }
        val invoked = runCatching {
            requestFocus()
            true
        }.getOrDefault(false)
        if (invoked) {
            withFrameNanos { }
            if (isFocused == null || isFocused()) return true
        }
    }
    return isFocused?.invoke() ?: false
}

/**
 * Recovers modal focus on the first directional KeyDown if no descendant currently holds focus,
 * without swallowing the user's directional key event.
 */
internal fun Modifier.kinoModalFocusRecovery(
    isAnyChildFocused: () -> Boolean,
    onRecover: () -> Any?,
): Modifier = onPreviewKeyEvent { ev ->
    if (ev.type == KeyEventType.KeyDown && !isAnyChildFocused() &&
        (ev.key == Key.DirectionUp || ev.key == Key.DirectionDown ||
            ev.key == Key.DirectionLeft || ev.key == Key.DirectionRight)
    ) {
        val recovered = runCatching { onRecover() }.isSuccess
        if (recovered && isAnyChildFocused()) {
            return@onPreviewKeyEvent true
        }
    }
    false
}

/**
 * Gates modal initial focus on [LocalWindowInfo.current.isWindowFocused] + [withFrameNanos]
 * so Compose dialogs never race Android Window focus transitions or drop initial D-pad presses.
 */
@Composable
internal fun KinoWindowFocusedInitialFocus(
    vararg keys: Any?,
    isAnyChildFocused: () -> Boolean,
    onFocused: () -> Unit = {},
    targetRequester: () -> FocusRequester?,
    fallbackRequester: (() -> FocusRequester?)? = null,
) {
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val inputModeManager = LocalInputModeManager.current
    LaunchedEffect(*keys, windowFocused) {
        if (!windowFocused) return@LaunchedEffect
        inputModeManager.ensureTvKeyboardMode()
        if (isAnyChildFocused()) {
            onFocused()
            return@LaunchedEffect
        }
        withFrameNanos { }
        for (attempt in 0 until 6) {
            if (isAnyChildFocused()) {
                onFocused()
                return@LaunchedEffect
            }
            val target = targetRequester()
            if (target != null) {
                runCatching { target.requestFocus() }
            }
            withFrameNanos { }
            if (isAnyChildFocused()) {
                onFocused()
                return@LaunchedEffect
            }
        }
        if (!isAnyChildFocused()) {
            val fallback = fallbackRequester?.invoke()
            if (fallback != null) {
                runCatching { fallback.requestFocus() }
                withFrameNanos { }
                if (isAnyChildFocused()) {
                    onFocused()
                }
            }
        }
    }
}

/**
 * Weak-GPU aware, cancellation-safe scroll helper: snaps directly via [LazyListState.scrollToItem]
 * on weak TV GPUs and animates smoothly via [LazyListState.animateScrollToItem] on capable GPUs.
 * Always rethrows [CancellationException] while shielding against transient layout/index errors.
 */
internal suspend fun LazyListState.kinoScrollToItem(index: Int, scrollOffset: Int = 0) {
    try {
        if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) {
            scrollToItem(index, scrollOffset)
        } else {
            animateScrollToItem(index, scrollOffset)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
    }
}

/** Cancellation-safe immediate snap via [LazyListState.scrollToItem]. */
internal suspend fun LazyListState.kinoSnapToItem(index: Int, scrollOffset: Int = 0) {
    try {
        scrollToItem(index, scrollOffset)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
    }
}

/** Weak-GPU aware, cancellation-safe scroll helper for [LazyGridState]. */
internal suspend fun LazyGridState.kinoScrollToItem(index: Int, scrollOffset: Int = 0) {
    try {
        if (com.poixtig.kino.TvGlassTier.isWeakTvGpu()) {
            scrollToItem(index, scrollOffset)
        } else {
            animateScrollToItem(index, scrollOffset)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
    }
}

/** Cancellation-safe immediate snap via [LazyGridState.scrollToItem]. */
internal suspend fun LazyGridState.kinoSnapToItem(index: Int, scrollOffset: Int = 0) {
    try {
        scrollToItem(index, scrollOffset)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
    }
}
