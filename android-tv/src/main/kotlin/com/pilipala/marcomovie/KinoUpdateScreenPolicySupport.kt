// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Intent
import android.provider.Settings
import java.util.regex.Pattern

/**
 * Pure update-button labeling, mode naming, OEM unknown-sources/installer action order,
 * and APK export filename sanitization helpers extracted from [UpdateScreen].
 */
internal object KinoUpdateScreenPolicySupport {

    private val RX_VER_INVALID = Pattern.compile("[^0-9A-Za-z._-]")

    @JvmStatic
    fun resolvePrimaryButtonLabel(
        busy: Boolean,
        downloading: Boolean,
        ready: Boolean,
        releaseVersion: String?,
        tvDevice: Boolean
    ): String {
        if (busy) {
            if (!downloading) {
                return if (tvDevice) "取消检查" else "正在检查… 取消"
            }
            return if (tvDevice) "取消下载" else "正在下载… 取消"
        }
        if (ready && releaseVersion != null && releaseVersion.trim().isNotEmpty()) {
            val ver = releaseVersion.trim()
            return if (tvDevice) "立即安装 $ver" else "现在安装 $ver"
        }
        if (releaseVersion != null && releaseVersion.trim().isNotEmpty()) {
            val ver = releaseVersion.trim()
            return if (tvDevice) "立即下载" else "下载并更新 ($ver)"
        }
        return "检查软件更新"
    }

    @JvmStatic
    fun modeName(mode: String?): String =
        when (mode) {
            "off" -> "仅手动检查"
            "download" -> "自动下载后提醒"
            else -> "自动检查并提醒"
        }

    @JvmStatic
    fun channelName(channel: String?): String =
        if (channel == "preview") "测试版渠道" else "正式版渠道"

    @JvmStatic
    fun channelShortName(channel: String?): String =
        if (channel == "preview") "测试版" else "正式版"

    @JvmStatic
    fun unknownSourcesSettingsActionOrder(
        tvDevice: Boolean,
        xiaomiTvSecurityAction: String
    ): List<String> {
        val actions = ArrayList<String>()
        actions.add(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES + "|package")
        actions.add(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        if (tvDevice) {
            actions.add(xiaomiTvSecurityAction)
        }
        actions.add(Settings.ACTION_SECURITY_SETTINGS)
        actions.add(Settings.ACTION_APPLICATION_DETAILS_SETTINGS + "|package")
        actions.add(Settings.ACTION_SETTINGS)
        return actions
    }

    @JvmStatic
    fun installActionOrder(sdkInt: Int): List<String> {
        val order = ArrayList<String>(2)
        if (sdkInt >= 29) {
            order.add(Intent.ACTION_VIEW)
            order.add(Intent.ACTION_INSTALL_PACKAGE)
        } else {
            order.add(Intent.ACTION_INSTALL_PACKAGE)
            order.add(Intent.ACTION_VIEW)
        }
        return order
    }

    @JvmStatic
    fun exportApkFileName(version: String?, tvDevice: Boolean): String {
        var cleanVer = if (version == null) "" else RX_VER_INVALID.matcher(version).replaceAll("")
        while (cleanVer.contains("..")) {
            cleanVer = cleanVer.replace("..", "")
        }
        while (cleanVer.startsWith(".") || cleanVer.startsWith("-")) {
            cleanVer = cleanVer.substring(1)
        }
        while (cleanVer.endsWith(".") || cleanVer.endsWith("-")) {
            cleanVer = cleanVer.substring(0, cleanVer.length - 1)
        }
        if (cleanVer.isEmpty()) cleanVer = "update"
        val suffix =
            if (tvDevice) {
                "-${UpdatePolicy.preferredTvAbi()}-tv.apk"
            } else {
                "-android-mobile.apk"
            }
        return "Kino-v$cleanVer$suffix"
    }

    @JvmStatic
    fun shouldPreferDirectInstallOnTv(
        tvDevice: Boolean,
        canRequestPackageInstalls: Boolean
    ): Boolean = tvDevice && !canRequestPackageInstalls
}
