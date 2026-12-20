// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.regex.Pattern
import javax.net.ssl.SSLException

/** User-facing categories contain no URLs, response bodies or account tokens. */
internal object PlaybackFailure {
    private val LOGIN_REQUIRED: Pattern = Pattern.compile(
        "未登[录錄]|尚未授[权權]|^[扫掃][码碼]登[录錄][。！!\\s]*$" +
            "|(?:[请請](?:先|重新)?|需要|必[须須]|重新)(?:使用手机|使用手機|手机|手機)?(?:[扫掃][码碼]|登[录錄]|授[权權])" +
            "|(?:登[录錄](?:状态|狀態)?|凭据|憑據|cookie|token|授[权權])\\s*(?:已[经經]?)?(?:[过過]期|失效|[无無]效|缺失|不存在|[为為]空)" +
            "|(?:login|log[ -]?in|sign[ -]?in|authentication) (?:is )?required" +
            "|(?:please|must) (?:log[ -]?in|sign[ -]?in)|not (?:logged|signed) in" +
            "|(?:invalid|expired|missing) (?:cookie|token|credentials?)\\b" +
            "|(?:cookie|token|credentials?) (?:has |is )?(?:expired|invalid|missing)\\b",
        Pattern.CASE_INSENSITIVE,
    )

    @JvmStatic
    fun requiresNetdiskLogin(message: String?): Boolean =
        message != null && LOGIN_REQUIRED.matcher(message).find()

    @JvmStatic
    fun unresolvedAddress(netdisk: Boolean, emptyUrl: Boolean): String =
        if (emptyUrl) {
            if (netdisk) "网盘线路没有返回播放地址，可重试或切换线路" else "当前线路未返回有效播放地址，请切换其他线路"
        } else {
            if (netdisk) "网盘线路返回的地址无法直接播放，可重试或切换线路" else "来源返回的播放协议暂不支持，请切换其他线路"
        }

    @JvmStatic
    fun decoderFallback(code: Int): Boolean =
        code in 4001..4005 || code == 5001 || code == 5002

    @JvmStatic
    fun isContainerOrDecoderFatal(code: Int): Boolean = code in 3000 until 6000

    @JvmStatic
    fun isTlsError(error: Throwable?): Boolean {
        var cur = error
        var depth = 0
        while (cur != null && depth < 16) {
            if (cur is SSLException || cur is CertificateException || cur is CertPathValidatorException) {
                return true
            }
            val cls = cur.javaClass.name
            if (cls.contains("SSLHandshake") || cls.contains("CertPathValidator") || cls.contains("TrustAnchor")) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    @JvmStatic
    @JvmOverloads
    fun message(code: Int, http: Int, tlsError: Boolean = false): String = when {
        tlsError -> "HTTPS 安全证书或 TLS 握手失败（旧系统证书链可能不支持此源），请切换其他线路或检查电视系统时间。"
        http == 401 || http == 403 -> "服务拒绝访问。可能是登录、权限或临时链接失效，请刷新线路或检查账号。"
        http == 404 || http == 410 -> "播放链接已失效或内容不存在，请刷新线路。"
        code in 2000 until 3000 -> "媒体连接失败。请检查网络或刷新线路重试。"
        code in 3000 until 4000 -> "返回的数据无法识别为可播放媒体，请尝试其他线路。"
        code in 4000 until 5000 -> "当前设备与解码组件无法处理这段媒体。可尝试其他编码或较低清晰度的版本。"
        code in 5000 until 6000 -> "音频解码或输出失败。请尝试其他音轨或播放器。"
        code in 6000 until 7000 -> "内容授权不可用，请检查服务授权与设备支持。"
        else -> "播放失败，请刷新重试或选择其他线路。"
    }

    /**
     * Computes the silent 1-time VOD startup timeout fallback window in milliseconds.
     * Returns 0 when auto-fallback should not run (live TV, BD-ISO directory parsing, or already attempted).
     */
    @JvmStatic
    fun vodStartupFallbackTimeoutMs(
        isLive: Boolean,
        isIso: Boolean,
        isNetdisk: Boolean,
        alreadyAttempted: Boolean,
    ): Long {
        if (isLive || isIso || alreadyAttempted) return 0L
        return if (isNetdisk) 10_000L else 6_000L
    }
}
