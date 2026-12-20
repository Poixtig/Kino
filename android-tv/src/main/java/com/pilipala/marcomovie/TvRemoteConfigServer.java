// Copyright (C) 2026 Pilipala
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import com.poixtig.kino.core.KinoLanServerRuntime;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Ephemeral LAN HTTP server hosting the All-in-One Android TV Mobile Web Admin Console.
 *
 * <p>Covers: top navigation bar customization (order, label, visibility, top/left mode),
 * multi-warehouse subscription management, source management, one-click source verification,
 * one-click cleanup (failed sources & caches), and all TV settings.
 *
 * <p>Security posture matches {@link NavCustomizeServer} and {@link ConfigTransferServer}: random
 * ephemeral port, 128-bit hex path token, bounded TTL, LAN-peer restriction, strict Host/Origin &
 * Sec-Fetch-Site CSRF validation, CSP header, and zero external web assets.
 */
final class TvRemoteConfigServer implements Closeable {
    static final long TTL_MS = 15 * 60 * 1000L;
    private static final int MAX_BODY = 256 * 1024;
    private static final String CSP =
            "default-src 'none'; style-src 'unsafe-inline'; script-src 'unsafe-inline'; "
                    + "connect-src 'self'; frame-ancestors 'none'";

    interface AdminDelegate {
        JSONObject buildStateJson() throws Exception;

        JSONObject handleNavAction(JSONObject body) throws Exception;

        JSONObject handleSubsAction(JSONObject body) throws Exception;

        JSONObject handleSitesAction(JSONObject body) throws Exception;

        JSONObject handleVerifyAction(JSONObject body) throws Exception;

        JSONObject getVerifyStatusJson() throws Exception;

        JSONObject handleCleanAction(JSONObject body) throws Exception;

        JSONObject handleSettingsSave(JSONObject body) throws Exception;

        JSONObject handleTmdbTest(JSONObject body) throws Exception;
    }

    private final ServerSocket socket;
    private final String host;
    private final int port;
    private final String token;
    private volatile long expiresAtNanos;
    private final AdminDelegate delegate;
    private final com.poixtig.kino.core.KinoLanServerRuntime.Session workers;
    private volatile boolean closed;

    TvRemoteConfigServer(String lanHost, AdminDelegate delegate) throws IOException {
        this.host = lanHost == null || lanHost.trim().isEmpty() ? "127.0.0.1" : lanHost.trim();
        this.delegate = delegate;
        byte[] rawToken = new byte[16];
        new SecureRandom().nextBytes(rawToken);
        StringBuilder tok = new StringBuilder(32);
        for (byte b : rawToken) tok.append(String.format(Locale.US, "%02x", b & 0xff));
        this.token = tok.toString();
        this.expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(TTL_MS);
        this.socket = new ServerSocket(0, 16, InetAddress.getByName("0.0.0.0"));
        this.port = this.socket.getLocalPort();
        this.workers =
                com.poixtig.kino.core.KinoLanServerRuntime.openSession("tv-remote-admin-http", 6, 0);
        Thread accept =
                new Thread(
                        () -> {
                            while (!closed) {
                                try {
                                    Socket client = socket.accept();
                                    try {
                                        workers.execute(() -> handle(client));
                                    } catch (RejectedExecutionException busy) {
                                        try {
                                            client.close();
                                        } catch (IOException ignored) {
                                        }
                                    }
                                } catch (IOException ignored) {
                                    break;
                                }
                            }
                        },
                        "tv-remote-admin-accept");
        accept.setDaemon(true);
        accept.start();
    }

    String url() {
        return "http://" + host + ":" + port + "/admin/" + token;
    }

    int port() {
        return port;
    }

    String basePath() {
        return "/admin/" + token;
    }

    private boolean expired() {
        return System.nanoTime() > expiresAtNanos;
    }

    /**
     * Stateless admin API dispatcher shared by both the ephemeral QR server and the persistent
     * global phone companion server (/admin/api/*).
     */
    static String dispatchAdminApi(
            AdminDelegate delegate, String method, String apiSubPath, String bodyStr) {
        if (delegate == null) return "{\"ok\":false,\"error\":\"offline\"}";
        String sub = apiSubPath == null ? "" : apiSubPath.trim();
        while (sub.startsWith("/")) sub = sub.substring(1);
        try {
            if ("GET".equalsIgnoreCase(method)) {
                if ("state".equals(sub)) {
                    return wrapOk(delegate.buildStateJson());
                }
                if ("verify/status".equals(sub)) {
                    return wrapOk(delegate.getVerifyStatusJson());
                }
                return "{\"ok\":false,\"error\":\"not_found\"}";
            }
            if ("POST".equalsIgnoreCase(method)) {
                JSONObject req =
                        (bodyStr == null || bodyStr.trim().isEmpty())
                                ? new JSONObject()
                                : new JSONObject(bodyStr);
                JSONObject res;
                if ("nav".equals(sub)) res = delegate.handleNavAction(req);
                else if ("subs".equals(sub)) res = delegate.handleSubsAction(req);
                else if ("sites".equals(sub)) res = delegate.handleSitesAction(req);
                else if ("verify".equals(sub)) res = delegate.handleVerifyAction(req);
                else if ("clean".equals(sub)) res = delegate.handleCleanAction(req);
                else if ("settings".equals(sub)) res = delegate.handleSettingsSave(req);
                else if ("tmdb/test".equals(sub)) res = delegate.handleTmdbTest(req);
                else return "{\"ok\":false,\"error\":\"unknown_endpoint\"}";
                if (res == null) res = new JSONObject().put("ok", true);
                if (!res.has("ok")) res.put("ok", true);
                return res.toString();
            }
        } catch (Throwable err) {
            String msg = err.getMessage();
            if (msg == null || msg.trim().isEmpty()) msg = err.getClass().getSimpleName();
            try {
                return new JSONObject().put("ok", false).put("error", msg).toString();
            } catch (Exception ignored) {
            }
        }
        return "{\"ok\":false,\"error\":\"method_not_allowed\"}";
    }

    private void handle(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(30_000);
            if (!ConfigTransferServer.isAllowedLanPeer(s.getInetAddress())) {
                writeJson(s.getOutputStream(), 403, "{\"ok\":false,\"error\":\"lan_only\"}");
                return;
            }
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            String requestLine = ConfigTransferServer.line(in, 2048);
            if (requestLine == null || requestLine.isEmpty()) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_request\"}");
                return;
            }
            String method = parts[0].trim();
            String path = parts[1].trim();
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);

            Map<String, String> headers = new HashMap<>();
            for (int i = 0; i < 64; i++) {
                String h = ConfigTransferServer.line(in, 4096);
                if (h == null || h.isEmpty()) break;
                int colon = h.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            h.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            h.substring(colon + 1).trim());
                }
            }

            if (expired()) {
                writeJson(out, 410, "{\"ok\":false,\"error\":\"expired\"}");
                return;
            }

            String expectedHost = host + ":" + port;
            String reqHost = headers.get("host");
            if (reqHost == null
                    || (!reqHost.equalsIgnoreCase(expectedHost)
                            && !reqHost.equalsIgnoreCase("127.0.0.1:" + port)
                            && !reqHost.equalsIgnoreCase("localhost:" + port))) {
                writeJson(out, 403, "{\"ok\":false,\"error\":\"host_mismatch\"}");
                return;
            }

            String base = basePath();
            if ("GET".equals(method) && (base.equals(path) || (base + "/").equals(path))) {
                writeHtml(out, 200, buildConsoleHtml(base));
                return;
            }
            if ("GET".equals(method) && (base + "/api/state").equals(path)) {
                try {
                    JSONObject st = delegate != null ? delegate.buildStateJson() : new JSONObject();
                    writeJson(out, 200, wrapOk(st));
                } catch (Throwable err) {
                    String msg = err.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = err.getClass().getSimpleName();
                    JSONObject errObj = new JSONObject();
                    try {
                        errObj.put("ok", false).put("error", msg);
                    } catch (Exception ignored) {
                    }
                    writeJson(out, 200, errObj.toString());
                }
                return;
            }
            if ("GET".equals(method) && (base + "/api/verify/status").equals(path)) {
                try {
                    JSONObject vs =
                            delegate != null ? delegate.getVerifyStatusJson() : new JSONObject();
                    writeJson(out, 200, wrapOk(vs));
                } catch (Throwable err) {
                    writeJson(out, 200, "{\"ok\":false,\"error\":\"verify_status_error\"}");
                }
                return;
            }
            if ("POST".equals(method) && path.startsWith(base + "/api/")) {
                String secFetch = headers.get("sec-fetch-site");
                if (secFetch != null
                        && !"same-origin".equalsIgnoreCase(secFetch)
                        && !"none".equalsIgnoreCase(secFetch)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"cross_site\"}");
                    return;
                }
                String origin = headers.get("origin");
                if (origin != null) {
                    if (!origin.equalsIgnoreCase("http://" + expectedHost)
                            && !origin.equalsIgnoreCase("http://127.0.0.1:" + port)
                            && !origin.equalsIgnoreCase("http://localhost:" + port)) {
                        writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_mismatch\"}");
                        return;
                    }
                } else if (!"same-origin".equalsIgnoreCase(secFetch)) {
                    writeJson(out, 403, "{\"ok\":false,\"error\":\"origin_required\"}");
                    return;
                }
                if (headers.containsKey("transfer-encoding")) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"chunked_not_supported\"}");
                    return;
                }
                int len = 0;
                try {
                    String cl = headers.get("content-length");
                    if (cl != null) len = Integer.parseInt(cl.trim());
                } catch (NumberFormatException ignored) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"bad_length\"}");
                    return;
                }
                if (len < 0 || len > MAX_BODY) {
                    writeJson(out, 413, "{\"ok\":false,\"error\":\"payload_too_large\"}");
                    return;
                }
                String rawBody = readExact(in, len);
                JSONObject reqJson;
                try {
                    reqJson = rawBody.trim().isEmpty() ? new JSONObject() : new JSONObject(rawBody);
                } catch (Exception badJson) {
                    writeJson(out, 400, "{\"ok\":false,\"error\":\"invalid_json\"}");
                    return;
                }
                String route = path.substring((base + "/api/").length());
                try {
                    JSONObject res = dispatchPost(route, reqJson);
                    if (res == null) {
                        writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
                    } else {
                        writeJson(out, 200, res.toString());
                    }
                } catch (Throwable err) {
                    String msg = err.getMessage();
                    if (msg == null || msg.trim().isEmpty()) msg = err.getClass().getSimpleName();
                    JSONObject errObj = new JSONObject();
                    try {
                        errObj.put("ok", false).put("error", msg);
                    } catch (Exception ignored) {
                    }
                    writeJson(out, 200, errObj.toString());
                }
                return;
            }
            writeJson(out, 404, "{\"ok\":false,\"error\":\"not_found\"}");
        } catch (Throwable ignored) {
        }
    }

    private JSONObject dispatchPost(String route, JSONObject req) throws Exception {
        if (delegate == null) {
            return new JSONObject().put("ok", false).put("error", "no_delegate");
        }
        if ("nav".equals(route)) return delegate.handleNavAction(req);
        if ("subs".equals(route)) return delegate.handleSubsAction(req);
        if ("sites".equals(route)) return delegate.handleSitesAction(req);
        if ("verify".equals(route)) return delegate.handleVerifyAction(req);
        if ("clean".equals(route)) return delegate.handleCleanAction(req);
        if ("settings".equals(route)) return delegate.handleSettingsSave(req);
        if ("tmdb/test".equals(route)) return delegate.handleTmdbTest(req);
        return null;
    }

    private static String wrapOk(JSONObject data) {
        try {
            return new JSONObject().put("ok", true).put("data", data).toString();
        } catch (Exception ignored) {
            return "{\"ok\":true,\"data\":{}}";
        }
    }

    private static String readExact(InputStream in, int length) throws IOException {
        return KinoLanServerRuntime.readExactUtf8(in, length);
    }

    private static void writeHtml(OutputStream out, int code, String html) throws IOException {
        KinoLanServerRuntime.writeResponse(
                out, code, "text/html", html, "Content-Security-Policy: " + CSP + "\r\n");
    }

    private static void writeJson(OutputStream out, int code, String json) throws IOException {
        KinoLanServerRuntime.writeResponse(out, code, "application/json", json, null);
    }

    static String buildConsoleHtml(String basePath) {
        return KinoRemoteConfigConsoleHtmlSupport.buildConsoleHtml(basePath);
    }

    @Override
    public void close() {
        closed = true;
        KinoLanServerRuntime.closeQuietly(socket, workers);
    }
}
