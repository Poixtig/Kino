// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.MainActivity
import com.poixtig.kino.TvDialogFocusCoordinator
import kotlinx.coroutines.delay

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
        try {
            dialog.dismiss()
        } catch (_: Throwable) {
        }
    }
}

/**
 * Reusable pure Jetpack Compose TV QR Modal used by both [com.poixtig.kino.TvRemoteConfigDialog]
 * and [com.poixtig.kino.NetdiskQrBubble].
 */
internal object KinoComposeQrModal {

    fun show(
        a: MainActivity,
        initialState: ComposeQrModalState,
        onDismissed: (() -> Unit)? = null,
    ): ComposeQrModalHandle {
        val stateHolder = mutableStateOf(initialState)
        val dlg = Dialog(a, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen)
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            QrModalContent(
                state = stateHolder.value,
                onDismiss = { dlg.dismiss() },
            )
        }
        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        dlg.setOnDismissListener {
            onDismissed?.invoke()
            focusToken?.restore()
        }
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-qr-modal")
        dlg.show()
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            if (a.isTvDevice()) {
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
    val closeRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(32L)
        try {
            closeRequester.requestFocus()
        } catch (_: Throwable) {
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xC804070D))
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                    onDismiss()
                    true
                } else {
                    false
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .widthIn(min = 520.dp, max = 720.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(KinoComposeTokens.BgElevated)
                .border(1.dp, KinoComposeTokens.StrokeSpecular, RoundedCornerShape(22.dp))
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(196.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White)
                    .padding(10.dp),
                contentAlignment = Alignment.Center,
            ) {
                val bmp = state.qrBitmap
                if (bmp != null && !bmp.isRecycled) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = state.title,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    BasicText(
                        text = "二维码生成中…",
                        style = TextStyle(color = Color(0xFF1F2937), fontSize = 12.sp),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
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
                            color = Color(0xFF93C5FD),
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }
                if (state.statusText.isNotBlank()) {
                    BasicText(
                        text = state.statusText,
                        style = TextStyle(
                            color = Color(0xFF86EFAC),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                TvComposeFilterChip(
                    label = "✕ 关闭",
                    selected = false,
                    focusRequester = closeRequester,
                    onClick = onDismiss,
                )
            }
        }
    }
}
