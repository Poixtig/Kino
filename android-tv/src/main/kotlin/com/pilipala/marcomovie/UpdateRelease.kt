// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONObject
import java.io.IOException

/** Edition-bound metadata shared by the Android updater and offline behavior checks. */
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
        if (data.getInt("schema") != 1) throw IOException("Unsupported feed")
        val dedicated = data.has("platform")
        if (dedicated && UpdatePolicy.platform(mobile) != data.getString("platform")) {
            throw IOException("更新信息与安装版本不匹配")
        }
        // Legacy feeds contain TV metadata at the root. A phone MUST have its own
        // mobile artifact; absence is not permission to use the TV package.
        var artifact = if (!dedicated && mobile) data.getJSONObject("mobile") else data
        if (!mobile) {
            val abis = artifact.optJSONObject("abis")
            if (abis != null) {
                val abiArtifact = abis.optJSONObject(UpdatePolicy.preferredTvAbi())
                if (abiArtifact != null && abiArtifact.has("url") && abiArtifact.has("sha256")) {
                    artifact = abiArtifact
                }
            }
        }
        code = if (artifact.has("versionCode")) artifact.getInt("versionCode") else data.getInt("versionCode")
        version = if (artifact.has("versionName")) artifact.getString("versionName") else data.getString("versionName")
        minSdk = if (artifact.has("minSdk")) artifact.getInt("minSdk") else data.getInt("minSdk")
        size = artifact.getLong("size")
        url = artifact.getString("url")
        sha = artifact.getString("sha256")
        preview = if (artifact.has("prerelease")) artifact.getBoolean("prerelease") else data.getBoolean("prerelease")
        notes = artifact.optString("notes", data.optString("notes", ""))
        UpdatePolicy.validate(code, version, minSdk, size, sha, url, preview, channel, mobile)
        downloads = UpdatePolicy.downloads(version, mobile, url, artifact.optString("githubUrl", ""))
        if (notes.length > 8000) throw IOException("Notes too long")
    }
}
