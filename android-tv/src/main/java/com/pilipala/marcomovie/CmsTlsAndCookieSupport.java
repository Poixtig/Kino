package com.pilipala.marcomovie;

import java.io.*;
import java.net.*;
import java.util.*;
import javax.net.ssl.*;

/**
 * API-23 ISRG Root X1 TLS compatibility, SNI override socket factory, redirect cookie merging,
 * and JSON-with-comments stripping extracted from {@link Cms}.
 */
final class CmsTlsAndCookieSupport {

    private CmsTlsAndCookieSupport() {}

    private static boolean needsCommentOrTrailingCommaStrip(String source) {
        int len = source.length();
        boolean quoted = false, escaped = false;
        for (int i = 0; i < len; i++) {
            char ch = source.charAt(i);
            if (quoted) {
                if (escaped) {
                    escaped = false;
                } else if (ch == '\\') {
                    escaped = true;
                } else if (ch == '"') {
                    quoted = false;
                } else if (ch < 0x20) {
                    return true;
                }
                continue;
            }
            if (ch == '"') {
                quoted = true;
                continue;
            }
            if (ch == '/' && i + 1 < len) {
                char next = source.charAt(i + 1);
                if (next == '/' || next == '*') return true;
            }
            if (ch == ',') {
                int j = i + 1;
                while (j < len && Character.isWhitespace(source.charAt(j))) j++;
                if (j < len && (source.charAt(j) == '}' || source.charAt(j) == ']')) {
                    return true;
                }
            }
        }
        return false;
    }

    public static String withoutComments(String source) throws IOException {
        if (source == null) return "";
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        // Zero-allocation fast path for standard JSON (crucial for multi-megabyte subscriptions on
        // low-RAM TV devices where allocating multiple 16 MiB StringBuilders risks GC stalls/OOM).
        if (!needsCommentOrTrailingCommaStrip(source)) {
            return source;
        }
        int len = source.length();
        StringBuilder clean = new StringBuilder(len);
        boolean quoted = false, escaped = false;
        for (int i = 0; i < len; i++) {
            char ch = source.charAt(i);
            if (quoted) {
                if (escaped) {
                    escaped = false;
                    clean.append(ch);
                } else if (ch == '\\') {
                    escaped = true;
                    clean.append(ch);
                } else if (ch == '"') {
                    quoted = false;
                    clean.append(ch);
                } else if (ch == '\n') {
                    clean.append("\\n");
                } else if (ch == '\r') {
                    clean.append("\\r");
                } else if (ch == '\t') {
                    clean.append("\\t");
                } else if (ch < 0x20) {
                    clean.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                } else {
                    clean.append(ch);
                }
                continue;
            }
            if (ch == '"') {
                quoted = true;
                clean.append(ch);
                continue;
            }
            if (ch == '/' && i + 1 < len && source.charAt(i + 1) == '/') {
                while (i < len && source.charAt(i) != '\n') i++;
                clean.append('\n');
                continue;
            }
            if (ch == '/' && i + 1 < len && source.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < len && !(source.charAt(i) == '*' && source.charAt(i + 1) == '/'))
                    i++;
                if (i + 1 >= len) throw new IOException("配置注释没有结束");
                i++;
                clean.append(' ');
                continue;
            }
            clean.append(ch);
        }
        // Strip trailing commas before '}' or ']' outside string literals in-place in clean
        int cLen = clean.length();
        int write = 0;
        quoted = false;
        escaped = false;
        for (int i = 0; i < cLen; i++) {
            char ch = clean.charAt(i);
            if (quoted) {
                clean.setCharAt(write++, ch);
                if (escaped) escaped = false;
                else if (ch == '\\') escaped = true;
                else if (ch == '"') quoted = false;
                continue;
            }
            if (ch == '"') {
                quoted = true;
                clean.setCharAt(write++, ch);
                continue;
            }
            if (ch == ',') {
                int j = i + 1;
                while (j < cLen && Character.isWhitespace(clean.charAt(j))) j++;
                if (j < cLen && (clean.charAt(j) == '}' || clean.charAt(j) == ']')) {
                    continue;
                }
            }
            clean.setCharAt(write++, ch);
        }
        clean.setLength(write);
        return clean.toString();
    }

    private static final String ISRG_ROOT_X1_PEM =
            "-----BEGIN CERTIFICATE-----\n"
                    + "MIIFazCCA1OgAwIBAgIRAIIQz7DSQONZRGPgu2OCiwAwDQYJKoZIhvcNAQELBQAw\n"
                    + "TzELMAkGA1UEBhMCVVMxKTAnBgNVBAoTIEludGVybmV0IFNlY3VyaXR5IFJlc2Vh\n"
                    + "cmNoIEdyb3VwMRUwEwYDVQQDEwxJU1JHIFJvb3QgWDEwHhcNMTUwNjA0MTEwNDM4\n"
                    + "WhcNMzUwNjA0MTEwNDM4WjBPMQswCQYDVQQGEwJVUzEpMCcGA1UEChMgSW50ZXJu\n"
                    + "ZXQgU2VjdXJpdHkgUmVzZWFyY2ggR3JvdXAxFTATBgNVBAMTDElTUkcgUm9vdCBY\n"
                    + "MTCCAiIwDQYJKoZIhvcNAQEBBQADggIPADCCAgoCggIBAK3oJHP0FDfzm54rVygc\n"
                    + "h77ct984kIxuPOZXoHj3dcKi/vVqbvYATyjb3miGbESTtrFj/RQSa78f0uoxmyF+\n"
                    + "0TM8ukj13Xnfs7j/EvEhmkvBioZxaUpmZmyPfjxwv60pIgbz5MDmgK7iS4+3mX6U\n"
                    + "A5/TR5d8mUgjU+g4rk8Kb4Mu0UlXjIB0ttov0DiNewNwIRt18jA8+o+u3dpjq+sW\n"
                    + "T8KOEUt+zwvo/7V3LvSye0rgTBIlDHCNAymg4VMk7BPZ7hm/ELNKjD+Jo2FR3qyH\n"
                    + "B5T0Y3HsLuJvW5iB4YlcNHlsdu87kGJ55tukmi8mxdAQ4Q7e2RCOFvu396j3x+UC\n"
                    + "B5iPNgiV5+I3lg02dZ77DnKxHZu8A/lJBdiB3QW0KtZB6awBdpUKD9jf1b0SHzUv\n"
                    + "KBds0pjBqAlkd25HN7rOrFleaJ1/ctaJxQZBKT5ZPt0m9STJEadao0xAH0ahmbWn\n"
                    + "OlFuhjuefXKnEgV4We0+UXgVCwOPjdAvBbI+e0ocS3MFEvzG6uBQE3xDk3SzynTn\n"
                    + "jh8BCNAw1FtxNrQHusEwMFxIt4I7mKZ9YIqioymCzLq9gwQbooMDQaHWBfEbwrbw\n"
                    + "qHyGO0aoSCqI3Haadr8faqU9GY/rOPNk3sgrDQoo//fb4hVC1CLQJ13hef4Y53CI\n"
                    + "rU7m2Ys6xt0nUW7/vGT1M0NPAgMBAAGjQjBAMA4GA1UdDwEB/wQEAwIBBjAPBgNV\n"
                    + "HRMBAf8EBTADAQH/MB0GA1UdDgQWBBR5tFnme7bl5AFzgAiIyBpY9umbbjANBgkq\n"
                    + "hkiG9w0BAQsFAAOCAgEAVR9YqbyyqFDQDLHYGmkgJykIrGF1XIpu+ILlaS/V9lZL\n"
                    + "ubhzEFnTIZd+50xx+7LSYK05qAvqFyFWhfFQDlnrzuBZ6brJFe+GnY+EgPbk6ZGQ\n"
                    + "3BebYhtF8GaV0nxvwuo77x/Py9auJ/GpsMiu/X1+mvoiBOv/2X/qkSsisRcOj/KK\n"
                    + "NFtY2PwByVS5uCbMiogziUwthDyC3+6WVwW6LLv3xLfHTjuCvjHIInNzktHCgKQ5\n"
                    + "ORAzI4JMPJ+GslWYHb4phowim57iaztXOoJwTdwJx4nLCgdNbOhdjsnvzqvHu7Ur\n"
                    + "TkXWStAmzOVyyghqpZXjFaH3pO3JLF+l+/+sKAIuvtd7u+Nxe5AW0wdeRlN8NwdC\n"
                    + "jNPElpzVmbUq4JUagEiuTDkHzsxHpFKVK7q4+63SM1N95R1NbdWhscdCb+ZAJzVc\n"
                    + "oyi3B43njTOQ5yOf+1CceWxG1bQVs5ZufpsMljq4Ui0/1lvh+wjChP4kqKOJ2qxq\n"
                    + "4RgqsahDYVvTH9w7jXbyLeiNdd8XM2w9U/t7y0Ff/9yi0GE44Za4rF2LN9d11TPA\n"
                    + "mRGunUHBcnWEvgJBQl9nJEiU0Zsnvgc/ubhPgXRR4Xq37Z0j4r7g1SgEEzwxA57d\n"
                    + "emyPxgcYxn/eR44/KJ4EBs+lVDR3veyJm+kXQ99b21/+jh5Xos1AnX5iItreGCc=\n"
                    + "-----END CERTIFICATE-----";

    private static volatile boolean api23TrustInstalled;

    /**
     * Android 6.0 (API 23) ignores {@code res/xml/network_security_config.xml} (#55), so Let's
     * Encrypt ({@code ISRG Root X1}) HTTPS sites fail certificate validation while HTTP works.
     * Installs a composite [system + ISRG Root X1] default SSLSocketFactory on API 14..23 devices.
     */
    static void ensureApi23RootTrust() {
        if (api23TrustInstalled) return;
        int sdk = 0;
        try {
            sdk = Class.forName("android.os.Build$VERSION").getField("SDK_INT").getInt(null);
        } catch (Throwable ignored) {
        }
        if (sdk < 14 || sdk >= 24) {
            api23TrustInstalled = true;
            return;
        }
        synchronized (CmsTlsAndCookieSupport.class) {
            if (api23TrustInstalled) return;
            api23TrustInstalled = true;
            try {
                SSLSocketFactory compat = buildCompositeIsrgSocketFactory();
                if (compat != null) {
                    HttpsURLConnection.setDefaultSSLSocketFactory(compat);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    static SSLSocketFactory buildCompositeIsrgSocketFactory() {
        try {
            X509TrustManager systemTm = null;
            TrustManagerFactory sysTmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            sysTmf.init((java.security.KeyStore) null);
            for (TrustManager tm : sysTmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager) {
                    systemTm = (X509TrustManager) tm;
                    break;
                }
            }
            java.security.cert.CertificateFactory cf =
                    java.security.cert.CertificateFactory.getInstance("X.509");
            java.security.cert.X509Certificate isrgCert =
                    (java.security.cert.X509Certificate)
                            cf.generateCertificate(
                                    new ByteArrayInputStream(ISRG_ROOT_X1_PEM.getBytes("UTF-8")));
            java.security.KeyStore ks =
                    java.security.KeyStore.getInstance(java.security.KeyStore.getDefaultType());
            ks.load(null, null);
            ks.setCertificateEntry("isrg_root_x1", isrgCert);
            TrustManagerFactory isrgTmf =
                    TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            isrgTmf.init(ks);
            X509TrustManager isrgTm = null;
            for (TrustManager tm : isrgTmf.getTrustManagers()) {
                if (tm instanceof X509TrustManager) {
                    isrgTm = (X509TrustManager) tm;
                    break;
                }
            }
            final X509TrustManager finalSys = systemTm;
            final X509TrustManager finalIsrg = isrgTm;
            X509TrustManager composite =
                    new X509TrustManager() {
                        @Override
                        public void checkClientTrusted(
                                java.security.cert.X509Certificate[] chain, String authType)
                                throws java.security.cert.CertificateException {
                            if (finalSys != null) finalSys.checkClientTrusted(chain, authType);
                        }

                        @Override
                        public void checkServerTrusted(
                                java.security.cert.X509Certificate[] chain, String authType)
                                throws java.security.cert.CertificateException {
                            try {
                                if (finalSys != null) {
                                    finalSys.checkServerTrusted(chain, authType);
                                    return;
                                }
                            } catch (java.security.cert.CertificateException ignored) {
                            }
                            if (finalIsrg != null) {
                                finalIsrg.checkServerTrusted(chain, authType);
                            } else {
                                throw new java.security.cert.CertificateException(
                                        "No trust manager available");
                            }
                        }

                        @Override
                        public java.security.cert.X509Certificate[] getAcceptedIssuers() {
                            List<java.security.cert.X509Certificate> out = new ArrayList<>();
                            if (finalSys != null)
                                out.addAll(Arrays.asList(finalSys.getAcceptedIssuers()));
                            if (finalIsrg != null)
                                out.addAll(Arrays.asList(finalIsrg.getAcceptedIssuers()));
                            return out.toArray(new java.security.cert.X509Certificate[out.size()]);
                        }
                    };
            SSLContext ctx = SSLContext.getInstance("TLS");
            ctx.init(null, new TrustManager[] {composite}, null);
            return new SniOverrideSocketFactory(ctx.getSocketFactory(), null);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static class SniOverrideSocketFactory extends SSLSocketFactory {
        private final SSLSocketFactory delegate;
        private final String sniHost;

        SniOverrideSocketFactory(SSLSocketFactory delegate, String sniHost) {
            this.delegate = delegate;
            this.sniHost = sniHost;
        }

        @Override
        public String[] getDefaultCipherSuites() {
            return delegate.getDefaultCipherSuites();
        }

        @Override
        public String[] getSupportedCipherSuites() {
            return delegate.getSupportedCipherSuites();
        }

        @Override
        public Socket createSocket() throws IOException {
            return configureSocket(delegate.createSocket(), sniHost);
        }

        @Override
        public Socket createSocket(Socket s, String host, int port, boolean autoClose)
                throws IOException {
            String targetHost = sniHost != null && !sniHost.isEmpty() ? sniHost : host;
            return configureSocket(
                    delegate.createSocket(s, targetHost, port, autoClose), targetHost);
        }

        @Override
        public Socket createSocket(String host, int port) throws IOException {
            return configureSocket(
                    delegate.createSocket(host, port),
                    sniHost != null && !sniHost.isEmpty() ? sniHost : host);
        }

        @Override
        public Socket createSocket(String host, int port, InetAddress localHost, int localPort)
                throws IOException {
            return configureSocket(
                    delegate.createSocket(host, port, localHost, localPort),
                    sniHost != null && !sniHost.isEmpty() ? sniHost : host);
        }

        @Override
        public Socket createSocket(InetAddress host, int port) throws IOException {
            return configureSocket(delegate.createSocket(host, port), sniHost);
        }

        @Override
        public Socket createSocket(
                InetAddress address, int port, InetAddress localAddress, int localPort)
                throws IOException {
            return configureSocket(
                    delegate.createSocket(address, port, localAddress, localPort), sniHost);
        }

        private static Socket configureSocket(Socket socket, String hostname) {
            if (socket instanceof SSLSocket) {
                SSLSocket ssl = (SSLSocket) socket;
                String[] supported = ssl.getSupportedProtocols();
                if (supported != null) {
                    List<String> enabled = new ArrayList<>();
                    for (String p : supported) {
                        if ("TLSv1.3".equals(p) || "TLSv1.2".equals(p)) enabled.add(p);
                    }
                    if (!enabled.isEmpty()) {
                        ssl.setEnabledProtocols(enabled.toArray(new String[0]));
                    }
                }
                if (hostname != null
                        && !hostname.isEmpty()
                        && !hostname.startsWith("[")
                        && !Cms.isIpv4Literal(hostname)) {
                    try {
                        ssl.getClass().getMethod("setHostname", String.class).invoke(ssl, hostname);
                    } catch (Throwable ignored) {
                    }
                }
            }
            return socket;
        }
    }

    static List<Cms.RedirectCookie> parseSetCookies(List<String> headerValues, URL requestUrl) {
        List<Cms.RedirectCookie> result = new ArrayList<>();
        if (headerValues == null || headerValues.isEmpty()) return result;
        String reqHost = requestUrl.getHost().toLowerCase(Locale.ROOT);
        for (String raw : headerValues) {
            if (raw == null || raw.trim().isEmpty()) continue;
            String[] parts = raw.split(";");
            if (parts.length == 0) continue;
            String first = parts[0].trim();
            int eq = first.indexOf('=');
            if (eq <= 0) continue;
            String name = first.substring(0, eq).trim();
            String value = first.substring(eq + 1).trim();
            if (name.isEmpty()) continue;

            String domain = reqHost;
            boolean hostOnly = true;
            String path = "/";
            boolean expired = value.isEmpty();

            for (int i = 1; i < parts.length; i++) {
                String attr = parts[i].trim();
                if (attr.isEmpty()) continue;
                int aEq = attr.indexOf('=');
                String aKey =
                        (aEq < 0 ? attr : attr.substring(0, aEq)).trim().toLowerCase(Locale.ROOT);
                String aVal = aEq < 0 ? "" : attr.substring(aEq + 1).trim();
                if ("domain".equals(aKey) && !aVal.isEmpty()) {
                    String clean = stripLeadingDots(aVal).toLowerCase(Locale.ROOT);
                    if (clean.contains(".")
                            && (reqHost.equals(clean) || reqHost.endsWith("." + clean))) {
                        domain = clean;
                        hostOnly = false;
                    }
                } else if ("path".equals(aKey) && aVal.startsWith("/")) {
                    path = aVal;
                } else if ("max-age".equals(aKey)) {
                    try {
                        long secs = Long.parseLong(aVal);
                        if (secs <= 0) expired = true;
                    } catch (Exception ignored) {
                    }
                }
            }
            if (!expired) {
                result.add(new Cms.RedirectCookie(name, value, domain, hostOnly, path));
            }
        }
        return result;
    }

    static void mergeCms.RedirectCookies(
            Map<String, String> headers, Collection<Cms.RedirectCookie> cookies, URL target) {
        Map<String, String> map = new LinkedHashMap<>();
        String existing = null;
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if ("cookie".equalsIgnoreCase(entry.getKey())) {
                existing = entry.getValue();
                break;
            }
        }
        if (existing != null && !existing.trim().isEmpty()) {
            String[] pairs = existing.split(";");
            for (String pair : pairs) {
                int eq = pair.indexOf('=');
                if (eq > 0) {
                    map.put(pair.substring(0, eq).trim(), pair.substring(eq + 1).trim());
                }
            }
        }
        for (Cms.RedirectCookie rc : cookies) {
            if (rc.matches(target)) {
                map.put(rc.name, rc.value);
            }
        }
        if (!map.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, String> e : map.entrySet()) {
                if (sb.length() > 0) sb.append("; ");
                sb.append(e.getKey()).append("=").append(e.getValue());
            }
            for (Iterator<String> it = headers.keySet().iterator(); it.hasNext(); ) {
                if ("cookie".equalsIgnoreCase(it.next())) it.remove();
            }
            headers.put("Cookie", sb.toString());
        }
    }
}
