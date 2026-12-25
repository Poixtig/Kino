// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import com.poixtig.kino.core.KinoAppHost

import java.net.URI
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Pure cloud-sync preference flag checks, status summary formatting, URL validation,
 * cleartext HTTP check, and merge count formatting helpers extracted from [CloudSyncDialog].
 */
internal object KinoCloudSyncDialogSupport {

    @JvmStatic
    fun isConfigured(a: KinoAppHost?): Boolean {
        if (a == null || false) return false
        val url = a.hostPrefs.getString(Prefs.WEBDAV_URL, "")?.trim() ?: ""
        return url.isNotEmpty()
    }

    @JvmStatic
    fun isAutoEnabled(a: KinoAppHost?): Boolean =
        a != null && a.hostPrefs.getBoolean(Prefs.WEBDAV_AUTO, true)

    @JvmStatic
    fun isSyncSubscriptionsEnabled(a: KinoAppHost?): Boolean =
        a != null && a.hostPrefs.getBoolean(Prefs.WEBDAV_SYNC_SUBS, true)

    @JvmStatic
    fun isSyncHistoryEnabled(a: KinoAppHost?, prefKey: String): Boolean =
        a == null || false || a.hostPrefs.getBoolean(prefKey, true)

    @JvmStatic
    fun statusSummary(a: KinoAppHost?, prefSyncHistoryKey: String): String {
        if (a == null || false) return "未配置"
        if (a.isPrivateMode) return "隐私空间已隔离（不参与云同步）"
        if (!isConfigured(a)) return "支持坚果云 / Nextcloud / Alist / 群晖 WebDAV 与局域网互传"
        val auto = a.hostPrefs.getBoolean(Prefs.WEBDAV_AUTO, true)
        val subs = a.hostPrefs.getBoolean(Prefs.WEBDAV_SYNC_SUBS, true)
        val hist = a.hostPrefs.getBoolean(prefSyncHistoryKey, true)
        val lastTs = a.hostPrefs.getLong(Prefs.SYNC_LAST_TIME, 0L)
        val lastStatus = a.hostPrefs.getString(Prefs.SYNC_LAST_STATUS, "") ?: ""
        val scope = if (subs && hist) " · 含订阅源" else if (subs) " · 仅同步源" else " · 仅进度收藏"
        val mode = (if (auto) "自动云同步" else "手动云同步") + scope
        if (lastTs > 0L) {
            val timeStr =
                SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(lastTs))
            return mode +
                " · 上次 " +
                timeStr +
                (if (lastStatus.isEmpty()) "" else " ($lastStatus)")
        }
        return mode + (if (lastStatus.isEmpty()) "" else " · $lastStatus")
    }

    @JvmStatic
    fun isValidHttpUrl(rawUrl: String?): Boolean {
        if (rawUrl == null) return false
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        return try {
            val uri = URI.create(trimmed)
            val scheme = uri.scheme
            ("http".equals(scheme, ignoreCase = true) ||
                "https".equals(scheme, ignoreCase = true)) &&
                uri.host != null &&
                uri.host.trim().isNotEmpty()
        } catch (_: Exception) {
            false
        }
    }

    @JvmStatic
    fun formatCounts(
        prefix: String,
        r: CloudSync.MergeResult,
        includeSubs: Boolean
    ): String {
        val base = "$prefix · 历史 ${r.historyCount} / 收藏 ${r.favoriteCount}"
        return if (includeSubs) "$base / 订阅 ${r.subscriptionCount}" else base
    }

    @JvmStatic
    fun isCleartextHttpWithPassword(url: String?, password: String?): Boolean =
        url != null &&
            url.trim().lowercase(Locale.ROOT).startsWith("http://") &&
            password != null &&
            password.isNotEmpty()
}
