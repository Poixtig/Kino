// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.SharedPreferences
import androidx.compose.runtime.Immutable
import java.util.Locale

/**
 * Hardware-aware tuning & plugin/source compatibility advisor for Kino Android TV.
 * Maps a probed [KinoDeviceProfiler.DeviceProfile] to concrete playback/cache/UI/runtime presets,
 * diffs them against current [SharedPreferences], applies them atomically, and classifies source
 * compatibility for [com.poixtig.kino.compose.KinoComposeSourcePickerModal].
 */
internal object KinoSmartAdvisor {

    enum class AdviceLevel {
        RECOMMENDED,
        NEUTRAL,
        CAUTION,
    }

    @Immutable
    data class PluginAdviceItem(
        val category: String,
        val badge: String,
        val detail: String,
        val level: AdviceLevel,
    )

    @Immutable
    data class RecommendedPreset(
        val tier: KinoDeviceProfiler.PerformanceTier,
        val tierTitle: String,
        val tierSummary: String,
        val decoderMode: Int,
        val bufferSeconds: Int,
        val mediaCacheMb: Int,
        val netdiskTransportMode: Int,
        val searchThreads: Int,
        val tvGlassTier: Int,
        val reducedTransparency: Boolean,
        val playerPrewarm: Boolean,
        val isoDvP7ToP81: Boolean,
        val preferAac: Boolean,
        val nativePythonEnabled: Boolean,
        val pluginAdvice: List<PluginAdviceItem>,
    )

    @Immutable
    data class SettingDiffItem(
        val prefKey: String,
        val label: String,
        val currentLabel: String,
        val recommendedLabel: String,
        val isDifferent: Boolean,
    )

    enum class SourceCompatLevel {
        RECOMMENDED,
        HEAVY,
    }

    @Immutable
    data class SourceCompatBadge(
        val label: String,
        val level: SourceCompatLevel,
    )

    @JvmStatic
    fun buildPreset(profile: KinoDeviceProfiler.DeviceProfile): RecommendedPreset {
        val hasDvSupport = profile.hwDolbyVision ||
            profile.displayHdrTypes.any { it.equals("Dolby Vision", ignoreCase = true) }
        val preferAac = !profile.hwAc3 && !profile.hwEac3

        val decoderMode: Int
        val bufferSeconds: Int
        val mediaCacheMb: Int
        val netdiskTransportMode: Int
        val searchThreads: Int
        val tvGlassTier: Int
        val reducedTransparency: Boolean
        val playerPrewarm: Boolean
        val isoDvP7ToP81: Boolean
        val nativePythonEnabled: Boolean
        val tierSummary: String

        when (profile.tier) {
            KinoDeviceProfiler.PerformanceTier.FLAGSHIP -> {
                decoderMode = 0 // 自动（硬解优先 + 异常自动回退软解）
                bufferSeconds = if (profile.nominalRamGb >= 4.0f) 100 else 50
                mediaCacheMb = if (profile.cacheFreeMb >= 2048) 512 else 256
                netdiskTransportMode = 2 // 冲刺（8 通道）
                searchThreads = 8
                tvGlassTier = TvGlassTier.PREF_AUTO
                reducedTransparency = false
                playerPrewarm = true
                isoDvP7ToP81 = hasDvSupport
                nativePythonEnabled = true
                tierSummary = "高配硬件环境：适合开启 4K HDR / 蓝光原盘、高并发多源搜索与冲刺网盘传输。"
            }
            KinoDeviceProfiler.PerformanceTier.BALANCED -> {
                decoderMode = 0 // 自动（硬解优先 + 非硬解编码自动兜底）
                bufferSeconds = 50
                mediaCacheMb = if (profile.cacheFreeMb >= 1024) 256 else 128
                netdiskTransportMode = 0 // 自动自适应
                searchThreads = 6
                tvGlassTier = if (profile.weakGpu) TvGlassTier.PREF_MINIMAL else TvGlassTier.PREF_BALANCED
                reducedTransparency = false
                playerPrewarm = true
                isoDvP7ToP81 = hasDvSupport
                nativePythonEnabled = profile.is64Bit
                tierSummary = "均衡电视硬件：推荐自动硬解优先、适度并发与自适应网盘传输，兼顾画质与流畅度。"
            }
            KinoDeviceProfiler.PerformanceTier.LITE -> {
                decoderMode = 0 // 自动（硬解优先 + 兼容兜底）
                bufferSeconds = 50
                mediaCacheMb = if (profile.cacheFreeMb >= 512) 128 else 0
                netdiskTransportMode = 1 // 稳健（6 通道 · 512 KiB）
                searchThreads = 4
                tvGlassTier = TvGlassTier.PREF_MINIMAL
                reducedTransparency = true
                playerPrewarm = false
                isoDvP7ToP81 = hasDvSupport
                nativePythonEnabled = false
                tierSummary = "紧凑内存 / 轻量 GPU：推荐极简玻璃、关闭预热与稳健缓存，优先保障不卡顿不闪退。"
            }
        }

        val pluginAdvice = buildPluginAdvice(profile, hasDvSupport)

        return RecommendedPreset(
            tier = profile.tier,
            tierTitle = profile.tierLabel,
            tierSummary = tierSummary,
            decoderMode = decoderMode,
            bufferSeconds = bufferSeconds,
            mediaCacheMb = mediaCacheMb,
            netdiskTransportMode = netdiskTransportMode,
            searchThreads = searchThreads,
            tvGlassTier = tvGlassTier,
            reducedTransparency = reducedTransparency,
            playerPrewarm = playerPrewarm,
            isoDvP7ToP81 = isoDvP7ToP81,
            preferAac = preferAac,
            nativePythonEnabled = nativePythonEnabled,
            pluginAdvice = pluginAdvice,
        )
    }

    private fun buildPluginAdvice(
        profile: KinoDeviceProfiler.DeviceProfile,
        hasDvSupport: Boolean,
    ): List<PluginAdviceItem> {
        val list = ArrayList<PluginAdviceItem>(4)
        list.add(
            PluginAdviceItem(
                category = "直连 JSON / CMS 片源",
                badge = "强烈推荐",
                detail = "零脚本开销、起播最快，全系电视均可稳定流畅运行。",
                level = AdviceLevel.RECOMMENDED,
            ),
        )
        if (profile.hwHevc4k && profile.hwHevc10Bit && profile.nominalRamGb >= 3.0f) {
            val badge4k = when {
                hasDvSupport && profile.hwHevc4k60 -> "4K60 · 杜比视界"
                hasDvSupport -> "支持杜比视界"
                profile.hwHevc4k60 -> "适配 4K60"
                else -> "适配 4K"
            }
            list.add(
                PluginAdviceItem(
                    category = "4K HDR / 网盘原画源",
                    badge = badge4k,
                    detail = if (hasDvSupport) {
                        "检测到 4K HEVC 10-bit 与杜比视界能力，可流畅播放高码率网盘与蓝光原盘。"
                    } else {
                        "检测到 4K HEVC 10-bit 硬解能力，适合 4K SDR/HDR10 网盘片源。"
                    },
                    level = AdviceLevel.RECOMMENDED,
                ),
            )
        } else {
            list.add(
                PluginAdviceItem(
                    category = "4K 原盘 / 高码率网盘",
                    badge = "谨慎选择",
                    detail = "当前内存或 10-bit 硬解余量有限，建议优先选择 1080P 或轻量直连线路。",
                    level = AdviceLevel.CAUTION,
                ),
            )
        }
        if (profile.is64Bit && profile.tier != KinoDeviceProfiler.PerformanceTier.LITE) {
            list.add(
                PluginAdviceItem(
                    category = "JS / Python / JAR 扩展插件",
                    badge = "完整支持",
                    detail = "64 位环境与堆内存充裕，可启用复杂 JS/CSP 及原生 Python 扩展。",
                    level = AdviceLevel.RECOMMENDED,
                ),
            )
        } else {
            list.add(
                PluginAdviceItem(
                    category = "重型 JS / Python 扩展",
                    badge = "建议精简",
                    detail = "32 位或紧凑堆内存下，建议精简重型脚本扩展并关闭原生 Python 引擎以防 OOM。",
                    level = AdviceLevel.CAUTION,
                ),
            )
        }
        if (!profile.hwAc3 && !profile.hwEac3) {
            list.add(
                PluginAdviceItem(
                    category = "多声道音频兼容",
                    badge = "建议优先 AAC",
                    detail = "未检测到本机 AC3/E-AC3 硬件解码器，已推荐优先选择 AAC 音轨避免有画无声。",
                    level = AdviceLevel.NEUTRAL,
                ),
            )
        }
        return list
    }

    @JvmStatic
    fun computeDiffs(prefs: SharedPreferences, preset: RecommendedPreset): List<SettingDiffItem> {
        val out = ArrayList<SettingDiffItem>(11)
        val curDecoder = prefs.getInt(Prefs.DECODER_MODE, 0)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.DECODER_MODE,
                label = "解码方式",
                currentLabel = decoderLabel(curDecoder),
                recommendedLabel = decoderLabel(preset.decoderMode),
                isDifferent = curDecoder != preset.decoderMode,
            ),
        )
        val curGlass = TvGlassTier.clampPref(prefs.getInt(Prefs.TV_GLASS_TIER, TvGlassTier.PREF_AUTO))
        out.add(
            SettingDiffItem(
                prefKey = Prefs.TV_GLASS_TIER,
                label = "液态玻璃渲染档位",
                currentLabel = glassLabel(curGlass),
                recommendedLabel = glassLabel(preset.tvGlassTier),
                isDifferent = curGlass != preset.tvGlassTier,
            ),
        )
        val curReduced = prefs.getBoolean(Prefs.REDUCED_TRANSPARENCY, false)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.REDUCED_TRANSPARENCY,
                label = "减少透明效果",
                currentLabel = boolLabel(curReduced),
                recommendedLabel = boolLabel(preset.reducedTransparency),
                isDifferent = curReduced != preset.reducedTransparency,
            ),
        )
        val curPrewarm = prefs.getBoolean(Prefs.PLAYER_PREWARM, true)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.PLAYER_PREWARM,
                label = "内核后台预热",
                currentLabel = boolLabel(curPrewarm),
                recommendedLabel = boolLabel(preset.playerPrewarm),
                isDifferent = curPrewarm != preset.playerPrewarm,
            ),
        )
        val curNetdisk = prefs.getInt(Prefs.NETDISK_TRANSPORT_MODE, 0)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.NETDISK_TRANSPORT_MODE,
                label = "网盘传输模式",
                currentLabel = netdiskLabel(curNetdisk),
                recommendedLabel = netdiskLabel(preset.netdiskTransportMode),
                isDifferent = curNetdisk != preset.netdiskTransportMode,
            ),
        )
        val curCache = prefs.getInt(Prefs.MEDIA_CACHE_MB, 256)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.MEDIA_CACHE_MB,
                label = "直链本地分块缓存",
                currentLabel = cacheLabel(curCache),
                recommendedLabel = cacheLabel(preset.mediaCacheMb),
                isDifferent = curCache != preset.mediaCacheMb,
            ),
        )
        val curBuffer = prefs.getInt(Prefs.BUFFER_SECONDS, 50)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.BUFFER_SECONDS,
                label = "网络缓冲时长",
                currentLabel = "${curBuffer} 秒",
                recommendedLabel = "${preset.bufferSeconds} 秒",
                isDifferent = curBuffer != preset.bufferSeconds,
            ),
        )
        val curThreads = prefs.getInt(Prefs.SEARCH_THREADS, 8)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.SEARCH_THREADS,
                label = "多源搜索并发数",
                currentLabel = "${curThreads} 线程",
                recommendedLabel = "${preset.searchThreads} 线程",
                isDifferent = curThreads != preset.searchThreads,
            ),
        )
        val curDv = prefs.getBoolean(Prefs.ISO_DV_P7_TO_P81, true)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.ISO_DV_P7_TO_P81,
                label = "杜比视界 P7→P8.1 转换",
                currentLabel = boolLabel(curDv),
                recommendedLabel = boolLabel(preset.isoDvP7ToP81),
                isDifferent = curDv != preset.isoDvP7ToP81,
            ),
        )
        val curAac = prefs.getBoolean(Prefs.PREFER_AAC, false)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.PREFER_AAC,
                label = "优先选择 AAC 音轨",
                currentLabel = boolLabel(curAac),
                recommendedLabel = boolLabel(preset.preferAac),
                isDifferent = curAac != preset.preferAac,
            ),
        )
        val curPy = prefs.getBoolean(Prefs.NATIVE_PYTHON_ENABLED, false)
        out.add(
            SettingDiffItem(
                prefKey = Prefs.NATIVE_PYTHON_ENABLED,
                label = "原生 Python 扩展支持",
                currentLabel = boolLabel(curPy),
                recommendedLabel = boolLabel(preset.nativePythonEnabled),
                isDifferent = curPy != preset.nativePythonEnabled,
            ),
        )
        return out
    }

    @JvmStatic
    fun applyPreset(prefs: SharedPreferences, preset: RecommendedPreset): Int {
        val diffs = computeDiffs(prefs, preset)
        val changed = diffs.count { it.isDifferent }
        prefs.edit()
            .putInt(Prefs.DECODER_MODE, preset.decoderMode)
            .putInt(Prefs.TV_GLASS_TIER, preset.tvGlassTier)
            .putBoolean(Prefs.REDUCED_TRANSPARENCY, preset.reducedTransparency)
            .putBoolean(Prefs.PLAYER_PREWARM, preset.playerPrewarm)
            .putInt(Prefs.NETDISK_TRANSPORT_MODE, preset.netdiskTransportMode)
            .putInt(Prefs.MEDIA_CACHE_MB, preset.mediaCacheMb)
            .putInt(Prefs.BUFFER_SECONDS, preset.bufferSeconds)
            .putInt(Prefs.SEARCH_THREADS, preset.searchThreads)
            .putBoolean(Prefs.ISO_DV_P7_TO_P81, preset.isoDvP7ToP81)
            .putBoolean(Prefs.PREFER_AAC, preset.preferAac)
            .putBoolean(Prefs.NATIVE_PYTHON_ENABLED, preset.nativePythonEnabled)
            .apply()
        return changed
    }

    @JvmStatic
    fun applySingleSetting(
        prefs: SharedPreferences,
        preset: RecommendedPreset,
        prefKey: String,
    ): Boolean {
        val editor = prefs.edit()
        when (prefKey) {
            Prefs.DECODER_MODE -> editor.putInt(Prefs.DECODER_MODE, preset.decoderMode)
            Prefs.TV_GLASS_TIER -> editor.putInt(Prefs.TV_GLASS_TIER, preset.tvGlassTier)
            Prefs.REDUCED_TRANSPARENCY -> editor.putBoolean(Prefs.REDUCED_TRANSPARENCY, preset.reducedTransparency)
            Prefs.PLAYER_PREWARM -> editor.putBoolean(Prefs.PLAYER_PREWARM, preset.playerPrewarm)
            Prefs.NETDISK_TRANSPORT_MODE -> editor.putInt(Prefs.NETDISK_TRANSPORT_MODE, preset.netdiskTransportMode)
            Prefs.MEDIA_CACHE_MB -> editor.putInt(Prefs.MEDIA_CACHE_MB, preset.mediaCacheMb)
            Prefs.BUFFER_SECONDS -> editor.putInt(Prefs.BUFFER_SECONDS, preset.bufferSeconds)
            Prefs.SEARCH_THREADS -> editor.putInt(Prefs.SEARCH_THREADS, preset.searchThreads)
            Prefs.ISO_DV_P7_TO_P81 -> editor.putBoolean(Prefs.ISO_DV_P7_TO_P81, preset.isoDvP7ToP81)
            Prefs.PREFER_AAC -> editor.putBoolean(Prefs.PREFER_AAC, preset.preferAac)
            Prefs.NATIVE_PYTHON_ENABLED -> editor.putBoolean(Prefs.NATIVE_PYTHON_ENABLED, preset.nativePythonEnabled)
            else -> return false
        }
        editor.apply()
        return true
    }

    /**
     * Classifies a source row's hardware fit for the Source Picker 3-column grid.
     * Returns null for ordinary sources so badges only highlight meaningful matches or caveats.
     */
    @JvmStatic
    fun classifySourceCompatibility(
        profile: KinoDeviceProfiler.DeviceProfile,
        row: SourcePicker.SiteRow,
    ): SourceCompatBadge? {
        val site = row.site
        val nameLower = row.name.lowercase(Locale.ROOT)
        val groupLower = row.group.lowercase(Locale.ROOT)
        val apiLower = site.api.lowercase(Locale.ROOT)

        val is4kOrRemux = nameLower.contains("4k") ||
            nameLower.contains("原盘") ||
            nameLower.contains("蓝光") ||
            nameLower.contains("iso") ||
            nameLower.contains("hdr") ||
            nameLower.contains("杜比") ||
            groupLower.contains("4k")

        val isNetdisk = nameLower.contains("网盘") ||
            nameLower.contains("夸克") ||
            nameLower.contains("阿里") ||
            nameLower.contains("115") ||
            nameLower.contains("uc") ||
            nameLower.contains("天翼") ||
            groupLower.contains("网盘") ||
            apiLower.contains("pan")

        val isHeavyScript = apiLower.endsWith(".py") ||
            apiLower.contains("python") ||
            site.extTooLarge

        val isLightweightCms = (site.type == 0 || site.type == 1) && !is4kOrRemux && !isHeavyScript

        return when (profile.tier) {
            KinoDeviceProfiler.PerformanceTier.LITE -> when {
                isHeavyScript || (is4kOrRemux && !profile.hwHevc10Bit) ->
                    SourceCompatBadge("高内存", SourceCompatLevel.HEAVY)
                isLightweightCms ->
                    SourceCompatBadge("轻量", SourceCompatLevel.RECOMMENDED)
                else -> null
            }
            KinoDeviceProfiler.PerformanceTier.BALANCED -> when {
                is4kOrRemux && profile.hwHevc4k && profile.hwHevc10Bit ->
                    SourceCompatBadge("适配4K", SourceCompatLevel.RECOMMENDED)
                isHeavyScript && !profile.is64Bit ->
                    SourceCompatBadge("高内存", SourceCompatLevel.HEAVY)
                else -> null
            }
            KinoDeviceProfiler.PerformanceTier.FLAGSHIP -> when {
                (is4kOrRemux || isNetdisk) && profile.hwHevc4k && profile.hwHevc10Bit ->
                    SourceCompatBadge("适配4K", SourceCompatLevel.RECOMMENDED)
                else -> null
            }
        }
    }

    private fun decoderLabel(mode: Int): String = when (mode) {
        1 -> "硬件解码"
        2 -> "软件解码优先"
        else -> "自动"
    }

    private fun glassLabel(pref: Int): String = when (pref) {
        TvGlassTier.PREF_CINEMA -> "影院级"
        TvGlassTier.PREF_BALANCED -> "均衡"
        TvGlassTier.PREF_MINIMAL -> "极简"
        else -> "自动"
    }

    private fun netdiskLabel(mode: Int): String = when (mode) {
        1 -> "稳健"
        2 -> "冲刺"
        else -> "自动"
    }

    private fun cacheLabel(mb: Int): String = if (mb <= 0) "关闭" else "${mb} MB"

    private fun boolLabel(value: Boolean): String = if (value) "开启" else "关闭"
}
