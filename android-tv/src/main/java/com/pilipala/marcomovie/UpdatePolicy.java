// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie;

import java.util.regex.Pattern;

import java.net.URI;

/** Public update metadata policy for Kino (Poixtig/Kino), with multi-mirror GitHub acceleration. */
final class UpdatePolicy {
    private static final java.util.regex.Pattern RX_CONTENT_RANGE_BYTES = java.util.regex.Pattern.compile("bytes ([0-9]+)-([0-9]+)/([0-9]+)");
    private static final Pattern RX_SEMVER = Pattern.compile("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.]+)?");
    private static final Pattern RX_SHA256 = Pattern.compile("[a-f0-9]{64}");
    static final long MAX_APK = 128L * 1024 * 1024;
    static final String REPO = "Poixtig/Kino";
    static final String RELEASE_BASE = "https://github.com/" + REPO + "/releases/download/";
    static final String LATEST_FEED_DIRECT =
            "https://github.com/" + REPO + "/releases/latest/download/android-tv.json";
    static final String RAW_FEED_DIRECT =
            "https://raw.githubusercontent.com/" + REPO + "/main/dist/android-tv.json";

    static final String[] MIRROR_PREFIXES =
            new String[] {
                "https://gh-proxy.org/",
                "https://ghfast.top/",
                "https://gh-proxy.com/",
                "https://hk.gh-proxy.com/",
                "https://ghproxy.net/"
            };

    /** Legacy primary mirror constant kept for UI/source checks. */
    static final String MIRROR = MIRROR_PREFIXES[0];

    static String[] feeds(String channel) {
        if (!"stable".equals(channel) && !"preview".equals(channel))
            throw new IllegalArgumentException("channel");
        return new String[] {
            MIRROR_PREFIXES[0] + LATEST_FEED_DIRECT,
            MIRROR_PREFIXES[1] + LATEST_FEED_DIRECT,
            MIRROR_PREFIXES[2] + LATEST_FEED_DIRECT,
            MIRROR_PREFIXES[3] + LATEST_FEED_DIRECT,
            MIRROR_PREFIXES[4] + LATEST_FEED_DIRECT,
            LATEST_FEED_DIRECT,
            RAW_FEED_DIRECT
        };
    }


    static String preferredTvAbi() {
        try {
            String[] abis = android.os.Build.SUPPORTED_64_BIT_ABIS;
            if (abis != null) {
                for (String abi : abis) {
                    if ("arm64-v8a".equals(abi)) return "arm64-v8a";
                }
            }
        } catch (Throwable ignored) {
        }
        return "armeabi-v7a";
    }

    static String platform(boolean mobile) {
        return mobile ? "android-mobile" : "android-tv";
    }

    static boolean mobileEdition(String edition) {
        if ("mobile".equals(edition)) return true;
        if ("tv".equals(edition)) return false;
        throw new IllegalArgumentException("Unknown application edition");
    }

    static String[] feeds(String channel, boolean mobile) {
        return feeds(channel);
    }

    static String stripMirrorPrefix(String url) {
        if (url == null) return "";
        for (String prefix : MIRROR_PREFIXES) {
            if (url.startsWith(prefix)) return url.substring(prefix.length());
        }
        if (url.startsWith("https://mirror.ghproxy.com/")) {
            return url.substring("https://mirror.ghproxy.com/".length());
        }
        return url;
    }

    static String mirrorLabel(String url) {
        if (url == null) return "未知线路";
        if (url.startsWith("https://gh-proxy.org/")) return "镜像 gh-proxy.org";
        if (url.startsWith("https://ghfast.top/")) return "镜像 ghfast.top";
        if (url.startsWith("https://gh-proxy.com/")) return "镜像 gh-proxy.com";
        if (url.startsWith("https://hk.gh-proxy.com/")) return "镜像 hk.gh-proxy.com";
        if (url.startsWith("https://ghproxy.net/")) return "镜像 ghproxy.net";
        if (url.startsWith("https://mirror.ghproxy.com/")) return "镜像 mirror.ghproxy.com";
        if (url.startsWith("https://raw.githubusercontent.com/")) return "GitHub Raw";
        return "GitHub 直连";
    }

    static boolean editionUrl(String url, String version, boolean mobile) {
        if (!apkUrl(url)) return false;
        String canonical = stripMirrorPrefix(url);
        String platform = platform(mobile);
        String[] files =
                new String[] {
                    "Kino-v" + version + "-armeabi-v7a-tv.apk",
                    "Kino-v" + version + "-arm64-v8a-tv.apk",
                    "Kino-" + version + "-" + platform + ".apk",
                    "Kino-v" + version + ".apk"
                };
        String[] tags =
                new String[] {
                    "v" + version,
                    "v" + version + "-preview",
                    platform + "-v" + version
                };
        for (String file : files) {
            for (String tag : tags) {
                if (canonical.equals(RELEASE_BASE + tag + "/" + file)) return true;
            }
        }
        return false;
    }

    /** Builds ordered multi-mirror + direct GitHub download candidates for the verified release. */
    static String[] downloads(String version, boolean mobile, String primary, String github) {
        if (!editionUrl(primary, version, mobile))
            throw new IllegalArgumentException("APK edition");
        String canonical =
                (github != null && !github.isEmpty())
                        ? stripMirrorPrefix(github)
                        : stripMirrorPrefix(primary);
        if (!canonical.startsWith(RELEASE_BASE) || !editionUrl(canonical, version, mobile))
            throw new IllegalArgumentException("Invalid release download URL");
        String[] out = new String[MIRROR_PREFIXES.length + 1];
        for (int i = 0; i < MIRROR_PREFIXES.length; i++) {
            out[i] = MIRROR_PREFIXES[i] + canonical;
        }
        out[MIRROR_PREFIXES.length] = canonical;
        return out;
    }

    static String[] downloads(String version) {
        return downloads(version, false);
    }

    static String[] downloads(String version, boolean mobile) {
        if (version == null
                || !RX_SEMVER.matcher(version).matches()
                || version.length() > 48) throw new IllegalArgumentException("version");
        String canonical =
                RELEASE_BASE + "v" + version + "/Kino-v" + version + "-armeabi-v7a-tv.apk";
        String[] out = new String[MIRROR_PREFIXES.length + 1];
        for (int i = 0; i < MIRROR_PREFIXES.length; i++) {
            out[i] = MIRROR_PREFIXES[i] + canonical;
        }
        out[MIRROR_PREFIXES.length] = canonical;
        return out;
    }

    static boolean apkUrl(String value) {
        try {
            String canonical = stripMirrorPrefix(value);
            URI u = new URI(canonical);
            return "https".equals(u.getScheme())
                    && u.getUserInfo() == null
                    && u.getPort() == -1
                    && u.getQuery() == null
                    && u.getFragment() == null
                    && "github.com".equals(u.getHost())
                    && u.getPath().startsWith("/" + REPO + "/releases/download/")
                    && u.getPath().endsWith(".apk")
                    && !u.getPath().contains("..")
                    && u.getRawPath().equals(u.getPath());
        } catch (Exception e) {
            return false;
        }
    }

    static boolean transferUrl(String value) {
        try {
            URI u = new URI(value);
            String h = u.getHost();
            if (h == null) return false;
            return "https".equals(u.getScheme())
                    && u.getUserInfo() == null
                    && u.getPort() == -1
                    && ("gh-proxy.org".equals(h)
                            || h.endsWith(".gh-proxy.org")
                            || "ghfast.top".equals(h)
                            || h.endsWith(".ghfast.top")
                            || "gh-proxy.com".equals(h)
                            || h.endsWith(".gh-proxy.com")
                            || "ghproxy.net".equals(h)
                            || h.endsWith(".ghproxy.net")
                            || "mirror.ghproxy.com".equals(h)
                            || h.endsWith(".ghproxy.com")
                            || "raw.githubusercontent.com".equals(h)
                            || "github.com".equals(h)
                            || "release-assets.githubusercontent.com".equals(h)
                            || "objects.githubusercontent.com".equals(h));
        } catch (Exception e) {
            return false;
        }
    }

    static void validate(
            int code,
            String version,
            int minSdk,
            long size,
            String sha,
            String url,
            boolean preview,
            String channel) {
        validate(code, version, minSdk, size, sha, url, preview, channel, false);
    }

    static void validate(
            int code,
            String version,
            int minSdk,
            long size,
            String sha,
            String url,
            boolean preview,
            String channel,
            boolean mobile) {
        if (code <= 0
                || version == null
                || !RX_SEMVER.matcher(version).matches()
                || version.length() > 48
                || minSdk < 23
                || minSdk > 100
                || size < 1
                || size > MAX_APK
                || sha == null
                || !RX_SHA256.matcher(sha).matches()
                || !apkUrl(url)
                || !editionUrl(url, version, mobile)
                || (!"stable".equals(channel) && !"preview".equals(channel))
                || ("stable".equals(channel) && preview))
            throw new IllegalArgumentException("Invalid update metadata");
    }

    static boolean newer(int offered, int installed) {
        return offered > installed;
    }

    static long resumeOffset(long requested, int status, String range, long size)
            throws java.io.IOException {
        if (requested < 0 || requested >= size) throw new java.io.IOException("invalid offset");
        if (status == 200) return 0;
        if (status == 404) throw new java.io.IOException("http 404");
        if (status != 206 || requested == 0 || range == null)
            throw new java.io.IOException("invalid range response");
        java.util.regex.Matcher m = RX_CONTENT_RANGE_BYTES.matcher(range);
        try {
            if (!m.matches()
                    || Long.parseLong(m.group(1)) != requested
                    || Long.parseLong(m.group(2)) != size - 1
                    || Long.parseLong(m.group(3)) != size)
                throw new java.io.IOException("range mismatch");
        } catch (NumberFormatException e) {
            throw new java.io.IOException("range number", e);
        }
        return requested;
    }
}
