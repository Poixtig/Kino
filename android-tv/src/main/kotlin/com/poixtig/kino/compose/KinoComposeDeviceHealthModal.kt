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
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.poixtig.kino.core.KinoAppHost
import com.poixtig.kino.TvDialogFocusCoordinator
import com.poixtig.kino.TvFocusSound
import com.poixtig.kino.TvRemoteDialog
import com.poixtig.kino.KinoDeviceProfiler
import com.poixtig.kino.KinoSmartAdvisor
import com.poixtig.kino.Prefs
import java.util.Locale

/**
 * Pure-Compose Hardware Health & Smart Tuning Recommendation Center for Android TV.
 * Displays detected SoC/RAM/GPU/Codec/HDR capabilities, plugin/source fit recommendations,
 * a live diff against current preferences, and a one-click apply action.
 */
internal object KinoComposeDeviceHealthModal {

    private val ModalShape = RoundedCornerShape(KinoComposeTokens.RadiusModal)
    private val PanelShape = RoundedCornerShape(KinoComposeTokens.RadiusCard)
    private val RowShape = RoundedCornerShape(KinoComposeTokens.RadiusControl)
    private val PillShape = RoundedCornerShape(KinoComposeTokens.RadiusPill)


    @JvmStatic
    fun show(a: KinoAppHost, onApplied: () -> Unit = {}): Dialog {
        val profileState = mutableStateOf(KinoDeviceProfiler.probeCached())
        val refreshVersionState = mutableIntStateOf(0)
        val probingState = mutableStateOf(profileState.value == null)

        fun triggerProbe(force: Boolean) {
            probingState.value = true
            KinoDeviceProfiler.probeAsync(a, forceRefresh = force) { probed ->
                profileState.value = probed
                probingState.value = false
                refreshVersionState.intValue += 1
            }
        }

        if (profileState.value == null) {
            triggerProbe(false)
        }

        val dlg = TvRemoteDialog(a.asActivity(), android.R.style.Theme_Translucent_NoTitleBar_Fullscreen).apply {
            diagName = "compose-device-health"
        }
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dlg.setCancelable(true)
        dlg.setCanceledOnTouchOutside(true)

        var focusToken: TvDialogFocusCoordinator.Token? = null
        val cv = KinoComposeHostBridge.createComposeView(a) {
            val profile = profileState.value
            val probing = probingState.value
            val refreshVersion = refreshVersionState.intValue

            val preset = remember(profile) {
                profile?.let { KinoSmartAdvisor.buildPreset(it) }
            }
            val diffs = remember(preset, refreshVersion) {
                if (preset == null) emptyList() else KinoSmartAdvisor.computeDiffs(a.hostPrefs, preset)
            }
            val reducedTransparency = remember(refreshVersion) {
                a.hostPrefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
            }

            DeviceHealthModalContent(
                profile = profile,
                reducedTransparency = reducedTransparency,
                preset = preset,
                diffs = diffs,
                probing = probing,
                onApplyRecommended = {
                    val activePreset = preset ?: return@DeviceHealthModalContent
                    TvFocusSound.onConfirmKey(a)
                    val changed = KinoSmartAdvisor.applyPreset(a.hostPrefs, activePreset)
                    refreshVersionState.intValue += 1
                    val msg = if (changed > 0) {
                        "已应用 $changed 项硬件推荐配置（${activePreset.tierTitle}）"
                    } else {
                        "当前配置已与「${activePreset.tierTitle}」完全一致"
                    }
                    a.showToast(msg)
                    onApplied()
                },
                onApplySingle = { diff ->
                    val activePreset = preset ?: return@DeviceHealthModalContent
                    TvFocusSound.onConfirmKey(a)
                    if (diff.isDifferent && KinoSmartAdvisor.applySingleSetting(a.hostPrefs, activePreset, diff.prefKey)) {
                        refreshVersionState.intValue += 1
                        a.showToast("已优化「${diff.label}」→ ${diff.recommendedLabel}")
                        onApplied()
                    }
                },
                onReprobe = {
                    TvFocusSound.onConfirmKey(a)
                    triggerProbe(true)
                    a.showToast("正在重新检测硬件与解码能力…")
                },
                onDismiss = {
                    TvFocusSound.onConfirmKey(a)
                    TvDialogFocusCoordinator.safeDismiss(dlg)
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
        }
        a.setActiveAppDialog(dlg)
        focusToken = TvDialogFocusCoordinator.captureAndRegister(a, dlg, null, "device-health-compose")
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
            win.decorView.post {
                cv.isFocusable = true
                cv.isFocusableInTouchMode = false
                cv.requestFocus()
            }
        }
        return dlg
    }

    @Composable
    private fun DeviceHealthModalContent(
        profile: KinoDeviceProfiler.DeviceProfile?,
        reducedTransparency: Boolean,
        preset: KinoSmartAdvisor.RecommendedPreset?,
        diffs: List<KinoSmartAdvisor.SettingDiffItem>,
        probing: Boolean,
        onApplyRecommended: () -> Unit,
        onApplySingle: (KinoSmartAdvisor.SettingDiffItem) -> Unit,
        onReprobe: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        val applyRequester = remember { FocusRequester() }
        val closeRequester = remember { FocusRequester() }
        var anyChildFocused by remember { mutableStateOf(false) }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        val pendingCount = remember(diffs) { diffs.count { it.isDifferent } }

        LaunchedEffect(windowFocused, profile != null) {
            if (!windowFocused || anyChildFocused) return@LaunchedEffect
            val target = if (profile != null) applyRequester else closeRequester
            target.requestFocusFrameSynced(maxFrames = 6, isFocused = { anyChildFocused })
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(KinoComposeTokens.LiquidGlassScrim.copy(alpha = 0.84f))
                .onFocusChanged { anyChildFocused = it.hasFocus }
                .kinoModalFocusRecovery(isAnyChildFocused = { anyChildFocused }) {
                    runCatching {
                        if (profile != null) applyRequester.requestFocus() else closeRequester.requestFocus()
                    }
                }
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
            Column(
                modifier = Modifier
                    .fillMaxWidth(0.90f)
                    .fillMaxHeight(0.86f)
                    .clip(ModalShape)
                    .let { mod ->
                        if (reducedTransparency) mod.background(KinoComposeTokens.BgElevated, ModalShape)
                        else mod.background(KinoComposeTokens.LiquidGlassPanelBrush, ModalShape)
                    }
                    .border(1.dp, KinoComposeTokens.StrokeSpecular, ModalShape)
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        BasicText(
                            text = "设备体检与智能配置推荐",
                            style = KinoComposeTokens.ScreenTitleStyle,
                        )
                        BasicText(
                            text = profile?.summaryLine ?: "正在检测本机硬件规格、解码器与存储余量…",
                            style = TextStyle(
                                color = KinoComposeTokens.TextSecondary,
                                fontSize = 13.5.sp,
                                fontFeatureSettings = "tnum",
                            ),
                        )
                    }
                    if (profile != null) {
                        val tierColor = when (profile.tier) {
                            KinoDeviceProfiler.PerformanceTier.FLAGSHIP -> KinoComposeTokens.StatusEmerald
                            KinoDeviceProfiler.PerformanceTier.BALANCED -> KinoComposeTokens.CinemaGold
                            KinoDeviceProfiler.PerformanceTier.LITE -> KinoComposeTokens.StatusInfoBlue
                        }
                        Box(
                            modifier = Modifier
                                .clip(PillShape)
                                .background(tierColor.copy(alpha = 0.18f), PillShape)
                                .border(1.dp, tierColor.copy(alpha = 0.6f), PillShape)
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                        ) {
                            BasicText(
                                text = profile.tierLabel,
                                style = TextStyle(
                                    color = tierColor,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                        }
                    }
                }

                // Body: Left Hardware & Plugin Advice | Right Recommended Preset Diff
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    // Left column: Hardware capabilities + Extension/Plugin Fit
                    Column(
                        modifier = Modifier
                            .weight(0.47f)
                            .fillMaxHeight()
                            .clip(PanelShape)
                            .background(KinoComposeTokens.ContentSurfaceRest, PanelShape)
                            .border(1.dp, KinoComposeTokens.ContentSeparator, PanelShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        BasicText(
                            text = "硬件与解码",
                            style = TextStyle(
                                color = KinoComposeTokens.TextPrimary,
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        )
                        if (profile == null) {
                            Box(
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                BasicText(
                                    text = "正在扫描解码器与内存上限…",
                                    style = TextStyle(color = KinoComposeTokens.TextMuted, fontSize = 13.5.sp),
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                contentPadding = PaddingValues(bottom = 6.dp),
                            ) {
                                item(key = "hw-specs", contentType = "hw-specs") {
                                    HardwareSpecsBlock(profile)
                                }
                                item(key = "codec-badges", contentType = "codec-badges") {
                                    CodecCapabilitiesRow(profile)
                                }
                                item(key = "plugin-fit-header", contentType = "section-header") {
                                    BasicText(
                                        text = "片源与插件适配",
                                        modifier = Modifier.padding(top = 4.dp),
                                        style = TextStyle(
                                            color = KinoComposeTokens.TextPrimary,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.Bold,
                                        ),
                                    )
                                }
                                items(
                                    items = preset?.pluginAdvice.orEmpty(),
                                    key = { it.category },
                                    contentType = { "plugin-advice" },
                                ) { item ->
                                    PluginAdviceCard(item)
                                }
                            }
                        }
                    }

                    // Right column: Recommended Tuning Diff
                    Column(
                        modifier = Modifier
                            .weight(0.53f)
                            .fillMaxHeight()
                            .clip(PanelShape)
                            .background(KinoComposeTokens.ContentSurfaceRest, PanelShape)
                            .border(1.dp, KinoComposeTokens.ContentSeparator, PanelShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            BasicText(
                                text = "推荐参数对比",
                                style = TextStyle(
                                    color = KinoComposeTokens.TextPrimary,
                                    fontSize = 16.5.sp,
                                    fontWeight = FontWeight.Bold,
                                ),
                            )
                            BasicText(
                                text = if (pendingCount > 0) "$pendingCount 项可优化" else "全部已达最优",
                                style = TextStyle(
                                    color = if (pendingCount > 0) KinoComposeTokens.CinemaGold else KinoComposeTokens.StatusEmerald,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                        if (preset != null) {
                            BasicText(
                                text = preset.tierSummary,
                                style = TextStyle(
                                    color = KinoComposeTokens.TextSecondary,
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                ),
                            )
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth().focusRestorer(),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            contentPadding = PaddingValues(vertical = 2.dp),
                        ) {
                            items(
                                items = diffs,
                                key = { it.prefKey },
                                contentType = { "setting-diff" },
                            ) { diff ->
                                SettingDiffRow(diff = diff, onClick = { onApplySingle(diff) })
                            }
                        }
                    }
                }

                // Footer Actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ModalActionButton(
                        label = when {
                            probing -> "检测中…"
                            pendingCount > 0 -> "应用推荐配置 ($pendingCount 项)"
                            else -> "已达最优 · 重新应用"
                        },
                        primary = true,
                        enabled = !probing && preset != null,
                        focusRequester = applyRequester,
                        modifier = Modifier.weight(1.4f),
                        onClick = onApplyRecommended,
                    )
                    ModalActionButton(
                        label = "重新体检",
                        primary = false,
                        enabled = !probing,
                        modifier = Modifier.weight(0.6f),
                        onClick = onReprobe,
                    )
                    ModalActionButton(
                        label = "返回",
                        primary = false,
                        enabled = true,
                        focusRequester = closeRequester,
                        modifier = Modifier.weight(0.5f),
                        onClick = onDismiss,
                    )
                }
            }
        }
    }

    @Composable
    private fun HardwareSpecsBlock(profile: KinoDeviceProfiler.DeviceProfile) {
        val ramText = String.format(
            Locale.ROOT,
            "%s（内核 %.1f GB · 堆 %d MB）",
            profile.nominalRamLabel,
            profile.totalRamMb / 1024.0,
            profile.dalvikHeapMb,
        )
        val gpuText = if (profile.weakGpu) "轻量 GPU（自动降低玻璃开销）" else "常规 GPU 渲染"
        val cacheText = if (profile.cacheFreeMb >= 1024) {
            String.format(Locale.ROOT, "%.1f GB 可用", profile.cacheFreeMb / 1024.0)
        } else {
            "${profile.cacheFreeMb} MB 可用"
        }
        val displayLine = buildString {
            if (profile.displaySpec.isNotEmpty()) append(profile.displaySpec)
            if (profile.displayHdrTypes.isNotEmpty()) {
                if (isNotEmpty()) append(" · ")
                append(profile.displayHdrTypes.joinToString("/"))
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(KinoComposeTokens.ContentSurfaceElevated, RowShape)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            SpecLine("架构与核心", "${profile.abiLabel} · ${profile.cpuCores} 核 · Android ${profile.androidRelease}")
            SpecLine("内存与堆上限", ramText)
            SpecLine("图形与缓存", "$gpuText · 缓存余量 $cacheText")
            if (displayLine.isNotEmpty()) {
                SpecLine("屏幕与 HDR", displayLine)
            }
        }
    }

    @Composable
    private fun SpecLine(label: String, value: String) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(
                text = label,
                style = TextStyle(
                    color = KinoComposeTokens.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                ),
            )
            BasicText(
                text = value,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = KinoComposeTokens.TextPrimary,
                    fontSize = 12.5.sp,
                    fontFeatureSettings = "tnum",
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }

    @Composable
    private fun CodecCapabilitiesRow(profile: KinoDeviceProfiler.DeviceProfile) {
        val badges = remember(profile) {
            val out = ArrayList<Pair<String, Boolean>>(6)
            val hevcLabel = when {
                profile.hwHevc4k60 && profile.hwHevc10Bit -> "HEVC 4K60"
                profile.hwHevc4k && profile.hwHevc10Bit -> "HEVC 4K"
                profile.hwHevc10Bit -> "HEVC 10-bit"
                else -> "HEVC"
            }
            val audioLabel = when {
                profile.audioAtmos || profile.audioTrueHd -> "全景声/TrueHD"
                profile.audioDts && (profile.hwAc3 || profile.hwEac3) -> "杜比/DTS"
                else -> "AC3/EAC3"
            }
            out.add(hevcLabel to profile.hwHevc)
            out.add((if (profile.hwAv14k) "AV1 4K" else "AV1") to profile.hwAv1)
            out.add("VP9" to profile.hwVp9)
            out.add("杜比视界" to (profile.hwDolbyVision || profile.displayHdrTypes.contains("Dolby Vision")))
            out.add(audioLabel to (profile.hwAc3 || profile.hwEac3 || profile.audioDts || profile.audioTrueHd))
            if (profile.displayHdrTypes.isNotEmpty() || profile.displayIs4k) {
                val screenLabel = when {
                    profile.displayIs4k && profile.displayHdrTypes.isNotEmpty() -> "4K HDR屏"
                    profile.displayIs4k -> "4K屏"
                    else -> "HDR屏"
                }
                out.add(screenLabel to true)
            }
            out
        }
        val rows = remember(badges) { badges.chunked(3) }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (badgeRow in rows) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for ((label, supported) in badgeRow) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(PillShape)
                                .background(if (supported) KinoComposeTokens.StatusEmeraldSurface else KinoComposeTokens.GlassLow, PillShape)
                                .border(
                                    1.dp,
                                    if (supported) KinoComposeTokens.StatusEmerald.copy(alpha = 0.5f) else KinoComposeTokens.StrokeHairline,
                                    PillShape,
                                )
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            BasicText(
                                text = if (supported) "$label ✓" else label,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = TextStyle(
                                    color = if (supported) KinoComposeTokens.StatusEmerald else KinoComposeTokens.TextMuted,
                                    fontSize = 12.sp,
                                    fontWeight = if (supported) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun PluginAdviceCard(item: KinoSmartAdvisor.PluginAdviceItem) {
        var focused by remember { mutableStateOf(false) }
        val badgeColor = when (item.level) {
            KinoSmartAdvisor.AdviceLevel.RECOMMENDED -> KinoComposeTokens.StatusEmerald
            KinoSmartAdvisor.AdviceLevel.CAUTION -> KinoComposeTokens.CinemaGold
            KinoSmartAdvisor.AdviceLevel.NEUTRAL -> KinoComposeTokens.StatusInfoBlue
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.ContentSurfaceElevated, RowShape)
                .let { mod -> if (focused) mod.border(2.dp, KinoComposeTokens.FocusRimWhite, RowShape) else mod }
                .onFocusChanged { focused = it.hasFocus }
                .focusable()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText(
                    text = item.category,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    modifier = Modifier.weight(1f),
                )
                BasicText(
                    text = item.badge,
                    maxLines = 1,
                    style = TextStyle(
                        color = if (focused) KinoComposeTokens.TextOnFocus else badgeColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
            BasicText(
                text = item.detail,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = if (focused) KinoComposeTokens.TextOnFocus.copy(alpha = 0.78f) else KinoComposeTokens.TextSecondary,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                ),
            )
        }
    }

    @Composable
    private fun SettingDiffRow(
        diff: KinoSmartAdvisor.SettingDiffItem,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val interactionSource = remember { MutableInteractionSource() }
        val bgColor = if (focused) KinoComposeTokens.FocusFillPearl else KinoComposeTokens.ContentSurfaceElevated
        val labelColor = if (focused) KinoComposeTokens.TextOnFocus else KinoComposeTokens.TextPrimary
        val valueColor = when {
            focused -> KinoComposeTokens.TextOnFocus
            diff.isDifferent -> KinoComposeTokens.CinemaGold
            else -> KinoComposeTokens.StatusEmerald
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RowShape)
                .background(bgColor, RowShape)
                .let { mod -> if (focused) mod.border(2.dp, KinoComposeTokens.FocusRimWhite, RowShape) else mod }
                .onFocusChanged { focused = it.hasFocus }
                .tvConfirmKey(enabled = true, onClick = onClick)
                .focusable(interactionSource = interactionSource)
                .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                text = diff.label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = labelColor,
                    fontSize = 13.sp,
                    fontWeight = if (focused) FontWeight.Bold else FontWeight.Medium,
                ),
                modifier = Modifier.weight(1f),
            )
            BasicText(
                text = if (diff.isDifferent) "${diff.currentLabel} → ${diff.recommendedLabel}" else "${diff.recommendedLabel} ✓",
                maxLines = 1,
                style = TextStyle(
                    color = valueColor,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
            )
        }
    }

    @Composable
    private fun ModalActionButton(
        label: String,
        primary: Boolean,
        enabled: Boolean,
        modifier: Modifier = Modifier,
        focusRequester: FocusRequester? = null,
        onClick: () -> Unit,
    ) {
        var focused by remember { mutableStateOf(false) }
        val interactionSource = remember { MutableInteractionSource() }
        val bg = when {
            focused -> KinoComposeTokens.FocusFillPearl
            primary -> KinoComposeTokens.LiquidGlassButtonPrimary
            else -> KinoComposeTokens.LiquidGlassButtonRest
        }
        val stroke = when {
            focused -> KinoComposeTokens.FocusRimWhite
            primary -> KinoComposeTokens.StrokeSpecular
            else -> KinoComposeTokens.StrokeHairline
        }
        Box(
            modifier = modifier
                .clip(RowShape)
                .background(bg, RowShape)
                .border(if (focused) 2.dp else 1.dp, stroke, RowShape)
                .let { if (focusRequester != null) it.focusRequester(focusRequester) else it }
                .onFocusChanged { focused = it.hasFocus }
                .tvConfirmKey(enabled = enabled, onClick = onClick)
                .focusable(enabled = enabled, interactionSource = interactionSource)
                .clickable(enabled = enabled, interactionSource = interactionSource, indication = null, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = label,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    color = when {
                        focused -> KinoComposeTokens.TextOnFocus
                        !enabled -> KinoComposeTokens.TextMuted
                        else -> KinoComposeTokens.TextPrimary
                    },
                    fontSize = 14.sp,
                    fontWeight = if (focused || primary) FontWeight.Bold else FontWeight.SemiBold,
                ),
            )
        }
    }
}
