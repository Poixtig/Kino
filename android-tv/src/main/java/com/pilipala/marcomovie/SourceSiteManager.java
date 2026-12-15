package com.pilipala.marcomovie;

import android.graphics.Color;
import android.view.*;
import android.widget.*;

import static com.pilipala.marcomovie.SourcePicker.DEFAULT_GROUP;
import static com.pilipala.marcomovie.SourcePicker.invalidatePickerCache;
import static com.pilipala.marcomovie.SourcePicker.refreshVisibleShellInPlace;
import static com.pilipala.marcomovie.SourcePicker.show;

/**
 * Modular site override, grouping, batch edit/delete/restore, and programmatic CRUD manager
 * extracted from {@link SourcePicker} (Phase G3).
 */
final class SourceSiteManager {

    private SourceSiteManager() {}

    private static final String GLOBAL_REMOVED_KEY = "source-picker:global-removed";

    private static String profile(String origin) {
        return "source-picker:" + (origin == null ? "" : origin);
    }

    static java.util.LinkedHashMap<String, String> loadGlobalRemoved(MainActivity a) {
        java.util.LinkedHashMap<String, String> out = new java.util.LinkedHashMap<>();
        if (a == null || a.prefs == null) return out;
        String raw = a.prefs.getString(GLOBAL_REMOVED_KEY, "");
        if (raw == null || raw.trim().isEmpty()) return out;
        try {
            org.json.JSONObject obj = new org.json.JSONObject(raw);
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String id = it.next();
                if (id == null || id.trim().isEmpty()) continue;
                String name = obj.optString(id, "").trim();
                out.put(id.trim(), name.isEmpty() ? id.trim() : name);
            }
        } catch (org.json.JSONException ignored) {
        }
        return out;
    }

    private static void saveGlobalRemoved(MainActivity a, java.util.Map<String, String> map) {
        if (a == null || a.prefs == null) return;
        org.json.JSONObject obj = new org.json.JSONObject();
        if (map != null) {
            for (java.util.Map.Entry<String, String> e : map.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty()) continue;
                try {
                    String title = e.getValue() == null || e.getValue().trim().isEmpty()
                            ? e.getKey().trim()
                            : e.getValue().trim();
                    obj.put(e.getKey().trim(), title);
                } catch (org.json.JSONException ignored) {
                }
            }
        }
        a.prefs.edit().putString(GLOBAL_REMOVED_KEY, obj.toString()).apply();
    }

    private static void recordRemovedSites(MainActivity a, java.util.Collection<Cms.Site> sites) {
        if (a == null || a.prefs == null || sites == null || sites.isEmpty()) return;
        java.util.LinkedHashMap<String, String> global = loadGlobalRemoved(a);
        boolean changed = false;
        for (Cms.Site s : sites) {
            if (s == null) continue;
            String id = s.siteId();
            if (id == null || id.trim().isEmpty()) continue;
            String title = (s.name != null && !s.name.trim().isEmpty()) ? s.name.trim() : id;
            String prev = global.put(id.trim(), title);
            if (!title.equals(prev)) changed = true;
        }
        if (changed) saveGlobalRemoved(a, global);
    }

    private static java.util.LinkedHashMap<String, String> mergedRemovedMap(
            MainActivity a, Cms.Config config) {
        java.util.LinkedHashMap<String, String> merged = loadGlobalRemoved(a);
        java.util.Map<String, String> nameById = new java.util.LinkedHashMap<>();
        if (config != null && config.raw != null && !config.raw.isEmpty()) {
            try {
                String origin = !config.origin.isEmpty() ? config.origin : (a != null ? a.configOrigin : "");
                Cms.Config rawParsed = Cms.parseConfig(config.raw, origin);
                for (Cms.Site s : rawParsed.sites) {
                    if (s != null && s.name != null && !s.name.trim().isEmpty()) {
                        nameById.put(s.siteId(), s.name.trim());
                    }
                }
            } catch (Exception ignored) {
            }
        }
        if (a != null && config != null) {
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONArray arr = saved.optJSONArray("removed");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String id = arr.optString(i, "").trim();
                    if (id.isEmpty()) continue;
                    if (!merged.containsKey(id)) {
                        merged.put(id, nameById.containsKey(id) ? nameById.get(id) : id);
                    }
                }
            }
        }
        for (java.util.Map.Entry<String, String> e : merged.entrySet()) {
            String id = e.getKey();
            if ((e.getValue() == null || e.getValue().equals(id)) && nameById.containsKey(id)) {
                e.setValue(nameById.get(id));
            }
        }
        return merged;
    }

    private static int clearRemovedSite(MainActivity a, Cms.Config config, String siteIdOrNullForAll) {
        if (a == null || a.prefs == null) return 0;
        java.util.LinkedHashMap<String, String> global = loadGlobalRemoved(a);
        org.json.JSONObject saved = config != null ? loadSavedProfile(a, config) : new org.json.JSONObject();
        org.json.JSONArray profileRemoved = saved.optJSONArray("removed");
        int restored = 0;
        if (siteIdOrNullForAll == null || siteIdOrNullForAll.trim().isEmpty()) {
            java.util.Set<String> allIds = new java.util.LinkedHashSet<>(global.keySet());
            if (profileRemoved != null) {
                for (int i = 0; i < profileRemoved.length(); i++) {
                    String id = profileRemoved.optString(i, "").trim();
                    if (!id.isEmpty()) allIds.add(id);
                }
            }
            restored = allIds.size();
            global.clear();
            saveGlobalRemoved(a, global);
            if (config != null) {
                saved.remove("removed");
                a.prefs.edit().putString(activeProfileKey(a, config), saved.toString()).apply();
            }
            return restored;
        }
        String target = siteIdOrNullForAll.trim();
        if (global.remove(target) != null) {
            restored++;
            saveGlobalRemoved(a, global);
        }
        if (config != null && profileRemoved != null) {
            org.json.JSONArray next = new org.json.JSONArray();
            boolean profileMatched = false;
            for (int i = 0; i < profileRemoved.length(); i++) {
                String id = profileRemoved.optString(i, "").trim();
                if (id.isEmpty()) continue;
                if (id.equals(target)) profileMatched = true;
                else next.put(id);
            }
            if (profileMatched) {
                if (restored == 0) restored = 1;
                try {
                    saved.put("removed", next);
                    a.prefs.edit().putString(activeProfileKey(a, config), saved.toString()).apply();
                } catch (org.json.JSONException ignored) {
                }
            }
        }
        return restored;
    }

    static String siteGroup(Cms.Site site) {
        if (site == null || site.group == null || site.group.trim().isEmpty()) {
            return DEFAULT_GROUP;
        }
        return site.group.trim();
    }

    static void applySiteOverride(Cms.Site site, org.json.JSONObject ov) {
        if (site == null || ov == null) return;
        if (ov.has("name")) {
            String n = ov.optString("name", "").trim();
            if (!n.isEmpty()) site.name = n;
        }
        if (ov.has("group")) {
            String g = ov.optString("group", "").trim();
            if (!g.isEmpty()) site.group = g;
        }
        if (ov.has("api")) {
            String nextApi = ov.optString("api", "").trim();
            if (!nextApi.isEmpty()) {
                site.api = nextApi;
                String lower = nextApi.toLowerCase(java.util.Locale.ROOT);
                if ((lower.startsWith("http://") || lower.startsWith("https://"))
                        && !lower.endsWith(".js")
                        && !lower.endsWith(".mjs")
                        && !lower.endsWith(".py")
                        && !lower.endsWith(".jar")
                        && site.type != 0
                        && site.type != 1
                        && site.type != 4) {
                    site.type = lower.contains("xml") ? 0 : 1;
                }
            }
        }
        if (ov.has("playUrl")) {
            site.playUrl = ov.optString("playUrl", "").trim();
            site.requiresParser = !site.playUrl.isEmpty();
        }
        if (ov.has("ext")) {
            String extStr = ov.optString("ext", "");
            String trimmed = extStr.trim();
            if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
                try {
                    site.ext = new org.json.JSONObject(trimmed);
                } catch (org.json.JSONException ignored) {
                    site.ext = extStr;
                }
            } else {
                site.ext = extStr;
            }
            site.extTooLarge = extStr.length() > Cms.Site.MAX_EXT_SIZE;
        }
        if (ov.has("searchable")) {
            site.searchable = ov.optBoolean("searchable", site.searchable);
        }
    }

    static void applyEditsToConfig(Cms.Config config, org.json.JSONObject saved) {
        applyEditsToConfig(config, saved, null);
    }

    static void applyEditsToConfig(
            Cms.Config config,
            org.json.JSONObject saved,
            java.util.Set<String> globalRemovedIds) {
        if (config == null || config.sites == null) return;
        org.json.JSONArray removed = saved != null ? saved.optJSONArray("removed") : null;
        org.json.JSONArray order = saved != null ? saved.optJSONArray("order") : null;
        org.json.JSONObject overrides = saved != null ? saved.optJSONObject("overrides") : null;
        java.util.Set<String> allRemoved = new java.util.LinkedHashSet<>();
        if (removed != null) {
            for (int i = 0; i < removed.length(); i++) {
                String id = removed.optString(i, "").trim();
                if (!id.isEmpty()) allRemoved.add(id);
            }
        }
        if (globalRemovedIds != null) {
            for (String id : globalRemovedIds) {
                if (id != null && !id.trim().isEmpty()) allRemoved.add(id.trim());
            }
        }
        java.util.Map<String, Cms.Site> byKey = new java.util.LinkedHashMap<>();
        for (Cms.Site site : config.sites) {
            String id = site.siteId();
            if (allRemoved.contains(id)
                    || (site.key != null && !site.key.isEmpty() && allRemoved.contains(site.key))) {
                continue;
            }
            if (overrides != null) {
                org.json.JSONObject ov = overrides.optJSONObject(id);
                if (ov == null && !id.equals(site.key)) ov = overrides.optJSONObject(site.key);
                if (ov != null) applySiteOverride(site, ov);
            }
            byKey.put(id, site);
        }
        config.sites.clear();
        if (order != null) {
            for (int i = 0; i < order.length(); i++) {
                Cms.Site site = byKey.remove(order.optString(i));
                if (site != null) config.sites.add(site);
            }
        }
        config.sites.addAll(byKey.values());
    }

    static void applyEdits(MainActivity a, Cms.Config config, String origin) {
        String legacyProfile = profile(origin);
        if (!config.origin.isEmpty()) origin = config.origin;
        String currentProfile = profile(origin);
        if (!currentProfile.equals(legacyProfile)
                && !a.prefs.contains(currentProfile)
                && a.prefs.contains(legacyProfile)) {
            String old = a.prefs.getString(legacyProfile, "{}");
            a.prefs.edit().putString(currentProfile, old).remove(legacyProfile).apply();
        }
        org.json.JSONObject saved = new org.json.JSONObject();
        try {
            saved = new org.json.JSONObject(a.prefs.getString(currentProfile, "{}"));
        } catch (org.json.JSONException ignored) {
        }
        java.util.LinkedHashMap<String, String> globalRemoved = loadGlobalRemoved(a);
        org.json.JSONArray profileRemoved = saved.optJSONArray("removed");
        if (profileRemoved != null && profileRemoved.length() > 0) {
            boolean migrated = false;
            java.util.Map<String, String> nameById = new java.util.LinkedHashMap<>();
            for (Cms.Site s : config.sites) {
                if (s != null && s.name != null && !s.name.trim().isEmpty()) {
                    nameById.put(s.siteId(), s.name.trim());
                }
            }
            for (int i = 0; i < profileRemoved.length(); i++) {
                String id = profileRemoved.optString(i, "").trim();
                if (!id.isEmpty() && !globalRemoved.containsKey(id)) {
                    globalRemoved.put(id, nameById.containsKey(id) ? nameById.get(id) : id);
                    migrated = true;
                }
            }
            if (migrated) saveGlobalRemoved(a, globalRemoved);
        }
        applyEditsToConfig(config, saved, globalRemoved.keySet());
    }

    private static String activeProfileKey(MainActivity a, Cms.Config config) {
        String origin =
                (config != null && !config.origin.isEmpty()) ? config.origin : a.configOrigin;
        return profile(origin);
    }

    private static org.json.JSONObject loadSavedProfile(MainActivity a, Cms.Config config) {
        try {
            return new org.json.JSONObject(a.prefs.getString(activeProfileKey(a, config), "{}"));
        } catch (org.json.JSONException ignored) {
            return new org.json.JSONObject();
        }
    }

    private static boolean hasSiteOverride(MainActivity a, Cms.Config config, Cms.Site site) {
        org.json.JSONObject overrides = loadSavedProfile(a, config).optJSONObject("overrides");
        return overrides != null && (overrides.has(site.siteId()) || overrides.has(site.key));
    }

    private static java.util.List<String> collectGroups(Cms.Config config, boolean includePresets) {
        java.util.List<String> groups = new java.util.ArrayList<>();
        groups.add(DEFAULT_GROUP);
        if (config != null) {
            for (Cms.Site s : config.sites) {
                String g = siteGroup(s);
                if (!groups.contains(g)) groups.add(g);
            }
        }
        if (includePresets) {
            for (String preset : new String[] {"常用秒播", "4K网盘", "备用线路"}) {
                if (!groups.contains(preset)) groups.add(preset);
            }
        }
        return groups;
    }

    private static void reloadAndReopen(MainActivity a, Cms.Config config, String reopenGroup) {
        String origin =
                (config != null && !config.origin.isEmpty()) ? config.origin : a.configOrigin;
        if (config != null && config.raw != null && !config.raw.isEmpty()) {
            try {
                Cms.Config fresh = Cms.parseConfig(config.raw, origin);
                applyEdits(a, fresh, origin);
                a.closeEngines();
                a.config = fresh;
                ensureValidSelectedSite(a, fresh);
                a.back.clear();
                a.open(new MainActivity.Screen(a::home), false);
                if (reopenGroup != null) show(a, reopenGroup);
                return;
            } catch (Exception ignored) {
            }
        }
        a.closeEngines();
        if (a.config != null) ensureValidSelectedSite(a, a.config);
        a.back.clear();
        a.open(new MainActivity.Screen(a::home), false);
        if (reopenGroup != null) show(a, reopenGroup);
    }

    private static void ensureValidSelectedSite(MainActivity a, Cms.Config cfg) {
        String sel = a.prefs.getString(Prefs.SELECTED_SITE, "");
        for (Cms.Site s : cfg.sites) {
            if (s.key.equals(sel) && a.available(s)) return;
        }
        android.content.SharedPreferences.Editor ed = a.prefs.edit().remove(Prefs.SELECTED_SITE);
        for (Cms.Site s : cfg.sites) {
            if (a.available(s)) {
                ed.putString(Prefs.SELECTED_SITE, s.key);
                break;
            }
        }
        ed.apply();
    }

    static void manage(MainActivity a) {
        manage(a, null);
    }

    /**
     * Opens the line management dialog while preserving scroll & focus on {@code focusSiteKey}
     * (so moving, editing, or changing groups never jumps back to index 0).
     */
    static void manage(MainActivity a, String focusSiteKey) {
        manage(a, focusSiteKey, null);
    }

    static void manage(MainActivity a, String focusSiteKey, String filterGroup) {
        Cms.Config config = a.config;
        if (config == null) {
            a.notice("暂无可管理的线路");
            return;
        }
        final int removedCount = mergedRemovedMap(a, config).size();
        if (config.sites.isEmpty() && removedCount == 0) {
            a.notice("暂无可管理的线路");
            return;
        }
        final String activeGroup =
                (filterGroup == null || filterGroup.trim().isEmpty() || "全部".equals(filterGroup.trim()))
                        ? null
                        : filterGroup.trim();

        final AppDialog[] dialogHolder = {null};
        final ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        final LinearLayout listBox = a.vertical();
        listBox.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(12));
        scroll.addView(listBox, new FrameLayout.LayoutParams(-1, -2));

        if (config.sites.size() >= 2) {
            addManageRow(
                    a,
                    listBox,
                    "▸ 遥控器连续调序模式（↑ / ↓ 移动，← 置顶 / → 置底）",
                    true,
                    () -> {
                        if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                        showReorderModeDialog(a, config, focusSiteKey);
                    });
        }
        if (!config.sites.isEmpty()) {
            addManageRow(
                    a,
                    listBox,
                    "▸ 批量移动线路到分组…",
                    true,
                    () -> {
                        if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                        showBatchGroupDialog(a, config);
                    });
            addManageRow(
                    a,
                    listBox,
                    "▸ 批量删除多条线路…",
                    true,
                    () -> {
                        if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                        showBatchDeleteDialog(a, config);
                    });
        }
        if (removedCount > 0) {
            addManageRow(
                    a,
                    listBox,
                    "↺ 恢复已删除的线路（" + removedCount + " 条）",
                    true,
                    () -> {
                        if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                        showRestoreRemovedDialog(a, config);
                    });
        }

        final View[] targetFocusRow = {null};
        for (int i = 0; i < config.sites.size(); i++) {
            final Cms.Site site = config.sites.get(i);
            if (activeGroup != null && !activeGroup.equals(siteGroup(site))) continue;
            final String rowLabel = (i + 1) + ". [" + siteGroup(site) + "] " + SourceDisplayName.format(a, site.name);
            Button row =
                    addManageRow(
                            a,
                            listBox,
                            rowLabel,
                            false,
                            () -> {
                                if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                                showSiteActionMenu(a, config, site, null);
                            });
            row.setTag("manage-site:" + site.key);
            if (focusSiteKey != null
                    && !focusSiteKey.isEmpty()
                    && (focusSiteKey.equals(site.key) || focusSiteKey.equals(site.siteId()))) {
                targetFocusRow[0] = row;
            }
        }

        LinearLayout manageWrap = a.vertical();
        java.util.List<String> groups = collectGroups(config, false);
        if (groups.size() >= 2) {
            android.widget.HorizontalScrollView groupBarScroll = new android.widget.HorizontalScrollView(a);
            groupBarScroll.setHorizontalScrollBarEnabled(false);
            LinearLayout groupRow = new LinearLayout(a);
            groupRow.setOrientation(LinearLayout.HORIZONTAL);
            groupRow.setPadding(a.dp(12), a.dp(4), a.dp(12), a.dp(6));
            java.util.List<String> tabs = new java.util.ArrayList<>();
            tabs.add("全部");
            tabs.addAll(groups);
            for (final String g : tabs) {
                final boolean sel =
                        ("全部".equals(g) && activeGroup == null)
                                || (activeGroup != null && activeGroup.equals(g));
                Button pill = new Button(a);
                pill.setAllCaps(false);
                pill.setTextSize(12.5f);
                pill.setSingleLine(true);
                pill.setText(g);
                pill.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(6));
                pill.setMinimumHeight(0);
                pill.setMinHeight(0);
                pill.setFocusable(true);
                pill.setFocusableInTouchMode(false);
                styleManageRow(a, pill, false, sel, false);
                pill.setOnFocusChangeListener((v, f) -> styleManageRow(a, pill, f, sel, false));
                pill.setOnClickListener(
                        v -> {
                            if (dialogHolder[0] != null) dialogHolder[0].dismiss();
                            manage(a, null, "全部".equals(g) ? null : g);
                        });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, -2);
                plp.rightMargin = a.dp(8);
                groupRow.addView(pill, plp);
            }
            groupBarScroll.addView(groupRow, new FrameLayout.LayoutParams(-2, -2));
            manageWrap.addView(groupBarScroll, new LinearLayout.LayoutParams(-1, -2));
        }
        int maxListH = Math.min(a.dp(420), Math.max(a.dp(240), Math.round(a.windowHeight() * 0.58f)));
        manageWrap.addView(scroll, new LinearLayout.LayoutParams(-1, maxListH));

        AppDialog dialog =
                new AppDialog.Builder(a)
                        .setTitle("管理线路（共 " + config.sites.size() + " 条）")
                        .setView(manageWrap)
                        .setNegativeButton(
                                "返回",
                                (d, w) -> {
                                    if (!refreshVisibleShellInPlace(a)) show(a);
                                })
                        .create();
        dialogHolder[0] = dialog;
        dialog.show();

        final View focusTarget =
                targetFocusRow[0] != null
                        ? targetFocusRow[0]
                        : (listBox.getChildCount() > 0 ? listBox.getChildAt(0) : null);
        if (focusTarget != null) {
            scroll.post(
                    () -> {
                        try {
                            int y = Math.max(0, focusTarget.getTop() - a.dp(96));
                            scroll.scrollTo(0, y);
                            focusTarget.requestFocus();
                        } catch (Throwable ignored) {
                        }
                    });
        }
    }

    private static Button addManageRow(
            MainActivity a, LinearLayout parent, String text, boolean isAction, Runnable onClick) {
        Button b = new Button(a);
        b.setAllCaps(false);
        b.setText(text);
        b.setTextSize(isAction ? 14f : 14.5f);
        b.setSingleLine(true);
        b.setEllipsize(android.text.TextUtils.TruncateAt.END);
        b.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
        b.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
        b.setFocusable(true);
        b.setFocusableInTouchMode(false);
        styleManageRow(a, b, false, isAction, false);
        b.setOnFocusChangeListener((v, hasFocus) -> styleManageRow(a, b, hasFocus, isAction, false));
        b.setOnClickListener(
                v -> {
                    if (onClick != null) onClick.run();
                });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = a.dp(6);
        parent.addView(b, lp);
        return b;
    }

    private static void styleManageRow(
            MainActivity a, Button b, boolean focused, boolean isAction, boolean grabbed) {
        android.graphics.drawable.GradientDrawable gd = new android.graphics.drawable.GradientDrawable();
        gd.setCornerRadius(a.dp(10));
        if (grabbed) {
            gd.setColor(0x52ffffff);
            gd.setStroke(Math.max(2, a.dp(2)), Color.WHITE);
            b.setTextColor(Color.WHITE);
            b.setTypeface(null, android.graphics.Typeface.BOLD);
        } else if (focused) {
            gd.setColor(Color.WHITE);
            gd.setStroke(a.dp(1), Color.WHITE);
            b.setTextColor(0xff0b0f14);
            b.setTypeface(null, android.graphics.Typeface.BOLD);
        } else {
            gd.setColor(isAction ? 0x28ffffff : 0x16ffffff);
            gd.setStroke(Math.max(1, a.dp(1)), isAction ? 0x44ffffff : 0x22ffffff);
            b.setTextColor(isAction ? 0xfff8fafc : 0xffe2e8f0);
            b.setTypeface(null, android.graphics.Typeface.NORMAL);
        }
        b.setBackground(gd);
    }

    /**
     * Continuous D-Pad reorder mode: press OK to grab a site, press UP/DOWN to move it in place
     * without closing the dialog or jumping to index 0, then press OK to drop.
     */
    static void showReorderModeDialog(
            MainActivity a, Cms.Config config, String initialSiteKey) {
        if (a == null || config == null || config.sites.isEmpty()) return;
        if (config.sites.size() < 2) {
            a.toast("当前仅 1 条线路，无需调序");
            return;
        }
        final java.util.List<Cms.Site> working = new java.util.ArrayList<>(config.sites);
        final int[] grabbed = {-1};
        final boolean[] dirty = {false};
        final String[] lastFocusedKey = {initialSiteKey == null ? "" : initialSiteKey};

        LinearLayout container = a.vertical();
        container.setPadding(a.dp(12), a.dp(6), a.dp(12), a.dp(8));

        final TextView hint =
                a.text(
                        "按「确认键」抓取线路，↑ / ↓ 连续移动，← 置顶 / → 置底，再按「确认键」放下。",
                        12.5f,
                        0xffcbd5e1);
        hint.setPadding(a.dp(6), a.dp(2), a.dp(6), a.dp(10));
        container.addView(hint, new LinearLayout.LayoutParams(-1, -2));

        final ScrollView scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(true);
        final LinearLayout listBox = a.vertical();
        scroll.addView(listBox, new FrameLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-1, a.dp(360));
        container.addView(scroll, slp);

        final Button[] rows = new Button[working.size()];
        final Runnable refreshRowTexts =
                () -> {
                    for (int i = 0; i < working.size(); i++) {
                        Cms.Site s = working.get(i);
                        boolean isGrab = (grabbed[0] == i);
                        String prefix = isGrab ? "⇅ 移动中 · " : ((i + 1) + ". ");
                        rows[i].setText(prefix + "[" + siteGroup(s) + "] " + s.name);
                        styleManageRow(a, rows[i], rows[i].hasFocus(), false, isGrab);
                    }
                    if (grabbed[0] >= 0 && grabbed[0] < working.size()) {
                        hint.setText(
                                "正在移动「"
                                        + working.get(grabbed[0]).name
                                        + "」：↑ / ↓ 移动 · ← 置顶 / → 置底 · 确认键放下");
                    } else {
                        hint.setText("按「确认键」抓取线路，↑ / ↓ 连续移动，← 置顶 / → 置底，再按「确认键」放下。");
                    }
                };

        int initialIdx = 0;
        for (int i = 0; i < working.size(); i++) {
            final int idx = i;
            Cms.Site s = working.get(i);
            if (initialSiteKey != null
                    && !initialSiteKey.isEmpty()
                    && (initialSiteKey.equals(s.key) || initialSiteKey.equals(s.siteId()))) {
                initialIdx = i;
            }
            Button row = new Button(a);
            row.setAllCaps(false);
            row.setTextSize(14.5f);
            row.setSingleLine(true);
            row.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.setGravity(Gravity.LEFT | Gravity.CENTER_VERTICAL);
            row.setPadding(a.dp(14), a.dp(10), a.dp(14), a.dp(10));
            row.setFocusable(true);
            row.setFocusableInTouchMode(false);
            row.setOnFocusChangeListener(
                    (v, hasFocus) -> {
                        if (hasFocus && idx < working.size()) {
                            lastFocusedKey[0] = working.get(idx).key;
                        }
                        styleManageRow(a, row, hasFocus, false, grabbed[0] == idx);
                    });
            row.setOnClickListener(
                    v -> {
                        if (grabbed[0] == idx) {
                            grabbed[0] = -1;
                            if (dirty[0]) {
                                persistWorkingOrder(a, config, working);
                                dirty[0] = false;
                            }
                        } else {
                            grabbed[0] = idx;
                        }
                        refreshRowTexts.run();
                    });
            row.setOnKeyListener(
                    (v, keyCode, event) -> {
                        if (event.getAction() != android.view.KeyEvent.ACTION_DOWN) return false;
                        if (grabbed[0] != idx) return false;
                        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_UP) {
                            if (idx > 0) {
                                java.util.Collections.swap(working, idx, idx - 1);
                                grabbed[0] = idx - 1;
                                dirty[0] = true;
                                refreshRowTexts.run();
                                rows[idx - 1].requestFocus();
                                int y = Math.max(0, rows[idx - 1].getTop() - a.dp(96));
                                scroll.smoothScrollTo(0, y);
                            }
                            return true;
                        }
                        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_DOWN) {
                            if (idx < working.size() - 1) {
                                java.util.Collections.swap(working, idx, idx + 1);
                                grabbed[0] = idx + 1;
                                dirty[0] = true;
                                refreshRowTexts.run();
                                rows[idx + 1].requestFocus();
                                int y = Math.max(0, rows[idx + 1].getTop() - a.dp(96));
                                scroll.smoothScrollTo(0, y);
                            }
                            return true;
                        }
                        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                            if (idx > 0) {
                                Cms.Site moved = working.remove(idx);
                                working.add(0, moved);
                                grabbed[0] = 0;
                                dirty[0] = true;
                                refreshRowTexts.run();
                                rows[0].requestFocus();
                                scroll.smoothScrollTo(0, 0);
                            }
                            return true;
                        }
                        if (keyCode == android.view.KeyEvent.KEYCODE_DPAD_RIGHT) {
                            int last = working.size() - 1;
                            if (idx < last) {
                                Cms.Site moved = working.remove(idx);
                                working.add(moved);
                                grabbed[0] = last;
                                dirty[0] = true;
                                refreshRowTexts.run();
                                rows[last].requestFocus();
                                int y = Math.max(0, rows[last].getTop() - a.dp(96));
                                scroll.smoothScrollTo(0, y);
                            }
                            return true;
                        }
                        if (keyCode == android.view.KeyEvent.KEYCODE_BACK) {
                            grabbed[0] = -1;
                            if (dirty[0]) {
                                persistWorkingOrder(a, config, working);
                                dirty[0] = false;
                            }
                            refreshRowTexts.run();
                            return true;
                        }
                        return false;
                    });
            rows[i] = row;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = a.dp(6);
            listBox.addView(row, lp);
        }
        refreshRowTexts.run();

        final int focusStart = initialIdx;
        new AppDialog.Builder(a)
                .setTitle("连续调序模式")
                .setView(container)
                .setPositiveButton(
                        "完成并返回",
                        (d, w) -> {
                            if (dirty[0]) {
                                persistWorkingOrder(a, config, working);
                            }
                            manage(a, lastFocusedKey[0]);
                        })
                .setNegativeButton(
                        "取消",
                        (d, w) -> manage(a, lastFocusedKey[0]))
                .setOnCancelListener(
                        d -> {
                            if (dirty[0]) {
                                persistWorkingOrder(a, config, working);
                            }
                            manage(a, lastFocusedKey[0]);
                        })
                .show();

        scroll.post(
                () -> {
                    try {
                        int y = Math.max(0, rows[focusStart].getTop() - a.dp(96));
                        scroll.scrollTo(0, y);
                        rows[focusStart].requestFocus();
                    } catch (Throwable ignored) {
                    }
                });
    }

    private static void persistWorkingOrder(
            MainActivity a, Cms.Config config, java.util.List<Cms.Site> working) {
        if (a == null || a.config != config || working == null) return;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONArray order = new org.json.JSONArray();
            for (Cms.Site s : working) order.put(s.siteId());
            saved.put("order", order);
            a.prefs.edit().putString(key, saved.toString()).apply();
            GlobalSearchScreen.invalidateContext(a);
            invalidatePickerCache();
            config.sites.clear();
            config.sites.addAll(working);
            a.toast("已保存线路顺序");
        } catch (org.json.JSONException e) {
            a.notice("无法保存线路顺序");
        }
    }

    /** Programmatic reorder by ordered site keys (used by phone companion drag-and-drop). */
    static boolean reorderSitesProgrammatic(MainActivity a, java.util.List<String> orderedKeys) {
        if (a == null || a.config == null || orderedKeys == null || orderedKeys.isEmpty()) {
            return false;
        }
        java.util.List<Cms.Site> reordered = reorderSiteList(a.config.sites, orderedKeys);
        if (reordered.isEmpty()) return false;
        persistWorkingOrder(a, a.config, reordered);
        return true;
    }

    /** Pure helper for deterministic site reordering & unit testing. */
    static java.util.List<Cms.Site> reorderSiteList(
            java.util.List<Cms.Site> current, java.util.List<String> orderedKeys) {
        java.util.List<Cms.Site> out = new java.util.ArrayList<>();
        if (current == null || current.isEmpty()) return out;
        java.util.LinkedHashMap<String, Cms.Site> byKey = new java.util.LinkedHashMap<>();
        java.util.LinkedHashMap<String, Cms.Site> byId = new java.util.LinkedHashMap<>();
        for (Cms.Site s : current) {
            if (s == null) continue;
            if (s.key != null) byKey.put(s.key, s);
            byId.put(s.siteId(), s);
        }
        java.util.Set<Cms.Site> placed = new java.util.LinkedHashSet<>();
        if (orderedKeys != null) {
            for (String k : orderedKeys) {
                if (k == null || k.trim().isEmpty()) continue;
                String clean = k.trim();
                Cms.Site match = byKey.get(clean);
                if (match == null) match = byId.get(clean);
                if (match != null && placed.add(match)) {
                    out.add(match);
                }
            }
        }
        for (Cms.Site s : current) {
            if (s != null && placed.add(s)) {
                out.add(s);
            }
        }
        return out;
    }

    /** Programmatic batch group update (used by phone companion multi-select). */
    static int batchGroupSitesProgrammatic(
            MainActivity a, java.util.List<String> keys, String targetGroup) {
        if (a == null
                || a.config == null
                || keys == null
                || keys.isEmpty()
                || targetGroup == null
                || targetGroup.trim().isEmpty()) {
            return 0;
        }
        String cleanGroup = targetGroup.trim();
        java.util.List<Cms.Site> targets = new java.util.ArrayList<>();
        for (String k : keys) {
            Cms.Site s = findSiteByKeyOrId(a.config, k);
            if (s != null && !targets.contains(s)) targets.add(s);
        }
        if (targets.isEmpty()) return 0;
        try {
            String profileKey = activeProfileKey(a, a.config);
            org.json.JSONObject saved = loadSavedProfile(a, a.config);
            org.json.JSONObject overrides = saved.optJSONObject("overrides");
            if (overrides == null) overrides = new org.json.JSONObject();
            for (Cms.Site s : targets) {
                org.json.JSONObject ov = overrides.optJSONObject(s.siteId());
                if (ov == null) ov = new org.json.JSONObject();
                ov.put("group", cleanGroup);
                overrides.put(s.siteId(), ov);
                s.group = cleanGroup;
            }
            saved.put("overrides", overrides);
            a.prefs.edit().putString(profileKey, saved.toString()).apply();
            invalidatePickerCache();
            return targets.size();
        } catch (org.json.JSONException e) {
            return 0;
        }
    }

    static void showSiteActionMenu(
            MainActivity a, Cms.Config config, Cms.Site site, String returnGroup) {
        if (a.config != config) return;
        int index = config.sites.indexOf(site);
        boolean avail = a.available(site);
        boolean isPref = avail && SourcePreferences.isPreferred(a, site);
        boolean overridden = hasSiteOverride(a, config, site);
        java.util.List<String> items = new java.util.ArrayList<>();
        java.util.List<String> codes = new java.util.ArrayList<>();
        items.add("修改分组（当前：" + siteGroup(site) + "）");
        codes.add("group");
        items.add("编辑线路信息");
        codes.add("edit");
        if (avail) {
            items.add(isPref ? "取消默认偏好源" : "设为默认偏好源");
            codes.add("pref");
        }
        if (overridden) {
            items.add("恢复原始配置");
            codes.add("reset");
        }
        if (index >= 0) {
            items.add("连续调序（↑ / ↓ 实时移动）");
            codes.add("reorder");
            items.add("移到首位");
            codes.add("top");
            items.add("上移");
            codes.add("up");
            items.add("下移");
            codes.add("down");
        }
        items.add("删除这条线路");
        codes.add("delete");

        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle(SourceDisplayName.format(a, site.name))
                .setItems(
                        items.toArray(new String[0]),
                        (action, choice) -> {
                            String code = codes.get(choice);
                            if ("group".equals(code)) {
                                showGroupPickerDialog(
                                        a,
                                        config,
                                        java.util.Collections.singletonList(site),
                                        returnGroup);
                            } else if ("edit".equals(code)) {
                                showEditSiteDialog(a, config, site, returnGroup);
                            } else if ("pref".equals(code)) {
                                a.prefs
                                        .edit()
                                        .putString(
                                                Prefs.PREFERRED_SITE,
                                                isPref ? "" : SourcePreferences.identity(site))
                                        .apply();
                                a.toast(isPref ? "已取消默认偏好源" : "已设为默认偏好源");
                                if (returnGroup != null) show(a, returnGroup);
                                else manage(a, site.key);
                            } else if ("reset".equals(code)) {
                                clearSiteOverride(a, config, site, returnGroup);
                            } else if ("reorder".equals(code)) {
                                showReorderModeDialog(a, config, site.key);
                            } else if ("top".equals(code)) {
                                edit(a, config, site, 0, returnGroup);
                            } else if ("up".equals(code)) {
                                edit(a, config, site, Math.max(0, index - 1), returnGroup);
                            } else if ("down".equals(code)) {
                                edit(
                                        a,
                                        config,
                                        site,
                                        Math.min(config.sites.size() - 1, index + 1),
                                        returnGroup);
                            } else if ("delete".equals(code)) {
                                new AppDialog.Builder(a)
                                        .wrapChoices()
                                        .setTitle("删除「" + SourceDisplayName.format(a, site.name) + "」？")
                                        .setMessage("删除后该线路不会在刷新订阅时重现；可在「管理线路 → 恢复已删除的线路」中找回。")
                                        .setNegativeButton(
                                                "取消",
                                                (c, w) -> {
                                                    if (returnGroup != null) {
                                                        if (!refreshVisibleShellInPlace(a))
                                                            show(a, returnGroup);
                                                    } else manage(a);
                                                })
                                        .setPositiveButton(
                                                "删除",
                                                (ok, which) ->
                                                        edit(a, config, site, -1, returnGroup))
                                        .show();
                            }
                        })
                .setNegativeButton(
                        "返回",
                        (d, w) -> {
                            if (returnGroup != null) {
                                if (!refreshVisibleShellInPlace(a)) show(a, returnGroup);
                            } else manage(a, site.key);
                        })
                .show();
    }

    private static void showGroupPickerDialog(
            MainActivity a,
            Cms.Config config,
            java.util.List<Cms.Site> targetSites,
            String returnGroup) {
        if (targetSites == null || targetSites.isEmpty()) return;
        java.util.List<String> groups = collectGroups(config, true);
        String[] labels = new String[groups.size() + 1];
        for (int i = 0; i < groups.size(); i++) labels[i] = groups.get(i);
        labels[groups.size()] = "+ 新建自定义分组…";
        String title =
                targetSites.size() == 1
                        ? "修改分组 · " + targetSites.get(0).name
                        : "批量移动 " + targetSites.size() + " 条线路到分组";
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle(title)
                .setItems(
                        labels,
                        (d, idx) -> {
                            if (idx < groups.size()) {
                                saveBatchGroupOverride(
                                        a, config, targetSites, groups.get(idx), returnGroup);
                            } else {
                                showCustomGroupInputDialog(a, config, targetSites, returnGroup);
                            }
                        })
                .setNegativeButton(
                        "取消",
                        (d, w) -> {
                            if (returnGroup != null) {
                                if (!refreshVisibleShellInPlace(a)) show(a, returnGroup);
                            } else manage(a);
                        })
                .show();
    }

    private static void showCustomGroupInputDialog(
            MainActivity a,
            Cms.Config config,
            java.util.List<Cms.Site> targetSites,
            String returnGroup) {
        LinearLayout box = a.vertical();
        box.setPadding(a.dp(18), a.dp(10), a.dp(18), a.dp(6));
        EditText input = new EditText(a);
        input.setSingleLine(true);
        input.setHint("输入新分组名称（如：主力秒播）");
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xff8e8e93);
        input.setBackground(a.bg(0x33ffffff, 10));
        input.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(10));
        box.addView(TvQrInputHelper.wrap(a, input, "新分组名称"), new LinearLayout.LayoutParams(-1, -2));
        new AppDialog.Builder(a)
                .setTitle("新建分组")
                .setView(box)
                .setNegativeButton(
                        "取消", (d, w) -> showGroupPickerDialog(a, config, targetSites, returnGroup))
                .setPositiveButton(
                        "确定",
                        (d, w) -> {
                            String g = input.getText().toString().trim();
                            if (g.isEmpty()) {
                                a.notice("分组名称不能为空");
                                return;
                            }
                            saveBatchGroupOverride(a, config, targetSites, g, returnGroup);
                        })
                .show();
    }

    private static void saveBatchGroupOverride(
            MainActivity a,
            Cms.Config config,
            java.util.List<Cms.Site> targetSites,
            String newGroup,
            String returnGroup) {
        if (a.config != config) return;
        String clean = newGroup == null ? "" : newGroup.trim();
        if (clean.isEmpty()) return;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONObject overrides = saved.optJSONObject("overrides");
            if (overrides == null) overrides = new org.json.JSONObject();
            for (Cms.Site s : targetSites) {
                String id = s.siteId();
                org.json.JSONObject ov = overrides.optJSONObject(id);
                if (ov == null) ov = new org.json.JSONObject();
                ov.put("group", clean);
                overrides.put(id, ov);
                s.group = clean;
            }
            saved.put("overrides", overrides);
            a.prefs.edit().putString(key, saved.toString()).apply();
            a.toast("已移至分组：" + clean);
            if (returnGroup != null) {
                if (!refreshVisibleShellInPlace(a)) show(a, clean);
            } else manage(a);
        } catch (org.json.JSONException e) {
            a.notice("分组未能保存");
        }
    }

    private static void clearSiteOverride(
            MainActivity a, Cms.Config config, Cms.Site site, String returnGroup) {
        if (a.config != config) return;
        String key = activeProfileKey(a, config);
        org.json.JSONObject saved = loadSavedProfile(a, config);
        org.json.JSONObject overrides = saved.optJSONObject("overrides");
        if (overrides != null) {
            overrides.remove(site.siteId());
            overrides.remove(site.key);
        }
        a.prefs.edit().putString(key, saved.toString()).apply();
        a.toast("已恢复原始线路配置");
        reloadAndReopen(a, config, returnGroup != null ? returnGroup : "全部");
    }

    static void showEditSiteDialog(
            MainActivity a, Cms.Config config, Cms.Site site, String returnGroup) {
        if (a.config != config) return;
        ScrollView scroll = new TvScrollView(a);
        LinearLayout form = a.vertical();
        form.setPadding(a.dp(18), a.dp(8), a.dp(18), a.dp(8));
        scroll.addView(form);

        EditText nameInput = addLabeledInput(a, form, "线路名称", site.name, "输入线路显示名称");
        EditText groupInput = addLabeledInput(a, form, "所属分组", siteGroup(site), DEFAULT_GROUP);
        HorizontalScrollView grpScroll = new HorizontalScrollView(a);
        grpScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout grpRow = a.row();
        grpScroll.addView(grpRow);
        for (String g : collectGroups(config, true)) {
            Button chip =
                    a.button(
                            g,
                            null,
                            () -> {
                                groupInput.setText(g);
                                groupInput.setSelection(g.length());
                            });
            chip.setTextSize(11.5f);
            chip.setPadding(a.dp(10), a.dp(2), a.dp(10), a.dp(2));
            chip.setMinHeight(a.dp(28));
            chip.setMinimumHeight(a.dp(28));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, a.dp(28));
            clp.setMargins(0, a.dp(4), a.dp(6), a.dp(4));
            grpRow.addView(chip, clp);
        }
        form.addView(grpScroll, new LinearLayout.LayoutParams(-1, -2));

        EditText apiInput =
                addLabeledInput(a, form, "接口地址 / Spider API", site.api, "https://… 或 csp_…");
        EditText playUrlInput =
                addLabeledInput(
                        a,
                        form,
                        "解析地址 PlayUrl（可选）",
                        site.playUrl == null ? "" : site.playUrl,
                        "留空使用直连或全局解析");
        String extInitial = site.ext == null ? "" : String.valueOf(site.ext);
        EditText extInput =
                addLabeledInput(a, form, "扩展参数 Ext（可选）", extInitial, "自定义扩展参数或规则地址", true);

        CheckBox searchableCheck = new CheckBox(a);
        searchableCheck.setText("允许参与全站聚合搜索");
        searchableCheck.setTextColor(Color.WHITE);
        searchableCheck.setChecked(site.searchable);
        LinearLayout.LayoutParams chkLp = new LinearLayout.LayoutParams(-1, -2);
        chkLp.topMargin = a.dp(8);
        form.addView(searchableCheck, chkLp);

        AppDialog.Builder builder =
                new AppDialog.Builder(a)
                        .setTitle("编辑线路 · " + SourceDisplayName.format(a, site.name))
                        .setView(scroll)
                        .setOnCancelListener(
                                d -> {
                                    if (returnGroup != null) show(a, returnGroup);
                                    else manage(a);
                                })
                        .setNegativeButton(
                                "取消",
                                (d, w) -> {
                                    if (returnGroup != null) show(a, returnGroup);
                                    else manage(a);
                                })
                        .setPositiveButton(
                                "保存修改",
                                (d, w) -> {
                                    String newName = nameInput.getText().toString().trim();
                                    String newGroup = groupInput.getText().toString().trim();
                                    if (newGroup.isEmpty()) newGroup = DEFAULT_GROUP;
                                    String newApi = apiInput.getText().toString().trim();
                                    String newPlayUrl = playUrlInput.getText().toString().trim();
                                    String newExt = extInput.getText().toString();
                                    boolean newSearchable = searchableCheck.isChecked();
                                    if (newName.isEmpty() || newApi.isEmpty()) {
                                        a.notice("线路名称与接口地址不能为空");
                                        return;
                                    }
                                    try {
                                        String key = activeProfileKey(a, config);
                                        org.json.JSONObject saved = loadSavedProfile(a, config);
                                        org.json.JSONObject overrides =
                                                saved.optJSONObject("overrides");
                                        if (overrides == null)
                                            overrides = new org.json.JSONObject();
                                        org.json.JSONObject ov = new org.json.JSONObject();
                                        ov.put("name", newName);
                                        ov.put("group", newGroup);
                                        ov.put("api", newApi);
                                        ov.put("playUrl", newPlayUrl);
                                        ov.put("ext", newExt);
                                        ov.put("searchable", newSearchable);
                                        overrides.put(site.siteId(), ov);
                                        saved.put("overrides", overrides);
                                        a.prefs.edit().putString(key, saved.toString()).apply();
                                        applySiteOverride(site, ov);
                                        synchronized (a) {
                                            SourceEngine old = a.engines.remove(site.key);
                                            if (old != null) {
                                                a.worker.execute(
                                                        () -> {
                                                            try {
                                                                old.close();
                                                            } catch (Exception ignored) {
                                                            }
                                                        });
                                            }
                                        }
                                        a.toast("已保存线路修改");
                                        reloadAndReopen(
                                                a,
                                                config,
                                                returnGroup != null ? returnGroup : null);
                                        if (returnGroup == null) manage(a);
                                    } catch (org.json.JSONException e) {
                                        a.notice("无法保存线路修改");
                                    }
                                });
        if (hasSiteOverride(a, config, site)) {
            builder.setNeutralButton(
                    "恢复原始", (d, w) -> clearSiteOverride(a, config, site, returnGroup));
        }
        builder.show();
    }

    private static EditText addLabeledInput(
            MainActivity a, LinearLayout parent, String label, String value, String hint) {
        return addLabeledInput(a, parent, label, value, hint, false);
    }

    private static EditText addLabeledInput(
            MainActivity a,
            LinearLayout parent,
            String label,
            String value,
            String hint,
            boolean multiline) {
        TextView tv = a.text(label, 12, MainActivity.MUTED);
        tv.setPadding(0, a.dp(8), 0, a.dp(4));
        parent.addView(tv);
        EditText input = new EditText(a);
        if (multiline) {
            input.setSingleLine(false);
            input.setMaxLines(3);
        } else {
            input.setSingleLine(true);
        }
        input.setText(value == null ? "" : value);
        input.setHint(hint);
        input.setTextColor(Color.WHITE);
        input.setHintTextColor(0xff8e8e93);
        input.setTextSize(13.5f);
        input.setBackground(a.bg(0x2effffff, 10));
        input.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(8));
        parent.addView(
                TvQrInputHelper.wrap(a, input, label, multiline, false, false, null),
                new LinearLayout.LayoutParams(-1, -2));
        return input;
    }

    static View buildMultiSelectListView(
            MainActivity a, String[] labels, boolean[] checked) {
        LinearLayout listBox = a.vertical();
        Button[] rowButtons = new Button[labels.length];
        LinearLayout quickOps = new LinearLayout(a);
        quickOps.setOrientation(LinearLayout.HORIZONTAL);
        Button selectAll =
                a.button(
                        "全选",
                        "batch-select-all",
                        () -> {
                            for (int i = 0; i < checked.length; i++) {
                                checked[i] = true;
                                if (rowButtons[i] != null) {
                                    rowButtons[i].setText("[✓]  " + labels[i]);
                                }
                            }
                        });
        Button clearAll =
                a.button(
                        "清空",
                        "batch-clear-all",
                        () -> {
                            for (int i = 0; i < checked.length; i++) {
                                checked[i] = false;
                                if (rowButtons[i] != null) {
                                    rowButtons[i].setText("[ ]  " + labels[i]);
                                }
                            }
                        });
        LinearLayout.LayoutParams qlp1 = new LinearLayout.LayoutParams(0, a.dp(38), 1f);
        qlp1.rightMargin = a.dp(8);
        quickOps.addView(selectAll, qlp1);
        quickOps.addView(clearAll, new LinearLayout.LayoutParams(0, a.dp(38), 1f));
        listBox.addView(quickOps, new LinearLayout.LayoutParams(-1, -2));
        a.gap(listBox, 8);
        for (int i = 0; i < labels.length; i++) {
            final int idx = i;
            final Button itemBtn =
                    a.button(
                            (checked[idx] ? "[✓]  " : "[ ]  ") + labels[idx],
                            "batch-option:" + idx,
                            null);
            itemBtn.setOnClickListener(
                    v -> {
                        checked[idx] = !checked[idx];
                        itemBtn.setText((checked[idx] ? "[✓]  " : "[ ]  ") + labels[idx]);
                    });
            itemBtn.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            itemBtn.setPadding(a.dp(14), a.dp(8), a.dp(14), a.dp(8));
            itemBtn.setTextSize(14f);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, a.dp(44));
            lp.bottomMargin = a.dp(6);
            rowButtons[idx] = itemBtn;
            listBox.addView(itemBtn, lp);
        }
        return listBox;
    }

    static void showBatchGroupDialog(MainActivity a, Cms.Config config) {
        showBatchGroupDialog(a, config, null);
    }

    static void showBatchGroupDialog(
            MainActivity a, Cms.Config config, String returnGroup) {
        if (config.sites.isEmpty()) return;
        String[] labels = new String[config.sites.size()];
        final boolean[] checked = new boolean[config.sites.size()];
        for (int i = 0; i < config.sites.size(); i++) {
            Cms.Site s = config.sites.get(i);
            labels[i] = "[" + siteGroup(s) + "] " + s.name;
        }
        new AppDialog.Builder(a)
                .setTitle("勾选要分组的线路")
                .setView(buildMultiSelectListView(a, labels, checked))
                .setNegativeButton(
                        "取消",
                        (d, w) -> {
                            if (returnGroup != null) {
                                if (!refreshVisibleShellInPlace(a)) show(a, returnGroup);
                            } else manage(a);
                        })
                .setPositiveButton(
                        "选择分组",
                        (d, w) -> {
                            java.util.List<Cms.Site> chosen = new java.util.ArrayList<>();
                            for (int i = 0; i < checked.length; i++) {
                                if (checked[i]) chosen.add(config.sites.get(i));
                            }
                            if (chosen.isEmpty()) {
                                a.notice("请至少勾选一条线路");
                                return;
                            }
                            showGroupPickerDialog(a, config, chosen, returnGroup);
                        })
                .show();
    }

    private static void showBatchDeleteDialog(MainActivity a, Cms.Config config) {
        if (config.sites.isEmpty()) return;
        String[] labels = new String[config.sites.size()];
        final boolean[] checked = new boolean[config.sites.size()];
        for (int i = 0; i < config.sites.size(); i++) {
            Cms.Site s = config.sites.get(i);
            labels[i] = "[" + siteGroup(s) + "] " + s.name;
        }
        new AppDialog.Builder(a)
                .setTitle("勾选要删除的线路")
                .setView(buildMultiSelectListView(a, labels, checked))
                .setNegativeButton("取消", (d, w) -> manage(a))
                .setPositiveButton(
                        "删除所选",
                        (d, w) -> {
                            java.util.List<Cms.Site> chosen = new java.util.ArrayList<>();
                            for (int i = 0; i < checked.length; i++) {
                                if (checked[i]) chosen.add(config.sites.get(i));
                            }
                            if (chosen.isEmpty()) {
                                a.notice("请至少勾选一条线路");
                                return;
                            }
                            removeSitesBatch(a, config, chosen);
                        })
                .show();
    }

    private static void removeSitesBatch(
            MainActivity a, Cms.Config config, java.util.List<Cms.Site> toRemove) {
        if (a.config != config || toRemove.isEmpty()) return;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONArray hidden = saved.optJSONArray("removed");
            if (hidden == null) hidden = new org.json.JSONArray();
            java.util.Set<String> hiddenSet = new java.util.LinkedHashSet<>();
            for (int i = 0; i < hidden.length(); i++) hiddenSet.add(hidden.optString(i));
            GlobalSearchScreen.invalidateContext(a);
            recordRemovedSites(a, toRemove);
            for (Cms.Site s : toRemove) {
                hiddenSet.add(s.siteId());
                config.sites.remove(s);
            }
            org.json.JSONArray nextHidden = new org.json.JSONArray();
            for (String id : hiddenSet) nextHidden.put(id);
            saved.put("removed", nextHidden);
            org.json.JSONArray order = new org.json.JSONArray();
            for (Cms.Site s : config.sites) order.put(s.siteId());
            saved.put("order", order);
            a.prefs.edit().putString(key, saved.toString()).apply();
            ensureValidSelectedSite(a, config);
            a.back.clear();
            a.open(new MainActivity.Screen(a::home), false);
            if (config.sites.isEmpty()) {
                a.toast("已删除全部线路，可在「恢复已删」找回或导入新源");
            } else {
                a.toast("已删除 " + toRemove.size() + " 条线路");
            }
            manage(a);
        } catch (org.json.JSONException e) {
            a.notice("无法保存删除操作");
        }
    }

    static void showRestoreRemovedDialog(MainActivity a, Cms.Config config) {
        java.util.LinkedHashMap<String, String> removedMap = mergedRemovedMap(a, config);
        if (removedMap.isEmpty()) {
            a.notice("没有已删除的线路");
            return;
        }
        final java.util.List<String> ids = new java.util.ArrayList<>(removedMap.keySet());
        String[] labels = new String[ids.size() + 1];
        labels[0] = "↺ 全部恢复（共 " + ids.size() + " 条）";
        for (int i = 0; i < ids.size(); i++) {
            String id = ids.get(i);
            String title = removedMap.get(id);
            labels[i + 1] = "恢复 · " + (title != null && !title.isEmpty() ? title : id);
        }
        new AppDialog.Builder(a)
                .wrapChoices()
                .setTitle("恢复已删除的线路")
                .setItems(
                        labels,
                        (d, idx) -> {
                            clearRemovedSite(a, config, idx == 0 ? null : ids.get(idx - 1));
                            a.toast("已恢复线路");
                            reloadAndReopen(a, config, "全部");
                        })
                .setNegativeButton("返回", (d, w) -> manage(a))
                .show();
    }

    static void edit(
            MainActivity a, Cms.Config config, Cms.Site site, int target, String reopenGroup) {
        if (a.config != config) return;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            java.util.List<Cms.Site> sites = new java.util.ArrayList<>(config.sites);
            sites.remove(site);
            if (target >= 0) sites.add(target, site);
            else {
                recordRemovedSites(a, java.util.Collections.singletonList(site));
                org.json.JSONArray hidden = saved.optJSONArray("removed");
                if (hidden == null) hidden = new org.json.JSONArray();
                saved.put("removed", hidden.put(site.siteId()));
            }
            org.json.JSONArray order = new org.json.JSONArray();
            for (Cms.Site s : sites) order.put(s.siteId());
            saved.put("order", order);
            android.content.SharedPreferences.Editor editor =
                    a.prefs.edit().putString(key, saved.toString());
            if (target < 0 && site.key.equals(a.prefs.getString(Prefs.SELECTED_SITE, ""))) {
                editor.remove(Prefs.SELECTED_SITE);
                for (Cms.Site s : sites)
                    if (a.available(s)) {
                        editor.putString(Prefs.SELECTED_SITE, s.key);
                        break;
                    }
            }
            editor.apply();
            GlobalSearchScreen.invalidateContext(a);
            config.sites.clear();
            config.sites.addAll(sites);
            a.back.clear();
            a.open(new MainActivity.Screen(a::home), false);
            if (target < 0 && config.sites.isEmpty()) {
                a.toast("已删除全部线路，可在「恢复已删」找回或导入新源");
            }
            if (reopenGroup != null) show(a, reopenGroup);
            else manage(a, target >= 0 ? site.key : null);
        } catch (org.json.JSONException e) {
            a.notice("无法保存线路顺序");
        }
    }

    static boolean isSiteOverridden(MainActivity a, Cms.Config config, Cms.Site site) {
        return a != null && config != null && site != null && hasSiteOverride(a, config, site);
    }

    static java.util.Set<String> overriddenSiteIds(MainActivity a, Cms.Config config) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (a == null || config == null) return out;
        try {
            org.json.JSONObject overrides = loadSavedProfile(a, config).optJSONObject("overrides");
            if (overrides != null) {
                java.util.Iterator<String> keys = overrides.keys();
                while (keys.hasNext()) {
                    out.add(keys.next());
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    static java.util.List<String> collectGroupsForAdmin(Cms.Config config) {
        return collectGroups(config, true);
    }

    private static Cms.Site findSiteByKeyOrId(Cms.Config config, String keyOrId) {
        if (config == null || config.sites == null || keyOrId == null || keyOrId.trim().isEmpty()) {
            return null;
        }
        String clean = keyOrId.trim();
        for (Cms.Site s : config.sites) {
            if (s != null && (clean.equals(s.key) || clean.equals(s.siteId()))) {
                return s;
            }
        }
        return null;
    }

    static boolean selectSiteProgrammatic(MainActivity a, String siteKey) {
        if (a == null || a.config == null) return false;
        Cms.Site site = findSiteByKeyOrId(a.config, siteKey);
        if (site == null || !a.available(site)) return false;
        invalidatePickerCache();
        saveSelectedSiteOnly(a, site.key);
        if (a.current != null && a.current.home && a.current.retainedHome != null) {
            int sy = a.scroll != null ? a.scroll.getScrollY() : 0;
            a.current.retainedHome.switchSiteInPlace(site, 0, sy);
        }
        return true;
    }

    static boolean togglePreferredSiteProgrammatic(MainActivity a, String siteKey) {
        if (a == null || a.config == null || a.prefs == null) return false;
        Cms.Site site = findSiteByKeyOrId(a.config, siteKey);
        if (site == null || !a.available(site)) return false;
        boolean wasPref = SourcePreferences.isPreferred(a, site);
        a.prefs
                .edit()
                .putString(Prefs.PREFERRED_SITE, wasPref ? "" : SourcePreferences.identity(site))
                .apply();
        invalidatePickerCache();
        return !wasPref;
    }

    static boolean moveSiteProgrammatic(MainActivity a, String siteKey, String direction) {
        if (a == null || a.config == null || a.prefs == null) return false;
        Cms.Config config = a.config;
        Cms.Site site = findSiteByKeyOrId(config, siteKey);
        if (site == null) return false;
        int index = config.sites.indexOf(site);
        if (index < 0) return false;
        int target = index;
        if ("top".equals(direction)) target = 0;
        else if ("up".equals(direction)) target = Math.max(0, index - 1);
        else if ("down".equals(direction)) target = Math.min(config.sites.size() - 1, index + 1);
        if (target == index) return true;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            java.util.List<Cms.Site> sites = new java.util.ArrayList<>(config.sites);
            sites.remove(site);
            sites.add(target, site);
            org.json.JSONArray order = new org.json.JSONArray();
            for (Cms.Site s : sites) order.put(s.siteId());
            saved.put("order", order);
            a.prefs.edit().putString(key, saved.toString()).apply();
            config.sites.clear();
            config.sites.addAll(sites);
            invalidatePickerCache();
            GlobalSearchScreen.invalidateContext(a);
            return true;
        } catch (org.json.JSONException ignored) {
            return false;
        }
    }

    static int setSiteGroupProgrammatic(
            MainActivity a, java.util.List<String> siteKeys, String newGroup) {
        if (a == null || a.config == null || a.prefs == null || siteKeys == null) return 0;
        String clean = newGroup == null ? "" : newGroup.trim();
        if (clean.isEmpty()) clean = DEFAULT_GROUP;
        Cms.Config config = a.config;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONObject overrides = saved.optJSONObject("overrides");
            if (overrides == null) overrides = new org.json.JSONObject();
            int updated = 0;
            for (String sk : siteKeys) {
                Cms.Site s = findSiteByKeyOrId(config, sk);
                if (s == null) continue;
                String id = s.siteId();
                org.json.JSONObject ov = overrides.optJSONObject(id);
                if (ov == null) ov = new org.json.JSONObject();
                ov.put("group", clean);
                overrides.put(id, ov);
                s.group = clean;
                updated++;
            }
            if (updated > 0) {
                saved.put("overrides", overrides);
                a.prefs.edit().putString(key, saved.toString()).apply();
                invalidatePickerCache();
            }
            return updated;
        } catch (org.json.JSONException ignored) {
            return 0;
        }
    }

    static boolean editSiteProgrammatic(
            MainActivity a,
            String siteKey,
            String newName,
            String newGroup,
            String newApi,
            String newPlayUrl,
            String newExt,
            boolean searchable) {
        if (a == null || a.config == null || a.prefs == null) return false;
        Cms.Config config = a.config;
        Cms.Site site = findSiteByKeyOrId(config, siteKey);
        if (site == null) return false;
        String cleanName = newName == null ? "" : newName.trim();
        String cleanApi = newApi == null ? "" : newApi.trim();
        String cleanGroup =
                newGroup == null || newGroup.trim().isEmpty() ? DEFAULT_GROUP : newGroup.trim();
        if (cleanName.isEmpty() || cleanApi.isEmpty()) return false;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONObject overrides = saved.optJSONObject("overrides");
            if (overrides == null) overrides = new org.json.JSONObject();
            org.json.JSONObject ov = new org.json.JSONObject();
            ov.put("name", cleanName);
            ov.put("group", cleanGroup);
            ov.put("api", cleanApi);
            ov.put("playUrl", newPlayUrl == null ? "" : newPlayUrl.trim());
            ov.put("ext", newExt == null ? "" : newExt);
            ov.put("searchable", searchable);
            overrides.put(site.siteId(), ov);
            saved.put("overrides", overrides);
            a.prefs.edit().putString(key, saved.toString()).apply();
            applySiteOverride(site, ov);
            synchronized (a) {
                SourceEngine old = a.engines.remove(site.key);
                if (old != null) {
                    a.worker.execute(
                            () -> {
                                try {
                                    old.close();
                                } catch (Exception ignored) {
                                }
                            });
                }
            }
            invalidatePickerCache();
            GlobalSearchScreen.invalidateContext(a);
            return true;
        } catch (org.json.JSONException ignored) {
            return false;
        }
    }

    static int removeSitesProgrammatic(MainActivity a, java.util.List<String> siteKeys) {
        if (a == null
                || a.config == null
                || a.prefs == null
                || siteKeys == null
                || siteKeys.isEmpty()) {
            return 0;
        }
        Cms.Config config = a.config;
        java.util.List<Cms.Site> toRemove = new java.util.ArrayList<>();
        for (String sk : siteKeys) {
            Cms.Site s = findSiteByKeyOrId(config, sk);
            if (s != null && !toRemove.contains(s)) toRemove.add(s);
        }
        if (toRemove.isEmpty()) return 0;
        try {
            String key = activeProfileKey(a, config);
            org.json.JSONObject saved = loadSavedProfile(a, config);
            org.json.JSONArray hidden = saved.optJSONArray("removed");
            if (hidden == null) hidden = new org.json.JSONArray();
            java.util.Set<String> hiddenSet = new java.util.LinkedHashSet<>();
            for (int i = 0; i < hidden.length(); i++) {
                String v = hidden.optString(i);
                if (!v.isEmpty()) hiddenSet.add(v);
            }
            recordRemovedSites(a, toRemove);
            for (Cms.Site s : toRemove) {
                hiddenSet.add(s.siteId());
                config.sites.remove(s);
            }
            org.json.JSONArray nextHidden = new org.json.JSONArray();
            for (String id : hiddenSet) nextHidden.put(id);
            saved.put("removed", nextHidden);
            org.json.JSONArray order = new org.json.JSONArray();
            for (Cms.Site s : config.sites) order.put(s.siteId());
            saved.put("order", order);
            a.prefs.edit().putString(key, saved.toString()).apply();
            ensureValidSelectedSite(a, config);
            invalidatePickerCache();
            GlobalSearchScreen.invalidateContext(a);
            return toRemove.size();
        } catch (org.json.JSONException ignored) {
            return 0;
        }
    }

    static java.util.List<String[]> listRemovedSitesProgrammatic(MainActivity a) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        if (a == null || a.config == null || a.prefs == null) return out;
        java.util.LinkedHashMap<String, String> removedMap = mergedRemovedMap(a, a.config);
        for (java.util.Map.Entry<String, String> e : removedMap.entrySet()) {
            out.add(new String[] {e.getKey(), e.getValue()});
        }
        return out;
    }

    static int restoreSitesProgrammatic(MainActivity a, String siteIdOrNullForAll) {
        if (a == null || a.config == null || a.prefs == null) return 0;
        Cms.Config config = a.config;
        int restoredCount = clearRemovedSite(a, config, siteIdOrNullForAll);
        if (restoredCount <= 0) return 0;
        String origin = !config.origin.isEmpty() ? config.origin : a.configOrigin;
        if (config.raw != null && !config.raw.isEmpty()) {
            try {
                Cms.Config fresh = Cms.parseConfig(config.raw, origin);
                applyEdits(a, fresh, origin);
                a.closeEngines();
                a.config = fresh;
                ensureValidSelectedSite(a, fresh);
            } catch (Exception ignored) {
            }
        }
        invalidatePickerCache();
        GlobalSearchScreen.invalidateContext(a);
        return restoredCount;
    }

    static void commitSelectedSiteForCrashGuard(MainActivity a, String siteKey) {
        if (a == null || a.prefs == null) return;
        a.prefs
                .edit()
                .putString(Prefs.SELECTED_SITE, siteKey)
                .putString(Prefs.LOADING_SITE, siteKey)
                .apply();
    }

    static final com.poixtig.kino.core.KinoLanServerRuntime.Session SITE_PERSIST_EXECUTOR =
            com.poixtig.kino.core.KinoLanServerRuntime.openSession("kino-site-persist", 1, 64);
    static final java.util.concurrent.atomic.AtomicLong SITE_PERSIST_SEQ =
            new java.util.concurrent.atomic.AtomicLong(0L);

    static void saveSelectedSiteOnly(MainActivity a, String siteKey) {
        if (a == null || a.prefs == null) return;
        String clean = siteKey == null ? "" : siteKey;
        a.prefs.edit().putString(Prefs.SELECTED_SITE, clean).apply();
        if (a.multiSourceStore != null && a.multiSourceStore.readState().initialized) {
            final TvMultiSourceStore store = a.multiSourceStore;
            SITE_PERSIST_EXECUTOR.execute(
                    () -> {
                        try {
                            String raw = TvMultiSourceStore.extractRawKeyFromStable(clean);
                            String shortId = TvMultiSourceStore.extractShortSubIdFromStable(clean);
                            String subId = "";
                            for (TvMultiSourceStore.SubscriptionRecord r :
                                    store.readState().subscriptions) {
                                if (TvMultiSourceStore.stableShortId(r.id).equals(shortId)) {
                                    subId = r.id;
                                    break;
                                }
                            }
                            store.setCurrentSite(clean, subId, raw);
                        } catch (Throwable ignored) {
                        }
                    });
        }
    }

}
