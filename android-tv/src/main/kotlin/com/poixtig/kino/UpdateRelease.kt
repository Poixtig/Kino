// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import org.json.JSONObject
import java.io.IOException

/**
 * Validated release feed descriptor bound to the active Android TV edition and preferred ABI.
 */
internal open class UpdateRelease @Throws(Exception::class) constructor(
    data: JSONObject,
    channel: String,
    mobile: Boolean,
) {
    @JvmField val code: Int
    @JvmField val minSdk: Int
    @JvmField val size: Long
    @JvmField val version: String
    @JvmField val url: String
    @JvmField val sha: String
    @JvmField val notes: String
    @JvmField val preview: Boolean
    @JvmField val downloads: Array<String>

    init {
        if (data.getInt("schema") != SUPPORTED_SCHEMA) {
            throw IOException("Unsupported feed")
        }
        val hasPlatformField = data.has("platform")
        if (hasPlatformField && UpdatePolicy.platform(mobile) != data.getString("platform")) {
            throw IOException("更新信息与安装版本不匹配")
        }

        val selected = selectArtifact(data, hasPlatformField, mobile)
        code = if (selected.has("versionCode")) selected.getInt("versionCode") else data.getInt("versionCode")
        version = if (selected.has("versionName")) selected.getString("versionName") else data.getString("versionName")
        minSdk = if (selected.has("minSdk")) selected.getInt("minSdk") else data.getInt("minSdk")
        size = selected.getLong("size")
        url = selected.getString("url")
        sha = selected.getString("sha256")
        preview = if (selected.has("prerelease")) selected.getBoolean("prerelease") else data.getBoolean("prerelease")
        notes = selected.optString("notes", data.optString("notes", ""))
        if (notes.length > MAX_NOTES_LENGTH) {
            throw IOException("Notes too long")
        }

        UpdatePolicy.validate(code, version, minSdk, size, sha, url, preview, channel, mobile)
        downloads = UpdatePolicy.downloads(version, mobile, url, selected.optString("githubUrl", ""))
    }

    private fun selectArtifact(
        root: JSONObject,
        hasPlatformField: Boolean,
        mobile: Boolean,
    ): JSONObject {
        val base = if (!hasPlatformField && mobile) root.getJSONObject("mobile") else root
        if (mobile) return base
        val abiMap = base.optJSONObject("abis") ?: return base
        val preferred = abiMap.optJSONObject(UpdatePolicy.preferredTvAbi())
        return if (preferred != null && preferred.has("url") && preferred.has("sha256")) {
            preferred
        } else {
            base
        }
    }

    companion object {
        private const val SUPPORTED_SCHEMA = 1
        private const val MAX_NOTES_LENGTH = 8000
    }
}
