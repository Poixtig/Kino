// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino
import com.poixtig.kino.source.KinoSourceKeyCodec

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.LinkedHashMap
import java.util.LinkedHashSet
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Pattern

/**
 * TV-owned persistent multi-subscription manager with deterministic, order-independent stable site
 * identities.
 *
 * Solves cross-source site-key drift when multiple subscriptions contain colliding site keys or
 * names (e.g., two subscriptions both defining `key="same"`). Each subscription owns a permanent
 * `id`; every emitted site receives `rawKey + "::" + shortId(sub.id)`, so enabling, disabling,
 * reordering, restarting, or refreshing subscriptions never mutates another subscription's site
 * keys or corrupts WatchHistory / Favorites targets.
 */
class TvMultiSourceStore(configDirectory: File) {

    class SubscriptionRecord {
        @JvmField var id: String = ""
        @JvmField var libraryEntryId: String = ""
        @JvmField var name: String = ""
        @JvmField var origin: String = ""
        @JvmField var enabled: Boolean = false
        @JvmField val disabledSiteKeys: LinkedHashSet<String> = LinkedHashSet()
        @JvmField var lastError: String = ""
        @JvmField var lastUpdated: Long = 1L
        @JvmField var totalSiteCount: Int = 0
        @JvmField var loadedSiteCount: Int = 0

        fun copy(): SubscriptionRecord {
            val c = SubscriptionRecord()
            c.id = id
            c.libraryEntryId = libraryEntryId
            c.name = name
            c.origin = origin
            c.enabled = enabled
            c.disabledSiteKeys.addAll(disabledSiteKeys)
            c.lastError = lastError
            c.lastUpdated = lastUpdated
            c.totalSiteCount = totalSiteCount
            c.loadedSiteCount = loadedSiteCount
            return c
        }

        @Throws(Exception::class)
        fun toJson(): JSONObject {
            val disabledArr = JSONArray()
            for (k in disabledSiteKeys) {
                if (k.isNotEmpty()) disabledArr.put(k)
            }
            return JSONObject()
                .put("id", id)
                .put("libraryEntryId", libraryEntryId)
                .put("name", name)
                .put("origin", origin)
                .put("enabled", enabled)
                .put("disabledSiteKeys", disabledArr)
                .put("lastError", lastError)
                .put("lastUpdated", maxOf(1L, lastUpdated))
                .put("totalSiteCount", maxOf(0, totalSiteCount))
                .put("loadedSiteCount", maxOf(0, loadedSiteCount))
        }

        companion object {
            @JvmStatic
            fun fromJson(obj: JSONObject): SubscriptionRecord {
                val r = SubscriptionRecord()
                r.id = obj.optString("id", "").trim()
                r.libraryEntryId = obj.optString("libraryEntryId", "").trim()
                r.name = obj.optString("name", "").trim()
                r.origin = obj.optString("origin", "").trim()
                r.enabled = obj.optBoolean("enabled", false)
                r.lastError = obj.optString("lastError", "").trim()
                r.lastUpdated = maxOf(1L, obj.optLong("lastUpdated", 1L))
                r.totalSiteCount = maxOf(0, obj.optInt("totalSiteCount", 0))
                r.loadedSiteCount = maxOf(0, obj.optInt("loadedSiteCount", 0))
                val arr = obj.optJSONArray("disabledSiteKeys")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val k = arr.optString(i, "").trim()
                        if (k.isNotEmpty()) r.disabledSiteKeys.add(k)
                    }
                }
                return r
            }
        }
    }

    class AliasTarget(
        subscriptionId: String?,
        rawSiteKey: String?,
        stableSiteKey: String?
    ) {
        @JvmField val subscriptionId: String = subscriptionId ?: ""
        @JvmField val rawSiteKey: String = rawSiteKey ?: ""
        @JvmField val stableSiteKey: String = stableSiteKey ?: ""

        @Throws(Exception::class)
        fun toJson(): JSONObject =
            JSONObject()
                .put("subscriptionId", subscriptionId)
                .put("rawSiteKey", rawSiteKey)
                .put("stableSiteKey", stableSiteKey)

        companion object {
            @JvmStatic
            fun fromJson(o: JSONObject?): AliasTarget? {
                if (o == null) return null
                val subId = o.optString("subscriptionId", "").trim()
                val raw = o.optString("rawSiteKey", "").trim()
                var stable = o.optString("stableSiteKey", "").trim()
                if (subId.isEmpty() || raw.isEmpty()) return null
                if (stable.isEmpty()) stable = stableSiteKey(subId, raw)
                return AliasTarget(subId, raw, stable)
            }
        }
    }

    class State {
        @JvmField var version: Int = SCHEMA_VERSION
        @JvmField var initialized: Boolean = false
        @JvmField var revision: Long = 1L
        @JvmField var currentSubscriptionId: String = ""
        @JvmField var currentRawSiteKey: String = ""
        @JvmField var currentStableSiteKey: String = ""
        @JvmField val subscriptions: MutableList<SubscriptionRecord> = ArrayList()
        @JvmField val legacyAliases: LinkedHashMap<String, AliasTarget> = LinkedHashMap()

        fun copy(): State {
            val s = State()
            s.version = version
            s.initialized = initialized
            s.revision = revision
            s.currentSubscriptionId = currentSubscriptionId
            s.currentRawSiteKey = currentRawSiteKey
            s.currentStableSiteKey = currentStableSiteKey
            for (r in subscriptions) s.subscriptions.add(r.copy())
            s.legacyAliases.putAll(legacyAliases)
            return s
        }

        fun enabledCount(): Int {
            var n = 0
            for (r in subscriptions) if (r.enabled) n++
            return n
        }

        fun findById(id: String?): SubscriptionRecord? {
            if (id.isNullOrEmpty()) return null
            for (r in subscriptions) {
                if (id == r.id) return r
            }
            return null
        }

        fun findByOrigin(origin: String?): SubscriptionRecord? {
            if (origin.isNullOrBlank()) return null
            val clean = origin.trim()
            for (r in subscriptions) {
                if (clean == r.origin) return r
            }
            return null
        }

        fun findByLibraryEntryId(entryId: String?): SubscriptionRecord? {
            if (entryId.isNullOrEmpty()) return null
            for (r in subscriptions) {
                if (entryId == r.libraryEntryId) return r
            }
            return null
        }

        @Throws(Exception::class)
        fun toJson(): JSONObject {
            val subs = JSONArray()
            for (r in subscriptions) subs.put(r.toJson())
            val aliases = JSONObject()
            for ((k, v) in legacyAliases) {
                if (k.isNotEmpty()) {
                    aliases.put(k, v.toJson())
                }
            }
            return JSONObject()
                .put("version", version)
                .put("initialized", initialized)
                .put("revision", revision)
                .put("currentSubscriptionId", currentSubscriptionId)
                .put("currentRawSiteKey", currentRawSiteKey)
                .put("currentStableSiteKey", currentStableSiteKey)
                .put("subscriptions", subs)
                .put("legacyAliases", aliases)
        }

        companion object {
            @JvmStatic
            fun fromJson(obj: JSONObject?): State {
                val s = State()
                if (obj == null) return s
                s.version = obj.optInt("version", SCHEMA_VERSION)
                s.initialized = obj.optBoolean("initialized", false)
                s.revision = maxOf(1L, obj.optLong("revision", 1L))
                s.currentSubscriptionId = obj.optString("currentSubscriptionId", "").trim()
                s.currentRawSiteKey = obj.optString("currentRawSiteKey", "").trim()
                s.currentStableSiteKey = obj.optString("currentStableSiteKey", "").trim()
                val subs = obj.optJSONArray("subscriptions")
                if (subs != null) {
                    for (i in 0 until subs.length()) {
                        val item = subs.optJSONObject(i) ?: continue
                        val r = SubscriptionRecord.fromJson(item)
                        if (r.id.isNotEmpty()) s.subscriptions.add(r)
                    }
                }
                val aliases = obj.optJSONObject("legacyAliases")
                if (aliases != null) {
                    val it = aliases.keys()
                    while (it.hasNext()) {
                        val k = it.next()
                        val t = AliasTarget.fromJson(aliases.optJSONObject(k))
                        if (!k.isNullOrEmpty() && t != null) {
                            s.legacyAliases[k] = t
                        }
                    }
                }
                return s
            }
        }
    }

    class EffectiveBuild(
        @JvmField val config: Cms.Config,
        effectiveOrigin: String?,
        resolvedCurrentSiteKey: String?,
        resolvedCurrentSubscriptionId: String?,
        @JvmField val enabledSubscriptionCount: Int,
        @JvmField val totalSubscriptionCount: Int,
        @JvmField val revision: Long,
        @JvmField val stale: Boolean,
        stableKeyToSubscriptionId: Map<String, String>,
        stableKeyToRawKey: Map<String, String>
    ) {
        @JvmField val effectiveOrigin: String = effectiveOrigin ?: ""
        @JvmField val resolvedCurrentSiteKey: String = resolvedCurrentSiteKey ?: ""
        @JvmField val resolvedCurrentSubscriptionId: String = resolvedCurrentSubscriptionId ?: ""
        @JvmField val stableKeyToSubscriptionId: Map<String, String> =
            Collections.unmodifiableMap(LinkedHashMap(stableKeyToSubscriptionId))
        @JvmField val stableKeyToRawKey: Map<String, String> =
            Collections.unmodifiableMap(LinkedHashMap(stableKeyToRawKey))

        constructor(
            config: Cms.Config,
            effectiveOrigin: String?,
            resolvedCurrentSiteKey: String?,
            resolvedCurrentSubscriptionId: String?,
            enabledSubscriptionCount: Int,
            totalSubscriptionCount: Int,
            revision: Long,
            stableKeyToSubscriptionId: Map<String, String>,
            stableKeyToRawKey: Map<String, String>
        ) : this(
            config,
            effectiveOrigin,
            resolvedCurrentSiteKey,
            resolvedCurrentSubscriptionId,
            enabledSubscriptionCount,
            totalSubscriptionCount,
            revision,
            false,
            stableKeyToSubscriptionId,
            stableKeyToRawKey
        )
    }

    class SiteResolution(
        @JvmField val status: Int,
        @JvmField val activeSite: Cms.Site?,
        @JvmField val subscription: SubscriptionRecord?,
        rawSiteKey: String?,
        stableSiteKey: String?,
        siteName: String?,
        candidates: List<Candidate>?
    ) {
        class Candidate(
            @JvmField val subscription: SubscriptionRecord,
            @JvmField val rawSiteKey: String,
            @JvmField val stableSiteKey: String,
            @JvmField val siteName: String,
            @JvmField val siteDisabled: Boolean
        )

        @JvmField val rawSiteKey: String = rawSiteKey ?: ""
        @JvmField val stableSiteKey: String = stableSiteKey ?: ""
        @JvmField val siteName: String = siteName ?: ""
        @JvmField val candidates: List<Candidate> =
            if (candidates == null) Collections.emptyList()
            else Collections.unmodifiableList(ArrayList(candidates))

        companion object {
            const val STATUS_ENABLED: Int = 0
            const val STATUS_DISABLED_SUBSCRIPTION: Int = 1
            const val STATUS_DISABLED_SITE: Int = 2
            const val STATUS_AMBIGUOUS: Int = 3
            const val STATUS_MISSING: Int = 4
        }
    }

    fun interface SiteAvailability {
        fun isAvailable(config: Cms.Config?, site: Cms.Site?): Boolean
    }

    // Keep verification scoped to a single build. Reuse a body only when both the file identity
    // and its expected digest still match the newly captured library index. Cap retained raw text
    // so large subscriptions continue to be loaded one at a time on 32-bit televisions.
    class VerifiedBodies {
        @JvmField val texts: MutableMap<String, String> = HashMap()
        @JvmField var characters: Int = 0

        fun remember(entry: ConfigLibrary.Entry, raw: String) {
            if (raw.length > 512 * 1024 - characters) return
            texts["${entry.id}:${entry.digest}"] = raw
            characters += raw.length
        }

        @Throws(Exception::class)
        fun read(library: ConfigLibrary, entry: ConfigLibrary.Entry): String {
            val raw = texts.remove("${entry.id}:${entry.digest}")
            return raw ?: library.raw(entry)
        }
    }

    class WarehouseOption(
        @JvmField val kind: Int,
        subscriptionId: String?,
        subscriptionName: String?,
        warehouseRoot: String?,
        depotName: String?,
        depotUrl: String?,
        @JvmField val current: Boolean,
        @JvmField val enabled: Boolean,
        siteCount: Int
    ) {
        @JvmField val subscriptionId: String = subscriptionId ?: ""
        @JvmField val subscriptionName: String = subscriptionName ?: ""
        @JvmField val warehouseRoot: String = warehouseRoot ?: ""
        @JvmField val depotName: String = depotName ?: ""
        @JvmField val depotUrl: String = depotUrl ?: ""
        @JvmField val siteCount: Int = maxOf(0, siteCount)

        fun displayLabel(): String {
            if (kind == KIND_DEPOT) {
                val d = if (depotName.isEmpty()) depotUrl else depotName
                if (subscriptionName.isNotEmpty() && subscriptionName != d) {
                    return "$subscriptionName · $d"
                }
                return d
            }
            return if (subscriptionName.isEmpty()) subscriptionId else subscriptionName
        }

        companion object {
            const val KIND_SUBSCRIPTION: Int = 0
            const val KIND_DEPOT: Int = 1
        }
    }

    private class LoadedSub(
        val rec: SubscriptionRecord,
        parsed: Cms.Config,
        rawRoot: JSONObject
    ) {
        val spider: String = parsed.spider ?: ""
        val warehouse: String = parsed.warehouse ?: ""
        val depots: JSONArray? = parsed.depots
        val rawParses: JSONArray? = rawRoot.optJSONArray("parses")
        val rawRules: JSONArray? = rawRoot.optJSONArray("rules")
        val rawAds: JSONArray? = rawRoot.optJSONArray("ads")
        val rawLives: Any? = rawRoot.opt("lives")
        val keptSites: MutableList<Cms.Site> = ArrayList()
        val keptRawKeys: MutableList<String> = ArrayList()
        val keptRawSites: MutableList<JSONObject?> = ArrayList()
        val allRawKeys: MutableSet<String> = HashSet()
        var realVodSiteCount: Int = 0

        init {
            val arr = rawRoot.optJSONArray("sites")
            val rawSites = ArrayList<JSONObject>(arr?.length() ?: 0)
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i)
                    if (o != null) rawSites.add(o)
                }
            }
            for (i in 0 until parsed.sites.size) {
                val site = parsed.sites[i]
                if (site == null || site.key.isNullOrEmpty()) continue
                if ("live-only-placeholder" == site.key || "csp_LivePlaceholder" == site.api) {
                    continue
                }
                realVodSiteCount++
                val normalizedRawKey = stripOwnStableSuffix(rec.id, site.key)
                allRawKeys.add(normalizedRawKey)
                if (rec.disabledSiteKeys.contains(normalizedRawKey) ||
                    rec.disabledSiteKeys.contains(site.key)
                ) {
                    continue
                }
                keptSites.add(site)
                keptRawKeys.add(normalizedRawKey)
                keptRawSites.add(if (i < rawSites.size) rawSites[i] else null)
            }
        }
    }

    @JvmField val directory: File = File(configDirectory, "subscriptions")
    @JvmField val stateFile: File = File(directory, STATE_FILENAME)
    private var cachedState: State? = null
    @JvmField val recoveryHints: MutableMap<String, String> = ConcurrentHashMap()

    fun recoveryHintFor(subId: String?): String {
        if (subId.isNullOrEmpty()) return ""
        return recoveryHints[subId] ?: ""
    }

    fun invalidateCache() {
        synchronized(LOCK) {
            cachedState = null
        }
    }

    fun readState(): State {
        val configDir = directory.parentFile
        if (ConfigLibrary.isRestoreActiveInProcess(configDir)) {
            val f = ConfigLibrary.resolveLiveOrOldSnapshotForRead(
                configDir, stateFile, "old-state.json", true
            )
            if (f == null || !f.exists()) return State()
            return try {
                State.fromJson(JSONObject(readText(f, 2 * 1024 * 1024)))
            } catch (_: Throwable) {
                State()
            }
        }
        synchronized(LOCK) {
            cachedState?.let { return it.copy() }
            ConfigLibrary.recoverInterruptedRestoreIfNeeded(configDir)
            var f = stateFile
            val bak = File(directory, "$STATE_FILENAME.bak")
            if (!f.exists() && bak.exists()) {
                f = bak
            }
            if (!f.exists()) {
                val empty = State()
                cachedState = empty
                return empty.copy()
            }
            return try {
                val raw = readText(f, 2 * 1024 * 1024)
                val parsed = State.fromJson(JSONObject(raw))
                cachedState = parsed
                parsed.copy()
            } catch (_: Throwable) {
                val empty = State()
                cachedState = empty
                empty.copy()
            }
        }
    }

    fun currentRevision(): Long = readState().revision

    @Throws(IOException::class)
    fun saveState(next: State?) {
        synchronized(LOCK) {
            if (next == null) throw IOException("多源状态为空")
            val copy = next.copy()
            val curCached = cachedState
            if (curCached != null && copy.revision < curCached.revision) {
                // Monotonic revision invariant: never allow an older snapshot to regress disk state.
                return
            }
            copy.version = SCHEMA_VERSION
            val encoded = try {
                copy.toJson().toString()
            } catch (e: Exception) {
                throw IOException("序列化多源状态失败: ${e.message}", e)
            }
            writeAtomic(stateFile, encoded)
            cachedState = copy
        }
    }

    /** Exports current multi-source state for backup archives (preserving enabled/disabled switches). */
    fun exportStateJson(): JSONObject? =
        try {
            exportStateJsonStrict()
        } catch (_: Throwable) {
            null
        }

    /**
     * Strict export for backup creation: throws when the persisted state file is unreadable or
     * malformed rather than silently omitting multi-source state from a backup.
     */
    @Throws(Exception::class)
    fun exportStateJsonStrict(): JSONObject? {
        ConfigLibrary.recoverInterruptedRestoreIfNeeded(directory.parentFile)
        synchronized(LOCK) {
            var f = stateFile
            val bak = File(directory, "$STATE_FILENAME.bak")
            if (!f.exists() && bak.exists()) {
                f = bak
            }
            if (!f.exists()) {
                val cur = cachedState
                return if (cur != null && cur.initialized) cur.toJson() else null
            }
            val raw = readText(f, 2 * 1024 * 1024)
            val obj = JSONObject(raw)
            val validated = validateBackupStateJson(obj)
            cachedState = validated
            return if (validated.initialized) validated.toJson() else null
        }
    }

    /** Prepares validated restored state against staged library entries WITHOUT mutating disk. */
    @Throws(Exception::class)
    fun prepareBackupRestore(
        stagedEntries: List<ConfigLibrary.Entry>?,
        stateJson: JSONObject?
    ): State {
        synchronized(LOCK) {
            val restored = validateBackupStateJson(stateJson)
            if (!restored.initialized) return readState()
            val current = readState()
            val libEntries = stagedEntries ?: Collections.emptyList()
            for (r in restored.subscriptions) {
                val entry = findLibraryEntry(libEntries, r)
                    ?: throw IOException("备份中的多源订阅缺少对应正文：${if (r.name.isEmpty()) r.id else r.name}")
                r.libraryEntryId = entry.id
            }
            restored.version = SCHEMA_VERSION
            restored.revision = maxOf(restored.revision, current.revision + 1L)
            restored.initialized = true
            return restored
        }
    }

    /** Restores multi-source state from a backup archive after ConfigLibrary entries are restored. */
    @Throws(Exception::class)
    fun restoreFromBackup(library: ConfigLibrary?, stateJson: JSONObject?): State {
        synchronized(LOCK) {
            val restored = validateBackupStateJson(stateJson)
            if (!restored.initialized) return readState()
            val current = readState()
            val libEntries = library?.entries() ?: Collections.emptyList()
            for (r in restored.subscriptions) {
                val entry = findLibraryEntry(libEntries, r)
                if (entry != null) {
                    r.libraryEntryId = entry.id
                }
            }
            restored.revision = maxOf(restored.revision, current.revision + 1L)
            restored.initialized = true
            saveState(restored)
            return restored.copy()
        }
    }

    fun tryRecoverDamagedSubscriptionRaw(library: ConfigLibrary?, rec: SubscriptionRecord?): Boolean =
        TvMultiSourceRecoveryAndAliasSupport.tryRecoverDamagedSubscriptionRaw(this, library, rec)

    fun recoverDamagedSubscriptionsIfAny(library: ConfigLibrary?): Boolean =
        TvMultiSourceRecoveryAndAliasSupport.recoverDamagedSubscriptionsIfAny(this, library)

    /**
     * One-time safe upgrade migration from legacy single-source or merged-config installations.
     */
    @Throws(Exception::class)
    fun ensureMigrated(
        library: ConfigLibrary?,
        activeRaw: String?,
        activeOrigin: String?,
        activeSelectedKey: String?
    ): State {
        synchronized(LOCK) {
            val st = readState()
            val libEntries = library?.entries() ?: Collections.emptyList()
            if (st.initialized) {
                val changed = syncLibraryEntriesLocked(st, libEntries, false)
                if (changed) {
                    st.revision++
                    saveState(st)
                }
                recoverDamagedSubscriptionsIfAny(library)
                return readState()
            }

            // First-time upgrade migration
            for (e in libEntries) {
                if (e == null) continue
                // Skip old synthetic merged entries from becoming standalone cards unless needed
                if (SubscriptionManager.isMergedOrigin(e.origin)) continue
                st.subscriptions.add(recordFromLibraryEntry(e, false))
            }

            val cleanActiveRaw = activeRaw?.trim() ?: ""
            val cleanActiveOrigin = activeOrigin?.trim() ?: ""
            val cleanSelected = activeSelectedKey?.trim() ?: ""

            if (cleanActiveRaw.isNotEmpty()) {
                val multiMeta = SubscriptionManager.readMultiSourceMeta(cleanActiveRaw)
                if (SubscriptionManager.isMergedOrigin(cleanActiveOrigin) || multiMeta.size >= 2) {
                    migrateLegacyMergedLocked(st, library, cleanActiveRaw, cleanSelected, multiMeta)
                } else {
                    migrateLegacySingleLocked(
                        st, library, cleanActiveRaw, cleanActiveOrigin, cleanSelected
                    )
                }
            }

            st.initialized = true
            st.revision = maxOf(1L, st.revision + 1L)
            saveState(st)
            recoverDamagedSubscriptionsIfAny(library)
            return readState()
        }
    }

    @Throws(Exception::class)
    private fun migrateLegacySingleLocked(
        st: State,
        library: ConfigLibrary?,
        activeRaw: String,
        activeOrigin: String,
        activeSelectedKey: String
    ) {
        var matched: SubscriptionRecord? = null
        if (activeOrigin.isNotEmpty()) {
            matched = st.findByOrigin(activeOrigin)
        }
        if (matched == null) {
            val activeLibId = ConfigLibrary.identity(activeOrigin, activeRaw)
            matched = st.findByLibraryEntryId(activeLibId)
        }
        if (matched == null && library != null) {
            val parsed = Cms.parseConfig(activeRaw, activeOrigin)
            val name = deriveFriendlyName(activeOrigin, parsed, "当前本地配置")
            val saved = library.remember(activeRaw, activeOrigin, name, activeSelectedKey)
            matched = recordFromLibraryEntry(saved, true)
            st.subscriptions.add(0, matched)
        }
        if (matched != null) {
            matched.enabled = true
            try {
                val parsed = Cms.parseConfig(activeRaw, activeOrigin)
                matched.totalSiteCount = parsed.sites.size
                matched.loadedSiteCount = parsed.sites.size
                for (site in parsed.sites) {
                    if (site == null || site.key.isNullOrEmpty()) continue
                    val stable = stableSiteKey(matched.id, site.key)
                    st.legacyAliases[site.key] = AliasTarget(matched.id, site.key, stable)
                }
                if (activeSelectedKey.isNotEmpty()) {
                    val at = st.legacyAliases[activeSelectedKey]
                    if (at != null) {
                        st.currentSubscriptionId = at.subscriptionId
                        st.currentRawSiteKey = at.rawSiteKey
                        st.currentStableSiteKey = at.stableSiteKey
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    @Throws(Exception::class)
    private fun migrateLegacyMergedLocked(
        st: State,
        library: ConfigLibrary?,
        activeRaw: String,
        activeSelectedKey: String,
        multiMeta: List<SubscriptionManager.MultiSourceMeta>
    ) {
        val matchedMembers = ArrayList<SubscriptionRecord>()
        var allMatched = multiMeta.isNotEmpty()
        val usedLegacyKeys = HashSet<String>()
        val cachedEntries = library?.entries()
        for (i in multiMeta.indices) {
            val m = multiMeta[i]
            var rec: SubscriptionRecord? = null
            if (m.url.isNotEmpty()) {
                rec = st.findByOrigin(m.url)
            }
            if (rec == null && m.name.isNotEmpty()) {
                var byUniqueName: SubscriptionRecord? = null
                var hits = 0
                for (cand in st.subscriptions) {
                    if (m.name == cand.name) {
                        byUniqueName = cand
                        hits++
                    }
                }
                if (hits == 1) rec = byUniqueName
            }
            if (rec == null) {
                allMatched = false
                continue
            }
            rec.enabled = true
            matchedMembers.add(rec)

            // Reproduce exact legacy SubscriptionManager.mergeSources key assignment for aliases!
            if (library != null) {
                val entry = findLibraryEntry(cachedEntries, rec)
                if (entry != null) {
                    try {
                        val memberRaw = library.raw(entry)
                        val memberCfg = Cms.parseConfig(memberRaw, rec.origin)
                        val originTag =
                            if (rec.origin.isEmpty()) "local:${m.name}:$i" else rec.origin
                        val oldShort6 = ConfigLibrary.hash(originTag).substring(0, 6)
                        rec.totalSiteCount = memberCfg.sites.size
                        for (site in memberCfg.sites) {
                            if (site == null || site.key.isNullOrEmpty()) continue
                            var legacyKey = site.key
                            if (!usedLegacyKeys.add(legacyKey)) {
                                legacyKey = "${site.key}__$oldShort6"
                                var dup = 2
                                while (!usedLegacyKeys.add(legacyKey)) {
                                    legacyKey = "${site.key}__${oldShort6}_${dup++}"
                                }
                            }
                            val stable = stableSiteKey(rec.id, site.key)
                            st.legacyAliases[legacyKey] = AliasTarget(rec.id, site.key, stable)
                        }
                    } catch (_: Throwable) {
                        allMatched = false
                    }
                } else {
                    allMatched = false
                }
            }
        }

        // Preserve working snapshot when any legacy merged member was missing/unidentifiable!
        if (!allMatched && library != null) {
            for (r in matchedMembers) r.enabled = false
            val snapCfg = Cms.parseConfig(activeRaw, "")
            val snapName = "已升级合并快照"
            val saved = library.remember(activeRaw, "", snapName, activeSelectedKey)
            val snapRec = recordFromLibraryEntry(saved, true)
            snapRec.totalSiteCount = snapCfg.sites.size
            snapRec.loadedSiteCount = snapCfg.sites.size
            st.subscriptions.add(0, snapRec)
            for (site in snapCfg.sites) {
                if (site == null || site.key.isNullOrEmpty()) continue
                val stable = stableSiteKey(snapRec.id, site.key)
                st.legacyAliases[site.key] = AliasTarget(snapRec.id, site.key, stable)
            }
        }

        if (activeSelectedKey.isNotEmpty()) {
            val target = st.legacyAliases[activeSelectedKey]
            if (target != null) {
                st.currentSubscriptionId = target.subscriptionId
                st.currentRawSiteKey = target.rawSiteKey
                st.currentStableSiteKey = target.stableSiteKey
            }
        }
    }

    /** Registers or updates a subscription in ConfigLibrary + TvMultiSourceStore atomically. */
    @Throws(Exception::class)
    fun registerSubscription(
        library: ConfigLibrary,
        raw: String?,
        origin: String?,
        name: String?,
        enableOnAdd: Boolean,
        updatedAt: Long
    ): SubscriptionRecord =
        importSubscriptionInternal(
            library, raw, origin, name, enableOnAdd, true, false, updatedAt
        )

    /**
     * Atomically validates UTF-8 size, parses, writes & reads back candidate content from
     * [ConfigLibrary], and only then commits index + enabled set + optional current site so any
     * failure leaves existing subscriptions and active catalog completely untouched.
     */
    @Throws(Exception::class)
    fun importSubscriptionAtomic(
        library: ConfigLibrary,
        raw: String?,
        origin: String?,
        name: String?,
        appendToExisting: Boolean,
        selectFirstSite: Boolean,
        updatedAt: Long
    ): SubscriptionRecord =
        importSubscriptionInternal(
            library, raw, origin, name, true, appendToExisting, selectFirstSite, updatedAt
        )

    @Throws(Exception::class)
    private fun importSubscriptionInternal(
        library: ConfigLibrary,
        raw: String?,
        origin: String?,
        name: String?,
        enableOnAdd: Boolean,
        appendToExisting: Boolean,
        selectFirstSite: Boolean,
        updatedAt: Long
    ): SubscriptionRecord {
        if (raw == null || Cms.utf8ByteLength(raw) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
            throw IOException("订阅正文超过 16 MB 限制，原片库已保留")
        }
        val cleanOrigin = origin?.trim() ?: ""
        val parsed = Cms.parseConfig(raw, cleanOrigin)
        val label =
            if (!name.isNullOrBlank()) name.trim()
            else deriveFriendlyName(cleanOrigin, parsed, "订阅源")
        synchronized(LOCK) {
            val saved = library.remember(raw, cleanOrigin, label, "", maxOf(1L, updatedAt))
            val verifiedRaw = library.raw(saved)
            val verifiedParsed =
                if (verifiedRaw == raw) parsed else Cms.parseConfig(verifiedRaw, cleanOrigin)

            val st = readState()
            var existing =
                if (cleanOrigin.isNotEmpty()) st.findByOrigin(cleanOrigin)
                else st.findByLibraryEntryId(saved.id)
            if (existing != null) {
                existing.libraryEntryId = saved.id
                if (!name.isNullOrBlank()) existing.name = name.trim()
                existing.lastUpdated = maxOf(1L, updatedAt)
                existing.lastError = ""
                existing.totalSiteCount = verifiedParsed.sites.size
                if (enableOnAdd) existing.enabled = true
            } else {
                existing = SubscriptionRecord().apply {
                    id = newPermanentId(cleanOrigin, verifiedRaw)
                    libraryEntryId = saved.id
                    this.name = label
                    this.origin = cleanOrigin
                    enabled = enableOnAdd
                    lastUpdated = maxOf(1L, updatedAt)
                    totalSiteCount = verifiedParsed.sites.size
                }
                st.subscriptions.add(existing)
            }
            if (!appendToExisting) {
                for (r in st.subscriptions) {
                    val enabled = existing.id == r.id
                    if (r.enabled != enabled) r.lastUpdated = maxOf(updatedAt, r.lastUpdated + 1)
                    r.enabled = enabled
                }
            }
            if (selectFirstSite && verifiedParsed.sites.isNotEmpty()) {
                val firstSite = verifiedParsed.sites[0]
                if (firstSite != null && !firstSite.key.isNullOrEmpty()) {
                    val rawFirst = stripOwnStableSuffix(existing.id, firstSite.key)
                    val stableFirst = stableSiteKey(existing.id, rawFirst)
                    st.currentStableSiteKey = stableFirst
                    st.currentSubscriptionId = existing.id
                    st.currentRawSiteKey = rawFirst
                }
            }
            st.initialized = true
            st.revision++
            saveState(st)
            return existing.copy()
        }
    }

    /**
     * Switches the active child warehouse inside an existing multi-warehouse subscription while
     * preserving all other enabled subscriptions and keeping `_kino_depots` intact.
     */
    @Throws(Exception::class)
    fun switchSubscriptionDepot(
        library: ConfigLibrary?,
        subId: String?,
        warehouseRoot: String?,
        selectedLeaf: Cms.Config?,
        updatedAt: Long
    ): SubscriptionRecord {
        if (library == null || selectedLeaf == null || selectedLeaf.raw == null) {
            throw IOException("子仓库数据无效")
        }
        synchronized(LOCK) {
            val st = readState()
            var target: SubscriptionRecord? =
                if (!subId.isNullOrBlank()) st.findById(subId.trim()) else null
            if (target == null && !warehouseRoot.isNullOrBlank()) {
                target = st.findByOrigin(warehouseRoot.trim())
            }
            if (target == null) {
                target = st.findById(st.currentSubscriptionId)
            }
            if (target == null) {
                for (r in st.subscriptions) {
                    if (r.enabled) {
                        target = r
                        break
                    }
                }
            }
            if (target == null) {
                throw IOException("未找到可切换的多仓订阅")
            }
            val libEntries = library.entries()
            val prevEntry = findLibraryEntry(libEntries, target)
            val prevRaw = if (prevEntry != null) library.raw(prevEntry) else "{\"sites\":[]}"
            val combined = com.poixtig.kino.source.Warehouse.retainDirectory(
                selectedLeaf.raw,
                selectedLeaf.origin,
                prevRaw
            ) { raw -> JSONObject(Cms.withoutComments(raw)) }
            var verifiedParsed = Cms.parseConfig(combined, selectedLeaf.origin)
            val rememberOrigin = when {
                target.origin.isNotEmpty() -> target.origin
                !warehouseRoot.isNullOrEmpty() -> warehouseRoot
                else -> selectedLeaf.origin
            }
            val saved = library.remember(
                combined, rememberOrigin, target.name, "", maxOf(1L, updatedAt)
            )
            val readBack = library.raw(saved)
            if (readBack != combined) {
                verifiedParsed = Cms.parseConfig(readBack, selectedLeaf.origin)
            }
            target.libraryEntryId = saved.id
            target.enabled = true
            target.lastUpdated = maxOf(1L, updatedAt)
            target.lastError = ""
            var realVodSiteCount = 0
            var firstEnabledRawKey = ""
            for (site in verifiedParsed.sites) {
                if (site == null || site.key.isNullOrEmpty()) continue
                if ("live-only-placeholder" == site.key || "csp_LivePlaceholder" == site.api) {
                    continue
                }
                realVodSiteCount++
                val rawKey = stripOwnStableSuffix(target.id, site.key)
                if (target.disabledSiteKeys.contains(rawKey) ||
                    target.disabledSiteKeys.contains(site.key)
                ) {
                    continue
                }
                if (firstEnabledRawKey.isEmpty()) {
                    firstEnabledRawKey = rawKey
                }
            }
            target.totalSiteCount = realVodSiteCount
            st.currentSubscriptionId = target.id
            if (firstEnabledRawKey.isNotEmpty()) {
                st.currentRawSiteKey = firstEnabledRawKey
                st.currentStableSiteKey = stableSiteKey(target.id, firstEnabledRawKey)
            } else {
                st.currentRawSiteKey = ""
                st.currentStableSiteKey = ""
            }
            st.initialized = true
            st.revision++
            saveState(st)
            return target.copy()
        }
    }

    /** Atomically enables only the specified subscription IDs, keeping all others disabled for later re-enable. */
    @Throws(IOException::class)
    fun enableOnlySubscriptions(keepEnabledIds: Set<String>?): State {
        synchronized(LOCK) {
            val st = readState()
            var changed = false
            for (r in st.subscriptions) {
                val wantEnabled = keepEnabledIds != null && keepEnabledIds.contains(r.id)
                if (r.enabled != wantEnabled) {
                    r.lastUpdated = maxOf(System.currentTimeMillis(), r.lastUpdated + 1)
                    r.enabled = wantEnabled
                    changed = true
                }
            }
            if (changed || !st.initialized) {
                st.initialized = true
                st.revision++
                saveState(st)
            }
            return st.copy()
        }
    }

    @Throws(Exception::class)
    fun applySyncedSubscription(entry: ConfigLibrary.Entry, enabled: Boolean, updatedAt: Long) {
        synchronized(LOCK) {
            val st = readState()
            var record = st.findByLibraryEntryId(entry.id) ?: st.findByOrigin(entry.origin)
            if (record == null) {
                record = recordFromLibraryEntry(entry, enabled)
                st.subscriptions.add(record)
            } else {
                if (record.lastUpdated > updatedAt) return
                if (record.enabled == enabled &&
                    record.lastUpdated == updatedAt &&
                    entry.id == record.libraryEntryId &&
                    entry.name == record.name
                ) {
                    return
                }
                record.libraryEntryId = entry.id
                record.name = entry.name
                record.enabled = enabled
            }
            record.lastUpdated = updatedAt
            st.initialized = true
            st.revision++
            saveState(st)
        }
    }

    /** Toggles a subscription's enabled flag without altering other subscriptions' site keys. */
    @Throws(IOException::class)
    fun setSubscriptionEnabled(subscriptionId: String?, enabled: Boolean): State {
        synchronized(LOCK) {
            val st = readState()
            val target = st.findById(subscriptionId) ?: return st
            if (target.enabled == enabled && st.initialized) return st
            target.lastUpdated = maxOf(System.currentTimeMillis(), target.lastUpdated + 1)
            target.enabled = enabled
            st.initialized = true
            st.revision++
            saveState(st)
            return st.copy()
        }
    }

    /** Toggles an individual site inside a subscription (preserved across parent disable/enable). */
    @Throws(IOException::class)
    fun setSiteDisabled(subscriptionId: String?, rawSiteKey: String?, disabled: Boolean): State {
        synchronized(LOCK) {
            val st = readState()
            val target = st.findById(subscriptionId)
            if (target == null || rawSiteKey.isNullOrBlank()) return st
            val raw = rawSiteKey.trim()
            val changed =
                if (disabled) target.disabledSiteKeys.add(raw)
                else target.disabledSiteKeys.remove(raw)
            if (!changed) return st
            st.initialized = true
            st.revision++
            saveState(st)
            return st.copy()
        }
    }

    /** Moves a subscription up or down in priority order without changing any site's stable key. */
    @Throws(IOException::class)
    fun moveSubscription(subscriptionId: String?, delta: Int): State {
        synchronized(LOCK) {
            val st = readState()
            val idx = st.subscriptions.indexOfFirst { it.id == subscriptionId }
            if (idx < 0) return st
            val nextIdx = idx + delta
            if (nextIdx < 0 || nextIdx >= st.subscriptions.size) return st
            val item = st.subscriptions.removeAt(idx)
            st.subscriptions.add(nextIdx, item)
            st.revision++
            saveState(st)
            return st.copy()
        }
    }

    @Throws(Exception::class)
    fun renameSubscription(
        library: ConfigLibrary?,
        subscriptionId: String?,
        newName: String?
    ): State {
        synchronized(LOCK) {
            val st = readState()
            val target = st.findById(subscriptionId)
            if (target == null || newName.isNullOrBlank()) return st
            target.name = newName.trim()
            if (library != null) {
                val entry = findLibraryEntry(library.entries(), target)
                if (entry != null) {
                    val raw = library.raw(entry)
                    val updated = library.remember(
                        raw, entry.origin, target.name, entry.selected, entry.updated
                    )
                    target.libraryEntryId = updated.id
                }
            }
            st.revision++
            saveState(st)
            return st.copy()
        }
    }

    @Throws(Exception::class)
    fun deleteSubscription(library: ConfigLibrary?, subscriptionId: String?): State {
        synchronized(LOCK) {
            val st = readState()
            var removed: SubscriptionRecord? = null
            val it = st.subscriptions.iterator()
            while (it.hasNext()) {
                val r = it.next()
                if (r.id == subscriptionId) {
                    removed = r
                    it.remove()
                    break
                }
            }
            if (removed == null) return st
            if (library != null && removed.libraryEntryId.isNotEmpty()) {
                try {
                    library.remove(removed.libraryEntryId)
                } catch (_: Exception) {
                }
            }
            if (removed.id == st.currentSubscriptionId) {
                st.currentSubscriptionId = ""
                st.currentRawSiteKey = ""
                st.currentStableSiteKey = ""
            }
            st.initialized = true
            st.revision++
            saveState(st)
            return st.copy()
        }
    }

    @Throws(IOException::class)
    fun setCurrentSite(
        stableSiteKey: String?,
        subscriptionId: String?,
        rawSiteKey: String?
    ): State {
        synchronized(LOCK) {
            val st = readState()
            val nextStable = stableSiteKey?.trim() ?: ""
            val nextSub = subscriptionId?.trim() ?: ""
            val nextRaw = rawSiteKey?.trim() ?: ""
            val changed =
                nextStable != st.currentStableSiteKey ||
                    nextSub != st.currentSubscriptionId ||
                    nextRaw != st.currentRawSiteKey
            st.currentStableSiteKey = nextStable
            st.currentSubscriptionId = nextSub
            st.currentRawSiteKey = nextRaw
            if (changed) {
                st.revision++
            }
            saveState(st)
            return st.copy()
        }
    }

    /**
     * Refreshes one enabled subscription safely: preserves per-site disabled switches, keeps last
     * good snapshot on fetch/parse failure (recording `lastError` on the card), and aborts commit
     * if state revision changed while fetching.
     */
    @Throws(Exception::class)
    fun refreshSingleSubscription(
        library: ConfigLibrary,
        subscriptionId: String?,
        fetcher: SubscriptionManager.Fetcher,
        nowMs: Long
    ): Boolean {
        val snap = readState()
        val expectedRev = snap.revision
        val target = snap.findById(subscriptionId)
        if (target == null || target.origin.isEmpty() || !Cms.isHttp(target.origin)) {
            return false
        }
        val fetchedRaw: String
        val parsed: Cms.Config
        try {
            val fetched = fetcher.fetch(target.origin)
            if (fetched.isNullOrBlank()) {
                throw IOException("订阅返回空内容")
            }
            fetchedRaw = fetched
            if (Cms.utf8ByteLength(fetchedRaw) > ConfigLibrary.MAX_SUBSCRIPTION_BYTES) {
                throw IOException("订阅正文超过 16 MB 限制，保留上次可用配置")
            }
            parsed = Cms.parseConfig(fetchedRaw, target.origin)
            val hasLiveBlock = fetchedRaw.contains("\"lives\"")
            if (parsed.sites.isEmpty() && !hasLiveBlock) {
                throw IOException("订阅未包含有效片源")
            }
        } catch (err: Throwable) {
            synchronized(LOCK) {
                val cur = readState()
                val curTarget = cur.findById(subscriptionId)
                if (curTarget != null) {
                    val msg = err.message
                    curTarget.lastError =
                        if (msg.isNullOrBlank()) "刷新失败（保留上次可用配置）" else msg.trim()
                    saveState(cur)
                }
            }
            return false
        }

        synchronized(LOCK) {
            val cur = readState()
            if (cur.revision != expectedRev) {
                // User mutated enabled set / order / metadata while refresh was in flight;
                // abort BEFORE touching ConfigLibrary so stale payload never overwrites disk.
                return false
            }
            val curTarget = cur.findById(subscriptionId) ?: return false
            return try {
                val saved = library.remember(
                    fetchedRaw, target.origin, curTarget.name, "", maxOf(1L, nowMs)
                )
                val verifiedRaw = library.raw(saved)
                val verifiedParsed =
                    if (verifiedRaw == fetchedRaw) parsed
                    else Cms.parseConfig(verifiedRaw, target.origin)
                curTarget.libraryEntryId = saved.id
                curTarget.lastUpdated = maxOf(1L, nowMs)
                curTarget.lastError = ""
                curTarget.totalSiteCount = verifiedParsed.sites.size
                cur.revision++
                saveState(cur)
                true
            } catch (storeErr: Throwable) {
                val msg = storeErr.message
                curTarget.lastError =
                    if (msg.isNullOrBlank()) "刷新落盘校验失败（保留上次可用配置）" else msg.trim()
                saveState(cur)
                false
            }
        }
    }

    /**
     * Builds the active [Cms.Config] exclusively from currently enabled subscriptions minus
     * individually disabled sites, assigning deterministic subscription-scoped stable site keys.
     */
    @Throws(Exception::class)
    fun buildEffectiveConfig(
        library: ConfigLibrary?,
        preferredSiteKey: String?,
        availability: SiteAvailability?
    ): EffectiveBuild = buildEffectiveConfig(library, preferredSiteKey, availability, readState())

    @Throws(Exception::class)
    fun buildEffectiveConfig(
        library: ConfigLibrary?,
        preferredSiteKey: String?,
        availability: SiteAvailability?,
        before: State
    ): EffectiveBuild {
        val restoreActive = ConfigLibrary.isRestoreActiveInProcess(directory.parentFile)
        val verified = VerifiedBodies()
        if (!restoreActive && library != null && before.subscriptions.isNotEmpty()) {
            val entries = library.entries()
            for (rec in before.subscriptions) {
                val entry = findLibraryEntry(entries, rec) ?: continue
                try {
                    val raw = library.raw(entry)
                    if (rawJsonHasDerivedRuntimeSiteKeys(raw)) {
                        tryRecoverDamagedSubscriptionRaw(library, rec)
                    } else {
                        recoveryHints.remove(rec.id)
                        verified.remember(entry, raw)
                    }
                } catch (_: Exception) {
                    // Build will expose missing/corrupt bodies through its existing error path.
                }
            }
        }
        val st = readState()
        val libEntries = library?.entries() ?: Collections.emptyList()
        return buildEffectiveConfigInternal(
            library, st, libEntries, preferredSiteKey, availability, !restoreActive, verified
        )
    }

    /**
     * Builds a candidate [EffectiveBuild] strictly in memory against staged entries and staged
     * [State] during atomic backup restore, updating derived counts/selection on `stagedState`
     * WITHOUT writing to disk.
     */
    @Throws(Exception::class)
    fun buildEffectiveConfigFromSnapshot(
        library: ConfigLibrary?,
        stagedEntries: List<ConfigLibrary.Entry>?,
        stagedState: State,
        preferredSiteKey: String?,
        availability: SiteAvailability?
    ): EffectiveBuild =
        buildEffectiveConfigInternal(
            library,
            stagedState,
            stagedEntries ?: Collections.emptyList(),
            preferredSiteKey,
            availability,
            false,
            VerifiedBodies()
        )

    @Throws(Exception::class)
    private fun buildEffectiveConfigInternal(
        library: ConfigLibrary?,
        st: State,
        libEntries: List<ConfigLibrary.Entry>,
        preferredSiteKey: String?,
        availability: SiteAvailability?,
        persistDerivedState: Boolean,
        verified: VerifiedBodies
    ): EffectiveBuild {
        val startRevision = st.revision
        val enabledSubs = ArrayList<SubscriptionRecord>()
        for (r in st.subscriptions) {
            if (r.enabled) enabledSubs.add(r)
        }

        if (enabledSubs.isEmpty()) {
            val emptyCfg = Cms.Config()
            emptyCfg.raw = "{\"sites\":[]}"
            markEffectiveRuntimeConfig(emptyCfg)
            var staleBuild = false
            if (persistDerivedState) {
                synchronized(LOCK) {
                    staleBuild = readState().revision != startRevision
                }
            }
            return EffectiveBuild(
                emptyCfg,
                "",
                "",
                "",
                0,
                st.subscriptions.size,
                startRevision,
                staleBuild,
                Collections.emptyMap(),
                Collections.emptyMap()
            )
        }

        val loaded = ArrayList<LoadedSub>(enabledSubs.size)
        val loadedRawKeysBySubId = HashMap<String, Set<String>>(enabledSubs.size)
        for (rec in enabledSubs) {
            val entry = findLibraryEntry(libEntries, rec)
            if (entry == null || library == null) {
                rec.lastError = "未找到本地订阅正文"
                continue
            }
            try {
                val raw = verified.read(library, entry)
                val sourceObject = arrayOfNulls<JSONObject>(1)
                val parsed = Cms.parseConfig(raw, rec.origin, sourceObject)
                val ls = LoadedSub(rec, parsed, sourceObject[0] ?: JSONObject())
                parsed.raw = ""
                rec.totalSiteCount = ls.realVodSiteCount
                loaded.add(ls)
                loadedRawKeysBySubId[rec.id] = ls.allRawKeys
            } catch (err: Throwable) {
                rec.lastError = "解析失败：${err.message ?: "格式无效"}"
            }
        }

        if (loaded.isEmpty()) {
            val emptyCfg = Cms.Config()
            emptyCfg.raw = "{\"sites\":[]}"
            markEffectiveRuntimeConfig(emptyCfg)
            var staleBuild = false
            if (persistDerivedState) {
                synchronized(LOCK) {
                    staleBuild = readState().revision != startRevision
                }
            }
            return EffectiveBuild(
                emptyCfg,
                "",
                "",
                "",
                enabledSubs.size,
                st.subscriptions.size,
                startRevision,
                staleBuild,
                Collections.emptyMap(),
                Collections.emptyMap()
            )
        }

        val mergedSites = JSONArray()
        val decodedRows = ArrayList<Cms.Site?>()
        val mergedParses = JSONArray()
        val mergedRules = JSONArray()
        val mergedAds = JSONArray()
        val mergedLives = JSONArray()
        val mergedDepots = JSONArray()
        val usedStableKeys = HashSet<String>()
        val seenParses = HashSet<String>()
        val seenAds = HashSet<String>()
        val seenDepots = HashSet<String>()
        val keyToSub = LinkedHashMap<String, String>()
        val keyToRaw = LinkedHashMap<String, String>()
        var firstSpider = ""
        var firstWarehouse = ""
        val originSig = StringBuilder()
        val multiSub = loaded.size > 1

        for (ls in loaded) {
            val rec = ls.rec
            originSig.append(rec.id).append('\n')
            if (firstSpider.isEmpty() && ls.spider.isNotEmpty()) {
                firstSpider = ls.spider
            }
            if (firstWarehouse.isEmpty() && ls.warehouse.isNotEmpty()) {
                firstWarehouse = ls.warehouse
            }
            for (sIdx in 0 until ls.keptSites.size) {
                val site = ls.keptSites[sIdx]
                val rawKey = ls.keptRawKeys[sIdx]
                val rawSite = ls.keptRawSites[sIdx]
                // Each LoadedSub owns this JSON tree exclusively, and every site is emitted once.
                val copy = rawSite ?: JSONObject()
                var stableKey = stableSiteKey(rec.id, rawKey)
                if (!usedStableKeys.add(stableKey)) {
                    var dup = 2
                    while (!usedStableKeys.add("${stableKey}_$dup")) dup++
                    stableKey = "${stableKey}_$dup"
                }
                val resolvedGroup =
                    if (multiSub) {
                        if (rec.name.isEmpty()) "默认分组" else rec.name
                    } else {
                        if (!site.group.isNullOrBlank()) site.group.trim()
                        else if (rec.name.isEmpty()) "默认分组" else rec.name
                    }
                copy.put("key", stableKey)
                copy.put("name", site.name)
                copy.put("group", resolvedGroup)
                copy.put("type", site.type)
                copy.put("api", site.api)
                copy.put("searchable", if (site.searchable) 1 else 0)
                val effJar = if (!site.jar.isNullOrEmpty()) site.jar else ls.spider
                if (effJar.isNotEmpty()) copy.put("jar", effJar)
                copy.remove(Cms.Site.OWNER_SPIDER_FIELD)
                if (multiSub &&
                    ls.spider.isNotEmpty() &&
                    ls.spider != effJar &&
                    CspEngine.eligible(site)
                ) {
                    copy.put(Cms.Site.OWNER_SPIDER_FIELD, ls.spider)
                }
                if (!site.playUrl.isNullOrEmpty()) {
                    copy.put("playUrl", site.playUrl)
                }
                if (site.ext != null) copy.put("ext", site.ext)
                mergedSites.put(copy)
                decodedRows.add(if (rawSite == null) null else site)
                keyToSub[stableKey] = rec.id
                keyToRaw[stableKey] = rawKey
            }
            rec.loadedSiteCount = ls.keptSites.size

            ls.depots?.let { depots ->
                for (d in 0 until depots.length()) {
                    val dep = depots.optJSONObject(d) ?: continue
                    val u = dep.optString("url", "").trim()
                    if (u.isNotEmpty() && seenDepots.add(u)) {
                        dep.put("_subId", rec.id)
                        if (ls.warehouse.isNotEmpty()) dep.put("_warehouseRoot", ls.warehouse)
                        mergedDepots.put(dep)
                    }
                }
            }
            ls.rawParses?.let { rawParses ->
                var p = 0
                while (p < rawParses.length() && mergedParses.length() < 100) {
                    val obj = rawParses.optJSONObject(p)
                    if (obj != null) {
                        val u = obj.optString("url", "").trim()
                        if (u.isNotEmpty() && seenParses.add(u)) mergedParses.put(obj)
                    }
                    p++
                }
            }
            ls.rawRules?.let { rawRules ->
                var r = 0
                while (r < rawRules.length() && mergedRules.length() < 200) {
                    val obj = rawRules.optJSONObject(r)
                    if (obj != null) mergedRules.put(obj)
                    r++
                }
            }
            ls.rawAds?.let { rawAds ->
                for (a in 0 until rawAds.length()) {
                    val ad = rawAds.optString(a, "").trim()
                    if (ad.isNotEmpty() && seenAds.add(ad)) mergedAds.put(ad)
                }
            }
            LiveCatalog.appendSubscriptionFeeds(
                mergedLives, ls.rawLives, rec.name, rec.origin, ls.spider
            )
        }

        val root = JSONObject()
        if (firstSpider.isNotEmpty()) root.put("spider", firstSpider)
        root.put("sites", mergedSites)
        if (mergedParses.length() > 0) root.put("parses", mergedParses)
        if (mergedRules.length() > 0) root.put("rules", mergedRules)
        if (mergedAds.length() > 0) root.put("ads", mergedAds)
        if (mergedLives.length() > 0) root.put("lives", mergedLives)
        if (mergedDepots.length() > 0) {
            root.put(com.poixtig.kino.source.Warehouse.DEPOTS, mergedDepots)
        }
        if (firstWarehouse.isNotEmpty()) {
            root.put(com.poixtig.kino.source.Warehouse.ROOT, firstWarehouse)
        }

        val effectiveOrigin =
            if (loaded.size == 1) loaded[0].rec.origin
            else MULTI_TV_ORIGIN_PREFIX + ConfigLibrary.hash(originSig.toString()).substring(0, 16)
        val built: Cms.Config =
            if (mergedSites.length() > 0) {
                Cms.parseMergedConfig(root, effectiveOrigin, decodedRows.filterNotNull())
            } else {
                Cms.Config().apply {
                    raw = root.toString()
                    origin = effectiveOrigin
                    spider = firstSpider
                    warehouse = firstWarehouse
                    if (mergedDepots.length() > 0) depots = mergedDepots
                }
            }
        markEffectiveRuntimeConfig(built)

        attachBuiltSiteAliases(
            st, library, libEntries, built, keyToSub, keyToRaw, loadedRawKeysBySubId, verified
        )

        var chosenKey = ""
        var chosenSub = ""
        if (st.currentStableSiteKey.isNotEmpty() &&
            TvMultiSourceRecoveryAndAliasSupport.isPresentAndAvailable(
                built, st.currentStableSiteKey, availability
            )
        ) {
            chosenKey = st.currentStableSiteKey
            chosenSub = TvMultiSourceRecoveryAndAliasSupport.mapGet(
                keyToSub, chosenKey, st.currentSubscriptionId
            ) ?: st.currentSubscriptionId
        }
        if (chosenKey.isEmpty() && !preferredSiteKey.isNullOrBlank()) {
            var pref = preferredSiteKey.trim()
            val nl = pref.indexOf('\n')
            if (nl > 0) pref = pref.substring(0, nl).trim()
            var prefCandidate = pref
            if (!TvMultiSourceRecoveryAndAliasSupport.isPresentAndAvailable(
                    built, prefCandidate, availability
                )
            ) {
                val at = st.legacyAliases[pref]
                if (at != null &&
                    TvMultiSourceRecoveryAndAliasSupport.isPresentAndAvailable(
                        built, at.stableSiteKey, availability
                    )
                ) {
                    prefCandidate = at.stableSiteKey
                }
            }
            if (TvMultiSourceRecoveryAndAliasSupport.isPresentAndAvailable(
                    built, prefCandidate, availability
                )
            ) {
                chosenKey = prefCandidate
                chosenSub = TvMultiSourceRecoveryAndAliasSupport.mapGet(keyToSub, chosenKey, "") ?: ""
            }
        }
        if (chosenKey.isEmpty() && st.currentSubscriptionId.isNotEmpty()) {
            for (s in built.sites) {
                if (s != null &&
                    st.currentSubscriptionId == TvMultiSourceRecoveryAndAliasSupport.mapGet(
                        keyToSub, s.key, ""
                    ) &&
                    (availability == null || availability.isAvailable(built, s))
                ) {
                    chosenKey = s.key
                    chosenSub = st.currentSubscriptionId
                    break
                }
            }
        }
        if (chosenKey.isEmpty()) {
            for (s in built.sites) {
                if (s != null && (availability == null || availability.isAvailable(built, s))) {
                    chosenKey = s.key
                    chosenSub = TvMultiSourceRecoveryAndAliasSupport.mapGet(keyToSub, chosenKey, "") ?: ""
                    break
                }
            }
        }

        var staleBuild = false
        var effectiveReturnedSub = chosenSub
        if (persistDerivedState) {
            synchronized(LOCK) {
                val latest = readState()
                if (latest.revision != startRevision) {
                    staleBuild = true
                } else {
                    var countsChanged = false
                    for (ls in loaded) {
                        val cur = latest.findById(ls.rec.id)
                        if (cur != null &&
                            (cur.totalSiteCount != ls.rec.totalSiteCount ||
                                cur.loadedSiteCount != ls.rec.loadedSiteCount)
                        ) {
                            cur.totalSiteCount = ls.rec.totalSiteCount
                            cur.loadedSiteCount = ls.rec.loadedSiteCount
                            countsChanged = true
                        }
                    }
                    val (returnedSub, selectionChanged) = applyPreservedSelection(
                        latest, built, keyToSub, keyToRaw, availability, chosenKey, chosenSub
                    )
                    effectiveReturnedSub = returnedSub
                    if (selectionChanged || countsChanged) {
                        try {
                            saveState(latest)
                        } catch (_: IOException) {
                        }
                    }
                }
            }
        } else {
            for (ls in loaded) {
                val cur = st.findById(ls.rec.id)
                if (cur != null) {
                    cur.totalSiteCount = ls.rec.totalSiteCount
                    cur.loadedSiteCount = ls.rec.loadedSiteCount
                }
            }
            val (returnedSub, _) = applyPreservedSelection(
                st, built, keyToSub, keyToRaw, availability, chosenKey, chosenSub
            )
            effectiveReturnedSub = returnedSub
        }

        return EffectiveBuild(
            built,
            effectiveOrigin,
            chosenKey,
            effectiveReturnedSub,
            enabledSubs.size,
            st.subscriptions.size,
            startRevision,
            staleBuild,
            keyToSub,
            keyToRaw
        )
    }

    private fun applyPreservedSelection(
        targetState: State,
        built: Cms.Config,
        keyToSub: Map<String, String>,
        keyToRaw: Map<String, String>,
        availability: SiteAvailability?,
        chosenKey: String,
        chosenSub: String
    ): Pair<String, Boolean> {
        val curSub =
            if (targetState.currentSubscriptionId.isEmpty()) null
            else targetState.findById(targetState.currentSubscriptionId)
        val curHasAvailableSites =
            curSub != null && hasAvailableSiteForSub(built, keyToSub, curSub.id, availability)
        val preserveCurrentSub =
            curSub != null &&
                curSub.enabled &&
                (chosenSub.isEmpty() ||
                    (!curHasAvailableSites && chosenSub != targetState.currentSubscriptionId))
        val effectiveReturnedSub =
            if (preserveCurrentSub) targetState.currentSubscriptionId else chosenSub
        val persistedStableKey =
            if (preserveCurrentSub && chosenSub != effectiveReturnedSub) "" else chosenKey
        val persistedRawKey =
            if (persistedStableKey.isEmpty()) ""
            else TvMultiSourceRecoveryAndAliasSupport.mapGet(keyToRaw, persistedStableKey, "")
        val selectionChanged =
            persistedStableKey != targetState.currentStableSiteKey ||
                persistedRawKey != targetState.currentRawSiteKey ||
                effectiveReturnedSub != targetState.currentSubscriptionId
        if (selectionChanged) {
            targetState.currentStableSiteKey = persistedStableKey
            targetState.currentSubscriptionId = effectiveReturnedSub
            targetState.currentRawSiteKey = persistedRawKey ?: ""
        }
        return effectiveReturnedSub to selectionChanged
    }

    fun resolveStoredSiteKey(
        storedSiteKey: String?,
        activeConfig: Cms.Config?,
        library: ConfigLibrary?
    ): SiteResolution =
        TvMultiSourceRecoveryAndAliasSupport.resolveStoredSiteKey(
            this, storedSiteKey, activeConfig, library
        )

    /** Returns true if the given stable site key belongs to a currently enabled subscription & site. */
    fun isSiteCurrentlyEnabled(stableKey: String?): Boolean {
        if (stableKey.isNullOrBlank()) return false
        val st = readState()
        if (!st.initialized) return true
        if (st.enabledCount() == 0) return false
        if (isStableScopedKey(stableKey)) {
            val raw = extractRawKeyFromStable(stableKey)
            val shortId = extractShortSubIdFromStable(stableKey)
            for (r in st.subscriptions) {
                if (stableShortId(r.id) == shortId) {
                    return r.enabled && !r.disabledSiteKeys.contains(raw)
                }
            }
            return false
        }
        return true
    }

    /** Lists all sites inside one specific subscription (for "管理线路" independent site toggle). */
    fun listSitesInSubscription(
        library: ConfigLibrary?,
        rec: SubscriptionRecord?
    ): List<Cms.Site> {
        if (library == null || rec == null) return Collections.emptyList()
        return try {
            var entry = findLibraryEntry(library.entries(), rec) ?: return Collections.emptyList()
            var raw = library.raw(entry)
            if (rawJsonHasDerivedRuntimeSiteKeys(raw) &&
                tryRecoverDamagedSubscriptionRaw(library, rec)
            ) {
                entry = findLibraryEntry(library.entries(), rec) ?: return Collections.emptyList()
                raw = library.raw(entry)
            }
            val parsed = Cms.parseConfig(raw, rec.origin)
            val out = ArrayList<Cms.Site>(parsed.sites.size)
            for (s in parsed.sites) {
                if (s == null || s.key.isNullOrEmpty()) continue
                if ("live-only-placeholder" == s.key || "csp_LivePlaceholder" == s.api) {
                    continue
                }
                s.key = stripOwnStableSuffix(rec.id, s.key)
                out.add(s)
            }
            out
        } catch (_: Exception) {
            Collections.emptyList()
        }
    }

    fun listSwitchableWarehouses(
        library: ConfigLibrary?,
        activeConfig: Cms.Config?
    ): List<WarehouseOption> =
        KinoMultiSourceWarehouseResolver.listSwitchableWarehouses(this, library, activeConfig)

    fun resolveActiveWarehouseLabel(
        library: ConfigLibrary?,
        activeConfig: Cms.Config?
    ): String =
        KinoMultiSourceWarehouseResolver.resolveActiveWarehouseLabel(this, library, activeConfig)

    @Throws(Exception::class)
    fun activateSubscriptionAndBuild(
        library: ConfigLibrary?,
        subscriptionId: String?,
        preferredSiteKey: String?,
        availability: SiteAvailability?
    ): EffectiveBuild =
        KinoMultiSourceWarehouseResolver.activateSubscriptionAndBuild(
            this, library, subscriptionId, preferredSiteKey, availability
        )

    @Throws(Exception::class)
    fun switchDepotAndBuild(
        library: ConfigLibrary?,
        subId: String?,
        warehouseRoot: String?,
        selectedLeaf: Cms.Config?,
        preferredSiteKey: String?,
        availability: SiteAvailability?,
        updatedAt: Long
    ): EffectiveBuild =
        KinoMultiSourceWarehouseResolver.switchDepotAndBuild(
            this,
            library,
            subId,
            warehouseRoot,
            selectedLeaf,
            preferredSiteKey,
            availability,
            updatedAt
        )

    @Throws(IOException::class)
    private fun writeAtomic(target: File, raw: String) {
        KinoMultiSourceValidationAndIoSupport.writeAtomic(directory, target, raw)
    }

    companion object {
        @JvmField val RX_SHA256_HEX: Pattern = Pattern.compile("[0-9a-f]{64}")
        const val SCHEMA_VERSION: Int = 1
        const val STATE_FILENAME: String = "tv_multi_source_v1.json"
        const val KEY_SEPARATOR: String = "::"
        const val MULTI_TV_ORIGIN_PREFIX: String = "kino-tv-multi://"

        @JvmField val LOCK: Any = Any()
        private val EFFECTIVE_RUNTIME_CONFIGS: MutableSet<Cms.Config> =
            Collections.newSetFromMap(WeakHashMap())
        private val SITE_TRUSTED_ALIASES: WeakHashMap<Cms.Site, Set<String>> = WeakHashMap()

        @JvmStatic
        fun markEffectiveRuntimeConfig(cfg: Cms.Config?) {
            if (cfg == null) return
            synchronized(EFFECTIVE_RUNTIME_CONFIGS) {
                EFFECTIVE_RUNTIME_CONFIGS.add(cfg)
            }
        }

        @JvmStatic
        fun hasDerivedRuntimeSiteKeys(cfg: Cms.Config?): Boolean =
            KinoSourceKeyCodec.hasDerivedRuntimeSiteKeys(cfg)

        @JvmStatic
        fun rawJsonHasDerivedRuntimeSiteKeys(raw: String?): Boolean =
            ConfigLibrary.rawJsonHasDerivedRuntimeSiteKeys(raw)

        @JvmStatic
        fun isEffectiveRuntimeConfig(cfg: Cms.Config?, origin: String?): Boolean {
            if (cfg != null) {
                synchronized(EFFECTIVE_RUNTIME_CONFIGS) {
                    if (EFFECTIVE_RUNTIME_CONFIGS.contains(cfg)) return true
                }
                if (hasDerivedRuntimeSiteKeys(cfg)) return true
                if (cfg.raw != null && rawJsonHasDerivedRuntimeSiteKeys(cfg.raw)) return true
            }
            return origin != null && origin.startsWith(MULTI_TV_ORIGIN_PREFIX)
        }

        @JvmStatic
        fun stripOwnStableSuffix(subscriptionId: String?, key: String?): String =
            KinoSourceKeyCodec.stripOwnStableSuffix(subscriptionId, key)

        @JvmStatic
        fun attachTrustedSiteAliases(site: Cms.Site?, aliases: Set<String>?) {
            if (site == null || aliases.isNullOrEmpty()) return
            synchronized(SITE_TRUSTED_ALIASES) {
                SITE_TRUSTED_ALIASES[site] = Collections.unmodifiableSet(LinkedHashSet(aliases))
            }
        }

        @JvmStatic
        fun siteMatchesHistoryKey(activeSite: Cms.Site?, storedSiteKey: String?): Boolean =
            siteMatchesHistoryKey(null, activeSite, storedSiteKey)

        @JvmStatic
        fun siteMatchesHistoryKey(
            a: MainActivity?,
            activeSite: Cms.Site?,
            storedSiteKey: String?
        ): Boolean {
            if (activeSite == null || activeSite.key.isNullOrEmpty()) return false
            if (storedSiteKey.isNullOrBlank()) return false
            val stored = storedSiteKey.trim()
            if (activeSite.key == stored) return true
            synchronized(SITE_TRUSTED_ALIASES) {
                val aliases = SITE_TRUSTED_ALIASES[activeSite]
                if (aliases != null && aliases.contains(stored)) {
                    return true
                }
            }
            if (a != null && a.multiSourceStore != null && a.configStore != null && !a.privateMode) {
                try {
                    val msState = a.multiSourceStore.readState()
                    if (msState.initialized) {
                        val lib = ConfigLibrary(a.configStore.directory)
                        val res = a.multiSourceStore.resolveStoredSiteKey(stored, a.config, lib)
                        if (res.status != SiteResolution.STATUS_AMBIGUOUS &&
                            res.status != SiteResolution.STATUS_MISSING &&
                            activeSite.key == res.stableSiteKey
                        ) {
                            return true
                        }
                    }
                } catch (_: Exception) {
                }
            }
            return false
        }

        /** Deterministic 8-hex-char subscription prefix derived ONLY from permanent subscription ID. */
        @JvmStatic
        fun stableShortId(subscriptionId: String?): String =
            KinoSourceKeyCodec.stableShortId(subscriptionId)

        /**
         * Order-independent, sibling-independent deterministic site key.
         *
         * Disabling A never changes B's key, and swapping [A, B] -> [B, A] never changes either key.
         */
        @JvmStatic
        fun stableSiteKey(subscriptionId: String?, rawSiteKey: String?): String =
            KinoSourceKeyCodec.stableSiteKey(subscriptionId, rawSiteKey)

        @JvmStatic
        fun isStableScopedKey(key: String?): Boolean =
            KinoSourceKeyCodec.isStableScopedKey(key)

        @JvmStatic
        fun extractRawKeyFromStable(key: String?): String =
            KinoSourceKeyCodec.extractRawKeyFromStable(key)

        @JvmStatic
        fun extractShortSubIdFromStable(key: String?): String =
            KinoSourceKeyCodec.extractShortSubIdFromStable(key)

        @JvmStatic
        @Throws(Exception::class)
        fun newPermanentId(origin: String?, raw: String?): String {
            val cleanOrigin = origin?.trim() ?: ""
            if (cleanOrigin.isNotEmpty() && !SubscriptionManager.isMergedOrigin(cleanOrigin)) {
                return ConfigLibrary.hash("url:$cleanOrigin")
            }
            // Local URL-less subscription receives a one-time permanent ID that never changes on edit.
            return ConfigLibrary.hash(
                "local-sub:${UUID.randomUUID()}:${ConfigLibrary.hash(raw ?: "")}"
            )
        }

        @JvmStatic
        @Throws(IOException::class)
        fun validateBackupStateJson(stateJson: JSONObject?): State =
            KinoMultiSourceValidationAndIoSupport.validateBackupStateJson(stateJson)

        @Throws(Exception::class)
        private fun syncLibraryEntriesLocked(
            st: State,
            libEntries: List<ConfigLibrary.Entry>,
            enableNew: Boolean
        ): Boolean {
            var changed = false
            for (e in libEntries) {
                if (e == null || SubscriptionManager.isMergedOrigin(e.origin)) continue
                var existing = st.findByLibraryEntryId(e.id)
                if (existing == null && !e.origin.isNullOrBlank()) {
                    existing = st.findByOrigin(e.origin.trim())
                }
                if (existing != null) {
                    if (e.id != existing.libraryEntryId) {
                        existing.libraryEntryId = e.id
                        changed = true
                    }
                    if (e.updated > existing.lastUpdated) {
                        existing.lastUpdated = e.updated
                        changed = true
                    }
                    if (existing.name.isEmpty() && !e.name.isNullOrBlank()) {
                        existing.name = e.name.trim()
                        changed = true
                    }
                } else {
                    st.subscriptions.add(recordFromLibraryEntry(e, enableNew))
                    changed = true
                }
            }
            return changed
        }

        @Throws(Exception::class)
        private fun recordFromLibraryEntry(
            e: ConfigLibrary.Entry,
            enabled: Boolean
        ): SubscriptionRecord {
            val r = SubscriptionRecord()
            r.id =
                if (!e.origin.isNullOrBlank()) ConfigLibrary.hash("url:${e.origin.trim()}")
                else e.id
            r.libraryEntryId = e.id
            r.name = if (e.name.isNullOrBlank()) "未命名订阅" else e.name.trim()
            r.origin = e.origin?.trim() ?: ""
            r.enabled = enabled
            r.lastUpdated = maxOf(1L, e.updated)
            return r
        }

        @JvmStatic
        fun findLibraryEntry(
            entries: List<ConfigLibrary.Entry>?,
            rec: SubscriptionRecord?
        ): ConfigLibrary.Entry? {
            if (entries == null || rec == null) return null
            for (e in entries) {
                if (e != null && rec.libraryEntryId == e.id) return e
            }
            if (rec.origin.isNotEmpty()) {
                for (e in entries) {
                    if (e != null && rec.origin == e.origin) return e
                }
            }
            return null
        }

        private fun attachBuiltSiteAliases(
            st: State,
            library: ConfigLibrary?,
            libEntries: List<ConfigLibrary.Entry>,
            built: Cms.Config,
            keyToSub: Map<String, String>,
            keyToRaw: Map<String, String>,
            loadedRawKeysBySubId: Map<String, Set<String>>,
            verified: VerifiedBodies
        ) {
            TvMultiSourceRecoveryAndAliasSupport.attachBuiltSiteAliases(
                st,
                library,
                libEntries,
                built,
                keyToSub,
                keyToRaw,
                loadedRawKeysBySubId,
                verified
            )
        }

        private fun hasAvailableSiteForSub(
            built: Cms.Config?,
            keyToSub: Map<String, String>,
            subId: String?,
            availability: SiteAvailability?
        ): Boolean {
            if (built == null || built.sites == null || subId.isNullOrEmpty()) return false
            for (s in built.sites) {
                if (s != null &&
                    s.key != null &&
                    subId == TvMultiSourceRecoveryAndAliasSupport.mapGet(keyToSub, s.key, "") &&
                    (availability == null || availability.isAvailable(built, s))
                ) {
                    return true
                }
            }
            return false
        }

        @JvmStatic
        fun findSubIdForStableKey(st: State, stableKey: String?): String {
            if (!isStableScopedKey(stableKey)) return st.currentSubscriptionId
            val shortId = extractShortSubIdFromStable(stableKey)
            for (r in st.subscriptions) {
                if (stableShortId(r.id) == shortId) return r.id
            }
            return ""
        }

        @JvmStatic
        fun lookupSiteNameInLibrary(
            library: ConfigLibrary?,
            rec: SubscriptionRecord?,
            rawKey: String?
        ): String? {
            if (library == null || rec == null || rawKey == null) return null
            try {
                val entry = findLibraryEntry(library.entries(), rec) ?: return null
                val parsed = Cms.parseConfig(library.raw(entry), rec.origin)
                for (s in parsed.sites) {
                    if (s != null && rawKey == stripOwnStableSuffix(rec.id, s.key)) return s.name
                }
            } catch (_: Exception) {
            }
            return null
        }

        private fun deriveFriendlyName(
            origin: String?,
            parsed: Cms.Config?,
            fallback: String
        ): String =
            KinoMultiSourceValidationAndIoSupport.deriveFriendlyName(origin, parsed, fallback) ?: fallback

        @JvmStatic
        fun parseRootOrEmpty(raw: String?): JSONObject =
            KinoMultiSourceValidationAndIoSupport.parseRootOrEmpty(raw)

        @JvmStatic
        @Throws(IOException::class)
        fun readText(file: File, limit: Int): String =
            KinoMultiSourceValidationAndIoSupport.readText(file, limit)
    }
}
