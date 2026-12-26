// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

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
 * Headless/inline WebView media sniffer: loads a playback page with configured headers and cookies,
 * blocks ad hosts, runs optional page/click scripts, inspects network requests and DOM media nodes,
 * and returns the resolved stream URL along with preserved playback headers.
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
    @JvmField val clickScript: String = clickJs?.trim().orEmpty()
    @JvmField var scriptExecuted: Boolean = false
    @JvmField var stopped: Boolean = false

    constructor(
        activity: Activity,
        address: String,
        headers: Map<String, String>?,
        listener: Listener,
    ) : this(activity, address, headers, emptyList(), emptyList(), "", listener)

    private open inner class SniffClient : WebViewClient() {
        override fun shouldInterceptRequest(
            web: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val reqUrl = request.url.toString()
            if (isBlockedAdUrl(reqUrl, ads)) return blankResponse()
            if (isMedia(reqUrl, origin, rules)) found(reqUrl, request.requestHeaders)
            return null
        }

        override fun onPageFinished(web: WebView, url: String) {
            runPageScripts(url)
            scan()
        }

        override fun shouldOverrideUrlLoading(web: WebView, request: WebResourceRequest): Boolean {
            val target = request.url.toString()
            if (isDirectStreamScheme(target)) {
                found(target, request.requestHeaders)
                return true
            }
            return !Cms.isHttp(target)
        }
    }

    private inner class ResilientSniffClient : SniffClient() {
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
        val created = createConfiguredWebView(activity, address, headers)
        view = created
        if (created == null) {
            stopped = true
            main.post { callback.failed("当前系统缺少 WebView 组件，无法网页嗅探此播放地址。") }
        } else {
            main.postDelayed(
                {
                    if (!stopped) {
                        callback.failed("页面未返回可直接播放的视频。可在下方网页完成登录或验证，再重试。")
                    }
                },
                RESOLVE_TIMEOUT_MS,
            )
            if (headers != null) {
                created.loadUrl(address, headers)
            } else {
                created.loadUrl(address)
            }
        }
    }

    fun view(): WebView? = view

    internal fun runPageScripts(pageUrl: String?) {
        val wv = view
        if (stopped || wv == null || scriptExecuted) return

        val scriptParts = ArrayList<String>()
        if (clickScript.isNotEmpty()) scriptParts.add(clickScript)
        for (rule in rules) {
            val ruleJs = rule.script?.trim()
            if (!ruleJs.isNullOrEmpty() && rule.matchesHost(pageUrl)) {
                scriptParts.add(ruleJs)
            }
        }
        if (scriptParts.isEmpty()) return

        scriptExecuted = true
        val wrappedJs = "try{${scriptParts.joinToString(";\n")};}catch(e){}"
        main.postDelayed(
            {
                if (!stopped && view != null) {
                    view.evaluateJavascript(wrappedJs, null)
                }
            },
            SCRIPT_DELAY_MS,
        )
    }

    internal fun scan() {
        val wv = view
        if (stopped || wv == null) return
        wv.evaluateJavascript(DOM_MEDIA_SCAN_JS) { rawResult ->
            if (stopped || view == null) return@evaluateJavascript
            try {
                val decoded = JSONTokener(rawResult).nextValue()
                val candidates = JSONArray(decoded.toString())
                for (i in 0 until candidates.length()) {
                    val url = candidates.optString(i)
                    if ((Cms.isHttp(url) || isDirectStreamScheme(url)) &&
                        !STATIC_ASSET_REGEX.matches(url)
                    ) {
                        found(url, emptyMap())
                        return@evaluateJavascript
                    }
                }
            } catch (_: Exception) {
            }
            main.postDelayed({ scan() }, SCAN_INTERVAL_MS)
        }
    }

    internal fun found(url: String, captured: Map<String, String>?) {
        main.post {
            val wv = view
            if (stopped || wv == null) return@post
            val resolvedHeaders = LinkedHashMap(initial)
            if (captured != null) resolvedHeaders.putAll(captured)
            resolvedHeaders.remove("Host")
            resolvedHeaders.remove("host")
            resolvedHeaders.remove("Range")
            resolvedHeaders.remove("range")
            resolvedHeaders["User-Agent"] = wv.settings.userAgentString
            if (!resolvedHeaders.containsKey("Referer") && !resolvedHeaders.containsKey("referer")) {
                resolvedHeaders["Referer"] = wv.url ?: origin
            }
            try {
                val cookie = CookieManager.getInstance().getCookie(url)
                if (!cookie.isNullOrEmpty()) resolvedHeaders["Cookie"] = cookie
            } catch (_: Throwable) {
            }
            stop()
            callback.media(url, resolvedHeaders)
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

    private fun createConfiguredWebView(
        activity: Activity,
        address: String,
        headers: Map<String, String>?,
    ): WebView? {
        var instance: WebView? = null
        return try {
            instance = WebView(activity)
            instance.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                findHeaderIgnoreCase(headers, "User-Agent")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { userAgentString = it }
            }
            seedCookies(instance, address, findHeaderIgnoreCase(headers, "Cookie"))
            instance.webViewClient =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    ResilientSniffClient()
                } else {
                    SniffClient()
                }
            instance
        } catch (err: Throwable) {
            AppLog.w("WebResolver", "System WebView unavailable", err)
            if (instance != null) {
                try {
                    instance.destroy()
                } catch (_: Throwable) {
                }
            }
            null
        }
    }

    private fun seedCookies(webView: WebView, address: String, cookieHeader: String?) {
        try {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(webView, true)
            if (!cookieHeader.isNullOrEmpty()) {
                for (segment in cookieHeader.split(';')) {
                    val trimmed = segment.trim()
                    if (trimmed.isNotEmpty()) cm.setCookie(address, trimmed)
                }
                cm.flush()
            }
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val RESOLVE_TIMEOUT_MS: Long = 30_000L
        private const val SCRIPT_DELAY_MS: Long = 600L
        private const val SCAN_INTERVAL_MS: Long = 1_500L

        private const val DOM_MEDIA_SCAN_JS: String =
            "(function(){var u=[];" +
                "document.querySelectorAll('video,audio,source').forEach(function(v){var s=v.currentSrc||v.src;if(s)u.push(s);});" +
                "return JSON.stringify(u);})()"

        private val QUERY_OR_FRAGMENT = Regex("[?#]")
        private val MEDIA_EXT_REGEX =
            Regex("(?i).*\\.(m3u8|mp4|mpd|flv|m4v|webm|mkv|m4a|mp3|aac)([?&#].*)?$")
        private val STATIC_ASSET_REGEX =
            Regex("(?i).*\\.(html?|css|js|mjs|json|xml|png|jpe?g|gif|webp|svg|ico|woff2?|ttf|otf|eot|map)([?&#].*)?$")
        private val WRAPPER_URL_PARAM_REGEX =
            Regex("(?i)[?&](?:url|v|play|src|redirect|link|next)=https?(?::|%3a)")

        private fun blankResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

        private fun findHeaderIgnoreCase(headers: Map<String, String>?, target: String): String? =
            headers?.entries?.firstOrNull { it.key.equals(target, ignoreCase = true) }?.value

        @JvmStatic
        internal fun extractHost(url: String?): String {
            if (url.isNullOrEmpty()) return ""
            return try {
                URI(url).host?.lowercase(Locale.ROOT).orEmpty()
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
            for (rawPattern in adHosts) {
                val pattern = rawPattern.trim().lowercase(Locale.ROOT).removePrefix("*.")
                if (pattern.isEmpty()) continue
                if (host == pattern || host.endsWith(".$pattern")) return true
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

            var matchedRuleRegex = false
            if (!rules.isNullOrEmpty()) {
                for (rule in rules) {
                    if (!rule.matchesHost(pageUrl)) continue
                    if (rule.exclude.any { matchesRulePattern(it, url) }) return false
                    if (rule.regex.any { matchesRulePattern(it, url) }) {
                        matchedRuleRegex = true
                    }
                }
            }
            if (matchedRuleRegex) return true

            if (WRAPPER_URL_PARAM_REGEX.containsMatchIn(url)) return false
            if (STATIC_ASSET_REGEX.matches(url)) return false

            val pathPart = url.split(QUERY_OR_FRAGMENT, limit = 2)[0].lowercase(Locale.ROOT)
            if (MEDIA_EXT_REGEX.matches(url) || pathPart.endsWith(".iso")) return true

            val lower = url.lowercase(Locale.ROOT)
            return lower.contains("/video/tos/") ||
                lower.contains("mime=video") ||
                lower.contains("index.m3u8") ||
                lower.contains("master.m3u8") ||
                lower.contains("playlist.m3u8")
        }

        private fun matchesRulePattern(pattern: String?, target: String): Boolean {
            if (pattern.isNullOrBlank()) return false
            return try {
                Pattern.compile(pattern).matcher(target).find()
            } catch (_: Exception) {
                target.contains(pattern)
            }
        }
    }
}
