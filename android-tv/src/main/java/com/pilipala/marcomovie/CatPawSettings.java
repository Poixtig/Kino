package com.pilipala.marcomovie;

import android.app.Dialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.pilipala.catpaw.CatPawHost;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/** Explicit local settings entry; the source owns its login and configuration UI. */
final class CatPawSettings {
    private static final java.util.regex.Pattern RX_CRLF =
            java.util.regex.Pattern.compile("\r\n");
    private static final String TV_FOCUS_ASSIST_JS =
            "(function(){try{"
                    + "if(!document.getElementById('marco-tv-focus-css')){"
                    + "var s=document.createElement('style');s.id='marco-tv-focus-css';"
                    + "s.textContent='*:focus{outline:3px solid #ffffff !important;outline-offset:2px !important;box-shadow:0 0 0 5px rgba(10,132,255,0.72) !important;}';"
                    + "document.head&&document.head.appendChild(s);}"
                    + "document.addEventListener('focusin',function(e){"
                    + "if(e&&e.target&&e.target.scrollIntoView){"
                    + "e.target.scrollIntoView({block:'center',inline:'nearest'});}},true);"
                    + "}catch(_e){}})();";

    static boolean available(MainActivity a) {
        if (a.config == null) return false;
        for (Cms.Site site : a.config.sites) if (site.api.startsWith("catpaw://")) return true;
        return false;
    }

    static void choose(MainActivity a) {
        java.util.LinkedHashMap<String, Cms.Site> bundles = new java.util.LinkedHashMap<>();
        if (a.config == null) return;
        for (Cms.Site site : a.config.sites)
            if (site.api.startsWith("catpaw://"))
                bundles.put(android.net.Uri.parse(site.api).getHost(), site);
        java.util.ArrayList<Cms.Site> sites = new java.util.ArrayList<>(bundles.values());
        if (sites.isEmpty()) return;
        if (sites.size() == 1) {
            open(a, sites.get(0));
            return;
        }
        String[] names = new String[sites.size()];
        for (int i = 0; i < names.length; i++) names[i] = sites.get(i).name;
        new AppDialog.Builder(a)
                .setTitle("选择 CatPaw 订阅")
                .wrapChoices()
                .setItems(names, (dialog, index) -> open(a, sites.get(index)))
                .setNegativeButton("取消", null)
                .show();
    }

    static void open(MainActivity a, Cms.Site site) {
        a.notice("正在打开 CatPaw 本机配置");
        a.worker.execute(
                () -> {
                    try {
                        final String address = new CatPawHost(a).settings(site.api);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing() || a.isDestroyed()) return;
                                    final Dialog dialog = new TvRemoteDialog(a);
                                    dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
                                    if (dialog.getWindow() != null) {
                                        dialog.getWindow()
                                                .setBackgroundDrawable(
                                                        new ColorDrawable(Color.TRANSPARENT));
                                        dialog.getWindow().getDecorView().setTag("app-dialog");
                                        if (a.isTvDevice()) {
                                            dialog.getWindow()
                                                    .getDecorView()
                                                    .setSystemUiVisibility(5894);
                                        }
                                    }

                                    LinearLayout page = a.vertical();
                                    page.setBackgroundColor(TvV17Theme.BACKGROUND);

                                    final WebView web;
                                    try {
                                        web = new WebView(a);
                                        web.getSettings().setJavaScriptEnabled(true);
                                        web.getSettings().setDomStorageEnabled(true);
                                        web.getSettings().setAllowFileAccess(false);
                                        web.getSettings().setAllowContentAccess(false);
                                        web.getSettings().setLoadWithOverviewMode(true);
                                        web.getSettings().setUseWideViewPort(true);
                                        web.setFocusable(true);
                                        web.setFocusableInTouchMode(true);
                                        web.setWebViewClient(
                                                new WebViewClient() {
                                                    @Override
                                                    public boolean shouldOverrideUrlLoading(
                                                            WebView view, String url) {
                                                        String scheme = Uri.parse(url).getScheme();
                                                        return !"https".equals(scheme)
                                                                && !"http".equals(scheme);
                                                    }

                                                    @Override
                                                    public void onPageFinished(
                                                            WebView view, String url) {
                                                        super.onPageFinished(view, url);
                                                        if (a.isTvDevice()) {
                                                            view.evaluateJavascript(
                                                                    TV_FOCUS_ASSIST_JS, null);
                                                        }
                                                    }
                                                });
                                    } catch (Throwable unavailable) {
                                        AppLog.w(
                                                "CatPawSettings",
                                                "System WebView unavailable",
                                                unavailable);
                                        a.notice("当前系统缺少 WebView 组件，无法打开本机网页配置");
                                        return;
                                    }

                                    final LanCatPawRelay[] activeRelay = {null};

                                    LinearLayout topBar = a.vertical();
                                    topBar.setClipChildren(false);
                                    topBar.setClipToPadding(false);
                                    topBar.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(8));
                                    topBar.setBackground(
                                            TvV17Surface.panel(
                                                    new TvV17Theme(1f, 1f, a.reduced, false), 0f));

                                    HorizontalScrollView toolbarScroll =
                                            new HorizontalScrollView(a);
                                    toolbarScroll.setHorizontalScrollBarEnabled(false);
                                    toolbarScroll.setClipChildren(false);
                                    toolbarScroll.setClipToPadding(false);
                                    LinearLayout btnRow = a.row();
                                    btnRow.setClipChildren(false);
                                    btnRow.setClipToPadding(false);
                                    btnRow.setGravity(Gravity.CENTER_VERTICAL);

                                    final Button backBtn =
                                            a.navButton(
                                                    "‹ 返回",
                                                    "catpaw-settings-back",
                                                    dialog::dismiss);
                                    Button webBackBtn =
                                            a.navButton(
                                                    "网页后退",
                                                    "catpaw-web-back",
                                                    () -> {
                                                        if (web.canGoBack()) web.goBack();
                                                        else a.toast("当前已是配置首页");
                                                    });
                                    Button reloadBtn =
                                            a.navButton("刷新", "catpaw-web-reload", web::reload);
                                    Button focusWebBtn =
                                            a.navButton(
                                                    "聚焦网页", "catpaw-web-focus", web::requestFocus);
                                    Button phoneAssistBtn =
                                            a.navButton(
                                                    "手机扫码代配",
                                                    "catpaw-phone-assist",
                                                    () -> openLanPhoneAssist(a, site, activeRelay));

                                    Button[] barBtns = {
                                        backBtn, webBackBtn, reloadBtn, focusWebBtn, phoneAssistBtn
                                    };
                                    for (int i = 0; i < barBtns.length; i++) {
                                        Button b = barBtns[i];
                                        b.setTextSize(14f);
                                        b.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                                        LinearLayout.LayoutParams blp =
                                                new LinearLayout.LayoutParams(-2, a.dp(36));
                                        if (i + 1 < barBtns.length) blp.rightMargin = a.dp(8);
                                        btnRow.addView(b, blp);
                                    }
                                    toolbarScroll.addView(btnRow);
                                    topBar.addView(
                                            toolbarScroll, new LinearLayout.LayoutParams(-1, -2));

                                    if (a.isTvDevice()) {
                                        TextView guide =
                                                a.text(
                                                        "遥控提示：按「聚焦网页」后用方向键切换网页控件，按「菜单键」跳回顶栏，复杂表单推荐点击「手机扫码代配」。",
                                                        11.5f,
                                                        TvV17Theme.MUTED);
                                        guide.setPadding(a.dp(2), a.dp(6), a.dp(2), 0);
                                        topBar.addView(
                                                guide, new LinearLayout.LayoutParams(-1, -2));
                                    }
                                    page.addView(topBar, new LinearLayout.LayoutParams(-1, -2));
                                    page.addView(web, new LinearLayout.LayoutParams(-1, 0, 1));

                                    dialog.setOnKeyListener(
                                            (d, keyCode, event) -> {
                                                if (event.getAction() != KeyEvent.ACTION_UP) {
                                                    return false;
                                                }
                                                if (keyCode == KeyEvent.KEYCODE_BACK
                                                        && web.canGoBack()) {
                                                    web.goBack();
                                                    return true;
                                                }
                                                if (keyCode == KeyEvent.KEYCODE_MENU) {
                                                    backBtn.requestFocus();
                                                    return true;
                                                }
                                                return false;
                                            });
                                    final TvDialogFocusCoordinator.Token focusToken =
                                            TvDialogFocusCoordinator.captureAndRegister(
                                                    a, dialog, null, null);
                                    dialog.setContentView(page);
                                    dialog.setOnDismissListener(
                                            d -> {
                                                if (activeRelay[0] != null) {
                                                    activeRelay[0].close();
                                                    activeRelay[0] = null;
                                                }
                                                web.stopLoading();
                                                web.destroy();
                                                TvDialogFocusCoordinator.onDismiss(
                                                        a, dialog, focusToken, false);
                                            });
                                    dialog.show();
                                    if (dialog.getWindow() != null)
                                        dialog.getWindow().setLayout(-1, -1);
                                    web.loadUrl(address);
                                    if (a.isTvDevice()) {
                                        backBtn.post(backBtn::requestFocus);
                                    }
                                });
                    } catch (Exception failure) {
                        a.ui.post(() -> a.notice("无法打开本机配置，请确认 CatPaw 订阅已成功导入"));
                    }
                });
    }

    private static void openLanPhoneAssist(
            final MainActivity a, final Cms.Site site, final LanCatPawRelay[] activeRelayHolder) {
        a.toast("正在准备手机局域网代配通道…");
        a.worker.execute(
                () -> {
                    try {
                        String lanIp = PhoneConfigDialog.lanAddress();
                        String localAuthUrl = new CatPawHost(a).settings(site.api);
                        Uri uri = Uri.parse(localAuthUrl);
                        int targetPort = uri.getPort();
                        String path = uri.getEncodedPath();
                        if (targetPort <= 0 || path == null || path.isEmpty()) {
                            throw new IOException("Invalid CatPaw local URL");
                        }
                        String query = uri.getEncodedQuery();
                        String targetPath =
                                query != null && !query.isEmpty() ? (path + "?" + query) : path;
                        if (activeRelayHolder[0] != null) {
                            activeRelayHolder[0].close();
                        }
                        final LanCatPawRelay relay = new LanCatPawRelay(lanIp, targetPort);
                        activeRelayHolder[0] = relay;
                        final String lanUrl = "http://" + lanIp + ":" + relay.port + targetPath;
                        a.ui.post(() -> showLanAssistDialog(a, lanUrl, relay, activeRelayHolder));
                    } catch (Throwable err) {
                        a.ui.post(() -> showOfflineAssistGuide(a));
                    }
                });
    }

    private static void showLanAssistDialog(
            final MainActivity a,
            final String lanUrl,
            final LanCatPawRelay relay,
            final LanCatPawRelay[] activeRelayHolder) {
        if (a.isFinishing() || a.isDestroyed()) {
            relay.close();
            return;
        }
        LinearLayout box = a.vertical();
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView tip =
                a.text(
                        "1. 确保手机与电视连接同一 Wi-Fi / 局域网\n2. 手机浏览器扫码或访问下方地址完成 CatPaw 配置\n3. 提交后电视端关闭本窗口即可生效：",
                        13f,
                        0xffd8e0ea);
        tip.setLineSpacing(a.dp(3), 1f);
        tip.setPadding(0, 0, 0, a.dp(10));
        box.addView(tip, new LinearLayout.LayoutParams(-1, -2));

        int sz = a.dp(156);
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.WHITE);
        frame.setCornerRadius(a.dp(12));
        iv.setBackground(frame);
        int pad = a.dp(8);
        iv.setPadding(pad, pad, pad, pad);
        try {
            Bitmap bmp = TvQrInputHelper.renderQrBitmap(lanUrl, sz);
            if (bmp != null) iv.setImageBitmap(bmp);
        } catch (Exception ignored) {
        }
        box.addView(iv, new LinearLayout.LayoutParams(sz + pad * 2, sz + pad * 2));

        TextView urlView = a.text(lanUrl, 12f, 0xff5ac8fa);
        urlView.setGravity(Gravity.CENTER);
        urlView.setPadding(0, a.dp(8), 0, 0);
        box.addView(urlView, new LinearLayout.LayoutParams(-1, -2));

        AppDialog dlg =
                new AppDialog.Builder(a)
                        .setTitle("CatPaw 手机扫码代配")
                        .setView(box)
                        .setNegativeButton("关闭代配", null)
                        .create();
        dlg.setOnDismissListener(
                d -> {
                    relay.close();
                    if (activeRelayHolder[0] == relay) activeRelayHolder[0] = null;
                });
        dlg.show();
    }

    private static void showOfflineAssistGuide(MainActivity a) {
        if (a.isFinishing() || a.isDestroyed()) return;
        new AppDialog.Builder(a)
                .setTitle("局域网手机代配指引")
                .setMessage(
                        "暂未检测到可用局域网 IP。\n\n"
                                + "1. 请先确认电视已连接家庭 Wi-Fi 或有线局域网。\n"
                                + "2. 您仍可点击顶栏「聚焦网页」直接用电视遥控器方向键操作 CatPaw 页面。\n"
                                + "3. 若需批量填写复杂表单，连网后点击「手机扫码代配」即可在手机浏览器中完成。")
                .setNegativeButton("知道了", null)
                .show();
    }

    /**
     * Bounded site-local HTTP relay forwarding LAN phone requests to CatPawHost's 127.0.0.1 server
     * while rewriting Host/Origin headers to satisfy host.cjs local-only checks.
     */
    static final class LanCatPawRelay implements Closeable {
        private static final int MAX_REQUEST_BYTES = 32 * 1024;
        private static final int SOCKET_TIMEOUT_MS = 10000;

        final String lanIp;
        final int targetPort;
        final int port;
        private final ServerSocket serverSocket;
        private final java.util.concurrent.ExecutorService clientPool =
                com.poixtig.kino.core.KinoExecutors.newBoundedPool("catpaw-lan-req", 4, 30L);
        private volatile boolean closed;

        LanCatPawRelay(String lanIp, int targetPort) throws IOException {
            this.lanIp = lanIp;
            this.targetPort = targetPort;
            this.serverSocket = new ServerSocket(0, 16, InetAddress.getByName(lanIp));
            this.port = this.serverSocket.getLocalPort();
            Thread acceptThread = new Thread(this::acceptLoop, "catpaw-lan-relay-" + this.port);
            acceptThread.setDaemon(true);
            acceptThread.start();
        }

        private void acceptLoop() {
            while (!closed) {
                try {
                    final Socket client = serverSocket.accept();
                    InetAddress remote = client.getInetAddress();
                    if (remote == null
                            || (!remote.isSiteLocalAddress() && !remote.isLoopbackAddress())) {
                        safeClose(client);
                        continue;
                    }
                    try {
                        clientPool.execute(() -> handleClient(client));
                    } catch (Throwable rejected) {
                        safeClose(client);
                    }
                } catch (IOException ignored) {
                    if (closed) break;
                }
            }
        }

        private void handleClient(Socket client) {
            Socket upstream = null;
            try {
                client.setSoTimeout(SOCKET_TIMEOUT_MS);
                InputStream in = new BufferedInputStream(client.getInputStream());
                byte[] reqBytes = readHttpRequest(in);
                if (reqBytes == null || reqBytes.length == 0) {
                    return;
                }
                if (!isAllowedRelayHost(reqBytes, lanIp, port)) {
                    OutputStream cliOut = client.getOutputStream();
                    cliOut.write(
                            ("HTTP/1.1 403 Forbidden\r\n"
                                            + "Content-Type: text/plain; charset=utf-8\r\n"
                                            + "Content-Length: 9\r\n"
                                            + "Connection: close\r\n\r\n"
                                            + "Forbidden")
                                    .getBytes(StandardCharsets.ISO_8859_1));
                    cliOut.flush();
                    return;
                }
                byte[] rewrittenReq =
                        rewriteRequestHeaders(
                                reqBytes,
                                "127.0.0.1:" + targetPort,
                                "http://127.0.0.1:" + targetPort);

                upstream = new Socket("127.0.0.1", targetPort);
                upstream.setSoTimeout(SOCKET_TIMEOUT_MS);
                OutputStream upOut = upstream.getOutputStream();
                upOut.write(rewrittenReq);
                upOut.flush();

                byte[] rawResp = readAllBounded(upstream.getInputStream(), 512 * 1024);
                byte[] finalResp =
                        rewriteResponseHost(rawResp, "127.0.0.1:" + targetPort, lanIp + ":" + port);
                OutputStream cliOut = client.getOutputStream();
                cliOut.write(finalResp);
                cliOut.flush();
            } catch (Throwable ignored) {
            } finally {
                safeClose(upstream);
                safeClose(client);
            }
        }

        private static byte[] readHttpRequest(InputStream in) throws IOException {
            return KinoCatPawRelayHttpSupport.readHttpRequest(in);
        }

        static boolean isAllowedRelayHost(byte[] rawReq, String lanIp, int relayPort) {
            return KinoCatPawRelayHttpSupport.isAllowedRelayHost(rawReq, lanIp, relayPort);
        }

        static byte[] rewriteRequestHeaders(byte[] raw, String targetHost, String targetOrigin) {
            return KinoCatPawRelayHttpSupport.rewriteRequestHeaders(raw, targetHost, targetOrigin);
        }

        static byte[] rewriteResponseHost(
                byte[] rawResp, String localHostPort, String lanHostPort) {
            return KinoCatPawRelayHttpSupport.rewriteResponseHost(
                    rawResp, localHostPort, lanHostPort);
        }

        private static byte[] readAllBounded(InputStream in, int maxBytes) throws IOException {
            return KinoCatPawRelayHttpSupport.readAllBounded(in, maxBytes);
        }

        private static void safeClose(Closeable c) {
            KinoCatPawRelayHttpSupport.safeClose(c);
        }

        @Override
        public void close() {
            closed = true;
            safeClose(serverSocket);
            clientPool.shutdownNow();
        }
    }
}
