package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

/** Extracted drive credential purge, CatPaw mirror, and atomic file I/O helpers. */
final class NetdiskCookiePurgeAndCatPawSupport {
    private NetdiskCookiePurgeAndCatPawSupport() {}

    static void purgeDriveCredentialsEverywhere(
            final MainActivity a, final String driveKey, final Runnable onDone) {
        if (a == null || a.isFinishing() || driveKey == null || driveKey.trim().isEmpty()) return;
        final String dk = driveKey.trim().toLowerCase(Locale.ROOT);
        if (a.worker == null) return;
        a.worker.execute(
                () -> {
                    try {
                        Context app = a.getApplicationContext();
                        synchronized (NetdiskCookieSync.SYNC_LOCK) {
                            String outgoing = NetdiskCookieSync.clearDriveFromVault(app, dk);
                            clearMatchingPanCache(dk, outgoing);
                            clearDriveFromCatPawConfig(app.getFilesDir(), dk);
                            List<File> allDirs = new ArrayList<>();
                            for (File d : NetdiskCookieSync.buildPrimaryTvDirs(app)) NetdiskCookieSync.addUniqueDir(allDirs, d);
                            for (File d : NetdiskCookieSync.buildSecondaryWriteDirs(app)) NetdiskCookieSync.addUniqueDir(allDirs, d);
                            for (File d : NetdiskCookieSync.buildHarvestDirs(app)) NetdiskCookieSync.addUniqueDir(allDirs, d);

                            String[] exact = NetdiskCookieSync.exactFilesForDrive(dk);
                            String[] targets = NetdiskCookieSync.writeTargetsForDrive(dk);
                            String pgName = NetdiskCookieSync.allPgCacheFileForDrive(dk);
                            Map<String, String> removing =
                                    java.util.Collections.singletonMap(dk, "");

                            for (File dir : allDirs) {
                                if (dir == null || !dir.isDirectory()) continue;
                                for (String n : exact) {
                                    deleteFileQuietly(new File(dir, n));
                                }
                                for (String n : targets) {
                                    deleteFileQuietly(new File(dir, n));
                                }
                                if (pgName != null) {
                                    deleteFileQuietly(new File(dir, pgName));
                                }
                                for (String jName : NetdiskCookieSync.UNIFIED_JSON_NAMES) {
                                    NetdiskCookieSync.mergeVaultIntoJsonFile(new File(dir, jName), removing, false);
                                }
                            }

                            clearDriveKeysFromSpiderPrefs(app, dk);
                            clearDriveKeysFromScriptPrefs(app, a.config, dk);
                        }
                        SourceController.evictIdleVodEnginesForCookieSync(a);
                        a.ui.post(
                                () -> {
                                    if (a.isFinishing()) return;
                                    boolean replaced = NetdiskCookieSync.hasVaultCredential(a, dk);
                                    AccountPanel.markDriveLoggedIn(a, dk, replaced);
                                    a.toast(replaced ? "已清除旧登录，已保留新保存的账号" : "已清除该网盘登录凭据");
                                    if (onDone != null) onDone.run();
                                });
                    } catch (Exception err) {
                        AppLog.w("NetdiskCookieSync", "Purge drive credential failed: " + dk, err);
                    }
                });
    }

    private static void clearMatchingPanCache(String drive, String outgoing) {
        if (outgoing == null || outgoing.isEmpty()) return;
        String name;
        switch (drive) {
            case "quark":
            case "uc":
            case "baidu":
                name = drive;
                break;
            case "189":
                name = "tianyi";
                break;
            case "123":
                name = "p123";
                break;
            case "thunder":
                name = "xunlei";
                break;
            default:
                return;
        }
        File file =
                new File(new File(Environment.getExternalStorageDirectory(), "DuoDuo"), "." + name);
        try {
            JSONObject record = new JSONObject(readTextFile(file, 64 * 1024));
            JSONObject user = "189".equals(drive) ? record : record.getJSONObject("user");
            if (outgoing.equals(user.optString("cookie"))) deleteFileQuietly(file);
            else if (outgoing.startsWith("{")) {
                JSONObject login = new JSONObject(outgoing);
                if (!user.optString("username").isEmpty()
                        && user.optString("username").equals(login.optString("username"))
                        && !user.optString("password").isEmpty()
                        && user.optString("password").equals(login.optString("password"))) {
                    deleteFileQuietly(file);
                }
            } else if ("baidu".equals(drive) && user.optJSONObject("cookies") != null) {
                String bduss = user.getJSONObject("cookies").optString("BDUSS");
                if (!bduss.isEmpty()) {
                    for (String part : outgoing.split(";")) {
                        if (part.trim().equals("BDUSS=" + bduss)) {
                            deleteFileQuietly(file);
                            break;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Other plugin versions may own a different account record at this path.
        }
    }

     static void deleteFileQuietly(File f) {
        if (f == null || !f.isFile()) return;
        try {
            f.delete();
        } catch (RuntimeException ignored) {
        }
    }

    private static void clearDriveKeysFromSpiderPrefs(Context ctx, String driveKey) {
        for (File xf : NetdiskCookieSync.listSpiderPrefXmlFiles(ctx)) {
            String name = xf.getName();
            if (!name.endsWith(".xml") || NetdiskCookieSync.isExcludedAppPrefName(name)) continue;
            String prefName = name.substring(0, name.length() - 4);
            try {
                SharedPreferences sp = ctx.getSharedPreferences(prefName, Context.MODE_PRIVATE);
                Map<String, ?> all = sp.getAll();
                if (all == null || all.isEmpty()) continue;
                SharedPreferences.Editor ed = sp.edit();
                boolean dirty = false;
                for (Map.Entry<String, ?> kv : all.entrySet()) {
                    if (!(kv.getValue() instanceof String)) continue;
                    String k = kv.getKey();
                    if (driveKey.equals(NetdiskCookieSync.driveForJsonOrPrefKey(k)) && NetdiskCookieSync.isCredentialLikeKey(k)) {
                        ed.remove(k);
                        dirty = true;
                    }
                }
                if (dirty) ed.apply();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private static void clearDriveKeysFromScriptPrefs(
            Context ctx, Cms.Config config, String drive) {
        if (config == null) return;
        Map<String, String> removal = java.util.Collections.singletonMap(drive, "");
        for (Cms.Site site : config.sites) {
            if (site == null || site.key == null || site.key.isEmpty() || !JsEngine.eligible(site))
                continue;
            String digest = sha256(site.key);
            NetdiskCookieSync.updateScriptStorage(
                    ctx.getSharedPreferences("js-source-" + digest, Context.MODE_PRIVATE),
                    '\n',
                    removal,
                    false);
            NetdiskCookieSync.updateScriptStorage(
                    ctx.getSharedPreferences(
                            "wvjs-source-" + digest.substring(0, 16), Context.MODE_PRIVATE),
                    ':',
                    removal,
                    false);
        }
    }

     static boolean ensureWritableDirectory(File dir) {
        try {
            if (!dir.exists() && !dir.mkdirs()) return false;
            return dir.isDirectory() && dir.canWrite();
        } catch (RuntimeException ignored) {
            return false;
        }
    }

     static boolean writeTextIfChanged(File file, String content) {
        if (file == null || content == null) return false;
        try {
            if (file.isFile() && file.length() > 0 && file.length() < 512 * 1024) {
                String existing = readTextFile(file, 512 * 1024);
                if (content.equals(existing) || content.trim().equals(existing.trim())) {
                    return false;
                }
            }
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            byte[] payload = content.getBytes(StandardCharsets.UTF_8);
            File tmp = new File(parent != null ? parent : file.getParentFile(), file.getName() + ".tmp");
            boolean renamed = false;
            try (FileOutputStream out = new FileOutputStream(tmp, false)) {
                out.write(payload);
                out.flush();
                renamed = tmp.renameTo(file);
            } catch (IOException | RuntimeException ignored) {
                deleteFileQuietly(tmp);
            }
            if (!renamed) {
                deleteFileQuietly(tmp);
                try (FileOutputStream out = new FileOutputStream(file, false)) {
                    out.write(payload);
                    out.flush();
                }
            }
            return true;
        } catch (IOException | RuntimeException ignored) {
            return false;
        }
    }


    static boolean mirrorToCatPawConfig(File filesDir, Map<String, String> vault) {
        if (filesDir == null || vault == null || vault.isEmpty()) return false;
        try {
            File catpawDir = new File(filesDir, "catpaw");
            if (!catpawDir.isDirectory() && !catpawDir.mkdirs()) return false;
            File cfgFile = new File(catpawDir, "wexfnwconfig.json");
            JSONObject root = new JSONObject();
            if (cfgFile.isFile()) {
                try {
                    String existing = readTextFile(cfgFile, 256 * 1024);
                    if (existing != null && !existing.trim().isEmpty()) {
                        root = new JSONObject(existing);
                    }
                } catch (Exception ignored) {
                    root = new JSONObject();
                }
            }
            JSONObject pan = root.optJSONObject("pan");
            if (pan == null) {
                pan = new JSONObject();
                root.put("pan", pan);
            }
            boolean changed = false;
            for (Map.Entry<String, String> entry : vault.entrySet()) {
                String dk = entry.getKey();
                String val = entry.getValue();
                if (dk == null || val == null || val.trim().isEmpty()) continue;
                String clean = val.trim();
                JSONObject driveObj = pan.optJSONObject(dk);
                if (driveObj == null) {
                    driveObj = new JSONObject();
                    pan.put(dk, driveObj);
                }
                if (!clean.equals(driveObj.optString("cookie", ""))) {
                    driveObj.put("cookie", clean);
                    changed = true;
                }
                if ("quark".equals(dk)) {
                    root.put("quarkCookie", clean);
                    root.put("quark_cookie", clean);
                } else if ("uc".equals(dk)) {
                    root.put("ucCookie", clean);
                    root.put("uc_cookie", clean);
                } else if ("uc_tv".equals(dk)) {
                    root.put("ucTvToken", clean);
                    root.put("uc_tv_token", clean);
                } else if ("baidu".equals(dk)) {
                    root.put("baiduCookie", clean);
                    root.put("baidu_cookie", clean);
                } else if ("ali".equals(dk)) {
                    root.put("aliToken", clean);
                    root.put("ali_token", clean);
                }
            }
            if (!changed && cfgFile.isFile()) return false;
            return writeTextIfChanged(cfgFile, root.toString(2));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static void clearDriveFromCatPawConfig(File filesDir, String driveKey) {
        if (filesDir == null || driveKey == null || driveKey.trim().isEmpty()) return;
        try {
            File cfgFile = new File(new File(filesDir, "catpaw"), "wexfnwconfig.json");
            if (!cfgFile.isFile()) return;
            String existing = readTextFile(cfgFile, 256 * 1024);
            if (existing == null || existing.trim().isEmpty()) return;
            JSONObject root = new JSONObject(existing);
            String dk = driveKey.trim().toLowerCase(Locale.ROOT);
            JSONObject pan = root.optJSONObject("pan");
            if (pan != null) {
                pan.remove(dk);
            }
            if ("quark".equals(dk)) {
                root.remove("quarkCookie");
                root.remove("quark_cookie");
            } else if ("uc".equals(dk)) {
                root.remove("ucCookie");
                root.remove("uc_cookie");
            } else if ("uc_tv".equals(dk)) {
                root.remove("ucTvToken");
                root.remove("uc_tv_token");
            } else if ("baidu".equals(dk)) {
                root.remove("baiduCookie");
                root.remove("baidu_cookie");
            } else if ("ali".equals(dk)) {
                root.remove("aliToken");
                root.remove("ali_token");
            }
            writeTextIfChanged(cfgFile, root.toString(2));
        } catch (Exception ignored) {
        }
    }

     static String readTextFile(File file, int maxBytes) {
        try (FileInputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int remaining = maxBytes;
            while (remaining > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, remaining));
                if (n < 0) break;
                baos.write(buf, 0, n);
                remaining -= n;
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException ignored) {
            return "";
        }
    }

     static String sha256(String value) {
        try {
            byte[] bytes =
                    MessageDigest.getInstance("SHA-256")
                            .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder s = new StringBuilder();
            for (byte b : bytes) s.append(String.format(Locale.ROOT, "%02x", b & 255));
            return s.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
