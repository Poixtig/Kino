// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.media

import java.util.Locale
import android.os.Build
import com.poixtig.kino.core.KinoJsonCodec
import org.json.JSONObject
import java.security.SecureRandom
import java.util.UUID

/**
 * Dual-engine fault-tolerant bridge to the native Rust streaming data plane (`libkino_stream_core.so`).
 *
 * Safety invariants:
 * - Lazy `System.loadLibrary` wrapped in `try/catch (Throwable)`; missing or incompatible `.so`
 *   silently disables the Rust path and falls back to Java `MediaDiskCache`.
 * - Every native JNI entry point in Rust is guarded by `catch_unwind`, so panics never abort the JVM.
 * - Per-boot random `_rs_token` authenticates every loopback request on `127.0.0.1:<ephemeralPort>`.
 */
object KinoRustStreamEngine {

    private const val LIB_NAME = "kino_stream_core"
    private const val PATH_PREFIX = "/rstream/"
    private const val TOKEN_PARAM = "_rs_token"

    data class RustDiagSnapshot(
        val sid: String,
        val provider: String,
        val modeCode: String,
        val bitrateKbps: Long,
        val rateBytesPerSec: Long,
        val host: String,
        val sliceBytes: Int,
        val lanes: Int,
        val ttfbMs: Long,
        val retries: Int,
        val cacheHitPercent: Int,
        val contentLength: Long = -1L,
    )

    @Volatile private var loadAttempted = false
    @Volatile private var nativeLoaded = false
    @Volatile private var serverPort = -1
    @Volatile private var bootToken: String = ""
    @Volatile private var circuitBroken = false

    @JvmStatic
    private external fun nativeStartEngine(authToken: String, is32Bit: Boolean): Int

    @JvmStatic
    private external fun nativeRegisterSession(
        sid: String,
        url: String,
        headersJson: String,
        fallbackUrl: String,
        fallbackHeadersJson: String,
        bitrateBps: Long,
        is32Bit: Boolean,
    ): Boolean

    @JvmStatic
    private external fun nativeCancelSession(sid: String)

    @JvmStatic
    private external fun nativeUpdateBitrate(sid: String, bitrateBps: Long)

    @JvmStatic
    private external fun nativeTotalUpstreamBytes(): Long

    @JvmStatic
    private external fun nativeSnapshotSessionJson(sid: String): String?

    @JvmStatic
    private external fun nativeRegisterIsoSession(
        sid: String,
        url: String,
        headersJson: String,
        extentsJson: String,
        rawIsoLength: Long,
        totalLength: Long,
        bdav192: Boolean,
        injectPat: Boolean,
        isBdmv: Boolean,
        mimeType: String,
        bitrateBps: Long,
        is32Bit: Boolean,
        dvP7ToP81: Boolean,
    ): Boolean

    @JvmStatic
    private external fun nativeConvertDvRpuP7ToP81(nalu: ByteArray): ByteArray?

    private fun is32BitProcess(): Boolean {
        return try {
            !android.os.Process.is64Bit()
        } catch (_: Throwable) {
            val abis64 = Build.SUPPORTED_64_BIT_ABIS
            if (abis64 != null) abis64.isEmpty() else true
        }
    }

    private fun generateBootToken(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val sb = StringBuilder(32)
        for (b in bytes) {
            sb.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xFF))
        }
        return sb.toString()
    }

    @Synchronized
    private fun ensureStarted(): Boolean {
        if (circuitBroken) return false
        if (serverPort > 0 && nativeLoaded) return true
        if (!loadAttempted) {
            loadAttempted = true
            nativeLoaded = try {
                System.loadLibrary(LIB_NAME)
                true
            } catch (_: Throwable) {
                false
            }
        }
        if (!nativeLoaded) return false
        if (bootToken.isEmpty()) {
            bootToken = generateBootToken()
        }
        return try {
            val port = nativeStartEngine(bootToken, is32BitProcess())
            if (port in 1..65535) {
                serverPort = port
                true
            } else {
                circuitBroken = true
                false
            }
        } catch (_: Throwable) {
            circuitBroken = true
            false
        }
    }

    @JvmStatic
    fun isAvailable(): Boolean = ensureStarted()

    @JvmStatic
    fun isRustStreamUrl(url: String?): Boolean {
        if (url == null || !url.contains("127.0.0.1")) return false
        if (url.contains(PATH_PREFIX)) return true
        return url.contains("/iso/") && url.contains("$TOKEN_PARAM=")
    }

    @JvmStatic
    fun extractSid(url: String?): String? {
        if (url == null) return null
        val rIdx = url.indexOf(PATH_PREFIX)
        if (rIdx >= 0) {
            val start = rIdx + PATH_PREFIX.length
            val qIdx = url.indexOf('?', start)
            val sid = if (qIdx > start) url.substring(start, qIdx) else url.substring(start)
            return sid.takeIf { it.isNotEmpty() && !it.contains('/') }
        }
        val isoIdx = url.indexOf("/iso/")
        if (isoIdx >= 0 && url.contains("$TOKEN_PARAM=")) {
            val start = isoIdx + 5
            val slash = url.indexOf('/', start)
            val qIdx = url.indexOf('?', start)
            val end = when {
                slash > start && qIdx > start -> minOf(slash, qIdx)
                slash > start -> slash
                qIdx > start -> qIdx
                else -> url.length
            }
            val sid = url.substring(start, end)
            return sid.takeIf { it.isNotEmpty() }
        }
        return null
    }

    private fun headersToJson(headers: Map<String, String>?): String {
        if (headers == null || headers.isEmpty()) return "{}"
        val obj = JSONObject()
        for ((k, v) in headers) {
            if (k.isNotEmpty()) {
                runCatching { obj.put(k, v) }
            }
        }
        return obj.toString()
    }

    /**
     * Registers a netdisk/direct URL with the Rust engine and returns the authenticated loopback URL,
     * or `null` if unavailable/failed (caller must fall back to Java `MediaDiskCache`).
     */
    @JvmStatic
    fun register(
        url: String,
        headers: Map<String, String>?,
        fallbackUrl: String?,
        fallbackHeaders: Map<String, String>?,
        bitrateBps: Long = 0L,
    ): String? {
        if (!ensureStarted()) return null
        val sid = UUID.randomUUID().toString().replace("-", "").substring(0, 16)
        return try {
            val ok = nativeRegisterSession(
                sid,
                url,
                headersToJson(headers),
                fallbackUrl ?: "",
                headersToJson(fallbackHeaders),
                bitrateBps.coerceAtLeast(0L),
                is32BitProcess(),
            )
            if (ok && serverPort > 0) {
                "http://127.0.0.1:$serverPort$PATH_PREFIX$sid?$TOKEN_PARAM=$bootToken"
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun registerIsoSession(
        sid: String,
        url: String,
        headers: Map<String, String>?,
        extentsJson: String,
        rawIsoLength: Long,
        totalLength: Long,
        bdav192: Boolean,
        injectPat: Boolean,
        isBdmv: Boolean,
        mimeType: String,
        virtualName: String,
        bitrateBps: Long = 0L,
        dvP7ToP81: Boolean = true,
    ): String? {
        if (sid.isEmpty() || totalLength <= 0L || extentsJson.isEmpty()) return null
        if (!ensureStarted()) return null
        return try {
            val ok = nativeRegisterIsoSession(
                sid,
                url,
                headersToJson(headers),
                extentsJson,
                rawIsoLength.coerceAtLeast(0L),
                totalLength,
                bdav192,
                injectPat,
                isBdmv,
                mimeType.ifEmpty { "video/mp2t" },
                bitrateBps.coerceAtLeast(0L),
                is32BitProcess(),
                dvP7ToP81,
            )
            if (ok && serverPort > 0) {
                "http://127.0.0.1:$serverPort/iso/$sid/$virtualName?$TOKEN_PARAM=$bootToken"
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun cancelSessionById(sid: String?) {
        if (sid.isNullOrEmpty() || !nativeLoaded || serverPort <= 0) return
        runCatching { nativeCancelSession(sid) }
    }

    @JvmStatic
    fun cancelSessionByUrl(url: String?) {
        val sid = extractSid(url) ?: return
        cancelSessionById(sid)
    }

    @JvmStatic
    fun updateBitrateByUrl(url: String?, bitrateBps: Long) {
        val sid = extractSid(url) ?: return
        if (!nativeLoaded || serverPort <= 0 || bitrateBps <= 0L) return
        runCatching { nativeUpdateBitrate(sid, bitrateBps) }
    }

    @JvmStatic
    fun convertDvRpuP7ToP81(nalu: ByteArray): ByteArray? {
        if (nalu.size < 16) return null
        if (!ensureStarted()) return null
        return try {
            nativeConvertDvRpuP7ToP81(nalu)
        } catch (_: Throwable) {
            null
        }
    }

    @JvmStatic
    fun totalUpstreamBytes(): Long {
        if (!nativeLoaded || serverPort <= 0) return 0L
        return try {
            nativeTotalUpstreamBytes().coerceAtLeast(0L)
        } catch (_: Throwable) {
            0L
        }
    }

    @JvmStatic
    fun snapshotSessionDiag(sid: String?): RustDiagSnapshot? {
        if (sid.isNullOrEmpty() || !nativeLoaded || serverPort <= 0) return null
        val raw = try {
            nativeSnapshotSessionJson(sid)
        } catch (_: Throwable) {
            null
        } ?: return null
        val j = KinoJsonCodec.parseObjectOrNull(raw) ?: return null
        return RustDiagSnapshot(
            sid = KinoJsonCodec.optSafeString(j, "sid", sid),
            provider = KinoJsonCodec.optSafeString(j, "provider", "rust-http"),
            modeCode = KinoJsonCodec.optSafeString(j, "mode_code", "B"),
            bitrateKbps = j.optLong("bitrate_kbps", 0L),
            rateBytesPerSec = j.optLong("rate_bytes_per_sec", 0L),
            host = KinoJsonCodec.optSafeString(j, "host", ""),
            sliceBytes = j.optInt("slice_bytes", 1024 * 1024),
            lanes = j.optInt("lanes", 8),
            ttfbMs = j.optLong("ttfb_ms", 0L),
            retries = j.optInt("retries", 0),
            cacheHitPercent = j.optInt("cache_hit_percent", 0),
            contentLength = j.optLong("content_length", -1L),
        )
    }

    @JvmStatic
    fun sessionContentLengthByUrl(url: String?): Long {
        val sid = extractSid(url) ?: return -1L
        return snapshotSessionDiag(sid)?.contentLength ?: -1L
    }
}
