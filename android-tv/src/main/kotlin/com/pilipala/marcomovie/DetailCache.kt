// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

/** Memory-only detail responses; no player() resolution results. Parse a fresh model on each use. */
internal class DetailCache @JvmOverloads constructor(
    @JvmField val clock: Clock = Clock { System.nanoTime() / 1_000_000L },
) {
    fun interface Clock {
        fun getAsLong(): Long
    }

    internal class Entry(
        @JvmField val raw: String,
        @JvmField val time: Long,
        @JvmField val size: Int,
    )

    @JvmField val entries: LinkedHashMap<String, Entry> = LinkedHashMap(32, 0.75f, true)
    @JvmField var chars: Int = 0

    @Synchronized
    fun get(key: String?): String? {
        if (key == null) return null
        val e = entries[key] ?: return null
        if (clock.getAsLong() - e.time >= TTL_MS) {
            entries.remove(key)
            chars -= e.size
            return null
        }
        return e.raw
    }

    @Synchronized
    fun put(key: String?, raw: String?) {
        if (key == null || raw == null || raw.length.toLong() + key.length > MAX_CHARS) return
        val size = raw.length + key.length
        val previous = entries.put(key, Entry(raw, clock.getAsLong(), size))
        if (previous != null) chars -= previous.size
        chars += size
        val it = entries.values.iterator()
        while (entries.size > MAX_ENTRIES || chars > MAX_CHARS) {
            chars -= it.next().size
            it.remove()
        }
    }

    @Synchronized
    fun remove(key: String?) {
        if (key == null) return
        val removed = entries.remove(key)
        if (removed != null) chars -= removed.size
    }

    @Synchronized
    fun clear() {
        entries.clear()
        chars = 0
    }

    companion object {
        const val TTL_MS = 5L * 60L * 1000L
        const val MAX_ENTRIES = 24
        const val MAX_CHARS = 1024 * 1024
    }
}
