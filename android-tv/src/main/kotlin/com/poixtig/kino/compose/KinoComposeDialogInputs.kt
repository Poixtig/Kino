// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.compose

import android.app.Dialog
import android.graphics.Color as AndroidColor
import android.graphics.drawable.ColorDrawable
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.Prefs
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.core.KinoAppHost
import kotlin.math.roundToInt
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration

/**
 * Reusable Pure-Compose TV Liquid Glass input & tuner modals:
 * 1. Single-field Text Input Modal (replaces legacy AppDialog.setView EditText popups)
 * 2. Multi-Field Form Modal (replaces dynamic plugin multiinput & AList mount View forms)
 * 3. Custom Dual-Color Ambient Glow Tuner Modal (replaces KinoAppearanceStudioUiSupport View dialog)
 */
internal object KinoComposeDialogInputs {

    private val ModalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
    private val CardShape = RoundedCornerShape(KinoComposeTokens.RadiusCard)
    private val RowShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
    private val FieldShape = RoundedCornerShape(10.dp)
    private val PillShape = RoundedCornerShape(KinoComposeTokens.RadiusPill)

    private fun configureWindow(dlg: Dialog, needsIme: Boolean) {
        dlg.window?.let { win ->
            win.decorView.tag = "app-dialog"
            win.setWindowAnimations(0)
            win.setBackgroundDrawable(ColorDrawable(AndroidColor.TRANSPARENT))
            win.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            if (needsIme) {
                win.clearFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            } else {
                win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
            }
        }
    }

    fun showTextInputModal(
        a: KinoAppHost,
        title: String,
        subtitle: String = "",
        fieldLabel: String = "",
        initialValue: String = "",
        placeholder: String = "",
        singleLine: Boolean = true,
        positiveLabel: String = "确认",
        negativeLabel: String = "取消",
        neutralLabel: String? = null,
        onNeutral: (() -> Unit)? = null,
        extraActions: List<Pair<String, () -> Unit>> = emptyList(),
        toggleLabel: String? = null,
        toggleInitialChecked: Boolean = false,
        onConfirmWithToggle: ((String, Boolean) -> Boolean)? = null,
        onConfirm: (String) -> Boolean = { true },
        onCancel: () -> Unit = {},
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-text-input"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            TextInputModalContent(
                title = title,
                subtitle = subtitle,
                fieldLabel = fieldLabel,
                initialValue = initialValue,
                placeholder = placeholder,
                singleLine = singleLine,
                positiveLabel = positiveLabel,
                negativeLabel = negativeLabel,
                neutralLabel = neutralLabel,
                extraActions = extraActions,
                toggleLabel = toggleLabel,
                toggleInitialChecked = toggleInitialChecked,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onNeutral = if (neutralLabel != null && onNeutral != null) {
                    {
                        if (!handled) {
                            handled = true
                            TvDialogFocusCoordinator.safeDismiss(dlg)
                            onNeutral()
                        }
                    }
                } else {
                    null
                },
                onConfirm = { text, checked ->
                    val ok = if (onConfirmWithToggle != null) onConfirmWithToggle(text, checked) else onConfirm(text)
                    if (ok) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                    }
                },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
                },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-text-input")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureWindow(dlg, needsIme = true)
        return dlg
    }

    @Immutable
    data class FormFieldSpec(
        val key: String,
        val label: String,
        val initialValue: String = "",
        val placeholder: String = "",
        val password: Boolean = false,
        val halfWidth: Boolean = false,
    )

    interface FormSubmitHandle {
        fun setLoading(message: String)
        fun setError(message: String)
        fun dismiss()
    }

    fun showMultiFieldFormModal(
        a: KinoAppHost,
        title: String,
        subtitle: String = "",
        fields: List<FormFieldSpec>,
        positiveLabel: String = "确定",
        negativeLabel: String = "取消",
        onSubmit: (values: Map<String, String>, handle: FormSubmitHandle) -> Unit,
        onCancel: () -> Unit = {},
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-multi-field-form"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val submittingState = mutableStateOf(false)
        val statusTextState = mutableStateOf("")
        val statusIsErrorState = mutableStateOf(false)

        val submitHandle = object : FormSubmitHandle {
            override fun setLoading(message: String) {
                submittingState.value = true
                statusTextState.value = message
                statusIsErrorState.value = false
            }

            override fun setError(message: String) {
                submittingState.value = false
                statusTextState.value = message
                statusIsErrorState.value = true
            }

            override fun dismiss() {
                if (!handled) {
                    handled = true
                    TvDialogFocusCoordinator.safeDismiss(dlg)
                }
            }
        }

        val cv = KinoComposeHostBridge.createComposeView(a) {
            MultiFieldFormModalContent(
                title = title,
                subtitle = subtitle,
                fields = fields,
                positiveLabel = positiveLabel,
                negativeLabel = negativeLabel,
                submitting = submittingState.value,
                statusText = statusTextState.value,
                statusIsError = statusIsErrorState.value,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onSubmit = { values -> onSubmit(values, submitHandle) },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
                },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-multi-field-form")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureWindow(dlg, needsIme = true)
        return dlg
    }

    fun showCustomGlowTunerModal(
        a: KinoAppHost,
        initialLeftColor: Int,
        initialRightColor: Int,
        onPreview: (leftColor: Int, rightColor: Int) -> Unit,
        onApply: (leftColor: Int, rightColor: Int) -> Unit,
        onCancel: () -> Unit,
    ): Dialog {
        val ctx = a.asActivity()
        val dlg = TvRemoteDialog(ctx, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-glow-tuner"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var handled = false
        var focusToken: TvDialogFocusCoordinator.Token? = null
        val reducedTransparency = a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)

        val cv = KinoComposeHostBridge.createComposeView(a) {
            CustomGlowTunerContent(
                initialLeftColor = initialLeftColor,
                initialRightColor = initialRightColor,
                reducedTransparency = reducedTransparency,
                onSoundConfirm = { TvFocusSound.onConfirmKey(a) },
                onSoundMove = { TvFocusSound.onComposeFocusMoved(a) },
                onPreview = onPreview,
                onApply = { lc, rc ->
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onApply(lc, rc)
                    }
                },
                onCancel = {
                    if (!handled) {
                        handled = true
                        TvDialogFocusCoordinator.safeDismiss(dlg)
                        onCancel()
                    }
                },
            )
        }

        dlg.setContentView(
            cv,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        KinoComposeHostBridge.bindDialogFocus(a.asActivity(), dlg, cv)
        dlg.setOnDismissListener {
            a.clearActiveAppDialog(dlg)
            focusToken?.restore()
            if (!handled) {
                handled = true
                onCancel()
            }
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "compose-glow-tuner")
        TvDialogFocusCoordinator.safeShow(dlg)
        configureWindow(dlg, needsIme = false)
        return dlg
    }

    @Composable
    private fun TextInputModalContent(
        title: String,
        subtitle: String,
        fieldLabel: String,
        initialValue: String,
        placeholder: String,
        singleLine: Boolean,
        positiveLabel: String,
        negativeLabel: String,
        neutralLabel: String?,
        extraActions: List<Pair<String, () -> Unit>>,
        toggleLabel: String?,
        toggleInitialChecked: Boolean,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onNeutral: (() -> Unit)?,
        onConfirm: (String, Boolean) -> Unit,
        onCancel: () -> Unit,
    ) {
        var text by remember(initialValue) { mutableStateOf(initialValue) }
        var toggleChecked by remember(toggleInitialChecked) { mutableStateOf(toggleInitialChecked) }
        var fieldFocused by remember { mutableStateOf(false) }
        var anyChildFocused by remember { mutableStateOf(false) }
        val fieldRequester = remember { FocusRequester() }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                fieldRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    fieldRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onCancel()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
            Column(
                modifier = Modifier
                    .widthIn(min = 600.dp, max = 760.dp)
                    .heightIn(max = maxModalHeight)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, ModalShape)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = title,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    if (subtitle.isNotBlank()) {
                        BasicText(
                            text = subtitle,
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                            ),
                        )
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (fieldLabel.isNotBlank()) {
                        BasicText(
                            text = fieldLabel,
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = if (singleLine) 46.dp else 88.dp)
                            .clip(FieldShape)
                            .background(if (fieldFocused) KinoComposeTokens.SurfaceChipSelected else KinoComposeTokens.SurfaceChipRest)
                            .border(
                                width = if (fieldFocused) 1.5.dp else 1.dp,
                                color = if (fieldFocused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle,
                                shape = FieldShape,
                            )
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (text.isEmpty() && placeholder.isNotEmpty()) {
                            BasicText(
                                text = placeholder,
                                style = TextStyle(
                                    color = KinoComposeTokens.TextWhite70,
                                    fontSize = 13.5.sp,
                                ),
                            )
                        }
                        BasicTextField(
                            value = text,
                            onValueChange = { text = it },
                            singleLine = singleLine,
                            cursorBrush = SolidColor(KinoComposeTokens.CinemaGold),
                            textStyle = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 14.sp,
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(fieldRequester)
                                .onFocusChanged { fieldFocused = it.isFocused },
                        )
                    }
                }

                if (!toggleLabel.isNullOrBlank()) {
                    var toggleFocused by remember { mutableStateOf(false) }
                    val tBg = if (toggleFocused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow
                    val tBorder = if (toggleFocused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle
                    val tInk = if (toggleFocused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RowShape)
                            .background(tBg)
                            .border(if (toggleFocused) 1.5.dp else 1.dp, tBorder, RowShape)
                            .onFocusChanged { toggleFocused = it.isFocused }
                            .tvConfirmKey {
                                onSoundConfirm()
                                toggleChecked = !toggleChecked
                            }
                            .focusable()
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    onSoundConfirm()
                                    toggleChecked = !toggleChecked
                                },
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = if (toggleChecked) "✓" else "○",
                            style = TextStyle(
                                color = if (toggleFocused) KinoComposeTokens.TextOnFocus else if (toggleChecked) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        BasicText(
                            text = toggleLabel,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                color = tInk,
                                fontSize = 12.5.sp,
                                fontWeight = if (toggleFocused) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                        )
                    }
                }

                if (extraActions.isNotEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (pair in extraActions) {
                            InputActionRow(
                                label = pair.first,
                                onClick = {
                                    onSoundConfirm()
                                    pair.second()
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (neutralLabel != null && onNeutral != null) {
                            InputPillButton(
                                label = neutralLabel,
                                accent = false,
                                onClick = {
                                    onSoundConfirm()
                                    onNeutral()
                                },
                            )
                        }
                        InputPillButton(
                            label = negativeLabel,
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                        InputPillButton(
                            label = positiveLabel,
                            accent = true,
                            onClick = {
                                onSoundConfirm()
                                onConfirm(text.trim(), toggleChecked)
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun CustomGlowTunerContent(
        initialLeftColor: Int,
        initialRightColor: Int,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onSoundMove: () -> Unit,
        onPreview: (Int, Int) -> Unit,
        onApply: (Int, Int) -> Unit,
        onCancel: () -> Unit,
    ) {
        val initLeftHsv = remember(initialLeftColor) {
            FloatArray(3).also {
                AndroidColor.colorToHSV(initialLeftColor, it)
                if (it[1] < 0.15f) it[1] = 0.55f
                if (it[2] < 0.25f) it[2] = 0.48f
            }
        }
        val initRightHsv = remember(initialRightColor) {
            FloatArray(3).also {
                AndroidColor.colorToHSV(initialRightColor, it)
                if (it[1] < 0.15f) it[1] = 0.55f
                if (it[2] < 0.25f) it[2] = 0.48f
            }
        }

        var leftHue by remember { mutableFloatStateOf(initLeftHsv[0]) }
        var leftSat by remember { mutableFloatStateOf(initLeftHsv[1]) }
        val leftVal = remember { initLeftHsv[2] }

        var rightHue by remember { mutableFloatStateOf(initRightHsv[0]) }
        var rightSat by remember { mutableFloatStateOf(initRightHsv[1]) }
        val rightVal = remember { initRightHsv[2] }

        val leftRgb = AndroidColor.HSVToColor(floatArrayOf(leftHue, leftSat, leftVal))
        val rightRgb = AndroidColor.HSVToColor(floatArrayOf(rightHue, rightSat, rightVal))

        LaunchedEffect(leftRgb, rightRgb) {
            onPreview(leftRgb, rightRgb)
        }

        val firstRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused

        LaunchedEffect(isWindowFocused) {
            if (isWindowFocused) {
                firstRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface
        val previewBrush = remember(leftRgb, rightRgb) {
            Brush.horizontalGradient(listOf(Color(leftRgb), Color(rightRgb)))
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    firstRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onCancel()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
            Column(
                modifier = Modifier
                    .widthIn(min = 620.dp, max = 760.dp)
                    .heightIn(max = maxModalHeight)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, ModalShape)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    BasicText(
                        text = "自定义柔光双色",
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    BasicText(
                        text = "聚焦任一滑行后直接按 ← / → 方向键实时微调背景柔光配色",
                        style = TextStyle(
                            color = KinoComposeTokens.TextSecondary,
                            fontSize = 12.5.sp,
                        ),
                    )
                }

                // Live dual-color gradient preview
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .clip(CardShape)
                        .background(previewBrush)
                        .border(1.dp, KinoComposeTokens.BorderElevated, CardShape),
                )

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlowStepperRow(
                        label = "左侧主色 · 色相",
                        valueText = "${leftHue.roundToInt()}°",
                        focusRequester = firstRequester,
                        onStep = { delta ->
                            onSoundMove()
                            leftHue = ((leftHue + delta * 15f) % 360f + 360f) % 360f
                        },
                    )
                    GlowStepperRow(
                        label = "左侧主色 · 饱和度",
                        valueText = "${(leftSat * 100f).roundToInt()}%",
                        onStep = { delta ->
                            onSoundMove()
                            leftSat = (leftSat + delta * 0.10f).coerceIn(0.10f, 1.0f)
                        },
                    )
                    GlowStepperRow(
                        label = "右侧辅色 · 色相",
                        valueText = "${rightHue.roundToInt()}°",
                        onStep = { delta ->
                            onSoundMove()
                            rightHue = ((rightHue + delta * 15f) % 360f + 360f) % 360f
                        },
                    )
                    GlowStepperRow(
                        label = "右侧辅色 · 饱和度",
                        valueText = "${(rightSat * 100f).roundToInt()}%",
                        onStep = { delta ->
                            onSoundMove()
                            rightSat = (rightSat + delta * 0.10f).coerceIn(0.10f, 1.0f)
                        },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        InputPillButton(
                            label = "取消",
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                        InputPillButton(
                            label = "应用此柔光配色",
                            accent = true,
                            onClick = {
                                onSoundConfirm()
                                onApply(leftRgb and 0xFFFFFF, rightRgb and 0xFFFFFF)
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun GlowStepperRow(
        label: String,
        valueText: String,
        focusRequester: FocusRequester? = null,
        onStep: (Int) -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
                .clip(RowShape)
                .background(if (focused) KinoComposeTokens.SurfaceChipSelected else KinoComposeTokens.GlassLow)
                .border(
                    width = if (focused) 1.5.dp else 1.dp,
                    color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.StrokeHairline,
                    shape = RowShape,
                )
                .onFocusChanged { focused = it.isFocused }
                .onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            onStep(-1)
                            true
                        }
                        Key.DirectionRight -> {
                            onStep(1)
                            true
                        }
                        else -> false
                    }
                }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                ) {
                    onStep(1)
                }
                .focusable()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = label,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Normal,
                ),
            )
            BasicText(
                text = "‹  $valueText  ›",
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.CinemaGold else KinoComposeTokens.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }

    @Composable
    private fun MultiFieldFormModalContent(
        title: String,
        subtitle: String,
        fields: List<FormFieldSpec>,
        positiveLabel: String,
        negativeLabel: String,
        submitting: Boolean,
        statusText: String,
        statusIsError: Boolean,
        reducedTransparency: Boolean,
        onSoundConfirm: () -> Unit,
        onSubmit: (Map<String, String>) -> Unit,
        onCancel: () -> Unit,
    ) {
        val values = remember(fields) {
            mutableStateMapOf<String, String>().apply {
                for (f in fields) put(f.key, f.initialValue)
            }
        }
        val rows = remember(fields) {
            val grouped = ArrayList<List<FormFieldSpec>>()
            var i = 0
            while (i < fields.size) {
                val cur = fields[i]
                if (cur.halfWidth && i + 1 < fields.size && fields[i + 1].halfWidth) {
                    grouped.add(listOf(cur, fields[i + 1]))
                    i += 2
                } else {
                    grouped.add(listOf(cur))
                    i += 1
                }
            }
            grouped
        }
        var anyChildFocused by remember { mutableStateOf(false) }
        val firstFieldRequester = remember { FocusRequester() }
        val isWindowFocused = LocalWindowInfo.current.isWindowFocused
        val hasTwoCol = remember(rows) { rows.any { it.size > 1 } }

        LaunchedEffect(isWindowFocused, fields.size) {
            if (isWindowFocused && fields.isNotEmpty()) {
                firstFieldRequester.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
            }
        }

        val surfaceBg = if (reducedTransparency) KinoComposeTokens.ContentSurfaceRest else KinoComposeTokens.OverlayPanelSurface

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim)
                .padding(horizontal = 36.dp, vertical = 24.dp)
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    if (fields.isNotEmpty()) firstFieldRequester.requestFocus()
                }
                .onPreviewKeyEvent { ev ->
                    if (ev.type == KeyEventType.KeyUp && (ev.key == Key.Back || ev.key == Key.Escape)) {
                        onCancel()
                        true
                    } else {
                        false
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            val maxModalHeight = (LocalConfiguration.current.screenHeightDp * 0.88f).coerceAtLeast(320f).dp
            Column(
                modifier = Modifier
                    .widthIn(min = if (hasTwoCol) 680.dp else 600.dp, max = if (hasTwoCol) 820.dp else 760.dp)
                    .heightIn(max = maxModalHeight)
                    .clip(ModalShape)
                    .background(surfaceBg)
                    .border(1.dp, KinoComposeTokens.BorderElevated, ModalShape)
                    .padding(horizontal = 26.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BasicText(
                        text = title,
                        style = TextStyle(
                            color = KinoComposeTokens.TextPrimary,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                    if (subtitle.isNotBlank()) {
                        BasicText(
                            text = subtitle,
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                            ),
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .focusRestorer(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(
                        items = rows,
                        key = { _, row -> row.joinToString("|") { it.key } },
                        contentType = { _, row -> if (row.size > 1) "pair-field-row" else "single-field-row" },
                    ) { rowIndex, rowFields ->
                        if (rowFields.size == 2) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                FormFieldBox(
                                    spec = rowFields[0],
                                    value = values[rowFields[0].key] ?: "",
                                    onValueChange = { values[rowFields[0].key] = it },
                                    modifier = Modifier.weight(1f),
                                    focusRequester = if (rowIndex == 0) firstFieldRequester else null,
                                )
                                FormFieldBox(
                                    spec = rowFields[1],
                                    value = values[rowFields[1].key] ?: "",
                                    onValueChange = { values[rowFields[1].key] = it },
                                    modifier = Modifier.weight(1f),
                                    focusRequester = null,
                                )
                            }
                        } else {
                            val spec = rowFields[0]
                            FormFieldBox(
                                spec = spec,
                                value = values[spec.key] ?: "",
                                onValueChange = { values[spec.key] = it },
                                modifier = Modifier.fillMaxWidth(),
                                focusRequester = if (rowIndex == 0) firstFieldRequester else null,
                            )
                        }
                    }
                }

                if (statusText.isNotBlank()) {
                    val statusColor = if (statusIsError) KinoComposeTokens.StatusDangerRed else Color(0xFF7AC0FF)
                    BasicText(
                        text = statusText,
                        style = TextStyle(
                            color = statusColor,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        InputPillButton(
                            label = negativeLabel,
                            accent = false,
                            onClick = {
                                onSoundConfirm()
                                onCancel()
                            },
                        )
                        InputPillButton(
                            label = if (submitting) "处理中…" else positiveLabel,
                            accent = true,
                            enabled = !submitting,
                            onClick = {
                                if (!submitting) {
                                    onSoundConfirm()
                                    val snapshot = LinkedHashMap<String, String>(fields.size)
                                    for (f in fields) {
                                        snapshot[f.key] = values[f.key] ?: ""
                                    }
                                    onSubmit(snapshot)
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    @Composable
    private fun FormFieldBox(
        spec: FormFieldSpec,
        value: String,
        onValueChange: (String) -> Unit,
        modifier: Modifier = Modifier,
        focusRequester: FocusRequester? = null,
    ) {
        var focused by remember { mutableStateOf(false) }
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (spec.label.isNotBlank()) {
                BasicText(
                    text = spec.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = KinoComposeTokens.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clip(FieldShape)
                    .background(if (focused) KinoComposeTokens.SurfaceChipSelected else KinoComposeTokens.SurfaceChipRest)
                    .border(
                        width = if (focused) 1.5.dp else 1.dp,
                        color = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle,
                        shape = FieldShape,
                    )
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty() && spec.placeholder.isNotEmpty()) {
                    BasicText(
                        text = spec.placeholder,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            color = KinoComposeTokens.TextWhite70,
                            fontSize = 13.sp,
                        ),
                    )
                }
                val tfMod = if (focusRequester != null) {
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged { focused = it.isFocused }
                } else {
                    Modifier
                        .fillMaxWidth()
                        .onFocusChanged { focused = it.isFocused }
                }
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    singleLine = true,
                    visualTransformation = if (spec.password) PasswordVisualTransformation() else VisualTransformation.None,
                    cursorBrush = SolidColor(KinoComposeTokens.CinemaGold),
                    textStyle = TextStyle(
                        color = KinoComposeTokens.TextPrimary,
                        fontSize = 13.5.sp,
                    ),
                    modifier = tfMod,
                )
            }
        }
    }

    @Composable
    private fun InputActionRow(
        label: String,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val bg = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.GlassLow
        val border = if (focused) KinoComposeTokens.FocusRimWhite else KinoComposeTokens.BorderSubtle
        val textColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(bg)
                .border(if (focused) 1.5.dp else 1.dp, border, RowShape)
                .onFocusChanged { focused = it.isFocused }
                .tvConfirmKey(onClick = onClick)
                .focusable()
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .focusable()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = textColor,
                    fontSize = 13.sp,
                    fontWeight = if (focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
            )
            BasicText(
                text = "›",
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
    }

    @Composable
    private fun InputPillButton(
        label: String,
        accent: Boolean,
        enabled: Boolean = true,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val bg = when {
            !enabled -> KinoComposeTokens.GlassLow
            focused && accent -> KinoComposeTokens.StatusEmeraldSoft
            focused -> KinoComposeTokens.BorderBright
            accent -> KinoComposeTokens.StatusEmeraldSurface
            else -> KinoComposeTokens.GlassLow
        }
        val border = when {
            !enabled -> KinoComposeTokens.BorderSubtle
            focused -> KinoComposeTokens.FocusRimWhite
            accent -> KinoComposeTokens.StatusEmerald
            else -> KinoComposeTokens.BorderSubtle
        }
        val textColor = if (enabled) KinoComposeTokens.TextPrimary else KinoComposeTokens.TextSecondary
        Box(
            modifier = Modifier
                .clip(PillShape)
                .background(bg)
                .border(if (focused && enabled) 1.5.dp else 1.dp, border, PillShape)
                .onFocusChanged { focused = it.isFocused }
                .tvConfirmKey(enabled = enabled, onClick = onClick)
                .focusable(enabled = enabled)
                .clickable(
                    enabled = enabled,
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onClick,
                )
                .focusable(enabled = enabled)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = textColor,
                    fontSize = 13.sp,
                    fontWeight = if (focused || accent) FontWeight.SemiBold else FontWeight.Medium,
                ),
            )
        }
    }
}
