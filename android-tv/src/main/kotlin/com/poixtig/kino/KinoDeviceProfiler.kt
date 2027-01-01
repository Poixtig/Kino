// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.ActivityManager
import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.view.Display
import android.view.WindowManager
import androidx.compose.runtime.Immutable
import com.poixtig.kino.core.KinoAppHost
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware capability & health profiler for Android TV (API 23+ safe, cached).
 * Probes ABI, CPU cores, RAM/heap budget, GPU rendering tier, hardware media codecs,
 * display HDR capabilities, and cache storage headroom without recording device-identifying PII.
 */
internal object KinoDeviceProfiler {

    enum class PerformanceTier {
        FLAGSHIP,
        BALANCED,
        LITE,
    }

    @Immutable
    data class DeviceProfile(
        val abiLabel: String,
        val is64Bit: Boolean,
        val cpuCores: Int,
        val totalRamMb: Int,
        val availRamMb: Int,
        val isLowRam: Boolean,
        val dalvikHeapMb: Int,
        val weakGpu: Boolean,
        val androidSdk: Int,
        val androidRelease: String,
        val cacheFreeMb: Int,
        val hwHevc: Boolean,
        val hwHevc10Bit: Boolean,
        val hwAv1: Boolean,
        val hwVp9: Boolean,
        val hwDolbyVision: Boolean,
        val hwAc3: Boolean,
        val hwEac3: Boolean,
        val displayHdrTypes: List<String>,
        val tier: PerformanceTier,
    ) {
        val tierLabel: String
            get() = when (tier) {
                PerformanceTier.FLAGSHIP -> "旗舰性能档"
                PerformanceTier.BALANCED -> "均衡流畅档"
                PerformanceTier.LITE -> "轻量省内存档"
            }

        val summaryLine: String
            get() {
                val ramGb = String.format(Locale.US, "%.1f GB", totalRamMb / 1024.0)
                val bits = if (is64Bit) "64位" else "32位"
                val codecTag = when {
                    hwDolbyVision -> "DV/HEVC 硬解"
                    hwHevc10Bit -> "HEVC 10-bit 硬解"
                    hwHevc -> "HEVC 硬解"
                    else -> "基础解码"
                }
                return "$tierLabel · $bits · $ramGb RAM · $codecTag"
            }
    }

    @Volatile
    private var cachedProfile: DeviceProfile? = null

    private val probingInFlight = AtomicBoolean(false)

    @JvmStatic
    fun probeCached(): DeviceProfile? = cachedProfile

    @JvmStatic
    fun probe(context: Context, forceRefresh: Boolean = false): DeviceProfile {
        if (!forceRefresh) {
            cachedProfile?.let { return it }
        }
        val appCtx = context.applicationContext ?: context
        val is64Bit = Process.is64Bit()
        val primaryAbi = if (is64Bit) {
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }
        } else {
            Build.SUPPORTED_32_BIT_ABIS.firstOrNull().orEmpty().ifBlank { "armeabi-v7a" }
        }
        val abiLabel = if (is64Bit) "64 位进程 ($primaryAbi)" else "32 位进程 ($primaryAbi)"
        val cpuCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)

        var totalRamMb = 2048
        var availRamMb = 512
        var isLowRam = false
        var dalvikHeapMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt().coerceAtLeast(64)
        try {
            val am = appCtx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            if (am != null) {
                val mi = ActivityManager.MemoryInfo()
                am.getMemoryInfo(mi)
                if (mi.totalMem > 0L) {
                    totalRamMb = (mi.totalMem / (1024L * 1024L)).toInt().coerceAtLeast(256)
                }
                if (mi.availMem > 0L) {
                    availRamMb = (mi.availMem / (1024L * 1024L)).toInt().coerceAtLeast(0)
                }
                isLowRam = am.isLowRamDevice
                val mc = am.memoryClass
                if (mc > 0) dalvikHeapMb = mc
            }
        } catch (_: Throwable) {
        }

        val weakGpu = TvGlassTier.isWeakTvGpu()
        val cacheFreeMb = probeCacheFreeMb(appCtx)
        val codecs = probeHardwareCodecs()
        val displayHdr = probeDisplayHdrTypes(appCtx)

        val tier = classifyTier(
            is64Bit = is64Bit,
            cpuCores = cpuCores,
            totalRamMb = totalRamMb,
            isLowRam = isLowRam,
            dalvikHeapMb = dalvikHeapMb,
            weakGpu = weakGpu,
        )

        val profile = DeviceProfile(
            abiLabel = abiLabel,
            is64Bit = is64Bit,
            cpuCores = cpuCores,
            totalRamMb = totalRamMb,
            availRamMb = availRamMb,
            isLowRam = isLowRam,
            dalvikHeapMb = dalvikHeapMb,
            weakGpu = weakGpu,
            androidSdk = Build.VERSION.SDK_INT,
            androidRelease = Build.VERSION.RELEASE.orEmpty().ifBlank { "${Build.VERSION.SDK_INT}" },
            cacheFreeMb = cacheFreeMb,
            hwHevc = codecs.hevc,
            hwHevc10Bit = codecs.hevc10Bit,
            hwAv1 = codecs.av1,
            hwVp9 = codecs.vp9,
            hwDolbyVision = codecs.dolbyVision,
            hwAc3 = codecs.ac3,
            hwEac3 = codecs.eac3,
            displayHdrTypes = displayHdr,
            tier = tier,
        )
        cachedProfile = profile
        return profile
    }

    @JvmStatic
    fun probeAsync(host: KinoAppHost, forceRefresh: Boolean = false, onReady: (DeviceProfile) -> Unit) {
        if (!forceRefresh) {
            cachedProfile?.let {
                onReady(it)
                return
            }
        }
        if (!forceRefresh && !probingInFlight.compareAndSet(false, true)) {
            return
        }
        val appCtx = host.appContext
        host.workerExecutor.execute {
            try {
                val profile = probe(appCtx, forceRefresh)
                host.uiHandler.post {
                    val act = host.asActivity()
                    if (!act.isFinishing && !act.isDestroyed) {
                        onReady(profile)
                    }
                }
            } finally {
                if (!forceRefresh) {
                    probingInFlight.set(false)
                }
            }
        }
    }

    internal fun classifyTier(
        is64Bit: Boolean,
        cpuCores: Int,
        totalRamMb: Int,
        isLowRam: Boolean,
        dalvikHeapMb: Int,
        weakGpu: Boolean,
    ): PerformanceTier {
        if (isLowRam || !is64Bit || totalRamMb <= 2048 || dalvikHeapMb <= 192) {
            return PerformanceTier.LITE
        }
        if (weakGpu && totalRamMb <= 2560) {
            return PerformanceTier.LITE
        }
        if (is64Bit && !weakGpu && totalRamMb >= 3072 && cpuCores >= 4 && dalvikHeapMb >= 256) {
            return PerformanceTier.FLAGSHIP
        }
        return PerformanceTier.BALANCED
    }

    private data class CodecCapabilities(
        val hevc: Boolean,
        val hevc10Bit: Boolean,
        val av1: Boolean,
        val vp9: Boolean,
        val dolbyVision: Boolean,
        val ac3: Boolean,
        val eac3: Boolean,
    )

    private fun probeHardwareCodecs(): CodecCapabilities {
        var hevc = false
        var hevc10Bit = false
        var av1 = false
        var vp9 = false
        var dv = false
        var ac3 = false
        var eac3 = false
        try {
            val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            for (info in list) {
                if (info.isEncoder) continue
                val isHw = isHardwareDecoder(info)
                val types = info.supportedTypes ?: continue
                for (rawType in types) {
                    val mime = rawType.lowercase(Locale.ROOT)
                    when (mime) {
                        "video/hevc" -> if (isHw) {
                            hevc = true
                            if (!hevc10Bit && supportsHevcMain10(info, rawType)) {
                                hevc10Bit = true
                            }
                        }
                        "video/av01" -> if (isHw) av1 = true
                        "video/x-vnd.on2.vp9" -> if (isHw) vp9 = true
                        "video/dolby-vision" -> if (isHw) dv = true
                        "audio/ac3" -> ac3 = true
                        "audio/eac3", "audio/eac3-joc" -> eac3 = true
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return CodecCapabilities(
            hevc = hevc,
            hevc10Bit = hevc10Bit,
            av1 = av1,
            vp9 = vp9,
            dolbyVision = dv,
            ac3 = ac3,
            eac3 = eac3,
        )
    }

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated
        }
        val name = info.name.lowercase(Locale.ROOT)
        if (name.startsWith("omx.google.") ||
            name.startsWith("c2.android.") ||
            name.startsWith("omx.ffmpeg") ||
            name.contains(".sw.") ||
            name.contains("software")
        ) {
            return false
        }
        return true
    }

    private fun supportsHevcMain10(info: MediaCodecInfo, mimeType: String): Boolean {
        return try {
            val caps = info.getCapabilitiesForType(mimeType) ?: return false
            val levels = caps.profileLevels ?: return false
            for (pl in levels) {
                if (pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                    pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10
                ) {
                    return true
                }
            }
            false
        } catch (_: Throwable) {
            false
        }
    }

    @Suppress("DEPRECATION")
    private fun probeDisplayHdrTypes(context: Context): List<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return emptyList()
        return try {
            val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return emptyList()
            val display = wm.defaultDisplay ?: return emptyList()
            val hdrCaps = display.hdrCapabilities ?: return emptyList()
            val types = hdrCaps.supportedHdrTypes ?: return emptyList()
            val result = ArrayList<String>(4)
            for (t in types) {
                when (t) {
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> result.add("Dolby Vision")
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> result.add("HDR10")
                    Display.HdrCapabilities.HDR_TYPE_HLG -> result.add("HLG")
                    else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                        t == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS
                    ) {
                        result.add("HDR10+")
                    }
                }
            }
            result
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun probeCacheFreeMb(context: Context): Int {
        return try {
            val dir = context.cacheDir ?: return 0
            val stat = StatFs(dir.absolutePath)
            (stat.availableBytes / (1024L * 1024L)).toInt().coerceAtLeast(0)
        } catch (_: Throwable) {
            0
        }
    }
}
