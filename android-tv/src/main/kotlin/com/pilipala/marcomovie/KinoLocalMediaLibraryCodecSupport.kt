// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.LocalMediaLibrary.LocalEpisode
import com.pilipala.marcomovie.LocalMediaLibrary.LocalVideoItem
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal object KinoLocalMediaLibraryCodecSupport {
    @JvmStatic
    fun detectQualityTag(raw: String?): String {
        if (raw == null) return ""
        val lower = raw.lowercase(Locale.ROOT)
        if (lower.contains("2160p") || lower.contains("4k") || lower.contains("uhd")) return "4K"
        if (lower.contains("1080p") || lower.contains("fhd") || lower.contains("bluray")) {
            return "1080P"
        }
        if (lower.contains("720p")) return "720P"
        return ""
    }

    @JvmStatic
    fun serializeLibraryJson(items: List<LocalVideoItem>?): String {
        val arr = JSONArray()
        if (items != null) {
            for (item in items) {
                try {
                    val o = JSONObject()
                    o.put("id", item.id)
                    o.put("driveId", item.driveId)
                    o.put("driveLabel", item.driveLabel)
                    o.put("folderPath", item.folderPath)
                    o.put("title", item.title)
                    o.put("rawTitle", item.rawTitle)
                    o.put("isSeries", item.isSeries)
                    o.put("posterUrl", item.posterUrl)
                    o.put("backdropUrl", item.backdropUrl)
                    o.put("year", item.year)
                    o.put("synopsis", item.synopsis)
                    o.put("doubanScore", item.doubanScore)
                    o.put("remarks", item.remarks)
                    o.put("scrapedOnline", item.scrapedOnline)
                    o.put("lastModified", item.lastModified)
                    val eps = JSONArray()
                    for (ep in item.episodes) {
                        val eo = JSONObject()
                        eo.put("name", ep.name)
                        eo.put("uri", ep.uri)
                        eo.put("sizeBytes", ep.sizeBytes)
                        eo.put("season", ep.season)
                        eo.put("episodeNumber", ep.episodeNumber)
                        if (ep.subtitleUris.isNotEmpty()) {
                            val subs = JSONArray()
                            for (s in ep.subtitleUris) subs.put(s)
                            eo.put("subtitleUris", subs)
                        }
                        eps.put(eo)
                    }
                    o.put("episodes", eps)
                    arr.put(o)
                } catch (_: JSONException) {
                }
            }
        }
        return arr.toString()
    }

    @JvmStatic
    fun parseLibraryJson(raw: String?): MutableList<LocalVideoItem> {
        val out = ArrayList<LocalVideoItem>()
        if (raw == null || raw.trim().isEmpty()) return out
        try {
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val item = LocalVideoItem()
                item.id = o.optString("id", "")
                item.driveId = o.optString("driveId", "")
                item.driveLabel = o.optString("driveLabel", "")
                item.folderPath = o.optString("folderPath", "")
                item.title = o.optString("title", "")
                item.rawTitle = o.optString("rawTitle", "")
                item.isSeries = o.optBoolean("isSeries", false)
                item.posterUrl = o.optString("posterUrl", "")
                item.backdropUrl = o.optString("backdropUrl", "")
                item.year = o.optString("year", "")
                item.synopsis = o.optString("synopsis", "")
                item.doubanScore = o.optDouble("doubanScore", 0.0)
                item.remarks = o.optString("remarks", "")
                item.scrapedOnline = o.optBoolean("scrapedOnline", false)
                item.lastModified = o.optLong("lastModified", 0L)
                val eps = o.optJSONArray("episodes")
                if (eps != null) {
                    for (j in 0 until eps.length()) {
                        val eo = eps.optJSONObject(j) ?: continue
                        val subs = ArrayList<String>()
                        val sa = eo.optJSONArray("subtitleUris")
                        if (sa != null) {
                            for (k in 0 until sa.length()) {
                                val su = sa.optString(k, "").trim()
                                if (su.isNotEmpty()) subs.add(su)
                            }
                        }
                        item.episodes.add(
                            LocalEpisode(
                                eo.optString("name", ""),
                                eo.optString("uri", ""),
                                eo.optLong("sizeBytes", 0L),
                                eo.optInt("season", -1),
                                eo.optInt("episodeNumber", -1),
                                subs,
                            ),
                        )
                    }
                }
                if (item.id.isNotEmpty() && item.episodes.isNotEmpty()) {
                    out.add(item)
                }
            }
        } catch (_: JSONException) {
        }
        return out
    }

    @JvmStatic
    fun subDisplayName(uri: String?): String {
        if (uri.isNullOrEmpty()) return "外挂字幕"
        val decoded =
            try {
                URLDecoder.decode(uri, "UTF-8")
            } catch (_: Exception) {
                uri
            }
        val slash = maxOf(decoded.lastIndexOf('/'), decoded.lastIndexOf(':'))
        val tail =
            if (slash >= 0 && slash + 1 < decoded.length) decoded.substring(slash + 1) else decoded
        return if (tail.trim().isEmpty()) "外挂字幕" else tail.trim()
    }

    @JvmStatic
    fun shortHash(input: String?): String {
        val safe = input ?: ""
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val digest = md.digest(safe.toByteArray(StandardCharsets.UTF_8))
            val sb = StringBuilder(16)
            for (i in 0 until 8) {
                sb.append(String.format(Locale.US, "%02x", digest[i].toInt() and 0xff))
            }
            sb.toString()
        } catch (_: Exception) {
            Integer.toHexString(safe.hashCode())
        }
    }
}
