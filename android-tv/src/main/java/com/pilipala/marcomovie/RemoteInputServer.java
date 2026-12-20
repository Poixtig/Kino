package com.pilipala.marcomovie;

import com.poixtig.kino.core.KinoLanServerRuntime;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/**
 * Short-lived, token-scoped LAN HTTP server for TV QR mobile input on any text field (URL,
 * credentials, device name, multiline rule/M3U, or numeric PIN). Enforces LAN peer checks, Host
 * header validation, and Origin / Sec-Fetch-Site CSRF guards.
 */
final class RemoteInputServer implements Closeable {
    static final int MAX_BODY_BYTES = 128 * 1024;
    static final int MAX_FILE_BYTES = LiveCatalog.MAX_BYTES;
    static final int DEFAULT_MAX_CHARS = 8192;

    static final class FieldSpec {
        final String title;
        final String hint;
        final String initialValue;
        final boolean multiline;
        final boolean password;
        final boolean numericPin;
        final int maxChars;
        final String fileAccept;
        final String fileHint;

        FieldSpec(
                String title,
                String hint,
                String initialValue,
                boolean multiline,
                boolean password,
                boolean numericPin,
                int maxChars) {
            this(title, hint, initialValue, multiline, password, numericPin, maxChars, "", "");
        }

        FieldSpec(
                String title,
                String hint,
                String initialValue,
                boolean multiline,
                boolean password,
                boolean numericPin,
                int maxChars,
                String fileAccept,
                String fileHint) {
            this.title = title == null || title.trim().isEmpty() ? "手机扫码输入" : title.trim();
            this.hint = hint == null ? "" : hint.trim();
            this.initialValue = password || initialValue == null ? "" : initialValue;
            this.multiline = multiline && !numericPin && !password;
            this.password = password;
            this.numericPin = numericPin;
            this.maxChars =
                    numericPin
                            ? Math.max(1, Math.min(16, maxChars > 0 ? maxChars : 4))
                            : Math.max(
                                    1,
                                    Math.min(65536, maxChars > 0 ? maxChars : DEFAULT_MAX_CHARS));
            this.fileAccept = fileAccept == null ? "" : fileAccept.trim();
            this.fileHint = fileHint == null ? "" : fileHint.trim();
        }
    }

    interface Listener {
        void onText(String text, boolean clear) throws Exception;
    }

    interface FileListener {
        String onFile(String fileName, byte[] data) throws Exception;
    }

    final ServerSocket socket;
    final String path;
    final long expires;
    final FieldSpec spec;
    final Listener listener;
    final FileListener fileListener;
    volatile boolean closed;
    final com.poixtig.kino.core.KinoLanServerRuntime.Session requests =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("movie-remote-input", 3, 0);

    RemoteInputServer(FieldSpec fieldSpec, Listener handler) throws IOException {
        this(
                fieldSpec,
                handler,
                null,
                TimeUnit.MINUTES.toMillis(10),
                new InetSocketAddress("0.0.0.0", 0));
    }

    RemoteInputServer(FieldSpec fieldSpec, Listener handler, FileListener fileHandler)
            throws IOException {
        this(
                fieldSpec,
                handler,
                fileHandler,
                TimeUnit.MINUTES.toMillis(10),
                new InetSocketAddress("0.0.0.0", 0));
    }

    RemoteInputServer(FieldSpec fieldSpec, Listener handler, long ttlMs, InetSocketAddress bind)
            throws IOException {
        this(fieldSpec, handler, null, ttlMs, bind);
    }

    RemoteInputServer(
            FieldSpec fieldSpec,
            Listener handler,
            FileListener fileHandler,
            long ttlMs,
            InetSocketAddress bind)
            throws IOException {
        if (fieldSpec == null || handler == null) {
            throw new IllegalArgumentException("fieldSpec and listener required");
        }
        spec = fieldSpec;
        listener = handler;
        fileListener = fileHandler;
        expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttlMs);
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder token = new StringBuilder(32);
        for (byte b : bytes) token.append(String.format(Locale.ROOT, "%02x", b & 255));
        path = "/input/" + token;
        socket = new ServerSocket();
        socket.bind(bind);
        Thread accept =
                new Thread(
                        () -> {
                            while (!closed) {
                                try {
                                    Socket client = socket.accept();
                                    try {
                                        requests.execute(() -> serve(client));
                                    } catch (RejectedExecutionException full) {
                                        client.close();
                                    }
                                } catch (IOException error) {
                                    if (!closed) close();
                                }
                            }
                        },
                        "movie-remote-input-listener");
        accept.setDaemon(true);
        accept.start();
    }

    String address(String host) {
        return "http://" + host + ":" + socket.getLocalPort() + path;
    }

    int port() {
        return socket.getLocalPort();
    }

    boolean expired() {
        return closed || System.nanoTime() >= expires;
    }

    static String sanitizeInput(String raw, boolean multiline, boolean numericPin, int maxChars) {
        return KinoRemoteInputHttpAndHtmlSupport.sanitizeInput(raw, multiline, numericPin, maxChars);
    }

    static String sanitizeFileName(String raw) {
        return KinoRemoteInputHttpAndHtmlSupport.sanitizeFileName(raw);
    }

    void serve(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(30000);
            InputStream in = s.getInputStream();
            OutputStream out = s.getOutputStream();
            InetAddress peer = s.getInetAddress();
            if (!ConfigTransferServer.isAllowedLanPeer(peer)) {
                reply(out, 403, "text/plain", "仅允许同一局域网设备访问");
                return;
            }
            String requestLine = ConfigTransferServer.line(in, 4096);
            String[] first = requestLine.split(" ");
            if (first.length != 3) return;
            Map<String, String> headers = new HashMap<String, String>();
            int total = 0;
            for (; ; ) {
                String row = ConfigTransferServer.line(in, 4096);
                total += row.length();
                if (total > 16384) throw new IOException("Header limit");
                if (row.isEmpty()) break;
                int colon = row.indexOf(':');
                if (colon > 0) {
                    headers.put(
                            row.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            row.substring(colon + 1).trim());
                }
            }
            String rawTarget = first[1];
            String reqPath = rawTarget;
            String queryString = "";
            int qIdx = rawTarget.indexOf('?');
            if (qIdx >= 0) {
                reqPath = rawTarget.substring(0, qIdx);
                queryString = rawTarget.substring(qIdx + 1);
            }
            boolean loopback = peer.isLoopbackAddress();
            boolean isMain = reqPath.equals(path) || (loopback && ("/".equals(reqPath) || reqPath.isEmpty()));
            boolean isPush = reqPath.equals(path + "/push") || (loopback && "/push".equals(reqPath));
            boolean isUpload = fileListener != null && (reqPath.equals(path + "/upload") || (loopback && "/upload".equals(reqPath)));
            if (!isMain && !isPush && !isUpload) {
                reply(out, 404, "text/plain", "页面不存在");
                return;
            }
            if (expired()) {
                reply(out, 410, "text/plain", "二维码已过期，请在电视上重新打开扫码图标");
                return;
            }
            String host = headers.containsKey("host") ? headers.get("host") : "";
            String expected = s.getLocalAddress().getHostAddress() + ":" + socket.getLocalPort();
            if (!host.equals(expected)) {
                reply(out, 403, "text/plain", "请使用电视屏幕上显示的扫码地址");
                return;
            }
            String method = first[0];
            if ("GET".equals(method)) {
                if (isMain) {
                    reply(out, 200, "text/html", renderPage(""));
                    return;
                }
                reply(out, 405, "text/plain", "请求方式不支持");
                return;
            }
            if (!"POST".equals(method)) {
                reply(out, 405, "text/plain", "请求方式不支持");
                return;
            }
            String secFetchSite = headers.get("sec-fetch-site");
            if (secFetchSite != null
                    && !secFetchSite.equalsIgnoreCase("same-origin")
                    && !secFetchSite.equalsIgnoreCase("none")) {
                reply(out, 403, "text/plain", "跨站请求已拦截");
                return;
            }
            String origin = headers.get("origin");
            if (origin != null && !origin.equals("http://" + host)) {
                reply(out, 403, "text/plain", "来源校验未通过");
                return;
            }
            if (headers.containsKey("transfer-encoding")) {
                reply(out, 415, "text/plain", "不支持分块编码");
                return;
            }
            int length;
            try {
                length =
                        Integer.parseInt(
                                headers.containsKey("content-length")
                                        ? headers.get("content-length")
                                        : "-1");
            } catch (NumberFormatException e) {
                length = -1;
            }
            if (isUpload) {
                if (length <= 0) {
                    reply(out, 400, "application/json", "{\"ok\":false,\"error\":\"请选择非空文件后再上传\"}");
                    return;
                }
                if (length > MAX_FILE_BYTES) {
                    reply(
                            out,
                            413,
                            "application/json",
                            "{\"ok\":false,\"error\":\"文件过大，最大支持 8MB\"}");
                    return;
                }
                byte[] fileBytes = readFully(in, length);
                String rawName = parseFormValue(queryString, "name");
                if (rawName.isEmpty() && headers.containsKey("x-file-name")) {
                    try {
                        rawName = URLDecoder.decode(headers.get("x-file-name"), "UTF-8");
                    } catch (Exception ignored) {
                        rawName = headers.get("x-file-name");
                    }
                }
                String fileName = sanitizeFileName(rawName);
                try {
                    String okMsg = fileListener.onFile(fileName, fileBytes);
                    JSONObject resp = new JSONObject();
                    try {
                        resp.put("ok", true);
                        resp.put(
                                "message",
                                okMsg == null || okMsg.trim().isEmpty()
                                        ? "已成功导入 " + fileName
                                        : okMsg);
                    } catch (Exception ignored) {
                    }
                    reply(out, 200, "application/json", resp.toString());
                } catch (Exception err) {
                    String msg =
                            err.getMessage() == null || err.getMessage().trim().isEmpty()
                                    ? "文件解析失败"
                                    : err.getMessage().trim();
                    JSONObject resp = new JSONObject();
                    try {
                        resp.put("ok", false);
                        resp.put("error", msg);
                    } catch (Exception ignored) {
                    }
                    reply(out, 400, "application/json", resp.toString());
                }
                return;
            }
            String contentType =
                    headers.containsKey("content-type")
                            ? headers.get("content-type").toLowerCase(Locale.ROOT)
                            : "";
            boolean isJson = contentType.startsWith("application/json");
            boolean isForm = contentType.startsWith("application/x-www-form-urlencoded");
            if (!isJson && !isForm) {
                reply(out, 415, "text/plain", "请通过扫码页面提交内容");
                return;
            }
            if (length < 0 || length > MAX_BODY_BYTES) {
                reply(out, 413, "text/plain", "输入内容过长");
                return;
            }
            byte[] body = readFully(in, length);
            String bodyText = new String(body, "UTF-8");
            String rawText = "";
            boolean clear = false;
            if (isJson) {
                try {
                    JSONObject obj = new JSONObject(bodyText);
                    rawText = obj.optString("text", "");
                    clear = obj.optBoolean("clear", false);
                } catch (Exception badJson) {
                    reply(out, 400, "application/json", "{\"ok\":false,\"error\":\"请求格式无效\"}");
                    return;
                }
            } else {
                rawText = parseFormValue(bodyText, "text");
                clear = "1".equals(parseFormValue(bodyText, "clear"));
            }
            String sanitized =
                    clear
                            ? ""
                            : sanitizeInput(
                                    rawText, spec.multiline, spec.numericPin, spec.maxChars);
            if (!clear && sanitized.isEmpty()) {
                if (isJson) {
                    reply(out, 400, "application/json", "{\"ok\":false,\"error\":\"请输入内容后再发送\"}");
                } else {
                    reply(out, 400, "text/html", renderPage("请输入内容后再发送"));
                }
                return;
            }
            try {
                listener.onText(sanitized, clear);
                if (isJson) {
                    reply(out, 200, "application/json", "{\"ok\":true}");
                } else {
                    reply(out, 200, "text/html", renderPage(clear ? "已清空电视输入框" : "已成功发送到电视"));
                }
            } catch (Exception err) {
                String msg = err.getMessage() == null ? "发送失败" : err.getMessage();
                if (isJson) {
                    JSONObject resp = new JSONObject();
                    try {
                        resp.put("ok", false);
                        resp.put("error", msg);
                    } catch (Exception ignored) {
                    }
                    reply(out, 500, "application/json", resp.toString());
                } else {
                    reply(out, 500, "text/html", renderPage(msg));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private String renderPage(String notice) {
        return KinoRemoteInputHttpAndHtmlSupport.renderPage(
                spec, fileListener != null, MAX_FILE_BYTES, notice);
    }

    private static byte[] readFully(InputStream in, int length) throws IOException {
        return KinoRemoteInputHttpAndHtmlSupport.readFully(in, length);
    }

    private static String parseFormValue(String body, String key) {
        return KinoRemoteInputHttpAndHtmlSupport.parseFormValue(body, key);
    }

    private static void reply(OutputStream out, int code, String contentType, String body)
            throws IOException {
        KinoLanServerRuntime.writeResponse(out, code, contentType, body, null);
    }

    @Override
    public void close() {
        closed = true;
        KinoLanServerRuntime.closeQuietly(socket, requests);
    }
}
