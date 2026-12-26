// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.source

import org.json.JSONObject

/**
 * Null-safe JSON field extractors preventing org.json's literal `"null"` string coercion.
 */
object Json {

    @JvmStatic
    @JvmOverloads
    fun str(o: JSONObject?, key: String?, fallback: String = ""): String {
        if (o == null || key.isNullOrEmpty() || !o.has(key) || o.isNull(key)) {
            return fallback
        }
        val raw = o.opt(key)
        if (raw == null || raw === JSONObject.NULL) {
            return fallback
        }
        return raw.toString().trim().ifEmpty { fallback }
    }

    @JvmStatic
    fun integer(o: JSONObject?, key: String?, fallback: Int): Int {
        if (o == null || key.isNullOrEmpty() || !o.has(key) || o.isNull(key)) {
            return fallback
        }
        return o.optInt(key, fallback)
    }

    @JvmStatic
    fun bool(o: JSONObject?, key: String?, fallback: Boolean): Boolean {
        if (o == null || key.isNullOrEmpty() || !o.has(key) || o.isNull(key)) {
            return fallback
        }
        return o.optBoolean(key, fallback)
    }
}
