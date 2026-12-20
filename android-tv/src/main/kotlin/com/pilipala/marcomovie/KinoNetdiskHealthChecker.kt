// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.Window
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.poixtig.kino.core.NetdiskResolveCache
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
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
        val pool = com.poixtig.kino.core.KinoExecutors.newBoundedPool("kino-netdisk-probe", 3, 10L)
        return try {
            val tasks = listOf(
                Callable { probeQuark(vault["quark"].orEmpty()) },
                Callable { probeUc(vault["uc"].orEmpty(), NetdiskResolveCache.isUcDualChannelAvailable(vault)) },
                Callable { probeBaidu(vault["baidu"].orEmpty()) },
            )
            val futures = pool.invokeAll(tasks, 8, TimeUnit.SECONDS)
            listOf("quark", "uc", "baidu").mapIndexed { idx, key ->
                try {
                    val f = futures[idx]
                    if (f.isDone && !f.isCancelled) f.get()
                    else DriveReport(key, labelFor(key), !vault[key].isNullOrBlank(), false, "超时", -1L, "节点响应超时（>8s）")
                } catch (_: Throwable) {
                    DriveReport(key, labelFor(key), !vault[key].isNullOrBlank(), false, "异常", -1L, "检测失败，请检查网络")
                }
            }
        } finally {
            pool.shutdownNow()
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
                    val memberType = data.optString("member_type", "").uppercase()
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
                    val memberType = data.optString("member_type", "").uppercase()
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
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UA)
                setRequestProperty("Referer", referer)
                setRequestProperty("Cookie", cookie)
            }
            val code = conn.responseCode
            val elapsedMs = maxOf(1L, (System.nanoTime() - startNs) / 1_000_000L)
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            val body = if (stream != null) {
                BufferedInputStream(stream).use { bis ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(4096)
                    var total = 0
                    while (total < 32 * 1024) {
                        val n = bis.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    String(out.toByteArray(), StandardCharsets.UTF_8)
                }
            } else ""
            HttpProbe(code, elapsedMs, body)
        } catch (t: Throwable) {
            val elapsedMs = maxOf(1L, (System.nanoTime() - startNs) / 1_000_000L)
            HttpProbe(-1, elapsedMs, "", t.javaClass.simpleName + ": " + (t.message ?: "连接失败"))
        } finally {
            try { conn?.disconnect() } catch (_: Throwable) {}
        }
    }

    @JvmStatic
    fun showDialog(a: MainActivity) {
        if (a.isFinishing || a.isDestroyed) return
        val dialog = Dialog(a)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)

        val root = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            val pad = a.dp(24f)
            setPadding(pad, a.dp(20f), pad, a.dp(20f))
            background = GradientDrawable().apply {
                setColor(0xFF141821.toInt())
                cornerRadius = a.dp(18f).toFloat()
                setStroke(a.dp(1f), 0x33FFFFFF)
            }
        }

        val title = TextView(a).apply {
            text = "网盘账号一键体检与测速"
            setTextColor(0xFFF5F7FB.toInt())
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
        }
        root.addView(title)

        val subtitle = TextView(a).apply {
            text = "并行检测夸克 / UC / 百度 Cookie 有效性、会员状态与接口首字节延迟"
            setTextColor(0xFFA7B2C6.toInt())
            textSize = 13f
            setPadding(0, a.dp(6f), 0, a.dp(14f))
        }
        root.addView(subtitle)

        val listBox = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(listBox, LinearLayout.LayoutParams(a.dp(520f), LinearLayout.LayoutParams.WRAP_CONTENT))

        fun renderLoading() {
            listBox.removeAllViews()
            val loading = TextView(a).apply {
                text = "正在并行检测夸克、UC、百度网盘节点，请稍候..."
                setTextColor(0xFFD4D4D8.toInt())
                textSize = 14f
                setPadding(a.dp(14f), a.dp(16f), a.dp(14f), a.dp(16f))
                background = GradientDrawable().apply {
                    setColor(0x14FFFFFF)
                    cornerRadius = a.dp(12f).toFloat()
                }
            }
            listBox.addView(loading)
        }

        fun renderReports(reports: List<DriveReport>) {
            listBox.removeAllViews()
            for (r in reports) {
                val card = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(a.dp(16f), a.dp(12f), a.dp(16f), a.dp(12f))
                    background = GradientDrawable().apply {
                        setColor(if (r.valid) 0x1EFFFFFF else 0x10FFFFFF)
                        cornerRadius = a.dp(12f).toFloat()
                        setStroke(a.dp(1f), if (r.valid) 0x44FFFFFF else 0x1EFFFFFF)
                    }
                }
                val top = TextView(a).apply {
                    val statusText = when {
                        !r.loggedIn -> "未登录"
                        r.valid -> "正常 · ${r.tierLabel}"
                        else -> "异常 · ${r.tierLabel}"
                    }
                    text = "${r.displayName}    $statusText"
                    setTextColor(if (r.valid) 0xFFF5F7FB.toInt() else 0xFFA7B2C6.toInt())
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                }
                val sub = TextView(a).apply {
                    text = r.detail
                    setTextColor(0xFFA7B2C6.toInt())
                    textSize = 12.5f
                    setPadding(0, a.dp(4f), 0, 0)
                }
                card.addView(top)
                card.addView(sub)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = a.dp(10f) }
                listBox.addView(card, lp)
            }
        }

        fun runProbe() {
            renderLoading()
            Thread({
                val reports = probeAll(a.applicationContext)
                if (!a.isFinishing && !a.isDestroyed && dialog.isShowing) {
                    a.runOnUiThread {
                        if (!a.isFinishing && !a.isDestroyed && dialog.isShowing) {
                            renderReports(reports)
                        }
                    }
                }
            }, "kino-netdisk-health").apply {
                isDaemon = true
                start()
            }
        }

        val btnRow = LinearLayout(a).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, a.dp(8f), 0, 0)
        }
        val retryBtn = Button(a).apply {
            text = "重新体检"
            setTextColor(0xFFF5F7FB.toInt())
            textSize = 13.5f
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(0x24FFFFFF)
                cornerRadius = a.dp(10f).toFloat()
            }
            setPadding(a.dp(18f), a.dp(8f), a.dp(18f), a.dp(8f))
            setOnClickListener { runProbe() }
        }
        val closeBtn = Button(a).apply {
            text = "关闭"
            setTextColor(0xFF14161B.toInt())
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            isFocusable = true
            background = GradientDrawable().apply {
                setColor(0xFFF5F7FB.toInt())
                cornerRadius = a.dp(10f).toFloat()
            }
            setPadding(a.dp(22f), a.dp(8f), a.dp(22f), a.dp(8f))
            setOnClickListener { dialog.dismiss() }
        }
        val retryLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = a.dp(10f)
        }
        btnRow.addView(retryBtn, retryLp)
        btnRow.addView(closeBtn)
        root.addView(btnRow)

        dialog.setContentView(root)
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
        closeBtn.requestFocus()
        runProbe()
    }
}
