package com.pilipala.marcomovie;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * TV & Mobile crash-log review, selective submission, and hybrid GitHub Issue + QR fallback UI.
 *
 * <p>On cold launch (outside Privacy Space), if unsubmitted crash logs exist, shows a concise
 * D-pad friendly review dialog. Submitting attempts automatic HTTPS upload to the GitHub Issue
 * relay first, and seamlessly falls back to a 5-minute LAN QR share page (or direct GitHub Issue
 * QR when offline) on failure.
 */
final class CrashReportDialog {
    private static boolean promptedThisSession;
    private static CrashReportShareServer activeShareServer;
    private static String activeShareCompanionToken = "";
    private static AppDialog activeShareDialog;

    private CrashReportDialog() {}

    static void closeActiveShareSession() {
        KinoCompanionServer.clearActiveRoute(activeShareCompanionToken);
        activeShareCompanionToken = "";
        CrashReportShareServer srv = activeShareServer;
        activeShareServer = null;
        if (srv != null) srv.close();
        AppDialog dlg = activeShareDialog;
        activeShareDialog = null;
        if (dlg != null && dlg.isShowing()) {
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {
            }
        }
    }

    /** Schedules a non-blocking crash-review prompt once per cold launch outside Privacy Space. */
    static void maybePromptOnStartup(final MainActivity a) {
        if (a == null || a.privateMode || promptedThisSession) return;
        a.worker.execute(
                () -> {
                    CrashReportStore.collectHistoricalExitReasons(a);
                    final List<CrashReportStore.CrashReport> pending =
                            CrashReportStore.loadUnsubmittedReports(a.getFilesDir());
                    if (pending.isEmpty()) return;
                    a.ui.postDelayed(
                            () -> {
                                if (a.isFinishing()
                                        || a.isDestroyed()
                                        || a.privateMode
                                        || promptedThisSession) return;
                                if (a.appDialog != null && a.appDialog.isShowing()) return;
                                if (a.current != null && a.current.player) return;
                                promptedThisSession = true;
                                show(a, false);
                            },
                            1500L);
                });
    }

    static void show(final MainActivity a, final boolean manual) {
        if (a == null || a.isFinishing()) return;
        if (a.privateMode) {
            a.toast("隐私空间内不采集也不上报任何崩溃日志");
            return;
        }
        a.worker.execute(
                () -> {
                    CrashReportStore.collectHistoricalExitReasons(a);
                    final List<CrashReportStore.CrashReport> reports =
                            CrashReportStore.loadReports(a.getFilesDir());
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) return;
                                renderReviewDialog(a, reports, manual);
                            });
                });
    }

    private static void renderReviewDialog(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> reports,
            final boolean manual) {
        if (reports.isEmpty()) {
            if (!manual) return;
            new AppDialog.Builder(a)
                    .setTitle("崩溃日志与问题反馈")
                    .setMessage(
                            "本机暂未记录到未处理的应用闪退。\n\n如遇到画面异常、播放卡顿或解析问题，可直接手机扫码导出脱敏运行诊断日志，或一键提交至 GitHub Issue。")
                    .setPositiveButton(
                            "扫码导出诊断",
                            (d, w) -> showRuntimeLogQrDialog(a))
                    .setNeutralButton(
                            "提交 GitHub",
                            (d, w) -> {
                                List<CrashReportStore.CrashReport> single = new ArrayList<>();
                                single.add(CrashReportStore.buildManualDiagnostic(a));
                                startHybridSubmit(a, single, false);
                            })
                    .setNegativeButton("关闭", null)
                    .show();
            return;
        }

        final boolean[] selected = new boolean[reports.size()];
        int defaultSelected = 0;
        for (int i = 0; i < reports.size(); i++) {
            boolean pick = !reports.get(i).submitted || (manual && i == 0);
            selected[i] = pick;
            if (pick) defaultSelected++;
        }
        if (defaultSelected == 0) {
            selected[0] = true;
        }

        LinearLayout panel = a.vertical();
        TextView hint =
                a.text(
                        manual
                                ? "勾选要提交的脱敏日志（已自动隐藏片源地址、网盘凭证与隐私信息）。优先自动创建 GitHub Issue，失败时自动切换手机扫码。"
                                : "检测到上次异常退出，已记录脱敏崩溃日志（不含片源链接与账号信息）。勾选后可一键提交给我们排查，失败时自动切换扫码导出。",
                        12.5f,
                        0xbce2e8f0);
        hint.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(hint, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        LinearLayout listBox = a.vertical();
        final List<View> rowViews = new ArrayList<>();
        for (int i = 0; i < reports.size(); i++) {
            final int idx = i;
            final CrashReportStore.CrashReport r = reports.get(i);
            LinearLayout row = a.row();
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(12), a.dp(9), a.dp(10), a.dp(9));

            final TextView checkView = a.text(selected[idx] ? "[✓]" : "[ ]", 16f, 0xFFF2F4F8);
            checkView.setTypeface(null, Typeface.BOLD);
            LinearLayout.LayoutParams checkLp = new LinearLayout.LayoutParams(a.dp(26), -2);
            row.addView(checkView, checkLp);

            LinearLayout copy = a.vertical();
            String statusTag =
                    r.submitted
                            ? (r.submittedIssueNumber > 0
                                    ? " [已提交 #" + r.submittedIssueNumber + "]"
                                    : " [已提交]")
                            : "";
            TextView titleTv =
                    a.text(
                            r.displayTime() + " · " + r.summary + statusTag,
                            13f,
                            MainActivity.WHITE);
            titleTv.setTypeface(null, Typeface.BOLD);
            titleTv.setSingleLine(true);
            titleTv.setEllipsize(TextUtils.TruncateAt.END);
            copy.addView(titleTv);

            TextView metaTv =
                    a.text(
                            r.kindLabel()
                                    + " · "
                                    + r.deviceModel
                                    + " · Android "
                                    + r.androidRelease
                                    + " (API "
                                    + r.sdkInt
                                    + ")",
                            11.5f,
                            MainActivity.MUTED);
            metaTv.setSingleLine(true);
            metaTv.setEllipsize(TextUtils.TruncateAt.END);
            metaTv.setPadding(0, a.dp(2), 0, 0);
            copy.addView(metaTv);

            LinearLayout.LayoutParams copyLp = new LinearLayout.LayoutParams(0, -2, 1f);
            copyLp.rightMargin = a.dp(8);
            row.addView(copy, copyLp);

            final LinearLayout toggleBox = a.row();
            toggleBox.setFocusable(true);
            toggleBox.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(toggleBox, false);
            toggleBox.setGravity(Gravity.CENTER_VERTICAL);
            toggleBox.addView(row, new LinearLayout.LayoutParams(-1, -2));

            final Runnable restyleRow =
                    () -> {
                        boolean focused = toggleBox.hasFocus();
                        boolean checked = selected[idx];
                        checkView.setText(checked ? "[✓]" : "[ ]");
                        checkView.setTextColor(checked ? 0xFFF2F4F8 : 0x88cbd5e1);
                        GradientDrawable bg = a.bg(focused ? 0x38FFFFFF : 0x1a1e293b, 12);
                        bg.setStroke(
                                Math.max(1, a.dp(focused ? 1.5f : 0.8f)),
                                focused ? 0xFFE8ECF2 : (checked ? 0x55FFFFFF : 0x26ffffff));
                        toggleBox.setBackground(bg);
                    };
            restyleRow.run();
            toggleBox.setOnFocusChangeListener((v, f) -> restyleRow.run());
            toggleBox.setOnClickListener(
                    v -> {
                        selected[idx] = !selected[idx];
                        restyleRow.run();
                    });

            final TextView previewBtn = a.text("预览", 12f, MainActivity.WHITE);
            previewBtn.setFocusable(true);
            previewBtn.setClickable(true);
            UiCompat.setDefaultFocusHighlightEnabled(previewBtn, false);
            previewBtn.setGravity(Gravity.CENTER);
            previewBtn.setPadding(a.dp(10), a.dp(8), a.dp(10), a.dp(8));
            final Runnable restylePreview =
                    () -> {
                        boolean f = previewBtn.hasFocus();
                        GradientDrawable bg = a.bg(f ? 0xffffffff : 0x24ffffff, 10);
                        bg.setStroke(Math.max(1, a.dp(0.8f)), f ? 0xffffffff : 0x33ffffff);
                        previewBtn.setBackground(bg);
                        previewBtn.setTextColor(f ? 0xff10141c : MainActivity.WHITE);
                    };
            restylePreview.run();
            previewBtn.setOnFocusChangeListener((v, f) -> restylePreview.run());
            previewBtn.setOnClickListener(
                    v -> {
                        List<CrashReportStore.CrashReport> one = new ArrayList<>();
                        one.add(r);
                        new AppDialog.Builder(a)
                                .setTitle("脱敏日志预览")
                                .setMessage(CrashReportStore.formatIssueMarkdown(one))
                                .setPositiveButton("返回", null)
                                .show();
                    });

            LinearLayout outerRow = a.row();
            outerRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, -2, 1f);
            tLp.rightMargin = a.dp(8);
            outerRow.addView(toggleBox, tLp);
            outerRow.addView(previewBtn, new LinearLayout.LayoutParams(-2, -2));

            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(-1, -2);
            if (i + 1 < reports.size()) rowLp.bottomMargin = a.dp(8);
            listBox.addView(outerRow, rowLp);
            rowViews.add(toggleBox);
        }
        scroll.addView(listBox, new LinearLayout.LayoutParams(-1, -2));
        int maxListH =
                Math.min(a.dp(230), Math.max(a.dp(130), Math.round(a.windowHeight() * 0.38f)));
        panel.addView(
                scroll,
                new LinearLayout.LayoutParams(-1, Math.min(maxListH, a.dp(reports.size() * 64))));

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle(manual ? "崩溃日志与问题反馈" : "上次异常退出 · 提交崩溃日志")
                        .setView(panel)
                        .setPositiveButton(
                                "扫码导出所选",
                                (d, w) -> {
                                    List<CrashReportStore.CrashReport> chosen = new ArrayList<>();
                                    for (int i = 0; i < reports.size(); i++) {
                                        if (selected[i]) chosen.add(reports.get(i));
                                    }
                                    if (chosen.isEmpty()) {
                                        a.toast("请至少勾选一条日志");
                                        return;
                                    }
                                    showQrFallbackDialog(a, chosen, "");
                                })
                        .setNeutralButton(
                                "提交 GitHub",
                                (d, w) -> {
                                    List<CrashReportStore.CrashReport> chosen = new ArrayList<>();
                                    for (int i = 0; i < reports.size(); i++) {
                                        if (selected[i]) chosen.add(reports.get(i));
                                    }
                                    if (chosen.isEmpty()) {
                                        a.toast("请至少勾选一条日志");
                                        return;
                                    }
                                    startHybridSubmit(a, chosen, true);
                                })
                        .setNegativeButton(
                                "清空记录",
                                (d, w) -> {
                                    CrashReportStore.clearAll(a.getFilesDir());
                                    a.toast("已清空本地崩溃日志");
                                })
                        .create();
        dialog.show();
        if (dialog.getButton(-1) != null) {
            dialog.getButton(-1).requestFocus();
        } else if (!rowViews.isEmpty()) {
            rowViews.get(0).requestFocus();
        }
    }

    private static void startHybridSubmit(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> chosen,
            final boolean persistSubmittedFlag) {
        a.toast("正在自动提交崩溃日志至 GitHub Issue…");
        a.worker.execute(
                () -> {
                    final CrashReportUploader.UploadResult res = CrashReportUploader.submit(chosen);
                    if (res.ok && persistSubmittedFlag) {
                        CrashReportStore.markSubmitted(
                                a.getFilesDir(), chosen, res.issueNumber, res.issueUrl);
                    }
                    a.ui.post(
                            () -> {
                                if (a.isFinishing() || a.isDestroyed()) return;
                                if (res.ok) {
                                    String tag =
                                            res.issueNumber > 0 ? ("#" + res.issueNumber) : "成功";
                                    new AppDialog.Builder(a)
                                            .setTitle("崩溃日志提交成功")
                                            .setMessage(
                                                    "已自动提交脱敏日志至 GitHub Issue "
                                                            + tag
                                                            + "。\n\n感谢你的反馈，我们会尽快跟进修复。"
                                                            + (res.issueUrl.isEmpty()
                                                                    ? ""
                                                                    : ("\n\n地址：" + res.issueUrl)))
                                            .setPositiveButton("知道了", null)
                                            .show();
                                } else {
                                    showQrFallbackDialog(a, chosen, res.errorMessage);
                                }
                            });
                });
    }

    static void showRuntimeLogQrDialog(final MainActivity a) {
        if (a == null || a.isFinishing()) return;
        closeActiveShareSession();
        String rawDump = AppLog.dump();
        String sanitizedLogs = CrashReportStore.sanitize(rawDump);
        if (sanitizedLogs.isEmpty()) {
            sanitizedLogs = "当前运行正常，暂无异常或告警记录。";
        }
        String version = UpdateManager.installedVersion(a);
        AppLog.setAppVersion(version);
        String body =
                "# Kino 运行日志（已脱敏）\n"
                        + "- Version: "
                        + version
                        + "\n"
                        + "- Android: "
                        + android.os.Build.VERSION.RELEASE
                        + " (API "
                        + android.os.Build.VERSION.SDK_INT
                        + ")\n\n"
                        + sanitizedLogs;
        CrashReportShareServer server = null;
        String qrTargetUrl = "";
        boolean lanMode = false;
        if (!KinoCompanionServer.isRunning()) {
            KinoCompanionServer.start(a);
        }
        if (KinoCompanionServer.isRunning() && KinoCompanionServer.listeningPort() > 0) {
            String companionExport =
                    KinoCompanionServer.registerExportPage(
                            "runtime",
                            "Kino 运行日志（已脱敏）",
                            "版本 " + version + " · 完整运行日志",
                            body,
                            "Kino-runtime-log.txt",
                            "");
            if (!companionExport.isEmpty()) {
                qrTargetUrl = companionExport;
                lanMode = true;
            }
        }
        if (!lanMode) {
            try {
                String ip = PhoneConfigDialog.lanAddress();
                if (ip != null && !ip.isEmpty() && !"127.0.0.1".equals(ip)) {
                    server =
                            new CrashReportShareServer(
                                    "Kino 运行日志（已脱敏）",
                                    "版本 " + version + " · 完整运行日志",
                                    body,
                                    "Kino-runtime-log.txt",
                                    "");
                    qrTargetUrl = server.address(ip);
                    lanMode = true;
                    activeShareServer = server;
                }
            } catch (Exception ignored) {
                if (server != null) server.close();
            }
        }
        if (!lanMode) {
            a.toast("未检测到局域网 IP，请确认电视已连接 Wi-Fi 或网线");
            return;
        }
        LinearLayout panel = a.vertical();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView note =
                a.text(
                        "请用手机连接同一局域网并扫码，打开后可一键复制或下载完整脱敏运行日志（.txt）：",
                        13f,
                        0xbce2e8f0);
        note.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(note, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        int qrSize = Math.min(a.dp(172), Math.max(a.dp(132), Math.round(a.windowHeight() * 0.28f)));
        Bitmap qrBmp = renderQrBitmap(qrTargetUrl, qrSize);
        if (qrBmp != null) {
            ImageView qr = new ImageView(a);
            qr.setTag("runtime-log-qr");
            qr.setContentDescription("运行日志扫码导出二维码");
            qr.setImageBitmap(qrBmp);
            panel.addView(qr, new LinearLayout.LayoutParams(qrSize, qrSize));
        }

        TextView urlTv = a.text(qrTargetUrl, 13f, 0xFFE8ECF2);
        urlTv.setTypeface(Typeface.MONOSPACE);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setSingleLine(false);
        urlTv.setMaxLines(3);
        urlTv.setPadding(0, a.dp(8), 0, 0);
        panel.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));

        TextView expireTv =
                a.text("局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务", 11.5f, MainActivity.MUTED);
        expireTv.setGravity(Gravity.CENTER);
        expireTv.setPadding(0, a.dp(4), 0, 0);
        panel.addView(expireTv, new LinearLayout.LayoutParams(-1, -2));

        final Runnable expiry = CrashReportDialog::closeActiveShareSession;
        final AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("扫码导出运行日志")
                        .setView(panel)
                        .setPositiveButton("完成", null)
                        .create();
        activeShareDialog = dlg;
        dlg.setOnDismissListener(
                d -> {
                    a.ui.removeCallbacks(expiry);
                    if (activeShareDialog == dlg) activeShareDialog = null;
                    KinoCompanionServer.clearExportRoute("runtime");
                    CrashReportShareServer s = activeShareServer;
                    activeShareServer = null;
                    if (s != null) s.close();
                });
        dlg.show();
        if (dlg.getButton(-1) != null) dlg.getButton(-1).requestFocus();
        a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5));
    }

    private static void showQrFallbackDialog(
            final MainActivity a,
            final List<CrashReportStore.CrashReport> chosen,
            final String failureReason) {
        closeActiveShareSession();
        String qrTargetUrl;
        boolean lanMode = false;
        CrashReportShareServer server = null;
        String companionExport = "";
        if (!KinoCompanionServer.isRunning()) {
            KinoCompanionServer.start(a);
        }
        if (KinoCompanionServer.isRunning() && KinoCompanionServer.listeningPort() > 0) {
            companionExport =
                    KinoCompanionServer.registerExportPage(
                            "crash",
                            "Kino 崩溃日志（已脱敏）",
                            CrashReportStore.formatIssueTitle(chosen),
                            CrashReportStore.formatIssueMarkdown(chosen),
                            "Kino-crash-report.txt",
                            CrashReportStore.buildGithubNewIssueUrl(chosen));
        }
        if (!companionExport.isEmpty()) {
            qrTargetUrl = companionExport;
            lanMode = true;
        } else {
            try {
                String ip = PhoneConfigDialog.lanAddress();
                if (ip != null && !ip.isEmpty() && !"127.0.0.1".equals(ip)) {
                    server = new CrashReportShareServer(chosen);
                    qrTargetUrl = server.address(ip);
                    lanMode = true;
                    activeShareServer = server;
                } else {
                    qrTargetUrl = CrashReportStore.buildGithubNewIssueUrl(chosen);
                }
            } catch (Exception ignored) {
                if (server != null) server.close();
                qrTargetUrl = CrashReportStore.buildGithubNewIssueUrl(chosen);
            }
        }

        LinearLayout panel = a.vertical();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        boolean isFallback = failureReason != null && !failureReason.isEmpty();
        TextView note =
                a.text(
                        lanMode
                                ? ((isFallback ? ("自动提交 GitHub 失败（" + failureReason + "）。\n") : "")
                                        + "请用手机连接同一局域网并扫码，打开后可一键复制、下载 .txt 完整脱敏日志或前往 GitHub 提交 Issue：")
                                : ((isFallback ? ("自动提交 GitHub 失败（" + failureReason + "）。\n") : "")
                                        + "未检测到局域网地址，请直接用手机扫码打开预填好的 GitHub Issue 提交页："),
                        13f,
                        0xbce2e8f0);
        note.setLineSpacing(a.dp(2.5f), 1f);
        panel.addView(note, new LinearLayout.LayoutParams(-1, -2));
        a.gap(panel, 10);

        int qrSize = Math.min(a.dp(172), Math.max(a.dp(132), Math.round(a.windowHeight() * 0.28f)));
        Bitmap qrBmp = renderQrBitmap(qrTargetUrl, qrSize);
        if (qrBmp != null) {
            ImageView qr = new ImageView(a);
            qr.setTag("crash-fallback-qr");
            qr.setContentDescription("崩溃日志扫码反馈二维码");
            qr.setImageBitmap(qrBmp);
            panel.addView(qr, new LinearLayout.LayoutParams(qrSize, qrSize));
        }

        TextView urlTv =
                a.text(
                        lanMode
                                ? qrTargetUrl
                                : CrashReportStore.GITHUB_ISSUES_NEW_URL,
                        13f,
                        0xFFE8ECF2);
        urlTv.setTypeface(Typeface.MONOSPACE);
        urlTv.setGravity(Gravity.CENTER);
        urlTv.setSingleLine(false);
        urlTv.setMaxLines(3);
        urlTv.setPadding(0, a.dp(8), 0, 0);
        panel.addView(urlTv, new LinearLayout.LayoutParams(-1, -2));

        TextView expireTv =
                a.text(
                        lanMode ? "局域网扫码页有效 5 分钟 · 关闭弹窗立即停止服务" : "扫码将携带脱敏摘要直达 GitHub Issue",
                        11.5f,
                        MainActivity.MUTED);
        expireTv.setGravity(Gravity.CENTER);
        expireTv.setPadding(0, a.dp(4), 0, 0);
        panel.addView(expireTv, new LinearLayout.LayoutParams(-1, -2));

        final Runnable expiry = CrashReportDialog::closeActiveShareSession;
        final AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("扫码提交崩溃日志")
                        .setView(panel)
                        .setNeutralButton(
                                "重试自动提交",
                                (d, w) -> {
                                    closeActiveShareSession();
                                    startHybridSubmit(a, chosen, true);
                                })
                        .setPositiveButton("完成", null)
                        .create();
        activeShareDialog = dlg;
        dlg.setOnDismissListener(
                d -> {
                    a.ui.removeCallbacks(expiry);
                    if (activeShareDialog == dlg) activeShareDialog = null;
                    KinoCompanionServer.clearExportRoute("crash");
                    CrashReportShareServer s = activeShareServer;
                    activeShareServer = null;
                    if (s != null) s.close();
                });
        dlg.show();
        if (dlg.getButton(-1) != null) dlg.getButton(-1).requestFocus();
        if (lanMode) {
            a.ui.postDelayed(expiry, TimeUnit.MINUTES.toMillis(5));
        }
    }

    static Bitmap renderQrBitmap(String content, int sizePx) {
        if (content == null || content.isEmpty() || sizePx <= 0) return null;
        try {
            BitMatrix matrix =
                    new QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, sizePx, sizePx);
            int[] pixels = new int[sizePx * sizePx];
            for (int y = 0; y < sizePx; y++) {
                for (int x = 0; x < sizePx; x++) {
                    pixels[y * sizePx + x] = matrix.get(x, y) ? Color.BLACK : Color.WHITE;
                }
            }
            return Bitmap.createBitmap(pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }
}
