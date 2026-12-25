// Copyright (C) 2026 Poixtig / Kino
// SPDX-License-Identifier: GPL-3.0-only
package com.poixtig.kino.core

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Shared compile-time kotlinx.serialization JSON configuration for `core/` and
 * new Kotlin data models, avoiding runtime reflection overhead on Android TV.
 */
object KinoSerialization {
    @OptIn(ExperimentalSerializationApi::class)
    @JvmField
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        allowTrailingComma = true
        allowComments = true
        decodeEnumsCaseInsensitive = true
        coerceInputValues = true
        encodeDefaults = true
        explicitNulls = false
    }

    @JvmField
    val prettyJson: Json = Json(json) {
        prettyPrint = true
    }

    @JvmStatic
    @JvmOverloads
    fun <T> encodeToString(
        serializer: SerializationStrategy<T>,
        value: T,
        pretty: Boolean = false,
    ): String = (if (pretty) prettyJson else json).encodeToString(serializer, value)

    @JvmStatic
    fun <T> decodeFromStringOrNull(
        deserializer: DeserializationStrategy<T>,
        raw: String?,
    ): T? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString(deserializer, raw)
        } catch (_: Throwable) {
            null
        }
    }

    inline fun <reified T> encode(value: T, pretty: Boolean = false): String =
        (if (pretty) prettyJson else json).encodeToString(value)

    inline fun <reified T> decodeOrNull(raw: String?): T? {
        if (raw.isNullOrBlank()) return null
        return try {
            json.decodeFromString<T>(raw)
        } catch (_: Throwable) {
            null
        }
    }
}
