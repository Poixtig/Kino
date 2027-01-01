// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.os.Process
import android.os.StatFs
import android.view.Display
import androidx.compose.runtime.Immutable
import com.poixtig.kino.core.KinoAppHost
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Hardware capability & health profiler for Android TV (API 23+ safe, cached).
 * Probes ABI, physical CPU cores, nominal + kernel-usable RAM & largeHeap budget,
 * GPU rendering tier, 4K/60fps hardware video codecs (VideoCapabilities + PerformancePoint),
 * HDMI/eARC/speaker audio passthrough (AudioManager.getDevices), display max physical mode
 * (Display.supportedModes) & HDR capabilities, and cache storage headroom without recording PII.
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
        val displaySpec: String = "",
        val deviceSupports64Bit: Boolean = is64Bit,
        val nominalRamGb: Float = inferNominalRamGb(totalRamMb),
        val hwHevc4k: Boolean = hwHevc,
        val hwHevc4k60: Boolean = false,
        val hwAv14k: Boolean = false,
        val audioAtmos: Boolean = false,
        val audioDts: Boolean = false,
        val audioTrueHd: Boolean = false,
        val displayIs4k: Boolean = false,
    ) {
        val tierLabel: String
            get() = when (tier) {
                PerformanceTier.FLAGSHIP -> "旗舰性能档"
                PerformanceTier.BALANCED -> "均衡流畅档"
                PerformanceTier.LITE -> "轻量省内存档"
            }

        val nominalRamLabel: String
            get() = if (nominalRamGb == nominalRamGb.toInt().toFloat()) {
                "${nominalRamGb.toInt()} GB"
            } else {
                String.format(Locale.ROOT, "%.1f GB", nominalRamGb)
            }

        val summaryLine: String
            get() {
                val bits = if (is64Bit) "64位" else if (deviceSupports64Bit) "32位进程(系统64位)" else "32位"
                val codecTag = when {
                    hwDolbyVision && hwHevc4k -> "4K DV/HEVC 硬解"
                    hwHevc4k60 && hwHevc10Bit -> "4K60 10-bit 硬解"
                    hwHevc4k && hwHevc10Bit -> "4K 10-bit 硬解"
                    hwHevc10Bit -> "HEVC 10-bit 硬解"
                    hwHevc -> "HEVC 硬解"
                    else -> "基础解码"
                }
                return "$tierLabel · $bits · $nominalRamLabel RAM · $codecTag"
            }
    }

    @Volatile
    private var cachedProfile: DeviceProfile? = null

    private val probeLock = Any()
    private var probingInFlight = false
    private val pendingWaiters = ArrayList<Pair<KinoAppHost, (DeviceProfile) -> Unit>>(4)

    @JvmStatic
    fun probeCached(): DeviceProfile? = cachedProfile

    @JvmStatic
    fun inferNominalRamGb(usableRamMb: Int): Float = when {
        usableRamMb <= 0 -> 2.0f
        usableRamMb <= 1150 -> 1.0f
        usableRamMb <= 1600 -> 1.5f
        usableRamMb <= 2150 -> 2.0f
        usableRamMb <= 3050 -> 3.0f
        usableRamMb <= 4200 -> 4.0f
        usableRamMb <= 6200 -> 6.0f
        usableRamMb <= 8400 -> 8.0f
        usableRamMb <= 12600 -> 12.0f
        else -> 16.0f
    }

    @JvmStatic
    fun probe(context: Context, forceRefresh: Boolean = false): DeviceProfile {
        if (!forceRefresh) {
            cachedProfile?.let { return it }
        }
        val appCtx = context.applicationContext ?: context
        val is64Bit = Process.is64Bit()
        val deviceSupports64Bit = Build.SUPPORTED_64_BIT_ABIS?.isNotEmpty() == true
        val primaryAbi = if (is64Bit) {
            Build.SUPPORTED_64_BIT_ABIS.firstOrNull().orEmpty().ifBlank { "arm64-v8a" }
        } else {
            Build.SUPPORTED_32_BIT_ABIS.firstOrNull().orEmpty().ifBlank { "armeabi-v7a" }
        }
        val abiLabel = when {
            is64Bit -> "64 位进程 ($primaryAbi)"
            deviceSupports64Bit -> "32 位进程 ($primaryAbi · 系统支持 64 位)"
            else -> "32 位进程 ($primaryAbi)"
        }
        val cpuCores = probePhysicalCpuCores()

        var totalRamMb = 0
        var availRamMb = 0
        var isLowRam = false
        val runtimeMaxMb = (Runtime.getRuntime().maxMemory() / (1024L * 1024L)).toInt().coerceAtLeast(64)
        var dalvikHeapMb = runtimeMaxMb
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
                val largeMc = am.largeMemoryClass
                val stdMc = am.memoryClass
                dalvikHeapMb = when {
                    largeMc > 0 -> maxOf(runtimeMaxMb, largeMc)
                    runtimeMaxMb > 0 -> runtimeMaxMb
                    stdMc > 0 -> stdMc
                    else -> 128
                }
            }
        } catch (_: Throwable) {
        }
        if (totalRamMb <= 0 || availRamMb <= 0) {
            val memInfo = readProcMemInfoMb()
            if (totalRamMb <= 0 && memInfo.first > 0) totalRamMb = memInfo.first
            if (availRamMb <= 0 && memInfo.second > 0) availRamMb = memInfo.second
        }
        if (totalRamMb <= 0) totalRamMb = 2048
        if (availRamMb <= 0) availRamMb = (totalRamMb / 4).coerceAtLeast(256)
        val nominalRamGb = inferNominalRamGb(totalRamMb)

        val weakGpu = TvGlassTier.isWeakTvGpu()
        val cacheFreeMb = probeCacheFreeMb(appCtx)
        val codecs = probeHardwareCodecs()
        val audioOut = probeAudioOutputCapabilities(appCtx)
        val displayProbe = probeDisplayCapabilities(appCtx, codecs)

        val hwAc3 = codecs.ac3 || audioOut.ac3
        val hwEac3 = codecs.eac3 || audioOut.eac3

        val tier = classifyTier(
            is64Bit = is64Bit,
            cpuCores = cpuCores,
            totalRamMb = totalRamMb,
            isLowRam = isLowRam,
            dalvikHeapMb = dalvikHeapMb,
            weakGpu = weakGpu,
            hwHevc4k = codecs.hevc4k,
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
            hwAc3 = hwAc3,
            hwEac3 = hwEac3,
            displayHdrTypes = displayProbe.hdrTypes,
            tier = tier,
            displaySpec = displayProbe.specLabel,
            deviceSupports64Bit = deviceSupports64Bit,
            nominalRamGb = nominalRamGb,
            hwHevc4k = codecs.hevc4k,
            hwHevc4k60 = codecs.hevc4k60,
            hwAv14k = codecs.av14k,
            audioAtmos = audioOut.atmos,
            audioDts = audioOut.dts,
            audioTrueHd = audioOut.trueHd,
            displayIs4k = displayProbe.is4k,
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
        val shouldStart: Boolean
        synchronized(probeLock) {
            if (!forceRefresh) {
                cachedProfile?.let { cached ->
                    onReady(cached)
                    return
                }
            }
            pendingWaiters.add(host to onReady)
            if (probingInFlight && !forceRefresh) {
                return
            }
            probingInFlight = true
            shouldStart = true
        }
        if (!shouldStart) return
        val appCtx = host.appContext
        try {
            host.workerExecutor.execute {
                var result: DeviceProfile? = null
                try {
                    result = probe(appCtx, forceRefresh)
                } catch (_: Throwable) {
                } finally {
                    val waiters: List<Pair<KinoAppHost, (DeviceProfile) -> Unit>>
                    synchronized(probeLock) {
                        probingInFlight = false
                        waiters = ArrayList(pendingWaiters)
                        pendingWaiters.clear()
                    }
                    val readyProfile = result ?: cachedProfile
                    if (readyProfile != null) {
                        for ((waiterHost, callback) in waiters) {
                            waiterHost.uiHandler.post {
                                val act = waiterHost.asActivity()
                                if (!act.isFinishing && !act.isDestroyed) {
                                    callback(readyProfile)
                                }
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            synchronized(probeLock) {
                probingInFlight = false
                pendingWaiters.clear()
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
        hwHevc4k: Boolean = true,
    ): PerformanceTier {
        val nominalGb = inferNominalRamGb(totalRamMb)
        if (isLowRam || !is64Bit || nominalGb <= 2.0f || dalvikHeapMb <= 192) {
            return PerformanceTier.LITE
        }
        if (weakGpu && nominalGb < 3.0f) {
            return PerformanceTier.LITE
        }
        if (is64Bit && !weakGpu && nominalGb >= 4.0f && cpuCores >= 4 && dalvikHeapMb >= 256 && hwHevc4k) {
            return PerformanceTier.FLAGSHIP
        }
        return PerformanceTier.BALANCED
    }

    private fun probePhysicalCpuCores(): Int {
        val online = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val possible = readCpuPossibleCount()
        if (possible > 0) return maxOf(online, possible)
        val dirCount = countCpuSysfsDirs()
        return maxOf(online, dirCount, 1)
    }

    private fun readCpuPossibleCount(): Int {
        return try {
            val file = File("/sys/devices/system/cpu/possible")
            if (!file.exists() || !file.canRead()) return 0
            val text = file.readText().trim()
            if (text.isEmpty()) return 0
            var total = 0
            for (part in text.split(',')) {
                val seg = part.trim()
                if (seg.isEmpty()) continue
                val dash = seg.indexOf('-')
                if (dash > 0) {
                    val start = seg.substring(0, dash).trim().toIntOrNull()
                    val end = seg.substring(dash + 1).trim().toIntOrNull()
                    if (start != null && end != null && end >= start) {
                        total += (end - start + 1)
                    }
                } else if (seg.toIntOrNull() != null) {
                    total += 1
                }
            }
            total
        } catch (_: Throwable) {
            0
        }
    }

    private fun countCpuSysfsDirs(): Int {
        return try {
            val dir = File("/sys/devices/system/cpu")
            val children = dir.list() ?: return 0
            var count = 0
            for (name in children) {
                if (name.length > 3 && name.startsWith("cpu")) {
                    var allDigits = true
                    for (i in 3 until name.length) {
                        if (name[i] !in '0'..'9') {
                            allDigits = false
                            break
                        }
                    }
                    if (allDigits) count++
                }
            }
            count
        } catch (_: Throwable) {
            0
        }
    }

    private fun readProcMemInfoMb(): Pair<Int, Int> {
        var totalMb = 0
        var availMb = 0
        var freeMb = 0
        try {
            val file = File("/proc/meminfo")
            if (!file.exists() || !file.canRead()) return 0 to 0
            BufferedReader(FileReader(file)).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    when {
                        line.startsWith("MemTotal:") -> totalMb = parseMemInfoKbToMb(line)
                        line.startsWith("MemAvailable:") -> availMb = parseMemInfoKbToMb(line)
                        line.startsWith("MemFree:") -> freeMb = parseMemInfoKbToMb(line)
                    }
                    if (totalMb > 0 && availMb > 0) break
                    line = reader.readLine()
                }
            }
        } catch (_: Throwable) {
        }
        return totalMb to (if (availMb > 0) availMb else freeMb)
    }

    private fun parseMemInfoKbToMb(line: String): Int {
        val colon = line.indexOf(':')
        if (colon < 0) return 0
        var i = colon + 1
        val len = line.length
        while (i < len && !line[i].isDigit()) i++
        val start = i
        while (i < len && line[i].isDigit()) i++
        if (start >= i) return 0
        val kb = line.substring(start, i).toLongOrNull() ?: return 0
        return (kb / 1024L).toInt().coerceAtLeast(0)
    }

    private data class CodecCapabilities(
        val hevc: Boolean,
        val hevc10Bit: Boolean,
        val hevc4k: Boolean,
        val hevc4k60: Boolean,
        val av1: Boolean,
        val av14k: Boolean,
        val vp9: Boolean,
        val dolbyVision: Boolean,
        val ac3: Boolean,
        val eac3: Boolean,
    )

    private fun probeHardwareCodecs(): CodecCapabilities {
        var hevc = false
        var hevc10Bit = false
        var hevc4k = false
        var hevc4k60 = false
        var av1 = false
        var av14k = false
        var vp9 = false
        var dv = false
        var ac3 = false
        var eac3 = false
        try {
            // ALL_CODECS captures TV tunneled/platform hardware decoders omitted by REGULAR_CODECS.
            val list = MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            for (info in list) {
                if (info.isEncoder) continue
                val nameLower = info.name.lowercase(Locale.ROOT)
                if (nameLower.endsWith(".secure")) continue
                val isHw = isHardwareDecoder(info, nameLower)
                val types = info.supportedTypes ?: continue
                for (rawType in types) {
                    val mime = rawType.lowercase(Locale.ROOT)
                    when (mime) {
                        "video/hevc" -> if (isHw) {
                            hevc = true
                            val cap = inspectVideoCaps(info, rawType)
                            if (cap.main10) hevc10Bit = true
                            if (cap.uhd) hevc4k = true
                            if (cap.uhd60) hevc4k60 = true
                        }
                        "video/av01" -> if (isHw) {
                            av1 = true
                            val cap = inspectVideoCaps(info, rawType)
                            if (cap.uhd) av14k = true
                        }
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
            hevc4k = hevc4k,
            hevc4k60 = hevc4k60,
            av1 = av1,
            av14k = av14k,
            vp9 = vp9,
            dolbyVision = dv,
            ac3 = ac3,
            eac3 = eac3,
        )
    }

    private data class VideoCapDetail(
        val main10: Boolean,
        val uhd: Boolean,
        val uhd60: Boolean,
    )

    private fun inspectVideoCaps(info: MediaCodecInfo, mimeType: String): VideoCapDetail {
        return try {
            val caps = info.getCapabilitiesForType(mimeType) ?: return VideoCapDetail(false, false, false)
            var main10 = false
            val levels = caps.profileLevels
            if (levels != null) {
                for (pl in levels) {
                    if (pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 ||
                        pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10 ||
                        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                            pl.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10HDR10Plus)
                    ) {
                        main10 = true
                        break
                    }
                }
            }
            var uhd = false
            var uhd60 = false
            val vcaps = caps.videoCapabilities
            if (vcaps != null) {
                uhd = vcaps.areSizeAndRateSupported(3840, 2160, 24.0) || vcaps.isSizeSupported(3840, 2160)
                uhd60 = vcaps.areSizeAndRateSupported(3840, 2160, 60.0)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val points = vcaps.supportedPerformancePoints
                    if (points != null) {
                        for (pt in points) {
                            if (pt.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint.UHD_60)) {
                                uhd = true
                                uhd60 = true
                                break
                            }
                            if (pt.covers(MediaCodecInfo.VideoCapabilities.PerformancePoint.UHD_24)) {
                                uhd = true
                            }
                        }
                    }
                }
            }
            VideoCapDetail(main10 = main10, uhd = uhd, uhd60 = uhd60)
        } catch (_: Throwable) {
            VideoCapDetail(false, false, false)
        }
    }

    private fun isHardwareDecoder(info: MediaCodecInfo, nameLower: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            return info.isHardwareAccelerated
        }
        if (nameLower.startsWith("omx.google.") ||
            nameLower.startsWith("c2.android.") ||
            nameLower.startsWith("omx.ffmpeg") ||
            nameLower.contains(".sw.") ||
            nameLower.contains("software")
        ) {
            return false
        }
        return true
    }

    private data class AudioOutputCapabilities(
        val ac3: Boolean,
        val eac3: Boolean,
        val atmos: Boolean,
        val dts: Boolean,
        val trueHd: Boolean,
    )

    private fun probeAudioOutputCapabilities(context: Context): AudioOutputCapabilities {
        var ac3 = false
        var eac3 = false
        var atmos = false
        var dts = false
        var trueHd = false
        try {
            // Query Android TV audio sinks (TV speaker, HDMI ARC/eARC, SPDIF) for bitstream passthrough.
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                ?: return AudioOutputCapabilities(false, false, false, false, false)
            val devices: Array<AudioDeviceInfo> = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            for (device in devices) {
                val encodings = device.encodings ?: continue
                for (enc in encodings) {
                    when (enc) {
                        AudioFormat.ENCODING_AC3 -> ac3 = true
                        AudioFormat.ENCODING_E_AC3 -> eac3 = true
                        AudioFormat.ENCODING_DTS,
                        AudioFormat.ENCODING_DTS_HD -> dts = true
                        else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            if (enc == AudioFormat.ENCODING_E_AC3_JOC) {
                                eac3 = true
                                atmos = true
                            } else if (enc == AudioFormat.ENCODING_DOLBY_TRUEHD) {
                                trueHd = true
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
        }
        return AudioOutputCapabilities(
            ac3 = ac3,
            eac3 = eac3,
            atmos = atmos,
            dts = dts,
            trueHd = trueHd,
        )
    }

    private data class DisplayProbeResult(
        val specLabel: String,
        val hdrTypes: List<String>,
        val is4k: Boolean,
    )

    private fun readSystemPropertySafe(key: String): String {
        return try {
            val spClass = Class.forName("android.os.SystemProperties")
            val getMethod = spClass.getMethod("get", String::class.java, String::class.java)
            (getMethod.invoke(null, key, "") as? String)?.trim().orEmpty()
        } catch (_: Throwable) {
            ""
        }
    }

    private fun parseDisplaySizePair(raw: String): Pair<Int, Int>? {
        if (raw.isBlank()) return null
        val cleaned = raw.trim().lowercase(Locale.ROOT).replace('×', 'x')
        val sep = cleaned.indexOf('x')
        if (sep <= 0 || sep >= cleaned.length - 1) return null
        val w = cleaned.substring(0, sep).trim().toIntOrNull() ?: return null
        val hPart = cleaned.substring(sep + 1).trim().takeWhile { it.isDigit() }
        val h = hPart.toIntOrNull() ?: return null
        if (w < 640 || h < 360 || w > 16384 || h > 16384) return null
        return w to h
    }

    private fun probeSystemDisplaySize(): Pair<Int, Int>? {
        // Aligned with Media3 Util.getCurrentDisplayModeSize & AndroidX DisplayCompat:
        // Android TV commonly renders UI at 1080p while driving the physical video plane at 4K.
        val propKeys = arrayOf(
            "sys.display-size",
            "vendor.display-size",
            "vendor.nx.display-size",
            "persist.sys.display-size",
            "persist.vendor.display-size",
        )
        var best: Pair<Int, Int>? = null
        for (key in propKeys) {
            val parsed = parseDisplaySizePair(readSystemPropertySafe(key)) ?: continue
            if (best == null || parsed.first.toLong() * parsed.second > best.first.toLong() * best.second) {
                best = parsed
            }
        }
        if (best != null && maxOf(best.first, best.second) >= 3840) {
            return best
        }
        // Safe read-only sysfs display mode fallback when readable on TV kernels
        val sysfsPaths = arrayOf(
            "/sys/class/amhdmitx/amhdmitx0/disp_cap",
            "/sys/class/display/mode",
            "/sys/class/drm/card0-HDMI-A-1/modes",
        )
        for (path in sysfsPaths) {
            try {
                val f = File(path)
                if (!f.canRead()) continue
                val content = f.readText(Charsets.UTF_8).lowercase(Locale.ROOT)
                if (content.contains("2160p") || content.contains("3840x2160") || content.contains("4k2k")) {
                    return 3840 to 2160
                }
            } catch (_: Throwable) {
            }
        }
        return best
    }

    private fun probeDisplayCapabilities(context: Context, codecs: CodecCapabilities): DisplayProbeResult {
        return try {
            // DisplayManager.getDisplay(DEFAULT_DISPLAY) is API 17+ and safe on applicationContext
            // across Android 11+ (where WindowManager.defaultDisplay throws UnsupportedOperationException).
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                ?: return DisplayProbeResult("", emptyList(), false)
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY)
                ?: return DisplayProbeResult("", emptyList(), false)

            val curMode = display.mode
            val uiW = curMode?.physicalWidth ?: 0
            val uiH = curMode?.physicalHeight ?: 0
            var bestW = uiW
            var bestH = uiH
            var bestHz = curMode?.refreshRate ?: 60f

            // Layer 1: Inspect Display.supportedModes for higher physical output modes (e.g. 4K on 1080p UI)
            val supported = display.supportedModes
            if (supported != null && supported.isNotEmpty()) {
                for (m in supported) {
                    val pixels = m.physicalWidth.toLong() * m.physicalHeight.toLong()
                    val bestPixels = bestW.toLong() * bestH.toLong()
                    if (pixels > bestPixels || (pixels == bestPixels && m.refreshRate > bestHz)) {
                        bestW = m.physicalWidth
                        bestH = m.physicalHeight
                        bestHz = m.refreshRate
                    }
                }
            }

            // Layer 2 & 3: System properties (sys.display-size / vendor.display-size / DisplayCompat) + sysfs
            val sysSize = probeSystemDisplaySize()
            if (sysSize != null && sysSize.first.toLong() * sysSize.second > bestW.toLong() * bestH.toLong()) {
                bestW = sysSize.first
                bestH = sysSize.second
            }

            val hdrList = ArrayList<String>(4)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                @Suppress("DEPRECATION")
                val hdrCaps = display.hdrCapabilities
                @Suppress("DEPRECATION")
                val types = hdrCaps?.supportedHdrTypes
                if (types != null) {
                    for (t in types) {
                        when (t) {
                            Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> hdrList.add("Dolby Vision")
                            Display.HdrCapabilities.HDR_TYPE_HDR10 -> hdrList.add("HDR10")
                            Display.HdrCapabilities.HDR_TYPE_HLG -> hdrList.add("HLG")
                            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                                t == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS
                            ) {
                                hdrList.add("HDR10+")
                            }
                        }
                    }
                }
            }

            val physical4k = maxOf(bestW, bestH) >= 3840 && minOf(bestW, bestH) >= 2160
            val uiIs1080p = maxOf(uiW, uiH) in 1280..1920
            // Layer 4: When TV OS / SELinux locks both Display.supportedModes and sys.display-size to 1080p UI,
            // a TV reporting HDR10/Dolby Vision/HLG or 4K HEVC hardware decode still drives a 4K video plane.
            val videoPlane4kInferred = !physical4k && uiIs1080p && (codecs.hevc4k || hdrList.isNotEmpty())
            val is4k = physical4k || videoPlane4kInferred
            val hz = bestHz.roundToInt().coerceAtLeast(1)
            val specLabel = when {
                physical4k && uiIs1080p -> "4K (${bestW}×${bestH}) @ ${hz}Hz（UI 1080p）"
                physical4k -> "4K (${bestW}×${bestH}) @ ${hz}Hz"
                videoPlane4kInferred -> "4K 视频直出 @ ${hz}Hz（UI 1080p）"
                bestW > 0 && bestH > 0 -> "${bestW}×${bestH} @ ${hz}Hz"
                else -> ""
            }
            DisplayProbeResult(specLabel = specLabel, hdrTypes = hdrList, is4k = is4k)
        } catch (_: Throwable) {
            DisplayProbeResult("", emptyList(), false)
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
