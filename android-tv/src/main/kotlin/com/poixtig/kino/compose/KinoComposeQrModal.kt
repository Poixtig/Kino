// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvRemoteDialog
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.platform.LocalConfiguration

@Immutable
internal data class ComposeQrModalState(
    val title: String,
    val subtitle: String = "",
    val urlText: String = "",
    val statusText: String = "",
    val qrBitmap: Bitmap? = null,
)

internal class ComposeQrModalHandle(
    val dialog: Dialog,
    private val state: MutableState<ComposeQrModalState>,
) {
    fun updateStatus(text: String) {
        state.value = state.value.copy(statusText = text)
    }

    fun updateBitmap(bmp: Bitmap?) {
        state.value = state.value.copy(qrBitmap = bmp)
    }

    fun dismiss() {
        TvDialogFocusCoordinator.safeDismiss(dialog)
    }
}

/**
 * Reusable pure Jetpack Compose TV QR Modal used by both [com.poixtig.kino.TvRemoteConfigDialog]
 * and [com.poixtig.kino.NetdiskQrBubble].
 * Uses deterministic native [TvRemoteDialog.onDispatchDpadKey] focus with frame-0 white-pill
 * highlight and zero FocusRequester/delay races.
 */
internal object KinoComposeQrModal {

    fun show(
        a: KinoAppHost,
        initialState: ComposeQrModalState,
        onDismissed: (() -> Unit)? = null,
    ): ComposeQrModalHandle {
        val stateHolder = mutableStateOf(initialState)
        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-qr-modal"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        dlg.onDispatchDpadKey = { ev ->
            when (ev.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT -> true
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_BACK,
                KeyEvent.KEYCODE_ESCAPE -> {
                    if (ev.action == KeyEvent.ACTION_UP && dlg.isShowing) {
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                    }
                    true
                }
                else -> false
            }
        }

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            QrModalContent(
                state = stateHolder.value,
                onDismiss = { TvDialogFocusCoordinator.safeDismiss(dlg) },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            onDismissed?.invoke()
            focusToken?.restore()
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-qr-modal")
        TvDialogFocusCoordinator.safeShow(dlg)
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (a.isTvMode()) {
                @Suppress("DEPRECATION")
                win.decorView.systemUiVisibility = 5894
            }
        }
        return ComposeQrModalHandle(dlg, stateHolder)
    }
}

@Composable
private fun QrModalContent(
    state: ComposeQrModalState,
    onDismiss: () -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(KinoComposeTokens.LiquidGlassScrim),
        contentAlignment = Alignment.Center,
    ) {
        val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
        Row(
            modifier = Modifier
                .padding(horizontal = 24.dp, vertical = 16.dp)
                .widthIn(min = 520.dp, max = 720.dp)
                .heightIn(max = maxModalHeight)
                .clip(RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .background(KinoComposeTokens.LiquidGlassPanelBrush)
                .border(1.dp, KinoComposeTokens.LiquidGlassBorderBrush, RoundedCornerShape(KinoComposeTokens.RadiusModal))
                .padding(horizontal = 26.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(196.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(KinoComposeTokens.FocusFillPearl)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = state.qrBitmap
                val qrImageBitmap = remember(bmp) {
                    if (bmp != null && !bmp.isRecycled) bmp.asImageBitmap() else null
                }
                if (qrImageBitmap != null) {
                    Image(
                        bitmap = qrImageBitmap,
                        contentDescription = state.title,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    BasicText(
                        text = "二维码生成中…",
                        style = TextStyle(color = KinoComposeTokens.TextOnFocus, fontSize = 12.sp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    text = state.title,
                    style = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                if (state.subtitle.isNotBlank()) {
                    BasicText(
                        text = state.subtitle,
                        style = TextStyle(color = KinoComposeTokens.TextSecondary, fontSize = 13.sp),
                    )
                }
                if (state.urlText.isNotBlank()) {
                    BasicText(
                        text = state.urlText,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextIce,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
                if (state.statusText.isNotBlank()) {
                    BasicText(
                        text = state.statusText,
                        style = TextStyle(
                            color = KinoComposeTokens.StatusSuccessLight,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                TvComposeFilterChip(
                    label = "关闭",
                    selected = false,
                    forceFocusedVisual = true,
                    onClick = onDismiss,
                )
            }
        }
    }
}
