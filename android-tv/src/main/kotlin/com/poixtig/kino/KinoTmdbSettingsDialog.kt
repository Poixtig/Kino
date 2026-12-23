// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.DialogInterface
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout

/**
 * TMDB API Key & reverse-proxy configuration dialog and connectivity probe UI extracted from
 * [TvTmdbArtworkClient] with activity-destroy guards, worker error handling, and null-safe inputs.
 */
internal object KinoTmdbSettingsDialog {

    @JvmStatic
    fun probeConfiguration(apiKey: String?, apiProxy: String?): Boolean {
        val k = apiKey?.trim().orEmpty()
        if (k.isEmpty()) return false
        val ap = TvTmdbArtworkClient.normalizeProxyBase(apiProxy)
        val base = if (ap.isEmpty()) TvTmdbArtworkClient.DEFAULT_API_BASE else ap
        val bearer = TvTmdbArtworkClient.isBearerToken(k)
        val probeUrl =
            base + "/3/configuration" + if (bearer) "" else "?api_key=" + TvTmdbArtworkClient.safeUrlEncode(k)
        val res = TvTmdbArtworkClient.httpGetApiJson(probeUrl, if (bearer) k else "", 2800, 3200)
        return res != null && res.contains("\"images\"") && res.contains("secure_base_url")
    }

    @JvmStatic
    fun showSettingsDialog(a: MainActivity?, onSaved: Runnable?) {
        if (a == null || a.isFinishing || a.isDestroyed) return
        if (a.isTvDevice()) {
            com.poixtig.kino.compose.KinoComposeSystemToolModals.showTmdbSettings(a, onSaved)
            return
        }
        val body = a.vertical()
        body.clipChildren = false
        body.clipToPadding = false
        val pad = a.dp(4f)
        body.setPadding(pad, pad, pad, pad)

        val desc =
            a.text(
                "配置个人 TMDB v3 API Key（或 v4 Token）后，首页与详情页将优先拉取官方高清横版剧照与透明艺术字（ClearLogo）。内置 DoH 防 DNS 污染，反代域名可选留空。",
                13.5f,
                0xffcfcfd6.toInt(),
            )
        desc.setLineSpacing(a.dp(3f).toFloat(), 1.05f)
        body.addView(desc)
        a.gap(body, 12)

        val keyLabel = a.text("TMDB API Key / Bearer Token", 13f, MainActivity.WHITE)
        keyLabel.setTypeface(null, Typeface.BOLD)
        body.addView(keyLabel)
        a.gap(body, 6)

        val keyInput =
            buildField(a, TvTmdbArtworkClient.getApiKey(a), "留空则停用 TMDB（使用豆瓣/B站免 Key 竞速）", true)
        body.addView(
            TvQrInputHelper.wrap(a, keyInput, "TMDB API Key", false, true, false, null),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(body, 12)

        val apiProxyLabel = a.text("可选：TMDB API 反代域名", 13f, MainActivity.WHITE)
        apiProxyLabel.setTypeface(null, Typeface.BOLD)
        body.addView(apiProxyLabel)
        a.gap(body, 6)

        val apiProxyInput =
            buildField(a, TvTmdbArtworkClient.getApiProxy(a), "留空直连官方接口（内置 DoH 解析）", false)
        body.addView(
            TvQrInputHelper.wrap(a, apiProxyInput, "TMDB API 反代域名"),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(body, 12)

        val imgProxyLabel = a.text("可选：TMDB 图片反代域名", 13f, MainActivity.WHITE)
        imgProxyLabel.setTypeface(null, Typeface.BOLD)
        body.addView(imgProxyLabel)
        a.gap(body, 6)

        val imgProxyInput =
            buildField(a, TvTmdbArtworkClient.getImageProxy(a), "留空直连官方图床（内置 DoH 解析）", false)
        body.addView(
            TvQrInputHelper.wrap(a, imgProxyInput, "TMDB 图片反代域名"),
            LinearLayout.LayoutParams(-1, -2),
        )
        a.gap(body, 10)

        val testStatus = a.text("", 12.5f, TvDesignTokens.TEXT_SECONDARY)
        testStatus.visibility = View.GONE
        body.addView(testStatus)

        val testBtn =
            a.button(
                "测试连接与 DoH 解析",
                "tmdb-test-conn",
                Runnable {
                    val k = keyInput.text?.toString()?.trim().orEmpty()
                    val ap = apiProxyInput.text?.toString().orEmpty()
                    if (k.isEmpty()) {
                        testStatus.text = "请先输入 TMDB API Key 再测试"
                        testStatus.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                        testStatus.visibility = View.VISIBLE
                        return@Runnable
                    }
                    testStatus.text = "正在通过 DoH / 网络测试 TMDB 连通性…"
                    testStatus.setTextColor(TvDesignTokens.TEXT_SECONDARY)
                    testStatus.visibility = View.VISIBLE
                    val gen = a.generation
                    try {
                        a.worker.execute {
                            val ok =
                                try {
                                    probeConfiguration(k, ap)
                                } catch (_: Throwable) {
                                    false
                                }
                            a.ui?.post {
                                if (a.isFinishing || a.isDestroyed || gen != a.generation) return@post
                                testStatus.text =
                                    if (ok) {
                                        "✓ 连接成功！TMDB 配置接口响应正常"
                                    } else {
                                        "✕ 连接失败或 Key 无效，请检查 Key 或配置反代域名"
                                    }
                                testStatus.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                                testStatus.visibility = View.VISIBLE
                            }
                        }
                    } catch (_: Throwable) {
                        testStatus.text = "✕ 测试任务启动失败，请稍后重试"
                        testStatus.setTextColor(TvDesignTokens.TEXT_PRIMARY)
                        testStatus.visibility = View.VISIBLE
                    }
                },
            )
        val testLp = LinearLayout.LayoutParams(-2, a.dp(40f))
        testLp.topMargin = a.dp(4f)
        body.addView(testBtn, testLp)

        AppDialog.Builder(a)
            .setTitle("TMDB 高清剧照与官方艺术字")
            .setWide(true)
            .setView(body)
            .setPositiveButton(
                "保存",
                DialogInterface.OnClickListener { _, _ ->
                    TvTmdbArtworkClient.saveConfig(
                        a,
                        keyInput.text?.toString().orEmpty(),
                        apiProxyInput.text?.toString().orEmpty(),
                        imgProxyInput.text?.toString().orEmpty(),
                    )
                    a.toast(
                        if (TvTmdbArtworkClient.hasValidApiKey(a)) {
                            "已保存 TMDB 高清剧照与 ClearLogo 配置"
                        } else {
                            "已保存（当前未启用 TMDB Key）"
                        },
                    )
                    onSaved?.run()
                },
            )
            .setNeutralButton(
                "清空配置",
                DialogInterface.OnClickListener { _, _ ->
                    TvTmdbArtworkClient.saveConfig(a, "", "", "")
                    a.toast("已清空 TMDB 配置")
                    onSaved?.run()
                },
            )
            .setNegativeButton("取消", null)
            .show()
    }

    private fun buildField(
        a: MainActivity,
        value: String?,
        hint: String,
        password: Boolean,
    ): EditText {
        val et = EditText(a)
        et.setSingleLine(true)
        et.setTextColor(MainActivity.WHITE)
        et.setHintTextColor(0x88ffffff.toInt())
        et.textSize = 14f
        et.hint = hint
        et.inputType =
            if (password) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
        et.setPadding(a.dp(12f), a.dp(9f), a.dp(12f), a.dp(9f))
        UiCompat.setDefaultFocusHighlightEnabled(et, false)
        val applyInputBg: (Boolean) -> Unit = { focused ->
            TvSurface.applyRounded(
                et,
                if (focused) TvDesignTokens.SURFACE_GLASS_HIGH else TvDesignTokens.SURFACE_GLASS_LOW,
                a.dp(10f).toFloat(),
                if (focused) TvDesignTokens.FOCUS_RIM_WHITE else TvDesignTokens.STROKE_HAIRLINE,
                maxOf(1, a.dp(if (focused) 2f else 1f)),
            )
        }
        applyInputBg(false)
        et.setOnFocusChangeListener { _, f -> applyInputBg(f) }
        if (!value.isNullOrEmpty()) {
            et.setText(value)
            et.setSelection(value.length)
        }
        return et
    }
}
