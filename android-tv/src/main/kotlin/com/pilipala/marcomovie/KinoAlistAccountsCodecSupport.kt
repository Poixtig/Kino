// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import com.pilipala.marcomovie.AlistEngine.MountConfig
import org.json.JSONArray
import org.json.JSONObject

internal object KinoAlistAccountsCodecSupport {
    @JvmStatic
    fun parseMounts(rawJson: String?): MutableList<MountConfig> {
        val out = ArrayList<MountConfig>()
        if (rawJson == null || rawJson.trim().isEmpty()) return out
        try {
            val arr = JSONArray(rawJson)
            for (i in 0 until arr.length()) {
                val cfg = MountConfig.fromJson(arr.optJSONObject(i))
                if (cfg != null) out.add(cfg)
            }
        } catch (_: Exception) {
        }
        return out
    }

    @JvmStatic
    fun serializeMounts(mounts: List<MountConfig>?): String {
        val arr = JSONArray()
        if (mounts != null) {
            for (cfg in mounts) {
                if (cfg == null) continue
                try {
                    arr.put(cfg.toJson())
                } catch (_: Exception) {
                }
            }
        }
        return arr.toString()
    }

    @JvmStatic
    @Throws(Exception::class)
    fun toSiteJson(mount: MountConfig): JSONObject {
        return JSONObject()
            .put("key", mount.siteKey())
            .put("name", "AList · ${mount.name}")
            .put("type", 4)
            .put("api", mount.apiUri())
            .put("searchable", 1)
            .put("quickSearch", 1)
    }
}
