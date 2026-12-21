// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * Per-video intro/outro skip records keyed by `(siteKey, videoId)`.
 *
 * Stored strictly on the local device (never exported to global settings or cloud sync); in
 * private space, records live only in memory for the current session and are cleared on exit.
 */
internal object VideoSkipStore {
    const val MAX_ENTRIES = 500
    const val MAX_SKIP_SECONDS = 1200

    private val PRIVATE_RECORDS = LinkedHashMap<String, IntArray>()

    @JvmStatic
    fun clampSkipSeconds(seconds: Int): Int = max(0, min(MAX_SKIP_SECONDS, seconds))

    @JvmStatic
    fun recordKey(siteKey: String?, videoId: String?): String {
        val s = siteKey?.trim() ?: ""
        val v = videoId?.trim() ?: ""
        if (s.isEmpty() || v.isEmpty() || s == "live") return ""
        return "$s\n$v"
    }

    @JvmStatic
    fun videoKeyFrom(video: Cms.Video?, episode: Cms.Episode?): String {
        val vidId = video?.id?.trim()
        if (!vidId.isNullOrEmpty()) return vidId
        val vidTitle = video?.title?.trim()
        if (!vidTitle.isNullOrEmpty()) return vidTitle
        val epName = episode?.name?.trim()
        if (!epName.isNullOrEmpty()) return epName
        return ""
    }

    @JvmStatic
    fun defaultSecondsFromPlayback(
        intro: Boolean,
        savedSec: Int,
        currentPlayerPosMs: Int,
        currentPlayerDurMs: Int,
    ): Int {
        if (currentPlayerPosMs <= 0) {
            return clampSkipSeconds(savedSec)
        }
        if (intro) {
            val raw = currentPlayerPosMs / 1000
            return clampSkipSeconds(max(1, raw))
        }
        if (currentPlayerDurMs > currentPlayerPosMs) {
            val remain = (currentPlayerDurMs - currentPlayerPosMs) / 1000
            if (remain <= MAX_SKIP_SECONDS) {
                return clampSkipSeconds(max(1, remain))
            }
            val elapsed = currentPlayerPosMs / 1000
            if (elapsed <= MAX_SKIP_SECONDS) {
                return clampSkipSeconds(max(1, elapsed))
            }
            return clampSkipSeconds(if (savedSec > 0) savedSec else 90)
        }
        return clampSkipSeconds(max(1, currentPlayerPosMs / 1000))
    }

    @JvmStatic
    @Synchronized
    fun clearPrivateRecords() {
        PRIVATE_RECORDS.clear()
    }

    @JvmStatic
    @Synchronized
    fun countPrivateRecords(): Int = PRIVATE_RECORDS.size

    @JvmStatic
    @Synchronized
    fun getPrivateSkip(siteKey: String?, videoId: String?, intro: Boolean): Int {
        val key = recordKey(siteKey, videoId)
        if (key.isEmpty()) return 0
        val pair = PRIVATE_RECORDS[key] ?: return 0
        return clampSkipSeconds(pair[if (intro) 0 else 1])
    }

    @JvmStatic
    @Synchronized
    fun setPrivateSkip(siteKey: String?, videoId: String?, intro: Boolean, seconds: Int) {
        val key = recordKey(siteKey, videoId)
        if (key.isEmpty()) return
        val clamped = clampSkipSeconds(seconds)
        val pair = PRIVATE_RECORDS[key] ?: intArrayOf(0, 0)
        pair[if (intro) 0 else 1] = clamped
        PRIVATE_RECORDS.remove(key)
        if (pair[0] > 0 || pair[1] > 0) {
            PRIVATE_RECORDS[key] = pair
            while (PRIVATE_RECORDS.size > MAX_ENTRIES) {
                val it = PRIVATE_RECORDS.keys.iterator()
                if (!it.hasNext()) break
                it.next()
                it.remove()
            }
        }
    }

    @JvmStatic
    fun readIntro(rawJson: String?, siteKey: String?, videoId: String?): Int =
        readField(rawJson, siteKey, videoId, "intro")

    @JvmStatic
    fun readOutro(rawJson: String?, siteKey: String?, videoId: String?): Int =
        readField(rawJson, siteKey, videoId, "outro")

    private fun readField(rawJson: String?, siteKey: String?, videoId: String?, field: String): Int {
        val target = recordKey(siteKey, videoId)
        if (target.isEmpty() || rawJson == null || rawJson.trim().isEmpty()) return 0
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (target == recordKey(o.optString("site"), o.optString("id"))) {
                    return clampSkipSeconds(o.optInt(field, 0))
                }
            }
        } catch (_: Exception) {
        }
        return 0
    }

    @JvmStatic
    fun countRecords(rawJson: String?): Int {
        if (rawJson == null || rawJson.trim().isEmpty()) return 0
        var count = 0
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val intro = clampSkipSeconds(o.optInt("intro", 0))
                val outro = clampSkipSeconds(o.optInt("outro", 0))
                if (recordKey(o.optString("site"), o.optString("id")).isNotEmpty() &&
                    (intro > 0 || outro > 0)
                ) {
                    count++
                }
            }
        } catch (_: Exception) {
        }
        return count
    }

    @JvmStatic
    fun writeSkip(
        rawJson: String?,
        siteKey: String?,
        videoId: String?,
        intro: Boolean,
        seconds: Int,
        updatedMs: Long,
    ): String {
        val target = recordKey(siteKey, videoId)
        if (target.isEmpty()) return rawJson ?: "[]"
        val clamped = clampSkipSeconds(seconds)
        var existingIntro = 0
        var existingOutro = 0
        val kept = JSONArray()
        try {
            if (rawJson != null && rawJson.trim().isNotEmpty()) {
                val old = JSONArray(rawJson)
                for (i in 0 until old.length()) {
                    val o = old.optJSONObject(i) ?: continue
                    val k = recordKey(o.optString("site"), o.optString("id"))
                    if (k.isEmpty()) continue
                    if (target == k) {
                        existingIntro = clampSkipSeconds(o.optInt("intro", 0))
                        existingOutro = clampSkipSeconds(o.optInt("outro", 0))
                    } else {
                        val oi = clampSkipSeconds(o.optInt("intro", 0))
                        val oo = clampSkipSeconds(o.optInt("outro", 0))
                        if (oi > 0 || oo > 0) kept.put(o)
                    }
                }
            }
        } catch (_: Exception) {
        }
        val nextIntro = if (intro) clamped else existingIntro
        val nextOutro = if (intro) existingOutro else clamped
        val out = JSONArray()
        if (nextIntro > 0 || nextOutro > 0) {
            try {
                val head = JSONObject()
                    .put("site", siteKey?.trim() ?: "")
                    .put("id", videoId?.trim() ?: "")
                    .put("intro", nextIntro)
                    .put("outro", nextOutro)
                    .put("updated", updatedMs)
                out.put(head)
            } catch (_: Exception) {
            }
        }
        var i = 0
        while (i < kept.length() && out.length() < MAX_ENTRIES) {
            out.put(kept.optJSONObject(i))
            i++
        }
        return out.toString()
    }
}
