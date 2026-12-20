// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.RemoteInputServer.FieldSpec
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder

internal object KinoRemoteInputHttpAndHtmlSupport {
    @JvmStatic
    fun sanitizeInput(raw: String?, multiline: Boolean, numericPin: Boolean, maxChars: Int): String {
        if (raw == null) return ""
        val limit = maxOf(1, maxChars)
        val sb = StringBuilder(minOf(raw.length, limit))
        var i = 0
        while (i < raw.length && sb.length < limit) {
            val c = raw[i]
            if (numericPin) {
                if (c in '0'..'9') sb.append(c)
                i++
                continue
            }
            if (c == '\r') {
                i++
                continue
            }
            if (c == '\n') {
                if (multiline) sb.append('\n') else sb.append(' ')
            } else if (c == '\t') {
                sb.append(' ')
            } else if (c.code >= 0x20 && c.code != 0x7f) {
                sb.append(c)
            }
            i++
        }
        return sb.toString().trim()
    }

    @JvmStatic
    fun sanitizeFileName(raw: String?): String {
        if (raw == null) return "live.txt"
        var s = raw.trim()
        val slash = maxOf(s.lastIndexOf('/'), s.lastIndexOf('\\'))
        if (slash >= 0) s = s.substring(slash + 1)
        val sb = StringBuilder(minOf(s.length, 80))
        var i = 0
        while (i < s.length && sb.length < 80) {
            val c = s[i]
            if (c.code >= 0x20 &&
                c.code != 0x7f &&
                c != '<' &&
                c != '>' &&
                c != ':' &&
                c != '"' &&
                c != '|' &&
                c != '?' &&
                c != '*'
            ) {
                sb.append(c)
            }
            i++
        }
        var out = sb.toString().trim()
        while (out.contains("..")) out = out.replace("..", ".")
        while (out.startsWith(".")) out = out.substring(1)
        return if (out.isEmpty()) "live.txt" else out
    }

    @JvmStatic
    fun renderPage(
        spec: FieldSpec,
        hasFileUpload: Boolean,
        maxFileBytes: Int,
        notice: String?,
    ): String {
        val escTitle = SearchInputServer.escapeHtml(spec.title)
        val escHint =
            SearchInputServer.escapeHtml(
                if (spec.hint.isEmpty()) "在此输入或粘贴内容，点击发送到电视" else spec.hint,
            )
        val escVal = SearchInputServer.escapeHtml(spec.initialValue)
        val escNotice = SearchInputServer.escapeHtml(notice ?: "")
        val fieldHtml =
            if (spec.multiline) {
                "<textarea id=txt name=text rows=5 maxlength=" +
                    spec.maxChars +
                    " placeholder='" +
                    escHint +
                    "'>" +
                    escVal +
                    "</textarea>"
            } else {
                val inputType =
                    if (spec.password) "password" else if (spec.numericPin) "tel" else "text"
                val extra =
                    if (spec.numericPin) {
                        " inputmode=numeric pattern='[0-9]*'"
                    } else {
                        " autocomplete=off autocapitalize=off spellcheck=false"
                    }
                "<input id=txt name=text type=" +
                    inputType +
                    extra +
                    " maxlength=" +
                    spec.maxChars +
                    " value='" +
                    escVal +
                    "' placeholder='" +
                    escHint +
                    "'>"
            }
        val escFileHint =
            SearchInputServer.escapeHtml(
                if (spec.fileHint.isEmpty()) {
                    "支持选择手机本地 TXT / JSON / M3U / M3U8 文件直接导入电视（最大 8MB）"
                } else {
                    spec.fileHint
                },
            )
        var uploadSectionHtml = ""
        var uploadScript = ""
        if (hasFileUpload) {
            uploadSectionHtml =
                "<div class=sep><span>或从手机导入本地文件</span></div>" +
                    "<label class=pick for=file id=pickLbl>" +
                    "<span class=pick-ico>+</span>" +
                    "<span class=pick-txt><b id=fname>选择文件（TXT / JSON / M3U / M3U8）</b>" +
                    "<small>" +
                    escFileHint +
                    "</small></span>" +
                    "</label>" +
                    "<input id=file type=file style='position:absolute;width:1px;height:1px;opacity:0;overflow:hidden'>" +
                    "<div class=row><button class=acc type=button id=upBtn disabled>上传并导入到电视</button></div>" +
                    "<div id=fmsg></div>"
            uploadScript =
                "var fi=document.getElementById('file'),ub=document.getElementById('upBtn')," +
                    "fn=document.getElementById('fname'),fm=document.getElementById('fmsg'),selFile=null;" +
                    "function fmtSize(n){return n<1024?n+' B':n<1048576?(n/1024).toFixed(1)+' KB':(n/1048576).toFixed(2)+' MB';}" +
                    "function doUpload(){if(!selFile)return;if(selFile.size>" +
                    maxFileBytes +
                    "){fm.className='err';fm.textContent='文件超过 8MB 限制';return;}" +
                    "ub.disabled=true;fm.className='';fm.textContent='正在上传并解析 '+selFile.name+'…';" +
                    "fetch((location.pathname.replace(/\\/+$/,''))+'/upload?name='+encodeURIComponent(selFile.name),{method:'POST',headers:{'Content-Type':'application/octet-stream'},body:selFile})" +
                    ".then(function(r){return r.json().then(function(d){return {ok:r.ok&&d.ok,msg:d.message,err:d.error};});})" +
                    ".then(function(res){ub.disabled=false;if(res.ok){fm.textContent='✓ '+(res.msg||'导入成功');selFile=null;if(fi)fi.value='';fn.textContent='继续选择其他文件（TXT / JSON / M3U / M3U8）';ub.disabled=true;}" +
                    "else{fm.className='err';fm.textContent=res.err||'导入失败';}})" +
                    ".catch(function(){ub.disabled=false;fm.className='err';fm.textContent='连接已断开，请重新扫描电视二维码';});}" +
                    "if(fi){fi.onchange=function(){selFile=fi.files&&fi.files[0]?fi.files[0]:null;" +
                    "if(selFile){fn.textContent=selFile.name+'（'+fmtSize(selFile.size)+'）';ub.disabled=false;fm.className='';fm.textContent='已选择文件，点击下方按钮立即导入';}" +
                    "else{fn.textContent='选择文件（TXT / JSON / M3U / M3U8）';ub.disabled=true;}};}" +
                    "if(ub){ub.onclick=doUpload;}"
        }
        val subCopy =
            if (hasFileUpload) {
                "手机输入/粘贴直播源网址，或直接选择本地 TXT / JSON / M3U 文件上传到电视。仅限同一局域网有效。"
            } else {
                "手机输入或粘贴内容后，将实时填入电视端当前输入框。仅限同一局域网有效。"
            }
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8>" +
            "<meta name=viewport content='width=device-width,initial-scale=1,maximum-scale=1'>" +
            "<title>" +
            escTitle +
            " · Kino</title><style>" +
            "body{margin:0;background:#0e1118;color:#f5f7fb;font:16px -apple-system,BlinkMacSystemFont,sans-serif;padding:22px}" +
            "main{max-width:520px;margin:3vh auto;background:#171c26;border:1px solid rgba(255,255,255,.12);border-radius:20px;padding:22px}" +
            "h1{margin:0 0 6px;font-size:22px}p.sub{margin:0 0 16px;font-size:13.5px;color:#9aa8bc;line-height:1.5}" +
            "input,textarea{box-sizing:border-box;width:100%;border:1px solid rgba(255,255,255,.16);border-radius:14px;padding:14px;font:inherit;background:#0f131b;color:#fff;outline:none;resize:vertical}" +
            "input:focus,textarea:focus{border-color:#4ea1ff}" +
            ".row{display:flex;gap:10px;margin-top:14px}" +
            "button{flex:1;border:0;border-radius:14px;padding:14px;font:600 15px inherit;cursor:pointer}" +
            "button:disabled{opacity:.42;cursor:not-allowed}" +
            ".pri{background:#f5f7fb;color:#0e1118}.sec{background:#252c3b;color:#d6e0ee;flex:0 0 auto;padding:14px 18px}" +
            ".acc{background:#0a84ff;color:#fff}" +
            ".sep{display:flex;align-items:center;gap:12px;margin:20px 0 14px;color:#7e8da3;font-size:12.5px}" +
            ".sep:before,.sep:after{content:'';flex:1;height:1px;background:rgba(255,255,255,.12)}" +
            ".pick{display:flex;align-items:center;gap:12px;padding:14px 16px;border-radius:14px;border:1.5px dashed rgba(96,165,250,.48);background:rgba(10,132,255,.08);cursor:pointer}" +
            ".pick-ico{font-size:24px;line-height:1}.pick-txt{display:flex;flex-direction:column;gap:3px;min-width:0}" +
            ".pick-txt b{font-size:14.5px;color:#f5f7fb;word-break:break-all}.pick-txt small{font-size:12px;color:#9aa8bc;line-height:1.4}" +
            "#msg,#fmsg{margin-top:12px;font-size:13.5px;min-height:20px;color:#5eead4}" +
            ".err{color:#fca5a5!important}" +
            "</style><main><h1>" +
            escTitle +
            "</h1><p class=sub>" +
            subCopy +
            "</p>" +
            "<form id=f method=post action='./push'>" +
            fieldHtml +
            "<div class=row><button class=pri type=submit>发送到电视</button>" +
            "<button class=sec type=button id=clr>清空</button></div></form>" +
            "<div id=msg>" +
            escNotice +
            "</div>" +
            uploadSectionHtml +
            "</main><script>" +
            "var f=document.getElementById('f'),t=document.getElementById('txt'),m=document.getElementById('msg');" +
            "function send(clear){m.className='';m.textContent=clear?'正在清空…':'正在发送…';" +
            "fetch((location.pathname.replace(/\\/+$/,''))+'/push',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({text:clear?'':t.value,clear:!!clear})})" +
            ".then(function(r){return r.json().then(function(d){return {ok:r.ok&&d.ok,err:d.error};});})" +
            ".then(function(res){if(res.ok){m.textContent=clear?'✓ 已清空电视输入框':'✓ 已发送到电视';if(clear)t.value='';}" +
            "else{m.className='err';m.textContent=res.err||'发送失败';}})" +
            ".catch(function(){m.className='err';m.textContent='连接已断开，请重新扫描电视二维码';});}" +
            "f.onsubmit=function(e){e.preventDefault();send(false);};" +
            "document.getElementById('clr').onclick=function(){send(true);};" +
            uploadScript +
            "if(t){t.focus();}" +
            "</script></html>"
    }

    @JvmStatic
    @Throws(IOException::class)
    fun readFully(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var off = 0
        while (off < length) {
            val n = input.read(buf, off, length - off)
            if (n < 0) throw EOFException()
            off += n
        }
        return buf
    }

    @JvmStatic
    fun parseFormValue(body: String?, key: String): String {
        if (body.isNullOrEmpty()) return ""
        val parts = body.split("&")
        for (part in parts) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            if (key == part.substring(0, eq)) {
                val rawVal = part.substring(eq + 1)
                return try {
                    URLDecoder.decode(rawVal, "UTF-8")
                } catch (_: Exception) {
                    rawVal
                }
            }
        }
        return ""
    }
}
