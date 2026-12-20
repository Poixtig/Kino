package com.pilipala.marcomovie;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java user preferences for Live TV (favorite channels, hidden/blocked groups, custom channel
 * ordering, channel filtering, and virtual group synthesis). Stored in dedicated {@link
 * SharedPreferences} ({@value #ORDER_PREF_FILE}) for ordering so {@link Prefs#KEYS} stays invariant.
 */
final class LivePreferences {
    static final String FAVORITES_GROUP_NAME = "★ 收藏频道";
    static final String SEARCH_GROUP_NAME = "搜索结果";
    static final String ORDER_PREF_FILE = "live_channel_order";
    static final String KEY_GROUP_ORDERS_JSON = "group_orders_v1";

    static final String ORDER_UP = "up";
    static final String ORDER_DOWN = "down";
    static final String ORDER_TOP = "top";
    static final String ORDER_BOTTOM = "bottom";
    static final String ORDER_RESET = "reset";

    static String stripChannelSpecTags(String rawName) {
        return KinoLivePreferencesCodecSupport.stripChannelSpecTags(rawName);
    }

    static List<String> extractChannelSpecTags(String rawName) {
        return KinoLivePreferencesCodecSupport.extractChannelSpecTags(rawName);
    }

    private LivePreferences() {}

    static String channelFavoriteKey(LiveCatalog.Channel channel) {
        return LiveSession.channelFavoriteKey(channel);
    }

    static String channelFavoriteKey(String channelName) {
        return LiveSession.channelFavoriteKey(channelName);
    }

    static String channelOrderBaseKey(LiveCatalog.Channel channel) {
        return LiveSession.channelOrderBaseKey(channel);
    }

    static List<String> assignGroupChannelKeys(List<LiveCatalog.Channel> channels) {
        return LiveSession.assignGroupChannelKeys(channels);
    }

    static String channelOrderKeyAt(List<LiveCatalog.Channel> channels, int index) {
        if (channels == null || index < 0 || index >= channels.size()) return "";
        List<String> keys = assignGroupChannelKeys(channels);
        return index < keys.size() ? keys.get(index) : "";
    }

    static Map<String, List<String>> readGroupOrders(String rawJson) {
        return KinoLivePreferencesCodecSupport.readGroupOrders(rawJson);
    }

    static String serializeGroupOrders(Map<String, List<String>> orders) {
        return KinoLivePreferencesCodecSupport.serializeGroupOrders(orders);
    }

    static Map<String, List<String>> loadGroupOrders(Context ctx) {
        if (ctx == null) return Collections.emptyMap();
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            return readGroupOrders(sp.getString(KEY_GROUP_ORDERS_JSON, "{}"));
        } catch (Exception ignored) {
            return Collections.emptyMap();
        }
    }

    static void saveGroupOrders(Context ctx, Map<String, List<String>> orders) {
        if (ctx == null) return;
        try {
            SharedPreferences sp = ctx.getSharedPreferences(ORDER_PREF_FILE, Context.MODE_PRIVATE);
            if (orders == null || orders.isEmpty()) {
                sp.edit().remove(KEY_GROUP_ORDERS_JSON).apply();
            } else {
                sp.edit().putString(KEY_GROUP_ORDERS_JSON, serializeGroupOrders(orders)).apply();
            }
        } catch (Exception ignored) {
        }
    }

    static List<LiveCatalog.Channel> applyGroupChannelOrder(
            List<LiveCatalog.Channel> channels, List<String> customOrder) {
        return LiveSession.applyGroupChannelOrder(channels, customOrder);
    }

    static Map<String, List<String>> reorderChannelInGroup(
            Map<String, List<String>> currentOrders,
            String groupName,
            List<LiveCatalog.Channel> displayedChannels,
            int index,
            String op) {
        return KinoLivePreferencesCodecSupport.reorderChannelInGroup(
                currentOrders, groupName, displayedChannels, index, op);
    }

    static int reorderChannel(
            Context ctx,
            String groupName,
            List<LiveCatalog.Channel> displayedChannels,
            int index,
            String op) {
        Map<String, List<String>> current = loadGroupOrders(ctx);
        Map<String, List<String>> updated =
                reorderChannelInGroup(current, groupName, displayedChannels, index, op);
        saveGroupOrders(ctx, updated);
        if (displayedChannels == null || displayedChannels.isEmpty()) return 0;
        int last = displayedChannels.size() - 1;
        if (ORDER_UP.equals(op)) return Math.max(0, index - 1);
        if (ORDER_DOWN.equals(op)) return Math.min(last, index + 1);
        if (ORDER_TOP.equals(op)) return 0;
        if (ORDER_BOTTOM.equals(op)) return last;
        return Math.max(0, Math.min(last, index));
    }

    static boolean setGroupCustomOrderKeys(
            Context ctx, String groupName, List<String> orderedKeys) {
        String gKey = groupName == null ? "" : groupName.trim();
        if (ctx == null || gKey.isEmpty() || SEARCH_GROUP_NAME.equals(gKey)) return false;
        Map<String, List<String>> current =
                new LinkedHashMap<String, List<String>>(loadGroupOrders(ctx));
        List<String> clean = KinoLivePreferencesCodecSupport.cleanDistinctKeys(orderedKeys);
        if (clean.isEmpty()) current.remove(gKey);
        else current.put(gKey, clean);
        saveGroupOrders(ctx, current);
        return true;
    }

    static Set<String> readStringSet(String rawJson) {
        return KinoLivePreferencesCodecSupport.readStringSet(rawJson);
    }

    static String serializeStringSet(Set<String> items) {
        return KinoLivePreferencesCodecSupport.serializeStringSet(items);
    }

    static boolean isFavorite(Set<String> favorites, LiveCatalog.Channel channel) {
        if (favorites == null || favorites.isEmpty() || channel == null) return false;
        String key = channelFavoriteKey(channel);
        return !key.isEmpty() && favorites.contains(key);
    }

    static Set<String> toggleFavorite(Set<String> current, String channelName) {
        return KinoLivePreferencesCodecSupport.toggleFavorite(current, channelName);
    }

    static Set<String> toggleBlockedGroup(Set<String> current, String groupName) {
        return KinoLivePreferencesCodecSupport.toggleBlockedGroup(current, groupName);
    }

    static Set<String> loadFavorites(MainActivity a) {
        if (a == null || a.prefs == null) return Collections.emptySet();
        return readStringSet(a.prefs.getString(Prefs.LIVE_FAVORITE_CHANNELS, "[]"));
    }

    static boolean toggleFavorite(MainActivity a, LiveCatalog.Channel channel) {
        if (a == null || a.prefs == null || channel == null) return false;
        Set<String> cur = loadFavorites(a);
        Set<String> next = toggleFavorite(cur, channel.name);
        a.prefs.edit().putString(Prefs.LIVE_FAVORITE_CHANNELS, serializeStringSet(next)).apply();
        return isFavorite(next, channel);
    }

    static Set<String> loadBlockedGroups(MainActivity a) {
        if (a == null || a.prefs == null) return Collections.emptySet();
        return readStringSet(a.prefs.getString(Prefs.LIVE_BLOCKED_GROUPS, "[]"));
    }

    static boolean toggleBlockedGroup(MainActivity a, String groupName) {
        if (a == null || a.prefs == null || groupName == null) return false;
        Set<String> cur = loadBlockedGroups(a);
        Set<String> next = toggleBlockedGroup(cur, groupName);
        a.prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, serializeStringSet(next)).apply();
        return next.contains(groupName.trim());
    }

    static void clearBlockedGroups(MainActivity a) {
        if (a == null || a.prefs == null) return;
        a.prefs.edit().putString(Prefs.LIVE_BLOCKED_GROUPS, "[]").apply();
    }

    /**
     * Applies blocked-group filtering, search filtering, custom per-group ordering, and
     * favorite-group synthesis (preserving user insertion/custom order) without mutating the
     * original cached {@link LiveCatalog.Catalog}.
     */
    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery) {
        return buildDisplayGroups(raw, favorites, blockedGroups, searchQuery, null);
    }

    static List<LiveCatalog.Group> buildDisplayGroups(
            LiveCatalog.Catalog raw,
            Set<String> favorites,
            Set<String> blockedGroups,
            String searchQuery,
            Map<String, List<String>> groupOrders) {
        return LiveSession.buildDisplayGroups(
                raw, favorites, blockedGroups, searchQuery, groupOrders);
    }

    static LiveSession openSession(
            MainActivity a, LiveCatalog.Source source, LiveCatalog.Catalog catalog) {
        return new LiveSession(
                source, catalog, loadFavorites(a), loadBlockedGroups(a), loadGroupOrders(a));
    }

    static LiveSession openSessionForChannel(
            MainActivity a,
            LiveCatalog.Source source,
            LiveCatalog.Catalog catalog,
            LiveCatalog.Channel channel) {
        return LiveSession.forChannel(
                source,
                catalog,
                channel,
                loadFavorites(a),
                loadBlockedGroups(a),
                loadGroupOrders(a));
    }

    static void refreshSession(MainActivity a, LiveSession session) {
        if (a == null || session == null) return;
        session.refresh(loadFavorites(a), loadBlockedGroups(a), loadGroupOrders(a));
    }

    /** Resolves preferred initial live source index honoring the user's last selected source. */
    static int resolveInitialSourceIndex(List<LiveCatalog.Source> sources, String lastSourceUrl) {
        return KinoLivePreferencesCodecSupport.resolveInitialSourceIndex(sources, lastSourceUrl);
    }

    /** Computes EPG current programme progress in [0f, 1f], or -1f when unavailable. */
    static float computeEpgProgress(long startMs, long stopMs, long nowMs) {
        return KinoLivePreferencesCodecSupport.computeEpgProgress(startMs, stopMs, nowMs);
    }

    /** Extracts crisp 2–4 char channel badge monogram when a channel has no tvg-logo. */
    static String channelMonogram(String channelName) {
        return KinoLivePreferencesCodecSupport.channelMonogram(channelName);
    }
}
