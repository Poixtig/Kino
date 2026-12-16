package com.pilipala.catpaw;

/** One embedded Node engine for the application; subscriptions run in worker isolates. */
public final class NodeRuntime {
    /** The runtime cannot start on this installation; no subscription code has executed. */
    public static final class RuntimeUnavailableException extends java.io.IOException {
        public RuntimeUnavailableException(String message) {
            super(message);
        }
    }

    private static final String SENTINEL_FILE = "node_boot_attempt.json";
    private static boolean started, exited;
    private static String rootPath;

    private static native int run(String script, String root, String ready);

    private static java.io.File sentinelFile(android.content.Context context, String root) {
        if (root != null && !root.trim().isEmpty()) {
            return new java.io.File(root, SENTINEL_FILE);
        }
        if (context == null) return null;
        java.io.File files = context.getFilesDir();
        if (files == null) return null;
        return new java.io.File(new java.io.File(files, "catpaw"), SENTINEL_FILE);
    }

    private static long currentVersionCode(android.content.Context context) {
        if (context == null) return 0L;
        try {
            android.content.pm.PackageInfo info =
                    context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (info == null) return 0L;
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                return info.getLongVersionCode();
            }
            @SuppressWarnings("deprecation")
            int legacy = info.versionCode;
            return legacy;
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    private static org.json.JSONObject readSentinel(java.io.File file) {
        if (file == null || !file.isFile() || file.length() <= 0 || file.length() > 16384) {
            return null;
        }
        try (java.io.FileInputStream in = new java.io.FileInputStream(file);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > 16384) return null;
                out.write(buf, 0, n);
            }
            return new org.json.JSONObject(new String(out.toByteArray(), "UTF-8"));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeSentinel(java.io.File file, org.json.JSONObject payload) {
        if (file == null || payload == null) return;
        try {
            java.io.File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) parent.mkdirs();
            try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
                out.write(payload.toString().getBytes("UTF-8"));
                out.getFD().sync();
            }
        } catch (Throwable ignored) {
        }
    }

    public static boolean isDisabledByCrashGuard(android.content.Context context) {
        return isDisabledByCrashGuard(context, null);
    }

    static boolean isDisabledByCrashGuard(android.content.Context context, String root) {
        java.io.File file = sentinelFile(context, root);
        org.json.JSONObject obj = readSentinel(file);
        if (obj == null) return false;
        long recordedVersion = obj.optLong("versionCode", -1L);
        long currentVersion = currentVersionCode(context);
        if (currentVersion > 0L && recordedVersion > 0L && recordedVersion != currentVersion) {
            return false;
        }
        String state = obj.optString("state", "");
        return "starting".equals(state) || "disabled".equals(state);
    }

    public static String crashGuardReason(android.content.Context context) {
        java.io.File file = sentinelFile(context, null);
        org.json.JSONObject obj = readSentinel(file);
        if (obj == null) return "";
        if (!isDisabledByCrashGuard(context, null)) return "";
        return obj.optString("reason", "native_boot_crash");
    }

    public static synchronized void resetCrashGuard(android.content.Context context) {
        java.io.File file = sentinelFile(context, null);
        if (file != null && file.isFile()) {
            file.delete();
        }
    }

    public static void markHealthy(android.content.Context context, String root) {
        java.io.File file = sentinelFile(context, root);
        if (file == null) return;
        try {
            org.json.JSONObject obj = new org.json.JSONObject();
            obj.put("state", "healthy");
            obj.put("versionCode", currentVersionCode(context));
            obj.put("ts", System.currentTimeMillis());
            writeSentinel(file, obj);
        } catch (Throwable ignored) {
        }
    }

    public static boolean checkArm32CpuFeaturesSupported(String cpuInfoText) {
        if (cpuInfoText == null || cpuInfoText.trim().isEmpty()) return true;
        boolean sawFeaturesLine = false;
        boolean hasNeon = false;
        boolean hasVfpv3 = false;
        for (String line : cpuInfoText.split("\n")) {
            String trimmed = line.trim();
            String lower = trimmed.toLowerCase(java.util.Locale.US);
            if (!lower.startsWith("features")) continue;
            int colon = lower.indexOf(':');
            if (colon < 0) continue;
            sawFeaturesLine = true;
            String[] tokens = lower.substring(colon + 1).trim().split("\\s+");
            for (String token : tokens) {
                if ("neon".equals(token) || "asimd".equals(token)) {
                    hasNeon = true;
                }
                if ("vfpv3".equals(token) || "vfpv4".equals(token) || "asimd".equals(token)) {
                    hasVfpv3 = true;
                }
            }
        }
        return !sawFeaturesLine || (hasNeon && hasVfpv3);
    }

    private static boolean isCurrentProcessArm32() {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 23 && android.os.Process.is64Bit()) {
                return false;
            }
        } catch (Throwable ignored) {
        }
        try {
            String[] abis = android.os.Build.SUPPORTED_ABIS;
            if (abis != null && abis.length > 0) {
                for (String abi : abis) {
                    if (abi != null && abi.startsWith("armeabi")) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String readProcCpuInfo() {
        java.io.File cpuInfo = new java.io.File("/proc/cpuinfo");
        if (!cpuInfo.isFile()) return "";
        try (java.io.FileInputStream in = new java.io.FileInputStream(cpuInfo);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
            byte[] buf = new byte[2048];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (out.size() + n > 65536) break;
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), "UTF-8");
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static void recordBootAttemptOrThrow(android.content.Context context, String root)
            throws RuntimeUnavailableException {
        java.io.File file = sentinelFile(context, root);
        long version = currentVersionCode(context);
        if (isDisabledByCrashGuard(context, root)) {
            try {
                org.json.JSONObject disabled = new org.json.JSONObject();
                disabled.put("state", "disabled");
                disabled.put("versionCode", version);
                disabled.put("reason", "native_boot_crash");
                disabled.put("ts", System.currentTimeMillis());
                writeSentinel(file, disabled);
            } catch (Throwable ignored) {
            }
            throw new RuntimeUnavailableException(
                    "检测到本机 CatPaw Node 组件上次启动异常，已自动回退到原生插件引擎");
        }
        try {
            org.json.JSONObject starting = new org.json.JSONObject();
            starting.put("state", "starting");
            starting.put("versionCode", version);
            starting.put("ts", System.currentTimeMillis());
            writeSentinel(file, starting);
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void start(
            android.content.Context context,
            final String script,
            final String root,
            final String ready)
            throws java.io.IOException {
        if (exited || (started && !root.equals(rootPath)))
            throw new java.io.IOException("请重新打开应用以启动 CatPaw");
        if (started) return;
        long pageSize = android.system.Os.sysconf(android.system.OsConstants._SC_PAGESIZE);
        if (pageSize > 4096 && !verifiedPageSize(context, pageSize))
            throw new RuntimeUnavailableException("当前 CatPaw 运行组件尚不支持此设备的 16 KB 内存页，请使用其他片源");
        if (isCurrentProcessArm32() && !checkArm32CpuFeaturesSupported(readProcCpuInfo())) {
            throw new RuntimeUnavailableException("当前设备处理器指令集不兼容 CatPaw Node 组件，已自动改用原生插件引擎");
        }
        recordBootAttemptOrThrow(context, root);
        try {
            System.loadLibrary("node");
            System.loadLibrary("marco_node");
        } catch (UnsatisfiedLinkError error) {
            throw new RuntimeUnavailableException("安装包缺少兼容的 CatPaw 本机运行组件");
        }
        new java.io.File(ready).delete();
        rootPath = root;
        started = true;
        new Thread(
                        null,
                        new Runnable() {
                            public void run() {
                                try {
                                    NodeRuntime.run(script, root, ready);
                                } finally {
                                    synchronized (NodeRuntime.class) {
                                        exited = true;
                                    }
                                }
                            }
                        },
                        "catpaw-node",
                        8 * 1024 * 1024)
                .start();
    }

    /** Only the exact source-built libraries named by the APK's build evidence may opt in. */
    static boolean verifiedPageSize(android.content.Context context, long pageSize) {
        if (pageSize > 16384 || pageSize <= 0) return false;
        try {
            String text;
            try (java.io.InputStream input =
                    context.getAssets().open("catpaw/runtime-capabilities.json")) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[2048];
                for (int n; (n = input.read(buffer)) != -1; ) {
                    if (bytes.size() + n > 16384) return false;
                    bytes.write(buffer, 0, n);
                }
                text = new String(bytes.toByteArray(), "UTF-8");
            }
            org.json.JSONObject manifest = new org.json.JSONObject(text);
            if (manifest.optInt("version") != 1 || manifest.optInt("maxPageSize") != 16384)
                return false;
            org.json.JSONObject abis = manifest.getJSONObject("abis");
            android.content.pm.ApplicationInfo app = context.getApplicationInfo();
            String[] libraries = {"libnode.so", "libmarco_node.so", "libc++_shared.so"};
            for (String abi : android.os.Build.SUPPORTED_ABIS) {
                org.json.JSONObject hashes = abis.optJSONObject(abi);
                if (hashes == null) continue;
                boolean matches = true;
                for (String name : libraries) {
                    String expected = hashes.optString(name);
                    if (!expected.matches("[a-f0-9]{64}")) {
                        matches = false;
                        break;
                    }
                    java.io.File installed = new java.io.File(app.nativeLibraryDir, name);
                    String actual;
                    if (installed.isFile()) {
                        try (java.io.InputStream input = new java.io.FileInputStream(installed)) {
                            actual = digest(input);
                        }
                    } else {
                        try (java.util.zip.ZipFile apk = new java.util.zip.ZipFile(app.sourceDir)) {
                            java.util.zip.ZipEntry entry = apk.getEntry("lib/" + abi + "/" + name);
                            if (entry == null) {
                                matches = false;
                                break;
                            }
                            try (java.io.InputStream input = apk.getInputStream(entry)) {
                                actual = digest(input);
                            }
                        }
                    }
                    if (!expected.equals(actual)) {
                        matches = false;
                        break;
                    }
                }
                if (matches) return true;
            }
        } catch (Exception ignored) {
            // Older builds have no capability evidence and keep the explicit compatibility guard.
        }
        return false;
    }

    private static String digest(java.io.InputStream input) throws Exception {
        java.security.MessageDigest hash = java.security.MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        for (int n; (n = input.read(buffer)) != -1; ) hash.update(buffer, 0, n);
        StringBuilder result = new StringBuilder();
        for (byte value : hash.digest())
            result.append(String.format(java.util.Locale.US, "%02x", value & 255));
        return result.toString();
    }
}
