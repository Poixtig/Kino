// Copyright (C) 2026 Pilipala. SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import org.json.JSONObject

/**
 * Shared JSON access helpers ensuring null fields degrade to fallbacks instead of org.json's literal
 * "null" strings across Android and JVM runtimes.
 */
object Json {
    @JvmStatic
    @JvmOverloads
    fun str(o: JSONObject?, key: String?, fallback: String = ""): String {
        if (o == null || key == null || !o.has(key) || o.isNull(key)) return fallback
        val v = o.opt(key)
        if (v == null || JSONObject.NULL == v) return fallback
        val s = v.toString().trim()
        return s.ifEmpty { fallback }
    }

    @JvmStatic
    fun integer(o: JSONObject?, key: String?, fallback: Int): Int {
        if (o == null || key == null || !o.has(key) || o.isNull(key)) return fallback
        return o.optInt(key, fallback)
    }

    @JvmStatic
    fun bool(o: JSONObject?, key: String?, fallback: Boolean): Boolean {
        if (o == null || key == null || !o.has(key) || o.isNull(key)) return fallback
        return o.optBoolean(key, fallback)
    }
}
