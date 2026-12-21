// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayInputStream
import java.net.URI
import java.util.Locale
import java.util.regex.Pattern

/**
 * Loads the configured playback page, applies config sniff rules & ad-host blocking, injects
 * optional click scripts & cookies, observes media requests, and preserves playback headers.
 */
class WebResolver(
    activity: Activity,
    address: String,
    headers: Map<String, String>?,
    sniffRules: List<Cms.SniffRule>?,
    adHosts: List<String>?,
    clickJs: String?,
    listener: Listener,
) {
    interface Listener {
        fun media(url: String, headers: Map<String, String>)
        fun failed(reason: String)
    }

    @JvmField val view: WebView?
    @JvmField val main: Handler = Handler(Looper.getMainLooper())
    @JvmField val callback: Listener = listener
    @JvmField val initial: MutableMap<String, String> =
        if (headers == null) LinkedHashMap() else LinkedHashMap(headers)
    @JvmField val origin: String = address
    @JvmField val rules: List<Cms.SniffRule> =
        if (sniffRules == null) emptyList() else ArrayList(sniffRules)
    @JvmField val ads: List<String> = if (adHosts == null) emptyList() else ArrayList(adHosts)
    @JvmField val clickScript: String = clickJs?.trim() ?: ""
    @JvmField var scriptExecuted: Boolean = false
    @JvmField var stopped: Boolean = false

    constructor(
        activity: Activity,
        address: String,
        headers: Map<String, String>?,
        listener: Listener,
    ) : this(activity, address, headers, emptyList(), emptyList(), "", listener)

    private open inner class Api21Client : WebViewClient() {
        override fun shouldInterceptRequest(
            web: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val url = request.url.toString()
            if (isBlockedAdUrl(url, ads)) return emptyResponse()
            if (isMedia(url, origin, rules)) found(url, request.requestHeaders)
            return null
        }

        override fun onPageFinished(web: WebView, url: String) {
            runPageScripts(url)
            scan()
        }

        override fun shouldOverrideUrlLoading(web: WebView, r: WebResourceRequest): Boolean {
            val url = r.url.toString()
            if (isDirectStreamScheme(url)) {
                found(url, r.requestHeaders)
                return true
            }
            return !Cms.isHttp(url)
        }
    }

    private inner class Api26Client : Api21Client() {
        override fun onRenderProcessGone(
            web: WebView,
            detail: RenderProcessGoneDetail,
        ): Boolean {
            if (!stopped) {
                stop()
                callback.failed("网页渲染进程已重启，请重试解析。")
            }
            return true
        }
    }

    init {
        var created: WebView? = null
        try {
            created = WebView(activity)
            val settings = created.settings
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.mediaPlaybackRequiresUserGesture = false
            settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            val customUa = headerIgnoreCase(headers, "User-Agent")
            if (!customUa.isNullOrEmpty()) {
                settings.userAgentString = customUa
            }
            try {
                val cm = CookieManager.getInstance()
                cm.setAcceptCookie(true)
                cm.setAcceptThirdPartyCookies(created, true)
                val initialCookie = headerIgnoreCase(headers, "Cookie")
                if (!initialCookie.isNullOrEmpty()) {
                    for (piece in initialCookie.split(";")) {
                        val trimmed = piece.trim()
                        if (trimmed.isNotEmpty()) cm.setCookie(address, trimmed)
                    }
                    cm.flush()
                }
            } catch (_: Throwable) {
            }
            created.webViewClient =
                if (Build.VERSION.SDK_INT >= 26) Api26Client() else Api21Client()
        } catch (unavailable: Throwable) {
            AppLog.w("WebResolver", "System WebView unavailable", unavailable)
            if (created != null) {
                try {
                    created.destroy()
                } catch (_: Throwable) {
                }
                created = null
            }
        }
        view = created
        if (view == null) {
            stopped = true
            main.post { callback.failed("当前系统缺少 WebView 组件，无法网页嗅探此播放地址。") }
        } else {
            main.postDelayed(
                {
                    if (!stopped) {
                        callback.failed("页面未返回可直接播放的视频。可在下方网页完成登录或验证，再重试。")
                    }
                },
                30_000L,
            )
            if (headers != null) {
                view.loadUrl(address, headers)
            } else {
                view.loadUrl(address)
            }
        }
    }

    fun view(): WebView? = view

    internal fun runPageScripts(pageUrl: String?) {
        val wv = view
        if (stopped || wv == null || scriptExecuted) return
        val combined = StringBuilder()
        if (clickScript.isNotEmpty()) {
            combined.append(clickScript).append(";\n")
        }
        for (rule in rules) {
            if (rule != null &&
                !rule.script.isNullOrBlank() &&
                rule.matchesHost(pageUrl)
            ) {
                combined.append(rule.script.trim()).append(";\n")
            }
        }
        if (combined.isEmpty()) return
        scriptExecuted = true
        val js = "try{$combined}catch(e){}"
        main.postDelayed(
            {
                if (!stopped && view != null) {
                    view.evaluateJavascript(js, null)
                }
            },
            600L,
        )
    }

    internal fun scan() {
        val wv = view
        if (stopped || wv == null) return
        if (Build.VERSION.SDK_INT >= 19) {
            wv.evaluateJavascript(
                "(function(){var u=[];" +
                    "document.querySelectorAll('video,audio,source').forEach(function(v){var s=v.currentSrc||v.src;if(s)u.push(s);});" +
                    "return JSON.stringify(u);})()",
            ) { value ->
                if (stopped || view == null) return@evaluateJavascript
                try {
                    val decoded = JSONTokener(value).nextValue()
                    val urls = JSONArray(decoded.toString())
                    for (i in 0 until urls.length()) {
                        val u = urls.optString(i)
                        if ((Cms.isHttp(u) || isDirectStreamScheme(u)) &&
                            !STATIC_ASSET_PATTERN.matcher(u).matches()
                        ) {
                            found(u, emptyMap())
                            return@evaluateJavascript
                        }
                    }
                } catch (_: Exception) {
                }
                main.postDelayed({ scan() }, 1500L)
            }
        }
    }

    internal fun found(url: String, captured: Map<String, String>?) {
        main.post {
            val wv = view
            if (stopped || wv == null) return@post
            val headers = LinkedHashMap(initial)
            if (captured != null) headers.putAll(captured)
            headers.remove("Host")
            headers.remove("host")
            headers.remove("Range")
            headers.remove("range")
            headers["User-Agent"] = wv.settings.userAgentString
            if (!headers.containsKey("Referer") && !headers.containsKey("referer")) {
                headers["Referer"] = wv.url ?: origin
            }
            try {
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrEmpty()) headers["Cookie"] = cookie
            } catch (_: Throwable) {
            }
            stop()
            callback.media(url, headers)
        }
    }

    fun stop() {
        if (stopped) return
        stopped = true
        main.removeCallbacksAndMessages(null)
        val wv = view ?: return
        wv.stopLoading()
        wv.loadUrl("about:blank")
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.destroy()
    }

    companion object {
        private val RX_QUERY_OR_HASH = Pattern.compile("[?#]")
        private val MEDIA_EXT_PATTERN =
            Pattern.compile("(?i).*\\.(m3u8|mp4|mpd|flv|m4v|webm|mkv|m4a|mp3|aac)([?&#].*)?$")
        private val STATIC_ASSET_PATTERN =
            Pattern.compile(
                "(?i).*\\.(html?|css|js|mjs|json|xml|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|eot|map)([?&#].*)?$",
            )
        private val EMBEDDED_URL_PARAM_PATTERN =
            Pattern.compile("(?i)[?&](?:url|v|play|src|redirect|link|next)=https?(?::|%3a)")

        private fun emptyResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

        private fun headerIgnoreCase(headers: Map<String, String>?, key: String): String? {
            if (headers == null) return null
            for ((k, v) in headers) {
                if (key.equals(k, ignoreCase = true)) return v
            }
            return null
        }

        @JvmStatic
        internal fun extractHost(url: String?): String {
            if (url.isNullOrEmpty()) return ""
            return try {
                URI(url).host?.lowercase(Locale.ROOT) ?: ""
            } catch (_: Exception) {
                ""
            }
        }

        @JvmStatic
        internal fun isDirectStreamScheme(url: String?): Boolean {
            if (url == null) return false
            val lower = url.lowercase(Locale.ROOT)
            return lower.startsWith("rtmp://") || lower.startsWith("rtsp://")
        }

        @JvmStatic
        internal fun isBlockedAdUrl(url: String?, adHosts: List<String>?): Boolean {
            if (url == null || adHosts.isNullOrEmpty()) return false
            val host = extractHost(url)
            if (host.isEmpty()) return false
            for (item in adHosts) {
                if (item == null) continue
                var pattern = item.trim().lowercase(Locale.ROOT)
                if (pattern.isEmpty()) continue
                if (pattern.startsWith("*.")) pattern = pattern.substring(2)
                if (host == pattern || host.endsWith(".$pattern")) {
                    return true
                }
            }
            return false
        }

        @JvmStatic
        @JvmOverloads
        internal fun isMedia(
            url: String?,
            pageUrl: String? = "",
            rules: List<Cms.SniffRule>? = emptyList(),
        ): Boolean {
            if (url.isNullOrEmpty()) return false
            if (isDirectStreamScheme(url)) return true
            if (!Cms.isHttp(url)) return false

            // Apply matching host SniffRule exclude & regex first.
            var matchedCustomRegex = false
            if (!rules.isNullOrEmpty()) {
                for (rule in rules) {
                    if (rule == null || !rule.matchesHost(pageUrl)) continue
                    for (ex in rule.exclude) {
                        if (matchesSafeRegex(ex, url)) return false
                    }
                    for (rx in rule.regex) {
                        if (matchesSafeRegex(rx, url)) {
                            matchedCustomRegex = true
                            break
                        }
                    }
                }
            }
            if (matchedCustomRegex) return true

            // Reject query-embedded wrapper URLs (e.g. player.php?url=https://cdn.example/a.m3u8)
            // and static assets.
            if (EMBEDDED_URL_PARAM_PATTERN.matcher(url).find()) return false
            if (STATIC_ASSET_PATTERN.matcher(url).matches()) return false

            if (MEDIA_EXT_PATTERN.matcher(url).matches() ||
                RX_QUERY_OR_HASH.split(url, 2)[0].lowercase(Locale.ROOT).endsWith(".iso")
            ) {
                return true
            }
            val lower = url.lowercase(Locale.ROOT)
            return lower.contains("/video/tos/") ||
                lower.contains("mime=video") ||
                lower.contains("index.m3u8") ||
                lower.contains("master.m3u8") ||
                lower.contains("playlist.m3u8")
        }

        private fun matchesSafeRegex(regex: String?, target: String): Boolean {
            if (regex.isNullOrBlank()) return false
            return try {
                Pattern.compile(regex).matcher(target).find()
            } catch (_: Exception) {
                target.contains(regex)
            }
        }
    }
}
