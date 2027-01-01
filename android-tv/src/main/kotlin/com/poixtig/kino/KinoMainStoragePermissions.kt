// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import java.io.File

/**
 * Storage-permission checks, TV settings fallbacks, permission-result dispatch, and LAN proxy
 * config QR dialog extracted from [MainActivity]. Adds `isFinishing` guards before presenting
 * dialogs or resuming deferred permission callbacks on the UI thread.
 */
internal object KinoMainStoragePermissions {

    @JvmStatic
    fun hasFullStoragePermission(a: MainActivity): Boolean {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                if (Environment.isExternalStorageManager()) return true
            } catch (_: Throwable) {
            }
            return false
        }
        if (Build.VERSION.SDK_INT >= 23) {
            return a.superCheckSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED &&
                a.superCheckSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    @JvmStatic
    fun hasLegacyStorageWritePermission(a: MainActivity): Boolean {
        if (hasFullStoragePermission(a)) return true
        if (Build.VERSION.SDK_INT >= 23 &&
            a.superCheckSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        try {
            @Suppress("DEPRECATION")
            val tvDir = File(Environment.getExternalStorageDirectory(), "TV")
            if (!tvDir.exists()) tvDir.mkdirs()
            if (!tvDir.isDirectory || !tvDir.canWrite()) return false
            val probe = File(tvDir, ".kino_perm_probe")
            if (probe.createNewFile() || probe.exists()) {
                probe.delete()
                return true
            }
        } catch (_: Throwable) {
        }
        return false
    }

    @JvmStatic
    fun storagePermissionStatusText(a: MainActivity): String {
        if (hasFullStoragePermission(a)) return "已授权（扫码 Cookie 可正常保存）"
        if (hasLegacyStorageWritePermission(a)) return "已授权文件读写（部分扩展可能仍需「管理所有文件」）"
        return if (Build.VERSION.SDK_INT >= 30) {
            "未开启「管理所有文件」权限，扫码 Cookie 可能无法保存"
        } else {
            "未开启存储权限，扫码 Cookie 可能无法保存"
        }
    }

    @JvmStatic
    fun requestRuntimeStoragePermission(a: MainActivity, onAfter: Runnable?) {
        a.pendingStorageAction = onAfter
        if (a.superCheckSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED &&
            a.superCheckSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            CspEngine.prepareHostStorage(a.application)
            val next = a.pendingStorageAction
            a.pendingStorageAction = null
            next?.run()
            return
        }
        try {
            a.requestPermissions(
                arrayOf(
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE,
                ),
                MainActivity.REQ_STORAGE_PERMISSION,
            )
        } catch (t: Throwable) {
            AppLog.w("StoragePerm", "requestPermissions failed", t)
            a.pendingStorageAction = null
            openTvStoragePermissionSettings(a)
        }
    }

    @JvmStatic
    fun openTvStoragePermissionSettings(a: MainActivity): Boolean {
        val pkgUri = Uri.parse("package:${a.packageName}")
        for (action in MainActivity.storagePermissionFallbackActions(Build.VERSION.SDK_INT)) {
            val intent =
                if ("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION" == action) {
                    Intent(action)
                } else {
                    Intent(action, pkgUri)
                }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                if (intent.resolveActivity(a.packageManager) == null) continue
                a.superStartActivity(intent, null)
                if (Settings.ACTION_APPLICATION_DETAILS_SETTINGS == action) {
                    a.toast("请在「权限 → 文件和媒体 / 存储」中选择「始终允许」，完成后按返回键")
                } else {
                    a.toast("请开启「允许管理所有文件」开关，完成后按返回键")
                }
                return true
            } catch (_: Throwable) {
            }
        }
        a.toast("当前电视系统未开放文件管理设置页，正在申请应用存储权限…")
        requestRuntimeStoragePermission(a, null)
        return false
    }

    @JvmStatic
    fun ensureStoragePermissionForNetdisk(a: MainActivity, proceed: Runnable?) {
        if (proceed == null || a.isFinishing || a.isDestroyed) return
        if (hasFullStoragePermission(a)) {
            CspEngine.prepareHostStorage(a.application)
            proceed.run()
            return
        }
        if (Build.VERSION.SDK_INT < 30) {
            requestRuntimeStoragePermission(a, proceed)
            return
        }
        if (hasLegacyStorageWritePermission(a)) {
            CspEngine.prepareHostStorage(a.application)
            proceed.run()
            return
        }
        AppDialog.Builder(a)
            .setTitle("需要存储权限以保存扫码 Cookie")
            .setMessage(
                "网盘扫码登录获得的 Cookie 需要写入本机存储目录（/sdcard/TV），未授权时电视端会提示无法保存。\n\n" +
                    "• Android 11 及以上电视：点击「开启文件权限」并在系统页中允许「管理所有文件」或「权限 → 文件和媒体 → 始终允许」\n" +
                    "• 若电视精简了系统设置页，可点击「快速申请读写」尝试系统授权弹窗"
            )
            .setPositiveButton("开启文件权限") { _, _ -> openTvStoragePermissionSettings(a) }
            .setNeutralButton("快速申请读写") { _, _ -> requestRuntimeStoragePermission(a, proceed) }
            .setNegativeButton("仍要继续") { _, _ -> proceed.run() }
            .show()
    }

    @JvmStatic
    fun showLanProxyConfigQr(a: MainActivity, rawUrl: String?, title: String?) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return
        a.worker.execute {
            try {
                a.ensureProxy(a.config)
            } catch (_: Throwable) {
            }
            val lanUrl =
                TvLanConfigBridge.armAndRewriteUrl(
                    a.application,
                    a.config,
                    LocalProxy.SourceResolver { app, cfg, params ->
                        CspEngine.proxy(app, cfg, params)
                    },
                    ProxyAddress.port,
                    rawUrl,
                )
            a.ui.post {
                if (a.isFinishing || a.isDestroyed) return@post
                if (!lanUrl.isNullOrEmpty()) {
                    TvQrInputHelper.showLanConfigQrDialog(a, title, lanUrl)
                } else {
                    a.toast("未检测到局域网 IP，请确认电视已连接 Wi-Fi 或有线网络")
                }
            }
        }
    }

    @JvmStatic
    fun handlePermissionsResult(
        a: MainActivity,
        requestCode: Int,
        grantResults: IntArray?,
    ) {
        if (requestCode == LocalConfigBrowser.REQUEST_READ) {
            val granted =
                grantResults != null &&
                    grantResults.isNotEmpty() &&
                    grantResults[0] == PackageManager.PERMISSION_GRANTED
            LocalConfigBrowser.resumeAfterPermission(a, granted)
            return
        }
        if (requestCode == MainActivity.REQ_STORAGE_PERMISSION) {
            var granted = false
            if (grantResults != null && grantResults.isNotEmpty()) {
                granted = true
                for (r in grantResults) {
                    if (r != PackageManager.PERMISSION_GRANTED) {
                        granted = false
                        break
                    }
                }
            }
            if (granted) {
                CspEngine.prepareHostStorage(a.application)
                a.toast("存储权限已开启，现在可正常保存扫码 Cookie")
            } else {
                a.toast("未获得存储权限，可在系统「应用详情 → 权限 → 存储」中手动开启")
            }
            val next = a.pendingStorageAction
            a.pendingStorageAction = null
            if (next != null) {
                a.ui.post {
                    if (!a.isFinishing && !a.isDestroyed) next.run()
                }
            }
        }
    }
}
