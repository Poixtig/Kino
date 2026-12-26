// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.FrameLayout
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import com.poixtig.kino.compose.KinoComposeHostBridge
import com.poixtig.kino.compose.KinoComposeUpdateScreen
import com.poixtig.kino.compose.KinoComposeUpdateUiState
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.ArrayList
import java.util.Locale

/**
 * Software Update screen backed by Compose UI, supporting mirror-first metadata/APK fetching,
 * SHA-256 + signature verification, system installer dispatch, and public Downloads export fallback.
 */
internal class UpdateScreen(
    @JvmField val a: MainActivity,
) {
    @JvmField val updates: UpdateManager = UpdateManager.get(a)
    private var rawNotesCache: String = ""
    private var uiStateHolder: MutableState<KinoComposeUpdateUiState>? = null
    private var hostView: View? = null

    internal class PreviewNotes(
        overview: String?,
        @JvmField val previewItems: List<String>,
        @JvmField val totalItems: Int,
        @JvmField val hiddenItems: Int,
    ) {
        @JvmField val overview: String = overview ?: ""
    }

    fun show() {
        a.renderPage("", "")
        a.updateScreen = this
        val holder = mutableStateOf(snapshotUiState())
        uiStateHolder = holder
        a.scroll?.visibility = View.GONE
        val composeView = KinoComposeHostBridge.createComposeView(a.asActivity()) {
            KinoComposeUpdateScreen(
                state = holder.value,
                onPrimaryClick = { handlePrimaryAction() },
                onSecondaryClick = { if (updates.busy) updates.cancel() else updates.check(true) },
                onViewAllNotesClick = { openFullNotesDialog() },
                onModeClick = { mode() },
                onInstallClick = { install() },
                onChannelClick = { channelDialog() },
            )
        }
        hostView = composeView
        a.root?.addView(composeView, FrameLayout.LayoutParams(-1, -1))
        a.tvInitialFocus = composeView
        refresh()
    }

    private fun handlePrimaryAction() {
        when {
            updates.busy -> updates.cancel()
            updates.ready() -> install()
            updates.available != null -> updates.download()
            else -> updates.check(true)
        }
    }

    private fun snapshotUiState(): KinoComposeUpdateUiState {
        val installed = UpdateManager.installedVersion(a)
        val isTv = a.isTvDevice()
        val platformText = if (isTv) "Android TV 端" else "Android 手机端"
        val release = updates.available
        val chShort = KinoUpdateScreenPolicySupport.channelShortName(updates.channel())
        val chFull = KinoUpdateScreenPolicySupport.channelName(updates.channel())

        val heroTitle = if (release != null) "版本 ${release.version}" else "版本 $installed"
        val heroSub = if (release != null && release.size > 0) {
            val sizeMb = String.format(Locale.US, "%.1f MB", release.size / (1024f * 1024f))
            val tag = if (release.preview) "测试版可用" else "新版本可用"
            "$platformText · $tag · $sizeMb"
        } else {
            "$platformText · $chFull · 已安装 $installed"
        }

        val percentSuffix = if (updates.percent >= 0) " · ${updates.percent}%" else ""
        val statusText = "当前版本 $installed · $chShort\n${updates.message}$percentSuffix\n${modeName(updates.mode())}"

        val primaryText = if (!updates.busy && release == null && updates.lastCheckFailed) {
            "重试检查更新"
        } else {
            resolvePrimaryButtonLabel(updates.busy, updates.downloading, updates.ready(), release?.version, isTv)
        }

        rawNotesCache = release?.notes ?: ""
        val notesHeading: String
        val notesBadge: String
        val notesItems: List<String>
        val viewAllText: String
        if (release != null && !release.notes.isNullOrBlank()) {
            val preview = buildPreviewData(release.notes, TV_PREVIEW_MAX_ITEMS)
            notesHeading = "版本 ${release.version} 更新亮点"
            notesBadge = if (preview.totalItems > 0) "共 ${preview.totalItems} 项" else ""
            val list = ArrayList<String>(preview.previewItems.size + 1)
            if (preview.overview.isNotBlank()) list.add(preview.overview)
            for (item in preview.previewItems) list.add("• $item")
            notesItems = list
            viewAllText = if (preview.hiddenItems > 0) {
                "查看全部更新内容（共 ${preview.totalItems} 项） ›"
            } else {
                "查看完整更新日志  ›"
            }
        } else {
            notesHeading = "版本特性与安全保障"
            notesBadge = ""
            notesItems = listOf(
                "• 镜像站优先加速：检查更新与下载 APK 均优先拉取镜像站资源，异常时自动切换 GitHub",
                "• 平台独立演进：手机端与电视端按各自平台节奏独立发布版本号",
                "• 完整性与签名保护：安装前严格校验 SHA-256 与应用签名，覆盖升级保留全部来源配置与历史记录",
            )
            viewAllText = "查看更新说明详情  ›"
        }

        return KinoComposeUpdateUiState(
            heroVersionTitle = heroTitle,
            heroMetaSubtitle = heroSub,
            statusText = statusText,
            showProgress = updates.busy && updates.percent >= 0,
            progressPercent = updates.percent.coerceIn(0, 100),
            primaryButtonLabel = primaryText,
            showSecondaryButton = !updates.busy && release != null,
            secondaryButtonLabel = "重新检查",
            notesHeading = notesHeading,
            notesCountBadge = notesBadge,
            notesItems = notesItems,
            viewAllNotesLabel = viewAllText,
            modeLabel = "${modeName(updates.mode())}  ›",
            channelLabel = "$chShort  ›",
        )
    }

    private fun openFullNotesDialog() {
        val release = updates.available
        val title = if (release != null && !release.version.isNullOrBlank()) {
            "版本 ${release.version} 完整更新内容"
        } else {
            "版本特性与安全保障"
        }
        val content: CharSequence = if (rawNotesCache.trim().isNotEmpty()) {
            buildStyledNotes(rawNotesCache)
        } else {
            "• 镜像站优先加速：检查更新与下载 APK 均优先拉取镜像站资源，异常时自动切换 GitHub\n" +
                "• 平台独立演进：手机端与电视端按各自平台节奏独立发布版本号\n" +
                "• 完整性与签名保护：安装前严格校验 SHA-256 与应用签名，覆盖升级保留全部片源配置与历史记录"
        }
        val body = a.text("", 14f, 0xffe7e7ea.toInt())
        body.tag = "update-full-notes"
        body.text = content
        body.setLineSpacing(a.dp(5f).toFloat(), 1f)
        body.isFocusable = a.isTvDevice()
        body.isFocusableInTouchMode = a.isTvDevice()
        body.setPadding(a.dp(4f), a.dp(4f), a.dp(4f), a.dp(8f))
        AppDialog.Builder(a)
            .setTitle(title)
            .setWide(true)
            .setReadingView(body)
            .setPositiveButton("关闭", null)
            .show()
    }

    fun refresh() {
        uiStateHolder?.value = snapshotUiState()
    }

    fun channelDialog() {
        val channels = arrayOf("stable", "preview")
        AppDialog.Builder(a)
            .setTitle("更新通道")
            .setMessage("正式版仅推送稳定发布；测试版可抢先体验新界面与实验功能，随时可切回正式版。")
            .setSingleChoiceItems(
                arrayOf<String?>("正式版（稳定发布）", "测试版（抢先体验）"),
                channels.indexOf(updates.channel()),
            ) { _, idx ->
                updates.setChannel(channels[idx])
                refresh()
            }
            .setNegativeButton("返回", null)
            .show()
    }

    fun mode() {
        val modes = arrayOf("notify", "download", "off")
        AppDialog.Builder(a)
            .setTitle("更新方式")
            .setMessage("自动检查至少间隔六小时，仅在应用首页运行时发起。播放过程中不弹出更新窗口；安装始终由你确认。")
            .setSingleChoiceItems(
                arrayOf<String?>("自动检查并提醒", "自动下载后提醒", "仅手动检查"),
                modes.indexOf(updates.mode()),
            ) { _, idx ->
                updates.setMode(modes[idx])
                refresh()
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun openUnknownSourcesSettings(): Boolean {
        val candidates = unknownSourcesSettingsFallbacks(a.packageName, a.isTvDevice())
        for (intent in candidates) {
            try {
                if (a.packageManager.resolveActivity(intent, 0) != null) {
                    a.startActivity(intent)
                    return true
                }
            } catch (_: RuntimeException) {
            }
        }
        for (intent in candidates) {
            try {
                a.startActivity(intent)
                return true
            } catch (_: RuntimeException) {
            }
        }
        return false
    }

    fun install() {
        if (updates.busy) {
            a.toast("请等待当前任务完成")
            return
        }
        if (!updates.ready()) {
            a.toast("请先下载并校验新版")
            return
        }
        if (!canRequestPackageInstallsCompat(a)) {
            val perAppSupported = hasUnknownSourcesSettingsActivity(a.packageManager, a.packageName)
            val dlg = AppDialog.Builder(a)
                .setTitle("需要安装权限")
                .setMessage(
                    if (perAppSupported) {
                        "尚未开启允许安装未知应用的权限。请先前往系统授权页面开启，返回后再点击安装。"
                    } else {
                        "尚未开启未知来源安装权限。请前往「设置 → 账号与安全 → 安装未知来源的应用」开启允许，返回后再点击安装。"
                    },
                )
                .setPositiveButton(if (perAppSupported) "打开授权页面" else "打开安全设置") { _, _ ->
                    if (!openUnknownSourcesSettings()) {
                        a.notice("请前往系统「设置 → 账号与安全 → 安装未知来源的应用」开启允许。")
                    }
                }
                .setNegativeButton("取消", null)
                .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
                .show()
            dlg.getButton(DialogInterface.BUTTON_POSITIVE)?.requestFocus()
            return
        }
        val confirm = AppDialog.Builder(a)
            .setTitle("安装 ${updates.available?.version ?: ""}？")
            .setMessage("覆盖升级将保留所有配置、收藏与观看记录。")
            .setPositiveButton("确定") { _, _ -> prepareInstall() }
            .setNegativeButton("取消", null)
            .setDefaultFocusButton(DialogInterface.BUTTON_POSITIVE)
            .show()
        confirm.getButton(DialogInterface.BUTTON_POSITIVE)?.requestFocus()
    }

    private fun grantInstallerUriPermissions(intent: Intent) {
        try {
            val handlers = a.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
            for (info in handlers) {
                val pkg = info.activityInfo?.packageName
                if (!pkg.isNullOrBlank()) {
                    try {
                        a.grantUriPermission(pkg, UpdateApkProvider.URI, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    } catch (_: RuntimeException) {
                    }
                }
            }
        } catch (_: RuntimeException) {
        }
    }

    private fun launchSystemInstaller(): Boolean {
        for (action in installActionOrder(Build.VERSION.SDK_INT)) {
            val intent = if (action == Intent.ACTION_VIEW) viewInstallIntent() else installIntent()
            grantInstallerUriPermissions(intent)
            try {
                @Suppress("DEPRECATION")
                a.startActivityForResult(intent, INSTALL)
                return true
            } catch (_: RuntimeException) {
            }
        }
        return try {
            val detached = viewInstallIntent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            grantInstallerUriPermissions(detached)
            a.startActivity(detached)
            true
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun showInstallBlockedDialog() {
        AppDialog.Builder(a)
            .setTitle("电视系统限制了应用内直接安装")
            .setMessage(
                "当前电视系统拒绝直接拉起安装器。请确认已在「设置 → 账号与安全」开启「安装未知来源的应用」；" +
                    "也可将已校验的新版安装包保存到本机 Download 目录，直接在电视自带的「媒体中心 / 高清播放器 / 电视管家」中点击安装（无需 U 盘或电脑）。",
            )
            .setPositiveButton("保存到本机下载") { _, _ -> exportVerifiedApkToDownloads() }
            .setNeutralButton("打开安全设置") { _, _ ->
                if (!openUnknownSourcesSettings()) {
                    a.notice("请前往电视「设置 → 账号与安全 → 安装未知来源的应用」开启允许。")
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun exportVerifiedApkToDownloads() {
        val release = updates.available ?: return
        if (updates.busy) return
        val epoch = a.generation
        updates.busy = true
        updates.resetCancellation()
        updates.message = "正在校验并保存到本机下载目录…"
        refresh()
        updates.worker.execute {
            try {
                val apkFile = updates.apk()
                UpdateManager.verifyApk(a, apkFile, release)
                val fileName = exportApkFileName(release.version, a.isTvDevice())
                val savedPath = writeApkToPublicDownloads(a, apkFile, fileName)
                a.ui.post {
                    updates.busy = false
                    updates.message = "安装包已保存到 $savedPath"
                    refresh()
                    if (!a.isFinishing && epoch == a.generation) {
                        AppDialog.Builder(a)
                            .setTitle("已保存到本机下载目录")
                            .setMessage(
                                "保存位置：$savedPath\n\n请打开电视自带的「媒体中心 / 高清播放器 / 文件管理 / 电视管家」，" +
                                    "在「下载 (Download)」文件夹中点击该安装包即可覆盖升级（无需 U 盘或电脑，配置与观看记录全部保留）。",
                            )
                            .setPositiveButton("知道了", null)
                            .show()
                    }
                }
            } catch (err: Exception) {
                a.ui.post {
                    updates.busy = false
                    updates.message = "保存安装包失败，请检查存储权限或使用 U 盘 / 局域网安装"
                    refresh()
                    a.notice("保存到本机下载目录失败：${a.message(err)}")
                }
            }
        }
    }

    fun prepareInstall() {
        val release = updates.available ?: return
        if (updates.busy) return
        val epoch = a.generation
        updates.busy = true
        updates.resetCancellation()
        updates.message = "正在核对安装包…"
        refresh()
        updates.worker.execute {
            try {
                UpdateManager.verifyApk(a, updates.apk(), release)
                a.ui.post {
                    updates.busy = false
                    val attached = hostView?.isAttachedToWindow == true
                    if (!a.foreground || a.isFinishing || a.isDestroyed || epoch != a.generation || updates.cancelled() || !attached) {
                        updates.message = "校验完成，回到软件更新页后可继续安装"
                        return@post
                    }
                    updates.prefs.edit().putInt("pending_code", release.code).apply()
                    if (launchSystemInstaller()) {
                        updates.message = "请在系统安装页面确认或返回"
                    } else {
                        updates.prefs.edit().remove("pending_code").apply()
                        updates.message = "电视系统拦截了直接安装，可保存到本机下载目录安装"
                        showInstallBlockedDialog()
                    }
                    refresh()
                }
            } catch (_: Exception) {
                a.ui.post {
                    updates.busy = false
                    updates.message = "安装包校验失败，请重新下载"
                    refresh()
                }
            }
        }
    }

    companion object {
        const val INSTALL: Int = 1401
        const val TV_PREVIEW_MAX_ITEMS: Int = 4
        const val XIAOMI_TV_SECURITY_ACTION: String = "com.xiaomi.mitv.settings.SECURITY_SETTINGS"
        private const val APK_MIME = "application/vnd.android.package-archive"

        @JvmStatic
        fun buildPreviewData(rawNotes: String?, maxItems: Int): PreviewNotes {
            val limit = maxItems.coerceAtLeast(1)
            val summary = ReleaseNotesFormatter.summarize(rawNotes)
            val flattened = ArrayList<String>()
            for (sec in summary.sections) {
                for (item in sec.items) {
                    if (!item.isNullOrBlank()) flattened.add(item.trim())
                }
            }
            if (flattened.isEmpty()) {
                val fallback = if (summary.overview.isNotEmpty()) summary.overview else (rawNotes?.trim() ?: "")
                if (fallback.isNotEmpty()) flattened.add(fallback)
            }
            val total = flattened.size
            val shown = total.coerceAtMost(limit)
            return PreviewNotes(summary.overview, ArrayList(flattened.subList(0, shown)), total, (total - shown).coerceAtLeast(0))
        }

        @JvmStatic
        @JvmOverloads
        fun resolvePrimaryButtonLabel(
            busy: Boolean,
            downloading: Boolean = true,
            ready: Boolean,
            releaseVersion: String?,
            tvDevice: Boolean,
        ): String = KinoUpdateScreenPolicySupport.resolvePrimaryButtonLabel(busy, downloading, ready, releaseVersion, tvDevice)

        @JvmStatic
        fun buildStyledPreviewNotes(preview: PreviewNotes?): CharSequence {
            if (preview == null || preview.previewItems.isEmpty()) return preview?.overview ?: ""
            val sb = SpannableStringBuilder()
            for (i in preview.previewItems.indices) {
                appendBulletLine(sb, preview.previewItems[i])
                if (i + 1 < preview.previewItems.size) sb.append('\n')
            }
            if (preview.hiddenItems > 0) {
                sb.append("\n\n")
                val start = sb.length
                sb.append("已收纳其余 ").append(preview.hiddenItems.toString()).append(" 项更新内容，点击下方按钮查看完整日志")
                sb.setSpan(ForegroundColorSpan(0xffa4a4a7.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return sb
        }

        @JvmStatic
        fun buildStyledNotes(rawNotes: String?): CharSequence {
            val summary = ReleaseNotesFormatter.summarize(rawNotes)
            if (summary.sections.isEmpty()) {
                return if (summary.overview.isEmpty()) (rawNotes?.trim() ?: "") else summary.overview
            }
            val sb = SpannableStringBuilder()
            if (summary.overview.isNotEmpty()) {
                val start = sb.length
                sb.append(summary.overview)
                sb.setSpan(ForegroundColorSpan(0xffe7e7ea.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("\n\n")
            } else if (summary.totalItems >= 2) {
                val start = sb.length
                sb.append("共整理 ").append(summary.totalItems.toString()).append(" 项重点升级改进")
                sb.setSpan(ForegroundColorSpan(0xffa4a4a7.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append("\n\n")
            }
            val showSectionTitles = summary.sections.size > 1 || summary.totalItems >= 3
            for (i in summary.sections.indices) {
                val section = summary.sections[i]
                if (showSectionTitles) {
                    val start = sb.length
                    sb.append("▎ ").append(section.title)
                    sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(ForegroundColorSpan(0xfff5f5f7.toInt()), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.append('\n')
                }
                for (item in section.items) {
                    appendBulletLine(sb, item)
                    sb.append('\n')
                }
                if (i + 1 < summary.sections.size) sb.append('\n')
            }
            while (sb.isNotEmpty() && sb[sb.length - 1] == '\n') {
                sb.delete(sb.length - 1, sb.length)
            }
            return sb
        }

        private fun appendBulletLine(sb: SpannableStringBuilder, item: String) {
            sb.append("• ")
            val colonIdx = item.indexOf('：')
            if (colonIdx in 1..24) {
                val start = sb.length
                sb.append(item.substring(0, colonIdx + 1))
                sb.setSpan(StyleSpan(Typeface.BOLD), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.setSpan(ForegroundColorSpan(MainActivity.WHITE), start, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sb.append(item.substring(colonIdx + 1))
            } else {
                sb.append(item)
            }
        }

        @JvmStatic
        fun modeName(mode: String?): String = KinoUpdateScreenPolicySupport.modeName(mode)

        @Suppress("DEPRECATION")
        @JvmStatic
        fun hasGlobalUnknownSourcesEnabled(c: Context?): Boolean {
            val resolver = c?.contentResolver ?: return false
            try {
                if (Settings.Secure.getInt(resolver, Settings.Secure.INSTALL_NON_MARKET_APPS, 0) == 1) return true
            } catch (_: Throwable) {
            }
            try {
                if (Settings.Global.getInt(resolver, Settings.Global.INSTALL_NON_MARKET_APPS, 0) == 1) return true
            } catch (_: Throwable) {
            }
            return false
        }

        @JvmStatic
        fun canRequestPackageInstallsCompat(c: Context?): Boolean {
            if (Build.VERSION.SDK_INT < 26) return true
            val pm = c?.packageManager ?: return false
            try {
                if (pm.canRequestPackageInstalls()) return true
            } catch (_: RuntimeException) {
            }
            return hasGlobalUnknownSourcesEnabled(c)
        }

        @JvmStatic
        fun unknownSourcesSettingsActionOrder(tvDevice: Boolean): List<String> =
            KinoUpdateScreenPolicySupport.unknownSourcesSettingsActionOrder(tvDevice, XIAOMI_TV_SECURITY_ACTION)

        @JvmStatic
        fun unknownSourcesSettingsFallbacks(packageName: String?, tvDevice: Boolean): List<Intent> {
            val pkg = packageName?.trim() ?: ""
            val pkgUri = if (pkg.isEmpty()) null else Uri.parse("package:$pkg")
            val intents = ArrayList<Intent>(6)
            if (pkgUri != null) intents.add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, pkgUri))
            intents.add(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))
            if (tvDevice) intents.add(Intent(XIAOMI_TV_SECURITY_ACTION))
            intents.add(Intent(Settings.ACTION_SECURITY_SETTINGS))
            if (pkgUri != null) intents.add(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkgUri))
            intents.add(Intent(Settings.ACTION_SETTINGS))
            return intents
        }

        @JvmStatic
        fun hasUnknownSourcesSettingsActivity(pm: PackageManager?, packageName: String?): Boolean {
            if (pm == null) return false
            val pkg = packageName?.trim() ?: ""
            if (pkg.isNotEmpty()) {
                val scoped = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$pkg"))
                if (pm.resolveActivity(scoped, 0) != null) return true
            }
            return pm.resolveActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), 0) != null
        }

        @JvmStatic
        fun installActionOrder(sdkInt: Int): List<String> =
            KinoUpdateScreenPolicySupport.installActionOrder(sdkInt)

        @JvmStatic
        fun exportApkFileName(version: String?, tvDevice: Boolean): String =
            KinoUpdateScreenPolicySupport.exportApkFileName(version, tvDevice)

        @JvmStatic
        fun shouldPreferDirectInstallOnTv(tvDevice: Boolean, canRequestPackageInstalls: Boolean): Boolean =
            KinoUpdateScreenPolicySupport.shouldPreferDirectInstallOnTv(tvDevice, canRequestPackageInstalls)

        @JvmStatic
        fun installIntent(): Intent =
            Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(UpdateApkProvider.URI, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .putExtra(Intent.EXTRA_RETURN_RESULT, true)
                .apply { clipData = ClipData.newRawUri("Kino update", UpdateApkProvider.URI) }

        @JvmStatic
        fun viewInstallIntent(): Intent =
            Intent(Intent.ACTION_VIEW)
                .setDataAndType(UpdateApkProvider.URI, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                .apply { clipData = ClipData.newRawUri("Kino update", UpdateApkProvider.URI) }

        @Throws(IOException::class)
        private fun writeApkToPublicDownloads(ctx: Context, srcApk: File, fileName: String): String {
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    val values = ContentValues().apply {
                        put(OpenableColumns.DISPLAY_NAME, fileName)
                        put("mime_type", APK_MIME)
                        put("relative_path", "${Environment.DIRECTORY_DOWNLOADS}/Kino")
                    }
                    val uri = ctx.contentResolver.insert(Uri.parse("content://media/external/downloads"), values)
                    if (uri != null) {
                        try {
                            FileInputStream(srcApk).use { input ->
                                val out = ctx.contentResolver.openOutputStream(uri)
                                    ?: throw IOException("无法写入系统下载目录")
                                out.use { transferBytes(input, it) }
                            }
                            return "Download/Kino/$fileName"
                        } catch (err: Exception) {
                            try {
                                ctx.contentResolver.delete(uri, null, null)
                            } catch (_: RuntimeException) {
                            }
                            throw err
                        }
                    }
                } catch (_: Exception) {
                }
            }
            @Suppress("DEPRECATION")
            val publicDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (publicDir != null && (publicDir.isDirectory || publicDir.mkdirs())) {
                val dest = File(publicDir, fileName)
                try {
                    FileInputStream(srcApk).use { input ->
                        FileOutputStream(dest).use { out -> transferBytes(input, out) }
                    }
                    try {
                        MediaScannerConnection.scanFile(ctx, arrayOf(dest.absolutePath), arrayOf(APK_MIME), null)
                    } catch (_: RuntimeException) {
                    }
                    return "Download/$fileName"
                } catch (_: IOException) {
                } catch (_: SecurityException) {
                }
            }
            val appDir = ctx.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
            if (appDir != null && (appDir.isDirectory || appDir.mkdirs())) {
                val dest = File(appDir, fileName)
                FileInputStream(srcApk).use { input ->
                    FileOutputStream(dest).use { out -> transferBytes(input, out) }
                }
                return dest.absolutePath
            }
            throw IOException("系统 Download 目录不可写")
        }

        @Throws(IOException::class)
        private fun transferBytes(input: InputStream, output: OutputStream) {
            val buffer = ByteArray(32_768)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
            output.flush()
        }

        @JvmStatic
        fun result(a: MainActivity) {
            val updates = UpdateManager.get(a)
            updates.prefs.edit().remove("pending_code").apply()
            val blockedOnTv = a.isTvDevice() && !canRequestPackageInstallsCompat(a) && updates.ready()
            if (blockedOnTv) {
                updates.message =
                    "系统未完成安装。可确认「电视设置 → 账号与安全 → 安装未知来源的应用」已开启，或选择「保存到本机下载」后在电视媒体中心安装"
                a.updateScreen?.let { screen ->
                    screen.refresh()
                    screen.showInstallBlockedDialog()
                    return
                }
            } else {
                updates.message = "已返回应用；若取消安装，原版本继续保留"
            }
            a.updateScreen?.refresh()
        }
    }
}
