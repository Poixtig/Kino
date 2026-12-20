// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.os.Build
import org.json.JSONException
import java.io.File
import java.io.FileInputStream
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.SSLException

internal object KinoUpdateVerifyAndErrorSupport {
    @JvmStatic
    fun summarizeFailure(e: Throwable?): String {
        if (e == null) return "所有镜像与 GitHub 线路均不可达"
        if (e is SocketTimeoutException) return "连接或读取超时"
        if (e is UnknownHostException) return "DNS 解析失败，请检查网络"
        if (e is ConnectException) return "无法连接到更新服务器"
        if (e is SSLException) return "TLS/SSL 握手失败"
        if (e is JSONException) return "更新元数据解析异常"
        val msg = e.message
        if (!msg.isNullOrBlank()) {
            val clean = msg.trim()
            return if (clean.length > 48) clean.substring(0, 48) + "…" else clean
        }
        return e.javaClass.simpleName
    }

    @JvmStatic
    @Suppress("DEPRECATION")
    fun packageSignatures(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        if (Build.VERSION.SDK_INT >= 28) {
            val signingInfo = info.signingInfo
            if (signingInfo != null) {
                val certs =
                    if (signingInfo.hasMultipleSigners()) {
                        signingInfo.apkContentsSigners
                    } else {
                        signingInfo.signingCertificateHistory
                    }
                val modern = signatures(certs)
                if (modern.isNotEmpty()) return modern
            }
        }
        return signatures(info.signatures)
    }

    @JvmStatic
    fun signatures(signatures: Array<Signature>?): Set<String> {
        val result = HashSet<String>()
        if (signatures != null) {
            for (s in signatures) {
                result.add(s.toCharsString())
            }
        }
        return result
    }

    @JvmStatic
    @Throws(Exception::class)
    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(32768)
            var n = input.read(buf)
            while (n != -1) {
                digest.update(buf, 0, n)
                n = input.read(buf)
            }
        }
        val out = StringBuilder(64)
        for (b in digest.digest()) {
            out.append(String.format(Locale.ROOT, "%02x", b.toInt() and 0xff))
        }
        return out.toString()
    }

    @JvmStatic
    fun isRedirectStatus(status: Int): Boolean {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308
    }
}
