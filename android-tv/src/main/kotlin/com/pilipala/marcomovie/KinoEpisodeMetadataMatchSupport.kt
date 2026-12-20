// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

internal object KinoEpisodeMetadataMatchSupport {
    private val YEAR_REGEX = Regex("(?:19|20)[0-9]{2}")
    private val POSITIVE_ID_REGEX = Regex("[1-9][0-9]{0,9}")
    private val LOOKUP_NAME_BAD_CHARS = Regex(".*[/\\\\?#@=].*")
    private val LOOKUP_NAME_MEDIA_EXT = Regex("(?i).*\\.(?:mkv|mp4|strm|m3u8|avi)$")
    private val BOUND_TMDB_ID = Regex("(?i)(?:tmdb:(?:tv|movie):)?([1-9][0-9]{0,9})$")
    private val TITLE_NORM_SEP = Regex("[\\s·:：_-]+")

    @JvmStatic
    fun lookupNames(video: Cms.Video): ArrayList<String> {
        val names = ArrayList<String>()
        val raw = ArrayList<String?>()
        raw.add(video.title)
        raw.addAll(video.aliases)
        for (entry in raw) {
            if (entry == null) continue
            var name = entry.trim()
            if (name.length < 2 ||
                name.length > 96 ||
                LOOKUP_NAME_BAD_CHARS.matches(name) ||
                LOOKUP_NAME_MEDIA_EXT.matches(name)
            ) {
                continue
            }
            if (TvSeriesScraper.extractSeasonNumber(name) > 0) {
                name = TvTmdbArtworkClient.stripSeasonQualifier(name)
            }
            if (!names.contains(name)) names.add(name)
            if (names.size == 3) break
        }
        return names
    }

    @JvmStatic
    fun yearOf(raw: String?): String = YEAR_REGEX.find(raw ?: "")?.value ?: ""

    @JvmStatic
    fun tmdbSearchPath(name: String, season: Int, year: String?): String {
        val path = "/search/tv?query=${URLEncoder.encode(name, "UTF-8")}"
        val y = yearOf(year)
        return if (y.isEmpty()) {
            path
        } else {
            path + (if (season > 1) "&year=" else "&first_air_date_year=") + y
        }
    }

    @JvmStatic
    fun extractBoundTmdbId(bound: SeriesScrapeStore.OverrideRecord?): String {
        val sid = bound?.subjectId?.trim() ?: ""
        if (sid.isEmpty()) return ""
        if (POSITIVE_ID_REGEX.matches(sid)) return sid
        return BOUND_TMDB_ID.find(sid)?.groupValues?.getOrNull(1) ?: ""
    }

    @JvmStatic
    fun isBoundMovie(bound: SeriesScrapeStore.OverrideRecord?): Boolean {
        val sid = bound?.subjectId?.trim() ?: return false
        return sid.lowercase(Locale.ROOT).startsWith("tmdb:movie:")
    }

    @JvmStatic
    fun isBoundTv(bound: SeriesScrapeStore.OverrideRecord?): Boolean {
        val sid = bound?.subjectId?.trim() ?: return false
        return sid.lowercase(Locale.ROOT).startsWith("tmdb:tv:")
    }

    @JvmStatic
    fun norm(title: String): String = TITLE_NORM_SEP.replace(title.lowercase(Locale.ROOT), "")

    @JvmStatic
    fun exactMovie(json: JSONObject?, title: String, year: String?): String {
        val rows = json?.optJSONArray("results") ?: return ""
        if (rows.length() == 0) return ""
        val query = norm(title)
        val requiredYear = yearOf(year)
        var exactFallback = ""
        var fuzzyFallback = ""
        val limit = minOf(rows.length(), 10)
        for (i in 0 until limit) {
            val row = rows.optJSONObject(i) ?: continue
            val id = row.optString("id")
            if (!POSITIVE_ID_REGEX.matches(id)) continue
            val n1 = norm(TvEpisodeMetadata.text(row, "title"))
            val n2 = norm(TvEpisodeMetadata.text(row, "original_title"))
            val yearMatch = requiredYear.isNotEmpty() &&
                TvEpisodeMetadata.text(row, "release_date").startsWith("$requiredYear-")
            val titleMatch = query == n1 || query == n2
            if (titleMatch) {
                if (requiredYear.isNotEmpty()) {
                    if (yearMatch) return id
                    if (exactFallback.isEmpty()) exactFallback = id
                } else {
                    return id
                }
            } else if (fuzzyFallback.isEmpty() && query.isNotEmpty()) {
                val prefixOrContain =
                    (n1.isNotEmpty() && (n1.contains(query) || query.contains(n1))) ||
                        (n2.isNotEmpty() && (n2.contains(query) || query.contains(n2)))
                if (prefixOrContain && (requiredYear.isEmpty() || yearMatch)) {
                    fuzzyFallback = id
                }
            }
        }
        return exactFallback.ifEmpty { fuzzyFallback }
    }

    @JvmStatic
    fun exactSeries(json: JSONObject?, title: String, year: String?): String {
        val rows = json?.optJSONArray("results") ?: return ""
        if (rows.length() == 0) return ""
        val query = norm(title)
        var found = ""
        val requiredYear = yearOf(year)
        val limit = minOf(rows.length(), 15)
        for (i in 0 until limit) {
            val row = rows.optJSONObject(i) ?: continue
            if (query != norm(TvEpisodeMetadata.text(row, "name")) &&
                query != norm(TvEpisodeMetadata.text(row, "original_name"))
            ) {
                continue
            }
            if (requiredYear.isNotEmpty() &&
                !TvEpisodeMetadata.text(row, "first_air_date").startsWith("$requiredYear-")
            ) {
                continue
            }
            val id = row.optString("id")
            if (!POSITIVE_ID_REGEX.matches(id)) continue
            if (found.isEmpty()) {
                found = id
            } else if (id != found && requiredYear.isEmpty()) {
                return found
            }
        }
        return found
    }
}
