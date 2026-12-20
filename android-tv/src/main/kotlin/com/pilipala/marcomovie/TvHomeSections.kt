// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import android.content.Context
import java.util.Collections

/**
 * Configurable visibility state for Android TV Home screen sections.
 *
 * Stored in its own dedicated SharedPreferences file (`tv_home_sections_v1`) so [Prefs.KEYS]
 * stays strictly invariant at 46 keys.
 */
internal object TvHomeSections {
    private const val PREF_FILE = "tv_home_sections_v1"
    private const val KEY_HIDDEN = "hidden_section_ids"

    const val ID_HERO: String = "hero"
    const val ID_CONTINUE_WATCHING: String = "continue_watching"
    const val ID_HOT_DRAMAS: String = "hot_dramas"
    const val ID_HOT_MOVIES: String = "hot_movies"
    const val ID_HOT_ANIME: String = "hot_anime"
    const val ID_HOT_VARIETY: String = "hot_variety"
    const val ID_SOURCE_LIBRARY: String = "source_library"

    const val SETTINGS_GROUP_TAG: String = "settings-tv-home-sections"
    const val TOGGLE_TAG_PREFIX: String = "tv-home-section:"

    const val COMPACT_CONTINUE_WATCHING_LIMIT: Int = 2
    const val FULL_ROW_CONTINUE_WATCHING_LIMIT: Int = 14

    internal class SectionSpec(
        @JvmField val id: String,
        @JvmField val title: String,
        @JvmField val description: String
    )

    @JvmField
    val ALL_SPECS: List<SectionSpec> = Collections.unmodifiableList(
        listOf(
            SectionSpec(ID_HERO, "顶部海报推荐", "近期全球热榜电影、剧集、动漫、综艺沉浸推荐"),
            SectionSpec(ID_CONTINUE_WATCHING, "未完待续", "直达上次观看进度；隐藏热剧时自动铺满整行"),
            SectionSpec(ID_HOT_DRAMAS, "近期热剧", "华语与海外近期热播剧集榜单"),
            SectionSpec(ID_HOT_MOVIES, "热门电影", "院线热映与近期全球高分新片"),
            SectionSpec(ID_HOT_ANIME, "热门动漫", "近期热播番剧与国创动画榜单"),
            SectionSpec(ID_HOT_VARIETY, "热门综艺", "近期热门华语与海外综艺榜单"),
            SectionSpec(ID_SOURCE_LIBRARY, "片源片库", "当前订阅源的分类标签与海报墙")
        )
    )

    private val KNOWN_IDS: Set<String> = ALL_SPECS.mapTo(HashSet(ALL_SPECS.size)) { it.id }

    @JvmStatic
    fun settingTag(id: String?): String = TOGGLE_TAG_PREFIX + (id ?: "")

    @JvmStatic
    fun reset(ctx: Context?) {
        if (ctx == null) return
        try {
            ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_HIDDEN)
                .apply()
        } catch (_: Exception) {
        }
    }

    @JvmStatic
    fun isKnownId(id: String?): Boolean = !id.isNullOrEmpty() && id in KNOWN_IDS

    @JvmStatic
    fun parseHiddenIds(raw: String?): Set<String> {
        val out = LinkedHashSet<String>()
        if (raw.isNullOrBlank()) return out
        for (part in raw.split(',')) {
            val trimmed = part.trim()
            if (isKnownId(trimmed)) out.add(trimmed)
        }
        // Safety floor: never allow all sections to be hidden simultaneously.
        if (out.size >= ALL_SPECS.size) {
            out.remove(ID_SOURCE_LIBRARY)
        }
        return out
    }

    @JvmStatic
    fun encodeHiddenIds(hidden: Set<String>?): String {
        if (hidden.isNullOrEmpty()) return ""
        val sb = StringBuilder()
        for (spec in ALL_SPECS) {
            if (spec.id in hidden) {
                if (sb.isNotEmpty()) sb.append(',')
                sb.append(spec.id)
            }
        }
        return sb.toString()
    }

    @JvmStatic
    fun hiddenIds(ctx: Context?): Set<String> {
        if (ctx == null) return emptySet()
        return try {
            val sp = ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
            parseHiddenIds(sp.getString(KEY_HIDDEN, ""))
        } catch (_: Exception) {
            emptySet()
        }
    }

    @JvmStatic
    fun isVisible(ctx: Context?, sectionId: String?): Boolean {
        if (!isKnownId(sectionId)) return true
        return sectionId !in hiddenIds(ctx)
    }

    @JvmStatic
    fun canHide(currentHidden: Set<String>?, sectionId: String?): Boolean {
        if (!isKnownId(sectionId)) return false
        var visibleCount = 0
        for (spec in ALL_SPECS) {
            if (currentHidden == null || spec.id !in currentHidden) {
                visibleCount++
            }
        }
        val currentlyVisible = currentHidden == null || sectionId !in currentHidden
        return !currentlyVisible || visibleCount > 1
    }

    @JvmStatic
    fun setVisible(ctx: Context?, sectionId: String?, visible: Boolean): Boolean {
        if (ctx == null || sectionId == null || !isKnownId(sectionId)) return false
        val hidden = LinkedHashSet(hiddenIds(ctx))
        if (visible) {
            hidden.remove(sectionId)
        } else {
            if (!canHide(hidden, sectionId)) return false
            hidden.add(sectionId)
        }
        try {
            ctx.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_HIDDEN, encodeHiddenIds(hidden))
                .apply()
        } catch (_: Exception) {
        }
        return true
    }

    @JvmStatic
    fun signature(ctx: Context?): String = encodeHiddenIds(hiddenIds(ctx))

    @JvmStatic
    fun visibleCount(ctx: Context?): Int {
        val hidden = hiddenIds(ctx)
        var count = 0
        for (spec in ALL_SPECS) {
            if (spec.id !in hidden) count++
        }
        return count
    }

    @JvmStatic
    fun summaryLabel(ctx: Context?): String = "已开启 ${visibleCount(ctx)}/${ALL_SPECS.size} 个板块"

    @JvmStatic
    fun shouldExpandContinueWatchingFullRow(
        continueWatchingVisible: Boolean,
        hotDramasVisible: Boolean,
        hasHotDramas: Boolean
    ): Boolean = continueWatchingVisible && (!hotDramasVisible || !hasHotDramas)

    @JvmStatic
    fun maxContinueWatchingCards(fullRow: Boolean): Int =
        if (fullRow) FULL_ROW_CONTINUE_WATCHING_LIMIT else COMPACT_CONTINUE_WATCHING_LIMIT
}
