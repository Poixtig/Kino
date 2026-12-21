// SPDX-License-Identifier: GPL-3.0-only
package com.pilipala.marcomovie

import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

/** Read the language and region attached to each title logo in TMDB's public gallery. */
internal object TvPublicLogoGallery {
    private val RX_TMDB_ID: Pattern = Pattern.compile("[1-9][0-9]{0,9}")
    private val RX_OUTER_PARENS: Pattern = Pattern.compile("^\\(|\\)$")
    private val RX_WS_RUN: Pattern = Pattern.compile("\\s+")
    private val RX_NUMERIC_KEY: Pattern = Pattern.compile("[0-9][0-9 :./-]*")

    private const val HOST: String = "www.themoviedb.org"
    private const val CDN: String = "https://image.tmdb.org/t/p/"
    private val ORIGINAL: Pattern =
        Pattern.compile("${Pattern.quote("${CDN}original/")}([A-Za-z0-9_-]{1,100}\\.png)")
    private val TITLE_PATH: Pattern =
        Pattern.compile("/(movie|tv)/([1-9][0-9]{0,9})(?:-[^/?#]+)?(?:\\?[^#]*)?")
    private val YEAR: Pattern = Pattern.compile("(?<![0-9])(?:18|19|20)[0-9]{2}(?![0-9])")
    private const val MAX_HTML: Int = 768 * 1024

    internal class Candidate(internal val rank: Int, @JvmField val url: String) {
        @JvmField val simplified: Boolean = rank == 3

        companion object {
            val EMPTY: Candidate = Candidate(0, "")
        }
    }

    private class Match(val id: String, val localized: String)

    /** null means retryable, empty means a completed lookup without an eligible logo. */
    @JvmStatic
    fun find(title: String?, year: String?, likelyTvSeries: Boolean): String? =
        find(title, year, likelyTvSeries, TvTmdbArtworkClient.getTmdbOkHttpClient())

    @JvmStatic
    fun find(title: String?, year: String?, tv: Boolean, client: OkHttpClient): String? =
        findCandidate(title, year, tv, client)?.url

    @JvmStatic
    fun findCandidate(title: String?, year: String?, tv: Boolean): Candidate? =
        findCandidate(title, year, tv, TvTmdbArtworkClient.getTmdbOkHttpClient())

    private fun findCandidate(
        title: String?,
        year: String?,
        tv: Boolean,
        client: OkHttpClient,
    ): Candidate? {
        val target = titleKey(title)
        if (target.isEmpty() || target.length > 200) return Candidate.EMPTY
        val type = if (tv) "tv" else "movie"
        return try {
            val web = Session(client)
            val search =
                web.get(
                    page("search/$type", "zh-CN")
                        .addQueryParameter("query", title)
                        .build(),
                )
            val work = matchSearch(search, type, target, year) ?: return Candidate.EMPTY
            val chinese = chinese(web, type, work.id)
            if (chinese.url.isNotEmpty()) return chinese
            if (!englishName(target) || target != titleKey(work.localized)) {
                return Candidate.EMPTY
            }
            // The English edition supplies an independent release title; its logo's alt text
            // belongs to this work even when the production's spoken language is not English.
            val en = web.get(gallery(type, work.id, "en-US", "en").build())
            select(en, true, target)
        } catch (_: IOException) {
            null
        }
    }

    @JvmStatic
    fun findSimplifiedLogoById(mediaType: String?, tmdbId: String?): String? {
        if ((mediaType != "tv" && mediaType != "movie") ||
            tmdbId == null ||
            !RX_TMDB_ID.matcher(tmdbId).matches()
        ) {
            return ""
        }
        return try {
            val result =
                chinese(Session(TvTmdbArtworkClient.getTmdbOkHttpClient()), mediaType, tmdbId)
            if (result.simplified) result.url else ""
        } catch (_: IOException) {
            null
        }
    }

    @Throws(IOException::class)
    private fun chinese(web: Session, type: String, id: String): Candidate {
        val doc = web.get(gallery(type, id, "zh-CN", "zh").build())
        val best = select(doc, false, "")
        if (best.simplified) return best
        // A busy gallery may paginate the Chinese group before its first mainland entry.
        for (region in arrayOf("CN", "SG")) {
            if (doc.selectFirst("a[href*=image_region=$region]") == null) continue
            val regional =
                select(
                    web.get(
                        gallery(type, id, "zh-CN", "zh")
                            .addQueryParameter("image_region", region)
                            .build(),
                    ),
                    false,
                    "",
                )
            if (regional.simplified) return regional
        }
        return best
    }

    private fun page(path: String, locale: String): HttpUrl.Builder =
        HttpUrl.Builder()
            .scheme("https")
            .host(HOST)
            .addPathSegments(path)
            .addQueryParameter("language", locale)

    private fun gallery(type: String, id: String, locale: String, lang: String): HttpUrl.Builder =
        page("$type/$id/images/logos", locale).addQueryParameter("image_language", lang)

    @Throws(IOException::class)
    private fun matchSearch(doc: Document, type: String, title: String, year: String?): Match? {
        val results = doc.getElementById("${type}_results")
            ?: throw IOException("Unrecognized TMDB search page")
        val wantedYear = yearIn(year)
        var match: Match? = null
        for (heading in results.select("a[data-media-type] > h2")) {
            val link = heading.parent() ?: continue
            val path = TITLE_PATH.matcher(link.attr("href"))
            if (type != link.attr("data-media-type") ||
                !path.matches() ||
                type != path.group(1)
            ) {
                continue
            }
            val matchedId = path.group(2) ?: continue
            val localizedSpan = heading.selectFirst("span")
            val localized = localizedSpan?.text() ?: heading.text()
            val originalSpan = heading.selectFirst("span + span")
            val original =
                if (originalSpan == null) {
                    ""
                } else {
                    RX_OUTER_PARENS.matcher(originalSpan.text()).replaceAll("")
                }
            if (title != titleKey(localized) && title != titleKey(original)) continue
            val date = link.nextElementSibling()
            if (wantedYear.isNotEmpty() &&
                (date == null || !date.hasClass("release_date") || wantedYear != yearIn(date.text()))
            ) {
                continue
            }
            if (match != null && match.id != matchedId) return null
            match = Match(matchedId, localized)
        }
        // The next page could contain another identically named work.
        if (match != null &&
            wantedYear.isEmpty() &&
            results.selectFirst(".pagination a, a[rel=next], [data-next-page]") != null
        ) {
            return null
        }
        return match
    }

    private fun titleKey(raw: String?): String {
        if (raw == null) return ""
        return RX_WS_RUN.matcher(
            Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim(),
        ).replaceAll(" ")
    }

    private fun yearIn(raw: String?): String {
        val m = YEAR.matcher(raw ?: "")
        return if (m.find()) m.group() else ""
    }

    private fun englishName(key: String): Boolean {
        if (RX_NUMERIC_KEY.matcher(key).matches()) return true
        var latin = false
        var offset = 0
        while (offset < key.length) {
            val c = key.codePointAt(offset)
            offset += Character.charCount(c)
            if (!Character.isLetter(c)) continue
            if (c < 'a'.code || c > 'z'.code) return false
            latin = true
        }
        return latin
    }

    @Throws(IOException::class)
    private fun select(doc: Document, english: Boolean, name: String): Candidate {
        val panel = doc.selectFirst("section.user_images .results")
            ?: throw IOException("Unrecognized TMDB gallery")
        var best = Candidate.EMPTY
        for (card in panel.select("ul.images.logos > li")) {
            val tag = card.selectFirst("input[data-kind=title_logo][data-language]") ?: continue
            val source = card.selectFirst(".image_content > a.image[href]") ?: continue
            val path = ORIGINAL.matcher(source.attr("href"))
            val image = source.selectFirst("img[alt]")
            if (image == null || !path.matches()) continue
            val filename = path.group(1) ?: continue
            val language = tag.attr("data-language").lowercase(Locale.ROOT)
            val region = tag.attr("data-region").uppercase(Locale.ROOT)
            val rank =
                if (english) {
                    if (language != "en" || name != titleKey(image.attr("alt"))) continue
                    1
                } else {
                    if (language != "zh") continue
                    when (region) {
                        "CN", "SG" -> 3
                        "TW", "HK", "MO" -> 1
                        else -> 2
                    }
                }
            if (rank > best.rank) {
                // TMDB's 500px rendition retains PNG transparency and avoids decoding a 4K original.
                best = Candidate(rank, "${CDN}w500/$filename")
            }
        }
        return best
    }

    private class Session(configured: OkHttpClient) {
        val client: OkHttpClient =
            configured
                .newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        val deadline: Long = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)

        @Throws(IOException::class)
        fun get(initialUrl: HttpUrl): Document {
            var url = initialUrl
            for (hop in 0 until 3) {
                RequestScope.checkCurrent()
                if (!url.isHttps ||
                    url.host != HOST ||
                    url.port != 443 ||
                    url.username.isNotEmpty() ||
                    url.password.isNotEmpty() ||
                    deadline - System.nanoTime() <= 0L
                ) {
                    throw IOException("TMDB lookup unavailable")
                }
                val call =
                    client.newCall(
                        Request.Builder()
                            .url(url)
                            .header("Accept", "text/html")
                            .header("Accept-Language", "zh-CN,en;q=0.5")
                            .build(),
                    )
                call.timeout().deadlineNanoTime(deadline)
                val cancel = Runnable { call.cancel() }
                RequestScope.onCancel(cancel)
                try {
                    call.execute().use { response ->
                        if (response.isRedirect) {
                            val location = response.header("Location")
                            val next = if (location == null) null else url.resolve(location)
                            if (next == null) throw IOException("Invalid TMDB redirect")
                            url = next
                        } else {
                            if (!response.isSuccessful) {
                                throw IOException("TMDB HTTP ${response.code}")
                            }
                            val body = response.body
                            if (body == null ||
                                body.contentLength() > MAX_HTML ||
                                body.source().request(MAX_HTML + 1L)
                            ) {
                                throw IOException("Invalid TMDB response size")
                            }
                            RequestScope.checkCurrent()
                            return Jsoup.parse(body.string())
                        }
                    }
                } finally {
                    RequestScope.offCancel(cancel)
                }
            }
            throw IOException("Too many TMDB redirects")
        }
    }
}
