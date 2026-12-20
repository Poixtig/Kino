/*
 * SPDX-License-Identifier: GPL-3.0-only
 */
package com.pilipala.marcomovie

import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.math.BigInteger
import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Arrays
import java.util.regex.Pattern

/** Positive, per-episode public provider records. Source/media URLs never enter this store. */
internal class TvPublicEpisodeCache(
    cacheDir: File,
    private val access: Access,
    video: Cms.Video,
    names: List<String>,
    private val season: Int,
    private val number: Int,
) {
    fun interface Access {
        fun allowed(): Boolean
    }

    companion object {
        private val IMDB_ID_PAT = Pattern.compile("tt[0-9]{5,12}")
        private val NUMERIC_ID_PAT = Pattern.compile("[1-9][0-9]{0,9}")
        private val TMDB_STILL_PATH_PAT =
            Pattern.compile("/t/p/w300/[A-Za-z0-9_-]+[.](?i:jpe?g|png|webp)")
        private val TVMAZE_STILL_PATH_PAT =
            Pattern.compile(
                "/uploads/images/(?:medium_[a-z]+|original_untouched)/[0-9]+/[0-9]+[.](?i:jpe?g|png|webp)",
            )

        const val FRESH: Long = 24L * 3600000L
        const val RETAIN: Long = 14L * FRESH
        private val LOCK = Any()

        private fun id(text: String?): Boolean =
            text != null && NUMERIC_ID_PAT.matcher(text).matches()

        private fun backup(target: File): File =
            File(target.parentFile, "${target.name}.previous")

        private fun replace(finished: File, target: File): Boolean {
            if (finished.renameTo(target)) return true
            // Also support environments whose rename refuses to overwrite. Keep the last readable
            // row during a failed replacement or an interruption between the two renames.
            val prior = backup(target)
            if (!target.isFile || (prior.exists() && !prior.delete()) || !target.renameTo(prior)) {
                return false
            }
            if (finished.renameTo(target)) {
                prior.delete()
                return true
            }
            prior.renameTo(target)
            return false
        }

        private fun safeText(text: String?, max: Int): String {
            if (text == null || text.length > max || text.contains("://")) return ""
            return text
        }

        @JvmStatic
        fun safeStill(provider: String?, address: String?): String {
            if (address.isNullOrEmpty()) return ""
            return try {
                val uri = URI.create(address)
                val rawPath = uri.rawPath ?: return ""
                if (uri.scheme != "https" ||
                    uri.host == null ||
                    uri.port != -1 ||
                    uri.rawUserInfo != null ||
                    uri.rawFragment != null ||
                    uri.rawQuery != null
                ) {
                    return ""
                }
                val origin = "${uri.scheme}://${uri.rawAuthority}"
                val accepted =
                    when (provider) {
                        "tmdb" ->
                            TvTmdbArtworkClient.DEFAULT_IMAGE_BASE == origin &&
                                TMDB_STILL_PATH_PAT.matcher(rawPath).matches()
                        "tvmaze" ->
                            TvEpisodeMaze.IMAGE_ORIGIN == origin &&
                                TVMAZE_STILL_PATH_PAT.matcher(rawPath).matches()
                        else -> false
                    }
                if (accepted) address else ""
            } catch (_: IllegalArgumentException) {
                ""
            }
        }
    }

    private val dir = File(cacheDir, "public-episode-metadata-v1")
    private val tmdbId: String = if (id(video.tmdbSeriesId)) video.tmdbSeriesId else ""
    private val mazeId: String = if (id(video.tvmazeSeriesId)) video.tvmazeSeriesId else ""
    private val crossId: String =
        if (video.imdbSeriesId != null && IMDB_ID_PAT.matcher(video.imdbSeriesId).matches()) {
            video.imdbSeriesId
        } else if (id(video.tvdbSeriesId)) {
            "tvdb-${video.tvdbSeriesId}"
        } else {
            ""
        }
    private val matchedTitle: String

    init {
        val year = TvEpisodeMetadata.yearOf(video.year)
        val title = StringBuilder()
        if (year.isNotEmpty() && names.isNotEmpty()) {
            title.append(year)
            for (name in names) {
                val normalized = TvEpisodeMetadata.norm(name)
                title.append('|').append(normalized.length).append(':').append(normalized)
            }
        }
        matchedTitle = title.toString()
    }

    private fun file(provider: String, lang: String): File? {
        if (number <= 0 || season < -1 || !access.allowed()) return null
        val binding =
            if (provider == "tmdb" && (lang == "zh-CN" || lang == "en-US")) {
                if (tmdbId.isNotEmpty()) "tmdb:$tmdbId" else matchedTitle
            } else if (provider == "tvmaze" && lang == "en-US") {
                when {
                    mazeId.isNotEmpty() -> "maze:$mazeId"
                    crossId.isNotEmpty() -> "external:$crossId"
                    tmdbId.isNotEmpty() -> "tmdb:$tmdbId"
                    else -> matchedTitle
                }
            } else {
                return null
            }
        if (binding.isEmpty()) return null
        return try {
            val key = "$provider|$lang|$season|$number|$binding"
            val digest =
                MessageDigest.getInstance("SHA-256")
                    .digest(key.toByteArray(StandardCharsets.UTF_8))
            File(dir, "${BigInteger(1, digest).toString(16)}.json")
        } catch (_: Exception) {
            null
        }
    }

    private fun matches(provider: String, showId: String?, actualSeason: Int): Boolean {
        if (!id(showId) || actualSeason != (if (season < 0) 1 else season)) return false
        val fixed = if (provider == "tmdb") tmdbId else mazeId
        return fixed.isEmpty() || fixed == showId
    }

    private fun load(file: File?, provider: String, lang: String, age: Long): JSONObject? {
        var target = file ?: return null
        if (!target.isFile) target = backup(target)
        val len = target.length()
        if (!target.isFile || len < 1L || len > 16384L) return null
        return try {
            val bytes = ByteArray(len.toInt())
            DataInputStream(FileInputStream(target)).use { it.readFully(bytes) }
            val obj = JSONObject(String(bytes, StandardCharsets.UTF_8))
            val elapsed = System.currentTimeMillis() - obj.optLong("saved")
            if (elapsed < 0 ||
                elapsed > age ||
                provider != obj.optString("provider") ||
                lang != obj.optString("lang") ||
                obj.optInt("episode") != number ||
                !matches(provider, obj.optString("show"), obj.optInt("season", -1))
            ) {
                null
            } else {
                obj
            }
        } catch (_: Exception) {
            null
        }
    }

    fun read(provider: String, lang: String, age: Long): TvEpisodeMetadata {
        synchronized(LOCK) {
            val obj = load(file(provider, lang), provider, lang, age)
                ?: return TvEpisodeMetadata.EMPTY
            return TvEpisodeMetadata.EMPTY
                .fill(
                    obj.optString("title"),
                    obj.optString("overview"),
                    safeStill(provider, obj.optString("still")),
                )
                .withFacts(safeText(obj.optString("facts"), 48))
        }
    }

    fun remembered(tmdbAllowed: Boolean, age: Long): TvEpisodeMetadata {
        val best =
            if (tmdbAllowed) {
                read("tmdb", "zh-CN", age).withFallback(read("tmdb", "en-US", age))
            } else {
                TvEpisodeMetadata.EMPTY
            }
        return best.withFallback(read("tvmaze", "en-US", age))
    }

    /** Called exclusively with a validated provider row built from EMPTY, before merging source data. */
    fun save(
        provider: String,
        lang: String,
        showId: String,
        actualSeason: Int,
        row: TvEpisodeMetadata,
    ) {
        synchronized(LOCK) {
            val target = file(provider, lang)
            if (target == null || !matches(provider, showId, actualSeason)) return
            var overview = safeText(row.overview, 1650)
            var still = safeStill(provider, row.stillUrl)
            if (overview.isEmpty() && still.isEmpty()) return
            var temp: File? = null
            try {
                val old = load(target, provider, lang, RETAIN)
                val same = old != null && showId == old.optString("show")
                var title = safeText(row.title, 128)
                if (same && old != null) {
                    if (title.isEmpty()) title = old.optString("title")
                    if (overview.isEmpty()) overview = old.optString("overview")
                    if (still.isEmpty()) still = safeStill(provider, old.optString("still"))
                }
                val value =
                    JSONObject()
                        .put("provider", provider)
                        .put("lang", lang)
                        .put("show", showId)
                        .put("season", actualSeason)
                        .put("episode", number)
                        .put("saved", System.currentTimeMillis())
                        .put("title", title)
                        .put("overview", overview)
                        .put("still", still)
                value.put(
                    "facts",
                    if (row.broadcastFacts.isEmpty() && same && old != null) {
                        old.optString("facts")
                    } else {
                        safeText(row.broadcastFacts, 48)
                    },
                )
                if (!dir.isDirectory && !dir.mkdirs()) return
                temp = File.createTempFile("episode-", ".tmp", dir)
                FileOutputStream(temp).use { out ->
                    out.write(value.toString().toByteArray(StandardCharsets.UTF_8))
                }
                // Android rename replaces the previous record atomically on the same volume.
                if (!access.allowed() || !replace(temp, target)) return
                if (!same) {
                    val all = dir.listFiles { _, name -> name.endsWith(".json") }
                    if (all != null && all.size > 256) {
                        Arrays.sort(all) { a, b -> a.lastModified().compareTo(b.lastModified()) }
                        for (i in 0 until all.size - 256) {
                            all[i].delete()
                        }
                    }
                }
            } catch (_: Exception) {
                // Optional cache; keep the provider's real result.
            } finally {
                temp?.delete()
            }
        }
    }
}
