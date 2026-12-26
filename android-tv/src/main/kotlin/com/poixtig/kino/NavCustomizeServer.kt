// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoLanServerRuntime
import java.io.Closeable
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Ephemeral LAN HTTP server enabling touch drag-and-drop ordering, visibility toggling,
 * and renaming of TV navigation modules from a companion phone browser.
 * Enforces ephemeral port binding, 128-bit hex path token, 10-minute TTL, LAN-only peers,
 * strict Host/Origin/Sec-Fetch-Site checks, and locked-down CSP headers.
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

    private val host: String = lanHost?.trim().orEmpty().ifEmpty { "127.0.0.1" }
    private val token: String = generateHexToken()
    private val expiresAtNanos: Long = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS)
    private val serverSocket: ServerSocket
    private val port: Int
    private val workers: KinoLanServerRuntime.Session
    @Volatile private var closed: Boolean = false

    init {
        val bound = ServerSocket(0, 8, InetAddress.getByName("0.0.0.0"))
        var pool: KinoLanServerRuntime.Session? = null
        try {
            serverSocket = bound
            port = bound.localPort
            pool = KinoLanServerRuntime.openSession("nav-customize-http", 3, 0)
            workers = pool
            startAcceptLoop()
        } catch (err: Throwable) {
            closed = true
            KinoLanServerRuntime.closeQuietly(bound, pool)
            throw err
        }
    }

    fun url(): String = "http://$host:$port/nav/$token"

    fun port(): Int = port

    override fun close() {
        closed = true
        KinoLanServerRuntime.closeQuietly(serverSocket, workers)
    }

    private fun isExpired(): Boolean = closed || System.nanoTime() > expiresAtNanos

    private fun startAcceptLoop() {
        val acceptThread = Thread(
            {
                while (!closed) {
                    val client =
                        try {
                            serverSocket.accept()
                        } catch (_: IOException) {
                            break
                        }
                    try {
                        workers.execute { serveClient(client) }
                    } catch (_: RejectedExecutionException) {
                        try {
                            client.close()
                        } catch (_: IOException) {
                        }
                    }
                }
            },
            "nav-customize-accept",
        )
        acceptThread.isDaemon = true
        acceptThread.start()
    }

    private fun serveClient(client: Socket) {
        try {
            client.use { sock ->
                sock.soTimeout = SOCKET_TIMEOUT_MS
                val out = sock.getOutputStream()
                if (!ConfigTransferServer.isAllowedLanPeer(sock.inetAddress)) {
                    writeJson(out, 403, errorJson("lan_only"))
                    return
                }
                val input = sock.getInputStream()
                val reqLine = ConfigTransferServer.line(input, 2048)
                if (reqLine.isNullOrEmpty()) return
                val parts = reqLine.split(' ')
                if (parts.size < 2) {
                    writeJson(out, 400, errorJson("bad_request"))
                    return
                }

                val method = parts[0].trim()
                val path = parts[1].trim().substringBefore('?')
                val headers = readHeaders(input)

                if (isExpired()) {
                    writeJson(out, 410, errorJson("expired"))
                    return
                }
                if (!isAllowedHost(headers["host"])) {
                    writeJson(out, 403, errorJson("host_mismatch"))
                    return
                }

                val basePath = "/nav/$token"
                when {
                    method == "GET" && path == basePath -> {
                        val mods = listener?.currentModules() ?: TvNavConfig.defaultModules()
                        writeHtml(out, 200, buildEditorHtml(basePath, TvNavConfig.toJson(mods)))
                    }
                    method == "GET" && path == "$basePath/state" -> {
                        val mods = listener?.currentModules() ?: TvNavConfig.defaultModules()
                        writeJson(out, 200, TvNavConfig.toJson(mods))
                    }
                    method == "POST" && (path == "$basePath/save" || path == "$basePath/reset") -> {
                        handlePost(path, basePath, headers, input, out)
                    }
                    else -> writeJson(out, 404, errorJson("not_found"))
                }
            }
        } catch (_: IOException) {
        }
    }

    @Throws(IOException::class)
    private fun handlePost(
        path: String,
        basePath: String,
        headers: Map<String, String>,
        input: java.io.InputStream,
        out: OutputStream,
    ) {
        val csrfError = validateCsrfHeaders(headers)
        if (csrfError != null) {
            writeJson(out, 403, errorJson(csrfError))
            return
        }
        if ("transfer-encoding" in headers) {
            writeJson(out, 400, errorJson("chunked_not_supported"))
            return
        }
        val contentLength =
            headers["content-length"]?.let { raw ->
                raw.trim().toIntOrNull() ?: run {
                    writeJson(out, 400, errorJson("bad_length"))
                    return
                }
            } ?: 0
        if (contentLength !in 0..MAX_BODY_BYTES) {
            writeJson(out, 413, errorJson("payload_too_large"))
            return
        }

        val body = KinoLanServerRuntime.readExactUtf8(input, contentLength)
        if (path == "$basePath/reset") {
            val defaults = TvNavConfig.defaultModules()
            listener?.onModulesReset(defaults)
            writeJson(out, 200, "{\"ok\":true,\"data\":${TvNavConfig.toJson(defaults)}}")
            return
        }
        val parsed = TvNavConfig.parseJson(body)
        listener?.onModulesSaved(parsed)
        writeJson(out, 200, "{\"ok\":true,\"data\":${TvNavConfig.toJson(parsed)}}")
    }

    private fun readHeaders(input: java.io.InputStream): Map<String, String> {
        val headers = HashMap<String, String>(16)
        repeat(MAX_HEADER_LINES) {
            val line = ConfigTransferServer.line(input, 4096)
            if (line.isNullOrEmpty()) return headers
            val sep = line.indexOf(':')
            if (sep > 0) {
                val key = line.substring(0, sep).trim().lowercase(Locale.ROOT)
                headers[key] = line.substring(sep + 1).trim()
            }
        }
        return headers
    }

    private fun isAllowedHost(reqHost: String?): Boolean {
        if (reqHost == null) return false
        return reqHost.equals("$host:$port", ignoreCase = true) ||
            reqHost.equals("127.0.0.1:$port", ignoreCase = true) ||
            reqHost.equals("localhost:$port", ignoreCase = true)
    }

    private fun validateCsrfHeaders(headers: Map<String, String>): String? {
        val secFetch = headers["sec-fetch-site"]
        if (secFetch != null &&
            !secFetch.equals("same-origin", ignoreCase = true) &&
            !secFetch.equals("none", ignoreCase = true)
        ) {
            return "cross_site"
        }
        val origin = headers["origin"]
        if (origin != null) {
            val allowed =
                origin.equals("http://$host:$port", ignoreCase = true) ||
                    origin.equals("http://127.0.0.1:$port", ignoreCase = true) ||
                    origin.equals("http://localhost:$port", ignoreCase = true)
            if (!allowed) return "origin_mismatch"
        } else if (!secFetch.equals("same-origin", ignoreCase = true)) {
            return "origin_required"
        }
        return null
    }

    companion object {
        const val TTL_MS: Long = 10 * 60 * 1000L
        private const val SOCKET_TIMEOUT_MS: Int = 8_000
        private const val MAX_HEADER_LINES: Int = 48
        private const val MAX_BODY_BYTES: Int = 16 * 1024
        private const val HEX_DIGITS: String = "0123456789abcdef"
        private const val CSP_HEADER: String =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; " +
                "connect-src 'self'; frame-ancestors 'none'"

        private fun generateHexToken(): String {
            val raw = ByteArray(16)
            SecureRandom().nextBytes(raw)
            val chars = CharArray(32)
            for (i in raw.indices) {
                val b = raw[i].toInt() and 0xFF
                chars[i * 2] = HEX_DIGITS[b ushr 4]
                chars[i * 2 + 1] = HEX_DIGITS[b and 0x0F]
            }
            return String(chars)
        }

        private fun errorJson(code: String): String = "{\"ok\":false,\"error\":\"$code\"}"

        @Throws(IOException::class)
        private fun writeHtml(out: OutputStream, status: Int, html: String) {
            KinoLanServerRuntime.writeResponse(
                out,
                status,
                "text/html",
                html,
                "Content-Security-Policy: $CSP_HEADER\r\n",
            )
        }

        @Throws(IOException::class)
        private fun writeJson(out: OutputStream, status: Int, json: String) {
            KinoLanServerRuntime.writeResponse(out, status, "application/json", json, null)
        }

        @JvmStatic
        fun buildEditorHtml(basePath: String, initialJson: String): String {
            val escapedJson = initialJson.replace("</", "<\\/")
            return """<!doctype html><html lang="zh-CN"><head><meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no"/>
<title>电视导航栏自定义</title><style>
*{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
body{margin:0;padding:18px 16px 96px;font-family:-apple-system,BlinkMacSystemFont,'PingFang SC','Microsoft YaHei',sans-serif;background:#0e0e11;color:#f5f5f7;min-height:100vh}
.hdr{margin-bottom:14px}.ttl{font-size:20px;font-weight:700;margin:0 0 6px}
.sub{font-size:13px;color:#a1a1aa;margin:0;line-height:1.45}
.pv{display:flex;flex-wrap:wrap;gap:6px;padding:10px 12px;border-radius:16px;background:rgba(255,255,255,.06);border:1px solid rgba(255,255,255,.12);margin:14px 0}
.chip{padding:5px 11px;border-radius:999px;background:rgba(255,255,255,.10);font-size:12px;font-weight:600;color:#f5f5f7}
.chip:first-child{background:#f5f5f7;color:#0e0e11}
.list{display:flex;flex-direction:column;gap:10px;touch-action:pan-y}
.row{display:flex;align-items:center;gap:10px;padding:10px 12px;border-radius:16px;background:#16161a;border:1px solid rgba(255,255,255,.12);transition:transform .14s,background .14s}
.row.dragging{background:#232329;border-color:#f5f5f7;transform:scale(1.02);box-shadow:0 10px 26px rgba(0,0,0,.5)}
.grip{width:34px;height:38px;display:flex;align-items:center;justify-content:center;border-radius:10px;background:rgba(255,255,255,.08);color:#d4d4d8;font-size:18px;cursor:grab;touch-action:none;user-select:none}
.idx{width:22px;text-align:center;font-size:12px;font-weight:700;color:#8e8e93}
.fld{flex:1;min-width:0;display:flex;flex-direction:column;gap:3px}
.inp{width:100%;height:36px;padding:0 11px;border-radius:10px;border:1px solid rgba(255,255,255,.16);background:#0e0e11;color:#f5f5f7;font-size:15px;font-weight:600;outline:none}
.inp:focus{border-color:#f5f5f7;background:#1e1e22}
.meta{font-size:11px;color:#8e8e93}
.mv{display:flex;gap:4px;align-items:center}
.mbtn{width:32px;height:32px;border-radius:9px;border:1px solid rgba(255,255,255,.14);background:rgba(255,255,255,.08);color:#f5f5f7;font-size:14px;font-weight:700}
.mbtn:active{background:rgba(255,255,255,.22)}
.vbtn{height:32px;padding:0 10px;border-radius:9px;border:1px solid rgba(255,255,255,.16);font-size:12px;font-weight:700}
.vbtn.on{background:rgba(52,211,153,.20);border-color:rgba(52,211,153,.45);color:#86efac}
.vbtn.off{background:rgba(255,255,255,.06);color:#8e8e93}
.row.is-hidden{opacity:.58}
.bar{position:fixed;left:0;right:0;bottom:0;padding:12px 16px calc(12px + env(safe-area-inset-bottom));background:rgba(14,14,17,.94);backdrop-filter:blur(16px);border-top:1px solid rgba(255,255,255,.12);display:flex;gap:10px;align-items:center}
.btn{flex:1;height:44px;border-radius:12px;border:0;font-size:15px;font-weight:700}
.btn-pri{background:#f5f5f7;color:#0e0e11}.btn-sec{flex:0 0 104px;background:rgba(255,255,255,.12);color:#f5f5f7}
.toast{position:fixed;top:14px;left:50%;transform:translateX(-50%);padding:8px 16px;border-radius:999px;background:rgba(16,185,129,.95);color:#06231a;font-size:13px;font-weight:700;opacity:0;pointer-events:none;transition:opacity .2s}
.toast.show{opacity:1}
</style></head><body>
<div class="hdr"><div class="ttl">电视导航栏自定义</div>
<p class="sub">按住左侧 <b>≡</b> 上下拖动排序，直接修改文本框即可更改模块名称，保存后实时同步到电视。</p></div>
<div id="pv" class="pv"></div>
<div id="list" class="list"></div>
<div id="toast" class="toast">已同步到电视 ✓</div>
<div class="bar"><button class="btn btn-sec" id="resetBtn">恢复默认</button>
<button class="btn btn-pri" id="saveBtn">保存到电视</button></div>
<script>
const BASE='$basePath';
let items=($escapedJson).items||[];
const listEl=document.getElementById('list');
const pvEl=document.getElementById('pv');
const toastEl=document.getElementById('toast');
let toastTimer=null;
function showToast(msg,err){toastEl.textContent=msg;toastEl.style.background=err?'rgba(248,113,113,.95)':'rgba(52,211,153,.95)';toastEl.classList.add('show');clearTimeout(toastTimer);toastTimer=setTimeout(()=>toastEl.classList.remove('show'),2000);}
function renderPreview(){pvEl.innerHTML='';items.filter(it=>it.visible!==false).forEach(it=>{const s=document.createElement('span');s.className='chip';s.textContent=(it.label||'').trim()||it.defaultLabel;pvEl.appendChild(s);});}
function move(from,to){if(to<0||to>=items.length||from===to)return;const[x]=items.splice(from,1);items.splice(to,0,x);render();sync(false);}
function render(){listEl.innerHTML='';items.forEach((it,idx)=>{const vis=it.visible!==false;const row=document.createElement('div');row.className='row'+(vis?'':' is-hidden');row.dataset.index=idx;
const grip=document.createElement('div');grip.className='grip';grip.textContent='≡';
const num=document.createElement('div');num.className='idx';num.textContent=idx+1;
const fld=document.createElement('div');fld.className='fld';
const inp=document.createElement('input');inp.className='inp';inp.maxLength=8;inp.value=it.label;inp.placeholder=it.defaultLabel;
inp.addEventListener('input',()=>{it.label=inp.value;renderPreview();});
inp.addEventListener('blur',()=>{it.label=(inp.value||'').trim()||it.defaultLabel;inp.value=it.label;renderPreview();sync(false);});
const meta=document.createElement('div');meta.className='meta';meta.textContent='默认：'+it.defaultLabel+(it.locked?' · 常驻':'');
fld.appendChild(inp);fld.appendChild(meta);
const mv=document.createElement('div');mv.className='mv';
if(!it.locked){const vb=document.createElement('button');vb.className='vbtn '+(vis?'on':'off');vb.textContent=vis?'显示':'隐藏';
vb.onclick=()=>{it.visible=!vis;render();sync(false);};mv.appendChild(vb);}
const up=document.createElement('button');up.className='mbtn';up.textContent='↑';up.onclick=()=>move(idx,idx-1);
const dn=document.createElement('button');dn.className='mbtn';dn.textContent='↓';dn.onclick=()=>move(idx,idx+1);
mv.appendChild(up);mv.appendChild(dn);
bindDrag(grip,row,idx);
row.appendChild(grip);row.appendChild(num);row.appendChild(fld);row.appendChild(mv);listEl.appendChild(row);});renderPreview();}
function bindDrag(handle,row,startIdx){let active=false;let curIdx=startIdx;
function onStart(e){active=true;curIdx=Number(row.dataset.index);row.classList.add('dragging');if(e.cancelable)e.preventDefault();}
function onMove(e){if(!active)return;if(e.cancelable)e.preventDefault();
const y=(e.touches&&e.touches[0]?e.touches[0].clientY:e.clientY);
const rows=Array.from(listEl.children);
for(let i=0;i<rows.length;i++){const r=rows[i].getBoundingClientRect();if(y>=r.top&&y<=r.bottom&&i!==curIdx){
const[m]=items.splice(curIdx,1);items.splice(i,0,m);curIdx=i;render();
const newRow=listEl.children[curIdx];if(newRow)newRow.classList.add('dragging');break;}}}
function onEnd(){if(!active)return;active=false;Array.from(listEl.children).forEach(r=>r.classList.remove('dragging'));sync(false);}
handle.addEventListener('touchstart',onStart,{passive:false});
window.addEventListener('touchmove',onMove,{passive:false});
window.addEventListener('touchend',onEnd);
handle.addEventListener('mousedown',onStart);
window.addEventListener('mousemove',onMove);
window.addEventListener('mouseup',onEnd);}
async function sync(explicit){try{const payload={items:items.map(it=>({key:it.key,label:(it.label||'').trim()||it.defaultLabel,visible:it.visible!==false}))};
const res=await fetch(BASE+'/save',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});
const j=await res.json();if(j.ok){if(j.data&&j.data.items){items=j.data.items;renderPreview();}showToast(explicit?'已保存到电视 ✓':'已实时同步到电视 ✓',false);}
else showToast('同步失败：'+(j.error||'未知错误'),true);}catch(err){showToast('网络已断开，请重新扫码',true);}}
document.getElementById('saveBtn').onclick=()=>sync(true);
document.getElementById('resetBtn').onclick=async()=>{try{const res=await fetch(BASE+'/reset',{method:'POST'});const j=await res.json();if(j.ok&&j.data&&j.data.items){items=j.data.items;render();showToast('已恢复默认顺序与名称 ✓',false);}}catch(err){showToast('重置失败',true);}};
render();</script></body></html>"""
        }
    }
}
