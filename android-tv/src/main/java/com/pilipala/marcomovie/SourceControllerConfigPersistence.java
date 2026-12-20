package com.pilipala.marcomovie;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/** Extracted subscription config merge, atomic save, rollback, and ConfigLibrary persistence. */
final class SourceControllerConfigPersistence {
    private SourceControllerConfigPersistence() {}

    static void mergeOrSaveConfig(MainActivity a, Cms.Config incoming, String origin, boolean merge)
            throws Exception {
        String resolvedOrigin = origin != null ? origin.trim() : "";
        if (resolvedOrigin.isEmpty() && incoming != null && incoming.origin != null) {
            resolvedOrigin = incoming.origin.trim();
        }
        if (resolvedOrigin.isEmpty()
                && incoming != null
                && !incoming.sites.isEmpty()
                && incoming.sites.get(0) != null
                && incoming.sites.get(0).api != null) {
            resolvedOrigin = incoming.sites.get(0).api.trim();
        }
        if (!a.privateMode
                && a.multiSourceStore != null
                && a.configStore != null) {
            ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
            if (!a.multiSourceStore.readState().initialized
                    && a.config != null
                    && a.config.raw != null
                    && !a.config.raw.trim().isEmpty()) {
                a.multiSourceStore.ensureMigrated(
                        library,
                        a.config.raw,
                        a.configOrigin,
                        a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "");
            }
            if (a.multiSourceStore.readState().initialized) {
                saveConfig(a, incoming, resolvedOrigin, merge);
                return;
            }
        }
        if (!merge || a.config == null || a.config.sites.isEmpty()) {
            saveConfig(a, incoming, resolvedOrigin, merge);
            return;
        }
        org.json.JSONObject baseJson;
        try {
            baseJson = new org.json.JSONObject(Cms.withoutComments(a.config.raw));
        } catch (Exception ignored) {
            saveConfig(a, incoming, resolvedOrigin, merge);
            return;
        }
        org.json.JSONArray sitesArr = baseJson.optJSONArray("sites");
        if (sitesArr == null) {
            sitesArr = new org.json.JSONArray();
            baseJson.put("sites", sitesArr);
        }
        for (Cms.Site ns : incoming.sites) {
            for (int i = sitesArr.length() - 1; i >= 0; i--) {
                org.json.JSONObject existing = sitesArr.optJSONObject(i);
                if (existing != null
                        && (ns.key.equals(existing.optString("key"))
                                || ns.api.equals(existing.optString("api")))) {
                    sitesArr.remove(i);
                }
            }
            org.json.JSONObject sObj =
                    new org.json.JSONObject()
                            .put("key", ns.key)
                            .put("name", ns.name)
                            .put("type", ns.type)
                            .put("api", ns.api)
                            .put("searchable", ns.searchable ? 1 : 0);
            if (ns.jar != null && !ns.jar.isEmpty()) sObj.put("jar", ns.jar);
            if (ns.ext != null) sObj.put("ext", ns.ext);
            sitesArr.put(sObj);
        }
        String mergedRaw = baseJson.toString(2);
        Cms.Config merged = Cms.parseConfig(mergedRaw, a.configOrigin);
        if (!incoming.sites.isEmpty()) {
            a.prefs.edit().putString(Prefs.SELECTED_SITE, incoming.sites.get(0).key).apply();
        }
        saveConfig(a, merged, a.configOrigin, false);
    }

    static ConfigStore.PointerStore pointerStoreFor(final MainActivity a) {
        return new ConfigStore.PointerStore() {
            @Override
            public ConfigStore.PointerSnapshot readCurrentPointers() {
                String curOrigin =
                        a.prefs.contains(Prefs.ORIGIN)
                                ? a.prefs.getString(Prefs.ORIGIN, null)
                                : null;
                String curSelected =
                        a.prefs.contains(Prefs.SELECTED_SITE)
                                ? a.prefs.getString(Prefs.SELECTED_SITE, null)
                                : null;
                return new ConfigStore.PointerSnapshot(
                        curOrigin, curSelected, new SourceController.SavedState(a.config, a.configOrigin));
            }

            @Override
            public void applyPointers(ConfigStore.PointerSnapshot snapshot) {
                if (snapshot == null || a.prefs == null) return;
                android.content.SharedPreferences.Editor editor = a.prefs.edit();
                if (snapshot.origin != null) {
                    editor.putString(Prefs.ORIGIN, snapshot.origin);
                } else {
                    editor.remove(Prefs.ORIGIN);
                }
                if (snapshot.selectedSite != null) {
                    editor.putString(Prefs.SELECTED_SITE, snapshot.selectedSite);
                } else {
                    editor.remove(Prefs.SELECTED_SITE);
                }
                editor.apply();
            }
        };
    }

    static void saveConfig(MainActivity a, Cms.Config c, String origin) throws Exception {
        saveConfig(a, c, origin, true);
    }

    static void saveConfig(MainActivity a, Cms.Config c, String origin, boolean appendToExisting)
            throws Exception {
        if (!c.warehouse.isEmpty()) origin = c.warehouse;
        else if (!c.origin.isEmpty()) origin = c.origin;
        if (origin == null) origin = "";
        ConfigLibrary library = new ConfigLibrary(a.configStore.directory);
        String selected = a.prefs.getString(Prefs.SELECTED_SITE, "");
        boolean isLocalFile = ConfigLibrary.isLocalFileOrigin(origin);
        boolean incomingIsEffectiveRuntime =
                TvMultiSourceStore.isEffectiveRuntimeConfig(c, origin)
                        || SubscriptionManager.isMergedOrigin(origin);
        if (a.isTvDevice() || !isLocalFile) {
            try {
                if (!a.privateMode
                        && a.multiSourceStore != null
                        && !incomingIsEffectiveRuntime
                        && !a.multiSourceStore.readState().initialized) {
                    String prevRaw = a.config != null && a.config.raw != null ? a.config.raw : "";
                    String prevOrigin = a.configOrigin == null ? "" : a.configOrigin;
                    a.multiSourceStore.ensureMigrated(library, prevRaw, prevOrigin, selected);
                }
                rememberConfig(a, library);
                if (!incomingIsEffectiveRuntime) {
                    if (c.raw == null
                            || Cms.utf8ByteLength(c.raw) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
                        throw new IOException("订阅正文超过 16 MB 限制，原片库已保留");
                    }
                    String id = ConfigLibrary.identity(origin, c.raw);
                    String previousId =
                            a.config == null
                                    ? ""
                                    : ConfigLibrary.identity(a.configOrigin, a.config.raw);
                    if (!id.equals(previousId)) {
                        selected = "";
                        for (ConfigLibrary.Entry entry : library.entries()) {
                            if (id.equals(entry.id)) selected = entry.selected;
                        }
                    }
                    if (!a.privateMode
                            && a.multiSourceStore != null
                            && a.multiSourceStore.readState().initialized) {
                        // Validate byte limit, stage candidate content, read back & verify BEFORE
                        // committing index or disabling previous subscriptions on replace.
                        a.multiSourceStore.importSubscriptionAtomic(
                                library,
                                c.raw,
                                origin,
                                configName(c),
                                appendToExisting,
                                !appendToExisting || isLocalFile,
                                System.currentTimeMillis());
                        TvMultiSourceStore.EffectiveBuild rebuilt =
                                a.multiSourceStore.buildEffectiveConfig(
                                        library,
                                        a.prefs.getString(Prefs.PREFERRED_SITE, ""),
                                        (cfg, st) -> SourceController.available(a, cfg, st));
                        if (rebuilt != null && !rebuilt.stale && rebuilt.config != null) {
                            c = rebuilt.config;
                            origin = rebuilt.effectiveOrigin;
                            if (!rebuilt.resolvedCurrentSiteKey.isEmpty()) {
                                selected = rebuilt.resolvedCurrentSiteKey;
                            }
                            incomingIsEffectiveRuntime = true;
                        }
                    } else {
                        library.remember(c.raw, origin, configName(c), selected);
                    }
                }
            } catch (Exception e) {
                if (a.isTvDevice()) throw e;
            }
        }
        final String rawConfig = c.raw;
        final String targetOrigin = origin;
        SourcePicker.applyEdits(a, c, targetOrigin);
        String currentKey = selected;
        boolean hasSelected = false;
        Cms.Site firstAvailable = null;
        for (Cms.Site s : c.sites) {
            if (SourceController.available(a, c, s)) {
                if (firstAvailable == null) firstAvailable = s;
                if (s.key.equals(currentKey)) hasSelected = true;
            }
        }
        final String nextSelectedSite =
                !hasSelected && firstAvailable != null
                        ? firstAvailable.key
                        : (hasSelected ? currentKey : null);
        final ConfigStore store = a.configStore;
        final ConfigStore.PointerStore pointerStore = pointerStoreFor(a);
        final ConfigStore.PointerSnapshot nextPointers =
                new ConfigStore.PointerSnapshot(
                        targetOrigin, nextSelectedSite, new SourceController.SavedState(c, targetOrigin));
        if (store != null) {
            store.saveAsync(
                    rawConfig,
                    nextPointers,
                    pointerStore,
                    (seq, error, rolledBackTo) ->
                            a.ui.post(
                                    () -> {
                                        if (store.latestWriteSeq() != seq
                                                || a.isFinishing()
                                                || a.isDestroyed()) {
                                            return;
                                        }
                                        if (rolledBackTo != null
                                                && rolledBackTo.stateTag instanceof SourceController.SavedState) {
                                            SourceController.SavedState prev = (SourceController.SavedState) rolledBackTo.stateTag;
                                            a.closeEngines();
                                            a.config = prev.config;
                                            a.configOrigin =
                                                    prev.configOrigin == null
                                                            ? ""
                                                            : prev.configOrigin;
                                            if (a.current != null && a.player == null) {
                                                a.refresh();
                                            }
                                        }
                                        a.notice("配置保存失败，已回滚至原配置：" + a.message(error));
                                    }));
        } else {
            pointerStore.applyPointers(nextPointers);
        }
        a.closeEngines();
        a.config = c;
        a.configOrigin = targetOrigin;
        if (!isLocalFile && !incomingIsEffectiveRuntime) {
            CloudSyncDialog.onSubscriptionSaved(a, targetOrigin, c.raw);
        }
        a.back.clear();
        a.current = new MainActivity.Screen(a::home);
        a.current.render.run();
        a.restore(a.current);
        a.toast("已导入 " + c.sites.size() + " 个来源");
    }

    static String configName(Cms.Config config) {
        if (config == null || config.sites.isEmpty()) return "我的订阅";
        List<SubscriptionManager.MultiSourceMeta> multi =
                SubscriptionManager.readMultiSourceMeta(config.raw);
        if (multi.size() >= 2) {
            List<String> names = new ArrayList<String>(multi.size());
            for (SubscriptionManager.MultiSourceMeta m : multi) {
                if (!m.name.isEmpty()) names.add(m.name);
            }
            return SubscriptionManager.mergedSubscriptionName(names)
                    + " · "
                    + config.sites.size()
                    + " 个片源";
        }
        return config.sites.get(0).name
                + (config.sites.size() > 1 ? " · " + config.sites.size() + " 个片源" : "");
    }

    static void rememberConfig(MainActivity a, ConfigLibrary library) throws Exception {
        if (a == null
                || a.config == null
                || a.config.raw == null
                || a.config.raw.isEmpty()
                || library == null) {
            return;
        }
        // Never write a filtered/merged TV runtime effective config back into ConfigLibrary:
        // raw subscription content is owned per subscription and only updated on import/refresh.
        if (TvMultiSourceStore.isEffectiveRuntimeConfig(a.config, a.configOrigin)
                || SubscriptionManager.isMergedOrigin(a.configOrigin)) {
            return;
        }
        library.remember(
                a.config.raw,
                a.configOrigin,
                configName(a.config),
                a.prefs != null ? a.prefs.getString(Prefs.SELECTED_SITE, "") : "");
    }
}
