// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Ephemeral LAN HTTP server for phone-based touch drag-and-drop reordering and renaming of TV
 * navigation modules. Mirrors the security posture of [SearchInputServer]: ephemeral random port,
 * 128-bit hex path token, 10-minute TTL, LAN-peer restriction, strict Host/Origin validation, and
 * CSP headers.
 */
internal class NavCustomizeServer @Throws(IOException::class) constructor(
    lanHost: String?,
    private val listener: Listener?,
) : Closeable {
    interface Listener {
        fun currentModules(): List<TvNavConfig.Module>
        fun onModulesSaved(updated: List<TvNavConfig.Module>)
        fun onModulesReset(defaults: List<TvNavConfig.Module>)
    }

    private val socket: ServerSocket
    private val host: String
    private val port: Int
    private val token: String
    private val expiresAtNanos: Long
    private val workers: KinoLanServerRuntime.Session
    @Volatile private var closed: Boolean = false

    init {
        host = if (lanHost.isNullOrBlank()) "127.0.0.1" else lanHost.trim()
        val rawToken = ByteArray(16)
        SecureRandom().nextBytes(rawToken)
        val tok = CharArray(32)
        for (i in rawToken.indices) {
            val v = rawToken[i].toInt() and 0xff
            tok[i * 2] = HEX_CHARS[v ushr 4]
            tok[i * 2 + 1] = HEX_CHARS[v and 0x0f]
        }
        token = String(tok)
        expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)

        val boundSocket = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        var session: KinoLanServerRuntime.Session? = null
        try {
            socket = boundSocket
            port = boundSocket.localPort
            session = KinoLanServerRuntime.openSession("nav-customize-http", 3, 0)
            workers = session
            val accept =
                Thread(
                    {
                        while (!closed) {
                            try {
                                val client = socket.accept()
                                try {
                                    workers.execute { handle(client) }
                                } catch (_: RejectedExecutionException) {
                                    try {
                                        client.close()
                                    } catch (_: IOException) {
                                    }
                                }
                            } catch (_: IOException) {
                                break
                            }
                        }
                    },
                    "nav-customize-accept",
                )
            accept.isDaemon = true
            accept.start()
        } catch (t: Throwable) {
            closed = true
            KinoLanServerRuntime.closeQuietly(boundSocket, session)
            throw t
        }
    }

    fun url(): String = "http://$host:$port/nav/$token"

    fun port(): Int = port

    private fun expired(): Boolean = closed || System.nanoTime() > expiresAtNanos

    private fun handle(client: Socket) {
        try {
            client.use { s ->
                s.soTimeout = 8000
                if (!ConfigTransferServer.isAllowedLanPeer(s.inetAddress)) {
                    writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}")
                    return
                }
                val `in` = s.getInputStream()
                val out = s.getOutputStream()
                val requestLine = ConfigTransferServer.line(`in`, 2048)
                if (requestLine.isNullOrEmpty()) return
                val parts = requestLine.split(" ")
                if (parts.size < 2) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}")
                    return
                }
                val method = parts[0].trim()
                var path = parts[1].trim()
                val q = path.indexOf('?')
                if (q >= 0) path = path.substring(0, q)

                val headers = HashMap<String, String>()
                for (i in 0 until 48) {
                    val h = ConfigTransferServer.line(`in`, 4096)
                    if (h.isNullOrEmpty()) break
                    val colon = h.indexOf(':')
                    if (colon > 0) {
                        headers[h.substring(0, colon).trim().lowercase(Locale.ROOT)] =
                            h.substring(colon + 1).trim()
                    }
                }

                if (expired()) {
                    writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}")
                    return
                }

                val expectedHost = "$host:$port"
                val reqHost = headers["host"]
                if (reqHost == null ||
                    (!reqHost.equals(expectedHost, ignoreCase = true) &&
                        !reqHost.equals("127.0.0.1:$port", ignoreCase = true) &&
                        !reqHost.equals("localhost:$port", ignoreCase = true))
                ) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}")
                    return
                }

                val base = "/nav/$token"
                if ("GET" == method && base == path) {
                    val mods = listener?.currentModules() ?: TvNavConfig.defaultModules()
                    writeHtml(out, 200, buildEditorHtml(base, TvNavConfig.toJson(mods)))
                    return
                }
                if ("GET" == method && "$base/state" == path) {
                    val mods = listener?.currentModules() ?: TvNavConfig.defaultModules()
                    writeJson(out, 200, TvNavConfig.toJson(mods))
                    return
                }
                if ("POST" == method && ("$base/save" == path || "$base/reset" == path)) {
                    val secFetch = headers["sec-fetch-site"]
                    if (secFetch != null &&
                        !"same-origin".equals(secFetch, ignoreCase = true) &&
                        !"none".equals(secFetch, ignoreCase = true)
                    ) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}")
                        return
                    }
                    val origin = headers["origin"]
                    if (origin != null) {
                        if (!origin.equals("http://$expectedHost", ignoreCase = true) &&
                            !origin.equals("http://127.0.0.1:$port", ignoreCase = true) &&
                            !origin.equals("http://localhost:$port", ignoreCase = true)
                        ) {
                            writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}")
                            return
                        }
                    } else if (!"same-origin".equals(secFetch, ignoreCase = true)) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_required\"}")
                        return
                    }
                    if (headers.containsKey("transfer-encoding")) {
                        writeJson(out, 400, "{\"ok\":false,\"error\":\"chunked_not_supported\"}")
                        return
                    }
                    var len = 0
                    val cl = headers["content-length"]
                    if (cl != null) {
                        val parsedLen = cl.trim().toIntOrNull()
                        if (parsedLen == null) {
                            writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}")
                            return
                        }
                        len = parsedLen
                    }
                    if (len < 0 || len > MAX_BODY) {
                        writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}")
                        return
                    }
                    val body = readExact(`in`, len)
                    if ("$base/reset" == path) {
                        val defs = TvNavConfig.defaultModules()
                        listener?.onModulesReset(defs)
                        writeJson(out, 200, "{\"ok\":true,\"data\":${TvNavConfig.toJson(defs)}}")
                        return
                    }
                    val parsed = TvNavConfig.parseJson(body)
                    listener?.onModulesSaved(parsed)
                    writeJson(out, 200, "{\"ok\":true,\"data\":${TvNavConfig.toJson(parsed)}}")
                    return
                }
                writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}")
            }
        } catch (_: IOException) {
        }
    }

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(socket, workers)
    }

    companion object {
        const val TTL_MS: Long = 10 * 60 * 1000L
        private const val MAX_BODY: Int = 16 * 1024
        private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()
        private const val CSP: String =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                "connect-src 'self'; frame-ancestors 'none'"

        @Throws(IOException::class)
        private fun readExact(`in`: InputStream, length: Int): String =
            KinoLanServerRuntime.readExactUtf8(`in`, length)

        @Throws(IOException::class)
        private fun writeHtml(out: OutputStream, code: Int, html: String) {
            KinoLanServerRuntime.writeResponse(
                out,
                code,
                "text/html",
                html,
                "Content-Security-Policy: $CSP\r\n",
            )
        }

        @Throws(IOException::class)
        private fun writeJson(out: OutputStream, code: Int, json: String) {
            KinoLanServerRuntime.writeResponse(out, code, "application/json", json, null)
        }

        @JvmStatic
        fun buildEditorHtml(basePath: String, initialJson: String): String {
            val safeJson = initialJson.replace("</", "<\\/")
            return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'/>" +
                "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no'/>" +
                "<title>电视导航栏自定义</title><style>" +
                "*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}" +
                "body{margin:0;padding:18px 16px 96px;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;" +
                "background:#0e121a;color:#f3f6fc;min-height:100vh}" +
                ".hdr{margin-bottom:14px}.ttl{font-size:20px;font-weight:700;margin:0 0 6px}" +
                ".sub{font-size:13px;color:#98a6bd;margin:0;line-height:1.45}" +
                ".pv{display:flex;flex-wrap:wrap;gap:6px;padding:10px 12px;border-radius:16px;" +
                "background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12);margin:14px 0}" +
                ".chip{padding:5px 11px;border-radius:999px;background:rgba(255,255,255,.10);font-size:12px;font-weight:600;color:#eef3fb}" +
                ".chip:first-child{background:#f5f7fb;color:#111622}" +
                ".list{display:flex;flex-direction:column;gap:10px;touch-action:pan-y}" +
                ".row{display:flex;align-items:center;gap:10px;padding:10px 12px;border-radius:16px;" +
                "background:rgba(255,255,255,.07);border:1px solid rgba(255,255,255,.13);transition:transform .14s,background .14s}" +
                ".row.dragging{background:rgba(90,200,250,.22);border-color:#5ac8fa;transform:scale(1.02);box-shadow:0 10px 26px rgba(0,0,0,.45)}" +
                ".grip{width:34px;height:38px;display:flex;align-items:center;justify-content:center;border-radius:10px;" +
                "background:rgba(255,255,255,.08);color:#c4d0e3;font-size:18px;cursor:grab;touch-action:none;user-select:none}" +
                ".idx{width:22px;text-align:center;font-size:12px;font-weight:700;color:#7f90aa}" +
                ".fld{flex:1;min-width:0;display:flex;flex-direction:column;gap:3px}" +
                ".inp{width:100%;height:36px;padding:0 11px;border-radius:10px;border:1px solid rgba(255,255,255,.18);" +
                "background:rgba(8,11,17,.68);color:#fff;font-size:15px;font-weight:600;outline:none}" +
                ".inp:focus{border-color:#5ac8fa;background:rgba(14,20,30,.92)}" +
                ".meta{font-size:11px;color:#8091ab}" +
                ".mv{display:flex;gap:4px;align-items:center}.mbtn{width:32px;height:32px;border-radius:9px;border:1px solid rgba(255,255,255,.14);" +
                "background:rgba(255,255,255,.08);color:#e6eefc;font-size:14px;font-weight:700}" +
                ".mbtn:active{background:rgba(255,255,255,.22)}" +
                ".vbtn{height:32px;padding:0 10px;border-radius:9px;border:1px solid rgba(255,255,255,.16);font-size:12px;font-weight:700}" +
                ".vbtn.on{background:rgba(52,211,153,.20);border-color:rgba(52,211,153,.45);color:#86efac}" +
                ".vbtn.off{background:rgba(255,255,255,.06);color:#8c9bb3}" +
                ".row.is-hidden{opacity:.58}" +
                ".bar{position:fixed;left:0;right:0;bottom:0;padding:12px 16px calc(12px + env(safe-area-inset-bottom));" +
                "background:rgba(14,18,26,.94);backdrop-filter:blur(16px);border-top:1px solid rgba(255,255,255,.12);" +
                "display:flex;gap:10px;align-items:center}" +
                ".btn{flex:1;height:44px;border-radius:12px;border:0;font-size:15px;font-weight:700}" +
                ".btn-pri{background:#f5f7fb;color:#101521}.btn-sec{flex:0 0 104px;background:rgba(255,255,255,.12);color:#e7eefb}" +
                ".toast{position:fixed;top:14px;left:50%;transform:translateX(-50%);padding:8px 16px;border-radius:999px;" +
                "background:rgba(16,185,129,.95);color:#06231a;font-size:13px;font-weight:700;opacity:0;pointer-events:none;transition:opacity .2s}" +
                ".toast.show{opacity:1}" +
                "</style></head><body>" +
                "<div class='hdr'><div class='ttl'>电视导航栏自定义</div>" +
                "<p class='sub'>按住左侧 <b>≡</b> 上下拖动排序，直接修改文本框即可更改模块名称，保存后实时同步到电视。</p></div>" +
                "<div id='pv' class='pv'></div>" +
                "<div id='list' class='list'></div>" +
                "<div id='toast' class='toast'>已同步到电视 ✓</div>" +
                "<div class='bar'><button class='btn btn-sec' id='resetBtn'>恢复默认</button>" +
                "<button class='btn btn-pri' id='saveBtn'>保存到电视</button></div>" +
                "<script>" +
                "const BASE='" +
                basePath +
                "';" +
                "let items=(" +
                safeJson +
                ").items||[];" +
                "const listEl=document.getElementById('list');" +
                "const pvEl=document.getElementById('pv');" +
                "const toastEl=document.getElementById('toast');" +
                "let toastTimer=null;" +
                "function showToast(msg,err){toastEl.textContent=msg;toastEl.style.background=err?'rgba(248,113,113,.95)':'rgba(52,211,153,.95)';toastEl.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(()=>toastEl.classList.remove('show'),2000);}" +
                "function renderPreview(){pvEl.innerHTML='';items.filter(it=>it.visible!==false).forEach(it=>{const s=document.createElement('span');s.className='chip';s.textContent=(it.label||'').trim()||it.defaultLabel;pvEl.appendChild(s);});}" +
                "function move(from,to){if(to<0||to>=items.length||from===to)return;const [x]=items.splice(from,1);items.splice(to,0,x);render();sync(false);}" +
                "function render(){listEl.innerHTML='';items.forEach((it,idx)=>{const vis=it.visible!==false;const row=document.createElement('div');row.className='row'+(vis?'':' is-hidden');row.dataset.index=idx;" +
                "const grip=document.createElement('div');grip.className='grip';grip.textContent='≡';" +
                "const num=document.createElement('div');num.className='idx';num.textContent=idx+1;" +
                "const fld=document.createElement('div');fld.className='fld';" +
                "const inp=document.createElement('input');inp.className='inp';inp.maxLength=8;inp.value=it.label;inp.placeholder=it.defaultLabel;" +
                "inp.addEventListener('input',()=>{it.label=inp.value;renderPreview();});" +
                "inp.addEventListener('blur',()=>{it.label=(inp.value||'').trim()||it.defaultLabel;inp.value=it.label;renderPreview();sync(false);});" +
                "const meta=document.createElement('div');meta.className='meta';meta.textContent='默认：'+it.defaultLabel+(it.locked?' · 常驻':'');" +
                "fld.appendChild(inp);fld.appendChild(meta);" +
                "const mv=document.createElement('div');mv.className='mv';" +
                "if(!it.locked){const vb=document.createElement('button');vb.className='vbtn '+(vis?'on':'off');vb.textContent=vis?'显示':'隐藏';" +
                "vb.onclick=()=>{it.visible=!vis;render();sync(false);};mv.appendChild(vb);}" +
                "const up=document.createElement('button');up.className='mbtn';up.textContent='↑';up.onclick=()=>move(idx,idx-1);" +
                "const dn=document.createElement('button');dn.className='mbtn';dn.textContent='↓';dn.onclick=()=>move(idx,idx+1);" +
                "mv.appendChild(up);mv.appendChild(dn);" +
                "bindDrag(grip,row,idx);" +
                "row.appendChild(grip);row.appendChild(num);row.appendChild(fld);row.appendChild(mv);listEl.appendChild(row);});renderPreview();}" +
                "function bindDrag(handle,row,startIdx){let active=false;let curIdx=startIdx;" +
                "function onStart(e){active=true;curIdx=Number(row.dataset.index);row.classList.add('dragging');if(e.cancelable)e.preventDefault();}" +
                "function onMove(e){if(!active)return;if(e.cancelable)e.preventDefault();" +
                "const y=(e.touches&&e.touches[0]?e.touches[0].clientY:e.clientY);" +
                "const rows=Array.from(listEl.children);" +
                "for(let i=0;i<rows.length;i++){const r=rows[i].getBoundingClientRect();if(y>=r.top&&y<=r.bottom&&i!==curIdx){" +
                "const [m]=items.splice(curIdx,1);items.splice(i,0,m);curIdx=i;render();" +
                "const newRow=listEl.children[curIdx];if(newRow)newRow.classList.add('dragging');break;}}}" +
                "function onEnd(){if(!active)return;active=false;Array.from(listEl.children).forEach(r=>r.classList.remove('dragging'));sync(false);}" +
                "handle.addEventListener('touchstart',onStart,{passive:false});" +
                "window.addEventListener('touchmove',onMove,{passive:false});" +
                "window.addEventListener('touchend',onEnd);" +
                "handle.addEventListener('mousedown',onStart);" +
                "window.addEventListener('mousemove',onMove);" +
                "window.addEventListener('mouseup',onEnd);}" +
                "async function sync(explicit){try{const payload={items:items.map(it=>({key:it.key,label:(it.label||'').trim()||it.defaultLabel,visible:it.visible!==false}))};" +
                "const res=await fetch(BASE+'/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});" +
                "const j=await res.json();if(j.ok){if(j.data&&j.data.items){items=j.data.items;renderPreview();}showToast(explicit?'已保存到电视 ✓':'已实时同步到电视 ✓',false);}" +
                "else showToast('同步失败：'+(j.error||'未知错误'),true);}catch(err){showToast('网络已断开，请重新扫码',true);}}" +
                "document.getElementById('saveBtn').onclick=()=>sync(true);" +
                "document.getElementById('resetBtn').onclick=async()=>{try{const res=await fetch(BASE+'/reset',{method:'POST'});const j=await res.json();if(j.ok&&j.data&&j.data.items){items=j.data.items;render();showToast('已恢复默认顺序与名称 ✓',false);}}catch(err){showToast('重置失败',true);}};" +
                "render();</script></body></html>"
        }
    }
}
