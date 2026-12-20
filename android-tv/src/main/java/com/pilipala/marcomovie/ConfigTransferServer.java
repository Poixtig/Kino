package com.pilipala.marcomovie;

import com.poixtig.kino.core.KinoLanServerRuntime;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Short-lived, token-scoped LAN configuration and sync receiver; separate from playback proxy. */
final class ConfigTransferServer implements Closeable {
    private static final java.util.regex.Pattern RX_BAD_NAME = java.util.regex.Pattern.compile("(?s).*[\\p{Cntrl}/\\\\].*");
    static final int MAX_SYNC_BYTES = 8 * 1024 * 1024;

    interface Importer {
        void apply(String address) throws Exception;
    }

    interface BatchImporter {
        void apply(String address, boolean appendMerge) throws Exception;
    }

    interface FileImporter {
        void apply(String json) throws Exception;
    }

    volatile FileImporter fileImporter;

    ConfigTransferServer withFileImporter(FileImporter handler) {
        fileImporter = handler;
        return this;
    }

    interface DocumentImporter {
        void add(String name, byte[] bytes) throws Exception;

        void finish() throws Exception;
    }

    volatile DocumentImporter documentImporter;
    static final int MAX_FILE_BYTES = 28 * 1024 * 1024;

    ConfigTransferServer withDocuments(DocumentImporter handler) {
        documentImporter = handler;
        return this;
    }

    interface SyncHandler {
        String sync(String remotePayloadJson) throws Exception;
    }

    interface BindHandler {
        String handleBind(String method, byte[] bindKey, String requestBody) throws Exception;
    }

    final ServerSocket socket;
    final String path;
    final byte[] bindKey;
    final long expires;
    final BatchImporter importer;
    final SyncHandler syncHandler;
    volatile BindHandler bindHandler;
    volatile boolean closed;
    final AtomicBoolean importing = new AtomicBoolean(), applied = new AtomicBoolean();
    final com.poixtig.kino.core.KinoLanServerRuntime.Session requests =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("movie-config-request", 2, 0);

    private static BatchImporter wrapImporter(final Importer handler) {
        if (handler == null) return null;
        return new BatchImporter() {
            @Override
            public void apply(String address, boolean appendMerge) throws Exception {
                handler.apply(address);
            }
        };
    }

    ConfigTransferServer(Importer handler) throws IOException {
        this(
                wrapImporter(handler),
                null,
                TimeUnit.MINUTES.toMillis(5),
                new InetSocketAddress("0.0.0.0", 0),
                true);
    }

    ConfigTransferServer(Importer handler, SyncHandler sync) throws IOException {
        this(
                wrapImporter(handler),
                sync,
                TimeUnit.MINUTES.toMillis(5),
                new InetSocketAddress("0.0.0.0", 0),
                true);
    }

    static ConfigTransferServer withBatchImporter(BatchImporter handler, SyncHandler sync)
            throws IOException {
        return new ConfigTransferServer(
                handler,
                sync,
                TimeUnit.MINUTES.toMillis(5),
                new InetSocketAddress("0.0.0.0", 0),
                true);
    }

    ConfigTransferServer(Importer handler, long ttl, InetSocketAddress bind) throws IOException {
        this(wrapImporter(handler), null, ttl, bind, true);
    }

    ConfigTransferServer(Importer handler, SyncHandler sync, long ttl, InetSocketAddress bind)
            throws IOException {
        this(wrapImporter(handler), sync, ttl, bind, true);
    }

    private ConfigTransferServer(
            BatchImporter handler,
            SyncHandler sync,
            long ttl,
            InetSocketAddress bind,
            boolean internal)
            throws IOException {
        importer = handler;
        syncHandler = sync;
        expires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ttl);
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder key = new StringBuilder();
        for (byte b : bytes) key.append(String.format(Locale.ROOT, "%02x", b & 255));
        path = "/configure/" + key;
        bindKey = com.pilipala.source.WebdavBindCrypto.generateKey();
        socket = new ServerSocket();
        socket.bind(bind);
        Thread accept =
                new Thread(
                        () -> {
                            while (!closed)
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
                        },
                        "movie-config-listener");
        accept.setDaemon(true);
        accept.start();
    }

    ConfigTransferServer withBindHandler(BindHandler handler) {
        this.bindHandler = handler;
        return this;
    }

    int port() {
        return socket.getLocalPort();
    }

    String address(String host) {
        return "http://" + host + ":" + socket.getLocalPort() + path;
    }

    String bindQrAddress(String host) {
        return com.pilipala.source.WebdavBindCrypto.buildBindQrUrl(address(host), bindKey);
    }

    boolean expired() {
        return closed || System.nanoTime() >= expires;
    }

    static final String INTERNAL_PROXY_SECRET = generateInternalProxySecret();

    private static String generateInternalProxySecret() {
        byte[] bytes = new byte[16];
        new java.security.SecureRandom().nextBytes(bytes);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        return sb.toString();
    }

    static boolean isValidInternalProxySecret(String candidate) {
        if (candidate == null || candidate.isEmpty()) return false;
        return java.security.MessageDigest.isEqual(
                INTERNAL_PROXY_SECRET.getBytes(StandardCharsets.UTF_8),
                candidate.getBytes(StandardCharsets.UTF_8));
    }

    static boolean isAllowedLanPeer(InetAddress peer) {
        if (peer == null) return false;
        if (peer.isSiteLocalAddress() || peer.isLoopbackAddress() || peer.isLinkLocalAddress())
            return true;
        byte[] raw = peer.getAddress();
        if (raw != null && raw.length == 4) {
            int b0 = raw[0] & 0xff, b1 = raw[1] & 0xff;
            if (b0 == 100 && b1 >= 64 && b1 <= 127) return true;
        }
        // RFC 4193 IPv6 Unique Local Addresses (fc00::/7, including fd00::/8)
        if (raw != null && raw.length == 16 && (raw[0] & 0xfe) == 0xfc) {
            return true;
        }
        return false;
    }

    void serve(Socket client) {
        try (Socket s = client) {
            s.setSoTimeout(20000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 4096);
            OutputStream out = s.getOutputStream();
            InetAddress peer = s.getInetAddress();
            if (!isAllowedLanPeer(peer)) {
                reply(out, 403, "text/plain", "仅允许局域网连接");
                return;
            }
            String[] first = line(in, 4096).split(" ");
            if (first.length != 3) return;
            Map<String, String> headers = new HashMap<>();
            int total = 0;
            for (; ; ) {
                String row = line(in, 4096);
                total += row.length();
                if (total > 16384) throw new IOException("Header limit");
                if (row.isEmpty()) break;
                int colon = row.indexOf(':');
                if (colon > 0)
                    headers.put(
                            row.substring(0, colon).trim().toLowerCase(Locale.ROOT),
                            row.substring(colon + 1).trim());
            }
            boolean proxied =
                    peer != null
                            && peer.isLoopbackAddress()
                            && isValidInternalProxySecret(headers.get("x-kino-proxy-secret"));
            String reqPath = first[1];
            int qIdx = reqPath.indexOf('?');
            if (qIdx >= 0) reqPath = reqPath.substring(0, qIdx);
            boolean isRootPage = reqPath.equals(path) || (proxied && "/".equals(reqPath));
            boolean isSyncRequest =
                    syncHandler != null
                            && (reqPath.equals(path + "/sync")
                                    || (proxied && "/sync".equals(reqPath)));
            boolean isBindRequest =
                    bindHandler != null
                            && (reqPath.equals(path + "/bind")
                                    || (proxied && "/bind".equals(reqPath)));
            boolean uploadScript =
                    documentImporter != null
                            && (reqPath.equals(path + "/upload.js")
                                    || (proxied && "/upload.js".equals(reqPath)));
            boolean batch =
                    documentImporter != null
                            && (reqPath.equals(path + "/files")
                                    || (proxied && "/files".equals(reqPath)));
            if (!isRootPage
                    && !isSyncRequest
                    && !isBindRequest
                    && !uploadScript
                    && !batch) {
                reply(out, 404, "text/plain", "页面不存在");
                return;
            }
            if (expired()) {
                reply(out, 410, "text/plain", "二维码已过期，请在设备上重新打开");
                return;
            }
            String host = headers.containsKey("host") ? headers.get("host") : "";
            String expected = s.getLocalAddress().getHostAddress() + ":" + socket.getLocalPort();
            if (!host.equals(expected)) {
                reply(out, 403, "text/plain", "请使用设备上的二维码地址");
                return;
            }
            if (isBindRequest) {
                serveBind(first[0], headers, in, out);
                return;
            }
            if (isSyncRequest) {
                serveSync(first[0], headers, host, in, out);
                return;
            }
            if (uploadScript) {
                if ("GET".equals(first[0]))
                    reply(out, 200, "application/javascript", uploadScript());
                else reply(out, 405, "text/plain", "请求方式不支持");
                return;
            }
            if (!batch && first[0].equals("GET")) {
                reply(
                        out,
                        200,
                        "text/html",
                        importer == null ? syncOnlyPage() : page("", proxied),
                        proxied);
                return;
            }
            if (importer == null) {
                reply(out, 405, "text/plain", "此接收码仅用于局域网多端同步");
                return;
            }
            if (!first[0].equals("POST")) {
                reply(out, 405, "text/plain", "请求方式不支持");
                return;
            }
            String origin = headers.get("origin");
            if (origin != null && !origin.equals("http://" + host)) {
                reply(out, 403, "text/plain", "页面来源不匹配");
                return;
            }
            String contentType =
                    headers.containsKey("content-type") ? headers.get("content-type") : "";
            if (batch) {
                receiveDocuments(headers, in, out);
                return;
            }
            boolean file = fileImporter != null && "application/json".equalsIgnoreCase(contentType);
            if ((!file && !contentType.startsWith("application/x-www-form-urlencoded"))
                    || headers.containsKey("transfer-encoding")) {
                reply(out, 415, "text/plain", "请使用配置页面提交");
                return;
            }
            int length;
            try {
                String lenVal =
                        headers.containsKey("content-length")
                                ? headers.get("content-length")
                                : "-1";
                length = Integer.parseInt(lenVal);
            } catch (NumberFormatException e) {
                length = -1;
            }
            if (length <= 0 || length > (file ? 4 * 1024 * 1024 : 32768)) {
                reply(out, 413, "text/plain", "内容为空或超出大小限制");
                return;
            }
            byte[] body = new byte[length];
            for (int n = 0; n < length; ) {
                int got = in.read(body, n, length - n);
                if (got < 0) throw new EOFException();
                n += got;
            }
            String address = "";
            boolean appendMerge = false;
            if (!file) {
                for (String pair : new String(body, "UTF-8").split("&")) {
                    String[] p = pair.split("=", 2);
                    String field = URLDecoder.decode(p[0], "UTF-8");
                    if (field.equals("address") && p.length == 2) {
                        address = URLDecoder.decode(p[1], "UTF-8").trim();
                    } else if (field.equals("merge") && p.length == 2) {
                        String mv = URLDecoder.decode(p[1], "UTF-8").trim();
                        appendMerge =
                                "1".equals(mv)
                                        || "true".equalsIgnoreCase(mv)
                                        || "on".equalsIgnoreCase(mv);
                    }
                }
                try {
                    address = SubscriptionManager.validateTransferAddressInput(address);
                } catch (Exception bad) {
                    reply(out, 400, "text/html", page("请输入有效的 HTTP 或 HTTPS 配置地址（多源请每行粘贴一个地址）", proxied), proxied);
                    return;
                }
            }
            if (applied.get()) {
                reply(out, 409, "text/html", page("电视已完成导入，请关闭此页面", proxied), proxied);
                return;
            }
            if (!importing.compareAndSet(false, true)) {
                reply(out, 409, "text/html", page("正在导入，请稍候查看电视", proxied), proxied);
                return;
            }
            try {
                if (applied.get()) {
                    reply(out, 409, "text/html", page("电视已完成导入，请关闭此页面", proxied), proxied);
                    return;
                }
                if (expired()) throw new IOException();
                if (file) fileImporter.apply(new String(body, "UTF-8"));
                else importer.apply(address, appendMerge);
                applied.set(true);
                reply(out, 200, "text/html", page("配置已导入电视，可以关闭此页面", proxied), proxied);
            } catch (Exception error) {
                reply(out, 400, "text/html", page("导入未完成，请检查配置地址与电视网络后重试", proxied), proxied);
            } finally {
                importing.set(false);
            }
        } catch (Exception ignored) {
        }
    }

    /** Length-prefixed documents let the phone send one selection and the TV buffer one file. */
    private void receiveDocuments(Map<String, String> headers, InputStream in, OutputStream out)
            throws IOException {
        if (!"application/octet-stream".equalsIgnoreCase(headers.get("content-type"))
                || headers.containsKey("transfer-encoding")) {
            reply(out, 415, "text/plain", "请使用配置页面选择文件");
            return;
        }
        long remaining;
        try {
            remaining = Long.parseLong(headers.get("content-length"));
        } catch (NumberFormatException bad) {
            remaining = -1;
        }
        if (remaining <= 0) {
            reply(out, 400, "text/plain", "请选择文件");
            return;
        }
        if (applied.get() || !importing.compareAndSet(false, true)) {
            reply(out, 409, "text/plain", "本次扫码已导入或正在导入文件");
            return;
        }
        int good = 0, total = 0;
        StringBuilder details = new StringBuilder();
        try {
            if (applied.get() || expired()) {
                reply(out, 409, "text/plain", "本次扫码已结束");
                return;
            }
            while (remaining > 0) {
                if (expired()) throw new IOException("扫码已过期");
                String row = line(in, 4096);
                remaining -= row.length() + 1L;
                int space = row.indexOf(' ');
                if (space <= 0) throw new IOException("文件信息不完整");
                int size = Integer.parseInt(row.substring(0, space));
                String name = URLDecoder.decode(row.substring(space + 1), "UTF-8");
                if (name.isEmpty()
                        || name.length() > 255
                        || size <= 0
                        || size > MAX_FILE_BYTES
                        || size > remaining
                        || RX_BAD_NAME.matcher(name).matches())
                    throw new IOException("文件名称或大小无效");
                byte[] bytes = new byte[size];
                new DataInputStream(in).readFully(bytes);
                remaining -= size;
                total++;
                try {
                    documentImporter.add(name, bytes);
                    good++;
                } catch (Exception error) {
                    details.append("\n")
                            .append(name)
                            .append("：")
                            .append(error.getMessage() == null ? "无法导入" : error.getMessage());
                }
            }
        } catch (Exception bad) {
            details.append("\n").append("传输未完成，请重新选择剩余文件");
        } finally {
            if (good > 0) {
                applied.set(true);
                try {
                    documentImporter.finish();
                } catch (Exception failure) {
                    details.append("\n片源已保存，刷新失败");
                }
            }
            importing.set(false);
        }
        reply(
                out,
                good == 0 ? 400 : 200,
                "text/plain",
                "已导入 " + good + "/" + total + " 个文件" + details);
    }

    /**
     * Reusable length-prefixed multi-file importer for direct Companion API uploads.
     * Frame format: "<size> <urlEncodedName>\n<rawBytes>" repeated.
     */
    static final class FramedImportResult {
        final int imported;
        final int total;
        final String message;

        FramedImportResult(int imported, int total, String message) {
            this.imported = imported;
            this.total = total;
            this.message = message;
        }
    }

    static FramedImportResult importFramedDocuments(byte[] payload, DocumentImporter importer) {
        if (payload == null || payload.length == 0) {
            return new FramedImportResult(0, 0, "请选择文件");
        }
        int good = 0, total = 0;
        StringBuilder details = new StringBuilder();
        long remaining = payload.length;
        try (InputStream in = new java.io.ByteArrayInputStream(payload)) {
            while (remaining > 0) {
                String row = line(in, 4096);
                remaining -= row.length() + 1L;
                int space = row.indexOf(' ');
                if (space <= 0) throw new IOException("文件信息不完整");
                int size = Integer.parseInt(row.substring(0, space));
                String name = URLDecoder.decode(row.substring(space + 1), "UTF-8");
                if (name.isEmpty()
                        || name.length() > 255
                        || size <= 0
                        || size > MAX_FILE_BYTES
                        || size > remaining
                        || RX_BAD_NAME.matcher(name).matches()) {
                    throw new IOException("文件名称或大小无效");
                }
                byte[] bytes = new byte[size];
                new DataInputStream(in).readFully(bytes);
                remaining -= size;
                total++;
                try {
                    importer.add(name, bytes);
                    good++;
                } catch (Exception error) {
                    details.append("\n")
                            .append(name)
                            .append("：")
                            .append(error.getMessage() == null ? "无法导入" : error.getMessage());
                }
            }
        } catch (Exception bad) {
            details.append("\n").append("传输未完成，请重新选择剩余文件");
        } finally {
            if (good > 0) {
                try {
                    importer.finish();
                } catch (Exception failure) {
                    details.append("\n片源已保存，刷新失败");
                }
            }
        }
        return new FramedImportResult(
                good, total, "已导入 " + good + "/" + total + " 个文件" + details);
    }

    private void serveSync(
            String method,
            Map<String, String> headers,
            String host,
            InputStream in,
            OutputStream out)
            throws IOException {
        String origin = headers.get("origin");
        if (origin != null && !origin.equals("http://" + host)) {
            reply(out, 403, "text/plain", "来源不匹配");
            return;
        }
        if ("GET".equals(method)) {
            if (!importing.compareAndSet(false, true)) {
                reply(out, 409, "text/plain", "正在同步中，请稍候");
                return;
            }
            try {
                if (expired()) throw new IOException("Session expired");
                String payload = syncHandler.sync(null);
                reply(out, 200, "application/json", payload == null ? "{}" : payload);
            } catch (Exception error) {
                reply(out, 500, "text/plain", "读取本机同步数据失败");
            } finally {
                importing.set(false);
            }
            return;
        }
        if (!"POST".equals(method)) {
            reply(out, 405, "text/plain", "请求方式不支持");
            return;
        }
        String contentType =
                headers.containsKey("content-type")
                        ? headers.get("content-type").toLowerCase(Locale.ROOT)
                        : "";
        if (!contentType.startsWith("application/json")
                || headers.containsKey("transfer-encoding")) {
            reply(out, 415, "text/plain", "仅接受 JSON 同步数据");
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
        if (length < 0 || length > MAX_SYNC_BYTES) {
            reply(out, 413, "text/plain", "同步数据超出大小限制");
            return;
        }
        byte[] body = new byte[length];
        for (int n = 0; n < length; ) {
            int got = in.read(body, n, length - n);
            if (got < 0) throw new EOFException();
            n += got;
        }
        if (!importing.compareAndSet(false, true)) {
            reply(out, 409, "text/plain", "正在同步中，请稍候");
            return;
        }
        try {
            if (expired()) throw new IOException("Session expired");
            String merged = syncHandler.sync(new String(body, "UTF-8"));
            reply(out, 200, "application/json", merged == null ? "{}" : merged);
        } catch (Exception error) {
            reply(out, 400, "text/plain", "同步合并失败");
        } finally {
            importing.set(false);
        }
    }

    private void serveBind(
            String method, Map<String, String> headers, InputStream in, OutputStream out)
            throws IOException {
        String origin = headers.get("origin");
        if (origin != null && !origin.isEmpty()) {
            reply(out, 403, "text/plain", "禁止跨站绑定");
            return;
        }
        String bodyStr = "";
        if ("POST".equals(method)) {
            String contentType =
                    headers.containsKey("content-type")
                            ? headers.get("content-type").toLowerCase(Locale.ROOT)
                            : "";
            if (!contentType.startsWith("application/json")
                    || headers.containsKey("transfer-encoding")) {
                reply(out, 415, "text/plain", "仅接受 JSON 绑定请求");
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
            if (length < 2 || length > 65536) {
                reply(out, 413, "text/plain", "绑定请求大小不合法");
                return;
            }
            byte[] body = new byte[length];
            for (int n = 0; n < length; ) {
                int got = in.read(body, n, length - n);
                if (got < 0) throw new EOFException();
                n += got;
            }
            bodyStr = new String(body, "UTF-8");
        } else if (!"GET".equals(method)) {
            reply(out, 405, "text/plain", "请求方式不支持");
            return;
        }
        try {
            if (expired()) throw new IOException("Session expired");
            String resp = bindHandler.handleBind(method, bindKey, bodyStr);
            reply(out, 200, "application/json", resp == null ? "{}" : resp);
        } catch (Exception error) {
            reply(out, 400, "text/plain", "绑定处理失败");
        }
    }

    static String syncOnlyPage() {
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Kino 局域网同步</title><style>body{margin:0;background:#101013;color:#f5f5f7;font:17px system-ui;padding:28px}main{max-width:520px;margin:8vh auto}h1{font-size:28px}p{line-height:1.7;color:#bfbfc7}code{display:block;background:#22232a;padding:14px;border-radius:12px;color:#5ac8fa;word-break:break-all}</style><main><h1>Kino 局域网同步已就绪</h1><p>请复制当前浏览器地址栏链接，在另一台设备的 Kino「设置 → 多端网络同步 → 连接局域网其他设备」中粘贴并点击同步。</p></main></html>";
    }

    static String line(InputStream in, int max) throws IOException {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (int c; (c = in.read()) != -1; ) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > max) throw new IOException("Line limit");
        }
        return b.toString("ISO-8859-1");
    }

    static void reply(OutputStream out, int code, String type, String text) throws IOException {
        reply(out, code, type, text, false);
    }

    static void reply(OutputStream out, int code, String type, String text, boolean allowFrameSelf)
            throws IOException {
        String framePolicy = allowFrameSelf ? "'self'" : "'none'";
        KinoLanServerRuntime.writeResponse(
                out,
                code,
                type,
                text,
                "Referrer-Policy: same-origin\r\nContent-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; script-src 'self'; connect-src 'self'; form-action 'self'; frame-ancestors "
                        + framePolicy
                        + "\r\n");
    }

    String page(String note) {
        return page(note, false);
    }

    String page(String note, boolean proxied) {
        String scriptSrc = proxied ? "upload.js" : (path + "/upload.js");
        return "<!doctype html><html lang=zh-CN><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Kino 配置</title><style>body{margin:0;background:#0d0e12;color:#f5f5f7;font:16px system-ui;padding:22px}main{max-width:520px;margin:2vh auto}h1{font-size:26px;margin:0 0 10px}p{line-height:1.65;color:#b4b6be;font-size:14px}textarea,button{box-sizing:border-box;width:100%;border:0;border-radius:16px;padding:14px 16px;font:inherit;margin:8px 0}textarea{background:#1b1d24;color:#f5f5f7;border:1px solid #2c2f3a;min-height:112px;resize:vertical}button{background:#f5f5f7;color:#101013;font-weight:600;cursor:pointer}button:disabled{opacity:.5}label.opt{display:flex;align-items:center;gap:10px;color:#d8dce6;font-size:14px;margin:6px 2px 10px}label.opt input{width:18px;height:18px}.card{margin-top:18px;padding:16px;border-radius:16px;background:#16181f;border:1px solid #2a2d38}.card h2{margin:0 0 6px;font-size:16px;color:#f5f5f7}.card p{margin:0 0 10px;font-size:13px;color:#a0a4b0}input[type=file]{display:block;width:100%;box-sizing:border-box;padding:12px;border-radius:12px;background:#1e2029;color:#e5e7eb;border:1px dashed #3e4252;font-size:13px;margin:8px 0}.note{color:#e5e7eb;font-weight:500}#result{white-space:pre-wrap;font-size:13px;color:#d1d5db;margin:8px 0 0;line-height:1.6}</style><main><h1>Kino 扫码传源</h1><p>粘贴 1 个或多个自行获取的配置地址到下方（每行一个，可选「分组名,网址」格式），多源导入将自动按源分组。</p><p class=note>"
                + note
                + "</p><form method=post accept-charset=UTF-8><textarea name=address required maxlength=16384 autocomplete=off autocapitalize=off spellcheck=false placeholder='粘贴配置地址，支持多行导入多个源，如：&#10;源A,https://source-a.example/a.json&#10;源B,https://source-b.example/b.json'></textarea><label class=opt><input type=checkbox name=merge value=1 checked>保留电视已有片源并追加新源（默认开启）</label><button>导入网址到电视</button></form><section class=card><h2>上传本地文件到电视</h2><p>支持 .zip / .py / .json / .js / .mjs / .txt / .m3u / .m3u8，可多选（单文件最大 28 MB）。</p><input type=file id=cfg multiple accept='.zip,.py,.json,.js,.mjs,.txt,.m3u,.m3u8'><button type=button id=send>上传并导入所选文件</button><pre id=result role=status></pre></section>"
                + "<script src='"
                + scriptSrc
                + "'></script><p>本产品仅为工具，不内置影视资源。此页面只在本次扫码配置期间可用。</p></main></html>";
    }

    static String uploadScript() {
        return "document.getElementById('send').onclick=function(){"
                + "var files=document.getElementById('cfg').files,s=document.getElementById('result'),b=this,parts=[],errors=[];"
                + "for(var i=0;i<files.length;i++){var f=files[i];if(!f.size||f.size>"
                + MAX_FILE_BYTES
                + "){errors.push(f.name+'：文件为空或超过 28 MB');continue;}parts.push(f.size+' '+encodeURIComponent(f.name)+'\\n',f);}"
                + "if(!parts.length){s.textContent=errors.join('\\n')||'请选择文件';return;}"
                + "b.disabled=true;s.textContent='正在上传并导入…';var x=new XMLHttpRequest();"
                + "var base=location.pathname.replace(/\\/+$/,'');"
                + "x.open('POST',base+'/files');x.setRequestHeader('Content-Type','application/octet-stream');"
                + "x.upload.onprogress=function(e){if(e.lengthComputable&&e.total>0){var pct=Math.min(99,Math.round(e.loaded*100/e.total));s.textContent='正在上传 '+pct+'%…';}};"
                + "x.onloadend=function(){b.disabled=x.status===200;s.textContent=[x.responseText||'传输中断，请重试'].concat(errors).join('\\n');};"
                + "x.send(new Blob(parts));};";
    }

    public void close() {
        closed = true;
        KinoLanServerRuntime.closeQuietly(socket, requests);
    }
}
