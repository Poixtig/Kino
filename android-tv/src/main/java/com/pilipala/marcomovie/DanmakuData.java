package com.pilipala.marcomovie;

import java.util.regex.Pattern;

import org.json.*;
import java.io.*;
import java.util.*;
import javax.xml.parsers.*;
import org.w3c.dom.*;

/** Source-only comment decoding, independent of the screen and network. */
final class DanmakuData {
    private static final Pattern RX_CDATA = Pattern.compile("<!\\[CDATA\\[([\\s\\S]*?)\\]\\]>");
    private static final Pattern RX_CNTRL = Pattern.compile("[\\p{Cntrl}]");
    static final class Comment {
        long time;
        int mode = 1, color = 0xffffff;
        String text;
        float cachedWidth;
        float cachedTextSize;
    }

    private static String stripIllegalXmlChars(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == 0x9
                    || ch == 0xA
                    || ch == 0xD
                    || (ch >= 0x20 && ch <= 0xD7FF)
                    || (ch >= 0xE000 && ch <= 0xFFFD)) {
                sb.append(ch);
            }
        }
        return sb.toString();
    }

    private static String unescapeXmlText(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.trim();
        if (s.startsWith("<![CDATA[") && s.endsWith("]]>")) {
            s = s.substring(9, s.length() - 3);
        } else {
            s = RX_CDATA.matcher(s).replaceAll("$1");
        }
        return s.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'");
    }

    static List<Comment> parse(String text) throws Exception {
        if (text == null) throw new IOException("弹幕返回内容为空");
        if (text.length() > 8 * 1024 * 1024) throw new IOException("弹幕文件过大");
        List<Comment> out = new ArrayList<>();
        String trimmedText = text.trim();
        String content = trimmedText.startsWith("\uFEFF") ? trimmedText.substring(1) : trimmedText;
        if (content.isEmpty()) throw new IOException("弹幕返回内容为空");
        if (!content.startsWith("<") && !content.startsWith("{") && !content.startsWith("[")) {
            int xmlStart = content.indexOf("<?xml");
            if (xmlStart < 0) xmlStart = content.indexOf("<i");
            if (xmlStart < 0) xmlStart = content.indexOf("<d ");
            if (xmlStart > 0 && xmlStart < 512) {
                content = content.substring(xmlStart).trim();
            }
        }
        if (content.startsWith("<")) {
            int nativeStatus =
                    com.poixtig.kino.media.KinoDanmakuNativeBridge.tryParseDanmakuXmlUtf8(
                            content,
                            20000,
                            (timeMs, mode, color, txt) -> {
                                Comment c = new Comment();
                                c.time = timeMs;
                                c.mode = mode;
                                c.color = color;
                                c.text = txt;
                                out.add(c);
                            });
            if (nativeStatus
                    == com.poixtig.kino.media.KinoDanmakuNativeBridge.STATUS_EXTERNAL_ENTITY) {
                throw new IOException("弹幕不能包含外部实体");
            }
            if (nativeStatus == com.poixtig.kino.media.KinoDanmakuNativeBridge.STATUS_OK) {
                return out;
            }
            if (content.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")
                    || content.toUpperCase(Locale.ROOT).contains("<!ENTITY"))
                throw new IOException("弹幕不能包含外部实体");
            String sanitized = stripIllegalXmlChars(content);
            try {
                DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
                f.setExpandEntityReferences(false);
                Document d =
                        f.newDocumentBuilder()
                                .parse(new ByteArrayInputStream(sanitized.getBytes("UTF-8")));
                NodeList nodes = d.getElementsByTagName("d");
                for (int i = 0; i < Math.min(20000, nodes.getLength()); i++) {
                    Element element = (Element) nodes.item(i);
                    String[] p = element.getAttribute("p").split(",");
                    if (p.length < 4) continue;
                    try {
                        Comment c = new Comment();
                        c.time = (long) (Double.parseDouble(p[0].trim()) * 1000);
                        c.mode = Integer.parseInt(p[1].trim());
                        c.color = Integer.parseInt(p[3].trim());
                        c.text = element.getTextContent();
                        add(out, c);
                    } catch (NumberFormatException ignored) {
                    }
                }
            } catch (Exception domError) {
                java.util.regex.Matcher m =
                        java.util.regex.Pattern.compile(
                                        "<d\\b[^>]*\\bp\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</d>",
                                        java.util.regex.Pattern.CASE_INSENSITIVE)
                                .matcher(sanitized);
                int count = 0;
                while (m.find() && count < 20000) {
                    count++;
                    String[] p = m.group(1).split(",");
                    if (p.length < 4) continue;
                    try {
                        Comment c = new Comment();
                        c.time = (long) (Double.parseDouble(p[0].trim()) * 1000);
                        c.mode = Integer.parseInt(p[1].trim());
                        c.color = Integer.parseInt(p[3].trim());
                        c.text = unescapeXmlText(m.group(2));
                        add(out, c);
                    } catch (NumberFormatException ignored) {
                    }
                }
                if (count == 0
                        && !sanitized.contains("<i")
                        && !sanitized.contains("<packet")
                        && !sanitized.contains("<danmaku")) {
                    throw domError;
                }
            }
        } else {
            Object root = new JSONTokener(content).nextValue();
            JSONArray list = null;
            if (root instanceof JSONArray) {
                list = (JSONArray) root;
            } else if (root instanceof JSONObject) {
                JSONObject obj = (JSONObject) root;
                for (String key :
                        new String[] {"danmuku", "danmaku", "danmu", "comments", "data", "list"}) {
                    list = obj.optJSONArray(key);
                    if (list != null) break;
                }
                if (list == null) {
                    for (String wrap : new String[] {"data", "result", "body", "payload"}) {
                        JSONObject inner = obj.optJSONObject(wrap);
                        if (inner == null) continue;
                        for (String key :
                                new String[] {"danmuku", "danmaku", "danmu", "comments", "list", "items"}) {
                            list = inner.optJSONArray(key);
                            if (list != null) break;
                        }
                        if (list != null) break;
                    }
                }
            }
            if (list == null) throw new IOException("弹幕列表为空");
            for (int i = 0; i < Math.min(20000, list.length()); i++)
                try {
                    Comment c = new Comment();
                    Object item = list.get(i);
                    if (item instanceof JSONArray) {
                        JSONArray a = (JSONArray) item;
                        int len = a.length();
                        if (len < 3) continue;
                        c.time = Math.round(a.getDouble(0) * 1000.0);
                        if (len >= 5) {
                            // 5-tuple / DPlayer: [time, mode/type, color, author, text]
                            c.mode = parseDanmuMode(a.opt(1));
                            c.color = parseDanmuColor(a.opt(2));
                            c.text = a.optString(4);
                        } else if (len == 4) {
                            c.mode = parseDanmuMode(a.opt(1));
                            c.color = parseDanmuColor(a.opt(2));
                            c.text = a.optString(3);
                        } else {
                            // 3-tuple: [time, colorOrMode, text]
                            c.mode = 1;
                            c.color = parseDanmuColor(a.opt(1));
                            c.text = a.optString(2);
                        }
                    } else if (item instanceof JSONObject) {
                        JSONObject o = (JSONObject) item;
                        if (o.has("timeMs") && !o.isNull("timeMs")) {
                            double msVal = o.optDouble("timeMs", Double.NaN);
                            c.time = Double.isNaN(msVal) ? -1L : Math.round(msVal);
                        } else {
                            c.time =
                                    Math.round(o.optDouble("time", o.optDouble("t", 0.0)) * 1000.0);
                        }
                        c.mode = o.optInt("mode", 1);
                        c.color = o.optInt("color", o.optInt("rgbColor", 0xffffff)) & 0xffffff;
                        c.text = o.optString("text", o.optString("m", o.optString("content")));
                        if (o.has("p")) {
                            String pRaw = o.optString("p", "").trim();
                            if (!pRaw.isEmpty()) {
                                String[] p = pRaw.split(",");
                                if (p.length >= 1 && !p[0].trim().isEmpty()) {
                                    c.time = Math.round(Double.parseDouble(p[0].trim()) * 1000.0);
                                }
                                if (p.length > 2) {
                                    int v1 = Integer.parseInt(p[1].trim());
                                    int v2 = Integer.parseInt(p[2].trim());
                                    if (v1 <= 8 && v2 > 8) {
                                        c.mode = v1;
                                        c.color = v2 & 0xffffff;
                                    } else {
                                        c.color = v1 & 0xffffff;
                                        c.mode = v2;
                                    }
                                } else if (p.length > 1) {
                                    c.color = Integer.parseInt(p[1].trim()) & 0xffffff;
                                }
                            }
                        }
                    } else continue;
                    add(out, c);
                } catch (Exception ignored) {
                }
        }
        Collections.sort(out, (a, b) -> a.time < b.time ? -1 : (a.time > b.time ? 1 : 0));
        return out;
    }

    private static int parseDanmuMode(Object raw) {
        if (raw == null) return 1;
        if (raw instanceof Number) {
            int v = ((Number) raw).intValue();
            if (v == 0) return 1;
            if (v == 1) return 5;
            if (v == 2) return 4;
            return v;
        }
        String s = String.valueOf(raw).trim().toLowerCase(Locale.ROOT);
        if ("top".equals(s)) return 5;
        if ("bottom".equals(s)) return 4;
        if ("right".equals(s) || "scroll".equals(s)) return 1;
        try {
            return Integer.parseInt(s);
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static int parseDanmuColor(Object raw) {
        if (raw == null) return 0xffffff;
        if (raw instanceof Number) return ((Number) raw).intValue() & 0xffffff;
        String s = String.valueOf(raw).trim();
        if (s.startsWith("#")) {
            try {
                return Integer.parseInt(s.substring(1), 16) & 0xffffff;
            } catch (NumberFormatException ignored) {
                return 0xffffff;
            }
        }
        if (s.startsWith("0x") || s.startsWith("0X")) {
            try {
                return Integer.parseInt(s.substring(2), 16) & 0xffffff;
            } catch (NumberFormatException ignored) {
                return 0xffffff;
            }
        }
        try {
            return Integer.parseInt(s) & 0xffffff;
        } catch (NumberFormatException ignored) {
            return 0xffffff;
        }
    }

    static void add(List<Comment> out, Comment c) {
        if (c.time < 0 || c.text == null || c.text.trim().isEmpty()) return;
        c.text = RX_CNTRL.matcher(c.text).replaceAll(" ");
        if (c.text.length() > 180) c.text = c.text.substring(0, 180);
        out.add(c);
    }
}
