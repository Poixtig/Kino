package com.pilipala.emby;

import android.util.Base64;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A .js.md5 / .cjs.md5 URL describes a sibling file, not a JSON or TVBox API. */
public final class CheckedScript {
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}]");
    private static final Pattern START =
            Pattern.compile(
                    "\\b(?:module\\s{0,64}\\.\\s{0,64})?exports\\s{0,64}\\.\\s{0,64}start\\s{0,64}=(?!=)"
                            + "|\\bmodule\\s{0,64}\\.\\s{0,64}exports\\s{0,64}=(?!=)\\s{0,64}\\{(?:[^{}]{0,1024},)?\\s{0,64}(?:start|'start'|\"start\")\\s{0,64}:");
    private static final String HEX = "[a-fA-F0-9]{32}";
    private static final Pattern GNU = Pattern.compile("(" + HEX + ")[ \\t]+\\*?([^\\r\\n/]+)");
    private static final Pattern BSD =
            Pattern.compile("(?i)MD5[ \\t]*\\(([^()\\r\\n/]+)\\)[ \\t]*=[ \\t]*(" + HEX + ")");
    private static final String FILE = "\"file\"\\s*:\\s*\"([^\"\\\\/\\p{Cntrl}]+)\"";
    private static final Pattern JSON =
            Pattern.compile(
                    "\\{\\s*(?:"
                            + FILE
                            + "\\s*,\\s*)?\"(?:md5|MD5|hash|checksum)\"\\s*:\\s*\"("
                            + HEX
                            + ")\"(?:\\s*,\\s*"
                            + FILE
                            + ")?\\s*\\}");
    public final String code, base;

    private CheckedScript(String code, String base) {
        this.code = code;
        this.base = base;
    }

    public static boolean matches(String input) {
        try {
            String path = new URL(input).getPath().toLowerCase(Locale.US);
            return path.endsWith(".js.md5") || path.endsWith(".cjs.md5");
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True for CatPaw / CatVod companion config entry URLs (e.g. index.config.js / .cjs). */
    public static boolean isConfigJs(String input) {
        try {
            String path = new URL(input).getPath().toLowerCase(Locale.US);
            return path.endsWith("/index.config.js")
                    || path.endsWith("/index.config.cjs")
                    || path.equals("index.config.js")
                    || path.equals("index.config.cjs");
        } catch (Exception ignored) {
            return false;
        }
    }

    /** True if the input URL contains userinfo credentials in the authority segment. */
    public static boolean hasCredentials(String input) {
        if (input == null) return false;
        try {
            URI uri = new URI(input.trim());
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
                return false;
            }
            return uri.getRawUserInfo() != null && !uri.getRawUserInfo().isEmpty();
        } catch (Exception ignored) {
            return input.contains("://") && input.contains("@");
        }
    }

    /**
     * Derives sibling CatPaw bundle entry URLs from an {@code index.config.js} / {@code
     * index.config.cjs} URL while preserving authority, credentials, and query parameters.
     */
    public static String[] companionBundleCandidates(String input) {
        if (!isConfigJs(input)) return new String[0];
        try {
            URI original = new URI(input.trim());
            String rawPath = original.getRawPath();
            if (rawPath == null) return new String[0];
            int slash = rawPath.lastIndexOf('/');
            String dir = slash >= 0 ? rawPath.substring(0, slash + 1) : "/";
            String prefix = original.getScheme() + "://" + original.getRawAuthority() + dir;
            String query = original.getRawQuery() == null ? "" : "?" + original.getRawQuery();
            return new String[] {
                prefix + "index.js.md5" + query,
                prefix + "index.cjs.md5" + query,
                prefix + "index.js" + query,
                prefix + "index.cjs" + query
            };
        } catch (Exception ignored) {
            return new String[0];
        }
    }

    /** Shared with the local service host; Lite can classify without linking that API 21+ host. */
    public static boolean isBundle(String code) {
        return code != null
                && code.contains("catServerFactory")
                && (code.contains("catDartServerPort") || START.matcher(code).find());
    }

    // A URL is never attached to an error: parser, redirect and transport exceptions may echo it.
    private static final class ImportError extends IOException {
        ImportError(String reason) {
            super(reason);
        }
    }

    public static CheckedScript read(String input) throws Exception {
        try {
            return checked(input);
        } catch (ImportError safe) {
            throw safe;
        } catch (InterruptedIOException interrupted) {
            throw new InterruptedIOException("脚本订阅读取超时或已取消");
        } catch (Exception ignored) {
            throw new IOException("脚本订阅读取失败，请检查地址与网络");
        }
    }

    private static CheckedScript checked(String input) throws Exception {
        URI original = new URI(input);
        boolean secure = "https".equalsIgnoreCase(original.getScheme());
        if ((!secure && !"http".equalsIgnoreCase(original.getScheme()))
                || original.getHost() == null
                || !matches(input)
                || original.getPort() > 65535
                || original.getPort() == 0) throw new ImportError("请输入有效的脚本订阅地址");
        String credentials = original.getUserInfo();
        if (credentials != null && !secure) throw new ImportError("带账号密码的脚本订阅请使用 HTTPS");
        if (credentials != null) {
            String raw = original.getRawUserInfo();
            int colon = raw.indexOf(':');
            if (colon <= 0
                    || raw.substring(0, colon).toLowerCase(Locale.US).contains("%3a")
                    || CONTROL.matcher(credentials).find())
                throw new ImportError("请检查脚本订阅的账号和密码格式");
        }
        String auth =
                credentials == null
                        ? null
                        : "Basic "
                                + Base64.encodeToString(
                                        credentials.getBytes("UTF-8"), Base64.NO_WRAP);
        long deadline = System.nanoTime() + 25000000000L;
        URI clean = withoutCredentials(original, original.getRawPath());
        Response checksum = fetch(clean, auth, 1024, deadline);
        String path = checksum.url.getRawPath();
        String lowerPath = path.toLowerCase(Locale.US);
        if (!lowerPath.endsWith(".js.md5") && !lowerPath.endsWith(".cjs.md5"))
            throw new ImportError("脚本订阅跳转后的地址不是校验文件");
        URI script = withoutCredentials(checksum.url, path.substring(0, path.length() - 4));
        String filename = script.getPath().substring(script.getPath().lastIndexOf('/') + 1);
        String digest = parseDigest(new String(checksum.bytes, "UTF-8"), filename);
        Response body = fetch(script, auth, 16 * 1024 * 1024, deadline);
        StringBuilder actual = new StringBuilder();
        for (byte b : MessageDigest.getInstance("MD5").digest(body.bytes))
            actual.append(String.format(Locale.US, "%02x", b & 255));
        if (!digest.equalsIgnoreCase(actual.toString())) throw new ImportError("脚本校验不一致，请稍后重新导入");
        String text = new String(body.bytes, "UTF-8");
        if (body.bytes.length > 2 * 1024 * 1024 && !isBundle(text))
            throw new ImportError("独立脚本超过 2 MB");
        return new CheckedScript(text, body.url.toASCIIString());
    }

    private static String parseDigest(String raw, String filename) throws IOException {
        String value = raw.trim();
        if (value.startsWith("\uFEFF")) value = value.substring(1).trim();
        if (value.matches(HEX)) return value;
        Matcher gnu = GNU.matcher(value);
        if (gnu.matches() && filename.equals(gnu.group(2))) return gnu.group(1);
        Matcher bsd = BSD.matcher(value);
        if (bsd.matches() && filename.equals(bsd.group(1))) return bsd.group(2);
        // One digest and at most one matching file. Never choose between conflicting checksums.
        Matcher json = JSON.matcher(value);
        if (json.matches()
                && (json.group(1) == null || json.group(3) == null)
                && (json.group(1) == null || filename.equals(json.group(1)))
                && (json.group(3) == null || filename.equals(json.group(3)))) return json.group(2);
        throw new ImportError("订阅没有返回有效的 MD5 摘要");
    }

    private static URI withoutCredentials(URI uri, String path) throws Exception {
        String authority = uri.getRawAuthority();
        return new URI(
                uri.getScheme()
                        + "://"
                        + authority.substring(authority.lastIndexOf('@') + 1)
                        + path
                        + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery()));
    }

    private static final class Response {
        final URI url;
        final byte[] bytes;

        Response(URI url, byte[] bytes) {
            this.url = url;
            this.bytes = bytes;
        }
    }

    private static int port(URI url) {
        return url.getPort() == -1 ? 443 : url.getPort();
    }

    private static int timeout(long deadline, int maximum) throws IOException {
        long left = deadline - System.nanoTime();
        if (left <= 0 || Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        return (int) Math.min(maximum, Math.max(1L, left / 1000000L));
    }

    private static Response fetch(URI initial, String auth, int limit, long deadline)
            throws Exception {
        URI current = initial;
        for (int hops = 0; ; hops++) {
            int connect = timeout(deadline, 8000);
            HttpURLConnection c = (HttpURLConnection) current.toURL().openConnection();
            try {
                c.setInstanceFollowRedirects(false);
                c.setUseCaches(false);
                c.setConnectTimeout(connect);
                c.setReadTimeout(timeout(deadline, 10000));
                c.setRequestProperty("User-Agent", "okhttp/3.15");
                if (auth != null) c.setRequestProperty("Authorization", auth);
                int status = c.getResponseCode();
                if (status == 301
                        || status == 302
                        || status == 303
                        || status == 307
                        || status == 308) {
                    String location = c.getHeaderField("Location");
                    if (hops >= 4
                            || location == null
                            || location.trim().isEmpty()
                            || location.length() > 8192) throw new ImportError("脚本订阅跳转无效或次数过多");
                    String target = location.trim();
                    // URI.resolve("?v=2") would incorrectly drop the current file name.
                    URI next =
                            current.resolve(
                                    new URI(
                                            target.startsWith("?")
                                                    ? current.getRawPath() + target
                                                    : target));
                    if (!"https".equalsIgnoreCase(initial.getScheme())
                            || !initial.getScheme().equalsIgnoreCase(next.getScheme())
                            || !initial.getHost().equalsIgnoreCase(next.getHost())
                            || next.getRawUserInfo() != null
                            || port(initial) != port(next))
                        throw new ImportError("仅允许脚本订阅在同一 HTTPS 来源内跳转");
                    current = withoutCredentials(next, next.getRawPath());
                    continue;
                }
                if (status == 401) throw new ImportError("脚本订阅认证失败（HTTP 401），请检查账号和密码");
                if (status != 200) throw new ImportError("脚本订阅读取失败（HTTP " + status + "）");
                InputStream in = c.getInputStream();
                try {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        timeout(deadline, 10000);
                        if (out.size() + n > limit) throw new ImportError("脚本订阅超过大小限制");
                        out.write(buffer, 0, n);
                    }
                    timeout(deadline, 10000);
                    return new Response(current, out.toByteArray());
                } finally {
                    in.close();
                }
            } finally {
                c.disconnect();
            }
        }
    }
}
