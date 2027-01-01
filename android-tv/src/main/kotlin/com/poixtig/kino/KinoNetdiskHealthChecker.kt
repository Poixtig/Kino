// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import java.util.Locale
import android.content.Context
import com.poixtig.kino.core.KinoHttpClient
import com.poixtig.kino.core.NetdiskResolveCache
import org.json.JSONObject
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * Parallel diagnostic & latency probe for Quark, UC, and Baidu netdisk accounts.
 * Strictly adheres to Kino's Monochrome Liquid-Glass TV palette (zero emojis, zero saturated colors).
 */
object KinoNetdiskHealthChecker {
    private const val CONNECT_TIMEOUT_MS = 4_500
    private const val READ_TIMEOUT_MS = 6_000
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"

    data class DriveReport(
        val key: String,
        val displayName: String,
        val loggedIn: Boolean,
        val valid: Boolean,
        val tierLabel: String,
        val latencyMs: Long,
        val detail: String,
    )

    @JvmStatic
    fun probeAll(ctx: Context): List<DriveReport> {
        val vault = NetdiskCookieSync.readVaultMap(ctx)
        val pool = com.poixtig.kino.core.KinoExecutors.racePool()
        val futures = listOf(
            pool.submit(Callable { probeQuark(vault["quark"].orEmpty()) }),
            pool.submit(Callable { probeUc(vault["uc"].orEmpty(), NetdiskResolveCache.isUcDualChannelAvailable(vault)) }),
            pool.submit(Callable { probeBaidu(vault["baidu"].orEmpty()) }),
        )
        val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(8L)
        return try {
            listOf("quark", "uc", "baidu").mapIndexed { idx, key ->
                try {
                    val f = futures[idx]
                    val remNs = deadlineNs - System.nanoTime()
                    if (remNs > 0L) {
                        f.get(remNs, TimeUnit.NANOSECONDS)
                    } else if (f.isDone && !f.isCancelled) {
                        f.get(1L, TimeUnit.MILLISECONDS)
                    } else {
                        DriveReport(key, labelFor(key), !vault[key].isNullOrBlank(), false, "超时", -1L, "节点响应超时（>8s）")
                    }
                } catch (_: java.util.concurrent.TimeoutException) {
                    DriveReport(key, labelFor(key), !vault[key].isNullOrBlank(), false, "超时", -1L, "节点响应超时（>8s）")
                } catch (_: Throwable) {
                    DriveReport(key, labelFor(key), !vault[key].isNullOrBlank(), false, "异常", -1L, "检测失败，请检查网络")
                }
            }
        } finally {
            for (f in futures) {
                f.cancel(true)
            }
        }
    }

    private fun labelFor(key: String): String = when (key) {
        "quark" -> "夸克网盘"
        "uc" -> "UC 网盘"
        "baidu" -> "百度网盘"
        else -> key
    }

    private fun probeQuark(cookie: String): DriveReport {
        if (cookie.isBlank()) {
            return DriveReport("quark", "夸克网盘", false, false, "未登录", -1L, "尚未保存 Cookie 凭据")
        }
        val res = httpGet("https://drive-pc.quark.cn/1/clouddrive/member?pr=ucpro&fr=pc", cookie, "https://pan.quark.cn/")
        if (res.code == 401 || res.code == 403) {
            return DriveReport("quark", "夸克网盘", true, false, "已失效", res.latencyMs, "HTTP ${res.code}，请重新扫码登录")
        }
        if (res.code in 200..299 && res.body.isNotEmpty()) {
            return try {
                val root = JSONObject(res.body)
                val status = root.optInt("status", 200)
                val data = root.optJSONObject("data")
                if (status == 200 && data != null) {
                    val memberType = data.optString("member_type", "").uppercase(Locale.ROOT)
                    val tier = when {
                        memberType.contains("SUPER") || memberType.contains("88") -> "SVIP / 88VIP"
                        memberType.contains("VIP") -> "VIP"
                        else -> "普通账号"
                    }
                    DriveReport("quark", "夸克网盘", true, true, tier, res.latencyMs, "凭据有效 · 首字节 ${res.latencyMs} ms")
                } else {
                    DriveReport("quark", "夸克网盘", true, false, "已失效", res.latencyMs, "账号会话已过期，请重新登录")
                }
            } catch (_: Throwable) {
                DriveReport("quark", "夸克网盘", true, true, "在线", res.latencyMs, "节点可达 · 首字节 ${res.latencyMs} ms")
            }
        }
        return DriveReport("quark", "夸克网盘", true, false, "不可达", res.latencyMs, res.error.ifEmpty { "HTTP ${res.code}" })
    }

    private fun probeUc(cookie: String, dualChannel: Boolean): DriveReport {
        if (cookie.isBlank()) {
            return DriveReport("uc", "UC 网盘", false, false, "未登录", -1L, "尚未保存 Cookie 凭据")
        }
        val res = httpGet("https://pc-api.uc.cn/1/clouddrive/member?pr=UCBrowser&fr=pc", cookie, "https://drive.uc.cn/")
        val modeTag = if (dualChannel) "双通道已就绪" else "单通道 Cookie"
        if (res.code == 401 || res.code == 403) {
            return DriveReport("uc", "UC 网盘", true, false, "已失效", res.latencyMs, "HTTP ${res.code}，请重新扫码登录")
        }
        if (res.code in 200..299 && res.body.isNotEmpty()) {
            return try {
                val root = JSONObject(res.body)
                val data = root.optJSONObject("data")
                if (root.optInt("status", 200) == 200 && data != null) {
                    val memberType = data.optString("member_type", "").uppercase(Locale.ROOT)
                    val tier = if (memberType.contains("VIP")) "VIP" else "普通账号"
                    DriveReport("uc", "UC 网盘", true, true, tier, res.latencyMs, "$modeTag · 首字节 ${res.latencyMs} ms")
                } else {
                    DriveReport("uc", "UC 网盘", true, false, "已失效", res.latencyMs, "账号会话已过期，请重新登录")
                }
            } catch (_: Throwable) {
                DriveReport("uc", "UC 网盘", true, true, "在线", res.latencyMs, "$modeTag · 首字节 ${res.latencyMs} ms")
            }
        }
        return DriveReport("uc", "UC 网盘", true, false, "不可达", res.latencyMs, res.error.ifEmpty { "HTTP ${res.code}" })
    }

    private fun probeBaidu(cookie: String): DriveReport {
        if (cookie.isBlank()) {
            return DriveReport("baidu", "百度网盘", false, false, "未登录", -1L, "尚未保存 Cookie 凭据")
        }
        val res = httpGet("https://pan.baidu.com/rest/2.0/xpan/nas?method=uinfo", cookie, "https://pan.baidu.com/")
        if (res.code == 401 || res.code == 403) {
            return DriveReport("baidu", "百度网盘", true, false, "已失效", res.latencyMs, "HTTP ${res.code}，请重新扫码登录")
        }
        if (res.code in 200..299 && res.body.isNotEmpty()) {
            return try {
                val root = JSONObject(res.body)
                if (root.optInt("errno", -1) == 0) {
                    val vip = root.optInt("vip_type", 0)
                    val tier = when (vip) {
                        2 -> "SVIP"
                        1 -> "VIP"
                        else -> "普通账号"
                    }
                    DriveReport("baidu", "百度网盘", true, true, tier, res.latencyMs, "凭据有效 · 首字节 ${res.latencyMs} ms")
                } else {
                    DriveReport("baidu", "百度网盘", true, false, "已失效", res.latencyMs, "凭据未通过校验（errno=${root.optInt("errno", -1)}）")
                }
            } catch (_: Throwable) {
                DriveReport("baidu", "百度网盘", true, true, "在线", res.latencyMs, "节点可达 · 首字节 ${res.latencyMs} ms")
            }
        }
        return DriveReport("baidu", "百度网盘", true, false, "不可达", res.latencyMs, res.error.ifEmpty { "HTTP ${res.code}" })
    }

    private data class HttpProbe(val code: Int, val latencyMs: Long, val body: String, val error: String = "")

    private fun httpGet(urlStr: String, cookie: String, referer: String): HttpProbe {
        val startNs = System.nanoTime()
        return try {
            val headers = LinkedHashMap<String, String>(3)
            headers["User-Agent"] = UA
            headers["Referer"] = referer
            headers["Cookie"] = cookie
            val resp = KinoHttpClient.get(
                url = urlStr,
                headers = headers,
                connectMs = CONNECT_TIMEOUT_MS,
                readMs = READ_TIMEOUT_MS,
                maxBytes = 32 * 1024,
                followRedirects = true,
                includeErrorBody = true,
            )
            val elapsedMs = maxOf(1L, (System.nanoTime() - startNs) / 1_000_000L)
            HttpProbe(resp.code, elapsedMs, resp.bodyString())
        } catch (t: Throwable) {
            val elapsedMs = maxOf(1L, (System.nanoTime() - startNs) / 1_000_000L)
            HttpProbe(-1, elapsedMs, "", t.javaClass.simpleName + ": " + (t.message ?: "连接失败"))
        }
    }

    @JvmStatic
    fun showDialog(a: com.poixtig.kino.core.KinoAppHost) {
        com.poixtig.kino.compose.KinoComposeNetdiskHealthModal.show(a)
    }
}
