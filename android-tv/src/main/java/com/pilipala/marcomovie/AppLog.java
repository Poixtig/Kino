package com.pilipala.marcomovie;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Bounded in-memory diagnostic ring buffer that works both on Android (forwarding to logcat) and in
 * offline JVM tests without requiring the Android framework jar at runtime.
 */
final class AppLog {
    static final int CAPACITY = 4000;
    private static final ArrayDeque<String> ENTRIES = new ArrayDeque<>(CAPACITY);
    private static final SimpleDateFormat TIME_FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
    private static final SimpleDateFormat FULL_TIME_FMT =
            new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US);
    private static volatile String appVersion = "";

    static void setAppVersion(String version) {
        if (version != null && !version.isEmpty()) appVersion = version;
    }
    private static final Method ANDROID_INFO;
    private static final Method ANDROID_WARN;

    static {
        Method info = null, warn = null;
        try {
            Class<?> log = Class.forName("android.util.Log");
            info = log.getMethod("i", String.class, String.class);
            warn = log.getMethod("w", String.class, String.class, Throwable.class);
        } catch (Throwable ignored) {
        }
        ANDROID_INFO = info;
        ANDROID_WARN = warn;
    }

    private AppLog() {}

    static void i(String tag, String message) {
        record("I", tag, message, null);
        if (ANDROID_INFO != null) {
            try {
                ANDROID_INFO.invoke(null, safeTag(tag), message == null ? "" : message);
            } catch (Throwable ignored) {
            }
        }
    }

    static void w(String tag, String message) {
        w(tag, message, null);
    }

    static void w(String tag, String message, Throwable error) {
        record("W", tag, message, error);
        if (ANDROID_WARN != null) {
            try {
                ANDROID_WARN.invoke(null, safeTag(tag), message == null ? "" : message, error);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String safeTag(String tag) {
        return tag == null || tag.isEmpty() ? "Kino" : tag;
    }

    private static void record(String level, String tag, String message, Throwable error) {
        String ts;
        synchronized (TIME_FMT) {
            ts = TIME_FMT.format(new Date());
        }
        StringBuilder line = new StringBuilder(112);
        line.append(ts)
                .append(' ')
                .append(level)
                .append('/')
                .append(safeTag(tag))
                .append(": ")
                .append(message == null ? "" : message);
        if (error != null) {
            line.append(" (").append(error.getClass().getSimpleName());
            String detail = error.getMessage();
            if (detail != null && !detail.isEmpty()) line.append(": ").append(detail);
            line.append(')');
        }
        synchronized (ENTRIES) {
            while (ENTRIES.size() >= CAPACITY) ENTRIES.pollFirst();
            ENTRIES.addLast(line.toString());
        }
    }

    static List<String> entries() {
        synchronized (ENTRIES) {
            return new ArrayList<>(ENTRIES);
        }
    }

    static String dump() {
        return dump(true);
    }

    static String dump(boolean includeDeviceInfo) {
        List<String> snapshot = entries();
        String nowStr;
        synchronized (FULL_TIME_FMT) {
            nowStr = FULL_TIME_FMT.format(new Date());
        }
        StringBuilder out = new StringBuilder(snapshot.size() * 80 + 160);
        out.append("=== Kino 运行诊断日志 ===\n");
        if (!appVersion.isEmpty()) {
            out.append("应用版本: ").append(appVersion).append('\n');
        }
        out.append("导出时间: ").append(nowStr)
                .append(" · 共 ").append(snapshot.size()).append(" 条\n");
        if (includeDeviceInfo) {
        try {
            out.append("系统环境: Android ")
                    .append(android.os.Build.VERSION.RELEASE)
                    .append(" (API ")
                    .append(android.os.Build.VERSION.SDK_INT)
                    .append(")");
            try {
                Class<?> buildCls = Class.forName("android.os.Build");
                Object mfg = buildCls.getField("MANUFACTURER").get(null);
                Object mdl = buildCls.getField("MODEL").get(null);
                Object abisObj = buildCls.getField("SUPPORTED_ABIS").get(null);
                String abi =
                        abisObj instanceof String[] && ((String[]) abisObj).length > 0
                                ? ((String[]) abisObj)[0]
                                : "";
                if (mfg != null || mdl != null) {
                    out.append(" · ")
                            .append(mfg == null ? "" : mfg)
                            .append(' ')
                            .append(mdl == null ? "" : mdl);
                }
                if (!abi.isEmpty()) {
                    out.append(" · ABI=").append(abi);
                }
            } catch (Throwable ignoredBuildMeta) {
            }
            out.append("\n");
        } catch (Throwable ignored) {
        }
        try {
            Runtime rt = Runtime.getRuntime();
            long usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L);
            long totalMb = rt.totalMemory() / (1024L * 1024L);
            long maxMb = rt.maxMemory() / (1024L * 1024L);
            int pct = maxMb > 0 ? (int) ((usedMb * 100L) / maxMb) : 0;
            out.append("堆内存状态: ")
                    .append(usedMb)
                    .append(" / ")
                    .append(totalMb)
                    .append(" / ")
                    .append(maxMb)
                    .append(" MiB (")
                    .append(pct)
                    .append("%)\n");
        } catch (Throwable ignored) {
        }
        }
        out.append("========================\n");
        for (int i = 0; i < snapshot.size(); i++) {
            if (i > 0) out.append('\n');
            out.append(snapshot.get(i));
        }
        return out.toString();
    }

    static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }
}
