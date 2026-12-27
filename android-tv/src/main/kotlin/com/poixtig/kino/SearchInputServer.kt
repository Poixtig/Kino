// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Collections
import java.util.HashMap
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Short-lived, token-scoped LAN HTTP server for TV search mobile QR input. Runs only while the TV
 * search page or QR dialog is open; enforces LAN peer check, Host header check, and Origin /
 * Sec-Fetch-Site CSRF guards.
 */
class SearchInputServer : Closeable {
    interface Listener {
        @Throws(Exception::class)
        fun onKeyword(keyword: String?, submitNow: Boolean)

        fun recentKeywords(): List<String> = Collections.emptyList()

        fun currentKeyword(): String = ""

        fun suggestKeywords(prefix: String): List<String> = Collections.emptyList()
    }

    @JvmField
    val socket: ServerSocket

    @JvmField
    val path: String

    private val ttlNanos: Long

    @JvmField
    @Volatile
    var expires: Long

    @JvmField
    val listener: Listener

    @JvmField
    @Volatile
    var closed: Boolean = false

    @JvmField
    val requests: KinoLanServerRuntime.Session =
        KinoLanServerRuntime.openSession("movie-search-qr", 3, 0)

    @Throws(IOException::class)
    constructor(handler: Listener) : this(
        handler,
        TimeUnit.MINUTES.toMillis(10),
        InetSocketAddress("0.0.0.0", 0),
    )

    @Throws(IOException::class)
    constructor(handler: Listener?, ttlMs: Long, bind: InetSocketAddress) {
        if (handler == null) throw IllegalArgumentException("listener required")
        listener = handler
        ttlNanos = maxOf(TimeUnit.SECONDS.toNanos(30), TimeUnit.MILLISECONDS.toNanos(ttlMs))
        expires = System.nanoTime() + ttlNanos
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        val token = StringBuilder(32)
        for (b in bytes) {
            token.append(String.format(Locale.ROOT, "%02x", b.toInt() and 255))
        }
        path = "/search/$token"
        socket = ServerSocket()
        socket.bind(bind)
        val accept = Thread(
            {
                while (!closed) {
                    try {
                        val client = socket.accept()
                        try {
                            requests.execute { serve(client) }
                        } catch (_: RejectedExecutionException) {
                            client.close()
                        }
                    } catch (_: IOException) {
                        if (!closed) close()
                    }
                }
            },
            "movie-search-qr-listener",
        )
        accept.isDaemon = true
        accept.start()
    }

    fun address(host: String): String = "http://$host:${socket.localPort}$path"

    fun port(): Int = socket.localPort

    fun expired(): Boolean = closed || System.nanoTime() >= expires

    private fun touchSession() {
        if (!closed) {
            expires = System.nanoTime() + ttlNanos
        }
    }

    fun serve(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 15000
                val input = s.getInputStream()
                val out = s.getOutputStream()
                val peer = s.inetAddress
                if (!ConfigTransferServer.isAllowedLanPeer(peer)) {
                    reply(out, 403, "text/plain", "仅允许同一局域网设备访问")
                    return
                }
                val requestLine = ConfigTransferServer.line(input, 4096)
                val first = requestLine.split(' ')
                if (first.size != 3) return
                val headers = HashMap<String, String>()
                var total = 0
                while (true) {
                    val row = ConfigTransferServer.line(input, 4096)
                    total += row.length
                    if (total > 16384) throw IOException("Header limit")
                    if (row.isEmpty()) break
                    val colon = row.indexOf(':')
                    if (colon > 0) {
                        headers[row.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            row.substring(colon + 1).trim()
                    }
                }
                val rawTarget = first[1]
                val qIdx = rawTarget.indexOf('?')
                val reqPath = if (qIdx >= 0) rawTarget.substring(0, qIdx) else rawTarget
                val rawQuery = if (qIdx >= 0) rawTarget.substring(qIdx + 1) else ""
                val isMain = reqPath == path
                val isPush = reqPath == "$path/push"
                val isState = reqPath == "$path/state"
                val isSuggest = reqPath == "$path/suggest"
                if (!isMain && !isPush && !isState && !isSuggest) {
                    reply(out, 404, "text/plain", "页面不存在")
                    return
                }
                if (expired()) {
                    reply(out, 410, "text/plain", "二维码已过期，请在电视搜索页重新扫码")
                    return
                }
                val host = headers["host"] ?: ""
                if (!isAllowedHostHeader(host, s.localAddress, socket.localPort)) {
                    reply(out, 403, "text/plain", "请使用电视屏幕上显示的扫码地址")
                    return
                }
                touchSession()
                val method = first[0]
                if ("GET" == method) {
                    if (isState) {
                        val state = JSONObject()
                        state.put("ok", true)
                        state.put("current", safeString(listener.currentKeyword()))
                        val history = JSONArray()
                        val recent = listener.recentKeywords()
                        val limit = minOf(8, recent.size)
                        for (i in 0 until limit) {
                            val item = sanitizeKeyword(recent[i])
                            if (item.isNotEmpty()) history.put(item)
                        }
                        state.put("history", history)
                        reply(out, 200, "application/json", state.toString())
                        return
                    }
                    if (isSuggest) {
                        var q = ""
                        for (pair in rawQuery.split('&')) {
                            if (pair.startsWith("q=")) {
                                q = sanitizeKeyword(URLDecoder.decode(pair.substring(2), "UTF-8"))
                                break
                            }
                        }
                        val suggestions = JSONArray()
                        val seen = LinkedHashSet<String>()
                        val qLower = q.lowercase(Locale.ROOT)
                        for (item in listener.recentKeywords()) {
                            val clean = sanitizeKeyword(item)
                            if (clean.isNotEmpty() && (qLower.isEmpty() || clean.lowercase(Locale.ROOT).contains(qLower))) {
                                if (seen.add(clean) && seen.size >= 8) break
                            }
                        }
                        if (q.isNotEmpty() && seen.size < 8) {
                            for (item in listener.suggestKeywords(q)) {
                                val clean = sanitizeKeyword(item)
                                if (clean.isNotEmpty() && seen.add(clean) && seen.size >= 8) break
                            }
                        }
                        for (sItem in seen) suggestions.put(sItem)
                        val res = JSONObject()
                        res.put("ok", true)
                        res.put("items", suggestions)
                        reply(out, 200, "application/json", res.toString())
                        return
                    }
                    if (isMain) {
                        reply(
                            out,
                            200,
                            "text/html",
                            renderPage("", safeString(listener.currentKeyword())),
                        )
                        return
                    }
                    reply(out, 405, "text/plain", "请求方式不支持")
                    return
                }
                if ("POST" != method) {
                    reply(out, 405, "text/plain", "请求方式不支持")
                    return
                }
                val secFetchSite = headers["sec-fetch-site"]
                if (secFetchSite != null &&
                    !secFetchSite.equals("same-origin", ignoreCase = true) &&
                    !secFetchSite.equals("none", ignoreCase = true)
                ) {
                    reply(out, 403, "text/plain", "跨站请求已拦截")
                    return
                }
                val origin = headers["origin"]
                if (origin != null && origin != "http://$host") {
                    reply(out, 403, "text/plain", "来源校验未通过")
                    return
                }
                if (headers.containsKey("transfer-encoding")) {
                    reply(out, 415, "text/plain", "不支持分块编码")
                    return
                }
                val contentType = headers["content-type"]?.lowercase(Locale.ROOT) ?: ""
                val isJson = contentType.startsWith("application/json")
                val isForm = contentType.startsWith("application/x-www-form-urlencoded")
                if (!isJson && !isForm) {
                    reply(out, 415, "text/plain", "请通过扫码页面提交关键词")
                    return
                }
                val length = headers["content-length"]?.toIntOrNull() ?: -1
                if (length < 0 || length > MAX_BODY_BYTES) {
                    reply(out, 413, "text/plain", "输入内容过长")
                    return
                }
                val body = ByteArray(length)
                var n = 0
                while (n < length) {
                    val got = input.read(body, n, length - n)
                    if (got < 0) throw EOFException()
                    n += got
                }
                val rawText = String(body, StandardCharsets.UTF_8)
                var keyword = ""
                val submitNow: Boolean
                val clearAction: Boolean
                if (isJson) {
                    val payload = JSONObject(rawText)
                    val mode = payload.optString("mode", "search")
                    clearAction = "clear".equals(mode, ignoreCase = true)
                    keyword =
                        if (clearAction) "" else sanitizeKeyword(payload.optString("keyword", ""))
                    submitNow =
                        !clearAction &&
                            payload.optBoolean("submit", !"sync".equals(mode, ignoreCase = true))
                } else {
                    var mode = "search"
                    for (pair in rawText.split('&')) {
                        if (pair.isEmpty()) continue
                        val kv = pair.split('=', limit = 2)
                        val k = URLDecoder.decode(kv[0], "UTF-8")
                        val v = if (kv.size == 2) URLDecoder.decode(kv[1], "UTF-8") else ""
                        if ("keyword" == k) keyword = sanitizeKeyword(v)
                        else if ("mode" == k) mode = v.trim()
                    }
                    clearAction = "clear".equals(mode, ignoreCase = true)
                    if (clearAction) keyword = ""
                    submitNow = !clearAction && !"sync".equals(mode, ignoreCase = true)
                }
                if (!clearAction && keyword.isEmpty() && submitNow) {
                    if (isJson || isPush) {
                        val err = JSONObject()
                        err.put("ok", false)
                        err.put("message", "请输入片名、演员或拼音关键词")
                        reply(out, 400, "application/json", err.toString())
                    } else {
                        reply(out, 400, "text/html", renderPage("请输入片名、演员或拼音关键词", ""))
                    }
                    return
                }
                listener.onKeyword(keyword, submitNow)
                val notice = when {
                    clearAction -> "已清空电视搜索框"
                    submitNow -> "已在电视发起搜索：「$keyword」"
                    else -> "已同步到电视搜索框：「$keyword」"
                }
                if (isJson || isPush) {
                    val res = JSONObject()
                    res.put("ok", true)
                    res.put("keyword", keyword)
                    res.put("submitted", submitNow)
                    res.put("message", notice)
                    reply(out, 200, "application/json", res.toString())
                } else {
                    reply(out, 200, "text/html", renderPage(notice, keyword))
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun renderPage(bannerMessage: String?, initialValue: String?): String {
        val chips = StringBuilder()
        val recent = listener.recentKeywords()
        if (recent.isNotEmpty()) {
            chips.append("<div class='sec'><div class='lbl'>电视最近搜索</div><div class='chips'>")
            var shown = 0
            for (item in recent) {
                val clean = sanitizeKeyword(item)
                if (clean.isEmpty()) continue
                val esc = escapeHtml(clean)
                chips.append("<button type='button' class='chip' data-kw=\"")
                    .append(esc)
                    .append("\">")
                    .append(esc)
                    .append("</button>")
                if (++shown >= 8) break
            }
            chips.append("</div></div>")
        }
        val escPath = escapeHtml(path)
        val escVal = escapeHtml(sanitizeKeyword(initialValue))
        val escMsg = escapeHtml(bannerMessage ?: "")
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>" +
            "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>" +
            "<title>电视搜索输入</title>" +
            "<style>" +
            "*{box-sizing:border-box}" +
            "body{margin:0;background:#0e0f14;color:#f5f5f7;font:16px/1.5 -apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;padding:20px}" +
            "main{max-width:480px;margin:2vh auto;background:#191b23;border:1px solid rgba(255,255,255,.09);border-radius:20px;padding:22px;box-shadow:0 18px 48px rgba(0,0,0,.45)}" +
            ".eyebrow{font-size:12px;letter-spacing:.12em;color:#7cb8ff;font-weight:600}" +
            "h1{margin:6px 0 8px;font-size:22px}" +
            "p.sub{margin:0 0 16px;color:#9ea2b0;font-size:14px}" +
            "input[type=text]{width:100%;padding:14px 16px;font-size:17px;color:#fff;background:#252834;border:1px solid rgba(255,255,255,.14);border-radius:14px;outline:none}" +
            "input[type=text]:focus{border-color:#5ac8fa;background:#2a2e3d}" +
            ".actions{display:grid;grid-template-columns:1fr 1fr;gap:10px;margin-top:14px}" +
            "button{padding:13px 14px;font-size:15px;font-weight:600;border-radius:13px;border:0;cursor:pointer}" +
            ".primary{grid-column:1/-1;background:#f5f5f7;color:#101013;font-size:16px}" +
            ".secondary{background:#282c3a;color:#e7e9f0;border:1px solid rgba(255,255,255,.1)}" +
            ".msg{margin-top:14px;padding:11px 14px;border-radius:12px;background:rgba(90,200,250,.14);color:#b7e6ff;font-size:14px;display:" +
            (if (escMsg.isEmpty()) "none" else "block") +
            "}" +
            ".sec{margin-top:18px;padding-top:14px;border-top:1px solid rgba(255,255,255,.08)}" +
            ".lbl{font-size:12.5px;color:#9ea2b0;margin-bottom:8px}" +
            ".chips{display:flex;flex-wrap:wrap;gap:8px}" +
            ".chip{padding:7px 13px;font-size:13.5px;font-weight:500;border-radius:999px;background:#262936;color:#dfe2ec;border:1px solid rgba(255,255,255,.09)}" +
            "</style></head><body><main>" +
            "<div class='eyebrow'>TV SEARCH</div>" +
            "<h1>手机输入 · 电视搜片</h1>" +
            "<p class='sub'>输入中文片名、演员或拼音，点击搜索即可同步到电视全站搜索。</p>" +
            "<form id='f' method='post' action='" +
            escPath +
            "'>" +
            "<input id='kw' name='keyword' type='text' maxlength='80' autocomplete='off' enterkeyhint='search' placeholder='输入片名，例如：三体 / 流浪地球…' value=\"" +
            escVal +
            "\" autofocus>" +
            "<input id='mode' name='mode' type='hidden' value='search'>" +
            "<div class='actions'>" +
            "<button type='submit' class='primary' data-mode='search'>立即在电视上搜索</button>" +
            "<button type='submit' class='secondary' data-mode='sync'>仅同步文字</button>" +
            "<button type='submit' class='secondary' data-mode='clear'>清空输入框</button>" +
            "</div></form>" +
            "<div id='sugSec' class='sec' style='display:none'><div class='lbl'>匹配建议</div><div id='sug' class='chips'></div></div>" +
            "<div id='msg' class='msg'>" +
            escMsg +
            "</div>" +
            chips +
            "</main><script>" +
            "(function(){" +
            "var f=document.getElementById('f'),kw=document.getElementById('kw'),md=document.getElementById('mode'),msg=document.getElementById('msg');" +
            "function show(t,err){msg.style.display='block';msg.style.background=err?'rgba(255,99,99,.16)':'rgba(90,200,250,.14)';msg.style.color=err?'#ffb8b8':'#b7e6ff';msg.textContent=t;}" +
            "function send(mode){" +
            "md.value=mode;" +
            "var val=mode==='clear'?'':kw.value;" +
            "if(mode==='clear')kw.value='';" +
            "fetch('" +
            escPath +
            "/push',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({keyword:val,mode:mode,submit:mode==='search'})})" +
            ".then(function(r){return r.json().then(function(j){return{status:r.status,body:j};});})" +
            ".then(function(x){show(x.body.message||(x.body.ok?'已发送':'发送失败'),!x.body.ok);})" +
            ".catch(function(){f.submit();});" +
            "}" +
            "var btns=f.querySelectorAll('button[data-mode]');" +
            "for(var i=0;i<btns.length;i++){(function(b){b.addEventListener('click',function(e){if(window.fetch){e.preventDefault();send(b.getAttribute('data-mode'));}});})(btns[i]);}" +
            "f.addEventListener('submit',function(e){if(window.fetch){e.preventDefault();send(md.value||'search');}});" +
            "var sugSec=document.getElementById('sugSec'),sug=document.getElementById('sug'),tSug=null;" +
            "function bindChips(root){var cs=root.querySelectorAll('.chip');for(var j=0;j<cs.length;j++){(function(c){c.addEventListener('click',function(){kw.value=c.getAttribute('data-kw')||'';send('search');});})(cs[j]);}}" +
            "bindChips(document);" +
            "kw.addEventListener('input',function(){if(!window.fetch)return;clearTimeout(tSug);var q=kw.value.trim();if(!q){sugSec.style.display='none';sug.innerHTML='';return;}tSug=setTimeout(function(){fetch('" + escPath + "/suggest?q='+encodeURIComponent(q)).then(function(r){return r.json();}).then(function(j){if(!j||!j.items||!j.items.length){sugSec.style.display='none';sug.innerHTML='';return;}sug.innerHTML='';for(var k=0;k<j.items.length;k++){var b=document.createElement('button');b.type='button';b.className='chip';b.setAttribute('data-kw',j.items[k]);b.textContent=j.items[k];sug.appendChild(b);}bindChips(sug);sugSec.style.display='block';}).catch(function(){});},180);});" +
            "})();" +
            "</script></body></html>"
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, requests)
    }

    companion object {
        const val MAX_BODY_BYTES: Int = 8192
        const val MAX_KEYWORD_CODEPOINTS: Int = 80

        @JvmStatic
        fun sanitizeKeyword(raw: String?): String {
            if (raw == null) return ""
            val sb = StringBuilder(raw.length)
            for (i in 0 until raw.length) {
                val c = raw[i]
                if (c == '\r' || c == '\n' || c == '\t') {
                    sb.append(' ')
                } else if (c.code >= 0x20 && c.code != 0x7f) {
                    sb.append(c)
                }
            }
            val trimmed = sb.toString().trim()
            if (trimmed.isEmpty()) return ""
            val count = trimmed.codePointCount(0, trimmed.length)
            if (count > MAX_KEYWORD_CODEPOINTS) {
                val end = trimmed.offsetByCodePoints(0, MAX_KEYWORD_CODEPOINTS)
                return trimmed.substring(0, end).trim()
            }
            return trimmed
        }

        private fun safeString(s: String?): String = s ?: ""

        @JvmStatic
        fun isAllowedHostHeader(hostHeader: String?, localAddress: InetAddress?, localPort: Int): Boolean {
            val raw = hostHeader?.trim().orEmpty()
            if (raw.isEmpty() || localPort <= 0) return false
            val portSuffix = ":$localPort"
            if (!raw.endsWith(portSuffix)) return false
            val hostPart = raw.substring(0, raw.length - portSuffix.length).trim().lowercase(Locale.ROOT)
            val expectedIp = localAddress?.hostAddress?.lowercase(Locale.ROOT).orEmpty()
            if (expectedIp.isNotEmpty() && (hostPart == expectedIp || hostPart == "[$expectedIp]")) {
                return true
            }
            if (hostPart == "localhost" || hostPart == "127.0.0.1" || hostPart == "[::1]") {
                return true
            }
            if (hostPart.endsWith(".local") && !hostPart.contains('/') && !hostPart.contains(' ')) {
                return true
            }
            val bare = if (hostPart.startsWith("[") && hostPart.endsWith("]")) {
                hostPart.substring(1, hostPart.length - 1)
            } else {
                hostPart
            }
            return try {
                val parsed = InetAddress.getByName(bare)
                ConfigTransferServer.isAllowedLanPeer(parsed)
            } catch (_: Throwable) {
                false
            }
        }

        @JvmStatic
        fun escapeHtml(s: String?): String = KinoLanServerRuntime.escapeHtml(s)

        @Throws(IOException::class)
        private fun reply(out: OutputStream, code: Int, type: String, body: String) {
            KinoLanServerRuntime.writeResponse(out, code, type, body, null)
        }
    }
}
