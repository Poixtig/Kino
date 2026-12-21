// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.poixtig.kino.media.KinoDanmakuNativeBridge
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.regex.Pattern
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.roundToLong

/** Source-only comment decoding, independent of the screen and network. */
internal object DanmakuData {
    private val RX_CDATA: Pattern = Pattern.compile("<!\\[CDATA\\[([\\s\\S]*?)\\]\\]>")
    private val RX_CNTRL: Pattern = Pattern.compile("[\\p{Cntrl}]")
    private val RX_DANMU_TAG: Pattern =
        Pattern.compile(
            "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</d>",
            Pattern.CASE_INSENSITIVE,
        )

    internal class Comment {
        @JvmField var time: Long = 0L
        @JvmField var mode: Int = 1
        @JvmField var color: Int = 0xffffff
        @JvmField var text: String? = null
        @JvmField var cachedWidth: Float = 0f
        @JvmField var cachedTextSize: Float = 0f
    }

    private fun isLegalXmlChar(ch: Char): Boolean {
        val code = ch.code
        return code == 0x9 ||
            code == 0xA ||
            code == 0xD ||
            (code in 0x20..0xD7FF) ||
            (code in 0xE000..0xFFFD)
    }

    private fun stripIllegalXmlChars(s: String): String {
        var firstBad = -1
        for (i in s.indices) {
            if (!isLegalXmlChar(s[i])) {
                firstBad = i
                break
            }
        }
        if (firstBad < 0) return s
        val sb = StringBuilder(s.length)
        sb.append(s, 0, firstBad)
        for (i in firstBad + 1 until s.length) {
            val ch = s[i]
            if (isLegalXmlChar(ch)) sb.append(ch)
        }
        return sb.toString()
    }

    private fun unescapeXmlText(raw: String?): String {
        if (raw.isNullOrEmpty()) return ""
        var s = raw.trim()
        s =
            if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
                s.substring(9, s.length - 3)
            } else {
                RX_CDATA.matcher(s).replaceAll("$1")
            }
        return s.replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
    }

    @JvmStatic
    @Throws(Exception::class)
    fun parse(text: String?): List<Comment> {
        if (text == null) throw IOException("弹幕返回内容为空")
        if (text.length > 8 * 1024 * 1024) throw IOException("弹幕文件过大")
        val out = ArrayList<Comment>()
        val trimmedText = text.trim()
        var content = if (trimmedText.startsWith("\uFEFF")) trimmedText.substring(1) else trimmedText
        if (content.isEmpty()) throw IOException("弹幕返回内容为空")
        if (!content.startsWith("<") && !content.startsWith("{") && !content.startsWith("[")) {
            var xmlStart = content.indexOf("<?xml")
            if (xmlStart < 0) xmlStart = content.indexOf("<i")
            if (xmlStart < 0) xmlStart = content.indexOf("<d ")
            if (xmlStart in 1 until 512) {
                content = content.substring(xmlStart).trim()
            }
        }
        if (content.startsWith("<")) {
            val nativeStatus =
                KinoDanmakuNativeBridge.tryParseDanmakuXmlUtf8(
                    content,
                    20000,
                    object : KinoDanmakuNativeBridge.CommentSink {
                        override fun onComment(timeMs: Long, mode: Int, color: Int, text: String) {
                            val c = Comment()
                            c.time = timeMs
                            c.mode = mode
                            c.color = color
                            c.text = text
                            out.add(c)
                        }
                    },
                )
            if (nativeStatus == KinoDanmakuNativeBridge.STATUS_EXTERNAL_ENTITY) {
                throw IOException("弹幕不能包含外部实体")
            }
            if (nativeStatus == KinoDanmakuNativeBridge.STATUS_OK) {
                return out
            }
            val upper = content.uppercase(Locale.ROOT)
            if (upper.contains("<!DOCTYPE") || upper.contains("<!ENTITY")) {
                throw IOException("弹幕不能包含外部实体")
            }
            val sanitized = stripIllegalXmlChars(content)
            try {
                val f = DocumentBuilderFactory.newInstance()
                f.isExpandEntityReferences = false
                try {
                    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                } catch (_: Exception) {
                }
                val d =
                    f.newDocumentBuilder()
                        .parse(ByteArrayInputStream(sanitized.toByteArray(StandardCharsets.UTF_8)))
                val nodes = d.getElementsByTagName("d")
                val limit = minOf(20000, nodes.length)
                for (i in 0 until limit) {
                    val element = nodes.item(i) as? Element ?: continue
                    val p = element.getAttribute("p").split(',')
                    if (p.size < 4) continue
                    try {
                        val c = Comment()
                        c.time = (p[0].trim().toDouble() * 1000.0).toLong()
                        c.mode = p[1].trim().toInt()
                        c.color = p[3].trim().toInt()
                        c.text = element.textContent
                        add(out, c)
                    } catch (_: NumberFormatException) {
                    }
                }
            } catch (domError: Exception) {
                val m = RX_DANMU_TAG.matcher(sanitized)
                var count = 0
                while (m.find() && count < 20000) {
                    count++
                    val pAttr = m.group(1) ?: continue
                    val p = pAttr.split(',')
                    if (p.size < 4) continue
                    try {
                        val c = Comment()
                        c.time = (p[0].trim().toDouble() * 1000.0).toLong()
                        c.mode = p[1].trim().toInt()
                        c.color = p[3].trim().toInt()
                        c.text = unescapeXmlText(m.group(2))
                        add(out, c)
                    } catch (_: NumberFormatException) {
                    }
                }
                if (count == 0 &&
                    !sanitized.contains("<i") &&
                    !sanitized.contains("<packet") &&
                    !sanitized.contains("<danmaku")
                ) {
                    throw domError
                }
            }
        } else {
            val root = JSONTokener(content).nextValue()
            var list: JSONArray? = null
            if (root is JSONArray) {
                list = root
            } else if (root is JSONObject) {
                for (key in arrayOf("danmuku", "danmaku", "danmu", "comments", "data", "list")) {
                    list = root.optJSONArray(key)
                    if (list != null) break
                }
                if (list == null) {
                    for (wrap in arrayOf("data", "result", "body", "payload")) {
                        val inner = root.optJSONObject(wrap) ?: continue
                        for (key in arrayOf("danmuku", "danmaku", "danmu", "comments", "list", "items")) {
                            list = inner.optJSONArray(key)
                            if (list != null) break
                        }
                        if (list != null) break
                    }
                }
            }
            if (list == null) throw IOException("弹幕列表为空")
            val limit = minOf(20000, list.length())
            for (i in 0 until limit) {
                try {
                    val c = Comment()
                    when (val item = list.get(i)) {
                        is JSONArray -> {
                            val len = item.length()
                            if (len < 3) continue
                            c.time = (item.getDouble(0) * 1000.0).roundToLong()
                            when {
                                len >= 5 -> {
                                    // 5-tuple / DPlayer: [time, mode/type, color, author, text]
                                    c.mode = parseDanmuMode(item.opt(1))
                                    c.color = parseDanmuColor(item.opt(2))
                                    c.text = item.optString(4)
                                }
                                len == 4 -> {
                                    c.mode = parseDanmuMode(item.opt(1))
                                    c.color = parseDanmuColor(item.opt(2))
                                    c.text = item.optString(3)
                                }
                                else -> {
                                    // 3-tuple: [time, colorOrMode, text]
                                    c.mode = 1
                                    c.color = parseDanmuColor(item.opt(1))
                                    c.text = item.optString(2)
                                }
                            }
                        }
                        is JSONObject -> {
                            if (item.has("timeMs") && !item.isNull("timeMs")) {
                                val msVal = item.optDouble("timeMs", Double.NaN)
                                c.time = if (msVal.isNaN()) -1L else msVal.roundToLong()
                            } else {
                                c.time =
                                    (item.optDouble("time", item.optDouble("t", 0.0)) * 1000.0)
                                        .roundToLong()
                            }
                            c.mode = item.optInt("mode", 1)
                            c.color = item.optInt("color", item.optInt("rgbColor", 0xffffff)) and 0xffffff
                            c.text = item.optString("text", item.optString("m", item.optString("content")))
                            if (item.has("p")) {
                                val pRaw = item.optString("p", "").trim()
                                if (pRaw.isNotEmpty()) {
                                    val p = pRaw.split(',')
                                    if (p.isNotEmpty() && p[0].trim().isNotEmpty()) {
                                        c.time = (p[0].trim().toDouble() * 1000.0).roundToLong()
                                    }
                                    if (p.size > 2) {
                                        val v1 = p[1].trim().toInt()
                                        val v2 = p[2].trim().toInt()
                                        if (v1 <= 8 && v2 > 8) {
                                            c.mode = v1
                                            c.color = v2 and 0xffffff
                                        } else {
                                            c.color = v1 and 0xffffff
                                            c.mode = v2
                                        }
                                    } else if (p.size > 1) {
                                        c.color = p[1].trim().toInt() and 0xffffff
                                    }
                                }
                            }
                        }
                        else -> continue
                    }
                    add(out, c)
                } catch (_: Exception) {
                }
            }
        }
        out.sortWith { a, b -> a.time.compareTo(b.time) }
        return out
    }

    private fun parseDanmuMode(raw: Any?): Int {
        if (raw == null) return 1
        if (raw is Number) {
            return when (val v = raw.toInt()) {
                0 -> 1
                1 -> 5
                2 -> 4
                else -> v
            }
        }
        return when (val s = raw.toString().trim().lowercase(Locale.ROOT)) {
            "top" -> 5
            "bottom" -> 4
            "right", "scroll" -> 1
            else -> s.toIntOrNull() ?: 1
        }
    }

    private fun parseDanmuColor(raw: Any?): Int {
        if (raw == null) return 0xffffff
        if (raw is Number) return raw.toInt() and 0xffffff
        val s = raw.toString().trim()
        return when {
            s.startsWith("#") -> (s.substring(1).toIntOrNull(16) ?: 0xffffff) and 0xffffff
            s.startsWith("0x", ignoreCase = true) ->
                (s.substring(2).toIntOrNull(16) ?: 0xffffff) and 0xffffff
            else -> (s.toIntOrNull() ?: 0xffffff) and 0xffffff
        }
    }

    @JvmStatic
    fun add(out: MutableList<Comment>, c: Comment) {
        val rawText = c.text
        if (c.time < 0L || rawText == null || rawText.trim().isEmpty()) return
        var cleaned = RX_CNTRL.matcher(rawText).replaceAll(" ")
        if (cleaned.length > 180) cleaned = cleaned.substring(0, 180)
        c.text = cleaned
        out.add(c)
    }
}
