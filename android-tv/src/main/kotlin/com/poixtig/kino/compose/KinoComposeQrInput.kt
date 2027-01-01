// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.content.Context
import android.os.SystemClock
import android.view.inputmethod.InputMethodManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.KinoCompanionServer
import com.poixtig.kino.core.KinoAppHost
import kotlinx.coroutines.delay

private val QrInputShape = RoundedCornerShape(12.dp)
private val QrBtnShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)

/**
 * Reusable TV-friendly Compose text input with:
 * - Inline QR button ("扫码") placed right beside the input box.
 * - Automatic live Global Companion sync via [KinoCompanionServer.registerActivePrompt].
 * - Optional double-click-to-IME mode ([doubleClickIme] = true) so single clicks or focus
 *   never accidentally pop up the Android TV system keyboard.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun KinoComposeQrInputField(
    activity: KinoAppHost,
    value: String,
    onValueChange: (String) -> Unit,
    promptTitle: String,
    placeholder: String = "",
    password: Boolean = false,
    doubleClickIme: Boolean = false,
    registerWhenUnfocused: Boolean = false,
    qrButtonLabel: String = "扫码",
    companionTab: String = "input",
    onOpenQr: (() -> Unit)? = null,
    onSubmit: (() -> Unit)? = null,
    imeAction: ImeAction = ImeAction.Done,
    focusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
    subContent: (@Composable () -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val localView = LocalView.current
    val latestValue by rememberUpdatedState(value)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    val latestOnSubmit by rememberUpdatedState(onSubmit)

    var boxFocused by remember { mutableStateOf(false) }
    var imeUnlocked by remember { mutableStateOf(!doubleClickIme) }
    // Track whether the newly mounted BasicTextField actually gained focus before allowing
    // onFocusChanged(false) to re-lock it (fixes race where initial false immediately re-locked IME).
    var imeFieldHasFocused by remember { mutableStateOf(false) }
    var lastClickMs by remember { mutableLongStateOf(0L) }
    var lastEventMs by remember { mutableLongStateOf(0L) }
    var showDoubleClickHint by remember { mutableStateOf(false) }
    val innerFieldRequester = remember { FocusRequester() }
    val lockBoxRequester = focusRequester ?: remember { FocusRequester() }

    val shouldRegisterCompanion = boxFocused || registerWhenUnfocused
    DisposableEffect(shouldRegisterCompanion, promptTitle, placeholder) {
        if (!shouldRegisterCompanion) {
            onDispose { }
        } else {
            if (!activity.isPrivateMode) {
                KinoCompanionServer.start(activity.asActivity())
            }
            val token = KinoCompanionServer.registerActivePrompt(
                promptTitle,
                placeholder,
                latestValue,
                KinoCompanionServer.PromptHandler { text, clear ->
                    activity.uiHandler.post {
                        if (clear) {
                            latestOnValueChange("")
                        } else {
                            latestOnValueChange(text)
                        }
                    }
                },
            )
            onDispose {
                KinoCompanionServer.clearActivePrompt(token)
            }
        }
    }

    LaunchedEffect(showDoubleClickHint) {
        if (showDoubleClickHint) {
            delay(1800L)
            showDoubleClickHint = false
        }
    }

    LaunchedEffect(imeUnlocked) {
        if (doubleClickIme && imeUnlocked) {
            imeFieldHasFocused = false
            innerFieldRequester.requestFocusFrameSynced(maxFrames = 4)
            keyboardController?.show()
            runCatching {
                val imm = activity.asActivity().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                @Suppress("DEPRECATION")
                imm?.showSoftInput(localView, InputMethodManager.SHOW_FORCED)
            }
            delay(90L)
            if (imeUnlocked) {
                keyboardController?.show()
                runCatching {
                    val imm = activity.asActivity().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.showSoftInput(localView, InputMethodManager.SHOW_IMPLICIT)
                }
            }
        } else {
            imeFieldHasFocused = false
        }
    }

    fun triggerDoubleClickCheck() {
        val now = SystemClock.uptimeMillis()
        // Dedup key-event + clickable firing within the same OK press
        if (now - lastEventMs < 70L) return
        lastEventMs = now
        if (now - lastClickMs in 70L..680L) {
            lastClickMs = 0L
            showDoubleClickHint = false
            imeUnlocked = true
        } else {
            lastClickMs = now
            showDoubleClickHint = true
        }
    }

    fun handleQrClick() {
        if (!activity.isPrivateMode) {
            KinoCompanionServer.start(activity.asActivity())
        }
        KinoCompanionServer.registerActivePrompt(
            promptTitle,
            placeholder,
            latestValue,
            KinoCompanionServer.PromptHandler { text, clear ->
                activity.uiHandler.post {
                    if (clear) {
                        latestOnValueChange("")
                    } else {
                        latestOnValueChange(text)
                    }
                }
            },
        )
        if (onOpenQr != null) {
            onOpenQr()
        } else {
            KinoCompanionServer.showQrDialog(activity, companionTab)
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .clip(QrInputShape)
                .background(if (boxFocused) KinoComposeTokens.GlassHigh else KinoComposeTokens.GlassLow)
                .border(
                    width = if (boxFocused) 1.8.dp else 1.dp,
                    color = if (boxFocused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeSpecular,
                    shape = QrInputShape,
                )
                .padding(horizontal = 13.dp, vertical = 10.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (doubleClickIme && !imeUnlocked) {
                    val lockedInteraction = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(lockBoxRequester)
                            .onFocusChanged { st ->
                                boxFocused = st.isFocused
                                if (!st.isFocused) {
                                    lastClickMs = 0L
                                    showDoubleClickHint = false
                                }
                            }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                if (ev.nativeKeyEvent.repeatCount > 0) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                        triggerDoubleClickCheck()
                                        true
                                    }
                                    Key.DirectionDown -> {
                                        focusManager.moveFocus(FocusDirection.Down)
                                        true
                                    }
                                    Key.DirectionRight -> {
                                        focusManager.moveFocus(FocusDirection.Right)
                                        true
                                    }
                                    else -> false
                                }
                            }
                            .clickable(
                                interactionSource = lockedInteraction,
                                indication = null,
                                onClick = { triggerDoubleClickCheck() },
                            ),
                    ) {
                        val displayText = when {
                            value.isNotEmpty() && password -> "•".repeat(value.length.coerceAtMost(24))
                            value.isNotEmpty() -> value
                            else -> placeholder.ifBlank { "双击确定键调起系统输入法" }
                        }
                        BasicText(
                            text = displayText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 15.sp,
                                fontWeight = if (value.isNotEmpty()) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (value.isNotEmpty()) KinoComposeTokens.TextPrimary else KinoComposeTokens.TextMuted,
                            ),
                        )
                    }
                    if (showDoubleClickHint) {
                        BasicText(
                            text = "再按一次确定键呼出系统输入法",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = KinoComposeTokens.CinemaGold,
                            ),
                        )
                    }
                } else {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        singleLine = true,
                        cursorBrush = SolidColor(KinoComposeTokens.TextPrimary),
                        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
                        textStyle = TextStyle(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = KinoComposeTokens.TextPrimary,
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = imeAction),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                keyboardController?.hide()
                                if (doubleClickIme) imeUnlocked = false
                                latestOnSubmit?.invoke()
                            },
                            onDone = {
                                keyboardController?.hide()
                                if (doubleClickIme) imeUnlocked = false
                                latestOnSubmit?.invoke()
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(if (doubleClickIme) innerFieldRequester else lockBoxRequester)
                            .onFocusChanged { st ->
                                boxFocused = st.isFocused
                                if (st.isFocused) {
                                    imeFieldHasFocused = true
                                } else if (doubleClickIme && imeFieldHasFocused) {
                                    imeUnlocked = false
                                    imeFieldHasFocused = false
                                }
                            }
                            .onPreviewKeyEvent { ev ->
                                if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (ev.key) {
                                    Key.Enter, Key.NumPadEnter -> {
                                        if (latestOnSubmit != null) {
                                            keyboardController?.hide()
                                            if (doubleClickIme) imeUnlocked = false
                                            latestOnSubmit?.invoke()
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    Key.Escape, Key.Back -> {
                                        if (doubleClickIme && imeUnlocked) {
                                            keyboardController?.hide()
                                            imeUnlocked = false
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    Key.DirectionDown -> {
                                        if (doubleClickIme) imeUnlocked = false
                                        focusManager.moveFocus(FocusDirection.Down)
                                        true
                                    }
                                    Key.DirectionRight -> {
                                        if (value.isEmpty()) {
                                            if (doubleClickIme) imeUnlocked = false
                                            focusManager.moveFocus(FocusDirection.Right)
                                            true
                                        } else {
                                            false
                                        }
                                    }
                                    else -> false
                                }
                            },
                        decorationBox = { inner ->
                            if (value.isEmpty() && placeholder.isNotBlank()) {
                                BasicText(
                                    text = placeholder,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = TextStyle(
                                        fontSize = 14.sp,
                                        color = KinoComposeTokens.TextMuted,
                                    ),
                                )
                            }
                            inner()
                        },
                    )
                }
                subContent?.invoke()
            }
        }

        QrInlineButton(
            label = qrButtonLabel,
            onClick = { handleQrClick() },
        )
    }
}

@Composable
private fun QrInlineButton(
    label: String,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .clip(QrBtnShape)
            .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassMid, QrBtnShape)
            .border(
                width = if (focused) 1.8.dp else 1.dp,
                color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeSpecular,
                shape = QrBtnShape,
            )
            .onFocusChanged { focused = it.isFocused }
            .tvConfirmKey(enabled = true, onClick = onClick)
            .focusable(interactionSource = interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            text = label,
            maxLines = 1,
            style = TextStyle(
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
            ),
        )
    }
}
